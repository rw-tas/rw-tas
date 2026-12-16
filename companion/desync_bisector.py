"""Automated Live Desync Bisector for RW-TAS (v1.2 #9).

Binary-searches over simulation ticks using `StateHasher` SHA-256 hashes to pinpoint the
exact first tick where a savestate reload, cross-architecture run (64-bit vs 32-bit), or
recorded `.rwtas` checkpoint diverges, then captures both `SavestateSidecar` field diffs
and plain-text `GameSaver` unified diffs at the diverging tick.

Zero third-party dependencies (pure Python 3.10+ stdlib).
"""

from __future__ import annotations

import argparse
import difflib
import json
import subprocess
import sys
import time
from collections.abc import Callable
from dataclasses import asdict, dataclass, field
from pathlib import Path
from typing import Any

from .launcher import LauncherConfig, launch_rusted_warfare, load_launcher_config, resolve_base_dir
from .rwtas_client import RpcError, RwTasClient
from .rwtas_format import load_rwtas_file

ProgressCallback = Callable[[str], None]


@dataclass
class BisectResult:
    """Structured output of a live desync bisection run."""

    mode: str
    start_tick: int
    end_tick: int
    diverged: bool
    first_desync_tick: int | None
    last_matching_tick: int | None
    probes: int
    elapsed_s: float
    hash_a: dict[str, Any] | None = None
    hash_b: dict[str, Any] | None = None
    sidecar_diffs: list[str] = field(default_factory=list)
    dump_diff_lines: list[str] = field(default_factory=list)
    checkpoint_results: list[dict[str, Any]] = field(default_factory=list)
    summary: str = ""

    def to_dict(self) -> dict[str, Any]:
        return asdict(self)

    def format_text_report(self) -> str:
        lines: list[str] = [
            f"=== RW-TAS Desync Bisector Report ({self.mode}) ===",
            f"Range       : T{self.start_tick} .. T{self.end_tick}",
            f"Status      : {'DESYNC DETECTED' if self.diverged else 'PASS (BIT-EXACT MATCH)'}",
            f"Probes      : {self.probes} ({self.elapsed_s:.2f}s)",
            f"Summary     : {self.summary}",
        ]
        if self.diverged:
            lines.append(f"Last Match  : {f'T{self.last_matching_tick}' if self.last_matching_tick is not None else 'none'}")
            lines.append(f"First Desync: T{self.first_desync_tick}")
            if self.hash_a:
                lines.append(
                    f"Side A      : combined={str(self.hash_a.get('combinedSha256', ''))[:16]} "
                    f"save={str(self.hash_a.get('saveSha256', ''))[:16]} "
                    f"rngState={self.hash_a.get('rngState')} rngCalls={self.hash_a.get('rngCalls')}"
                )
            if self.hash_b:
                lines.append(
                    f"Side B      : combined={str(self.hash_b.get('combinedSha256', ''))[:16]} "
                    f"save={str(self.hash_b.get('saveSha256', ''))[:16]} "
                    f"rngState={self.hash_b.get('rngState')} rngCalls={self.hash_b.get('rngCalls')}"
                )
            if self.sidecar_diffs:
                lines.append("")
                lines.append("--- SavestateSidecar Field Diffs ---")
                lines.extend(f"  * {d}" for d in self.sidecar_diffs)
            if self.dump_diff_lines:
                lines.append("")
                lines.append("--- Plain-Text GameSaver Diff (truncated) ---")
                lines.extend(self.dump_diff_lines)
        if self.checkpoint_results:
            lines.append("")
            lines.append("--- Checkpoint Verification Results ---")
            for cp in self.checkpoint_results:
                status = "OK" if cp.get("match") else "MISMATCH"
                lines.append(
                    f"  T{cp.get('tick')}: {status} "
                    f"(expected={str(cp.get('expected', ''))[:12]} actual={str(cp.get('actual', ''))[:12]})"
                )
        return "\n".join(lines) + "\n"


