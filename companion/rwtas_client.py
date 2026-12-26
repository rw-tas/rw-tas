"""Pure-stdlib RFC 6455 WebSocket + JSON-RPC 2.0 client for RW-TAS agent IPC."""

from __future__ import annotations

import base64
import hashlib
import json
import os
import socket
import struct
import threading
from collections.abc import Callable, Mapping
from typing import Any

from .logging_setup import get_companion_logger

_LOG = get_companion_logger("client")

WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
OPCODE_CONT = 0x0
OPCODE_TEXT = 0x1
OPCODE_BINARY = 0x2
OPCODE_CLOSE = 0x8
OPCODE_PING = 0x9
OPCODE_PONG = 0xA


class RpcError(RuntimeError):
    """JSON-RPC 2.0 error returned by the RW-TAS Java agent."""

    def __init__(self, code: int, message: str):
        super().__init__(f"RPC error {code}: {message}")
        self.code = code
        self.rpc_message = message


def _recv_exact(sock: socket.socket, n: int) -> bytes:
    buf = bytearray()
    while len(buf) < n:
        chunk = sock.recv(n - len(buf))
        if not chunk:
            raise EOFError("Socket closed while reading WebSocket frame")
        buf.extend(chunk)
    return bytes(buf)


def encode_client_frame(opcode: int, payload: bytes) -> bytes:
    """Encodes a client-to-server masked RFC 6455 frame."""
    header = bytearray()
    header.append(0x80 | (opcode & 0x0F))
    length = len(payload)
    if length <= 125:
        header.append(0x80 | length)
    elif length <= 65535:
        header.append(0x80 | 126)
        header.extend(struct.pack("!H", length))
    else:
        header.append(0x80 | 127)
        header.extend(struct.pack("!Q", length))
    mask = os.urandom(4)
    header.extend(mask)
    masked = bytes(b ^ mask[i & 3] for i, b in enumerate(payload))
    return bytes(header) + masked


def read_server_frame(sock: socket.socket) -> tuple[bool, int, bytes] | None:
    """Reads a single server-to-client RFC 6455 frame. Returns None on clean EOF."""
    first = sock.recv(1)
    if not first:
        return None
    second = _recv_exact(sock, 1)
    b0, b1 = first[0], second[0]
    fin = (b0 & 0x80) != 0
    opcode = b0 & 0x0F
    masked = (b1 & 0x80) != 0
    length = b1 & 0x7F
    if length == 126:
        length = struct.unpack("!H", _recv_exact(sock, 2))[0]
    elif length == 127:
        length = struct.unpack("!Q", _recv_exact(sock, 8))[0]
    mask = _recv_exact(sock, 4) if masked else None
    payload = _recv_exact(sock, length) if length > 0 else b""
    if mask is not None:
        payload = bytes(b ^ mask[i & 3] for i, b in enumerate(payload))
    return fin, opcode, payload


