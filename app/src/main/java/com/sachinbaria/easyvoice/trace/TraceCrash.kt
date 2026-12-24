package com.sachinbaria.easyvoice.trace

import android.content.Context
import android.util.Log
import java.io.File
import java.io.FileWriter

// ==========================================================================
//  THE LAST FEW MINUTES SURVIVE THE CRASH (owner, 2026-12-24).
//
//  An uncaught exception ends the process; the file already holds everything the
//  writer wrote, and this adds the part that is only in memory: the ring's tail,
//  the thread's stack, and the environment at that instant. It is written to
//  crash-<millis>.log beside the log, which "Share" already sends (the folder is
//  the one FileProvider serves).
//
//  BOUNDED AND PREALLOCATED. A crash dump that allocates or reads a large
//  directory can fail exactly when it matters, so this one walks nothing: it
//  takes the ring's last 256 lines, a memory line, and the stack, and writes them
//  in one go. Any failure here is swallowed -- the previous handler still runs, so
//  the platform's own crash handling is unchanged.
// ==========================================================================
internal object TraceCrash {

    private const val TAIL_LINES = 256

    fun install(context: Context) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, thrown ->
            try { dump(context, thread, thrown) } catch (_: Throwable) {}
            if (previous != null) previous.uncaughtException(thread, thrown)
            else android.os.Process.killProcess(android.os.Process.myPid())
        }
    }

    private fun dump(context: Context, thread: Thread, thrown: Throwable) {
        if (!Trace.on) return
        val dir = File(context.filesDir, "logs")
        if (!dir.exists()) dir.mkdirs()
        val file = File(dir, "crash-" + System.currentTimeMillis() + ".log")
        val text = StringBuilder(64 * 1024)
        text.append("crash pid=").append(android.os.Process.myPid())
            .append(" thread=").append(thread.name)
            .append(" ex=").append(thrown.javaClass.name)
            .append(" msg=").append(Trace.oneLine(thrown.message)).append('\n')
        for (element in thrown.stackTrace) text.append("  at ").append(element.toString()).append('\n')
        text.append("ring lines=").append(TraceLine.size()).append(" showing=").append(TAIL_LINES).append('\n')
        text.append(TraceSink.dump(TAIL_LINES))
        try {
            FileWriter(file, false).use { it.write(text.toString()); it.flush() }
        } catch (ex: Throwable) {
            Log.e("Trace", "crash dump failed", ex)
        }
    }
}
