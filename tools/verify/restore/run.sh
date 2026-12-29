#!/usr/bin/env bash
# Restore / startup / engine-death state machine, lifted verbatim from
# EasyVoiceTtsService.kt and driven through what an update produces (owner,
# 2026-10-01: "update karta hun ... kaam nahin karta").
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-restore
rm -rf "$WORK"; mkdir -p "$WORK"
python3 "$HERE/gen.py" "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt" "$HERE/Driver.kt" "$WORK/Check.kt"
"$KOTLINC" -nowarn "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v '^warning' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# A LIFT THAT NAMES SOMETHING NOTHING PROVIDES IS A RED HERE, NOT AT RUN TIME (2026-12-30). liftcheck.py reads the
# generated file and names a call that is a function in the app's own source but neither declared nor lifted - exactly
# the shape that broke this harness on 2026-12-30: 0157a put applyAudioAttributes inside two lifted functions and
# nothing lifted it, and the job said only "unresolved reference" at two line numbers. A report here is a failure;
# an empty answer is the pass. Measured on this tree: 0 findings on the lift that carries the route, 2 named findings
# (Check.kt:563 and :620) on the lift that does not.
set +e
LC=$(python3 "$ROOT/tools/ci/liftcheck.py" \
      --app "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt" \
      --app "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/SpeechRoute.kt" \
      --declares "$HERE/Driver.kt" "$WORK/Check.kt")
lcrc=$?
set -e
if [ "$lcrc" -ne 0 ] || [ -n "$LC" ]; then echo "$LC"; echo "liftcheck: the lift names something nothing provides (see above)"; exit 1; fi
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -jar "$WORK/check.jar" 2>&1 | grep -v JAVA_TOOL
