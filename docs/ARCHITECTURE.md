# RW-TAS Architecture & Safety Design

> **Clean-Room Technical Overview** for **RW-TAS v1.3** (`Copyright (C) 2026 RW-TAS Contributors`, GPL-3.0).
> This document describes RW-TAS's runtime architecture, cross-architecture determinism guarantees, main-thread IPC protocol, and defense-in-depth Python scripting sandbox. It intentionally contains zero game source code, zero game assets, and zero obfuscated binary symbol tables.

---

## 1. System Overview

**RW-TAS** splits low-level simulation timing and recording (**Java 8 `-javaagent`**) from interactive timeline authoring, branching, Memory Watch, and automated search (**Python 3.10+ Tkinter Companion**). Both components communicate over a loopback-only (`127.0.0.1`) WebSocket JSON-RPC 2.0 bridge without modifying any game files on disk.

```mermaid
flowchart TD
    subgraph PyUI["External Python TAStudio Companion (Zero Third-Party Runtime Deps)"]
        LN["One-Click Launcher & Steam Library Auto-Detect"]
        TL["Zoomable Greenzone Scrubber, Piano-Roll & Undo/Redo"]
        BR["Named Branches & Static Branch Diff Viewer"]
        MW["Live Memory Watch (Units, Teams, AI Brain, Factories, Triggers)"]
        OPT["Micro/Macro Optimizer, Parallel Seed Hunter & Lint/Remap"]
        IDE["Sandboxed Reactive Script Compiler & Policy IDE"]
    end

    subgraph JVM["Vanilla Steam Rusted Warfare v1.15 JVM (Read-Only Install)"]
        AGENT["RW-TAS JVM Agent (-javaagent / Relocated OW2 ASM)"]
        GUARD["Hard Singleplayer Lock & HookHealth Version Guard"]
        CLK["TickController & SeekController (Fixed dt = 1.0, 60 tps)"]
        MOV["MovieManager, UnitTracker & MovieLinter (.rwtas)"]
        SS["SavestateManager, SavestateSidecar & GreenzoneBuffer"]
        DET["Determinism Guard (strictfp TasRng & Sync Lockstep Pathing)"]
        EXP["Streaming Native .replay Exporter & Importer"]
        IPC["Loopback WebSocket Server (127.0.0.1, Main-Thread Drained)"]
    end

    subgraph Disk["Local RW-TAS Working Directory (Never Inside Steam)"]
        RWTAS[".rwtas Editable JSONL Movies & Named Branches"]
        RWREP[".replay Vanilla Verification Replays"]
        LOGS["rw-tas.log, tastudio.log & rwtas-launcher.json"]
    end

    LN -.->|"Spawns Read-Only JVM w/ -javaagent"| AGENT
    TL <-->|"127.0.0.1 WS / JSON-RPC 2.0"| IPC
    BR <-->|"127.0.0.1 WS / JSON-RPC 2.0"| IPC
    MW <-->|"127.0.0.1 WS / JSON-RPC 2.0"| IPC
    OPT <-->|"127.0.0.1 WS / JSON-RPC 2.0"| IPC
    IDE -->|"Guarded Batch Commands"| IPC

    AGENT --> GUARD
    GUARD --> CLK
    GUARD --> MOV
    GUARD --> SS
    GUARD --> DET
    GUARD --> EXP
    IPC -->|"Main-Thread Tick Boundary Drain"| GUARD

    MOV <--> RWTAS
    EXP --> RWREP
    AGENT --> LOGS
    LN --> LOGS
```

### Core Architectural Boundaries

