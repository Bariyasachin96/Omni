// Same-engine prefetch, checked before it is written.
//
// The class body below the fakes is lifted VERBATIM from EasyVoiceTtsService.kt:
// loadVoice and every function it reaches, including the failure handlers that
// can stop or shut a client down. Each scenario is run twice:
//
//   OLD  load chunk i+1 AFTER chunk i finished, except when i+1 is on another
//        engine (that prefetch already ships)
//   NEW  load chunk i+1 WHILE chunk i is still being spoken, whatever engine
//
// and the two must speak every chunk with the same engine, language and voice,
// cut no chunk short, and leave every wrapper, every restore and every
// recover request exactly the same.
//
// The fake engine follows AOSP: setLanguage / setVoice change only the
// client's own params (the engine queues its load at QUEUE_ADD, behind what is
// playing), getVoices / getVoice / isLanguageAvailable are plain binder reads,
// and a dead engine answers runAction's error results (-2, null, -1). Only
// stop() and shutdown() reach the utterance that is playing.
import java.util.Locale

object EasyVoiceLogger {
    const val TAG = "t"
    var on = false
    val loggingOn: Boolean get() = on
    inline fun debug(tag: String, msg: () -> String) { if (on) msg() }
    fun error(tag: String, msg: String) {}
    fun isLoggingEnabled() = on
}
object FakeLog { fun w(a: String, b: String, c: Throwable) {} }
fun localeOf(l: String, c: String = "", v: String = ""): Locale = Locale(l, c, v)

class Voice(val name: String, val locale: Locale) {
    // what setLanguageFailed reads since 2026-11-12 (Invert TTS): no voice here
    // is marked as needing a download
    val features: MutableSet<String>? = null
}

val EAGER = System.getenv("EV_NEG") == "eagerengine"
// app voices in the scenarios (EV_APPS=0 leaves them out: the scenarios before 2026-11-19)
val APPS = System.getenv("EV_APPS") != "0"
// the new order loads an app's voice ahead WITHOUT exact (the main variant lookup)
val NOTEXACT = System.getenv("EV_NEG") == "appnotexact"

class FakeEngine(val pkg: String) {
    val voices = LinkedHashSet<Voice>()
    val missingData = HashSet<String>()
    var dead = false
    var boundTo: String? = null
    var playing: Int = -1          // chunk on the speaker right now
    val cut = HashSet<Int>()       // chunks stopped before their end
    var calls = 0                  // binder round trips
    var callsWhilePlaying = 0
    fun call() { calls++; if (playing >= 0) callsWhilePlaying++ }
    fun available(loc: Locale): Int {
        val lang = try { loc.isO3Language } catch (_: Exception) { "" }
        if (lang in missingData) return TextToSpeech.LANG_MISSING_DATA
        val same = voices.filter { try { it.locale.isO3Language == lang } catch (_: Exception) { false } }
        if (same.isEmpty()) return TextToSpeech.LANG_NOT_SUPPORTED
        val c = try { loc.isO3Country } catch (_: Exception) { "" }
        return if (c.isNotEmpty() && same.any { it.locale.isO3Country == c }) 1 else 0
    }
}

