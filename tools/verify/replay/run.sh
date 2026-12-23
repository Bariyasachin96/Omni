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

echo "== 1/4 record"
bash "$HERE/record.sh"
echo "== 2/4 replay"
bash "$HERE/check.sh"
echo "== 3/4 stub"
bash "$HERE/stub/run.sh"
echo "== 4/4 gate"
bash "$HERE/gate.sh"
