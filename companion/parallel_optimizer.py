"""Parallel Multi-Worker Optimization Pool for RW-TAS (v1.2 #3).

Spawns N silent `320x240 -NoSound` Rusted Warfare instances on isolated localhost
WebSocket IPC ports and evaluates batches of `grid`, `random`, `coordinate_descent`,
and `evolutionary` optimizer trials concurrently using pure Python stdlib.
"""

from __future__ import annotations

import copy
import itertools
import queue
import random
import subprocess
import threading
import time
from collections.abc import Callable, Sequence
from concurrent.futures import Future, ThreadPoolExecutor, as_completed
from pathlib import Path
from typing import Any

from .launcher import LauncherConfig, launch_rusted_warfare
from .optimizer import (
    CandidateBuilderFn,
    EvalMetrics,
    ObjectiveFn,
    OptimizationResult,
    ParamDict,
    ParamSpec,
    PruneFn,
    ReactiveRunnerFn,
    TasClientProtocol,
    TasOptimizer,
    TrialResult,
    _param_key,
)
from .rwtas_client import RwTasClient


def _wait_worker_ready(
    port: int,
    proc: subprocess.Popen[bytes],
    *,
    timeout_s: float = 45.0,
    cancel_event: threading.Event | None = None,
) -> RwTasClient:
    """Connects to a spawned RW-TAS worker and waits until the target map finishes loading."""
    deadline = time.monotonic() + max(5.0, float(timeout_s))
    cli: RwTasClient | None = None
    while time.monotonic() < deadline:
        if cancel_event is not None and cancel_event.is_set():
            raise RuntimeError("Worker startup cancelled")
        if proc.poll() is not None:
            raise RuntimeError(f"Worker RW process on port {port} exited early (code {proc.returncode})")
        if cli is None or not cli.connected:
            try:
                cand = RwTasClient(host="127.0.0.1", port=port)
                cand.connect(timeout=1.0)
                cli = cand
            except Exception:
                time.sleep(0.25)
                continue
        try:
            st = cli.get_state()
            if st.get("inMatch"):
                return cli
        except Exception:
            pass
        time.sleep(0.25)
    if cli is not None:
        cli.close()
    raise TimeoutError(f"Timed out waiting for parallel RW-TAS worker on port {port} to load match")


