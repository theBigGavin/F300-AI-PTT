param(
    [string]$Adb = '',
    [string]$Serial = '',
    [string]$Ledger = '',
    [string]$AnchorFile = '',
    [switch]$Quiet
)

# Collect the exported Kiosk audit anchor (audit-anchor.json) and reconcile it against a local
# append-only ledger. This is the "external custody" half of audit anchoring: the app exports a
# machine-readable anchor when Settings verifies the chain; an operator/MDM job should pull it
# regularly, keep the ledger off-device, and alert on rollback/fork/verification failure.
#
# Exit codes:
#   0  FIRST_SEEN / UNCHANGED_OK / ADVANCED_OK
#   2  device or anchor file unavailable (e.g. Settings has not been opened yet)
#   3  VERIFICATION_FAILED / ROLLBACK_SUSPECTED / FORK_SUSPECTED
#   4  invalid anchor schema/content
#
# Examples:
#   powershell -NoProfile -ExecutionPolicy Bypass -File tools\release\collect_audit_anchor.ps1
#   powershell -NoProfile -ExecutionPolicy Bypass -File tools\release\collect_audit_anchor.ps1 -Ledger ..\.cache\custody-ledger.jsonl
#   # off-device reconciliation test with a supplied anchor:
#   powershell -NoProfile -ExecutionPolicy Bypass -File tools\release\collect_audit_anchor.ps1 -AnchorFile ..\.cache\anchor.json -Serial lab-unit -Ledger ..\.cache\test-ledger.jsonl

$ErrorActionPreference = 'Continue'
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$workspace = Split-Path -Parent $root
if (-not $Adb) { $Adb = Join-Path $root 'dist\F300-ShengTan-flash-kit\tools\adb.exe' }
if (-not $Ledger) { $Ledger = Join-Path $workspace '.cache\audit-anchor-ledger.jsonl' }
$remote = '/sdcard/Android/data/com.f300.aiptt/files/audit-anchor.json'

function Fail([int]$code, [string]$message) {
    Write-Output "AUDIT-ANCHOR status=ERROR code=$code $message"
    exit $code
}

$tempPulled = $null
if (-not $AnchorFile) {
    if (-not (Test-Path -LiteralPath $Adb)) { Fail 2 "adb not found: $Adb" }
    $devices = @(& $Adb devices 2>$null | Where-Object { $_ -match '\sdevice$' })
    if ($devices.Count -eq 0) { Fail 2 'DEVICE_NOT_CONNECTED: adb reports no authorized device.' }
    if (-not $Serial) { $Serial = (($devices[0] -split '\s+')[0]) }
    $tempPulled = Join-Path $workspace '.cache\audit-anchor-last-pulled.json'
    Remove-Item -LiteralPath $tempPulled -Force -ErrorAction SilentlyContinue
    & $Adb -s $Serial pull $remote $tempPulled 2>$null | Out-Null
    if (-not (Test-Path -LiteralPath $tempPulled) -or (Get-Item -LiteralPath $tempPulled).Length -lt 20) {
        Fail 2 "ANCHOR_NOT_FOUND: $remote could not be pulled. Open Settings on the device once so it verifies the chain and writes the anchor."
    }
    $AnchorFile = $tempPulled
} else {
    if (-not (Test-Path -LiteralPath $AnchorFile)) { Fail 2 "anchor file not found: $AnchorFile" }
    if (-not $Serial) { $Serial = 'file' }
}

try {
    $anchor = Get-Content -LiteralPath $AnchorFile -Raw -Encoding UTF8 | ConvertFrom-Json -ErrorAction Stop
} catch {
    Fail 4 "ANCHOR_UNREADABLE: $($_.Exception.Message)"
}
if ($null -eq $anchor -or $anchor.schema -ne 'f300-audit-anchor/1') { Fail 4 "ANCHOR_SCHEMA_UNSUPPORTED: expected f300-audit-anchor/1" }
if ($anchor.ok -isnot [bool]) { Fail 4 'ANCHOR_INVALID: ok must be boolean' }
$head = $null
$shortHead = $null
if ($anchor.ok) {
    $h = [string]$anchor.head
    if ($h -notmatch '^[0-9a-f]{64}$') { Fail 4 "ANCHOR_INVALID: head is not 64-hex lowercase (len=$($h.Length))" }
    if ($anchor.seq -eq $null -or [long]$anchor.seq -lt 1) { Fail 4 'ANCHOR_INVALID: seq missing for ok anchor' }
    $expectedShort = $h.Substring(0, 8) + [char]0x2026 + $h.Substring(58)
    if ([string]$anchor.shortHead -ne $expectedShort) { Fail 4 "ANCHOR_INVALID: shortHead mismatch (got $($anchor.shortHead), expected $expectedShort)" }
    $head = $h
    $shortHead = $expectedShort
}

