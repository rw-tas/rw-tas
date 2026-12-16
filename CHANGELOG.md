# Changelog

All notable changes to **RW-TAS** are documented in this file.
`Copyright (C) 2026 RW-TAS Contributors` — Licensed under **GPL-3.0**.

---

## [1.1.1] — 2026-12-16

### In-Game HUD Bugfix
- **Fixed HUD Font Overflow on Victory & Escape Menu (`SlickGraphicsBridge`, `SlickHudOverlay`, `WaypointOverlayRenderer`):**
  - Root-caused and fixed a Slick2D font-leak issue where RW's Victory banner or Escape menu left a larger font bound on `Graphics`, causing top-left HUD text and waypoint countdown pills to render oversized and overflow their boxes.
  - `SlickGraphicsBridge.pushAndReset(...)` now saves RW's active `Font`, resets to Slick2D's fixed-size default font (`Graphics.DEFAULT_FONT`), and restores RW's font in `pop(...)`.
  - Added exact pixel-width and line-height measurement (`Font.getWidth` / `getLineHeight`) with ellipsis capping on long filenames and toasts so HUD panels, warning banners, and waypoint labels dynamically fit their content with zero overflow.

### TAStudio UI Polish & Community Diagnostics
- **Live Memory Watch `Hide Trees` Toggle (`mem_hide_trees`):**
  - Added a persistent **`Hide Trees`** checkbox (on by default, matching Tactical Minimap) to the **Live Memory Watch** tab and **Prefs / Keys...** dialog, using server-side `excludeTrees` filtering alongside client-side filtering.
  - Fixed `PreferencesDialog` saving so `window_maximized` and `minimap_hide_trees` are preserved cleanly.
- **Linux Timeline Scroll-Wheel Parity:**
  - Added Linux `<Button-4>` / `<Button-5>` (zoom) and `<Shift-Button-4>` / `<Shift-Button-5>` (pan) bindings on the Greenzone scrubber and Piano-Roll canvases.
- **One-Click Path-Scrubbed Diagnostic Bundle (`companion/diagnostics.py`):**
  - Added **Export Diagnostics...** in both **Prefs / Keys...** and the **Lint & Remap** tab, producing a self-contained `.zip` with `README.txt`, runtime & live `HookHealth` `environment.json`, tail-capped `logs/rw-tas.log`, and local preferences/hotkeys — automatically scrubbing personal user paths and Steam install paths, strictly refusing writes inside Steam, and bundling zero Steam files, `.rwtas` movies, `.replay` exports, or credentials.

---

## [1.1.0] — 2026-12-16

### Ergonomics & Tracked Edge Cases
- **Configurable In-Game Hotkeys (`HotkeyConfig`, `hotkeys.get` / `hotkeys.set`):**
  - Replaced hardcoded US-layout LWJGL scan codes with 6 built-in keyboard presets (`US`, `QWERTZ`, `AZERTY`, `NORDIC`, `LAPTOP`, `NUMPAD`), per-action overrides (`rwtas-hotkeys.properties`, refusing writes inside Steam), live editing via TAStudio **Prefs / Keys...**, and dynamic HUD hotkey legends.
- **Persistent TAStudio User Preferences (`companion/preferences.py`):**
  - Persists window geometry & maximized state (`window_maximized`), active tab, default movie/script directories, recent `.rwtas` files (**Recent** menu), minimap tree filter, toggle states, HUD overlay config, and hotkey preferences in `rwtas-preferences.json`.
  - Added **`Copy Cmd`** (`Ctrl+D`) in the Command Timeline toolbar to duplicate any selected command cleanly with its symbolic `unitTags` and flags preserved.
- **Tracked Edge-Case Fixes:**
  - **Cross-Seed Undo after Branch Load:** `UndoEntry` and `movie.replaceAll` now preserve and restore `initialSeed`, `aiDifficulty`, and `checkpoints` (properly invalidating Greenzone snapshots `> 0` when seed/difficulty change).
  - **Cascading Early-Production Unit ID Shift Repair:** Fixed same-type cascading Unit ID collision claiming in `MovieLinter` so multiple shifted units of identical type remap distinctly.
  - **Online → Disconnect → Offline Continuity:** Disconnecting from a live RW-TAS instance promotes the last-loaded online movie (commands, header, checkpoints) into offline editing mode seamlessly.
  - **Cross-Map Named Branches Visibility:** Named Branches tab now displays a `Map` filter combobox defaulting to `(All Maps)` whenever no map is active.

