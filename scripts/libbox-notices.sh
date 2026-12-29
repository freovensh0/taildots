#!/bin/bash
# Writes android/app/src/main/assets/notices.txt with the licences of the code linked into
# libbox and the taildots Go bridge, plus taildots' own GPL-3.0 text. Run after scripts/build-libbox.sh.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
WORK=${WORK:-$HOME/.cache/taildots-libbox}
SB="$WORK/sing-box"
TAGS=$(sed -n 's/^TAGS=//p' "$ROOT/scripts/build-libbox.sh")
OUT="$ROOT/android/app/src/main/assets/notices.txt"
mkdir -p "$(dirname "$OUT")"

[ -d "$SB" ] || { echo "error: sing-box checkout not found at $SB; run scripts/build-libbox.sh first" >&2; exit 1; }
workspace="${WORK:-$HOME/.cache/taildots-libbox}/bind-workspace"
if [ ! -f "$workspace/go.work" ]; then
  rm -rf "$workspace" && mkdir -p "$workspace"
  (cd "$workspace" && GOWORK=off go work init "$ROOT" "$SB")
fi
export GOTOOLCHAIN=go1.26.11
export GOWORK="$workspace/go.work"

licence_file() {
  ls "$1" 2>/dev/null | grep -iE '^(LICEN[CS]E|COPYING)' | head -n 1 || true
}

show() {
  if grep -q "Version 2.0, January 2004" "$1" 2>/dev/null && [ "$(wc -c < "$1")" -lt 11800 ]; then
    echo "Licensed under the Apache License, Version 2.0 (full text at the end)."
  else
    cat "$1"
  fi
}

deps() {
  (cd "$SB" && GOOS=android GOARCH=arm64 CGO_ENABLED=1 go list -tags "$TAGS" -deps -f "$1" ./experimental/libbox github.com/freovensh0/taildots/bridge)
}

{
  echo "=== taildots"
  echo "Copyright (C) 2026 the taildots authors. GNU General Public License v3.0 or later:"
  cat "$ROOT/LICENSE"
  echo
  echo "=== Unbraid"
  echo "Parts of the Android VPN engine are derived from Unbraid, licensed under GPL-3.0-or-later."
  echo
  echo "=== sing-box 1.14.7"
  show "$SB/LICENSE"
  echo
  echo "=== Go standard library and runtime"
  cat "$(cd "$SB" && go env GOROOT)/LICENSE"
  deps '{{with .Module}}{{if .Dir}}{{.Path}}|{{.Version}}|{{.Dir}}{{end}}{{end}}' | sort -u | while IFS='|' read -r path version dir; do
    [ -n "$path" ] || continue
    [ "$path" = "github.com/sagernet/sing-box" ] && continue
    name=$(licence_file "$dir")
    [ -n "$name" ] || continue
    echo
    echo "=== $path $version"
    show "$dir/$name"
  done
  echo
  echo "=== GNU General Public License v3.0"
  cat "$ROOT/LICENSE"
} > "$OUT"
echo "notices: $(wc -c < "$OUT") bytes in ${OUT#"$ROOT"/}"
