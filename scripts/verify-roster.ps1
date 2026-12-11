param(
    [int]$FixedSeed = 12345,
    [int]$SaveTick = 300,
    [int]$TargetTicks = 600,
    [switch]$Only64,
    [int]$TimeoutSeconds = 120
)

$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot "common.ps1")

$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$logDir = Join-Path $repoRoot "logs"
$verifySavestate = Join-Path $PSScriptRoot "verify-savestate.ps1"

$scenarios = @(
    @{ Name = "Campaign Experimentals + Air (M9)"; Map = "maps/normal/l090;mission_9__-__Spider battle.tmx" },
    @{ Name = "Campaign Naval + Carriers (M10)";   Map = "maps/normal/l100;mission_10__-__Carrier_Group.tmx" },
    @{ Name = "Survival Waves";                    Map = "maps/survival/[o1]Surrounded.tmx" },
    @{ Name = "Skirmish Island (2p)";              Map = "maps/skirmish/[p2]Small_Island (2p).tmx" },
    @{ Name = "Full Unit Roster + Custom Units";   Map = "maps/testing/unit_types_test.tmx" }
)

$archs = if ($Only64) { @("64") } else { @("64", "32") }

Write-Host "========================================================================"
Write-Host "  Phase 7 Full-Roster Determinism & Savestate Audit (0 -> $SaveTick -> $TargetTicks)"
Write-Host "  Seed: $FixedSeed | Architectures: $($archs -join ', ')"
Write-Host "========================================================================"
Write-Host ""

$results = @()

foreach ($sc in $scenarios) {
    $mapHashes = @{}
    foreach ($arch in $archs) {
        Write-Host ">>> [$($sc.Name)] ($arch-bit) : $($sc.Map)"
        & $verifySavestate -Arch $arch -FixedSeed $FixedSeed -SaveTick $SaveTick -TargetTicks $TargetTicks -Map $sc.Map -TimeoutSeconds $TimeoutSeconds
        if ($LASTEXITCODE -ne 0) {
            throw "Roster savestate check FAILED for '$($sc.Name)' ($arch-bit, exit=$LASTEXITCODE)"
        }
        $kv = Read-KeyValueReport -Path (Join-Path $logDir "savestate-$arch.log")
        $mapHashes[$arch] = @{
            SaveSha     = $kv["h1SaveSha256"]
            CombinedSha = $kv["h1CombinedSha256"]
            RngCalls    = $kv["h1RngCalls"]
            SaveBytes   = $kv["saveByteCount"]
            SaveMs      = $kv["saveLatencyMs"]
            LoadMs      = $kv["loadLatencyMs"]
        }
        Write-Host ""
    }

    if (-not $Only64) {
        if ($mapHashes["64"].SaveSha -ne $mapHashes["32"].SaveSha) {
            throw "Cross-arch GameSaver SHA-256 mismatch on '$($sc.Name)': 64=$($mapHashes['64'].SaveSha) vs 32=$($mapHashes['32'].SaveSha)"
        }
        if ($mapHashes["64"].CombinedSha -ne $mapHashes["32"].CombinedSha) {
            throw "Cross-arch Combined SHA-256 mismatch on '$($sc.Name)': 64=$($mapHashes['64'].CombinedSha) vs 32=$($mapHashes['32'].CombinedSha)"
        }
    }

    $results += [PSCustomObject]@{
        Scenario    = $sc.Name
        Map         = $sc.Map
        SaveSha256  = $mapHashes["64"].SaveSha
        CombinedSha = $mapHashes["64"].CombinedSha
        RngCalls    = $mapHashes["64"].RngCalls
        CrossArch   = if ($Only64) { "64-only" } else { "64==32" }
    }
}

Write-Host "========================================================================"
Write-Host "  ALL $($scenarios.Count) FULL-ROSTER SCENARIOS PASSED!"
Write-Host "========================================================================"
foreach ($r in $results) {
    Write-Host ("  [PASS] {0,-35} | {1} | rng={2,-5} | sha={3}" -f $r.Scenario, $r.CrossArch, $r.RngCalls, $r.SaveSha256.Substring(0, 16))
}
Write-Host ""
exit 0
