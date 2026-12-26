# Changelog

All notable changes to **RW-TAS** are documented in this file.
`Copyright (C) 2026 RW-TAS Contributors` — Licensed under **GPL-3.0**.

---

## [1.3.2] — 2026-12-26

### IPC Safety, Non-Blocking I/O & Telemetry Diet
- **Non-Blocking Outbound WebSocket I/O (`TasIpcServer`):** Moved `MinimalJson.stringify` and socket writes off Slick2D's main simulation thread into a bounded per-client outbound queue (`64` messages) with a dedicated writer thread (`rw-tas-ipc-writer-*`) and latest-wins stale `telemetry` coalescing so a slow or stalled client can never freeze Rusted Warfare.
- **Greenzone & Movie Payload Diet (`GreenzoneBuffer`, `TasMovie`, `StateSnapshotBuilder`, `companion/rwtas_client.py`):** Added monotonic `greenzone.version` (`knownGreenzoneVersion` / `includeGreenzoneTicks` gating in `state.get` and per-client tracking in `telemetry` broadcasts) to avoid re-serializing up to 2,000 Greenzone ticks on every poll, plus monotonic `movie.revision` so TAStudio detects in-place same-length command edits immediately.
- **RPC Cancellation, Timeouts & Strict Origin Validation (`TasIpcServer`, `WebSocketCodec`):** Added atomic `PendingRpc` cancellation so timed-out or disconnected RPCs never mutate engine state later, aligned per-method server/client timeouts (`30 s` for `replay.import` and `hash.capture`; `5 s` default), enforced a `5 s` handshake `SO_TIMEOUT`, eliminated the accept-loop `MAX_CLIENTS` TOCTOU race, and tightened `WebSocketCodec.isAllowedLocalOrigin` to parse exact scheme + host + optional `:port` while rejecting literal `"null"`, `file://`, userinfo, and suffix-spoofed origins (e.g. `http://localhost.evil.com`).
- **Decomposed IPC Dispatcher (`rwtas.ipc`):** Split monolithic `TasIpcDispatcher` into focused package-private handlers (`ControlIpcHandler`, `MovieIpcHandler`, `MemoryIpcHandler`, `SavestateReplayIpcHandler`, `StateSnapshotBuilder`).

### Hardened Singleplayer-Only Lock & Defense-in-Depth Audit
- **Expanded RW 1.15 Network-State Audit & `SingleplayerSessionGuard` (`EngineBridge`, `SingleplayerSessionGuard`, `TasRuntime`):** Expanded fail-closed network-state detection across LAN, Steam relay, dedicated server, lobby, spectator, and mid-game-join flags (keeping offline Campaign, Survival, and Skirmish unaffected), introduced package-private `SingleplayerSessionGuard` tokens issued exclusively by `EngineBridge.verifySingleplayerSession` and required by `TelemetryBridge`, `IntelTelemetryBridge`, `CommandBridge`, `SidecarBridge`, `WaypointOverlayRenderer`, and `SlickHudOverlay`, and added automated invariant tests (`MappingIsolationTest`, `MultiplayerLockAndHealthTest`, `BytecodeTransformVerificationTest`) confirming RW-TAS never binds multiplayer outgoing command queues or packet-send APIs and immediately clears `UnitTrailBuffer` and companion cached intel/unit state on multiplayer lockout.

