// THE SERVICE'S STOP PATH (2026-12-30, 0162).
//
// onStop turns a person's Stop into engine calls. Nothing in tools/verify executed it: speakpipe drives the speak path
// and the interrupt, but the STOP itself - the generation it captures, which engine it stops, and what it hands that
// engine - had no check. The four sites in the app are onStop's two (the Piper chunk queued ahead, and the in-app
// speaker) and the speak path's two (after a hand-over, `if (isFlushed) InAppVoices.stop(..., orderOf(myGeneration))`);
// THIS HARNESS IS ONSTOP'S TWO, and the speak path's two are named as owed at the bottom rather than implied.
//
// WHAT IS LIFTED: onStop and orderOf, the app's own. WHAT IS STUBBED, and every stub is an input the driver sets: the
// chunk queue and the monitor, the state fields onStop reads and writes, the engine pool, and InAppVoices/PiperVoices.
// InAppVoices.stop is a RECORDER here - what it does with an order is 0161a's subject - so what this asserts is the
// ORDER THE SERVICE HANDED OUT and WHICH ENGINE IT HANDED IT TO.

object EasyVoiceLogger {
    const val TAG = "EasyVoice"
    fun debug(tag: String, msg: () -> String) { }
    fun error(tag: String, msg: String) { }
}

class Wrapper(val pkg: String, var state: Int = 2, var listenerSet: Boolean = true) {
    val stopped = ArrayList<Int>()
    fun stop(generation: Int) { stopped.add(generation) }
}

// WHAT THE SERVICE ASKED THE IN-APP ENGINE TO STOP, in order: (package, order).
// STAND-IN, NOT THE APP'S FILE (2026-12-30): the real InAppVoices.kt is NOT executed by this harness. This object is
// what this harness's lifted code calls, and it is here so that code compiles - what the harness asserts is the ORDER
// onStop hands out and which engine it hands it to, not what InAppVoices does with it. tools/ci/standins.sh fails any
// harness that declares one of these without this line.
object InAppVoices {
    val stops = ArrayList<Pair<String, Long>>()
    // THE NEXT UTTERANCE ARRIVING MID-STOP, as a switch the race case sets: the app's own field moves here, from a
    // call the service made, which is what a second utterance starting between the capture and a later site looks like.
    var bumpOnStop = false
    fun isInApp(pkg: String?): Boolean = pkg == PiperVoices.ENGINE
    fun stop(pkg: String, order: Long) {
        stops.add(Pair(pkg, order))
        if (bumpOnStop) { bumpOnStop = false; Svc.synthesisGeneration = 6 }
    }
}
object PiperVoices { val ENGINE = "com.sachinbaria.easyvoice.piper" }

object Svc {
    // ---- the state onStop reads and writes, all of it an input ----
    val chunkQueue = ArrayList<String>()
    val syncLock = java.lang.Object()
    var stoppedByClient = false
    var isStopped = false
    var isFlushed = false
    var speakingPkg: String? = null
    var synthesisGeneration = -1
    var piperAheadGeneration = -1
    var utteranceId = "utt"
    var instanceSerial = 1L
    var enginePool = ArrayList<Wrapper>()
//SVC//
}

var bad = 0
var cases = 0
fun check(what: String, ok: Boolean) { if (!ok) { println("FAIL " + what); bad++ } }
fun orderOf(g: Int): Long = (Svc.instanceSerial shl 32) or (g.toLong() and 0xffffffffL)

fun reset() {
    Svc.chunkQueue.clear(); Svc.stoppedByClient = false; Svc.isStopped = false; Svc.isFlushed = false
    Svc.speakingPkg = null; Svc.synthesisGeneration = -1
    Svc.piperAheadGeneration = -1; Svc.utteranceId = "utt"; Svc.instanceSerial = 1L
    Svc.enginePool = ArrayList()
    InAppVoices.stops.clear()
}

