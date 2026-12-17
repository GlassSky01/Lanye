#requires -Version 7.0
[CmdletBinding()]
param(
    [Parameter(Mandatory)] [ValidateNotNullOrEmpty()] [string] $Serial,
    [string] $Sdk = $(if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path $env:LOCALAPPDATA 'Android\Sdk' }),
    [switch] $Offline
)
$ErrorActionPreference = 'Stop'
$adb = Join-Path $Sdk 'platform-tools\adb.exe'
if (-not (Test-Path -LiteralPath $adb)) { throw 'Install Android SDK Platform-Tools or set -Sdk.' }

function Invoke-LanyeAdb {
    $lines = & $adb -s $Serial @args
    if ($LASTEXITCODE -ne 0) { throw "Device command failed ($LASTEXITCODE) $lines" }
    $lines
}

$root = Split-Path -Parent $PSScriptRoot
$homeBefore = $env:ANDROID_HOME
Push-Location $root
try {
    $env:ANDROID_HOME = $Sdk
    if ((Invoke-LanyeAdb get-state) -ne 'device') { throw 'Device is unavailable.' }
    if ((Invoke-LanyeAdb shell getprop sys.boot_completed).Trim() -ne '1') { throw 'Wait for the device to finish booting.' }
    $tasks = @('testDebugUnitTest', 'assembleDebug', 'assembleDebugAndroidTest', '--max-workers=2', '--console=plain')
    if ($Offline) { $tasks += '--offline' }
    & .\gradlew.bat @tasks
    if ($LASTEXITCODE -ne 0) { throw 'Gradle checks failed.' }
    Invoke-LanyeAdb install -r -t app\build\outputs\apk\debug\app-debug.apk
    Invoke-LanyeAdb install -r -t app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk
    $report = (Invoke-LanyeAdb shell am instrument -w app.lanye.editor.debug.test/app.lanye.editor.DeviceChecks) -join [Environment]::NewLine
    Write-Host $report
    if ($report -notmatch '(?m)^LANYE_CHECKS_PASSED\s*$') {
        throw 'Instrumentation did not complete successfully. Use an unlocked test device.'
    }
} finally {
    $env:ANDROID_HOME = $homeBefore
    Pop-Location
}
