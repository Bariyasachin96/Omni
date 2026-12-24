// THE TRACE LAYER AS A HARNESS SEES IT (2026-12-24, CI health).
//
// IT IS A RECORDER AND NOTHING ELSE. Trace and TraceLog record what was called, in order, into Trace.lines, which
// a harness may read and assert on. It must never be read as evidence that the app did something: a harness that
// asserts "Trace was called" has measured that a call happened, not that the state changed. If a harness ever
// needs to model something the app does through this layer, model it in that harness's own stand-in and say so
// there; do not grow this file into a model.
//
// Why it exists: the tracing layer (2026-12-24) calls Trace from code the harnesses lift out of the app, and a
// lifted copy has no Trace to call, so 14 harnesses stopped compiling on instinct/trace-check (run 51535261066).
// One shared recorder is better than 14 copies that drift apart.
//
// tools/check/standins.py names this file NOT-MODELLED for exactly the reason in the paragraph above.
//
// The two names are one object: the app imports Trace as TraceLog where a private class already owns the name
// (InAppPlayer.kt), and the lifted text carries the alias, so both have to resolve here.

object Trace {
    const val APP = "app"
    const val SVC = "svc"
    const val ENG = "eng"
    const val A11Y = "a11y"
    const val AUDIO = "audio"
    const val UI = "ui"
    const val STORE = "store"
    const val ENV = "env"
    const val CRASH = "crash"
    const val TRACE = "trace"

    /** Every call, in order, as "component:event fields". A harness may read this; it proves a call, nothing more. */
    val lines = ArrayList<String>()

    /** The app's own default: logging off. The recording below is unconditional, so a harness still sees every
     *  call it makes; `on` is false so that a lifted branch which reads it behaves as the app does on a phone
     *  with the owner's switch off, and a harness that measures timing is not paying for string building. */
    var on: Boolean = false

    fun reset() { lines.clear() }

    //NOT-MODELLED: attach -- a recorder standing in for the tracing layer: it proves the call happened, never that the state changed (see the header)
    fun attach(context: Any?) { lines.add("attach") }
    //NOT-MODELLED: beginUtterance -- a recorder standing in for the tracing layer: it proves the call happened, never that the state changed (see the header)
    fun beginUtterance() { lines.add("beginUtterance") }
    //NOT-MODELLED: endUtterance -- a recorder standing in for the tracing layer: it proves the call happened, never that the state changed (see the header)
    fun endUtterance() { lines.add("endUtterance") }
    //NOT-MODELLED: firstAudio -- a recorder standing in for the tracing layer: it proves the call happened, never that the state changed (see the header)
    fun firstAudio() { lines.add("firstAudio") }

    //NOT-MODELLED: event -- a recorder standing in for the tracing layer: it proves the call happened, never that the state changed (see the header)
    fun event(component: String, event: String, fields: () -> String = { "" }) { lines.add(component + ":" + event + " " + fields()) }
    //NOT-MODELLED: note -- a recorder standing in for the tracing layer: it proves the call happened, never that the state changed (see the header)
    fun note(component: String, event: String, fields: () -> String = { "" }) { lines.add(component + ":" + event + " " + fields()) }
    //NOT-MODELLED: warn -- a recorder standing in for the tracing layer: it proves the call happened, never that the state changed (see the header)
    fun warn(component: String, event: String, fields: () -> String = { "" }) { lines.add(component + ":" + event + " " + fields()) }
    //NOT-MODELLED: failure -- a recorder standing in for the tracing layer: it proves the call happened, never that the state changed (see the header)
    fun failure(component: String, event: String, thrown: Throwable? = null, fields: () -> String = { "" }) {
        lines.add(component + ":" + event + " " + fields())
    }
    //NOT-MODELLED: call -- a recorder standing in for the tracing layer: it proves the call happened, never that the state changed (see the header)
    fun call(component: String, event: String, ret: Int, elapsedMs: Long? = null, fields: String = "") {
        lines.add(component + ":" + event + " ret=" + ret + " " + fields)
    }
    //NOT-MODELLED: answer -- a recorder standing in for the tracing layer: it proves the call happened, never that the state changed (see the header)
    fun answer(component: String, event: String, answer: Any?, elapsedMs: Long? = null, fields: String = "") {
        lines.add(component + ":" + event + " answer=" + answer + " " + fields)
    }
    //NOT-MODELLED: measured -- a recorder standing in for the tracing layer: it proves the call happened, never that the state changed (see the header)
    fun measured(component: String, event: String, key: String, value: Long, expected: Long? = null, fields: String = "") {
        lines.add(component + ":" + event + " " + key + "=" + value + " " + fields)
    }
}

/** The alias the app imports where its own class owns the name Trace; the same recorder. */
object TraceLog {
    val lines get() = Trace.lines
    fun event(component: String, event: String, fields: () -> String = { "" }) = Trace.event(component, event, fields)
    fun note(component: String, event: String, fields: () -> String = { "" }) = Trace.note(component, event, fields)
    fun warn(component: String, event: String, fields: () -> String = { "" }) = Trace.warn(component, event, fields)
    fun failure(component: String, event: String, thrown: Throwable? = null, fields: () -> String = { "" }) = Trace.failure(component, event, thrown, fields)
    fun call(component: String, event: String, ret: Int, elapsedMs: Long? = null, fields: String = "") = Trace.call(component, event, ret, elapsedMs, fields)
    fun answer(component: String, event: String, answer: Any?, elapsedMs: Long? = null, fields: String = "") = Trace.answer(component, event, answer, elapsedMs, fields)
    fun measured(component: String, event: String, key: String, value: Long, expected: Long? = null, fields: String = "") = Trace.measured(component, event, key, value, expected, fields)
    fun beginUtterance() = Trace.beginUtterance()
    fun endUtterance() = Trace.endUtterance()
    fun firstAudio() = Trace.firstAudio()
    const val APP = "app"; const val SVC = "svc"; const val ENG = "eng"; const val A11Y = "a11y"
    const val AUDIO = "audio"; const val UI = "ui"; const val STORE = "store"; const val ENV = "env"
    const val CRASH = "crash"; const val TRACE = "trace"
}
