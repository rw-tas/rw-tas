"""Modal and read-only dialogs for RW-TAS Studio (Command Editor, Branch Diff, Optimizer Guide)."""

from __future__ import annotations

import copy
import tkinter as tk
from collections.abc import Callable
from pathlib import Path
from tkinter import filedialog, messagebox, ttk
from typing import Any

from ..branches import BranchDiffResult, BranchInfo, BranchManager, diff_branch_commands
from ..launcher import (
    LauncherConfig,
    detect_steam_rw_dir,
    find_agent_jar,
    is_valid_rw_install_dir,
)
from ..preferences import (
    HOTKEY_ACTION_LABELS,
    HOTKEY_PRESETS,
    KNOWN_LWJGL_KEYS,
    RING_SCOPES,
    UserPreferences,
    default_hotkeys_for_preset,
    normalize_ring_scope,
)
from .validators import (
    WAYPOINT_TYPES,
    is_valid_float_input,
    is_valid_int_input,
    is_valid_uint_input,
    is_valid_unit_id_list_input,
)


class CommandEditorDialog(tk.Toplevel):
    """Modal dialog for adding or editing a single .rwtas command."""

    _KIND_EXCLUSIVE_KEYS: tuple[str, ...] = (
        "wp",
        "action",
        "actionX",
        "actionY",
        "actionTarget",
        "rallyX",
        "rallyY",
        "attackMode",
        "stop",
        "dedup",
    )

    def __init__(
        self,
        parent: tk.Misc,
        title: str,
        initial: dict[str, Any] | None = None,
        default_tick: int = 0,
        default_team: int = 0,
        *,
        modal: bool = True,
    ) -> None:
        super().__init__(parent)
        self.title(title)
        self.resizable(False, False)
        if isinstance(parent, tk.Wm):
            self.transient(parent)
        if modal:
            self.grab_set()
        self.configure(bg="#1e222a")
        self.result: dict[str, Any] | None = None

        cmd = copy.deepcopy(initial) if isinstance(initial, dict) else {}
        self._initial: dict[str, Any] = cmd
        raw_wp = cmd.get("wp")
        wp: dict[str, Any] = raw_wp if isinstance(raw_wp, dict) else {}

        self.var_tick = tk.StringVar(self, value=str(cmd.get("tick", default_tick)))
        self.var_team = tk.StringVar(self, value=str(cmd.get("team", default_team)))
        self.var_units = tk.StringVar(self, value=",".join(str(u) for u in cmd.get("units", [])))

        kind_default = "waypoint"
        if cmd.get("action"):
            kind_default = "action"
        elif "rallyX" in cmd or "rallyY" in cmd:
            kind_default = "rally"
        elif cmd.get("attackMode") and not wp:
            kind_default = "attackMode"
        elif cmd.get("stop") and not wp:
            kind_default = "stop"
        self._initial_kind = kind_default
        self.var_kind = tk.StringVar(self, value=kind_default)

        self.var_wp_type = tk.StringVar(self, value=str(wp.get("type", "move")))
        self.var_x = tk.StringVar(self, value=str(wp.get("x", cmd.get("rallyX", cmd.get("actionX", 0.0)))))
        self.var_y = tk.StringVar(self, value=str(wp.get("y", cmd.get("rallyY", cmd.get("actionY", 0.0)))))
        self.var_target_unit = tk.StringVar(self, value=str(wp.get("targetUnit", cmd.get("actionTarget", -1))))
        self.var_build_type = tk.StringVar(self, value=str(wp.get("buildType", "")))
        self.var_action_id = tk.StringVar(self, value=str(cmd.get("action", "")))
        self.var_attack_mode = tk.StringVar(self, value=str(cmd.get("attackMode", "")))
        self.var_queue = tk.BooleanVar(self, value=bool(cmd.get("queue", False)))
        self.var_replace = tk.BooleanVar(self, value=bool(cmd.get("replace", False)))
        self.var_undo = tk.BooleanVar(self, value=bool(cmd.get("undo", False)))

        v_uint = (self.register(is_valid_uint_input), "%P")
        v_int = (self.register(is_valid_int_input), "%P")
        v_float = (self.register(is_valid_float_input), "%P")
        v_ids = (self.register(is_valid_unit_id_list_input), "%P")

        frm = ttk.Frame(self, padding=12)
        frm.pack(fill="both", expand=True)

        rows: list[tuple[str, ttk.Widget]] = [
            ("Tick:", ttk.Entry(frm, textvariable=self.var_tick, width=16, validate="key", validatecommand=v_uint)),
            ("Team ID:", ttk.Entry(frm, textvariable=self.var_team, width=16, validate="key", validatecommand=v_int)),
            ("Unit IDs (comma-sep):", ttk.Entry(frm, textvariable=self.var_units, width=28, validate="key", validatecommand=v_ids)),
            (
                "Command Kind:",
                ttk.Combobox(
                    frm,
                    textvariable=self.var_kind,
                    values=["waypoint", "action", "rally", "attackMode", "stop"],
                    state="readonly",
                    width=16,
                ),
            ),
            (
                "Waypoint Type:",
                ttk.Combobox(frm, textvariable=self.var_wp_type, values=WAYPOINT_TYPES, width=16),
            ),
            ("World X:", ttk.Entry(frm, textvariable=self.var_x, width=16, validate="key", validatecommand=v_float)),
            ("World Y:", ttk.Entry(frm, textvariable=self.var_y, width=16, validate="key", validatecommand=v_float)),
            ("Target Unit ID (-1=none):", ttk.Entry(frm, textvariable=self.var_target_unit, width=16, validate="key", validatecommand=v_int)),
            ("Build Unit Type:", ttk.Entry(frm, textvariable=self.var_build_type, width=24)),
            ("Special Action ID:", ttk.Entry(frm, textvariable=self.var_action_id, width=24)),
            (
                "Attack Mode (Stance):",
                ttk.Combobox(
                    frm,
                    textvariable=self.var_attack_mode,
                    values=["", "aggressive", "defensive", "holdFire", "onlyInRange", "outOfRange"],
                    width=20,
                ),
            ),
        ]
        for r, (label, widget) in enumerate(rows):
            ttk.Label(frm, text=label).grid(row=r, column=0, sticky="w", pady=3, padx=(0, 8))
            widget.grid(row=r, column=1, sticky="ew", pady=3)

        flags_row = len(rows)
        flags_frm = ttk.Frame(frm)
        flags_frm.grid(row=flags_row, column=0, columnspan=2, sticky="w", pady=(6, 8))
        ttk.Checkbutton(flags_frm, text="Shift-Queue (queue)", variable=self.var_queue).pack(side="left", padx=(0, 10))
        ttk.Checkbutton(flags_frm, text="Replace Active", variable=self.var_replace).pack(side="left", padx=(0, 10))
        ttk.Checkbutton(flags_frm, text="Undo / Cancel", variable=self.var_undo).pack(side="left")

        btn_frm = ttk.Frame(frm)
        btn_frm.grid(row=flags_row + 1, column=0, columnspan=2, sticky="e")
        ttk.Button(btn_frm, text="Cancel", command=self.destroy).pack(side="right", padx=(6, 0))
        ttk.Button(btn_frm, text="OK", command=self._on_ok).pack(side="right")

        self.bind("<Return>", lambda _e: self._on_ok())
        self.bind("<Escape>", lambda _e: self.destroy())
        if modal:
            self.wait_window(self)

    def _populate_waypoint_fields(
        self,
        out: dict[str, Any],
        x: float,
        y: float,
        target_unit: int,
    ) -> None:
        raw_old_wp = self._initial.get("wp")
        wp: dict[str, Any] = copy.deepcopy(raw_old_wp) if isinstance(raw_old_wp, dict) else {}
        wp["type"] = self.var_wp_type.get().strip() or "move"
        wp["x"] = x
        wp["y"] = y
        if target_unit >= 0:
            wp["targetUnit"] = target_unit
        else:
            wp.pop("targetUnit", None)
        btype = self.var_build_type.get().strip()
        if btype:
            wp["buildType"] = btype
            if "buildQueue" not in wp:
                wp["buildQueue"] = 1
        else:
            wp.pop("buildType", None)
        out["wp"] = wp

    def _populate_kind_fields(
        self,
        out: dict[str, Any],
        kind: str,
        x: float,
        y: float,
        target_unit: int,
    ) -> bool:
        if kind == "waypoint":
            self._populate_waypoint_fields(out, x, y, target_unit)
        elif kind == "action":
            aid = self.var_action_id.get().strip()
            if not aid:
                messagebox.showerror("Invalid Input", "Special Action ID is required.", parent=self)
                return False
            out["action"] = aid
            had_action_xy = "actionX" in self._initial or "actionY" in self._initial
            if x != 0.0 or y != 0.0 or had_action_xy:
                out["actionX"] = x
                out["actionY"] = y
            else:
                out.pop("actionX", None)
                out.pop("actionY", None)
            if target_unit >= 0:
                out["actionTarget"] = target_unit
            else:
                out.pop("actionTarget", None)
        elif kind == "rally":
            out["rallyX"] = x
            out["rallyY"] = y
        elif kind == "attackMode":
            am = self.var_attack_mode.get().strip()
            if not am:
                messagebox.showerror("Invalid Input", "Attack Mode is required.", parent=self)
                return False
            out["attackMode"] = am
        elif kind == "stop":
            out["stop"] = True
        return True

    def _on_ok(self) -> None:
        try:
            tick = max(0, int(self.var_tick.get().strip()))
            team = int(self.var_team.get().strip())
            unit_ids = [int(s.strip()) for s in self.var_units.get().split(",") if s.strip()]
            x = float(self.var_x.get().strip() or "0")
            y = float(self.var_y.get().strip() or "0")
            target_unit = int(self.var_target_unit.get().strip() or "-1")
        except ValueError as exc:
            messagebox.showerror("Invalid Input", str(exc), parent=self)
            return

        kind = self.var_kind.get()
        # Preserve all untouched/rare command fields from initial command when editing.
        out: dict[str, Any] = copy.deepcopy(self._initial)
        if self._initial and kind != self._initial_kind:
            for key in self._KIND_EXCLUSIVE_KEYS:
                out.pop(key, None)

        out["record"] = "cmd"
        out["tick"] = tick
        out["team"] = team
        out["units"] = unit_ids

        old_tags = self._initial.get("unitTags")
        if isinstance(old_tags, list) and len(old_tags) == len(unit_ids) and len(unit_ids) > 0:
            out["unitTags"] = list(old_tags)
        else:
            out.pop("unitTags", None)

        for flag_key, flag_var in (("queue", self.var_queue), ("replace", self.var_replace), ("undo", self.var_undo)):
            if flag_var.get():
                out[flag_key] = True
            else:
                out.pop(flag_key, None)

        am = self.var_attack_mode.get().strip()
        if am:
            out["attackMode"] = am
        elif kind != "attackMode":
            out.pop("attackMode", None)

        if not self._populate_kind_fields(out, kind, x, y, target_unit):
            return
        self.result = out
        self.destroy()