class RwTasClient:
    """Thread-safe RFC 6455 WebSocket + JSON-RPC 2.0 client for the RW-TAS Java agent."""

    def __init__(
        self,
        host: str = "127.0.0.1",
        port: int = 43980,
        on_notification: Callable[[str, Any], None] | None = None,
        on_disconnect: Callable[[], None] | None = None,
    ):
        self.host = host
        self.port = int(port)
        self.on_notification = on_notification
        self.on_disconnect = on_disconnect

        self._sock: socket.socket | None = None
        self._send_lock = threading.Lock()
        self._pending_lock = threading.Lock()
        self._pending: dict[int, tuple[threading.Event, dict[str, Any]]] = {}
        self._next_id = 1
        self._connected = False
        self._recv_thread: threading.Thread | None = None

    @property
    def connected(self) -> bool:
        return self._connected and self._sock is not None

    def connect(self, timeout: float = 3.0) -> None:
        self.close()
        sock = socket.create_connection((self.host, self.port), timeout=timeout)
        sock.settimeout(timeout)
        sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)

        key = base64.b64encode(os.urandom(16)).decode("ascii")
        expected_accept = base64.b64encode(
            hashlib.sha1((key + WS_GUID).encode("ascii")).digest()
        ).decode("ascii")

        req = (
            f"GET / HTTP/1.1\r\n"
            f"Host: {self.host}:{self.port}\r\n"
            f"Upgrade: websocket\r\n"
            f"Connection: Upgrade\r\n"
            f"Sec-WebSocket-Key: {key}\r\n"
            f"Sec-WebSocket-Version: 13\r\n\r\n"
        )
        sock.sendall(req.encode("ascii"))

        header_buf = bytearray()
        while b"\r\n\r\n" not in header_buf:
            chunk = sock.recv(1)
            if not chunk:
                sock.close()
                raise ConnectionError("EOF during WebSocket handshake")
            header_buf.extend(chunk)
            if len(header_buf) > 16384:
                sock.close()
                raise ConnectionError("WebSocket handshake response too large")

        header_text = header_buf.decode("iso-8859-1")
        lines = header_text.split("\r\n")
        if not lines or "101" not in lines[0]:
            sock.close()
            raise ConnectionError(f"WebSocket upgrade failed: {lines[0] if lines else 'empty'}")

        headers: dict[str, str] = {}
        for line in lines[1:]:
            if ":" in line:
                k, v = line.split(":", 1)
                headers[k.strip().lower()] = v.strip()
        if headers.get("sec-websocket-accept") != expected_accept:
            sock.close()
            raise ConnectionError("Invalid Sec-WebSocket-Accept header")

        sock.settimeout(None)
        self._sock = sock
        self._connected = True
        self._recv_thread = threading.Thread(target=self._recv_loop, name="rwtas-ws-recv", daemon=True)
        self._recv_thread.start()

    def close(self) -> None:
        was_connected = self._connected
        self._connected = False
        sock = self._sock
        self._sock = None
        if sock is not None:
            try:
                with self._send_lock:
                    sock.sendall(encode_client_frame(OPCODE_CLOSE, struct.pack("!H", 1000)))
            except OSError:
                pass
            try:
                sock.close()
            except OSError:
                pass
        with self._pending_lock:
            for ev, box in self._pending.values():
                box["error"] = {"code": -32000, "message": "Disconnected"}
                ev.set()
            self._pending.clear()
        if was_connected and self.on_disconnect is not None:
            try:
                self.on_disconnect()
            except Exception:
                _LOG.warning("Unhandled error in on_disconnect callback", exc_info=True)

    def _recv_loop(self) -> None:
        frag_buf: bytearray | None = None
        try:
            while self._connected and self._sock is not None:
                frame = read_server_frame(self._sock)
                if frame is None:
                    break
                fin, opcode, payload = frame
                if opcode == OPCODE_CLOSE:
                    break
                if opcode == OPCODE_PING:
                    self._send_raw(encode_client_frame(OPCODE_PONG, payload))
                    continue
                if opcode == OPCODE_PONG:
                    continue
                if opcode == OPCODE_TEXT:
                    if fin:
                        self._handle_json_text(payload.decode("utf-8"))
                    else:
                        frag_buf = bytearray(payload)
                elif opcode == OPCODE_CONT and frag_buf is not None:
                    frag_buf.extend(payload)
                    if fin:
                        text = frag_buf.decode("utf-8")
                        frag_buf = None
                        self._handle_json_text(text)
        except (OSError, EOFError):
            pass
        finally:
            self.close()

    def _send_raw(self, data: bytes) -> None:
        sock = self._sock
        if sock is None or not self._connected:
            raise ConnectionError("Not connected to RW-TAS agent")
        with self._send_lock:
            sock.sendall(data)

    def _handle_json_text(self, text: str) -> None:
        try:
            msg = json.loads(text)
        except json.JSONDecodeError:
            return
        if not isinstance(msg, dict):
            return
        if "id" in msg and msg["id"] is not None:
            req_id = msg["id"]
            with self._pending_lock:
                entry = self._pending.pop(req_id, None)
            if entry is not None:
                ev, box = entry
                if "error" in msg and msg["error"] is not None:
                    box["error"] = msg["error"]
                else:
                    box["result"] = msg.get("result")
                ev.set()
        elif "method" in msg and self.on_notification is not None:
            try:
                self.on_notification(str(msg["method"]), msg.get("params"))
            except Exception:
                _LOG.warning("Unhandled error in on_notification callback for '%s'", msg.get("method"), exc_info=True)

    def call(self, method: str, params: dict[str, Any] | None = None, timeout: float = 5.0) -> Any:
        if not self.connected:
            raise ConnectionError("Not connected to RW-TAS agent")
        with self._pending_lock:
            req_id = self._next_id
            self._next_id += 1
            ev = threading.Event()
            box: dict[str, Any] = {}
            self._pending[req_id] = (ev, box)

        payload = json.dumps(
            {"jsonrpc": "2.0", "id": req_id, "method": method, "params": params or {}},
            separators=(",", ":"),
        ).encode("utf-8")
        try:
            self._send_raw(encode_client_frame(OPCODE_TEXT, payload))
        except Exception:
            with self._pending_lock:
                self._pending.pop(req_id, None)
            raise

        if not ev.wait(timeout=timeout):
            with self._pending_lock:
                self._pending.pop(req_id, None)
            raise TimeoutError(f"RPC '{method}' timed out after {timeout:.1f}s")

        if "error" in box:
            err = box["error"]
            raise RpcError(int(err.get("code", -32000)), str(err.get("message", "Unknown error")))
        return box.get("result")

    # ------------------------------------------------------------------
    # Typed convenience wrappers
    # ------------------------------------------------------------------

    def ping(self) -> dict[str, Any]:
        return self.call("ping")

    def get_state(
        self,
        include_greenzone_ticks: bool = True,
        known_greenzone_version: int | None = None,
    ) -> dict[str, Any]:
        params: dict[str, Any] = {}
        if not include_greenzone_ticks:
            params["includeGreenzoneTicks"] = False
        if known_greenzone_version is not None:
            params["knownGreenzoneVersion"] = int(known_greenzone_version)
        return self.call("state.get", params) if params else self.call("state.get")

    def set_trial_mode(self, enabled: bool) -> dict[str, Any]:
        return self.call("control.setTrialMode", {"enabled": bool(enabled)})

    def subscribe_telemetry(self, interval_ms: int = 100, include_units: bool = False) -> dict[str, Any]:
        return self.call("telemetry.subscribe", {"intervalMs": interval_ms, "includeUnits": include_units})

    def pause(self) -> dict[str, Any]:
        return self.call("control.pause")

    def resume(self) -> dict[str, Any]:
        return self.call("control.resume")

    def toggle_pause(self) -> dict[str, Any]:
        return self.call("control.togglePause")

    def step(self, ticks: int = 1) -> dict[str, Any]:
        return self.call("control.step", {"ticks": int(ticks)})

    def set_speed(self, multiplier: float) -> dict[str, Any]:
        return self.call("control.setSpeed", {"multiplier": float(multiplier)})

    def set_turbo(self, enabled: bool) -> dict[str, Any]:
        return self.call("control.setTurbo", {"enabled": bool(enabled)})

    def save_slot(self, slot: int) -> dict[str, Any]:
        return self.call("savestate.saveSlot", {"slot": int(slot)})

    def load_slot(self, slot: int) -> dict[str, Any]:
        return self.call("savestate.loadSlot", {"slot": int(slot)})

    def rewind_greenzone(self) -> dict[str, Any]:
        return self.call("savestate.rewindGreenzone")

    def rewind_tick_zero(self) -> dict[str, Any]:
        return self.call("savestate.rewindTickZero")

    def load_greenzone_tick(self, tick: int) -> dict[str, Any]:
        return self.call("savestate.loadGreenzoneTick", {"tick": int(tick)})

    def capture_greenzone(self) -> dict[str, Any]:
        return self.call("savestate.captureGreenzone")

    def dismiss_modal(self) -> dict[str, Any]:
        return self.call("control.dismissModal")

    def seek_to_tick(
        self,
        tick: int,
        force_reload: bool = False,
        reload_before_tick: int | None = None,
        stop_on_outcome: bool = False,
    ) -> dict[str, Any]:
        params: dict[str, Any] = {"tick": int(tick)}
        if force_reload:
            params["forceReload"] = True
        if reload_before_tick is not None:
            params["reloadBeforeTick"] = int(reload_before_tick)
        if stop_on_outcome:
            params["stopOnOutcome"] = True
        return self.call("seek.toTick", params)

    def cancel_seek(self) -> dict[str, Any]:
        return self.call("seek.cancel")

    def get_movie(self) -> dict[str, Any]:
        return self.call("movie.get")

    def set_movie_mode(self, mode: str) -> dict[str, Any]:
        return self.call("movie.setMode", {"mode": mode})

    def start_recording(self) -> dict[str, Any]:
        return self.call("movie.startRecording")

    def save_movie(self, path: str | None = None) -> dict[str, Any]:
        return self.call("movie.save", {"path": path} if path else {})

    def load_movie(self, path: str | None = None) -> dict[str, Any]:
        return self.call("movie.load", {"path": path} if path else {})

    def add_command(self, command: dict[str, Any], auto_resync: bool = False) -> dict[str, Any]:
        return self.call("movie.addCommand", {"command": command, "autoResync": bool(auto_resync)})

    def add_commands(self, commands: list[dict[str, Any]], auto_resync: bool = False) -> dict[str, Any]:
        return self.call("movie.addCommands", {"commands": commands, "autoResync": bool(auto_resync)})

    def update_command(
        self,
        tick: int,
        seq: int,
        command: dict[str, Any],
        auto_resync: bool = False,
    ) -> dict[str, Any]:
        return self.call(
            "movie.updateCommand",
            {"tick": int(tick), "seq": int(seq), "command": command, "autoResync": bool(auto_resync)},
        )

    def delete_command(self, tick: int, seq: int, auto_resync: bool = False) -> dict[str, Any]:
        return self.call("movie.deleteCommand", {"tick": int(tick), "seq": int(seq), "autoResync": bool(auto_resync)})

    def shift_commands(
        self,
        from_tick: int,
        to_tick: int,
        delta_ticks: int,
        auto_resync: bool = False,
    ) -> dict[str, Any]:
        return self.call(
            "movie.shiftCommands",
            {
                "fromTick": int(from_tick),
                "toTick": int(to_tick),
                "deltaTicks": int(delta_ticks),
                "autoResync": bool(auto_resync),
            },
        )

    def replace_all_commands(
        self,
        commands: list[dict[str, Any]],
        increment_rerecord: bool = False,
        auto_resync: bool = False,
        earliest_edited_tick: int | None = None,
        initial_seed: int | None = None,
        ai_difficulty: int | None = None,
        checkpoints: Mapping[str, str] | None = None,
        *,
        clear_units: bool = False,
        units: list[dict[str, Any]] | None = None,
        clear_checkpoints: bool = False,
    ) -> dict[str, Any]:
        params: dict[str, Any] = {
            "commands": commands,
            "incrementRerecord": bool(increment_rerecord),
            "autoResync": bool(auto_resync),
        }
        if earliest_edited_tick is not None:
            params["earliestEditedTick"] = int(earliest_edited_tick)
        if initial_seed is not None:
            params["initialSeed"] = int(initial_seed)
        if ai_difficulty is not None:
            params["aiDifficulty"] = int(ai_difficulty)
        if checkpoints is not None:
            params["checkpoints"] = {str(k): str(v) for k, v in checkpoints.items()}
        elif clear_checkpoints:
            params["clearCheckpoints"] = True
        if units is not None:
            params["units"] = [dict(u) for u in units]
        elif clear_units:
            params["clearUnits"] = True
        return self.call("movie.replaceAll", params)

    def clear_staged(self) -> dict[str, Any]:
        return self.call("movie.clearStaged")

    def verify_movie(
        self,
        apply: bool = False,
        verify_checkpoints: bool = True,
        checkpoint_interval: int = 600,
        write_checkpoints: bool = True,
        increment_rerecord: bool = False,
        end_tick: int = 0,
    ) -> dict[str, Any]:
        return self.call(
            "movie.verify",
            {
                "apply": bool(apply),
                "verifyCheckpoints": bool(verify_checkpoints),
                "checkpointInterval": int(checkpoint_interval),
                "writeCheckpoints": bool(write_checkpoints),
                "incrementRerecord": bool(increment_rerecord),
                "endTick": int(end_tick),
            },
        )

    def remap_movie(
        self,
        apply: bool = False,
        verify_checkpoints: bool = True,
        checkpoint_interval: int = 600,
        write_checkpoints: bool = True,
        increment_rerecord: bool = False,
        end_tick: int = 0,
    ) -> dict[str, Any]:
        return self.call(
            "movie.remap",
            {
                "apply": bool(apply),
                "verifyCheckpoints": bool(verify_checkpoints),
                "checkpointInterval": int(checkpoint_interval),
                "writeCheckpoints": bool(write_checkpoints),
                "incrementRerecord": bool(increment_rerecord),
                "endTick": int(end_tick),
            },
        )

    def get_lint_report(self, include_proposed_commands: bool = False) -> dict[str, Any]:
        return self.call("movie.lintReport", {"includeProposedCommands": bool(include_proposed_commands)})

    def apply_lint_report(
        self,
        apply_remaps: bool = True,
        write_checkpoints: bool = True,
        increment_rerecord: bool = False,
    ) -> dict[str, Any]:
        return self.call(
            "movie.applyLint",
            {
                "applyRemaps": bool(apply_remaps),
                "writeCheckpoints": bool(write_checkpoints),
                "incrementRerecord": bool(increment_rerecord),
            },
        )

    def cancel_lint(self) -> dict[str, Any]:
        return self.call("movie.lintCancel")

    def get_units(
        self,
        team: int | None = None,
        selected_only: bool = False,
        limit: int = 500,
        exclude_trees: bool = False,
        include_details: bool = False,
    ) -> dict[str, Any]:
        params: dict[str, Any] = {"selectedOnly": bool(selected_only), "limit": int(limit)}
        if team is not None:
            params["team"] = int(team)
        if exclude_trees:
            params["excludeTrees"] = True
        if include_details:
            params["includeDetails"] = True
        return self.call("memory.units", params)

    def get_teams(self) -> dict[str, Any]:
        return self.call("memory.teams")

    def get_map(
        self,
        max_grid_dim: int | None = None,
        include_intel: bool = False,
    ) -> dict[str, Any]:
        params: dict[str, Any] = {}
        if max_grid_dim is not None:
            params["maxGridDim"] = int(max_grid_dim)
        if include_intel:
            params["includeIntel"] = True
        return self.call("memory.map", params)

    def get_ai(self, team: int | None = None) -> dict[str, Any]:
        params: dict[str, Any] = {}
        if team is not None:
            params["team"] = int(team)
        return self.call("memory.ai", params)

    def get_projectiles(self, team: int | None = None, limit: int = 500) -> dict[str, Any]:
        params: dict[str, Any] = {"limit": int(limit)}
        if team is not None:
            params["team"] = int(team)
        return self.call("memory.projectiles", params)

    def get_triggers(self) -> dict[str, Any]:
        return self.call("memory.triggers")

    def get_actions(
        self,
        *,
        unit_id: int | None = None,
        unit_type: str | None = None,
        team: int | None = None,
    ) -> dict[str, Any]:
        params: dict[str, Any] = {}
        if unit_id is not None:
            params["unitId"] = int(unit_id)
        if unit_type is not None and str(unit_type).strip():
            params["unitType"] = str(unit_type).strip()
        if team is not None:
            params["team"] = int(team)
        return self.call("memory.actions", params)

    def get_trails(
        self,
        *,
        scope: str = "all",
        unit_ids: list[int] | None = None,
        since_tick: int = 0,
        max_points_per_unit: int = 200,
        max_events: int = 300,
        include_events: bool = True,
        clear: bool = False,
    ) -> dict[str, Any]:
        params: dict[str, Any] = {
            "scope": str(scope),
            "sinceTick": max(0, int(since_tick)),
            "maxPointsPerUnit": max(1, int(max_points_per_unit)),
            "maxEvents": max(0, int(max_events)),
            "includeEvents": bool(include_events),
        }
        if unit_ids is not None:
            params["unitIds"] = [int(uid) for uid in unit_ids]
        if clear:
            params["clear"] = True
        return self.call("memory.trails", params)

    def get_hotkeys(self) -> dict[str, Any]:
        return self.call("hotkeys.get")

    def set_hotkeys(
        self,
        *,
        preset: str | None = None,
        bindings: Mapping[str, str | int] | None = None,
        save: bool = False,
        file: str | None = None,
    ) -> dict[str, Any]:
        params: dict[str, Any] = {"save": bool(save)}
        if preset:
            params["preset"] = str(preset)
        if bindings:
            params["bindings"] = dict(bindings)
        if file:
            params["file"] = str(file)
        return self.call("hotkeys.set", params)

    def get_overlay_config(self) -> dict[str, Any]:
        return self.call("overlay.getConfig")

    def set_overlay_config(
        self,
        *,
        waypoint_overlay: bool | None = None,
        lookahead_ticks: int | None = None,
        attack_range_rings: bool | None = None,
        sight_range_rings: bool | None = None,
        ring_scope: str | None = None,
        astar_paths: bool | None = None,
    ) -> dict[str, Any]:
        params: dict[str, Any] = {}
        if waypoint_overlay is not None:
            params["waypointOverlay"] = bool(waypoint_overlay)
        if lookahead_ticks is not None:
            params["lookaheadTicks"] = int(lookahead_ticks)
        if attack_range_rings is not None:
            params["attackRangeRings"] = bool(attack_range_rings)
        if sight_range_rings is not None:
            params["sightRangeRings"] = bool(sight_range_rings)
        if ring_scope is not None:
            params["ringScope"] = str(ring_scope)
        if astar_paths is not None:
            params["astarPaths"] = bool(astar_paths)
        return self.call("overlay.setConfig", params)

    def capture_hash(
        self,
        include_dump: bool = False,
        include_sidecar: bool = False,
        timeout: float = 30.0,
    ) -> dict[str, Any]:
        params: dict[str, Any] = {}
        if include_dump:
            params["includeDump"] = True
        if include_sidecar:
            params["includeSidecar"] = True
        return self.call("hash.capture", params, timeout=timeout)

    def export_replay(self, path: str | None = None, end_tick: int = 0) -> dict[str, Any]:
        params: dict[str, Any] = {}
        if path:
            params["path"] = path
        if end_tick > 0:
            params["endTick"] = int(end_tick)
        return self.call("replay.exportMovie", params)

    def import_replay(
        self,
        path: str,
        *,
        output_path: str | None = None,
        player_team: int | None = None,
        include_all_teams: bool = False,
        include_system_commands: bool = False,
        load_into_agent: bool = True,
        run_lint: bool = False,
        include_movie: bool = True,
        timeout: float = 30.0,
    ) -> dict[str, Any]:
        params: dict[str, Any] = {
            "path": str(path),
            "includeAllTeams": bool(include_all_teams),
            "includeSystemCommands": bool(include_system_commands),
            "loadIntoAgent": bool(load_into_agent),
            "runLint": bool(run_lint),
            "includeMovie": bool(include_movie),
        }
        if output_path:
            params["outputPath"] = str(output_path)
        if player_team is not None:
            params["playerTeam"] = int(player_team)
        return self.call("replay.import", params, timeout=timeout)

    def abort_export(self) -> dict[str, Any]:
        return self.call("replay.abortExport")
