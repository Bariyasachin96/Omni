#!/usr/bin/env bash
# THE GENERATION -> ORDER -> STOP CONTRACT (owner, 2026-12-30, 0161a): the REAL InAppVoices.stop, InAppPlayer's
# stopped/markStopped and EasyVoiceTtsService's orderOf, lifted by gen.py and driven by Driver.kt.
#   tools/verify/inappvoices/run.sh
#   EV_NEG=allgens    a stop ignores the generation
#   EV_NEG=nomax      a lower stop moves the line back
#   EV_NEG=noserial   the order drops the instance serial
#   EV_COMPILE_ONLY=1 tools/verify/inappvoices/run.sh   build it and stop, for the compile gate
# Each EV_NEG must FAIL by name. The breaks are mutations of the CONTRACT, never of the assertion.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-inappvoices${EV_NEG:+-$EV_NEG}
rm -rf "$WORK"; mkdir -p "$WORK"
SRC=$ROOT/app/src/main/java/com/sachinbaria/easyvoice
python3 "$HERE/gen.py" "$SRC/EasyVoiceTtsService.kt" "$SRC/InAppVoices.kt" "$SRC/InAppPlayer.kt" "$SRC/PiperVoices.kt" "$HERE/Driver.kt" "$WORK/Check.kt"
"$KOTLINC" -nowarn "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v '^warning' || true
[ -f "$WORK/check.jar" ] || { echo "inappvoices: did not compile"; exit 1; }
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0
java -jar "$WORK/check.jar"
