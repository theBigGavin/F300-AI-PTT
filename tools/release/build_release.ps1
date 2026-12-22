param(
    [switch]$SkipTests,
    [switch]$SkipBridgeUnit,
    [string]$GateReport = '',
    [string]$BridgeReport = ''
)

# One-command local release build for F300 ShengTan (Windows PowerShell 5.1 / PowerShell 7).
# Stages: Gradle tests+builds -> re-sign androidTest with the release key -> refresh dist ->
# SHA256SUMS -> release artifact gate. Secrets stay in keystore.properties / .cache and are
# never printed. This is a local reproducible pipeline, not a hosted CI service.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
# Always build in the repository that owns this script, regardless of the caller's cwd. Without
# this, running the script from a clean clone while the shell sits in the main checkout made
# gradlew.bat build the main tree and then fail to find the clone's androidTest output.
Set-Location -LiteralPath $root
$jdk = Join-Path $root '.toolchain\jdk17'
if (-not (Test-Path -LiteralPath (Join-Path $jdk 'bin\java.exe'))) { throw "JDK17 not found at $jdk" }
$env:JAVA_HOME = $jdk
$python = (Get-Command python -ErrorAction SilentlyContinue | Select-Object -First 1).Source
if (-not $python) { throw 'python not found on PATH' }
$gradle = Join-Path $root 'gradlew.bat'

$buildFile = Get-Content -LiteralPath (Join-Path $root 'app\build.gradle') -Raw
$versionName = ([regex]::Match($buildFile, "versionName\s+'([^']+)'")).Groups[1].Value
$versionCode = ([regex]::Match($buildFile, 'versionCode\s+(\d+)')).Groups[1].Value
if (-not $versionName -or -not $versionCode) { throw 'Could not parse versionName/versionCode from app/build.gradle' }
Write-Output "RELEASE version=$versionName code=$versionCode root=$root"

$tasks = @('assembleDebug', 'assembleKiosk', 'assembleRelease', 'assembleStandalone', 'assembleDebugAndroidTest')
if (-not $SkipTests) { $tasks = @('testDebugUnitTest', 'testKioskUnitTest') + $tasks }
& $gradle @tasks --console=plain
if ($LASTEXITCODE -ne 0) { throw "Gradle failed with exit code $LASTEXITCODE" }

if (-not $SkipBridgeUnit) {
    $node = 'C:\workspace\software\dsh\resources\runtime\primary-runtime\dependencies\node\bin\node.exe'
    if (-not (Test-Path -LiteralPath $node)) { $node = (Get-Command node -ErrorAction SilentlyContinue | Select-Object -First 1).Source }
    if ($node) {
        if (-not $BridgeReport) { $BridgeReport = Join-Path $root '.cache\release-bridge-unit.log' }
        & $node (Join-Path $root 'tools\dsh-a2ui-bridge\scripts\bridge-unit.mjs') *> $BridgeReport
        if ($LASTEXITCODE -ne 0) { throw "Bridge unit tests failed ($LASTEXITCODE); see $BridgeReport" }
        $tail = Get-Content -LiteralPath $BridgeReport -Tail 1
        Write-Output "BRIDGE $tail"
    } else {
        Write-Output 'BRIDGE skipped (node not found)'
    }
}

# Re-sign the debug androidTest APK with the release key so it can be installed on top of the
# release-signed production app. The keystore passwords are read into memory and passed to
# apksigner; they are never echoed.
$keystore = Join-Path $root 'keystore.properties'
if (-not (Test-Path -LiteralPath $keystore)) { throw 'keystore.properties missing; cannot sign release androidTest APK' }
$props = @{}
Get-Content -LiteralPath $keystore | ForEach-Object { if ($_ -match '^([^=]+)=(.*)$') { $props[$matches[1]] = $matches[2] } }
foreach ($key in 'storeFile', 'storePassword', 'keyPassword', 'keyAlias') {
    if (-not $props.ContainsKey($key) -or [string]::IsNullOrWhiteSpace($props[$key])) { throw "keystore.properties missing $key" }
}
$apksigner = Join-Path $root '.toolchain\android-sdk\build-tools\35.0.0\apksigner.bat'
$inputTest = Join-Path $root 'app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk'
$releaseTest = Join-Path $root '.cache\app-release-androidTest.apk'
if (-not (Test-Path -LiteralPath $apksigner)) { throw "apksigner not found at $apksigner" }
if (-not (Test-Path -LiteralPath $inputTest)) { throw "androidTest APK not found at $inputTest" }
& $apksigner sign --ks $props['storeFile'] --ks-pass "pass:$($props['storePassword'])" --key-pass "pass:$($props['keyPassword'])" --ks-key-alias $props['keyAlias'] --out $releaseTest $inputTest
if ($LASTEXITCODE -ne 0) { throw "apksigner failed with exit code $LASTEXITCODE" }

$dist = Join-Path $root "dist\F300-ShengTan-$versionName"
New-Item -ItemType Directory -Path $dist -Force | Out-Null
Copy-Item -LiteralPath (Join-Path $root 'app\build\outputs\apk\kiosk\app-kiosk.apk') -Destination (Join-Path $dist "F300-ShengTan-$versionName-kiosk.apk") -Force
Copy-Item -LiteralPath (Join-Path $root 'app\build\outputs\apk\standalone\app-standalone.apk') -Destination (Join-Path $dist "F300-ShengTan-$versionName-standalone.apk") -Force
Copy-Item -LiteralPath (Join-Path $root 'app\build\outputs\apk\release\app-release.apk') -Destination (Join-Path $dist "F300-ShengTan-$versionName-release.apk") -Force
Copy-Item -LiteralPath (Join-Path $root 'app\build\outputs\apk\debug\app-debug.apk') -Destination (Join-Path $dist "F300-ShengTan-$versionName-debug.apk") -Force
Copy-Item -LiteralPath $inputTest -Destination (Join-Path $dist "F300-ShengTan-$versionName-debug-androidTest.apk") -Force
Copy-Item -LiteralPath $releaseTest -Destination (Join-Path $dist "F300-ShengTan-$versionName-release-androidTest.apk") -Force
Copy-Item -LiteralPath (Join-Path $root "docs\release-notes-$versionName.md") -Destination (Join-Path $dist 'RELEASE-NOTES.md') -Force

$sums = Get-ChildItem -LiteralPath $dist -Filter '*.apk' | Sort-Object Name | ForEach-Object {
    $hash = (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash.ToLower()
    "$hash  $($_.Name)"
}
Set-Content -LiteralPath (Join-Path $dist 'SHA256SUMS.txt') -Value $sums -Encoding ASCII
Write-Output "DIST $dist"
$sums | ForEach-Object { Write-Output "SHA256 $_" }

if (-not $GateReport) { $GateReport = Join-Path $root '.cache\release-gate-current.json' }
& $python (Join-Path $root 'tools\release\verify_release_artifacts.py') --dist $dist --json-out $GateReport
if ($LASTEXITCODE -ne 0) { throw "Release gate failed ($LASTEXITCODE); report: $GateReport" }
Write-Output "RELEASE BUILD COMPLETE version=$versionName code=$versionCode gate=PASS"
