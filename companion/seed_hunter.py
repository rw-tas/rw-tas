"""Parallel Seed Hunter & AI-Weakness Sweeper for RW-TAS (v1.3 Pillar 3).

Sweeps deterministic initial RNG seeds (`l.bJ` / `TasRng`) across 1..N silent RW-TAS
workers, scores each seed via built-in or custom objectives (including `obj_ai_weakness`
driven by live `memory.ai` brain telemetry), ranks seeds, exports JSON reports, and
applies winning seeds cleanly at Tick 0.

Zero third-party dependencies — pure Python 3.10+ standard library.
"""

from __future__ import annotations

import argparse
import contextlib
import copy
import json
import queue
import random
import re
import threading
import time
from collections.abc import Callable, Iterator, Sequence
from concurrent.futures import Future, ThreadPoolExecutor, as_completed
from dataclasses import dataclass
from pathlib import Path
from typing import Any

from .launcher import load_launcher_config
from .logging_setup import get_companion_logger
from .optimizer import (
    EvalMetrics,
    ObjectiveFn,
    TasClientProtocol,
    make_builtin_objective,
    obj_combat_advantage,
    obj_economy,
    obj_victory_igt,
)
from .parallel_optimizer import ParallelWorkerPool
from .rwtas_client import RwTasClient
from .rwtas_format import RwtasMovie, load_rwtas_file, save_rwtas_file
from .scripting import run_reactive_compile_source, validate_script_source

_LOG = get_companion_logger("seed_hunter")

SEED_OBJECTIVES: tuple[str, ...] = (
    "victory_igt",
    "combat_advantage",
    "economy",
    "ai_weakness",
)

_RANGE_RE = re.compile(r"^(-?\d+)\s*(?:\.\.|-)\s*(-?\d+)$")
_RANDOM_RE = re.compile(r"^random\s*:\s*(\d+)$", re.IGNORECASE)


# ---------------------------------------------------------------------------
# Seed Spec Parsing & AI-Weakness Objective
# ---------------------------------------------------------------------------


def _expand_seed_token(
    token: str,
    spec: str,
    rng: random.Random,
    seen: set[int],
    out: list[int],
) -> None:
    def _add(val: int) -> None:
        if val not in seen:
            seen.add(val)
            out.append(val)

    m_rand = _RANDOM_RE.match(token)
    if m_rand:
        count = int(m_rand.group(1))
        if count <= 0:
            raise ValueError("random:<N> requires N >= 1")
        if count > 100_000:
            raise ValueError("random:<N> count exceeds safety cap (100,000)")
        added = 0
        while added < count:
            cand = rng.randint(1, 2_147_483_647)
            if cand not in seen:
                _add(cand)
                added += 1
        return

    m_range = _RANGE_RE.match(token)
    if m_range:
        lo = int(m_range.group(1))
        hi = int(m_range.group(2))
        if hi < lo:
            lo, hi = hi, lo
        if (hi - lo + 1) > 100_000:
            raise ValueError(f"Seed range '{token}' exceeds safety cap (100,000 seeds)")
        for val in range(lo, hi + 1):
            _add(val)
        return

    try:
        _add(int(token))
    except ValueError as exc:
        raise ValueError(f"Invalid seed token '{token}' in spec '{spec}'") from exc


def parse_seed_spec(
    spec: str,
    *,
    sample_count: int = 0,
    sample_rng_seed: int = 1337,
) -> list[int]:
    """Parses seed specifications into an ordered, deduplicated list of integer seeds.

    Supported formats (may be comma-combined):
    - `"100..150"` or `"100-150"`: inclusive integer range
    - `"1, 5, 42"`: explicit seed list
    - `"random:50"`: 50 deterministic random positive 31-bit seeds (seeded by `sample_rng_seed`)
    """
    raw = str(spec or "").strip()
    if not raw:
        raise ValueError("Seed spec must not be empty (examples: '100..150', '1, 5, 42', 'random:50').")

    rng = random.Random(int(sample_rng_seed))
    seeds: list[int] = []
    seen: set[int] = set()
    for part in raw.split(","):
        token = part.strip()
        if token:
            _expand_seed_token(token, spec, rng, seen, seeds)

    if not seeds:
        raise ValueError(f"No valid seeds parsed from '{spec}'")

    if sample_count > 0 and sample_count < len(seeds):
        sample_rng = random.Random(int(sample_rng_seed))
        return sample_rng.sample(seeds, int(sample_count))
    return seeds