### Per-Tick Performance, Determinism Edge Cases & Scripting Sandbox
- **Per-Tick Hot-Path Optimization (`MovieManager`, `EngineHooks`, `EngineBridge`, `SavestateManager`, `TasRuntime`, `companion/optimizer.py`, `companion/seed_hunter.py`):** Gated `MovieManager.onAfterSimTick`'s full `listLiveUnits()` scan to recording or live unit-count changes (backed by O(1) `EngineBridge.getLiveUnitCount`), added `control.setTrialMode` (multiplayer-locked `-32010`) to suppress throwaway auto-Greenzone snapshots and `UnitTrailBuffer` capture during single-worker (`Workers=1`) Optimizer and Seed Hunter sweeps with `try/finally` restoration, cached per-frame singleplayer session checks once per Slick2D frame, and migrated hot `simTick`/`getTick` reflection calls to `MethodHandle`.
- **Custom-Unit `strictfp`, Sidecar-Bound State Hashes & Tag-Free Diffing (`TasClassTransformer`, `StateHasher`, `SavestateSidecar`, `TasMovie`):** Extended `ACC_STRICT` (`strictfp`) bytecode instrumentation to custom-unit logic classes for 32-bit x87 vs. 64-bit SSE2 parity on modded/custom-unit maps, mixed a deterministic SHA-256 digest of `SavestateSidecar` directly into `StateHasher.combinedSha256` so sidecar desyncs surface on the exact diverging tick, and updated `TasMovie.findEarliestDiffTick` (`TasCommand.equalsGameplay`) to ignore display-only `unitTags` so cosmetic tag edits never invalidate Greenzone snapshots.
- **Safe Helper Classes & `@dataclass` in Script Sandbox (`companion/scripting.py`):** Selectively allowed pure helper classes and `@dataclass` (with `__init__` only) inside sandboxed scripts for clean multi-phase reactive campaign policies, while statically and at runtime blocking metaclasses, non-sandbox bases, dangerous dunder attributes/methods, and pattern-matching escapes.

### Architecture, Companion Stability & Diagnostics
- **Fault-Isolated `RwHandles` & Modular `MovieLinter` (`rwtas.bridge`, `rwtas.movie`):** Split `RwHandles` into 6 fault-isolated, field-type-checked subsystem registries (`CoreHandles`, `CommandHandles`, `SidecarHandles`, `TelemetryHandles`, `IntelHandles`, `ReplayHandles`) reporting degraded optional handles to `HookHealth` without disabling `EngineBridge`, and decomposed `MovieLinter` into `LintIntentAnalyzer`, `LintRemapResolver`, `LintUntaggedMatcher`, and `LintReportBuilder`.
- **Serialized Companion RPC Executor & Rotating Error Log (`companion/ui/host_protocol.py`, `companion/tastudio_app.py`, `companion/logging_setup.py`, `companion/diagnostics.py`):** Replaced unbounded daemon thread-per-RPC/poll spawning with a single `SerializedRpcExecutor` + in-flight poll guards + explicit `TaStudioHostProtocol`, added a rotating Python companion error log (`logs/tastudio.log`, strictly refusing writes inside Steam), logged background UI/RPC exceptions instead of swallowing them, and bundled path-scrubbed `tastudio.log` inside **Export Diagnostics...**.

---

## [1.3.1] — 2026-12-26

### Bug Fixes & Reliability
- **Stale Symbolic `units` & `checkpoints` Isolation (`TasMovie`, `RwtasCodec`, `TasIpcDispatcher`, `companion/rwtas_client.py`, `companion/undo_history.py`, `companion/ui/timeline_mixin.py`, `companion/scripting.py`, `companion/ui/optimizer_mixin.py`):**
  - Added optional `clearUnits`, `units`, and `clearCheckpoints` parameters to `movie.replaceAll`.
  - Automatically prunes post-Tick-0 symbolic unit metadata (`firstSeenTick > 0`) and clears stale verification checkpoints whenever `initialSeed` or `aiDifficulty` changes (unless explicitly supplied), while preserving existing unit tags on same-seed edits so `movie.verify` still catches legitimate ID shifts.
  - Clears stale unit metadata & checkpoints on fresh reactive script compiles, and snapshots/restores `movie_units` across TAStudio Undo/Redo so cross-branch Undo never leaves mismatched tags behind.
