#!/usr/bin/env bash
# THE AUDIO FOCUS THIS APP TAKES FOR ITS OWN SOUND (owner, 2026-12-22: the
# engine must behave like a proper Android engine -- a call or another app must
# not be talked over, and the sound must come back afterwards).
#
# The REAL AudioFocus.kt of the working tree runs on a model of AOSP's focus
# stack (Fakes.kt): the sample ducks, pauses for a call and plays on; the Test
# sentence stops for a call and is said again from its start; a permanent loss
# ends both; every ending gives the audio back. Then the same objects go through
# random histories judged by invariants (no leaked request, no second request
# while one stands, nothing said into another screen, nothing said that was never
# asked for).
#
#   run.sh                 tree: ALL PASS
#   EV_NEG=<name>          breaks the tree's copy; must FAIL:
#                          noabandon  (the audio is never given back)
#                          noduck     (another app's prompt does not lower it)
#                          noresume   (a paused sample does not play on)
#                          gain       (asks for a permanent GAIN, the AutoTTS defect)
#                          nospeech   (a cut sentence is not said again)
#                          nostop     (a call does not stop the sentence)
#                          nonoisy    (the output leaves and the sample plays on)
#   EV_HISTORIES           size (default 20000)
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
N=${EV_HISTORIES:-20000}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-audiofocus${EV_NEG:+-$EV_NEG}
rm -rf "$WORK"; mkdir -p "$WORK"
SRC=app/src/main/java/com/sachinbaria/easyvoice/AudioFocus.kt
python3 - "$ROOT/$SRC" "$WORK/AudioFocus.kt" "${EV_NEG:-}" <<'PY'
import os, re, sys
src, out, neg = sys.argv[1:4]
t = open(src, encoding="utf-8").read()
t = re.sub(r"(?m)^(package|import) .*\n", "", t)
before = t
if neg == "noabandon":
    # the audio is asked for and never given back
    t = t.replace("    fun abandon() {\n        if (!asked) return", "    fun abandon() {\n        if (true) return", 1)
elif neg == "noduck":
    # another app's prompt does not lower the sample
    t = t.replace("override fun onDuck() { sound()?.setVolume(DUCKED) }", "override fun onDuck() { }", 1)
elif neg == "noresume":
    # a paused sample stays paused when the audio comes back
    t = t.replace("                paused = false\n                s.resume()", "                paused = false", 1)
elif neg == "gain":
    # the permanent request AutoTTS made: music stops for good
    t = t.replace("AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)",
                  "AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)", 1)
elif neg == "nospeech":
    # a sentence a call cut is never said again
    t = t.replace("            if (!inFront() || text.isEmpty()) return\n            say(text)",
                  "            if (!inFront() || text.isEmpty()) return", 1)
elif neg == "nonoisy":
    # the output leaves and the sample plays on into the room
    t = t.replace("        fun noisy() {\n            paused = false\n            sound()?.end()\n        }",
                  "        fun noisy() {\n            paused = false\n        }", 1)
elif neg == "nostop":
    # a call does not stop the sentence
    t = t.replace("            speaking = false\n            cut = last\n            stop()",
                  "            speaking = false\n            cut = last", 1)
elif neg:
    sys.exit("unknown EV_NEG " + neg)
# THE LIFT RECORDS WHICH ENTRY POINT STOPPED THE SENTENCE (2026-12-31). Sentence.onPause and Sentence.ended both call
# the same stop(), so from the fake the two are identical - and a driver that keeps its own copy of the app's `speaking`
# bit would be a second model of the app, which is the fault this lane exists to remove. So the lifted copy says it:
# a flag the harness owns is set immediately before the pause path's stop() and cleared before the end path's. The app
# file is untouched; what changes is the copy the harness compiles, which is already rewritten here for every break.
MARK_PAUSE = "            cut = last\n            stop()"
MARK_END = "            cut = null\n            last = null\n            stop()"
if MARK_PAUSE not in t or MARK_END not in t:
    sys.exit("the lift could not find the pause and end paths of Sentence - the marker would control nothing")