def bisect_first_divergence(
    lo: int,
    hi: int,
    is_equal_at_tick: Callable[[int], bool],
) -> tuple[int | None, int | None, int]:
    """Pure binary search over inclusive `[lo, hi]` for the earliest tick where `is_equal_at_tick` is False.

    Fast-path: checks `hi` first so an error-free run finishes in 1 probe.
    Returns `(first_desync_tick, last_matching_tick, probe_count)`.
    """
    if hi < lo:
        raise ValueError(f"hi ({hi}) must be >= lo ({lo})")

    probes = 1
    if is_equal_at_tick(hi):
        return None, hi, probes

    if lo == hi:
        return lo, None, probes

    probes += 1
    if not is_equal_at_tick(lo):
        return lo, None, probes

    match_tick = lo
    bad_tick = hi
    while bad_tick - match_tick > 1:
        mid = (match_tick + bad_tick) // 2
        probes += 1
        if is_equal_at_tick(mid):
            match_tick = mid
        else:
            bad_tick = mid
    return bad_tick, match_tick, probes


_SIDECAR_SCALAR_KEYS: tuple[str, ...] = (
    "tick",
    "igtMs",
    "globalSeed",
    "tasRngState",
    "tasRngCallCount",
    "corpseCounter",
    "stepAccum",
    "tickScale",
    "lastTickDelta",
    "stepRate",
    "victory",
    "defeat",
    "modalOpen",
    "hasMissionEngine",
    "missionTriggerTime",
    "missionVictoryTime",
    "missionBriefingPending",
    "missionCameraPanCooldown",
    "geoMaxTeam",
    "geoCellCount",
    "mapFogRefreshTimer",
    "pathRequestCount",
    "pathInFlightCount",
    "pathUnitBindingCount",
    "unitAiLinkCount",
    "unitRuntimeCount",
    "treeVisualCount",
    "pendingAiCommandCount",
    "liveUnitOrderCount",
    "liveUnitOrderHash",
    "projectileExtraCount",
)


def diff_sidecar_maps(a: dict[str, Any] | None, b: dict[str, Any] | None) -> list[str]:
    """Compares two `hash.capture(includeSidecar=True)` sidecar dictionaries field-by-field."""
    if not a and not b:
        return []
    if not a or not b:
        return [f"sidecar presence mismatch: A={'present' if a else 'missing'} vs B={'present' if b else 'missing'}"]

    diffs: list[str] = []
    for key in _SIDECAR_SCALAR_KEYS:
        va = a.get(key)
        vb = b.get(key)
        if va != vb:
            diffs.append(f"{key}: A={va!r} != B={vb!r}")

    raw_ta = a.get("teams")
    raw_tb = b.get("teams")
    teams_a: list[Any] = raw_ta if isinstance(raw_ta, list) else []
    teams_b: list[Any] = raw_tb if isinstance(raw_tb, list) else []
    if len(teams_a) != len(teams_b):
        diffs.append(f"teams.length: A={len(teams_a)} != B={len(teams_b)}")
    else:
        for idx, (ta, tb) in enumerate(zip(teams_a, teams_b, strict=True)):
            if ta != tb:
                sa = ta.get("summary", str(ta)) if isinstance(ta, dict) else str(ta)
                sb = tb.get("summary", str(tb)) if isinstance(tb, dict) else str(tb)
                diffs.append(f"team[{idx}]: A={sa} != B={sb}")
    return diffs


def diff_plain_text_dumps(dump_a: str, dump_b: str, *, max_lines: int = 120) -> list[str]:
    """Computes a capped unified diff between two RW plain-text `GameSaver` dumps."""
    if not dump_a and not dump_b:
        return []
    a_lines = dump_a.splitlines()
    b_lines = dump_b.splitlines()
    diff_iter = difflib.unified_diff(a_lines, b_lines, fromfile="side_A", tofile="side_B", n=3, lineterm="")
    out: list[str] = []
    for line in diff_iter:
        out.append(line)
        if len(out) >= max_lines:
            out.append(f"... (truncated at {max_lines} diff lines)")
            break
    return out


