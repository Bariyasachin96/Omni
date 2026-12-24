#!/usr/bin/env bash
# THE STOP THREAD: one thread, in order, and a thread made before the first stop.
# See StopExec.java. JDK only -- this harness needs nothing from the app.
#
#   run.sh            tree shape: ALL PASS
#   EV_NEG=<name>     must FAIL: two | noprestart
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-stopexec${EV_NEG:+-$EV_NEG}
rm -rf "$WORK"; mkdir -p "$WORK"
javac -d "$WORK" "$HERE/StopExec.java"
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh). WITHOUT THIS THE COMPILE GATE RUNS THE
# HARNESS (2026-12-25, run 51660104995: "no EV_COMPILE_ONLY guard, so the gate would RUN it"). Every run.sh stops here.
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0
set +e
java -cp "$WORK" StopExec "${EV_NEG:-}" | tee "$WORK/out.txt"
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
  echo "HARNESS VERDICT: FAIL stopexec fails=$fails"
  exit 1
fi
[ "$rc" = 0 ] || { echo "the run exited $rc"; exit 1; }
echo "ALL PASS"
# A VERDICT LINE, SO A RED CAN BE QUOTED AND BASELINED (2026-12-25): tools/ci/harness-run.sh quotes this line and
# nothing else, and a harness that says only "ALL PASS" leaves a red with no number in it.
echo "HARNESS VERDICT: PASS stopexec fails=0"