- **Zero Disk Patching (Read-Only Steam Directory):** The Java agent attaches dynamically at JVM startup via `-javaagent:rw-tas-agent.jar` using OW2 ASM relocated under `rwtas.shaded.asm.*`. Steam's Rusted Warfare installation is never modified; `TasLogger` and `companion/launcher.py` both refuse to write logs, settings, movies, or replays inside any Steam game folder.
- **Pure Command-Level Authoring:** Instead of brittle screen-space mouse/keyboard macros, RW-TAS records and injects discrete engine orders (move, attack-move, focus-fire, build, repair, reclaim, patrol, rally, special actions, stop) on exact simulation ticks. Camera panning, zoom level, and window resolution never alter simulation state, and finished runs compile 1-to-1 into vanilla-legal `.replay` files.
- **Modular Bridge & Isolated Mappings:** All reflective interaction with the host engine is encapsulated behind the `EngineBridge` façade (`agent/src/main/java/rwtas/bridge/`), 6 fault-isolated field-type-checked handle registries (`CoreHandles`, `CommandHandles`, `SidecarHandles`, `TelemetryHandles`, `IntelHandles`, `ReplayHandles` coordinated by `RwHandles`), `SingleplayerSessionGuard`, and focused package-private bridge collaborators (`SidecarBridge`, `PathSidecarBridge`, `TeamAiSidecarBridge`, `CommandBridge`, `ReplayBridge`, `TelemetryBridge`, `IntelTelemetryBridge`). Every version-specific symbol constant is isolated strictly inside `agent/src/main/java/rwtas/mappings/` and verified automatically by `MappingIsolationTest`.

---

## 2. Hard Singleplayer-Only Lock & Compatibility Fail-Fast Guard

### Singleplayer-Only Anti-Abuse Lock
RW-TAS is strictly an offline singleplayer speedrunning and analysis tool. A multi-layer fail-closed lockout prevents any TAS functionality from operating in multiplayer lobbies or matches:

1. **Fail-Closed Network Classification (`EngineBridge.checkMultiplayerFlags` / `isMultiplayer`):** Treats a session as multiplayer whenever networking is active, dedicated/LAN/Steam-relay hosting is active, a non-singleplayer server lobby or spectator/mid-game-join state is active, any remote peer connection is present, or network state inspection fails with an exception. Offline singleplayer Campaign, Survival, and Skirmish matches remain permitted.
2. **Immediate Runtime Disarm (`TasRuntime.disarmForMultiplayer`):** Upon detecting multiplayer on any render frame, simulation step, level load, hotkey, or IPC drain, the runtime immediately clears `tasActiveInMatch`, sets `multiplayerLocked = true`, clears `UnitTrailBuffer` and trial-mode state, invalidates the per-frame session cache, cancels active seeks/linting/replay exports, discards pending savestate requests, and restores unpaused `1.0x` playback. TAStudio simultaneously purges cached unit, team, trail, AI, trigger, and map telemetry when `multiplayerLocked` activates.
3. **Structural Guard Coupling & Defense in Depth Across Every Subsystem:**
   - **Singleplayer Session Token (`SingleplayerSessionGuard`):** Sensitive read/write bridges (`TelemetryBridge`, `IntelTelemetryBridge`, `CommandBridge`, `SidecarBridge`, `WaypointOverlayRenderer`, `SlickHudOverlay`) require a validated, non-null `SingleplayerSessionGuard` issued exclusively by `EngineBridge.verifySingleplayerSession` (failing closed on `null` or error).
   - **Zero Multiplayer-Command Surface Invariant:** Verified automatically by `MappingIsolationTest` and `MultiplayerLockAndHealthTest` that RW-TAS never binds or invokes RW's multiplayer outgoing command queue or network packet-send APIs.
   - **Simulation & AI Hooks (`EngineHooks`):** Cache singleplayer session checks once per frame and immediately fall through to unmodified vanilla behavior in multiplayer (`dt` untouched, vanilla RNG untouched, no autosave suppression, no cosmetic canonicalization, no command interception).
   - **Hotkeys & HUD (`HotkeyManager`, `SlickHudOverlay`):** Ignore and pass through every key event (`F1`–`F12`, stepping, speed, rewind) and suppress all HUD drawing.
   - **Savestates, Command Injection & Memory Watch:** `SavestateManager`, `CommandBridge.enqueuePlayerCommand`, `TelemetryBridge`, and `IntelTelemetryBridge` independently refuse execution outside an eligible singleplayer match.
   - **IPC Server (`TasIpcDispatcher`, `TasIpcServer`):** Rejects every control (including `control.setTrialMode`), savestate, Memory Watch (`memory.units`, `memory.teams`, `memory.map`, `memory.trails`, `memory.ai`, `memory.projectiles`, `memory.triggers`, `memory.actions`), hash, seek, movie, replay (`replay.exportMovie`, `replay.import`), hotkey, overlay, and telemetry subscription RPC with JSON-RPC error `-32010` (`"RW-TAS is strictly disabled in multiplayer"`). Safe status probes (`ping`, `state.get`) return zeroed match fields with `multiplayerLocked: true` so TAStudio displays an explicit lockout banner.

