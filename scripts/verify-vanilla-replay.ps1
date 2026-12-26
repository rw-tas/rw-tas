param(
    [ValidateSet("64", "32")]
    [string]$Arch = "64",
    [int]$FixedSeed = 12345,
    [ValidateSet("all", "m1", "neutral", "victory")]
    [string]$Scenario = "all",
    [int]$M1Ticks = 1200,
    [int]$NeutralTicks = 1800,
    [int]$VictoryMaxTicks = 18000,
    [int]$TimeoutSeconds = 120,
    [string]$SteamRwDir = "C:\Program Files (x86)\Steam\steamapps\common\Rusted Warfare",
    [string]$ReplayFile = "",
    [int]$ExpectedEndTick = -1,
    [int]$ExpectedCommands = -1,
    [string]$ExpectObjectivePattern = ""
)

$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "common.ps1")

$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$logDir = Join-Path $repoRoot "logs"
$launcher = Join-Path $PSScriptRoot "launch-tas.ps1"

if (-not (Test-Path $logDir)) {
    New-Item -ItemType Directory -Path $logDir -Force | Out-Null
}
$javaExe = Get-RwJavaExecutable -Arch $Arch -SteamRwDir $SteamRwDir

function Get-FreeTcpPort {
    $listener = New-Object System.Net.Sockets.TcpListener([System.Net.IPAddress]::Loopback, 0)
    $listener.Start()
    $port = ([System.Net.IPEndPoint]$listener.LocalEndpoint).Port
    $listener.Stop()
    return $port
}

function Send-DebugCommand([System.Net.Sockets.NetworkStream]$stream, [string]$command, [int]$readTimeoutMs = 10000) {
    $stream.ReadTimeout = $readTimeoutMs
    $bytes = [System.Text.Encoding]::UTF8.GetBytes($command + "`n")
    $stream.Write($bytes, 0, $bytes.Length)
    $stream.Flush()

    $buf = New-Object byte[] 4096
    $sb = New-Object System.Text.StringBuilder
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    while ($sw.ElapsedMilliseconds -lt $readTimeoutMs) {
        if ($stream.DataAvailable) {
            $n = $stream.Read($buf, 0, $buf.Length)
            if ($n -le 0) { break }
            $chunk = [System.Text.Encoding]::UTF8.GetString($buf, 0, $n)
            [void]$sb.Append($chunk)
            # Drain any immediate trailing bytes (e.g., \0 terminator on function calls)
            Start-Sleep -Milliseconds 30
            while ($stream.DataAvailable) {
                $n2 = $stream.Read($buf, 0, $buf.Length)
                if ($n2 -le 0) { break }
                [void]$sb.Append([System.Text.Encoding]::UTF8.GetString($buf, 0, $n2))
            }
            break
        }
        Start-Sleep -Milliseconds 20
    }
    return $sb.ToString().Trim([char]0, [char]13, [char]10, ' ')
}

function Initialize-VanillaWorkDir([string]$workDir, [string]$replaySourceFile) {
    if (-not (Test-Path $workDir)) {
        New-Item -ItemType Directory -Path $workDir -Force | Out-Null
    }
    foreach ($sub in @("assets", "font", "res")) {
        $link = Join-Path $workDir $sub
        $target = Join-Path $SteamRwDir $sub
        if (-not (Test-Path $link)) {
            if (-not (Test-Path $target)) {
                throw "Expected Steam read-only resource folder missing: $target"
            }
            New-Item -ItemType Junction -Path $link -Target $target | Out-Null
        }
    }
    $replaysDir = Join-Path $workDir "replays"
    $savesDir = Join-Path $workDir "saves"
    if (-not (Test-Path $replaysDir)) { New-Item -ItemType Directory -Path $replaysDir -Force | Out-Null }
    if (-not (Test-Path $savesDir)) { New-Item -ItemType Directory -Path $savesDir -Force | Out-Null }

    # Always reset sandboxed preferences.ini so a prior failed run can never trigger RW's Safe Mode popup.
    $prefsFile = Join-Path $workDir "preferences.ini"
    if (Test-Path $prefsFile) { Remove-Item -LiteralPath $prefsFile -Force }

    $stagedReplay = Join-Path $replaysDir "verify.replay"
    Copy-Item -LiteralPath $replaySourceFile -Destination $stagedReplay -Force
    return $stagedReplay
}

