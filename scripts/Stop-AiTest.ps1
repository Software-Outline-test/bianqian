param([string]$Serial = 'emulator-5554')
$ErrorActionPreference = 'Stop'
$taskRoot = Split-Path -Parent $PSScriptRoot
$taskLocal = Join-Path $taskRoot 'work\local-ai'
$taskTls = Join-Path $taskLocal 'tls'
$taskPidFile = Join-Path $taskLocal 'server.pid'
if (Test-Path -LiteralPath $taskPidFile) {
    $taskServerId = [int](Get-Content -LiteralPath $taskPidFile -Raw)
    $taskProcess = Get-CimInstance Win32_Process -Filter "ProcessId=$taskServerId"
    if ($taskProcess -and $taskProcess.CommandLine -and $taskProcess.CommandLine.Contains($taskTls) -and $taskProcess.CommandLine.Contains('app.main:app')) {
        Stop-Process -Id $taskServerId
        Write-Output 'Stopped the local notes AI gateway.'
    }
}
$taskProperties = Join-Path $taskRoot 'local.properties'
if (Test-Path -LiteralPath $taskProperties) {
    $taskLine = Get-Content -LiteralPath $taskProperties | Where-Object { $_ -match '^sdk\.dir=' } | Select-Object -First 1
    if ($taskLine) {
        $taskSdk = $taskLine.Substring(8) -replace '\\:', ':' -replace '\\\\', '\'
        $taskAdb = Join-Path $taskSdk 'platform-tools\adb.exe'
        if (Test-Path -LiteralPath $taskAdb) {
            $taskConnected = (& $taskAdb devices) -match ('^' + [regex]::Escape($Serial) + '\s+device$')
            if ($taskConnected) {
                $taskName = (& $taskAdb -s $Serial emu avd name | Select-Object -First 1).Trim()
                if ($taskName -eq 'NotesAiTest') { & $taskAdb -s $Serial emu kill }
            }
        }
    }
}
Write-Output 'Test notes, local configuration and certificate files have been kept.'
