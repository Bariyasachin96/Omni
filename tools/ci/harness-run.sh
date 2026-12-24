#!/usr/bin/env bash
# RUN the harnesses that are on the list, and fail when one does not finish.
#
#   tools/ci/harness-run.sh                 the list below
#   EV_HARNESS_LIST="persist" ...           only these
#   EV_RUN_TIMEOUT=600 ...                  per harness (default 1200 s)
#
# WHY THIS EXISTS (2026-12-24). tools/ci/harness-compile.sh proves every harness still BUILDS and runs none of
# them, which is right for a compile gate. But it left three harnesses red or unrun with nobody able to see it:
# persist compared two things the app had deliberately made different (4000 red cases), prefetch reports 27
# differences no one has ever read, and voicenow had never completed a run at all. A harness nothing runs is
# indistinguishable from one that passes, which is the worst state a gate can be in.
#
# THE LIST IS SHORT AND GROWS ONLY WITH A MEASURED RUNTIME, written beside the entry:
#   persist     40 s   2000 steps (its default), green
#   voicenow    77 s   200000 cases per group (its default, 400000 cases), green
#   prefetch    held out, and it is MEASURED, not unknown: 30 s, and red. It reports 27 differing cases in
#               400000 where the two arms load a different language for the same chunk (en_GB against en_US on
#               an en_GB voice), and the same 27 at the commit before the app change that made it visible. That
#               is a product question - whether the prefetch window should settle on the voice's own locale -
#               so it stays off this list until it is answered. Putting it on now would make this job red every
#               run for a question no commit can close, which is how a red stops being read.
# Measured on a developer box, 2026-12-24. A harness that starts taking ten times longer still finishes inside
# the per-harness timeout; one that hangs fails instead of running the job out.
#
# WHAT IT COSTS, so nobody extends it by accident: these run for real - prefetch and voicenow compile the app's
# own Kotlin, persist fetches the Jetpack DataStore jars, and a harness that wanted models or an emulator would
# make this job depend on those. A harness joins the list when someone has measured it and written the number.
set -uo pipefail
ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
cd "$ROOT" || exit 2
# THE WHOLE LAYER RUNS, NOT TWO OF IT (2026-12-24). Until today this default was "persist voicenow": two of
# seventy-four harnesses executed their assertions on a push and the other seventy-two were only compiled, which
# made the harness layer a gate that reported a state it was not in. The list below is the measured one - every
# harness whose measured runtime is under 60 s, from the matrix taken on 0c382d67 (tools/verify's own run.sh as
# the unit, 63 harnesses, 891 s of work in total). Everything not named here runs in the NIGHTLY set, and a
# harness joins the push list only when someone has measured it and written the number down.
#
#   push     every harness measured under 60 s (63) plus persist (40 s, measured earlier), playerstress (16 s),
#            segmenter (13 s) and smartnumber (1 s) - about 16 minutes. Those three were "unmeasured" this morning;
#            they were measured on 2026-12-24 and the rule applied to them the moment there was a number.
#   nightly  the three that are genuinely slow, measured on 2026-12-24: fgquery 92 s, voicenow 100 s, piper more
#            than 140 s and not yet measured to the end (see the timeout note below).
#   retired  playtrace, removed 2026-12-24 in fdd432c8 with its reason written down. It stayed in this list after
#            its directory went, so a push run failed with "no tools/verify/playtrace/run.sh" - a red for a reason
#            that is not the app, which is the whole class this list exists to avoid. A retired harness leaves the
#            set in the same commit that removes it; this one did not, and the run found it.
#   NIGHTLY  ortreduced, moved here 2026-12-24 by main's call rather than left out: it BUILDS ONNX RUNTIME FROM
#            SOURCE with the Android NDK's own cmake, which this job does not install - so on a clean runner it fails
#            on its own prerequisite line and reads as a red about the app. It is not a slow harness, it is a bigger
#            job: the nightly is the set that may take an hour and is allowed to install what it needs, so it runs
#            there with the NDK available rather than being dropped. If the nightly's own job does not install the
#            NDK, that step goes in that workflow, not in this list.
#   held out registernatives, with its reason (2026-12-24): it reads the app's COMPILED classes from
#            app/build/intermediates and its native libeasyvoice.so, and its own header says what that means - "only a
#            Gradle build makes them; build.yml's gate does that". This job builds no app, so on a runner it exits 2
#            with "no compiled EasyVoiceTtsService.class" and reads as a red about the app. It is NOT skipped here:
#            it belongs where the building happens, and its own script names build.yml as that place. Wiring it into
#            build.yml is the integrator's file, so it is recorded here and asked for rather than done.
#   held out prefetch, with its reason written above: 27 known differences on a product question, not a gap
#   NOT RUN ttslatency, and it is out of both lists on purpose: it needs a real device or an emulator (its run.sh
#            exits 2 with "no device: connect a phone (adb devices) or boot an emulator"), and a runner has
#            neither. In NIGHTLY_SET it made the nightly exit 2 every night and mail a red that measured nothing,
#            and a red a person cannot act on is how the mail stops being read. It belongs to a DEVICE JOB - a
#            workflow with an emulator action or a self-hosted phone - and it is named here so it is not silently
#            orphaned. A skip that prints green would be worse than either list: it would claim coverage.
#   elsewhere voicecatalogue has its own workflow (it talks to the Hub for 193 files); it is not in either list
PUSH_SET="allscripts approute audioemit audiofocus autottslog chunkiso3 cld2tables coldstart corebytes devanagari enginefinder enginetest enginewait espeakunpack fuzzcore googleinit googlepick inappplayer invert isocache knownengines knownvoice langcodes langnames langstore langview latency localespans modegold modekeep modelfmt namesearch normalizer oldnew persist playerstress phoneroute piperfiles readers rebuild runjoin runlang scanmemory scanmerge scansched scanyield scriptfamily segmenter sender settingsread smartnumber sortkeys speakpipe speechtext streamsched toiso3 uilists unicode unicode2 usageaccess voicelist voicerows warmtables writequeue"
NIGHTLY_SET="fgquery piper voicenow ortreduced"
case "${EV_HARNESS_SET:-push}" in
  nightly) LIST=${EV_HARNESS_LIST:-$NIGHTLY_SET} ;;
  *)       LIST=${EV_HARNESS_LIST:-$PUSH_SET} ;;
