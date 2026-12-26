"""Headless Tkinter UI unit tests for RW-TAS v1.3 (Stage 0 + Pillars 1-3)."""

from __future__ import annotations

import contextlib
import gc
import json
import queue
import tempfile
import time
import tkinter as tk
import unittest
from collections.abc import Iterator
from pathlib import Path
from typing import TYPE_CHECKING, Any
from unittest import mock

if TYPE_CHECKING:
    from companion.tastudio_app import TaStudioApp


def _drain_ui_queue(app: TaStudioApp, timeout_s: float = 2.0, expected_min: int = 1) -> int:
    """Drains pending events on `app._ui_queue` synchronously for deterministic headless tests."""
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
    save_prefs_on_close: bool = False,
) -> Iterator[TaStudioApp]:
    from companion.tastudio_app import TaStudioApp, _ensure_tcl_tk_env

    _ensure_tcl_tk_env()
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


class _ReactiveFakeClient:
    connected = True

    def __init__(self) -> None:
        self.tick = 10
        self.replaced: list[dict[str, Any]] = []

    def get_state(self) -> dict[str, Any]:
        return {
            "inMatch": True,
            "tick": self.tick,
            "igtMs": self.tick * 16,
            "paused": True,
            "playerTeamId": 0,
            "victory": False,
            "defeat": False,
            "modalOpen": False,
            "seeking": {"active": False, "targetTick": self.tick},
            "movie": {"mode": "PLAYBACK"},
        }

    def get_teams(self) -> dict[str, Any]:
        return {"tick": self.tick, "teams": [{"teamId": 0, "credits": 200.0 + self.tick * 10.0}]}

    def get_units(self, **_kw: Any) -> dict[str, Any]:
        return {"tick": self.tick, "units": []}

    def step(self, ticks: int = 1) -> dict[str, Any]:
        self.tick += int(ticks)
        return {"ok": True, "pendingSteps": 0}

    def seek_to_tick(self, tick: int, **_kw: Any) -> dict[str, Any]:
        self.tick = int(tick)
        return {"ok": True, "currentTick": self.tick, "targetTick": self.tick}

    def pause(self) -> dict[str, Any]:
        return {"ok": True, "paused": True}

    def set_movie_mode(self, _mode: str) -> dict[str, Any]:
        return {"ok": True}

    def add_commands(self, cmds: list[dict[str, Any]], **_kw: Any) -> dict[str, Any]:
        self.replaced.extend(cmds)
        return {"ok": True, "added": len(cmds)}

    def replace_all_commands(self, cmds: list[dict[str, Any]], **_kw: Any) -> dict[str, Any]:
        self.replaced = list(cmds)
        return {"ok": True}

    def get_movie(self) -> dict[str, Any]:
        return {"header": {"record": "header", "mapName": "m1"}, "units": [], "commands": list(self.replaced), "checkpoints": []}

    def close(self) -> None:
        pass


