"""Comprehensive unit and Java<->Python JSON contract tests for RW-TAS v1.3 core."""

from __future__ import annotations

import copy
import json
import random
import tempfile
import threading
import unittest
from pathlib import Path
from typing import Any
from unittest import mock

from companion.branches import BranchManager
from companion.launcher import LauncherConfig, build_launch_command
from companion.optimizer import (
    EvalMetrics,
    IntRange,
    TasClientProtocol,
    TasIntelClientProtocol,
    TasOptimizer,
    compute_earliest_diff_tick,
    make_command_perturbation_builder,
    obj_combat_advantage,
)
from companion.parallel_optimizer import ParallelTasOptimizer, ParallelWorkerPool
from companion.rwtas_client import RwTasClient
from companion.rwtas_format import RwtasMovie, dump_rwtas_string, load_rwtas_string
from companion.scripting import (
    ScriptSecurityError,
    TasScriptContext,
    detect_script_mode,
    is_reactive_optimizer_script,
    run_optimizer_script_source,
    run_reactive_compile_source,
    run_script_source,
    validate_script_source,
)
from companion.seed_hunter import (
    SEED_OBJECTIVES,
    SeedHunter,
    SeedHuntResult,
    _build_cli_parser,
    make_seed_objective,
    obj_ai_weakness,
    parse_seed_spec,
    summarize_ai_state,
)

# ---------------------------------------------------------------------------
# Canonical Java v1.3 JSON Payloads (matching Shared IPC JSON-RPC Contract)
# ---------------------------------------------------------------------------

CANONICAL_AI_PAYLOAD: dict[str, Any] = {
    "tick": 300,
    "aiTeams": [
        {
            "teamId": 1,
            "credits": 1450.5,
            "difficulty": 0,
            "defeated": False,
            "baseAccum": 12.5,
            "stratCooldown": 45.0,
            "startDelay": 10.0,
            "baseZones": [
                {
                    "zoneId": 1,
                    "x": 1800.0,
                    "y": 1900.0,
                    "radius": 350.0,
                    "state": "Active",
                    "underAttack": False,
                    "underAttackTimer": 0.0,
                    "buildDelay": 18.0,
                    "targetBuildingType": "landFactory",
                    "unaffordablePrice": 700,
                    "builders": 3,
                    "idleBuilders": 2,
                    "unitCount": 9,
                }
            ],
            "attackGroups": [
                {
                    "zoneId": 2,
                    "x": 1500.0,
                    "y": 1400.0,
                    "radius": 180.0,
                    "attacking": False,
                    "staging": True,
                    "desiredSize": 6,
                    "memberUnitIds": [201, 202, 203],
                    "memberCount": 3,
                    "waitTimer": 25.0,
                    "stageTimer": 15.0,
                    "targetX": 400.0,
                    "targetY": 450.0,
                    "targetUnitId": 86,
                    "moveType": "LAND",
                }
            ],
            "transportGroups": [
                {
                    "zoneId": 3,
                    "x": 1700.0,
                    "y": 1850.0,
                    "radius": 120.0,
                    "ready": False,
                    "desiredCount": 4,
                    "memberUnitIds": [210],
                    "memberCount": 1,
                    "targetX": 300.0,
                    "targetY": 350.0,
                    "targetUnitId": -1,
                }
            ],
        }
    ],
}

CANONICAL_PROJECTILES_PAYLOAD: dict[str, Any] = {
    "tick": 300,
    "projectiles": [
        {
            "id": 9001,
            "team": 1,
            "x": 620.0,
            "y": 510.0,
            "z": 12.5,
            "vx": -4.2,
            "vy": 1.1,
            "vz": -0.3,
            "sourceUnitId": 201,
            "targetUnitId": 86,
            "directDamage": 45.0,
            "areaDamage": 20.0,
            "splashRadius": 35.0,
            "homing": True,
            "remainingLife": 42.0,
        }
    ],
}

CANONICAL_TRIGGERS_PAYLOAD: dict[str, Any] = {
    "tick": 300,
    "hasMissionEngine": True,
    "isSkirmish": False,
    "survival": {"active": True, "waveNumber": 2, "waveTimer": 48.5},
    "triggers": [
        {
            "id": "trig_wave2",
            "name": "Wave 2 Reinforcements",
            "type": "unitAdd",
            "team": 1,
            "activated": False,
            "repeat": False,
            "warmupMs": 60000,
            "delayMs": 0,
            "timerMs": 12000,
            "text": "Incoming wave!",
        }
    ],
}

CANONICAL_ACTIONS_PAYLOAD: dict[str, Any] = {
    "tick": 300,
    "unitTypes": {
        "landFactory": [
            {
                "actionId": "u_heavyTank",
                "title": "Heavy Tank",
                "description": "Armored tank",
                "creditsCost": 600,
                "buildSpeed": 0.0025,
                "buildTimeTicks": 400,
                "isQueueAction": True,
                "buildUnitType": "heavyTank",
            }
        ]
    },
}

CANONICAL_DETAILED_UNIT: dict[str, Any] = {
    "id": 86,
    "tag": "heavyTank#1",
    "type": "heavyTank",
    "team": 0,
    "x": 420.0,
    "y": 380.0,
    "hp": 500.0,
    "maxHp": 600.0,
    "isBuilding": False,
    "isTree": False,
    "isEnemy": False,
    "fogVisible": True,
    "z": 0.0,
    "facing": 45.0,
    "vx": 1.2,
    "vy": 0.4,
    "turrets": [{"index": 0, "angle": 50.0, "reload": 12.0, "warmup": 0.0}],
    "factory": None,
    "waypoints": [{"type": "move", "x": 800.0, "y": 600.0, "targetUnitId": -1, "buildType": ""}],
    "path": {"ready": True, "remainingDelay": 0.0, "nodes": [[430.0, 390.0], [800.0, 600.0]]},
}

CANONICAL_MAP_INTEL_PAYLOAD: dict[str, Any] = {
    "tick": 300,
    "mapPath": "maps/missions/m1_mission.tmx",
    "mapName": "m1_mission",
    "tilesX": 100,
    "tilesY": 100,
    "tileWidth": 20,
    "tileHeight": 20,
    "worldWidth": 2000.0,
    "worldHeight": 2000.0,
    "resourcePools": [{"tileX": 12, "tileY": 15, "x": 250.0, "y": 310.0}],
    "fog": {
        "enabled": True,
        "los": True,
        "revealed": False,
        "exploredTiles": 2500,
        "visibleTiles": 600,
        "totalTiles": 10000,
        "exploredRatio": 0.25,
        "visibleRatio": 0.06,
    },
}


# ---------------------------------------------------------------------------
# Stateful Fake Sim Clients for Offline Testing
# ---------------------------------------------------------------------------