### RW Version & Hook-Health Fail-Fast Guard (`HookHealth`)
If RW-TAS is launched against an unsupported Rusted Warfare build, `HookHealth` detects incompatibilities immediately instead of failing silently:
- Records observed vs. expected ASM hook-site counts across every instrumented class, any ASM transformation exception, `RwHandles` reflection binding failures, and the live engine's reported version string (`1.15`) and game code (`176`).
- On any mismatch, emits a deduplicated warning banner to `logs/rw-tas.log`, renders a high-visibility red/amber warning banner in the in-game Slick2D overlay (even on the main menu), and publishes the full structured `health` object over IPC (`ping` and `state.get`) so TAStudio surfaces the warning immediately.

---

## 3. Cross-Architecture Determinism & Verification (`64-bit == 32-bit`)

Steam Rusted Warfare ships both a **64-bit JVM (`jvm64`, Java 13 `amd64`)** and a **32-bit JVM (`jvm`, Java 8 `i586`)**. RW-TAS compiles its main agent to `--release 8` bytecode so a single shaded JAR runs identically across both architectures and produces bit-exact matching SHA-256 simulation hashes.

### Determinism Invariants

| Nondeterminism Source | RW-TAS Mitigation |
| :--- | :--- |
| **Variable singleplayer frame delta** | Gates singleplayer simulation stepping behind `TickController` using a strict fixed timestep (`dt = 1.0`, `+16 ms` IGT/tick) while keeping UI, camera, and order staging responsive at 60+ FPS when paused. |
| **Unseeded AI randomness & x87/SSE2 float drift** | Rewrites AI-package RNG calls (strictly isolated from render-gated cosmetic particle RNG) to a savestate-serializable `strictfp` SplitMix64 PRNG (`TasRng`) scoped to a thread-local `inSimTick` try/finally block, canonicalizes AI unit-mix shuffles deterministically, and enforces `ACC_STRICT` (`strictfp`) on concrete AI and custom-unit logic methods. |
| **Multi-threaded async pathfinding races** | Switches the pathfinder to synchronous single-thread execution while enforcing RW's lockstep arrival delay countdowns, preserving vanilla timing with zero worker-thread races. |
| **Menu-map team leftovers & cosmetic save fields** | Clears stale menu-map team slots before Campaign team initialization and canonicalizes render-gated cosmetic projectile particle timers during state serialization. |
| **Non-serialized / lossy savestate engine fields** | Pairs RW's fast in-RAM binary snapshot with an immutable pure-data `SavestateSidecar` (zero live engine references) capturing tick/IGT/seed, `TasRng` state, mission trigger/victory cadences, exact double team credits & cached unit caps, AI controller/zone/group timers, in-flight & ready path requests, exact live-unit list & 32x32 spatial-hash bucket ordering, fog shroud timer, hover/air bobbing phases, ballistic projectile velocities, and pending AI commands. |
| **Camera / resolution variance & sidecar integrity** | `StateHasher` temporarily canonicalizes purely visual camera coordinates only while hashing (savestates keep real camera coordinates) so simulation hashes are invariant to pan, zoom, and window size, and mixes a full deterministic SHA-256 digest of `SavestateSidecar` into `combinedSha256` so sidecar desyncs surface immediately. |
| **32-bit virtual address space pressure** | Defaults 32-bit heap to `-Xmx700M` (leaving room for native OpenGL textures) and caps `GreenzoneBuffer` conservatively by architecture (`16 MB` / 256 snapshots on 32-bit vs. `128 MB` / 2,000 snapshots on 64-bit). |

