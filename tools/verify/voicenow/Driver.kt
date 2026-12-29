// The current voice's locale read from the client's params, checked against the
// old voice-set read. The lifted bodies below are VERBATIM from the last commit
// (SvcOld) and the working tree (SvcNew). The fake TextToSpeech follows AOSP's
// TextToSpeech.java line for line where it matters:
//   setLanguage(loc)  isLanguageAvailable, getDefaultVoiceNameFor, loadVoice,
//                     then getVoice(service, name) = a getVoices() MARSHAL, then
//                     params = that voice's ISO3 language / ISO3 country / variant
//   setVoice(v)       loadVoice(name); on SUCCESS params from v's locale
//   getVoice()        getVoices() MARSHAL, the voice the params name, or null
//   getLanguage()     NO service call: Locale(params...), null with no connection
// Scenarios: several engines, Hindi/Gujarati/English/... on one engine, *Default
// and named variants, dedicated on/off, missing data, an engine dying, the
// engine's default voice changing, and a voice being uninstalled mid-run.
import java.util.Locale

object EasyVoiceLogger {
    fun shape(text: CharSequence?): String = ""
    const val TAG = "t"
    @Volatile var loggingOn = false
    inline fun debug(tag: String, msg: () -> String) { if (loggingOn) msg() }
    fun error(tag: String, msg: String) {}
    fun isLoggingEnabled() = loggingOn
}
object FakeLog { fun w(a: String, b: String, c: Throwable) {} }
fun localeOf(l: String, c: String = "", v: String = ""): Locale = Locale(l, c, v)

class Voice(val name: String, val locale: Locale) {
    // what setLanguageFailed reads since 2026-11-12 (Invert TTS): no voice here
    // is marked as needing a download
    val features: MutableSet<String>? = null
}

class FakeEngine(val pkg: String) {
    val voices = ArrayList<Voice>()
    val missingData = HashSet<String>()
    var preferLast = false          // which voice is the engine's default for a locale
    var dead = false
    var boundTo: String? = null
    var calls = 0; var marshals = 0; var langReads = 0
    fun call() { calls++ }
    fun iso3(l: Locale) = try { l.isO3Language } catch (_: Exception) { "" }
    fun iso3c(l: Locale) = try { l.isO3Country } catch (_: Exception) { "" }
    fun available(loc: Locale): Int {
        val lang = iso3(loc)
        if (lang in missingData) return TextToSpeech.LANG_MISSING_DATA
        val same = voices.filter { iso3(it.locale) == lang }
        if (same.isEmpty()) return TextToSpeech.LANG_NOT_SUPPORTED
        val c = iso3c(loc)
        return if (c.isNotEmpty() && same.any { iso3c(it.locale) == c }) 1 else 0
    }
    fun defaultName(loc: Locale): String {
        val same = voices.filter { iso3(it.locale) == iso3(loc) }
        val c = iso3c(loc)
        val pool = same.filter { iso3c(it.locale) == c }.ifEmpty { same }
        if (pool.isEmpty()) return ""
        return (if (preferLast) pool.last() else pool.first()).name
    }
}

