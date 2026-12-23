#!/usr/bin/env bash
# Clone CLD2, the language detector the native core links, into
# app/src/main/cpp/cld2_src (gitignored; the build never checks it in). One
# script for all three CI jobs.
#
# Run 738 sat on this for 33 minutes -- it normally takes 45 seconds -- because
# a clone hung with no timeout to kill it. Each try gets its own timeout, and
# the step fails fast instead of burning the job's budget.
set -u
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
DEST="$ROOT/app/src/main/cpp/cld2_src"
mkdir -p "$ROOT/app/src/main/cpp"
n=0
until [ "$n" -ge 3 ]; do
  rm -rf "$DEST"
  if timeout 240 git clone --depth 1 https://github.com/CLD2Owners/cld2.git "$DEST"; then
    # <cstdio> FOR FILE* (2026-12-23). public/compact_lang_det.h declares
    # DumpResultChunkVector(FILE*, ...) and includes no stdio header, so a
    # translation unit that includes it first fails to parse from there on and
    # every declaration after it silently never arrives - which surfaces as a
    # "not a member of CLD2" error at a call site far away. The core survives only
    # because it includes <cstdio> itself first. Idempotent: applied once.
    python3 - "$DEST/public/compact_lang_det.h" <<'PATCH'
import sys
p = sys.argv[1]
s = open(p, encoding="utf-8").read()
if "#include <cstdio>" not in s:
    marker = "// Author: dsites@google.com (Dick Sites)
//"
    if marker in s:
        s = s.replace(marker, marker + "

#include <cstdio>  // FILE* below, and no stdio header of our own", 1)
        open(p, "w", encoding="utf-8").write(s)
PATCH
    exit 0
  fi
  n=$((n + 1)); echo "clone attempt $n failed, trying again"; sleep $((n * 5))
done
echo "::error::could not clone CLD2"
exit 1
