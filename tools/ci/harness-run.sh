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
#   push     every harness measured under 60 s (63) plus persist (40 s, measured earlier) - about 15 minutes
#   nightly  the slow and the unmeasured: fgquery 76 s, piper 96 s, voicenow 77 s, and the ones with no measured
#            runtime yet (playerstress, segmenter, smartnumber, ttslatency), because an unmeasured harness on the
#            push list is how a 20-minute job becomes an hour nobody watches
#   held out prefetch, with its reason written above: 27 known differences on a product question, not a gap
#   elsewhere voicecatalogue has its own workflow (it talks to the Hub for 193 files); it is not in either list
PUSH_SET="allscripts approute audioemit audiofocus autottslog chunkiso3 cld2tables coldstart corebytes devanagari enginefinder enginetest enginewait espeakunpack fuzzcore googleinit googlepick inappplayer invert isocache knownengines knownvoice langcodes langnames langstore langview latency localespans modegold modekeep modelfmt namesearch normalizer oldnew ortreduced persist phoneroute piperfiles playtrace readers rebuild registernatives runjoin runlang scanmemory scanmerge scansched scanyield scriptfamily sender settingsread sortkeys speakpipe speechtext streamsched toiso3 uilists unicode unicode2 usageaccess voicelist voicerows warmtables writequeue"
NIGHTLY_SET="fgquery piper voicenow playerstress segmenter smartnumber ttslatency"
case "${EV_HARNESS_SET:-push}" in
  nightly) LIST=${EV_HARNESS_LIST:-$NIGHTLY_SET} ;;
  *)       LIST=${EV_HARNESS_LIST:-$PUSH_SET} ;;
esac
TIMEOUT=${EV_RUN_TIMEOUT:-1200}
fail=0
ran=0
fails=()
# THE LIST IS PART OF THE RECORD (2026-12-24). A green run that does not say what it ran is a green that could
# be one harness or ten, and the next person extending the list has nothing to go on. So the list, the
# per-harness timeout and each harness's own time are printed whether the job passes or fails.
started_all=$SECONDS
echo "harness run: $LIST (per-harness timeout ${TIMEOUT}s)"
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
      # the line that says why, not the harness's own noise - the same rule the compile gate follows
      why=$(printf '%s\n' "$out" | grep -m1 -E 'FAIL|DIFF|differ [1-9]|Error:|Exception|did not compile' ||
            printf '%s\n' "$out" | grep -v '^[[:space:]]*$' | tail -1)
      fails+=("$h: $why")
      echo "FAIL run     $h after $((SECONDS - started))s"
      printf '%s\n' "$out" | tail -20
    fi
  fi
done
# A LIST THAT MATCHES NOTHING MUST FAIL: a typo in the list would otherwise read as a green job that ran nothing.
if [ "$ran" -eq 0 ]; then
  echo "nothing ran: the list matched no harness, which is a failure and not a pass" >&2
  exit 1
fi
echo "$((ran - ${#fails[@]})) of $ran harnesses ran green in $((SECONDS - started_all))s: $LIST"
if [ "$fail" != 0 ]; then
  if [ -n "${GITHUB_ACTIONS:-}" ]; then
    msg=""
    for f in "${fails[@]}"; do msg="${msg:+$msg$'\n'}$f"; done
    echo "::error title=harness run: ${#fails[@]} of $ran did not pass::$(printf '%s' "$msg" | head -c 3500)"
  fi
  exit 1
fi
