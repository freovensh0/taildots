package config

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestPathsForSocket(t *testing.T) {
	t.Setenv("XDG_RUNTIME_DIR", "/run/user/1000")
	p := PathsFor("/tmp/cfg", "/tmp/data")
	if p.Socket != "/run/user/1000/taildots.sock" {
		t.Fatalf("socket = %q", p.Socket)
	}
	if p.DBPath != "/tmp/data/taildots.db" || p.TSNetDir != "/tmp/data/tsnet" {
		t.Fatalf("paths = %+v", p)
	}
	t.Setenv("XDG_RUNTIME_DIR", "")
	p = PathsFor("/tmp/cfg", "/tmp/data")
	if !strings.HasPrefix(p.Socket, filepath.Join(os.TempDir(), "taildots-")) || !strings.HasSuffix(p.Socket, ".sock") {
		t.Fatalf("fallback socket = %q", p.Socket)
	}
}

func TestEnsureCreatesPrivateDirectories(t *testing.T) {
	root := t.TempDir()
	p := PathsFor(filepath.Join(root, "config"), filepath.Join(root, "data"))
	if err := p.Ensure(); err != nil {
		t.Fatal(err)
	}
	for _, dir := range []string{p.ConfigDir, p.DataDir, p.TSNetDir} {
		info, err := os.Stat(dir)
		if err != nil {
			t.Fatal(err)
		}
		if !info.IsDir() {
			t.Fatalf("%s is not a directory", dir)
		}
	}
	info, err := os.Stat(p.DataDir)
	if err != nil {
		t.Fatal(err)
	}
	if info.Mode().Perm() != 0o700 {
		t.Fatalf("data dir mode = %o", info.Mode().Perm())
	}
}

func TestDownloadDirResolution(t *testing.T) {
	home := t.TempDir()
	t.Setenv("HOME", home)
	t.Setenv("XDG_CONFIG_HOME", filepath.Join(home, ".config"))
	t.Setenv("XDG_DOWNLOAD_DIR", "")
	dir, err := DefaultDownloadDir()
	if err != nil {
		t.Fatal(err)
	}
	if dir != filepath.Join(home, "Downloads", "taildots") {
		t.Fatalf("default download dir = %q", dir)
	}

	custom := filepath.Join(home, "CustomDl")
	t.Setenv("XDG_DOWNLOAD_DIR", custom)
	dir, err = DefaultDownloadDir()
	if err != nil {
		t.Fatal(err)
	}
	if dir != filepath.Join(custom, "taildots") {
		t.Fatalf("xdg download dir = %q", dir)
	}

	t.Setenv("XDG_DOWNLOAD_DIR", "")
	cfgDir := filepath.Join(home, ".config")
	if err := os.MkdirAll(cfgDir, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(cfgDir, "user-dirs.dirs"), []byte("XDG_DESKTOP_DIR=\"$HOME/Desktop\"\nXDG_DOWNLOAD_DIR=\"$HOME/FromDirs\"\n"), 0o644); err != nil {
		t.Fatal(err)
	}
	dir, err = DefaultDownloadDir()
	if err != nil {
		t.Fatal(err)
	}
	if dir != filepath.Join(home, "FromDirs", "taildots") {
		t.Fatalf("user-dirs download dir = %q", dir)
	}
	paths, err := DefaultPaths()
	if err != nil {
		t.Fatal(err)
	}
	if paths.ConfigDir != filepath.Join(cfgDir, "taildots") {
		t.Fatalf("config dir = %q", paths.ConfigDir)
	}
	pathsDl, err := paths.DownloadDir()
	if err != nil {
		t.Fatal(err)
	}
	if pathsDl != dir {
		t.Fatalf("paths download dir = %q", pathsDl)
	}
}

func TestParseUserDirsVariants(t *testing.T) {
	t.Setenv("HOME", "/home/alice")
	if got := parseUserDirs("XDG_DOWNLOAD_DIR=\"/home/alice/Dl\"\r\n", "/fallback"); got != "/home/alice/Dl" {
		t.Fatalf("quoted value = %q", got)
	}
	if got := parseUserDirs("XDG_DOWNLOAD_DIR=\"$HOME\"\n", "/fallback"); got != "/home/alice" {
		t.Fatalf("home value = %q", got)
	}
	if got := parseUserDirs("XDG_DESKTOP_DIR=\"$HOME/Desktop\"\n", "/fallback"); got != "/fallback" {
		t.Fatalf("fallback = %q", got)
	}
	if got := parseUserDirs("", "/fallback"); got != "/fallback" {
		t.Fatalf("empty fallback = %q", got)
	}
}

func TestValidateDeviceName(t *testing.T) {
	valid := []string{"a", "laptop", "My-PC-2", strings.Repeat("a", 63)}
	for _, name := range valid {
		if err := ValidateDeviceName(name); err != nil {
			t.Fatalf("%q should be valid: %v", name, err)
		}
	}
	invalid := []string{"", "-abc", "abc-", "has space", "under_score", "döt", strings.Repeat("a", 64)}
	for _, name := range invalid {
		if err := ValidateDeviceName(name); err == nil {
			t.Fatalf("%q should be invalid", name)
		}
	}
}
