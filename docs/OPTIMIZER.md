# RW-TAS Automated Micro/Macro Optimizer Guide

The RW-TAS Optimizer, Closed-Loop Reactive Script Compiler, and Parallel Seed Hunter (`companion/optimizer.py`, `companion/scripting.py`, `companion/seed_hunter.py`, `scripts/run-optimizer.ps1`, `scripts/hunt-seeds.ps1`, and the **Optimizer**, **Seed Hunter**, and **Python Scripting & Macros** tabs in TAStudio Companion) automate timing, coordinate, target, closed-loop reactive policy, and RNG seed searches against live Rusted Warfare instances via WebSocket IPC.

---

## 1. How It Works

1. **Auto-Dismiss & Baseline Setup:**
   - Automatically dismisses any open or pending mission-start briefing modal (`control.dismissModal` + `SeekController` modal guard), so you never need to manually click "OK" between trials.
   - Switches to `PLAYBACK` mode, loads your baseline movie, and seeds a Greenzone snapshot at or before `Baseline T`.
   - Simulates and scores the unmodified baseline run.
2. **Candidate Evaluation Loop:**
   - For each candidate parameter tuple (deduplicated via an internal cache so identical candidates are never simulated twice):
     1. Generates the candidate command timeline (perturbing an existing command or running your custom Python `TasScriptContext` script).
     2. Pushes it to RW via `movie.replaceAll`, loads the Greenzone snapshot `<= Baseline T`, and fast-forwards in Turbo to `Eval T` (or until Victory / Auto-Cutoff).
     3. Reads live Memory Watch telemetry (`memory.units`, `memory.teams`, `state.get`) and computes a scalar score (higher = better).
3. **Dynamic "Until Victory (Auto-Cutoff)" Mode (Branch-and-Bound):**
   - When you want to know *"can this run finish faster?"* without picking a fixed evaluation tick, enable **Until Victory (Auto-Cutoff)** (GUI checkbox, or CLI `-AutoCutoff` / `-EvalTick 0`).
   - The baseline runs until Victory (bounded by `Max Ticks` and per-trial `Timeout(s)` so a broken run can never hang forever).
   - As soon as a Victory is found at tick `T_best`, **every subsequent trial is automatically capped at `T_best`**. If a candidate has not won by `T_best`, it immediately stops (`[PRUNED]`) instead of wasting time simulating a slower branch.
   - Whenever a faster Victory is discovered at `T_new < T_best`, the cutoff immediately tightens to `T_new` for all remaining trials, pausing on the **exact** Victory tick inside the engine (`stopOnOutcome=true`).
4. **Committing the Winner:**
   - **GUI:** Click **Apply Best to Timeline** (replaces the live movie and seeks to the winning tick) or **Save Best as Branch** (saves to `runs/branches/<map>/`).
   - **CLI:** Pass `-ApplyBest`, `-SaveBest runs\best.rwtas`, and/or `-Report logs\opt-report.json`.

---

## 2. Parameter Reference

| Parameter | GUI Label | CLI Flag (`run-optimizer.ps1`) | Description |
| :--- | :--- | :--- | :--- |
| **Command Index(es)** | `Cmd Idx(s)` | `-CmdIndex` / `-CmdIndices` | Single 0-based index or comma-separated list/ranges (e.g. `0, 2-4`) for joint multi-command optimization. In the GUI, multi-select rows (`Ctrl+Click` / `Shift+Click`) in the Timeline and click **Use Selected** (auto-switches `grid` -> `coordinate_descent` when >1 command is selected). |
| **Parallel Workers** | `Workers` | `-Workers` (`-Arch`, `-BasePort`) | Number of concurrent RW instances (`1` = connected live window; `2..8` = spawns `N` silent `320x240 -NoSound` RW-TAS worker processes on separate loopback ports via `ParallelWorkerPool`). |
| **Baseline Tick** | `Baseline T` | `-BaselineTick` | Greenzone rewind point before every trial. Must be `<=` the earliest tick any candidate modifies (e.g., `cmd_tick - 10`, or `0` for full-run optimization). |
| **Eval Tick** | `Eval T` | `-EvalTick` | Static tick at which to stop and score each candidate. Set to `0` (or check **Until Victory**) to use dynamic Auto-Cutoff mode. |
| **Until Victory (Auto-Cutoff)** | `Until Victory (Auto-Cutoff)` | `-AutoCutoff` | Runs until Victory/Defeat (capped by `Max Ticks` & `Timeout`), automatically pruning slower trials at the best Victory tick found so far. |
| **Max Eval Ticks** | `Max Ticks` | `-MaxEvalTicks` | Safety tick ceiling past `Baseline T` in Auto-Cutoff mode (default `30000` ticks ≈ 8 minutes IGT) so non-winning branches terminate cleanly. |
| **Per-Trial Timeout** | `Timeout(s)` | `-TrialTimeout` | Per-trial wall-clock safety break in seconds (default `45`s). Timed-out trials cancel cleanly (`[TIMEOUT]`) without crashing the search. |
| **Tick Shift Window** | `±dT` / `step` | `-DtRange` / `-DtStep` | Sweeps command timing offset `dt` in `[-dT, +dT]` with step `DtStep`. Set `0` to keep timing fixed. |
| **XY Offset Window** | `±dXY` / `step` | `-DxyRange` / `-DxyStep` | Sweeps waypoint/action/rally `(dx, dy)` in `[-dXY, +dXY]` with step `DxyStep`. Set `0` to keep coordinates fixed. |
| **Search Strategy** | `Strategy` | `-Strategy` | Optimization algorithm (see Section 3). |
| **Objective** | `Objective` | `-Objective` | Scoring function to maximize (see Section 4). |
| **Max Trials** | `Max Trials` | `-MaxTrials` | Hard upper bound on the number of unique candidate evaluations. |
| **RNG Seed** | `Seed` | `-Seed` | Deterministic seed for `random` and `evolutionary` strategies. |
| **Target XY** | `Target XY` | `-TargetX` / `-TargetY` | World coordinates used only by the `move_closer` objective. |