### Exact-Tick Seeking, Partial Greenzone Preservation & Linting
- **Exact-Tick Seek & Outcome Stop (`SeekController`, `TickController`):** Loads the nearest valid Greenzone snapshot (or automatic Tick-0 Anchor) at or before `targetTick` without truncating future movie commands or valid future snapshots, fast-forwards in Turbo with exact per-frame tick capping and mid-frame pause checks after every tick, optionally auto-dismisses mission briefings, and pauses on the exact target tick (or Victory/Defeat tick with zero overshoot).
- **Partial Greenzone Preservation & Per-Tick Hot-Path Gating:** Editing commands via `movie.replaceAll` computes the exact earliest differing tick (`TasMovie.findEarliestDiffTick`, comparing gameplay fields via `TasCommand.equalsGameplay` while ignoring display-only `unitTags`) server-side and invalidates only snapshots strictly after that tick — keeping earlier Greenzone states intact for rapid TAStudio iteration and optimizer trials. `MovieManager.onAfterSimTick` gates full unit-list scans to recording or O(1) unit-count changes, hot `simTick`/`getTick` calls run through `MethodHandle`, and `control.setTrialMode` suppresses throwaway auto-Greenzone and trail capture during single-worker optimization sweeps.
- **Symbolic Unit Tracking, Untagged Replay Remapping & Modular Movie Linting (`UnitTracker`, `MovieLinter`, `LintIntentAnalyzer`, `LintRemapResolver`, `LintUntaggedMatcher`, `LintReportBuilder`, `ReplayImporter`):** Tracks unit creation metadata (`builder#1`, `heavyTank#2`, ...) alongside numeric Unit IDs. Dry-run verification replays from Tick 0 in Turbo, classifies shifted/pre-spawn/dead/missing actors and targets, infers intent for untagged vanilla `.replay` imports (maintaining same-tick multi-command actor consistency, dead sticky-remap isolation, and team-aware metadata matching), verifies periodic SHA-256 checkpoints, and offers one-click remapping with automatic `unitTags` backfilling without mutating the movie until applied. Mid-match `.replay` imports automatically rewind to Tick 0 with a refreshed Tick-0 Anchor and guard against wrong-map mismatches.
- **Read-Only Unit Trajectory & Combat Trail Buffer (`UnitTrailBuffer`):** Samples mobile unit positions at a fixed tick cadence alongside combat damage/kill hotspots into an architecture-capped ring buffer (64-bit: `60k` pts / `2,000` events; 32-bit: `15k` pts / `500` events; disabled in multiplayer and automated verify modes). All points and events strictly after `loadedTick` are pruned automatically on savestate reload, Greenzone rewind, or Tick-0 Anchor rewind.

### Automated Verification Pipeline (`scripts/verify-all.ps1` & `scripts/verify-roster.ps1`)
Every engine hook or determinism change is gated on **both** 64-bit and 32-bit JVMs with strict `64-bit == 32-bit` SHA-256 parity:

1. **Build, Static Analysis & Offline/Bytecode Tests:** Gradle `--release 8` build, JUnit 5 suite (including `MultiplayerLockAndHealthTest`, `MappingIsolationTest`, and live read-only ASM `CheckClassAdapter` + reflection binding verification), Checkstyle, SpotBugs, Spotless, Python `ruff`/`mypy`/`vulture`/`pytest`, and `PSScriptAnalyzer`.
2. **Step Equivalence (`step1 == 1x == 10x`):** Verifies 300 ticks stepped one-by-one produce the exact same state hash as continuous `1x` and `10x` playback across both architectures.
3. **Savestate Consistency (`H0` & `H1 == H2`):** Runs `0 -> 600 -> 1200`, reloads the in-RAM tick-600 savestate, replays `600 -> 1200`, and asserts identical `GameSaver` SHA-256, combined SHA-256, and `sidecarDiff=NONE`.
4. **Command Movie & Same-Session Replay:** Records multi-order `.rwtas` runs, verifies fresh-JVM read-only `PLAYBACK` checkpoints, stray manual-input blocking, savestate branching (`READ_WRITE`), and same-JVM Tick-0 Anchor / restart / disk-reload parity.
5. **Unmodified Vanilla `.replay` Verification:** Exports `.replay` files and plays them inside **100% unmodified vanilla Steam RW (NO `-javaagent`)** in an isolated sandbox working directory, verifying zero desyncs, exact checksum matches, Campaign neutral-unit capture, full Mission 1 Victory objective completion, and bit-exact Steam directory read-only integrity.
6. **Live IPC, Exact-Tick Seek, Linter & Optimizer Parity:** Drives the live WebSocket API on both 64-bit and 32-bit, verifying Memory Watch, scripted command injection, forward/backward exact-tick seeks, edit `Auto-Resync`, off-interval baseline pinning, optimizer sweeps, and symbolic lint repair.
7. **Full-Roster Multi-Map Audit (`verify-roster.ps1`):** Runs cross-arch savestate consistency across 5 diverse scenarios covering Experimentals + Air, Naval + Carriers, Survival Waves, Skirmish Island, and a 1,020+ unit full-roster custom-unit test map.

