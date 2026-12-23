#!/usr/bin/env bash
# J-08/A2/A3 (owner, 2026-12-23: "check the initialisation properly, and check every
# mode carefully, so there is no problem anywhere"). Lifts the REAL attach(),
# refreshBuiltInEngine(), pickBuiltIn() and LangStore.loadMode() and drives every
# initialisation path, each of the three package-manager answers, and the
# transitions a phone puts Google's engine through.
#
#   run.sh                 every case must pass
#   EV_NEG=vendorfb        the old selection tail (maker's engine when no Google) -
#                          the "answered: none" cases must fail
#   EV_NEG=noask           attach() no longer asks again while unanswered - the
#                          "unanswerable, second start" case must fail
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-googleinit
rm -rf "$WORK"; mkdir -p "$WORK"
python3 "$HERE/gen.py" "$ROOT" "$HERE/Driver.kt" "$WORK/Check.kt"
"$KOTLINC" -nowarn "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v -e '^warning' -e '^Picked up' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0
java -cp "$WORK/check.jar" CheckKt 2>&1 | grep -v JAVA_TOOL
