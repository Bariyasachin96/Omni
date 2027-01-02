// ---- the speak-path simulator (hand-written; the two services are lifted) ----
//
// OldSvc and NewSvc hold the REAL speak loop of two versions of
// EasyVoiceTtsService.kt (gen.py lifts it). Both run the same scenarios on one
// virtual clock against FakeEngine, which behaves like AOSP's
// TextToSpeechService: one queue per engine, an item's synthesis may run while
// the item before it is still playing (about 500 ms of audio is buffered),
// QUEUE_FLUSH and stop() end what plays and drop what waits, callbacks reach
// the client's CURRENT listener a moment later (binder), a dead engine drops
// everything and answers ERROR. Each step on a thread runs whole, in time order.
//
// Compared, old against new, per utterance: every chunk heard to the end
// (engine, text, rate, pitch, volume, language), the chunk an interrupt cut,
// how the utterance ended (endSynthesis / unlockSynthesis numbers, the
// callback's start/done, the parked thread released). Counted, not required to
// be equal: the silence between chunks (new must not be longer), audio of an
// interrupted utterance still playing after its stop (new must have none), and
// audio of the chunk queued ahead heard after the chunk in front failed.
//
// Since 2026-11-04 the interrupt can also land in the windows of the speak path
// (Scenario.raceKind): in AOSP's window before an utterance's first line, as a
// late stop just after the utterance before ended, between a chunk's last
// check and its commit, and after the commit with the stop thread first. AOSP's
// queue runs one utterance at a time, so one the reader stopped can hold the
// next behind it -- counted, and the new code must hold none.
import java.util.Locale
import java.util.PriorityQueue

// ---------------- framework fakes ----------------
class Bundle(other: Bundle? = null) {
    val m: HashMap<String, Any?> = if (other == null) HashMap() else HashMap(other.m)
    fun remove(k: String) { m.remove(k) }
    fun containsKey(k: String) = m.containsKey(k)
    fun getInt(k: String, d: Int) = (m[k] as? Int) ?: d
    fun putParcelable(k: String, v: Any?) { m[k] = v }
    fun putInt(k: String, v: Int) { m[k] = v }
    fun putFloat(k: String, v: Float) { m[k] = v }
    fun getFloat(k: String, d: Float) = (m[k] as? Float) ?: d
    fun getString(k: String) = m[k] as? String
}
// THE ATTRIBUTES CARRY THEIR OWN ANSWER (2026-12-30, 0157). This fake used to swallow both: the builder took the
// usage and the content type and build() handed back a blank object, so a harness could not see either change and a
// check that the accessibility stream is on every path would have been a comment. The values are kept now, and what
// fills them is the APP's own declaration - gen.py lifts `accessibilitySpeech` out of the service rather than this
// file standing in for it, so a change in the app reaches the numbers below.
class AudioAttributes(val usage: Int = 0, val contentType: Int = 0, val legacyStream: Int = 0) {
    class Builder {
        private var usage = 0; private var contentType = 0; private var legacyStream = 0
        fun setUsage(u: Int): Builder { usage = u; return this }
        fun setContentType(c: Int): Builder { contentType = c; return this }
        fun setLegacyStreamType(s: Int): Builder { legacyStream = s; return this }
        fun build() = AudioAttributes(usage, contentType, legacyStream)
    }
    companion object { const val USAGE_ASSISTANCE_ACCESSIBILITY = 11; const val USAGE_MEDIA = 1; const val CONTENT_TYPE_SPEECH = 1 }
}
// The one thing the app names from AudioManager (AOSP: STREAM_ACCESSIBILITY = 10). Named here, not typed into the
// service: the app says AudioManager.STREAM_ACCESSIBILITY and gen.py maps the class onto this object.
object AudioManager { const val STREAM_ACCESSIBILITY = 10 }
class Voice(val name: String, val locale: Locale)
class FakePackageManager { fun getPackagesForUid(uid: Int): Array<String>? = null }
object FakeLog { fun w(t: String, m: String, e: Throwable?) {} }
class SynthesisRequest(val charSequenceText: CharSequence, val params: Bundle?) {
    val speechRate = 100; val pitch = 100; val language = ""; val country = ""; val variant = ""
    // THE CALLER'S UID (2026-12-30): a real SynthesisRequest carries it (getCallerUid, API 24) and the service's
    // callerPackageOf reads it. -1 is the platform's own "no uid", which is the answer a request built without one
    // gives - so the caller is never guessed from it.
    val callerUid = -1
}
// WHAT THIS FAKE MODELS, AND WHAT IT DOES NOT (2026-12-26). MODELLED: AOSP's stop semantics - start() and done()
// answer -1 once stop() has set STOPPED, stop() does nothing to a finished callback, and hasStarted/hasFinished
// follow. NOT MODELLED, and a reader must not read a verdict as if they were: the RATE passed to start() (ignored
// until 2026-12-26, recorded now but never compared), the audio itself (audioAvailable returns 0 and keeps no
// bytes, so a run can only say "sound was written", never "the right sound was written"), the error CODE beyond
// the last one seen, and a refused start (uncounted until 2026-12-26 - which is how two different shapes produced
// identical figures to the digit). A conclusion about any of those needs the emulator harness, not this one.
class SynthesisCallback {
    var started = false; var finished = false; var stopped = false; var starts = 0; var dones = 0
    val maxBufferSize = 4096
    // AOSP PlaybackSynthesisCallback (main, android-7.0.0_r1): start() and done()
    // answer errorCodeOnStop() once stop() has set STOPPED, and neither starts nor
    // finishes it then; stop() does nothing to a finished one.
    // A REFUSED START IS A FACT, AND IT WAS NOT COUNTED (2026-12-26). start() answers -1 on a stopped or already
    // started callback, and `starts` only moved on SUCCESS - so the shape whose whole mechanism is "start at the
    // first piece, and end the utterance if the platform refuses" left no trace in this fake at all. That is how
    // two different shapes produced identical figures to the digit: the replay could not see the act that
    // distinguished them. lastStartRate is recorded for the same reason - "the utterance's own rate" is the
    // difference between that shape and the probe that spent a callback at a device rate, and the fake ignored the
    // rate entirely.
    var refusedStarts = 0
    var lastStartRate = 0
    fun start(r: Int, f: Int, c: Int): Int {
        lastStartRate = r
        if (stopped || started) { refusedStarts++; return -1 }
        started = true; starts++; return 0
    }
    fun done(): Int { if (finished || stopped) return -1; finished = true; dones++; return 0 }
    // what AOSP's stopImpl calls BEFORE our onStop()
    fun stop() { if (!finished) stopped = true }
    fun hasStarted() = started
    fun hasFinished() = finished
    fun audioAvailable(b: ByteArray, o: Int, l: Int) = 0
    // AOSP SynthesisCallback.error(int) -- void, API 33. THE APP CALLS IT (EasyVoiceTtsService.kt:352, "an
    // utterance that produced no audio ends with error(), not with silence"), and this fake did not have it, so
    // the whole harness stopped building: "Check.kt:2873:28: unresolved reference 'error' on receiver of type
    // 'SynthesisCallback'" (run 51905231174). Recorded, not ignored: a fake that swallows the call cannot show
    // whether the client was told, which is the thing the app change was for.
    var errors = 0
    var lastErrorCode = 0
    fun error(errorCode: Int) { errors++; lastErrorCode = errorCode }
    // AOSP SynthesisCallback.rangeStart(int, int, int) -- where in the text the utterance has reached. RECORDED,
    // not swallowed: it is the one member on this interface that carries information, and a fake that drops it can
    // never show a script-position bug, which is most of what this app does (2026-12-26, the fake survey).
    var rangeStarts = 0
    var lastRangeStart = -1 to -1
    fun rangeStart(start: Int, end: Int, frameNumber: Int) { rangeStarts++; lastRangeStart = start to end }
    // getMaxBufferSize() is the platform's name for this class's maxBufferSize property - Kotlin already emits it
    // as getMaxBufferSize() on the JVM, so declaring it again here is a platform declaration clash, not a fix.
    // The survey counted it as missing because it compares names, not JVM signatures.
}
abstract class UtteranceProgressListener {
    abstract fun onStart(id: String)
    abstract fun onDone(id: String)
    @Deprecated("Deprecated in Java") abstract fun onError(id: String)
    open fun onError(id: String, errorCode: Int) { @Suppress("DEPRECATION") onError(id) }
    open fun onStop(id: String, interrupted: Boolean) {}
    // AOSP's own empty default (API 24): a copy of each audio buffer the engine plays.
    open fun onAudioAvailable(id: String?, audio: ByteArray?) {}
}
class TextToSpeech(val engine: FakeEngine) {
    companion object {
        const val SUCCESS = 0; const val ERROR = -1; const val QUEUE_FLUSH = 0; const val QUEUE_ADD = 1
        const val LANG_AVAILABLE = 0; const val LANG_COUNTRY_AVAILABLE = 1; const val LANG_COUNTRY_VAR_AVAILABLE = 2
        const val LANG_MISSING_DATA = -1; const val LANG_NOT_SUPPORTED = -2
        const val ERROR_SYNTHESIS = -3; const val ERROR_OUTPUT = -5; const val ERROR_INVALID_REQUEST = -8
        const val ERROR_NOT_INSTALLED_YET = -9
        // THE SEVEN CODES SynthesisCallback.error(int) ACCEPTS ARE ALL NEGATIVE, AND THIS FAKE CARRIES THE ONES
        // THE LIFTED CODE NAMES (2026-12-26, run 51967678549). b844ab4f let a caller say WHICH failure it means,
        // and releaseWaitWithoutSpeaking's engine-side callers pass ERROR_SERVICE (-4) - "no engine", "not ready",
        // "re-bound to another engine" - so the fake needed the constant the platform has. A code it does not
        // carry is a compile error naming it, which is how this one arrived, rather than a silent 0.
        const val ERROR_SERVICE = -4
    }
    object Engine {
        const val KEY_PARAM_STREAM = "streamType"; const val KEY_PARAM_UTTERANCE_ID = "utteranceId"
        const val KEY_PARAM_VOLUME = "volume"; const val DEFAULT_STREAM = 3
    }
    @Volatile var listener: UtteranceProgressListener? = null
    var rate = 1f; var pitch = 1f; var lang = ""; val boundTo = engine.raw
    // WHAT THIS CLIENT WAS TOLD ABOUT RATE AND PITCH, AND HOW OFTEN (2027-01-02). The app pushes both before a chunk
    // (owner, 2027-01-02, through main: "rate और pitch सिर्फ़ बदलने पर"), so the client is where the push can be seen.
    // `pushedRate` is what THIS client was last given by the app - not the fake's own 1f start, which the app has
    // never seen - so a repeat here means the app told one client the same number twice, which is the call the
    // cache exists to remove. Counted into the run, so each arm keeps its own figures.
    private var pushedRate: Float? = null
    private var pushedPitch: Float? = null
    fun setSpeechRate(r: Float): Int {
        engine.run.ratePushes++
        if (pushedRate != null && r == pushedRate) engine.run.rateRepeats++
        pushedRate = r; rate = r; return SUCCESS
    }
    fun setPitch(p: Float): Int {
        engine.run.pitchPushes++
        if (pushedPitch != null && p == pushedPitch) engine.run.pitchRepeats++
        pushedPitch = p; pitch = p; return SUCCESS
    }
    fun setOnUtteranceProgressListener(l: UtteranceProgressListener?): Int { listener = l; return SUCCESS }
    // WHAT THIS CLIENT WAS TOLD (2026-12-30, 0157): the switch is applied to the client, so the client is where it can
    // be seen. The last value and the number of calls, because "told once" is part of the rule as much as "told what".
    var attrsTold: AudioAttributes? = null
    var attrsCalls = 0
    fun setAudioAttributes(a: AudioAttributes): Int { attrsTold = a; attrsCalls++; return SUCCESS }
    fun speak(text: CharSequence, mode: Int, params: Bundle?, id: String?): Int {
        // THE DENOMINATOR (2027-01-02): the chunks an installed engine's client was actually handed, so a push count
        // can be read per chunk instead of on its own.
        engine.run.nativeChunks++
        return engine.speak(this, text.toString(), mode, params, id)
    }
    fun stop(): Int = engine.stop()
    fun shutdown() {}
    val voice: Voice? get() = null
    val language: java.util.Locale? get() = null
}
object EngineFinder {
    fun boundEngineOf(t: TextToSpeech, raw: String): String = t.boundTo

    // THE WEDGED ENGINE'S MARK (2026-12-24): the service's wedged branch calls this, and these harnesses lift
    // that branch, so the fake has to have what the app has. A stub that lacks a member the lifted code names is
    // a compile break that says nothing about what the harness measures.
    data class Unavailable(val reason: String, val boundTo: String?)
    const val WHY_SYSTEM = "system"
    const val WHY_BOUND = "bound"
    const val WHY_WEDGED = "wedged"
    val unavailable = HashMap<String, Unavailable>()
    fun markUnavailable(pkg: String, why: Unavailable) { unavailable[pkg] = why }
}
object EasyVoiceLogger {
    fun shape(text: CharSequence?): String = ""
    const val TAG = "EasyVoice"
    var sink: ((String) -> Unit)? = null
    inline fun debug(tag: String, msg: () -> String) { val s = sink ?: return; s(msg()) }
    fun error(tag: String, msg: String) { sink?.invoke(msg) }
    // THE LEVEL THE SERVICE USES FOR A LINE A PERSON MUST SEE (2026-12-25): logcat carries E/W/I, so an INFO line is
    // the only kind the drop can leave on a phone and in a CI artifact. The model carries it like any other line.
    fun info(tag: String, msg: String) { sink?.invoke(msg) }
    // the NEW code takes its one-walk prefetch path only with logging off;
    // main() runs every other seed that way (the OLD code has no such branch)
    @JvmStatic var loggingOn = true
    fun isLoggingEnabled() = loggingOn
}
data class TextChunk(var text: String, var lang: String, var typeCode: Int = 0, var forcedEngine: String? = null, var forcedLocale: String? = null, var forcedVariant: String? = null) {
    // the real one memoises toIso3(lang); FakePrefs.toIso3 is the identity
    fun iso3(): String = lang
}
class FakePrefs { fun toIso3(s: String) = s }
// the code since 2026-10-08 calls IsoCodes.kt's iso3OfCode; the same identity
fun iso3OfCode(s: String) = s
// EngineWrapper.loadSucceeded (2026-11-21) asks IsoCodes' Locale cache; the
// platform's own answer is the value that cache keeps
fun java.util.Locale.cachedIso3Language(): String = isO3Language
object LangStore {
    lateinit var run: Run
    fun engineFor(lang: String, mode: Int): String = run.config[lang] ?: ""
    // THE APP'S OWN DEFAULT, NOT ONE THIS HARNESS PICKED (2026-12-29). LangStore.voiceParamsFor (LangStore.kt:1203-1205)
    // returns intArrayOf(100, 100, 100) for a language the user has not tuned, and this stand-in used to return a
    // pitch derived from the language's hash - 112 for eng, 91 for hin, 70 for guj, 104 for mar. The app's in-app
    // branch sends the chunk out of the client's callback only when ownPitch is 1f, so with those numbers the
    // conjunction at EasyVoiceTtsService:4279-4281 could never hold, and 0076's own check proved it by failing: 0
    // chunks in 200,000 scenarios. A stub that picks its own number where the app has a documented default is how a
    // branch disappears without anyone deleting it. IF LANGSTORE'S DEFAULT MOVES, THIS LINE MOVES WITH IT.
    // APP_PITCH is the other side of the same clause: at anything but 100 the chunk must go to the player's own
    // track, and the run below asserts that it does.
    fun voiceParamsFor(lang: String): IntArray = intArrayOf(100, APP_PITCH, 100)
    data class AppVoice(val enginePkg: String, val localeTag: String, val variant: String, val speed: Int, val volume: Int, val pitch: Int)
    class AppLangVoice(val iso3: String) { var enginePkg = ""; var localeTag = ""; var variant = "*Default"; var speed = 100; var volume = 100; var pitch = 100; var backup = false }
    class AppSetup(val pkg: String, val langs: List<AppLangVoice>)
}
fun localeOf(l: String, c: String = "", v: String = "") = Locale(l, c, v)

// ---------------- scenario ----------------
class ChunkSpec(val text: String, val lang: String, val type: Int, val dur: Double)
class UttSpec(val chunks: List<ChunkSpec>, val firstLoad: String, val firstParamLang: String) {
    val empty get() = chunks.isEmpty()
}
class Fault(val immediate: Boolean, val at: Double, val code: Int)
// stripAttr is the one surviving switch (2026-12-30, 0157): the sweep runs with it OFF, which is the default the app
// ships and the setting every figure in this harness is measured at. The ON direction is run by the self-check below,
// because a switch whose ON position does nothing would otherwise never be measured and would read as a pass.
class Scenario(val seed: Int, val stripAttr: Boolean = false,
               // THE TWO VOICES A DETERMINISTIC CASE HAS TO BE ABLE TO REFUSE (2027-01-02). The sweep draws an
               // in-app Piper voice for some languages and an app voice in front for some scenarios, both at random,
               // and a case that is about the INSTALLED engine's client must not depend on those draws. Defaults keep
               // every existing scenario exactly as it was.
               val noPiper: Boolean = false, val noApps: Boolean = false) {
    val r = java.util.Random(seed.toLong())
    val engines = listOf("com.a.tts", "com.b_x.tts", "com.c-y.tts")
    val latency = engines.associateWith { listOf(15.0, 60.0, 150.0, 400.0)[r.nextInt(4)] }
    val langs = listOf("eng", "hin", "guj", "mar")
    val mode = listOf(4, 4, 4, 5, 1, 2)[r.nextInt(6)]
    val fallback = r.nextBoolean()
    val config = HashMap<String, String>()
    val supports = HashMap<String, MutableSet<String>>()
    val faults = HashMap<String, Fault>()      // "text|engine"
    var death: Triple<String, String, Double>? = null   // engine, anchor text, offset after it starts
    var interrupt: Pair<String, Double>? = null          // anchor text of utterance 1, offset after it starts
    val utts = ArrayList<UttSpec>()
    val mainHop = listOf(0.3, 2.0, 15.0, 40.0)[r.nextInt(4)]
    val dStop = listOf(0.2, 1.0, 4.0, 9.0)[r.nextInt(4)]
    val u2delay = listOf(0.1, 0.5, 3.0, 12.0)[r.nextInt(4)]
    var textNo = 0
    fun chunk(lang: String, type: Int) = ChunkSpec("t" + (textNo++) + "_" + lang, lang, type, 80.0 + r.nextInt(1500))
    fun utt(n: Int): UttSpec {
        val list = ArrayList<ChunkSpec>()
        var prev = langs[r.nextInt(4)]
        for (i in 0 until n) {
            val lang = if (r.nextInt(3) == 0) langs[r.nextInt(4)] else prev
            prev = lang
            if (mode == 1) {
                // dual: types 1 (eng), 2 (dual language), 3/4/5 (specific), 0 neutral
                val type = listOf(1, 2, 1, 2, 3, 4)[r.nextInt(6)]
                val l = when (type) { 1 -> "eng"; 2 -> dualLang; 3 -> numberLang; else -> "eng" }   // type 0 is whitespace only: silent, so not generated
                list.add(chunk(l, type))
            } else list.add(chunk(if (r.nextInt(12) == 0) "xxx" else lang, 0))
        }
        val c0 = list[0]
        val firstLoad = if (mode == 1) when (c0.type) { 1 -> "eng"; 2 -> dualLang; 3 -> numberLang; 4, 5 -> "eng"; else -> "" } else c0.lang
        // The old code read the FIRST chunk at another language's rate, pitch and
        // volume (dual: the request's, English; auto: the last chunk's). Since
        // 2026-11-21 every chunk reads with its own language's. The old side is
        // handed its own language here, so old against new compares everything
        // else; the change itself is proven by EV_NEG=firstparam, which puts the
        // old rule back into the new code and must differ.
        val firstParam = when (mode) { 1, 2 -> c0.lang; else -> "" }
        return UttSpec(list, firstLoad, firstParam)
    }
    val dualLang = "hin"
    val numberLang = listOf("eng", "hin", "guj")[r.nextInt(3)]
    init {
        for (l in langs) config[l] = engines[r.nextInt(3)]
        if (r.nextInt(4) == 0) config["hin"] = config["guj"]!!      // the owner's Hindi + Gujarati on one engine
        for (e in engines) supports[e] = HashSet()
        for (l in langs) { supports[config[l]!!]!!.add(l); for (e in engines) if (r.nextInt(3) == 0) supports[e]!!.add(l) }
        utts.add(utt(1 + r.nextInt(6)))
        if (r.nextInt(3) == 0) {
            val c = utts[0].chunks[r.nextInt(utts[0].chunks.size)]
            interrupt = Pair(c.text, r.nextDouble() * (c.dur - 2.0))
            if (r.nextInt(3) == 0) { utts.add(UttSpec(emptyList(), "", "")); utts.add(utt(1 + r.nextInt(2))) }
            else utts.add(utt(1 + r.nextInt(3)))
        }
        val all = utts.flatMap { it.chunks }
        if (r.nextInt(3) == 0) for (k in 0 until 1 + r.nextInt(2)) {
            val c = all[r.nextInt(all.size)]
            val e = if (r.nextBoolean()) (config[c.lang] ?: engines[0]) else engines[r.nextInt(3)]
            val code = listOf(-3, -3, -5, -8, -1)[r.nextInt(5)]
            faults[c.text + "|" + e] = Fault(r.nextBoolean(), r.nextDouble() * c.dur, code)
        }
        if (r.nextInt(5) == 0) {
            val c = all[r.nextInt(all.size)]
            death = Triple(config[c.lang] ?: engines[0], c.text, r.nextDouble() * c.dur)
        }
    }
    // ---- an interrupt in a window of the speak path (owner, 2026-11-04) ----
    // 1: in AOSP's window before utterance 0's first line (its callback already
    //    stopped, our onStop already run) -- the reader's next swipe;
    // 2: a late stop of utterance 0 just after it ended, before utterance 1;
    // 3: between a chunk's last check and its commit (onStop finds no engine);
    // 4: after the commit, with the stop thread taking speakLock first.
    // Drawn after everything else, so the scenarios above are unchanged.
    var raceKind = 0
    var raceAnchor: String? = null
    val appSetup: LangStore.AppSetup? get() = appCached
    private var appCached: LangStore.AppSetup? = null
    private var appDrawn = false
    fun drawApp() { if (!appDrawn) { appDrawn = true; appCached = if (noApps) null else appSetupFor(this) } }
    init {
        if (interrupt == null && death == null && r.nextInt(3) == 0) {
            raceKind = 1 + r.nextInt(4)
            if (raceKind >= 3) { val c0 = utts[0].chunks; raceAnchor = c0[r.nextInt(c0.size)].text }
            if (utts.size == 1) utts.add(utt(1 + r.nextInt(3)))
        }
        drawApp()
    }
    // ---- Piper voices (2026-12-08): some languages set up on an in-app Piper
    // voice, drawn with their own random numbers after everything else, so every
    // scenario is otherwise the one it was. EV_PIPER=0 turns them off.
    val piperLangs = HashSet<String>()
    var piperLatency = 0.0
    val piperFaults = HashSet<String>()      // chunk texts whose Piper synthesis fails at once
    fun drawPiper() {
        if (noPiper) return
        if (System.getenv("EV_PIPER") == "0") return
        val pr = java.util.Random(seed * 104729L + 31)
        if (pr.nextInt(2) == 0) return
        for (l in langs) if (pr.nextInt(2) == 0) piperLangs.add(l)
        if (pr.nextInt(4) == 0) piperLangs.add(numberLang)
        if (piperLangs.isEmpty()) piperLangs.add(langs[pr.nextInt(langs.size)])
        piperLatency = listOf(25.0, 70.0, 180.0, 450.0)[pr.nextInt(4)]
        for (l in piperLangs) config[l] = PiperVoices.ENGINE
        for (c in utts.flatMap { it.chunks }) if (c.lang in piperLangs && pr.nextInt(12) == 0) piperFaults.add(c.text)
    }
    init { drawPiper() }
}

