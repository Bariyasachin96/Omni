# Lifts PhononTTS's one place that loads the native library, so a harness can ask it the question that decides whether a
# 32-bit phone runs the app or crashes on it: when libptts_ffi.so is not there, or cannot be loaded, what does the app
# do?
#
# THE SUBJECT IS FOUR THINGS, ALL THE APP'S OWN CODE: `loaded`, `loadTried`, `library()` (the try/catch) and
# `available()` (the answer every caller reads). What the harness supplies is the loader itself and the logger, which is
# the same shape as the R and Context stand-ins in the other harnesses: `Native` here is a class with one method that
# throws whatever the case needs it to throw.
#
# WHY A STAND-IN AND NOT THE REAL JNA: the real Native.load on a JVM throws UnsatisfiedLinkError because there is no
# ptts_ffi in java.library.path - which is the same failure, once, on a machine that is not a phone. A stand-in can throw
# it, and the two other shapes a phone actually produces (ExceptionInInitializerError, and a library that is there but
# answers null), which the real call cannot be made to do on demand.
import os, re, sys
src, driver, out = sys.argv[1:4]
text = open(src, encoding="utf-8").read()


def skip_string(j):
    j += 1
    while text[j] != '"':
        if text[j] == "\\":
            j += 1
        j += 1
    return j


def block_from(i):
    j = text.index("{", i)
    depth = 0
    while True:
        c = text[j]
        if c == "{":
            depth += 1
        elif c == "}":
            depth -= 1
            if depth == 0:
                return text[i:j + 1]
        elif c == '"':
            j = skip_string(j)
        j += 1


def lift(pattern, name):
    m = re.search(pattern, text, re.M)
    if not m:
        sys.exit("phononload: PhononTTS.kt no longer declares " + name + "; the app moved under this harness, so "
                 "tools/verify/phononload/gen.py must follow it")
    i = m.start()
    line = text[i:text.index("\n", i)]
    # one line only when the line closes the declaration; a body, or a parameter list that runs on, is brace-matched.
    if "{" in line:
        return block_from(i)
    if "=" in line and not line.rstrip().endswith("("):
        return line
    if line.rstrip().endswith(")"):
        return line
    return block_from(i)


PARTS = [
    (r"^[ \t]*@Volatile private var loaded", "loaded"),
    (r"^[ \t]*@Volatile private var loadTried", "loadTried"),
    (r"^[ \t]*private fun library\(", "library"),
    (r"^[ \t]*fun available\(", "available"),
]

body = "\n\n".join(lift(p, n).strip() for p, n in PARTS)
for a, b in (("private fun", "fun"), ("private var", "var")):
    body = body.replace(a, b)

# THE BREAKS ARE MUTATIONS OF THE LOAD DECISION, NEVER OF AN ASSERTION:
#   nocatch    the try/catch goes: a phone without the library takes the process down at the first ask
#   nocache    the "tried once" flag goes: every ask tries to load again, and a device without Phonon pays for it forever
#   noanswer   available() answers true whatever the load said: the screen offers an engine that is not there
BREAKS = {
    "nocatch": ("                loaded = try {\n                    Native.load(\"ptts_ffi\", Lib::class.java)\n                } catch (t: Throwable) {\n                    EasyVoiceLogger.error(EasyVoiceLogger.TAG, \"Phonon: the library did not load: \" + t)\n                    null\n                }",
                "                loaded = Native.load(\"ptts_ffi\", Lib::class.java)"),
    "nocache": ("            if (loadTried) return null\n", ""),
    "noanswer": ("fun available(): Boolean = library() != null", "fun available(): Boolean = true"),
}
neg = os.environ.get("EV_NEG", "")
if neg:
    if neg not in BREAKS:
        sys.exit("phononload: unknown EV_NEG " + neg + " (one of " + ", ".join(sorted(BREAKS)) + ")")
    old, new = BREAKS[neg]
    if old not in body:
        sys.exit("phononload: negative " + neg + ": the line it breaks is not in the lift: " + old.split("\n")[0])
    # nocache is guarded TWICE in library() - once before the lock and once inside it - so its break has to take both,
    # or the second ask is still answered by the second guard and the break proves nothing.
    body = body.replace(old, new) if neg == "nocache" else body.replace(old, new, 1)

IMPORTS = """@file:Suppress("UNUSED_PARAMETER", "UNUSED_VARIABLE", "unused", "UNREACHABLE_CODE")

"""

with open(out, "w", encoding="utf-8") as f:
    f.write(IMPORTS)
    d = open(driver, encoding="utf-8").read()
    f.write(d.replace("//PHL//", body))
