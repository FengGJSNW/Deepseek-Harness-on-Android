param([Parameter(ValueFromRemainingArguments=$true)][string[]]$Tasks)
$ErrorActionPreference = 'Stop'
# Respect JAVA_HOME / ANDROID_HOME and Gradle's machine-local SDK configuration.
if (-not $env:GRADLE_USER_HOME) { $env:GRADLE_USER_HOME = Join-Path $PSScriptRoot '.dsha-gradle' }
if (-not $env:ANDROID_USER_HOME) { $env:ANDROID_USER_HOME = Join-Path $PSScriptRoot '.android' }
$env:TEMP = Join-Path $PSScriptRoot '.tmp'
$env:TMP = $env:TEMP
New-Item -ItemType Directory -Force $env:ANDROID_USER_HOME,$env:TEMP | Out-Null
Push-Location $PSScriptRoot
try {
    if (-not $Tasks) { $Tasks = @(':app:assembleDebug', ':app:lintDebug') }
    & .\gradlew.bat --no-daemon --console=plain @Tasks
    $buildExitCode = $LASTEXITCODE
} finally { Pop-Location }
exit $buildExitCode