// ---------------- an app in front (2026-11-19) ----------------
// Half the scenarios have one: some of the languages are read with the app's
// own voice -- an engine of their own, a variant, a rate, volume and pitch, and
// its Invert TTS switch. Drawn with their own random numbers, so every scenario
// is otherwise the one it was.
val APPS = System.getenv("EV_APPS") != "0"
// 100 is the app's own default (LangStore.kt:1203-1205). Any other value is the deliberate, tuned arm: see the
// IN-APP CALLBACK lines in main.
val APP_PITCH: Int = System.getenv("EV_APP_PITCH")?.toIntOrNull() ?: 100
fun appSetupFor(sc: Scenario): LangStore.AppSetup? {
    if (!APPS) return null
    val r = java.util.Random(sc.seed * 7919L + 13)
    if (r.nextInt(2) == 0) return null
    val list = ArrayList<LangStore.AppLangVoice>()
    for (l in sc.langs) if (r.nextInt(3) > 0) {
        val v = LangStore.AppLangVoice(l)
        v.enginePkg = sc.engines[r.nextInt(3)]
        v.localeTag = l
        v.variant = if (r.nextInt(3) == 0) "*Default" else "v" + r.nextInt(4)
        // THE PITCH IS THE KNOB, NOT A RANDOM NUMBER (2026-12-29): an app voice at a tuned pitch is what sends an
        // in-app chunk to the player's own track instead of the client's callback, and a scenario that picks its own
        // pitch by accident is a scenario that cannot say which branch it took. Speed and volume stay random: the
        // clause does not read them.
        v.speed = 50 + r.nextInt(150); v.volume = 30 + r.nextInt(70); v.pitch = APP_PITCH
        v.backup = r.nextBoolean()
        list.add(v)
    }
    return if (list.isEmpty()) null else LangStore.AppSetup("com.example.app", list)
}

// ---------------- the clock ----------------
class Ev(val t: Double, val seq: Long, val run: () -> Unit)
class Play(val gen: Int, val utt: Int, val engine: String, val text: String, val rate: Float, val pitch: Float,
           val volume: Float, val lang: String, val start: Double, var end: Double) {
    var cut = false; var errored = false
    fun key() = "$engine|$text|$rate|$pitch|$volume|$lang"
}
class Run(val sc: Scenario, val negLabel: String) {
    var now = 0.0; var seq = 0L
    val q = PriorityQueue<Ev>(compareBy<Ev>({ it.t }, { it.seq }))
    fun at(t: Double, r: () -> Unit) { q.add(Ev(t, seq++, r)) }
    val config = HashMap(sc.config)
    val plays = ArrayList<Play>()
    val refusedTexts = ArrayList<String>()
    val notes = ArrayList<String>()
    val engines = sc.engines.associateWith { FakeEngine(this, it, sc.latency[it]!!) }
    var curUtt = 0
    var genOfUtt = HashMap<Int, Int>()
    val uttEnd = HashMap<Int, Double>()
    val interruptAt = HashMap<Int, Double>()
    // THE SINK SIDE AS RECORDS (2026-12-29, 0155). sinkChunks and sinkRefused were counts, and a count cannot say
    // WHICH utterance and text was refused - the track side has carried (utterance, text) since it existed, which is
    // why every question about the sink had to be answered by text alone. These are the same records as the track
    // side. The counters above stay exactly as they are: the verdict line and its baseline rows read them.
    val sinkAccepted = ArrayList<Pair<Int, String>>()
    val sinkRefusedRecs = ArrayList<Pair<Int, String>>()
    // DID THE STOP LAND ON SILENCE? (2026-12-29, 0155) Nothing of ours was playing when it came, so the utterance it
    // would have held had not started. That population is the trade the owner accepted when the hold came out, and
    // the classification in main says what became of it.
    var stopOnSilence = false
    var rebuildRequests = 0
    // RATE AND PITCH PUSHES TO AN INSTALLED ENGINE'S CLIENT (2027-01-02). Counted at the client (TextToSpeech above),
    // per arm, because that is the only place a push exists: an in-app voice is handed its numbers inside the request
    // and never sees setSpeechRate. A `repeat` is a push of the value this same client was already given.
    var ratePushes = 0; var pitchPushes = 0
    var rateRepeats = 0; var pitchRepeats = 0
    var nativeChunks = 0
    val callbacks = HashMap<Int, SynthesisCallback>()
    // WHAT THE CLIENT'S OWN CALLBACK CARRIED (2026-12-29, 0076). The app hands an in-app chunk to the client's
    // SynthesisCallback only on the direct path (EasyVoiceTtsService: `direct` -> sink -> writeToCallback), and this
    // harness never called that sink, so a whole path was invisible to it: a change that sent an in-app chunk out on
    // Piper's own track instead of the callback moved nothing here. A blind spot found by reading, not by a red.
    var sinkChunks = 0; var sinkFrames = 0; var sinkRefused = 0
    // AOSP's SynthHandler runs one utterance at a time: the next waits until
    // onSynthesizeText of the one before has returned.
    var waitingStart = -1
    val scheduledAt = HashMap<Int, Double>()
    val startedAt = HashMap<Int, Double>()
    var raceFired = false
    // callbacks of a chunk of utterance 0 delivered after its interrupt and the
    // stop it ordered (start, done or error): that chunk was still alive
    var lateUtt0 = 0
    fun noteLate(utt: Int, spokeAfter: Boolean) {
        val t = interruptAt[0] ?: return
        if (utt == 0 && (spokeAfter || now > t + sc.dStop + 3.0)) lateUtt0++
    }
    var stopFirst = false      // kind 4: the stop thread runs before the speak lands
    // THE ANCHOR THE GATE MOVED PAST (owner via main, 2026-12-24). A scenario whose interrupt is anchored to a
    // chunk being handed to an engine: when the new code reaches that chunk later - or not at all, because a
    // fault ends the utterance first - the interrupt never fires. The next utterance is the reader's, not ours,
    // so it is sent anyway; this flag says why, so the timing change stays visible without reading as silence.
    var anchorNeverReached = false
    var speakPosts = 0   // speak-thread wake-ups (each post wakes that thread)
    // THE ACCESSIBILITY STREAM ON EVERY PATH (2026-12-30, 0157). The owner's rule is that the attributes are the
    // answer on every path and not only for readers, so what is checked is what each path ACTUALLY CARRIED, per path
    // and by name, not that the app still has a switch somewhere. A wrong value here is red at any number.
    var attrWrong = 0
    var attrFirst: String? = null
    val attrPaths = HashMap<String, Int>()
    // THE CLIENT HALF (2026-12-30, 0157): the switch is applied where the pair already lives, so this is where it is
    // seen. Off: the platform's accessibility pair. On: the platform's MEDIA pair, explicitly - not "whatever the engine
    // defaults to", which is what the owner ruled out in those words.
    fun attrClient(told: AudioAttributes?, stripOn: Boolean) {
        val want = if (stripOn) AudioAttributes.USAGE_MEDIA else AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY
        val ok = told != null && told.usage == want && told.contentType == AudioAttributes.CONTENT_TYPE_SPEECH
        if (!ok) {
            attrWrong++
            if (attrFirst == null) attrFirst = "client was told usage=" + (told?.usage ?: -1) + " contentType=" + (told?.contentType ?: -1) +
                " with the switch " + (if (stripOn) "on (media expected)" else "off (accessibility expected)")
        }
    }
    fun attrCheck(path: String, a: AudioAttributes?, stream: Int?, stripOn: Boolean = false) {
        attrPaths[path] = (attrPaths[path] ?: 0) + 1
        // BOTH DIRECTIONS (2026-12-30, 0157). OFF: the platform's own accessibility attributes and stream on every
        // path. ON: nothing of ours on the request at all, and the in-app player must not claim accessibility either.
        // The ON direction is not "no check": a switch that leaves the attributes on is exactly the failure this pair
        // exists to catch, and it is what a reader on an OEM phone would hear as silence.
        // THE UTTERANCE CARRIES NOTHING OF OURS, IN EITHER STATE (2026-12-30, 0157): the request only has the caller's
        // own keys removed. The route lives on the client. The in-app player is the exception and not one: it is our own
        // request object, not a platform utterance, and it is handed the same pair the client is given.
        val ok = if (path.startsWith("in-app")) {
            val want = if (stripOn) AudioAttributes.USAGE_MEDIA else AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY
            a != null && a.usage == want && a.contentType == AudioAttributes.CONTENT_TYPE_SPEECH
        } else a == null && stream == -1
        if (!ok) {
            attrWrong++
            if (attrFirst == null) attrFirst = path + " carried usage=" + (a?.usage ?: -1) + " contentType=" + (a?.contentType ?: -1) +
                (if (stream == null) "" else " stream=" + stream)
        }
    }
    val attempts = ArrayList<Triple<Int, String, String>>()   // every chunk handed to an engine: utterance, text, language loaded
    var failure: String? = null
    var steps = 0
    fun loop() {
        while (q.isNotEmpty()) {
            val e = q.poll(); now = e.t; e.run()
            if (++steps > 200000) { failure = "runaway"; return }
        }
    }
}
class SerialQueue(val run: Run, val hop: Double, val counts: Boolean = false) {
    var last = 0.0
    fun post(r: () -> Unit) { if (counts) run.speakPosts++; val t = maxOf(run.now, last) + hop; last = t; run.at(t, r) }
}
class SimHandler(val sq: SerialQueue) {
    fun post(r: Runnable): Boolean { sq.post { r.run() }; return true }
    fun postDelayed(r: Runnable, d: Long): Boolean = true
    fun removeCallbacks(r: Runnable) {}
    fun removeCallbacksAndMessages(x: Any?) {}
}
class SimExec(val owner: Any, val pkg: String) {
    lateinit var sq: SerialQueue
    // EngineWrapper.release (2026-11-21) ends the thread; nothing here releases
    var isShutdown = false
    fun shutdown() { isShutdown = true }
    fun execute(r: Runnable) { if (isShutdown) throw java.util.concurrent.RejectedExecutionException(); if (sq.run.stopFirst) r.run() else sq.post { r.run() } }
}

class Item(val client: TextToSpeech, val text: String, val id: String?, val rate: Float, val pitch: Float,
           val volume: Float, val lang: String)
class FakeEngine(val run: Run, val raw: String, val latency: Double) {
    var dead = false
    var token = 0
    var synthFree = 0.0
    var lastPlayEnd = 0.0
    var playing: Play? = null
    val binder = 1.0
    fun dispatch(client: TextToSpeech, f: (UtteranceProgressListener) -> Unit) {
        run.at(run.now + binder) { val l = client.listener; if (l != null) f(l) }
    }
    fun flush() {
        token++
        val p = playing
        if (p != null && p.end > run.now) { p.end = run.now; p.cut = true }
        playing = null
        synthFree = run.now; lastPlayEnd = run.now
    }
    fun stop(): Int { if (dead) return TextToSpeech.ERROR; flush(); return TextToSpeech.SUCCESS }
    fun speak(client: TextToSpeech, text: String, mode: Int, params: Bundle?, id: String?): Int {
        // THE PLATFORM PATH, CHECKED FIRST (2026-12-30, 0157): both queue sites funnel through here, so this is the one
        // place the request the platform receives can be read, and the mode names which site built it.
        run.attrClient(client.attrsTold, run.sc.stripAttr)
        run.attrCheck(if (mode == TextToSpeech.QUEUE_FLUSH) "platform-flush" else "platform-add",
            params?.m?.get("audioAttributes") as? AudioAttributes,
            params?.getInt(TextToSpeech.Engine.KEY_PARAM_STREAM, -1), run.sc.stripAttr)
        if (dead) return TextToSpeech.ERROR
        if (run.sc.raceKind == 4 && run.curUtt == 0 && text == run.sc.raceAnchor && !run.raceFired) {
            run.stopFirst = true
            try { run.raceInterrupt() } finally { run.stopFirst = false }
        }
        if (mode == TextToSpeech.QUEUE_FLUSH) flush()
        if (text.isEmpty()) return TextToSpeech.SUCCESS
        // A CASE THAT BUILDS ITS OWN UttSpec IS NOT IN sc.utts (2026-12-27). The empty-pool cases register their
        // spec nowhere, so `first { ... }` threw NoSuchElementException inside this fake and the app's own catch
        // turned it into -3 - the harness's exception, reported as the app's answer. The stand-in is the shape
        // the case asked for: one chunk, 400 ms of sound.
        val spec = run.sc.utts.flatMap { it.chunks }.firstOrNull { it.text == text }
            ?: ChunkSpec(text, "eng", 0, 400.0)
        val item = Item(client, text, id, client.rate, client.pitch, params?.getFloat("volume", 0f) ?: 0f, client.lang)
        run.attempts.add(Triple(run.curUtt, text, client.lang))
        val tok = token
        val utt = run.curUtt; val gen = run.genOfUtt[utt] ?: -1
        // a chunk of utterance 0 handed to the engine after its interrupt
        val spokeAfter = utt == 0 && run.interruptAt.containsKey(0)
        val t0 = maxOf(run.now, synthFree)
        val fault = run.sc.faults[text + "|" + raw]
        if (fault != null && fault.immediate) {
            val errAt = t0 + latency / 2
            synthFree = errAt
            run.at(errAt) { if (tok == token && !dead) { run.noteLate(utt, spokeAfter); dispatch(client) { it.onError(id ?: "", fault.code) } } }
            return TextToSpeech.SUCCESS
        }
        val first = t0 + latency
        val start = maxOf(first, lastPlayEnd)
        val full = spec.dur
        val end = if (fault != null) start + fault.at else start + full
        lastPlayEnd = end
        synthFree = maxOf(first, end - 500.0)
        run.at(start) {
            if (tok != token || dead) return@at
            val p = Play(gen, utt, raw, text, item.rate, item.pitch, item.volume, item.lang, start, end)
            if (fault != null) p.errored = true
            run.plays.add(p); playing = p
            run.noteLate(utt, spokeAfter)
            dispatch(client) { it.onStart(id ?: "") }
        }
        run.at(end) {
            if (tok != token || dead) return@at
            if (playing?.end == end) playing = null
            run.noteLate(utt, spokeAfter)
            if (fault != null) dispatch(client) { it.onError(id ?: "", fault.code) } else dispatch(client) { it.onDone(id ?: "") }
        }
        // the engine's death, anchored to this chunk starting on it
        val d = run.sc.death
        if (d != null && d.first == raw && d.second == text) run.at(start + d.third) {
            if (tok != token || dead) return@at
            if (playing?.text != text) return@at
            // not a chunk that only started because the one in front just failed
            // (the new code's queued chunk, stopped a moment later): the old code
            // never starts it there, so a death anchored to it has no old twin
            if (run.plays.any { it.errored && it.engine == raw && it.end <= start + 1e-6 && it.end >= start - 2.0 }) return@at
            dead = true; flush()
            run.svcDeath(raw)
        }
        // the interrupt of utterance 1, anchored to this chunk starting
        val i = run.sc.interrupt
        if (i != null && i.first == text && utt == 0) run.at(start + i.second) {
            if (tok != token || dead) return@at
            if (playing?.text != text) return@at
            if (run.interruptAt.containsKey(0)) return@at
            run.interruptAt[0] = run.now
            run.noteStopOnSilence()
            run.svcInterrupt()
        }
        return TextToSpeech.SUCCESS
    }
}

interface Svc : Context {
    fun startUtt(index: Int, spec: UttSpec)
    fun stopNow()
    fun death(raw: String)
    fun tick()
}
lateinit var svcRef: Svc
fun Run.svcDeath(raw: String) { val sq = mainQ; sq.post { svcRef.death(raw) } }
// DID THE STOP LAND ON SILENCE? (2026-12-29, 0155) Nothing of ours was playing when it came: no play of the stopped
// utterance covers this instant. That population is the trade the owner accepted when the hold came out - the
// utterance that would have been held behind sound had not started - and the classification says what became of it.
// It is written at every stop site through this one function, because a stop that fires somewhere this does not know
// about would leave the population undercounted and the line would read cleaner than the app is.
fun Run.noteStopOnSilence() {
    if (stopOnSilence) return
    if (plays.none { it.utt == 0 && !it.cut && !it.errored && it.start <= now + 1e-6 && it.end > now + 1e-6 }) stopOnSilence = true
}

fun Run.svcInterrupt() {
    callbacks[curUtt]?.stop()
    svcRef.stopNow()
    svcRef.tick()
    // the next utterance arrives after the synthesis thread is free again
    val next = 1
    if (sc.utts.size > next) startAt(next, now + sc.u2delay)
}
// an interrupt in a window of the speak path (raceKind 1, 3, 4)
fun Run.raceInterrupt() {
    if (raceFired) return
    raceFired = true
    interruptAt[0] = now
    noteStopOnSilence()
    callbacks[0]?.stop()
    svcRef.stopNow()
    svcRef.tick()
    if (sc.utts.size > 1) startAt(1, now + sc.u2delay)
}
lateinit var mainQ: SerialQueue
var traceOn = false
fun Run.startAt(index: Int, t: Double) {
    if (!scheduledAt.containsKey(index)) scheduledAt[index] = t
    at(t) {
        if (index > 0 && callbacks.containsKey(index - 1) && !uttEnd.containsKey(index - 1)) { waitingStart = index; return@at }
        startedAt[index] = now
        svcRef.startUtt(index, sc.utts[index])
        svcRef.tick()
        // an empty utterance is followed by the next one
        if (sc.utts[index].empty && sc.utts.size > index + 1) startAt(index + 1, now + sc.u2delay)
    }
}