### Power Features & Linux / Steam Deck Support
- **Interactive 2D Tactical Minimap & Draggable Waypoint Editor (`memory.map`, `Tactical Minimap` tab):**
  - Zoomable/pannable Tkinter canvas rendering terrain passability (`LAND` / `WATER` / `HOVER` / impassable), live units (with **`Hide Trees`** on by default, plus **`Neutral`** and **`Player Only`** filters and server-side `excludeTrees`), camera viewport box, draggable `.rwtas` waypoint handles (wired to Undo & `Auto-Resync`), live unit-targeted command arrows, and `Shift+Click` `(x, y)` insertion directly into the Script IDE.
- **Multi-Command GUI & CLI Optimizer (`-CmdIndices`):**
  - Multi-row selection in the timeline feeds joint `c{i}_dt` / `c{i}_dx` / `c{i}_dy` parameter spaces directly into the Optimizer tab and CLI (auto-switching `grid` -> `coordinate_descent` to avoid combinatorial blowup and skipping dead XY dimensions on non-XY actions).
- **Parallel Multi-Worker Optimization Pool (`companion/parallel_optimizer.py`, `-Workers N`):**
  - Spawns `N` silent `320x240 -NoSound` windowed RW instances (`-Drwtas.forceWindowed=true` keeps workers small even when RW is configured fullscreen) on isolated loopback ports to evaluate `grid`, `random`, `coordinate_descent`, and `evolutionary` batches concurrently with thread-safe shared `Auto-Cutoff` victory tick propagation.
- **Read-Only In-Game HUD Waypoint & Prediction Overlay (`WaypointOverlayRenderer`, `overlay.getConfig` / `overlay.setConfig`):**
  - Slick2D world-to-screen overlay (`Insert` / `Shift+F7` / TAStudio top-bar toggle) drawing upcoming `.rwtas` move/attack/build/rally paths, staged paused player orders, and `+Nt` countdown labels without ever mutating simulation state.
- **Automated Live Desync Bisector (`companion/desync_bisector.py`, `scripts/verify-desync.ps1` / `.sh`):**
  - Binary-searches over ticks in `savestate`, `cross` (e.g. 64-bit vs 32-bit), or `checkpoints` modes using `StateHasher` SHA-256 hashes, then reports field-level `SavestateSidecar` diffs (`hash.capture(includeSidecar=True)`) and unified plain-text `GameSaver` diffs at the exact first diverging tick.
- **Linux / Steam Deck Support & Native Tarball Release (Verified Live on Ubuntu Linux / WSLg):**
  - Added cross-platform Steam Linux / Flatpak / Steam Deck SD card auto-detection, bundled `jvm-linux/bin/java` (and fallback JRE/PATH) lookup, POSIX `:` classpath, `.:libs` native library path, and `LD_LIBRARY_PATH` environment wiring (`build_launch_env`) in `companion/launcher.py`, Linux `<Button-4>`/`<Button-5>` minimap wheel zoom, LF-normalized `.sh` wrappers (`launch-tas.sh`, `launch-tastudio.sh`, `run-optimizer.sh`, `verify-desync.sh`), and a ready-to-run `RW-TAS-v1.1.0-Linux.tar.gz` release archive.

---

## [1.0.0] — 2026-12-11

Initial public release of **RW-TAS**, a clean-room, singleplayer-only Command-Level Tool-Assisted Speedrun (TAS) framework and external Python TAStudio Companion for **Steam Rusted Warfare v1.15 (Windows PC)**.

### Highlights & Core Capabilities
- **Zero-Patch JVM Agent (`rw-tas-agent.jar`):**
  - Attaches at launch via `-javaagent` using relocated ASM (`rwtas.shaded.asm.*`); never modifies any file inside the Steam Rusted Warfare directory.
  - Compiles to Java 8 (`--release 8`) bytecode so one shaded JAR runs bit-exact across both **64-bit (`jvm64`, Java 13)** and **32-bit (`jvm`, Java 8)** bundled Steam JVMs.
