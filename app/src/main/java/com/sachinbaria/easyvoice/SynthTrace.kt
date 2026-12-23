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
//
//  WHY NOT androidx.tracing OR android.os.Trace (2026-12-23, against the owner's rule
//  that an existing library is used when it is the right one). Both write begin/end
//  slices into a Perfetto or systrace session: they are made to be read by a profiler,
//  from a trace file, as a timeline. What this measurement needs is one TEXT line per
//  request -- the counts (this step ran n times), the spans (total and worst) and the
//  notes (frames, speed against real time) -- because the line has to be published as a
//  file by a CI job and read beside the player's own trace. Slices carry no counts,
//  produce no text, and are dropped unless a tracing session is running; saying "the
//  decoder ran 12 times, 44 ms total, 6 ms worst" in slices takes 24 section calls per
//  request and still leaves the reading to a person. So the recorder stays. androidx
//  .tracing is already on the classpath (app/build.gradle.kts constrains it for
//  startup-runtime) and would be the right tool the day someone wants this timeline in
//  a profiler, which is not what this is.
// ==========================================================================
object SynthTrace {

    // The harness sets this; nothing in the app does.
    @Volatile var on = false

    // The line the last request printed, for a harness that ASSERTS on what the trace
    // says instead of watching logcat: a held voice must read loaded@0, and a run that
    // says otherwise should fail rather than be read carefully.
    @Volatile var last: String? = null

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
        val text = r.line()
        last = id + ": " + text
        EasyVoiceLogger.info(EasyVoiceLogger.TAG, "synth " + id + ": " + text)
    }

    // Every record this process is holding (a harness clears them between cases), and the
    // last line with them: a case that prints nothing must fail on an empty line, not pass on
    // the line the case before it left behind.
    fun clear() {
        recs.clear()
        last = null
    }
}
