"""Python scripting hooks & sandboxed macro/reactive/optimizer runner for RW-TAS.

Security model (defense in depth for untrusted / copy-pasted scripts):
- Parsing, mode detection, and IDE inspection use pure static AST analysis (`ast.parse`)
  and NEVER execute user code.
- Before execution, `validate_script_source()` walks the full AST and rejects unsafe
  imports (os, sys, subprocess, socket, pathlib, etc.), dunder attribute/name access
  (`__class__`, `__subclasses__`, `__globals__`, etc.), `str.format`/`str.format_map`,
  frame/code introspection, and dangerous builtins (`open`, `exec`, `eval`, `compile`,
  `getattr`, `format`, etc.).
- Execution runs with a strictly whitelisted `__builtins__` dictionary (including a
  restricted `str` blocking runtime `.format`/`.format_map`), an isolated deterministic
  seeded `random` module proxy, a restricted `__import__` hook allowing only pure-math/data
  stdlib modules, and a `sys.settrace` runtime step/wall-clock/cancellation guard so
  runaway loops (`while True:`) cannot freeze TAStudio.
"""

from __future__ import annotations

import ast
import builtins
import contextlib
import copy
import dataclasses
import hashlib
import io
import json
import math
import random
import sys
import threading
import time
import traceback
import types
import weakref
from collections.abc import Callable, Iterable, Sequence
from types import FrameType
from typing import TYPE_CHECKING, Any, TypeVar

from .rwtas_format import RwtasMovie

if TYPE_CHECKING:
    from .launcher import LauncherConfig

# ---------------------------------------------------------------------------
# Static AST Safety Validator & Restricted Sandbox
# ---------------------------------------------------------------------------

MAX_SCRIPT_CHARS = 200_000
DEFAULT_SCRIPT_TIMEOUT_S = 5.0
DEFAULT_SCRIPT_MAX_STEPS = 500_000
DEFAULT_CALLBACK_TIMEOUT_S = 2.0
DEFAULT_CALLBACK_MAX_STEPS = 200_000
DEFAULT_REACTIVE_TIMEOUT_S = 60.0
DEFAULT_REACTIVE_MAX_STEPS = 2_000_000

_SCRIPT_FILENAME = "<rwtas-script>"
_OPT_SCRIPT_FILENAME = "<rwtas-optimizer-script>"
_SANDBOX_FILENAMES = frozenset({_SCRIPT_FILENAME, _OPT_SCRIPT_FILENAME})
_SANDBOX_MODULE_NAME = "_rwtas_sandbox_script"
_SANDBOX_MODULE = types.ModuleType(_SANDBOX_MODULE_NAME)
sys.modules.setdefault(_SANDBOX_MODULE_NAME, _SANDBOX_MODULE)
_T = TypeVar("_T")

_REACTIVE_CTX_METHODS = frozenset({"step", "advance_until", "wait_for_credits", "wait_for_spawn"})

VALID_ATTACK_MODES = frozenset(
    {
        "outOfRange",
        "onlyInRange",
        "returnFire",
        "holdFire",
        "guardArea",
        "aggressive",
        "mixed",
    }
)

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
        "dataclasses",
    }
)

_ALLOWED_DATACLASS_IMPORTS = frozenset({"dataclass", "field"})

_ALLOWED_CLASS_DICT_DUNDERS = frozenset(
    {
        "__module__",
        "__qualname__",
        "__doc__",
        "__dict__",
        "__weakref__",
        "__annotations__",
        "__annotate__",
        "__annotate_func__",
        "__annotations_cache__",
        "__firstlineno__",
        "__static_attributes__",
        "__init__",
    }
)

_SANDBOX_CLASSES_LOCK = threading.Lock()
_SANDBOX_CLASSES: weakref.WeakSet[type] = weakref.WeakSet()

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
        "format",
        "format_map",
        "client",
        "offline_movie",
        "_client",
        "_offline_movie",
        "_staged",
        "_compiled",
        "_cache",
        "_cache_tick",
        "_reactive_mode",
        "_max_live_ticks",
        "_live_ticks_stepped",
        "_deadline",
        "_cancel_event",
        "_on_progress",
        "_poll_interval_s",
        "_base_commands",
        "_stop_at_tick",
        "_stop_on_outcome",
        "_step_hook",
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
        "format",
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


class _ReactiveTrialStop(BaseException):
    """Internal control signal ending a closed-loop reactive optimizer trial cleanly
    on cutoff tick, match outcome, or `prune_if(m)` trigger.

    Inherits from `BaseException` so user `except Exception:` blocks cannot swallow it.
    """

    def __init__(self, *, pruned: bool = False, cutoff: bool = False, metrics: Any = None) -> None:
        super().__init__("reactive trial stop")
        self.pruned = bool(pruned)
        self.cutoff = bool(cutoff)
        self.metrics = metrics


class _SafeStr(str):
    """Restricted `str` subclass exposed to sandboxed scripts blocking runtime `.format`/`.format_map`."""

    def format(self, *args: Any, **kwargs: Any) -> str:
        _ = (args, kwargs)
        raise ScriptSecurityError("Blocked restricted method 'str.format' (sandbox protection).")

    def format_map(self, mapping: Any) -> str:
        _ = mapping
        raise ScriptSecurityError("Blocked restricted method 'str.format_map' (sandbox protection).")


def _safe_isinstance(obj: Any, classinfo: Any) -> bool:
    if classinfo is _SafeStr:
        return isinstance(obj, str)
    if isinstance(classinfo, tuple):
        normalized = tuple(str if c is _SafeStr else c for c in classinfo)
        return isinstance(obj, normalized)
    return isinstance(obj, classinfo)


def _safe_pow(base: Any, exp: Any, mod: Any = None) -> Any:
    if mod is None and isinstance(base, int) and isinstance(exp, int) and abs(exp) > 10_000:
        raise ScriptSecurityError("Blocked huge integer exponentiation in pow() (DoS protection).")
    if mod is None:
        return pow(base, exp)
    return pow(base, exp, mod)


def _register_sandbox_class(cls: type) -> None:
    with _SANDBOX_CLASSES_LOCK:
        _SANDBOX_CLASSES.add(cls)


def _is_sandbox_class(cls: Any) -> bool:
    if not isinstance(cls, type):
        return False
    with _SANDBOX_CLASSES_LOCK:
        return cls in _SANDBOX_CLASSES


def _audit_sandbox_class_dict(cls: type) -> None:
    for attr_name in cls.__dict__:
        if attr_name.startswith("__"):
            if attr_name not in _ALLOWED_CLASS_DICT_DUNDERS:
                raise ScriptSecurityError(
                    f"Blocked restricted dunder attribute/method '{attr_name}' on class '{cls.__name__}' "
                    "(only '__init__' is permitted)."
                )
        elif attr_name in BLOCKED_ATTR_NAMES:
            raise ScriptSecurityError(
                f"Blocked restricted attribute/method '{attr_name}' on class '{cls.__name__}'."
            )


def _audit_dataclass_annotations(cls: type) -> None:
    annotations = getattr(cls, "__annotations__", None)
    if not isinstance(annotations, dict):
        return
    for field_name in annotations:
        if (
            not isinstance(field_name, str)
            or not field_name.isidentifier()
            or field_name.startswith("__")
            or field_name in BLOCKED_ATTR_NAMES
            or field_name in BLOCKED_NAMES
        ):
            raise ScriptSecurityError(
                f"Blocked restricted @dataclass field name '{field_name}' on class '{cls.__name__}'."
            )


def _safe_build_class(func: Any, name: Any, *bases: Any, **kwargs: Any) -> type:
    """Restricted `__build_class__` allowing only plain/user-inherited helper classes with `__init__`."""
    if kwargs:
        raise ScriptSecurityError(
            "Class keyword arguments (including metaclass=...) are not allowed in TAS scripts."
        )
    if (
        not isinstance(name, str)
        or not name.isidentifier()
        or name.startswith("__")
        or name in BLOCKED_NAMES
    ):
        raise ScriptSecurityError(f"Blocked restricted class name '{name}' (sandbox protection).")
    if len(bases) > 4:
        raise ScriptSecurityError("Class has too many base classes (max 4 allowed in TAS scripts).")
    for base in bases:
        if not _is_sandbox_class(base):
            base_name = getattr(base, "__name__", repr(base))
            raise ScriptSecurityError(
                f"Blocked unsafe base class '{base_name}'. Only zero-base classes or user classes "
                "defined in the same TAS script may be subclassed."
            )
    cls: type = builtins.__build_class__(func, name, *bases)
    if len(cls.__mro__) > 8:
        raise ScriptSecurityError("Class inheritance hierarchy exceeds maximum depth (8).")
    _audit_sandbox_class_dict(cls)
    _register_sandbox_class(cls)
    return cls


