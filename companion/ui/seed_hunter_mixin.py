"""Parallel Seed Hunter & RNG Manipulation tab mixin for TAStudio (v1.3 Pillar 3)."""

from __future__ import annotations

import copy
import queue
import threading
import tkinter as tk
from collections.abc import Callable
from concurrent.futures import Future
from tkinter import filedialog, messagebox, simpledialog, ttk
from typing import TYPE_CHECKING, Any

from ..branches import BranchInfo, BranchManager
from ..launcher import LauncherConfig, is_valid_rw_install_dir
from ..logging_setup import get_companion_logger
from ..parallel_optimizer import ParallelWorkerPool
from ..rwtas_client import RwTasClient
from ..rwtas_format import RwtasMovie, checkpoints_dict_to_list
from ..seed_hunter import (
    SEED_OBJECTIVES,
    SeedHunter,
    SeedHuntResult,
    SeedTrialResult,
    parse_seed_spec,
)

_LOG = get_companion_logger("seed_hunter_ui")


def format_seed_outcome(trial: SeedTrialResult) -> str:
    """Formats a concise Outcome / Tick column string for a SeedTrialResult row."""
    sec = float(trial.igt_ms) / 1000.0
    if trial.error:
        return f"ERR @T{trial.tick}: {trial.error}"
    if trial.victory:
        return f"WIN @T{trial.tick} ({sec:.2f}s)"
    if trial.defeat:
        return f"LOSS @T{trial.tick} ({sec:.2f}s)"
    if trial.pruned_at_cutoff:
        return f"PRUNED @T{trial.tick}"
    if trial.timed_out:
        return f"TIMEOUT @T{trial.tick}"
    return f"T{trial.tick} ({sec:.2f}s)"


