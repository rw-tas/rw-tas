"""Shared constants, numeric input validators, and dark theme styling for TAStudio."""

from __future__ import annotations

import re
import tkinter as tk
from tkinter import ttk

DEFAULT_EXAMPLE_SCRIPT = """# RW-TAS Python Scripting Console (`ctx` is bound to the live agent / offline movie)
# Example: fan out all player mobile units simultaneously on tick + 2
state = ctx.live_state()
tick = int(state.get("tick", 0)) + 2
team = int(state.get("playerTeamId", 0))
units = [u for u in ctx.live_units(team=team) if not u.get("isBuilding")]
print(f"Scheduling fan-out for {len(units)} unit(s) at T{tick}")
for i, u in enumerate(units):
    ang = (i / max(1, len(units))) * math.tau
    ctx.attack_move(tick, [u["id"]], u["x"] + math.cos(ang) * 120.0, u["y"] + math.sin(ang) * 120.0)
"""

SPEED_CHOICES = ["0.1x", "0.25x", "0.5x", "1.0x", "2.0x", "4.0x", "10.0x", "TURBO"]
WAYPOINT_TYPES = [
    "move",
    "attackMove",
    "attack",
    "build",
    "repair",
    "reclaim",
    "patrol",
    "guard",
    "follow",
    "loadInto",
    "loadUp",
]

_RE_UINT = re.compile(r"[0-9]*")
_RE_INT = re.compile(r"-?[0-9]*")
_RE_UFLOAT = re.compile(r"[0-9]*\.?[0-9]*")
_RE_FLOAT = re.compile(r"-?[0-9]*\.?[0-9]*")
_RE_UNIT_ID_LIST = re.compile(r"[0-9, ]*")
_RE_CMD_RANGE_LIST = re.compile(r"[0-9,\- ]*")


def is_valid_uint_input(text: str) -> bool:
    """Allow empty string or non-negative ASCII integer digits during typing."""
    return _RE_UINT.fullmatch(text) is not None


def is_valid_int_input(text: str) -> bool:
    """Allow empty string, '-', or signed ASCII integer digits during typing."""
    return _RE_INT.fullmatch(text) is not None


def is_valid_ufloat_input(text: str) -> bool:
    """Allow empty string or non-negative ASCII decimal number during typing."""
    return _RE_UFLOAT.fullmatch(text) is not None


def is_valid_float_input(text: str) -> bool:
    """Allow empty string, '-', '.', or signed ASCII decimal number during typing."""
    return _RE_FLOAT.fullmatch(text) is not None


def is_valid_unit_id_list_input(text: str) -> bool:
    """Allow ASCII digits, commas, and spaces for comma-separated unit ID lists."""
    return _RE_UNIT_ID_LIST.fullmatch(text) is not None


def is_valid_cmd_range_input(text: str) -> bool:
    """Allow ASCII digits, commas, hyphens, and spaces for command index ranges (e.g. '0, 2-4')."""
    return _RE_CMD_RANGE_LIST.fullmatch(text) is not None


def apply_dark_theme(root: tk.Tk) -> None:
    """Configures TAStudio's dark Nord-inspired ttk clam theme on `root`."""
    style = ttk.Style(root)
    try:
        style.theme_use("clam")
    except tk.TclError:
        pass
    bg = "#1e222a"
    panel = "#252a34"
    entry_bg = "#141820"
    entry_fg = "#eceff4"
    fg = "#e5e9f0"
    muted_fg = "#6c7689"
    accent = "#4c9aff"
    sel_bg = "#2e4c7d"
    sel_fg = "#ffffff"

    root.configure(bg=bg)
    # Ensure ttk.Combobox dropdown popups (classic Tk Listbox) use dark bg + readable light fg
    root.option_add("*TCombobox*Listbox.background", entry_bg)
    root.option_add("*TCombobox*Listbox.foreground", entry_fg)
    root.option_add("*TCombobox*Listbox.selectBackground", sel_bg)
    root.option_add("*TCombobox*Listbox.selectForeground", sel_fg)
    root.option_add("*TCombobox*Listbox.font", ("Segoe UI", 9))

    style.configure(".", background=bg, foreground=fg, fieldbackground=panel, bordercolor="#3b4252")
    style.configure("TFrame", background=bg)
    style.configure("TLabelframe", background=bg, foreground="#88c0d0")
    style.configure("TLabelframe.Label", background=bg, foreground="#88c0d0", font=("Segoe UI", 9, "bold"))
    style.configure("TLabel", background=bg, foreground=fg, font=("Segoe UI", 9))
    style.configure("TCheckbutton", background=bg, foreground=fg)
    style.map(
        "TCheckbutton",
        background=[("active", bg)],
        foreground=[("disabled", muted_fg)],
        indicatorcolor=[("selected", accent), ("!selected", entry_bg)],
    )
    style.configure(
        "TEntry",
        fieldbackground=entry_bg,
        background=entry_bg,
        foreground=entry_fg,
        insertcolor=entry_fg,
        selectbackground=sel_bg,
        selectforeground=sel_fg,
        bordercolor="#3b4252",
    )
    style.map(
        "TEntry",
        fieldbackground=[("disabled", "#1b2029"), ("readonly", "#1b2029")],
        foreground=[("disabled", muted_fg), ("readonly", "#d8dee9")],
        bordercolor=[("focus", accent)],
    )
    style.configure(
        "TCombobox",
        fieldbackground=entry_bg,
        background="#2e3440",
        foreground=entry_fg,
        arrowcolor=entry_fg,
        insertcolor=entry_fg,
        selectbackground=sel_bg,
        selectforeground=sel_fg,
        bordercolor="#3b4252",
    )
    style.map(
        "TCombobox",
        fieldbackground=[("readonly", entry_bg), ("disabled", "#1b2029")],
        background=[("active", "#3b4252"), ("pressed", "#3b4252"), ("disabled", bg)],
        foreground=[("readonly", entry_fg), ("disabled", muted_fg)],
        arrowcolor=[("disabled", muted_fg)],
        selectbackground=[("readonly", entry_bg)],
        selectforeground=[("readonly", entry_fg)],
        bordercolor=[("focus", accent)],
    )
    style.configure("TButton", background="#2e3440", foreground=fg, padding=(7, 3))
    style.map("TButton", background=[("active", "#3b4252"), ("disabled", bg)], foreground=[("disabled", muted_fg)])
    style.configure("Accent.TButton", background=accent, foreground="#0b1020", font=("Segoe UI", 9, "bold"))
    style.map(
        "Accent.TButton",
        background=[("active", "#6cb0ff"), ("disabled", "#2e3440")],
        foreground=[("disabled", muted_fg)],
    )
    style.configure("TNotebook", background=bg, borderwidth=0)
    style.configure("TNotebook.Tab", background="#2e3440", foreground=fg, padding=(12, 5))
    style.map("TNotebook.Tab", background=[("selected", "#3b4252")], foreground=[("selected", "#88c0d0")])
    style.configure(
        "Treeview",
        background="#191d24",
        fieldbackground="#191d24",
        foreground=fg,
        rowheight=22,
        font=("Consolas", 9),
    )
    style.configure("Treeview.Heading", background="#2e3440", foreground="#88c0d0", font=("Segoe UI", 9, "bold"))
    style.map("Treeview", background=[("selected", sel_bg)])
