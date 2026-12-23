#!/usr/bin/env bash
# EVERY HARNESS MUST STILL BUILD (2026-12-23).
#
# The harnesses in tools/verify are how a change on the speaking path is proven,
# and most of them do not test a copy of the code: they lift it out of the app
# (speakpipe and inappplayer take EasyVoiceTtsService.kt and InAppPlayer.kt,
# langstore takes LangStore.kt, ...) and compile the lifted result. The lift is a
# pattern match, so the day the app's code moves, the lift produces something
# that no longer compiles - and nothing noticed until a person wanted the
# harness's answer. Three times in eight days: inappplayer on 2026-12-16 (its own
# run.sh records it), speakpipe on 2026-12-23, inappplayer again on 2026-12-23 in
# run 51161529625. This script is what notices instead.
#
# THE ONE WAY A HARNESS GOES DARK THAT THIS CANNOT SEE (2026-12-23). A harness whose
# DEFAULT REF has drifted past the code it compares against still compiles here, because
# it compiles whichever two versions its default names - fgquery defaulted its old arm to
# HEAD, the J-24 rework removed the 800 ms cache HEAD used to hold, and the harness only
# failed when someone ran it. That is a different failure from "the lift no longer
# matches", and this gate caught it only by accident (that time the driver's own
# reference to the removed field stopped it compiling). A harness that names a ref should
# pin it to a commit that still contains the code it means, and say so in its header.
#
# IT BUILDS AND DOES NOT RUN. Every run.sh stops after its own build when
# EV_COMPILE_ONLY=1, so the build recipe stays in the harness that owns it and
# this script owns no second one. Shell scripts are parsed with bash -n and
# Python scripts with py_compile: a harness is written in all three languages and
# a broken one of any of them is the same rot.
#
#   tools/ci/harness-compile.sh              every harness
#   tools/ci/harness-compile.sh speakpipe    only paths matching the argument
#   EV_COMPILE_TIMEOUT=1800 ...              a longer limit per harness (900s)
#
# Needs what the harnesses need and nothing more: a JDK (17 or newer), kotlinc in
# tools/.cache (tools/bootstrap.sh --harness-tools puts it there), g++, python3,
# and network for the jars and voices a harness fetches. No emulator, no device,
# no APK.
set -uo pipefail

ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
cd "$ROOT" || exit 2
FILTER=${1:-}
TIMEOUT=${EV_COMPILE_TIMEOUT:-900}
fail=0
built=0
ran=0
skipped=0
# THE FAILURE LIST HAS TO BE READABLE WITHOUT THE JOB LOG (2026-12-23). The job
# log needs admin rights to download, so a red run said only "exit code 1" and a
# person had to open the browser to learn WHICH harness broke. GitHub surfaces a
# ::error line as an annotation, and annotations are readable from the commit
# itself, so the failures are collected here and reported once at the end.
fails=()
first_error() {  # the line that says why, not the harness's own noise
  local line frame
  line=$(printf '%s\n' "$1" | grep -m1 -E '[A-Za-z_.]*(Error|Exception):|error:|did not compile|cannot find|No such file' ||
    printf '%s\n' "$1" | grep -v '^[[:space:]]*$' | tail -1)
  # A LIFT THAT LOST ITS ANCHOR SAYS WHERE (2026-12-23). A Python harness dies with
  # "ValueError: substring not found" and nothing else, which names neither the file
  # nor the line. The last traceback frame does, so it rides along.
  frame=$(printf '%s\n' "$1" | grep -o 'File "[^"]*", line [0-9]*' | tail -1 | sed -e 's/File "//' -e 's/", line /:/')
  [ -n "$frame" ] && line="$line [${frame##*/}]"
  printf '%s\n' "$line"
}
esc() { printf '%s' "$1" | sed -e 's/%/%25/g' -e 's/\r/%0D/g' | awk 'BEGIN{ORS=""} NR>1{print "%0A"} {print}'; }

wanted() { [ -z "$FILTER" ] || case "$1" in *"$FILTER"*) true ;; *) false ;; esac; }

