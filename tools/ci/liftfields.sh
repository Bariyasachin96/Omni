#!/usr/bin/env bash
# EVERY FIELD A LIFT READS IS CARRIED OR EXCUSED, AND EVERY STAND-IN IS DECLARED (2026-12-29).
#
# The harnesses in tools/verify lift app code into a generated Kotlin file and carry the class fields that code
# reads as a NAMED SET. A field the app adds is invisible to that set until someone adds it by hand, and three
# harnesses lost time to exactly that on 2026-12-29 (0070's own field, speakpipe's 0138, langstore's TextToSpeech
# shim). The tempting fix is to drop the function that reads the new field from the lift's list, which builds again
# and measures less with nothing in any log to say a case was lost.
#
#   bash tools/ci/liftfields.sh                 every harness that has a gen.py and lifts an app file
#   bash tools/ci/liftfields.sh speakpipe ...   only these
#   EV_APP_SRC=<dir> bash tools/ci/liftfields.sh speakpipe
#                                               read the app from <dir> instead of app/src/main/java/.../easyvoice,
#                                               which is how a break is run through this same entry point
#
# It needs python3 and nothing else: no kotlinc, no jars, no network, no device. That is deliberate - this is the
# check that has to run before a compile, so it must not be able to fail for a reason that is not the app.
#
# WHAT FAILS THE BUILD, AND WHAT ONLY PRINTS. A harness in GATED below fails the run when it is flagged. Every other
# harness prints its findings and does not fail, because each of them is a step of its own: the finding is real, and
# turning it into a gate the day it is found would put eight reds in front of a tree that has to stay landable. A
# harness joins GATED in the commit that makes it clean, and it leaves GATED only by being fixed. The GATED list is
# printed at the end of every run, beside the harnesses that are still only printing, so neither list can rot
# quietly: an ungated harness is named on every run with its findings above it.
#
# THREE VERDICTS, AND THE THIRD ONE IS NOT A PASS:
#   clean          every field the lifted code reads is carried or excused, and every stand-in has its reason.
#   FLAGGED        a field the lift reads is not carried, or a stand-in has no reason beside it.
#   NO LIFT FOUND  the check cannot see this harness's lift at all (a shape its parser does not know). Named out
#                  loud, because a check that cannot see its subject and says "clean" is the fault this file is for.
set -uo pipefail
ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
APP=${EV_APP_SRC:-$ROOT/app/src/main/java/com/sachinbaria/easyvoice}
harnesses=${*:-$(cd "$ROOT/tools/verify" && ls -d */ | tr -d / | while read -r d; do [ -f "$d/gen.py" ] && echo "$d"; done)}
GATED="speakpipe endsynth"
checked=0
failed=0
flagged=""
unseen=""
broken=""
skipped=""
for name in $harnesses; do
  gen="$ROOT/tools/verify/$name/gen.py"
  [ -f "$gen" ] || { skipped="$skipped $name(no gen.py)"; continue; }
  # THE APP FILES THIS HARNESS LIFTS FROM, named by its gen.py OR by its run.sh: speakpipe's gen.py takes the paths
  # as arguments and names none, and the file it lifts is in run.sh's SVC. (liftcheck.sh reads gen.py alone and
  # falls back to EngineFinder.kt, which for a harness like speakpipe would check the wrong file - worth fixing
  # there separately rather than copying it here.)
  names=""
  for f in $(grep -ohE '"[A-Za-z]+[A-Za-z0-9]*\.kt"' "$gen" 2>/dev/null | tr -d '"'); do names="$names $f"; done
  if [ -f "$ROOT/tools/verify/$name/run.sh" ]; then
    for f in $(grep -ohE '[A-Za-z]+[A-Za-z0-9]*\.kt' "$ROOT/tools/verify/$name/run.sh" 2>/dev/null); do names="$names $f"; done
  fi
  for py in "$ROOT/tools/verify/$name"/*.py; do
    [ -f "$py" ] || continue
    for f in $(grep -ohE '"[A-Za-z]+[A-Za-z0-9]*\.kt"' "$py" 2>/dev/null | tr -d '"'); do names="$names $f"; done
  done
  appfiles=""
  for f in $(echo $names | tr ' ' '\n' | sort -u); do
    [ -f "$APP/$f" ] && appfiles="$appfiles --app $APP/$f"
  done
  [ -z "$appfiles" ] && { skipped="$skipped $name(lifts no app file this tree has)"; continue; }
  declares=""
  for f in "$ROOT/tools/verify/$name"/*.kt; do
    [ -f "$f" ] && declares="$declares --declares $f"
  done
  checked=$((checked + 1))
  python3 "$ROOT/tools/ci/liftfields.py" --harness "$name" $appfiles --gen "$gen" $declares
  case $? in
    0) ;;
    2) unseen="$unseen $name" ;;
    3) broken="$broken $name" ;;   # the check itself failed: never a finding about the app, and never a pass
    *) if echo " $GATED " | grep -q " $name "; then
         failed=$((failed + 1))
       else
         flagged="$flagged $name"
       fi ;;
  esac
done
echo
[ -n "$skipped" ] && echo "liftfields: not checked:$skipped"
[ -n "$unseen" ] && echo "liftfields: NO LIFT FOUND in:$unseen -- the check cannot see what these lift, so it has"
[ -n "$unseen" ] && echo "  measured nothing for them. That is a gap in the check, not a pass, and each one is a step."
[ -n "$flagged" ] && echo "liftfields: flagged, not gated (each is a step of its own):$flagged"
if [ -n "$broken" ]; then
  echo "liftfields: THE CHECK ITSELF FAILED on:$broken -- not a finding about the app, and not a pass."
  failed=$((failed + 1))
fi
echo "liftfields: gated: $GATED"
if [ "$failed" -gt 0 ]; then
  echo "liftfields: $failed gated harness(es) flagged. A field the lift reads is not carried, or a stand-in has no"
  echo "  reason beside it. Neither is fixed by widening anything: carry the field as the app declares it, or write"
  echo "  the LIFTFIELDS-EXEMPT / LIFTFIELDS-STANDIN line that says why it is not."
  exit 1
fi
echo "liftfields: $checked harness(es) checked, 0 gated harness(es) flagged."
