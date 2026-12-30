param(
    [string]$Ref = 'HEAD',
    [string]$WorkDir = '',
    [switch]$Keep
)

# Clean-clone reproducibility check for F300 ShengTan.
# Exports only tracked files from a git ref into a fresh directory under .cache, links the
# ignored local prerequisites needed for an offline signed build, runs the normal
# tools/release/build_release.ps1 there, then compares every dist APK hash with the main
# workspace dist. Exits non-zero on any build failure, gate failure or hash mismatch.
#
# Prerequisites (must already exist in the main workspace; CI runners must provision them):
#   .toolchain/jdk17, .toolchain/android-sdk (platform 35, build-tools 35.0.0, NDK 27.2.12479018),
#   .cache/onnxruntime-1.28.2/include, local.properties, keystore.properties, .keystore/.
# This is a same-machine clean-clone check that reuses the local toolchain and Gradle cache; it
# is not a hosted CI runner and does not download dependencies.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
if (-not $WorkDir) { $WorkDir = Join-Path $root '.cache\clean-clone-build' }
$clean = [System.IO.Path]::GetFullPath($WorkDir)
$version = ([regex]::Match((Get-Content -LiteralPath (Join-Path $root 'app\build.gradle') -Raw), "versionName\s+'([^']+)'")).Groups[1].Value
if (-not $version) { throw 'Could not read versionName from app/build.gradle' }
if ([System.IO.Path]::GetDirectoryName($clean) -ne [System.IO.Path]::GetFullPath((Join-Path $root '.cache'))) {
    throw "WorkDir must be a direct child of $root\.cache (got $clean)"
}

$prereqs = @(
    '.toolchain\jdk17\bin\java.exe',
    '.toolchain\android-sdk\build-tools\35.0.0\aapt.exe',
    '.cache\onnxruntime-1.28.2\include',
    'local.properties',
    'keystore.properties',
    '.keystore',
    'tools\release\build_release.ps1',
    'app\build.gradle'
)
$missing = @($prereqs | Where-Object { -not (Test-Path -LiteralPath (Join-Path $root $_)) })
if ($missing.Count -gt 0) { throw "Missing local build prerequisites: $($missing -join ', ')" }
$mainDist = Join-Path $root "dist\F300-ShengTan-$version"
if (-not (Test-Path -LiteralPath (Join-Path $mainDist 'SHA256SUMS.txt'))) { throw "Main dist missing: $mainDist" }

$commit = (& git -C $root rev-parse $Ref).Trim()
if ($LASTEXITCODE -ne 0 -or -not $commit) { throw "Cannot resolve git ref $Ref" }
$dirty = @(& git -C $root status --porcelain)
Write-Output "CLEAN-CLONE ref=$Ref commit=$commit mainDirty=$($dirty.Count -gt 0)"

