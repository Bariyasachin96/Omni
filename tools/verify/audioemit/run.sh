#!/usr/bin/env bash
# WHAT THE APP EMITS, MEASURED: the REAL InAppPlayer.kt of the working tree, on a
# platform that records the format of the track it builds, the rate it is playing
# at, and every frame written to it (Driver.kt), fed signals whose pitch is known
# to the hertz (audio.py).
#
# The owner's complaint (Telegram, 2026-12-22): a check that "optimises to about
# 16 kbps" when the TTS reaches the service directly, and the pitch goes low. This
# harness answers it with numbers instead of a reading of the code:
#   * every voice's samples leave the app at the VOICE's own rate (16,000,
#     22,050, 24,000), mono, ENCODING_PCM_16BIT, unchanged, tail intact, no
#     clipping introduced;
#   * the pitch of the emitted stream, measured at the rate the app declared, is
#     the source's own pitch (ratio 1.000, 0.000 semitones);
#   * ONE TRACK, TWO VOICES: the 16,000 Hz voice builds the track, a 22,050 Hz
#     voice plays on it (setPlaybackRate moves the data rate) and a PlaybackParams
#     write follows; the second voice's pitch is still its own.
#
# WHAT THAT LAST LINE IS WORTH. The run proves the APP is right under the model
# the fake implements. The fake cannot check AOSP for itself, and nothing in this
# tree can: the model is AOSP's, read at AudioTrack.cpp:1200 (setPlaybackRate ->
# setSampleRate sets mSampleRate) and :1325 (a PlaybackParams write re-reads
# mSampleRate, not the rate the track was created with), and Driver.kt's
# PlaybackParams behaves that way because it was written from that reading. A
# phone that does something else would show it here as a pitch the app did not
# ask for, but this harness alone does not settle what a phone does.
#
# The two negatives run on EVERY invocation and must FAIL, which is the harness
# proving it can catch the bugs it exists for:
#   declare16000   a fixed start(16000, ENCODING_PCM_16BIT, 1) applied to a
#                  22,050 Hz voice: 0.726 of its pitch, -5.54 semitones
#   paramsreset    a PlaybackParams write that puts the track back to the rate it
#                  was CREATED with: the same drop on the reused track
#
#   run.sh                 both Android 12+ (setStartThresholdInFrames) and 11
#   EV_NEG=<name>          the run must FAIL
#   EV_COMPILE_ONLY=1      build the driver and stop, for the compile gate
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-audioemit${EV_NEG:+-$EV_NEG}
rm -rf "$WORK"; mkdir -p "$WORK"
[ -x "$KOTLINC" ] || { echo "audioemit: kotlinc missing (tools/bootstrap.sh fetches it into tools/.cache)"; exit 1; }

python3 -I "$HERE/audio.py" fixtures "$WORK/fixtures" > "$WORK/manifest.tsv"
cat "$WORK/manifest.tsv"

# the player itself, lifted: package and imports dropped, everything else as it ships
SRC=$ROOT/app/src/main/java/com/sachinbaria/easyvoice/InAppPlayer.kt
python3 - "$SRC" "$WORK/Player.kt" <<'EOF'
import re, sys
t = open(sys.argv[1], encoding="utf-8").read()
t = re.sub(r"(?m)^(package|import) .*\n", "", t)
open(sys.argv[2], "w", encoding="utf-8").write(t)
EOF
cat "$WORK/Player.kt" "$HERE/Driver.kt" > "$WORK/Check.kt"
# THE APP'S OWN SynthTrace IS COMPILED IN, NOT FAKED (2026-12-23). The producer's change gives
# PiperEngine and the service a SynthTrace that records where a request's time goes; the lifted code
# calls SynthTrace.at/span/note, so this harness needs the object to exist. It is plain Kotlin -- its only
# import is java.util.concurrent.ConcurrentHashMap and its only app reference is the logger -- so the real
# file is compiled in beside the lifted code instead of a stand-in that would have to be kept in step by
# hand. The trace is off unless something sets SynthTrace.on, so nothing here changes what is measured.
# THE APP'S SynthTrace IS COMPILED IN, NOT FAKED, AND ITS PACKAGE LINE GOES (2026-12-23). The producer's
# change gives PiperEngine and the service a SynthTrace that records where a request's time goes, and the
# lifted code calls SynthTrace.at/span/note. It is plain Kotlin -- one import, java.util.concurrent
# .ConcurrentHashMap -- so the real file is compiled in beside the lift rather than a stand-in kept in step
# by hand. The package line is stripped from the copy because this harness compiles in the default package:
# with it, the object lands in com.sachinbaria.easyvoice and the lift cannot see it. tools/verify/runlang's
# gen.py strips the same line from IsoCodes for the same reason.
"$KOTLINC" -nowarn -Xallow-pre-17-runtime-jdk "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v '^warning' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# THE COMPILE GATE STOPS HERE (tools/check builds every harness with this set).
# Without it the gate would run the whole measurement -- the fixture generator,
# four java runs, the pitch comparison -- and a measurement failure would read as
# a compile failure.
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