// ---- SVC TEMPLATE BEGIN ----
class XSvc(val run: Run) : Svc {
    val mainHandler = SimHandler(SerialQueue(run, run.sc.mainHop).also { mainQ = it })
    val speakHandler = SimHandler(SerialQueue(run, 0.3, true))
    val enginePool = ArrayList<EngineWrapper>()
    // the mirror the release reads (2026-12-24), and the app's companion constant
    @Volatile var speakingPkgField: String? = null
    // the engine a failed load decided to let go of, parked until the sentence that is speaking on it ends
    // (EasyVoiceTtsService.recoverEngineNotReady / the empty-voice-list path, 2026-12-24)
    var stuckAfterSentence: EngineWrapper? = null
    // the same rule for a failed load's recovery: endSynthesis performs it after the sentence, on the main
    // thread the immediate path used. This harness has no main thread to hop to, so the hop is the call.
    var recoverAfterSentence: String? = null
    fun onMainThread(block: () -> Unit) { block() }
    fun recoverEngineNotReadyMain(raw: String) { run.notes.add("recovered after the sentence: " + raw) }
    companion object { const val FAILED_BUILDS_MAX = 3 }
    @Volatile var engineIndex = -1
    val mayAwaitEngine = ThreadLocal<Boolean>()
    val syncLock = Object()
    @Volatile var isStopped = false
    @Volatile var isFlushed = false
    @Volatile var synthesisGeneration = 0
    @Volatile var speakingPkg: String? = null
    @Volatile var retryOnEngineDeath: ((String) -> Boolean)? = null
    val chunkQueue = ArrayList<Pair<Int, TextChunk>>()
    @Volatile var chunkCounter = 0
    var utteranceId = ""
    var requestRate = 1f; var requestPitch = 1f; var requestVolume = 1f
    var requestParams: Bundle? = null
    // THE PLATFORM'S ANSWER TO "WHICH PACKAGE OWNS THIS UID" (2026-12-30): the lifted region now carries
    // callerPackageOf, which reads it. Every request this harness builds carries uid -1, so the service returns before
    // it reads this - the stand-in exists so the lifted code compiles, not to answer a question it is never asked.
    val packageManager = FakePackageManager()
    val modeInt = run.sc.mode
    val dualLang = run.sc.dualLang
    val numberSpecificLang = run.sc.numberLang
    val puncSpecificLang = "eng"
    val emojiSpecificLang = "eng"
    val engineFallbackFlag = run.sc.fallback
    // THE OLD ARM'S SWITCH ONLY (2026-12-30). The lift does not carry OldSvc's companion, so the flag the OLD build reads
    // has to exist or the old arm does not compile (proved by removing it: "unresolved reference 'forceAccessibilityFlag'"
    // at the old prelude). It is emitted for the OLD class only - gen.py substitutes this marker per arm - because the
    // new service has no such field, and a lift that declared it for the new arm would declare a mechanism the real
    // service no longer has.
    //OLDFLAGS-MEMBERS//
    // THE APP'S OWN SWITCH, DRIVEN BY THE SCENARIO (2026-12-30, 0157): it used to be a constant false here, so the ON
    // direction could not be run by anything. The default stays false, so every existing case and every figure above is
    // unchanged; the self-check asks for true explicitly.
    val stripAudioAttrFlag = run.sc.stripAttr
    // The inbuilt voices (Piper, 2026-11-25). Since 2026-12-08 some languages of
    // half the scenarios are set up on Piper (Scenario.piperLangs): the fake
    // load below chooses its voice as loadInApp does, and PiperSim plays it on
    // the virtual clock. One stand-in type serves both sides (InAppVoices.Choice:
    // engine, key, speaker, label).
    @Volatile var piperChoice: InAppVoices.Choice? = null
    @Volatile var piperAheadGeneration = -1
    @Volatile var piperSpeaker: Long = -1L
    val piperWrapper: EngineWrapper by lazy { EngineWrapper(PiperVoices.ENGINE) }
    fun inAppWrapper(engine: String): EngineWrapper = piperWrapper
    fun orderOf(generation: Int): Long = generation.toLong()
    fun piperAttributes(force: Boolean, strip: Boolean): AudioAttributes = accessibilitySpeech
    fun inAppChosen(): Boolean = piperChoice != null
    fun inAppAttributes(force: Boolean, strip: Boolean): AudioAttributes = accessibilitySpeech
    val prefs = FakePrefs()
    val stopQ = SerialQueue(run, run.sc.dStop)
    var pendingTail: (() -> Unit)? = null
    var tailUtt = -1
    init {
        for (raw in run.sc.engines) {
            val w = EngineWrapper(raw)
            w.stopExec.sq = stopQ
            w.tts = TextToSpeech(run.engines[raw]!!); w.state = 2
            enginePool.add(w)
        }
    }
    // ---- the fakes of what the speak loop calls outside itself ----
    fun onLoadLanguage(lang: String?, c: String?, v: String?): Int {
        val l = lang ?: ""
        val eng = run.config[l] ?: return TextToSpeech.LANG_NOT_SUPPORTED
        // a language set up on Piper: loadVoice -> loadInApp (engineIndex -1, the voice chosen)
        if (eng == PiperVoices.ENGINE) { engineIndex = -1; piperChoice = InAppVoices.Choice("piper-" + l); return TextToSpeech.LANG_AVAILABLE }
        piperChoice = null
        var idx = -1
        for (i in 0 until enginePool.size) if (enginePool[i].rawPkg == eng && enginePool[i].state == 2) { idx = i; break }
        engineIndex = idx
        if (idx >= 0) {
            val w = enginePool[idx]
            val cl = w.tts
            if (cl == null || cl.engine.dead) clientIsDead(w, "load") else cl.lang = l
        }
        return TextToSpeech.LANG_AVAILABLE
    }
    // loadLanguage(needEngine = true), as the prefetch's logging-off path calls
    // it: null when the language has no engine, else the load
    fun loadLanguage(lang: String?, c: String?, v: String?, needEngine: Boolean, stale: (() -> Boolean)? = null): Int? =
        if (stale != null && stale()) null
        else if (needEngine && LangStore.engineFor(lang ?: "", modeInt).isEmpty()) null else onLoadLanguage(lang, c, v)
    // Backup TTS per language (2026-10-06): a scenario with fallback on has it
    // on for every language, which is what the old global switch meant.
    fun backupFor(lang: String): Boolean = engineFallbackFlag && lang.isNotEmpty()
    fun clientIsDead(w: EngineWrapper, why: String) { w.state = -1 }
    // A refused speak on a client whose engine is gone takes the wrapper out of
    // use (2026-11-11), as the load above does for an engine found dead there.
    fun speakRefused(w: EngineWrapper, c: TextToSpeech, why: String) { if (w.tts === c && w.state == 2 && c.engine.dead) clientIsDead(w, why) }
    fun walkPending(raw: String) = false
    // Invert TTS (2026-11-12): the kind of failure, and whether it may move a
    // language's setting. The fake switchToAlternative below moves the
    // language's engine whatever it is told, as it always did, so these answers
    // do not change what is heard here -- tools/verify/invert proves the
    // decision itself.
    val FAIL_AWAY = 0
    val FAIL_LOAD = 1
    val FAIL_SPEAK = 2
    fun failureIsLasting(raw: String, kind: Int): Boolean = true
    fun mayMoveSetting(lang: String, raw: String, kind: Int): Boolean = !walkPending(raw)
    val appStandInCache = java.util.concurrent.ConcurrentHashMap<String, Pair<String, String>>()
    // The forced load of a chunk with an app's voice (2026-11-19): engineIndex on
    // the engine it names, and the client's voice is that app voice -- labelled
    // "app/<language>/<variant>" (exact, as an app's load is) so a chunk spoken
    // with any other voice, or a load made the wrong way, is a different voice.
    fun loadVoice(p: String, l: Locale, v: String, d: Boolean, exact: Boolean = false) {
        piperChoice = null
        val norm = normPkg(p)
        var idx = -1
        for (i in 0 until enginePool.size) if (enginePool[i].pkg == norm && enginePool[i].state == 2) { idx = i; break }
        engineIndex = idx
        if (idx >= 0) {
            val w = enginePool[idx]
            val cl = w.tts
            if (cl == null || cl.engine.dead) clientIsDead(w, "load") else cl.lang = (if (exact) "app/" else "forced/") + l.language + "/" + v
        }
    }
    fun awaitAppEngineStarting(rawPkg: String, note: String = "") {}
    fun parseVoiceNameAsLocale(s: String?): Locale? = if (s.isNullOrEmpty()) null else Locale(s)
    fun switchToAlternative(lang: String, excluded: Set<String>, setUp: Boolean, why: String): String? {
        if (!engineFallbackFlag) return null
        for (raw in run.sc.engines) {
            if (excluded.contains(normPkg(raw))) continue
            if (!run.sc.supports[raw]!!.contains(lang)) continue
            for (i in 0 until enginePool.size) {
                val w = enginePool[i]
                if (w.rawPkg != raw || w.state != 2 || w.tts?.engine?.dead != false) continue
                run.config[lang] = raw
                engineIndex = i
                piperChoice = null
                w.tts!!.lang = lang
                return raw
            }
        }
        return null
    }
    // An app's Invert TTS (2026-11-10): the first live engine, not one that
    // failed this utterance, that speaks the language -- as switchToAlternative
    // finds one for a language's own voice.
    fun findAppBackup(lang: String, excluded: Set<String>, why: String): Pair<String, Locale>? {
        for (raw in run.sc.engines) {
            if (excluded.contains(normPkg(raw))) continue
            if (!run.sc.supports[raw]!!.contains(lang)) continue
            for (w in enginePool) if (w.rawPkg == raw && w.state == 2 && w.tts?.engine?.dead == false) return Pair(raw, Locale(lang))
        }
        return null
    }
    fun setUpAppAlternative(appPkg: String, voice: LangStore.AppLangVoice, pkg: String, loc: String) {}
    // the ADPF report (2026-10-07) has no scheduler to report to here
    fun reportSynthesisWork(nanos: Long) {}
    // the engine-start ask after an accepted speak: build 7153a96 (2026-12-03)
    // called it here, and the owner had it removed the same day; the stub stays
    // so that a ref from before the removal still compiles against this driver
    fun engineSpoke(rawPkg: String) {}
    //MEMBERS//
    fun utter(request: SynthesisRequest?, callback: SynthesisCallback?, plan: UttSpec) {
        //BODY//
        pendingTail = {
            speakingPkg = null
            if (retryOnEngineDeath === retryOnDeath) retryOnEngineDeath = null
            ENDCB(callback)
        }
    }
    private var lastSpeakId: String? = null
    private var speakSeen = 0
    override fun startUtt(index: Int, spec: UttSpec) {
        run.curUtt = index
        run.genOfUtt[index] = synthesisGeneration + 1
        val cb = SynthesisCallback(); run.callbacks[index] = cb
        val params = Bundle(); params.putParcelable("utteranceId", "u$index")
        val text = if (spec.empty) "" else spec.chunks.joinToString(" ") { it.text }
        // THE ANCHORED CHUNK'S OWN NUMBER IN ITS UTTERANCE (2026-12-25): the speak path resets the counter at chunk 1 and
        // builds the id from it without incrementing, so the i-th chunk of an utterance carries chunk = i + 1. -1 + 1 = 0
        // when the anchor text is not in this utterance, which matches nothing.
        val anchorChunk = run.sc.utts[0].chunks.indexOfFirst { it.text == run.sc.raceAnchor } + 1
        // EV_NOSINK=1 IS THE SAME HARNESS WITHOUT THE SINK, NOT A SHORTER PATH THROUGH IT (2026-12-27). This used to
        // return here, which skipped tailUtt, the kind-1 interrupt and the utterance-end bookkeeping below as well as
        // the sink - so the "no sink" arm was a different instrument, and its figures were never comparable to the
        // sink arm's. Only the sink assignment is conditional now; everything else runs in both configurations.
        // With no sink the stand-in's debug returns before it evaluates the lambda, so the app runs exactly as it
        // does with the switch off, which is the configuration the phone ships in.
        val noSink = System.getenv("EV_NOSINK") == "1"
        if (!noSink) EasyVoiceLogger.sink = { s ->
            if (s.startsWith("endSynthesis #") || s.startsWith("unlockSynthesis")) run.notes.add("$index:$s")
            // THE EMPTY-POOL HOLD'S OWN LINES (2026-12-26). Recorded for the same reason the two above are: a case
            // that asserts on a line nobody kept cannot fail when the line stops being written, and would read green.
            if (s.startsWith("engine wait:")) run.notes.add("$index:$s")
            // kind 3: the interrupt between the chunk's last check and its commit
            // THE ID ARRIVES ON ITS OWN LINE ON ONE OF THE TWO PATHS (2026-12-25). The engine path prints its id inside the
            // speak line ("speak 1: <shape> id=<id> engine=<pkg>"); the in-app Piper path prints the id alone, one line
            // BEFORE "speak 1: <shape>". So the last bare id seen is the id of the chunk being spoken when the speak line
            // arrives, and both paths resolve to the same chunk number.
            val bare = s.trim()
            if (ID_SHAPE.matches(bare)) lastSpeakId = bare
            if (run.sc.raceKind == 3 && index == 0) {
                val spoke = s.startsWith("speak 1: ") || s.startsWith("speak 2: ")
                val byId = if (spoke) speakChunkOf(s) else null
                val ordinal = if (spoke) ++speakSeen else speakSeen
                val oldForm = run.sc.raceAnchor != null && (s == "speak 1: " + run.sc.raceAnchor || s == "speak 2: " + run.sc.raceAnchor)
                if (oldForm || (byId != null && byId == anchorChunk) || (byId == null && spoke && ordinal == anchorChunk)) run.raceInterrupt()
            }
            if (traceOn) println("    %.1f [%d] %s ei=%d".format(run.now, index, s.replace("\n", " "), engineIndex))
        }
        pendingTail = null
        tailUtt = index
        // kind 1: AOSP has set this utterance's callback and the reader's next
        // swipe stops it -- callback stop(), our onStop() -- before our first line
        if (run.sc.raceKind == 1 && index == 0 && !run.raceFired) run.raceInterrupt()
        utter(SynthesisRequest(text, params), cb, spec)
        // NO BOUNDARY IS WRITTEN HERE ANY MORE (2026-12-30): the app's drop rule and its counter are gone, so there is
        // nothing to keep balanced. This line used to write `stopsAtLastEnd = stopsSeen` unconditionally, which was the
        // harness's own blind spot while the app guarded the same write - the instrument balanced a counter the app left
        // unbalanced, so no number here could see the app's behaviour. It goes with the rule.
        if (pendingTail == null) { run.uttEnd[index] = run.now }
    }
    override fun stopNow() { svcOnStop() }
    // THE REBUILD IS NOT MODELLED (2026-12-30): speakpipe has no TextToSpeech client to construct, so the app's
    // restoreEngine is a COUNTED stand-in. The harness can say the rebuild was requested at the release, and nothing
    // about whether the new client ever answered - a scenario that needs the rebuilt client to SPEAK is not expressible
    // here, and that is the state this harness cannot reach.
    fun restoreEngine(pkg: String, why: String, viaSystem: Boolean = false, quiet: Boolean = false) { run.rebuildRequests++ }
    // THE DEATH AXIS (2026-12-24): the app's handler is now fed by the client's own answers, not by a service
    // connection - the harness drives it directly, which is exactly what the app does when getVoices answers nothing.
    override fun death(raw: String) { onEngineProcessGone(raw) }
    override fun tick() {
        val t = pendingTail ?: return
        if (!isStopped && !isFlushed) return
        pendingTail = null
        t()
        run.uttEnd[tailUtt] = run.now
        // the boundary is gone with the drop rule (2026-12-30), so nothing is balanced here
    }
}
// ---- SVC TEMPLATE END ----
//SERVICES//

fun runOne(sc: Scenario, newCode: Boolean): Run {
    val run = Run(sc, "")
    LangStore.run = run
    PiperEngine.sim = PiperSim(run)
    val svc: Svc = if (newCode) NewSvc(run) else OldSvc(run)
    svcRef = svc
    // every step of every thread may end the parked wait; check after each
    run.startAt(0, 0.0)
    while (run.q.isNotEmpty()) {
        val e = run.q.poll(); run.now = e.t; e.run(); svc.tick()
        // kind 2: a late stop of utterance 0, after it ended and before AOSP let
        // go of it (its callback finished, so stop() does nothing to it)
        if (sc.raceKind == 2 && !run.raceFired && run.uttEnd.containsKey(0)) {
            run.raceFired = true
            run.callbacks[0]?.stop()
            svc.stopNow()
            if (sc.utts.size > 1) run.startAt(1, run.now + sc.u2delay)
        }
        val ws = run.waitingStart
        if (ws >= 0 && run.uttEnd.containsKey(ws - 1)) { run.waitingStart = -1; run.startAt(ws, run.now) }
        // A READER'S NEXT SWIPE DOES NOT WAIT FOR OUR INTERRUPT (owner via main, 2026-12-24). This harness sent the
        // second utterance only from the interrupt's own path, so when the new code reached the anchor chunk later
        // - or a fault ended utterance 0 first - the second utterance was never sent at all, and the run read as
        // the app having gone quiet. It cannot tell "the app did nothing" from "we never asked"; now it asks.
        if (sc.utts.size > 1 && !run.scheduledAt.containsKey(1) && run.uttEnd.containsKey(0) &&
            !run.interruptAt.containsKey(0) && (sc.raceKind >= 3 || sc.interrupt != null)) {
            run.anchorNeverReached = true
            run.startAt(1, run.now + sc.u2delay)
        }
        if (++run.steps > 200000) { run.failure = "runaway"; break }
    }
    return run
}