def wait_for_match_ready(client: RwTasClient, timeout_s: float = 45.0) -> dict[str, Any]:
    """Polls `state.get` until the connected RW-TAS instance finishes loading into a match."""
    deadline = time.monotonic() + timeout_s
    while time.monotonic() < deadline:
        try:
            st = client.get_state()
            if st.get("inMatch"):
                return st
        except (RpcError, TimeoutError, OSError):
            pass
        time.sleep(0.2)
    raise TimeoutError(f"Timed out after {timeout_s:.1f}s waiting for RW match to load")


def seek_and_capture(
    client: RwTasClient,
    tick: int,
    *,
    force_reload: bool = False,
    reload_before_tick: int | None = None,
    include_dump: bool = False,
    include_sidecar: bool = False,
    timeout_s: float = 45.0,
) -> dict[str, Any]:
    """Seeks a live RW-TAS instance to exact `tick` and captures its SHA-256 state hash."""
    res = client.seek_to_tick(
        tick,
        force_reload=force_reload,
        reload_before_tick=reload_before_tick,
    )
    if not res.get("ok"):
        raise RuntimeError(f"seek_to_tick({tick}) failed: {res}")

    deadline = time.monotonic() + timeout_s
    while time.monotonic() < deadline:
        st = client.get_state()
        seeking = st.get("seeking") or {}
        if not seeking.get("active") and int(st.get("tick", -1)) == tick and st.get("paused"):
            return client.capture_hash(include_dump=include_dump, include_sidecar=include_sidecar)
        time.sleep(0.03)
    raise TimeoutError(f"Timed out after {timeout_s:.1f}s waiting for seek to T{tick}")


def _hashes_match(ha: dict[str, Any], hb: dict[str, Any]) -> bool:
    return bool(ha.get("combinedSha256")) and ha.get("combinedSha256") == hb.get("combinedSha256")


def bisect_savestate(
    client: Any,
    save_tick: int,
    target_tick: int,
    *,
    timeout_s: float = 45.0,
    progress_cb: ProgressCallback | None = None,
) -> BisectResult:
    """Bisects continuous-from-T0 execution vs savestate-reloaded-at-`save_tick` execution on one client."""
    if save_tick < 0 or target_tick < save_tick:
        raise ValueError(f"Invalid range: save_tick={save_tick}, target_tick={target_tick}")
    t0 = time.monotonic()

    def _log(msg: str) -> None:
        if progress_cb is not None:
            progress_cb(msg)

    _log(f"[savestate] Pinning Greenzone snapshot at T{save_tick}...")
    seek_and_capture(client, save_tick, force_reload=True, reload_before_tick=0, timeout_s=timeout_s)
    client.capture_greenzone()

    cache_a: dict[int, dict[str, Any]] = {}
    cache_b: dict[int, dict[str, Any]] = {}

    def _probe(tick: int) -> bool:
        ha = seek_and_capture(client, tick, force_reload=True, reload_before_tick=0, timeout_s=timeout_s)
        hb = seek_and_capture(client, tick, force_reload=True, reload_before_tick=save_tick, timeout_s=timeout_s)
        cache_a[tick] = ha
        cache_b[tick] = hb
        eq = _hashes_match(ha, hb)
        _log(
            f"[savestate] Probe T{tick}: {'MATCH' if eq else 'DESYNC'} "
            f"(cont={str(ha.get('combinedSha256', ''))[:10]} reload={str(hb.get('combinedSha256', ''))[:10]})"
        )
        return eq

    first_bad, last_ok, probes = bisect_first_divergence(save_tick, target_tick, _probe)

    if first_bad is None:
        return BisectResult(
            mode="savestate",
            start_tick=save_tick,
            end_tick=target_tick,
            diverged=False,
            first_desync_tick=None,
            last_matching_tick=last_ok,
            probes=probes,
            elapsed_s=time.monotonic() - t0,
            hash_a=cache_a.get(target_tick),
            hash_b=cache_b.get(target_tick),
            summary=f"Continuous vs savestate-reloaded @T{save_tick} matched bit-for-bit at T{target_tick}.",
        )

    _log(f"[savestate] Capturing full sidecar & plain-text GameSaver diff at T{first_bad}...")
    ha_full = seek_and_capture(
        client,
        first_bad,
        force_reload=True,
        reload_before_tick=0,
        include_dump=True,
        include_sidecar=True,
        timeout_s=timeout_s,
    )
    hb_full = seek_and_capture(
        client,
        first_bad,
        force_reload=True,
        reload_before_tick=save_tick,
        include_dump=True,
        include_sidecar=True,
        timeout_s=timeout_s,
    )
    sc_diffs = diff_sidecar_maps(ha_full.get("sidecar"), hb_full.get("sidecar"))
    dump_diffs = diff_plain_text_dumps(str(ha_full.get("plainTextDump", "")), str(hb_full.get("plainTextDump", "")))
    return BisectResult(
        mode="savestate",
        start_tick=save_tick,
        end_tick=target_tick,
        diverged=True,
        first_desync_tick=first_bad,
        last_matching_tick=last_ok,
        probes=probes,
        elapsed_s=time.monotonic() - t0,
        hash_a=_strip_large_dump(ha_full),
        hash_b=_strip_large_dump(hb_full),
        sidecar_diffs=sc_diffs,
        dump_diff_lines=dump_diffs,
        summary=f"First savestate desync at T{first_bad} (save @T{save_tick}; {len(sc_diffs)} sidecar diffs).",
    )