def _safe_field(
    *,
    default: Any = dataclasses.MISSING,
    default_factory: Any = dataclasses.MISSING,
    init: bool = True,
    repr: bool = True,
    compare: bool = True,
    kw_only: Any = dataclasses.MISSING,
    **extra: Any,
) -> Any:
    """Restricted `dataclasses.field` wrapper for sandboxed helper dataclasses."""
    if extra:
        bad = ", ".join(sorted(extra.keys()))
        raise ScriptSecurityError(f"Blocked unsupported field() keyword argument(s): {bad}.")
    if default_factory is not dataclasses.MISSING and not callable(default_factory):
        raise TypeError("field(default_factory=...) requires a callable")
    kwargs: dict[str, Any] = {
        "init": bool(init),
        "repr": bool(repr),
        "compare": bool(compare),
    }
    if default is not dataclasses.MISSING:
        kwargs["default"] = default
    if default_factory is not dataclasses.MISSING:
        kwargs["default_factory"] = default_factory
    if kw_only is not dataclasses.MISSING:
        kwargs["kw_only"] = bool(kw_only)
    return dataclasses.field(**kwargs)


def _safe_dataclass(
    cls: Any = None,
    /,
    *,
    init: bool = True,
    repr: bool = True,
    eq: bool = True,
    order: bool = False,
    frozen: bool = False,
    kw_only: bool = False,
    **extra: Any,
) -> Any:
    """Restricted `@dataclass` decorator restricted exclusively to sandboxed user helper classes."""
    if extra:
        bad = ", ".join(sorted(extra.keys()))
        raise ScriptSecurityError(f"Blocked unsupported @dataclass keyword argument(s): {bad}.")

    def _wrap(target_cls: Any) -> Any:
        if not _is_sandbox_class(target_cls):
            raise ScriptSecurityError(
                "@dataclass may only decorate user-defined classes declared in the TAS script."
            )
        _audit_sandbox_class_dict(target_cls)
        _audit_dataclass_annotations(target_cls)
        result = dataclasses.dataclass(
            target_cls,
            init=bool(init),
            repr=bool(repr),
            eq=bool(eq),
            order=bool(order),
            frozen=bool(frozen),
            kw_only=bool(kw_only),
        )
        _register_sandbox_class(result)
        return result

    if cls is None:
        return _wrap
    return _wrap(cls)


def _build_safe_dataclasses_module() -> types.ModuleType:
    """Builds an isolated `dataclasses` module proxy exposing ONLY safe `dataclass` and `field`."""
    mod = types.ModuleType("dataclasses")
    mod.dataclass = _safe_dataclass  # type: ignore[attr-defined]
    mod.field = _safe_field  # type: ignore[attr-defined]
    return mod


_SAFE_DATACLASSES_MODULE = _build_safe_dataclasses_module()


def _build_seeded_random_module(seed: int) -> types.ModuleType:
    """Builds an isolated deterministic `random` module proxy backed by `random.Random(seed)`."""
    rng = random.Random(int(seed))
    mod = types.ModuleType("random")
    for attr in (
        "seed",
        "random",
        "randint",
        "randrange",
        "uniform",
        "triangular",
        "choice",
        "choices",
        "sample",
        "shuffle",
        "gauss",
        "normalvariate",
        "expovariate",
        "betavariate",
        "gammavariate",
        "lognormvariate",
        "vonmisesvariate",
        "paretovariate",
        "weibullvariate",
        "getrandbits",
        "randbytes",
        "getstate",
        "setstate",
    ):
        fn = getattr(rng, attr, None)
        if callable(fn):
            setattr(mod, attr, fn)
    mod.Random = random.Random  # type: ignore[attr-defined]
    return mod


def _deterministic_trial_seed(base_seed: int, params: dict[str, Any]) -> int:
    raw = f"{int(base_seed)}:{json.dumps(params, sort_keys=True, separators=(',', ':'))}".encode()
    return int.from_bytes(hashlib.sha256(raw).digest()[:8], "big")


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
    """Wraps a user-defined optimizer `build`/`run`/`score`/`prune_if` callback in the runtime loop/timeout guard."""

    def _guarded(*args: Any, **kwargs: Any) -> Any:
        return _run_with_trace_guard(
            lambda: fn(*args, **kwargs),
            timeout_s=timeout_s,
            max_steps=max_steps,
            cancel_event=cancel_event,
        )

    return _guarded


