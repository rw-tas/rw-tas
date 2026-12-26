"""Live end-to-end verification client for Phase 5 WebSocket JSON-RPC IPC."""

from __future__ import annotations

import argparse
import os
import sys
import tempfile
import time
from pathlib import Path

from companion.rwtas_client import RpcError, RwTasClient
from companion.scripting import TasScriptContext, run_reactive_compile_source
from companion.seed_hunter import SeedHunter


def wait_for_match(client: RwTasClient, timeout_s: float = 40.0) -> dict:
    deadline = time.monotonic() + timeout_s
    while time.monotonic() < deadline:
        try:
            st = client.get_state()
            if st.get("inMatch"):
                return st
        except (RpcError, TimeoutError):
            pass
        time.sleep(0.25)
    raise TimeoutError("Timed out waiting for RW match to finish loading")


def wait_for_tick(client: RwTasClient, target_tick: int, timeout_s: float = 15.0) -> dict:
    deadline = time.monotonic() + timeout_s
    while time.monotonic() < deadline:
        st = client.get_state()
        if int(st.get("tick", 0)) >= target_tick:
            return st
        time.sleep(0.05)
    raise TimeoutError(f"Timed out waiting for tick >= {target_tick}")


def wait_for_seek_complete(client: RwTasClient, expected_tick: int, timeout_s: float = 20.0) -> dict:
    deadline = time.monotonic() + timeout_s
    while time.monotonic() < deadline:
        st = client.get_state()
        seeking = st.get("seeking") or {}
        if not seeking.get("active") and int(st.get("tick", -1)) == expected_tick and st.get("paused"):
            return st
        time.sleep(0.05)
    raise TimeoutError(f"Timed out waiting for exact seek completion at T{expected_tick} (last={client.get_state().get('tick')})")


