# Development-only launcher: run scripts/asar-tools.cjs with the installed DSH runtime.
# Usage: powershell -File scripts/run-electron.ps1 asar-tools.cjs list @deepseek-ai/dsh-agent-loop
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
$tool = Join-Path $PSScriptRoot $args[0]
$rest = @($args | Select-Object -Skip 1)
function Quote-Arg([string]$value) {
    if ($value -match '[\s"]') { return '"' + ($value -replace '(\\*)"', '$1$1\"' -replace '(\\+)$', '$1$1') + '"' }
    return $value
}
$psi = New-Object System.Diagnostics.ProcessStartInfo
$psi.FileName = $env:DSH_NODE_EXECUTABLE
$psi.Arguments = ((@($tool) + $rest | ForEach-Object { Quote-Arg $_ }) -join ' ')
$psi.UseShellExecute = $false
$psi.RedirectStandardOutput = $true
$psi.RedirectStandardError = $true
$psi.StandardOutputEncoding = [System.Text.Encoding]::UTF8
$psi.StandardErrorEncoding = [System.Text.Encoding]::UTF8
$psi.EnvironmentVariables['ELECTRON_RUN_AS_NODE'] = '1'
$proc = [System.Diagnostics.Process]::Start($psi)
$errTask = $proc.StandardError.ReadToEndAsync()
$out = $proc.StandardOutput.ReadToEnd()
$proc.WaitForExit()
[Console]::Out.Write($out)
[Console]::Error.Write($errTask.Result)
exit $proc.ExitCode
