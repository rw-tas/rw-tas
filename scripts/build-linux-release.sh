#!/usr/bin/env bash
# Build the clean-room RW-TAS Linux / Steam Deck release tarball (RW-TAS-v<ver>-Linux.tar.gz).
# Preserves POSIX executable permissions (+x) and enforces strict public archive hygiene.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"

VERSION="1.3.1"
OUTPUT_DIR="${REPO_ROOT}/dist"
AGENT_JAR=""
SKIP_BUILD=0

usage() {
    cat <<'EOF'
Usage: ./scripts/build-linux-release.sh [options]
  --version <ver>       Release version without leading v (default: 1.3.1)
  --output-dir <dir>    Output directory (default: dist)
  --agent-jar <path>    Path to shaded rw-tas-agent.jar (optional)
  --skip-build          Skip './gradlew :agent:shadowJar'
EOF
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        --version) VERSION="$2"; shift 2 ;;
        --output-dir) OUTPUT_DIR="$2"; shift 2 ;;
        --agent-jar) AGENT_JAR="$2"; shift 2 ;;
        --skip-build) SKIP_BUILD=1; shift ;;
        -h|--help) usage; exit 0 ;;
        *) echo "[RELEASE-LINUX] Unknown option: $1" >&2; usage >&2; exit 2 ;;
    esac
done

CLEAN_VER="${VERSION#v}"
mkdir -p "${OUTPUT_DIR}"
OUTPUT_DIR="$(cd "${OUTPUT_DIR}" && pwd)"

if [[ "${SKIP_BUILD}" -eq 0 && -z "${AGENT_JAR}" ]]; then
    echo "[RELEASE-LINUX] Building shaded Java agent JAR..."
    (cd "${REPO_ROOT}" && ./gradlew :agent:shadowJar --console=plain)
fi

if [[ -z "${AGENT_JAR}" ]]; then
    AGENT_JAR="${REPO_ROOT}/agent/build/libs/rw-tas-agent.jar"
fi
if [[ ! -f "${AGENT_JAR}" ]]; then
    echo "[RELEASE-LINUX] ERROR: Agent JAR not found at '${AGENT_JAR}'." >&2
    exit 1
fi

BUNDLE_NAME="RW-TAS-v${CLEAN_VER}-Linux"
STAGE_ROOT="${OUTPUT_DIR}/_stage_linux_v${CLEAN_VER}"
STAGE_DIR="${STAGE_ROOT}/${BUNDLE_NAME}"
rm -rf "${STAGE_ROOT}"
trap 'rm -rf "${STAGE_ROOT}"' EXIT

mkdir -p "${STAGE_DIR}/companion" "${STAGE_DIR}/docs" "${STAGE_DIR}/scripts"

cp "${AGENT_JAR}" "${STAGE_DIR}/rw-tas-agent.jar"

# Copy clean companion/ tree (excluding tests, caches, and dev live probe)
python3 - "${REPO_ROOT}/companion" "${STAGE_DIR}/companion" <<'PY'
import shutil
import sys
from pathlib import Path

src = Path(sys.argv[1])
dst = Path(sys.argv[2])
for f in src.rglob("*"):
    if not f.is_file():
        continue
    rel = f.relative_to(src).as_posix()
    parts = rel.split("/")
    if "__pycache__" in parts or "tests" in parts or rel == "verify_live_ipc.py":
        continue
    if rel.endswith((".pyc", ".pyo")):
        continue
    target = dst / rel
    target.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(f, target)
PY

for doc in README.md LICENSE CHANGELOG.md; do
    if [[ -f "${REPO_ROOT}/${doc}" ]]; then
        cp "${REPO_ROOT}/${doc}" "${STAGE_DIR}/${doc}"
    fi
done

for pub_doc in OPTIMIZER.md ARCHITECTURE.md; do
    if [[ -f "${REPO_ROOT}/docs/${pub_doc}" ]]; then
        cp "${REPO_ROOT}/docs/${pub_doc}" "${STAGE_DIR}/docs/${pub_doc}"
    fi
