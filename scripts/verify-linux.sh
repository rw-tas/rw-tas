#!/usr/bin/env bash
# Hands-free Linux / WSL2 pre-release verification suite for RW-TAS.
# Runs Python unit/UI tests, live native Linux RW-TAS IPC verification, savestate
# determinism bisection, 2-worker parallel Seed Hunter, and Linux tarball smoke tests
# while asserting the Steam Rusted Warfare directory remains strictly read-only.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"

STEAM_RW_DIR="${RW_STEAM_DIR:-}"
MAP_PATH="maps/normal/l010;[demo]mission_1__-__Dividing_River.tmx"
FIXED_SEED=12345
AI_DIFFICULTY=0
IPC_PORT=44280
SEED_BASE_PORT=44320
SKIP_TARBALL=0

usage() {
    cat <<'EOF'
Usage: ./scripts/verify-linux.sh [options]
  --steam-rw-dir <dir>    Steam Rusted Warfare install dir (auto-detected if omitted)
  --map <path>            RW map path (default: Mission 1 Dividing River)
  --seed <int>            Fixed deterministic RNG seed (default: 12345)
  --ai-difficulty <int>   AI difficulty override for live tests (default: 0)
  --ipc-port <port>       Loopback port for live IPC test (default: 44280)
  --skip-tarball          Skip Stage [5/5] Linux release tarball build & smoke test
EOF
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        --steam-rw-dir) STEAM_RW_DIR="$2"; shift 2 ;;
        --map) MAP_PATH="$2"; shift 2 ;;
        --seed) FIXED_SEED="$2"; shift 2 ;;
        --ai-difficulty) AI_DIFFICULTY="$2"; shift 2 ;;
        --ipc-port) IPC_PORT="$2"; shift 2 ;;
        --skip-tarball) SKIP_TARBALL=1; shift ;;
        -h|--help) usage; exit 0 ;;
        *) echo "[VERIFY-LINUX] Unknown option: $1" >&2; usage >&2; exit 2 ;;
    esac
done

detect_steam_rw_dir() {
    local candidates=(
        "${HOME}/.local/share/Steam/steamapps/common/Rusted Warfare"
        "${HOME}/.steam/steam/steamapps/common/Rusted Warfare"
        "${HOME}/.steam/debian-installation/steamapps/common/Rusted Warfare"
        "${HOME}/.var/app/com.valvesoftware.Steam/.local/share/Steam/steamapps/common/Rusted Warfare"
        "/run/media/mmcblk0p1/steamapps/common/Rusted Warfare"
    )
    for cand in "${candidates[@]}"; do
        if [[ -f "${cand}/game-lib.jar" && -d "${cand}/libs" ]]; then
            echo "${cand}"
            return 0
        fi
    done
    return 1
}

if [[ -z "${STEAM_RW_DIR}" ]]; then
    if ! STEAM_RW_DIR="$(detect_steam_rw_dir)"; then
        echo "[VERIFY-LINUX] ERROR: Could not auto-detect Steam Linux Rusted Warfare install. Pass --steam-rw-dir <path>." >&2
        exit 1
    fi
fi

if [[ ! -f "${STEAM_RW_DIR}/game-lib.jar" || ! -d "${STEAM_RW_DIR}/libs" ]]; then
    echo "[VERIFY-LINUX] ERROR: Invalid Rusted Warfare directory: ${STEAM_RW_DIR}" >&2
    exit 1
fi

AGENT_JAR="${REPO_ROOT}/agent/build/libs/rw-tas-agent.jar"
if [[ ! -f "${AGENT_JAR}" ]]; then
    echo "[VERIFY-LINUX] ERROR: Shaded agent JAR missing at ${AGENT_JAR}. Build it first with Gradle." >&2
    exit 1
fi

if ! command -v python3 >/dev/null 2>&1; then
    echo "[VERIFY-LINUX] ERROR: python3 (3.10+) not found on PATH." >&2
    exit 1
fi

if ! command -v xrandr >/dev/null 2>&1; then
    echo "[VERIFY-LINUX] ERROR: xrandr not found (install x11-xserver-utils)." >&2
    exit 1
fi

TMP_WORK="$(mktemp -d "${TMPDIR:-/tmp}/rwtas-verify-linux.XXXXXX")"
RW_PID=""

cleanup() {
    if [[ -n "${RW_PID}" ]] && kill -0 "${RW_PID}" 2>/dev/null; then
        kill "${RW_PID}" 2>/dev/null || true
        sleep 0.5
        kill -9 "${RW_PID}" 2>/dev/null || true
    fi
    rm -rf "${TMP_WORK}"
}
trap cleanup EXIT

