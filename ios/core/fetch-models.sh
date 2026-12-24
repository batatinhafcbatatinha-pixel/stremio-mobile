#!/bin/sh
# X-Ray's two face models, from the repository of the desktop app (18 MB: not
# kept twice). Origin and licences: stremio-native, assets/xray/README.md.
set -e
cd "$(dirname "$0")"
mkdir -p assets/xray
from=https://raw.githubusercontent.com/batatinhafcbatatinha-pixel/stremio-native/754bdda/assets/xray
fetch() {
  [ -f "assets/xray/$1" ] || curl -fsSL --retry 3 -o "assets/xray/$1" "$from/$1"
  sum=$( (sha256sum "assets/xray/$1" 2>/dev/null || shasum -a 256 "assets/xray/$1") | cut -d' ' -f1)
  [ "$sum" = "$2" ] || { echo "$1: unexpected SHA-256 $sum" >&2; rm -f "assets/xray/$1"; exit 1; }
}
fetch yunet.onnx 8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4
fetch sface.pack 5acc3b28c8a9aa84b566ccc7dc8b110361416b3f8284b884224f361e2e0060ad