// ---- THE EMPTY POOL: THE FIRST UTTERANCE ON A FRESH INSTALL (2026-12-26) ----
// The app used to HOLD the first utterance while nothing was attached, bounded at 30000 ms, and then answer
// -4 (ERROR_SERVICE) rather than a silent -3. THE HOLD IS DELETED (owner, 2026-12-30, through main: "30 सेकंड
// वाला इंतजार ... बिल्कुल तुरंत"), so these cases now assert what is true without it. Both are deterministic
// and run once, beside the sweep, because the sweep's random scenarios always build a pool.
//   A  nothing ever attaches: the utterance is answered at once - one error, -4, a completed callback, no
//      chunk played - and NO line says it is holding the utterance or that a bound expired.
//   B  an engine attaches after the utterance began: it does NOT get that utterance. The client is answered
//      -4 at once, nothing is played on the late engine, and the callback completes. That is the behaviour
//      the owner chose when he deleted the wait; the harness records it instead of mourning the old hand-over.
// THE CEILING IS MEASURED, NOT CHOSEN BY TASTE: with the wait gone these cases measured 0 ms, so anything that
// is a wait has to fit under NO_WAIT_CEILING_MS (1000) to hide here. The old assertion was "the hold lasted at
// least 30000 ms" - the same wall clock, read in the other direction.
// WHERE A PLANT HAS TO GO, so the next person does not repeat it (2026-12-30). The clauses that read the log
// were proved by planting a line in the app, and the first two plants went where the code reads most naturally
// rather than where THIS case executes: the string never reached the sink and the clause stayed green for the
// wrong reason. A plant belongs in the branch the case actually takes - for these, the `wrapper == null` branch
// and the `tts == null` branch of the speak path - and it must be built from a value that is in scope in the
// lifted region (`normPkg(failedPkg)`, `normPkg(wrapper.rawPkg)`); `wantedPkg` is not, and the harness refusing
// to compile is how the wrong place was found.
fun emptyPoolCases(): Int {
    var fails = 0
    // THE CEILING THE NO-WAIT CASES ARE MEASURED AGAINST (2026-12-30): 1000 ms. The case it guards measured 0 ms; the
    // bound it replaces was 30000. Anything between those two that is a wait has to fit under a second to pass.
    val NO_WAIT_CEILING_MS = 1000L
    fun check(ok: Boolean, what: String) { if (!ok) { fails++; println("EMPTYPOOL FAIL: " + what) } else println("EMPTYPOOL ok: " + what) }
    // A LINE THE APP DID NOT WRITE IS NOT A LINE THE APP GOT WRONG (2026-12-27). Four of these checks read the app's
    // log, and with EV_NOSINK=1 there is no log to read: they failed, and turned the no-sink arm red for a reason
    // that belongs to the instrument. Under no sink they are reported as not applicable, and the checks that read
    // behaviour - errors, the code, the callback, the elapsed time - still run and still fail.
    val sinkInstalled = System.getenv("EV_NOSINK") != "1"
    fun checkLine(ok: Boolean, what: String) { if (!sinkInstalled) println("EMPTYPOOL n/a (no sink, the line is the instrument's): " + what) else check(ok, what) }
    for (attachAfter in listOf(-1L, 200L)) {
        // THE LABELS NAME WHAT THESE CASES ASSERT, NOT A BOUND THE APP NO LONGER HAS (2026-12-31). They were
        // EMPTYPOOL_BOUND_30S and EMPTYPOOL_ATTACH_INSIDE, from when the app held the first utterance for 30000 ms:
        // "inside the bound" meant "the engine attached while the hold was still running". The hold was deleted on
        // 2026-12-30 (the owner's "30 second wait ... absolutely immediate"), so nothing is inside anything now - case
        // A has no engine at all, and case B's engine attaches after the utterance has already been answered. A label
        // that names a quantity the code does not have is a lie inside the instrument, and the kind nothing fails on.
        // Checked at 81174690: these two strings appear in this file only - no baseline row, no plant, no doc and no
        // workflow keys off them, so the rename breaks nothing that reads them.
        val label = if (attachAfter < 0) "EMPTYPOOL_NOTHING_ATTACHES" else "EMPTYPOOL_LATE_ATTACH_GETS_NOTHING"
        val sc = Scenario(11)
        val run = Run(sc, label)
        LangStore.run = run
        PiperEngine.sim = PiperSim(run)
        val svc = NewSvc(run)
        svcRef = svc
        svc.enginePool.clear()                       // nothing attached: the fresh install
        val lang = "eng"
        val pkg = sc.config[lang] ?: sc.engines[0]
        val norm = pkg.replace("-", "").replace("_", "")
        val spec = UttSpec(listOf(ChunkSpec("empty-pool", lang, 0, 400.0)), lang, "")
        val began = System.nanoTime()
        if (attachAfter < 0) {
            svc.startUtt(0, spec)                    // blocks for the whole bound, on this thread
        } else {
            val worker = Thread { svc.startUtt(0, spec) }
            worker.isDaemon = true
            worker.start()
            val attach = Thread {
                try { Thread.sleep(attachAfter) } catch (_: InterruptedException) { return@Thread }
                val w = svc.EngineWrapper(pkg)
                w.stopExec.sq = svc.stopQ
                w.tts = TextToSpeech(run.engines[pkg]!!)
                w.state = 2
                svc.enginePool.add(w)
                // engineSettled() is private in the app; the hold polls under syncLock.wait(50) and re-reads
                // the pool each time, so adding the wrapper is enough and no notify is needed.
                synchronized(svc.syncLock) { (svc.syncLock as Object).notifyAll() }
            }
            attach.isDaemon = true
            attach.start()
            attach.join(attachAfter + 5000)
            // Pump the events the utterance posts until the worker's own onSynthesizeText returns. The worker
            // posts as it goes, so this polls rather than draining once: an empty queue means "not posted yet",
            // not "done", and draining once would read the utterance as having spoken nothing.
            // DRAIN AFTER THE WORKER RETURNS, NOT ONLY WHILE IT RUNS (2026-12-27). The utterance posts its
            // chunk's play and done events and returns; a pump that stopped with the worker left them in the
            // queue, so case B passed on "nothing complained" while plays=0 and dones=0 - a green that heard
            // nothing. The queue is now drained to empty after the worker is done, and case B asserts the play.
            var steps = 0
            val deadline = System.currentTimeMillis() + 15000
            while (System.currentTimeMillis() < deadline && steps < 50000) {
                val e = run.q.poll()
                if (e != null) { run.now = e.t; e.run(); steps++ } else {
                    if (!worker.isAlive) break
                    Thread.sleep(5)
                }
            }
            var drain = 0
            while (drain++ < 20000) { val e = run.q.poll() ?: break; run.now = e.t; e.run(); steps++ }
            if (worker.isAlive) svc.stopNow()        // it did not finish on its own: release it and say so
            worker.join(5000)
        }
        val elapsedMs = (System.nanoTime() - began) / 1_000_000L
        val cb = run.callbacks[0]
        val notes = run.notes.joinToString("\n")
        val heldLine = notes.contains("engine wait: no client for " + norm + " yet, holding the utterance up to 30000 ms")
        val wentOn = Regex("engine wait: " + Regex.escape(norm) + " attached after (\\d+) ms, the utterance goes on").find(notes)
        val timedOut = Regex("engine wait: no client for " + Regex.escape(norm) + " after (\\d+) ms").find(notes)
        val errors = cb?.errors ?: 0
        val code = cb?.lastErrorCode ?: 0
        val dones = cb?.dones ?: 0
        val plays = run.plays.size
        println("EMPTYPOOL " + label + ": " + pkg + " elapsed=" + elapsedMs + " ms errors=" + errors + " code=" + code +
            " dones=" + dones + " plays=" + plays + " heldLine=" + heldLine + " wentOn=" + (wentOn != null) + " timeoutLine=" + (timedOut != null))
        if (attachAfter < 0) {
            check(cb != null, label + ": the client's callback exists at all")
            check(errors == 1 && code == TextToSpeech.ERROR_SERVICE, label + ": exactly one error and it is -4 (ERROR_SERVICE), not -3 and not silence (errors=" + errors + " code=" + code + ")")
            check(dones >= 1, label + ": the callback was completed, so the client was told something (dones=" + dones + ")")
            // THE CEILING COMES FROM THE MEASUREMENT, NOT FROM TASTE: this case measured 0 ms (no engine, no clock in it,
            // only the pool lookup and the callback). NO_WAIT_CEILING_MS is 1000 - thirty times the whole scenario's own
            // work, and thirty times under the bound that used to stand here, so a wait of any shape that came back
            // would have to be under a second to hide.
            check(elapsedMs <= NO_WAIT_CEILING_MS, label + ": the utterance was answered at once, with no wait (elapsed=" + elapsedMs + " ms, ceiling " + NO_WAIT_CEILING_MS + ")")
            check(plays == 0, label + ": no chunk was handed to an engine, because there was none (plays=" + plays + ")")
            checkLine(!heldLine, label + ": no line says it is holding the utterance")
            checkLine(timedOut == null, label + ": no line says a bound expired")
        } else {
            // AN ENGINE THAT ATTACHES AFTER THE UTTERANCE BEGAN DOES NOT GET THAT UTTERANCE. That is the behaviour the
            // owner chose when he deleted the wait, and the harness records it rather than mourning the old hand-over.
            check(errors == 1 && code == TextToSpeech.ERROR_SERVICE, label + ": the late engine does NOT get the utterance: it is answered -4 (errors=" + errors + " code=" + code + ")")
            check(plays == 0, label + ": no chunk was handed to the engine that attached late (plays=" + plays + ")")
            check(dones >= 1, label + ": the client's utterance completed rather than being left open (dones=" + dones + ")")
            check(elapsedMs <= NO_WAIT_CEILING_MS, label + ": the answer came at once, not at a bound (elapsed=" + elapsedMs + " ms, ceiling " + NO_WAIT_CEILING_MS + ")")
            checkLine(!heldLine && timedOut == null, label + ": no hold line and no bound line")
        }
    }
    return fails
}

// ---- THE NATIVE PATH: WHERE setSpeechRate AND setPitch ACTUALLY GO (2027-01-02) ----
// WHY THIS CASE EXISTS. The rate/pitch cache (EngineWrapper.rateFor/pitchFor) is on the path that hands a chunk to an
// INSTALLED engine's client, and a count of those pushes is only worth reading if something reaches that path: the
// first attempt at this figure read 0 over 2000 scenarios and said nothing about the app, because the draws had put
// every language on an in-app voice, which is handed its rate and pitch inside the request and never sees either
// setter. So the reachability is a case, not a hope: this builds the scenario by hand - one language, one installed
// engine, one utterance of three chunks, no in-app voice and no app in front - runs both arms, and asserts that the
// client was pushed on each. A count with no such case behind it is a 0 nobody can trust.
// PROVED IT CAN GO RED FOR THE RIGHT REASON (2027-01-02): with both push sites deleted from EasyVoiceTtsService.kt the
// case reads "new: setSpeechRate reached that client (pushes=0)" and the verdict carries nativePushFails=2; with them
// back it reads 0. That is the whole reason this is a case and not a sentence in a comment.
// WHAT IT PRINTS, AND WHY THE REPEAT IS PRINTED RATHER THAN GATED. `repeat` is a push of a number the same client was
// already given - the call the cache exists to remove. It is printed per arm because the answer is a finding about
// the tree, and a gate on it would be a gate on a number nobody has agreed a direction for. Read it with the chunks.
fun nativePushCases(): Int {
    var fails = 0
    fun check(ok: Boolean, what: String) { if (!ok) { fails++; println("NATIVEPUSH FAIL: " + what) } else println("NATIVEPUSH ok: " + what) }
    for (newCode in listOf(false, true)) {
        val arm = if (newCode) "new" else "old"
        val sc = Scenario(1, false, noPiper = true, noApps = true)
        // A type-1 chunk in dual mode (its English), a type-0 chunk in the others: a type-0 chunk in dual mode is
        // whitespace only and is never spoken, which would leave this case measuring an empty utterance.
        val type = if (sc.mode == 1) 1 else 0
        sc.utts.clear()
        sc.utts.add(UttSpec(listOf(ChunkSpec("np1", "eng", type, 300.0), ChunkSpec("np2", "eng", type, 300.0),
            ChunkSpec("np3", "eng", type, 300.0)), "eng", ""))
        sc.faults.clear(); sc.piperLangs.clear(); sc.piperFaults.clear()
        sc.interrupt = null; sc.death = null; sc.raceKind = 0
        sc.config["eng"] = sc.engines[0]
        val run = runOne(sc, newCode)
        println("NATIVEPUSH " + arm + ": mode " + sc.mode + " chunks " + run.nativeChunks + " plays " + run.plays.size +
            " ratePushes " + run.ratePushes + " rateRepeats " + run.rateRepeats +
            " pitchPushes " + run.pitchPushes + " pitchRepeats " + run.pitchRepeats)
        check(run.nativeChunks > 0, arm + ": a chunk reached an installed engine's client at all (chunks=" + run.nativeChunks + ")")
        check(run.ratePushes > 0, arm + ": setSpeechRate reached that client (pushes=" + run.ratePushes + ")")
        check(run.pitchPushes > 0, arm + ": setPitch reached that client (pushes=" + run.pitchPushes + ")")
    }
    return fails
}

// audio of utterance 1 still playing after the interrupt and its stop
fun leakOf(run: Run, sc: Scenario): Double {
    val t = run.interruptAt[0] ?: return 0.0
    val lim = t + sc.dStop + 3.0
    return run.plays.filter { it.utt == 0 && it.end > lim }.sumOf { it.end - lim }
}
// THE ONE DIFFERENCE THAT IS ALLOWED (owner via main, 2026-12-24): the release arrives after the sentence instead
// of under it, and the old code's own early end is undone. Expressed as a property, never as a count: every chunk
// the old arm heard must be heard again, in the same order, on the same engine, in the same voice -- and the new
// arm may only ADD audio the old arm never delivered, either a chunk it cut short or one it never reached. Any
// other difference (a chunk lost, a voice changed, an order changed, a chunk cut that used to play to its end) is
// a failure and is named by the caller.
fun onlyTheReleaseDiffers(o: Run, w: Run, u: Int): Boolean = explainDiff(o, w, u) != null
// WHICH PERMITTED REASON A DIFFERENCE USES, OR NULL FOR NONE (owner via main, 2026-12-24). Four named permissions,
// each narrow enough to be checked by eye, each counted on its own so the result line says which one every
// explained difference leaned on. Anything not named here is a failure.
//   P1  a chunk the old arm CUT is played to its end                     (the release arrives after the sentence)
//   P2  a chunk the old arm never reached is played                      (its utterance died before that chunk)
//   P3  a chunk's engine differs ONLY where the old arm's own chunk on it FAILED (the documented switch to an
//                                                                        alternative after an engine error)
//   P4  the utterance ends by the named error hand-over (#9) and completes its callback once, where the old arm's
//       utterance was stopped by the stop the app itself issued and its callback never completed
fun explainDiff(o: Run, w: Run, u: Int): String? {
    val so = fullOf(o, u); val sn = fullOf(w, u)
    val no = o.notes.filter { it.startsWith("$u:") }; val nw = w.notes.filter { it.startsWith("$u:") }
    val co = o.callbacks[u]?.dones ?: 0; val cw = w.callbacks[u]?.dones ?: 0
    if (so != sn) {
        var i = 0; val extra = ArrayList<String>()
        for (k in sn) { if (i < so.size && k == so[i]) i++ else extra.add(k) }
        if (i == so.size) {
            var p1 = false; var p2 = false; var ok = extra.isNotEmpty()
            for (k in extra) {
                val inOld = o.plays.filter { it.utt == u && it.key() == k }
                if (inOld.isEmpty()) { p2 = true; continue }
                if (inOld.all { it.cut }) { p1 = true; continue }
                ok = false; break
            }
            if (ok && p1) return "P1"
            // P2 IS A BLANKET, AND THE SET IS NOT CLOSED UNDER IT (2026-12-24). It accepts ANY chunk the new arm plays
            // that the old arm has no play for at all - including a new arm that played straight past an interrupt,
            // which from inside this condition looks exactly like a chunk the old arm never reached. What keeps it
            // sound is not P2: it is the separate counter "interrupted audio still playing after its stop" (and the
            // anchor counts), which is watched on its own. So a new shape must NEVER be filed under P2, and anyone
            // widening it has to widen that counter too or the hole is silent.
            if (ok && p2) return "P2"
        }
        // P3 and P5: the same chunks in the same order, but one goes to a different ENGINE. Text and language must
        // still match; only the engine may differ, and only for one of two named reasons.
        if (so.size == sn.size && so.isNotEmpty()) {
            var ok = true; var forced = false; var configured = false
            for (j in so.indices) {
                if (so[j] == sn[j]) continue
                val fa = so[j].split("|"); val fb = sn[j].split("|")
                if (fa.size < 6 || fb.size < 6) { ok = false; break }
                if (fa[1] != fb[1] || fa[5] != fb[5]) { ok = false; break }
                val oldEngine = fa[0]; val newEngine = fb[0]; val lang = fa[5]
                val oldEngineFailed = o.plays.any { it.engine == oldEngine && it.errored }
                val newIsConfigured = o.sc.config[lang] == newEngine
                if (oldEngineFailed) forced = true else if (newIsConfigured) configured = true else { ok = false; break }
            }
            if (ok && forced) return "P3"
            if (ok && configured) return "P5"
        }
        return null
    }
    // P4 NO LONGER READS A NOTE FROM THE NEW ARM (2026-12-24): the logging removal means the new code writes no
    // notes at all, so `nw.any { it == "$u:endSynthesis #9" }` could never be true again and P4 was unreachable -
    // an explanation that cannot fire is a hole in the set, not a passing check. What P4 means is that the
    // utterance now ends through the error hand-over and completes its callback; the hand-over is what the OLD
    // arm's note records, and the extra done is the new arm's side of it.
    if (no.any { it == "$u:endSynthesis #9" } && cw == co + 1) return "P4"
    return null
}
fun onlyTheReleaseDiffersUnused(o: Run, w: Run, u: Int): Boolean {
    val so = fullOf(o, u); val sn = fullOf(w, u)
    if (so == sn) return false
    var i = 0
    val extra = ArrayList<String>()
    for (k in sn) { if (i < so.size && k == so[i]) i++ else extra.add(k) }
    if (i != so.size) return false                     // a chunk the old arm heard is missing or out of order
    for (k in extra) {
        val inOld = o.plays.filter { it.utt == u && it.key() == k }
        if (inOld.isEmpty()) continue                  // the old arm never reached it: its utterance died first
        if (inOld.all { it.cut }) continue             // the old arm cut it; the release no longer does
        return false                                   // it played to its end in the old arm too: this is new audio
    }
    return true
}
// the chunks of an utterance heard to the end (before its interrupt), in order
fun fullOf(run: Run, utt: Int): List<String> {
    val until = run.interruptAt[utt] ?: Double.MAX_VALUE
    return run.plays.filter { it.utt == utt && !it.cut && !it.errored && it.end <= until }.sortedBy { it.start }.map { it.key() }
}
fun summary(run: Run, utt: Int): String {
    // An interrupted utterance is compared up to its interrupt: what plays after
    // it is the stop's business, counted on its own below.
    val until = run.interruptAt[utt] ?: Double.MAX_VALUE
    val full = run.plays.filter { it.utt == utt && !it.cut && !it.errored && it.end <= until }.sortedBy { it.start }.map { it.key() }
    val cb = run.callbacks[utt]
    val ended = run.uttEnd.containsKey(utt)
    // No utterance's callback is started since 2026-10-14 (no AudioTrack per
    // utterance; an empty one's earlier the same day), so only its done is
    // compared. The new code's starts are counted on their own and must be 0.
    // A NOTE IS NOT BEHAVIOUR (2026-12-24). This string carried the utterance's notes, and the logging removal means
    // the old arm writes "endSynthesis #7" where the new one writes nothing - so every utterance in the run was
    // "different" because of a log line, and 3893 of 4434 differences at 5000 scenarios were exactly that, with the
    // plays identical. The notes are asserted on their own below (the new arm must write NONE) and explainDiff still
    // reads them off the runs directly, so nothing that needs a note has lost it.
    return "full=$full cb=${cb?.dones} ended=$ended"
}

// ---------------- WHERE A WORD WENT (2026-12-29, 0155) ----------------
// The fused figures could not say what happened to a chunk: differ counted a dropped word, a held utterance and a
// reordered one the same way, and "lost words" had to be withdrawn twice because of it. This classifies one arm's
// own events into four categories that cannot both move on one event, plus the population the owner's decision
// trades against: the scenarios where a stop landed on silence.
//
// THE FOUR, AND WHY THEY ARE DISJOINT:
//   dropped        an expected chunk nobody heard and nothing refused: it was never asked for.
//   newly cut      an expected chunk heard in a SHORTER form: the words it kept were spoken, and the app's chunk
//                  boundaries moved. Not a lost word, and a different sentence about the app.
//   reordered      every chunk of that utterance heard exactly once, in a different order. A hold is NOT this: a
//                  held utterance is heard in the right order, later.
//   refusedLost    the client's callback refused it and it was never played: 0150's category, which a refusal alone
//                  is not.
//   held           the delay an utterance's start carried behind a stopped one: cases, worst and mean, because the
//                  figure his ear is compared against is a wait, not a tally.
class Fate {
    var dropped = 0; var newlyCut = 0; var reordered = 0; var refusedLost = 0
    // AN UTTERANCE THE APP NEVER BEGAN IS NOT A LOST WORD (2026-12-29, 0155). The first draft of this counted every
    // chunk of every utterance that was never spoken, and at 20,000 scenarios it reported 33,203 "dropped" words -
    // nearly all of them scenarios with no engine to speak to, where nothing was asked for and nothing could be. That
    // is a category error dressed as a finding, so it has its own counter and its own line: nothing was asked, so
    // nothing was lost. What `dropped` means from here is a chunk of an utterance the app HAD STARTED and did not ask
    // for.
    var neverAsked = 0
    // AND AN UTTERANCE THAT BEGAN BUT ASKED FOR NOTHING IS NOT A LOST WORD EITHER (2026-12-29, 0155). The second
    // draft counted those as dropped and read 33,203 "dropped" words at 20,000 scenarios, nearly all of them
    // utterances that started against an engine which then failed, or a language with nothing to speak. Nothing was
    // asked of anybody, so nothing was lost by the chunk rules - that population belongs to the anchor and fault
    // figures, which already own it. `dropped` from here means a chunk of an utterance the app DID speak, that it
    // never asked for.
    var startedSilent = 0
    // AND A CHUNK NOBODY HEARD BECAUSE THE USER STOPPED IS NOT DROPPED (2026-12-29, 0155). A stop means the rest of
    // that utterance is asked to be silent: the chunks after it were never heard because they were never wanted. They
    // are counted here so the figure is visible, and they are not a finding.
    var stoppedRest = 0
    // AND A CHUNK THAT WAS HANDED TO AN ENGINE AND NOT HEARD IS NOT DROPPED (2026-12-29, 0155). Third draft: it read
    // 2,548 "dropped" chunks in 5,000 scenarios, and the samples were chunks the app HAD handed to an engine which then
    // failed, timed out or was never started - the engine's outcome, which the fault and anchor figures own. Dropped
    // means what the owner said it means: expected, never asked for, never heard. Asked and not heard has its own
    // counter here so the population stays visible and out of the finding.
    var askedNotHeard = 0
    // AND A CHUNK IN A LANGUAGE THAT HAD NOTHING TO SPEAK IN THIS SCENARIO IS THE SCENARIO'S OWN CONDITION
    // (2026-12-29, 0155). Fourth draft, and the last one: 2,166 chunks of 5,000 scenarios were still "dropped", and
    // their samples were the chunks of a language this scenario gave no engine or no voice. That is not the app
    // losing a word, it is the app having nothing to say it with, and the language-resolution figures own it. The
    // test is the scenario's own: was ANY chunk in this utterance in this language ever asked for? If one was, the
    // language had a voice here, and a chunk of it that was never asked for is a real drop.
    var declaredNoVoice = 0
    var heldCases = 0; var heldMs = 0.0; var heldWorstMs = 0.0
    val samples = ArrayList<String>()
    fun add(o: Fate) {
        dropped += o.dropped; newlyCut += o.newlyCut; reordered += o.reordered; refusedLost += o.refusedLost
        neverAsked += o.neverAsked; startedSilent += o.startedSilent; stoppedRest += o.stoppedRest
        askedNotHeard += o.askedNotHeard; declaredNoVoice += o.declaredNoVoice
        heldCases += o.heldCases; heldMs += o.heldMs
        if (o.heldWorstMs > heldWorstMs) heldWorstMs = o.heldWorstMs
        for (x in o.samples) if (samples.size < 5) samples.add(x)
    }
    fun meanMs(): Double = if (heldCases == 0) 0.0 else heldMs / heldCases
}