snapshot_steam_dir() {
    python3 - "$1" <<'PY'
import os, sys
root = sys.argv[1]
entries = []
for dirpath, dirnames, filenames in os.walk(root):
    # Exclude RW's own runtime mod-info cache dir refreshed by the engine itself on boot;
    # keep root files (game-lib.jar, preferences.ini), libs/, assets/, replays/, saves/ strictly guarded.
    if os.path.abspath(dirpath) == os.path.abspath(root):
        dirnames[:] = sorted(d for d in dirnames if d != "cache")
    else:
        dirnames.sort()
    for fn in sorted(filenames):
        full = os.path.join(dirpath, fn)
        rel = os.path.relpath(full, root)
        st = os.lstat(full)
        entries.append(f"{rel}|{st.st_size}|{int(st.st_mtime)}")
print("\n".join(entries))
PY
}

START_TS="$(date +%s)"
echo "========================================================================"
echo " RW-TAS Automated Linux Verification Suite (Hands-Free)"
echo " Steam RW : ${STEAM_RW_DIR}"
echo " Map      : ${MAP_PATH} | Seed=${FIXED_SEED} | AiDiff=${AI_DIFFICULTY}"
echo "========================================================================"

STEAM_SNAP_BEFORE="${TMP_WORK}/steam_before.txt"
STEAM_SNAP_AFTER="${TMP_WORK}/steam_after.txt"
snapshot_steam_dir "${STEAM_RW_DIR}" > "${STEAM_SNAP_BEFORE}"
BEFORE_COUNT="$(wc -l < "${STEAM_SNAP_BEFORE}")"
echo "[VERIFY-LINUX] Steam read-only snapshot captured (${BEFORE_COUNT} files)."

# ---------------------------------------------------------------------------
# [1/5] Python Unit & Headless Tkinter UI Suite on Native Linux
# ---------------------------------------------------------------------------
echo ""
echo "[1/5] Running full Python companion unit & Tkinter UI tests on Linux..."
(cd "${REPO_ROOT}" && python3 -m unittest discover -s companion/tests -v)

# ---------------------------------------------------------------------------
# [2/5] Live Linux RW-TAS + Full v1.3.0 WebSocket IPC Verification
# ---------------------------------------------------------------------------
echo ""
echo "[2/5] Running live Linux RW-TAS + v1.3.0 WebSocket IPC verification..."
LIVE_LOG="${TMP_WORK}/live-rw.log"
bash "${REPO_ROOT}/scripts/launch-tas.sh" \
    --steam-rw-dir "${STEAM_RW_DIR}" \
    --width 320 \
    --height 240 \
    --start-paused \
    --auto-dismiss-briefing \
    --no-sound \
    --suppress-settings-save \
    --force-windowed \
    --fixed-seed "${FIXED_SEED}" \
    --ai-difficulty "${AI_DIFFICULTY}" \
    --auto-load-map "${MAP_PATH}" \
    --ipc-port "${IPC_PORT}" >"${LIVE_LOG}" 2>&1 &
RW_PID=$!

set +e
(cd "${REPO_ROOT}" && python3 -m companion.verify_live_ipc --port "${IPC_PORT}")
IPC_RC=$?
set -e

if kill -0 "${RW_PID}" 2>/dev/null; then
    kill "${RW_PID}" 2>/dev/null || true
    wait "${RW_PID}" 2>/dev/null || true
fi
RW_PID=""

if [[ "${IPC_RC}" -ne 0 ]]; then
    echo "[VERIFY-LINUX] FAIL: Live Linux IPC verification failed (exit ${IPC_RC}). Tail of RW log:" >&2
    tail -n 60 "${LIVE_LOG}" >&2 || true
    exit "${IPC_RC}"
fi

# ---------------------------------------------------------------------------
# [3/5] Live Linux Savestate Determinism Bisector (H1 == H2)
# ---------------------------------------------------------------------------
echo ""
echo "[3/5] Running live Linux savestate determinism check (verify-desync.sh)..."
bash "${REPO_ROOT}/scripts/verify-desync.sh" \
    --mode savestate \
    --spawn \
    --steam-rw-dir "${STEAM_RW_DIR}" \
    --map "${MAP_PATH}" \
    --seed "${FIXED_SEED}" \
    --save-tick 180 \
    --target-tick 360 \
    --port "$((IPC_PORT + 1))"