- **Deterministic Simulation Clock & AI Isolation:**
  - Fixed-step singleplayer tick gate (`dt = 1.0`, 60 ticks/sec, `+16 ms` IGT/tick) with Pause/Resume, `+1` / `+10` / `+60` tick stepping, `0.1x`–`10x` speed control, and uncapped Turbo while keeping 60+ FPS camera movement, selection, and order staging while paused.
  - Isolated `strictfp` AI PRNG (`TasRng`), deterministic AI `UnitMix` shuffling, synchronous lockstep pathfinding, stale menu-map team slot cleanup, and cosmetic projectile particle timer canonicalization.
- **In-RAM Savestates & Rolling Greenzone:**
  - 6 instant manual slots (`Shift+F1`–`F6` / `F1`–`F6`), automatic Tick-0 Anchor (`Shift+Backspace`), and rolling Greenzone cache (`Backspace`) with architecture-aware memory limits (`128 MB` / 2,000 slots on 64-bit; `16 MB` / 256 slots on 32-bit).
  - Pure-data TAS sidecar preserving non-serialized engine state (AI zones/groups/timers, team double credits & cached unit caps, in-flight path requests, `fastLiveUnitList` & 32x32 spatial-hash bucket ordering, fog shroud timers, hover/air bobbing phases, ballistic projectile velocity, and pending AI commands).
- **Command-Level `.rwtas` Movies & Symbolic Linter:**
  - Editable JSONL `.rwtas` format (`RECORD`, `PLAYBACK`, `READ_WRITE`) with bit-exact IEEE-754 float round-trips, rerecord tracking, symbolic unit tagging (`builder#1`, `heavyTank#2`, ...), dry-run replay verification, SHA-256 checkpoints, and one-click Unit ID shift remapping.
- **100% Unmodified Vanilla `.replay` Exporter:**
  - Exports `.rwtas` runs directly into standards-compliant RW v1.15 binary `.replay` files (`F12` / TAStudio `Export .replay`), including Campaign tick-0 trigger parity and aligned `"cs"` checksums — verified with zero desyncs on unmodified Steam Rusted Warfare (no `-javaagent`).
- **TAStudio Companion UI, Automated Optimizer & Sandboxed Script IDE:**
  - Zero-dependency Python/Tkinter desktop companion communicating over loopback-only (`127.0.0.1`) RFC 6455 WebSocket JSON-RPC 2.0.
  - **One-Click Launcher & Steam Library Auto-Detect:** Detects Steam Rusted Warfare across primary and secondary Steam libraries (`HKCU\Software\Valve\Steam` + `libraryfolders.vdf`), with manual folder picker fallback and auto-connect polling.
  - Interactive zoomable/pannable Greenzone scrubber & Piano-Roll timeline, exact-tick seeking, automatic Greenzone invalidation & `Auto-Resync`, 100-entry Timeline Undo/Redo (`Ctrl+Z` / `Ctrl+Y`), persistent Named Branches, static side-by-side Branch Diff Viewer, and Live Memory Watch.
  - Built-in micro/macro Optimizer (`coordinate_descent`, `grid`, `random`, `evolutionary`, dynamic **Until Victory / Auto-Cutoff** branch-and-bound pruning) and AST + `sys.settrace` loop/timeout-guarded Python Scripting IDE.
- **Developer-Respect & Anti-Abuse Safeguards:**
  - **Hard Singleplayer-Only Lock:** Strictly disables all TAS hooks, hotkeys, savestates, command injection, Memory Watch, and mutating/telemetry IPC endpoints whenever any multiplayer match, multiplayer lobby, host server, or peer connection is active (verified by automated tests).
  - **RW Version & Hook-Health Fail-Fast Guard:** Validates RW version (`1.15`), game code (`176`), reflection bindings, and ASM hook-site counts at startup, surfacing clear warnings in `rw-tas.log`, in-game HUD, and TAStudio if launched against an incompatible RW version.
  - **Portable Official CPython Distribution:** Ships as a self-contained `RW-TAS-v1.0.0-Windows-Portable.zip` (unmodified official CPython + Tkinter, no PyInstaller stub, zero user installs) alongside a compact `RW-TAS-v1.0.0-Lite.zip` for system Python `3.10+` users.
