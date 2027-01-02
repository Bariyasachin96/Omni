# Lifts the REAL speaking machinery of EasyVoiceTtsService.kt -- the whole speak
# loop of onSynthesizeTextImpl (from releaseWaitWithoutSpeaking to the first
# speakChunk), the empty-text flush before it, onStop(), onEngineProcessGone,
# the end-synthesis helpers and EngineWrapper -- out of TWO versions of the
# file into two fake services, OldSvc and NewSvc, run by Driver.kt against an
# AOSP-shaped engine on one virtual clock. See run.sh.
import os, re, sys
old_file, new_file, driver, out = sys.argv[1:5]
NEG = os.environ.get("EV_NEG", "")

# WHAT THE HARNESS WAS LOOKING FOR, WHEN IT IS NOT THERE (2026-12-23). A lift that
# loses its anchor used to die with a bare "ValueError: substring not found", and
# the compile gate's annotation prefixes the harness path, so a red run read
# "tools/verify/speakpipe/run.sh: ValueError: substring not found" - it named the
# harness but not the thing that moved, which is most of the value of naming it.
# The gate proves this every time it bites: on instinct/harness-compile-break one
# line of the app (speakChunk(true) -> speakChunk(first = true)) is enough.
class Source(str):
    """A source file whose .index() says which literal it could not find."""
    def __new__(cls, text, path):
        self = super().__new__(cls, text)
        self.path = path
        return self
    def index(self, needle, *rest):
        try:
            return super().index(needle, *rest)
        except ValueError:
            sys.exit(
                "speakpipe: the app no longer contains the code this harness lifts.\n"
                "  looked for: %r\n"
                "  in:         %s\n"
                "  the app moved under the harness: update tools/verify/speakpipe/gen.py"
                % (needle, self.path))

def source(path):
    return Source(open(path, encoding="utf-8").read(), path)

def block_from(text, start):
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
        elif c == "'" and text[j+2] == "'":
            j += 2
        j += 1

def fun(text, sig):
    i = text.index(sig)
    return block_from(text, i)