---

## 4. Main-Thread IPC Safety & Protocol

The embedded IPC bridge (`rwtas.ipc.WebSocketCodec`, `TasIpcServer`, `TasIpcDispatcher`, and focused package-private handlers `ControlIpcHandler`, `MovieIpcHandler`, `MemoryIpcHandler`, `SavestateReplayIpcHandler`, `StateSnapshotBuilder`) is implemented in dependency-free Java 8 with strict concurrency and security boundaries:

```mermaid
sequenceDiagram
    participant UI as Python TAStudio Companion
    participant NET as IPC Client Socket Thread
    participant Q as PendingRpc Queue
    participant MAIN as RW Slick2D Main Thread

    UI->>NET: RFC 6455 Text Frame (JSON-RPC 2.0 Request)
    NET->>Q: offer(PendingRpc + CountDownLatch)
    NET-->>NET: latch.await(5000 ms)
    Note over MAIN: Exact Tick Boundary (or Menu/Modal Render Fallback)
    MAIN->>Q: poll() up to 64 requests
    MAIN->>MAIN: TasIpcDispatcher.dispatch() (Singleplayer Lock Checked)
    MAIN->>NET: completeResult() / completeError() -> countDown()
    NET->>UI: RFC 6455 Text Frame (JSON-RPC 2.0 Response)
```

### Key Safety Guarantees
- **Loopback-Only Transport & Strict Origin Check:** Binds strictly to IPv4 `127.0.0.1` (`InetAddress.getByAddress(new byte[]{127, 0, 0, 1})`), atomically reserves concurrent client slots (`MAX_CLIENTS = 8`), enforces a `5 s` handshake `SO_TIMEOUT` and maximum frame size limits, and parses HTTP `Origin` headers strictly (exact `http`/`https` scheme + `127.0.0.1`/`localhost`/`[::1]` host + optional `:port`, rejecting literal `"null"`, `file://`, userinfo, and suffix-spoofed origins) to prevent cross-site WebSocket hijacking from browser tabs or sandboxed iframes.
- **Zero Off-Thread Engine Access & Non-Blocking Outbound I/O:** Socket reader threads **never** read or mutate Rusted Warfare objects. Every JSON-RPC request is marshaled into a cancellable `PendingRpc` with a `CountDownLatch` (per-method timeout: `30 s` for `replay.import`/`hash.capture`, `5 s` default; timed-out/disconnected RPCs are marked cancelled and skipped before dispatch) and drained synchronously on the game's main Slick2D thread inside `EngineHooks.onSingleplayerFrameStep` (falling back to `onSlickRenderOverlay` only when on menus, modals, or multiplayer lockout). Outbound JSON serialization (`MinimalJson.stringify`) and socket writes run on bounded per-client async writer queues (`64` slots, coalescing stale `telemetry` notifications) so a stalled client can never freeze Rusted Warfare.
- **Supported RPC Namespaces:**
  - Status & Telemetry: `ping`, `state.get` (exposing monotonic `greenzone.version` with `knownGreenzoneVersion`/`includeGreenzoneTicks` gating, `movie.revision`, and `trialMode`), `telemetry.subscribe`
  - Simulation Control: `control.pause`, `control.resume`, `control.togglePause`, `control.step`, `control.setSpeed`, `control.setTurbo`, `control.setTrialMode`, `control.dismissModal`
  - Savestates & Seeking: `savestate.saveSlot`, `savestate.loadSlot`, `savestate.rewindGreenzone`, `savestate.rewindTickZero`, `savestate.loadGreenzoneTick`, `savestate.captureGreenzone`, `seek.toTick`, `seek.cancel`
  - Movie & Linting: `movie.get`, `movie.setMode`, `movie.startRecording`, `movie.save`, `movie.load`, `movie.addCommand`, `movie.addCommands`, `movie.updateCommand`, `movie.deleteCommand`, `movie.shiftCommands`, `movie.replaceAll`, `movie.clearStaged`, `movie.verify`, `movie.remap`, `movie.lintReport`, `movie.applyLint`, `movie.lintCancel`
  - Read-Only Inspection, Configuration, Import & Export: `memory.units` (with read-only `canAttack`, `attackRange`, `sightRange`, `fogVisible`, `isEnemy`, plus opt-in `includeDetails=true` for altitude, velocity, facing, all turrets, factory build queues/rally, active waypoints, and solved A\* paths), `memory.teams`, `memory.map` (with opt-in `includeIntel=true` for mass resource pools and player fog summary), `memory.trails` (architecture-capped trajectory & combat hotspot ring buffer pruned on savestate/Greenzone reload), `memory.ai` (AI base zones, attack groups, transport groups), `memory.projectiles`, `memory.triggers` (map triggers & Survival wave timers), `memory.actions` (live unit action catalog), `hash.capture` (with optional `includeDump` & `includeSidecar`), `hotkeys.get`, `hotkeys.set`, `overlay.getConfig`, `overlay.setConfig` (waypoints + fog-of-war-respecting in-game tactical rings & `astarPaths`), `replay.import`, `replay.exportMovie`, `replay.abortExport`
  - **Strictly Multiplayer-Locked:** All mutating, telemetry, hotkey, overlay, and replay endpoints return JSON-RPC `-32010` whenever `multiplayerLocked` is active.
  - **Read-Only In-Game Fog-of-War Guarantee:** Tactical attack/sight rings and optional solved A\* path polylines drawn in the in-game Slick2D overlay read team fog-grid cells strictly without mutating engine scratch fields and **never** draw enemy rings or enemy A\* paths for units hidden under Fog of War.

