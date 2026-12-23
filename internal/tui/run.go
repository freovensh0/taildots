package tui

import (
	"context"

	tea "github.com/charmbracelet/bubbletea"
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