---

## 3. Search Strategies

- **`coordinate_descent`** *(Recommended default)* — Starts at the midpoint `(0, 0, ...)`, tests `±step` neighbors along each parameter axis greedily, and shrinks the step size by `0.5x` whenever a round finds no improvement. When it converges locally with `Max Trials` budget remaining, it automatically performs seeded random restarts until `Max Trials` is reached (or the discrete search space is exhausted).
- **`grid`** — Exhaustive Cartesian sweep of every combination in the discrete parameter grid (capped by `Max Trials`). Best for small 1D/2D sweeps where you want a complete map.
- **`random`** — Seeded uniform random sampling across the search space. Good for broad exploration of larger spaces.
- **`evolutionary`** — Seeded elitist `(μ + λ)` genetic algorithm with crossover, neighbor mutation, and automatic population/generation scaling to fill `Max Trials`. Useful for multi-parameter micro/macro sequences.

---

## 4. Built-In Objectives (Higher Score = Better)

- **`combat_advantage`** — `(player_hp - enemy_hp) + (player_alive - enemy_alive) * 200.0`. Balances dealing damage against keeping your own units alive.
- **`damage_dealt`** — `baseline_enemy_hp - enemy_hp`. Pure focus-fire / DPS maximization.
- **`economy`** — `player_credits + player_alive * 100.0`. Macro / extractor / build-order optimization.
- **`victory_igt`** — `+1,000,000 - victory_igt_ms` on Victory (every tick saved increases score by `+16`), `-1,000,000` on Defeat, or `-enemy_hp` if pruned/unfinished. Pair with **Until Victory (Auto-Cutoff)**.
- **`move_closer`** — Negative average Euclidean distance of the target command's units to `(Target X, Target Y)`. Useful for pathing, kiting, and arrival-time micro.

---

## 5. Examples (PowerShell & Python)

### A. Speedrun / Faster Victory Search (Auto-Cutoff, no static eval tick)
```powershell
.\scripts\run-optimizer.ps1 -AutoCutoff -Objective victory_igt -CmdIndex 12 -BaselineTick 600 -DtRange 10 -DtStep 2 -MaxEvalTicks 15000 -TrialTimeout 45 -MaxTrials 25 -ApplyBest -SaveBest runs\faster.rwtas
```

### B. Multi-Command Parallel Micro Optimization (2 silent workers)
```powershell
.\scripts\run-optimizer.ps1 -BaselineTick 300 -EvalTick 520 -CmdIndices "4,6-7" -Workers 2 -Strategy coordinate_descent -Objective combat_advantage -DtRange 6 -DtStep 2 -DxyRange 80 -DxyStep 20 -MaxTrials 20 -ApplyBest -Report logs\micro_opt.json
```
*(On Linux / Steam Deck, run `./scripts/run-optimizer.sh` with the equivalent `--cmd-indices`, `--workers`, and `--base-port` flags.)*

