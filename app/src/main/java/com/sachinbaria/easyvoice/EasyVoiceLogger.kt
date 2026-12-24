package com.sachinbaria.easyvoice
import android.content.Context
import android.icu.text.SimpleDateFormat
import android.icu.util.TimeZone
import android.util.Log
import java.io.File
import java.io.FileWriter
import java.io.IOException
import java.util.Locale
import okio.utf8Size
object EasyVoiceLogger {
    const val TAG = "EasyVoice"
    private const val MAX_LOG_BYTES = 2L * 1024L * 1024L
    // THE TIMESTAMP IS THE PLATFORM'S OWN ICU (owner, 2026-11-06: "APK ki size
    // aur kam"). It was java.time (2026-10-07), which is API 26, so minSdk 24
    // carried core-library desugaring for it: a 175 KB dex of j$.time (72 KB of
    // the APK) for this one line. R8's L8 keep rules prove it was the only use
    // in the app and every library: LocalDateTime.now and DateTimeFormatter
    // ofPattern/format, nothing else. android.icu.text.SimpleDateFormat is
    // ICU4J inside the framework since API 24 = minSdk: the same pattern
    // letters, ASCII digits under Locale.US. writeLine is @Synchronized, so one
    // instance is safe. The zone is set per line because LocalDateTime.now()
    // read ZoneId.systemDefault() per call: Android's ICU default follows
    // java.util.TimeZone's (AOSP libcore TimeZone.setDefault notifies ICU4J,
    // and ICU's getDefault() rebuilds from the JVM default), so a time-zone
    // change shows in the next line, as it did. Same text: tools/verify/logger
    // compares the files with ICU4J against the java.time logger.
    private val timestampFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    private var logFile: File? = null
    @PublishedApi @Volatile internal var loggingOn = false
    // ---- THE WRITER IS HELD OPEN -------------------------------------------
    // AutoTTS's c3.p.h opens the file, writes one line and closes it again, for
    // EVERY line, and calls exists() + length() before each one. That is five
    // syscalls per line, and this path is not idle: one language switch writes
    // 32 lines between onDone and the next speak(), on the main thread, so it
    // costs about 160 syscalls at exactly the moment the next word is waiting.
    // The owner's own logs measured that whole step at 15-44 ms.
    //
    // DELIBERATE DEPARTURE, owner request 2026-09-02: "latency bilkul aani hi
    // nahin chahie". Measured on this container's NVMe, 32 lines:
    //     open/write/close per line   1.177 ms
    //     one held writer + flush     0.170 ms   (7x)
    // A phone's flash is slower and busier than an NVMe, so the real saving is
    // larger than 7x, not smaller.
    //
    // THE LOG FILE IS BYTE-IDENTICAL. Same lines, same order, and flush() after
    // every one -- nothing is buffered across calls, so a crash or a kill loses
    // no line that a caller had already logged. What goes is the open and the
    // close, not the durability.
    //
    // The size is tracked in memory instead of asking the filesystem twice per
    // line; it is seeded from the real length when the writer opens, so an
    // existing file's size is picked up rather than assumed to be zero.
    private var writer: java.io.BufferedWriter? = null
    private var writtenBytes = 0L
    // Closed on every path that makes the held handle wrong: logging switched
    // off, the file cleared, or the file rotated out from under it. Writing to
    // an unlinked inode after clear() is exactly the bug this guards.
    @Synchronized private fun closeWriter() {
        try { writer?.close() } catch (_: IOException) { }
        writer = null
        writtenBytes = 0L
    }
    fun setLoggingEnabled(enabled: Boolean) {
        loggingOn = enabled
        if (!enabled) closeWriter()
    }
    fun isLoggingEnabled(): Boolean = loggingOn
    // @Synchronized, and it is the same monitor writeLine takes. `logFile` is a
    // plain field written here on the MAIN thread and read by writeLine on the
    // synthesis and binder threads, so without a common lock there is no
    // happens-before edge and a reader could see null for ever -- the log file
    // silently never written, on exactly the device whose owner is trying to
    // report a bug. It costs one uncontended lock, once per process.
    //
    // `appContext` was assigned beside logFile and read by nothing; gone.
    //
    // GUARDED 2026-09-11. This is the FIRST line of the TTS service's onCreate,
    // before super.onCreate(), so a throw out of it leaves the service dead and
    // the phone with no voice at all -- and it does real filesystem work:
    // getFilesDir() can fail on a device whose storage is not ready (direct boot,
    // an encrypted profile, a full or read-only data partition) and mkdirs() can
    // throw SecurityException. Logging is a diagnostic; it must never be the
    // reason the app cannot speak.
    //
    // ONCE PER PROCESS (2026-12-11): the process start sets it (SettingsPreload)
    // and the service's onCreate asks again; a file already set is kept, and a
    // start that could not set it is tried again by the next caller.
    @Synchronized fun init(ctx: Context) {
        if (logFile != null) return
        try {
            val dir = File(ctx.applicationContext.filesDir, "logs")
            if (!dir.exists()) dir.mkdirs()
            logFile = File(dir, "easy_voice.log")
        } catch (ex: Throwable) {
            logFile = null
            Log.e("TtsLogger", "Failed to open the log directory", ex)
        }
    }
    // EVERY LINE USED TO ASK THE FILESYSTEM TWICE (owner, 2026-10-01: "extra
    // process"). rotate() ran before each line and called exists() + length(),
    // two stat calls, although the size is already counted here -- and the
    // count was in CHARACTERS, so for Hindi or Gujarati it was too small and
    // only the stat could see the file pass the cap. It counts BYTES now,
    // exactly as UTF-8 writes them, so rotate() is asked only when the writer
    // is opened or the count says the cap is reached: the same moments the old
    // stat answered yes. The line is joined with + instead of String.format,
    // which built a Formatter per line for the same four %s. The file is
    // byte-identical (tools/verify/logger, old vs new logger, random lines
    // with Hindi, emoji and lone surrogates, rotation and clear()).
    @PublishedApi @Synchronized internal fun writeLine(level: String, tag: String, msg: String) {
        // INFO REACHES LOGCAT TOO (2026-12-23). The recall that runs on the update path
        // is the one event a field report of "engines stop binding after an update" turns
        // on, and it used to be written at debug - which this logger never sends to
        // logcat - so a person reading a phone's log could not see whether it happened.
        // One line at INFO is the whole addition; nothing per-engine, no state dump.
        when (level) { "E" -> Log.e(tag, msg); "W" -> Log.w(tag, msg); "I" -> Log.i(tag, msg) }
        if (!loggingOn) return
        if (logFile == null) return
        val line = try {
            timestampFormat.timeZone = TimeZone.getDefault()
            timestampFormat.format(System.currentTimeMillis()) + " [" + level + "] " + tag + ": " + msg
        } catch (ex: Throwable) {
            Log.e("TtsLogger", "Failed to prepare a log line", ex)
            closeWriter()
            return
        }
        append(line)
    }