def lift(path, cls):
    t = source(path)
    # the speak loop
    # THE SIGNATURE IS NOT THE ANCHOR (2026-12-26, run 51967678549). This was the whole line, including
    # "(why: String) {", so b844ab4f giving the function a second parameter -- code: Int = TextToSpeech.ERROR_*,
    # so each caller can pass the failure it means -- moved the app under the harness and speakpipe died with
    # "the app no longer contains the code this harness lifts". The lift is a REGION from this function to the
    # first speakChunk(true), so what it needs is where the function STARTS: the name and its open bracket,
    # and the parameters can grow without the anchor moving.
    a = t.index("        fun releaseWaitWithoutSpeaking(")
    b = t.index("        speakChunk(true)\n", a) + len("        speakChunk(true)\n")
    region = t[a:b]
    # the empty-text flush (and the per-utterance reset above it): the reset
    # was one line before 2026-11-04, and is a block taking the generation and
    # the stop count with it since
    old_reset = "        synchronized(syncLock) { isStopped = false; isFlushed = false; syncLock.notifyAll() }"
    # THE MARKER MUST EXIST IN BOTH FILES (2026-12-30): the drop rule's own lines are gone from the new tree, so the
    # anchor is the one line both versions still have - the identity block's first declaration.
    new_reset = "        val myGeneration: Int\n"
    p = t.index(old_reset) if old_reset in t else t.index(new_reset)
    # the branch ends with startAndFinish (refs before 2026-10-14) or with a
    # done() that never starts the callback (the tree since)
    ends = [e for e in ("            startAndFinish(callback)\n            return\n        }\n",
                        "            if (callback?.hasFinished() == false) callback.done()\n            return\n        }\n")
            if t.find(e, p) >= 0]
    q = min(t.index(e, p) + len(e) for e in ends)
    # since 2026-11-04 the question about a stop that came between utterances follows it
    probe_end = 'this one is spoken" }\n        }\n'
    if t.find(probe_end, q) >= 0 and t.find(probe_end, q) - q < 4000:
        q = t.index(probe_end, q) + len(probe_end)
    prelude = t[p:q]
    # an utterance's callback is finished by startAndFinish (refs before
    # 2026-10-14, which also STARTED it) or by finishCallback (done() alone)
    end_fn = "finishCallback" if "    private fun finishCallback(" in t else "startAndFinish"
    # releaseHeldEngine is lifted for the NEW arm only: endSynthesis performs a deferred release since 2026-12-24.
    # The old arm's copy stops an engine service; the fake driver has no such thing, and the new copy no longer does.
    def lifted(name):
        if name == "releaseHeldEngine" and "val started = engineServicesStarted.remove(pkg)" in t:
            return ""
        return fun(t, "    private fun " + name + "(")
    # startCallback IS THE HARNESS'S OWN COPY NOW (2026-12-30): the app deleted it with the keep-alive, its only
    # caller, so there is nothing left to lift. The NEG=="start" control still has to plant a function of exactly that
    # shape - "the engine's onStart starts the callback again: an AudioTrack per utterance" - so the copy is written
    # here, verbatim as the app had it, and the app's is not lifted. A lift of a function the tree no longer has would
    # otherwise fail the build by name, and the tempting fix would be to drop the control.
    START_CALLBACK = '''    private fun startCallback(callback: SynthesisCallback?) {
        if (callbackRate <= 0) return
        if (callback?.hasStarted() == false) callback.start(callbackRate, android.media.AudioFormat.ENCODING_PCM_16BIT, 1)
    }'''
    funs = [START_CALLBACK, fun(t, "    private fun " + end_fn + "("),
            fun(t, "    private fun endSynthesis("), fun(t, "    private fun unlockSynthesis("),
            fun(t, "    private fun onEngineProcessGone("), lifted("releaseHeldEngine"), fun(t, "    override fun onStop() {"),
            fun(t, "    inner class EngineWrapper(")]
    # writeToCallback is where the sound actually reaches the callback (2026-12-23):
    # the loop calls it, and it is the function whose 100% branch the volume change
    # touched, so the lift has to carry it.
    # THE SWITCH APPLIED TO THE CLIENT (2026-12-30, 0157): the new tree's one helper, lifted because the speak path calls
    # it and the call must be the app's own, not a stand-in that answers for it. The old arm has no such function and its
    # region does not call one, so this is guarded the same way writeToCallback is.
    if "    private fun applyAudioAttributes(" in t:
        funs.insert(0, fun(t, "    private fun applyAudioAttributes("))
    if "    private fun writeToCallback(" in t:
        funs.append(fun(t, "    private fun writeToCallback("))
    # THE TWO HELPERS THE LOOP NOW CALLS (2026-12-23): the speaking path stopped
    # repeating the dual-mode language rule at three places and asks dualLoadLang and
    # effectiveLangOf instead (J-51, J-29), so the lift has to carry them the same way
    # it carries writeToCallback. Both are expression-bodied, so the lift runs to the
    # end of the expression and not to the first closing brace: effectiveLangOf's
    # when closes and its else follows on the same line.
    # THE ID THE CALLBACK IS KEYED BY (2026-12-25, run 51660104995): callbackId was one hand-built string at each
    # call site until it became one function, so the lifted loop calls a member the lift did not carry and speakpipe
    # stopped building: "Check.kt:4307:30: error: unresolved reference 'callbackId'". It is expression-bodied, which
    # is why it goes through this loop rather than through fun(): fun() would start at the if's brace and lift half of it.
    for extra in ("dualLoadLang", "effectiveLangOf", "callbackId"):
        m = re.search(r"(?m)^    private fun " + extra + r"\(", t)
        if not m: continue
        out = []; depth = 0; started = False
        for ln in t[m.start():].split("\n"):
            out.append(ln)
            depth += ln.count("{") - ln.count("}")
            if "{" in ln: started = True
            if started and depth <= 0:
                tail = ln[ln.rfind("}") + 1:].strip()
                if tail == "" and ln.rstrip().endswith("else"): continue
                break
        funs.append("\n".join(out).rstrip())
    one = re.search(r"    private fun normPkg\(pkg: String\): String = .*\n", t).group(0)
    two = re.search(r"    private fun isSameEnginePkg\(one: String, other: String\): Boolean =\n.*\n", t).group(0)
    members = "\n".join(funs) + "\n" + one + two
    members = members.replace("override fun onStop() {", "fun svcOnStop() {")
    members = re.sub(r"val stopExec: java\.util\.concurrent\.ThreadPoolExecutor =.*?prestartCoreThread\(\) \}\n",
                     "val stopExec = SimExec(this@" + cls + ", pkg)\n", members, flags=re.S)
    if "stopExec: java" in members: sys.exit("stopExec not replaced in " + path)
    # THE CALLBACK'S OWN STATE IS A CLASS FIELD THE LIFT DOES NOT COPY (2026-12-23):
    # the announcements work moved callbackRate and
    # callbackCarriesAudio into the class body, so the lifted region used them
    # without declaring them and the harness stopped compiling. Lift the field as
    # the app declares it (the same shape, minus `private`), rather than inventing one.
    # THE STOP COUNT AN UTTERANCE BEGAN WITH (2026-12-26, run 51967048861). d43c5478 added
    # stopsAtUtteranceStart to the class body and finishCallback reads it instead of stopsAtLastEnd,
    # so the lifted finishCallback called a member the lift did not carry and speakpipe stopped
    # building: "Check.kt:2908:60: error: unresolved reference 'stopsAtUtteranceStart'". Its two
    # siblings, stopsSeen and stopsAtLastEnd, sit in Driver.kt's SVC TEMPLATE because the DRIVER
    # writes them at an utterance's end; this one is written only by the lifted reset and read only
    # by the lifted finishCallback, so it is copied here as the app declares it -- its 0L is the
    # app's own initial value, not a stand-in -- and the app stays the one place it is defined.
    # endedByEngine (2026-12-27) is the utterance's own callback: endSynthesis marks it in the same synchronized
    # block as the wake, speakChunk reads it with `===` and clears it, and every write of it is inside lifted
    # code - so it is COPIED as the app declares it, and it is never a reason to drop endSynthesis or speakChunk
    # from the list above.
    # THE STOP'S GENERATION (2026-12-29, run 52554333540). 0061 replaced the first chunk's probe with the generation
    # onStop records, and that field is written by the lifted onStop and read by the lifted first-chunk block, so the
    # lift has to carry it: "Check.kt:3097:17: error: unresolved reference 'lastStoppedGeneration'". It is copied as
    # the app declares it, with the app's own -1, not a stand-in - nothing here may change what the code compares.
    for fld in ("callbackRate", "callbackCarriesAudio", "stoppedByClient", "endedByEngine",
                "lastStoppedGeneration"):
        m = re.search(r"(?m)^    (?:@Volatile )?private var " + fld + r"[^\n]*$", t)
        if m: members = members + "\n    " + m.group(0).strip().replace("private ", "")
    # synthesizingNow IS THE COMPANION'S, AND onStop READS IT NOW (2026-12-30): the lifted onStop tells a stop that
    # interrupted an utterance (synthesizingNow true) from one that arrived with nothing in flight, and the companion
    # object is not lifted, so the field is copied here with the app's own default. It changes nothing this harness
    # measures beyond that comparison: the driver's own clock never reads it.
    if "var synthesizingNow" in t:
        members = members + "\n    @Volatile var synthesizingNow = false"
    else:
        sys.exit("synthesizingNow not found in " + new_file)
    # A NEW CLASS FIELD IN THE SERVICE IS THIS HARNESS'S SHARPEST EDGE (2026-12-26). The lift is a NAMED SET: the
    # functions listed above, plus the class fields copied or injected down here. A field added to
    # EasyVoiceTtsService that the lifted region reads therefore stops the harness COMPILING - loudly, naming the
    # field - and that is the good outcome. The bad outcome is the tempting fix: dropping the function that reads
    # it from the list above, which makes the harness compile again and measure less, with nothing in any log to
    # say a case was lost. So when this file stops compiling on a symbol it does not know, the question is not
    # "which function can go" but "what does the app now hold in the class body, and how does the lift carry it":
    # copy the field as the app declares it (callbackRate and its two neighbours above), or inject it with a
    # constant ONLY when a comment here says what that constant cannot change and which emulator run proves the
    # behaviour instead (probeTrackRate below).
    # LIFTFIELDS-STANDIN: probeTrackRate -- the app reads it from AudioManager, which this model does not have, so no platform value is available to copy. The number cannot change anything this harness measures: the fake SynthesisCallback answers start() on STOPPED alone, as AOSP does, so no case turns on the value. A case that ever does must take the rate from the platform (AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE) rather than choose one.
    # THE PROBE'S OWN TRACK RATE (2026-12-25): the app reads it from AudioManager, which this model does not have,
    # and the number cannot change anything it measures -- the fake SynthesisCallback answers start() on STOPPED
    # alone, as AOSP does -- so the lifted loop is given the field with a constant body instead of the platform read.
    # THE ATTRIBUTES THE APP HANDS EVERY PATH (2026-12-30, 0157). The harness used to stand in for this object with a
    # blank one, which is why it could not see a change of usage or content type: the stand-in answered for the app. It
    # is lifted instead, as the app declares it, so the values the check reads are the app's own and a change in the app
    # reaches them. The declaration is one lazy builder in both trees, so the same shape is copied for both arms.
    # A ONE-LINE FIELD IS STILL A FIELD, AND THIS USED TO SWALLOW ITS NEIGHBOUR (2026-12-30). The pattern matched
    # `by lazy {` through the next line that is just `    }`, which was right while the body was a block. 0157a made it
    # one line (`by lazy { SpeechRoute.accessibility }`), so the lazy match ran on to the next closing brace in the file:
    # at f1c780cc that was callerPackageOf, and when the caller block was deleted at e61fa57c it became buildNotification,
    # which reads FOREGROUND_CHANNEL_ID - and the lift-fields step went red on a field this harness never meant to carry.
    # The one-line form is matched first, exactly, so the lift carries the field and nothing after it; the block form is
    # kept for the old ref, whose field is still written across several lines.
    m = re.search(r"(?m)^    private val accessibilitySpeech: AudioAttributes by lazy \{.*?\}[ \t]*$", t)
    if not m:
        m = re.search(r"(?m)^    private val accessibilitySpeech: AudioAttributes by lazy \{.*?\n    \}\n", t, re.S)
    if not m: sys.exit("accessibilitySpeech not found in " + path)
    # THE PRELUDE MAY ALREADY CARRY IT (2026-12-30): the lifted region is a slice of the file, and a helper that sits
    # between the flush and the speak path is inside it. Copying it again is a conflicting-overloads error, and it is the
    # same declaration either way, so the region's copy wins and the member is skipped.
    if m.group(0).strip() not in prelude and m.group(0).strip() not in region:
        members = members + "\n" + m.group(0).replace("    private val", "    val", 1)
    # THE OTHER TWO MEMBERS THE IN-APP PATH NEEDS, MATCHED EXACTLY (2026-12-30). They used to arrive by accident: the
    # pattern above ran past accessibilitySpeech and carried mediaSpeech, inAppAttributes and - after the caller block
    # was deleted - a whole notification function with it, which is what the lift-fields step caught. Matched one by one,
    # the lift carries what the speak path calls and nothing that merely sits next to it. The app's own no-argument
    # inAppAttributes is what makes the region's calls resolve to the app's answer instead of the template's stand-in.
    for _pat in (r"(?m)^    private val mediaSpeech: AudioAttributes by lazy \{.*?\}[ \t]*$",
                 r"(?m)^    private fun inAppAttributes\(\): AudioAttributes = [^\n]*$"):
        _mm = re.search(_pat, t)
        if _mm and _mm.group(0).strip() not in prelude and _mm.group(0).strip() not in region:
            members = members + "\n" + _mm.group(0).replace("    private ", "    ", 1)
    # THE PAIR NOW HAS ONE OWNER (2026-12-30, 0157b): the service delegates to SpeechRoute, so the harness lifts the
    # owner itself - the same object the app compiles, not a stand-in that answers for it. A missing owner file stops the
    # harness loudly instead of silently giving the pair a second definition.
    # The OLD arm has no owner file and its service declares the pair itself, so the owner is lifted when it is there.
    # A tree that delegates to SpeechRoute without shipping it does not compile in the harness either, which is the loud
    # failure this needs - not a silent second definition.
    owner = os.path.join(os.path.dirname(path), "SpeechRoute.kt")
    if os.path.isfile(owner) and "object SpeechRoute {" not in prelude and "object SpeechRoute {" not in region:
        o = open(owner, encoding="utf-8").read()
        m = re.search(r"(?ms)^object SpeechRoute \{.*?^\}\n", o)
        if not m: sys.exit("SpeechRoute object not found in " + owner)
        members = members + "\n" + m.group(0)
    # THE IN-APP PATH'S OWN ANSWER (2026-12-30, 0157). This is the second stand-in the same break found: the driver
    # answered inAppAttributes() with the accessibility object, so a change to what the in-app path hands its engine
    # moved nothing in the harness - measured, not guessed: the break to USAGE_MEDIA left attrWrong at 0. When the app
    # declares the no-argument form, the lift copies it and the driver's stand-in is dropped (see svc()). The OLD tree's
    # three-branch form still needs the stand-in: it reads requestParams through BundleCompat, which this model has no
    # equivalent for, and it is not the arm under test.
    m = re.search(r"(?m)^    private fun inAppAttributes\(\): AudioAttributes = [^\n]*\n", t)
    # THE DECISION IS MADE AFTER THE BODY IS BUILT (2026-12-30): the lifted region and prelude are slices of the same
    # file and a helper that sits between them lands in both, so "is it already there" can only be asked once the body
    # exists. Two copies is a conflicting-overloads error, and they are the same function - the app's own either way.
    inapp_chunk = m.group(0) if m else None
    if "probeTrackRate" in region:
        members = members + "\n    val probeTrackRate = 16000\n"
    body = prelude + "\n        //REST//\n" + region
    # THE PRELUDE AND THE REGION ARE SLICES THAT CAN OVERLAP (2026-12-30). In this tree the flush and the speak loop are
    # contiguous and the route helpers sit between them, so the same three declarations appear twice in the body and
    # Kotlin refuses two identical members. They are the same code either way, so the second copy is dropped - by name,
    # for these declarations only, so nothing else is silently deduplicated.
    _seen = set(); _out = []
    for _ln in body.split("\n"):
        _k = _ln.strip()
        if _k.startswith(("private fun inAppAttributes():", "private val mediaSpeech:", "private val accessibilitySpeech:")):
            if _k in _seen: continue
            _seen.add(_k)
        _out.append(_ln)
    body = "\n".join(_out)
    # NOTHING IS COPIED: in this tree the declaration is inside the lifted slice itself (it sits between the flush and the
    # speak loop), so the body already carries the app's own function. Copying it again was a conflicting-overloads error,
    # and a members copy would also shadow the one the region needs. The template's stand-in is dropped by svc() below,
    # which is what keeps the new arm from having two answers.
    for s, r in [("android.os.Bundle", "Bundle"), ("android.speech.tts.Voice", "Voice"), ("android.media.AudioManager", "AudioManager"),
                 ("android.util.Log.w", "FakeLog.w"), ("android.media.AudioFormat.ENCODING_PCM_16BIT", "2"),
                 ("java.util.Locale", "Locale")]:
        body = body.replace(s, r); members = members.replace(s, r)
    return members, body, end_fn