class TextToSpeech(val engine: FakeEngine) {
    object Engine { const val KEY_FEATURE_NOT_INSTALLED = "notInstalled" }
    companion object {
        const val SUCCESS = 0; const val ERROR = -1
        const val LANG_AVAILABLE = 0; const val LANG_MISSING_DATA = -1; const val LANG_NOT_SUPPORTED = -2
    }
    var paramLang: Locale? = null
    var paramVoice = ""
    var shut = false
    private fun eagerCut() { if (EAGER && engine.playing >= 0) engine.cut.add(engine.playing) }
    fun isLanguageAvailable(loc: Locale): Int { engine.call(); return if (engine.dead || shut) LANG_NOT_SUPPORTED else engine.available(loc) }
    fun setLanguage(loc: Locale): Int {
        engine.call()
        if (engine.dead || shut) return LANG_NOT_SUPPORTED
        val r = engine.available(loc)
        if (r >= LANG_AVAILABLE) {
            val lang = loc.isO3Language
            val v = engine.voices.first { it.locale.isO3Language == lang }
            paramLang = loc; paramVoice = v.name
            eagerCut()
        }
        return r
    }
    val voices: MutableSet<Voice>? get() { engine.call(); return if (engine.dead || shut) null else LinkedHashSet(engine.voices) }
    val voice: Voice? get() { engine.call(); return if (engine.dead || shut) null else engine.voices.firstOrNull { it.name == paramVoice } }
    // AOSP getLanguage(): no service call, the params' ISO3 language/country/variant
    val language: Locale? get() = if (engine.dead || shut) null else paramLang?.let {
        Locale(try { it.isO3Language } catch (_: Exception) { "" }, try { it.isO3Country } catch (_: Exception) { "" }, it.variant) } ?: Locale("", "", "")
    fun setVoice(v: Voice): Int {
        engine.call()
        if (engine.dead || shut || engine.voices.none { it.name == v.name }) return ERROR
        paramVoice = v.name; paramLang = v.locale
        eagerCut()
        return SUCCESS
    }
    fun stop(): Int { if (engine.playing >= 0) engine.cut.add(engine.playing); return SUCCESS }
    fun shutdown() { shut = true; if (engine.playing >= 0) engine.cut.add(engine.playing) }
    override fun toString() = "tts:" + engine.pkg
}

object EngineFinder {
    fun boundEngineOf(c: TextToSpeech?, expected: String): String = c?.engine?.boundTo ?: expected
    // THE ENGINE'S OWN DEFAULT NAME, AS A SCAN RECORDED IT (2026-12-23, CI health). The load path now asks for
    // it first and sets the voice BY NAME when one was kept, so that setLanguage is not needed for a language
    // whose answer is already known. That map is filled by a scan; these harnesses begin before any scan and
    // model no default names, so the honest stand-in answers "nothing recorded" - which is the documented
    // fall-through to setLanguage, the path these scenarios were written for.
    private val defaultNames = HashMap<String, String>()
    fun knownDefaultVoice(pkg: String, locale: java.util.Locale): String? = defaultNames[pkg + "/" + locale]
    // What the load path records after an engine answers a language with a name: kept so the NEXT load of that
    // language sets the voice by name instead of asking again. The app persists it through LangStore; a harness
    // has no store, so this keeps it for the run - which is exactly what the app's own map does within a process.
    fun rememberDefaultVoice(app: Any?, pkg: String, locale: java.util.Locale, name: String) {
        defaultNames[pkg + "/" + locale] = name
    }
    // The scan's memory of every engine's voices (2026-11-19): what each engine
    // listed when the scenario began, by package. A named voice is set from it.
    var known: Map<String, List<Voice>> = emptyMap()
    fun knownVoice(pkg: String, name: String): Voice? = known[pkg]?.firstOrNull { it.name.equals(name, ignoreCase = true) }
}
class LangEntry(val enginePkg: String, val localeTag: String, val variant: String)
object LangStore {
    var entries = ArrayList<LangEntry>()
    fun entryAt(i: Int): LangEntry? = entries.getOrNull(i)
    // the working tree's index of one engine's languages, in list order (2026-11-20)
    fun entriesOnEngine(enginePkg: String): List<LangEntry> = entries.filter { it.enginePkg == enginePkg }
    // The working tree's one-walk lookup; the old tree walks entryAt itself.
    fun variantForEngineLocale(enginePkg: String, localeTag: String): String? {
        for (e in entries) if (e.enginePkg == enginePkg && e.localeTag == localeTag) return e.variant
        return null
    }
}