def _make_safe_import(seeded_random: types.ModuleType | None = None) -> Callable[..., Any]:
    def _safe_import_inner(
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
        if root == "random" and seeded_random is not None:
            if name != "random":
                raise ScriptSecurityError(f"Blocked unsafe submodule import '{name}'.")
            return seeded_random
        if root == "dataclasses":
            if name != "dataclasses":
                raise ScriptSecurityError(f"Blocked unsafe submodule import '{name}'.")
            for sym in fromlist or ():
                if sym not in _ALLOWED_DATACLASS_IMPORTS:
                    raise ScriptSecurityError(
                        f"Blocked restricted import 'from dataclasses import {sym}'. "
                        "Only 'dataclass' and 'field' are allowed."
                    )
            return _SAFE_DATACLASSES_MODULE
        return __import__(name, globals_, locals_, fromlist, 0)

    return _safe_import_inner


_safe_import = _make_safe_import(None)


SAFE_BUILTINS: dict[str, Any] = {
    "__import__": _safe_import,
    "__build_class__": _safe_build_class,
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
    "isinstance": _safe_isinstance,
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
    "str": _SafeStr,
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


def _make_sandbox_print(
    buf: io.StringIO,
    lock: threading.Lock | None = None,
) -> Callable[..., None]:
    """Returns a thread-safe per-execution `print()` writing into `buf` without mutating global `sys.stdout`."""

    def _sandbox_print(
        *args: Any,
        sep: str | None = " ",
        end: str | None = "\n",
        file: Any = None,
        flush: bool = False,
    ) -> None:
        if file is not None:
            raise ScriptSecurityError("Passing custom 'file=' to print() is not allowed in TAS scripts.")
        _ = flush
        sep_s = " " if sep is None else str(sep)
        end_s = "\n" if end is None else str(end)
        text = sep_s.join(str(a) for a in args) + end_s
        if lock is not None:
            with lock:
                buf.write(text)
        else:
            buf.write(text)

    return _sandbox_print


def _make_safe_builtins(
    seeded_random: types.ModuleType | None = None,
    print_fn: Callable[..., None] | None = None,
) -> dict[str, Any]:
    builtins_map = dict(SAFE_BUILTINS)
    builtins_map["__import__"] = _make_safe_import(seeded_random)
    if print_fn is not None:
        builtins_map["print"] = print_fn
    return builtins_map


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
        if root == "dataclasses" and alias.name not in _ALLOWED_DATACLASS_IMPORTS:
            raise ScriptSecurityError(
                f"Blocked restricted import 'from dataclasses import {alias.name}'. "
                "Only 'dataclass' and 'field' are allowed.",
                lineno=lineno,
            )


def _validate_class_def(node: ast.ClassDef, user_class_names: frozenset[str], lineno: int | None) -> None:
    if node.name.startswith("__") or node.name in BLOCKED_NAMES:
        raise ScriptSecurityError(
            f"Defining restricted class '{node.name}' is not allowed.",
            lineno=lineno,
        )
    if node.keywords:
        raise ScriptSecurityError(
            "Class keyword arguments (including metaclass=...) are not allowed in TAS scripts.",
            lineno=lineno,
        )
    for base in node.bases:
        if (
            not isinstance(base, ast.Name)
            or base.id.startswith("__")
            or base.id in BLOCKED_NAMES
            or base.id not in user_class_names
        ):
            base_desc = base.id if isinstance(base, ast.Name) else type(base).__name__
            raise ScriptSecurityError(
                f"Inheriting from '{base_desc}' is not allowed; only plain classes or user classes "
                "defined in the same TAS script may be subclassed.",
                lineno=lineno,
            )
    for stmt in node.body:
        stmt_line = getattr(stmt, "lineno", lineno)
        if isinstance(stmt, (ast.FunctionDef, ast.AsyncFunctionDef)) and stmt.name in BLOCKED_ATTR_NAMES:
            raise ScriptSecurityError(
                f"Defining restricted method '{stmt.name}' on class '{node.name}' is not allowed.",
                lineno=stmt_line,
            )
        elif isinstance(stmt, ast.AnnAssign) and isinstance(stmt.target, ast.Name):
            if stmt.target.id in BLOCKED_ATTR_NAMES:
                raise ScriptSecurityError(
                    f"Defining restricted attribute '{stmt.target.id}' on class '{node.name}' is not allowed.",
                    lineno=stmt_line,
                )
        elif isinstance(stmt, ast.Assign):
            for target in stmt.targets:
                if isinstance(target, ast.Name) and target.id in BLOCKED_ATTR_NAMES:
                    raise ScriptSecurityError(
                        f"Defining restricted attribute '{target.id}' on class '{node.name}' is not allowed.",
                        lineno=stmt_line,
                    )


def _validate_ast_dunder_nodes(
    node: ast.AST,
    allowed_init_fn_ids: frozenset[int],
    lineno: int | None,
) -> None:
    if isinstance(node, ast.FunctionDef) and node.name.startswith("__"):
        if id(node) not in allowed_init_fn_ids:
            raise ScriptSecurityError(
                f"Defining dunder function '{node.name}' is not allowed "
                "(only '__init__' inside a class is permitted).",
                lineno=lineno,
            )
    elif isinstance(node, ast.AsyncFunctionDef) and node.name.startswith("__"):
        raise ScriptSecurityError(
            f"Defining dunder async function '{node.name}' is not allowed.",
            lineno=lineno,
        )
    elif isinstance(node, ast.arg) and node.arg.startswith("__"):
        raise ScriptSecurityError(
            f"Blocked restricted parameter name '{node.arg}' (sandbox protection).",
            lineno=lineno,
        )
    elif isinstance(node, ast.keyword) and node.arg is not None and node.arg.startswith("__"):
        raise ScriptSecurityError(
            f"Blocked restricted keyword argument '{node.arg}' (sandbox protection).",
            lineno=lineno,
        )
    elif isinstance(node, ast.MatchClass):
        for attr in node.kwd_attrs:
            if attr.startswith("__") or attr in BLOCKED_ATTR_NAMES:
                raise ScriptSecurityError(
                    f"Blocked restricted pattern attribute '{attr}' (sandbox protection).",
                    lineno=lineno,
                )


def _validate_ast_node(
    node: ast.AST,
    *,
    allowed_init_fn_ids: frozenset[int] = frozenset(),
    user_class_names: frozenset[str] = frozenset(),
) -> None:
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
    elif isinstance(node, ast.ClassDef):
        _validate_class_def(node, user_class_names, lineno)
    elif isinstance(node, ast.ExceptHandler) and node.type is None:
        raise ScriptSecurityError(
            "Bare 'except:' is not allowed in TAS scripts; use 'except Exception:' instead.",
            lineno=lineno,
        )
    else:
        _validate_ast_dunder_nodes(node, allowed_init_fn_ids, lineno)


def validate_script_source(source: str) -> ast.Module:
    """Statically parses and validates a user TAS script without executing any code.

    Raises `ScriptSecurityError` if the script attempts unsafe imports, file/network/OS
    access, dunder/`str.format` sandbox escapes, or forbidden builtins, and `SyntaxError`
    on invalid Python syntax.
    """
    if len(source) > MAX_SCRIPT_CHARS:
        raise ScriptSecurityError(f"Script exceeds maximum allowed size ({MAX_SCRIPT_CHARS} chars).")
    tree = ast.parse(source, filename=_SCRIPT_FILENAME, mode="exec")
    all_nodes = list(ast.walk(tree))
    user_class_names = frozenset(
        n.name
        for n in all_nodes
        if isinstance(n, ast.ClassDef) and not n.name.startswith("__") and n.name not in BLOCKED_NAMES
    )
    allowed_init_fn_ids = frozenset(
        id(stmt)
        for n in all_nodes
        if isinstance(n, ast.ClassDef)
        for stmt in n.body
        if isinstance(stmt, ast.FunctionDef) and stmt.name == "__init__"
    )
    for node in all_nodes:
        _validate_ast_node(
            node,
            allowed_init_fn_ids=allowed_init_fn_ids,
            user_class_names=user_class_names,
        )
    return tree


def _analyze_script_ast(source: str) -> tuple[bool, bool, bool, bool]:
    """Pure static AST inspection returning `(has_params, has_build, has_run, uses_reactive_ctx)`."""
    try:
        tree = ast.parse(source, filename=_SCRIPT_FILENAME, mode="exec")
    except SyntaxError:
        return False, False, False, False

    has_params = False
    has_build = False
    has_run = False
    for stmt in tree.body:
        if isinstance(stmt, ast.Assign):
            for target in stmt.targets:
                if isinstance(target, ast.Name) and target.id == "PARAMS":
                    has_params = True
        elif isinstance(stmt, ast.AnnAssign):
            if isinstance(stmt.target, ast.Name) and stmt.target.id == "PARAMS":
                has_params = True
        elif isinstance(stmt, ast.FunctionDef):
            if stmt.name == "build":
                has_build = True
            elif stmt.name == "run":
                has_run = True

    uses_reactive_ctx = False
    for node in ast.walk(tree):
        if isinstance(node, ast.Call) and isinstance(node.func, ast.Attribute):
            if (
                isinstance(node.func.value, ast.Name)
                and node.func.value.id == "ctx"
                and node.func.attr in _REACTIVE_CTX_METHODS
            ):
                uses_reactive_ctx = True
                break
    return has_params, has_build, has_run, uses_reactive_ctx


def is_reactive_optimizer_script(source: str) -> bool:
    """Returns True if AST defines top-level `def run(params, ctx)` alongside `PARAMS`."""
    has_params, _has_build, has_run, _uses_reactive = _analyze_script_ast(source)
    return has_params and has_run


def detect_script_mode(source: str) -> str:
    """Statically detects whether `source` is `'optimizer'`, `'reactive'`, or `'macro'`.

    Never executes user code.
    """
    has_params, has_build, has_run, uses_reactive = _analyze_script_ast(source)
    if has_params and (has_build or has_run):
        return "optimizer"
    if uses_reactive:
        return "reactive"
    return "macro"


# ---------------------------------------------------------------------------
# High-Level Script Context (`ctx`)
# ---------------------------------------------------------------------------


def _is_state_seeking(state: dict[str, Any]) -> bool:
    sk = state.get("seeking")
    if isinstance(sk, dict):
        return bool(sk.get("active", False))
    return bool(sk)


def _normalize_compiled_commands(commands: Sequence[dict[str, Any]]) -> list[dict[str, Any]]:
    mv = RwtasMovie(header={"record": "header", "totalTicks": 0}, commands=copy.deepcopy(list(commands)))
    mv.sort_and_normalize_commands()
    return mv.commands


class TasScriptContext:
    """High-level command builder, per-tick cached read-only intel, and reactive stepping API (`ctx`)."""

    def __init__(
        self,
        client: Any = None,
        offline_movie: RwtasMovie | None = None,
        default_team: int = 0,
        reactive_mode: bool = False,
        *,
        max_live_ticks: int = 36000,
        timeout_s: float | None = None,
        cancel_event: threading.Event | None = None,
        on_progress: Callable[[int, int], None] | None = None,
        poll_interval_s: float = 0.005,
        base_commands: Sequence[dict[str, Any]] | None = None,
        stop_at_tick: int | None = None,
        stop_on_outcome: bool = False,
        step_hook: Callable[[TasScriptContext], None] | None = None,
    ) -> None:
        self.client = client
        self.offline_movie = offline_movie
        self.default_team = int(default_team)
        self._reactive_mode = bool(reactive_mode)
        self._staged: list[dict[str, Any]] = []
        self._compiled: list[dict[str, Any]] = []
        self._base_commands: list[dict[str, Any]] = (
            copy.deepcopy(list(base_commands)) if base_commands else []
        )
        self._cache: dict[tuple[Any, ...], Any] = {}
        self._max_live_ticks = max(1, int(max_live_ticks))
        self._live_ticks_stepped = 0
        self._deadline: float | None = (
            time.monotonic() + max(0.05, float(timeout_s)) if timeout_s is not None else None
        )
        self._cancel_event = cancel_event
        self._on_progress = on_progress
        self._poll_interval_s = max(0.0, float(poll_interval_s))
        self._stop_at_tick = int(stop_at_tick) if stop_at_tick is not None else None
        self._stop_on_outcome = bool(stop_on_outcome)
        self._step_hook = step_hook

    def _has_live_client(self) -> bool:
        return self.client is not None and bool(getattr(self.client, "connected", True))

    def _require_live_client(self) -> Any:
        if not self._has_live_client():
            raise RuntimeError("No live RW-TAS agent connected")
        return self.client

    def _check_reactive_limits(self) -> None:
        if self._cancel_event is not None and self._cancel_event.is_set():
            raise ScriptTimeoutError("Script execution cancelled by user.")
        if self._deadline is not None and time.monotonic() >= self._deadline:
            raise ScriptTimeoutError("Reactive script exceeded wall-clock timeout.")

    def _cached_get(self, key: tuple[Any, ...], loader: Callable[[], Any]) -> Any:
        if key not in self._cache:
            self._cache[key] = copy.deepcopy(loader())
        return copy.deepcopy(self._cache[key])

    @property
    def staged_commands(self) -> list[dict[str, Any]]:
        """List of commands staged since the last flush."""
        return copy.deepcopy(self._staged)

    def get_compiled_commands(self) -> list[dict[str, Any]]:
        """Returns all deterministic commands emitted by this script (flushed + currently staged)."""
        return _normalize_compiled_commands(self._compiled + self._staged)

    @property
    def tick(self) -> int:
        """Current live simulation tick (or 0 when running offline)."""
        if not self._has_live_client():
            return 0
        return int(self.live_state().get("tick", 0))

    @property
    def team(self) -> int:
        """Current player team ID from live state (or default_team when offline)."""
        if not self._has_live_client():
            return self.default_team
        return int(self.live_state().get("playerTeamId", self.default_team))

    # ------------------------------------------------------------------
    # Command Builders
    # ------------------------------------------------------------------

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
        replace: bool = False,
        team: int | None = None,
    ) -> dict[str, Any]:
        """Issue a Move waypoint at `tick` for `unit_ids` to world `(x, y)`."""
        cmd = self._base_cmd(tick, unit_ids, team=team, queue=queue, replace=replace)
        cmd["wp"] = {"type": "move", "x": float(x), "y": float(y)}
        self._staged.append(cmd)
        return cmd

    def move_path(
        self,
        tick: int,
        unit_ids: Iterable[int],
        waypoints: Sequence[tuple[float, float]],
        attack_move: bool = False,
        replace: bool = False,
        team: int | None = None,
    ) -> list[dict[str, Any]]:
        """Queue a multi-waypoint route `[(x1, y1), (x2, y2), ...]` starting on `tick`."""
        ids = [int(u) for u in unit_ids]
        out: list[dict[str, Any]] = []
        for idx, pt in enumerate(waypoints):
            x, y = float(pt[0]), float(pt[1])
            q = idx > 0
            r = replace if idx == 0 else False
            if attack_move:
                out.append(self.attack_move(tick, ids, x, y, queue=q, replace=r, team=team))
            else:
                out.append(self.move(tick, ids, x, y, queue=q, replace=r, team=team))
        return out

    def attack_move(
        self,
        tick: int,
        unit_ids: Iterable[int],
        x: float,
        y: float,
        queue: bool = False,
        replace: bool = False,
        team: int | None = None,
    ) -> dict[str, Any]:
        """Issue an Attack-Move waypoint at `tick` for `unit_ids` to `(x, y)`."""
        cmd = self._base_cmd(tick, unit_ids, team=team, queue=queue, replace=replace)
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
        replace: bool = False,
        team: int | None = None,
    ) -> dict[str, Any]:
        """Focus-fire a specific `target_unit_id` at `tick`."""
        cmd = self._base_cmd(tick, unit_ids, team=team, queue=queue, replace=replace)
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
        replace: bool = False,
        team: int | None = None,
    ) -> dict[str, Any]:
        """Order builders to construct `build_type` at `(x, y)`."""
        cmd = self._base_cmd(tick, builder_ids, team=team, queue=queue, replace=replace)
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
        replace: bool = False,
        team: int | None = None,
    ) -> dict[str, Any]:
        """Order builders to repair `target_unit_id`."""
        cmd = self._base_cmd(tick, builder_ids, team=team, queue=queue, replace=replace)
        cmd["wp"] = {"type": "repair", "x": 0.0, "y": 0.0, "targetUnit": int(target_unit_id)}
        self._staged.append(cmd)
        return cmd

    def reclaim(
        self,
        tick: int,
        builder_ids: Iterable[int],
        target_unit_id: int,
        queue: bool = False,
        replace: bool = False,
        team: int | None = None,
    ) -> dict[str, Any]:
        """Order builders to reclaim `target_unit_id`."""
        cmd = self._base_cmd(tick, builder_ids, team=team, queue=queue, replace=replace)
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
        replace: bool = False,
        team: int | None = None,
    ) -> dict[str, Any]:
        """Issue a Patrol waypoint to `(x, y)`."""
        cmd = self._base_cmd(tick, unit_ids, team=team, queue=queue, replace=replace)
        cmd["wp"] = {"type": "patrol", "x": float(x), "y": float(y)}
        self._staged.append(cmd)
        return cmd

    def guard(
        self,
        tick: int,
        unit_ids: Iterable[int],
        target_unit_id: int,
        queue: bool = False,
        replace: bool = False,
        team: int | None = None,
    ) -> dict[str, Any]:
        """Order `unit_ids` to guard `target_unit_id`."""
        cmd = self._base_cmd(tick, unit_ids, team=team, queue=queue, replace=replace)
        cmd["wp"] = {"type": "guard", "x": 0.0, "y": 0.0, "targetUnit": int(target_unit_id)}
        self._staged.append(cmd)
        return cmd

    def follow(
        self,
        tick: int,
        unit_ids: Iterable[int],
        target_unit_id: int,
        queue: bool = False,
        replace: bool = False,
        team: int | None = None,
    ) -> dict[str, Any]:
        """Order `unit_ids` to follow `target_unit_id`."""
        cmd = self._base_cmd(tick, unit_ids, team=team, queue=queue, replace=replace)
        cmd["wp"] = {"type": "follow", "x": 0.0, "y": 0.0, "targetUnit": int(target_unit_id)}
        self._staged.append(cmd)
        return cmd

    def load_into(
        self,
        tick: int,
        unit_ids: Iterable[int],
        transport_unit_id: int,
        queue: bool = False,
        replace: bool = False,
        team: int | None = None,
    ) -> dict[str, Any]:
        """Order `unit_ids` to load into `transport_unit_id`."""
        cmd = self._base_cmd(tick, unit_ids, team=team, queue=queue, replace=replace)
        cmd["wp"] = {"type": "loadInto", "x": 0.0, "y": 0.0, "targetUnit": int(transport_unit_id)}
        self._staged.append(cmd)
        return cmd

    def load_up(
        self,
        tick: int,
        transport_ids: Iterable[int],
        target_unit_id: int,
        queue: bool = False,
        replace: bool = False,
        team: int | None = None,
    ) -> dict[str, Any]:
        """Order `transport_ids` to pick up `target_unit_id`."""
        cmd = self._base_cmd(tick, transport_ids, team=team, queue=queue, replace=replace)
        cmd["wp"] = {"type": "loadUp", "x": 0.0, "y": 0.0, "targetUnit": int(target_unit_id)}
        self._staged.append(cmd)
        return cmd

    def attack_mode(
        self,
        tick: int,
        unit_ids: Iterable[int],
        mode: str,
        team: int | None = None,
    ) -> dict[str, Any]:
        """Set unit stance/attack mode (`aggressive`, `guardArea`, `holdFire`, `returnFire`, `onlyInRange`, `outOfRange`, `mixed`)."""
        mode_str = str(mode).strip()
        if mode_str not in VALID_ATTACK_MODES:
            raise ValueError(
                f"Invalid attack mode '{mode_str}'. Expected one of: {', '.join(sorted(VALID_ATTACK_MODES))}"
            )
        cmd = self._base_cmd(tick, unit_ids, team=team)
        cmd["attackMode"] = mode_str
        self._staged.append(cmd)
        return cmd

    def cancel_action(
        self,
        tick: int,
        unit_ids: Iterable[int],
        action_id: str,
        team: int | None = None,
    ) -> dict[str, Any]:
        """Cancel/undo a queued factory/unit action (`undo=True`)."""
        cmd = self._base_cmd(tick, unit_ids, team=team)
        cmd["action"] = str(action_id)
        cmd["undo"] = True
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

    # ------------------------------------------------------------------
    # Per-Tick Cached Read-Only Live Intel
    # ------------------------------------------------------------------

    def live_state(self) -> dict[str, Any]:
        """Return live RW state dict (`tick`, `igtMs`, `playerTeamId`, `victory`, `defeat`, ...)."""
        cli = self._require_live_client()
        return self._cached_get(("state",), cli.get_state)

    def live_units(
        self,
        team: int | None = None,
        selected_only: bool = False,
        *,
        limit: int = 500,
        exclude_trees: bool = False,
        include_details: bool = False,
    ) -> list[dict[str, Any]]:
        """Return raw list of live unit dicts (per-tick cached)."""
        cli = self._require_live_client()
        key = (
            "units",
            None if team is None else int(team),
            bool(selected_only),
            int(limit),
            bool(exclude_trees),
            bool(include_details),
        )

        def _load() -> list[dict[str, Any]]:
            fn: Any = cli.get_units
            try:
                res = fn(
                    team=team,
                    selected_only=selected_only,
                    limit=limit,
                    exclude_trees=exclude_trees,
                    include_details=include_details,
                )
            except TypeError:
                try:
                    res = fn(team=team, selected_only=selected_only, limit=limit, exclude_trees=exclude_trees)
                except TypeError:
                    res = fn(team=team, selected_only=selected_only)
            return list(res.get("units", []))

        return self._cached_get(key, _load)

    def unit(self, unit_id: int, include_details: bool = False) -> dict[str, Any] | None:
        """Look up a single live unit dict by its integer `unit_id` (or `None` if not found)."""
        uid = int(unit_id)
        for u in self.live_units(exclude_trees=False, include_details=include_details):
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
        include_details: bool = False,
        exclude_trees: bool = True,
    ) -> list[dict[str, Any]]:
        """Filter live units by `ids`, `team`, `unit_type`, `mobile_only`, `selected_only`, `alive_only`, `include_details`, `exclude_trees`."""
        id_set = {int(i) for i in ids} if ids is not None else None
        type_needle = unit_type.strip().lower() if unit_type else None
        raw_units = self.live_units(
            team=team,
            selected_only=selected_only,
            exclude_trees=exclude_trees,
            include_details=include_details,
        )
        out: list[dict[str, Any]] = []
        for u in raw_units:
            if alive_only and u.get("dead"):
                continue
            if exclude_trees and u.get("isTree"):
                continue
            if mobile_only and u.get("isBuilding"):
                continue
            if id_set is not None and int(u.get("id", -1)) not in id_set:
                continue
            if type_needle is not None and type_needle not in str(u.get("type", "")).lower():
                continue
            out.append(u)
        return out

    def teams(self) -> list[dict[str, Any]]:
        """Return read-only list of live team dicts from `memory.teams` (per-tick cached)."""
        cli = self._require_live_client()
        return self._cached_get(("teams",), lambda: list(cli.get_teams().get("teams", [])))

    def team_info(self, team: int | None = None) -> dict[str, Any] | None:
        """Return a single live team dict (defaults to `ctx.team`)."""
        target = self.team if team is None else int(team)
        for tm in self.teams():
            if int(tm.get("teamId", tm.get("id", -1))) == target:
                return tm
        return None

    def map(self, include_intel: bool = False, max_grid_dim: int | None = None) -> dict[str, Any]:
        """Return read-only map telemetry dict (`memory.map`), optionally including resource pools & fog."""
        cli = self._require_live_client()
        key = ("map", bool(include_intel), None if max_grid_dim is None else int(max_grid_dim))

        def _load() -> dict[str, Any]:
            fn: Any = cli.get_map
            try:
                return dict(fn(max_grid_dim=max_grid_dim, include_intel=include_intel))
            except TypeError:
                return dict(fn(max_grid_dim=max_grid_dim))

        return self._cached_get(key, _load)

    def ai(self, team: int | None = None) -> list[dict[str, Any]]:
        """Return read-only list of AI controller state dicts from `memory.ai` (per-tick cached)."""
        cli = self._require_live_client()
        team_arg = None if team is None else int(team)
        key = ("ai", team_arg)
        return self._cached_get(key, lambda: list(cli.get_ai(team=team_arg).get("aiTeams", [])))

    def projectiles(self, team: int | None = None, limit: int = 500) -> list[dict[str, Any]]:
        """Return read-only list of in-flight projectiles from `memory.projectiles` (per-tick cached)."""
        cli = self._require_live_client()
        team_arg = None if team is None else int(team)
        lim = int(limit)
        key = ("projectiles", team_arg, lim)
        return self._cached_get(
            key, lambda: list(cli.get_projectiles(team=team_arg, limit=lim).get("projectiles", []))
        )

    def triggers(self) -> dict[str, Any]:
        """Return read-only `memory.triggers` payload (`hasMissionEngine`, `isSkirmish`, `survival`, `triggers`)."""
        cli = self._require_live_client()
        return self._cached_get(("triggers",), lambda: dict(cli.get_triggers()))

    def actions(
        self,
        unit_type: str | None = None,
        *,
        unit_id: int | None = None,
        team: int | None = None,
    ) -> dict[str, list[dict[str, Any]]]:
        """Return read-only mapping `{unitTypeId: [actionDicts]}` from `memory.actions` (per-tick cached)."""
        cli = self._require_live_client()
        ut = str(unit_type).strip() if unit_type else None
        uid = None if unit_id is None else int(unit_id)
        tm = None if team is None else int(team)
        key = ("actions", ut, uid, tm)
        return self._cached_get(
            key,
            lambda: dict(cli.get_actions(unit_id=uid, unit_type=ut, team=tm).get("unitTypes", {})),
        )

    def movie_commands(self) -> list[dict[str, Any]]:
        """Return read-only list of commands in the active movie (or offline/staged commands)."""
        if self._has_live_client():
            cli = self.client
            fn = getattr(cli, "get_movie", None)
            if callable(fn):
                return self._cached_get(("movie_commands",), lambda: list(fn().get("commands", [])))
        if self.offline_movie is not None:
            return copy.deepcopy(self.offline_movie.commands)
        return _normalize_compiled_commands(self._base_commands + self._staged)

    # ------------------------------------------------------------------
    # Reactive Live Stepping
    # ------------------------------------------------------------------

    def _dismiss_modal_if_open(self, state: dict[str, Any]) -> None:
        if state.get("modalOpen"):
            fn = getattr(self.client, "dismiss_modal", None)
            if callable(fn):
                try:
                    fn()
                except Exception:
                    pass

    def _advance_live_ticks(self, target_tick: int, steps: int) -> dict[str, Any]:
        cli = self._require_live_client()
        step_fn = getattr(cli, "step", None)
        seek_fn = getattr(cli, "seek_to_tick", None)
        use_step = callable(step_fn) and (steps <= 60 or not callable(seek_fn))

        if use_step and callable(step_fn):
            step_fn(steps)
        elif callable(seek_fn):
            try:
                seek_fn(target_tick, force_reload=False, stop_on_outcome=self._stop_on_outcome)
            except TypeError:
                seek_fn(target_tick, force_reload=False)
        else:
            raise RuntimeError("Connected client supports neither step() nor seek_to_tick().")

        while True:
            self._check_reactive_limits()
            st = cli.get_state()
            self._dismiss_modal_if_open(st)
            cur = int(st.get("tick", 0))
            if self._stop_on_outcome and (st.get("victory") or st.get("defeat")):
                if _is_state_seeking(st):
                    cancel_fn = getattr(cli, "cancel_seek", None)
                    if callable(cancel_fn):
                        cancel_fn()
                return st
            if use_step:
                pending = int(st.get("pendingSteps", 0))
                if cur >= target_tick and pending <= 0:
                    return st
            else:
                if not _is_state_seeking(st) and cur >= target_tick:
                    return st
            if self._poll_interval_s > 0.0:
                time.sleep(self._poll_interval_s)

    def step(self, n: int = 1, *, flush: bool = True) -> int:
        """Flushes staged commands, advances live simulation by `n` ticks, invalidates per-tick cache, and returns new tick."""
        if not self._reactive_mode:
            raise RuntimeError(
                "ctx.step() requires Reactive Compile mode or Closed-Loop Optimizer (`def run(params, ctx):`)."
            )
        self._require_live_client()
        self._check_reactive_limits()
        steps = int(n)
        if steps < 0:
            raise ValueError("step(n) requires n >= 0")

        if flush and self._staged:
            self.flush()

        cur_tick = self.tick
        if self._stop_at_tick is not None and cur_tick >= self._stop_at_tick:
            raise _ReactiveTrialStop(cutoff=True)
        if steps == 0:
            return cur_tick

        if self._stop_at_tick is not None:
            steps = min(steps, max(0, self._stop_at_tick - cur_tick))
            if steps <= 0:
                raise _ReactiveTrialStop(cutoff=True)

        if self._live_ticks_stepped + steps > self._max_live_ticks:
            raise ScriptTimeoutError(
                f"Reactive script exceeded max_live_ticks budget ({self._max_live_ticks})."
            )

        target_tick = cur_tick + steps
        self._cache.clear()
        st = self._advance_live_ticks(target_tick, steps)
        self._cache.clear()
        self._cache[("state",)] = copy.deepcopy(st)

        new_tick = int(st.get("tick", target_tick))
        self._live_ticks_stepped += max(0, new_tick - cur_tick)
        if self._on_progress is not None:
            self._on_progress(new_tick, self._max_live_ticks)

        if self._stop_on_outcome and (st.get("victory") or st.get("defeat")):
            raise _ReactiveTrialStop(cutoff=False)
        if self._stop_at_tick is not None and new_tick >= self._stop_at_tick:
            raise _ReactiveTrialStop(cutoff=True)
        if self._step_hook is not None:
            self._step_hook(self)
        return new_tick

    def advance_until(
        self,
        predicate: Callable[[], Any],
        max_ticks: int = 1200,
        step_size: int = 1,
    ) -> bool:
        """Steps simulation in chunks of `step_size` until `predicate()` is truthy or `max_ticks` elapse."""
        if not self._reactive_mode:
            raise RuntimeError(
                "ctx.advance_until() requires Reactive Compile mode or Closed-Loop Optimizer (`def run(params, ctx):`)."
            )
        limit = max(0, int(max_ticks))
        stride = max(1, int(step_size))
        advanced = 0
        while True:
            self._check_reactive_limits()
            if bool(predicate()):
                return True
            if advanced >= limit:
                return False
            st = self.live_state()
            if st.get("victory") or st.get("defeat"):
                return bool(predicate())
            chunk = min(stride, limit - advanced)
            before = int(st.get("tick", 0))
            after = self.step(chunk, flush=True)
            advanced += max(1, after - before)

    def wait_for_credits(
        self,
        amount: float,
        max_ticks: int = 3600,
        step_size: int = 10,
        team: int | None = None,
    ) -> bool:
        """Advances simulation until `team` (default `ctx.team`) has at least `amount` credits."""
        target_amount = float(amount)

        def _has_enough() -> bool:
            info = self.team_info(team=team)
            return info is not None and float(info.get("credits", 0.0)) >= target_amount

        return self.advance_until(_has_enough, max_ticks=max_ticks, step_size=step_size)

    def wait_for_spawn(
        self,
        unit_type: str,
        max_ticks: int = 3600,
        step_size: int = 10,
        team: int | None = None,
        min_count: int | None = None,
    ) -> list[dict[str, Any]]:
        """Advances simulation until a new unit of `unit_type` spawns (or total count reaches `min_count`)."""
        target_team = self.team if team is None else int(team)
        if min_count is None:
            initial_ids = {
                int(u.get("id", -1)) for u in self.units(team=target_team, unit_type=unit_type)
            }
            matched: list[dict[str, Any]] = []

            def _has_new() -> bool:
                nonlocal matched
                now = self.units(team=target_team, unit_type=unit_type)
                matched = [u for u in now if int(u.get("id", -1)) not in initial_ids]
                return len(matched) > 0

            return matched if self.advance_until(_has_new, max_ticks=max_ticks, step_size=step_size) else []

        needed = max(1, int(min_count))
        found: list[dict[str, Any]] = []

        def _has_count() -> bool:
            nonlocal found
            found = self.units(team=target_team, unit_type=unit_type)
            return len(found) >= needed

        return found if self.advance_until(_has_count, max_ticks=max_ticks, step_size=step_size) else []

    def flush(self) -> int:
        """Submits all staged commands to the connected agent (or offline movie) and clears the stage."""
        if not self._staged:
            return 0
        batch = list(self._staged)
        self._staged.clear()
        self._compiled.extend(copy.deepcopy(batch))
        self._cache.pop(("movie_commands",), None)
        if self._has_live_client():
            add_fn = self.client.add_commands
            try:
                res = add_fn(batch, auto_resync=False)
            except TypeError:
                res = add_fn(batch)
            return int(res.get("added", len(batch))) if isinstance(res, dict) else len(batch)
        if self.offline_movie is not None:
            self.offline_movie.commands.extend(batch)
            self.offline_movie.sort_and_normalize_commands()
            return len(batch)
        return len(batch)


