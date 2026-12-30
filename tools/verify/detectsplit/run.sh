#!/usr/bin/env bash
# DOES detect = false CHANGE THE SPLIT, OR ONLY THE LABELS? (30 Dec 2026, owner's request through main.)
#
#   tools/verify/detectsplit/run.sh
#   EV_NONLATIN=hin tools/verify/detectsplit/run.sh    the owner's own configuration (Hindi fallback)
#   EV_COMPILE_ONLY=1 tools/verify/detectsplit/run.sh  build the harness and stop
#
# Mixed mode publishes its reading settings through EngineSettings.setReadingSettings, whose value index 8 is
# ReadingSettings.detect. The two tellCoreReading call sites in EasyVoiceTtsService.kt set it true today; the
# question this harness answers is what a false there would do. The same four strings go through
# PortDirect.records with detect 1 and with detect 0, and the records are printed in order - type, text, lang,
# and the raw record - so a boundary change is visible rather than averaged into a count.
#
# IT PASSES WHEN THE SPLIT IS IDENTICAL: same number of records, same texts in the same order, same type on
# every record. It FAILS on any of those moving, and on a record of type 3-5 (one that carries its own
# language, not the detector's) changing its language. A language change on a type 0-2 record is the one
# allowed difference and is listed, not failed - that is the label the detector exists to supply.
#
# NO DEVICE IS NEEDED AND NONE IS USED: PortDirect is Kotlin since the C++ bodies were deleted (2026-12-28).
# CLD2 is the only native code and it is built here from app/src/main/cpp, the same bridge the phone loads.
# The recipe is oldnewreplay's.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=${1:-$(cd "$HERE/../../.." && pwd)}
APP="$ROOT/app/src/main/java/com/sachinbaria/easyvoice"
CPP=${CPP:-$ROOT/app/src/main/cpp}
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
jdk_ok() { [ -n "${1:-}" ] && [ -x "$1/bin/java" ] && "$1/bin/java" -version 2>&1 | grep -qE 'version "([2-9][0-9])'; }
JH=${JAVA_HOME:-}
if ! jdk_ok "$JH"; then JH=""; for c in /workspace/jdk2* /workspace/jdk* "$ROOT/tools/.cache/jdk2" "$ROOT/tools/.cache/jdk" /usr/lib/jvm/*; do jdk_ok "$c" && { JH=$c; break; }; done; fi
[ -n "$JH" ] || { echo "no JDK 19 or newer found: IsoCodes.kt calls Locale.of (the API 36 path), which a 17 does not have"; exit 2; }
export JAVA_HOME="$JH"
WORK=${EV_WORK:-/tmp}/ev-detect-split
rm -rf "$WORK"; mkdir -p "$WORK"
[ -d "$CPP/cld2_src/internal" ] || { echo "no CLD2 sources at $CPP/cld2_src"; exit 2; }
echo "1/2  CLD2"
INC="-I$JH/include -I$JH/include/linux -I$CPP/cld2_src/public -I$CPP/cld2_src/internal -I$CPP"
SRCS=$(python3 "$ROOT/tools/verify/latency/sources.py" "$CPP" | grep -v tts_engine_core | tr '\n' ' ')
g++ -shared -fPIC -O1 -std=c++17 -w -Wno-narrowing $INC -o "$WORK/libcld2bridge.so" $SRCS || { echo "the CLD2 bridge did not build"; exit 1; }
echo "2/2  the port"
"$KOTLINC" -jdk-home "$JH" -include-runtime -d "$WORK/port.jar" \
    "$ROOT/tools/verify/androidstub/SuppressLint.kt" \
    "$APP/UnicodeTables.kt" "$APP/UnicodeData.kt" "$APP/MixChunker.kt" "$APP/Segmenter.kt" "$APP/DecisionSets.kt" "$APP/SegmenterRules.kt" \
    "$APP/SmartNumberKeywords.kt" "$APP/FancyFold.kt" "$APP/Families.kt" "$APP/FamiliesData.kt" \
    "$APP/Characters.kt" "$APP/CharactersData.kt" "$APP/FixedSlots.kt" "$APP/Spans.kt" \
    "$APP/HintTables.kt" "$APP/Cld2Bridge.kt" "$APP/ScriptHints.kt" "$APP/Detectors.kt" \
    "$APP/Wtf8.kt" "$APP/SpanNamer.kt" "$APP/SharedTables.kt" "$APP/SharedSentences.kt" \
    "$APP/WindowedDetector.kt" "$APP/Detection.kt" "$APP/FamilySelection.kt" "$APP/IsoCodes.kt" \
    "$APP/EngineSettings.kt" "$APP/JavaUtf8.kt" "$APP/PortDirect.kt" \
    "$HERE/shim/androidx/collection/lruCache.kt" "$HERE/shim/android/os/Build.kt" \
    "$HERE/stub/EasyVoiceLogger.kt" "$HERE/stub/EasyVoiceTtsService.kt" "$HERE/DetectCheck.kt" > "$WORK/kotlinc.log" 2>&1 \
  || { cat "$WORK/kotlinc.log"; exit 1; }
grep -vE "^(warning:|Picked up)" "$WORK/kotlinc.log" || true
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && { echo "compile only: built $WORK/port.jar"; exit 0; }
exec "$JH/bin/java" -Dfile.encoding=UTF-8 -Dev.root="$ROOT" -Dev.cld2="$WORK/libcld2bridge.so" -jar "$WORK/port.jar"
