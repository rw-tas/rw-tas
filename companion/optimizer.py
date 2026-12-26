"""Automated Micro/Macro Optimization & Search Harness for RW-TAS (Phase 9).

Sweeps timing, coordinate, target, or custom scripted command variations from a
deterministic baseline savestate/Greenzone tick using the live WebSocket IPC
server (`RwTasClient`), evaluates each candidate at `eval_tick` via live Memory
Watch telemetry, and selects the highest-scoring sequence.

Zero third-party dependencies — pure Python 3.14 standard library.
"""

from __future__ import annotations

import argparse
import contextlib
import copy
import itertools
import json
import math
import random
import threading
import time
from collections.abc import Callable, Iterator, Sequence
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Protocol

from .logging_setup import get_companion_logger
from .rwtas_client import RwTasClient
from .rwtas_format import RwtasMovie, load_rwtas_file, save_rwtas_file
from .scripting import TasScriptContext, _ReactiveTrialStop

_LOG = get_companion_logger("optimizer")

# ---------------------------------------------------------------------------
# Parameter Space Specifications
# ---------------------------------------------------------------------------


@dataclass(frozen=True)
class IntRange:
    """Discrete integer range [low, high] inclusive with step >= 1."""

    name: str
    low: int
    high: int
    step: int = 1

    def __post_init__(self) -> None:
        if self.step < 1:
            raise ValueError(f"IntRange '{self.name}' step must be >= 1")
        if self.high < self.low:
            raise ValueError(f"IntRange '{self.name}' high < low")

    def grid_values(self) -> list[int]:
        return list(range(int(self.low), int(self.high) + 1, int(self.step)))

    def sample(self, rng: random.Random) -> int:
        vals = self.grid_values()
        return rng.choice(vals)

    def clamp(self, value: int | float) -> int:
        v = int(round(value))
        return max(int(self.low), min(int(self.high), v))

    def midpoint(self) -> int:
        vals = self.grid_values()
        return vals[len(vals) // 2]

    def neighbors(self, current: int, scale: float = 1.0) -> list[int]:
        delta = max(1, int(round(self.step * scale)))
        out: list[int] = []
        for cand in (current - delta, current + delta):
            clamped = self.clamp(cand)
            if clamped != current and clamped not in out:
                out.append(clamped)
        return out


@dataclass(frozen=True)
class FloatRange:
    """Floating-point range [low, high] with optional grid step."""

    name: str
    low: float
    high: float
    step: float | None = None
    decimals: int = 3

    def __post_init__(self) -> None:
        if self.high < self.low:
            raise ValueError(f"FloatRange '{self.name}' high < low")
        if self.step is not None and self.step <= 0.0:
            raise ValueError(f"FloatRange '{self.name}' step must be > 0")

    def _round(self, v: float) -> float:
        return round(float(v), self.decimals)

    def effective_step(self) -> float:
        if self.step is not None:
            return float(self.step)
        span = float(self.high) - float(self.low)
        return span / 4.0 if span > 0.0 else 1.0

    def grid_values(self) -> list[float]:
        if self.high == self.low:
            return [self._round(self.low)]
        st = self.effective_step()
        vals: list[float] = []
        v = float(self.low)
        limit = float(self.high) + st * 1e-6
        while v <= limit and len(vals) < 10000:
            vals.append(self._round(min(v, float(self.high))))
            v += st
        return vals

    def sample(self, rng: random.Random) -> float:
        if self.step is not None:
            return rng.choice(self.grid_values())
        return self._round(rng.uniform(float(self.low), float(self.high)))

    def clamp(self, value: float) -> float:
        return self._round(max(float(self.low), min(float(self.high), float(value))))

    def midpoint(self) -> float:
        return self._round(0.5 * (float(self.low) + float(self.high)))

    def neighbors(self, current: float, scale: float = 1.0) -> list[float]:
        delta = self.effective_step() * scale
        if delta <= 1e-6:
            return []
        out: list[float] = []
        for cand in (current - delta, current + delta):
            clamped = self.clamp(cand)
            if abs(clamped - current) > 1e-6 and clamped not in out:
                out.append(clamped)
        return out


@dataclass(frozen=True)
class Choice:
    """Discrete categorical parameter (e.g., target unit ID, unit type, action ID)."""

    name: str
    options: tuple[Any, ...]

    def __init__(self, name: str, options: Sequence[Any]) -> None:
        opts = tuple(options)
        if not opts:
            raise ValueError(f"Choice '{name}' requires at least one option")
        object.__setattr__(self, "name", name)
        object.__setattr__(self, "options", opts)

    def grid_values(self) -> list[Any]:
        return list(self.options)

    def sample(self, rng: random.Random) -> Any:
        return rng.choice(self.options)

    def clamp(self, value: Any) -> Any:
        return value if value in self.options else self.options[0]

    def midpoint(self) -> Any:
        return self.options[0]

    def neighbors(self, current: Any, scale: float = 1.0) -> list[Any]:
        return [opt for opt in self.options if opt != current]


ParamSpec = IntRange | FloatRange | Choice
ParamDict = dict[str, Any]


def _param_key(params: ParamDict) -> tuple[tuple[str, Any], ...]:
    return tuple(sorted(params.items()))


# ---------------------------------------------------------------------------
# Evaluation Telemetry Snapshot & Built-In Objective Functions
# ---------------------------------------------------------------------------


@dataclass
class EvalMetrics:
    """Snapshot of live RW simulation state captured at the end of a trial."""

    tick: int
    igt_ms: int
    victory: bool
    defeat: bool
    player_team: int
    player_hp: float
    player_max_hp: float
    player_alive: int
    player_credits: float
    enemy_hp: float
    enemy_max_hp: float
    enemy_alive: int
    player_units: list[dict[str, Any]] = field(default_factory=list)
    enemy_units: list[dict[str, Any]] = field(default_factory=list)
    all_units: list[dict[str, Any]] = field(default_factory=list)
    teams: list[dict[str, Any]] = field(default_factory=list)
    state: dict[str, Any] = field(default_factory=dict)
    ai: dict[str, Any] = field(default_factory=dict)
    eval_elapsed_ms: float = 0.0
    timed_out: bool = False
    pruned_at_cutoff: bool = False

    @classmethod
    def from_live_telemetry(
        cls,
        state: dict[str, Any],
        units: list[dict[str, Any]],
        teams: list[dict[str, Any]],
        player_team: int | None = None,
        eval_elapsed_ms: float = 0.0,
        ai: dict[str, Any] | None = None,
    ) -> EvalMetrics:
        p_team = int(
            state.get("playerTeamId", state.get("playerTeam", 0))
            if player_team is None
            else player_team
        )
        p_units: list[dict[str, Any]] = []
        e_units: list[dict[str, Any]] = []
        p_hp = 0.0
        p_max_hp = 0.0
        e_hp = 0.0
        e_max_hp = 0.0
        for u in units:
            if u.get("dead"):
                continue
            t = int(u.get("team", -1))
            hp = float(u.get("hp", 0.0))
            max_hp = float(u.get("maxHp", 0.0))
            if t == p_team:
                p_units.append(u)
                p_hp += hp
                p_max_hp += max_hp
            else:
                is_enemy = bool(u["isEnemy"]) if "isEnemy" in u else (t >= 0 and t != p_team)
                if is_enemy:
                    e_units.append(u)
                    e_hp += hp
                    e_max_hp += max_hp

        p_credits = 0.0
        for tm in teams:
            if int(tm.get("teamId", tm.get("id", -1))) == p_team:
                p_credits = float(tm.get("credits", 0.0))
                break

        return cls(
            tick=int(state.get("tick", 0)),
            igt_ms=int(state.get("igtMs", 0)),
            victory=bool(state.get("victory", False)),
            defeat=bool(state.get("defeat", False)),
            player_team=p_team,
            player_hp=p_hp,
            player_max_hp=p_max_hp,
            player_alive=len(p_units),
            player_credits=p_credits,
            enemy_hp=e_hp,
            enemy_max_hp=e_max_hp,
            enemy_alive=len(e_units),
            player_units=p_units,
            enemy_units=e_units,
            all_units=list(units),
            teams=list(teams),
            state=dict(state),
            ai=dict(ai) if isinstance(ai, dict) else {},
            eval_elapsed_ms=float(eval_elapsed_ms),
        )

    def unit_by_id(self, unit_id: int) -> dict[str, Any] | None:
        uid = int(unit_id)
        for u in self.all_units:
            if int(u.get("id", -1)) == uid:
                return u
        return None


ObjectiveFn = Callable[[EvalMetrics], float]
PruneFn = Callable[[EvalMetrics], bool]
CandidateBuilderFn = Callable[[ParamDict, list[dict[str, Any]]], list[dict[str, Any]]]
ReactiveRunnerFn = Callable[[ParamDict, TasScriptContext], None]


def _canonical_cmd_key(cmd: dict[str, Any]) -> str:
    cleaned = {k: v for k, v in cmd.items() if k not in ("seq", "record")}
    return json.dumps(cleaned, sort_keys=True, separators=(",", ":"))


def compute_earliest_diff_tick(
    base_commands: Sequence[dict[str, Any]],
    candidate_commands: Sequence[dict[str, Any]],
) -> int | None:
    """Returns the earliest tick where `candidate_commands` differs from `base_commands`, or `None` if identical."""
    base_by_tick: dict[int, list[str]] = {}
    cand_by_tick: dict[int, list[str]] = {}
    for c in base_commands:
        t = max(0, int(c.get("tick", 0)))
        base_by_tick.setdefault(t, []).append(_canonical_cmd_key(c))
    for c in candidate_commands:
        t = max(0, int(c.get("tick", 0)))
        cand_by_tick.setdefault(t, []).append(_canonical_cmd_key(c))
    for t in sorted(set(base_by_tick.keys()) | set(cand_by_tick.keys())):
        if base_by_tick.get(t, []) != cand_by_tick.get(t, []):
            return t
    return None


def obj_damage_dealt(baseline_enemy_hp: float = 0.0) -> ObjectiveFn:
    """Maximizes total enemy HP removed (higher = more enemy damage / kills)."""

    def _score(m: EvalMetrics) -> float:
        return float(baseline_enemy_hp) - m.enemy_hp

    return _score


def obj_combat_advantage(hp_weight: float = 1.0, loss_penalty: float = 200.0) -> ObjectiveFn:
    """Maximizes net HP & surviving unit count advantage over enemy teams."""

    def _score(m: EvalMetrics) -> float:
        return (m.player_hp - m.enemy_hp) * hp_weight + (m.player_alive - m.enemy_alive) * loss_penalty

    return _score


def obj_economy(unit_value: float = 100.0) -> ObjectiveFn:
    """Maximizes player credits plus surviving player unit count."""

    def _score(m: EvalMetrics) -> float:
        return m.player_credits + m.player_alive * unit_value

    return _score


def obj_victory_igt() -> ObjectiveFn:
    """Minimizes Victory IGT (huge bonus on Victory, enemy HP tiebreak otherwise)."""

    def _score(m: EvalMetrics) -> float:
        if m.victory:
            return 1_000_000.0 - float(m.igt_ms)
        if m.defeat:
            return -1_000_000.0
        return -m.enemy_hp

    return _score


def obj_move_closer(unit_ids: Sequence[int], target_x: float, target_y: float) -> ObjectiveFn:
    """Minimizes average Euclidean distance of `unit_ids` to `(target_x, target_y)`."""
    ids = [int(u) for u in unit_ids]
    tx = float(target_x)
    ty = float(target_y)

    def _score(m: EvalMetrics) -> float:
        if not ids:
            return 0.0
        dists: list[float] = []
        for uid in ids:
            u = m.unit_by_id(uid)
            if u is None or u.get("dead"):
                dists.append(10_000.0)
            else:
                dists.append(math.hypot(float(u.get("x", 0.0)) - tx, float(u.get("y", 0.0)) - ty))
        return -(sum(dists) / len(dists))

    return _score


def make_builtin_objective(
    name: str,
    baseline_enemy_hp: float = 0.0,
    unit_ids: Sequence[int] | None = None,
    target_x: float = 0.0,
    target_y: float = 0.0,
) -> ObjectiveFn:
    key = name.strip().lower()
    if key in ("combat_advantage", "combat", "dps_net"):
        return obj_combat_advantage()
    if key in ("damage_dealt", "damage", "dps"):
        return obj_damage_dealt(baseline_enemy_hp=baseline_enemy_hp)
    if key in ("economy", "credits", "econ"):
        return obj_economy()
    if key in ("victory_igt", "victory", "igt"):
        return obj_victory_igt()
    if key in ("move_closer", "distance", "dist"):
        return obj_move_closer(unit_ids or [], target_x, target_y)
    raise ValueError(f"Unknown built-in objective: '{name}'")


# ---------------------------------------------------------------------------
# Command Perturbation Builders
# ---------------------------------------------------------------------------


def _apply_single_cmd_perturbation(
    cmd: dict[str, Any],
    params: ParamDict,
    tick_param: str | None,
    dx_param: str | None,
    dy_param: str | None,
    target_param: str | None,
) -> None:
    if tick_param and tick_param in params:
        cmd["tick"] = max(0, int(cmd.get("tick", 0)) + int(params[tick_param]))
    wp = cmd.get("wp")
    if isinstance(wp, dict):
        if dx_param and dx_param in params and "x" in wp:
            wp["x"] = round(float(wp["x"]) + float(params[dx_param]), 3)
        if dy_param and dy_param in params and "y" in wp:
            wp["y"] = round(float(wp["y"]) + float(params[dy_param]), 3)
        if target_param and target_param in params:
            wp["targetUnit"] = int(params[target_param])
    elif "actionX" in cmd and "actionY" in cmd:
        if dx_param and dx_param in params:
            cmd["actionX"] = round(float(cmd["actionX"]) + float(params[dx_param]), 3)
        if dy_param and dy_param in params:
            cmd["actionY"] = round(float(cmd["actionY"]) + float(params[dy_param]), 3)
    elif "rallyX" in cmd and "rallyY" in cmd:
        if dx_param and dx_param in params:
            cmd["rallyX"] = round(float(cmd["rallyX"]) + float(params[dx_param]), 3)
        if dy_param and dy_param in params:
            cmd["rallyY"] = round(float(cmd["rallyY"]) + float(params[dy_param]), 3)


def _cmd_has_xy(cmd: dict[str, Any]) -> bool:
    wp = cmd.get("wp")
    if isinstance(wp, dict) and "x" in wp and "y" in wp:
        return True
    return ("actionX" in cmd and "actionY" in cmd) or ("rallyX" in cmd and "rallyY" in cmd)


def parse_command_indices(spec: str, total_commands: int) -> list[int]:
    """Parses comma-separated 0-based command indices or ranges (e.g. `'0,2,5'` or `'1-3'`)."""
    out: list[int] = []
    seen: set[int] = set()
    for part in str(spec or "").split(","):
        token = part.strip()
        if not token:
            continue
        if "-" in token:
            a_str, b_str = token.split("-", 1)
            lo = int(a_str.strip())
            hi = int(b_str.strip())
            if hi < lo:
                lo, hi = hi, lo
            for idx in range(lo, hi + 1):
                if idx < 0 or idx >= total_commands:
                    raise ValueError(f"Command index {idx} out of range (0..{total_commands - 1})")
                if idx not in seen:
                    seen.add(idx)
                    out.append(idx)
        else:
            idx = int(token)
            if idx < 0 or idx >= total_commands:
                raise ValueError(f"Command index {idx} out of range (0..{total_commands - 1})")
            if idx not in seen:
                seen.add(idx)
                out.append(idx)
    if not out:
        raise ValueError("Specify at least one valid command index.")
    out.sort()
    return out


def make_command_perturbation_builder(
    command_index: int,
    tick_param: str | None = "dt",
    dx_param: str | None = "dx",
    dy_param: str | None = "dy",
    target_param: str | None = None,
) -> CandidateBuilderFn:
    """Returns a builder that perturbs a single existing command's tick/XY/target."""

    def _build(params: ParamDict, base_commands: list[dict[str, Any]]) -> list[dict[str, Any]]:
        cmds = copy.deepcopy(base_commands)
        if command_index < 0 or command_index >= len(cmds):
            raise IndexError(f"command_index {command_index} out of range (0..{len(cmds) - 1})")
        _apply_single_cmd_perturbation(cmds[command_index], params, tick_param, dx_param, dy_param, target_param)
        cmds.sort(key=lambda c: (int(c.get("tick", 0)), int(c.get("seq", 0))))
        return cmds

    return _build


def make_multi_command_perturbation_builder(
    command_indices: Sequence[int],
    *,
    dt_range: int = 0,
    dt_step: int = 1,
    dxy_range: float = 0.0,
    dxy_step: float = 20.0,
    base_commands: Sequence[dict[str, Any]] | None = None,
) -> tuple[list[ParamSpec], CandidateBuilderFn]:
    """Builds a joint parameter space and perturbation builder for one or more commands (v1.2 #7).

    Single-command calls preserve the concise `dt`/`dx`/`dy` parameter names; multi-command calls
    namespace parameters as `c{idx}_dt`, `c{idx}_dx`, `c{idx}_dy`.
    """
    indices = sorted({int(i) for i in command_indices})
    if not indices:
        raise ValueError("command_indices must not be empty")

    if len(indices) == 1:
        idx = indices[0]
        space: list[ParamSpec] = []
        has_xy = True if base_commands is None else _cmd_has_xy(base_commands[idx])
        if dt_range > 0:
            space.append(IntRange("dt", -dt_range, dt_range, step=max(1, int(dt_step))))
        if dxy_range > 0.0 and has_xy:
            space.append(FloatRange("dx", -dxy_range, dxy_range, step=dxy_step))
            space.append(FloatRange("dy", -dxy_range, dxy_range, step=dxy_step))
        builder = make_command_perturbation_builder(
            command_index=idx,
            tick_param="dt" if dt_range > 0 else None,
            dx_param="dx" if (dxy_range > 0.0 and has_xy) else None,
            dy_param="dy" if (dxy_range > 0.0 and has_xy) else None,
        )
        return space, builder

    space = []
    specs_by_idx: list[tuple[int, str | None, str | None, str | None]] = []
    for idx in indices:
        has_xy = True if base_commands is None else _cmd_has_xy(base_commands[idx])
        tp = f"c{idx}_dt" if dt_range > 0 else None
        xp = f"c{idx}_dx" if (dxy_range > 0.0 and has_xy) else None
        yp = f"c{idx}_dy" if (dxy_range > 0.0 and has_xy) else None
        if tp:
            space.append(IntRange(tp, -dt_range, dt_range, step=max(1, int(dt_step))))
        if xp and yp:
            space.append(FloatRange(xp, -dxy_range, dxy_range, step=dxy_step))
            space.append(FloatRange(yp, -dxy_range, dxy_range, step=dxy_step))
        specs_by_idx.append((idx, tp, xp, yp))

    def _build_multi(params: ParamDict, base_cmds: list[dict[str, Any]]) -> list[dict[str, Any]]:
        cmds = copy.deepcopy(base_cmds)
        for idx, tp, xp, yp in specs_by_idx:
            if idx < 0 or idx >= len(cmds):
                raise IndexError(f"command_index {idx} out of range (0..{len(cmds) - 1})")
            _apply_single_cmd_perturbation(cmds[idx], params, tp, xp, yp, None)
        cmds.sort(key=lambda c: (int(c.get("tick", 0)), int(c.get("seq", 0))))
        return cmds

    return space, _build_multi


def make_script_builder(
    fn: Callable[[ParamDict, TasScriptContext], None],
    default_team: int = 0,
    keep_base_commands: bool = True,
) -> CandidateBuilderFn:
    """Wraps a `fn(params, ctx)` script function into a `CandidateBuilderFn`."""

    def _build(params: ParamDict, base_commands: list[dict[str, Any]]) -> list[dict[str, Any]]:
        ctx = TasScriptContext(default_team=default_team)
        fn(params, ctx)
        cmds = copy.deepcopy(base_commands) if keep_base_commands else []
        cmds.extend(ctx.staged_commands)
        cmds.sort(key=lambda c: (int(c.get("tick", 0)), int(c.get("seq", 0))))
        return cmds

    return _build


# ---------------------------------------------------------------------------
# Trial & Search Result Data Models
# ---------------------------------------------------------------------------


@dataclass
class TrialResult:
    trial_index: int
    params: ParamDict
    score: float
    metrics: EvalMetrics
    commands: list[dict[str, Any]]
    elapsed_ms: float

    def to_summary_dict(self) -> dict[str, Any]:
        return {
            "trial": self.trial_index,
            "params": dict(self.params),
            "score": round(float(self.score), 6),
            "tick": self.metrics.tick,
            "igtMs": self.metrics.igt_ms,
            "victory": self.metrics.victory,
            "defeat": self.metrics.defeat,
            "playerHp": round(self.metrics.player_hp, 2),
            "playerAlive": self.metrics.player_alive,
            "playerCredits": round(self.metrics.player_credits, 2),
            "enemyHp": round(self.metrics.enemy_hp, 2),
            "enemyAlive": self.metrics.enemy_alive,
            "elapsedMs": round(self.elapsed_ms, 2),
            "timedOut": self.metrics.timed_out,
            "pruned": self.metrics.pruned_at_cutoff,
        }


@dataclass
class OptimizationResult:
    strategy: str
    baseline_tick: int
    eval_tick: int
    baseline_score: float | None
    best: TrialResult | None
    trials: list[TrialResult]
    cancelled: bool = False
    total_elapsed_s: float = 0.0

    def save_report(self, path: str | Path) -> Path:
        p = Path(path)
        p.parent.mkdir(parents=True, exist_ok=True)
        payload = {
            "strategy": self.strategy,
            "baselineTick": self.baseline_tick,
            "evalTick": self.eval_tick,
            "baselineScore": self.baseline_score,
            "cancelled": self.cancelled,
            "totalElapsedSeconds": round(self.total_elapsed_s, 3),
            "trialCount": len(self.trials),
            "best": self.best.to_summary_dict() if self.best is not None else None,
            "trials": [t.to_summary_dict() for t in self.trials],
        }
        p.write_text(json.dumps(payload, indent=2), encoding="utf-8")
        return p


# ---------------------------------------------------------------------------
# Live Evaluator & Search Harness
# ---------------------------------------------------------------------------


class TasClientProtocol(Protocol):
    """Minimal RPC client surface required by `TasOptimizer` (satisfied by `RwTasClient` and test fakes)."""

    def get_state(self) -> dict[str, Any]: ...
    def set_movie_mode(self, mode: str) -> dict[str, Any]: ...
    def replace_all_commands(
        self,
        commands: list[dict[str, Any]],
        *,
        increment_rerecord: bool = ...,
        auto_resync: bool = ...,
    ) -> dict[str, Any]: ...
    def seek_to_tick(
        self,
        tick: int,
        *,
        force_reload: bool = ...,
        reload_before_tick: int | None = ...,
    ) -> dict[str, Any]: ...
    def get_units(self, *, limit: int = ...) -> dict[str, Any]: ...
    def get_teams(self) -> dict[str, Any]: ...


class TasIntelClientProtocol(TasClientProtocol, Protocol):
    """Extended v1.3 read-only intel & overlay IPC surface satisfied by `RwTasClient`."""

    def get_units(
        self,
        team: int | None = ...,
        selected_only: bool = ...,
        limit: int = ...,
        exclude_trees: bool = ...,
        include_details: bool = ...,
    ) -> dict[str, Any]: ...
    def get_map(
        self,
        max_grid_dim: int | None = ...,
        include_intel: bool = ...,
    ) -> dict[str, Any]: ...
    def get_ai(self, team: int | None = ...) -> dict[str, Any]: ...
    def get_projectiles(self, team: int | None = ..., limit: int = ...) -> dict[str, Any]: ...
    def get_triggers(self) -> dict[str, Any]: ...
    def get_actions(
        self,
        *,
        unit_id: int | None = ...,
        unit_type: str | None = ...,
        team: int | None = ...,
    ) -> dict[str, Any]: ...
    def set_overlay_config(
        self,
        *,
        waypoint_overlay: bool | None = ...,
        lookahead_ticks: int | None = ...,
        attack_range_rings: bool | None = ...,
        sight_range_rings: bool | None = ...,
        ring_scope: str | None = ...,
        astar_paths: bool | None = ...,
    ) -> dict[str, Any]: ...


class TasOptimizer:
    """Drives deterministic candidate sweeps against a live RW-TAS agent via IPC."""

    def __init__(
        self,
        client: TasClientProtocol,
        base_commands: list[dict[str, Any]],
        baseline_tick: int,
        eval_tick: int | None = None,
        player_team: int | None = None,
        seek_timeout_s: float = 45.0,
        poll_interval_s: float = 0.02,
        stop_on_victory: bool = False,
        auto_cutoff: bool = False,
        max_eval_ticks: int = 30000,
        *,
        prune_fn: PruneFn | None = None,
        prune_interval: int = 120,
        min_modified_tick: int | None = None,
    ) -> None:
        raw_base = max(0, int(baseline_tick))
        if min_modified_tick is not None:
            raw_base = min(raw_base, max(0, int(min_modified_tick)))
        self.baseline_tick = raw_base
        self.max_eval_ticks = max(1, int(max_eval_ticks))
        if eval_tick is None or int(eval_tick) <= 0:
            self.eval_tick: int | None = None
            self.auto_cutoff = True
            self.stop_on_victory = True
        else:
            if int(eval_tick) < self.baseline_tick:
                raise ValueError(f"eval_tick ({eval_tick}) must be >= baseline_tick ({self.baseline_tick})")
            self.eval_tick = int(eval_tick)
            self.auto_cutoff = bool(auto_cutoff)
            self.stop_on_victory = bool(stop_on_victory or auto_cutoff)
        self.client = client
        self.base_commands = copy.deepcopy(base_commands)
        self.player_team = player_team
        self.seek_timeout_s = max(1.0, float(seek_timeout_s))
        self.poll_interval_s = float(poll_interval_s)
        self.prune_fn: PruneFn | None = prune_fn
        self.prune_interval = max(1, int(prune_interval))

        self._trial_counter: int = 0
        self._best_victory_tick: int | None = None
        self._cache: dict[tuple[tuple[str, Any], ...], TrialResult] = {}
        self._trial_mode_depth: int = 0

    def _effective_target_tick(self) -> int:
        ceiling = (
            self.eval_tick
            if self.eval_tick is not None
            else (self.baseline_tick + self.max_eval_ticks)
        )
        if self.auto_cutoff and self._best_victory_tick is not None:
            return min(ceiling, self._best_victory_tick)
        return ceiling

    def _dismiss_modal_if_supported(self) -> None:
        fn = getattr(self.client, "dismiss_modal", None)
        if callable(fn):
            try:
                fn()
            except Exception:
                _LOG.debug("dismiss_modal failed or unsupported", exc_info=True)

    def _cancel_seek_if_supported(self) -> None:
        fn = getattr(self.client, "cancel_seek", None)
        if callable(fn):
            try:
                fn()
            except Exception:
                _LOG.debug("cancel_seek failed or unsupported", exc_info=True)

    def _capture_greenzone_if_supported(self) -> None:
        fn = getattr(self.client, "capture_greenzone", None)
        if callable(fn):
            try:
                fn()
            except Exception:
                _LOG.debug("capture_greenzone failed or unsupported", exc_info=True)

    def _set_trial_mode_if_supported(self, enabled: bool) -> bool:
        fn = getattr(self.client, "set_trial_mode", None)
        if not callable(fn):
            return False
        try:
            fn(bool(enabled))
            return True
        except Exception:
            _LOG.debug("set_trial_mode(%s) failed or unsupported", enabled, exc_info=True)
            return False

    @contextlib.contextmanager
    def _trial_mode_guard(self) -> Iterator[None]:
        entered_outer = self._trial_mode_depth == 0
        activated = self._set_trial_mode_if_supported(True) if entered_outer else False
        self._trial_mode_depth += 1
        try:
            yield
        finally:
            self._trial_mode_depth = max(0, self._trial_mode_depth - 1)
            if entered_outer and activated:
                self._set_trial_mode_if_supported(False)

    def _get_state_lean(self) -> dict[str, Any]:
        fn: Any = self.client.get_state
        try:
            return dict(fn(include_greenzone_ticks=False))
        except TypeError:
            return dict(fn())

    def _seek_compat(
        self,
        tick: int,
        force_reload: bool = False,
        reload_before_tick: int | None = None,
        stop_on_outcome: bool = False,
    ) -> Any:
        seek_fn: Any = self.client.seek_to_tick
        try:
            return seek_fn(
                tick,
                force_reload=force_reload,
                reload_before_tick=reload_before_tick,
                stop_on_outcome=stop_on_outcome,
            )
        except TypeError:
            return seek_fn(
                tick,
                force_reload=force_reload,
                reload_before_tick=reload_before_tick,
            )

    @staticmethod
    def _is_seeking(state: dict[str, Any]) -> bool:
        sk = state.get("seeking")
        if isinstance(sk, dict):
            return bool(sk.get("active", False))
        return bool(sk)

    @staticmethod
    def _movie_mode(state: dict[str, Any]) -> str:
        mv = state.get("movie")
        if isinstance(mv, dict) and "mode" in mv:
            return str(mv.get("mode", "OFF"))
        return str(state.get("movieMode", "OFF"))

    def _wait_for_seek_complete(
        self,
        target_tick: int,
        cancel_event: threading.Event | None = None,
    ) -> tuple[dict[str, Any], bool]:
        deadline = time.monotonic() + self.seek_timeout_s
        while time.monotonic() < deadline:
            if cancel_event is not None and cancel_event.is_set():
                self._cancel_seek_if_supported()
                return self._get_state_lean(), False
            st = self._get_state_lean()
            if st.get("modalOpen"):
                self._dismiss_modal_if_supported()
            if self.stop_on_victory and (st.get("victory") or st.get("defeat")):
                if self._is_seeking(st):
                    self._cancel_seek_if_supported()
                return st, False
            if not self._is_seeking(st) and int(st.get("tick", -1)) >= target_tick:
                return st, False
            time.sleep(self.poll_interval_s)
        # Wall-clock safety break: cancel cleanly instead of hanging forever
        self._cancel_seek_if_supported()
        return self._get_state_lean(), True

    def _get_units_compat(self, limit: int = 1000, exclude_trees: bool = True) -> list[dict[str, Any]]:
        fn: Any = self.client.get_units
        try:
            res = fn(limit=limit, exclude_trees=exclude_trees)
        except TypeError:
            res = fn(limit=limit)
        return list(res.get("units", []))

    def _get_ai_if_supported(self) -> dict[str, Any]:
        fn = getattr(self.client, "get_ai", None)
        if callable(fn):
            try:
                res = fn()
                if isinstance(res, dict):
                    return res
            except Exception:
                _LOG.debug("get_ai failed or unsupported", exc_info=True)
        return {}

    def _capture_metrics(self, state: dict[str, Any], elapsed_ms: float) -> EvalMetrics:
        units = self._get_units_compat(limit=1000, exclude_trees=True)
        teams = list(self.client.get_teams().get("teams", []))
        ai = self._get_ai_if_supported()
        return EvalMetrics.from_live_telemetry(
            state=state,
            units=units,
            teams=teams,
            player_team=self.player_team,
            eval_elapsed_ms=elapsed_ms,
            ai=ai,
        )

    def _pin_baseline_snapshot(self, cancel_event: threading.Event | None = None) -> None:
        self._seek_compat(
            self.baseline_tick,
            force_reload=True,
            reload_before_tick=self.baseline_tick,
            stop_on_outcome=False,
        )
        st_base, timed_out_base = self._wait_for_seek_complete(self.baseline_tick, cancel_event=cancel_event)
        if (
            not timed_out_base
            and not self._is_cancelled(cancel_event)
            and int(st_base.get("tick", -1)) == self.baseline_tick
        ):
            self._capture_greenzone_if_supported()

    def _ensure_safe_baseline_for_commands(
        self,
        commands: Sequence[dict[str, Any]],
        cancel_event: threading.Event | None = None,
    ) -> int:
        """Guards `baseline_tick <= min_modified_tick` so trials never evict their own pinned baseline Greenzone."""
        diff_tick = compute_earliest_diff_tick(self.base_commands, commands)
        if diff_tick is not None and diff_tick < self.baseline_tick:
            new_base = max(0, int(diff_tick))
            self.baseline_tick = new_base
            if new_base > 0:
                self.client.replace_all_commands(
                    self.base_commands, increment_rerecord=False, auto_resync=False
                )
                self._pin_baseline_snapshot(cancel_event=cancel_event)
        return self.baseline_tick

    def prepare_baseline(self, cancel_event: threading.Event | None = None) -> EvalMetrics:
        """Dismisses mission modals, ensures PLAYBACK mode, pins exact Greenzone @ baseline_tick, and scores baseline."""
        self._dismiss_modal_if_supported()
        st = self._get_state_lean()
        if self._movie_mode(st) != "PLAYBACK":
            self.client.set_movie_mode("PLAYBACK")
        self.client.replace_all_commands(self.base_commands, increment_rerecord=False, auto_resync=False)
        self._pin_baseline_snapshot(cancel_event=cancel_event)
        metrics = self._run_eval_to_target(self.base_commands, cancel_event=cancel_event, allow_prune=False)
        if self.auto_cutoff and metrics.victory:
            self._best_victory_tick = metrics.tick
        return metrics

    def _seek_and_evaluate_chunks(
        self,
        target: int,
        *,
        start_tick: int,
        force_first_reload: bool,
        reload_before_tick: int,
        had_cutoff: bool,
        t0: float,
        cancel_event: threading.Event | None,
        allow_prune: bool,
    ) -> EvalMetrics:
        prune_fn = self.prune_fn if allow_prune else None
        if prune_fn is None:
            self._seek_compat(
                target,
                force_reload=force_first_reload,
                reload_before_tick=reload_before_tick if force_first_reload else None,
                stop_on_outcome=self.stop_on_victory,
            )
            st, timed_out = self._wait_for_seek_complete(target, cancel_event=cancel_event)
            metrics = self._capture_metrics(st, (time.perf_counter() - t0) * 1000.0)
            metrics.timed_out = timed_out
            metrics.pruned_at_cutoff = bool(
                had_cutoff and not metrics.victory and not timed_out and metrics.tick >= target
            )
            return metrics

        cur = start_tick
        first = True
        while True:
            next_tick = min(target, cur + self.prune_interval) if cur < target else target
            use_reload = force_first_reload and first
            first = False
            self._seek_compat(
                next_tick,
                force_reload=use_reload,
                reload_before_tick=reload_before_tick if use_reload else None,
                stop_on_outcome=self.stop_on_victory,
            )
            st, timed_out = self._wait_for_seek_complete(next_tick, cancel_event=cancel_event)
            metrics = self._capture_metrics(st, (time.perf_counter() - t0) * 1000.0)
            metrics.timed_out = timed_out
            if timed_out or self._is_cancelled(cancel_event) or metrics.victory or metrics.defeat:
                return metrics
            if bool(prune_fn(metrics)):
                metrics.pruned_at_cutoff = True
                return metrics
            if metrics.tick >= target:
                metrics.pruned_at_cutoff = bool(had_cutoff and not metrics.victory)
                return metrics
            cur = max(metrics.tick, next_tick)

    def _run_eval_to_target(
        self,
        commands: list[dict[str, Any]],
        cancel_event: threading.Event | None = None,
        *,
        allow_prune: bool = True,
    ) -> EvalMetrics:
        t0 = time.perf_counter()
        target = self._effective_target_tick()
        had_cutoff = self.auto_cutoff and self._best_victory_tick is not None and target == self._best_victory_tick
        self._dismiss_modal_if_supported()
        safe_base = self._ensure_safe_baseline_for_commands(commands, cancel_event=cancel_event)
        self.client.replace_all_commands(commands, increment_rerecord=False, auto_resync=False)
        metrics = self._seek_and_evaluate_chunks(
            target,
            start_tick=safe_base,
            force_first_reload=True,
            reload_before_tick=safe_base,
            had_cutoff=had_cutoff,
            t0=t0,
            cancel_event=cancel_event,
            allow_prune=allow_prune,
        )
        if self.auto_cutoff and metrics.victory:
            if self._best_victory_tick is None or metrics.tick < self._best_victory_tick:
                self._best_victory_tick = metrics.tick
        return metrics

    def _make_reactive_prune_hook(self, t0: float) -> Callable[[TasScriptContext], None] | None:
        prune_fn = self.prune_fn
        if prune_fn is None:
            return None

        def _hook(ctx: TasScriptContext) -> None:
            st = ctx.live_state()
            units = ctx.units(alive_only=False, exclude_trees=True)
            teams = ctx.teams()
            ai_data: dict[str, Any] = {}
            if callable(getattr(self.client, "get_ai", None)):
                try:
                    ai_data = {"tick": int(st.get("tick", 0)), "aiTeams": ctx.ai()}
                except Exception:
                    ai_data = {}
            mid = EvalMetrics.from_live_telemetry(
                state=st,
                units=units,
                teams=teams,
                player_team=self.player_team,
                eval_elapsed_ms=(time.perf_counter() - t0) * 1000.0,
                ai=ai_data,
            )
            if bool(prune_fn(mid)):
                mid.pruned_at_cutoff = True
                raise _ReactiveTrialStop(pruned=True, metrics=mid)

        return _hook

    def _run_reactive_eval(
        self,
        params: ParamDict,
        reactive_fn: ReactiveRunnerFn,
        *,
        default_team: int = 0,
        keep_base_commands: bool = True,
        cancel_event: threading.Event | None = None,
    ) -> tuple[EvalMetrics, list[dict[str, Any]]]:
        t0 = time.perf_counter()
        target = self._effective_target_tick()
        had_cutoff = self.auto_cutoff and self._best_victory_tick is not None and target == self._best_victory_tick
        self._dismiss_modal_if_supported()

        init_cmds = (
            copy.deepcopy(self.base_commands)
            if keep_base_commands
            else [copy.deepcopy(c) for c in self.base_commands if int(c.get("tick", 0)) < self.baseline_tick]
        )
        self.client.replace_all_commands(init_cmds, increment_rerecord=False, auto_resync=False)
        self._seek_compat(
            self.baseline_tick,
            force_reload=True,
            reload_before_tick=self.baseline_tick,
            stop_on_outcome=False,
        )
        st_base, timed_out_base = self._wait_for_seek_complete(self.baseline_tick, cancel_event=cancel_event)
        if timed_out_base or self._is_cancelled(cancel_event):
            m_abort = self._capture_metrics(st_base, (time.perf_counter() - t0) * 1000.0)
            m_abort.timed_out = timed_out_base
            return m_abort, init_cmds

        ctx = TasScriptContext(
            client=self.client,
            default_team=default_team,
            reactive_mode=True,
            max_live_ticks=max(1, target - self.baseline_tick),
            timeout_s=self.seek_timeout_s,
            cancel_event=cancel_event,
            poll_interval_s=self.poll_interval_s,
            base_commands=init_cmds,
            stop_at_tick=target,
            stop_on_outcome=self.stop_on_victory,
            step_hook=self._make_reactive_prune_hook(t0),
        )
        pruned_metrics: EvalMetrics | None = None
        stopped_by_signal = False
        try:
            reactive_fn(dict(params), ctx)
        except _ReactiveTrialStop as stop:
            stopped_by_signal = True
            if stop.pruned and isinstance(stop.metrics, EvalMetrics):
                pruned_metrics = stop.metrics

        ctx.flush()
        all_cmds = copy.deepcopy(init_cmds) + ctx.get_compiled_commands()
        all_cmds.sort(key=lambda c: (int(c.get("tick", 0)), int(c.get("seq", 0))))

        if pruned_metrics is not None:
            return pruned_metrics, all_cmds

        st_now = self._get_state_lean()
        cur_tick = int(st_now.get("tick", self.baseline_tick))
        if (
            not stopped_by_signal
            and not self._is_cancelled(cancel_event)
            and cur_tick < target
            and not (self.stop_on_victory and (st_now.get("victory") or st_now.get("defeat")))
        ):
            metrics = self._seek_and_evaluate_chunks(
                target,
                start_tick=cur_tick,
                force_first_reload=False,
                reload_before_tick=cur_tick,
                had_cutoff=had_cutoff,
                t0=t0,
                cancel_event=cancel_event,
                allow_prune=True,
            )
        else:
            metrics = self._capture_metrics(st_now, (time.perf_counter() - t0) * 1000.0)
            metrics.pruned_at_cutoff = bool(had_cutoff and not metrics.victory and metrics.tick >= target)

        if self.auto_cutoff and metrics.victory:
            if self._best_victory_tick is None or metrics.tick < self._best_victory_tick:
                self._best_victory_tick = metrics.tick
        return metrics, all_cmds

    def evaluate_reactive_candidate(
        self,
        params: ParamDict,
        reactive_fn: ReactiveRunnerFn,
        objective: ObjectiveFn,
        *,
        default_team: int = 0,
        keep_base_commands: bool = True,
        cancel_event: threading.Event | None = None,
    ) -> TrialResult:
        key = _param_key(params)
        cached = self._cache.get(key)
        if cached is not None:
            return cached

        metrics, cmds = self._run_reactive_eval(
            dict(params),
            reactive_fn,
            default_team=default_team,
            keep_base_commands=keep_base_commands,
            cancel_event=cancel_event,
        )
        score = float(objective(metrics))
        self._trial_counter += 1
        res = TrialResult(
            trial_index=self._trial_counter,
            params=dict(params),
            score=score,
            metrics=metrics,
            commands=cmds,
            elapsed_ms=metrics.eval_elapsed_ms,
        )
        self._cache[key] = res
        return res

    def evaluate_candidate(
        self,
        params: ParamDict,
        builder: CandidateBuilderFn,
        objective: ObjectiveFn,
        cancel_event: threading.Event | None = None,
    ) -> TrialResult:
        key = _param_key(params)
        cached = self._cache.get(key)
        if cached is not None:
            return cached

        cmds = builder(dict(params), self.base_commands)
        metrics = self._run_eval_to_target(cmds, cancel_event=cancel_event)
        score = float(objective(metrics))
        self._trial_counter += 1
        res = TrialResult(
            trial_index=self._trial_counter,
            params=dict(params),
            score=score,
            metrics=metrics,
            commands=cmds,
            elapsed_ms=metrics.eval_elapsed_ms,
        )
        self._cache[key] = res
        return res

    def apply_result(
        self,
        result: TrialResult,
        increment_rerecord: bool = True,
        seek_to_eval: bool = True,
    ) -> dict[str, Any]:
        """Applies a winning trial's command sequence to the live agent."""
        self._dismiss_modal_if_supported()
        self.client.replace_all_commands(
            result.commands,
            increment_rerecord=increment_rerecord,
            auto_resync=False,
        )
        if seek_to_eval:
            target = result.metrics.tick if result.metrics.tick > 0 else self._effective_target_tick()
            self._seek_compat(
                target,
                force_reload=True,
                reload_before_tick=self.baseline_tick,
                stop_on_outcome=self.stop_on_victory,
            )
            st, _ = self._wait_for_seek_complete(target)
            return st
        return self.client.get_state()

    # ------------------------------------------------------------------
    # Search Strategies
    # ------------------------------------------------------------------

    def _dispatch_search_strategy(
        self,
        strat: str,
        param_space: Sequence[ParamSpec],
        max_trials: int,
        seed: int,
        initial_params: ParamDict | None,
        max_rounds: int | None,
        shrink_factor: float,
        population_size: int | None,
        generations: int | None,
        elite_count: int | None,
        mutation_rate: float,
        trials: list[TrialResult],
        cancel_event: threading.Event | None,
        eval_fn: Callable[[ParamDict], TrialResult | None],
    ) -> bool:
        if strat == "grid":
            self._search_grid(param_space, max_trials, trials, cancel_event, eval_fn)
            return False
        if strat == "random":
            return self._search_random(param_space, max_trials, seed, trials, cancel_event, eval_fn)
        if strat in ("coordinate_descent", "hill_climb", "coord"):
            self._search_coordinate_descent(
                param_space,
                max_trials,
                seed,
                initial_params,
                max_rounds,
                shrink_factor,
                trials,
                cancel_event,
                eval_fn,
            )
            return False
        if strat in ("evolutionary", "evo", "ga"):
            return self._search_evolutionary(
                param_space,
                max_trials,
                seed,
                initial_params,
                population_size,
                generations,
                elite_count,
                mutation_rate,
                trials,
                cancel_event,
                eval_fn,
            )
        raise ValueError(
            f"Unknown search strategy '{strat}'. Expected: grid, random, coordinate_descent, evolutionary"
        )

    def run_search(
        self,
        strategy: str,
        param_space: Sequence[ParamSpec],
        builder: CandidateBuilderFn | None,
        objective: ObjectiveFn,
        max_trials: int = 30,
        seed: int = 42,
        initial_params: ParamDict | None = None,
        max_rounds: int | None = None,
        shrink_factor: float = 0.5,
        population_size: int | None = None,
        generations: int | None = None,
        elite_count: int | None = None,
        mutation_rate: float = 0.4,
        cancel_event: threading.Event | None = None,
        on_trial: Callable[[TrialResult, TrialResult], None] | None = None,
        evaluate_baseline: bool = True,
        *,
        reactive_runner: ReactiveRunnerFn | None = None,
        default_team: int = 0,
        keep_base_commands: bool = True,
        prune_fn: PruneFn | None = None,
    ) -> OptimizationResult:
        if builder is None and reactive_runner is None:
            raise ValueError("run_search requires either `builder` or `reactive_runner`")
        if prune_fn is not None:
            self.prune_fn = prune_fn

        strat = strategy.strip().lower()
        t_start = time.perf_counter()
        self._trial_counter = 0
        self._cache.clear()

        trials: list[TrialResult] = []
        best: TrialResult | None = None
        cancelled = False
        baseline_score: float | None = None

        with self._trial_mode_guard():
            if evaluate_baseline:
                base_metrics = self.prepare_baseline(cancel_event=cancel_event)
                baseline_score = float(objective(base_metrics))
            else:
                st = self._get_state_lean()
                if self._movie_mode(st) != "PLAYBACK":
                    self.client.set_movie_mode("PLAYBACK")

            def _eval(p: ParamDict) -> TrialResult | None:
                nonlocal best, cancelled
                if self._is_cancelled(cancel_event):
                    cancelled = True
                    return None
                if len(trials) >= max_trials:
                    return None
                was_cached = _param_key(p) in self._cache
                if reactive_runner is not None:
                    res = self.evaluate_reactive_candidate(
                        p,
                        reactive_runner,
                        objective,
                        default_team=default_team,
                        keep_base_commands=keep_base_commands,
                        cancel_event=cancel_event,
                    )
                else:
                    assert builder is not None
                    res = self.evaluate_candidate(p, builder, objective, cancel_event=cancel_event)
                if not was_cached:
                    trials.append(res)
                    if best is None or res.score > best.score:
                        best = res
                    if on_trial is not None:
                        on_trial(res, best)
                cancelled = cancelled or self._is_cancelled(cancel_event)
                return res

            strat_cancelled = self._dispatch_search_strategy(
                strat,
                param_space,
                max_trials,
                seed,
                initial_params,
                max_rounds,
                shrink_factor,
                population_size,
                generations,
                elite_count,
                mutation_rate,
                trials,
                cancel_event,
                _eval,
            )
            cancelled = cancelled or strat_cancelled or self._is_cancelled(cancel_event)

        final_eval_tick = (
            best.metrics.tick
            if (self.eval_tick is None and best is not None)
            else (self.eval_tick if self.eval_tick is not None else self._effective_target_tick())
        )
        return OptimizationResult(
            strategy=strat,
            baseline_tick=self.baseline_tick,
            eval_tick=final_eval_tick,
            baseline_score=baseline_score,
            best=best,
            trials=trials,
            cancelled=cancelled,
            total_elapsed_s=time.perf_counter() - t_start,
        )

    def _search_grid(
        self,
        param_space: Sequence[ParamSpec],
        max_trials: int,
        trials: list[TrialResult],
        cancel_event: threading.Event | None,
        eval_fn: Callable[[ParamDict], TrialResult | None],
    ) -> None:
        axes = [spec.grid_values() for spec in param_space]
        names = [spec.name for spec in param_space]
        for combo in itertools.product(*axes):
            if len(trials) >= max_trials or (cancel_event is not None and cancel_event.is_set()):
                break
            eval_fn(dict(zip(names, combo, strict=True)))

    def _search_random(
        self,
        param_space: Sequence[ParamSpec],
        max_trials: int,
        seed: int,
        trials: list[TrialResult],
        cancel_event: threading.Event | None,
        eval_fn: Callable[[ParamDict], TrialResult | None],
    ) -> bool:
        rng = random.Random(int(seed))
        attempts = 0
        max_attempts = max(max_trials * 5, 50)
        while len(trials) < max_trials and attempts < max_attempts:
            if cancel_event is not None and cancel_event.is_set():
                return True
            attempts += 1
            p = {spec.name: spec.sample(rng) for spec in param_space}
            if _param_key(p) in self._cache:
                continue
            eval_fn(p)
        return False

    def _search_coordinate_descent(
        self,
        param_space: Sequence[ParamSpec],
        max_trials: int,
        seed: int,
        initial_params: ParamDict | None,
        max_rounds: int | None,
        shrink_factor: float,
        trials: list[TrialResult],
        cancel_event: threading.Event | None,
        eval_fn: Callable[[ParamDict], TrialResult | None],
    ) -> None:
        rng = random.Random(int(seed))
        auto_scale = max_rounds is None
        rounds_per_restart = max(1, int(max_rounds)) if max_rounds is not None else max(6, int(max_trials))
        current: ParamDict = (
            {spec.name: spec.clamp(initial_params.get(spec.name, spec.midpoint())) for spec in param_space}
            if initial_params
            else {spec.name: spec.midpoint() for spec in param_space}
        )
        cur_res = eval_fn(current)
        while cur_res is not None and len(trials) < max_trials and not self._is_cancelled(cancel_event):
            current, cur_res = self._coordinate_climb_from(
                param_space,
                current,
                cur_res,
                rounds_per_restart,
                shrink_factor,
                max_trials,
                trials,
                cancel_event,
                eval_fn,
            )
            if not auto_scale or len(trials) >= max_trials or self._is_cancelled(cancel_event):
                break
            next_start = self._sample_uncached(param_space, rng, max(30, len(param_space) * 15))
            if next_start is None:
                break
            current = next_start
            cur_res = eval_fn(current)

    def _coordinate_climb_from(
        self,
        param_space: Sequence[ParamSpec],
        current: ParamDict,
        cur_res: TrialResult,
        rounds_per_restart: int,
        shrink_factor: float,
        max_trials: int,
        trials: list[TrialResult],
        cancel_event: threading.Event | None,
        eval_fn: Callable[[ParamDict], TrialResult | None],
    ) -> tuple[ParamDict, TrialResult]:
        scale = 1.0
        for _ in range(rounds_per_restart):
            if len(trials) >= max_trials or self._is_cancelled(cancel_event):
                break
            current, cur_res, improved, evaluated_new = self._coordinate_step(
                param_space, current, cur_res, scale, max_trials, trials, cancel_event, eval_fn
            )
            if not improved:
                scale *= float(shrink_factor)
                if scale < 0.05 or evaluated_new == 0:
                    break
        return current, cur_res

    def _coordinate_step(
        self,
        param_space: Sequence[ParamSpec],
        current: ParamDict,
        cur_res: TrialResult,
        scale: float,
        max_trials: int,
        trials: list[TrialResult],
        cancel_event: threading.Event | None,
        eval_fn: Callable[[ParamDict], TrialResult | None],
    ) -> tuple[ParamDict, TrialResult, bool, int]:
        improved = False
        evaluated_new = 0
        for spec in param_space:
            if len(trials) >= max_trials or self._is_cancelled(cancel_event):
                break
            for nb_val in spec.neighbors(current[spec.name], scale=scale):
                if len(trials) >= max_trials or self._is_cancelled(cancel_event):
                    break
                cand = dict(current)
                cand[spec.name] = nb_val
                was_cached = _param_key(cand) in self._cache
                cand_res = eval_fn(cand)
                if not was_cached and cand_res is not None:
                    evaluated_new += 1
                if cand_res is not None and cand_res.score > cur_res.score:
                    current = cand
                    cur_res = cand_res
                    improved = True
        return current, cur_res, improved, evaluated_new

    def _sample_uncached(
        self, param_space: Sequence[ParamSpec], rng: random.Random, max_attempts: int
    ) -> ParamDict | None:
        for _ in range(max_attempts):
            cand = {spec.name: spec.sample(rng) for spec in param_space}
            if _param_key(cand) not in self._cache:
                return cand
        return None

    def _search_evolutionary(
        self,
        param_space: Sequence[ParamSpec],
        max_trials: int,
        seed: int,
        initial_params: ParamDict | None,
        population_size: int | None,
        generations: int | None,
        elite_count: int | None,
        mutation_rate: float,
        trials: list[TrialResult],
        cancel_event: threading.Event | None,
        eval_fn: Callable[[ParamDict], TrialResult | None],
    ) -> bool:
        rng = random.Random(int(seed))
        pop_size, elites, eff_generations = self._resolve_evo_hyperparams(
            max_trials, population_size, generations, elite_count
        )
        pop, cancelled = self._init_evo_population(
            param_space, initial_params, pop_size, max_trials, rng, trials, cancel_event, eval_fn
        )

        for _ in range(eff_generations):
            if len(trials) >= max_trials or cancelled or not pop:
                break
            pop.sort(key=lambda tr: tr.score, reverse=True)
            pop, gen_added, gen_cancelled = self._evolve_generation(
                param_space,
                pop[:elites],
                pop_size,
                mutation_rate,
                max_trials,
                rng,
                trials,
                cancel_event,
                eval_fn,
            )
            cancelled = cancelled or gen_cancelled
            if gen_added == 0:
                break
        return cancelled

    @staticmethod
    def _resolve_evo_hyperparams(
        max_trials: int,
        population_size: int | None,
        generations: int | None,
        elite_count: int | None,
    ) -> tuple[int, int, int]:
        if population_size is None:
            pop_size = max(4, min(20, int(round(math.sqrt(max(4, int(max_trials)) * 2.0)))))
            pop_size = min(pop_size, max(2, int(max_trials)))
        else:
            pop_size = max(2, int(population_size))
        if elite_count is None:
            elites = max(1, min(pop_size - 1, max(2, pop_size // 4)))
        else:
            elites = max(1, min(int(elite_count), pop_size - 1))
        if generations is None:
            offspring_per_gen = max(1, pop_size - elites)
            eff_generations = (
                max(4, int(math.ceil(max(0, int(max_trials) - pop_size) / float(offspring_per_gen))) + 2)
            )
        else:
            eff_generations = max(1, int(generations))
        return pop_size, elites, eff_generations

    def _init_evo_population(
        self,
        param_space: Sequence[ParamSpec],
        initial_params: ParamDict | None,
        pop_size: int,
        max_trials: int,
        rng: random.Random,
        trials: list[TrialResult],
        cancel_event: threading.Event | None,
        eval_fn: Callable[[ParamDict], TrialResult | None],
    ) -> tuple[list[TrialResult], bool]:
        pop: list[TrialResult] = []
        if initial_params:
            seed_p = {
                spec.name: spec.clamp(initial_params.get(spec.name, spec.midpoint()))
                for spec in param_space
            }
            r0 = eval_fn(seed_p)
            if r0 is not None:
                pop.append(r0)
        attempts = 0
        while len(pop) < pop_size and len(trials) < max_trials and attempts < pop_size * 5:
            if self._is_cancelled(cancel_event):
                return pop, True
            attempts += 1
            r = eval_fn({spec.name: spec.sample(rng) for spec in param_space})
            if r is not None and r not in pop:
                pop.append(r)
        return pop, False

    def _evolve_generation(
        self,
        param_space: Sequence[ParamSpec],
        parents: list[TrialResult],
        pop_size: int,
        mutation_rate: float,
        max_trials: int,
        rng: random.Random,
        trials: list[TrialResult],
        cancel_event: threading.Event | None,
        eval_fn: Callable[[ParamDict], TrialResult | None],
    ) -> tuple[list[TrialResult], int, bool]:
        next_pop: list[TrialResult] = list(parents)
        child_attempts = 0
        max_child_attempts = pop_size * 8
        gen_added = 0
        while len(next_pop) < pop_size and len(trials) < max_trials and child_attempts < max_child_attempts:
            if self._is_cancelled(cancel_event):
                return next_pop, gen_added, True
            child_attempts += 1
            child = (
                {spec.name: spec.sample(rng) for spec in param_space}
                if child_attempts > pop_size * 4
                else self._breed_child(param_space, parents, mutation_rate, rng)
            )
            if _param_key(child) in self._cache:
                continue
            r = eval_fn(child)
            if r is not None:
                next_pop.append(r)
                gen_added += 1
        return next_pop, gen_added, False

    @staticmethod
    def _breed_child(
        param_space: Sequence[ParamSpec],
        parents: list[TrialResult],
        mutation_rate: float,
        rng: random.Random,
    ) -> ParamDict:
        p1 = rng.choice(parents).params
        p2 = rng.choice(parents).params
        child: ParamDict = {}
        for spec in param_space:
            val = p1[spec.name] if rng.random() < 0.5 else p2[spec.name]
            if rng.random() < float(mutation_rate):
                nbs = spec.neighbors(val, scale=1.0)
                val = rng.choice(nbs) if nbs else spec.sample(rng)
            child[spec.name] = val
        return child

    @staticmethod
    def _is_cancelled(cancel_event: threading.Event | None) -> bool:
        return cancel_event is not None and cancel_event.is_set()


# ---------------------------------------------------------------------------
# Command-Line Runner (`python -m companion.optimizer`)
# ---------------------------------------------------------------------------


def _build_cli_parser() -> argparse.ArgumentParser:
    p = argparse.ArgumentParser(description="RW-TAS Automated Micro/Macro Optimization & Search Harness")
    p.add_argument("--host", default="127.0.0.1", help="RW-TAS IPC host (default: 127.0.0.1)")
    p.add_argument("--port", type=int, default=43980, help="RW-TAS IPC port (default: 43980)")
    p.add_argument("--movie", default="", help="Optional .rwtas movie file to load as baseline")
    p.add_argument("--cmd-index", type=int, default=0, help="Single command index to perturb (default: 0)")
    p.add_argument("--cmd-indices", default="", help="Comma-separated command indices/ranges (e.g. 0,2,5) overriding --cmd-index")
    p.add_argument("--workers", type=int, default=1, help="Number of parallel silent RW-TAS worker instances (default: 1)")
    p.add_argument("--arch", default="64", choices=["64", "32"], help="Worker JVM arch when --workers > 1 (default: 64)")
    p.add_argument("--base-port", type=int, default=44100, help="Starting IPC port for parallel workers (default: 44100)")
    p.add_argument("--baseline-tick", type=int, default=0, help="Baseline Greenzone tick (default: 0)")
    p.add_argument(
        "--eval-tick",
        type=int,
        default=0,
        help="Static evaluation tick (0 = Until Victory / Auto-Cutoff mode)",
    )
    p.add_argument(
        "--auto-cutoff",
        action="store_true",
        help="Dynamically prune slower trials at the best Victory tick found so far",
    )
    p.add_argument(
        "--max-eval-ticks",
        type=int,
        default=30000,
        help="Safety tick ceiling when --eval-tick=0 / Auto-Cutoff (default: 30000)",
    )
    p.add_argument(
        "--trial-timeout",
        type=float,
        default=45.0,
        help="Per-trial wall-clock safety timeout in seconds (default: 45.0)",
    )
    p.add_argument(
        "--strategy",
        default="coordinate_descent",
        choices=["grid", "random", "coordinate_descent", "evolutionary"],
    )
    p.add_argument(
        "--objective",
        default="combat_advantage",
        choices=["combat_advantage", "damage_dealt", "economy", "victory_igt", "move_closer"],
    )
    p.add_argument("--dt-range", type=int, default=5, help="Tick shift window +-dt (0 to disable)")
    p.add_argument("--dt-step", type=int, default=1, help="Tick shift step (default: 1)")
    p.add_argument("--dxy-range", type=float, default=0.0, help="XY offset window +-dxy (0 to disable)")
    p.add_argument("--dxy-step", type=float, default=20.0, help="XY offset step (default: 20.0)")
    p.add_argument("--target-x", type=float, default=0.0, help="Target X for move_closer objective")
    p.add_argument("--target-y", type=float, default=0.0, help="Target Y for move_closer objective")
    p.add_argument("--max-trials", type=int, default=25, help="Maximum trials to run (default: 25)")
    p.add_argument("--seed", type=int, default=42, help="Deterministic RNG seed (default: 42)")
    p.add_argument("--apply-best", action="store_true", help="Apply best candidate to live agent when done")
    p.add_argument("--save-best", default="", help="Optional .rwtas path to save the winning movie")
    p.add_argument("--report", default="", help="Optional JSON path to write full trial report")
    return p


def _collect_target_units(base_commands: Sequence[dict[str, Any]], cmd_indices: Sequence[int]) -> list[int]:
    target_units: list[int] = []
    for idx in cmd_indices:
        for uid in base_commands[idx].get("units", []):
            if int(uid) not in target_units:
                target_units.append(int(uid))
    return target_units


def _create_cli_runner(
    args: argparse.Namespace,
    base_commands: list[dict[str, Any]],
    header: dict[str, Any],
    client: RwTasClient | None,
    auto_cutoff: bool,
) -> tuple[Any, RwTasClient | None, Any]:
    from .launcher import load_launcher_config
    from .parallel_optimizer import ParallelTasOptimizer, ParallelWorkerPool

    workers = max(1, int(args.workers))
    if workers > 1:
        lcfg = load_launcher_config(auto_detect=True)
        lcfg.arch = args.arch
        map_path = str(header.get("mapPath") or "")
        if not map_path and client is not None:
            map_path = str(client.get_state().get("mapPath") or "")
        fixed_seed = int(header["initialSeed"]) if "initialSeed" in header else None
        ai_diff_raw = header.get("aiDifficulty")
        ai_difficulty = int(ai_diff_raw) if ai_diff_raw is not None else None
        pool = ParallelWorkerPool(
            worker_count=workers,
            launcher_config=lcfg,
            map_path=map_path,
            fixed_seed=fixed_seed,
            ai_difficulty=ai_difficulty,
            base_port=args.base_port,
        )
        worker_clients = pool.start()
        runner: Any = ParallelTasOptimizer(
            clients=worker_clients,
            base_commands=base_commands,
            baseline_tick=args.baseline_tick,
            eval_tick=args.eval_tick if args.eval_tick > 0 else None,
            seek_timeout_s=args.trial_timeout,
            stop_on_victory=(args.objective == "victory_igt" or auto_cutoff),
            auto_cutoff=auto_cutoff,
            max_eval_ticks=args.max_eval_ticks,
        )
        return runner, client, pool

    if client is None:
        client = RwTasClient(host=args.host, port=args.port)
        client.connect(timeout=5.0)
    runner = TasOptimizer(
        client=client,
        base_commands=base_commands,
        baseline_tick=args.baseline_tick,
        eval_tick=args.eval_tick if args.eval_tick > 0 else None,
        seek_timeout_s=args.trial_timeout,
        stop_on_victory=(args.objective == "victory_igt" or auto_cutoff),
        auto_cutoff=auto_cutoff,
        max_eval_ticks=args.max_eval_ticks,
    )
    return runner, client, None


def main(argv: Sequence[str] | None = None) -> int:
    args = _build_cli_parser().parse_args(argv)
    workers = max(1, int(args.workers))
    client: RwTasClient | None = None
    pool: Any = None
    try:
        if args.movie:
            loaded = load_rwtas_file(args.movie)
            base_commands = list(loaded.commands)
            header = dict(loaded.header)
        else:
            client = RwTasClient(host=args.host, port=args.port)
            client.connect(timeout=5.0)
            mv = client.get_movie()
            base_commands = list(mv.get("commands", []))
            header = dict(mv.get("header") or {})

        if not base_commands:
            raise RuntimeError("No baseline commands available (load a .rwtas movie or record commands first)")

        idx_spec = args.cmd_indices.strip() if args.cmd_indices.strip() else str(args.cmd_index)
        cmd_indices = parse_command_indices(idx_spec, len(base_commands))
        space, builder = make_multi_command_perturbation_builder(
            cmd_indices,
            dt_range=args.dt_range,
            dt_step=max(1, args.dt_step),
            dxy_range=args.dxy_range,
            dxy_step=args.dxy_step,
            base_commands=base_commands,
        )
        if not space:
            raise RuntimeError("Parameter space is empty (set --dt-range > 0 or --dxy-range > 0)")

        min_modified = min(
            max(0, int(base_commands[i].get("tick", 0)) - max(0, int(args.dt_range)))
            for i in cmd_indices
        )
        if args.baseline_tick > min_modified:
            args.baseline_tick = min_modified

        auto_cutoff = bool(args.auto_cutoff or args.eval_tick <= 0)
        runner, client, pool = _create_cli_runner(args, base_commands, header, client, auto_cutoff)
        trial_ctx: contextlib.AbstractContextManager[Any] = (
            runner._trial_mode_guard() if isinstance(runner, TasOptimizer) else contextlib.nullcontext()
        )
        with trial_ctx:
            base_metrics = runner.prepare_baseline()
            objective = make_builtin_objective(
                args.objective,
                baseline_enemy_hp=base_metrics.enemy_hp,
                unit_ids=_collect_target_units(base_commands, cmd_indices),
                target_x=args.target_x,
                target_y=args.target_y,
            )
            base_score = float(objective(base_metrics))
            mode_tag = (
                f"Auto-Cutoff (bestVictory=T{base_metrics.tick})"
                if (auto_cutoff and base_metrics.victory)
                else (f"Auto-Cutoff (cap=+{args.max_eval_ticks}t)" if auto_cutoff else f"T{args.eval_tick}")
            )
            print(
                f"[OPT] Baseline @{mode_tag} (workers={workers}, cmds={cmd_indices}): score={base_score:.3f} "
                f"tick=T{base_metrics.tick} victory={base_metrics.victory} "
                f"(playerHp={base_metrics.player_hp:.1f} enemyHp={base_metrics.enemy_hp:.1f} "
                f"credits={base_metrics.player_credits:.1f})"
            )

            def _on_trial(tr: TrialResult, best: TrialResult) -> None:
                mark = "*" if tr.trial_index == best.trial_index else " "
                flags = " [WIN]" if tr.metrics.victory else (" [PRUNED]" if tr.metrics.pruned_at_cutoff else (" [TIMEOUT]" if tr.metrics.timed_out else ""))
                print(
                    f"[OPT] {mark} Trial #{tr.trial_index:02d}: score={tr.score:.3f} @T{tr.metrics.tick}{flags} "
                    f"params={tr.params} ({tr.elapsed_ms:.0f} ms)"
                )

            res = runner.run_search(
                strategy=args.strategy,
                param_space=space,
                builder=builder,
                objective=objective,
                max_trials=args.max_trials,
                seed=args.seed,
                on_trial=_on_trial,
                evaluate_baseline=False,
            )
        res.baseline_score = base_score
        if res.best is not None:
            print(
                f"[OPT] BEST: score={res.best.score:.3f} (delta={res.best.score - base_score:+.3f}) "
                f"params={res.best.params} in {len(res.trials)} trial(s) ({res.total_elapsed_s:.2f}s)"
            )
            if args.apply_best and client is not None and client.connected:
                client.replace_all_commands(res.best.commands, increment_rerecord=True, auto_resync=True)
                print("[OPT] Applied best candidate to live agent.")
            if args.save_best:
                save_rwtas_file(args.save_best, RwtasMovie(header=header, commands=res.best.commands))
                print(f"[OPT] Saved winning movie -> {args.save_best}")
        if args.report:
            res.save_report(args.report)
            print(f"[OPT] Saved report -> {args.report}")
        return 0
    finally:
        if pool is not None:
            pool.stop()
        if client is not None:
            client.close()


if __name__ == "__main__":
    raise SystemExit(main())
