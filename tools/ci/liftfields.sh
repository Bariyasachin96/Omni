#!/usr/bin/env bash
# EVERY FIELD A LIFT READS IS CARRIED, ASKED OF THE FILE THAT COMPILES (2026-12-29).
#
# The harnesses in tools/verify lift app code into a generated Kotlin file and carry the class fields that code
# reads as a NAMED SET. A field the app adds is invisible to that set until someone adds it by hand, and the tempting
# fix is to drop the function that reads it, which builds again and measures less with nothing in any log to say a
# case was lost.
#
# THIS ASKS THE COMPILER'S OWN QUESTION. It runs each harness's own run.sh with EV_COMPILE_ONLY=1, which generates
# the Kotlin file, and then reads THAT file: a name it uses that is one of the app class's fields and is declared
# nowhere in it (or in the harness's other compiled sources, or as a local) is a field the harness is missing, and
# kotlinc would stop on it one step later with "unresolved reference".
#
# The first version of this inferred what a harness lifts from the text of its gen.py. Four of the eight harnesses it
# flagged were checked by generating them and reading the files: none of the four had any of the reported names in
# its generated file at all, because a gen.py mentions far more names than it lifts. The inference reported on code
# the harness does not carry, which is the same fault as a check that cannot fail. It is gone from this entry point.
#
#   bash tools/ci/liftfields.sh                 every harness that has a run.sh
#   bash tools/ci/liftfields.sh speakpipe ...   only these
#   bash tools/ci/liftfields.sh --allow-skip    tolerate a box where nothing could be checked, and SAY so; without it
#                                               a run that checked nothing is a red, because a green that measured
#                                               nothing is the failure this file exists to catch
#   EV_APP_SRC=<dir> bash tools/ci/liftfields.sh <harness>
#                                               read the app from <dir> instead of app/src/main/java/.../easyvoice
#
# It needs python3 and the harness's own gen.py - no kotlinc, no jars, no network, no device: the Kotlin file exists
# before the compile step runs, and the compile step's failure is not this check's business. That is deliberate: this
# has to be able to run before a build, and it must not fail for a reason that is not the app.
#
# FOUR VERDICTS, AND THE THIRD AND FOURTH ARE NOT PASSES:
#   clean          the generated file declares every app field it reads.
#   FLAGGED        it reads an app field it declares nowhere. kotlinc would stop on it.
#   NOT GENERATED  the harness could not produce its Kotlin file here (a pinned ref this checkout does not have, a
#                  missing input). Named with the reason. Never counted as clean.
#   CHECK FAILED   the check itself broke - a missing input, an unreadable file, a crash. Never a finding about the
#                  app, and never a pass.
#
# THE FOURTH VERDICT DID NOT DO WHAT IT SAID UNTIL 2026-12-31. A status of 3 was folded into "not checked" whenever
# nothing had been lifted, so four harnesses (audioemit, audiofocus, chunkiso3, datespeak) printed "the check itself
# failed" on every CI run - each because this script passed --gen at a gen.py that does not exist - and the step
# passed anyway. A check that passes because it measured nothing is the shape the rest of this file refuses; the
# status-3 branch, the missing --gen and the "nothing was checked" case are all reds now, each naming its reason.
set -uo pipefail
ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
APP=${EV_APP_SRC:-$ROOT/app/src/main/java/com/sachinbaria/easyvoice}
BASE=${EV_LIFT_WORK:-${TMPDIR:-/tmp}}/ev-liftfields
mkdir -p "$BASE"
ALLOW_SKIP=0
ARGS=()
for a in "$@"; do
  case "$a" in
    --allow-skip) ALLOW_SKIP=1 ;;
    *) ARGS+=("$a") ;;
  esac
