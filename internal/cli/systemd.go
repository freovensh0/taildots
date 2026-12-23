package cli

import (
	"context"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"time"
)

func systemdUnit(binary string) string {
	execStart := binary
	if strings.ContainsAny(binary, " \t\"'") {
		execStart = `"` + strings.ReplaceAll(binary, `"`, `\"`) + `"`
	}
	return fmt.Sprintf(`[Unit]
Description=taildots tailnet link daemon
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
ExecStart=%s daemon --foreground
Restart=on-failure
RestartSec=3

[Install]
WantedBy=default.target
`, execStart)
}

func systemdUnitPath() (string, error) {
	home, err := os.UserHomeDir()
	if err != nil {
		return "", err
	}
	return filepath.Join(home, ".config", "systemd", "user", "taildots.service"), nil
}

func currentBinary() (string, error) {
	exe, err := os.Executable()
	if err != nil {
		return "", err
	}
	if resolved, err := filepath.EvalSymlinks(exe); err == nil {
		exe = resolved
	}
	return exe, nil
}

func runSystemctl(ctx context.Context, args ...string) (string, error) {
	path, err := exec.LookPath("systemctl")
	if err != nil {
		return "", err
	}
	callCtx, cancel := context.WithTimeout(ctx, 20*time.Second)
	defer cancel()
	cmd := exec.CommandContext(callCtx, path, append([]string{"--user"}, args...)...)
	out, err := cmd.CombinedOutput()
	return strings.TrimSpace(string(out)), err
}

func systemdUnavailableMessage(binary string) string {
	return fmt.Sprintf("systemctl --user is unavailable or failed; you can run the daemon in the foreground instead: %s daemon --foreground", binary)
}

func runUp(ctx context.Context, stdout io.Writer) error {
	binary, err := currentBinary()
	if err != nil {
		return err
	}
	if _, err := exec.LookPath("systemctl"); err != nil {
		return fmt.Errorf("%s", systemdUnavailableMessage(binary))
	}
	unitPath, err := systemdUnitPath()
	if err != nil {
		return err
	}
	if _, err := os.Stat(unitPath); os.IsNotExist(err) {
		if err := os.MkdirAll(filepath.Dir(unitPath), 0o755); err != nil {
			return err
		}
		tmp := unitPath + ".tmp"
		if err := os.WriteFile(tmp, []byte(systemdUnit(binary)), 0o644); err != nil {
			return err
		}
		if err := os.Rename(tmp, unitPath); err != nil {
			_ = os.Remove(tmp)
			return err
		}
	} else if err != nil {
		return err
	}
	if out, err := runSystemctl(ctx, "daemon-reload"); err != nil {
		return fmt.Errorf("%s (%s: %v)", systemdUnavailableMessage(binary), out, err)
	}
	if out, err := runSystemctl(ctx, "enable", "--now", "taildots"); err != nil {
		return fmt.Errorf("%s (%s: %v)", systemdUnavailableMessage(binary), out, err)
	}
	fmt.Fprintf(stdout, "taildots service enabled and started (%s)\n", unitPath)
	return nil
}

func runDown(ctx context.Context, stdout io.Writer) error {
	binary, _ := currentBinary()
	if _, err := exec.LookPath("systemctl"); err != nil {
		return fmt.Errorf("%s", systemdUnavailableMessage(binary))
	}
	var firstErr error
	if out, err := runSystemctl(ctx, "stop", "taildots"); err != nil {
		firstErr = fmt.Errorf("%s (%s: %v)", systemdUnavailableMessage(binary), out, err)
	}
	if out, err := runSystemctl(ctx, "disable", "taildots"); err != nil && firstErr == nil {
		firstErr = fmt.Errorf("%s (%s: %v)", systemdUnavailableMessage(binary), out, err)
	}
	if firstErr != nil {
		return firstErr
	}
	fmt.Fprintln(stdout, "taildots service stopped and disabled")
	return nil
}

func systemdActive(ctx context.Context) string {
	if _, err := exec.LookPath("systemctl"); err != nil {
		return ""
	}
	callCtx, cancel := context.WithTimeout(ctx, 800*time.Millisecond)
	defer cancel()
	out, _ := exec.CommandContext(callCtx, "systemctl", "--user", "is-active", "taildots").Output()
	state := strings.TrimSpace(string(out))
	if state == "" {
		return ""
	}
	return state
}
