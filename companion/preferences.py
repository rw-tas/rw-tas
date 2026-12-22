"""Persistent TAStudio user preferences and configurable LWJGL hotkey profiles (v1.1).

Zero third-party dependencies (pure Python 3.10+ stdlib).
Strictly enforces the read-only Steam game directory boundary: preferences and hotkey
files are stored inside the RW-TAS directory and never inside Steam.
"""

from __future__ import annotations

import json
from dataclasses import asdict, dataclass, field
from pathlib import Path
from typing import Any

from .launcher import _is_inside_dir, is_valid_rw_install_dir, resolve_base_dir

PREFERENCES_FILENAME = "rwtas-preferences.json"
HOTKEYS_FILENAME = "rwtas-hotkeys.properties"
MAX_RECENT_FILES = 10
RING_SCOPES: tuple[str, ...] = ("selected", "enemies", "all_combat")
TRAIL_SCOPES: tuple[str, ...] = ("selected", "player", "all")

HOTKEY_ACTION_LABELS: tuple[tuple[str, str, str], ...] = (
    ("pause", "Pause / Resume", "F8"),
    ("pause_alt", "Pause / Resume (Alt)", "PAUSE"),
    ("step_1", "Step +1 Tick", "PERIOD"),
    ("step_10", "Step +10 Ticks", "COMMA"),
    ("step_60", "Step +60 Ticks", "SLASH"),
    ("speed_down", "Decrease Speed", "LBRACKET"),
    ("speed_up", "Increase Speed", "RBRACKET"),
    ("turbo", "Toggle Uncapped Turbo", "BACKSLASH"),
    ("hud_cycle", "Cycle HUD (Shift: Waypoint Overlay)", "F7"),
    ("overlay_toggle", "Toggle Waypoint Overlay", "INSERT"),
    ("hash_capture", "Capture SHA-256 Hash", "F9"),
    ("movie_mode", "Play/R+W (Shift: Start/Stop Rec)", "F10"),
    ("movie_save", "Save .rwtas (Shift: Reload)", "F11"),
    ("replay_export", "Export .replay (Shift: Live/Cancel)", "F12"),
    ("greenzone_rewind", "Rewind GZ (Shift: Rewind T0)", "BACK"),
    ("clear_staged", "Clear Staged Player Orders", "DELETE"),
    ("savestate_1", "Load Slot 1 (Shift: Save)", "F1"),
    ("savestate_2", "Load Slot 2 (Shift: Save)", "F2"),
    ("savestate_3", "Load Slot 3 (Shift: Save)", "F3"),
    ("savestate_4", "Load Slot 4 (Shift: Save)", "F4"),
    ("savestate_5", "Load Slot 5 (Shift: Save)", "F5"),
    ("savestate_6", "Load Slot 6 (Shift: Save)", "F6"),
)

HOTKEY_PRESETS: dict[str, dict[str, str]] = {
    "US": {k: default for k, _, default in HOTKEY_ACTION_LABELS},
    "QWERTZ": {
        **{k: default for k, _, default in HOTKEY_ACTION_LABELS},
        "speed_down": "MINUS",
        "speed_up": "EQUALS",
        "turbo": "BACKSLASH",
        "pause_alt": "END",
    },
    "AZERTY": {
        **{k: default for k, _, default in HOTKEY_ACTION_LABELS},
        "speed_down": "MINUS",
        "speed_up": "EQUALS",
        "turbo": "MULTIPLY",
        "pause_alt": "END",
    },
    "NORDIC": {
        **{k: default for k, _, default in HOTKEY_ACTION_LABELS},
        "speed_down": "MINUS",
        "speed_up": "EQUALS",
        "turbo": "BACKSLASH",
        "pause_alt": "END",
    },
    "LAPTOP": {
        **{k: default for k, _, default in HOTKEY_ACTION_LABELS},
        "pause": "F8",
        "pause_alt": "GRAVE",
        "speed_down": "MINUS",
        "speed_up": "EQUALS",
        "overlay_toggle": "HOME",
    },
    "NUMPAD": {
        **{k: default for k, _, default in HOTKEY_ACTION_LABELS},
        "pause_alt": "NUMPAD0",
        "step_1": "NUMPAD1",
        "step_10": "NUMPAD2",
        "step_60": "NUMPAD3",
        "speed_down": "SUBTRACT",
        "speed_up": "ADD",
        "turbo": "MULTIPLY",
        "overlay_toggle": "DIVIDE",
    },
}

