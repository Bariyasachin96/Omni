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
#   EV_NEG=order tools/verify/route/run.sh    a mixed sentence's runs are emitted in the reverse order
#
# DISABLE HAD NEVER FAILED (2026-12-30, 0159). The break above was in this header from the day it was written and the
# harness passed with it: engineFor never answered "Disable", so the branch it mutates was unreachable. The sweep now
# carries the third answer as an input, the disabled count is in the verdict, and the control fails as it must - with
# an input the sweep would otherwise never take, which is the case a control exists for.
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
UNI=app/src/main/java/com/sachinbaria/easyvoice/UnicodeTables.kt
python3 "$HERE/gen.py" "$ROOT/$SVC" "$ROOT/$UNI" "$HERE/Driver.kt" "$WORK/Check.kt"
"$KOTLINC" -nowarn "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v '^warning' || true
[ -f "$WORK/check.jar" ] || { echo "route: did not compile"; exit 1; }
# A LIFT THAT NAMES SOMETHING NOTHING PROVIDES IS A RED HERE, NOT AT RUN TIME (2026-12-30). liftcheck.py reads the
# generated file and names a call that is a function in the app's own source but neither declared nor lifted - the shape
# that broke restore, persist and audiofocus on 2026-12-30. A report here is a failure; an empty answer is the pass.
# Proved on this harness both ways: silent on the lift as it stands, and it names the probe when one is planted.
set +e
LC=$(python3 "$ROOT/tools/ci/liftcheck.py" --app "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt" --app "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/UnicodeTables.kt" --declares "$HERE/Driver.kt" "$WORK/Check.kt")
lcrc=$?
set -e
if [ "$lcrc" -ne 0 ] || [ -n "$LC" ]; then echo "$LC"; echo "route: liftcheck - the lift names something nothing provides (see above)"; exit 1; fi

[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0
java -jar "$WORK/check.jar"