esac
# THE TIMEOUT IS UNTESTED FOR ONE HARNESS AND THAT IS SAID HERE RATHER THAN ASSUMED (2026-12-24). fgquery (92 s)
# and voicenow (100 s) are well inside it. piper's own runtime is NOT known: sections 1-2 take it past 140 s here,
# and section 3 (the streaming split, seven voices, one of them a 63 MB model) could not be finished on the box
# this was measured on - it was killed for memory at 2 GB, which a runner does not have. So 1200 s is a figure
# nobody has read off a completed run of piper; when a nightly first runs it to the end, replace this sentence
# with the number.
TIMEOUT=${EV_RUN_TIMEOUT:-1200}
fail=0
ran=0
fails=()
# THE LIST IS PART OF THE RECORD (2026-12-24). A green run that does not say what it ran is a green that could
# be one harness or ten, and the next person extending the list has nothing to go on. So the SET it took, the
# COUNT it is about to run, the list itself and the per-harness timeout are printed whether it passes or fails.
started_all=$SECONDS
set_names=$(printf '%s\n' $LIST | grep -c . )
echo "harness run: set=${EV_HARNESS_SET:-push} count=${set_names} timeout=${TIMEOUT}s"
echo "harness list: $LIST"

# DID IT RUN AT ALL (2026-12-24). A harness that cannot build its own tools has NOT failed an assertion, and the
# two must not read the same: on the first full run a bootstrap miss reported as "FAIL run" would teach everyone
# that the gate is broken, which is how a gate stops being read. Checked once, before anything runs, because the
# cause is shared by every harness in the list.
KOTLINC_BIN=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
if [ ! -x "$KOTLINC_BIN" ]; then
  msg="the harnesses' own tools are not installed: $KOTLINC_BIN is missing (run tools/bootstrap.sh --harness-tools). Nothing ran; this is not a harness failure."
  echo "NOT RUN: $msg" >&2
  if [ -n "${GITHUB_ACTIONS:-}" ]; then echo "::error title=harness run: nothing ran::$msg"; fi
  exit 2
