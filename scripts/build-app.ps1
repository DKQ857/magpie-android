# Builds the debug APK. Run build-core first: the app links app/libs/magpiecore.aar.

param(
    [string]$Task = ":app:assembleDebug"
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$app = Join-Path $root "android-app"

if (-not (Test-Path (Join-Path $app "app/libs/magpiecore.aar"))) {
    throw "android-app/app/libs/magpiecore.aar is missing: run scripts/build-core first"
}
if (-not $env:ANDROID_HOME -and -not $env:ANDROID_SDK_ROOT) {
    throw "set ANDROID_HOME (the SDK's folder), or write sdk.dir in android-app/local.properties"
}

Push-Location $app
try {
    # the wrapper fetches Gradle 8.9 on its first run
    if ($IsWindows -or $env:OS -eq "Windows_NT") { & .\gradlew.bat $Task } else { & ./gradlew $Task }
    if ($LASTEXITCODE -ne 0) { throw "gradle failed" }
    Write-Host "built android-app/app/build/outputs/apk/debug/app-debug.apk"
} finally {
    Pop-Location
}
