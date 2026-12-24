package com.sachinbaria.easyvoice.trace

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.StatFs
import java.io.File
import java.util.concurrent.Executors

// ==========================================================================
//  THE ENVIRONMENT AROUND THE APP (owner, 2026-12-24: "all the directories,
//  memory, RAM, everything, cache clear, everything").
//
//  Why: his phone is a Xiaomi and MIUI kills background processes under pressure
//  without asking. The app's own lines say what the app did; these say what the
//  phone was like at that moment -- how much memory was left, whether the system
//  had already told us it was short, how big the app's own directories were, how
//  much storage was free. That is the difference between "the engine went cold"
//  and "the system was out of memory at this instant, and here is what it said".
//
//  NEVER ON THE SPEAKING PATH. Directory walks and PSS reads are slow, so every
//  snapshot runs on one background thread of ours and never on the thread that
//  is making sound. A snapshot already queued is not queued twice (one flag, no
//  clock), so a burst of trim levels cannot pile up work.
// ==========================================================================
internal object TraceEnv {

    // NO CONTEXT IS HELD HERE (owner via main, 2026-12-24). A Context in a static field is a leak lint refuses,
    // and rightly: this object lives for the process. Everything the snapshot needs is a VALUE - the package name
    // and the three directory paths - captured once at attach. The two readings that genuinely need a live
    // Context (ActivityManager for memory and exit reasons) are handed one at the moment they run, by a caller
    // that already has it: the Application or the Service in onTrimMemory/onLowMemory, and EasyVoiceApp at start.
    private var packageName: String = ""
    private var filesPath: String = ""
    private var cachePath: String = ""
    private var codeCachePath: String = ""
    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "ev-trace-env").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }
    @Volatile private var queued = false

    fun attach(context: Context) {
        val c = context.applicationContext
        packageName = c.packageName
        filesPath = c.filesDir?.absolutePath ?: ""
        cachePath = c.cacheDir?.absolutePath ?: ""
        codeCachePath = c.codeCacheDir?.absolutePath ?: ""
    }

    /**
     * The cheap part, safe anywhere including onTrimMemory: the level the system
     * sent and the memory numbers, read in place. No directory walk, no file.
     */
    fun trim(context: Context, level: Int, action: String) {
        if (!Trace.on) return
        val memory = memoryNow(context)
        Trace.note(Trace.ENV, "trim") {
            "level=" + level + " level_name=" + trimName(level) + " action=" + action + " " + memory
        }
    }

    fun lowMemory(context: Context, action: String) {
        if (!Trace.on) return
        val memory = memoryNow(context)
        Trace.warn(Trace.ENV, "low_memory") { "action=" + action + " " + memory }
    }

    /** The expensive part, always on the worker thread: directories, storage, exits. */
    fun snapshot(context: Context, why: String) {
        if (!Trace.on) return
        if (queued) return
        queued = true
        val app = context.applicationContext
        try {
            worker.execute {
                queued = false
                try { snapshotNow(app, why) } catch (ex: Throwable) {
                    Trace.failure(Trace.ENV, "snapshot.failed", ex) { "why=" + why }
                }
            }
        } catch (ex: Throwable) { queued = false }
    }

    private fun snapshotNow(context: Context, why: String) {
        val memory = memoryNow(context)
        Trace.note(Trace.ENV, "memory") { "why=" + why + " " + memory }
        exitsNow(context, why)
        val files = if (filesPath.isEmpty()) null else File(filesPath)
        val cache = if (cachePath.isEmpty()) null else File(cachePath)
        Trace.note(Trace.ENV, "dirs") {
            "why=" + why +
                " files=" + sizeOf(files) +
                " cache=" + sizeOf(cache) +
                " code_cache=" + sizeOf(if (codeCachePath.isEmpty()) null else File(codeCachePath)) +
                " logs=" + sizeOf(files?.let { File(it, "logs") }) +
                " free=" + freeBytes(files) +
                " total=" + totalBytes(files)
        }
    }

    // The platform's own record of how our previous processes ended. REASON_LOW_MEMORY
    // is the one that names a kill by memory pressure; REASON_ANR, REASON_CRASH and
    // REASON_OTHER carry the platform's own description, which is quoted, not read.
    private fun exitsNow(context: Context, why: String) {
        if (packageName.isEmpty()) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val manager = context.getSystemService(ActivityManager::class.java) ?: return
        val list = try { manager.getHistoricalProcessExitReasons(context.packageName, 0, 5) } catch (ex: Throwable) { null } ?: return
        for (info in list) {
            Trace.note(Trace.ENV, "exit") {
                "why=" + why +
                    " at=" + info.timestamp +
                    " reason=" + info.reason +
                    " importance=" + info.importance +
                    " pss_kb=" + info.pss +
                    " rss_kb=" + info.rss +
                    " description=" + Trace.oneLine(info.description)
            }
        }
    }

    private fun memoryNow(context: Context?): String {
        val runtime = Runtime.getRuntime()
        val used = runtime.totalMemory() - runtime.freeMemory()
        var native = -1L
        try { native = Debug.getNativeHeapAllocatedSize() } catch (_: Throwable) {}
        var avail = -1L
        var low = false
        var threshold = -1L
        try {
            val manager = context?.getSystemService(ActivityManager::class.java)
            if (manager != null) {
                val info = ActivityManager.MemoryInfo()
                manager.getMemoryInfo(info)
                avail = info.availMem / 1024
                low = info.lowMemory
                threshold = info.threshold / 1024
            }
        } catch (_: Throwable) {}
        return "heap_used_kb=" + (used / 1024) + " heap_max_kb=" + (runtime.maxMemory() / 1024) +
            " native_kb=" + (native / 1024) + " avail_kb=" + avail + " threshold_kb=" + threshold + " low=" + low
    }

    private fun trimName(level: Int): String = when (level) {
        5 -> "RUNNING_MODERATE"
        10 -> "RUNNING_LOW"
        15 -> "RUNNING_CRITICAL"
        20 -> "UI_HIDDEN"
        40 -> "BACKGROUND"
        60 -> "MODERATE"
        80 -> "COMPLETE"
        else -> "unknown"
    }

    // Bounded on purpose: a directory with thousands of voice files must not turn a
    // snapshot into a stall. 400 entries is enough to see a folder grow or empty.
    private fun sizeOf(dir: File?): Long {
        if (dir == null) return -1L
        var total = 0L
        var seen = 0
        try {
            val stack = ArrayDeque<File>()
            stack.addLast(dir)
            while (stack.isNotEmpty() && seen < 400) {
                val next = stack.removeLast()
                val children = next.listFiles() ?: continue
                for (child in children) {
                    seen++
                    if (seen >= 400) break
                    if (child.isDirectory) stack.addLast(child) else total += child.length()
                }
            }
        } catch (_: Throwable) { return -1L }
        return total
    }

    // A null directory (a path that was never captured) answers -1 rather than throwing on the trace path.
    private fun freeBytes(file: File?): Long = try { if (file == null) -1L else StatFs(file.absolutePath).availableBytes } catch (_: Throwable) { -1L }
    private fun totalBytes(file: File?): Long = try { if (file == null) -1L else StatFs(file.absolutePath).totalBytes } catch (_: Throwable) { -1L }
}
