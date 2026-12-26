"""Automated Optimizer tab and Script IDE execution runner mixin for TAStudio."""

from __future__ import annotations

import contextlib
import copy
import json
import queue
import threading
import tkinter as tk
from collections.abc import Callable
from concurrent.futures import Future
from tkinter import messagebox, simpledialog, ttk
from typing import TYPE_CHECKING, Any

from ..branches import BranchManager
from ..launcher import LauncherConfig, is_valid_rw_install_dir
from ..logging_setup import get_companion_logger
from ..optimizer import (
    OptimizationResult,
    TasOptimizer,
    TrialResult,
    make_builtin_objective,
    make_multi_command_perturbation_builder,
    parse_command_indices,
)
from ..parallel_optimizer import ParallelTasOptimizer, ParallelWorkerPool
from ..rwtas_client import RwTasClient
from ..rwtas_format import RwtasMovie, checkpoints_dict_to_list
from ..script_ide import TasScriptIdeFrame
from ..scripting import (
    TasScriptContext,
    run_optimizer_script_source,
    run_reactive_compile_source,
    run_script_source,
)
from .dialogs import show_optimizer_help_dialog

_LOG = get_companion_logger("optimizer_ui")


class OptimizerMixin:
    """Provides the Optimizer tab, Script IDE macro/optimizer runners, and Apply/Branch actions."""

    root: tk.Tk
    notebook: ttk.Notebook
    _ui_queue: queue.Queue[tuple[str, Any]]
    client: RwTasClient | None
    latest_state: dict[str, Any]
    movie_commands: list[dict[str, Any]]
    movie_header: dict[str, Any] | None
    movie_units: list[dict[str, Any]]
    movie_checkpoints: dict[str, str]
    offline_movie: RwtasMovie | None
    branch_manager: BranchManager
    launcher_config: LauncherConfig
    script_ide: TasScriptIdeFrame
    cmd_tree: ttk.Treeview
    opt_tree: ttk.Treeview
    ent_opt_eval_tick: ttk.Entry
    var_toast: tk.StringVar
    _vcmd_uint: tuple[str, str]
    _vcmd_int: tuple[str, str]
    _vcmd_ufloat: tuple[str, str]
    _vcmd_float: tuple[str, str]
    _vcmd_cmd_ids: tuple[str, str]
    _opt_cancel_event: threading.Event
    _opt_running: bool
    _opt_last_result: OptimizationResult | None
    _opt_pre_search_commands: list[dict[str, Any]] | None
    var_opt_cmd_index: tk.StringVar
    var_opt_baseline_tick: tk.StringVar
    var_opt_eval_tick: tk.StringVar
    var_opt_auto_cutoff: tk.BooleanVar
    var_opt_max_ticks: tk.StringVar
    var_opt_timeout: tk.StringVar
    var_opt_strategy: tk.StringVar
    var_opt_objective: tk.StringVar
    var_opt_dt_range: tk.StringVar
    var_opt_dt_step: tk.StringVar
    var_opt_dxy_range: tk.StringVar
    var_opt_dxy_step: tk.StringVar
    var_opt_max_trials: tk.StringVar
    var_opt_workers: tk.StringVar
    var_opt_seed: tk.StringVar
    var_opt_target_x: tk.StringVar
    var_opt_target_y: tk.StringVar
    var_opt_status: tk.StringVar

    if TYPE_CHECKING:

        def _submit_rpc(self, fn: Callable[[], Any], *, label: str = "rpc") -> Future[Any] | None:
            return None

        def _active_map_name(self) -> str:
            return ""

        def _refresh_branches(self) -> None:
            return None

        def _push_undo(self, label: str, before_commands: list[dict[str, Any]] | None = None) -> None:
            return None

        def _set_local_toast(self, message: str, hold_seconds: float = 4.0) -> None:
            return None

    def _get_ide_live_units(self) -> list[dict[str, Any]]:
        cli = self.client
        if cli is None or not cli.connected or self.latest_state.get("multiplayerLocked"):
            return []
        try:
            return list(cli.get_units(limit=500, exclude_trees=True).get("units", []))
        except Exception:
            _LOG.warning("Failed to fetch live units for Script IDE", exc_info=True)
            return []

    def _run_script_macro_async(self, src: str) -> None:
        cli = self.client if (self.client is not None and self.client.connected) else None
        team = int(self.latest_state.get("playerTeamId", 0))
        pre_cmds = copy.deepcopy(self.movie_commands)
        ctx = TasScriptContext(client=cli, offline_movie=self.offline_movie, default_team=team)
        self._opt_cancel_event.clear()
        self.script_ide.clear_output()
        self.script_ide.set_running(True, is_optimizer=False)

        def worker() -> None:
            ok, out_text, count = run_script_source(src, ctx, cancel_event=self._opt_cancel_event)
            self._ui_queue.put(("script_done", (ok, out_text, count, pre_cmds)))

        threading.Thread(target=worker, name="rwtas-script-macro", daemon=True).start()

    def _run_script_reactive_async(self, src: str) -> None:
        if self._opt_running:
            self.var_toast.set("An optimizer or reactive compile is already running.")
            return
        cli = self.client
        if cli is None or not cli.connected:
            messagebox.showwarning(
                "Not Connected",
                "Connect to a live RW-TAS instance before compiling a Reactive Macro script.",
                parent=self.root,
            )
            return
        team = int(self.latest_state.get("playerTeamId", 0))
        pre_cmds = copy.deepcopy(self.movie_commands)
        raw_seed = (self.movie_header or {}).get("initialSeed", self.latest_state.get("seed", 12345))
        seed = int(raw_seed) if raw_seed is not None else 12345
        self._opt_cancel_event.clear()
        self._opt_running = True
        self.script_ide.clear_output()
        self.script_ide.set_running(True, is_optimizer=False)
        self.script_ide.append_output("[REACTIVE] Compiling live reactive script -> .rwtas...\n")

        def worker() -> None:
            ok = False
            out_text = ""
            compiled: list[dict[str, Any]] = []
            mv: dict[str, Any] | None = None
            try:
                ok, out_text, compiled = run_reactive_compile_source(
                    src,
                    cli,
                    base_commands=pre_cmds,
                    default_team=team,
                    seed=seed,
                    cancel_event=self._opt_cancel_event,
                    on_progress=lambda tick, n_cmds: self._ui_queue.put(("script_reactive_progress", (tick, n_cmds))),
                )
                if ok:
                    fresh_movie = len(pre_cmds) == 0
                    try:
                        cli.replace_all_commands(
                            compiled,
                            increment_rerecord=True,
                            auto_resync=False,
                            clear_units=fresh_movie,
                            clear_checkpoints=True,
                        )
                    except TypeError:
                        cli.replace_all_commands(compiled, increment_rerecord=True, auto_resync=False)
                    mv = cli.get_movie()
            except Exception as exc:
                ok = False
                out_text = f"{out_text}\n{exc}" if out_text else str(exc)
            finally:
                self._ui_queue.put(("script_reactive_done", (ok, out_text, compiled, pre_cmds, mv)))

        threading.Thread(target=worker, name="rwtas-script-reactive", daemon=True).start()

    def _resolve_parallel_script_context(self, workers: int) -> tuple[str, int | None, int | None] | None:
        map_path = str(self.latest_state.get("mapPath") or (self.movie_header or {}).get("mapPath") or "")
        movie_seed_raw = (self.movie_header or {}).get("initialSeed", self.latest_state.get("seed"))
        fixed_seed = int(movie_seed_raw) if movie_seed_raw is not None else None
        ai_diff_raw = (self.movie_header or {}).get("aiDifficulty")
        ai_difficulty = int(ai_diff_raw) if ai_diff_raw is not None else None
        if workers > 1:
            if not is_valid_rw_install_dir(self.launcher_config.steam_rw_dir):
                messagebox.showerror(
                    "Steam RW Folder Needed",
                    "Configure your Steam Rusted Warfare path via Setup... before using multi-worker parallel search.",
                    parent=self.root,
                )
                return None
            if not map_path:
                messagebox.showerror("Map Path Unknown", "Load a match before starting parallel workers.", parent=self.root)
                return None
        return map_path, fixed_seed, ai_difficulty

    def _run_script_optimizer_async(self, src: str) -> None:
        if self._opt_running:
            self.var_toast.set("An optimizer search is already running.")
            return
        cli = self.client
        if cli is None or not cli.connected:
            messagebox.showwarning(
                "Not Connected",
                "Connect to a live RW-TAS instance before running an Optimizer script.",
                parent=self.root,
            )
            return
        workers = self.script_ide.get_worker_count()
        ctx_info = self._resolve_parallel_script_context(workers)
        if ctx_info is None:
            return
        map_path, fixed_seed, ai_difficulty = ctx_info
        team = int(self.latest_state.get("playerTeamId", 0))
        base_cmds = copy.deepcopy(self.movie_commands)
        self._opt_pre_search_commands = copy.deepcopy(base_cmds)

        self.opt_tree.delete(*self.opt_tree.get_children())
        self._opt_cancel_event.clear()
        self._opt_running = True
        self._opt_last_result = None
        self.script_ide.clear_output()
        self.script_ide.set_apply_best_enabled(False)
        self.script_ide.set_running(True, is_optimizer=True)
        worker_note = f" [{workers} parallel workers]" if workers > 1 else ""
        self.script_ide.append_output(f"[OPTIMIZER] Starting sandboxed optimizer script{worker_note}...\n")

        def worker() -> None:
            ok, out_text, res = False, "", None
            try:
                ok, out_text, res, _opt = run_optimizer_script_source(
                    source=src,
                    client=cli,
                    base_commands=base_cmds,
                    default_team=team,
                    cancel_event=self._opt_cancel_event,
                    on_trial=lambda tr, best: self._ui_queue.put(("script_opt_trial", (tr, best))),
                    workers=workers,
                    launcher_config=self.launcher_config if workers > 1 else None,
                    map_path=map_path,
                    fixed_seed=fixed_seed,
                    ai_difficulty=ai_difficulty,
                )
            finally:
                if workers == 1:
                    try:
                        cli.replace_all_commands(base_cmds, increment_rerecord=False, auto_resync=False)
                    except Exception:
                        _LOG.warning("Failed to restore baseline commands after script optimizer", exc_info=True)
                self._ui_queue.put(("script_opt_done", (ok, out_text, res)))

        threading.Thread(target=worker, name="rwtas-script-optimizer", daemon=True).start()

    def _build_optimizer_tab(self) -> None:
        tab = ttk.Frame(self.notebook, padding=6)
        self.notebook.add(tab, text="Optimizer")

        cfg1 = ttk.Frame(tab)
        cfg1.pack(fill="x", pady=(0, 4))
        ttk.Label(cfg1, text="Cmd Idx(s):").pack(side="left")
        ttk.Entry(
            cfg1, textvariable=self.var_opt_cmd_index, width=10, validate="key", validatecommand=self._vcmd_cmd_ids
        ).pack(side="left", padx=(2, 4))
        ttk.Button(cfg1, text="Use Selected", command=self._use_selected_cmd_for_optimizer).pack(side="left", padx=(0, 8))
        ttk.Label(cfg1, text="Baseline T:").pack(side="left")
        ttk.Entry(
            cfg1, textvariable=self.var_opt_baseline_tick, width=6, validate="key", validatecommand=self._vcmd_uint
        ).pack(side="left", padx=(2, 8))
        ttk.Label(cfg1, text="Eval T:").pack(side="left")
        self.ent_opt_eval_tick = ttk.Entry(
            cfg1, textvariable=self.var_opt_eval_tick, width=6, validate="key", validatecommand=self._vcmd_uint
        )
        self.ent_opt_eval_tick.pack(side="left", padx=(2, 6))
        ttk.Checkbutton(
            cfg1,
            text="Until Victory (Auto-Cutoff)",
            variable=self.var_opt_auto_cutoff,
            command=self._on_opt_auto_cutoff_toggled,
        ).pack(side="left", padx=(0, 8))
        ttk.Label(cfg1, text="Strategy:").pack(side="left")
        ttk.Combobox(
            cfg1,
            textvariable=self.var_opt_strategy,
            values=("coordinate_descent", "grid", "random", "evolutionary"),
            state="readonly",
            width=18,
        ).pack(side="left", padx=(2, 8))
        ttk.Label(cfg1, text="Objective:").pack(side="left")
        ttk.Combobox(
            cfg1,
            textvariable=self.var_opt_objective,
            values=("combat_advantage", "damage_dealt", "economy", "victory_igt", "move_closer"),
            state="readonly",
            width=16,
        ).pack(side="left", padx=(2, 0))

        cfg2 = ttk.Frame(tab)
        cfg2.pack(fill="x", pady=(0, 6))
        ttk.Label(cfg2, text="±dT:").pack(side="left")
        ttk.Entry(cfg2, textvariable=self.var_opt_dt_range, width=5, validate="key", validatecommand=self._vcmd_uint).pack(
            side="left", padx=(2, 4)
        )
        ttk.Label(cfg2, text="step:").pack(side="left")
        ttk.Entry(cfg2, textvariable=self.var_opt_dt_step, width=4, validate="key", validatecommand=self._vcmd_uint).pack(
            side="left", padx=(2, 8)
        )
        ttk.Label(cfg2, text="±dXY:").pack(side="left")
        ttk.Entry(
            cfg2, textvariable=self.var_opt_dxy_range, width=5, validate="key", validatecommand=self._vcmd_ufloat
        ).pack(side="left", padx=(2, 4))
        ttk.Label(cfg2, text="step:").pack(side="left")
        ttk.Entry(
            cfg2, textvariable=self.var_opt_dxy_step, width=5, validate="key", validatecommand=self._vcmd_ufloat
        ).pack(side="left", padx=(2, 8))
        ttk.Label(cfg2, text="Max Trials:").pack(side="left")
        ttk.Entry(
            cfg2, textvariable=self.var_opt_max_trials, width=5, validate="key", validatecommand=self._vcmd_uint
        ).pack(side="left", padx=(2, 6))
        ttk.Label(cfg2, text="Workers:").pack(side="left")
        ttk.Combobox(
            cfg2,
            textvariable=self.var_opt_workers,
            values=("1", "2", "3", "4", "6", "8"),
            state="readonly",
            width=3,
        ).pack(side="left", padx=(2, 8))
        ttk.Label(cfg2, text="Max Ticks:").pack(side="left")
        ttk.Entry(
            cfg2, textvariable=self.var_opt_max_ticks, width=6, validate="key", validatecommand=self._vcmd_uint
        ).pack(side="left", padx=(2, 8))
        ttk.Label(cfg2, text="Timeout(s):").pack(side="left")
        ttk.Entry(
            cfg2, textvariable=self.var_opt_timeout, width=4, validate="key", validatecommand=self._vcmd_ufloat
        ).pack(side="left", padx=(2, 8))
        ttk.Label(cfg2, text="Seed:").pack(side="left")
        ttk.Entry(cfg2, textvariable=self.var_opt_seed, width=5, validate="key", validatecommand=self._vcmd_int).pack(
            side="left", padx=(2, 8)
        )
        ttk.Label(cfg2, text="Target XY:").pack(side="left")
        ttk.Entry(
            cfg2, textvariable=self.var_opt_target_x, width=6, validate="key", validatecommand=self._vcmd_float
        ).pack(side="left", padx=(2, 2))
        ttk.Entry(
            cfg2, textvariable=self.var_opt_target_y, width=6, validate="key", validatecommand=self._vcmd_float
        ).pack(side="left", padx=(0, 4))

        bar = ttk.Frame(tab)
        bar.pack(fill="x", pady=(0, 6))
        ttk.Button(bar, text="Run Search", style="Accent.TButton", command=self._run_optimizer_search).pack(
            side="left", padx=(0, 4)
        )
        ttk.Button(bar, text="Stop", command=self._stop_optimizer_search).pack(side="left", padx=2)
        ttk.Separator(bar, orient="vertical").pack(side="left", fill="y", padx=6)
        ttk.Button(bar, text="Apply Best to Timeline", command=self._apply_optimizer_best).pack(side="left", padx=2)
        ttk.Button(bar, text="Save Best as Branch", command=self._save_optimizer_best_branch).pack(side="left", padx=2)
        ttk.Button(bar, text="Help / Guide", command=self._show_optimizer_help).pack(side="right", padx=(6, 0))
        ttk.Label(bar, textvariable=self.var_opt_status, font=("Consolas", 9), foreground="#ebcb8b").pack(
            side="left", padx=(10, 0)
        )

        cols = ("trial", "best", "tick", "score", "params", "p_hp", "e_hp", "credits", "ms")
        tree_frm = ttk.Frame(tab)
        tree_frm.pack(fill="both", expand=True)
        self.opt_tree = ttk.Treeview(tree_frm, columns=cols, show="headings", selectmode="browse")
        headers = {
            "trial": "#",
            "best": "Best",
            "tick": "End Tick",
            "score": "Score",
            "params": "Parameters",
            "p_hp": "Player HP",
            "e_hp": "Enemy HP",
            "credits": "Credits",
            "ms": "Eval ms",
        }
        widths = {
            "trial": 40,
            "best": 40,
            "tick": 105,
            "score": 95,
            "params": 280,
            "p_hp": 85,
            "e_hp": 85,
            "credits": 80,
            "ms": 70,
        }
        for c in cols:
            self.opt_tree.heading(c, text=headers[c])
            self.opt_tree.column(c, width=widths[c], anchor="w")
        sb = ttk.Scrollbar(tree_frm, orient="vertical", command=self.opt_tree.yview)
        self.opt_tree.configure(yscrollcommand=sb.set)
        self.opt_tree.pack(side="left", fill="both", expand=True)
        sb.pack(side="right", fill="y")

    def _use_selected_cmd_for_optimizer(self) -> None:
        sel = self.cmd_tree.selection()
        if not sel:
            self.var_toast.set("Select one or more commands in the Timeline tab first (Ctrl/Shift-click).")
            return
        indices: list[int] = []
        for item in sel:
            try:
                idx = int(item)
                if 0 <= idx < len(self.movie_commands):
                    indices.append(idx)
            except ValueError:
                continue
        indices = sorted(set(indices))
        if not indices:
            return
        self.var_opt_cmd_index.set(",".join(str(i) for i in indices))
        cmd_ticks = [int(self.movie_commands[i].get("tick", 0)) for i in indices]
        min_t = min(cmd_ticks)
        max_t = max(cmd_ticks)
        base_t = max(0, min_t - 10)
        self.var_opt_baseline_tick.set(str(base_t))
        cur_eval = int(self.var_opt_eval_tick.get() or "0")
        if cur_eval <= max_t:
            self.var_opt_eval_tick.set(str(max_t + 120))
        note = ""
        if len(indices) > 1 and self.var_opt_strategy.get().strip() == "grid":
            self.var_opt_strategy.set("coordinate_descent")
            note = " (switched grid -> coordinate_descent)"
        label = f"cmd #{indices[0]} @T{min_t}" if len(indices) == 1 else f"{len(indices)} cmds [{self.var_opt_cmd_index.get()}] T{min_t}..T{max_t}"
        self.var_opt_status.set(f"Targeting {label} (baseline T{base_t}){note}")

    def _on_opt_auto_cutoff_toggled(self) -> None:
        auto = bool(self.var_opt_auto_cutoff.get())
        self.ent_opt_eval_tick.configure(state="disabled" if auto else "normal")
        if auto:
            self.var_opt_objective.set("victory_igt")
            self.var_opt_status.set("Until Victory (Auto-Cutoff): trials dynamically stop at best Victory tick")

    def _show_optimizer_help(self) -> None:
        show_optimizer_help_dialog(self.root)

    def _append_optimizer_trial_row(self, tr: TrialResult, is_best: bool) -> None:
        tag = ""
        if tr.metrics.victory:
            tag = " [WIN]"
        elif tr.metrics.pruned_at_cutoff:
            tag = " [PRUNED]"
        elif tr.metrics.timed_out:
            tag = " [TIMEOUT]"
        elif tr.metrics.defeat:
            tag = " [LOSS]"
        self.opt_tree.insert(
            "",
            "end",
            values=(
                tr.trial_index,
                "★" if is_best else "",
                f"T{tr.metrics.tick}{tag}",
                f"{tr.score:.2f}",
                json.dumps(tr.params),
                f"{tr.metrics.player_hp:.0f} ({tr.metrics.player_alive})",
                f"{tr.metrics.enemy_hp:.0f} ({tr.metrics.enemy_alive})",
                f"{tr.metrics.player_credits:.0f}",
                f"{tr.elapsed_ms:.0f}",
            ),
        )
        children = self.opt_tree.get_children()
        if children:
            self.opt_tree.see(children[-1])

    def _parse_optimizer_form(self) -> dict[str, Any] | None:
        try:
            cmd_indices = parse_command_indices(self.var_opt_cmd_index.get(), len(self.movie_commands))
            baseline_tick = max(0, int(self.var_opt_baseline_tick.get().strip()))
            auto_cutoff = bool(self.var_opt_auto_cutoff.get())
            eval_tick = 0 if auto_cutoff else int(self.var_opt_eval_tick.get().strip())
            max_eval_ticks = max(1, int(self.var_opt_max_ticks.get().strip() or "30000"))
            trial_timeout = max(1.0, float(self.var_opt_timeout.get().strip() or "45"))
            dt_range = max(0, int(self.var_opt_dt_range.get().strip()))
            dt_step = max(1, int(self.var_opt_dt_step.get().strip()))
            dxy_range = max(0.0, float(self.var_opt_dxy_range.get().strip()))
            dxy_step = max(1.0, float(self.var_opt_dxy_step.get().strip()))
            max_trials = max(1, int(self.var_opt_max_trials.get().strip()))
            workers = max(1, min(8, int(self.var_opt_workers.get().strip() or "1")))
            seed = int(self.var_opt_seed.get().strip())
            target_x = float(self.var_opt_target_x.get().strip() or "0")
            target_y = float(self.var_opt_target_y.get().strip() or "0")
        except ValueError as exc:
            messagebox.showerror("Invalid Parameters", f"Check numeric inputs: {exc}", parent=self.root)
            return None

        if not auto_cutoff and eval_tick < baseline_tick:
            messagebox.showerror(
                "Invalid Ticks", "Eval T must be >= Baseline T (or enable Until Victory).", parent=self.root
            )
            return None
        return {
            "cmd_indices": cmd_indices,
            "baseline_tick": baseline_tick,
            "auto_cutoff": auto_cutoff,
            "eval_tick": eval_tick,
            "max_eval_ticks": max_eval_ticks,
            "trial_timeout": trial_timeout,
            "dt_range": dt_range,
            "dt_step": dt_step,
            "dxy_range": dxy_range,
            "dxy_step": dxy_step,
            "max_trials": max_trials,
            "workers": workers,
            "seed": seed,
            "target_x": target_x,
            "target_y": target_y,
        }

    def _run_optimizer_search(self) -> None:
        if self._opt_running:
            self.var_toast.set("Optimizer is already running.")
            return
        cli = self.client
        if cli is None or not cli.connected:
            messagebox.showwarning(
                "Not Connected", "Connect to a live RW-TAS instance before running optimization.", parent=self.root
            )
            return
        if not self.movie_commands:
            messagebox.showwarning(
                "Empty Timeline", "Record or load at least one command before running optimization.", parent=self.root
            )
            return
        cfg = self._parse_optimizer_form()
        if cfg is None:
            return

        base_cmds = copy.deepcopy(self.movie_commands)
        space, builder = make_multi_command_perturbation_builder(
            cfg["cmd_indices"],
            dt_range=cfg["dt_range"],
            dt_step=cfg["dt_step"],
            dxy_range=cfg["dxy_range"],
            dxy_step=cfg["dxy_step"],
            base_commands=base_cmds,
        )
        if not space:
            messagebox.showerror("Empty Search Space", "Set ±dT > 0 or ±dXY > 0.", parent=self.root)
            return

        workers = int(cfg["workers"])
        map_path = str(self.latest_state.get("mapPath") or (self.movie_header or {}).get("mapPath") or "")
        movie_seed_raw = (self.movie_header or {}).get("initialSeed", self.latest_state.get("seed"))
        fixed_seed = int(movie_seed_raw) if movie_seed_raw is not None else None
        ai_diff_raw = (self.movie_header or {}).get("aiDifficulty")
        ai_difficulty = int(ai_diff_raw) if ai_diff_raw is not None else None
        if workers > 1:
            if not is_valid_rw_install_dir(self.launcher_config.steam_rw_dir):
                messagebox.showerror(
                    "Steam RW Folder Needed",
                    "Configure your Steam Rusted Warfare path via Setup... before using multi-worker parallel search.",
                    parent=self.root,
                )
                return
            if not map_path:
                messagebox.showerror("Map Path Unknown", "Load a match before starting parallel workers.", parent=self.root)
                return

        strategy = self.var_opt_strategy.get().strip()
        obj_name = self.var_opt_objective.get().strip()
        self._opt_pre_search_commands = copy.deepcopy(base_cmds)
        target_units: list[int] = []
        for idx in cfg["cmd_indices"]:
            for uid in base_cmds[idx].get("units", []):
                if int(uid) not in target_units:
                    target_units.append(int(uid))

        self.opt_tree.delete(*self.opt_tree.get_children())
        self._opt_cancel_event.clear()
        self._opt_running = True
        self._opt_last_result = None
        target_desc = (
            f"Until Victory (cap +{cfg['max_eval_ticks']}t, {cfg['trial_timeout']:.0f}s/trial)"
            if cfg["auto_cutoff"]
            else f"T{cfg['eval_tick']}"
        )
        worker_note = f" [{workers} parallel workers]" if workers > 1 else ""
        self.var_opt_status.set(
            f"Preparing baseline @T{cfg['baseline_tick']} -> {target_desc}{worker_note}..."
        )

        def worker() -> None:
            self._execute_optimizer_worker(
                cli=cli,
                cfg=cfg,
                base_cmds=base_cmds,
                space=space,
                builder=builder,
                strategy=strategy,
                obj_name=obj_name,
                target_units=target_units,
                map_path=map_path,
                fixed_seed=fixed_seed,
                ai_difficulty=ai_difficulty,
            )

        threading.Thread(target=worker, name="rwtas-optimizer", daemon=True).start()

    def _execute_optimizer_worker(
        self,
        *,
        cli: RwTasClient,
        cfg: dict[str, Any],
        base_cmds: list[dict[str, Any]],
        space: list[Any],
        builder: Any,
        strategy: str,
        obj_name: str,
        target_units: list[int],
        map_path: str,
        fixed_seed: int | None,
        ai_difficulty: int | None = None,
    ) -> None:
        workers = int(cfg["workers"])
        done_event: tuple[str, Any] | None = None
        pool: ParallelWorkerPool | None = None
        try:
            if workers > 1:
                pool = ParallelWorkerPool(
                    worker_count=workers,
                    launcher_config=self.launcher_config,
                    map_path=map_path,
                    fixed_seed=fixed_seed,
                    ai_difficulty=ai_difficulty,
                )
                worker_clients = pool.start(cancel_event=self._opt_cancel_event)
                runner: TasOptimizer | ParallelTasOptimizer = ParallelTasOptimizer(
                    clients=worker_clients,
                    base_commands=base_cmds,
                    baseline_tick=cfg["baseline_tick"],
                    eval_tick=None if cfg["auto_cutoff"] else cfg["eval_tick"],
                    seek_timeout_s=cfg["trial_timeout"],
                    stop_on_victory=(obj_name == "victory_igt" or cfg["auto_cutoff"]),
                    auto_cutoff=cfg["auto_cutoff"],
                    max_eval_ticks=cfg["max_eval_ticks"],
                )
            else:
                runner = TasOptimizer(
                    client=cli,
                    base_commands=base_cmds,
                    baseline_tick=cfg["baseline_tick"],
                    eval_tick=None if cfg["auto_cutoff"] else cfg["eval_tick"],
                    seek_timeout_s=cfg["trial_timeout"],
                    stop_on_victory=(obj_name == "victory_igt" or cfg["auto_cutoff"]),
                    auto_cutoff=cfg["auto_cutoff"],
                    max_eval_ticks=cfg["max_eval_ticks"],
                )
            trial_ctx: contextlib.AbstractContextManager[Any] = (
                runner._trial_mode_guard() if isinstance(runner, TasOptimizer) else contextlib.nullcontext()
            )
            with trial_ctx:
                base_metrics = runner.prepare_baseline(cancel_event=self._opt_cancel_event)
                objective = make_builtin_objective(
                    obj_name,
                    baseline_enemy_hp=base_metrics.enemy_hp,
                    unit_ids=target_units,
                    target_x=cfg["target_x"],
                    target_y=cfg["target_y"],
                )
                base_score = float(objective(base_metrics))
                self._ui_queue.put(("opt_baseline", (base_score, base_metrics)))
                res = runner.run_search(
                    strategy=strategy,
                    param_space=space,
                    builder=builder,
                    objective=objective,
                    max_trials=cfg["max_trials"],
                    seed=cfg["seed"],
                    cancel_event=self._opt_cancel_event,
                    on_trial=lambda tr, best: self._ui_queue.put(("opt_trial", (tr, best))),
                    evaluate_baseline=False,
                )
            res.baseline_score = base_score
            done_event = ("opt_done", res)
        except Exception as exc:
            done_event = ("opt_err", str(exc))
        finally:
            if pool is not None:
                pool.stop()
            if workers == 1:
                try:
                    cli.replace_all_commands(base_cmds, increment_rerecord=False, auto_resync=False)
                except Exception:
                    _LOG.warning("Failed to restore baseline commands after optimizer", exc_info=True)
            if done_event is not None:
                self._ui_queue.put(done_event)

    def _stop_optimizer_search(self) -> None:
        self._opt_cancel_event.set()
        if self._opt_running:
            self.var_opt_status.set("Stopping search after current trial...")

    def _apply_optimizer_best(self) -> None:
        res = self._opt_last_result
        if res is None or res.best is None:
            self._set_local_toast("No optimizer result to apply.", hold_seconds=2.5)
            return
        cli = self.client
        if cli is None or not cli.connected:
            return
        best_trial = res.best
        pre_cmds = self._opt_pre_search_commands if self._opt_pre_search_commands is not None else self.movie_commands
        self._push_undo("Optimizer Apply Best", pre_cmds)
        self._opt_pre_search_commands = None
        best_cmds = list(best_trial.commands)
        best_score = best_trial.score
        baseline_t = res.baseline_tick
        eval_t = res.eval_tick

        def worker() -> None:
            try:
                cli.replace_all_commands(best_cmds, increment_rerecord=True, auto_resync=False)
                cli.seek_to_tick(eval_t, force_reload=True, reload_before_tick=baseline_t)
                mv = cli.get_movie()
                self._ui_queue.put(("movie", mv))
                self._ui_queue.put(("rpc_ok", ("optimizer.apply", {"score": best_score})))
            except Exception as exc:
                _LOG.warning("optimizer.apply failed: %s", exc, exc_info=True)
                self._ui_queue.put(("rpc_err", ("optimizer.apply", str(exc))))

        self._submit_rpc(worker, label="optimizer.apply")

    def _build_optimizer_best_branch_movie(self, best_commands: list[dict[str, Any]]) -> RwtasMovie:
        header = copy.deepcopy(self.movie_header) if isinstance(self.movie_header, dict) else {}
        units = copy.deepcopy(self.movie_units)
        if not units and self.offline_movie is not None:
            units = copy.deepcopy(self.offline_movie.units)
        checkpoints = checkpoints_dict_to_list(self.movie_checkpoints)
        if not checkpoints and self.offline_movie is not None:
            checkpoints = copy.deepcopy(self.offline_movie.checkpoints)
        return RwtasMovie(
            header=header,
            units=units,
            commands=copy.deepcopy(list(best_commands)),
            checkpoints=checkpoints,
        )

    def _save_optimizer_best_branch(self) -> None:
        res = self._opt_last_result
        if res is None or res.best is None:
            self.var_toast.set("No optimizer result to save.")
            return
        best_trial = res.best
        name = simpledialog.askstring(
            "Save Best as Branch",
            "Branch name:",
            initialvalue=f"opt_{res.strategy}_T{res.eval_tick}",
            parent=self.root,
        )
        if not name or not name.strip():
            return
        movie = self._build_optimizer_best_branch_movie(list(best_trial.commands))
        info = self.branch_manager.save_branch(
            name=name.strip(),
            map_name=self._active_map_name(),
            movie=movie,
            tick=res.eval_tick,
            notes=f"{res.strategy} score={best_trial.score:.2f} params={best_trial.params}",
        )
        self._refresh_branches()
        self.var_toast.set(f"Saved winning branch '{info.name}' (score={best_trial.score:.2f})")