done
harnesses=${ARGS[*]:-$(cd "$ROOT/tools/verify" && ls -d */ | tr -d / | while read -r d; do [ -f "$d/run.sh" ] && echo "$d"; done)}
GATED="speakpipe endsynth"
checked=0
failed=0
flagged=""
ungenerated=""
n_ungenerated=0
broken=""
n_broken=0
for name in $harnesses; do
  work="$BASE/$name"
  rm -rf "$work"; mkdir -p "$work"
  # THE HARNESS'S OWN RECIPE, not a second one written here: run.sh generates and then compiles, and with
  # EV_COMPILE_ONLY=1 it stops after the build. The Kotlin file is written before kotlinc runs, so a box without
  # kotlinc still gets the file, and a box without the pinned ref does not.
  EV_COMPILE_ONLY=1 EV_WORK="$work" bash "$ROOT/tools/verify/$name/run.sh" > "$BASE/$name.log" 2>&1
  # THE FILES THE HARNESS GENERATED, not the ones it keeps in the repo: liftcheck.sh reads the same directory.
  # THE FILE THE HARNESS WRITES, NOT EVERY .kt IN ITS WORK DIRECTORY (2026-12-29). This read every .kt it found, and a
  # harness that copies its pinned ref into the work directory as a .kt - speakpipe writes Old.kt from
  # `git show 8af0f763:...` - had that COPY checked as if it were the lift. The copy is an app source from another
  # commit: it declares nothing the check looks for and carries no LIFTFIELDS-STANDIN line, so speakpipe was flagged
  # for a stand-in the copy cannot possibly annotate, and the gate went red on a file no compiler ever sees. The output
  # is the last .kt argument on the gen.py line of the harness's own run.sh; where that cannot be read, fall back to
  # the old behaviour rather than checking nothing.
  out=$(grep -h 'gen\.py' "$ROOT/tools/verify/$name/run.sh" 2>/dev/null | grep -oE '[A-Za-z0-9_./${}-]+\.kt' | tail -1 | xargs -r basename)
  kts=""
  if [ -n "$out" ]; then
    found=$(find "$work" -name "$out" 2>/dev/null | head -1)
    if [ -n "$found" ]; then kts="$found"; fi
  fi
  [ -z "$kts" ] && kts=$(ls "$work"/ev-verify-"$name"/*.kt 2>/dev/null)
  [ -z "$kts" ] && kts=$(find "$work" -name '*.kt' 2>/dev/null | head -8)
  if [ -z "$kts" ]; then
    why=$(grep -m1 -E 'fatal|error|Error|not found|no such|No such' "$BASE/$name.log" | cut -c1-120)
    ungenerated="$ungenerated $name(${why:-no .kt written})"
    n_ungenerated=$((n_ungenerated + 1))
    continue
  fi
  # THE APP FILES THIS HARNESS LIFTS FROM, named by its gen.py, its run.sh or its other python.
  names=""
  for f in $(grep -ohE '"[A-Za-z]+[A-Za-z0-9]*\.kt"' "$ROOT/tools/verify/$name/gen.py" 2>/dev/null | tr -d '"'); do names="$names $f"; done
  for f in $(grep -ohE '[A-Za-z]+[A-Za-z0-9]*\.kt' "$ROOT/tools/verify/$name/run.sh" 2>/dev/null); do names="$names $f"; done
  for py in "$ROOT/tools/verify/$name"/*.py; do
    [ -f "$py" ] || continue
    for f in $(grep -ohE '"[A-Za-z]+[A-Za-z0-9]*\.kt"' "$py" 2>/dev/null | tr -d '"'); do names="$names $f"; done
  done
  appfiles=""
  for f in $(echo $names | tr ' ' '\n' | sort -u); do
    [ -f "$APP/$f" ] && appfiles="$appfiles --app $APP/$f"
  done
  if [ -z "$appfiles" ]; then
    ungenerated="$ungenerated $name(no app file of this tree is named by it)"
    n_ungenerated=$((n_ungenerated + 1))
    continue
  fi
  declares=""
  for f in "$ROOT/tools/verify/$name"/*.kt; do
    [ -f "$f" ] && declares="$declares --declares $f"
  done
  # THE THREE WAYS A HARNESS CAN END, KEPT APART (2026-12-31). Status 3 - THE CHECK ITSELF FAILED - used to be folded
  # into "not checked" whenever nothing had been lifted, which is how four harnesses printed "the check itself failed"
  # on every run and the step still passed. A broken check is a red now, always, whatever else that harness did.
  status=0
  lifted=0
  broke=0
  # A HARNESS WITH NO gen.py IS A HARNESS WITH NO STAND-IN QUESTION TO ASK, and that is not a fault: passing --gen at
  # a path that does not exist is what made four harnesses print "the check itself failed" on every run and still pass.
  # A gen.py that EXISTS and cannot be read as a file is the other thing: an input the check could not read, so a red.
  genarg=""
  genpath="$ROOT/tools/verify/$name/gen.py"
  if [ -L "$genpath" ] && [ ! -e "$genpath" ]; then
    broken="$broken $name(its gen.py is a symlink that resolves to nothing)"
    n_broken=$((n_broken + 1))
    continue
  fi
  if [ -e "$genpath" ]; then
    if [ -f "$genpath" ]; then
      genarg="--gen $genpath"
    else
      broken="$broken $name(its gen.py exists and cannot be read as a file)"
      n_broken=$((n_broken + 1))
      continue
    fi
  fi
  for kt in $kts; do
    python3 "$ROOT/tools/ci/liftfields.py" --harness "$name" --generated "$kt" $appfiles $genarg $declares
    st=$?
    case $st in
      0) lifted=$((lifted + 1)) ;;
      1) status=1 ;;
      2) : ;;                       # this file is not the lift; another one in the same harness may be
      *) broke=1 ;;                 # 3, or anything this script does not know: the check broke, so nothing is known
    esac
  done
  if [ "$broke" = 1 ]; then
    broken="$broken $name"
    n_broken=$((n_broken + 1))
    continue
  fi
  if [ "$status" = 1 ]; then
    checked=$((checked + 1))
    if echo " $GATED " | grep -q " $name "; then
      failed=$((failed + 1))
    else
      flagged="$flagged $name"
    fi
    continue
  fi
  # NOT ONE GENERATED FILE CONTAINED THE LIFT: the Kotlin was written but nothing in it is the app's class, which
  # means generation stopped early, or this harness is not one that lifts the app's class at all.
  if [ "$lifted" = 0 ]; then
    ungenerated="$ungenerated $name(no generated file of its contains the app's class)"
    n_ungenerated=$((n_ungenerated + 1))
    continue
  fi
  checked=$((checked + 1))
done
echo
[ -n "$ungenerated" ] && echo "liftfields: NOT CHECKED, so not clean:$ungenerated"
[ -n "$ungenerated" ] && echo "  A harness that cannot produce its Kotlin file here is unchecked, not clean. In CI the"
[ -n "$ungenerated" ] && echo "  pinned refs are present, so a name in this list that appears only for want of one is a"
[ -n "$ungenerated" ] && echo "  fact about this box rather than about the harness - and it is still not a pass."
[ -n "$flagged" ] && echo "liftfields: flagged, not gated (each is a step of its own):$flagged"
if [ -n "$broken" ]; then
  echo "liftfields: THE CHECK ITSELF FAILED on:$broken -- it could not read an input or it crashed, so those harnesses"
  echo "  are unchecked. Not a finding about the app, and not a pass: read the reason above this line."
fi
echo "liftfields: gated: $GATED"
echo "liftfields: $checked checked, $n_ungenerated not checked, $n_broken where the check broke, $(echo $flagged | wc -w | tr -d ' ') flagged outside the gate."
# THE CHECK BREAKING IS ITS OWN RED, WITH ITS OWN SENTENCE (2026-12-31). It used to share the gated-flag exit, so a
# harness whose input could not be read was reported as "a field the lift reads is declared nowhere" - the wrong
# finding, about the wrong thing, over a check that had not run.
if [ "$n_broken" -gt 0 ]; then
  echo "liftfields: $n_broken harness(es) could not be checked because the check broke. Fix the reason above; until"
  echo "  then those harnesses are unchecked, which is not the same as clean."
  exit 1
fi
if [ "$failed" -gt 0 ]; then
  echo "liftfields: $failed gated harness(es) flagged: a field the lift reads is declared nowhere in it, and kotlinc"
  echo "  would stop on it. Carry the field as the app declares it in that harness's gen.py, or write the"
  echo "  LIFTFIELDS-EXEMPT line beside it saying why the lift cannot carry it."
  exit 1
fi
# A RUN THAT CHECKED NOTHING IS NOT A PASS (2026-12-31). The green this replaces was "0 gated harnesses flagged"
# over a list of fifty harnesses that were never checked, which reads as a clean tree and means the opposite.
if [ "$checked" -eq 0 ]; then
  if [ "$ALLOW_SKIP" = 1 ]; then
    echo "liftfields: NOTHING WAS CHECKED, NOT A PASS (tolerated by --allow-skip) -- no harness produced a verdict."
    exit 0
  fi
  echo "liftfields: NOTHING WAS CHECKED -- no harness produced a verdict, so this run says nothing about any of them."
  echo "  Locally that is usually a pinned ref or an input this box does not have; --allow-skip records it as a skip."
  exit 1
fi
echo "liftfields: $checked harness(es) checked from their own generated files, 0 gated harness(es) flagged."
