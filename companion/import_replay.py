"""CLI converter for importing vanilla Rusted Warfare 1.15 `.replay` files into `.rwtas`.

Zero third-party dependencies (pure Python 3.10+ stdlib).
Connects to an already-running RW-TAS agent over loopback WebSocket JSON-RPC, OR with
`--spawn` launches a brief silent 320x240 RW-TAS worker against your read-only Steam
Rusted Warfare install, converts the `.replay`, and shuts the worker down cleanly.
"""

from __future__ import annotations

import argparse
import json
import socket
import subprocess
import sys
import time
from collections.abc import Sequence
from pathlib import Path
from typing import Any

from .launcher import (
    LauncherConfig,
    is_valid_rw_install_dir,
    launch_rusted_warfare,
    load_launcher_config,
)
from .rwtas_client import RwTasClient


def _pick_free_loopback_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        return int(s.getsockname()[1])


def _wait_for_ipc_ready(
    host: str,
    port: int,
    *,
    timeout_s: float = 30.0,
    proc: subprocess.Popen[bytes] | None = None,
) -> RwTasClient:
    deadline = time.monotonic() + max(1.0, timeout_s)
    last_err: Exception | None = None
    while time.monotonic() < deadline:
        if proc is not None and proc.poll() is not None:
            raise RuntimeError(
                f"Spawned RW-TAS worker exited early (exit code {proc.returncode}). Check logs/rw-tas.log."
            )
        cli = RwTasClient(host=host, port=port)
        try:
            cli.connect(timeout=1.5)
            cli.ping()
            return cli
        except Exception as exc:
            last_err = exc
            cli.close()
            time.sleep(0.25)
    raise TimeoutError(f"Timed out connecting to RW-TAS agent at ws://{host}:{port}/ ({last_err})")


def _terminate_worker(proc: subprocess.Popen[bytes] | None) -> None:
    if proc is None or proc.poll() is not None:
        return
    try:
        proc.terminate()
        proc.wait(timeout=4.0)
    except Exception:
        try:
            proc.kill()
            proc.wait(timeout=2.0)
        except Exception:
            pass


def build_arg_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="python -m companion.import_replay",
        description="Convert a vanilla Rusted Warfare 1.15 .replay file into an editable .rwtas movie.",
    )
    parser.add_argument("--replay", required=True, help="Path to source vanilla .replay file.")
    parser.add_argument(
        "--output",
        default="",
        help="Destination .rwtas path (default: <replay_stem>_imported.rwtas next to source or in runs/).",
    )
    parser.add_argument("--host", default="127.0.0.1", help="RW-TAS agent IPC host (default: 127.0.0.1).")
    parser.add_argument("--port", type=int, default=43980, help="RW-TAS agent IPC port (default: 43980).")
    parser.add_argument(
        "--spawn",
        action="store_true",
        help="Spawn a temporary silent 320x240 RW-TAS worker if no RW-TAS window is running.",
    )
    parser.add_argument("--arch", choices=("64", "32"), default="64", help="Bundled JVM arch when --spawn is used.")
    parser.add_argument("--steam-rw-dir", default="", help="Optional Steam Rusted Warfare install path for --spawn.")
    parser.add_argument(
        "--player-team",
        type=int,
        default=None,
        help="Explicit team ID to import (default: auto-detect local player team from .replay).",
    )
    parser.add_argument(
        "--include-all-teams",
        action="store_true",
        help="Import commands from all teams (including AI) instead of filtering to the player team.",
    )
    parser.add_argument(
        "--include-system-commands",
        action="store_true",
        help="Include low-level engine system commands.",
    )
    parser.add_argument(
        "--no-load",
        action="store_true",
        help="Do not load the imported movie into the connected agent's active timeline.",
    )
    parser.add_argument(
        "--lint",
        action="store_true",
        help="Trigger post-import dry-run Lint & Remap (requires connected agent in an active match).",
    )
    parser.add_argument(
        "--timeout",
        type=float,
        default=30.0,
        help="RPC / worker startup timeout in seconds (default: 30).",
    )
    parser.add_argument("--json", action="store_true", dest="json_output", help="Print raw JSON result.")
    return parser


def resolve_default_output_path(replay_path: Path, explicit_output: str) -> Path:
    if explicit_output.strip():
        return Path(explicit_output).expanduser().resolve()
    return replay_path.with_name(f"{replay_path.stem}_imported.rwtas").resolve()


def run_import(args: argparse.Namespace) -> dict[str, Any]:
    replay_path = Path(args.replay).expanduser().resolve()
    if not replay_path.is_file():
        raise FileNotFoundError(f"Replay file not found: {replay_path}")
    out_path = resolve_default_output_path(replay_path, args.output)

    proc: subprocess.Popen[bytes] | None = None
    client: RwTasClient | None = None
    host = str(args.host or "127.0.0.1")
    port = int(args.port)

    try:
        if args.spawn:
            base_cfg = load_launcher_config(auto_detect=True)
            rw_dir = str(args.steam_rw_dir or base_cfg.steam_rw_dir).strip()
            if not is_valid_rw_install_dir(rw_dir):
                raise RuntimeError(
                    "Steam Rusted Warfare install directory not found. Pass --steam-rw-dir or configure it in TAStudio."
                )
            port = _pick_free_loopback_port()
            spawn_cfg = LauncherConfig(
                steam_rw_dir=rw_dir,
                arch=args.arch,
                width=320,
                height=240,
                start_paused=True,
                no_sound=True,
                auto_dismiss_briefing=True,
                ipc_port=port,
            )
            proc = launch_rusted_warfare(spawn_cfg)
            host = "127.0.0.1"

        client = _wait_for_ipc_ready(host, port, timeout_s=float(args.timeout), proc=proc)
        load_into_agent = (not bool(args.no_load)) and (not bool(args.spawn))
        return client.import_replay(
            str(replay_path),
            output_path=str(out_path),
            player_team=args.player_team,
            include_all_teams=bool(args.include_all_teams),
            include_system_commands=bool(args.include_system_commands),
            load_into_agent=load_into_agent,
            run_lint=bool(args.lint) and load_into_agent,
            include_movie=False,
            timeout=float(args.timeout),
        )
    finally:
        if client is not None:
            client.close()
        _terminate_worker(proc)


def main(argv: Sequence[str] | None = None) -> int:
    parser = build_arg_parser()
    args = parser.parse_args(list(argv) if argv is not None else None)
    try:
        res = run_import(args)
    except Exception as exc:
        print(f"[IMPORT] ERROR: {exc}", file=sys.stderr)
        return 1

    if args.json_output:
        print(json.dumps(res, indent=2))
        return 0

    print(
        f"[IMPORT] OK: {res.get('mapName') or res.get('mapPath')} "
        f"(mode={res.get('gameMode')}, seed={res.get('initialSeed')}, aiDiff={res.get('aiDifficulty')})"
    )
    if res.get("includeAllTeams"):
        print(
            f"[IMPORT] Commands: {res.get('importedCommands')} cmds imported "
            f"(ALL teams; endTick={res.get('endTick')})"
        )
    else:
        print(
            f"[IMPORT] Commands: {res.get('importedCommands')} player cmds imported "
            f"({res.get('skippedOtherTeamCommands', 0)} AI/other-team filtered, "
            f"{res.get('totalRcCommands')} total rc; team={res.get('filterTeamId')}, endTick={res.get('endTick')})"
        )
    if res.get("outputPath"):
        print(f"[IMPORT] Saved .rwtas: {res.get('outputPath')}")
    for w in res.get("warnings") or []:
        print(f"[IMPORT] WARN: {w}", file=sys.stderr)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
