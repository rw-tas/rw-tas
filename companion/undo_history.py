"""Bounded in-memory Timeline Undo/Redo stack for RW-TAS TAStudio (Phase 10B)."""

from __future__ import annotations

import copy
from dataclasses import dataclass
from typing import Any


@dataclass(frozen=True)
class UndoEntry:
    """Single immutable command-list snapshot stored on the Undo/Redo stack."""

    label: str
    commands: list[dict[str, Any]]


class TimelineUndoStack:
    """Bounded in-memory Undo/Redo stack for `.rwtas` timeline command mutations."""

    def __init__(self, max_entries: int = 100) -> None:
        self.max_entries = max(1, int(max_entries))
        self._undo: list[UndoEntry] = []
        self._redo: list[UndoEntry] = []

    @property
    def can_undo(self) -> bool:
        return len(self._undo) > 0

    @property
    def can_redo(self) -> bool:
        return len(self._redo) > 0

    @property
    def undo_count(self) -> int:
        return len(self._undo)

    @property
    def redo_count(self) -> int:
        return len(self._redo)

    @property
    def next_undo_label(self) -> str:
        return self._undo[-1].label if self._undo else ""

    @property
    def next_redo_label(self) -> str:
        return self._redo[-1].label if self._redo else ""

    def push(self, label: str, before_commands: list[dict[str, Any]]) -> None:
        """Records `before_commands` prior to a timeline mutation and clears the redo stack."""
        snap = copy.deepcopy(list(before_commands))
        self._undo.append(UndoEntry(label=label, commands=snap))
        if len(self._undo) > self.max_entries:
            del self._undo[: len(self._undo) - self.max_entries]
        self._redo.clear()

    def undo(self, current_commands: list[dict[str, Any]]) -> UndoEntry | None:
        """Pops the most recent undo snapshot, pushing `current_commands` onto the redo stack."""
        if not self._undo:
            return None
        entry = self._undo.pop()
        self._redo.append(UndoEntry(label=entry.label, commands=copy.deepcopy(list(current_commands))))
        if len(self._redo) > self.max_entries:
            del self._redo[: len(self._redo) - self.max_entries]
        return UndoEntry(label=entry.label, commands=copy.deepcopy(entry.commands))

    def redo(self, current_commands: list[dict[str, Any]]) -> UndoEntry | None:
        """Pops the most recent redo snapshot, pushing `current_commands` back onto the undo stack."""
        if not self._redo:
            return None
        entry = self._redo.pop()
        self._undo.append(UndoEntry(label=entry.label, commands=copy.deepcopy(list(current_commands))))
        if len(self._undo) > self.max_entries:
            del self._undo[: len(self._undo) - self.max_entries]
        return UndoEntry(label=entry.label, commands=copy.deepcopy(entry.commands))

    def clear(self) -> None:
        self._undo.clear()
        self._redo.clear()
