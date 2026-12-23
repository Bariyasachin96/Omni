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
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -jar "$WORK/check.jar" "$N" 2>&1 | grep -v JAVA_TOOL
