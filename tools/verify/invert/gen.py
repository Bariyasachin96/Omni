# Lifts the REAL Invert TTS decision out of EasyVoiceTtsService.kt -- the
# functions that classify a failure and decide whether the language's setting
# moves, and the exact lines at the call sites that use them -- into a fake
# service run by Driver.kt. See run.sh.
import os, re, sys
svc, driver, out = sys.argv[1:4]
text = open(svc, encoding="utf-8").read()
NEG = os.environ.get("EV_NEG", "")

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
    m = re.search(r"^([ \t]*)(?:private |override )?fun " + name + r"\(", text, re.M)
    if not m: sys.exit("no fun " + name)
    i = m.start(); indent = len(m.group(1))
    eol = text.index("\n", i)
    head = text[i:eol]
    if "{" not in head:
        # expression body: the head and every following line indented deeper
        k = eol
        while True:
            nxt_end = text.index("\n", k + 1)
            nxt = text[k+1:nxt_end]
            if nxt.strip() and len(nxt) - len(nxt.lstrip()) > indent: k = nxt_end
            else: break
        return text[i:k]
    return block(i)

def stmt(start, nlines):
    i = text.index(start)
    a = text.rindex("\n", 0, i) + 1
    b = a
    for _ in range(nlines): b = text.index("\n", b) + 1
    lines = text[a:b].rstrip("\n").split("\n")
    pad = min(len(l) - len(l.lstrip()) for l in lines if l.strip())
    return "\n".join("        " + l[pad:] for l in lines)


# A REGION, VERBATIM (2026-12-30). speakpipe lifts regions; this harness lifted whole functions only, which is why
# the deferred release could not be measured here: the rebuild lives at a call site inside endSynthesis, not inside
# releaseHeldEngine. The region is the app's own lines, copied, and BOTH markers are required - a marker that moved
# exits with a message rather than silently lifting nothing.
def region(start_marker, end_marker):
    i = text.find(start_marker)
    if i < 0: sys.exit("no region start: " + start_marker)
    j = text.find(end_marker, i)
    if j < 0: sys.exit("no region end: " + end_marker)
    j = text.index("\n", j) + 1
    a = text.rindex("\n", 0, i) + 1
    lines = text[a:j].rstrip("\n").split("\n")
    pad = min(len(l) - len(l.lstrip()) for l in lines if l.strip())
    return "\n".join("        " + l[pad:] for l in lines)

FUNS = ["setLanguageFailed", "clientIsDead", "clientListsNoVoices", "engineGoneForGood", "engineUpAndAnswering",
        "failureIsLasting", "mayMoveSetting", "switchToAlternative", "wrapperFor", "normPkg",
        "isSameEnginePkg", "walkPending", "appEngineUsable", "findAppBackup"]
# voicesOf IS LIFTED WHEN THE APP HAS IT (2026-12-24, patch 08): one helper that reads an engine's voice list once
# per load for the callers that used to read it themselves. Lifted, not stubbed - a stub is a second opinion about
# what it returns, and this one returns Set<Voice>?. Conditional so this file also works on a tree without it.
if "fun voicesOf(" in text: FUNS.append("voicesOf")
body = "\n".join(fun(n) for n in FUNS)

# THE RELEASE IS LIFTED HERE, NOT STOOD IN FOR (2026-12-24). This is the harness whose subject is the refusal and
# what follows it, so the release is the real function and the driver carries the four things it touches: the
# started set, the component map, the binding map and stopService. invert and prefetch keep a stand-in because
# their scenarios end where this one begins.
body = body + "\n" + fun("releaseHeldEngine")
# THE DEFERRED RELEASE IS LIFTED TOO (2026-12-30): the sweep in endSynthesis that rebuilds an engine whose release
# was waiting for the sentence to end. Without it this harness cannot see the rebuild at all, and its assertion
# could not tell that site from the refusal's.
body = body + "\n    fun deferredReleaseSweep() {\n" + region("// A RELEASE THAT WAITED FOR THIS SENTENCE", '"deferred release: "') + "\n    }"
body = body.replace("stopService(android.content.Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE).setComponent(component))", "stopService(pkg)")

# THE PLATFORM VOICE NAME, AS THE OTHER HARNESSES DO IT (2026-12-24): the lifted voicesOf is typed
# Set<android.speech.tts.Voice>?, and this harness declares its own Voice. Without this the lift names a type the
# file does not have and the lambda over the list cannot be typed.
body = body.replace("android.speech.tts.Voice", "Voice")
body = body.replace("private fun", "fun").replace("LangStore.AppLangVoice", "AppVoice")
sites = """
    // onLoadLanguage, after its load failed
    fun loadSite(lang: String, enginePkg: String) {
%s
    }
    // retryChunkElsewhere, a chunk spoken with a language's main voice
    fun speakSite(currentPairLang: String, failedThisUtterance: HashSet<String>, failedRawPkg: String, kind: Int, why: String) {
%s
    }
    // retryChunkElsewhere, a chunk spoken with an app's voice
    fun appRetrySite(appSetup: AppSetup, appVoice: AppVoice, target: Pair<String, java.util.Locale>, failedRawPkg: String, kind: Int) {
        val loc = target.second.toString()
%s
    }
    // appVoiceForLang, a local function of onSynthesizeTextImpl, where appSetup is
    // the utterance's own val
    fun appVoiceAt(appSetup: AppSetup?, iso3: String): AppVoice? {
%s
        return appVoiceForLang(iso3)
    }
    // the listener's onError hand-over
    fun errorKind(code: Int): Int {
%s
        return kind
    }
""" % (stmt("if (voiceLoadFailed) switchToAlternative(lang, setOf(normPkg(enginePkg))", 1),
       stmt("switchToAlternative(currentPairLang, failedThisUtterance,", 1),
       stmt("if (!walkPending(failedRawPkg) && isSameEnginePkg(appVoice.enginePkg, failedRawPkg) &&", 5),
       "\n".join("        " + l[8:] if l.startswith("        ") else l for l in fun("appVoiceForLang").replace("LangStore.AppLangVoice", "AppVoice").split("\n")),
       stmt("val kind = if (code == TextToSpeech.ERROR_NOT_INSTALLED_YET)", 1))
