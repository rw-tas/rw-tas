param(
    [string]$HostAddr = "127.0.0.1",
    [int]$Port = 43980,
    [string]$Movie = "",
    [int]$CmdIndex = 0,
    [string]$CmdIndices = "",
    [int]$Workers = 1,
    [ValidateSet("64", "32")]
    [string]$Arch = "64",
    [int]$BasePort = 44100,
    [int]$BaselineTick = 0,
    [int]$EvalTick = 0,
    [switch]$AutoCutoff,
    [int]$MaxEvalTicks = 30000,
    [double]$TrialTimeout = 45.0,
    [ValidateSet("grid", "random", "coordinate_descent", "evolutionary")]
    [string]$Strategy = "coordinate_descent",
    [ValidateSet("combat_advantage", "damage_dealt", "economy", "victory_igt", "move_closer")]
    [string]$Objective = "combat_advantage",
    [int]$DtRange = 5,
    [int]$DtStep = 1,
    [double]$DxyRange = 0.0,
    [double]$DxyStep = 20.0,
    [double]$TargetX = 0.0,
    [double]$TargetY = 0.0,
    [int]$MaxTrials = 25,
    [int]$Seed = 42,
    [switch]$ApplyBest,
    [string]$SaveBest = "",
    [string]$Report = ""
)

$ErrorActionPreference = "Stop"

$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$venvPython = Join-Path $repoRoot ".venv\Scripts\python.exe"
$pythonExe = if (Test-Path $venvPython) { $venvPython } else { "python" }

$pyArgs = @(
    "-m", "companion.optimizer",
    "--host", $HostAddr,
    "--port", "$Port",
    "--cmd-index", "$CmdIndex",
    "--baseline-tick", "$BaselineTick",
    "--eval-tick", "$EvalTick",
    "--max-eval-ticks", "$MaxEvalTicks",
    "--trial-timeout", "$TrialTimeout",
    "--strategy", $Strategy,
    "--objective", $Objective,
    "--dt-range", "$DtRange",
    "--dt-step", "$DtStep",
    "--dxy-range", "$DxyRange",
    "--dxy-step", "$DxyStep",
    "--target-x", "$TargetX",
    "--target-y", "$TargetY",
    "--max-trials", "$MaxTrials",
    "--workers", "$Workers",
    "--arch", $Arch,
    "--base-port", "$BasePort",
    "--seed", "$Seed"
)
if ($CmdIndices) { $pyArgs += @("--cmd-indices", $CmdIndices) }
if ($AutoCutoff){ $pyArgs += "--auto-cutoff" }
if ($Movie)    { $pyArgs += @("--movie", $Movie) }
if ($ApplyBest){ $pyArgs += "--apply-best" }
if ($SaveBest) { $pyArgs += @("--save-best", $SaveBest) }
if ($Report)   { $pyArgs += @("--report", $Report) }

Push-Location $repoRoot
try {
    & $pythonExe @pyArgs
    exit $LASTEXITCODE
} finally {
    Pop-Location
}
