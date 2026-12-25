param(
    [string]$FrpcPath = 'C:\workspace\software\frp\frpc.exe',
    [string]$ConfigPath = '',
    [string]$LogDir = '',
    [string]$ManagerPath = '',
    [int]$IntervalSeconds = 10,
    [string]$StopFile = ''
)

# Agent-side frpc watchdog (Round 136). Started detached by
#   agent_frpc_manager.ps1 -Action Watch
# It checks every IntervalSeconds whether the managed frpc for ConfigPath is alive; if not, it asks
# the manager (-Action Start) to relaunch it, waiting for login + proxy success. The watchdog writes
# its own heartbeat/state file (agent-frpc-watchdog.json) and an append-only log
# (agent-frpc-watchdog.log). It exits cleanly when StopFile exists (created by -Action Unwatch/Stop)
# or when MaxLifetimeSeconds (if > 0; for tests) is reached. It never starts or stops any frpc whose
# command line does not reference this ConfigPath, and it never touches the frpc binary or config.

$ErrorActionPreference = 'Continue'
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$workspace = Split-Path -Parent $root
if (-not $ConfigPath) { $ConfigPath = Join-Path $workspace '.cache\frp\frpc-agent-dsh.toml' }
if (-not $LogDir) { $LogDir = Join-Path $workspace '.cache\frp' }
if (-not $ManagerPath) { $ManagerPath = Join-Path $PSScriptRoot 'agent_frpc_manager.ps1' }
$FrpcPath = [IO.Path]::GetFullPath($FrpcPath)
$ConfigPath = [IO.Path]::GetFullPath($ConfigPath)
$LogDir = [IO.Path]::GetFullPath($LogDir)
$ManagerPath = [IO.Path]::GetFullPath($ManagerPath)
if (-not $StopFile) { $StopFile = Join-Path $LogDir 'agent-frpc-watchdog.stop' }
$StateFile = Join-Path $LogDir 'agent-frpc-watchdog.json'
$LogFile = Join-Path $LogDir 'agent-frpc-watchdog.log'
if (-not (Test-Path -LiteralPath $LogDir)) { try { New-Item -ItemType Directory -Force -Path $LogDir | Out-Null } catch { } }
if ($IntervalSeconds -lt 2) { $IntervalSeconds = 2 }

function Write-Watch([string]$message) {
    try {
        Add-Content -LiteralPath $LogFile -Value ("{0} [pid={1}] {2}" -f (Get-Date -Format 'yyyy-MM-dd HH:mm:ss'), $PID, $message) -Encoding UTF8
    } catch { }
}

function Get-FrpcProcess {
    try {
        $procs = @(Get-CimInstance Win32_Process -Filter "Name='frpc.exe'" -ErrorAction SilentlyContinue)
        foreach ($p in $procs) {
            $exe = [string]$p.ExecutablePath
            $cmd = [string]$p.CommandLine
            if ($exe -and ($exe.ToLowerInvariant() -eq $FrpcPath.ToLowerInvariant()) -and $cmd -and $cmd.ToLowerInvariant().Contains($ConfigPath.ToLowerInvariant())) {
                return [int]$p.ProcessId
            }
        }
    } catch { }
    return 0
}

$startedAt = Get-Date
$restarts = 0
$lastChildPid = 0
$lastStartExit = $null
Write-Watch "watchdog started interval=${IntervalSeconds}s config=$ConfigPath manager=$ManagerPath stopFile=$StopFile"
if (Test-Path -LiteralPath $StopFile) { Remove-Item -LiteralPath $StopFile -Force -ErrorAction SilentlyContinue }

while ($true) {
    if (Test-Path -LiteralPath $StopFile) {
        Write-Watch 'stop file detected; exiting'
        break
    }
    if ($env:F300_WATCHDOG_MAX_SECONDS -and $env:F300_WATCHDOG_MAX_SECONDS -match '^\d+$' -and ((Get-Date) - $startedAt).TotalSeconds -ge [int]$env:F300_WATCHDOG_MAX_SECONDS) {
        Write-Watch 'test max lifetime reached; exiting'
        break
    }
    $child = Get-FrpcProcess
    if ($child -le 0) {
        $restarts++
        Write-Watch "managed frpc missing; restart attempt #$restarts"
        try {
            $out = (& powershell.exe -NoProfile -ExecutionPolicy Bypass -File $ManagerPath -Action Start -FrpcPath $FrpcPath -ConfigPath $ConfigPath -LogDir $LogDir -WaitSeconds 12 2>&1 | Out-String)
            $lastStartExit = $LASTEXITCODE
            $tail = (@($out -split "`r?`n" | Where-Object { $_.Trim() } | Select-Object -Last 2) -join ' | ')
            Write-Watch "manager Start exit=$lastStartExit $tail"
        } catch {
            $lastStartExit = -1
            Write-Watch "manager Start exception: $($_.Exception.Message)"
        }
        $child = Get-FrpcProcess
        if ($child -gt 0) { Write-Watch "frpc back online pid=$child after restart #$restarts" }
        else { Write-Watch "frpc still down after restart attempt #$restarts" }
    }
    $lastChildPid = $child
    $state = [ordered]@{
        pid = $PID
        startedAt = $startedAt.ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ss.fffZ')
        lastCheck = (Get-Date).ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ss.fffZ')
        intervalSeconds = $IntervalSeconds
        childPid = $lastChildPid
        restarts = $restarts
        lastStartExit = $lastStartExit
        configPath = $ConfigPath
        logFile = $LogFile
    }
    try {
        $tmp = $StateFile + '.tmp'
        [IO.File]::WriteAllText($tmp, (($state | ConvertTo-Json) + "`n"), [Text.UTF8Encoding]::new($false))
        Move-Item -LiteralPath $tmp -Destination $StateFile -Force
    } catch { }
    $slept = 0
    while ($slept -lt $IntervalSeconds) {
        Start-Sleep -Milliseconds 500
        $slept += 0.5
        if (Test-Path -LiteralPath $StopFile) { break }
    }
}

# Leave the managed frpc running (it is an independent process); only remove our own state file.
try {
    if (Test-Path -LiteralPath $StateFile) {
        $cur = Get-Content -LiteralPath $StateFile -Raw -Encoding UTF8 | ConvertFrom-Json
        if ([int]$cur.pid -eq $PID) { Remove-Item -LiteralPath $StateFile -Force -ErrorAction SilentlyContinue }
    }
} catch { }
Write-Watch 'watchdog exited'