class SeedHunterMixin:
    """Provides the Seed Hunter tab for scanning deterministic initialSeed values."""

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
    var_auto_resync: tk.BooleanVar
    var_toast: tk.StringVar
    _vcmd_uint: tuple[str, str]
    _vcmd_ufloat: tuple[str, str]

    seed_tab: ttk.Frame
    seed_tree: ttk.Treeview
    ent_seed_eval_tick: ttk.Entry
    btn_seed_start: ttk.Button
    btn_seed_stop: ttk.Button
    btn_seed_apply: ttk.Button
    btn_seed_branch: ttk.Button
    btn_seed_export: ttk.Button
    var_seed_spec: tk.StringVar
    var_seed_objective: tk.StringVar
    var_seed_eval_tick: tk.StringVar
    var_seed_auto_cutoff: tk.BooleanVar
    var_seed_max_ticks: tk.StringVar
    var_seed_timeout: tk.StringVar
    var_seed_workers: tk.StringVar
    var_seed_status: tk.StringVar

    _seed_cancel_event: threading.Event
    _seed_running: bool
    _seed_last_result: SeedHuntResult | None
    _seed_trials: dict[int, SeedTrialResult]

    if TYPE_CHECKING:

        def _submit_rpc(self, fn: Callable[[], Any], *, label: str = "rpc") -> Future[Any] | None:
            return None

        def _active_map_name(self) -> str:
            return ""

        def _refresh_branches(self, preserve_filter: bool = False) -> None:
            return None

        def _refresh_command_table(self) -> None:
            return None

        def _push_undo(self, label: str, before_commands: list[dict[str, Any]] | None = None) -> None:
            return None

        def _set_local_toast(self, message: str, hold_seconds: float = 4.0) -> None:
            return None

        def _repopulate_treeview_preserving_view(
            self,
            tree: ttk.Treeview,
            rows: list[tuple[str, tuple[Any, ...]]],
        ) -> None:
            return None

    def _init_seed_hunter_state(self) -> None:
        self._seed_cancel_event = threading.Event()
        self._seed_running = False
        self._seed_last_result = None
        self._seed_trials = {}

        self.var_seed_spec = tk.StringVar(self.root, value="1000..1050")
        self.var_seed_objective = tk.StringVar(self.root, value="ai_weakness")
        self.var_seed_eval_tick = tk.StringVar(self.root, value="1800")
        self.var_seed_auto_cutoff = tk.BooleanVar(self.root, value=False)
        self.var_seed_max_ticks = tk.StringVar(self.root, value="30000")
        self.var_seed_timeout = tk.StringVar(self.root, value="45")
        self.var_seed_workers = tk.StringVar(self.root, value="1")
        self.var_seed_status = tk.StringVar(
            self.root,
            value="Idle — enter seeds (e.g. 1000..1050, 1, 5, 42, or random:30) and click Start Hunt.",
        )

    def _build_seed_hunter_tab(self) -> None:
        tab = ttk.Frame(self.notebook, padding=6)
        self.seed_tab = tab
        self.notebook.add(tab, text="Seed Hunter")

        cfg1 = ttk.Frame(tab)
        cfg1.pack(fill="x", pady=(0, 4))
        ttk.Label(cfg1, text="Seeds:").pack(side="left")
        ttk.Entry(cfg1, textvariable=self.var_seed_spec, width=22).pack(side="left", padx=(3, 10))
        ttk.Label(cfg1, text="Objective:").pack(side="left")
        ttk.Combobox(
            cfg1,
            textvariable=self.var_seed_objective,
            values=tuple(SEED_OBJECTIVES),
            state="readonly",
            width=18,
        ).pack(side="left", padx=(3, 10))
        ttk.Label(cfg1, text="Eval Tick:").pack(side="left")
        self.ent_seed_eval_tick = ttk.Entry(
            cfg1,
            textvariable=self.var_seed_eval_tick,
            width=7,
            validate="key",
            validatecommand=self._vcmd_uint,
        )
        self.ent_seed_eval_tick.pack(side="left", padx=(3, 8))
        ttk.Checkbutton(
            cfg1,
            text="Until Victory (Auto-Cutoff)",
            variable=self.var_seed_auto_cutoff,
            command=self._on_seed_auto_cutoff_toggled,
        ).pack(side="left")

        cfg2 = ttk.Frame(tab)
        cfg2.pack(fill="x", pady=(0, 6))
        ttk.Label(cfg2, text="Max Ticks:").pack(side="left")
        ttk.Entry(
            cfg2,
            textvariable=self.var_seed_max_ticks,
            width=7,
            validate="key",
            validatecommand=self._vcmd_uint,
        ).pack(side="left", padx=(3, 10))
        ttk.Label(cfg2, text="Timeout(s):").pack(side="left")
        ttk.Entry(
            cfg2,
            textvariable=self.var_seed_timeout,
            width=5,
            validate="key",
            validatecommand=self._vcmd_ufloat,
        ).pack(side="left", padx=(3, 10))
        ttk.Label(cfg2, text="Workers:").pack(side="left")
        ttk.Combobox(
            cfg2,
            textvariable=self.var_seed_workers,
            values=("1", "2", "3", "4", "6", "8"),
            state="readonly",
            width=3,
        ).pack(side="left", padx=(3, 10))
        ttk.Label(
            cfg2,
            text="Spec formats: '1000..1050', '1, 5, 42', 'random:30'",
            font=("Segoe UI", 8),
            foreground="#81a1c1",
        ).pack(side="right")

        bar = ttk.Frame(tab)
        bar.pack(fill="x", pady=(0, 5))
        self.btn_seed_start = ttk.Button(
            bar, text="Start Hunt", style="Accent.TButton", command=self._start_seed_hunt
        )
        self.btn_seed_start.pack(side="left", padx=(0, 4))
        self.btn_seed_stop = ttk.Button(bar, text="Stop", command=self._stop_seed_hunt, state="disabled")
        self.btn_seed_stop.pack(side="left", padx=2)
        ttk.Separator(bar, orient="vertical").pack(side="left", fill="y", padx=6)
        self.btn_seed_apply = ttk.Button(
            bar, text="Apply Seed to Timeline", command=self._apply_selected_seed_to_timeline
        )
        self.btn_seed_apply.pack(side="left", padx=2)
        self.btn_seed_branch = ttk.Button(
            bar, text="Save Seed as Branch", command=self._save_selected_seed_as_branch
        )
        self.btn_seed_branch.pack(side="left", padx=2)
        self.btn_seed_export = ttk.Button(
            bar, text="Export Report JSON...", command=self._export_seed_report_json
        )
        self.btn_seed_export.pack(side="right")

        status_frm = ttk.Frame(tab)
        status_frm.pack(fill="x", pady=(0, 5))
        ttk.Label(
            status_frm, textvariable=self.var_seed_status, font=("Consolas", 9), foreground="#ebcb8b"
        ).pack(side="left")

        cols = ("seed", "score", "outcome", "credits", "army", "ai_summary")
        tree_frm = ttk.Frame(tab)
        tree_frm.pack(fill="both", expand=True)
        self.seed_tree = ttk.Treeview(tree_frm, columns=cols, show="headings", selectmode="browse")
        specs = [
            ("seed", "Seed", 105),
            ("score", "Score", 95),
            ("outcome", "Outcome / Tick", 155),
            ("credits", "Credits", 85),
            ("army", "Army P/E", 165),
            ("ai_summary", "AI Summary", 340),
        ]
        for key, label, width in specs:
            self.seed_tree.heading(key, text=label)
            self.seed_tree.column(key, width=width, anchor="w")
        sb = ttk.Scrollbar(tree_frm, orient="vertical", command=self.seed_tree.yview)
        self.seed_tree.configure(yscrollcommand=sb.set)
        self.seed_tree.pack(side="left", fill="both", expand=True)
        sb.pack(side="right", fill="y")

    def _on_seed_auto_cutoff_toggled(self) -> None:
        auto = bool(self.var_seed_auto_cutoff.get())
        self.ent_seed_eval_tick.configure(state="disabled" if auto else "normal")
        if auto:
            self.var_seed_objective.set("victory_igt")
            self.var_seed_status.set("Until Victory (Auto-Cutoff): slower seeds prune at best Victory tick.")

    def _parse_seed_hunt_form(self) -> dict[str, Any] | None:
        spec_text = self.var_seed_spec.get().strip()
        try:
            seeds = parse_seed_spec(spec_text)
        except ValueError as exc:
            messagebox.showerror("Invalid Seed Spec", str(exc), parent=self.root)
            return None
        if not seeds:
            messagebox.showerror("Empty Seed List", "Enter at least one seed to test.", parent=self.root)
            return None

        try:
            auto_cutoff = bool(self.var_seed_auto_cutoff.get())
            eval_tick = 0 if auto_cutoff else max(0, int(self.var_seed_eval_tick.get().strip() or "1800"))
            max_ticks = max(1, int(self.var_seed_max_ticks.get().strip() or "30000"))
            timeout_s = max(1.0, float(self.var_seed_timeout.get().strip() or "45"))
            workers = max(1, min(8, int(self.var_seed_workers.get().strip() or "1")))
        except ValueError as exc:
            messagebox.showerror("Invalid Parameters", f"Check numeric inputs: {exc}", parent=self.root)
            return None

        objective_name = self.var_seed_objective.get().strip() or "ai_weakness"
        return {
            "seeds": seeds,
            "objective_name": objective_name,
            "eval_tick": eval_tick,
            "auto_cutoff": auto_cutoff,
            "max_ticks": max_ticks,
            "timeout_s": timeout_s,
            "workers": workers,
        }

    def _start_seed_hunt(self) -> None:
        if self._seed_running:
            self.var_toast.set("Seed Hunter is already running.")
            return
        cfg = self._parse_seed_hunt_form()
        if cfg is None:
            return

        workers = int(cfg["workers"])
        cli = self.client
        map_path = str(self.latest_state.get("mapPath") or (self.movie_header or {}).get("mapPath") or "")
        if workers == 1:
            if cli is None or not cli.connected:
                messagebox.showwarning(
                    "Not Connected",
                    "Connect to a live RW-TAS instance before running single-worker Seed Hunter.",
                    parent=self.root,
                )
                return
        else:
            if not is_valid_rw_install_dir(self.launcher_config.steam_rw_dir):
                messagebox.showerror(
                    "Steam RW Folder Needed",
                    "Configure your Steam Rusted Warfare path via Setup... before launching parallel workers.",
                    parent=self.root,
                )
                return
            if not map_path:
                messagebox.showerror(
                    "Map Path Unknown",
                    "Load a match (or .rwtas movie with mapPath) before starting parallel Seed Hunter workers.",
                    parent=self.root,
                )
                return

        base_cmds = copy.deepcopy(self.movie_commands)
        team = int(self.latest_state.get("playerTeamId", 0))
        ai_diff_raw = (self.movie_header or {}).get("aiDifficulty")
        ai_difficulty = int(ai_diff_raw) if ai_diff_raw is not None else None
        orig_seed_raw = (self.movie_header or {}).get("initialSeed", self.latest_state.get("seed"))
        orig_seed = int(orig_seed_raw) if orig_seed_raw is not None else None

        self._seed_trials.clear()
        self._seed_last_result = None
        self.seed_tree.delete(*self.seed_tree.get_children())
        self._seed_cancel_event.clear()
        self._seed_running = True
        self.btn_seed_start.configure(state="disabled")
        self.btn_seed_stop.configure(state="normal")
        worker_note = f" [{workers} workers]" if workers > 1 else ""
        self.var_seed_status.set(
            f"Hunting {len(cfg['seeds'])} seed(s) [{cfg['objective_name']}]{worker_note}..."
        )

        def worker() -> None:
            self._execute_seed_hunt_worker(
                cli=cli,
                cfg=cfg,
                base_cmds=base_cmds,
                team=team,
                map_path=map_path,
                ai_difficulty=ai_difficulty,
                orig_seed=orig_seed,
            )

        threading.Thread(target=worker, name="rwtas-seed-hunter", daemon=True).start()

    def _execute_seed_hunt_worker(
        self,
        *,
        cli: RwTasClient | None,
        cfg: dict[str, Any],
        base_cmds: list[dict[str, Any]],
        team: int,
        map_path: str,
        ai_difficulty: int | None,
        orig_seed: int | None,
    ) -> None:
        workers = int(cfg["workers"])
        pool: ParallelWorkerPool | None = None
        done_event: tuple[str, Any] | None = None
        try:
            if workers > 1:
                pool = ParallelWorkerPool(
                    worker_count=workers,
                    launcher_config=self.launcher_config,
                    map_path=map_path,
                    ai_difficulty=ai_difficulty,
                )
                worker_clients = pool.start(cancel_event=self._seed_cancel_event)
                hunter = SeedHunter(
                    worker_clients=worker_clients,
                    base_commands=base_cmds,
                    eval_tick=int(cfg["eval_tick"]),
                    objective=str(cfg["objective_name"]),
                    auto_cutoff=bool(cfg["auto_cutoff"]),
                    max_eval_ticks=int(cfg["max_ticks"]),
                    trial_timeout_s=float(cfg["timeout_s"]),
                    ai_difficulty=ai_difficulty,
                    default_team=team,
                )
            else:
                hunter = SeedHunter(
                    client=cli,
                    base_commands=base_cmds,
                    eval_tick=int(cfg["eval_tick"]),
                    objective=str(cfg["objective_name"]),
                    auto_cutoff=bool(cfg["auto_cutoff"]),
                    max_eval_ticks=int(cfg["max_ticks"]),
                    trial_timeout_s=float(cfg["timeout_s"]),
                    ai_difficulty=ai_difficulty,
                    default_team=team,
                )

            res = hunter.run(
                cfg["seeds"],
                cancel_event=self._seed_cancel_event,
                on_result=lambda trial, best, done_n, total_n: self._ui_queue.put(
                    ("seed_trial", (trial, best, done_n, total_n))
                ),
            )
            done_event = ("seed_done", res)
        except Exception as exc:
            done_event = ("seed_err", str(exc))
        finally:
            if pool is not None:
                pool.stop()
            if workers == 1 and cli is not None and cli.connected:
                try:
                    cli.replace_all_commands(
                        base_cmds,
                        increment_rerecord=False,
                        auto_resync=False,
                        initial_seed=orig_seed,
                    )
                except Exception:
                    _LOG.warning("Failed to restore baseline commands/seed after seed hunt", exc_info=True)
            if done_event is not None:
                self._ui_queue.put(done_event)

    def _stop_seed_hunt(self) -> None:
        self._seed_cancel_event.set()
        if self._seed_running:
            self.var_seed_status.set("Stopping Seed Hunter after in-flight trial(s)...")

    def _sorted_seed_trials(self) -> list[SeedTrialResult]:
        return sorted(
            self._seed_trials.values(),
            key=lambda tr: (-float(tr.score), int(tr.tick), int(tr.seed)),
        )

    def _rerender_seed_results_tree(self) -> None:
        ranked = self._sorted_seed_trials()
        rows: list[tuple[str, tuple[Any, ...]]] = []
        for idx, tr in enumerate(ranked):
            seed_label = f"★ {tr.seed}" if idx == 0 else str(tr.seed)
            army = f"P:{tr.player_alive}({tr.player_hp:.0f}) / E:{tr.enemy_alive}({tr.enemy_hp:.0f})"
            rows.append(
                (
                    f"seed_{tr.seed}",
                    (
                        seed_label,
                        f"{tr.score:.2f}",
                        format_seed_outcome(tr),
                        f"${tr.player_credits:.0f}",
                        army,
                        tr.ai_summary or "-",
                    ),
                )
            )
        self._repopulate_treeview_preserving_view(self.seed_tree, rows)

    def _handle_ui_seed_trial(self, payload: Any) -> None:
        trial, best, done_n, total_n = payload
        if isinstance(trial, SeedTrialResult):
            self._seed_trials[int(trial.seed)] = trial
        self._rerender_seed_results_tree()
        best_note = f" | Best seed={best.seed} (score={best.score:.2f})" if best is not None else ""
        self.var_seed_status.set(f"Tested {done_n}/{total_n} seeds{best_note}")

    def _handle_ui_seed_done(self, res: Any) -> None:
        self._seed_running = False
        self.btn_seed_start.configure(state="normal")
        self.btn_seed_stop.configure(state="disabled")
        if not isinstance(res, SeedHuntResult):
            return
        self._seed_last_result = res
        for tr in res.results:
            self._seed_trials[int(tr.seed)] = tr
        self._rerender_seed_results_tree()
        tag = "CANCELLED" if res.cancelled else "DONE"
        if res.best is not None:
            self.var_seed_status.set(
                f"[{tag}] Tested {res.seeds_tested} seed(s) in {res.elapsed_s:.1f}s | "
                f"Best: seed={res.best.seed} score={res.best.score:.2f} ({format_seed_outcome(res.best)})"
            )
        else:
            self.var_seed_status.set(f"[{tag}] Tested {res.seeds_tested} seed(s) in {res.elapsed_s:.1f}s (no winner)")

    def _handle_ui_seed_err(self, payload: Any) -> None:
        self._seed_running = False
        self.btn_seed_start.configure(state="normal")
        self.btn_seed_stop.configure(state="disabled")
        self.var_seed_status.set(f"Seed Hunter error: {payload}")
        self._set_local_toast(f"Seed Hunter error: {payload}")

    def _handle_ui_seed_applied(self, payload: Any) -> None:
        seed, _res = payload
        self._set_local_toast(f"Applied seed {seed} to timeline (Undo available).")

    def _selected_seed_trial(self) -> SeedTrialResult | None:
        sel = self.seed_tree.selection()
        if sel:
            iid = str(sel[0])
            if iid.startswith("seed_"):
                try:
                    seed_val = int(iid.split("_", 1)[1])
                    if seed_val in self._seed_trials:
                        return self._seed_trials[seed_val]
                except ValueError:
                    pass
        if self._seed_last_result is not None and self._seed_last_result.best is not None:
            return self._seed_last_result.best
        ranked = self._sorted_seed_trials()
        return ranked[0] if ranked else None

    def _apply_selected_seed_to_timeline(self) -> None:
        trial = self._selected_seed_trial()
        if trial is None:
            self._set_local_toast("No seed result selected to apply.", hold_seconds=2.5)
            return
        seed = int(trial.seed)
        self._push_undo(f"Apply Seed {seed}")

        cmds = copy.deepcopy(self.movie_commands)
        cli = self.client
        if cli is not None and cli.connected:
            auto_resync = bool(self.var_auto_resync.get())

            def worker() -> None:
                try:
                    res = cli.replace_all_commands(
                        cmds,
                        increment_rerecord=True,
                        auto_resync=auto_resync,
                        initial_seed=seed,
                    )
                    mv = cli.get_movie()
                    self._ui_queue.put(("movie", mv))
                    self._ui_queue.put(("seed_applied", (seed, res)))
                except Exception as exc:
                    _LOG.warning("seed.apply failed: %s", exc, exc_info=True)
                    self._ui_queue.put(("rpc_err", ("seed.apply", str(exc))))

            self._submit_rpc(worker, label="seed.apply")
            return

        if isinstance(self.movie_header, dict):
            self.movie_header["initialSeed"] = seed
        else:
            self.movie_header = {"record": "header", "mapName": self._active_map_name(), "initialSeed": seed}
        if self.offline_movie is not None:
            self.offline_movie.header["initialSeed"] = seed
        self._refresh_command_table()
        self._set_local_toast(f"Applied offline seed {seed} to timeline (Undo available).")

    def _build_seed_branch_movie(self, seed: int) -> RwtasMovie:
        header = copy.deepcopy(self.movie_header) if isinstance(self.movie_header, dict) else {}
        if "record" not in header:
            header["record"] = "header"
        if not header.get("mapName"):
            header["mapName"] = self._active_map_name()
        header["initialSeed"] = int(seed)

        units = copy.deepcopy(self.movie_units)
        if not units and self.offline_movie is not None:
            units = copy.deepcopy(self.offline_movie.units)
        checkpoints = checkpoints_dict_to_list(self.movie_checkpoints)
        if not checkpoints and self.offline_movie is not None:
            checkpoints = copy.deepcopy(self.offline_movie.checkpoints)

        return RwtasMovie(
            header=header,
            units=units,
            commands=copy.deepcopy(self.movie_commands),
            checkpoints=checkpoints,
        )

    def _save_seed_branch(self, trial: SeedTrialResult, name: str) -> BranchInfo:
        movie = self._build_seed_branch_movie(int(trial.seed))
        info = self.branch_manager.save_branch(
            name=name.strip(),
            map_name=self._active_map_name(),
            movie=movie,
            tick=int(trial.tick),
            igt_ms=int(trial.igt_ms),
            notes=f"seed={trial.seed} score={trial.score:.2f} {trial.ai_summary}".strip(),
        )
        self._refresh_branches()
        return info

    def _save_selected_seed_as_branch(self) -> None:
        trial = self._selected_seed_trial()
        if trial is None:
            self._set_local_toast("No seed result selected to save.", hold_seconds=2.5)
            return
        name = simpledialog.askstring(
            "Save Seed as Branch",
            "Branch name:",
            initialvalue=f"seed_{trial.seed}",
            parent=self.root,
        )
        if not name or not name.strip():
            return
        info = self._save_seed_branch(trial, name)
        self._set_local_toast(f"Saved branch '{info.name}' (seed={trial.seed}, score={trial.score:.2f})")

    def _export_seed_report_json(self) -> None:
        res = self._seed_last_result
        if res is None:
            ranked = self._sorted_seed_trials()
            if not ranked:
                self._set_local_toast("No seed hunt results to export.", hold_seconds=2.5)
                return
            res = SeedHuntResult(
                seeds_tested=len(ranked),
                objective_name=self.var_seed_objective.get().strip() or "ai_weakness",
                eval_tick=int(self.var_seed_eval_tick.get().strip() or "0")
                if not self.var_seed_auto_cutoff.get()
                else 0,
                auto_cutoff=bool(self.var_seed_auto_cutoff.get()),
                elapsed_s=0.0,
                cancelled=False,
                best=ranked[0],
                results=ranked,
            )
        path = filedialog.asksaveasfilename(
            title="Export Seed Hunter Report JSON",
            defaultextension=".json",
            initialfile="seed_hunt_report.json",
            filetypes=[("JSON Report", "*.json"), ("All Files", "*.*")],
        )
        if not path:
            return
        try:
            saved = res.save_report(path)
            self._set_local_toast(f"Exported Seed Hunter report: {saved.name}")
        except Exception as exc:
            messagebox.showerror("Export Failed", str(exc), parent=self.root)
