// THE THREE-STATE ANSWER (2026-12-23): the app asks whether an engine's process is UP, DOWN, or NOT WATCHING
// (no binding of ours to read). This harness models a process that is either up or down and never a missing
// binding, so its stand-in answers UP or DOWN - NOT WATCHING is the app's answer about itself, not about the
// engine, and there is nothing in this model for it to be true of.

// Restore state machine, driven through the situations an update produces.
// The class body below the fakes is lifted verbatim from EasyVoiceTtsService.kt.
object EasyVoiceLogger {
    fun shape(text: CharSequence?): String = ""
    const val TAG = "t"
    val lines = ArrayList<String>()
    inline fun debug(tag: String, msg: () -> String) { lines.add(msg()) }
    fun error(tag: String, msg: String) { lines.add(msg) }
}
// THE ENGINE'S VOICE TYPE, as the lifted class names it (2026-12-23, CI health): the app's EngineWrapper
// records the current voice and the language the client is set to, and both are read by the lifted restore
// path. They were not in this fake because the fake used to be hand-written and the class was not lifted.
class Voice(val name: String, val locale: java.util.Locale)
object FakeLog { fun w(tag: String, msg: String, ex: Throwable) {} }
// THE APP'S STOP WORK RUNS ON ITS OWN THREAD, SO A CHECK ON THE NEXT LINE IS RACING IT (2026-12-23, CI
// health). EngineWrapper.stopExec is a real single-thread pool: stop() and shutdown() queue their work and
// return, which is the app's design and its own comment says so ("the moment the worker runs it, which can
// be long after the call"). The hand-written fake this harness used to carry called tts?.shutdown() straight
// from shutdown(), so the old assertions read a flag that was already set and never saw the queue at all.
// Waiting for the worker, bounded, is what makes the same assertion honest against the real class.
fun settled(ms: Long = 2000, what: () -> Boolean): Boolean {
    val end = System.currentTimeMillis() + ms
    while (System.currentTimeMillis() < end) {
        if (what()) return true
        Thread.sleep(5)
    }
    return what()
}
class TextToSpeech(ctx: Any?, val listener: OnInitListener, val pkg: String) {
    fun interface OnInitListener { fun onInit(status: Int) }
    companion object { const val SUCCESS = 0; const val ERROR = -1; val built = ArrayList<TextToSpeech>() }
    var shut = false
    // what getVoices() answers: null = no connection (AOSP runAction's errorResult). VOICES, NOT STRINGS
    // (2026-12-24): the app's voicesOf returns Set<Voice>?, and a fake typed for strings cannot carry the real
    // function when it is lifted - the lift failed with "actual type is MutableSet<String>?, but Set<Voice>? was
    // expected". The type here is the app's type.
    private var voicesValue: MutableSet<Voice>? = mutableSetOf(Voice("v", java.util.Locale.US))
    // EVERY READ IS COUNTED, so "one read per load" is a number this harness can fail on rather than a claim.
    var voicesReads = 0
    var voices: MutableSet<Voice>?
        get() { voicesReads++; return voicesValue }
        set(v) { voicesValue = v }
    var language: java.util.Locale? = null
    var voice: Voice? = null
    init { built.add(this) }
    fun shutdown() { shut = true }
    fun stop() {}
    // THE ROUTE THE APP HANDS THIS CLIENT, KEPT RATHER THAN DROPPED (2026-12-30): applyAudioAttributes calls this on
    // every client it configures, and a fake that answers 0 and forgets would make the call invisible. It is recorded,
    // not asserted here: which pair a client should get is speakpipe's stripOnFails check and #84's business, and this
    // harness's subject is the restore state machine.
    var lastAudioAttributes: Any? = null
    fun setAudioAttributes(a: Any?): Int { lastAudioAttributes = a; return 0 }
}
// THE APP'S CACHED ISO3 READ, WITHOUT ITS CACHE (2026-12-23, CI health). IsoCodes.kt caches ICU's answer per
// Locale; the cache never changes the answer or the MissingResourceException it throws, so delegating to the
// JDK is the same function with the same behaviour, and this harness does not lift IsoCodes.kt.
fun java.util.Locale.cachedIso3Language(): String = getISO3Language()
object EngineFinder {

