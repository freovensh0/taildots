package config

import (
	"errors"
	"os"
	"path/filepath"
	"strconv"
)

type Paths struct {
	ConfigDir string
	DataDir   string
	Socket    string
	DBPath    string
	TSNetDir  string
}

func DefaultPaths() (Paths, error) {
	configBase, err := os.UserConfigDir()
	if err != nil {
		return Paths{}, err
	}
	dataBase, err := os.UserHomeDir()
	if err != nil {
		return Paths{}, err
	}
	if xdg := os.Getenv("XDG_DATA_HOME"); xdg != "" {
		dataBase = xdg
	} else {
		dataBase = filepath.Join(dataBase, ".local", "share")
	}
	return PathsFor(filepath.Join(configBase, "taildots"), filepath.Join(dataBase, "taildots")), nil
}

func PathsFor(configDir, dataDir string) Paths {
	runtimeDir := os.Getenv("XDG_RUNTIME_DIR")
	if runtimeDir == "" {
		runtimeDir = os.TempDir()
	}
	socket := filepath.Join(runtimeDir, "taildots.sock")
	if runtimeDir == os.TempDir() {
		socket = filepath.Join(runtimeDir, "taildots-"+strconv.Itoa(os.Getuid())+".sock")
	}
	return Paths{
		ConfigDir: configDir,
		DataDir:   dataDir,
		Socket:    socket,
		DBPath:    filepath.Join(dataDir, "taildots.db"),
		TSNetDir:  filepath.Join(dataDir, "tsnet"),
	}
}

func (p Paths) Ensure() error {
	for _, dir := range []string{p.ConfigDir, p.DataDir, p.TSNetDir} {
		if err := os.MkdirAll(dir, 0o700); err != nil {
			return err
		}
	}
	if err := os.Chmod(p.DataDir, 0o700); err != nil {
		return err
	}
	return nil
}

func (p Paths) DownloadDir() (string, error) {
	home, err := os.UserHomeDir()
	if err != nil {
		return "", err
	}
	base := filepath.Join(home, "Downloads")
	if xdg := os.Getenv("XDG_DOWNLOAD_DIR"); xdg != "" {
		abs, err := filepath.Abs(xdg)
		if err != nil {
			return "", err
		}
		base = abs
	} else if xdgConfig, err := os.UserConfigDir(); err == nil {
		dirs := filepath.Join(xdgConfig, "user-dirs.dirs")
		if raw, err := os.ReadFile(dirs); err == nil {
			base = parseUserDirs(string(raw), base)
		}
	}
	return filepath.Join(base, "taildots"), nil
}

func DefaultDownloadDir() (string, error) {
	home, err := os.UserHomeDir()
	if err != nil {
		return "", err
	}
	base := filepath.Join(home, "Downloads")
	if xdg := os.Getenv("XDG_DOWNLOAD_DIR"); xdg != "" {
		abs, err := filepath.Abs(xdg)
		if err != nil {
			return "", err
		}
		base = abs
	} else if xdgConfig, err := os.UserConfigDir(); err == nil {
		dirs := filepath.Join(xdgConfig, "user-dirs.dirs")
		if raw, err := os.ReadFile(dirs); err == nil {
			base = parseUserDirs(string(raw), base)
		}
	}
	return filepath.Join(base, "taildots"), nil
}

func parseUserDirs(content, fallback string) string {
	home, err := os.UserHomeDir()
	if err != nil {
		return fallback
	}
	for _, line := range splitLines(content) {
		const prefix = "XDG_DOWNLOAD_DIR="
		if len(line) > len(prefix) && line[:len(prefix)] == prefix {
			value := line[len(prefix):]
			value = trimQuotes(value)
			if value != "" {
				return expandHome(value, home)
			}
		}
	}
	return fallback
}

func splitLines(s string) []string {
	var out []string
	start := 0
	for i := 0; i < len(s); i++ {
		if s[i] == '\n' {
			line := s[start:i]
			if len(line) > 0 && line[len(line)-1] == '\r' {
				line = line[:len(line)-1]
			}
			out = append(out, line)
			start = i + 1
		}
	}
	if start < len(s) {
		out = append(out, s[start:])
	}
	return out
}

func trimQuotes(v string) string {
	if len(v) >= 2 && v[0] == '"' && v[len(v)-1] == '"' {
		return v[1 : len(v)-1]
	}
	return v
}

func expandHome(value, home string) string {
	if len(value) >= 2 && value[0] == '$' && value[1] == 'H' {
		if len(value) >= 6 && value[:6] == "$HOME/" {
			return filepath.Join(home, value[6:])
		}
		if value == "$HOME" {
			return home
		}
	}
	return value
}

func ValidateDeviceName(name string) error {
	if name == "" || len(name) > 63 {
		return errors.New("device name must be 1-63 characters")
	}
	for i := 0; i < len(name); i++ {
		c := name[i]
		ok := (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '-'
		if !ok {
			return errors.New("device name may contain only letters, digits and hyphens")
		}
	}
	if name[0] == '-' || name[len(name)-1] == '-' {
		return errors.New("device name must not start or end with a hyphen")
	}
	return nil
}