def summarize_ai_state(ai_data: dict[str, Any] | None, player_team: int = 0) -> str:
    """Formats a compact single-line summary of enemy `memory.ai` brain telemetry."""
    if not isinstance(ai_data, dict):
        return "no AI"
    raw_teams = ai_data.get("aiTeams")
    if not isinstance(raw_teams, list) or not raw_teams:
        return "no AI"

    enemy_ais = [t for t in raw_teams if isinstance(t, dict) and int(t.get("teamId", -1)) != int(player_team)]
    if not enemy_ais:
        return "no enemy AI"

    total_credits = 0.0
    total_zones = 0
    total_idle = 0
    atk_active = 0
    atk_total = 0
    atk_members = 0
    drop_ready = 0
    defeated_cnt = 0

    for ai_team in enemy_ais:
        total_credits += float(ai_team.get("credits", 0.0))
        if ai_team.get("defeated"):
            defeated_cnt += 1
        zones = ai_team.get("baseZones") or []
        total_zones += len(zones)
        for z in zones:
            if isinstance(z, dict):
                total_idle += int(z.get("idleBuilders", 0))
        groups = ai_team.get("attackGroups") or []
        atk_total += len(groups)
        for g in groups:
            if isinstance(g, dict):
                if g.get("attacking"):
                    atk_active += 1
                atk_members += int(g.get("memberCount", len(g.get("memberUnitIds") or [])))
        transports = ai_team.get("transportGroups") or []
        for tr in transports:
            if isinstance(tr, dict) and tr.get("ready"):
                drop_ready += 1

    parts = [
        f"AIx{len(enemy_ais)}",
        f"cr={total_credits:.0f}",
        f"z={total_zones}(idle={total_idle})",
        f"atk={atk_active}/{atk_total}(u={atk_members})",
    ]
    if drop_ready > 0:
        parts.append(f"drop={drop_ready}")
    if defeated_cnt > 0:
        parts.append(f"def={defeated_cnt}")
    return " ".join(parts)


def _score_single_ai_team_weakness(
    ai_team: dict[str, Any],
    *,
    enemy_credits_weight: float,
    attack_group_penalty: float,
    idle_builder_bonus: float,
) -> float:
    delta = 0.0
    if ai_team.get("defeated"):
        delta += 5000.0
    delta -= float(ai_team.get("credits", 0.0)) * enemy_credits_weight
    delta += float(ai_team.get("startDelay", 0.0)) * 2.0
    delta += float(ai_team.get("stratCooldown", 0.0)) * 1.0
    for z in ai_team.get("baseZones") or []:
        if not isinstance(z, dict):
            continue
        delta += float(z.get("idleBuilders", 0)) * idle_builder_bonus
        delta += float(z.get("buildDelay", 0.0)) * 1.5
        unaff = int(z.get("unaffordablePrice", 0))
        if unaff > 0:
            delta += min(unaff, 5000) * 0.08
        if z.get("underAttack"):
            delta += 100.0
    for g in ai_team.get("attackGroups") or []:
        if not isinstance(g, dict):
            continue
        if g.get("attacking"):
            delta -= attack_group_penalty
        members = int(g.get("memberCount", len(g.get("memberUnitIds") or [])))
        delta -= members * 40.0
        delta += float(g.get("waitTimer", 0.0)) * 0.5
        delta += float(g.get("stageTimer", 0.0)) * 0.5
    for tr in ai_team.get("transportGroups") or []:
        if isinstance(tr, dict) and tr.get("ready"):
            delta -= 250.0
    return delta


def obj_ai_weakness(
    *,
    enemy_credits_weight: float = 0.15,
    attack_group_penalty: float = 350.0,
    idle_builder_bonus: float = 120.0,
    hp_weight: float = 0.5,
    unit_penalty: float = 150.0,
) -> ObjectiveFn:
    """Scores seeds higher when enemy AI is slower, poorer, stalled, or passive (from `m.ai` + units)."""
    c_w = float(enemy_credits_weight)
    atk_p = float(attack_group_penalty)
    idle_b = float(idle_builder_bonus)
    hp_w = float(hp_weight)
    unit_p = float(unit_penalty)

    def _score(m: EvalMetrics) -> float:
        if m.victory:
            return 1_000_000.0 - float(m.igt_ms)
        if m.defeat:
            return -1_000_000.0

        score = (
            -m.enemy_hp * hp_w
            - m.enemy_alive * unit_p
            + m.player_hp * 0.25
            + m.player_credits * 0.1
        )
        raw_teams = m.ai.get("aiTeams") if isinstance(m.ai, dict) else None
        if not isinstance(raw_teams, list):
            return score

        for ai_team in raw_teams:
            if isinstance(ai_team, dict) and int(ai_team.get("teamId", -1)) != m.player_team:
                score += _score_single_ai_team_weakness(
                    ai_team,
                    enemy_credits_weight=c_w,
                    attack_group_penalty=atk_p,
                    idle_builder_bonus=idle_b,
                )
        return score

    return _score