class ParallelWorkerPool:
    """Context manager launching and cleaning up N silent `320x240 -NoSound` RW-TAS worker processes."""

    def __init__(
        self,
        worker_count: int,
        launcher_config: LauncherConfig,
        map_path: str,
        *,
        fixed_seed: int | None = None,
        ai_difficulty: int | None = None,
        base_port: int = 44100,
        startup_timeout_s: float = 45.0,
        base_dir: Path | None = None,
    ) -> None:
        self.worker_count = max(1, min(16, int(worker_count)))
        self.launcher_config = launcher_config.normalized()
        self.map_path = str(map_path or "").strip()
        self.fixed_seed = fixed_seed
        self.ai_difficulty = ai_difficulty
        self.base_port = int(base_port)
        self.startup_timeout_s = float(startup_timeout_s)
        self.base_dir = base_dir
        self._procs: list[subprocess.Popen[bytes]] = []
        self.clients: list[RwTasClient] = []

    def start(self, cancel_event: threading.Event | None = None) -> list[RwTasClient]:
        if not self.map_path:
            raise ValueError("map_path is required to launch parallel RW-TAS optimizer workers")
        self.stop()
        ports = [self.base_port + i for i in range(self.worker_count)]
        try:
            for idx, port in enumerate(ports):
                if cancel_event is not None and cancel_event.is_set():
                    raise RuntimeError("Parallel worker pool startup cancelled")
                worker_cfg = LauncherConfig(
                    steam_rw_dir=self.launcher_config.steam_rw_dir,
                    arch=self.launcher_config.arch,
                    width=320,
                    height=240,
                    start_paused=True,
                    no_sound=True,
                    auto_dismiss_briefing=True,
                    ipc_port=port,
                    max_heap_mb=self.launcher_config.max_heap_mb,
                )
                extra: list[str] = [
                    f"-Drwtas.autoLoadMap={self.map_path}",
                    "-Drwtas.suppressSettingsSave=true",
                    "-Drwtas.forceWindowed=true",
                    "-Drwtas.movieMode=record",
                    "-Drwtas.greenzoneInterval=0",
                    "-Drwtas.trailSampleInterval=0",
                    "-Drwtas.maxTurboTicks=256",
                    "-Drwtas.turboBudgetMs=50",
                ]
                if self.fixed_seed is not None:
                    extra.append(f"-Drwtas.fixedSeed={int(self.fixed_seed)}")
                if self.ai_difficulty is not None:
                    extra.append(f"-Drwtas.aiDifficulty={int(self.ai_difficulty)}")
                proc = launch_rusted_warfare(
                    worker_cfg,
                    base_dir=self.base_dir,
                    extra_jvm_args=extra,
                    log_filename=f"opt-worker-{idx + 1}.log",
                )
                self._procs.append(proc)

            # Wait for all workers to finish loading the map concurrently
            with ThreadPoolExecutor(max_workers=len(ports)) as pool:
                futs = [
                    pool.submit(
                        _wait_worker_ready,
                        ports[i],
                        self._procs[i],
                        timeout_s=self.startup_timeout_s,
                        cancel_event=cancel_event,
                    )
                    for i in range(len(ports))
                ]
                self.clients = [f.result() for f in futs]
            return list(self.clients)
        except Exception:
            self.stop()
            raise

    def stop(self) -> None:
        for cli in self.clients:
            try:
                cli.close()
            except Exception:
                pass
        self.clients.clear()
        for proc in self._procs:
            try:
                if proc.poll() is None:
                    proc.terminate()
            except Exception:
                pass
        deadline = time.monotonic() + 3.0
        for proc in self._procs:
            remaining = max(0.0, deadline - time.monotonic())
            try:
                if proc.poll() is None:
                    proc.wait(timeout=remaining)
            except Exception:
                try:
                    proc.kill()
                except Exception:
                    pass
        self._procs.clear()

    def __enter__(self) -> ParallelWorkerPool:
        self.start()
        return self

    def __exit__(self, *_exc: Any) -> None:
        self.stop()


