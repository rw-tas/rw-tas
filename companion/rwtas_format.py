"""Canonical .rwtas JSONL reader/writer and data helpers matching RwtasCodec.java."""

from __future__ import annotations

import json
from collections.abc import Mapping, Sequence
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any


@dataclass
class RwtasMovie:
    """In-memory representation of a .rwtas movie file."""

    header: dict[str, Any]
    units: list[dict[str, Any]] = field(default_factory=list)
    commands: list[dict[str, Any]] = field(default_factory=list)
    checkpoints: list[dict[str, Any]] = field(default_factory=list)

    def sort_and_normalize_commands(self) -> None:
        """Sorts commands by (tick, seq) and normalizes per-tick seq indices 0..k-1."""
        self.commands.sort(key=lambda c: (int(c.get("tick", 0)), int(c.get("seq", 0))))
        counts: dict[int, int] = {}
        for cmd in self.commands:
            t = int(cmd.get("tick", 0))
            seq = counts.get(t, 0)
            counts[t] = seq + 1
            cmd["record"] = "cmd"
            cmd["tick"] = t
            if seq > 0:
                cmd["seq"] = seq
            elif "seq" in cmd:
                del cmd["seq"]
        if self.commands:
            last_tick = max(int(c.get("tick", 0)) for c in self.commands)
            self.header["totalTicks"] = max(int(self.header.get("totalTicks", 0)), last_tick + 1)

    def shift_commands(self, from_tick: int, to_tick: int, delta_ticks: int) -> int:
        """Shifts commands with from_tick <= tick <= to_tick (to_tick < 0 = unbounded)."""
        if delta_ticks == 0:
            return 0
        moved = 0
        for cmd in self.commands:
            t = int(cmd.get("tick", 0))
            if t >= from_tick and (to_tick < 0 or t <= to_tick):
                cmd["tick"] = max(0, t + delta_ticks)
                moved += 1
        if moved > 0:
            self.sort_and_normalize_commands()
        return moved


def load_rwtas_string(text: str) -> RwtasMovie:
    """Parses canonical JSONL (with optional # / // comments) or single-document JSON."""
    lines = []
    for raw in text.splitlines():
        s = raw.strip()
        if not s or s.startswith("#") or s.startswith("//"):
            continue
        lines.append(s)
    if not lines:
        raise ValueError("Empty .rwtas content")

    try:
        first = json.loads(lines[0])
        if isinstance(first, dict) and "record" in first:
            header: dict[str, Any] | None = None
            units: list[dict[str, Any]] = []
            commands: list[dict[str, Any]] = []
            checkpoints: list[dict[str, Any]] = []
            for line in lines:
                obj = json.loads(line)
                rec = obj.get("record", "")
                if rec == "header":
                    header = obj
                elif rec == "unit":
                    units.append(obj)
                elif rec in ("cmd", "command"):
                    commands.append(obj)
                elif rec == "checkpoint":
                    checkpoints.append(obj)
            if header is None:
                raise ValueError("Missing header record in .rwtas JSONL")
            movie = RwtasMovie(header=header, units=units, commands=commands, checkpoints=checkpoints)
            movie.sort_and_normalize_commands()
            return movie
    except json.JSONDecodeError:
        pass

    doc = json.loads("\n".join(lines))
    if not isinstance(doc, dict) or "header" not in doc:
        raise ValueError("Missing 'header' object in .rwtas JSON document")
    movie = RwtasMovie(
        header=doc["header"],
        units=list(doc.get("units", [])),
        commands=list(doc.get("commands", [])),
        checkpoints=list(doc.get("checkpoints", [])),
    )
    movie.sort_and_normalize_commands()
    return movie


def dump_rwtas_string(movie: RwtasMovie) -> str:
    """Serializes RwtasMovie to canonical JSONL matching RwtasCodec.java."""
    movie.sort_and_normalize_commands()
    out_lines: list[str] = []
    hdr = dict(movie.header)
    hdr["record"] = "header"
    out_lines.append(json.dumps(hdr, separators=(",", ":")))
    for u in movie.units:
        row = dict(u)
        row["record"] = "unit"
        out_lines.append(json.dumps(row, separators=(",", ":")))
    for c in movie.commands:
        row = dict(c)
        row["record"] = "cmd"
        out_lines.append(json.dumps(row, separators=(",", ":")))
    for cp in movie.checkpoints:
        row = dict(cp)
        row["record"] = "checkpoint"
        out_lines.append(json.dumps(row, separators=(",", ":")))
    return "\n".join(out_lines) + "\n"


