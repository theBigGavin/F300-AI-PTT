param(
    [ValidateSet('Status', 'Install', 'Start', 'Stop', 'Restart', 'Watch', 'Unwatch', 'InstallAutoStart', 'RemoveAutoStart', 'Help')]
    [string]$Action = 'Status',
    [string]$FrpcPath = 'C:\workspace\software\frp\frpc.exe',
    [string]$ConfigPath = '',
    [string]$SourcePath = '',
    [string]$LogDir = '',
    [string]$StartupDir = '',
    [int]$WaitSeconds = 12,
    [int]$WatchIntervalSeconds = 10
)

# F300 Agent-side frpc installer / supervisor (Windows host).
#
# Productisation background: the F300 app bundles and self-heals its own frpc-arm, but the DSH Agent
# host has been relying on a hand-downloaded frpc.exe started manually (which is easy to lose and is
# often flagged by Microsoft Defender). This manager makes the Agent side repeatable:
#   Install   copy/verify a pinned frpc.exe (from an .exe or the official Windows zip) to FrpcPath
#   Start     launch it hidden with ConfigPath, wait for "login to server success"/"start proxy
#             success", write a state file (pid/log) -- refuses to start an unverified binary
#   Watch     start a detached watchdog (agent_frpc_watchdog.ps1) in addition to Start; the watchdog
#             checks every WatchIntervalSeconds (default 10) and relaunches frpc via -Action Start
#             if it disappears (e.g. after a network blip or unexpected exit). Writes heartbeat/restart
#             counters to agent-frpc-watchdog.json/.log in LogDir.
#   Unwatch   stop only the watchdog (managed frpc keeps running)
#   Stop      stop only the instance managed here (state file or matching command line)
#   Status    report binary integrity, process state and recent frp login/proxy lines
#   InstallAutoStart / RemoveAutoStart
#             optionally place/remove a per-user Startup-folder .cmd that calls -Action Start.
#             This script NEVER registers a scheduled task/service on its own; InstallAutoStart is
#             an explicit opt-in and is skipped unless you run that action yourself.
#
# Pinned upstream build: frp 0.72.1 windows_amd64
#   frpc.exe 17,434,624 bytes  SHA-256 2963409d1b4cdc60b00b36993fae695b2de2c5bebeafec6fdafc7b2c57094583
#   official zip SHA-256 a84999c49c57a6a984b294b569b4432529a526d3772e213da21eb8a2802f4e25
#   (from https://github.com/fatedier/frp/releases/download/v0.72.1/frp_sha256_checksums.txt)
#
# Exit codes: 0 ok / healthy / already in requested state; 1 Status found no running managed frpc;
#             2 usage/config/source problem; 3 binary or archive failed pin verification.
#
# Examples:
#   powershell -NoProfile -ExecutionPolicy Bypass -File tools\agent-pairing\agent_frpc_manager.ps1 -Action Status
#   ... -Action Install -SourcePath C:\path\to\frp_0.72.1_windows_amd64.zip
#   ... -Action Start
#   ... -Action Restart
#   ... -Action InstallAutoStart          # opt-in per-user logon autostart
#   ... -Action InstallAutoStart -StartupDir ..\.cache\test-startup   # generate without touching real Startup

$ErrorActionPreference = 'Continue'
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$workspace = Split-Path -Parent $root
if (-not $ConfigPath) { $ConfigPath = Join-Path $workspace '.cache\frp\frpc-agent-dsh.toml' }
if (-not $LogDir) { $LogDir = Join-Path $workspace '.cache\frp' }
if (-not $StartupDir) { $StartupDir = [Environment]::GetFolderPath('Startup') }
$FrpcPath = [IO.Path]::GetFullPath($FrpcPath)
$ConfigPath = [IO.Path]::GetFullPath($ConfigPath)
$LogDir = [IO.Path]::GetFullPath($LogDir)
$StartupDir = [IO.Path]::GetFullPath($StartupDir)
$StateFile = Join-Path $LogDir 'agent-frpc-state.json'
$InstallMeta = Join-Path $LogDir 'agent-frpc-install.json'
$PinnedVersion = '0.72.1'
$PinnedSize = 17434624L
$PinnedSha256 = '2963409d1b4cdc60b00b36993fae695b2de2c5bebeafec6fdafc7b2c57094583'
$PinnedZipSha256 = 'a84999c49c57a6a984b294b569b4432529a526d3772e213da21eb8a2802f4e25'
$StartupFileName = 'F300-Agent-frpc.cmd'
$scriptPath = $PSCommandPath
$WatchdogPath = Join-Path $PSScriptRoot 'agent_frpc_watchdog.ps1'
$WatchdogStateFile = Join-Path $LogDir 'agent-frpc-watchdog.json'
$WatchdogStopFile = Join-Path $LogDir 'agent-frpc-watchdog.stop'
$WatchdogLog = Join-Path $LogDir 'agent-frpc-watchdog.log'