function Invoke-VanillaReplayPlayback(
    [string]$scenarioTag,
    [string]$replayFile,
    [hashtable]$exportReport = $null,
    [string]$ObjectivePattern = "",
    [int]$ExpectedEndTickOverride = -1,
    [int]$ExpectedCommandsOverride = -1
) {
    $workDir = Join-Path $logDir "vanilla-workdir-$Arch"
    $vanillaLog = Join-Path $logDir "vanilla-playback-$scenarioTag-$Arch.log"
    if (Test-Path $vanillaLog) { Remove-Item -LiteralPath $vanillaLog -Force }

    $null = Initialize-VanillaWorkDir -workDir $workDir -replaySourceFile $replayFile
    $steamBefore = Get-SteamDirectorySnapshot -Directory $SteamRwDir
    $port = Get-FreeTcpPort

    $cp = (Join-Path $SteamRwDir "game-lib.jar") + ";" + (Join-Path $SteamRwDir "libs\*")
    $jvmArgs = New-Object System.Collections.Generic.List[string]
    if ($Arch -eq "32") {
        $jvmArgs.Add("-Djava.net.preferIPv4Stack=true")
        $jvmArgs.Add("-Xmx700M")
    } else {
        $jvmArgs.Add("-Xmx1500M")
    }
    $jvmArgs.Add("-Dfile.encoding=UTF-8")
    $jvmArgs.Add("-Djava.library.path=$SteamRwDir")
    # CRITICAL: NO -javaagent! 100% unmodified vanilla Steam game-lib.jar!
    $jvmArgs.Add("-cp")
    $jvmArgs.Add($cp)
    $jvmArgs.Add("com.corrodinggames.rts.java.Main")
    $jvmArgs.Add("-width")
    $jvmArgs.Add("320")
    $jvmArgs.Add("-height")
    $jvmArgs.Add("240")
    $jvmArgs.Add("-nosound")
    $jvmArgs.Add("-nomusic")
    # Do NOT pass -nobackground to vanilla RW: the main-menu background map initializes engine.bs
    # (playerTeam) before loadReplay(), which Campaign .tmx 'showFog' tiles expect on initial load.
    $jvmArgs.Add("-log")
    $jvmArgs.Add($vanillaLog)
    $jvmArgs.Add("-debug")
    $jvmArgs.Add("${port}:1")

    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $javaExe
    $psi.WorkingDirectory = $workDir
    $psi.UseShellExecute = $false
    $psi.Arguments = Format-ProcessArgumentList -Arguments $jvmArgs.ToArray()
    $psi.EnvironmentVariables["PATH"] = $SteamRwDir + ";" + $env:PATH

    Write-Host "  [Vanilla $Arch-bit] Launching unmodified Steam RW (NO -javaagent, debug port $port)..."
    $proc = [System.Diagnostics.Process]::Start($psi)
    $tcp = $null

    try {
        # 1. Connect to vanilla debug TCP socket and wait for ScriptEngine readiness
        $connectDeadline = [DateTime]::UtcNow.AddSeconds(30)
        $connected = $false
        while ([DateTime]::UtcNow -lt $connectDeadline) {
            if ($proc.HasExited) {
                throw "Vanilla RW exited prematurely (code=$($proc.ExitCode)) before debug socket accepted connections."
            }
            try {
                $tcp = New-Object System.Net.Sockets.TcpClient
                $tcp.Connect([System.Net.IPAddress]::Loopback, $port)
                $connected = $true
                break
            } catch {
                if ($tcp) {
                    try {
                        $tcp.Close()
                    } catch {
                        Write-Verbose "Ignoring TCP close error during retry: $_"
                    }
                    $tcp = $null
                }
                Start-Sleep -Milliseconds 200
            }
        }
        if (-not $connected) {
            throw "Timed out connecting to vanilla RW debug socket on port $port."
        }

        $stream = $tcp.GetStream()
        $pong = Send-DebugCommand -stream $stream -command "ping" -readTimeoutMs 15000
        if ($pong -ne "pong") {
            throw "Unexpected ping response from vanilla RW debug socket: '$pong'"
        }

        # Wait until Slick2D/libRocket finishes full game init and renders at least one menu frame
        # (sending loadReplay before the first render frame leaves libRocket's Graphics reference null).
        $initDeadline = [DateTime]::UtcNow.AddSeconds(30)
        while ([DateTime]::UtcNow -lt $initDeadline) {
            if ($proc.HasExited) {
                throw "Vanilla RW exited prematurely during startup (code=$($proc.ExitCode))."
            }
            if (Test-Path $vanillaLog) {
                $fs = $null; $sr = $null
                try {
                    $fs = New-Object System.IO.FileStream($vanillaLog, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, [System.IO.FileShare]::ReadWrite)
                    $sr = New-Object System.IO.StreamReader($fs)
                    if ($sr.ReadToEnd() -match 'Game init finished') {
                        break
                    }
                } finally {
                    if ($sr) { $sr.Close() }
                    if ($fs) { $fs.Close() }
                }
            }
            Start-Sleep -Milliseconds 150
        }
        Start-Sleep -Milliseconds 600
        $null = Send-DebugCommand -stream $stream -command "script closePopup()" -readTimeoutMs 5000
        $loadRes = Send-DebugCommand -stream $stream -command "script loadReplay('verify.replay')" -readTimeoutMs 20000
        Write-Host "  [Vanilla $Arch-bit] loadReplay -> $loadRes"
        $speedRes = Send-DebugCommand -stream $stream -command 'script debug.overrideDeltaSpeed(10.0)' -readTimeoutMs 10000
        Write-Host "  [Vanilla $Arch-bit] overrideDeltaSpeed(10.0) -> $speedRes"

        # 2. Poll vanilla log for positive replay completion ("end of replay block found")
        $playDeadline = [DateTime]::UtcNow.AddSeconds($TimeoutSeconds)
        $ended = $false
        while ([DateTime]::UtcNow -lt $playDeadline) {
            if ($proc.HasExited) {
                break
            }
            if (Test-Path $vanillaLog) {
                # Open with ReadWrite FileShare so we never lock RW's PrintStream
                $fs = $null
                $sr = $null
                try {
                    $fs = New-Object System.IO.FileStream($vanillaLog, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, [System.IO.FileShare]::ReadWrite)
                    $sr = New-Object System.IO.StreamReader($fs)
                    $text = $sr.ReadToEnd()
                    if ($text -match 'end of replay block found' -and $text -match 'number of replay commands issued:') {
                        $ended = $true
                        break
                    }
                    if ($text -match 'Cannot load replay:' -or $text -match 'Replay ended \(unexpected\)') {
                        break
                    }
                } finally {
                    if ($sr) { $sr.Close() }
                    if ($fs) { $fs.Close() }
                }
            }
            Start-Sleep -Milliseconds 250
        }
        if (-not $ended) {
            Write-Host "  [Vanilla $Arch-bit] Playback wait ended before completion marker; validating log output..." -ForegroundColor Yellow
        }

        # 3. Clean exit
        try {
            $null = Send-DebugCommand -stream $stream -command 'script exit()' -readTimeoutMs 3000
        } catch {
            Write-Verbose "Ignoring debug socket exit() error: $_"
        }
        if (-not $proc.WaitForExit(5000)) {
            try {
                $proc.Kill()
            } catch {
                Write-Verbose "Ignoring process kill error after exit timeout: $_"
            }
            $null = $proc.WaitForExit(3000)
        }
    } finally {
        if ($tcp) {
            try {
                $tcp.Close()
            } catch {
                Write-Verbose "Ignoring TCP close error during cleanup: $_"
            }
        }
        if ($proc -and -not $proc.HasExited) {
            try {
                $proc.Kill()
            } catch {
                Write-Verbose "Ignoring process kill error during cleanup: $_"
            }
            $null = $proc.WaitForExit(3000)
        }
        Assert-NoHangingRwProcess -KillIfFound
    }

    # 4. Assert Steam directory stayed 100% read-only
    $steamAfter = Get-SteamDirectorySnapshot -Directory $SteamRwDir
    Assert-SteamDirectoryUnchanged -Before $steamBefore -After $steamAfter

    # 5. Strictly validate positive vanilla replay playback markers (Autonomous Rule #2!)
    if (-not (Test-Path $vanillaLog)) {
        throw "Vanilla RW log file missing: $vanillaLog"
    }
    $logText = [System.IO.File]::ReadAllText($vanillaLog)
    $hasReport = $null -ne $exportReport
    $expectedCmds = if ($ExpectedCommandsOverride -ge 0) {
        $ExpectedCommandsOverride
    } elseif ($hasReport -and $exportReport.ContainsKey("exportedCommands")) {
        [int]$exportReport["exportedCommands"]
    } else {
        -1
    }
    $expectedEndTick = if ($ExpectedEndTickOverride -ge 0) {
        $ExpectedEndTickOverride
    } elseif ($hasReport -and $exportReport.ContainsKey("exportedEndTick")) {
        [int]$exportReport["exportedEndTick"]
    } else {
        -1
    }
    $expectedCsCount = if ($hasReport -and $exportReport.ContainsKey("exportedChecksums")) {
        [int]$exportReport["exportedChecksums"]
    } else {
        1
    }

    $errors = New-Object System.Collections.Generic.List[string]
    if ($logText -notmatch 'Loading save from version:\s*96') {
        $errors.Add("Missing positive marker: 'Loading save from version: 96'")
    }
    if ($logText -notmatch 'Loading replay initial save') {
        $errors.Add("Missing positive marker: 'Loading replay initial save'")
    }
    if ($logText -notmatch 'Using game rules from save') {
        $errors.Add("Missing positive marker: 'Using game rules from save' (gameSetup not read / ba.O=false!)")
    }
    if ($logText -match 'No game setup read') {
        $errors.Add("Found forbidden marker: 'No game setup read'")
    }
    if ($logText -notmatch 'Starting frame:\s*0') {
        $errors.Add("Missing positive marker: 'Starting frame: 0'")
    }

    $csMatches = [regex]::Matches($logText, 'checksum: checksums are matching frameNumber:(\d+)')
    if ($csMatches.Count -lt 1) {
        $errors.Add("Zero positive 'checksum: checksums are matching' confirmations in vanilla log!")
    } elseif ($csMatches.Count -lt $expectedCsCount) {
        $errors.Add("Matched checksum count ($($csMatches.Count)) < expected checksum blocks ($expectedCsCount)")
    }
    $lastMatchedFrame = if ($csMatches.Count -gt 0) { [int]$csMatches[$csMatches.Count - 1].Groups[1].Value } else { -1 }
    if ($expectedEndTick -ge 0 -and $lastMatchedFrame -ne $expectedEndTick) {
        $errors.Add("Final matched checksum frame ($lastMatchedFrame) != expectedEndTick ($expectedEndTick)")
    }

    if ($logText -match "checksum: checksums don't match") {
        $errors.Add("DESYNC DETECTED: vanilla log reported checksums don't match (ba.l > 0)!")
    }
    if ($logText -match 'This replay might be out of sync') {
        $errors.Add("DESYNC DETECTED: vanilla log reported 'This replay might be out of sync'!")
    }
    if ($logText -match 'Replay ended \(unexpected\)') {
        $errors.Add("ERROR: vanilla replay ended unexpectedly!")
    }
    if ($logText -match 'skipping command') {
        $errors.Add("ERROR: vanilla replay skipped one or more commands due to frame mismatch!")
    }
    if ($logText -match 'Cannot load replay:') {
        $errors.Add("ERROR: vanilla client refused to load replay!")
    }
    if ($logText -match 'Unknown command block:') {
        $errors.Add("ERROR: vanilla client encountered unknown replay block!")
    }
    if ($logText -notmatch 'end of replay block found') {
        $errors.Add("Missing positive completion marker: 'end of replay block found'")
    }

    $issuedMatch = [regex]::Match($logText, 'number of replay commands issued:(\d+)')
    $issuedCount = if ($issuedMatch.Success) { [int]$issuedMatch.Groups[1].Value } else { -1 }
    if (-not $issuedMatch.Success) {
        $errors.Add("Missing positive marker: 'number of replay commands issued:<N>'")
    } elseif ($expectedCmds -ge 0) {
        if ($issuedCount -le 0 -or $issuedCount -ne $expectedCmds) {
            $errors.Add("Vanilla issued command count ($issuedCount) != expectedCommands ($expectedCmds)")
        }
    } elseif ($issuedCount -le 0) {
        $errors.Add("Vanilla issued command count ($issuedCount) <= 0")
    }

    $objectiveMet = $false
    if ($ObjectivePattern -ne "") {
        if ($logText -match $ObjectivePattern) {
            $objectiveMet = $true
        } else {
            $errors.Add("Victory verification failed in vanilla playback: missing positive objective marker matching '$ObjectivePattern'")
        }
    }

    if ($errors.Count -gt 0) {
        Write-Host "FAIL [$scenarioTag / $Arch-bit]: Vanilla playback verification failed!" -ForegroundColor Red
        foreach ($e in $errors) {
            Write-Host "  - $e" -ForegroundColor Red
        }
        Write-Host "  Log file: $vanillaLog" -ForegroundColor Yellow
        throw "Vanilla replay verification failed for $scenarioTag ($Arch-bit): $($errors[0])"
    }

    $csSummary = if ($hasReport) { "$($csMatches.Count)/$expectedCsCount" } else { "$($csMatches.Count)" }
    Write-Host "  PASS [$scenarioTag / $Arch-bit]: vanilla confirmed load+progress+end | frames=0->$lastMatchedFrame | cmds=$issuedCount | csMatched=$csSummary | desyncs=0 | objectiveMet=$objectiveMet | steamReadOnly=OK" -ForegroundColor Green
    return @{
        matchedChecksums = $csMatches.Count
        lastMatchedFrame = $lastMatchedFrame
        issuedCommands   = $issuedCount
        objectiveMet     = $objectiveMet
        vanillaLog       = $vanillaLog
    }
}