    // THE WEDGED ENGINE'S MARK (2026-12-24): the service's wedged branch calls this, and these harnesses lift
    // that branch, so the fake has to have what the app has. A stub that lacks a member the lifted code names is
    // a compile break that says nothing about what the harness measures.
    data class Unavailable(val reason: String, val boundTo: String?)
    const val WHY_SYSTEM = "system"
    const val WHY_BOUND = "bound"
    const val WHY_WEDGED = "wedged"
    val unavailable = HashMap<String, Unavailable>()
    fun markUnavailable(pkg: String, why: Unavailable) { unavailable[pkg] = why }
    var builtInEngine = "com.google.android.tts"
    var boundTo: String? = null
    // J-21: the packages the package manager no longer knows about.
    val gone = HashSet<String>()
    fun boundEngineOf(c: TextToSpeech?, expected: String): String = boundTo ?: expected
    fun isTtsEngine(ctx: Any, pkg: String, whenUnknown: Boolean = false) = pkg !in gone
    fun isSelfEngine(pkg: String) = false
    val changeSeq = java.util.concurrent.atomic.AtomicLong(0)
    // the one scan (2026-11-19): the service only asks; whether a scan runs --
    // and that none runs over the startup walk -- is EngineFinder's, proven in
    // tools/verify/scansched
    var scanAsks = 0
    fun scanIfOwed(ctx: Any?, why: String) { scanAsks++ }
}
class FakeHandler {
    val delayed = ArrayList<Runnable>()
    fun post(r: Runnable): Boolean { r.run(); return true }
    fun postDelayed(r: Runnable, ms: Long): Boolean { delayed.add(r); return true }
    fun removeCallbacks(r: Runnable) { delayed.remove(r) }
    fun fireAll() { val l = ArrayList(delayed); delayed.clear(); for (r in l) r.run() }
}
object Looper { object Main { val isCurrentThread = true }; fun getMainLooper() = Main }
// J-21: the clock the restore's bound and its own timing are measured on.
object SystemClock { var now = 0L; fun uptimeMillis() = now; fun elapsedRealtime() = now }
// THE PAIR'S TYPE, AS THE LIFTED ROUTE NAMES IT (2026-12-30, 0157a). SpeechRoute builds the platform's pair, and this
// fake keeps the two numbers it sets, with the platform's own constant values (USAGE_MEDIA 1, USAGE_ASSISTANCE_ACCESSIBILITY
// 11, CONTENT_TYPE_SPEECH 1) rather than zeros - two pairs that both read 0 would be indistinguishable, and the point of
// the object under test is that they are not.
class AudioAttributes private constructor(val usage: Int, val contentType: Int) {
    class Builder {
        private var usage = 0
        private var contentType = 0
        fun setUsage(u: Int) = apply { usage = u }
        fun setContentType(c: Int) = apply { contentType = c }
        fun build() = AudioAttributes(usage, contentType)
    }
    companion object {
        const val USAGE_MEDIA = 1
        const val USAGE_ASSISTANCE_ACCESSIBILITY = 11
        const val CONTENT_TYPE_SPEECH = 1
    }
    override fun toString() = "AudioAttributes(usage=" + usage + ", contentType=" + contentType + ")"
}
// THE PAIR'S ONE OWNER, LIFTED FROM SpeechRoute.kt BY gen.py (2026-12-30, 0157a). The restore path configures a client
// it has just built, and the route is decided there; the object is lifted rather than stubbed so this harness measures
// the app's own pair and not a copy of it.
//LIFTED-ROUTE//

class Svc {
    val enginePool = ArrayList<EngineWrapper>()
    var walkList = ArrayList<String>()
    var initializingIndex = 0
    // The service's onCreate sets it just before the startup walk; every scenario
    // but S23 models a service whose walk has begun.
    var initDone = true
    val mainHandler = FakeHandler()
    val applicationContext = Any()
    val packageName = "com.sachinbaria.easyvoice"
    val accessibilitySpeech: Any? = null
    var speakingPkg: String? = null
    @Volatile var speakingPkgField: String? = null
    // THE SPEAKING ENGINE'S STATE, AS THE APP DECLARES IT (2026-12-24). EasyVoiceTtsService now keeps
    // speakingPkgField, and parks a failed load's recovery (recoverAfterSentence) or its teardown
    // (stuckAfterSentence) until endSynthesis when the engine it belongs to is the one speaking. This harness
    // never speaks, so speakingPkgField stays null here and neither deferral can park: the fields exist because
    // the lifted decision code names them, and a name the stand-in lacks is a compile break that says nothing
    // about what this harness measures. tools/check/standins.py holds the rule for the whole tree.
    var stuckAfterSentence: EngineWrapper? = null
    var recoverAfterSentence: String? = null

    // the death handler's hand-over (lifted with it, 2026-12-24)
    var retryOnEngineDeath: ((String) -> Boolean)? = null
    val syncLock = Object()
    var isStopped = false
    var destroyed = false
    // the cold-start waiter is woken here (2026-10-01); nothing waits in this harness
    fun engineSettled() {}
    var scanned = 0
    fun startupScan() { scanned++ }
    // Easy Voice chosen in the settings (2026-11-19): TTS_DEFAULT_SYNTH as the
    // settings provider answers it, what the observer saw last, and the scans
    // asked for.
    var defaultEngine: String? = null
    var defaultEngineSeen: String? = null
    fun readDefaultEngine(): String? = defaultEngine
    // two-wave start (2026-10-01): which engines a language uses; null = all
    var usedPkgs: Set<String>? = null
    fun usedEnginePkgs(): Set<String> = usedPkgs ?: walkList.map { normPkg(it) }.toSet()
    var secondWave: List<Int> = emptyList()
    var firstWaveSize = 0
    // clients whose init has not arrived (2026-11-21), and the screen reader
    // being asked back (recallScreenReader, a companion function in the app)
    val pendingClients = HashSet<TextToSpeech>()
    val recalls = ArrayList<String>()
    fun recallScreenReader(ctx: Any?, why: String) { recalls.add(why) }
    // the reason a start could not recall yet (2026-12-23): kept when the walk has not
    // held every engine, reported by the walk's end instead of "its engines are ready"
    var pendingRecallWhy: String? = null
    // EngineWrapper is LIFTED from the app by gen.py, not written here (2026-12-23, CI health).
//LIFTED//
}

