"""Path-scrubbed Diagnostic Bundle exporter for RW-TAS bug reports (v1.1.1).

Zero third-party dependencies (pure Python 3.10+ stdlib).
Collects environment metadata, live HookHealth/state summary (when connected),
scrubbed `rw-tas.log`, scrubbed Python companion `tastudio.log`, and scrubbed local
preferences/hotkeys into a single ZIP archive.
Strictly refuses to write inside Steam's read-only Rusted Warfare directory and never
includes any Steam files, `.rwtas` runs, `.replay` exports, or credentials.
"""

from __future__ import annotations

import datetime
import json
import platform
import re
import sys
import zipfile
from collections.abc import Sequence
from dataclasses import dataclass
from pathlib import Path
from typing import Any

from .launcher import LauncherConfig, find_agent_jar, is_valid_rw_install_dir, resolve_base_dir
from .logging_setup import default_companion_log_path, get_active_log_path
from .preferences import (
    UserPreferences,
    _assert_outside_steam_dir,
    default_hotkeys_path,
    default_preferences_path,
)

DEFAULT_MAX_LOG_BYTES = 2 * 1024 * 1024  # 2 MiB tail cap

_WIN_USER_PATH_RE = re.compile(r"(?i)([A-Z]:[\\/]+Users[\\/]+)([^\\/\s\"']+)")
_MAC_USER_PATH_RE = re.compile(r"(/Users/)([^/\s\"']+)")
_LINUX_USER_PATH_RE = re.compile(r"(/home/)([^/\s\"']+)")


@dataclass(frozen=True)
class DiagnosticBundleResult:
    """Summary returned after successfully exporting a diagnostic ZIP archive."""

    output_path: Path
    included_files: tuple[str, ...]
    total_bytes: int
    log_truncated: bool = False


def scrub_sensitive_text(
    text: str,
    *,
    steam_rw_dir: str = "",
    extra_paths: Sequence[str | Path] = (),
) -> str:
    """Anonymizes local user home directories and Steam install paths in text output."""
    if not text:
        return text

    out = text

    # Replace explicit Steam RW dir first (both backslash and forward-slash forms)
    if steam_rw_dir:
        raw_steam = str(steam_rw_dir).strip().rstrip("\\/")
        if raw_steam:
            for variant in _path_variants(raw_steam):
                out = _replace_case_insensitive_on_windows(out, variant, "<STEAM_RW_DIR>")

    # Replace user home directory and any caller-supplied paths
    home_variants = _path_variants(str(Path.home()))
    for variant in home_variants:
        out = _replace_case_insensitive_on_windows(out, variant, "<USER_HOME>")

    for extra in extra_paths:
        raw_extra = str(extra).strip().rstrip("\\/")
        if not raw_extra:
            continue
        for variant in _path_variants(raw_extra):
            out = _replace_case_insensitive_on_windows(out, variant, "<LOCAL_PATH>")

    # Catch any remaining Windows/macOS/Linux user-profile path segments
    out = _WIN_USER_PATH_RE.sub("<USER_HOME>", out)
    out = _MAC_USER_PATH_RE.sub("<USER_HOME>", out)
    out = _LINUX_USER_PATH_RE.sub("<USER_HOME>", out)
    return out


def scrub_sensitive_data(
    value: Any,
    *,
    steam_rw_dir: str = "",
    extra_paths: Sequence[str | Path] = (),
) -> Any:
    """Recursively scrubs strings inside JSON-serializable dicts/lists."""
    if isinstance(value, str):
        return scrub_sensitive_text(value, steam_rw_dir=steam_rw_dir, extra_paths=extra_paths)
    if isinstance(value, dict):
        return {
            str(k): scrub_sensitive_data(v, steam_rw_dir=steam_rw_dir, extra_paths=extra_paths)
            for k, v in value.items()
        }
    if isinstance(value, list):
        return [scrub_sensitive_data(v, steam_rw_dir=steam_rw_dir, extra_paths=extra_paths) for v in value]
    if isinstance(value, tuple):
        return [scrub_sensitive_data(v, steam_rw_dir=steam_rw_dir, extra_paths=extra_paths) for v in value]
    return value


def _path_variants(raw_path: str) -> list[str]:
    cleaned = raw_path.strip().rstrip("\\/")
    if not cleaned:
        return []
    variants: list[str] = []
    candidates = (
        cleaned,
        cleaned.replace("\\", "/"),
        cleaned.replace("/", "\\"),
        cleaned.replace("\\", "\\\\"),
    )
    for cand in candidates:
        if cand and cand not in variants:
            variants.append(cand)
    variants.sort(key=len, reverse=True)
    return variants


def _replace_case_insensitive_on_windows(text: str, needle: str, replacement: str) -> str:
    if not needle:
        return text
    if sys.platform == "win32":
        return re.sub(re.escape(needle), lambda _m: replacement, text, flags=re.IGNORECASE)
    return text.replace(needle, replacement)


