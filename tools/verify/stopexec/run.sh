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
[ "$fails" = 0 ] || { echo "FAILED: fails=$fails"; exit 1; }
[ "$rc" = 0 ] || { echo "the run exited $rc"; exit 1; }
echo "ALL PASS"
