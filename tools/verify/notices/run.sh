#!/usr/bin/env bash
# THE DOWNLOAD NOTICE (owner, 2026-12-30, 0164): the REAL PiperVoices.syncNotices and showNotice, lifted by gen.py and
# driven by Driver.kt against a recorder for the notification itself.
#   tools/verify/notices/run.sh
#   EV_NEG=stuck       a download that ends leaves its notice behind
#   EV_NEG=always      the ticker runs with nothing in flight
#   EV_NEG=nopreparing a preparing download shows 0% instead of saying it is preparing
#   EV_COMPILE_ONLY=1 tools/verify/notices/run.sh   build it and stop, for the compile gate
# Each EV_NEG must FAIL by name. The breaks are mutations of the notice logic, never of the assertion.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-notices${EV_NEG:+-$EV_NEG}
rm -rf "$WORK"; mkdir -p "$WORK"
SRC=app/src/main/java/com/sachinbaria/easyvoice/PiperVoices.kt
python3 "$HERE/gen.py" "$ROOT/$SRC" "$HERE/Driver.kt" "$WORK/Check.kt"
"$KOTLINC" -nowarn "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v '^warning' || true
[ -f "$WORK/check.jar" ] || { echo "notices: did not compile"; exit 1; }
# A LIFT THAT NAMES SOMETHING NOTHING PROVIDES IS A RED HERE, NOT AT RUN TIME (2026-12-30). liftcheck.py reads the
# generated file and names a call that is a function in the app's own source but neither declared nor lifted - the shape
# that broke restore and persist on 2026-12-30 (an app change inside a lifted function, with nothing lifting what it
# calls). A report here is a failure; an empty answer is the pass. Proved on this harness both ways: silent on the lift as
# it stands, and it names the probe when one is planted (0161's message carries both runs).
set +e
LC=$(python3 "$ROOT/tools/ci/liftcheck.py" --app "$ROOT/$SRC" "$HERE/Driver.kt" "$WORK/Check.kt")
lcrc=$?
set -e
if [ "$lcrc" -ne 0 ] || [ -n "$LC" ]; then echo "$LC"; echo "notices: liftcheck - the lift names something nothing provides (see above)"; exit 1; fi
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0
java -jar "$WORK/check.jar"