fun classify(expected: List<List<String>>, played: List<Pair<Int, String>>, refused: Set<String>,
             asked: Set<String>, langOf: Map<String, String>, askedLangs: Set<String>,
             heldMs: Map<Int, Double>, started: Set<Int>, stopped: Set<Int>): Fate {
    val f = Fate()
    for ((_, ms) in heldMs) if (ms > 1e-6) { f.heldCases++; f.heldMs += ms; if (ms > f.heldWorstMs) f.heldWorstMs = ms }
    for (u in expected.indices) {
        val want = expected[u]
        val got = played.filter { it.first == u }.map { it.second }
        // nothing was asked for this utterance at all: its chunks are not lost, they were never wanted from us.
        if (!started.contains(u)) { f.neverAsked += want.size; continue }
        if (got.isEmpty()) { f.startedSilent += want.size; continue }
        for (t in want) {
            if (got.contains(t)) continue
            // a stopped utterance: what it did not reach was asked to be silent, not lost.
            if (stopped.contains(u)) { f.stoppedRest++; continue }
            val shorter = got.firstOrNull { g -> g != t && t.startsWith(g) }
            if (shorter != null) {
                f.newlyCut++
                if (f.samples.size < 5) f.samples.add("u" + u + " newly cut: wanted '" + t.take(32) + "', heard '" + shorter.take(32) + "'")
            } else if (refused.contains(u.toString() + "|" + t)) {
                f.refusedLost++
            } else if (asked.contains(u.toString() + "|" + t)) {
                f.askedNotHeard++
            } else if (!askedLangs.contains(u.toString() + "|" + (langOf[u.toString() + "|" + t] ?: ""))) {
                f.declaredNoVoice++
            } else {
                f.dropped++
                if (f.samples.size < 5) f.samples.add("u" + u + " dropped: '" + t.take(32) + "' was never asked for and never heard")
            }
        }
        if (want.size > 1 && got.size == want.size && got.toSet() == want.toSet() && got != want) {
            f.reordered++
            if (f.samples.size < 5) f.samples.add("u" + u + " reordered: " + got.map { it.take(8) } + " for " + want.map { it.take(8) })
        }
    }
    return f
}

// THE BREAKS, AND THEY ARE THE PROOF THE FOUR ARE DISJOINT (2026-12-29, 0155). Each event is engineered to belong to
// exactly one category, and the self-test fails if any other counter moves. A split whose counters move together is
// the fused figure with more names, which is what this patch exists to end.
fun classifySelftest(): Int {
    var bad = 0
    fun one(name: String, expected: List<List<String>>, played: List<Pair<Int, String>>, refused: Set<String>,
            asked: Set<String>, langOf: Map<String, String>, askedLangs: Set<String>,
            held: Map<Int, Double>, started: Set<Int>, stopped: Set<Int>, mine: (Fate) -> Int) {
        val f = classify(expected, played, refused, asked, langOf, askedLangs, held, started, stopped)
        val others = listOf(f.dropped, f.newlyCut, f.reordered, f.refusedLost, f.heldCases, f.neverAsked,
            f.startedSilent, f.stoppedRest, f.askedNotHeard, f.declaredNoVoice).toMutableList()
        others.remove(mine(f))
        if (mine(f) != 1 || others.any { it != 0 }) {
            println("FAIL classify/" + name + ": dropped=" + f.dropped + " cut=" + f.newlyCut + " reordered=" + f.reordered +
                    " refusedLost=" + f.refusedLost + " held=" + f.heldCases)
            bad++
        } else println("ok classify/" + name)
    }
    val up = setOf(0, 1); val no = emptySet<Int>(); val none = emptySet<String>()
    // a language that had a voice here: the chunk's own language was asked for elsewhere in the same utterance.
    val en = mapOf("0|a" to "en", "0|b" to "en", "0|abcdef" to "en", "0|abc" to "en")
    val hadEn = setOf("0|en")
    one("dropped", listOf(listOf("a", "b")), listOf(Pair(0, "a")), emptySet(), none, en, hadEn, emptyMap(), up, no) { it.dropped }
    one("newly cut", listOf(listOf("abcdef")), listOf(Pair(0, "abc")), emptySet(), none, en, hadEn, emptyMap(), up, no) { it.newlyCut }
    one("reordered", listOf(listOf("a", "b")), listOf(Pair(0, "b"), Pair(0, "a")), emptySet(), none, en, hadEn, emptyMap(), up, no) { it.reordered }
    one("refused and lost", listOf(listOf("a", "b")), listOf(Pair(0, "b")), setOf("0|a"), setOf("0|a"), en, hadEn, emptyMap(), up, no) { it.refusedLost }
    one("held", listOf(listOf("a")), listOf(Pair(0, "a")), emptySet(), none, en, hadEn, mapOf(1 to 250.0), up, no) { it.heldCases }
    // and the rest: an utterance nobody asked for, one that began and asked for nothing, one the user stopped, a
    // chunk handed to an engine that did not play it, and a chunk in a language this scenario had no voice for.
    one("never asked", listOf(listOf("a")), emptyList(), emptySet(), none, en, hadEn, emptyMap(), emptySet(), no) { it.neverAsked }
    one("began but asked for nothing", listOf(listOf("a")), emptyList(), emptySet(), none, en, hadEn, emptyMap(), setOf(0), no) { it.startedSilent }
    one("stopped", listOf(listOf("a", "b")), listOf(Pair(0, "a")), emptySet(), none, en, hadEn, emptyMap(), up, setOf(0)) { it.stoppedRest }
    one("asked and not heard", listOf(listOf("a", "b")), listOf(Pair(0, "a")), emptySet(), setOf("0|a", "0|b"), en, hadEn, emptyMap(), up, no) { it.askedNotHeard }
    one("no voice for its language", listOf(listOf("a", "b")), listOf(Pair(0, "a")), emptySet(), none, en, emptySet(), emptyMap(), up, no) { it.declaredNoVoice }
    println("classify: " + (10 - bad) + " of 10 categories moved only by their own event" +
            (if (bad > 0) " -- FAILED" else ""))
    return bad
}

