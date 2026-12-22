"""Persistent disk-backed Named Branch manager for RW-TAS TAStudio (Phase 6)."""

from __future__ import annotations

import datetime as _dt
import difflib
import json
import re
from dataclasses import asdict, dataclass
from pathlib import Path
from typing import Any

from .rwtas_format import RwtasMovie, load_rwtas_file, save_rwtas_file, summarize_command


def _sanitize_slug(name: str, fallback: str = "default") -> str:
    cleaned = re.sub(r"[^A-Za-z0-9._-]+", "_", name.strip()).strip("._-")
    return cleaned[:80] if cleaned else fallback


@dataclass
class BranchInfo:
    """Metadata for a persisted named TAS branch."""

    name: str
    slug: str
    map_name: str
    tick: int
    igt_ms: int
    total_ticks: int
    command_count: int
    rerecord_count: int
    combined_sha256: str
    saved_utc: str
    notes: str
    movie_path: str


class BranchManager:
    """Stores named `.rwtas` branches + metadata JSON under `<root>/<map_slug>/`."""

    def __init__(self, root_dir: str | Path = "runs/branches"):
        self.root_dir = Path(root_dir)

    def _map_dir(self, map_name: str) -> Path:
        return self.root_dir / _sanitize_slug(map_name or "unknown_map", fallback="unknown_map")

    def list_maps(self) -> list[str]:
        """Returns sorted map names discovered across all persisted branch folders."""
        if not self.root_dir.is_dir():
            return []
        names: list[str] = []
        seen: set[str] = set()
        for sub in sorted(self.root_dir.iterdir()):
            if not sub.is_dir():
                continue
            meta_files = sorted(sub.glob("*.branch.json"))
            if not meta_files:
                continue
            map_name = sub.name
            for mf in meta_files:
                try:
                    raw = json.loads(mf.read_text(encoding="utf-8"))
                    m = str(raw.get("map_name", "")).strip()
                    if m:
                        map_name = m
                        break
                except Exception:
                    continue
            if map_name not in seen:
                seen.add(map_name)
                names.append(map_name)
        return names

    def list_all_branches(self) -> list[BranchInfo]:
        """Lists persisted branches across all maps (sorted newest first)."""
        if not self.root_dir.is_dir():
            return []
        out: list[BranchInfo] = []
        for sub in sorted(self.root_dir.iterdir()):
            if not sub.is_dir():
                continue
            out.extend(self._read_branches_in_dir(sub, sub.name))
        out.sort(key=lambda b: b.saved_utc, reverse=True)
        return out

    def list_branches(self, map_name: str) -> list[BranchInfo]:
        mdir = self._map_dir(map_name)
        if not mdir.is_dir():
            return []
        out = self._read_branches_in_dir(mdir, map_name)
        out.sort(key=lambda b: b.saved_utc, reverse=True)
        return out

    @staticmethod
    def _read_branches_in_dir(mdir: Path, fallback_map_name: str) -> list[BranchInfo]:
        out: list[BranchInfo] = []
        for meta_file in sorted(mdir.glob("*.branch.json")):
            try:
                raw = json.loads(meta_file.read_text(encoding="utf-8"))
                out.append(
                    BranchInfo(
                        name=str(raw.get("name", meta_file.stem)),
                        slug=str(raw.get("slug", meta_file.name.replace(".branch.json", ""))),
                        map_name=str(raw.get("map_name", fallback_map_name)),
                        tick=int(raw.get("tick", 0)),
                        igt_ms=int(raw.get("igt_ms", 0)),
                        total_ticks=int(raw.get("total_ticks", 0)),
                        command_count=int(raw.get("command_count", 0)),
                        rerecord_count=int(raw.get("rerecord_count", 0)),
                        combined_sha256=str(raw.get("combined_sha256", "")),
                        saved_utc=str(raw.get("saved_utc", "")),
                        notes=str(raw.get("notes", "")),
                        movie_path=str(raw.get("movie_path", "")),
                    )
                )
            except Exception:
                continue
        return out

    @staticmethod
    def _read_existing_branch_name(meta_path: Path) -> str | None:
        if not meta_path.is_file():
            return None
        try:
            raw = json.loads(meta_path.read_text(encoding="utf-8"))
            if isinstance(raw, dict):
                return str(raw.get("name", "")).strip()
        except Exception:
            return None
        return None

    def _allocate_slug(
        self,
        mdir: Path,
        display_name: str,
        *,
        allow_overwrite_slug: str | None = None,
    ) -> str:
        clean_name = display_name.strip()
        base = _sanitize_slug(clean_name, fallback="branch")

        # When saving (not renaming), reuse the existing slug if a branch with the exact same
        # display name already exists (even if its slug was previously disambiguated with `_2`).
        if allow_overwrite_slug is None:
            for meta_file in sorted(mdir.glob("*.branch.json")):
                existing_name = self._read_existing_branch_name(meta_file)
                if existing_name is not None and existing_name == clean_name:
                    return meta_file.name.replace(".branch.json", "")

        def _is_available(candidate: str) -> bool:
            if allow_overwrite_slug is not None and candidate == allow_overwrite_slug:
                return True
            meta_p = mdir / f"{candidate}.branch.json"
            movie_p = mdir / f"{candidate}.rwtas"
            if not meta_p.exists() and not movie_p.exists():
                return True
            existing_name = self._read_existing_branch_name(meta_p)
            return existing_name is not None and existing_name == clean_name

        if _is_available(base):
            return base
        n = 2
        while True:
            suffix = f"_{n}"
            prefix = base[: max(1, 80 - len(suffix))]
            candidate = f"{prefix}{suffix}"
            if _is_available(candidate):
                return candidate
            n += 1

    def save_branch(
        self,
        name: str,
        map_name: str,
        movie: RwtasMovie,
        tick: int,
        igt_ms: int = 0,
        combined_sha256: str = "",
        notes: str = "",
    ) -> BranchInfo:
        if not name or not name.strip():
            raise ValueError("Branch name must not be empty")
        clean_name = name.strip()
        mdir = self._map_dir(map_name)
        mdir.mkdir(parents=True, exist_ok=True)
        slug = self._allocate_slug(mdir, clean_name)
        movie_path = (mdir / f"{slug}.rwtas").resolve()
        meta_path = mdir / f"{slug}.branch.json"

        save_rwtas_file(movie_path, movie)
        info = BranchInfo(
            name=clean_name,
            slug=slug,
            map_name=map_name or str(movie.header.get("mapName", "")),
            tick=max(0, int(tick)),
            igt_ms=max(0, int(igt_ms)),
            total_ticks=int(movie.header.get("totalTicks", 0)),
            command_count=len(movie.commands),
            rerecord_count=int(movie.header.get("rerecordCount", 0)),
            combined_sha256=combined_sha256 or "",
            saved_utc=_dt.datetime.now(_dt.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
            notes=notes.strip(),
            movie_path=str(movie_path),
        )
        meta_path.write_text(json.dumps(asdict(info), indent=2), encoding="utf-8")
        return info

    def load_branch_movie(self, branch: BranchInfo) -> RwtasMovie:
        return load_rwtas_file(branch.movie_path)

    def rename_branch(self, map_name: str, old_slug: str, new_name: str, new_notes: str | None = None) -> BranchInfo:
        if not new_name or not new_name.strip():
            raise ValueError("Branch name must not be empty")
        clean_name = new_name.strip()
        mdir = self._map_dir(map_name)
        old_meta = mdir / f"{old_slug}.branch.json"
        old_movie = mdir / f"{old_slug}.rwtas"
        if not old_meta.is_file() or not old_movie.is_file():
            raise FileNotFoundError(f"Branch '{old_slug}' not found")
        raw = json.loads(old_meta.read_text(encoding="utf-8"))
        old_name = str(raw.get("name", "")).strip()
        if old_name == clean_name:
            new_slug = old_slug
        else:
            new_slug = self._allocate_slug(mdir, clean_name, allow_overwrite_slug=old_slug)
        new_movie = (mdir / f"{new_slug}.rwtas").resolve()
        new_meta = mdir / f"{new_slug}.branch.json"
        if new_slug != old_slug:
            old_movie.replace(new_movie)
            old_meta.unlink(missing_ok=True)
        raw["name"] = clean_name
        raw["slug"] = new_slug
        raw["movie_path"] = str(new_movie)
        if new_notes is not None:
            raw["notes"] = new_notes.strip()
        new_meta.write_text(json.dumps(raw, indent=2), encoding="utf-8")
        return BranchInfo(**raw)

    def delete_branch(self, map_name: str, slug: str) -> bool:
        mdir = self._map_dir(map_name)
        meta_path = mdir / f"{slug}.branch.json"
        movie_path = mdir / f"{slug}.rwtas"
        removed = False
        if meta_path.is_file():
            meta_path.unlink()
            removed = True
        if movie_path.is_file():
            movie_path.unlink()
            removed = True
        return removed

    def diff_branches(self, left: BranchInfo, right: BranchInfo) -> BranchDiffResult:
        """Purely static side-by-side comparison of two persisted branches (no live agent seeks)."""
        left_mv = self.load_branch_movie(left)
        right_mv = self.load_branch_movie(right)
        return diff_branch_commands(left, left_mv.commands, right, right_mv.commands)


@dataclass(frozen=True)
class BranchDiffRow:
    """Single command-level row in a static side-by-side branch diff."""

    status: str  # "SAME" | "ADDED" | "REMOVED" | "MODIFIED"
    tick: int
    left_text: str
    right_text: str
    left_cmd: dict[str, Any] | None = None
    right_cmd: dict[str, Any] | None = None


@dataclass(frozen=True)
class BranchDiffResult:
    """Purely static metadata + command-level diff between two branches."""

    left: BranchInfo
    right: BranchInfo
    tick_delta: int
    igt_delta_ms: int
    command_count_delta: int
    rerecord_delta: int
    same_sha256: bool
    added_count: int
    removed_count: int
    modified_count: int
    same_count: int
    rows: list[BranchDiffRow]


def _canonical_cmd_signature(cmd: dict[str, Any]) -> str:
    """Deterministic JSON signature for command equality, ignoring ephemeral seq/record metadata."""
    cleaned = {k: v for k, v in cmd.items() if k not in ("seq", "record")}
    return json.dumps(cleaned, sort_keys=True, separators=(",", ":"))


def format_command_brief(cmd: dict[str, Any]) -> str:
    """Formats a `.rwtas` command into a compact single-line summary for side-by-side diffs."""
    kind, target, flags = summarize_command(cmd)
    units = cmd.get("units") or []
    tags = cmd.get("unitTags") or []
    if tags and len(tags) == len(units):
        u_str = ",".join(
            f"{t}({u})" if isinstance(t, str) and t else str(u)
            for t, u in zip(tags[:3], units[:3], strict=True)
        )
        if len(units) > 3:
            u_str += f",+{len(units) - 3}"
    elif units:
        u_str = ",".join(str(u) for u in units[:4])
        if len(units) > 4:
            u_str += f",+{len(units) - 4}"
    else:
        u_str = "-"
    parts = [f"[{u_str}] {kind}"]
    if target:
        parts.append(f"-> {target}")
    if flags:
        parts.append(f"({flags})")
    return " ".join(parts)


def diff_branch_commands(
    left: BranchInfo,
    left_commands: list[dict[str, Any]],
    right: BranchInfo,
    right_commands: list[dict[str, Any]],
) -> BranchDiffResult:
    """Computes a purely static tick-aligned command diff and metadata comparison."""
    left_by_tick: dict[int, list[dict[str, Any]]] = {}
    right_by_tick: dict[int, list[dict[str, Any]]] = {}
    for c in left_commands or []:
        t = int(c.get("tick", 0))
        left_by_tick.setdefault(t, []).append(c)
    for c in right_commands or []:
        t = int(c.get("tick", 0))
        right_by_tick.setdefault(t, []).append(c)

    all_ticks = sorted(set(left_by_tick.keys()) | set(right_by_tick.keys()))
    rows: list[BranchDiffRow] = []
    added = removed = modified = same = 0

    for t in all_ticks:
        l_list = left_by_tick.get(t, [])
        r_list = right_by_tick.get(t, [])
        l_sigs = [_canonical_cmd_signature(c) for c in l_list]
        r_sigs = [_canonical_cmd_signature(c) for c in r_list]
        sm = difflib.SequenceMatcher(a=l_sigs, b=r_sigs, autojunk=False)
        for tag, i1, i2, j1, j2 in sm.get_opcodes():
            if tag == "equal":
                for k in range(i2 - i1):
                    lc = l_list[i1 + k]
                    rc = r_list[j1 + k]
                    rows.append(
                        BranchDiffRow(
                            status="SAME",
                            tick=t,
                            left_text=format_command_brief(lc),
                            right_text=format_command_brief(rc),
                            left_cmd=lc,
                            right_cmd=rc,
                        )
                    )
                    same += 1
            elif tag == "replace":
                l_slice = l_list[i1:i2]
                r_slice = r_list[j1:j2]
                pair_n = min(len(l_slice), len(r_slice))
                for k in range(pair_n):
                    rows.append(
                        BranchDiffRow(
                            status="MODIFIED",
                            tick=t,
                            left_text=format_command_brief(l_slice[k]),
                            right_text=format_command_brief(r_slice[k]),
                            left_cmd=l_slice[k],
                            right_cmd=r_slice[k],
                        )
                    )
                    modified += 1
                for lc in l_slice[pair_n:]:
                    rows.append(
                        BranchDiffRow(
                            status="REMOVED",
                            tick=t,
                            left_text=format_command_brief(lc),
                            right_text="",
                            left_cmd=lc,
                            right_cmd=None,
                        )
                    )
                    removed += 1
                for rc in r_slice[pair_n:]:
                    rows.append(
                        BranchDiffRow(
                            status="ADDED",
                            tick=t,
                            left_text="",
                            right_text=format_command_brief(rc),
                            left_cmd=None,
                            right_cmd=rc,
                        )
                    )
                    added += 1
            elif tag == "delete":
                for lc in l_list[i1:i2]:
                    rows.append(
                        BranchDiffRow(
                            status="REMOVED",
                            tick=t,
                            left_text=format_command_brief(lc),
                            right_text="",
                            left_cmd=lc,
                            right_cmd=None,
                        )
                    )
                    removed += 1
            elif tag == "insert":
                for rc in r_list[j1:j2]:
                    rows.append(
                        BranchDiffRow(
                            status="ADDED",
                            tick=t,
                            left_text="",
                            right_text=format_command_brief(rc),
                            left_cmd=None,
                            right_cmd=rc,
                        )
                    )
                    added += 1

    same_sha = bool(left.combined_sha256 and right.combined_sha256 and left.combined_sha256 == right.combined_sha256)
    return BranchDiffResult(
        left=left,
        right=right,
        tick_delta=int(right.tick) - int(left.tick),
        igt_delta_ms=int(right.igt_ms) - int(left.igt_ms),
        command_count_delta=len(right_commands or []) - len(left_commands or []),
        rerecord_delta=int(right.rerecord_count) - int(left.rerecord_count),
        same_sha256=same_sha,
        added_count=added,
        removed_count=removed,
        modified_count=modified,
        same_count=same,
        rows=rows,
    )
