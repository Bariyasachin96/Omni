package com.sachinbaria.easyvoice

import java.util.concurrent.ConcurrentHashMap

// ==========================================================================
//  WHERE THE TIME BETWEEN TEXT AND SOUND GOES, ON THE PRODUCER SIDE
//  (owner, 2026-12-23: "do something about the producer. Not jugaad -- but
//  there must be some correct way to do it ... research the whole universe").
//
//  WHAT IT IS FOR. The player's own trace ("playback ended: ...") says who was
//  late at the track; it cannot say what the synthesiser was doing before the
//  sound existed. This records the producer's own marks -- voice load,
//  phonemisation, the encoder run, every decoder chunk, every hand-over -- so
//  one run can say where the milliseconds are instead of a guess.
//
//  ONE RECORD PER REQUEST, ONE LINE AT ITS END. A record is opened by the
//  first mark and printed by finish(), so a request that fails prints nothing
//  and a request that ends prints everything it did.
//
//  OFF BY DEFAULT AND FREE WHEN OFF. Every entry point reads one volatile
//  boolean first: with the trace off, nothing is allocated, no map is touched
//  and no clock is read, so a release build pays a load and a branch per mark.
//  The harness turns it on in the same process (tools/verify/producertrace).
//
//  WHAT A MARK IS. at() records WHEN it happened, as milliseconds since the
//  record opened, and counts the occurrences: a first occurrence's offset is
//  the timeline, and the count is how many times that step ran (a decoder
//  chunk runs once per chunk). span() adds the time the caller measured
//  around a step, as count/total/max. note() carries a fact that is not a
//  time (the size of a chunk, the thread's priority).
//
//  THREADS. Marks come from the service's thread, the synthesis thread and the
//  player's; a record is synchronized and its line is only read at finish().
// ==========================================================================
object SynthTrace {

    // The harness sets this; nothing in the app does.
    @Volatile var on = false

    private class Rec(val id: String) {
        val t0 = System.nanoTime()
        // name -> [first offset ms, count]
        private val firsts = LinkedHashMap<String, LongArray>()
        // name -> [count, total ms, max ms]
        private val spans = LinkedHashMap<String, LongArray>()
        private val notes = ArrayList<String>(8)

        @Synchronized fun at(name: String) {
            val ms = (System.nanoTime() - t0) / 1_000_000L
            val seen = firsts[name]
            if (seen == null) firsts[name] = longArrayOf(ms, 1L) else seen[1]++
        }

        @Synchronized fun span(name: String, startNs: Long) {
            val ms = (System.nanoTime() - startNs) / 1_000_000L
            val s = spans[name]
            if (s == null) spans[name] = longArrayOf(1L, ms, ms) else {
                s[0]++
                s[1] += ms
                if (ms > s[2]) s[2] = ms
            }
        }

        @Synchronized fun note(text: String) {
            if (notes.size < 80) notes.add(text)
        }

        @Synchronized fun line(): String {
            val b = StringBuilder(160)
            b.append("total ").append((System.nanoTime() - t0) / 1_000_000L).append(" ms")
            for ((name, v) in firsts) {
                b.append(' ').append(name).append('@').append(v[0])
                if (v[1] > 1) b.append('x').append(v[1])
            }
            for ((name, v) in spans) {
                b.append(' ').append(name).append(":n").append(v[0])
                    .append("/t").append(v[1]).append("/max").append(v[2])
            }
            for (n in notes) b.append(" [").append(n).append(']')
            return b.toString()
        }
    }

    private val recs = ConcurrentHashMap<String, Rec>()

    private fun rec(id: String): Rec? {
        if (!on) return null
        return recs.getOrPut(id) { Rec(id) }
    }

    // A step happened now.
    fun at(id: String, name: String) {
        rec(id)?.at(name)
    }

    // A step took (now - startNs), measured by the caller.
    fun span(id: String, name: String, startNs: Long) {
        rec(id)?.span(name, startNs)
    }

    // A fact about this request that is not a time.
    fun note(id: String, text: String) {
        rec(id)?.note(text)
    }

    // The request is over: one line, and the record goes.
    fun finish(id: String) {
        val r = recs.remove(id) ?: return
        EasyVoiceLogger.info(EasyVoiceLogger.TAG, "synth " + id + ": " + r.line())
    }

    // Every record this process is holding (a harness clears them between cases).
    fun clear() {
        recs.clear()
    }
}