def make_seed_objective(
    name: str,
    **kwargs: Any,
) -> ObjectiveFn:
    """Builds a seed-hunting objective function by name (`victory_igt`, `combat_advantage`, `economy`, `ai_weakness`)."""
    key = str(name or "").strip().lower()
    if key in ("ai_weakness", "weakness", "ai"):
        return obj_ai_weakness(**kwargs)
    if key in ("victory_igt", "victory", "igt"):
        return obj_victory_igt()
    if key in ("combat_advantage", "combat", "dps_net"):
        return obj_combat_advantage(**kwargs)
    if key in ("economy", "credits", "econ"):
        return obj_economy(**kwargs)
    return make_builtin_objective(key, **kwargs)


# ---------------------------------------------------------------------------
# Seed Trial & Hunt Result Data Models
# ---------------------------------------------------------------------------


@dataclass
class SeedTrialResult:
    seed: int
    score: float
    tick: int
    igt_ms: int
    victory: bool
    defeat: bool
    player_credits: float
    player_alive: int
    enemy_alive: int
    player_hp: float
    enemy_hp: float
    ai_summary: str
    eval_elapsed_ms: float = 0.0
    timed_out: bool = False
    pruned_at_cutoff: bool = False
    error: str = ""
    metrics: EvalMetrics | None = None

    def to_dict(self) -> dict[str, Any]:
        return {
            "seed": int(self.seed),
            "score": round(float(self.score), 6),
            "tick": int(self.tick),
            "igtMs": int(self.igt_ms),
            "victory": bool(self.victory),
            "defeat": bool(self.defeat),
            "playerCredits": round(float(self.player_credits), 2),
            "playerAlive": int(self.player_alive),
            "enemyAlive": int(self.enemy_alive),
            "playerHp": round(float(self.player_hp), 2),
            "enemyHp": round(float(self.enemy_hp), 2),
            "aiSummary": str(self.ai_summary),
            "evalElapsedMs": round(float(self.eval_elapsed_ms), 2),
            "timedOut": bool(self.timed_out),
            "prunedAtCutoff": bool(self.pruned_at_cutoff),
            "error": str(self.error),
        }


@dataclass
class SeedHuntResult:
    seeds_tested: int
    objective_name: str
    eval_tick: int
    auto_cutoff: bool
    elapsed_s: float
    cancelled: bool
    best: SeedTrialResult | None
    results: list[SeedTrialResult]

    def save_report(self, path: str | Path) -> Path:
        p = Path(path)
        p.parent.mkdir(parents=True, exist_ok=True)
        payload = {
            "seedsTested": int(self.seeds_tested),
            "objective": str(self.objective_name),
            "evalTick": int(self.eval_tick),
            "autoCutoff": bool(self.auto_cutoff),
            "elapsedSeconds": round(float(self.elapsed_s), 3),
            "cancelled": bool(self.cancelled),
            "best": self.best.to_dict() if self.best is not None else None,
            "results": [r.to_dict() for r in self.results],
        }
        p.write_text(json.dumps(payload, indent=2), encoding="utf-8")
        return p


# ---------------------------------------------------------------------------
# Seed Hunter Engine
# ---------------------------------------------------------------------------


def _is_seeking(state: dict[str, Any]) -> bool:
    sk = state.get("seeking")
    if isinstance(sk, dict):
        return bool(sk.get("active", False))
    return bool(sk)


def _movie_mode(state: dict[str, Any]) -> str:
    mv = state.get("movie")
    if isinstance(mv, dict) and "mode" in mv:
        return str(mv.get("mode", "OFF"))
    return str(state.get("movieMode", "OFF"))


def _get_state_lean(cli: Any) -> dict[str, Any]:
    fn: Any = cli.get_state
    try:
        return dict(fn(include_greenzone_ticks=False))
    except TypeError:
        return dict(fn())


def _set_trial_mode_if_supported(cli: Any, enabled: bool) -> bool:
    fn = getattr(cli, "set_trial_mode", None)
    if not callable(fn):
        return False
    try:
        fn(bool(enabled))
        return True
    except Exception:
        _LOG.debug("set_trial_mode(%s) failed or unsupported", enabled, exc_info=True)
        return False


