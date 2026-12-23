#!/usr/bin/env bash
# REPORT EVERY LIFT THAT USES SOMETHING NOTHING PROVIDES (2026-12-23).
#
# The harnesses in tools/verify lift the app's own functions out of its sources into a generated Kotlin file and
# compile that against a scaffolding. Twice today an app change inside a lifted function broke that compile in a
# way nobody could have predicted from the app's side: queryThrewLastTime (enginefinder) and clearUnavailable
# (enginewait). Both were found by a red run; both would have been found here in seconds.
#
#   bash tools/ci/liftcheck.sh [<harness> ...]
#
# With no arguments it walks every harness that has a gen.py. It runs each harness's own run.sh with
# EV_COMPILE_ONLY=1 into a temporary work directory, so the generated file is exactly the one CI compiles, and
# then checks it. It does NOT fail the build: today it over-reports (see the note at the top of liftcheck.py), so
# it is a report until that is tightened, and the harness compile stays the gate.
set -u
ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
BASE=${EV_LIFT_WORK:-${TMPDIR:-/tmp}}/ev-liftcheck
mkdir -p "$BASE"
APP="$ROOT/app/src/main/java/com/sachinbaria/easyvoice"
harnesses=${*:-$(cd "$ROOT/tools/verify" && ls -d */ | tr -d / | while read -r d; do [ -f "$d/gen.py" ] && echo "$d"; done)}
flagged=0; checked=0
for name in $harnesses; do
  work="$BASE/$name"; rm -rf "$work"; mkdir -p "$work"
  if ! EV_COMPILE_ONLY=1 EV_WORK="$work" bash "$ROOT/tools/verify/$name/run.sh" > "$BASE/$name.log" 2>&1; then
    echo "$name: the harness itself did not build (see $BASE/$name.log) -- not checked"; continue
  fi
  kts=$(ls "$work"/ev-verify-"$name"/*.kt 2>/dev/null)
  [ -z "$kts" ] && { echo "$name: no generated Kotlin found under $work"; continue; }
  checked=$((checked + 1))
  if python3 "$ROOT/tools/ci/liftcheck.py" \
       --app "$APP/EngineFinder.kt" --app "$APP/PiperEngine.kt" --app "$APP/PiperVoices.kt" \
       --app "$APP/LangStore.kt" --app "$APP/EasyVoiceTtsService.kt" $kts; then
    echo "$name: clean"
  else
    flagged=$((flagged + 1))
    echo "$name: FLAGGED (above)"
  fi
done
echo
echo "$checked harness(es) checked, $flagged flagged. This report never fails the build; harness compile is the gate."
