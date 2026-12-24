#!/usr/bin/env bash
# WHAT THE PLAYBACK TRACE SAYS, AND WHETHER IT IS RIGHT (2026-12-23).
#
# InAppPlayer now reports one line per chunk: the producer's delivery gaps, the time
# it spent inside AudioTrack.write, the windows in which the track was empty, and the
# track's own underrun count (reportTrace). The owner asked twice for the buffer to be
# looked at properly -- "buffer ke saath kuch tareeka hoga" -- and two buffer sizes had
# already run dry identically, so the question is not the size but who does not write
# in time. An instrument nobody has checked is another reading, not a measurement.
#
# This harness proves the trace on the same AOSP-shaped track and virtual clock as
# ../inappplayer (Fakes.kt), where the time is the harness's own:
#   keepsUp    a producer that delivers faster than the track plays: no starvation,
#              no underrun, and a gap smaller than the buffer
#   pause      the producer stops for 150 ms on a 40 ms buffer: at least one starvation
#              window, at least one underrun, and the reported gap is the pause
#   bigPiece   a piece larger than the buffer: the writer is held inside the write for
#              as long as the buffer takes to make room, and the track never starves
#   twoVoices  a second chunk at another rate gets its own track and its own line
#
# WHAT THIS HARNESS CANNOT PROVE: the fake defers the writing thread while a write is
# blocked instead of moving the clock inside the write, so "write blocked" reads ~0 ms
# here. That number is a nanoTime pair around AudioTrack.write and is not what this
# harness is for; the starvation windows, the producer gaps and the underrun count are,
# and those are asserted.
#   EV_COMPILE_ONLY=1   build the driver and stop, for the compile gate
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-playtrace
rm -rf "$WORK"; mkdir -p "$WORK"
SRC=app/src/main/java/com/sachinbaria/easyvoice/InAppPlayer.kt
python3 - "$ROOT/$SRC" "$WORK/Player.kt" <<'EOF'
import os, re, sys
src, out = sys.argv[1:3]
t = open(src, encoding="utf-8").read()
t = re.sub(r"(?m)^(package|import) .*\n", "", t)
# the trace reads this harness's clock, so what it reports is the time the harness made
t = t.replace("private fun nowNs(): Long = System.nanoTime()", "private fun nowNs(): Long = Clock.nowNs()", 1)
# THE NEGATIVE: with EV_NEG=nostarve the starvation check is removed, and this harness
# MUST fail - that is it proving it can catch the bug it exists for, not just agreeing
# with the code it was written beside.
if os.environ.get("EV_NEG") == "nostarve":
    # the null check stays, so this is a wrong ANSWER and not a compile error: the
    # negative has to fail the checks, not the build (a build error proves nothing)
    t = t.replace("if (tr != null && playFrames > 0 && t.playbackHeadPosition - playBase >= playFrames) {", "if (tr != null && false) {", 1)
    assert "if (tr != null && false) {" in t
open(out, "w", encoding="utf-8").write(t)
EOF
cp "$ROOT/tools/verify/inappplayer/Fakes.kt" "$HERE/Trace.kt" "$WORK/"
# THE APP'S SynthTrace IS COMPILED IN, NOT FAKED, AND ITS PACKAGE LINE GOES (2026-12-23). The producer's
# change gives InAppPlayer a SynthTrace to record into, and the lifted player calls it. It is plain Kotlin --
# one import, java.util.concurrent.ConcurrentHashMap -- so the real file is compiled in beside the lift rather
# than a stand-in kept in step by hand. The package line is stripped from the copy because this harness
# compiles in the default package: with it the object lands in com.sachinbaria.easyvoice and the lift cannot
# see it, the same strip tools/verify/runlang's gen.py does to IsoCodes.
sed 's/^package com\.sachinbaria\.easyvoice$//' "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/SynthTrace.kt" > "$WORK/SynthTrace.kt"
"$KOTLINC" "$ROOT/tools/verify/lib/trace-stub.kt" -nowarn "$WORK/Fakes.kt" "$WORK/Player.kt" "$WORK/Trace.kt" "$WORK/SynthTrace.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v '^warning' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0
java -cp "$WORK/check.jar" TraceKt