@contextlib.contextmanager
def _trial_mode_guard(cli: Any) -> Iterator[None]:
    active = _set_trial_mode_if_supported(cli, True)
    try:
        yield
    finally:
        if active:
            _set_trial_mode_if_supported(cli, False)


def _rewind_client_to_t0(client: Any, timeout_s: float = 15.0, poll_s: float = 0.01) -> None:
    rewind_fn = getattr(client, "rewind_tick_zero", None)
    if callable(rewind_fn):
        rewind_fn()
        return
    seek_fn = getattr(client, "seek_to_tick", None)
    if callable(seek_fn):
        try:
            seek_fn(0, force_reload=True, reload_before_tick=0, stop_on_outcome=False)
        except TypeError:
            seek_fn(0, force_reload=True, reload_before_tick=0)
        deadline = time.monotonic() + max(1.0, float(timeout_s))
        while time.monotonic() < deadline:
            st = _get_state_lean(client)
            if not _is_seeking(st) and int(st.get("tick", 0)) == 0:
                return
            if poll_s > 0.0:
                time.sleep(poll_s)


def _replace_with_seed(
    client: Any,
    commands: list[dict[str, Any]],
    *,
    seed: int,
    ai_difficulty: int | None = None,
    auto_resync: bool = False,
) -> dict[str, Any]:
    rep_fn: Any = client.replace_all_commands
    kwargs: dict[str, Any] = {
        "increment_rerecord": False,
        "auto_resync": bool(auto_resync),
        "initial_seed": int(seed),
    }
    if ai_difficulty is not None:
        kwargs["ai_difficulty"] = int(ai_difficulty)
    try:
        res = rep_fn(commands, **kwargs)
    except TypeError:
        res = rep_fn(commands, increment_rerecord=False, auto_resync=bool(auto_resync))
    return dict(res) if isinstance(res, dict) else {"ok": True}