class Svc(val engines: List<FakeEngine>) {
    //NOT-MODELLED: onEngineProcessGone -- a recorder standing in for the utterance hand-over: it proves the call
    // happened, never that the state changed. clientIsDead's decision is what this harness measures.
    fun onEngineProcessGone(pkg: String) { events.add("process gone " + pkg) }
    // the engine whose sentence is playing (2026-12-24): onEngineProcessGone reads it, and the lift needs it
    var speakingPkg: String? = null
    // releaseHeldEngine (2026-12-24): the app lets go of an engine that answered with an empty voice list, so
    // the system can build it fresh. It touches SystemClock, stopService and unbindService, none of which exist
    // here, and the lifted code branches on its answer. The stand-in records the call and answers what the
    // scenario sets: the harness measures the decision, not the Android teardown.
    var releasedEngines = 0
    var releaseSays = false
    fun releaseHeldEngine(pkg: String, why: String): Boolean { releasedEngines++; return releaseSays }
    val enginePool = ArrayList<EngineWrapper>()
    var voiceList = ArrayList<String>()
    var parsedVoices: Pair<ArrayList<String>, List<VoiceEntry>>? = null
    var modeInt = 4
    var lastEnginePkg = ""
    var engineIndex = -1
    var voiceLoadFailed = false
    // the kind of that failure (Invert TTS, 2026-11-12); nothing here reads it
    var voiceLoadLasting = false
    // The inbuilt Piper voices (2026-11-25): no engine here is Piper.
    var piperChoice: Any? = null
    fun loadPiper(locale: java.util.Locale, variant: String) { error("no Piper engine in this harness") }
    // (and, 2026-11-26 to 2026-12-02, Ninada): the new code loads every in-app voice through one function
    fun loadInApp(engine: String, locale: java.util.Locale, variant: String) { error("no in-app engine in this harness") }
    val insideLoadVoice = ThreadLocal<Boolean>()
    var synthesisGeneration = 0
    val events = ArrayList<String>()
    fun restoreEngine(pkg: String, why: String) { events.add("restore " + pkg + " / " + why) }
    // THE RECOVER-DEFERRAL, MODELLED AS THE APP DOES IT (2026-12-24). This stand-in used to record an event and
    // nothing else -- the pre-9101d019 app's behaviour -- so the harness passed while the half of the fix that
    // lives in recoverEngineNotReady was never exercised. The app parks the recovery when the engine whose load
    // failed is the one speaking, and endSynthesis performs it; anything else recovers at once, as before.
    var recoverAfterSentence: String? = null
    fun normPkgHarness(p: String) = p.replace("-", "").replace("_", "")
    fun sameEngine(one: String, other: String) = one == other || normPkgHarness(one) == normPkgHarness(other)
    fun recoverEngineNotReady(raw: String) {
        val speakingNow = speakingPkgField
        if (speakingNow != null && raw.isNotEmpty() && sameEngine(speakingNow, raw)) {
            recoverAfterSentence = raw
            events.add("recover deferred " + raw)
            return
        }
        events.add("recover " + raw)
    }
    // THE ENGINE THAT IS SPEAKING (2026-12-24). The app now refuses to stop or shut a client while its own chunk
    // is playing (a failed load used to cut the chunk in the listener's ear), and it defers the teardown to the
    // end of the sentence. That decision reads speakingPkgField and parks the wrapper in stuckAfterSentence, so
    // this stand-in carries both and the harness sets them as the app does: set when a chunk starts speaking,
    // cleared when it ends, with the parked teardown performed there.
    var speakingPkgField: String? = null
    var stuckAfterSentence: EngineWrapper? = null

    // THE ONE SUCCESS TAIL, AS THE APP KEEPS IT (2026-12-23). The lifted setLanguage success lines call
    // languageLoaded now, so the harness carries the same four assignments. The stale-client question inside
    // the app's version is not carried: these harnesses drive the load path, not the client's voice list.
    fun languageLoaded(wrapper: EngineWrapper, locale: java.util.Locale, appLoaded: Boolean) {
        wrapper.localeSet = true
        wrapper.loadSucceeded(locale)
        wrapper.currentVoiceKnown = false
        wrapper.namedBy = 0
        wrapper.appLoaded = appLoaded
    }
//LIFTED//
}