function Write-Info([string]$text) { Write-Output "AGENT-FRPC $text" }

function Get-Sha256([string]$path) {
    try { return (Get-FileHash -LiteralPath $path -Algorithm SHA256 -ErrorAction Stop).Hash.ToLowerInvariant() } catch { return '' }
}

function Test-FrpcBinary([string]$path) {
    $result = [ordered]@{ path = $path; exists = $false; size = 0L; sha256 = ''; version = ''; ok = $false; reason = '' }
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { $result.reason = 'file not found'; return [pscustomobject]$result }
    $result.exists = $true
    try { $result.size = (Get-Item -LiteralPath $path -ErrorAction Stop).Length } catch { $result.reason = "cannot stat: $($_.Exception.Message)"; return [pscustomobject]$result }
    $result.sha256 = Get-Sha256 $path
    if (-not $result.sha256) { $result.reason = 'cannot read file (antivirus block?)'; return [pscustomobject]$result }
    if ($result.size -ne $PinnedSize) { $result.reason = "unexpected size $($result.size) (pinned $PinnedSize)"; return [pscustomobject]$result }
    if ($result.sha256 -ne $PinnedSha256) { $result.reason = 'SHA-256 does not match pinned upstream frpc.exe'; return [pscustomobject]$result }
    try {
        $v = & $path -v 2>&1 | Select-Object -First 1
        $result.version = ("$v").Trim()
    } catch { $result.version = '' }
    if ($result.version -ne $PinnedVersion) { $result.reason = "unexpected version '$($result.version)' (pinned $PinnedVersion)"; return [pscustomobject]$result }
    $result.ok = $true
    return [pscustomobject]$result
}

function Get-CommandLine([int]$processId) {
    try { return [string](Get-CimInstance Win32_Process -Filter "ProcessId=$processId" -ErrorAction Stop).CommandLine } catch { return '' }
}

function Get-ManagedProcess {
    if (Test-Path -LiteralPath $StateFile) {
        try {
            $state = Get-Content -LiteralPath $StateFile -Raw -Encoding UTF8 | ConvertFrom-Json
            if ($state.pid) {
                $p = Get-Process -Id ([int]$state.pid) -ErrorAction SilentlyContinue
                if ($p -and $p.ProcessName -eq 'frpc') {
                    $exe = ''
                    try { $exe = $p.Path } catch { $exe = '' }
                    $cmd = Get-CommandLine ([int]$state.pid)
                    if ($exe -and ($exe.ToLowerInvariant() -eq $FrpcPath.ToLowerInvariant()) -and $cmd -and ($cmd.ToLowerInvariant().Contains($ConfigPath.ToLowerInvariant()))) {
                        return [pscustomobject]@{ pid = $p.Id; exe = $exe; commandLine = $cmd; source = 'state' }
                    }
                }
            }
        } catch { }
    }
    try {
        $procs = @(Get-CimInstance Win32_Process -Filter "Name='frpc.exe'" -ErrorAction SilentlyContinue)
        foreach ($p in $procs) {
            $exe = [string]$p.ExecutablePath
            $cmd = [string]$p.CommandLine
            if ($exe -and ($exe.ToLowerInvariant() -eq $FrpcPath.ToLowerInvariant()) -and $cmd -and ($cmd.ToLowerInvariant().Contains($ConfigPath.ToLowerInvariant()))) {
                return [pscustomobject]@{ pid = [int]$p.ProcessId; exe = $exe; commandLine = $cmd; source = 'commandline' }
            }
        }
    } catch { }
    return $null
}