# ---------------------------------------------------------------------------
# [4/5] Live Linux Multi-Worker Parallel Seed Hunter (2 silent workers)
# ---------------------------------------------------------------------------
echo ""
echo "[4/5] Running live Linux 2-worker Parallel Seed Hunter (hunt-seeds.sh)..."
SEED_REPORT="${TMP_WORK}/linux-seed-report.json"
bash "${REPO_ROOT}/scripts/hunt-seeds.sh" \
    --seeds "12345..12346" \
    --eval-tick 120 \
    --objective ai_weakness \
    --workers 2 \
    --base-port "${SEED_BASE_PORT}" \
    --ai-difficulty "${AI_DIFFICULTY}" \
    --map-path "${MAP_PATH}" \
    --report "${SEED_REPORT}"

python3 - "${SEED_REPORT}" <<'PY'
import json, sys
data = json.loads(open(sys.argv[1], encoding="utf-8").read())
assert int(data.get("seedsTested", 0)) == 2, f"Expected 2 seeds tested: {data}"
best = data.get("best")
assert isinstance(best, dict) and best.get("seed") in (12345, 12346), f"Bad best seed: {data}"
for row in data.get("results") or []:
    assert not row.get("error"), f"Seed trial error: {row}"
    assert int(row.get("tick", 0)) == 120, f"Unexpected tick: {row}"
print(f"[VERIFY-LINUX] Parallel Seed Hunter JSON OK: seedsTested=2 best={best['seed']} score={best['score']}")
PY

# ---------------------------------------------------------------------------
# [5/5] Linux Release Tarball Build & Isolated Smoke Test
# ---------------------------------------------------------------------------
if [[ "${SKIP_TARBALL}" -eq 0 ]]; then
    echo ""
    echo "[5/5] Building & smoke-testing clean-room Linux release tarball..."
    TAR_OUT="${TMP_WORK}/dist"
    bash "${REPO_ROOT}/scripts/build-linux-release.sh" --skip-build --output-dir "${TAR_OUT}"
    TARBALL="$(find "${TAR_OUT}" -maxdepth 1 -name 'RW-TAS-v*-Linux.tar.gz' | head -n 1)"
    if [[ -z "${TARBALL}" || ! -f "${TARBALL}" ]]; then
        echo "[VERIFY-LINUX] FAIL: Linux release tarball not created." >&2
        exit 1
    fi
    EXTRACT_DIR="${TMP_WORK}/extracted"
    mkdir -p "${EXTRACT_DIR}"
    tar -xzf "${TARBALL}" -C "${EXTRACT_DIR}"
    BUNDLE_DIR="$(find "${EXTRACT_DIR}" -mindepth 1 -maxdepth 1 -type d | head -n 1)"
    for exe_sh in Launch-RW-TAS.sh scripts/launch-tas.sh scripts/launch-tastudio.sh scripts/run-optimizer.sh scripts/hunt-seeds.sh scripts/verify-desync.sh scripts/import-replay.sh; do
        if [[ ! -x "${BUNDLE_DIR}/${exe_sh}" ]]; then
            echo "[VERIFY-LINUX] FAIL: Missing or non-executable script in tarball: ${exe_sh}" >&2
            exit 1
        fi
    done
    (cd "${BUNDLE_DIR}" && python3 - "${BUNDLE_DIR}" <<'PY'
import pathlib, sys
import companion.launcher as L
from companion.tastudio_app import TaStudioApp

bundle = pathlib.Path(sys.argv[1]).resolve()
jar = L.find_agent_jar(bundle)
assert jar is not None and jar.resolve() == (bundle / "rw-tas-agent.jar").resolve(), jar
app = TaStudioApp(auto_connect=False)
app.root.update_idletasks()
app.close()
print(f"[VERIFY-LINUX] Tarball isolated smoke test PASSED ({bundle.name}, {jar.name})")
PY
    )
else
    echo ""
    echo "[5/5] Skipped Linux release tarball check (--skip-tarball)."
fi

# ---------------------------------------------------------------------------
# Final Steam Read-Only Integrity Check
# ---------------------------------------------------------------------------
snapshot_steam_dir "${STEAM_RW_DIR}" > "${STEAM_SNAP_AFTER}"
if ! diff -u "${STEAM_SNAP_BEFORE}" "${STEAM_SNAP_AFTER}" >/dev/null 2>&1; then
    echo "[VERIFY-LINUX] FAIL: Steam Rusted Warfare directory was modified!" >&2
    diff -u "${STEAM_SNAP_BEFORE}" "${STEAM_SNAP_AFTER}" >&2 || true
    exit 1
fi
AFTER_COUNT="$(wc -l < "${STEAM_SNAP_AFTER}")"
END_TS="$(date +%s)"
ELAPSED="$((END_TS - START_TS))"

echo ""
echo "========================================================================"
echo " ALL LINUX VERIFICATION CHECKS PASSED in ${ELAPSED}s! (Steam read-only: ${BEFORE_COUNT} == ${AFTER_COUNT} files)"
echo "========================================================================"