def load_rwtas_file(path: str | Path) -> RwtasMovie:
    return load_rwtas_string(Path(path).read_text(encoding="utf-8"))


def save_rwtas_file(path: str | Path, movie: RwtasMovie) -> None:
    p = Path(path)
    p.parent.mkdir(parents=True, exist_ok=True)
    tmp = p.with_name(p.name + ".tmp")
    tmp.write_text(dump_rwtas_string(movie), encoding="utf-8")
    tmp.replace(p)


def checkpoints_list_to_dict(raw: Any) -> dict[str, str]:
    """Normalizes `.rwtas` checkpoint lists or dicts into `{tick_str: sha256}`."""
    out: dict[str, str] = {}
    if isinstance(raw, dict):
        for k, v in raw.items():
            if v is not None and str(v).strip():
                out[str(k)] = str(v).strip()
    elif isinstance(raw, list):
        for item in raw:
            if not isinstance(item, dict) or "tick" not in item:
                continue
            sha = item.get("combinedSha256") or item.get("sha256") or ""
            if str(sha).strip():
                out[str(int(item["tick"]))] = str(sha).strip()
    return out


def checkpoints_dict_to_list(cps: Mapping[str, str]) -> list[dict[str, Any]]:
    """Converts `{tick_str: sha256}` back into sorted canonical `.rwtas` checkpoint records."""
    pairs: list[tuple[int, str]] = []
    for k, v in cps.items():
        try:
            t = int(k)
        except (ValueError, TypeError):
            continue
        sha = str(v).strip()
        if t >= 0 and sha:
            pairs.append((t, sha))
    pairs.sort(key=lambda item: item[0])
    return [{"record": "checkpoint", "tick": t, "combinedSha256": sha} for t, sha in pairs]


def format_command_units(uids: Sequence[Any] | None, tags: Sequence[Any] | None) -> str:
    """Formats actor unit labels for UI display, falling back to `#id` for sparse/null `unitTags`."""
    uid_list = list(uids or [])
    tag_list = list(tags or [])
    if not tag_list:
        return ", ".join(str(u) for u in uid_list)
    n = max(len(uid_list), len(tag_list))
    parts: list[str] = []
    for i in range(n):
        t = tag_list[i] if i < len(tag_list) else None
        if isinstance(t, str) and t:
            parts.append(t)
        elif i < len(uid_list):
            parts.append(f"#{uid_list[i]}")
    return ", ".join(parts)


def summarize_command(cmd: dict[str, Any]) -> tuple[str, str, str]:
    """Returns (kind, target_summary, flags_summary) for UI tables & piano roll."""
    flags: list[str] = []
    if cmd.get("queue"):
        flags.append("Q")
    if cmd.get("replace"):
        flags.append("R")
    if cmd.get("undo"):
        flags.append("UNDO")
    if cmd.get("stop"):
        flags.append("STOP")

    wp = cmd.get("wp")
    if isinstance(wp, dict):
        wtype = str(wp.get("type", "move"))
        x = wp.get("x", 0.0)
        y = wp.get("y", 0.0)
        if wp.get("buildType"):
            return f"build:{wp['buildType']}", f"({x:.0f}, {y:.0f})", " ".join(flags)
        if wp.get("targetUnit", -1) >= 0:
            return wtype, f"unit#{wp['targetUnit']}", " ".join(flags)
        return wtype, f"({x:.0f}, {y:.0f})", " ".join(flags)

    if cmd.get("action"):
        target = f"({cmd['actionX']:.0f}, {cmd['actionY']:.0f})" if "actionX" in cmd else ""
        if cmd.get("actionTarget", -1) >= 0:
            target = f"unit#{cmd['actionTarget']} {target}".strip()
        return f"action:{cmd['action']}", target, " ".join(flags)

    if "rallyX" in cmd and "rallyY" in cmd:
        return "rally", f"({cmd['rallyX']:.0f}, {cmd['rallyY']:.0f})", " ".join(flags)

    if cmd.get("attackMode"):
        return f"stance:{cmd['attackMode']}", "", " ".join(flags)

    if cmd.get("stop"):
        return "stop", "", " ".join(flags)

    return "cmd", "", " ".join(flags)
