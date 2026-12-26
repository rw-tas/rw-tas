"""Built-in Python Scripting & Optimizer IDE widget for TAStudio Companion.

Zero third-party dependencies (pure Python 3.14 + Tkinter).
All parsing, mode detection, syntax highlighting, autocomplete, calltips, and
security checks are 100% static (AST / regex) and NEVER execute user code.
"""

from __future__ import annotations

import keyword
import re
import tkinter as tk
from collections.abc import Callable, Sequence
from dataclasses import dataclass
from pathlib import Path
from tkinter import filedialog, messagebox, ttk
from typing import Any

from .scripting import (
    ScriptSecurityError,
    detect_script_mode,
    is_reactive_optimizer_script,
    validate_script_source,
)

# ---------------------------------------------------------------------------
# Static API Catalog (drives Autocomplete, Calltips & Reference Sidebar)
# ---------------------------------------------------------------------------


@dataclass(frozen=True)
class CompletionItem:
    label: str
    insert_text: str
    signature: str
    doc: str
    category: str = "ctx"


@dataclass(frozen=True)
class CalltipInfo:
    func_name: str
    signature: str
    params: tuple[str, ...]
    doc: str
    active_param: int


CTX_API: tuple[CompletionItem, ...] = (
    CompletionItem("tick", "tick", "ctx.tick -> int", "Current live simulation tick (0 if offline).", "ctx"),
    CompletionItem("team", "team", "ctx.team -> int", "Current player team ID.", "ctx"),
    CompletionItem(
        "step",
        "step(",
        "ctx.step(n=1, *, flush=True) -> int",
        "Advance live simulation by n ticks (reactive mode); returns new tick.",
        "ctx",
    ),
    CompletionItem(
        "advance_until",
        "advance_until(",
        "ctx.advance_until(predicate, max_ticks=1200, step_size=1) -> bool",
        "Step live simulation until predicate() returns True or max_ticks is reached.",
        "ctx",
    ),
    CompletionItem(
        "wait_for_credits",
        "wait_for_credits(",
        "ctx.wait_for_credits(amount, max_ticks=3600, step_size=10, team=None) -> bool",
        "Step live simulation until team credits >= amount.",
        "ctx",
    ),
    CompletionItem(
        "wait_for_spawn",
        "wait_for_spawn(",
        "ctx.wait_for_spawn(unit_type, max_ticks=3600, step_size=10, team=None, min_count=None) -> list[dict]",
        "Step live simulation until unit_type spawns and return matching units.",
        "ctx",
    ),
    CompletionItem(
        "get_compiled_commands",
        "get_compiled_commands()",
        "ctx.get_compiled_commands() -> list[dict]",
        "Return all deterministic .rwtas commands compiled during a reactive run.",
        "ctx",
    ),
    CompletionItem(
        "unit",
        "unit(",
        "ctx.unit(unit_id) -> dict | None",
        "Look up a single live unit dict by integer ID (e.g. ctx.unit(86)).",
        "ctx",
    ),
    CompletionItem(
        "units",
        "units(",
        "ctx.units(ids=None, team=None, unit_type=None, mobile_only=False, selected_only=False, alive_only=True, include_details=False, exclude_trees=True)",
        "Filter live units by IDs, team, unit_type, mobile_only, selected_only, or include_details.",
        "ctx",
    ),
    CompletionItem(
        "teams",
        "teams()",
        "ctx.teams() -> list[dict]",
        "Return live team economy & AI timer dicts (cached per tick).",
        "ctx",
    ),
    CompletionItem(
        "team_info",
        "team_info(",
        "ctx.team_info(team=None) -> dict | None",
        "Return economy/AI dict for a specific team (default: player team).",
        "ctx",
    ),
    CompletionItem(
        "map",
        "map(",
        "ctx.map(include_intel=False) -> dict",
        "Return map bounds, terrain, camera, and optional resourcePools/fog intel.",
        "ctx",
    ),
    CompletionItem(
        "ai",
        "ai(",
        "ctx.ai(team=None) -> list[dict]",
        "Return AI team dicts with baseZones, attackGroups, and transportGroups (cached per tick).",
        "ctx",
    ),
    CompletionItem(
        "projectiles",
        "projectiles(",
        "ctx.projectiles(team=None, limit=500) -> list[dict]",
        "Return active in-flight projectiles (cached per tick).",
        "ctx",
    ),
    CompletionItem(
        "triggers",
        "triggers()",
        "ctx.triggers() -> dict",
        "Return mission triggers and survival wave state (cached per tick).",
        "ctx",
    ),
    CompletionItem(
        "actions",
        "actions(",
        "ctx.actions(unit_type=None, *, unit_id=None) -> dict[str, list[dict]]",
        "Return unit/factory build actions mapped by unitType (costs, buildTimeTicks).",
        "ctx",
    ),
    CompletionItem(
        "movie_commands",
        "movie_commands()",
        "ctx.movie_commands() -> list[dict]",
        "Return current movie timeline command dicts.",
        "ctx",
    ),
    CompletionItem(
        "move",
        "move(",
        "ctx.move(tick, unit_ids, x, y, queue=False, replace=False, team=None)",
        "Issue a Move waypoint at tick for unit_ids to world (x, y) (replace=True overrides active).",
        "ctx",
    ),
    CompletionItem(
        "move_path",
        "move_path(",
        "ctx.move_path(tick, unit_ids, waypoints, attack_move=False, team=None)",
        "Queue a multi-waypoint route [(x1, y1), (x2, y2), ...] starting on tick.",
        "ctx",
    ),
    CompletionItem(
        "attack_move",
        "attack_move(",
        "ctx.attack_move(tick, unit_ids, x, y, queue=False, replace=False, team=None)",
        "Issue an Attack-Move waypoint at tick for unit_ids to (x, y).",
        "ctx",
    ),
    CompletionItem(
        "attack_unit",
        "attack_unit(",
        "ctx.attack_unit(tick, unit_ids, target_unit_id, x=0.0, y=0.0, queue=False, replace=False, team=None)",
        "Focus-fire a specific enemy target_unit_id at tick.",
        "ctx",
    ),
    CompletionItem(
        "build",
        "build(",
        "ctx.build(tick, builder_ids, build_type, x, y, build_queue=1, queue=False, replace=False, team=None)",
        "Order builders to construct build_type at world (x, y).",
        "ctx",
    ),
    CompletionItem(
        "repair",
        "repair(",
        "ctx.repair(tick, builder_ids, target_unit_id, queue=False, replace=False, team=None)",
        "Order builders to repair target_unit_id.",
        "ctx",
    ),
    CompletionItem(
        "reclaim",
        "reclaim(",
        "ctx.reclaim(tick, builder_ids, target_unit_id, queue=False, replace=False, team=None)",
        "Order builders to reclaim target_unit_id.",
        "ctx",
    ),
    CompletionItem(
        "patrol",
        "patrol(",
        "ctx.patrol(tick, unit_ids, x, y, queue=False, replace=False, team=None)",
        "Issue a Patrol waypoint to (x, y).",
        "ctx",
    ),
    CompletionItem(
        "guard",
        "guard(",
        "ctx.guard(tick, unit_ids, target_unit_id, queue=False, replace=False, team=None)",
        "Order unit_ids to guard target_unit_id.",
        "ctx",
    ),
    CompletionItem(
        "follow",
        "follow(",
        "ctx.follow(tick, unit_ids, target_unit_id, queue=False, replace=False, team=None)",
        "Order unit_ids to follow target_unit_id.",
        "ctx",
    ),
    CompletionItem(
        "load_into",
        "load_into(",
        "ctx.load_into(tick, unit_ids, transport_unit_id, queue=False, replace=False, team=None)",
        "Order unit_ids to board transport_unit_id.",
        "ctx",
    ),
    CompletionItem(
        "load_up",
        "load_up(",
        "ctx.load_up(tick, transport_ids, target_unit_id, queue=False, replace=False, team=None)",
        "Order transports to pick up target_unit_id.",
        "ctx",
    ),
    CompletionItem(
        "attack_mode",
        "attack_mode(",
        "ctx.attack_mode(tick, unit_ids, mode, team=None)",
        "Set unit combat stance (e.g. 'aggressive', 'defensive', 'holdFire', 'onlyInRange').",
        "ctx",
    ),
    CompletionItem(
        "queue_action",
        "queue_action(",
        "ctx.queue_action(tick, unit_ids, action_id, x=None, y=None, target_unit=-1, team=None)",
        "Trigger a factory/unit action (build queue item or special ability).",
        "ctx",
    ),
    CompletionItem(
        "cancel_action",
        "cancel_action(",
        "ctx.cancel_action(tick, unit_ids, action_id, team=None)",
        "Cancel/undo a queued factory or unit action (sets undo=True).",
        "ctx",
    ),
    CompletionItem(
        "rally",
        "rally(",
        "ctx.rally(tick, factory_ids, x, y, team=None)",
        "Set factory rally point to (x, y).",
        "ctx",
    ),
    CompletionItem(
        "stop",
        "stop(",
        "ctx.stop(tick, unit_ids, team=None)",
        "Cancel all current orders for unit_ids at tick.",
        "ctx",
    ),
    CompletionItem(
        "live_state",
        "live_state()",
        "ctx.live_state() -> dict",
        "Return raw live state dict (tick, igtMs, playerTeamId, victory, defeat).",
        "ctx",
    ),
    CompletionItem(
        "live_units",
        "live_units(",
        "ctx.live_units(team=None, selected_only=False) -> list[dict]",
        "Return raw list of live unit dicts.",
        "ctx",
    ),
    CompletionItem(
        "staged_commands",
        "staged_commands",
        "ctx.staged_commands -> list[dict]",
        "Commands staged so far during this script run.",
        "ctx",
    ),
)

