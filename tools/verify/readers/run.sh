#!/usr/bin/env bash
# The processDirect answer readers of a ref (default 1abbd7e~1, the last tree
# with the old list readers -- once 1abbd7e landed, HEAD had no recordsOf to
# compare against and the default stopped running) against the working
# tree's, over the real core's answers (oldnew's probe output) plus edge cases;
# also prints the time and allocation of each per answer. EV_NEG=latin breaks
# the new reader's latin flag (must FAIL).
set -euo pipefail
REF=${1:-1abbd7e~1}
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-readers
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
# ITS OWN ANSWERS, IN ITS OWN DIRECTORY (2026-12-24, run 51610413773). This used to read
# /tmp/ev-verify-oldnew/new.txt -- the work directory of the harness next door -- and build it by running oldnew
# when it was not there. The compile gate builds harnesses in parallel, so readers' oldnew and the gate's oldnew
# met in one directory and one of them deleted an object the other was linking. A harness owns its work
# directory and nothing else's: readers runs oldnew under ITS OWN EV_WORK, so the two can never meet.
OWN=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-readers
# oldnew appends "ev-verify-oldnew" to whatever EV_WORK it is given, so this names the answers by the directory
# readers owns, not by the harness next door (tools/check/harness-workdirs.sh checks that by name).
ANS=$OWN/core-answers/new.txt
[ -f "$ANS" ] || EV_OLDNEW_WORK="$OWN/core-answers" bash "$ROOT/tools/verify/oldnew/run.sh" >/dev/null 2>&1 || true
# NOT A FAILURE OF THE READER, AND NAMED AS WHAT IT IS (2026-12-25). This said "no core answers at <path>", which reads as a
# fault in the harness's own subject; what it means is that oldnew's answers could not be built here, so nothing was read.
[ -f "$ANS" ] || { echo "CANNOT SEE: no core answers at $ANS - oldnew's build did not produce them, so no reading was compared"; exit 2; }
mkdir -p "$WORK"
git -C "$ROOT" show "$REF:app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt" > "$WORK/old.kt"
python3 "$HERE/gen.py" "$WORK/old.kt" "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt" "$WORK/Check.kt" "$HERE/Driver.kt"
rm -f "$WORK/check.jar"
"$KOTLINC" -nowarn "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v '^warning' || true
[ -f "$WORK/check.jar" ] || { echo "Check.kt did not compile"; exit 1; }
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -cp "$WORK/check.jar" CheckKt "$ANS"
