#!/usr/bin/env bash
# Launch Steam Rusted Warfare 1.15 on Linux / Steam Deck with RW-TAS (-javaagent).
# Strictly read-only with respect to the Steam game directory.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"

WIDTH=1280
HEIGHT=720
START_PAUSED=0
AUTO_DISMISS_BRIEFING=0
NO_SOUND=0
SUPPRESS_SETTINGS_SAVE=0
FORCE_WINDOWED=0
IPC_PORT=43980
FIXED_SEED=""
AI_DIFFICULTY=""
AUTO_LOAD_MAP=""
MOVIE_MODE=""
MOVIE_FILE=""
HOTKEYS_FILE=""
HOTKEY_PRESET=""
MAX_HEAP_MB=1500
STEAM_RW_DIR="${RW_STEAM_DIR:-}"

usage() {
    cat <<'EOF'
Usage: ./scripts/launch-tas.sh [options]
  --steam-rw-dir <dir>        Steam Rusted Warfare install dir (auto-detected if omitted)
  --width <px>                Window width (default: 1280)
  --height <px>               Window height (default: 720)
  --start-paused              Start match paused at Tick 0
  --auto-dismiss-briefing     Auto-dismiss mission briefing modal
  --no-sound                  Disable audio/music (-nosound -nomusic)
  --suppress-settings-save    Prevent RW from writing preferences.ini (read-only Steam safe)
  --force-windowed            Force windowed mode in RAM (keeps 320x240 workers small)
  --ipc-port <port>           WebSocket IPC port (default: 43980)
  --fixed-seed <int>          Fixed deterministic RNG seed
  --ai-difficulty <int>       Override unlocked AI difficulty in RAM
  --auto-load-map <path>      Auto-load RW map path on boot
  --movie-mode <mode>         off | record | playback | read_write
  --movie-file <path>         Path to .rwtas movie file
  --hotkeys-file <path>       Custom rwtas-hotkeys.properties file
  --hotkey-preset <name>      US | QWERTZ | AZERTY | NORDIC | LAPTOP | NUMPAD
  --max-heap-mb <mb>          JVM -Xmx limit in MB (default: 1500)
EOF
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        --steam-rw-dir) STEAM_RW_DIR="$2"; shift 2 ;;
        --width) WIDTH="$2"; shift 2 ;;
        --height) HEIGHT="$2"; shift 2 ;;
        --start-paused) START_PAUSED=1; shift ;;
        --auto-dismiss-briefing) AUTO_DISMISS_BRIEFING=1; shift ;;
        --no-sound) NO_SOUND=1; shift ;;
        --suppress-settings-save) SUPPRESS_SETTINGS_SAVE=1; shift ;;
        --force-windowed) FORCE_WINDOWED=1; shift ;;
        --ipc-port) IPC_PORT="$2"; shift 2 ;;
        --fixed-seed) FIXED_SEED="$2"; shift 2 ;;
        --ai-difficulty) AI_DIFFICULTY="$2"; shift 2 ;;
        --auto-load-map) AUTO_LOAD_MAP="$2"; shift 2 ;;
        --movie-mode) MOVIE_MODE="$2"; shift 2 ;;
        --movie-file) MOVIE_FILE="$2"; shift 2 ;;
        --hotkeys-file) HOTKEYS_FILE="$2"; shift 2 ;;
        --hotkey-preset) HOTKEY_PRESET="$2"; shift 2 ;;
        --max-heap-mb) MAX_HEAP_MB="$2"; shift 2 ;;
        -h|--help) usage; exit 0 ;;
        *) echo "[RW-TAS] Unknown option: $1" >&2; usage >&2; exit 2 ;;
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
        echo "[RW-TAS] ERROR: Could not auto-detect Steam Rusted Warfare install. Pass --steam-rw-dir <path>." >&2
        exit 1
    fi
fi

if [[ ! -f "${STEAM_RW_DIR}/game-lib.jar" || ! -d "${STEAM_RW_DIR}/libs" ]]; then
    echo "[RW-TAS] ERROR: Invalid Rusted Warfare directory: ${STEAM_RW_DIR}" >&2
    exit 1
fi

AGENT_JAR=""
for cand in "${REPO_ROOT}/rw-tas-agent.jar" "${REPO_ROOT}/agent/rw-tas-agent.jar" "${REPO_ROOT}/agent/build/libs/rw-tas-agent.jar"; do
    if [[ -f "${cand}" ]]; then
        AGENT_JAR="${cand}"
        break
    fi
