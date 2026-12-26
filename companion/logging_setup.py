"""Rotating file logger for the Python RW-TAS companion (v1.3.2).

Zero third-party dependencies — pure Python 3.10+ stdlib.
Strictly enforces the read-only Steam game directory boundary: refuses writing log
files anywhere inside a Steam / `steamapps` path, falling back to a safe temporary
directory or `logging.NullHandler`.
"""

from __future__ import annotations

import logging
import logging.handlers
import tempfile
import threading
from pathlib import Path

from .launcher import _is_inside_dir, resolve_base_dir

COMPANION_LOGGER_NAME = "rwtas.companion"
DEFAULT_LOG_FILENAME = "tastudio.log"
DEFAULT_MAX_LOG_BYTES = 1 * 1024 * 1024  # 1 MiB
DEFAULT_BACKUP_COUNT = 3

_LOG_FORMAT = "%(asctime)s [%(levelname)s] [%(threadName)s] %(name)s: %(message)s"
_LOCK = threading.Lock()
_ACTIVE_LOG_PATH: Path | None = None


def is_steam_or_steamapps_path(path: Path | str, *, steam_rw_dir: str = "") -> bool:
    """Returns True if `path` lies inside any Steam / `steamapps` / Rusted Warfare directory."""
    resolved = Path(path).resolve()
    norm = str(resolved).replace("\\", "/").lower()
    parts_lower = {part.lower() for part in resolved.parts}
    if "steamapps" in parts_lower or "steam" in parts_lower or "steamlibrary" in parts_lower:
        return True
    if "/steamapps/" in norm or norm.endswith("/steamapps"):
        return True
    if "/rusted warfare/" in norm or norm.endswith("/rusted warfare"):
        return True
    raw_steam = str(steam_rw_dir or "").strip()
    if raw_steam:
        try:
            if _is_inside_dir(resolved, Path(raw_steam)):
                return True
        except OSError:
            pass
    return False


def default_companion_log_path(base_dir: Path | None = None) -> Path:
    """Returns `<base_dir>/logs/tastudio.log`."""
    root = Path(base_dir).resolve() if base_dir is not None else resolve_base_dir().resolve()
    return root / "logs" / DEFAULT_LOG_FILENAME


def resolve_safe_log_path(
    log_path: Path | str | None = None,
    *,
    base_dir: Path | None = None,
    steam_rw_dir: str = "",
    fallback_dir: Path | str | None = None,
) -> tuple[Path | None, bool]:
    """Resolves a writable companion log path guaranteed to be outside Steam/`steamapps`.

    Returns `(resolved_path_or_none, refused_steam)`. When `log_path` points into any
    Steam/`steamapps` path, falls back to `fallback_dir` (or OS tempdir `/rw-tas-logs`),
    or returns `(None, True)` if even the fallback is inside Steam.
    """
    candidate = Path(log_path) if log_path is not None else default_companion_log_path(base_dir)
    if not is_steam_or_steamapps_path(candidate, steam_rw_dir=steam_rw_dir):
        return candidate.resolve(), False

    fb_root = Path(fallback_dir) if fallback_dir is not None else (Path(tempfile.gettempdir()) / "rw-tas-logs")
    fb_target = fb_root / DEFAULT_LOG_FILENAME
    if is_steam_or_steamapps_path(fb_target, steam_rw_dir=steam_rw_dir):
        return None, True
    return fb_target.resolve(), True


def get_active_log_path() -> Path | None:
    """Returns the currently configured companion log file path, if file logging is active."""
    with _LOCK:
        return _ACTIVE_LOG_PATH


def get_companion_logger(component: str = "") -> logging.Logger:
    """Returns a child logger under `rwtas.companion` inheriting the rotating handler."""
    clean = str(component or "").strip(".")
    name = f"{COMPANION_LOGGER_NAME}.{clean}" if clean else COMPANION_LOGGER_NAME
    return logging.getLogger(name)


def _detach_managed_handlers(logger: logging.Logger) -> None:
    for handler in list(logger.handlers):
        if getattr(handler, "_rwtas_managed", False):
            logger.removeHandler(handler)
            try:
                handler.close()
            except Exception:
                pass


def configure_companion_logging(
    *,
    log_path: Path | str | None = None,
    base_dir: Path | None = None,
    steam_rw_dir: str = "",
    max_bytes: int = DEFAULT_MAX_LOG_BYTES,
    backup_count: int = DEFAULT_BACKUP_COUNT,
    level: int = logging.INFO,
    logger_name: str = COMPANION_LOGGER_NAME,
    fallback_dir: Path | str | None = None,
    force_reconfigure: bool = False,
) -> tuple[logging.Logger, Path | None]:
    """Configures a rotating UTF-8 file logger for the Python companion (`logs/tastudio.log`).

    Refuses writing inside any Steam / `steamapps` path (falling back to tempdir or NullHandler).
    Returns `(logger, active_log_path_or_none)`.
    """
    global _ACTIVE_LOG_PATH
    with _LOCK:
        logger = logging.getLogger(logger_name)
        logger.setLevel(level)
        logger.propagate = False

        existing = [h for h in logger.handlers if getattr(h, "_rwtas_managed", False)]
        if existing and not force_reconfigure:
            existing_path: Path | None = None
            for h in existing:
                base_fn = getattr(h, "baseFilename", None)
                if isinstance(base_fn, str) and base_fn:
                    existing_path = Path(base_fn)
                    break
            return logger, existing_path

        _detach_managed_handlers(logger)
        safe_path, refused_steam = resolve_safe_log_path(
            log_path=log_path,
            base_dir=base_dir,
            steam_rw_dir=steam_rw_dir,
            fallback_dir=fallback_dir,
        )

        active_path: Path | None = None
        if safe_path is not None:
            try:
                safe_path.parent.mkdir(parents=True, exist_ok=True)
                handler: logging.Handler = logging.handlers.RotatingFileHandler(
                    str(safe_path),
                    maxBytes=max(1024, int(max_bytes)),
                    backupCount=max(1, int(backup_count)),
                    encoding="utf-8",
                    delay=True,
                )
                handler.setFormatter(logging.Formatter(_LOG_FORMAT))
                active_path = safe_path
            except OSError:
                handler = logging.NullHandler()
                active_path = None
        else:
            handler = logging.NullHandler()

        handler._rwtas_managed = True  # type: ignore[attr-defined]
        logger.addHandler(handler)
        if logger_name == COMPANION_LOGGER_NAME:
            _ACTIVE_LOG_PATH = active_path

        if refused_steam and active_path is not None:
            logger.warning(
                "Refused to write companion log inside Steam/steamapps path; redirected to %s",
                active_path,
            )
        return logger, active_path


def close_companion_logging(logger_name: str = COMPANION_LOGGER_NAME) -> None:
    """Flushes, closes, and detaches managed companion log handlers cleanly."""
    global _ACTIVE_LOG_PATH
    with _LOCK:
        logger = logging.getLogger(logger_name)
        _detach_managed_handlers(logger)
        if logger_name == COMPANION_LOGGER_NAME:
            _ACTIVE_LOG_PATH = None
