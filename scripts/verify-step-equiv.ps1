param(
    [ValidateSet("64", "32")]
    [string]$Arch = "64",
    [int]$FixedSeed = 12345,
    [int]$Ticks = 300,
    [string]$Map = "maps/normal/l010;[demo]mission_1__-__Dividing_River.tmx",
    [switch]$Manual,
    [switch]$WithBackground,
    [int]$TimeoutSeconds = 90
)

$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "common.ps1")

$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$logDir = Join-Path $repoRoot "logs"
$launcher = Join-Path $PSScriptRoot "launch-tas.ps1"

if (-not (Test-Path $logDir)) {
    New-Item -ItemType Directory -Path $logDir -Force | Out-Null
}

$modes = @("step1", "1x", "10x")
$reports = @{}

Write-Host "=== Section 6.3 Step Equivalence Verification ($Ticks ticks, seed=$FixedSeed, $Arch-bit) ==="
if ($Manual) {
    Write-Host "MODE: Manual interactive launch."
    Write-Host "INSTRUCTIONS: For each of the 3 launches, click Singleplayer -> Campaign -> Mission 1,"
    Write-Host "then take your hands OFF the mouse and keyboard (do NOT pan camera or issue orders)."
} else {
    Write-Host "MODE: Hands-free automated verification (320x240 silent window, auto-loading $Map)."
}
Write-Host ""

foreach ($m in $modes) {
    $outFile = Join-Path $logDir "step-equiv-$m-$Arch.log"
    $dumpFile = "$outFile.dump.txt"
    foreach ($f in @($outFile, $dumpFile)) {
        if (Test-Path $f) { Remove-Item $f -Force }
    }
    Write-Host "--- Starting run for mode '$m' ---"
    $launchParams = @{
        Arch                = $Arch
        FixedSeed           = $FixedSeed
        AutoDismissBriefing = $true
        VerifyMode          = $m
        VerifyTicks         = $Ticks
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
        throw "Verification report not produced for mode '$m' at $outFile (JVM exit code $exitCode)"
    }
    $kv = Read-KeyValueReport -Path $outFile
    $reports[$m] = $kv
    Write-Host "Mode '$m': tick=$($kv['tick']) igtMs=$($kv['igtMs']) replayCs=$($kv['replayChecksum']) combinedSha256=$($kv['combinedSha256'])"
}

$baseline = $reports["step1"]
$baseDump = Join-Path $logDir "step-equiv-step1-$Arch.log.dump.txt"
$allMatch = $true
foreach ($m in @("1x", "10x")) {
    $cur = $reports[$m]
    if ($cur["combinedSha256"] -ne $baseline["combinedSha256"] -or $cur["saveSha256"] -ne $baseline["saveSha256"]) {
        Write-Host "FAIL: Mode '$m' diverged from 'step1'!" -ForegroundColor Red
        $curDump = Join-Path $logDir "step-equiv-$m-$Arch.log.dump.txt"
        if ((Test-Path $baseDump) -and (Test-Path $curDump)) {
            $a = Get-Content $baseDump
            $b = Get-Content $curDump
            $max = [Math]::Max($a.Length, $b.Length)
            $shown = 0
            for ($i = 0; $i -lt $max -and $shown -lt 20; $i++) {
                $la = if ($i -lt $a.Length) { $a[$i] } else { "<EOF>" }
                $lb = if ($i -lt $b.Length) { $b[$i] } else { "<EOF>" }
                if ($la -ne $lb) {
                    Write-Host ("  line {0}: step1='{1}'  vs  {2}='{3}'" -f ($i + 1), $la, $m, $lb) -ForegroundColor Yellow
                    $shown++
                }
            }
        }
        $allMatch = $false
    }
}

if ($allMatch) {
    Write-Host "PASS: step1, 1x, and 10x produced 100% identical GameSaver + sidecar SHA-256 hashes at tick $Ticks!" -ForegroundColor Green
    exit 0
} else {
    exit 1
}