echo "== shell: every harness script parses"
while IFS= read -r s; do
  wanted "$s" || continue
  ran=$((ran + 1))
  bash -n "$s" || { echo "FAIL parse   $s"; fail=1; fails+=("$s: does not parse (bash -n)"); }
done < <(find tools/verify -name '*.sh' | sort)

echo "== python: every harness script compiles"
# py_compile leaves __pycache__ behind in the tree it checks; a gate must not.
trap 'find tools/verify -name __pycache__ -type d -prune -exec rm -rf {} + 2>/dev/null || true' EXIT
while IFS= read -r s; do
  wanted "$s" || continue
  ran=$((ran + 1))
  python3 -m py_compile "$s" || { echo "FAIL python  $s"; fail=1; fails+=("$s: does not compile (py_compile)"); }
done < <(find tools/verify -name '*.py' | sort)

# A WHOLE-FILE EDIT CAN LEAVE A BRACE BEHIND THAT NO LIFTED HARNESS SEES (2026-12-23).
# tools/check/brace.sh scans the app's Kotlin files for blocks that do not close in
# order - the class of break that closes a function early, which every region-lifting
# harness stays green about because the brace sits outside the slice. It is a brace
# check and not a build; the header of that script says so, and so does the line here.
echo "== braces: every app Kotlin file closes its blocks in order"
ran=$((ran + 1))
if out=$(bash tools/check/brace.sh 2>&1); then
  echo "ok           $(printf '%s\n' "$out" | tail -1)"
else
  fail=1
  fails+=("$(printf '%s\n' "$out" | head -1)")
  echo "FAIL brace   tools/check/brace.sh"
  printf '%s\n' "$out" | tail -10
fi

# A HARNESS THAT IGNORES THE FLAG BREAKS THE GATE'S PREMISE SILENTLY (2026-12-23).
# Two harnesses written after this gate was built came through without the guard, so
# the gate would have RUN them - one of them compiles all of CLD2 five times. The
# contract is structural, so it is checked structurally, before anything is built: a
# harness added tomorrow cannot opt out by forgetting three lines.
echo "== guard: every harness must honour EV_COMPILE_ONLY"
for r in tools/verify/*/run.sh; do
  wanted "$r" || continue
  ran=$((ran + 1))
  if ! grep -q 'EV_COMPILE_ONLY' "$r"; then
    fail=1
    fails+=("$r: no EV_COMPILE_ONLY guard, so the gate would RUN it")
    echo "FAIL guard   $r"
    echo "             no EV_COMPILE_ONLY line: the gate would RUN this harness, not build it."
    echo "             Add, after the build and before the run:"
    echo '               # COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).'
    echo '               [ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0'
  fi
done

# A COMPILE THAT CANNOT REPORT A FAILURE IS NOT A COMPILE (2026-12-23). Five harnesses added that night
# ended their kotlinc line in "2>&1 | grep -v warning || true", so a harness that stopped compiling exited
# 0 and the loop below counted it as built: the green-that-measured-nothing the guard above exists to stop,
# one layer down.
#
# TWO CHECKS, AND ONLY ONE OF THEM IS THE RULE. The text is scanned first because it is free: it names the
# files whose compile line throws its status away, and it is a WARNING, because most of them are fine - a
# harness that ends the line with "|| true" and then tests that the jar exists (invert, and 55 others) does
# report a compile failure, and failing them would be a rule about style dressed up as a rule about truth.
# The rule is the behavioural check after it: every harness's compile-only path is run with a kotlinc that
# always fails, and a harness that stays green cannot report a compile failure in ANY shape.
echo "== guard: compiles that throw their status away (warning: the behavioural check decides)"
masked_text=0
masked_names=""
for r in tools/verify/*/run.sh; do
  wanted "$r" || continue
  if awk -f tools/ci/masked-compile.awk "$r" | grep -q .; then
    masked_text=$((masked_text + 1))
    masked_names="$masked_names $r"
  fi
done
if [ "$masked_text" -gt 0 ]; then
  echo "::warning::$masked_text harness(es) end a compiler line with '|| true', so the compiler's own status is not what decides. That is only a fault where nothing else tests the result - see the behavioural check below."
  for n in $masked_names; do echo "             $n"; done | head -12
  [ "$masked_text" -gt 12 ] && echo "             ... and $((masked_text - 12)) more"