class ParallelTasOptimizer:
    """Runs deterministic multi-worker batched search across N `TasClientProtocol` workers."""

    def __init__(
        self,
        clients: Sequence[TasClientProtocol],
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
        if not clients:
            raise ValueError("ParallelTasOptimizer requires at least one worker client")
        self.base_commands = copy.deepcopy(base_commands)
        raw_base = max(0, int(baseline_tick))
        if min_modified_tick is not None:
            raw_base = min(raw_base, max(0, int(min_modified_tick)))
        self.baseline_tick = raw_base
        self.eval_tick = eval_tick if (eval_tick is not None and int(eval_tick) > 0) else None
        self.auto_cutoff = bool(auto_cutoff or self.eval_tick is None)
        self.stop_on_victory = bool(stop_on_victory or self.auto_cutoff)
        self.max_eval_ticks = max(1, int(max_eval_ticks))

        self.workers: list[TasOptimizer] = [
            TasOptimizer(
                client=cli,
                base_commands=base_commands,
                baseline_tick=self.baseline_tick,
                eval_tick=eval_tick,
                player_team=player_team,
                seek_timeout_s=seek_timeout_s,
                poll_interval_s=poll_interval_s,
                stop_on_victory=stop_on_victory,
                auto_cutoff=auto_cutoff,
                max_eval_ticks=max_eval_ticks,
                prune_fn=prune_fn,
                prune_interval=prune_interval,
            )
            for cli in clients
        ]
        self._worker_queue: queue.Queue[TasOptimizer] = queue.Queue()
        for w in self.workers:
            self._worker_queue.put(w)

        self._lock = threading.Lock()
        self._trial_counter = 0
        self._best_victory_tick: int | None = None
        self._cache: dict[tuple[tuple[str, Any], ...], TrialResult] = {}
        self._active_reactive_runner: ReactiveRunnerFn | None = None
        self._active_default_team: int = 0
        self._active_keep_base_commands: bool = True

    def prepare_baseline(self, cancel_event: threading.Event | None = None) -> EvalMetrics:
        """Prepares all workers in parallel (load movie, seek & pin exact Greenzone @ baseline_tick)."""
        with ThreadPoolExecutor(max_workers=len(self.workers)) as pool:
            futs = [pool.submit(w.prepare_baseline, cancel_event) for w in self.workers]
            metrics_list = [f.result() for f in futs]
        base = metrics_list[0]
        if self.auto_cutoff and base.victory:
            self._sync_best_victory_tick(base.tick)
        return base

    def _sync_best_victory_tick(self, tick: int) -> None:
        with self._lock:
            if self._best_victory_tick is None or tick < self._best_victory_tick:
                self._best_victory_tick = tick
                for w in self.workers:
                    w._best_victory_tick = tick

    def _eval_batch(
        self,
        candidates: Sequence[ParamDict],
        builder: CandidateBuilderFn | None,
        objective: ObjectiveFn,
        max_trials: int,
        trials: list[TrialResult],
        best_box: list[TrialResult | None],
        cancel_event: threading.Event | None,
        on_trial: Callable[[TrialResult, TrialResult], None] | None,
    ) -> list[TrialResult]:
        unique_todo: list[ParamDict] = []
        seen_batch: set[tuple[tuple[str, Any], ...]] = set()
        with self._lock:
            remaining = max(0, max_trials - len(trials))
            for p in candidates:
                if len(unique_todo) >= remaining:
                    break
                key = _param_key(p)
                if key in self._cache or key in seen_batch:
                    continue
                seen_batch.add(key)
                unique_todo.append(dict(p))

        if not unique_todo:
            return []

        results: list[TrialResult] = []
        reactive_fn = self._active_reactive_runner
        default_team = self._active_default_team
        keep_base = self._active_keep_base_commands

        def _run_one(p: ParamDict) -> TrialResult | None:
            if cancel_event is not None and cancel_event.is_set():
                return None
            worker = self._worker_queue.get()
            try:
                with self._lock:
                    if self._best_victory_tick is not None:
                        worker._best_victory_tick = self._best_victory_tick
                if reactive_fn is not None:
                    metrics, cmds = worker._run_reactive_eval(
                        dict(p),
                        reactive_fn,
                        default_team=default_team,
                        keep_base_commands=keep_base,
                        cancel_event=cancel_event,
                    )
                else:
                    assert builder is not None
                    cmds = builder(dict(p), self.base_commands)
                    metrics = worker._run_eval_to_target(cmds, cancel_event=cancel_event)
                score = float(objective(metrics))
                if self.auto_cutoff and metrics.victory:
                    self._sync_best_victory_tick(metrics.tick)
                with self._lock:
                    if worker.baseline_tick < self.baseline_tick:
                        self.baseline_tick = worker.baseline_tick
                    self._trial_counter += 1
                    tr = TrialResult(
                        trial_index=self._trial_counter,
                        params=dict(p),
                        score=score,
                        metrics=metrics,
                        commands=cmds,
                        elapsed_ms=metrics.eval_elapsed_ms,
                    )
                    self._cache[_param_key(p)] = tr
                    trials.append(tr)
                    if best_box[0] is None or tr.score > best_box[0].score:
                        best_box[0] = tr
                    best_now = best_box[0]
                    if on_trial is not None and best_now is not None:
                        on_trial(tr, best_now)
                    return tr
            finally:
                self._worker_queue.put(worker)

        with ThreadPoolExecutor(max_workers=len(self.workers)) as pool:
            futs: list[Future[TrialResult | None]] = [pool.submit(_run_one, p) for p in unique_todo]
            for fut in as_completed(futs):
                tr = fut.result()
                if tr is not None:
                    results.append(tr)
        return results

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
            for w in self.workers:
                w.prune_fn = prune_fn
        self._active_reactive_runner = reactive_runner
        self._active_default_team = int(default_team)
        self._active_keep_base_commands = bool(keep_base_commands)

        strat = strategy.strip().lower()
        t_start = time.perf_counter()
        self._trial_counter = 0
        self._cache.clear()

        baseline_score: float | None = None
        if evaluate_baseline:
            base_metrics = self.prepare_baseline(cancel_event=cancel_event)
            baseline_score = float(objective(base_metrics))

        trials: list[TrialResult] = []
        best_box: list[TrialResult | None] = [None]

        if strat == "grid":
            self._run_parallel_grid(param_space, builder, objective, max_trials, trials, best_box, cancel_event, on_trial)
        elif strat == "random":
            self._run_parallel_random(
                param_space, builder, objective, max_trials, seed, trials, best_box, cancel_event, on_trial
            )
        elif strat in ("coordinate_descent", "hill_climb", "coord"):
            self._run_parallel_coord(
                param_space,
                builder,
                objective,
                max_trials,
                seed,
                initial_params,
                max_rounds,
                shrink_factor,
                trials,
                best_box,
                cancel_event,
                on_trial,
            )
        elif strat in ("evolutionary", "evo", "ga"):
            self._run_parallel_evo(
                param_space,
                builder,
                objective,
                max_trials,
                seed,
                initial_params,
                population_size,
                generations,
                elite_count,
                mutation_rate,
                trials,
                best_box,
                cancel_event,
                on_trial,
            )
        else:
            raise ValueError(
                f"Unknown search strategy '{strategy}'. Expected: grid, random, coordinate_descent, evolutionary"
            )

        cancelled = bool(cancel_event is not None and cancel_event.is_set())
        best = best_box[0]
        final_eval_tick = (
            best.metrics.tick
            if (self.eval_tick is None and best is not None)
            else (self.eval_tick if self.eval_tick is not None else self.baseline_tick + self.max_eval_ticks)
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

    def _run_parallel_grid(
        self,
        param_space: Sequence[ParamSpec],
        builder: CandidateBuilderFn | None,
        objective: ObjectiveFn,
        max_trials: int,
        trials: list[TrialResult],
        best_box: list[TrialResult | None],
        cancel_event: threading.Event | None,
        on_trial: Callable[[TrialResult, TrialResult], None] | None,
    ) -> None:
        axes = [spec.grid_values() for spec in param_space]
        names = [spec.name for spec in param_space]
        batch = [dict(zip(names, combo, strict=True)) for combo in itertools.islice(itertools.product(*axes), max_trials)]
        self._eval_batch(batch, builder, objective, max_trials, trials, best_box, cancel_event, on_trial)

    def _run_parallel_random(
        self,
        param_space: Sequence[ParamSpec],
        builder: CandidateBuilderFn | None,
        objective: ObjectiveFn,
        max_trials: int,
        seed: int,
        trials: list[TrialResult],
        best_box: list[TrialResult | None],
        cancel_event: threading.Event | None,
        on_trial: Callable[[TrialResult, TrialResult], None] | None,
    ) -> None:
        rng = random.Random(int(seed))
        batch: list[ParamDict] = []
        seen: set[tuple[tuple[str, Any], ...]] = set()
        for _ in range(max(max_trials * 6, 60)):
            if len(batch) >= max_trials:
                break
            p = {spec.name: spec.sample(rng) for spec in param_space}
            k = _param_key(p)
            if k not in seen:
                seen.add(k)
                batch.append(p)
        self._eval_batch(batch, builder, objective, max_trials, trials, best_box, cancel_event, on_trial)

    def _run_parallel_coord(
        self,
        param_space: Sequence[ParamSpec],
        builder: CandidateBuilderFn | None,
        objective: ObjectiveFn,
        max_trials: int,
        seed: int,
        initial_params: ParamDict | None,
        max_rounds: int | None,
        shrink_factor: float,
        trials: list[TrialResult],
        best_box: list[TrialResult | None],
        cancel_event: threading.Event | None,
        on_trial: Callable[[TrialResult, TrialResult], None] | None,
    ) -> None:
        rng = random.Random(int(seed))
        auto_scale = max_rounds is None
        rounds = max(1, int(max_rounds)) if max_rounds is not None else max(6, int(max_trials))
        current: ParamDict = (
            {spec.name: spec.clamp(initial_params.get(spec.name, spec.midpoint())) for spec in param_space}
            if initial_params
            else {spec.name: spec.midpoint() for spec in param_space}
        )
        res0 = self._eval_batch([current], builder, objective, max_trials, trials, best_box, cancel_event, on_trial)
        if not res0:
            return
        cur_res = res0[0]

        while len(trials) < max_trials and not (cancel_event is not None and cancel_event.is_set()):
            scale = 1.0
            for _ in range(rounds):
                if len(trials) >= max_trials or (cancel_event is not None and cancel_event.is_set()):
                    break
                neighbors: list[ParamDict] = []
                for spec in param_space:
                    for nb_val in spec.neighbors(current[spec.name], scale=scale):
                        cand = dict(current)
                        cand[spec.name] = nb_val
                        neighbors.append(cand)
                batch_res = self._eval_batch(
                    neighbors, builder, objective, max_trials, trials, best_box, cancel_event, on_trial
                )
                improved = False
                for tr in batch_res:
                    if tr.score > cur_res.score:
                        cur_res = tr
                        current = dict(tr.params)
                        improved = True
                if not improved:
                    scale *= float(shrink_factor)
                    if scale < 0.05 or not batch_res:
                        break
            if not auto_scale or len(trials) >= max_trials:
                break
            restarts = [
                {spec.name: spec.sample(rng) for spec in param_space}
                for _ in range(max(len(self.workers), 2))
            ]
            r_res = self._eval_batch(restarts, builder, objective, max_trials, trials, best_box, cancel_event, on_trial)
            if not r_res:
                break
            cur_res = max(r_res, key=lambda t: t.score)
            current = dict(cur_res.params)

    def _run_parallel_evo(
        self,
        param_space: Sequence[ParamSpec],
        builder: CandidateBuilderFn | None,
        objective: ObjectiveFn,
        max_trials: int,
        seed: int,
        initial_params: ParamDict | None,
        population_size: int | None,
        generations: int | None,
        elite_count: int | None,
        mutation_rate: float,
        trials: list[TrialResult],
        best_box: list[TrialResult | None],
        cancel_event: threading.Event | None,
        on_trial: Callable[[TrialResult, TrialResult], None] | None,
    ) -> None:
        rng = random.Random(int(seed))
        pop_size, elites, eff_gens = TasOptimizer._resolve_evo_hyperparams(
            max_trials, population_size, generations, elite_count
        )
        init_batch: list[ParamDict] = []
        if initial_params:
            init_batch.append(
                {spec.name: spec.clamp(initial_params.get(spec.name, spec.midpoint())) for spec in param_space}
            )
        while len(init_batch) < pop_size:
            init_batch.append({spec.name: spec.sample(rng) for spec in param_space})
        pop = self._eval_batch(init_batch, builder, objective, max_trials, trials, best_box, cancel_event, on_trial)

        for _ in range(eff_gens):
            if len(trials) >= max_trials or (cancel_event is not None and cancel_event.is_set()) or not pop:
                break
            pop.sort(key=lambda tr: tr.score, reverse=True)
            parents = pop[:elites]
            need = max(1, pop_size - len(parents))
            children: list[ParamDict] = []
            seen: set[tuple[tuple[str, Any], ...]] = set(self._cache.keys())
            for attempt in range(need * 10):
                if len(children) >= need:
                    break
                child = (
                    {spec.name: spec.sample(rng) for spec in param_space}
                    if attempt > need * 5
                    else TasOptimizer._breed_child(param_space, parents, mutation_rate, rng)
                )
                k = _param_key(child)
                if k not in seen:
                    seen.add(k)
                    children.append(child)
            if not children:
                break
            offspring = self._eval_batch(
                children, builder, objective, max_trials, trials, best_box, cancel_event, on_trial
            )
            if not offspring:
                break
            pop = list(parents) + offspring