METRICS_API: tuple[CompletionItem, ...] = (
    CompletionItem("tick", "tick", "m.tick -> int", "Simulation tick at end of trial.", "metrics"),
    CompletionItem("igt_ms", "igt_ms", "m.igt_ms -> int", "In-game time in milliseconds (tick * 16).", "metrics"),
    CompletionItem("victory", "victory", "m.victory -> bool", "True if player achieved Victory.", "metrics"),
    CompletionItem("defeat", "defeat", "m.defeat -> bool", "True if player suffered Defeat.", "metrics"),
    CompletionItem("player_hp", "player_hp", "m.player_hp -> float", "Sum of surviving player unit HP.", "metrics"),
    CompletionItem("enemy_hp", "enemy_hp", "m.enemy_hp -> float", "Sum of surviving enemy unit HP.", "metrics"),
    CompletionItem("player_alive", "player_alive", "m.player_alive -> int", "Count of surviving player units.", "metrics"),
    CompletionItem("enemy_alive", "enemy_alive", "m.enemy_alive -> int", "Count of surviving enemy units.", "metrics"),
    CompletionItem("player_credits", "player_credits", "m.player_credits -> float", "Player team credits.", "metrics"),
    CompletionItem("player_units", "player_units", "m.player_units -> list[dict]", "Surviving player unit dicts.", "metrics"),
    CompletionItem("enemy_units", "enemy_units", "m.enemy_units -> list[dict]", "Surviving enemy unit dicts.", "metrics"),
    CompletionItem("all_units", "all_units", "m.all_units -> list[dict]", "All unit dicts captured at eval.", "metrics"),
    CompletionItem("ai", "ai", "m.ai -> dict", "AI brain snapshot at trial end (aiTeams, baseZones, attackGroups).", "metrics"),
    CompletionItem(
        "unit_by_id",
        "unit_by_id(",
        "m.unit_by_id(unit_id) -> dict | None",
        "Look up a specific unit dict by ID at trial end (check u['dead'], u['x'], u['y'], u['hp']).",
        "metrics",
    ),
)

OPTIMIZER_GLOBALS: tuple[CompletionItem, ...] = (
    CompletionItem("IntRange", "IntRange(", "IntRange(name, low, high, step=1)", "Discrete integer parameter range [low, high].", "optimizer"),
    CompletionItem("FloatRange", "FloatRange(", "FloatRange(name, low, high, step=None, decimals=3)", "Floating-point parameter range [low, high].", "optimizer"),
    CompletionItem("Choice", "Choice(", "Choice(name, options)", "Categorical parameter choice list (e.g. target unit IDs).", "optimizer"),
    CompletionItem("obj_victory_igt", "obj_victory_igt()", "obj_victory_igt()", "Built-in objective: minimize Victory IGT (faster win = higher score).", "optimizer"),
    CompletionItem("obj_combat_advantage", "obj_combat_advantage()", "obj_combat_advantage(hp_weight=1.0, loss_penalty=200.0)", "Built-in objective: maximize net HP & surviving unit advantage.", "optimizer"),
    CompletionItem("obj_damage_dealt", "obj_damage_dealt(", "obj_damage_dealt(baseline_enemy_hp=0.0)", "Built-in objective: maximize enemy HP removed.", "optimizer"),
    CompletionItem("obj_economy", "obj_economy()", "obj_economy(unit_value=100.0)", "Built-in objective: maximize credits + unit count.", "optimizer"),
    CompletionItem("obj_move_closer", "obj_move_closer(", "obj_move_closer(unit_ids, target_x, target_y)", "Built-in objective: minimize average distance of units to (target_x, target_y).", "optimizer"),
    CompletionItem("obj_ai_weakness", "obj_ai_weakness()", "obj_ai_weakness()", "Built-in objective: favor weaker/stalled enemy AI states.", "optimizer"),
    CompletionItem("PARAMS", "PARAMS = [\n    \n]", "PARAMS: list[IntRange | FloatRange | Choice]", "Define searchable parameters to enable Optimizer Mode.", "optimizer"),
    CompletionItem("CONFIG", "CONFIG = {\n    \"baseline_tick\": 0,\n    \"auto_cutoff\": True,\n    \"max_eval_ticks\": 4500,\n    \"strategy\": \"coordinate_descent\",\n    \"max_trials\": 60,\n}", "CONFIG: dict", "Optional optimizer runner settings.", "optimizer"),
    CompletionItem("run", "def run(params, ctx):\n    ", "def run(params, ctx) -> None", "Closed-loop reactive optimizer callback (live stepping + intel inside each trial).", "optimizer"),
    CompletionItem("prune_if", "def prune_if(m):\n    return ", "def prune_if(m) -> bool", "Optional early-pruning hook: return True to abort a hopeless trial early.", "optimizer"),
)

UNIT_DICT_KEYS: tuple[CompletionItem, ...] = (
    CompletionItem("id", "id", 'u["id"] -> int', "Unique engine unit ID.", "unit"),
    CompletionItem("tag", "tag", 'u["tag"] -> str', "Symbolic unit tag (e.g. builder#1), or empty string.", "unit"),
    CompletionItem("type", "type", 'u["type"] -> str', "Unit type name (e.g. heavyTank, tank, builder).", "unit"),
    CompletionItem("team", "team", 'u["team"] -> int', "Owning team index.", "unit"),
    CompletionItem("x", "x", 'u["x"] -> float', "World X coordinate.", "unit"),
    CompletionItem("y", "y", 'u["y"] -> float', "World Y coordinate.", "unit"),
    CompletionItem("z", "z", 'u["z"] -> float', "World altitude Z (with include_details=True).", "unit"),
    CompletionItem("facing", "facing", 'u["facing"] -> float', "Unit facing angle in degrees (with include_details=True).", "unit"),
    CompletionItem("vx", "vx", 'u["vx"] -> float', "Velocity X (with include_details=True).", "unit"),
    CompletionItem("vy", "vy", 'u["vy"] -> float', "Velocity Y (with include_details=True).", "unit"),
    CompletionItem("hp", "hp", 'u["hp"] -> float', "Current hit points.", "unit"),
    CompletionItem("maxHp", "maxHp", 'u["maxHp"] -> float', "Maximum hit points.", "unit"),
    CompletionItem("shield", "shield", 'u["shield"] -> float', "Current shield points.", "unit"),
    CompletionItem("maxShield", "maxShield", 'u["maxShield"] -> float', "Maximum shield points.", "unit"),
    CompletionItem("energy", "energy", 'u["energy"] -> float', "Current unit energy / ammo charge.", "unit"),
    CompletionItem("buildProgress", "buildProgress", 'u["buildProgress"] -> float', "Construction progress in [0.0, 1.0].", "unit"),
    CompletionItem("dead", "dead", 'u["dead"] -> bool', "True if unit has been destroyed.", "unit"),
    CompletionItem("selected", "selected", 'u["selected"] -> bool', "True if currently selected in RW.", "unit"),
    CompletionItem("isBuilding", "isBuilding", 'u["isBuilding"] -> bool', "True if unit is a structure/building.", "unit"),
    CompletionItem("isTree", "isTree", 'u["isTree"] -> bool', "True if entity is a map tree/prop.", "unit"),
    CompletionItem("canAttack", "canAttack", 'u["canAttack"] -> bool', "True if unit can attack targets.", "unit"),
    CompletionItem("attackRange", "attackRange", 'u["attackRange"] -> float', "Maximum weapon range in world pixels.", "unit"),
    CompletionItem("sightRange", "sightRange", 'u["sightRange"] -> float', "Fog-of-war sight radius in world pixels.", "unit"),
    CompletionItem("fogVisible", "fogVisible", 'u["fogVisible"] -> bool', "True if currently visible through player Fog of War.", "unit"),
    CompletionItem("isEnemy", "isEnemy", 'u["isEnemy"] -> bool', "True if unit belongs to an enemy alliance.", "unit"),
    CompletionItem("cooldown", "cooldown", 'u["cooldown"] -> float', "Primary turret (index 0) reload timer remaining.", "unit"),
    CompletionItem("warmup", "warmup", 'u["warmup"] -> float', "Primary turret (index 0) firing warmup/delay.", "unit"),
    CompletionItem("targetScanTimer", "targetScanTimer", 'u["targetScanTimer"] -> float', "Internal auto-target acquisition scan cooldown.", "unit"),
    CompletionItem("stuckTimer", "stuckTimer", 'u["stuckTimer"] -> float', "Internal movement stuck detection timer.", "unit"),
    CompletionItem("turrets", "turrets", 'u["turrets"] -> list[dict]', "Turret angles, reload, and warmup (with include_details=True).", "unit"),
    CompletionItem("factory", "factory", 'u["factory"] -> dict | None', "Factory build queue, activeProgress, and rallyX/Y (with include_details=True).", "unit"),
    CompletionItem("waypoints", "waypoints", 'u["waypoints"] -> list[dict]', "Active unit waypoint queue (with include_details=True).", "unit"),
    CompletionItem("path", "path", 'u["path"] -> dict | None', "Solved A* path ready flag and tile world nodes (with include_details=True).", "unit"),
)

