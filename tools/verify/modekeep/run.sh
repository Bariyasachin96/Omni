#!/usr/bin/env bash
# J-51 (owner, 2026-12-23): a question the app could not answer must not move a
# user off the reading mode he chose, and must not write that change to the file.
#
# Lifts the REAL LangStore.loadMode and drives it through what the three answers
# can be -- the query not answerable, answered with an engine, answered with none
# -- and asserts the mode that comes out. modeInt is what putMode/persistAll write
# back, so the mode that comes out IS what the file keeps.
#
#   run.sh                 every case must pass
#   EV_NEG=old run.sh      must FAIL: the old condition, with no question about
#                          whether the query was ever answered
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-modekeep
rm -rf "$WORK"; mkdir -p "$WORK"
python3 "$HERE/gen.py" "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/LangStore.kt" "$HERE/Driver.kt" "$WORK/Check.kt"
"$KOTLINC" -nowarn "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v -e '^warning' -e '^Picked up' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0
java -cp "$WORK/check.jar" CheckKt 2>&1 | grep -v JAVA_TOOL
