package com.sachinbaria.easyvoice.trace

import android.util.Log
import com.sachinbaria.easyvoice.EasyVoiceLogger
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicLong

// ==========================================================================
//  THE WRITER: ONE THREAD OF OURS, ONE QUEUE, NO WAITING (owner, 2026-12-24:
//  "nothing on the speaking path that can block").
//
//  offer() is the only thing a caller does: it adds the record to the ring and
//  offers it to a bounded queue. ArrayBlockingQueue.offer never blocks and never
//  throws; when the queue is full the line is DROPPED and counted, and the count
//  is written when the queue has drained. A lost line is reported as a lost line,
//  never as a line that is not there.
//
//  The thread is a daemon at minimum priority and it does all the work that can
//  be slow: rendering the timestamp and writing the file. It is started on the
//  first line, so a process that never logs never starts it.
//
//  The file itself is EasyVoiceLogger's: one writer, one rotation, one Share
//  file. This class does not open a file of its own, which is what keeps the
//  owner's "Share" sending everything.
// ==========================================================================
internal object TraceSink {

    private const val QUEUE_CAPACITY = 4096
    private val queue = ArrayBlockingQueue<TraceLine.Rec>(QUEUE_CAPACITY)
    private val dropped = AtomicLong(0)

    @Volatile private var started = false

    private val order = Any()
    private val sequence = java.util.concurrent.atomic.AtomicInteger(0)

    fun offer(rec: TraceLine.Rec) {
        // THE NUMBER AND THE QUEUE POSITION ARE TAKEN TOGETHER (2026-12-24). A
        // number taken where the line is built and a queue filled by several
        // threads disagree the moment two of them record at once, and a reader
        // then has to decide whether the log is wrong or the app is.
        synchronized(order) {
            rec.n = sequence.incrementAndGet()
            TraceLine.add(rec)
            if (!queue.offer(rec)) dropped.incrementAndGet()
        }
        startOnce()
    }

    private fun startOnce() {
        if (started) return
        synchronized(this) {
            if (started) return
            started = true
            val thread = Thread({ loop() }, "ev-trace")
            thread.isDaemon = true
            thread.priority = Thread.MIN_PRIORITY
            try { thread.start() } catch (ex: Throwable) {
                started = false
                Log.e("Trace", "writer thread did not start", ex)
            }
        }
    }

    private fun loop() {
        var reported = 0L
        while (true) {
            val first = try { queue.take() } catch (interrupted: InterruptedException) { continue }
            write(first)
            // A batch is written together: one flush per drain instead of one per
            // line, which is the difference between a phone's flash being touched
            // once a millisecond and once a burst.
            while (true) {
                val next = queue.poll() ?: break
                write(next)
            }
            val lost = dropped.get()
            if (lost != reported) {
                val now = lost - reported
                reported = lost
                write(TraceLine.Rec(System.currentTimeMillis(), "W", Trace.TRACE,
                    "e=trace.dropped n=" + now + " total=" + lost + " queue=" + QUEUE_CAPACITY))
            }
        }
    }

    private fun write(rec: TraceLine.Rec) {
        try {
            EasyVoiceLogger.writeRendered(rec.level, rec.component, TraceLine.render(rec), rec.message)
        } catch (ex: Throwable) {
            Log.e("Trace", "write failed", ex)
        }
    }

    /** The ring's tail, for a crash file. Oldest first. */
    fun dump(limit: Int): String {
        val out = StringBuilder(limit * 120)
        for (rec in TraceLine.recent(limit)) out.append(TraceLine.render(rec)).append('\n')
        return out.toString()
    }
}