class BranchDiffDialog(tk.Toplevel):
    """Purely static side-by-side Branch Diff Viewer (Phase 10B; zero live agent seeks)."""

    CURRENT_LABEL = "<Current Timeline>"

    def __init__(
        self,
        parent: tk.Misc,
        branch_manager: BranchManager,
        branches: list[BranchInfo],
        current_info: BranchInfo,
        current_commands: list[dict[str, Any]],
        initial_left_name: str | None = None,
        initial_right_name: str | None = None,
    ) -> None:
        super().__init__(parent)
        self.title("Static Branch Diff Viewer (Read-Only)")
        self.geometry("1040x620")
        self.minsize(780, 460)
        if isinstance(parent, tk.Wm):
            self.transient(parent)
        self.configure(bg="#1e222a")

        self.branch_manager = branch_manager
        self._entries: dict[str, BranchInfo] = {self.CURRENT_LABEL: current_info}
        for b in branches:
            self._entries[b.name] = b
        self._current_commands = list(current_commands)
        self._cmd_cache: dict[str, list[dict[str, Any]]] = {self.CURRENT_LABEL: self._current_commands}
        self.last_diff: BranchDiffResult | None = None

        names = list(self._entries.keys())
        left_def = (
            initial_left_name
            if initial_left_name in self._entries
            else (branches[0].name if branches else self.CURRENT_LABEL)
        )
        right_def = initial_right_name if initial_right_name in self._entries else self.CURRENT_LABEL

        self.var_left = tk.StringVar(self, value=left_def)
        self.var_right = tk.StringVar(self, value=right_def)
        self.var_changes_only = tk.BooleanVar(self, value=True)
        self.var_meta_summary = tk.StringVar(self, value="")
        self.var_counts = tk.StringVar(self, value="")

        top = ttk.Frame(self, padding=(8, 8, 8, 4))
        top.pack(fill="x")
        ttk.Label(top, text="Left:").pack(side="left")
        cb_left = ttk.Combobox(top, textvariable=self.var_left, values=names, state="readonly", width=26)
        cb_left.pack(side="left", padx=(4, 8))
        cb_left.bind("<<ComboboxSelected>>", lambda _e: self.recompute_diff())

        ttk.Button(top, text="Swap <->", width=9, command=self._swap_sides).pack(side="left", padx=(0, 8))

        ttk.Label(top, text="Right:").pack(side="left")
        cb_right = ttk.Combobox(top, textvariable=self.var_right, values=names, state="readonly", width=26)
        cb_right.pack(side="left", padx=(4, 12))
        cb_right.bind("<<ComboboxSelected>>", lambda _e: self.recompute_diff())

        ttk.Checkbutton(
            top,
            text="Changes Only",
            variable=self.var_changes_only,
            command=self._render_rows,
        ).pack(side="left", padx=(0, 8))
        ttk.Button(top, text="Close", command=self.destroy).pack(side="right")

        meta_frm = ttk.LabelFrame(self, text="Metadata Comparison (Static — No Live Seek)", padding=6)
        meta_frm.pack(fill="x", padx=8, pady=(0, 6))
        ttk.Label(meta_frm, textvariable=self.var_meta_summary, font=("Consolas", 9), foreground="#d8dee9").pack(anchor="w")
        ttk.Label(meta_frm, textvariable=self.var_counts, font=("Consolas", 9), foreground="#ebcb8b").pack(
            anchor="w", pady=(2, 0)
        )

        body = ttk.Frame(self, padding=(8, 0, 8, 8))
        body.pack(fill="both", expand=True)
        cols = ("tick", "status", "left", "right")
        self.diff_tree = ttk.Treeview(body, columns=cols, show="headings", selectmode="browse")
        self.diff_tree.heading("tick", text="Tick")
        self.diff_tree.heading("status", text="Status")
        self.diff_tree.heading("left", text="Left Command")
        self.diff_tree.heading("right", text="Right Command")
        self.diff_tree.column("tick", width=70, anchor="w")
        self.diff_tree.column("status", width=88, anchor="w")
        self.diff_tree.column("left", width=420, anchor="w")
        self.diff_tree.column("right", width=420, anchor="w")
        self.diff_tree.tag_configure("ADDED", foreground="#a3be8c")
        self.diff_tree.tag_configure("REMOVED", foreground="#bf616a")
        self.diff_tree.tag_configure("MODIFIED", foreground="#ebcb8b")
        self.diff_tree.tag_configure("SAME", foreground="#81a1c1")

        sb = ttk.Scrollbar(body, orient="vertical", command=self.diff_tree.yview)
        self.diff_tree.configure(yscrollcommand=sb.set)
        self.diff_tree.pack(side="left", fill="both", expand=True)
        sb.pack(side="right", fill="y")

        self.recompute_diff()

    def _load_cmds_for(self, name: str) -> list[dict[str, Any]]:
        if name in self._cmd_cache:
            return self._cmd_cache[name]
        info = self._entries[name]
        mv = self.branch_manager.load_branch_movie(info)
        self._cmd_cache[name] = list(mv.commands)
        return self._cmd_cache[name]

    def _swap_sides(self) -> None:
        left_val, right_val = self.var_left.get(), self.var_right.get()
        self.var_left.set(right_val)
        self.var_right.set(left_val)
        self.recompute_diff()

    def recompute_diff(self) -> None:
        lname = self.var_left.get()
        rname = self.var_right.get()
        if lname not in self._entries or rname not in self._entries:
            return
        l_info = self._entries[lname]
        r_info = self._entries[rname]
        l_cmds = self._load_cmds_for(lname)
        r_cmds = self._load_cmds_for(rname)
        diff = diff_branch_commands(l_info, l_cmds, r_info, r_cmds)
        self.last_diff = diff

        sha_l = l_info.combined_sha256[:12] if l_info.combined_sha256 else "-"
        sha_r = r_info.combined_sha256[:12] if r_info.combined_sha256 else "-"
        sha_cmp = (
            "MATCH"
            if diff.same_sha256
            else ("DIFFER" if (l_info.combined_sha256 and r_info.combined_sha256) else "N/A")
        )
        self.var_meta_summary.set(
            f"Tick: {l_info.tick} vs {r_info.tick} ({diff.tick_delta:+d})  |  "
            f"IGT: {l_info.igt_ms / 1000.0:.2f}s vs {r_info.igt_ms / 1000.0:.2f}s ({diff.igt_delta_ms / 1000.0:+.2f}s)  |  "
            f"Cmds: {len(l_cmds)} vs {len(r_cmds)} ({diff.command_count_delta:+d})  |  "
            f"RR: {l_info.rerecord_count} vs {r_info.rerecord_count} ({diff.rerecord_delta:+d})  |  "
            f"SHA: {sha_l} vs {sha_r} [{sha_cmp}]"
        )
        self.var_counts.set(
            f"Command Diff Summary -> Added: {diff.added_count}  |  Removed: {diff.removed_count}  |  "
            f"Modified: {diff.modified_count}  |  Unchanged: {diff.same_count}"
        )
        self._render_rows()

    def _render_rows(self) -> None:
        self.diff_tree.delete(*self.diff_tree.get_children())
        if self.last_diff is None:
            return
        changes_only = bool(self.var_changes_only.get())
        for idx, row in enumerate(self.last_diff.rows):
            if changes_only and row.status == "SAME":
                continue
            self.diff_tree.insert(
                "",
                "end",
                iid=str(idx),
                values=(row.tick, row.status, row.left_text, row.right_text),
                tags=(row.status,),
            )