om, ob, oend = lift(old_file, "OldSvc")
nm, nb, nend = lift(new_file, "NewSvc")
# Per-app voice (2026-11-10) is resolved above the lifted region. The first
# version gated the loop on appForced/appVoice; the per-language one (same day)
# on appChunkVoices, the chunks spoken with an app's voice. Until 2026-11-19
# speakpipe tested only the switch-OFF path (the feature adds nothing to the
# loop when it is off -- the owner's guarantee, "dusri app mein result sem
# milega", still checked by every scenario without an app); since, half the
# scenarios have an app in front (Scenario.appSetup) and REST forces its
# chunks as onSynthesizeTextImpl does.
def stub_app(body):
    if "appForced" in body:
        body = "        val appForced = false\n        val appVoice: LangStore.AppVoice? = null\n" + body
    if "appChunkVoices" in body:
        body = "        val appChunkVoices = java.util.IdentityHashMap<TextChunk, LangStore.AppLangVoice>()\n" + body
    # the app's Backup TTS (second pass, same day) names the app in front
    if "appSetup" in body:
        body = "        val appSetup: LangStore.AppSetup? = run.sc.appSetup\n" + body
    return body
ob = stub_app(ob)
nb = stub_app(nb)
before = (nm, nb)
if NEG == "nosink":
    # THE IN-APP CALLBACK PATH, TURNED OFF ON PURPOSE (2026-12-29, 0076). The app hands an in-app chunk to the
    # client's callback only when it sets the sink, so removing the sink is the one mutation that makes the harness's
    # new named check fail by itself: "no in-app chunk reached the client's callback". Without this control the check
    # could pass for the wrong reason - the sim calling a sink the app never set - and nothing would say so.
    nm = nm.replace("if (direct) sink = { pcm, rate -> writeToCallback(callback, pcm, rate, voiceGain) }",
                    "if (false) sink = { pcm, rate -> writeToCallback(callback, pcm, rate, voiceGain) }", 1)