class TextToSpeech(val engine: FakeEngine) {
    object Engine { const val KEY_FEATURE_NOT_INSTALLED = "notInstalled" }
    companion object {
        const val SUCCESS = 0; const val ERROR = -1
        const val LANG_AVAILABLE = 0; const val LANG_MISSING_DATA = -1; const val LANG_NOT_SUPPORTED = -2
    }
    var pName = ""; var pLang = ""; var pCountry = ""; var pVariant = ""
    var shut = false
    private fun gone() = engine.dead || shut
    private fun setParams(v: Voice) {
        pName = v.name; pLang = engine.iso3(v.locale); pCountry = engine.iso3c(v.locale); pVariant = v.locale.variant
    }
    fun isLanguageAvailable(loc: Locale): Int { engine.call(); return if (gone()) LANG_NOT_SUPPORTED else engine.available(loc) }
    fun setLanguage(loc: Locale): Int {
        if (gone()) { engine.call(); return LANG_NOT_SUPPORTED }
        try { loc.isO3Language; loc.isO3Country } catch (_: Exception) { return LANG_NOT_SUPPORTED }
        engine.call(); val r = engine.available(loc)
        if (r >= LANG_AVAILABLE) {
            engine.call(); val name = engine.defaultName(loc)
            if (name.isEmpty()) return LANG_NOT_SUPPORTED
            engine.call()                                  // loadVoice
            engine.call(); engine.marshals++               // getVoice(service, name)
            val v = engine.voices.firstOrNull { it.name == name } ?: return LANG_NOT_SUPPORTED
            setParams(v)
        }
        return r
    }
    fun setVoice(v: Voice): Int {
        engine.call()
        if (gone()) return LANG_NOT_SUPPORTED
        if (engine.voices.none { it.name == v.name }) return ERROR
        setParams(v); return SUCCESS
    }
    val voices: MutableSet<Voice>? get() { engine.call(); engine.marshals++; return if (gone()) null else LinkedHashSet(engine.voices) }
    val voice: Voice? get() {
        if (shut) return null
        if (pName.isEmpty()) return null
        engine.call(); engine.marshals++
        return if (engine.dead) null else engine.voices.firstOrNull { it.name == pName }
    }
    val language: Locale? get() { engine.langReads++; return if (gone()) null else Locale(pLang, pCountry, pVariant) }
    fun stop(): Int = SUCCESS
    fun shutdown() { shut = true }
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
    // listed when the arm was set up, by package -- a voice uninstalled later
    // stays in it, as it does in memory until the next scan.
    var known: Map<String, List<Voice>> = emptyMap()
    fun knownVoice(pkg: String, name: String): Voice? = known[pkg]?.firstOrNull { it.name.equals(name, ignoreCase = true) }
}
class LangEntry(val enginePkg: String, val localeTag: String, val variant: String)
object LangStore {
    var entries = ArrayList<LangEntry>()
    fun entryAt(i: Int): LangEntry? = entries.getOrNull(i)
    // the working tree's index of one engine's languages, in list order (2026-11-20)
    fun entriesOnEngine(enginePkg: String): List<LangEntry> = entries.filter { it.enginePkg == enginePkg }
    fun variantForEngineLocale(enginePkg: String, localeTag: String): String? {
        for (e in entries) if (e.enginePkg == enginePkg && e.localeTag == localeTag) return e.variant
        return null
    }
}