OPTIMIZER_GUIDE_TEXT = (
    "RW-TAS AUTOMATED MICRO/MACRO OPTIMIZER — QUICK GUIDE\n"
    "====================================================\n\n"
    "HOW IT WORKS\n"
    "1. Baseline: Dismisses any mission-start briefing modal automatically, loads your\n"
    "   current movie in PLAYBACK mode, seeds a Greenzone snapshot <= Baseline T, and\n"
    "   scores the unmodified run.\n"
    "2. Trial Loop: For each candidate parameter tuple, mutates the target command,\n"
    "   reloads the Greenzone snapshot <= Baseline T, fast-forwards in Turbo to Eval T\n"
    "   (or until Victory/Auto-Cutoff), and scores the live Memory Watch state.\n"
    "3. Winner: Click 'Apply Best to Timeline' to commit the winning command sequence\n"
    "   back into RW, or 'Save Best as Branch' to keep it as a Named Branch.\n\n"
    "PARAMETERS\n"
    "  Cmd Idx       : 0-based index of the command in the Timeline table to vary.\n"
    "                  Click 'Use Selected' after highlighting a row in the Timeline tab.\n"
    "  Baseline T    : Tick to rewind to before every trial (set slightly before the\n"
    "                  earliest tick your perturbation can touch, e.g. cmd_tick - 10).\n"
    "  Eval T        : Static tick at which to measure & score each trial (ignored when\n"
    "                  'Until Victory (Auto-Cutoff)' is checked).\n"
    "  Until Victory : Runs baseline until Victory (capped by Max Ticks & Timeout).\n"
    "  (Auto-Cutoff)   Once a winning tick T_best is known, EVERY slower trial is\n"
    "                  automatically pruned at T_best so no time is wasted! Whenever a\n"
    "                  faster Victory is found, T_best tightens immediately.\n"
    "  Max Ticks     : Safety tick ceiling in Auto-Cutoff mode (default 30000 = 8 min IGT).\n"
    "  Timeout(s)    : Per-trial wall-clock safety break in seconds (default 45s).\n"
    "  ±dT / step    : Tick shift range [-dT, +dT] and step size (set 0 to disable).\n"
    "  ±dXY / step   : Waypoint X/Y offset range [-dXY, +dXY] and step (set 0 to disable).\n"
    "  Max Trials    : Hard cap on how many unique trials to simulate.\n"
    "  Seed          : Deterministic RNG seed for random / evolutionary strategies.\n"
    "  Target XY     : Destination coordinates used ONLY by the 'move_closer' objective.\n\n"
    "SEARCH STRATEGIES\n"
    "  coordinate_descent : Greedy local hill-climber; sweeps +-step along each axis and\n"
    "                       shrinks step size when no neighbor improves. Best default.\n"
    "  grid               : Exhaustive Cartesian sweep of every discrete grid point.\n"
    "  random             : Seeded uniform random sampling across the search space.\n"
    "  evolutionary       : Seeded elitist genetic algorithm for larger multi-param spaces.\n\n"
    "OBJECTIVES (HIGHER SCORE = BETTER)\n"
    "  combat_advantage : (Player HP - Enemy HP) + (Player Alive - Enemy Alive) * 200.\n"
    "  damage_dealt     : Total enemy HP removed relative to baseline.\n"
    "  economy          : Player credits + Player Alive * 100.\n"
    "  victory_igt      : +1,000,000 - Victory IGT ms on win (faster win = higher score);\n"
    "                     -1,000,000 on defeat; -Enemy HP if pruned/unfinished.\n"
    "  move_closer      : Negative average distance of the command's units to Target XY.\n\n"
    "Full documentation & custom Python scripting examples: docs/OPTIMIZER.md\n"
)


