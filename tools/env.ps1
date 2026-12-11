# TH095 Android port toolchain environment (Windows host).
# ASCII-only on purpose: PowerShell 5.1 reads BOM-less .ps1 files as ANSI.
#
#   Set-ExecutionPolicy -Scope Process Bypass -Force
#   . .\tools\env.ps1

$env:TH095_TOOLS       = "C:\th08-toolchain"
$env:JAVA_HOME         = Join-Path $env:TH095_TOOLS "jdk17"
$env:GRADLE_USER_HOME  = Join-Path $env:TH095_TOOLS "gradle-home"
$env:ANDROID_HOME      = Join-Path $env:TH095_TOOLS "android-sdk"
$env:ANDROID_SDK_ROOT  = $env:ANDROID_HOME
$env:ANDROID_NDK_HOME  = Join-Path $env:ANDROID_HOME "ndk\27.1.12297006"

$env:GRADLE_OPTS = "-Dorg.gradle.jvmargs=-Xmx2048m -XX:MaxMetaspaceSize=512m -Dorg.gradle.daemon=false -Dorg.gradle.parallel=false -Dorg.gradle.workers.max=2 -Dorg.gradle.vfs.watch=false"

$env:TH095_ROOT  = Split-Path $PSScriptRoot -Parent
$env:TH095_GRADLE = Join-Path $env:TH095_TOOLS "gradle\gradle-9.8.2\bin\gradle.bat"

# GNU make (ndk-build) cannot stat paths containing characters outside the ANSI
# code page. The workspace path is Chinese, so build through an ASCII junction.
#   C:\th095ws -> <workspace>
$env:TH095_ALIAS = "C:\th095ws"
if (-not (Test-Path -LiteralPath $env:TH095_ALIAS)) {
  try {
    New-Item -ItemType Junction -Path $env:TH095_ALIAS -Target $env:TH095_ROOT -ErrorAction Stop | Out-Null
  } catch {
    Write-Warning "could not create junction $($env:TH095_ALIAS): $($_.Exception.Message)"
  }
}
if (Test-Path -LiteralPath (Join-Path $env:TH095_ALIAS "th095-port")) {
  $env:TH095_ALIAS_ROOT = $env:TH095_ALIAS
} else {
  $env:TH095_ALIAS_ROOT = $env:TH095_ROOT
}

$candidates = @(
  (Join-Path $env:TH095_TOOLS "git\cmd"),
  (Join-Path $env:TH095_TOOLS "mingw64\bin"),
  (Join-Path $env:JAVA_HOME "bin"),
  (Join-Path $env:ANDROID_HOME "platform-tools"),
  (Join-Path $env:TH095_TOOLS "gradle\gradle-9.8.2\bin")
)
foreach ($path in $candidates) {
  if (Test-Path -LiteralPath $path) { $env:PATH = "$path;$env:PATH" }
}