interface Arm {
    fun setUp(engines: List<FakeEngine>, mode: Int, voiceList: List<String>)
    fun load(pkg: String, l: Locale, v: String, d: Boolean)
    // An app's own voice for a language, as speakChunk loads it.
    fun loadApp(pkg: String, l: Locale, v: String)
    fun current(): Pair<String, TextToSpeech?>?
    fun summary(): List<String>
}
open class Base {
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
    var voiceList = ArrayList<String>()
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
    fun recoverEngineNotReady(raw: String) { events.add("recover " + raw) }

}
class SvcOld : Base(), Arm {
    val enginePool = ArrayList<EngineWrapper>()
    // THE SPEAKING ENGINE'S STATE, AS THE APP DECLARES IT (2026-12-24). EasyVoiceTtsService now keeps
    // speakingPkgField, and parks a failed load's recovery (recoverAfterSentence) or its teardown
    // (stuckAfterSentence) until endSynthesis when the engine it belongs to is the one speaking. This harness
    // never speaks, so speakingPkgField stays null here and neither deferral can park: the fields exist because
    // the lifted decision code names them, and a name the stand-in lacks is a compile break that says nothing
    // about what this harness measures. tools/check/standins.py holds the rule for the whole tree.
    @Volatile var speakingPkgField: String? = null
    var stuckAfterSentence: EngineWrapper? = null
    var recoverAfterSentence: String? = null
    var parsedVoices: Pair<ArrayList<String>, List<VoiceEntry>>? = null
//OLD//
    override fun setUp(engines: List<FakeEngine>, mode: Int, voiceList: List<String>) {
        modeInt = mode; this.voiceList = ArrayList(voiceList)
        EngineFinder.known = engines.associate { it.pkg to it.voices.toList() }
        for (e in engines) { val w = EngineWrapper(e.pkg); w.state = 2; w.tts = TextToSpeech(e); w.listenerSet = true; enginePool.add(w) }
    }
    override fun load(pkg: String, l: Locale, v: String, d: Boolean) = loadVoice(pkg, l, v, d)
    // The last commit's speakChunk: loadVoice(engine, locale, variant, false).
    override fun loadApp(pkg: String, l: Locale, v: String) = loadVoice(pkg, l, v, false)
    override fun current(): Pair<String, TextToSpeech?>? { val w = enginePool.getOrNull(engineIndex) ?: return null; return if (w.state != 2) null else Pair(w.pkg, w.tts) }
    override fun summary() = enginePool.map { w -> "wrapper " + w.pkg + " state=" + w.state + " tts=" + (w.tts != null) +
        " locale=" + w.locale + " voice=" + w.voiceName + " localeSet=" + w.localeSet + " refused=" + w.refusedLocale } + events
}
class SvcNew : Base(), Arm {
    val enginePool = ArrayList<EngineWrapper>()
    // THE SPEAKING ENGINE'S STATE, AS THE APP DECLARES IT (2026-12-24). EasyVoiceTtsService now keeps
    // speakingPkgField, and parks a failed load's recovery (recoverAfterSentence) or its teardown
    // (stuckAfterSentence) until endSynthesis when the engine it belongs to is the one speaking. This harness
    // never speaks, so speakingPkgField stays null here and neither deferral can park: the fields exist because
    // the lifted decision code names them, and a name the stand-in lacks is a compile break that says nothing
    // about what this harness measures. tools/check/standins.py holds the rule for the whole tree.
    @Volatile var speakingPkgField: String? = null
    var stuckAfterSentence: EngineWrapper? = null
    var recoverAfterSentence: String? = null
    var parsedVoices: Pair<ArrayList<String>, List<VoiceEntry>>? = null
//NEW//
    override fun setUp(engines: List<FakeEngine>, mode: Int, voiceList: List<String>) {
        modeInt = mode; this.voiceList = ArrayList(voiceList)
        EngineFinder.known = engines.associate { it.pkg to it.voices.toList() }
        for (e in engines) { val w = EngineWrapper(e.pkg); w.state = 2; w.tts = TextToSpeech(e); w.listenerSet = true; enginePool.add(w) }
    }
    override fun load(pkg: String, l: Locale, v: String, d: Boolean) = loadVoice(pkg, l, v, d)
    override fun loadApp(pkg: String, l: Locale, v: String) = loadVoice(pkg, l, v, false, exact = true)
    override fun current(): Pair<String, TextToSpeech?>? { val w = enginePool.getOrNull(engineIndex) ?: return null; return if (w.state != 2) null else Pair(w.pkg, w.tts) }
    override fun summary() = enginePool.map { w -> "wrapper " + w.pkg + " state=" + w.state + " tts=" + (w.tts != null) +
        " locale=" + w.locale + " voice=" + w.voiceName + " localeSet=" + w.localeSet + " refused=" + w.refusedLocale } + events
}

