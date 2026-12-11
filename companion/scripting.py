"""Python scripting hooks & sandboxed macro/optimizer runner for RW-TAS.

Security model (defense in depth for untrusted / copy-pasted scripts):
- Parsing, mode detection, and IDE inspection use pure static AST analysis (`ast.parse`)
  and NEVER execute user code.
- Before execution, `validate_script_source()` walks the full AST and rejects unsafe
  imports (os, sys, subprocess, socket, pathlib, etc.), dunder attribute/name access
  (`__class__`, `__subclasses__`, `__globals__`, etc.), frame/code introspection, and
  dangerous builtins (`open`, `exec`, `eval`, `compile`, `getattr`, etc.).
- Execution runs with a strictly whitelisted `__builtins__` dictionary, a restricted
  `__import__` hook allowing only pure-math/data stdlib modules, and a `sys.settrace`
  runtime step/wall-clock/cancellation guard so runaway loops (`while True:`) cannot
  freeze TAStudio.
"""

from __future__ import annotations

import ast
import contextlib
import io
import json
import math
import random
import sys
import threading
import time
import traceback
from collections.abc import Callable, Iterable, Sequence
from types import FrameType
from typing import Any, TypeVar

from .rwtas_format import RwtasMovie

# ---------------------------------------------------------------------------
# Static AST Safety Validator & Restricted Sandbox
# ---------------------------------------------------------------------------

MAX_SCRIPT_CHARS = 200_000
DEFAULT_SCRIPT_TIMEOUT_S = 5.0
DEFAULT_SCRIPT_MAX_STEPS = 500_000
DEFAULT_CALLBACK_TIMEOUT_S = 2.0
DEFAULT_CALLBACK_MAX_STEPS = 200_000

_SCRIPT_FILENAME = "<rwtas-script>"
_OPT_SCRIPT_FILENAME = "<rwtas-optimizer-script>"
_SANDBOX_FILENAMES = frozenset({_SCRIPT_FILENAME, _OPT_SCRIPT_FILENAME})
_T = TypeVar("_T")

SAFE_IMPORT_MODULES = frozenset(
    {
        "math",
        "json",
        "random",
        "statistics",
        "itertools",
        "functools",
        "collections",
        "typing",
    }
)

BLOCKED_ATTR_NAMES = frozenset(
    {
        "gi_frame",
        "gi_code",
        "gi_yieldfrom",
        "cr_frame",
        "cr_code",
        "cr_await",
        "ag_frame",
        "ag_code",
        "f_globals",
        "f_locals",
        "f_builtins",
        "f_back",
        "f_code",
        "tb_frame",
        "tb_next",
        "func_globals",
        "func_code",
        "func_closure",
        "func_defaults",
        "im_func",
        "im_self",
        "im_class",
        "client",
        "offline_movie",
        "_client",
        "_offline_movie",
        "_staged",
    }
)

BLOCKED_NAMES = frozenset(
    {
        "open",
        "exec",
        "eval",
        "compile",
        "__import__",
        "getattr",
        "setattr",
        "delattr",
        "hasattr",
        "globals",
        "locals",
        "vars",
        "dir",
        "breakpoint",
        "input",
        "memoryview",
        "type",
        "object",
        "super",
        "classmethod",
        "staticmethod",
        "property",
        "help",
        "exit",
        "quit",
        "license",
        "credits",
        "copyright",
    }
)


class ScriptSecurityError(ValueError):
    """Raised when a script violates the RW-TAS static or runtime safety policy."""

    def __init__(self, message: str, lineno: int | None = None) -> None:
        self.lineno = lineno
        prefix = f"Line {lineno}: " if lineno is not None else ""
        super().__init__(f"{prefix}{message}")


class ScriptTimeoutError(BaseException):
    """Raised by the `sys.settrace` runtime guard when a script exceeds its step limit,
    wall-clock timeout, or is cancelled by the user.

    Inherits from `BaseException` (and bare `except:` is disallowed by static validation)
    so user `except Exception:` blocks inside infinite loops cannot swallow it.
    """


def _safe_pow(base: Any, exp: Any, mod: Any = None) -> Any:
    if mod is None and isinstance(base, int) and isinstance(exp, int) and abs(exp) > 10_000:
        raise ScriptSecurityError("Blocked huge integer exponentiation in pow() (DoS protection).")
    if mod is None:
        return pow(base, exp)
    return pow(base, exp, mod)