- **Server-Side Non-Tick-0 Seed & `aiDifficulty` Re-Seeding (`TasIpcDispatcher`, `SavestateManager`):**
  - Changing `initialSeed` or `aiDifficulty` via `movie.replaceAll` while `tick > 0` now atomically restores the Tick-0 Anchor with `preserveMovie=true` (zero movie truncation, zero double `rerecordCount`), applies the new seed / AI difficulty / `TasRng`, re-captures the Tick-0 Anchor (keeping `greenzone.getExact(0)` in sync), truncates Greenzone `> 0`, and seeks back to the previous tick without a redundant reload when `autoResync=true`.
  - Fixes Seed Hunter **Apply Seed** (both `Auto-Resync` on and off), single-worker Seed Hunter cleanup restore, and cross-seed Undo/Redo uniformly.
- **Thread-Safe Sandboxed Script `print()` (`companion/scripting.py`):**
  - Removed all 4 process-global `contextlib.redirect_stdout` / `redirect_stderr` blocks across `run_script_source`, `run_reactive_compile_source`, and `run_optimizer_script_source`, replacing them with per-execution sandbox `print()` callables (lock-protected for parallel optimizer threads) so concurrent reactive compiles and parallel sweeps never race on `sys.stdout`/`sys.stderr` (and blocking custom `file=` arguments).
- **`aiDifficulty` Propagation Parity (`companion/optimizer.py`, `companion/ui/optimizer_mixin.py`, `companion/seed_hunter.py`):**
  - Forwarded `header["aiDifficulty"]` into `ParallelWorkerPool` across CLI Optimizer, GUI Optimizer tab, and CLI Seed Hunter (`--movie` fallback when `--ai-difficulty` is omitted).
- **Script IDE Completion Audit & Standalone Vanilla Replay Verifier (`companion/script_ide.py`, `scripts/verify-vanilla-replay.ps1`):**
  - Completed `UNIT_DICT_KEYS` autocomplete across all 33 `memory.units` base + `includeDetails=true` fields (adding `buildProgress`, `tag`, `shield`, `maxShield`, `energy`, `isTree`, `canAttack`, `attackRange`, `sightRange`, `fogVisible`, `isEnemy`, `cooldown`, `warmup`, `targetScanTimer`, `stuckTimer`).
  - Added standalone `-ReplayFile` (plus optional `-ExpectedEndTick`, `-ExpectedCommands`, `-ExpectObjectivePattern`) parameters to `scripts/verify-vanilla-replay.ps1` so any exported `.replay` can be verified directly in unmodified vanilla Steam RW.

---

## [1.3.0] — 2026-12-21

### Hidden RW Engine Intel (Strictly Read-Only & Multiplayer-Locked)
- **New Read-Only IPC Telemetry Namespaces (`IntelTelemetryBridge`, `TasIpcDispatcher`, `companion/rwtas_client.py`):**
  - `memory.ai`: exposes enemy & allied AI `AIBaseZone`s (position, radius, state, under-attack timer, build delay, target building & unaffordable price, builders/idle builders), `AIAttackGroup`s (staging/attacking state, member unit IDs, desired size, wait/stage timers, target unit/pos, movement type), and `AITransportGroup`s.
  - `memory.projectiles`: exposes active in-flight projectiles (3D world position/velocity, source/target unit IDs, direct/area damage, splash radius, homing flag, remaining life).
  - `memory.triggers`: exposes map triggers (id, name, type, team, activated/repeat flags, warmup/delay/timer ms, text) and Survival wave counters/timers using zero-mutation locale reading.
  - `memory.actions`: exposes the read-only live unit action catalog per unit type (action ID, title, description, credit cost, build speed, build time in ticks, queue flag, build unit type).
  - **Extended `memory.units` (`includeDetails=true`, opt-in so default polling stays lean):** adds altitude (`z`), facing angle, velocity (`vx`, `vy`), all turrets (`angle`, `reload`, `warmup`), factory production queue/active progress/rally point, active unit waypoint queue, and in-flight solved A\* path nodes with remaining lockstep delay.
  - **Extended `memory.map` (`includeIntel=true`, opt-in):** adds mass resource pool world/tile coordinates and player fog-of-war exploration/visibility summary (`exploredTiles`, `visibleTiles`, `exploredRatio`, `visibleRatio`).
  - All new `memory.*` RPCs execute strictly on the main Slick2D tick boundary, require an active singleplayer match (`-32001`), and reject multiplayer sessions with `-32010`.