// exact: a chunk with an APP's voice (per-app voice), loaded the way speakChunk
// and prefetchAppVoice load it -- exact, never dedicated, its engine always
// named. Before 2026-11-19 such a chunk was never prefetched at all; since, it
// is loaded while the chunk before it plays, like a language's.
class Target(val pkg: String, val locale: Locale, val variant: String, val dedicated: Boolean, val exact: Boolean = false)
class Scenario(val seed: Long) {
    val rnd = java.util.Random(seed)
    val pkgs = listOf("com.a.tts", "com.b_x.tts", "com.c-y.tts")
    val locs = listOf(Locale("en", "US"), Locale("en", "GB"), Locale("hi", "IN"), Locale("gu", "IN"),
                      Locale("mr", "IN"), Locale("fr", "FR"), Locale("de", ""))
    class EngineSpec(val pkg: String, val voices: List<Pair<String, Locale>>, val missing: Set<String>,
                     val boundTo: String?, val deathAt: Int)
    val nChunks = 2 + rnd.nextInt(6)
    val specs = pkgs.map { p ->
        val vs = ArrayList<Pair<String, Locale>>()
        for (l in locs) if (rnd.nextInt(3) > 0) {
            val k = 1 + rnd.nextInt(2)
            for (j in 0 until k) vs.add(Pair(p.take(5) + "-" + l + "-" + j, l))
        }
        val miss = HashSet<String>(); if (rnd.nextInt(4) == 0) miss.add(locs[rnd.nextInt(locs.size)].isO3Language)
        val death = if (rnd.nextInt(5) == 0) rnd.nextInt(nChunks) else -1
        EngineSpec(p, vs, miss, if (death >= 0 && rnd.nextInt(2) == 0) "com.sachinbaria.easyvoice" else null, death)
    }
    val mode = if (rnd.nextInt(8) == 0) 3 else 4
    val voiceListRaw = ArrayList<String>().apply {
        for (s in specs) for ((n, l) in s.voices) if (rnd.nextInt(4) > 0) add(s.pkg.replace("-", "").replace("_", "") + "#" + l + "#" + n)
    }
    val entries = ArrayList<LangEntry>().apply {
        for (i in 0 until 6) {
            val s = specs[rnd.nextInt(specs.size)]
            val l = locs[rnd.nextInt(locs.size)]
            val name = s.voices.filter { it.second == l }.map { it.first }
            val v = when (rnd.nextInt(4)) { 0 -> "*Default"; 1 -> name.firstOrNull() ?: "*Default"; 2 -> "nope"; else -> name.lastOrNull() ?: "nope" }
            add(LangEntry(s.pkg.replace("-", "").replace("_", ""), l.toString(), v))
        }
    }
    // which chunks carry an app's voice: drawn apart, so the draws above (and
    // every scenario without app voices) are what they were
    private val rndApp = java.util.Random(seed * 31 + 7)
    val targets = (0 until nChunks).map {
        // Runs of the same engine are what the owner's text has (Hindi and
        // Gujarati on one engine), so keep the engine more often than not.
        val s = specs[rnd.nextInt(if (rnd.nextInt(3) == 0) specs.size else 2)]
        val l = locs[rnd.nextInt(locs.size)]
        val name = s.voices.filter { it.second == l }.map { it.first }
        val v = when (rnd.nextInt(5)) { 0, 1 -> "*Default"; 2 -> name.firstOrNull() ?: "x"; 3 -> ""; else -> "nope" }
        val emptyPkg = rnd.nextInt(10) == 0
        val dedicated = rnd.nextInt(8) == 0
        val exact = APPS && rndApp.nextInt(3) == 0
        // an app's voice names its engine and has a variant ("*Default" at least)
        if (exact) Target(s.pkg, l, if (v.isEmpty()) "*Default" else v, false, true)
        else Target(if (emptyPkg) "" else s.pkg, l, v, dedicated)
    }
}

class Outcome(val lines: List<String>, val moved: Int)