def _run_with_trace_guard(
    fn: Callable[[], _T],
    *,
    timeout_s: float,
    max_steps: int,
    cancel_event: threading.Event | None = None,
    script_filenames: frozenset[str] = _SANDBOX_FILENAMES,
) -> _T:
    """Executes `fn()` on the current thread under a per-thread `sys.settrace` step/time guard."""
    limit_steps = max(1, int(max_steps))
    limit_timeout = max(0.05, float(timeout_s))
    deadline = time.monotonic() + limit_timeout
    steps = 0

    def _trace(frame: FrameType, event: str, _arg: Any) -> Any:
        nonlocal steps
        if frame.f_code.co_filename not in script_filenames:
            return None
        if event in ("call", "line"):
            steps += 1
            if steps > limit_steps:
                raise ScriptTimeoutError(
                    f"Script exceeded maximum execution step limit ({limit_steps:,} steps). "
                    "Check for infinite or runaway loops."
                )
            if (steps & 0xFF) == 0 or event == "call":
                if cancel_event is not None and cancel_event.is_set():
                    raise ScriptTimeoutError("Script execution cancelled by user.")
                if time.monotonic() >= deadline:
                    raise ScriptTimeoutError(
                        f"Script timed out after {limit_timeout:.2f}s. Check for infinite loops."
                    )
        return _trace

    prev_trace = sys.gettrace()
    sys.settrace(_trace)
    try:
        return fn()
    finally:
        sys.settrace(prev_trace)


def _wrap_guarded_callable(
    fn: Callable[..., Any],
    *,
    timeout_s: float,
    max_steps: int,
    cancel_event: threading.Event | None = None,
) -> Callable[..., Any]:
    """Wraps a user-defined optimizer `build`/`score` callback in the runtime loop/timeout guard."""

    def _guarded(*args: Any, **kwargs: Any) -> Any:
        return _run_with_trace_guard(
            lambda: fn(*args, **kwargs),
            timeout_s=timeout_s,
            max_steps=max_steps,
            cancel_event=cancel_event,
        )

    return _guarded


def _safe_import(
    name: str,
    globals_: Any = None,
    locals_: Any = None,
    fromlist: Sequence[str] = (),
    level: int = 0,
) -> Any:
    if level != 0:
        raise ScriptSecurityError("Relative imports are not allowed in TAS scripts.")
    root = name.split(".", 1)[0]
    if root not in SAFE_IMPORT_MODULES:
        raise ScriptSecurityError(
            f"Blocked unsafe import '{name}'. Only pure math/data modules are allowed: "
            f"{', '.join(sorted(SAFE_IMPORT_MODULES))}."
        )
    return __import__(name, globals_, locals_, fromlist, 0)


SAFE_BUILTINS: dict[str, Any] = {
    "__import__": _safe_import,
    "abs": abs,
    "all": all,
    "any": any,
    "bool": bool,
    "dict": dict,
    "divmod": divmod,
    "enumerate": enumerate,
    "filter": filter,
    "float": float,
    "frozenset": frozenset,
    "int": int,
    "isinstance": isinstance,
    "len": len,
    "list": list,
    "map": map,
    "max": max,
    "min": min,
    "pow": _safe_pow,
    "print": print,
    "range": range,
    "repr": repr,
    "reversed": reversed,
    "round": round,
    "set": set,
    "slice": slice,
    "sorted": sorted,
    "str": str,
    "sum": sum,
    "tuple": tuple,
    "zip": zip,
    "True": True,
    "False": False,
    "None": None,
    "Exception": Exception,
    "ValueError": ValueError,
    "KeyError": KeyError,
    "IndexError": IndexError,
    "TypeError": TypeError,
    "RuntimeError": RuntimeError,
    "ZeroDivisionError": ZeroDivisionError,
}


def _validate_import(node: ast.Import, lineno: int | None) -> None:
    for alias in node.names:
        root = alias.name.split(".", 1)[0]
        if root not in SAFE_IMPORT_MODULES:
            raise ScriptSecurityError(
                f"Blocked unsafe import '{alias.name}'. TAS scripts cannot access files, "
                f"network, or system commands (allowed: {', '.join(sorted(SAFE_IMPORT_MODULES))}).",
                lineno=lineno,
            )


