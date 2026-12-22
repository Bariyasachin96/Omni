#!/usr/bin/env bash
# A language's voice rows from an index, and Test's country code from a map
# (owner, 2026-11-20): the ref's walks against the tree's lookups.
#   tools/verify/voicerows/run.sh [ref]        default ref: ec3b874 (before)
#   EV_NEG=noinvalidate|nocase                 must FAIL
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
REF=${1:-ec3b874}
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-voicerows
rm -rf "$WORK"; mkdir -p "$WORK"
SRC=$ROOT/app/src/main/java/com/sachinbaria/easyvoice
git -C "$ROOT" show "$REF:app/src/main/java/com/sachinbaria/easyvoice/VoiceRows.kt" > "$WORK/OldVoiceRows.kt"
python3 "$HERE/gen.py" "$WORK/OldVoiceRows.kt" "$SRC/VoiceRows.kt" "$SRC/EngineFinder.kt" "$HERE/Driver.kt" "$WORK/Check.kt"
"$KOTLINC" -nowarn "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v -e '^warning' -e '^Picked up' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -jar "$WORK/check.jar" 2>&1 | grep -v -e JAVA_TOOL -e _JAVA_OPTIONS
