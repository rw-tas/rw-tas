param(
    [ValidateSet("64", "32")]
    [string]$Arch = "64",
    [int]$Width = 1280,
    [int]$Height = 720,
    [switch]$StartPaused,
    [switch]$AutoDismissBriefing,
    [Nullable[int]]$FixedSeed = $null,
    [string]$AutoLoadMap = "",
    [ValidateSet("", "off", "record", "playback", "read_write")]
    [string]$MovieMode = "",
    [string]$MovieFile = "",
    [switch]$AutoRemapUnits,
    [string]$ExportReplay = "",
    [Nullable[int]]$ExportEndTick = $null,
    [string]$VerifyMode = "",
    [int]$VerifySaveTick = 600,
    [Nullable[int]]$VerifyTicks = $null,
    [Nullable[int]]$VerifyCheckpointInterval = $null,
    [string]$VerifyOutput = "",
    [switch]$VerifyExit,
    [Nullable[int]]$GreenzoneInterval = $null,
    [Nullable[int]]$GreenzoneMaxSlots = $null,
    [Nullable[int]]$GreenzoneMaxMb = $null,
    [Nullable[int]]$IpcPort = $null,
    [string]$HotkeysFile = "",
    [string]$HotkeyPreset = "",
    [switch]$JdwpDebug,
    [int]$DebugPort = 5005,
    [switch]$NoSound,
    [switch]$NoBackground,
    [int]$TimeoutSeconds = 0,
    [Nullable[int]]$MaxHeapMb = $null,
    [string]$SteamRwDir = "C:\Program Files (x86)\Steam\steamapps\common\Rusted Warfare"
)

$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "common.ps1")

$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$agentJar = Join-Path $repoRoot "agent\build\libs\rw-tas-agent.jar"
$logDir = Join-Path $repoRoot "logs"
$runsDir = Join-Path $repoRoot "runs"
$logFile = Join-Path $logDir "rw-tas.log"

if (-not (Test-Path $agentJar)) {
    throw "Agent JAR not found at $agentJar. Run '.\gradlew.bat :agent:shadowJar' first."
}
if (-not (Test-Path $logDir)) {
    New-Item -ItemType Directory -Path $logDir -Force | Out-Null
}

$javaExe = Get-RwJavaExecutable -Arch $Arch -SteamRwDir $SteamRwDir

$jvmArgs = New-Object System.Collections.Generic.List[string]
if ($Arch -eq "32") {
    $heapMb = if ($null -ne $MaxHeapMb) { $MaxHeapMb } else { 700 }
    $jvmArgs.Add("-Djava.net.preferIPv4Stack=true")
    $jvmArgs.Add("-Xmx${heapMb}M")
} else {
    $heapMb = if ($null -ne $MaxHeapMb) { $MaxHeapMb } else { 1500 }
    $jvmArgs.Add("-Xmx${heapMb}M")
}
$jvmArgs.Add("-Dfile.encoding=UTF-8")
$jvmArgs.Add("-Djava.library.path=.")
$jvmArgs.Add("-javaagent:$agentJar")
$jvmArgs.Add("-Drwtas.logFile=$logFile")
$jvmArgs.Add("-Drwtas.runsDir=$runsDir")

