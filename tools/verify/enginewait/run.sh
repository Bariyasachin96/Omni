#!/usr/bin/env bash
# J-22 (owner, 2026-09-23: "Google baar-baar skip ho jata hai"): an engine that
# answers onInit SUCCESS before its voice list is loaded is asked again on the
# client it already answered on, instead of being re-bound into the same race and
# then dropped from the scan. retryOrFail and applyRead are lifted from <ref> and
# from the working tree and driven over the four outcomes a scan step can have.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
# THE PINNED REF MUST BE A COMMIT THIS REPOSITORY HAS (2026-12-23). It was 6186ccd5,
# the commit the fix was written as on the author's box, and that object does not exist
# here: the harness stopped with "fatal: invalid object name" for anyone else, which is
# the same rot as a harness that does not compile. It is the commit before this fix, the
# way enginefinder pins 9800ce1 and persist pins 7d8649e.
REF=${1:-8823f6ae}
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-enginewait
rm -rf "$WORK"; mkdir -p "$WORK"
git -C "$ROOT" show "$REF:app/src/main/java/com/sachinbaria/easyvoice/EngineFinder.kt" > "$WORK/Old.kt"
python3 "$HERE/gen.py" "$WORK/Old.kt" "${EV_NEW:-$ROOT/app/src/main/java/com/sachinbaria/easyvoice/EngineFinder.kt}" "$HERE/Stub.kt" "$WORK/Check.kt"
"$KOTLINC" -nowarn "$HERE/Android.kt" "$WORK/Check.kt" "$HERE/Driver.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v -e '^warning' -e '^Picked up' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0
java -jar "$WORK/check.jar" 2>&1 | grep -v JAVA_TOOL
