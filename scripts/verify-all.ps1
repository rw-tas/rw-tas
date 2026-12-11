param(
    [switch]$SkipBuild,
    [ValidateSet("both", "64", "32")]
    [string]$Arches = "both",
    [int]$FixedSeed = 12345,
    [int]$StepTicks = 300,
    [int]$SaveTick = 600,
    [int]$SavestateTargetTicks = 1200,
    [string]$Map = "maps/normal/l010;[demo]mission_1__-__Dividing_River.tmx",
    [switch]$WithBackground
)

$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "common.ps1")
$sw = [System.Diagnostics.Stopwatch]::StartNew()

$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$logDir = Join-Path $repoRoot "logs"
$stepScript = Join-Path $PSScriptRoot "verify-step-equiv.ps1"
$saveScript = Join-Path $PSScriptRoot "verify-savestate.ps1"
$movieScript = Join-Path $PSScriptRoot "verify-movie.ps1"
$vanillaScript = Join-Path $PSScriptRoot "verify-vanilla-replay.ps1"
$ipcScript = Join-Path $PSScriptRoot "verify-ipc.ps1"

Write-Host "========================================================================"
Write-Host " RW-TAS Automated Full Verification Suite (Hands-Free)"
Write-Host " Map=$Map | Seed=$FixedSeed | Arches=$Arches"
Write-Host "========================================================================"

if (-not $SkipBuild) {
    if (Test-Path "C:\Program Files\Java\jdk-17") {
        $env:JAVA_HOME = "C:\Program Files\Java\jdk-17"
    }
    Write-Host ""
    Write-Host "[1/6] Running Gradle build, shadowJar, JUnit/CheckClassAdapter & Python companion tests..."
    Push-Location $repoRoot
    try {
        & ".\gradlew.bat" build --console=plain
        if ($LASTEXITCODE -ne 0) {
            throw "Gradle build/tests failed with exit code $LASTEXITCODE"
        }
        $venvPy = Join-Path $repoRoot ".venv\Scripts\python.exe"
        if (Test-Path $venvPy) {
            & $venvPy -m unittest discover -s companion\tests -v
            if ($LASTEXITCODE -ne 0) {
                throw "Python companion unit tests failed with exit code $LASTEXITCODE"
            }
        }
    } finally {
        Pop-Location
    }
}

$archList = if ($Arches -eq "both") { @("64", "32") } else { @($Arches) }
$stepReports = @{}
$saveReports = @{}
$movieReports = @{}
$vanillaReports = @{}

Write-Host ""
Write-Host "[2/6] Running Section 6.3 Step Equivalence ($($archList -join ', ')-bit)..."
foreach ($a in $archList) {
    $params = @{
        Arch      = $a
        FixedSeed = $FixedSeed
        Ticks     = $StepTicks
        Map       = $Map
    }
    if ($WithBackground) { $params["WithBackground"] = $true }
    & $stepScript @params
    if ($LASTEXITCODE -ne 0) {
        throw "Section 6.3 Step Equivalence FAILED on $a-bit (exit code $LASTEXITCODE)"
    }
    $stepReports[$a] = Read-KeyValueReport -Path (Join-Path $logDir "step-equiv-step1-$a.log")
}

Write-Host ""
Write-Host "[3/6] Running Section 6.2 Savestate Consistency ($($archList -join ', ')-bit)..."
foreach ($a in $archList) {
    $params = @{
        Arch        = $a
        FixedSeed   = $FixedSeed
        SaveTick    = $SaveTick
        TargetTicks = $SavestateTargetTicks
        Map         = $Map
    }
    if ($WithBackground) { $params["WithBackground"] = $true }
    & $saveScript @params
    if ($LASTEXITCODE -ne 0) {
        throw "Section 6.2 Savestate Consistency FAILED on $a-bit (exit code $LASTEXITCODE)"
    }
    $saveReports[$a] = Read-KeyValueReport -Path (Join-Path $logDir "savestate-$a.log")
}