fi
for h in $LIST; do
  r="tools/verify/$h/run.sh"
  if [ ! -f "$r" ]; then
    fail=1; fails+=("$h: no tools/verify/$h/run.sh")
    echo "FAIL missing  $h (no $r)"
    continue
  fi
  ran=$((ran + 1))
  started=$SECONDS
  if out=$(timeout "$TIMEOUT" bash "$r" 2>&1); then
    echo "ok           $h in $((SECONDS - started))s: $(printf '%s\n' "$out" | tail -1)"
  else
    code=$?
    fail=1
    if [ "$code" -eq 124 ]; then
      fails+=("$h: did not finish inside ${TIMEOUT}s")
      echo "FAIL timeout $h (${TIMEOUT}s)"
    else
      # THE HARNESS'S OWN VERDICT LINE, NOT THE FIRST LINE THAT HAPPENS TO SAY FAIL (2026-12-24). A harness with a
      # negative control prints FAIL lines on a GREEN run - that is the control proving itself - and quoting the
      # first one told a reader nothing: audioemit's annotation read "negative declare16000 failed as it must:" as
      # though that were the failure. So a harness states its own verdict on one line, prefixed HARNESS VERDICT:,
      # and this quotes that line. A harness that fails without one is reported as having said nothing, which is
      # itself the finding rather than a guess from its text.
      why=$(printf '%s\n' "$out" | grep -m1 '^HARNESS VERDICT:' || true)
      if [ -z "$why" ]; then
        # A HARNESS THAT DIES STILL SAYS WHY (2026-12-24). "It printed no verdict" is a finding, but on its own it
        # is the END of the finding, and the crash text that would explain it sits in the job log, which nobody can
        # read without a token. So quote the harness's own last words and its exit status, and label them as its
        # last line rather than as its verdict: the distinction above stays visible, and a reader gets the reason.
        # piper's first nightly red read "printed no HARNESS VERDICT line" while the cause was in the output the
        # whole time - the same shape as a check that fails without naming what it checked.
        last=$(printf '%s\n' "$out" | grep -v '^[[:space:]]*$' | tail -1 | tr -d '\r')
        why="(no HARNESS VERDICT line; exit $code; its last line: ${last:-(nothing)})"
      fi
      # DID NOT RUN IS NOT DID NOT PASS (2026-12-24), DECIDED BY MECHANISM RATHER THAN BY WORDS. This first
      # classified by grepping the output for "did not compile" and friends, which is the same defect as every
      # source check we removed today: a genuine assertion failure that mentions a missing file would have been
      # reported as infrastructure, and a build failure that words itself differently as a real red. So ask the
      # question directly - every run.sh already stops after its build under EV_COMPILE_ONLY=1, which is exactly
      # what the compile job uses. Build fails: nothing was measured. Build passes and the run still fails: the
      # assertion failed. It costs nothing on a green run because it only runs when something is already red, and
      # its result goes into the annotation so the label is evidence rather than a verdict.
      build_out=$(EV_COMPILE_ONLY=1 timeout "$TIMEOUT" bash "$r" 2>&1)
      build_rc=$?
      if [ "$build_rc" -ne 0 ]; then
        fails+=("$h: DID NOT RUN (its own build failed, so nothing was measured): $why")
        echo "NOT RUN      $h after $((SECONDS - started))s: its build failed"
        printf '%s\n' "$build_out" | tail -5
      else
        fails+=("$h: FAILED (assertion; it built, then failed): $why")
        echo "FAIL run     $h after $((SECONDS - started))s"
      fi
      printf '%s\n' "$out" | tail -20
    fi
  fi
done
# A LIST THAT MATCHES NOTHING MUST FAIL: a typo in the list would otherwise read as a green job that ran nothing.
if [ "$ran" -eq 0 ]; then
  echo "nothing ran: the list matched no harness, which is a failure and not a pass" >&2
  exit 1
fi
summary="$((ran - ${#fails[@]})) of $ran harnesses ran green in $((SECONDS - started_all))s"
echo "$summary: $LIST"
# THE COUNT GOES INTO THE ANNOTATION, ON EVERY RUN, PASS OR FAIL (2026-12-24). Two runs of this job were read as
# "63 of 64 green" and "one red" from an annotation that lists failures only, and the difference between that and
# the truth could not be settled without the log, which needs a token nobody here has. A summary line in the
# annotation is a number anyone can read without asking.
if [ -n "${GITHUB_ACTIONS:-}" ]; then
  echo "::notice title=harness run: $summary::$summary (set=${EV_HARNESS_SET:-push}, timeout=${TIMEOUT}s)"
fi
if [ "$fail" != 0 ]; then
  # ONE ANNOTATION PER HARNESS, NOT ONE CONCATENATED MESSAGE. The old form joined every failure into a single
  # message and cut it at 3500 characters, so a run with enough reds would have silently lost the tail of the
  # list - and a truncated list of failures reads exactly like a shorter list of failures.
  if [ -n "${GITHUB_ACTIONS:-}" ]; then
    for f in "${fails[@]}"; do
      echo "::error title=harness run: $summary::$f"
    done
  fi
  exit 1
fi