elif NEG == "noflushgen":
    # the stop rule without the flushed-generation test: always skip a spent order
    nm = nm.replace("if (forGeneration >= 0 && flushedGeneration > forGeneration) {",
                    "if (forGeneration >= 0 && forGeneration != synthesisGeneration) {", 1)
elif NEG == "nocancel":
    # an error of the chunk in front leaves the queued one playing
    nb = nb.replace("""                    if (queued != null && queued.wrapper === wrapper) {
                        try { wrapper.tts?.stop() }""", """                    if (queued != null && queued.wrapper === wrapper && System.nanoTime() < 0) {
                        try { wrapper.tts?.stop() }""", 1)
    nb = nb.replace("""                        if (myGeneration != synthesisGeneration || isStopped || isFlushed) return@post
                        cancelAhead(true)""", """                        if (myGeneration != synthesisGeneration || isStopped || isFlushed) return@post""", 1)
elif NEG == "nodefer":
    # an early failure of the queued chunk handled at once, while the one in front plays
    nb = nb.replace("if (mine != null && mine.deferFailure(code, n)) return", "if (false) return", 1)
elif NEG == "nodeathback":
    # an engine death does not take the queued chunk back
    nb = nb.replace("                    cancelAhead(false)\n                    retryChunkElsewhere(rawPkg", "                    retryChunkElsewhere(rawPkg", 1)