Write-Host ""
Write-Host "[4/6] Running Phase 3 / Section 6.1 .rwtas Record, Playback & Branching ($($archList -join ', ')-bit)..."
foreach ($a in $archList) {
    $params = @{
        Arch        = $a
        FixedSeed   = $FixedSeed
        SaveTick    = $SaveTick
        TargetTicks = $SavestateTargetTicks
        Map         = $Map
    }
    if ($WithBackground) { $params["WithBackground"] = $true }
    & $movieScript @params
    if ($LASTEXITCODE -ne 0) {
        throw "Phase 3 Movie Record/Playback/Branch FAILED on $a-bit (exit code $LASTEXITCODE)"
    }
    $movieReports[$a] = Read-KeyValueReport -Path (Join-Path $logDir "movie-playback-$a.log")
}

Write-Host ""
Write-Host "[5/6] Running Phase 4 / Section 6.4 Native .replay Export & Unmodified Vanilla Verification ($($archList -join ', ')-bit)..."
foreach ($a in $archList) {
    & $vanillaScript -Arch $a -FixedSeed $FixedSeed -Scenario "all" -M1Ticks $SavestateTargetTicks
    if ($LASTEXITCODE -ne 0) {
        throw "Phase 4 Vanilla .replay Verification FAILED on $a-bit (exit code $LASTEXITCODE)"
    }
    $vanillaReports[$a] = Read-KeyValueReport -Path (Join-Path $logDir "vanilla-verify-$a.log")
}

Write-Host ""
Write-Host "[6/6] Running Phase 5 Live WebSocket IPC, Memory Watch & Scripting Verification ($($archList -join ', ')-bit)..."
foreach ($a in $archList) {
    $ipcPort = if ($a -eq "64") { 43985 } else { 43986 }
    & $ipcScript -Arch $a -FixedSeed $FixedSeed -IpcPort $ipcPort -Map $Map
    if ($LASTEXITCODE -ne 0) {
        throw "Phase 5 Live IPC Verification FAILED on $a-bit (exit code $LASTEXITCODE)"
    }
}