class SeedHunter:
    """Evaluates and ranks initial RNG seeds across single or multiple parallel RW-TAS clients."""

    def __init__(
        self,
        *,
        client: TasClientProtocol | None = None,
        worker_clients: Sequence[TasClientProtocol] | None = None,
        base_commands: Sequence[dict[str, Any]] = (),
        eval_tick: int = 1800,
        objective: ObjectiveFn | str = "ai_weakness",
        auto_cutoff: bool = False,
        max_eval_ticks: int = 30000,
        trial_timeout_s: float = 45.0,
        ai_difficulty: int | None = None,
        reactive_script_source: str | None = None,
        default_team: int = 0,
        poll_interval_s: float = 0.02,
    ) -> None:
        if worker_clients is not None and len(worker_clients) > 0:
            self._clients: list[TasClientProtocol] = list(worker_clients)
        elif client is not None:
            self._clients = [client]
        else:
            raise ValueError("SeedHunter requires either `client` or non-empty `worker_clients`.")

        self.base_commands: list[dict[str, Any]] = copy.deepcopy(list(base_commands))
        self.max_eval_ticks = max(1, int(max_eval_ticks))
        raw_eval = int(eval_tick)
        if raw_eval <= 0:
            self.eval_tick = self.max_eval_ticks
            self.auto_cutoff = True
        else:
            self.eval_tick = raw_eval
            self.auto_cutoff = bool(auto_cutoff)

        if isinstance(objective, str):
            self.objective_name = objective.strip().lower()
            self.objective_fn = make_seed_objective(self.objective_name)
        else:
            self.objective_name = getattr(objective, "__name__", "custom")
            self.objective_fn = objective

        self.trial_timeout_s = max(1.0, float(trial_timeout_s))
        self.ai_difficulty = int(ai_difficulty) if ai_difficulty is not None else None
        self.reactive_script_source: str | None = (
            str(reactive_script_source) if reactive_script_source else None
        )
        if self.reactive_script_source is not None:
            validate_script_source(self.reactive_script_source)
        self.default_team = int(default_team)
        self.poll_interval_s = max(0.0, float(poll_interval_s))
        self.stop_on_outcome = bool(self.auto_cutoff or self.objective_name in ("victory_igt", "victory", "igt"))

        self._lock = threading.Lock()
        self._best_victory_tick: int | None = None

    @staticmethod
    def apply_seed(
        client: Any,
        seed: int,
        *,
        commands: Sequence[dict[str, Any]] | None = None,
        auto_resync: bool = False,
    ) -> dict[str, Any]:
        """Rewinds to Tick 0 and applies `initialSeed=seed` via `movie.replaceAll` so RW re-seeds `l.bJ` & `TasRng`."""
        prev_tick = 0
        if auto_resync:
            with contextlib.suppress(Exception):
                prev_tick = int(client.get_state().get("tick", 0))

        if commands is None:
            get_mv = getattr(client, "get_movie", None)
            cmd_list = list(get_mv().get("commands", [])) if callable(get_mv) else []
        else:
            cmd_list = copy.deepcopy(list(commands))

        _rewind_client_to_t0(client)
        res = _replace_with_seed(client, cmd_list, seed=int(seed), auto_resync=bool(auto_resync))
        if auto_resync and prev_tick > 0:
            seek_fn = getattr(client, "seek_to_tick", None)
            if callable(seek_fn):
                with contextlib.suppress(Exception):
                    seek_fn(prev_tick, force_reload=False)
        return res

    def _effective_target_tick(self) -> int:
        with self._lock:
            if self.auto_cutoff and self._best_victory_tick is not None:
                return min(self.eval_tick, self._best_victory_tick)
            return self.eval_tick

    def _wait_seek(
        self,
        cli: TasClientProtocol,
        target_tick: int,
        cancel_event: threading.Event | None,
    ) -> tuple[dict[str, Any], bool]:
        deadline = time.monotonic() + self.trial_timeout_s
        while time.monotonic() < deadline:
            if cancel_event is not None and cancel_event.is_set():
                cancel_fn = getattr(cli, "cancel_seek", None)
                if callable(cancel_fn):
                    with contextlib.suppress(Exception):
                        cancel_fn()
                return _get_state_lean(cli), False
            st = _get_state_lean(cli)
            if st.get("modalOpen"):
                dm = getattr(cli, "dismiss_modal", None)
                if callable(dm):
                    with contextlib.suppress(Exception):
                        dm()
            if self.stop_on_outcome and (st.get("victory") or st.get("defeat")):
                if _is_seeking(st):
                    cancel_fn = getattr(cli, "cancel_seek", None)
                    if callable(cancel_fn):
                        with contextlib.suppress(Exception):
                            cancel_fn()
                return st, False
            if not _is_seeking(st) and int(st.get("tick", -1)) >= target_tick:
                return st, False
            if self.poll_interval_s > 0.0:
                time.sleep(self.poll_interval_s)
        cancel_fn = getattr(cli, "cancel_seek", None)
        if callable(cancel_fn):
            with contextlib.suppress(Exception):
                cancel_fn()
        return _get_state_lean(cli), True

    def _capture_seed_metrics(
        self,
        cli: TasClientProtocol,
        st: dict[str, Any],
        elapsed_ms: float,
    ) -> tuple[EvalMetrics, dict[str, Any]]:
        get_u: Any = cli.get_units
        try:
            units = list(get_u(limit=1000, exclude_trees=True).get("units", []))
        except TypeError:
            units = list(get_u(limit=1000).get("units", []))
        teams = list(cli.get_teams().get("teams", []))
        ai_data: dict[str, Any] = {}
        get_ai = getattr(cli, "get_ai", None)
        if callable(get_ai):
            with contextlib.suppress(Exception):
                raw_ai = get_ai()
                if isinstance(raw_ai, dict):
                    ai_data = raw_ai
        metrics = EvalMetrics.from_live_telemetry(
            state=st,
            units=units,
            teams=teams,
            player_team=self.default_team,
            eval_elapsed_ms=elapsed_ms,
            ai=ai_data,
        )
        return metrics, ai_data

    def _evaluate_one_seed(
        self,
        cli: TasClientProtocol,
        seed: int,
        cancel_event: threading.Event | None,
    ) -> SeedTrialResult:
        t0 = time.perf_counter()
        target = self._effective_target_tick()
        with self._lock:
            had_cutoff = bool(
                self.auto_cutoff and self._best_victory_tick is not None and target == self._best_victory_tick
            )

        try:
            dm = getattr(cli, "dismiss_modal", None)
            if callable(dm):
                with contextlib.suppress(Exception):
                    dm()
            st0 = _get_state_lean(cli)
            if _movie_mode(st0) != "PLAYBACK":
                cli.set_movie_mode("PLAYBACK")

            # Rewind to Tick 0 FIRST so Java's replaceAll(initialSeed=seed) re-seeds l.bJ, TasRng, and T0 anchor.
            _rewind_client_to_t0(cli, timeout_s=self.trial_timeout_s, poll_s=self.poll_interval_s)
            _replace_with_seed(
                cli,
                copy.deepcopy(self.base_commands),
                seed=int(seed),
                ai_difficulty=self.ai_difficulty,
                auto_resync=False,
            )

            timed_out = False
            if self.reactive_script_source is not None:
                ok, out_txt, _compiled = run_reactive_compile_source(
                    self.reactive_script_source,
                    cli,
                    base_commands=None,
                    start_tick=None,
                    default_team=self.default_team,
                    seed=int(seed),
                    max_live_ticks=target,
                    timeout_s=self.trial_timeout_s,
                    cancel_event=cancel_event,
                )
                if not ok:
                    raise RuntimeError(out_txt.strip() or "Reactive script failed")
                st = _get_state_lean(cli)
                cur_tick = int(st.get("tick", 0))
                if (
                    cur_tick < target
                    and not (cancel_event is not None and cancel_event.is_set())
                    and not (self.stop_on_outcome and (st.get("victory") or st.get("defeat")))
                ):
                    seek_fn: Any = cli.seek_to_tick
                    try:
                        seek_fn(target, force_reload=False, stop_on_outcome=self.stop_on_outcome)
                    except TypeError:
                        seek_fn(target, force_reload=False)
                    st, timed_out = self._wait_seek(cli, target, cancel_event)
            else:
                seek_fn = cli.seek_to_tick
                try:
                    seek_fn(target, force_reload=False, stop_on_outcome=self.stop_on_outcome)
                except TypeError:
                    seek_fn(target, force_reload=False)
                st, timed_out = self._wait_seek(cli, target, cancel_event)

            elapsed_ms = (time.perf_counter() - t0) * 1000.0
            metrics, ai_data = self._capture_seed_metrics(cli, st, elapsed_ms)
            metrics.timed_out = timed_out
            metrics.pruned_at_cutoff = bool(
                had_cutoff and not metrics.victory and not timed_out and metrics.tick >= target
            )
            if self.auto_cutoff and metrics.victory:
                with self._lock:
                    if self._best_victory_tick is None or metrics.tick < self._best_victory_tick:
                        self._best_victory_tick = metrics.tick

            score = float(self.objective_fn(metrics))
            ai_summary = summarize_ai_state(ai_data, player_team=metrics.player_team)
            return SeedTrialResult(
                seed=int(seed),
                score=score,
                tick=metrics.tick,
                igt_ms=metrics.igt_ms,
                victory=metrics.victory,
                defeat=metrics.defeat,
                player_credits=metrics.player_credits,
                player_alive=metrics.player_alive,
                enemy_alive=metrics.enemy_alive,
                player_hp=metrics.player_hp,
                enemy_hp=metrics.enemy_hp,
                ai_summary=ai_summary,
                eval_elapsed_ms=elapsed_ms,
                timed_out=metrics.timed_out,
                pruned_at_cutoff=metrics.pruned_at_cutoff,
                error="",
                metrics=metrics,
            )
        except Exception as exc:
            elapsed_ms = (time.perf_counter() - t0) * 1000.0
            return SeedTrialResult(
                seed=int(seed),
                score=float("-inf"),
                tick=0,
                igt_ms=0,
                victory=False,
                defeat=False,
                player_credits=0.0,
                player_alive=0,
                enemy_alive=0,
                player_hp=0.0,
                enemy_hp=0.0,
                ai_summary="error",
                eval_elapsed_ms=elapsed_ms,
                error=str(exc),
                metrics=None,
            )

    def run(
        self,
        seeds: Sequence[int] | str,
        *,
        cancel_event: threading.Event | None = None,
        on_result: Callable[[SeedTrialResult, SeedTrialResult | None, int, int], None] | None = None,
    ) -> SeedHuntResult:
        """Evaluates all `seeds` across available worker clients and returns results sorted descending by score."""
        seed_list = parse_seed_spec(seeds) if isinstance(seeds, str) else [int(s) for s in seeds]
        if not seed_list:
            raise ValueError("SeedHunter.run requires at least one seed")

        t_start = time.perf_counter()
        self._best_victory_tick = None
        total = len(seed_list)
        results: list[SeedTrialResult] = []
        best_box: list[SeedTrialResult | None] = [None]
        done_count = 0

        worker_q: queue.Queue[TasClientProtocol] = queue.Queue()
        for c in self._clients:
            worker_q.put(c)

        def _worker_task(s: int) -> SeedTrialResult | None:
            nonlocal done_count
            if cancel_event is not None and cancel_event.is_set():
                return None
            cli = worker_q.get()
            try:
                if cancel_event is not None and cancel_event.is_set():
                    return None
                trial = self._evaluate_one_seed(cli, s, cancel_event)
                with self._lock:
                    results.append(trial)
                    done_count += 1
                    if not trial.error and (best_box[0] is None or trial.score > best_box[0].score):
                        best_box[0] = trial
                    best_now = best_box[0]
                    cur_done = done_count
                if on_result is not None:
                    on_result(trial, best_now, cur_done, total)
                return trial
            finally:
                worker_q.put(cli)

        if len(self._clients) == 1:
            with _trial_mode_guard(self._clients[0]):
                for s in seed_list:
                    if cancel_event is not None and cancel_event.is_set():
                        break
                    _worker_task(s)
        else:
            with ThreadPoolExecutor(max_workers=len(self._clients)) as pool:
                futs: list[Future[SeedTrialResult | None]] = [pool.submit(_worker_task, s) for s in seed_list]
                for fut in as_completed(futs):
                    fut.result()

        results.sort(key=lambda r: (r.error == "", r.score, -r.seed), reverse=True)
        best = next((r for r in results if not r.error), None)
        cancelled = bool(cancel_event is not None and cancel_event.is_set())
        return SeedHuntResult(
            seeds_tested=len(results),
            objective_name=self.objective_name,
            eval_tick=self.eval_tick,
            auto_cutoff=self.auto_cutoff,
            elapsed_s=time.perf_counter() - t_start,
            cancelled=cancelled,
            best=best,
            results=results,
        )


