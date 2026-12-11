"""CLI entrypoint for launching the external Python TAStudio Companion UI."""

from __future__ import annotations

import argparse

from .tastudio_app import TaStudioApp


def main() -> None:
    parser = argparse.ArgumentParser(description="RW-TAS Studio — External Python Companion UI")
    parser.add_argument("--host", default="127.0.0.1", help="Agent IPC loopback host (default: 127.0.0.1)")
    parser.add_argument("--port", type=int, default=43980, help="Agent IPC WebSocket port (default: 43980)")
    parser.add_argument("--no-autoconnect", action="store_true", help="Do not connect automatically on startup")
    args = parser.parse_args()

    app = TaStudioApp(host=args.host, port=args.port, auto_connect=not args.no_autoconnect)
    app.run()


if __name__ == "__main__":
    main()