# run <sdk> [neg]: 0 the measurement passed, 1 it failed on the numbers, 2 the
# driver itself failed (a crash, a missing manifest) -- and those must never be
# mistaken for each other, because a crashed driver that fell through to the
# measurement would fail for the wrong reason and read as the bug being caught.
run() {
  local sdk=$1 neg=${2:-} st=0
  java -jar "$WORK/check.jar" "$WORK/manifest.tsv" "$WORK" "$sdk" "$neg" > /dev/null || st=$?
  if [ "$st" -ne 0 ]; then
    echo "audioemit: the driver failed (exit $st)${neg:+ on $neg} -- nothing was measured"
    return 2
  fi
  echo "--- Android API $sdk${neg:+ ($neg)}"
  # WHICH CASE FAILED, NOT ONLY THAT THE MEASUREMENT DID (2026-12-25). The verdict carried the controls' counts and the
  # number of APIs that failed, so a red read "failedApis=2" and nothing about which measurement was wrong - and the case
  # names sat in a log nobody without a token can read. audio.py prints one "  <case>: <what is wrong>" line per
  # failure; those names are collected here and stated on their own line, which tools/ci/harness-run.sh quotes.
  local log="$WORK/measure-$sdk${neg:+-$neg}.log"
  # NOT -I, AND THE REASON IS MEASURED (2026-12-25, runs 51705465241 and 51708027463). audio.py ran isolated so it
  # could not pick up a numpy from the user site; the runner's pip installs into a place an isolated interpreter does
  # not look, so the measurement reported "needs numpy" while the install had succeeded - two answers from one
  # environment. Two attempts to make the install visible to -I failed on the runner (the isolated sys.path it printed
  # has no user site and no writable target that pip reaches), so the honest fix is the other side: the measurement
  # runs the interpreter the install actually feeds, and the check above asks the same one. 162's principle - check and
  # measurement must ask the same interpreter - is kept; only the mode changed.
  python3 "$HERE/audio.py" measure "$WORK/fixtures" "$WORK/emit${neg:+-$neg}.json" "$WORK/out" > "$log" 2>&1
  local st=$?
  cat "$log"
  if [ "$st" -ne 0 ]; then
    # TWO SPACES, AND IT IS audio.py THAT DECIDES THAT: it prints each failure as print("  " + f), so the
    # case name sits two spaces in (audio.py:251). Measured on this tree 2026-12-25: with four spaces the
    # extraction returned nothing at all on the declare16000 negative - a check that cannot see its subject
    # passing silently, which is the defect this line exists to remove. If audio.py's indent ever changes,
    # this stops matching, so the no-names branch below says so out loud instead of printing nothing.
    local names
    names=$(grep -E '^  [A-Za-z0-9_.-]+:' "$log" | sed 's/^  //; s/:.*//' | sort -u | tr '\n' ',' | sed 's/,$//')
    if [ -z "$names" ]; then
      # AND WHEN NOTHING IS NAMED, SAY WHAT THE LOG'S LAST LINE WAS (2026-12-25, run 51660104995). The fallback above was
      # right to refuse to print nothing, but on the runner it printed "(none named...)" and stopped there, so the red said
      # the measurement failed in a way that named no case and gave no reason - the same silence one layer along. A failure
      # that names no case is a failure before the comparison (a crash, a missing fixture, an environment fault), and its
      # last line is where that shows.
      local tail_line
      tail_line=$(grep -v '^[[:space:]]*$' "$log" | tail -1 | cut -c1-300)
      echo "HARNESS CASES: audioemit api$sdk${neg:+ ($neg)}: (none named - its failures printed nothing this pattern reads; its last line: ${tail_line:-(nothing)})"
    else
      echo "HARNESS CASES: audioemit api$sdk${neg:+ ($neg)}: $names"
    fi
  fi
  return $st
}

