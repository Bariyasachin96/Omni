# Lifts the REAL two-thread session load out of PiperEngine.load() -- the split branch, from
# `val enc = arrayOfNulls` to the `Loaded(...)` line -- into a function the driver drives with a
# fake createSession. Nothing in the lifted text is edited: the names it uses are provided by the
# harness (encoderFile, decoderFile, key, config, split, createSession, speakingThreads, Loaded,
# OrtSession). EV_NEG=nocloseone removes the close of the other session on failure; it must FAIL.
import os, re, sys
src, out = sys.argv[1:3]
text = open(src, encoding="utf-8").read()
start = text.index("            val enc = arrayOfNulls<OrtSession>(1)")
end = text.index("            Loaded(key, config, null, enc[0], dec[0], split, decoderKeepsMemory = true)")
end = text.index("\n", end) + 1
block = text[start:end]
# dedent the 12 spaces of the enclosing block
lines = [l[12:] if l.startswith("            ") else l for l in block.splitlines(True)]
body = "".join(lines)
if os.environ.get("EV_NEG") == "nocloseone":
    if "try { dec[0]?.close() } catch (_: Throwable) {}" not in body:
        sys.exit("negative nocloseone: the close is not in the lifted block")
    body = body.replace("try { dec[0]?.close() } catch (_: Throwable) {}", "", 1)
elif os.environ.get("EV_NEG"):
    sys.exit("unknown EV_NEG " + os.environ["EV_NEG"])
if "throw problem" not in body: sys.exit("the lifted block has no failure path")
# THE ONE SYNTACTIC EDIT THE WRAP FORCES: inside load() that last line is a statement whose value
# is discarded; in a function it has to be the return. Nothing else in the lifted text is touched.
tail = "Loaded(key, config, null, enc[0], dec[0], split, decoderKeepsMemory = true)"
if body.count(tail) != 1: sys.exit("the lifted block's tail is not the Loaded(...) line")
body = body.replace(tail, "return " + tail, 1)
open(out, "w", encoding="utf-8").write(body)
