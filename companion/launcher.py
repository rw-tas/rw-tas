"""One-click Rusted Warfare launcher, Steam library auto-detection, and local settings.

Zero third-party dependencies (pure Python 3.10+ stdlib).
Strictly preserves the read-only Steam game directory invariant: all logs, runs,
and launcher preferences are written inside the RW-TAS directory, never inside Steam.
"""

from __future__ import annotations

import json
import re
import subprocess
import sys
from collections.abc import Sequence
from dataclasses import asdict, dataclass
from pathlib import Path
from typing import Any

RW_APP_FOLDER_NAME = "Rusted Warfare"
DEFAULT_IPC_PORT = 43980
SETTINGS_FILENAME = "rwtas-launcher.json"

_COMMON_STEAM_ROOTS: tuple[Path, ...] = (
    Path(r"C:\Program Files (x86)\Steam"),
    Path(r"C:\Program Files\Steam"),
    Path(r"D:\Steam"),
    Path(r"D:\SteamLibrary"),
    Path(r"E:\Steam"),
    Path(r"E:\SteamLibrary"),
)

_VDF_PATH_RE = re.compile(r'"(?:path|\d+)"\s+"([^"]+)"', re.IGNORECASE)


@dataclass
class LauncherConfig:
    """User-configurable settings for launching Steam Rusted Warfare with RW-TAS."""

    steam_rw_dir: str = ""
    arch: str = "64"
    width: int = 1280
    height: int = 720
    start_paused: bool = True
    no_sound: bool = False
    auto_dismiss_briefing: bool = False
    ipc_port: int = DEFAULT_IPC_PORT
    max_heap_mb: int | None = None

    def normalized(self) -> LauncherConfig:
        arch = "32" if str(self.arch).strip() == "32" else "64"
        width = max(320, min(7680, int(self.width)))
        height = max(240, min(4320, int(self.height)))
        ipc_port = max(1024, min(65535, int(self.ipc_port)))
        heap: int | None = None
        if self.max_heap_mb is not None and int(self.max_heap_mb) > 0:
            heap = max(256, min(16384, int(self.max_heap_mb)))
        return LauncherConfig(
            steam_rw_dir=str(self.steam_rw_dir).strip(),
            arch=arch,
            width=width,
            height=height,
            start_paused=bool(self.start_paused),
            no_sound=bool(self.no_sound),
            auto_dismiss_briefing=bool(self.auto_dismiss_briefing),
            ipc_port=ipc_port,
            max_heap_mb=heap,
        )

    def to_dict(self) -> dict[str, Any]:
        return asdict(self.normalized())

    @classmethod
    def from_dict(cls, data: dict[str, Any]) -> LauncherConfig:
        raw_heap = data.get("max_heap_mb")
        heap = int(raw_heap) if isinstance(raw_heap, int) and raw_heap > 0 else None
        return cls(
            steam_rw_dir=str(data.get("steam_rw_dir", "")),
            arch=str(data.get("arch", "64")),
            width=int(data.get("width", 1280)),
            height=int(data.get("height", 720)),
            start_paused=bool(data.get("start_paused", True)),
            no_sound=bool(data.get("no_sound", False)),
            auto_dismiss_briefing=bool(data.get("auto_dismiss_briefing", False)),
            ipc_port=int(data.get("ipc_port", DEFAULT_IPC_PORT)),
            max_heap_mb=heap,
        ).normalized()


def resolve_base_dir() -> Path:
    """Returns the RW-TAS project or portable bundle root directory."""
    return Path(__file__).resolve().parent.parent


def is_valid_rw_install_dir(path: Path | str) -> bool:
    """Returns True if `path` looks like a legitimate local Steam Rusted Warfare directory."""
    if not path:
        return False
    p = Path(path)
    return p.is_dir() and (p / "game-lib.jar").is_file() and (p / "libs").is_dir()


def _is_inside_dir(candidate: Path, parent: Path) -> bool:
    try:
        candidate.resolve().relative_to(parent.resolve())
        return True
    except ValueError:
        return False


def parse_steam_library_folders_vdf(vdf_text: str) -> list[Path]:
    """Extracts Steam library root paths from Valve `libraryfolders.vdf` text.

    Supports both modern Steam format (`"path" "D:\\\\SteamLibrary"`) and legacy
    numbered format (`"1" "D:\\\\SteamLibrary"`).
    """
    seen: set[str] = set()
    roots: list[Path] = []
    for match in _VDF_PATH_RE.finditer(vdf_text):
        raw = match.group(1).replace("\\\\", "\\").strip()
        if not raw or (":\\" not in raw and not raw.startswith("/")):
            continue
        key = raw.lower().rstrip("\\/")
        if key not in seen:
            seen.add(key)
            roots.append(Path(raw))
    return roots


