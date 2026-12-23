#!/usr/bin/env bash
# The per-app voice's foreground-app lookup, old against new (2026-11-11): the
# REAL functions of <ref> (default HEAD) and of the working tree, against one
# fake UsageStatsManager whose events reach its store up to seconds late.
#   run.sh [ref] [histories]        EV_NEG=noslack|nokeep breaks the new code
#
# REF must still carry the 800 ms cache (e.g. 6186ccd5, the commit before J-24):
# the old arm IS that code, and the comparison is against it. The new arm is always
# the working tree. Since J-24 the pass condition is correctness - the new answer
# must be the best the store allows at that moment - and the cost lines printed
# beside it are the trade, not a failure.
set -euo pipefail
# THE OLD ARM MUST BE CODE THAT STILL HAS THE 800 ms CACHE (2026-12-23). The harness
# compares the cached answer against the whole read, so with the rework in the tree a
# default of HEAD made the old arm the new code and the driver's own reference to
# fgPkgCache stopped compiling - which is how the compile gate found this: a harness
# whose default cannot build is a harness that has gone dark. 7c211735 is the last
# commit before the rework removed the cache; it is pinned rather than named HEAD so
# the harness keeps meaning the same thing as the tree moves on.
REF=${1:-7c211735}
N=${2:-20000}
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-fgquery${EV_NEG:+-$EV_NEG}
rm -rf "$WORK"; mkdir -p "$WORK"
SVC=app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt
git -C "$ROOT" show "$REF:$SVC" > "$WORK/Old.kt"
# AND SAY SO PLAINLY WHEN THE OLD ARM IS THE WRONG CODE, rather than failing as a
# compile error: the message below is what a reader needs.
if ! grep -q 'fgPkgCache' "$WORK/Old.kt"; then
  echo "the ref $REF has no fgPkgCache, so it is not the code this harness compares against;" >&2
  echo "pass a commit from before the J-24 rework (default 7c211735)" >&2
  exit 2
fi
python3 "$HERE/gen.py" "$WORK/Old.kt" "$ROOT/$SVC" "$HERE/Driver.kt" "$WORK/Check.kt"
"$KOTLINC" -nowarn "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v -e '^warning' -e '^Picked up' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -jar "$WORK/check.jar" "$N" 2>&1 | grep -v JAVA_TOOL
