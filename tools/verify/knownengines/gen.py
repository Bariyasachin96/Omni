# Lifts previousEngines out of two versions of EngineFinder.kt (J-12).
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
def fun(path, name):
    text = open(path, encoding="utf-8").read()
    m = re.search(r"^[ \t]*private fun " + name + r"\(", text, re.M)
    if not m: sys.exit("no fun " + name + " in " + path)
    i = text.index("fun " + name + "(", m.start())
    return block(text, i).replace("private fun", "fun").replace(
        "androidx.datastore.preferences.core.Preferences", "Prefs")
newb = fun(new_svc, "previousEngines")
NEG = {
    # the newest result stops leading: the walk reads the stored order instead
    "noorder": [("val out = LinkedHashSet<String>(lastScanEngines)\n        out.addAll(EasyVoiceTtsService.engineList)",
                 "val out = LinkedHashSet<String>(EasyVoiceTtsService.engineList)\n        out.addAll(lastScanEngines)")],
    # "the newer result wins": engines the newer scan could not read are dropped
    "precedence": [("out.addAll(EasyVoiceTtsService.engineList)\n        out.addAll(LangStore.storedList(prefs, \"engine_\", \"end\"))",
                    "")],
    # the stored list is no longer read
    "nostored": [("        out.addAll(LangStore.storedList(prefs, \"engine_\", \"end\"))\n", "")],
}
neg = os.environ.get("EV_NEG", "")
if neg:
    for a, b in NEG[neg]:
        if a not in newb: sys.exit("negative " + neg + ": pattern not found")
        newb = newb.replace(a, b)
with open(out, "w", encoding="utf-8") as f:
    f.write('@file:Suppress("UNUSED_PARAMETER", "UNUSED_VARIABLE", "unused")\n')
    d = open(driver, encoding="utf-8").read()
    f.write(d.replace("//OLD//", fun(old_svc, "previousEngines")).replace("//NEW//", newb))