- **TAStudio Intel Views, Level-Cached Minimap Layers & Fog-of-War-Safe HUD A\* Overlay:**
  - Added read-only **AI Brain**, **Factory Queues**, and **Triggers** sub-views in **Live Memory Watch** (with lean conditional polling plus preserved scroll position and selection across 350 ms updates).
  - Cached static `memory.map(includeIntel=true)` terrain/resource grids per level instead of re-polling terrain every 350 ms, and added toggleable **Resource Pools**, **AI Attack Targets**, and **Selected Unit A\* Paths** layers on the 2D **Tactical Minimap** (persisted in `rwtas-preferences.json`).
  - Added an optional read-only **A\* Paths (HUD, FoW-safe)** overlay toggle (`overlay.getConfig` / `overlay.setConfig` `astarPaths`, **Prefs / Keys...**, `WaypointOverlayRenderer`) that strictly enforces Fog of War on enemy paths and is hard-disabled in multiplayer.

### Closed-Loop Reactive Scripting Compiler & Policy Optimizer
- **Live-Stepping `TasScriptContext` & Deterministic `.rwtas` Compilation (`companion/scripting.py`):**
  - Added reactive simulation stepping and event waits (`ctx.step`, `ctx.advance_until`, `ctx.wait_for_credits`, `ctx.wait_for_spawn`), per-tick cached read-only intel getters (`ctx.teams`, `ctx.team_info`, `ctx.map`, `ctx.ai`, `ctx.projectiles`, `ctx.triggers`, `ctx.actions`, `ctx.movie_commands`, `ctx.units(..., include_details=...)`), and missing RW command verbs & flags (`guard`, `follow`, `load_into`, `load_up`, `attack_mode`, `cancel_action`, and `replace=True`).
  - Added `run_reactive_compile_source` to execute reactive scripts live against RW-TAS and compile emitted orders into a standard deterministic `.rwtas` timeline (100% vanilla `.replay` exportable and Undo-wired in TAStudio).
  - Hardened the two-layer sandbox: statically and at runtime blocks `str.format` / `str.format_map`, injects a deterministic seeded `random` instance/module proxy into scripts, and enforces configurable live-stepping tick/step/wall-clock limits with immediate **Stop** cancellation.
- **Closed-Loop Policy Optimizer (`run(params, ctx)` + `prune_if(m)`) & Parallel Script IDE:**
  - Extended `companion/scripting.py`, `companion/optimizer.py`, and `companion/parallel_optimizer.py` to support closed-loop `def run(params, ctx):` policies alongside open-loop `def build(params, ctx):`, optional early-abort `def prune_if(m) -> bool:` predicates, and parallel multi-worker script execution.
  - Upgraded the TAStudio **Python Scripting & Macros** IDE (`companion/script_ide.py`) with 4-mode auto-detection (`[Macro]`, `[Reactive Macro]`, `[Optimizer]`, `[Optimizer (Closed-Loop)]`), live **Compile Reactive -> .rwtas**, a **`Workers:`** selector (`1`–`8`), **Save Best as Branch**, updated autocomplete/calltips/templates, and persistent `last_script_dir`.

### Parallel Seed Hunter (Deterministic AI & RNG Manipulation)
- **Engine & CLI (`companion/seed_hunter.py`, `scripts/hunt-seeds.ps1`, `scripts/hunt-seeds.sh`):**
  - Holds a fixed `.rwtas` opening (or optional closed-loop reactive script) constant and sweeps candidate `initialSeed` values (`start..end`, explicit lists, or `random:N`) across `1..8` parallel silent workers via `ParallelWorkerPool`.
  - Built-in objectives (`victory_igt`, `combat_advantage`, `economy`, and `ai_weakness` powered by `memory.ai`) plus custom `score(m)` callables and JSON report export.
