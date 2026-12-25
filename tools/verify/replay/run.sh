#!/usr/bin/env bash
# THE WHOLE REPLAY HARNESS, in the order the proof needs it.
#
#   tools/verify/replay/run.sh
#
#   1. record   CLD2's answers, twice, and diff the two files
#   2. replay   the eleven span functions answered from the corpus, no CLD2
#   3. stub     the same corpus through the Kotlin stub, field for field
#   4. gate     break each function on purpose; its window must fail, by name
#
# Any one of them failing stops the run: a corpus that is not reproducible makes
# the replay meaningless, and a window that cannot fail makes the gate
# meaningless.
#
# EV_COMPILE_ONLY=1 builds all three arms and stops before anything is measured
# (tools/ci/harness-compile.sh compiles every harness this way, so a lift that
# stops compiling is caught on the commit that breaks it rather than the day
# someone wants the answer).
set -euo pipefail

HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)

if [ "${EV_COMPILE_ONLY:-0}" = 1 ]; then
  EV_COMPILE_ONLY=1 bash "$HERE/record.sh"   | sed 's/^/record  /'
  EV_COMPILE_ONLY=1 bash "$HERE/check.sh"    | sed 's/^/check   /'
  EV_COMPILE_ONLY=1 bash "$HERE/stub/run.sh" | sed 's/^/stub    /'
  exit 0
fi

# A VERDICT ON BOTH PATHS (2026-12-25). This ran four stages and exited with whichever one failed, so a
# red carried a stage's own output and no figure, and the gate called the whole harness "no HARNESS
# VERDICT line" on every green. The trap is installed BEFORE the first stage so a failure there names
# itself too; the last line names the count.
STAGE=1
on_err() { echo "HARNESS VERDICT: FAIL replay stages=4 failed=stage-$STAGE"; exit 1; }
trap on_err ERR
echo "== 1/4 record"
bash "$HERE/record.sh"
echo "== 2/4 replay"; STAGE=2
bash "$HERE/check.sh"
echo "== 3/4 stub"; STAGE=3
bash "$HERE/stub/run.sh"
echo "== 4/4 gate"; STAGE=4
bash "$HERE/gate.sh"
trap - ERR
echo "HARNESS VERDICT: PASS replay stages=4 failed=0"