def bisect_cross_clients(
    client_a: Any,
    client_b: Any,
    start_tick: int,
    end_tick: int,
    *,
    timeout_s: float = 45.0,
    progress_cb: ProgressCallback | None = None,
) -> BisectResult:
    """Binary-searches two independent live RW-TAS instances (e.g. 64-bit vs 32-bit) over `[start_tick, end_tick]`."""
    if start_tick < 0 or end_tick < start_tick:
        raise ValueError(f"Invalid range: start_tick={start_tick}, end_tick={end_tick}")
    t0 = time.monotonic()

    def _log(msg: str) -> None:
        if progress_cb is not None:
            progress_cb(msg)

    cache_a: dict[int, dict[str, Any]] = {}
    cache_b: dict[int, dict[str, Any]] = {}

    def _probe(tick: int) -> bool:
        ha = seek_and_capture(client_a, tick, timeout_s=timeout_s)
        hb = seek_and_capture(client_b, tick, timeout_s=timeout_s)
        cache_a[tick] = ha
        cache_b[tick] = hb
        eq = _hashes_match(ha, hb)
        _log(
            f"[cross] Probe T{tick}: {'MATCH' if eq else 'DESYNC'} "
            f"(A={str(ha.get('combinedSha256', ''))[:10]} B={str(hb.get('combinedSha256', ''))[:10]})"
        )
        return eq

    first_bad, last_ok, probes = bisect_first_divergence(start_tick, end_tick, _probe)
    if first_bad is None:
        return BisectResult(
            mode="cross",
            start_tick=start_tick,
            end_tick=end_tick,
            diverged=False,
            first_desync_tick=None,
            last_matching_tick=last_ok,
            probes=probes,
            elapsed_s=time.monotonic() - t0,
            hash_a=cache_a.get(end_tick),
            hash_b=cache_b.get(end_tick),
            summary=f"Client A and Client B matched bit-for-bit at T{end_tick}.",
        )

    _log(f"[cross] Capturing full sidecar & plain-text GameSaver diff at T{first_bad}...")
    ha_full = seek_and_capture(client_a, first_bad, include_dump=True, include_sidecar=True, timeout_s=timeout_s)
    hb_full = seek_and_capture(client_b, first_bad, include_dump=True, include_sidecar=True, timeout_s=timeout_s)
    sc_diffs = diff_sidecar_maps(ha_full.get("sidecar"), hb_full.get("sidecar"))
    dump_diffs = diff_plain_text_dumps(str(ha_full.get("plainTextDump", "")), str(hb_full.get("plainTextDump", "")))
    return BisectResult(
        mode="cross",
        start_tick=start_tick,
        end_tick=end_tick,
        diverged=True,
        first_desync_tick=first_bad,
        last_matching_tick=last_ok,
        probes=probes,
        elapsed_s=time.monotonic() - t0,
        hash_a=_strip_large_dump(ha_full),
        hash_b=_strip_large_dump(hb_full),
        sidecar_diffs=sc_diffs,
        dump_diff_lines=dump_diffs,
        summary=f"First cross-instance desync at T{first_bad} ({len(sc_diffs)} sidecar diffs, {len(dump_diffs)} dump diff lines).",
    )