def _validate_import_from(node: ast.ImportFrom, lineno: int | None) -> None:
    if node.level and node.level > 0:
        raise ScriptSecurityError("Blocked relative import in TAS script.", lineno=lineno)
    mod = node.module or ""
    root = mod.split(".", 1)[0]
    if root not in SAFE_IMPORT_MODULES:
        raise ScriptSecurityError(
            f"Blocked unsafe import 'from {mod} import ...'. TAS scripts cannot access "
            f"files, network, or system commands.",
            lineno=lineno,
        )
    for alias in node.names:
        if alias.name == "*":
            raise ScriptSecurityError("Wildcard 'import *' is not allowed in TAS scripts.", lineno=lineno)
        if alias.name.startswith("_"):
            raise ScriptSecurityError(
                f"Importing private symbol '{alias.name}' is not allowed.", lineno=lineno
            )


def _validate_ast_node(node: ast.AST) -> None:
    lineno = getattr(node, "lineno", None)
    if isinstance(node, ast.Import):
        _validate_import(node, lineno)
    elif isinstance(node, ast.ImportFrom):
        _validate_import_from(node, lineno)
    elif isinstance(node, ast.Attribute):
        if node.attr.startswith("__") or node.attr in BLOCKED_ATTR_NAMES:
            raise ScriptSecurityError(
                f"Blocked restricted attribute access '.{node.attr}' (sandbox protection).",
                lineno=lineno,
            )
    elif isinstance(node, ast.Name):
        if node.id.startswith("__") or node.id in BLOCKED_NAMES:
            raise ScriptSecurityError(
                f"Blocked restricted builtin/identifier '{node.id}' (sandbox protection).",
                lineno=lineno,
            )
    elif isinstance(node, ast.FunctionDef) and node.name.startswith("__"):
        raise ScriptSecurityError(f"Defining dunder function '{node.name}' is not allowed.", lineno=lineno)
    elif isinstance(node, ast.ClassDef) and node.name.startswith("__"):
        raise ScriptSecurityError(f"Defining dunder class '{node.name}' is not allowed.", lineno=lineno)
    elif isinstance(node, ast.ExceptHandler) and node.type is None:
        raise ScriptSecurityError(
            "Bare 'except:' is not allowed in TAS scripts; use 'except Exception:' instead.",
            lineno=lineno,
        )


def validate_script_source(source: str) -> ast.Module:
    """Statically parses and validates a user TAS script without executing any code.

    Raises `ScriptSecurityError` if the script attempts unsafe imports, file/network/OS
    access, dunder sandbox escapes, or forbidden builtins, and `SyntaxError` on invalid
    Python syntax.
    """
    if len(source) > MAX_SCRIPT_CHARS:
        raise ScriptSecurityError(f"Script exceeds maximum allowed size ({MAX_SCRIPT_CHARS} chars).")
    tree = ast.parse(source, filename="<rwtas-script>", mode="exec")
    for node in ast.walk(tree):
        _validate_ast_node(node)
    return tree


def detect_script_mode(source: str) -> str:
    """Statically detects whether `source` is an `'optimizer'` or `'macro'` script.

    Never executes user code. Returns `'optimizer'` when top-level statements define
    both `PARAMS` and `def build(...)`, otherwise `'macro'`.
    """
    try:
        tree = ast.parse(source, filename="<rwtas-script>", mode="exec")
    except SyntaxError:
        return "macro"
    has_params = False
    has_build = False
    for stmt in tree.body:
        if isinstance(stmt, ast.Assign):
            for target in stmt.targets:
                if isinstance(target, ast.Name) and target.id == "PARAMS":
                    has_params = True
        elif isinstance(stmt, ast.AnnAssign):
            if isinstance(stmt.target, ast.Name) and stmt.target.id == "PARAMS":
                has_params = True
        elif isinstance(stmt, ast.FunctionDef) and stmt.name == "build":
            has_build = True
    return "optimizer" if (has_params and has_build) else "macro"


# ---------------------------------------------------------------------------
# High-Level Script Context (`ctx`)
# ---------------------------------------------------------------------------


