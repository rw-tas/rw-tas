"""Interactive 2D Tactical Minimap & Draggable Waypoint Editor mixin (v1.2 #4)."""

from __future__ import annotations

import copy
import math
import queue
import tkinter as tk
from collections.abc import Callable
from tkinter import ttk
from typing import TYPE_CHECKING, Any

from ..preferences import UserPreferences, normalize_ring_scope, normalize_trail_scope
from ..rwtas_client import RwTasClient
from ..rwtas_format import RwtasMovie, summarize_command
from ..script_ide import TasScriptIdeFrame

RING_SCOPE_TO_LABEL: dict[str, str] = {
    "selected": "Selected Units",
    "enemies": "Enemy Threats",
    "all_combat": "All Combat",
}
RING_LABEL_TO_SCOPE: dict[str, str] = {v: k for k, v in RING_SCOPE_TO_LABEL.items()}

TRAIL_SCOPE_TO_LABEL: dict[str, str] = {
    "selected": "Selected",
    "player": "Player",
    "all": "All",
}
TRAIL_LABEL_TO_SCOPE: dict[str, str] = {v: k for k, v in TRAIL_SCOPE_TO_LABEL.items()}


def should_draw_minimap_ring(unit: dict[str, Any], scope: str, player_team: int) -> bool:
    """Returns True if a visible minimap unit matches the requested tactical ring scope."""
    norm = normalize_ring_scope(scope)
    if norm == "selected":
        return bool(unit.get("selected", False))
    team = int(unit.get("team", -1))
    is_enemy = bool(unit.get("isEnemy", team >= 0 and team != player_team))
    if norm == "enemies":
        return is_enemy
    # all_combat: combat units (attack or sight) excluding neutral/non-combat clutter
    if team < 0:
        return False
    can_attack = bool(unit.get("canAttack", float(unit.get("attackRange", 0.0) or 0.0) > 0.0))
    return can_attack or float(unit.get("attackRange", 0.0) or 0.0) > 0.0 or float(unit.get("sightRange", 0.0) or 0.0) > 0.0


def extract_command_target_unit(cmd: dict[str, Any]) -> int | None:
    """Returns target unit ID if a `.rwtas` command targets a live unit instead of world coordinates."""
    wp = cmd.get("wp")
    if isinstance(wp, dict):
        tu = wp.get("targetUnit")
        if tu is not None and int(tu) >= 0:
            return int(tu)
    atu = cmd.get("actionTarget")
    if atu is not None and int(atu) >= 0:
        return int(atu)
    return None


def extract_command_xy(cmd: dict[str, Any]) -> tuple[str, float, float] | None:
    """Returns `(field_kind, x, y)` if a `.rwtas` command targets spatial world `(x, y)` coordinates.

    Unit-targeted commands (`targetUnit` / `actionTarget` >= 0) carry RW's dummy `(1, 1)`/`(2, 2)`
    placeholder coordinates and intentionally return `None` so they are never drawn or dragged there.
    """
    if extract_command_target_unit(cmd) is not None:
        return None
    wp = cmd.get("wp")
    if isinstance(wp, dict) and "x" in wp and "y" in wp:
        return "wp", float(wp["x"]), float(wp["y"])
    if "rallyX" in cmd and "rallyY" in cmd:
        return "rally", float(cmd["rallyX"]), float(cmd["rallyY"])
    if "actionX" in cmd and "actionY" in cmd:
        return "action", float(cmd["actionX"]), float(cmd["actionY"])
    return None


def update_command_xy(cmd: dict[str, Any], new_x: float, new_y: float) -> dict[str, Any]:
    """Returns a deep-copied command with updated world `(x, y)` coordinates."""
    updated = copy.deepcopy(cmd)
    rx = round(float(new_x), 1)
    ry = round(float(new_y), 1)
    wp = updated.get("wp")
    if isinstance(wp, dict) and "x" in wp and "y" in wp:
        wp["x"] = rx
        wp["y"] = ry
    elif "rallyX" in updated and "rallyY" in updated:
        updated["rallyX"] = rx
        updated["rallyY"] = ry
    elif "actionX" in updated and "actionY" in updated:
        updated["actionX"] = rx
        updated["actionY"] = ry
    return updated


