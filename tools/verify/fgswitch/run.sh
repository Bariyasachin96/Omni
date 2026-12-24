#!/usr/bin/env bash
# The persistent-notification default and the refusal its switch draws
# (2026-12-24): the default is ON from Android 17 (API 37) and OFF below it, and
# a refused startForeground() is published where the Advanced screen's switch can
# read it instead of being a log line that no longer exists.
#   run.sh             all scenarios
#   EV_NEG=nodefault   the default the app shipped before 2026-12-24: F2 must fail
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-fgswitch${EV_NEG:+-$EV_NEG}
rm -rf "$WORK"; mkdir -p "$WORK"
python3 "$HERE/gen.py" "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt" "$HERE/Driver.kt" "$WORK/Check.kt"
"$KOTLINC" -nowarn "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v '^warning' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -jar "$WORK/check.jar" 2>&1 | grep -v JAVA_TOOL
