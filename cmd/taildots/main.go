package main

import (
	"context"
	"os"
	"os/signal"
	"syscall"

	"github.com/freovensh0/taildots/internal/cli"
)

var version = "0.1.0"

func main() {
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	code := cli.Run(ctx, os.Args[1:], os.Stdin, os.Stdout, os.Stderr, version)
	os.Exit(code)
}
