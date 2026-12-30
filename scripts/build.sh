#!/bin/sh
set -eu

ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
cd "$ROOT"

VERSION=$(tr -d '[:space:]' < VERSION)
mkdir -p bin
go build -trimpath -ldflags "-X main.version=$VERSION" -o bin/taildots ./cmd/taildots

if [ ! -f android/app/libs/libbox.aar ] ||
  [ -n "$(find bridge internal -type f -newer android/app/libs/libbox.aar -print -quit)" ]; then
  ./scripts/build-libbox.sh
fi

if [ -z "${JAVA_HOME:-}" ] || [ ! -x "$JAVA_HOME/bin/java" ]; then
  if [ -n "${HOME:-}" ] && [ -x "$HOME/opt/jdk21/bin/java" ]; then
    JAVA_HOME="$HOME/opt/jdk21"
    export JAVA_HOME
  fi
fi
if [ -n "${JAVA_HOME:-}" ]; then
  PATH="$JAVA_HOME/bin:$PATH"
  export PATH
fi
if [ -z "${ANDROID_HOME:-}" ] && [ -n "${HOME:-}" ] && [ -d "$HOME/opt/android-sdk" ]; then
  ANDROID_HOME="$HOME/opt/android-sdk"
  export ANDROID_HOME
fi

cd android
if [ -n "${GRADLE_ARGS:-}" ]; then
  ./gradlew $GRADLE_ARGS :app:assembleDebug
else
  ./gradlew :app:assembleDebug
fi
