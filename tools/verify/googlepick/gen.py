# Lifts the REAL EngineFinder.pickBuiltIn (and the two names it reads) out of
# EngineFinder.kt into Check.kt (J-08/A2, 2026-12-23).
#
#   EV_NEG=vendorfb   puts the old tail back -- `?: firstOrNull { it.system }` --
#                     and the harness must then FAIL on the case that exists for
#                     it: a phone with no Google engine must answer nothing, not
#                     the maker's engine.
import os, re, sys

src, driver, out = sys.argv[1:4]
neg = os.environ.get("EV_NEG", "")

text = open(src, encoding="utf-8").read()
m = re.search(r"^[ \t]*(?:@JvmStatic[ \t]*\n?[ \t]*)?fun pickBuiltIn\(", text, re.M)
if not m:
    sys.exit("no pickBuiltIn in " + src)
i = text.index("fun pickBuiltIn(", m.start())
j = text.index("{", i)
depth = 0
while True:
    c = text[j]
    if c == "{":
        depth += 1
    elif c == "}":
        depth -= 1
        if depth == 0:
            break
    elif c == '"':
        j += 1
        while text[j] != '"':
            if text[j] == "\\":
                j += 1
            j += 1
    j += 1
body = text[i:j + 1]

tail = ".firstOrNull { it.pkg.startsWith(GOOGLE_NAMESPACE) }?.pkg ?: \"\""
if neg == "vendorfb":
    if tail not in body:
        sys.exit("EV_NEG=vendorfb: the lifted pickBuiltIn does not end the way this negative expects -- the lift is stale")
    body = body.replace(
        ".firstOrNull { it.pkg.startsWith(GOOGLE_NAMESPACE) }?.pkg ?: \"\"",
        ".let { r -> (r.firstOrNull { it.pkg.startsWith(GOOGLE_NAMESPACE) } ?: r.firstOrNull { it.system })?.pkg ?: \"\" }")
elif neg:
    sys.exit("unknown EV_NEG " + neg)

open(out, "w", encoding="utf-8").write(
    "// lifted verbatim from EngineFinder.kt; nothing above the driver is hand-written\n"
    + body + "\n\n" + open(driver, encoding="utf-8").read())