def show_optimizer_help_dialog(parent: tk.Misc) -> tk.Toplevel:
    """Opens the read-only Optimizer Quick Guide window."""
    win = tk.Toplevel(parent)
    win.title("RW-TAS Optimizer — How It Works & Parameter Guide")
    win.geometry("760x580")
    win.configure(bg="#1e222a")
    txt = tk.Text(
        win,
        wrap="word",
        bg="#141820",
        fg="#eceff4",
        font=("Consolas", 9),
        padx=12,
        pady=10,
        relief="flat",
    )
    sb = ttk.Scrollbar(win, orient="vertical", command=txt.yview)
    txt.configure(yscrollcommand=sb.set)
    txt.pack(side="left", fill="both", expand=True)
    sb.pack(side="right", fill="y")
    txt.insert("1.0", OPTIMIZER_GUIDE_TEXT)
    txt.configure(state="disabled")
    return win


class LaunchSettingsDialog(tk.Toplevel):
    """Modal dialog for Steam Rusted Warfare auto-detect, manual folder pick, and launch options."""

    def __init__(
        self,
        parent: tk.Misc,
        initial: LauncherConfig,
        *,
        auto_launch_label: str = "Save & Launch RW",
    ) -> None:
        super().__init__(parent)
        self.title("Launch Rusted Warfare — RW-TAS Setup")
        self.resizable(False, False)
        if isinstance(parent, tk.Wm):
            self.transient(parent)
        self.grab_set()
        self.configure(bg="#1e222a")

        cfg = initial.normalized()
        self.result: LauncherConfig | None = None
        self.launch_requested: bool = False

        self.var_rw_dir = tk.StringVar(self, value=cfg.steam_rw_dir)
        self.var_arch = tk.StringVar(self, value=cfg.arch)
        self.var_width = tk.StringVar(self, value=str(cfg.width))
        self.var_height = tk.StringVar(self, value=str(cfg.height))
        self.var_port = tk.StringVar(self, value=str(cfg.ipc_port))
        self.var_heap = tk.StringVar(self, value="" if cfg.max_heap_mb is None else str(cfg.max_heap_mb))
        self.var_start_paused = tk.BooleanVar(self, value=cfg.start_paused)
        self.var_no_sound = tk.BooleanVar(self, value=cfg.no_sound)
        self.var_auto_dismiss = tk.BooleanVar(self, value=cfg.auto_dismiss_briefing)
        self.var_status = tk.StringVar(self, value="")

        v_uint = (self.register(is_valid_uint_input), "%P")

        frm = ttk.Frame(self, padding=12)
        frm.pack(fill="both", expand=True)

        ttk.Label(frm, text="Steam Rusted Warfare Folder (read-only):").grid(row=0, column=0, columnspan=3, sticky="w")
        ent_dir = ttk.Entry(frm, textvariable=self.var_rw_dir, width=56)
        ent_dir.grid(row=1, column=0, sticky="ew", pady=(3, 6), padx=(0, 6))
        ttk.Button(frm, text="Browse...", command=self._browse_rw_dir).grid(row=1, column=1, padx=(0, 4))
        ttk.Button(frm, text="Auto-Detect", command=self._auto_detect_dir).grid(row=1, column=2)

        opts = ttk.Frame(frm)
        opts.grid(row=2, column=0, columnspan=3, sticky="ew", pady=(4, 6))
        ttk.Label(opts, text="Bundled JVM:").pack(side="left")
        ttk.Combobox(opts, textvariable=self.var_arch, values=["64", "32"], state="readonly", width=5).pack(
            side="left", padx=(4, 10)
        )
        ttk.Label(opts, text="Window:").pack(side="left")
        ttk.Entry(opts, textvariable=self.var_width, width=6, validate="key", validatecommand=v_uint).pack(
            side="left", padx=(4, 2)
        )
        ttk.Label(opts, text="x").pack(side="left")
        ttk.Entry(opts, textvariable=self.var_height, width=6, validate="key", validatecommand=v_uint).pack(
            side="left", padx=(2, 10)
        )
        ttk.Label(opts, text="IPC Port:").pack(side="left")
        ttk.Entry(opts, textvariable=self.var_port, width=7, validate="key", validatecommand=v_uint).pack(
            side="left", padx=(4, 10)
        )
        ttk.Label(opts, text="Heap MB (opt):").pack(side="left")
        ttk.Entry(opts, textvariable=self.var_heap, width=6, validate="key", validatecommand=v_uint).pack(
            side="left", padx=(4, 0)
        )

        flags = ttk.Frame(frm)
        flags.grid(row=3, column=0, columnspan=3, sticky="w", pady=(2, 8))
        ttk.Checkbutton(flags, text="Start Paused (T0)", variable=self.var_start_paused).pack(side="left", padx=(0, 12))
        ttk.Checkbutton(flags, text="No Sound / Music", variable=self.var_no_sound).pack(side="left", padx=(0, 12))
        ttk.Checkbutton(flags, text="Auto-Dismiss Briefing", variable=self.var_auto_dismiss).pack(side="left")

        self.lbl_status = ttk.Label(frm, textvariable=self.var_status, font=("Consolas", 9), foreground="#a3be8c")
        self.lbl_status.grid(row=4, column=0, columnspan=3, sticky="w", pady=(0, 8))

        btns = ttk.Frame(frm)
        btns.grid(row=5, column=0, columnspan=3, sticky="e")
        ttk.Button(btns, text="Cancel", command=self.destroy).pack(side="right", padx=(6, 0))
        ttk.Button(btns, text="Save Only", command=lambda: self._accept(launch=False)).pack(side="right", padx=(6, 0))
        ttk.Button(
            btns, text=auto_launch_label, style="Accent.TButton", command=lambda: self._accept(launch=True)
        ).pack(side="right")

        self.var_rw_dir.trace_add("write", lambda *_a: self._refresh_status())
        self._refresh_status()
        self.bind("<Escape>", lambda _e: self.destroy())
        self.wait_window(self)

    def _browse_rw_dir(self) -> None:
        initial = self.var_rw_dir.get().strip() or None
        chosen = filedialog.askdirectory(
            title="Select Steam Rusted Warfare Folder (containing game-lib.jar)",
            initialdir=initial if (initial and Path(initial).is_dir()) else None,
            parent=self,
        )
        if chosen:
            self.var_rw_dir.set(chosen)

    def _auto_detect_dir(self) -> None:
        found = detect_steam_rw_dir()
        if found is not None:
            self.var_rw_dir.set(str(found))
            self._refresh_status()
        else:
            self.var_status.set("Could not auto-detect Steam Rusted Warfare — click Browse... to locate game-lib.jar.")
            self.lbl_status.configure(foreground="#ebcb8b")

    def _refresh_status(self) -> None:
        rw_dir = self.var_rw_dir.get().strip()
        jar = find_agent_jar()
        if not is_valid_rw_install_dir(rw_dir):
            self.var_status.set("Rusted Warfare folder invalid (must contain game-lib.jar and libs/).")
            self.lbl_status.configure(foreground="#bf616a")
        elif jar is None:
            self.var_status.set("rw-tas-agent.jar not found (build via gradlew :agent:shadowJar or use release ZIP).")
            self.lbl_status.configure(foreground="#ebcb8b")
        else:
            self.var_status.set(f"Ready: game-lib.jar verified | Agent: {jar.name}")
            self.lbl_status.configure(foreground="#a3be8c")

    def _accept(self, launch: bool) -> None:
        rw_dir = self.var_rw_dir.get().strip()
        if launch and not is_valid_rw_install_dir(rw_dir):
            messagebox.showerror(
                "Invalid Rusted Warfare Folder",
                "Please select your Steam Rusted Warfare folder containing game-lib.jar and libs/.",
                parent=self,
            )
            return
        try:
            width = int(self.var_width.get().strip() or "1280")
            height = int(self.var_height.get().strip() or "720")
            port = int(self.var_port.get().strip() or "43980")
            raw_heap = self.var_heap.get().strip()
            heap = int(raw_heap) if raw_heap else None
        except ValueError as exc:
            messagebox.showerror("Invalid Number", str(exc), parent=self)
            return

        self.result = LauncherConfig(
            steam_rw_dir=rw_dir,
            arch=self.var_arch.get().strip() or "64",
            width=width,
            height=height,
            start_paused=bool(self.var_start_paused.get()),
            no_sound=bool(self.var_no_sound.get()),
            auto_dismiss_briefing=bool(self.var_auto_dismiss.get()),
            ipc_port=port,
            max_heap_mb=heap,
        ).normalized()
        self.launch_requested = launch
        self.destroy()