Assert-NoHangingRwProcess -KillIfFound

if ($ReplayFile -ne "") {
    $resolvedReplay = (Resolve-Path -LiteralPath $ReplayFile).Path
    $rawTag = [System.IO.Path]::GetFileNameWithoutExtension($resolvedReplay)
    $safeTag = ($rawTag -replace '[^A-Za-z0-9._-]', '_')
    if (-not $safeTag) { $safeTag = "custom" }

    Write-Host "========================================================================"
    Write-Host " Standalone Vanilla .replay Verification ($Arch-bit)"
    Write-Host " ReplayFile=$resolvedReplay"
    if ($ExpectedEndTick -ge 0) { Write-Host " ExpectedEndTick=$ExpectedEndTick" }
    if ($ExpectedCommands -ge 0) { Write-Host " ExpectedCommands=$ExpectedCommands" }
    Write-Host "========================================================================"

    $van = Invoke-VanillaReplayPlayback `
        -scenarioTag $safeTag `
        -replayFile $resolvedReplay `
        -exportReport $null `
        -ObjectivePattern $ExpectObjectivePattern `
        -ExpectedEndTickOverride $ExpectedEndTick `
        -ExpectedCommandsOverride $ExpectedCommands
    Write-Host ""
    Write-Host "PASS: Standalone Vanilla .replay Verification ($safeTag, $Arch-bit, frames=0->$($van['lastMatchedFrame']), cmds=$($van['issuedCommands'])) PASSED with zero desyncs!" -ForegroundColor Green
    exit 0
}

