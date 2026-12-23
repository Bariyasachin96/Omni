#!/usr/bin/env bash
# J-12 (2026-12-23): the engines a scan starts from are the union of the last
# result, the service's live list and the stored list - and the union is the
# point, not an accident. run.sh [ref]   EV_NEG=noorder|precedence|nostored
set -euo pipefail
REF=${1:-HEAD}
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-knownengines${EV_NEG:+-$EV_NEG}
rm -rf "$WORK"; mkdir -p "$WORK"
EF=app/src/main/java/com/sachinbaria/easyvoice/EngineFinder.kt
git -C "$ROOT" show "$REF:$EF" > "$WORK/Old.kt"
python3 "$HERE/gen.py" "$WORK/Old.kt" "$ROOT/$EF" "$HERE/Driver.kt" "$WORK/Check.kt"
"$KOTLINC" -nowarn "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v -e '^warning' -e '^Picked up' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0
java -jar "$WORK/check.jar" 2>&1 | grep -v JAVA_TOOL