STATE_DICT_KEYS: tuple[CompletionItem, ...] = (
    CompletionItem("tick", "tick", 'state["tick"] -> int', "Current simulation tick.", "state"),
    CompletionItem("igtMs", "igtMs", 'state["igtMs"] -> int', "In-game time in milliseconds.", "state"),
    CompletionItem("playerTeamId", "playerTeamId", 'state["playerTeamId"] -> int', "Local player team ID.", "state"),
    CompletionItem("victory", "victory", 'state["victory"] -> bool', "True when match is won.", "state"),
    CompletionItem("defeat", "defeat", 'state["defeat"] -> bool', "True when match is lost.", "state"),
    CompletionItem("paused", "paused", 'state["paused"] -> bool', "True when simulation is paused.", "state"),
)

CONFIG_KEYS: tuple[CompletionItem, ...] = (
    CompletionItem("baseline_tick", "baseline_tick", '"baseline_tick": int', "Greenzone rewind tick before every trial (default 0).", "config"),
    CompletionItem("eval_tick", "eval_tick", '"eval_tick": int', "Static evaluation tick (0 = Until Victory / Auto-Cutoff).", "config"),
    CompletionItem("auto_cutoff", "auto_cutoff", '"auto_cutoff": bool', "Prune slower trials at best Victory tick found so far (default True).", "config"),
    CompletionItem("max_eval_ticks", "max_eval_ticks", '"max_eval_ticks": int', "Safety tick cap past baseline_tick in Auto-Cutoff mode (default 5000).", "config"),
    CompletionItem("trial_timeout", "trial_timeout", '"trial_timeout": float', "Per-trial wall-clock timeout in seconds (default 30.0).", "config"),
    CompletionItem("strategy", "strategy", '"strategy": str', '"coordinate_descent", "evolutionary", "random", or "grid".', "config"),
    CompletionItem("max_trials", "max_trials", '"max_trials": int', "Trial budget (auto-scales rounds/generations; default 60).", "config"),
    CompletionItem("seed", "seed", '"seed": int', "Deterministic RNG seed (default 42).", "config"),
    CompletionItem("keep_base_commands", "keep_base_commands", '"keep_base_commands": bool', "Merge scripted commands with active timeline (default True).", "config"),
)

_CALLTIP_INDEX: dict[str, tuple[str, tuple[str, ...], str]] = {}


def _build_calltip_index() -> None:
    def _register(prefix: str, items: Sequence[CompletionItem]) -> None:
        for it in items:
            m = re.search(r"\(([^)]*)\)", it.signature)
            if not m:
                continue
            raw_params = m.group(1).strip()
            params = tuple(p.strip() for p in raw_params.split(",") if p.strip()) if raw_params else ()
            key = f"{prefix}{it.label}" if prefix else it.label
            _CALLTIP_INDEX[key] = (it.signature, params, it.doc)

    _register("ctx.", CTX_API)
    _register("m.", METRICS_API)
    _register("metrics.", METRICS_API)
    _register("", OPTIMIZER_GLOBALS)


_build_calltip_index()


# ---------------------------------------------------------------------------
# Pure-Static Autocomplete & Calltip Helpers (zero code execution)
# ---------------------------------------------------------------------------


def get_completions(line_before_cursor: str) -> tuple[str, list[CompletionItem]]:
    """Returns `(replace_prefix, matching_items)` for the text before the cursor."""
    # 1. Attribute access: ctx.<prefix> or m.<prefix>
    m_attr = re.search(r"\b(ctx|m|metrics)\.([A-Za-z_0-9]*)$", line_before_cursor)
    if m_attr:
        obj, pref = m_attr.group(1), m_attr.group(2)
        pool = CTX_API if obj == "ctx" else METRICS_API
        low = pref.lower()
        return pref, [it for it in pool if it.label.lower().startswith(low)]

    # 2. Dict key access: u["<prefix> / unit['<prefix> / state["<prefix>
    m_key = re.search(r"\b(u|unit|tank|state)\s*\[\s*['\"]([A-Za-z_0-9]*)$", line_before_cursor)
    if m_key:
        var, pref = m_key.group(1), m_key.group(2)
        pool = STATE_DICT_KEYS if var == "state" else UNIT_DICT_KEYS
        low = pref.lower()
        return pref, [it for it in pool if it.label.lower().startswith(low)]

    # 3. Bare identifier prefix (Ctrl+Space)
    m_id = re.search(r"\b([A-Za-z_][A-Za-z_0-9]*)$", line_before_cursor)
    pref = m_id.group(1) if m_id else ""
    low = pref.lower()
    base_pool: list[CompletionItem] = [
        CompletionItem("ctx", "ctx.", "ctx: TasScriptContext", "TAS scripting context (live state, units, command builders).", "global"),
        *OPTIMIZER_GLOBALS,
        CompletionItem("math", "math.", "math (stdlib)", "Safe math module (hypot, cos, sin, pi, sqrt...).", "global"),
        CompletionItem("random", "random.", "random (stdlib)", "Safe random module.", "global"),
    ]
    return pref, [it for it in base_pool if it.label.lower().startswith(low)]


def get_calltip(line_before_cursor: str) -> CalltipInfo | None:
    """Finds the innermost unclosed call on the current line and returns its signature & active arg index."""
    depth = 0
    commas = 0
    in_str: str | None = None
    open_idx = -1
    i = len(line_before_cursor) - 1
    while i >= 0:
        ch = line_before_cursor[i]
        if in_str is not None:
            if ch == in_str and (i == 0 or line_before_cursor[i - 1] != "\\"):
                in_str = None
        else:
            if ch in ("'", '"'):
                in_str = ch
            elif ch == ")":
                depth += 1
            elif ch == "(":
                if depth == 0:
                    open_idx = i
                    break
                depth -= 1
            elif ch == "," and depth == 0:
                commas += 1
        i -= 1

    if open_idx < 0:
        return None
    before = line_before_cursor[:open_idx].rstrip()
    m_fn = re.search(r"([A-Za-z_][A-Za-z_0-9]*(?:\.[A-Za-z_][A-Za-z_0-9]*)?)$", before)
    if not m_fn:
        return None
    fn_name = m_fn.group(1)
    entry = _CALLTIP_INDEX.get(fn_name)
    if entry is None:
        return None
    sig, params, doc = entry
    return CalltipInfo(func_name=fn_name, signature=sig, params=params, doc=doc, active_param=commas)


# ---------------------------------------------------------------------------
# Built-In Templates
# ---------------------------------------------------------------------------

