#!/bin/sh
# Builds magpiecore.aar: upstream magpie v0.1.5475 + mobile/magpiecore, bound
# for Android with gomobile.
#
# Needs: Go 1.27+ (with `go install golang.org/x/mobile/cmd/gomobile@latest`
# done once), Android NDK (ANDROID_NDK_HOME), JDK 17+ for gobind's javac.

set -eu

VERSION="${VERSION:-v0.1.5475}"
UPSTREAM="${UPSTREAM:-https://github.com/yetone/magpie}"
TARGET="${TARGET:-android/arm64}"
OUT="${OUT:-android-app/app/libs/magpiecore.aar}"

here=$(cd "$(dirname "$0")/.." && pwd)
clone="$here/.upstream"

command -v go >/dev/null || { echo "go is not on PATH" >&2; exit 1; }
command -v gomobile >/dev/null || { echo "gomobile is not on PATH (go install golang.org/x/mobile/cmd/gomobile@latest)" >&2; exit 1; }
[ -n "${ANDROID_NDK_HOME:-}${ANDROID_HOME:-}" ] || { echo "set ANDROID_NDK_HOME or ANDROID_HOME" >&2; exit 1; }

if [ ! -d "$clone/.git" ]; then
	git clone --depth 1 --branch "$VERSION" "$UPSTREAM" "$clone"
else
	echo "using the clone in $clone"
fi

# the bridge is this repository's, the rest is upstream's
mkdir -p "$clone/mobile/magpiecore"
cp "$here/mobile/magpiecore/magpiecore.go" "$clone/mobile/magpiecore/"
cp "$here/mobile/magpiecore/THIRD_PARTY_NOTICES" "$clone/mobile/magpiecore/"

cd "$clone"
# gomobile wants gobind inside the module it binds
go get -tool golang.org/x/mobile/cmd/gobind

mkdir -p "$(dirname "$here/$OUT")"
gomobile bind -target="$TARGET" -androidapi 24 -javapkg=aiusemagpie \
	-tags "nogui" -ldflags "-s -w" -o "$here/$OUT" \
	github.com/yetone/magpie/mobile/magpiecore

echo "built $here/$OUT"