class Target(val pkg: String, val locale: Locale, val variant: String, val dedicated: Boolean)
class Scenario(seed: Long, val uninstall: Boolean, val deaths: Boolean) {
    val rnd = java.util.Random(seed)
    val pkgs = listOf("com.a.tts", "com.b_x.tts", "com.c-y.tts")
    val locs = listOf(Locale("en", "US"), Locale("en", "GB"), Locale("hi", "IN"), Locale("gu", "IN"),
                      Locale("mr", "IN"), Locale("fr", "FR"), Locale("de", ""), Locale("hi", ""), Locale("en", "IN"))
    class Spec(val pkg: String, val voices: List<Pair<String, Locale>>, val missing: Set<String>, val boundTo: String?, val deathAt: Int)
    val nChunks = 2 + rnd.nextInt(12)
    val specs = pkgs.map { p ->
        val vs = ArrayList<Pair<String, Locale>>()
        for (l in locs.take(7)) if (rnd.nextInt(3) > 0) {
            val k = 1 + rnd.nextInt(3)
            for (j in 0 until k) vs.add(Pair(p.take(5) + "-" + l + "-" + j, if (j == 2 && l.country.isEmpty()) Locale(l.language, "IN") else l))
        }
        val miss = HashSet<String>(); if (rnd.nextInt(5) == 0) miss.add(locs[rnd.nextInt(locs.size)].isO3Language)
        val death = if (deaths && rnd.nextInt(6) == 0) rnd.nextInt(nChunks) else -1
        Spec(p, vs, miss, if (death >= 0 && rnd.nextInt(2) == 0) "com.sachinbaria.easyvoice" else null, death)
    }
    val mode = if (rnd.nextInt(8) == 0) 3 else 4
    val voiceListRaw = ArrayList<String>().apply {
        for (s in specs) for ((n, l) in s.voices) if (rnd.nextInt(4) > 0) add(s.pkg.replace("-", "").replace("_", "") + "#" + l + "#" + n)
    }
    val entries = ArrayList<LangEntry>().apply {
        for (i in 0 until 8) {
            val s = specs[rnd.nextInt(specs.size)]
            val l = locs[rnd.nextInt(locs.size)]
            val name = s.voices.filter { it.second == l }.map { it.first }
            val v = when (rnd.nextInt(5)) { 0, 1 -> "*Default"; 2 -> name.firstOrNull() ?: "*Default"; 3 -> "nope"; else -> name.lastOrNull() ?: "nope" }
            add(LangEntry(s.pkg.replace("-", "").replace("_", ""), l.toString(), v))
        }
    }
    val targets = (0 until nChunks).map {
        val s = specs[rnd.nextInt(if (rnd.nextInt(3) == 0) specs.size else 2)]
        val l = locs[rnd.nextInt(locs.size)]
        val name = s.voices.filter { it.second == l }.map { it.first }
        val v = when (rnd.nextInt(6)) { 0, 1, 2 -> "*Default"; 3 -> name.firstOrNull() ?: "x"; 4 -> ""; else -> "nope" }
        Target(if (rnd.nextInt(12) == 0) "" else s.pkg, l, v, rnd.nextInt(10) == 0)
    }
    // between chunks: the engine's default voice choice flips, or (uninstall
    // runs only) a voice is removed from an engine
    val flips = (0 until nChunks).map { if (rnd.nextInt(6) == 0) rnd.nextInt(specs.size) else -1 }
    val removals = (0 until nChunks).map { if (uninstall && rnd.nextInt(4) == 0) rnd.nextInt(specs.size) else -1 }
    val removalPick = (0 until nChunks).map { rnd.nextInt(1000) }
}

class Outcome(val lines: List<String>, val calls: Int, val marshals: Int, val langReads: Int)
fun run(sc: Scenario, arm: Arm): Outcome {
    val engines = sc.specs.map { s -> FakeEngine(s.pkg).apply {
        for ((n, l) in s.voices) voices.add(Voice(n, l)); missingData.addAll(s.missing) } }
    LangStore.entries = ArrayList(sc.entries)
    arm.setUp(engines, sc.mode, sc.voiceListRaw)
    val out = ArrayList<String>()
    for (i in 0 until sc.nChunks) {
        for ((k, s) in sc.specs.withIndex()) if (s.deathAt == i) { engines[k].dead = true; engines[k].boundTo = s.boundTo }
        if (sc.flips[i] >= 0) engines[sc.flips[i]].preferLast = !engines[sc.flips[i]].preferLast
        if (sc.removals[i] >= 0) {
            val e = engines[sc.removals[i]]
            if (e.voices.isNotEmpty()) e.voices.removeAt(sc.removalPick[i] % e.voices.size)
        }
        val t = sc.targets[i]
        val before = engines.map { it.calls }
        arm.load(t.pkg, t.locale, t.variant, t.dedicated)
        if (System.getenv("EV_TRACE") != null) out.add("  load $i ${t.pkg} ${t.locale} '${t.variant}' ded=${t.dedicated} dead=${engines.map{it.dead}} calls+=${engines.mapIndexed { k, e -> e.calls - before[k] }}")
        val c = arm.current()
        val tts = c?.second
        out.add(if (tts == null) "chunk $i not spoken" else
            "chunk $i on ${c.first} voice=${tts.pName} params=${tts.pLang}_${tts.pCountry}_${tts.pVariant}")
    }
    out.addAll(arm.summary())
    return Outcome(out, engines.sumOf { it.calls }, engines.sumOf { it.marshals }, engines.sumOf { it.langReads })
}