KNOWN_LWJGL_KEYS: tuple[str, ...] = (
    "NONE",
    "F1", "F2", "F3", "F4", "F5", "F6", "F7", "F8", "F9", "F10", "F11", "F12",
    "PAUSE", "BACK", "DELETE", "INSERT", "HOME", "END", "PRIOR", "NEXT", "SCROLL",
    "PERIOD", "COMMA", "SLASH", "LBRACKET", "RBRACKET", "BACKSLASH",
    "MINUS", "EQUALS", "SEMICOLON", "APOSTROPHE", "GRAVE", "TAB", "SPACE",
    "NUMPAD0", "NUMPAD1", "NUMPAD2", "NUMPAD3", "NUMPAD4",
    "NUMPAD5", "NUMPAD6", "NUMPAD7", "NUMPAD8", "NUMPAD9",
    "ADD", "SUBTRACT", "MULTIPLY", "DIVIDE", "DECIMAL",
    "0", "1", "2", "3", "4", "5", "6", "7", "8", "9",
    "A", "B", "C", "D", "E", "F", "G", "H", "I", "J", "K", "L", "M",
    "N", "O", "P", "Q", "R", "S", "T", "U", "V", "W", "X", "Y", "Z",
)


def default_hotkeys_for_preset(preset: str) -> dict[str, str]:
    key = preset.strip().upper() if preset else "US"
    base = HOTKEY_PRESETS.get(key, HOTKEY_PRESETS["US"])
    return dict(base)


def normalize_ring_scope(scope: str | None) -> str:
    val = str(scope or "selected").strip().lower()
    if val in ("enemy", "enemies", "enemy_threats"):
        return "enemies"
    if val in ("all", "all_combat", "combat"):
        return "all_combat"
    return "selected"


def normalize_trail_scope(scope: str | None) -> str:
    val = str(scope or "selected").strip().lower()
    if val in ("player", "player_only"):
        return "player"
    if val == "all":
        return "all"
    return "selected"


