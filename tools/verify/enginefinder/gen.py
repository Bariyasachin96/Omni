# Lifts EngineFinder's engine questions (attach, refreshBuiltInEngine,
# queryEngines, installedEngines, isTtsEngine, engineLabel, isSelfEngine,
# friendlyName, scanLabelOf) from the old commit and the working tree into two
# objects with their own state, against a fake package manager.
import re, sys
old, new, driver, out = sys.argv[1:5]
NAMES = ["attach", "refreshBuiltInEngine", "pickBuiltIn", "installedEngines", "queryEngines", "isTtsEngine",
         "engineLabel", "isSelfEngine", "friendlyName", "scanLabelOf"]
def lift(text, name):
    m = re.search(r"(?:@JvmStatic\s+)?(?:private\s+)?fun " + name + r"\(", text)
    if not m: return None
    i = m.start()
    # expression body: "fun x(...): T =\n  body" -- up to the next blank-ish declaration
    j = text.index("(", i); d = 0
    while True:
        if text[j] == "(": d += 1
        elif text[j] == ")":
            d -= 1
            if d == 0: break
        j += 1
    rest = text[j:j+200]
    brace = text.index("{", j); eq = text.find("=", j)
    if eq != -1 and eq < brace and "\n" in text[j:brace] and text[j:eq].strip().startswith(")"):
        end = text.index("\n    ", text.index("\n", eq) + 1)   # next member at 4 spaces
        body = text[i:end]
    else:
        k = brace; d = 0
        while True:
            c = text[k]
            if c == "{": d += 1
            elif c == "}":
                d -= 1
                if d == 0: break
            elif c == '"':
                k += 1
                while text[k] != '"':
                    if text[k] == "\\": k += 1
                    k += 1
            k += 1
        body = text[i:k+1]
    return body.replace("android.content.pm.PackageManager.", "PackageManager.") \
               .replace("android.content.pm.ApplicationInfo.", "ApplicationInfo.")
# FUNCTIONS THE REF DOES NOT HAVE, AND WHY THAT IS A LIST RATHER THAN A SILENT OMISSION (2026-12-24). The ref is
# 9800ce1 and two of the ten were added after it, so the old side legitimately has eight. Naming them here makes
# that a stated fact: the old side must have exactly these eight and the tree must have all ten, so a function that
# moves shows up as a missing name instead of a harness that lifts less than it says.
ADDED_AFTER_REF = {
    "pickBuiltIn": "ffc87a10 (the audited inventory batch)",
    "scanLabelOf": "78f8e5ec (engine queries once, voice list split once)",
}

def obj(path, tag):
    text = open(path).read()
    # A FUNCTION THAT MOVED MUST NOT BE SILENTLY DROPPED (2026-12-24). This was
    #   parts = [x for x in (lift(text, n) for n in NAMES) if x]
    # which drops a name that is not found and then compiles happily: the harness would run against nine of ten
    # lifted functions, still pass, and prove less than it says. Nothing left in the generated file refers to a
    # missing one, so nothing fails. It is the same defect as a check that reads a region it never found - and it
    # is worse here, because the harness's whole claim is that it lifts the app's own code. So the lifted set must
    # be exactly NAMES, and the missing names are printed rather than inferred.
    wanted = [n for n in NAMES if tag != "OldEF" or n not in ADDED_AFTER_REF]
    lifted = [(n, lift(text, n)) for n in wanted]
    missing = [n for n, b in lifted if b is None]
    if missing:
        sys.exit("gen.py: %s does not have %s - a function that moved is not something to lift around silently; "
                 "update NAMES and the reason it changed" % (path, ", ".join(missing)))
    return ("object %s {\n" % tag + STATE + "\n".join(b for _, b in lifted) + "\n}\n")
STATE = """
 @Volatile var appContext: Context? = null
 @Volatile var builtInEngine: String = ""
 const val GOOGLE_NAMESPACE = "com.google."
 @Volatile var builtInKnown = false
 val labelCache = java.util.concurrent.ConcurrentHashMap<String, String>()
 val selfCache = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
 @Volatile var scanLabels: Pair<List<ScanVoice>, Map<String, String>>? = null
 // THE EMPTY-LIST FLOOR'S OWN FLAG (2026-12-23). queryEngines now records whether the package manager could be
 // asked at all, and the lift takes queryEngines whole -- so the flag it writes has to exist here too, or the
 // generated Check.kt does not compile. It is state, not behaviour: nothing in the comparison reads it.
 @Volatile var queryThrewLastTime = false
 val lastScanVoices get() = Shared.lastScanVoices
 data class EngineService(val pkg: String, val label: String, val system: Boolean, val priority: Int)
 // attach registers the package receiver of the one scan (2026-11-19); an older
 // attach does not call it, and nothing here observes it.
 fun watchPackages() {}
"""
with open(out, "w") as f:
    f.write("import java.util.Locale\n")
    f.write(obj(old, "OldEF")); f.write(obj(new, "NewEF"))
    f.write(open(driver).read())
