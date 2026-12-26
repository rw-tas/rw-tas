# RW-TAS — Rusted Warfare 1.15 Command-Level TAS Tool

> **Important Notice & Developer Respect Policy (Corroding Games)**
>
> **RW-TAS** is an unofficial, clean-room, **strictly singleplayer-only** fan project (`Copyright (C) 2026 RW-TAS Contributors`, licensed under **GPL-3.0**). It is **not** affiliated with, endorsed by, or sponsored by Corroding Games.
> - **Prompt Compliance Commitment:** **If Corroding Games has any concerns or requests modifications or removal of this project, we will comply promptly and respectfully.**
> - **Developer Contact (Private & Direct):** Corroding Games staff can reach the maintainers privately at **`rwtas.project@proton.me`** or via **GitHub Private Reporting (Security Advisories)** on this repository. After verifying official Corroding Games identity, we will address any technical concern or take the repository private and remove releases promptly upon request.
> - **Strictly Singleplayer-Only & Anti-Abuse:** All TAS hooks, hotkeys, savestates, Memory Watch / IPC telemetry, and command injection are hard-disabled whenever multiplayer or a network lobby is active. RW-TAS includes **zero** credit, unit stat, HP, or fog-of-war cheats. Every exported `.replay` plays back cleanly in **100% unmodified vanilla Steam Rusted Warfare**.
> - **Zero Game Assets or Patching:** This repository ships **zero** game code, decompiled source, or game assets, never modifies any file inside your Steam installation, and requires your own legitimate local Steam copy of Rusted Warfare v1.15.
> - **Community Etiquette:** Please respect the official Rusted Warfare Discord rules — **do not promote, post, or request support for RW-TAS on the official Rusted Warfare Discord server**.

---

A standalone JVM `-javaagent` Tool-Assisted Speedrun (TAS) framework and external Python TAStudio Companion for **Steam Rusted Warfare v1.15 (Windows PC & Linux / Steam Deck)** — engineered for deterministic tick-exact stepping, in-RAM savestates & Greenzone rerecording, editable `.rwtas` movies, tactical minimap & HUD waypoint overlays, parallel multi-worker micro/macro optimization, and **100% unmodified vanilla `.replay` verification** without touching a single file on disk in your Steam folder.

---

## Quick Start (Windows & Linux / Steam Deck)