class PreferencesDialog(tk.Toplevel):
    """Modal dialog for configurable LWJGL hotkeys (keyboard presets + overrides) and TAStudio preferences."""

    def __init__(
        self,
        parent: tk.Misc,
        initial: UserPreferences,
        *,
        on_export_diagnostics: Callable[[tk.Misc], None] | None = None,
        modal: bool = True,
    ) -> None:
        super().__init__(parent)
        self.title("RW-TAS Preferences & Configurable Hotkeys")
        self.geometry("680x615")
        self.minsize(600, 520)
        if isinstance(parent, tk.Wm):
            self.transient(parent)
        if modal:
            self.grab_set()
        self.configure(bg="#1e222a")

        prefs = initial.normalized()
        self.result: UserPreferences | None = None
        self._initial = prefs
        self._on_export_diagnostics = on_export_diagnostics

        self.var_preset = tk.StringVar(self, value=prefs.hotkey_preset)
        self.var_auto_resync = tk.BooleanVar(self, value=prefs.auto_resync)
        self.var_mem_auto = tk.BooleanVar(self, value=prefs.mem_autorefresh)
        self.var_mem_player = tk.BooleanVar(self, value=prefs.mem_player_only)
        self.var_mem_hide_trees = tk.BooleanVar(self, value=prefs.mem_hide_trees)
        self.var_hud_overlay = tk.BooleanVar(self, value=prefs.hud_waypoint_overlay)
        self.var_hud_lookahead = tk.StringVar(self, value=str(prefs.hud_overlay_lookahead_ticks))
        self.var_hud_attack_rings = tk.BooleanVar(self, value=prefs.hud_attack_range_rings)
        self.var_hud_sight_rings = tk.BooleanVar(self, value=prefs.hud_sight_range_rings)
        self.var_hud_ring_scope = tk.StringVar(self, value=prefs.hud_ring_scope)
        self.var_hud_astar_paths = tk.BooleanVar(self, value=prefs.hud_astar_paths)
        self.var_last_movie_dir = tk.StringVar(self, value=prefs.last_movie_dir)
        self.var_last_script_dir = tk.StringVar(self, value=prefs.last_script_dir)
        self._hotkey_vars: dict[str, tk.StringVar] = {
            k: tk.StringVar(self, value=prefs.hotkeys.get(k, default))
            for k, _, default in HOTKEY_ACTION_LABELS
        }
        self._clear_recent: bool = False

        v_uint = (self.register(is_valid_uint_input), "%P")

        nb = ttk.Notebook(self)
        nb.pack(fill="both", expand=True, padx=10, pady=(10, 6))

        # Tab 1: Keyboard Hotkeys
        hk_tab = ttk.Frame(nb, padding=8)
        nb.add(hk_tab, text="In-Game Hotkeys")

        top_hk = ttk.Frame(hk_tab)
        top_hk.pack(fill="x", pady=(0, 6))
        ttk.Label(top_hk, text="Keyboard Layout Preset:").pack(side="left")
        cb_preset = ttk.Combobox(
            top_hk,
            textvariable=self.var_preset,
            values=list(HOTKEY_PRESETS.keys()),
            state="readonly",
            width=12,
        )
        cb_preset.pack(side="left", padx=(6, 6))
        ttk.Button(top_hk, text="Apply Preset", command=self._apply_preset).pack(side="left", padx=2)
        ttk.Button(top_hk, text="Reset US Defaults", command=self._reset_us).pack(side="left", padx=4)
        ttk.Label(
            top_hk,
            text="Saves rwtas-hotkeys.properties & live-syncs to RW",
            font=("Segoe UI", 8),
            foreground="#81a1c1",
        ).pack(side="right")

        list_container = ttk.Frame(hk_tab)
        list_container.pack(fill="both", expand=True)
        canvas = tk.Canvas(list_container, bg="#1e222a", highlightthickness=0)
        sb = ttk.Scrollbar(list_container, orient="vertical", command=canvas.yview)
        inner = ttk.Frame(canvas, padding=4)
        inner.bind("<Configure>", lambda _e: canvas.configure(scrollregion=canvas.bbox("all")))
        canvas.create_window((0, 0), window=inner, anchor="nw")
        canvas.configure(yscrollcommand=sb.set)
        canvas.pack(side="left", fill="both", expand=True)
        sb.pack(side="right", fill="y")

        ttk.Label(inner, text="Action", font=("Segoe UI", 9, "bold")).grid(row=0, column=0, sticky="w", padx=(0, 12), pady=2)
        ttk.Label(inner, text="Key Name / Scan Code", font=("Segoe UI", 9, "bold")).grid(row=0, column=1, sticky="w", pady=2)
        for row_idx, (action_key, desc, _def) in enumerate(HOTKEY_ACTION_LABELS, start=1):
            ttk.Label(inner, text=f"{desc} ({action_key}):").grid(row=row_idx, column=0, sticky="w", padx=(0, 12), pady=2)
            ttk.Combobox(
                inner,
                textvariable=self._hotkey_vars[action_key],
                values=list(KNOWN_LWJGL_KEYS),
                width=16,
            ).grid(row=row_idx, column=1, sticky="w", pady=2)

        # Tab 2: General & HUD Overlay Preferences
        gen_tab = ttk.Frame(nb, padding=10)
        nb.add(gen_tab, text="General & HUD Overlay")

        ttk.Checkbutton(
            gen_tab, text="Enable Auto-Resync on timeline edits by default", variable=self.var_auto_resync
        ).grid(row=0, column=0, columnspan=2, sticky="w", pady=4)
        ttk.Checkbutton(
            gen_tab, text="Auto-refresh Live Memory Watch tab", variable=self.var_mem_auto
        ).grid(row=1, column=0, columnspan=2, sticky="w", pady=4)
        ttk.Checkbutton(
            gen_tab, text="Filter Live Memory Watch to Player Team only", variable=self.var_mem_player
        ).grid(row=2, column=0, columnspan=2, sticky="w", pady=4)
        ttk.Checkbutton(
            gen_tab, text="Hide map Trees in Live Memory Watch", variable=self.var_mem_hide_trees
        ).grid(row=3, column=0, columnspan=2, sticky="w", pady=4)

        ttk.Separator(gen_tab, orient="horizontal").grid(row=4, column=0, columnspan=2, sticky="ew", pady=10)
        ttk.Checkbutton(
            gen_tab,
            text="Enable In-Game HUD Waypoint & Prediction Overlay (also toggled by Shift+F7 / Insert)",
            variable=self.var_hud_overlay,
        ).grid(row=5, column=0, columnspan=2, sticky="w", pady=4)
        ttk.Label(gen_tab, text="Overlay Lookahead Window (ticks, 60 = 1s):").grid(row=6, column=0, sticky="w", pady=4)
        ttk.Entry(
            gen_tab, textvariable=self.var_hud_lookahead, width=10, validate="key", validatecommand=v_uint
        ).grid(row=6, column=1, sticky="w", pady=4)
        ttk.Checkbutton(
            gen_tab,
            text="Show In-Game HUD Attack Range Rings (enemy rings strictly respect Fog of War)",
            variable=self.var_hud_attack_rings,
        ).grid(row=7, column=0, columnspan=2, sticky="w", pady=3)
        ttk.Checkbutton(
            gen_tab,
            text="Show In-Game HUD Sight Range Rings (enemy rings strictly respect Fog of War)",
            variable=self.var_hud_sight_rings,
        ).grid(row=8, column=0, columnspan=2, sticky="w", pady=3)
        ttk.Label(gen_tab, text="In-Game HUD Ring Scope:").grid(row=9, column=0, sticky="w", pady=4)
        ttk.Combobox(
            gen_tab,
            textvariable=self.var_hud_ring_scope,
            values=list(RING_SCOPES),
            state="readonly",
            width=16,
        ).grid(row=9, column=1, sticky="w", pady=4)
        ttk.Checkbutton(
            gen_tab,
            text="A* Paths (HUD, FoW-safe)",
            variable=self.var_hud_astar_paths,
        ).grid(row=10, column=0, columnspan=2, sticky="w", pady=3)

        ttk.Separator(gen_tab, orient="horizontal").grid(row=11, column=0, columnspan=2, sticky="ew", pady=10)
        ttk.Label(gen_tab, text="Default Movie Folder:").grid(row=12, column=0, sticky="w", pady=4)
        ttk.Entry(gen_tab, textvariable=self.var_last_movie_dir, width=42).grid(row=12, column=1, sticky="ew", pady=4)
        ttk.Label(gen_tab, text="Default Script Folder:").grid(row=13, column=0, sticky="w", pady=4)
        ttk.Entry(gen_tab, textvariable=self.var_last_script_dir, width=42).grid(row=13, column=1, sticky="ew", pady=4)
        self.btn_clear_recent = ttk.Button(
            gen_tab,
            text=f"Clear Recent Movies List ({len(prefs.recent_movies)})",
            command=self._mark_clear_recent,
        )
        self.btn_clear_recent.grid(row=14, column=0, columnspan=2, sticky="w", pady=(10, 4))

        # Footer Buttons
        btns = ttk.Frame(self, padding=(10, 4, 10, 10))
        btns.pack(fill="x")
        if self._on_export_diagnostics is not None:
            ttk.Button(
                btns,
                text="Export Diagnostic Bundle...",
                command=self._export_diagnostics_clicked,
            ).pack(side="left")
        ttk.Button(btns, text="Cancel", command=self.destroy).pack(side="right", padx=(6, 0))
        ttk.Button(btns, text="Save & Apply", style="Accent.TButton", command=self._on_save).pack(side="right")

        self.bind("<Escape>", lambda _e: self.destroy())
        if modal:
            self.wait_window(self)

    def _apply_preset(self) -> None:
        preset = self.var_preset.get().strip().upper() or "US"
        mapping = default_hotkeys_for_preset(preset)
        for k, var in self._hotkey_vars.items():
            var.set(mapping.get(k, "NONE"))

    def _reset_us(self) -> None:
        self.var_preset.set("US")
        self._apply_preset()

    def _mark_clear_recent(self) -> None:
        self._clear_recent = True
        self.btn_clear_recent.configure(text="Recent Movies List will be cleared", state="disabled")

    def _export_diagnostics_clicked(self) -> None:
        if self._on_export_diagnostics is not None:
            self._on_export_diagnostics(self)

    def _on_save(self) -> None:
        try:
            lookahead = max(10, min(6000, int(self.var_hud_lookahead.get().strip() or "300")))
        except ValueError as exc:
            messagebox.showerror("Invalid Lookahead", str(exc), parent=self)
            return
        hotkeys = {k: (v.get().strip().upper() or "NONE") for k, v in self._hotkey_vars.items()}
        recent = [] if self._clear_recent else list(self._initial.recent_movies)
        self.result = UserPreferences(
            window_geometry=self._initial.window_geometry,
            window_maximized=self._initial.window_maximized,
            active_tab=self._initial.active_tab,
            last_movie_dir=self.var_last_movie_dir.get().strip(),
            last_script_dir=self.var_last_script_dir.get().strip(),
            recent_movies=recent,
            auto_resync=bool(self.var_auto_resync.get()),
            mem_autorefresh=bool(self.var_mem_auto.get()),
            mem_player_only=bool(self.var_mem_player.get()),
            mem_hide_trees=bool(self.var_mem_hide_trees.get()),
            minimap_hide_trees=self._initial.minimap_hide_trees,
            minimap_attack_rings=self._initial.minimap_attack_rings,
            minimap_sight_rings=self._initial.minimap_sight_rings,
            minimap_ring_scope=self._initial.minimap_ring_scope,
            minimap_show_trails=self._initial.minimap_show_trails,
            minimap_show_hotspots=self._initial.minimap_show_hotspots,
            minimap_trail_scope=self._initial.minimap_trail_scope,
            minimap_show_resources=self._initial.minimap_show_resources,
            minimap_show_ai_targets=self._initial.minimap_show_ai_targets,
            minimap_show_astar_paths=self._initial.minimap_show_astar_paths,
            hud_waypoint_overlay=bool(self.var_hud_overlay.get()),
            hud_overlay_lookahead_ticks=lookahead,
            hud_attack_range_rings=bool(self.var_hud_attack_rings.get()),
            hud_sight_range_rings=bool(self.var_hud_sight_rings.get()),
            hud_ring_scope=normalize_ring_scope(self.var_hud_ring_scope.get()),
            hud_astar_paths=bool(self.var_hud_astar_paths.get()),
            hotkey_preset=self.var_preset.get().strip().upper() or "US",
            hotkeys=hotkeys,
        ).normalized()
        self.destroy()