# ---------------------------------------------------------------------------
# Sandboxed Macro, Reactive Compile & Optimizer Script Runners
# ---------------------------------------------------------------------------


def run_script_source(
    source: str,
    ctx: TasScriptContext,
    timeout_s: float = DEFAULT_SCRIPT_TIMEOUT_S,
    max_steps: int = DEFAULT_SCRIPT_MAX_STEPS,
    cancel_event: threading.Event | None = None,
    seed: int = 12345,
) -> tuple[bool, str, int]:
    """Validates and executes a Python TAS macro script in a restricted sandbox with loop/timeout guards."""
    buf = io.StringIO()
    try:
        tree = validate_script_source(source)
        code = compile(tree, _SCRIPT_FILENAME, "exec")
    except (ScriptSecurityError, SyntaxError) as exc:
        return False, f"[SECURITY / SYNTAX BLOCKED] {exc}", 0

    seeded_rng = _build_seeded_random_module(seed)
    print_fn = _make_sandbox_print(buf)
    env: dict[str, Any] = {
        "__name__": _SANDBOX_MODULE_NAME,
        "__builtins__": _make_safe_builtins(seeded_rng, print_fn=print_fn),
        "ctx": ctx,
        "math": math,
        "json": json,
        "random": seeded_rng,
        "dataclass": _safe_dataclass,
        "field": _safe_field,
    }
    try:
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


