param(
    [ValidateSet("savestate", "cross", "checkpoints")]
    [string]$Mode = "savestate",
    [string]$HostAddr = "127.0.0.1",
    [int]$Port = 43980,
    [int]$PortA = 44310,
    [int]$PortB = 44311,
    [int]$SaveTick = 300,
    [int]$StartTick = 0,
    [int]$TargetTick = 600,
    [string]$Movie = "",
    [switch]$Spawn,
    [string]$Map = "maps/normal/l010;[demo]mission_1__-__Dividing_River.tmx",
    [int]$Seed = 12345,
    [ValidateSet("64", "32")]
    [string]$ArchA = "64",
    [ValidateSet("64", "32")]
    [string]$ArchB = "32",
    [string]$SteamRwDir = "",
    [double]$Timeout = 45.0,
    [string]$ReportJson = "",
    [string]$ReportTxt = ""
)

$ErrorActionPreference = "Stop"

$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$venvPython = Join-Path $repoRoot ".venv\Scripts\python.exe"
$pythonExe = if (Test-Path $venvPython) { $venvPython } else { "python" }

$pyArgs = @(
    "-m", "companion.desync_bisector",
    "--mode", $Mode,
    "--host", $HostAddr,
    "--port", "$Port",
    "--port-a", "$PortA",
    "--port-b", "$PortB",
    "--save-tick", "$SaveTick",
    "--start-tick", "$StartTick",
    "--target-tick", "$TargetTick",
    "--map", $Map,
    "--seed", "$Seed",
    "--arch-a", $ArchA,
    "--arch-b", $ArchB,
    "--timeout", "$Timeout"
)
if ($Spawn)      { $pyArgs += "--spawn" }
if ($Movie)      { $pyArgs += @("--movie", $Movie) }
if ($SteamRwDir) { $pyArgs += @("--steam-rw-dir", $SteamRwDir) }
if ($ReportJson) { $pyArgs += @("--report-json", $ReportJson) }
if ($ReportTxt)  { $pyArgs += @("--report-txt", $ReportTxt) }

Push-Location $repoRoot
try {
    & $pythonExe @pyArgs
    exit $LASTEXITCODE
} finally {
    Pop-Location
}
