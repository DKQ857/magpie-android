# NOTICE

This repository is an **Android port of [magpie](https://github.com/yetone/magpie)**, which is
Copyright (c) yetone and released under the MIT License (see `LICENSE`).

It does not vendor the upstream tree. `scripts/build-core` clones upstream at the release tag
this port was cut from (`v0.1.5507`) and binds it with gomobile; everything outside `mobile/` and
`android-app/` at build time is upstream's, unchanged.

## What this port adds

| Path | What it is |
| --- | --- |
| `mobile/magpiecore/magpiecore.go` | Go bridge package: `Init`, `Start`, `Stop`, `Link`, `GatewayURL`. Wraps `internal/gui.StartWeb` (what `magpie web` runs) and points `HOME` / XDG folders at the app's private storage. |
| `android-app/` | The Android app: WebView, foreground service, notification, network security config, icon. |
| `scripts/` | Build helpers. |

## What it changes in upstream

1. Adds `mobile/magpiecore` (a new package; no upstream file is edited).
2. `go.mod` gains one tool directive, so gomobile can find gobind inside the module:

   ```
   go get -tool golang.org/x/mobile/cmd/gobind
   ```

   This is the only edit made to upstream's own files, and the build script makes it at clone
   time. Upstream's build for macOS / Windows / Linux / Termux is unaffected.

## Build flavours

The AAR is built with `-tags nogui` (upstream's own tag for `GOOS=android`, where there is no
desktop webview) and `-ldflags "-s -w"`. The app ships `arm64-v8a` only; `gomobile bind` can be
pointed at `android/arm64,android/amd64` for an x86_64 emulator.

## Third-party notices

`mobile/magpiecore/THIRD_PARTY_NOTICES` is upstream's own file, embedded so Settings › About can
show it (`notices.Text`, which upstream's `main` sets from the same file).
