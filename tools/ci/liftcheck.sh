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
  # ONLY THE SOURCES THIS HARNESS ACTUALLY LIFTS FROM (2026-12-23). The rule the check is built on is "a name the
  # app's own source for the code being lifted declares", so the app files are the ones this harness's gen.py
  # names -- passing every file made a member of another class (ready on the service, add on a list) look like a
  # name the lift was missing.
  # THE APP FILES THIS HARNESS LIFTS FROM, AND NOTHING ELSE (2026-12-29). This read gen.py alone and, finding no
  # file name there, fell back to EngineFinder.kt - and speakpipe's gen.py takes the app file as an argument and
  # names none (its run.sh does), so the check was aimed at EngineFinder.kt while speakpipe's generated file was
  # made from EasyVoiceTtsService.kt. A check aimed at the wrong file is the same fault as a check that cannot
  # fail. So: gen.py, run.sh and the harness's other python; and when none of them names a file this tree has, say
  # so and check nothing, because checking something else is worse than checking nothing.
  appsfiles=""
  for f in $( ( grep -ohE '"[A-Za-z]+[A-Za-z0-9]*\.kt"' "$ROOT/tools/verify/$name/gen.py" 2>/dev/null | tr -d '"'
                [ -f "$ROOT/tools/verify/$name/run.sh" ] && grep -ohE '[A-Za-z]+[A-Za-z0-9]*\.kt' "$ROOT/tools/verify/$name/run.sh" 2>/dev/null
                grep -ohE '"[A-Za-z]+[A-Za-z0-9]*\.kt"' "$ROOT/tools/verify/$name"/*.py 2>/dev/null | tr -d '"'
              ) | sort -u); do
    [ -f "$APP/$f" ] && appsfiles="$appsfiles --app $APP/$f"
  done
  if [ -z "$appsfiles" ]; then
    echo "$name: lifts no app file this tree has -- not checked (no gen.py, run.sh or python of its own names one)"
    continue
  fi
  # AND EVERY OTHER APP FILE COUNTS AS PROVIDED (2026-12-23): support code the harness compiles or takes from a
  # collection -- IsoCodes, LangStore -- is code it HAS. Only the names in the files it lifts from must be
  # provided by the harness itself, which is exactly the fault this looks for.
  provided=""
  for f in "$APP"/*.kt; do
    case " $appsfiles " in *" $f "*) continue ;; esac
    provided="$provided --provided $f"
  done
  # THE HARNESS'S OWN FILES COUNT AS PROVIDED (2026-12-23): its scaffolding and its driver are compiled beside
  # the generated file, so what they declare is declared. They are not checked themselves.
  declares=""
  for f in "$ROOT/tools/verify/$name"/*.kt; do
    [ -f "$f" ] && declares="$declares --declares $f"
  done
  if python3 "$ROOT/tools/ci/liftcheck.py" $appsfiles $provided $declares $kts; then
    echo "$name: clean"
  else
    flagged=$((flagged + 1))
    echo "$name: FLAGGED (above)"
  fi
done
echo
echo "$checked harness(es) checked, $flagged flagged. This report never fails the build; harness compile is the gate."
