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
# WHAT THE NUMBER IN THE ANNOTATION MEANS (2026-12-24). "N harnesses built" is a count of SUCCESSES, not of
# harnesses looked at: a harness that fails is printed as RED and is not counted. So on a red run, subtract the
# number of REDS named below the line from the tree's own count - `ls tools/verify/*/run.sh | wc -l` - and the
# answer must be exactly the "N built" figure. If the subtraction ever leaves anything over, that is missing
# coverage - a harness the gate did not build - and not arithmetic. The same rule for a green run: built must
# equal the tree's count, minus the JDK 21 set below, which is skipped BY NAME and printed as skipped: those
# harnesses are built and run by build.yml's build job, on the 21 they need, so the subtraction is
# "tree count - JDK21_SET - reds = built", and a skip outside that set is still a coverage hole.
#
# THIS SENTENCE USED TO CARRY A TOTAL AND THE TOTAL WENT STALE (2026-12-24). It said "72 built + 3 red = 75 in the
# tree on 4cad28d1", and a harness added afterwards made it wrong by one while the script itself stayed right,
# because the script counts what it finds. So the numbers below are a dated measurement with its run, not a
# restatement of the tree: run 51585224795 on 929404cc reported "69 built, 0 skipped, 289 checks run" with five
# reds, and that tree held 74 run.sh files - 69 + 5 = 74, nothing over, which is the subtraction above. Read the
# tree and the run in front of you; do not carry a total out of this comment, because the next harness added will
# be right and this sentence will not.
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

# THE APP'S REAL CLASSPATH, FOR EVERY HARNESS THAT COMPILES APP CODE (2026-12-27). A harness that names third-party
# jars by hand compiles app code against a SMALLER classpath than the one the app really builds with, so every
# dependency the app takes breaks it with "unresolved reference" until somebody adds a jar by hand -- okio in piper was
# the third time in one day.
# SO THE HARNESSES PREFER THE FILE AND KEEP THEIR NAMED JARS AS THE FALLBACK. When tools/ci/app-classpath.sh check
# passes, EV_APP_CP is prepended to each harness's own -cp and anything the app resolves resolves here too. When it does
# not -- a person's box with no Gradle build, a runner that has never staged one, a set written for other library
# versions -- EV_APP_CP is empty, the named jars are exactly what they were, and every harness behaves as it did before
# this block existed. It is PREPENDED and never a replacement, because a harness's jars are not all app dependencies:
# onnxruntime's desktop jar and org.json stand in for what the phone already has.
#
# NOTHING HERE CAN PRODUCE IT: that needs Gradle, AGP and the Android SDK. tools/ci/app-classpath.sh stages what the
# "App compiles" job resolves, the harness jobs restore those jars from their own cache, and check is what decides
# whether the copy in hand belongs to THIS tree. It is loud on failure on purpose -- see that script's header -- because
# a run that fell back must not read as a run that used the real classpath.
EV_APP_CP=""
if bash tools/ci/app-classpath.sh check; then
  EV_APP_CP=$(bash tools/ci/app-classpath.sh value)
fi
export EV_APP_CP

# THE JDK 21 SET IS NOT BUILT HERE, AND IT IS NAMED RATHER THAN FORGOTTEN (2026-12-26). Three harnesses
# compile the app's own IsoCodes.kt, which calls Locale.of - the API 36 factory - and a 17 has no such
# method to compile against. This workflow's jobs install java-version 17 (unicode2's reference is pinned
# to it, so the jobs cannot move), and build.yml's build job installs 21 and runs this set in its own
# step. Before this line the compile gate built allscripts on 17 and went red with
# "IsoCodes.kt:123:92: error: unresolved reference 'of'", which reads as a broken app rather than as a
# toolchain the harness needs. A harness in this set is built and run where the toolchain is; it is not
# skipped from CI, and harness-run.sh's HELD_OUT carries the same names with the same reason.
JDK21_SET="allscripts autottslog detectsplit oldnewreplay"

# THE FLOOR, CHECKED WHERE IT IS USED (2026-12-23, CI health). The header above says "a JDK (17 or newer)" and
# for an afternoon that was untrue: CI ran 21, two harnesses used Locale.of (Java 19+), and every machine at the
# stated floor failed to compile them while CI stayed green. A requirement written in a comment is not a
# requirement. This one is checked, and the workflow now runs at 17 rather than above it, so the floor is the
# version that actually has to pass - a harness that reaches for a newer API fails on the commit that adds it
# instead of on a developer's machine a week later.
if ! command -v java >/dev/null 2>&1; then
  echo "harness compile: java is not on PATH; the harnesses need a JDK 17 or newer" >&2
  exit 1
fi
JAVA_MAJOR=$(java -XshowSettings:properties -version 2>&1 | sed -n 's/^ *java\.specification\.version = //p' | head -1)
case "$JAVA_MAJOR" in ''|*[!0-9]*) JAVA_MAJOR=0 ;; esac
if [ "$JAVA_MAJOR" -lt 17 ]; then
  echo "harness compile: java $JAVA_MAJOR is on PATH and the harnesses need 17 or newer" >&2
  [ -n "${GITHUB_ACTIONS:-}" ] && echo "::error title=harness compile: the JDK is too old::java $JAVA_MAJOR is on PATH; the harnesses need 17 or newer"
  exit 1