---

## 5. Python Companion Design & AST + Runtime Script Sandbox

The TAStudio Companion (`companion/`) is built purely on **Python 3.10+ stdlib + Tkinter/ttk** with zero third-party runtime dependencies:
- **Modular UI Composition, Serialized RPCs & Companion Logging (`companion/ui/`, `companion/logging_setup.py`):** `TaStudioApp` composes focused mixins typed against `TaStudioHostProtocol` (`TimelineMixin`, `MinimapMixin`, `BranchesMixin`, `OptimizerMixin`, `SeedHunterMixin`, `LintMixin`), routes short UI RPCs and 350 ms polls through a serialized `SerializedRpcExecutor` with in-flight poll guards and `greenzone.version`/`movie.revision` tracking, records background errors to a rotating `logs/tastudio.log` (strictly refusing Steam paths, bundled path-scrubbed in `companion/diagnostics.py`), and includes read-only Memory Watch intel tabs (Units/Teams/AI Brain/Factory Queues/Triggers), a level-cached 2D Tactical Minimap, a full-width wrapping semantic notification banner (`OK` / `WARN` / `INFO`), modal dialogs (`CommandEditorDialog`, `ImportReplayDialog`, `BranchDiffDialog`, `LaunchSettingsDialog`, `PreferencesDialog`), pure ASCII numeric keystroke validators (`validators.py`), persistent preferences (`preferences.py`), CLI replay conversion (`import_replay.py`), Parallel Seed Hunter (`seed_hunter.py`), and a bounded 100-entry cross-seed `TimelineUndoStack` (`undo_history.py`).
- **Cross-Platform One-Click Launcher (`companion/launcher.py`):** Auto-detects Steam libraries on Windows (Registry + `libraryfolders.vdf`) and Linux / Steam Deck (`~/.local/share/Steam`, `~/.steam/steam`, Flatpak Steam, `/run/media/mmcblk0p1`), locates `rw-tas-agent.jar`, spawns RW's bundled JVM with `-javaagent`, `-XX:+DisableExplicitGC`, and platform-appropriate classpath/native library paths, and powers both interactive launches and `ParallelWorkerPool` (`companion/parallel_optimizer.py` with silent-worker settings stripping and high Turbo budgets) / `SeedHunter` / `desync_bisector.py` pools.