function Get-WatchdogProcess {
    # A watchdog instance is a powershell/pwsh process whose command line references this script's
    # sibling agent_frpc_watchdog.ps1 and this ConfigPath (never matches unrelated frpc instances).
    try {
        $procs = @(Get-CimInstance Win32_Process -ErrorAction SilentlyContinue | Where-Object { $_.Name -match '^(powershell|pwsh)\.exe$' })
        foreach ($p in $procs) {
            $cmd = [string]$p.CommandLine
            if ($cmd -and $cmd.ToLowerInvariant().Contains('agent_frpc_watchdog.ps1') -and $cmd.ToLowerInvariant().Contains($ConfigPath.ToLowerInvariant())) {
                return [pscustomobject]@{ pid = [int]$p.ProcessId; commandLine = $cmd }
            }
        }
    } catch { }
    return $null
}

function Stop-Watchdog {
    # Ask the watchdog to exit via its stop file, wait up to ~5 s, then force-stop any remaining
    # instance matching this config. Removes stop/state files afterwards. Returns number stopped.
    $stopped = 0
    $wd = Get-WatchdogProcess
    if (-not $wd) {
        if (Test-Path -LiteralPath $WatchdogStateFile) { Remove-Item -LiteralPath $WatchdogStateFile -Force -ErrorAction SilentlyContinue }
        return 0
    }
    try { [IO.File]::WriteAllText($WatchdogStopFile, 'stop', [Text.UTF8Encoding]::new($false)) } catch { }
    for ($i = 0; $i -lt 20; $i++) {
        Start-Sleep -Milliseconds 250
        if (-not (Get-Process -Id $wd.pid -ErrorAction SilentlyContinue)) { break }
    }
    $still = Get-WatchdogProcess
    if ($still) {
        try { Stop-Process -Id $still.pid -Force -ErrorAction SilentlyContinue; $stopped++ } catch { }
        Start-Sleep -Milliseconds 400
    } else {
        $stopped++
    }
    Remove-Item -LiteralPath $WatchdogStopFile -Force -ErrorAction SilentlyContinue
    Remove-Item -LiteralPath $WatchdogStateFile -Force -ErrorAction SilentlyContinue
    return $stopped
}

function Read-LogText([string]$path) {
    if (-not $path -or -not (Test-Path -LiteralPath $path)) { return '' }
    try {
        $text = (Get-Content -LiteralPath $path -Encoding UTF8 -ErrorAction Stop) -join "`n"
        $esc = [string][char]27
        return $text -replace ($esc + '\[[0-9;]*m'), ''
    } catch { return '' }
}

function Get-LogSummary([string]$path) {
    $text = Read-LogText $path
    $lines = @($text -split "`n" | Where-Object { $_.Trim() })
    return [pscustomobject]@{
        log = $path
        hasLogin = $text.Contains('login to server success')
        hasProxy = $text.Contains('start proxy success')
        lastLines = @($lines | Select-Object -Last 4)
    }
}

function Resolve-Config {
    if (-not (Test-Path -LiteralPath $ConfigPath -PathType Leaf)) {
        Write-Info "status=ERROR code=2 config not found: $ConfigPath"
        exit 2
    }
}

function Invoke-Status {
    $bin = Test-FrpcBinary $FrpcPath
    $proc = Get-ManagedProcess
    $state = $null
    if (Test-Path -LiteralPath $StateFile) { try { $state = Get-Content -LiteralPath $StateFile -Raw -Encoding UTF8 | ConvertFrom-Json } catch { } }
    $logPath = ''
    if ($state -and $state.log) { $logPath = [string]$state.log }
    if (-not $logPath) {
        $latest = Get-ChildItem -LiteralPath $LogDir -Filter 'agent-dsh-*.log' -File -ErrorAction SilentlyContinue | Where-Object { $_.Name -notmatch '\.err\.log$' } | Sort-Object LastWriteTime -Descending | Select-Object -First 1
        if ($latest) { $logPath = $latest.FullName }
    }
    $summary = if ($logPath) { Get-LogSummary $logPath } else { $null }
    $configOk = Test-Path -LiteralPath $ConfigPath -PathType Leaf
    Write-Info "status: binary=$($FrpcPath) binaryOk=$($bin.ok) size=$($bin.size) sha256=$($bin.sha256) version=$($bin.version) $(if ($bin.reason) { 'reason=' + $bin.reason })"
    Write-Info "status: config=$ConfigPath configOk=$configOk"
    if ($proc) {
        Write-Info "status: running pid=$($proc.pid) matchedBy=$($proc.source) exe=$($proc.exe)"
    } else {
        Write-Info "status: stopped (no managed frpc process for this config)"
    }
    if ($summary) {
        Write-Info "status: log=$($summary.log) loginSuccess=$($summary.hasLogin) proxyStarted=$($summary.hasProxy)"
        foreach ($line in $summary.lastLines) { Write-Output "  | $line" }
    }
    $watchdog = Get-WatchdogProcess
    if ($watchdog) {
        $ws = $null
        if (Test-Path -LiteralPath $WatchdogStateFile) { try { $ws = Get-Content -LiteralPath $WatchdogStateFile -Raw -Encoding UTF8 | ConvertFrom-Json } catch { } }
        if ($ws) {
            Write-Info "status: watchdog=running pid=$($watchdog.pid) childPid=$($ws.childPid) restarts=$($ws.restarts) lastCheck=$($ws.lastCheck) interval=$($ws.intervalSeconds)s log=$WatchdogLog"
        } else {
            Write-Info "status: watchdog=running pid=$($watchdog.pid) (state file pending) log=$WatchdogLog"
        }
    } else {
        Write-Info "status: watchdog=stopped (use -Action Watch for automatic relaunch)"
    }
    if (-not $bin.ok) { exit 3 }
    if (-not $proc) { exit 1 }
    exit 0
}

