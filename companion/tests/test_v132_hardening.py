"""Comprehensive tests for RW-TAS v1.3.2 Python companion hardening.

Covers:
1. v1.3.2 IPC wire payloads (`state.get`, `control.setTrialMode`, 30s `capture_hash` / `import_replay` timeouts).
2. `TasOptimizer` & `SeedHunter` `Workers=1` `set_trial_mode(True)` -> `finally: set_trial_mode(False)` (including exceptions & graceful fallback).
3. Serialized RPC executor FIFO ordering, in-flight poll coalescing, `greenzone.version` caching,
   `movie.revision` refresh on same-length in-place edits, and immediate MP cache clearing.
4. Rotating `tastudio.log` creation, Steam/`steamapps` write refusal, background exception logging,
   and scrubbed/size-capped inclusion in `export_diagnostic_bundle`.
5. Scripting sandbox safe helper classes & `@dataclass` (`__init__` only) + negative security suite.
"""

from __future__ import annotations

import contextlib
import gc
import logging
import queue
import tempfile
import threading
import time
import tkinter as tk
import unittest
import zipfile
from collections.abc import Iterator
from pathlib import Path
from typing import TYPE_CHECKING, Any

from companion.diagnostics import export_diagnostic_bundle
from companion.launcher import LauncherConfig
from companion.logging_setup import (
    close_companion_logging,
    configure_companion_logging,
    is_steam_or_steamapps_path,
    resolve_safe_log_path,
)
from companion.optimizer import (
    IntRange,
    TasOptimizer,
    make_command_perturbation_builder,
    obj_combat_advantage,
)
from companion.rwtas_client import RpcError, RwTasClient
from companion.rwtas_format import RwtasMovie
from companion.scripting import (
    ScriptSecurityError,
    TasScriptContext,
    _safe_build_class,
    run_optimizer_script_source,
    run_reactive_compile_source,
    run_script_source,
    validate_script_source,
)
from companion.seed_hunter import SeedHunter
from companion.ui.host_protocol import SerializedRpcExecutor, TaStudioHostProtocol

if TYPE_CHECKING:
    from companion.tastudio_app import TaStudioApp


def _drain_ui_queue(app: TaStudioApp, timeout_s: float = 2.0, expected_min: int = 1) -> int:
    processed = 0
    deadline = time.monotonic() + timeout_s
    while time.monotonic() < deadline:
        drained_now = 0
        while True:
            try:
                kind, payload = app._ui_queue.get_nowait()
            except queue.Empty:
                break
            handler = app._ui_handlers.get(kind)
            if handler is not None:
                handler(payload)
            processed += 1
            drained_now += 1
        if processed >= expected_min and drained_now == 0:
            break
        time.sleep(0.01)
    return processed