fun run(sc: Scenario, newOrder: Boolean): Outcome {
    val engines = sc.specs.map { s -> FakeEngine(s.pkg).apply {
        for ((n, l) in s.voices) voices.add(Voice(n, l)); missingData.addAll(s.missing) } }
    EngineFinder.known = engines.associate { it.pkg to it.voices.toList() }
    val svc = Svc(engines)
    svc.modeInt = sc.mode
    svc.voiceList = ArrayList(sc.voiceListRaw)
    LangStore.entries = ArrayList(sc.entries)
    for (e in engines) { val w = svc.EngineWrapper(e.pkg); w.state = 2; w.tts = TextToSpeech(e); w.listenerSet = true; svc.enginePool.add(w) }
    val out = ArrayList<String>()
    fun load(i: Int, when_: String) {
        val t = sc.targets[i]
        val exact = t.exact && !(NOTEXACT && when_ == "prefetch")
        svc.loadVoice(t.pkg, t.locale, t.variant, t.dedicated, exact)
        out.add("load " + i + " idx=" + svc.engineIndex + " failed=" + svc.voiceLoadFailed + " last=" + svc.lastEnginePkg)
    }
    fun pkgOf(i: Int): String { val p = sc.targets[i].pkg; return if (p.isEmpty()) "" else p.replace("-", "").replace("_", "") }
    var speaking: FakeEngine? = null
    fun speak(i: Int) {
        val idx = svc.engineIndex
        val w = svc.enginePool.getOrNull(idx)
        val c = w?.tts
        if (w == null || c == null || w.state != 2) { out.add("chunk " + i + " not spoken"); speaking = null; return }
        out.add("chunk " + i + " on " + c.engine.pkg + " lang=" + c.paramLang + " voice=" + c.paramVoice)
        c.engine.playing = i; speaking = c.engine
        svc.speakingPkgField = c.engine.pkg
    }
    fun midpoint(i: Int) { for ((k, s) in sc.specs.withIndex()) if (s.deathAt == i) { engines[k].dead = true; engines[k].boundTo = s.boundTo } }
    fun finish(i: Int) {
        val e = speaking ?: return
        val lost = e.dead || i in e.cut
        out.add("chunk " + i + (if (lost) " LOST" else " complete"))
        e.playing = -1; speaking = null
        svc.speakingPkgField = null
        // the teardown a failed load parked while this chunk spoke, performed where the app performs it: after
        // the sentence, when nothing of this engine is playing any more
        // the deferred recovery first, then the deferred teardown: the order endSynthesis performs them in
        svc.recoverAfterSentence?.let { raw ->
            svc.recoverAfterSentence = null
            svc.events.add("recover " + raw + " after the sentence")
        }
        svc.stuckAfterSentence?.let { w ->
            svc.stuckAfterSentence = null
            w.state = -1; w.tts = null
            svc.events.add("let go of " + w.pkg + " after the sentence")
        }
    }
    load(0, "first")
    speak(0)
    var moved = 0
    for (i in 0 until sc.nChunks) {
        midpoint(i)
        val hasNext = i + 1 < sc.nChunks
        // prefetchNextLanguage: never without a next engine; OLD only when that
        // engine is not the one speaking, and never for an app's voice (it was
        // loaded only when its chunk was spoken); NEW always (prefetchAppVoice
        // for an app's voice).
        var prefetched = false
        if (hasNext) {
            val next = pkgOf(i + 1)
            val speakingPkg = speaking?.pkg?.replace("-", "")?.replace("_", "")
            val nextApp = sc.targets[i + 1].exact
            if (next.isNotEmpty() && (newOrder || (!nextApp && next != speakingPkg))) {
                val before = engines.sumOf { it.callsWhilePlaying }
                load(i + 1, "prefetch"); prefetched = true
                moved += engines.sumOf { it.callsWhilePlaying } - before
            }
        }
        finish(i)
        if (!hasNext) break
        if (!prefetched) load(i + 1, "onDone")
        speak(i + 1)
    }
    for (w in svc.enginePool) out.add("wrapper " + w.pkg + " state=" + w.state + " tts=" + (w.tts != null) +
        " locale=" + w.locale + " voice=" + w.voiceName + " localeSet=" + w.localeSet + " refused=" + w.refusedLocale +
        " known=" + w.currentVoiceKnown + " cur=" + w.currentVoice?.name)
    out.addAll(svc.events)
    return Outcome(out, moved)
}