class ImportReplayDialog(tk.Toplevel):
    """Modal dialog for importing a vanilla Rusted Warfare 1.15 `.replay` file into `.rwtas`."""

    def __init__(
        self,
        parent: tk.Misc,
        *,
        initial_dir: str = "",
        in_match: bool = False,
        default_output_dir: str = "runs",
    ) -> None:
        super().__init__(parent)
        self.title("Import Vanilla .replay -> .rwtas")
        self.resizable(False, False)
        if isinstance(parent, tk.Wm):
            self.transient(parent)
        self.grab_set()
        self.configure(bg="#1e222a")

        self._initial_dir = initial_dir
        self._default_output_dir = default_output_dir
        self._in_match = bool(in_match)
        self.result: dict[str, Any] | None = None

        self.var_replay_path = tk.StringVar(self, value="")
        self.var_output_path = tk.StringVar(self, value="")
        self.var_team_mode = tk.StringVar(self, value="auto")
        self.var_team_id = tk.StringVar(self, value="0")
        self.var_load_into_agent = tk.BooleanVar(self, value=True)
        self.var_run_lint = tk.BooleanVar(self, value=bool(in_match))
        self._build_ui()
        self.bind("<Escape>", lambda _e: self.destroy())
        self.wait_window(self)

    def _build_ui(self) -> None:
        v_uint = (self.register(is_valid_uint_input), "%P")
        frm = ttk.Frame(self, padding=12)
        frm.pack(fill="both", expand=True)

        ttk.Label(frm, text="Source Vanilla .replay File:").grid(row=0, column=0, columnspan=2, sticky="w")
        ttk.Entry(frm, textvariable=self.var_replay_path, width=54).grid(row=1, column=0, sticky="ew", pady=(2, 6), padx=(0, 6))
        ttk.Button(frm, text="Browse...", command=self._browse_replay).grid(row=1, column=1, pady=(2, 6))

        ttk.Label(frm, text="Save .rwtas Output File (optional — leave blank to import in-memory only):").grid(
            row=2, column=0, columnspan=2, sticky="w"
        )
        ttk.Entry(frm, textvariable=self.var_output_path, width=54).grid(row=3, column=0, sticky="ew", pady=(2, 8), padx=(0, 6))
        ttk.Button(frm, text="Save As...", command=self._browse_output).grid(row=3, column=1, pady=(2, 8))

        team_frm = ttk.LabelFrame(frm, text="Team Command Filter", padding=8)
        team_frm.grid(row=4, column=0, columnspan=2, sticky="ew", pady=(0, 8))
        ttk.Radiobutton(
            team_frm, text="Auto-detect local player team (recommended)", variable=self.var_team_mode, value="auto"
        ).grid(row=0, column=0, columnspan=2, sticky="w", pady=2)
        ttk.Radiobutton(
            team_frm, text="Specific Team ID:", variable=self.var_team_mode, value="specific"
        ).grid(row=1, column=0, sticky="w", pady=2)
        ttk.Entry(team_frm, textvariable=self.var_team_id, width=8, validate="key", validatecommand=v_uint).grid(
            row=1, column=1, sticky="w", padx=(6, 0), pady=2
        )
        ttk.Radiobutton(
            team_frm, text="Include ALL teams (player + AI commands)", variable=self.var_team_mode, value="all"
        ).grid(row=2, column=0, columnspan=2, sticky="w", pady=2)

        opts = ttk.Frame(frm)
        opts.grid(row=5, column=0, columnspan=2, sticky="w", pady=(0, 8))
        ttk.Checkbutton(
            opts, text="Load imported movie into RW-TAS timeline", variable=self.var_load_into_agent
        ).pack(anchor="w", pady=2)
        lint_text = (
            "Run post-import Lint & Remap (dry-run from T0)"
            if self._in_match
            else "Run post-import Lint & Remap (requires active match)"
        )
        chk_lint = ttk.Checkbutton(opts, text=lint_text, variable=self.var_run_lint)
        if not self._in_match:
            chk_lint.configure(state="disabled")
        chk_lint.pack(anchor="w", pady=2)

        btns = ttk.Frame(frm)
        btns.grid(row=6, column=0, columnspan=2, sticky="e")
        ttk.Button(btns, text="Cancel", command=self.destroy).pack(side="right", padx=(6, 0))
        ttk.Button(btns, text="Import .replay", style="Accent.TButton", command=self._on_ok).pack(side="right")

    def _browse_replay(self) -> None:
        init_dir = self._initial_dir if (self._initial_dir and Path(self._initial_dir).is_dir()) else None
        chosen = filedialog.askopenfilename(
            title="Select Vanilla Rusted Warfare .replay File",
            initialdir=init_dir,
            filetypes=[("Rusted Warfare Replay", "*.replay *.rwreplay"), ("All Files", "*.*")],
            parent=self,
        )
        if not chosen:
            return
        self.var_replay_path.set(chosen)
        if not self.var_output_path.get().strip():
            stem = Path(chosen).stem
            out_dir = Path(self._default_output_dir).resolve()
            self.var_output_path.set(str(out_dir / f"{stem}_imported.rwtas"))

    def _browse_output(self) -> None:
        cur = self.var_output_path.get().strip()
        init_dir = str(Path(cur).parent) if cur else self._default_output_dir
        chosen = filedialog.asksaveasfilename(
            title="Save Imported .rwtas Movie",
            initialdir=init_dir if Path(init_dir).is_dir() else None,
            defaultextension=".rwtas",
            filetypes=[("RW-TAS Movie", "*.rwtas"), ("All Files", "*.*")],
            parent=self,
        )
        if chosen:
            self.var_output_path.set(chosen)

    def _on_ok(self) -> None:
        replay_path = self.var_replay_path.get().strip()
        if not replay_path:
            messagebox.showerror("Missing File", "Please choose a source .replay file.", parent=self)
            return
        if not Path(replay_path).is_file():
            messagebox.showerror("File Not Found", f"Replay file does not exist:\n{replay_path}", parent=self)
            return
        team_mode = self.var_team_mode.get()
        include_all = team_mode == "all"
        player_team: int | None = None
        if team_mode == "specific":
            try:
                player_team = int(self.var_team_id.get().strip() or "0")
            except ValueError as exc:
                messagebox.showerror("Invalid Team ID", str(exc), parent=self)
                return
        out_path = self.var_output_path.get().strip() or None
        self.result = {
            "path": replay_path,
            "outputPath": out_path,
            "playerTeam": player_team,
            "includeAllTeams": include_all,
            "loadIntoAgent": bool(self.var_load_into_agent.get()),
            "runLint": bool(self.var_run_lint.get()) and self._in_match and bool(self.var_load_into_agent.get()),
        }
        self.destroy()