fun main(args: Array<String>) {
    // THE CLASSIFICATION'S OWN BREAKS RUN BEFORE THE SWEEP (2026-12-29, 0155): five engineered events, each moving
    // only its own counter. EV_CLASSIFY=1 asks that question alone and stops.
    if (System.getenv("EV_CLASSIFY") == "1") {
        val bad = classifySelftest()
        println("HARNESS VERDICT: " + (if (bad == 0) "PASS" else "FAIL") +
                " classify ten categories, each moved only by its own event")
        kotlin.system.exitProcess(if (bad == 0) 0 else 1)
    }
    val n = args.getOrNull(0)?.toInt() ?: 100000
    if (args.getOrNull(1) == "dump") {
        val sc = Scenario(n)
        println("app " + sc.appSetup?.langs?.map { it.iso3 + ":" + it.enginePkg + "/" + it.variant + (if (it.backup) "+b" else "") })
        println("mode ${sc.mode} fb ${sc.fallback} lat ${sc.latency} cfg ${sc.config} faults ${sc.faults.mapValues { "${it.value.immediate}/${it.value.at.toInt()}/${it.value.code}" }} death ${sc.death} int ${sc.interrupt} mainHop ${sc.mainHop} dStop ${sc.dStop}")
        for (u in sc.utts) println("  utt " + u.chunks.map { it.text + "(" + it.type + "," + it.dur.toInt() + ")" } + " firstLoad=" + u.firstLoad)
        for (newCode in listOf(false, true)) {
            println(if (newCode) "NEW" else "OLD")
            traceOn = args.getOrNull(2) == "trace"
            val run = runOne(Scenario(n), newCode)
            traceOn = false
            for (p in run.plays) println("  u${p.utt} ${p.engine} ${p.text} %.1f-%.1f cut=${p.cut} err=${p.errored}".format(p.start, p.end))
            println("  notes ${run.notes} ends ${run.uttEnd} int ${run.interruptAt}")
        }
        return
    }
    var selfCheckFails = 0
    // THE CLASSIFICATION'S BREAKS RUN IN EVERY SWEEP, NOT ONLY WHEN ASKED (2026-12-29, 0155). The four categories and
    // the hold are only disjoint if an event engineered for one of them moves no other counter, and a proof that only
    // runs when someone remembers to ask is not a gate. These five events cost microseconds and land in selfCheckFails,
    // which already has an exact-0 baseline row - so a split whose counters move together turns the run red.
    selfCheckFails += classifySelftest()
    // A CHECK THAT CANNOT BE SHOWN TO FAIL FOR THE RIGHT REASON IS A CHECK THAT WILL FAIL FOR THE WRONG ONE
    // (2026-12-27). The note rule below is only as good as this harness's knowledge of whether the tree it lifts logs
    // at all, so the knowledge is proved on one seed instead of assumed: a note must appear exactly when APP_LOGS says
    // the app logs. gen.py writes APP_LOGS from the file it lifts, so a tree that gains or loses its logger moves the
    // flag, and this check says so on the very next run rather than two days later. THIS IS THE MECHANISM FOR THE
    // CONDITION 8af9643b's LABEL DESCRIBED BY HAND, and it replaces that label: the sentence and the tree cannot
    // drift apart if the sentence is derived from the tree and proved against a note.
    if (System.getenv("EV_NOSINK") == "1") {
        println("SELFCHECK n/a: no sink is installed, so no note can be written and the note path cannot be checked in this configuration")
    } else {
        val probe = runOne(Scenario(2), true)
        val ok = probe.notes.isNotEmpty() == APP_LOGS
        println("SELFCHECK " + (if (ok) "ok" else "FAIL") + ": a note is written exactly when this tree logs (APP_LOGS=" +
            APP_LOGS + ", notes on seed 2 = " + probe.notes.size + ")")
        if (!ok) selfCheckFails++
    }
    var differ = 0; var cases = 0; var chunksHeard = 0
    // WHAT THIS RUN THREW AWAY, AND WHY (2026-12-27). Every path that drops a scenario before the comparison is one
    // accounted category, printed with its share, and an undeclared discard over 2% of the space fails the run. The
    // case that earned this: 88,661 of 200,000 scenarios were being skipped by a stale assertion, and the harness said
    // only "88,661 differ" - a number a reader could not tell apart from a finding. A harness must be as loud about
    // what it did not measure as about what it did.
    val discards = LinkedHashMap<String, Int>()
    fun discard(kind: String) { discards[kind] = (discards[kind] ?: 0) + 1 }
    // ONE MESSAGE IS NOT A FINDING (2026-12-27). A count of differences hides that they can all be one sentence, which
    // is the shape of a broken instrument rather than a broken app. The distribution is cheap to keep and it is the
    // thing a reader needs first, so it is kept per reason and printed before the verdict.
    val whyKinds = LinkedHashMap<String, Int>()
    fun noteKind(w: String) { val k = w.substringBefore(": ").replace(Regex("[0-9]+"), "#"); whyKinds[k] = (whyKinds[k] ?: 0) + 1 }
    var unsentArms = 0; var anchorMissed = 0; var pinnedDiffs = 0
    var pinP1 = 0; var pinP2 = 0; var pinP3 = 0; var pinP4 = 0; var pinP5 = 0
    var gapOld = 0.0; var gapNew = 0.0; var gapsCompared = 0; var newLonger = 0
    var appScenarios = 0; var appGapOld = 0.0; var appGapNew = 0.0; var appGaps = 0
    var startsLater = 0; var longerButSooner = 0
    var leakOld = 0; var leakNew = 0; var leakOldMs = 0.0; var leakNewMs = 0.0
    var glitch = 0; var glitchMs = 0.0; var hangOld = 0; var hangNew = 0; var cutLaterNew = 0; var cutLaterOld = 0
    var wrongOld = 0; var wrongNew = 0; var fixedWrong = 0; var afterFix = 0
    var startsOld = 0; var startsNew = 0
    var attrWrong = 0; var attrFirst: String? = null; val attrPathRuns = HashMap<String, Int>()
    // 1 when the two switch states did different amounts of work on the same scenarios (0157c). MEASURED ON EVERY RUN,
    // not behind a switch (2026-12-30): a check that only runs when an operator sets an environment variable is a check
    // that reads 0 in CI without ever having measured anything, and 0 is exactly what a reader takes for a pass. It runs
    // over a bounded sample - the first minOf(n, 20000) seeds, both states - and prints that sample size and its own
    // LIMIT line beside the figures, so the number cannot be read as covering the whole sweep.
    var routeWork = 0
    var postsOld = 0L; var postsNew = 0L
    var ratePushesOld = 0; var ratePushesNew = 0; var rateRepeatsOld = 0; var rateRepeatsNew = 0
    var pitchPushesOld = 0; var pitchPushesNew = 0; var pitchRepeatsOld = 0; var pitchRepeatsNew = 0
    var nativeChunksOld = 0; var nativeChunksNew = 0; var nativeScenarios = 0
    var queuedUsed = 0; var oldLeakHarm = 0; var stopWindow = 0; var stopWindowMs = 0.0; var maxLonger = 0.0; var idleN = 0; var idleOld = 0.0; var idleNew = 0.0
    // the windows of the speak path (2026-11-04), per kind 1..4
    val raceN = IntArray(5); val raceOldHeard = IntArray(5); val raceOldMs = DoubleArray(5); val raceNewHeard = IntArray(5)
    // WHAT heldNew COUNTS, BECAUSE ITS NAME HAS BEEN MISREAD ONCE (2026-12-26). It counts utterances that were
    // HELD BACK - queued behind an utterance that had not ended yet - not utterances that were never spoken. The
    // distinction is the whole diagnosis: a change that SPEAKS an utterance the reader had stopped does not lower
    // this figure, it raises it, because the next utterance now waits behind that sound. So a heldNew red says "the
    // reader's next sentence waited", which is the 2026-11-04 report in its own words ("pahla wala text bolna jari
    // rakhta hai fir dusra wala text bolata hi nahin hai jab tak pahla wala text band nahin ho jata"), and NOT
    // "our code silently dropped something". Both are bad; they are not the same fault and they are not fixed in
    // the same place.
    //
    // WHY heldOld IS NOT IN THE VERDICT LINE, though it is the number that says whether a heldNew red is a
    // regression or a baseline. harness-run.sh's known_state walks EVERY key on that line and demands a baseline
    // row with a direction, so a key without a row turns a green harness red. heldOld describes the REFERENCE arm,
    // the code being replaced: "up" would claim the old arm holding is bad for us and "down" would claim its
    // coverage may not fall, and both are false statements about a number whose subject is not our code. What a
    // reader needs is the comparison (old 0 against new 4064 is a regression; old 2000 against new 4064 is the
    // baseline being the story), which is why the pair is printed in the measurement block above and why a red run
    // should quote that line beside the verdict rather than adding a ninth figure here.
    var heldOld = 0; var heldOldMs = 0.0; var heldNew = 0; var heldNewMs = 0.0; var probeStarts = 0
    // WHERE A WORD WENT (2026-12-29, 0155): the four categories, and the population the hold removal trades against.
    var fate = Fate(); var fateOld = Fate(); var fateMoved = 0
    // THE 876, BROKEN DOWN (2026-12-30): fateMoved counts scenarios where any category differs, which is a population
    // and not a finding. Each category is counted on its own so a bad kind inside it cannot hide in the total - and so
    // that a baseline for the population can be set knowing what is in it.
    var fmDropped = 0; var fmCut = 0; var fmReordered = 0; var fmRefusedLost = 0; var fmHeld = 0
    var fmNeverAsked = 0; var fmStartedSilent = 0; var fmStoppedRest = 0; var fmAskedNotHeard = 0; var fmNoVoice = 0
    // THE 465'S DIRECTION (2026-12-30, main's question): fmDropped counts scenarios where the two arms' drop COUNTS
    // differ, which on its own reads as "465 extra drops" to anyone not holding the explanation. These two say which
    // way each one went, so the population can be read without the explanation.
    var fmDropsMoreNew = 0; var fmDropsFewerNew = 0
    // THE SET DIFFERENCE, SPLIT BY WHICH ARM WAS THE FAILING SIDE (2026-12-30, main's question): a chunk this tree
    // played and the old arm never did is either a chunk the scenario DECLARED that the old arm never reached - the old
    // arm's own gap, this tree being more correct - or a chunk the scenario never declared at all, which is this tree
    // starting something nobody asked for and would be a finding. One number cannot tell a recovery from a defect.
    var startsNewOnlyDeclared = 0; var startsNewOnlyUndeclared = 0
    // CHUNKS THE NEW ARM STARTS AND THE OLD NEVER DID (2026-12-30): a SET difference, which is what the row always said.
    // Subtracting totals (9701 - 9700) is not that number and never was: two arms can start the same count of different
    // chunks.
    var startsNewOnly = 0
    var silenceScenarios = 0; var silenceHeld = 0; var silenceDropped = 0
    var silenceHeldOld = 0; var silenceDroppedOld = 0
    // what the callback REFUSED and what rate the new arm asked for (2026-12-26): printed, not gated - see the
    // comment on refusedStarts in the fake.
    var refusedStartsOld = 0; var refusedStartsNew = 0
    val startRatesNew = sortedSetOf<Int>()
    // an utterance (after the first) ended while its own audio still played --
    // a callback of an older utterance set the flags every utterance shares
    var endedEarlyOld = 0; var endedEarlyNew = 0
    // kind 3/4 anchored to a chunk the new code queues ahead (an app's voice,
    // 2026-11-19): that chunk is handed to its engine sooner, so the interrupt
    // tied to that moment comes sooner too
    var raceSooner = 0; var raceSoonerCuts = 0; var afterSooner = 0; var cutWhilePlaying = 0
    var newNotes = 0
    var sinkScenarios = 0; var sinkChunks = 0; var sinkFrames = 0; var sinkRefused = 0; var sinkLost = 0; var sinkLostSample: Int? = null
    var race3Skipped = 0
    for (seed in 1..n) {
        val sc = Scenario(seed)
        // RACE KIND 3 CANNOT BE DRIVEN WITHOUT THE LOG (2026-12-27). Its interrupt is fired from the app's own
        // "speak 1:" line, which exists only when a sink is installed: with no sink the interrupt never comes, so
        // those scenarios measure something else in the two configurations and are left out of both rather than
        // compared. The count is printed, so a reader knows exactly what the comparison left out.
        if ((System.getenv("EV_NOSINK") == "1" || System.getenv("EV_SKIPRACE3") == "1") && sc.raceKind == 3) {
            race3Skipped++; discard("race kind 3 (declared: its interrupt is fired from a log line)"); continue
        }
        val o = runOne(Scenario(seed), false)
        EasyVoiceLogger.loggingOn = seed % 2 == 0
        val w = runOne(Scenario(seed), true)
        EasyVoiceLogger.loggingOn = true
        cases++
        if (w.sinkChunks > 0) sinkScenarios++
        ratePushesOld += o.ratePushes; ratePushesNew += w.ratePushes
        rateRepeatsOld += o.rateRepeats; rateRepeatsNew += w.rateRepeats
        pitchPushesOld += o.pitchPushes; pitchPushesNew += w.pitchPushes
        pitchRepeatsOld += o.pitchRepeats; pitchRepeatsNew += w.pitchRepeats
        nativeChunksOld += o.nativeChunks; nativeChunksNew += w.nativeChunks
        if (w.nativeChunks > 0 || o.nativeChunks > 0) nativeScenarios++
        // A REFUSAL IS NOT A FAULT (2026-12-29, 0150). The old line here failed the run on ANY refused chunk. The
        // platform's own answer says otherwise: writeToCallback stops at `cb.start(...) != SUCCESS`, which is the
        // client's callback having been aborted - the app then declines to write into it, logs "this utterance is not
        // spoken", and plays the chunk on Piper's own track. That is the app doing the right thing, and asserting on
        // the refusal made speakpipe red for it (208 chunks in 200000 scenarios on 2026-12-29). The guess is recorded
        // rather than deleted: sinkRefused > 0 is a guess that contradicted the platform's answer, and it must not be
        // reinstated by accident. What fails now is a chunk that refused AND never played - the sound was lost.
        for (t in w.refusedTexts) if (w.plays.none { it.text == t }) { sinkLost++; if (sinkLostSample == null) sinkLostSample = seed }
        sinkChunks += w.sinkChunks; sinkFrames += w.sinkFrames; sinkRefused += w.sinkRefused
        // WHERE A WORD WENT (2026-12-29, 0155). Each arm's OWN events, classified once per scenario and before any
        // comparison: a fate inside an arm is a fact about that arm. Both arms are classified so that a movement
        // between them can be attributed to a category rather than to "differ".
        //
        // WHAT THIS CANNOT DO, SAID HERE RATHER THAN MERGED: the arm-to-arm `differ` figure is a difference between
        // two arms, and no classification of one arm splits it. What is split is each arm's own fates; the last line
        // counts the scenarios where the two arms' categories differ, and these figures are a population, not a
        // decomposition of `differ`.
        run {
            fun heldMap(r: Run): Map<Int, Double> {
                val m = HashMap<Int, Double>()
                val everyLateStart = System.getenv("EV_NEG") == "heldwait"
                for (u in 1 until sc.utts.size) {
                    val st = r.startedAt[u] ?: continue
                    val sc2 = r.scheduledAt[u] ?: continue
                    if (st - sc2 <= 1e-6) continue
                    if (!everyLateStart && !r.interruptAt.any { (v, at) -> v != u && at >= sc2 - 1e-6 && at <= st + 1e-6 }) continue
                    m[u] = st - sc2
                }
                return m
            }
            val expected = sc.utts.map { u -> u.chunks.map { it.text } }
            fun askedSet(r: Run) = r.attempts.map { it.first.toString() + "|" + it.second }.toSet()
            // the refused side, per utterance and text: the record the sink did not have before this patch.
            fun refusedSet(r: Run) = r.sinkRefusedRecs.map { it.first.toString() + "|" + it.second }.toSet()
            // the language of every chunk the scenario declares, and the (utterance, language) pairs an engine was
            // actually asked for: the scenario's own test for "was there anything to say it with here".
            val langOf = HashMap<String, String>()
            for (u in sc.utts.indices) for (c in sc.utts[u].chunks) langOf[u.toString() + "|" + c.text] = c.lang
            fun askedLangs(r: Run) = r.attempts.map { it.first.toString() + "|" + it.third }.toSet()
            val fo = classify(expected, o.plays.map { Pair(it.utt, it.text) }, refusedSet(o), askedSet(o),
                langOf, askedLangs(o), heldMap(o), o.startedAt.keys, o.interruptAt.keys)
            val fw = classify(expected, w.plays.map { Pair(it.utt, it.text) }, refusedSet(w), askedSet(w),
                langOf, askedLangs(w), heldMap(w), w.startedAt.keys, w.interruptAt.keys)
            fateOld.add(fo); fate.add(fw)
            if (fo.dropped != fw.dropped) fmDropped++
            if (fo.newlyCut != fw.newlyCut) fmCut++
            if (fo.reordered != fw.reordered) fmReordered++
            if (fo.refusedLost != fw.refusedLost) fmRefusedLost++
            if (fo.heldCases != fw.heldCases) fmHeld++
            if (fo.neverAsked != fw.neverAsked) fmNeverAsked++
            if (fo.startedSilent != fw.startedSilent) fmStartedSilent++
            if (fo.stoppedRest != fw.stoppedRest) fmStoppedRest++
            if (fo.askedNotHeard != fw.askedNotHeard) fmAskedNotHeard++
            if (fo.declaredNoVoice != fw.declaredNoVoice) fmNoVoice++
            if (fw.dropped > fo.dropped) fmDropsMoreNew++
            if (fw.dropped < fo.dropped) fmDropsFewerNew++
            run {
                val declared = HashSet<String>()
                for (i in expected.indices) for (txt in expected[i]) declared.add(i.toString() + "|" + txt)
                val oKeys = o.plays.map { it.utt.toString() + "|" + it.text }.toSet()
                for (k in w.plays.map { it.utt.toString() + "|" + it.text }.toSet()) if (k !in oKeys) {
                    startsNewOnly++
                    if (k in declared) startsNewOnlyDeclared++ else startsNewOnlyUndeclared++
                }
            }
            if (fo.dropped != fw.dropped || fo.newlyCut != fw.newlyCut || fo.reordered != fw.reordered ||
                fo.refusedLost != fw.refusedLost || fo.heldCases != fw.heldCases ||
                fo.neverAsked != fw.neverAsked || fo.startedSilent != fw.startedSilent ||
                fo.stoppedRest != fw.stoppedRest || fo.askedNotHeard != fw.askedNotHeard ||
                fo.declaredNoVoice != fw.declaredNoVoice) fateMoved++
            // THE POPULATION THE HOLD WAS PROTECTING, BOTH ARMS (2026-12-29, 0155). A count of what the new arm did
            // there without the old arm's count beside it says nothing about what the removal cost.
            if (w.stopOnSilence) {
                silenceScenarios++
                if (fw.heldCases > 0) silenceHeld++
                if (fw.dropped > 0) silenceDropped++
                if (fo.heldCases > 0) silenceHeldOld++
                if (fo.dropped > 0) silenceDroppedOld++
            }
        }
        if (o.anchorNeverReached || w.anchorNeverReached) anchorMissed++
        if (sc.appSetup != null) appScenarios++
        startsOld += o.callbacks.values.sumOf { it.starts }; startsNew += w.callbacks.values.sumOf { it.starts }
        attrWrong += w.attrWrong
        if (attrFirst == null && w.attrFirst != null) attrFirst = "seed " + seed + ": " + w.attrFirst
        for ((k, v) in w.attrPaths) attrPathRuns[k] = (attrPathRuns[k] ?: 0) + v
        refusedStartsOld += o.callbacks.values.sumOf { it.refusedStarts }
        refusedStartsNew += w.callbacks.values.sumOf { it.refusedStarts }
        for (c in w.callbacks.values) if (c.lastStartRate != 0) startRatesNew.add(c.lastStartRate)
        // a late stop of utterance 0 (kind 2) leaves utterance 1 fresh: the new
        // code asks its callback with start(), which starts it -- allowed there only
        if (sc.raceKind == 2) { val s = w.callbacks[1]?.starts ?: 0; probeStarts += s; startsNew -= s }
        postsOld += o.speakPosts; postsNew += w.speakPosts
        if (o.failure != null || w.failure != null) { differ++; discard("runaway"); if (differ <= 10) println("seed $seed runaway old=${o.failure} new=${w.failure}"); continue }
        // EVERY UTTERANCE THIS SCENARIO MEANS TO SEND MUST BE SENT, IN BOTH ARMS (owner via main, 2026-12-24).
        // The difference this catches is "we never asked", and it must never again pass as a result.
        var why: String? = null
        if (o.startedAt.size != w.startedAt.size) {
            differ++
            if (differ <= 12) println("DIFF seed $seed (mode ${sc.mode} fallback ${sc.fallback}): utterances sent differ" +
                " -- old sent ${o.startedAt.size}, new sent ${w.startedAt.size} (anchor never reached: old ${o.anchorNeverReached}," +
                " new ${w.anchorNeverReached})")
            unsentArms++
            continue
        }
        if ((sc.raceKind >= 3 || sc.interrupt != null) && w.startedAt.size < sc.utts.size) {
            differ++
            if (differ <= 12) println("DIFF seed $seed (mode ${sc.mode} fallback ${sc.fallback}): an utterance was never sent" +
                " -- the scenario declares ${sc.utts.size}, the new arm sent ${w.startedAt.size} (anchor never reached: ${w.anchorNeverReached})")
            unsentArms++
            continue
        }
        // The old code could let an interrupted chunk play on (the stop it
        // queued was skipped); its later onDone / onError then still reached its
        // own listener and could end the NEXT utterance early. Where that
        // happened the later utterances differ because the old code was wrong:
        // counted, not compared.
        val oldLeakedHere = (sc.interrupt != null && o.interruptAt.containsKey(0) &&
            (leakOf(o, sc) > 0 || o.plays.any { it.utt == 0 && !it.cut && it.end > o.interruptAt[0]!! + 1e-6 && it.start < o.interruptAt[0]!! })) ||
            // The same for an interrupt in a window of the speak path (2026-11-04):
            // where the old code went on speaking utterance 0 after it, that
            // audio's late callbacks (an error that ends "the" utterance, a Backup
            // TTS hand-over that re-points a language) reach the next utterance.
            (sc.raceKind != 0 && sc.raceKind != 2 && o.lateUtt0 > 0)
        // A chunk heard in a language it does not need is a wrong voice: the
        // engine spoke it with whatever its client had loaded last. Counted for
        // both versions; an utterance the old code got wrong and the new one
        // gets right is a fix, not a difference -- and a new wrong voice fails.
        val wantLang = HashMap<String, String>()
        // a chunk of a language the app in front has its own voice for wants THAT
        // voice: "app/<language>/" and any variant (its own, or "*Default" on the
        // engine its Invert TTS moved it to)
        val appLangs = sc.appSetup?.langs?.map { it.iso3 }?.toSet() ?: emptySet()
        for (c in sc.utts.flatMap { it.chunks }) if (c.lang != "xxx") wantLang[c.text] = if (c.lang in appLangs) "app/" + c.lang + "/" else c.lang
        fun langOk(want: String, got: String) = if (want.startsWith("app/")) got.startsWith(want) else got == want
        // (cut or failed ones too: an attempt in the wrong language is the fault
        // whatever happened to it afterwards)
        // Counted at speak(), so one an engine refused at once counts too.
        fun wrongIn(run: Run, u: Int) = run.attempts.count { it.first == u && wantLang[it.second] != null && !langOk(wantLang[it.second]!!, it.third) }
        val differentUtts = HashSet<Int>()
        // kind 3/4 tied to a chunk the new code handed to its engine sooner
        val soonerRace = (sc.raceKind == 3 || sc.raceKind == 4) && w.interruptAt[0] != null &&
            (o.interruptAt[0] == null || w.interruptAt[0]!! < o.interruptAt[0]!! - 1e-6)
        var firstFixed = -1
        // An utterance held in AOSP's queue behind one the reader had stopped:
        // its start after the moment it was asked for. The new code must hold none.
        // BEHIND A STOPPED ONE MEANS A STOP LANDED IN THE WAIT (2026-12-31). This counted every late start, so the
        // figure named a quantity its row does not describe: the row says "held-utterance cases where the new arm holds
        // something the old did not", the comment here says "behind one the reader had stopped", and the code tested
        // neither. It now asks the question the row asks - some other utterance was stopped between the moment this one
        // was due and the moment it started - and EV_NEG=heldwait puts the old counting back, so the narrowed predicate
        // can be shown to fail rather than assumed to.
        val everyLateStart = System.getenv("EV_NEG") == "heldwait"
        for (u in 1 until sc.utts.size) {
            fun held(run: Run): Double {
                val st = run.startedAt[u] ?: return 0.0
                val due = run.scheduledAt[u] ?: return 0.0
                val d = st - due
                if (d <= 1e-6) return 0.0
                if (everyLateStart) return d
                val behindAStop = run.interruptAt.any { (v, at) -> v != u && at >= due - 1e-6 && at <= st + 1e-6 }
                return if (behindAStop) d else 0.0
            }
            val ho = held(o); val hn = held(w)
            if (ho > 1e-6) { heldOld++; heldOldMs += ho }
            if (hn > 1e-6) { heldNew++; heldNewMs += hn; if (why == null) why = "new: utterance $u held %.0f ms behind a stopped one".format(hn) }
        }
        for (u in 1 until sc.utts.size) {
            fun early(run: Run): Boolean {
                val e = run.uttEnd[u] ?: return false
                if (run.interruptAt.containsKey(u)) return false
                return run.plays.any { it.utt == u && !it.cut && !it.errored && it.end > e + 2.0 }
            }
            if (early(o)) endedEarlyOld++
            if (early(w)) { endedEarlyNew++; if (why == null) why = "new: utterance $u ended while its audio still played" }
        }
        if (sc.raceKind > 0) {
            val k = sc.raceKind; raceN[k]++
            val t = o.interruptAt[0]
            if (t != null) {
                val lim = t + sc.dStop + 3.0
                val ho = o.plays.filter { it.utt == 0 && it.end > lim }.sumOf { it.end - maxOf(it.start, lim) }
                if (ho > 0) { raceOldHeard[k]++; raceOldMs[k] += ho }
            }
            val tn = w.interruptAt[0]
            if (sc.raceKind != 2 && tn != null && w.plays.any { it.utt == 0 && it.end > tn + sc.dStop + 3.0 }) {
                raceNewHeard[k]++
                if (why == null) why = "new: kind $k, utterance 0 heard after its interrupt"
            }
        }
        for (u in sc.utts.indices) {
            // kind 1: utterance 0 was stopped before it began -- the old code
            // spoke it all (counted above); the new code must speak none of it
            if (sc.raceKind == 1 && u == 0) {
                if (w.plays.any { it.utt == 0 } && why == null) why = "new: utterance stopped before it began was heard"
                continue
            }
            if ((sc.raceKind == 3 || sc.raceKind == 4) && u == 0 && o.lateUtt0 > 0 && summary(o, 0) != summary(w, 0)) { oldLeakHarm++; continue }
            // Kind 3/4 is tied to the moment its chunk is handed to the engine.
            // Queued ahead, that moment comes sooner (an app's voice since
            // 2026-11-19), and so does the interrupt: utterance 0 then hears
            // less, but only what the old code heard first, in that order.
            // (Or it came only in the new run: the old one never handed that
            // chunk to an engine -- an error ended utterance 0 first.)
            if (soonerRace && u == 0) {
                differentUtts.add(0)
                val fo = fullOf(o, 0); val fn = fullOf(w, 0)
                if (fn.size <= fo.size && fo.subList(0, fn.size) == fn) { raceSooner++; continue }
                if (why == null) why = "new: kind ${sc.raceKind} came sooner and utterance 0 heard what the old code did not\n   old $fo\n   new $fn"
                continue
            }
            val so = summary(o, u); val sn = summary(w, u)
            val wo = wrongIn(o, u); val wn = wrongIn(w, u)
            wrongOld += wo; wrongNew += wn
            if (wn > 0 && why == null) why = "new: a chunk heard in the wrong language in utterance $u"
            // After a sooner interrupt the two runs no longer share a history (a
            // chunk's error that the old run met never came in the new one, so
            // its Invert TTS did not move a language): a later utterance is held
            // to the rules that do not depend on it -- no hang, no wrong voice,
            // nothing heard after an interrupt, nothing held -- not to equality.
            if (soonerRace && u > 0) {
                if (!w.uttEnd.containsKey(u) && w.callbacks.containsKey(u)) hangNew++
                if (so != sn) { afterSooner++; differentUtts.add(u) }
                continue
            }
            if (so != sn) differentUtts.add(u)
            if (wo > 0 && wn == 0 && firstFixed < 0) firstFixed = u
            if (so != sn && wo > 0 && wn == 0) { fixedWrong++; continue }
            // Once an utterance went differently because the old code spoke a
            // chunk in the wrong language, what follows it in that scenario (the
            // interrupt anchored to a chunk the new code never plays wrongly, a
            // death anchored likewise, the next utterance) follows from the fix.
            if (so != sn && firstFixed in 0 until u) { afterFix++; continue }
            if (!o.uttEnd.containsKey(u) && o.callbacks.containsKey(u)) hangOld++
            if (!w.uttEnd.containsKey(u) && w.callbacks.containsKey(u)) hangNew++
            if (so != sn) {
                if (u > 0 && oldLeakedHere) { oldLeakHarm++; continue }
                val ex = explainDiff(o, w, u)
                if (ex != null) {
                    pinnedDiffs++; differentUtts.add(u)
                    when (ex) { "P1" -> pinP1++; "P2" -> pinP2++; "P3" -> pinP3++; "P4" -> pinP4++; "P5" -> pinP5++ }
                    continue
                }
                if (why == null) why = "utterance $u (not the release: a chunk lost, reordered, or newly cut)\n   old $so\n   new $sn"
            }
        }
        // the chunk the interrupt cut
        val ci = sc.interrupt
        if (ci != null && why == null && o.interruptAt.containsKey(0) && w.interruptAt.containsKey(0)) {
            val co = o.plays.filter { it.utt == 0 && it.cut && it.text == ci.first && it.end >= (o.interruptAt[0] ?: 0.0) }.size
            val cn = w.plays.filter { it.utt == 0 && it.cut && it.text == ci.first && it.end >= (w.interruptAt[0] ?: 0.0) }.size
            // where the old code let the interrupted chunk play on (counted as a
            // leak below), the new one cutting it is the fix, not a difference
            val oldLeaked = o.plays.any { it.utt == 0 && it.text == ci.first && !it.cut && (o.interruptAt[0] ?: Double.MAX_VALUE) < it.end }
            if (co != cn && !(oldLeaked && cn == 1) && firstFixed < 0) why = "interrupt cut differs: old $co new $cn"
        }
        chunksHeard += w.plays.count { !it.cut && !it.errored }
        // silence between the chunks of one utterance, heard to the end in both
        for (u in sc.utts.indices) {
            fun gaps(run: Run): List<Double> {
                val p = run.plays.filter { it.utt == u && !it.cut && !it.errored }.sortedBy { it.start }
                return (1 until p.size).map { p[it].start - p[it - 1].end }
            }
            val go = gaps(o); val gn = gaps(w)
            if (u > 0 && oldLeakedHere) continue
            if (u in differentUtts) continue
            // when each chunk began, counted from its utterance's start
            fun starts(run: Run): List<Double> {
                val t0 = run.startedAt[u] ?: 0.0
                return run.plays.filter { it.utt == u && !it.cut && !it.errored }.sortedBy { it.start }.map { it.start - t0 }
            }
            val so = starts(o); val sn = starts(w)
            if (so.size == sn.size) for (k in so.indices) if (sn[k] > so[k] + 1.0) {
                startsLater++
                if (System.getenv("EV_SHOW") == "later") println("later seed $seed utt $u chunk $k old %.1f new %.1f".format(so[k], sn[k]))
            }
            if (go.size == gn.size) for (k in go.indices) {
                gapsCompared++; gapOld += go[k]; gapNew += gn[k]
                if (sc.appSetup != null) { appGaps++; appGapOld += go[k]; appGapNew += gn[k] }
                if (sc.mainHop < 1.0) { idleN++; idleOld += go[k]; idleNew += gn[k] }
                if (gn[k] > go[k] + 1e-6) maxLonger = maxOf(maxLonger, gn[k] - go[k])
                if (gn[k] > go[k] + 1.0) {
                    // A silence can only grow when the chunk BEFORE it ended
                    // sooner -- the app's voice queued ahead since 2026-11-19
                    // plays a chunk up to an engine's whole start-up time earlier,
                    // and the one after it waits for its own synthesis, which
                    // could not start before the one in front was promoted. That
                    // chunk is heard no later than before (startsLater is the
                    // rule); a silence that grows with the chunk after it heard
                    // later is a delay.
                    if (sn.size == so.size && sn[k + 1] <= so[k + 1] + 1e-6) longerButSooner++
                    else { newLonger++; if (System.getenv("EV_SHOW") == "longer") println("longer seed $seed utt $u gap $k old %.1f new %.1f".format(go[k], gn[k])) }
                }
                if (gn[k] < go[k] - 1e-6) queuedUsed++
            }
        }
        // audio of utterance 1 still playing after the interrupt and its stop
        val lo = leakOf(o, sc); val ln = leakOf(w, sc)
        if (lo > 0) { leakOld++; leakOldMs += lo }
        if (ln > 0) { leakNew++; leakNewMs += ln; if (why == null) why = "new: interrupted audio still playing ${ln} ms" }
        // Every cut the new code makes that the old one did not must be the
        // chunk queued ahead, started the moment the chunk in front of it
        // failed and stopped as soon as that error arrived. Anything else is a
        // stop cutting audio it should not have: a difference.
        // A chunk queued ahead that started as (or just after) the chunk in front
        // failed, and was stopped by that error's handling within a binder hop --
        // the cost the queue-ahead has had since 2026-10-01. Set apart in both
        // runs before cuts are matched, so such a cut can never stand in for (and
        // use up) the old run's cut of the same chunk at another moment (an app's
        // chunk queued ahead, 2026-11-19, then killed by its engine's death).
        fun glitchOf(run: Run, p: Play) = run.plays.any { it.errored && it.engine == p.engine && p.start >= it.end - 1e-6 && p.start <= it.end + 2.0 }
        fun cuts(run: Run) = run.plays.filter { it.cut && !glitchOf(run, it) }.groupingBy { "${it.utt}|${it.engine}|${it.text}" }.eachCount()
        val co0 = cuts(o); val cn0 = cuts(w)
        val seen = HashMap<String, Int>()
        for (p in w.plays.filter { it.cut }.sortedBy { it.start }) {
            if (glitchOf(w, p)) { glitch++; glitchMs += p.end - p.start; continue }
            val k = "${p.utt}|${p.engine}|${p.text}"
            val n = (seen[k] ?: 0) + 1; seen[k] = n
            if (n <= (co0[k] ?: 0)) continue
            if (ci != null && p.utt == 0 && p.text == ci.first && w.interruptAt.containsKey(0) && p.end >= w.interruptAt[0]!!) continue
            // the chunk utterance 0 was playing when its (sooner) kind-3/4
            // interrupt came: that interrupt's own cut
            if (soonerRace && p.utt == 0 && p.end >= w.interruptAt[0]!! - 1e-6) { raceSoonerCuts++; continue }
            // a chunk queued ahead (an app's voice since 2026-11-19) that had
            // STARTED when the interrupt came -- in the old run it was still on
            // its way to the engine, not yet heard -- and that the interrupt's
            // stop cut at once: the stop doing its job on what was playing
            val iw = w.interruptAt[0]
            if (p.utt == 0 && iw != null && p.start < iw && p.end >= iw - 1e-6 && p.end <= iw + sc.dStop + 3.0 &&
                o.plays.none { it.utt == 0 && it.text == p.text && it.start < iw }) { cutWhilePlaying++; continue }
            // started as (or just after) the chunk in front failed, and stopped by
            // that error's handling within a binder hop
            val afterFailure = w.plays.any { it.errored && it.engine == p.engine && p.start >= it.end - 1e-6 && p.start <= it.end + 2.0 }
            // or started in the moment between an interrupt and its stop landing
            // -- the window in which the old code went on playing the chunk in front
            val inStopWindow = p.utt == 0 && w.interruptAt.containsKey(0) && p.end <= w.interruptAt[0]!! + sc.dStop + 3.0 && p.start >= w.interruptAt[0]!!
            if (afterFailure) { glitch++; glitchMs += p.end - p.start }   // set apart above; kept for the order of the rest
            else if (inStopWindow) { stopWindow++; stopWindowMs += p.end - p.start }
            else if (p.utt > 0 && oldLeakedHere) oldLeakHarm++
            else if (firstFixed in 0..p.utt) afterFix++
            else { cutLaterNew++; if (why == null) why = "new cut ${p.text} on ${p.engine} at %.1f".format(p.end) }
        }
        for ((k, v) in co0) if (v > (cn0[k] ?: 0)) cutLaterOld += v - (cn0[k] ?: 0)
        // A NOTE IS A DIFFERENCE ONLY ON A TREE THAT DOES NOT LOG (2026-12-27, replacing the block that stood above
        // the comparison and returned before it). It read "THE NEW ARM MUST WRITE NO NOTES, AND THAT IS WHAT THE
        // LOGGING REMOVAL MEANS (2026-12-24)" and on that tree it was true. 431b05ed brought the log back the next
        // morning and nothing here noticed: for two days the new arm's own log lines were counted as differences AND
        // the scenarios carrying them were SKIPPED - `continue` - before a single boundary of theirs was compared.
        // speakpipe's "138,943 boundaries with a sink against 183,878 without" is that skip, not a measurement.
        //
        // THE LESSON IS THE SHAPE OF THE ASSERTION, NOT ITS NUMBER. It was written against a STATE OF THE TREE
        // instead of against a property, so the commit that undid that state did not touch it: an assertion whose
        // truth depends on another commit expires silently, and its failure mode is a plausible sentence - "the app
        // wrote a note" reads like a finding about the app, in a run that was already red for other reasons and
        // therefore skimmed. It is tied to the tree now: APP_LOGS is written by gen.py from the file this harness
        // lifts, and the SELFCHECK in main() proves the flag against a real note before the sweep.
        //
        // AND IT IS CHECKED AFTER THE COMPARISON, never instead of it: a difference joins the one this scenario may
        // already have, so no measurement can ride on it again. This replaces 8af9643b's label for the same reason
        // that commit gives - a sentence about a state the tree is not in - by making the sentence follow the tree
        // instead of restating it.
        if (seed % 2 == 0 && w.notes.isNotEmpty()) {
            if (APP_LOGS) newNotes += w.notes.size
            else if (why == null) why = "the app wrote a note and this tree has no logger: " + w.notes.take(3)
        }
        if (why != null) {
            differ++
            noteKind(why)
            if (differ <= 12) println("DIFF seed $seed (mode ${sc.mode} fallback ${sc.fallback}): $why")
            if (System.getenv("EV_WHY") != null) println("WHY seed=$seed mode=${sc.mode} fb=${sc.fallback} why=$why")
            if (System.getenv("EV_SO") != null && differ <= 4) {
                for (u in 0 until sc.utts.size) {
                    val a = summary(o, u); val b = summary(w, u)
                    if (a != b) println("SO seed=$seed u=$u\n   old $a\n   new $b")
                }
            }
            // THE TRACE OF ONE SEED, ON DEMAND (2026-12-24): which engine each chunk went to, which voice, when it
            // started and how it ended, for both arms. Written to read a difference instead of counting it.
            // CLASSIFY EVERY DIFFERENCE BY SHAPE (2026-12-24): what was spoken, in what order, on which engine and
            // voice; which audio was cut or lost; how far the clock moved. Counts, not opinions.
            run {
                val a = o.plays; val b = w.plays
                var identitySame = a.size == b.size
                var cutTtoF = 0; var cutFtoT = 0; var maxStartD = 0.0; var maxEndD = 0.0
                for (i in 0 until minOf(a.size, b.size)) {
                    val x = a[i]; val y = b[i]
                    if (x.key() != y.key() || x.utt != y.utt || x.gen != y.gen) identitySame = false
                    if (x.cut && !y.cut) cutTtoF++
                    if (!x.cut && y.cut) cutFtoT++
                    maxStartD = maxOf(maxStartD, Math.abs(y.start - x.start))
                    maxEndD = maxOf(maxEndD, Math.abs(y.end - x.end))
                }
                val lost = if (b.size < a.size) a.size - b.size else 0
                val gained = if (a.size > b.size) 0 else b.size - a.size
                println("CLS seed=$seed mode=${sc.mode} fb=${sc.fallback} oldN=${a.size} newN=${b.size} identitySame=$identitySame cutTtoF=$cutTtoF cutFtoT=$cutFtoT lost=$lost gained=$gained maxStartD=${"%.0f".format(maxStartD)} maxEndD=${"%.0f".format(maxEndD)}")
            }
            if (System.getenv("EV_TRACE")?.split(",")?.mapNotNull { it.trim().toIntOrNull() }?.contains(seed) == true) {
                for ((label, run) in listOf("old" to o, "new" to w)) {
                    println("TRACE $label seed $seed: plays=" + run.plays.size + " notes=" + run.notes.size)
                    for (pl in run.plays) println("TRACE $label utt=${pl.utt} gen=${pl.gen} engine=${pl.engine} lang=${pl.lang} start=${"%.1f".format(pl.start)} end=${"%.1f".format(pl.end)} cut=${pl.cut} err=${pl.errored} text=${pl.text.take(24)}")
                    for (n in run.notes) println("TRACE $label note: $n")
                }
            }
        }
    }
    println("$cases scenarios (old vs new, AOSP-shaped engines): $differ differ")
    if (race3Skipped > 0) println("  race kind 3 skipped (its interrupt is fired from a log line, so a run without a sink cannot drive it; EV_SKIPRACE3=1 asks the sink run for the same set): $race3Skipped scenarios")
    // THE LABEL NAMES THE TREE IT IS TRUE ON, AND THE TREE ANSWERS (2026-12-27, replacing 8af9643b's hand-written
    // label). 8af9643b fixed the sentence - "0 once the logging removal has landed, non-zero before it" - which was
    // right, but the answer was still typed by a person: the number beside it is not checked against anything, and
    // the next tree that gains or loses its logger moves the true answer without moving the label. APP_LOGS is read
    // from the file this harness lifts, the SELFCHECK above proves it against a real note on every run, and the note
    // rule below the sweep uses the same flag - so there is one mechanism for the condition rather than two that can
    // drift apart, which is the failure 8af9643b was written to end.
    println("  notes written by the new arm (this tree logs = $APP_LOGS; 0 once the logging removal has landed, non-zero before it): $newNotes")
    println("  of the differences, explained by name: $pinnedDiffs (P1 cut chunk now played $pinP1, P2 chunk the old arm never reached $pinP2, P3 engine switch after the old arm's own chunk failed $pinP3, P4 the utterance now ends by the error hand-over and completes its callback $pinP4, P5 the chunk now goes to the engine the user configured instead of the substitute the old race picked $pinP5); utterances never sent (old vs new): $unsentArms; scenarios whose interrupt anchor was never reached: $anchorMissed")
    println("  chunks heard to the end: $chunksHeard; hangs old $hangOld new $hangNew")
    println("  chunks handed to an engine in a language they do not need: old $wrongOld, new $wrongNew; utterances old got wrong and new gets right: $fixedWrong (what followed from them in the same scenario: $afterFix)")
    println("  silence between chunks: old %.0f ms, new %.0f ms over %d boundaries (%d shorter, %d longer by over 1 ms; the most any was longer: %.1f ms)".format(gapOld, gapNew, gapsCompared, queuedUsed, newLonger, maxLonger))
    println("    of them with the main thread idle (no settings screen busy): old %.0f ms, new %.0f ms over %d boundaries".format(idleOld, idleNew, idleN))
    println("    of them with an app in front (%d scenarios): old %.0f ms, new %.0f ms over %d boundaries".format(appScenarios, appGapOld, appGapNew, appGaps))
    println("    a silence longer by over 1 ms only because the chunk before it was heard sooner (the chunk after it no later): $longerButSooner")
    println("  chunks heard later than before, from their utterance's start, by over 1 ms: $startsLater")
    println("  interrupted audio still playing after its stop: old %d cases %.0f ms, new %d cases %.0f ms".format(leakOld, leakOldMs, leakNew, leakNewMs))
    println("  next utterance changed by that old leak (e.g. ended early by its late error): $oldLeakHarm")
    println("  cuts only one version made: old $cutLaterOld, new (not a failed chunk's queued one) $cutLaterNew")
    println("  queued chunk heard after the chunk in front failed: %d cases, %.0f ms".format(glitch, glitchMs))
    println("  callbacks started (each one an AudioTrack in our process): old $startsOld, new $startsNew")
    println("  speak-thread wake-ups (posts): old $postsOld, new $postsNew")
    // RATE AND PITCH, MEASURED WHERE THEY ARE PUSHED (2027-01-02). Printed figures, not verdict keys: a verdict key
    // needs a baseline row with a direction, and this one's direction is the open question below. Read it with the
    // scenario count, always. `repeat` is a push of a number the same client already had - the call the cache removes.
    // If `chunks` reads 0 the whole row measures nothing, which is why nativePushCases() gates reachability separately.
    // THE DENOMINATOR IS PART OF THE FIGURE (2027-01-02). The two arms hand different numbers of chunks to an installed
    // engine - the new arm reaches chunks the old never did, which is what `startsNew` above counts - so a raw push
    // count is not comparable across them: at 500 scenarios the new arm made MORE pushes than the old (1213 against
    // 1141) while pushing a repeat less often per chunk. Pushes per 100 chunks is the figure that survives that, and
    // the deterministic case below is the one that compares two arms on the same three chunks.
    val rateRepeatOld100 = if (nativeChunksOld > 0) rateRepeatsOld * 100.0 / nativeChunksOld else 0.0
    val rateRepeatNew100 = if (nativeChunksNew > 0) rateRepeatsNew * 100.0 / nativeChunksNew else 0.0
    val pitchRepeatOld100 = if (nativeChunksOld > 0) pitchRepeatsOld * 100.0 / nativeChunksOld else 0.0
    val pitchRepeatNew100 = if (nativeChunksNew > 0) pitchRepeatsNew * 100.0 / nativeChunksNew else 0.0
    println("  chunks handed to an installed engine's client: old $nativeChunksOld, new $nativeChunksNew, in $nativeScenarios scenarios of $cases")
    println("    rate pushed: old $ratePushesOld, new $ratePushesNew; of those a number that client already had: old $rateRepeatsOld (%.1f per 100 chunks), new $rateRepeatsNew (%.1f per 100 chunks)".format(rateRepeatOld100, rateRepeatNew100))
    println("    pitch pushed: old $pitchPushesOld, new $pitchPushesNew; of those a number that client already had: old $pitchRepeatsOld (%.1f per 100 chunks), new $pitchRepeatsNew (%.1f per 100 chunks)".format(pitchRepeatOld100, pitchRepeatNew100))
    println("  queued chunk started between an interrupt and its stop: %d cases, %.0f ms".format(stopWindow, stopWindowMs))
    val kinds = arrayOf("", "in AOSP's window before the utterance began", "a late stop just after the utterance before ended",
        "between a chunk's last check and its commit", "after the commit, the stop thread first")
    for (k in 1..4) println("  interrupt %s: %d scenarios; utterance heard after it: old %d (%.0f ms), new %d".format(kinds[k], raceN[k], raceOldHeard[k], raceOldMs[k], raceNewHeard[k]))
    println("  next utterance held behind a stopped one: old %d cases %.0f ms, new %d cases %.0f ms".format(heldOld, heldOldMs, heldNew, heldNewMs))
    // WHERE A WORD WENT (2026-12-29, 0155). Printed figures, not verdict keys: a verdict key needs a baseline row with
    // a direction, and nobody has agreed one for these. The gate this patch does carry is the five engineered breaks
    // above, which land in selfcheck (exact 0). Quoted with the scenario count, always: the count is part of the figure.
    println("  where a word went, new arm: dropped %d, newly cut %d, reordered %d, refused and lost %d".format(
        fate.dropped, fate.newlyCut, fate.reordered, fate.refusedLost))
    println("  chunks of an utterance the app never began, or began and asked for nothing (nothing asked for, so nothing lost): new %d + %d, old %d + %d".format(
        fate.neverAsked, fate.startedSilent, fateOld.neverAsked, fateOld.startedSilent))
    println("  chunks of an utterance the user stopped (asked for silence, not lost): new %d, old %d".format(
        fate.stoppedRest, fateOld.stoppedRest))
    println("  chunks handed to an engine and not heard (the engine's outcome, not a lost word): new %d, old %d".format(
        fate.askedNotHeard, fateOld.askedNotHeard))
    println("  chunks in a language this scenario had no voice for (nothing to say it with, not a lost word): new %d, old %d".format(
        fate.declaredNoVoice, fateOld.declaredNoVoice))
    println("  where a word went, old arm: dropped %d, newly cut %d, reordered %d, refused and lost %d".format(
        fateOld.dropped, fateOld.newlyCut, fateOld.reordered, fateOld.refusedLost))
    println("  a held utterance, new arm: %d case(s), worst %.0f ms, mean %.0f ms".format(fate.heldCases, fate.heldWorstMs, fate.meanMs()))
    println("  a stop that landed on silence: %d scenario(s); of those, new arm: %d ended held, %d with a dropped word; old arm: %d ended held, %d with a dropped word".format(
        silenceScenarios, silenceHeld, silenceDropped, silenceHeldOld, silenceDroppedOld))
    println("  scenarios where the two arms' categories differ (a population, not a split of differ): %d".format(fateMoved))
    println("    of them, by category (a scenario can be in more than one): dropped %d, newly cut %d, reordered %d, refused and lost %d, held %d, never asked %d, began but asked for nothing %d, stopped %d, asked and not heard %d, no voice for its language %d".format(
        fmDropped, fmCut, fmReordered, fmRefusedLost, fmHeld, fmNeverAsked, fmStartedSilent, fmStoppedRest, fmAskedNotHeard, fmNoVoice))
    println("  chunks the new arm started and the old never did (set difference, not 9701-9700): %d (raw callback starts: old %d, new %d)".format(startsNewOnly, startsOld, startsNew))
    println("    of those, by which arm was the failing side: the scenario declared the chunk and the old arm never reached it %d (the old arm's own gap), the scenario never declared it at all %d (a finding if it is not zero)".format(startsNewOnlyDeclared, startsNewOnlyUndeclared))
    println("  drop counts that differ, by direction: this tree drops more words than the old arm in %d scenario(s), fewer in %d".format(fmDropsMoreNew, fmDropsFewerNew))
    if (System.getenv("EV_SHOW") == "classify") for (x in fate.samples) println("  classify sample: " + x)
    println("  callbacks started by the stop check after a late stop (allowed): $probeStarts")
    println("  starts the platform refused (a stopped callback asked at the first piece): old $refusedStartsOld, new $refusedStartsNew")
    println("  rates the new arm asked start() at: " + (if (startRatesNew.isEmpty()) "(none)" else startRatesNew.joinToString(", ")))
    println("  an utterance ended while its own audio still played (a late callback of the one before): old $endedEarlyOld, new $endedEarlyNew")
    println("  interrupt tied to a chunk the new code queued ahead, so it came sooner (utterance 0 heard a prefix of the old): $raceSooner, the chunk it cut: $raceSoonerCuts, later utterances that went otherwise after it: $afterSooner")
    println("  a chunk queued ahead already playing when the interrupt came (the old run had not started it), cut by its stop: $cutWhilePlaying")
    // A VERDICT, ON ONE LINE, LAST (2026-12-24). This harness printed its measurements and then exited non-zero,
    // so a red run's last line was a measurement and tools/ci/harness-run.sh had nothing to quote: "no HARNESS
    // VERDICT line, so its own reason is not recorded". The numbers above are the evidence; this is the verdict.
    // THE DISCARD BUDGET, AND THE DISTRIBUTION OF REASONS, BEFORE THE VERDICT (2026-12-27).
    val discarded = discards.values.sum()
    val declaredDiscards = discards.filterKeys { it.startsWith("race kind 3") }.values.sum()
    val undeclared = discarded - declaredDiscards
    val space = cases + discarded
    println("  scenarios discarded before the comparison: " + discarded + " of " + space +
        (if (space == 0) "" else " (" + Math.round(1000.0 * discarded / space) / 10.0 + "%)") +
        ", of them declared by the operator: " + declaredDiscards)
    for ((k, v) in discards) println("    " + v + "  " + k)
    val budgetFails = if (undeclared > maxOf(1, space / 50)) 1 else 0
    if (budgetFails > 0) println("  DISCARD BUDGET: FAIL - " + undeclared + " scenarios were dropped before the comparison and the operator did not ask for them; the budget is 2% of " + space)
    val topKind = whyKinds.maxByOrNull { it.value }
    if (topKind != null) {
        println("  differences by reason: " + whyKinds.entries.sortedByDescending { it.value }.take(5).joinToString("; ") { it.value.toString() + " " + it.key })
        if (topKind.value * 5 > differ) println("  ONE MESSAGE IS NOT A FINDING: " + topKind.value + " of " + differ +
            " differences (" + Math.round(1000.0 * topKind.value / differ) / 10.0 + "%) are one reason: '" + topKind.key +
            "' - read the reason before the count, because an instrument can produce a number like this on its own")
    }
    // IN-APP AUDIO ON THE CLIENT'S CALLBACK (2026-12-29, 0076). Named, and it fails the run in both directions:
    // a chunk offered to the callback and refused, and a whole run in which no in-app chunk reached it at all - the
    // second is the blind spot itself coming back, which would otherwise read as a green with fewer measurements.
    val piperExpected = System.getenv("EV_PIPER") != "0"
    println("  in-app audio on the client's callback (new arm): " + sinkChunks + " chunk(s) in " + sinkScenarios +
        " scenario(s), " + sinkFrames + " frame(s), " + sinkRefused + " refused, " + sinkLost + " of them never played")
    val sinkFails = if (sinkLost > 0) 1 else 0
    if (sinkFails > 0) {
        println("  IN-APP CALLBACK: FAIL - " + sinkLost + " of " + sinkRefused + " refused chunk(s) never played on the player's track either, so the sound was lost (first: scenario " + sinkLostSample + ")")
        println("::error::speakpipe: IN-APP CALLBACK FAIL - " + sinkLost + " of " + sinkRefused + " refused chunk(s) never played on the player's track either, so the sound was lost (first: scenario " + sinkLostSample + ")")
    }
    // THE CLAUSE, AFTER 2027-01-02 (owner, through main: "हम ज़बरदस्ती प्लेयर को आवाज़ पहुँचा रहे हैं अभी ... पाइपर इंजन का
    // वह प्लेयर खुद बजे"). The service no longer pushes a PLAYBACK client's audio into the framework's track at any
    // pitch: the engine's own player plays it, the way an installed engine answers us. So what this run must see is the
    // ABSENCE, in both arms - the old clause required the opposite at the app's own pitch, and that requirement is what
    // this replaces. The one path that keeps the sink is a FILE client, which this harness does not model; PiperSpeakTest
    // t4b measures it on a device (synthesizeToFile and the file growing).
    val tuned = APP_PITCH != 100
    val sinkBlind = if (sinkChunks > 0) 1 else 0
    if (sinkBlind > 0) {
        println("  IN-APP CALLBACK: FAIL - " + sinkChunks + " in-app chunk(s) went out on a playback client's callback in " + sinkScenarios + " scenario(s), and nothing of ours may feed a playback client")
        println("::error::speakpipe: IN-APP CALLBACK FAIL - " + sinkChunks + " in-app chunk(s) went out on a playback client's callback in " + sinkScenarios + " scenario(s), and nothing of ours may feed a playback client")
    } else {
        println("  IN-APP CALLBACK: 0 chunk(s) on a playback client's callback in " + cases + " scenarios (the engine's player plays, at pitch " + APP_PITCH + "%)")
    }
    // WHAT EACH PATH CARRIED (2026-12-30, 0157). Three paths, named, with how many requests each one made, so a path
    // that stopped being exercised reads as zero here instead of reading as a pass.
    println("  attributes on the request, by path: " + (if (attrPathRuns.isEmpty()) "(none)" else
        attrPathRuns.entries.sortedBy { it.key }.joinToString("; ") { it.key + " " + it.value + " request(s)" }))
    if (attrWrong > 0) {
        println("  ACCESSIBILITY ATTRIBUTES: FAIL - " + attrWrong + " request(s) did not carry USAGE_ASSISTANCE_ACCESSIBILITY / CONTENT_TYPE_SPEECH / STREAM_ACCESSIBILITY; first: " + attrFirst)
        // THE ANNOTATION (2026-12-30, 0157): the verdict line carries the count, and this line is what a reader sees
        // without opening the log.
        println("::error::speakpipe: ACCESSIBILITY ATTRIBUTES FAIL - " + attrWrong + " request(s) did not carry the accessibility stream; first: " + attrFirst)
    }
    // THE SWITCH'S OTHER DIRECTION (2026-12-30, 0157). Three scenarios with it ON, new arm only, and every platform
    // request must carry nothing of ours while the in-app player must not claim accessibility. Without this the ON
    // position is measured nowhere: the sweep runs it OFF because that is what ships.
    var stripOnFirst: String? = null
    fun stripOnCases(): Int {
        var fails = 0
        for (seed in 1..3) {
            val r = runOne(Scenario(seed, stripAttr = true), true)
            if (r.attrPaths.isEmpty() || r.attrWrong > 0) {
                fails++
                val why = r.attrFirst ?: "no request was made at all, so nothing was measured"
                if (stripOnFirst == null) stripOnFirst = "seed " + seed + ": " + why
                if (fails == 1) println("STRIP-ON FAIL seed " + seed + ": " + why)
            }
        }
        return fails
    }
    val stripOnFails = stripOnCases()
    println("  with the switch ON (3 scenarios, new arm): " + (if (stripOnFails == 0) "the client was told the platform's media pair, no request carried our key, and the in-app player was handed media" else "" + stripOnFails + " scenario(s) were not on the media route"))
    if (stripOnFails > 0) println("::error::speakpipe: STRIP SWITCH FAIL - with the switch ON, " + stripOnFails + " scenario(s) were not on the media route; first: " + (stripOnFirst ?: ""))
    // THE ROUTE DOES NOT CHANGE THE AMOUNT OF WORK (2026-12-30, 0157c). NOT "media is not slower": this harness cannot
    // see speed on either route, and the name says so. What it can see is that the same scenarios do the same amount of
    // work whichever pair the client is given - the same utterance boundaries, the same chunks handed to an engine, the
    // same speak-thread wake-ups, the same callbacks started - which is what "nothing extra on the utterance" means at
    // the service, and what catches a change that inserts work on one route only.
    //   THE LIMIT, SAID HERE SO NOBODY HAS TO FIND A MESSAGE TO LEARN IT: the fake engines in this harness have one
    // latency whatever attributes they are handed, and nothing in the model reconfigures a track, so a per-boundary
    // TIMING difference cannot appear here at all. Measuring that needs a device, or a model of the engine that does not
    // exist yet.
    run {
        class RouteWork {
            var scenarios = 0; var boundaries = 0; var chunks = 0; var posts = 0L; var callbacks = 0
        }
        fun workOf(r: Run, w: RouteWork) {
            w.scenarios++
            val byUtt = r.plays.groupBy { it.utt }
            for (u in byUtt.keys.sorted()) if (byUtt[u + 1] != null) w.boundaries++
            w.chunks += r.attempts.size
            w.posts += r.speakPosts
            w.callbacks += r.callbacks.values.sumOf { it.starts }
        }
        val off = RouteWork(); val on = RouteWork()
        for (seed in 1..minOf(n, 20000)) {
            workOf(runOne(Scenario(seed), true), off)
            workOf(runOne(Scenario(seed, stripAttr = true), true), on)
        }
        println("  the route does not change the amount of work (" + off.scenarios + " scenarios, new arm, the same scenarios in both states):")
        println("    switch OFF (accessibility): boundaries " + off.boundaries + ", chunks handed to an engine " + off.chunks + ", speak posts " + off.posts + ", callbacks started " + off.callbacks)
        println("    switch ON  (media):         boundaries " + on.boundaries + ", chunks handed to an engine " + on.chunks + ", speak posts " + on.posts + ", callbacks started " + on.callbacks)
        println("    LIMIT: this harness's fake engines have one latency whatever attributes they are handed, so a per-boundary TIMING difference cannot appear here; that needs a device or a model of the engine that does not exist yet")
        val routeWorkDiff = if (off.boundaries != on.boundaries || off.chunks != on.chunks || off.posts != on.posts || off.callbacks != on.callbacks) 1 else 0
        if (routeWorkDiff > 0) {
            println("  ROUTE WORK: FAIL - the two routes did different amounts of work on the same scenarios")
            println("::error::speakpipe: ROUTE WORK FAIL - boundaries " + off.boundaries + "/" + on.boundaries + ", chunks " + off.chunks + "/" + on.chunks + ", posts " + off.posts + "/" + on.posts + ", callbacks " + off.callbacks + "/" + on.callbacks + " (accessibility/media)")
        }
        routeWork = routeWorkDiff
    }
    val emptyPoolFails = emptyPoolCases()
    val nativePushFails = nativePushCases()
    val red = emptyPoolFails > 0 || nativePushFails > 0 || differ > 0 || wrongNew > 0 || hangNew > hangOld || newLonger > 0 || startsLater > 0 ||
              selfCheckFails > 0 || budgetFails > 0 ||
              cutLaterNew > 0 || startsNewOnly > 0 || heldNew > 0 || raceNewHeard.sum() > 0 || endedEarlyNew > 0 ||
              sinkFails > 0 || sinkBlind > 0 || attrWrong > 0 || stripOnFails > 0 || routeWork > 0
    println("seam portSeam records=" + PortDirect.portRecords + " windowed=" + PortDirect.portWindowed + " fold=" + PortDirect.portFold)
    // THE ROW'S NAME IS THE CONTRACT (2026-12-30). harness-baselines.tsv's `startsNew` row says "chunks the new arm
    // starts and the old never did", and that is a SET DIFFERENCE. This line used to carry `startsNew`, which is the raw
    // count of AudioTrack callbacks the new arm opened - 9701 against the old arm's 9700 - so the row's baseline of 0
    // could never be satisfied by any run that starts a callback: it read red forever and named nothing. The figure the
    // row receives is now the one its words describe, and the red decision below follows it. Nothing is lost: the raw
    // count is still printed on the "callbacks started" line, and the declared/undeclared split stays printed beside it,
    // because a chunk nobody declared is the finding this row exists for.
    println("HARNESS VERDICT: " + (if (red) "FAIL" else "PASS") + " speakpipe emptyPoolFails=$emptyPoolFails differ=$differ wrongNew=$wrongNew " +
            "newLonger=$newLonger startsLater=$startsLater startsNew=$startsNewOnly heldNew=$heldNew " +
            "endedEarlyNew=$endedEarlyNew anchorMissed=$anchorMissed selfcheck=$selfCheckFails discardedUndeclared=$undeclared attrWrong=$attrWrong stripOnFails=$stripOnFails routeWorkDiff=$routeWork nativePushFails=$nativePushFails")
    if (red) kotlin.system.exitProcess(1)
}

