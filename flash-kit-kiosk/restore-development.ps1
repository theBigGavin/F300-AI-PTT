$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
$Adb = Join-Path $Root "tools\adb.exe"

function Invoke-Adb {
    param([string[]]$Arguments, [string]$Stage)
    & $Adb @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Stage 失败，退出码 $LASTEXITCODE" }
}

function Wait-BootCompleted {
    param([string]$Serial)
    & $Adb -s $Serial wait-for-device
    $deadline = (Get-Date).AddMinutes(4)
    while ((Get-Date) -lt $deadline) {
        $value = (& $Adb -s $Serial shell getprop sys.boot_completed 2>$null).ToString().Trim()
        if ($value -eq "1") { return }
        Start-Sleep -Seconds 3
    }
    throw "等待系统启动超时；不要重复刷写，请检查当前连接。"
}

try {
    $serials = @(& $Adb devices | ForEach-Object {
        if ($_ -match "^(\S+)\s+device\s*$") { $matches[1] }
    })
    if ($serials.Count -ne 1) { throw "请只连接一台已启用 ADB 的 F300。" }
    $serial = $serials[0]
    $rootIdentity = (& $Adb -s $serial shell su -c id 2>&1 | Out-String)
    if ($rootIdentity -notmatch "uid=0") { throw "需要保留的 Magisk Root 才能恢复导航栏。" }

    Write-Host "恢复设备 $serial 的传统桌面和系统导航栏；不删除应用或用户数据。" -ForegroundColor Cyan
    Invoke-Adb @("-s", $serial, "shell", "am", "task", "lock", "stop") "解除旧版本可能遗留的屏幕固定"
    Invoke-Adb @("-s", $serial, "push", (Join-Path $Root "config\build-development.prop"), "/data/local/tmp/shengtan-build.prop") "推送导航栏恢复配置"
    Invoke-Adb @("-s", $serial, "push", (Join-Path $Root "config\configure-device.sh"), "/data/local/tmp/shengtan-configure.sh") "推送恢复脚本"
    Invoke-Adb @("-s", $serial, "shell", "su", "-c", "sh /data/local/tmp/shengtan-configure.sh development") "恢复系统导航栏和 Launcher 文件"
    & $Adb -s $serial shell rm -f /data/local/tmp/shengtan-build.prop /data/local/tmp/shengtan-configure.sh | Out-Null
    Invoke-Adb @("-s", $serial, "reboot") "重启以恢复导航栏"
    Wait-BootCompleted $serial

    $hardwareKeysProperty = (& $Adb -s $serial shell getprop qemu.hw.mainkeys).ToString().Trim()
    if ($hardwareKeysProperty -ne "0") { throw "导航栏恢复配置未生效，当前值：$hardwareKeysProperty" }
    Invoke-Adb @("-s", $serial, "shell", "su", "-c", "pm enable com.android.launcher3") "重新启用后备 Launcher"
    $launcherDeadline = (Get-Date).AddSeconds(30)
    do {
        $enabledPackages = (& $Adb -s $serial shell pm list packages -e | Out-String)
        if ($enabledPackages -match "package:com.android.launcher3") { break }
        Start-Sleep -Seconds 2
    } while ((Get-Date) -lt $launcherDeadline)
    if ($enabledPackages -notmatch "package:com.android.launcher3") { throw "Launcher 未恢复为启用状态。" }
    Invoke-Adb @("-s", $serial, "shell", "cmd", "package", "set-home-activity", "--user", "0", "com.android.launcher3/.Launcher") "恢复 Launcher"
    $homeActivity = (& $Adb -s $serial shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME | Out-String)
    if ($homeActivity -notmatch "com.android.launcher3/.Launcher") { throw "默认 Home 恢复失败：$homeActivity" }
    Invoke-Adb @("-s", $serial, "shell", "input", "keyevent", "3") "通过 Home 键打开传统桌面"
    Write-Host "已恢复 Launcher 和系统导航栏。若声谈仍自动锁定，请在声谈设置中退出 Kiosk。" -ForegroundColor Green
} catch {
    Write-Host "恢复失败：$($_.Exception.Message)" -ForegroundColor Red
    exit 1
}
