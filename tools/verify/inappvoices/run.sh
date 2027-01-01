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
python3 "$HERE/gen.py" "$SRC/EasyVoiceTtsService.kt" "$SRC/InAppVoices.kt" "$SRC/InAppPlayer.kt" "$SRC/PiperVoices.kt" "$SRC/PhononVoices.kt" "$HERE/Driver.kt" "$WORK/Check.kt"
"$KOTLINC" -nowarn "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v '^warning' || true
[ -f "$WORK/check.jar" ] || { echo "inappvoices: did not compile"; exit 1; }
# A LIFT THAT NAMES SOMETHING NOTHING PROVIDES IS A RED HERE, NOT AT RUN TIME (2026-12-30). liftcheck.py reads the
# generated file and names a call that is a function in the app's own source but neither declared nor lifted - the shape
# that broke restore and persist on 2026-12-30 (an app change inside a lifted function, with nothing lifting what it
# calls). A report here is a failure; an empty answer is the pass. Proved on this harness both ways: silent on the lift as
# it stands, and it names the probe when one is planted (0161's message carries both runs).
set +e
LC=$(python3 "$ROOT/tools/ci/liftcheck.py" --app "$SRC/EasyVoiceTtsService.kt" --app "$SRC/InAppVoices.kt" --app "$SRC/InAppPlayer.kt" --app "$SRC/PiperVoices.kt" --app "$SRC/PhononVoices.kt" "$HERE/Driver.kt" "$WORK/Check.kt")
lcrc=$?
set -e
if [ "$lcrc" -ne 0 ] || [ -n "$LC" ]; then echo "$LC"; echo "inappvoices: liftcheck - the lift names something nothing provides (see above)"; exit 1; fi
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0
java -jar "$WORK/check.jar"
