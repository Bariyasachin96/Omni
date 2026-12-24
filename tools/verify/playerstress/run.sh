#!/usr/bin/env bash
# THE IN-APP VOICE PLAYER UNDER STRESS (2026-12-22): the REAL InAppPlayer.kt of
# the working tree, on the AOSP-shaped AudioTrack and the one virtual clock of
# ../inappplayer/Fakes.kt, driven by Stress.kt far past what the pipeline harness
# (../inappplayer) does -- a chunk of 18 minutes of speech, a burst of 200
# utterances with stops and take-backs, release and reuse, a piece after an end.
#   run.sh                the tree's player
#   EV_NEG=nocap          the player's bound on held sound removed: A must FAIL
#   EV_NEG=linear         the queue searched linearly again (as before the index
#                         by item): B must FAIL
#   KOTLINC=<path>        else tools/.cache/kotlinc (setup-kotlinc.sh fetches it)
# Prints the measurements and PASS, or every check that failed and exits 1.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-playerstress${EV_NEG:+-$EV_NEG}
rm -rf "$WORK"; mkdir -p "$WORK"
SRC=app/src/main/java/com/sachinbaria/easyvoice/InAppPlayer.kt
python3 - "$ROOT/$SRC" "$WORK/Player.kt" "${EV_NEG:-}" <<'EOF'
import re, sys
src, out, neg = sys.argv[1:4]
t = open(src, encoding="utf-8").read()
t = re.sub(r"(?m)^(package|import) .*\n", "", t)
before = t
if neg == "nocap":
    # no bound on the sound held for a chunk that is not playing yet
    t = t.replace("const val MAX_QUEUED_SAMPLES = 1048576L", "const val MAX_QUEUED_SAMPLES = Long.MAX_VALUE", 1)
    t = t.replace("        if (samples >= maxQueuedSamples) return", "        if (true) return", 1)
elif neg == "linear":
    # the queue entry found by scanning it, and a take-back by scanning it (as
    # before the index by item)
    t = t.replace("""    private fun waitingFor(item: Item): Waiting = waitingByItem[item] ?: Waiting(item).also {
        waiting.addLast(it)
        waitingByItem[item] = it
    }""", """    private fun waitingFor(item: Item): Waiting =
        waiting.firstOrNull { it.item === item } ?: Waiting(item).also { waiting.addLast(it) }""", 1)
    t = t.replace("""    private fun dropWaiting(item: Item) {
        val w = waitingByItem.remove(item) ?: return
        waiting.remove(w)
        queued(-w.samples)
    }""", """    private fun dropWaiting(item: Item) {
        for (w in waiting.filter { it.item === item }) { waiting.remove(w); queued(-w.samples) }
    }""", 1)
elif neg:
    sys.exit("unknown EV_NEG " + neg)
if neg and t == before:
    sys.exit("EV_NEG " + neg + " changed nothing")
open(out, "w", encoding="utf-8").write(t)
EOF
cp "$ROOT/tools/verify/inappplayer/Fakes.kt" "$HERE/Stress.kt" "$WORK/"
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
sed 's/^package com\.sachinbaria\.easyvoice$//' "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/SynthTrace.kt" > "$WORK/SynthTrace.kt"
"$KOTLINC" "$ROOT/tools/verify/lib/trace-stub.kt" -nowarn "$WORK/Fakes.kt" "$WORK/Player.kt" "$WORK/Stress.kt" "$WORK/SynthTrace.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v '^warning' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -jar "$WORK/check.jar" 2>&1 | grep -v JAVA_TOOL | grep -v '_JAVA_OPTIONS'