t = t.replace(MARK_PAUSE, "            cut = last\n            pausedStop = true\n            stop()", 1)
t = t.replace(MARK_END, "            cut = null\n            last = null\n            pausedStop = false\n            stop()", 1)
t = "// WHICH PATH STOPPED THE SENTENCE, recorded by the lift (tools/verify/audiofocus/run.sh).\nvar pausedStop = false\n" + t
if neg and t == before: sys.exit("EV_NEG " + neg + " changed nothing")
# THE PAIR'S ONE OWNER, LIFTED BESIDE THE FOCUS CODE (2026-12-30). AppSpeech lived at the bottom of AudioFocus.kt and
# 0157b deleted it, so this lift stopped carrying the pair while Driver.kt still named it - eleven unresolved
# references and a harness that did not build. SpeechRoute is the owner now, lifted whole rather than stubbed: a
# stand-in here would be a second definition of the pair inside the harness that judges which pair the app asked for.
rt = open(os.path.join(os.path.dirname(src), "SpeechRoute.kt"), encoding="utf-8").read()
m = re.search(r"^object SpeechRoute \{", rt, re.M)
if not m: sys.exit("no object SpeechRoute next to " + src)
def _blk(t, start):
    j = t.index("{", start); depth = 0
    while True:
        c = t[j]
        if c == "{": depth += 1
        elif c == "}":
            depth -= 1
            if depth == 0: return t[start:j+1]
        elif c == '"':
            j += 1
            while t[j] != '"':
                if t[j] == "\\": j += 1
                j += 1
        j += 1
t = t + "\n" + _blk(rt, m.start()).replace("android.media.AudioAttributes", "AudioAttributes") + "\n"
open(out, "w", encoding="utf-8").write(t)
PY
cp "$HERE/Fakes.kt" "$HERE/Driver.kt" "$WORK/"
"$KOTLINC" -nowarn "$WORK/Fakes.kt" "$WORK/AudioFocus.kt" "$WORK/Driver.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v '^warning' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
set +e
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -jar "$WORK/check.jar" "$N" 2>&1 | grep -v JAVA_TOOL | grep -v _JAVA_OPTIONS | tee "$WORK/out.txt"
rc=${PIPESTATUS[0]}
set -e
res=$(grep '^RESULT' "$WORK/out.txt" || true)
[ -n "$res" ] || { echo "the run printed no RESULT"; exit 1; }
val() { printf '%s\n' "$res" | sed -n "s/.* $1=\([0-9-]*\).*/\1/p"; }
fail=""
# `notresumed` AND `notresaid` ARE BACK, AND THEY COUNT NOW (2026-12-31). They were deleted with `stale` when 0222 found
# all three uncounted; these two are the random-history cases, written on a fact the lift records - which path of
# Sentence called stop(), set by the marker above - rather than on a counter left standing. Each has a break that makes
# it go red by name: EV_NEG=nospeech gives notresaid=539 and EV_NEG=noresume gives notresumed=466 on this tree.
# `stale` STAYS GONE, deliberately: this model cannot deliver a callback into an abandoned sound, so a zero there would
# not be a measurement - the reason is written where the counter was.
for k in leaked doubleask overduck notresumed notresaid saidaway unasked wronggain wrongattrs fails; do
  [ "$(val $k)" = 0 ] || fail="$fail $k=$(val $k);"
done
[ "$(val paused)" != 0 ] || fail="$fail no-history-ever-paused-a-sound;"
[ "$(val stopped)" != 0 ] || fail="$fail no-history-ever-stopped-a-sentence;"
[ "$(val ends)" != 0 ] || fail="$fail no-history-ever-ended-a-sample;"
if [ -n "${EV_NEG:-}" ]; then
  # A NEGATIVE RUN ENDS NONZERO WHEN THE BUG IS CAUGHT (2026-12-31). This block used to do the opposite - exit 0 when the
  # harness saw the break, 1 when it did not - and every other harness in tools/ci/harness-run.sh's NEGATIVES list does
  # what the list expects: the harness FAILS against broken code, so the exit code is nonzero. harness-run.sh reads the
  # EXIT CODE, so audiofocus's two entries were reported as "the negative PASSED, so nothing shows this harness still
  # catches a noresume break" on a tree where EV_NEG=noresume gave notresumed=466. The convention here is the list's now.
  if [ -z "$fail" ]; then echo "EV_NEG=$EV_NEG PASSED -- the harness does not see this bug"; exit 0; fi
  echo "EV_NEG=$EV_NEG breaks it as it should (nonzero because the harness failed against broken code):$fail"
  # AND IT SAYS SO IN THE SHAPE THE GATE READS (2026-12-31). harness-run.sh does not judge a negative by its exit code
  # alone - a break that never applied also exits nonzero - it looks for a line starting `HARNESS VERDICT: FAIL`, which is
  # how speakpipe's heldwait reports itself. The figure in it is $fail, whatever this run measured, not a number written
  # down from another one.
  echo "HARNESS VERDICT: FAIL audiofocus-$EV_NEG: the break was put in and the harness failed against it:$fail"
  exit 1
fi
if [ -n "$fail" ]; then echo "FAILED:$fail"; exit 1; fi
[ "$rc" = 0 ] || { echo "the run exited $rc"; exit 1; }
echo "ALL PASS"
