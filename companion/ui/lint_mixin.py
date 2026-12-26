"""Phase 8 Symbolic Unit ID Shift Repair & Movie Linter tab mixin for TAStudio."""

from __future__ import annotations

import queue
import tkinter as tk
from collections.abc import Callable
from concurrent.futures import Future
from tkinter import ttk
from typing import TYPE_CHECKING, Any

from ..logging_setup import get_companion_logger
from ..rwtas_client import RwTasClient

_LOG = get_companion_logger("lint")


class LintMixin:
    """Provides the Lint & Remap tab, dry-run verify, report rendering, and one-click apply."""

    notebook: ttk.Notebook
    lint_tab: ttk.Frame
    _ui_queue: queue.Queue[tuple[str, Any]]
    client: RwTasClient | None
    var_toast: tk.StringVar
    _vcmd_uint: tuple[str, str]
    _lint_last_report: dict[str, Any] | None
    var_lint_cp_interval: tk.StringVar
    var_lint_verify_cp: tk.BooleanVar
    var_lint_write_cp: tk.BooleanVar
    var_lint_status: tk.StringVar
    btn_lint_apply: ttk.Button
    lint_issues_tree: ttk.Treeview
    lint_cp_tree: ttk.Treeview

    if TYPE_CHECKING:

        def _submit_rpc(self, fn: Callable[[], Any], *, label: str = "rpc") -> Future[Any] | None:
            return None

        def _rpc_async(self, method: str, params: dict[str, Any] | None = None, refresh_movie: bool = False) -> None:
            return None

        def _push_undo(self, label: str, before_commands: list[dict[str, Any]] | None = None) -> None:
            return None

        def _export_diagnostic_bundle(self, parent: tk.Misc | None = None) -> None:
            return None

    def _build_lint_tab(self) -> None:
        tab = ttk.Frame(self.notebook, padding=6)
        self.lint_tab = tab
        self.notebook.add(tab, text="Lint & Remap")

        bar = ttk.Frame(tab)
        bar.pack(fill="x", pady=(0, 6))
        ttk.Button(
            bar,
            text="Dry-Run Verify (T0)",
            style="Accent.TButton",
            command=self._run_lint_verify,
        ).pack(side="left", padx=(0, 4))
        ttk.Button(bar, text="Cancel", command=self._cancel_lint_verify).pack(side="left", padx=2)
        ttk.Separator(bar, orient="vertical").pack(side="left", fill="y", padx=6)
        self.btn_lint_apply = ttk.Button(
            bar,
            text="Apply Remaps & Checkpoints",
            command=self._apply_lint_report,
            state="disabled",
        )
        self.btn_lint_apply.pack(side="left", padx=2)
        ttk.Separator(bar, orient="vertical").pack(side="left", fill="y", padx=6)
        ttk.Label(bar, text="CP Interval:").pack(side="left")
        ttk.Entry(
            bar, textvariable=self.var_lint_cp_interval, width=6, validate="key", validatecommand=self._vcmd_uint
        ).pack(side="left", padx=(2, 8))
        ttk.Checkbutton(bar, text="Verify Checkpoints", variable=self.var_lint_verify_cp).pack(side="left", padx=(0, 8))
        ttk.Checkbutton(bar, text="Write Checkpoints on Apply", variable=self.var_lint_write_cp).pack(side="left")
        ttk.Button(
            bar,
            text="Export Diagnostics...",
            command=self._export_diagnostic_bundle,
        ).pack(side="right", padx=(6, 0))

        status_bar = ttk.Frame(tab)
        status_bar.pack(fill="x", pady=(0, 6))
        ttk.Label(status_bar, textvariable=self.var_lint_status, font=("Consolas", 9), foreground="#ebcb8b").pack(
            side="left"
        )
        ttk.Label(
            status_bar,
            text="Tip: Double-click any issue row to seek to that tick",
            font=("Segoe UI", 8),
            foreground="#81a1c1",
        ).pack(side="right")

        paned = ttk.PanedWindow(tab, orient="vertical")
        paned.pack(fill="both", expand=True)

        issue_frm = ttk.LabelFrame(paned, text="Diagnostic Issues & Proposed Unit ID Remaps", padding=4)
        paned.add(issue_frm, weight=3)
        icols = ("tick", "seq", "sev", "category", "field", "unit_id", "expected", "proposed", "reason", "detail")
        self.lint_issues_tree = ttk.Treeview(issue_frm, columns=icols, show="headings", selectmode="browse")
        iheaders = {
            "tick": "Tick",
            "seq": "Seq",
            "sev": "Sev",
            "category": "Category",
            "field": "Field",
            "unit_id": "Unit ID",
            "expected": "Expected",
            "proposed": "Proposed",
            "reason": "Match",
            "detail": "Detail",
        }
        iwidths = {
            "tick": 55,
            "seq": 38,
            "sev": 58,
            "category": 145,
            "field": 95,
            "unit_id": 65,
            "expected": 120,
            "proposed": 115,
            "reason": 115,
            "detail": 340,
        }
        for c in icols:
            self.lint_issues_tree.heading(c, text=iheaders[c])
            self.lint_issues_tree.column(c, width=iwidths[c], anchor="w")
        isb = ttk.Scrollbar(issue_frm, orient="vertical", command=self.lint_issues_tree.yview)
        self.lint_issues_tree.configure(yscrollcommand=isb.set)
        self.lint_issues_tree.pack(side="left", fill="both", expand=True)
        isb.pack(side="right", fill="y")
        self.lint_issues_tree.bind("<Double-1>", self._on_lint_issue_double_click)

        cp_frm = ttk.LabelFrame(paned, text="SHA-256 Verification Checkpoints", padding=4)
        paned.add(cp_frm, weight=1)
        cpcols = ("tick", "status", "expected_sha", "actual_sha")
        self.lint_cp_tree = ttk.Treeview(cp_frm, columns=cpcols, show="headings", selectmode="browse")
        cpheaders = {
            "tick": "Tick",
            "status": "Status",
            "expected_sha": "Expected SHA-256",
            "actual_sha": "Actual SHA-256",
        }
        cpwidths = {"tick": 70, "status": 95, "expected_sha": 320, "actual_sha": 320}
        for c in cpcols:
            self.lint_cp_tree.heading(c, text=cpheaders[c])
            self.lint_cp_tree.column(c, width=cpwidths[c], anchor="w")
        cpsb = ttk.Scrollbar(cp_frm, orient="vertical", command=self.lint_cp_tree.yview)
        self.lint_cp_tree.configure(yscrollcommand=cpsb.set)
        self.lint_cp_tree.pack(side="left", fill="both", expand=True)
        cpsb.pack(side="right", fill="y")

    def _run_lint_verify(self) -> None:
        cli = self.client
        if cli is None or not cli.connected:
            self.var_toast.set("Connect to RW-TAS agent first.")
            return
        try:
            cp_interval = max(0, int(self.var_lint_cp_interval.get().strip() or "600"))
        except ValueError:
            self.var_toast.set("CP Interval must be a non-negative integer.")
            return
        verify_cp = bool(self.var_lint_verify_cp.get())
        write_cp = bool(self.var_lint_write_cp.get())
        self.btn_lint_apply.configure(state="disabled")
        self.var_lint_status.set("Starting dry-run verification from T0...")

        def worker() -> None:
            try:
                res = cli.verify_movie(
                    apply=False,
                    verify_checkpoints=verify_cp,
                    checkpoint_interval=cp_interval,
                    write_checkpoints=write_cp,
                )
                if res.get("completedImmediately"):
                    rpt = cli.get_lint_report()
                    self._ui_queue.put(("lint_report", rpt))
            except Exception as exc:
                _LOG.warning("movie.verify failed: %s", exc, exc_info=True)
                self._ui_queue.put(("rpc_err", ("movie.verify", str(exc))))

        self._submit_rpc(worker, label="movie.verify")

    def _cancel_lint_verify(self) -> None:
        if self.client is None or not self.client.connected:
            return
        self._rpc_async("movie.lintCancel")

    def _fetch_lint_report_async(self) -> None:
        cli = self.client
        if cli is None or not cli.connected:
            return

        def worker() -> None:
            try:
                rpt = cli.get_lint_report()
                self._ui_queue.put(("lint_report", rpt))
            except Exception as exc:
                _LOG.warning("movie.lintReport failed: %s", exc, exc_info=True)
                self._ui_queue.put(("rpc_err", ("movie.lintReport", str(exc))))

        self._submit_rpc(worker, label="movie.lintReport")

    def _render_lint_report(self, report: dict[str, Any]) -> None:
        if not isinstance(report, dict):
            return
        self._lint_last_report = report
        for row in self.lint_issues_tree.get_children():
            self.lint_issues_tree.delete(row)
        for row in self.lint_cp_tree.get_children():
            self.lint_cp_tree.delete(row)

        issues = report.get("issues") or []
        for idx, iss in enumerate(issues):
            exp_txt = iss.get("expectedTag") or iss.get("expectedType") or ""
            prop_id = iss.get("proposedUnitId")
            prop_txt = ""
            if prop_id is not None:
                prop_tag = iss.get("proposedTag")
                prop_txt = f"#{prop_id} ({prop_tag})" if prop_tag else f"#{prop_id}"
            self.lint_issues_tree.insert(
                "",
                "end",
                iid=str(idx),
                values=(
                    iss.get("tick", 0),
                    iss.get("seq", 0),
                    str(iss.get("severity", "")).upper(),
                    iss.get("category", ""),
                    iss.get("field", ""),
                    iss.get("unitId", ""),
                    exp_txt,
                    prop_txt,
                    iss.get("matchReason", ""),
                    iss.get("detail", ""),
                ),
            )

        cps = report.get("checkpoints") or []
        for idx, cp in enumerate(cps):
            self.lint_cp_tree.insert(
                "",
                "end",
                iid=str(idx),
                values=(
                    cp.get("tick", 0),
                    str(cp.get("status", "")).upper(),
                    cp.get("expectedSha256", "(none)"),
                    cp.get("actualSha256", ""),
                ),
            )

        completed = bool(report.get("completed", False))
        applied = bool(report.get("applied", False))
        remappable = int(report.get("remappableCount", 0))
        tags_backfilled = int(report.get("tagsBackfilledCount", 0))
        cp_count = int(report.get("checkpointCheckedCount", 0))
        cp_bad = int(report.get("checkpointMismatchCount", 0))
        can_apply = completed and not applied and (
            remappable > 0 or tags_backfilled > 0 or (self.var_lint_write_cp.get() and cp_count > 0)
        )
        self.btn_lint_apply.configure(state="normal" if can_apply else "disabled")
        tag = "APPLIED" if applied else ("DONE" if completed else "CANCELLED")
        tags_txt = f" | Tags: +{tags_backfilled}" if tags_backfilled > 0 else ""
        self.var_lint_status.set(
            f"[{tag}] Checked {report.get('commandsChecked', 0)} cmds (0 -> T{report.get('endTick', 0)}) in "
            f"{report.get('elapsedMs', 0)} ms | Issues: {len(issues)} (Remappable: {remappable}){tags_txt} | "
            f"Checkpoints: {cp_count} (Mismatches: {cp_bad})"
        )

    def _apply_lint_report(self) -> None:
        cli = self.client
        if cli is None or not cli.connected:
            return
        self._push_undo("Lint Apply Remap")
        write_cp = bool(self.var_lint_write_cp.get())

        def worker() -> None:
            try:
                res = cli.apply_lint_report(apply_remaps=True, write_checkpoints=write_cp, increment_rerecord=False)
                self._ui_queue.put(("lint_applied", res))
            except Exception as exc:
                _LOG.warning("movie.applyLint failed: %s", exc, exc_info=True)
                self._ui_queue.put(("rpc_err", ("movie.applyLint", str(exc))))

        self._submit_rpc(worker, label="movie.applyLint")

    def _on_lint_issue_double_click(self, _event: Any) -> None:
        sel = self.lint_issues_tree.selection()
        if not sel:
            return
        vals = self.lint_issues_tree.item(sel[0], "values")
        if not vals:
            return
        try:
            target_tick = int(vals[0])
        except (ValueError, TypeError):
            return
        if self.client is not None and self.client.connected:
            self._rpc_async("seek.toTick", {"tick": target_tick})
