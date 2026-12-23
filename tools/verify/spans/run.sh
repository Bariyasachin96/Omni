#!/usr/bin/env bash
# The span walk, one function at a time: scriptSlot first.
#   tools/verify/spans/run.sh [function]
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
JH=${JAVA_HOME:-/workspace/jdk}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-spans
rm -rf "$WORK"; mkdir -p "$WORK"
echo "1/3  the core (g++)"
python3 "$ROOT/tools/verify/make_core_inc.py" --source "$ROOT/app/src/main/cpp/tts_engine_core.cpp" \
    --until scanScriptRuns --out "$WORK/core.inc" >/dev/null
cp "$HERE/cpp.cpp" "$WORK/"
(cd "$WORK" && g++ ${EV_CXXFLAGS:--O2} -std=c++17 -I. -I"$ROOT/app/src/main/cpp/cld2_src/public" -I"$ROOT/app/src/main/cpp/cld2_src/internal" -o cpp cpp.cpp)
echo "2/3  the Kotlin (kotlinc)"
# THE COMPILE MUST BE ABLE TO FAIL (2026-12-23): "| grep -v warning || true" made a harness that stopped
# compiling exit 0, and the compile gate counted it as built.
JAVA_HOME="$JH" "$KOTLINC" -nowarn -include-runtime -d "$WORK/spans.jar" \
    "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/UnicodeData.kt" \
    "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/Spans.kt" \
    "$HERE/kotlin/Driver.kt" > "$WORK/kotlinc.log" 2>&1 || { cat "$WORK/kotlinc.log"; exit 1; }
grep -vE "^(warning:|Picked up)" "$WORK/kotlinc.log" || true
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0
echo "3/3  comparing over every code point and the mixed corpus"
python3 "$HERE/gen.py" > "$WORK/cases.txt"
"$WORK/cpp" < "$WORK/cases.txt" > "$WORK/cpp.out"
"$JH/bin/java" -Dfile.encoding=UTF-8 -cp "$WORK/spans.jar" DriverKt < "$WORK/cases.txt" > "$WORK/ours.out"
if cmp -s "$WORK/cpp.out" "$WORK/ours.out"; then
    echo "IDENTICAL: scriptSlot and scanScriptRuns, $(wc -l < "$WORK/cases.txt") cases"
else
    diff "$WORK/cpp.out" "$WORK/ours.out" | head -8
    echo "DIFFERS"
    exit 1
fi