elif NEG == "otherengine":
    # queue ahead even when the next chunk goes to another engine: both checks
    # (the early one, and the commit's since 2026-11-04 -- with that one left in,
    # removing the early one changes only when the chunk's "speak 2" line comes)
    nb = nb.replace("            if (wrapper.pkg != speakingPkg) return\n", "", 1)
    nb = nb.replace("myGeneration == synthesisGeneration && !isStopped && !isFlushed && speakingPkg == wrapper.pkg",
                    "myGeneration == synthesisGeneration && !isStopped && !isFlushed", 1)
elif NEG == "norate":
    # the queued chunk keeps the playing chunk's rate
    # THE LINE AFTER IT CHANGED (2026-12-24): this replacement used to require "val expectedId =" on the next line, and
    # a comment sits there now - so the mutation matched nothing and the control had stopped controlling (the guard at
    # the end of this file is what said so). It now names only the call it means, which is what the negative is about.
    # THE SITE IT NAMES CHANGED SHAPE (2027-01-02): rate and pitch are pushed only when they differ now, so the call this
    # negative removes is the guarded one. That line stands at BOTH push sites - the queued-ahead chunk and the first
    # chunk of an utterance - and replace(count=1) takes the FIRST in the file, which is the queued-ahead one this
    # negative has always meant. With it gone the queued chunk is spoken at whatever rate the chunk in front left.
    nb = nb.replace("            if (wrapper.rateFor != finalRate) { tts.setSpeechRate(finalRate); wrapper.rateFor = finalRate }", "", 1)