class MinimapMixin:
    """Provides a zoomable 2D tactical minimap with terrain passability, live units,
    draggable `.rwtas` waypoints, and click-to-insert `(x, y)` into the Script IDE.
    """

    root: tk.Tk
    notebook: ttk.Notebook
    _ui_queue: queue.Queue[tuple[str, Any]]
    client: RwTasClient | None
    latest_state: dict[str, Any]
    movie_commands: list[dict[str, Any]]
    offline_movie: RwtasMovie | None
    last_units: list[dict[str, Any]]
    last_map_data: dict[str, Any]
    last_trails_data: dict[str, Any]
    last_ai_data: dict[str, Any]
    script_ide: TasScriptIdeFrame
    var_auto_resync: tk.BooleanVar
    var_toast: tk.StringVar
    user_prefs: UserPreferences

    minimap_tab: ttk.Frame
    minimap_canvas: tk.Canvas
    var_mm_show_terrain: tk.BooleanVar
    var_mm_show_camera: tk.BooleanVar
    var_mm_show_all_cmds: tk.BooleanVar
    var_mm_hide_trees: tk.BooleanVar
    var_mm_show_neutral: tk.BooleanVar
    var_mm_player_only: tk.BooleanVar
    var_mm_insert_ide: tk.BooleanVar
    var_mm_attack_rings: tk.BooleanVar
    var_mm_sight_rings: tk.BooleanVar
    var_mm_ring_scope: tk.StringVar
    var_mm_show_trails: tk.BooleanVar
    var_mm_show_hotspots: tk.BooleanVar
    var_mm_trail_scope: tk.StringVar
    var_mm_show_resources: tk.BooleanVar
    var_mm_show_ai_targets: tk.BooleanVar
    var_mm_show_astar_paths: tk.BooleanVar
    var_mm_fog_info: tk.StringVar
    var_mm_status: tk.StringVar

    _mm_cached_map_path: str
    _mm_cached_map_intel: bool
    _mm_zoom: float
    _mm_pan_x: float
    _mm_pan_y: float
    _mm_pan_last: tuple[int, int] | None
    _mm_wp_hitboxes: list[tuple[float, float, int]]
    _mm_trail_hitboxes: list[tuple[float, float, str]]
    _mm_hover_tooltip: tuple[float, float, str] | None
    _mm_drag_cmd_idx: int | None
    _mm_drag_start_px: tuple[int, int] | None
    _mm_drag_world: tuple[float, float] | None
    _mm_hover_text: str

    if TYPE_CHECKING:

        def _submit_poll(
            self,
            key: str,
            fn: Callable[[], list[tuple[str, Any]] | None],
            *,
            force: bool = False,
            label: str = "",
        ) -> bool:
            return False

        def _rpc_async(self, method: str, params: dict[str, Any] | None = None, refresh_movie: bool = False) -> None:
            return None

        def _push_undo(self, label: str, before_commands: list[dict[str, Any]] | None = None) -> None:
            return None

        def _refresh_command_table(self) -> None:
            return None

        def _select_command_in_table(self, cmd_idx: int) -> None:
            return None

        def _selected_command_index(self) -> int | None:
            return None

        def _set_local_toast(self, message: str, hold_seconds: float = 4.0) -> None:
            return None

        def _save_current_preferences(self) -> None:
            return None

    def _init_minimap_state(self) -> None:
        self.last_map_data = {}
        self.last_trails_data = {}
        self.last_ai_data = {}
        self._mm_cached_map_path = ""
        self._mm_cached_map_intel = False
        prefs = self.user_prefs if hasattr(self, "user_prefs") else None
        self.var_mm_show_terrain = tk.BooleanVar(self.root, value=True)
        self.var_mm_show_camera = tk.BooleanVar(self.root, value=True)
        self.var_mm_show_all_cmds = tk.BooleanVar(self.root, value=True)
        hide_trees_default = bool(prefs.minimap_hide_trees) if prefs is not None else True
        self.var_mm_hide_trees = tk.BooleanVar(self.root, value=hide_trees_default)
        self.var_mm_show_neutral = tk.BooleanVar(self.root, value=True)
        self.var_mm_player_only = tk.BooleanVar(self.root, value=False)
        self.var_mm_insert_ide = tk.BooleanVar(self.root, value=False)
        self.var_mm_attack_rings = tk.BooleanVar(
            self.root, value=bool(prefs.minimap_attack_rings) if prefs is not None else False
        )
        self.var_mm_sight_rings = tk.BooleanVar(
            self.root, value=bool(prefs.minimap_sight_rings) if prefs is not None else False
        )
        init_ring_scope = normalize_ring_scope(prefs.minimap_ring_scope if prefs is not None else "selected")
        self.var_mm_ring_scope = tk.StringVar(self.root, value=RING_SCOPE_TO_LABEL[init_ring_scope])
        self.var_mm_show_trails = tk.BooleanVar(
            self.root, value=bool(prefs.minimap_show_trails) if prefs is not None else False
        )
        self.var_mm_show_hotspots = tk.BooleanVar(
            self.root, value=bool(prefs.minimap_show_hotspots) if prefs is not None else True
        )
        init_trail_scope = normalize_trail_scope(prefs.minimap_trail_scope if prefs is not None else "selected")
        self.var_mm_trail_scope = tk.StringVar(self.root, value=TRAIL_SCOPE_TO_LABEL[init_trail_scope])
        self.var_mm_show_resources = tk.BooleanVar(
            self.root, value=bool(prefs.minimap_show_resources) if prefs is not None else True
        )
        self.var_mm_show_ai_targets = tk.BooleanVar(
            self.root, value=bool(prefs.minimap_show_ai_targets) if prefs is not None else False
        )
        self.var_mm_show_astar_paths = tk.BooleanVar(
            self.root, value=bool(prefs.minimap_show_astar_paths) if prefs is not None else False
        )
        self.var_mm_fog_info = tk.StringVar(self.root, value="")
        self.var_mm_status = tk.StringVar(
            self.root, value="Minimap ready — connect to RW or load a .rwtas to inspect & drag waypoints."
        )
        self._mm_zoom = 1.0
        self._mm_pan_x = 0.0
        self._mm_pan_y = 0.0
        self._mm_pan_last = None
        self._mm_wp_hitboxes = []
        self._mm_trail_hitboxes = []
        self._mm_hover_tooltip = None
        self._mm_drag_cmd_idx = None
        self._mm_drag_start_px = None
        self._mm_drag_world = None
        self._mm_hover_text = ""

    def _build_minimap_tab(self) -> None:
        self.minimap_tab = ttk.Frame(self.notebook, padding=6)
        self.notebook.add(self.minimap_tab, text="Tactical Minimap")

        bar = ttk.Frame(self.minimap_tab)
        bar.pack(fill="x", pady=(0, 5))
        ttk.Button(
            bar,
            text="Refresh Map & Units",
            style="Accent.TButton",
            command=lambda: self._refresh_minimap_now(force_map=True),
        ).pack(side="left", padx=(0, 4))
        ttk.Button(bar, text="Fit Map", command=self._minimap_fit).pack(side="left", padx=2)
        ttk.Button(bar, text="Zoom +", width=7, command=lambda: self._minimap_zoom_by(1.35)).pack(side="left", padx=2)
        ttk.Button(bar, text="Zoom -", width=7, command=lambda: self._minimap_zoom_by(1.0 / 1.35)).pack(
            side="left", padx=(2, 8)
        )
        ttk.Separator(bar, orient="vertical").pack(side="left", fill="y", padx=4)
        ttk.Checkbutton(
            bar, text="Terrain", variable=self.var_mm_show_terrain, command=self._redraw_minimap
        ).pack(side="left", padx=4)
        ttk.Checkbutton(
            bar, text="Camera Box", variable=self.var_mm_show_camera, command=self._redraw_minimap
        ).pack(side="left", padx=4)
        ttk.Checkbutton(
            bar, text="All Waypoints", variable=self.var_mm_show_all_cmds, command=self._redraw_minimap
        ).pack(side="left", padx=4)
        ttk.Separator(bar, orient="vertical").pack(side="left", fill="y", padx=4)
        ttk.Checkbutton(
            bar, text="Hide Trees", variable=self.var_mm_hide_trees, command=self._on_minimap_filter_toggle
        ).pack(side="left", padx=4)
        ttk.Checkbutton(
            bar, text="Neutral", variable=self.var_mm_show_neutral, command=self._redraw_minimap
        ).pack(side="left", padx=4)
        ttk.Checkbutton(
            bar, text="Player Only", variable=self.var_mm_player_only, command=self._redraw_minimap
        ).pack(side="left", padx=4)
        ttk.Separator(bar, orient="vertical").pack(side="left", fill="y", padx=4)
        ttk.Checkbutton(
            bar, text="Click -> Insert XY to Script IDE", variable=self.var_mm_insert_ide
        ).pack(side="left", padx=(4, 4))

        bar2 = ttk.Frame(self.minimap_tab)
        bar2.pack(fill="x", pady=(0, 5))
        ttk.Checkbutton(
            bar2, text="Attack Rings", variable=self.var_mm_attack_rings, command=self._on_minimap_ring_changed
        ).pack(side="left", padx=(0, 4))
        ttk.Checkbutton(
            bar2, text="Sight Rings", variable=self.var_mm_sight_rings, command=self._on_minimap_ring_changed
        ).pack(side="left", padx=4)
        ttk.Label(bar2, text="Ring Scope:").pack(side="left", padx=(4, 2))
        cb_ring_scope = ttk.Combobox(
            bar2,
            textvariable=self.var_mm_ring_scope,
            values=list(RING_SCOPE_TO_LABEL.values()),
            state="readonly",
            width=14,
        )
        cb_ring_scope.pack(side="left", padx=(0, 6))
        cb_ring_scope.bind("<<ComboboxSelected>>", lambda _e: self._on_minimap_ring_changed())

        ttk.Separator(bar2, orient="vertical").pack(side="left", fill="y", padx=6)
        ttk.Checkbutton(
            bar2, text="Trails", variable=self.var_mm_show_trails, command=self._on_minimap_trail_changed
        ).pack(side="left", padx=4)
        ttk.Checkbutton(
            bar2, text="Combat Hotspots", variable=self.var_mm_show_hotspots, command=self._on_minimap_trail_changed
        ).pack(side="left", padx=4)
        ttk.Label(bar2, text="Trail Scope:").pack(side="left", padx=(4, 2))
        cb_trail_scope = ttk.Combobox(
            bar2,
            textvariable=self.var_mm_trail_scope,
            values=list(TRAIL_SCOPE_TO_LABEL.values()),
            state="readonly",
            width=10,
        )
        cb_trail_scope.pack(side="left", padx=(0, 6))
        cb_trail_scope.bind("<<ComboboxSelected>>", lambda _e: self._on_minimap_trail_changed())
        ttk.Button(bar2, text="Clear Trails", command=self._clear_minimap_trails).pack(side="left", padx=2)

        bar3 = ttk.Frame(self.minimap_tab)
        bar3.pack(fill="x", pady=(0, 5))
        ttk.Label(bar3, text="Intel Layers:", foreground="#88c0d0").pack(side="left", padx=(0, 6))
        ttk.Checkbutton(
            bar3,
            text="Resource Pools",
            variable=self.var_mm_show_resources,
            command=self._on_minimap_intel_toggle,
        ).pack(side="left", padx=(0, 8))
        ttk.Checkbutton(
            bar3,
            text="AI Attack Targets",
            variable=self.var_mm_show_ai_targets,
            command=self._on_minimap_intel_toggle,
        ).pack(side="left", padx=(0, 8))
        ttk.Checkbutton(
            bar3,
            text="Selected Unit A* Paths",
            variable=self.var_mm_show_astar_paths,
            command=self._on_minimap_intel_toggle,
        ).pack(side="left", padx=(0, 8))
        ttk.Label(bar3, textvariable=self.var_mm_fog_info, font=("Consolas", 8), foreground="#81a1c1").pack(
            side="right"
        )

        self.minimap_canvas = tk.Canvas(
            self.minimap_tab,
            bg="#10141b",
            highlightthickness=1,
            highlightbackground="#3b4252",
            cursor="crosshair",
        )
        self.minimap_canvas.pack(fill="both", expand=True)
        self.minimap_canvas.bind("<Configure>", lambda _e: self._redraw_minimap())
        self.minimap_canvas.bind("<ButtonPress-1>", self._on_minimap_lmb_down)
        self.minimap_canvas.bind("<B1-Motion>", self._on_minimap_lmb_drag)
        self.minimap_canvas.bind("<ButtonRelease-1>", self._on_minimap_lmb_up)
        self.minimap_canvas.bind("<Motion>", self._on_minimap_motion)
        self.minimap_canvas.bind("<Leave>", lambda _e: self._clear_minimap_hover_tooltip())
        self.minimap_canvas.bind("<MouseWheel>", self._on_minimap_wheel)
        self.minimap_canvas.bind("<Button-4>", self._on_minimap_wheel_linux)
        self.minimap_canvas.bind("<Button-5>", self._on_minimap_wheel_linux)
        self.minimap_canvas.bind("<ButtonPress-2>", self._on_minimap_pan_start)
        self.minimap_canvas.bind("<B2-Motion>", self._on_minimap_pan_drag)
        self.minimap_canvas.bind("<ButtonPress-3>", self._on_minimap_pan_start)
        self.minimap_canvas.bind("<B3-Motion>", self._on_minimap_pan_drag)

        footer = ttk.Frame(self.minimap_tab)
        footer.pack(fill="x", pady=(4, 0))
        ttk.Label(footer, textvariable=self.var_mm_status, font=("Consolas", 9), foreground="#88c0d0").pack(side="left")
        ttk.Label(
            footer,
            text="Drag waypoint handle = move | Shift+Click = insert (x, y) to IDE | Wheel = zoom | RightDrag = pan",
            font=("Segoe UI", 8),
            foreground="#81a1c1",
        ).pack(side="right")

    def _minimap_ring_scope_key(self) -> str:
        raw = self.var_mm_ring_scope.get()
        return normalize_ring_scope(RING_LABEL_TO_SCOPE.get(raw, raw))

    def _minimap_trail_scope_key(self) -> str:
        raw = self.var_mm_trail_scope.get()
        return normalize_trail_scope(TRAIL_LABEL_TO_SCOPE.get(raw, raw))

    def _on_minimap_ring_changed(self) -> None:
        if hasattr(self, "_save_current_preferences"):
            self._save_current_preferences()
        self._redraw_minimap()

    def _on_minimap_trail_changed(self) -> None:
        if hasattr(self, "_save_current_preferences"):
            self._save_current_preferences()
        self._refresh_minimap_now()

    def _clear_minimap_trails(self) -> None:
        self.last_trails_data = {}
        self._mm_hover_tooltip = None
        cli = self.client
        if cli is not None and cli.connected and self.latest_state.get("inMatch"):
            self._rpc_async("memory.trails", {"clear": True})
        self._redraw_minimap()

    def _clear_minimap_hover_tooltip(self) -> None:
        if self._mm_hover_tooltip is not None:
            self._mm_hover_tooltip = None
            self._redraw_minimap()

    def _on_minimap_filter_toggle(self) -> None:
        if hasattr(self, "_save_current_preferences"):
            self._save_current_preferences()
        self._refresh_minimap_now()

    def _on_minimap_intel_toggle(self) -> None:
        if hasattr(self, "_save_current_preferences"):
            self._save_current_preferences()
        self._refresh_minimap_now()

    def _invalidate_minimap_map_cache(self) -> None:
        """Clears cached static terrain/resource intel on level change or disconnect."""
        self._mm_cached_map_path = ""
        self._mm_cached_map_intel = False
        self.last_map_data = {}
        if hasattr(self, "var_mm_fog_info"):
            self.var_mm_fog_info.set("")

    def _is_minimap_unit_visible(self, unit: dict[str, Any], player_team: int) -> bool:
        if bool(self.var_mm_hide_trees.get()):
            if bool(unit.get("isTree")) or str(unit.get("type", "")).strip().lower() == "tree":
                return False
        team = int(unit.get("team", -1))
        if bool(self.var_mm_player_only.get()) and team != player_team:
            return False
        if team < 0 and not bool(self.var_mm_show_neutral.get()):
            return False
        return True

    def _needs_static_map_fetch(self, cur_map_path: str, force_map: bool) -> bool:
        if force_map or not self.last_map_data or not self._mm_cached_map_intel:
            return True
        if cur_map_path and cur_map_path != self._mm_cached_map_path:
            return True
        return False

    def _refresh_minimap_now(self, force_map: bool = False) -> None:
        cli = self.client
        if (
            cli is None
            or not cli.connected
            or not self.latest_state.get("inMatch")
            or self.latest_state.get("multiplayerLocked")
        ):
            self._redraw_minimap()
            return
        cur_map_path = str(self.latest_state.get("mapPath") or self.latest_state.get("mapName") or "")
        need_map = self._needs_static_map_fetch(cur_map_path, force_map)
        exclude_trees = bool(self.var_mm_hide_trees.get())
        want_trails = bool(self.var_mm_show_trails.get()) or bool(self.var_mm_show_hotspots.get())
        trail_scope = self._minimap_trail_scope_key()
        include_events = bool(self.var_mm_show_hotspots.get())
        want_ai = bool(self.var_mm_show_ai_targets.get())
        want_astar = bool(self.var_mm_show_astar_paths.get())

        def worker() -> list[tuple[str, Any]]:
            events: list[tuple[str, Any]] = []
            if need_map:
                m_res = cli.get_map(include_intel=True)
                events.append(("map_data", m_res))
            u_res = cli.get_units(limit=800, exclude_trees=exclude_trees, include_details=want_astar)
            t_res = cli.get_teams()
            events.append(("memory", (u_res.get("units", []), t_res.get("teams", []))))
            if want_trails:
                tr_res = cli.get_trails(
                    scope=trail_scope,
                    max_points_per_unit=200,
                    max_events=300,
                    include_events=include_events,
                )
                events.append(("trails_data", tr_res))
            if want_ai:
                ai_res = cli.get_ai()
                events.append(("ai_data", ai_res))
            return events

        self._submit_poll("minimap", worker, force=force_map, label="minimap")

    def _handle_ui_map_data(self, payload: Any) -> None:
        if self.latest_state.get("multiplayerLocked"):
            return
        if isinstance(payload, dict):
            self.last_map_data = dict(payload)
            self._mm_cached_map_intel = True
            mp = str(payload.get("mapPath") or payload.get("mapName") or self.latest_state.get("mapPath") or "")
            if mp:
                self._mm_cached_map_path = mp
            fog = payload.get("fog")
            if isinstance(fog, dict) and hasattr(self, "var_mm_fog_info"):
                if fog.get("enabled"):
                    exp_pct = float(fog.get("exploredRatio", 0.0) or 0.0) * 100.0
                    vis_pct = float(fog.get("visibleRatio", 0.0) or 0.0) * 100.0
                    self.var_mm_fog_info.set(f"FoW: {exp_pct:.0f}% explored / {vis_pct:.0f}% visible")
                else:
                    self.var_mm_fog_info.set("FoW: Off")
            self._redraw_minimap()

    def _handle_ui_trails_data(self, payload: Any) -> None:
        if self.latest_state.get("multiplayerLocked"):
            return
        if isinstance(payload, dict):
            self.last_trails_data = payload
            self._redraw_minimap()

    def _minimap_world_bounds(self) -> tuple[float, float]:
        w = float(self.last_map_data.get("worldWidth", 0.0) or 0.0)
        h = float(self.last_map_data.get("worldHeight", 0.0) or 0.0)
        if w > 10.0 and h > 10.0:
            return w, h
        max_x = 1200.0
        max_y = 1200.0
        for u in self.last_units:
            max_x = max(max_x, float(u.get("x", 0.0)) + 100.0)
            max_y = max(max_y, float(u.get("y", 0.0)) + 100.0)
        for cmd in self.movie_commands:
            xy = extract_command_xy(cmd)
            if xy is not None:
                max_x = max(max_x, xy[1] + 100.0)
                max_y = max(max_y, xy[2] + 100.0)
        return max_x, max_y

    def _minimap_transform(self) -> tuple[float, float, float, float, float]:
        """Returns `(scale, ox, oy, world_w, world_h)` mapping world `(wx, wy)` -> `(ox + wx*scale, oy + wy*scale)`."""
        cw = max(40.0, float(self.minimap_canvas.winfo_width()))
        ch = max(40.0, float(self.minimap_canvas.winfo_height()))
        world_w, world_h = self._minimap_world_bounds()
        pad = 16.0
        base_scale = min((cw - 2 * pad) / max(1.0, world_w), (ch - 2 * pad) / max(1.0, world_h))
        scale = max(1e-4, base_scale * self._mm_zoom)
        ox = (cw - world_w * scale) * 0.5 + self._mm_pan_x
        oy = (ch - world_h * scale) * 0.5 + self._mm_pan_y
        return scale, ox, oy, world_w, world_h

    def _world_to_canvas(self, wx: float, wy: float) -> tuple[float, float]:
        scale, ox, oy, _, _ = self._minimap_transform()
        return ox + wx * scale, oy + wy * scale

    def _canvas_to_world(self, cx: float, cy: float) -> tuple[float, float]:
        scale, ox, oy, world_w, world_h = self._minimap_transform()
        wx = max(0.0, min(world_w, (cx - ox) / scale))
        wy = max(0.0, min(world_h, (cy - oy) / scale))
        return wx, wy

    def _minimap_fit(self) -> None:
        self._mm_zoom = 1.0
        self._mm_pan_x = 0.0
        self._mm_pan_y = 0.0
        self._redraw_minimap()

    def _minimap_zoom_by(self, factor: float, pivot_px: tuple[float, float] | None = None) -> None:
        old_zoom = self._mm_zoom
        new_zoom = max(0.5, min(16.0, old_zoom * factor))
        if abs(new_zoom - old_zoom) < 1e-6:
            return
        if pivot_px is not None:
            wx, wy = self._canvas_to_world(pivot_px[0], pivot_px[1])
            self._mm_zoom = new_zoom
            nx, ny = self._world_to_canvas(wx, wy)
            self._mm_pan_x += pivot_px[0] - nx
            self._mm_pan_y += pivot_px[1] - ny
        else:
            self._mm_zoom = new_zoom
        self._redraw_minimap()

    def _on_minimap_wheel(self, event: tk.Event[Any]) -> None:
        factor = 1.25 if event.delta > 0 else (1.0 / 1.25)
        self._minimap_zoom_by(factor, pivot_px=(float(event.x), float(event.y)))

    def _on_minimap_wheel_linux(self, event: tk.Event[Any]) -> None:
        factor = 1.25 if int(getattr(event, "num", 5)) == 4 else (1.0 / 1.25)
        self._minimap_zoom_by(factor, pivot_px=(float(event.x), float(event.y)))

    def _on_minimap_pan_start(self, event: tk.Event[Any]) -> None:
        self._mm_pan_last = (int(event.x), int(event.y))

    def _on_minimap_pan_drag(self, event: tk.Event[Any]) -> None:
        if self._mm_pan_last is None:
            self._mm_pan_last = (int(event.x), int(event.y))
            return
        dx = int(event.x) - self._mm_pan_last[0]
        dy = int(event.y) - self._mm_pan_last[1]
        self._mm_pan_last = (int(event.x), int(event.y))
        self._mm_pan_x += dx
        self._mm_pan_y += dy
        self._redraw_minimap()

    def _hit_test_minimap_waypoint(self, x: float, y: float, radius: float = 9.0) -> int | None:
        best_dist = radius
        best_idx: int | None = None
        for cx, cy, cmd_idx in self._mm_wp_hitboxes:
            d = math.hypot(x - cx, y - cy)
            if d <= best_dist:
                best_dist = d
                best_idx = cmd_idx
        return best_idx

    def _on_minimap_lmb_down(self, event: tk.Event[Any]) -> None:
        shift_held = bool(int(getattr(event, "state", 0)) & 0x0001)
        if not shift_held:
            hit = self._hit_test_minimap_waypoint(float(event.x), float(event.y))
            if hit is not None:
                self._mm_drag_cmd_idx = hit
                self._mm_drag_start_px = (int(event.x), int(event.y))
                self._mm_drag_world = self._canvas_to_world(float(event.x), float(event.y))
                self._select_command_in_table(hit)
                self._redraw_minimap()
                return
        if shift_held or bool(self.var_mm_insert_ide.get()):
            wx, wy = self._canvas_to_world(float(event.x), float(event.y))
            snippet = f"{wx:.1f}, {wy:.1f}"
            if hasattr(self, "script_ide"):
                self.script_ide.insert_text_at_cursor(snippet)
                self._set_local_toast(f"Inserted ({snippet}) into Script IDE")
                self.var_mm_status.set(f"Inserted world coords ({snippet}) at Script IDE cursor.")

    def _on_minimap_lmb_drag(self, event: tk.Event[Any]) -> None:
        if self._mm_drag_cmd_idx is None:
            return
        wx, wy = self._canvas_to_world(float(event.x), float(event.y))
        self._mm_drag_world = (wx, wy)
        cmd = self.movie_commands[self._mm_drag_cmd_idx]
        self.var_mm_status.set(
            f"Dragging cmd #{self._mm_drag_cmd_idx} @T{cmd.get('tick', 0)} -> ({wx:.1f}, {wy:.1f})"
        )
        self._redraw_minimap()

    def _on_minimap_lmb_up(self, event: tk.Event[Any]) -> None:
        idx = self._mm_drag_cmd_idx
        start_px = self._mm_drag_start_px
        drag_world = self._mm_drag_world
        self._mm_drag_cmd_idx = None
        self._mm_drag_start_px = None
        self._mm_drag_world = None
        if idx is None or start_px is None or drag_world is None or idx >= len(self.movie_commands):
            return
        moved_px = math.hypot(int(event.x) - start_px[0], int(event.y) - start_px[1])
        if moved_px < 2.0:
            self._redraw_minimap()
            return
        self._commit_minimap_waypoint_drag(idx, drag_world[0], drag_world[1])

    def _commit_minimap_waypoint_drag(self, cmd_idx: int, new_x: float, new_y: float) -> None:
        old = self.movie_commands[cmd_idx]
        updated = update_command_xy(old, new_x, new_y)
        tick = int(old.get("tick", 0))
        seq = int(old.get("seq", 0))
        self._push_undo(f"Drag Waypoint @T{tick}")
        if self.client is not None and self.client.connected:
            self._rpc_async(
                "movie.updateCommand",
                {
                    "tick": tick,
                    "seq": seq,
                    "command": updated,
                    "autoResync": bool(self.var_auto_resync.get()),
                },
                refresh_movie=True,
            )
            self._set_local_toast(f"Moved waypoint @T{tick} -> ({new_x:.1f}, {new_y:.1f})")
        else:
            if self.offline_movie is not None and cmd_idx < len(self.offline_movie.commands):
                self.offline_movie.commands[cmd_idx] = updated
                self.offline_movie.sort_and_normalize_commands()
                self.movie_commands = list(self.offline_movie.commands)
            else:
                self.movie_commands[cmd_idx] = updated
            self._refresh_command_table()
            self._set_local_toast(f"Moved offline waypoint @T{tick} -> ({new_x:.1f}, {new_y:.1f})")
        self._redraw_minimap()

    def _hit_test_minimap_trail(self, x: float, y: float, radius: float = 8.0) -> str | None:
        best_dist = radius
        best_label: str | None = None
        for cx, cy, label in self._mm_trail_hitboxes:
            d = math.hypot(x - cx, y - cy)
            if d <= best_dist:
                best_dist = d
                best_label = label
        return best_label

    def _find_closest_minimap_unit(self, wx: float, wy: float, pick_r: float) -> dict[str, Any] | None:
        player_team = int(self.latest_state.get("playerTeamId", 0))
        closest_u: dict[str, Any] | None = None
        closest_d = pick_r
        for u in self.last_units:
            if not self._is_minimap_unit_visible(u, player_team):
                continue
            d = math.hypot(float(u.get("x", 0.0)) - wx, float(u.get("y", 0.0)) - wy)
            if d < closest_d:
                closest_d = d
                closest_u = u
        return closest_u

    def _format_unit_hover_status(self, unit: dict[str, Any]) -> str:
        tag = unit.get("tag") or f"#{unit.get('id')}"
        atk = float(unit.get("attackRange", 0.0) or 0.0)
        sight = float(unit.get("sightRange", 0.0) or 0.0)
        rng_parts: list[str] = []
        if atk > 0.0:
            rng_parts.append(f"Atk {atk:.0f}")
        if sight > 0.0:
            rng_parts.append(f"Sight {sight:.0f}")
        rng_str = f", {'/'.join(rng_parts)}" if rng_parts else ""
        fog_str = " [Fog]" if unit.get("fogVisible") is False else ""
        return (
            f" | Unit {unit.get('type')} {tag} (T{unit.get('team')}, "
            f"HP {float(unit.get('hp', 0)):.0f}/{float(unit.get('maxHp', 0)):.0f}{rng_str}){fog_str}"
        )

    def _on_minimap_motion(self, event: tk.Event[Any]) -> None:
        if self._mm_drag_cmd_idx is not None:
            return
        ex, ey = float(event.x), float(event.y)
        wx, wy = self._canvas_to_world(ex, ey)
        extra = ""
        new_tooltip: tuple[float, float, str] | None = None
        hit_wp = self._hit_test_minimap_waypoint(ex, ey)
        if hit_wp is not None and hit_wp < len(self.movie_commands):
            cmd = self.movie_commands[hit_wp]
            kind, target, _ = summarize_command(cmd)
            extra = f" | Waypoint #{hit_wp} @T{cmd.get('tick', 0)} {kind} {target}"
            self.minimap_canvas.configure(cursor="fleur")
        else:
            self.minimap_canvas.configure(cursor="crosshair")
            hit_trail = self._hit_test_minimap_trail(ex, ey)
            if hit_trail is not None:
                extra = f" | {hit_trail}"
                new_tooltip = (ex, ey, hit_trail)
            else:
                scale, _, _, _, _ = self._minimap_transform()
                closest_u = self._find_closest_minimap_unit(wx, wy, max(16.0, 10.0 / max(scale, 1e-4)))
                if closest_u is not None:
                    extra = self._format_unit_hover_status(closest_u)

        if new_tooltip != self._mm_hover_tooltip:
            self._mm_hover_tooltip = new_tooltip
            self._redraw_minimap()
        world_w, world_h = self._minimap_world_bounds()
        map_name = self.last_map_data.get("mapName") or self.latest_state.get("mapName") or "(no map)"
        self.var_mm_status.set(f"Map: {map_name} ({world_w:.0f}x{world_h:.0f}) | Cursor: ({wx:.1f}, {wy:.1f}){extra}")

    def _redraw_minimap(self) -> None:
        if not hasattr(self, "minimap_canvas"):
            return
        c = self.minimap_canvas
        c.delete("all")
        self._mm_wp_hitboxes = []
        self._mm_trail_hitboxes = []

        scale, ox, oy, world_w, world_h = self._minimap_transform()
        x0, y0 = ox, oy
        x1, y1 = ox + world_w * scale, oy + world_h * scale
        c.create_rectangle(x0, y0, x1, y1, fill="#19202a", outline="#4c566a", width=2)

        # 1. Terrain passability grid (run-length merged per row for crisp fast rendering)
        if bool(self.var_mm_show_terrain.get()):
            self._draw_terrain_cells(c, ox, oy, world_w, world_h, scale)

        # 1b. Static mass resource pools (from memory.map includeIntel=true)
        if bool(self.var_mm_show_resources.get()):
            self._draw_minimap_resources(c, ox, oy, scale)

        # 2. Tactical Attack Range & Sight Range Rings (drawn under live units)
        if bool(self.var_mm_attack_rings.get()) or bool(self.var_mm_sight_rings.get()):
            self._draw_minimap_rings(c, ox, oy, scale)

        # 2b. AI Brain base zones & attack/transport targets
        if bool(self.var_mm_show_ai_targets.get()):
            self._draw_minimap_ai_targets(c, ox, oy, scale)

        # 3. Unit Trajectory Polylines & Combat/Kill Hotspots
        if bool(self.var_mm_show_trails.get()) or bool(self.var_mm_show_hotspots.get()):
            self._draw_minimap_trails(c, ox, oy, scale)

        # 3b. Selected Unit solved A* paths
        if bool(self.var_mm_show_astar_paths.get()):
            self._draw_minimap_astar_paths(c, ox, oy, scale)

        # 4. Live units
        unit_pos_by_id = self._draw_minimap_units(c, ox, oy, scale)

        # 5. Camera viewport box
        if bool(self.var_mm_show_camera.get()):
            self._draw_minimap_camera(c, ox, oy, scale)

        # 6. .rwtas waypoints (clickable & draggable)
        self._draw_minimap_waypoints(c, ox, oy, scale, unit_pos_by_id)

        # 7. Hover tick tooltip pill (for trails & combat hotspots)
        if self._mm_hover_tooltip is not None:
            self._draw_minimap_tooltip(c, self._mm_hover_tooltip)

    def _draw_minimap_resources(self, c: tk.Canvas, ox: float, oy: float, scale: float) -> None:
        pools = self.last_map_data.get("resourcePools")
        if not isinstance(pools, list):
            return
        r = max(3.0, min(6.0, 3.8 * math.sqrt(self._mm_zoom)))
        for pool in pools:
            if not isinstance(pool, dict):
                continue
            wx = float(pool.get("x", 0.0) or 0.0)
            wy = float(pool.get("y", 0.0) or 0.0)
            px = ox + wx * scale
            py = oy + wy * scale
            c.create_polygon(
                px, py - r, px + r, py, px, py + r, px - r, py,
                fill="#2ecc71",
                outline="#10141b",
                width=1,
            )
            tx = pool.get("tileX", "?")
            ty = pool.get("tileY", "?")
            self._mm_trail_hitboxes.append((px, py, f"Resource Pool tile({tx},{ty}) ({wx:.0f},{wy:.0f})"))

    def _draw_ai_base_zones(self, c: tk.Canvas, ox: float, oy: float, scale: float, team_id: int, zones: list[Any]) -> None:
        for zone in zones:
            if not isinstance(zone, dict):
                continue
            zx = ox + float(zone.get("x", 0.0) or 0.0) * scale
            zy = oy + float(zone.get("y", 0.0) or 0.0) * scale
            zr = max(6.0, float(zone.get("radius", 0.0) or 0.0) * scale)
            under_atk = bool(zone.get("underAttack", False))
            col = "#ff5555" if under_atk else "#d08770"
            c.create_oval(zx - zr, zy - zr, zx + zr, zy + zr, outline=col, width=1.4, dash=(4, 3))
            zid = zone.get("zoneId", "?")
            state = str(zone.get("state", ""))
            tag = f"AI T{team_id} Base#{zid}" + (" [UNDER ATK]" if under_atk else (f" [{state}]" if state else ""))
            c.create_text(zx, zy - zr - 4, anchor="s", text=f"B{zid}", fill=col, font=("Consolas", 7, "bold"))
            self._mm_trail_hitboxes.append((zx, zy, tag))

    def _draw_ai_attack_groups(
        self, c: tk.Canvas, ox: float, oy: float, scale: float, team_id: int, groups: list[Any]
    ) -> None:
        for grp in groups:
            if not isinstance(grp, dict):
                continue
            gx = ox + float(grp.get("x", 0.0) or 0.0) * scale
            gy = oy + float(grp.get("y", 0.0) or 0.0) * scale
            tx_w = float(grp.get("targetX", 0.0) or 0.0)
            ty_w = float(grp.get("targetY", 0.0) or 0.0)
            attacking = bool(grp.get("attacking", False))
            col = "#ff6b6b" if attacking else "#ebcb8b"
            cnt = int(grp.get("memberCount", 0) or 0)
            status = "ATTACK" if attacking else ("STAGE" if grp.get("staging") else "IDLE")
            c.create_oval(gx - 4, gy - 4, gx + 4, gy + 4, outline=col, width=1.5)
            if tx_w > 0.0 or ty_w > 0.0:
                tx = ox + tx_w * scale
                ty = oy + ty_w * scale
                c.create_line(gx, gy, tx, ty, fill=col, width=1.8, dash=(5, 3), arrow=tk.LAST)
                cr = 5.0
                c.create_line(tx - cr, ty, tx + cr, ty, fill=col, width=1.5)
                c.create_line(tx, ty - cr, tx, ty + cr, fill=col, width=1.5)
                c.create_text(
                    tx + 6, ty - 4, anchor="w", text=f"T{team_id}:{status}({cnt})", fill=col, font=("Consolas", 7, "bold")
                )
                label = f"AI T{team_id} AttackGroup#{grp.get('zoneId', '?')} {status} ({cnt}u) -> ({tx_w:.0f},{ty_w:.0f})"
                self._mm_trail_hitboxes.append((tx, ty, label))

    def _draw_ai_transport_groups(
        self, c: tk.Canvas, ox: float, oy: float, scale: float, team_id: int, groups: list[Any]
    ) -> None:
        for grp in groups:
            if not isinstance(grp, dict):
                continue
            tx_w = float(grp.get("targetX", 0.0) or 0.0)
            ty_w = float(grp.get("targetY", 0.0) or 0.0)
            if tx_w <= 0.0 and ty_w <= 0.0:
                continue
            gx = ox + float(grp.get("x", 0.0) or 0.0) * scale
            gy = oy + float(grp.get("y", 0.0) or 0.0) * scale
            tx = ox + tx_w * scale
            ty = oy + ty_w * scale
            col = "#b48ead"
            cnt = int(grp.get("memberCount", 0) or 0)
            c.create_line(gx, gy, tx, ty, fill=col, width=1.5, dash=(3, 3), arrow=tk.LAST)
            c.create_text(tx + 5, ty, anchor="w", text=f"TR({cnt})", fill=col, font=("Consolas", 7, "bold"))
            self._mm_trail_hitboxes.append(
                (tx, ty, f"AI T{team_id} Transport#{grp.get('zoneId', '?')} ({cnt}u) -> ({tx_w:.0f},{ty_w:.0f})")
            )

    def _draw_minimap_ai_targets(self, c: tk.Canvas, ox: float, oy: float, scale: float) -> None:
        data = self.last_ai_data
        if not isinstance(data, dict):
            return
        for ai_team in data.get("aiTeams") or []:
            if not isinstance(ai_team, dict):
                continue
            team_id = int(ai_team.get("teamId", -1))
            self._draw_ai_base_zones(c, ox, oy, scale, team_id, ai_team.get("baseZones") or [])
            self._draw_ai_attack_groups(c, ox, oy, scale, team_id, ai_team.get("attackGroups") or [])
            self._draw_ai_transport_groups(c, ox, oy, scale, team_id, ai_team.get("transportGroups") or [])

    def _draw_minimap_astar_paths(self, c: tk.Canvas, ox: float, oy: float, scale: float) -> None:
        player_team = int(self.latest_state.get("playerTeamId", 0))
        for u in self.last_units:
            if not u.get("selected") or not self._is_minimap_unit_visible(u, player_team):
                continue
            path = u.get("path")
            if not isinstance(path, dict):
                continue
            nodes = path.get("nodes") or []
            if not nodes:
                continue
            ux = ox + float(u.get("x", 0.0) or 0.0) * scale
            uy = oy + float(u.get("y", 0.0) or 0.0) * scale
            coords: list[float] = [ux, uy]
            for pt in nodes:
                if isinstance(pt, (list, tuple)) and len(pt) >= 2:
                    coords.extend((ox + float(pt[0]) * scale, oy + float(pt[1]) * scale))
            if len(coords) < 4:
                continue
            team = int(u.get("team", -1))
            col = "#50fa7b" if team == player_team else "#ff79c6"
            ready = bool(path.get("ready", True))
            if ready:
                c.create_line(*coords, fill=col, width=1.8, arrow=tk.LAST)
            else:
                c.create_line(*coords, fill=col, width=1.6, dash=(4, 3), arrow=tk.LAST)
            for idx in range(2, len(coords) - 2, 2):
                nx, ny = coords[idx], coords[idx + 1]
                c.create_oval(nx - 1.5, ny - 1.5, nx + 1.5, ny + 1.5, fill=col, outline="")

    def _draw_minimap_rings(self, c: tk.Canvas, ox: float, oy: float, scale: float) -> None:
        player_team = int(self.latest_state.get("playerTeamId", 0))
        scope = self._minimap_ring_scope_key()
        show_atk = bool(self.var_mm_attack_rings.get())
        show_sight = bool(self.var_mm_sight_rings.get())
        for u in self.last_units:
            if not self._is_minimap_unit_visible(u, player_team):
                continue
            if not should_draw_minimap_ring(u, scope, player_team):
                continue
            sx = ox + float(u.get("x", 0.0)) * scale
            sy = oy + float(u.get("y", 0.0)) * scale
            team = int(u.get("team", -1))
            is_enemy = bool(u.get("isEnemy", team >= 0 and team != player_team))
            if show_sight:
                sr = float(u.get("sightRange", 0.0) or 0.0) * scale
                if sr >= 2.0:
                    col_s = "#d08770" if is_enemy else "#7aa2c8"
                    c.create_oval(sx - sr, sy - sr, sx + sr, sy + sr, outline=col_s, width=1, dash=(4, 4))
            if show_atk:
                ar = float(u.get("attackRange", 0.0) or 0.0) * scale
                if ar >= 2.0:
                    col_a = "#ff5a5a" if is_enemy else "#5ec8ff"
                    c.create_oval(sx - ar, sy - ar, sx + ar, sy + ar, outline=col_a, width=1.4)

    @staticmethod
    def _unpack_trail_point(pt: Any) -> tuple[int, float, float] | None:
        if isinstance(pt, (list, tuple)) and len(pt) >= 3:
            return int(pt[0]), float(pt[1]), float(pt[2])
        if isinstance(pt, dict):
            return int(pt.get("tick", 0)), float(pt.get("x", 0.0)), float(pt.get("y", 0.0))
        return None

    def _draw_minimap_trails(self, c: tk.Canvas, ox: float, oy: float, scale: float) -> None:
        data = self.last_trails_data
        if not isinstance(data, dict):
            return
        player_team = int(self.latest_state.get("playerTeamId", 0))
        if bool(self.var_mm_show_trails.get()):
            self._draw_minimap_trail_polylines(c, ox, oy, scale, data.get("trails") or [], player_team)
        if bool(self.var_mm_show_hotspots.get()):
            self._draw_minimap_combat_hotspots(c, ox, oy, scale, data.get("events") or [])

    def _draw_minimap_trail_polylines(
        self, c: tk.Canvas, ox: float, oy: float, scale: float, trails: list[Any], player_team: int
    ) -> None:
        for tr in trails:
            pts = tr.get("points") or []
            if not pts:
                continue
            team = int(tr.get("team", -1))
            col = "#6fb3c8" if team == player_team else ("#ebcb8b" if team < 0 else "#d07078")
            coords: list[float] = []
            uid = tr.get("unitId", tr.get("id", "?"))
            label_name = str(tr.get("tag") or f"{tr.get('type', 'unit')}#{uid}")
            for p in pts:
                unpacked = self._unpack_trail_point(p)
                if unpacked is None:
                    continue
                pt_tick, wx, wy = unpacked
                px = ox + wx * scale
                py = oy + wy * scale
                coords.extend((px, py))
                self._mm_trail_hitboxes.append((px, py, f"T{pt_tick} {label_name}"))
            if len(coords) >= 4:
                c.create_line(*coords, fill=col, width=1.5)
            if len(coords) >= 2:
                ex, ey = coords[-2], coords[-1]
                c.create_oval(ex - 2, ey - 2, ex + 2, ey + 2, fill=col, outline="")

    def _draw_minimap_combat_hotspots(
        self, c: tk.Canvas, ox: float, oy: float, scale: float, events: list[Any]
    ) -> None:
        for ev in events:
            ex = ox + float(ev.get("x", 0.0)) * scale
            ey = oy + float(ev.get("y", 0.0)) * scale
            kind = str(ev.get("kind", "damage")).lower()
            tick = int(ev.get("tick", 0))
            utype = ev.get("type", "unit")
            uid = ev.get("unitId", "?")
            if kind == "kill":
                r = 4.5
                c.create_line(ex - r, ey - r, ex + r, ey + r, fill="#ff5555", width=2.0)
                c.create_line(ex - r, ey + r, ex + r, ey - r, fill="#ff5555", width=2.0)
                label = f"T{tick} KILL {utype}#{uid} (T{ev.get('team', -1)})"
            else:
                r = 3.5
                c.create_polygon(
                    ex, ey - r, ex + r, ey, ex, ey + r, ex - r, ey,
                    fill="#d08770", outline="#ebcb8b", width=1,
                )
                dmg = float(ev.get("amount", 0.0) or 0.0)
                label = f"T{tick} DMG -{dmg:.0f} {utype}#{uid}"
            self._mm_trail_hitboxes.append((ex, ey, label))

    @staticmethod
    def _draw_minimap_tooltip(c: tk.Canvas, tip: tuple[float, float, str]) -> None:
        tx, ty, text = tip
        cw = max(40.0, float(c.winfo_width()))
        bx = min(max(6.0, tx + 10.0), max(6.0, cw - 210.0))
        by = max(6.0, ty - 24.0)
        tid = c.create_text(bx + 6, by + 4, anchor="nw", text=text, fill="#eceff4", font=("Consolas", 8, "bold"))
        bbox = c.bbox(tid)
        if bbox is not None:
            pad_x, pad_y = 5, 3
            rect = c.create_rectangle(
                bbox[0] - pad_x, bbox[1] - pad_y, bbox[2] + pad_x, bbox[3] + pad_y,
                fill="#1e2430", outline="#88c0d0", width=1,
            )
            c.tag_raise(tid, rect)

    def _draw_minimap_units(
        self, c: tk.Canvas, ox: float, oy: float, scale: float
    ) -> dict[int, tuple[float, float]]:
        player_team = int(self.latest_state.get("playerTeamId", 0))
        unit_pos_by_id: dict[int, tuple[float, float]] = {}
        for u in self.last_units:
            ux = float(u.get("x", 0.0))
            uy = float(u.get("y", 0.0))
            uid = int(u.get("id", -1))
            unit_pos_by_id[uid] = (ux, uy)
            if not self._is_minimap_unit_visible(u, player_team):
                continue
            sx, sy = ox + ux * scale, oy + uy * scale
            team = int(u.get("team", -1))
            color = "#88c0d0" if team == player_team else ("#ebcb8b" if team < 0 else "#bf616a")
            is_bldg = bool(u.get("isBuilding", False))
            r = max(2.5, min(6.0, (4.0 if is_bldg else 3.0) * math.sqrt(self._mm_zoom)))
            if is_bldg:
                c.create_rectangle(sx - r, sy - r, sx + r, sy + r, fill=color, outline="#0e1117", width=1)
            else:
                c.create_oval(sx - r, sy - r, sx + r, sy + r, fill=color, outline="#0e1117", width=1)
            if u.get("selected"):
                c.create_oval(sx - r - 2.5, sy - r - 2.5, sx + r + 2.5, sy + r + 2.5, outline="#eceff4", width=1.5)
        return unit_pos_by_id

    def _draw_minimap_camera(self, c: tk.Canvas, ox: float, oy: float, scale: float) -> None:
        cam = self.latest_state.get("camera")
        if not isinstance(cam, dict):
            cam = self.last_map_data.get("camera")
        if not isinstance(cam, dict):
            return
        vw = float(cam.get("viewWorldW") or 0.0)
        vh = float(cam.get("viewWorldH") or 0.0)
        if vw <= 1.0 or vh <= 1.0:
            return
        raw_x = cam.get("snapX")
        raw_y = cam.get("snapY")
        cam_x = float(raw_x) if raw_x is not None else float(cam.get("x") or 0.0)
        cam_y = float(raw_y) if raw_y is not None else float(cam.get("y") or 0.0)
        cx0 = ox + cam_x * scale
        cy0 = oy + cam_y * scale
        c.create_rectangle(cx0, cy0, cx0 + vw * scale, cy0 + vh * scale, outline="#ebcb8b", width=1.5, dash=(4, 3))

    @staticmethod
    def _minimap_color_for_kind(kind: str) -> str:
        if kind.startswith(("move", "patrol")):
            return "#88c0d0"
        if kind.startswith("attack"):
            return "#bf616a"
        if kind.startswith(("build", "repair", "reclaim")):
            return "#a3be8c"
        if kind.startswith("action"):
            return "#b48ead"
        return "#ebcb8b"

    def _draw_minimap_waypoints(
        self,
        c: tk.Canvas,
        ox: float,
        oy: float,
        scale: float,
        unit_pos_by_id: dict[int, tuple[float, float]],
    ) -> None:
        cur_tick = int(self.latest_state.get("tick", 0))
        show_all = bool(self.var_mm_show_all_cmds.get())
        selected_idx = self._selected_command_index()

        for cmd_idx, cmd in enumerate(self.movie_commands):
            t = int(cmd.get("tick", 0))
            if not show_all and (t < cur_tick - 60 or t > cur_tick + 600):
                continue
            xy = extract_command_xy(cmd)
            draggable = True
            if xy is not None:
                _, wx, wy = xy
                if self._mm_drag_cmd_idx == cmd_idx and self._mm_drag_world is not None:
                    wx, wy = self._mm_drag_world
            else:
                target_uid = extract_command_target_unit(cmd)
                if target_uid is None or target_uid not in unit_pos_by_id:
                    continue
                wx, wy = unit_pos_by_id[target_uid]
                draggable = False

            tx, ty = ox + wx * scale, oy + wy * scale
            kind, _, _ = summarize_command(cmd)
            col = self._minimap_color_for_kind(kind)

            actor_pts = [unit_pos_by_id[int(u)] for u in (cmd.get("units") or []) if int(u) in unit_pos_by_id]
            if actor_pts:
                ax = sum(p[0] for p in actor_pts) / len(actor_pts)
                ay = sum(p[1] for p in actor_pts) / len(actor_pts)
                c.create_line(
                    ox + ax * scale, oy + ay * scale, tx, ty, fill=col, width=1.5, dash=(4, 3), arrow=tk.LAST
                )

            is_sel = selected_idx == cmd_idx or self._mm_drag_cmd_idx == cmd_idx
            hr = 6.5 if is_sel else 5.0
            if draggable:
                c.create_polygon(
                    tx, ty - hr, tx + hr, ty, tx, ty + hr, tx - hr, ty,
                    fill=col,
                    outline="#eceff4" if is_sel else "#10141b",
                    width=2 if is_sel else 1,
                )
                self._mm_wp_hitboxes.append((tx, ty, cmd_idx))
            else:
                c.create_oval(
                    tx - hr, ty - hr, tx + hr, ty + hr,
                    outline="#eceff4" if is_sel else col,
                    width=2 if is_sel else 1.5,
                )
            c.create_text(tx + hr + 3, ty, anchor="w", text=f"T{t}", fill="#eceff4" if is_sel else col, font=("Consolas", 8))

    def _draw_terrain_cells(
        self,
        c: tk.Canvas,
        ox: float,
        oy: float,
        world_w: float,
        world_h: float,
        scale: float,
    ) -> None:
        grid_w = int(self.last_map_data.get("gridW", 0) or 0)
        grid_h = int(self.last_map_data.get("gridH", 0) or 0)
        terrain = str(self.last_map_data.get("terrain", "") or "")
        if grid_w <= 0 or grid_h <= 0 or len(terrain) < grid_w * grid_h:
            return
        cell_w = (world_w / grid_w) * scale
        cell_h = (world_h / grid_h) * scale
        palette = {
            ".": "#252d38",
            "~": "#163554",
            ",": "#1e4b5c",
            "#": "#4c403c",
        }
        for gy in range(grid_h):
            row_off = gy * grid_w
            ry0 = oy + gy * cell_h
            ry1 = ry0 + cell_h + 0.5
            gx = 0
            while gx < grid_w:
                ch = terrain[row_off + gx]
                run_end = gx + 1
                while run_end < grid_w and terrain[row_off + run_end] == ch:
                    run_end += 1
                col = palette.get(ch)
                if col is not None and ch != ".":
                    rx0 = ox + gx * cell_w
                    rx1 = ox + run_end * cell_w + 0.5
                    c.create_rectangle(rx0, ry0, rx1, ry1, fill=col, outline="")
                gx = run_end
