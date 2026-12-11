<#
.SYNOPSIS
    Shared helper functions for RW-TAS PowerShell launcher and verification scripts.
#>

function Get-DefaultSteamRwDirectory {
    return "C:\Program Files (x86)\Steam\steamapps\common\Rusted Warfare"
}

function Get-RwJavaExecutable {
    param(
        [Parameter(Mandatory = $true)]
        [ValidateSet("64", "32")]
        [string]$Arch,

        [Parameter(Mandatory = $true)]
        [string]$SteamRwDir
    )

    if (-not (Test-Path -LiteralPath $SteamRwDir)) {
        throw "Steam Rusted Warfare directory not found at $SteamRwDir"
    }
    $javaExe = if ($Arch -eq "64") {
        Join-Path $SteamRwDir "jvm64\bin\java.exe"
    } else {
        Join-Path $SteamRwDir "jvm\bin\java.exe"
    }
    if (-not (Test-Path -LiteralPath $javaExe)) {
        throw "Bundled JVM not found at $javaExe"
    }
    return $javaExe
}

function Format-ProcessArgumentList {
    param(
        [Parameter(Mandatory = $true)]
        [string[]]$Arguments
    )

    $escapedArgs = foreach ($arg in $Arguments) {
        if ($arg -match '[\s";]' -or $arg -eq '') {
            $quoted = $arg -replace '(\\*)"', '$1$1\"'
            if ($quoted.EndsWith('\')) {
                $quoted = $quoted + '\'
            }
            '"' + $quoted + '"'
        } else {
            $arg
        }
    }
    return ($escapedArgs -join ' ')
}

function Read-KeyValueReport {
    param(
        [Parameter(Mandatory = $true)]
        [string]$Path
    )

    if (-not (Test-Path -LiteralPath $Path)) {
        throw "Expected report file missing: $Path"
    }
    $kv = @{}
    foreach ($line in (Get-Content -LiteralPath $Path)) {
        $idx = $line.IndexOf('=')
        if ($idx -gt 0) {
            $kv[$line.Substring(0, $idx)] = $line.Substring($idx + 1)
        }
    }
    return $kv
}

function Get-RwJavaProcess {
    $procs = Get-CimInstance -ClassName Win32_Process -Filter "Name = 'java.exe'" -ErrorAction SilentlyContinue |
        Where-Object { $_.CommandLine -and $_.CommandLine -match 'com\.corrodinggames\.rts\.java\.Main' }
    return @($procs)
}

function Assert-NoHangingRwProcess {
    param(
        [switch]$KillIfFound
    )

    $hanging = Get-RwJavaProcess
    if ($hanging.Count -gt 0) {
        if ($KillIfFound) {
            foreach ($p in $hanging) {
                Write-Host "[CLEANUP] Terminating leftover RW java.exe PID $($p.ProcessId)" -ForegroundColor Yellow
                Stop-Process -Id $p.ProcessId -Force -ErrorAction SilentlyContinue
            }
            Start-Sleep -Milliseconds 500
            $remaining = Get-RwJavaProcess
            if ($remaining.Count -gt 0) {
                throw "Failed to terminate hanging RW java.exe process(es): $(($remaining.ProcessId) -join ', ')"
            }
        } else {
            throw "Found unexpected hanging RW java.exe process(es): $(($hanging.ProcessId) -join ', ')"
        }
    }
}

function Get-SteamDirectorySnapshot {
    param(
        [Parameter(Mandatory = $true)]
        [string]$Directory
    )

    $snap = @{}
    $targets = @($Directory, (Join-Path $Directory "replays"), (Join-Path $Directory "saves"))
    foreach ($target in $targets) {
        if (Test-Path -LiteralPath $target) {
            Get-ChildItem -LiteralPath $target -File -ErrorAction SilentlyContinue | ForEach-Object {
                $snap[$_.FullName] = "$($_.Length)|$($_.LastWriteTimeUtc.Ticks)"
            }
        }
    }
    return $snap
}

function Assert-SteamDirectoryUnchanged {
    param(
        [Parameter(Mandatory = $true)]
        [hashtable]$Before,

        [Parameter(Mandatory = $true)]
        [hashtable]$After
    )

    $diffs = New-Object System.Collections.Generic.List[string]
    foreach ($k in $After.Keys) {
        if (-not $Before.ContainsKey($k)) {
            $diffs.Add("CREATED: $k")
        } elseif ($Before[$k] -ne $After[$k]) {
            $diffs.Add("MODIFIED: $k")
        }
    }
    foreach ($k in $Before.Keys) {
        if (-not $After.ContainsKey($k)) {
            $diffs.Add("DELETED: $k")
        }
    }
    if ($diffs.Count -gt 0) {
        throw "READ-ONLY VIOLATION in Steam Rusted Warfare directory:`n  " + ($diffs -join "`n  ")
    }
}