Write-Host "========================================================================"
Write-Host " Phase 4 Vanilla .replay Export & Unmodified Steam Verification ($Arch-bit)"
Write-Host " Scenario=$Scenario | Seed=$FixedSeed"
Write-Host "========================================================================"

$summaryLines = New-Object System.Collections.Generic.List[string]
$summaryLines.Add("arch=$Arch")
$summaryLines.Add("seed=$FixedSeed")

# ------------------------------------------------------------------------------
# Scenario 1: Mission 1 Active Commands (1200 ticks)
# ------------------------------------------------------------------------------
if ($Scenario -eq "all" -or $Scenario -eq "m1") {
    Write-Host ""
    Write-Host "--- [Scenario 1] Mission 1 Active Commands (.rwtas -> .replay -> Vanilla, $Arch-bit) ---"
    $m1Map = "maps/normal/l010;[demo]mission_1__-__Dividing_River.tmx"
    $m1Movie = Join-Path $logDir "verify-movie-$Arch.rwtas"
    $m1Replay = Join-Path $logDir "verify-vanilla-m1-$Arch.replay"
    $m1Report = Join-Path $logDir "replay-export-m1-$Arch.log"
    foreach ($f in @($m1Replay, $m1Report)) { if (Test-Path $f) { Remove-Item -LiteralPath $f -Force } }

    if (-not (Test-Path $m1Movie)) {
        Write-Host "  Recording fresh Mission 1 .rwtas movie first..."
        $recReport = Join-Path $logDir "movie-record-for-replay-$Arch.log"
        & $launcher -Arch $Arch -Width 320 -Height 240 -FixedSeed $FixedSeed -AutoLoadMap $m1Map `
            -AutoDismissBriefing -MovieFile $m1Movie -VerifyMode "movie_record" -VerifyTicks $M1Ticks `
            -VerifyOutput $recReport -VerifyExit -NoSound -NoBackground -TimeoutSeconds $TimeoutSeconds
        if ($LASTEXITCODE -ne 0) {
            Assert-NoHangingRwProcess -KillIfFound
            throw "Failed to record Mission 1 .rwtas movie on $Arch-bit"
        }
    }

    & $launcher -Arch $Arch -Width 320 -Height 240 -AutoLoadMap $m1Map -AutoDismissBriefing `
        -MovieMode "playback" -MovieFile $m1Movie -ExportReplay $m1Replay -ExportEndTick $M1Ticks `
        -VerifyMode "replay_export" -VerifyTicks $M1Ticks -VerifyOutput $m1Report -VerifyExit `
        -NoSound -NoBackground -TimeoutSeconds $TimeoutSeconds
    if ($LASTEXITCODE -ne 0) {
        Assert-NoHangingRwProcess -KillIfFound
        throw "Mission 1 replay_export FAILED on $Arch-bit!"
    }
    $rep = Read-KeyValueReport -Path $m1Report
    Write-Host "  Export  : passed=$($rep['passed']) ticks=0->$($rep['exportedEndTick']) cmds=$($rep['exportedCommands']) (P=$($rep['exportedPlayerCommands']),AI=$($rep['exportedAiCommands'])) csBlocks=$($rep['exportedChecksums']) finalCs=$($rep['finalReplayChecksum']) bytes=$($rep['fileSizeBytes'])"
    if ($rep["passed"] -ne "true" -or -not (Test-Path $m1Replay)) {
        throw "Mission 1 replay_export did not pass on $Arch-bit!"
    }

    $van = Invoke-VanillaReplayPlayback -scenarioTag "m1" -replayFile $m1Replay -exportReport $rep
    $summaryLines.Add("m1Passed=true")
    $summaryLines.Add("m1EndTick=$($rep['exportedEndTick'])")
    $summaryLines.Add("m1Commands=$($rep['exportedCommands'])")
    $summaryLines.Add("m1FinalChecksum=$($rep['finalReplayChecksum'])")
    $summaryLines.Add("m1VanillaCsMatched=$($van['matchedChecksums'])")
}

# ------------------------------------------------------------------------------
# Scenario 2: Mission 2 Neutral-Unit Capture (MissionEngine.h(), 1800 ticks)
# ------------------------------------------------------------------------------
if ($Scenario -eq "all" -or $Scenario -eq "neutral") {
    Write-Host ""
    Write-Host "--- [Scenario 2] Mission 2 Neutral-Unit Capture (MissionEngine.h() -> Vanilla, $Arch-bit) ---"
    $m2Map = "maps/normal/l020;mission_2__-__Icy_Assault.tmx"
    $m2Movie = Join-Path $logDir "verify-neutral-$Arch.rwtas"
    $m2Replay = Join-Path $logDir "verify-vanilla-neutral-$Arch.replay"
    $m2Report = Join-Path $logDir "replay-export-neutral-$Arch.log"
    foreach ($f in @($m2Movie, $m2Replay, $m2Report)) { if (Test-Path $f) { Remove-Item -LiteralPath $f -Force } }

    & $launcher -Arch $Arch -Width 320 -Height 240 -FixedSeed $FixedSeed -AutoLoadMap $m2Map `
        -AutoDismissBriefing -MovieFile $m2Movie -ExportReplay $m2Replay -ExportEndTick $NeutralTicks `
        -VerifyMode "replay_export_neutral" -VerifyTicks $NeutralTicks -VerifyOutput $m2Report -VerifyExit `
        -NoSound -NoBackground -TimeoutSeconds $TimeoutSeconds
    if ($LASTEXITCODE -ne 0) {
        Assert-NoHangingRwProcess -KillIfFound
        throw "Mission 2 replay_export_neutral FAILED on $Arch-bit!"
    }
    $rep = Read-KeyValueReport -Path $m2Report
    Write-Host "  Export  : passed=$($rep['passed']) ticks=0->$($rep['exportedEndTick']) neutralCaptured=$($rep['exportNeutralCapturedCount']) cmds=$($rep['exportedCommands']) (P=$($rep['exportedPlayerCommands']),AI=$($rep['exportedAiCommands'])) csBlocks=$($rep['exportedChecksums']) finalCs=$($rep['finalReplayChecksum'])"
    if ($rep["passed"] -ne "true" -or [int]$rep["exportNeutralCapturedCount"] -lt 1) {
        throw "Mission 2 replay_export_neutral did not confirm neutral unit capture on $Arch-bit!"
    }

    $van = Invoke-VanillaReplayPlayback -scenarioTag "neutral" -replayFile $m2Replay -exportReport $rep
    $summaryLines.Add("neutralPassed=true")
    $summaryLines.Add("neutralCaptured=$($rep['exportNeutralCapturedCount'])")
    $summaryLines.Add("neutralEndTick=$($rep['exportedEndTick'])")
    $summaryLines.Add("neutralCommands=$($rep['exportedCommands'])")
    $summaryLines.Add("neutralFinalChecksum=$($rep['finalReplayChecksum'])")
    $summaryLines.Add("neutralVanillaCsMatched=$($van['matchedChecksums'])")
}