SCRIPT_TEMPLATES: dict[str, str] = {
    "Macro: Unit Fan-Out": """# Macro Mode: fans out all mobile player units at current tick + 2
tick = ctx.tick + 2
units = ctx.units(team=ctx.team, mobile_only=True)
print(f"Scheduling fan-out for {len(units)} unit(s) at T{tick}")
for i, u in enumerate(units):
    angle = (2.0 * math.pi * i) / max(1, len(units))
    tx = u["x"] + math.cos(angle) * 140.0
    ty = u["y"] + math.sin(angle) * 140.0
    ctx.attack_move(tick, [u["id"]], tx, ty)
""",
    "Macro: Specific Units (e.g. Tanks 86 & 94)": """# Macro Mode: select specific unit IDs and issue a queued path
# Tip: open the 'Live Units' sidebar on the right to double-click IDs & coordinates!
tick = ctx.tick + 2
tanks = ctx.units(ids=[86, 94])
print(f"Found {len(tanks)} tank(s) at T{tick}")
for u in tanks:
    ctx.attack_move(tick, [u["id"]], u["x"] + 120.0, u["y"] + 80.0)
""",
    "Optimizer: Heavy Tank Route + Kite Tank": """# Optimizer Mode (auto-detected via PARAMS + build):
# Jointly optimizes a Heavy Tank's cross-map dodge waypoints (from T0)
# AND a second tank's lure/kite timing & position to pull enemies away!
#
# Tip: Replace HEAVY_ID, KITE_ID, and GOAL_XY using the Live Units sidebar ->

HEAVY_ID = 86
KITE_ID = 94
GOAL_X, GOAL_Y = 2400.0, 2400.0

CONFIG = {
    "baseline_tick": 0,
    "auto_cutoff": True,       # Stops slower trials at best Victory tick
    "max_eval_ticks": 4500,    # ~72s IGT cap for <1 min runs
    "trial_timeout": 30.0,
    "strategy": "evolutionary",
    "max_trials": 120,
    "seed": 42,
    "keep_base_commands": False,
}

PARAMS = [
    # Heavy tank intermediate dodge waypoints (queued from tick 0 -> goal)
    FloatRange("wp1_x", 600.0, 1400.0, step=100.0),
    FloatRange("wp1_y", 400.0, 1400.0, step=100.0),
    FloatRange("wp2_x", 1400.0, 2200.0, step=100.0),
    FloatRange("wp2_y", 1000.0, 2200.0, step=100.0),
    # Kite tank lure timing & destination
    IntRange("kite_t1", 0, 120, step=15),
    FloatRange("kite_x1", 500.0, 1600.0, step=100.0),
    FloatRange("kite_y1", 500.0, 1600.0, step=100.0),
    IntRange("kite_t2", 120, 400, step=30),
    FloatRange("kite_x2", 300.0, 1400.0, step=100.0),
    FloatRange("kite_y2", 300.0, 1400.0, step=100.0),
]


def build(params, ctx):
    # Heavy tank moves nonstop from tick 0 along wp1 -> wp2 -> goal
    ctx.move_path(
        0,
        [HEAVY_ID],
        [
            (params["wp1_x"], params["wp1_y"]),
            (params["wp2_x"], params["wp2_y"]),
            (GOAL_X, GOAL_Y),
        ],
    )
    # Second tank lures enemies away, then pulls them further off-route
    ctx.move(params["kite_t1"], [KITE_ID], params["kite_x1"], params["kite_y1"])
    ctx.move(params["kite_t2"], [KITE_ID], params["kite_x2"], params["kite_y2"])


def score(m):
    if m.victory:
        return 1_000_000.0 - float(m.igt_ms)
    if m.defeat:
        return -1_000_000.0
    heavy = m.unit_by_id(HEAVY_ID)
    if heavy is None or heavy.get("dead"):
        return -500_000.0
    dist = math.hypot(heavy["x"] - GOAL_X, heavy["y"] - GOAL_Y)
    return -dist + heavy["hp"] * 0.1
""",
    "Optimizer: Skirmish Micro Sweep": """# Optimizer Mode: sweep attack-move timing & destination for selected/mobile units
CONFIG = {
    "baseline_tick": 0,
    "eval_tick": 240,
    "auto_cutoff": False,
    "strategy": "coordinate_descent",
    "max_trials": 40,
    "keep_base_commands": True,
}

UNIT_IDS = [86, 94]
BASE_X, BASE_Y = 800.0, 600.0

PARAMS = [
    IntRange("tick", 2, 40, step=2),
    FloatRange("dx", -120.0, 120.0, step=30.0),
    FloatRange("dy", -120.0, 120.0, step=30.0),
]


def build(params, ctx):
    ctx.attack_move(params["tick"], UNIT_IDS, BASE_X + params["dx"], BASE_Y + params["dy"])


def score(m):
    return (m.player_hp - m.enemy_hp) + (m.player_alive - m.enemy_alive) * 200.0
""",
    "Optimizer: Closed-Loop Reactive Micro": """# Optimizer (Closed-Loop) Mode (auto-detected via PARAMS + def run(params, ctx)):
# Steps live inside each trial, reads live AI/units/credits, and compiles reactive orders!
CONFIG = {
    "baseline_tick": 0,
    "eval_tick": 600,
    "auto_cutoff": False,
    "strategy": "coordinate_descent",
    "max_trials": 30,
    "keep_base_commands": True,
}

PARAMS = [
    IntRange("engage_credits", 300, 900, step=150),
    FloatRange("flank_offset", -160.0, 160.0, step=80.0),
]


def run(params, ctx):
    if ctx.wait_for_credits(params["engage_credits"], max_ticks=360, step_size=15):
        army = ctx.units(team=ctx.team, mobile_only=True)
        ai_teams = ctx.ai()
        tx, ty = 900.0, 900.0
        if ai_teams and ai_teams[0].get("baseZones"):
            bz = ai_teams[0]["baseZones"][0]
            tx = float(bz.get("x", tx)) + params["flank_offset"]
            ty = float(bz.get("y", ty))
        if army:
            ids = [u["id"] for u in army]
            ctx.attack_mode(ctx.tick + 1, ids, "aggressive")
            ctx.attack_move(ctx.tick + 2, ids, tx, ty, replace=True)
            ctx.step(30)


def prune_if(m):
    return m.defeat or m.player_alive == 0


def score(m):
    return (m.player_hp - m.enemy_hp) + (m.player_alive - m.enemy_alive) * 200.0
""",
}

REACTIVE_TEMPLATES: dict[str, str] = {
    "Reactive: Live Build-Order & Counter-Attack (-> .rwtas)": """# Reactive Macro Mode: steps RW live and compiles deterministic .rwtas commands!
# Uses ctx.wait_for_credits, ctx.wait_for_spawn, ctx.ai, ctx.guard, and replace=True.
print(f"Starting reactive compile at T{ctx.tick} for team {ctx.team}")
if ctx.wait_for_credits(500, max_ticks=1200, step_size=15):
    factories = ctx.units(team=ctx.team, unit_type="landFactory")
    if factories:
        fid = factories[0]["id"]
        ctx.queue_action(ctx.tick + 1, [fid], "heavyTank")
        tanks = ctx.wait_for_spawn("heavyTank", max_ticks=900, step_size=15)
        if tanks:
            ids = [u["id"] for u in tanks]
            ctx.attack_mode(ctx.tick + 1, ids, "aggressive")
            ai_teams = ctx.ai()
            zones = ai_teams[0].get("baseZones") or [] if ai_teams else []
            if zones:
                ctx.attack_move(ctx.tick + 2, ids, zones[0]["x"], zones[0]["y"], replace=True)
            ctx.step(10)
""",
}

ALL_SCRIPT_TEMPLATES: dict[str, str] = {**SCRIPT_TEMPLATES, **REACTIVE_TEMPLATES}


# ---------------------------------------------------------------------------
# Tkinter Script IDE Widget
# ---------------------------------------------------------------------------

_PY_KEYWORDS = "|".join(re.escape(k) for k in keyword.kwlist)
_RE_KEYWORD = re.compile(rf"\b(?:{_PY_KEYWORDS})\b")
_RE_SPECIAL = re.compile(
    r"\b(?:ctx|PARAMS|CONFIG|build|run|prune_if|score|IntRange|FloatRange|Choice|"
    r"obj_victory_igt|obj_combat_advantage|obj_damage_dealt|obj_economy|obj_move_closer|obj_ai_weakness)\b"
)
_RE_NUMBER = re.compile(r"\b\d+(?:\.\d+)?\b")
_RE_STRING = re.compile(r"(?:\"\"\"[\s\S]*?\"\"\"|'''[\s\S]*?'''|\"(?:\\.|[^\"\\])*\"|'(?:\\.|[^'\\])*')")
_RE_COMMENT = re.compile(r"#[^\n]*")