- **TAStudio Seed Hunter Tab (`companion/ui/seed_hunter_mixin.py`):**
  - Added the **Seed Hunter** tab with seed-spec input, objective/Auto-Cutoff/Max-Ticks/Timeout/Workers controls, live ranked results table (`Seed`, `Score`, `Outcome/Tick`, `Credits`, `Army P/E`, `AI Summary`), Start/Stop, JSON report export, cross-seed Undo-wired **Apply Seed to Timeline**, and **Save Seed as Branch**.

### Stage 0 Correctness & Worker Throughput Fixes
- **Exact-Tick Victory/Defeat Stop (`TickController`):** Checks `paused` after every tick inside Turbo/Play loops so `SeekController` (`stopOnOutcome=true`) and `ReplayExporter` (`autoFinish`) stop on the exact Victory/Defeat tick with zero overshoot.
- **Optimizer Telemetry & Guard Fixes (`companion/optimizer.py`, `TasIpcServer`):** Fixed `EvalMetrics.player_credits` (`teamId` with `id` fallback), fixed ally/enemy classification using `isEnemy`, enabled `excludeTrees=True` across `TasOptimizer`, `TasIpcServer.broadcastTelemetryIfDue`, and the Script IDE Live Units sidebar, and guarded `baseline_tick <= min_modified_tick` so trials never evict their own pinned baseline Greenzone snapshot.
- **Silent Worker Throughput & Parity (`companion/launcher.py`, `companion/parallel_optimizer.py`, `EngineBridge`, `TasConfig`):** Added `-XX:+DisableExplicitGC` to eliminate explicit `System.gc()` stalls on every savestate reload, passed optional `-Drwtas.aiDifficulty=<int>`, `-Drwtas.greenzoneInterval=0`, `-Drwtas.trailSampleInterval=0`, and higher Turbo budgets (`-Drwtas.maxTurboTicks=256`, `-Drwtas.turboBudgetMs=50`) to parallel workers, and disabled `renderVsync`/heavy shaders in RAM for silent workers.
- **TAStudio Authoring Polish (`validators.py`, `dialogs.py`, `branches.py`, `tastudio_app.py`):** Allowed `'-'` in Optimizer command-range keystroke validation (`"0, 2-4"`), removed stray tab jump on Undo, preserved `units` registry and `checkpoints` across online→offline promotion, branch saves, and optimizer saves, preserved `attackMode` and rare fields in `CommandEditorDialog`, prevented silent branch slug overwrites on colliding display names, and preserved Memory Watch scroll/selection across live polls.

---

## [1.2.0] — 2026-12-17

### Replay Importer & Linter Improvements
- **Vanilla `.replay` → `.rwtas` Importer (`replay.import`, `ReplayImporter`, `ImportReplayDialog`, `companion/import_replay.py`):**
  - Connected-agent `replay.import` JSON-RPC endpoint (strictly multiplayer-locked, purely read-only, works from both Main Menu and active matches) parses RW v1.15 `.replay` streams to extract map path/name, `initialSeed`, `aiDifficulty` (with saved AI-team fallback), `initialIgtMs`, `sandboxMode`, and player-team commands (filtering enemy/AI commands clearly with `"N player cmds (M AI/other-team filtered)"` status reporting, plus explicit team override or all-teams option) into a clean editable `.rwtas` movie while refusing any write inside the read-only Steam folder.
  - Added **`Import .replay...`** directly in the TAStudio Command Timeline toolbar (with optional post-import dry-run **Lint & Remap** pass, automatic rewind to Tick 0 with refreshed Tick-0 Anchor when importing mid-match, wrong-map guard (`mapMismatch`), pre-v1.0 Tick-0 duplicate-queue diagnostic warning, Undo integration, and Recent Movies recording).
  - Added PowerShell & POSIX CLI wrappers (`scripts/import-replay.ps1` and `scripts/import-replay.sh`) supporting both live connected agents and `-Spawn` / `--spawn` temporary silent `320x240` worker conversion.
