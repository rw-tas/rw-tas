"""Named Branches tab and static branch diff launcher mixin for TAStudio."""

from __future__ import annotations

import copy
import queue
import tkinter as tk
from collections.abc import Callable
from concurrent.futures import Future
from tkinter import messagebox, simpledialog, ttk
from typing import TYPE_CHECKING, Any

from ..branches import BranchInfo, BranchManager
from ..logging_setup import get_companion_logger
from ..rwtas_client import RwTasClient
from ..rwtas_format import RwtasMovie, checkpoints_dict_to_list, checkpoints_list_to_dict
from .dialogs import BranchDiffDialog

_LOG = get_companion_logger("branches")


class BranchesMixin:
    """Provides the disk-backed Named Branches tab and static Branch Diff dialog launcher."""

    root: tk.Tk
    notebook: ttk.Notebook
    _ui_queue: queue.Queue[tuple[str, Any]]
    client: RwTasClient | None
    latest_state: dict[str, Any]
    movie_commands: list[dict[str, Any]]
    movie_header: dict[str, Any] | None
    movie_units: list[dict[str, Any]]
    movie_checkpoints: dict[str, str]
    offline_movie: RwtasMovie | None
    branch_manager: BranchManager
    branches: list[BranchInfo]
    var_toast: tk.StringVar
    var_branch_map_filter: tk.StringVar
    cb_branch_map: ttk.Combobox
    branch_tree: ttk.Treeview

    if TYPE_CHECKING:

        def _submit_rpc(self, fn: Callable[[], Any], *, label: str = "rpc") -> Future[Any] | None:
            return None

        def _push_undo(self, label: str, before_commands: list[dict[str, Any]] | None = None) -> None:
            return None

        def _refresh_command_table(self) -> None:
            return None

    def _build_branches_tab(self) -> None:
        tab = ttk.Frame(self.notebook, padding=6)
        self.notebook.add(tab, text="Named Branches")

        bar = ttk.Frame(tab)
        bar.pack(fill="x", pady=(0, 6))
        ttk.Button(bar, text="+ Save Branch", style="Accent.TButton", command=self._save_branch_dialog).pack(
            side="left", padx=2
        )
        ttk.Button(bar, text="Load & Seek", command=lambda: self._load_selected_branch(seek_to_saved=True)).pack(
            side="left", padx=2
        )
        ttk.Button(bar, text="Load @T0", command=lambda: self._load_selected_branch(seek_to_saved=False)).pack(
            side="left", padx=2
        )
        ttk.Button(bar, text="Rename", command=self._rename_selected_branch).pack(side="left", padx=2)
        ttk.Button(bar, text="Delete", command=self._delete_selected_branch).pack(side="left", padx=2)
        ttk.Separator(bar, orient="vertical").pack(side="left", fill="y", padx=6)
        ttk.Button(bar, text="Compare / Diff...", command=self._open_branch_diff_dialog).pack(side="left", padx=2)
        ttk.Button(bar, text="Refresh", command=self._refresh_branches).pack(side="left", padx=2)
        map_frm = ttk.Frame(bar)
        map_frm.pack(side="right")
        ttk.Label(map_frm, text="Map:").pack(side="left", padx=(6, 4))
        self.var_branch_map_filter = tk.StringVar(self.root, value="(All Maps)")
        self.cb_branch_map = ttk.Combobox(
            map_frm, textvariable=self.var_branch_map_filter, values=["(All Maps)"], state="readonly", width=34
        )
        self.cb_branch_map.pack(side="left")
        self.cb_branch_map.bind("<<ComboboxSelected>>", lambda _e: self._refresh_branches(preserve_filter=True))

        cols = ("name", "map", "tick", "igt", "cmds", "rr", "sha", "saved", "notes")
        frm = ttk.Frame(tab)
        frm.pack(fill="both", expand=True)
        self.branch_tree = ttk.Treeview(frm, columns=cols, show="headings", selectmode="browse")
        specs = [
            ("name", "Branch Name", 165),
            ("map", "Map", 170),
            ("tick", "Saved Tick", 80),
            ("igt", "IGT", 72),
            ("cmds", "Cmds", 55),
            ("rr", "RR", 45),
            ("sha", "SHA-256", 110),
            ("saved", "Saved UTC", 140),
            ("notes", "Notes", 220),
        ]
        for key, label, width in specs:
            self.branch_tree.heading(key, text=label)
            self.branch_tree.column(key, width=width, anchor="w")
        sb = ttk.Scrollbar(frm, orient="vertical", command=self.branch_tree.yview)
        self.branch_tree.configure(yscrollcommand=sb.set)
        self.branch_tree.pack(side="left", fill="both", expand=True)
        sb.pack(side="right", fill="y")
        self.branch_tree.bind("<Double-1>", lambda _e: self._load_selected_branch(seek_to_saved=True))
        self._refresh_branches()

    def _active_map_name(self) -> str:
        m = str(self.latest_state.get("mapName", "") or "")
        if not m and isinstance(self.movie_header, dict):
            m = str(self.movie_header.get("mapName", "") or "")
        return m or "default_map"

    def _has_active_map(self) -> bool:
        m = str(self.latest_state.get("mapName", "") or "")
        if not m and isinstance(self.movie_header, dict):
            m = str(self.movie_header.get("mapName", "") or "")
        return bool(m.strip())

    def _refresh_branches(self, preserve_filter: bool = False) -> None:
        known_maps = self.branch_manager.list_maps()
        active_map = self._active_map_name() if self._has_active_map() else ""
        choices = ["(All Maps)"] + list(known_maps)
        if active_map and active_map not in choices:
            choices.append(active_map)
        if hasattr(self, "cb_branch_map"):
            self.cb_branch_map.configure(values=choices)
        if not preserve_filter and hasattr(self, "var_branch_map_filter"):
            if active_map:
                self.var_branch_map_filter.set(active_map)
            else:
                self.var_branch_map_filter.set("(All Maps)")

        selected_filter = self.var_branch_map_filter.get() if hasattr(self, "var_branch_map_filter") else ""
        if not selected_filter or selected_filter == "(All Maps)":
            self.branches = self.branch_manager.list_all_branches()
        else:
            self.branches = self.branch_manager.list_branches(selected_filter)
        self.branch_tree.delete(*self.branch_tree.get_children())
        for idx, b in enumerate(self.branches):
            self.branch_tree.insert(
                "",
                "end",
                iid=str(idx),
                values=(
                    b.name,
                    b.map_name,
                    b.tick,
                    f"{b.igt_ms / 1000.0:.2f}s",
                    b.command_count,
                    b.rerecord_count,
                    b.combined_sha256[:12] if b.combined_sha256 else "-",
                    b.saved_utc,
                    b.notes,
                ),
            )

    def _selected_branch(self) -> BranchInfo | None:
        sel = self.branch_tree.selection()
        if not sel:
            return None
        try:
            idx = int(sel[0])
            return self.branches[idx] if 0 <= idx < len(self.branches) else None
        except ValueError:
            return None

    def _save_branch_dialog(self) -> None:
        name = simpledialog.askstring("Save Named Branch", "Branch name (e.g. 'Early Hover Rush'):", parent=self.root)
        if not name or not name.strip():
            return
        notes = simpledialog.askstring("Branch Notes", "Optional notes:", initialvalue="", parent=self.root) or ""
        map_name = self._active_map_name()

        cli = self.client
        if cli is not None and cli.connected:

            def worker() -> None:
                try:
                    mv = cli.get_movie()
                    if not mv.get("hasMovie") or not mv.get("header"):
                        raise RuntimeError("No active .rwtas movie to save as a branch")
                    st = cli.get_state()
                    h = cli.capture_hash() if st.get("inMatch") else {}
                    raw_cps = mv.get("checkpoints")
                    cp_records = checkpoints_dict_to_list(checkpoints_list_to_dict(raw_cps))
                    movie = RwtasMovie(
                        header=dict(mv["header"]),
                        units=copy.deepcopy(list(mv.get("units") or [])),
                        commands=copy.deepcopy(list(mv.get("commands") or [])),
                        checkpoints=cp_records,
                    )
                    info = self.branch_manager.save_branch(
                        name=name,
                        map_name=map_name,
                        movie=movie,
                        tick=int(st.get("tick", 0)),
                        igt_ms=int(st.get("igtMs", 0)),
                        combined_sha256=str(h.get("combinedSha256", "")),
                        notes=notes,
                    )
                    self._ui_queue.put(("branch_saved", info))
                except Exception as exc:
                    _LOG.warning("branch.save failed: %s", exc, exc_info=True)
                    self._ui_queue.put(("rpc_err", ("branch.save", str(exc))))

            self._submit_rpc(worker, label="branch.save")
        elif self.offline_movie is not None:
            offline_copy = RwtasMovie(
                header=copy.deepcopy(self.offline_movie.header),
                units=copy.deepcopy(self.offline_movie.units or self.movie_units),
                commands=copy.deepcopy(self.movie_commands if self.movie_commands else self.offline_movie.commands),
                checkpoints=copy.deepcopy(
                    self.offline_movie.checkpoints or checkpoints_dict_to_list(self.movie_checkpoints)
                ),
            )
            info = self.branch_manager.save_branch(
                name=name,
                map_name=map_name,
                movie=offline_copy,
                tick=int(offline_copy.header.get("totalTicks", 0)),
                notes=notes,
            )
            self._refresh_branches()
            self.var_toast.set(f"Saved offline branch '{info.name}'")

    def _load_selected_branch(self, seek_to_saved: bool = True) -> None:
        br = self._selected_branch()
        if br is None:
            return
        self._push_undo(f"Load Branch '{br.name}'")
        cli = self.client
        if cli is not None and cli.connected:

            def worker() -> None:
                try:
                    mv = cli.load_movie(br.movie_path)
                    self._ui_queue.put(("movie", mv))
                    if seek_to_saved and br.tick > 0:
                        cli.seek_to_tick(br.tick, force_reload=True, reload_before_tick=0)
                    else:
                        cli.rewind_tick_zero()
                    self._ui_queue.put(
                        ("rpc_ok", ("branch.load", {"name": br.name, "tick": br.tick if seek_to_saved else 0}))
                    )
                except Exception as exc:
                    _LOG.warning("branch.load failed: %s", exc, exc_info=True)
                    self._ui_queue.put(("rpc_err", ("branch.load", str(exc))))

            self._submit_rpc(worker, label="branch.load")
        else:
            self.offline_movie = self.branch_manager.load_branch_movie(br)
            self.movie_header = self.offline_movie.header
            self.movie_units = copy.deepcopy(list(self.offline_movie.units))
            self.movie_commands = list(self.offline_movie.commands)
            self.movie_checkpoints = checkpoints_list_to_dict(self.offline_movie.checkpoints)
            self._refresh_command_table()
            self.var_toast.set(f"Loaded offline branch '{br.name}'")

    def _rename_selected_branch(self) -> None:
        br = self._selected_branch()
        if br is None:
            return
        new_name = simpledialog.askstring("Rename Branch", "New branch name:", initialvalue=br.name, parent=self.root)
        if not new_name or not new_name.strip():
            return
        new_notes = simpledialog.askstring("Branch Notes", "Notes:", initialvalue=br.notes, parent=self.root)
        self.branch_manager.rename_branch(br.map_name, br.slug, new_name, new_notes)
        self._refresh_branches(preserve_filter=True)

    def _delete_selected_branch(self) -> None:
        br = self._selected_branch()
        if br is None:
            return
        if not messagebox.askyesno("Delete Branch", f"Delete branch '{br.name}' from disk?", parent=self.root):
            return
        self.branch_manager.delete_branch(br.map_name, br.slug)
        self._refresh_branches(preserve_filter=True)

    def _current_timeline_branch_info(self) -> BranchInfo:
        st = self.latest_state or {}
        mv = st.get("movie") or {}
        hdr = self.movie_header or {}
        return BranchInfo(
            name="<Current Timeline>",
            slug="__current__",
            map_name=self._active_map_name(),
            tick=int(st.get("tick", hdr.get("totalTicks", 0)) or 0),
            igt_ms=int(st.get("igtMs", 0) or 0),
            total_ticks=int(mv.get("totalTicks", hdr.get("totalTicks", 0)) or 0),
            command_count=len(self.movie_commands),
            rerecord_count=int(mv.get("rerecordCount", hdr.get("rerecordCount", 0)) or 0),
            combined_sha256="",
            saved_utc="live",
            notes="Active in-memory timeline",
            movie_path="",
        )

    def _open_branch_diff_dialog(self) -> None:
        if not self.branches:
            self._refresh_branches()
        if not self.branches:
            self.var_toast.set("Save at least one named branch first to compare.")
            return
        selected = self._selected_branch() or self.branches[0]
        BranchDiffDialog(
            parent=self.root,
            branch_manager=self.branch_manager,
            branches=list(self.branches),
            current_info=self._current_timeline_branch_info(),
            current_commands=copy.deepcopy(self.movie_commands),
            initial_left_name=selected.name,
            initial_right_name=(
                self.branches[1].name
                if len(self.branches) >= 2 and selected.name == self.branches[0].name
                else "<Current Timeline>"
            ),
        )
