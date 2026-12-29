#!/usr/bin/env bash
set -euo pipefail
ndk="$1"
out="$2"
case "$(uname -s)" in
    Darwin) host=darwin-x86_64 ;;
    Linux) host=linux-x86_64 ;;
    *) echo "Mihomo requires macOS or Linux" >&2; exit 1 ;;
esac
mkdir -p "$out/src"
cp "$(dirname "$0")"/../native/otv/* "$out/src/"
cd "$out/src"
export GOOS=android CGO_ENABLED=1
build_android_core() {
    export GOARCH="$1" CC="$ndk/toolchains/llvm/prebuilt/$host/bin/${2}26-clang"
    mkdir -p "$out/jni/$3"
    go build -mod=mod -trimpath -buildmode=c-shared -ldflags="-s -w -extldflags=-Wl,-z,max-page-size=16384" -o "$out/jni/$3/libotv.so" .
    mv "$out/jni/$3/libotv.h" "$out/src/$3.h"
}
build_android_core arm64 aarch64-linux-android arm64-v8a
build_android_core arm armv7a-linux-androideabi armeabi-v7a
build_android_core amd64 x86_64-linux-android x86_64

mkdir -p "$out/assets/licenses"
module_dir="$(go list -mod=mod -m -f '{{.Dir}}' github.com/metacubex/mihomo)"
cp "$module_dir/LICENSE" "$out/assets/licenses/mihomo.txt"
