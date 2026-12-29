#!/usr/bin/env bash
# WHERE A RUN IS SPOKEN, ASSERTED AGAINST THE RULE THE MODES MEAN (2026-12-29).
#
# The app routes: it detects a run's language and decides which language that run is spoken in. Nothing else in
# tools/verify says where a run SHOULD go - scriptroute measures the sound, familyselect compares a table, approute
# compares the predicate with itself. This harness lifts the app's own languageForDetectedRun and asserts its answer
# against the rule the modes mean, over every combination of mode, enabled set, app in front, script fallback,
# detected language and script.
#
#   tools/verify/route/run.sh              every case
#   EV_NEG=hindi tools/verify/route/run.sh    a run the setup has an engine for goes to the English fallback
#   EV_NEG=noapp tools/verify/route/run.sh    the app in front's own voice is ignored
#   EV_NEG=disable tools/verify/route/run.sh  "Disable" stops meaning anything
#   EV_COMPILE_ONLY=1 tools/verify/route/run.sh   build the harness and stop, for the compile gate
#
# Each EV_NEG must FAIL by name, and each one is a mutation of the ROUTING DECISION, not of the assertion: a table
# that agrees with whatever the app answers would pass forever and prove nothing.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-route${EV_NEG:+-$EV_NEG}
rm -rf "$WORK"; mkdir -p "$WORK"
SVC=app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt
python3 "$HERE/gen.py" "$ROOT/$SVC" "$HERE/Driver.kt" "$WORK/Check.kt"
"$KOTLINC" -nowarn "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v '^warning' || true
[ -f "$WORK/check.jar" ] || { echo "route: did not compile"; exit 1; }
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0
java -jar "$WORK/check.jar"