$crossArchOk = $true
if ($Arches -eq "both") {
    Write-Host ""
    Write-Host "--- Cross-Architecture Parity Check (64-bit vs 32-bit) ---"
    $s64 = $stepReports["64"]
    $s32 = $stepReports["32"]
    if ($s64["saveSha256"] -ne $s32["saveSha256"] -or $s64["combinedSha256"] -ne $s32["combinedSha256"]) {
        Write-Host "FAIL: Step Equivalence 64-bit vs 32-bit hash mismatch!" -ForegroundColor Red
        Write-Host "  64-bit: save=$($s64['saveSha256']) combined=$($s64['combinedSha256'])"
        Write-Host "  32-bit: save=$($s32['saveSha256']) combined=$($s32['combinedSha256'])"
        $crossArchOk = $false
    } else {
        Write-Host "PASS: Step Equivalence 64-bit == 32-bit (combined=$($s64['combinedSha256']))" -ForegroundColor Green
    }

    $v64 = $saveReports["64"]
    $v32 = $saveReports["32"]
    if ($v64["h0BeforeSaveSha256"] -ne $v32["h0BeforeSaveSha256"] `
        -or $v64["h1SaveSha256"] -ne $v32["h1SaveSha256"] `
        -or $v64["h1CombinedSha256"] -ne $v32["h1CombinedSha256"]) {
        Write-Host "FAIL: Savestate Consistency 64-bit vs 32-bit hash mismatch!" -ForegroundColor Red
        Write-Host "  64-bit: h0=$($v64['h0BeforeSaveSha256']) h1Save=$($v64['h1SaveSha256']) h1Combined=$($v64['h1CombinedSha256'])"
        Write-Host "  32-bit: h0=$($v32['h0BeforeSaveSha256']) h1Save=$($v32['h1SaveSha256']) h1Combined=$($v32['h1CombinedSha256'])"
        $crossArchOk = $false
    } else {
        Write-Host "PASS: Savestate Consistency 64-bit == 32-bit (h1Combined=$($v64['h1CombinedSha256']))" -ForegroundColor Green
    }

    $m64 = $movieReports["64"]
    $m32 = $movieReports["32"]
    $cpSaveKey = "cp${SaveTick}CombinedSha256"
    $cpEndCombKey = "cp${SavestateTargetTicks}CombinedSha256"
    $cpEndSaveKey = "cp${SavestateTargetTicks}SaveSha256"
    if ($m64[$cpSaveKey] -ne $m32[$cpSaveKey] `
        -or $m64[$cpEndCombKey] -ne $m32[$cpEndCombKey] `
        -or $m64[$cpEndSaveKey] -ne $m32[$cpEndSaveKey]) {
        Write-Host "FAIL: Phase 3 Movie Playback 64-bit vs 32-bit hash mismatch!" -ForegroundColor Red
        Write-Host "  64-bit: cp$SaveTick=$($m64[$cpSaveKey]) cp$SavestateTargetTicks=$($m64[$cpEndCombKey])"
        Write-Host "  32-bit: cp$SaveTick=$($m32[$cpSaveKey]) cp$SavestateTargetTicks=$($m32[$cpEndCombKey])"
        $crossArchOk = $false
    } else {
        Write-Host "PASS: Phase 3 Movie Playback 64-bit == 32-bit (cp$SaveTick=$($m64[$cpSaveKey]) cp$SavestateTargetTicks=$($m64[$cpEndCombKey]))" -ForegroundColor Green
    }
    if ($m64[$cpEndCombKey] -eq $v64["h1CombinedSha256"]) {
        Write-Host "FAIL: Phase 3 Movie produced identical hash to no-command savestate run (commands had no effect)!" -ForegroundColor Red
        $crossArchOk = $false
    } else {
        Write-Host "PASS: Phase 3 Movie commands demonstrably altered match state vs no-command baseline!" -ForegroundColor Green
    }

    $r64 = $vanillaReports["64"]
    $r32 = $vanillaReports["32"]
    if ($r64["m1FinalChecksum"] -ne $r32["m1FinalChecksum"] `
        -or $r64["m1Commands"] -ne $r32["m1Commands"] `
        -or $r64["neutralFinalChecksum"] -ne $r32["neutralFinalChecksum"] `
        -or $r64["neutralCaptured"] -ne $r32["neutralCaptured"] `
        -or $r64["victoryTick"] -ne $r32["victoryTick"] `
        -or $r64["victoryFinalChecksum"] -ne $r32["victoryFinalChecksum"] `
        -or $r64["victoryCommands"] -ne $r32["victoryCommands"]) {
        Write-Host "FAIL: Phase 4 Vanilla .replay 64-bit vs 32-bit parity mismatch!" -ForegroundColor Red
        Write-Host "  64-bit: m1Cs=$($r64['m1FinalChecksum']) neutralCs=$($r64['neutralFinalChecksum']) vicTick=$($r64['victoryTick']) vicCs=$($r64['victoryFinalChecksum'])"
        Write-Host "  32-bit: m1Cs=$($r32['m1FinalChecksum']) neutralCs=$($r32['neutralFinalChecksum']) vicTick=$($r32['victoryTick']) vicCs=$($r32['victoryFinalChecksum'])"
        $crossArchOk = $false
    } else {
        Write-Host "PASS: Phase 4 Vanilla .replay 64-bit == 32-bit (m1Cs=$($r64['m1FinalChecksum']) neutralCs=$($r64['neutralFinalChecksum']) vicTick=$($r64['victoryTick']) vicCs=$($r64['victoryFinalChecksum']))" -ForegroundColor Green
    }
}

$sw.Stop()
Write-Host ""
Write-Host "========================================================================"
if ($crossArchOk) {
    Write-Host (" ALL VERIFICATION CHECKS PASSED in {0:N1}s!" -f $sw.Elapsed.TotalSeconds) -ForegroundColor Green
    Write-Host "========================================================================"
    exit 0
} else {
    Write-Host (" VERIFICATION FAILED (cross-arch parity mismatch) after {0:N1}s!" -f $sw.Elapsed.TotalSeconds) -ForegroundColor Red
    Write-Host "========================================================================"
    exit 1
}
