// Package magpiecore is magpie's Android entry point.
//
// On a desktop `magpie web` starts the gateway and serves the app's page to
// a browser. An Android app can't run a second binary (Android 10 and later
// refuse to execute a file in an app's data folder), so this package starts
// the same backend *inside* the app's process: runmagpie's gateway on
// 127.0.0.1:3425 and the page on 127.0.0.1:3430, and hands the app the link
// that signs its WebView in.
//
// It is built with gomobile (`gomobile bind`), which is why the exported
// functions only take and return strings and an error: everything Java
// can't express stays in here.
package magpiecore

import (
	"context"
	_ "embed"
	"errors"
	"fmt"
	"log"
	"os"
	"path/filepath"
	"sync"

	"github.com/yetone/magpie/internal/appdir"
	"github.com/yetone/magpie/internal/gateway"
	"github.com/yetone/magpie/internal/gui"
	"github.com/yetone/magpie/internal/netproxy"
	"github.com/yetone/magpie/internal/notices"
	"github.com/yetone/magpie/internal/proc"
	"github.com/yetone/magpie/internal/sessions"
	"github.com/yetone/magpie/internal/settings"

	// the built-in plugins, registered with the runtime (internal/pluginrt)
	_ "github.com/yetone/magpie/plugins/all"
)

// thirdParty is THIRD_PARTY_NOTICES, which every other build carries in
// package main (moejs's Intl data and code): Settings › About shows it.
//
//go:embed THIRD_PARTY_NOTICES
var thirdParty string

// Version is what the page shows as magpie's version. The Android port's
// own code is in this repository, so it is the release it was cut from.
const Version = "0.1.5475-android"

var (
	mu      sync.Mutex
	web     *gui.Web
	started bool
	inited  bool
)

// Init points magpie at the app's private folders and makes them. Call it
// once, before Start, with the Context's files and cache directories:
// Android gives every app its own, and magpie writes the agents' configs,
// its keys and its logs under $HOME as it does on a desktop.
//
// Without this, Go's Home would be unset on Android and magpie would fall
// back to /sdcard, where it can't write.
func Init(home, cache string) error {
	mu.Lock()
	defer mu.Unlock()
	if inited {
		return nil
	}
	if home == "" || cache == "" {
		return errors.New("magpiecore: the app's files and cache folders are both needed")
	}
	home = filepath.Clean(home)
	cache = filepath.Clean(cache)
	announce := map[string]string{
		"HOME":            home,
		"XDG_CONFIG_HOME": filepath.Join(home, ".config"),
		"XDG_CACHE_HOME":  cache,
		"XDG_DATA_HOME":   filepath.Join(home, ".local", "share"),
		"XDG_STATE_HOME":  filepath.Join(home, ".local", "state"),
		// Go's os.TempDir is /tmp without it, which Android has no
		// writable copy of
		"TMPDIR": filepath.Join(cache, "tmp"),
		// no agent binaries and no shell on Android: what a desktop's
		// login shell would lend the PATH is nothing here
		"PATH": filepath.Join(home, "bin"),
	}
	for name, value := range announce {
		if err := os.Setenv(name, value); err != nil {
			return fmt.Errorf("magpiecore: %s: %w", name, err)
		}
	}
	for _, dir := range []string{
		home,
		filepath.Join(home, ".config"),
		filepath.Join(home, ".local", "share"),
		filepath.Join(home, ".local", "state"),
		filepath.Join(home, "bin"),
		cache,
		filepath.Join(cache, "tmp"),
	} {
		if err := os.MkdirAll(dir, 0o700); err != nil {
			return fmt.Errorf("magpiecore: %s: %w", dir, err)
		}
	}
	if _, err := appdir.CheckEnv(); err != nil {
		return fmt.Errorf("magpiecore: %w", err)
	}
	notices.Text = thirdParty
	inited = true
	return nil
}

// Start serves the gateway and the page, and returns the link that signs a
// browser in (`http://127.0.0.1:3430/?k=…`). addr is the page's address;
// "" means 127.0.0.1:3430, where `magpie web` puts it.
//
// key is MAGPIE_WEB_KEY: the app keeps one key in its preferences so a
// WebView that was signed in before is still signed in after a restart.
// "" makes a new one for this run.
//
// Start is safe to call again: a page already running answers with its
// link and starts nothing twice.
func Start(addr, key string) (string, error) {
	mu.Lock()
	defer mu.Unlock()
	if !inited {
		return "", errors.New("magpiecore: Init was not called")
	}
	if web != nil {
		return web.Link, nil
	}
	if addr == "" {
		addr = "127.0.0.1:3430"
	}
	if key != "" {
		if err := os.Setenv("MAGPIE_WEB_KEY", key); err != nil {
			return "", err
		}
	}
	gateway.Version = Version
	// The desktop updater replaces the binary magpie runs from and restarts
	// it. On Android the Go code sits in libgojni.so inside the APK: there is
	// no binary to replace, and the check would only paint the header's Update
	// pill over a download that can never land. The app asks this
	// repository's releases itself (AppUpdate.java), so the page's own one is
	// told to stay quiet.
	quietUpdater()
	netproxy.Install()
	// plugin hosts are processes (`node`, `bun`, an agent's backend), each
	// reaped as it ends, as `magpie web` does in a container
	proc.KeepReaping(context.Background())
	w, err := gui.StartWeb(addr, Version)
	if err != nil {
		return "", err
	}
	web = w
	started = true
	return w.Link, nil
}

// quietUpdater turns off the page's own update check, once.
func quietUpdater() {
	s := settings.Load()
	if s.NoAutoUpdate && s.NoUpdatePill {
		return
	}
	s.NoAutoUpdate = true
	s.NoUpdatePill = true
	if err := settings.Save(s); err != nil {
		log.Printf("magpiecore: settings: %v", err)
	}
}

// Stop closes the page and the gateway, saving what the gateway keeps
// (idle sessions, the usage log), and ends the plugin hosts. The app calls
// it when the last screen goes, and the app is going too.
func Stop() {
	mu.Lock()
	defer mu.Unlock()
	if web == nil {
		return
	}
	w := web
	web = nil
	w.Close()
	proc.EndProbes()
	sessions.Saved()
}

// Running says whether Start has served, and Stop hasn't closed, this
// process's gateway and page.
func Running() bool {
	mu.Lock()
	defer mu.Unlock()
	return web != nil
}

// Link is the address of the page and the key that signs it in, "" while
// nothing is served. The app reloads its WebView with it after a restart
// instead of reading a file.
func Link() string {
	mu.Lock()
	defer mu.Unlock()
	if web == nil {
		return ""
	}
	return web.Link
}

// GatewayURL is where agents on this phone point their base URL:
// http://127.0.0.1:3425 (OpenAI-compatible at /v1, Anthropic at /).
func GatewayURL() string {
	mu.Lock()
	defer mu.Unlock()
	if web == nil {
		return ""
	}
	return gateway.URL()
}

// Started reports whether this process has served at all, so the app can
// tell "never started" from "stopped".
func Started() bool {
	mu.Lock()
	defer mu.Unlock()
	return started
}
