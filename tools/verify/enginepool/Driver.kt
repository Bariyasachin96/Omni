// See run.sh. The REAL pool declaration and the REAL functions that read it are
// lifted out of EasyVoiceTtsService.kt by gen.py; this driver runs them under
// real threads against a writer that grows and rebuilds the pool the way the
// service does (initAllEngines clears and refills on the main looper,
// onScanFinished appends, both while binder and synthesis threads read it).
//
// WHAT IS MEASURED, and it is the finding's own sentence: an utterance speaks
// into an engine that has not answered and nothing says so. A reader that sees a
// half-published pool either gets the exception the app swallows as
// "not settling" or answers "not here" about an engine that is here.
@file:Suppress("UNUSED_PARAMETER", "unused", "SENSELESS_COMPARISON")
import java.util.concurrent.atomic.AtomicInteger

object Looper { val main = ThreadLocal.withInitial { false }; fun getMainLooper() = this; val isCurrentThread get() = main.get() }
object SystemClock { fun uptimeMillis() = System.nanoTime() / 1_000_000 }
fun iso3OfCode(s: String) = s
object LangStore { fun engineFor(lang: String, mode: Int) = "engine0" }
// STAND-IN, NOT THE APP'S FILE (2026-12-30): the real InAppVoices.kt is NOT executed by this harness. This object is
// what this harness's lifted code calls, and it is here so that code compiles. A stand-in carrying the real file's
// name is how a reader comes to believe the real file is covered - there were six of these on 2026-12-29 and eight on
// 2026-12-30, and nothing said so - so tools/ci/standins.sh now fails any harness that declares one without this line.
object InAppVoices {
    fun isInApp(pkg: String) = false
    fun hasVoices(ctx: Any?, pkg: String) = true
}
class EngineWrapper(raw: String) {
    val rawPkg = raw
    val pkg = raw.replace("-", "").replace("_", "")
    @Volatile var state = 0
}
class Flag { @Volatile var v = false }
class Svc {
    val mayAwaitEngine = ThreadLocal<Boolean>()
    val modeInt = 4
    val syncLock = Object()
    @Volatile var isStopped = false
    @Volatile var isFlushed = false
    @Volatile var synthesisGeneration = 0
    @Volatile var destroyed = false
    @Volatile var engineEventsTicks = 0L
//LIFTED//
}

// A NULL ELEMENT IS ONLY OBSERVABLE THROUGH A NULLABLE VIEW: Kotlin's own
// List<EngineWrapper> get() is declared non-null, so reading it there would hide
// the very thing this measures.
fun rawAt(pool: MutableList<EngineWrapper>, i: Int): Any? = (pool as java.util.List<Any?>)[i]

fun main(args: Array<String>) {
    val rounds = args.getOrNull(0)?.toInt() ?: 200_000
    var failures = 0
    fun report(name: String, n: Int) { println("  $name: $n"); if (n != 0) failures++ }

    // ---- PHASE A: the pool GROWS while it is read (onScanFinished, a restore).
    // engine0 is in the pool before any reader starts and is never removed, and
    // it is starting (state 0) the whole time, so every answer must be "yes".
    run {
        val svc = Svc()
        val engine0 = EngineWrapper("engine0").also { it.state = 0 }
        svc.enginePool.add(engine0)
        val stop = Flag()
        val wrongStarting = AtomicInteger()
        val wrongUsable = AtomicInteger()
        val torn = AtomicInteger()
        val threw = AtomicInteger()
        val appThrew = AtomicInteger()
        val readers = (1..8).map {
            Thread {
                while (!stop.v) {
                    try { if (!svc.engineIsStarting("engine0")) wrongStarting.incrementAndGet() }
                    catch (ex: Throwable) { appThrew.incrementAndGet() }
                    try { if (!svc.appEngineUsable("engine0")) wrongUsable.incrementAndGet() }
                    catch (ex: Throwable) { appThrew.incrementAndGet() }
                    try {
                        // the app's own index loop, with its catch taken off
                        var i = 0
                        while (i < svc.enginePool.size) { if (rawAt(svc.enginePool, i) == null) torn.incrementAndGet(); i++ }
                    } catch (ex: Throwable) { threw.incrementAndGet() }
                }
            }.also { it.isDaemon = true; it.start() }
        }
        val writer = Thread {
            for (i in 1..rounds) { val w = EngineWrapper("grow$i"); svc.enginePool.add(w); w.state = 2 }
            stop.v = true
        }
        writer.start(); writer.join()
        readers.forEach { it.join(5000) }
        println("A. the pool grows while four readers ask about an engine that is in it and starting")
        report("answers 'not starting' about an engine that is starting", wrongStarting.get())
        report("answers 'not usable' about an engine that is usable", wrongUsable.get())
        report("index loops that read a null out of the pool", torn.get())
        report("index loops that threw (the app's catch turns this into 'not settling')", threw.get())
        report("the app's own lookups that threw out of the pool", appThrew.get())
    }

    // ---- PHASE B: the pool is REBUILT while it is read (initAllEngines clears
    // and refills on the main looper). A reader may legitimately see it empty for
    // an instant, so a "no" is only counted when the writer was NOT rebuilding
    // (the sequence number did not move during the call and is even), and the
    // iteration itself must never throw or hand out a null.
    run {
        val svc = Svc()
        val base = (0 until 8).map { EngineWrapper("b$it").also { w -> w.state = 0 } }
        svc.enginePool.addAll(base)
        val seq = AtomicInteger(0)
        val stop = Flag()
        val wrong = AtomicInteger()
        val torn = AtomicInteger()
        val threw = AtomicInteger()
        val appThrew = AtomicInteger()
        val readers = (1..8).map {
            Thread {
                while (!stop.v) {
                    val s0 = seq.get()
                    try {
                        val answer = svc.engineIsStarting("b0")
                        val s1 = seq.get()
                        if (!answer && s0 == s1 && s0 % 2 == 0) wrong.incrementAndGet()
                    } catch (ex: Throwable) { appThrew.incrementAndGet() }
                    try {
                        for (w in svc.enginePool) if ((w as Any?) == null) torn.incrementAndGet()
                    } catch (ex: Throwable) { threw.incrementAndGet() }
                }
            }.also { it.isDaemon = true; it.start() }
        }
        val writer = Thread {
            for (i in 0 until rounds / 10) {
                seq.incrementAndGet()               // odd: rebuilding
                svc.enginePool.clear()
                svc.enginePool.addAll(base)
                seq.incrementAndGet()               // even: settled
            }
            stop.v = true
        }
        writer.start(); writer.join()
        readers.forEach { it.join(5000) }
        println("B. the pool is cleared and refilled while four readers ask about an engine that is in it")
        report("answers 'not starting' while the pool was settled", wrong.get())
        report("iterations that read a null out of the pool", torn.get())
        report("iterations that threw", threw.get())
        report("the app's own lookup threw out of the pool", appThrew.get())
    }

    println(if (failures == 0) "PASS" else "FAIL")
    if (failures != 0) kotlin.system.exitProcess(1)
}

// THE LOGGER, with the app's own signatures (2026-12-25): the lifted lookups write lines.
object EasyVoiceLogger {
    const val TAG = "EasyVoice"
    fun debug(tag: String, msg: () -> String) {}
    fun info(tag: String, msg: String) {}
    fun error(tag: String, msg: String) {}
    fun errorWithStack(tag: String, msg: String, e: Throwable) {}
    fun shape(text: CharSequence?): String = ""
}
