#!/usr/bin/env bash
# THE CALLBACK ID: the four copies and the one function agree. See CallbackId.java.
# JDK only. Refuses to run if the harness's copy of the function has drifted from the tree.
#
#   run.sh            ALL PASS
#   EV_NEG=escaped    the escaped-dollar form must FAIL
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
SRC="$ROOT/app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt"
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-callbackid${EV_NEG:+-$EV_NEG}
rm -rf "$WORK"; mkdir -p "$WORK"

# THE TREE'S FUNCTION, exactly as written: the body line of callbackId.
line=$(grep -A1 'private fun callbackId(' "$SRC" | tail -1 | sed 's/^[[:space:]]*//')
want='${utteranceId}_${generation}_${chunk}" + (if (retry > 0) "_r$retry" else "")'
case "$line" in
  *"$want"*) : ;;
  *) echo "the tree's callbackId has changed: $line"; exit 1 ;;
esac
# and no hand-built copy may be left behind
if grep -q 'myGeneration}_${chunkCounter}' "$SRC"; then
  echo "a hand-built callback id is still in the file"; exit 1
fi
echo "tree: one function, no hand-built copies left"

javac -d "$WORK" "$HERE/CallbackId.java"
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh). WITHOUT THIS THE COMPILE GATE RUNS THE
# HARNESS (2026-12-25, run 51660104995: "no EV_COMPILE_ONLY guard, so the gate would RUN it"). Every run.sh stops here.
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0
set +e
java -cp "$WORK" CallbackId "${EV_NEG:-}" | tee "$WORK/out.txt"
rc=${PIPESTATUS[0]}
set -e
res=$(grep '^RESULT' "$WORK/out.txt" || true)
[ -n "$res" ] || { echo "the run printed no RESULT"; exit 1; }
fails=$(printf '%s\n' "$res" | sed -n 's/.*fails=\([0-9]*\).*/\1/p')
if [ -n "${EV_NEG:-}" ]; then
  if [ "$fails" = 0 ]; then echo "EV_NEG=$EV_NEG PASSED -- the harness does not see this"; exit 1; fi
  echo "EV_NEG=$EV_NEG breaks it as it should: fails=$fails"
  exit 0
fi
if [ "$fails" != 0 ]; then
  echo "FAILED: fails=$fails"
  echo "HARNESS VERDICT: FAIL callbackid fails=$fails"
  exit 1
fi
[ "$rc" = 0 ] || { echo "the run exited $rc"; exit 1; }
echo "ALL PASS"
# A VERDICT LINE, SO A RED CAN BE QUOTED AND BASELINED (2026-12-25): tools/ci/harness-run.sh quotes this line and
# nothing else, and a harness that says only "ALL PASS" leaves a red with no number in it.
echo "HARNESS VERDICT: PASS callbackid fails=0"
