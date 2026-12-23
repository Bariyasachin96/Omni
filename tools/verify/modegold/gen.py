# Lifts the Kotlin half of the mode golden out of EasyVoiceTtsService.kt: the
# functions each mode uses to turn a chunk's language into a voice.
import re, sys, os
svc, driver, out = sys.argv[1:4]
text = open(svc, encoding="utf-8").read()
def block(start):
    j = text.index("{", start); depth = 0
    while True:
        c = text[j]
        if c == "{": depth += 1
        elif c == "}":
            depth -= 1
            if depth == 0: return text[start:j+1]
        elif c == '"':
            j += 1
            while text[j] != '"':
                if text[j] == "\\": j += 1
                j += 1
        j += 1
def fun(name):
    m = re.search(r"^[ \t]*private fun " + name + r"\(", text, re.M)
    if not m: sys.exit("no fun " + name)
    i = text.index("fun " + name + "(", m.start())
    head = text[i:text.index("\n", i)]
    if "{" not in head and "=" in head: return head
    return block(i)
body = "\n".join(fun(n) for n in ["languageForDetectedRun", "hasEngineForLang"])
# J-11 made the routed-app test one predicate; before it, the test was written out
# inline at each site and there is no function to lift. A ref older than J-11 is
# given the same predicate, spelled the way that tree spelled it, so the two can
# still be compared line for line.
try:
    body += "\n" + fun("appRoutesLanguage")
except SystemExit:
    body += "\nfun appRoutesLanguage(lang: String): Boolean = appRoutedLangs.isNotEmpty() && appRoutedLangs.contains(iso3OfCode(lang))"
body = body.replace("private fun", "fun")
NEG = {
    # the fallback stops being asked of the language's own setup: every chunk
    # without an engine falls back the same way, whatever the mode
    "noengine": [("if (enginePkg.isEmpty() || enginePkg == \"Disable\") resolved = byScript", "")],
    # the routed-app answer is dropped from hasEngineForLang
    "noroute": [("if (appRoutesLanguage(lang)) return true", "")],
}
neg = os.environ.get("EV_NEG", "")
# A negative the C++ half owns (chunktype) is applied to the slice by run.sh; it
# names nothing here, and that is not a typo -- run.sh validates the name.
if neg and neg in NEG:
    for a, b in NEG[neg]:
        if a not in body: sys.exit("negative " + neg + ": pattern not found: " + a)
        body = body.replace(a, b)
with open(out, "w", encoding="utf-8") as f:
    f.write('@file:Suppress("UNUSED_PARAMETER", "UNUSED_VARIABLE", "unused")\n')
    f.write(open(driver, encoding="utf-8").read().replace("//LIFTED//", body))