    // THE TRACE LAYER'S OWN WRITER (owner, 2026-12-24). One file, one writer, one
    // rotation, one Share: the new tracing does not open a log of its own, so what
    // the owner sends back is still the whole story. The line arrives already
    // rendered (its timestamp is the moment of the event, not the moment the writer
    // thread got to it), and logcatMessage is the same text without the prefix, so
    // logcat reads exactly as it does for every other line.
    @PublishedApi @Synchronized internal fun writeRendered(level: String, tag: String, line: String, logcatMessage: String) {
        when (level) { "E" -> Log.e(tag, logcatMessage); "W" -> Log.w(tag, logcatMessage); "I" -> Log.i(tag, logcatMessage) }
        if (!loggingOn) return
        if (logFile == null) return
        append(line)
    }

    // THE WRITE ITSELF, ONE PLACE (2026-12-24): writeLine and writeRendered both
    // come here, so rotation, the held writer and the byte count cannot drift
    // between the app's own lines and the trace layer's.
    @Synchronized private fun append(line: String) {
        val file = logFile ?: return
        if (writer != null && writtenBytes >= MAX_LOG_BYTES) closeWriter()
        try {
            if (writer == null) rotate(file)
        } catch (ex: Throwable) {
            Log.e("TtsLogger", "Failed to rotate the log", ex)
            closeWriter()
            return
        }
        try {
            var out = writer
            if (out == null) {
                out = java.io.BufferedWriter(FileWriter(file, true))
                writer = out
                writtenBytes = if (file.exists()) file.length() else 0L
                // THE FILE EXPLAINS ITSELF (owner, 2026-12-24). Written when the
                // file is created and again after every rotation, so no part of a
                // log can be read without knowing what n is. A reader who sees a
                // timestamp a millisecond out of order must find the reason in the
                // file, not in a person's memory of this commit.
                if (writtenBytes == 0L) {
                    for (header in headerLines()) {
                        out.write(header)
                        out.newLine()
                        writtenBytes += header.utf8Size() + LINE_SEPARATOR_BYTES
                    }
                }
            }
            out.write(line)
            out.newLine()
            out.flush()
            writtenBytes += line.utf8Size() + LINE_SEPARATOR_BYTES
        } catch (ex: Throwable) {
            Log.e("TtsLogger", "Failed to write log", ex)
            try { closeWriter() } catch (_: Throwable) {}
        }
    }
    // WHAT A READER NEEDS TO KNOW BEFORE THE FIRST LINE (2026-12-24). Short, and
    // only what is not obvious from the line itself.
    private fun headerLines(): List<String> {
        timestampFormat.timeZone = TimeZone.getDefault()
        val at = try { timestampFormat.format(System.currentTimeMillis()) } catch (_: Throwable) { "-" }
        return listOf(
            "# easy voice trace, started " + at + " pid=" + android.os.Process.myPid() +
                " format: <yyyy-MM-dd HH:mm:ss.SSS> [L] <component>: n=<seq> e=<event> k=v ...",
            "# n is the order the record was QUEUED, so it always increases down the file. The timestamp is when" +
                " the event was RECORDED, so a line can carry a time a millisecond earlier than the line above it when" +
                " another thread queued first. Order by n, not by time.",
            "# u=<n> is the utterance a line belongs to. why= names the branch that ran, never a conclusion." +
                " expected= is what a value was measured against. Lines beginning with # are this header."
        )
    }
    // THE BYTE COUNT IS OKIO'S, not a counter of ours (owner, 2026-11-19:
    // "manual code likhane ki jarurat nahin hai"). String.utf8Size() is the
    // count Okio itself encodes by -- and DataStore already ships Okio in this
    // APK. Read in Okio 3.18.2's Utf8.kt: a surrogate pair is four bytes, and a
    // surrogate with no partner is one ("A malformed surrogate, which yields
    // '?'"), the '?' the writer puts in its place -- what the hand-written
    // utf8Length counted. tools/verify/logger: the files are byte-identical.
    private val LINE_SEPARATOR_BYTES = System.lineSeparator().utf8Size()
    private fun rotate(file: File) {
        if (!file.exists() || file.length() < MAX_LOG_BYTES) return
        closeWriter()
        val parent = file.parent ?: return
        File(parent, "easy_voice.log.3").let { if (it.exists()) it.delete() }
        for (idx in 2 downTo 1) { val src = File(parent, "easy_voice.log.$idx"); if (src.exists()) src.renameTo(File(parent, "easy_voice.log.${idx + 1}")) }
        file.renameTo(File(parent, "easy_voice.log.1"))
    }
    // THE MESSAGE IS BUILT ONLY WHEN IT WILL BE WRITTEN (owner, 2026-10-01).
    // debug(tag, "x " + y) built its string at every call site -- about 150 of
    // them on the speaking path -- and only then found logging switched off.
    // Inline with a lambda, the text is not even joined when logging is off and
    // no lambda object is allocated either. Every message expression was
    // checked when the call sites moved: none has a side effect (the one call
    // inside, LangStore.engineFor in the "engine: " line, only logs).
    inline fun debug(tag: String, msg: () -> String) { if (loggingOn) writeLine("D", tag, msg()) }
    fun info(tag: String, msg: String) = writeLine("I", tag, msg)
    fun error(tag: String, msg: String) = writeLine("E", tag, msg)
    fun errorWithStack(tag: String, msg: String, throwable: Throwable) = writeLine("E", tag, msg + "\n" + Log.getStackTraceString(throwable))
    // THE WHOLE LOG, OLDEST FIRST (2026-11-21). The file rotates at 2 MB into
    // .1, .2 and .3, and Share sent only the current one: once it had rotated,
    // the part that held the problem stayed behind. Now the rotated files and
    // the current one are joined, oldest first, into one file beside them (the
    // folder FileProvider serves), under the writer's own monitor so no rotation
    // moves a file in the middle of the copy. With nothing rotated it is the
    // current file itself, as before. The screen calls this off the main thread.
    private const val SHARE_FILE = "easy_voice_share.log"
    @Synchronized fun shareFileOrNull(): File? {
        val file = logFile ?: return null
        val parent = file.parentFile ?: return null
        val parts = ArrayList<File>()
        for (idx in 3 downTo 1) { val part = File(parent, "easy_voice.log.$idx"); if (part.exists() && part.length() > 0L) parts.add(part) }
        val current = file.exists() && file.length() > 0L
        if (current) parts.add(file)
        if (parts.isEmpty()) return null
        if (parts.size == 1 && current) return file
        val joined = File(parent, SHARE_FILE)
        return try {
            java.io.FileOutputStream(joined, false).use { sink -> for (part in parts) java.io.FileInputStream(part).use { it.copyTo(sink) } }
            joined
        } catch (ex: Throwable) {
            Log.e("TtsLogger", "Failed to join the log files", ex)
            if (current) file else null
        }
    }
    @Synchronized fun clear() {
        val file = logFile ?: return
        // Before truncating: the held writer has its own offset, so writing
        // through it after the file is emptied would leave a hole of NUL bytes
        // where the old content was.
        closeWriter()
        // The rotated files and the joined copy go too (2026-11-21): Share
        // sends them, and "Clear logs" left them behind.
        file.parentFile?.let { parent ->
            for (idx in 1..3) try { File(parent, "easy_voice.log.$idx").delete() } catch (_: Throwable) {}
            try { File(parent, SHARE_FILE).delete() } catch (_: Throwable) {}
        }
        if (!file.exists()) return
        try { FileWriter(file, false).close() } catch (ex: IOException) { Log.e("TtsLogger", "Failed to clear log", ex) }
    }
}