def _replace_client_commands_compat(
    client: Any,
    commands: list[dict[str, Any]],
    *,
    fresh_movie: bool,
) -> None:
    rep_fn = getattr(client, "replace_all_commands", None)
    if not callable(rep_fn):
        return
    try:
        rep_fn(
            commands,
            increment_rerecord=False,
            auto_resync=False,
            clear_units=fresh_movie,
            clear_checkpoints=fresh_movie,
        )
    except TypeError:
        rep_fn(commands, increment_rerecord=False, auto_resync=False)


def _prepare_reactive_client(
    client: Any,
    base_commands: list[dict[str, Any]] | None,
    start_tick: int | None,
    timeout_s: float,
    cancel_event: threading.Event | None,
) -> list[dict[str, Any]]:
    """Prepares a live client in PLAYBACK mode at `start_tick` (or current tick) and returns initial commands."""
    dismiss_fn = getattr(client, "dismiss_modal", None)
    if callable(dismiss_fn):
        with contextlib.suppress(Exception):
            dismiss_fn()

    st = client.get_state()
    mv = st.get("movie")
    cur_mode = str(mv.get("mode", "OFF")) if isinstance(mv, dict) and "mode" in mv else str(st.get("movieMode", "OFF"))
    if cur_mode != "PLAYBACK":
        set_mode_fn = getattr(client, "set_movie_mode", None)
        if callable(set_mode_fn):
            set_mode_fn("PLAYBACK")

    if base_commands is not None:
        init_cmds = copy.deepcopy(base_commands)
        _replace_client_commands_compat(client, init_cmds, fresh_movie=(len(init_cmds) == 0))
    else:
        get_mv_fn = getattr(client, "get_movie", None)
        init_cmds = list(get_mv_fn().get("commands", [])) if (start_tick is None and callable(get_mv_fn)) else []
        if start_tick is not None:
            _replace_client_commands_compat(client, init_cmds, fresh_movie=(len(init_cmds) == 0))

    if start_tick is not None:
        eff_start = max(0, int(start_tick))
        seek_fn = getattr(client, "seek_to_tick", None)
        if callable(seek_fn):
            try:
                seek_fn(eff_start, force_reload=True, reload_before_tick=eff_start, stop_on_outcome=False)
            except TypeError:
                seek_fn(eff_start, force_reload=True, reload_before_tick=eff_start)
            deadline = time.monotonic() + max(1.0, float(timeout_s))
            while time.monotonic() < deadline:
                if cancel_event is not None and cancel_event.is_set():
                    raise ScriptTimeoutError("Reactive compile cancelled by user.")
                cur_st = client.get_state()
                if not _is_state_seeking(cur_st) and int(cur_st.get("tick", -1)) >= eff_start:
                    break
                time.sleep(0.01)
    else:
        pause_fn = getattr(client, "pause", None)
        if callable(pause_fn) and not st.get("paused", True):
            with contextlib.suppress(Exception):
                pause_fn()
    return init_cmds


