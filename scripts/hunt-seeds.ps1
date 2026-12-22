param(
    [string]$HostAddr = "127.0.0.1",
    [int]$Port = 43980,
    [string]$Seeds = "1..20",
    [int]$SampleCount = 0,
    [int]$SampleSeed = 1337,
    [ValidateSet("victory_igt", "combat_advantage", "economy", "ai_weakness")]
    [string]$Objective = "ai_weakness",
    [int]$EvalTick = 1800,
    [switch]$AutoCutoff,
    [int]$MaxEvalTicks = 30000,
    [double]$TrialTimeout = 45.0,
    [int]$Workers = 1,
    [ValidateSet("64", "32")]
    [string]$Arch = "64",
    [int]$BasePort = 44100,
    [string]$MapPath = "",
    [string]$Movie = "",
    [string]$Script = "",
    [Nullable[int]]$AiDifficulty = $null,
    [switch]$ApplyBest,
    [string]$SaveBest = "",
    [string]$Report = ""
)

$ErrorActionPreference = "Stop"

. (Join-Path $PSScriptRoot "common.ps1")

$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$venvPython = Join-Path $repoRoot ".venv\Scripts\python.exe"
$pythonExe = if (Test-Path -LiteralPath $venvPython) { $venvPython } else { "python" }

$pyArgs = @(
    "-m", "companion.seed_hunter",
    "--host", $HostAddr,
    "--port", "$Port",
    "--seeds", $Seeds,
    "--sample-count", "$SampleCount",
    "--sample-seed", "$SampleSeed",
    "--objective", $Objective,
    "--eval-tick", "$EvalTick",
    "--max-eval-ticks", "$MaxEvalTicks",
    "--trial-timeout", "$TrialTimeout",
    "--workers", "$Workers",
    "--arch", $Arch,
    "--base-port", "$BasePort"
)
if ($AutoCutoff) { $pyArgs += "--auto-cutoff" }
if ($MapPath) { $pyArgs += @("--map-path", $MapPath) }
if ($Movie) { $pyArgs += @("--movie", $Movie) }
if ($Script) { $pyArgs += @("--script", $Script) }
if ($null -ne $AiDifficulty) { $pyArgs += @("--ai-difficulty", "$AiDifficulty") }
if ($ApplyBest) { $pyArgs += "--apply-best" }
if ($SaveBest) { $pyArgs += @("--save-best", $SaveBest) }
if ($Report) { $pyArgs += @("--report", $Report) }

Push-Location $repoRoot
try {
    & $pythonExe @pyArgs
    exit $LASTEXITCODE
} finally {
    Pop-Location
}