def bisect_checkpoints(
    client: Any,
    checkpoints: dict[int, str],
    *,
    timeout_s: float = 45.0,
    progress_cb: ProgressCallback | None = None,
) -> BisectResult:
    """Verifies recorded `.rwtas` SHA-256 checkpoints using binary search to locate the earliest divergence."""
    t0 = time.monotonic()
    sorted_ticks = sorted(int(k) for k in checkpoints)
    if not sorted_ticks:
        return BisectResult(
            mode="checkpoints",
            start_tick=0,
            end_tick=0,
            diverged=False,
            first_desync_tick=None,
            last_matching_tick=None,
            probes=0,
            elapsed_s=time.monotonic() - t0,
            summary="No checkpoints present in movie.",
        )

    def _log(msg: str) -> None:
        if progress_cb is not None:
            progress_cb(msg)

    cp_records: dict[int, dict[str, Any]] = {}

    def _probe_idx(idx: int) -> bool:
        tick = sorted_ticks[idx]
        expected = checkpoints[tick]
        snap = seek_and_capture(client, tick, timeout_s=timeout_s)
        actual = str(snap.get("combinedSha256", ""))
        ok = actual == expected
        cp_records[tick] = {"tick": tick, "expected": expected, "actual": actual, "match": ok}
        _log(f"[checkpoints] Probe T{tick}: {'MATCH' if ok else 'MISMATCH'} (actual={actual[:10]} expected={expected[:10]})")
        return ok

    bad_idx, ok_idx, probes = bisect_first_divergence(0, len(sorted_ticks) - 1, _probe_idx)
    ordered_records = [cp_records[t] for t in sorted(cp_records)]

    if bad_idx is None:
        last_t = sorted_ticks[ok_idx] if ok_idx is not None else sorted_ticks[-1]
        return BisectResult(
            mode="checkpoints",
            start_tick=sorted_ticks[0],
            end_tick=sorted_ticks[-1],
            diverged=False,
            first_desync_tick=None,
            last_matching_tick=last_t,
            probes=probes,
            elapsed_s=time.monotonic() - t0,
            checkpoint_results=ordered_records,
            summary=f"All {len(sorted_ticks)} checkpoints verified bit-exact through T{sorted_ticks[-1]}.",
        )

    bad_tick = sorted_ticks[bad_idx]
    prev_ok_tick = sorted_ticks[ok_idx] if ok_idx is not None else None
    full_snap = seek_and_capture(client, bad_tick, include_sidecar=True, timeout_s=timeout_s)
    return BisectResult(
        mode="checkpoints",
        start_tick=sorted_ticks[0],
        end_tick=sorted_ticks[-1],
        diverged=True,
        first_desync_tick=bad_tick,
        last_matching_tick=prev_ok_tick,
        probes=probes,
        elapsed_s=time.monotonic() - t0,
        hash_a=_strip_large_dump(full_snap),
        checkpoint_results=ordered_records,
        summary=(
            f"Earliest checkpoint mismatch at T{bad_tick} "
            f"(last matching checkpoint: {f'T{prev_ok_tick}' if prev_ok_tick is not None else 'none'})."
        ),
    )


def _strip_large_dump(snap: dict[str, Any]) -> dict[str, Any]:
    out = dict(snap)
    if "plainTextDump" in out:
        raw = str(out.pop("plainTextDump"))
        out["plainTextDumpLines"] = len(raw.splitlines())
    return out