### Option A: Windows Portable Release (Recommended — No Python or Java Install Required)
1. Download **`RW-TAS-v1.3.2-Windows-Portable.zip`** from the GitHub Releases page and extract it anywhere **outside** your Steam Rusted Warfare folder (for example, `C:\Games\RW-TAS\`).
2. Double-click **`Launch-RW-TAS.bat`** to open **RW-TAS Studio**.
3. Click **`Launch RW`** in the top-left corner:
   - RW-TAS automatically detects your Steam Rusted Warfare v1.15 folder across primary and secondary Steam libraries (or opens **Setup...** so you can browse to the folder containing `game-lib.jar` once).
   - Rusted Warfare launches cleanly in memory with the `-javaagent` attached and TAStudio connects automatically over loopback (`127.0.0.1:43980`).
4. Start any **Campaign**, **Skirmish**, or **Survival** singleplayer mission!

### Option B: Linux / Steam Deck Release (`.tar.gz`)
1. Download **`RW-TAS-v1.3.2-Linux.tar.gz`** from the GitHub Releases page and extract it anywhere **outside** your Steam Rusted Warfare folder:
   ```bash
   tar xzf RW-TAS-v1.3.2-Linux.tar.gz
   cd RW-TAS-v1.3.2-Linux
   ./Launch-RW-TAS.sh
   ```
   *(Requires Python `3.10+` with Tkinter; on minimal Debian/Ubuntu/WSL2 installs run `sudo apt install -y python3-tk x11-xserver-utils` once.)*
2. Click **`Launch RW`** — RW-TAS auto-detects native Steam / Flatpak / Steam Deck libraries and runs RW's bundled `jvm-linux/bin/java` with `LD_LIBRARY_PATH` configured automatically.

### Option C: Lite Release (Windows/Cross-Platform With System Python 3.10+ & Tkinter)
1. Download **`RW-TAS-v1.3.2-Lite.zip`** (< 1 MB) and extract it outside your Steam folder.
2. Double-click **`Launch-RW-TAS-Lite.bat`** (Windows) or run **`./Launch-RW-TAS.sh`** (Linux) and click **`Launch RW`**.

### Option D: Build & Run From Source
Requirements:
- **Steam Rusted Warfare v1.15** (Windows PC or Linux / Steam Deck, accessed strictly read-only)
- **JDK 17** (`JAVA_HOME`) for building with Gradle (`--release 8` bytecode supports both RW's bundled 64-bit Java 13 and 32-bit Java 8 JVMs)
- **Python 3.10+** with Tkinter (zero third-party runtime pip dependencies)

```powershell
# 1) Build shaded Java agent JAR (agent/build/libs/rw-tas-agent.jar) & run offline tests:
$env:JAVA_HOME = "C:\Program Files\Java\jdk-17"
.\gradlew.bat build jacocoTestReport spotlessCheck --console=plain

# 2) Open TAStudio Companion (and click 'Launch RW' inside the GUI):
.\scripts\launch-tastudio.ps1

# Or launch Rusted Warfare directly from PowerShell:
.\scripts\launch-tas.ps1 -Arch 64 -StartPaused
```

---

## Key Features

- **Deterministic Fixed-Step Tick Engine:** Locks singleplayer simulation to exact lockstep timing (`dt = 1.0`, 60 ticks/sec, `+16 ms` IGT/tick) with Pause/Resume, `+1`/`+10`/`+60` tick advance, `0.1x`–`10x` speed scaling, and uncapped Turbo — while keeping camera panning, unit selection, and command staging at 60+ FPS while paused.
- **Cross-Architecture Bit-Exact Determinism:** Verified bit-for-bit identical across **both** Steam RW's bundled **64-bit (`jvm64`, Java 13)** and **32-bit (`jvm`, Java 8)** JVMs (`strictfp` isolated AI PRNG, synchronous lockstep pathfinding, deterministic AI `UnitMix` shuffling, and complete non-serialized sidecar capture).
- **In-RAM Savestates & Rolling Greenzone:** 6 manual slots (`Shift+F1`–`F6` / `F1`–`F6`), automatic Tick-0 Anchor (`Shift+Backspace`), and rolling Greenzone snapshots (`Backspace`) with exact-tick seeking and automatic Greenzone invalidation + `Auto-Resync` on timeline edits.
- **Editable `.rwtas` Command Movies, Cross-Seed Undo & Symbolic Linter:** Pure command-level JSONL format with `RECORD`, `PLAYBACK`, and `READ_WRITE` modes, rerecord counter, symbolic unit tagging (`builder#1`, `heavyTank#2`, ...), 100-entry Timeline Undo/Redo (`Ctrl+Z` / `Ctrl+Y`, including cross-seed header & checkpoint restoration), seamless Online → Disconnect → Offline editing continuity, persistent **Named Branches** (with cross-map filter & static side-by-side **Branch Diff Viewer**), and **Lint & Remap** cascading unit-shift repair + SHA-256 verification checkpoints.
- **Configurable Hotkeys & Persistent TAStudio Preferences:** Externalized LWJGL hotkey presets (`US`, `QWERTZ`, `AZERTY`, `NORDIC`, `LAPTOP`, `NUMPAD`) plus per-action overrides (`rwtas-hotkeys.properties`) and saved TAStudio window layout, paths, and recent movies (`rwtas-preferences.json`) — all configurable live via **Prefs / Keys...**.
- **Interactive 2D Tactical Minimap, Hidden RW Engine Intel, Unit Trails & In-Game HUD Overlays:** Level-cached zoomable/pannable TAStudio **Tactical Minimap** displaying terrain passability, **Mass Resource Pools**, **AI Attack Targets**, **Selected Unit A\* Paths**, live units, toggleable **Attack Range & Sight Range rings** (`Selected Units` / `Enemy Threats` / `All Combat`), **Unit Trajectory Polylines & Combat/Kill Hotspots** (`memory.trails`, automatically pruned on savestate/Greenzone rewind), camera viewport box, draggable `.rwtas` waypoints (with Undo & Auto-Resync), and `Shift+Click` `(x, y)` insertion into the Script IDE — paired with read-only **AI Brain**, **Factory Queues**, and **Triggers** inspection in **Live Memory Watch** (`memory.ai`, `memory.projectiles`, `memory.triggers`, `memory.actions`, `memory.units(includeDetails=true)`, `memory.map(includeIntel=true)`, all multiplayer-locked) and an optional read-only in-game Slick2D **HUD Waypoint, Tactical Ring & A\* Path Overlay** (`Insert` / `Shift+F7` / **Prefs / Keys...**) where in-game enemy rings and A\* paths strictly respect Fog of War.
- **100% Unmodified Vanilla `.replay` Exporter & Importer:** Press `F12` (or click **Export .replay**) to compile any `.rwtas` movie into a standards-compliant RW v1.15 `.replay` file that plays back to Victory with zero desyncs on an **unmodified vanilla Steam client** (no `-javaagent`), or click **Import .replay...** (or run `scripts/import-replay.ps1` / `.sh`) to convert any existing vanilla `.replay` into an editable `.rwtas` movie with optional post-import **Lint & Remap**.
- **Closed-Loop Reactive Scripting Compiler, Multi-Command & Parallel Optimizer:** Pure-stdlib parameter sweep & policy search harness (`coordinate_descent`, `grid`, `random`, `evolutionary`, dynamic **Until Victory / Auto-Cutoff** pruning, `def run(params, ctx):` + `def prune_if(m):` closed-loop policies) supporting multi-command joint tuning (`-CmdIndices`) and multi-worker parallel evaluation pools (`-Workers N` silent `320x240` instances), paired with a dark-themed Python IDE featuring live-stepping reactive script compilation into deterministic `.rwtas` (`ctx.step`, `ctx.wait_for_credits`, `ctx.wait_for_spawn`, per-tick cached engine intel, full RW command verbs), autocomplete, calltips, static AST safety validation (blocking `str.format`/`str.format_map` + injecting deterministic seeded `random`), and a `sys.settrace` runtime step/timeout loop guard (see [docs/OPTIMIZER.md](docs/OPTIMIZER.md)).
- **Parallel Seed Hunter (Deterministic AI & RNG Manipulation):** Sweep candidate `initialSeed` values (`start..end`, lists, or `random:N`) across `1..8` parallel silent workers in the TAStudio **Seed Hunter** tab or via `scripts/hunt-seeds.ps1` / `./scripts/hunt-seeds.sh` with built-in objectives (`victory_igt`, `combat_advantage`, `economy`, `ai_weakness`), live ranked table, JSON report export, cross-seed Undo-wired **Apply Seed to Timeline**, and **Save Seed as Branch**.
- **Live Desync Bisector & Linux / Steam Deck Support:** Automated binary-search desync bisector (`scripts/verify-desync.ps1` / `scripts/verify-desync.sh`) pinpointing the exact diverging tick with sidecar & plain-text `GameSaver` diffs, plus native POSIX `.sh` wrappers and Linux/Steam Deck Steam library detection.
- **Clean-Room Architecture & Safety Overview:** See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for the full system diagram, cross-architecture determinism guarantees, main-thread IPC concurrency model, and two-layer script sandbox specification.

---

## In-Game Hotkeys

| Key | Action |
| :--- | :--- |
| `F8` or `Pause/Break` | Toggle TAS Pause / Resume (or cancel active Seek) |
| `.` (Period) | Step `+1` simulation tick |
| `,` (Comma) | Step `+10` simulation ticks |
| `/` (Slash) | Step `+60` simulation ticks |
| `[` / `]` | Decrease / Increase speed (`0.1x`–`10x`) |
| `\` (Backslash) | Toggle uncapped Turbo |
| `Shift+F1`–`Shift+F6` | Save in-RAM savestate to Slot 1–6 |
| `F1`–`F6` | Load in-RAM savestate from Slot 1–6 |
| `Backspace` | Rewind to previous Greenzone snapshot |
| `Shift+Backspace` | Rewind immediately to Tick-0 Anchor (instant replay from start) |
| `F10` | Toggle movie `PLAYBACK` (read-only) / `READ_WRITE` (branch on reload) |
| `Shift+F10` | Start new `.rwtas` recording / Stop & Save active recording |
| `F11` | Save active `.rwtas` movie to disk |
| `Shift+F11` | Reload `.rwtas` movie from disk (enters `PLAYBACK`; restores header seed at T0) |
| `Delete` | Clear staged player commands (preserves pending AI commands) |
| `F12` | Export active `.rwtas` from Tick-0 Anchor to `.replay` (or finish active `.replay` export) |
| `Shift+F12` | Start live `.replay` recording / Cancel active `.replay` export |
| `F7` | Cycle HUD mode (compact / expanded / hidden); `Shift+F7` toggles HUD Waypoint Overlay |
| `Insert` | Toggle read-only in-game HUD Waypoint & Prediction Overlay |
| `F9` | Capture & log SHA-256 full state hash |

> **Configurable Layouts:** Click **`Prefs / Keys...`** in TAStudio (or pass `-HotkeyPreset QWERTZ|AZERTY|NORDIC|LAPTOP|NUMPAD` / `-HotkeysFile <path>`) to switch keyboard presets or rebind any key live without restarting Rusted Warfare.
>
> **Tip (Same-Session Replay):** After recording a run, press `F11` (optional save) -> `F10` (switch to `PLAYBACK`) -> **`Shift+Backspace`** to rewind cleanly to Tick 0 and watch it play back immediately with zero desync.

---

## CLI Workflows (PowerShell)

```powershell
# Launch RW-TAS directly and start recording a .rwtas movie:
.\scripts\launch-tas.ps1 -Arch 64 -StartPaused -MovieMode record -MovieFile runs\mission1.rwtas

# Play back a recorded .rwtas movie (RNG seed restored automatically from header):
.\scripts\launch-tas.ps1 -Arch 64 -MovieMode playback -MovieFile runs\mission1.rwtas

# Export a .rwtas movie directly to a vanilla .replay:
.\scripts\launch-tas.ps1 -Arch 64 -AutoLoadMap "maps/normal/l010;[demo]mission_1__-__Dividing_River.tmx" -AutoDismissBriefing -MovieMode playback -MovieFile runs\mission1.rwtas -ExportReplay runs\mission1.replay

# Import a vanilla .replay into an editable .rwtas movie (connects to running RW-TAS or uses -Spawn):
.\scripts\import-replay.ps1 -Replay runs\my_run.replay -Output runs\my_run.rwtas -Spawn

# Run the automated CLI optimizer (multi-command + 2 parallel silent workers — see docs/OPTIMIZER.md):
.\scripts\run-optimizer.ps1 -AutoCutoff -Objective victory_igt -CmdIndices "10,12" -Workers 2 -BaselineTick 600 -DtRange 10 -DtStep 2 -MaxTrials 25 -ApplyBest

# Run the Parallel Seed Hunter across 2 silent workers (sweeping initialSeed 1000..1030):
.\scripts\hunt-seeds.ps1 -Seeds "1000..1030" -EvalTick 1800 -Objective ai_weakness -Workers 2 -Report logs\seeds.json

# Run the live Desync Bisector (auto-spawns silent worker(s); supports savestate, cross 64-vs-32, and checkpoints):
.\scripts\verify-desync.ps1 -Mode savestate -Spawn -SaveTick 300 -TargetTick 600
.\scripts\verify-desync.ps1 -Mode cross -Spawn -ArchA 64 -ArchB 32 -TargetTick 600
```
*(Pass `-Arch 32` to use RW's bundled 32-bit JVM; `-SteamRwDir` overrides the default Steam path; `-MaxHeapMb` overrides the default heap size. On **Linux / Steam Deck**, use the equivalent POSIX wrappers `./scripts/launch-tastudio.sh`, `./scripts/launch-tas.sh`, `./scripts/import-replay.sh`, `./scripts/run-optimizer.sh`, `./scripts/hunt-seeds.sh`, and `./scripts/verify-desync.sh` — they automatically resolve RW's bundled `jvm-linux/bin/java` and `LD_LIBRARY_PATH` while keeping the Steam folder read-only.)*

---

## Troubleshooting & FAQ

- **TAStudio says "Valid Steam Rusted Warfare directory not found":**
  Click **`Setup...`** in the top-left bar, click **`Browse...`**, and select your Steam `Rusted Warfare` folder (the folder containing `game-lib.jar` and `libs/`). Your path is saved locally in `rwtas-launcher.json`.
- **Red "COMPATIBILITY WARNING" banner appears at startup:**
  RW-TAS targets **Steam Rusted Warfare v1.15 (gameCode 176)**. If Steam updates Rusted Warfare to a newer version, RW-TAS detects the version or hook mismatch immediately and logs exact details to `logs/rw-tas.log` rather than silently misbehaving.
- **Red "MULTIPLAYER LOCK ACTIVE" banner appears:**
  This is intentional and cannot be bypassed. RW-TAS automatically disarms all hooks, hotkeys, savestates, Memory Watch telemetry, and command injection whenever multiplayer or a network lobby is open. Exit back to the main menu or a singleplayer match to resume TAS authoring.
- **Windows SmartScreen or antivirus warning on `.bat`:**
  The Portable ZIP bundles **unmodified, digitally signed official CPython** binaries (`pythonw.exe`) and plain readable `.py` source files (no PyInstaller packed `.exe` stub). You can inspect `Launch-RW-TAS.bat` and every `.py` file directly in any text editor and verify release checksums in `SHA256SUMS.txt`.
- **Linux / WSL2: `ArrayIndexOutOfBoundsException` in `LinuxDisplay.getAvailableDisplayModes` or missing `tkinter`:**
  Install `python3-tk` (for TAStudio) and `x11-xserver-utils` (provides `xrandr`, which Rusted Warfare's bundled LWJGL 2 queries on startup): `sudo apt install -y python3-tk x11-xserver-utils`.
- **Where are my `.rwtas` movies, `.replay` exports, and logs saved?**
  Inside the `runs/` and `logs/` folders next to `Launch-RW-TAS.bat` — **never** inside your Steam Rusted Warfare directory.
- **Reporting a bug or compatibility issue:**
  Click **`Export Diagnostics...`** (inside **Prefs / Keys...** or on the **Lint & Remap** tab) to generate a path-scrubbed `.zip` containing your runtime info, `HookHealth` status, and anonymized Java (`rw-tas.log`) + companion (`tastudio.log`) logs (zero Steam files, movies, or personal paths).

---

## Verification & Development Quality Gates

```powershell
# Java unit, isolation, multiplayer-lock, bytecode & static analysis gates:
$env:JAVA_HOME = "C:\Program Files\Java\jdk-17"
.\gradlew.bat build jacocoTestReport spotlessCheck --console=plain

# Python dev checks (install optional dev tools via requirements-dev.txt):
.venv\Scripts\pytest.exe --cov=companion --cov-report=term
.venv\Scripts\ruff.exe check companion
.venv\Scripts\mypy.exe
.venv\Scripts\vulture.exe companion --min-confidence 80 --exclude "companion/examples"

# PowerShell lint:
Invoke-ScriptAnalyzer -Path scripts -Recurse

# Full 6-stage cross-arch (64-bit & 32-bit) live determinism & unmodified vanilla .replay suite:
.\scripts\verify-all.ps1

# 5-map Full-Roster cross-arch determinism check (Air/Experimentals, Naval, Survival, Skirmish, 1,020+ units):
.\scripts\verify-roster.ps1

# Full 5-stage native Linux / WSL2 verification suite (required alongside Windows before every release):
./scripts/verify-linux.sh

# Build Portable Official CPython ZIP + Lite ZIP + SHA256SUMS.txt (Windows):
.\scripts\build-release.ps1 -Version 1.3.2

# Build Linux / Steam Deck tarball (Linux):
./scripts/build-linux-release.sh --version 1.3.2
```

---

## License

`Copyright (C) 2026 RW-TAS Contributors`

Licensed under the **GNU General Public License v3.0 (GPL-3.0)** — see [LICENSE](LICENSE) and [CHANGELOG.md](CHANGELOG.md).
The shaded JVM agent embeds [OW2 ASM](https://asm.ow2.io/) (BSD-3-Clause); the Portable Windows release bundles unmodified [CPython](https://www.python.org/) (PSF-2.0).
