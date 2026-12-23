package tui

import (
	"context"
	"fmt"
	"os"
	"os/exec"

	tea "github.com/charmbracelet/bubbletea"

	"github.com/freovensh0/taildots/internal/protocol"
)

func Run(ctx context.Context, version string) error {
	backend, err := newLocalBackend()
	if err != nil {
		return err
	}
	program := tea.NewProgram(NewModel(backend, version), tea.WithAltScreen(), tea.WithContext(ctx))
	_, err = program.Run()
	return err
}

func launchShell(dev protocol.Device) tea.Cmd {
	exe, err := os.Executable()
	if err != nil {
		return func() tea.Msg { return actionMsg{err: err, reload: true} }
	}
	cmd := exec.Command(exe, "shell", dev.Name)
	cmd.Env = os.Environ()
	return tea.ExecProcess(cmd, func(err error) tea.Msg {
		if err != nil {
			return actionMsg{err: fmt.Errorf("shell session ended: %w", err), reload: true}
		}
		return actionMsg{notice: "Shell session ended", reload: true}
	})
}
