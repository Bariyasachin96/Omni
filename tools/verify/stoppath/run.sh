#!/usr/bin/env bash
# THE SERVICE'S STOP PATH (owner, 2026-12-30, 0162): the REAL EasyVoiceTtsService.onStop and orderOf, lifted by gen.py
# and driven by Driver.kt against a stubbed world.
#   tools/verify/stoppath/run.sh
#   EV_NEG=fresh     the generation is re-read after the lock instead of using the captured one
#   EV_NEG=every     the Piper-ahead stop fires whether or not a chunk is queued ahead
#   EV_NEG=noinapp   an in-app speaker's own engine is never stopped
#   EV_COMPILE_ONLY=1 tools/verify/stoppath/run.sh   build it and stop, for the compile gate
# Each EV_NEG must FAIL by name. The breaks are mutations of the SERVICE, never of the assertion.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-stoppath${EV_NEG:+-$EV_NEG}
rm -rf "$WORK"; mkdir -p "$WORK"
SRC=app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt
python3 "$HERE/gen.py" "$ROOT/$SRC" "$HERE/Driver.kt" "$WORK/Check.kt"
"$KOTLINC" -nowarn "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v '^warning' || true
[ -f "$WORK/check.jar" ] || { echo "stoppath: did not compile"; exit 1; }
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0
java -jar "$WORK/check.jar"