@contextlib.contextmanager
def _open_tastudio_app(
    *,
    preferences_path: Path | None = None,
    log_path: Path | None = None,
) -> Iterator[TaStudioApp]:
    from companion.tastudio_app import TaStudioApp, _ensure_tcl_tk_env

    _ensure_tcl_tk_env()
    gc.collect()
    app: TaStudioApp | None = None
    last_err: Exception | None = None
    with tempfile.TemporaryDirectory() as tmp_dir:
        pref_file = preferences_path if preferences_path is not None else (Path(tmp_dir) / "prefs.json")
        for attempt in range(2):
            try:
                app = TaStudioApp(
                    auto_connect=False,
                    preferences_path=pref_file,
                    save_prefs_on_close=False,
                    log_path=log_path,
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


class _TrialModeFakeClient:
    """Minimal live client tracking `set_trial_mode` and `get_state` invocations."""

    connected = True

    def __init__(self, *, fail_trial_mode: bool = False) -> None:
        self.tick = 0
        self.seed = 100
        self.mode = "OFF"
        self.cmds: list[dict[str, Any]] = []
        self.trial_mode_calls: list[bool] = []
        self.state_calls: list[dict[str, Any]] = []
        self._fail_trial_mode = fail_trial_mode

    def set_trial_mode(self, enabled: bool) -> dict[str, Any]:
        if self._fail_trial_mode:
            raise RpcError(-32601, "Method not found: control.setTrialMode")
        self.trial_mode_calls.append(bool(enabled))
        return {"ok": True, "trialMode": bool(enabled)}

    def get_state(
        self,
        include_greenzone_ticks: bool = True,
        known_greenzone_version: int | None = None,
    ) -> dict[str, Any]:
        self.state_calls.append(
            {
                "include_greenzone_ticks": include_greenzone_ticks,
                "known_greenzone_version": known_greenzone_version,
            }
        )
        return {
            "inMatch": True,
            "tick": self.tick,
            "igtMs": self.tick * 16,
            "seed": self.seed,
            "paused": True,
            "victory": False,
            "defeat": False,
            "modalOpen": False,
            "playerTeamId": 0,
            "pendingSteps": 0,
            "seeking": {"active": False, "targetTick": self.tick},
            "movie": {"mode": self.mode, "commandCount": len(self.cmds)},
        }

    def set_movie_mode(self, mode: str) -> dict[str, Any]:
        self.mode = mode
        return {"ok": True}

    def capture_greenzone(self) -> dict[str, Any]:
        return {"ok": True, "tick": self.tick}

    def rewind_tick_zero(self) -> dict[str, Any]:
        self.tick = 0
        return {"ok": True, "tick": 0}

    def replace_all_commands(
        self,
        commands: list[dict[str, Any]],
        increment_rerecord: bool = False,
        auto_resync: bool = False,
        initial_seed: int | None = None,
        ai_difficulty: int | None = None,
    ) -> dict[str, Any]:
        _ = (increment_rerecord, auto_resync, ai_difficulty)
        self.cmds = list(commands)
        if initial_seed is not None:
            self.seed = int(initial_seed)
        return {"ok": True}

    def seek_to_tick(
        self,
        tick: int,
        force_reload: bool = False,
        reload_before_tick: int | None = None,
        stop_on_outcome: bool = False,
    ) -> dict[str, Any]:
        _ = (force_reload, reload_before_tick, stop_on_outcome)
        self.tick = int(tick)
        return {"ok": True}

    def cancel_seek(self) -> dict[str, Any]:
        return {"ok": True}

    def dismiss_modal(self) -> dict[str, Any]:
        return {"ok": True}

    def get_units(self, **_kw: Any) -> dict[str, Any]:
        return {
            "tick": self.tick,
            "units": [
                {"id": 1, "team": 0, "hp": 500.0, "maxHp": 500.0, "isEnemy": False, "dead": False},
                {"id": 2, "team": 1, "hp": 200.0, "maxHp": 400.0, "isEnemy": True, "dead": False},
            ],
        }

    def get_teams(self) -> dict[str, Any]:
        return {"tick": self.tick, "teams": [{"teamId": 0, "credits": 1000.0}]}

    def get_ai(self, team: int | None = None) -> dict[str, Any]:
        _ = team
        return {"tick": self.tick, "aiTeams": []}


class _LegacyNoTrialModeClient(_TrialModeFakeClient):
    """Fake client representing an older RW-TAS agent without `set_trial_mode`."""

    set_trial_mode = None  # type: ignore[assignment]


class V132HardeningTests(unittest.TestCase):
    # ------------------------------------------------------------------
    # 1. Wire Contract (`rwtas_client.py`)
    # ------------------------------------------------------------------

    def test_v132_client_wire_payloads_and_timeouts(self) -> None:
        recorded: list[tuple[str, dict[str, Any], float]] = []

        class RecordingClient(RwTasClient):
            def call(
                self, method: str, params: dict[str, Any] | None = None, timeout: float = 5.0
            ) -> Any:
                recorded.append((method, dict(params or {}), timeout))
                return {"ok": True}

        cli = RecordingClient()
        cli.get_state()
        cli.get_state(include_greenzone_ticks=False)
        cli.get_state(known_greenzone_version=0)
        cli.get_state(include_greenzone_ticks=False, known_greenzone_version=42)
        cli.set_trial_mode(True)
        cli.set_trial_mode(False)
        cli.capture_hash()
        cli.capture_hash(include_dump=True, include_sidecar=True)
        cli.import_replay("demo.replay")

        self.assertEqual(recorded[0], ("state.get", {}, 5.0))
        self.assertEqual(recorded[1], ("state.get", {"includeGreenzoneTicks": False}, 5.0))
        self.assertEqual(recorded[2], ("state.get", {"knownGreenzoneVersion": 0}, 5.0))
        self.assertEqual(
            recorded[3],
            ("state.get", {"includeGreenzoneTicks": False, "knownGreenzoneVersion": 42}, 5.0),
        )
        self.assertEqual(recorded[4], ("control.setTrialMode", {"enabled": True}, 5.0))
        self.assertEqual(recorded[5], ("control.setTrialMode", {"enabled": False}, 5.0))
        self.assertEqual(recorded[6], ("hash.capture", {}, 30.0))
        self.assertEqual(
            recorded[7],
            ("hash.capture", {"includeDump": True, "includeSidecar": True}, 30.0),
        )
        self.assertEqual(recorded[8][0], "replay.import")
        self.assertEqual(recorded[8][2], 30.0)

    # ------------------------------------------------------------------
    # 2. Optimizer & SeedHunter Single-Worker `set_trial_mode` Lifecycle
    # ------------------------------------------------------------------

    def test_v132_optimizer_trial_mode_normal_exception_and_fallback(self) -> None:
        base_cmds = [
            {"record": "cmd", "tick": 10, "team": 0, "units": [1], "wp": {"type": "move", "x": 100.0, "y": 100.0}}
        ]
        builder = make_command_perturbation_builder(0, tick_param="dt", dx_param=None, dy_param=None)

        # Normal run: True before sweep, False in finally; state polls omit greenzone ticks
        cli = _TrialModeFakeClient()
        opt = TasOptimizer(cli, base_cmds, baseline_tick=0, eval_tick=60, poll_interval_s=0.0)
        res = opt.run_search(
            strategy="grid",
            param_space=[IntRange("dt", -1, 1, step=1)],
            builder=builder,
            objective=obj_combat_advantage(),
            max_trials=3,
        )
        self.assertEqual(len(res.trials), 3)
        self.assertEqual(cli.trial_mode_calls, [True, False])
        self.assertTrue(cli.state_calls)
        self.assertTrue(all(call["include_greenzone_ticks"] is False for call in cli.state_calls))

        # Exception mid-sweep: finally MUST still restore set_trial_mode(False)
        cli_err = _TrialModeFakeClient()
        opt_err = TasOptimizer(cli_err, base_cmds, baseline_tick=0, eval_tick=60, poll_interval_s=0.0)

        def exploding_builder(_p: dict[str, Any], _b: list[dict[str, Any]]) -> list[dict[str, Any]]:
            raise RuntimeError("boom in builder")

        with self.assertRaisesRegex(RuntimeError, "boom in builder"):
            opt_err.run_search(
                strategy="grid",
                param_space=[IntRange("dt", 0, 1, step=1)],
                builder=exploding_builder,
                objective=obj_combat_advantage(),
                max_trials=2,
            )
        self.assertEqual(cli_err.trial_mode_calls, [True, False])

        # Re-entrant guard (CLI/GUI pattern: prepare_baseline + run_search(evaluate_baseline=False))
        cli_re = _TrialModeFakeClient()
        opt_re = TasOptimizer(cli_re, base_cmds, baseline_tick=0, eval_tick=60, poll_interval_s=0.0)
        with opt_re._trial_mode_guard():
            opt_re.prepare_baseline()
            opt_re.run_search(
                strategy="grid",
                param_space=[IntRange("dt", 0, 1, step=1)],
                builder=builder,
                objective=obj_combat_advantage(),
                max_trials=2,
                evaluate_baseline=False,
            )
        self.assertEqual(cli_re.trial_mode_calls, [True, False])

        # Graceful fallback for older agents returning -32601 or fakes lacking set_trial_mode
        for fallback_cli in (_TrialModeFakeClient(fail_trial_mode=True), _LegacyNoTrialModeClient()):
            opt_fb = TasOptimizer(fallback_cli, base_cmds, baseline_tick=0, eval_tick=60, poll_interval_s=0.0)
            res_fb = opt_fb.run_search(
                strategy="grid",
                param_space=[IntRange("dt", 0, 1, step=1)],
                builder=builder,
                objective=obj_combat_advantage(),
                max_trials=2,
            )
            self.assertEqual(len(res_fb.trials), 2)

    def test_v132_seed_hunter_single_worker_trial_mode_and_parallel_skip(self) -> None:
        # Single worker: enables True before sweep and restores False after sweep
        cli1 = _TrialModeFakeClient()
        hunter = SeedHunter(client=cli1, eval_tick=120, objective="combat_advantage", poll_interval_s=0.0)
        res = hunter.run([11, 12, 13])
        self.assertEqual(res.seeds_tested, 3)
        self.assertEqual(cli1.trial_mode_calls, [True, False])
        self.assertTrue(all(call["include_greenzone_ticks"] is False for call in cli1.state_calls))

        # Single worker with exception raised in on_result callback: finally MUST still call False
        cli_exc = _TrialModeFakeClient()
        hunter_exc = SeedHunter(client=cli_exc, eval_tick=120, objective="combat_advantage", poll_interval_s=0.0)

        def boom_cb(*_args: Any) -> None:
            raise RuntimeError("callback failure")

        with self.assertRaisesRegex(RuntimeError, "callback failure"):
            hunter_exc.run([11, 12], on_result=boom_cb)
        self.assertEqual(cli_exc.trial_mode_calls, [True, False])

        # Multi-worker (len > 1): does not invoke set_trial_mode (parallel workers use JVM flags)
        w1, w2 = _TrialModeFakeClient(), _TrialModeFakeClient()
        hunter_par = SeedHunter(worker_clients=[w1, w2], eval_tick=120, objective="combat_advantage", poll_interval_s=0.0)
        res_par = hunter_par.run([21, 22, 23, 24])
        self.assertEqual(res_par.seeds_tested, 4)
        self.assertEqual(w1.trial_mode_calls, [])
        self.assertEqual(w2.trial_mode_calls, [])

        # Graceful fallback for older agent / fake without set_trial_mode
        for fallback_cli in (_TrialModeFakeClient(fail_trial_mode=True), _LegacyNoTrialModeClient()):
            h_fb = SeedHunter(client=fallback_cli, eval_tick=120, objective="combat_advantage", poll_interval_s=0.0)
            self.assertEqual(h_fb.run([1, 2]).seeds_tested, 2)

    # ------------------------------------------------------------------
    # 3. Serialized RPC Executor, Poll Coalescing, GZ Cache, Revision, MP Clear
    # ------------------------------------------------------------------

    def test_v132_serialized_rpc_executor_fifo_ordering_and_poll_coalescing(self) -> None:
        exec_ = SerializedRpcExecutor(thread_name_prefix="test-rpc")
        try:
            # 1. Strictly serialized FIFO ordering (max concurrency == 1)
            order: list[int] = []
            active = 0
            max_active = 0
            lock = threading.Lock()
            futs = []

            def make_task(idx: int) -> Any:
                def _run() -> int:
                    nonlocal active, max_active
                    with lock:
                        active += 1
                        max_active = max(max_active, active)
                    time.sleep(0.003)
                    order.append(idx)
                    with lock:
                        active -= 1
                    return idx

                return _run

            for i in range(10):
                f = exec_.submit(make_task(i), label=f"t{i}")
                assert f is not None
                futs.append(f)
            results = [f.result(timeout=3.0) for f in futs]
            self.assertEqual(order, list(range(10)))
            self.assertEqual(results, list(range(10)))
            self.assertEqual(max_active, 1)

            # 2. In-flight poll coalescing drops overlapping polls and releases guard BEFORE UI enqueue
            entered = threading.Event()
            release = threading.Event()
            ui_q: queue.Queue[tuple[str, Any]] = queue.Queue()
            poll_runs = 0

            def blocking_poll() -> list[tuple[str, Any]]:
                nonlocal poll_runs
                poll_runs += 1
                entered.set()
                release.wait(timeout=2.0)
                return [("memory", ("ok", poll_runs))]

            self.assertTrue(exec_.submit_poll("memory", blocking_poll, ui_queue=ui_q))
            self.assertTrue(entered.wait(timeout=2.0))
            self.assertTrue(exec_.is_poll_inflight("memory"))
            # Overlapping polls under same key are dropped immediately
            self.assertFalse(exec_.submit_poll("memory", blocking_poll, ui_queue=ui_q))
            self.assertFalse(exec_.submit_poll("memory", blocking_poll, ui_queue=ui_q))
            release.set()

            kind, payload = ui_q.get(timeout=2.0)
            self.assertEqual(kind, "memory")
            self.assertEqual(payload, ("ok", 1))
            # Guard is ALREADY released before UI event is visible
            self.assertFalse(exec_.is_poll_inflight("memory"))
            self.assertEqual(poll_runs, 1)

            # Subsequent poll runs cleanly once previous finished
            self.assertTrue(exec_.submit_poll("memory", lambda: [("memory", ("ok", 2))], ui_queue=ui_q))
            self.assertEqual(ui_q.get(timeout=2.0), ("memory", ("ok", 2)))

            # Exception inside poll releases guard cleanly and does not break executor
            def bad_poll() -> list[tuple[str, Any]]:
                raise RuntimeError("transient poll failure")

            self.assertTrue(exec_.submit_poll("memory", bad_poll, ui_queue=ui_q))
            done_after_err = exec_.submit(lambda: "alive", label="after_err")
            assert done_after_err is not None
            self.assertEqual(done_after_err.result(timeout=2.0), "alive")
            self.assertFalse(exec_.is_poll_inflight("memory"))
        finally:
            exec_.shutdown(wait=True)

        self.assertTrue(exec_.closed)
        self.assertIsNone(exec_.submit(lambda: 1))
        self.assertFalse(exec_.submit_poll("memory", lambda: []))

    def test_v132_tastudio_gz_version_cache_movie_revision_mp_clear_and_poll_guard(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            log_file = Path(tmp) / "logs" / "tastudio.log"
            with _open_tastudio_app(log_path=log_file) as app:
                # Structural verification that TaStudioApp satisfies TaStudioHostProtocol
                host_view: TaStudioHostProtocol = app
                self.assertIs(host_view.root, app.root)

                # 1. Greenzone version caching: omitted ticks keep cached scrubber ticks intact
                app._apply_state(
                    {
                        "inMatch": True,
                        "tick": 120,
                        "greenzone": {"version": 5, "size": 3, "ticks": [0, 60, 120], "totalBytes": 4096},
                        "movie": {"mode": "PLAYBACK", "commandCount": 0, "rerecordCount": 0, "revision": 1},
                    }
                )
                self.assertEqual(app._last_gz_ticks, [0, 60, 120])
                self.assertEqual(app._last_gz_version, 5)

                # Telemetry push with unchanged version and omitted ticks preserves [0, 60, 120]
                app._apply_state(
                    {
                        "inMatch": True,
                        "tick": 135,
                        "greenzone": {"version": 5, "size": 3, "totalBytes": 4096},
                        "movie": {"mode": "PLAYBACK", "commandCount": 0, "rerecordCount": 0, "revision": 1},
                    }
                )
                self.assertEqual(app._last_gz_ticks, [0, 60, 120])
                self.assertEqual(app._last_gz_version, 5)

                # New version with updated ticks refreshes cache
                app._apply_state(
                    {
                        "inMatch": True,
                        "tick": 180,
                        "greenzone": {"version": 6, "size": 4, "ticks": [0, 60, 120, 180], "totalBytes": 8192},
                        "movie": {"mode": "PLAYBACK", "commandCount": 0, "rerecordCount": 0, "revision": 1},
                    }
                )
                self.assertEqual(app._last_gz_ticks, [0, 60, 120, 180])
                self.assertEqual(app._last_gz_version, 6)

                # Cleared greenzone (size=0, version bumped, ticks omitted) clears cache
                app._apply_state(
                    {
                        "inMatch": True,
                        "tick": 0,
                        "greenzone": {"version": 7, "size": 0, "totalBytes": 0},
                        "movie": {"mode": "PLAYBACK", "commandCount": 0, "rerecordCount": 0, "revision": 1},
                    }
                )
                self.assertEqual(app._last_gz_ticks, [])
                self.assertEqual(app._last_gz_version, 7)

                # 2. movie.revision triggers movie.get refresh on same-length in-place edits
                movie_get_calls = 0
                cur_x = [100.0]
                poll_entered = threading.Event()
                poll_release = threading.Event()
                units_calls = 0

                class HardeningFakeClient:
                    connected = True
                    host = "127.0.0.1"
                    port = 43980

                    def get_movie(self) -> dict[str, Any]:
                        nonlocal movie_get_calls
                        movie_get_calls += 1
                        return {
                            "header": {"record": "header", "mapName": "m1", "rerecordCount": 1},
                            "units": [],
                            "commands": [
                                {
                                    "record": "cmd",
                                    "tick": 20,
                                    "team": 0,
                                    "units": [10],
                                    "wp": {"type": "move", "x": cur_x[0], "y": 50.0},
                                }
                            ],
                            "checkpoints": [],
                        }

                    def get_units(self, **_kw: Any) -> dict[str, Any]:
                        nonlocal units_calls
                        units_calls += 1
                        poll_entered.set()
                        poll_release.wait(timeout=2.0)
                        return {"units": [{"id": 10, "type": "tank", "team": 0, "x": 10.0, "y": 20.0, "hp": 100.0, "maxHp": 100.0}]}

                    def get_teams(self) -> dict[str, Any]:
                        return {"teams": [{"teamId": 0, "credits": 500.0, "isPlayer": True}]}

                    def call(self, method: str, params: dict[str, Any] | None = None, timeout: float = 5.0) -> Any:
                        _ = (params, timeout)
                        raise RuntimeError(f"forced rpc error for {method}")

                    def close(self) -> None:
                        pass

                app.client = HardeningFakeClient()  # type: ignore[assignment]
                # First state with revision=10 -> triggers movie.get
                app._apply_state(
                    {
                        "inMatch": True,
                        "tick": 30,
                        "movie": {"mode": "PLAYBACK", "commandCount": 1, "rerecordCount": 1, "revision": 10},
                    }
                )
                _drain_ui_queue(app, expected_min=1)
                self.assertEqual(movie_get_calls, 1)
                self.assertEqual(app.movie_commands[0]["wp"]["x"], 100.0)

                # Same revision=10 -> must NOT re-fetch movie.get
                app._apply_state(
                    {
                        "inMatch": True,
                        "tick": 35,
                        "movie": {"mode": "PLAYBACK", "commandCount": 1, "rerecordCount": 1, "revision": 10},
                    }
                )
                time.sleep(0.05)
                self.assertEqual(movie_get_calls, 1)

                # In-place coordinate edit: SAME commandCount=1, SAME rerecordCount=1, revision 10 -> 11!
                cur_x[0] = 350.0
                app._apply_state(
                    {
                        "inMatch": True,
                        "tick": 35,
                        "movie": {"mode": "PLAYBACK", "commandCount": 1, "rerecordCount": 1, "revision": 11},
                    }
                )
                _drain_ui_queue(app, expected_min=1)
                self.assertEqual(movie_get_calls, 2)
                self.assertEqual(app.movie_commands[0]["wp"]["x"], 350.0)

                # 3. Memory poll coalescing on live app
                app.mem_notebook.select(app.mem_units_tab)
                app._refresh_memory_now()
                self.assertTrue(poll_entered.wait(timeout=2.0))
                app._refresh_memory_now()
                app._refresh_memory_now()
                poll_release.set()
                _drain_ui_queue(app, expected_min=1)
                self.assertEqual(units_calls, 1)

                # 4. Background RPC failure is logged to tastudio.log instead of silently swallowed
                app._rpc_async("control.pause")
                _drain_ui_queue(app, expected_min=1)
                # Flush managed log handlers before reading
                for h in logging.getLogger("rwtas.companion").handlers:
                    h.flush()
                self.assertTrue(log_file.is_file())
                log_txt = log_file.read_text(encoding="utf-8")
                self.assertIn("forced rpc error for control.pause", log_txt)

                # 5. Immediate clearing of ALL cached telemetry on multiplayerLocked=True
                app.last_units = [{"id": 10, "type": "tank", "team": 0, "hp": 100, "maxHp": 100}]
                app.last_teams = [{"teamId": 0, "credits": 999.0}]
                app.last_detailed_units = [{"id": 10, "type": "landFactory", "factory": {"queue": []}}]
                app.last_trails_data = {"trails": [{"unitId": 10, "points": [[0, 1.0, 2.0]]}], "events": []}
                app.last_ai_data = {"aiTeams": [{"teamId": 1, "credits": 500.0}]}
                app.last_triggers_data = {"hasMissionEngine": True, "triggers": [{"id": "t1"}]}
                app.last_map_data = {"mapName": "m1", "worldWidth": 1000.0, "worldHeight": 1000.0}
                app._last_gz_ticks = [0, 60]
                app._last_gz_version = 9

                app._apply_state(
                    {
                        "inMatch": True,
                        "multiplayerLocked": True,
                        "tick": 40,
                        "greenzone": {"version": 9, "size": 2, "ticks": [0, 60]},
                        "movie": {"mode": "OFF", "commandCount": 0, "revision": 12},
                    }
                )
                self.assertEqual(app.last_units, [])
                self.assertEqual(app.last_teams, [])
                self.assertEqual(app.last_detailed_units, [])
                self.assertEqual(app.last_trails_data, {})
                self.assertEqual(app.last_ai_data, {})
                self.assertEqual(app.last_triggers_data, {})
                self.assertEqual(app.last_map_data, {})
                self.assertEqual(app._last_gz_ticks, [])
                self.assertIsNone(app._last_gz_version)
                self.assertTrue(app._alert_banner_visible)
                self.assertEqual(app._get_ide_live_units(), [])

                # Late in-flight UI messages arriving while MP lock is active MUST be dropped
                app._handle_ui_memory(([{"id": 99}], [{"teamId": 0}]))
                app._handle_ui_ai_data({"aiTeams": [{"teamId": 1}]})
                app._handle_ui_triggers_data({"triggers": [{"id": "late"}]})
                app._handle_ui_map_data({"mapName": "late"})
                app._handle_ui_trails_data({"trails": [{"unitId": 99}]})
                self.assertEqual(app.last_units, [])
                self.assertEqual(app.last_ai_data, {})
                self.assertEqual(app.last_triggers_data, {})
                self.assertEqual(app.last_map_data, {})
                self.assertEqual(app.last_trails_data, {})
                app.client = None

    # ------------------------------------------------------------------
    # 4. Rotating `tastudio.log`, Steam Refusal, & Diagnostic Bundle
    # ------------------------------------------------------------------

    def test_v132_rotating_companion_log_steam_refusal_and_diagnostic_bundle(self) -> None:
        test_logger_name = "rwtas.companion.test_v132_rot"
        fake_win = "C:" + "\\" + "Users" + "\\" + "alice" + "\\Desktop\\RW-TAS"
        fake_linux = "/" + "home" + "/" + "bob" + "/rw-tas"
        fake_steam_str = "D:\\SteamLibrary\\steamapps\\common\\Rusted Warfare"

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            # 1. Rotation test (max_bytes=1024, backup_count=3)
            log_path = root / "logs" / "tastudio.log"
            try:
                logger, active_path = configure_companion_logging(
                    log_path=log_path,
                    max_bytes=1024,
                    backup_count=3,
                    logger_name=test_logger_name,
                    force_reconfigure=True,
                )
                self.assertEqual(active_path, log_path.resolve())
                for i in range(60):
                    logger.error(
                        "err #%02d user=%s linux=%s steam=%s payload=%s",
                        i,
                        fake_win,
                        fake_linux,
                        fake_steam_str,
                        "X" * 40,
                    )
                for h in logger.handlers:
                    h.flush()
                self.assertTrue(log_path.is_file())
                self.assertTrue((root / "logs" / "tastudio.log.1").is_file())
            finally:
                close_companion_logging(test_logger_name)

            # 2. Strictly refuses writing inside any Steam / steamapps / custom steam_rw_dir path
            fake_steam_root = root / "Steam" / "steamapps" / "common" / "Rusted Warfare"
            fake_steam_root.mkdir(parents=True, exist_ok=True)
            steam_log_candidate = fake_steam_root / "logs" / "tastudio.log"
            custom_rw = root / "CustomInstallDir"
            custom_rw.mkdir(parents=True, exist_ok=True)

            self.assertTrue(is_steam_or_steamapps_path(steam_log_candidate))
            self.assertTrue(is_steam_or_steamapps_path(root / "steamapps" / "tastudio.log"))
            self.assertTrue(
                is_steam_or_steamapps_path(custom_rw / "logs" / "tastudio.log", steam_rw_dir=str(custom_rw))
            )
            self.assertFalse(is_steam_or_steamapps_path(root / "logs" / "tastudio.log"))

            safe_fb_dir = root / "safe_fallback"
            resolved_fb, refused = resolve_safe_log_path(
                steam_log_candidate,
                steam_rw_dir=str(fake_steam_root),
                fallback_dir=safe_fb_dir,
            )
            self.assertTrue(refused)
            self.assertEqual(resolved_fb, (safe_fb_dir / "tastudio.log").resolve())

            # When even fallback is inside Steam, returns (None, True) and attaches NullHandler
            resolved_none, refused_none = resolve_safe_log_path(
                steam_log_candidate,
                steam_rw_dir=str(fake_steam_root),
                fallback_dir=fake_steam_root / "fb",
            )
            self.assertTrue(refused_none)
            self.assertIsNone(resolved_none)

            try:
                fb_logger, fb_active = configure_companion_logging(
                    log_path=steam_log_candidate,
                    steam_rw_dir=str(fake_steam_root),
                    fallback_dir=safe_fb_dir,
                    logger_name=test_logger_name,
                    force_reconfigure=True,
                )
                fb_logger.error("must land in fallback, never inside Steam")
                for h in fb_logger.handlers:
                    h.flush()
                self.assertEqual(fb_active, (safe_fb_dir / "tastudio.log").resolve())
                self.assertFalse(steam_log_candidate.exists())
                self.assertFalse((fake_steam_root / "logs").exists())
                self.assertTrue((safe_fb_dir / "tastudio.log").is_file())
            finally:
                close_companion_logging(test_logger_name)

            try:
                null_logger, null_active = configure_companion_logging(
                    log_path=steam_log_candidate,
                    steam_rw_dir=str(fake_steam_root),
                    fallback_dir=fake_steam_root / "fb",
                    logger_name=test_logger_name,
                    force_reconfigure=True,
                )
                self.assertIsNone(null_active)
                self.assertTrue(any(isinstance(h, logging.NullHandler) for h in null_logger.handlers))
                self.assertFalse(steam_log_candidate.exists())
            finally:
                close_companion_logging(test_logger_name)

            # 3. Diagnostic bundle includes scrubbed, size-capped `logs/tastudio.log`
            agent_log = root / "logs" / "rw-tas.log"
            agent_log.write_text(f"agent ok path={fake_win}\\runs\\test.rwtas\n", encoding="utf-8")
            # Write a larger companion log so truncation + scrubbing are both exercised
            comp_log_big = root / "logs" / "tastudio.log"
            comp_lines = [
                f"2026-12-26 [ERROR] line={i} win={fake_win}\\companion linux={fake_linux} steam={fake_steam_str}\n"
                for i in range(40)
            ]
            comp_log_big.write_text("".join(comp_lines), encoding="utf-8")

            out_zip = root / "diag_v132.zip"
            res = export_diagnostic_bundle(
                out_zip,
                base_dir=root,
                launcher_config=LauncherConfig(steam_rw_dir=fake_steam_str),
                max_log_bytes=500,
            )
            self.assertTrue(out_zip.is_file())
            self.assertTrue(res.log_truncated)
            self.assertIn("logs/rw-tas.log", res.included_files)
            self.assertIn("logs/tastudio.log", res.included_files)

            with zipfile.ZipFile(out_zip, "r") as zf:
                names = set(zf.namelist())
                self.assertIn("logs/tastudio.log", names)
                comp_body = zf.read("logs/tastudio.log").decode("utf-8")
                self.assertIn("truncated to last 500 bytes", comp_body)
                self.assertNotIn("alice", comp_body)
                self.assertNotIn("bob", comp_body)
                self.assertNotIn("SteamLibrary", comp_body)
                self.assertIn("<USER_HOME>", comp_body)
                self.assertIn("<STEAM_RW_DIR>", comp_body)

    # ------------------------------------------------------------------
    # 5. Scripting Sandbox: Safe Helper Classes & `@dataclass` + Security
    # ------------------------------------------------------------------

    def test_v132_scripting_safe_helper_classes_and_dataclasses_positive(self) -> None:
        movie = RwtasMovie(header={"mapName": "class_test"}, commands=[])

        # 1. Plain helper class with __init__, methods, and user subclassing
        plain_src = """
class BaseState:
    def __init__(self, phase=0):
        self.phase = phase

class CampaignState(BaseState):
    def __init__(self, start_tick, unit_id):
        self.phase = 1
        self.tick = start_tick
        self.unit_id = unit_id

    def advance_and_move(self, x, y):
        ctx.move(self.tick, [self.unit_id], x, y)
        self.tick += 10
        self.phase += 1

st = CampaignState(15, 86)
assert isinstance(st, CampaignState)
assert isinstance(st, BaseState)
st.advance_and_move(100.0, 200.0)
st.advance_and_move(300.0, 400.0)
print(f"phase={st.phase} tick={st.tick}")
"""
        validate_script_source(plain_src)
        ctx = TasScriptContext(offline_movie=movie, default_team=0)
        ok, out, count = run_script_source(plain_src, ctx)
        self.assertTrue(ok, out)
        self.assertEqual(count, 2)
        self.assertIn("phase=3 tick=35", out)
        self.assertEqual(movie.commands[0]["tick"], 15)
        self.assertEqual(movie.commands[1]["tick"], 25)

        # 2. `@dataclass` via `from dataclasses import dataclass, field`, `import dataclasses`, and pre-injected global
        dc_src = """
from dataclasses import dataclass, field
import dataclasses

@dataclass
class PhasePlan:
    phase: int = 0
    waypoints: list = field(default_factory=list)

    def push(self, x, y):
        self.waypoints.append((x, y))

@dataclasses.dataclass(frozen=True)
class Point:
    x: float
    y: float

@dataclass
class SubPlan(PhasePlan):
    label: str = "rush"

p = SubPlan(phase=2)
p.push(120.0, 240.0)
pt = Point(360.0, 480.0)
ctx.move(50, [10], p.waypoints[0][0], p.waypoints[0][1])
ctx.move(60, [10], pt.x, pt.y)
print(p.label, len(p.waypoints), pt == Point(360.0, 480.0))
"""
        validate_script_source(dc_src)
        movie2 = RwtasMovie(header={"mapName": "dc_test"}, commands=[])
        ctx2 = TasScriptContext(offline_movie=movie2, default_team=0)
        ok2, out2, count2 = run_script_source(dc_src, ctx2)
        self.assertTrue(ok2, out2)
        self.assertEqual(count2, 2)
        self.assertIn("rush 1 True", out2)
        self.assertEqual(movie2.commands[1]["wp"]["x"], 360.0)

        # 3. `@dataclass` works inside reactive compile AND optimizer scripts (single-worker)
        reactive_src = """
@dataclass
class Tracker:
    issued: bool = False

tr = Tracker()
if not tr.issued:
    ctx.move(ctx.tick, [1], 50.0, 60.0)
    tr.issued = True
ctx.step(5)
print("reactive_ok", tr.issued)
"""

        class _StepClient(_TrialModeFakeClient):
            def step(self, ticks: int = 1) -> dict[str, Any]:
                self.tick += int(ticks)
                return {"ok": True, "pendingSteps": 0}

            def add_commands(self, commands: list[dict[str, Any]], auto_resync: bool = False) -> dict[str, Any]:
                _ = auto_resync
                self.cmds.extend(commands)
                return {"ok": True, "added": len(commands)}

            def get_movie(self) -> dict[str, Any]:
                return {"commands": list(self.cmds)}

            def pause(self) -> dict[str, Any]:
                return {"ok": True}

        rcli = _StepClient()
        ok_r, out_r, compiled = run_reactive_compile_source(reactive_src, rcli, start_tick=0)
        self.assertTrue(ok_r, out_r)
        self.assertIn("reactive_ok True", out_r)
        self.assertEqual(len(compiled), 1)

        opt_src = """
from dataclasses import dataclass

@dataclass
class MoveCfg:
    tick: int
    x: float

CONFIG = {"baseline_tick": 0, "eval_tick": 30, "auto_cutoff": False, "strategy": "grid", "max_trials": 2}
PARAMS = [IntRange("t", 1, 2)]

def build(params, ctx):
    cfg = MoveCfg(tick=params["t"], x=120.0)
    ctx.move(cfg.tick, [1], cfg.x, 80.0)

def score(m):
    return m.player_hp
"""
        ocli = _StepClient()
        ok_o, out_o, opt_res, _runner = run_optimizer_script_source(opt_src, ocli, [], default_team=0)
        self.assertTrue(ok_o, out_o)
        self.assertIsNotNone(opt_res)
        assert opt_res is not None
        self.assertEqual(len(opt_res.trials), 2)
        self.assertEqual(ocli.trial_mode_calls, [True, False])

        # 4. `@dataclass` inside parallel optimizer workers (thread-safe `_SANDBOX_CLASSES`)
        pw1, pw2 = _StepClient(), _StepClient()
        ok_p, out_p, par_res, _prunner = run_optimizer_script_source(
            opt_src, pw1, [], default_team=0, worker_clients=[pw1, pw2]
        )
        self.assertTrue(ok_p, out_p)
        self.assertIsNotNone(par_res)
        assert par_res is not None
        self.assertEqual(len(par_res.trials), 2)

    def test_v132_scripting_sandbox_security_blocks_class_and_dataclass_escapes(self) -> None:
        movie = RwtasMovie(header={"mapName": "sec_test"}, commands=[])

        blocked_payloads = [
            # Classic dunder attribute escapes on classes / instances
            "class S:\n    pass\nS.__subclasses__()\n",
            "class S:\n    pass\nS.__mro__\n",
            "class S:\n    pass\nS.__bases__\n",
            "class S:\n    pass\nS().__class__\n",
            "class S:\n    pass\nS().__dict__\n",
            "class S:\n    def __init__(self):\n        self.x = 1\nS.__init__.__globals__\n",
            "class S:\n    def __init__(self):\n        self.x = 1\nS.__init__.__code__\n",
            # Forbidden dunder methods inside classes (ONLY __init__ is allowed)
            "class S:\n    def __new__(cls):\n        pass\n",
            "class S:\n    def __del__(self):\n        pass\n",
            "class S:\n    def __getattr__(self, name):\n        return 1\n",
            "class S:\n    def __getattribute__(self, name):\n        return 1\n",
            "class S:\n    def __setattr__(self, name, val):\n        pass\n",
            "class S:\n    def __delattr__(self, name):\n        pass\n",
            "class S:\n    def __init_subclass__(cls):\n        pass\n",
            "class S:\n    def __repr__(self):\n        return 'x'\n",
            "class S:\n    def __post_init__(self):\n        pass\n",
            "class S:\n    __slots__ = ('a',)\n",
            # Top-level / nested / async __init__ are forbidden
            "def __init__():\n    pass\n",
            "class S:\n    def helper(self):\n        def __init__():\n            pass\n",
            "class S:\n    async def __init__(self):\n        pass\n",
            # Metaclass & class keyword arguments forbidden
            "class S(metaclass=type):\n    pass\n",
            "class M:\n    pass\nclass S(metaclass=M):\n    pass\n",
            "class S(flag=True):\n    pass\n",
            # Unsafe / non-sandbox base classes forbidden
            "class S(object):\n    pass\n",
            "class S(type):\n    pass\n",
            "class S(Exception):\n    pass\n",
            "class S(ValueError):\n    pass\n",
            "class S(dict):\n    pass\n",
            "class S(str):\n    pass\n",
            # Direct __build_class__ call forbidden
            "__build_class__(lambda: None, 'Evil')\n",
            # Dataclass unsafe imports & dunder/attr injection
            "from dataclasses import make_dataclass\n",
            "from dataclasses import sys\n",
            "from dataclasses import asdict\n",
            "from dataclasses import _create_fn\n",
            "@dataclass\nclass Bad:\n    __del__: int = 1\n",
            "@dataclass\nclass Bad:\n    __class__: int = 1\n",
            "@dataclass\nclass Bad:\n    __init_subclass__: int = 1\n",
            "@dataclass\nclass Bad:\n    format: str = 'x'\n",
            # Python 3.10+ structural pattern-matching dunder escape
            "class S:\n    pass\ns = S()\nmatch s:\n    case S(__dict__=d):\n        pass\n",
        ]
        for payload in blocked_payloads:
            with self.assertRaises(ScriptSecurityError, msg=f"AST validator must block: {payload!r}"):
                validate_script_source(payload)
            ctx = TasScriptContext(offline_movie=movie, default_team=0)
            ok, out, count = run_script_source(payload, ctx)
            self.assertFalse(ok, f"Execution must be blocked for: {payload!r}")
            self.assertEqual(count, 0)
            self.assertIn("BLOCKED", out)

        # Runtime defense-in-depth checks (pass AST, blocked at runtime by _safe_build_class / _safe_dataclass / proxy)
        runtime_blocked_payloads = [
            # Rebinding user class name to builtin Exception before subclassing
            "class FakeBase:\n    pass\nFakeBase = Exception\nclass Evil(FakeBase):\n    pass\n",
            # Applying @dataclass to a non-sandbox class
            "dataclass(Exception)\n",
            # Disallowed @dataclass kwargs (slots / unsafe_hash)
            "@dataclass(slots=True)\nclass Bad:\n    x: int = 1\n",
            "@dataclass(unsafe_hash=True)\nclass Bad:\n    x: int = 1\n",
            # Disallowed field() kwargs
            "@dataclass\nclass Bad:\n    x: int = field(metadata={'a': 1})\n",
            # Synthetic dataclasses proxy does NOT expose stdlib internals (sys, make_dataclass)
            "import dataclasses\nx = dataclasses.sys\n",
            "import dataclasses\nx = dataclasses.make_dataclass('Evil', [('a', int)])\n",
        ]
        for payload in runtime_blocked_payloads:
            ctx = TasScriptContext(offline_movie=movie, default_team=0)
            ok, out, count = run_script_source(payload, ctx)
            self.assertFalse(ok, f"Runtime sandbox must block: {payload!r}")
            self.assertEqual(count, 0)
            self.assertTrue(
                "ScriptSecurityError" in out or "AttributeError" in out,
                f"Expected ScriptSecurityError/AttributeError for {payload!r}, got: {out}",
            )

        # Direct unit tests of `_safe_build_class` invariants
        with self.assertRaises(ScriptSecurityError):
            _safe_build_class(lambda: None, "BadMeta", metaclass=type)
        with self.assertRaises(ScriptSecurityError):
            _safe_build_class(lambda: None, "BadBase", Exception)
        with self.assertRaises(ScriptSecurityError):
            _safe_build_class(lambda: None, "__Evil__")

        # Verify _audit_sandbox_class_dict rejects a dunder method injected into class body
        exec_ns: dict[str, Any] = {"__name__": "<test>", "__builtins__": {"__build_class__": _safe_build_class}}
        with self.assertRaises(ScriptSecurityError):
            exec("class HasDel:\n    def __del__(self):\n        pass\n", exec_ns, exec_ns)


if __name__ == "__main__":
    unittest.main()
