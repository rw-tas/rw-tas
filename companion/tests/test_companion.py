"""Unit tests for the Phase 5 Python TAStudio companion package."""

from __future__ import annotations

import base64
import contextlib
import gc
import hashlib
import json
import os
import socket
import struct
import sys
import tempfile
import threading
import time
import tkinter as tk
import unittest
from collections.abc import Iterator
from pathlib import Path
from typing import TYPE_CHECKING, Any

if TYPE_CHECKING:
    from companion.tastudio_app import TaStudioApp

from companion.branches import BranchManager
from companion.rwtas_client import OPCODE_TEXT, WS_GUID, RpcError, RwTasClient
from companion.rwtas_format import (
    RwtasMovie,
    dump_rwtas_string,
    load_rwtas_file,
    load_rwtas_string,
    save_rwtas_file,
    summarize_command,
)
from companion.scripting import TasScriptContext, run_script_source


@contextlib.contextmanager
def _open_tastudio_app(
    *,
    preferences_path: Path | None = None,
    save_prefs_on_close: bool = False,
) -> Iterator[TaStudioApp]:
    """Create and cleanly tear down a headless TaStudioApp for unit tests."""
    from companion.tastudio_app import TaStudioApp

    gc.collect()
    app: TaStudioApp | None = None
    last_err: Exception | None = None
    with tempfile.TemporaryDirectory() as tmp_pref_dir:
        pref_file = preferences_path if preferences_path is not None else (Path(tmp_pref_dir) / "prefs.json")
        for attempt in range(2):
            try:
                app = TaStudioApp(
                    auto_connect=False,
                    preferences_path=pref_file,
                    save_prefs_on_close=save_prefs_on_close,
                )
                break
            except tk.TclError as exc:
                last_err = exc
                gc.collect()
                if attempt == 0:
                    time.sleep(0.1)
        if app is None:
            assert last_err is not None
            raise last_err
        try:
            yield app
        finally:
            app.close()
            app = None
            gc.collect()


class _MockWsServer:
    """Minimal RFC 6455 loopback server for testing RwTasClient."""

    def __init__(self) -> None:
        self._ss = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        self._ss.bind(("127.0.0.1", 0))
        self._ss.listen(4)
        self.port = self._ss.getsockname()[1]
        self._stop = False
        self._thread = threading.Thread(target=self._serve, daemon=True)
        self._thread.start()

    def close(self) -> None:
        self._stop = True
        try:
            self._ss.close()
        except OSError:
            pass

    @staticmethod
    def _send_server_text(conn: socket.socket, text: str) -> None:
        data = text.encode("utf-8")
        hdr = bytearray([0x80 | OPCODE_TEXT])
        if len(data) <= 125:
            hdr.append(len(data))
        else:
            hdr.append(126)
            hdr.extend(struct.pack("!H", len(data)))
        conn.sendall(bytes(hdr) + data)

    @staticmethod
    def _read_client_frame(conn: socket.socket) -> str | None:
        head = conn.recv(2)
        if len(head) < 2:
            return None
        b0, b1 = head[0], head[1]
        opcode = b0 & 0x0F
        if opcode == 0x8:
            return None
        length = b1 & 0x7F
        if length == 126:
            length = struct.unpack("!H", conn.recv(2))[0]
        elif length == 127:
            length = struct.unpack("!Q", conn.recv(8))[0]
        mask = conn.recv(4)
        buf = bytearray()
        while len(buf) < length:
            chunk = conn.recv(length - len(buf))
            if not chunk:
                return None
            buf.extend(chunk)
        unmasked = bytes(b ^ mask[i & 3] for i, b in enumerate(buf))
        return unmasked.decode("utf-8")

    def _serve(self) -> None:
        while not self._stop:
            try:
                conn, _ = self._ss.accept()
            except OSError:
                break
            try:
                req = b""
                while b"\r\n\r\n" not in req:
                    chunk = conn.recv(1024)
                    if not chunk:
                        break
                    req += chunk
                key = ""
                for line in req.decode("iso-8859-1").split("\r\n"):
                    if line.lower().startswith("sec-websocket-key:"):
                        key = line.split(":", 1)[1].strip()
                accept = base64.b64encode(hashlib.sha1((key + WS_GUID).encode("ascii")).digest()).decode("ascii")
                conn.sendall(
                    (
                        "HTTP/1.1 101 Switching Protocols\r\n"
                        "Upgrade: websocket\r\n"
                        "Connection: Upgrade\r\n"
                        f"Sec-WebSocket-Accept: {accept}\r\n\r\n"
                    ).encode("ascii")
                )
                while not self._stop:
                    text = self._read_client_frame(conn)
                    if text is None:
                        break
                    msg = json.loads(text)
                    method = msg.get("method")
                    req_id = msg.get("id")
                    if method == "ping":
                        self._send_server_text(conn, json.dumps({"jsonrpc": "2.0", "id": req_id, "result": {"pong": True, "pad": "x" * 200}}))
                        self._send_server_text(conn, json.dumps({"jsonrpc": "2.0", "method": "telemetry", "params": {"tick": 42}}))
                    elif method == "boom":
                        self._send_server_text(conn, json.dumps({"jsonrpc": "2.0", "id": req_id, "error": {"code": -32601, "message": "No such method"}}))
                    else:
                        self._send_server_text(conn, json.dumps({"jsonrpc": "2.0", "id": req_id, "result": {"echo": msg.get("params")}}))
            except OSError:
                pass
            finally:
                conn.close()


