"""Automated Optimizer tab and Script IDE execution runner mixin for TAStudio."""

from __future__ import annotations

import copy
import json
import queue
import threading
import tkinter as tk
from tkinter import messagebox, simpledialog, ttk
from typing import TYPE_CHECKING, Any

from ..branches import BranchManager
from ..optimizer import (
    FloatRange,
    IntRange,
    OptimizationResult,
    ParamSpec,
    TasOptimizer,
    TrialResult,
    make_builtin_objective,
    make_command_perturbation_builder,
)
from ..rwtas_client import RwTasClient
from ..rwtas_format import RwtasMovie
from ..script_ide import TasScriptIdeFrame
from ..scripting import TasScriptContext, run_optimizer_script_source, run_script_source
from .dialogs import show_optimizer_help_dialog


class OptimizerMixin:
    """Provides the Optimizer tab, Script IDE macro/optimizer runners, and Apply/Branch actions."""

    root: tk.Tk
    notebook: ttk.Notebook
    _ui_queue: queue.Queue[tuple[str, Any]]
    client: RwTasClient | None
    latest_state: dict[str, Any]
    movie_commands: list[dict[str, Any]]
    movie_header: dict[str, Any] | None
    offline_movie: RwtasMovie | None
    branch_manager: BranchManager
    script_ide: TasScriptIdeFrame
    cmd_tree: ttk.Treeview
    opt_tree: ttk.Treeview
    ent_opt_eval_tick: ttk.Entry
    var_toast: tk.StringVar
    _vcmd_uint: tuple[str, str]
    _vcmd_int: tuple[str, str]
    _vcmd_ufloat: tuple[str, str]
    _vcmd_float: tuple[str, str]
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
    var_opt_seed: tk.StringVar
    var_opt_target_x: tk.StringVar
    var_opt_target_y: tk.StringVar
    var_opt_status: tk.StringVar

    if TYPE_CHECKING:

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
        if cli is None or not cli.connected:
            return []
        try:
            return list(cli.get_units(limit=500).get("units", []))
        except Exception:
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
        self.script_ide.append_output("[OPTIMIZER] Starting sandboxed optimizer script...\n")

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
                )
            finally:
                try:
                    cli.replace_all_commands(base_cmds, increment_rerecord=False, auto_resync=False)
                except Exception:
                    pass
                self._ui_queue.put(("script_opt_done", (ok, out_text, res)))

        threading.Thread(target=worker, name="rwtas-script-optimizer", daemon=True).start()

    def _build_optimizer_tab(self) -> None:
        tab = ttk.Frame(self.notebook, padding=6)
        self.notebook.add(tab, text="Optimizer")

        cfg1 = ttk.Frame(tab)
        cfg1.pack(fill="x", pady=(0, 4))
        ttk.Label(cfg1, text="Cmd Idx:").pack(side="left")
        ttk.Entry(cfg1, textvariable=self.var_opt_cmd_index, width=5, validate="key", validatecommand=self._vcmd_uint).pack(
            side="left", padx=(2, 4)
        )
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
            self.var_toast.set("Select a command in the Timeline tab first.")
            return
        try:
            idx = int(sel[0])
        except ValueError:
            return
        if 0 <= idx < len(self.movie_commands):
            self.var_opt_cmd_index.set(str(idx))
            cmd_tick = int(self.movie_commands[idx].get("tick", 0))
            base_t = max(0, cmd_tick - 10)
            self.var_opt_baseline_tick.set(str(base_t))
            cur_eval = int(self.var_opt_eval_tick.get() or "0")
            if cur_eval <= cmd_tick:
                self.var_opt_eval_tick.set(str(cmd_tick + 120))
            self.var_opt_status.set(f"Targeting cmd #{idx} @T{cmd_tick} (baseline T{base_t})")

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
        try:
            cmd_idx = int(self.var_opt_cmd_index.get().strip())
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
            seed = int(self.var_opt_seed.get().strip())
            target_x = float(self.var_opt_target_x.get().strip() or "0")
            target_y = float(self.var_opt_target_y.get().strip() or "0")
        except ValueError as exc:
            messagebox.showerror("Invalid Parameters", f"Check numeric inputs: {exc}", parent=self.root)
            return

        if cmd_idx < 0 or cmd_idx >= len(self.movie_commands):
            messagebox.showerror(
                "Invalid Command Index", f"Cmd Idx must be 0..{len(self.movie_commands) - 1}.", parent=self.root
            )
            return
        if not auto_cutoff and eval_tick < baseline_tick:
            messagebox.showerror(
                "Invalid Ticks", "Eval T must be >= Baseline T (or enable Until Victory).", parent=self.root
            )
            return

        space: list[ParamSpec] = []
        if dt_range > 0:
            space.append(IntRange("dt", -dt_range, dt_range, step=dt_step))
        if dxy_range > 0.0:
            space.append(FloatRange("dx", -dxy_range, dxy_range, step=dxy_step))
            space.append(FloatRange("dy", -dxy_range, dxy_range, step=dxy_step))
        if not space:
            messagebox.showerror("Empty Search Space", "Set ±dT > 0 or ±dXY > 0.", parent=self.root)
            return

        strategy = self.var_opt_strategy.get().strip()
        obj_name = self.var_opt_objective.get().strip()
        base_cmds = copy.deepcopy(self.movie_commands)
        self._opt_pre_search_commands = copy.deepcopy(base_cmds)
        target_units = list(base_cmds[cmd_idx].get("units", []))
        builder = make_command_perturbation_builder(
            command_index=cmd_idx,
            tick_param="dt" if dt_range > 0 else None,
            dx_param="dx" if dxy_range > 0.0 else None,
            dy_param="dy" if dxy_range > 0.0 else None,
        )

        self.opt_tree.delete(*self.opt_tree.get_children())
        self._opt_cancel_event.clear()
        self._opt_running = True
        self._opt_last_result = None
        target_desc = (
            f"Until Victory (cap +{max_eval_ticks}t, {trial_timeout:.0f}s/trial)" if auto_cutoff else f"T{eval_tick}"
        )
        self.var_opt_status.set(f"Preparing baseline @T{baseline_tick} -> {target_desc}...")

        def worker() -> None:
            done_event: tuple[str, Any] | None = None
            try:
                opt = TasOptimizer(
                    client=cli,
                    base_commands=base_cmds,
                    baseline_tick=baseline_tick,
                    eval_tick=None if auto_cutoff else eval_tick,
                    seek_timeout_s=trial_timeout,
                    stop_on_victory=(obj_name == "victory_igt" or auto_cutoff),
                    auto_cutoff=auto_cutoff,
                    max_eval_ticks=max_eval_ticks,
                )
                base_metrics = opt.prepare_baseline(cancel_event=self._opt_cancel_event)
                objective = make_builtin_objective(
                    obj_name,
                    baseline_enemy_hp=base_metrics.enemy_hp,
                    unit_ids=target_units,
                    target_x=target_x,
                    target_y=target_y,
                )
                base_score = float(objective(base_metrics))
                self._ui_queue.put(("opt_baseline", (base_score, base_metrics)))
                res = opt.run_search(
                    strategy=strategy,
                    param_space=space,
                    builder=builder,
                    objective=objective,
                    max_trials=max_trials,
                    seed=seed,
                    cancel_event=self._opt_cancel_event,
                    on_trial=lambda tr, best: self._ui_queue.put(("opt_trial", (tr, best))),
                    evaluate_baseline=False,
                )
                res.baseline_score = base_score
                done_event = ("opt_done", res)
            except Exception as exc:
                done_event = ("opt_err", str(exc))
            finally:
                try:
                    cli.replace_all_commands(base_cmds, increment_rerecord=False, auto_resync=False)
                except Exception:
                    pass
                if done_event is not None:
                    self._ui_queue.put(done_event)

        threading.Thread(target=worker, name="rwtas-optimizer", daemon=True).start()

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
                self._ui_queue.put(("rpc_err", ("optimizer.apply", str(exc))))

        threading.Thread(target=worker, daemon=True).start()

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
        header = dict(self.movie_header or {})
        movie = RwtasMovie(header=header, commands=list(best_trial.commands))
        info = self.branch_manager.save_branch(
            name=name.strip(),
            map_name=self._active_map_name(),
            movie=movie,
            tick=res.eval_tick,
            notes=f"{res.strategy} score={best_trial.score:.2f} params={best_trial.params}",
        )
        self._refresh_branches()
        self.var_toast.set(f"Saved winning branch '{info.name}' (score={best_trial.score:.2f})")
