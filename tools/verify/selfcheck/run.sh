#!/usr/bin/env bash
# THE SELF-CHECK'S WINDOW AND ITS PINNED VALUES (2026-12-25).
#
#   tools/verify/selfcheck/run.sh
#
# Two halves, both needed:
#   1. THE ENGINE: DetectorChecks run against the recorded detector, so PASS,
#      FAIL and COULD NOT RUN are all reached and the aggregate never counts a
#      check that did not run as a pass.
#   2. THE CONSTANTS: the pinned values in DetectorChecks.kt re-derived from the
#      records they came from -- the replay corpus and the familyselect reference
#      -- so a constant cannot drift while the page keeps saying PASS.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
APP="$ROOT/app/src/main/java/com/sachinbaria/easyvoice"
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-selfcheck
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}

mkdir -p "$WORK"
echo "1/2  the pinned values, re-derived"
python3 "$HERE/pins.py" "$ROOT" || exit 1

echo "2/2  the engine (kotlinc)"
# Detection.kt IS REQUIRED BY WindowedDetector SINCE THE WINDOWED DRIVER LANDED (2026-12-25): detectWindowed asks
# Detection.firstValidCodePoint for the window's first letter. portreplay's list grew the same file in the patch
# that added the driver; this one compiles the same WindowedDetector.kt and did not, so it stopped at
# "unresolved reference 'Detection'". NOTHING MAY BE COMMENTED INSIDE THE LIST BELOW: a '#' line inside a
# backslash-continued command ENDS the command, which is how the first attempt at this fix silently dropped every
# file after it and reported CharactersData as unresolved instead.
. "$ROOT/tools/verify/libjar.sh"; ICU=$(lib_icu)
"$KOTLINC" -Werror -jdk-home "${JH:-$JAVA_HOME}" -classpath "${EV_APP_CP:-}$ICU" -include-runtime -d "$WORK/selfcheck.jar" \
    "$ROOT/tools/verify/androidstub/SuppressLint.kt" \
    "$ROOT/tools/verify/androidstub/android/icu/lang/UScript.kt" \
    "$APP/UnicodeData.kt" "$APP/Spans.kt" "$APP/MixChunker.kt" "$APP/Segmenter.kt" "$APP/DecisionSets.kt" \
    "$APP/SegmenterRules.kt" "$APP/SmartNumberKeywords.kt" "$APP/FancyFold.kt" \
    "$APP/Families.kt" "$APP/FamiliesData.kt" "$APP/Characters.kt" "$APP/FixedSlots.kt" \
    "$APP/HintTables.kt" "$APP/Cld2Bridge.kt" "$APP/ScriptHints.kt" "$APP/Detectors.kt" \
    "$APP/Wtf8.kt" "$APP/SpanNamer.kt" "$APP/SharedTables.kt" "$APP/SharedSentences.kt" \
    "$APP/Detection.kt" "$APP/WindowedDetector.kt" "$APP/FamilySelection.kt" "$APP/DetectorChecks.kt" \
    "$ROOT/tools/verify/replay/stub/RecordedCld2.kt" "$APP/CharactersData.kt" \
    "$HERE/Check.kt" > "$WORK/kotlinc.log" 2>&1 || { cat "$WORK/kotlinc.log"; exit 1; }
grep -vE "^(warning:|Picked up)" "$WORK/kotlinc.log" || true
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && { echo "compile only: built $WORK/selfcheck.jar"; exit 0; }
"$JAVA_HOME/bin/java" -cp "$WORK/selfcheck.jar" replay.CheckKt "$ROOT/tools/verify/replay/corpus/replay.corpus"
