#!/usr/bin/env bash
# Build Phonon's Android CPU library and record what it is.
#
#   tools/ci/phonon-lib.sh <xn-ptts checkout> <default|portable> <record file>
#
# WHY THIS EXISTS (2026-12-31). The app is going to carry a Rust library it does not build itself:
# libptts_ffi.so from gradium-ai/xn-ptts. Two things about it decide an APK, and neither can be
# answered by reading: how many bytes it adds, and which of upstream's two arm64 builds to ship -
# their default needs dotprod + fp16 (ARMv8.2, about every phone since 2019, and it crashes on one
# without them) while ARM64_FEATURES= builds a library that runs anywhere and is slower. This builds
# BOTH from one pinned commit and writes each .so's size and sha256 beside it, so the choice is made
# on a number instead of an estimate - the first estimate offered for this library was 19 MB and it
# was a Linux wheel's .so, not Android's.
#
# IT RUNS UPSTREAM'S OWN android/build.sh AND NOTHING ELSE. Not one flag is added here: the two
# variants differ only by the environment variable upstream documents for the portable build. If
# their script ever needs a change to work, that is a finding to report, not a line to patch here.
set -euo pipefail
SRC=${1:?usage: phonon-lib.sh <xn-ptts checkout> <default|portable> <record file>}
VARIANT=${2:?usage: phonon-lib.sh <xn-ptts checkout> <default|portable> <record file>}
OUT=${3:?usage: phonon-lib.sh <xn-ptts checkout> <default|portable> <record file>}
: "${ANDROID_NDK_HOME:?ANDROID_NDK_HOME must point at the NDK (upstream needs it to find the toolchain)}"
case "$VARIANT" in
  default)  unset ARM64_FEATURES || true ;;   # upstream's own default: +dotprod,+fp16
  portable) export ARM64_FEATURES= ;;         # upstream's documented "runs everywhere, slower" build
  *) echo "phonon-lib: unknown variant '$VARIANT' (default|portable)"; exit 2 ;;
esac
COMMIT=$(git -C "$SRC" rev-parse HEAD)
# The build is the only thing measured, so it is the only thing timed: a cached target directory
# from a previous variant is a different set of flags and cargo rebuilds it, which is the point.
bash "$SRC/android/build.sh"
{
  echo "# Phonon's Android CPU library, built from upstream's own android/build.sh"
  echo "variant=$VARIANT"
  echo "commit=$COMMIT"
  echo "arm64_features=${ARM64_FEATURES-<upstream default: +dotprod,+fp16>}"
  echo "ndk=${ANDROID_NDK_HOME##*/}"
  echo "rustc=$(rustc --version 2>/dev/null || echo unknown)"
  for so in "$SRC"/android/jniLibs/*/libptts_ffi.so; do
    [ -f "$so" ] || { echo "phonon-lib: upstream produced no jniLibs .so for $VARIANT"; exit 1; }
    abi=$(basename "$(dirname "$so")")
    echo "so=$abi size=$(stat -c%s "$so") sha256=$(sha256sum "$so" | cut -d' ' -f1)"
  done
} | tee "$OUT"