def run_reactive_compile_source(
    source: str,
    client: Any,
    *,
    base_commands: list[dict[str, Any]] | None = None,
    start_tick: int | None = None,
    default_team: int = 0,
    seed: int = 12345,
    max_live_ticks: int = 36000,
    timeout_s: float = DEFAULT_REACTIVE_TIMEOUT_S,
    max_steps: int = DEFAULT_REACTIVE_MAX_STEPS,
    cancel_event: threading.Event | None = None,
    on_progress: Callable[[int, int], None] | None = None,
) -> tuple[bool, str, list[dict[str, Any]]]:
    """Runs a live-stepping reactive script against RW and compiles emitted actions into deterministic `.rwtas` commands."""
    buf = io.StringIO()
    try:
        tree = validate_script_source(source)
        code = compile(tree, _SCRIPT_FILENAME, "exec")
    except (ScriptSecurityError, SyntaxError) as exc:
        return False, f"[SECURITY / SYNTAX BLOCKED] {exc}", []

    if client is None or not bool(getattr(client, "connected", True)):
        return False, "[ERROR] No live RW-TAS agent connected.", []

    try:
        init_cmds = _prepare_reactive_client(client, base_commands, start_tick, timeout_s, cancel_event)
        ctx = TasScriptContext(
            client=client,
            default_team=default_team,
            reactive_mode=True,
            max_live_ticks=max_live_ticks,
            timeout_s=timeout_s,
            cancel_event=cancel_event,
            on_progress=on_progress,
            base_commands=init_cmds,
        )
        seeded_rng = _build_seeded_random_module(seed)
        print_fn = _make_sandbox_print(buf)
        env: dict[str, Any] = {
            "__name__": _SANDBOX_MODULE_NAME,
            "__builtins__": _make_safe_builtins(seeded_rng, print_fn=print_fn),
            "ctx": ctx,
            "math": math,
            "json": json,
            "random": seeded_rng,
            "dataclass": _safe_dataclass,
            "field": _safe_field,
        }
        _run_with_trace_guard(
            lambda: exec(code, env, env),
            timeout_s=timeout_s,
            max_steps=max_steps,
            cancel_event=cancel_event,
        )
        ctx.flush()
        compiled = _normalize_compiled_commands(init_cmds + ctx.get_compiled_commands())
        return True, buf.getvalue(), compiled
    except ScriptTimeoutError as exc:
        prefix = buf.getvalue()
        msg = f"[TIMEOUT / LOOP GUARD] {exc}"
        return False, (f"{prefix}\n{msg}" if prefix else msg), []
    except Exception:
        return False, buf.getvalue() + "\n" + traceback.format_exc(), []