elif NEG == "nobackup":
    # the per-language Backup TTS answer ignored: the hand-over never happens
    nb = nb.replace("if (!backupFor(lang) ||", "if (true ||", 1).replace("if (!backupFor(currentPairLang)) return false", "return false", 1)
elif NEG == "stalewins":
    # a stale prefetch is not told it is stale
    nb = nb.replace("loadLanguage(lang, \"\", \"\", true, stale)", "loadLanguage(lang, \"\", \"\", true, null)", 1)
elif NEG == "nodone":
    # an utterance's callback never finished: the caller would hang on it
    nm = nm.replace("    private fun finishCallback(callback: SynthesisCallback?) {\n        if (callback?.hasFinished() == false) callback.done()", "    private fun finishCallback(callback: SynthesisCallback?) {\n        if (callback?.hasFinished() == false && System.nanoTime() < 0) callback.done()", 1)
elif NEG == "start":
    # the engine's onStart starts the callback again: an AudioTrack per utterance
    nb = nb.replace("                        // No callback.start() here any more: see finishCallback.\n", "                        startCallback(callback)\n", 1)
elif NEG == "nopost":
    # the next chunk is never prepared while this one speaks, waiting or not
    nb = nb.replace("if (synchronized(chunkQueue) { chunkQueue.isNotEmpty() }) {\n                            speakHandler.post", "if (false) {\n                            speakHandler.post", 1)
elif NEG == "nogap":
    # GONE WITH THE DROP RULE (2026-12-30): there is no stoppedBeforeStart left to disable. The negative is kept as a
    # named no-op so a script that asks for it fails loudly here rather than silently measuring nothing.
    sys.exit("EV_NEG=nogap: the drop rule it broke was deleted on 2026-12-30; there is nothing to disable")
elif NEG == "nocommit":
    # the commit does not look at the flags: a chunk is spoken after the interrupt
    nb = nb.replace("if (myGeneration != synthesisGeneration || isStopped || isFlushed) false\n                        else { speakingPkg = pkg; true }",
                    "if (myGeneration != synthesisGeneration) false\n                        else { speakingPkg = pkg; true }", 1)
    nb = nb.replace("            if (isStopped || isFlushed) return\n            wrapper.listenerSet = true", "            wrapper.listenerSet = true", 1)
elif NEG == "nosecond":
    # nobody stops the chunk when the stop thread got there first
    nb = nb.replace("if (isFlushed) { wrapper.stop(myGeneration); return@Runnable }", "if (isFlushed) { return@Runnable }", 1)
    nb = nb.replace("if (isFlushed) { wrapper.stop(myGeneration); return }", "if (isFlushed) { return }", 1)
elif NEG == "noappparams":
    # a chunk queued ahead with an app's voice reads at the language's rate, pitch and volume
    nb = nb.replace("val voiceParams = nextApp?.let { intArrayOf(it.speed, it.pitch, it.volume) } ?: LangStore.voiceParamsFor(effectiveLang)",
                    "val voiceParams = LangStore.voiceParamsFor(effectiveLang)", 1)
elif NEG == "noappload":
    # the app voice is marked as loaded ahead, but not loaded
    nb = nb.replace('if (live) loadVoice(engine, forcedLocale, next.forcedVariant ?: "", false, exact = true)', "", 1)
elif NEG == "appexactfalse":
    # the app voice is loaded ahead as a language's (not exact)
    nb = nb.replace('loadVoice(engine, forcedLocale, next.forcedVariant ?: "", false, exact = true)', 'loadVoice(engine, forcedLocale, next.forcedVariant ?: "", false, exact = false)', 1)
elif NEG == "nogenguard":
    # a late error of an older utterance's chunk ends the current one
    nb = nb.replace("if (myGeneration == synthesisGeneration) endSynthesis(callback, n) else finishCallback(callback)", "endSynthesis(callback, n)", 1)