// The inbuilt Piper voices (2026-11-25): their names, for the lifted code.
object PiperVoices {
    const val ENGINE = "com.sachinbaria.easyvoice.piper"
}
// PiperEngine and its player (InAppPlayer) on the virtual clock (2026-12-08):
// one synthesis thread making requests in order (first sound after the
// scenario's Piper latency, the rest faster than it plays), one player playing
// them in order on one track -- a request held (queued ahead) waits for
// startHeld, a taken-back one (cancel) or a stopped one (stop by order) is
// dropped, its sound cut if it plays. The callbacks run on the play thread, as
// the real player's do: directly, no binder.
// THE STAND-IN VOICE'S OWN RATE (2026-12-29, 0076): the app takes an in-app voice's rate from the voice config
// (PiperEngine.kt, `val sampleRate: Int = json.audio.sampleRate`). The sim has no config to read, so it carries the
// same kind of value here, once, and only the callback delivery uses it.
private const val VOICE_RATE = 22050

object PiperEngine {
    // THE SINK THE APP'S REQUEST HAS (2026-12-23): PiperEngine.Request carries a sink -
    // the lambda the engine writes a chunk's sound through - and the lifted speaking
    // loop passes it, so this stand-in has to carry it too or the harness stops
    // compiling against a tree that builds.
    class Request(val key: String, val text: String, val rate: Float, val pitch: Float, val volume: Float,
                  val attributes: AudioAttributes, val order: Long, val id: String, val listener: UtteranceProgressListener,
                  val speaker: Long = -1L, held: Boolean = false,
                  val sink: ((ShortArray, Int) -> Boolean)? = null) {
        @Volatile var released = !held
        @Volatile var cancelled = false
    }
    lateinit var sim: PiperSim
    fun speak(ctx: Any?, request: Request) {
        // THE IN-APP PATH (2026-12-30, 0157): the attributes travel on the request, and there is no stream key here --
        // the in-app engine is not given one -- so what is checked is the usage and the content type, the two the app's
        // one declaration names. `held` says which of the two in-app sites built it.
        sim.run.attrCheck(if (request.released) "in-app" else "in-app-held", request.attributes, null, sim.run.sc.stripAttr)
        sim.speak(request)
    }
    fun stop(order: Long) { sim.stop(order) }
    fun startHeld(request: Request) { request.released = true; sim.poke() }
    fun cancel(request: Request) { request.cancelled = true; sim.drop(request) }
}
// STAND-IN, NOT THE APP'S FILE (2026-12-30): the real InAppVoices.kt is NOT executed by this harness. This object is
// what this harness's lifted code calls, and it is here so that code compiles. A stand-in carrying the real file's
// name is how a reader comes to believe the real file is covered - there were six of these on 2026-12-29 and eight on
// 2026-12-30, and nothing said so - so tools/ci/standins.sh now fails any harness that declares one without this line.
object InAppVoices {
    open class Choice(val key: String, val engine: String = PiperVoices.ENGINE, val speaker: Long = -1L, val label: String = "Piper " + key)
    fun isInApp(pkg: String?): Boolean = pkg == PiperVoices.ENGINE
    fun stop(pkg: String, order: Long) { if (isInApp(pkg)) PiperEngine.stop(order) }
    // THE ONE WAY THE APP NOW HANDS A CHUNK TO AN IN-APP ENGINE (2027-01-01). The speaking loop used to call
    // PiperEngine.speak directly; since the service gained a second in-app engine it calls InAppVoices.speak, which
    // routes by name. This harness's subject is the speaking loop - what reaches the engine, and when - so the stand-in
    // hands a Piper request straight to the recorder it already had, exactly the call the app made before the dispatch
    // existed. The routing rule itself is tools/verify/inappvoices' subject, and it is lifted there, not stood in for.
    fun speak(ctx: Context, engine: String, request: PiperEngine.Request) { if (isInApp(engine)) PiperEngine.speak(ctx, request) }
}
class PiperSim(val run: Run) {
    val hop = 0.1
    // how long a running inference takes to see setTerminate (between two of
    // ONNX Runtime's operators)
    val terminateMs = 5.0
    var stoppedThrough = Long.MIN_VALUE
    inner class Job(val r: PiperEngine.Request, val utt: Int, val gen: Int, val spokeAfter: Boolean) {
        var sound = false; var ended = false; var gone = false
        var play: Play? = null
    }
    val waiting = ArrayList<Job>()
    var playing: Job? = null
    // the synthesis thread: one request at a time, in the order they came
    val synthQueue = ArrayDeque<Job>()
    var synthBusy: Job? = null
    fun dead(j: Job) = j.gone || j.r.order <= stoppedThrough || j.r.cancelled
    fun speak(r: PiperEngine.Request) {
        val utt = run.curUtt; val gen = run.genOfUtt[utt] ?: -1
        val spokeAfter = utt == 0 && run.interruptAt.containsKey(0)
        run.attempts.add(Triple(utt, r.text, r.key.removePrefix("piper-")))
        synthQueue.addLast(Job(r, utt, gen, spokeAfter))
        if (synthBusy == null) run.at(run.now + hop) { startSynth() }
    }
    fun startSynth() {
        while (synthBusy == null) {
            val j = synthQueue.removeFirstOrNull() ?: return
            if (dead(j)) continue
            synthBusy = j
            val spec = run.sc.utts.flatMap { it.chunks }.first { it.text == j.r.text }
            if (j.r.text in run.sc.piperFaults) {
                // its synthesis fails before any sound: the player tells its error
                run.at(run.now + run.sc.piperLatency / 2) {
                    if (synthBusy !== j) return@at
                    synthBusy = null
                    if (!dead(j)) {
                        j.gone = true
                        run.noteLate(j.utt, j.spokeAfter)
                        j.r.listener.onError(j.r.id, TextToSpeech.ERROR_SYNTHESIS)
                        startNext()
                    }
                    startSynth()
                }
                return
            }
            val ready = run.now + run.sc.piperLatency
            val made = ready + spec.dur * 0.2
            run.at(ready) {
                if (synthBusy !== j || dead(j)) return@at
                j.sound = true; if (!waiting.contains(j) && playing !== j) waiting.add(j); startNext()
            }
            run.at(made) {
                if (synthBusy !== j) return@at
                synthBusy = null
                if (!dead(j)) { j.ended = true; if (!waiting.contains(j) && playing !== j) waiting.add(j); startNext() }
                startSynth()
            }
        }
    }
    // a stop or a take-back ends the running inference
    fun terminateIfDead() {
        val j = synthBusy ?: return
        if (!dead(j)) return
        synthBusy = null
        run.at(run.now + terminateMs) { startSynth() }
    }
    fun startNext() {
        while (playing == null) {
            val j = waiting.firstOrNull() ?: return
            if (dead(j)) { waiting.removeAt(0); continue }
            if (!j.r.released) return
            if (!j.sound && !j.ended) return
            waiting.removeAt(0)
            val spec = run.sc.utts.flatMap { it.chunks }.first { it.text == j.r.text }
            val start = run.now
            val end = start + spec.dur
            // THE CLIENT'S OWN CALLBACK (2026-12-29, 0076): a request carries a sink only when the app took the direct
            // path, and then the sound has to arrive there. VOICE_RATE is the stand-in voice's own rate, the value the
            // app would take from the voice config; it is this harness's only rate and it is never used for anything
            // else, so nothing here decides a rate the app would have decided.
            val sink = j.r.sink
            if (sink != null) {
                val frames = ShortArray(maxOf(1, (spec.dur * VOICE_RATE / 1000.0).toInt()))
                val took = try { sink(frames, VOICE_RATE) } catch (_: Throwable) { false }
                if (took) { run.sinkChunks++; run.sinkAccepted.add(Pair(j.utt, j.r.text)); run.sinkFrames += frames.size }
                else { run.sinkRefused++; run.refusedTexts.add(j.r.text); run.sinkRefusedRecs.add(Pair(j.utt, j.r.text)) }
            }
            val p = Play(j.gen, j.utt, PiperVoices.ENGINE, j.r.text, j.r.rate, j.r.pitch, j.r.volume, j.r.key.removePrefix("piper-"), start, end)
            run.plays.add(p); j.play = p; playing = j
            run.noteLate(j.utt, j.spokeAfter)
            j.r.listener.onStart(j.r.id)
            run.at(end) {
                if (playing !== j || p.cut) return@at
                playing = null
                run.noteLate(j.utt, j.spokeAfter)
                if (!dead(j)) j.r.listener.onDone(j.r.id)
                startNext()
            }
            // the interrupt of utterance 1, anchored to this chunk starting
            val i = run.sc.interrupt
            if (i != null && i.first == j.r.text && j.utt == 0) run.at(start + i.second) {
                if (playing !== j || p.cut) return@at
                if (run.interruptAt.containsKey(0)) return@at
                run.interruptAt[0] = run.now
                run.noteStopOnSilence()
                run.svcInterrupt()
            }
        }
    }
    fun cut(j: Job) { val p = j.play; if (p != null && p.end > run.now) { p.end = run.now; p.cut = true }; if (playing === j) playing = null }
    fun stop(order: Long) {
        if (order > stoppedThrough) stoppedThrough = order
        terminateIfDead()
        val j = playing
        if (j != null && j.r.order <= order) cut(j)
        run.at(run.now + hop) { waiting.removeAll { dead(it) }; startNext() }
    }
    fun poke() { run.at(run.now + hop) { startNext() } }
    fun drop(r: PiperEngine.Request) {
        terminateIfDead()
        run.at(run.now + hop) {
            val j = playing
            if (j != null && j.r === r) cut(j)
            waiting.removeAll { it.r === r }
            startNext()
        }
    }
}