def _connect_with_retry(
    host: str,
    port: int,
    timeout_s: float = 35.0,
    proc: subprocess.Popen[bytes] | None = None,
) -> RwTasClient:
    client = RwTasClient(host=host, port=port)
    deadline = time.monotonic() + timeout_s
    last_err: Exception | None = None
    while time.monotonic() < deadline:
        if proc is not None and proc.poll() is not None:
            raise RuntimeError(
                f"Spawned RW-TAS process on port {port} exited early (code {proc.returncode})"
            )
        try:
            client.connect(timeout=1.5)
            return client
        except Exception as exc:
            last_err = exc
            time.sleep(0.25)
    raise TimeoutError(f"Could not connect to ws://{host}:{port}/ within {timeout_s:.1f}s ({last_err})")


def _spawn_silent_instance(
    *,
    arch: str,
    port: int,
    map_path: str,
    seed: int | None,
    movie_path: str | None,
    steam_rw_dir: str | None,
    tag: str,
) -> subprocess.Popen[bytes]:
    base_dir = resolve_base_dir()
    cfg = load_launcher_config(auto_detect=True)
    if steam_rw_dir:
        cfg.steam_rw_dir = steam_rw_dir
    worker_cfg = LauncherConfig(
        steam_rw_dir=cfg.steam_rw_dir,
        arch=arch,
        width=320,
        height=240,
        start_paused=True,
        no_sound=True,
        auto_dismiss_briefing=True,
        ipc_port=port,
    )
    extra: list[str] = [
        f"-Drwtas.autoLoadMap={map_path}",
        "-Drwtas.suppressSettingsSave=true",
        "-Drwtas.forceWindowed=true",
    ]
    if seed is not None:
        extra.append(f"-Drwtas.fixedSeed={seed}")
    if movie_path:
        extra.append(f"-Drwtas.movieFile={Path(movie_path).resolve()}")
        extra.append("-Drwtas.movieMode=playback")
    return launch_rusted_warfare(
        worker_cfg,
        base_dir=base_dir,
        extra_jvm_args=extra,
        log_filename=f"bisect-{tag}.log",
    )


def _terminate_procs(procs: list[subprocess.Popen[bytes]]) -> None:
    for proc in procs:
        if proc.poll() is None:
            proc.terminate()
    for proc in procs:
        if proc.poll() is None:
            try:
                proc.wait(timeout=4.0)
            except subprocess.TimeoutExpired:
                proc.kill()


def _build_arg_parser() -> argparse.ArgumentParser:
    p = argparse.ArgumentParser(description="RW-TAS Live Desync Bisector")
    p.add_argument("--mode", choices=("savestate", "cross", "checkpoints"), default="savestate")
    p.add_argument("--host", default="127.0.0.1")
    p.add_argument("--port", type=int, default=43980, help="Live RW-TAS IPC port (savestate / checkpoints modes)")
    p.add_argument("--port-a", type=int, default=44310, help="Side A IPC port (cross mode)")
    p.add_argument("--port-b", type=int, default=44311, help="Side B IPC port (cross mode)")
    p.add_argument("--save-tick", type=int, default=300, help="Savestate tick (savestate mode)")
    p.add_argument("--start-tick", type=int, default=0, help="Start tick (cross mode)")
    p.add_argument("--target-tick", type=int, default=600, help="End / target tick (savestate & cross modes)")
    p.add_argument("--movie", default="", help="Path to .rwtas movie file (required for checkpoints mode)")
    p.add_argument("--spawn", action="store_true", help="Auto-launch temporary silent 320x240 RW-TAS worker(s)")
    p.add_argument(
        "--map",
        default="maps/normal/l010;[demo]mission_1__-__Dividing_River.tmx",
        help="Map path when using --spawn",
    )
    p.add_argument("--seed", type=int, default=12345, help="Fixed seed when using --spawn")
    p.add_argument("--arch-a", choices=("64", "32"), default="64", help="Side A arch when using --spawn")
    p.add_argument("--arch-b", choices=("64", "32"), default="32", help="Side B arch when using --spawn in cross mode")
    p.add_argument("--steam-rw-dir", default="", help="Optional explicit Steam Rusted Warfare path")
    p.add_argument("--timeout", type=float, default=45.0, help="Per-seek timeout in seconds")
    p.add_argument("--report-json", default="", help="Optional path to write JSON report")
    p.add_argument("--report-txt", default="", help="Optional path to write plain-text report")
    return p


