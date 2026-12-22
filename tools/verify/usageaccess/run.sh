#!/usr/bin/env bash
# USAGE ACCESS ANSWERED FROM MEMORY (owner, 2026-11-19: "Ram mein le jaane
# layak"). The REAL hasUsageAccess and its AppOps watch, lifted out of
# EasyVoiceTtsService.kt, against a fake AppOps whose access is switched on and
# off at random and whose change callback arrives later (a binder thread) --
# sometimes in the middle of a read. Checks: once a change's callback has
# arrived every answer is the truth; nothing is kept while the watch is refused;
# AppOps is asked again only after a change.
#   run.sh [histories]   EV_NEG=nogen|noclear|refused|nowatch breaks it on purpose (must FAIL)
set -euo pipefail
N=${1:-50000}
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-usageaccess${EV_NEG:+-$EV_NEG}
rm -rf "$WORK"; mkdir -p "$WORK"
python3 "$HERE/gen.py" "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt" "$HERE/Driver.kt" "$WORK/Check.kt"
"$KOTLINC" -nowarn "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v -e '^warning' -e '^Picked up' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -jar "$WORK/check.jar" "$N" 2>&1 | grep -v -e JAVA_TOOL -e '^Picked up'