# ---------------------------------------------------------------------------
# Command-Line Runner (`python -m companion.seed_hunter`)
# ---------------------------------------------------------------------------


def _build_cli_parser() -> argparse.ArgumentParser:
    p = argparse.ArgumentParser(description="RW-TAS Parallel Seed Hunter & AI-Weakness Sweeper")
    p.add_argument("--host", default="127.0.0.1", help="RW-TAS IPC host (default: 127.0.0.1)")
    p.add_argument("--port", type=int, default=43980, help="RW-TAS IPC port (default: 43980)")
    p.add_argument(
        "--seeds",
        default="1..20",
        help="Seed spec: '100..150', '100-150', '1,5,42', or 'random:50' (default: 1..20)",
    )
    p.add_argument("--sample-count", type=int, default=0, help="Optional deterministic subsample size")
    p.add_argument("--sample-seed", type=int, default=1337, help="RNG seed for random:N / subsampling")
    p.add_argument(
        "--objective",
        default="ai_weakness",
        choices=list(SEED_OBJECTIVES),
        help="Ranking objective (default: ai_weakness)",
    )
    p.add_argument("--eval-tick", type=int, default=1800, help="Evaluation tick (0 = Until Victory / Auto-Cutoff)")
    p.add_argument("--auto-cutoff", action="store_true", help="Prune slower seeds at best Victory tick")
    p.add_argument("--max-eval-ticks", type=int, default=30000, help="Safety tick cap for Auto-Cutoff")
    p.add_argument("--trial-timeout", type=float, default=45.0, help="Per-seed wall-clock timeout in seconds")
    p.add_argument("--workers", type=int, default=1, help="Number of parallel silent RW-TAS workers (default: 1)")
    p.add_argument("--arch", default="64", choices=["64", "32"], help="Worker JVM arch when --workers > 1")
    p.add_argument("--base-port", type=int, default=44100, help="Base IPC port for parallel workers")
    p.add_argument("--map-path", default="", help="Map path for spawning parallel workers without live client")
    p.add_argument("--movie", default="", help="Optional .rwtas baseline movie")
    p.add_argument("--script", default="", help="Optional reactive Python script evaluated per seed")
    p.add_argument("--ai-difficulty", type=int, default=None, help="Optional AI difficulty override")
    p.add_argument("--apply-best", action="store_true", help="Apply best seed to live RW-TAS agent")
    p.add_argument("--save-best", default="", help="Optional .rwtas path to save movie with winning initialSeed")
    p.add_argument("--report", default="", help="Optional JSON report path")
    return p


