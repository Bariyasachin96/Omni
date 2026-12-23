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
    if "{" not in head and "=" in head:
        # an expression body can run over several lines (J-29's effectiveLangOf
        # does): take every following line indented deeper than the `fun`
        line_start = text.rindex("\n", 0, i) + 1
        indent = len(text[line_start:i]) - len(text[line_start:i].lstrip())
        j = text.index("\n", i)
        while True:
            k = text.index("\n", j + 1)
            line = text[j+1:k]
            if line.strip() == "" or len(line) - len(line.lstrip()) <= indent: break
            j = k
        return text[i:j]
    return block(i)
body = "\n".join(fun(n) for n in ["languageForDetectedRun", "hasEngineForLang"])
# J-29's two extracted functions: the language a dual-mode chunk loads, and the
# language a chunk is spoken in. A ref older than that extraction has the same rules
# written out inline at each call site, so the same two functions are supplied here
# spelled the way that tree spelled them.
SHIMS = {
    "dualLoadLang": 'fun dualLoadLang(typeCode: Int): String = when (typeCode) { 1 -> "eng"; 2 -> dualLang; 3 -> numberSpecificLang; 4 -> puncSpecificLang; 5 -> emojiSpecificLang; else -> "" }',
    "effectiveLangOf": 'fun effectiveLangOf(chunk: TextChunk): String = if (modeInt == 1) when (chunk.typeCode) { 2 -> iso3OfCode(dualLang); 3, 4, 5 -> chunk.iso3(); else -> "eng" } else chunk.iso3()',
}
for name, shim in SHIMS.items():
    try:
        body += "\n" + fun(name)
    except SystemExit:
        body += "\n" + shim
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
    # J-29: the dual-mode load mapping stops distinguishing a number segment from
    # the language's own, which is the drift the extraction exists to prevent
    "dualmap": [("3 -> numberSpecificLang", "3 -> dualLang")],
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
