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
# THE TRACE READS THIS HARNESS'S CLOCK (2026-12-23): every number the player reports
# -- the producer gaps, the time inside a write, the starvation windows -- is then the
# time this harness made, so a run can assert what the instrumentation says instead of
# watching a wall clock it cannot control.
t = t.replace("private fun nowNs(): Long = System.nanoTime()", "private fun nowNs(): Long = Clock.nowNs()", 1)
before = t
if neg == "noheld":
    # a held chunk plays as soon as its sound is made
    t = t.replace("if (!next.item.released) return", "", 1)
elif neg == "nocancel":
    # a take-back is not heeded: the chunk is neither dropped nor taken for dead
    t = t.replace("            if (playing === item) dropTrackContent()\n            waiting.removeAll { it.item === item }\n", "", 1)
    t = t.replace("private fun dead(item: Item) = stopped(item.order) || item.cancelled", "private fun dead(item: Item) = stopped(item.order)", 1)
elif neg == "nofailflush":
    # a failed chunk's sound goes on
    # THE TRACE LINE MOVED BETWEEN THE TWO IT USED TO SIT BETWEEN (2026-12-24): the replacement no longer matched,
    # and a negative that changes nothing is a control that is not controlling - the guard below said so, which is
    # how this was found. The mutation is the same one: the failed chunk's sound goes on.
    t = t.replace("        if (playing === item) dropTrackContent()\n        reportTrace(\"failed\")\n        forget(item)\n        item.listener.onError(item.id, code)", "        reportTrace(\"failed\")\n        forget(item)\n        item.listener.onError(item.id, code)", 1)
elif neg == "nobroken":
    # the rest of a chunk whose playback failed is played after all
    # THE GUARD GREW A BODY (2026-12-24): it now also un-counts the frames it refuses, so the one-line removal this
    # used to do matched nothing and the control had stopped controlling (the guard below is what said so).
    t = t.replace("        if (item in broken) { queued(-pcm.size.toLong()); return }\n", "", 1)
elif neg == "pad31":
    # silence added on Android 12 too: the fill is no longer kept below S, it happens everywhere
    t = t.replace("if (playFrames < capacity && Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {",
                  "if (playFrames < capacity) {", 1)
elif neg == "norate":
    # a voice of ANOTHER RATE keeps the track it finds: the pair check is what trackFor makes its decision on now
    # (2026-12-24 - the old mutation named setPlaybackRate, which this player no longer calls)
    t = t.replace("trackRate == rate && trackAttributes == attributes", "true", 1)
elif neg == "sametrack":
    # a track is remade for a pair it already has: the churn the old count cap was reaching for
    t = t.replace("trackRate == rate && trackAttributes == attributes", "false", 1)
elif neg == "nopoke":
    # a held chunk let play is not started: the player is not woken
    t = t.replace("fun poke() { playHandler.post { startNext() } }", "fun poke() { }", 1)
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
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -jar "$WORK/check.jar" "$N" 2>&1 | grep -v JAVA_TOOL | grep -v '_JAVA_OPTIONS'