fun alternation() {
    // The owner's case: Hindi and Gujarati on ONE engine, both *Default, read
    // one after the other -- each load is a language switch.
    // Logging on as well (2026-12-17): the owner's delay reports are taken with it on.
    for (logOn in listOf(false, true)) for (arm in listOf<Arm>(SvcOld(), SvcNew())) {
        val e = FakeEngine("com.g.tts").apply {
            voices.add(Voice("hi-1", Locale("hi", "IN"))); voices.add(Voice("gu-1", Locale("gu", "IN"))); voices.add(Voice("en-1", Locale("en", "US"))) }
        LangStore.entries = arrayListOf(LangEntry("com.g.tts", "hi_IN", "*Default"), LangEntry("com.g.tts", "gu_IN", "*Default"))
        EasyVoiceLogger.loggingOn = logOn
        arm.setUp(listOf(e), 4, listOf("com.g.tts#hi_IN#hi-1", "com.g.tts#gu_IN#gu-1"))
        arm.load("com.g.tts", Locale("hi", "IN"), "*Default", false)
        val c0 = e.calls; val m0 = e.marshals; val l0 = e.langReads
        for (i in 0 until 100) arm.load("com.g.tts", if (i % 2 == 0) Locale("gu", "IN") else Locale("hi", "IN"), "*Default", false)
        println((if (arm is SvcOld) "OLD" else "NEW") + " Hindi<->Gujarati, logging " + (if (logOn) "on" else "off") + ", per switch: binder calls " + (e.calls - c0) / 100.0 + ", voice-set marshals " + (e.marshals - m0) / 100.0 + ", getLanguage reads " + (e.langReads - l0) / 100.0)
    }
    EasyVoiceLogger.loggingOn = false
    // Hindi on *Default, Gujarati on a NAMED voice, one engine (2026-10-15).
    for (arm in listOf<Arm>(SvcOld(), SvcNew())) {
        val e = FakeEngine("com.g.tts").apply {
            voices.add(Voice("hi-1", Locale("hi", "IN"))); voices.add(Voice("gu-1", Locale("gu", "IN"))); voices.add(Voice("gu-2", Locale("gu", "IN"))) }
        LangStore.entries = arrayListOf(LangEntry("com.g.tts", "hi_IN", "*Default"), LangEntry("com.g.tts", "gu_IN", "gu-2"))
        EasyVoiceLogger.loggingOn = false
        arm.setUp(listOf(e), 4, listOf("com.g.tts#hi_IN#hi-1", "com.g.tts#gu_IN#gu-1", "com.g.tts#gu_IN#gu-2"))
        arm.load("com.g.tts", Locale("hi", "IN"), "*Default", false)
        val c0 = e.calls; val m0 = e.marshals; val l0 = e.langReads
        for (i in 0 until 100) if (i % 2 == 0) arm.load("com.g.tts", Locale("gu", "IN"), "gu-2", false) else arm.load("com.g.tts", Locale("hi", "IN"), "*Default", false)
        println((if (arm is SvcOld) "OLD" else "NEW") + " Hindi(*Default)<->Gujarati(named), per switch: binder calls " + (e.calls - c0) / 100.0 + ", voice-set marshals " + (e.marshals - m0) / 100.0 + ", getLanguage reads " + (e.langReads - l0) / 100.0)
    }
}

