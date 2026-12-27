#!/usr/bin/env python3
"""Lifts PiperEngine's stream clock (its STREAM_* constants and StreamClock)
from a ref's source and from the working tree's, for the scheduling simulation
(Driver.kt). System.nanoTime() becomes the simulation's clock; the ref's names
get an Old prefix, the tree's a New one. Also checks that streamPiece still
does the clock bookkeeping the driver repeats -- if it changed, the driver no
longer simulates the app and the run stops.
    gen.py OLD_SOURCE NEW_SOURCE OUT.kt"""
import re, sys

def block(text, header):
    m = re.search(header, text, re.M)
    if not m:
        sys.exit("gen.py: not found: " + header)
    i = text.index("{", m.start())
    depth = 0
    for j in range(i, len(text)):
        if text[j] == "{":
            depth += 1
        elif text[j] == "}":
            depth -= 1
            if depth == 0:
                return text[m.start():j + 1]
    sys.exit("gen.py: unbalanced: " + header)

BOOKKEEPING = [
    "clock.secondsPerFrame = (decodeEnd - decodeStart) / 1e9 / contextFrames.coerceAtLeast(1)",
    # The first chunk's mark also carries the stage record's first-chunk time (2026-12-27): the
    # driver does not track stages, so the line is checked for the clock's own two assignments.
    "if (!clock.started) { clock.started = true; clock.startNanos = decodeEnd",
    "clock.audioSeconds += sound.size.toDouble() / config.sampleRate",
    "clock.nextFrames(",
]

def lift(path, prefix, new):
    text = open(path, encoding="utf-8").read()
    piece = block(text, r"^    private fun streamPiece\(")
    for line in BOOKKEEPING + (["clock.frameSeconds = config.hopLength.toDouble() / config.sampleRate"] if new else []):
        if line not in piece:
            sys.exit("gen.py: streamPiece no longer says `" + line + "` (" + path + ") -- the driver must follow it")
    consts = re.findall(r"^    private const val STREAM_\w+ = [^\n]+$", text, re.M)
    clock = block(text, r"^    private class StreamClock\b")
    out = "\n".join(c.strip() for c in consts) + "\n\n" + clock.strip() + "\n"
    out = out.replace("private ", "").replace("System.nanoTime()", "Sim.now()")
    out = re.sub(r"\bSTREAM_", prefix.upper() + "_STREAM_", out)
    out = re.sub(r"\bStreamClock\b", prefix + "Clock", out)
    return out

old_src, new_src, dest = sys.argv[1:4]
with open(dest, "w", encoding="utf-8") as fh:
    fh.write(lift(old_src, "Old", False) + "\n" + lift(new_src, "New", True) + "\n")
print("gen.py: lifted STREAM_* and StreamClock from both sources; streamPiece's bookkeeping checked")
