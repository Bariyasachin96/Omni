#!/usr/bin/env bash
# firstValidCodePoint: the Kotlin against the core, over every code point.
#   tools/verify/firstvalid/run.sh
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
JH=${JAVA_HOME:-/workspace/jdk}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-firstvalid
rm -rf "$WORK"; mkdir -p "$WORK"
echo "1/4  the corpus"
python3 "$HERE/gen.py" > "$WORK/cases.txt"
echo "     $(wc -l < "$WORK/cases.txt") cases"
echo "2/4  the core (g++)"
python3 "$ROOT/tools/verify/make_core_inc.py" --source "$ROOT/app/src/main/cpp/tts_engine_core.cpp" \
    --until firstValidCodePointU16 --out "$WORK/core.inc" >/dev/null
cp "$HERE/cpp.cpp" "$WORK/"
(cd "$WORK" && g++ ${EV_CXXFLAGS:--O2} -std=c++17 -I. -o cpp cpp.cpp)
echo "3/4  the Kotlin (kotlinc)"
JAVA_HOME="$JH" "$KOTLINC" -nowarn -include-runtime -d "$WORK/firstvalid.jar" \
    "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/UnicodeData.kt" \
    "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/Segmenter.kt" \
    "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/Detection.kt" \
    "$HERE/kotlin/Driver.kt" 2>&1 | grep -vE "^(warning:|Picked up)" || true
echo "4/4  comparing"
"$WORK/cpp" < "$WORK/cases.txt" > "$WORK/cpp.out"
"$JH/bin/java" -Dfile.encoding=UTF-8 -cp "$WORK/firstvalid.jar" DriverKt < "$WORK/cases.txt" > "$WORK/ours.out"
python3 "$HERE/compare.py" "$WORK/cases.txt" "$WORK/cpp.out" "$WORK/ours.out"
