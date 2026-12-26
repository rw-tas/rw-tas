param(
    [string]$OutputDir = "",
    [switch]$InitGit,
    [string]$AuthorName = "RW-TAS Contributors",
    [string]$AuthorEmail = "rw-tas-contributors@users.noreply.github.com",
    [string]$CommitMessage = "RW-TAS v1.3.2"
)

$ErrorActionPreference = "Stop"

$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
if ([string]::IsNullOrWhiteSpace($OutputDir)) {
    $OutputDir = Join-Path $repoRoot "dist\public-export"
}

if (Test-Path $OutputDir) {
    Remove-Item -LiteralPath $OutputDir -Recurse -Force
}
New-Item -ItemType Directory -Path $OutputDir -Force | Out-Null
$OutputDir = (Resolve-Path $OutputDir).Path

function Copy-FilteredDirectory {
    param(
        [string]$SourceDir,
        [string]$DestDir
    )
    if (-not (Test-Path $SourceDir)) {
        return
    }
    New-Item -ItemType Directory -Path $DestDir -Force | Out-Null
    $files = Get-ChildItem -Path $SourceDir -Recurse -File | Where-Object {
        $rel = $_.FullName.Substring($SourceDir.Length).TrimStart('\', '/').Replace('\', '/')
        ($rel -notmatch '(^|/)__pycache__(/|$)') -and
        ($rel -notmatch '(^|/)build(/|$)') -and
        (-not $rel.EndsWith('.pyc')) -and
        (-not $rel.EndsWith('.pyo')) -and
        (-not $rel.EndsWith('.class'))
    }
    foreach ($f in $files) {
        $rel = $f.FullName.Substring($SourceDir.Length).TrimStart('\', '/')
        $target = Join-Path $DestDir $rel
        $targetDir = Split-Path -Parent $target
        if (-not (Test-Path $targetDir)) {
            New-Item -ItemType Directory -Path $targetDir -Force | Out-Null
        }
        Copy-Item -LiteralPath $f.FullName -Destination $target -Force
    }
}

Write-Host "[EXPORT] Building clean-room public repository tree at: $OutputDir"

# 1. Explicit allowlist of root files (strictly excludes AGENTS.md, .antigravityignore, .agents, local caches/logs)
$rootFiles = @(
    ".gitattributes",
    "LICENSE",
    "README.md",
    "CHANGELOG.md",
    "build.gradle.kts",
    "settings.gradle.kts",
    "gradle.properties",
    "gradlew",
    "gradlew.bat",
    "pyproject.toml",
    "requirements-dev.txt"
)
foreach ($rf in $rootFiles) {
    $src = Join-Path $repoRoot $rf
    if (-not (Test-Path $src)) {
        throw "Required public root file missing: $rf"
    }
    Copy-Item -LiteralPath $src -Destination (Join-Path $OutputDir $rf) -Force
}

# 2. Clean public .gitignore (no internal dev scratch references)
$publicGitignore = @"
# Build & binary outputs
*.jar
!gradle/wrapper/gradle-wrapper.jar
*.class
.gradle/
**/build/
**/out/
dist/

# Logs & local TAS runs
logs/
*.log
*.replay
*.rwreplay
*.rwsave
rwtas-launcher.json
rwtas-preferences.json
rwtas-hotkeys.properties
runs/
captures/

# Python
.venv/
venv/
**/__pycache__/
*.pyc
.pytest_cache/
.mypy_cache/
.ruff_cache/
.coverage
htmlcov/

# IDEs & OS
.idea/
*.iml
.vscode/
.DS_Store
Thumbs.db
"@
[System.IO.File]::WriteAllText(
    (Join-Path $OutputDir ".gitignore"),
    ($publicGitignore.Replace("`r`n", "`n") + "`n"),
    (New-Object System.Text.UTF8Encoding($false))
)

# 3. Allowlisted directories
Copy-FilteredDirectory -SourceDir (Join-Path $repoRoot ".github") -DestDir (Join-Path $OutputDir ".github")
Copy-FilteredDirectory -SourceDir (Join-Path $repoRoot "gradle") -DestDir (Join-Path $OutputDir "gradle")
Copy-FilteredDirectory -SourceDir (Join-Path $repoRoot "config") -DestDir (Join-Path $OutputDir "config")
Copy-FilteredDirectory -SourceDir (Join-Path $repoRoot "agent\src") -DestDir (Join-Path $OutputDir "agent\src")
Copy-Item -LiteralPath (Join-Path $repoRoot "agent\build.gradle.kts") -Destination (Join-Path $OutputDir "agent\build.gradle.kts") -Force
Copy-FilteredDirectory -SourceDir (Join-Path $repoRoot "companion") -DestDir (Join-Path $OutputDir "companion")
Copy-FilteredDirectory -SourceDir (Join-Path $repoRoot "scripts") -DestDir (Join-Path $OutputDir "scripts")

# Only public user documentation under docs/ (strictly excludes MAPPINGS.md, PLAN.md, STATUS.md)
$publicDocsDir = Join-Path $OutputDir "docs"
New-Item -ItemType Directory -Path $publicDocsDir -Force | Out-Null
foreach ($pubDoc in @("OPTIMIZER.md", "ARCHITECTURE.md")) {
    $srcDoc = Join-Path $repoRoot "docs\$pubDoc"
    if (-not (Test-Path $srcDoc)) {
        throw "Required public documentation file missing: docs\$pubDoc"
    }
    Copy-Item -LiteralPath $srcDoc -Destination (Join-Path $publicDocsDir $pubDoc) -Force
}

# ---------------------------------------------------------------------------
# 4. Strict Clean-Room Hygiene Audit
# ---------------------------------------------------------------------------
Write-Host "[EXPORT] Running strict clean-room public hygiene audit..."
$violations = New-Object System.Collections.Generic.List[string]

$exportedFiles = Get-ChildItem -Path $OutputDir -Recurse -File
$forbiddenNamesRegex = '(?i)(^|/)(MAPPINGS|PLAN|STATUS|AGENTS)\.md$|(^|/)\.antigravityignore$|(^|/)\.agents(/|$)|(^|/)_local_ref(/|$)|(^|/)rwtas-(launcher|preferences)\.json$|(^|/)rwtas-hotkeys\.properties$|vineflower'
$personalPathRegex = '(?i)([A-Z]:\\+Users\\+[A-Za-z0-9_.-]+|/Users/[A-Za-z0-9_.-]+|/home/[A-Za-z0-9_.-]+)'
$internalRefRegex = '(?i)(MAPPINGS\.md|PLAN\.md|STATUS\.md|AGENTS\.md|_local_ref|vineflower)'
$obfuscatedDocRegex = '(?i)(com[./]corrodinggames|\bjavap\b|\bdecompil)'

foreach ($f in $exportedFiles) {
    $rel = $f.FullName.Substring($OutputDir.Length).TrimStart('\', '/').Replace('\', '/')

    if ($rel -match $forbiddenNamesRegex) {
        $violations.Add("Forbidden file present in public export: $rel")
    }
    if ($rel.EndsWith(".jar") -and $rel -ne "gradle/wrapper/gradle-wrapper.jar") {
        $violations.Add("Unexpected JAR binary in public export: $rel")
    }

    # Skip binary files and the packaging/export scripts themselves when scanning internal-doc exclusion regexes
    if ($f.Extension -in @('.jar', '.png', '.ico', '.zip', '.exe', '.dll', '.pyd')) {
        continue
    }
    $text = [System.IO.File]::ReadAllText($f.FullName)
    if ($text -match $personalPathRegex) {
        $violations.Add("Personal user path detected in $rel")
    }
    $isSelfAuditScript = ($rel -eq "scripts/export-public-repo.ps1") -or ($rel -eq "scripts/build-release.ps1") -or ($rel -eq "scripts/build-linux-release.sh")
    if (-not $isSelfAuditScript -and ($text -match $internalRefRegex)) {
        $violations.Add("Internal doc / reverse-engineering reference detected in $rel")
    }
    if ($rel -eq "docs/ARCHITECTURE.md" -and ($text -match $obfuscatedDocRegex)) {
        $violations.Add("Obfuscated RW symbol or decompilation reference detected in docs/ARCHITECTURE.md")
    }
}

if ($violations.Count -gt 0) {
    foreach ($v in $violations) {
        Write-Host "[FAIL] $v" -ForegroundColor Red
    }
    throw "Clean-room public export hygiene audit failed with $($violations.Count) violation(s)!"
}

Write-Host "[EXPORT] Hygiene audit PASSED ($($exportedFiles.Count) clean public files; 0 forbidden files, 0 personal paths, 0 internal doc leaks)."

# ---------------------------------------------------------------------------
# 5. Optional Fresh Single-Commit Local Git Repo (NEVER Pushes)
# ---------------------------------------------------------------------------
if ($InitGit) {
    Push-Location $OutputDir
    try {
        git init -b main
        if ($LASTEXITCODE -ne 0) { throw "git init failed" }
        git config user.name $AuthorName
        git config user.email $AuthorEmail
        git config core.autocrlf false
        $prevAuthName = $env:GIT_AUTHOR_NAME
        $prevAuthEmail = $env:GIT_AUTHOR_EMAIL
        $prevCommName = $env:GIT_COMMITTER_NAME
        $prevCommEmail = $env:GIT_COMMITTER_EMAIL
        try {
            $env:GIT_AUTHOR_NAME = $AuthorName
            $env:GIT_AUTHOR_EMAIL = $AuthorEmail
            $env:GIT_COMMITTER_NAME = $AuthorName
            $env:GIT_COMMITTER_EMAIL = $AuthorEmail
            git add -A
            git commit -m $CommitMessage
            if ($LASTEXITCODE -ne 0) { throw "git commit failed" }
        } finally {
            $env:GIT_AUTHOR_NAME = $prevAuthName
            $env:GIT_AUTHOR_EMAIL = $prevAuthEmail
            $env:GIT_COMMITTER_NAME = $prevCommName
            $env:GIT_COMMITTER_EMAIL = $prevCommEmail
        }
        Write-Host "[EXPORT] Initialized fresh single-commit local Git repo as '$AuthorName <$AuthorEmail>'."
        Write-Host "[EXPORT] NOT pushed anywhere. Review carefully before adding a remote or publishing."
    } finally {
        Pop-Location
    }
}