@dataclass
class UserPreferences:
    """Persisted TAStudio UI preferences, recent paths, overlay toggles, and hotkeys."""

    window_geometry: str = "1220x780"
    window_maximized: bool = False
    active_tab: int = 0
    last_movie_dir: str = ""
    last_script_dir: str = ""
    recent_movies: list[str] = field(default_factory=list)
    auto_resync: bool = True
    mem_autorefresh: bool = True
    mem_player_only: bool = False
    mem_hide_trees: bool = True
    minimap_hide_trees: bool = True
    minimap_attack_rings: bool = False
    minimap_sight_rings: bool = False
    minimap_ring_scope: str = "selected"
    minimap_show_trails: bool = False
    minimap_show_hotspots: bool = True
    minimap_trail_scope: str = "selected"
    minimap_show_resources: bool = True
    minimap_show_ai_targets: bool = False
    minimap_show_astar_paths: bool = False
    hud_waypoint_overlay: bool = False
    hud_overlay_lookahead_ticks: int = 300
    hud_attack_range_rings: bool = False
    hud_sight_range_rings: bool = False
    hud_ring_scope: str = "selected"
    hud_astar_paths: bool = False
    hotkey_preset: str = "US"
    hotkeys: dict[str, str] = field(default_factory=lambda: default_hotkeys_for_preset("US"))

    def normalized(self) -> UserPreferences:
        preset = str(self.hotkey_preset or "US").strip().upper()
        if preset not in HOTKEY_PRESETS:
            preset = "US"
        merged_keys = default_hotkeys_for_preset(preset)
        if isinstance(self.hotkeys, dict):
            valid_actions = {k for k, _, _ in HOTKEY_ACTION_LABELS}
            for k, v in self.hotkeys.items():
                if k in valid_actions and isinstance(v, str) and v.strip():
                    merged_keys[k] = v.strip().upper()
        seen: set[str] = set()
        recent: list[str] = []
        for item in self.recent_movies or []:
            s = str(item).strip()
            if not s:
                continue
            low = s.lower()
            if low not in seen:
                seen.add(low)
                recent.append(s)
            if len(recent) >= MAX_RECENT_FILES:
                break
        lookahead = max(10, min(6000, int(self.hud_overlay_lookahead_ticks)))
        geom = str(self.window_geometry or "1220x780").strip() or "1220x780"
        return UserPreferences(
            window_geometry=geom,
            window_maximized=bool(self.window_maximized),
            active_tab=max(0, int(self.active_tab)),
            last_movie_dir=str(self.last_movie_dir or "").strip(),
            last_script_dir=str(self.last_script_dir or "").strip(),
            recent_movies=recent,
            auto_resync=bool(self.auto_resync),
            mem_autorefresh=bool(self.mem_autorefresh),
            mem_player_only=bool(self.mem_player_only),
            mem_hide_trees=bool(self.mem_hide_trees),
            minimap_hide_trees=bool(self.minimap_hide_trees),
            minimap_attack_rings=bool(self.minimap_attack_rings),
            minimap_sight_rings=bool(self.minimap_sight_rings),
            minimap_ring_scope=normalize_ring_scope(self.minimap_ring_scope),
            minimap_show_trails=bool(self.minimap_show_trails),
            minimap_show_hotspots=bool(self.minimap_show_hotspots),
            minimap_trail_scope=normalize_trail_scope(self.minimap_trail_scope),
            minimap_show_resources=bool(self.minimap_show_resources),
            minimap_show_ai_targets=bool(self.minimap_show_ai_targets),
            minimap_show_astar_paths=bool(self.minimap_show_astar_paths),
            hud_waypoint_overlay=bool(self.hud_waypoint_overlay),
            hud_overlay_lookahead_ticks=lookahead,
            hud_attack_range_rings=bool(self.hud_attack_range_rings),
            hud_sight_range_rings=bool(self.hud_sight_range_rings),
            hud_ring_scope=normalize_ring_scope(self.hud_ring_scope),
            hud_astar_paths=bool(self.hud_astar_paths),
            hotkey_preset=preset,
            hotkeys=merged_keys,
        )

    def add_recent_movie(self, movie_path: str | Path) -> None:
        raw = str(Path(movie_path).resolve())
        norm_new = raw.lower()
        updated = [raw] + [p for p in self.recent_movies if p.lower() != norm_new]
        self.recent_movies = updated[:MAX_RECENT_FILES]
        parent = str(Path(raw).parent)
        if parent:
            self.last_movie_dir = parent

    def to_dict(self) -> dict[str, Any]:
        return asdict(self.normalized())

    @classmethod
    def from_dict(cls, data: dict[str, Any]) -> UserPreferences:
        preset = str(data.get("hotkey_preset", "US"))
        raw_hotkeys = data.get("hotkeys")
        hotkeys = dict(raw_hotkeys) if isinstance(raw_hotkeys, dict) else default_hotkeys_for_preset(preset)
        raw_recent = data.get("recent_movies")
        recent = [str(x) for x in raw_recent] if isinstance(raw_recent, list) else []
        return cls(
            window_geometry=str(data.get("window_geometry", "1220x780")),
            window_maximized=bool(data.get("window_maximized", False)),
            active_tab=int(data.get("active_tab", 0)),
            last_movie_dir=str(data.get("last_movie_dir", "")),
            last_script_dir=str(data.get("last_script_dir", "")),
            recent_movies=recent,
            auto_resync=bool(data.get("auto_resync", True)),
            mem_autorefresh=bool(data.get("mem_autorefresh", True)),
            mem_player_only=bool(data.get("mem_player_only", False)),
            mem_hide_trees=bool(data.get("mem_hide_trees", True)),
            minimap_hide_trees=bool(data.get("minimap_hide_trees", True)),
            minimap_attack_rings=bool(data.get("minimap_attack_rings", False)),
            minimap_sight_rings=bool(data.get("minimap_sight_rings", False)),
            minimap_ring_scope=normalize_ring_scope(str(data.get("minimap_ring_scope", "selected"))),
            minimap_show_trails=bool(data.get("minimap_show_trails", False)),
            minimap_show_hotspots=bool(data.get("minimap_show_hotspots", True)),
            minimap_trail_scope=normalize_trail_scope(str(data.get("minimap_trail_scope", "selected"))),
            minimap_show_resources=bool(data.get("minimap_show_resources", True)),
            minimap_show_ai_targets=bool(data.get("minimap_show_ai_targets", False)),
            minimap_show_astar_paths=bool(data.get("minimap_show_astar_paths", False)),
            hud_waypoint_overlay=bool(data.get("hud_waypoint_overlay", False)),
            hud_overlay_lookahead_ticks=int(data.get("hud_overlay_lookahead_ticks", 300)),
            hud_attack_range_rings=bool(data.get("hud_attack_range_rings", False)),
            hud_sight_range_rings=bool(data.get("hud_sight_range_rings", False)),
            hud_ring_scope=normalize_ring_scope(str(data.get("hud_ring_scope", "selected"))),
            hud_astar_paths=bool(data.get("hud_astar_paths", False)),
            hotkey_preset=preset,
            hotkeys=hotkeys,
        ).normalized()


