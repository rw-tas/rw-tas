param(
    [Parameter(Mandatory = $true)]
    [string]$Replay,
    [string]$Output = "",
    [string]$HostAddr = "127.0.0.1",
    [int]$Port = 43980,
    [switch]$Spawn,
    [ValidateSet("64", "32")]
    [string]$Arch = "64",
    [string]$SteamRwDir = "",
    [Nullable[int]]$PlayerTeam = $null,
    [switch]$IncludeAllTeams,
    [switch]$IncludeSystemCommands,
    [switch]$NoLoad,
    [switch]$Lint,
    [double]$Timeout = 30.0,
    [switch]$Json
)

$ErrorActionPreference = "Stop"

$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$venvPython = Join-Path $repoRoot ".venv\Scripts\python.exe"
$pythonExe = if (Test-Path $venvPython) { $venvPython } else { "python" }

$pyArgs = @(
    "-m", "companion.import_replay",
    "--replay", $Replay,
    "--host", $HostAddr,
    "--port", "$Port",
    "--arch", $Arch,
    "--timeout", "$Timeout"
)
if ($Output) { $pyArgs += @("--output", $Output) }
if ($Spawn) { $pyArgs += "--spawn" }
if ($SteamRwDir) { $pyArgs += @("--steam-rw-dir", $SteamRwDir) }
if ($null -ne $PlayerTeam) { $pyArgs += @("--player-team", "$PlayerTeam") }
if ($IncludeAllTeams) { $pyArgs += "--include-all-teams" }
if ($IncludeSystemCommands) { $pyArgs += "--include-system-commands" }
if ($NoLoad) { $pyArgs += "--no-load" }
if ($Lint) { $pyArgs += "--lint" }
if ($Json) { $pyArgs += "--json" }

Push-Location $repoRoot
try {
    & $pythonExe @pyArgs
    exit $LASTEXITCODE
} finally {
    Pop-Location
}