# A MISSING MEASUREMENT PACKAGE IS NOT A BROKEN APP (2026-12-24). audio.py measures the produced audio with numpy.
# On a runner without it the measurement exits with "needs numpy", which counted as status=1 - a red about the app
# for a package tools/ci/harness-inputs.sh installs. It is still a red, because nothing was measured, but it is
# NAMED as cannot-see with the reason instead of looking like a difference in the app's audio.
# THE CHECK AND THE MEASUREMENT MUST ASK THE SAME INTERPRETER (2026-12-25, run 51664134087). The measurement runs
# audio.py under `python3 -I` - isolated: no user site-packages, no PYTHONPATH - and this check ran plain python3 and
# found numpy, so the harness reported cannot-see=0 and then the measurement died saying it needed numpy. Two answers
# from one environment, and the wrong one was believed. Same flags now, and the message below says where it looked.
numpy_missing=0
python3 -c 'import numpy' >/dev/null 2>&1 || numpy_missing=1

status=0
if [ -n "${EV_NEG:-}" ]; then
  st=0; run 31 "$EV_NEG" || st=$?
  [ "$st" -eq 0 ] || status=1
  exit $status
fi

# WHICH API FAILED, IN THE VERDICT (2026-12-24). The verdict used to carry the controls' counts and nothing about
# the assertion that failed, so a red read "negatives-caught=2 not-applicable=0 cannot-see=0" - all controls fine,
# no clue which measurement was wrong - and the failing SDK's name sat in a log nobody without a token can read.
failedapis=0; failednames=""
for sdk in 31 30; do
  st=0; run "$sdk" || st=$?
  [ "$st" -eq 0 ] || { status=1; failedapis=$((failedapis + 1)); failednames="$failednames api$sdk"; }
done

# the harness has teeth only if these fail. paramsreset is a bug about a REUSED
# track: a tree that gives a voice of another rate its own track cannot have it,
# and the negative then has nothing to fire on -- said, not counted as a pass.
# A QUESTION ABOUT THE TREE, ASKED OF THE RUN THAT DID NOT CHANGE IT (2026-12-24). This read the MUTATED run's own
# JSON, so a mutation that did its job erased the very case the excuse is about: paramsreset resets dataRate to
# createdRate, the reader then saw no case with the two rates apart, and answered "not applicable" - an excuse that
# cannot be wrong, in the one place a dead control would hide. It reads the plain run now (written by `run 31`
# before the negatives), and a missing file is its own answer: with no unmutated run there is no evidence either
# way, and "not applicable" is a claim about evidence.
reuses() {
  python3 -I - "$WORK/emit.json" <<'PY'
import json, os, sys
p = sys.argv[1]
if not os.path.exists(p):
    print("missing")
    raise SystemExit
d = json.load(open(p))
print("yes" if any(i.get("tracks") == 1 and i["dataRate"] != i["createdRate"]
                   for c in d if "items" in c for i in c["items"]) else "no")
PY
}
caught=0; notapplicable=0; cannotsee=0
if [ "$numpy_missing" = 1 ]; then
  cannotsee=$((cannotsee + 1)); status=1
  echo "audioemit: cannot see the measurement: numpy is not importable under 'python3 -I', which is how audio.py is run (tools/ci/harness-inputs.sh installs it). Interpreter: $(command -v python3); isolated sys.path: $(python3 -I -c 'import sys; print(" ".join(sys.path))' 2>/dev/null)"
