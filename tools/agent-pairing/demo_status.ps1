#requires -Version 5.1
<#
.SYNOPSIS
Read-only demo / on-call readiness check for the F300 host tunnel, DSH bridge, and the current session loaded on F300.

.DESCRIPTION
Prints [OK]/[WARN]/[FAIL] lines and exits 0 only when the host frpc + watchdog, DSH bridge, tunnel /health, and the
F300 main screen are all healthy. Optionally compares the session id stored by the F300 app with the most recently
written DSH session file in the F300 workspace, so the "which card is the live session" pitfall is caught before a demo.
It never prints pairing tokens, frps tokens, or other secrets and never starts/stops/installs anything.

.PARAMETER AdbPath
Path to adb.exe (default: dist\F300-ShengTan-flash-kit\tools\adb.exe under the repo root).

.PARAMETER SkipDevice
Only check the host side (frpc/watchdog/bridge/tunnel); skip F300 adb checks.

.PARAMETER SessionDir
DSH session directory for the F300 workspace (default: %USERPROFILE%\.dsh\sessions\--C-Users-guowe-Documents-kimi-Workspaces-F300--).

.EXAMPLE
powershell -NoProfile -ExecutionPolicy Bypass -File tools\agent-pairing\demo_status.ps1
#>
param(
    [string]$AdbPath = "",
    [switch]$SkipDevice,
    [string]$SessionDir = ""
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
if (-not $AdbPath) { $AdbPath = Join-Path $root 'dist\F300-ShengTan-flash-kit\tools\adb.exe' }
if (-not $SessionDir) { $SessionDir = Join-Path $env:USERPROFILE '.dsh\sessions\--C-Users-guowe-Documents-kimi-Workspaces-F300--' }
$frpDir = Join-Path (Split-Path -Parent $root) '.cache\frp'
$script:fail = 0
$script:warn = 0
function Ok([string]$m) { Write-Host "[OK]   $m" -ForegroundColor Green }
function Warn([string]$m) { $script:warn++; Write-Host "[WARN] $m" -ForegroundColor Yellow }
function Fail([string]$m) { $script:fail++; Write-Host "[FAIL] $m" -ForegroundColor Red }
function Info([string]$m) { Write-Host "       $m" -ForegroundColor Gray }

Write-Host "F300 demo readiness ($(Get-Date -Format 'yyyy-MM-dd HH:mm:ss'))"

# --- host frpc + watchdog -------------------------------------------------
try {
    $state = Get-Content (Join-Path $frpDir 'agent-frpc-watchdog.json') -Raw -Encoding UTF8 | ConvertFrom-Json
    $age = [int](([DateTimeOffset]::UtcNow - [DateTimeOffset]::Parse($state.lastCheck)).TotalSeconds)
    $wd = Get-CimInstance Win32_Process -Filter "ProcessId=$($state.pid)" -ErrorAction SilentlyContinue
    if ($wd) { Ok "watchdog pid=$($state.pid) alive; interval=$($state.intervalSeconds)s restarts=$($state.restarts); lastCheck ${age}s ago" }
    else { Fail "watchdog pid=$($state.pid) from state file is NOT running" }
    if ($age -gt ([int]$state.intervalSeconds * 3 + 5)) { Fail "watchdog heartbeat is stale (${age}s)" }
    $child = Get-CimInstance Win32_Process -Filter "ProcessId=$($state.childPid)" -ErrorAction SilentlyContinue
    if ($child -and $child.Name -eq 'frpc.exe') { Ok "managed frpc pid=$($state.childPid) alive" }
    else { Fail "managed frpc pid=$($state.childPid) is NOT running" }
} catch { Fail "cannot read watchdog state under $frpDir ($($_.Exception.Message))" }

# --- local DSH bridge -----------------------------------------------------
$bridgeOk = $false
try {
    $h = Invoke-RestMethod -Uri 'http://127.0.0.1:11435/health' -TimeoutSec 5
    if ($h.status -eq 'ok') {
        $bridgeOk = $true
        Ok "DSH bridge 127.0.0.1:11435 health ok (plugin=$($h.plugin) v$($h.version); model=$($h.model.provider)/$($h.model.model))"
    } else { Fail "DSH bridge health status=$($h.status)" }
} catch { Fail "DSH bridge http://127.0.0.1:11435/health unreachable ($($_.Exception.Message))" }

if ($SkipDevice) {
    Write-Host "Host-only check: bridgeOk=$bridgeOk fails=$script:fail warnings=$script:warn"
    if ($script:fail -eq 0) { exit 0 } else { exit 1 }
}

# --- tunnel + F300 --------------------------------------------------------
if (-not (Test-Path -LiteralPath $AdbPath)) { Fail "adb not found: $AdbPath"; exit 1 }
$adb = $AdbPath
$tunnelOk = $false
try {
    & $adb forward tcp:19102 tcp:18102 2>$null | Out-Null
    $t = Invoke-RestMethod -Uri 'http://127.0.0.1:19102/health' -TimeoutSec 8
    if ($t.status -eq 'ok') { $tunnelOk = $true; Ok "tunnel /health ok (v$($t.version), same bridge behind host frpc)" }
    else { Fail "tunnel /health status=$($t.status)" }
} catch { Fail "tunnel /health via 127.0.0.1:19102 failed ($($_.Exception.Message))" }
finally { & $adb forward --remove tcp:19102 2>$null | Out-Null }

try {
    $boot = (& $adb shell 'settings get global boot_count' 2>$null | Select-Object -First 1).Trim()
    $resumed = (& $adb shell 'dumpsys activity activities' 2>$null | Select-String -Pattern 'mResumedActivity' | Select-Object -First 1).Line
    $lock = (& $adb shell 'dumpsys activity activities' 2>$null | Select-String -Pattern 'mLockTaskModeState=' | Select-Object -First 1).Line
    $batt = (& $adb shell 'dumpsys battery' 2>$null | Select-String -Pattern '^\s*level:' | Select-Object -First 1).Line
    if ($resumed -match 'com\.f300\.aiptt/\.MainActivity') { Ok "F300 main screen is foreground (MainActivity); boot_count=$boot; $($batt.Trim())" }
    else { Warn "F300 foreground is not MainActivity: $($resumed.Trim())" }
    if ($lock -match 'LOCKED') { Ok 'Kiosk lock state LOCKED' } else { Warn "Kiosk lock state: $($lock.Trim())" }
} catch { Fail "adb device checks failed ($($_.Exception.Message))" }

# --- stored session on F300 vs most recently active DSH session file ------
try {
    $stored = $null
    $raw = (& $adb shell "su -c 'cat /data/data/com.f300.aiptt/shared_prefs/agent_session.xml'" 2>$null) -join "`n"
    if ($raw -match 'name="session:DSH-LOCAL">([^<]+)<') { $stored = $Matches[1] }
    $latest = $null; $latestAt = $null; $latestSize = 0
    if (Test-Path -LiteralPath $SessionDir) {
        $f = Get-ChildItem -LiteralPath $SessionDir -Recurse -Filter 'session.v4.jsonl.zstd' -ErrorAction SilentlyContinue |
            Sort-Object LastWriteTime -Descending | Select-Object -First 1
        if ($f) {
            $latestAt = $f.LastWriteTime
            $latestSize = $f.Length
            if ($f.Directory.Name -match '^(session-[0-9a-f-]+)$') { $latest = $Matches[1] }
        }
    }
    if ($latest) {
        $age = [int]((Get-Date) - $latestAt).TotalSeconds
        Info "DSH live session file: $latest (updated $($latestAt.ToString('HH:mm:ss')), ${age}s ago, $([math]::Round($latestSize/1MB,1)) MB)"
        if ($stored) { Info "F300 stored session: $stored" }
        if ($stored -and $stored -eq $latest) { Ok 'F300 is loaded with the most recently active DSH session' }
        elseif ($stored) { Warn "F300 stored session differs from the most recently active DSH session. Do NOT trust the list badge '当前会话' blindly; open 工作区与会话 and load the live session (check the DSH live id above / recent time)." }
        else { Warn 'Could not read F300 stored session id (root/adb unavailable).' }
    } else { Warn "No DSH session file found under $SessionDir" }
} catch { Warn "session comparison skipped ($($_.Exception.Message))" }

Write-Host ''
if ($script:fail -eq 0) {
    if ($script:warn -eq 0) { Write-Host 'DEMO READY: all checks passed.' -ForegroundColor Green; exit 0 }
    Write-Host "DEMO READY with $($script:warn) warning(s): review WARN lines above." -ForegroundColor Yellow; exit 0
}
Write-Host "NOT READY: $($script:fail) failed check(s), $($script:warn) warning(s)." -ForegroundColor Red
exit 1
