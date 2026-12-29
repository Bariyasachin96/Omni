#!/usr/bin/env bash
# THE MOBILE-DATA GATE (owner, 2026-12-30, 0160): the REAL PiperVoices.kt's download()/downloadAnyway()/
# dismissMetered() and the marker they keep, lifted by gen.py and driven by Driver.kt.
#   tools/verify/downloadgate/run.sh
#   EV_NEG=noask      the question is never asked
#   EV_NEG=yesforgot  a yes is not remembered
#   EV_NEG=boundary   the 5 MB line moves by one byte
#   EV_COMPILE_ONLY=1 tools/verify/downloadgate/run.sh   build it and stop, for the compile gate
# Each EV_NEG must FAIL by name. The breaks are mutations of the GATE, never of the assertion.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-downloadgate${EV_NEG:+-$EV_NEG}
rm -rf "$WORK"; mkdir -p "$WORK"
SRC=app/src/main/java/com/sachinbaria/easyvoice/PiperVoices.kt
python3 "$HERE/gen.py" "$ROOT/$SRC" "$HERE/Driver.kt" "$WORK/Check.kt"
"$KOTLINC" -nowarn "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v '^warning' || true
[ -f "$WORK/check.jar" ] || { echo "downloadgate: did not compile"; exit 1; }
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0
java -jar "$WORK/check.jar"