fun main() {
    // The order of loads is the same in both arms; only WHEN they happen
    // differs. So the per-load lines are compared as a sequence, and so are the
    // chunk lines. Interleaving between the two kinds is what moved.
    var differ = 0; var cases = 0; var lost = 0; var moved = 0
    // WHICH ARM LOST THE CHUNK (2026-12-24): "a lost chunk" counted both arms together, so a chunk the OLD order
    // lost read the same as one the NEW order lost. The two are the whole question, so they are counted apart.
    var lostOldOnly = 0; var lostNewOnly = 0; var lostBoth = 0; var deferredReached = 0
    var firstDiff: String? = null
    val n = (System.getenv("EV_CASES") ?: "200000").toInt()
    for (seed in 0 until n) {
        val sc = Scenario(seed.toLong())
        for (logging in listOf(false, true)) {
            EasyVoiceLogger.on = logging
            val a = run(sc, false); val b = run(sc, true)
            cases++
            moved += b.moved
            val ka = a.lines.filter { !it.startsWith("load") } to a.lines.filter { it.startsWith("load") }
            val kb = b.lines.filter { !it.startsWith("load") } to b.lines.filter { it.startsWith("load") }
            if (b.lines.any { it.endsWith(" LOST") }) lost++
            // HOW OFTEN THE RECOVER-DEFERRAL IS REACHED AT ALL (2026-12-24): a fix whose half is never exercised reads
            // as coverage. This count is the evidence, and it is 0 for the scenarios below -- they fail a load between
            // chunks, never while the engine it belongs to is speaking.
            if (a.lines.any { it.startsWith("recover deferred") } || b.lines.any { it.startsWith("recover deferred") }) deferredReached++
            run {
                val lo = a.lines.any { it.endsWith(" LOST") }; val ln = b.lines.any { it.endsWith(" LOST") }
                if (lo && ln) lostBoth++ else if (lo) lostOldOnly++ else if (ln) lostNewOnly++
            }
            if (ka != kb) {
                differ++
                if (firstDiff == null) firstDiff = "seed " + seed + "\nOLD\n" + a.lines.joinToString("\n") + "\nNEW\n" + b.lines.joinToString("\n")
                // ONE NAMED SEED, ON DEMAND (2026-12-24): the harness printed only its first difference, so a seed
                // someone reports by number could not be looked at without guessing. EV_SEED=4227 shows both arms.
                if (System.getenv("EV_SEED")?.split(",")?.mapNotNull { it.trim().toIntOrNull() }?.contains(seed) == true) {
                    println("SEED " + seed + " logging=" + logging + "\nOLD\n" + a.lines.joinToString("\n") + "\nNEW\n" + b.lines.joinToString("\n"))
                }
            }
        }
    }
    println("cases " + cases + ", differ " + differ + ", scenarios with a lost chunk " + lost +
            " (only the old order lost one: " + lostOldOnly + ", only the new order: " + lostNewOnly + ", both: " + lostBoth + ")" +
            ", binder calls moved into playing time " + moved + ", cases that reached the recover-deferral " + deferredReached)
    if (firstDiff != null) {
        println("showing ONE difference (the first of " + differ + "); set EV_SEED=<seed[,seed]> to print a named one")
        println(firstDiff)
    }
    if (differ != 0) System.exit(1)
}

// The inbuilt Piper voices (2026-11-25): their engine name, which no engine of
// this harness has.
object PiperVoices {
    const val ENGINE = "com.sachinbaria.easyvoice.piper"
    const val ENGINE_NAME = "Piper"
}

// Which engine names are voices Easy Voice speaks itself (the app's
// InAppVoices.isInApp): Piper. No engine of this harness is one.
object InAppVoices {
    fun isInApp(pkg: String?): Boolean = pkg == PiperVoices.ENGINE
}
