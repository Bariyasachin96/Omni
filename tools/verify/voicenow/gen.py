# Lifts the REAL voice-load functions out of two copies of EasyVoiceTtsService.kt
# (the last commit's and the working tree's) into SvcOld / SvcNew. See run.sh.
import re, sys
old_svc, new_svc, driver, out = sys.argv[1:5]
def lift(path):
    text = open(path, encoding="utf-8").read()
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
    def fun(name, required=True):
        m = re.search(r"^[ \t]*(?:private |override )?fun " + name + r"\(", text, re.M)
        if not m:
            if required: sys.exit("no fun " + name)
            return ""
        i = m.start(); eol = text.index("\n", i); head = text[i:eol]
        if "{" not in head and "=" in head:
            k = eol; nxt = text[eol+1:text.index("\n", eol+1)]
            if head.rstrip().endswith("=") or nxt.startswith("        "): k = text.index("\n", eol+1)
            return text[i:k]
        if "{" in head and head.rstrip().endswith("}"): return head
        return block(i)
    parsed = "private class ParsedVoices(" in text   # 2026-11-20: the list's lookups, lifted as one piece
    FUNS = ["loadVoice", "setLanguageFailed", "setVoiceFailed", "clientIsDead", "clientListsNoVoices", "loadVoiceImpl",
            "loadVoiceOriginal", "loadVoiceDedicated"] + ([] if parsed else ["voiceEntries"]) + ["parseVoiceNameAsLocale",
            "parseVoiceNameAsLocaleUncached", "isSameEnginePkg", "normPkg", "nullableIso3",
            "nullableIso3Country", "localeIso3", "localeMatches"]
    # voicesOf IS LIFTED WHEN THE APP HAS IT (2026-12-24, patch 08): one helper that reads an engine's voice list once
    # per load for the callers that used to read it themselves. Lifted, not stubbed - a stub is a second opinion about
    # what it returns, and this one returns Set<Voice>?. Conditional so this file also works on a tree without it.
    if "fun voicesOf(" in text: FUNS.append("voicesOf")
    # clientIsDead now hands the utterance back through onEngineProcessGone (2026-12-24, patch 08-15). It is a
    # STAND-IN here, not a lift: lifting it drags in retryOnEngineDeath and the retry path, which is another
    # harness's subject, and what this one measures is clientIsDead's decision, not the hand-over.

    body = "\n".join(fun(n) for n in FUNS) + "\n" + fun("localeMatchesParams", False) + "\n" + fun("languageDiffersFromParams", False)


    # THE ONE SUCCESS TAIL (2026-12-23, CI health). The app's setLanguage success lines call languageLoaded, and
    # the app's version of it asks the client's voice list and can spend a restore budget. These two harnesses
    # drive the load path, not a client's voice list, so the tail is carried as the four assignments it makes and
    # nothing more -- the same choice prefetch made. IT BELONGS IN THE ARM, NOT IN Base: it names EngineWrapper,
    # which is an inner class of each arm, and in Base the name does not resolve. That is what made the gate red
    # on 1a9454a7 for this harness alone.
    body += "\n" + """    fun languageLoaded(wrapper: EngineWrapper, locale: java.util.Locale, appLoaded: Boolean) {
        wrapper.localeSet = true
        wrapper.loadSucceeded(locale)
        wrapper.currentVoiceKnown = false
        wrapper.namedBy = 0
        wrapper.appLoaded = appLoaded
    }
"""
    for c in ("VoiceEntry", "EngineWrapper"):
        body += "\n" + block(text.index("inner class " + c + "("))
    if parsed:
        tail = "private fun voiceEntries(): List<VoiceEntry> = parsedVoiceList().entries"
        body += "\n    " + text[text.index("private class ParsedVoices("):text.index(tail) + len(tail)].replace("private class ParsedVoices", "class ParsedVoices")
    for decl in ("    private val parsedLocales", "    private val NO_LOCALE"):
        k = text.index(decl); body += "\n" + text[k:text.index("\n", k)]
    body = body.replace("private fun", "fun").replace("private inner class", "inner class")
    body = body.replace("android.speech.tts.Voice", "Voice").replace("android.util.Log.w", "FakeLog.w")
    body = re.sub(r"val stopExec:.*?prestartCoreThread\(\) \}\n", "", body, flags=re.S)
    if "stopExec:" in body: sys.exit("stopExec not removed")
    return body.replace("stopExec.execute {", "run {").replace("return@execute", "return@run").replace("if (stopExec.isShutdown) return\n", "").replace("stopExec.execute(work)", "work.run()").replace("try { stopExec.shutdown() } catch (_: Throwable) {}", "")  # release() (2026-11-21)
old_body = lift(old_svc); new_body = lift(new_svc)
# THE APP'S OWN CLASS LABEL, per arm (2026-12-23, CI health): the lifted load path passes
# `this@EasyVoiceTtsService` to EngineFinder.rememberDefaultVoice, and this harness runs two copies of that code
# in two differently named classes, so the label is renamed per arm rather than once.
old_body = old_body.replace("this@EasyVoiceTtsService", "this@SvcOld")
new_body = new_body.replace("this@EasyVoiceTtsService", "this@SvcNew")
import os
neg = os.environ.get("EV_NEG", "")
if neg == "nameowed":   # a named voice wanted after all, but the name never fetched.
    # NOT caught since 2026-10-15, and equal by construction: the named-branch
    # fallback now compares the params locale, so skipping the read costs one
    # setVoice of the voice already current instead of a marshal -- same voice.
    new_body = new_body.replace("nameOwed && effectiveVariant != \"*Default\"", "false", 1)
