package clipboard

import (
	"bytes"
	"context"
	"errors"
	"os"
	"os/exec"
	"runtime"
	"strings"
)

var ErrDeferred = errors.New("clipboard write deferred to foreground")

type Adapter interface {
	Name() string
	Read(ctx context.Context) (string, error)
	Write(ctx context.Context, text string) error
	UnavailableError() error
}

type LinuxAdapter struct {
	session  string
	readCmd  []string
	writeCmd []string
	tool     string
	missing  error
}

func DetectLinuxAdapter() Adapter {
	if runtime.GOOS != "linux" {
		return &UnavailableAdapter{name: "unsupported", err: errors.New("clipboard sync is only supported on Android foreground and Linux")}
	}
	wayland := strings.Contains(strings.ToLower(os.Getenv("XDG_SESSION_TYPE")), "wayland") || os.Getenv("WAYLAND_DISPLAY") != ""
	if wayland {
		paste, err1 := exec.LookPath("wl-paste")
		copyPath, err2 := exec.LookPath("wl-copy")
		if err1 == nil && err2 == nil {
			return &LinuxAdapter{
				session:  "wayland",
				readCmd:  []string{paste, "--no-newline"},
				writeCmd: []string{copyPath},
				tool:     "wayland (wl-clipboard)",
			}
		}
		return &LinuxAdapter{
			session: "wayland",
			tool:    "wayland",
			missing: errors.New("wayland clipboard requires wl-paste and wl-copy (wl-clipboard)"),
		}
	}
	if xclip, err := exec.LookPath("xclip"); err == nil {
		return &LinuxAdapter{
			session:  "x11",
			readCmd:  []string{xclip, "-selection", "clipboard", "-o"},
			writeCmd: []string{xclip, "-selection", "clipboard", "-i"},
			tool:     "x11 (xclip)",
		}
	}
	if xsel, err := exec.LookPath("xsel"); err == nil {
		return &LinuxAdapter{
			session:  "x11",
			readCmd:  []string{xsel, "--clipboard", "--output"},
			writeCmd: []string{xsel, "--clipboard", "--input"},
			tool:     "x11 (xsel)",
		}
	}
	return &LinuxAdapter{session: "x11", tool: "x11", missing: errors.New("X11 clipboard requires xclip or xsel")}
}

func (a *LinuxAdapter) Name() string { return a.tool }

func (a *LinuxAdapter) UnavailableError() error { return a.missing }

func (a *LinuxAdapter) Read(ctx context.Context) (string, error) {
	if a.missing != nil {
		return "", a.missing
	}
	cmd := exec.CommandContext(ctx, a.readCmd[0], a.readCmd[1:]...)
	var stdout, stderr bytes.Buffer
	cmd.Stdout = &stdout
	cmd.Stderr = &stderr
	err := cmd.Run()
	if err != nil {
		var exitErr *exec.ExitError
		if errors.As(err, &exitErr) && stdout.Len() == 0 {
			return "", nil
		}
		return "", err
	}
	return stdout.String(), nil
}

func (a *LinuxAdapter) Write(ctx context.Context, text string) error {
	if a.missing != nil {
		return a.missing
	}
	cmd := exec.CommandContext(ctx, a.writeCmd[0], a.writeCmd[1:]...)
	cmd.Stdin = strings.NewReader(text)
	var stderr bytes.Buffer
	cmd.Stderr = &stderr
	if err := cmd.Run(); err != nil {
		return errors.New("clipboard write failed: " + err.Error())
	}
	return nil
}

type UnavailableAdapter struct {
	name string
	err  error
}

func (a *UnavailableAdapter) Name() string                         { return a.name }
func (a *UnavailableAdapter) Read(context.Context) (string, error) { return "", a.err }
func (a *UnavailableAdapter) Write(context.Context, string) error  { return a.err }
func (a *UnavailableAdapter) UnavailableError() error              { return a.err }

type FuncAdapter struct {
	AdapterName string
	ReadFunc    func(ctx context.Context) (string, error)
	WriteFunc   func(ctx context.Context, text string) error
	Unavailable func() error
	Manual      bool
}

func (a *FuncAdapter) Name() string { return a.AdapterName }
func (a *FuncAdapter) Read(ctx context.Context) (string, error) {
	if a.ReadFunc == nil {
		return "", errors.New("clipboard read unavailable")
	}
	return a.ReadFunc(ctx)
}
func (a *FuncAdapter) Write(ctx context.Context, text string) error {
	if a.WriteFunc == nil {
		return errors.New("clipboard write unavailable")
	}
	return a.WriteFunc(ctx, text)
}
func (a *FuncAdapter) UnavailableError() error {
	if a.Unavailable != nil {
		return a.Unavailable()
	}
	return nil
}

var _ Adapter = (*LinuxAdapter)(nil)
