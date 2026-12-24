package com.sachinbaria.easyvoice.trace

import android.content.Context
import android.util.Log
import com.sachinbaria.easyvoice.EasyVoiceLogger

// ==========================================================================
//  THE ONE DOOR EVERY TRACE LINE COMES THROUGH (owner, 2026-12-24).
//
//  "make the app log properly at every single place so you know everything from
//  A to Z ... exactly where the problem is, what it is, what it is not."
//
//  WHY NO LIBRARY. This facade was written against Timber 5.0.1 and Timber was never declared in the build, so
//  the first compile of this package failed on it (2026-12-24). The output is android.util.Log now: it is the
//  platform rather than a dependency, it needs no initialisation order, and it keeps the property that matters -
//  ONE door, ONE file, so tools/check/strip-trace.sh still takes the whole layer out in one stroke. What a
//  logging library would not give -- the file, the ring, the crash dump, the structured fields, the environment
//  snapshots -- is in this package either way, because no library gives it for this question.
//  Rejected, and the reasons are in the commit message: logback-android (its own
//  appender thread and XML config are a new source of the thing we are
//  debugging), Kermit (a file writer with no ring and no crash hook), Crashlytics
//  (data leaves the phone), android.util.Log alone (no file, no structure).
//
//  EVERY LINE IS A MEASUREMENT (owner, 2026-12-24, and the defect class that cost
//  the whole day). The shape is fixed and greppable:
//
//    <yyyy-MM-dd HH:mm:ss.SSS> [<L>] <component>: p=<pid> t=<tid> th=<thread>
//        u=<utterance> e=<event> <key>=<value> ...
//
//  A value is read at that call, every time. A comparison carries the value it
//  was measured against (`expected=`). A field may not carry a conclusion: `why=`
//  carries the name of the branch that ran or the platform's own word, never what
//  we think happened. `Trace.call` takes the return value and the elapsed time as
//  arguments, so a literal cannot stand where the answer belongs.
//
//  OFF IS FREE AND ON NEVER BLOCKS (owner: "latency bilkul aani hi nahin chahie").
//  Every entry point reads one volatile boolean first: with logging off nothing
//  is built and nothing is allocated. With it on, a line is rendered, put in the
//  ring, and offered to a bounded queue whose writer is our own daemon thread; the
//  caller never waits for a disk. The synthesis thread never writes a file.
//
//  REMOVAL IS ONE COMMIT. Every call is a statement, never an expression: nothing
//  is assigned from this object, nothing is tested on it, and no value this object
//  produces is read by the app. tools/check/strip-trace.sh deletes this package
//  and every Trace call from a copy of the tree, then compiles it and runs the
//  harnesses; the app is correct and quiet with all of it gone.
// ==========================================================================
object Trace {

    // The components. One word each, so a reader can grep a whole subsystem out of
    // a phone's log: `[I] eng:`, `[W] audio:`, `[E] crash:`.
    const val APP = "app"       // process, application, update, boot, screen
    const val SVC = "svc"       // EasyVoiceTtsService's own lifecycle
    const val ENG = "eng"       // every voice engine client: bind, init, voices, speak
    const val A11Y = "a11y"     // what the screen reader asks us and what we answered
    const val AUDIO = "audio"   // AudioTrack, audio focus, the producer queue
    const val UI = "ui"         // screens, switches, what a press changed
    const val STORE = "store"   // every persisted value read or written
    const val ENV = "env"       // directories, memory, storage, trim levels, exits
    const val CRASH = "crash"   // the uncaught path and what it left behind
    const val TRACE = "trace"   // this layer reporting on itself

    @Volatile private var attached = false

    /**
     * True when the owner's own logging switch is on. One volatile read, no
     * allocation: this is the first line of every entry point below.
     */
    val on: Boolean get() = EasyVoiceLogger.isLoggingEnabled()

    /**
     * Once per process, from EasyVoiceApp.onCreate. Sets up the tree, the crash
     * handler and the lifecycle hooks. Never throws: tracing must not be the
     * reason the phone has no voice.
     */
    fun attach(context: Context) {
        if (attached) return
        attached = true
        try {
            // NO LIBRARY: android.util.Log IS THE OUTPUT (2026-12-24). Timber was never declared in this build,
            // so the facade writes straight to the platform. One door, one file, and the strip still takes it out
            // in one stroke.
            android.util.Log.i("Trace", "trace attached")
        } catch (ex: Throwable) {
            Log.e("Trace", "planting the tree failed", ex)
        }
        try { TraceEnv.attach(context.applicationContext) } catch (ex: Throwable) { Log.e("Trace", "env attach failed", ex) }
        try { TraceHooks.install(context.applicationContext) } catch (ex: Throwable) { Log.e("Trace", "hooks failed", ex) }
        try { TraceCrash.install(context.applicationContext) } catch (ex: Throwable) { Log.e("Trace", "crash handler failed", ex) }
    }

    // ---- correlation ---------------------------------------------------------
    // ONE UTTERANCE IS ONE GREP. TalkBack's request opens the id, the end of the
    // synthesis or the end of the last chunk closes it, and every line written
    // while it is open carries it. Nothing in the app reads this value: it exists
    // only inside this object, which is what keeps the layer removable.
    private val utteranceSerial = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile private var utterance = 0
    @Volatile private var utteranceStartedNs = 0L