// PER-APP VOICE (owner, 2026-11-11: "WhatsApp ke liye Samantha ... Telegram ke
// liye Lekha ... donon app mein alag-alag kaam nahin kar rahe"). Engines with
// several named voices per language; each language has its main voice (a
// language entry: engine, locale, *Default or a named variant); two apps give
// some languages their own voice -- any engine, *Default or named. A run of
// utterances, each from no app, app A or app B, in one language: the app's
// own voice when it has one (loadApp), else the language's main voice (load,
// dedicated on in some runs, with one language then, the case that switch is
// for). After every load the client must be on the voice asked for: the named
// voice, or the engine's default voice for the language at *Default.
fun perAppCheck(): Boolean {
    val n = (System.getenv("EV_APP_CASES") ?: "40000").toInt()
    val engines = listOf("com.v.tts", "com.g.tts")
    val locs = listOf(Locale("en", "US"), Locale("hi", "IN"))
    fun names(pkg: String, l: Locale) = (0 until 3).map { pkg.substring(4, 5) + "-" + l.language + "-" + it }
    var wrongOld = 0L; var wrongNew = 0L; var loads = 0L; var appLoads = 0L
    var firstNew: String? = null; var dedicatedWrongOld = 0L
    for (seed in 0 until n) {
        val rnd = java.util.Random(seed * 7919L + 13)
        val dedicated = rnd.nextInt(4) == 0
        val langs = if (dedicated) locs.take(1) else locs
        fun pickVoice(): Triple<String, Locale, String>? = null
        val main = langs.associateWith { l ->
            val e = engines[rnd.nextInt(engines.size)]
            Pair(e, if (rnd.nextInt(2) == 0) "*Default" else names(e, l)[rnd.nextInt(3)])
        }
        val apps = (0 until 2).map { langs.associateWith { l ->
            if (rnd.nextInt(4) == 0) null else {
                val e = engines[rnd.nextInt(engines.size)]
                Pair(e, if (rnd.nextInt(3) == 0) "*Default" else names(e, l)[rnd.nextInt(3)])
            } } }
        val steps = (0 until 4 + rnd.nextInt(12)).map { Pair(rnd.nextInt(3) - 1, langs[rnd.nextInt(langs.size)]) }
        val logging = rnd.nextInt(2) == 0
        for (arm in listOf<Arm>(SvcOld(), SvcNew())) {
            val fakes = engines.map { pkg -> FakeEngine(pkg).apply { for (l in locs) for (nm in names(pkg, l)) voices.add(Voice(nm, l)) } }
            LangStore.entries = ArrayList(main.map { (l, v) -> LangEntry(v.first, l.toString(), v.second) })
            EasyVoiceLogger.loggingOn = logging
            arm.setUp(fakes, 4, engines.flatMap { pkg -> locs.flatMap { l -> names(pkg, l).map { pkg + "#" + l + "#" + it } } })
            var trace = StringBuilder()
            for ((app, l) in steps) {
                val own = if (app >= 0) apps[app][l] else null
                val (pkg, variant) = own ?: main.getValue(l)
                if (own != null) arm.loadApp(pkg, l, variant) else arm.load(pkg, l, variant, dedicated)
                val e = fakes.first { it.pkg == pkg }
                val want = if (variant == "*Default") e.defaultName(l) else variant
                val c = arm.current()
                val got = if (c == null || c.first != pkg) "(not on " + pkg + ")" else c.second?.pName ?: "(none)"
                trace.append("  " + (if (app < 0) "main" else "app" + app) + " " + l + " -> " + pkg + " " + variant + ": got " + got + (if (got != want) "  WRONG, want " + want else "") + "\n")
                if (arm is SvcNew) { loads++; if (own != null) appLoads++ }
                if (got != want) {
                    if (arm is SvcOld) { wrongOld++; if (dedicated && own == null) dedicatedWrongOld++ }
                    else { wrongNew++; if (firstNew == null) firstNew = "seed " + seed + " dedicated=" + dedicated + " logging=" + logging + "\n" + trace }
                }
            }
        }
    }
    println("per-app voice: " + loads + " loads (" + appLoads + " an app's own voice), not on the voice asked for: last commit " +
        wrongOld + " (" + dedicatedWrongOld + " of them a dedicated language's), working tree " + wrongNew)
    if (firstNew != null) println(firstNew)
    return wrongNew == 0L && wrongOld > 0L
}