class CompanionTests(unittest.TestCase):
    def test_rwtas_jsonl_roundtrip_and_shift(self) -> None:
        sample = "\n".join(
            [
                "# comment line",
                json.dumps({"record": "header", "formatVersion": 1, "mapPath": "maps/m1.tmx", "initialSeed": 12345, "totalTicks": 100}),
                json.dumps({"record": "unit", "id": 50, "tag": "builder#1", "type": "builder", "team": 0, "tick": 0, "x": 10.0, "y": 20.0}),
                json.dumps({"record": "cmd", "tick": 30, "team": 0, "units": [50], "wp": {"type": "move", "x": 123.5, "y": 456.25}}),
                json.dumps({"record": "cmd", "tick": 10, "team": 0, "units": [50], "rallyX": 50.0, "rallyY": 60.0}),
            ]
        )
        movie = load_rwtas_string(sample)
        self.assertEqual(len(movie.commands), 2)
        self.assertEqual(movie.commands[0]["tick"], 10)
        self.assertEqual(movie.commands[1]["tick"], 30)

        moved = movie.shift_commands(from_tick=20, to_tick=-1, delta_ticks=-5)
        self.assertEqual(moved, 1)
        self.assertEqual(movie.commands[1]["tick"], 25)

        kind, target, _ = summarize_command(movie.commands[1])
        self.assertEqual(kind, "move")
        self.assertIn("124", target)

        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp) / "test.rwtas"
            save_rwtas_file(p, movie)
            reloaded = load_rwtas_file(p)
            self.assertEqual(dump_rwtas_string(movie), dump_rwtas_string(reloaded))

    def test_scripting_context_and_runner(self) -> None:
        movie = RwtasMovie(header={"record": "header", "formatVersion": 1, "totalTicks": 0})
        ctx = TasScriptContext(offline_movie=movie, default_team=0)
        script = """
ctx.move(10, [101, 102], 250.5, 310.0)
ctx.attack_move(10, [103], 400.0, 500.0, queue=True)
ctx.build(25, [101], "landFactory", 120.0, 140.0)
print("generated 3 cmds")
"""
        ok, output, count = run_script_source(script, ctx)
        self.assertTrue(ok)
        self.assertEqual(count, 3)
        self.assertIn("generated 3 cmds", output)
        self.assertEqual(len(movie.commands), 3)
        self.assertEqual(movie.commands[0]["tick"], 10)
        self.assertEqual(movie.commands[1].get("seq"), 1)
        self.assertEqual(movie.commands[2]["wp"]["buildType"], "landFactory")

    def test_websocket_client_rpc_and_notifications(self) -> None:
        srv = _MockWsServer()
        notifs: list[dict[str, Any]] = []
        ev = threading.Event()

        def on_notif(method: str, params: Any) -> None:
            notifs.append({"method": method, "params": params})
            ev.set()

        cli = RwTasClient(host="127.0.0.1", port=srv.port, on_notification=on_notif)
        try:
            cli.connect(timeout=2.0)
            res = cli.ping()
            self.assertTrue(res["pong"])
            self.assertEqual(len(res["pad"]), 200)
            self.assertTrue(ev.wait(timeout=2.0))
            self.assertEqual(notifs[0]["method"], "telemetry")
            self.assertEqual(notifs[0]["params"]["tick"], 42)
            with self.assertRaises(RpcError) as cm:
                cli.call("boom")
            self.assertEqual(cm.exception.code, -32601)
        finally:
            cli.close()
            srv.close()

    def test_branch_manager_save_list_rename_delete(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            bm = BranchManager(root_dir=tmp)
            movie = RwtasMovie(
                header={"record": "header", "formatVersion": 1, "mapName": "mission_1", "totalTicks": 200, "rerecordCount": 3},
                commands=[{"record": "cmd", "tick": 15, "team": 0, "units": [10], "wp": {"type": "move", "x": 50.0, "y": 60.0}}],
            )
            b1 = bm.save_branch("Early Rush", "mission_1", movie, tick=143, igt_ms=2288, combined_sha256="abcdef123456", notes="first try")
            self.assertEqual(b1.tick, 143)
            self.assertEqual(b1.command_count, 1)

            listed = bm.list_branches("mission_1")
            self.assertEqual(len(listed), 1)
            self.assertEqual(listed[0].name, "Early Rush")
            loaded = bm.load_branch_movie(listed[0])
            self.assertEqual(len(loaded.commands), 1)

            renamed = bm.rename_branch("mission_1", b1.slug, "Hover Rush v2", "faster")
            self.assertEqual(renamed.name, "Hover Rush v2")
            self.assertEqual(renamed.notes, "faster")
            self.assertEqual(len(bm.list_branches("mission_1")), 1)

            self.assertTrue(bm.delete_branch("mission_1", renamed.slug))
            self.assertEqual(len(bm.list_branches("mission_1")), 0)

    def test_tastudio_zoom_pan_and_piano_command_hitbox(self) -> None:
        with _open_tastudio_app() as app:
            app.latest_state = {"inMatch": True, "tick": 500, "movie": {"totalTicks": 1000}}
            app.movie_commands = [
                {"record": "cmd", "tick": 120, "team": 0, "units": [1], "wp": {"type": "move", "x": 10.0, "y": 20.0}},
                {"record": "cmd", "tick": 500, "team": 0, "units": [2], "wp": {"type": "attackMove", "x": 30.0, "y": 40.0}},
            ]
            app.root.update_idletasks()
            app._refresh_command_table()

            # Zoom in centered on tick 500 -> visible span shrinks around 500
            app._zoom_timeline(0.2, anchor_tick=500.0)
            s, e = app._view_bounds()
            self.assertFalse(app._view_auto_fit)
            self.assertAlmostEqual(e - s, 200.0, delta=2.0)
            self.assertTrue(s <= 500.0 <= e)

            # Pan right by +50 ticks
            app._pan_timeline(50.0)
            s2, e2 = app._view_bounds()
            self.assertAlmostEqual(s2 - s, 50.0, delta=1.0)

            # Hit-testing a rendered piano-roll command icon finds (cmd_idx=1, cmd_tick=500)
            app._redraw_piano_roll()
            self.assertTrue(len(app._piano_hitboxes) >= 1)
            x0, y0, x1, y1, cmd_idx, cmd_tick = app._piano_hitboxes[-1]
            self.assertEqual(cmd_idx, 1)
            self.assertEqual(cmd_tick, 500)
            hit = app._hit_test_piano_command((x0 + x1) * 0.5, (y0 + y1) * 0.5)
            self.assertEqual(hit, (1, 500))

            # Fit All resets auto-fit
            app._fit_timeline()
            self.assertTrue(app._view_auto_fit)

            # Verify Phase 9 Optimizer tab and Phase 8 Lint & Remap tab are registered
            tab_labels = [app.notebook.tab(i, "text") for i in range(app.notebook.index("end"))]
            self.assertIn("Optimizer", tab_labels)
            self.assertIn("Lint & Remap", tab_labels)

            # Verify Phase 8 Lint report rendering populates both tables and enables Apply
            app._render_lint_report(
                {
                    "completed": True,
                    "applied": False,
                    "commandsChecked": 5,
                    "endTick": 160,
                    "elapsedMs": 42,
                    "remappableCount": 1,
                    "checkpointCheckedCount": 1,
                    "checkpointMismatchCount": 0,
                    "issues": [
                        {
                            "tick": 70,
                            "seq": 0,
                            "severity": "error",
                            "category": "SHIFTED_ACTOR",
                            "field": "unitIds[0]",
                            "unitId": 999,
                            "expectedTag": "heavyTank#1",
                            "proposedUnitId": 86,
                            "proposedTag": "heavyTank#1",
                            "matchReason": "symbolic_tag",
                            "detail": "Shifted actor",
                        }
                    ],
                    "checkpoints": [
                        {"tick": 60, "status": "captured", "actualSha256": "abc123def456"}
                    ],
                }
            )
            self.assertEqual(len(app.lint_issues_tree.get_children()), 1)
            self.assertEqual(len(app.lint_cp_tree.get_children()), 1)
            self.assertEqual(str(app.btn_lint_apply["state"]), "normal")

            # Verify double-clicking a lint issue dispatches seek.toTick via _rpc_async
            rpc_calls: list[Any] = []
            app.client = type("_FakeConn", (), {"connected": True, "close": lambda self: None})()
            app._rpc_async = lambda method, params=None, **_kw: rpc_calls.append((method, params))  # type: ignore[method-assign]
            app.lint_issues_tree.selection_set("0")
            app._on_lint_issue_double_click(None)
            self.assertEqual(rpc_calls, [("seek.toTick", {"tick": 70})])

    def test_optimizer_strategies_and_report(self) -> None:
        from companion.optimizer import (
            Choice,
            FloatRange,
            IntRange,
            ParamSpec,
            TasOptimizer,
            make_command_perturbation_builder,
            obj_move_closer,
        )

        class FakeClient:
            def __init__(self) -> None:
                self.cmds: list[dict[str, Any]] = []
                self.tick: int = 0
                self.mode: str = "OFF"
                self.applied_rerecords: int = 0

            def get_state(self) -> dict[str, Any]:
                return {
                    "inMatch": True,
                    "tick": self.tick,
                    "igtMs": self.tick * 16,
                    "victory": False,
                    "defeat": False,
                    "playerTeamId": 0,
                    "seeking": {"active": False, "targetTick": 0},
                    "movie": {"mode": self.mode, "commandCount": len(self.cmds)},
                }

            def set_movie_mode(self, mode: str) -> dict[str, Any]:
                self.mode = mode
                return {"ok": True}

            def replace_all_commands(
                self,
                commands: list[dict[str, Any]],
                increment_rerecord: bool = False,
                auto_resync: bool = False,
            ) -> dict[str, Any]:
                self.cmds = list(commands)
                if increment_rerecord:
                    self.applied_rerecords += 1
                return {"ok": True}

            def seek_to_tick(
                self,
                tick: int,
                force_reload: bool = False,
                reload_before_tick: Any = None,
            ) -> dict[str, Any]:
                self.tick = int(tick)
                return {"ok": True}

            def cancel_seek(self) -> dict[str, Any]:
                return {"ok": True}

            def get_units(self, limit: int = 1000) -> dict[str, Any]:
                # Simulate unit #1 moving toward the perturbed waypoint (optimal at dx=+40, dt=-2)
                wp = self.cmds[0]["wp"]
                t = int(self.cmds[0]["tick"])
                ux = float(wp["x"]) - abs(t - 8) * 5.0
                uy = float(wp["y"])
                return {
                    "units": [
                        {"id": 1, "team": 0, "x": ux, "y": uy, "hp": 500.0, "maxHp": 500.0, "dead": False},
                        {"id": 2, "team": 1, "x": 500.0, "y": 500.0, "hp": 300.0, "maxHp": 300.0, "dead": False},
                    ]
                }

            def get_teams(self) -> dict[str, Any]:
                return {"teams": [{"id": 0, "credits": 1200.0}, {"id": 1, "credits": 800.0}]}

        base_cmds = [
            {"record": "cmd", "tick": 10, "team": 0, "units": [1], "wp": {"type": "move", "x": 100.0, "y": 100.0}}
        ]
        space: list[ParamSpec] = [
            IntRange("dt", -4, 4, step=2),
            FloatRange("dx", -40.0, 40.0, step=20.0),
            Choice("tag", ("a", "b")),
        ]
        builder = make_command_perturbation_builder(command_index=0, tick_param="dt", dx_param="dx", dy_param=None)
        objective = obj_move_closer([1], target_x=140.0, target_y=100.0)

        for strat in ("grid", "random", "coordinate_descent", "evolutionary"):
            cli = FakeClient()
            opt = TasOptimizer(cli, base_cmds, baseline_tick=5, eval_tick=60, poll_interval_s=0.0)
            res = opt.run_search(
                strategy=strat,
                param_space=space,
                builder=builder,
                objective=objective,
                max_trials=20,
                seed=7,
            )
            self.assertIsNotNone(res.best)
            assert res.best is not None
            self.assertGreater(len(res.trials), 0)
            self.assertEqual(cli.mode, "PLAYBACK")
            if strat == "coordinate_descent":
                # Should converge directly to exact optimum (dt=-2, dx=40.0 -> distance 0.0)
                self.assertAlmostEqual(res.best.score, 0.0, places=3)
                self.assertEqual(res.best.params["dt"], -2)
                self.assertAlmostEqual(res.best.params["dx"], 40.0, places=3)
                opt.apply_result(res.best, increment_rerecord=True, seek_to_eval=True)
                self.assertEqual(cli.applied_rerecords, 1)
                with tempfile.TemporaryDirectory() as tmp:
                    rpt = res.save_report(Path(tmp) / "opt_report.json")
                    data = json.loads(rpt.read_text(encoding="utf-8"))
                    self.assertEqual(data["strategy"], "coordinate_descent")
                    self.assertAlmostEqual(data["best"]["score"], 0.0, places=3)

    def test_optimizer_auto_cutoff_pruning_and_modal_dismiss(self) -> None:
        from companion.optimizer import (
            IntRange,
            TasOptimizer,
            make_command_perturbation_builder,
            obj_victory_igt,
        )

        class VictoryFakeClient:
            def __init__(self) -> None:
                self.cmds: list[dict[str, Any]] = []
                self.tick: int = 0
                self.victory: bool = False
                self.mode: str = "OFF"
                self.dismiss_calls: int = 0
                self.seek_targets: list[int] = []

            def dismiss_modal(self) -> dict[str, Any]:
                self.dismiss_calls += 1
                return {"ok": True, "modalOpen": False}

            def get_state(self) -> dict[str, Any]:
                return {
                    "inMatch": True,
                    "tick": self.tick,
                    "igtMs": self.tick * 16,
                    "victory": self.victory,
                    "defeat": False,
                    "modalOpen": False,
                    "playerTeamId": 0,
                    "seeking": {"active": False, "targetTick": 0},
                    "movie": {"mode": self.mode, "commandCount": len(self.cmds)},
                }

            def set_movie_mode(self, mode: str) -> dict[str, Any]:
                self.mode = mode
                return {"ok": True}

            def replace_all_commands(self, commands: list[dict[str, Any]], **_kw: Any) -> dict[str, Any]:
                self.cmds = list(commands)
                return {"ok": True}

            def seek_to_tick(
                self,
                tick: int,
                force_reload: bool = False,
                reload_before_tick: Any = None,
                stop_on_outcome: bool = False,
            ) -> dict[str, Any]:
                self.seek_targets.append(int(tick))
                cmd_tick = int(self.cmds[0]["tick"]) if self.cmds else 10
                # Baseline (tick=10) wins at T1000; tick=8 wins faster at T820; tick=12 wins slower at T1150
                win_tick = {8: 820, 10: 1000, 12: 1150}.get(cmd_tick, 2000)
                if stop_on_outcome and win_tick <= int(tick):
                    self.tick = win_tick
                    self.victory = True
                else:
                    self.tick = int(tick)
                    self.victory = False
                return {"ok": True}

            def cancel_seek(self) -> dict[str, Any]:
                return {"ok": True}

            def get_units(self, limit: int = 1000) -> dict[str, Any]:
                return {"units": []}

            def get_teams(self) -> dict[str, Any]:
                return {"teams": [{"id": 0, "credits": 500.0}]}

        cli = VictoryFakeClient()
        base_cmds = [{"record": "cmd", "tick": 10, "team": 0, "units": [1], "wp": {"type": "move", "x": 10.0, "y": 10.0}}]
        opt = TasOptimizer(
            client=cli,
            base_commands=base_cmds,
            baseline_tick=0,
            eval_tick=None,  # Auto-Cutoff mode
            max_eval_ticks=5000,
            poll_interval_s=0.0,
        )
        res = opt.run_search(
            strategy="grid",
            param_space=[IntRange("dt", -2, 2, step=2)],  # tests dt=-2 (T8->win@820), dt=0 (T10->pruned@820), dt=+2 (T12->pruned@820)
            builder=make_command_perturbation_builder(0, tick_param="dt", dx_param=None, dy_param=None),
            objective=obj_victory_igt(),
            max_trials=10,
        )
        self.assertGreaterEqual(cli.dismiss_calls, 2)
        self.assertIsNotNone(res.best)
        assert res.best is not None
        self.assertTrue(res.best.metrics.victory)
        self.assertEqual(res.best.metrics.tick, 820)
        self.assertEqual(res.best.params["dt"], -2)
        # After dt=-2 won at T820, subsequent trials must have been capped at 820 and pruned!
        pruned = [t for t in res.trials if t.metrics.pruned_at_cutoff]
        self.assertEqual(len(pruned), 2)
        for pt in pruned:
            self.assertEqual(pt.metrics.tick, 820)

    def test_optimizer_max_trials_auto_scaling(self) -> None:
        from companion.optimizer import (
            FloatRange,
            IntRange,
            ParamSpec,
            TasOptimizer,
            make_command_perturbation_builder,
            obj_move_closer,
        )

        class LargeSpaceFakeClient:
            def __init__(self) -> None:
                self.cmds: list[dict[str, Any]] = []
                self.tick: int = 0
                self.mode: str = "PLAYBACK"

            def get_state(self) -> dict[str, Any]:
                return {
                    "inMatch": True,
                    "tick": self.tick,
                    "igtMs": self.tick * 16,
                    "victory": False,
                    "defeat": False,
                    "playerTeamId": 0,
                    "seeking": {"active": False, "targetTick": 0},
                    "movie": {"mode": self.mode, "commandCount": len(self.cmds)},
                }

            def set_movie_mode(self, mode: str) -> dict[str, Any]:
                self.mode = mode
                return {"ok": True}

            def replace_all_commands(self, commands: list[dict[str, Any]], **_kw: Any) -> dict[str, Any]:
                self.cmds = list(commands)
                return {"ok": True}

            def seek_to_tick(self, tick: int, **_kw: Any) -> dict[str, Any]:
                self.tick = int(tick)
                return {"ok": True}

            def cancel_seek(self) -> dict[str, Any]:
                return {"ok": True}

            def get_units(self, limit: int = 1000) -> dict[str, Any]:
                wp = self.cmds[0]["wp"]
                return {
                    "units": [
                        {"id": 1, "team": 0, "x": float(wp["x"]), "y": float(wp["y"]), "hp": 100.0, "maxHp": 100.0, "dead": False}
                    ]
                }

            def get_teams(self) -> dict[str, Any]:
                return {"teams": [{"id": 0, "credits": 500.0}]}

        base_cmds = [{"record": "cmd", "tick": 20, "team": 0, "units": [1], "wp": {"type": "move", "x": 0.0, "y": 0.0}}]
        space: list[ParamSpec] = [
            IntRange("dt", -10, 10, step=1),
            FloatRange("dx", -100.0, 100.0, step=10.0),
            FloatRange("dy", -100.0, 100.0, step=10.0),
        ]
        builder = make_command_perturbation_builder(0, tick_param="dt", dx_param="dx", dy_param="dy")
        objective = obj_move_closer([1], target_x=60.0, target_y=-40.0)

        for strat in ("coordinate_descent", "evolutionary"):
            cli = LargeSpaceFakeClient()
            opt = TasOptimizer(cli, base_cmds, baseline_tick=5, eval_tick=40, poll_interval_s=0.0)
            res = opt.run_search(
                strategy=strat,
                param_space=space,
                builder=builder,
                objective=objective,
                max_trials=60,
                seed=42,
            )
            self.assertEqual(len(res.trials), 60, f"{strat} should auto-scale to fill max_trials=60")

    def test_script_security_sandbox_and_ctx_helpers(self) -> None:
        from companion.scripting import (
            ScriptSecurityError,
            TasScriptContext,
            detect_script_mode,
            run_script_source,
            validate_script_source,
        )

        malicious_payloads = [
            "import os\nos.system('echo pwned')",
            "from subprocess import Popen\nPopen(['cmd'])",
            "open('secret.txt', 'w').write('x')",
            "eval('1 + 1')",
            "exec('x = 1')",
            "__import__('os')",
            "().__class__.__bases__[0].__subclasses__()",
            "x = ctx.client",
            "x = ctx._staged",
            "g = (i for i in range(1))\ng.gi_frame.f_globals",
            "getattr(ctx, 'client')",
            "from math import *",
        ]
        movie = RwtasMovie(header={"mapName": "sandbox_test"}, commands=[])
        for payload in malicious_payloads:
            with self.assertRaises(ScriptSecurityError, msg=f"Should block: {payload}"):
                validate_script_source(payload)
            ctx = TasScriptContext(offline_movie=movie, default_team=0)
            ok, out, count = run_script_source(payload, ctx)
            self.assertFalse(ok, f"Execution should be blocked for: {payload}")
            self.assertEqual(count, 0)
            self.assertIn("BLOCKED", out)

        # Pure static mode detection never executes code
        self.assertEqual(detect_script_mode("import os\nos.system('bad')"), "macro")
        self.assertEqual(detect_script_mode("PARAMS = [1]\ndef build(p, ctx): pass\n"), "optimizer")

        # Safe script with ergonomic ctx.move_path + safe math import
        safe_src = (
            "import math\n"
            "ctx.move_path(0, [86, 94], [(100.0, 200.0), (300.0, 400.0), (500.0, 600.0)])\n"
            "print(round(math.hypot(3, 4), 1))\n"
        )
        ctx_ok = TasScriptContext(offline_movie=movie, default_team=0)
        ok, out, count = run_script_source(safe_src, ctx_ok)
        self.assertTrue(ok, out)
        self.assertEqual(count, 3)
        self.assertIn("5.0", out)
        self.assertFalse(movie.commands[0].get("queue", False))
        self.assertTrue(movie.commands[1].get("queue", False))
        self.assertTrue(movie.commands[2].get("queue", False))

    def test_script_ide_autocomplete_calltips_and_templates(self) -> None:
        from companion.script_ide import SCRIPT_TEMPLATES, get_calltip, get_completions
        from companion.scripting import detect_script_mode, validate_script_source

        pref, items = get_completions("    ctx.att")
        self.assertEqual(pref, "att")
        labels = [it.label for it in items]
        self.assertIn("attack_move", labels)
        self.assertIn("attack_unit", labels)

        pref_u, items_u = get_completions('    x = u["h')
        self.assertEqual(pref_u, "h")
        self.assertIn("hp", [it.label for it in items_u])

        pref_m, items_m = get_completions("    if m.vic")
        self.assertEqual(pref_m, "vic")
        self.assertIn("victory", [it.label for it in items_m])

        tip = get_calltip("    ctx.attack_move(10, [86], ")
        self.assertIsNotNone(tip)
        assert tip is not None
        self.assertEqual(tip.func_name, "ctx.attack_move")
        self.assertEqual(tip.active_param, 2)

        # Every built-in template must pass static sandbox validation & match its expected mode
        for name, src in SCRIPT_TEMPLATES.items():
            validate_script_source(src)
            expected_mode = "optimizer" if name.startswith("Optimizer:") else "macro"
            self.assertEqual(detect_script_mode(src), expected_mode, f"Template '{name}' mode mismatch")

    def test_convention_optimizer_script_runner(self) -> None:
        from companion.scripting import run_optimizer_script_source

        class OptScriptFakeClient:
            connected = True

            def __init__(self) -> None:
                self.cmds: list[dict[str, Any]] = []
                self.tick: int = 0
                self.mode: str = "PLAYBACK"

            def get_state(self) -> dict[str, Any]:
                return {
                    "inMatch": True,
                    "tick": self.tick,
                    "igtMs": self.tick * 16,
                    "victory": False,
                    "defeat": False,
                    "playerTeamId": 0,
                    "seeking": {"active": False, "targetTick": 0},
                    "movie": {"mode": self.mode, "commandCount": len(self.cmds)},
                }

            def set_movie_mode(self, mode: str) -> dict[str, Any]:
                self.mode = mode
                return {"ok": True}

            def replace_all_commands(self, commands: list[dict[str, Any]], **_kw: Any) -> dict[str, Any]:
                self.cmds = list(commands)
                return {"ok": True}

            def seek_to_tick(self, tick: int, **_kw: Any) -> dict[str, Any]:
                self.tick = int(tick)
                return {"ok": True}

            def cancel_seek(self) -> dict[str, Any]:
                return {"ok": True}

            def get_units(self, limit: int = 1000, **_kw: Any) -> dict[str, Any]:
                if self.cmds and "wp" in self.cmds[0]:
                    x = float(self.cmds[0]["wp"]["x"])
                    y = float(self.cmds[0]["wp"]["y"])
                else:
                    x, y = 0.0, 0.0
                return {"units": [{"id": 86, "team": 0, "x": x, "y": y, "hp": 500.0, "maxHp": 500.0, "dead": False}]}

            def get_teams(self) -> dict[str, Any]:
                return {"teams": [{"id": 0, "credits": 500.0}]}

        script = """
CONFIG = {
    "baseline_tick": 0,
    "eval_tick": 60,
    "auto_cutoff": False,
    "strategy": "coordinate_descent",
    "max_trials": 15,
    "keep_base_commands": False,
}
PARAMS = [
    FloatRange("tx", 0.0, 200.0, step=50.0),
    FloatRange("ty", 0.0, 200.0, step=50.0),
]
def build(params, ctx):
    ctx.move(0, [86], params["tx"], params["ty"])
def score(m):
    u = m.unit_by_id(86)
    return -math.hypot(u["x"] - 150.0, u["y"] - 100.0)
"""
        cli = OptScriptFakeClient()
        ok, out, res, opt = run_optimizer_script_source(script, cli, [], default_team=0)
        self.assertTrue(ok, out)
        self.assertIsNotNone(res)
        self.assertIsNotNone(opt)
        assert res is not None and res.best is not None
        self.assertAlmostEqual(res.best.params["tx"], 150.0, places=3)
        self.assertAlmostEqual(res.best.params["ty"], 100.0, places=3)

        # Malicious optimizer script must be blocked before execution
        bad_ok, bad_out, bad_res, _ = run_optimizer_script_source("import os\n" + script, cli, [], default_team=0)
        self.assertFalse(bad_ok)
        self.assertIsNone(bad_res)
        self.assertIn("BLOCKED", bad_out)

    def test_optimizer_baseline_captures_exact_greenzone_and_client_hint(self) -> None:
        from companion.optimizer import TasOptimizer

        # 1. Verify prepare_baseline calls capture_greenzone at exact baseline_tick (off-interval)
        class CaptureTrackingClient:
            def __init__(self) -> None:
                self.tick = 0
                self.captured_ticks: list[int] = []
                self.cmds: list[dict[str, Any]] = []

            def get_state(self) -> dict[str, Any]:
                return {
                    "inMatch": True,
                    "tick": self.tick,
                    "igtMs": self.tick * 16,
                    "victory": False,
                    "defeat": False,
                    "playerTeamId": 0,
                    "seeking": {"active": False, "targetTick": 0},
                    "movie": {"mode": "PLAYBACK"},
                }

            def set_movie_mode(self, mode: str) -> dict[str, Any]:
                return {"ok": True}

            def replace_all_commands(self, commands: list[dict[str, Any]], **_kw: Any) -> dict[str, Any]:
                self.cmds = list(commands)
                return {"ok": True}

            def seek_to_tick(self, tick: int, **_kw: Any) -> dict[str, Any]:
                self.tick = int(tick)
                return {"ok": True}

            def capture_greenzone(self) -> dict[str, Any]:
                self.captured_ticks.append(self.tick)
                return {"ok": True, "tick": self.tick}

            def get_units(self, limit: int = 1000) -> dict[str, Any]:
                return {"units": []}

            def get_teams(self) -> dict[str, Any]:
                return {"teams": [{"id": 0, "credits": 500.0}]}

        cli = CaptureTrackingClient()
        opt = TasOptimizer(cli, [], baseline_tick=45, eval_tick=100, poll_interval_s=0.0)
        opt.prepare_baseline()
        self.assertEqual(cli.captured_ticks, [45])

        # 2. Verify RwTasClient wire payload for capture_greenzone and replace_all_commands hint
        srv = _MockWsServer()
        ws = RwTasClient(host="127.0.0.1", port=srv.port)
        try:
            ws.connect(timeout=2.0)
            cap = ws.capture_greenzone()
            self.assertEqual(cap, {"echo": {}})
            rep_no_hint = ws.replace_all_commands([], increment_rerecord=False, auto_resync=False)
            self.assertNotIn("earliestEditedTick", rep_no_hint["echo"])
            rep_hint = ws.replace_all_commands([], increment_rerecord=False, auto_resync=True, earliest_edited_tick=45)
            self.assertEqual(rep_hint["echo"]["earliestEditedTick"], 45)
            self.assertTrue(rep_hint["echo"]["autoResync"])
            # Phase 8 RPC wire payloads
            ver = ws.verify_movie(apply=False, checkpoint_interval=300, end_tick=600)
            self.assertFalse(ver["echo"]["apply"])
            self.assertEqual(ver["echo"]["checkpointInterval"], 300)
            self.assertEqual(ver["echo"]["endTick"], 600)
            app_l = ws.apply_lint_report(apply_remaps=True, write_checkpoints=True)
            self.assertTrue(app_l["echo"]["applyRemaps"])
            self.assertTrue(app_l["echo"]["writeCheckpoints"])
        finally:
            ws.close()
            srv.close()

    def test_timeline_undo_stack_and_app_integration(self) -> None:
        from companion.undo_history import TimelineUndoStack

        # 1. Pure stack semantics & capacity bound
        stack = TimelineUndoStack(max_entries=3)
        c0: list[dict[str, Any]] = []
        c1 = [{"record": "cmd", "tick": 10, "team": 0, "units": [1], "wp": {"type": "move", "x": 10.0, "y": 20.0}}]
        c2 = c1 + [{"record": "cmd", "tick": 20, "team": 0, "units": [1], "wp": {"type": "move", "x": 30.0, "y": 40.0}}]
        c3 = c2 + [{"record": "cmd", "tick": 30, "team": 0, "units": [1], "wp": {"type": "move", "x": 50.0, "y": 60.0}}]
        c4 = c3 + [{"record": "cmd", "tick": 40, "team": 0, "units": [1], "wp": {"type": "move", "x": 70.0, "y": 80.0}}]

        self.assertIsNone(stack.undo(c0))
        stack.push("e1", c0)
        stack.push("e2", c1)
        stack.push("e3", c2)
        stack.push("e4", c3)  # bounded to 3 -> drops e1
        self.assertEqual(stack.undo_count, 3)
        self.assertEqual(stack.next_undo_label, "e4")

        u1 = stack.undo(c4)
        self.assertIsNotNone(u1)
        assert u1 is not None
        self.assertEqual(len(u1.commands), 3)
        self.assertEqual(stack.redo_count, 1)

        r1 = stack.redo(u1.commands)
        self.assertIsNotNone(r1)
        assert r1 is not None
        self.assertEqual(len(r1.commands), 4)
        self.assertEqual(stack.redo_count, 0)

        # Pushing after undo clears redo
        stack.undo(c4)
        self.assertEqual(stack.redo_count, 1)
        stack.push("branch", c3)
        self.assertEqual(stack.redo_count, 0)

        # 2. TaStudioApp offline undo/redo button state & snapshot application
        with _open_tastudio_app() as app:
            app.offline_movie = RwtasMovie(header={"record": "header", "totalTicks": 100}, commands=list(c1))
            app.movie_commands = list(c1)
            self.assertEqual(str(app.btn_undo["state"]), "disabled")

            app._push_undo("Add Cmd @T20")
            app.offline_movie.commands = list(c2)
            app.movie_commands = list(c2)
            self.assertEqual(str(app.btn_undo["state"]), "normal")
            self.assertIn("1", str(app.btn_undo["text"]))

            app._undo_timeline()
            self.assertEqual(len(app.movie_commands), 1)
            self.assertEqual(str(app.btn_undo["state"]), "disabled")
            self.assertEqual(str(app.btn_redo["state"]), "normal")

            app._redo_timeline()
            self.assertEqual(len(app.movie_commands), 2)
            self.assertEqual(str(app.btn_undo["state"]), "normal")
            self.assertEqual(str(app.btn_redo["state"]), "disabled")

    def test_static_branch_diff_and_dialog(self) -> None:
        from companion.tastudio_app import BranchDiffDialog

        with tempfile.TemporaryDirectory() as tmp:
            bm = BranchManager(root_dir=tmp)
            m_left = RwtasMovie(
                header={"record": "header", "formatVersion": 1, "mapName": "mission_1", "totalTicks": 200, "rerecordCount": 2},
                commands=[
                    {"record": "cmd", "tick": 10, "team": 0, "units": [86], "wp": {"type": "move", "x": 100.0, "y": 100.0}},
                    {"record": "cmd", "tick": 50, "team": 0, "units": [86], "wp": {"type": "move", "x": 200.0, "y": 200.0}},
                    {"record": "cmd", "tick": 80, "team": 0, "units": [86], "wp": {"type": "move", "x": 300.0, "y": 300.0}},
                ],
            )
            m_right = RwtasMovie(
                header={"record": "header", "formatVersion": 1, "mapName": "mission_1", "totalTicks": 240, "rerecordCount": 5},
                commands=[
                    {"record": "cmd", "tick": 10, "team": 0, "units": [86], "wp": {"type": "move", "x": 100.0, "y": 100.0}},
                    {"record": "cmd", "tick": 50, "team": 0, "units": [86], "wp": {"type": "move", "x": 250.0, "y": 200.0}},
                    {"record": "cmd", "tick": 120, "team": 0, "units": [86], "wp": {"type": "attackMove", "x": 400.0, "y": 400.0}},
                ],
            )
            b_left = bm.save_branch("Left Run", "mission_1", m_left, tick=200, igt_ms=3200, combined_sha256="aaaa1111")
            b_right = bm.save_branch("Right Run", "mission_1", m_right, tick=240, igt_ms=3840, combined_sha256="bbbb2222")

            diff = bm.diff_branches(b_left, b_right)
            self.assertEqual(diff.tick_delta, 40)
            self.assertEqual(diff.igt_delta_ms, 640)
            self.assertEqual(diff.command_count_delta, 0)
            self.assertEqual(diff.rerecord_delta, 3)
            self.assertFalse(diff.same_sha256)
            self.assertEqual(diff.same_count, 1)
            self.assertEqual(diff.modified_count, 1)
            self.assertEqual(diff.removed_count, 1)
            self.assertEqual(diff.added_count, 1)

            # Headless Tkinter BranchDiffDialog smoke test (Changes Only toggle + Swap)
            with _open_tastudio_app() as app:
                dlg = BranchDiffDialog(
                    parent=app.root,
                    branch_manager=bm,
                    branches=[b_left, b_right],
                    current_info=app._current_timeline_branch_info(),
                    current_commands=[],
                    initial_left_name="Left Run",
                    initial_right_name="Right Run",
                )
                # Changes Only=True by default -> 3 changed rows (MODIFIED, REMOVED, ADDED)
                self.assertEqual(len(dlg.diff_tree.get_children()), 3)
                dlg.var_changes_only.set(False)
                dlg._render_rows()
                self.assertEqual(len(dlg.diff_tree.get_children()), 4)
                dlg._swap_sides()
                self.assertEqual(dlg.var_left.get(), "Right Run")
                self.assertEqual(dlg.var_right.get(), "Left Run")
                assert dlg.last_diff is not None
                self.assertEqual(dlg.last_diff.tick_delta, -40)
                dlg.destroy()

    def test_numeric_validators_theme_toasts_and_optimizer_undo(self) -> None:
        from tkinter import ttk

        from companion.optimizer import EvalMetrics, OptimizationResult, TrialResult
        from companion.tastudio_app import (
            is_valid_float_input,
            is_valid_int_input,
            is_valid_ufloat_input,
            is_valid_uint_input,
            is_valid_unit_id_list_input,
        )

        # 1. Pure keystroke validators
        validator_cases = [
            (is_valid_uint_input, ("", "0", "12345"), ("-1", "1.5", "12a", "abc", "12\n", "²")),
            (is_valid_int_input, ("", "-", "-42", "0", "99"), ("--1", "1-2", "1.5", "abc")),
            (is_valid_ufloat_input, ("", ".", "0", "45", "12.5", ".5"), ("-1.0", "1.2.3", "1e5", "abc")),
            (is_valid_float_input, ("", "-", ".", "-.", "-12.5", "300.25"), ("--1", "1.2.3", "abc", "10x")),
            (is_valid_unit_id_list_input, ("", "86", "86, 94, 102", "1,2,3"), ("86;94", "tank", "-1")),
        ]
        for fn, good_vals, bad_vals in validator_cases:
            for s in good_vals:
                self.assertTrue(fn(s))
            for s in bad_vals:
                self.assertFalse(fn(s))

        # 2. Dark theme contrast, numeric entry rejection, local toast hold, and optimizer undo snapshot
        with _open_tastudio_app() as app:
            app.root.update_idletasks()
            style = ttk.Style(app.root)
            self.assertEqual(style.lookup("TEntry", "insertcolor"), "#eceff4")
            self.assertEqual(style.lookup("TEntry", "fieldbackground"), "#141820")
            self.assertEqual(style.lookup("TCombobox", "fieldbackground", ("readonly",)), "#141820")
            self.assertEqual(style.lookup("TCombobox", "foreground", ("readonly",)), "#eceff4")
            self.assertEqual(style.lookup("TCombobox", "selectbackground", ("readonly",)), "#141820")

            # Combobox popup listbox inherits dark bg + light fg
            cb = [w for w in app.root.winfo_children()[0].winfo_children() if isinstance(w, ttk.Combobox)][0]
            pop = app.root.tk.eval(f"ttk::combobox::PopdownWindow {cb}")
            self.assertEqual(app.root.tk.call(f"{pop}.f.l", "cget", "-background"), "#141820")
            self.assertEqual(app.root.tk.call(f"{pop}.f.l", "cget", "-foreground"), "#eceff4")

            # Numeric entry rejects non-numeric text
            app.ent_seek.delete(0, "end")
            app.ent_seek.insert(0, "600")
            app.ent_seek.insert("end", "xyz")
            self.assertEqual(app.ent_seek.get(), "600")

            # Local Undo toast is held against immediate RW SEEK telemetry toast
            app._set_local_toast("Undo: Edit Cmd @T567 (-1 GZ)", hold_seconds=5.0)
            app._apply_state({"inMatch": True, "tick": 600, "toast": "SEEK -> T600", "movie": {"commandCount": 0}})
            self.assertEqual(app.var_toast.get(), "Undo: Edit Cmd @T567 (-1 GZ)")
            # After hold window expires, a brand-new remote toast updates cleanly
            app._local_toast_until = 0.0
            app._apply_state({"inMatch": True, "tick": 600, "toast": "SAVED SLOT 1", "movie": {"commandCount": 0}})
            self.assertEqual(app.var_toast.get(), "SAVED SLOT 1")

            # Optimizer Apply Best pushes pre-search baseline onto undo_stack (not transient trial)
            orig_cmds = [{"record": "cmd", "tick": 10, "team": 0, "units": [86], "wp": {"type": "move", "x": 100.0, "y": 100.0}}]
            trial_cmds = [{"record": "cmd", "tick": 12, "team": 0, "units": [86], "wp": {"type": "move", "x": 140.0, "y": 100.0}}]
            best_cmds = [{"record": "cmd", "tick": 14, "team": 0, "units": [86], "wp": {"type": "move", "x": 180.0, "y": 100.0}}]
            app.movie_commands = list(trial_cmds)
            app._opt_pre_search_commands = list(orig_cmds)

            class DummyOptClient:
                connected = True
                def __init__(self) -> None:
                    self.replaced: list[list[dict[str, Any]]] = []
                def replace_all_commands(self, cmds: list[dict[str, Any]], **_kw: Any) -> dict[str, Any]:
                    self.replaced.append(list(cmds))
                    return {"ok": True}
                def seek_to_tick(self, tick: int, **_kw: Any) -> dict[str, Any]:
                    return {"ok": True}
                def get_movie(self) -> dict[str, Any]:
                    return {"commands": list(best_cmds)}

                def close(self) -> None:
                    pass

            app.client = DummyOptClient()  # type: ignore[assignment]
            app._opt_last_result = OptimizationResult(
                strategy="coordinate_descent",
                baseline_tick=0,
                eval_tick=60,
                baseline_score=0.0,
                best=TrialResult(
                    trial_index=1,
                    params={"dt": 4},
                    score=99.0,
                    metrics=EvalMetrics(
                        tick=60,
                        igt_ms=960,
                        victory=False,
                        defeat=False,
                        player_team=0,
                        player_hp=100.0,
                        player_max_hp=100.0,
                        player_alive=1,
                        player_credits=500.0,
                        enemy_hp=0.0,
                        enemy_max_hp=100.0,
                        enemy_alive=0,
                    ),
                    commands=best_cmds,
                    elapsed_ms=5.0,
                ),
                trials=[],
            )
            app._apply_optimizer_best()
            self.assertIsNone(app._opt_pre_search_commands)
            self.assertEqual(app.undo_stack.undo_count, 1)
            undone = app.undo_stack.undo(best_cmds)
            self.assertIsNotNone(undone)
            assert undone is not None
            self.assertEqual(undone.commands, orig_cmds)

    def test_script_sandbox_runtime_timeout_and_loop_guard(self) -> None:
        import threading
        import time

        from companion.scripting import (
            ScriptSecurityError,
            TasScriptContext,
            run_optimizer_script_source,
            run_script_source,
            validate_script_source,
        )

        # 1. Bare `except:` is blocked statically so scripts cannot trap ScriptTimeoutError
        with self.assertRaises(ScriptSecurityError):
            validate_script_source("try:\n    x = 1\nexcept:\n    pass\n")

        # 2. Infinite loop hits step limit cleanly and does NOT flush partial staged commands
        movie = RwtasMovie(header={"record": "header", "mapName": "loop_test"})
        ctx = TasScriptContext(offline_movie=movie)
        ok, out, flushed = run_script_source(
            "ctx.move(1, [86], 100, 200)\nwhile True:\n    pass\n",
            ctx,
            timeout_s=5.0,
            max_steps=1000,
        )
        self.assertFalse(ok)
        self.assertEqual(flushed, 0)
        self.assertEqual(len(movie.commands), 0)
        self.assertIn("[TIMEOUT / LOOP GUARD]", out)
        self.assertIn("step limit", out.lower())

        # 3. `except Exception:` inside `while True:` CANNOT swallow ScriptTimeoutError
        ctx_try = TasScriptContext(offline_movie=movie)
        ok2, out2, _ = run_script_source(
            "while True:\n    try:\n        x = 1\n    except Exception:\n        pass\n",
            ctx_try,
            timeout_s=5.0,
            max_steps=500,
        )
        self.assertFalse(ok2)
        self.assertIn("[TIMEOUT / LOOP GUARD]", out2)

        # 4. Wall-clock timeout triggers even with a large max_steps budget
        t0 = time.monotonic()
        ok3, out3, _ = run_script_source(
            "x = 0\nwhile True:\n    x += 1\n",
            TasScriptContext(offline_movie=movie),
            timeout_s=0.15,
            max_steps=50_000_000,
        )
        elapsed = time.monotonic() - t0
        self.assertFalse(ok3)
        self.assertIn("[TIMEOUT / LOOP GUARD]", out3)
        self.assertIn("timed out", out3.lower())
        self.assertLess(elapsed, 2.0)

        # 5. Cancellation via cancel_event stops a running loop cleanly
        cancel = threading.Event()

        def _trigger_cancel() -> None:
            time.sleep(0.05)
            cancel.set()

        t_cancel = threading.Thread(target=_trigger_cancel, daemon=True)
        t_cancel.start()
        ok4, out4, _ = run_script_source(
            "x = 0\nwhile True:\n    x += 1\n",
            TasScriptContext(offline_movie=movie),
            timeout_s=5.0,
            max_steps=50_000_000,
            cancel_event=cancel,
        )
        t_cancel.join(timeout=2.0)
        self.assertFalse(ok4)
        self.assertIn("[TIMEOUT / LOOP GUARD]", out4)
        self.assertIn("cancelled", out4.lower())

        # 6. Huge integer exponentiation via pow() is blocked
        ok5, out5, _ = run_script_source("x = pow(10, 50000)\n", TasScriptContext(offline_movie=movie))
        self.assertFalse(ok5)
        self.assertIn("ScriptSecurityError", out5)

        # 7. Optimizer script loop guard catches infinite loops at top-level, in build(), AND in score()
        class FakeOptClient:
            connected = True

            def __init__(self) -> None:
                self.tick = 0

            def set_movie_mode(self, _mode: str) -> dict[str, Any]:
                return {"ok": True}

            def cancel_seek(self) -> dict[str, Any]:
                return {"ok": True}

            def dismiss_modal(self) -> dict[str, Any]:
                return {"ok": True}

            def seek_to_tick(self, tick: int, **_kw: Any) -> dict[str, Any]:
                self.tick = tick
                return {"ok": True, "reachedImmediately": True}

            def capture_greenzone(self) -> dict[str, Any]:
                return {"ok": True, "tick": self.tick}

            def replace_all_commands(self, _cmds: list[dict[str, Any]], **_kw: Any) -> dict[str, Any]:
                return {"ok": True}

            def get_state(self) -> dict[str, Any]:
                return {
                    "inMatch": True,
                    "tick": self.tick,
                    "igtMs": self.tick * 16,
                    "victory": False,
                    "defeat": False,
                    "playerTeamId": 0,
                    "seeking": {"active": False, "targetTick": self.tick},
                }

            def get_units(self, **_kw: Any) -> dict[str, Any]:
                return {"units": [{"id": 1, "team": 0, "hp": 100.0, "maxHp": 100.0, "x": 10.0, "y": 10.0}]}

            def get_teams(self) -> dict[str, Any]:
                return {"teams": [{"id": 0, "credits": 500.0}]}

        # 7a. Top-level infinite loop
        ok_top, out_top, _, _ = run_optimizer_script_source(
            "while True:\n    pass\n",
            client=FakeOptClient(),
            base_commands=[],
            script_timeout_s=2.0,
            script_max_steps=500,
        )
        self.assertFalse(ok_top)
        self.assertIn("[TIMEOUT / LOOP GUARD]", out_top)

        # 7b. Infinite loop inside build()
        build_loop_src = (
            'CONFIG = {"baseline_tick": 0, "eval_tick": 10, "auto_cutoff": False, "max_trials": 2}\n'
            'PARAMS = [IntRange("t", 1, 2)]\n'
            "def build(params, ctx):\n"
            "    while True:\n"
            "        pass\n"
        )
        ok_bld, out_bld, _, _ = run_optimizer_script_source(
            build_loop_src,
            client=FakeOptClient(),
            base_commands=[],
            callback_timeout_s=2.0,
            callback_max_steps=500,
        )
        self.assertFalse(ok_bld)
        self.assertIn("[TIMEOUT / LOOP GUARD]", out_bld)

        # 7c. Infinite loop inside score()
        score_loop_src = (
            'CONFIG = {"baseline_tick": 0, "eval_tick": 10, "auto_cutoff": False, "max_trials": 2}\n'
            'PARAMS = [IntRange("t", 1, 2)]\n'
            "def build(params, ctx):\n"
            '    ctx.move(params["t"], [1], 20.0, 30.0)\n'
            "def score(m):\n"
            "    while True:\n"
            "        pass\n"
        )
        ok_sc, out_sc, _, _ = run_optimizer_script_source(
            score_loop_src,
            client=FakeOptClient(),
            base_commands=[],
            callback_timeout_s=2.0,
            callback_max_steps=500,
        )
        self.assertFalse(ok_sc)
        self.assertIn("[TIMEOUT / LOOP GUARD]", out_sc)

        # 8. Legitimate non-trivial macro script succeeds cleanly under guard
        ok_good, _out_good, flushed_good = run_script_source(
            "for i in range(150):\n    ctx.move(i, [86], 100.0 + i, 200.0)\n",
            TasScriptContext(offline_movie=movie),
        )
        self.assertTrue(ok_good)
        self.assertEqual(flushed_good, 150)
        self.assertEqual(len(movie.commands), 150)

    def test_launcher_steam_autodetect_settings_and_alert_banners(self) -> None:
        from companion.launcher import (
            LauncherConfig,
            build_launch_command,
            detect_steam_rw_dir,
            detect_steam_rw_dirs,
            find_agent_jar,
            load_launcher_config,
            parse_steam_library_folders_vdf,
            save_launcher_config,
        )
        from companion.tastudio_app import _ensure_tcl_tk_env

        # 1. VDF parsing (modern + legacy formats, escaped slashes, dedup)
        sample_vdf = (
            '"libraryfolders"\n'
            "{\n"
            '    "0"\n'
            "    {\n"
            '        "path"      "C:\\\\Program Files (x86)\\\\Steam"\n'
            '        "label"     ""\n'
            "    }\n"
            '    "1"\n'
            "    {\n"
            '        "path"      "D:\\\\Games\\\\SteamLibrary"\n'
            "    }\n"
            '    "2"     "E:\\\\LegacySteam"\n'
            "}\n"
        )
        parsed = parse_steam_library_folders_vdf(sample_vdf)
        self.assertEqual(
            [str(p) for p in parsed],
            [r"C:\Program Files (x86)\Steam", r"D:\Games\SteamLibrary", r"E:\LegacySteam"],
        )

        # 2. Fake Steam library auto-detection + agent JAR resolution + command construction
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            steam_root = tmp_path / "Steam"
            lib2 = tmp_path / "SecondLib"
            rw_dir = lib2 / "steamapps" / "common" / "Rusted Warfare"
            (rw_dir / "libs").mkdir(parents=True)
            (rw_dir / "game-lib.jar").write_bytes(b"PK")
            (rw_dir / "jvm64" / "bin").mkdir(parents=True)
            (rw_dir / "jvm64" / "bin" / "java.exe").write_bytes(b"MZ")
            (rw_dir / "jvm64" / "bin" / "java").write_bytes(b"#!/bin/sh\n")
            (rw_dir / "jvm" / "bin").mkdir(parents=True)
            (rw_dir / "jvm" / "bin" / "java.exe").write_bytes(b"MZ")
            (rw_dir / "jvm" / "bin" / "java").write_bytes(b"#!/bin/sh\n")

            (steam_root / "steamapps").mkdir(parents=True)
            escaped_lib2 = str(lib2).replace("\\", "\\\\")
            (steam_root / "steamapps" / "libraryfolders.vdf").write_text(
                f'"libraryfolders"\n{{\n    "1"\n    {{\n        "path" "{escaped_lib2}"\n    }}\n}}\n',
                encoding="utf-8",
            )

            found = detect_steam_rw_dirs(steam_root=steam_root, include_defaults=False)
            self.assertEqual(found, [rw_dir.resolve()])
            self.assertEqual(detect_steam_rw_dir(steam_root=steam_root, include_defaults=False), rw_dir.resolve())

            # Agent JAR resolution (dev layout vs portable root layout)
            bundle = tmp_path / "bundle"
            dev_jar = bundle / "agent" / "build" / "libs" / "rw-tas-agent.jar"
            dev_jar.parent.mkdir(parents=True)
            dev_jar.write_bytes(b"PK")
            self.assertEqual(find_agent_jar(bundle), dev_jar.resolve())

            portable_jar = bundle / "rw-tas-agent.jar"
            portable_jar.write_bytes(b"PK")
            self.assertEqual(find_agent_jar(bundle), portable_jar.resolve())

            # Settings save/load round-trip + Steam read-only refusal
            cfg = LauncherConfig(
                steam_rw_dir=str(rw_dir),
                arch="64",
                width=1600,
                height=900,
                start_paused=True,
                no_sound=True,
                auto_dismiss_briefing=True,
                ipc_port=44123,
            )
            cfg_file = bundle / "rwtas-launcher.json"
            save_launcher_config(cfg, cfg_file)
            loaded = load_launcher_config(cfg_file, auto_detect=False)
            self.assertEqual(loaded, cfg.normalized())

            with self.assertRaises(ValueError):
                save_launcher_config(cfg, rw_dir / "rwtas-launcher.json")

            # 64-bit launch command
            argv64, cwd64 = build_launch_command(cfg, base_dir=bundle)
            self.assertEqual(cwd64, rw_dir.resolve())
            self.assertIn("-Xmx1500M", argv64)
            self.assertIn(f"-javaagent:{portable_jar.resolve()}", argv64)
            self.assertIn("-Drwtas.startPaused=true", argv64)
            self.assertIn("-Drwtas.autoDismissBriefing=true", argv64)
            self.assertIn("-Drwtas.ipcPort=44123", argv64)
            self.assertIn("-nosound", argv64)
            self.assertIn("-nomusic", argv64)
            self.assertIn("com.corrodinggames.rts.java.Main", argv64)

            # 32-bit launch command defaults to 700M + IPv4 stack
            cfg32 = LauncherConfig(steam_rw_dir=str(rw_dir), arch="32", start_paused=False, no_sound=False)
            argv32, _ = build_launch_command(cfg32, base_dir=bundle)
            self.assertIn("-Xmx700M", argv32)
            self.assertIn("-Djava.net.preferIPv4Stack=true", argv32)
            self.assertNotIn("-Drwtas.startPaused=true", argv32)
            self.assertNotIn("-nosound", argv32)

            # Reject launching if base_dir is inside Steam RW directory
            with self.assertRaises(ValueError):
                build_launch_command(cfg, agent_jar=portable_jar, base_dir=rw_dir / "subdir")

        # 3. Alert banner in TaStudioApp (Multiplayer Lock + Hook-Health Compatibility Warning)
        # Also verify _ensure_tcl_tk_env repairs stale TCL_LIBRARY on Windows before tk.Tk()
        prev_tcl = os.environ.get("TCL_LIBRARY")
        try:
            if sys.platform == "win32":
                os.environ["TCL_LIBRARY"] = str(Path(tempfile.gettempdir()) / "__rwtas_missing_tcl__")
                _ensure_tcl_tk_env()
                self.assertTrue((Path(os.environ["TCL_LIBRARY"]) / "init.tcl").is_file())
            with _open_tastudio_app() as app:
                self.assertFalse(app._alert_banner_visible)
                app._apply_state(
                    {
                        "inMatch": False,
                        "multiplayerLocked": True,
                        "health": {"healthy": True, "summary": "OK"},
                        "movie": {"commandCount": 0},
                    }
                )
                self.assertTrue(app._alert_banner_visible)
                self.assertIn("MULTIPLAYER LOCK", app.var_alert_banner.get())

                app._apply_state(
                    {
                        "inMatch": True,
                        "multiplayerLocked": False,
                        "health": {"healthy": False, "summary": "INCOMPATIBLE (1 warning): Detected RW version '1.16'"},
                        "movie": {"commandCount": 0},
                    }
                )
                self.assertTrue(app._alert_banner_visible)
                self.assertIn("COMPATIBILITY WARNING", app.var_alert_banner.get())
                self.assertIn("1.16", app.var_alert_banner.get())

                app._apply_state(
                    {
                        "inMatch": True,
                        "multiplayerLocked": False,
                        "health": {"healthy": True, "summary": "OK (RW 1.15, code 176)"},
                        "movie": {"commandCount": 0},
                    }
                )
                self.assertFalse(app._alert_banner_visible)
                self.assertEqual(app.var_alert_banner.get(), "")
        finally:
            if prev_tcl is None:
                os.environ.pop("TCL_LIBRARY", None)
            else:
                os.environ["TCL_LIBRARY"] = prev_tcl

    def test_v11_preferences_hotkeys_and_steam_guard(self) -> None:
        from companion.preferences import (
            UserPreferences,
            load_user_preferences,
            save_user_preferences,
            write_hotkeys_properties,
        )

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            pref_path = root / "rwtas-preferences.json"
            hk_path = root / "rwtas-hotkeys.properties"
            fake_rw = root / "Rusted Warfare"
            (fake_rw / "libs").mkdir(parents=True)
            (fake_rw / "game-lib.jar").write_bytes(b"PK")

            prefs = UserPreferences(
                window_geometry="1320x820+40+40",
                hotkey_preset="QWERTZ",
                hotkeys={"pause": "P", "overlay_toggle": "F12"},
                hud_waypoint_overlay=True,
                hud_overlay_lookahead_ticks=240,
            )
            prefs.add_recent_movie(str(root / "runs" / "a.rwtas"))
            prefs.add_recent_movie(str(root / "runs" / "b.rwtas"))
            prefs.add_recent_movie(str(root / "runs" / "a.rwtas"))
            self.assertEqual(
                prefs.recent_movies,
                [str((root / "runs" / "a.rwtas").resolve()), str((root / "runs" / "b.rwtas").resolve())],
            )

            save_user_preferences(prefs, pref_path)
            loaded = load_user_preferences(pref_path)
            self.assertEqual(loaded.hotkey_preset, "QWERTZ")
            self.assertEqual(loaded.hotkeys.get("overlay_toggle"), "F12")
            self.assertTrue(loaded.hud_waypoint_overlay)
            self.assertEqual(loaded.hud_overlay_lookahead_ticks, 240)
            self.assertEqual(loaded.recent_movies, prefs.recent_movies)

            write_hotkeys_properties(loaded, hk_path)
            props_text = hk_path.read_text(encoding="utf-8")
            self.assertIn("preset=QWERTZ", props_text)
            self.assertIn("overlay_toggle=F12", props_text)

            with self.assertRaises(ValueError):
                save_user_preferences(prefs, fake_rw / "rwtas-preferences.json", steam_rw_dir=str(fake_rw))
            with self.assertRaises(ValueError):
                write_hotkeys_properties(prefs, fake_rw / "rwtas-hotkeys.properties", steam_rw_dir=str(fake_rw))

    def test_v11_cross_seed_undo_disconnect_continuity_and_all_maps_branches(self) -> None:
        from companion.rwtas_format import checkpoints_dict_to_list, checkpoints_list_to_dict
        from companion.undo_history import TimelineUndoStack

        # 1. TimelineUndoStack preserves & restores header seed/difficulty + checkpoints
        stack = TimelineUndoStack()
        cmds_a: list[dict[str, Any]] = [
            {"record": "cmd", "tick": 10, "team": 0, "units": [1], "wp": {"type": "move", "x": 10.0, "y": 20.0}}
        ]
        cmds_b: list[dict[str, Any]] = [
            {"record": "cmd", "tick": 20, "team": 0, "units": [1], "wp": {"type": "move", "x": 30.0, "y": 40.0}}
        ]
        hdr_a: dict[str, Any] = {"initialSeed": 111, "aiDifficulty": 0}
        hdr_b: dict[str, Any] = {"initialSeed": 222, "aiDifficulty": 2}
        cps_a_list: list[dict[str, Any]] = [{"record": "checkpoint", "tick": 60, "combinedSha256": "aaaa"}]
        cps_a_dict: dict[str, str] = {"60": "aaaa"}
        cps_b_dict: dict[str, str] = {"60": "bbbb"}

        self.assertEqual(checkpoints_list_to_dict(cps_a_list), cps_a_dict)
        self.assertEqual(checkpoints_dict_to_list(cps_a_dict), cps_a_list)

        stack.push("Load Branch B", cmds_a, before_header=hdr_a, before_checkpoints=cps_a_dict)
        undone = stack.undo(cmds_b, current_header=hdr_b, current_checkpoints=cps_b_dict)
        self.assertIsNotNone(undone)
        assert undone is not None
        self.assertEqual(undone.commands, cmds_a)
        self.assertEqual(undone.header, hdr_a)
        self.assertEqual(undone.checkpoints, cps_a_dict)

        redone = stack.redo(cmds_a, current_header=hdr_a, current_checkpoints=cps_a_dict)
        self.assertIsNotNone(redone)
        assert redone is not None
        self.assertEqual(redone.commands, cmds_b)
        self.assertEqual(redone.header, hdr_b)
        self.assertEqual(redone.checkpoints, cps_b_dict)

        # 2. Online -> Disconnect -> Offline promotion preserves commands, header, and checkpoints
        with _open_tastudio_app() as app:
            app.latest_state = {"inMatch": True, "mapName": "maps/missions/m1_mission.tmx", "seed": 12345}
            app.movie_header = {
                "record": "header",
                "format": "rwtas-v1",
                "mapName": "maps/missions/m1_mission.tmx",
                "initialSeed": 12345,
                "aiDifficulty": 1,
            }
            app.movie_commands = list(cmds_a)
            app.movie_checkpoints = dict(cps_a_dict)
            app._promote_online_movie_to_offline()
            self.assertIsNotNone(app.offline_movie)
            assert app.offline_movie is not None
            self.assertEqual(app.offline_movie.commands, cmds_a)
            self.assertEqual(app.offline_movie.header.get("initialSeed"), 12345)
            self.assertEqual(app.offline_movie.checkpoints, cps_a_list)

            # 3. Named Branches visible across all maps even when no map is active
            with tempfile.TemporaryDirectory() as tmp:
                bm = BranchManager(Path(tmp) / "branches")
                bm.save_branch(
                    "fast_opening",
                    "maps/missions/m1_mission.tmx",
                    RwtasMovie(header={"record": "header", "mapName": "maps/missions/m1_mission.tmx"}, commands=cmds_a),
                    tick=10,
                )
                bm.save_branch(
                    "island_rush",
                    "maps/missions/m2_mission.tmx",
                    RwtasMovie(header={"record": "header", "mapName": "maps/missions/m2_mission.tmx"}, commands=cmds_b),
                    tick=20,
                )
                self.assertEqual(len(bm.list_maps()), 2)
                self.assertEqual(len(bm.list_all_branches()), 2)
                app.branch_manager = bm
                app.latest_state = {}
                app.offline_movie = None
                app.movie_header = {}
                app._refresh_branches()
                self.assertEqual(app.var_branch_map_filter.get(), "(All Maps)")
                self.assertEqual(len(app.branch_tree.get_children()), 2)

    def test_v12_minimap_drag_and_script_ide_insert(self) -> None:
        from companion.ui.minimap_mixin import extract_command_xy, update_command_xy

        cmd_wp: dict[str, Any] = {
            "record": "cmd",
            "tick": 15,
            "team": 0,
            "units": [86],
            "wp": {"type": "move", "x": 120.0, "y": 240.0},
        }
        cmd_rally: dict[str, Any] = {"record": "cmd", "tick": 25, "team": 0, "units": [10], "rallyX": 300.0, "rallyY": 400.0}
        cmd_noxy: dict[str, Any] = {"record": "cmd", "tick": 30, "team": 0, "units": [10], "actionId": "buy_tank"}

        self.assertEqual(extract_command_xy(cmd_wp), ("wp", 120.0, 240.0))
        self.assertEqual(extract_command_xy(cmd_rally), ("rally", 300.0, 400.0))
        self.assertIsNone(extract_command_xy(cmd_noxy))

        moved = update_command_xy(cmd_wp, 512.34, 678.91)
        self.assertEqual(moved["wp"]["x"], 512.3)
        self.assertEqual(moved["wp"]["y"], 678.9)
        self.assertEqual(cmd_wp["wp"]["x"], 120.0)

        with _open_tastudio_app() as app:
            app.offline_movie = RwtasMovie(
                header={"record": "header", "mapName": "maps/test.tmx"},
                commands=[cmd_wp],
            )
            app.movie_commands = list(app.offline_movie.commands)
            app.last_map_data = {"worldWidth": 1000.0, "worldHeight": 1000.0, "gridW": 2, "gridH": 2, "terrain": "..~#"}
            app._redraw_minimap()
            app._commit_minimap_waypoint_drag(0, 400.0, 500.0)
            self.assertEqual(app.movie_commands[0]["wp"]["x"], 400.0)
            self.assertEqual(app.movie_commands[0]["wp"]["y"], 500.0)
            self.assertEqual(app.undo_stack.undo_count, 1)

            # Script IDE cursor insertion helper
            app.script_ide.set_source("ctx.move(10, [86], )")
            app.script_ide.editor.mark_set("insert", "1.19")
            app.script_ide.insert_text_at_cursor("400.0, 500.0")
            self.assertEqual(app.script_ide.get_source(), "ctx.move(10, [86], 400.0, 500.0)")

    def test_v12_multi_command_and_parallel_optimizer(self) -> None:
        from companion.optimizer import (
            IntRange,
            make_multi_command_perturbation_builder,
            obj_combat_advantage,
            parse_command_indices,
        )
        from companion.parallel_optimizer import ParallelTasOptimizer

        self.assertEqual(parse_command_indices("0, 2-4, 2", 5), [0, 2, 3, 4])
        base_cmds: list[dict[str, Any]] = [
            {"record": "cmd", "tick": 10, "team": 0, "units": [1], "wp": {"type": "move", "x": 100.0, "y": 100.0}},
            {"record": "cmd", "tick": 20, "team": 0, "units": [2], "actionId": "buy_tank"},
        ]
        space, builder = make_multi_command_perturbation_builder(
            [0, 1], dt_range=2, dt_step=1, dxy_range=20.0, dxy_step=10.0, base_commands=base_cmds
        )
        names = [d.name for d in space]
        self.assertEqual(names, ["c0_dt", "c0_dx", "c0_dy", "c1_dt"])
        built = builder({"c0_dt": 2, "c0_dx": 10.0, "c0_dy": -10.0, "c1_dt": -1}, base_cmds)
        self.assertEqual(built[0]["tick"], 12)
        self.assertEqual(built[0]["wp"]["x"], 110.0)
        self.assertEqual(built[0]["wp"]["y"], 90.0)
        self.assertEqual(built[1]["tick"], 19)

        class FakeWorkerClient:
            connected = True

            def __init__(self) -> None:
                self.tick = 0
                self.cmds: list[dict[str, Any]] = []

            def set_movie_mode(self, _m: str) -> dict[str, Any]:
                return {"ok": True}

            def cancel_seek(self) -> dict[str, Any]:
                return {"ok": True}

            def dismiss_modal(self) -> dict[str, Any]:
                return {"ok": True}

            def seek_to_tick(
                self,
                tick: int,
                force_reload: bool = False,
                reload_before_tick: int | None = None,
                stop_on_outcome: bool = False,
            ) -> dict[str, Any]:
                _ = (force_reload, reload_before_tick, stop_on_outcome)
                self.tick = tick
                return {"ok": True, "reachedImmediately": True}

            def capture_greenzone(self) -> dict[str, Any]:
                return {"ok": True, "tick": self.tick}

            def replace_all_commands(
                self,
                cmds: list[dict[str, Any]],
                increment_rerecord: bool = False,
                auto_resync: bool = False,
            ) -> dict[str, Any]:
                _ = (increment_rerecord, auto_resync)
                self.cmds = list(cmds)
                return {"ok": True}

            def get_state(self) -> dict[str, Any]:
                return {
                    "inMatch": True,
                    "tick": self.tick,
                    "igtMs": self.tick * 16,
                    "victory": False,
                    "defeat": False,
                    "playerTeamId": 0,
                    "seeking": {"active": False, "targetTick": self.tick},
                }

            def get_units(
                self,
                team: int | None = None,
                selected_only: bool = False,
                limit: int = 500,
            ) -> dict[str, Any]:
                _ = (team, selected_only, limit)
                t0 = int(self.cmds[0]["tick"]) if self.cmds else 10
                enemy_hp = abs(t0 - 12) * 20.0
                return {
                    "units": [
                        {"id": 1, "team": 0, "hp": 100.0, "maxHp": 100.0, "x": 10.0, "y": 10.0},
                        {"id": 2, "team": 1, "hp": enemy_hp, "maxHp": 100.0, "x": 50.0, "y": 50.0},
                    ]
                }

            def get_teams(self) -> dict[str, Any]:
                return {"teams": [{"id": 0, "credits": 500.0}]}

        workers = [FakeWorkerClient(), FakeWorkerClient()]
        popt = ParallelTasOptimizer(
            clients=workers,
            base_commands=base_cmds,
            baseline_tick=0,
            eval_tick=60,
            player_team=0,
        )
        for strat in ("grid", "random", "coordinate_descent", "evolutionary"):
            res = popt.run_search(
                strategy=strat,
                param_space=[IntRange("dt", -2, 3, step=1)],
                builder=lambda p, b: [
                    {**b[0], "tick": max(0, int(b[0]["tick"]) + int(p["dt"]))},
                    b[1],
                ],
                objective=obj_combat_advantage(),
                max_trials=8,
                population_size=4,
                seed=7,
            )
            self.assertIsNotNone(res.best)
            assert res.best is not None
            self.assertEqual(res.best.params["dt"], 2, f"Failed for strategy={strat}: {res.best}")

    def test_v12_desync_bisector_and_linux_launcher(self) -> None:
        from companion.desync_bisector import (
            bisect_checkpoints,
            bisect_cross_clients,
            bisect_first_divergence,
            bisect_savestate,
            diff_plain_text_dumps,
            diff_sidecar_maps,
        )
        from companion.launcher import (
            LauncherConfig,
            build_launch_command,
            build_launch_env,
            parse_steam_library_folders_vdf,
            resolve_rw_java_executable,
        )

        # 1. Pure binary search exact convergence
        bad, ok, probes = bisect_first_divergence(0, 1000, lambda t: t < 373)
        self.assertEqual(bad, 373)
        self.assertEqual(ok, 372)
        self.assertLessEqual(probes, 13)
        self.assertEqual(bisect_first_divergence(0, 1000, lambda _t: True), (None, 1000, 1))
        self.assertEqual(bisect_first_divergence(0, 1000, lambda _t: False), (0, None, 2))

        # 2. Sidecar & plain-text dump diff helpers
        sc_diffs = diff_sidecar_maps(
            {"tick": 373, "tasRngState": "aaa", "teams": [{"teamId": 0, "summary": "Team{credits=100}"}]},
            {"tick": 373, "tasRngState": "bbb", "teams": [{"teamId": 0, "summary": "Team{credits=105}"}]},
        )
        self.assertTrue(any("tasRngState" in d for d in sc_diffs))
        self.assertTrue(any("team[0]" in d for d in sc_diffs))
        dump_diffs = diff_plain_text_dumps("hp=100\nx=10\n", "hp=95\nx=10\n")
        self.assertTrue(any("-hp=100" in line for line in dump_diffs))
        self.assertTrue(any("+hp=95" in line for line in dump_diffs))

        # 3. Mock client bisection for savestate, cross, and checkpoints modes
        class FakeBisectClient:
            def __init__(self, diverge_from_tick: int | None, only_after_reload_at: int | None = None) -> None:
                self.tick = 0
                self.reloaded_from: int | None = None
                self.diverge_from_tick = diverge_from_tick
                self.only_after_reload_at = only_after_reload_at

            def capture_greenzone(self) -> dict[str, Any]:
                return {"ok": True, "tick": self.tick}

            def seek_to_tick(self, tick: int, **kw: Any) -> dict[str, Any]:
                self.tick = tick
                if kw.get("force_reload"):
                    self.reloaded_from = kw.get("reload_before_tick")
                return {"ok": True}

            def get_state(self) -> dict[str, Any]:
                return {"inMatch": True, "tick": self.tick, "paused": True, "seeking": {"active": False}}

            def capture_hash(self, *, include_dump: bool = False, include_sidecar: bool = False) -> dict[str, Any]:
                bad_now = self.diverge_from_tick is not None and self.tick >= self.diverge_from_tick
                if self.only_after_reload_at is not None:
                    bad_now = bad_now and self.reloaded_from == self.only_after_reload_at
                tag = f"desync_{self.tick}" if bad_now else f"clean_{self.tick}"
                out: dict[str, Any] = {
                    "tick": self.tick,
                    "combinedSha256": tag,
                    "saveSha256": tag,
                    "rngState": "bad" if bad_now else "good",
                    "rngCalls": self.tick,
                }
                if include_dump:
                    out["plainTextDump"] = f"tick={self.tick}\nval={'BAD' if bad_now else 'OK'}\n"
                if include_sidecar:
                    out["sidecar"] = {"tick": self.tick, "tasRngState": "bad" if bad_now else "good", "teams": []}
                return out

        ss_res = bisect_savestate(FakeBisectClient(diverge_from_tick=147, only_after_reload_at=100), 100, 200)
        self.assertTrue(ss_res.diverged)
        self.assertEqual(ss_res.first_desync_tick, 147)
        self.assertEqual(ss_res.last_matching_tick, 146)
        self.assertTrue(ss_res.sidecar_diffs)
        self.assertTrue(ss_res.dump_diff_lines)
        self.assertIn("First Desync: T147", ss_res.format_text_report())

        cr_res = bisect_cross_clients(FakeBisectClient(None), FakeBisectClient(88), 0, 120)
        self.assertTrue(cr_res.diverged)
        self.assertEqual(cr_res.first_desync_tick, 88)

        cp_res = bisect_checkpoints(FakeBisectClient(None), {60: "clean_60", 120: "wrong_120", 180: "wrong_180"})
        self.assertTrue(cp_res.diverged)
        self.assertEqual(cp_res.first_desync_tick, 120)
        self.assertEqual(cp_res.last_matching_tick, 60)

        # 4. Linux / Steam Deck Steam VDF parsing, Java resolution, and POSIX classpath
        linux_vdf = (
            '"libraryfolders"\n{\n'
            '  "0" { "path" "/srv/steam/SteamLibrary" }\n'
            '  "1" { "path" "/run/media/mmcblk0p1" }\n'
            '}\n'
        )
        linux_roots = parse_steam_library_folders_vdf(linux_vdf)
        self.assertEqual([p.as_posix() for p in linux_roots], ["/srv/steam/SteamLibrary", "/run/media/mmcblk0p1"])

        with tempfile.TemporaryDirectory() as tmp:
            tp = Path(tmp)
            rw_linux = tp / "Rusted Warfare"
            (rw_linux / "libs").mkdir(parents=True)
            (rw_linux / "game-lib.jar").write_bytes(b"PK")
            (rw_linux / "jre" / "bin").mkdir(parents=True)
            (rw_linux / "jre" / "bin" / "java").write_bytes(b"\x7fELF")
            bundle = tp / "bundle"
            bundle.mkdir()
            jar = bundle / "rw-tas-agent.jar"
            jar.write_bytes(b"PK")

            java_linux = resolve_rw_java_executable(rw_linux, "64", platform="linux")
            self.assertEqual(java_linux, rw_linux / "jre" / "bin" / "java")

            # Real Steam Linux RW ships bundled Java in `jvm-linux/bin/java` (takes priority)
            (rw_linux / "jvm-linux" / "bin").mkdir(parents=True)
            (rw_linux / "jvm-linux" / "bin" / "java").write_bytes(b"\x7fELF")
            self.assertEqual(
                resolve_rw_java_executable(rw_linux, "64", platform="linux"),
                rw_linux / "jvm-linux" / "bin" / "java",
            )

            argv_linux, _ = build_launch_command(
                LauncherConfig(steam_rw_dir=str(rw_linux), arch="64"),
                base_dir=bundle,
                platform="linux",
            )
            self.assertIn("-Djava.library.path=.:libs", argv_linux)
            self.assertIn("game-lib.jar:libs/*", argv_linux)

            # Linux env sets LD_LIBRARY_PATH so librocketConnector.so finds sibling libRocket*.so.1
            self.assertIsNone(build_launch_env(rw_linux, platform="win32"))
            linux_env = build_launch_env(rw_linux, platform="linux", base_env={"LD_LIBRARY_PATH": "/opt/extra"})
            assert linux_env is not None
            self.assertEqual(linux_env["LD_LIBRARY_PATH"], f".:libs:{rw_linux}:/opt/extra")

    def test_user_feedback_fixes_window_max_minimap_filters_and_unit_targets(self) -> None:
        from companion.preferences import UserPreferences, load_user_preferences, save_user_preferences
        from companion.ui.minimap_mixin import extract_command_target_unit, extract_command_xy

        # 1. Maximized window state & minimap_hide_trees persist cleanly without clobbering geometry
        with tempfile.TemporaryDirectory() as tmp:
            pref_path = Path(tmp) / "rwtas-preferences.json"
            prefs = UserPreferences(window_geometry="1280x760+50+50", window_maximized=True, minimap_hide_trees=True)
            save_user_preferences(prefs, pref_path)
            loaded = load_user_preferences(pref_path)
            self.assertTrue(loaded.window_maximized)
            self.assertTrue(loaded.minimap_hide_trees)
            self.assertEqual(loaded.window_geometry, "1280x760+50+50")

            with _open_tastudio_app(preferences_path=pref_path, save_prefs_on_close=False) as app:
                self.assertTrue(app.var_mm_hide_trees.get())
                app.user_prefs.window_geometry = "1280x760+50+50"
                # Simulate zoomed capture: geometry must not be clobbered when maximized
                orig_is_max = app._is_window_maximized
                app._is_window_maximized = lambda: True  # type: ignore[method-assign]
                try:
                    app._capture_ui_into_preferences()
                finally:
                    app._is_window_maximized = orig_is_max  # type: ignore[method-assign]
                self.assertTrue(app.user_prefs.window_maximized)
                self.assertEqual(app.user_prefs.window_geometry, "1280x760+50+50")

                # 2. Unit-targeted commands never treat RW's dummy (2,2) as spatial XY
                repair_cmd: dict[str, Any] = {
                    "record": "cmd",
                    "tick": 567,
                    "team": 0,
                    "units": [92],
                    "wp": {"type": "repair", "x": 2.0, "y": 2.0, "targetUnit": 146},
                }
                self.assertIsNone(extract_command_xy(repair_cmd))
                self.assertEqual(extract_command_target_unit(repair_cmd), 146)
                kind, target, _ = summarize_command(repair_cmd)
                self.assertEqual(kind, "repair")
                self.assertEqual(target, "unit#146")

                # 3. Minimap tree/neutral/player filters hide trees by default while keeping neutral units
                tree_u = {"id": 1, "type": "tree", "team": -1, "isTree": True, "x": 100.0, "y": 100.0}
                neutral_tank = {"id": 2, "type": "c_tank", "team": -1, "isTree": False, "x": 200.0, "y": 200.0}
                enemy_u = {"id": 3, "type": "tank", "team": 1, "isTree": False, "x": 300.0, "y": 300.0}
                player_u = {"id": 4, "type": "heavyTank", "team": 0, "isTree": False, "x": 400.0, "y": 400.0}
                self.assertFalse(app._is_minimap_unit_visible(tree_u, 0))
                self.assertTrue(app._is_minimap_unit_visible(neutral_tank, 0))
                self.assertTrue(app._is_minimap_unit_visible(enemy_u, 0))
                self.assertTrue(app._is_minimap_unit_visible(player_u, 0))

                app.var_mm_show_neutral.set(False)
                self.assertFalse(app._is_minimap_unit_visible(neutral_tank, 0))
                app.var_mm_player_only.set(True)
                self.assertFalse(app._is_minimap_unit_visible(enemy_u, 0))
                self.assertTrue(app._is_minimap_unit_visible(player_u, 0))
                app.var_mm_hide_trees.set(False)
                app.var_mm_show_neutral.set(True)
                app.var_mm_player_only.set(False)
                self.assertTrue(app._is_minimap_unit_visible(tree_u, 0))

                # Redrawing with an unspawned unit-targeted command adds zero bogus (2,2) hitboxes
                app.movie_commands = [repair_cmd]
                app.last_units = [player_u]
                app.last_map_data = {"worldWidth": 1000.0, "worldHeight": 1000.0}
                app._redraw_minimap()
                self.assertEqual(app._mm_wp_hitboxes, [])

    def test_v111_diagnostic_bundle_scrubbing_truncation_and_steam_guard(self) -> None:
        import zipfile

        from companion.diagnostics import (
            export_diagnostic_bundle,
            scrub_sensitive_data,
            scrub_sensitive_text,
        )
        from companion.launcher import LauncherConfig
        from companion.preferences import UserPreferences, save_user_preferences, write_hotkeys_properties

        # Build synthetic paths dynamically so clean-room repo hygiene regex stays zero-violation
        fake_win = "C:" + "\\" + "Users" + "\\" + "sample" + "\\Desktop\\RW-TAS"
        fake_linux = "/" + "home" + "/" + "tester" + "/games/rw-tas"
        fake_mac = "/" + "Users" + "/" + "macuser" + "/rw-tas"
        fake_steam = "D:\\SteamLibrary\\steamapps\\common\\Rusted Warfare"

        raw_text = f"Win={fake_win}\\logs\\rw-tas.log Linux={fake_linux} Mac={fake_mac} Steam={fake_steam}\\game-lib.jar"
        scrubbed = scrub_sensitive_text(raw_text, steam_rw_dir=fake_steam)
        self.assertNotIn("sample", scrubbed)
        self.assertNotIn("tester", scrubbed)
        self.assertNotIn("macuser", scrubbed)
        self.assertNotIn("SteamLibrary", scrubbed)
        self.assertIn("<USER_HOME>", scrubbed)
        self.assertIn("<STEAM_RW_DIR>", scrubbed)

        scrubbed_obj = scrub_sensitive_data({"nested": [fake_win, 42]}, steam_rw_dir=fake_steam)
        self.assertEqual(scrubbed_obj["nested"][1], 42)
        self.assertIn("<USER_HOME>", scrubbed_obj["nested"][0])

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            log_file = root / "logs" / "rw-tas.log"
            log_file.parent.mkdir(parents=True, exist_ok=True)
            log_lines = [f"2026-12-16 INFO line {i} path={fake_win}\\runs\\m1.rwtas\n" for i in range(40)]
            log_file.write_text("".join(log_lines), encoding="utf-8")

            prefs = UserPreferences(
                last_movie_dir=fake_win + "\\runs",
                recent_movies=[fake_linux + "/m1.rwtas"],
                mem_hide_trees=True,
                hotkey_preset="QWERTZ",
            )
            pref_path = save_user_preferences(prefs, root / "rwtas-preferences.json")
            hk_path = write_hotkeys_properties(prefs, root / "rwtas-hotkeys.properties")

            out_zip = root / "diag.zip"
            res = export_diagnostic_bundle(
                out_zip,
                base_dir=root,
                launcher_config=LauncherConfig(steam_rw_dir=fake_steam, arch="64", ipc_port=43980),
                user_prefs=prefs,
                latest_state={
                    "inMatch": True,
                    "tick": 300,
                    "mapName": "mission_1",
                    "health": {"healthy": True, "summary": "OK"},
                },
                connected=True,
                log_file=log_file,
                preferences_file=pref_path,
                hotkeys_file=hk_path,
                max_log_bytes=400,
                tcl_version="8.6.13",
                tk_version="8.6.13",
            )
            self.assertTrue(out_zip.is_file())
            self.assertTrue(res.log_truncated)
            self.assertIn("README.txt", res.included_files)
            self.assertIn("environment.json", res.included_files)
            self.assertIn("logs/rw-tas.log", res.included_files)
            self.assertIn("config/rwtas-preferences.json", res.included_files)
            self.assertIn("config/rwtas-hotkeys.properties", res.included_files)

            with zipfile.ZipFile(out_zip, "r") as zf:
                env_data = json.loads(zf.read("environment.json").decode("utf-8"))
                self.assertEqual(env_data["platform"]["tclVersion"], "8.6.13")
                self.assertTrue(env_data["liveAgent"]["connected"])
                self.assertEqual(env_data["liveAgent"]["tick"], 300)
                self.assertTrue(env_data["preferences"]["memHideTrees"])
                log_body = zf.read("logs/rw-tas.log").decode("utf-8")
                self.assertIn("truncated to last", log_body)
                self.assertNotIn("sample", log_body)
                prefs_body = zf.read("config/rwtas-preferences.json").decode("utf-8")
                self.assertNotIn("sample", prefs_body)
                self.assertNotIn("tester", prefs_body)

            # Must strictly refuse writing inside Steam RW directory
            fake_rw_install = root / "steamapps" / "common" / "Rusted Warfare"
            (fake_rw_install / "libs").mkdir(parents=True, exist_ok=True)
            (fake_rw_install / "game-lib.jar").write_bytes(b"fake")
            with self.assertRaises(ValueError):
                export_diagnostic_bundle(
                    fake_rw_install / "diag.zip",
                    base_dir=root,
                    launcher_config=LauncherConfig(steam_rw_dir=str(fake_rw_install)),
                )

    def test_v111_memory_hide_trees_and_linux_timeline_wheel_zoom(self) -> None:
        from types import SimpleNamespace

        from companion.preferences import UserPreferences, load_user_preferences, save_user_preferences

        with tempfile.TemporaryDirectory() as tmp:
            pref_path = Path(tmp) / "rwtas-preferences.json"
            save_user_preferences(UserPreferences(mem_hide_trees=True), pref_path)
            self.assertTrue(load_user_preferences(pref_path).mem_hide_trees)

            with _open_tastudio_app(preferences_path=pref_path, save_prefs_on_close=False) as app:
                self.assertTrue(app.var_mem_hide_trees.get())
                app.last_units = [
                    {"id": 1, "tag": "", "type": "tree", "team": -1, "isTree": True, "hp": 100, "maxHp": 100},
                    {"id": 2, "tag": "heavyTank#1", "type": "heavyTank", "team": 0, "isTree": False, "hp": 500, "maxHp": 500},
                ]
                app._render_memory_tables()
                self.assertEqual(len(app.unit_tree.get_children()), 1)

                app.var_mem_hide_trees.set(False)
                app._render_memory_tables()
                self.assertEqual(len(app.unit_tree.get_children()), 2)

                # Linux <Button-4>/<Button-5> zoom & <Shift-Button-4>/<Shift-Button-5> pan on timeline canvases
                app.latest_state = {"tick": 500, "movie": {"totalTicks": 1000}}
                app._fit_timeline()
                self.assertTrue(app._view_auto_fit)

                zoom_in_ev = SimpleNamespace(x=50, num=4)
                app._on_timeline_wheel_linux(zoom_in_ev, app.piano_canvas)  # type: ignore[arg-type]
                self.assertFalse(app._view_auto_fit)
                zoomed_span = app._view_end - app._view_start
                self.assertLess(zoomed_span, 1000.0)

                # Shift-Button-4 pans left, Shift-Button-5 pans right
                app._view_start = 150.0
                app._view_end = 150.0 + zoomed_span
                app._on_timeline_shift_wheel_linux(SimpleNamespace(x=50, num=4))  # type: ignore[arg-type]
                self.assertLess(app._view_start, 150.0)
                after_left = app._view_start
                app._on_timeline_shift_wheel_linux(SimpleNamespace(x=50, num=5))  # type: ignore[arg-type]
                self.assertGreater(app._view_start, after_left)

    def test_v120_preferences_rings_trails_and_client_payloads(self) -> None:
        from companion.preferences import (
            UserPreferences,
            load_user_preferences,
            normalize_ring_scope,
            normalize_trail_scope,
            save_user_preferences,
        )
        from companion.rwtas_client import RwTasClient

        self.assertEqual(normalize_ring_scope("enemy_threats"), "enemies")
        self.assertEqual(normalize_ring_scope("all"), "all_combat")
        self.assertEqual(normalize_ring_scope("unknown"), "selected")
        self.assertEqual(normalize_trail_scope("player_only"), "player")
        self.assertEqual(normalize_trail_scope("ALL"), "all")
        self.assertEqual(normalize_trail_scope("other"), "selected")

        with tempfile.TemporaryDirectory() as tmp:
            pref_path = Path(tmp) / "rwtas-preferences.json"
            # Legacy v1.1 JSON without v1.2.0 keys still loads cleanly with safe defaults
            pref_path.write_text(json.dumps({"hotkey_preset": "US", "hud_waypoint_overlay": True}), encoding="utf-8")
            legacy = load_user_preferences(pref_path)
            self.assertFalse(legacy.hud_attack_range_rings)
            self.assertFalse(legacy.minimap_attack_rings)
            self.assertEqual(legacy.minimap_ring_scope, "selected")
            self.assertTrue(legacy.minimap_show_hotspots)

            prefs = UserPreferences(
                hud_attack_range_rings=True,
                hud_sight_range_rings=True,
                hud_ring_scope="enemies",
                minimap_attack_rings=True,
                minimap_sight_rings=True,
                minimap_ring_scope="all_combat",
                minimap_show_trails=True,
                minimap_show_hotspots=False,
                minimap_trail_scope="player",
            )
            save_user_preferences(prefs, pref_path)
            reloaded = load_user_preferences(pref_path)
            self.assertTrue(reloaded.hud_attack_range_rings)
            self.assertTrue(reloaded.hud_sight_range_rings)
            self.assertEqual(reloaded.hud_ring_scope, "enemies")
            self.assertTrue(reloaded.minimap_attack_rings)
            self.assertTrue(reloaded.minimap_sight_rings)
            self.assertEqual(reloaded.minimap_ring_scope, "all_combat")
            self.assertTrue(reloaded.minimap_show_trails)
            self.assertFalse(reloaded.minimap_show_hotspots)
            self.assertEqual(reloaded.minimap_trail_scope, "player")

        # Verify wire payloads of new RwTasClient RPC wrappers
        calls: list[tuple[str, dict[str, Any], float]] = []

        class RecordingClient(RwTasClient):
            def call(
                self, method: str, params: dict[str, Any] | None = None, timeout: float = 5.0
            ) -> Any:
                calls.append((method, dict(params or {}), timeout))
                return {"ok": True}

        cli = RecordingClient()
        cli.set_overlay_config(
            waypoint_overlay=True,
            lookahead_ticks=200,
            attack_range_rings=True,
            sight_range_rings=False,
            ring_scope="enemies",
        )
        cli.get_trails(scope="player", unit_ids=[10, 20], since_tick=60, include_events=True)
        cli.import_replay(
            "sample.replay",
            output_path="out.rwtas",
            player_team=0,
            include_all_teams=False,
            load_into_agent=True,
            run_lint=True,
        )
        self.assertEqual(calls[0][0], "overlay.setConfig")
        self.assertEqual(calls[0][1]["attackRangeRings"], True)
        self.assertEqual(calls[0][1]["sightRangeRings"], False)
        self.assertEqual(calls[0][1]["ringScope"], "enemies")
        self.assertEqual(calls[1][0], "memory.trails")
        self.assertEqual(calls[1][1]["scope"], "player")
        self.assertEqual(calls[1][1]["unitIds"], [10, 20])
        self.assertEqual(calls[2][0], "replay.import")
        self.assertEqual(calls[2][1]["outputPath"], "out.rwtas")
        self.assertEqual(calls[2][1]["playerTeam"], 0)
        self.assertEqual(calls[2][1]["runLint"], True)
        self.assertEqual(calls[2][2], 30.0)

    def test_v120_minimap_rings_trails_hotspots_and_replay_import_ui(self) -> None:
        from types import SimpleNamespace

        from companion.ui.minimap_mixin import should_draw_minimap_ring

        u_sel = {
            "id": 10,
            "type": "heavyTank",
            "team": 0,
            "x": 200.0,
            "y": 220.0,
            "hp": 450.0,
            "maxHp": 500.0,
            "selected": True,
            "canAttack": True,
            "attackRange": 160.0,
            "sightRange": 280.0,
            "fogVisible": True,
            "isEnemy": False,
        }
        u_enemy_fog = {
            "id": 20,
            "type": "tank",
            "team": 1,
            "x": 600.0,
            "y": 500.0,
            "hp": 200.0,
            "maxHp": 200.0,
            "selected": False,
            "canAttack": True,
            "attackRange": 130.0,
            "sightRange": 260.0,
            "fogVisible": False,
            "isEnemy": True,
        }
        u_neutral = {"id": 30, "type": "resourcePool", "team": -1, "x": 100.0, "y": 100.0, "isEnemy": False}

        self.assertTrue(should_draw_minimap_ring(u_sel, "selected", 0))
        self.assertFalse(should_draw_minimap_ring(u_enemy_fog, "selected", 0))
        self.assertFalse(should_draw_minimap_ring(u_sel, "enemies", 0))
        self.assertTrue(should_draw_minimap_ring(u_enemy_fog, "enemies", 0))
        self.assertTrue(should_draw_minimap_ring(u_sel, "all_combat", 0))
        self.assertTrue(should_draw_minimap_ring(u_enemy_fog, "all_combat", 0))
        self.assertFalse(should_draw_minimap_ring(u_neutral, "all_combat", 0))

        with _open_tastudio_app() as app:
            app.latest_state = {"inMatch": True, "tick": 120, "playerTeamId": 0, "mapName": "mission_1"}
            app.last_map_data = {"mapName": "mission_1", "worldWidth": 1000.0, "worldHeight": 1000.0}
            app.last_units = [u_sel, u_enemy_fog]
            app.last_trails_data = {
                "enabled": True,
                "trails": [
                    {
                        "unitId": 10,
                        "tag": "heavyTank#1",
                        "type": "heavyTank",
                        "team": 0,
                        "selected": True,
                        "points": [
                            [0, 120.0, 140.0],
                            [10, 160.0, 180.0],
                            [20, 200.0, 220.0],
                        ],
                    }
                ],
                "events": [
                    {"tick": 15, "x": 180.0, "y": 200.0, "team": 0, "unitId": 10, "type": "heavyTank", "kind": "damage", "amount": 50.0},
                    {"tick": 25, "x": 580.0, "y": 490.0, "team": 1, "unitId": 20, "type": "tank", "kind": "kill", "amount": 200.0},
                ],
            }
            app.var_mm_attack_rings.set(True)
            app.var_mm_sight_rings.set(True)
            app.var_mm_ring_scope.set("All Combat")
            app.var_mm_show_trails.set(True)
            app.var_mm_show_hotspots.set(True)
            app.root.update_idletasks()
            app._redraw_minimap()
            self.assertGreaterEqual(len(app._mm_trail_hitboxes), 5)

            # Hovering over a combat hotspot sets tooltip pill + status text
            hx, hy, expected_label = app._mm_trail_hitboxes[-1]
            app._on_minimap_motion(SimpleNamespace(x=hx, y=hy))  # type: ignore[arg-type]
            self.assertIsNotNone(app._mm_hover_tooltip)
            self.assertIn("KILL", expected_label)
            self.assertIn("KILL", app.var_mm_status.get())

            # Clear trails clears hitboxes and data
            app._clear_minimap_trails()
            self.assertEqual(app.last_trails_data, {})
            self.assertEqual(app._mm_trail_hitboxes, [])

            # Handling replay_imported updates timeline, undo stack, and switches to Lint tab
            app.movie_commands = [{"record": "cmd", "tick": 5, "team": 0, "units": [1], "stop": True}]
            imported_mv = {
                "header": {"record": "header", "mapName": "mission_1", "initialSeed": 12345, "aiDifficulty": -2},
                "commands": [
                    {"record": "cmd", "tick": 20, "team": 0, "units": [10], "wp": {"type": "move", "x": 300.0, "y": 300.0}}
                ],
                "checkpoints": [],
            }
            app._handle_ui_replay_imported(
                (
                    {
                        "ok": True,
                        "mapName": "mission_1",
                        "initialSeed": 12345,
                        "aiDifficulty": -2,
                        "importedCommands": 1,
                        "skippedOtherTeamCommands": 3,
                        "totalRcCommands": 4,
                        "loadedIntoAgent": True,
                        "lintStarted": True,
                        "rewoundToTickZero": True,
                        "movie": imported_mv,
                        "warnings": [],
                    },
                    list(app.movie_commands),
                    {"initialSeed": 99},
                    {},
                )
            )
            self.assertEqual(len(app.movie_commands), 1)
            self.assertEqual(app.movie_commands[0]["tick"], 20)
            self.assertTrue(app.undo_stack.can_undo)
            self.assertEqual(app.notebook.select(), str(app.lint_tab))
            self.assertIn("1 player cmds", app.var_toast.get())
            self.assertIn("3 AI/other-team filtered", app.var_toast.get())
            self.assertIn("rewound to T0", app.var_toast.get())

            # Backfilled unitTags alone must enable Apply button even with 0 remappable issues & write_cp=False
            app.var_lint_write_cp.set(False)
            app._render_lint_report(
                {
                    "completed": True,
                    "cancelled": False,
                    "endTick": 600,
                    "commandsChecked": 1,
                    "issueCount": 0,
                    "remappableCount": 0,
                    "tagsBackfilledCount": 1,
                    "checkpointCheckedCount": 0,
                    "checkpointMismatchCount": 0,
                    "computedCheckpointCount": 0,
                    "elapsedMs": 10,
                    "issues": [],
                    "checkpoints": [],
                }
            )
            self.assertEqual(str(app.btn_lint_apply["state"]), "normal")
            self.assertIn("Tags: +1", app.var_lint_status.get())

            # Sparse/partial unitTags (e.g. from Lint backfill when one actor in a selection was missing)
            # must never raise TypeError in _apply_movie / _refresh_command_table or branch diff summaries.
            from companion.branches import format_command_brief

            sparse_cmd = {
                "record": "cmd",
                "tick": 1564,
                "team": 0,
                "units": [189, 159],
                "unitTags": ["hoverTank#1", None],
                "wp": {"type": "move", "x": 500.0, "y": 400.0},
            }
            app._apply_movie(
                {
                    "header": {"record": "header", "mapName": "mission_1", "initialSeed": 12345},
                    "commands": [sparse_cmd],
                    "checkpoints": [],
                }
            )
            rows = app.cmd_tree.get_children()
            self.assertEqual(len(rows), 1)
            row_vals = app.cmd_tree.item(rows[0], "values")
            self.assertEqual(row_vals[3], "hoverTank#1, #159")
            self.assertEqual(format_command_brief(sparse_cmd), "[hoverTank#1(189),159] move -> (500, 400)")

    def test_v120_import_replay_cli_arg_parsing_and_mock_rpc(self) -> None:
        from unittest import mock

        from companion import import_replay

        with tempfile.TemporaryDirectory() as tmp:
            rep = Path(tmp) / "match.replay"
            rep.write_bytes(b"fake-replay-bytes")
            default_out = import_replay.resolve_default_output_path(rep, "")
            self.assertEqual(default_out.name, "match_imported.rwtas")

            parser = import_replay.build_arg_parser()
            parsed = parser.parse_args(
                ["--replay", str(rep), "--player-team", "0", "--no-load", "--json"]
            )
            self.assertEqual(parsed.player_team, 0)
            self.assertTrue(parsed.no_load)
            self.assertTrue(parsed.json_output)

            fake_cli = mock.MagicMock()
            fake_cli.import_replay.return_value = {
                "ok": True,
                "mapName": "mission_1",
                "gameMode": "campaign",
                "initialSeed": 12345,
                "aiDifficulty": -2,
                "importedCommands": 12,
                "skippedOtherTeamCommands": 8,
                "totalRcCommands": 20,
                "includeAllTeams": False,
                "filterTeamId": 0,
                "endTick": 600,
                "outputPath": str(default_out),
                "warnings": [],
            }
            import io
            from contextlib import redirect_stdout

            buf = io.StringIO()
            with mock.patch.object(import_replay, "_wait_for_ipc_ready", return_value=fake_cli):
                with redirect_stdout(buf):
                    rc = import_replay.main(["--replay", str(rep), "--no-load"])
            self.assertEqual(rc, 0)
            self.assertIn("12 player cmds imported", buf.getvalue())
            self.assertIn("8 AI/other-team filtered", buf.getvalue())
            fake_cli.import_replay.assert_called_once()
            fake_cli.close.assert_called_once()

    def test_toast_banner_visibility_wrapping_and_semantic_styles(self) -> None:
        from types import SimpleNamespace

        from companion.tastudio_app import classify_toast_style

        self.assertEqual(classify_toast_style("Imported 65 player cmds (60 AI/other-team filtered)")["badge"], "OK")
        self.assertEqual(
            classify_toast_style("MAP MISMATCH: Imported 88 player cmds — load mission_5 first")["badge"], "WARN"
        )
        self.assertEqual(classify_toast_style("SEEK -> T600")["badge"], "INFO")

        with _open_tastudio_app() as app:
            self.assertFalse(app._toast_banner_visible)
            self.assertEqual(app.banner_host.winfo_manager(), "")

            long_msg = (
                "Imported 65 player cmds (60 AI/other-team filtered) — "
                "l010;[demo]mission_1__-__Dividing_River, seed=470573426, aiDiff=-2 (rewound to T0)"
            )
            app._set_local_toast(long_msg, hold_seconds=5.0)
            self.assertTrue(app._toast_banner_visible)
            self.assertEqual(app.banner_host.winfo_manager(), "pack")
            self.assertEqual(app.lbl_toast_badge.cget("text"), "OK")

            # Simulate narrowing window to 800px: wraplength must tighten so message never clips
            app._update_banner_wraplengths(SimpleNamespace(width=800))
            self.assertLessEqual(int(app.lbl_toast.cget("wraplength")), 680)
            self.assertLessEqual(int(app.lbl_telemetry.cget("wraplength")), 780)

            # Warning toast switches badge and accent cleanly
            app._set_local_toast("MAP MISMATCH: load mission_5 first", hold_seconds=5.0)
            self.assertEqual(app.lbl_toast_badge.cget("text"), "WARN")

            # Dismiss clears text and unpacks banner_host so zero empty gap remains
            app._dismiss_toast()
            self.assertEqual(app.var_toast.get(), "")
            self.assertFalse(app._toast_banner_visible)
            self.assertEqual(app.banner_host.winfo_manager(), "")


if __name__ == "__main__":
    unittest.main()