class TasScriptContext:
    """High-level builder & live-telemetry API exposed as `ctx` to user TAS scripts."""

    def __init__(
        self,
        client: Any = None,
        offline_movie: RwtasMovie | None = None,
        default_team: int = 0,
    ):
        self.client = client
        self.offline_movie = offline_movie
        self.default_team = int(default_team)
        self._staged: list[dict[str, Any]] = []

    @property
    def staged_commands(self) -> list[dict[str, Any]]:
        """List of commands staged so far by this script."""
        return list(self._staged)

    @property
    def tick(self) -> int:
        """Current live simulation tick (or 0 when running offline)."""
        if self.client is None or not self.client.connected:
            return 0
        return int(self.live_state().get("tick", 0))

    @property
    def team(self) -> int:
        """Current player team ID from live state (or default_team when offline)."""
        if self.client is None or not self.client.connected:
            return self.default_team
        return int(self.live_state().get("playerTeamId", self.default_team))

    def _base_cmd(
        self,
        tick: int,
        unit_ids: Iterable[int],
        team: int | None = None,
        queue: bool = False,
        replace: bool = False,
    ) -> dict[str, Any]:
        cmd: dict[str, Any] = {
            "record": "cmd",
            "tick": max(0, int(tick)),
            "team": self.default_team if team is None else int(team),
            "units": [int(u) for u in unit_ids],
        }
        if queue:
            cmd["queue"] = True
        if replace:
            cmd["replace"] = True
        return cmd

    def move(
        self,
        tick: int,
        unit_ids: Iterable[int],
        x: float,
        y: float,
        queue: bool = False,
        team: int | None = None,
    ) -> dict[str, Any]:
        """Issue a Move waypoint at `tick` for `unit_ids` to world `(x, y)`."""
        cmd = self._base_cmd(tick, unit_ids, team=team, queue=queue)
        cmd["wp"] = {"type": "move", "x": float(x), "y": float(y)}
        self._staged.append(cmd)
        return cmd

    def move_path(
        self,
        tick: int,
        unit_ids: Iterable[int],
        waypoints: Sequence[tuple[float, float]],
        attack_move: bool = False,
        team: int | None = None,
    ) -> list[dict[str, Any]]:
        """Queue a multi-waypoint route `[(x1, y1), (x2, y2), ...]` starting on `tick`."""
        ids = [int(u) for u in unit_ids]
        out: list[dict[str, Any]] = []
        for idx, pt in enumerate(waypoints):
            x, y = float(pt[0]), float(pt[1])
            q = idx > 0
            if attack_move:
                out.append(self.attack_move(tick, ids, x, y, queue=q, team=team))
            else:
                out.append(self.move(tick, ids, x, y, queue=q, team=team))
        return out

    def attack_move(
        self,
        tick: int,
        unit_ids: Iterable[int],
        x: float,
        y: float,
        queue: bool = False,
        team: int | None = None,
    ) -> dict[str, Any]:
        """Issue an Attack-Move waypoint at `tick` for `unit_ids` to `(x, y)`."""
        cmd = self._base_cmd(tick, unit_ids, team=team, queue=queue)
        cmd["wp"] = {"type": "attackMove", "x": float(x), "y": float(y)}
        self._staged.append(cmd)
        return cmd

    def attack_unit(
        self,
        tick: int,
        unit_ids: Iterable[int],
        target_unit_id: int,
        x: float = 0.0,
        y: float = 0.0,
        queue: bool = False,
        team: int | None = None,
    ) -> dict[str, Any]:
        """Focus-fire a specific `target_unit_id` at `tick`."""
        cmd = self._base_cmd(tick, unit_ids, team=team, queue=queue)
        cmd["wp"] = {
            "type": "attack",
            "x": float(x),
            "y": float(y),
            "targetUnit": int(target_unit_id),
        }
        self._staged.append(cmd)
        return cmd

    def build(
        self,
        tick: int,
        builder_ids: Iterable[int],
        build_type: str,
        x: float,
        y: float,
        build_queue: int = 1,
        queue: bool = False,
        team: int | None = None,
    ) -> dict[str, Any]:
        """Order builders to construct `build_type` at `(x, y)`."""
        cmd = self._base_cmd(tick, builder_ids, team=team, queue=queue)
        cmd["wp"] = {
            "type": "build",
            "buildType": str(build_type),
            "buildQueue": int(build_queue),
            "x": float(x),
            "y": float(y),
        }
        self._staged.append(cmd)
        return cmd

    def repair(
        self,
        tick: int,
        builder_ids: Iterable[int],
        target_unit_id: int,
        queue: bool = False,
        team: int | None = None,
    ) -> dict[str, Any]:
        """Order builders to repair `target_unit_id`."""
        cmd = self._base_cmd(tick, builder_ids, team=team, queue=queue)
        cmd["wp"] = {"type": "repair", "x": 0.0, "y": 0.0, "targetUnit": int(target_unit_id)}
        self._staged.append(cmd)
        return cmd

    def reclaim(
        self,
        tick: int,
        builder_ids: Iterable[int],
        target_unit_id: int,
        queue: bool = False,
        team: int | None = None,
    ) -> dict[str, Any]:
        """Order builders to reclaim `target_unit_id`."""
        cmd = self._base_cmd(tick, builder_ids, team=team, queue=queue)
        cmd["wp"] = {"type": "reclaim", "x": 0.0, "y": 0.0, "targetUnit": int(target_unit_id)}
        self._staged.append(cmd)
        return cmd

    def patrol(
        self,
        tick: int,
        unit_ids: Iterable[int],
        x: float,
        y: float,
        queue: bool = False,
        team: int | None = None,
    ) -> dict[str, Any]:
        """Issue a Patrol waypoint to `(x, y)`."""
        cmd = self._base_cmd(tick, unit_ids, team=team, queue=queue)
        cmd["wp"] = {"type": "patrol", "x": float(x), "y": float(y)}
        self._staged.append(cmd)
        return cmd

    def queue_action(
        self,
        tick: int,
        unit_ids: Iterable[int],
        action_id: str,
        x: float | None = None,
        y: float | None = None,
        target_unit: int = -1,
        team: int | None = None,
    ) -> dict[str, Any]:
        """Trigger a unit/factory action (e.g., build queue item or ability)."""
        cmd = self._base_cmd(tick, unit_ids, team=team)
        cmd["action"] = str(action_id)
        if x is not None and y is not None:
            cmd["actionX"] = float(x)
            cmd["actionY"] = float(y)
        if target_unit >= 0:
            cmd["actionTarget"] = int(target_unit)
        self._staged.append(cmd)
        return cmd

    def rally(
        self,
        tick: int,
        factory_ids: Iterable[int],
        x: float,
        y: float,
        team: int | None = None,
    ) -> dict[str, Any]:
        """Set factory rally point to `(x, y)`."""
        cmd = self._base_cmd(tick, factory_ids, team=team)
        cmd["rallyX"] = float(x)
        cmd["rallyY"] = float(y)
        self._staged.append(cmd)
        return cmd

    def stop(self, tick: int, unit_ids: Iterable[int], team: int | None = None) -> dict[str, Any]:
        """Stop all current orders for `unit_ids` at `tick`."""
        cmd = self._base_cmd(tick, unit_ids, team=team)
        cmd["stop"] = True
        self._staged.append(cmd)
        return cmd

    def live_state(self) -> dict[str, Any]:
        """Return live RW state dict (`tick`, `igtMs`, `playerTeamId`, `victory`, `defeat`, ...)."""
        if self.client is None or not self.client.connected:
            raise RuntimeError("No live RW-TAS agent connected")
        return self.client.get_state()

    def live_units(self, team: int | None = None, selected_only: bool = False) -> list[dict[str, Any]]:
        """Return raw list of live unit dicts (`id`, `type`, `team`, `x`, `y`, `hp`, `maxHp`, `dead`, `isBuilding`)."""
        if self.client is None or not self.client.connected:
            raise RuntimeError("No live RW-TAS agent connected")
        return list(self.client.get_units(team=team, selected_only=selected_only).get("units", []))

    def unit(self, unit_id: int) -> dict[str, Any] | None:
        """Look up a single live unit dict by its integer `unit_id` (or `None` if not found)."""
        uid = int(unit_id)
        for u in self.live_units():
            if int(u.get("id", -1)) == uid:
                return u
        return None

    def units(
        self,
        ids: Iterable[int] | None = None,
        team: int | None = None,
        unit_type: str | None = None,
        mobile_only: bool = False,
        selected_only: bool = False,
        alive_only: bool = True,
    ) -> list[dict[str, Any]]:
        """Filter live units by `ids`, `team`, `unit_type` substring, `mobile_only`, `selected_only`, or `alive_only`."""
        id_set = {int(i) for i in ids} if ids is not None else None
        type_needle = unit_type.strip().lower() if unit_type else None
        out: list[dict[str, Any]] = []
        for u in self.live_units(team=team, selected_only=selected_only):
            if alive_only and u.get("dead"):
                continue
            if mobile_only and u.get("isBuilding"):
                continue
            if id_set is not None and int(u.get("id", -1)) not in id_set:
                continue
            if type_needle is not None and type_needle not in str(u.get("type", "")).lower():
                continue
            out.append(u)
        return out

    def flush(self) -> int:
        """Submits all staged commands to the connected agent (or offline movie) and clears the stage."""
        if not self._staged:
            return 0
        batch = list(self._staged)
        self._staged.clear()
        if self.client is not None and self.client.connected:
            res = self.client.add_commands(batch)
            return int(res.get("added", len(batch)))
        if self.offline_movie is not None:
            self.offline_movie.commands.extend(batch)
            self.offline_movie.sort_and_normalize_commands()
            return len(batch)
        return len(batch)


