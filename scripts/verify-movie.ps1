param(
    [ValidateSet("64", "32")]
    [string]$Arch = "64",
    [int]$FixedSeed = 12345,
    [int]$SaveTick = 600,
    [int]$TargetTicks = 1200,
    [int]$CheckpointInterval = 600,
    [string]$Map = "maps/normal/l010;[demo]mission_1__-__Dividing_River.tmx",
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

$movieFile = Join-Path $logDir "verify-movie-$Arch.rwtas"
$branchedFile = "$movieFile.branched.rwtas"
$sameSessionMovie = Join-Path $logDir "verify-same-session-$Arch.rwtas"
$recReport = Join-Path $logDir "movie-record-$Arch.log"
$playReport = Join-Path $logDir "movie-playback-$Arch.log"
$branchReport = Join-Path $logDir "movie-branch-$Arch.log"
$sameSessionReport = Join-Path $logDir "movie-same-session-$Arch.log"

foreach ($f in @($movieFile, $branchedFile, $sameSessionMovie, $recReport, $playReport, $branchReport, $sameSessionReport)) {
    if (Test-Path $f) { Remove-Item $f -Force }
}

Write-Host "=== Phase 3 Movie Verification (Record -> Fresh Playback -> Branch -> Same-Session Replay, $Arch-bit) ==="
Write-Host "Map=$Map | Seed=$FixedSeed | TargetTicks=$TargetTicks | Checkpoints=every $CheckpointInterval ticks"
Write-Host ""

# 1. Record .rwtas movie with real multi-command burst + checkpoints
Write-Host "--- [1/4] Recording .rwtas movie ($Arch-bit) ---"
$recParams = @{
    Arch                     = $Arch
    Width                    = 320
    Height                   = 240
    FixedSeed                = $FixedSeed
    AutoLoadMap              = $Map
    AutoDismissBriefing      = $true
    MovieFile                = $movieFile
    VerifyMode               = "movie_record"
    VerifyTicks              = $TargetTicks
    VerifyCheckpointInterval = $CheckpointInterval
    VerifyOutput             = $recReport
    VerifyExit               = $true
    NoSound                  = $true
    TimeoutSeconds           = $TimeoutSeconds
}
if (-not $WithBackground) { $recParams["NoBackground"] = $true }
& $launcher @recParams
$rec = Read-KeyValueReport -Path $recReport
$endCpKey = "cp${TargetTicks}CombinedSha256"
Write-Host "Record  : passed=$($rec['passed']) cmds=$($rec['commandsRecorded']) units=$($rec['registeredUnits']) cp$SaveTick=$($rec["cp${SaveTick}CombinedSha256"]) cp$TargetTicks=$($rec[$endCpKey])"
if ($rec["passed"] -ne "true" -or -not (Test-Path $movieFile)) {
    throw "Phase 3 movie_record FAILED on $Arch-bit!"
}

# 2. Fresh JVM read-only PLAYBACK (NO -FixedSeed passed -> verifies seed restoration from .rwtas header!)
Write-Host "--- [2/4] Replaying .rwtas in fresh JVM (PLAYBACK, seed from header, $Arch-bit) ---"
$playParams = @{
    Arch                     = $Arch
    Width                    = 320
    Height                   = 240
    AutoLoadMap              = $Map
    AutoDismissBriefing      = $true
    MovieMode                = "playback"
    MovieFile                = $movieFile
    VerifyMode               = "movie_playback"
    VerifyTicks              = $TargetTicks
    VerifyCheckpointInterval = $CheckpointInterval
    VerifyOutput             = $playReport
    VerifyExit               = $true
    NoSound                  = $true
    TimeoutSeconds           = $TimeoutSeconds
}
if (-not $WithBackground) { $playParams["NoBackground"] = $true }
& $launcher @playParams
$play = Read-KeyValueReport -Path $playReport
Write-Host "Playback: passed=$($play['passed']) seed=$($play['seed']) played=$($play['commandsPlayed']) blocked=$($play['blockedPlayerCommands']) shifts=$($play['unitShiftWarnings']) cp$SaveTick=$($play["cp${SaveTick}CombinedSha256"]) cp$TargetTicks=$($play[$endCpKey])"

$cpKeys = @($rec.Keys | Where-Object { $_ -match '^cp\d+CombinedSha256$' } | Sort-Object { [int]($_ -replace '^cp(\d+)CombinedSha256$', '$1') })
$hashMatchOk = ($cpKeys.Count -gt 0)
if ($play["passed"] -ne "true") {
    Write-Host "FAIL: movie_playback reported failure (mismatch=$($play['checkpointMismatch']))!" -ForegroundColor Red
    $hashMatchOk = $false
}
foreach ($ck in $cpKeys) {
    $tNum = $ck -replace '^cp(\d+)CombinedSha256$', '$1'
    $sk = "cp${tNum}SaveSha256"
    if ($rec[$ck] -ne $play[$ck] -or $rec[$sk] -ne $play[$sk]) {
        Write-Host "FAIL: Tick $tNum checkpoint diverged between record and fresh playback!" -ForegroundColor Red
        Write-Host "  Record  : save=$($rec[$sk]) combined=$($rec[$ck])"
        Write-Host "  Playback: save=$($play[$sk]) combined=$($play[$ck])"
        $hashMatchOk = $false
    }
}
if ($rec["commandsRecorded"] -ne $play["commandsPlayed"]) {
    Write-Host "FAIL: Command count mismatch (recorded=$($rec['commandsRecorded']) vs played=$($play['commandsPlayed']))!" -ForegroundColor Red
    $hashMatchOk = $false
}
if (-not $hashMatchOk) {
    exit 1
}
Write-Host "Verified $($cpKeys.Count) checkpoint(s) bit-exact between record and fresh playback."

# 3. Fresh JVM Savestate Consistency WITH Active Commands + READ_WRITE Branching & Rerecord Verification
Write-Host "--- [3/4] Verifying savestate + PLAYBACK parity & READ_WRITE branching ($Arch-bit) ---"
$branchParams = @{
    Arch                = $Arch
    Width               = 320
    Height              = 240
    AutoLoadMap         = $Map
    AutoDismissBriefing = $true
    MovieMode           = "playback"
    MovieFile           = $movieFile
    VerifyMode          = "movie_branch"
    VerifySaveTick      = $SaveTick
    VerifyTicks         = $TargetTicks
    VerifyOutput        = $branchReport
    VerifyExit          = $true
    NoSound             = $true
    TimeoutSeconds      = $TimeoutSeconds
}
if (-not $WithBackground) { $branchParams["NoBackground"] = $true }
& $launcher @branchParams
$br = Read-KeyValueReport -Path $branchReport
Write-Host "Branch  : passed=$($br['passed']) H0=$($br['h0SaveMatch']) H1==H2=$($br['h1h2CombinedMatch']) sidecar=$($br['sidecarDiff']) playPreserve=$($br['playbackReloadPreservedMovie']) rwTruncRR=$($br['rwReloadTruncatedAndIncremented']) H3!=H1=$($br['h3DivergedFromH1']) branchedRR=$($br['branchedRerecords'])"

if ($br["passed"] -ne "true" -or $br["h0SaveMatch"] -ne "true" -or $br["h1CombinedSha256"] -ne $rec[$endCpKey]) {
    Write-Host "FAIL: Phase 3 movie_branch FAILED on $Arch-bit!" -ForegroundColor Red
    exit 1
}

# 4. Same-Session Record -> Immediate Replay (random seed, T0 anchor Shift+Backspace, in-JVM Restart, Shift+F11 disk reload)
Write-Host "--- [4/4] Verifying same-session Record -> Immediate Replay (T0 anchor + in-JVM Restart + Disk Reload, $Arch-bit) ---"
$ssParams = @{
    Arch                = $Arch
    Width               = 320
    Height              = 240
    AutoLoadMap         = $Map
    AutoDismissBriefing = $true
    MovieMode           = "record"
    MovieFile           = $sameSessionMovie
    VerifyMode          = "movie_same_session"
    VerifySaveTick      = $SaveTick
    VerifyTicks         = $TargetTicks
    VerifyOutput        = $sameSessionReport
    VerifyExit          = $true
    NoSound             = $true
    TimeoutSeconds      = $TimeoutSeconds
}
if (-not $WithBackground) { $ssParams["NoBackground"] = $true }
& $launcher @ssParams
$ss = Read-KeyValueReport -Path $sameSessionReport
Write-Host "SameSess: passed=$($ss['passed']) seed=$($ss['recordedSeed']) anchor=$($ss['anchorMatch']) restart=$($ss['restartMatch']) diskReload=$($ss['diskReloadMatch'])"

if ($ss["passed"] -ne "true") {
    Write-Host "FAIL: Phase 3 movie_same_session FAILED on $Arch-bit (anchorSidecar=$($ss['anchorSidecarDiff']) restartSidecar=$($ss['restartSidecarDiff']))!" -ForegroundColor Red
    exit 1
}

Write-Host "PASS: Phase 3 .rwtas Record == Fresh Playback ($($cpKeys.Count) checkpoints up to T$TargetTicks) == Savestate Replay (H0 & H1==H2) + Branching + Same-Session Replay verified ($Arch-bit)!" -ForegroundColor Green
exit 0