fi

echo "== guard: the compile must fail when the compiler fails (behavioural)"
REAL_KC=tools/.cache/kotlinc/bin/kotlinc
STUB_DIR=$(mktemp -d)
restore_kotlinc() { [ -f "$STUB_DIR/real-kotlinc" ] && cp -p "$STUB_DIR/real-kotlinc" "$REAL_KC" 2>/dev/null; }
trap 'restore_kotlinc; rm -rf "$STUB_DIR"' EXIT
printf '#!/bin/sh\necho "error: tools/ci/harness-compile.sh broke kotlinc on purpose" >&2\nexit 1\n' > "$STUB_DIR/kotlinc"
chmod +x "$STUB_DIR/kotlinc"
behav_ran=0
behav_skipped=0
if [ -f "$REAL_KC" ]; then
  cp -p "$REAL_KC" "$STUB_DIR/real-kotlinc"
  cp "$STUB_DIR/kotlinc" "$REAL_KC"
  for r in tools/verify/*/run.sh; do
    wanted "$r" || continue
    # A harness that never calls kotlinc has nothing this check can break: it is counted, not assumed good.
    grep -q 'kotlinc\|KOTLINC' "$r" || { behav_skipped=$((behav_skipped + 1)); continue; }
    behav_ran=$((behav_ran + 1))
    if EV_COMPILE_ONLY=1 KOTLINC="$STUB_DIR/kotlinc" timeout "$TIMEOUT" bash "$r" >/dev/null 2>&1; then
      fail=1
      fails+=("$r: a compile that cannot fail (a kotlinc that always fails still left it green)")
      echo "FAIL cannot-fail $r"
      echo "             ran with a kotlinc that always fails and exited 0, so this harness reports a"
      echo "             build it did not make. Make the compile's own status decide, as piper does:"
      echo '               "$KOTLINC" ... > "$WORK/kotlinc.log" 2>&1 || { cat "$WORK/kotlinc.log"; exit 1; }'
    fi
  done
  restore_kotlinc
else
  echo "             no kotlinc at $REAL_KC -- nothing to break; run tools/bootstrap.sh --harness-tools"
fi
echo "             $behav_ran tested, $behav_skipped without kotlinc"

echo "== build: every harness's own build step, run.sh stopping at EV_COMPILE_ONLY"
for r in tools/verify/*/run.sh; do
  wanted "$r" || continue
  ran=$((ran + 1))
  echo "building     $r"
  if out=$(EV_COMPILE_ONLY=1 timeout "$TIMEOUT" bash "$r" 2>&1); then
    # A HARNESS THAT SKIPS IS NOT A HARNESS THAT BUILT. The repo's checks report a
    # missing prerequisite as SKIPPED and exit 0; a harness that adopts that would
    # turn this gate green while compiling nothing.
    if printf '%s\n' "$out" | grep -qi "skipped"; then
      skipped=$((skipped + 1))
      echo "SKIPPED      $r"
      printf '%s\n' "$out" | tail -5
    else
      built=$((built + 1))
      echo "ok           $r"
    fi
  else
    fail=1
    fails+=("$r: $(first_error "$out")")
    echo "FAIL build   $r"
    printf '%s\n' "$out" | tail -30
  fi
done

echo
echo "$built harnesses built, $skipped skipped, $ran checks run, fail=$fail"
if [ "$fail" != 0 ] && [ -n "${GITHUB_ACTIONS:-}" ]; then
  msg="$built built, $skipped skipped, $ran checks run"
  for f in "${fails[@]}"; do msg="${msg:+$msg$'\n'}$f"; done
  echo "::error title=harness compile: ${#fails[@]} red of $ran checks::$(esc "$msg")"
fi
# A GATE THAT FINDS NOTHING MUST FAIL: a filter that matches no harness, or a
# tree whose harnesses all skip, must not report success.
if [ "$built" -eq 0 ] || [ "$ran" -eq 0 ]; then
  echo "nothing was built or checked: this is a failure, not a pass" >&2
  exit 1
fi
[ "$fail" = 0 ]