function Invoke-Install {
    if (-not $SourcePath) {
        $bin = Test-FrpcBinary $FrpcPath
        if ($bin.ok) { Write-Info "install: already present and verified at $FrpcPath (frpc $($bin.version), sha256 $($bin.sha256))"; exit 0 }
        Write-Info "install: ERROR code=2 no -SourcePath given and existing binary is not valid ($($bin.reason))"
        exit 2
    }
    if (-not (Test-Path -LiteralPath $SourcePath -PathType Leaf)) { Write-Info "install: ERROR code=2 source not found: $SourcePath"; exit 2 }
    $targetDir = Split-Path -Parent $FrpcPath
    if (-not $targetDir) { Write-Info "install: ERROR code=2 invalid FrpcPath: $FrpcPath"; exit 2 }
    try { New-Item -ItemType Directory -Force -Path $targetDir | Out-Null } catch { Write-Info "install: ERROR code=2 cannot create $targetDir : $($_.Exception.Message)"; exit 2 }
    $temp = Join-Path $targetDir ("frpc.install-" + [guid]::NewGuid().ToString('N').Substring(0, 8) + '.exe')
    $zipTemp = ''
    try {
        $sourceName = (Split-Path -Leaf $SourcePath).ToLowerInvariant()
        if ($sourceName.EndsWith('.zip')) {
            $zipSha = Get-Sha256 $SourcePath
            if ($zipSha -ne $PinnedZipSha256) { Write-Info "install: REJECTED zip SHA-256 $zipSha does not match pinned $PinnedZipSha256"; exit 3 }
            Add-Type -AssemblyName System.IO.Compression.FileSystem
            $zipTemp = Join-Path $targetDir ("frpc.extract-" + [guid]::NewGuid().ToString('N').Substring(0, 8))
            [System.IO.Compression.ZipFile]::ExtractToDirectory($SourcePath, $zipTemp)
            $entry = Get-ChildItem -LiteralPath $zipTemp -Recurse -File -Filter 'frpc.exe' | Select-Object -First 1
            if (-not $entry) { Write-Info "install: REJECTED zip has no frpc.exe"; exit 3 }
            Copy-Item -LiteralPath $entry.FullName -Destination $temp -Force
        } else {
            Copy-Item -LiteralPath $SourcePath -Destination $temp -Force
        }
        $candidate = Test-FrpcBinary $temp
        if (-not $candidate.ok) { Write-Info "install: REJECTED candidate failed verification: $($candidate.reason) (size=$($candidate.size) sha256=$($candidate.sha256) version=$($candidate.version))"; exit 3 }
        Copy-Item -LiteralPath $temp -Destination $FrpcPath -Force -ErrorAction Stop
        $final = Test-FrpcBinary $FrpcPath
        if (-not $final.ok) { Write-Info "install: ERROR final binary verification failed: $($final.reason)"; exit 3 }
        try {
            $meta = [ordered]@{ version = $final.version; sha256 = $final.sha256; size = $final.size; installedAt = (Get-Date).ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ss.fffZ'); source = $SourcePath; target = $FrpcPath }
            [IO.File]::WriteAllText($InstallMeta, ($meta | ConvertTo-Json) + "`n", [Text.UTF8Encoding]::new($false))
        } catch { }
        Write-Info "install: OK $FrpcPath frpc=$($final.version) size=$($final.size) sha256=$($final.sha256)"
        exit 0
    } catch {
        Write-Info "install: ERROR code=3 $($_.Exception.Message)"
        exit 3
    } finally {
        if (Test-Path -LiteralPath $temp) { Remove-Item -LiteralPath $temp -Force -ErrorAction SilentlyContinue }
        if ($zipTemp -and (Test-Path -LiteralPath $zipTemp)) { Remove-Item -LiteralPath $zipTemp -Recurse -Force -ErrorAction SilentlyContinue }
    }
}

function Invoke-Start {
    $bin = Test-FrpcBinary $FrpcPath
    if (-not $bin.ok) { Write-Info "start: REJECTED binary at $FrpcPath ($($bin.reason))"; exit 3 }
    Resolve-Config
    $existing = Get-ManagedProcess
    if ($existing) { Write-Info "start: already running pid=$($existing.pid) matchedBy=$($existing.source)"; exit 0 }
    try { New-Item -ItemType Directory -Force -Path $LogDir | Out-Null } catch { Write-Info "start: ERROR code=2 cannot create log dir: $($_.Exception.Message)"; exit 2 }
    $stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
    $log = Join-Path $LogDir "agent-dsh-$stamp.log"
    $err = Join-Path $LogDir "agent-dsh-$stamp.err.log"
    try {
        # Launch through WMI Win32_Process.Create + cmd redirection so the long-lived frpc process is
        # fully detached: it does not inherit the caller's stdout/stderr pipe (Start-Process would let
        # a background frpc keep a PowerShell pipeline open until frpc exits).
        $cmdLine = 'cmd.exe /c ""' + $FrpcPath + '" -c "' + $ConfigPath + '" >> "' + $log + '" 2>> "' + $err + '""'
        $created = Invoke-CimMethod -ClassName Win32_Process -MethodName Create -Arguments @{ CommandLine = $cmdLine } -ErrorAction Stop
        if ($created.ReturnValue -ne 0) { Write-Info "start: ERROR Win32_Process.Create returned $($created.ReturnValue)"; exit 2 }
    } catch { Write-Info "start: ERROR failed to launch frpc: $($_.Exception.Message)"; exit 2 }
    function Find-LaunchedProcess {
        try {
            $candidates = @(Get-CimInstance Win32_Process -Filter "Name='frpc.exe'" -ErrorAction SilentlyContinue)
            foreach ($c in $candidates) {
                $exe = [string]$c.ExecutablePath
                $cmd = [string]$c.CommandLine
                if ($exe -and ($exe.ToLowerInvariant() -eq $FrpcPath.ToLowerInvariant()) -and $cmd -and ($cmd.ToLowerInvariant().Contains($ConfigPath.ToLowerInvariant()))) { return [int]$c.ProcessId }
            }
        } catch { }
        return 0
    }
    $deadline = (Get-Date).AddSeconds([Math]::Max(2, $WaitSeconds))
    $ok = $false
    $exited = $false
    $launchedPid = 0
    while ((Get-Date) -lt $deadline) {
        Start-Sleep -Milliseconds 300
        if ($launchedPid -eq 0) { $launchedPid = Find-LaunchedProcess }
        $summary = Get-LogSummary $log
        if ($summary.hasLogin -and $summary.hasProxy) { $ok = $true; break }
        if ($launchedPid -gt 0 -and -not (Get-Process -Id $launchedPid -ErrorAction SilentlyContinue)) { $exited = $true; break }
    }
    $summary = Get-LogSummary $log
    if (-not $ok) {
        if ($launchedPid -gt 0) { try { Stop-Process -Id $launchedPid -Force -ErrorAction SilentlyContinue } catch { } }
        Write-Info "start: FAILED pid=$launchedPid exited=$exited loginSuccess=$($summary.hasLogin) proxyStarted=$($summary.hasProxy) log=$log"
        foreach ($line in $summary.lastLines) { Write-Output "  | $line" }
        exit 1
    }
    if ($launchedPid -eq 0) { $launchedPid = Find-LaunchedProcess }
    if ($launchedPid -eq 0) { Write-Info "start: ERROR frpc logged in but its process could not be identified for state tracking (log=$log)"; exit 1 }
    $state = [ordered]@{ pid = $launchedPid; frpcPath = $FrpcPath; config = $ConfigPath; log = $log; errLog = $err; startedAt = (Get-Date).ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ss.fffZ'); version = $bin.version; sha256 = $bin.sha256 }
    try { [IO.File]::WriteAllText($StateFile, ($state | ConvertTo-Json) + "`n", [Text.UTF8Encoding]::new($false)) } catch { }
    Write-Info "start: OK pid=$launchedPid loginSuccess=$($summary.hasLogin) proxyStarted=$($summary.hasProxy) log=$log state=$StateFile"
    exit 0
}

function Invoke-Stop {
    # Stop the watchdog first so it cannot relaunch frpc while we stop it.
    $wdStopped = Stop-Watchdog
    $proc = Get-ManagedProcess
    if (-not $proc) {
        if (Test-Path -LiteralPath $StateFile) { Remove-Item -LiteralPath $StateFile -Force -ErrorAction SilentlyContinue }
        Write-Info "stop: no managed frpc process running (nothing to stop) watchdogStopped=$wdStopped"
        exit 0
    }
    try { Stop-Process -Id $proc.pid -Force -ErrorAction Stop } catch { Write-Info "stop: ERROR $($_.Exception.Message)"; exit 2 }
    for ($i = 0; $i -lt 20; $i++) {
        Start-Sleep -Milliseconds 150
        if (-not (Get-Process -Id $proc.pid -ErrorAction SilentlyContinue)) { break }
    }
    if (Test-Path -LiteralPath $StateFile) { Remove-Item -LiteralPath $StateFile -Force -ErrorAction SilentlyContinue }
    Write-Info "stop: OK stopped pid=$($proc.pid) watchdogStopped=$wdStopped"
    exit 0
}

function Invoke-Watch {
    $bin = Test-FrpcBinary $FrpcPath
    if (-not $bin.ok) { Write-Info "watch: REJECTED binary at $FrpcPath ($($bin.reason))"; exit 3 }
    Resolve-Config
    if (-not (Test-Path -LiteralPath $WatchdogPath -PathType Leaf)) { Write-Info "watch: ERROR watchdog script not found: $WatchdogPath"; exit 2 }
    $existing = Get-WatchdogProcess
    if ($existing) {
        $procNow = Get-ManagedProcess
        Write-Info "watch: already running watchdogPid=$($existing.pid) frpcPid=$(if ($procNow) { $procNow.pid } else { 0 })"
        if ($procNow) { exit 0 }
        # Watchdog exists but frpc is currently down; let the watchdog's next check handle it.
        exit 0
    }
    Remove-Item -LiteralPath $WatchdogStopFile -Force -ErrorAction SilentlyContinue
    # Make sure frpc is up first (same verified path as -Action Start).
    $managed = Get-ManagedProcess
    if (-not $managed) {
        & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $scriptPath -Action Start -FrpcPath $FrpcPath -ConfigPath $ConfigPath -LogDir $LogDir -WaitSeconds $WaitSeconds | Out-Null
        if ($LASTEXITCODE -ne 0) { Write-Info "watch: ERROR initial Start failed exit=$LASTEXITCODE"; exit 1 }
    }
    try {
        # Launch the watchdog directly through WMI without a cmd.exe wrapper or inherited stdout
        # handles; the watchdog writes its own log/state files and supervises the managed frpc.
        $cmdLine = 'powershell.exe -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File "' + $WatchdogPath + '" -ManagerPath "' + $scriptPath + '" -FrpcPath "' + $FrpcPath + '" -ConfigPath "' + $ConfigPath + '" -LogDir "' + $LogDir + '" -IntervalSeconds ' + [int]$WatchIntervalSeconds + ' -StopFile "' + $WatchdogStopFile + '"'
        $created = Invoke-CimMethod -ClassName Win32_Process -MethodName Create -Arguments @{ CommandLine = $cmdLine } -ErrorAction Stop
        if ($created.ReturnValue -ne 0) { Write-Info "watch: ERROR Win32_Process.Create returned $($created.ReturnValue)"; exit 2 }
        $watchdogPid = [int]$created.ProcessId
    } catch { Write-Info "watch: ERROR failed to launch watchdog: $($_.Exception.Message)"; exit 2 }
    $deadline = (Get-Date).AddSeconds(15)
    $state = $null
    while ((Get-Date) -lt $deadline) {
        Start-Sleep -Milliseconds 400
        if (Test-Path -LiteralPath $WatchdogStateFile) {
            try {
                $candidate = Get-Content -LiteralPath $WatchdogStateFile -Raw -Encoding UTF8 | ConvertFrom-Json
                if ([int]$candidate.pid -eq $watchdogPid) { $state = $candidate; break }
            } catch { }
        }
        if (-not (Get-Process -Id $watchdogPid -ErrorAction SilentlyContinue)) { break }
    }
    if (-not $state) { Write-Info "watch: ERROR watchdog pid=$watchdogPid did not publish its heartbeat state"; exit 1 }
    Write-Info "watch: OK watchdogPid=$watchdogPid childPid=$($state.childPid) interval=${WatchIntervalSeconds}s state=$WatchdogStateFile log=$WatchdogLog"
    exit 0
}

function Invoke-Unwatch {
    $wd = Get-WatchdogProcess
    if (-not $wd) { Write-Info 'unwatch: no watchdog running (nothing to stop)'; exit 0 }
    $stopped = Stop-Watchdog
    Write-Info "unwatch: OK stopped watchdog pid=$($wd.pid) (managed frpc left running) stopped=$stopped"
    exit 0
}

function Invoke-InstallAutoStart {
    if (-not (Test-Path -LiteralPath $StartupDir)) { try { New-Item -ItemType Directory -Force -Path $StartupDir | Out-Null } catch { Write-Info "autostart: ERROR cannot create $StartupDir : $($_.Exception.Message)"; exit 2 } }
    $target = Join-Path $StartupDir $StartupFileName
    $lines = @(
        '@echo off',
        'rem F300 Agent-side frpc autostart (generated by tools/agent-pairing/agent_frpc_manager.ps1).',
        'rem Starts the pinned frpc with the generated Agent proxy config in the background at logon.',
        ('powershell.exe -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File "' + $scriptPath + '" -Action Watch -FrpcPath "' + $FrpcPath + '" -ConfigPath "' + $ConfigPath + '" -LogDir "' + $LogDir + '" >> "' + (Join-Path $LogDir 'agent-frpc-autostart.log') + '" 2>&1')
    )
    try { [IO.File]::WriteAllText($target, ($lines -join "`r`n") + "`r`n", [Text.Encoding]::ASCII) } catch { Write-Info "autostart: ERROR $($_.Exception.Message)"; exit 2 }
    Write-Info "autostart: OK wrote $target (per-user logon Startup folder; calls -Action Watch = supervised start)"
    exit 0
}

function Invoke-RemoveAutoStart {
    $target = Join-Path $StartupDir $StartupFileName
    if (Test-Path -LiteralPath $target) { Remove-Item -LiteralPath $target -Force -ErrorAction SilentlyContinue; Write-Info "autostart: OK removed $target"; exit 0 }
    Write-Info "autostart: nothing to remove at $target"
    exit 0
}

switch ($Action) {
    'Status' { Invoke-Status }
    'Install' { Invoke-Install }
    'Start' { Invoke-Start }
    'Stop' { Invoke-Stop }
    'Watch' { Invoke-Watch }
    'Unwatch' { Invoke-Unwatch }
    'Restart' {
        & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $scriptPath -Action Stop -FrpcPath $FrpcPath -ConfigPath $ConfigPath -LogDir $LogDir | Out-Null
        & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $scriptPath -Action Start -FrpcPath $FrpcPath -ConfigPath $ConfigPath -LogDir $LogDir -WaitSeconds $WaitSeconds
        exit $LASTEXITCODE
    }
    'InstallAutoStart' { Invoke-InstallAutoStart }
    'RemoveAutoStart' { Invoke-RemoveAutoStart }
    'Help' {
        Write-Output 'agent_frpc_manager.ps1 -Action Status|Install|Start|Stop|Restart|Watch|Unwatch|InstallAutoStart|RemoveAutoStart'
        Write-Output '  -FrpcPath <path>  -ConfigPath <toml>  -SourcePath <exe|zip>  -LogDir <dir>  -StartupDir <dir>  -WaitSeconds <n>  -WatchIntervalSeconds <n>'
        exit 0
    }
}
