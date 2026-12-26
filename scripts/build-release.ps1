param(
    [string]$Version = "1.3.2",
    [string]$OutputDir = "",
    [string]$PythonBaseDir = "",
    [switch]$SkipBuild,
    [switch]$SkipPortable
)

$ErrorActionPreference = "Stop"
Add-Type -AssemblyName System.IO.Compression.FileSystem

$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
if ([string]::IsNullOrWhiteSpace($OutputDir)) {
    $OutputDir = Join-Path $repoRoot "dist"
}
if (-not (Test-Path $OutputDir)) {
    New-Item -ItemType Directory -Path $OutputDir -Force | Out-Null
}
$OutputDir = (Resolve-Path $OutputDir).Path

function Copy-CleanCompanionTree {
    param(
        [string]$SourceCompanionDir,
        [string]$DestCompanionDir
    )
    New-Item -ItemType Directory -Path $DestCompanionDir -Force | Out-Null
    $files = Get-ChildItem -Path $SourceCompanionDir -Recurse -File | Where-Object {
        $rel = $_.FullName.Substring($SourceCompanionDir.Length).TrimStart('\', '/').Replace('\', '/')
        ($rel -notmatch '(^|/)__pycache__(/|$)') -and
        ($rel -notmatch '(^|/)tests(/|$)') -and
        ($rel -ne 'verify_live_ipc.py') -and
        (-not $rel.EndsWith('.pyc')) -and
        (-not $rel.EndsWith('.pyo'))
    }
    foreach ($f in $files) {
        $rel = $f.FullName.Substring($SourceCompanionDir.Length).TrimStart('\', '/')
        $target = Join-Path $DestCompanionDir $rel
        $targetDir = Split-Path -Parent $target
        if (-not (Test-Path $targetDir)) {
            New-Item -ItemType Directory -Path $targetDir -Force | Out-Null
        }
        Copy-Item -LiteralPath $f.FullName -Destination $target -Force
    }
}

function Copy-CommonBundleContent {
    param(
        [string]$StageDir,
        [string]$AgentJarPath
    )
    Copy-Item -LiteralPath $AgentJarPath -Destination (Join-Path $StageDir "rw-tas-agent.jar") -Force
    Copy-CleanCompanionTree -SourceCompanionDir (Join-Path $repoRoot "companion") -DestCompanionDir (Join-Path $StageDir "companion")

    foreach ($rootDoc in @("README.md", "LICENSE", "CHANGELOG.md")) {
        $src = Join-Path $repoRoot $rootDoc
        if (Test-Path $src) {
            Copy-Item -LiteralPath $src -Destination (Join-Path $StageDir $rootDoc) -Force
        }
    }

    $docsOut = Join-Path $StageDir "docs"
    foreach ($pubDoc in @("OPTIMIZER.md", "ARCHITECTURE.md")) {
        $srcDoc = Join-Path $repoRoot "docs\$pubDoc"
        if (Test-Path $srcDoc) {
            if (-not (Test-Path $docsOut)) {
                New-Item -ItemType Directory -Path $docsOut -Force | Out-Null
            }
            Copy-Item -LiteralPath $srcDoc -Destination (Join-Path $docsOut $pubDoc) -Force
        }
    }
}

function Copy-PortableCPythonRuntime {
    param(
        [string]$SourcePythonBase,
        [string]$DestPythonDir
    )
    if (-not (Test-Path (Join-Path $SourcePythonBase "pythonw.exe"))) {
        throw "Official CPython pythonw.exe not found under '$SourcePythonBase'."
    }
    if (-not (Test-Path (Join-Path $SourcePythonBase "DLLs\_tkinter.pyd"))) {
        throw "CPython tkinter extension (_tkinter.pyd) not found under '$SourcePythonBase\DLLs'."
    }
    if (-not (Test-Path (Join-Path $SourcePythonBase "tcl\tcl8.6"))) {
        throw "CPython Tcl/Tk runtime (tcl\tcl8.6) not found under '$SourcePythonBase\tcl'."
    }

    New-Item -ItemType Directory -Path $DestPythonDir -Force | Out-Null

    # 1. Core signed CPython executables & DLLs
    $rootFiles = Get-ChildItem -Path $SourcePythonBase -File | Where-Object {
        $_.Name -match '^(pythonw?\.exe|python3(\d+)?\.dll|vcruntime140(_1)?\.dll|LICENSE\.txt)$'
    }
    foreach ($f in $rootFiles) {
        Copy-Item -LiteralPath $f.FullName -Destination (Join-Path $DestPythonDir $f.Name) -Force
    }

    # 2. DLLs/ (.pyd and .dll runtime extensions including _tkinter.pyd, tcl86t.dll, tk86t.dll)
    $dllsSrc = Join-Path $SourcePythonBase "DLLs"
    $dllsDst = Join-Path $DestPythonDir "DLLs"
    New-Item -ItemType Directory -Path $dllsDst -Force | Out-Null
    Get-ChildItem -Path $dllsSrc -File | Where-Object {
        $_.Extension -in @('.pyd', '.dll')
    } | ForEach-Object {
        Copy-Item -LiteralPath $_.FullName -Destination (Join-Path $dllsDst $_.Name) -Force
    }

    # 3. Trimmed stdlib Lib/ (excludes site-packages, tests, idlelib, ensurepip, turtledemo, venv, pydoc_data, __pycache__)
    $libSrc = Join-Path $SourcePythonBase "Lib"
    $libDst = Join-Path $DestPythonDir "Lib"
    New-Item -ItemType Directory -Path $libDst -Force | Out-Null
    $excludedLibPattern = '^(site-packages|test|idlelib|ensurepip|turtledemo|venv|pydoc_data|tkinter/test)(/|$)|(^|/)__pycache__(/|$)'
    $libFiles = Get-ChildItem -Path $libSrc -Recurse -File | Where-Object {
        $rel = $_.FullName.Substring($libSrc.Length).TrimStart('\', '/').Replace('\', '/')
        ($rel -notmatch $excludedLibPattern) -and
        (-not $rel.EndsWith('.pyc')) -and
        (-not $rel.EndsWith('.pyo'))
    }
    foreach ($f in $libFiles) {
        $rel = $f.FullName.Substring($libSrc.Length).TrimStart('\', '/')
        $target = Join-Path $libDst $rel
        $targetDir = Split-Path -Parent $target
        if (-not (Test-Path $targetDir)) {
            New-Item -ItemType Directory -Path $targetDir -Force | Out-Null
        }
        Copy-Item -LiteralPath $f.FullName -Destination $target -Force
    }

    # 4. Tcl/Tk runtime scripts (tcl8.6, tk8.6, tcl8; exclude demos and static .lib files)
    $tclSrc = Join-Path $SourcePythonBase "tcl"
    $tclDst = Join-Path $DestPythonDir "tcl"
    foreach ($sub in @("tcl8.6", "tk8.6", "tcl8")) {
        $subSrc = Join-Path $tclSrc $sub
        if (-not (Test-Path $subSrc)) {
            continue
        }
        $subDst = Join-Path $tclDst $sub
        $tclFiles = Get-ChildItem -Path $subSrc -Recurse -File | Where-Object {
            $rel = $_.FullName.Substring($subSrc.Length).TrimStart('\', '/').Replace('\', '/')
            ($rel -notmatch '(^|/)demos(/|$)') -and (-not $rel.EndsWith('.lib'))
        }
        foreach ($f in $tclFiles) {
            $rel = $f.FullName.Substring($subSrc.Length).TrimStart('\', '/')
            $target = Join-Path $subDst $rel
            $targetDir = Split-Path -Parent $target
            if (-not (Test-Path $targetDir)) {
                New-Item -ItemType Directory -Path $targetDir -Force | Out-Null
            }
            Copy-Item -LiteralPath $f.FullName -Destination $target -Force
        }
    }

    # 5. Isolated portable ._pth file so bundled pythonw.exe ignores external PYTHONPATH/global packages
    $pyDll = Get-ChildItem -Path $DestPythonDir -File -Filter "python3*.dll" |
        Where-Object { $_.Name -match '^python3\d+\.dll$' } |
        Select-Object -First 1
    if ($null -eq $pyDll) {
        throw "Could not determine versioned python3XX.dll inside '$DestPythonDir'."
    }
    $pthName = [System.IO.Path]::GetFileNameWithoutExtension($pyDll.Name) + "._pth"
    $pthLines = @(".", "Lib", "DLLs", "..")
    [System.IO.File]::WriteAllText(
        (Join-Path $DestPythonDir $pthName),
        (($pthLines -join "`r`n") + "`r`n"),
        (New-Object System.Text.UTF8Encoding($false))
    )
}

function Assert-ArchiveClean {
    param([string]$ZipPath)
    $zip = [System.IO.Compression.ZipFile]::OpenRead($ZipPath)
    try {
        $forbidden = @()
        foreach ($entry in $zip.Entries) {
            $norm = $entry.FullName.Replace('\', '/')
            if ($norm -match '(^|/)(MAPPINGS|PLAN|STATUS)\.md$' -or
                $norm -match '(^|/)AGENTS\.md$' -or
                $norm -match '(^|/)_local_ref(/|$)' -or
                $norm -match '(^|/)__pycache__(/|$)' -or
                $norm -match '\.pyc$') {
                $forbidden += $norm
            }
        }
        if ($forbidden.Count -gt 0) {
            throw "Release archive '$ZipPath' contains forbidden entry/entries: $($forbidden -join ', ')"
        }
    } finally {
        $zip.Dispose()
    }
}

function Resolve-PythonBaseDir {
    param([string]$ExplicitDir)
    if (-not [string]::IsNullOrWhiteSpace($ExplicitDir)) {
        return (Resolve-Path $ExplicitDir).Path
    }
    $venvPy = Join-Path $repoRoot ".venv\Scripts\python.exe"
    $pyCmd = if (Test-Path $venvPy) { $venvPy } else { "python" }
    $resolved = (& $pyCmd -c "import sys; print(sys.base_prefix)").Trim()
    if ([string]::IsNullOrWhiteSpace($resolved) -or -not (Test-Path $resolved)) {
        throw "Could not auto-detect official CPython base_prefix. Pass -PythonBaseDir explicitly."
    }
    return $resolved
}

# ---------------------------------------------------------------------------
# 1. Build / Verify Shaded Java Agent JAR
# ---------------------------------------------------------------------------
$agentJar = Join-Path $repoRoot "agent\build\libs\rw-tas-agent.jar"
if (-not $SkipBuild) {
    Write-Host "[RELEASE] Building shaded Java agent JAR..."
    Push-Location $repoRoot
    try {
        & (Join-Path $repoRoot "gradlew.bat") :agent:shadowJar --console=plain
        if ($LASTEXITCODE -ne 0) {
            throw "Gradle :agent:shadowJar failed with exit code $LASTEXITCODE"
        }
    } finally {
        Pop-Location
    }
}
if (-not (Test-Path $agentJar)) {
    throw "Agent JAR not found at '$agentJar'."
}

$cleanVer = $Version.TrimStart('v')
$stageRoot = Join-Path $OutputDir ("_stage_v" + $cleanVer)
if (Test-Path $stageRoot) {
    Remove-Item -LiteralPath $stageRoot -Recurse -Force
}
New-Item -ItemType Directory -Path $stageRoot -Force | Out-Null

$builtZips = New-Object System.Collections.Generic.List[string]

try {
    # -----------------------------------------------------------------------
    # 2. Build Lite ZIP (for users with system Python 3.10+ & Tkinter)
    # -----------------------------------------------------------------------
    $liteName = "RW-TAS-v$cleanVer-Lite"
    $liteStage = Join-Path $stageRoot $liteName
    New-Item -ItemType Directory -Path $liteStage -Force | Out-Null
    Copy-CommonBundleContent -StageDir $liteStage -AgentJarPath $agentJar

    $liteBat = @"
@echo off
setlocal
cd /d "%~dp0"
where pyw >nul 2>&1 && (
    start "" pyw -3 -m companion %*
    exit /b 0
)
where pythonw >nul 2>&1 && (
    start "" pythonw -m companion %*
    exit /b 0
)
where python >nul 2>&1 && (
    python -m companion %*
    exit /b %ERRORLEVEL%
)
echo [RW-TAS] Python 3.10+ with Tkinter was not found on PATH.
echo Download the Windows-Portable ZIP release (which includes Python) or install Python 3.10+ from https://www.python.org/
pause
exit /b 1
"@
    [System.IO.File]::WriteAllText(
        (Join-Path $liteStage "Launch-RW-TAS-Lite.bat"),
        ($liteBat.Replace("`r`n", "`n").Replace("`n", "`r`n") + "`r`n"),
        (New-Object System.Text.UTF8Encoding($false))
    )

    # Also include POSIX launcher & scripts (LF line endings) so Lite.zip works cross-platform
    $liteSh = @'
#!/usr/bin/env bash
set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "${SCRIPT_DIR}"
exec python3 -m companion "$@"
'@
    [System.IO.File]::WriteAllText(
        (Join-Path $liteStage "Launch-RW-TAS.sh"),
        ($liteSh.Replace("`r`n", "`n") + "`n"),
        (New-Object System.Text.UTF8Encoding($false))
    )
    $liteScriptsOut = Join-Path $liteStage "scripts"
    New-Item -ItemType Directory -Path $liteScriptsOut -Force | Out-Null
    foreach ($shName in @("launch-tas.sh", "launch-tastudio.sh", "run-optimizer.sh", "hunt-seeds.sh", "verify-desync.sh", "import-replay.sh")) {
        $shSrc = Join-Path $repoRoot "scripts\$shName"
        if (Test-Path $shSrc) {
            Copy-Item -LiteralPath $shSrc -Destination (Join-Path $liteScriptsOut $shName) -Force
        }
    }

    $liteZip = Join-Path $OutputDir "$liteName.zip"
    if (Test-Path $liteZip) {
        Remove-Item -LiteralPath $liteZip -Force
    }
    [System.IO.Compression.ZipFile]::CreateFromDirectory(
        $liteStage,
        $liteZip,
        [System.IO.Compression.CompressionLevel]::Optimal,
        $true
    )
    Assert-ArchiveClean -ZipPath $liteZip
    $builtZips.Add($liteZip)
    $liteKb = [Math]::Round((Get-Item $liteZip).Length / 1KB, 1)
    Write-Host "[RELEASE] Built $liteZip ($liteKb KB)"

    # -----------------------------------------------------------------------
    # 3. Build Portable Official CPython ZIP (zero user installs, zero PyInstaller)
    # -----------------------------------------------------------------------
    if (-not $SkipPortable) {
        $pyBase = Resolve-PythonBaseDir -ExplicitDir $PythonBaseDir
        Write-Host "[RELEASE] Bundling official CPython runtime from: $pyBase"

        $portName = "RW-TAS-v$cleanVer-Windows-Portable"
        $portStage = Join-Path $stageRoot $portName
        New-Item -ItemType Directory -Path $portStage -Force | Out-Null
        Copy-CommonBundleContent -StageDir $portStage -AgentJarPath $agentJar
        Copy-PortableCPythonRuntime -SourcePythonBase $pyBase -DestPythonDir (Join-Path $portStage "python")

        $portBat = @"
@echo off
setlocal
cd /d "%~dp0"
set "TCL_LIBRARY=%~dp0python\tcl\tcl8.6"
set "TK_LIBRARY=%~dp0python\tcl\tk8.6"
start "" "%~dp0python\pythonw.exe" -m companion %*
endlocal
"@
        [System.IO.File]::WriteAllText(
            (Join-Path $portStage "Launch-RW-TAS.bat"),
            ($portBat.Replace("`r`n", "`n").Replace("`n", "`r`n") + "`r`n"),
            (New-Object System.Text.UTF8Encoding($false))
        )

        # Smoke-test the staged portable runtime in isolation before zipping
        Write-Host "[RELEASE] Running portable CPython + Tkinter smoke test..."
        $stagedPy = Join-Path $portStage "python\python.exe"
        $prevPythonPath = $env:PYTHONPATH
        $prevTcl = $env:TCL_LIBRARY
        $prevTk = $env:TK_LIBRARY
        try {
            $env:PYTHONPATH = ""
            $env:TCL_LIBRARY = Join-Path $portStage "python\tcl\tcl8.6"
            $env:TK_LIBRARY = Join-Path $portStage "python\tcl\tk8.6"
            $smokeCode = @"
import pathlib, sys
import tkinter as tk
import companion.launcher as L
from companion.tastudio_app import TaStudioApp
stage = pathlib.Path(r'$portStage').resolve()
assert pathlib.Path(sys.executable).resolve().is_relative_to(stage), sys.executable
assert pathlib.Path(L.__file__).resolve().is_relative_to(stage), L.__file__
jar = L.find_agent_jar()
assert jar is not None and jar.resolve() == (stage / 'rw-tas-agent.jar').resolve(), jar
app = TaStudioApp(auto_connect=False)
app.root.update_idletasks()
app.close()
print('PORTABLE_SMOKE_OK', sys.version.split()[0], jar.name)
"@
            Push-Location $portStage
            try {
                & $stagedPy -c $smokeCode
                if ($LASTEXITCODE -ne 0) {
                    throw "Portable CPython smoke test failed with exit code $LASTEXITCODE"
                }
            } finally {
                Pop-Location
            }
        } finally {
            $env:PYTHONPATH = $prevPythonPath
            $env:TCL_LIBRARY = $prevTcl
            $env:TK_LIBRARY = $prevTk
        }

        # Remove any __pycache__ created during smoke test so archive stays spotless
        Get-ChildItem -Path $portStage -Recurse -Directory -Filter "__pycache__" | Remove-Item -Recurse -Force

        $portZip = Join-Path $OutputDir "$portName.zip"
        if (Test-Path $portZip) {
            Remove-Item -LiteralPath $portZip -Force
        }
        [System.IO.Compression.ZipFile]::CreateFromDirectory(
            $portStage,
            $portZip,
            [System.IO.Compression.CompressionLevel]::Optimal,
            $true
        )
        Assert-ArchiveClean -ZipPath $portZip
        $builtZips.Add($portZip)
        $portMb = [Math]::Round((Get-Item $portZip).Length / 1MB, 2)
        Write-Host "[RELEASE] Built $portZip ($portMb MB)"
    }

    # -----------------------------------------------------------------------
    # 4. Write SHA256SUMS.txt
    # -----------------------------------------------------------------------
    $sumLines = New-Object System.Collections.Generic.List[string]
    foreach ($z in $builtZips) {
        $hash = (Get-FileHash -Algorithm SHA256 -LiteralPath $z).Hash.ToLowerInvariant()
        $name = [System.IO.Path]::GetFileName($z)
        $sumLines.Add("$hash  $name")
    }
    $sumsFile = Join-Path $OutputDir "SHA256SUMS.txt"
    [System.IO.File]::WriteAllText(
        $sumsFile,
        (($sumLines -join "`n") + "`n"),
        (New-Object System.Text.UTF8Encoding($false))
    )
    Write-Host "[RELEASE] Wrote $sumsFile"
    foreach ($line in $sumLines) {
        Write-Host "  $line"
    }
} finally {
    if (Test-Path $stageRoot) {
        Remove-Item -LiteralPath $stageRoot -Recurse -Force
    }
}
