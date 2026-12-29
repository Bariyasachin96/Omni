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
SVC=app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt
git -C "$ROOT" show "$REF:$SVC" > "$WORK/Old.kt"
python3 "$HERE/gen.py" "$WORK/Old.kt" "$ROOT/$SVC" "$HERE/Driver.kt" "$WORK/Check.kt"
"$KOTLINC" -nowarn "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v '^warning' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -jar "$WORK/check.jar" "$N" 2>&1 | grep -v JAVA_TOOL
