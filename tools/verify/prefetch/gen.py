# Lifts the REAL voice-load functions (loadVoice and everything it calls on
# a failure) out of EasyVoiceTtsService.kt into a fake service, with the
# downstream engine replaced by an AOSP-shaped fake. See run.sh.
import re, sys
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
    m = re.search(r"^[ \t]*(?:private |override )?fun " + name + r"\(", text, re.M)
    if not m: sys.exit("no fun " + name)
    i = m.start()
    eol = text.index("\n", i)
    head = text[i:eol]
    if "{" not in head and "=" in head:
        # expression body, possibly continued on the next line
        k = eol
        nxt = text[eol+1:text.index("\n", eol+1)]
        if head.rstrip().endswith("=") or nxt.startswith("        "):
            k = text.index("\n", eol+1)
        return text[i:k]
    if "{" in head and head.rstrip().endswith("}"):
        return head
    return block(i)
def cls(name):
    i = text.index("inner class " + name + "(")
    return block(i)
# 2026-11-20: the split voice list carries its lookups (ParsedVoices,
# parsedVoiceList; voiceEntries is one line of it), lifted as one piece.
PARSED = "private class ParsedVoices(" in text
FUNS = ["loadVoice", "setLanguageFailed", "setVoiceFailed", "clientIsDead", "buyRestore", "clientListsNoVoices", "loadVoiceImpl",
        "loadVoiceOriginal", "loadVoiceDedicated"] + ([] if PARSED else ["voiceEntries"]) + ["parseVoiceNameAsLocale", "parseVoiceNameAsLocaleUncached",
        "isSameEnginePkg", "normPkg", "nullableIso3", "nullableIso3Country", "localeIso3", "localeMatches", "localeMatchesParams",
        "languageDiffersFromParams"]
body = "\n".join(fun(n) for n in FUNS) + "\n" + cls("VoiceEntry") + "\n" + cls("EngineWrapper")

# THE RELEASE IS NOT THIS HARNESS'S SUBJECT (2026-12-24). setLanguageFailed calls releaseHeldEngine, and these
# scenarios measure the decision that follows it, so the stand-in answers "not released" and the path they were
# written for is the path they still measure. NOTHING ELSE COMPILES THE RELEASE: it is proven by the app's own
# build and by no scenario yet - a scenario for it is owed, and docs/DELETION-PLAN-restore-and-keepalive.md says so.
RELEASE_STAND_IN = """
// the release, as this harness sees it: it never fires, so the decision after it is the one measured here.
fun releaseHeldEngine(pkg: String, why: String): Boolean = false
"""
body = body + "\n" + RELEASE_STAND_IN

if PARSED:
    tail = "private fun voiceEntries(): List<VoiceEntry> = parsedVoiceList().entries"
    body += "\n    " + text[text.index("private class ParsedVoices("):text.index(tail) + len(tail)].replace("private class ParsedVoices", "class ParsedVoices")
# the parser's cache (2026-10-06): its two fields, as they are in the file
for decl in ("    private val parsedLocales", "    private val NO_LOCALE"):
    k = text.index(decl); body += "\n" + text[k:text.index("\n", k)]
body = body.replace("private fun", "fun").replace("private inner class", "inner class")
# THE APP'S OWN CLASS LABEL (2026-12-23, CI health): the lifted load path passes `this@EasyVoiceTtsService` to
# EngineFinder.rememberDefaultVoice. The harness renames the class, so the label has to be renamed with it or
# the lift does not compile - a label is part of the code being lifted, not a comment about it.
body = body.replace("this@EasyVoiceTtsService", "this@Svc")
body = body.replace("android.speech.tts.Voice", "Voice").replace("android.util.Log.w", "FakeLog.w")
body = re.sub(r"val stopExec:.*?prestartCoreThread\(\) \}\n", "", body, flags=re.S)
if "stopExec:" in body: sys.exit("stopExec not removed")
body = body.replace("stopExec.execute {", "run {").replace("return@execute", "return@run").replace("if (stopExec.isShutdown) return\n", "").replace("stopExec.execute(work)", "work.run()").replace("try { stopExec.shutdown() } catch (_: Throwable) {}", "")  # release() (2026-11-21)
import os
neg = os.environ.get("EV_NEG", "")
if neg == "alwaysdead":
    body = body.replace('clientIsDead(wrapper, "setLanguage failed and the engine does not answer")',
                        'clientIsDead(wrapper, "NEG")', 1)
    body = body.replace("isSameEnginePkg(EngineFinder.boundEngineOf(client, wrapper.rawPkg), wrapper.rawPkg)) {\n                EasyVoiceLogger.error(EasyVoiceLogger.TAG, wrapper.rawPkg + \" is connected and answering -- kept, not restored\")\n                wrapper.refusedLocale",
                        "false) {\n                EasyVoiceLogger.error(EasyVoiceLogger.TAG, wrapper.rawPkg + \" is connected and answering -- kept, not restored\")\n                wrapper.refusedLocale", 1)
d = open(driver, encoding="utf-8").read()
if PARSED: d = d.replace("    var parsedVoices: Pair<ArrayList<String>, List<VoiceEntry>>? = null\n", "", 1)
iso = open(os.path.join(os.path.dirname(svc), "IsoCodes.kt"), encoding="utf-8").read()
cache = iso[iso.index("private const val NO_CODE"):] if "private const val NO_CODE" in iso else ""
with open(out, "w", encoding="utf-8") as f:
    f.write('@file:Suppress("UNUSED_PARAMETER", "UNUSED_VARIABLE", "NAME_SHADOWING", "unused", "UNCHECKED_CAST")\n')
    f.write(d.replace("//LIFTED//", body) + "\n" + cache)