def query_windows_steam_path() -> Path | None:
    """Queries the Windows Registry for Steam's installation directory (returns None if unavailable)."""
    if sys.platform != "win32":
        return None
    try:
        import winreg
    except ImportError:
        return None

    candidates = (
        (winreg.HKEY_CURRENT_USER, r"Software\Valve\Steam", "SteamPath"),
        (winreg.HKEY_CURRENT_USER, r"Software\Valve\Steam", "SteamExe"),
        (winreg.HKEY_LOCAL_MACHINE, r"SOFTWARE\WOW6432Node\Valve\Steam", "InstallPath"),
        (winreg.HKEY_LOCAL_MACHINE, r"SOFTWARE\Valve\Steam", "InstallPath"),
    )
    for hive, subkey, value_name in candidates:
        try:
            with winreg.OpenKey(hive, subkey) as key:
                val, _ = winreg.QueryValueEx(key, value_name)
                if isinstance(val, str) and val.strip():
                    p = Path(val.strip())
                    if value_name.lower() == "steamexe":
                        p = p.parent
                    if p.is_dir():
                        return p
        except OSError:
            continue
    return None


def _collect_library_roots(steam_roots: Sequence[Path]) -> list[Path]:
    seen: set[str] = set()
    ordered: list[Path] = []

    def _add(p: Path) -> None:
        key = str(p).lower().rstrip("\\/")
        if key and key not in seen:
            seen.add(key)
            ordered.append(p)

    for root in steam_roots:
        _add(root)
        for vdf_rel in (Path("steamapps") / "libraryfolders.vdf", Path("config") / "libraryfolders.vdf"):
            vdf_file = root / vdf_rel
            if vdf_file.is_file():
                try:
                    text = vdf_file.read_text(encoding="utf-8", errors="replace")
                except OSError:
                    continue
                for lib in parse_steam_library_folders_vdf(text):
                    _add(lib)
    return ordered


def detect_steam_rw_dirs(
    steam_root: Path | None = None,
    extra_roots: Sequence[Path] = (),
    include_defaults: bool = True,
) -> list[Path]:
    """Auto-detects valid Steam Rusted Warfare install directories across all Steam libraries."""
    seed_roots: list[Path] = []
    if steam_root is not None:
        seed_roots.append(Path(steam_root))
    if include_defaults:
        reg_root = query_windows_steam_path()
        if reg_root is not None:
            seed_roots.append(reg_root)
        seed_roots.extend(_COMMON_STEAM_ROOTS)
    seed_roots.extend(Path(r) for r in extra_roots)

    found: list[Path] = []
    seen: set[str] = set()
    for lib_root in _collect_library_roots(seed_roots):
        for candidate in (lib_root / "steamapps" / "common" / RW_APP_FOLDER_NAME, lib_root):
            if is_valid_rw_install_dir(candidate):
                key = str(candidate.resolve()).lower()
                if key not in seen:
                    seen.add(key)
                    found.append(candidate.resolve())
    return found


def detect_steam_rw_dir(
    steam_root: Path | None = None,
    extra_roots: Sequence[Path] = (),
    include_defaults: bool = True,
) -> Path | None:
    """Returns the first detected valid Steam Rusted Warfare install directory, or None."""
    dirs = detect_steam_rw_dirs(
        steam_root=steam_root,
        extra_roots=extra_roots,
        include_defaults=include_defaults,
    )
    return dirs[0] if dirs else None


def find_agent_jar(base_dir: Path | None = None) -> Path | None:
    """Locates `rw-tas-agent.jar` in either a Portable/Lite ZIP bundle or a dev Gradle checkout."""
    root = Path(base_dir) if base_dir is not None else resolve_base_dir()
    candidates = (
        root / "rw-tas-agent.jar",
        root / "agent" / "rw-tas-agent.jar",
        root / "agent" / "build" / "libs" / "rw-tas-agent.jar",
    )
    for cand in candidates:
        if cand.is_file():
            return cand.resolve()
    return None


def resolve_rw_java_executable(steam_rw_dir: Path, arch: str) -> Path:
    """Resolves RW's bundled 64-bit (`jvm64`) or 32-bit (`jvm`) Java executable."""
    sub = "jvm" if str(arch).strip() == "32" else "jvm64"
    return Path(steam_rw_dir) / sub / "bin" / "java.exe"


def default_settings_path(base_dir: Path | None = None) -> Path:
    root = Path(base_dir) if base_dir is not None else resolve_base_dir()
    return root / SETTINGS_FILENAME


def load_launcher_config(path: Path | None = None, auto_detect: bool = True) -> LauncherConfig:
    """Loads saved launcher settings, filling `steam_rw_dir` via Steam auto-detect when missing."""
    cfg_path = path if path is not None else default_settings_path()
    cfg = LauncherConfig()
    if cfg_path.is_file():
        try:
            raw = json.loads(cfg_path.read_text(encoding="utf-8"))
            if isinstance(raw, dict):
                cfg = LauncherConfig.from_dict(raw)
        except (OSError, ValueError, TypeError):
            cfg = LauncherConfig()
    if auto_detect and not is_valid_rw_install_dir(cfg.steam_rw_dir):
        detected = detect_steam_rw_dir()
        if detected is not None:
            cfg.steam_rw_dir = str(detected)
    return cfg.normalized()