### C. Built-In Sandboxed Reactive Script Compiler & Policy Optimizer IDE (No Reference Sheet Needed)
In TAStudio Companion's **Python Scripting & Macros** tab (`companion/script_ide.py`), the editor automatically detects four script modes:
1. **`[Macro]` (Open-Loop Batch Builder):** Uses `ctx.move`, `ctx.attack_move`, `ctx.attack_unit`, `ctx.build`, `ctx.repair`, `ctx.reclaim`, `ctx.patrol`, `ctx.guard`, `ctx.follow`, `ctx.load_into`, `ctx.load_up`, `ctx.queue_action`, `ctx.cancel_action`, `ctx.attack_mode`, `ctx.rally`, `ctx.stop` (all waypoint verbs support `replace=True`).
2. **`[Reactive Macro]` (Closed-Loop Compiler -> `.rwtas`):** Uses live-stepping helpers (`ctx.step(n)`, `ctx.advance_until(pred, max_ticks=...)`, `ctx.wait_for_credits(amount)`, `ctx.wait_for_spawn(unit_type)`) together with per-tick cached read-only intel (`ctx.units(include_details=True)`, `ctx.teams()`, `ctx.team_info()`, `ctx.map(include_intel=True)`, `ctx.ai()`, `ctx.projectiles()`, `ctx.triggers()`, `ctx.actions()`, `ctx.movie_commands()`). Clicking **Compile Reactive -> .rwtas** steps RW deterministically and writes the captured tick-stamped commands straight into your `.rwtas` timeline (Undo-wired and 100% vanilla `.replay` exportable).
3. **`[Optimizer]` (Open-Loop Convention Script):** Defines `PARAMS = [...]` and `def build(params, ctx):` (plus optional `def score(m):`, `def prune_if(m) -> bool:`, and `CONFIG`).
4. **`[Optimizer (Closed-Loop)]` (Reactive Policy Search):** Defines `PARAMS = [...]` and `def run(params, ctx):` (plus optional `def score(m):` and `def prune_if(m) -> bool:`). Each trial rewinds to `baseline_tick`, runs your reactive policy live, captures the resulting `.rwtas` commands, and evaluates the outcome — including across `2..8` parallel silent workers via the Script IDE **`Workers:`** selector, with **Apply Best** and **Save Best as Branch**.

Editor safeguards & ergonomics:
- Live autocomplete (`ctx.`, `m.`, `u["`, `state["`, `Ctrl+Space`), inline parameter calltips, syntax highlighting, line numbers, remembered `last_script_dir`, built-in templates for all 4 modes, and a collapsible **Live Units & API Reference** sidebar (`excludeTrees=True`, click to insert live unit IDs and `(x, y)` coordinates).
- **Two-Layer Sandbox Safety:** Parsing/editing never executes code; running blocks unsafe imports (`os`, `sys`, `subprocess`, `socket`, etc.), file/network access (`open`), `str.format` / `str.format_map`, dunder escapes, and forbidden builtins, injects a deterministic seeded `random`, and enforces `sys.settrace` step/tick/wall-clock limits with instant **Stop** cancellation.

### D. Parallel Seed Hunter (Deterministic AI & RNG Manipulation)
Use the **Seed Hunter** tab in TAStudio Companion (`companion/seed_hunter.py`, `companion/ui/seed_hunter_mixin.py`) or the CLI wrappers (`scripts/hunt-seeds.ps1` / `scripts/hunt-seeds.sh`) to hold a fixed `.rwtas` opening (or closed-loop reactive script) constant and sweep candidate `initialSeed` values (`"1000..1050"`, `"1, 5, 42"`, or `"random:30"`) across `1..8` parallel silent workers:

```powershell
# Sweep 50 seeds across 4 silent workers targeting weak/slow enemy AI openings:
.\scripts\hunt-seeds.ps1 -Seeds "1000..1049" -Movie runs\opening.rwtas -EvalTick 1800 -Objective ai_weakness -Workers 4 -Report logs\seed_hunt.json

# Speedrun Victory seed hunt with Auto-Cutoff across 4 workers:
.\scripts\hunt-seeds.ps1 -Seeds "random:40" -Movie runs\opening.rwtas -AutoCutoff -Objective victory_igt -Workers 4
```

- **Built-In Seed Objectives:** `ai_weakness` (leverages `memory.ai` base zones, idle builders, unaffordable targets, and attack-group staging/wait timers), `victory_igt`, `combat_advantage`, and `economy` (plus custom Python `score(m)` functions via `SeedHunter`).
- **TAStudio Integration:** Results stream into a live-ranked table (`Seed`, `Score`, `Outcome/Tick`, `Credits`, `Army P/E`, `AI Summary`) with one-click **Apply Seed to Timeline** (cross-seed Undo-wired), **Save Seed as Branch** (preserving unit tags & checkpoints), and **Export Report JSON**.

### E. Standalone Python Script Search (`TasScriptContext` + `TasOptimizer`)
See [example_optimizer.py](../companion/examples/example_optimizer.py) for a complete standalone template using `make_script_builder(...)`, `IntRange`, `FloatRange`, `Choice`, and custom `objective(metrics: EvalMetrics) -> float` functions.
