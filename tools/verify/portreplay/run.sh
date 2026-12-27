#!/usr/bin/env bash
# THE PORT'S REPLAY WINDOW: the Kotlin span walk against the recorded corpus.
#
#   tools/verify/portreplay/run.sh                       every case, sentenceEndBetween
#   tools/verify/portreplay/run.sh <corpus>              a corpus somewhere else
#   EV_SPANS=path/to/Spans.kt tools/verify/portreplay/run.sh
#                                                        compile a deliberately broken
#                                                        copy instead of the app's own
#   EV_COMPILE_ONLY=1 tools/verify/portreplay/run.sh     build, then stop
#
# WHAT THIS PROVES. tools/verify/replay recorded what CLD2 and the native span
# walk answered for 1,752 cases. Its own check.sh replays those answers through
# the NATIVE functions, which proves the corpus and the stub but says nothing
# about a port. This compiles the port's own MixChunker, Spans and UnicodeData
# out of app/src and asks the port's sentenceEndBetween the same question the
# core was asked, on the same chunks, in the same order, then compares the
# recorded line. A difference is named with its case and both values.
#
# IT NEEDS kotlinc AND THE CORPUS, NOTHING ELSE. No CLD2, no g++, no detector:
# this is the arm that can run where the native replay cannot.
set -euo pipefail

HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
APP="$ROOT/app/src/main/java/com/sachinbaria/easyvoice"
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
CORPUS=${1:-$ROOT/tools/verify/replay/corpus/replay.corpus}
SPANS=${EV_SPANS:-$APP/Spans.kt}
FIXED=${EV_FIXED:-$APP/FixedSlots.kt}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-portreplay
rm -rf "$WORK"; mkdir -p "$WORK"

[ -f "$CORPUS" ] || { echo "no corpus at $CORPUS (tools/verify/replay/corpus/replay.corpus)"; exit 2; }
[ -x "$KOTLINC" ] || { echo "kotlinc not found at $KOTLINC (tools/bootstrap.sh --harness-tools)"; exit 2; }
[ -f "$SPANS" ] || { echo "no Spans.kt at $SPANS"; exit 2; }

# KOTLINC WILL NOT RUN ON A JDK OLDER THAN 17 (it exits with an error rather
# than compiling), and this box ships an 11 by default, so the JDK is resolved
# here instead of being assumed: JAVA_HOME when it is new enough, otherwise the
# first 17+ on the machine, and the same JDK runs the jar afterwards.
jdk_ok() { [ -n "${1:-}" ] && [ -x "$1/bin/java" ] && "$1/bin/java" -version 2>&1 | grep -qE 'version "(1[7-9]|[2-9][0-9])'; }
JH=${JAVA_HOME:-}
if ! jdk_ok "$JH"; then
  JH=""
  for c in /workspace/jdk /workspace/jdk* "$ROOT/tools/.cache/jdk" /usr/lib/jvm/*; do jdk_ok "$c" && { JH=$c; break; }; done
fi
[ -n "$JH" ] || { echo "no JDK 17 or newer found: kotlinc refuses to run on an older one"; exit 2; }
export JAVA_HOME="$JH"

echo "1/2  compiling the port's window (kotlinc)"
# THE COMPILE'S OWN STATUS DECIDES. A harness that pipes kotlinc through
# "| grep -v warning || true" reports a build it never made, which is the class
# of green tools/ci/harness-compile.sh exists to stop.
# -Werror, NOT -nowarn. -nowarn hid exactly the warning that broke the app build
# (51720967115): ULongArray is still experimental, kotlinc only warns about it,
# and the app's own -Werror made it fatal. A harness that silences warnings
# cannot report the tree it compiled.
"$KOTLINC" -cp "${EV_APP_CP:-.}" -Werror -include-runtime -d "$WORK/port.jar" \
    "$ROOT/tools/verify/androidstub/SuppressLint.kt" \
    "$APP/UnicodeData.kt" \
    "$SPANS" \
    "$APP/MixChunker.kt" \
    "$APP/Segmenter.kt" "$APP/DecisionSets.kt" \
    "$APP/SegmenterRules.kt" \
    "$APP/SmartNumberKeywords.kt" \
    "$APP/FancyFold.kt" \
    "$APP/Families.kt" \
    "$APP/FamiliesData.kt" \
    "$APP/Characters.kt" \
    "$FIXED" \
    "$APP/HintTables.kt" \
    "$APP/Cld2Bridge.kt" \
    "$APP/ScriptHints.kt" \
    "$APP/Detectors.kt" \
    "$APP/Wtf8.kt" \
    "$APP/SpanNamer.kt" \
    "$APP/SharedTables.kt" \
    "$APP/SharedSentences.kt" \
    "$APP/WindowedDetector.kt" \
    "$APP/Detection.kt" \
    "$APP/FamilySelection.kt" \
    "$ROOT/tools/verify/replay/stub/RecordedCld2.kt" \
    "$APP/CharactersData.kt" \
    "$HERE/PortCheck.kt" > "$WORK/kotlinc.log" 2>&1 || { cat "$WORK/kotlinc.log"; exit 1; }
grep -vE "^(warning:|Picked up)" "$WORK/kotlinc.log" || true

# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && { echo "compile only: built $WORK/port.jar"; exit 0; }

echo "2/2  replaying the recorded answers through the port"
exec "$JH/bin/java" -Dfile.encoding=UTF-8 -Dev.root="$ROOT" -jar "$WORK/port.jar" "$CORPUS"
