#!/bin/sh
# Builds the Rust core (../core) as a static library for the iOS device and
# the simulator, into ios/build/. Needs Xcode and the Rust targets
# aarch64-apple-ios and aarch64-apple-ios-sim.
set -eu
here="$(cd "$(dirname "$0")" && pwd)"
cd "$here/../core"
export IPHONEOS_DEPLOYMENT_TARGET=16.0
for target in aarch64-apple-ios aarch64-apple-ios-sim; do
    cargo rustc --lib --release --target "$target" --crate-type staticlib
done
mkdir -p "$here/build/ios" "$here/build/ios-sim"
cp target/aarch64-apple-ios/release/libstremio_mobile.a "$here/build/ios/"
cp target/aarch64-apple-ios-sim/release/libstremio_mobile.a "$here/build/ios-sim/"
