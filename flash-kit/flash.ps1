param(
    [switch]$CheckOnly
)

$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
$Fastboot = Join-Path $Root "tools\fastboot.exe"
$Adb = Join-Path $Root "tools\adb.exe"
$Log = Join-Path $Root ("flash-log-" + (Get-Date -Format "yyyyMMdd-HHmmss") + ".txt")

function Test-Package {
    $manifestPath = Join-Path $Root "manifest.json"
    if (-not (Test-Path $manifestPath)) { throw "缺少 manifest.json，刷机包不完整。" }
    $manifest = Get-Content -LiteralPath $manifestPath -Raw -Encoding UTF8 | ConvertFrom-Json
    foreach ($entry in $manifest.files) {
        $relative = $entry.path -replace "/", "\"
        $path = Join-Path $Root $relative
        if (-not (Test-Path -LiteralPath $path -PathType Leaf)) {
            throw "缺少文件：$($entry.path)"
        }
        $file = Get-Item -LiteralPath $path
        if ($file.Length -ne [int64]$entry.size) {
            throw "文件大小不匹配：$($entry.path)"
        }
        $actual = (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash.ToLowerInvariant()
        if ($actual -ne $entry.sha256.ToLowerInvariant()) {
            throw "SHA-256 不匹配：$($entry.path)"
        }
    }
    Write-Host ("刷机包校验通过：" + $manifest.files.Count + " 个文件。") -ForegroundColor Green
}

function Invoke-Checked {
    param(
        [string]$File,
        [string[]]$Arguments,
        [string]$Stage
    )
    Write-Host "`n[$Stage]" -ForegroundColor Cyan
    $previousPreference = $ErrorActionPreference
    $exitCode = 1
    try {
        # Fastboot reports normal progress on stderr. Do not turn those records
        # into terminating PowerShell errors and abort the native process.
        $ErrorActionPreference = "Continue"
        & $File @Arguments 2>&1 | Tee-Object -FilePath $Log -Append
        $exitCode = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $previousPreference
    }
    if ($exitCode -ne 0) {
        throw "$Stage 失败，退出码 $exitCode。日志：$Log"
    }
}

function Wait-Device {
    param([string]$Serial)
    $deadline = (Get-Date).AddMinutes(4)
    while ((Get-Date) -lt $deadline) {
        $pattern = "^" + [regex]::Escape($Serial) + "\s+device\s*$"
        $online = & $Adb devices | Where-Object { $_ -match $pattern }
        if ($online) { return }
        Start-Sleep -Seconds 3
    }
    throw "等待 ADB 设备超时。请检查 USB 连接，不要重复刷写。"
}

function Wait-BootCompleted {
    param([string]$Serial)
    $deadline = (Get-Date).AddMinutes(4)
    while ((Get-Date) -lt $deadline) {
        $value = (& $Adb -s $Serial shell getprop sys.boot_completed 2>$null).ToString().Trim()
        if ($value -eq "1") { return }
        Start-Sleep -Seconds 3
    }
    throw "系统启动等待超时。请保留当前状态并查看日志：$Log"
}

try {
    Test-Package
    if ($CheckOnly) {
        Write-Host "仅校验模式：未连接、写入或重启任何设备。" -ForegroundColor Green
        exit 0
    }

    Write-Host "`n声谈 F300 开发恢复包" -ForegroundColor Cyan
    Write-Host "会覆盖 boot 和 system；不会擦除 userdata，不会操作 NV、Modem、IMEI。"
    Write-Host "本包不能恢复汉王原机验证系统。仅用于已经验证兼容的 F300，禁止用于其他型号。"
    Write-Host "刷写期间不要拔线、关闭窗口或让电脑休眠。" -ForegroundColor Yellow

    $deviceLines = & $Fastboot devices
    $serialPattern = "^(\S+)\s+fastboot\s*$"
    $serials = @($deviceLines | ForEach-Object {
        if ($_ -match $serialPattern) { $matches[1] }
    })
    if ($serials.Count -eq 0) {
        throw "未发现 Fastboot 设备。请安装 drivers\sprdadb.inf，并让 F300 进入 Fastboot。"
    }
    if ($serials.Count -ne 1) {
        throw "检测到多个 Fastboot 设备。请只保留目标 F300 后重试。"
    }
    $serial = $serials[0]
    Write-Host "目标 Fastboot 序列号：$serial"
    $confirmation = Read-Host "确认这是目标 F300 且接受覆盖 boot/system，请输入 F300"
    if ($confirmation -cne "F300") { throw "确认文字不匹配，已取消；设备未被修改。" }

    "声谈 F300 开发恢复包日志 $(Get-Date -Format o)" | Set-Content -LiteralPath $Log -Encoding UTF8
    "Fastboot serial: $serial" | Add-Content -LiteralPath $Log -Encoding UTF8

    Invoke-Checked $Fastboot @("-s", $serial, "flash", "boot", (Join-Path $Root "images\boot.img")) "写入已验证的 Magisk boot"
    Invoke-Checked $Fastboot @("-s", $serial, "-S", "32M", "flash", "system", (Join-Path $Root "images\system.img")) "以 32 MiB 分块写入开放 Android system"
    Invoke-Checked $Fastboot @("-s", $serial, "reboot") "重启进入 Android"

    Write-Host "`n等待系统启动和 ADB 上线……" -ForegroundColor Cyan
    Wait-Device $serial
    Wait-BootCompleted $serial

    $rootIdentity = (& $Adb -s $serial shell su -c id 2>&1 | Out-String)
    if ($rootIdentity -notmatch "uid=0") {
        throw "Magisk Root 验证失败：$rootIdentity。未继续修改系统配置。"
    }
    Write-Host "Magisk Root 验证通过。" -ForegroundColor Green

    Invoke-Checked $Adb @("-s", $serial, "install", "-r", (Join-Path $Root "payload\Magisk-v28.1.apk")) "安装完整 Magisk 28.1"
    Invoke-Checked $Adb @("-s", $serial, "install", "-r", (Join-Path $Root "payload\ShengTan.apk")) "安装声谈"
    Invoke-Checked $Adb @("-s", $serial, "push", (Join-Path $Root "config\build.prop"), "/data/local/tmp/shengtan-build.prop") "推送通知栏配置"
    Invoke-Checked $Adb @("-s", $serial, "push", (Join-Path $Root "config\configure-device.sh"), "/data/local/tmp/shengtan-configure.sh") "推送设备修复脚本"
    Invoke-Checked $Adb @("-s", $serial, "shell", "su", "-c", "sh /data/local/tmp/shengtan-configure.sh") "恢复通知栏和 Magisk 兼容配置"
    & $Adb -s $serial shell rm -f /data/local/tmp/shengtan-build.prop /data/local/tmp/shengtan-configure.sh | Out-Null
    Invoke-Checked $Adb @("-s", $serial, "reboot") "重启以应用通知栏配置"
    Wait-Device $serial
    Wait-BootCompleted $serial

    $notificationProperty = (& $Adb -s $serial shell getprop ro.hyst.statubar.notexpend).ToString().Trim()
    if ($notificationProperty -ne "false") {
        throw "通知栏配置未生效，当前值：$notificationProperty"
    }
    $rootAfter = (& $Adb -s $serial shell su -c id 2>&1 | Out-String)
    if ($rootAfter -notmatch "uid=0") { throw "配置完成后 Root 复验失败：$rootAfter" }

    Invoke-Checked $Adb @("-s", $serial, "shell", "am", "start", "-n", "com.f300.aiptt/.MainActivity") "启动声谈"
    Write-Host "`n刷入完成：声谈、ADB、Magisk Root 和通知栏配置均已通过脚本检查。" -ForegroundColor Green
    Write-Host "Kiosk 不自动锁定：请在声谈中进入 设置 → Kiosk 模式 → 开启 Kiosk。"
    Write-Host "退出路径：设置 → Kiosk 模式 → 退出 Kiosk。日志：$Log"
} catch {
    Write-Host "`n错误：$($_.Exception.Message)" -ForegroundColor Red
    Write-Host "不要在报错后盲目重试或改刷其他分区。"
    exit 1
}
