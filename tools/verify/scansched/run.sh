#!/usr/bin/env bash
# One scan, in the background, its result kept in memory (owner, 2026-11-19).
# The REAL scheduling of the working tree -- EngineFinder's scanIfOwed,
# engineChanged, applyOrHold, resultApplied, applyHeld and its two lifecycle
# observers, and the service's startupScan and easyVoiceChosen -- driven over
# random histories (see Driver.kt for what is checked).
#   run.sh [histories]
#   EV_NEG=nobump|noreask|nowalkreask|nostopapply|noowedcheck|norunning|
#          nowalkcheck|applyalways|openscans|noreturn breaks it on purpose (must FAIL)
set -euo pipefail
N=${1:-200000}
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-scansched${EV_NEG:+-$EV_NEG}
rm -rf "$WORK"; mkdir -p "$WORK"
SRC=app/src/main/java/com/sachinbaria/easyvoice
python3 "$HERE/gen.py" "$ROOT/$SRC/EngineFinder.kt" "$ROOT/$SRC/EasyVoiceTtsService.kt" "$HERE/Driver.kt" "$WORK/Check.kt"
"$KOTLINC" -nowarn "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v '^warning' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# A LIFT THAT NAMES SOMETHING NOTHING PROVIDES IS A RED HERE, NOT AT RUN TIME (2026-12-30). liftcheck.py reads the
# generated file and names a call that is a function in the app's own source but neither declared nor lifted - the shape
# that broke restore, persist and audiofocus on 2026-12-30 (an app change inside a lifted function, or a deleted object a
# lift still named). A report here is a failure; an empty answer is the pass. Proved on this harness both ways: silent on
# the lift as it stands, and it names the probe when one is planted (0162's message carries both runs).
set +e
LC=$(python3 "$ROOT/tools/ci/liftcheck.py" --app "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt" --app "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/EngineFinder.kt" --declares "$HERE/Driver.kt" "$WORK/Check.kt")
lcrc=$?
set -e
if [ "$lcrc" -ne 0 ] || [ -n "$LC" ]; then echo "$LC"; echo "scansched: liftcheck - the lift names something nothing provides (see above)"; exit 1; fi

# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -jar "$WORK/check.jar" "$N" 2>&1 | grep -v JAVA_TOOL