fun main() {
    // ---- 1. a native engine speaking, a Piper chunk queued ahead: both are this utterance's and both are stopped ----
    run {
        reset()
        Svc.speakingPkg = "com.example.tts"; Svc.synthesisGeneration = 5; Svc.piperAheadGeneration = 5
        val w = Wrapper("com.example.tts"); Svc.enginePool = arrayListOf(w)
        Svc.onStop()
        cases++
        // the Piper chunk queued ahead is stopped with the SAME captured generation, as an order
        check("a Piper chunk queued ahead is stopped with the utterance's order",
            InAppVoices.stops == listOf(Pair(PiperVoices.ENGINE, orderOf(5))))
        // and the native engine is handed the generation itself, not an order: different consumers, different space
        check("the native engine is handed the captured generation", w.stopped == listOf(5))
        // THE GENERATION IS NO LONGER REMEMBERED (2026-12-30, 0172): the owner had lastStoppedGeneration removed with the
        // counting, and what the app keeps now is one fact - the client itself stopped this utterance. The assertion is
        // inverted rather than retired: it fails if that record stops being written, and the engine's own captured
        // generation is proved on the line above.
        check("the stop is recorded as the client's own", Svc.stoppedByClient)
        check("the utterance is marked stopped and flushed", Svc.isStopped && Svc.isFlushed)
    }

    // ---- 2. an in-app speaker: its own engine is stopped, and the Piper-ahead rule does not double-stop it ----
    run {
        reset()
        Svc.speakingPkg = PiperVoices.ENGINE; Svc.synthesisGeneration = 5; Svc.piperAheadGeneration = 5
        Svc.onStop()
        cases++
        check("an in-app speaker's engine is stopped exactly once, with its order",
            InAppVoices.stops == listOf(Pair(PiperVoices.ENGINE, orderOf(5))))
    }

    // ---- 3. nothing speaking: no engine call, but the state still moves ----
    run {
        reset()
        Svc.synthesisGeneration = 5
        Svc.onStop()
        cases++
        check("nothing speaking means no engine is stopped", InAppVoices.stops.isEmpty())
        check("nothing speaking still marks the utterance stopped, and the stop is the client's own",
            Svc.isStopped && Svc.stoppedByClient)
    }

    // ---- 4. THE RACE: the next utterance's generation arrives while the stop is being handed out ----
    // onStop captures the generation under the lock and then makes its calls. If a later site re-reads the field, the
    // stop meant for generation 5 ends generation 6's sound instead - a Stop button that silences the wrong sentence.
    // Here the next utterance starts from inside the first stop call, which is the narrowest form of the race this
    // harness can produce; the same race against the SPEAK PATH's two sites is owed and named at the bottom.
    run {
        reset()
        Svc.speakingPkg = "com.example.tts"; Svc.synthesisGeneration = 5; Svc.piperAheadGeneration = 5
        val w = Wrapper("com.example.tts"); Svc.enginePool = arrayListOf(w)
        InAppVoices.bumpOnStop = true
        Svc.onStop()
        cases++
        check("the next utterance arrived during the stop", Svc.synthesisGeneration == 6)
        check("the in-app stop handed out the CAPTURED order", InAppVoices.stops == listOf(Pair(PiperVoices.ENGINE, orderOf(5))))
        check("the native engine was handed the CAPTURED generation, not the one that arrived after it", w.stopped == listOf(5))
        check("and no stop generation is remembered: the client's own stop is the record, and the new utterance's generation is untouched",
            Svc.stoppedByClient && Svc.synthesisGeneration == 6)
    }

    // OWED, NAMED RATHER THAN IMPLIED: the speak path's two sites (EasyVoiceTtsService.kt `if (isFlushed)
    // InAppVoices.stop(voice.engine, orderOf(myGeneration))` and its Piper twin) are NOT covered here. They live inside
    // the speak pipeline's closures, which speakpipe already drives end to end; what is missing is a figure there that
    // names the generation those two sites pass, and that belongs to speakpipe, not to this harness.
    println("$cases cases: native speaker with a Piper chunk ahead, in-app speaker, nothing speaking, the generation race")
    println("HARNESS VERDICT: " + (if (bad == 0) "PASS" else "FAIL") + " stoppath cases=$cases wrong=$bad")
    kotlin.system.exitProcess(if (bad == 0) 0 else 1)
}
