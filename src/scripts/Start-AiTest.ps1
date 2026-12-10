param(
    [switch]$Headless,
    [switch]$NoBuild,
    [switch]$LocalDevice,
    [string]$Serial = 'emulator-5554',
    [string]$SdkRoot = '',
    [string]$JavaHome = ''
)
$ErrorActionPreference = 'Stop'
if ($LocalDevice) {
    if ($Serial -notmatch '^127\.0\.0\.[12]:([1-9]\d{0,4})$' -or [int]$Matches[1] -gt 65535) {
        throw 'Pass the local emulator ADB address with -LocalDevice -Serial 127.0.0.2:5555.'
    }
} elseif ($Serial -notmatch '^emulator-\d+$') {
    throw 'Pass a dedicated Android emulator serial, or opt in with -LocalDevice.'
}
$taskRoot = Split-Path -Parent $PSScriptRoot
$taskRepoRoot = Split-Path -Parent $taskRoot
$taskLocal = Join-Path $taskRepoRoot 'work\local-ai'
$taskTls = Join-Path $taskLocal 'tls'
$taskRes = Join-Path $taskLocal 'res'
New-Item -ItemType Directory -Path $taskTls,(Join-Path $taskRes 'raw'),(Join-Path $taskRes 'xml') -Force | Out-Null
Set-Location -LiteralPath $taskRoot
$taskSupervisor = Get-ScheduledTask -TaskName 'MiNotes-Local-AI' -ErrorAction SilentlyContinue
$taskResumeSupervisor = $taskSupervisor -and ($taskSupervisor.Actions.Arguments -like ('*' + $taskRepoRoot.Replace('\','/') + '/work/local-ai/keep_gateway.py*'))
if ($taskResumeSupervisor) { Stop-ScheduledTask -TaskName 'MiNotes-Local-AI' }
trap {
    if ($taskResumeSupervisor) { Start-ScheduledTask -TaskName 'MiNotes-Local-AI' }
    throw
}

$taskEnvironmentFile = Join-Path $taskRepoRoot 'work\dev-environment.json'
if (Test-Path -LiteralPath $taskEnvironmentFile) {
    $taskSavedEnvironment = Get-Content -LiteralPath $taskEnvironmentFile -Raw | ConvertFrom-Json
    if (-not $SdkRoot) { $SdkRoot = $taskSavedEnvironment.sdkRoot }
    if (-not $JavaHome) { $JavaHome = $taskSavedEnvironment.javaHome }
}

if (-not (Test-Path -LiteralPath 'server\.env') -or -not (Test-Path -LiteralPath '..\work\ai-venv\Scripts\python.exe') -or
    (-not $LocalDevice -and -not (Test-Path -LiteralPath '..\work\avds\NotesAiTest.ini'))) {
    & (Join-Path $PSScriptRoot 'Initialize-Dev.ps1') -SdkRoot $SdkRoot -JavaHome $JavaHome -SkipEmulator:$LocalDevice
}
if (Test-Path -LiteralPath $taskEnvironmentFile) {
    $taskSavedEnvironment = Get-Content -LiteralPath $taskEnvironmentFile -Raw | ConvertFrom-Json
    if (-not $SdkRoot) { $SdkRoot = $taskSavedEnvironment.sdkRoot }
    if (-not $JavaHome) { $JavaHome = $taskSavedEnvironment.javaHome }
}
if (-not $SdkRoot -and (Test-Path -LiteralPath 'local.properties')) {
    $taskSdkLine = Get-Content -LiteralPath 'local.properties' | Where-Object { $_ -match '^sdk\.dir=' } | Select-Object -First 1
    if ($taskSdkLine) { $SdkRoot = ($taskSdkLine.Substring(8) -replace '\\:', ':' -replace '\\\\', '\') }
}
if (-not $SdkRoot) { $SdkRoot = $env:ANDROID_HOME }
if (-not $SdkRoot) { $SdkRoot = $env:ANDROID_SDK_ROOT }
if (-not $SdkRoot -or -not (Test-Path -LiteralPath (Join-Path $SdkRoot 'platform-tools\adb.exe'))) { throw 'Pass -SdkRoot with an installed Android SDK.' }
$taskAdb = Join-Path $SdkRoot 'platform-tools\adb.exe'
$taskEmulator = Join-Path $SdkRoot 'emulator\emulator.exe'
if ($LocalDevice) {
    & $taskAdb connect $Serial
    if ((& $taskAdb -s $Serial shell getprop sys.boot_completed) -ne '1') {
        throw 'Start the local emulator with ADB debugging enabled, then run this launcher again.'
    }
}

if (-not $JavaHome) {
    $taskCandidates = @($env:JAVA_HOME, (Join-Path (Split-Path $taskRoot -Qualifier) 'Android studio\jbr'), (Join-Path $env:ProgramFiles 'Android\Android Studio\jbr'))
    foreach ($taskCandidate in $taskCandidates) {
        if ($taskCandidate -and (Test-Path -LiteralPath (Join-Path $taskCandidate 'release'))) {
            $taskVersion = Get-Content -LiteralPath (Join-Path $taskCandidate 'release') | Select-String '^JAVA_VERSION="21\.'
            if ($taskVersion) { $JavaHome = $taskCandidate; break }
        }
    }
}
if (-not $JavaHome) { throw 'Pass -JavaHome pointing to a JDK 21 installation.' }
$env:JAVA_HOME = $JavaHome
$env:ANDROID_SDK_ROOT = $SdkRoot
$env:ANDROID_AVD_HOME = Join-Path $taskRepoRoot 'work\avds'
$taskPython = Join-Path $taskRepoRoot 'work\ai-venv\Scripts\python.exe'
if (-not (Test-Path -LiteralPath $taskPython)) {
    & python -m venv (Join-Path $taskRepoRoot 'work\ai-venv')
    if ($LASTEXITCODE -ne 0) { throw 'Could not create the Python environment.' }
}
$taskPreviousPreference = $ErrorActionPreference
$ErrorActionPreference = 'Continue'
& $taskPython -c 'import fastapi,uvicorn,httpx,dotenv' 2>$null
$taskImportExit = $LASTEXITCODE
$ErrorActionPreference = $taskPreviousPreference
if ($taskImportExit -ne 0) {
    & $taskPython -m pip install --index-url https://pypi.org/simple -r server\requirements-dev.txt
    if ($LASTEXITCODE -ne 0) { throw 'Could not install gateway dependencies.' }
}
& $taskPython scripts\initialize_env.py
if ($LASTEXITCODE -ne 0) { throw 'Private configuration initialization failed.' }
& $taskPython scripts\initialize_env.py --check-key
if ($LASTEXITCODE -ne 0) { throw 'Fill your own AI_MODEL_API_KEY in server/.env, then run the launcher again.' }
$taskOpensslCommand = Get-Command openssl -ErrorAction SilentlyContinue
$taskOpenssl = if ($taskOpensslCommand) { $taskOpensslCommand.Source } else { '' }
if (-not $taskOpenssl) {
    $taskGit = Get-Command git -ErrorAction SilentlyContinue
    if ($taskGit) {
        $taskGitRoot = Split-Path -Parent (Split-Path -Parent $taskGit.Source)
        foreach ($taskCandidate in @((Join-Path $taskGitRoot 'usr\bin\openssl.exe'), (Join-Path $taskGitRoot 'mingw64\bin\openssl.exe'))) {
            if (Test-Path -LiteralPath $taskCandidate) { $taskOpenssl = $taskCandidate; break }
        }
    }
}
if (-not $taskOpenssl) { throw 'Install OpenSSL or Git for Windows (includes OpenSSL), then rerun.' }
$taskCert = Join-Path $taskTls 'local-ai-cert.pem'
$taskKey = Join-Path $taskTls 'local-ai-key.pem'
$taskRenew = -not ((Test-Path -LiteralPath $taskCert) -and (Test-Path -LiteralPath $taskKey))
if (-not $taskRenew) { & $taskOpenssl x509 -checkend 86400 -noout -in $taskCert *> $null; $taskRenew = $LASTEXITCODE -ne 0 }
if ($taskRenew) {
    $taskOpenSslConfig = Join-Path $taskTls 'openssl.cnf'
    [System.IO.File]::WriteAllText($taskOpenSslConfig, "[req]`ndistinguished_name=dn`nprompt=no`n[dn]`nCN=Notes-AI-Local-Test`n", [System.Text.UTF8Encoding]::new($false))
    $taskCertificateArguments = @('req','-x509','-newkey','rsa:2048','-nodes','-days','30','-config',('"'+$taskOpenSslConfig+'"'),'-keyout',('"'+$taskKey+'"'),'-out',('"'+$taskCert+'"'),'-subj','/CN=Notes-AI-Local-Test','-addext','subjectAltName=DNS:localhost,IP:127.0.0.1,IP:10.0.2.2','-addext','basicConstraints=critical,CA:TRUE')
    $taskCertificateProcess = Start-Process -FilePath $taskOpenssl -ArgumentList $taskCertificateArguments -WindowStyle Hidden -RedirectStandardOutput (Join-Path $taskLocal 'certificate.log') -RedirectStandardError (Join-Path $taskLocal 'certificate-error.log') -Wait -PassThru
    if ($taskCertificateProcess.ExitCode -ne 0) { throw 'Could not generate the local test certificate.' }
}
Copy-Item -LiteralPath $taskCert -Destination (Join-Path $taskRes 'raw\local_ai_ca.pem') -Force
$taskSecurityXml = @'
<?xml version="1.0" encoding="utf-8"?>
<network-security-config>
    <base-config cleartextTrafficPermitted="false" />
    <debug-overrides><trust-anchors><certificates src="@raw/local_ai_ca" /></trust-anchors></debug-overrides>
</network-security-config>
'@
[System.IO.File]::WriteAllText((Join-Path $taskRes 'xml\network_security_config.xml'), $taskSecurityXml, [System.Text.UTF8Encoding]::new($false))

$taskPidFile = Join-Path $taskLocal 'server.pid'
if (Test-Path -LiteralPath $taskPidFile) {
    $taskOldId = [int](Get-Content -LiteralPath $taskPidFile -Raw)
    $taskOld = Get-CimInstance Win32_Process -Filter "ProcessId=$taskOldId"
    if ($taskOld -and $taskOld.CommandLine.Contains($taskTls) -and $taskOld.CommandLine.Contains('app.main:app')) {
        Stop-Process -Id $taskOldId -ErrorAction Stop
    }
}
if (Get-NetTCPConnection -LocalPort 8765 -State Listen -ErrorAction SilentlyContinue) { throw 'Port 8765 is in use by another process; do not stop unrelated services.' }
$taskArguments = @('-m','uvicorn','app.main:app','--host','127.0.0.1','--port','8765','--workers','1','--no-access-log','--ssl-certfile',('"' + $taskCert + '"'),'--ssl-keyfile',('"' + $taskKey + '"'))
$taskServer = Start-Process -FilePath $taskPython -ArgumentList $taskArguments -WorkingDirectory (Join-Path $taskRoot 'server') -WindowStyle Hidden -RedirectStandardOutput (Join-Path $taskLocal 'server.log') -RedirectStandardError (Join-Path $taskLocal 'server-error.log') -PassThru
Set-Content -LiteralPath $taskPidFile -Value $taskServer.Id -Encoding ascii
Write-Output 'Local HTTPS gateway is starting on 127.0.0.1:8765.'
& $taskPython scripts\local_ai_device.py --adb $taskAdb --serial $Serial --check-gateway --ca-file $taskCert
if ($LASTEXITCODE -ne 0) { throw 'Local HTTPS gateway readiness check failed.' }

if (-not $NoBuild) {
    foreach ($taskFile in @('build.gradle','settings.gradle','gradle.properties')) {
        if (-not (Test-Path -LiteralPath $taskFile)) { throw ('Missing checked-in build file: ' + $taskFile) }
    }
    $taskGradle = Join-Path $taskRoot 'gradlew.bat'
    if (-not (Test-Path -LiteralPath $taskGradle)) { throw 'The checked-in Gradle Wrapper is missing; pull the complete project source directory.' }
    $taskPreviousPreference = $ErrorActionPreference
    try {
        $ErrorActionPreference = 'Continue'
        & $taskGradle assembleDebug assembleDebugAndroidTest ("-PnotesLocalAiRes=" + $taskRes) --console=plain *> (Join-Path $taskLocal 'build.log')
        $taskBuildExit = $LASTEXITCODE
    } finally { $ErrorActionPreference = $taskPreviousPreference }
    if ($taskBuildExit -ne 0) { throw ('Build failed; inspect ' + (Join-Path $taskLocal 'build.log')) }
}

if (-not $LocalDevice) {
    $taskPort = $Serial.Substring('emulator-'.Length)
    $taskConnected = (& $taskAdb devices) -match ('^' + [regex]::Escape($Serial) + '\s+device$')
    if (-not $taskConnected) {
        if (-not (Test-Path -LiteralPath (Join-Path $env:ANDROID_AVD_HOME 'NotesAiTest.ini'))) { throw 'The dedicated NotesAiTest AVD is missing; restore the local test environment first.' }
        $taskEmulatorArguments = @('-avd','NotesAiTest','-port',$taskPort,'-no-audio','-no-snapshot','-gpu','swiftshader_indirect','-feature','VirtioTablet','-feature','-VirtioMouse')
        if ($Headless) { $taskEmulatorArguments += '-no-window' }
        Start-Process -FilePath $taskEmulator -ArgumentList $taskEmulatorArguments -WindowStyle Normal -RedirectStandardOutput (Join-Path $taskLocal 'emulator.log') -RedirectStandardError (Join-Path $taskLocal 'emulator-error.log') | Out-Null
    }
    $taskDeadline = (Get-Date).AddSeconds(120)
    do {
        $taskPreviousPreference = $ErrorActionPreference
        try { $ErrorActionPreference = 'Continue'; $taskReady = (& $taskAdb -s $Serial shell getprop sys.boot_completed 2>$null) -eq '1' }
        finally { $ErrorActionPreference = $taskPreviousPreference }
        if ($taskReady) { break }
        if ((Get-Date) -gt $taskDeadline) { throw 'Android emulator did not finish booting; inspect work/local-ai/emulator-error.log.' }
        Start-Sleep -Milliseconds 500
    } while ($true)
    $taskAvdName = (& $taskAdb -s $Serial emu avd name | Select-Object -First 1).Trim()
    if ($taskAvdName -ne 'NotesAiTest') { throw 'Refusing to provision a different emulator.' }
}
& $taskAdb -s $Serial reverse tcp:8765 tcp:8765
if ($LASTEXITCODE -ne 0) { throw 'Could not connect the emulator to the local gateway.' }
if (-not $LocalDevice) { & $taskAdb -s $Serial shell cmd alarm set-timezone Asia/Shanghai }
& $taskAdb -s $Serial install -r --bypass-low-target-sdk-block ..\build\outputs\apk\debug\MiNotes-debug.apk
if ($LASTEXITCODE -ne 0) { throw 'App install failed.' }
& $taskAdb -s $Serial install -r --bypass-low-target-sdk-block ..\build\outputs\apk\androidTest\debug\MiNotes-debug-androidTest.apk
if ($LASTEXITCODE -ne 0) { throw 'Test helper install failed.' }
if (-not $LocalDevice) {
    foreach ($taskPermission in @('android.permission.READ_CONTACTS','android.permission.GET_ACCOUNTS','android.permission.POST_NOTIFICATIONS')) {
        & $taskAdb -s $Serial shell pm clear-permission-flags net.micode.notes $taskPermission review-required
    }
}
& $taskPython scripts\local_ai_device.py --adb $taskAdb --serial $Serial
if ($LASTEXITCODE -ne 0) { throw 'Local configuration transfer failed.' }
$taskSetupMethod = if ($LocalDevice) { 'testConfigureLocalAiOnly' } else { 'testConfigureLocalAiAndSeedExamples' }
& $taskAdb -s $Serial shell am instrument -w -r -e notes_local_setup true -e class ('net.micode.notes.LocalAiSetupTest#' + $taskSetupMethod) net.micode.notes.test/android.test.InstrumentationTestRunner *> (Join-Path $taskLocal 'setup.log')
if (-not (Select-String -LiteralPath (Join-Path $taskLocal 'setup.log') -Pattern 'OK \(1 test\)')) { throw 'Local setup failed; inspect work/local-ai/setup.log.' }
& $taskAdb -s $Serial shell input keyevent KEYCODE_WAKEUP
& $taskAdb -s $Serial shell wm dismiss-keyguard
& $taskAdb -s $Serial shell am start -n net.micode.notes/.ui.NotesListActivity -f 0x10008000
if (-not $LocalDevice) {
    & $taskPython scripts\local_ai_device.py --adb $taskAdb --serial $Serial --dismiss-system-dialog
}
Write-Output 'Ready: open Xiaojian to use the local AI gateway.'
if ($taskResumeSupervisor) { Start-ScheduledTask -TaskName 'MiNotes-Local-AI' }