def save_launcher_config(config: LauncherConfig, path: Path | None = None) -> Path:
    """Persists launcher settings to JSON (refusing to write inside any Steam RW install directory)."""
    cfg_path = (path if path is not None else default_settings_path()).resolve()
    norm = config.normalized()
    if norm.steam_rw_dir and is_valid_rw_install_dir(norm.steam_rw_dir):
        rw_dir = Path(norm.steam_rw_dir)
        if _is_inside_dir(cfg_path, rw_dir):
            raise ValueError("Refused to save RW-TAS launcher settings inside the read-only Steam RW directory.")
    cfg_path.parent.mkdir(parents=True, exist_ok=True)
    cfg_path.write_text(json.dumps(norm.to_dict(), indent=2) + "\n", encoding="utf-8")
    return cfg_path


def build_launch_command(
    config: LauncherConfig,
    *,
    agent_jar: Path | None = None,
    base_dir: Path | None = None,
) -> tuple[list[str], Path]:
    """Constructs the exact zero-patch `-javaagent` command line and working directory for RW 1.15."""
    cfg = config.normalized()
    rw_dir = Path(cfg.steam_rw_dir)
    if not is_valid_rw_install_dir(rw_dir):
        raise FileNotFoundError(
            "Valid Steam Rusted Warfare directory not found. Select the folder containing game-lib.jar."
        )
    rw_dir = rw_dir.resolve()

    root = (Path(base_dir) if base_dir is not None else resolve_base_dir()).resolve()
    if _is_inside_dir(root, rw_dir):
        raise ValueError("RW-TAS base directory must not be inside the read-only Steam Rusted Warfare directory.")

    jar = agent_jar.resolve() if agent_jar is not None else find_agent_jar(root)
    if jar is None or not jar.is_file():
        raise FileNotFoundError(
            "rw-tas-agent.jar not found. Build it with '.\\gradlew.bat :agent:shadowJar' "
            "or run from an extracted RW-TAS release folder."
        )

    java_exe = resolve_rw_java_executable(rw_dir, cfg.arch)
    if not java_exe.is_file():
        raise FileNotFoundError(
            f"Bundled {cfg.arch}-bit RW Java executable not found at: {java_exe}"
        )

    logs_dir = root / "logs"
    runs_dir = root / "runs"
    log_file = logs_dir / "rw-tas.log"

    argv: list[str] = [str(java_exe)]
    if cfg.arch == "32":
        heap_mb = cfg.max_heap_mb if cfg.max_heap_mb is not None else 700
        argv.append("-Djava.net.preferIPv4Stack=true")
        argv.append(f"-Xmx{heap_mb}M")
    else:
        heap_mb = cfg.max_heap_mb if cfg.max_heap_mb is not None else 1500
        argv.append(f"-Xmx{heap_mb}M")

    argv.extend(
        [
            "-Dfile.encoding=UTF-8",
            "-Djava.library.path=.",
            f"-javaagent:{jar}",
            f"-Drwtas.logFile={log_file}",
            f"-Drwtas.runsDir={runs_dir}",
            f"-Drwtas.ipcPort={cfg.ipc_port}",
        ]
    )
    if cfg.start_paused:
        argv.append("-Drwtas.startPaused=true")
    if cfg.auto_dismiss_briefing:
        argv.append("-Drwtas.autoDismissBriefing=true")

    argv.extend(
        [
            "-cp",
            "game-lib.jar;libs/*",
            "com.corrodinggames.rts.java.Main",
            "-width",
            str(cfg.width),
            "-height",
            str(cfg.height),
        ]
    )
    if cfg.no_sound:
        argv.extend(["-nosound", "-nomusic"])
    return argv, rw_dir


def launch_rusted_warfare(
    config: LauncherConfig,
    *,
    agent_jar: Path | None = None,
    base_dir: Path | None = None,
) -> subprocess.Popen[bytes]:
    """Launches Steam Rusted Warfare with the RW-TAS JVM agent attached cleanly in memory."""
    root = (Path(base_dir) if base_dir is not None else resolve_base_dir()).resolve()
    argv, rw_dir = build_launch_command(config, agent_jar=agent_jar, base_dir=root)
    (root / "logs").mkdir(parents=True, exist_ok=True)
    (root / "runs").mkdir(parents=True, exist_ok=True)

    creationflags = 0
    if sys.platform == "win32":
        creationflags = getattr(subprocess, "CREATE_NO_WINDOW", 0)

    return subprocess.Popen(
        argv,
        cwd=str(rw_dir),
        creationflags=creationflags,
    )