def _build_optimizer_script_env(
    probe_ctx: TasScriptContext,
    seeded_rng: types.ModuleType,
    print_fn: Callable[..., None] | None = None,
) -> dict[str, Any]:
    from .optimizer import (
        Choice,
        FloatRange,
        IntRange,
        obj_combat_advantage,
        obj_damage_dealt,
        obj_economy,
        obj_move_closer,
        obj_victory_igt,
    )

    env: dict[str, Any] = {
        "__name__": _SANDBOX_MODULE_NAME,
        "__builtins__": _make_safe_builtins(seeded_rng, print_fn=print_fn),
        "ctx": probe_ctx,
        "math": math,
        "json": json,
        "random": seeded_rng,
        "dataclass": _safe_dataclass,
        "field": _safe_field,
        "IntRange": IntRange,
        "FloatRange": FloatRange,
        "Choice": Choice,
        "obj_combat_advantage": obj_combat_advantage,
        "obj_damage_dealt": obj_damage_dealt,
        "obj_economy": obj_economy,
        "obj_victory_igt": obj_victory_igt,
        "obj_move_closer": obj_move_closer,
    }
    with contextlib.suppress(ImportError):
        from .seed_hunter import obj_ai_weakness

        env["obj_ai_weakness"] = obj_ai_weakness
    return env


def _parse_optimizer_script_config(cfg: dict[str, Any]) -> dict[str, Any]:
    baseline_tick = max(0, int(cfg.get("baseline_tick", 0)))
    auto_cutoff = bool(cfg.get("auto_cutoff", True))
    eval_tick_raw = cfg.get("eval_tick", 0 if auto_cutoff else 180)
    eval_tick = (
        None
        if (auto_cutoff or eval_tick_raw is None or int(eval_tick_raw) <= 0)
        else int(eval_tick_raw)
    )
    return {
        "baseline_tick": baseline_tick,
        "auto_cutoff": auto_cutoff,
        "eval_tick": eval_tick,
        "max_eval_ticks": max(1, int(cfg.get("max_eval_ticks", 5000))),
        "trial_timeout": max(1.0, float(cfg.get("trial_timeout", 30.0))),
        "strategy": str(cfg.get("strategy", "coordinate_descent")),
        "max_trials": max(1, int(cfg.get("max_trials", 60))),
        "seed": int(cfg.get("seed", 42)),
        "keep_base_commands": bool(cfg.get("keep_base_commands", True)),
        "prune_interval": max(1, int(cfg.get("prune_interval", 120))),
    }


def _validate_optimizer_exports(
    env: dict[str, Any],
) -> tuple[str | None, list[Any], Callable[..., Any] | None, Callable[..., Any] | None, Callable[..., Any] | None, Callable[..., Any] | None]:
    from .optimizer import Choice, FloatRange, IntRange

    params_spec = env.get("PARAMS")
    build_fn = env.get("build")
    run_fn = env.get("run")
    score_fn = env.get("score")
    prune_fn = env.get("prune_if")

    if not isinstance(params_spec, (list, tuple)) or not params_spec:
        return "Optimizer script must define a non-empty `PARAMS = [...]` list.", [], None, None, None, None
    for spec in params_spec:
        if not isinstance(spec, (IntRange, FloatRange, Choice)):
            return f"Invalid entry in PARAMS: {spec!r}. Use IntRange, FloatRange, or Choice.", [], None, None, None, None
    if not callable(build_fn) and not callable(run_fn):
        return "Optimizer script must define `def build(params, ctx): ...` or `def run(params, ctx): ...`.", [], None, None, None, None
    if score_fn is not None and not callable(score_fn):
        return "`score` must be a callable `def score(m): ...`.", [], None, None, None, None
    if prune_fn is not None and not callable(prune_fn):
        return "`prune_if` must be a callable `def prune_if(m) -> bool: ...`.", [], None, None, None, None
    return (
        None,
        list(params_spec),
        build_fn if callable(build_fn) else None,
        run_fn if callable(run_fn) else None,
        score_fn if callable(score_fn) else None,
        prune_fn if callable(prune_fn) else None,
    )