function Remove-DirJunction([string]$Path) {
    if (Test-Path -LiteralPath $Path) { & cmd.exe /c rmdir "`"$Path`"" | Out-Null }
}

function Stop-CloneGradle([string]$CleanDir) {
    # A Gradle daemon/worker spawned from the clone can inherit redirected output handles and
    # keep the wrapper (and the clone directory) busy after build_release.ps1 has finished.
    # Stop only java.exe processes whose command line references this exact clone directory;
    # never touch the main tree's daemon or unrelated Gradle jobs.
    $needle = $CleanDir.TrimEnd('\')
    $procs = @(Get-CimInstance Win32_Process -Filter "Name='java.exe'" -ErrorAction SilentlyContinue |
        Where-Object { $_.CommandLine -and $_.CommandLine.IndexOf($needle, [System.StringComparison]::OrdinalIgnoreCase) -ge 0 })
    foreach ($p in $procs) {
        try { Stop-Process -Id $p.ProcessId -Force -ErrorAction Stop } catch {}
    }
    return $procs.Count
}

if (Test-Path -LiteralPath $clean) {
    foreach ($j in '.toolchain', '.cache\onnxruntime-1.28.2', '.keystore') { Remove-DirJunction (Join-Path $clean $j) }
    Remove-Item -LiteralPath $clean -Recurse -Force
}
New-Item -ItemType Directory -Path $clean -Force | Out-Null
New-Item -ItemType Directory -Path (Join-Path $clean '.cache') -Force | Out-Null

# Use zip + Expand-Archive: Windows bsdtar mangles UTF-8 Chinese script names from the tracked
# flash-kit directories, while zip preserves them and unpacks correctly in PowerShell 5.1.
$zip = Join-Path $root '.cache\clean-clone-src.zip'
if (Test-Path -LiteralPath $zip) { Remove-Item -LiteralPath $zip -Force }
& git -C $root archive --format=zip "--output=$zip" $Ref
if ($LASTEXITCODE -ne 0) { throw 'git archive failed' }
Expand-Archive -LiteralPath $zip -DestinationPath $clean -Force
Remove-Item -LiteralPath $zip -Force

# Link or copy only the ignored local prerequisites; no build outputs or caches from the main tree.
New-Item -ItemType Junction -Path (Join-Path $clean '.toolchain') -Target (Join-Path $root '.toolchain') | Out-Null
New-Item -ItemType Junction -Path (Join-Path $clean '.cache\onnxruntime-1.28.2') -Target (Join-Path $root '.cache\onnxruntime-1.28.2') | Out-Null
New-Item -ItemType Junction -Path (Join-Path $clean '.keystore') -Target (Join-Path $root '.keystore') | Out-Null
Copy-Item -LiteralPath (Join-Path $root 'local.properties') -Destination (Join-Path $clean 'local.properties') -Force
Copy-Item -LiteralPath (Join-Path $root 'keystore.properties') -Destination (Join-Path $clean 'keystore.properties') -Force

# Sanity: the clone must not inherit main build outputs or the main dist.
foreach ($forbidden in 'app\build', 'dist') {
    if (Test-Path -LiteralPath (Join-Path $clean $forbidden)) { throw "Clean clone unexpectedly contains $forbidden" }
}
Write-Output "CLEAN-CLONE workdir=$clean"

$log = Join-Path $root '.cache\clean-clone-build.log'
$errLog = Join-Path $root '.cache\clean-clone-build.err.log'
$gate = Join-Path $root '.cache\clean-clone-gate.json'
$bridgeLog = Join-Path $root '.cache\clean-clone-bridge.log'
foreach ($f in @($log, $errLog)) { if (Test-Path -LiteralPath $f) { Remove-Item -LiteralPath $f -Force } }
$started = Get-Date
# Start build_release as a separate process with file redirection and poll it, instead of
# `& powershell ... *> $log` / Start-Process -Wait. The clone's Gradle daemon can inherit the
# redirected pipe handles and keep an inline/pipeline call waiting for EOF long after the build
# itself completed (observed in R131: ~15 min stall). File redirection + polling + stopping
# clone-owned JVMs afterwards makes the wrapper deterministic.
$buildArgs = @(
    '-NoProfile', '-ExecutionPolicy', 'Bypass',
    '-File', (Join-Path $clean 'tools\release\build_release.ps1'),
    '-GateReport', $gate, '-BridgeReport', $bridgeLog
)
$buildProc = Start-Process -FilePath 'powershell.exe' -ArgumentList $buildArgs -WorkingDirectory $clean `
    -RedirectStandardOutput $log -RedirectStandardError $errLog -WindowStyle Hidden -PassThru
# Cache the OS handle so ExitCode stays readable after the process exits (PowerShell's
# Start-Process -PassThru otherwise loses it when polling HasExited instead of using -Wait).
$null = $buildProc.Handle
$budgetSeconds = 3600
while (-not $buildProc.HasExited) {
    if (((Get-Date) - $started).TotalSeconds -gt $budgetSeconds) {
        try { Stop-Process -Id $buildProc.Id -Force -ErrorAction SilentlyContinue } catch {}
        [void](Stop-CloneGradle $clean)
        throw "Clean-clone build exceeded ${budgetSeconds}s; see $log"
    }
    Start-Sleep -Milliseconds 500
}
$buildExit = $buildProc.ExitCode
if (Test-Path -LiteralPath $errLog) {
    $errText = Get-Content -LiteralPath $errLog -Raw -ErrorAction SilentlyContinue
    if ($errText) { Add-Content -LiteralPath $log -Value $errText -Encoding UTF8 }
}
$stopped = Stop-CloneGradle $clean
if ($stopped -gt 0) {
    Write-Output "CLEAN-CLONE stopped clone Gradle/JVM processes after build: $stopped"
}
$elapsed = [math]::Round(((Get-Date) - $started).TotalSeconds, 1)
Get-Content -LiteralPath $log | Select-String -Pattern '^RELEASE |^BRIDGE |^SHA256 |^RELEASE GATE|^RELEASE BUILD|BUILD SUCCESSFUL|BUILD FAILED' | ForEach-Object { $_.Line }
if ($buildExit -ne 0) {
    Write-Output "CLEAN-CLONE BUILD FAILED exit=$buildExit elapsed=${elapsed}s log=$log"
    if (-not $Keep) {
        [void](Stop-CloneGradle $clean)
        foreach ($j in '.toolchain', '.cache\onnxruntime-1.28.2', '.keystore') { Remove-DirJunction (Join-Path $clean $j) }
        Remove-Item -LiteralPath $clean -Recurse -Force
    }
    exit 1
}

$cloneDist = Join-Path $clean "dist\F300-ShengTan-$version"
$mismatches = @()
$compared = 0
foreach ($line in Get-Content -LiteralPath (Join-Path $mainDist 'SHA256SUMS.txt')) {
    if ($line -match '^([0-9a-f]{64})  (.+)$') {
        $mainHash = $matches[1]; $name = $matches[2]
        $cloneApk = Join-Path $cloneDist $name
        if (-not (Test-Path -LiteralPath $cloneApk)) { $mismatches += "$name missing in clean clone"; continue }
        $cloneHash = (Get-FileHash -LiteralPath $cloneApk -Algorithm SHA256).Hash.ToLower()
        $compared++
        if ($cloneHash -ne $mainHash) { $mismatches += "$name main=$mainHash clone=$cloneHash" } else { Write-Output "MATCH $name $cloneHash" }
    }
}
Write-Output "CLEAN-CLONE compared=$compared mismatches=$($mismatches.Count) elapsed=${elapsed}s"
if ($mismatches.Count -gt 0) {
    $mismatches | ForEach-Object { Write-Output "MISMATCH $_" }
    if (-not $Keep) {
        [void](Stop-CloneGradle $clean)
        foreach ($j in '.toolchain', '.cache\onnxruntime-1.28.2', '.keystore') { Remove-DirJunction (Join-Path $clean $j) }
        Remove-Item -LiteralPath $clean -Recurse -Force
    }
    exit 1
}
if (-not $Keep) {
    [void](Stop-CloneGradle $clean)
    foreach ($j in '.toolchain', '.cache\onnxruntime-1.28.2', '.keystore') { Remove-DirJunction (Join-Path $clean $j) }
    Remove-Item -LiteralPath $clean -Recurse -Force
    Write-Output 'CLEAN-CLONE cleaned up'
}
Write-Output "CLEAN-CLONE PASS commit=$commit compared=$compared elapsed=${elapsed}s gate=$gate log=$log"
