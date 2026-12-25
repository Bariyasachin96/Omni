// See run.sh. The REAL two-thread session load of PiperEngine.load()'s split branch, lifted
// verbatim by gen.py, driven with a fake createSession.
@file:Suppress("UNUSED_PARAMETER", "unused")
import java.util.concurrent.atomic.AtomicInteger

class Config
class OrtSession(val name: String) {
    @Volatile var closed = false
    fun close() { closed = true }
}
class Loaded(val key: String, val config: Config, val single: OrtSession?, val enc: OrtSession?, val dec: OrtSession?, val split: Any?, val decoderKeepsMemory: Boolean)

// What the fake factory does, per file name: return a session, throw, or block until released.
object Factory {
    @Volatile var encoder: (() -> OrtSession)? = null
    @Volatile var decoder: (() -> OrtSession)? = null
    // THREAD-SAFE, BECAUSE THE THING IT RECORDS IS TWO-THREADED (2026-12-25). The lifted split branch creates
    // the encoder and the decoder session on two threads of a pool of two (PiperEngine's supplyAsync pair), and
    // both arrive here through createSession. A plain ArrayList.add from two threads loses an entry - measured on
    // this box at 291 to 346 losses in 20000 two-thread adds, about 1.5% - and check 1 reads made.size, so the
    // harness failed roughly one run in seventy with "1 both sessions made" while "1 the pair is returned" passed
    // in the same case. That pair of results is the tell: both sessions existed and were returned, and only the
    // recorder had lost one. It read on a runner as a red about the app. CopyOnWriteArrayList loses none of
    // 60000 adds across three runs of the same measurement, and every use here (add, size, filter, clear) is an
    // operation it carries.
    val made = java.util.concurrent.CopyOnWriteArrayList<OrtSession>()
    fun reset(e: () -> OrtSession, d: () -> OrtSession) { encoder = e; decoder = d; made.clear() }
}

fun speakingThreads(): Int = 1
fun createSession(file: String, threads: Int, keepWorkingMemory: Boolean = false): OrtSession {
    val f = if (file.contains("encoder")) Factory.encoder!! else Factory.decoder!!
    return f().also { Factory.made.add(it) }
}

// The lifted block, wrapped in the names it uses. Nothing inside is edited by hand.
fun loadSplit(key: String, config: Config, split: Any?, encoderFile: String, decoderFile: String): Loaded {
//LIFTED//
}

var failures = 0
var checks = 0
// THE FAILED CHECKS ARE NAMED, NOT JUST COUNTED (2026-12-25). This harness printed "FAIL (1)" as its last line and
// nothing else, so when it went red on the runner the annotation said "no HARNESS VERDICT line; its last line: FAIL (1)"
// and nobody could tell which of its nine checks had failed - the runner quotes one line and this file gave it the wrong
// one. The verdict now carries the names.
val failed = ArrayList<String>()
fun check(name: String, ok: Boolean) { checks++; if (!ok) { failures++; failed.add(name); println("FAIL " + name) } }

fun main() {
    // 1. BOTH SUCCEED: both sessions made, neither closed, the pair returned.
    run {
        val e = OrtSession("enc"); val d = OrtSession("dec")
        Factory.reset({ e }, { d })
        val got = loadSplit("v", Config(), Any(), "encoder.onnx", "decoder.onnx")
        check("1 both sessions made", Factory.made.size == 2)
        check("1 the pair is returned", got.enc === e && got.dec === d)
        check("1 nothing was closed", !e.closed && !d.closed)
    }
    // 2. THE ENCODER FAILS: its failure is the one thrown, and the decoder's session is closed.
    run {
        val d = OrtSession("dec")
        Factory.reset({ throw IllegalStateException("encoder") }, { d })
        var thrown: Throwable? = null
        try { loadSplit("v", Config(), Any(), "encoder.onnx", "decoder.onnx") } catch (ex: Throwable) { thrown = ex }
        check("2 the encoder's failure is thrown", thrown?.message == "encoder")
        check("2 the decoder's session was closed", d.closed)
    }
    // 3. THE DECODER FAILS: its failure is the one thrown, and the encoder's session is closed.
    run {
        val e = OrtSession("enc")
        Factory.reset({ e }, { throw IllegalStateException("decoder") })
        var thrown: Throwable? = null
        try { loadSplit("v", Config(), Any(), "encoder.onnx", "decoder.onnx") } catch (ex: Throwable) { thrown = ex }
        check("3 the decoder's failure is thrown", thrown?.message == "decoder")
        check("3 the encoder's session was closed", e.closed)
    }
    // 4. AN INTERRUPT WHILE IT WAITS: the caller is interrupted during the wait. Whatever it
    //    decides to do, no session may be left open and unowned: every session made is either
    //    closed or handed back in the result.
    run {
        val d = OrtSession("dec")
        val release = java.util.concurrent.CountDownLatch(1)
        Factory.reset({ release.await(); OrtSession("enc") }, { d })
        var result: Loaded? = null
        var thrown: Throwable? = null
        val caller = Thread {
            try { result = loadSplit("v", Config(), Any(), "encoder.onnx", "decoder.onnx") } catch (ex: Throwable) { thrown = ex }
        }
        caller.start()
        Thread.sleep(100)
        caller.interrupt()
        caller.join(500)
        release.countDown()
        caller.join(3000)
        check("4 the interrupted load ended", !caller.isAlive)
        val owned = listOfNotNull(result?.enc, result?.dec)
        val leaked = Factory.made.filter { !it.closed && owned.none { o -> o === it } }
        check("4 no session is left open and unowned after an interrupt", leaked.isEmpty())
    }
    if (failures == 0) {
        println("PASS")
        println("HARNESS VERDICT: PASS pipersplitload checks=$checks fails=0")
    } else {
        println("FAIL (" + failures + ")")
        // THE NAMES GO ON A CASES LINE, NOT IN A FIGURE SLOT (2026-12-25). 181 put them where the number goes
        // ("failed=1+both+sessions+made"), and a name is not a number: harness-run.sh compares a verdict's figures
        // against tools/ci/harness-baselines.tsv, refuses a value that is not digits, and so this harness could
        // never be a known state - red on every run whatever the app did, with the reason reading "failed is not
        // a number". The runner already carries a place for names: a HARNESS CASES: line, which it appends to the
        // annotation AFTER the baseline comparison and never parses as a figure. So: a verdict line carries
        // numbers, a cases line carries names, and a figure slot that holds a name is a figure nothing can compare.
        // Before the verdict, so the verdict stays the last line of a run.
        println("HARNESS CASES: pipersplitload " + failed.joinToString(",") { it.replace(" ", "+") })
        println("HARNESS VERDICT: FAIL pipersplitload checks=$checks fails=$failures")
        kotlin.system.exitProcess(1)
    }
}

// THE LOGGER, with the app's own signatures (2026-12-25): the lifted load writes a line.
object EasyVoiceLogger {
    const val TAG = "EasyVoice"
    fun debug(tag: String, msg: () -> String) {}
    fun info(tag: String, msg: String) {}
    fun error(tag: String, msg: String) {}
    fun errorWithStack(tag: String, msg: String, e: Throwable) {}
    fun shape(text: CharSequence?): String = ""
}