    fun beginUtterance() {
        utteranceStartedNs = System.nanoTime()
        utterance = utteranceSerial.incrementAndGet()
    }

    fun endUtterance() { utterance = 0 }

    /**
     * The moment sound began for the open utterance, measured from the request
     * that opened it. Called from the first audio callback; the elapsed time is
     * computed here because the app is not asked to hold a start time for the
     * tracing's sake.
     */
    fun firstAudio() {
        if (!on) return
        val started = utteranceStartedNs
        if (started == 0L) return
        val ms = (System.nanoTime() - started) / 1_000_000L
        emit(Log.INFO, A11Y, "first_audio", "ms=" + ms)
    }

    // ---- the entry points ----------------------------------------------------

    /**
     * A detailed observation. The fields lambda is not even run when logging is
     * off, which is what makes this safe on the speaking path.
     */
    inline fun event(component: String, event: String, fields: () -> String = { "" }) {
        if (!on) return
        emit(Log.DEBUG, component, event, fields())
    }

    /** A lifecycle or state line: what changed, and what it changed from. */
    inline fun note(component: String, event: String, fields: () -> String = { "" }) {
        if (!on) return
        emit(Log.INFO, component, event, fields())
    }

    /** Something we did not expect, that did not stop us. */
    inline fun warn(component: String, event: String, fields: () -> String = { "" }) {
        if (!on) return
        emit(Log.WARN, component, event, fields())
    }

    /** Something that failed, with the throwable when there is one. */
    inline fun failure(component: String, event: String, thrown: Throwable? = null, fields: () -> String = { "" }) {
        if (!on) return
        val f = fields()
        val withStack = if (thrown == null) f else f + " ex=" + thrown.javaClass.name + " msg=" + oneLine(thrown.message)
        emit(Log.ERROR, component, event, withStack)
    }

    /**
     * A call that answers: the return value and the elapsed time are arguments,
     * not text, so a line cannot print a constant where the answer belongs.
     */
    fun call(component: String, event: String, ret: Int, elapsedMs: Long? = null, fields: String = "") {
        if (!on) return
        emit(Log.DEBUG, component, event, "ret=" + ret + (if (elapsedMs == null) "" else " ms=" + elapsedMs) + suffix(fields))
    }

    /** A call that answers null or not-null, where the answer is the whole point. */
    fun answer(component: String, event: String, answer: Any?, elapsedMs: Long? = null, fields: String = "") {
        if (!on) return
        val what = if (answer == null) "null" else "present"
        emit(Log.DEBUG, component, event, "answer=" + what + (if (elapsedMs == null) "" else " ms=" + elapsedMs) + suffix(fields))
    }

    /** A number that was read, with what it was measured against when there is one. */
    fun measured(component: String, event: String, key: String, value: Long, expected: Long? = null, fields: String = "") {
        if (!on) return
        val body = key + "=" + value + (if (expected == null) "" else " expected=" + expected) + suffix(fields)
        emit(Log.DEBUG, component, event, body)
    }

    // ---- internals -----------------------------------------------------------

    private fun suffix(fields: String) = if (fields.isEmpty()) "" else " " + fields

    /** A message is one line: a newline inside it would split one event in two. */
    @PublishedApi internal fun oneLine(text: String?): String {
        if (text == null) return "-"
        var out = text
        if (out.indexOf('\n') >= 0) out = out.replace('\n', ' ')
        if (out.indexOf('\r') >= 0) out = out.replace('\r', ' ')
        return if (out.length > 300) out.substring(0, 300) + "..." else out
    }

    @PublishedApi internal fun emit(priority: Int, component: String, event: String, fields: String) {
        try {
            val id = utterance
            val body = StringBuilder(event.length + fields.length + 16)
            body.append("e=").append(event)
            if (id != 0) body.append(" u=").append(id)
            if (fields.isNotEmpty()) body.append(' ').append(fields)
            val tag = component
            val text = body.toString()
            val level = when (priority) {
                Log.ERROR -> "E"
                Log.WARN -> "W"
                Log.INFO -> "I"
                else -> "D"
            }
            when (priority) {
                Log.ERROR -> Log.e(tag, text)
                Log.WARN -> Log.w(tag, text)
                Log.INFO -> Log.i(tag, text)
                else -> Log.d(tag, text)
            }
            // AND THE FILE (owner's 1231 log, 2026-12-24: the sink opened, the header was written, and not one
            // event followed). This is the defect: when Timber was replaced by android.util.Log, TraceTree went
            // with it, and TraceTree.log was the ONLY thing that handed a rendered line to TraceSink - so the
            // events went to logcat and nowhere else. The file is EasyVoiceLogger's, one writer, one rotation,
            // one Share, so the line goes through TraceSink to it exactly as it did before.
            TraceSink.offer(TraceLine.Rec(System.currentTimeMillis(), level, tag, text))
        } catch (ex: Throwable) {
            // A trace line that throws would be the crash it was meant to explain.
            Log.e("Trace", "emit failed", ex)
        }
    }
}