elif NEG == "firstparam":
    # the old rule: a dual-mode utterance's first chunk reads at the request's
    # language's (English's) rate, pitch and volume
    nb = nb.replace("val paramLang = if (bypassed) chunk.iso3() else effectiveLang",
                    "val paramLang = if (bypassed) chunk.iso3() else if (first && modeInt == 1) \"eng\" else effectiveLang", 1)
elif NEG == "nopipercancel":
    # a Piper chunk queued ahead is not taken back when the chunk in front fails
    nb = nb.replace("try { PiperEngine.cancel(piper) }", "try { if (System.nanoTime() < 0) PiperEngine.cancel(piper) }", 1)
elif NEG == "noheld":
    # a Piper chunk queued ahead is not held: it plays at once, under the chunk in front
    nb = nb.replace("expectedId, listener, voice.speaker,\n                held = true)", "expectedId, listener, voice.speaker,\n                held = false)", 1)
elif NEG == "nopiperstop":
    # an interrupt does not stop a Piper chunk queued ahead behind another engine's chunk
    nm = nm.replace("piperAhead = piperAheadGeneration == stoppingGeneration", "piperAhead = false", 1)
elif NEG == "nopromotecommit":
    # a Piper chunk let play without its commit: speakingPkg keeps the engine of the chunk before
    nb = nb.replace("if (ok) speakingPkg = queued.wrapper.pkg", "if (ok && System.nanoTime() < 0) speakingPkg = queued.wrapper.pkg", 1)
elif NEG == "nostartheld":
    # a Piper chunk queued ahead is never let play
    nb = nb.replace("try { PiperEngine.startHeld(piper) }", "try { if (System.nanoTime() < 0) PiperEngine.startHeld(piper) }", 1)
elif NEG == "counterdecides":
    # THE DROP ITSELF, PUT BACK (2026-12-25): the counter decides without asking the callback, so a late stop of the
    # utterance before swallows the next one - the state differ's 88372 baseline was measured in. If the fix is the
    # fix, this negative puts that number back.
    nb = nb.replace("callback.start(probeTrackRate, 2, 1)", "TextToSpeech.ERROR", 1)
elif NEG == "probespeaks":
    # THE OTHER TRADE (2026-12-25): the callback is still asked, and the utterance speaks whatever the answer was, so
    # a genuinely stopped one is heard and holds the next behind it. raceNewHeard[1] must rise above 0, which is what
    # proves the "must not speak" half is a check and not a comment.
    nb = nb.replace("if (probe != TextToSpeech.SUCCESS) {", "if (probe != TextToSpeech.SUCCESS && System.nanoTime() < 0) {", 1)
elif NEG == "heldwait":
    # THE BREAK IS IN THE HARNESS'S OWN COUNTING, NOT IN THE LIFTED SOURCE (2026-12-31). Driver.kt reads EV_NEG=heldwait
    # itself and puts the old "every late start" counting back, so there is nothing here to rewrite. Named here because
    # this file is the one place the accepted negatives are listed, and an unlisted one exits "unknown EV_NEG" before
    # anything is generated - which is what happened to this negative the first time the gate ran it.
    pass
elif NEG:
    sys.exit("unknown EV_NEG " + NEG)
if NEG and (nm, nb) == before and NEG != "heldwait":
    sys.exit("EV_NEG " + NEG + " changed nothing")
