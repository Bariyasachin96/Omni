# Lifts the REAL LangStore.loadMode out of LangStore.kt into Check.kt, with the
# statics it reads and writes stubbed by Driver.kt (J-51, 2026-12-23).
#
#   EV_NEG=old   puts the old condition back -- "the field is empty, so fall back
#                to mode 0", with no question about whether the query was ever
#                answered -- and the harness must then FAIL on the case that
#                exists for it (a query the package manager refused).
import re, os, sys

src, driver, out = sys.argv[1:4]
neg = os.environ.get("EV_NEG", "")

text = open(src, encoding="utf-8").read()
m = re.search(r"^[ \t]*(?:@JvmStatic[ \t]*\n?[ \t]*)?(?:private )?fun loadMode\(", text, re.M)
if not m:
    sys.exit("no loadMode in " + src)
i = text.index("fun loadMode(", m.start())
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

fixed = "EngineFinder.builtInEngineKnown() && EngineFinder.builtInEngine.isEmpty()"
if neg == "old":
    if fixed not in body:
        sys.exit("EV_NEG=old: the fixed condition is not in the lifted loadMode -- the lift is stale")
    body = body.replace(fixed, "EngineFinder.builtInEngine.isEmpty()")
elif neg:
    sys.exit("unknown EV_NEG " + neg)

open(out, "w", encoding="utf-8").write(
    "// lifted verbatim from LangStore.kt; nothing above the driver is hand-written\n"
    + body + "\n\n" + open(driver, encoding="utf-8").read())
