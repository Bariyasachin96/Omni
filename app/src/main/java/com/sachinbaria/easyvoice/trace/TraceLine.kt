package com.sachinbaria.easyvoice.trace

import android.icu.text.SimpleDateFormat
import android.icu.util.TimeZone
import java.util.Locale

// ==========================================================================
//  ONE LINE, AND THE LAST FEW MINUTES OF THEM (owner, 2026-12-24).
//
//  A record is made where the event happened -- so its time is the time of the
//  event, not the time the writer got to it -- and it is rendered by the writer
//  thread, because formatting on the speaking path would put a formatter and a
//  clock read in front of the next word.
//
//  THE RING IS THE LAST FEW MINUTES, HELD IN MEMORY. The file is written as it
//  goes, so the ring is not a cache of it: the ring is what a crash can still
//  reach when the file's tail is behind. A process the system SIGKILLs (MIUI does
//  this without asking) leaves no chance to dump anything, which is why the file
//  is written continuously and why the next process start records how the last
//  one ended -- that pair is the evidence a kill leaves behind.
// ==========================================================================
internal object TraceLine {

    /** One event, before it is text. */
    class Rec(val ms: Long, val level: String, val component: String, val message: String) {
        // Assigned by the sink at the moment the record is queued, under the same
        // lock that queues it, so the number can never disagree with the order the
        // file is written in. A counter taken where the line is built can.
        var n: Int = 0
    }

    // ~2048 lines is a few minutes of a busy log and about 200 KB, which is a
    // price a phone can pay in the process that is already running.
    private const val RING_CAPACITY = 2048
    private val ring = java.util.ArrayDeque<Rec>(RING_CAPACITY)

    fun add(rec: Rec) {
        synchronized(ring) {
            if (ring.size >= RING_CAPACITY) ring.removeFirst()
            ring.addLast(rec)
        }
    }

    fun recent(limit: Int): List<Rec> = synchronized(ring) {
        val out = ArrayList<Rec>(minOf(limit, ring.size))
        val iterator = ring.descendingIterator()
        var taken = 0
        while (iterator.hasNext() && taken < limit) { out.add(iterator.next()); taken++ }
        out.reverse()
        out
    }

    fun size(): Int = synchronized(ring) { ring.size }

    // The platform's own ICU, exactly as EasyVoiceLogger uses it (API 24 = minSdk,
    // no desugaring, no java.time in the APK). One instance for every thread that
    // renders: the writer thread, and the crash handler on its own thread.
    private val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    fun render(rec: Rec): String = synchronized(format) {
        format.timeZone = TimeZone.getDefault()
        format.format(rec.ms) + " [" + rec.level + "] " + rec.component + ": n=" + rec.n + " " + rec.message
    }
}
