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
#   CHECK FAILED   the check itself broke. Never a finding about the app, and never a pass.
set -uo pipefail
ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
APP=${EV_APP_SRC:-$ROOT/app/src/main/java/com/sachinbaria/easyvoice}
BASE=${EV_LIFT_WORK:-${TMPDIR:-/tmp}}/ev-liftfields
mkdir -p "$BASE"
harnesses=${*:-$(cd "$ROOT/tools/verify" && ls -d */ | tr -d / | while read -r d; do [ -f "$d/run.sh" ] && echo "$d"; done)}
GATED="speakpipe endsynth"
checked=0
failed=0
flagged=""
ungenerated=""
broken=""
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
    continue
  fi
  declares=""
  for f in "$ROOT/tools/verify/$name"/*.kt; do
    [ -f "$f" ] && declares="$declares --declares $f"
  done
  checked=$((checked + 1))
  status=0
  lifted=0
  for kt in $kts; do
    python3 "$ROOT/tools/ci/liftfields.py" --harness "$name" --generated "$kt" $appfiles \
      --gen "$ROOT/tools/verify/$name/gen.py" $declares
    st=$?
    [ "$st" = 0 ] && lifted=$((lifted + 1))
    [ "$st" = 1 ] && status=1
    [ "$st" = 3 ] && status=3
  done
  # NOT ONE GENERATED FILE CONTAINED THE LIFT: the Kotlin was written but nothing in it is the app's class, which
  # means generation stopped early or the file read is not the one that compiles.
  if [ "$lifted" = 0 ] && [ "$status" != 1 ]; then
    checked=$((checked - 1))
    ungenerated="$ungenerated $name(no generated file of its contains the app's class)"
    continue
  fi
  case $status in
    0) ;;
    3) broken="$broken $name" ;;
    *) if echo " $GATED " | grep -q " $name "; then
         failed=$((failed + 1))
       else
         flagged="$flagged $name"
       fi ;;
  esac
done
echo
[ -n "$ungenerated" ] && echo "liftfields: NOT GENERATED, so not checked:$ungenerated"
[ -n "$ungenerated" ] && echo "  A harness that cannot produce its Kotlin file here is unchecked, not clean. In CI the"
[ -n "$ungenerated" ] && echo "  pinned refs are present, so a name in this list that appears only for want of one is a"
[ -n "$ungenerated" ] && echo "  fact about this box rather than about the harness - and it is still not a pass."
[ -n "$flagged" ] && echo "liftfields: flagged, not gated (each is a step of its own):$flagged"
if [ -n "$broken" ]; then
  echo "liftfields: THE CHECK ITSELF FAILED on:$broken -- not a finding about the app, and not a pass."
  failed=$((failed + 1))
fi
echo "liftfields: gated: $GATED"
if [ "$failed" -gt 0 ]; then
  echo "liftfields: $failed gated harness(es) flagged: a field the lift reads is declared nowhere in it, and kotlinc"
  echo "  would stop on it. Carry the field as the app declares it in that harness's gen.py, or write the"
  echo "  LIFTFIELDS-EXEMPT line beside it saying why the lift cannot carry it."
  exit 1
fi
echo "liftfields: $checked harness(es) checked from their own generated files, 0 gated harness(es) flagged."