// A LOG LINE IS AN INPUT TO THIS HARNESS (2026-12-25). Race kind 3 fires its interrupt when the engine starts the anchored
// chunk, and it recognised that moment by the line being exactly "speak 1: " + the chunk's text. The log restore stopped
// printing the text - deliberately, for the owner's privacy it prints chars, words and script now - so the equality stopped
// matching, the race never fired in the new arm, and heldNew went 8150 -> 0 while every other figure moved with it. A harness
// whose oracle is the text of a log line is invisible for as long as that text is stable, and nothing tells you when it stops.
//
// The line now carries the chunk's id:
//   (if (first) "speak 1" else "speak 2") + ": " + EasyVoiceLogger.shape(chunkText) + " id=" + expectedId + " engine=" + pkg
// and callbackId(utteranceId, generation, chunk, retry) is "${utteranceId}_${generation}_${chunk}", plus "_r$retry" when
// retry > 0. So the chunk is the last underscore-separated field, or the one before a trailing "rN".
//
// PARSED FROM THE RIGHT ON PURPOSE. utteranceId is the caller's own string and may itself contain underscores (the app's own
// comment records that it is literally "null" when a caller sets none), so a left-split would give a chunk number that depends
// on the caller's id - wrongness that would only show up on a device whose screen reader names its utterances differently.
//
// BOTH FORMS ARE ACCEPTED, because one run has one arm of each: the old arm is the pinned ref, which still prints the text, and
// the new arm is the working tree, which does not. Dropping the text form would change what the old arm does.
private val ID_SHAPE = Regex("^\\S+_\\d+_\\d+(_r\\d+)?$")

// A LOG LINE IS AN INPUT TO THIS HARNESS (2026-12-25). Race kind 3 fires its interrupt when the engine starts the anchored
// chunk, and it recognised that moment by the line being exactly "speak 1: " + the chunk's text. The log restore stopped
// printing the text - deliberately, for the owner's privacy it prints chars, words and script now - so the equality stopped
// matching, the race never fired in the new arm, and heldNew went 8150 -> 0 while every other figure moved with it. A harness
// whose oracle is the text of a log line is invisible for as long as that text is stable, and nothing tells you when it stops.
//
// The id is what the line still carries. callbackId(utteranceId, generation, chunk, retry) is
// "${utteranceId}_${generation}_${chunk}", plus "_r$retry" when retry > 0, so the chunk is the last underscore-separated
// field, or the one before a trailing "rN".
//
// PARSED FROM THE RIGHT ON PURPOSE. utteranceId is the caller's own string and may itself contain underscores (the app's own
// comment records that it is literally "null" when a caller sets none), so a left-split would give a chunk number that depends
// on the caller's id - wrongness that would only show up on a device whose screen reader names its utterances differently.
//
// THE TEXT FORM IS STILL ACCEPTED, because one run has one arm of each: the old arm is the pinned ref, which still prints the
// text, and the new arm is the working tree, which does not. Dropping it would change what the old arm does.
private fun chunkOfId(id: String?): Int? {
    if (id == null) return null
    var parts = id.split('_')
    val tail = parts.lastOrNull() ?: return null
    if (parts.size >= 2 && tail.length > 1 && tail[0] == 'r' && tail.substring(1).all { it.isDigit() }) parts = parts.dropLast(1)
    if (parts.size < 3) return null
    return parts.last().toIntOrNull()
}

private fun speakChunkOf(line: String): Int? {
    if (!line.startsWith("speak 1: ") && !line.startsWith("speak 2: ")) return null
    val at = line.indexOf(" id=")
    if (at < 0) return null
    return chunkOfId(line.substring(at + 4).trim().substringBefore(' '))
}

// THE PORTED DETECTOR'S SEAM, WITH NO NATIVE PATH UNDER IT (2026-12-25). The service
// stopped naming the three externals, so the seam takes no lambda: this stub answers with
// the same recorded answer the probe produced, which is what the lambda used to hand back.
// The counters are still printed, so a harness still says whether the seam was reached.
object PortDirect {
    var portRecords = 0
    var portWindowed = 0
    var portFold = 0
    var windowAnswer: Array<String> = arrayOf("")
    var foldAnswer: Array<String> = arrayOf("")
    fun records(text: String): Array<String> { portRecords++; return arrayOf() }
    fun windowed(text: String, latinFallback: String, nonLatinFallback: String, disableAdvanced: Boolean,
                 singleStops: Boolean): Array<String> { portWindowed++; return windowAnswer }
    fun foldAndSpans(text: String, singleStops: Boolean): Array<String> { portFold++; return foldAnswer }
}

// STAND-IN FOR THE ROUTE'S PER-UTTERANCE NOTE (2026-12-31). The lifted service now calls
// PhoneSpeakerRoute.noteUtteranceStart once per utterance - a read of the applied audio route, no ask, no delay - and this
// harness compiles the lifted service on its own, without PhoneSpeakerRoute.kt. This stand-in does nothing and says so:
// it proves nothing about the route (invariants #36 and the phoneroute harness do that), it only lets the speak path be
// compared old against new with that call present.
object PhoneSpeakerRoute {
    @JvmStatic fun noteUtteranceStart(ctx: Context) {}
    @JvmStatic fun sync(ctx: Context) {}
    // THE SENTENCE GATE (2027-01-01, CI health). EasyVoiceTtsService calls this immediately before cb.start()
    // since c181ffa, and this harness compiles the lifted service without PhoneSpeakerRoute.kt, so the call needs
    // an answer here. It returns false - the applied route is already the phone speaker, so nothing was asked -
    // because the route is not what this harness measures: tools/verify/phoneroute measures it, and invariant #36
    // pins where the call sits. A no-op keeps every figure this harness records identical to the run before the
    // app added the call.
    @JvmStatic fun recheckAtSentence(ctx: Context): Boolean = false
}

// THE SERVICE IS A CONTEXT, AND THE ROUTE NOW READS ONE THING FROM IT (2026-12-31). noteUtteranceStart takes the service
// and, on a phone, reads the applied audio route from it; the stand-in above does nothing with it, because this harness
// measures utterance timing, not the route. A JVM harness has no android.content.Context, so the type is declared here.
// STAND-IN, NOT THE APP'S FILE. WHAT IT DOES NOT PROVE: that the read happens, what it reads, or that the route was
// right - tools/verify/phoneroute and the route's own log line carry that.
interface Context {
    val applicationContext: Context get() = this
}
// THE SPEECH PAIR, COPIED FROM THE APP RATHER THAN INVENTED (2026-12-31). The keeper track asks SpeechRoute.forStrip for
// the attributes it loops on, so the lift needs the object to resolve. These are the app's own expressions over this
// harness's AudioAttributes, so the lift sees the same pair the app builds; invariants.sh keeps SpeechRoute the only
// place they are defined.
object SpeechRoute {
    val accessibility: AudioAttributes by lazy {
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }
    val media: AudioAttributes by lazy {
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }
    fun forStrip(stripOn: Boolean): AudioAttributes = if (stripOn) media else accessibility
}