- **Untagged Replay Remapping, Consistency Hardening & `unitTags` Backfill (`MovieLinter`, `MovieManager`):**
  - Extended **Lint & Remap** to infer unit intent (building vs. mobile, live supported unit actions, co-selected types, spawn-age/ID-offset affinity) and execute proposed remaps inline during the dry-run pass, with sticky per-unit ID tracking, same-tick multi-command actor consistency (`tickRemapByOrigId`), dead sticky-remapped actor/target preservation (`sticky_remap_dead` — preventing dead units from hijacking live units), team-aware actor metadata matching (never matching enemy metadata), isolated enemy-target remapping, and automatic symbolic `unitTags` backfilling so imported `.replay` movies can be repaired cleanly in one click.
  - Hardened TAStudio timeline and branch diff formatting (`format_command_units`) to safely handle sparse `unitTags` arrays containing `null` slots alongside tagged units.
- **Tick-0 Unit Cap Parity Fix (`EngineHooks`, `EngineBridge`):**
  - Synchronizes live team cached unit caps (`Team.syncUnitCaps`) at level load before Tick-0 Anchor capture so multi-unit build queues issued on Tick 0 match RW's `GameSaver` / `ReplayEngine` behavior instead of hitting RW's uninitialized Tick-0 cap of `5`.

### Tactical Overlays, Minimap Analysis & TAStudio UI Polish
- **Tactical Range & Threat Rings (2D Minimap + Fog-of-War-Respecting In-Game Slick2D HUD):**
  - Exposed read-only `canAttack`, `attackRange`, `sightRange`, `fogVisible`, and `isEnemy` telemetry fields in `memory.units` (multiplayer-locked, zero engine scratch-field mutation).
  - Added toggleable **Attack Range** and **Sight Range** rings with scope filters (`Selected Units`, `Enemy Threats`, `All Combat`) on both the **2D Tactical Minimap** (matching Memory Watch visibility) and the **in-game Slick2D HUD Overlay** (`overlay.getConfig` / `overlay.setConfig`, configurable in **Prefs / Keys...**), where in-game enemy rings **strictly respect Fog of War** (never revealing hidden enemies). All ring preferences persist in `rwtas-preferences.json`.
- **Unit Trajectory & Combat Trails on 2D Minimap (`UnitTrailBuffer`, `memory.trails`):**
  - Added an architecture-capped read-only tick ring buffer (default sampling every `10` ticks; `60k` pts / `2,000` events on 64-bit, `15k` pts / `500` events on 32-bit; disabled automatically in multiplayer and automated verify modes) recording mobile unit `(x, y)` trajectories plus combat damage & kill hotspots.
  - Automatically prunes trajectory points and combat hotspots `> loadedTick` on savestate reload, Greenzone rewind, and Tick-0 anchor rewind, and resets cleanly on level load.
  - Rendered on the **Tactical Minimap** with **`Trails`**, **`Combat Hotspots`**, **`Trail Scope`** (`Selected` / `Player` / `All`), **`Clear Trails`**, and interactive on-canvas hover tick tooltips.
- **Full-Width Wrapping TAStudio Toast Banner (`companion/tastudio_app.py`):**
  - Moved transient status/warning/import notifications out of the clipped single-line telemetry bar into a dedicated full-width, high-contrast wrapping banner (`OK` / `WARN` / `INFO` semantic badges, dynamic window-width `wraplength`, and `×` dismiss button that cleanly collapses the banner host to `0px` height when dismissed or expired).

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