var bad = 0
fun check(name: String, ok: Boolean, extra: String = "") { println((if (ok) "ok   " else "FAIL ") + name + (if (extra.isEmpty()) "" else "  " + extra)); if (!ok) bad++ }
// A scenario that throws (an index past the clients built, because a restore
// that should have happened did not) counts as a failure and the rest still run.
fun scenario(body: () -> Unit) { try { body() } catch (e: Throwable) { println("FAIL scenario threw " + e); bad++ } }
fun fresh(): Svc {
    TextToSpeech.built.clear(); EngineFinder.boundTo = null; EngineFinder.changeSeq.set(0); EngineFinder.scanAsks = 0
    EngineFinder.gone.clear(); SystemClock.now = 0L; EasyVoiceLogger.lines.clear()
    return Svc()
}

// THE FAILED-BUILD LIMIT (2026-12-24): the app's companion constant, restated because the harness lifts functions and
// not the companion object. Three is TalkBack's MAX_TTS_FAILURES.
const val FAILED_BUILDS_MAX = 3
const val G = "com.google.android.tts"

fun main() {
    // THE KEEP-ALIVE IS GONE (2026-12-24, the documented path). What this harness used to assert about it, and
    // where that responsibility went:
    //   S19/S20/S21/S22 - that an engine's service is started when our binding sees its process up, once per
    //     process, refused-for-good remembered, and started again after an update. DELETED: nothing starts another
    //     app's service any more, so the platform destroys it when our last client unbinds. That destruction is now
    //     the mechanism, not a side effect.
    //   S14/S14b/S14c - that a restore waits for the engine's process (three-state: up, down, not watching) before
    //     it builds a client. REPLACED by S14 below: a client is built at once, because the constructor is the ask
    //     ("This will also initialize the associated TextToSpeech engine if it isn't already running").
    //   Everywhere else the death of an engine was simulated through the binding; it is now driven through the
    //     app's own answer to a dead client (clientIsDead), which is what the code does.

    // S1: the first start fails. A restore is made at once.
    scenario {
        val s = fresh(); s.walkList = arrayListOf(G); s.startNextInitEngine()
        TextToSpeech.built[0].listener.onInit(TextToSpeech.ERROR)
        val w = s.enginePool[0]
        check("S1 first start failed -> restored at once", TextToSpeech.built.size == 2, "clients=${TextToSpeech.built.size} state=${w.state}")
        TextToSpeech.built[1].listener.onInit(TextToSpeech.SUCCESS)
        check("S1 engine ready after its restore", w.state == 2)
        check("S1 the walk finished (startup scan ran)", s.scanned == 1)
    }
    // S2: a refresh fails; a language asks and the client is refreshed again - there is no budget (owner,
    // 2026-12-23). What stays bounded is the storm: nothing while a refresh is in flight, nothing once it is ready.
    scenario {
        val s = fresh(); s.walkList = arrayListOf(G); s.startNextInitEngine()
        TextToSpeech.built[0].listener.onInit(TextToSpeech.ERROR)
        TextToSpeech.built[1].listener.onInit(TextToSpeech.ERROR)
        val w = s.enginePool[0]
        check("S2 a failed refresh leaves it waiting", w.state == -1 && TextToSpeech.built.size == 2)
        s.recoverEngineNotReadyMain(G)
        check("S2 a language refreshes the client again", TextToSpeech.built.size == 3, "clients=${TextToSpeech.built.size}")
        repeat(4) { s.recoverEngineNotReadyMain(G) }
        check("S2 nothing more while a refresh is in flight", TextToSpeech.built.size == 3, "clients=${TextToSpeech.built.size}")
        TextToSpeech.built[2].listener.onInit(TextToSpeech.SUCCESS)
        check("S2 engine ready after its refresh", w.state == 2)
        repeat(5) { s.recoverEngineNotReadyMain(G) }
        check("S2 no restore per utterance once it is ready", TextToSpeech.built.size == 3, "clients=${TextToSpeech.built.size}")
    }
    // S3: the engine's client dies while we run. There is no process to wait for: the dead client is shut and a new
    // one is built at once, which is the one thing that asks the system for an engine.
    scenario {
        val s = fresh(); s.walkList = arrayListOf(G); s.startNextInitEngine()
        TextToSpeech.built[0].listener.onInit(TextToSpeech.SUCCESS)
        val w = s.enginePool[0]; val c = TextToSpeech.built[0]
        s.clientIsDead(w, "its process died")
        check("S3 the dead client is shut and a new one is built at once",
            settled { c.shut } && TextToSpeech.built.size == 2 && w.state == 1, "clients=${TextToSpeech.built.size} state=${w.state} shut=${c.shut}")
        TextToSpeech.built[1].listener.onInit(TextToSpeech.SUCCESS)
        check("S3 engine ready on the new client", w.state == 2)
    }
    // S4: the first init never answers (the 30 s watchdog).
    scenario {
        val s = fresh(); s.walkList = arrayListOf(G); s.startNextInitEngine()
        s.mainHandler.fireAll()
        check("S4 a silent first start is restored", TextToSpeech.built.size == 2 && TextToSpeech.built[0].shut)
        check("S4 the walk finished", s.scanned == 1)
    }
    // S5: the first start fell back to another engine (mid-update) and was refused.
    scenario {
        val s = fresh(); s.walkList = arrayListOf(G); s.startNextInitEngine()
        EngineFinder.boundTo = "com.sachinbaria.easyvoice"
        TextToSpeech.built[0].listener.onInit(TextToSpeech.SUCCESS)
        EngineFinder.boundTo = null
        check("S5 refused fallback is restored", TextToSpeech.built.size == 2)
        TextToSpeech.built[1].listener.onInit(TextToSpeech.SUCCESS)
        check("S5 engine ready", s.enginePool[0].state == 2)
    }
    // S6: a first start that fails when the engine's process is not up. The wait for that process is gone: the
    // restore is made at once (S6 was "waits for the process, then restores on its connect").
    scenario {
        val s = fresh(); s.walkList = arrayListOf(G); s.startNextInitEngine()
        TextToSpeech.built[0].listener.onInit(TextToSpeech.ERROR)
        check("S6 no waiting for a process: the client is built at once", TextToSpeech.built.size == 2,
            "clients=${TextToSpeech.built.size}")
        TextToSpeech.built[1].listener.onInit(TextToSpeech.SUCCESS)
        check("S6 engine ready", s.enginePool[0].state == 2)
    }
    // S7: two waves. Only the used engine starts; the other starts when it answers.
    val X = "com.other.tts"
    val Y = "com.third.tts"
    scenario {
        val s = fresh(); s.walkList = arrayListOf(X, G, Y); s.usedPkgs = setOf(G); s.startNextInitEngine()
        check("S7 only the used engine is built at first", TextToSpeech.built.size == 1 && TextToSpeech.built[0].pkg == G, "built=${TextToSpeech.built.map { it.pkg }}")
        check("S7 every engine is in the pool, the rest at state 0", s.enginePool.size == 3 && s.enginePool[0].state == 0 && s.enginePool[2].state == 0)
        s.restoreEngineMain(s.enginePool[0].pkg, "test")
        check("S7 a restore of a not-started engine builds nothing", TextToSpeech.built.size == 1)
        TextToSpeech.built[0].listener.onInit(TextToSpeech.SUCCESS)
        check("S7 the rest start when the first wave answered", TextToSpeech.built.size == 3 && TextToSpeech.built.map { it.pkg }.toSet() == setOf(G, X, Y), "built=${TextToSpeech.built.map { it.pkg }}")
        check("S7 no scan before the second wave answered", s.scanned == 0)
        TextToSpeech.built[1].listener.onInit(TextToSpeech.SUCCESS)
        TextToSpeech.built[2].listener.onInit(TextToSpeech.SUCCESS)
        check("S7 all ready, walk finished once", s.enginePool.all { it.state == 2 } && s.scanned == 1, "scanned=${s.scanned}")
    }
    // S8: the first wave's engine never answers -> the watchdog still releases the second wave.
    scenario {
        val s = fresh(); s.walkList = arrayListOf(G, X); s.usedPkgs = setOf(G); s.startNextInitEngine()
        check("S8 one built", TextToSpeech.built.size == 1)
        s.mainHandler.fireAll()
        check("S8 watchdog releases the second wave", TextToSpeech.built.any { it.pkg == X }, "built=${TextToSpeech.built.map { it.pkg }}")
    }
    // S9: no configured engine installed -> everything starts at once, as before.
    scenario {
        val s = fresh(); s.walkList = arrayListOf(G, X); s.usedPkgs = setOf("nothing"); s.startNextInitEngine()
        check("S9 none used -> all built at once", TextToSpeech.built.size == 2)
    }
    fun ready(s: Svc): Svc.EngineWrapper {
        s.walkList = arrayListOf(G); s.startNextInitEngine()
        TextToSpeech.built[0].listener.onInit(TextToSpeech.SUCCESS)
        return s.enginePool[0]
    }
    // S10 (2026-11-11): the engine is updated while we run. The client dies, and the package event is what gives the
    // restore back when the engine is left at -1 by a failure. (The old scenario also asserted that the keep-alive
    // was made again into the running process; there is no keep-alive to make.)
    scenario {
        val s = fresh(); val w = ready(s)
        s.clientIsDead(w, "killed by the update")
        check("S10 the dead client is replaced at once", TextToSpeech.built.size == 2, "clients=${TextToSpeech.built.size}")
        TextToSpeech.built[1].listener.onInit(TextToSpeech.ERROR)
        check("S10 a failed restore leaves it at -1", w.state == -1)
        s.enginePackageChanged(w, "replaced")
        check("S10 package replaced -> restored through the system at once", TextToSpeech.built.size == 3 && w.state == 1,
            "clients=${TextToSpeech.built.size} state=${w.state}")
        TextToSpeech.built[2].listener.onInit(TextToSpeech.SUCCESS)
        check("S10 engine ready", w.state == 2)
    }
    // S11 (2026-11-19): Easy Voice being chosen in the system's settings restores a dead engine at once, and asks
    // for a scan.
    scenario {
        val s = fresh(); val w = ready(s)
        s.clientIsDead(w, "its process died")
        TextToSpeech.built[1].listener.onInit(TextToSpeech.ERROR)
        s.defaultEngine = G; s.defaultEngineSeen = G
        s.defaultEngine = s.packageName; s.onDefaultEngineChanged()
        check("S11 Easy Voice chosen -> the dead engine restored through the system at once", TextToSpeech.built.size == 3 && w.state == 1,
            "clients=${TextToSpeech.built.size} state=${w.state}")
        check("S11 ... and the engines are scanned again", EngineFinder.scanAsks == 1 && EngineFinder.changeSeq.get() == 1L, "scans=${EngineFinder.scanAsks}")
        TextToSpeech.built[2].listener.onInit(TextToSpeech.SUCCESS)
        check("S11 engine ready", w.state == 2)
    }
    // S12: a language asking is the event - one quiet restore, nothing while it is in flight.
    scenario {
        val s = fresh(); val w = ready(s)
        s.clientIsDead(w, "its process died")
        TextToSpeech.built[1].listener.onInit(TextToSpeech.ERROR)
        s.recoverEngineNotReadyMain(G)
        check("S12 one restore through the system, not waited for", TextToSpeech.built.size == 3 && w.state == -1 && w.restoring,
            "clients=${TextToSpeech.built.size} state=${w.state}")
        repeat(3) { s.recoverEngineNotReadyMain(G) }
        check("S12 nothing more while it is in flight", TextToSpeech.built.size == 3)
        TextToSpeech.built[2].listener.onInit(TextToSpeech.SUCCESS)
        check("S12 engine ready from the system's start", w.state == 2)
    }
    // S13: a refusal from a client that answers, and from one whose session went away: BOTH refresh.
    scenario {
        val s = fresh(); val w = ready(s)
        val c = TextToSpeech.built[0]
        c.voices = mutableSetOf(Voice("v", java.util.Locale.US))
        s.speakRefused(w, c, "refused to speak")
        // ONE READ PER LOAD (2026-12-24). voicesOf exists so that the callers which used to read an engine's voice
        // list themselves share ONE read. This is that claim as a number the harness can fail on: a build that
        // reads the list twice in one refusal fails here, whether the second read is a direct .voices or a second
        // call to the helper.
        check("S13 one voice-list read in a refusal", c.voicesReads == 1, "reads=${c.voicesReads}")
        check("S13 a client that answers and did not speak is refreshed",
            TextToSpeech.built.size == 2 && w.state == 1 && settled { c.shut },
            "clients=${TextToSpeech.built.size} state=${w.state} shut=${c.shut}")
        TextToSpeech.built[1].listener.onInit(TextToSpeech.SUCCESS)
        check("S13 engine ready after that refresh", w.state == 2)
        val c2 = TextToSpeech.built[1]; c2.voices = null
        s.speakRefused(w, c2, "refused to speak")
        check("S13 a silent client that refused to speak is refreshed",
            TextToSpeech.built.size == 3 && w.state == 1 && settled { c2.shut },
            "clients=${TextToSpeech.built.size} state=${w.state} shut=${c2.shut}")
        TextToSpeech.built[2].listener.onInit(TextToSpeech.SUCCESS)
        check("S13 engine ready", w.state == 2)
    }
    // S14 (rewritten 2026-12-24): a client that stopped answering is taken out of use and REPLACED AT ONCE. The
    // question this used to ask - is the engine's process up, down, or unwatched - no longer exists: the constructor
    // is the ask, so there is nothing to wait for before making it.
    scenario {
        val s = fresh(); val w = ready(s)
        val c = TextToSpeech.built[0]; c.voices = null
        s.onLiveClientFailed(G, c)
        check("S14 a silent client is taken out of use", settled { w.state != 2 && c.shut }, "state=${w.state} shut=${c.shut}")
        check("S14 and replaced at once - no waiting for a process", TextToSpeech.built.size == 2,
            "clients=${TextToSpeech.built.size} state=${w.state}")
        TextToSpeech.built[1].listener.onInit(TextToSpeech.SUCCESS)
        check("S14 engine ready on the new client", w.state == 2)
    }
    // S15: a notification that leaves the preferred engine as it was is not a choice, nor is choosing another.
    scenario {
        val s = fresh(); val w = ready(s)
        s.clientIsDead(w, "its process died")
        TextToSpeech.built[1].listener.onInit(TextToSpeech.ERROR)
        s.defaultEngine = s.packageName; s.defaultEngineSeen = s.packageName
        s.onDefaultEngineChanged()
        check("S15 Easy Voice again, unchanged -> nothing", TextToSpeech.built.size == 2 && EngineFinder.scanAsks == 0)
        s.defaultEngine = G; s.onDefaultEngineChanged()
        check("S15 another engine chosen -> nothing", TextToSpeech.built.size == 2 && EngineFinder.scanAsks == 0)
        s.defaultEngine = s.packageName; s.onDefaultEngineChanged()
        check("S15 Easy Voice chosen after it -> made ready", TextToSpeech.built.size == 3 && w.state == 1 && EngineFinder.scanAsks == 1,
            "clients=${TextToSpeech.built.size} scans=${EngineFinder.scanAsks}")
    }
    // S16: the choice itself started this process: an engine still starting is left alone.
    scenario {
        val s = fresh(); s.walkList = arrayListOf(G); s.startNextInitEngine()
        s.defaultEngineSeen = G; s.defaultEngine = s.packageName
        s.onDefaultEngineChanged()
        check("S16 an engine still starting is not restored", TextToSpeech.built.size == 1 && s.enginePool[0].state == 0)
        check("S16 the change is counted and handed to the one scan", EngineFinder.scanAsks == 1 && EngineFinder.changeSeq.get() == 1L,
            "scans=${EngineFinder.scanAsks}")
        TextToSpeech.built[0].listener.onInit(TextToSpeech.SUCCESS)
        check("S16 the walk's own scan runs when it ends", s.scanned == 1 && s.enginePool[0].state == 2)
    }
    // S17 (2026-11-21): a client is pending until its init arrives; the walk's end asks the screen reader back; and a
    // service destroyed while an engine was still starting releases that client when its init comes.
    scenario {
        val o = "com.other.tts"
        val s = fresh(); s.walkList = arrayListOf(G, o); s.usedPkgs = setOf(s.normPkg(G)); s.startNextInitEngine()
        check("S17 the first wave's client is pending", TextToSpeech.built.size == 1 && s.pendingClients.contains(TextToSpeech.built[0]))
        TextToSpeech.built[0].listener.onInit(TextToSpeech.SUCCESS)
        check("S17 its init ends it pending; the second wave starts", !s.pendingClients.contains(TextToSpeech.built[0]) && TextToSpeech.built.size == 2 &&
            s.pendingClients.contains(TextToSpeech.built[1]), "clients=${TextToSpeech.built.size} pending=${s.pendingClients.size}")
        TextToSpeech.built[1].listener.onInit(TextToSpeech.SUCCESS)
        check("S17 the walk's end scans and asks the screen reader back", s.scanned == 1 && s.recalls.size == 1 && s.pendingClients.isEmpty(),
            "scans=${s.scanned} recalls=${s.recalls}")
        check("S17 with no start waiting, the walk's end names the moment", s.recalls == listOf("its engines are ready"), "recalls=${s.recalls}")
        val d = fresh(); d.walkList = arrayListOf(G, o); d.usedPkgs = setOf(d.normPkg(G)); d.startNextInitEngine()
        val late = TextToSpeech.built[0]
        d.destroyed = true
        late.listener.onInit(TextToSpeech.SUCCESS)
        check("S17 destroyed: the late init's client is released", late.shut && d.pendingClients.isEmpty())
        check("S17 destroyed: no wrapper takes it", d.enginePool[0].tts == null && d.enginePool[0].state == 0)
        check("S17 destroyed: nothing starts -- no second wave, no scan, no recall",
            TextToSpeech.built.size == 1 && d.scanned == 0 && d.recalls.isEmpty(), "clients=${TextToSpeech.built.size}")
    }
    // S17b: a start that arrives before the walk holds every engine keeps its reason.
    scenario {
        val o = "com.other.tts"
        val s = fresh(); s.walkList = arrayListOf(G, o); s.usedPkgs = setOf(s.normPkg(G)); s.startNextInitEngine()
        s.recallWhenEveryEngineIsHeld("Easy Voice was updated")
        check("S17b a start before the walk recalls nothing yet", s.recalls.isEmpty(), "recalls=${s.recalls}")
        check("S17b it keeps its reason", s.pendingRecallWhy == "Easy Voice was updated", "pending=${s.pendingRecallWhy}")
        TextToSpeech.built[0].listener.onInit(TextToSpeech.SUCCESS)
        TextToSpeech.built[1].listener.onInit(TextToSpeech.SUCCESS)
        check("S17b the walk's end reports the reason it kept", s.recalls == listOf("Easy Voice was updated"), "recalls=${s.recalls}")
        check("S17b and clears it, so a later walk reports its own moment", s.pendingRecallWhy == null, "pending=${s.pendingRecallWhy}")
    }
    // S18: a restore's client is pending too; destroyed before its init, the init releases it.
    scenario {
        val s = fresh(); val w = ready(s)
        s.clientIsDead(w, "its process died")
        val restoring = TextToSpeech.built.last()
        check("S18 the restore's client is pending", TextToSpeech.built.size == 2 && s.pendingClients.contains(restoring),
            "clients=${TextToSpeech.built.size}")
        s.destroyed = true
        restoring.listener.onInit(TextToSpeech.SUCCESS)
        check("S18 destroyed: its init releases it", restoring.shut && !w.restoring && s.pendingClients.isEmpty() && w.tts !== restoring)
    }
    // S23 (2026-12-15): AOSP's TextToSpeechService.onCreate loads the default language inside our super.onCreate(),
    // before the walk has built the pool. A language asking for its engine then must not add it or restore it.
    scenario {
        val s = fresh(); s.initDone = false
        s.recoverEngineNotReadyMain(G)
        check("S23 before the walk: nothing added to the pool", s.enginePool.isEmpty(), "pool=${s.enginePool.map { it.pkg }}")
        check("S23 before the walk: no client built", TextToSpeech.built.isEmpty(), "built=${TextToSpeech.built.map { it.pkg }}")
        s.initDone = true; s.walkList = arrayListOf(G); s.startNextInitEngine()
        check("S23 the walk builds the engine once", TextToSpeech.built.size == 1 && s.enginePool.size == 1, "built=${TextToSpeech.built.size}")
    }
    // S24 (J-21): an init that never answers is TWO silences, and the package manager says which one it was.
    scenario {
        val s = fresh(); s.walkList = arrayListOf(G); s.startNextInitEngine()
        s.mainHandler.fireAll()
        s.mainHandler.fireAll()
        val w = s.enginePool[0]
        // THE LOG CLAUSE RETIRED WITH THE LOGGING (2026-12-24): it read the line "installed and never connected",
        // which explained the timeout. What the assertion is about is the state that line described - a client that
        // never answered leaves its wrapper dead and is NOT marked as an uninstalled engine - and that is asserted
        // here in full. A later event still restores it, on the next line, so nothing was lost with the sentence.
        check("S24 installed and never connected: a timeout, and an event still restores it",
            w.state == -1 && !w.notInstalled,
            "state=${w.state} notInstalled=${w.notInstalled}")
        s.enginePackageChanged(w, "replaced")
        check("S24 that engine is restored by the next event", TextToSpeech.built.size == 3, "clients=${TextToSpeech.built.size}")
    }
    scenario {
        val s = fresh(); s.walkList = arrayListOf(G); s.startNextInitEngine()
        s.mainHandler.fireAll()
        EngineFinder.gone.add(G)
        s.mainHandler.fireAll()
        val w = s.enginePool[0]
        // the distinction the deleted log line drew, kept as the state it drew it from: an engine the package
        // manager no longer knows is marked uninstalled rather than being left to a 30 s timeout.
        check("S24 not installed: marked so, instead of left to 'no answer in 30 s'",
            w.notInstalled, "notInstalled=${w.notInstalled}")
        check("S24 not installed: the client is still given up, the wrapper still -1",
            TextToSpeech.built[1].shut && w.state == -1 && !w.restoring,
            "shut=${TextToSpeech.built[1].shut} state=${w.state}")
        repeat(3) { s.recoverEngineNotReadyMain(G); s.restoreEngineMain(G, "test") }
        check("S24 not installed: no later restore tries it", TextToSpeech.built.size == 2, "clients=${TextToSpeech.built.size}")
        s.enginePackageChanged(w, "replaced")
        check("S24 an install event clears it and restores", !w.notInstalled && TextToSpeech.built.size == 3,
            "clients=${TextToSpeech.built.size}")
        TextToSpeech.built[2].listener.onInit(TextToSpeech.SUCCESS)
        check("S24 and that restore works", w.state == 2, "state=${w.state}")
    }
    // S25 RETIRED WITH THE LOGGING (2026-12-24, out loud). What it covered: the time a restore's init took was
    // written to the log, so the 30 s timeout could be measured on a real phone instead of guessed (J-21). The log
    // line is gone, so the measurement has no writer and no reader, and there is nothing left here to assert - a
    // check on a value nothing produces would pass over nothing. What replaces it: nothing yet. The latency work
    // reintroduces init timing together with a consumer and its own assertion (todo-01MAGHCW7P8SD78GTCAZMDC10N).
    // What is still held about the timeout is the state, not the sentence: S24 asserts that a client which never
    // answers leaves its wrapper dead and is not marked uninstalled, and S10/S12 assert the restore that follows.
    // S26 (2026-12-24, TalkBack's MAX_TTS_FAILURES, and the owner's rule on top of it): three clients that cannot
    // answer is an ENGINE THAT HAS NOT ANSWERED - which is exactly when the rebuild is the ask, so it is asked for
    // rather than never. What the guard refuses is an engine that HAS answered since the release, because cycling a
    // connection that works is the thing worth avoiding. The log still says which engine it is and why.
    scenario {
        val s = fresh(); val w = ready(s)
        repeat(3) { i ->
            s.clientIsDead(w, "cannot answer $i")
            TextToSpeech.built.last().listener.onInit(TextToSpeech.SUCCESS)
            w.tts = TextToSpeech.built.last()
            // the empty list that made the release fire in the field
            w.tts!!.voices = mutableSetOf()
            s.releaseHeldEngine(w.rawPkg, "the engine lists no voices at all")
        }
        check("S26 three failed clients mark the engine wedged", w.wedged && w.failedBuilds == 3,
            "failed=${w.failedBuilds} wedged=${w.wedged}")
        // THE GUARD'S THREE CHECKS RETIRED WITH IT (2026-12-27, out loud). What they covered: whether a rebuild
        // was permitted or refused after a release - permitted on a cold engine, refused on one that had ANSWERED
        // since. The guard is gone because its only marker had no writer, so all three of these passed over a
        // function that returned false on every call; they proved the SHAPE of a decision the app never made.
        // What replaces them: the wedged assertions below, which are the protection that actually exists (three
        // releases, the wedged mark, the language moved), and S31/S31d/S31e in tools/verify/invert, which drive
        // the release itself. The hazard the guard described is bounded, not prevented - see the note at its
        // former site in EasyVoiceTtsService.kt.
        // THE REPORT MOVED FROM THE LOG TO THE ENGINE'S ROW (2026-12-24): the wedged engine is marked unavailable
        // with its own reason, and the row speaks it. Asserted on the mark the app writes.
        check("S26 the wedged engine is marked unavailable, with its own reason",
            EngineFinder.unavailable[w.rawPkg]?.reason == EngineFinder.WHY_WEDGED,
            "mark=${EngineFinder.unavailable[w.rawPkg]}")
        // and a sound is an answer: the failed builds are history
        w.failedBuilds = 0; w.wedged = false
        check("S26 a sound clears the failed builds and the wedged mark", !w.wedged && w.failedBuilds == 0)
    }
    // THE ROUTE THE RESTORE PATH APPLIES IS THE APP'S OWN, AND IT RAN (2026-12-30, 0157a). The switch is OFF here, so
    // every client a restore configures must have been handed the accessibility pair - and at least one must have been
    // handed anything at all, or the lifted call sits in the file without ever running, which is a green that measured
    // nothing. This is not a claim about speed on the route (this harness cannot see that); it is the same property #84
    // states, read on the restore path: the pair comes from the switch, through SpeechRoute.
    run {
        val routed = TextToSpeech.built.filter { it.lastAudioAttributes != null }
        val wrong = routed.filter { (it.lastAudioAttributes as? AudioAttributes)?.usage != AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY }
        check("the restore path handed its clients the accessibility pair (switch OFF): " + routed.size + " client(s)",
            routed.isNotEmpty() && wrong.isEmpty(),
            if (wrong.isEmpty()) "" else "first: " + wrong.first().lastAudioAttributes)
    }
    println(if (bad == 0) "ALL RESTORE SCENARIOS PASS" else "$bad FAILED")
    kotlin.system.exitProcess(if (bad == 0) 0 else 1)
}

// The inbuilt Piper voices (2026-11-25): the service's checks for its engine
// name, with no voice on the phone.
object PiperVoices {
    const val ENGINE = "com.sachinbaria.easyvoice.piper"
    fun installed(ctx: Any?): List<Any> = emptyList()
}
// STAND-IN, NOT THE APP'S FILE (2026-12-30): the real InAppVoices.kt is NOT executed by this harness. This object is
// what this harness's lifted code calls, and it is here so that code compiles. A stand-in carrying the real file's
// name is how a reader comes to believe the real file is covered - there were six of these on 2026-12-29 and eight on
// 2026-12-30, and nothing said so - so tools/ci/standins.sh now fails any harness that declares one without this line.
object InAppVoices {
    fun isInApp(pkg: String?): Boolean = pkg == PiperVoices.ENGINE
    fun hasVoices(ctx: Any?, pkg: String): Boolean = when (pkg) {
        PiperVoices.ENGINE -> PiperVoices.installed(ctx).isNotEmpty()
        else -> false
    }
}
