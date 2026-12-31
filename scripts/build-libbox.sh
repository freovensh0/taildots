#!/bin/bash
# Reproducible build of android/app/libs/libbox.aar: sing-box v1.14.7 for arm64 Android,
# with only the patches under tools/libbox applied. Writes libbox.aar and its SHA-256 file.
# The AAR also binds the taildots Go bridge so the app contains a single Go runtime.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
WORK=${WORK:-$HOME/.cache/taildots-libbox}
PIN=36c518d82febfc36a2ce65ab5557ab14948e9afa
# Shadowsocks has no build tag in sing-box v1.14.7: include/registry.go always registers
# protocol/shadowsocks for both inbounds and outbounds.
TAGS=with_gvisor,with_wireguard,with_utls,with_tailscale,with_openvpn,badlinkname,tfogo_checklinkname0

mkdir -p "$WORK" "$ROOT/android/app/libs"
cd "$WORK"

if [ ! -d sing-box/.git ]; then
  git clone -q --filter=blob:none https://github.com/SagerNet/sing-box.git sing-box
fi
cd sing-box
if [ "$(git rev-parse HEAD 2>/dev/null || true)" != "$PIN" ]; then
  git fetch -q --depth 1 origin "$PIN" 2>/dev/null || git fetch -q --depth 1 origin tag v1.14.7
  git checkout -q -f "$PIN"
fi
[ "$(git rev-parse HEAD)" = "$PIN" ] || { echo "error: sing-box checkout is not v1.14.7 ($PIN)" >&2; exit 1; }
git clean -qfd
shopt -s nullglob
for patch in "$ROOT"/tools/libbox/*.patch; do
  git apply "$patch"
done
shopt -u nullglob

# Proton's SRP proof and IVPN's Round-3 Kyber-1024 key exchange are built into libbox so
# provider sign-in never needs another Android dependency.

BIN="$WORK/bin"
rm -rf "$BIN" && mkdir -p "$BIN"
export GOTOOLCHAIN=go1.26.11
export GOBIN="$BIN"
export PATH="$BIN:$PATH"
go install "github.com/sagernet/gomobile/cmd/gomobile@v0.1.13"
go install "github.com/sagernet/gomobile/cmd/gobind@v0.1.13"

# libbox and the taildots bridge share one gomobile bind so the app loads one Go
# runtime. Android Q+ keeps the current g in the single TLS_SLOT_APP slot, so two
# independent Go shared libraries in one process corrupt each other's callbacks.
workspace="$WORK/bind-workspace"
rm -rf "$workspace" && mkdir -p "$workspace"
(cd "$workspace" && GOWORK=off go work init "$ROOT" "$WORK/sing-box")
export GOWORK="$workspace/go.work"

# The core bridge and libbox must share one Tailscale module. Linking both
# tailscale.com and github.com/sagernet/tailscale registers the same expvar in
# tsweb/varz, which panics during Go runtime init and crashes the app at launch.
if (cd "$WORK/sing-box" && GOOS=android GOARCH=arm64 CGO_ENABLED=1 go list -tags "$TAGS" -deps ./experimental/libbox github.com/freovensh0/taildots/bridge | grep -q '^tailscale\.com/'); then
  echo "error: tailscale.com and github.com/sagernet/tailscale are both linked; unify the Tailscale imports" >&2
  exit 1
fi

ANDROID_HOME=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-${HOME:-}/opt/android-sdk}}
if [ -z "${ANDROID_HOME:-}" ] || [ ! -d "$ANDROID_HOME" ]; then
  echo "error: Android SDK not found; set ANDROID_HOME" >&2
  exit 1
fi
if [ -z "${ANDROID_NDK_HOME:-}" ]; then
  if [ -d "$ANDROID_HOME/ndk" ]; then
    latest=$(ls "$ANDROID_HOME/ndk" | sort -V | tail -n 1)
    [ -n "$latest" ] && ANDROID_NDK_HOME="$ANDROID_HOME/ndk/$latest"
  fi
fi
[ -n "${ANDROID_NDK_HOME:-}" ] && [ -d "$ANDROID_NDK_HOME" ] || {
  echo "error: Android NDK not found; set ANDROID_NDK_HOME" >&2
  exit 1
}
export ANDROID_HOME ANDROID_NDK_HOME

if [ -z "${JAVA_HOME:-}" ] && [ -n "${HOME:-}" ] && [ -x "$HOME/opt/jdk21/bin/java" ]; then
  JAVA_HOME="$HOME/opt/jdk21"
  export JAVA_HOME
fi
if [ -n "${JAVA_HOME:-}" ]; then
  PATH="$JAVA_HOME/bin:$PATH"
  export PATH
fi
command -v javac >/dev/null 2>&1 || {
  echo "error: javac not found; set JAVA_HOME to a JDK" >&2
  exit 1
}

# gomobile's AndroidAPIPath rejects decimal platform directory names such as
# android-37.0. Select the newest installed platform at or above 33 for the Java stubs
# while keeping -androidapi 33 for the manifest minSdk and NDK target.
BOOTCLASSPATH=
for platform in $(ls -d "$ANDROID_HOME"/platforms/android-* 2>/dev/null | sort -V -r); do
  version=${platform##*/android-}
  major=${version%%.*}
  [[ "$major" =~ ^[0-9]+$ ]] || continue
  if [ "$major" -ge 33 ] && [ -f "$platform/android.jar" ]; then
    BOOTCLASSPATH="$platform/android.jar"
    break
  fi
done
[ -n "$BOOTCLASSPATH" ] || {
  echo "error: Android SDK platform >= 33 not found under $ANDROID_HOME/platforms" >&2
  exit 1
}

OUT="$ROOT/android/app/libs/libbox.new.aar"
"$BIN/gomobile" bind -o "$OUT" -target android/arm64 -androidapi 33 -bootclasspath "$BOOTCLASSPATH" -javapkg=io.nekohasekai -libname=box -trimpath -buildvcs=false \
  -ldflags "-X github.com/sagernet/sing-box/constant.Version=1.14.7 -X runtime.godebugDefault=multipathtcp=0,tlssha1=1,madvdontneed=1 -checklinkname=0 -s -w -buildid=" \
  -tags "$TAGS" \
  ./experimental/libbox github.com/freovensh0/taildots/bridge

OBJCOPY=$(ls "$ANDROID_NDK_HOME"/toolchains/llvm/prebuilt/*/bin/llvm-objcopy | head -n 1)
python3 - "$OUT" "$OBJCOPY" <<'PY'
import os, subprocess, sys, tempfile, zipfile
aar, objcopy = sys.argv[1:]
with zipfile.ZipFile(aar) as z:
    items = [(i, z.read(i)) for i in z.infolist()]
with tempfile.TemporaryDirectory() as d, zipfile.ZipFile(aar + ".tmp", "w") as out:
    for info, data in items:
        if info.filename.endswith(".so"):
            p = os.path.join(d, "lib.so")
            open(p, "wb").write(data)
            subprocess.run([objcopy, "--remove-section=.comment", p], check=True)
            data = open(p, "rb").read()
        info.compress_type = zipfile.ZIP_STORED
        out.writestr(info, data)
os.replace(aar + ".tmp", aar)
PY

mv "$OUT" "$ROOT/android/app/libs/libbox.aar"
rm -f "${OUT%.aar}-sources.jar"
(cd "$ROOT/android/app/libs" && sha256sum libbox.aar > libbox.aar.sha256)
"$ROOT/scripts/libbox-notices.sh"
ls -lh "$ROOT/android/app/libs/libbox.aar"
