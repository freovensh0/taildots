package notify

import (
	"os/exec"
	"runtime"
)

type Notifier interface {
	Notify(title, body string) error
}

type NoopNotifier struct{}

func (NoopNotifier) Notify(string, string) error { return nil }

type CommandNotifier struct {
	Title string
}

func (n CommandNotifier) Notify(title, body string) error {
	if runtime.GOOS != "linux" {
		return nil
	}
	path, err := exec.LookPath("notify-send")
	if err != nil {
		return nil
	}
	if title == "" {
		title = n.Title
	}
	return exec.Command(path, title, body).Run()
}

func Default() Notifier {
	if runtime.GOOS == "linux" {
		return CommandNotifier{Title: "taildots"}
	}
	return NoopNotifier{}
}
