# Lifts the REAL restore / startup / package-death functions out of
# EasyVoiceTtsService.kt into a fake service class, with Android replaced by
# fakes the driver controls (binds, binder liveness, TextToSpeech init answers,
# the main-looper clock). See run.sh.
import os, re, sys
svc, driver, out = sys.argv[1:4]
text = open(svc, encoding="utf-8").read()
def block_in(t, start):
    j = t.index("{", start); depth = 0
    while True:
        c = t[j]
        if c == "{": depth += 1
        elif c == "}":
            depth -= 1
            if depth == 0: return t[start:j+1]
        elif c == '"':
            j += 1
            while t[j] != '"':
                if t[j] == "\\": j += 1
                j += 1
        j += 1
def block(start):
    return block_in(text, start)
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
# THE KEEP-ALIVE IS GONE (2026-12-24, the documented-path change): onEngineProcessGone, onEngineProcessBack,
# engineProcessUp, reconcileKeepAlive, onKeepAliveConnected, onKeepAliveLost and keepEngineStarted no longer exist,
# and restoreEngineMain no longer waits for a process before it constructs. What this harness proves now is what is
# left: a restore constructs a new client, and the events that hand it back.
FUNS = ["restoreEngine", "wrapperFor", "restoreEngineMain", "restoreFailed",
        "rearmRestore", "recoverEngineNotReady", "recoverEngineNotReadyMain",
        "afterStartupFailure", "startNextInitEngine", "firstWaveOf", "startEngineClient", "initFinished", "normPkg", "isSameEnginePkg",
        "onMainThread", "enginePackageChanged", "clientIsDead",
        "releaseHeldEngine", "onEngineProcessGone",
        "clientListsNoVoices",
        "speakRefused", "onLiveClientFailed", "onDefaultEngineChanged", "easyVoiceChosen",
        "recallWhenEveryEngineIsHeld",
        # THE ROUTE A NEW CLIENT IS GIVEN (2026-12-30, 0157a): onMainThread and enginePackageChanged configure the
        # client they have just built, and 0157a put that configuration in this function. Without it the lift carries
        # two calls to a name nothing declares - the compile break the harness compile job reported at 3d88659
        # ("unresolved reference 'applyAudioAttributes'", Check.kt:563 and :620).
        "applyAudioAttributes"]
# THE ENGINE'S OWN RECORD IS LIFTED, NOT RESTATED (2026-12-23, CI health). Driver.kt used to hand-write
# EngineWrapper, and twice today that copy was the thing that broke the gate: the app gained a per-episode
# restore budget and then a second one, and the fake had neither. A hand-written copy of a class the app owns is a second
# source of truth that goes stale silently; prefetch and voicenow already lift this class whole.
# voicesOf IS LIFTED WHEN THE APP HAS IT (2026-12-24, patch 08): one helper that reads an engine's voice list once
# for the callers that used to read it themselves. Lifted, not stubbed - a hand-written stub was typed for strings
# where the real function returns Set<Voice>?, and the lift carries the real type with the real body. Conditional
# so this file works on a tree that has not taken patch 08 yet.
if "fun voicesOf(" in text: FUNS.append("voicesOf")
# WHAT THE ROUTE CALL READS, LIFTED BESIDE IT (2026-12-30, 0157a). applyAudioAttributes reads the switch's own field
# and the pair's one owner, so the lift carries all three: the field from the service and the object from SpeechRoute.kt.
# Lifted rather than stubbed, because a stand-in for the pair here would be a second definition of the very thing
# SpeechRoute exists to be the only definition of - and this harness would then measure its own copy.
# A MISS STOPS THE GENERATOR (the rule this file already follows): if either moves, the lift says so instead of
# compiling against less of the app than it claims.
m = re.search(r"^[ \t]*@Volatile @JvmField var stripAudioAttrFlag = .*$", text, re.M)
if not m:
    sys.exit("gen.py: the strip switch's field is not where this lift reads it (@Volatile @JvmField var stripAudioAttrFlag = ...) - update the lift and say what changed in the app")
switch_field = m.group(0).strip()
route_file = os.path.join(os.path.dirname(svc), "SpeechRoute.kt")
route_text = open(route_file, encoding="utf-8").read()
rm = re.search(r"^object SpeechRoute \{", route_text, re.M)
if not rm:
    sys.exit("gen.py: no object SpeechRoute in " + route_file + " - the pair's one owner has moved or been renamed")
