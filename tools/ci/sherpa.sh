#!/usr/bin/env bash
# sherpa-onnx for the voices Easy Voice speaks itself (owner, 2026-12-02:
# "Sherpa library add karte hain ... isko hi integrate karo").
#
# Fetches k2-fsa/sherpa-onnx's own Android library at ONE release -- the
# variant with ONNX Runtime linked into libsherpa-onnx-jni.so, so the app
# carries one native library per ABI and no libonnxruntime.so beside it -- into
# app/libs (gitignored), and checks its SHA-256 before it is used.
# app/build.gradle.kts reads it from there. Used by all three CI jobs and by
# tools/bootstrap.sh. Three tries, each with its own timeout.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
VERSION=2.0.3
# The version the build asks for (gradle/libs.versions.toml) must be the one this
# script pins a SHA-256 for.
WANTED=$(sed -n 's/^sherpaOnnx *= *"\([^"]*\)".*/\1/p' "$ROOT/gradle/libs.versions.toml" | head -1)
[ "$WANTED" = "$VERSION" ] || { echo "::error::the build asks for sherpa-onnx $WANTED; tools/ci/sherpa.sh pins $VERSION"; exit 1; }
NAME="sherpa-onnx-static-link-onnxruntime-$VERSION.aar"
SHA256=7744a3a8f08f017d59c2d8ed8d9b700345561f5abe9f4e06dc6eaef3a0b977b4
URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/v$VERSION/$NAME"
DEST="$ROOT/app/libs/$NAME"

good() { [ -f "$1" ] && [ "$(sha256sum "$1" | cut -d' ' -f1)" = "$SHA256" ]; }

if good "$DEST"; then
  echo "sherpa-onnx $VERSION is already here"
  exit 0
fi
mkdir -p "$ROOT/app/libs"
n=0
until [ "$n" -ge 3 ]; do
  if timeout 600 curl -fsSL --retry 2 -o "$DEST.part" "$URL" && good "$DEST.part" && mv "$DEST.part" "$DEST"; then
    echo "sherpa-onnx $VERSION fetched and checked"
    exit 0
  fi
  rm -f "$DEST.part"
  n=$((n + 1)); echo "sherpa-onnx fetch attempt $n failed, trying again"; sleep $((n * 5))
done
echo "::error::could not fetch $NAME with SHA-256 $SHA256"
exit 1
