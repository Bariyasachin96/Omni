#!/usr/bin/env bash
# The engine pool under real threads: the REAL declaration and the REAL lookups
# are lifted from EasyVoiceTtsService.kt, and a writer grows the pool and
# rebuilds it the way the service does while four readers ask about an engine
# that is in it. Checks: no reader is ever told an engine that is present is
# absent, and no reader sees a null or a throw out of the pool.
#   run.sh [rounds]      -> PASS expected (200000 by default)
#   EV_NEG=arraylist     -> puts the old ArrayList declaration back; must FAIL
set -euo pipefail
N=${1:-200000}
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-enginepool${EV_NEG:+-$EV_NEG}
rm -rf "$WORK"; mkdir -p "$WORK"
python3 "$HERE/gen.py" "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt" "$HERE/Driver.kt" "$WORK/Check.kt"
"$KOTLINC" -nowarn "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v -e '^warning' -e '^Picked up' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0
java -jar "$WORK/check.jar" "$N" 2>&1 | grep -v JAVA_TOOL
