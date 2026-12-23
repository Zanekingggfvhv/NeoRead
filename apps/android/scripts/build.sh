#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../../.." && pwd)"
ANDROID_DIR="$ROOT/apps/android"
WEB_DIST="$ROOT/apps/web/dist"
ASSETS_WEB="$ANDROID_DIR/app/src/main/assets/web"
JNILIBS="$ANDROID_DIR/app/src/main/jniLibs"

if [[ -x /home/ubuntu/go-sdk/go/bin/go ]]; then
  export PATH="/home/ubuntu/go-sdk/go/bin:$PATH"
fi
if [[ -z "${ANDROID_HOME:-}" && -d "$HOME/Android/Sdk" ]]; then
  export ANDROID_HOME="$HOME/Android/Sdk"
fi
export ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-$ANDROID_HOME}"

if [[ -z "${ANDROID_HOME:-}" || ! -d "$ANDROID_HOME" ]]; then
  echo "ANDROID_HOME is not set and $HOME/Android/Sdk is missing" >&2
  exit 1
fi

printf 'sdk.dir=%s\n' "$ANDROID_HOME" > "$ANDROID_DIR/local.properties"

echo "==> Building web UI"
(cd "$ROOT" && node scripts/prepare-assets.mjs && NODE_OPTIONS="${NODE_OPTIONS:---max-old-space-size=6144}" pnpm --filter @neoread/web build)

echo "==> Copying web assets"
rm -rf "$ASSETS_WEB"
mkdir -p "$ASSETS_WEB"
cp -a "$WEB_DIST/." "$ASSETS_WEB/"

VERSION="$(node -p "require('$ROOT/package.json').version")"
COMMIT="$(git -C "$ROOT" rev-parse HEAD 2>/dev/null || echo unknown)"
LDFLAGS="-s -w -X main.neoreadVersion=${VERSION} -X main.buildCommit=${COMMIT}"

NDK_BIN=""
if [[ -d "${ANDROID_HOME}/ndk" ]]; then
  NDK_BIN="$(echo "${ANDROID_HOME}"/ndk/*/toolchains/llvm/prebuilt/linux-x86_64/bin | awk '{print $1}')"
fi

build_abi() {
  local abi="$1" goarch="$2"
  local outdir="$JNILIBS/$abi"
  mkdir -p "$outdir"
  echo "==> Cross-compiling neoread-server for android/$goarch ($abi)"
  (
    cd "$ROOT/apps/server"
    if [[ "$goarch" == "amd64" ]]; then
      if [[ -z "$NDK_BIN" || ! -x "$NDK_BIN/x86_64-linux-android26-clang" ]]; then
        echo "android/amd64 needs the Android NDK clang toolchain" >&2
        exit 1
      fi
      CC="$NDK_BIN/x86_64-linux-android26-clang" CGO_ENABLED=1 GOOS=android GOARCH=amd64 \
        go build -trimpath -ldflags="$LDFLAGS" -o "$outdir/libneoread_server.so" ./cmd/neoread-server
    else
      CGO_ENABLED=0 GOOS=android GOARCH="$goarch" go build -trimpath -ldflags="$LDFLAGS" \
        -o "$outdir/libneoread_server.so" ./cmd/neoread-server
    fi
  )
}

rm -rf "$JNILIBS"
build_abi arm64-v8a arm64
build_abi x86_64 amd64

echo "==> Assembling debug APK"
cd "$ANDROID_DIR"
if [[ -x ./gradlew ]]; then
  ./gradlew assembleDebug --no-daemon
elif [[ -x "$HOME/gradle/bin/gradle" ]]; then
  "$HOME/gradle/bin/gradle" assembleDebug --no-daemon
else
  gradle assembleDebug --no-daemon
fi

APK="$ANDROID_DIR/app/build/outputs/apk/debug/app-debug.apk"
echo "==> Built $APK"
ls -lh "$APK"
