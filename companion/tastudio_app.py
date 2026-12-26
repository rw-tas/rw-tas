"""External Python TAStudio Companion UI for Rusted Warfare 1.15 TAS."""

from __future__ import annotations

import copy
import os
import queue
import subprocess
import sys
import threading
import time
import tkinter as tk
from collections.abc import Callable
from concurrent.futures import Future
from pathlib import Path
from tkinter import filedialog, messagebox, ttk
from typing import Any

from .branches import BranchInfo, BranchManager
from .diagnostics import default_diagnostic_filename, export_diagnostic_bundle
from .launcher import (
    LauncherConfig,
    is_valid_rw_install_dir,
    launch_rusted_warfare,
    load_launcher_config,
    save_launcher_config,
)
from .logging_setup import (
    close_companion_logging,
    configure_companion_logging,
    get_companion_logger,
)
from .optimizer import OptimizationResult
from .preferences import (
    UserPreferences,
    load_user_preferences,
    save_user_preferences,
    write_hotkeys_properties,
)
from .rwtas_client import RwTasClient
from .rwtas_format import RwtasMovie, checkpoints_dict_to_list, checkpoints_list_to_dict
from .script_ide import TasScriptIdeFrame
from .ui.branches_mixin import BranchesMixin
from .ui.dialogs import (
    BranchDiffDialog,
    CommandEditorDialog,
    ImportReplayDialog,
    LaunchSettingsDialog,
    PreferencesDialog,
)
from .ui.host_protocol import SerializedRpcExecutor
from .ui.lint_mixin import LintMixin
from .ui.minimap_mixin import MinimapMixin
from .ui.optimizer_mixin import OptimizerMixin
from .ui.seed_hunter_mixin import SeedHunterMixin
from .ui.timeline_mixin import TimelineMixin
from .ui.validators import (
    DEFAULT_EXAMPLE_SCRIPT,
    SPEED_CHOICES,
    WAYPOINT_TYPES,
    apply_dark_theme,
    is_valid_cmd_range_input,
    is_valid_float_input,
    is_valid_int_input,
    is_valid_ufloat_input,
    is_valid_uint_input,
    is_valid_unit_id_list_input,
)
from .undo_history import TimelineUndoStack

_LOG = get_companion_logger("app")

__all__ = [
    "BranchDiffDialog",
    "CommandEditorDialog",
    "DEFAULT_EXAMPLE_SCRIPT",
    "ImportReplayDialog",
    "LaunchSettingsDialog",
    "PreferencesDialog",
    "SPEED_CHOICES",
    "TaStudioApp",
    "WAYPOINT_TYPES",
    "classify_toast_style",
    "is_valid_cmd_range_input",
    "is_valid_float_input",
    "is_valid_int_input",
    "is_valid_ufloat_input",
    "is_valid_uint_input",
    "is_valid_unit_id_list_input",
]


def _resolve_tcl_tk_dir(env_var: str, prefix: str, marker_file: str) -> None:
    current = os.environ.get(env_var, "")
    if current and (Path(current) / marker_file).is_file():
        return
    for base in (Path(sys.base_prefix), Path(sys.prefix), Path(sys.executable).resolve().parent):
        tcl_root = base / "tcl"
        if not tcl_root.is_dir():
            continue
        preferred = tcl_root / f"{prefix}8.6"
        if (preferred / marker_file).is_file():
            os.environ[env_var] = str(preferred)
            return
        for cand in sorted(tcl_root.glob(f"{prefix}[0-9].*"), reverse=True):
            if cand.is_dir() and (cand / marker_file).is_file():
                os.environ[env_var] = str(cand)
                return


def classify_toast_style(message: str) -> dict[str, str]:
    """Returns high-contrast Nord-themed banner colors & badge text for a toast message."""
    low = (message or "").lower()
    warn_tokens = (
        "error",
        "failed",
        "mismatch",
        "warning",
        "refused",
        "cancelled",
        "desync",
        "cannot",
        "blocked",
        "disconnected",
    )
    ok_tokens = (
        "imported",
        "saved",
        "applied",
        "exported",
        "loaded",
        "done",
        "pass",
        "victory",
        "captured",
        "synced",
        "cleared",
        "ready",
    )
    if any(tok in low for tok in warn_tokens):
        return {
            "kind": "warn",
            "badge": "WARN",
            "bg": "#3d1f26",
            "border": "#bf616a",
            "accent": "#e06c75",
            "badge_bg": "#bf616a",
            "badge_fg": "#141820",
            "fg": "#ffe2e6",
        }
    if any(tok in low for tok in ok_tokens):
        return {
            "kind": "ok",
            "badge": "OK",
            "bg": "#1d3328",
            "border": "#5d8a68",
            "accent": "#a3be8c",
            "badge_bg": "#a3be8c",
            "badge_fg": "#141820",
            "fg": "#e8f7df",
        }
    return {
        "kind": "info",
        "badge": "INFO",
        "bg": "#2e2a1d",
        "border": "#9a8244",
        "accent": "#ebcb8b",
        "badge_bg": "#ebcb8b",
        "badge_fg": "#141820",
        "fg": "#fff4d1",
    }


def _ensure_tcl_tk_env() -> None:
    """Ensure TCL_LIBRARY and TK_LIBRARY point to valid CPython tcl/tk folders on Windows."""
    if sys.platform != "win32":
        return
    _resolve_tcl_tk_dir("TCL_LIBRARY", "tcl", "init.tcl")
    _resolve_tcl_tk_dir("TK_LIBRARY", "tk", "tk.tcl")


