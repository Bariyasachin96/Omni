# Lifts the app's per-run routing decision out of EasyVoiceTtsService.kt, so a harness can ask where a chunk goes.
#
# languageForDetectedRun is the one function that decides the language a detected run is spoken in:
#
#     byScript = if (latin) latinFallback else nonLatinFallback
#     resolved = IsoCodes.toIso3(lang) ?: byScript
#     if (appRoutesLanguage(resolved)) return resolved        // the app in front reads it with its own voice
#     enginePkg = LangStore.engineFor(iso3OfCode(resolved), modeInt)
#     if (enginePkg.isEmpty() || enginePkg == "Disable") resolved = byScript
#     return resolved
#
# Everything it calls is stubbed by Driver.kt and the stub IS the input: the enabled set (what the setup has an
# engine for, in this mode), the app's own routed set, and the script fallbacks the user chose. What the harness
# asserts is the answer this function gives for those inputs, against the rule the modes mean - not against what the
# app answered yesterday, which would pass forever and prove nothing.
import os, re, sys
svc, uni, driver, out = sys.argv[1:5]
text = open(svc, encoding="utf-8").read()
uniText = open(uni, encoding="utf-8").read()

def block(start):
    j = text.index("{", start)
    depth = 0
    while True:
        c = text[j]
        if c == "{":
            depth += 1
        elif c == "}":
            depth -= 1
            if depth == 0:
                return text[start:j + 1]
        elif c == '"':
            j += 1
            while text[j] != '"':
                if text[j] == "\\":
                    j += 1
                j += 1
        j += 1

def lift(name):
    m = re.search(r"^[ \t]*private (?:inline )?fun " + name + r"\(", text, re.M)
    if not m:
        sys.exit("route: EasyVoiceTtsService.kt no longer declares " + name + "; the app moved under this harness, "
                 "so tools/verify/route/gen.py must follow it")
    i = text.index("fun " + name + "(", m.start())
    head = text[i:text.index("\n", i)]
    # A SIGNATURE THAT SPANS LINES IS NOT A ONE-LINE FUNCTION (2026-12-30, 0159). The first version of this treated
    # "the first line has no brace" as "the whole function is that line", and lifted forEachDetectedRun's parameters
    # with none of its body - the harness then failed to compile instead of checking anything. Only a line that opens
    # AND closes its body is a one-liner; everything else is brace-matched.
    body = head if ("{" in head and head.rstrip().endswith("}")) else block(i)
    return body.replace("private inline fun", "inline fun").replace("private fun", "fun")

m = re.search(r"^[ \t]*private fun languageForDetectedRun\(", text, re.M)
if not m:
    sys.exit("route: EasyVoiceTtsService.kt no longer declares languageForDetectedRun; the app moved under this "
             "harness, so tools/verify/route/gen.py must follow it")
i = text.index("fun languageForDetectedRun(", m.start())
head = text[i:text.index("\n", i)]
body = head if (head.rstrip().endswith("}") or "{" not in head) else block(i)
body = body.replace("private fun", "fun")

neg = os.environ.get("EV_NEG", "")
# THE BREAKS ARE MUTATIONS OF THE ROUTING DECISION, NOT OF THE ASSERTION (2026-12-29):
#   hindi    a run the setup has an engine for is sent to the script's fallback instead: a Hindi sentence spoken by
#            the English voice, which is the mis-route this harness exists for.
#   noapp    the app in front's own voice is ignored, so a routed language falls back to the mode's answer.
#   disable  "Disable" stops meaning anything: a language the setup turned off is spoken anyway.
BREAKS = {
    "hindi": ("if (enginePkg.isEmpty() || enginePkg == \"Disable\") resolved = byScript",
              "if (enginePkg.isEmpty() || enginePkg == \"Disable\" || resolved == \"hin\") resolved = byScript"),
    "noapp": ("if (appRoutesLanguage(resolved)) return resolved", ""),
    "disable": ("if (enginePkg.isEmpty() || enginePkg == \"Disable\") resolved = byScript",
                "if (enginePkg.isEmpty()) resolved = byScript"),
}
if neg and neg != "order":
    if neg not in BREAKS:
        sys.exit("route: unknown EV_NEG " + neg + " (one of " + ", ".join(BREAKS) + ")")
    old, new = BREAKS[neg]
    if old not in body:
        sys.exit("route: negative " + neg + ": the line it breaks is not in the lift: " + old)
    body = body.replace(old, new, 1)

# THE RUNS OF A MIXED SENTENCE, IN THE ORDER THEY WERE DETECTED (2026-12-30, 0159). The two iterators below are
# lifted from the app, and this break mutates the ITERATION, not the assertion: every run is emitted, each once, in
# the reverse order. A check that only compared sets would pass on it.
runBody = lift("forEachRun")
detBody = lift("forEachDetectedRun")
if neg == "order":
    a = "forEachRun(flat, at + 4, at + n, quick, text, block)"
    if a not in detBody:
        sys.exit("route: negative order: the line it breaks is not in the lift: " + a)
    detBody = detBody.replace(a,
        "run { val all = ArrayList<Triple<String, Boolean, String>>(); "
        "forEachRun(flat, at + 4, at + n, quick, text) { l, la, t -> all.add(Triple(l, la, t)) }; "
        "for (x in all.reversed()) block(x.first, x.second, x.third) }", 1)
body = body + "\n\n" + runBody + "\n\n" + detBody

# THE REAL TABLE, NOT A STAND-IN (2026-12-30, 0159). forEachRun's quick branch asks
# UnicodeTables.isLatinCommonInherited whether a single folded character is latin, and the lifted code must COMPILE
# with that symbol whether or not this harness takes the branch. A stub table here would be an invented value of
# exactly the kind that made a branch unreachable in 0148, so the app's own function and its own table are lifted
# beside the service's code. The branch itself is still not exercised (quickCharacterFlag is false below): what this
# buys is that the symbol is the app's, and that a change to the table cannot silently disagree with this file.
tbl = uniText.index("private val LATIN_COMMON_INHERITED")
tblEnd = uniText.index("\n    )", tbl) + len("\n    )")
table = uniText[tbl:tblEnd]
ui = uniText.index("fun isLatinCommonInherited(")
uiHead = uniText[ui:uniText.index("\n", ui)]
if "{" in uiHead and uiHead.rstrip().endswith("}"):
    ubody = uiHead
else:
    depth = 0; j = uniText.index("{", ui)
    while True:
        c = uniText[j]
        if c == "{": depth += 1
        elif c == "}":
            depth -= 1
            if depth == 0: break
        j += 1
    ubody = uniText[ui:j + 1]
unicodeObj = "object UnicodeTables {\n    " + table.strip() + "\n\n    " + ubody.replace("    fun ", "    fun ") + "\n}\n"

with open(out, "w", encoding="utf-8") as f:
    f.write('@file:Suppress("UNUSED_PARAMETER", "UNUSED_VARIABLE", "unused", "UNREACHABLE_CODE")\n')
    d = open(driver, encoding="utf-8").read()
    f.write(unicodeObj)
    f.write(d.replace("//SVC//", body))
