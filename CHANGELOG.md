# Changelog

All notable changes to **RW-TAS** are documented in this file.
`Copyright (C) 2026 RW-TAS Contributors` — Licensed under **GPL-3.0**.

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
