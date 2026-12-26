"""Bounded in-memory Timeline Undo/Redo stack for RW-TAS TAStudio (Phase 10B + v1.1 cross-seed)."""

from __future__ import annotations

import copy
from dataclasses import dataclass
from typing import Any


@dataclass(frozen=True)
class UndoEntry:
    """Single immutable timeline snapshot stored on the Undo/Redo stack (commands + optional header/units/checkpoints)."""

    label: str
    commands: list[dict[str, Any]]
    header: dict[str, Any] | None = None
    checkpoints: dict[str, str] | None = None
    units: list[dict[str, Any]] | None = None


class TimelineUndoStack:
    """Bounded in-memory Undo/Redo stack for `.rwtas` timeline command & header mutations."""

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

    def push(
        self,
        label: str,
        before_commands: list[dict[str, Any]],
        before_header: dict[str, Any] | None = None,
        before_checkpoints: dict[str, str] | None = None,
        before_units: list[dict[str, Any]] | None = None,
    ) -> None:
        """Records `before_commands` (plus optional header, units & checkpoints) prior to a mutation and clears redo."""
        snap = copy.deepcopy(list(before_commands))
        hdr = copy.deepcopy(before_header) if before_header is not None else None
        cps = dict(before_checkpoints) if before_checkpoints is not None else None
        units = copy.deepcopy(list(before_units)) if before_units is not None else None
        self._undo.append(UndoEntry(label=label, commands=snap, header=hdr, checkpoints=cps, units=units))
        if len(self._undo) > self.max_entries:
            del self._undo[: len(self._undo) - self.max_entries]
        self._redo.clear()

    def undo(
        self,
        current_commands: list[dict[str, Any]],
        current_header: dict[str, Any] | None = None,
        current_checkpoints: dict[str, str] | None = None,
        current_units: list[dict[str, Any]] | None = None,
    ) -> UndoEntry | None:
        """Pops the most recent undo snapshot, pushing current state onto the redo stack."""
        if not self._undo:
            return None
        entry = self._undo.pop()
        self._redo.append(
            UndoEntry(
                label=entry.label,
                commands=copy.deepcopy(list(current_commands)),
                header=copy.deepcopy(current_header) if current_header is not None else None,
                checkpoints=dict(current_checkpoints) if current_checkpoints is not None else None,
                units=copy.deepcopy(list(current_units)) if current_units is not None else None,
            )
        )
        if len(self._redo) > self.max_entries:
            del self._redo[: len(self._redo) - self.max_entries]
        return UndoEntry(
            label=entry.label,
            commands=copy.deepcopy(entry.commands),
            header=copy.deepcopy(entry.header) if entry.header is not None else None,
            checkpoints=dict(entry.checkpoints) if entry.checkpoints is not None else None,
            units=copy.deepcopy(entry.units) if entry.units is not None else None,
        )

    def redo(
        self,
        current_commands: list[dict[str, Any]],
        current_header: dict[str, Any] | None = None,
        current_checkpoints: dict[str, str] | None = None,
        current_units: list[dict[str, Any]] | None = None,
    ) -> UndoEntry | None:
        """Pops the most recent redo snapshot, pushing current state back onto the undo stack."""
        if not self._redo:
            return None
        entry = self._redo.pop()
        self._undo.append(
            UndoEntry(
                label=entry.label,
                commands=copy.deepcopy(list(current_commands)),
                header=copy.deepcopy(current_header) if current_header is not None else None,
                checkpoints=dict(current_checkpoints) if current_checkpoints is not None else None,
                units=copy.deepcopy(list(current_units)) if current_units is not None else None,
            )
        )
        if len(self._undo) > self.max_entries:
            del self._undo[: len(self._undo) - self.max_entries]
        return UndoEntry(
            label=entry.label,
            commands=copy.deepcopy(entry.commands),
            header=copy.deepcopy(entry.header) if entry.header is not None else None,
            checkpoints=dict(entry.checkpoints) if entry.checkpoints is not None else None,
            units=copy.deepcopy(entry.units) if entry.units is not None else None,
        )

    def clear(self) -> None:
        self._undo.clear()
        self._redo.clear()
