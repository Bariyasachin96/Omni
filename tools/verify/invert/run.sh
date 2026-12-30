#!/usr/bin/env bash
# Invert TTS (owner, 2026-11-12): a failure speaks the language elsewhere at
# once, and moves its setting only when its own engine failed for good. The
# REAL decision functions and call-site lines are lifted by gen.py and driven by
# Driver.kt through every failure an engine can produce.
#   run.sh             EV_NEG=<name> breaks one piece on purpose (see gen.py)
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-invert${EV_NEG:+-$EV_NEG}
rm -rf "$WORK"; mkdir -p "$WORK"
python3 "$HERE/gen.py" "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt" "$HERE/Driver.kt" "$WORK/Check.kt"
. "$HERE/../libjar.sh"; COLL=$(lib_collection)   # IsoCodes' Locale cache (2026-11-20)
"$KOTLINC" -nowarn -jvm-target 17 -cp "$COLL" "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v '^warning' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# A LIFT THAT NAMES SOMETHING NOTHING PROVIDES IS A RED HERE, NOT AT RUN TIME (2026-12-30). liftcheck.py reads the
# generated file and names a call that is a function in the app's own source but neither declared nor lifted - the shape
# that broke restore, persist and audiofocus on 2026-12-30. A report here is a failure; an empty answer is the pass.
# Proved on this harness both ways: silent on the lift as it stands, and it names the probe when one is planted.
set +e
LC=$(python3 "$ROOT/tools/ci/liftcheck.py" --app "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt" --app "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/IsoCodes.kt" --declares "$HERE/Driver.kt" "$WORK/Check.kt")
lcrc=$?
set -e
if [ "$lcrc" -ne 0 ] || [ -n "$LC" ]; then echo "$LC"; echo "invert: liftcheck - the lift names something nothing provides (see above)"; exit 1; fi

# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -cp "$WORK/check.jar:$COLL" CheckKt 2>&1 | grep -v JAVA_TOOL
