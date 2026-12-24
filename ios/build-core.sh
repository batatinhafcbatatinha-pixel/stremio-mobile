#!/bin/sh
# Builds the Rust side (core/) as a static library for the iOS device and the
# simulator, into build/. Needs Xcode and the Rust targets aarch64-apple-ios
# and aarch64-apple-ios-sim. `build-core.sh device` skips the simulator.
set -eu
here="$(cd "$(dirname "$0")" && pwd)"
cd "$here/core"
sh fetch-models.sh
export IPHONEOS_DEPLOYMENT_TARGET=16.0
build() {
    cargo build --lib --release --target "$1"
    mkdir -p "$here/build/$2"
    cp "target/$1/release/libstremio_ios.a" "$here/build/$2/"
}
build aarch64-apple-ios ios
[ "${1:-}" = device ] || build aarch64-apple-ios-sim ios-sim