# ------------------------------------------------------------------------------
# Scenario 3: Mission 1 Full Victory (0 -> Victory -> Vanilla Verification)
# ------------------------------------------------------------------------------
if ($Scenario -eq "all" -or $Scenario -eq "victory") {
    Write-Host ""
    Write-Host "--- [Scenario 3] Mission 1 Full Victory Run (0 -> Victory -> Vanilla, $Arch-bit) ---"
    $m1Map = "maps/normal/l010;[demo]mission_1__-__Dividing_River.tmx"
    $vicMovie = Join-Path $logDir "verify-victory-$Arch.rwtas"
    $vicReplay = Join-Path $logDir "verify-vanilla-victory-$Arch.replay"
    $vicReport = Join-Path $logDir "replay-export-victory-$Arch.log"
    foreach ($f in @($vicMovie, $vicReplay, $vicReport)) { if (Test-Path $f) { Remove-Item -LiteralPath $f -Force } }

    & $launcher -Arch $Arch -Width 320 -Height 240 -FixedSeed $FixedSeed -AutoLoadMap $m1Map `
        -AutoDismissBriefing -MovieFile $vicMovie -ExportReplay $vicReplay -ExportEndTick $VictoryMaxTicks `
        -VerifyMode "replay_export_victory" -VerifyTicks $VictoryMaxTicks -VerifyOutput $vicReport -VerifyExit `
        -NoSound -NoBackground -TimeoutSeconds ($TimeoutSeconds * 2)
    if ($LASTEXITCODE -ne 0) {
        Assert-NoHangingRwProcess -KillIfFound
        throw "Mission 1 replay_export_victory FAILED on $Arch-bit!"
    }
    $rep = Read-KeyValueReport -Path $vicReport
    Write-Host "  Export  : passed=$($rep['passed']) victory=$($rep['victory']) victoryTick=$($rep['victoryTick']) igtMs=$($rep['victoryIgtMs']) cmds=$($rep['exportedCommands']) (P=$($rep['exportedPlayerCommands']),AI=$($rep['exportedAiCommands'])) csBlocks=$($rep['exportedChecksums']) finalCs=$($rep['finalReplayChecksum'])"
    if ($rep["passed"] -ne "true" -or $rep["victory"] -ne "true") {
        throw "Mission 1 replay_export_victory did not reach Victory on $Arch-bit!"
    }

    $van = Invoke-VanillaReplayPlayback -scenarioTag "victory" -replayFile $vicReplay -exportReport $rep -ObjectivePattern 'MapTrigger-Debug \(objective_base_wiped_out type:objective\): objective met'
    $summaryLines.Add("victoryPassed=true")
    $summaryLines.Add("victoryTick=$($rep['victoryTick'])")
    $summaryLines.Add("victoryIgtMs=$($rep['victoryIgtMs'])")
    $summaryLines.Add("victoryCommands=$($rep['exportedCommands'])")
    $summaryLines.Add("victoryFinalChecksum=$($rep['finalReplayChecksum'])")
    $summaryLines.Add("victoryVanillaCsMatched=$($van['matchedChecksums'])")
    $summaryLines.Add("victoryObjectiveMet=$($van['objectiveMet'])")
}

$summaryOut = Join-Path $logDir "vanilla-verify-$Arch.log"
[System.IO.File]::WriteAllLines($summaryOut, $summaryLines)

Write-Host ""
Write-Host "PASS: Phase 4 Vanilla .replay Verification ($Scenario, $Arch-bit) PASSED with zero desyncs!" -ForegroundColor Green
exit 0
