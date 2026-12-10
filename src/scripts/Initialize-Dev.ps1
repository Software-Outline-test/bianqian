param(
    [string]$SdkRoot = '',
    [string]$JavaHome = '',
    [string]$Python = 'python',
    [string]$GradleZip = '',
    [string]$SystemImage = 'system-images;android-36.1;google_apis_playstore;x86_64',
    [switch]$SkipEmulator
)
$ErrorActionPreference = 'Stop'
$taskRoot = Split-Path -Parent $PSScriptRoot
$taskRepoRoot = Split-Path -Parent $taskRoot
Set-Location -LiteralPath $taskRoot
$taskEnvironmentFile = Join-Path $taskRepoRoot 'work\dev-environment.json'
if (Test-Path -LiteralPath $taskEnvironmentFile) {
    $taskSavedEnvironment = Get-Content -LiteralPath $taskEnvironmentFile -Raw | ConvertFrom-Json
    if (-not $SdkRoot) { $SdkRoot = $taskSavedEnvironment.sdkRoot }
    if (-not $JavaHome) { $JavaHome = $taskSavedEnvironment.javaHome }
}
if (-not $SdkRoot -and (Test-Path -LiteralPath 'local.properties')) {
    $taskLine = Get-Content -LiteralPath 'local.properties' | Where-Object { $_ -match '^sdk\.dir=' } | Select-Object -First 1
    if ($taskLine) { $SdkRoot = $taskLine.Substring(8) -replace '\\:', ':' -replace '\\\\', '\' }
}
if (-not $SdkRoot) { $SdkRoot = $env:ANDROID_HOME }
if (-not $SdkRoot) { $SdkRoot = $env:ANDROID_SDK_ROOT }
if (-not $SdkRoot -and $env:LOCALAPPDATA) { $SdkRoot = Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
if (-not $SdkRoot -or -not (Test-Path -LiteralPath $SdkRoot)) { throw 'Install Android Studio/SDK first, or pass -SdkRoot. See server/README.md.' }
$SdkRoot = (Resolve-Path -LiteralPath $SdkRoot).Path
if (-not $JavaHome) {
    $taskCandidates = @($env:JAVA_HOME, (Join-Path ${env:ProgramFiles} 'Android\Android Studio\jbr'))
    foreach ($taskCandidate in $taskCandidates) {
        if ($taskCandidate -and (Test-Path -LiteralPath (Join-Path $taskCandidate 'release'))) {
            if (Select-String -LiteralPath (Join-Path $taskCandidate 'release') -Pattern '^JAVA_VERSION="21\.') { $JavaHome = $taskCandidate; break }
        }
    }
}
if (-not $JavaHome -or -not (Test-Path -LiteralPath (Join-Path $JavaHome 'bin\java.exe'))) { throw 'Install JDK 21 or pass -JavaHome (Android Studio jbr is supported if version 21).' }
if (-not (Select-String -LiteralPath (Join-Path $JavaHome 'release') -Pattern '^JAVA_VERSION="21\.')) { throw 'This checkout requires JDK 21.' }
$env:JAVA_HOME = $JavaHome
$env:ANDROID_SDK_ROOT = $SdkRoot
$taskLocal = Join-Path $taskRepoRoot 'work\local-ai'
New-Item -ItemType Directory -Path $taskLocal -Force | Out-Null
[System.IO.File]::WriteAllText($taskEnvironmentFile, (@{ sdkRoot=$SdkRoot; javaHome=$JavaHome } | ConvertTo-Json), [System.Text.UTF8Encoding]::new($false))
$taskSdkManager = Join-Path $SdkRoot 'cmdline-tools\latest\bin\sdkmanager.bat'
$taskAvdManager = Join-Path $SdkRoot 'cmdline-tools\latest\bin\avdmanager.bat'
$taskPackages = @{
    'platform-tools' = 'platform-tools\adb.exe'
    'platforms;android-36.1' = 'platforms\android-36.1\android.jar'
    'build-tools;36.0.0' = 'build-tools\36.0.0\aapt2.exe'
}
if (-not $SkipEmulator) {
    $taskPackages['emulator'] = 'emulator\emulator.exe'
    $taskPackages[$SystemImage] = ($SystemImage.Replace(';','\') + '\package.xml')
}
$taskMissing = @($taskPackages.Keys | Where-Object { -not (Test-Path -LiteralPath (Join-Path $SdkRoot $taskPackages[$_])) })
if ($taskMissing.Count -gt 0) {
    if (-not (Test-Path -LiteralPath $taskSdkManager)) { throw 'Install Android SDK Command-line Tools (latest) in Android Studio SDK Manager; see the team guide.' }
    Write-Output 'Installing missing Android SDK packages. Accept SDK licenses beforehand using sdkmanager --licenses.'
    & $taskSdkManager "--sdk_root=$SdkRoot" @taskMissing
    if ($LASTEXITCODE -ne 0) { throw 'SDK installation failed. Review/accept the Android SDK licenses, network access and disk space.' }
}
$taskProperties = 'sdk.dir=' + $SdkRoot.Replace('\','/') + "`n"
if (-not (Test-Path -LiteralPath 'local.properties')) { [System.IO.File]::WriteAllText((Join-Path $taskRoot 'local.properties'), $taskProperties, [System.Text.UTF8Encoding]::new($false)) }
$taskVenv = Join-Path $taskRepoRoot 'work\ai-venv'
$taskPython = Join-Path $taskVenv 'Scripts\python.exe'
if (-not (Test-Path -LiteralPath $taskPython)) {
    & $Python -c 'import sys; assert sys.version_info >= (3,12)'
    if ($LASTEXITCODE -ne 0) { throw 'Install Python 3.12+ and enable python on PATH, or pass -Python.' }
    & $Python -m venv $taskVenv
    if ($LASTEXITCODE -ne 0) { throw 'Python environment creation failed.' }
}
& $taskPython -m pip install --index-url https://pypi.org/simple -r server\requirements-dev.txt
if ($LASTEXITCODE -ne 0) { throw 'Python dependency installation failed.' }
& $taskPython scripts\initialize_env.py
if ($LASTEXITCODE -ne 0) { throw 'Local configuration setup failed.' }
if ($GradleZip) { & $taskPython scripts\bootstrap_gradle.py --zip $GradleZip }
else { & $taskPython scripts\bootstrap_gradle.py }
if ($LASTEXITCODE -ne 0) { throw 'Gradle setup failed. Check network access or pass -GradleZip with the official 9.3.1 binary zip.' }
if (-not $SkipEmulator) {
    $env:ANDROID_AVD_HOME = Join-Path $taskRepoRoot 'work\avds'
    New-Item -ItemType Directory -Path $env:ANDROID_AVD_HOME -Force | Out-Null
    $taskAvdIni = Join-Path $env:ANDROID_AVD_HOME 'NotesAiTest.ini'
    if (-not (Test-Path -LiteralPath $taskAvdIni)) {
        if (-not (Test-Path -LiteralPath $taskAvdManager)) { throw 'Install Android SDK Command-line Tools (latest), then run initialization again to create NotesAiTest.' }
        'no' | & $taskAvdManager create avd --name NotesAiTest --package $SystemImage --path (Join-Path $env:ANDROID_AVD_HOME 'NotesAiTest.avd') --device pixel_6
        if ($LASTEXITCODE -ne 0) { throw 'AVD creation failed. Check the installed system image and virtualization support.' }
    }
}
Write-Output 'Initialization complete. Fill AI_MODEL_API_KEY in server/.env, then run 启动AI测试.cmd. No shared model key is provided.'