class _GreenzoneTrackingFakeClient:
    """Fake client mirroring Java `GreenzoneBuffer.truncateAfter(diffTick)` semantics."""

    connected = True

    def __init__(self) -> None:
        self.tick = 0
        self.mode = "OFF"
        self.cmds: list[dict[str, Any]] = []
        self.greenzone: dict[int, list[dict[str, Any]]] = {0: []}
        self.seek_log: list[dict[str, Any]] = []
        self.units_calls: list[dict[str, Any]] = []
        self.evicted_ticks: list[int] = []

    def get_state(self) -> dict[str, Any]:
        return {
            "inMatch": True,
            "tick": self.tick,
            "igtMs": self.tick * 16,
            "victory": False,
            "defeat": False,
            "playerTeamId": 0,
            "seeking": {"active": False, "targetTick": self.tick},
            "movie": {"mode": self.mode, "commandCount": len(self.cmds)},
        }

    def set_movie_mode(self, mode: str) -> dict[str, Any]:
        self.mode = mode
        return {"ok": True}

    def capture_greenzone(self) -> dict[str, Any]:
        self.greenzone[self.tick] = copy.deepcopy(self.cmds)
        return {"ok": True, "tick": self.tick}

    def replace_all_commands(
        self,
        commands: list[dict[str, Any]],
        increment_rerecord: bool = False,
        auto_resync: bool = False,
    ) -> dict[str, Any]:
        _ = (increment_rerecord, auto_resync)
        diff = compute_earliest_diff_tick(self.cmds, commands)
        self.cmds = copy.deepcopy(commands)
        if diff is not None:
            for t in [k for k in self.greenzone if k > diff]:
                del self.greenzone[t]
                self.evicted_ticks.append(t)
        return {"ok": True}

    def seek_to_tick(
        self,
        tick: int,
        force_reload: bool = False,
        reload_before_tick: int | None = None,
        stop_on_outcome: bool = False,
    ) -> dict[str, Any]:
        self.seek_log.append(
            {
                "tick": tick,
                "force_reload": force_reload,
                "reload_before_tick": reload_before_tick,
                "stop_on_outcome": stop_on_outcome,
                "has_gz_at_reload": (reload_before_tick in self.greenzone)
                if reload_before_tick is not None
                else False,
            }
        )
        self.tick = int(tick)
        return {"ok": True}

    def get_units(
        self,
        team: int | None = None,
        selected_only: bool = False,
        limit: int = 500,
        exclude_trees: bool = False,
        include_details: bool = False,
    ) -> dict[str, Any]:
        self.units_calls.append(
            {
                "team": team,
                "selected_only": selected_only,
                "limit": limit,
                "exclude_trees": exclude_trees,
                "include_details": include_details,
            }
        )
        t0 = int(self.cmds[0]["tick"]) if self.cmds else 40
        enemy_hp = float(abs(t0 - 30) * 10)
        units = [
            {"id": 1, "team": 0, "hp": 500.0, "maxHp": 500.0, "isEnemy": False, "isTree": False, "dead": False},
            {"id": 2, "team": 2, "hp": 400.0, "maxHp": 400.0, "isEnemy": False, "isTree": False, "dead": False},
            {"id": 3, "team": 1, "hp": enemy_hp, "maxHp": 500.0, "isEnemy": True, "isTree": False, "dead": False},
        ]
        if not exclude_trees:
            units.append(
                {"id": 99, "team": -1, "hp": 100.0, "maxHp": 100.0, "isEnemy": False, "isTree": True, "dead": False}
            )
        return {"tick": self.tick, "units": units}

    def get_teams(self) -> dict[str, Any]:
        return {
            "tick": self.tick,
            "teams": [
                {"teamId": 0, "credits": 1350.0, "isPlayer": True},
                {"teamId": 1, "credits": 900.0, "isPlayer": False},
            ],
        }

    def get_ai(self, team: int | None = None) -> dict[str, Any]:
        _ = team
        return copy.deepcopy(CANONICAL_AI_PAYLOAD)


class _ReactiveSimFakeClient:
    """Stateful fake RW-TAS client supporting reactive stepping, intel caching checks, and seed variation."""

    connected = True

    def __init__(self) -> None:
        self.tick = 0
        self.mode = "PLAYBACK"
        self.paused = True
        self.seed = 12345
        self.ai_difficulty = 0
        self.cmds: list[dict[str, Any]] = []
        self.rpc_counts: dict[str, int] = {}
        self.rewind_t0_history: list[tuple[str, int]] = []
        self.seed_apply_ticks: list[tuple[int, int]] = []
        self.fail_on_seed: int | None = None
        self.victory_tick_by_seed: dict[int, int] = {}

    def _bump(self, name: str) -> None:
        self.rpc_counts[name] = self.rpc_counts.get(name, 0) + 1

    def dismiss_modal(self) -> dict[str, Any]:
        self._bump("dismiss_modal")
        return {"ok": True}

    def pause(self) -> dict[str, Any]:
        self._bump("pause")
        self.paused = True
        return {"ok": True}

    def set_movie_mode(self, mode: str) -> dict[str, Any]:
        self._bump("set_movie_mode")
        self.mode = mode
        return {"ok": True}

    def cancel_seek(self) -> dict[str, Any]:
        self._bump("cancel_seek")
        return {"ok": True}

    def capture_greenzone(self) -> dict[str, Any]:
        self._bump("capture_greenzone")
        return {"ok": True, "tick": self.tick}

    def rewind_tick_zero(self) -> dict[str, Any]:
        self._bump("rewind_tick_zero")
        self.tick = 0
        self.rewind_t0_history.append(("rewind_t0", self.tick))
        return {"ok": True, "tick": 0}

    def replace_all_commands(
        self,
        commands: list[dict[str, Any]],
        increment_rerecord: bool = False,
        auto_resync: bool = False,
        initial_seed: int | None = None,
        ai_difficulty: int | None = None,
    ) -> dict[str, Any]:
        _ = (increment_rerecord, auto_resync)
        self._bump("replace_all_commands")
        self.cmds = copy.deepcopy(commands)
        if initial_seed is not None:
            if self.fail_on_seed is not None and int(initial_seed) == self.fail_on_seed:
                raise RuntimeError(f"Injected failure on seed {initial_seed}")
            self.seed_apply_ticks.append((int(initial_seed), self.tick))
            if self.tick == 0:
                self.seed = int(initial_seed)
        if ai_difficulty is not None:
            self.ai_difficulty = int(ai_difficulty)
        return {"ok": True, "initialSeed": self.seed, "commandCount": len(self.cmds)}

    def add_commands(self, commands: list[dict[str, Any]], auto_resync: bool = False) -> dict[str, Any]:
        _ = auto_resync
        self._bump("add_commands")
        self.cmds.extend(copy.deepcopy(commands))
        return {"ok": True, "added": len(commands), "commandCount": len(self.cmds)}

    def get_movie(self) -> dict[str, Any]:
        self._bump("get_movie")
        return {"commands": copy.deepcopy(self.cmds), "header": {"initialSeed": self.seed}}

    def step(self, ticks: int = 1) -> dict[str, Any]:
        self._bump("step")
        self.tick += int(ticks)
        return {"ok": True, "pendingSteps": 0}

    def seek_to_tick(
        self,
        tick: int,
        force_reload: bool = False,
        reload_before_tick: int | None = None,
        stop_on_outcome: bool = False,
    ) -> dict[str, Any]:
        _ = (force_reload, reload_before_tick)
        self._bump("seek_to_tick")
        target = int(tick)
        win_t = self.victory_tick_by_seed.get(self.seed)
        if stop_on_outcome and win_t is not None and win_t <= target:
            self.tick = win_t
        else:
            self.tick = target
        return {"ok": True, "currentTick": self.tick}

    def _is_victory(self) -> bool:
        win_t = self.victory_tick_by_seed.get(self.seed)
        return win_t is not None and self.tick >= win_t

    def _player_hp_for_current_state(self) -> float:
        # Used by closed-loop reactive optimizer tests: moving unit 86 to x=200 keeps HP high;
        # moving to x<50 simulates tank dying at tick >= 20 so prune_if triggers!
        target_x = 100.0
        for c in self.cmds:
            if int(c.get("tick", 0)) <= self.tick and isinstance(c.get("wp"), dict) and "x" in c["wp"]:
                target_x = float(c["wp"]["x"])
        if target_x < 50.0 and self.tick >= 20:
            return 0.0
        return max(50.0, 500.0 - abs(target_x - 200.0))

    def get_state(self) -> dict[str, Any]:
        self._bump("get_state")
        return {
            "inMatch": True,
            "tick": self.tick,
            "igtMs": self.tick * 16,
            "seed": self.seed,
            "paused": self.paused,
            "victory": self._is_victory(),
            "defeat": False,
            "modalOpen": False,
            "playerTeamId": 0,
            "pendingSteps": 0,
            "seeking": {"active": False, "targetTick": self.tick},
            "movie": {"mode": self.mode, "commandCount": len(self.cmds)},
        }

    def get_units(
        self,
        team: int | None = None,
        selected_only: bool = False,
        limit: int = 500,
        exclude_trees: bool = False,
        include_details: bool = False,
    ) -> dict[str, Any]:
        _ = (selected_only, limit)
        self._bump("get_units")
        hp = self._player_hp_for_current_state()
        u86 = copy.deepcopy(CANONICAL_DETAILED_UNIT)
        u86["hp"] = hp
        u86["dead"] = hp <= 0.0
        if not include_details:
            for k in ("z", "facing", "vx", "vy", "turrets", "factory", "waypoints", "path"):
                u86.pop(k, None)
        units: list[dict[str, Any]] = [
            u86,
            {
                "id": 10,
                "type": "landFactory",
                "team": 0,
                "x": 200.0,
                "y": 200.0,
                "hp": 1200.0,
                "maxHp": 1200.0,
                "dead": False,
                "isBuilding": True,
                "isTree": False,
                "isEnemy": False,
            },
            {
                "id": 201,
                "type": "tank",
                "team": 1,
                "x": 1500.0,
                "y": 1400.0,
                "hp": float(200 + (self.seed % 5) * 80),
                "maxHp": 600.0,
                "dead": False,
                "isBuilding": False,
                "isTree": False,
                "isEnemy": True,
            },
        ]
        # Spawn a new heavyTank at tick >= 40
        if self.tick >= 40:
            units.append(
                {
                    "id": 87,
                    "type": "heavyTank",
                    "team": 0,
                    "x": 240.0,
                    "y": 240.0,
                    "hp": 600.0,
                    "maxHp": 600.0,
                    "dead": False,
                    "isBuilding": False,
                    "isTree": False,
                    "isEnemy": False,
                }
            )
        if not exclude_trees:
            units.append(
                {
                    "id": 500,
                    "type": "tree",
                    "team": -1,
                    "x": 50.0,
                    "y": 50.0,
                    "hp": 100.0,
                    "maxHp": 100.0,
                    "dead": False,
                    "isBuilding": False,
                    "isTree": True,
                    "isEnemy": False,
                }
            )
        if team is not None:
            units = [u for u in units if int(u["team"]) == int(team)]
        return {"tick": self.tick, "units": units}

    def get_teams(self) -> dict[str, Any]:
        self._bump("get_teams")
        # Player earns +15 credits per tick starting from 300
        return {
            "tick": self.tick,
            "teams": [
                {"teamId": 0, "credits": 300.0 + self.tick * 15.0, "isPlayer": True},
                {"teamId": 1, "credits": 500.0 + (self.seed % 7) * 200.0, "isPlayer": False},
            ],
        }

    def get_map(self, max_grid_dim: int | None = None, include_intel: bool = False) -> dict[str, Any]:
        _ = max_grid_dim
        self._bump("get_map")
        data = copy.deepcopy(CANONICAL_MAP_INTEL_PAYLOAD)
        data["tick"] = self.tick
        if not include_intel:
            data.pop("resourcePools", None)
            data.pop("fog", None)
        return data

    def get_ai(self, team: int | None = None) -> dict[str, Any]:
        self._bump("get_ai")
        payload = copy.deepcopy(CANONICAL_AI_PAYLOAD)
        payload["tick"] = self.tick
        # Vary AI weakness deterministically by seed: seed 77 is maximally weak/idle!
        ai0 = payload["aiTeams"][0]
        if self.seed == 77:
            ai0["credits"] = 100.0
            ai0["startDelay"] = 180.0
            ai0["baseZones"][0]["idleBuilders"] = 4
            ai0["attackGroups"][0]["attacking"] = False
            ai0["attackGroups"][0]["memberCount"] = 0
        else:
            ai0["credits"] = 1200.0 + (self.seed % 10) * 150.0
            ai0["startDelay"] = 0.0
            ai0["baseZones"][0]["idleBuilders"] = 0
            ai0["attackGroups"][0]["attacking"] = True
            ai0["attackGroups"][0]["memberCount"] = 6
        if team is not None:
            payload["aiTeams"] = [t for t in payload["aiTeams"] if int(t["teamId"]) == int(team)]
        return payload

    def get_projectiles(self, team: int | None = None, limit: int = 500) -> dict[str, Any]:
        _ = limit
        self._bump("get_projectiles")
        payload = copy.deepcopy(CANONICAL_PROJECTILES_PAYLOAD)
        payload["tick"] = self.tick
        if team is not None:
            payload["projectiles"] = [p for p in payload["projectiles"] if int(p["team"]) == int(team)]
        return payload

    def get_triggers(self) -> dict[str, Any]:
        self._bump("get_triggers")
        payload = copy.deepcopy(CANONICAL_TRIGGERS_PAYLOAD)
        payload["tick"] = self.tick
        return payload

    def get_actions(
        self,
        *,
        unit_id: int | None = None,
        unit_type: str | None = None,
        team: int | None = None,
    ) -> dict[str, Any]:
        _ = (unit_id, team)
        self._bump("get_actions")
        payload = copy.deepcopy(CANONICAL_ACTIONS_PAYLOAD)
        payload["tick"] = self.tick
        if unit_type:
            payload["unitTypes"] = {
                k: v for k, v in payload["unitTypes"].items() if k == unit_type
            }
        return payload


