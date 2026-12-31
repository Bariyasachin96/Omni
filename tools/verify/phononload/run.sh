#!/usr/bin/env bash
# PHONON'S LIBRARY LOAD (2026-12-31): PhononTTS.library() catches a load that throws, remembers the failure and answers
# null, so a phone without the library gets "Phonon is not available" instead of a dead process. gen.py lifts the real
# code; Driver.kt supplies the loader.
#   tools/verify/phononload/run.sh
#   EV_NEG=nocatch|nocache|noanswer breaks the lifted copy (must FAIL by name)
#   EV_COMPILE_ONLY=1 tools/verify/phononload/run.sh   build it and stop, for the compile gate
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-phononload${EV_NEG:+-$EV_NEG}
rm -rf "$WORK"; mkdir -p "$WORK"
SRC=app/src/main/java/com/sachinbaria/easyvoice/PhononTTS.kt
python3 "$HERE/gen.py" "$ROOT/$SRC" "$HERE/Driver.kt" "$WORK/Check.kt"
"$KOTLINC" -nowarn "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v -e '^warning' -e '^Picked up' || true
[ -f "$WORK/check.jar" ] || { echo "phononload: did not compile"; exit 1; }
# A LIFT THAT NAMES SOMETHING NOTHING PROVIDES IS A RED HERE: liftcheck.py names a call that is a function in the app's
# own source but neither declared nor lifted. A report here is a failure; an empty answer is the pass.
set +e
LC=$(python3 "$ROOT/tools/ci/liftcheck.py" --app "$ROOT/$SRC" --declares "$HERE/Driver.kt" "$WORK/Check.kt")
lcrc=$?
set -e
if [ "$lcrc" -ne 0 ] || [ -n "$LC" ]; then echo "$LC"; echo "phononload: liftcheck - the lift names something nothing provides (see above)"; exit 1; fi
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0
java -jar "$WORK/check.jar"