# ---------------------------------------------------------------------------
# Sandboxed Macro & Optimizer Script Runners
# ---------------------------------------------------------------------------


def run_script_source(
    source: str,
    ctx: TasScriptContext,
    timeout_s: float = DEFAULT_SCRIPT_TIMEOUT_S,
    max_steps: int = DEFAULT_SCRIPT_MAX_STEPS,
    cancel_event: threading.Event | None = None,
) -> tuple[bool, str, int]:
    """Validates and executes a Python TAS macro script in a restricted sandbox with loop/timeout guards."""
    buf = io.StringIO()
    try:
        tree = validate_script_source(source)
        code = compile(tree, _SCRIPT_FILENAME, "exec")
    except (ScriptSecurityError, SyntaxError) as exc:
        return False, f"[SECURITY / SYNTAX BLOCKED] {exc}", 0

    env: dict[str, Any] = {
        "__builtins__": dict(SAFE_BUILTINS),
        "ctx": ctx,
        "math": math,
        "json": json,
        "random": random,
    }
    try:
        with contextlib.redirect_stdout(buf), contextlib.redirect_stderr(buf):
            _run_with_trace_guard(
                lambda: exec(code, env, env),
                timeout_s=timeout_s,
                max_steps=max_steps,
                cancel_event=cancel_event,
            )
        flushed = ctx.flush()
        return True, buf.getvalue(), flushed
    except ScriptTimeoutError as exc:
        prefix = buf.getvalue()
        msg = f"[TIMEOUT / LOOP GUARD] {exc}"
        return False, (f"{prefix}\n{msg}" if prefix else msg), 0
    except Exception:
        return False, buf.getvalue() + "\n" + traceback.format_exc(), 0