class TasScriptIdeFrame(ttk.Frame):
    """Full-featured, sandboxed Python Scripting & Optimizer IDE tab."""

    def __init__(
        self,
        parent: tk.Misc,
        on_run_macro: Callable[[str], None],
        on_run_optimizer: Callable[[str], None],
        on_stop_optimizer: Callable[[], None],
        on_apply_best: Callable[[], None],
        get_live_units: Callable[[], list[dict[str, Any]]],
        *,
        on_run_reactive: Callable[[str], None] | None = None,
        on_save_best_branch: Callable[[], None] | None = None,
        get_initial_script_dir: Callable[[], str] | None = None,
        on_script_dir_used: Callable[[str], None] | None = None,
    ) -> None:
        super().__init__(parent, padding=6)
        self._on_run_macro = on_run_macro
        self._on_run_reactive = on_run_reactive
        self._on_run_optimizer = on_run_optimizer
        self._on_stop_optimizer = on_stop_optimizer
        self._on_apply_best = on_apply_best
        self._on_save_best_branch = on_save_best_branch
        self._get_live_units = get_live_units
        self._get_initial_script_dir = get_initial_script_dir
        self._on_script_dir_used = on_script_dir_used

        self._current_path: Path | None = None
        self._dirty: bool = False
        self._detected_mode: str = "macro"
        self._sidebar_visible: bool = True
        self._highlight_job: str | None = None
        self._validate_job: str | None = None
        self._ac_popup: tk.Toplevel | None = None
        self._ac_listbox: tk.Listbox | None = None
        self._ac_doc_var = tk.StringVar(self, value="")
        self._ac_items: list[CompletionItem] = []
        self._ac_prefix: str = ""
        self._cached_live_units: list[dict[str, Any]] = []

        self.var_file_badge = tk.StringVar(self, value="untitled.py")
        self.var_mode_badge = tk.StringVar(self, value="[Macro]")
        self.var_safety = tk.StringVar(self, value="✓ Sandbox ready")
        self.var_calltip = tk.StringVar(self, value="Tip: type `ctx.` or press Ctrl+Space for autocomplete")
        self.var_template = tk.StringVar(self, value="Templates...")
        self.var_workers = tk.StringVar(self, value="1")
        self.var_api_filter = tk.StringVar(self, value="")
        self.var_unit_filter = tk.StringVar(self, value="")

        self._build_ui()
        self.set_source(SCRIPT_TEMPLATES["Macro: Unit Fan-Out"], mark_clean=True)

    # ------------------------------------------------------------------
    # UI Construction
    # ------------------------------------------------------------------

    def _build_ui(self) -> None:
        # Row 1: Execution & Parallel Controls Toolbar
        bar = ttk.Frame(self)
        bar.pack(fill="x", pady=(0, 3))

        self.btn_run = ttk.Button(bar, text="▶ Run Macro", style="Accent.TButton", command=self._handle_run)
        self.btn_run.pack(side="left", padx=(0, 3))
        self.btn_stop = ttk.Button(bar, text="■ Stop", command=self._on_stop_optimizer, state="disabled")
        self.btn_stop.pack(side="left", padx=2)
        self.btn_apply_best = ttk.Button(bar, text="Apply Best", command=self._on_apply_best, state="disabled")
        self.btn_apply_best.pack(side="left", padx=2)
        self.btn_save_best_branch = ttk.Button(
            bar,
            text="Save Best as Branch",
            command=self._handle_save_best_branch,
            state="disabled",
        )
        self.btn_save_best_branch.pack(side="left", padx=2)

        ttk.Separator(bar, orient="vertical").pack(side="left", fill="y", padx=6)
        ttk.Label(bar, text="Workers:").pack(side="left")
        self.cb_workers = ttk.Combobox(
            bar,
            textvariable=self.var_workers,
            values=("1", "2", "4", "6", "8"),
            state="readonly",
            width=3,
        )
        self.cb_workers.pack(side="left", padx=(3, 4))

        ttk.Button(bar, text="Clear Out", command=self.clear_output).pack(side="right", padx=(4, 0))
        self.btn_sidebar = ttk.Button(bar, text="Hide Sidebar", command=self._toggle_sidebar)
        self.btn_sidebar.pack(side="right", padx=2)

        # Row 2: File Operations, Templates & Mode/Safety Status
        bar2 = ttk.Frame(self)
        bar2.pack(fill="x", pady=(0, 4))

        ttk.Button(bar2, text="Load .py...", command=self._load_file).pack(side="left", padx=(0, 2))
        ttk.Button(bar2, text="Save", command=self._save_file).pack(side="left", padx=2)
        ttk.Button(bar2, text="Save As...", command=self._save_file_as).pack(side="left", padx=2)

        ttk.Separator(bar2, orient="vertical").pack(side="left", fill="y", padx=6)

        tpl_box = ttk.Combobox(
            bar2,
            textvariable=self.var_template,
            values=list(ALL_SCRIPT_TEMPLATES.keys()),
            state="readonly",
            width=36,
        )
        tpl_box.pack(side="left", padx=(2, 8))
        tpl_box.bind("<<ComboboxSelected>>", self._on_template_selected)

        ttk.Label(bar2, textvariable=self.var_file_badge, font=("Consolas", 9, "bold"), foreground="#88c0d0").pack(side="left")
        self.lbl_mode = ttk.Label(bar2, textvariable=self.var_mode_badge, font=("Consolas", 9, "bold"), foreground="#a3be8c")
        self.lbl_mode.pack(side="left", padx=(8, 10))
        self.lbl_safety = ttk.Label(bar2, textvariable=self.var_safety, font=("Consolas", 9), foreground="#a3be8c")
        self.lbl_safety.pack(side="left", fill="x", expand=True)

        # Main Vertical Split: (Editor + Sidebar) over Output Console
        v_pane = ttk.Panedwindow(self, orient="vertical")
        v_pane.pack(fill="both", expand=True)

        self.h_pane = ttk.Panedwindow(v_pane, orient="horizontal")
        v_pane.add(self.h_pane, weight=4)

        # Left: Editor + Line Gutter + Calltip Bar
        ed_container = ttk.Frame(self.h_pane)
        self.h_pane.add(ed_container, weight=3)

        ed_row = ttk.Frame(ed_container)
        ed_row.pack(fill="both", expand=True)

        self.line_gutter = tk.Text(
            ed_row,
            width=4,
            padx=4,
            pady=4,
            takefocus=0,
            border=0,
            bg="#11151c",
            fg="#5c6773",
            font=("Consolas", 10),
            state="disabled",
            wrap="none",
        )
        self.line_gutter.pack(side="left", fill="y")

        self.editor = tk.Text(
            ed_row,
            bg="#141820",
            fg="#eceff4",
            insertbackground="#88c0d0",
            selectbackground="#3b4252",
            font=("Consolas", 10),
            undo=True,
            maxundo=-1,
            wrap="none",
            padx=6,
            pady=4,
            relief="flat",
        )
        ed_y = ttk.Scrollbar(ed_row, orient="vertical", command=self._on_editor_yscroll)
        ed_x = ttk.Scrollbar(ed_container, orient="horizontal", command=self.editor.xview)
        self.editor.configure(yscrollcommand=self._sync_gutter_scroll(ed_y), xscrollcommand=ed_x.set)
        self.editor.pack(side="left", fill="both", expand=True)
        ed_y.pack(side="right", fill="y")
        ed_x.pack(fill="x")

        # Syntax highlight tags
        self.editor.tag_configure("kw", foreground="#81a1c1", font=("Consolas", 10, "bold"))
        self.editor.tag_configure("special", foreground="#88c0d0", font=("Consolas", 10, "bold"))
        self.editor.tag_configure("num", foreground="#b48ead")
        self.editor.tag_configure("str", foreground="#a3be8c")
        self.editor.tag_configure("cmt", foreground="#616e88", font=("Consolas", 10, "italic"))

        # Inline Parameter Calltip bar
        calltip_bar = tk.Frame(ed_container, bg="#191e27", padx=6, pady=3)
        calltip_bar.pack(fill="x", pady=(2, 0))
        self.lbl_calltip = tk.Label(
            calltip_bar,
            textvariable=self.var_calltip,
            bg="#191e27",
            fg="#ebcb8b",
            font=("Consolas", 9),
            anchor="w",
            justify="left",
        )
        self.lbl_calltip.pack(fill="x")

        # Right: Collapsible Live Inspector & API Reference Sidebar
        self.sidebar = ttk.Notebook(self.h_pane, width=320)
        self.h_pane.add(self.sidebar, weight=1)
        self._build_live_units_sidebar()
        self._build_api_sidebar()

        # Bottom: Output Console
        out_frm = ttk.LabelFrame(v_pane, text="Script / Optimizer Output", padding=4)
        v_pane.add(out_frm, weight=1)
        self.output = tk.Text(
            out_frm,
            bg="#10141b",
            fg="#a3be8c",
            font=("Consolas", 9),
            height=8,
            relief="flat",
            wrap="word",
        )
        out_sb = ttk.Scrollbar(out_frm, orient="vertical", command=self.output.yview)
        self.output.configure(yscrollcommand=out_sb.set)
        self.output.pack(side="left", fill="both", expand=True)
        out_sb.pack(side="right", fill="y")

        # Key bindings
        self.editor.bind("<KeyRelease>", self._on_key_release)
        self.editor.bind("<ButtonRelease-1>", self._on_cursor_moved)
        self.editor.bind("<Tab>", self._on_tab)
        self.editor.bind("<Shift-Tab>", self._on_shift_tab)
        self.editor.bind("<Return>", self._on_return)
        self.editor.bind("<Control-space>", self._on_ctrl_space)
        self.editor.bind("<Control-s>", self._on_ctrl_s)
        self.editor.bind("<Control-S>", self._on_ctrl_s)
        self.editor.bind("<Control-slash>", self._on_toggle_comment)
        self.editor.bind("<Escape>", self._on_escape)
        self.editor.bind("<Up>", self._on_ac_nav(-1))
        self.editor.bind("<Down>", self._on_ac_nav(1))
        self.editor.bind("<FocusOut>", lambda _e: self.after(120, self._hide_autocomplete_if_unfocused))

    def _build_live_units_sidebar(self) -> None:
        tab = ttk.Frame(self.sidebar, padding=4)
        self.sidebar.add(tab, text="Live Units")

        top = ttk.Frame(tab)
        top.pack(fill="x", pady=(0, 4))
        ttk.Button(top, text="Refresh", command=self.refresh_live_units).pack(side="left")
        ttk.Label(top, text="Filter:").pack(side="left", padx=(6, 2))
        ent = ttk.Entry(top, textvariable=self.var_unit_filter)
        ent.pack(side="left", fill="x", expand=True)
        self.var_unit_filter.trace_add("write", lambda *_: self._render_live_units())

        cols = ("id", "type", "team", "xy", "hp")
        self.unit_tree = ttk.Treeview(tab, columns=cols, show="headings", selectmode="browse")
        for c, title, w in (("id", "ID", 46), ("type", "Type", 96), ("team", "T", 26), ("xy", "X, Y", 92), ("hp", "HP", 46)):
            self.unit_tree.heading(c, text=title)
            self.unit_tree.column(c, width=w, anchor="w")
        sb = ttk.Scrollbar(tab, orient="vertical", command=self.unit_tree.yview)
        self.unit_tree.configure(yscrollcommand=sb.set)
        self.unit_tree.pack(side="left", fill="both", expand=True)
        sb.pack(side="right", fill="y")
        self.unit_tree.bind("<Double-1>", lambda _e: self._insert_selected_unit("id"))

        btns = ttk.Frame(tab)
        btns.pack(fill="x", pady=(4, 0))
        ttk.Button(btns, text="Insert ID", command=lambda: self._insert_selected_unit("id")).pack(side="left", padx=(0, 2))
        ttk.Button(btns, text="Insert (X, Y)", command=lambda: self._insert_selected_unit("xy")).pack(side="left", padx=2)
        ttk.Button(btns, text="Insert ctx.unit()", command=lambda: self._insert_selected_unit("call")).pack(side="left", padx=2)

    def _build_api_sidebar(self) -> None:
        tab = ttk.Frame(self.sidebar, padding=4)
        self.sidebar.add(tab, text="API Ref")

        top = ttk.Frame(tab)
        top.pack(fill="x", pady=(0, 4))
        ttk.Label(top, text="Search:").pack(side="left", padx=(0, 4))
        ent = ttk.Entry(top, textvariable=self.var_api_filter)
        ent.pack(side="left", fill="x", expand=True)
        self.var_api_filter.trace_add("write", lambda *_: self._render_api_ref())

        cols = ("sig", "doc")
        self.api_tree = ttk.Treeview(tab, columns=cols, show="headings", selectmode="browse")
        self.api_tree.heading("sig", text="API / Key (double-click to insert)")
        self.api_tree.heading("doc", text="Description")
        self.api_tree.column("sig", width=165, anchor="w")
        self.api_tree.column("doc", width=155, anchor="w")
        sb = ttk.Scrollbar(tab, orient="vertical", command=self.api_tree.yview)
        self.api_tree.configure(yscrollcommand=sb.set)
        self.api_tree.pack(side="left", fill="both", expand=True)
        sb.pack(side="right", fill="y")
        self.api_tree.bind("<Double-1>", self._on_api_double_click)
        self._api_rows: dict[str, CompletionItem] = {}
        self._render_api_ref()

    # ------------------------------------------------------------------
    # Public Control Methods
    # ------------------------------------------------------------------

    def get_source(self) -> str:
        return self.editor.get("1.0", "end-1c")

    def set_source(self, text: str, path: Path | None = None, mark_clean: bool = False) -> None:
        self.editor.delete("1.0", "end")
        self.editor.insert("1.0", text)
        if path is not None:
            self._current_path = path
        self._dirty = not mark_clean
        self._update_file_badge()
        self._update_line_numbers()
        self._apply_syntax_highlighting()
        self._run_static_validation()

    def append_output(self, text: str, is_error: bool = False) -> None:
        self.output.insert("end", text)
        self.output.see("end")
        self.output.configure(fg="#bf616a" if is_error else "#a3be8c")

    def clear_output(self) -> None:
        self.output.delete("1.0", "end")
        self.output.configure(fg="#a3be8c")

    def set_running(self, running: bool, is_optimizer: bool = False) -> None:
        _ = is_optimizer
        self.btn_run.configure(state="disabled" if running else "normal")
        self.btn_stop.configure(state="normal" if running else "disabled")

    def set_apply_best_enabled(self, enabled: bool) -> None:
        state = "normal" if enabled else "disabled"
        self.btn_apply_best.configure(state=state)
        self.btn_save_best_branch.configure(state=state)

    def get_worker_count(self) -> int:
        try:
            return max(1, min(8, int(self.var_workers.get().strip() or "1")))
        except ValueError:
            return 1

    def _handle_save_best_branch(self) -> None:
        if self._on_save_best_branch is not None:
            self._on_save_best_branch()

    def insert_text_at_cursor(self, text: str) -> None:
        """Inserts text (e.g. world coordinates from Tactical Minimap) at the editor cursor."""
        self.editor.insert(tk.INSERT, text)
        self._schedule_refresh()

    def refresh_live_units(self) -> None:
        try:
            self._cached_live_units = list(self._get_live_units() or [])
        except Exception:
            self._cached_live_units = []
        self._render_live_units()

    # ------------------------------------------------------------------
    # Sidebar Helpers
    # ------------------------------------------------------------------

    def _toggle_sidebar(self) -> None:
        if self._sidebar_visible:
            self.h_pane.forget(self.sidebar)
            self._sidebar_visible = False
            self.btn_sidebar.configure(text="Show Sidebar")
        else:
            self.h_pane.add(self.sidebar, weight=1)
            self._sidebar_visible = True
            self.btn_sidebar.configure(text="Hide Sidebar")

    def _render_live_units(self) -> None:
        self.unit_tree.delete(*self.unit_tree.get_children())
        needle = self.var_unit_filter.get().strip().lower()
        for u in self._cached_live_units:
            if u.get("dead"):
                continue
            uid = int(u.get("id", -1))
            utype = str(u.get("type", ""))
            team = int(u.get("team", -1))
            x = float(u.get("x", 0.0))
            y = float(u.get("y", 0.0))
            hp = float(u.get("hp", 0.0))
            if needle and needle not in str(uid) and needle not in utype.lower() and needle != f"t{team}":
                continue
            self.unit_tree.insert(
                "",
                "end",
                iid=str(uid),
                values=(uid, utype, team, f"{x:.0f}, {y:.0f}", f"{hp:.0f}"),
            )

    def _insert_selected_unit(self, mode: str) -> None:
        sel = self.unit_tree.selection()
        if not sel:
            return
        uid = int(sel[0])
        unit = next((u for u in self._cached_live_units if int(u.get("id", -1)) == uid), None)
        if unit is None:
            return
        if mode == "id":
            snippet = str(uid)
        elif mode == "xy":
            snippet = f"{float(unit.get('x', 0.0)):.1f}, {float(unit.get('y', 0.0)):.1f}"
        else:
            snippet = f"ctx.unit({uid})"
        self.editor.insert("insert", snippet)
        self.editor.focus_set()
        self._mark_dirty()

    def _render_api_ref(self) -> None:
        self.api_tree.delete(*self.api_tree.get_children())
        self._api_rows.clear()
        needle = self.var_api_filter.get().strip().lower()
        all_items: list[tuple[str, CompletionItem]] = []
        for it in CTX_API:
            all_items.append((f"ctx.{it.label}", it))
        for it in OPTIMIZER_GLOBALS:
            all_items.append((it.label, it))
        for it in METRICS_API:
            all_items.append((f"m.{it.label}", it))
        for it in UNIT_DICT_KEYS:
            all_items.append((f'u["{it.label}"]', it))
        for it in CONFIG_KEYS:
            all_items.append((f'"{it.label}"', it))

        for idx, (display, it) in enumerate(all_items):
            if needle and needle not in display.lower() and needle not in it.doc.lower() and needle not in it.signature.lower():
                continue
            iid = f"api_{idx}"
            self._api_rows[iid] = it
            self.api_tree.insert("", "end", iid=iid, values=(display, it.doc))

    def _on_api_double_click(self, _event: tk.Event) -> None:
        sel = self.api_tree.selection()
        if not sel:
            return
        it = self._api_rows.get(sel[0])
        if it is None:
            return
        if it.category == "ctx":
            snippet = f"ctx.{it.insert_text}"
        elif it.category == "metrics":
            snippet = f"m.{it.insert_text}"
        elif it.category == "unit":
            snippet = f'u["{it.label}"]'
        elif it.category == "config":
            snippet = f'"{it.label}": '
        else:
            snippet = it.insert_text
        self.editor.insert("insert", snippet)
        self.editor.focus_set()
        self._mark_dirty()
        self._update_calltip()

    # ------------------------------------------------------------------
    # File Operations & Templates
    # ------------------------------------------------------------------

    def _update_file_badge(self) -> None:
        name = self._current_path.name if self._current_path is not None else "untitled.py"
        star = " *" if self._dirty else ""
        self.var_file_badge.set(f"{name}{star}")

    def _mark_dirty(self) -> None:
        if not self._dirty:
            self._dirty = True
            self._update_file_badge()
        self._schedule_refresh()

    def _on_template_selected(self, _event: tk.Event) -> None:
        key = self.var_template.get()
        src = ALL_SCRIPT_TEMPLATES.get(key)
        if src is not None:
            self.set_source(src, path=None, mark_clean=False)
            self.var_template.set("Templates...")

    def _resolve_initial_script_dir(self) -> str | None:
        if self._current_path is not None and self._current_path.parent.is_dir():
            return str(self._current_path.parent)
        if self._get_initial_script_dir is not None:
            cand = str(self._get_initial_script_dir() or "").strip()
            if cand and Path(cand).is_dir():
                return cand
        return None

    def _remember_script_dir(self, file_path: Path) -> None:
        if self._on_script_dir_used is not None:
            parent = str(file_path.resolve().parent)
            if parent:
                self._on_script_dir_used(parent)

    def _load_file(self) -> None:
        path = filedialog.askopenfilename(
            title="Open TAS Python Script",
            initialdir=self._resolve_initial_script_dir(),
            filetypes=[("Python Scripts", "*.py"), ("All Files", "*.*")],
        )
        if not path:
            return
        try:
            p = Path(path)
            content = p.read_text(encoding="utf-8")
            self.set_source(content, path=p, mark_clean=True)
            self._remember_script_dir(p)
        except Exception as exc:
            messagebox.showerror("Load Failed", str(exc), parent=self)

    def _save_file(self) -> None:
        if self._current_path is None:
            self._save_file_as()
            return
        try:
            self._current_path.write_text(self.get_source(), encoding="utf-8")
            self._dirty = False
            self._update_file_badge()
            self._remember_script_dir(self._current_path)
        except Exception as exc:
            messagebox.showerror("Save Failed", str(exc), parent=self)

    def _save_file_as(self) -> None:
        path = filedialog.asksaveasfilename(
            title="Save TAS Python Script",
            initialdir=self._resolve_initial_script_dir(),
            defaultextension=".py",
            filetypes=[("Python Scripts", "*.py"), ("All Files", "*.*")],
        )
        if not path:
            return
        self._current_path = Path(path)
        self._save_file()

    # ------------------------------------------------------------------
    # Execution Dispatch (with Static Safety Check First)
    # ------------------------------------------------------------------

    def _handle_run(self) -> None:
        src = self.get_source()
        try:
            validate_script_source(src)
        except (ScriptSecurityError, SyntaxError) as exc:
            self.clear_output()
            self.append_output(f"[BLOCKED BEFORE EXECUTION]\n{exc}\n", is_error=True)
            self._run_static_validation()
            return

        mode = detect_script_mode(src)
        self._detected_mode = mode
        if mode == "optimizer":
            self._on_run_optimizer(src)
        elif mode == "reactive" and self._on_run_reactive is not None:
            self._on_run_reactive(src)
        else:
            self._on_run_macro(src)

    # ------------------------------------------------------------------
    # Static Validation, Syntax Highlighting & Line Numbers
    # ------------------------------------------------------------------

    def _schedule_refresh(self) -> None:
        if self._highlight_job is not None:
            self.after_cancel(self._highlight_job)
        self._highlight_job = self.after(120, self._refresh_editor_visuals)
        if self._validate_job is not None:
            self.after_cancel(self._validate_job)
        self._validate_job = self.after(280, self._run_static_validation)

    def _refresh_editor_visuals(self) -> None:
        self._highlight_job = None
        self._update_line_numbers()
        self._apply_syntax_highlighting()

    def _run_static_validation(self) -> None:
        self._validate_job = None
        src = self.get_source()
        mode = detect_script_mode(src)
        self._detected_mode = mode
        if mode == "optimizer":
            if is_reactive_optimizer_script(src):
                self.var_mode_badge.set("[Optimizer (Closed-Loop)]")
                self.lbl_mode.configure(foreground="#d08770")
                self.btn_run.configure(text="▶ Run Closed-Loop Optimizer")
            else:
                self.var_mode_badge.set("[Optimizer]")
                self.lbl_mode.configure(foreground="#ebcb8b")
                self.btn_run.configure(text="▶ Run Optimizer")
        elif mode == "reactive":
            self.var_mode_badge.set("[Reactive Macro]")
            self.lbl_mode.configure(foreground="#88c0d0")
            self.btn_run.configure(text="▶ Compile Reactive -> .rwtas")
        else:
            self.var_mode_badge.set("[Macro]")
            self.lbl_mode.configure(foreground="#a3be8c")
            self.btn_run.configure(text="▶ Run Macro")

        if not src.strip():
            self.var_safety.set("✓ Sandbox ready")
            self.lbl_safety.configure(foreground="#a3be8c")
            return

        try:
            validate_script_source(src)
            self.var_safety.set("✓ Sandbox safe (no unsafe imports, file, network, or OS calls)")
            self.lbl_safety.configure(foreground="#a3be8c")
        except ScriptSecurityError as exc:
            self.var_safety.set(f"⛔ BLOCKED: {exc}")
            self.lbl_safety.configure(foreground="#bf616a")
        except SyntaxError as exc:
            line_info = f"Line {exc.lineno}: " if exc.lineno else ""
            self.var_safety.set(f"⚠ Syntax: {line_info}{exc.msg}")
            self.lbl_safety.configure(foreground="#ebcb8b")

    def _update_line_numbers(self) -> None:
        lines = int(self.editor.index("end-1c").split(".")[0])
        nums = "\n".join(str(i) for i in range(1, lines + 1))
        self.line_gutter.configure(state="normal")
        self.line_gutter.delete("1.0", "end")
        self.line_gutter.insert("1.0", nums)
        self.line_gutter.configure(state="disabled")
        self.line_gutter.yview_moveto(self.editor.yview()[0])

    def _on_editor_yscroll(self, *args: Any) -> None:
        self.editor.yview(*args)
        self.line_gutter.yview(*args)

    def _sync_gutter_scroll(self, sb: ttk.Scrollbar) -> Callable[[float | str, float | str], None]:
        def _cb(first: float | str, last: float | str) -> None:
            sb.set(first, last)
            self.line_gutter.yview_moveto(float(first))

        return _cb

    def _apply_syntax_highlighting(self) -> None:
        text = self.get_source()
        for tag in ("kw", "special", "num", "str", "cmt"):
            self.editor.tag_remove(tag, "1.0", "end")
        if not text:
            return
        for tag, pattern in (
            ("kw", _RE_KEYWORD),
            ("special", _RE_SPECIAL),
            ("num", _RE_NUMBER),
            ("str", _RE_STRING),
            ("cmt", _RE_COMMENT),
        ):
            for m in pattern.finditer(text):
                self.editor.tag_add(tag, f"1.0+{m.start()}c", f"1.0+{m.end()}c")

    # ------------------------------------------------------------------
    # Editor Key Handlers, Autocomplete Popup & Inline Calltip
    # ------------------------------------------------------------------

    def _line_before_cursor(self) -> str:
        return self.editor.get("insert linestart", "insert")

    def _on_cursor_moved(self, _event: tk.Event) -> None:
        self._hide_autocomplete()
        self._update_calltip()

    def _on_key_release(self, event: tk.Event) -> None:
        if event.keysym in ("Up", "Down", "Left", "Right", "Return", "Tab", "Escape", "Shift_L", "Shift_R", "Control_L", "Control_R"):
            if event.keysym in ("Left", "Right"):
                self._update_calltip()
            return
        self._mark_dirty()
        self._update_calltip()

        line = self._line_before_cursor()
        if (
            re.search(r"\b(ctx|m|metrics)\.[A-Za-z_0-9]*$", line)
            or re.search(r"\b(u|unit|tank|state)\s*\[\s*['\"][A-Za-z_0-9]*$", line)
            or self._ac_popup is not None
        ):
            self._show_autocomplete(explicit=False)

    def _on_ctrl_space(self, _event: tk.Event) -> str:
        self._show_autocomplete(explicit=True)
        return "break"

    def _on_tab(self, _event: tk.Event) -> str:
        if self._ac_popup is not None and self._ac_items:
            self._accept_autocomplete()
            return "break"
        self.editor.insert("insert", "    ")
        self._mark_dirty()
        return "break"

    def _on_shift_tab(self, _event: tk.Event) -> str:
        line_start = self.editor.index("insert linestart")
        head = self.editor.get(line_start, f"{line_start}+4c")
        if head.startswith("    "):
            self.editor.delete(line_start, f"{line_start}+4c")
            self._mark_dirty()
        elif head.startswith("\t"):
            self.editor.delete(line_start, f"{line_start}+1c")
            self._mark_dirty()
        return "break"

    def _on_ctrl_s(self, _event: tk.Event) -> str:
        self._save_file()
        return "break"

    def _on_return(self, _event: tk.Event) -> str:
        if self._ac_popup is not None and self._ac_items:
            self._accept_autocomplete()
            return "break"
        line = self._line_before_cursor()
        match = re.match(r"^[ \t]*", line)
        indent = match.group(0) if match is not None else ""
        if line.rstrip().endswith(":"):
            indent += "    "
        self.editor.insert("insert", "\n" + indent)
        self.editor.see("insert")
        self._mark_dirty()
        return "break"

    def _on_toggle_comment(self, _event: tk.Event) -> str:
        line_start = self.editor.index("insert linestart")
        line_text = self.editor.get(line_start, "insert lineend")
        stripped = line_text.lstrip()
        lead = len(line_text) - len(stripped)
        if stripped.startswith("# "):
            self.editor.delete(f"{line_start}+{lead}c", f"{line_start}+{lead + 2}c")
        elif stripped.startswith("#"):
            self.editor.delete(f"{line_start}+{lead}c", f"{line_start}+{lead + 1}c")
        else:
            self.editor.insert(f"{line_start}+{lead}c", "# ")
        self._mark_dirty()
        return "break"

    def _on_escape(self, _event: tk.Event) -> str:
        if self._ac_popup is not None:
            self._hide_autocomplete()
            return "break"
        return ""

    def _on_ac_nav(self, delta: int) -> Callable[[tk.Event], str]:
        def _handler(_event: tk.Event) -> str:
            if self._ac_popup is None or self._ac_listbox is None or not self._ac_items:
                return ""
            sel = self._ac_listbox.curselection()
            idx = sel[0] if sel else 0
            nxt = max(0, min(len(self._ac_items) - 1, idx + delta))
            self._ac_listbox.selection_clear(0, "end")
            self._ac_listbox.selection_set(nxt)
            self._ac_listbox.see(nxt)
            self._update_ac_doc(nxt)
            return "break"

        return _handler

    def _update_calltip(self) -> None:
        tip = get_calltip(self._line_before_cursor())
        if tip is None:
            self.var_calltip.set("Tip: type `ctx.`, `m.`, `u[\"`, or press Ctrl+Space for autocomplete")
            return
        if tip.params:
            formatted = []
            for idx, p in enumerate(tip.params):
                formatted.append(f"▶{p}◀" if idx == tip.active_param else p)
            sig = f"{tip.func_name}({', '.join(formatted)})"
        else:
            sig = tip.signature
        self.var_calltip.set(f"{sig}   —   {tip.doc}")

    def _show_autocomplete(self, explicit: bool = False) -> None:
        line = self._line_before_cursor()
        prefix, items = get_completions(line)
        if not items or (not explicit and len(items) == 1 and items[0].label == prefix):
            self._hide_autocomplete()
            return

        self._ac_prefix = prefix
        self._ac_items = items

        bbox = self.editor.bbox("insert")
        if bbox is None:
            self._hide_autocomplete()
            return
        bx, by, _bw, bh = bbox
        screen_x = self.editor.winfo_rootx() + bx
        screen_y = self.editor.winfo_rooty() + by + bh + 2

        if self._ac_popup is None:
            pop = tk.Toplevel(self)
            pop.wm_overrideredirect(True)
            pop.configure(bg="#2e3440", padx=1, pady=1)
            lb = tk.Listbox(
                pop,
                bg="#1d222b",
                fg="#eceff4",
                selectbackground="#4c566a",
                selectforeground="#88c0d0",
                font=("Consolas", 9),
                height=min(8, len(items)),
                width=42,
                border=0,
                highlightthickness=0,
                activestyle="none",
            )
            lb.pack(fill="both", expand=True)
            lb.bind("<Double-1>", lambda _e: self._accept_autocomplete())
            lb.bind("<<ListboxSelect>>", self._on_ac_select)
            doc_lbl = tk.Label(
                pop,
                textvariable=self._ac_doc_var,
                bg="#141820",
                fg="#ebcb8b",
                font=("Consolas", 8),
                anchor="w",
                justify="left",
                wraplength=310,
                padx=4,
                pady=3,
            )
            doc_lbl.pack(fill="x")
            self._ac_popup = pop
            self._ac_listbox = lb

        assert self._ac_listbox is not None
        self._ac_listbox.delete(0, "end")
        for it in items:
            self._ac_listbox.insert("end", f"{it.label:<18}  {it.signature}")
        self._ac_listbox.configure(height=min(8, len(items)))
        self._ac_listbox.selection_set(0)
        self._update_ac_doc(0)
        self._ac_popup.wm_geometry(f"+{screen_x}+{screen_y}")
        self._ac_popup.lift()

    def _on_ac_select(self, _event: tk.Event) -> None:
        if self._ac_listbox is None:
            return
        sel = self._ac_listbox.curselection()
        if sel:
            self._update_ac_doc(sel[0])

    def _update_ac_doc(self, idx: int) -> None:
        if 0 <= idx < len(self._ac_items):
            it = self._ac_items[idx]
            self._ac_doc_var.set(f"{it.signature}\n{it.doc}")

    def _accept_autocomplete(self) -> None:
        if self._ac_listbox is None or not self._ac_items:
            self._hide_autocomplete()
            return
        sel = self._ac_listbox.curselection()
        idx = sel[0] if sel else 0
        if not (0 <= idx < len(self._ac_items)):
            self._hide_autocomplete()
            return
        chosen = self._ac_items[idx]
        if self._ac_prefix:
            self.editor.delete(f"insert-{len(self._ac_prefix)}c", "insert")
        self.editor.insert("insert", chosen.insert_text)
        self._hide_autocomplete()
        self._mark_dirty()
        self._update_calltip()

    def _hide_autocomplete(self) -> None:
        if self._ac_popup is not None:
            try:
                self._ac_popup.destroy()
            except Exception:
                pass
            self._ac_popup = None
            self._ac_listbox = None
            self._ac_items = []
            self._ac_prefix = ""

    def _hide_autocomplete_if_unfocused(self) -> None:
        if self._ac_popup is None:
            return
        try:
            focus_w = self.focus_get()
            if focus_w not in (self.editor, self._ac_listbox):
                self._hide_autocomplete()
        except Exception:
            self._hide_autocomplete()