def _make_thread_isolated_callbacks(
    *,
    code: Any,
    probe_client: Any,
    default_team: int,
    base_seed: int,
    script_timeout_s: float,
    script_max_steps: int,
    cb_timeout_s: float,
    cb_max_steps: int,
    run_timeout_s: float,
    run_max_steps: int,
    cancel_event: threading.Event | None,
    has_run: bool,
    has_score: bool,
    has_prune: bool,
    print_fn: Callable[..., None] | None = None,
) -> tuple[
    Callable[[dict[str, Any], TasScriptContext], None] | None,
    Callable[[dict[str, Any], TasScriptContext], None] | None,
    Callable[[Any], float] | None,
    Callable[[Any], bool] | None,
]:
    """Creates per-thread sandboxed callback wrappers so parallel workers never race on script globals."""
    tls = threading.local()

    def _thread_env() -> dict[str, Any]:
        ns: dict[str, Any] | None = getattr(tls, "env", None)
        if ns is None:
            seeded = _build_seeded_random_module(base_seed)
            ns = _build_optimizer_script_env(
                TasScriptContext(client=probe_client, default_team=default_team),
                seeded,
                print_fn=print_fn,
            )
            _run_with_trace_guard(
                lambda: exec(code, ns, ns),
                timeout_s=script_timeout_s,
                max_steps=script_max_steps,
                cancel_event=cancel_event,
            )
            tls.env = ns
        return ns

    def _call_with_trial_seed(fn_name: str, params: dict[str, Any], ctx: TasScriptContext, tout: float, msteps: int) -> None:
        ns = _thread_env()
        ns["random"].seed(_deterministic_trial_seed(base_seed, params))
        fn = ns[fn_name]
        _run_with_trace_guard(
            lambda: fn(params, ctx),
            timeout_s=tout,
            max_steps=msteps,
            cancel_event=cancel_event,
        )

    build_cb = (
        None
        if has_run
        else (lambda p, c: _call_with_trial_seed("build", p, c, cb_timeout_s, cb_max_steps))
    )
    run_cb = (
        (lambda p, c: _call_with_trial_seed("run", p, c, run_timeout_s, run_max_steps))
        if has_run
        else None
    )
    score_cb = (
        (
            lambda m: float(
                _run_with_trace_guard(
                    lambda: _thread_env()["score"](m),
                    timeout_s=cb_timeout_s,
                    max_steps=cb_max_steps,
                    cancel_event=cancel_event,
                )
            )
        )
        if has_score
        else None
    )
    prune_cb = (
        (
            lambda m: bool(
                _run_with_trace_guard(
                    lambda: _thread_env()["prune_if"](m),
                    timeout_s=cb_timeout_s,
                    max_steps=cb_max_steps,
                    cancel_event=cancel_event,
                )
            )
        )
        if has_prune
        else None
    )
    return build_cb, run_cb, score_cb, prune_cb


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
    *,
    workers: int = 1,
    launcher_config: LauncherConfig | None = None,
    map_path: str = "",
    fixed_seed: int | None = None,
    ai_difficulty: int | None = None,
    worker_clients: Sequence[Any] | None = None,
) -> tuple[bool, str, Any | None, Any | None]:
    """Validates and runs a convention-based Optimizer script (`PARAMS`, `build` or `run`, optional `score`, `prune_if`, `CONFIG`).

    Supports both open-loop `def build(params, ctx):` and closed-loop reactive `def run(params, ctx):`,
    optional `def prune_if(m) -> bool:` early pruning, and single- or multi-worker (`workers > 1`) execution.

    Returns `(ok, output_text, OptimizationResult | None, TasOptimizer | ParallelTasOptimizer | None)`.
    """
    from .launcher import load_launcher_config
    from .optimizer import TasOptimizer, make_script_builder, obj_victory_igt
    from .parallel_optimizer import ParallelTasOptimizer, ParallelWorkerPool

    buf = io.StringIO()
    buf_lock = threading.Lock()
    print_fn = _make_sandbox_print(buf, lock=buf_lock)
    try:
        tree = validate_script_source(source)
        code = compile(tree, _OPT_SCRIPT_FILENAME, "exec")
    except (ScriptSecurityError, SyntaxError) as exc:
        return False, f"[SECURITY / SYNTAX BLOCKED] {exc}", None, None

    probe_ctx = TasScriptContext(client=client, default_team=default_team)
    seeded_rng = _build_seeded_random_module(42)
    env = _build_optimizer_script_env(probe_ctx, seeded_rng, print_fn=print_fn)
    try:
        _run_with_trace_guard(
            lambda: exec(code, env, env),
            timeout_s=script_timeout_s,
            max_steps=script_max_steps,
            cancel_event=cancel_event,
        )
    except ScriptTimeoutError as exc:
        with buf_lock:
            prefix = buf.getvalue()
        msg = f"[TIMEOUT / LOOP GUARD] {exc}"
        return False, (f"{prefix}\n{msg}" if prefix else msg), None, None
    except Exception:
        with buf_lock:
            prefix = buf.getvalue()
        return False, prefix + "\n" + traceback.format_exc(), None, None

    err, params_list, build_fn, run_fn, score_fn, prune_fn = _validate_optimizer_exports(env)
    if err is not None:
        return False, buf.getvalue() + "\n" + err, None, None

    raw_cfg = env.get("CONFIG")
    cfg = _parse_optimizer_script_config(raw_cfg if isinstance(raw_cfg, dict) else {})
    is_reactive = run_fn is not None
    run_timeout_s = (
        max(callback_timeout_s, float(cfg["trial_timeout"]))
        if callback_timeout_s == DEFAULT_CALLBACK_TIMEOUT_S
        else callback_timeout_s
    )
    run_max_steps = (
        max(callback_max_steps, DEFAULT_REACTIVE_MAX_STEPS)
        if callback_max_steps == DEFAULT_CALLBACK_MAX_STEPS
        else callback_max_steps
    )
    use_parallel = (worker_clients is not None and len(worker_clients) > 1) or int(workers) > 1

    if use_parallel:
        b_cb, r_cb, s_cb, p_cb = _make_thread_isolated_callbacks(
            code=code,
            probe_client=client,
            default_team=default_team,
            base_seed=int(cfg["seed"]),
            script_timeout_s=script_timeout_s,
            script_max_steps=script_max_steps,
            cb_timeout_s=callback_timeout_s,
            cb_max_steps=callback_max_steps,
            run_timeout_s=run_timeout_s,
            run_max_steps=run_max_steps,
            cancel_event=cancel_event,
            has_run=is_reactive,
            has_score=score_fn is not None,
            has_prune=prune_fn is not None,
            print_fn=print_fn,
        )
        builder = (
            make_script_builder(b_cb, default_team=default_team, keep_base_commands=bool(cfg["keep_base_commands"]))
            if b_cb is not None
            else None
        )
        reactive_runner = r_cb
        objective = s_cb if s_cb is not None else obj_victory_igt()
        guarded_prune = p_cb
    else:
        assert build_fn is not None or run_fn is not None
        builder = (
            make_script_builder(
                _wrap_guarded_callable(
                    build_fn,
                    timeout_s=callback_timeout_s,
                    max_steps=callback_max_steps,
                    cancel_event=cancel_event,
                ),
                default_team=default_team,
                keep_base_commands=bool(cfg["keep_base_commands"]),
            )
            if (not is_reactive and build_fn is not None)
            else None
        )
        reactive_runner = (
            _wrap_guarded_callable(
                run_fn,
                timeout_s=run_timeout_s,
                max_steps=run_max_steps,
                cancel_event=cancel_event,
            )
            if (is_reactive and run_fn is not None)
            else None
        )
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
        guarded_prune = (
            _wrap_guarded_callable(
                prune_fn,
                timeout_s=callback_timeout_s,
                max_steps=callback_max_steps,
                cancel_event=cancel_event,
            )
            if prune_fn is not None
            else None
        )

    pool: ParallelWorkerPool | None = None
    try:
        runner: Any
        if use_parallel:
            if worker_clients is not None and len(worker_clients) > 0:
                clients_list = list(worker_clients)
            else:
                lcfg = launcher_config if launcher_config is not None else load_launcher_config(auto_detect=True)
                eff_map = str(map_path or "").strip()
                if not eff_map and client is not None and bool(getattr(client, "connected", True)):
                    eff_map = str(client.get_state().get("mapPath") or "").strip()
                eff_seed = fixed_seed
                if eff_seed is None and client is not None and bool(getattr(client, "connected", True)):
                    raw_seed = client.get_state().get("seed")
                    if raw_seed is not None:
                        eff_seed = int(raw_seed)
                pool = ParallelWorkerPool(
                    worker_count=max(2, int(workers)),
                    launcher_config=lcfg,
                    map_path=eff_map,
                    fixed_seed=eff_seed,
                    ai_difficulty=ai_difficulty,
                )
                clients_list = pool.start(cancel_event=cancel_event)
            runner = ParallelTasOptimizer(
                clients=clients_list,
                base_commands=base_commands,
                baseline_tick=int(cfg["baseline_tick"]),
                eval_tick=cfg["eval_tick"],
                seek_timeout_s=float(cfg["trial_timeout"]),
                stop_on_victory=bool(cfg["auto_cutoff"] or score_fn is None),
                auto_cutoff=bool(cfg["auto_cutoff"]),
                max_eval_ticks=int(cfg["max_eval_ticks"]),
                prune_fn=guarded_prune,
                prune_interval=int(cfg["prune_interval"]),
            )
        else:
            runner = TasOptimizer(
                client=client,
                base_commands=base_commands,
                baseline_tick=int(cfg["baseline_tick"]),
                eval_tick=cfg["eval_tick"],
                seek_timeout_s=float(cfg["trial_timeout"]),
                stop_on_victory=bool(cfg["auto_cutoff"] or score_fn is None),
                auto_cutoff=bool(cfg["auto_cutoff"]),
                max_eval_ticks=int(cfg["max_eval_ticks"]),
                prune_fn=guarded_prune,
                prune_interval=int(cfg["prune_interval"]),
            )

        res = runner.run_search(
            strategy=str(cfg["strategy"]),
            param_space=params_list,
            builder=builder,
            objective=objective,
            max_trials=int(cfg["max_trials"]),
            seed=int(cfg["seed"]),
            cancel_event=cancel_event,
            on_trial=on_trial,
            evaluate_baseline=True,
            reactive_runner=reactive_runner,
            default_team=default_team,
            keep_base_commands=bool(cfg["keep_base_commands"]),
        )
        with buf_lock:
            out_txt = buf.getvalue()
        return True, out_txt, res, runner
    except ScriptTimeoutError as exc:
        with buf_lock:
            prefix = buf.getvalue()
        msg = f"[TIMEOUT / LOOP GUARD] {exc}"
        return False, (f"{prefix}\n{msg}" if prefix else msg), None, None
    except Exception:
        with buf_lock:
            prefix = buf.getvalue()
        return False, prefix + "\n" + traceback.format_exc(), None, None
    finally:
        if pool is not None:
            pool.stop()
