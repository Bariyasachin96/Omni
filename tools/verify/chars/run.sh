#!/usr/bin/env bash
# Every character of every script the app has voices for, by class, against the
# UCD's own record. The names are test data (expected.txt), never in the app.
#   tools/verify/chars/run.sh
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
JH=${JAVA_HOME:-/workspace/jdk}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-chars
rm -rf "$WORK"; mkdir -p "$WORK"
# THE COMPILE MUST BE ABLE TO FAIL (2026-12-23). This line ended in "| grep -v warning || true", so a
# harness that stopped compiling exited 0 and the compile gate counted it as built. kotlinc writes the
# log, its own status decides, and the warnings are filtered afterwards.
JAVA_HOME="$JH" "$KOTLINC" -nowarn -include-runtime -d "$WORK/chars.jar" \
    "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/CharactersData.kt" \
    "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/Characters.kt" \
    "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/Devanagari.kt" \
    "$HERE/Main.kt" > "$WORK/kotlinc.log" 2>&1 || { cat "$WORK/kotlinc.log"; exit 1; }
grep -vE "^(warning:|Picked up)" "$WORK/kotlinc.log" || true
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0
"$JH/bin/java" -Dfile.encoding=UTF-8 -cp "$WORK/chars.jar" MainKt "$HERE/expected.txt"
echo
echo "the generated predicate tables, against the UCD"
python3 "$HERE/predicates.py" --repo "$ROOT"