### Defense-in-Depth Script Sandbox (`companion/scripting.py` & `companion/script_ide.py`)
Because players may paste or share community TAS macro, reactive compiler, and optimizer scripts, RW-TAS enforces two independent security and stability layers:

1. **Layer 1 — Pure Static AST Validator (Zero Execution Before Run):**
   - Typing, syntax highlighting, 4-mode detection (`macro`, `reactive`, open-loop `optimizer`, closed-loop `optimizer`), autocomplete, and calltips rely strictly on `ast.parse` and static catalogs — **never** executing user code.
   - `validate_script_source()` enforces a source length cap (`200,000` chars) and walks the entire AST, rejecting:
     - All imports outside a strict pure math/data allowlist (`math`, `json`, `random`, `statistics`, `itertools`, `functools`, `collections`, `typing`, plus a synthetic `dataclasses` proxy exposing `@dataclass`/`field` for pure helper classes), all relative imports, wildcard imports, and private symbol imports.
     - Dangerous builtins (`open`, `exec`, `eval`, `compile`, `__import__`, `getattr`, `setattr`, `delattr`, `hasattr`, `globals`, `locals`, `vars`, `dir`, `input`, `breakpoint`, `type`, `object`, etc.), plus `str.format` / `str.format_map` attribute-traversal attacks (blocked both statically and at runtime).
     - All dunder names/attributes (`__class__`, `__subclasses__`, `__globals__`, etc.) except safe helper-class `__init__` methods (while blocking metaclasses, non-sandbox bases, and structural pattern-matching attribute escapes), frame/generator/traceback introspection (`gi_frame`, `f_globals`, `tb_frame`, ...), and internal context attributes (`ctx.client`, `ctx.offline_movie`, `ctx._staged`).
     - Bare `except:` clauses (requiring typed `except Exception:` so scripts cannot catch runtime timeout exceptions).
2. **Layer 2 — Restricted Execution Environment & `sys.settrace` Runtime Loop Guard:**
   - Executes inside a minimal `SAFE_BUILTINS` namespace with a restricted `__import__` hook (providing a deterministic seeded `random` proxy so script randomness is always reproducible) and a bounded `_safe_pow` guard preventing huge integer exponentiation DoS.
   - Runs every macro script, reactive compiler run, optimizer top-level definition, and every per-trial optimizer `build(params, ctx)` / `run(params, ctx)` / `prune_if(m)` / `score(m)` callback inside a per-thread `sys.settrace` monitor (`_run_with_trace_guard`), scoped strictly to user script frames so trusted stdlib/IPC calls incur zero trace overhead:
     - **Step & Tick Budgets:** `500,000` traced lines/calls for top-level macros; `200,000` per optimizer callback invocation; configurable live-stepping tick (`max_live_ticks`), step, and wall-clock budgets for reactive compiler runs.
     - **Wall-Clock Budget:** `5.0s` for top-level macros; `2.0s` per optimizer callback invocation; `60.0s` default for live-stepping reactive compiles.
     - **User Cancellation:** Honored immediately when the user clicks **Stop** in the Script IDE (`cancel_event`).
   - Raises `ScriptTimeoutError(BaseException)` on violation — ensuring `while True: try: ... except Exception: pass` loops cannot swallow the guard, preventing UI freezes, and aborting before any partial staged commands are flushed.

---

## 6. Portable Packaging & Clean-Room Hygiene

- **Portable Official CPython Distribution (`scripts/build-release.ps1`):** Bundles unmodified, signed official CPython (`pythonw.exe` + full `tkinter`/`tcl`/`tk` + isolated `python3XX._pth`) alongside plain readable `companion/` sources, `rw-tas-agent.jar`, `docs/`, and `Launch-RW-TAS.bat` — requiring zero user installs while avoiding PyInstaller single-EXE antivirus false positives. A compact Lite ZIP (`Launch-RW-TAS-Lite.bat`) is also produced for system Python `3.10+` users, accompanied by `SHA256SUMS.txt`.
- **Automated Clean-Room Export (`scripts/export-public-repo.ps1`):** Assembles a strictly allowlisted public repository tree, verifies zero forbidden internal/dev files, zero stray binaries, and zero personal user paths, and initializes a clean release history under `RW-TAS Contributors` for CI/tag publishing via `github-actions[bot]`.