done

for sh_script in launch-tas.sh launch-tastudio.sh run-optimizer.sh hunt-seeds.sh verify-desync.sh import-replay.sh; do
    if [[ -f "${REPO_ROOT}/scripts/${sh_script}" ]]; then
        cp "${REPO_ROOT}/scripts/${sh_script}" "${STAGE_DIR}/scripts/${sh_script}"
        chmod 755 "${STAGE_DIR}/scripts/${sh_script}"
    fi
done

cat <<'EOF' > "${STAGE_DIR}/Launch-RW-TAS.sh"
#!/usr/bin/env bash
# Launch RW-TAS Studio Companion on Linux / Steam Deck.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

if ! command -v python3 >/dev/null 2>&1; then
    echo "[RW-TAS] ERROR: python3 (3.10+) was not found on PATH." >&2
    exit 1
fi

if ! python3 -c "import tkinter" >/dev/null 2>&1; then
    echo "[RW-TAS] ERROR: Python Tkinter is not installed." >&2
    echo "[RW-TAS] On Debian/Ubuntu/WSL2 run: sudo apt install -y python3-tk x11-xserver-utils" >&2
    exit 1
fi

cd "${SCRIPT_DIR}"
exec python3 -m companion "$@"
EOF
chmod 755 "${STAGE_DIR}/Launch-RW-TAS.sh"

# Syntax-check every bundled shell script
for sh_file in "${STAGE_DIR}/Launch-RW-TAS.sh" "${STAGE_DIR}"/scripts/*.sh; do
    bash -n "${sh_file}"
done

# Smoke-test companion imports & agent JAR resolution from the staged directory
(
    cd "${STAGE_DIR}"
    python3 - "${STAGE_DIR}" <<'PY'
import pathlib
import sys
import companion.launcher as L

stage = pathlib.Path(sys.argv[1]).resolve()
assert pathlib.Path(L.__file__).resolve().is_relative_to(stage), L.__file__
jar = L.find_agent_jar()
assert jar is not None and jar.resolve() == (stage / "rw-tas-agent.jar").resolve(), jar
print("LINUX_BUNDLE_SMOKE_OK", sys.version.split()[0], jar.name)
PY
)

# Clean any __pycache__ produced by the smoke test
find "${STAGE_DIR}" -type d -name "__pycache__" -exec rm -rf {} +

TAR_PATH="${OUTPUT_DIR}/${BUNDLE_NAME}.tar.gz"
rm -f "${TAR_PATH}"
tar -C "${STAGE_ROOT}" -czf "${TAR_PATH}" "${BUNDLE_NAME}"

# Strict clean-room archive hygiene audit
if tar -tzf "${TAR_PATH}" | grep -E '(^|/)(MAPPINGS|PLAN|STATUS|AGENTS)\.md$|(^|/)_local_ref(/|$)|(^|/)__pycache__(/|$)|\.pyc$' >/dev/null; then
    echo "[RELEASE-LINUX] ERROR: Tarball contains forbidden internal or cache file!" >&2
    exit 1
fi

# Verify Launch-RW-TAS.sh carries executable permission in the tarball
if ! tar -tvzf "${TAR_PATH}" | grep -E '^-rwx.*Launch-RW-TAS\.sh$' >/dev/null; then
    echo "[RELEASE-LINUX] ERROR: Launch-RW-TAS.sh is missing executable (+x) mode in tarball!" >&2
    exit 1
fi

SUM_LINE="$(sha256sum "${TAR_PATH}" | awk '{print $1}')  $(basename "${TAR_PATH}")"
printf '%s\n' "${SUM_LINE}" > "${OUTPUT_DIR}/SHA256SUMS-linux.txt"

TAR_KB="$(du -k "${TAR_PATH}" | awk '{print $1}')"
echo "[RELEASE-LINUX] Built ${TAR_PATH} (${TAR_KB} KB)"
echo "[RELEASE-LINUX] SHA256: ${SUM_LINE}"
