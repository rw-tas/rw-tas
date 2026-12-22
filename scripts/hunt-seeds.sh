#!/usr/bin/env bash
# Run the RW-TAS Parallel Seed Hunter & AI-Weakness Sweeper CLI on Linux / Steam Deck.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"

if [[ -x "${REPO_ROOT}/.venv/bin/python" ]]; then
    PYTHON_BIN="${REPO_ROOT}/.venv/bin/python"
elif command -v python3 >/dev/null 2>&1; then
    PYTHON_BIN="$(command -v python3)"
else
    echo "[RW-TAS] ERROR: python3 not found." >&2
    exit 1
fi

cd "${REPO_ROOT}"
exec "${PYTHON_BIN}" -m companion.seed_hunter "$@"
