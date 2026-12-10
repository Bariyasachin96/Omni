#!/usr/bin/env bash
# WHICH ONNX RUNTIME AN APK CARRIES (2026-12-10). The official package's library
# is built with NNAPI and so EXPORTS OrtSessionOptionsAppendExecutionProvider_Nnapi
# (its JNI library imports it); the smaller build of tools/ci/ort/build.sh has no
# NNAPI and does not. (The providers' NAMES are no test: both libraries carry
# them as strings, measured 2026-12-10.) This reads each ABI's libonnxruntime.so
# straight out of the APK and says which it is, with its size.
#
#   bash tools/check/ort-inside.sh <apk> [smaller|official]
#
# Given the expected kind, it fails when any ABI's library is the other one: a
# build that was given the smaller ONNX Runtime must not ship the official one
# (settings.gradle.kts already refuses to fall back; this checks the result).
set -euo pipefail
apk=${1:?usage: ort-inside.sh <apk> [smaller|official]}
want=${2:-}
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
found=0
bad=0
for lib in $(unzip -Z1 "$apk" | grep '^lib/[^/]*/libonnxruntime\.so$'); do
  found=$((found + 1))
  unzip -p "$apk" "$lib" > "$work/lib.so"
  size=$(wc -c < "$work/lib.so")
  if readelf -W --dyn-syms "$work/lib.so" | grep -q 'OrtSessionOptionsAppendExecutionProvider_Nnapi'; then
    kind=official
  else
    kind=smaller
  fi
  echo "$lib: $size bytes, $kind"
  if [ -n "$want" ] && [ "$kind" != "$want" ]; then bad=1; fi
done
if [ "$found" -eq 0 ]; then
  echo "no libonnxruntime.so in $apk" >&2
  exit 1
fi
if [ "$bad" -ne 0 ]; then
  echo "ort-inside  FAILED -- expected the $want ONNX Runtime in $apk" >&2
  exit 1
fi
echo "ort-inside  ok"
