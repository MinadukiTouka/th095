# Build the TH095 release APK and copy it to dist/.
#
#   powershell -NoProfile -ExecutionPolicy Bypass -File scripts\build-apk.ps1
#   ... -Full        bundle th095.dat + thbgm.dat (personal testing only)
#   ... -Channel dev  applicationIdSuffix, coexists with release
param(
  [string]$VersionName = "0.1.0",
  [string]$Channel = "release",
  [string]$Abis = "arm64-v8a",
  [int]$MinSdk = 28,
  [switch]$Full
)
$ErrorActionPreference = "Stop"
Set-ExecutionPolicy -Scope Process Bypass -Force
. (Join-Path (Split-Path $PSScriptRoot -Parent) "tools\env.ps1")

# Always regenerate the portable source tree; it is cheap and keeps the build
# reproducible from the pinned upstream snapshot.
& powershell -NoProfile -ExecutionPolicy Bypass -File (Join-Path $PSScriptRoot "prepare-source.ps1")
if ($LASTEXITCODE -ne 0) { throw "prepare-source failed" }

$versionCode = [int](($VersionName -split '\.') | ForEach-Object { [int]$_ } | ForEach-Object -Begin { $n = 0 } -Process { $n = $n * 100 + $_ } -End { $n })
$props = @(
  "-Pth095.abis=$Abis",
  "-Pth095.minSdk=$MinSdk",
  "-Pth095.channel=$Channel",
  "-Pth095.versionName=$VersionName",
  "-Pth095.versionCode=$versionCode"
)
if ($Full) { $props += "-Pth095.bundleGameData=true" }
$keystore = Join-Path $env:TH095_ROOT "secrets\keystore.properties"
if (Test-Path -LiteralPath $keystore) { $props += "-Pth095.keystore=$keystore" }

$androidDir = Join-Path $env:TH095_ALIAS_ROOT "th095-port\android"
Write-Host "building com.zun.th095 $VersionName ($versionCode), channel $Channel, abis $Abis, full=$($Full.IsPresent)"
Write-Host "gradle project: $androidDir"

# Switching between -Full and public builds leaves a huge merged-asset tree
# that Windows sometimes refuses to delete while Gradle is watching it. Drop
# the generated asset staging directories before every build; both tasks
# recreate them.
foreach ($stale in @(
    (Join-Path $androidDir "app\build\intermediates\assets"),
    (Join-Path $androidDir "app\build\generated\bundledAssets")
)) {
  if (Test-Path -LiteralPath $stale) {
    try { Remove-Item -LiteralPath $stale -Recurse -Force -ErrorAction Stop }
    catch { Write-Warning "could not remove stale $stale : $($_.Exception.Message)" }
  }
}

Push-Location $androidDir
try {
  & $env:TH095_GRADLE assembleRelease --no-watch-fs @props
  if ($LASTEXITCODE -ne 0) { throw "gradle assembleRelease failed ($LASTEXITCODE)" }
} finally {
  Pop-Location
}

$apk = Join-Path $androidDir "app\build\outputs\apk\release\app-release.apk"
if (-not (Test-Path -LiteralPath $apk)) { throw "APK not found: $apk" }

$dist = Join-Path $env:TH095_ROOT "dist"
New-Item -ItemType Directory -Force $dist | Out-Null
$suffix = if ($Channel -eq "release") { "" } else { "-$Channel" }
$abiSuffix = if ($Abis -eq "arm64-v8a") { "" } else { "-" + ($Abis -replace ',', '_') }
$fullSuffix = if ($Full) { "-full" } else { "" }
$name = "th095-$VersionName-android$suffix$abiSuffix$fullSuffix.apk"
$target = Join-Path $dist $name
Copy-Item -LiteralPath $apk -Destination $target -Force
$hash = (Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash.ToLowerInvariant()
"$hash  $name" | Set-Content -LiteralPath ($target + ".sha256") -Encoding ASCII
Write-Host "APK: $target"
Write-Host "size: $((Get-Item $target).Length) bytes"
Write-Host "sha256: $hash"
exit 0