# Load previous entry for this serial from the ledger.
$previous = $null
if (Test-Path -LiteralPath $Ledger) {
    foreach ($line in (Get-Content -LiteralPath $Ledger -Encoding UTF8)) {
        if (-not $line.Trim()) { continue }
        try { $entry = $line | ConvertFrom-Json -ErrorAction Stop } catch { continue }
        if ([string]$entry.serial -eq $Serial) { $previous = $entry }
    }
}

if (-not $anchor.ok) {
    $status = 'VERIFICATION_FAILED'
    $exit = 3
} elseif ($null -eq $previous) {
    $status = 'FIRST_SEEN'; $exit = 0
} elseif ([long]$anchor.seq -lt [long]$previous.seq) {
    $status = 'ROLLBACK_SUSPECTED'; $exit = 3
} elseif ([long]$anchor.seq -eq [long]$previous.seq -and $head -ne [string]$previous.head) {
    $status = 'FORK_SUSPECTED'; $exit = 3
} elseif ([long]$anchor.seq -eq [long]$previous.seq) {
    $status = 'UNCHANGED_OK'; $exit = 0
} else {
    $status = 'ADVANCED_OK'; $exit = 0
}

$now = (Get-Date).ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ss.fffZ')
$ledgerEntry = [ordered]@{
    collectedAt = $now
    serial = $Serial
    schema = [string]$anchor.schema
    ok = [bool]$anchor.ok
    seq = $anchor.seq
    head = $head
    shortHead = $shortHead
    totalLines = $anchor.totalLines
    chainedLines = $anchor.chainedLines
    macVerified = $anchor.macVerified
    macProtectedLines = $anchor.macProtectedLines
    macFromSeq = $anchor.macFromSeq
    exportedAt = $anchor.exportedAt
    status = $status
    previousSeq = if ($null -ne $previous) { $previous.seq } else { $null }
    previousHead = if ($null -ne $previous) { $previous.head } else { $null }
}
try {
    $ledgerDir = Split-Path -Parent $Ledger
    if ($ledgerDir -and -not (Test-Path -LiteralPath $ledgerDir)) { New-Item -ItemType Directory -Force -Path $ledgerDir | Out-Null }
    $line = ($ledgerEntry | ConvertTo-Json -Compress -Depth 5) + "`n"
    [IO.File]::AppendAllText($Ledger, $line, [Text.UTF8Encoding]::new($false))
} catch {
    Fail 4 "LEDGER_WRITE_FAILED: $($_.Exception.Message)"
}

if (-not $Quiet) {
    $summary = "AUDIT-ANCHOR status=$status exit=$exit serial=$Serial seq=$($anchor.seq) head=$head shortHead=$shortHead ok=$($anchor.ok) chainedLines=$($anchor.chainedLines) macVerified=$($anchor.macVerified) exportedAt=$($anchor.exportedAt)"
    if ($null -ne $previous) { $summary += " previousSeq=$($previous.seq) previousHead=$($previous.head)" }
    Write-Output $summary
    Write-Output "ledger=$Ledger collectedAt=$now"
    if ($exit -eq 3) {
        if ($status -eq 'ROLLBACK_SUSPECTED') { Write-Output 'ALERT: anchor seq went backwards versus the off-device ledger -- possible audit log rollback/replacement.' }
        elseif ($status -eq 'FORK_SUSPECTED') { Write-Output 'ALERT: same seq but different head versus the off-device ledger -- possible audit log tampering/fork.' }
        else { Write-Output 'ALERT: device reports audit verification failed -- investigate before trusting the anchor.' }
    }
}
exit $exit
