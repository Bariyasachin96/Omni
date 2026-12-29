#!/usr/bin/env bash
# The Piper player (owner, 2026-12-08): the REAL InAppPlayer.kt of the working
# tree, and of a ref (default HEAD) as OldInAppPlayer, on an AOSP-shaped
# AudioTrack and one virtual clock (Fakes.kt), driven by Driver.kt.
#   run.sh [old-ref] [scenarios]        EV_NEG=<name> breaks the tree's player on purpose
# The old side is the player from before held chunks (c6fd349, 2026-12-08):
# Driver.kt's OldP implements THAT Item interface, so the default is c6fd349~1.
# (Until 2026-12-16 the default was HEAD, which stopped compiling the day HEAD
# had the held chunks too: a harness gone dark, found by the battery run.)
set -euo pipefail
REF=${1:-c6fd349~1}
N=${2:-20000}
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-inappplayer${EV_NEG:+-$EV_NEG}
rm -rf "$WORK"; mkdir -p "$WORK"
SRC=app/src/main/java/com/sachinbaria/easyvoice/InAppPlayer.kt
python3 - "$ROOT/$SRC" "$WORK/New.kt" "${EV_NEG:-}" <<'EOF'
import re, sys
src, out, neg = sys.argv[1:4]
t = open(src, encoding="utf-8").read()
t = re.sub(r"(?m)^(package|import) .*\n", "", t)
# A REPLACEMENT THAT DOES NOT APPLY MUST FAIL, AND SAY WHICH ONE (2026-12-24). str.replace
# returns the string unchanged when its pattern is gone, so a harness that builds its subject by
# replacement silently stops building anything the moment a line is renamed or deleted - and then
# compiles, runs, and goes green on values it never controlled. Every mutation below goes through
# sub(), so a pattern that stops matching is a named failure instead of a quiet one. The negative
# guard below (`changed nothing`) stays as the second net.
def sub(text, old, new):
    if old not in text:
        sys.exit("replacement did not apply: " + old.strip().splitlines()[0][:80])
    return text.replace(old, new, 1)
# NO CLOCK IS INJECTED ANY MORE (2026-12-24). The player's per-chunk measurement record went
# with the logging layer, and its clock (nowNs) lost its last caller with it, so both are
# deleted: there is no time left for this harness to drive. What it asserts now is what it
# always asserted about the sound - the frames heard per chunk and their first and last moment,
# the order, the silence - which the fake track records from the writes themselves rather than
# from the player's own numbers.
before = t
if neg == "noheld":
    # a held chunk plays as soon as its sound is made
    t = sub(t, "if (!next.item.released) return", "", 1)
elif neg == "nocancel":
    # a take-back is not heeded: the chunk is neither dropped nor taken for dead
    t = sub(t, "            if (playing === item) dropTrackContent()\n            waiting.removeAll { it.item === item }\n", "", 1)
    t = sub(t, "private fun dead(item: Item) = stopped(item.order) || item.cancelled", "private fun dead(item: Item) = stopped(item.order)", 1)
elif neg == "nofailflush":
    # a failed chunk's sound goes on
    # THE MUTATION IS THE SAME ONE (2026-12-24): the failed chunk's sound goes on. It names the two
    # lines it removes from failed() rather than three, because reportTrace went with the logging
    # layer; sub()'s guard is what says so if this pattern ever stops matching.
    t = sub(t, "        if (playing === item) dropTrackContent()\n        forget(item)\n        item.listener.onError(item.id, code)", "        forget(item)\n        item.listener.onError(item.id, code)")
elif neg == "nobroken":
    # the rest of a chunk whose playback failed is played after all
    # THE GUARD GREW A BODY (2026-12-24): it now also un-counts the frames it refuses, so the one-line removal this
    # used to do matched nothing and the control had stopped controlling (the guard below is what said so).
    t = sub(t, "        if (item in broken) { queued(-pcm.size.toLong()); return }\n", "", 1)
elif neg == "pad31":
    # silence added on Android 12 too: the fill is no longer kept below S, it happens everywhere
    t = sub(t, "if (playFrames < capacity && Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {",
                  "if (playFrames < capacity) {", 1)
elif neg == "norate":
    # a voice of ANOTHER RATE keeps the track it finds: the pair check is what trackFor makes its decision on now
    # (2026-12-24 - the old mutation named setPlaybackRate, which this player no longer calls)
    t = sub(t, "trackRate == rate && trackAttributes == attributes", "true", 1)
elif neg == "sametrack":
    # a track is remade for a pair it already has: the churn the old count cap was reaching for
    t = sub(t, "trackRate == rate && trackAttributes == attributes", "false", 1)
elif neg == "nopoke":
    # a held chunk let play is not started: the player is not woken
    t = sub(t, "fun poke() { playHandler.post { startNext() } }", "fun poke() { }", 1)
elif neg:
    sys.exit("unknown EV_NEG " + neg)
if neg and t == before: sys.exit("EV_NEG " + neg + " changed nothing")
open(out, "w", encoding="utf-8").write(t)
EOF
git -C "$ROOT" show "$REF:$SRC" | python3 -c '
import re, sys
t = sys.stdin.read()
t = re.sub(r"(?m)^(package|import) .*\n", "", t)
t = t.replace("class InAppPlayer(", "class OldInAppPlayer(")
sys.stdout.write(t)' > "$WORK/Old.kt"
cp "$HERE/Fakes.kt" "$HERE/Driver.kt" "$WORK/"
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
"$KOTLINC" -nowarn "$WORK/Fakes.kt" "$WORK/New.kt" "$WORK/Old.kt" "$WORK/Driver.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v '^warning' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# A LIFT THAT NAMES SOMETHING NOTHING PROVIDES IS A RED HERE, NOT AT RUN TIME (2026-12-30). liftcheck.py reads the
# generated file and names a call that is a function in the app's own source but neither declared nor lifted - the shape
# that broke restore and persist on 2026-12-30 (an app change inside a lifted function, with nothing lifting what it
# calls). A report here is a failure; an empty answer is the pass. Proved on this harness both ways: silent on the lift as
# it stands, and it names the probe when one is planted (0161's message carries both runs).
set +e
LC=$(python3 "$ROOT/tools/ci/liftcheck.py" --app "$ROOT/$SRC" "$HERE/Driver.kt" "$WORK/Fakes.kt" "$WORK/New.kt")
lcrc=$?
set -e
if [ "$lcrc" -ne 0 ] || [ -n "$LC" ]; then echo "$LC"; echo "inappplayer: liftcheck - the lift names something nothing provides (see above)"; exit 1; fi
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -jar "$WORK/check.jar" "$N" 2>&1 | grep -v JAVA_TOOL | grep -v '_JAVA_OPTIONS'
