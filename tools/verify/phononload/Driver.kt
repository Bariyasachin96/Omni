// PHONON'S LIBRARY LOAD, ASKED WHAT HAPPENS WHEN IT IS NOT THERE (2026-12-31).
//
// libptts_ffi.so ships in the APK for arm64-v8a and armeabi-v7a only, and the 32-bit build has never been run on a
// phone. If loading it throws on such a phone, the process dies at the first tap on a Phonon voice - which is exactly
// the outcome main ruled out ("अगर वह चलने में नाकाम हो तो ऐप टूटे नहीं, सिर्फ़ Phonon उस फ़ोन पर उपलब्ध न दिखे").
//
// WHAT IS LIFTED (gen.py, from PhononTTS.kt): loaded, loadTried, library() and available() - the app's own code, the
// try/catch included. WHAT IS A STAND-IN: Native (the loader) and EasyVoiceLogger. The real JNA on a JVM throws
// UnsatisfiedLinkError because there is no ptts_ffi in java.library.path, which is one of the three shapes a phone
// produces; a stand-in can produce all three on demand, including a loader that answers null and one that throws an
// ExceptionInInitializerError, neither of which the real call can be made to do here.
//
// WHAT THIS DOES NOT PROVE: that the library loads on a phone (nobody has run it), and that the 32-bit build works. It
// proves that when either of those is false, the app says "Phonon is not available" instead of dying.

interface Lib

object Native {
    var attempts = 0
    var failWith: Throwable? = null
    var answer: Lib? = null
    fun load(name: String, cls: Class<*>): Lib? {
        attempts++
        failWith?.let { throw it }
        return answer
    }
}

object EasyVoiceLogger {
    const val TAG = "phononload"
    val errors = ArrayList<String>()
    fun error(tag: String, message: String) { errors.add(message) }
}

object Phonon {
//PHL//
}

var bad = 0
var cases = 0
fun check(what: String, ok: Boolean) { if (!ok) { println("FAIL " + what); bad++ } }

// THE LOAD IS ASKED THROUGH THIS, SO A BREAK THAT REMOVES THE CATCH FAILS BY NAME rather than taking the harness down
// with the exception it was supposed to catch: an uncaught UnsatisfiedLinkError in a case is the defect, and the line it
// prints has to say which case it was.
fun ask(what: String, f: () -> Lib?): Lib? = try { f() } catch (t: Throwable) {
    check(what + ": the load threw " + t.javaClass.simpleName + " instead of answering null", false)
    null
}

fun fresh() {
    Phonon.loaded = null
    Phonon.loadTried = false
    Native.attempts = 0
    Native.failWith = null
    Native.answer = null
    EasyVoiceLogger.errors.clear()
}

fun main() {
    // ---- 1. THE LIBRARY IS NOT IN THIS APK FOR THIS ABI: no throw, no engine, and the reason is written down ----
    run {
        fresh()
        Native.failWith = UnsatisfiedLinkError("no ptts_ffi in java.library.path")
        val lib = ask("missing") { Phonon.library() }
        cases++
        check("missing: the load answered null rather than throwing", lib == null)
        check("missing: Phonon is not offered", !Phonon.available())
        check("missing: the loader was asked once", Native.attempts == 1)
        check("missing: the failure was said out loud", EasyVoiceLogger.errors.size == 1)
    }

    // ---- 2. AND IT IS NOT ASKED AGAIN: a device without Phonon pays for it once, not once per tap ----
    run {
        // the state from case 1 is exactly what a second tap meets
        val lib = Phonon.library()
        cases++
        check("cached: still nothing", lib == null)
        check("cached: the loader was not asked a second time", Native.attempts == 1)
        check("cached: still not offered", !Phonon.available())
        check("cached: the loader was not asked by available() either", Native.attempts == 1)
    }

    // ---- 3. THE OTHER SHAPE A PHONE PRODUCES: the library is there and its own dependencies are not ----
    run {
        fresh()
        Native.failWith = ExceptionInInitializerError("libjnidispatch.so is missing")
        val lib = ask("broken") { Phonon.library() }
        cases++
        check("broken: an Error is caught, not just an Exception", lib == null)
        check("broken: Phonon is not offered", !Phonon.available())
        check("broken: the reason is written down", EasyVoiceLogger.errors.size == 1)
    }

    // ---- 4. AND WHEN IT LOADS, THE ANSWER IS YES - so a check that always says no cannot pass ----
    run {
        fresh()
        val real = object : Lib {}
        Native.answer = real
        val lib = Phonon.library()
        cases++
        check("loaded: the library is handed back", lib === real)
        check("loaded: Phonon is offered", Phonon.available())
        check("loaded: the loader was asked once", Native.attempts == 1)
        check("loaded: nothing was logged as a failure", EasyVoiceLogger.errors.isEmpty())
        // and the second ask is answered from the cache, not from the loader
        check("loaded: the second ask is the same instance", Phonon.library() === real)
        check("loaded: the loader was still asked once", Native.attempts == 1)
    }

    if (cases != 4) { println("FAIL the sweep ran " + cases + " cases, not 4"); bad++ }
    println("$cases cases")
    println("HARNESS VERDICT: " + (if (bad == 0) "PASS" else "FAIL") + " phononload cases=$cases wrong=$bad")
    kotlin.system.exitProcess(if (bad == 0) 0 else 1)
}