body += "\n" + sites
# Negatives: each puts back one piece of the old behaviour, or breaks one piece
# of the new; a scenario must then FAIL.
NEGS = {
    # THE GUARD'S TWO NEGATIVES WENT WITH THE GUARD (2026-12-27). `refusesalways` and `noreopen` broke a function
    # that is no longer in the tree and a line the release no longer has, so they mutated nothing and could not
    # fail; a negative that cannot fail is not a negative. The release still has one, below, and it is the one that
    # matters for what replaced the guard: the count.
    # the release leaves a shut client on the wrapper and the language speaks into it: S32 must fail
    "noclientreset": [("            w.tts = null; w.forgetClientState(); w.state = -1\n", "")],

    # every failure moves the setting again (the code before 2026-11-12)
    "always": [("!walkPending(rawPkg) && rawPkg.isNotEmpty() && isSameEnginePkg(LangStore.engineFor(lang, modeInt), rawPkg) &&\n            failureIsLasting(rawPkg, kind)",
                "!walkPending(rawPkg)")],
    # an engine with no voices yet counts as refusing for good
    "noempty": [("val lasting = voices.isNotEmpty() && installedForLang == 0", "val lasting = installedForLang == 0")],
    # a voice listed as not installed counts as one it can speak
    "nofeature": [("v.locale.cachedIso3Language() == locale.cachedIso3Language() &&\n                          v.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) != true",
                   "v.locale.cachedIso3Language() == locale.cachedIso3Language()")],
    # an uninstalled engine is not noticed
    "nogone": [("rawPkg.isNotEmpty() && !EngineFinder.isTtsEngine(this, rawPkg, whenUnknown = true)", "false")],
    # a stand-in that fails moves the language off its own engine
    "nostandin": [("isSameEnginePkg(LangStore.engineFor(lang, modeInt), rawPkg) &&", "")],
    # the repeated refusal forgets what kind it was
    "noagain": [("            voiceLoadLasting = wrapper.refusedLasting\n", "")],
    # an app's stand-in that fails moves the app's voice
    "noappguard": [("isSameEnginePkg(appVoice.enginePkg, failedRawPkg) &&", "")],
    # an app's stand-in is searched for again on every utterance
    "nocache": [("if (kept != null && appEngineUsable(kept.first))", "if (kept != null && appEngineUsable(kept.first) && System.nanoTime() < 0)")],
    # an app's stand-in outlives the outage: kept after its own engine is back
    "nodrop": [("else if (appEngineUsable(voice.enginePkg)) {\n                    if (appStandInCache.isNotEmpty()) appStandInCache.remove(appSetup.pkg + \"|\" + iso3)\n                    voice\n                }",
                "else if (appStandInCache[appSetup.pkg + \"|\" + iso3] == null && appEngineUsable(voice.enginePkg)) voice")],
}
# EngineWrapper.loadSucceeded (2026-11-21), into the fake wrapper
ls = fun("loadSucceeded")
NEGS["nosucceed"] = [("if (same) { refusedLocale = null; refusedLasting = false; refusedIso3 = null; refusedWhy = null }", "")]
NEGS["anysucceed"] = [("val same = loc != null && (refused == loc.toString() ||", "val same = loc != null && (true || refused == loc.toString() ||")]
# THE VOICE LIST READ TWICE IN ONE LOAD (2026-12-24): voicesOf's cache removed, which is what a caller reading
# .voices beside the helper looks like. S31e must fail.
NEGS["tworeads"] = [("if (wrapper.loadVoicesRead) return wrapper.loadVoices", "if (false) return wrapper.loadVoices")]
NEGS["noiso3"] = [("wrapper.refusedIso3 = try { locale.cachedIso3Language() } catch (_: Exception) { null }", "")]
if NEG:
    for a, b in NEGS[NEG]:
        if a in body: body = body.replace(a, b, 1)
        elif a in ls: ls = ls.replace(a, b, 1)
        else: sys.exit("negative " + NEG + ": text not found")
d = open(driver, encoding="utf-8").read()
d = d.replace("        //LOADSUCCEEDED//", ls)
# 2026-11-20: a Locale's ISO3 codes come from IsoCodes' cache, lifted whole
iso = open(os.path.join(os.path.dirname(svc), "IsoCodes.kt"), encoding="utf-8").read()
cache = iso[iso.index("private const val NO_CODE"):]
open(out, "w", encoding="utf-8").write(d.replace("    //LIFTED//", body) + "\n" + cache)
