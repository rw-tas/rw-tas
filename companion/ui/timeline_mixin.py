"""Synchronized Greenzone / Piano-Roll timeline canvas and command-editing mixin."""

from __future__ import annotations

import copy
import queue
import tkinter as tk
from collections.abc import Callable
from concurrent.futures import Future
from pathlib import Path
from tkinter import filedialog, messagebox, simpledialog, ttk
from typing import TYPE_CHECKING, Any

from ..logging_setup import get_companion_logger
from ..preferences import UserPreferences
from ..rwtas_client import RwTasClient
from ..rwtas_format import (
    RwtasMovie,
    checkpoints_dict_to_list,
    checkpoints_list_to_dict,
    format_command_units,
    load_rwtas_file,
    save_rwtas_file,
    summarize_command,
)
from ..undo_history import TimelineUndoStack, UndoEntry
from .dialogs import CommandEditorDialog, ImportReplayDialog

_LOG = get_companion_logger("timeline")


class TimelineMixin:
    """Provides synchronized timeline viewport, Greenzone/Piano-Roll canvases, and command editing."""

    _PAD_LEFT = 50
    _PAD_RIGHT = 12

    # Attributes initialized by TaStudioApp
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
    undo_stack: TimelineUndoStack
    _last_gz_ticks: list[int]
    _view_auto_fit: bool
    _view_start: float
    _view_end: float
    _hover_tick: int | None
    _hover_cmd_text: str
    _pan_drag_last_x: int | None
    _piano_hitboxes: list[tuple[float, float, float, float, int, int]]
    _opt_pre_search_commands: list[dict[str, Any]] | None
    var_seek_tick: tk.StringVar
    var_auto_resync: tk.BooleanVar
    var_view_info: tk.StringVar
    var_cmd_filter: tk.StringVar
    var_toast: tk.StringVar
    ent_seek: ttk.Entry
    ent_cmd_filter: ttk.Entry
    gz_canvas: tk.Canvas
    timeline_scroll: ttk.Scrollbar
    piano_canvas: tk.Canvas
    cmd_tree: ttk.Treeview
    btn_undo: ttk.Button
    btn_redo: ttk.Button
    recent_menu: tk.Menu
    user_prefs: UserPreferences

    if TYPE_CHECKING:

        def _submit_rpc(self, fn: Callable[[], Any], *, label: str = "rpc") -> Future[Any] | None:
            return None

        def _rpc_async(self, method: str, params: dict[str, Any] | None = None, refresh_movie: bool = False) -> None:
            return None

        def _refresh_movie_async(self) -> None:
            return None

        def _refresh_branches(self, preserve_filter: bool = False) -> None:
            return None

        def _set_local_toast(self, message: str, hold_seconds: float = 4.0) -> None:
            return None

        def _record_recent_movie(self, path: str | Path) -> None:
            return None

    def _build_timeline_tab(self) -> None:
        tab = ttk.Frame(self.notebook, padding=6)
        self.notebook.add(tab, text="Piano-Roll & Command Timeline")

        toolbar_edit = ttk.Frame(tab)
        toolbar_edit.pack(fill="x", pady=(0, 3))
        ttk.Button(toolbar_edit, text="Refresh", command=self._refresh_movie_async).pack(side="left", padx=(0, 2))
        ttk.Button(toolbar_edit, text="Seek -> Cmd", command=self._seek_to_selected_command).pack(side="left", padx=2)
        ttk.Separator(toolbar_edit, orient="vertical").pack(side="left", fill="y", padx=6)
        ttk.Button(toolbar_edit, text="+ Add Cmd", command=self._add_command_dialog).pack(side="left", padx=2)
        ttk.Button(toolbar_edit, text="Edit Cmd", command=self._edit_selected_command).pack(side="left", padx=2)
        ttk.Button(toolbar_edit, text="Copy Cmd", command=self._duplicate_selected_command).pack(side="left", padx=2)
        ttk.Button(toolbar_edit, text="Delete Cmd", command=self._delete_selected_command).pack(side="left", padx=2)
        ttk.Button(toolbar_edit, text="Shift Ticks (±Δ)", command=self._shift_commands_dialog).pack(side="left", padx=2)
        ttk.Separator(toolbar_edit, orient="vertical").pack(side="left", fill="y", padx=6)
        self.btn_undo = ttk.Button(toolbar_edit, text="Undo", command=self._undo_timeline, state="disabled")
        self.btn_undo.pack(side="left", padx=2)
        self.btn_redo = ttk.Button(toolbar_edit, text="Redo", command=self._redo_timeline, state="disabled")
        self.btn_redo.pack(side="left", padx=2)
        ttk.Separator(toolbar_edit, orient="vertical").pack(side="left", fill="y", padx=6)
        ttk.Button(toolbar_edit, text="Clear Staged", command=lambda: self._rpc_async("movie.clearStaged")).pack(
            side="left", padx=2
        )

        toolbar_file = ttk.Frame(tab)
        toolbar_file.pack(fill="x", pady=(0, 6))
        ttk.Button(toolbar_file, text="Load .rwtas...", command=self._load_movie_dialog).pack(side="left", padx=(0, 2))
        ttk.Button(toolbar_file, text="Import .replay...", command=self._import_replay_dialog).pack(side="left", padx=2)
        mb_recent = ttk.Menubutton(toolbar_file, text="Recent")
        self.recent_menu = tk.Menu(mb_recent, tearoff=False, bg="#141820", fg="#eceff4")
        mb_recent.configure(menu=self.recent_menu)
        mb_recent.pack(side="left", padx=2)
        ttk.Button(toolbar_file, text="Save .rwtas...", command=self._save_movie_dialog).pack(side="left", padx=2)
        ttk.Separator(toolbar_file, orient="vertical").pack(side="left", fill="y", padx=6)
        ttk.Checkbutton(toolbar_file, text="Auto-Resync", variable=self.var_auto_resync).pack(side="left", padx=(2, 4))

        filter_frm = ttk.Frame(toolbar_file)
        filter_frm.pack(side="right")
        ttk.Label(filter_frm, text="Filter:").pack(side="left", padx=(6, 4))
        self.ent_cmd_filter = ttk.Entry(filter_frm, textvariable=self.var_cmd_filter, width=24)
        self.ent_cmd_filter.pack(side="left")
        self.ent_cmd_filter.bind("<KeyRelease>", lambda _e: self._refresh_command_table())

        # Visual Piano-Roll Strip (zoomable, clickable commands & exact-tick seek)
        self.piano_canvas = tk.Canvas(tab, height=112, bg="#141820", highlightthickness=1, highlightbackground="#3b4252")
        self.piano_canvas.pack(fill="x", pady=(0, 6))
        self.piano_canvas.bind("<Button-1>", self._on_piano_canvas_click)
        self.piano_canvas.bind("<Double-1>", self._on_piano_canvas_double_click)
        self.piano_canvas.bind("<Motion>", lambda e: self._on_timeline_motion(e, self.piano_canvas, is_piano=True))
        self.piano_canvas.bind("<Leave>", lambda _e: self._on_timeline_leave())
        self.piano_canvas.bind("<MouseWheel>", lambda e: self._on_timeline_wheel(e, self.piano_canvas))
        self.piano_canvas.bind("<Shift-MouseWheel>", lambda e: self._on_timeline_shift_wheel(e))
        self.piano_canvas.bind("<Button-4>", lambda e: self._on_timeline_wheel_linux(e, self.piano_canvas))
        self.piano_canvas.bind("<Button-5>", lambda e: self._on_timeline_wheel_linux(e, self.piano_canvas))
        self.piano_canvas.bind("<Shift-Button-4>", self._on_timeline_shift_wheel_linux)
        self.piano_canvas.bind("<Shift-Button-5>", self._on_timeline_shift_wheel_linux)
        self.piano_canvas.bind("<ButtonPress-2>", self._on_pan_start)
        self.piano_canvas.bind("<B2-Motion>", lambda e: self._on_pan_drag(e, self.piano_canvas))
        self.piano_canvas.bind("<ButtonPress-3>", self._on_pan_start)
        self.piano_canvas.bind("<B3-Motion>", lambda e: self._on_pan_drag(e, self.piano_canvas))
        self.piano_canvas.bind("<Configure>", lambda _e: self._redraw_piano_roll())

        # Command Table
        cols = ("tick", "seq", "team", "units", "kind", "target", "flags")
        tree_frm = ttk.Frame(tab)
        tree_frm.pack(fill="both", expand=True)
        self.cmd_tree = ttk.Treeview(tree_frm, columns=cols, show="headings", selectmode="extended")
        widths = {"tick": 70, "seq": 45, "team": 50, "units": 220, "kind": 160, "target": 260, "flags": 90}
        headers = {
            "tick": "Tick",
            "seq": "Seq",
            "team": "Team",
            "units": "Units / Tags",
            "kind": "Command",
            "target": "Target / Coords",
            "flags": "Flags",
        }
        for c in cols:
            self.cmd_tree.heading(c, text=headers[c])
            self.cmd_tree.column(c, width=widths[c], anchor="w")
        sb = ttk.Scrollbar(tree_frm, orient="vertical", command=self.cmd_tree.yview)
        self.cmd_tree.configure(yscrollcommand=sb.set)
        self.cmd_tree.pack(side="left", fill="both", expand=True)
        sb.pack(side="right", fill="y")
        self.cmd_tree.bind("<Double-1>", lambda _e: self._edit_selected_command())
        self.cmd_tree.bind("<<TreeviewSelect>>", lambda _e: self._redraw_piano_roll())

    def _timeline_max_tick(self) -> int:
        cur = int(self.latest_state.get("tick", 0))
        mv_total = int((self.latest_state.get("movie") or {}).get("totalTicks", 0))
        gz_max = max(self._last_gz_ticks) if self._last_gz_ticks else 0
        cmd_max = max((int(c.get("tick", 0)) for c in self.movie_commands), default=0)
        return max(100, cur, mv_total, gz_max, cmd_max)

    def _view_bounds(self) -> tuple[float, float]:
        max_tick = float(self._timeline_max_tick())
        if self._view_auto_fit:
            self._view_start = 0.0
            self._view_end = max_tick
            return 0.0, max_tick
        span = max(10.0, min(max_tick, self._view_end - self._view_start))
        start = max(0.0, min(self._view_start, max(0.0, max_tick - span)))
        end = min(max_tick, start + span)
        if end <= start:
            end = start + 10.0
        self._view_start = start
        self._view_end = end
        return start, end

    def _tick_to_x(self, tick: float, width: int) -> float:
        start, end = self._view_bounds()
        span_px = max(1.0, float(width - self._PAD_LEFT - self._PAD_RIGHT))
        return self._PAD_LEFT + ((tick - start) / max(1.0, end - start)) * span_px

    def _x_to_tick(self, x: float, width: int) -> int:
        start, end = self._view_bounds()
        span_px = max(1.0, float(width - self._PAD_LEFT - self._PAD_RIGHT))
        frac = min(1.0, max(0.0, (x - self._PAD_LEFT) / span_px))
        return max(0, int(round(start + frac * (end - start))))

    @staticmethod
    def _nice_tick_step(visible_ticks: float, target_labels: int = 10) -> int:
        raw = max(1.0, visible_ticks / max(1, target_labels))
        for step in (1, 2, 5, 10, 20, 25, 50, 100, 200, 250, 500, 1000, 2000, 5000, 10000):
            if step >= raw:
                return step
        return 10000

    def _update_scrollbar_and_view_label(self) -> None:
        max_tick = float(self._timeline_max_tick())
        start, end = self._view_bounds()
        lo = start / max(1.0, max_tick)
        hi = end / max(1.0, max_tick)
        try:
            self.timeline_scroll.set(lo, hi)
        except tk.TclError:
            pass
        hover_str = f" | Hover: T{self._hover_tick}" if self._hover_tick is not None else ""
        cmd_str = f" [{self._hover_cmd_text}]" if self._hover_cmd_text else ""
        self.var_view_info.set(f"View: T{int(round(start))}..T{int(round(end))}{hover_str}{cmd_str}")

    def _redraw_timelines(self) -> None:
        self._update_scrollbar_and_view_label()
        self._redraw_greenzone_canvas()
        self._redraw_piano_roll()

    def _zoom_timeline(self, factor: float, anchor_tick: float | None = None) -> None:
        max_tick = float(self._timeline_max_tick())
        start, end = self._view_bounds()
        cur_span = max(10.0, end - start)
        new_span = cur_span * factor
        if new_span >= max_tick * 0.99:
            self._fit_timeline()
            return
        new_span = max(10.0, min(max_tick, new_span))
        if anchor_tick is None:
            anchor_tick = float(self.latest_state.get("tick", 0))
            if anchor_tick < start or anchor_tick > end:
                anchor_tick = (start + end) * 0.5
        rel = (anchor_tick - start) / cur_span
        new_start = max(0.0, min(max_tick - new_span, anchor_tick - rel * new_span))
        self._view_auto_fit = False
        self._view_start = new_start
        self._view_end = new_start + new_span
        self._redraw_timelines()

    def _pan_timeline(self, delta_ticks: float) -> None:
        if self._view_auto_fit:
            return
        max_tick = float(self._timeline_max_tick())
        start, end = self._view_bounds()
        span = end - start
        new_start = max(0.0, min(max(0.0, max_tick - span), start + delta_ticks))
        self._view_start = new_start
        self._view_end = new_start + span
        self._redraw_timelines()

    def _fit_timeline(self) -> None:
        self._view_auto_fit = True
        self._redraw_timelines()

    def _center_on_playhead(self) -> None:
        if self._view_auto_fit:
            self._zoom_timeline(0.25, anchor_tick=float(self.latest_state.get("tick", 0)))
            return
        max_tick = float(self._timeline_max_tick())
        start, end = self._view_bounds()
        span = end - start
        cur = float(self.latest_state.get("tick", 0))
        new_start = max(0.0, min(max(0.0, max_tick - span), cur - span * 0.5))
        self._view_start = new_start
        self._view_end = new_start + span
        self._redraw_timelines()

    def _on_timeline_scroll(self, *args: Any) -> None:
        if self._view_auto_fit or not args:
            return
        max_tick = float(self._timeline_max_tick())
        start, end = self._view_bounds()
        span = end - start
        cmd = args[0]
        if cmd == "moveto" and len(args) >= 2:
            frac = float(args[1])
            new_start = max(0.0, min(max(0.0, max_tick - span), frac * max_tick))
            self._view_start = new_start
            self._view_end = new_start + span
            self._redraw_timelines()
        elif cmd == "scroll" and len(args) >= 3:
            amount = float(args[1])
            units = args[2]
            step = span * (0.15 if units == "units" else 0.75)
            self._pan_timeline(amount * step)

    def _on_timeline_wheel(self, event: tk.Event[Any], canvas: tk.Canvas) -> None:
        w = max(10, canvas.winfo_width())
        anchor = float(self._x_to_tick(event.x, w))
        factor = 0.7 if event.delta > 0 else (1.0 / 0.7)
        self._zoom_timeline(factor, anchor_tick=anchor)

    def _on_timeline_shift_wheel(self, event: tk.Event[Any]) -> None:
        start, end = self._view_bounds()
        delta = (end - start) * 0.15 * (-1.0 if event.delta > 0 else 1.0)
        self._pan_timeline(delta)

    def _on_timeline_wheel_linux(self, event: tk.Event[Any], canvas: tk.Canvas) -> None:
        w = max(10, canvas.winfo_width())
        anchor = float(self._x_to_tick(event.x, w))
        factor = 0.7 if int(getattr(event, "num", 5)) == 4 else (1.0 / 0.7)
        self._zoom_timeline(factor, anchor_tick=anchor)

    def _on_timeline_shift_wheel_linux(self, event: tk.Event[Any]) -> None:
        start, end = self._view_bounds()
        direction = -1.0 if int(getattr(event, "num", 5)) == 4 else 1.0
        self._pan_timeline((end - start) * 0.15 * direction)

    def _on_pan_start(self, event: tk.Event[Any]) -> None:
        self._pan_drag_last_x = int(event.x)

    def _on_pan_drag(self, event: tk.Event[Any], canvas: tk.Canvas) -> None:
        if self._pan_drag_last_x is None:
            self._pan_drag_last_x = int(event.x)
            return
        dx = int(event.x) - self._pan_drag_last_x
        self._pan_drag_last_x = int(event.x)
        if dx == 0 or self._view_auto_fit:
            return
        w = max(10, canvas.winfo_width())
        span_px = max(1.0, float(w - self._PAD_LEFT - self._PAD_RIGHT))
        start, end = self._view_bounds()
        self._pan_timeline(-(dx / span_px) * (end - start))

    def _hit_test_piano_command(self, x: float, y: float, pad_px: float = 4.0) -> tuple[int, int] | None:
        """Returns (cmd_index, cmd_tick) if (x, y) hits a command marker on piano_canvas."""
        best: tuple[float, int, int] | None = None
        for x0, y0, x1, y1, cmd_idx, cmd_tick in self._piano_hitboxes:
            if (x0 - pad_px) <= x <= (x1 + pad_px) and (y0 - pad_px) <= y <= (y1 + pad_px):
                cx = (x0 + x1) * 0.5
                cy = (y0 + y1) * 0.5
                dist = abs(x - cx) + abs(y - cy) * 0.5
                if best is None or dist < best[0]:
                    best = (dist, cmd_idx, cmd_tick)
        return (best[1], best[2]) if best is not None else None

    def _on_timeline_motion(self, event: tk.Event[Any], canvas: tk.Canvas, is_piano: bool) -> None:
        w = max(10, canvas.winfo_width())
        self._hover_tick = self._x_to_tick(event.x, w)
        self._hover_cmd_text = ""
        if is_piano:
            hit = self._hit_test_piano_command(event.x, event.y)
            if hit is not None:
                cmd_idx, cmd_tick = hit
                if 0 <= cmd_idx < len(self.movie_commands):
                    kind, target, _ = summarize_command(self.movie_commands[cmd_idx])
                    self._hover_cmd_text = f"T{cmd_tick} {kind} {target}".strip()
                    canvas.configure(cursor="hand2")
            else:
                canvas.configure(cursor="crosshair")
        else:
            canvas.configure(cursor="crosshair")
        self._redraw_timelines()

    def _on_timeline_leave(self) -> None:
        self._hover_tick = None
        self._hover_cmd_text = ""
        self._redraw_timelines()

    def _redraw_greenzone_canvas(self) -> None:
        c = self.gz_canvas
        w = max(10, c.winfo_width())
        h = max(10, c.winfo_height())
        c.delete("all")
        start, end = self._view_bounds()
        c.create_text(4, h * 0.5, anchor="w", text="GZ", fill="#88c0d0", font=("Consolas", 8, "bold"))

        step = self._nice_tick_step(end - start, target_labels=10)
        t_cur = int(start // step) * step
        while t_cur <= end:
            if t_cur >= start:
                gx = self._tick_to_x(float(t_cur), w)
                c.create_line(gx, 0, gx, h, fill="#1f2530")
            t_cur += step
        c.create_line(self._PAD_LEFT, h - 8, w - self._PAD_RIGHT, h - 8, fill="#3b4252")

        for gt in self._last_gz_ticks:
            if start <= gt <= end:
                x = self._tick_to_x(float(gt), w)
                c.create_rectangle(x - 2, 6, x + 2, h - 10, fill="#a3be8c", outline="")

        seen_cmd_ticks = {int(cmd.get("tick", 0)) for cmd in self.movie_commands}
        for ct in seen_cmd_ticks:
            if start <= ct <= end:
                x = self._tick_to_x(float(ct), w)
                c.create_oval(x - 2, h - 12, x + 2, h - 6, fill="#ebcb8b", outline="")

        if self._hover_tick is not None and start <= self._hover_tick <= end:
            hx = self._tick_to_x(float(self._hover_tick), w)
            c.create_line(hx, 0, hx, h, fill="#4c566a", dash=(2, 2))
            c.create_text(
                min(w - 40, hx + 3), 2, anchor="nw", text=f"T{self._hover_tick}", fill="#d8dee9", font=("Consolas", 8)
            )

        seeking = self.latest_state.get("seeking") or {}
        if seeking.get("active"):
            st_tick = int(seeking.get("targetTick", 0))
            if start <= st_tick <= end:
                sx = self._tick_to_x(float(st_tick), w)
                c.create_line(sx, 2, sx, h - 2, fill="#d08770", width=2, dash=(3, 2))

        cur_tick = int(self.latest_state.get("tick", 0))
        if start <= cur_tick <= end:
            cx = self._tick_to_x(float(cur_tick), w)
            c.create_line(cx, 2, cx, h - 2, fill="#88c0d0", width=2)

    def _on_gz_canvas_click(self, event: tk.Event[Any]) -> None:
        w = max(10, self.gz_canvas.winfo_width())
        clicked_tick = self._x_to_tick(event.x, w)
        self.var_seek_tick.set(str(clicked_tick))
        if self.latest_state.get("inMatch"):
            self._rpc_async("seek.toTick", {"tick": clicked_tick})

    def _focus_seek_entry(self) -> None:
        self.ent_seek.focus_set()
        self.ent_seek.selection_range(0, "end")

    def _nudge_seek(self, delta: int) -> None:
        try:
            cur = int(self.var_seek_tick.get().strip())
        except ValueError:
            cur = int(self.latest_state.get("tick", 0))
        target = max(0, cur + delta)
        self.var_seek_tick.set(str(target))
        if self.latest_state.get("inMatch"):
            self._rpc_async("seek.toTick", {"tick": target})

    def _seek_to_entry_tick(self) -> None:
        try:
            target = max(0, int(self.var_seek_tick.get().strip()))
        except ValueError:
            messagebox.showerror("Invalid Tick", "Seek target must be a non-negative integer.")
            return
        self._rpc_async("seek.toTick", {"tick": target})

    def _seek_to_selected_command(self) -> None:
        idx = self._selected_command_index()
        if idx is None or idx >= len(self.movie_commands):
            return
        target = int(self.movie_commands[idx].get("tick", 0))
        self.var_seek_tick.set(str(target))
        self._rpc_async("seek.toTick", {"tick": target})

    def _select_command_in_table(self, cmd_idx: int) -> None:
        iid = str(cmd_idx)
        if self.cmd_tree.exists(iid):
            self.cmd_tree.selection_set(iid)
            self.cmd_tree.focus(iid)
            self.cmd_tree.see(iid)

    def _on_piano_canvas_click(self, event: tk.Event[Any]) -> None:
        hit = self._hit_test_piano_command(event.x, event.y)
        if hit is not None:
            cmd_idx, cmd_tick = hit
            self._select_command_in_table(cmd_idx)
            self.var_seek_tick.set(str(cmd_tick))
            if self.latest_state.get("inMatch"):
                self._rpc_async("seek.toTick", {"tick": cmd_tick})
            self._redraw_piano_roll()
            return
        w = max(10, self.piano_canvas.winfo_width())
        clicked_tick = self._x_to_tick(event.x, w)
        self.var_seek_tick.set(str(clicked_tick))
        if self.latest_state.get("inMatch"):
            self._rpc_async("seek.toTick", {"tick": clicked_tick})

    def _on_piano_canvas_double_click(self, event: tk.Event[Any]) -> None:
        hit = self._hit_test_piano_command(event.x, event.y)
        if hit is not None:
            cmd_idx, _ = hit
            self._select_command_in_table(cmd_idx)
            self._edit_selected_command()

    @staticmethod
    def _classify_piano_lane(kind: str) -> str:
        if kind.startswith(("move", "patrol")):
            return "move"
        if kind.startswith("attack"):
            return "attack"
        if kind.startswith(("build", "repair", "reclaim")):
            return "build"
        if kind.startswith("action"):
            return "action"
        return "other"

    def _redraw_piano_roll(self) -> None:
        c = self.piano_canvas
        w = max(10, c.winfo_width())
        h = max(10, c.winfo_height())
        c.delete("all")
        self._piano_hitboxes = []
        start, end = self._view_bounds()
        ruler_h = 18

        c.create_rectangle(0, 0, w, ruler_h, fill="#1b2029", outline="")
        c.create_line(0, ruler_h, w, ruler_h, fill="#3b4252")
        step = self._nice_tick_step(end - start, target_labels=12)
        t_cur = int(start // step) * step
        while t_cur <= end:
            if t_cur >= start:
                gx = self._tick_to_x(float(t_cur), w)
                c.create_line(gx, ruler_h, gx, h, fill="#1f2530")
                c.create_line(gx, ruler_h - 4, gx, ruler_h, fill="#6c7689")
                c.create_text(gx + 2, 2, anchor="nw", text=f"{t_cur}", fill="#81a1c1", font=("Consolas", 8))
            t_cur += step

        lanes = ["move", "attack", "build", "action", "other"]
        lane_colors = {
            "move": "#88c0d0",
            "attack": "#bf616a",
            "build": "#a3be8c",
            "action": "#b48ead",
            "other": "#ebcb8b",
        }
        lane_h = max(12.0, (h - ruler_h - 2) / float(len(lanes)))
        for idx, lane in enumerate(lanes):
            y0 = ruler_h + idx * lane_h
            c.create_line(self._PAD_LEFT, y0, w - self._PAD_RIGHT, y0, fill="#252a34")
            c.create_text(4, y0 + 2, anchor="nw", text=lane, fill="#8892a6", font=("Consolas", 8))

        selected_idx = self._selected_command_index()
        px_per_tick = max(1.0, float(w - self._PAD_LEFT - self._PAD_RIGHT) / max(1.0, end - start))
        half_w = max(3.5, min(10.0, px_per_tick * 0.45))

        for cmd_idx, cmd in enumerate(self.movie_commands):
            t = int(cmd.get("tick", 0))
            if t < start - 1 or t > end + 1:
                continue
            kind, _, _ = summarize_command(cmd)
            lane = self._classify_piano_lane(kind)
            l_idx = lanes.index(lane)
            x = self._tick_to_x(float(t), w)
            y0 = ruler_h + l_idx * lane_h + 2
            y1 = ruler_h + (l_idx + 1) * lane_h - 2
            x0, x1 = x - half_w, x + half_w
            is_sel = selected_idx == cmd_idx
            c.create_rectangle(
                x0,
                y0,
                x1,
                y1,
                fill=lane_colors[lane],
                outline="#eceff4" if is_sel else "#141820",
                width=2 if is_sel else 1,
            )
            self._piano_hitboxes.append((x0, y0, x1, y1, cmd_idx, t))

        if self._hover_tick is not None and start <= self._hover_tick <= end:
            hx = self._tick_to_x(float(self._hover_tick), w)
            c.create_line(hx, ruler_h, hx, h, fill="#4c566a", dash=(2, 2))

        seeking = self.latest_state.get("seeking") or {}
        if seeking.get("active"):
            st_tick = int(seeking.get("targetTick", 0))
            if start <= st_tick <= end:
                sx = self._tick_to_x(float(st_tick), w)
                c.create_line(sx, ruler_h, sx, h, fill="#d08770", width=2, dash=(3, 2))

        cur_tick = int(self.latest_state.get("tick", 0))
        if start <= cur_tick <= end:
            cx = self._tick_to_x(float(cur_tick), w)
            c.create_line(cx, ruler_h, cx, h, fill="#eceff4", width=1, dash=(3, 2))

    # ------------------------------------------------------------------
    # Command Table, Undo/Redo & Movie Editing Actions
    # ------------------------------------------------------------------

    def _refresh_command_table(self) -> None:
        self.cmd_tree.delete(*self.cmd_tree.get_children())
        flt = self.var_cmd_filter.get().strip().lower()
        for idx, cmd in enumerate(self.movie_commands):
            tick = int(cmd.get("tick", 0))
            seq = int(cmd.get("seq", 0))
            team = int(cmd.get("team", 0))
            tags = cmd.get("unitTags") or []
            uids = cmd.get("units") or []
            unit_str = format_command_units(uids, tags)
            kind, target, flags = summarize_command(cmd)
            row_text = f"{tick} {unit_str} {kind} {target} {flags}".lower()
            if flt and flt not in row_text:
                continue
            self.cmd_tree.insert("", "end", iid=str(idx), values=(tick, seq, team, unit_str, kind, target, flags))
        self._redraw_piano_roll()
        self._redraw_greenzone_canvas()

    def _selected_command_index(self) -> int | None:
        sel = self.cmd_tree.selection()
        if not sel:
            return None
        try:
            return int(sel[0])
        except ValueError:
            return None

    def _push_undo(self, label: str, before_commands: list[dict[str, Any]] | None = None) -> None:
        if before_commands is None:
            self._opt_pre_search_commands = None
        snap = self.movie_commands if before_commands is None else before_commands
        hdr = copy.deepcopy(self.movie_header) if self.movie_header is not None else None
        cps = dict(self.movie_checkpoints) if hasattr(self, "movie_checkpoints") else None
        units = copy.deepcopy(list(self.movie_units)) if hasattr(self, "movie_units") else None
        self.undo_stack.push(label, snap, before_header=hdr, before_checkpoints=cps, before_units=units)
        self._update_undo_redo_buttons()

    def _update_undo_redo_buttons(self) -> None:
        if not hasattr(self, "btn_undo") or not hasattr(self, "btn_redo"):
            return
        if self.undo_stack.can_undo:
            self.btn_undo.configure(state="normal", text=f"Undo ({self.undo_stack.undo_count})")
        else:
            self.btn_undo.configure(state="disabled", text="Undo")
        if self.undo_stack.can_redo:
            self.btn_redo.configure(state="normal", text=f"Redo ({self.undo_stack.redo_count})")
        else:
            self.btn_redo.configure(state="disabled", text="Redo")

    def _is_text_input_focused(self) -> bool:
        try:
            w = self.root.focus_get()
        except (tk.TclError, KeyError):
            return False
        if w is None:
            return False
        return w.winfo_class() in ("Text", "Entry", "TEntry", "Spinbox", "TSpinbox", "TCombobox")

    def _on_ctrl_z(self, _event: Any = None) -> str | None:
        if self._is_text_input_focused():
            return None
        self._undo_timeline()
        return "break"

    def _on_ctrl_y(self, _event: Any = None) -> str | None:
        if self._is_text_input_focused():
            return None
        self._redo_timeline()
        return "break"

    def _on_ctrl_d(self, _event: Any = None) -> str | None:
        if self._is_text_input_focused():
            return None
        self._duplicate_selected_command()
        return "break"

    def _undo_timeline(self) -> None:
        cur_cps = dict(self.movie_checkpoints) if hasattr(self, "movie_checkpoints") else None
        cur_units = copy.deepcopy(list(self.movie_units)) if hasattr(self, "movie_units") else None
        entry = self.undo_stack.undo(
            self.movie_commands,
            current_header=self.movie_header,
            current_checkpoints=cur_cps,
            current_units=cur_units,
        )
        if entry is None:
            self._set_local_toast("Nothing to undo.", hold_seconds=2.5)
            return
        self._apply_history_snapshot("Undo", entry)

    def _redo_timeline(self) -> None:
        cur_cps = dict(self.movie_checkpoints) if hasattr(self, "movie_checkpoints") else None
        cur_units = copy.deepcopy(list(self.movie_units)) if hasattr(self, "movie_units") else None
        entry = self.undo_stack.redo(
            self.movie_commands,
            current_header=self.movie_header,
            current_checkpoints=cur_cps,
            current_units=cur_units,
        )
        if entry is None:
            self._set_local_toast("Nothing to redo.", hold_seconds=2.5)
            return
        self._apply_history_snapshot("Redo", entry)

    @staticmethod
    def _extract_header_seed_and_diff(hdr: dict[str, Any] | None) -> tuple[int | None, int | None]:
        init_seed: int | None = None
        ai_diff: int | None = None
        if isinstance(hdr, dict):
            if hdr.get("initialSeed") is not None:
                try:
                    init_seed = int(hdr["initialSeed"])
                except (ValueError, TypeError):
                    pass
            if hdr.get("aiDifficulty") is not None:
                try:
                    ai_diff = int(hdr["aiDifficulty"])
                except (ValueError, TypeError):
                    pass
        return init_seed, ai_diff

    def _apply_offline_history_snapshot(
        self,
        cmds: list[dict[str, Any]],
        hdr: dict[str, Any] | None,
        cps: dict[str, str] | None,
        units: list[dict[str, Any]] | None,
    ) -> None:
        if self.offline_movie is not None:
            self.offline_movie.commands = copy.deepcopy(cmds)
            if hdr is not None:
                self.offline_movie.header = copy.deepcopy(hdr)
            if units is not None:
                self.offline_movie.units = copy.deepcopy(units)
            if cps is not None:
                self.offline_movie.checkpoints = checkpoints_dict_to_list(cps)
            self.offline_movie.sort_and_normalize_commands()
            self.movie_header = self.offline_movie.header
            self.movie_units = copy.deepcopy(list(self.offline_movie.units))
            self.movie_commands = list(self.offline_movie.commands)
            self.movie_checkpoints = checkpoints_list_to_dict(self.offline_movie.checkpoints)
            return
        self.movie_commands = copy.deepcopy(cmds)
        if hdr is not None:
            self.movie_header = copy.deepcopy(hdr)
        if units is not None:
            self.movie_units = copy.deepcopy(units)
        if cps is not None:
            self.movie_checkpoints = dict(cps)

    def _apply_history_snapshot(self, action: str, entry: UndoEntry) -> None:
        self._update_undo_redo_buttons()
        cmds = list(entry.commands)
        hdr = copy.deepcopy(entry.header) if entry.header is not None else None
        cps = dict(entry.checkpoints) if entry.checkpoints is not None else None
        units = copy.deepcopy(entry.units) if entry.units is not None else None
        init_seed, ai_diff = self._extract_header_seed_and_diff(hdr)

        cli = self.client
        if cli is not None and cli.connected:
            auto_resync = bool(self.var_auto_resync.get())

            def worker() -> None:
                try:
                    try:
                        res = cli.replace_all_commands(
                            cmds,
                            increment_rerecord=False,
                            auto_resync=auto_resync,
                            initial_seed=init_seed,
                            ai_difficulty=ai_diff,
                            checkpoints=cps,
                            units=units,
                        )
                    except TypeError:
                        res = cli.replace_all_commands(
                            cmds,
                            increment_rerecord=False,
                            auto_resync=auto_resync,
                            initial_seed=init_seed,
                            ai_difficulty=ai_diff,
                            checkpoints=cps,
                        )
                    mv = cli.get_movie()
                    self._ui_queue.put(("movie", mv))
                    self._ui_queue.put(("undo_applied", (action, entry.label, res)))
                except Exception as exc:
                    _LOG.warning("timeline.%s failed: %s", action.lower(), exc, exc_info=True)
                    self._ui_queue.put(("rpc_err", (f"timeline.{action.lower()}", str(exc))))

            self._submit_rpc(worker, label=f"timeline.{action.lower()}")
        else:
            self._apply_offline_history_snapshot(cmds, hdr, cps, units)
            self._refresh_command_table()
            self._set_local_toast(f"{action}: {entry.label}")

    def _add_command_dialog(self) -> None:
        dlg = CommandEditorDialog(
            self.root,
            "Add Command",
            default_tick=int(self.latest_state.get("tick", 0)),
            default_team=int(self.latest_state.get("playerTeamId", 0)),
        )
        if dlg.result is None:
            return
        self._push_undo(f"Add Cmd @T{dlg.result.get('tick', 0)}")
        if self.client is not None and self.client.connected:
            self._rpc_async(
                "movie.addCommand",
                {"command": dlg.result, "autoResync": bool(self.var_auto_resync.get())},
                refresh_movie=True,
            )
        elif self.offline_movie is not None:
            self.offline_movie.commands.append(dlg.result)
            self.offline_movie.sort_and_normalize_commands()
            self.movie_commands = list(self.offline_movie.commands)
            self._refresh_command_table()

    def _edit_selected_command(self) -> None:
        idx = self._selected_command_index()
        if idx is None or idx >= len(self.movie_commands):
            return
        old = self.movie_commands[idx]
        dlg = CommandEditorDialog(self.root, f"Edit Command @T{old.get('tick', 0)}", initial=old)
        if dlg.result is None:
            return
        self._push_undo(f"Edit Cmd @T{old.get('tick', 0)}")
        if self.client is not None and self.client.connected:
            self._rpc_async(
                "movie.updateCommand",
                {
                    "tick": int(old.get("tick", 0)),
                    "seq": int(old.get("seq", 0)),
                    "command": dlg.result,
                    "autoResync": bool(self.var_auto_resync.get()),
                },
                refresh_movie=True,
            )
        elif self.offline_movie is not None:
            self.offline_movie.commands[idx] = dlg.result
            self.offline_movie.sort_and_normalize_commands()
            self.movie_commands = list(self.offline_movie.commands)
            self._refresh_command_table()

    def _duplicate_selected_command(self) -> None:
        idx = self._selected_command_index()
        if idx is None or idx >= len(self.movie_commands):
            return
        src = copy.deepcopy(self.movie_commands[idx])
        src.pop("seq", None)
        dlg = CommandEditorDialog(self.root, f"Copy Command @T{src.get('tick', 0)}", initial=src)
        if dlg.result is None:
            return
        self._push_undo(f"Copy Cmd @T{dlg.result.get('tick', 0)}")
        if self.client is not None and self.client.connected:
            self._rpc_async(
                "movie.addCommand",
                {"command": dlg.result, "autoResync": bool(self.var_auto_resync.get())},
                refresh_movie=True,
            )
        elif self.offline_movie is not None:
            self.offline_movie.commands.append(dlg.result)
            self.offline_movie.sort_and_normalize_commands()
            self.movie_commands = list(self.offline_movie.commands)
            self._refresh_command_table()

    def _delete_selected_command(self) -> None:
        idx = self._selected_command_index()
        if idx is None or idx >= len(self.movie_commands):
            return
        old = self.movie_commands[idx]
        self._push_undo(f"Delete Cmd @T{old.get('tick', 0)}")
        if self.client is not None and self.client.connected:
            self._rpc_async(
                "movie.deleteCommand",
                {
                    "tick": int(old.get("tick", 0)),
                    "seq": int(old.get("seq", 0)),
                    "autoResync": bool(self.var_auto_resync.get()),
                },
                refresh_movie=True,
            )
        elif self.offline_movie is not None:
            self.offline_movie.commands.pop(idx)
            self.offline_movie.sort_and_normalize_commands()
            self.movie_commands = list(self.offline_movie.commands)
            self._refresh_command_table()

    def _shift_commands_dialog(self) -> None:
        from_tick = simpledialog.askinteger(
            "Shift Commands", "Start tick (inclusive):", initialvalue=0, minvalue=0, parent=self.root
        )
        if from_tick is None:
            return
        delta = simpledialog.askinteger(
            "Shift Commands", "Delta ticks (+forward / -backward):", initialvalue=1, parent=self.root
        )
        if delta is None or delta == 0:
            return
        self._push_undo(f"Shift Ticks ({delta:+d} from T{from_tick})")
        if self.client is not None and self.client.connected:
            self._rpc_async(
                "movie.shiftCommands",
                {
                    "fromTick": from_tick,
                    "toTick": -1,
                    "deltaTicks": delta,
                    "autoResync": bool(self.var_auto_resync.get()),
                },
                refresh_movie=True,
            )
        elif self.offline_movie is not None:
            self.offline_movie.shift_commands(from_tick, -1, delta)
            self.movie_commands = list(self.offline_movie.commands)
            self._refresh_command_table()

    def _load_movie_dialog(self) -> None:
        init_dir = self.user_prefs.last_movie_dir if hasattr(self, "user_prefs") else ""
        path = filedialog.askopenfilename(
            title="Load .rwtas Movie",
            initialdir=init_dir if (init_dir and Path(init_dir).is_dir()) else None,
            filetypes=[("RW-TAS Movie", "*.rwtas"), ("All Files", "*.*")],
        )
        if not path:
            return
        self._load_movie_from_path(path)

    def _load_movie_from_path(self, path: str) -> None:
        if not path:
            return
        if self.client is not None and self.client.connected:
            self._rpc_async("movie.load", {"path": path}, refresh_movie=True)
            self._record_recent_movie(path)
        else:
            try:
                self.offline_movie = load_rwtas_file(path)
                self.movie_header = self.offline_movie.header
                self.movie_units = copy.deepcopy(list(self.offline_movie.units))
                self.movie_commands = list(self.offline_movie.commands)
                self.movie_checkpoints = checkpoints_list_to_dict(self.offline_movie.checkpoints)
                self._refresh_command_table()
                self._refresh_branches()
                self._record_recent_movie(path)
                self._set_local_toast(f"Loaded offline: {Path(path).name}")
            except Exception as exc:
                messagebox.showerror("Load Failed", str(exc))

    def _import_replay_dialog(self) -> None:
        cli = self.client
        if cli is None or not cli.connected:
            messagebox.showinfo(
                "Agent Connection Required",
                "Importing a binary vanilla .replay file requires a connected RW-TAS agent "
                "(click 'Launch RW' or 'Connect' first — works from both Main Menu and in-match).\n\n"
                "You can also convert from the command line using:\n"
                "  scripts/import-replay.ps1 -Replay <file.replay> -Spawn",
                parent=self.root,
            )
            return
        if self.latest_state.get("multiplayerLocked"):
            messagebox.showwarning(
                "Multiplayer Lock Active",
                "Replay import is disabled while in multiplayer or network lobbies.",
                parent=self.root,
            )
            return
        init_dir = self.user_prefs.last_movie_dir if hasattr(self, "user_prefs") else ""
        dlg = ImportReplayDialog(
            self.root,
            initial_dir=init_dir,
            in_match=bool(self.latest_state.get("inMatch", False)),
        )
        if dlg.result is None:
            return
        req = dlg.result
        pre_cmds = copy.deepcopy(self.movie_commands)
        pre_hdr = copy.deepcopy(self.movie_header)
        pre_cps = dict(self.movie_checkpoints)
        self._set_local_toast(f"Importing {Path(str(req['path'])).name}...", hold_seconds=10.0)

        def worker() -> None:
            try:
                res = cli.import_replay(
                    str(req["path"]),
                    output_path=req.get("outputPath"),
                    player_team=req.get("playerTeam"),
                    include_all_teams=bool(req.get("includeAllTeams", False)),
                    load_into_agent=bool(req.get("loadIntoAgent", True)),
                    run_lint=bool(req.get("runLint", False)),
                    include_movie=True,
                )
                self._ui_queue.put(("replay_imported", (res, pre_cmds, pre_hdr, pre_cps)))
            except Exception as exc:
                _LOG.warning("replay.import failed: %s", exc, exc_info=True)
                self._ui_queue.put(("rpc_err", ("replay.import", str(exc))))

        self._submit_rpc(worker, label="replay.import")

    def _save_movie_dialog(self) -> None:
        init_dir = self.user_prefs.last_movie_dir if hasattr(self, "user_prefs") else ""
        path = filedialog.asksaveasfilename(
            title="Save .rwtas Movie",
            initialdir=init_dir if (init_dir and Path(init_dir).is_dir()) else None,
            defaultextension=".rwtas",
            filetypes=[("RW-TAS Movie", "*.rwtas"), ("All Files", "*.*")],
        )
        if not path:
            return
        if self.client is not None and self.client.connected:
            self._rpc_async("movie.save", {"path": path})
            self._record_recent_movie(path)
        elif self.offline_movie is not None:
            try:
                save_rwtas_file(path, self.offline_movie)
                self._record_recent_movie(path)
                self.var_toast.set(f"Saved offline: {Path(path).name}")
            except Exception as exc:
                messagebox.showerror("Save Failed", str(exc))