def wait_for_lint_complete(client: RwTasClient, timeout_s: float = 25.0) -> dict:
    deadline = time.monotonic() + timeout_s
    while time.monotonic() < deadline:
        st = client.get_state()
        lint = st.get("lint") or {}
        if not lint.get("active") and lint.get("completed"):
            return client.get_lint_report()
        time.sleep(0.05)
    raise TimeoutError(f"Timed out waiting for movie.verify completion (last={client.get_state().get('lint')})")


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", type=int, required=True)
    args = parser.parse_args()

    client = RwTasClient(host="127.0.0.1", port=args.port)
    deadline = time.monotonic() + 25.0
    last_err = None
    while time.monotonic() < deadline:
        try:
            client.connect(timeout=1.0)
            break
        except Exception as exc:
            last_err = exc
            time.sleep(0.25)
    if not client.connected:
        print(f"FAIL: Could not connect to ws://127.0.0.1:{args.port}/ ({last_err})", file=sys.stderr)
        return 1

    try:
        pong = client.ping()
        assert pong.get("pong") is True, f"Unexpected ping: {pong}"

        st = wait_for_match(client, timeout_s=30.0)
        assert st.get("paused") is True, f"Expected startPaused=true, got: {st}"
        print(f"[IPC] Match ready: map={st.get('mapName')} seed={st.get('seed')} arch={st.get('arch')} tick={st.get('tick')}")

        # 1. Inspect live units & teams via Memory Watch
        u_res = client.get_units(team=0)
        units = u_res.get("units", [])
        assert len(units) > 0, "Expected at least 1 player unit on Mission 1"
        t_res = client.get_teams()
        teams = t_res.get("teams", [])
        assert len(teams) >= 2, f"Expected >= 2 teams, got {len(teams)}"
        mobile = [u for u in units if not u.get("isBuilding")]
        assert len(mobile) > 0, "Expected at least 1 mobile player unit"
        first_unit = mobile[0]
        print(f"[IPC] Memory Watch OK: {len(units)} player units, {len(teams)} teams, sample={first_unit['type']}#{first_unit['id']} hp={first_unit['hp']}/{first_unit['maxHp']}")

        # 2. Start movie recording & inject scripted move commands via TasScriptContext (T5 and T62)
        rec = client.start_recording()
        assert rec.get("ok") is True
        ctx = TasScriptContext(client=client, default_team=0)
        ctx.move(5, [first_unit["id"]], float(first_unit["x"]) + 100.0, float(first_unit["y"]) + 40.0)
        ctx.move(62, [first_unit["id"]], float(first_unit["x"]) + 140.0, float(first_unit["y"]) + 80.0)
        added = ctx.flush()
        assert added == 2, f"Expected 2 scripted commands added, got {added}"
        client.set_movie_mode("PLAYBACK")

        # 3. Step +60 ticks (auto-Greenzone captures T60), then +5 ticks (executes T62 move) -> T65
        client.step(60)
        wait_for_tick(client, 60)
        client.step(5)
        st65 = wait_for_tick(client, 65)
        assert int(st65["tick"]) == 65, f"Expected tick 65, got {st65['tick']}"
        gz_ticks = st65.get("greenzone", {}).get("ticks", [])
        assert 60 in gz_ticks, f"Expected T60 in Greenzone ticks, got {gz_ticks}"
        h65_a = client.call("hash.capture", {"includeDump": True})
        print(f"[IPC] Stepped to T65: combinedSha256={h65_a['combinedSha256']} gzTicks={gz_ticks}")

        # 4. Save slot 1 at T65, step to T75, reload slot 1 -> verify exact T65 hash match
        s1 = client.save_slot(1)
        assert s1.get("ok") is True and s1.get("tick") == 65
        client.step(10)
        wait_for_tick(client, 75)
        l1 = client.load_slot(1)
        assert l1.get("ok") is True and l1.get("tick") == 65
        h65_b = client.capture_hash()
        assert h65_a["combinedSha256"] == h65_b["combinedSha256"], "Slot 1 reload hash mismatch!"

        # 5. Jump via Greenzone scrubber to T60, step +5 -> verify exact T65 hash match!
        lgz = client.load_greenzone_tick(60)
        assert lgz.get("ok") is True and lgz.get("tick") == 60
        client.step(5)
        wait_for_tick(client, 65)
        h65_c = client.call("hash.capture", {"includeDump": True})
        if h65_a["combinedSha256"] != h65_c["combinedSha256"]:
            import difflib
            a_lines = str(h65_a.get("plainTextDump", "")).splitlines()
            c_lines = str(h65_c.get("plainTextDump", "")).splitlines()
            diff = "\n".join(list(difflib.unified_diff(a_lines, c_lines, fromfile="h65_a", tofile="h65_c", n=12))[:80])
            raise AssertionError(f"Greenzone T60 -> T65 replay hash mismatch!\n{diff}")

        # 6. Phase 6 Exact-Tick Forward Seek (T65 -> T143, non-multiple of GZ interval 60)
        s_fwd = client.seek_to_tick(143)
        assert s_fwd.get("ok") is True
        st143_a = wait_for_seek_complete(client, 143)
        assert 120 in (st143_a.get("greenzone", {}).get("ticks") or []), f"Expected T120 in GZ: {st143_a.get('greenzone')}"
        h143_a = client.capture_hash()

        # 7. Phase 6 Exact-Tick Backward Seek (T143 -> T83): loads GZ T60, fast-forwards to exact T83, preserves T120!
        s_back = client.seek_to_tick(83)
        assert s_back.get("ok") is True and s_back.get("loadedSnapshotTick") == 60, f"Unexpected backward seek: {s_back}"
        st83 = wait_for_seek_complete(client, 83)
        assert int(st83["tick"]) == 83 and st83["paused"] is True
        assert 120 in (st83.get("greenzone", {}).get("ticks") or []), "Backward seek must preserve valid future GZ T120!"

        # 8. Phase 6 Exact-Tick Forward Seek using preserved GZ (T83 -> T143 via GZ T120) -> bit-exact hash!
        s_fwd2 = client.seek_to_tick(143)
        assert s_fwd2.get("ok") is True and s_fwd2.get("loadedSnapshotTick") == 120, f"Expected skip to GZ T120: {s_fwd2}"
        wait_for_seek_complete(client, 143)
        h143_b = client.capture_hash()
        assert h143_a["combinedSha256"] == h143_b["combinedSha256"], (
            f"Exact-tick seek T83 -> T143 hash mismatch!\n  a={h143_a}\n  b={h143_b}"
        )

        # 9. Phase 6 Timeline Edit + Auto-Resync: add command at T70 while at T143 -> invalidates T120 & re-seeks to T143!
        edit_res = client.add_command(
            {
                "record": "cmd",
                "tick": 70,
                "team": 0,
                "units": [first_unit["id"]],
                "wp": {"type": "move", "x": float(first_unit["x"]) + 20.0, "y": float(first_unit["y"]) + 160.0},
            },
            auto_resync=True,
        )
        assert edit_res.get("ok") is True and int(edit_res.get("greenzoneInvalidated", 0)) >= 1, f"Expected GZ invalidation: {edit_res}"
        wait_for_seek_complete(client, 143)
        h143_edited = client.capture_hash()
        assert h143_edited["combinedSha256"] != h143_a["combinedSha256"], "Edited T70 command did not alter T143 state!"

        # 9b. Phase 10A Greenzone Preservation on movie.replaceAll:
        # Currently at T143 with GZ containing T0, T60, T120.
        mv_10a = client.get_movie()
        cmds_10a = list(mv_10a.get("commands", []))
        rep_same = client.replace_all_commands(cmds_10a, increment_rerecord=False, auto_resync=False)
        assert int(rep_same.get("earliestEditedTick", 0)) == -1 and int(rep_same.get("greenzoneInvalidated", -1)) == 0, (
            f"Identical replaceAll should invalidate nothing: {rep_same}"
        )
        gz_after_same = client.get_state().get("greenzone", {}).get("ticks", [])
        assert 60 in gz_after_same and 120 in gz_after_same, f"Identical replaceAll lost GZ ticks: {gz_after_same}"

        # Append a command at T130 -> diffTick=130, so T60 and T120 MUST both be preserved!
        cmds_plus_130 = list(cmds_10a) + [
            {
                "record": "cmd",
                "tick": 130,
                "team": 0,
                "units": [first_unit["id"]],
                "wp": {"type": "move", "x": float(first_unit["x"]) + 30.0, "y": float(first_unit["y"]) + 170.0},
            }
        ]
        rep_130 = client.replace_all_commands(cmds_plus_130, increment_rerecord=False, auto_resync=False)
        assert int(rep_130.get("earliestEditedTick", -1)) == 130 and int(rep_130.get("greenzoneInvalidated", -1)) == 0, (
            f"Expected diffTick=130 & 0 GZ invalidated (T120 <= T130): {rep_130}"
        )
        gz_after_130 = client.get_state().get("greenzone", {}).get("ticks", [])
        assert 60 in gz_after_130 and 120 in gz_after_130, f"Edit at T130 should preserve T60 & T120: {gz_after_130}"
        # Restore back to cmds_10a (removes T130 -> diffTick=130, still preserves T60 & T120)
        client.replace_all_commands(cmds_10a, increment_rerecord=False, auto_resync=False)

        # 10. Phase 9 + 10A Automated Optimizer Sweep with off-interval baseline_tick=65:
        # prepare_baseline() pins exact Greenzone @T65 via savestate.captureGreenzone and every trial preserves T65!
        from companion.optimizer import (
            FloatRange,
            TasOptimizer,
            make_command_perturbation_builder,
            obj_move_closer,
        )

        mv_now = client.get_movie()
        opt_base_cmds = list(mv_now.get("commands", []))
        target_x = float(first_unit["x"]) - 120.0
        target_y = float(first_unit["y"]) + 280.0
        opt = TasOptimizer(
            client=client,
            base_commands=opt_base_cmds,
            baseline_tick=65,
            eval_tick=160,
            player_team=int(st.get("playerTeamId", 0)),
        )
        opt_res = opt.run_search(
            strategy="coordinate_descent",
            param_space=[
                FloatRange("dx", -160.0, 160.0, step=80.0),
                FloatRange("dy", -160.0, 160.0, step=80.0),
            ],
            builder=make_command_perturbation_builder(
                command_index=len(opt_base_cmds) - 1,
                tick_param=None,
                dx_param="dx",
                dy_param="dy",
            ),
            objective=obj_move_closer([int(first_unit["id"])], target_x, target_y),
            max_trials=8,
            max_rounds=2,
            on_trial=lambda tr, best: print(
                f"[IPC-OPT] Trial #{tr.trial_index}: score={tr.score:.2f} params={tr.params} ({tr.elapsed_ms:.0f} ms)"
            ),
        )
        assert opt_res.best is not None and opt_res.baseline_score is not None, f"Optimizer failed: {opt_res}"
        assert opt_res.best.score > opt_res.baseline_score, (
            f"Optimizer did not improve on baseline: best={opt_res.best.score:.2f} <= base={opt_res.baseline_score:.2f}"
        )
        gz_after_opt = client.get_state().get("greenzone", {}).get("ticks", [])
        assert 65 in gz_after_opt, f"Expected exact baseline T65 preserved in Greenzone after optimizer sweep: {gz_after_opt}"
        opt.apply_result(opt_res.best, increment_rerecord=True, seek_to_eval=True)
        h160_best = client.capture_hash()
        # Re-seek to T160 directly from preserved exact baseline GZ @T65 to confirm 100% determinism
        re_seek = client.seek_to_tick(160, force_reload=True, reload_before_tick=65)
        assert int(re_seek.get("loadedSnapshotTick", -1)) == 65, f"Expected direct load from GZ @T65: {re_seek}"
        wait_for_seek_complete(client, 160)
        h160_best_verify = client.capture_hash()
        assert h160_best["combinedSha256"] == h160_best_verify["combinedSha256"], (
            f"Applied optimizer best hash mismatch: {h160_best} vs {h160_best_verify}"
        )

        # 11. Phase 8 Symbolic Unit ID Shift Repair & Movie Linter (Dry-Run -> One-Click Apply -> Re-Verify):
        # Inject a command at T150 with shifted/missing actor ID 999999 carrying symbolic unitTag of first_unit.
        unit_tag = first_unit.get("tag")
        assert unit_tag, f"Expected symbolic tag on first_unit: {first_unit}"
        client.add_command(
            {
                "record": "cmd",
                "tick": 150,
                "team": 0,
                "units": [999999],
                "unitTags": [unit_tag],
                "wp": {"type": "move", "x": float(first_unit["x"]) + 10.0, "y": float(first_unit["y"]) + 10.0},
            },
            auto_resync=False,
        )
        ver_start = client.verify_movie(apply=False, verify_checkpoints=True, checkpoint_interval=60, end_tick=160)
        assert ver_start.get("ok") is True
        rpt1 = wait_for_lint_complete(client)
        assert rpt1.get("completed") is True and rpt1.get("applied") is False, f"Unexpected dry-run report: {rpt1}"
        assert int(rpt1.get("remappableCount", 0)) >= 1, f"Expected >= 1 remappable issue: {rpt1}"
        matched_prop = [
            iss for iss in (rpt1.get("issues") or [])
            if iss.get("unitId") == 999999 and iss.get("proposedUnitId") == first_unit["id"]
        ]
        assert len(matched_prop) == 1, f"Expected symbolic remap 999999 -> {first_unit['id']}: {rpt1.get('issues')}"
        assert matched_prop[0].get("matchReason") == "symbolic_tag", f"Unexpected matchReason: {matched_prop[0]}"

        # Apply proposed remap & write fresh periodic SHA-256 checkpoints (T60, T120, T160)
        app_res = client.apply_lint_report(apply_remaps=True, write_checkpoints=True, increment_rerecord=False)
        assert app_res.get("ok") is True and int(app_res.get("remappedCommands", 0)) >= 1, f"Apply failed: {app_res}"
        assert int(app_res.get("checkpointsWritten", 0)) >= 2, f"Expected >= 2 checkpoints written: {app_res}"
        # Confirm movie now holds remapped ID at T150
        mv_after_remap = client.get_movie()
        t150_cmds = [c for c in (mv_after_remap.get("commands") or []) if int(c.get("tick", -1)) == 150]
        assert t150_cmds and t150_cmds[0].get("units") == [first_unit["id"]], f"T150 not remapped: {t150_cmds}"

        # Re-run dry-run verify -> 0 issues AND 0 checkpoint mismatches!
        # First update checkpoints once after the remapped T150 command so T160 reflects remapped T150:
        client.verify_movie(apply=True, verify_checkpoints=False, checkpoint_interval=60, write_checkpoints=True, end_tick=160)
        wait_for_lint_complete(client)
        client.verify_movie(apply=False, verify_checkpoints=True, checkpoint_interval=60, end_tick=160)
        rpt2 = wait_for_lint_complete(client)
        assert int(rpt2.get("issueCount", -1)) == 0, f"Expected 0 issues after remap: {rpt2.get('issues')}"
        assert int(rpt2.get("checkpointMismatchCount", -1)) == 0, f"Expected 0 cp mismatches: {rpt2.get('checkpoints')}"
        assert int(rpt2.get("checkpointCheckedCount", 0)) >= 2, f"Expected >= 2 verified checkpoints: {rpt2.get('checkpoints')}"

        # 12. Post-v1.0 Backlog Live IPC Verification (Hotkeys, HUD Overlay, Tactical Minimap, Sidecar Hash, Cross-Seed ReplaceAll):
        hk_orig = client.get_hotkeys()
        assert hk_orig.get("preset") and isinstance(hk_orig.get("bindings"), dict), f"Bad hotkeys.get: {hk_orig}"
        hk_qwertz = client.set_hotkeys(preset="QWERTZ", bindings={"overlay_toggle": "F12"}, save=False)
        assert hk_qwertz.get("ok") is True and hk_qwertz.get("preset") == "QWERTZ", f"Bad hotkeys.set: {hk_qwertz}"
        assert (hk_qwertz.get("bindings") or {}).get("overlay_toggle") == "F12", f"Expected F12 binding: {hk_qwertz}"
        assert int((hk_qwertz.get("scanCodes") or {}).get("overlay_toggle", -1)) == 88, f"Expected F12=88: {hk_qwertz}"
        client.set_hotkeys(preset="US", save=False)

        ov_set = client.set_overlay_config(waypoint_overlay=True, lookahead_ticks=240)
        assert ov_set.get("ok") is True and ov_set.get("waypointOverlay") is True and int(ov_set.get("lookaheadTicks", 0)) == 240
        ov_get = client.get_overlay_config()
        assert ov_get.get("waypointOverlay") is True and int(ov_get.get("lookaheadTicks", 0)) == 240
        client.set_overlay_config(waypoint_overlay=False, lookahead_ticks=300)

        mm_res = client.get_map(max_grid_dim=48)
        assert float(mm_res.get("worldWidth", 0)) > 0 and float(mm_res.get("worldHeight", 0)) > 0, f"Bad map bounds: {mm_res}"
        cols = int(mm_res.get("gridW", 0))
        rows = int(mm_res.get("gridH", 0))
        terrain = str(mm_res.get("terrain", ""))
        assert cols > 0 and rows > 0 and len(terrain) == cols * rows, f"Bad map terrain grid: {cols}x{rows} len={len(terrain)}"
        cam = mm_res.get("camera") or {}
        assert float(cam.get("effectiveZoom", 0)) > 0, f"Bad camera telemetry: {cam}"

        u_no_trees = client.get_units(limit=800, exclude_trees=True).get("units", [])
        assert len(u_no_trees) > 0 and all(not u.get("isTree") for u in u_no_trees), "excludeTrees failed to filter trees"

        # 13. v1.2.0 Live Verification: Tactical Range/Sight/Fog Telemetry, HUD Ring Config, Trails+Prune, & .replay Import Round-Trip:
        player_combat = [
            u for u in u_no_trees if int(u.get("team", -1)) == 0 and bool(u.get("canAttack"))
        ]
        assert len(player_combat) > 0, f"Expected >= 1 combat player unit with canAttack=true: {u_no_trees[:5]}"
        for cu in player_combat:
            assert float(cu.get("attackRange", 0.0)) > 0.0, f"Combat unit missing attackRange: {cu}"
            assert float(cu.get("sightRange", 0.0)) > 0.0, f"Combat unit missing sightRange: {cu}"
            assert cu.get("fogVisible") is True and cu.get("isEnemy") is False, f"Bad friendly visibility flags: {cu}"
        enemy_units = [u for u in u_no_trees if bool(u.get("isEnemy"))]
        assert len(enemy_units) > 0, "Expected >= 1 enemy unit on Mission 1"
        assert any(u.get("fogVisible") is False for u in enemy_units), (
            f"Expected fog-hidden enemy unit(s) on Mission 1: {[u.get('fogVisible') for u in enemy_units[:10]]}"
        )

        # HUD tactical rings overlay.setConfig / getConfig round-trip
        ring_set = client.set_overlay_config(
            attack_range_rings=True,
            sight_range_rings=True,
            ring_scope="enemies",
        )
        assert (
            ring_set.get("ok") is True
            and ring_set.get("attackRangeRings") is True
            and ring_set.get("sightRangeRings") is True
            and ring_set.get("ringScope") == "enemies"
        ), f"Bad tactical ring overlay.setConfig: {ring_set}"
        ring_get = client.get_overlay_config()
        assert ring_get.get("attackRangeRings") is True and ring_get.get("ringScope") == "enemies"
        client.set_overlay_config(attack_range_rings=False, sight_range_rings=False, ring_scope="selected")

        # Unit trajectory trails: recorded across ticks & strictly pruned on Greenzone rewind
        trails_now = client.get_trails(scope="player", include_events=True)
        assert trails_now.get("enabled") is True, f"Expected trail buffer enabled in live IPC: {trails_now}"
        assert int(trails_now.get("totalPoints", 0)) > 0 and len(trails_now.get("trails") or []) > 0, (
            f"Expected recorded unit trail points after T160: {trails_now}"
        )
        # Rewind to GZ T60 -> all trail points/events > T60 must be pruned!
        client.load_greenzone_tick(60)
        trails_pruned = client.get_trails(scope="all", include_events=True)
        for tr in trails_pruned.get("trails") or []:
            assert "unitId" in tr and "points" in tr, f"Unexpected trail row schema: {tr}"
            for pt in tr.get("points") or []:
                assert isinstance(pt, list) and len(pt) == 3, f"Expected [tick, x, y] tuple: {pt}"
                assert int(pt[0]) <= 60, f"Trail point not pruned after rewind to T60: {pt}"
        for ev in trails_pruned.get("events") or []:
            assert int(ev.get("tick", 0)) <= 60, f"Combat event not pruned after rewind to T60: {ev}"

        # Live .replay export -> replay.import round-trip (self-contained in temp dir)
        with tempfile.TemporaryDirectory() as tmp_dir:
            tmp_replay = os.path.join(tmp_dir, "ipc_roundtrip.replay")
            tmp_rwtas = os.path.join(tmp_dir, "ipc_roundtrip.rwtas")
            mv_before_exp = client.get_movie()
            expected_cmd_count = len(mv_before_exp.get("commands") or [])
            exp_res = client.export_replay(path=tmp_replay, end_tick=160)
            assert exp_res.get("ok") is True, f"export_replay failed: {exp_res}"
            exp_deadline = time.monotonic() + 25.0
            while time.monotonic() < exp_deadline:
                st_exp = client.get_state()
                exp_info = st_exp.get("replayExport") or {}
                if not exp_info.get("active") and not exp_info.get("pendingFromT0") and Path(tmp_replay).is_file():
                    break
                time.sleep(0.1)
            assert Path(tmp_replay).is_file() and Path(tmp_replay).stat().st_size > 0, (
                f"Exported .replay missing or empty: {tmp_replay}"
            )
            imp_res = client.import_replay(
                tmp_replay,
                output_path=tmp_rwtas,
                load_into_agent=False,
                run_lint=False,
                include_movie=True,
            )
            assert imp_res.get("ok") is True, f"replay.import failed: {imp_res}"
            assert imp_res.get("hasGameSetup") is True, f"Missing gameSetup in imported .replay: {imp_res}"
            assert int(imp_res.get("initialSeed", -1)) == int((mv_before_exp.get("header") or {}).get("initialSeed", 0))
            assert int(imp_res.get("importedCommands", -1)) == expected_cmd_count, (
                f"Imported command count mismatch: got {imp_res.get('importedCommands')}, expected {expected_cmd_count}"
            )
            assert Path(tmp_rwtas).is_file() and Path(tmp_rwtas).stat().st_size > 0

        h_sc = client.capture_hash(include_sidecar=True)
        assert h_sc.get("rngState") and h_sc.get("sidecarSummary"), f"Missing sidecar summary: {h_sc}"
        sc_map = h_sc.get("sidecar") or {}
        assert int(sc_map.get("liveUnitOrderCount", 0)) > 0 and isinstance(sc_map.get("teams"), list), f"Bad sidecar map: {sc_map}"

        # Cross-seed movie.replaceAll + restore (for Cross-Seed Undo after Load Branch)
        mv_pre = client.get_movie()
        orig_hdr = mv_pre.get("header") or {}
        orig_seed = int(orig_hdr.get("initialSeed", 12345))
        orig_cmds = list(mv_pre.get("commands") or [])
        rep_seed = client.replace_all_commands(
            orig_cmds,
            increment_rerecord=False,
            auto_resync=False,
            initial_seed=orig_seed + 777,
            checkpoints={"60": "deadbeef"},
        )
        assert rep_seed.get("ok") is True and rep_seed.get("headerChanged") is True, f"Expected headerChanged: {rep_seed}"
        mv_post = client.get_movie()
        assert int((mv_post.get("header") or {}).get("initialSeed", -1)) == orig_seed + 777
        client.replace_all_commands(
            orig_cmds,
            increment_rerecord=False,
            auto_resync=False,
            initial_seed=orig_seed,
        )

        # 14. v1.3.0 Live Verification: Hidden RW Engine Intel, A* Path Overlay, Reactive Compiler & Seed Hunter:
        ai_res = client.get_ai()
        ai_teams = ai_res.get("aiTeams") or []
        assert len(ai_teams) >= 1, f"Expected >= 1 AI team on Mission 1: {ai_res}"
        ai0 = ai_teams[0]
        assert isinstance(ai0.get("baseZones"), list) and isinstance(ai0.get("attackGroups"), list), f"Bad AI schema: {ai0}"
        assert isinstance(ai0.get("transportGroups"), list) and "credits" in ai0, f"Bad AI team fields: {ai0}"

        proj_res = client.get_projectiles()
        assert isinstance(proj_res.get("projectiles"), list), f"Bad memory.projectiles payload: {proj_res}"

        trig_res = client.get_triggers()
        assert trig_res.get("hasMissionEngine") is True and trig_res.get("isSkirmish") is False, f"Bad triggers header: {trig_res}"
        assert isinstance(trig_res.get("survival"), dict), f"Missing survival block: {trig_res}"
        trig_list = trig_res.get("triggers") or []
        assert len(trig_list) > 0, f"Expected Mission 1 triggers: {trig_res}"
        assert any("objective" in str(t.get("type", "")).lower() or "objective" in str(t.get("id", "")).lower() for t in trig_list), (
            f"Expected Mission 1 objective trigger: {trig_list[:5]}"
        )

        act_res = client.get_actions()
        act_types = act_res.get("unitTypes") or {}
        assert isinstance(act_types, dict) and len(act_types) > 0, f"Expected live unit action catalog: {act_res}"
        sample_acts = next((v for v in act_types.values() if isinstance(v, list) and v), None)
        assert sample_acts is not None and "actionId" in sample_acts[0] and "creditsCost" in sample_acts[0], (
            f"Bad memory.actions item schema: {sample_acts}"
        )

        # Extended memory.units(includeDetails=true) vs lean default (includeDetails=false)
        u_lean = client.get_units(team=0, exclude_trees=True, include_details=False).get("units", [])
        assert u_lean and "turrets" not in u_lean[0] and "waypoints" not in u_lean[0], f"Default memory.units not lean: {u_lean[0]}"
        u_det = client.get_units(team=0, exclude_trees=True, include_details=True).get("units", [])
        assert len(u_det) > 0
        for du in u_det[:5]:
            for k in ("z", "facing", "vx", "vy", "turrets", "factory", "waypoints", "path"):
                assert k in du, f"Missing '{k}' in memory.units(includeDetails=true): {du}"
            assert isinstance(du["turrets"], list) and isinstance(du["waypoints"], list)

        # Extended memory.map(includeIntel=true) vs lean default (includeIntel=false)
        assert "resourcePools" not in mm_res and "fog" not in mm_res, f"Default memory.map not lean: {mm_res.keys()}"
        mm_intel = client.get_map(max_grid_dim=48, include_intel=True)
        pools = mm_intel.get("resourcePools") or []
        fog = mm_intel.get("fog") or {}
        assert len(pools) > 0 and "x" in pools[0] and "y" in pools[0], f"Expected Mission 1 resourcePools: {mm_intel}"
        assert int(fog.get("totalTiles", 0)) > 0 and "exploredRatio" in fog and "visibleRatio" in fog, f"Bad fog summary: {fog}"

        # A* path HUD overlay toggle round-trip
        ov_astar = client.set_overlay_config(astar_paths=True)
        assert ov_astar.get("ok") is True and ov_astar.get("astarPaths") is True, f"Bad astarPaths setConfig: {ov_astar}"
        assert client.get_overlay_config().get("astarPaths") is True
        client.set_overlay_config(astar_paths=False)

        # Pillar 2: Live closed-loop reactive script compilation -> deterministic .rwtas commands
        reactive_src = (
            "ai_teams = ctx.ai()\n"
            "trigs = ctx.triggers()\n"
            "me = ctx.units(team=ctx.team, mobile_only=True)\n"
            "assert len(ai_teams) >= 1 and len(trigs.get('triggers', [])) > 0 and len(me) > 0\n"
            "u = me[0]\n"
            "ctx.move(ctx.tick, [u['id']], u['x'] + 40.0, u['y'] + 20.0)\n"
            "ctx.step(5)\n"
            "ctx.attack_mode(ctx.tick, [u['id']], 'aggressive')\n"
            "ctx.step(5)\n"
        )
        r_ok, r_out, r_cmds = run_reactive_compile_source(
            reactive_src,
            client,
            base_commands=[],
            start_tick=0,
            default_team=0,
            max_live_ticks=200,
            timeout_s=20.0,
        )
        assert r_ok is True, f"Live reactive compile failed: {r_out}"
        assert len(r_cmds) == 2, f"Expected 2 compiled reactive commands, got {len(r_cmds)}: {r_cmds}"
        assert int(r_cmds[0]["tick"]) == 0 and int(r_cmds[1]["tick"]) == 5, f"Unexpected compiled ticks: {r_cmds}"
        assert r_cmds[1].get("attackMode") == "aggressive", f"Expected attackMode command: {r_cmds[1]}"

        # Pillar 3: Live SeedHunter sweep (2 seeds at T90 with ai_weakness objective)
        hunter = SeedHunter(
            client=client,
            base_commands=[],
            eval_tick=90,
            objective="ai_weakness",
            trial_timeout_s=20.0,
        )
        hunt_res = hunter.run([12345, 12346])
        assert hunt_res.seeds_tested == 2 and hunt_res.best is not None and len(hunt_res.results) == 2, f"Bad hunt result: {hunt_res}"
        for tr in hunt_res.results:
            assert tr.error == "" and tr.tick == 90 and tr.player_credits > 0.0, f"Bad seed trial: {tr}"
            assert isinstance(tr.ai_summary, str) and len(tr.ai_summary) > 0, f"Missing ai_summary: {tr}"
        # Restore original movie commands & seed cleanly — also verifies v1.3.1 server-side
        # non-Tick-0 headerChanged re-seeding (auto-rewinds to T0 & re-seeds without double-rerecord)
        # and explicit clearUnits / clearCheckpoints isolation.
        st_before_restore = client.get_state()
        assert int(st_before_restore["tick"]) > 0 and int(st_before_restore["seed"]) != orig_seed, (
            f"Expected post-hunt tick>0 and seed!={orig_seed}, got {st_before_restore}"
        )
        rr_before = int(st_before_restore["movie"]["rerecordCount"])
        rep_restore = client.replace_all_commands(
            orig_cmds,
            increment_rerecord=False,
            auto_resync=False,
            initial_seed=orig_seed,
        )
        assert rep_restore.get("headerChanged") is True and rep_restore.get("rewoundToTickZero") is True, (
            f"Expected server-side T0 rewind on non-T0 seed change: {rep_restore}"
        )
        st_after_restore = client.get_state()
        assert int(st_after_restore["tick"]) == 0, f"Expected tick=0 after seed change: {st_after_restore}"
        assert int(st_after_restore["seed"]) == orig_seed, f"Expected seed={orig_seed}, got {st_after_restore}"
        assert int(st_after_restore["movie"]["rerecordCount"]) == rr_before, (
            f"Server-side T0 re-seed must not bump rerecordCount: before={rr_before}, after={st_after_restore['movie']}"
        )
        rep_clear = client.replace_all_commands(
            orig_cmds,
            increment_rerecord=False,
            auto_resync=False,
            clear_units=True,
            clear_checkpoints=True,
        )
        assert int(rep_clear.get("unitCount", -1)) == 0, f"Expected clearUnits -> 0 units: {rep_clear}"
        mv_after_clear = client.get_movie()
        assert len(mv_after_clear.get("units", [])) == 0 and len(mv_after_clear.get("checkpoints", [])) == 0, (
            f"Expected empty units/checkpoints after clearUnits/clearCheckpoints: {mv_after_clear}"
        )

        # 15. v1.3.2 Hardening: greenzone.version diet, movie.revision, control.setTrialMode, & strict Origin policy
        st_v132 = client.get_state()
        gz_v132 = st_v132["greenzone"]
        assert "version" in gz_v132 and isinstance(gz_v132["version"], int), f"Missing greenzone.version: {gz_v132}"
        assert "ticks" in gz_v132, f"Default state.get should include greenzone.ticks: {gz_v132}"
        gz_ver = int(gz_v132["version"])
        st_diet = client.get_state(known_greenzone_version=gz_ver)
        assert "ticks" not in st_diet["greenzone"], f"Expected omitted greenzone.ticks for known version {gz_ver}: {st_diet['greenzone']}"
        st_no_ticks = client.get_state(include_greenzone_ticks=False)
        assert "ticks" not in st_no_ticks["greenzone"], f"Expected omitted greenzone.ticks when disabled: {st_no_ticks['greenzone']}"

        rev_before = int(st_v132["movie"]["revision"])
        client.replace_all_commands(orig_cmds, increment_rerecord=False, auto_resync=False)
        rev_after = int(client.get_state()["movie"]["revision"])
        assert rev_after > rev_before, f"Expected movie.revision to advance: before={rev_before}, after={rev_after}"

        tm_on = client.set_trial_mode(True)
        assert tm_on.get("ok") is True and tm_on.get("trialMode") is True, f"Bad setTrialMode(True): {tm_on}"
        assert client.get_state().get("trialMode") is True, "Expected state.trialMode=True"
        tm_off = client.set_trial_mode(False)
        assert tm_off.get("ok") is True and tm_off.get("trialMode") is False, f"Bad setTrialMode(False): {tm_off}"
        assert client.get_state().get("trialMode") is False, "Expected state.trialMode=False"

        import socket as _socket

        def _probe_origin(origin_header: str) -> str:
            with _socket.create_connection((client.host, client.port), timeout=5.0) as raw_sock:
                req = (
                    f"GET / HTTP/1.1\r\n"
                    f"Host: {client.host}:{client.port}\r\n"
                    f"Upgrade: websocket\r\n"
                    f"Connection: Upgrade\r\n"
                    f"Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n"
                    f"Sec-WebSocket-Version: 13\r\n"
                    f"Origin: {origin_header}\r\n\r\n"
                )
                raw_sock.sendall(req.encode("ascii"))
                return raw_sock.recv(256).decode("latin-1", errors="replace").splitlines()[0]

        r_null = _probe_origin("null")
        assert "403" in r_null, f"Expected HTTP 403 for Origin: null, got: {r_null}"
        r_evil = _probe_origin("http://localhost.evil.com")
        assert "403" in r_evil, f"Expected HTTP 403 for spoofed localhost origin, got: {r_evil}"
        r_ok_orig = _probe_origin(f"http://127.0.0.1:{client.port}")
        assert "101" in r_ok_orig, f"Expected HTTP 101 for valid local origin, got: {r_ok_orig}"

        print(
            f"[IPC] PASS: Live WebSocket IPC, Memory Watch, Scripting, Slot S/L, Exact-Tick Seek (T143/T83/T143), "
            f"Edit Auto-Resync, Phase 10A Greenzone Preservation (@T65 pinned), Phase 9 Optimizer Sweep "
            f"({opt_res.baseline_score:.1f} -> {opt_res.best.score:.1f}, trials={len(opt_res.trials)}, "
            f"T160={h160_best['combinedSha256'][:12]}), Phase 8 Lint/Remap (999999->{first_unit['id']} symbolic_tag, "
            f"{rpt2.get('checkpointCheckedCount')} CPs verified), v1.1/v1.2.0 Hotkeys/Overlay/Rings/Trails/ReplayImport/Minimap({cols}x{rows})/Sidecar/CrossSeed, "
            f"v1.3.0 Intel(ai={len(ai_teams)},trigs={len(trig_list)},pools={len(pools)})/ReactiveCompile({len(r_cmds)} cmds)/SeedHunter(best={hunt_res.best.seed}), "
            f"& v1.3.2 GzVer({gz_ver})/MovieRev({rev_after})/TrialMode/StrictOrigin 100% bit-exact"
        )
        return 0
    finally:
        client.close()


if __name__ == "__main__":
    raise SystemExit(main())