route_obj = block_in(route_text, rm.start()).replace("android.media.AudioAttributes", "AudioAttributes")
body = "\n".join(fun(n) for n in FUNS) + "\n" + cls("EngineInitListener") + "\n" + cls("RestoreInitListener") + "\n" + cls("EngineWrapper") + "\n    " + switch_field + "\n"
body = body.replace("private fun", "fun").replace("android.os.Looper", "Looper")
# the lifted EngineWrapper records a Voice (2026-12-23, CI health); the harness declares that type itself
body = body.replace("android.speech.tts.Voice", "Voice")
body = body.replace("android.speech.tts.TextToSpeech", "TextToSpeech")
# and the two platform calls the lifted class makes on its way: a log line, and the audio thread priority
# (2026-12-23, CI health). The priority call is a hint to the runtime; this harness drives the decision, not
# the scheduling, so it is dropped rather than faked.
body = body.replace("android.util.Log.w", "FakeLog.w")
body = body.replace("android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO)", "Unit")
# the engine-start bookkeeping (2026-12-03) runs against fakes of Intent,
# ComponentName and IBinder; startService is the driver's (what AMS answers)
body = body.replace("android.content.Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE).setComponent(component)", "FakeIntent(component)")
body = body.replace("android.os.IBinder", "FakeBinder").replace("android.content.ComponentName", "FakeComponent")
body = body.replace("android.os.SystemClock", "SystemClock")
# Negatives: each puts back one piece of the old behaviour; the scenario that
# piece exists for must then FAIL.
import os
NEG = {
    # a restore waits for our own binding again, whatever the event
    "gate": [("if (viaSystem) {", "if (false) {"),
             ("if (!viaSystem && !engineProcessUp(wrapper.rawPkg)) {", "if (!engineProcessUp(wrapper.rawPkg)) {")],
    # the utterance's restore through the system is waited for (state 1)
    "noquiet": [("wrapper.state = if (quiet) -1 else 1", "wrapper.state = 1")],
    # a refused speak is not looked at
    "norefusal": [("if (wrapper.tts !== client || wrapper.state != 2) return", "return")],
    # the scan's silent live client is not reported
    "nolive": [("if (wrapper.tts !== client || wrapper.state != 2 || wrapper.restoring) return@onMainThread", "return@onMainThread")],
    # the utterance gets no restore while our binding says the process is down
    "nowait": [("val keepAliveSaysDown = wrapper.processGone || !engineProcessUp(wrapper.rawPkg)", "val keepAliveSaysDown = false")],
    # Easy Voice being chosen in the settings restores nothing (2026-11-19)
    "nochosen": [("for (wrapper in ArrayList(enginePool)) rearmRestore(wrapper, why, viaSystem = true)", "")],
    # any notification of the setting counts as a choice, the value unchanged too
    "anychange": [("if (now != packageName || was == packageName) return", "if (now != packageName) return")],
    # the choice asks for no scan
    "noscanask": [("EngineFinder.scanIfOwed(applicationContext, why)", "")],
    # the keep-alive connect no longer starts the engine (2026-12-03)
    "nostart": [("        keepEngineStarted(pkg)\n        onEngineProcessBack(pkg)", "        onEngineProcessBack(pkg)")],
    # the switch is ON whatever the settings say (2026-12-30, 0157a): the restore path then hands the media pair, and the
    # check that says it hands the accessibility pair must FAIL - that is what keeps the new check from being a line that
    # can only pass.
    "strip": [("var stripAudioAttrFlag = false", "var stripAudioAttrFlag = true")],
    # the engine's death is not forgotten: it is never started again
    "noforget": [("        engineServicesStarted.remove(pkg)\n        onEngineProcessGone(pkg)", "        onEngineProcessGone(pkg)")],
    # a refusal for good is asked again on every utterance
    "norefused": [("        } catch (ex: SecurityException) {\n            engineStartRefused.add(pkg)\n", "        } catch (ex: SecurityException) {\n")],
    # the engine's update does not end what we remember
    "noupdate": [("        engineServicesStarted.remove(wrapper.rawPkg)\n", "")],
    # a late init on a destroyed service is handled as a live one (2026-11-21)
    "lateinit": [("            if (destroyed) { try { cell[0]?.shutdown() } catch (_: Throwable) {}; return }\n", ""),
                 ("        if (destroyed) return\n        engineSettled()\n        initializingIndex++", "        engineSettled()\n        initializingIndex++")],
    # a client still connecting is not remembered
    "nopending": [("if (!done.get()) cell[0]?.let { pendingClients.add(it) }", "")],
    # the walk's end does not ask the screen reader back
    "norecall": [("            recallScreenReader(this, recallWhy)\n", "")],
    # a silence is a silence: the package manager is never asked which one it was (J-21)
    "noinstall": [("val installed = EngineFinder.isTtsEngine(applicationContext, wrapper.rawPkg, whenUnknown = true)",
                   "val installed = true")],
    # "not installed" does not stop the next restore from trying anyway (J-21)
    "nonotinstalled": [("            if (wrapper.notInstalled) { EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { \"restoreTts \" + wrapper.pkg + \" (\" + why + \"): its package is not installed any more\" }; return }\n", "")],
    # the init's own time is not logged, so the bound can never be measured (J-21)
    "notiming": [("EasyVoiceLogger.error(EasyVoiceLogger.TAG,\n                \"restore init for \" + wrapper.pkg + \" answered after \" + (SystemClock.uptimeMillis() - armedAt) + \" ms\")", "")],
    # an engine missing before the walk has begun is added and restored
    "noinitwait": [("if (!initDone || initializingIndex < walkList.size) return", "if (initializingIndex < walkList.size) return")],
}
neg = os.environ.get("EV_NEG", "")
if neg:
    for a, b in NEG[neg]:
        if a not in body: sys.exit("negative " + neg + ": pattern not found: " + a)
        body = body.replace(a, b)
# The restore's own bound is the app's, read out of the file rather than copied,
# so the harness keeps measuring whatever number the service actually uses (J-21).
m = re.search(r"^private const val RESTORE_INIT_BOUND_MS = (\d+L)", text, re.M)
if not m: sys.exit("no RESTORE_INIT_BOUND_MS in the service")
with open(out, "w", encoding="utf-8") as f:
    f.write('@file:Suppress("UNUSED_PARAMETER", "UNUSED_VARIABLE", "NAME_SHADOWING", "unused", "UNCHECKED_CAST")\n')
    f.write("const val RESTORE_INIT_BOUND_MS = " + m.group(1) + "\n")
    f.write(open(driver, encoding="utf-8").read().replace("//LIFTED//", body).replace("//LIFTED-ROUTE//", route_obj))
