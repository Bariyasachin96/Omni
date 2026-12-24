package com.sachinbaria.easyvoice.trace

import android.util.Log
import timber.log.Timber

// ==========================================================================
//  WHERE TIMBER'S LINES GO (owner, 2026-12-24).
//
//  Timber carries the call and the priority; this tree carries the file. It is
//  deliberately not DebugTree: DebugTree infers the caller's class name from a
//  stack trace (a cost on every line, and a tag that says where the code is
//  rather than which subsystem spoke) and it prints only to logcat. The tag here
//  is the component the call named, so `[I] eng:` is a whole subsystem.
//
//  isLoggable is the switch, and it is what makes "off" cost nothing: Timber asks
//  this before it formats a message, so with logging off no string is built.
// ==========================================================================
internal class TraceTree : Timber.Tree() {

    override fun isLoggable(tag: String?, priority: Int): Boolean = Trace.on

    override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
        if (!Trace.on) return
        try {
            val level = when (priority) {
                Log.ERROR -> "E"
                Log.WARN -> "W"
                Log.INFO -> "I"
                Log.VERBOSE -> "V"
                else -> "D"
            }
            val component = tag ?: Trace.TRACE
            val text = if (t == null) message else message + " ex=" + t.javaClass.name + " msg=" + Trace.oneLine(t.message)
            TraceSink.offer(TraceLine.Rec(System.currentTimeMillis(), level, component, text))
        } catch (ex: Throwable) {
            // The trace must never be the thing that breaks the app.
            Log.e("Trace", "log failed", ex)
        }
    }
}
