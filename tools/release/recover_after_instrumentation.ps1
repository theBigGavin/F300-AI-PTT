param(
    [string]$Adb = '',
    [switch]$Apply
)

# Recovery/cleanup helper after running app instrumentation on the DOSMONO T2 test device.
# Round 100 (2026-12-23): running TtsQualityInstrumentedTest triggered the known Android 7
# InstrumentationWatcher/system_server crash; the device disappeared from ADB/USB and needed a
# physical power-cycle/replug. When it is reachable again, run:
#   powershell -NoProfile -ExecutionPolicy Bypass -File tools\release\recover_after_instrumentation.ps1 -Apply
# This removes the release test package (com.f300.aiptt.test) and test WAV/report directories,
# then verifies the production package version, kiosk/activity state, audit/config integrity,
# visitor health and boot count. It does not modify production app data or the installed APK.

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
if (-not $Adb) { $Adb = Join-Path $root 'dist\F300-ShengTan-flash-kit\tools\adb.exe' }
if (-not (Test-Path -LiteralPath $Adb)) { throw "adb not found: $Adb" }

function Invoke-Adb {
    param([Parameter(ValueFromRemainingArguments = $true)][string[]]$Args)
    & $Adb @Args 2>$null
}

$devices = @(Invoke-Adb devices | Where-Object { $_ -match '\sdevice$' })
if ($devices.Count -eq 0) {
    Write-Output 'DEVICE_NOT_CONNECTED: adb reports no authorized device.'
    Write-Output 'Recovery: power-cycle the DOSMONO T2 (long-press power or unplug/replug USB), wait for boot + Kiosk auto-start, then re-run this script.'
    exit 2
}
Write-Output ("device=" + (($devices | ForEach-Object { ($_ -split '\s+')[0] }) -join ','))

if (-not $Apply) {
    Write-Output 'DRY-RUN only: pass -Apply to uninstall com.f300.aiptt.test, remove test WAV/report directories, and verify state.'
    exit 0
}

# 1) Remove the release test package if present. Never uninstall the production package.
$testPkgs = @(Invoke-Adb shell pm list packages com.f300.aiptt.test)
if ($testPkgs -match 'package:com\.f300\.aiptt\.test') {
    Write-Output 'uninstalling com.f300.aiptt.test ...'
    Invoke-Adb uninstall com.f300.aiptt.test | Out-Null
} else {
    Write-Output 'test package com.f300.aiptt.test not installed'
}

# 2) Remove instrumentation-generated WAV/report directories under the app's external files dir.
Invoke-Adb shell 'rm -rf /sdcard/Android/data/com.f300.aiptt/files/tts-probes /sdcard/Android/data/com.f300.aiptt/files/benchmark /sdcard/Android/data/com.f300.aiptt/files/benchmark-models' | Out-Null
Write-Output 'removed tts-probes/, benchmark/, benchmark-models/ under app external files'

# 3) Verify production package and installed APK hash against dist.
$pkg = (Invoke-Adb shell dumpsys package com.f300.aiptt | Select-String -Pattern 'versionCode=|versionName=|lastUpdateTime=|firstInstallTime=' | Select-Object -First 4 | ForEach-Object { $_.Line.Trim() }) -join '; '
Write-Output "package: $pkg"
$apkPath = ((Invoke-Adb shell pm path com.f300.aiptt | Select-Object -First 1) -replace '^package:', '').Trim()
$distKiosk = Join-Path $root 'dist\F300-ShengTan-0.4.1\F300-ShengTan-0.4.1-kiosk.apk'
$expected = ''
if (Test-Path -LiteralPath $distKiosk) { $expected = (Get-FileHash -LiteralPath $distKiosk -Algorithm SHA256).Hash.ToLower() }
$deviceSha = ''
if ($apkPath) {
    # Android 7 toybox on this ROM has no sha256sum; Magisk's busybox does.
    $deviceSha = (Invoke-Adb shell "su -c '/data/adb/magisk/busybox sha256sum $apkPath'" | ForEach-Object { ($_ -split '\s+')[0] } | Where-Object { $_ -match '^[0-9a-f]{64}$' } | Select-Object -First 1)
    if (-not $deviceSha) {
        $deviceSha = (Invoke-Adb shell "sha256sum $apkPath" | ForEach-Object { ($_ -split '\s+')[0] } | Where-Object { $_ -match '^[0-9a-f]{64}$' } | Select-Object -First 1)
    }
}
if ($deviceSha) { Write-Output "installed_apk_sha256=$deviceSha expected_kiosk_sha256=$expected match=$($deviceSha -eq $expected)" }

# 4) Kiosk/activity/process state.
$acts = (Invoke-Adb shell dumpsys activity activities | Select-String -Pattern 'mResumedActivity|mLockTaskModeState' | Select-Object -First 2 | ForEach-Object { $_.Line.Trim() }) -join ' | '
Write-Output "activity: $acts"
$ps = (Invoke-Adb shell ps | Select-String 'com.f300.aiptt|frpc' | ForEach-Object { $_.Line.Trim() }) -join ' ; '
Write-Output "processes: $ps"

# 5) Audit/config integrity (read-only) and boot/clock state.
$audit = (Invoke-Adb shell "su -c 'ls -l /data/data/com.f300.aiptt/files/kiosk_audit.log /data/data/com.f300.aiptt/files/kiosk_audit.chain; cat /data/data/com.f300.aiptt/files/config.json'" | Select-Object -First 10) -join ' | '
Write-Output "audit_config: $audit"
$boot = (Invoke-Adb shell 'date +%H:%M:%S%z; settings get global auto_time; settings get global boot_count') -join ' | '
Write-Output "boot_clock_auto_time: $boot"

# 6) Visitor health through the built-in frpc visitor (loopback forward).
& $Adb forward tcp:19102 tcp:18102 2>$null | Out-Null
try {
    $health = Invoke-RestMethod -Uri 'http://127.0.0.1:19102/health' -TimeoutSec 6
    Write-Output "visitor_health: status=$($health.status) version=$($health.version)"
} catch {
    Write-Output "visitor_health: FAILED ($($_.Exception.Message))"
} finally {
    & $Adb forward --remove tcp:19102 2>$null | Out-Null
}
Write-Output 'RECOVERY_CHECK_COMPLETE: review the values above; the device should be on 0.4.1/38 kiosk with Kiosk LOCKED, audit 43 lines/3056 B + 189 B chain, original 47 B config and visitor /health ok/v1.2.0.'
