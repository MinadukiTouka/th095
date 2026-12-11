# Install the TH095 APK on a connected device, then show the first logs.
param(
    [string]$Apk = "",
    [switch]$Launch
)
$ErrorActionPreference = "Stop"
. (Join-Path (Split-Path $PSScriptRoot -Parent) "tools\env.ps1")

$adb = Join-Path $env:ANDROID_HOME "platform-tools\adb.exe"
if (-not $Apk) {
    $Apk = Join-Path $env:TH095_ROOT "dist\th095-0.1.0-android-full.apk"
}
if (-not (Test-Path -LiteralPath $Apk)) { throw "APK not found: $Apk" }

$devices = & $adb devices
if ($devices -notmatch "\tdevice$") { throw "no adb device; connect USB and enable debugging" }

Write-Host "installing $Apk"
& $adb install -r $Apk
if ($LASTEXITCODE -ne 0) { throw "adb install failed" }

if ($Launch) {
    & $adb logcat -c
    & $adb shell am start -n com.zun.th095/.LauncherActivity
    Start-Sleep -Seconds 2
    & $adb logcat -s th095:V SDL:V AndroidRuntime:E
}