def _load_cli_baseline(
    args: argparse.Namespace,
) -> tuple[list[dict[str, Any]], dict[str, Any], RwTasClient | None]:
    if args.movie:
        loaded = load_rwtas_file(args.movie)
        return list(loaded.commands), dict(loaded.header), None
    if int(args.workers) > 1 and str(args.map_path or "").strip():
        return [], {"record": "header", "formatVersion": 1, "mapPath": str(args.map_path).strip()}, None
    client = RwTasClient(host=args.host, port=args.port)
    client.connect(timeout=5.0)
    mv = client.get_movie()
    return list(mv.get("commands", [])), dict(mv.get("header") or {}), client


def main(argv: Sequence[str] | None = None) -> int:
    args = _build_cli_parser().parse_args(argv)
    seeds = parse_seed_spec(args.seeds, sample_count=args.sample_count, sample_rng_seed=args.sample_seed)
    reactive_src = Path(args.script).read_text(encoding="utf-8") if args.script else None

    client: RwTasClient | None = None
    pool: ParallelWorkerPool | None = None
    try:
        base_commands, header, client = _load_cli_baseline(args)
        hdr_ai_diff = header.get("aiDifficulty")
        eff_ai_difficulty: int | None = (
            int(args.ai_difficulty)
            if args.ai_difficulty is not None
            else (int(hdr_ai_diff) if hdr_ai_diff is not None else None)
        )
        workers = max(1, int(args.workers))
        if workers > 1:
            lcfg = load_launcher_config(auto_detect=True)
            lcfg.arch = args.arch
            map_path = str(args.map_path or header.get("mapPath") or "").strip()
            if not map_path and client is not None:
                map_path = str(client.get_state().get("mapPath") or "").strip()
            pool = ParallelWorkerPool(
                worker_count=workers,
                launcher_config=lcfg,
                map_path=map_path,
                ai_difficulty=eff_ai_difficulty,
                base_port=args.base_port,
            )
            worker_clients: Sequence[TasClientProtocol] = pool.start()
            hunter = SeedHunter(
                worker_clients=worker_clients,
                base_commands=base_commands,
                eval_tick=args.eval_tick,
                objective=args.objective,
                auto_cutoff=bool(args.auto_cutoff or args.eval_tick <= 0),
                max_eval_ticks=args.max_eval_ticks,
                trial_timeout_s=args.trial_timeout,
                ai_difficulty=eff_ai_difficulty,
                reactive_script_source=reactive_src,
            )
        else:
            if client is None:
                client = RwTasClient(host=args.host, port=args.port)
                client.connect(timeout=5.0)
            hunter = SeedHunter(
                client=client,
                base_commands=base_commands,
                eval_tick=args.eval_tick,
                objective=args.objective,
                auto_cutoff=bool(args.auto_cutoff or args.eval_tick <= 0),
                max_eval_ticks=args.max_eval_ticks,
                trial_timeout_s=args.trial_timeout,
                ai_difficulty=eff_ai_difficulty,
                reactive_script_source=reactive_src,
            )

        def _on_res(trial: SeedTrialResult, best: SeedTrialResult | None, done: int, total: int) -> None:
            mark = "*" if (best is not None and trial.seed == best.seed) else " "
            tag = " [WIN]" if trial.victory else (" [PRUNED]" if trial.pruned_at_cutoff else (" [ERR]" if trial.error else ""))
            print(
                f"[SEED] {mark} [{done:3d}/{total:3d}] seed={trial.seed} score={trial.score:.2f} "
                f"@T{trial.tick}{tag} cr={trial.player_credits:.0f} "
                f"P/E={trial.player_alive}/{trial.enemy_alive} ({trial.ai_summary}) [{trial.eval_elapsed_ms:.0f}ms]"
            )

        res = hunter.run(seeds, on_result=_on_res)
        if res.best is not None:
            print(
                f"[SEED] BEST: seed={res.best.seed} score={res.best.score:.2f} @T{res.best.tick} "
                f"({res.best.ai_summary}) in {res.seeds_tested} seeds ({res.elapsed_s:.2f}s)"
            )
            if args.apply_best and client is not None and client.connected:
                SeedHunter.apply_seed(client, res.best.seed, commands=base_commands, auto_resync=False)
                print(f"[SEED] Applied winning seed {res.best.seed} to live agent at T0.")
            if args.save_best:
                out_header = dict(header)
                out_header["initialSeed"] = int(res.best.seed)
                if eff_ai_difficulty is not None:
                    out_header["aiDifficulty"] = int(eff_ai_difficulty)
                save_rwtas_file(args.save_best, RwtasMovie(header=out_header, commands=base_commands))
                print(f"[SEED] Saved movie with seed {res.best.seed} -> {args.save_best}")
        if args.report:
            res.save_report(args.report)
            print(f"[SEED] Saved JSON report -> {args.report}")
        return 0
    finally:
        if pool is not None:
            pool.stop()
        if client is not None:
            client.close()


if __name__ == "__main__":
    raise SystemExit(main())