fi
echo "== java: $JAVA_MAJOR (the floor is 17, and the workflow runs here, so this is the version that has to pass)"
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
# A `grep -v` IN A PIPELINE HANDS BACK grep's EXIT STATUS, NOT THE COMMAND'S (2026-12-26). The harnesses trim kotlinc
# noise with `"$KOTLINC" ... | grep -v '^warning'` (tools/verify/chunkiso3/run.sh, and others): a failing kotlinc
# would exit 0 through that pipe. It is not a hole there, because the gates are the jar on disk and the HARNESS
# VERDICT line, not the pipe's status - but the shape is the same one that bit the latency agent, so it is written
# down where the next person reading this file will meet it.
fails=()
first_error() {  # the lines that say why, not the harness's own noise
  local line frame
  # EVERY ERROR, NOT THE FIRST (2026-12-26, run 51889000435). This read with grep -m1, so a harness with two errors
  # reported one and the header still counted "1 red" for it: a gate that prints one error when there are two is the
  # same defect as a gate that does not run - it reports a colour and hides a cause. Capped at 3 so the annotation
  # stays readable; the cap is printed when it bites, so a truncated message never reads as a complete one.
  line=$(printf '%s\n' "$1" | grep -E '[A-Za-z_.]*(Error|Exception):|error:|did not compile|cannot find|No such file' || true)
  n_err=$(printf '%s\n' "$line" | grep -c . || true)
  [ "$n_err" -gt 0 ] || line=$(printf '%s\n' "$1" | grep -v '^[[:space:]]*$' | tail -1)
  if [ "${n_err:-0}" -gt 3 ]; then
    line=$(printf '%s\n' "$line" | head -3 | awk 'NR>1{printf " | "} {printf "%s", $0}')
    line="$line | (+$((n_err - 3)) more error lines)"
  else
    line=$(printf '%s\n' "$line" | awk 'NR>1{printf " | "} {printf "%s", $0}')
  fi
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

echo "== build: every harness's own build step, run.sh stopping at EV_COMPILE_ONLY"
# THE SAME EXACT CHECK, IN A QUARTER OF THE TIME (2026-12-23, CI health). This gate IS the name check
# that catches a lifted harness whose stand-in no longer carries what the app calls - three times today
# (restoreSpent, restoreSpentSecond, languageLoaded) it was the compile, and nothing else, that named the
# missing member. A checker that is not the compiler would have to guess which names are meant, and a
# checker that guesses is the failure this whole rig exists to remove. So the check stays a real compile
# and the cost is taken out of the wall clock instead: the harnesses are independent, each builds in its
# own EV_WORK directory, and seventy-two of them one after another is what made a red land twelve minutes
# after the push. EV_JOBS=1 restores the old one-at-a-time order for debugging a shared-cache problem.
JOBS=${EV_JOBS:-$(nproc 2>/dev/null || echo 2)}
case "$JOBS" in ''|*[!0-9]*) JOBS=2 ;; esac
[ "$JOBS" -lt 1 ] && JOBS=1
[ "$JOBS" -gt 8 ] && JOBS=8
# AND THE MEMORY IS A SECOND CEILING (2026-12-23): a Kotlin compile is a JVM, and four of them at once on a
# small box is an OOM kill, which lands as "did not compile" - a false red, the one thing this gate must not
# produce. Two gigabytes a job, and never fewer than one.
MEM_GB=$(( $(awk '/MemTotal/{print $2}' /proc/meminfo 2>/dev/null || echo 0) / 1048576 ))
[ "$MEM_GB" -lt 2 ] && MEM_GB=2
BY_MEM=$(( MEM_GB / 2 ))
[ "$BY_MEM" -lt 1 ] && BY_MEM=1
[ "$JOBS" -gt "$BY_MEM" ] && JOBS=$BY_MEM
BUILD=$(mktemp -d)
trap 'rm -rf "$BUILD"; find tools/verify -name __pycache__ -type d -prune -exec rm -rf {} + 2>/dev/null || true' EXIT
n=0
for r in tools/verify/*/run.sh; do
  wanted "$r" || continue
  h=$(basename "$(dirname "$r")")
  case " $JDK21_SET " in
    *" $h "*)
      # COUNTED AS SKIPPED, WITH THE REASON ON ITS OWN LINE, so the summary says what this gate did not
      # build and why - a silent omission is the failure this file's own header warns about.
      skipped=$((skipped + 1))
      echo "SKIPPED      $r (needs the JDK 21 set: it compiles IsoCodes.kt, which calls Locale.of; build.yml's build job runs it)"
      continue ;;
  esac
  n=$((n + 1))
  printf '%s\n' "$r" > "$BUILD/$n.path"
done
build_one() {
  local i=$1 r=$2
  EV_COMPILE_ONLY=1 timeout "$TIMEOUT" bash "$r" > "$BUILD/$i.log" 2>&1
  echo $? > "$BUILD/$i.status"
}
echo "             $n harness(es), $JOBS at a time"
running=0
i=1
while [ "$i" -le "$n" ]; do
  build_one "$i" "$(cat "$BUILD/$i.path")" &
  running=$((running + 1))
  if [ "$running" -ge "$JOBS" ]; then
    wait -n 2>/dev/null || true
    running=$((running - 1))
  fi
  i=$((i + 1))
done
wait
# THE VERDICTS ARE PRINTED IN THE SAME ORDER AS BEFORE, from the same outputs, so a log is read the same way.
i=1
while [ "$i" -le "$n" ]; do
  r=$(cat "$BUILD/$i.path")
  out=$(cat "$BUILD/$i.log" 2>/dev/null || true)
  st=$(cat "$BUILD/$i.status" 2>/dev/null || echo 1)
  ran=$((ran + 1))
  if [ "$st" = 0 ]; then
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
  i=$((i + 1))
done

echo
# THE COUNT IS WHAT IT NAMES (2026-12-23). This said "fail=1" while naming two failed harnesses, because it
# printed the exit flag instead of the number: a reader of that line alone was told one thing broke when two
# did. The failures are counted; the exit status is decided separately, below.
echo "$built harnesses built, $skipped skipped, $ran checks run, ${#fails[@]} failed"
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
