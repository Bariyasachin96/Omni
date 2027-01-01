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
#
# LTO IS ON, AND IT IS ON HERE RATHER THAN IN THEIR FILE (2026-12-31, main's decision). Their release
# profile sets no LTO and leaves cargo's 16 codegen units. Cargo reads the profile from
# CARGO_PROFILE_RELEASE_* environment variables, so the same two targets build ~21% smaller - arm64
# portable 9,966,520 -> 7,807,024 bytes on this commit - with their Cargo.toml untouched. It is set
# in this script, not in a shell someone remembers, because a job that silently lost these two lines
# would ship a library 2.1 MB larger and nothing in the tree would say why. The record below names
# the profile it was built with, and the job's `What was built` step fails if the size says LTO
# stopped applying.
set -euo pipefail
SRC=${1:?usage: phonon-lib.sh <xn-ptts checkout> <default|portable> <record file>}
VARIANT=${2:?usage: phonon-lib.sh <xn-ptts checkout> <default|portable> <record file>}
OUT=${3:?usage: phonon-lib.sh <xn-ptts checkout> <default|portable> <record file>}
: "${ANDROID_NDK_HOME:?ANDROID_NDK_HOME must point at the NDK (upstream needs it to find the toolchain)}"
export CARGO_PROFILE_RELEASE_LTO=true
export CARGO_PROFILE_RELEASE_CODEGEN_UNITS=1
# PANIC=ABORT (2027-01-01, main's decision on a measured pass): the same portable arm64 library built with it is
# 6,887,104 bytes against 7,806,704 - 919,600 bytes, 11.8%, with all 23 ptts_ exports still there. It is free because
# nothing in this library unwinds across the FFI boundary anyway: a Rust panic reaching the Kotlin side would abort
# regardless. opt-level=s was measured too (-869,024) and NOT taken: it trades speed for size, and the low tier is
# already the slow one.
export CARGO_PROFILE_RELEASE_PANIC=abort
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
  echo "cargo_profile_release_lto=$CARGO_PROFILE_RELEASE_LTO"
  echo "cargo_profile_release_codegen_units=$CARGO_PROFILE_RELEASE_CODEGEN_UNITS"
  echo "cargo_profile_release_panic=$CARGO_PROFILE_RELEASE_PANIC"
  echo "upstream_cargo_toml=not edited"
  # THE ONE PATCH, AND WHETHER IT IS IN THIS BUILD: a library without it cannot load the owner's "low" quality, and the
  # record has to say which one this is (tools/ci/phonon-q4k.patch).
  echo "upstream_patch_q4k=$(grep -c 'model.q4k.gguf' "$SRC/ptts-ffi/src/cpu.rs" || true)"
  echo "ndk=${ANDROID_NDK_HOME##*/}"
  echo "rustc=$(rustc --version 2>/dev/null || echo unknown)"
  for so in "$SRC"/android/jniLibs/*/libptts_ffi.so; do
    [ -f "$so" ] || { echo "phonon-lib: upstream produced no jniLibs .so for $VARIANT"; exit 1; }
    abi=$(basename "$(dirname "$so")")
    # The export count is part of the record: a library that got smaller by exporting fewer of the
    # ten calls the Kotlin side binds to is not a saving, it is a broken engine.
    echo "so=$abi size=$(stat -c%s "$so") sha256=$(sha256sum "$so" | cut -d' ' -f1) ptts_exports=$(readelf --dyn-syms "$so" | grep -c ' ptts_' || true)"
  done
} | tee "$OUT"
