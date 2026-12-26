"""Serialized companion RPC executor, poll-guard helper, and typed mixin host protocol (v1.3.2)."""

from __future__ import annotations

import queue
import threading
import tkinter as tk
from collections.abc import Callable
from concurrent.futures import Future, ThreadPoolExecutor
from pathlib import Path
from tkinter import ttk
from typing import Any, Protocol

from ..branches import BranchManager
from ..launcher import LauncherConfig
from ..logging_setup import get_companion_logger
from ..preferences import UserPreferences
from ..rwtas_client import RwTasClient
from ..rwtas_format import RwtasMovie
from ..undo_history import TimelineUndoStack

_LOG = get_companion_logger("rpc")


class SerializedRpcExecutor:
    """Single-worker FIFO executor for companion RPCs with per-key in-flight poll coalescing.

    Replaces unbounded daemon `threading.Thread` spawning for short-lived RPCs and periodic
    350 ms Memory Watch / Minimap polls. Long-running Optimizer, Seed Hunter, and Reactive
    Compile jobs continue running on their own dedicated threads so UI controls remain responsive.
    """

    def __init__(self, thread_name_prefix: str = "rwtas-rpc") -> None:
        self._executor = ThreadPoolExecutor(max_workers=1, thread_name_prefix=thread_name_prefix)
        self._lock = threading.Lock()
        self._inflight_polls: set[str] = set()
        self._closed = False

    @property
    def closed(self) -> bool:
        with self._lock:
            return self._closed

    def is_poll_inflight(self, key: str) -> bool:
        with self._lock:
            return key in self._inflight_polls

    def release_poll(self, key: str) -> None:
        with self._lock:
            self._inflight_polls.discard(key)

    def submit(self, fn: Callable[[], Any], *, label: str = "rpc") -> Future[Any] | None:
        """Queues `fn` to run sequentially on the single RPC worker thread."""
        with self._lock:
            if self._closed:
                return None

        def _guarded() -> Any:
            try:
                return fn()
            except Exception:
                _LOG.exception("Unhandled error in serialized RPC task '%s'", label)
                return None

        try:
            return self._executor.submit(_guarded)
        except RuntimeError:
            return None

    def submit_poll(
        self,
        key: str,
        fn: Callable[[], list[tuple[str, Any]] | None],
        *,
        ui_queue: queue.Queue[tuple[str, Any]] | None = None,
        force: bool = False,
        label: str = "",
    ) -> bool:
        """Schedules a guarded poll task under `key`, dropping overlapping calls if already in flight.

        When `fn()` returns a list of `(kind, payload)` UI events (or enqueues them itself), the
        in-flight guard for `key` is always released *before* returned events are pushed to
        `ui_queue`, eliminating race windows when callers react immediately to completed polls.
        """
        task_label = label or f"poll:{key}"
        with self._lock:
            if self._closed:
                return False
            if not force and key in self._inflight_polls:
                return False
            self._inflight_polls.add(key)

        def _run_poll() -> None:
            events: list[tuple[str, Any]] | None = None
            try:
                events = fn()
            except Exception:
                _LOG.warning("Background poll '%s' failed", task_label, exc_info=True)
            finally:
                self.release_poll(key)
            if events and ui_queue is not None:
                for ev in events:
                    ui_queue.put(ev)

        try:
            self._executor.submit(_run_poll)
            return True
        except RuntimeError:
            self.release_poll(key)
            return False

    def shutdown(self, wait: bool = False) -> None:
        with self._lock:
            if self._closed:
                return
            self._closed = True
            self._inflight_polls.clear()
        self._executor.shutdown(wait=wait, cancel_futures=True)


class TaStudioHostProtocol(Protocol):
    """Typed state and helper contract exposed by `TaStudioApp` to all `companion/ui/*_mixin.py` mixins."""

    root: tk.Tk
    notebook: ttk.Notebook
    _ui_queue: queue.Queue[tuple[str, Any]]
    _rpc_executor: SerializedRpcExecutor
    client: RwTasClient | None
    latest_state: dict[str, Any]
    movie_commands: list[dict[str, Any]]
    movie_header: dict[str, Any] | None
    movie_units: list[dict[str, Any]]
    movie_checkpoints: dict[str, str]
    offline_movie: RwtasMovie | None
    last_units: list[dict[str, Any]]
    last_teams: list[dict[str, Any]]
    last_detailed_units: list[dict[str, Any]]
    last_trails_data: dict[str, Any]
    last_ai_data: dict[str, Any]
    last_triggers_data: dict[str, Any]
    last_map_data: dict[str, Any]
    branch_manager: BranchManager
    launcher_config: LauncherConfig
    user_prefs: UserPreferences
    undo_stack: TimelineUndoStack
    var_auto_resync: tk.BooleanVar
    var_toast: tk.StringVar

    def _submit_rpc(self, fn: Callable[[], Any], *, label: str = "rpc") -> Future[Any] | None: ...
    def _submit_poll(
        self,
        key: str,
        fn: Callable[[], list[tuple[str, Any]] | None],
        *,
        force: bool = False,
        label: str = "",
    ) -> bool: ...
    def _rpc_async(self, method: str, params: dict[str, Any] | None = None, refresh_movie: bool = False) -> None: ...
    def _refresh_movie_async(self) -> None: ...
    def _push_undo(self, label: str, before_commands: list[dict[str, Any]] | None = None) -> None: ...
    def _set_local_toast(self, message: str, hold_seconds: float = 4.0) -> None: ...
    def _refresh_command_table(self) -> None: ...
    def _refresh_branches(self, preserve_filter: bool = False) -> None: ...
    def _redraw_minimap(self) -> None: ...
    def _save_current_preferences(self) -> None: ...
    def _active_map_name(self) -> str: ...
    def _record_recent_movie(self, path: str | Path) -> None: ...
    def _export_diagnostic_bundle(self, parent: tk.Misc | None = None) -> None: ...