def _read_scrubbed_log_tail(
    log_path: Path,
    *,
    steam_rw_dir: str,
    max_bytes: int,
) -> tuple[str, bool]:
    raw_bytes = log_path.read_bytes()
    truncated = False
    if max_bytes > 0 and len(raw_bytes) > max_bytes:
        raw_bytes = raw_bytes[-max_bytes:]
        truncated = True
    decoded = raw_bytes.decode("utf-8", errors="replace")
    if truncated:
        first_nl = decoded.find("\n")
        if 0 <= first_nl < 4096:
            decoded = decoded[first_nl + 1 :]
        decoded = f"[... truncated to last {max_bytes:,} bytes ...]\n" + decoded
    return scrub_sensitive_text(decoded, steam_rw_dir=steam_rw_dir), truncated


def build_environment_snapshot(
    *,
    launcher_config: LauncherConfig | None = None,
    user_prefs: UserPreferences | None = None,
    latest_state: dict[str, Any] | None = None,
    connected: bool = False,
    tcl_version: str = "",
    tk_version: str = "",
) -> dict[str, Any]:
    """Builds a JSON-serializable, path-scrubbed diagnostic snapshot of the local runtime."""
    steam_dir = launcher_config.steam_rw_dir if launcher_config is not None else ""
    jar = find_agent_jar()
    launcher_summary: dict[str, Any] = {}
    if launcher_config is not None:
        cfg = launcher_config.normalized()
        launcher_summary = {
            "arch": cfg.arch,
            "width": cfg.width,
            "height": cfg.height,
            "startPaused": cfg.start_paused,
            "noSound": cfg.no_sound,
            "autoDismissBriefing": cfg.auto_dismiss_briefing,
            "ipcPort": cfg.ipc_port,
            "maxHeapMb": cfg.max_heap_mb,
            "steamRwDirConfigured": bool(cfg.steam_rw_dir.strip()),
            "steamRwDirValid": is_valid_rw_install_dir(cfg.steam_rw_dir),
        }

    live_summary: dict[str, Any] = {"connected": bool(connected)}
    if isinstance(latest_state, dict) and latest_state:
        movie_info = latest_state.get("movie")
        gz_info = latest_state.get("greenzone")
        live_summary.update(
            {
                "inMatch": bool(latest_state.get("inMatch", False)),
                "multiplayerLocked": bool(latest_state.get("multiplayerLocked", False)),
                "tick": latest_state.get("tick"),
                "igtMs": latest_state.get("igtMs"),
                "mode": latest_state.get("mode"),
                "speedLabel": latest_state.get("speedLabel"),
                "mapName": latest_state.get("mapName"),
                "seed": latest_state.get("seed"),
                "victory": latest_state.get("victory"),
                "defeat": latest_state.get("defeat"),
                "health": latest_state.get("health"),
                "overlay": latest_state.get("overlay"),
                "movie": {
                    "mode": movie_info.get("mode"),
                    "commandCount": movie_info.get("commandCount"),
                    "rerecordCount": movie_info.get("rerecordCount"),
                }
                if isinstance(movie_info, dict)
                else None,
                "greenzone": {
                    "size": gz_info.get("size"),
                    "totalBytes": gz_info.get("totalBytes"),
                    "avgSaveMs": gz_info.get("avgSaveMs"),
                    "avgLoadMs": gz_info.get("avgLoadMs"),
                }
                if isinstance(gz_info, dict)
                else None,
            }
        )

    prefs_summary: dict[str, Any] | None = None
    if user_prefs is not None:
        norm = user_prefs.normalized()
        prefs_summary = {
            "hotkeyPreset": norm.hotkey_preset,
            "autoResync": norm.auto_resync,
            "memAutorefresh": norm.mem_autorefresh,
            "memPlayerOnly": norm.mem_player_only,
            "memHideTrees": norm.mem_hide_trees,
            "minimapHideTrees": norm.minimap_hide_trees,
            "hudWaypointOverlay": norm.hud_waypoint_overlay,
            "hudOverlayLookaheadTicks": norm.hud_overlay_lookahead_ticks,
            "windowGeometry": norm.window_geometry,
            "windowMaximized": norm.window_maximized,
            "recentMoviesCount": len(norm.recent_movies),
        }

    snapshot: dict[str, Any] = {
        "generatedUtc": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "platform": {
            "system": platform.system(),
            "release": platform.release(),
            "version": platform.version(),
            "machine": platform.machine(),
            "pythonVersion": platform.python_version(),
            "pythonImplementation": platform.python_implementation(),
            "tclVersion": tcl_version,
            "tkVersion": tk_version,
        },
        "agentJar": {
            "found": jar is not None,
            "filename": jar.name if jar is not None else "",
            "sizeBytes": jar.stat().st_size if jar is not None and jar.is_file() else 0,
        },
        "launcher": launcher_summary,
        "preferences": prefs_summary,
        "liveAgent": live_summary,
    }
    return scrub_sensitive_data(snapshot, steam_rw_dir=steam_dir)


def default_diagnostic_filename() -> str:
    stamp = datetime.datetime.now(datetime.timezone.utc).strftime("%Y%m%d-%H%M%S")
    return f"rwtas-diagnostics-{stamp}.zip"