fun main() {
    alternation()
    val perAppOk = perAppCheck()
    val n = (System.getenv("EV_CASES") ?: "200000").toInt()
    val s0 = (System.getenv("EV_SEED") ?: "0").toInt()
    var failed = false
    for ((label, uninstall, deaths) in listOf(Triple("engines alive, voices installed", false, false),
                                              Triple("an engine dies unnoticed mid-run", false, true),
                                              Triple("a voice is uninstalled mid-run", true, false))) {
        var cases = 0; var differ = 0; var differLogging = 0; var first: String? = null
        var cOld = 0L; var cNew = 0L; var mOld = 0L; var mNew = 0L; var lOld = 0L; var lNew = 0L
        // Logging on as well (2026-12-17): it took the old read, a voice-set
        // marshal per *Default switch, until the working tree's change.
        var cOldL = 0L; var cNewL = 0L; var mOldL = 0L; var mNewL = 0L; var lOldL = 0L; var lNewL = 0L
        // chunks whose client is left in another language than the one asked for
        // (2026-11-19: a voice gone from the engine since the scan is refused and
        // the language is loaded, where a stale voice list left it as it was)
        var wrongLangOld = 0L; var wrongLangNew = 0L
        fun wrongLang(sc: Scenario, lines: List<String>): Int {
            var n = 0
            for (line in lines) {
                val m = Regex("^chunk (\\d+) on \\S+ voice=\\S* params=([a-z]*)_").find(line) ?: continue
                val want = try { sc.targets[m.groupValues[1].toInt()].locale.isO3Language } catch (_: Exception) { "" }
                if (m.groupValues[2] != want) n++
            }
            return n
        }
        for (seed in s0 until s0 + n) {
            val sc = Scenario(seed.toLong(), uninstall, deaths)
            for (logging in listOf(false, true)) {
                EasyVoiceLogger.loggingOn = logging
                val a = run(sc, SvcOld()); val b = run(sc, SvcNew())
                cases++
                // Since 2026-11-19 a named voice comes from the scan's memory, not
                // from the engine's voice list: the working tree may ask the engine
                // less, never more.
                if (!logging) { cOld += a.calls; cNew += b.calls; mOld += a.marshals; mNew += b.marshals; lOld += a.langReads; lNew += b.langReads
                    wrongLangOld += wrongLang(sc, a.lines); wrongLangNew += wrongLang(sc, b.lines) }
                else { cOldL += a.calls; cNewL += b.calls; mOldL += a.marshals; mNewL += b.marshals; lOldL += a.langReads; lNewL += b.langReads }
                if (b.calls > a.calls || b.marshals > a.marshals) { differ++; if (first == null) first = "seed $seed logging=$logging: calls ${a.calls}/${b.calls}, marshals ${a.marshals}/${b.marshals}" }
                if (a.lines != b.lines) {
                    differ++; if (logging) differLogging++
                    if (first == null) first = "seed $seed logging=$logging\nOLD\n" + a.lines.joinToString("\n") + "\nNEW\n" + b.lines.joinToString("\n")
                }
            }
        }
        println("$label: cases $cases, differ $differ ($differLogging with logging on); logging off: binder calls $cOld -> $cNew, voice-set marshals $mOld -> $mNew, getLanguage reads $lOld -> $lNew" +
            ", chunks left in another language $wrongLangOld -> $wrongLangNew" +
            "; logging on: binder calls $cOldL -> $cNewL, voice-set marshals $mOldL -> $mNewL, getLanguage reads $lOldL -> $lNewL")
        if (!uninstall && !deaths) { if (differ != 0) { failed = true; println(first) } }
        else if (System.getenv("EV_TRACE") != null && first != null) println(first)
    }
    if (failed || !perAppOk) System.exit(1)
}

// The inbuilt Piper voices (2026-11-25): their engine name, which no engine of
// this harness has.
object PiperVoices {
    const val ENGINE = "com.sachinbaria.easyvoice.piper"
    const val ENGINE_NAME = "Piper"
}

// Which engine names are voices Easy Voice speaks itself (the app's
// InAppVoices.isInApp): Piper. No engine of this harness is one.
// STAND-IN, NOT THE APP'S FILE (2026-12-30): the real InAppVoices.kt is NOT executed by this harness. This object is
// what this harness's lifted code calls, and it is here so that code compiles. A stand-in carrying the real file's
// name is how a reader comes to believe the real file is covered - there were six of these on 2026-12-29 and eight on
// 2026-12-30, and nothing said so - so tools/ci/standins.sh now fails any harness that declares one without this line.
object InAppVoices {
    fun isInApp(pkg: String?): Boolean = pkg == PiperVoices.ENGINE
}
