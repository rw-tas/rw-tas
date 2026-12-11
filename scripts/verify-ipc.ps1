param(
    [ValidateSet("64", "32")]
    [string]$Arch = "64",
    [int]$FixedSeed = 12345,
    [int]$IpcPort = 43985,
    [string]$Map = "maps/normal/l010;[demo]mission_1__-__Dividing_River.tmx"
)

$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "common.ps1")

$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$venvPython = Join-Path $repoRoot ".venv\Scripts\python.exe"
$agentJar = Join-Path $repoRoot "agent\build\libs\rw-tas-agent.jar"
$steamRwDir = Get-DefaultSteamRwDirectory
$javaExe = Get-RwJavaExecutable -Arch $Arch -SteamRwDir $steamRwDir
$logFile = Join-Path $repoRoot "logs\ipc-verify-$Arch.log"

if (-not (Test-Path $agentJar)) { throw "Agent JAR missing: $agentJar" }
if (-not (Test-Path $venvPython)) { throw "Venv python missing: $venvPython" }

$heapMb = if ($Arch -eq "32") { 700 } else { 1500 }
$jvmArgs = @(
    "-Xmx${heapMb}M",
    "-Dfile.encoding=UTF-8",
    "-Djava.library.path=.",
    "-javaagent:$agentJar",
    "-Drwtas.logFile=$logFile",
    "-Drwtas.startPaused=true",
    "-Drwtas.autoDismissBriefing=true",
    "-Drwtas.suppressSettingsSave=true",
    "-Drwtas.fixedSeed=$FixedSeed",
    "-Drwtas.autoLoadMap=$Map",
    "-Drwtas.ipcPort=$IpcPort",
    "-cp", "game-lib.jar;libs/*",
    "com.corrodinggames.rts.java.Main",
    "-width", "320", "-height", "240",
    "-nosound", "-nomusic", "-nobackground"
)
if ($Arch -eq "32") {
    $jvmArgs = @("-Djava.net.preferIPv4Stack=true") + $jvmArgs
}

$psi = New-Object System.Diagnostics.ProcessStartInfo
$psi.FileName = $javaExe
$psi.WorkingDirectory = $steamRwDir
$psi.UseShellExecute = $false
$psi.Arguments = Format-ProcessArgumentList -Arguments $jvmArgs

Write-Host "[RW-TAS] Launching $Arch-bit RW for live Phase 5 IPC verification (port=$IpcPort)..."
$proc = [System.Diagnostics.Process]::Start($psi)
try {
    Push-Location $repoRoot
    try {
        & $venvPython -m companion.verify_live_ipc --port $IpcPort
        $code = $LASTEXITCODE
    } finally {
        Pop-Location
    }
    if ($code -ne 0) {
        throw "Live IPC verification failed on $Arch-bit with exit code $code"
    }
    Write-Host "[RW-TAS] PASS: Live Phase 5 IPC verification succeeded on $Arch-bit!" -ForegroundColor Green
} finally {
    if ($proc -and -not $proc.HasExited) {
        try {
            $proc.Kill()
        } catch {
            Write-Verbose "Ignoring process kill error during IPC cleanup: $_"
        }
        $proc.WaitForExit(3000) | Out-Null
    }
}
