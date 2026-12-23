#!/usr/bin/env bash
# THE KOTLIN STUB, AND THE PROOF THAT IT SERVES WHAT WAS RECORDED.
#
#   tools/verify/replay/stub/run.sh
#
# RecordedCld2 is what a Kotlin port of the eleven span functions calls instead
# of CLD2. This compiles it with the corpus and replays every recorded answer
# through it, field for field, so the port can be written against a stub that is
# known to hold the real answers -- not against one that looks right.
#
# No CLD2, no detector, no native code: kotlinc and the corpus file, nothing else.
#
#   EV_COMPILE_ONLY=1   build, then stop (tools/ci/harness-compile.sh)
set -euo pipefail

HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
CORPUS=${1:-$HERE/../corpus/replay.corpus}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-replay-stub
rm -rf "$WORK"; mkdir -p "$WORK"

[ -f "$CORPUS" ] || { echo "no corpus: run tools/verify/replay/record.sh first"; exit 2; }
[ -x "$KOTLINC" ] || { echo "kotlinc not found at $KOTLINC (tools/bootstrap.sh --harness-tools)"; exit 2; }

echo "1/2  compiling the stub (kotlinc)"
"$KOTLINC" -nowarn "$HERE/RecordedCld2.kt" "$HERE/StubCheck.kt" -include-runtime -d "$WORK/stub.jar" 2>&1 \
  | grep -v -e '^warning' -e '^Picked up' || true
[ -f "$WORK/stub.jar" ] || { echo "did not compile"; exit 1; }

[ "${EV_COMPILE_ONLY:-0}" = 1 ] && { echo "compile only: built $WORK/stub.jar"; exit 0; }

echo "2/2  replaying every recorded answer through it"
exec java -jar "$WORK/stub.jar" "$CORPUS"
