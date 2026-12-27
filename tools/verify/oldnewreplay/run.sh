#!/usr/bin/env bash
# THE PORT AGAINST THE RECORDED CORE, on a JVM, with no old core in the process.
#
#   tools/verify/oldnewreplay/run.sh                every case
#   EV_COMPILE_ONLY=1 tools/verify/oldnewreplay/run.sh   build, then stop
#
# WHAT THIS PROVES. tools/verify/oldnew/corpus/oldnew.corpus.gz is what the C++ core in this
# tree answered for oldnew's 104,640 cases, recorded before the core was deleted. This walks the
# same cases in the same order, asks the Kotlin port the same question, and compares the recorded
# line - so the differential proof survives the C++ it was taken from.
#
# IT BUILDS CLD2 AND NOTHING ELSE NATIVE. The port's detection calls CLD2 through
# app/src/main/cpp/bridge/cld2_bridge.cpp, which the app itself still needs and which the removal
# does not touch; the harness compiles it into a .so and loads it, so the detector in the harness
# is the library the phone uses rather than a recording of it.
#
# NOTHING HERE IS CAPTURED FROM A DEVICE. The script-language table IsoCodes reads is the app's
# own UnicodeTables.kt, in the tree, so the harness compiles the same table the phone runs. The
# only platform stand-in is shim/android/os/Build.kt, which answers the SDK_INT question IsoCodes
# asks before choosing Locale.of or the constructor (see that file).
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
APP="$ROOT/app/src/main/java/com/sachinbaria/easyvoice"
CPP="$ROOT/app/src/main/cpp"
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
# THE CORPUS IS THIS HARNESS'S NOW (2026-12-26). It was recorded by oldnew's record.sh and lived under
# tools/verify/oldnew/corpus until oldnew was retired in the same day's deletion; a reference left at a dead
# path is a reference the next person deletes, and the build that ran this harness after the deletion printed
# "no corpus at .../tools/verify/oldnew/corpus/oldnew.corpus.gz" and then reported the JOB green, because the
# step piped the harness through tee and read tee's exit status. It lives beside the harness that reads it now.
CORPUS=${1:-$ROOT/tools/verify/oldnewreplay/corpus/oldnew.corpus.gz}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-oldnewreplay
rm -rf "$WORK"; mkdir -p "$WORK"

jdk_ok() { [ -n "${1:-}" ] && [ -x "$1/bin/java" ] && "$1/bin/java" -version 2>&1 | grep -qE 'version "([2-9][0-9])'; }
JH=${JAVA_HOME:-}
if ! jdk_ok "$JH"; then JH=""; for c in /workspace/jdk2* /workspace/jdk* "$ROOT/tools/.cache/jdk2" "$ROOT/tools/.cache/jdk" /usr/lib/jvm/*; do jdk_ok "$c" && { JH=$c; break; }; done; fi
[ -n "$JH" ] || { echo "no JDK 19 or newer found: IsoCodes.kt calls Locale.of (the API 36 path), which a 17 does not have"; exit 2; }
export JAVA_HOME="$JH"

[ -f "$CORPUS" ] || { echo "no corpus at $CORPUS (recorded by oldnew's record.sh while the C++ existed; the file lives beside this harness now)"; exit 2; }
[ -d "$CPP/cld2_src/internal" ] || { echo "clone CLD2 into app/src/main/cpp/cld2_src first (tools/ci/clone-cld2.sh)"; exit 2; }

echo "1/3  CLD2, the only native code this needs"
INC="-I$JH/include -I$JH/include/linux -I$CPP/cld2_src/public -I$CPP/cld2_src/internal -I$CPP"
SRCS=$(python3 "$ROOT/tools/verify/latency/sources.py" "$CPP" | grep -v tts_engine_core | tr '\n' ' ')
# shellcheck disable=SC2086
g++ -shared -fPIC -O1 -std=c++17 -w -Wno-narrowing $INC -o "$WORK/libcld2bridge.so" $SRCS || { echo "the CLD2 bridge did not build"; exit 1; }

echo "2/3  the port (kotlinc)"
"$KOTLINC" -cp "${EV_APP_CP:-.}" -jdk-home "$JH" -include-runtime -d "$WORK/port.jar" \
    "$ROOT/tools/verify/androidstub/SuppressLint.kt" \
    "$APP/UnicodeTables.kt" "$APP/UnicodeData.kt" "$APP/MixChunker.kt" "$APP/Segmenter.kt" "$APP/DecisionSets.kt" "$APP/SegmenterRules.kt" \
    "$APP/SmartNumberKeywords.kt" "$APP/FancyFold.kt" "$APP/Families.kt" "$APP/FamiliesData.kt" \
    "$APP/Characters.kt" "$APP/CharactersData.kt" "$APP/FixedSlots.kt" "$APP/Spans.kt" \
    "$APP/HintTables.kt" "$APP/Cld2Bridge.kt" "$APP/ScriptHints.kt" "$APP/Detectors.kt" \
    "$APP/Wtf8.kt" "$APP/SpanNamer.kt" "$APP/SharedTables.kt" "$APP/SharedSentences.kt" \
    "$APP/WindowedDetector.kt" "$APP/Detection.kt" "$APP/FamilySelection.kt" "$APP/IsoCodes.kt" \
    "$APP/EngineSettings.kt" "$APP/JavaUtf8.kt" "$APP/PortDirect.kt" \
    "$HERE/shim/androidx/collection/lruCache.kt" "$HERE/shim/android/os/Build.kt" "$HERE/stub/EasyVoiceLogger.kt" \
    "$HERE/stub/EasyVoiceTtsService.kt" "$HERE/CorpusCheck.kt" > "$WORK/kotlinc.log" 2>&1 \
  || { cat "$WORK/kotlinc.log"; exit 1; }
grep -vE "^(warning:|Picked up)" "$WORK/kotlinc.log" || true

[ "${EV_COMPILE_ONLY:-0}" = 1 ] && { echo "compile only: built $WORK/port.jar"; exit 0; }

echo "3/3  replaying the recorded core through the port"
EXTRA=()
# EV_DUMP=file writes every difference in full (kind, case, recorded, port); attributing them
# needs the case and the settings, which a count cannot carry.
if [ -n "${EV_DUMP:-}" ]; then EXTRA=("-Dev.dump=$EV_DUMP"); fi
exec "$JH/bin/java" -Dfile.encoding=UTF-8 -Dev.root="$ROOT" \
    -Dev.cld2="$WORK/libcld2bridge.so" "${EXTRA[@]}" -jar "$WORK/port.jar" "$CORPUS"