elif neg == "anyvariant":  # take the params path for every named request, and
    # never read the name, even in the request's own language (2026-10-15)
    new_body = new_body.replace('variant == "*Default" || languageDiffersFromParams(locale, p)', "true", 1)
    new_body = new_body.replace("(effectiveVariant.isEmpty() || !languageDiffersFromParams(locale, paramsLocale!!))", "effectiveVariant.isEmpty()", 1)
elif neg == "nocountry":   # compare the language only
    new_body = new_body.replace("if (matchCountry != p[1]) return false", "", 1)
elif neg == "nostale":    # the remembered locale outlives a setLanguage
    new_body = new_body.replace("set(value) { field = value; if (!value) paramLocale = null }", "", 1)
elif neg == "known":       # take the params path even when the voice is known
    new_body = new_body.replace("!wrapper.currentVoiceKnown && !EasyVoiceLogger.loggingOn", "!EasyVoiceLogger.loggingOn", 1)
elif neg == "noexact":     # an app's voice gets the main setup's variant again (2026-11-11)
    new_body = new_body.replace("if (!exact) run {", "run {", 1)
elif neg == "nonamed":     # *Default leaves another's named voice of the same language on
    new_body = new_body.replace("val otherNamedVoice = wrapper.namedBy == 2 || (exact && wrapper.namedBy != 0)", "val otherNamedVoice = false", 1)
elif neg == "nomemory":    # the scan's memory of voices is not used (2026-11-19): a
    # named voice is then never set, and its language falls to setLanguage
    new_body = new_body.replace("val voiceObj = EngineFinder.knownVoice(wrapper.rawPkg, effectiveVariant)", "val voiceObj: Voice? = null")
elif neg == "pin":         # dedicated engines keep an app's voice for the main setup
    new_body = new_body.replace("if (dedicated && wrapper.localeSet && !wrapper.appLoaded)", "if (dedicated && wrapper.localeSet)", 1)
if neg and new_body == lift(new_svc): sys.exit("EV_NEG=" + neg + " changed nothing")
d = open(driver, encoding="utf-8").read()
if "class ParsedVoices(" in new_body:
    d = d.replace("    var parsedVoices: Pair<ArrayList<String>, List<VoiceEntry>>? = null\n//NEW//", "//NEW//", 1)
# A ref from 2026-11-20 on (HEAD since eb83158) carries ParsedVoices too.
if "class ParsedVoices(" in old_body:
    d = d.replace("    var parsedVoices: Pair<ArrayList<String>, List<VoiceEntry>>? = null\n//OLD//", "//OLD//", 1)
d = d.replace("//OLD//", old_body).replace("//NEW//", new_body)
iso = open(os.path.join(os.path.dirname(new_svc), "IsoCodes.kt"), encoding="utf-8").read()
if "private const val NO_CODE" in iso: d += "\n" + iso[iso.index("private const val NO_CODE"):]
# THE OBJECT'S OWN MEMBERS, CARRIED AS THE APP WRITES THEM (2026-12-25). The slice above starts at
# NO_CODE, which is outside object IsoCodes, so the object's members are not in the generated file -
# that held while nothing here called one. foldChinese is a member now and the lifted service calls
# IsoCodes.foldChinese(...) qualified, so the object has to travel with a name to qualify. Same fix as
# chunkiso3, prefetch, voicelist and scanmerge got in 161; voicenow was the fifth lift and the compile
# gate found it (run 51702180049: Check.kt:1857 unresolved reference 'IsoCodes').
_f = re.search(r"^[ \t]*fun foldChinese\(.*$", iso, re.M)
if not _f:
    # A LIFT THAT CARRIES NOTHING MUST SAY SO (2026-12-25). Carrying it "if it is there" is the defect this
    # whole layer keeps meeting: the generated file would compile, the harness would run, and the object it
    # needs would simply be absent. If the member moves again, this stops with a sentence a person can act on.
    sys.exit("voicenow: IsoCodes.foldChinese is gone from the app - this harness must be told what replaced it")
d += "\nobject IsoCodes {\n" + _f.group(0).strip() + "\n}\n"
# THE OLD ARM'S buyRestore CALL IS REWRITTEN TO WHAT IT FORWARDED TO (2026-12-24). The app's buyRestore was a
# wrapper whose body logged and called clientIsDead; it was deleted as the budget's last remains. The old arm is a
# recording of an earlier version and still contains the call, so the generated text points it at clientIsDead -
# this harness compares the answers of two versions, and a log line is not one of them.
d = d.replace("buyRestore(wrapper, ", "clientIsDead(wrapper, ")
with open(out, "w", encoding="utf-8") as f:
    f.write('@file:Suppress("UNUSED_PARAMETER", "UNUSED_VARIABLE", "NAME_SHADOWING", "unused", "UNCHECKED_CAST", "DEPRECATION")\n' + d)
