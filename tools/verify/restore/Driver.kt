// THE THREE-STATE ANSWER (2026-12-23): the app asks whether an engine's process is UP, DOWN, or NOT WATCHING
// (no binding of ours to read). This harness models a process that is either up or down and never a missing
// binding, so its stand-in answers UP or DOWN - NOT WATCHING is the app's answer about itself, not about the
// engine, and there is nothing in this model for it to be true of.

// Restore state machine, driven through the situations an update produces.
// The class body below the fakes is lifted verbatim from EasyVoiceTtsService.kt.
object EasyVoiceLogger {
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
    // what getVoices() answers: null = no connection (AOSP runAction's errorResult)
    var voices: MutableSet<String>? = mutableSetOf("v")
    var language: java.util.Locale? = null
    var voice: Voice? = null
    init { built.add(this) }
    fun shutdown() { shut = true }
    fun stop() {}
    fun setAudioAttributes(a: Any?): Int = 0
}
// THE APP'S CACHED ISO3 READ, WITHOUT ITS CACHE (2026-12-23, CI health). IsoCodes.kt caches ICU's answer per
// Locale; the cache never changes the answer or the MissingResourceException it throws, so delegating to the
// JDK is the same function with the same behaviour, and this harness does not lift IsoCodes.kt.
fun java.util.Locale.cachedIso3Language(): String = getISO3Language()
object EngineFinder {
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
class FakeBinder { var isBinderAlive = true }
class FakeComponent(val pkg: String, val cls: String)
class FakeIntent(val component: FakeComponent)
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

class Svc {
    val enginePool = ArrayList<EngineWrapper>()
    var walkList = ArrayList<String>()
    var initializingIndex = 0
    // The service's onCreate sets it just before the startup walk; every scenario
    // but S23 models a service whose walk has begun.
    var initDone = true
    val engineServiceBinders = HashMap<String, FakeBinder>()
    val mainHandler = FakeHandler()
    val applicationContext = Any()
    val packageName = "com.sachinbaria.easyvoice"
    var forceAccessibilityFlag = false
    val accessibilitySpeech: Any? = null
    var speakingPkg: String? = null
    var retryOnEngineDeath: ((String) -> Boolean)? = null
    val syncLock = Object()
    var isStopped = false
    var destroyed = false
    val binds = ArrayList<String>()
    val unbinds = ArrayList<String>()
    val engineBinders = HashMap<String, Any>()
    fun bindEngineKeepAlive(pkg: String) { binds.add(pkg); engineBinders.putIfAbsent(pkg, Any()); engineComponents.putIfAbsent(pkg, FakeComponent(pkg, "Svc")) }
    // the engine-start bookkeeping (2026-12-03): what AMS answers a start --
    // "ok", "background" (IllegalStateException), "security", "missing" (null)
    val engineComponents = HashMap<String, FakeComponent>()
    val engineServicesStarted = HashSet<String>()
    val engineStartRefused = HashSet<String>()
    var startAnswer = "ok"
    val startCalls = ArrayList<String>()
    fun startService(i: FakeIntent): FakeComponent? {
        startCalls.add(i.component.pkg)
        when (startAnswer) {
            "background" -> throw IllegalStateException("Not allowed to start service: app is in background")
            "security" -> throw SecurityException("Not allowed to start service without permission")
            "missing" -> return null
        }
        return i.component
    }
    fun unbindEngineKeepAlive(pkg: String) { unbinds.add(pkg); engineBinders.remove(pkg); engineServiceBinders.remove(pkg) }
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
const val G = "com.google.android.tts"

fun main() {
    // S1: after an update the keep-alive answers first, then the first init fails.
    scenario {
        val s = fresh(); s.walkList = arrayListOf(G); s.startNextInitEngine()
        s.engineServiceBinders[G] = FakeBinder(); s.onEngineProcessBack(G)          // process up, init pending
        TextToSpeech.built[0].listener.onInit(TextToSpeech.ERROR)                    // first start fails
        val w = s.enginePool[0]
        check("S1 first start failed -> restored at once", TextToSpeech.built.size == 2, "clients=${TextToSpeech.built.size} state=${w.state}")
        TextToSpeech.built[1].listener.onInit(TextToSpeech.SUCCESS)
        check("S1 engine ready after its restore", w.state == 2)
        check("S1 the walk finished (startup scan ran)", s.scanned == 1)
    }
    // S2: a refresh fails with the process up; a language asks and the client is
    // refreshed again -- there is no budget any more (owner, 2026-12-23: one client,
    // and on anything happening it refreshes). What stays bounded is the storm:
    // nothing more while a refresh is in flight, and nothing at all once the engine
    // is ready. The old assertions counted the budget (one more, then an event gave
    // it back); that rule is gone, so what is asserted here is where a refresh
    // happens and where none does.
    scenario {
        val s = fresh(); s.walkList = arrayListOf(G); s.startNextInitEngine()
        s.engineServiceBinders[G] = FakeBinder(); s.onEngineProcessBack(G)
        TextToSpeech.built[0].listener.onInit(TextToSpeech.ERROR)                    // -> refresh #1
        TextToSpeech.built[1].listener.onInit(TextToSpeech.ERROR)                    // the refresh fails, process up
        val w = s.enginePool[0]
        check("S2 a failed refresh leaves it waiting", w.state == -1 && TextToSpeech.built.size == 2)
        s.recoverEngineNotReadyMain(G)                                               // a language needs it
        check("S2 a language refreshes the client again", TextToSpeech.built.size == 3,
            "clients=${TextToSpeech.built.size}")
        repeat(4) { s.recoverEngineNotReadyMain(G) }                                 // while that refresh is in flight
        check("S2 nothing more while a refresh is in flight", TextToSpeech.built.size == 3,
            "clients=${TextToSpeech.built.size}")
        TextToSpeech.built[2].listener.onInit(TextToSpeech.SUCCESS)
        check("S2 engine ready after its refresh", w.state == 2)
        repeat(5) { s.recoverEngineNotReadyMain(G) }                                 // once it is ready
        check("S2 no restore per utterance once it is ready", TextToSpeech.built.size == 3,
            "clients=${TextToSpeech.built.size}")
    }
    // S3: the engine is updated while we run: death, then its process comes back.
    scenario {
        val s = fresh(); s.walkList = arrayListOf(G); s.startNextInitEngine()
        s.engineServiceBinders[G] = FakeBinder(); s.onEngineProcessBack(G)
        TextToSpeech.built[0].listener.onInit(TextToSpeech.SUCCESS)
        val w = s.enginePool[0]
        s.engineServiceBinders.remove(G); s.onEngineProcessGone(G)                    // killed by the update
        check("S3 death marks it unusable", w.state == -1 && w.processGone)
        s.recoverEngineNotReadyMain(G)                                               // utterance while it is down
        check("S3 one quiet restore through the system while it is down", TextToSpeech.built.size == 2 && w.state == -1 && w.restoring,
            "clients=${TextToSpeech.built.size} state=${w.state}")
        TextToSpeech.built[1].listener.onInit(TextToSpeech.ERROR)                    // mid-install: it fails
        check("S3 then it waits for the process", TextToSpeech.built.size == 2 && w.processGone && !w.restoring)
        repeat(4) { s.recoverEngineNotReadyMain(G) }
        check("S3 no restore per utterance after that", TextToSpeech.built.size == 2)
        s.engineServiceBinders[G] = FakeBinder(); s.onEngineProcessBack(G)          // new version up
        check("S3 restored when it is back", TextToSpeech.built.size == 3)
        TextToSpeech.built[2].listener.onInit(TextToSpeech.SUCCESS)
        check("S3 engine ready", w.state == 2)
    }
    // S4: the first init never answers (30 s watchdog).
    scenario {
        val s = fresh(); s.walkList = arrayListOf(G); s.startNextInitEngine()
        s.engineServiceBinders[G] = FakeBinder(); s.onEngineProcessBack(G)
        s.mainHandler.fireAll()
        check("S4 a silent first start is restored", TextToSpeech.built.size == 2 && TextToSpeech.built[0].shut)
        check("S4 the walk finished", s.scanned == 1)
    }
    // S5: the first start fell back to another engine (mid-update) and was refused.
    scenario {
        val s = fresh(); s.walkList = arrayListOf(G); s.startNextInitEngine()
        s.engineServiceBinders[G] = FakeBinder(); s.onEngineProcessBack(G)
        EngineFinder.boundTo = "com.sachinbaria.easyvoice"
        TextToSpeech.built[0].listener.onInit(TextToSpeech.SUCCESS)
        EngineFinder.boundTo = null
        check("S5 refused fallback is restored", TextToSpeech.built.size == 2)
        TextToSpeech.built[1].listener.onInit(TextToSpeech.SUCCESS)
        check("S5 engine ready", s.enginePool[0].state == 2)
    }
    // S6: first start fails while the process is NOT up yet: wait, then restore once on its connect.
    scenario {
        val s = fresh(); s.walkList = arrayListOf(G); s.startNextInitEngine()
        TextToSpeech.built[0].listener.onInit(TextToSpeech.ERROR)
        check("S6 waits for the process", TextToSpeech.built.size == 1 && s.enginePool[0].processGone)
        s.engineServiceBinders[G] = FakeBinder(); s.onEngineProcessBack(G)
        check("S6 restored when it connects", TextToSpeech.built.size == 2)
    }
    // S7: two waves. Only the used engine starts; the other starts when it answers.
    val X = "com.other.tts"
    val Y = "com.third.tts"
    scenario {
        val s = fresh(); s.walkList = arrayListOf(X, G, Y); s.usedPkgs = setOf(G); s.startNextInitEngine()
        check("S7 only the used engine is built at first", TextToSpeech.built.size == 1 && TextToSpeech.built[0].pkg == G, "built=${TextToSpeech.built.map { it.pkg }}")
        check("S7 only the used engine is bound at first", s.binds == listOf(G), "binds=${s.binds}")
        check("S7 every engine is in the pool, the rest at state 0", s.enginePool.size == 3 && s.enginePool[0].state == 0 && s.enginePool[2].state == 0)
        s.engineServiceBinders[X] = FakeBinder()                                      // its process happens to be up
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
    // S10 (2026-11-11): the engine is updated and our keep-alive never sees its
    // process again (its bind parked while the package was frozen, or refused by
    // the phone maker). The package-replaced event restores it through the system.
    fun readyWithKeepAlive(s: Svc): Svc.EngineWrapper {
        s.walkList = arrayListOf(G); s.startNextInitEngine()
        s.engineServiceBinders[G] = FakeBinder(); s.onEngineProcessBack(G)
        TextToSpeech.built[0].listener.onInit(TextToSpeech.SUCCESS)
        return s.enginePool[0]
    }
    scenario {
        val s = fresh(); val w = readyWithKeepAlive(s)
        s.engineServiceBinders.remove(G); s.onEngineProcessGone(G)                    // killed by the update
        check("S10 death marks it unusable", w.state == -1 && w.processGone)
        s.enginePackageChanged(w, "replaced")                                        // install over; binding never back
        check("S10 package replaced -> restored through the system at once", TextToSpeech.built.size == 2 && w.state == 1,
            "clients=${TextToSpeech.built.size} state=${w.state}")
        TextToSpeech.built[1].listener.onInit(TextToSpeech.SUCCESS)
        check("S10 engine ready", w.state == 2 && !w.processGone)
        check("S10 keep-alive made again into the running process", s.unbinds.contains(G) && s.engineBinders.containsKey(G))
    }
    // S11 (2026-11-19): our binding still says the engine's process is down (its
    // bind parked by an update, no package event seen). The scan no longer
    // restores; Easy Voice being chosen in the system's settings does, through
    // the system at once, and asks for a scan.
    scenario {
        val s = fresh(); val w = readyWithKeepAlive(s)
        s.engineServiceBinders.remove(G); s.onEngineProcessGone(G)
        s.defaultEngine = G; s.defaultEngineSeen = G
        s.defaultEngine = s.packageName; s.onDefaultEngineChanged()                   // Settings wrote Easy Voice
        check("S11 Easy Voice chosen -> the dead engine restored through the system at once", TextToSpeech.built.size == 2 && w.state == 1,
            "clients=${TextToSpeech.built.size} state=${w.state}")
        check("S11 ... and the engines are scanned again", EngineFinder.scanAsks == 1 && EngineFinder.changeSeq.get() == 1L, "scans=${EngineFinder.scanAsks}")
        TextToSpeech.built[1].listener.onInit(TextToSpeech.SUCCESS)
        check("S11 engine ready", w.state == 2 && !w.processGone)
    }
    // S12: an ordinary death, the binding never back, no event at all: a language
    // asking is the event -- once, quietly, then it waits for events again.
    scenario {
        val s = fresh(); val w = readyWithKeepAlive(s)
        s.engineServiceBinders.remove(G); s.onEngineProcessGone(G)
        s.recoverEngineNotReadyMain(G)
        check("S12 one restore through the system, not waited for", TextToSpeech.built.size == 2 && w.state == -1 && w.restoring,
            "clients=${TextToSpeech.built.size} state=${w.state}")
        repeat(3) { s.recoverEngineNotReadyMain(G) }
        check("S12 nothing more while it is in flight", TextToSpeech.built.size == 2)
        TextToSpeech.built[1].listener.onInit(TextToSpeech.SUCCESS)
        check("S12 engine ready from the system's start", w.state == 2 && !w.processGone)
    }
    // S13: a refusal from a client that answers, and from one whose session went
    // away: BOTH refresh (owner, 2026-12-23 -- a sentence that did not speak is the
    // plainest evidence of a stale client; this used to answer "kept" for the first
    // one, and a client that answered every call and spoke nothing was never
    // refreshed). Both shapes refresh; the keep that remains in the app belongs to
    // setLanguage answering "not available" (setLanguageFailed), which prefetch's
    // patched run covers, not this one.
    scenario {
        val s = fresh(); val w = readyWithKeepAlive(s)
        val c = TextToSpeech.built[0]
        c.voices = mutableSetOf("v")
        s.speakRefused(w, c, "refused to speak")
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
    // S14 - "IS THE ENGINE'S PROCESS THERE?" IS ONE QUESTION AGAIN (2026-12-24). These three scenarios were WRITTEN
    // on 2026-12-23 to assert a three-state answer - UP, DOWN, NOT WATCHING - and the third state has since been
    // removed as the rubbish it was: it was a fact about us (we held no binding), not about the engine. So S14 is
    // REWRITTEN here, not discovered: with no binding of ours the process does not count as up, so the restore
    // waits and the binding is made; with a dead binder it waits; with a live one it builds a client.
    // S14b and S14c are unchanged - they were always about the two states that remain.
    scenario {
        val s = fresh(); s.walkList = arrayListOf(G); s.startNextInitEngine()
        TextToSpeech.built[0].listener.onInit(TextToSpeech.SUCCESS)                    // ready, no keep-alive connected
        val w = s.enginePool[0]
        val c = TextToSpeech.built[0]; c.voices = null                                // its session went away
        s.onLiveClientFailed(G, c)
        check("S14 no binding: the silent client is taken out of use", settled { w.state != 2 && c.shut }, "state=${w.state} shut=${c.shut}")
        check("S14 no binding: the binding is made", s.binds.contains(G), "binds=${s.binds}")
        check("S14 no binding: and the restore WAITS - nothing is built until the process reports itself",
            TextToSpeech.built.size == 1, "clients=${TextToSpeech.built.size} state=${w.state}")
        s.engineServiceBinders[G] = FakeBinder(); s.onEngineProcessBack(G)
        check("S14 the process reporting itself builds the client", TextToSpeech.built.size == 2,
            "clients=${TextToSpeech.built.size}")
        TextToSpeech.built[1].listener.onInit(TextToSpeech.SUCCESS)
        check("S14 engine ready on the new client", w.state == 2)
    }
    scenario {
        val s = fresh(); s.walkList = arrayListOf(G); s.startNextInitEngine()
        TextToSpeech.built[0].listener.onInit(TextToSpeech.SUCCESS)
        val w = s.enginePool[0]
        s.engineServiceBinders[G] = FakeBinder().also { it.isBinderAlive = false }    // DOWN: a binding, dead binder
        val c = TextToSpeech.built[0]; c.voices = null
        s.onLiveClientFailed(G, c)
        check("S14b DOWN: the silent client is taken out of use", settled { w.state != 2 && c.shut }, "state=${w.state} shut=${c.shut}")
        check("S14b DOWN: the restore WAITS - no client is built while the process is down",
            TextToSpeech.built.size == 1, "clients=${TextToSpeech.built.size}")
        s.engineServiceBinders[G] = FakeBinder(); s.onEngineProcessBack(G)            // the process comes back
        check("S14b DOWN: the process coming back builds the client", TextToSpeech.built.size == 2,
            "clients=${TextToSpeech.built.size}")
        TextToSpeech.built[1].listener.onInit(TextToSpeech.SUCCESS)
        check("S14b engine ready", w.state == 2)
    }
    scenario {
        val s = fresh(); s.walkList = arrayListOf(G); s.startNextInitEngine()
        TextToSpeech.built[0].listener.onInit(TextToSpeech.SUCCESS)
        val w = s.enginePool[0]
        s.engineServiceBinders[G] = FakeBinder()                                      // UP: alive binder
        val c = TextToSpeech.built[0]; c.voices = null
        s.onLiveClientFailed(G, c)
        check("S14c UP: the silent client is taken out of use", settled { w.state != 2 && c.shut }, "state=${w.state} shut=${c.shut}")
        check("S14c UP: the restore proceeds and builds a client", TextToSpeech.built.size == 2,
            "clients=${TextToSpeech.built.size}")
        TextToSpeech.built[1].listener.onInit(TextToSpeech.SUCCESS)
        check("S14c engine ready", w.state == 2)
    }
    // S15: a notification that leaves the preferred engine as it was
    // (recallScreenReader, Settings writing the same engine) is not a choice,
    // nor is choosing another engine.
    scenario {
        val s = fresh(); val w = readyWithKeepAlive(s)
        s.engineServiceBinders.remove(G); s.onEngineProcessGone(G)
        s.defaultEngine = s.packageName; s.defaultEngineSeen = s.packageName
        s.onDefaultEngineChanged()
        check("S15 Easy Voice again, unchanged -> nothing", TextToSpeech.built.size == 1 && EngineFinder.scanAsks == 0)
        s.defaultEngine = G; s.onDefaultEngineChanged()
        check("S15 another engine chosen -> nothing", TextToSpeech.built.size == 1 && EngineFinder.scanAsks == 0)
        s.defaultEngine = s.packageName; s.onDefaultEngineChanged()
        check("S15 Easy Voice chosen after it -> made ready", TextToSpeech.built.size == 2 && w.state == 1 && EngineFinder.scanAsks == 1,
            "clients=${TextToSpeech.built.size} scans=${EngineFinder.scanAsks}")
    }
    // S16: the choice itself started this process: the startup walk is still
    // building the engines' clients. One still starting is left alone; the change
    // is counted and handed to the one scan, which waits for the walk (that part
    // is EngineFinder's, proven by tools/verify/scansched), and the walk's end
    // asks again.
    scenario {
        val s = fresh(); s.walkList = arrayListOf(G); s.startNextInitEngine()        // first start in flight
        s.defaultEngineSeen = G; s.defaultEngine = s.packageName
        s.onDefaultEngineChanged()
        check("S16 an engine still starting is not restored", TextToSpeech.built.size == 1 && s.enginePool[0].state == 0)
        check("S16 the change is counted and handed to the one scan", EngineFinder.scanAsks == 1 && EngineFinder.changeSeq.get() == 1L,
            "scans=${EngineFinder.scanAsks}")
        TextToSpeech.built[0].listener.onInit(TextToSpeech.SUCCESS)
        check("S16 the walk's own scan runs when it ends", s.scanned == 1 && s.enginePool[0].state == 2)
    }
    // S17 (2026-11-21): a client is pending until its init arrives; the walk's
    // end asks the screen reader back; and a service destroyed while an engine
    // was still starting releases that client when its init comes, touches no
    // wrapper and starts nothing -- no second wave, no scan, no recall.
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
    // S17b (2026-12-23): a start that arrives before the walk holds every engine keeps
    // its reason, and the walk's end reports THAT rather than the moment. This is the line
    // a field report of "engines stop binding after an update" is settled from, so it has
    // to say the update, not "its engines are ready".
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
    // S18: a restore's client is pending too; destroyed before its init, the init
    // releases it and the wrapper is no longer restoring.
    scenario {
        val s = fresh(); val w = readyWithKeepAlive(s)
        s.engineServiceBinders.remove(G); s.onEngineProcessGone(G)
        s.enginePackageChanged(w, "replaced")
        val restoring = TextToSpeech.built.last()
        check("S18 the restore's client is pending", TextToSpeech.built.size == 2 && s.pendingClients.contains(restoring),
            "clients=${TextToSpeech.built.size}")
        s.destroyed = true
        restoring.listener.onInit(TextToSpeech.SUCCESS)
        check("S18 destroyed: its init releases it", restoring.shut && !w.restoring && s.pendingClients.isEmpty() && w.tts !== restoring)
    }
    // S19 (owner, 2026-12-03): an engine's service must outlive this process.
    // Every engine the keep-alive sees up is started as well, once; its process
    // dying forgets that, and the next connect starts it again.
    scenario {
        val s = fresh(); s.walkList = arrayListOf(G); s.startNextInitEngine()
        s.onKeepAliveConnected(G, FakeBinder())
        check("S19 the engine is started when the keep-alive sees it up", s.startCalls == listOf(G) && s.engineServicesStarted.contains(G),
            "starts=${s.startCalls}")
        s.onKeepAliveConnected(G, FakeBinder())
        check("S19 once per process: no second start", s.startCalls.size == 1, "starts=${s.startCalls}")
        s.onKeepAliveLost(G)
        check("S19 its process dying forgets the start", !s.engineServicesStarted.contains(G))
        s.onKeepAliveConnected(G, FakeBinder())
        check("S19 the next connect starts it again", s.startCalls.size == 2 && s.engineServicesStarted.contains(G), "starts=${s.startCalls}")
    }
    // S20: refused while the engine's app is in the background. Nothing asks
    // again until the next connect (the after-speak re-ask was removed on the
    // owner's word, 2026-12-03): the restore and process-back paths ask nothing.
    scenario {
        val s = fresh(); s.walkList = arrayListOf(G); s.startNextInitEngine()
        s.startAnswer = "background"
        s.onKeepAliveConnected(G, FakeBinder())
        check("S20 refused in the background: not counted as started", s.startCalls.size == 1 && !s.engineServicesStarted.contains(G))
        s.startAnswer = "ok"
        s.onEngineProcessBack(G); s.onEngineProcessGone(G); s.onEngineProcessBack(G)
        check("S20 nothing but a connect asks again", s.startCalls.size == 1, "starts=${s.startCalls}")
        s.onKeepAliveLost(G)
        s.onKeepAliveConnected(G, FakeBinder())
        check("S20 the next connect asks again, and starts it", s.startCalls.size == 2 && s.engineServicesStarted.contains(G),
            "starts=${s.startCalls}")
    }
    // S21: a start that can never work (a permission) is not asked again, not
    // even at a new connect; the engine's own update gives it one more ask.
    scenario {
        val s = fresh(); s.walkList = arrayListOf(G); s.startNextInitEngine()
        s.startAnswer = "security"
        s.onKeepAliveConnected(G, FakeBinder())
        s.onKeepAliveLost(G); s.onKeepAliveConnected(G, FakeBinder())
        check("S21 a refusal for good is not asked again", s.startCalls.size == 1 && s.engineStartRefused.contains(G), "starts=${s.startCalls}")
        s.startAnswer = "ok"
        s.enginePackageChanged(s.enginePool[0], "replaced")
        s.onKeepAliveConnected(G, FakeBinder())
        check("S21 the engine's update gives it another ask", s.startCalls.size == 2 && s.engineServicesStarted.contains(G), "starts=${s.startCalls}")
    }
    // S22: the engine's update (its process killed) ends its started state; the
    // next connect starts it again.
    scenario {
        val s = fresh(); s.walkList = arrayListOf(G); s.startNextInitEngine()
        s.onKeepAliveConnected(G, FakeBinder())
        s.enginePackageChanged(s.enginePool[0], "replaced")
        check("S22 the engine's update forgets the start", !s.engineServicesStarted.contains(G))
        s.onKeepAliveConnected(G, FakeBinder())
        check("S22 started again after the update", s.startCalls.size == 2 && s.engineServicesStarted.contains(G), "starts=${s.startCalls}")
    }
    // S23 (2026-12-15): AOSP's TextToSpeechService.onCreate loads the default
    // language inside our super.onCreate(), before the walk has built the pool.
    // A language asking for its engine then must not add it or restore it: the
    // walk builds that engine a moment later, and a restore made now lands in a
    // wrapper the walk throws away, its client never shut down.
    scenario {
        val s = fresh(); s.initDone = false
        s.recoverEngineNotReadyMain(G)
        check("S23 before the walk: nothing added to the pool", s.enginePool.isEmpty(), "pool=${s.enginePool.map { it.pkg }}")
        check("S23 before the walk: no client built, nothing bound", TextToSpeech.built.isEmpty() && s.binds.isEmpty(), "built=${TextToSpeech.built.map { it.pkg }} binds=${s.binds}")
        s.initDone = true; s.walkList = arrayListOf(G); s.startNextInitEngine()
        check("S23 the walk builds the engine once", TextToSpeech.built.size == 1 && s.enginePool.size == 1, "built=${TextToSpeech.built.size}")
    }
    // S24 (J-21, 2026-12-23): an init that never answers is TWO silences, and the
    // clock is the only signal the platform gives for either. The package manager
    // says which one it was.
    scenario {
        val s = fresh(); s.walkList = arrayListOf(G); s.startNextInitEngine()
        s.engineServiceBinders[G] = FakeBinder(); s.onEngineProcessBack(G)
        s.mainHandler.fireAll()                                                       // first start silent -> a restore
        s.mainHandler.fireAll()                                                       // the RESTORE's bound fires
        val w = s.enginePool[0]
        check("S24 installed and never connected: a timeout, and an event still restores it",
            w.state == -1 && !w.notInstalled && EasyVoiceLogger.lines.any { it.contains("installed and never connected") },
            "state=${w.state} notInstalled=${w.notInstalled}")
        s.engineServiceBinders[G] = FakeBinder(); s.onEngineProcessBack(G)
        check("S24 that engine is restored by the next event", TextToSpeech.built.size == 3, "clients=${TextToSpeech.built.size}")
    }
    scenario {
        val s = fresh(); s.walkList = arrayListOf(G); s.startNextInitEngine()
        s.engineServiceBinders[G] = FakeBinder(); s.onEngineProcessBack(G)
        s.mainHandler.fireAll()                                                       // first start silent -> a restore
        EngineFinder.gone.add(G)                                                      // uninstalled while it never answered
        s.mainHandler.fireAll()                                                       // the RESTORE's bound fires
        val w = s.enginePool[0]
        check("S24 not installed: said so, instead of 'no answer in 30 s'",
            w.notInstalled && EasyVoiceLogger.lines.any { it.contains("not installed any more") },
            "notInstalled=${w.notInstalled}")
        check("S24 not installed: the client is still given up, the wrapper still -1",
            TextToSpeech.built[1].shut && w.state == -1 && !w.restoring,
            "shut=${TextToSpeech.built[1].shut} state=${w.state}")
        repeat(3) { s.recoverEngineNotReadyMain(G); s.restoreEngineMain(G, "test") }
        check("S24 not installed: no later restore tries it", TextToSpeech.built.size == 2, "clients=${TextToSpeech.built.size}")
        s.enginePackageChanged(w, "replaced")                                         // an event: it is back
        check("S24 an install event clears it and restores", !w.notInstalled && TextToSpeech.built.size == 3,
            "clients=${TextToSpeech.built.size}")
        TextToSpeech.built[2].listener.onInit(TextToSpeech.SUCCESS)
        check("S24 and that restore works", w.state == 2, "state=${w.state}")
    }
    // S25 (J-21): the time a restore's init takes is logged, so the 30 s can be
    // measured instead of guessed.
    scenario {
        val s = fresh(); s.walkList = arrayListOf(G); s.startNextInitEngine()
        s.engineServiceBinders[G] = FakeBinder(); s.onEngineProcessBack(G)
        s.mainHandler.fireAll()                                                       // first start silent -> a restore
        SystemClock.now = 1200
        TextToSpeech.built[1].listener.onInit(TextToSpeech.SUCCESS)
        check("S25 the restore logs how long its init took",
            EasyVoiceLogger.lines.any { it.contains("answered after 1200 ms") }, "lines=${EasyVoiceLogger.lines}")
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
object InAppVoices {
    fun isInApp(pkg: String?): Boolean = pkg == PiperVoices.ENGINE
    fun hasVoices(ctx: Any?, pkg: String): Boolean = when (pkg) {
        PiperVoices.ENGINE -> PiperVoices.installed(ctx).isNotEmpty()
        else -> false
    }
}
