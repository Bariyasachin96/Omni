#!/usr/bin/env bash
# The speak loop, old against new (owner, 2026-10-01): the REAL speaking code
# of two versions of EasyVoiceTtsService.kt -- by default the last commit and
# the working tree -- lifted by gen.py and driven by Driver.kt against
# AOSP-shaped engines on one virtual clock.
#   run.sh [old-ref] [scenarios]        EV_NEG=<name> breaks the new code on purpose
#   EV_APP_PITCH=120 tools/verify/speakpipe/run.sh
#        the OTHER SIDE of the in-app callback clause (2026-12-29): at the app's own pitch (100) a chunk the in-app
#        voice speaks goes out on the client's callback and the run asserts it saw one; at a tuned pitch it must not,
#        and the same run asserts that it did not. Both are things a person hears, and a clause tested only in the
#        direction that makes a path reachable is half a check. This arm is not on the push list: it is the same
#        harness asked a different question, and it takes as long as the sweep does.
set -euo pipefail
# PINNED (2026-12-24). This was HEAD, which is what the compile gate's own header warns about: the day the app
# moved past the commit this harness means, the old arm stops containing the code it lifts. 8af0f763 is the last
# commit before the keep-alive was deleted, so its onEngineProcessGone is the one the old arm is about; the new arm
# is the working tree, whose handler is now fed by the client's own answers instead of a ServiceConnection.
REF=${1:-8af0f763}
# THE SCENARIO COUNT IS PART OF THE MEASUREMENT, NOT A KNOB (2026-12-26). The SAME tree gives heldNew=0 at
# 20,000 scenarios and heldNew=4064 at 200,000: the race this harness exists for is rare enough that a short run
# can miss it completely, and a short run's green says "not seen in a fifth of the space", not "clean". Any figure
# read from this harness means the count it was read at, so quote the count with the figure - and never lower the
# default to make a run finish sooner. The default is the number every recorded baseline in
# tools/ci/harness-baselines.tsv was measured at.
N=${2:-200000}
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-speakpipe${EV_NEG:+-$EV_NEG}
rm -rf "$WORK"; mkdir -p "$WORK"
# EV_NEG=heldwait (2026-12-31): the heldNew row says "held-utterance cases where the new arm holds something the old
# did not", and the counter used to read every late start. The predicate is narrowed to a delay a stop landed inside, and
# this negative puts the old counting back so the narrowed version can be shown to fail: a narrowed predicate that cannot
# go red is the same trap as a figure nobody can read.
# THE LIST OF NEGATIVES LIVES IN ONE PLACE: gen.py. A case here as well accepted heldwait and then gen.py rejected it as
# unknown, so the negative the gate had just been told to run died in 0s with "unknown EV_NEG heldwait" - caught by the
# first CI run of it, not by any reading of this file. Two lists that must agree is the fault; there is one list now.
SVC=app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt
git -C "$ROOT" show "$REF:$SVC" > "$WORK/Old.kt"
python3 "$HERE/gen.py" "$WORK/Old.kt" "$ROOT/$SVC" "$HERE/Driver.kt" "$WORK/Check.kt"
"$KOTLINC" -nowarn "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v '^warning' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# A LIFT THAT NAMES SOMETHING NOTHING PROVIDES IS A RED HERE, NOT AT RUN TIME (2026-12-30). liftcheck.py reads the
# generated file and names a call that is a function in the app's own source but neither declared nor lifted - the shape
# that broke restore and persist on 2026-12-30 (an app change inside a lifted function, with nothing lifting what it
# calls). A report here is a failure; an empty answer is the pass. Proved on this harness both ways: silent on the lift as
# it stands, and it names the probe when one is planted (0161's message carries both runs).
set +e
LC=$(python3 "$ROOT/tools/ci/liftcheck.py" --app "$ROOT/$SVC" "$HERE/Driver.kt" "$WORK/Check.kt")
lcrc=$?
set -e
if [ "$lcrc" -ne 0 ] || [ -n "$LC" ]; then echo "$LC"; echo "speakpipe: liftcheck - the lift names something nothing provides (see above)"; exit 1; fi
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

out=$(java -jar "$WORK/check.jar" "$N" 2>&1 | grep -v JAVA_TOOL || true)
# A NEGATIVE REPORTS THE NEGATIVE'S OWN QUESTION, IN THE GATE'S OWN VOCABULARY (2026-12-31). This used to exit 0 when
# the break was caught, which is the opposite of every other negative in the tree: harness-run.sh reads a non-zero exit
# plus a "HARNESS VERDICT: FAIL" line as "the break applied and the harness caught it", and a zero exit as "the negative
# passed, so it proves nothing". It also has to be the ONLY verdict line in the output, because the driver's own verdict
# is always FAIL - leaving it in would make a caught break and a dead instrument read the same to the gate.
if [ -n "${EV_NEG:-}" ]; then
  printf '%s\n' "$out" | grep -v '^HARNESS VERDICT:'
  h=$(printf '%s\n' "$out" | sed -n 's/.* heldNew=\([0-9][0-9]*\).*/\1/p' | head -1)
  if [ "${h:-0}" -gt 0 ]; then
    echo "HARNESS VERDICT: FAIL speakpipe-heldwait heldNew=$h: the old counting was put back and the figure moved, so the narrowed predicate still fails, which is what this run proves"
    exit 1
  fi
  echo "HARNESS VERDICT: PASS speakpipe-heldwait heldNew=0: the old counting was put back and the figure did not move, so the narrowed predicate cannot fail and this negative proves nothing"
  exit 1
fi
printf '%s\n' "$out"