REST = """        val bypassed = false
        val workStart = 0L
        // THE OLD ARM'S SWITCH (2026-12-30): these two are read by OldSvc's empty-text flush, which still has the
        // force/strip decision in it. Emitted for the OLD class only: the new service reads neither, and a lift that
        // declared them for the new arm would describe a mechanism the real service no longer has.
        //OLDFLAGS-REST//
        val chunks = plan.chunks.map { TextChunk(it.text, it.lang, typeCode = it.type) }
        // An app in front (2026-11-19): its languages' chunks carry the app's
        // engine, locale and variant, and are spoken with its voice -- what
        // onSynthesizeTextImpl's forcing loop does above the lifted region.
        val appInFront = run.sc.appSetup
        if (appInFront != null) for (c in chunks) {
            val v = appInFront.langs.firstOrNull { it.iso3 == c.lang } ?: continue
            c.forcedEngine = v.enginePkg; c.forcedLocale = v.localeTag; c.forcedVariant = v.variant
            appChunkVoices[c] = v
        }
        // the first chunk's language, loaded as each mode's branch does (not for
        // an app's voice: speakChunk's forced load is its load)
        if (plan.firstLoad.isNotEmpty() && (chunks.isEmpty() || !appChunkVoices.containsKey(chunks[0]))) {
            val first = onLoadLanguage(plan.firstLoad, "", "")
            if (first == TextToSpeech.LANG_NOT_SUPPORTED || first == TextToSpeech.LANG_MISSING_DATA) { ENDCB(callback); return }
        }
        val firstChunkParamLang = plan.firstParamLang
        val sysRate = requestRate
        val sysPitch = requestPitch
        synchronized(chunkQueue) {
            chunkQueue.clear()
            chunkQueue.addAll(chunks.mapIndexed { chunkIdx, queued -> (chunkIdx + 1) to queued })
        }
"""
src = source(driver)
a = src.index("// ---- SVC TEMPLATE BEGIN ----"); b = src.index("// ---- SVC TEMPLATE END ----") + len("// ---- SVC TEMPLATE END ----")
tmpl = src[a:b]; src = src[:a] + src[b:]
def svc(name, members, body, end_fn):
    t = tmpl.replace("XSvc", name).replace("//MEMBERS//", members).replace("//BODY//", body.replace("        //REST//\n", REST)).replace("ENDCB(", end_fn + "(")
    # THE OLD ARM'S FLAGS, EMITTED FOR THE OLD CLASS ONLY (2026-12-30): the new service has neither the force field nor
    # the locals, so a lift that declared them for both arms would be describing a mechanism that is not in the tree.
    is_old = (name == "OldSvc")
    # callbackDirect IS THE OLD ARM'S (2026-12-30): the new tree deleted it with the keep-alive, its only reader, and
    # OldSvc's identity block and in-app sink still write it. Emitted for the OLD class only, like the force flag beside
    # it: the new arm's lifted region no longer mentions it, so nothing here can change what the new code does.
    # THE OLD ARM'S STOP COUNTERS (2026-12-30): the new tree deleted them with the drop rule, and 8af0f763's lifted
    # region still declares, increments and compares them. Emitted for the OLD class only, so the old arm builds and
    # behaves exactly as it did - the comparison is meaningless without it - and the new arm has no such state at all.
    t = t.replace("    //OLDFLAGS-MEMBERS//", ("    val forceAccessibilityFlag = false\n    @Volatile var callbackDirect = false\n    @Volatile var stopsSeen = 0L\n    @Volatile var stopsAtLastEnd = 0L") if is_old else "")
    t = t.replace("        //OLDFLAGS-REST//", ("        val isForceAccessibility = forceAccessibilityFlag\n        val isStripAudioAttr = stripAudioAttrFlag" if is_old else ""))
    # the stand-in goes when the lift carried the app's own no-argument inAppAttributes (2026-12-30, 0157): two of them
    # in one class would not compile, and keeping the stand-in is what made the in-app path's attributes unobservable.
    if "private fun inAppAttributes(): AudioAttributes =" in (members + body):
        t = t.replace("    fun inAppAttributes(): AudioAttributes = accessibilitySpeech\n", "")
    return t
src = src.replace("//SERVICES//", svc("OldSvc", om, ob, oend) + "\n" + svc("NewSvc", nm, nb, nend))
# WHETHER THE TREE THIS HARNESS LIFTS LOGS AT ALL (2026-12-27). The driver asserts that the new arm writes no notes
# when the app has no logger, and must not assert it when the app has one - the mistake that cost two days and 88,661
# discarded scenarios was an assertion written against the tree of 2026-12-24 and left standing when 431b05ed brought
# the log back. The answer is read from the file the harness lifts, here, so it moves when the tree moves and the
# driver's SELFCHECK proves it against a real note on every run.
app_logs = "EasyVoiceLogger.debug(" in open(new_file, encoding="utf-8").read()
with open(out, "w", encoding="utf-8") as f:
    f.write('@file:Suppress("UNUSED_PARAMETER", "UNUSED_VARIABLE", "NAME_SHADOWING", "unused", "UNCHECKED_CAST", "DEPRECATION", "UNUSED_VALUE", "ASSIGNED_BUT_NEVER_ACCESSED_VARIABLE", "PLATFORM_CLASS_MAPPED_TO_KOTLIN", "UNREACHABLE_CODE", "SENSELESS_COMPARISON")\n')
    f.write(src)
    # at the END, because the driver's own imports must stay at the top of the file
    f.write("\n// APP_LOGS: whether the tree this harness lifts calls EasyVoiceLogger.debug at all - written by gen.py\n")
    f.write("const val APP_LOGS = " + ("true" if app_logs else "false") + "\n")
    # THE STAND-IN, WHERE THE READER IS (2026-12-29). probeTrackRate is a number this harness chose, so it says so
    # here, in the file it writes, where tools/ci/liftfields.py and any person reading the generated Kotlin will
    # find it - not only in the generator they would have to think to open.
    f.write("\n// LIFTFIELDS-STANDIN: probeTrackRate -- the app reads it from AudioManager, which this model does not "
            "have, so no platform value is available to copy.\n")
    f.write("// The number cannot change anything this harness measures: the fake SynthesisCallback answers start() on "
            "STOPPED alone, as AOSP does, so no case turns on the value.\n")
    f.write("// A case that ever does must take the rate from the platform (AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE) "
            "rather than choose one.\n")
