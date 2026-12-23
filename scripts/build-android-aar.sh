#!/bin/sh
set -eu

ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
cd "$ROOT"

ANDROID_HOME=${ANDROID_HOME:-/home/deploy/opt/android-sdk}
if [ -z "${ANDROID_NDK_HOME:-}" ]; then
  if [ -d "$ANDROID_HOME/ndk" ]; then
    latest=$(ls "$ANDROID_HOME/ndk" | sort -V | tail -n 1)
    if [ -n "$latest" ]; then
      ANDROID_NDK_HOME="$ANDROID_HOME/ndk/$latest"
    fi
  fi
fi
if [ -z "${ANDROID_NDK_HOME:-}" ] || [ ! -d "$ANDROID_NDK_HOME" ]; then
  echo "error: Android NDK not found; set ANDROID_NDK_HOME or install an NDK under $ANDROID_HOME/ndk" >&2
  exit 1
fi
export ANDROID_HOME ANDROID_NDK_HOME

if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/javac" ]; then
  export PATH="$JAVA_HOME/bin:$PATH"
elif ! command -v javac >/dev/null 2>&1 && [ -x /home/deploy/opt/jdk21/bin/javac ]; then
  export JAVA_HOME=/home/deploy/opt/jdk21
  export PATH="$JAVA_HOME/bin:$PATH"
fi
if ! command -v javac >/dev/null 2>&1; then
  echo "error: javac not found; set JAVA_HOME to a JDK 17 or newer" >&2
  exit 1
fi

GOBIN_PATH=$(go env GOPATH)/bin
if [ -d "$GOBIN_PATH" ]; then
  PATH="$GOBIN_PATH:$PATH"
  export PATH
fi
if ! command -v gomobile >/dev/null 2>&1 || ! command -v gobind >/dev/null 2>&1; then
  echo "error: gomobile and gobind not found; install them with: go install golang.org/x/mobile/cmd/gomobile@latest golang.org/x/mobile/cmd/gobind@latest" >&2
  exit 1
fi

out_dir="$ROOT/android/app/libs"
mkdir -p "$out_dir"
out="$out_dir/taildots-core.aar"

CGO_ENABLED=1 gomobile bind \
  -target android/arm64 \
  -androidapi 33 \
  -javapkg=app.taildots \
  -trimpath \
  -o "$out" \
  ./bridge

ls -lh "$out"
