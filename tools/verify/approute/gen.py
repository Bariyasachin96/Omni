# Lifts the "is this language the app in front's own" answer out of two versions of
# EasyVoiceTtsService.kt: hasEngineForLang and languageForDetectedRun, the two
# call sites that can be lifted on their own (the third, in buildMixChunks, is the
# same expression and is covered by the predicate both of them now call).
import re, sys, os
old_svc, new_svc, driver, out = sys.argv[1:5]

def block(text, start):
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

def fun(text, name, required=True):
    m = re.search(r"^[ \t]*private fun " + name + r"\(", text, re.M)
    if not m:
        if required: sys.exit("no fun " + name)
        return None
    i = text.index("fun " + name + "(", m.start())
    head = text[i:text.index("\n", i)]
    if "{" not in head and "=" in head:
        return head
    return block(text, i)

def lift(path):
    text = open(path, encoding="utf-8").read()
    parts = [fun(text, "hasEngineForLang"), fun(text, "languageForDetectedRun")]
    pred = fun(text, "appRoutesLanguage", required=False)
    if pred: parts.append(pred)
    return "\n".join(parts).replace("private fun", "fun")

newb = lift(new_svc)
NEG = {
    # the routed test stops normalising the code to three letters, so a two-letter
    # language stops matching the set the list is keyed by
    # the one predicate stops normalising to three letters, so a two-letter
    # language stops matching the set the list is keyed by
    "noiso3": [("appRoutedLangs.contains(iso3OfCode(lang))", "appRoutedLangs.contains(lang)")],
    # the routed check is dropped from hasEngineForLang: an app's own language
    # without an engine in the main setup is then treated as having none
    "noroute": [("if (appRoutesLanguage(lang)) return true", "")],
}
neg = os.environ.get("EV_NEG", "")
if neg:
    for a, b in NEG[neg]:
        if a not in newb: sys.exit("negative " + neg + ": pattern not found: " + a)
        newb = newb.replace(a, b)
with open(out, "w", encoding="utf-8") as f:
    f.write('@file:Suppress("UNUSED_PARAMETER", "UNUSED_VARIABLE", "unused")\n')
    d = open(driver, encoding="utf-8").read()
    f.write(d.replace("//OLD//", lift(old_svc)).replace("//NEW//", newb))