class TaStudioApp(TimelineMixin, MinimapMixin, BranchesMixin, OptimizerMixin, SeedHunterMixin, LintMixin):
    """Main Tkinter/ttk TAStudio Companion Window."""

    def __init__(
        self,
        host: str = "127.0.0.1",
        port: int = 43980,
        auto_connect: bool = True,
        preferences_path: Path | None = None,
        save_prefs_on_close: bool = True,
        log_path: Path | None = None,
    ) -> None:
        _ensure_tcl_tk_env()
        self.root = tk.Tk()
        self._closing: bool = False
        self._preferences_path: Path | None = preferences_path
        self._save_prefs_on_close: bool = save_prefs_on_close
        self.user_prefs: UserPreferences = load_user_preferences(preferences_path)
        self.root.title("RW-TAS Studio — Rusted Warfare 1.15 Companion")
        try:
            self.root.geometry(self.user_prefs.window_geometry or "1220x780")
        except tk.TclError:
            self.root.geometry("1220x780")
        self.root.minsize(960, 620)
        if self.user_prefs.window_maximized:
            self._apply_window_maximized(True)

        apply_dark_theme(self.root)

        self._ui_queue: queue.Queue[tuple[str, Any]] = queue.Queue()
        self._rpc_executor = SerializedRpcExecutor(thread_name_prefix="rwtas-rpc")
        self.client: RwTasClient | None = None
        self.latest_state: dict[str, Any] = {}
        self.movie_commands: list[dict[str, Any]] = []
        self.movie_header: dict[str, Any] | None = None
        self.movie_units: list[dict[str, Any]] = []
        self.movie_checkpoints: dict[str, str] = {}
        self.offline_movie: RwtasMovie | None = None
        self.last_units: list[dict[str, Any]] = []
        self.last_teams: list[dict[str, Any]] = []
        self.last_detailed_units: list[dict[str, Any]] = []
        self.last_triggers_data: dict[str, Any] = {}
        self._last_seen_map_path: str = ""
        self._was_in_match: bool = False
        self._was_mp_locked: bool = False
        self._last_movie_cmd_count: int = -1
        self._last_movie_rerecord_count: int = -1
        self._last_movie_revision: int | None = None
        self._last_gz_ticks: list[int] = []
        self._last_gz_version: int | None = None
        self._last_branch_map: str = ""
        self.branch_manager = BranchManager()
        self.branches: list[BranchInfo] = []
        self.undo_stack = TimelineUndoStack(max_entries=100)

        # Shared zoomable/pannable timeline viewport (synchronized across Greenzone + Piano-Roll)
        self._view_auto_fit: bool = True
        self._view_start: float = 0.0
        self._view_end: float = 100.0
        self._hover_tick: int | None = None
        self._hover_cmd_text: str = ""
        self._pan_drag_last_x: int | None = None
        self._piano_hitboxes: list[tuple[float, float, float, float, int, int]] = []

        self.var_host = tk.StringVar(self.root, value=host)
        self.var_port = tk.StringVar(self.root, value=str(port))
        self.var_conn_status = tk.StringVar(self.root, value="DISCONNECTED")
        self.var_speed = tk.StringVar(self.root, value="1.0x")
        self.var_movie_mode = tk.StringVar(self.root, value="OFF")
        self.var_telemetry_line = tk.StringVar(
            self.root,
            value="Not connected — click 'Launch RW' or connect to a running RW-TAS window",
        )
        self.var_alert_banner = tk.StringVar(self.root, value="")
        self._alert_banner_visible: bool = False
        self._toast_banner_visible: bool = False
        self._banner_host_visible: bool = False
        self.launcher_config: LauncherConfig = load_launcher_config(auto_detect=True)
        self._companion_log_path: Path | None = None
        self._owns_log_handler: bool = False
        if log_path is not None:
            _, self._companion_log_path = configure_companion_logging(
                log_path=log_path,
                steam_rw_dir=self.launcher_config.steam_rw_dir,
                force_reconfigure=True,
            )
            self._owns_log_handler = True
        elif save_prefs_on_close:
            _, self._companion_log_path = configure_companion_logging(
                steam_rw_dir=self.launcher_config.steam_rw_dir,
            )
        elif preferences_path is not None:
            _, self._companion_log_path = configure_companion_logging(
                log_path=preferences_path.parent / "tastudio.log",
                steam_rw_dir=self.launcher_config.steam_rw_dir,
                force_reconfigure=True,
            )
            self._owns_log_handler = True
        self._launch_proc: subprocess.Popen[bytes] | None = None
        self._launch_poll_cancel = threading.Event()
        self.var_gz_info = tk.StringVar(self.root, value="Greenzone: 0 snapshots")
        self.var_toast = tk.StringVar(self.root, value="")
        self.var_seek_tick = tk.StringVar(self.root, value="0")
        self.var_auto_resync = tk.BooleanVar(self.root, value=self.user_prefs.auto_resync)
        self.var_view_info = tk.StringVar(self.root, value="View: T0..T100 (Wheel=Zoom, RightDrag=Pan)")

        self.var_mem_filter = tk.StringVar(self.root, value="")
        self.var_mem_player_only = tk.BooleanVar(self.root, value=self.user_prefs.mem_player_only)
        self.var_mem_selected_only = tk.BooleanVar(self.root, value=False)
        self.var_mem_hide_trees = tk.BooleanVar(self.root, value=self.user_prefs.mem_hide_trees)
        self.var_mem_autorefresh = tk.BooleanVar(self.root, value=self.user_prefs.mem_autorefresh)
        self.var_cmd_filter = tk.StringVar(self.root, value="")
        self.var_hud_overlay = tk.BooleanVar(self.root, value=self.user_prefs.hud_waypoint_overlay)

        # Optimizer tab state
        self._opt_cancel_event = threading.Event()
        self._opt_running: bool = False
        self._opt_last_result: OptimizationResult | None = None
        self._opt_pre_search_commands: list[dict[str, Any]] | None = None

        # Local toast priority hold (prevents immediate RW telemetry SEEK toasts from hiding Undo/Apply toasts)
        self._local_toast_until: float = 0.0
        self._last_remote_toast: str = ""

        # Shared Tkinter keystroke validators for numeric-only inputs
        self._vcmd_uint = (self.root.register(is_valid_uint_input), "%P")
        self._vcmd_int = (self.root.register(is_valid_int_input), "%P")
        self._vcmd_ufloat = (self.root.register(is_valid_ufloat_input), "%P")
        self._vcmd_float = (self.root.register(is_valid_float_input), "%P")
        self._vcmd_cmd_ids = (self.root.register(is_valid_cmd_range_input), "%P")
        self._init_minimap_state()
        self._init_seed_hunter_state()

        # Phase 8 Lint & Remap tab state
        self._lint_was_active: bool = False
        self._lint_last_report: dict[str, Any] | None = None
        self.var_lint_cp_interval = tk.StringVar(self.root, value="600")
        self.var_lint_verify_cp = tk.BooleanVar(self.root, value=True)
        self.var_lint_write_cp = tk.BooleanVar(self.root, value=True)
        self.var_lint_status = tk.StringVar(
            self.root, value="Idle — click Dry-Run Verify to replay from T0 and inspect issues."
        )
        self.var_opt_cmd_index = tk.StringVar(self.root, value="0")
        self.var_opt_baseline_tick = tk.StringVar(self.root, value="0")
        self.var_opt_eval_tick = tk.StringVar(self.root, value="180")
        self.var_opt_auto_cutoff = tk.BooleanVar(self.root, value=False)
        self.var_opt_max_ticks = tk.StringVar(self.root, value="30000")
        self.var_opt_timeout = tk.StringVar(self.root, value="45")
        self.var_opt_strategy = tk.StringVar(self.root, value="coordinate_descent")
        self.var_opt_objective = tk.StringVar(self.root, value="combat_advantage")
        self.var_opt_dt_range = tk.StringVar(self.root, value="6")
        self.var_opt_dt_step = tk.StringVar(self.root, value="2")
        self.var_opt_dxy_range = tk.StringVar(self.root, value="40")
        self.var_opt_dxy_step = tk.StringVar(self.root, value="20")
        self.var_opt_max_trials = tk.StringVar(self.root, value="20")
        self.var_opt_workers = tk.StringVar(self.root, value="1")
        self.var_opt_seed = tk.StringVar(self.root, value="42")
        self.var_opt_target_x = tk.StringVar(self.root, value="0")
        self.var_opt_target_y = tk.StringVar(self.root, value="0")
        self.var_opt_status = tk.StringVar(
            self.root, value="Idle — select a command (or check Until Victory) and click Run Search"
        )

        self._slot_buttons: list[ttk.Button] = []
        self._ui_handlers: dict[str, Callable[[Any], None]] = {
            "connected": self._handle_ui_connected,
            "connect_err": self._handle_ui_connect_err,
            "disconnected": self._handle_ui_disconnected,
            "notif": self._handle_ui_notif,
            "movie": self._apply_movie,
            "memory": self._handle_ui_memory,
            "memory_details": self._handle_ui_memory_details,
            "ai_data": self._handle_ui_ai_data,
            "triggers_data": self._handle_ui_triggers_data,
            "map_data": self._handle_ui_map_data,
            "trails_data": self._handle_ui_trails_data,
            "replay_imported": self._handle_ui_replay_imported,
            "rpc_ok": self._handle_ui_rpc_ok,
            "rpc_err": self._handle_ui_rpc_err,
            "branch_saved": self._handle_ui_branch_saved,
            "script_done": self._handle_ui_script_done,
            "script_reactive_progress": self._handle_ui_script_reactive_progress,
            "script_reactive_done": self._handle_ui_script_reactive_done,
            "script_opt_trial": self._handle_ui_script_opt_trial,
            "script_opt_done": self._handle_ui_script_opt_done,
            "opt_baseline": self._handle_ui_opt_baseline,
            "opt_trial": self._handle_ui_opt_trial,
            "opt_done": self._handle_ui_opt_done,
            "opt_err": self._handle_ui_opt_err,
            "seed_trial": self._handle_ui_seed_trial,
            "seed_done": self._handle_ui_seed_done,
            "seed_err": self._handle_ui_seed_err,
            "seed_applied": self._handle_ui_seed_applied,
            "lint_report": self._render_lint_report,
            "lint_applied": self._handle_ui_lint_applied,
            "undo_applied": self._handle_ui_undo_applied,
            "launch_status": self._handle_ui_launch_status,
        }

        self._build_layout()
        self.var_toast.trace_add("write", self._on_toast_var_changed)
        self.root.protocol("WM_DELETE_WINDOW", self._on_close)

        self.root.after(50, self._poll_ui_queue)
        self.root.after(400, self._periodic_memory_poll)
        if auto_connect:
            self.root.after(200, self._connect_async)

    def _make_slot_rpc_cmd(self, method: str, slot: int) -> Callable[[], None]:
        return lambda: self._rpc_async(method, {"slot": slot})

    def _build_layout(self) -> None:
        # 1. Top Connection & Transport Bar
        top = ttk.Frame(self.root, padding=(8, 6))
        top.pack(fill="x")

        ttk.Button(top, text="Launch RW", style="Accent.TButton", command=self._launch_rw_one_click).pack(
            side="left", padx=(0, 2)
        )
        ttk.Button(top, text="Setup...", command=self._open_launch_settings).pack(side="left", padx=(0, 2))
        ttk.Button(top, text="Prefs / Keys...", command=self._open_preferences_dialog).pack(side="left", padx=(0, 6))
        ttk.Separator(top, orient="vertical").pack(side="left", fill="y", padx=4)

        ttk.Label(top, text="Host:").pack(side="left")
        ttk.Entry(top, textvariable=self.var_host, width=11).pack(side="left", padx=(3, 5))
        ttk.Label(top, text="Port:").pack(side="left")
        ttk.Entry(top, textvariable=self.var_port, width=6, validate="key", validatecommand=self._vcmd_uint).pack(
            side="left", padx=(3, 5)
        )
        ttk.Button(top, text="Connect", command=self._connect_async).pack(side="left", padx=2)
        ttk.Button(top, text="Disconnect", command=self._disconnect).pack(side="left", padx=2)
        self.lbl_conn = ttk.Label(
            top, textvariable=self.var_conn_status, foreground="#bf616a", font=("Segoe UI", 9, "bold")
        )
        self.lbl_conn.pack(side="left", padx=(6, 8))

        ttk.Separator(top, orient="vertical").pack(side="left", fill="y", padx=6)

        ttk.Button(top, text="Pause/Resume", command=lambda: self._rpc_async("control.togglePause")).pack(
            side="left", padx=2
        )
        ttk.Button(top, text="+1", width=4, command=lambda: self._rpc_async("control.step", {"ticks": 1})).pack(
            side="left", padx=2
        )
        ttk.Button(top, text="+10", width=4, command=lambda: self._rpc_async("control.step", {"ticks": 10})).pack(
            side="left", padx=2
        )
        ttk.Button(top, text="+60", width=4, command=lambda: self._rpc_async("control.step", {"ticks": 60})).pack(
            side="left", padx=2
        )

        cb_speed = ttk.Combobox(top, textvariable=self.var_speed, values=SPEED_CHOICES, state="readonly", width=7)
        cb_speed.pack(side="left", padx=(6, 4))
        cb_speed.bind("<<ComboboxSelected>>", self._on_speed_selected)

        ttk.Separator(top, orient="vertical").pack(side="left", fill="y", padx=6)

        ttk.Label(top, text="Movie:").pack(side="left")
        cb_mode = ttk.Combobox(
            top,
            textvariable=self.var_movie_mode,
            values=["OFF", "RECORD", "PLAYBACK", "READ_WRITE"],
            state="readonly",
            width=11,
        )
        cb_mode.pack(side="left", padx=(4, 4))
        cb_mode.bind("<<ComboboxSelected>>", self._on_movie_mode_selected)

        ttk.Button(top, text="Hash (F9)", command=self._capture_hash).pack(side="right", padx=2)
        ttk.Button(top, text="Export .replay", command=self._export_replay).pack(side="right", padx=2)
        ttk.Checkbutton(
            top,
            text="HUD Overlay",
            variable=self.var_hud_overlay,
            command=self._on_hud_overlay_toggled,
        ).pack(side="right", padx=(2, 6))

        # 2. Live Telemetry Strip, Safety/Compatibility Alert Banner & Full-Width Wrapping Toast Bar
        self.strip_frame = ttk.Frame(self.root, padding=(10, 2))
        self.strip_frame.pack(fill="x")
        self.lbl_telemetry = ttk.Label(
            self.strip_frame,
            textvariable=self.var_telemetry_line,
            font=("Consolas", 10, "bold"),
            foreground="#a3be8c",
            anchor="w",
            justify="left",
            wraplength=1200,
        )
        self.lbl_telemetry.pack(side="left", fill="x", expand=True)

        self.banner_host = ttk.Frame(self.root)

        self.lbl_alert_banner = tk.Label(
            self.banner_host,
            textvariable=self.var_alert_banner,
            bg="#5c1b1b",
            fg="#eceff4",
            font=("Segoe UI", 9, "bold"),
            anchor="w",
            justify="left",
            wraplength=1200,
            padx=10,
            pady=4,
        )

        init_style = classify_toast_style("")
        self.toast_frame = tk.Frame(
            self.banner_host,
            bg=init_style["bg"],
            highlightthickness=1,
            highlightbackground=init_style["border"],
            highlightcolor=init_style["border"],
        )
        self.toast_accent = tk.Frame(self.toast_frame, bg=init_style["accent"], width=5)
        self.toast_accent.pack(side="left", fill="y")
        self.lbl_toast_badge = tk.Label(
            self.toast_frame,
            text=init_style["badge"],
            bg=init_style["badge_bg"],
            fg=init_style["badge_fg"],
            font=("Segoe UI", 8, "bold"),
            padx=6,
            pady=1,
        )
        self.lbl_toast_badge.pack(side="left", padx=(8, 8), pady=5)
        self.lbl_toast = tk.Label(
            self.toast_frame,
            textvariable=self.var_toast,
            bg=init_style["bg"],
            fg=init_style["fg"],
            font=("Segoe UI", 10, "bold"),
            anchor="w",
            justify="left",
            wraplength=1120,
            pady=4,
        )
        self.lbl_toast.pack(side="left", fill="x", expand=True)
        self.btn_toast_dismiss = tk.Button(
            self.toast_frame,
            text="×",
            command=self._dismiss_toast,
            bg=init_style["bg"],
            fg=init_style["fg"],
            activebackground=init_style["border"],
            activeforeground="#eceff4",
            font=("Segoe UI", 10, "bold"),
            bd=0,
            relief="flat",
            highlightthickness=0,
            padx=8,
            cursor="hand2",
        )
        self.btn_toast_dismiss.pack(side="right", fill="y")

        self.strip_frame.bind("<Configure>", self._update_banner_wraplengths)
        self.banner_host.bind("<Configure>", self._update_banner_wraplengths)

        # 3. Greenzone Visual Scrubber & Manual Savestates Panel
        gz_frame = ttk.LabelFrame(self.root, text="Greenzone Scrubber & Savestate Slots", padding=(8, 4))
        gz_frame.pack(fill="x", padx=8, pady=(4, 4))

        gz_top = ttk.Frame(gz_frame)
        gz_top.pack(fill="x")
        ttk.Button(gz_top, text="|< T0", width=6, command=lambda: self._rpc_async("savestate.rewindTickZero")).pack(
            side="left", padx=2
        )
        ttk.Button(gz_top, text="<< GZ", width=6, command=lambda: self._rpc_async("savestate.rewindGreenzone")).pack(
            side="left", padx=2
        )

        ttk.Separator(gz_top, orient="vertical").pack(side="left", fill="y", padx=6)
        ttk.Label(gz_top, text="Seek T:").pack(side="left")
        ttk.Button(gz_top, text="-1", width=3, command=lambda: self._nudge_seek(-1)).pack(side="left", padx=(2, 1))
        self.ent_seek = ttk.Entry(
            gz_top, textvariable=self.var_seek_tick, width=7, validate="key", validatecommand=self._vcmd_uint
        )
        self.ent_seek.pack(side="left", padx=2)
        self.ent_seek.bind("<Return>", lambda _e: self._seek_to_entry_tick())
        ttk.Button(gz_top, text="+1", width=3, command=lambda: self._nudge_seek(1)).pack(side="left", padx=(1, 2))
        ttk.Button(gz_top, text="Go", width=4, style="Accent.TButton", command=self._seek_to_entry_tick).pack(
            side="left", padx=1
        )
        ttk.Button(gz_top, text="Stop", width=5, command=lambda: self._rpc_async("seek.cancel")).pack(
            side="left", padx=(1, 4)
        )

        self.root.bind("<Control-g>", lambda _e: self._focus_seek_entry())
        self.root.bind("<Control-G>", lambda _e: self._focus_seek_entry())

        ttk.Separator(gz_top, orient="vertical").pack(side="left", fill="y", padx=6)
        for slot in range(1, 7):
            ttk.Button(
                gz_top, text=f"S{slot}", width=3, command=self._make_slot_rpc_cmd("savestate.saveSlot", slot)
            ).pack(side="left", padx=1)
            btn_load = ttk.Button(
                gz_top, text=f"L{slot}", width=6, command=self._make_slot_rpc_cmd("savestate.loadSlot", slot)
            )
            btn_load.pack(side="left", padx=(0, 3))
            self._slot_buttons.append(btn_load)

        ttk.Label(gz_top, textvariable=self.var_gz_info, font=("Consolas", 9), foreground="#88c0d0").pack(side="right")

        self.gz_canvas = tk.Canvas(gz_frame, height=38, bg="#141820", highlightthickness=1, highlightbackground="#3b4252")
        self.gz_canvas.pack(fill="x", pady=(5, 2))
        self.gz_canvas.bind("<Button-1>", self._on_gz_canvas_click)
        self.gz_canvas.bind("<Motion>", lambda e: self._on_timeline_motion(e, self.gz_canvas, is_piano=False))
        self.gz_canvas.bind("<Leave>", lambda _e: self._on_timeline_leave())
        self.gz_canvas.bind("<MouseWheel>", lambda e: self._on_timeline_wheel(e, self.gz_canvas))
        self.gz_canvas.bind("<Shift-MouseWheel>", lambda e: self._on_timeline_shift_wheel(e))
        self.gz_canvas.bind("<Button-4>", lambda e: self._on_timeline_wheel_linux(e, self.gz_canvas))
        self.gz_canvas.bind("<Button-5>", lambda e: self._on_timeline_wheel_linux(e, self.gz_canvas))
        self.gz_canvas.bind("<Shift-Button-4>", self._on_timeline_shift_wheel_linux)
        self.gz_canvas.bind("<Shift-Button-5>", self._on_timeline_shift_wheel_linux)
        self.gz_canvas.bind("<ButtonPress-2>", self._on_pan_start)
        self.gz_canvas.bind("<B2-Motion>", lambda e: self._on_pan_drag(e, self.gz_canvas))
        self.gz_canvas.bind("<ButtonPress-3>", self._on_pan_start)
        self.gz_canvas.bind("<B3-Motion>", lambda e: self._on_pan_drag(e, self.gz_canvas))
        self.gz_canvas.bind("<Configure>", lambda _e: self._redraw_timelines())

        nav = ttk.Frame(gz_frame)
        nav.pack(fill="x", pady=(1, 0))
        ttk.Button(nav, text="Zoom +", width=7, command=lambda: self._zoom_timeline(0.5)).pack(side="left", padx=(0, 2))
        ttk.Button(nav, text="Zoom -", width=7, command=lambda: self._zoom_timeline(2.0)).pack(side="left", padx=2)
        ttk.Button(nav, text="Fit All", width=7, command=self._fit_timeline).pack(side="left", padx=2)
        ttk.Button(nav, text="Center", width=7, command=self._center_on_playhead).pack(side="left", padx=(2, 6))
        self.timeline_scroll = ttk.Scrollbar(nav, orient="horizontal", command=self._on_timeline_scroll)
        self.timeline_scroll.pack(side="left", fill="x", expand=True, padx=(0, 8))
        ttk.Label(nav, textvariable=self.var_view_info, font=("Consolas", 8), foreground="#d8dee9").pack(side="right")

        # 4. Main Notebook Tabs
        self.notebook = ttk.Notebook(self.root)
        self.notebook.pack(fill="both", expand=True, padx=8, pady=(2, 8))

        self._build_timeline_tab()
        self._build_minimap_tab()
        self._build_memory_watch_tab()
        self._build_scripting_tab()
        self._build_branches_tab()
        self._build_optimizer_tab()
        self._build_seed_hunter_tab()
        self._build_lint_tab()

        # Global Timeline Undo / Redo / Duplicate shortcuts (skip when focus is inside a text/entry editor)
        self.root.bind("<Control-z>", self._on_ctrl_z)
        self.root.bind("<Control-Z>", self._on_ctrl_z)
        self.root.bind("<Control-y>", self._on_ctrl_y)
        self.root.bind("<Control-Y>", self._on_ctrl_y)
        self.root.bind("<Control-Shift-Z>", self._on_ctrl_y)
        self.root.bind("<Control-d>", self._on_ctrl_d)
        self.root.bind("<Control-D>", self._on_ctrl_d)
        self._update_undo_redo_buttons()
        self._rebuild_recent_movies_menu()
        try:
            tab_count = len(self.notebook.tabs())
            if 0 <= self.user_prefs.active_tab < tab_count:
                self.notebook.select(self.user_prefs.active_tab)
        except tk.TclError:
            pass

    def _build_memory_watch_tab(self) -> None:
        tab = ttk.Frame(self.notebook, padding=6)
        self.memory_tab = tab
        self.notebook.add(tab, text="Live Memory Watch")

        bar = ttk.Frame(tab)
        bar.pack(fill="x", pady=(0, 6))
        ttk.Checkbutton(bar, text="Auto-Refresh", variable=self.var_mem_autorefresh).pack(side="left", padx=(0, 10))
        ttk.Checkbutton(
            bar, text="Player Team Only", variable=self.var_mem_player_only, command=self._refresh_memory_now
        ).pack(side="left", padx=(0, 10))
        ttk.Checkbutton(
            bar, text="Selected Only", variable=self.var_mem_selected_only, command=self._refresh_memory_now
        ).pack(side="left", padx=(0, 10))
        ttk.Checkbutton(
            bar, text="Hide Trees", variable=self.var_mem_hide_trees, command=self._on_memory_hide_trees_toggled
        ).pack(side="left", padx=(0, 10))
        ttk.Button(bar, text="Refresh Now", command=self._refresh_memory_now).pack(side="left", padx=4)
        search_frm = ttk.Frame(bar)
        search_frm.pack(side="right")
        ttk.Label(search_frm, text="Search type/tag/id:").pack(side="left", padx=(6, 4))
        ent = ttk.Entry(search_frm, textvariable=self.var_mem_filter, width=20)
        ent.pack(side="left")
        ent.bind("<KeyRelease>", lambda _e: self._on_memory_filter_changed())

        self.mem_notebook = ttk.Notebook(tab)
        self.mem_notebook.pack(fill="both", expand=True)

        self._build_mem_units_subtab()
        self._build_mem_ai_subtab()
        self._build_mem_factory_subtab()
        self._build_mem_triggers_subtab()
        self.mem_notebook.bind("<<NotebookTabChanged>>", lambda _e: self._on_memory_subtab_changed())

    def _build_mem_units_subtab(self) -> None:
        self.mem_units_tab = ttk.Frame(self.mem_notebook, padding=4)
        self.mem_notebook.add(self.mem_units_tab, text="Units & Teams")

        pane = ttk.Panedwindow(self.mem_units_tab, orient="vertical")
        pane.pack(fill="both", expand=True)

        u_frm = ttk.Frame(pane)
        u_cols = ("id", "tag", "type", "team", "pos", "hp", "shield", "energy", "build", "cd", "sel")
        self.unit_tree = ttk.Treeview(u_frm, columns=u_cols, show="headings")
        u_specs = [
            ("id", "Unit ID", 72),
            ("tag", "Tag", 120),
            ("type", "Type", 150),
            ("team", "Team", 48),
            ("pos", "(X, Y)", 115),
            ("hp", "HP / MaxHP", 110),
            ("shield", "Shield", 80),
            ("energy", "Energy", 65),
            ("build", "Build%", 65),
            ("cd", "Weapon CD", 78),
            ("sel", "Sel", 42),
        ]
        for key, label, width in u_specs:
            self.unit_tree.heading(key, text=label)
            self.unit_tree.column(key, width=width, anchor="w")
        u_sb = ttk.Scrollbar(u_frm, orient="vertical", command=self.unit_tree.yview)
        self.unit_tree.configure(yscrollcommand=u_sb.set)
        self.unit_tree.pack(side="left", fill="both", expand=True)
        u_sb.pack(side="right", fill="y")
        pane.add(u_frm, weight=4)

        t_frm = ttk.LabelFrame(pane, text="Teams Economy & AI Timers", padding=4)
        t_cols = ("team", "role", "credits", "units", "peak", "diff", "base", "strat", "defeated")
        self.team_tree = ttk.Treeview(t_frm, columns=t_cols, show="headings", height=5)
        t_specs = [
            ("team", "Team", 55),
            ("role", "Role", 75),
            ("credits", "Credits", 105),
            ("units", "Live Units", 78),
            ("peak", "Peak Units", 78),
            ("diff", "AI Diff", 62),
            ("base", "AI BaseTimer", 95),
            ("strat", "AI StratCD", 90),
            ("defeated", "Defeated", 72),
        ]
        for key, label, width in t_specs:
            self.team_tree.heading(key, text=label)
            self.team_tree.column(key, width=width, anchor="w")
        self.team_tree.pack(fill="both", expand=True)
        pane.add(t_frm, weight=1)

    def _build_mem_ai_subtab(self) -> None:
        self.mem_ai_tab = ttk.Frame(self.mem_notebook, padding=4)
        self.mem_notebook.add(self.mem_ai_tab, text="AI Brain")
        self.var_mem_ai_summary = tk.StringVar(self.root, value="AI Brain: awaiting match telemetry")
        ttk.Label(
            self.mem_ai_tab, textvariable=self.var_mem_ai_summary, font=("Consolas", 9), foreground="#88c0d0"
        ).pack(anchor="w", pady=(0, 4))

        pane = ttk.Panedwindow(self.mem_ai_tab, orient="vertical")
        pane.pack(fill="both", expand=True)

        z_frm = ttk.LabelFrame(pane, text="AI Base Zones (Read-Only)", padding=4)
        z_cols = ("team", "zone", "state", "pos", "under_atk", "target_bldg", "unafford", "builders", "units", "delay")
        self.ai_zones_tree = ttk.Treeview(z_frm, columns=z_cols, show="headings")
        z_specs = [
            ("team", "Team", 48),
            ("zone", "Zone", 52),
            ("state", "State", 90),
            ("pos", "(X, Y) R", 130),
            ("under_atk", "Under Atk", 88),
            ("target_bldg", "Target Bldg", 125),
            ("unafford", "Unafford $", 80),
            ("builders", "Builders (Idle)", 98),
            ("units", "Units", 55),
            ("delay", "BuildDelay", 76),
        ]
        for key, label, width in z_specs:
            self.ai_zones_tree.heading(key, text=label)
            self.ai_zones_tree.column(key, width=width, anchor="w")
        z_sb = ttk.Scrollbar(z_frm, orient="vertical", command=self.ai_zones_tree.yview)
        self.ai_zones_tree.configure(yscrollcommand=z_sb.set)
        self.ai_zones_tree.pack(side="left", fill="both", expand=True)
        z_sb.pack(side="right", fill="y")
        pane.add(z_frm, weight=2)

        g_frm = ttk.LabelFrame(pane, text="AI Attack & Transport Groups (Read-Only)", padding=4)
        g_cols = ("team", "kind", "zone", "status", "members", "pos", "target", "move_type", "timers")
        self.ai_groups_tree = ttk.Treeview(g_frm, columns=g_cols, show="headings")
        g_specs = [
            ("team", "Team", 48),
            ("kind", "Kind", 76),
            ("zone", "Zone", 52),
            ("status", "Status", 82),
            ("members", "Members", 76),
            ("pos", "Group (X, Y)", 115),
            ("target", "Target (X, Y / Unit)", 165),
            ("move_type", "Move Type", 86),
            ("timers", "Wait / Stage", 105),
        ]
        for key, label, width in g_specs:
            self.ai_groups_tree.heading(key, text=label)
            self.ai_groups_tree.column(key, width=width, anchor="w")
        g_sb = ttk.Scrollbar(g_frm, orient="vertical", command=self.ai_groups_tree.yview)
        self.ai_groups_tree.configure(yscrollcommand=g_sb.set)
        self.ai_groups_tree.pack(side="left", fill="both", expand=True)
        g_sb.pack(side="right", fill="y")
        pane.add(g_frm, weight=2)

    def _build_mem_factory_subtab(self) -> None:
        self.mem_factory_tab = ttk.Frame(self.mem_notebook, padding=4)
        self.mem_notebook.add(self.mem_factory_tab, text="Factory Queues")
        self.var_mem_factory_summary = tk.StringVar(self.root, value="Factory Queues: awaiting detailed unit scan")
        ttk.Label(
            self.mem_factory_tab, textvariable=self.var_mem_factory_summary, font=("Consolas", 9), foreground="#88c0d0"
        ).pack(anchor="w", pady=(0, 4))

        frm = ttk.Frame(self.mem_factory_tab)
        frm.pack(fill="both", expand=True)
        f_cols = ("id", "type", "team", "pos", "active", "queued", "items", "rally")
        self.factory_tree = ttk.Treeview(frm, columns=f_cols, show="headings")
        f_specs = [
            ("id", "Unit ID", 70),
            ("type", "Factory Type", 145),
            ("team", "Team", 48),
            ("pos", "(X, Y)", 110),
            ("active", "Active %", 72),
            ("queued", "Queued", 62),
            ("items", "Build Queue", 330),
            ("rally", "Rally (X, Y)", 110),
        ]
        for key, label, width in f_specs:
            self.factory_tree.heading(key, text=label)
            self.factory_tree.column(key, width=width, anchor="w")
        f_sb = ttk.Scrollbar(frm, orient="vertical", command=self.factory_tree.yview)
        self.factory_tree.configure(yscrollcommand=f_sb.set)
        self.factory_tree.pack(side="left", fill="both", expand=True)
        f_sb.pack(side="right", fill="y")

    def _build_mem_triggers_subtab(self) -> None:
        self.mem_triggers_tab = ttk.Frame(self.mem_notebook, padding=4)
        self.mem_notebook.add(self.mem_triggers_tab, text="Triggers")
        self.var_mem_triggers_summary = tk.StringVar(self.root, value="Triggers: awaiting match telemetry")
        ttk.Label(
            self.mem_triggers_tab, textvariable=self.var_mem_triggers_summary, font=("Consolas", 9), foreground="#88c0d0"
        ).pack(anchor="w", pady=(0, 4))

        frm = ttk.Frame(self.mem_triggers_tab)
        frm.pack(fill="both", expand=True)
        tr_cols = ("id", "name", "type", "team", "activated", "repeat", "warmup", "delay", "timer", "text")
        self.triggers_tree = ttk.Treeview(frm, columns=tr_cols, show="headings")
        tr_specs = [
            ("id", "ID", 90),
            ("name", "Name", 130),
            ("type", "Type", 110),
            ("team", "Team", 48),
            ("activated", "Active", 58),
            ("repeat", "Repeat", 58),
            ("warmup", "Warmup", 72),
            ("delay", "Delay", 72),
            ("timer", "Timer", 72),
            ("text", "Text", 240),
        ]
        for key, label, width in tr_specs:
            self.triggers_tree.heading(key, text=label)
            self.triggers_tree.column(key, width=width, anchor="w")
        tr_sb = ttk.Scrollbar(frm, orient="vertical", command=self.triggers_tree.yview)
        self.triggers_tree.configure(yscrollcommand=tr_sb.set)
        self.triggers_tree.pack(side="left", fill="both", expand=True)
        tr_sb.pack(side="right", fill="y")

    def _build_scripting_tab(self) -> None:
        self.script_ide = TasScriptIdeFrame(
            self.notebook,
            on_run_macro=self._run_script_macro_async,
            on_run_reactive=self._run_script_reactive_async,
            on_run_optimizer=self._run_script_optimizer_async,
            on_stop_optimizer=self._stop_optimizer_search,
            on_apply_best=self._apply_optimizer_best,
            on_save_best_branch=self._save_optimizer_best_branch,
            get_live_units=self._get_ide_live_units,
            get_initial_script_dir=lambda: self.user_prefs.last_script_dir,
            on_script_dir_used=self._record_last_script_dir,
        )
        self.notebook.add(self.script_ide, text="Python Scripting & Macros")

    # ------------------------------------------------------------------
    # Preferences, Hotkeys & Recent Movies
    # ------------------------------------------------------------------

    def _open_preferences_dialog(self) -> None:
        self._capture_ui_into_preferences()
        dlg = PreferencesDialog(
            self.root,
            self.user_prefs,
            on_export_diagnostics=self._export_diagnostic_bundle,
        )
        if dlg.result is None:
            return
        self.user_prefs = dlg.result
        self.var_auto_resync.set(self.user_prefs.auto_resync)
        self.var_mem_autorefresh.set(self.user_prefs.mem_autorefresh)
        self.var_mem_player_only.set(self.user_prefs.mem_player_only)
        self.var_mem_hide_trees.set(self.user_prefs.mem_hide_trees)
        self.var_hud_overlay.set(self.user_prefs.hud_waypoint_overlay)
        self._render_memory_tables()
        self._rebuild_recent_movies_menu()
        try:
            save_user_preferences(
                self.user_prefs,
                self._preferences_path,
                steam_rw_dir=self.launcher_config.steam_rw_dir,
            )
            hk_path = write_hotkeys_properties(
                self.user_prefs,
                steam_rw_dir=self.launcher_config.steam_rw_dir,
            )
            self._sync_preferences_to_live_agent(push_hotkeys=True, hotkeys_file=str(hk_path))
            self._set_local_toast(
                f"Saved preferences & hotkeys ({self.user_prefs.hotkey_preset} -> {hk_path.name})."
            )
        except Exception as exc:
            self._set_local_toast(f"Preferences save warning: {exc}")

    def _is_window_maximized(self) -> bool:
        try:
            if str(self.root.state()).lower() == "zoomed":
                return True
        except tk.TclError:
            pass
        try:
            return bool(self.root.attributes("-zoomed"))
        except tk.TclError:
            return False

    def _apply_window_maximized(self, maximized: bool) -> None:
        if not maximized:
            return
        try:
            self.root.state("zoomed")
            return
        except tk.TclError:
            pass
        try:
            self.root.attributes("-zoomed", True)
        except tk.TclError:
            pass

    def _capture_ui_into_preferences(self) -> None:
        try:
            if self.root.winfo_exists():
                is_max = self._is_window_maximized()
                self.user_prefs.window_maximized = is_max
                if not is_max:
                    self.user_prefs.window_geometry = str(self.root.geometry())
                self.user_prefs.active_tab = int(self.notebook.index("current"))
        except (tk.TclError, ValueError):
            pass
        self.user_prefs.auto_resync = bool(self.var_auto_resync.get())
        self.user_prefs.mem_autorefresh = bool(self.var_mem_autorefresh.get())
        self.user_prefs.mem_player_only = bool(self.var_mem_player_only.get())
        self.user_prefs.mem_hide_trees = bool(self.var_mem_hide_trees.get())
        if hasattr(self, "var_mm_hide_trees"):
            self.user_prefs.minimap_hide_trees = bool(self.var_mm_hide_trees.get())
        if hasattr(self, "var_mm_attack_rings"):
            self.user_prefs.minimap_attack_rings = bool(self.var_mm_attack_rings.get())
            self.user_prefs.minimap_sight_rings = bool(self.var_mm_sight_rings.get())
            self.user_prefs.minimap_ring_scope = self._minimap_ring_scope_key()
            self.user_prefs.minimap_show_trails = bool(self.var_mm_show_trails.get())
            self.user_prefs.minimap_show_hotspots = bool(self.var_mm_show_hotspots.get())
            self.user_prefs.minimap_trail_scope = self._minimap_trail_scope_key()
        if hasattr(self, "var_mm_show_resources"):
            self.user_prefs.minimap_show_resources = bool(self.var_mm_show_resources.get())
            self.user_prefs.minimap_show_ai_targets = bool(self.var_mm_show_ai_targets.get())
            self.user_prefs.minimap_show_astar_paths = bool(self.var_mm_show_astar_paths.get())
        self.user_prefs.hud_waypoint_overlay = bool(self.var_hud_overlay.get())

    def _export_diagnostic_bundle(self, parent: tk.Misc | None = None) -> None:
        dlg_parent = parent if parent is not None else self.root
        self._capture_ui_into_preferences()
        path = filedialog.asksaveasfilename(
            parent=dlg_parent,
            title="Export Scrubbed RW-TAS Diagnostic Bundle",
            initialfile=default_diagnostic_filename(),
            defaultextension=".zip",
            filetypes=[("ZIP Archive", "*.zip"), ("All Files", "*.*")],
        )
        if not path:
            return
        tcl_ver = ""
        tk_ver = ""
        try:
            tcl_ver = str(self.root.tk.call("info", "patchlevel"))
            tk_ver = str(self.root.tk.call("set", "tk_patchLevel"))
        except tk.TclError:
            pass
        try:
            res = export_diagnostic_bundle(
                path,
                launcher_config=self.launcher_config,
                user_prefs=self.user_prefs,
                latest_state=self.latest_state,
                connected=bool(self.client is not None and self.client.connected),
                companion_log_file=self._companion_log_path,
                preferences_file=self._preferences_path,
                tcl_version=tcl_ver,
                tk_version=tk_ver,
            )
            trunc_note = " (log tail truncated)" if res.log_truncated else ""
            self._set_local_toast(
                f"Exported diagnostics: {res.output_path.name} ({len(res.included_files)} files{trunc_note})",
                hold_seconds=6.0,
            )
            messagebox.showinfo(
                "Diagnostic Bundle Exported",
                f"Saved scrubbed diagnostic bundle to:\n{res.output_path}\n\n"
                f"Included files ({res.total_bytes:,} bytes):\n- "
                + "\n- ".join(res.included_files)
                + "\n\nPersonal user paths and Steam directory paths were automatically anonymized.",
                parent=dlg_parent,
            )
        except Exception as exc:
            messagebox.showerror("Export Failed", str(exc), parent=dlg_parent)

    def _save_current_preferences(self) -> None:
        if not self._save_prefs_on_close:
            return
        self._capture_ui_into_preferences()
        try:
            save_user_preferences(
                self.user_prefs,
                self._preferences_path,
                steam_rw_dir=self.launcher_config.steam_rw_dir,
            )
        except Exception:
            _LOG.warning("Failed to save user preferences", exc_info=True)

    def _record_recent_movie(self, path: str | Path) -> None:
        self.user_prefs.add_recent_movie(path)
        self._rebuild_recent_movies_menu()
        self._save_current_preferences()

    def _record_last_script_dir(self, folder: str) -> None:
        clean = str(folder or "").strip()
        if clean:
            self.user_prefs.last_script_dir = clean
            self._save_current_preferences()

    def _make_recent_movie_cmd(self, target: str) -> Callable[[], None]:
        return lambda: self._load_movie_from_path(target)

    def _rebuild_recent_movies_menu(self) -> None:
        if not hasattr(self, "recent_menu"):
            return
        self.recent_menu.delete(0, "end")
        if not self.user_prefs.recent_movies:
            self.recent_menu.add_command(label="(No recent .rwtas files)", state="disabled")
            return
        for movie_path in self.user_prefs.recent_movies:
            p = Path(movie_path)
            label = f"{p.name}  ({p.parent.name})" if p.parent.name else p.name
            self.recent_menu.add_command(
                label=label,
                command=self._make_recent_movie_cmd(movie_path),
            )

    def _on_hud_overlay_toggled(self) -> None:
        enabled = bool(self.var_hud_overlay.get())
        self.user_prefs.hud_waypoint_overlay = enabled
        self._save_current_preferences()
        if self.client is not None and self.client.connected:
            self._rpc_async(
                "overlay.setConfig",
                {
                    "waypointOverlay": enabled,
                    "lookaheadTicks": int(self.user_prefs.hud_overlay_lookahead_ticks),
                    "attackRangeRings": bool(self.user_prefs.hud_attack_range_rings),
                    "sightRangeRings": bool(self.user_prefs.hud_sight_range_rings),
                    "ringScope": str(self.user_prefs.hud_ring_scope),
                    "astarPaths": bool(self.user_prefs.hud_astar_paths),
                },
            )

    def _sync_preferences_to_live_agent(self, *, push_hotkeys: bool = False, hotkeys_file: str | None = None) -> None:
        cli = self.client
        if cli is None or not cli.connected or self.latest_state.get("multiplayerLocked"):
            return
        prefs = self.user_prefs.normalized()

        def worker() -> None:
            try:
                cli.set_overlay_config(
                    waypoint_overlay=prefs.hud_waypoint_overlay,
                    lookahead_ticks=prefs.hud_overlay_lookahead_ticks,
                    attack_range_rings=prefs.hud_attack_range_rings,
                    sight_range_rings=prefs.hud_sight_range_rings,
                    ring_scope=prefs.hud_ring_scope,
                    astar_paths=prefs.hud_astar_paths,
                )
                if push_hotkeys:
                    cli.set_hotkeys(
                        preset=prefs.hotkey_preset,
                        bindings=prefs.hotkeys,
                        save=bool(hotkeys_file),
                        file=hotkeys_file,
                    )
            except Exception:
                _LOG.warning("Failed to sync preferences/hotkeys to live agent", exc_info=True)

        self._submit_rpc(worker, label="sync_preferences")

    # ------------------------------------------------------------------
    # One-Click Rusted Warfare Launcher & Auto-Connect
    # ------------------------------------------------------------------

    def _open_launch_settings(self) -> None:
        cfg = load_launcher_config(auto_detect=True)
        try:
            cfg.ipc_port = int(self.var_port.get().strip() or str(cfg.ipc_port))
        except ValueError:
            pass
        dlg = LaunchSettingsDialog(self.root, cfg)
        if dlg.result is None:
            return
        self.launcher_config = dlg.result
        self.var_port.set(str(self.launcher_config.ipc_port))
        try:
            save_launcher_config(self.launcher_config)
        except Exception as exc:
            self._set_local_toast(f"Settings save warning: {exc}")
        if dlg.launch_requested:
            self._spawn_rw_and_autoconnect(self.launcher_config)
        else:
            self._set_local_toast("Saved RW launch settings.")

    def _launch_rw_one_click(self) -> None:
        cfg = load_launcher_config(auto_detect=True)
        try:
            cfg.ipc_port = int(self.var_port.get().strip() or str(cfg.ipc_port))
        except ValueError:
            pass
        self.launcher_config = cfg.normalized()
        if not is_valid_rw_install_dir(self.launcher_config.steam_rw_dir):
            self._open_launch_settings()
            return
        self._spawn_rw_and_autoconnect(self.launcher_config)

    def _spawn_rw_and_autoconnect(self, cfg: LauncherConfig) -> None:
        if self.client is not None and self.client.connected:
            if not messagebox.askyesno(
                "Already Connected",
                "TAStudio is already connected to a running RW-TAS instance. Launch another window?",
                parent=self.root,
            ):
                return
        try:
            proc = launch_rusted_warfare(cfg)
        except Exception as exc:
            messagebox.showerror("Launch Failed", str(exc), parent=self.root)
            return

        self._launch_proc = proc
        self.var_host.set("127.0.0.1")
        self.var_port.set(str(cfg.ipc_port))
        self.var_conn_status.set("LAUNCHING RW...")
        self.lbl_conn.configure(foreground="#ebcb8b")
        self._set_local_toast(f"Launched RW ({cfg.arch}-bit, PID {proc.pid}) — waiting for agent IPC...", hold_seconds=6.0)

        self._launch_poll_cancel.set()
        cancel_ev = threading.Event()
        self._launch_poll_cancel = cancel_ev
        port = cfg.ipc_port

        def poller() -> None:
            deadline = time.monotonic() + 30.0
            while not cancel_ev.is_set() and time.monotonic() < deadline:
                if proc.poll() is not None:
                    self._ui_queue.put(
                        ("launch_status", (False, f"Rusted Warfare exited early (code {proc.returncode}). Check logs/rw-tas.log."))
                    )
                    return
                try:
                    cli = RwTasClient(
                        host="127.0.0.1",
                        port=port,
                        on_notification=lambda m, p: self._ui_queue.put(("notif", (m, p))),
                        on_disconnect=lambda: self._ui_queue.put(("disconnected", None)),
                    )
                    cli.connect(timeout=1.0)
                    st = cli.get_state()
                    mv: dict[str, Any] | None = None
                    if not st.get("multiplayerLocked"):
                        cli.subscribe_telemetry(interval_ms=100, include_units=False)
                        mv = cli.get_movie()
                    self._ui_queue.put(("connected", (cli, st, mv)))
                    return
                except Exception:
                    _LOG.debug("Auto-connect poll attempt waiting for RW-TAS IPC on port %d", port, exc_info=True)
                    cancel_ev.wait(0.5)
            if not cancel_ev.is_set():
                self._ui_queue.put(("launch_status", (False, "Timed out waiting for RW-TAS IPC. Click Connect once loaded.")))

        threading.Thread(target=poller, name="rwtas-launch-autoconnect", daemon=True).start()

    def _handle_ui_launch_status(self, payload: Any) -> None:
        ok, msg = payload
        if not ok:
            self.var_conn_status.set("DISCONNECTED")
            self.lbl_conn.configure(foreground="#bf616a")
        self._set_local_toast(str(msg), hold_seconds=6.0)

    # ------------------------------------------------------------------
    # Networking & Serialized Background RPC Helpers
    # ------------------------------------------------------------------

    def _submit_rpc(self, fn: Callable[[], Any], *, label: str = "rpc") -> Future[Any] | None:
        return self._rpc_executor.submit(fn, label=label)

    def _submit_poll(
        self,
        key: str,
        fn: Callable[[], list[tuple[str, Any]] | None],
        *,
        force: bool = False,
        label: str = "",
    ) -> bool:
        return self._rpc_executor.submit_poll(
            key,
            fn,
            ui_queue=self._ui_queue,
            force=force,
            label=label,
        )

    def _connect_async(self) -> None:
        host = self.var_host.get().strip() or "127.0.0.1"
        try:
            port = int(self.var_port.get().strip())
        except ValueError:
            messagebox.showerror("Invalid Port", "Port must be an integer.")
            return

        def worker() -> None:
            try:
                cli = RwTasClient(
                    host=host,
                    port=port,
                    on_notification=lambda m, p: self._ui_queue.put(("notif", (m, p))),
                    on_disconnect=lambda: self._ui_queue.put(("disconnected", None)),
                )
                cli.connect(timeout=2.5)
                st = cli.get_state()
                mv: dict[str, Any] | None = None
                if not st.get("multiplayerLocked"):
                    cli.subscribe_telemetry(interval_ms=100, include_units=False)
                    mv = cli.get_movie()
                self._ui_queue.put(("connected", (cli, st, mv)))
            except Exception as exc:
                _LOG.warning("Connect to %s:%d failed: %s", host, port, exc)
                self._ui_queue.put(("connect_err", str(exc)))

        self._submit_rpc(worker, label="connect")

    def _reset_live_tracking_state(self) -> None:
        self._invalidate_minimap_map_cache()
        self._last_seen_map_path = ""
        self._was_in_match = False
        self._was_mp_locked = False
        self._last_gz_ticks = []
        self._last_gz_version = None
        self._last_movie_revision = None
        self._last_movie_cmd_count = -1
        self._last_movie_rerecord_count = -1

    def _promote_online_movie_to_offline(self) -> bool:
        """Promotes the last-loaded online movie into `offline_movie` on disconnect for seamless editing."""
        if not self.movie_commands and not self.movie_header:
            return False
        hdr = copy.deepcopy(self.movie_header) if isinstance(self.movie_header, dict) else {}
        self.offline_movie = RwtasMovie(
            header=hdr,
            units=copy.deepcopy(self.movie_units),
            commands=copy.deepcopy(self.movie_commands),
            checkpoints=checkpoints_dict_to_list(self.movie_checkpoints),
        )
        return True

    def _disconnect(self) -> None:
        cli = self.client
        self.client = None
        self._reset_live_tracking_state()
        promoted = self._promote_online_movie_to_offline()
        if cli is not None:
            close_fn = getattr(cli, "close", None)
            if callable(close_fn):
                close_fn()
        try:
            self.var_conn_status.set("DISCONNECTED")
            self.lbl_conn.configure(foreground="#bf616a")
            if promoted:
                self._set_local_toast("Disconnected — active timeline preserved for offline editing.")
        except tk.TclError:
            pass

    def _rpc_async(self, method: str, params: dict[str, Any] | None = None, refresh_movie: bool = False) -> None:
        cli = self.client
        if cli is None or not cli.connected:
            self.var_toast.set("Not connected to RW-TAS agent")
            return
        timeout_s = 30.0 if method in ("hash.capture", "replay.import") else 5.0

        def worker() -> None:
            try:
                if timeout_s != 5.0:
                    try:
                        res = cli.call(method, params or {}, timeout=timeout_s)
                    except TypeError:
                        res = cli.call(method, params or {})
                else:
                    res = cli.call(method, params or {})
                self._ui_queue.put(("rpc_ok", (method, res)))
                if refresh_movie:
                    mv = cli.get_movie()
                    self._ui_queue.put(("movie", mv))
            except Exception as exc:
                _LOG.warning("RPC '%s' failed: %s", method, exc, exc_info=True)
                self._ui_queue.put(("rpc_err", (method, str(exc))))

        self._submit_rpc(worker, label=method)

    def _refresh_movie_async(self) -> None:
        cli = self.client
        if cli is not None and cli.connected:

            def worker() -> None:
                try:
                    mv = cli.get_movie()
                    self._ui_queue.put(("movie", mv))
                except Exception as exc:
                    _LOG.warning("movie.get refresh failed: %s", exc, exc_info=True)
                    self._ui_queue.put(("rpc_err", ("movie.get", str(exc))))

            self._submit_rpc(worker, label="movie.get")
        elif self.offline_movie is not None:
            self.movie_commands = list(self.offline_movie.commands)
            self._refresh_command_table()

    def _on_memory_hide_trees_toggled(self) -> None:
        self._render_memory_tables()
        self._refresh_memory_now()

    def _on_memory_filter_changed(self) -> None:
        self._render_memory_tables()
        self._render_factory_queues_table()

    def _active_memory_subtab(self) -> str:
        if not hasattr(self, "mem_notebook"):
            return "units"
        try:
            cur = self.mem_notebook.select()
        except tk.TclError:
            return "units"
        if cur == str(self.mem_ai_tab):
            return "ai"
        if cur == str(self.mem_factory_tab):
            return "factory"
        if cur == str(self.mem_triggers_tab):
            return "triggers"
        return "units"

    def _on_memory_subtab_changed(self) -> None:
        subtab = self._active_memory_subtab()
        if subtab == "ai":
            self._render_ai_brain_tables()
        elif subtab == "factory":
            self._render_factory_queues_table()
        elif subtab == "triggers":
            self._render_triggers_table()
        else:
            self._render_memory_tables()
        self._refresh_memory_now()

    def _refresh_memory_now(self) -> None:
        cli = self.client
        if (
            cli is None
            or not cli.connected
            or not self.latest_state.get("inMatch")
            or self.latest_state.get("multiplayerLocked")
        ):
            return
        team_filter = int(self.latest_state.get("playerTeamId", 0)) if self.var_mem_player_only.get() else None
        sel_only = bool(self.var_mem_selected_only.get())
        exclude_trees = bool(self.var_mem_hide_trees.get())
        subtab = self._active_memory_subtab()

        def worker() -> list[tuple[str, Any]]:
            if subtab == "ai":
                ai_res = cli.get_ai(team=team_filter)
                return [("ai_data", ai_res)]
            if subtab == "triggers":
                tr_res = cli.get_triggers()
                return [("triggers_data", tr_res)]
            if subtab == "factory":
                u_res = cli.get_units(
                    team=team_filter,
                    selected_only=sel_only,
                    exclude_trees=exclude_trees,
                    limit=400,
                    include_details=True,
                )
                t_res = cli.get_teams()
                return [("memory_details", (u_res.get("units", []), t_res.get("teams", [])))]
            u_res = cli.get_units(
                team=team_filter,
                selected_only=sel_only,
                exclude_trees=exclude_trees,
                limit=400,
            )
            t_res = cli.get_teams()
            return [("memory", (u_res.get("units", []), t_res.get("teams", [])))]

        self._submit_poll("memory", worker, label=f"memory:{subtab}")

    def _periodic_memory_poll(self) -> None:
        if self._closing:
            return
        try:
            if (
                self.var_mem_autorefresh.get()
                and self.client is not None
                and self.client.connected
                and self.latest_state.get("inMatch")
                and not self.latest_state.get("multiplayerLocked")
            ):
                cur_tab = self.notebook.select()
                if cur_tab == str(self.minimap_tab):
                    self._refresh_minimap_now()
                elif cur_tab == str(self.memory_tab):
                    self._refresh_memory_now()
        finally:
            if not self._closing:
                try:
                    self.root.after(350, self._periodic_memory_poll)
                except tk.TclError:
                    pass

    # ------------------------------------------------------------------
    # UI Queue Dispatch & State Synchronization
    # ------------------------------------------------------------------

    def _set_local_toast(self, message: str, hold_seconds: float = 4.0) -> None:
        self.var_toast.set(message)
        self._local_toast_until = time.monotonic() + max(0.0, hold_seconds)

    def _dismiss_toast(self) -> None:
        self._local_toast_until = 0.0
        self.var_toast.set("")

    def _sync_banner_host_visibility(self) -> None:
        try:
            want = self._alert_banner_visible or self._toast_banner_visible
            if want and not self._banner_host_visible:
                self.banner_host.pack(fill="x", after=self.strip_frame)
                self._banner_host_visible = True
            elif not want and self._banner_host_visible:
                self.banner_host.pack_forget()
                self._banner_host_visible = False
        except tk.TclError:
            pass

    def _update_banner_wraplengths(self, _event: Any = None) -> None:
        try:
            ev_w = int(getattr(_event, "width", 0) or 0) if _event is not None else 0
            root_w = int(self.root.winfo_width() or 0)
            avail = ev_w if ev_w > 1 else (root_w if root_w > 1 else 1280)
            self.lbl_telemetry.configure(wraplength=max(260, avail - 24))
            self.lbl_alert_banner.configure(wraplength=max(260, avail - 36))
            self.lbl_toast.configure(wraplength=max(220, avail - 120))
        except tk.TclError:
            pass

    def _on_toast_var_changed(self, *_args: Any) -> None:
        if self._closing:
            return
        try:
            msg = self.var_toast.get().strip()
        except tk.TclError:
            return
        if not msg:
            if self._toast_banner_visible:
                try:
                    self.toast_frame.pack_forget()
                except tk.TclError:
                    pass
                self._toast_banner_visible = False
            self._sync_banner_host_visibility()
            return
        st = classify_toast_style(msg)
        try:
            self.toast_frame.configure(
                bg=st["bg"],
                highlightbackground=st["border"],
                highlightcolor=st["border"],
            )
            self.toast_accent.configure(bg=st["accent"])
            self.lbl_toast_badge.configure(text=st["badge"], bg=st["badge_bg"], fg=st["badge_fg"])
            self.lbl_toast.configure(bg=st["bg"], fg=st["fg"])
            self.btn_toast_dismiss.configure(
                bg=st["bg"],
                fg=st["fg"],
                activebackground=st["border"],
            )
            self._update_banner_wraplengths()
            if not self._toast_banner_visible:
                self.toast_frame.pack(fill="x", padx=8, pady=(2, 3))
                self._toast_banner_visible = True
            self._sync_banner_host_visibility()
        except tk.TclError:
            pass

    def _poll_ui_queue(self) -> None:
        if self._closing:
            return
        try:
            while True:
                kind, payload = self._ui_queue.get_nowait()
                handler = self._ui_handlers.get(kind)
                if handler is not None:
                    handler(payload)
        except queue.Empty:
            pass
        if not self._closing:
            try:
                self.root.after(50, self._poll_ui_queue)
            except tk.TclError:
                pass

    def _handle_ui_connected(self, payload: Any) -> None:
        cli, st, mv = payload
        self._launch_poll_cancel.set()
        if self.client is not None and self.client is not cli:
            self.client.close()
        self.client = cli
        self._last_gz_version = None
        if mv is not None and isinstance(st, dict):
            st_mv = st.get("movie") or {}
            if st_mv.get("revision") is not None:
                self._last_movie_revision = int(st_mv["revision"])
            self._last_movie_cmd_count = int(st_mv.get("commandCount", len(mv.get("commands") or [])))
            self._last_movie_rerecord_count = int(st_mv.get("rerecordCount", 0))
        self.var_conn_status.set(f"CONNECTED ({cli.host}:{cli.port})")
        self.lbl_conn.configure(foreground="#a3be8c")
        self._apply_state(st)
        if mv is not None:
            self._apply_movie(mv)
        self._sync_preferences_to_live_agent(push_hotkeys=(self.user_prefs.hotkey_preset != "US"))

    def _handle_ui_connect_err(self, payload: Any) -> None:
        self.var_conn_status.set("DISCONNECTED")
        self.lbl_conn.configure(foreground="#bf616a")
        self._set_local_toast(f"Connect failed: {payload}")

    def _handle_ui_disconnected(self, _payload: Any) -> None:
        self.client = None
        self._reset_live_tracking_state()
        promoted = self._promote_online_movie_to_offline()
        self.var_conn_status.set("DISCONNECTED")
        self.lbl_conn.configure(foreground="#bf616a")
        if promoted:
            self._set_local_toast("Disconnected — active timeline preserved for offline editing.")

    def _handle_ui_notif(self, payload: Any) -> None:
        method, params = payload
        if method == "telemetry" and isinstance(params, dict):
            self._apply_state(params)

    def _handle_ui_memory(self, payload: Any) -> None:
        if self.latest_state.get("multiplayerLocked"):
            return
        units, teams = payload
        self.last_units = units
        self.last_teams = teams
        self._render_memory_tables()
        self._redraw_minimap()

    def _handle_ui_memory_details(self, payload: Any) -> None:
        if self.latest_state.get("multiplayerLocked"):
            return
        units, teams = payload
        self.last_units = units
        self.last_detailed_units = units
        self.last_teams = teams
        self._render_memory_tables()
        self._render_factory_queues_table()
        self._redraw_minimap()

    def _handle_ui_ai_data(self, payload: Any) -> None:
        if self.latest_state.get("multiplayerLocked"):
            return
        if isinstance(payload, dict):
            self.last_ai_data = payload
            self._render_ai_brain_tables()
            self._redraw_minimap()

    def _handle_ui_triggers_data(self, payload: Any) -> None:
        if self.latest_state.get("multiplayerLocked"):
            return
        if isinstance(payload, dict):
            self.last_triggers_data = payload
            self._render_triggers_table()

    def _handle_ui_rpc_ok(self, payload: Any) -> None:
        method, res = payload
        if not isinstance(res, dict):
            return
        if method == "hash.capture":
            self._set_local_toast(
                f"HASH@T{res.get('tick')} sha={str(res.get('combinedSha256', ''))[:12]} cs={res.get('replayChecksum')}"
            )
        elif method == "movie.save":
            self._set_local_toast(f"Saved {Path(str(res.get('path', ''))).name}")
        elif method == "replay.exportMovie":
            self._set_local_toast(f"Exporting .replay -> {Path(str(res.get('outputPath', ''))).name}")
        elif method == "optimizer.apply":
            self._set_local_toast(f"Applied Optimizer Best (score={float(res.get('score', 0.0)):.2f})")
        elif method == "branch.load":
            self._set_local_toast(f"Loaded branch '{res.get('name', '')}' -> T{res.get('tick', 0)}")

    def _handle_ui_rpc_err(self, payload: Any) -> None:
        method, msg = payload
        self._set_local_toast(f"{method}: {msg}")

    def _handle_ui_branch_saved(self, info: Any) -> None:
        self._refresh_branches()
        self._set_local_toast(f"Saved branch '{info.name}' @T{info.tick}")

    def _handle_ui_script_done(self, payload: Any) -> None:
        ok, out_text, count, pre_cmds = payload
        self.script_ide.set_running(False)
        if out_text:
            self.script_ide.append_output(out_text, is_error=not ok)
        if ok and count > 0:
            self._push_undo(f"Script Macro (+{count} cmd)", pre_cmds)
        status_line = (
            f"\n[OK] Macro finished — submitted {count} command(s).\n"
            if ok
            else "\n[ERROR] Macro failed (see details above).\n"
        )
        self.script_ide.append_output(status_line, is_error=not ok)
        if ok:
            self._refresh_movie_async()

    def _handle_ui_script_reactive_progress(self, payload: Any) -> None:
        tick, n_cmds = payload
        self.var_opt_status.set(f"Reactive Compile: T{tick} ({n_cmds} compiled cmds)")

    def _handle_ui_script_reactive_done(self, payload: Any) -> None:
        ok, out_text, compiled, pre_cmds, mv = payload
        self._opt_running = False
        self.script_ide.set_running(False)
        if out_text:
            self.script_ide.append_output(out_text, is_error=not ok)
        if ok:
            self._push_undo(f"Compile Reactive ({len(compiled)} cmds)", pre_cmds)
            if isinstance(mv, dict):
                self._apply_movie(mv)
            else:
                self.movie_commands = copy.deepcopy(list(compiled))
                if self.offline_movie is not None:
                    self.offline_movie.commands = copy.deepcopy(list(compiled))
                    self.offline_movie.sort_and_normalize_commands()
                self._refresh_command_table()
            self.script_ide.append_output(
                f"\n[OK] Compiled reactive script -> {len(compiled)} deterministic .rwtas command(s).\n",
                is_error=False,
            )
            self._set_local_toast(f"Compiled reactive script ({len(compiled)} cmds)")
        else:
            self.script_ide.append_output(
                "\n[ERROR] Reactive compile failed (see details above).\n",
                is_error=True,
            )

    def _handle_ui_script_opt_trial(self, payload: Any) -> None:
        tr, best = payload
        is_best = tr.trial_index == best.trial_index
        self._append_optimizer_trial_row(tr, is_best=is_best)
        mark = "★" if is_best else " "
        flags = (
            " [WIN]"
            if tr.metrics.victory
            else (" [PRUNED]" if tr.metrics.pruned_at_cutoff else (" [TIMEOUT]" if tr.metrics.timed_out else ""))
        )
        self.script_ide.append_output(
            f"{mark} Trial #{tr.trial_index:02d}: score={tr.score:.2f} @T{tr.metrics.tick}{flags} "
            f"params={tr.params} ({tr.elapsed_ms:.0f} ms)\n"
        )
        self.var_opt_status.set(
            f"Script Trial #{tr.trial_index}: score={tr.score:.2f} | Best #{best.trial_index}: {best.score:.2f}"
        )

    def _handle_ui_script_opt_done(self, payload: Any) -> None:
        ok, out_text, res = payload
        self._opt_running = False
        self.script_ide.set_running(False)
        if out_text:
            self.script_ide.append_output(out_text, is_error=not ok)
        if ok and res is not None:
            self._opt_last_result = res
            self.script_ide.set_apply_best_enabled(res.best is not None)
            if res.best is not None:
                tag = "CANCELLED" if res.cancelled else "DONE"
                summary = (
                    f"\n[{tag}] Best #{res.best.trial_index}: score={res.best.score:.2f} "
                    f"@T{res.best.metrics.tick} params={res.best.params} "
                    f"({len(res.trials)} trials in {res.total_elapsed_s:.1f}s)\n"
                )
                self.script_ide.append_output(summary, is_error=False)
                self.var_opt_status.set(summary.strip())
            else:
                self.script_ide.append_output("\n[DONE] No trials completed.\n", is_error=False)
        else:
            self.script_ide.set_apply_best_enabled(False)
            self.script_ide.append_output("\n[ERROR] Optimizer script failed (see details above).\n", is_error=True)

    def _handle_ui_opt_baseline(self, payload: Any) -> None:
        base_score, base_metrics = payload
        self.var_opt_status.set(
            f"Baseline @T{base_metrics.tick}: score={base_score:.2f} "
            f"(P_HP={base_metrics.player_hp:.0f} E_HP={base_metrics.enemy_hp:.0f}) — searching..."
        )

    def _handle_ui_opt_trial(self, payload: Any) -> None:
        tr, best = payload
        self._append_optimizer_trial_row(tr, is_best=(tr.trial_index == best.trial_index))
        self.var_opt_status.set(
            f"Trial #{tr.trial_index}: score={tr.score:.2f} | Best #{best.trial_index}: {best.score:.2f} {best.params}"
        )

    def _handle_ui_opt_done(self, res: Any) -> None:
        self._opt_running = False
        self._opt_last_result = res
        if res.best is not None:
            delta = (
                f" ({res.best.score - res.baseline_score:+.2f} vs baseline)"
                if res.baseline_score is not None
                else ""
            )
            tag = "CANCELLED" if res.cancelled else "DONE"
            self.var_opt_status.set(
                f"[{tag}] Best #{res.best.trial_index}: score={res.best.score:.2f}{delta} "
                f"params={res.best.params} ({len(res.trials)} trials in {res.total_elapsed_s:.1f}s)"
            )
        else:
            self.var_opt_status.set(f"Finished with 0 trials ({res.total_elapsed_s:.1f}s)")

    def _handle_ui_opt_err(self, payload: Any) -> None:
        self._opt_running = False
        self.var_opt_status.set(f"Optimizer error: {payload}")
        self._set_local_toast(f"Optimizer error: {payload}")

    def _handle_ui_lint_applied(self, payload: Any) -> None:
        self._set_local_toast(
            f"Applied lint: {payload.get('remappedCommands', 0)} remapped, "
            f"{payload.get('checkpointsWritten', 0)} cp(s), -{payload.get('greenzoneInvalidated', 0)} GZ"
        )
        self._refresh_movie_async()
        self._fetch_lint_report_async()

    def _handle_ui_replay_imported(self, payload: Any) -> None:
        res, pre_cmds, pre_hdr, pre_cps = payload
        if not isinstance(res, dict):
            return
        if pre_cmds or pre_hdr:
            self.undo_stack.push(
                "Import .replay",
                pre_cmds,
                before_header=pre_hdr,
                before_checkpoints=pre_cps,
            )
            self._update_undo_redo_buttons()
        mv = res.get("movie")
        if isinstance(mv, dict):
            self._apply_movie(mv)
        elif res.get("loadedIntoAgent"):
            self._refresh_movie_async()
        saved_path = str(res.get("outputPath") or "").strip()
        if saved_path:
            self._record_recent_movie(saved_path)
        imported_n = int(res.get("importedCommands", 0))
        skipped_other = int(res.get("skippedOtherTeamCommands", 0))
        all_teams = bool(res.get("includeAllTeams", False))
        map_name = str(res.get("mapName") or res.get("mapPath") or "?")
        seed = res.get("initialSeed", 0)
        ai_diff = res.get("aiDifficulty", 0)
        if all_teams:
            cmd_summary = f"Imported {imported_n} cmds (all teams)"
        elif skipped_other > 0:
            cmd_summary = f"Imported {imported_n} player cmds ({skipped_other} AI/other-team filtered)"
        else:
            cmd_summary = f"Imported {imported_n} player cmds"
        if res.get("mapMismatch"):
            toast_msg = f"MAP MISMATCH: {cmd_summary} — load {map_name} first"
        else:
            rewound_note = " (rewound to T0)" if res.get("rewoundToTickZero") else ""
            toast_msg = f"{cmd_summary} — {map_name}, seed={seed}, aiDiff={ai_diff}{rewound_note}"
        self._set_local_toast(toast_msg, hold_seconds=6.0)
        if res.get("lintStarted") and hasattr(self, "lint_tab"):
            try:
                self.notebook.select(self.lint_tab)
            except tk.TclError:
                pass
        warnings = res.get("warnings") or []
        if warnings:
            messagebox.showwarning(
                "Replay Import Warnings",
                "Replay imported with warnings:\n\n- " + "\n- ".join(str(w) for w in warnings),
                parent=self.root,
            )

    def _handle_ui_undo_applied(self, payload: Any) -> None:
        action, label, res = payload
        gz_inv = int(res.get("greenzoneInvalidated", 0)) if isinstance(res, dict) else 0
        seed_note = ""
        if isinstance(res, dict) and res.get("headerChanged"):
            seed_note = f", seed={res.get('initialSeed')}"
        self._set_local_toast(f"{action}: {label} (-{gz_inv} GZ{seed_note})")
        self._update_undo_redo_buttons()
        self._rebuild_recent_movies_menu()

    def _update_alert_banner(self, st: dict[str, Any]) -> None:
        mp_locked = bool(st.get("multiplayerLocked", False))
        health = st.get("health")

        if mp_locked:
            msg = "MULTIPLAYER LOCK ACTIVE — RW-TAS is strictly disabled in multiplayer lobbies and matches (singleplayer only)."
            bg = "#5c1b1b"
        elif isinstance(health, dict) and health.get("healthy") is False:
            summary = str(health.get("summary", "Incompatible RW version or hook mismatch"))
            msg = f"COMPATIBILITY WARNING: {summary} — Check logs/rw-tas.log"
            bg = "#6b3e11"
        else:
            if self._alert_banner_visible:
                self.lbl_alert_banner.pack_forget()
                self._alert_banner_visible = False
            self.var_alert_banner.set("")
            self._sync_banner_host_visibility()
            return

        self.var_alert_banner.set(msg)
        self.lbl_alert_banner.configure(bg=bg)
        self._update_banner_wraplengths()
        if not self._alert_banner_visible:
            if self._toast_banner_visible:
                self.lbl_alert_banner.pack(fill="x", padx=8, pady=(2, 2), before=self.toast_frame)
            else:
                self.lbl_alert_banner.pack(fill="x", padx=8, pady=(2, 2))
            self._alert_banner_visible = True
        self._sync_banner_host_visibility()

    def _clear_cached_match_telemetry(self) -> None:
        """Immediately purges all cached match telemetry (units, teams, trails, AI, triggers, map)."""
        self.last_units = []
        self.last_teams = []
        self.last_detailed_units = []
        self.last_trails_data = {}
        self.last_ai_data = {}
        self.last_triggers_data = {}
        self._last_gz_ticks = []
        self._last_gz_version = None
        self._mm_hover_tooltip = None
        self._invalidate_minimap_map_cache()
        self._render_memory_tables()
        self._render_ai_brain_tables()
        self._render_factory_queues_table()
        self._render_triggers_table()
        self._redraw_minimap()

    def _handle_mp_lock_transition(self, mp_locked: bool) -> None:
        if mp_locked:
            has_cached = bool(
                self.last_units
                or self.last_teams
                or self.last_detailed_units
                or self.last_trails_data
                or self.last_ai_data
                or self.last_triggers_data
                or self.last_map_data
                or self._last_gz_ticks
            )
            if has_cached or not self._was_mp_locked:
                self._clear_cached_match_telemetry()
        self._was_mp_locked = mp_locked

    def _sync_greenzone_state(self, gz: dict[str, Any], mp_locked: bool) -> None:
        if mp_locked:
            self._last_gz_ticks = []
            self._last_gz_version = None
            self.var_gz_info.set("GZ: disabled (multiplayer lock)")
            return

        raw_ver = gz.get("version")
        gz_ver = int(raw_ver) if raw_ver is not None else None
        gz_size = int(gz.get("size", 0) or 0)
        if "ticks" in gz and gz.get("ticks") is not None:
            self._last_gz_ticks = [int(t) for t in gz["ticks"]]
            if gz_ver is not None:
                self._last_gz_version = gz_ver
        elif gz_size == 0 and (gz_ver is None or gz_ver != self._last_gz_version):
            self._last_gz_ticks = []
            if gz_ver is not None:
                self._last_gz_version = gz_ver
        # When `ticks` is omitted with unchanged `greenzone.version`, keep `_last_gz_ticks` intact.

        gz_mb = float(gz.get("totalBytes", 0)) / (1024.0 * 1024.0)
        self.var_gz_info.set(
            f"GZ: {gz_size} snaps ({gz_mb:.2f} MB) | "
            f"Avg S/L: {float(gz.get('avgSaveMs', 0.0)):.1f}/{float(gz.get('avgLoadMs', 0.0)):.1f} ms"
        )

    def _sync_movie_revision(self, mv: dict[str, Any], mv_cmds: int, rr: int, mp_locked: bool) -> None:
        raw_rev = mv.get("revision")
        mv_rev = int(raw_rev) if raw_rev is not None else None
        changed = False
        if mv_rev is not None:
            if self._last_movie_revision is None or mv_rev != self._last_movie_revision:
                self._last_movie_revision = mv_rev
                changed = True
            self._last_movie_cmd_count = mv_cmds
            self._last_movie_rerecord_count = rr
        else:
            if mv_cmds != self._last_movie_cmd_count or rr != self._last_movie_rerecord_count:
                self._last_movie_cmd_count = mv_cmds
                self._last_movie_rerecord_count = rr
                changed = True
        if changed and not mp_locked and not self._opt_running and not self._seed_running:
            self._refresh_movie_async()

    def _apply_state(self, st: dict[str, Any]) -> None:
        self.latest_state = st
        mp_locked = bool(st.get("multiplayerLocked", False))
        self._update_alert_banner(st)
        self._handle_mp_lock_transition(mp_locked)
        in_match = bool(st.get("inMatch", False))
        tick = int(st.get("tick", 0))
        igt_ms = int(st.get("igtMs", 0))
        mode = str(st.get("mode", "PAUSED"))
        speed = str(st.get("speedLabel", "1.0x"))
        seed = st.get("seed", 0)
        map_name = st.get("mapName", "") or "(menu)"
        staged = int(st.get("stagedPlayerCmds", 0))
        mv = st.get("movie") or {}
        mv_mode = str(mv.get("mode", "OFF"))
        mv_cmds = int(mv.get("commandCount", 0))
        rr = int(mv.get("rerecordCount", 0))

        self.var_speed.set(speed)
        self.var_movie_mode.set(mv_mode)

        sec = igt_ms / 1000.0
        mins = int(sec // 60)
        rem = sec - mins * 60
        outcome = "  [VICTORY]" if st.get("victory") else ("  [DEFEAT]" if st.get("defeat") else "")
        seeking = st.get("seeking") or {}
        seek_str = f"  [SEEK -> T{seeking.get('targetTick', 0)}]" if seeking.get("active") else ""
        exp = st.get("replayExport") or {}
        exp_str = "  [EXP .replay]" if exp.get("active") else ""
        lint = st.get("lint") or {}
        lint_active = bool(lint.get("active", False))
        lint_str = f"  [LINT T{lint.get('currentTick', 0)}/{lint.get('endTick', 0)}]" if lint_active else ""

        if lint_active:
            self.var_lint_status.set(
                f"Linting movie from T0: T{lint.get('currentTick', 0)} / T{lint.get('endTick', 0)}..."
            )
        elif self._lint_was_active and lint.get("hasReport"):
            self._fetch_lint_report_async()
        self._lint_was_active = lint_active

        self.var_telemetry_line.set(
            f"[{mode}] {speed}  |  T{tick} ({mins:02d}:{rem:05.2f})  |  Map: {map_name}  |  "
            f"Seed: {seed}  |  Movie: {mv_mode} ({mv_cmds} cmds, RR:{rr}, Staged:{staged})"
            f"{seek_str}{lint_str}{outcome}{exp_str}"
        )
        self._sync_remote_toast(st.get("toast"))
        self._sync_greenzone_state(st.get("greenzone") or {}, mp_locked)

        slots = st.get("savestateSlots") or []
        for idx, btn in enumerate(self._slot_buttons):
            if idx < len(slots) and slots[idx].get("occupied"):
                btn.configure(text=f"L{idx + 1}:T{slots[idx].get('tick', 0)}")
            else:
                btn.configure(text=f"L{idx + 1}:---")

        self._redraw_timelines()
        self._sync_remote_overlay_state(st.get("overlay"))
        self._sync_map_and_branch_context(in_match, str(st.get("mapPath") or map_name or ""), map_name)
        self._sync_movie_revision(mv, mv_cmds, rr, mp_locked)

    def _sync_remote_toast(self, toast: Any) -> None:
        if toast:
            toast_str = str(toast)
            if time.monotonic() >= self._local_toast_until and toast_str != self._last_remote_toast:
                self.var_toast.set(toast_str)
            self._last_remote_toast = toast_str
        else:
            self._last_remote_toast = ""

    def _sync_map_and_branch_context(self, in_match: bool, cur_map_path: str, map_name: str) -> None:
        if not in_match and self._was_in_match:
            self._invalidate_minimap_map_cache()
            self._last_seen_map_path = ""
        elif in_match and cur_map_path:
            if self._last_seen_map_path and cur_map_path != self._last_seen_map_path:
                self._invalidate_minimap_map_cache()
            self._last_seen_map_path = cur_map_path
        self._was_in_match = in_match

        if in_match and map_name and map_name != self._last_branch_map:
            self._last_branch_map = map_name
            self._refresh_branches()

    def _sync_remote_overlay_state(self, ovly: Any) -> None:
        if not isinstance(ovly, dict):
            return
        if "waypointOverlay" in ovly:
            remote_ovly = bool(ovly.get("waypointOverlay"))
            if bool(self.var_hud_overlay.get()) != remote_ovly:
                self.var_hud_overlay.set(remote_ovly)
        if "attackRangeRings" in ovly:
            self.user_prefs.hud_attack_range_rings = bool(ovly.get("attackRangeRings"))
        if "sightRangeRings" in ovly:
            self.user_prefs.hud_sight_range_rings = bool(ovly.get("sightRangeRings"))
        if "ringScope" in ovly:
            self.user_prefs.hud_ring_scope = str(ovly.get("ringScope") or "selected")
        if "astarPaths" in ovly:
            self.user_prefs.hud_astar_paths = bool(ovly.get("astarPaths"))

    def _apply_movie(self, mv: dict[str, Any]) -> None:
        if not isinstance(mv, dict):
            return
        self.movie_header = mv.get("header")
        if "units" in mv:
            self.movie_units = copy.deepcopy(list(mv.get("units") or []))
        self.movie_commands = list(mv.get("commands") or [])
        self.movie_checkpoints = checkpoints_list_to_dict(mv.get("checkpoints"))
        self._last_movie_cmd_count = len(self.movie_commands)
        if mv.get("revision") is not None:
            self._last_movie_revision = int(mv["revision"])
        hdr = self.movie_header if isinstance(self.movie_header, dict) else {}
        if hdr.get("rerecordCount") is not None:
            self._last_movie_rerecord_count = int(hdr["rerecordCount"])
        self._refresh_command_table()
        self._redraw_minimap()

    # ------------------------------------------------------------------
    # Transport & Memory Watch Handlers
    # ------------------------------------------------------------------

    def _on_speed_selected(self, _event: tk.Event[Any]) -> None:
        val = self.var_speed.get()
        if val == "TURBO":
            self._rpc_async("control.setTurbo", {"enabled": True})
        else:
            try:
                mult = float(val.rstrip("x"))
                self._rpc_async("control.setSpeed", {"multiplier": mult})
            except ValueError:
                pass

    def _on_movie_mode_selected(self, _event: tk.Event[Any]) -> None:
        mode = self.var_movie_mode.get()
        self._rpc_async("movie.setMode", {"mode": mode}, refresh_movie=True)

    def _capture_hash(self) -> None:
        self._rpc_async("hash.capture")

    def _export_replay(self) -> None:
        path = filedialog.asksaveasfilename(
            title="Export Vanilla .replay",
            defaultextension=".replay",
            filetypes=[("Rusted Warfare Replay", "*.replay"), ("All Files", "*.*")],
        )
        if not path:
            return
        self._rpc_async("replay.exportMovie", {"path": path})

    @staticmethod
    def _repopulate_treeview_preserving_view(
        tree: ttk.Treeview,
        rows: list[tuple[str, tuple[Any, ...]]],
    ) -> None:
        """Rebuilds a Treeview with stable IIDs while preserving yview scroll and selected/focused rows."""
        prev_children = tree.get_children()
        prev_y = float(tree.yview()[0]) if prev_children else 0.0
        prev_sel = tuple(tree.selection())
        prev_focus = tree.focus()

        tree.delete(*prev_children)
        seen_iids: set[str] = set()
        for raw_iid, values in rows:
            iid = raw_iid
            if iid in seen_iids:
                suffix = 2
                while f"{raw_iid}_{suffix}" in seen_iids:
                    suffix += 1
                iid = f"{raw_iid}_{suffix}"
            seen_iids.add(iid)
            tree.insert("", "end", iid=iid, values=values)

        still_selected = [iid for iid in prev_sel if tree.exists(iid)]
        if still_selected:
            tree.selection_set(still_selected)
        if prev_focus and tree.exists(prev_focus):
            tree.focus(prev_focus)
        if rows:
            tree.yview_moveto(prev_y)

    def _render_memory_tables(self) -> None:
        flt = self.var_mem_filter.get().strip().lower()
        hide_trees = bool(self.var_mem_hide_trees.get())
        unit_rows: list[tuple[str, tuple[Any, ...]]] = []
        for idx, u in enumerate(self.last_units):
            uid = u.get("id", idx)
            tag = u.get("tag", "")
            utype = u.get("type", "")
            if hide_trees and (bool(u.get("isTree")) or str(utype).strip().lower() == "tree"):
                continue
            if flt and flt not in f"{uid} {tag} {utype}".lower():
                continue
            hp = f"{float(u.get('hp', 0)):.0f}/{float(u.get('maxHp', 0)):.0f}"
            sh = (
                f"{float(u.get('shield', 0)):.0f}/{float(u.get('maxShield', 0)):.0f}"
                if float(u.get("maxShield", 0)) > 0
                else "-"
            )
            en = f"{float(u.get('energy', 0)):.1f}"
            bld = f"{float(u.get('buildProgress', 1.0)) * 100.0:.0f}%"
            cd = f"{float(u.get('cooldown', 0.0)):.1f}"
            pos = f"({float(u.get('x', 0)):.0f}, {float(u.get('y', 0)):.0f})"
            sel = "*" if u.get("selected") else ""
            unit_rows.append((f"u_{uid}", (uid, tag, utype, u.get("team", 0), pos, hp, sh, en, bld, cd, sel)))
        self._repopulate_treeview_preserving_view(self.unit_tree, unit_rows)

        team_rows: list[tuple[str, tuple[Any, ...]]] = []
        for idx, t in enumerate(self.last_teams):
            role = "PLAYER" if t.get("isPlayer") else ("AI" if t.get("isAi") else "NEUTRAL")
            base_t = f"{float(t['aiBaseAccum']):.1f}" if "aiBaseAccum" in t else "-"
            strat_t = f"{float(t['aiStratCooldown']):.1f}" if "aiStratCooldown" in t else "-"
            defeated = str(t.get("aiDefeated", "-")) if "aiDefeated" in t else "-"
            tid = t.get("teamId", idx)
            team_rows.append(
                (
                    f"t_{tid}",
                    (
                        tid,
                        role,
                        f"${float(t.get('credits', 0.0)):.1f}",
                        t.get("unitCount", 0),
                        t.get("peakUnits", 0),
                        t.get("aiDifficulty", 0),
                        base_t,
                        strat_t,
                        defeated,
                    ),
                )
            )
        self._repopulate_treeview_preserving_view(self.team_tree, team_rows)

    def _render_ai_brain_tables(self) -> None:
        if not hasattr(self, "ai_zones_tree"):
            return
        ai_teams = self.last_ai_data.get("aiTeams") or []
        zone_rows: list[tuple[str, tuple[Any, ...]]] = []
        group_rows: list[tuple[str, tuple[Any, ...]]] = []
        atk_total = 0
        tr_total = 0

        for ai_team in ai_teams:
            if not isinstance(ai_team, dict):
                continue
            tid = int(ai_team.get("teamId", -1))
            for z in ai_team.get("baseZones") or []:
                zid = int(z.get("zoneId", 0))
                pos = f"({float(z.get('x', 0)):.0f}, {float(z.get('y', 0)):.0f}) r{float(z.get('radius', 0)):.0f}"
                ua = f"YES ({float(z.get('underAttackTimer', 0)):.1f})" if z.get("underAttack") else "no"
                blds = f"{int(z.get('builders', 0))} ({int(z.get('idleBuilders', 0))})"
                zone_rows.append(
                    (
                        f"aiz_{tid}_{zid}",
                        (
                            tid,
                            zid,
                            str(z.get("state", "")),
                            pos,
                            ua,
                            str(z.get("targetBuildingType", "") or "-"),
                            int(z.get("unaffordablePrice", 0)),
                            blds,
                            int(z.get("unitCount", 0)),
                            f"{float(z.get('buildDelay', 0.0)):.1f}",
                        ),
                    )
                )
            for g in ai_team.get("attackGroups") or []:
                atk_total += 1
                gid = int(g.get("zoneId", 0))
                status = "ATTACK" if g.get("attacking") else ("STAGING" if g.get("staging") else "IDLE")
                mem = f"{int(g.get('memberCount', 0))}/{int(g.get('desiredSize', 0))}"
                pos = f"({float(g.get('x', 0)):.0f}, {float(g.get('y', 0)):.0f})"
                tgt = f"({float(g.get('targetX', 0)):.0f}, {float(g.get('targetY', 0)):.0f})"
                t_uid = int(g.get("targetUnitId", -1) or -1)
                if t_uid >= 0:
                    tgt = f"{tgt} u#{t_uid}"
                timers = f"w={float(g.get('waitTimer', 0)):.1f} s={float(g.get('stageTimer', 0)):.1f}"
                group_rows.append(
                    (
                        f"aia_{tid}_{gid}",
                        (tid, "ATTACK", gid, status, mem, pos, tgt, str(g.get("moveType", "")), timers),
                    )
                )
            for g in ai_team.get("transportGroups") or []:
                tr_total += 1
                gid = int(g.get("zoneId", 0))
                status = "READY" if g.get("ready") else "LOADING"
                mem = f"{int(g.get('memberCount', 0))}/{int(g.get('desiredCount', 0))}"
                pos = f"({float(g.get('x', 0)):.0f}, {float(g.get('y', 0)):.0f})"
                tgt = f"({float(g.get('targetX', 0)):.0f}, {float(g.get('targetY', 0)):.0f})"
                t_uid = int(g.get("targetUnitId", -1) or -1)
                if t_uid >= 0:
                    tgt = f"{tgt} u#{t_uid}"
                group_rows.append((f"ait_{tid}_{gid}", (tid, "TRANSPORT", gid, status, mem, pos, tgt, "-", "-")))

        self._repopulate_treeview_preserving_view(self.ai_zones_tree, zone_rows)
        self._repopulate_treeview_preserving_view(self.ai_groups_tree, group_rows)
        self.var_mem_ai_summary.set(
            f"AI Teams: {len(ai_teams)} | Base Zones: {len(zone_rows)} | "
            f"Attack Groups: {atk_total} | Transports: {tr_total}"
        )

    def _render_factory_queues_table(self) -> None:
        if not hasattr(self, "factory_tree"):
            return
        flt = self.var_mem_filter.get().strip().lower()
        rows: list[tuple[str, tuple[Any, ...]]] = []
        total_queued = 0
        for u in self.last_detailed_units:
            fac = u.get("factory")
            if not isinstance(fac, dict):
                continue
            uid = u.get("id", "")
            utype = str(u.get("type", ""))
            if flt and flt not in f"{uid} {utype}".lower():
                continue
            q_items = fac.get("queue") or []
            q_count = sum(int(item.get("count", 1) or 1) for item in q_items if isinstance(item, dict))
            total_queued += q_count
            parts: list[str] = []
            for item in q_items:
                if not isinstance(item, dict):
                    continue
                nm = str(item.get("unitType") or item.get("actionId") or "?")
                cnt = int(item.get("count", 1) or 1)
                prog = float(item.get("progress", 0.0) or 0.0)
                parts.append(f"{nm} x{cnt} ({prog * 100.0:.0f}%)" if prog > 0.0 else f"{nm} x{cnt}")
            act = f"{float(fac.get('activeProgress', 0.0) or 0.0) * 100.0:.0f}%" if q_items else "-"
            rx, ry = fac.get("rallyX"), fac.get("rallyY")
            rally_str = f"({float(rx):.0f}, {float(ry):.0f})" if rx is not None and ry is not None else "-"
            pos = f"({float(u.get('x', 0)):.0f}, {float(u.get('y', 0)):.0f})"
            rows.append(
                (f"fq_{uid}", (uid, utype, u.get("team", 0), pos, act, q_count, ", ".join(parts) or "(idle)", rally_str))
            )
        self._repopulate_treeview_preserving_view(self.factory_tree, rows)
        self.var_mem_factory_summary.set(f"Factories: {len(rows)} | Total Queued Units: {total_queued}")

    def _render_triggers_table(self) -> None:
        if not hasattr(self, "triggers_tree"):
            return
        data = self.last_triggers_data
        has_me = bool(data.get("hasMissionEngine", False))
        is_skirm = bool(data.get("isSkirmish", False))
        raw_surv = data.get("survival")
        surv: dict[str, Any] = raw_surv if isinstance(raw_surv, dict) else {}
        surv_str = (
            f"Wave {surv.get('waveNumber', 0)} (t={float(surv.get('waveTimer', 0.0)):.1f})"
            if surv.get("active")
            else "Inactive"
        )
        rows: list[tuple[str, tuple[Any, ...]]] = []
        for idx, tr in enumerate(data.get("triggers") or []):
            if not isinstance(tr, dict):
                continue
            tid = str(tr.get("id", idx))
            rows.append(
                (
                    f"trg_{tid}_{idx}",
                    (
                        tid,
                        str(tr.get("name", "")),
                        str(tr.get("type", "")),
                        tr.get("team", -1),
                        "YES" if tr.get("activated") else "no",
                        "YES" if tr.get("repeat") else "no",
                        f"{int(tr.get('warmupMs', 0))}ms",
                        f"{int(tr.get('delayMs', 0))}ms",
                        f"{int(tr.get('timerMs', 0))}ms",
                        str(tr.get("text", "")),
                    ),
                )
            )
        self._repopulate_treeview_preserving_view(self.triggers_tree, rows)
        self.var_mem_triggers_summary.set(
            f"Mission Engine: {'Yes' if has_me else 'No'} | Skirmish: {'Yes' if is_skirm else 'No'} | "
            f"Survival: {surv_str} | Triggers: {len(rows)}"
        )

    def close(self) -> None:
        if self._closing:
            return
        self._save_current_preferences()
        self._closing = True
        self._launch_poll_cancel.set()
        self._opt_cancel_event.set()
        self._seed_cancel_event.set()
        self._rpc_executor.shutdown(wait=False)
        self._disconnect()
        if self._owns_log_handler:
            close_companion_logging()
        self._ui_handlers.clear()
        try:
            if self.root.winfo_exists():
                for after_id in self.root.tk.splitlist(self.root.tk.call("after", "info")):
                    try:
                        self.root.after_cancel(after_id)
                    except tk.TclError:
                        pass
                self.root.destroy()
        except tk.TclError:
            pass

    def _on_close(self) -> None:
        self.close()

    def run(self) -> None:
        self.root.mainloop()