def export_diagnostic_bundle(
    output_zip: str | Path,
    *,
    base_dir: Path | None = None,
    launcher_config: LauncherConfig | None = None,
    user_prefs: UserPreferences | None = None,
    latest_state: dict[str, Any] | None = None,
    connected: bool = False,
    log_file: Path | None = None,
    companion_log_file: Path | None = None,
    preferences_file: Path | None = None,
    hotkeys_file: Path | None = None,
    max_log_bytes: int = DEFAULT_MAX_LOG_BYTES,
    tcl_version: str = "",
    tk_version: str = "",
) -> DiagnosticBundleResult:
    """Exports a scrubbed, self-contained ZIP archive for community bug reports."""
    steam_dir = launcher_config.steam_rw_dir if launcher_config is not None else ""
    target = Path(output_zip).resolve()
    _assert_outside_steam_dir(target, steam_rw_dir=steam_dir)
    target.parent.mkdir(parents=True, exist_ok=True)

    root = Path(base_dir).resolve() if base_dir is not None else resolve_base_dir()
    resolved_log = log_file if log_file is not None else (root / "logs" / "rw-tas.log")
    if companion_log_file is not None:
        resolved_companion_log: Path | None = Path(companion_log_file)
    else:
        default_comp = default_companion_log_path(root)
        if default_comp.is_file():
            resolved_companion_log = default_comp
        elif base_dir is None:
            resolved_companion_log = get_active_log_path()
        else:
            resolved_companion_log = None
    resolved_prefs = preferences_file if preferences_file is not None else default_preferences_path(root)
    resolved_hotkeys = hotkeys_file if hotkeys_file is not None else default_hotkeys_path(root)

    env_snapshot = build_environment_snapshot(
        launcher_config=launcher_config,
        user_prefs=user_prefs,
        latest_state=latest_state,
        connected=connected,
        tcl_version=tcl_version,
        tk_version=tk_version,
    )

    included: list[str] = []
    log_truncated = False
    tmp_path = target.with_name(target.name + ".tmp")

    try:
        with zipfile.ZipFile(tmp_path, mode="w", compression=zipfile.ZIP_DEFLATED) as zf:
            env_json = json.dumps(env_snapshot, indent=2) + "\n"
            zf.writestr("environment.json", env_json.encode("utf-8"))
            included.append("environment.json")

            if resolved_log.is_file():
                scrubbed_log, agent_log_truncated = _read_scrubbed_log_tail(
                    resolved_log, steam_rw_dir=steam_dir, max_bytes=max_log_bytes
                )
                log_truncated = log_truncated or agent_log_truncated
                zf.writestr("logs/rw-tas.log", scrubbed_log.encode("utf-8"))
                included.append("logs/rw-tas.log")

            if resolved_companion_log is not None and resolved_companion_log.is_file():
                scrubbed_comp_log, comp_log_truncated = _read_scrubbed_log_tail(
                    resolved_companion_log, steam_rw_dir=steam_dir, max_bytes=max_log_bytes
                )
                log_truncated = log_truncated or comp_log_truncated
                zf.writestr("logs/tastudio.log", scrubbed_comp_log.encode("utf-8"))
                included.append("logs/tastudio.log")

            if resolved_prefs.is_file():
                try:
                    raw_prefs = json.loads(resolved_prefs.read_text(encoding="utf-8"))
                    if isinstance(raw_prefs, dict):
                        scrubbed_prefs = scrub_sensitive_data(raw_prefs, steam_rw_dir=steam_dir)
                        zf.writestr(
                            "config/rwtas-preferences.json",
                            (json.dumps(scrubbed_prefs, indent=2) + "\n").encode("utf-8"),
                        )
                        included.append("config/rwtas-preferences.json")
                except (OSError, ValueError):
                    pass

            if resolved_hotkeys.is_file():
                try:
                    raw_hk = resolved_hotkeys.read_text(encoding="utf-8", errors="replace")
                    scrubbed_hk = scrub_sensitive_text(raw_hk, steam_rw_dir=steam_dir)
                    zf.writestr("config/rwtas-hotkeys.properties", scrubbed_hk.encode("utf-8"))
                    included.append("config/rwtas-hotkeys.properties")
                except OSError:
                    pass

            readme = (
                "RW-TAS Diagnostic Bundle\n"
                "========================\n"
                "Generated for bug reports and troubleshooting.\n"
                "- Personal user home paths and Steam install paths have been automatically scrubbed.\n"
                "- Contains NO Steam game files, NO .rwtas movies, NO .replay files, and NO credentials.\n"
                f"- Included entries: {', '.join(included)}\n"
            )
            zf.writestr("README.txt", readme.encode("utf-8"))
            included.insert(0, "README.txt")

        tmp_path.replace(target)
    except Exception:
        try:
            if tmp_path.exists():
                tmp_path.unlink()
        except OSError:
            pass
        raise

    return DiagnosticBundleResult(
        output_path=target,
        included_files=tuple(included),
        total_bytes=target.stat().st_size,
        log_truncated=log_truncated,
    )
