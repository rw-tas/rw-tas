param(
    [string]$HostAddress = "127.0.0.1",
    [int]$Port = 43980,
    [switch]$NoAutoConnect
)

$ErrorActionPreference = "Stop"
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$venvPython = Join-Path $repoRoot ".venv\Scripts\python.exe"

if (-not (Test-Path $venvPython)) {
    throw "Python virtual environment not found at $venvPython"
}

$argsList = @("-m", "companion", "--host", $HostAddress, "--port", "$Port")
if ($NoAutoConnect) {
    $argsList += "--no-autoconnect"
}

Write-Host "[RW-TAS] Launching Python TAStudio Companion UI (ws://${HostAddress}:${Port}/)..."
Push-Location $repoRoot
try {
    & $venvPython @argsList
} finally {
    Pop-Location
}
