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
svc, driver, out = sys.argv[1:4]
text = open(svc, encoding="utf-8").read()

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
if neg:
    if neg not in BREAKS:
        sys.exit("route: unknown EV_NEG " + neg + " (one of " + ", ".join(BREAKS) + ")")
    old, new = BREAKS[neg]
    if old not in body:
        sys.exit("route: negative " + neg + ": the line it breaks is not in the lift: " + old)
    body = body.replace(old, new, 1)

with open(out, "w", encoding="utf-8") as f:
    f.write('@file:Suppress("UNUSED_PARAMETER", "UNUSED_VARIABLE", "unused")\n')
    d = open(driver, encoding="utf-8").read()
    f.write(d.replace("//SVC//", body))
