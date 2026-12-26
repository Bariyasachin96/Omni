# Lifts the REAL functions out of LangStore.kt / EasyVoiceTtsService.kt (old
# commit and working tree) into Check.kt, with the Android/JNI parts stubbed.
import re, sys
old_ls, new_ls, new_svc, driver, out, prev_ls = sys.argv[1:7]
import os
NEG = os.environ.get("EV_NEG", "")
new_text = open(new_ls, encoding="utf-8").read()
if NEG == "noinvalidate":   # replaceAll keeps the index of the entries it replaced
    assert "            index = null\n" in new_text
    new_text = new_text.replace("            index = null\n", "", 1)
elif NEG == "noversion":    # the index ignores a written code, engine or disabled flag
    assert "index?.let { if (it.version == version) return it }" in new_text
    new_text = new_text.replace("index?.let { if (it.version == version) return it }", "index?.let { return it }", 1)
elif NEG == "appmemo":      # applyAppLanguages' skip ignores a new main set
    pass
elif NEG:
    sys.exit("unknown EV_NEG " + NEG)
new_ls_path = out + ".newls.kt"
open(new_ls_path, "w", encoding="utf-8").write(new_text)
new_ls = new_ls_path
def lift(path, name, kind="fun"):
    text = open(path, encoding="utf-8").read()
    m = re.search(r"^[ \t]*(?:@JvmStatic[ \t]*)?(?:private |internal |override )?fun " + name + r"\(", text, re.M)
    if not m:
        m2 = re.search(r"^[ \t]*@JvmStatic\s*\n[ \t]*fun " + name + r"\(", text, re.M)
        if not m2: sys.exit("no %s in %s" % (name, path))
        m = m2
    i = m.start()
    # expression body on one line (fun x(...) = ...)
    eol = text.index("\n", text.index("(", i))
    head = text[i:eol]
    if "{" not in head and "=" in head:
        if head.rstrip().endswith("="):   # the body on the next line
            eol = text.index("\n", eol + 1); head = text[i:eol]
        return head.strip().replace("private ", "")
    j = text.index("{", i); depth = 0
    while True:
        c = text[j]
        if c == "{": depth += 1
        elif c == "}":
            depth -= 1
            if depth == 0: break
        elif c == '"':
            j += 1
            while text[j] != '"':
                if text[j] == "\\": j += 1
                j += 1
        j += 1
    return text[i:j+1].strip().replace("private fun", "fun").replace("override fun", "fun").replace("@JvmStatic", "")
def cls(path, name):
    text = open(path, encoding="utf-8").read()
    i = text.index("class " + name + "(")
    j = text.index("\n}\n", i)
    return text[i:j+2]
OLD = ["engineFor", "localeFor", "variantFor", "speedFor", "volumeFor", "pitchFor", "availableLanguagesFor"]
# speedFor / volumeFor / pitchFor left NEW on 2026-12-25: the tree deleted them as unreachable, so
# there is nothing to lift. They stay in OLD and PREV, which are other commits' files, and
# voiceParamsFor (still lifted) is what reads those three values now.
# A GREEN HERE DOES NOT COVER WHETHER THE SEED WORKS. seedLanguagesOnce is STUBBED at the app's own seam
# (Svc.seedLanguagesOnce below) because its first act is a DataStore read through a live Context, and lifting it
# would make this harness test DataStore. What this harness DOES assert is the question: that the seed is ASKED
# at the client's own entry (onGetVoices) - see the check beside the verdict. Whether the seed then works is t0's
# question on API 36, where a real Context and DataStore exist. Neither harness is silent about the other's half.
# STILL NOT LIFTED, and never compiled here: markNotificationChosen, loggingEnabled, persistLogging,
# lastExitLogged, persistLastExitLogged. If you add a function to the app file below and want this harness to see
# it, add its name here AND ITS WHOLE CLOSURE - a name alone will not compile.
NEW = ["isAvailable", "voiceParamsFor", "voiceTargetFor", "replaceAll", "sameDerivedContent", "engineFor", "loadPlan",
       "indexed", "usable", "indexOf", "variantForEngineLocale"]
# the walks the language index replaced (2026-11-19), from the commit before it
PREV = ["indexOf", "variantForEngineLocale", "engineFor", "localeFor", "variantFor", "speedFor", "volumeFor", "pitchFor",
        "isAvailable", "voiceParamsFor", "loadPlan", "voiceTargetFor"]
