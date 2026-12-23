param(
    [int]$IntervalSeconds = 60,
    [int]$MaxCycles = 0,
    [string]$Ledger = '',
    [string]$Alerts = '',
    [string]$Adb = '',
    [string]$Serial = '',
    [string]$AnchorFile = '',
    [switch]$StopOnAnomaly,
    [switch]$Quiet
)

# Periodic audit-anchor custody watcher. Runs collect_audit_anchor.ps1 every IntervalSeconds and
# records each result in a watch log. Healthy cycles (FIRST_SEEN / UNCHANGED_OK / ADVANCED_OK)
# continue silently; anomalies (ROLLBACK_SUSPECTED / FORK_SUSPECTED / VERIFICATION_FAILED, exit 3)
# and invalid anchors (exit 4) are appended to an alerts log and, with -StopOnAnomaly, end the
# watch immediately with that exit code. Device/anchor-unavailable cycles (exit 2) are warnings
# and do not stop the watch.
#
# This script does NOT register itself anywhere. Schedule it with your MDM or Windows Task
# Scheduler, e.g. one cycle per trigger:
#   schtasks /Create /SC MINUTE /MO 5 /TN "F300-AuditAnchorWatch" /TR "powershell -NoProfile -ExecutionPolicy Bypass -File C:\path\to\tools\release\audit_anchor_watch.ps1 -MaxCycles 1 -IntervalSeconds 0 -Ledger C:\custody\ledger.jsonl -Alerts C:\custody\alerts.log"
#
# Exit codes: 0 = all cycles healthy; 3/4 = at least one anomaly was recorded during this run
# (the exit code of the most recent anomaly); 2 = no anomaly was recorded but the watch ended
# while the device/anchor was unavailable.
#
# Examples:
#   powershell -NoProfile -ExecutionPolicy Bypass -File tools\release\audit_anchor_watch.ps1 -MaxCycles 3 -IntervalSeconds 5
#   powershell -NoProfile -ExecutionPolicy Bypass -File tools\release\audit_anchor_watch.ps1 -MaxCycles 2 -IntervalSeconds 1 -StopOnAnomaly -AnchorFile ..\.cache\rollback.json -Serial test-watch -Ledger ..\.cache\watch-test-ledger.jsonl

$ErrorActionPreference = 'Continue'
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$workspace = Split-Path -Parent $root
$collector = Join-Path $PSScriptRoot 'collect_audit_anchor.ps1'
if (-not (Test-Path -LiteralPath $collector)) {
    Write-Output "AUDIT-WATCH status=ERROR collector not found: $collector"
    exit 4
}
if (-not $Ledger) { $Ledger = Join-Path $workspace '.cache\audit-anchor-ledger.jsonl' }
if (-not $Alerts) { $Alerts = Join-Path $workspace '.cache\audit-anchor-alerts.log' }
$watchLog = Join-Path $workspace '.cache\audit-anchor-watch.log'
$ledgerDir = Split-Path -Parent $Ledger
if ($ledgerDir -and -not (Test-Path -LiteralPath $ledgerDir)) { New-Item -ItemType Directory -Force -Path $ledgerDir | Out-Null }
$alertDir = Split-Path -Parent $Alerts
if ($alertDir -and -not (Test-Path -LiteralPath $alertDir)) { New-Item -ItemType Directory -Force -Path $alertDir | Out-Null }
$watchDir = Split-Path -Parent $watchLog
if ($watchDir -and -not (Test-Path -LiteralPath $watchDir)) { New-Item -ItemType Directory -Force -Path $watchDir | Out-Null }

function Write-WatchLog([string]$line) {
    try { [IO.File]::AppendAllText($watchLog, $line + "`n", [Text.UTF8Encoding]::new($false)) } catch { }
    if (-not $Quiet) { Write-Output $line }
}

$collectorArgs = @('-Ledger', $Ledger)
if ($Adb) { $collectorArgs += @('-Adb', $Adb) }
if ($Serial) { $collectorArgs += @('-Serial', $Serial) }
if ($AnchorFile) { $collectorArgs += @('-AnchorFile', $AnchorFile) }

$lastFailure = 0
$anomalyCode = 0
$cycle = 0
$anomalies = 0
while ($true) {
    $cycle++
    $started = Get-Date
    $output = @(& powershell.exe -NoProfile -ExecutionPolicy Bypass -File $collector @collectorArgs 2>&1 | ForEach-Object { "$_" })
    $code = $LASTEXITCODE
    $summary = ($output | Where-Object { $_ -match '^AUDIT-ANCHOR status=' } | Select-Object -First 1)
    if (-not $summary) { $summary = ($output | Select-Object -First 1) }
    $status = 'UNKNOWN'
    if ($summary -match 'status=([A-Z_]+)') { $status = $Matches[1] }
    $stamp = $started.ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ss.fffZ')
    Write-WatchLog "AUDIT-WATCH cycle=$cycle at=$stamp exit=$code status=$status $summary"
    if ($code -eq 3 -or $code -eq 4) {
        $anomalies++
        $lastFailure = $code
        $anomalyCode = $code
        $alertLine = "$stamp cycle=$cycle exit=$code status=$status $summary"
        try { [IO.File]::AppendAllText($Alerts, $alertLine + "`n", [Text.UTF8Encoding]::new($false)) } catch { }
        Write-WatchLog "AUDIT-WATCH ALERT cycle=$cycle exit=$code status=$status alerts=$Alerts"
        if ($StopOnAnomaly) { break }
    } elseif ($code -eq 2) {
        if ($lastFailure -eq 0) { $lastFailure = 2 }
        Write-WatchLog "AUDIT-WATCH WARN cycle=$cycle exit=2 device or anchor unavailable; will retry next cycle"
    } else {
        $lastFailure = 0
    }
    if ($MaxCycles -gt 0 -and $cycle -ge $MaxCycles) { break }
    if ($IntervalSeconds -gt 0) { Start-Sleep -Seconds $IntervalSeconds }
}
$finalExit = if ($anomalyCode -ne 0) { $anomalyCode } else { $lastFailure }
Write-WatchLog "AUDIT-WATCH finished cycles=$cycle anomalies=$anomalies lastExit=$finalExit watchLog=$watchLog alerts=$Alerts"
exit $finalExit
