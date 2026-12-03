# Builds magpiecore.aar: upstream magpie v0.1.5507 + mobile/magpiecore, bound
# for Android with gomobile.
#
# Needs: Go 1.27+ (with `go install golang.org/x/mobile/cmd/gomobile@latest`
# done once), Android NDK (ANDROID_NDK_HOME), JDK 17+ for gobind's javac.

param(
    [string]$Version = "v0.1.5507",
    [string]$Upstream = "https://github.com/yetone/magpie",
    [string]$Target = "android/arm64",
    [string]$Out = "android-app/app/libs/magpiecore.aar"
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$clone = Join-Path $root ".upstream"

foreach ($tool in @("go", "gomobile", "git")) {
    if (-not (Get-Command $tool -ErrorAction SilentlyContinue)) {
        throw "$tool is not on PATH"
    }
}
if (-not $env:ANDROID_NDK_HOME -and -not $env:ANDROID_HOME) {
    throw "set ANDROID_NDK_HOME (the NDK's folder) or ANDROID_HOME"
}

if (-not (Test-Path (Join-Path $clone ".git"))) {
    git clone --depth 1 --branch $Version $Upstream $clone
} else {
    Write-Host "using the clone in $clone"
}

# the bridge is this repository's, the rest is upstream's
$dest = Join-Path $clone "mobile/magpiecore"
New-Item -ItemType Directory -Path $dest -Force | Out-Null
Copy-Item -LiteralPath (Join-Path $root "mobile/magpiecore/magpiecore.go") -Destination $dest -Force
Copy-Item -LiteralPath (Join-Path $root "mobile/magpiecore/THIRD_PARTY_NOTICES") -Destination $dest -Force

Push-Location $clone
try {
    # gomobile wants gobind inside the module it binds
    go get -tool golang.org/x/mobile/cmd/gobind

    $out = Join-Path $root $Out
    New-Item -ItemType Directory -Path (Split-Path -Parent $out) -Force | Out-Null
    gomobile bind -target=$Target -androidapi 24 -javapkg=aiusemagpie `
        -tags "nogui" -ldflags "-s -w" -o $out `
        github.com/yetone/magpie/mobile/magpiecore
    if ($LASTEXITCODE -ne 0) { throw "gomobile bind failed" }
    Write-Host "built $out"
} finally {
    Pop-Location
}