def _run_cli(args: argparse.Namespace) -> BisectResult:
    procs: list[subprocess.Popen[bytes]] = []
    clients: list[RwTasClient] = []
    try:
        if args.mode == "cross":
            if args.spawn:
                print(f"[BISECT] Spawning Side A ({args.arch_a}-bit, port {args.port_a}) & Side B ({args.arch_b}-bit, port {args.port_b})...")
                procs.append(
                    _spawn_silent_instance(
                        arch=args.arch_a,
                        port=args.port_a,
                        map_path=args.map,
                        seed=args.seed,
                        movie_path=args.movie or None,
                        steam_rw_dir=args.steam_rw_dir or None,
                        tag=f"a-{args.arch_a}",
                    )
                )
                procs.append(
                    _spawn_silent_instance(
                        arch=args.arch_b,
                        port=args.port_b,
                        map_path=args.map,
                        seed=args.seed,
                        movie_path=args.movie or None,
                        steam_rw_dir=args.steam_rw_dir or None,
                        tag=f"b-{args.arch_b}",
                    )
                )
            ca = _connect_with_retry(
                args.host,
                args.port_a,
                timeout_s=args.timeout,
                proc=procs[0] if len(procs) >= 1 else None,
            )
            cb = _connect_with_retry(
                args.host,
                args.port_b,
                timeout_s=args.timeout,
                proc=procs[1] if len(procs) >= 2 else None,
            )
            clients.extend([ca, cb])
            wait_for_match_ready(ca, timeout_s=args.timeout)
            wait_for_match_ready(cb, timeout_s=args.timeout)
            return bisect_cross_clients(
                ca,
                cb,
                args.start_tick,
                args.target_tick,
                timeout_s=args.timeout,
                progress_cb=print,
            )

        if args.spawn:
            print(f"[BISECT] Spawning silent RW-TAS ({args.arch_a}-bit, port {args.port})...")
            procs.append(
                _spawn_silent_instance(
                    arch=args.arch_a,
                    port=args.port,
                    map_path=args.map,
                    seed=args.seed,
                    movie_path=args.movie or None,
                    steam_rw_dir=args.steam_rw_dir or None,
                    tag=f"single-{args.arch_a}",
                )
            )
        client = _connect_with_retry(
            args.host,
            args.port,
            timeout_s=args.timeout,
            proc=procs[0] if procs else None,
        )
        clients.append(client)
        wait_for_match_ready(client, timeout_s=args.timeout)

        if args.mode == "savestate":
            return bisect_savestate(
                client,
                args.save_tick,
                args.target_tick,
                timeout_s=args.timeout,
                progress_cb=print,
            )

        if not args.movie:
            raise ValueError("--movie is required when --mode checkpoints")
        movie = load_rwtas_file(Path(args.movie))
        cp_map: dict[int, str] = {}
        for cp in movie.checkpoints:
            if isinstance(cp, dict) and "tick" in cp and "combinedSha256" in cp:
                cp_map[int(cp["tick"])] = str(cp["combinedSha256"])
        return bisect_checkpoints(client, cp_map, timeout_s=args.timeout, progress_cb=print)
    finally:
        for c in clients:
            try:
                c.close()
            except Exception:
                pass
        _terminate_procs(procs)


def main(argv: list[str] | None = None) -> int:
    parser = _build_arg_parser()
    args = parser.parse_args(argv)
    try:
        result = _run_cli(args)
    except Exception as exc:
        print(f"[BISECT] ERROR: {exc}", file=sys.stderr)
        return 2

    text_report = result.format_text_report()
    print("")
    print(text_report, end="")
    if args.report_json:
        p_json = Path(args.report_json)
        p_json.parent.mkdir(parents=True, exist_ok=True)
        p_json.write_text(json.dumps(result.to_dict(), indent=2) + "\n", encoding="utf-8")
    if args.report_txt:
        p_txt = Path(args.report_txt)
        p_txt.parent.mkdir(parents=True, exist_ok=True)
        p_txt.write_text(text_report, encoding="utf-8")
    return 1 if result.diverged else 0


if __name__ == "__main__":
    raise SystemExit(main())