fi
# EV_SKIP_CONTROLS=1: THE CONTROLS NEVER RUN, which is what a measurement that did not happen looks like from the
# verdict's side. The CANNOT SEE guard below is what has to notice (2026-12-25). NOT EV_NEG: this harness already uses
# EV_NEG for its own mutation names and exits on any value of it (:141-146), so a negative written with EV_NEG never
# reaches the guard - the first cut of this did exactly that and reported nothing.
if [ "${EV_SKIP_CONTROLS:-0}" != 1 ]; then
for neg in declare16000 paramsreset; do
  st=0; run 31 "$neg" > "$WORK/neg-$neg.log" 2>&1 || st=$?
  case "$st" in
    0)
      if [ "$neg" = paramsreset ] && [ "$(reuses "$neg")" = no ]; then
        notapplicable=$((notapplicable + 1))
        echo "negative paramsreset: this tree reuses no track for another rate, so the bug it models cannot exist here"
      elif [ "$neg" = paramsreset ] && [ "$(reuses "$neg")" = missing ]; then
        # NO PLAIN RUN, NO EXCUSE. Without the unmutated run there is nothing to say whether the case exists, and
        # reading a missing file as "no such case" is how a control stops being a control without anyone noticing.
        cannotsee=$((cannotsee + 1))
        echo "NEGATIVE paramsreset PASSED and the plain run's measurement is missing ($WORK/emit.json), so there is nothing to say the case it models exists: cannot see"
        status=1
      else
        cannotsee=$((cannotsee + 1))
        echo "NEGATIVE $neg PASSED: the harness cannot see this bug"
        status=1
      fi ;;
    1)
      caught=$((caught + 1))
      echo "negative $neg failed as it must:"
      # A GREP THAT FINDS NOTHING MUST NOT END THE HARNESS (2026-12-24). Under `set -euo pipefail` this pipeline's
      # status is grep's, and grep exits 1 when it matches nothing - so a negative whose log happened to print no
      # indented line and no FAIL killed the script HERE, between printing "failed as it must:" and the verdict. That
      # is exactly what CI showed: the last line of the run was "negative declare16000 failed as it must:" and no
      # verdict followed. Locally the same negative printed lines, grep matched, and the script lived - which is why
      # this never reproduced here. The listing is decoration; its absence is not a failure.
      grep -E '^(  |FAIL)' "$WORK/neg-$neg.log" | sed 's/^/  /' || true ;;
    *)
      echo "NEGATIVE $neg: THE HARNESS ITSELF FAILED (exit $st), not the bug it models -- see $WORK/neg-$neg.log"
      sed -n '1,6p' "$WORK/neg-$neg.log" | sed 's/^/  /'
      status=1 ;;
  esac
done
fi
# THE VERDICT, ON ONE LINE, AND LAST (2026-12-24). Everything above prints FAIL lines ON A GREEN RUN, because a
# negative control proves itself by failing: the run's own CI annotation quoted "negative declare16000 failed as
# it must:" as if it were the failure, and told the reader nothing. So the harness states its own verdict, on one
# line, in a form a machine can find: tools/ci/harness-run.sh quotes THIS line and nothing else.
[ -z "$failednames" ] || echo "audioemit: the measurement failed on:$failednames"
# CANNOT SEE (2026-12-25). A PASS with caught=0 says no control ever caught anything - every control was either
# not-applicable or never ran - and "negatives-caught=0 failedApis=0 PASS" is what a run that measured nothing looks like
# from the verdict's side. The guard refuses the verdict instead of reporting an absence as a pass.
if [ "$status" -eq 0 ] && [ "$caught" -eq 0 ]; then
  echo "CANNOT SEE: no control caught anything (not-applicable=$notapplicable, cannot-see=$cannotsee), so nothing above measured anything"
  exit 1
fi
if [ "$status" -eq 0 ]; then
  echo "HARNESS VERDICT: PASS audioemit negatives-caught=$caught not-applicable=$notapplicable failedApis=$failedapis"
else
  echo "HARNESS VERDICT: FAIL audioemit negatives-caught=$caught not-applicable=$notapplicable cannot-see=$cannotsee failedApis=$failedapis"
fi
exit $status