# ---------------------------------------------------------------------------
# Unit & Contract Test Suite
# ---------------------------------------------------------------------------


class V13CoreTests(unittest.TestCase):
    # --- Stage 0 Fixes ---

    def test_stage0_eval_metrics_teamid_ally_enemy_trees_and_ai(self) -> None:
        state = {"tick": 120, "igtMs": 1920, "victory": False, "defeat": False, "playerTeamId": 0}
        units = [
            {"id": 1, "team": 0, "hp": 500.0, "maxHp": 600.0, "isEnemy": False, "dead": False},
            # Allied AI team (team 2, isEnemy=False) must NOT be classified as enemy!
            {"id": 2, "team": 2, "hp": 800.0, "maxHp": 800.0, "isEnemy": False, "dead": False},
            # Neutral unit (team -1, isEnemy=False)
            {"id": 3, "team": -1, "hp": 100.0, "maxHp": 100.0, "isEnemy": False, "dead": False},
            # Real enemy with isEnemy=True
            {"id": 4, "team": 1, "hp": 300.0, "maxHp": 400.0, "isEnemy": True, "dead": False},
            # Legacy unit without isEnemy key -> fallback t >= 0 and t != p_team -> enemy
            {"id": 5, "team": 3, "hp": 150.0, "maxHp": 200.0, "dead": False},
        ]
        # Java TelemetryBridge emits "teamId" (not "id")
        teams_java = [{"teamId": 0, "credits": 2450.5}, {"teamId": 1, "credits": 999.0}]
        m = EvalMetrics.from_live_telemetry(state, units, teams_java, ai=CANONICAL_AI_PAYLOAD)
        self.assertAlmostEqual(m.player_credits, 2450.5)
        self.assertEqual(m.player_alive, 1)
        self.assertAlmostEqual(m.player_hp, 500.0)
        self.assertEqual(m.enemy_alive, 2)
        self.assertAlmostEqual(m.enemy_hp, 450.0)
        self.assertEqual(m.ai["aiTeams"][0]["teamId"], 1)

        # Legacy "id" key still supported
        m_legacy = EvalMetrics.from_live_telemetry(state, units, [{"id": 0, "credits": 777.0}])
        self.assertAlmostEqual(m_legacy.player_credits, 777.0)
        self.assertEqual(m_legacy.ai, {})

    def test_stage0_optimizer_baseline_guard_and_exclude_trees(self) -> None:
        cli = _GreenzoneTrackingFakeClient()
        base_cmds = [
            {"record": "cmd", "tick": 40, "team": 0, "units": [1], "wp": {"type": "move", "x": 100.0, "y": 100.0}}
        ]
        # User passes baseline_tick=50 even though dt=-10 shifts cmd to tick 30 (< 50)
        opt = TasOptimizer(cli, base_cmds, baseline_tick=50, eval_tick=120, poll_interval_s=0.0)
        res = opt.run_search(
            strategy="grid",
            param_space=[IntRange("dt", -10, 0, step=5)],
            builder=make_command_perturbation_builder(0, tick_param="dt", dx_param=None, dy_param=None),
            objective=obj_combat_advantage(),
            max_trials=5,
        )
        # Baseline tick was guarded down to 30 so pinned snapshot @T30 survives all subsequent trials!
        self.assertEqual(opt.baseline_tick, 30)
        self.assertEqual(res.baseline_tick, 30)
        self.assertIn(30, cli.greenzone)
        self.assertNotIn(30, cli.evicted_ticks)
        # Every get_units call passed exclude_trees=True
        self.assertTrue(cli.units_calls)
        self.assertTrue(all(call["exclude_trees"] is True for call in cli.units_calls))
        # EvalMetrics captured live AI telemetry & teamId credits
        assert res.best is not None
        self.assertAlmostEqual(res.best.metrics.player_credits, 1350.0)
        self.assertEqual(res.best.metrics.ai["aiTeams"][0]["teamId"], 1)

        # Upfront min_modified_tick clamp on TasOptimizer & ParallelTasOptimizer
        opt_clamped = TasOptimizer(cli, base_cmds, baseline_tick=50, eval_tick=120, min_modified_tick=25)
        self.assertEqual(opt_clamped.baseline_tick, 25)
        popt = ParallelTasOptimizer([cli], base_cmds, baseline_tick=50, eval_tick=120, min_modified_tick=20)
        self.assertEqual(popt.baseline_tick, 20)

    def test_stage0_launcher_disable_explicit_gc_64_and_32(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tp = Path(tmp)
            rw_dir = tp / "Rusted Warfare"
            (rw_dir / "libs").mkdir(parents=True)
            (rw_dir / "game-lib.jar").write_bytes(b"PK")
            (rw_dir / "jvm64" / "bin").mkdir(parents=True)
            (rw_dir / "jvm64" / "bin" / "java.exe").write_bytes(b"MZ")
            (rw_dir / "jvm" / "bin").mkdir(parents=True)
            (rw_dir / "jvm" / "bin" / "java.exe").write_bytes(b"MZ")
            (rw_dir / "jvm-linux" / "bin").mkdir(parents=True)
            (rw_dir / "jvm-linux" / "bin" / "java").write_bytes(b"\x7fELF")
            bundle = tp / "bundle"
            bundle.mkdir()
            (bundle / "rw-tas-agent.jar").write_bytes(b"PK")

            for arch in ("64", "32"):
                argv_win, _ = build_launch_command(
                    LauncherConfig(steam_rw_dir=str(rw_dir), arch=arch),
                    base_dir=bundle,
                    platform="win32",
                )
                self.assertIn("-XX:+DisableExplicitGC", argv_win)
            argv_lin, _ = build_launch_command(
                LauncherConfig(steam_rw_dir=str(rw_dir), arch="64"),
                base_dir=bundle,
                platform="linux",
            )
            self.assertIn("-XX:+DisableExplicitGC", argv_lin)

    def test_stage0_parallel_worker_pool_jvm_flags_and_ai_difficulty(self) -> None:
        launched_args: list[list[str]] = []

        class _FakeProc:
            returncode = None

            def poll(self) -> None:
                return None

            def terminate(self) -> None:
                pass

            def wait(self, timeout: float | None = None) -> int:
                _ = timeout
                return 0

        class _FakeReadyClient:
            def close(self) -> None:
                pass

        def _fake_launch(cfg: LauncherConfig, *, extra_jvm_args: Any = (), **_kw: Any) -> Any:
            _ = cfg
            launched_args.append(list(extra_jvm_args))
            return _FakeProc()

        with (
            mock.patch("companion.parallel_optimizer.launch_rusted_warfare", side_effect=_fake_launch),
            mock.patch("companion.parallel_optimizer._wait_worker_ready", return_value=_FakeReadyClient()),
        ):
            pool = ParallelWorkerPool(
                worker_count=2,
                launcher_config=LauncherConfig(steam_rw_dir="C:/fake"),
                map_path="maps/missions/m1.tmx",
                fixed_seed=999,
                ai_difficulty=2,
                base_port=44200,
            )
            pool.start()
            pool.stop()

        self.assertEqual(len(launched_args), 2)
        for extra in launched_args:
            self.assertIn("-Drwtas.greenzoneInterval=0", extra)
            self.assertIn("-Drwtas.trailSampleInterval=0", extra)
            self.assertIn("-Drwtas.maxTurboTicks=256", extra)
            self.assertIn("-Drwtas.turboBudgetMs=50", extra)
            self.assertIn("-Drwtas.fixedSeed=999", extra)
            self.assertIn("-Drwtas.aiDifficulty=2", extra)

        # When ai_difficulty=None, property must be omitted
        launched_args.clear()
        with (
            mock.patch("companion.parallel_optimizer.launch_rusted_warfare", side_effect=_fake_launch),
            mock.patch("companion.parallel_optimizer._wait_worker_ready", return_value=_FakeReadyClient()),
        ):
            pool2 = ParallelWorkerPool(
                worker_count=1,
                launcher_config=LauncherConfig(steam_rw_dir="C:/fake"),
                map_path="maps/missions/m1.tmx",
            )
            pool2.start()
            pool2.stop()
        self.assertFalse(any(a.startswith("-Drwtas.aiDifficulty=") for a in launched_args[0]))

    def test_stage0_branches_slug_collision_safety(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            bm = BranchManager(root_dir=tmp)
            mv1 = RwtasMovie(header={"record": "header", "mapName": "m1"}, commands=[{"record": "cmd", "tick": 1, "team": 0, "units": [1], "stop": True}])
            mv2 = RwtasMovie(header={"record": "header", "mapName": "m1"}, commands=[{"record": "cmd", "tick": 2, "team": 0, "units": [1], "stop": True}])
            mv3 = RwtasMovie(header={"record": "header", "mapName": "m1"}, commands=[{"record": "cmd", "tick": 3, "team": 0, "units": [1], "stop": True}])

            # Three distinct display names that sanitize to identical slug "Run_A"
            b1 = bm.save_branch("Run A!", "m1", mv1, tick=10, notes="one")
            b2 = bm.save_branch("Run A?", "m1", mv2, tick=20, notes="two")
            b3 = bm.save_branch("Run A#", "m1", mv3, tick=30, notes="three")
            self.assertEqual(b1.slug, "Run_A")
            self.assertEqual(b2.slug, "Run_A_2")
            self.assertEqual(b3.slug, "Run_A_3")
            self.assertEqual(len(bm.list_branches("m1")), 3)
            self.assertEqual(bm.load_branch_movie(b1).commands[0]["tick"], 1)
            self.assertEqual(bm.load_branch_movie(b2).commands[0]["tick"], 2)
            self.assertEqual(bm.load_branch_movie(b3).commands[0]["tick"], 3)

            # Re-saving exact same display name updates its own disambiguated slug in place
            b2_upd = bm.save_branch("Run A?", "m1", mv2, tick=25, notes="two-updated")
            self.assertEqual(b2_upd.slug, "Run_A_2")
            self.assertEqual(b2_upd.tick, 25)
            self.assertEqual(len(bm.list_branches("m1")), 3)

            # Renaming another branch to a colliding distinct display name allocates _4 without clobbering
            b_other = bm.save_branch("Distinct", "m1", mv1, tick=5)
            b_ren = bm.rename_branch("m1", b_other.slug, "Run A$", new_notes="fourth")
            self.assertEqual(b_ren.slug, "Run_A_4")
            self.assertEqual(b_ren.name, "Run A$")
            self.assertEqual(len(bm.list_branches("m1")), 4)

            # Notes-only rename with exact same display name keeps slug unchanged
            b2_notes = bm.rename_branch("m1", "Run_A_2", "Run A?", new_notes="notes-only")
            self.assertEqual(b2_notes.slug, "Run_A_2")
            self.assertEqual(b2_notes.notes, "notes-only")

    # --- Pillar 1: Client RPC Wrappers & Java<->Python JSON Contract ---

    def test_pillar1_rpc_wrappers_and_java_json_contract(self) -> None:
        calls: list[tuple[str, dict[str, Any]]] = []

        class _RecordingClient(RwTasClient):
            def call(
                self, method: str, params: dict[str, Any] | None = None, timeout: float = 5.0
            ) -> Any:
                _ = timeout
                calls.append((method, dict(params or {})))
                return {"ok": True}

        cli: TasIntelClientProtocol = _RecordingClient()
        _basic_proto: TasClientProtocol = cli
        self.assertIs(_basic_proto, cli)

        cli.get_units()
        cli.get_units(team=1, selected_only=True, limit=250, exclude_trees=True, include_details=True)
        cli.get_map()
        cli.get_map(max_grid_dim=64, include_intel=True)
        cli.get_ai()
        cli.get_ai(team=2)
        cli.get_projectiles(team=1, limit=300)
        cli.get_triggers()
        cli.get_actions(unit_id=86, unit_type="landFactory", team=0)
        cli.set_overlay_config(
            waypoint_overlay=True,
            lookahead_ticks=240,
            attack_range_rings=True,
            sight_range_rings=False,
            ring_scope="enemies",
            astar_paths=True,
        )

        self.assertEqual(calls[0], ("memory.units", {"selectedOnly": False, "limit": 500}))
        self.assertEqual(
            calls[1],
            (
                "memory.units",
                {
                    "selectedOnly": True,
                    "limit": 250,
                    "team": 1,
                    "excludeTrees": True,
                    "includeDetails": True,
                },
            ),
        )
        self.assertEqual(calls[2], ("memory.map", {}))
        self.assertEqual(calls[3], ("memory.map", {"maxGridDim": 64, "includeIntel": True}))
        self.assertEqual(calls[4], ("memory.ai", {}))
        self.assertEqual(calls[5], ("memory.ai", {"team": 2}))
        self.assertEqual(calls[6], ("memory.projectiles", {"limit": 300, "team": 1}))
        self.assertEqual(calls[7], ("memory.triggers", {}))
        self.assertEqual(
            calls[8],
            ("memory.actions", {"unitId": 86, "unitType": "landFactory", "team": 0}),
        )
        self.assertEqual(
            calls[9],
            (
                "overlay.setConfig",
                {
                    "waypointOverlay": True,
                    "lookaheadTicks": 240,
                    "attackRangeRings": True,
                    "sightRangeRings": False,
                    "ringScope": "enemies",
                    "astarPaths": True,
                },
            ),
        )

    # --- Pillar 2: Reactive Scripting, Caching, Sandbox, Closed-Loop Optimizer ---

    def test_pillar2_mode_detection_verbs_and_rwtas_contract(self) -> None:
        self.assertEqual(detect_script_mode("ctx.move(0, [1], 10, 20)\n"), "macro")
        self.assertEqual(detect_script_mode("ctx.step(5)\n"), "reactive")
        self.assertEqual(detect_script_mode("ctx.advance_until(lambda: True)\n"), "reactive")
        self.assertEqual(detect_script_mode("ctx.wait_for_credits(500)\n"), "reactive")
        self.assertEqual(detect_script_mode('ctx.wait_for_spawn("heavyTank")\n'), "reactive")
        self.assertEqual(detect_script_mode("PARAMS = [1]\ndef build(p, ctx): pass\n"), "optimizer")
        self.assertEqual(detect_script_mode("PARAMS = [1]\ndef run(p, ctx): ctx.step(1)\n"), "optimizer")
        self.assertFalse(is_reactive_optimizer_script("PARAMS = [1]\ndef build(p, ctx): pass\n"))
        self.assertFalse(is_reactive_optimizer_script("ctx.step(5)\n"))
        self.assertTrue(is_reactive_optimizer_script("PARAMS = [1]\ndef run(p, ctx): ctx.step(1)\n"))

        # All new RW command verbs + replace=True round-trip cleanly through .rwtas JSONL
        mv = RwtasMovie(header={"record": "header", "formatVersion": 1, "totalTicks": 0})
        ctx = TasScriptContext(offline_movie=mv, default_team=0)
        ctx.move(10, [1], 100.0, 200.0, replace=True)
        ctx.move_path(12, [1], [(150.0, 250.0), (300.0, 400.0)], replace=True)
        ctx.guard(15, [1], 2, queue=True, replace=True)
        ctx.follow(16, [1], 2, replace=True)
        ctx.load_into(17, [1], 50, queue=True, replace=False)
        ctx.load_up(18, [50], 1, replace=True)
        ctx.attack_mode(19, [1, 2], "aggressive")
        ctx.cancel_action(20, [10], "u_heavyTank")
        ctx.flush()

        with self.assertRaises(ValueError):
            ctx.attack_mode(21, [1], "notARealMode")

        reloaded = load_rwtas_string(dump_rwtas_string(mv))
        self.assertEqual(len(reloaded.commands), 9)
        by_tick = {c["tick"]: c for c in reloaded.commands if c["tick"] != 12}
        self.assertTrue(by_tick[10]["replace"])
        t12_cmds = [c for c in reloaded.commands if c["tick"] == 12]
        self.assertTrue(t12_cmds[0]["replace"])
        self.assertTrue(t12_cmds[1]["queue"])
        self.assertEqual(by_tick[15]["wp"]["type"], "guard")
        self.assertEqual(by_tick[15]["wp"]["targetUnit"], 2)
        self.assertTrue(by_tick[15]["queue"])
        self.assertTrue(by_tick[15]["replace"])
        self.assertEqual(by_tick[16]["wp"]["type"], "follow")
        self.assertEqual(by_tick[17]["wp"]["type"], "loadInto")
        self.assertEqual(by_tick[17]["wp"]["targetUnit"], 50)
        self.assertEqual(by_tick[18]["wp"]["type"], "loadUp")
        self.assertEqual(by_tick[18]["wp"]["targetUnit"], 1)
        self.assertEqual(by_tick[19]["attackMode"], "aggressive")
        self.assertEqual(by_tick[20]["action"], "u_heavyTank")
        self.assertTrue(by_tick[20]["undo"])

    def test_pillar2_sandbox_str_format_block_and_seeded_random(self) -> None:
        blocked_cases = [
            'x = "{0.__class__}".format(1)',
            'x = "{a}".format_map({"a": 1})',
            'x = str.format("{}", 1)',
            'x = format(42, "d")',
            "x = ctx._compiled",
            "x = ctx._cache",
        ]
        for bad in blocked_cases:
            with self.assertRaises(ScriptSecurityError, msg=f"Must block: {bad}"):
                validate_script_source(bad)
            ok, out, _ = run_script_source(bad, TasScriptContext())
            self.assertFalse(ok)
            self.assertIn("BLOCKED", out)

        # Runtime str.format / str.format_map guard + isinstance(x, str) & f-string compatibility
        from companion.scripting import SAFE_BUILTINS

        safe_str = SAFE_BUILTINS["str"]
        with self.assertRaises(ScriptSecurityError):
            safe_str("hello {}").format("world")
        with self.assertRaises(ScriptSecurityError):
            safe_str("hello {x}").format_map({"x": "world"})
        self.assertTrue(SAFE_BUILTINS["isinstance"]("plain", safe_str))
        self.assertTrue(SAFE_BUILTINS["isinstance"]("plain", (int, safe_str)))

        ok_fstr, out_fstr, _ = run_script_source(
            's = str(42)\nassert isinstance("abc", str)\nprint(f"ok={s}")\n',
            TasScriptContext(),
        )
        self.assertTrue(ok_fstr, out_fstr)
        self.assertIn("ok=42", out_fstr)

        # Deterministic seeded random (global random, import random, from random import ...)
        rng_script = (
            "a = random.randint(1, 100000)\n"
            "import random as rmod\n"
            "b = rmod.randint(1, 100000)\n"
            "from random import randint, choice\n"
            "c = randint(1, 100000)\n"
            "d = choice(['alpha', 'beta', 'gamma', 'delta'])\n"
            "print(a, b, c, d)\n"
        )
        random.seed(99999)
        global_before = random.getstate()
        ok1, out1, _ = run_script_source(rng_script, TasScriptContext(), seed=777)
        ok2, out2, _ = run_script_source(rng_script, TasScriptContext(), seed=777)
        ok3, out3, _ = run_script_source(rng_script, TasScriptContext(), seed=888)
        self.assertTrue(ok1 and ok2 and ok3)
        self.assertEqual(out1, out2)
        self.assertNotEqual(out1, out3)
        self.assertEqual(random.getstate(), global_before)

    def test_pillar2_reactive_compile_caching_stepping_and_limits(self) -> None:
        cli = _ReactiveSimFakeClient()
        base_cmds = [
            {"record": "cmd", "tick": 0, "team": 0, "units": [86], "wp": {"type": "move", "x": 100.0, "y": 100.0}}
        ]
        progress_log: list[tuple[int, int]] = []

        reactive_src = """
# Repeated intel queries on same tick must hit per-tick cache!
u1 = ctx.units(include_details=True)
u2 = ctx.units(include_details=True)
assert len(u1) == len(u2)
assert u1[0]["path"]["ready"] is True
ai1 = ctx.ai()
ai2 = ctx.ai()
assert ai1[0]["teamId"] == 1 and len(ai2) == 1
m1 = ctx.map(include_intel=True)
m2 = ctx.map(include_intel=True)
assert len(m1["resourcePools"]) == 1 and m2["fog"]["enabled"] is True
p1 = ctx.projectiles()
p2 = ctx.projectiles()
assert p1[0]["directDamage"] == 45.0 and len(p2) == 1
tr1 = ctx.triggers()
tr2 = ctx.triggers()
assert tr1["survival"]["waveNumber"] == 2 and tr2["hasMissionEngine"] is True
ac1 = ctx.actions("landFactory")
ac2 = ctx.actions("landFactory")
assert ac1["landFactory"][0]["actionId"] == "u_heavyTank" and len(ac2) == 1
assert len(ctx.teams()) == 2 and ctx.team_info()["credits"] == 300.0
assert len(ctx.movie_commands()) == 1

# Wait for 600 credits (300 + 15*tick >= 600 -> tick 20)
reached = ctx.wait_for_credits(600, max_ticks=100, step_size=5)
assert reached is True and ctx.tick == 20
ctx.queue_action(ctx.tick, [10], "u_heavyTank")

# Wait for new heavyTank (#87 spawns at tick 40)
spawned = ctx.wait_for_spawn("heavyTank", max_ticks=100, step_size=5)
assert len(spawned) == 1 and spawned[0]["id"] == 87 and ctx.tick == 40
ctx.guard(ctx.tick, [87], 86, replace=True)
ctx.attack_mode(ctx.tick, [87], "aggressive")
ctx.step(5)
# After stepping, cache must be invalidated so ai() hits RPC again
ai_after = ctx.ai()
assert len(ai_after) == 1
print(f"compiled_at_T{ctx.tick}")
"""
        ok, out, compiled = run_reactive_compile_source(
            reactive_src,
            cli,
            base_commands=base_cmds,
            start_tick=0,
            default_team=0,
            seed=123,
            max_live_ticks=500,
            on_progress=lambda cur, cap: progress_log.append((cur, cap)),
        )
        self.assertTrue(ok, out)
        self.assertIn("compiled_at_T45", out)
        self.assertTrue(len(progress_log) > 0)
        # Per-tick caching: map/projectiles/triggers/actions called once on T0; ai called once on T0 + once on T45!
        self.assertEqual(cli.rpc_counts["get_map"], 1)
        self.assertEqual(cli.rpc_counts["get_projectiles"], 1)
        self.assertEqual(cli.rpc_counts["get_triggers"], 1)
        self.assertEqual(cli.rpc_counts["get_actions"], 1)
        self.assertEqual(cli.rpc_counts["get_ai"], 2)
        # Compiled .rwtas list includes base command @T0 + queue_action @T20 + guard @T40 + attack_mode @T40
        self.assertEqual(len(compiled), 4)
        self.assertEqual([c["tick"] for c in compiled], [0, 20, 40, 40])
        self.assertEqual(compiled[1]["action"], "u_heavyTank")
        self.assertEqual(compiled[2]["wp"]["type"], "guard")
        self.assertEqual(compiled[3]["attackMode"], "aggressive")

        # Exceeding max_live_ticks is blocked cleanly
        ok_lim, out_lim, cmds_lim = run_reactive_compile_source(
            "ctx.step(50)\n",
            _ReactiveSimFakeClient(),
            max_live_ticks=10,
        )
        self.assertFalse(ok_lim)
        self.assertEqual(cmds_lim, [])
        self.assertIn("max_live_ticks", out_lim)

        # Immediate cancel_event stops reactive compile cleanly
        cancel = threading.Event()
        cancel.set()
        ok_c, out_c, _ = run_reactive_compile_source(
            "ctx.step(5)\n",
            _ReactiveSimFakeClient(),
            cancel_event=cancel,
        )
        self.assertFalse(ok_c)
        self.assertIn("cancelled", out_c.lower())

        # Wall-clock timeout stops runaway loop in reactive compile cleanly
        ok_t, out_t, cmds_t = run_reactive_compile_source(
            "x = 0\nwhile True:\n    x += 1\n",
            _ReactiveSimFakeClient(),
            timeout_s=0.12,
            max_steps=50_000_000,
        )
        self.assertFalse(ok_t)
        self.assertEqual(cmds_t, [])
        self.assertIn("[TIMEOUT / LOOP GUARD]", out_t)

        # Non-reactive ctx blocks ctx.step()
        with self.assertRaises(RuntimeError):
            TasScriptContext(client=_ReactiveSimFakeClient(), reactive_mode=False).step(1)

    def test_pillar2_closed_loop_optimizer_run_prune_if_and_parallel(self) -> None:
        reactive_opt_script = """
CONFIG = {
    "baseline_tick": 0,
    "eval_tick": 60,
    "auto_cutoff": False,
    "strategy": "grid",
    "max_trials": 5,
    "keep_base_commands": False,
}
PARAMS = [
    Choice("tx", [20.0, 120.0, 200.0]),
]
def run(params, ctx):
    ctx.move(ctx.tick, [86], params["tx"], 200.0)
    for _ in range(6):
        ctx.step(10)
def prune_if(m):
    u = m.unit_by_id(86)
    return u is None or bool(u.get("dead")) or float(u.get("hp", 0.0)) <= 0.0
def score(m):
    u = m.unit_by_id(86)
    return float(u["hp"]) if u and not u.get("dead") else -1000.0
"""
        # 1. Single-worker closed-loop run(params, ctx) + prune_if(m)
        cli = _ReactiveSimFakeClient()
        ok, out, res, _runner = run_optimizer_script_source(reactive_opt_script, cli, [], default_team=0)
        self.assertTrue(ok, out)
        assert res is not None and res.best is not None
        self.assertEqual(res.best.params["tx"], 200.0)
        self.assertAlmostEqual(res.best.score, 500.0, places=3)
        self.assertTrue(len(res.best.commands) >= 1)
        # tx=20.0 dies at T20 and must be pruned early at T20 (< eval_tick=60)!
        pruned_trials = [t for t in res.trials if t.params["tx"] == 20.0]
        self.assertEqual(len(pruned_trials), 1)
        self.assertTrue(pruned_trials[0].metrics.pruned_at_cutoff)
        self.assertEqual(pruned_trials[0].metrics.tick, 20)

        # 2. Parallel multi-worker closed-loop run(params, ctx) + prune_if(m)
        w1, w2 = _ReactiveSimFakeClient(), _ReactiveSimFakeClient()
        ok_p, out_p, res_p, _runner_p = run_optimizer_script_source(
            reactive_opt_script,
            w1,
            [],
            default_team=0,
            workers=2,
            worker_clients=[w1, w2],
        )
        self.assertTrue(ok_p, out_p)
        assert res_p is not None and res_p.best is not None
        self.assertEqual(res_p.best.params["tx"], 200.0)
        self.assertEqual(len(res_p.trials), 3)

        # 3. Static def build + def prune_if(m) chunked early pruning
        static_prune_script = """
CONFIG = {
    "baseline_tick": 0,
    "eval_tick": 100,
    "auto_cutoff": False,
    "strategy": "grid",
    "max_trials": 5,
    "keep_base_commands": False,
    "prune_interval": 25,
}
PARAMS = [Choice("tx", [10.0, 200.0])]
def build(params, ctx):
    ctx.move(0, [86], params["tx"], 200.0)
def prune_if(m):
    u = m.unit_by_id(86)
    return u is None or bool(u.get("dead"))
def score(m):
    return m.player_hp
"""
        ok_sp, out_sp, res_sp, _ = run_optimizer_script_source(
            static_prune_script, _ReactiveSimFakeClient(), [], default_team=0
        )
        self.assertTrue(ok_sp, out_sp)
        assert res_sp is not None and res_sp.best is not None
        self.assertEqual(res_sp.best.params["tx"], 200.0)
        pruned_s = [t for t in res_sp.trials if t.params["tx"] == 10.0][0]
        self.assertTrue(pruned_s.metrics.pruned_at_cutoff)
        self.assertEqual(pruned_s.metrics.tick, 25)

        # 4. Infinite loop inside prune_if(m) is caught by loop guard
        loop_prune_script = """
CONFIG = {"baseline_tick": 0, "eval_tick": 40, "auto_cutoff": False, "strategy": "grid", "max_trials": 2, "prune_interval": 20}
PARAMS = [Choice("tx", [100.0])]
def build(params, ctx):
    ctx.move(0, [86], params["tx"], 200.0)
def prune_if(m):
    while True:
        pass
"""
        ok_lp, out_lp, res_lp, _ = run_optimizer_script_source(
            loop_prune_script,
            _ReactiveSimFakeClient(),
            [],
            callback_timeout_s=2.0,
            callback_max_steps=400,
        )
        self.assertFalse(ok_lp)
        self.assertIsNone(res_lp)
        self.assertIn("[TIMEOUT / LOOP GUARD]", out_lp)

        # 5. Infinite loop inside closed-loop def run(params, ctx) is caught by loop guard
        loop_run_script = """
CONFIG = {"baseline_tick": 0, "eval_tick": 40, "auto_cutoff": False, "strategy": "grid", "max_trials": 2}
PARAMS = [Choice("tx", [100.0])]
def run(params, ctx):
    while True:
        pass
"""
        ok_lr, out_lr, res_lr, _ = run_optimizer_script_source(
            loop_run_script,
            _ReactiveSimFakeClient(),
            [],
            callback_timeout_s=2.0,
            callback_max_steps=400,
        )
        self.assertFalse(ok_lr)
        self.assertIsNone(res_lr)
        self.assertIn("[TIMEOUT / LOOP GUARD]", out_lr)

    # --- Pillar 3: Parallel Seed Hunter ---

    def test_pillar3_parse_seed_spec_and_ai_weakness_objective(self) -> None:
        self.assertEqual(SEED_OBJECTIVES, ("victory_igt", "combat_advantage", "economy", "ai_weakness"))
        self.assertEqual(parse_seed_spec("100..104"), [100, 101, 102, 103, 104])
        self.assertEqual(parse_seed_spec("100-104"), [100, 101, 102, 103, 104])
        self.assertEqual(parse_seed_spec("104..100"), [100, 101, 102, 103, 104])
        self.assertEqual(parse_seed_spec("-2..1"), [-2, -1, 0, 1])
        self.assertEqual(parse_seed_spec("-5"), [-5])
        self.assertEqual(parse_seed_spec("1, 5, 42, 5"), [1, 5, 42])

        r1 = parse_seed_spec("random:25", sample_rng_seed=1337)
        r2 = parse_seed_spec("random:25", sample_rng_seed=1337)
        r3 = parse_seed_spec("random:25", sample_rng_seed=9999)
        self.assertEqual(len(r1), 25)
        self.assertEqual(len(set(r1)), 25)
        self.assertEqual(r1, r2)
        self.assertNotEqual(r1, r3)

        sub1 = parse_seed_spec("1..100", sample_count=8, sample_rng_seed=42)
        sub2 = parse_seed_spec("1..100", sample_count=8, sample_rng_seed=42)
        self.assertEqual(len(sub1), 8)
        self.assertEqual(sub1, sub2)

        for bad_spec in ("", "   ", "abc", "random:0"):
            with self.assertRaises(ValueError):
                parse_seed_spec(bad_spec)

        # obj_ai_weakness scores weak/stalled AI higher than aggressive/rich AI
        weak_ai = copy.deepcopy(CANONICAL_AI_PAYLOAD)
        weak_ai["aiTeams"][0]["credits"] = 100.0
        weak_ai["aiTeams"][0]["baseZones"][0]["idleBuilders"] = 4
        weak_ai["aiTeams"][0]["attackGroups"][0]["attacking"] = False

        strong_ai = copy.deepcopy(CANONICAL_AI_PAYLOAD)
        strong_ai["aiTeams"][0]["credits"] = 4000.0
        strong_ai["aiTeams"][0]["baseZones"][0]["idleBuilders"] = 0
        strong_ai["aiTeams"][0]["attackGroups"][0]["attacking"] = True
        strong_ai["aiTeams"][0]["attackGroups"][0]["memberCount"] = 10
        strong_ai["aiTeams"][0]["transportGroups"][0]["ready"] = True

        st = {"tick": 600, "igtMs": 9600, "victory": False, "defeat": False, "playerTeamId": 0}
        m_weak = EvalMetrics.from_live_telemetry(st, [], [{"teamId": 0, "credits": 500.0}], ai=weak_ai)
        m_strong = EvalMetrics.from_live_telemetry(st, [], [{"teamId": 0, "credits": 500.0}], ai=strong_ai)
        fn = obj_ai_weakness()
        self.assertGreater(fn(m_weak), fn(m_strong))
        self.assertIn("idle=4", summarize_ai_state(weak_ai, player_team=0))
        self.assertIn("drop=1", summarize_ai_state(strong_ai, player_team=0))
        self.assertEqual(summarize_ai_state({}, player_team=0), "no AI")

        for obj_name in SEED_OBJECTIVES:
            self.assertTrue(callable(make_seed_objective(obj_name)))

    def test_pillar3_seed_hunter_single_parallel_reactive_apply_and_report(self) -> None:
        # 1. Single-client SeedHunter with ai_weakness -> seed 77 must rank #1
        cli = _ReactiveSimFakeClient()
        cli.tick = 250  # start mid-match to confirm SeedHunter rewinds to T0 before applying each seed!
        seen_callbacks: list[tuple[int, int, int]] = []

        hunter = SeedHunter(
            client=cli,
            eval_tick=600,
            objective="ai_weakness",
            ai_difficulty=-1,
            poll_interval_s=0.0,
        )
        res: SeedHuntResult = hunter.run(
            [11, 77, 22, 33],
            on_result=lambda tr, _best, done, total: seen_callbacks.append((tr.seed, done, total)),
        )
        self.assertEqual(res.seeds_tested, 4)
        self.assertFalse(res.cancelled)
        self.assertIsNotNone(res.best)
        assert res.best is not None
        self.assertEqual(res.best.seed, 77)
        self.assertEqual(res.results[0].seed, 77)
        self.assertEqual(len(seen_callbacks), 4)
        # Verify every single seed was applied strictly at Tick 0!
        self.assertEqual(len(cli.seed_apply_ticks), 4)
        self.assertTrue(all(applied_at_tick == 0 for _s, applied_at_tick in cli.seed_apply_ticks))
        self.assertEqual(cli.ai_difficulty, -1)

        with tempfile.TemporaryDirectory() as tmp:
            rpt = res.save_report(Path(tmp) / "seed_report.json")
            data = json.loads(rpt.read_text(encoding="utf-8"))
            self.assertEqual(data["seedsTested"], 4)
            self.assertEqual(data["objective"], "ai_weakness")
            self.assertEqual(data["best"]["seed"], 77)
            self.assertEqual(len(data["results"]), 4)

        # 2. Multi-worker parallel SeedHunter with auto_cutoff & victory_igt
        w1, w2 = _ReactiveSimFakeClient(), _ReactiveSimFakeClient()
        for w in (w1, w2):
            w.victory_tick_by_seed = {10: 500, 20: 320, 30: 800, 40: 900}
            w.fail_on_seed = 99
        phunter = SeedHunter(
            worker_clients=[w1, w2],
            eval_tick=1200,
            objective="victory_igt",
            auto_cutoff=True,
            poll_interval_s=0.0,
        )
        pres = phunter.run([20, 10, 30, 40, 99])
        self.assertEqual(pres.seeds_tested, 5)
        assert pres.best is not None
        self.assertEqual(pres.best.seed, 20)
        self.assertTrue(pres.best.victory)
        self.assertEqual(pres.best.tick, 320)
        err_rows = [r for r in pres.results if r.seed == 99]
        self.assertEqual(len(err_rows), 1)
        self.assertIn("Injected failure", err_rows[0].error)

        # 3. SeedHunter with reactive_script_source
        rcli = _ReactiveSimFakeClient()
        rhunter = SeedHunter(
            client=rcli,
            eval_tick=100,
            objective="ai_weakness",
            reactive_script_source='ctx.move(ctx.tick, [86], 200.0, 200.0)\nctx.step(10)\n',
            poll_interval_s=0.0,
        )
        rres = rhunter.run([5, 77])
        assert rres.best is not None
        self.assertEqual(rres.best.seed, 77)
        self.assertEqual(rres.best.tick, 100)

        # 4. SeedHunter cancellation stops early cleanly
        cancel_ev = threading.Event()
        cancel_ev.set()
        c_res = SeedHunter(client=_ReactiveSimFakeClient(), eval_tick=100, poll_interval_s=0.0).run(
            [1, 2, 3], cancel_event=cancel_ev
        )
        self.assertTrue(c_res.cancelled)
        self.assertEqual(c_res.seeds_tested, 0)

        # 5. SeedHunter.apply_seed rewinds to T0 and applies initialSeed cleanly
        acli = _ReactiveSimFakeClient()
        acli.tick = 450
        apply_res = SeedHunter.apply_seed(
            acli,
            77,
            commands=[{"record": "cmd", "tick": 5, "team": 0, "units": [86], "stop": True}],
            auto_resync=False,
        )
        self.assertTrue(apply_res["ok"])
        self.assertEqual(acli.tick, 0)
        self.assertEqual(acli.seed, 77)
        self.assertEqual(acli.seed_apply_ticks[-1], (77, 0))

        # 6. CLI parser sanity check
        parsed = _build_cli_parser().parse_args(
            ["--seeds", "1..10", "--objective", "ai_weakness", "--workers", "4", "--ai-difficulty", "2"]
        )
        self.assertEqual(parsed.seeds, "1..10")
        self.assertEqual(parsed.workers, 4)
        self.assertEqual(parsed.ai_difficulty, 2)

    def test_v131_reactive_compile_thread_safety_no_stdout_mutation(self) -> None:
        import sys
        from concurrent.futures import ThreadPoolExecutor

        from companion.scripting import (
            TasScriptContext,
            run_reactive_compile_source,
            run_script_source,
        )

        orig_stdout = sys.stdout
        orig_stderr = sys.stderr

        # Verify custom file= to print() is blocked by sandbox
        bad_ok, bad_out, _ = run_script_source("print('x', file=123)\n", TasScriptContext())
        self.assertFalse(bad_ok)
        self.assertIn("file=", bad_out)

        def _worker(idx: int) -> tuple[bool, str, list[dict[str, Any]], bool]:
            cli = _ReactiveSimFakeClient()
            src = (
                f"print('worker-{idx}-start')\n"
                "ctx.move(ctx.tick, [10], 100.0, 200.0)\n"
                "ctx.step(5)\n"
                f"print('worker-{idx}-end', ctx.tick)\n"
            )
            ok, out, cmds = run_reactive_compile_source(
                src,
                cli,
                base_commands=[],
                start_tick=0,
                seed=idx + 1,
                max_live_ticks=50,
            )
            same_stdio = (sys.stdout is orig_stdout) and (sys.stderr is orig_stderr)
            return ok, out, cmds, same_stdio

        with ThreadPoolExecutor(max_workers=8) as pool:
            futs = [pool.submit(_worker, i) for i in range(16)]
            results = [f.result() for f in futs]

        self.assertIs(sys.stdout, orig_stdout)
        self.assertIs(sys.stderr, orig_stderr)
        for idx, (ok, out, cmds, same_stdio) in enumerate(results):
            self.assertTrue(ok, f"worker {idx} failed: {out}")
            self.assertTrue(same_stdio)
            self.assertEqual(out.strip(), f"worker-{idx}-start\nworker-{idx}-end 5")
            self.assertEqual(len(cmds), 1)

    def test_v131_replace_all_wire_metadata_and_ai_difficulty_propagation(self) -> None:
        from companion.optimizer import _create_cli_runner
        from companion.rwtas_client import RwTasClient
        from companion.script_ide import UNIT_DICT_KEYS
        from companion.seed_hunter import main as seed_hunter_main

        # 1. RwTasClient.replace_all_commands wire payload includes clearUnits/units/clearCheckpoints
        captured_calls: list[tuple[str, dict[str, Any]]] = []

        class _CaptureClient(RwTasClient):
            def call(self, method: str, params: dict[str, Any] | None = None, timeout: float = 5.0) -> Any:
                _ = timeout
                captured_calls.append((method, dict(params or {})))
                return {"ok": True}

        cap = _CaptureClient()
        cap.replace_all_commands([], clear_units=True, clear_checkpoints=True)
        self.assertEqual(captured_calls[-1][0], "movie.replaceAll")
        self.assertTrue(captured_calls[-1][1].get("clearUnits"))
        self.assertTrue(captured_calls[-1][1].get("clearCheckpoints"))

        sample_units = [{"record": "unit", "id": 10, "tag": "tank#1", "type": "tank", "team": 0, "tick": 0}]
        cap.replace_all_commands([], units=sample_units, checkpoints={"60": "abc"})
        self.assertEqual(captured_calls[-1][1].get("units"), sample_units)
        self.assertNotIn("clearUnits", captured_calls[-1][1])
        self.assertEqual(captured_calls[-1][1].get("checkpoints"), {"60": "abc"})

        # 2. optimizer._create_cli_runner forwards header['aiDifficulty'] to ParallelWorkerPool
        pool_kwargs_seen: list[dict[str, Any]] = []

        class _DummyPool:
            def __init__(self, **kw: Any) -> None:
                pool_kwargs_seen.append(dict(kw))

            def start(self) -> list[Any]:
                return [_ReactiveSimFakeClient(), _ReactiveSimFakeClient()]

            def stop(self) -> None:
                pass

        ns = mock.MagicMock(
            workers=2,
            arch="64",
            base_port=44200,
            baseline_tick=0,
            eval_tick=60,
            trial_timeout=10.0,
            objective="combat_advantage",
            max_eval_ticks=1000,
        )
        with mock.patch("companion.parallel_optimizer.ParallelWorkerPool", _DummyPool):
            _runner, _cli, _pool = _create_cli_runner(
                ns,
                [],
                {"mapPath": "maps/m1.tmx", "initialSeed": 19, "aiDifficulty": -2},
                None,
                False,
            )
        self.assertEqual(len(pool_kwargs_seen), 1)
        self.assertEqual(pool_kwargs_seen[0]["ai_difficulty"], -2)
        self.assertEqual(pool_kwargs_seen[0]["fixed_seed"], 19)

        # 3. seed_hunter.main inherits header['aiDifficulty'] when --ai-difficulty is omitted
        pool_kwargs_seen.clear()
        with tempfile.TemporaryDirectory() as tmp:
            mv_path = Path(tmp) / "m1.rwtas"
            mv_path.write_text(
                json.dumps(
                    {
                        "record": "header",
                        "formatVersion": 1,
                        "mapPath": "maps/m1.tmx",
                        "initialSeed": 19,
                        "aiDifficulty": -2,
                    }
                )
                + "\n",
                encoding="utf-8",
            )
            out_mv_path = Path(tmp) / "best.rwtas"
            with mock.patch("companion.seed_hunter.ParallelWorkerPool", _DummyPool):
                rc = seed_hunter_main(
                    [
                        "--movie",
                        str(mv_path),
                        "--seeds",
                        "19,20",
                        "--eval-tick",
                        "30",
                        "--workers",
                        "2",
                        "--save-best",
                        str(out_mv_path),
                    ]
                )
            self.assertEqual(rc, 0)
            self.assertEqual(len(pool_kwargs_seen), 1)
            self.assertEqual(pool_kwargs_seen[0]["ai_difficulty"], -2)
            saved_hdr = json.loads(out_mv_path.read_text(encoding="utf-8").splitlines()[0])
            self.assertEqual(saved_hdr["aiDifficulty"], -2)

        # 4. UNIT_DICT_KEYS covers all base + includeDetails keys from memory.units
        unit_keys = {item.label for item in UNIT_DICT_KEYS}
        expected_keys = {
            "id",
            "tag",
            "type",
            "team",
            "x",
            "y",
            "z",
            "facing",
            "vx",
            "vy",
            "hp",
            "maxHp",
            "shield",
            "maxShield",
            "energy",
            "buildProgress",
            "dead",
            "selected",
            "isBuilding",
            "isTree",
            "canAttack",
            "attackRange",
            "sightRange",
            "fogVisible",
            "isEnemy",
            "cooldown",
            "warmup",
            "targetScanTimer",
            "stuckTimer",
            "turrets",
            "factory",
            "waypoints",
            "path",
        }
        self.assertTrue(expected_keys.issubset(unit_keys), f"Missing UNIT_DICT_KEYS: {expected_keys - unit_keys}")


if __name__ == "__main__":
    unittest.main()