class V13UiTests(unittest.TestCase):
    """Covers Stage 0 UI fixes and Pillars 1, 2, 3 TAStudio UI features."""

    def test_stage0_validators_undo_tab_units_checkpoints_and_ide_dir(self) -> None:
        from companion.branches import BranchManager
        from companion.rwtas_format import RwtasMovie
        from companion.ui.validators import is_valid_cmd_range_input, is_valid_unit_id_list_input

        # 1. Command-range keystroke validator allows '-' while unit-ID validator still blocks it
        for ok_s in ("", "0", "0, 2-4", "1-3, 7, 10-12"):
            self.assertTrue(is_valid_cmd_range_input(ok_s))
        for bad_s in ("0;2", "abc", "1.5", "0:4"):
            self.assertFalse(is_valid_cmd_range_input(bad_s))
        self.assertFalse(is_valid_unit_id_list_input("-1"))

        with tempfile.TemporaryDirectory() as tmp:
            root_dir = Path(tmp)
            pref_path = root_dir / "prefs.json"
            scripts_dir_a = root_dir / "scripts_a"
            scripts_dir_b = root_dir / "scripts_b"
            scripts_dir_a.mkdir()
            scripts_dir_b.mkdir()
            sample_py = scripts_dir_b / "macro.py"
            sample_py.write_text("print(ctx.tick)\n", encoding="utf-8")

            with _open_tastudio_app(preferences_path=pref_path, save_prefs_on_close=True) as app:
                app.user_prefs.active_tab = 0
                app.user_prefs.last_script_dir = str(scripts_dir_a)

                # 2. Undo does NOT jump back to user_prefs.active_tab
                app.notebook.select(app.lint_tab)
                app._handle_ui_undo_applied(("Undo", "Edit Cmd @T10", {"greenzoneInvalidated": 1}))
                self.assertEqual(app.notebook.select(), str(app.lint_tab))

                # 3. Units registry & checkpoints preserved across online->offline promotion, branch & optimizer saves
                sample_units = [
                    {"record": "unit", "id": 86, "tag": "heavyTank#1", "type": "heavyTank", "team": 0, "tick": 0, "x": 100.0, "y": 100.0}
                ]
                sample_cmds = [
                    {"record": "cmd", "tick": 10, "team": 0, "units": [86], "wp": {"type": "move", "x": 200.0, "y": 200.0}}
                ]
                sample_cps = [{"record": "checkpoint", "tick": 60, "combinedSha256": "deadbeef1234"}]
                app._apply_movie(
                    {
                        "header": {"record": "header", "mapName": "mission_1", "initialSeed": 777},
                        "units": sample_units,
                        "commands": sample_cmds,
                        "checkpoints": sample_cps,
                    }
                )
                self.assertEqual(app.movie_units, sample_units)
                self.assertTrue(app._promote_online_movie_to_offline())
                assert app.offline_movie is not None
                self.assertEqual(app.offline_movie.units, sample_units)
                self.assertEqual(app.offline_movie.checkpoints, sample_cps)

                # Optimizer branch movie builder preserves units & checkpoints
                opt_mv = app._build_optimizer_best_branch_movie(sample_cmds)
                self.assertEqual(opt_mv.units, sample_units)
                self.assertEqual(opt_mv.checkpoints, sample_cps)

                # Offline branch save preserves units & checkpoints
                bm = BranchManager(root_dir / "branches")
                app.branch_manager = bm
                saved_info = bm.save_branch("check_preserve", "mission_1", opt_mv, tick=60)
                reloaded_mv: RwtasMovie = bm.load_branch_movie(saved_info)
                self.assertEqual(reloaded_mv.units, sample_units)
                self.assertEqual(reloaded_mv.checkpoints, sample_cps)

                # Online branch save via _save_branch_dialog preserves units & checkpoints
                class BranchSaveClient:
                    connected = True

                    def get_movie(self) -> dict[str, Any]:
                        return {
                            "hasMovie": True,
                            "header": {"record": "header", "mapName": "mission_1", "initialSeed": 777},
                            "units": sample_units,
                            "commands": sample_cmds,
                            "checkpoints": sample_cps,
                        }

                    def get_state(self) -> dict[str, Any]:
                        return {"inMatch": True, "tick": 60, "igtMs": 960}

                    def capture_hash(self) -> dict[str, Any]:
                        return {"combinedSha256": "deadbeef1234"}

                    def close(self) -> None:
                        pass

                app.client = BranchSaveClient()  # type: ignore[assignment]
                with mock.patch("companion.ui.branches_mixin.simpledialog.askstring", side_effect=["online_br", "notes"]):
                    app._save_branch_dialog()
                _drain_ui_queue(app, expected_min=1)
                online_brs = [b for b in bm.list_branches("mission_1") if b.name == "online_br"]
                self.assertEqual(len(online_brs), 1)
                online_mv = bm.load_branch_movie(online_brs[0])
                self.assertEqual(online_mv.units, sample_units)
                self.assertEqual(online_mv.checkpoints, sample_cps)
                app.client = None

                # 4. _get_ide_live_units passes exclude_trees=True
                recorded_kwargs: list[dict[str, Any]] = []

                class UnitSpyClient:
                    connected = True

                    def get_units(self, **kw: Any) -> dict[str, Any]:
                        recorded_kwargs.append(dict(kw))
                        return {"units": [{"id": 86, "type": "heavyTank", "team": 0, "x": 10.0, "y": 20.0, "hp": 500.0}]}

                    def close(self) -> None:
                        pass

                app.client = UnitSpyClient()  # type: ignore[assignment]
                units_out = app._get_ide_live_units()
                self.assertEqual(len(units_out), 1)
                self.assertTrue(recorded_kwargs and recorded_kwargs[0].get("exclude_trees") is True)
                app.client = None

                # 5. Script IDE Open/Save dialogs use and persist user_prefs.last_script_dir
                open_dirs: list[Any] = []

                def fake_open(**kw: Any) -> str:
                    open_dirs.append(kw.get("initialdir"))
                    return str(sample_py)

                with mock.patch("companion.script_ide.filedialog.askopenfilename", side_effect=fake_open):
                    app.script_ide._load_file()
                self.assertEqual(Path(str(open_dirs[0])).resolve(), scripts_dir_a.resolve())
                self.assertEqual(Path(app.user_prefs.last_script_dir).resolve(), scripts_dir_b.resolve())

                save_dirs: list[Any] = []
                out_script = scripts_dir_a / "saved_macro.py"

                def fake_save(**kw: Any) -> str:
                    save_dirs.append(kw.get("initialdir"))
                    return str(out_script)

                with mock.patch("companion.script_ide.filedialog.asksaveasfilename", side_effect=fake_save):
                    app.script_ide._save_file_as()
                self.assertEqual(Path(str(save_dirs[0])).resolve(), scripts_dir_b.resolve())
                self.assertEqual(Path(app.user_prefs.last_script_dir).resolve(), scripts_dir_a.resolve())
                self.assertTrue(out_script.is_file())

    def test_stage0_command_editor_preserves_rare_fields_and_memory_scroll_preserved(self) -> None:
        from companion.ui.dialogs import CommandEditorDialog

        with _open_tastudio_app() as app:
            # 1. CommandEditorDialog preserves attackMode + rare fields on stance command
            stance_cmd: dict[str, Any] = {
                "record": "cmd",
                "tick": 42,
                "team": 0,
                "player": 0,
                "units": [86],
                "unitTags": ["heavyTank#1"],
                "attackMode": "aggressive",
                "replace": True,
                "undo": True,
                "sharedMask": 3,
            }
            dlg1 = CommandEditorDialog(app.root, "Edit Stance", initial=stance_cmd, modal=False)
            self.assertEqual(dlg1.var_kind.get(), "attackMode")
            self.assertEqual(dlg1.var_attack_mode.get(), "aggressive")
            dlg1.var_tick.set("45")
            dlg1._on_ok()
            assert dlg1.result is not None
            self.assertEqual(dlg1.result["tick"], 45)
            self.assertEqual(dlg1.result["attackMode"], "aggressive")
            self.assertTrue(dlg1.result.get("replace"))
            self.assertTrue(dlg1.result.get("undo"))
            self.assertEqual(dlg1.result.get("unitTags"), ["heavyTank#1"])
            self.assertEqual(dlg1.result.get("sharedMask"), 3)
            self.assertNotIn("wp", dlg1.result)

            # 2. Waypoint build command preserves buildQueue=3 and rare waypoint fields
            build_cmd: dict[str, Any] = {
                "record": "cmd",
                "tick": 120,
                "team": 0,
                "units": [12],
                "unitTags": ["builder#1"],
                "dedup": True,
                "wp": {
                    "type": "build",
                    "buildType": "extractor",
                    "buildQueue": 3,
                    "x": 100.0,
                    "y": 200.0,
                    "force": True,
                    "extraX": 15.0,
                    "extraY": 25.0,
                    "flagM": True,
                    "wpAction": "act_custom",
                },
            }
            dlg2 = CommandEditorDialog(app.root, "Edit Build", initial=build_cmd, modal=False)
            dlg2.var_x.set("140.0")
            dlg2._on_ok()
            assert dlg2.result is not None
            self.assertTrue(dlg2.result.get("dedup"))
            self.assertEqual(dlg2.result["wp"]["x"], 140.0)
            self.assertEqual(dlg2.result["wp"]["buildQueue"], 3)
            self.assertTrue(dlg2.result["wp"]["force"])
            self.assertEqual(dlg2.result["wp"]["extraX"], 15.0)
            self.assertEqual(dlg2.result["wp"]["wpAction"], "act_custom")

            # 3. Action command preserves actionTarget and explicit (0.0, 0.0) actionX/actionY
            act_cmd: dict[str, Any] = {
                "record": "cmd",
                "tick": 80,
                "team": 0,
                "units": [5],
                "action": "build_heavyTank",
                "actionX": 0.0,
                "actionY": 0.0,
                "actionTarget": 99,
                "undo": True,
            }
            dlg3 = CommandEditorDialog(app.root, "Edit Action", initial=act_cmd, modal=False)
            dlg3._on_ok()
            assert dlg3.result is not None
            self.assertEqual(dlg3.result["action"], "build_heavyTank")
            self.assertEqual(dlg3.result["actionTarget"], 99)
            self.assertEqual(dlg3.result["actionX"], 0.0)
            self.assertEqual(dlg3.result["actionY"], 0.0)
            self.assertTrue(dlg3.result.get("undo"))

            # 4. Memory Watch Treeview preserves selection and yview scroll across telemetry polls
            app.last_units = [
                {"id": i, "tag": f"tank#{i}", "type": "tank", "team": 0, "x": float(i * 10), "y": 50.0, "hp": 200.0, "maxHp": 200.0}
                for i in range(1, 81)
            ]
            app.last_teams = [{"teamId": 0, "isPlayer": True, "credits": 1000.0, "unitCount": 80}]
            app.root.update_idletasks()
            app._render_memory_tables()
            app.unit_tree.selection_set(("u_35", "u_36"))
            app.unit_tree.focus("u_35")
            app.unit_tree.yview_moveto(0.45)
            app.root.update_idletasks()
            before_y = app.unit_tree.yview()[0]
            self.assertGreater(before_y, 0.05)

            # Simulate next 350ms telemetry poll updating HP values
            app.last_units[34]["hp"] = 180.0
            app._render_memory_tables()
            app.root.update_idletasks()
            self.assertEqual(app.unit_tree.selection(), ("u_35", "u_36"))
            self.assertEqual(app.unit_tree.focus(), "u_35")
            self.assertAlmostEqual(app.unit_tree.yview()[0], before_y, delta=0.05)

    def test_pillar1_preferences_hud_astar_memory_subtabs_and_minimap_caching(self) -> None:
        from companion.preferences import UserPreferences, load_user_preferences, save_user_preferences
        from companion.ui.dialogs import PreferencesDialog

        with tempfile.TemporaryDirectory() as tmp:
            pref_path = Path(tmp) / "rwtas-preferences.json"
            # Legacy file defaults
            pref_path.write_text(json.dumps({"hotkey_preset": "US"}), encoding="utf-8")
            legacy = load_user_preferences(pref_path)
            self.assertTrue(legacy.minimap_show_resources)
            self.assertFalse(legacy.minimap_show_ai_targets)
            self.assertFalse(legacy.minimap_show_astar_paths)
            self.assertFalse(legacy.hud_astar_paths)

            prefs = UserPreferences(
                minimap_show_resources=False,
                minimap_show_ai_targets=True,
                minimap_show_astar_paths=True,
                hud_astar_paths=True,
            )
            save_user_preferences(prefs, pref_path)
            loaded = load_user_preferences(pref_path)
            self.assertFalse(loaded.minimap_show_resources)
            self.assertTrue(loaded.minimap_show_ai_targets)
            self.assertTrue(loaded.minimap_show_astar_paths)
            self.assertTrue(loaded.hud_astar_paths)

            with _open_tastudio_app(preferences_path=pref_path, save_prefs_on_close=False) as app:
                # PreferencesDialog wires hud_astar_paths and preserves minimap intel booleans
                dlg = PreferencesDialog(app.root, loaded, modal=False)
                self.assertTrue(dlg.var_hud_astar_paths.get())
                dlg.var_hud_astar_paths.set(False)
                dlg._on_save()
                assert dlg.result is not None
                self.assertFalse(dlg.result.hud_astar_paths)
                self.assertTrue(dlg.result.minimap_show_ai_targets)
                self.assertTrue(dlg.result.minimap_show_astar_paths)

                # Spy client verifying lean conditional polling & overlay sync
                calls: list[tuple[str, dict[str, Any]]] = []

                class IntelFakeClient:
                    connected = True
                    host = "127.0.0.1"
                    port = 43980

                    def set_overlay_config(self, **kw: Any) -> dict[str, Any]:
                        calls.append(("overlay.setConfig", dict(kw)))
                        return {"ok": True}

                    def get_units(self, **kw: Any) -> dict[str, Any]:
                        calls.append(("memory.units", dict(kw)))
                        u: dict[str, Any] = {
                            "id": 10,
                            "type": "landFactory",
                            "team": 0,
                            "x": 200.0,
                            "y": 240.0,
                            "hp": 1200.0,
                            "maxHp": 1200.0,
                            "selected": True,
                            "isBuilding": True,
                        }
                        if kw.get("include_details"):
                            u["factory"] = {
                                "queue": [{"actionId": "build_tank", "unitType": "tank", "count": 2, "progress": 0.5}],
                                "activeProgress": 0.5,
                                "rallyX": 450.0,
                                "rallyY": 480.0,
                            }
                            u["path"] = {"ready": True, "remainingDelay": 0.0, "nodes": [[260.0, 260.0], [420.0, 420.0]]}
                        return {"tick": 100, "units": [u]}

                    def get_teams(self) -> dict[str, Any]:
                        calls.append(("memory.teams", {}))
                        return {"tick": 100, "teams": [{"teamId": 0, "isPlayer": True, "credits": 800.0}]}

                    def get_ai(self, team: int | None = None) -> dict[str, Any]:
                        calls.append(("memory.ai", {"team": team}))
                        return {
                            "tick": 100,
                            "aiTeams": [
                                {
                                    "teamId": 1,
                                    "credits": 1200.0,
                                    "difficulty": 0,
                                    "defeated": False,
                                    "baseZones": [
                                        {
                                            "zoneId": 1,
                                            "x": 700.0,
                                            "y": 700.0,
                                            "radius": 180.0,
                                            "state": "Active",
                                            "underAttack": True,
                                            "underAttackTimer": 5.0,
                                            "buildDelay": 1.2,
                                            "targetBuildingType": "turret",
                                            "unaffordablePrice": 0,
                                            "builders": 2,
                                            "idleBuilders": 1,
                                            "unitCount": 9,
                                        }
                                    ],
                                    "attackGroups": [
                                        {
                                            "zoneId": 2,
                                            "x": 650.0,
                                            "y": 620.0,
                                            "radius": 100.0,
                                            "attacking": True,
                                            "staging": False,
                                            "desiredSize": 6,
                                            "memberUnitIds": [21, 22],
                                            "memberCount": 2,
                                            "waitTimer": 0.0,
                                            "stageTimer": 0.0,
                                            "targetX": 220.0,
                                            "targetY": 240.0,
                                            "targetUnitId": 10,
                                            "moveType": "LAND",
                                        }
                                    ],
                                    "transportGroups": [],
                                }
                            ],
                        }

                    def get_triggers(self) -> dict[str, Any]:
                        calls.append(("memory.triggers", {}))
                        return {
                            "tick": 100,
                            "hasMissionEngine": True,
                            "isSkirmish": False,
                            "survival": {"active": True, "waveNumber": 3, "waveTimer": 12.5},
                            "triggers": [
                                {
                                    "id": "t1",
                                    "name": "IntroWave",
                                    "type": "unitAdd",
                                    "team": 1,
                                    "activated": True,
                                    "repeat": False,
                                    "warmupMs": 1000,
                                    "delayMs": 0,
                                    "timerMs": 500,
                                    "text": "Wave incoming",
                                }
                            ],
                        }

                    def get_map(self, max_grid_dim: int | None = None, include_intel: bool = False) -> dict[str, Any]:
                        calls.append(("memory.map", {"max_grid_dim": max_grid_dim, "include_intel": include_intel}))
                        return {
                            "mapPath": str(app.latest_state.get("mapPath", "maps/m1.tmx")),
                            "mapName": "m1",
                            "worldWidth": 1000.0,
                            "worldHeight": 1000.0,
                            "gridW": 2,
                            "gridH": 2,
                            "terrain": "..~#",
                            "camera": {"x": 0.0, "y": 0.0, "viewWorldW": 300.0, "viewWorldH": 200.0},
                            "resourcePools": [{"tileX": 5, "tileY": 6, "x": 110.0, "y": 130.0}],
                            "fog": {"enabled": True, "exploredRatio": 0.4, "visibleRatio": 0.2},
                        }

                    def get_trails(self, **_kw: Any) -> dict[str, Any]:
                        return {"trails": [], "events": []}

                    def close(self) -> None:
                        pass

                app.client = IntelFakeClient()  # type: ignore[assignment]
                app.latest_state = {"inMatch": True, "tick": 100, "playerTeamId": 0, "mapPath": "maps/m1.tmx", "mapName": "m1"}

                # Overlay sync sends astar_paths
                app.user_prefs.hud_astar_paths = True
                app._sync_preferences_to_live_agent()
                time.sleep(0.05)
                ov_calls = [c for c in calls if c[0] == "overlay.setConfig"]
                self.assertTrue(ov_calls and ov_calls[-1][1].get("astar_paths") is True)
                app._sync_remote_overlay_state({"astarPaths": False})
                self.assertFalse(app.user_prefs.hud_astar_paths)

                # Lean Memory Watch polling: Units & Teams tab does NOT poll AI/triggers/details
                calls.clear()
                app.mem_notebook.select(app.mem_units_tab)
                app._refresh_memory_now()
                _drain_ui_queue(app, expected_min=1)
                self.assertEqual([c[0] for c in calls], ["memory.units", "memory.teams"])
                self.assertFalse(calls[0][1].get("include_details", False))

                # AI Brain sub-tab polls memory.ai and populates zones & attack groups
                calls.clear()
                app.mem_notebook.select(app.mem_ai_tab)
                app._refresh_memory_now()
                _drain_ui_queue(app, expected_min=1)
                self.assertEqual([c[0] for c in calls], ["memory.ai"])
                self.assertEqual(len(app.ai_zones_tree.get_children()), 1)
                self.assertEqual(len(app.ai_groups_tree.get_children()), 1)
                self.assertIn("Attack Groups: 1", app.var_mem_ai_summary.get())

                # Factory Queues sub-tab polls get_units(include_details=True) and renders factory_tree
                calls.clear()
                app.mem_notebook.select(app.mem_factory_tab)
                app._refresh_memory_now()
                _drain_ui_queue(app, expected_min=1)
                self.assertTrue(any(c[0] == "memory.units" and c[1].get("include_details") is True for c in calls))
                self.assertEqual(len(app.factory_tree.get_children()), 1)
                fvals = app.factory_tree.item(app.factory_tree.get_children()[0], "values")
                self.assertIn("tank x2", str(fvals[6]))
                self.assertEqual(str(fvals[7]), "(450, 480)")

                # Triggers sub-tab polls memory.triggers and renders survival + triggers_tree
                calls.clear()
                app.mem_notebook.select(app.mem_triggers_tab)
                app._refresh_memory_now()
                _drain_ui_queue(app, expected_min=1)
                self.assertEqual([c[0] for c in calls], ["memory.triggers"])
                self.assertEqual(len(app.triggers_tree.get_children()), 1)
                self.assertIn("Wave 3", app.var_mem_triggers_summary.get())

                # Minimap caches static memory.map(include_intel=True) per mapPath
                calls.clear()
                app.var_mm_show_resources.set(True)
                app.var_mm_show_ai_targets.set(True)
                app.var_mm_show_astar_paths.set(True)
                app.var_mm_show_hotspots.set(False)
                app.var_mm_show_trails.set(False)
                app._refresh_minimap_now()
                _drain_ui_queue(app, expected_min=3)
                map_calls_1 = [c for c in calls if c[0] == "memory.map"]
                self.assertEqual(len(map_calls_1), 1)
                self.assertTrue(map_calls_1[0][1].get("include_intel"))
                self.assertTrue(any(c[0] == "memory.ai" for c in calls))
                self.assertTrue(any(c[0] == "memory.units" and c[1].get("include_details") is True for c in calls))

                # Second poll on same mapPath does NOT call memory.map again
                app._refresh_minimap_now()
                _drain_ui_queue(app, expected_min=2)
                map_calls_2 = [c for c in calls if c[0] == "memory.map"]
                self.assertEqual(len(map_calls_2), 1)

                # Canvas drew resource pool + AI targets + A* path without error
                app.root.update_idletasks()
                app._redraw_minimap()
                self.assertTrue(any("Resource Pool" in tip for _, _, tip in app._mm_trail_hitboxes))
                self.assertTrue(any("AttackGroup" in tip for _, _, tip in app._mm_trail_hitboxes))

                # Level change invalidates cached mapPath
                app._apply_state({"inMatch": True, "tick": 0, "mapPath": "maps/m1.tmx", "mapName": "m1", "movie": {"commandCount": 0}})
                app._apply_state({"inMatch": True, "tick": 0, "mapPath": "maps/m2.tmx", "mapName": "m2", "movie": {"commandCount": 0}})
                self.assertEqual(app._mm_cached_map_path, "")
                app._refresh_minimap_now()
                _drain_ui_queue(app, expected_min=2)
                self.assertEqual(len([c for c in calls if c[0] == "memory.map"]), 2)

                # Disconnect invalidates map cache
                app._disconnect()
                self.assertEqual(app._mm_cached_map_path, "")
                self.assertEqual(app.last_map_data, {})

    def test_pillar2_reactive_script_ide_modes_api_compile_and_parallel_workers(self) -> None:
        from companion.script_ide import (
            ALL_SCRIPT_TEMPLATES,
            CTX_API,
            METRICS_API,
            OPTIMIZER_GLOBALS,
            get_calltip,
            get_completions,
        )
        from companion.scripting import detect_script_mode, validate_script_source

        # 1. API catalog & calltips include all v1.3 reactive/intel/command methods
        ctx_labels = {it.label for it in CTX_API}
        for req in (
            "step",
            "advance_until",
            "wait_for_credits",
            "wait_for_spawn",
            "teams",
            "team_info",
            "map",
            "ai",
            "projectiles",
            "triggers",
            "actions",
            "movie_commands",
            "guard",
            "follow",
            "load_into",
            "load_up",
            "attack_mode",
            "cancel_action",
        ):
            self.assertIn(req, ctx_labels, f"Missing ctx.{req} in CTX_API")

        opt_labels = {it.label for it in OPTIMIZER_GLOBALS}
        self.assertIn("run", opt_labels)
        self.assertIn("prune_if", opt_labels)
        self.assertIn("ai", {it.label for it in METRICS_API})

        move_tip = get_calltip("ctx.move(10, [1], 100, 200, ")
        assert move_tip is not None
        self.assertIn("replace=False", move_tip.signature)
        _, pref_items = get_completions("ctx.wait_")
        self.assertIn("wait_for_credits", [it.label for it in pref_items])
        self.assertIn("wait_for_spawn", [it.label for it in pref_items])

        # 2. All templates pass sandbox validation & detect exact modes
        for name, src in ALL_SCRIPT_TEMPLATES.items():
            validate_script_source(src)
            if name.startswith("Optimizer:"):
                self.assertEqual(detect_script_mode(src), "optimizer")
            elif name.startswith("Reactive:"):
                self.assertEqual(detect_script_mode(src), "reactive")
            else:
                self.assertEqual(detect_script_mode(src), "macro")

        # 3. Mode badges, reactive compile -> undo snapshot, workers combobox & Save Best as Branch
        with _open_tastudio_app() as app:
            ide = app.script_ide

            ide.set_source("ctx.move(5, [1], 100.0, 100.0)\n")
            self.assertEqual(ide.var_mode_badge.get(), "[Macro]")

            ide.set_source("ctx.wait_for_credits(500)\nctx.step(5)\n")
            self.assertEqual(ide.var_mode_badge.get(), "[Reactive Macro]")
            self.assertIn("Compile Reactive", str(ide.btn_run.cget("text")))

            ide.set_source("PARAMS = [IntRange('t', 1, 5)]\ndef build(params, ctx):\n    ctx.move(params['t'], [1], 10, 20)\n")
            self.assertEqual(ide.var_mode_badge.get(), "[Optimizer]")

            ide.set_source("PARAMS = [IntRange('t', 1, 5)]\ndef run(params, ctx):\n    ctx.step(params['t'])\n")
            self.assertEqual(ide.var_mode_badge.get(), "[Optimizer (Closed-Loop)]")

            # Parallel workers combobox + Save Best as Branch button state
            self.assertEqual(ide.get_worker_count(), 1)
            ide.var_workers.set("4")
            self.assertEqual(ide.get_worker_count(), 4)
            self.assertEqual(str(ide.btn_save_best_branch["state"]), "disabled")
            ide.set_apply_best_enabled(True)
            self.assertEqual(str(ide.btn_save_best_branch["state"]), "normal")

            # Reactive compile updates timeline and pushes Undo snapshot
            rcli = _ReactiveFakeClient()
            app.client = rcli  # type: ignore[assignment]
            app.movie_commands = [{"record": "cmd", "tick": 1, "team": 0, "units": [1], "stop": True}]
            app.latest_state = {"inMatch": True, "playerTeamId": 0, "seed": 12345}

            ide.set_source("ctx.wait_for_credits(300)\nctx.move(ctx.tick, [1], 500.0, 400.0)\nctx.step(5)\n")
            ide._handle_run()
            _drain_ui_queue(app, expected_min=2)
            self.assertEqual(app.undo_stack.undo_count, 1)
            self.assertGreaterEqual(len(app.movie_commands), 2)
            self.assertIn("Compiled reactive script", app.var_toast.get())

            # Script IDE optimizer passes workers/map_path/fixed_seed/ai_difficulty to run_optimizer_script_source
            captured_opt_kwargs: dict[str, Any] = {}

            def fake_run_opt(**kw: Any) -> tuple[bool, str, Any, Any]:
                captured_opt_kwargs.update(kw)
                return True, "ok\n", None, None

            app.movie_header = {"record": "header", "mapPath": "maps/m1.tmx", "initialSeed": 999, "aiDifficulty": 2}
            ide.var_workers.set("1")
            with mock.patch("companion.ui.optimizer_mixin.run_optimizer_script_source", side_effect=fake_run_opt):
                app._run_script_optimizer_async("PARAMS = [IntRange('t', 1, 2)]\ndef run(p, ctx):\n    ctx.step(1)\n")
                _drain_ui_queue(app, expected_min=1)
            self.assertEqual(captured_opt_kwargs.get("workers"), 1)
            self.assertEqual(captured_opt_kwargs.get("map_path"), "maps/m1.tmx")
            self.assertEqual(captured_opt_kwargs.get("fixed_seed"), 999)
            self.assertEqual(captured_opt_kwargs.get("ai_difficulty"), 2)
            app.client = None

    def test_pillar3_seed_hunter_tab_ranking_apply_undo_branch_and_export(self) -> None:
        from companion.branches import BranchManager
        from companion.seed_hunter import SeedTrialResult

        with tempfile.TemporaryDirectory() as tmp:
            root_dir = Path(tmp)
            with _open_tastudio_app() as app:
                # 1. Seed Hunter tab exists right after Optimizer and before Lint & Remap
                tab_labels = [app.notebook.tab(i, "text") for i in range(app.notebook.index("end"))]
                self.assertIn("Seed Hunter", tab_labels)
                self.assertEqual(tab_labels.index("Seed Hunter"), tab_labels.index("Optimizer") + 1)
                self.assertLess(tab_labels.index("Seed Hunter"), tab_labels.index("Lint & Remap"))

                # 2. Auto-Cutoff toggles Eval Tick entry and switches objective to victory_igt
                app.var_seed_auto_cutoff.set(True)
                app._on_seed_auto_cutoff_toggled()
                self.assertEqual(str(app.ent_seed_eval_tick["state"]), "disabled")
                self.assertEqual(app.var_seed_objective.get(), "victory_igt")
                app.var_seed_auto_cutoff.set(False)
                app._on_seed_auto_cutoff_toggled()
                self.assertEqual(str(app.ent_seed_eval_tick["state"]), "normal")

                # 3. Live ranked sorting in seed_tree as trials arrive out of order
                t1 = SeedTrialResult(
                    seed=1001, score=50.0, tick=600, igt_ms=9600, victory=False, defeat=False,
                    player_credits=400.0, player_alive=2, enemy_alive=4, player_hp=500.0, enemy_hp=900.0,
                    ai_summary="aggressive",
                )
                t2 = SeedTrialResult(
                    seed=1002, score=320.5, tick=480, igt_ms=7680, victory=True, defeat=False,
                    player_credits=950.0, player_alive=5, enemy_alive=0, player_hp=1400.0, enemy_hp=0.0,
                    ai_summary="stalled base",
                )
                t3 = SeedTrialResult(
                    seed=1003, score=125.0, tick=600, igt_ms=9600, victory=False, defeat=False,
                    player_credits=600.0, player_alive=3, enemy_alive=2, player_hp=800.0, enemy_hp=400.0,
                    ai_summary="passive",
                )
                app._handle_ui_seed_trial((t1, t1, 1, 3))
                app._handle_ui_seed_trial((t2, t2, 2, 3))
                app._handle_ui_seed_trial((t3, t2, 3, 3))

                rows = app.seed_tree.get_children()
                self.assertEqual(rows, ("seed_1002", "seed_1003", "seed_1001"))
                top_vals = app.seed_tree.item("seed_1002", "values")
                self.assertIn("1002", str(top_vals[0]))
                self.assertIn("WIN @T480", str(top_vals[2]))

                # 4. Apply Seed to Timeline pushes cross-seed Undo snapshot and calls replace_all_commands(initial_seed=1002)
                sample_units = [{"record": "unit", "id": 10, "tag": "tank#1", "type": "tank", "team": 0, "tick": 0, "x": 50.0, "y": 50.0}]
                sample_cmds = [{"record": "cmd", "tick": 10, "team": 0, "units": [10], "wp": {"type": "move", "x": 200.0, "y": 200.0}}]
                sample_cps = [{"record": "checkpoint", "tick": 60, "combinedSha256": "abc123"}]
                app._apply_movie(
                    {
                        "header": {"record": "header", "mapName": "mission_1", "initialSeed": 111},
                        "units": sample_units,
                        "commands": sample_cmds,
                        "checkpoints": sample_cps,
                    }
                )
                replaced_calls: list[dict[str, Any]] = []

                class SeedApplyClient:
                    connected = True

                    def __init__(self) -> None:
                        self.tick = 0
                        self.seed = 111

                    def get_state(self) -> dict[str, Any]:
                        return {
                            "inMatch": True,
                            "tick": self.tick,
                            "igtMs": self.tick * 16,
                            "paused": True,
                            "playerTeamId": 0,
                            "seed": self.seed,
                            "victory": False,
                            "defeat": False,
                            "modalOpen": False,
                            "seeking": {"active": False, "targetTick": self.tick},
                            "movie": {"mode": "PLAYBACK"},
                        }

                    def get_units(self, **_kw: Any) -> dict[str, Any]:
                        return {
                            "tick": self.tick,
                            "units": [
                                {"id": 10, "team": 0, "hp": 300.0, "maxHp": 300.0, "isEnemy": False},
                                {"id": 20, "team": 1, "hp": float(200 + (self.seed % 50)), "maxHp": 300.0, "isEnemy": True},
                            ],
                        }

                    def get_teams(self) -> dict[str, Any]:
                        return {"tick": self.tick, "teams": [{"teamId": 0, "credits": 500.0 + self.seed}]}

                    def get_ai(self, **_kw: Any) -> dict[str, Any]:
                        return {"tick": self.tick, "aiTeams": [{"teamId": 1, "credits": 400.0, "baseZones": [], "attackGroups": [], "transportGroups": []}]}

                    def rewind_tick_zero(self) -> dict[str, Any]:
                        self.tick = 0
                        return {"ok": True, "tick": 0}

                    def seek_to_tick(self, tick: int, **_kw: Any) -> dict[str, Any]:
                        self.tick = int(tick)
                        return {"ok": True, "currentTick": self.tick, "targetTick": self.tick}

                    def set_movie_mode(self, _mode: str) -> dict[str, Any]:
                        return {"ok": True}

                    def dismiss_modal(self) -> dict[str, Any]:
                        return {"ok": True, "modalOpen": False}

                    def pause(self) -> dict[str, Any]:
                        return {"ok": True, "paused": True}

                    def replace_all_commands(self, cmds: list[dict[str, Any]], **kw: Any) -> dict[str, Any]:
                        replaced_calls.append({"commands": list(cmds), **kw})
                        if kw.get("initial_seed") is not None:
                            self.seed = int(kw["initial_seed"])
                        return {"ok": True, "headerChanged": True, "initialSeed": self.seed}

                    def get_movie(self) -> dict[str, Any]:
                        return {
                            "header": {"record": "header", "mapName": "mission_1", "initialSeed": self.seed},
                            "units": sample_units,
                            "commands": sample_cmds,
                            "checkpoints": sample_cps,
                        }

                    def close(self) -> None:
                        pass

                app.client = SeedApplyClient()  # type: ignore[assignment]
                app.seed_tree.selection_set("seed_1002")
                app._apply_selected_seed_to_timeline()
                _drain_ui_queue(app, expected_min=2)

                self.assertEqual(len(replaced_calls), 1)
                self.assertEqual(replaced_calls[0]["initial_seed"], 1002)
                assert app.movie_header is not None
                self.assertEqual(app.movie_header["initialSeed"], 1002)
                self.assertEqual(app.undo_stack.undo_count, 1)

                # Undo restores original seed=111
                app._undo_timeline()
                _drain_ui_queue(app, expected_min=2)
                self.assertEqual(replaced_calls[-1]["initial_seed"], 111)
                self.assertEqual(app.movie_header["initialSeed"], 111)

                # 5. Save Seed as Branch preserves units & checkpoints and sets header initialSeed
                bm = BranchManager(root_dir / "branches")
                app.branch_manager = bm
                info = app._save_seed_branch(t2, "best_seed_1002")
                saved_mv = bm.load_branch_movie(info)
                self.assertEqual(saved_mv.header.get("initialSeed"), 1002)
                self.assertEqual(saved_mv.units, sample_units)
                self.assertEqual(saved_mv.checkpoints, sample_cps)

                # 6. Export Report JSON writes valid JSON report
                rpt_path = root_dir / "seed_report.json"
                with mock.patch("companion.ui.seed_hunter_mixin.filedialog.asksaveasfilename", return_value=str(rpt_path)):
                    app._export_seed_report_json()
                self.assertTrue(rpt_path.is_file())
                rpt_data = json.loads(rpt_path.read_text(encoding="utf-8"))
                self.assertEqual(rpt_data["seedsTested"], 3)
                self.assertEqual(rpt_data["best"]["seed"], 1002)

                # 7. Start Hunt executes worker cleanly and updates status & tree
                app.var_seed_spec.set("10..12")
                app.var_seed_eval_tick.set("300")
                app.var_seed_workers.set("1")
                app._start_seed_hunt()
                _drain_ui_queue(app, expected_min=4)
                self.assertFalse(app._seed_running)
                self.assertEqual(len(app.seed_tree.get_children()), 3)
                self.assertIn("[DONE]", app.var_seed_status.get())
                app.client = None

    def test_timeline_toolbar_two_row_filter_entry_not_crushed(self) -> None:
        with _open_tastudio_app() as app:
            app.root.geometry("1220x780")
            app.notebook.select(0)
            app.root.update_idletasks()
            app.root.update()
            self.assertGreaterEqual(app.ent_cmd_filter.winfo_width(), 120)
            parent = app.ent_cmd_filter.master
            children = parent.winfo_children()
            self.assertEqual(len(children), 2)
            # Label ("Filter:") must sit to the left of the Entry box
            self.assertLess(children[0].winfo_x(), children[1].winfo_x())

    def test_v131_undo_preserves_units_and_optimizer_forwards_ai_difficulty(self) -> None:
        with _open_tastudio_app() as app:
            orig_units = [
                {"record": "unit", "id": 112, "tag": "airFactory#1", "type": "airFactory", "team": 0, "tick": 120}
            ]
            alt_units = [
                {"record": "unit", "id": 112, "tag": "hoverTank#1", "type": "hoverTank", "team": 0, "tick": 120}
            ]
            app.movie_header = {
                "record": "header",
                "mapName": "mission_1",
                "mapPath": "maps/m1.tmx",
                "initialSeed": 19,
                "aiDifficulty": -2,
            }
            app.movie_units = list(orig_units)
            app.movie_commands = [{"record": "cmd", "tick": 10, "team": 0, "units": [112], "stop": True}]

            # 1. Offline Undo/Redo preserves movie_units
            app._push_undo("Switch units")
            app.movie_units = list(alt_units)
            app.movie_commands = [{"record": "cmd", "tick": 20, "team": 0, "units": [112], "stop": True}]
            app._undo_timeline()
            self.assertEqual(app.movie_units, orig_units)
            app._redo_timeline()
            self.assertEqual(app.movie_units, alt_units)

            # 2. Online Undo forwards units=orig_units to replace_all_commands
            calls: list[dict[str, Any]] = []

            class _UndoFakeClient:
                connected = True

                def replace_all_commands(self, cmds: list[dict[str, Any]], **kw: Any) -> dict[str, Any]:
                    calls.append({"commands": list(cmds), **kw})
                    return {"ok": True}

                def get_movie(self) -> dict[str, Any]:
                    return {
                        "header": app.movie_header,
                        "units": orig_units,
                        "commands": [{"record": "cmd", "tick": 10, "team": 0, "units": [112], "stop": True}],
                        "checkpoints": [],
                    }

            app.client = _UndoFakeClient()  # type: ignore[assignment]
            app._undo_timeline()
            _drain_ui_queue(app, expected_min=2)
            self.assertEqual(len(calls), 1)
            self.assertEqual(calls[0].get("units"), orig_units)

            # 3. Optimizer GUI worker forwards ai_difficulty into ParallelWorkerPool
            pool_seen: list[dict[str, Any]] = []

            class _FakePool:
                def __init__(self, **kw: Any) -> None:
                    pool_seen.append(dict(kw))

                def start(self, cancel_event: Any = None) -> list[Any]:
                    _ = cancel_event
                    raise RuntimeError("stop-after-init")

                def stop(self) -> None:
                    pass

            assert app.client is not None
            with mock.patch("companion.ui.optimizer_mixin.ParallelWorkerPool", _FakePool):
                app._execute_optimizer_worker(
                    cli=app.client,
                    cfg={
                        "workers": 2,
                        "baseline_tick": 0,
                        "eval_tick": 60,
                        "auto_cutoff": False,
                        "trial_timeout": 10.0,
                        "max_eval_ticks": 500,
                        "max_trials": 5,
                    },
                    base_cmds=list(app.movie_commands),
                    space=[],
                    builder=lambda _p, b: b,
                    strategy="grid",
                    obj_name="combat_advantage",
                    target_units=[],
                    map_path="maps/m1.tmx",
                    fixed_seed=19,
                    ai_difficulty=-2,
                )
            self.assertEqual(len(pool_seen), 1)
            self.assertEqual(pool_seen[0].get("ai_difficulty"), -2)
            self.assertEqual(pool_seen[0].get("fixed_seed"), 19)
            app.client = None


if __name__ == "__main__":
    unittest.main()