done
if [[ -z "${AGENT_JAR}" ]]; then
    echo "[RW-TAS] ERROR: rw-tas-agent.jar not found. Build it with './gradlew :agent:shadowJar'." >&2
    exit 1
fi

JAVA_BIN=""
for cand in "${STEAM_RW_DIR}/jvm-linux/bin/java" "${STEAM_RW_DIR}/jre/bin/java" "${STEAM_RW_DIR}/jvm64/bin/java" "${STEAM_RW_DIR}/jre64/bin/java" "${STEAM_RW_DIR}/jvm/bin/java"; do
    if [[ -x "${cand}" ]]; then
        JAVA_BIN="${cand}"
        break
    fi
done
if [[ -z "${JAVA_BIN}" ]]; then
    JAVA_BIN="$(command -v java || true)"
fi
if [[ -z "${JAVA_BIN}" ]]; then
    echo "[RW-TAS] ERROR: No bundled or system 'java' binary found." >&2
    exit 1
fi

mkdir -p "${REPO_ROOT}/logs" "${REPO_ROOT}/runs"
LOG_FILE="${REPO_ROOT}/logs/rw-tas.log"

JVM_ARGS=(
    "-Xmx${MAX_HEAP_MB}M"
    "-XX:+DisableExplicitGC"
    "-Dfile.encoding=UTF-8"
    "-Djava.library.path=.:libs"
    "-javaagent:${AGENT_JAR}"
    "-Drwtas.logFile=${LOG_FILE}"
    "-Drwtas.runsDir=${REPO_ROOT}/runs"
    "-Drwtas.ipcPort=${IPC_PORT}"
)

[[ "${START_PAUSED}" -eq 1 ]] && JVM_ARGS+=("-Drwtas.startPaused=true")
[[ "${AUTO_DISMISS_BRIEFING}" -eq 1 ]] && JVM_ARGS+=("-Drwtas.autoDismissBriefing=true")
[[ "${SUPPRESS_SETTINGS_SAVE}" -eq 1 ]] && JVM_ARGS+=("-Drwtas.suppressSettingsSave=true")
[[ "${FORCE_WINDOWED}" -eq 1 ]] && JVM_ARGS+=("-Drwtas.forceWindowed=true")
[[ -n "${FIXED_SEED}" ]] && JVM_ARGS+=("-Drwtas.fixedSeed=${FIXED_SEED}")
[[ -n "${AI_DIFFICULTY}" ]] && JVM_ARGS+=("-Drwtas.aiDifficulty=${AI_DIFFICULTY}")
[[ -n "${AUTO_LOAD_MAP}" ]] && JVM_ARGS+=("-Drwtas.autoLoadMap=${AUTO_LOAD_MAP}")
[[ -n "${MOVIE_MODE}" ]] && JVM_ARGS+=("-Drwtas.movieMode=${MOVIE_MODE}")
[[ -n "${MOVIE_FILE}" ]] && JVM_ARGS+=("-Drwtas.movieFile=${MOVIE_FILE}")
if [[ -n "${HOTKEYS_FILE}" ]]; then
    JVM_ARGS+=("-Drwtas.hotkeysFile=${HOTKEYS_FILE}")
elif [[ -f "${REPO_ROOT}/rwtas-hotkeys.properties" ]]; then
    JVM_ARGS+=("-Drwtas.hotkeysFile=${REPO_ROOT}/rwtas-hotkeys.properties")
fi
[[ -n "${HOTKEY_PRESET}" ]] && JVM_ARGS+=("-Drwtas.hotkeyPreset=${HOTKEY_PRESET}")

GAME_ARGS=(
    "-cp" "game-lib.jar:libs/*"
    "com.corrodinggames.rts.java.Main"
    "-width" "${WIDTH}"
    "-height" "${HEIGHT}"
)
[[ "${NO_SOUND}" -eq 1 ]] && GAME_ARGS+=("-nosound" "-nomusic")

echo "[RW-TAS] Launching Rusted Warfare (Linux/Steam Deck) with -javaagent..."
echo "[RW-TAS] Java      : ${JAVA_BIN}"
echo "[RW-TAS] Agent JAR : ${AGENT_JAR}"
echo "[RW-TAS] Log file  : ${LOG_FILE}"

cd "${STEAM_RW_DIR}"
export LD_LIBRARY_PATH=".:libs:${STEAM_RW_DIR}${LD_LIBRARY_PATH:+:${LD_LIBRARY_PATH}}"
exec "${JAVA_BIN}" "${JVM_ARGS[@]}" "${GAME_ARGS[@]}"
