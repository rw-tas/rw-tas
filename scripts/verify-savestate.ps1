param(
    [ValidateSet("64", "32")]
    [string]$Arch = "64",
    [int]$FixedSeed = 12345,
    [int]$SaveTick = 600,
    [int]$TargetTicks = 1200,
    [string]$Map = "maps/normal/l010;[demo]mission_1__-__Dividing_River.tmx",
    [switch]$Manual,
    [switch]$WithBackground,
    [int]$TimeoutSeconds = 120
)

$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "common.ps1")

$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$logDir = Join-Path $repoRoot "logs"
$launcher = Join-Path $PSScriptRoot "launch-tas.ps1"

if (-not (Test-Path $logDir)) {
    New-Item -ItemType Directory -Path $logDir -Force | Out-Null
}

$outFile = Join-Path $logDir "savestate-$Arch.log"
$h0BeforeDump = "$outFile.h0before.dump.txt"
$h0AfterDump = "$outFile.h0after.dump.txt"
$h1Dump = "$outFile.h1.dump.txt"
$h2Dump = "$outFile.h2.dump.txt"

foreach ($f in @($outFile, $h0BeforeDump, $h0AfterDump, $h1Dump, $h2Dump)) {
    if (Test-Path $f) {
        Remove-Item $f -Force
    }
}

Write-Host "=== Section 6.2 Savestate Consistency Verification (0 -> $SaveTick -> $TargetTicks, seed=$FixedSeed, $Arch-bit) ==="
if ($Manual) {
    Write-Host "MODE: Manual interactive launch."
    Write-Host "INSTRUCTIONS: Click Singleplayer -> Campaign -> Mission 1, then take your hands OFF the mouse and keyboard."
} else {
    Write-Host "MODE: Hands-free automated verification (320x240 silent window, auto-loading $Map)."
}
Write-Host ""

$launchParams = @{
    Arch                = $Arch
    FixedSeed           = $FixedSeed
    AutoDismissBriefing = $true
    VerifyMode          = "savestate"
    VerifySaveTick      = $SaveTick
    VerifyTicks         = $TargetTicks
    VerifyOutput        = $outFile
    VerifyExit          = $true
    NoSound             = $true
}
if (-not $Manual) {
    $launchParams["Width"] = 320
    $launchParams["Height"] = 240
    $launchParams["AutoLoadMap"] = $Map
    $launchParams["TimeoutSeconds"] = $TimeoutSeconds
    if (-not $WithBackground) {
        $launchParams["NoBackground"] = $true
    }
}

& $launcher @launchParams
$exitCode = $LASTEXITCODE

if (-not (Test-Path $outFile)) {
    throw "Verification report was not produced at $outFile (JVM exit code $exitCode)"
}

$kv = Read-KeyValueReport -Path $outFile

$gzBytes = if ($kv.ContainsKey("greenzoneTotalBytes")) { [long]$kv["greenzoneTotalBytes"] } else { 0L }
$gzMaxBytes = if ($kv.ContainsKey("greenzoneMaxBytes")) { [long]$kv["greenzoneMaxBytes"] } else { 0L }
$gzMb = [Math]::Round($gzBytes / 1048576.0, 2)
$gzMaxMb = [Math]::Round($gzMaxBytes / 1048576.0, 2)

Write-Host ""
Write-Host "--- Savestate Verification Summary ($Arch-bit) ---"
Write-Host "Map                  : $($kv['map'])"
Write-Host "Save size @T$SaveTick     : $($kv['saveByteCount']) bytes"
Write-Host "Save latency         : $($kv['saveLatencyMs']) ms"
Write-Host "Load latency         : $($kv['loadLatencyMs']) ms"
Write-Host "H0 save SHA-256      : before=$($kv['h0BeforeSaveSha256'])  after=$($kv['h0AfterSaveSha256'])"
Write-Host "H0 sidecar diff      : $($kv['h0SidecarDiff'])"
Write-Host "H1 save SHA-256      : $($kv['h1SaveSha256']) (tick=$($kv['h1Tick']) igt=$($kv['h1IgtMs']) rngCalls=$($kv['h1RngCalls']))"
Write-Host "H2 save SHA-256      : $($kv['h2SaveSha256']) (tick=$($kv['h2Tick']) igt=$($kv['h2IgtMs']) rngCalls=$($kv['h2RngCalls']))"
Write-Host "H1 combined SHA-256  : $($kv['h1CombinedSha256'])"
Write-Host "H2 combined SHA-256  : $($kv['h2CombinedSha256'])"
Write-Host "Sidecar match        : $($kv['sidecarMatch']) (diff=$($kv['sidecarDiff']))"
Write-Host "Greenzone footprint  : $($kv['greenzoneSnapshots']) snapshots, $gzMb / $gzMaxMb MB"

if ($kv["passed"] -eq "true") {
    Write-Host "PASS: H1 == H2 (GameSaver SHA-256, combined SHA-256, and full TAS sidecar match bit-for-bit at tick $TargetTicks)!" -ForegroundColor Green
    exit 0
}

Write-Host "FAIL: Savestate replay diverged between H1 and H2!" -ForegroundColor Red
if ((Test-Path $h0BeforeDump) -and (Test-Path $h0AfterDump)) {
    Write-Host "First differing lines between H0_before and H0_after (immediately after reload at tick $SaveTick):" -ForegroundColor Magenta
    $a0 = Get-Content $h0BeforeDump
    $b0 = Get-Content $h0AfterDump
    $max0 = [Math]::Max($a0.Length, $b0.Length)
    $shown0 = 0
    for ($i = 0; $i -lt $max0 -and $shown0 -lt 20; $i++) {
        $la = if ($i -lt $a0.Length) { $a0[$i] } else { "<EOF>" }
        $lb = if ($i -lt $b0.Length) { $b0[$i] } else { "<EOF>" }
        if ($la -ne $lb) {
            Write-Host ("  line {0}: H0_before='{1}'  vs  H0_after='{2}'" -f ($i + 1), $la, $lb) -ForegroundColor Magenta
            $shown0++
        }
    }
}
if ((Test-Path $h1Dump) -and (Test-Path $h2Dump)) {
    Write-Host "First differing lines between H1 and H2 plain-text GameSaver dumps:" -ForegroundColor Yellow
    $a = Get-Content $h1Dump
    $b = Get-Content $h2Dump
    $max = [Math]::Max($a.Length, $b.Length)
    $shown = 0
    for ($i = 0; $i -lt $max -and $shown -lt 30; $i++) {
        $la = if ($i -lt $a.Length) { $a[$i] } else { "<EOF>" }
        $lb = if ($i -lt $b.Length) { $b[$i] } else { "<EOF>" }
        if ($la -ne $lb) {
            Write-Host ("  line {0}: H1='{1}'  vs  H2='{2}'" -f ($i + 1), $la, $lb) -ForegroundColor Yellow
            $shown++
        }
    }
    if ($shown -eq 0) {
        Write-Host "  (Plain-text dumps are identical; check sidecarDiff or binary stream header above.)" -ForegroundColor Yellow
    }
}
exit 1
