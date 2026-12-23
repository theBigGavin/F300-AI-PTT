param(
    [ValidateSet('Check', 'Apply', 'Rollback')]
    [string]$Action = 'Check',
    [string]$Adb = ''
)

# Experimental Magisk overlay for the DOSMONO T2 instrumentation NPE.
# See docs/rom-instrumentation-fix-plan.md. Built artifacts live outside git in
# ..\.cache\r104-rom (regenerate with tools\release\rom_instrumentation_fix\build_patch.py).
# The device was offline when this script was written; only the no-device path has been exercised.
# It does NOT reboot automatically: after Apply/Rollback, reboot manually and run -Action Check.

# adb push writes progress to stderr; Windows PowerShell would treat that as a terminating error under 'Stop'.
$ErrorActionPreference = 'Continue'
$root = Split-Path -Parent (Split-Path -Parent (Split-Path -Parent $PSScriptRoot))
if (-not $Adb) { $Adb = Join-Path $root 'dist\F300-ShengTan-flash-kit\tools\adb.exe' }
$moduleId = 'f300_services_instrumentation_fix'
$workspace = Split-Path -Parent $root
$src = Join-Path $workspace ".cache\r104-rom\magisk-module\$moduleId"
if (-not (Test-Path -LiteralPath $Adb)) { throw "adb not found: $Adb" }

function Invoke-Adb { param([Parameter(ValueFromRemainingArguments = $true)][string[]]$Args) & $Adb @Args 2>$null }
function Require-Device {
    $devices = @(Invoke-Adb devices | Where-Object { $_ -match '\sdevice$' })
    if ($devices.Count -eq 0) {
        Write-Output 'DEVICE_NOT_CONNECTED: adb reports no authorized device. Power-cycle/replug the DOSMONO T2 first.'
        exit 2
    }
    return (($devices | ForEach-Object { ($_ -split '\s+')[0] }) -join ',')
}
function Show-State {
    param([string]$Serial)
    $boot = (Invoke-Adb -s $Serial shell 'date +%H:%M:%S%z; settings get global boot_count') -join ' | '
    $pkg = (Invoke-Adb -s $Serial shell dumpsys package com.f300.aiptt | Select-String -Pattern 'versionCode=|versionName=|lastUpdateTime=' | Select-Object -First 3 | ForEach-Object { $_.Line.Trim() }) -join '; '
    $mod = (Invoke-Adb -s $Serial shell "su -c 'ls -ld /data/adb/modules/$moduleId 2>/dev/null; cat /data/adb/modules/$moduleId/module.prop 2>/dev/null | head -3'") -join ' | '
    $svc = (Invoke-Adb -s $Serial shell "su -c 'sha256sum /data/adb/modules/$moduleId/system/framework/services.jar 2>/dev/null'") -join ' '
    Write-Output "device=$Serial boot_clock=$boot"
    Write-Output "package=$pkg"
    Write-Output "module_dir=$mod"
    Write-Output "module_services_jar=$svc"
    Write-Output 'after reboot also run: tools\release\recover_after_instrumentation.ps1 -Apply  (once the fix is verified, to remove the test APK/WAVs)'
}

$serial = Require-Device
switch ($Action) {
    'Check' {
        Show-State -Serial $serial
        Write-Output 'CHECK_ONLY: no files were written.'
        exit 0
    }
    'Apply' {
        if (-not (Test-Path -LiteralPath (Join-Path $src 'module.prop'))) { throw "built module not found: $src (run tools\release\rom_instrumentation_fix\build_patch.py first)" }
        $stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
        $remote = "/data/local/tmp/$moduleId-$stamp"
        Invoke-Adb -s $serial push $src $remote | Out-Null
        $cmd = "mkdir -p /data/adb/modules/$moduleId && cp -r $remote/. /data/adb/modules/$moduleId/ && chmod -R 755 /data/adb/modules/$moduleId && rm -rf $remote && ls -l /data/adb/modules/$moduleId /data/adb/modules/$moduleId/system/framework"
        $out = Invoke-Adb -s $serial shell "su -c '$cmd'"
        $out | ForEach-Object { $_ }
        Write-Output 'MODULE_INSTALLED. Reboot manually now: adb reboot'
        Write-Output 'After reboot wait for boot/Kiosk and run: tools\release\rom_instrumentation_fix\deploy_magisk_module.ps1 -Action Check'
        Write-Output 'If boot loops: hold Vol-Up? / use Magisk safe mode or fastboot flash clean boot+system from dist kit; see docs/rom-instrumentation-fix-plan.md.'
        exit 0
    }
    'Rollback' {
        $out = Invoke-Adb -s $serial shell "su -c 'rm -rf /data/adb/modules/$moduleId && ls -ld /data/adb/modules/$moduleId 2>/dev/null || echo MODULE_REMOVED'"
        $out | ForEach-Object { $_ }
        Write-Output 'MODULE_REMOVED. Reboot manually now: adb reboot'
        exit 0
    }
}
