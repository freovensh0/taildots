package bridge

import (
	internal "github.com/freovensh0/taildots/internal/androidbridge"
)

type FileSink interface {
	PublishFile(name string, srcPath string) string
}

// Bridge is the public gomobile facade over internal/androidbridge. gomobile
// generates Java bindings in a separate module that cannot use Go
// internal packages directly.
type Bridge struct {
	*internal.Bridge
}

func NewBridge(configDir, dataDir, version, defaultHostname string, sink FileSink) *Bridge {
	return &Bridge{Bridge: internal.NewBridge(configDir, dataDir, version, defaultHostname, sink)}
}