def default_preferences_path(base_dir: Path | None = None) -> Path:
    root = Path(base_dir) if base_dir is not None else resolve_base_dir()
    return root / PREFERENCES_FILENAME


def default_hotkeys_path(base_dir: Path | None = None) -> Path:
    root = Path(base_dir) if base_dir is not None else resolve_base_dir()
    return root / HOTKEYS_FILENAME


def _assert_outside_steam_dir(target: Path, steam_rw_dir: str = "") -> None:
    resolved = target.resolve()
    norm = str(resolved).replace("\\", "/").lower()
    if "/steamapps/common/rusted warfare/" in norm or norm.endswith("/steamapps/common/rusted warfare"):
        raise ValueError("Refused to write RW-TAS config inside the read-only Steam Rusted Warfare directory.")
    if steam_rw_dir and is_valid_rw_install_dir(steam_rw_dir):
        if _is_inside_dir(resolved, Path(steam_rw_dir)):
            raise ValueError("Refused to write RW-TAS config inside the read-only Steam Rusted Warfare directory.")


def load_user_preferences(path: Path | None = None) -> UserPreferences:
    cfg_path = path if path is not None else default_preferences_path()
    if cfg_path.is_file():
        try:
            raw = json.loads(cfg_path.read_text(encoding="utf-8"))
            if isinstance(raw, dict):
                return UserPreferences.from_dict(raw)
        except (OSError, ValueError, TypeError):
            pass
    return UserPreferences().normalized()


def save_user_preferences(
    prefs: UserPreferences,
    path: Path | None = None,
    *,
    steam_rw_dir: str = "",
) -> Path:
    cfg_path = (path if path is not None else default_preferences_path()).resolve()
    _assert_outside_steam_dir(cfg_path, steam_rw_dir=steam_rw_dir)
    norm = prefs.normalized()
    cfg_path.parent.mkdir(parents=True, exist_ok=True)
    cfg_path.write_text(json.dumps(norm.to_dict(), indent=2) + "\n", encoding="utf-8")
    return cfg_path


def write_hotkeys_properties(
    prefs: UserPreferences,
    path: Path | None = None,
    *,
    steam_rw_dir: str = "",
) -> Path:
    """Writes `rwtas-hotkeys.properties` readable directly by the Java agent at launch."""
    hk_path = (path if path is not None else default_hotkeys_path()).resolve()
    _assert_outside_steam_dir(hk_path, steam_rw_dir=steam_rw_dir)
    norm = prefs.normalized()
    lines = [
        "# RW-TAS Configurable Hotkeys (LWJGL / Slick2D key names or scan codes)",
        "# Presets: US, QWERTZ, AZERTY, NORDIC, LAPTOP, NUMPAD",
        f"preset={norm.hotkey_preset}",
    ]
    for action_key, _, _ in HOTKEY_ACTION_LABELS:
        val = norm.hotkeys.get(action_key, "NONE")
        lines.append(f"{action_key}={val}")
    hk_path.parent.mkdir(parents=True, exist_ok=True)
    hk_path.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return hk_path