def run_optimizer_script_source(
    source: str,
    client: Any,
    base_commands: list[dict[str, Any]],
    default_team: int = 0,
    cancel_event: threading.Event | None = None,
    on_trial: Callable[[Any, Any], None] | None = None,
    script_timeout_s: float = DEFAULT_SCRIPT_TIMEOUT_S,
    script_max_steps: int = DEFAULT_SCRIPT_MAX_STEPS,
    callback_timeout_s: float = DEFAULT_CALLBACK_TIMEOUT_S,
    callback_max_steps: int = DEFAULT_CALLBACK_MAX_STEPS,
) -> tuple[bool, str, Any | None, Any | None]:
    """Validates and runs a convention-based Optimizer script (`PARAMS`, `build`, optional `score` & `CONFIG`).

    Returns `(ok, output_text, OptimizationResult | None, TasOptimizer | None)`.
    """
    from .optimizer import (
        Choice,
        FloatRange,
        IntRange,
        TasOptimizer,
        make_script_builder,
        obj_combat_advantage,
        obj_damage_dealt,
        obj_economy,
        obj_move_closer,
        obj_victory_igt,
    )

    buf = io.StringIO()
    try:
        tree = validate_script_source(source)
        code = compile(tree, _OPT_SCRIPT_FILENAME, "exec")
    except (ScriptSecurityError, SyntaxError) as exc:
        return False, f"[SECURITY / SYNTAX BLOCKED] {exc}", None, None

    probe_ctx = TasScriptContext(client=client, default_team=default_team)
    env: dict[str, Any] = {
        "__builtins__": dict(SAFE_BUILTINS),
        "ctx": probe_ctx,
        "math": math,
        "json": json,
        "random": random,
        "IntRange": IntRange,
        "FloatRange": FloatRange,
        "Choice": Choice,
        "obj_combat_advantage": obj_combat_advantage,
        "obj_damage_dealt": obj_damage_dealt,
        "obj_economy": obj_economy,
        "obj_victory_igt": obj_victory_igt,
        "obj_move_closer": obj_move_closer,
    }
    try:
        with contextlib.redirect_stdout(buf), contextlib.redirect_stderr(buf):
            _run_with_trace_guard(
                lambda: exec(code, env, env),
                timeout_s=script_timeout_s,
                max_steps=script_max_steps,
                cancel_event=cancel_event,
            )
    except ScriptTimeoutError as exc:
        prefix = buf.getvalue()
        msg = f"[TIMEOUT / LOOP GUARD] {exc}"
        return False, (f"{prefix}\n{msg}" if prefix else msg), None, None
    except Exception:
        return False, buf.getvalue() + "\n" + traceback.format_exc(), None, None

    params_spec = env.get("PARAMS")
    build_fn = env.get("build")
    score_fn = env.get("score")
    raw_cfg = env.get("CONFIG")
    cfg: dict[str, Any] = raw_cfg if isinstance(raw_cfg, dict) else {}

    if not isinstance(params_spec, (list, tuple)) or not params_spec:
        return False, buf.getvalue() + "\nOptimizer script must define a non-empty `PARAMS = [...]` list.", None, None
    for spec in params_spec:
        if not isinstance(spec, (IntRange, FloatRange, Choice)):
            return (
                False,
                buf.getvalue() + f"\nInvalid entry in PARAMS: {spec!r}. Use IntRange, FloatRange, or Choice.",
                None,
                None,
            )
    if not callable(build_fn):
        return False, buf.getvalue() + "\nOptimizer script must define `def build(params, ctx): ...`.", None, None
    if score_fn is not None and not callable(score_fn):
        return False, buf.getvalue() + "\n`score` must be a callable `def score(m): ...`.", None, None

    baseline_tick = max(0, int(cfg.get("baseline_tick", 0)))
    auto_cutoff = bool(cfg.get("auto_cutoff", True))
    eval_tick_raw = cfg.get("eval_tick", 0 if auto_cutoff else 180)
    eval_tick = None if (auto_cutoff or eval_tick_raw is None or int(eval_tick_raw) <= 0) else int(eval_tick_raw)
    max_eval_ticks = max(1, int(cfg.get("max_eval_ticks", 5000)))
    trial_timeout = max(1.0, float(cfg.get("trial_timeout", 30.0)))
    strategy = str(cfg.get("strategy", "coordinate_descent"))
    max_trials = max(1, int(cfg.get("max_trials", 60)))
    seed = int(cfg.get("seed", 42))
    keep_base_commands = bool(cfg.get("keep_base_commands", True))

    guarded_build = _wrap_guarded_callable(
        build_fn,
        timeout_s=callback_timeout_s,
        max_steps=callback_max_steps,
        cancel_event=cancel_event,
    )
    builder = make_script_builder(guarded_build, default_team=default_team, keep_base_commands=keep_base_commands)
    objective = (
        _wrap_guarded_callable(
            score_fn,
            timeout_s=callback_timeout_s,
            max_steps=callback_max_steps,
            cancel_event=cancel_event,
        )
        if score_fn is not None
        else obj_victory_igt()
    )

    try:
        opt = TasOptimizer(
            client=client,
            base_commands=base_commands,
            baseline_tick=baseline_tick,
            eval_tick=eval_tick,
            seek_timeout_s=trial_timeout,
            stop_on_victory=bool(auto_cutoff or score_fn is None),
            auto_cutoff=auto_cutoff,
            max_eval_ticks=max_eval_ticks,
        )
        with contextlib.redirect_stdout(buf), contextlib.redirect_stderr(buf):
            res = opt.run_search(
                strategy=strategy,
                param_space=list(params_spec),
                builder=builder,
                objective=objective,
                max_trials=max_trials,
                seed=seed,
                cancel_event=cancel_event,
                on_trial=on_trial,
                evaluate_baseline=True,
            )
        return True, buf.getvalue(), res, opt
    except ScriptTimeoutError as exc:
        prefix = buf.getvalue()
        msg = f"[TIMEOUT / LOOP GUARD] {exc}"
        return False, (f"{prefix}\n{msg}" if prefix else msg), None, None
    except Exception:
        return False, buf.getvalue() + "\n" + traceback.format_exc(), None, None
