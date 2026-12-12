# Build the TH095 release APK and copy it to dist/.
#
#   powershell -NoProfile -ExecutionPolicy Bypass -File scripts\build-apk.ps1
#   ... -Full        bundle th095.dat + thbgm.dat (personal testing only)
#   ... -Channel dev  applicationIdSuffix, coexists with release
param(
  [string]$VersionName = "0.1.0",
  [string]$Channel = "release",
  [string]$Abis = "arm64-v8a",
    [int]$MinSdk = 21,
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

# AGP 9 on this toolchain emits only the v3 scheme. Re-sign explicitly with
# v1 + v2 + v3 so older Android releases and adb installers accept the APK.
$apk = Join-Path $androidDir "app\build\outputs\apk\release\app-release.apk"
if (-not (Test-Path -LiteralPath $apk)) { throw "APK not found: $apk" }
$apksigner = Join-Path $env:ANDROID_HOME "build-tools\36.0.0\apksigner.bat"
$keystore = Join-Path $env:TH095_ROOT "secrets\debug.keystore"
$keyAlias = "th095debug"
$storePass = "android"
$keyPass = "android"
$keystoreProperties = Join-Path $env:TH095_ROOT "secrets\keystore.properties"
if (Test-Path -LiteralPath $keystoreProperties) {
    $props = @{}
    Get-Content -LiteralPath $keystoreProperties | ForEach-Object {
        if ($_ -match '^\s*([^#=]+)\s*=\s*(.*)$') { $props[$matches[1].Trim()] = $matches[2].Trim() }
    }
    if ($props.ContainsKey("storeFile")) {
        $keystore = $props["storeFile"]
        if (-not [IO.Path]::IsPathRooted($keystore)) {
            $keystore = Join-Path (Split-Path $keystoreProperties -Parent) $keystore
        }
    }
    if ($props.ContainsKey("keyAlias")) { $keyAlias = $props["keyAlias"] }
    if ($props.ContainsKey("storePassword")) { $storePass = $props["storePassword"] }
    if ($props.ContainsKey("keyPassword")) { $keyPass = $props["keyPassword"] }
}
if (-not (Test-Path -LiteralPath $apksigner)) { throw "apksigner not found: $apksigner" }
if (-not (Test-Path -LiteralPath $keystore)) { throw "keystore not found: $keystore" }
$jarsigner = Join-Path $env:JAVA_HOME "bin\jarsigner.exe"
if (-not (Test-Path -LiteralPath $jarsigner)) { throw "jarsigner not found: $jarsigner" }
$v1Apk = "$apk.v1"
& $jarsigner -keystore $keystore -storepass $storePass -keypass $keyPass `
    -signedjar $v1Apk $apk $keyAlias
if ($LASTEXITCODE -ne 0) { throw "jarsigner failed ($LASTEXITCODE)" }
$signedApk = "$apk.signed"
& $apksigner sign --ks $keystore --ks-key-alias $keyAlias `
    --ks-pass "pass:$storePass" --key-pass "pass:$keyPass" `
    --v2-signing-enabled true --v3-signing-enabled true `
    --v4-signing-enabled false --out $signedApk $v1Apk
if ($LASTEXITCODE -ne 0) { throw "apksigner failed ($LASTEXITCODE)" }
Move-Item -LiteralPath $signedApk -Destination $apk -Force
Remove-Item -LiteralPath $v1Apk -Force -ErrorAction SilentlyContinue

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