if ($StartPaused) {
    $jvmArgs.Add("-Drwtas.startPaused=true")
}
if ($AutoDismissBriefing) {
    $jvmArgs.Add("-Drwtas.autoDismissBriefing=true")
}
if ($null -ne $FixedSeed) {
    $jvmArgs.Add("-Drwtas.fixedSeed=$FixedSeed")
}
if ($AutoLoadMap -ne "") {
    $jvmArgs.Add("-Drwtas.autoLoadMap=$AutoLoadMap")
}
if ($MovieMode -ne "") {
    $jvmArgs.Add("-Drwtas.movieMode=$MovieMode")
}
if ($MovieFile -ne "") {
    $jvmArgs.Add("-Drwtas.movieFile=$MovieFile")
}
if ($AutoRemapUnits) {
    $jvmArgs.Add("-Drwtas.autoRemapUnits=true")
}
if ($ExportReplay -ne "") {
    $jvmArgs.Add("-Drwtas.exportReplay=$ExportReplay")
}
if ($null -ne $ExportEndTick) {
    $jvmArgs.Add("-Drwtas.exportEndTick=$ExportEndTick")
}
if ($VerifyMode -ne "") {
    $jvmArgs.Add("-Drwtas.verifyMode=$VerifyMode")
    if ($VerifyMode -eq "savestate" -or $VerifyMode -eq "movie_branch" -or $VerifyMode -eq "movie_same_session") {
        $jvmArgs.Add("-Drwtas.verifySaveTick=$VerifySaveTick")
    }
    if ($null -ne $VerifyTicks) {
        $jvmArgs.Add("-Drwtas.verifyTicks=$VerifyTicks")
    }
    if ($null -ne $VerifyCheckpointInterval) {
        $jvmArgs.Add("-Drwtas.verifyCheckpointInterval=$VerifyCheckpointInterval")
    }
    if ($VerifyOutput -ne "") {
        $jvmArgs.Add("-Drwtas.verifyOutput=$VerifyOutput")
    }
    if ($VerifyExit) {
        $jvmArgs.Add("-Drwtas.verifyExit=true")
    }
}
if ($null -ne $GreenzoneInterval) {
    $jvmArgs.Add("-Drwtas.greenzoneInterval=$GreenzoneInterval")
}
if ($null -ne $GreenzoneMaxSlots) {
    $jvmArgs.Add("-Drwtas.greenzoneMaxSlots=$GreenzoneMaxSlots")
}
if ($null -ne $GreenzoneMaxMb) {
    $jvmArgs.Add("-Drwtas.greenzoneMaxMb=$GreenzoneMaxMb")
}
if ($null -ne $IpcPort) {
    $jvmArgs.Add("-Drwtas.ipcPort=$IpcPort")
}
if ($HotkeysFile -ne "") {
    $jvmArgs.Add("-Drwtas.hotkeysFile=$HotkeysFile")
}
if ($HotkeyPreset -ne "") {
    $jvmArgs.Add("-Drwtas.hotkeyPreset=$HotkeyPreset")
}
if ($JdwpDebug) {
    $jvmArgs.Add("-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=$DebugPort")
}

$jvmArgs.Add("-cp")
$jvmArgs.Add("game-lib.jar;libs/*")
$jvmArgs.Add("com.corrodinggames.rts.java.Main")
$jvmArgs.Add("-width")
$jvmArgs.Add("$Width")
$jvmArgs.Add("-height")
$jvmArgs.Add("$Height")
if ($NoSound) {
    $jvmArgs.Add("-nosound")
    $jvmArgs.Add("-nomusic")
}
if ($NoBackground) {
    $jvmArgs.Add("-nobackground")
}

Write-Host "[RW-TAS] Launching Rusted Warfare ($Arch-bit bundled JVM) with -javaagent..."
Write-Host "[RW-TAS] Agent JAR : $agentJar"
Write-Host "[RW-TAS] Log file  : $logFile"
if ($AutoLoadMap -ne "") {
    Write-Host "[RW-TAS] Auto-load : $AutoLoadMap"
}

if ($TimeoutSeconds -gt 0) {
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $javaExe
    $psi.WorkingDirectory = $SteamRwDir
    $psi.UseShellExecute = $false
    $psi.Arguments = Format-ProcessArgumentList -Arguments $jvmArgs.ToArray()
    $proc = [System.Diagnostics.Process]::Start($psi)
    if (-not $proc.WaitForExit($TimeoutSeconds * 1000)) {
        try {
            $proc.Kill()
        } catch {
            Write-Verbose "Ignoring process kill error after timeout: $_"
        }
        throw "Rusted Warfare ($Arch-bit) timed out after $TimeoutSeconds seconds (killed PID $($proc.Id))."
    }
    exit $proc.ExitCode
} else {
    Push-Location $SteamRwDir
    try {
        & $javaExe @jvmArgs
    } finally {
        Pop-Location
    }
}