SVC = ["refillEnabledIso2", "detectOkIso3", "pushDetectSetsOnly", "pushLanguageSets", "sendDetectSets", "onGetVoices", "applyAppLanguages"]
with open(out, "w", encoding="utf-8") as f:
    f.write('@file:Suppress("UNUSED_PARAMETER", "UNUSED_VARIABLE", "NAME_SHADOWING", "unused")\n')
    f.write(cls(new_ls, "LangEntry").replace("LangStore.listVersion", "Lists.listVersion") + "\n")
    f.write("object OldLS {\n val languages get() = Lists.languages\n" +
            "\n".join(lift(old_ls, n) for n in OLD) + "\n}\n")
    # replaceAll forgets what ensureList built the list from (2026-11-20); the
    # field is all this harness needs of ensureList.
    f.write("object NewLS {\n val languages get() = Lists.languages\n val listVersion get() = Lists.listVersion\n" +
            " @Volatile var listBuiltFrom: Any? = null\n" +
            # replaceAll marks the list as held (2026-12-16); persistLanguages reads it.
            " @Volatile var languagesKnown = false\n" +
            re.search(r"    class LoadPlan\(.*?\)\n", new_text, re.S).group(0) +
            re.search(r"    private class Index\(.*?\)\n", new_text).group(0).replace("private class", "class") +
            re.search(r"    private var index: Index\? = null\n", new_text).group(0) +
            "\n".join(lift(new_ls, n) for n in NEW) + "\n}\n")
    prev_text = open(prev_ls, encoding="utf-8").read()
    f.write("object PrevLS {\n val languages get() = Lists.languages\n" +
            re.search(r"    class LoadPlan\(.*?\)\n", prev_text, re.S).group(0) +
            "\n".join(lift(prev_ls, n) for n in PREV) + "\n}\n")
    svc = "\n".join(lift(new_svc, n) for n in SVC).replace("LangStore.", "Lists.")
    # 2026-11-20: count the calls that found nothing changed and skipped the rebuild
    skip = "hintsMain === appAppliedHints && sentDetectOk != null && sentHints != null) return"
    assert svc.count(skip) == 1
    svc = svc.replace(skip, "hintsMain === appAppliedHints && sentDetectOk != null && sentHints != null) { appSkips++; return }")
    if NEG == "appmemo":
        svc = svc.replace("okMain === appAppliedOk && enabledMain === appAppliedEnabled &&", "")
    f.write("object Svc {\n" + svc + "\n" + '''
 val enabledIso2: HashSet<String> = HashSet()
 val sentDetectLock = Any()
 var sentDetectOk: Set<String>? = null
 var sentEnabled: Set<String>? = null
 var pushedListVersion = -1L
 var sentHints: Array<String>? = null
 var mainDetectOk: Set<String>? = null
 var mainEnabled: Set<String>? = null
 var mainHints: Array<String>? = null
 var appSetsActive = false
 var appSkips = 0
 var appAppliedFor: Collection<String>? = null
 var appAppliedOk: Set<String>? = null
 var appAppliedEnabled: Set<String>? = null
 var appAppliedHints: Array<String>? = null
 var coreHints: Array<String>? = null
 var hintSends = 0
 var serviceVoices: Pair<Long, List<Voice>>? = null
 // THE SEED IS STUBBED AT THE APP'S OWN SEAM, NOT FAKED AS A PLATFORM TYPE (2026-12-26). seedLanguagesOnce
 // reads DataStore through a live Context (LangStore.prefs), so lifting it would make this harness test
 // DataStore; lifting the functions that CALL it, without it, does not compile ("unresolved reference
 // 'seedLanguagesOnce'", run 51914441433). So the app's own function is replaced here by one that records the
 // question this harness can answer: WAS THE SEED ASKED, at each entry a client can arrive by. Whether the seed
 // then WORKS is t0's question on API 36, where a real Context and DataStore exist - neither harness is silent
 // about the other's half.
 var seedAsked = 0
 var seedReturn = 0
 fun seedLanguagesOnce(): Int { seedAsked++; return seedReturn }
 fun calledFromOwnClient(w: String) = false
 fun availableLanguagesForNow() = OldLS.availableLanguagesFor(null, true)
 var coreOk: Set<String> = emptySet()
 var coreEnabled: Set<String> = emptySet()
 var sends = 0
 var failNext = false
 fun setDetectSets(ok: Array<String>, en: Array<String>) {
     if (failNext) { failNext = false; throw RuntimeException("injected") }
     sends++; coreOk = ok.toHashSet(); coreEnabled = en.toHashSet()
 }
 fun setLanguageHints(a: Array<String>) { hintSends++; coreHints = a.copyOf() }
}
''')
    f.write(open(driver, encoding="utf-8").read())
