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
        val file = logFile ?: return
        if (writer != null && writtenBytes >= MAX_LOG_BYTES) closeWriter()
        val line = try {
            if (writer == null) rotate(file)
            timestampFormat.timeZone = TimeZone.getDefault()
            timestampFormat.format(System.currentTimeMillis()) + " [" + level + "] " + tag + ": " + msg
        } catch (ex: Throwable) {
            Log.e("TtsLogger", "Failed to prepare a log line", ex)
            closeWriter()
            return
        }
        try {
            var out = writer
            if (out == null) {
                out = java.io.BufferedWriter(FileWriter(file, true))
                writer = out
                writtenBytes = if (file.exists()) file.length() else 0L
                // THE FILE EXPLAINS ITSELF (2026-12-24, kept 2026-12-25). Written when the
                // file is created and again after every rotation, so no part of a log can be
                // read without knowing what it is. It is a log the owner reads himself, on a
                // phone, and then sends to someone else; two lines of orientation cost
                // nothing and stop the file being misread.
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
    // WHAT A READER NEEDS TO KNOW BEFORE THE FIRST LINE. Short, and only what is not
    // obvious from the line itself.
    private fun headerLines(): List<String> {
        // NO TIME IN THE HEADER (2026-12-25). It is written as the first line is appended, and
        // that line's own time was taken a moment earlier, so a header carrying a time reads as
        // a clock that went backwards on the file's first two lines. The first data line is the
        // time the log started, and it is the honest one.
        return listOf(
            "# easy voice log, pid=" + android.os.Process.myPid() +
                ", format: <yyyy-MM-dd HH:mm:ss.SSS> [L] EasyVoice: <message>",
            "# Oldest first. The file rotates at 2 MB into easy_voice.log.1, .2 and .3, and Share logs" +
                " joins them into one file, oldest first. Lines beginning with # are this header."
        )
    }
    // THE SHAPE OF A PIECE OF TEXT, NEVER THE TEXT ITSELF (owner, 2026-12-25). He is
    // blind: the text this app is handed is his messages, his mail, his screen read
    // aloud, and the log is a file he sends to someone else. So a line that used to
    // print the words prints what a reader needs to tell one bug from another instead -
    // how many characters, how many words, and which script the first letter is in.
    // The words stay on his phone.
    fun shape(text: CharSequence?): String {
        if (text == null) return "chars=0 words=0 script=-"
        var words = 0
        var inWord = false
        for (idx in text.indices) {
            if (text[idx].isWhitespace()) inWord = false else if (!inWord) { inWord = true; words++ }
        }
        var script = "-"
        for (idx in text.indices) {
            val c = text[idx]
            if (c.isWhitespace()) continue
            val cp = if (Character.isHighSurrogate(c) && idx + 1 < text.length) Character.toCodePoint(c, text[idx + 1]) else c.code
            script = try { Character.UnicodeScript.of(cp).name } catch (_: Throwable) { "-" }
            break
        }
        return "chars=" + text.length + " words=" + words + " script=" + script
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
    private const val SHARE_FILE = "easy_voice_share.log"
    // COPY TAKES THE NEWEST PART, AND SAYS SO (owner, 2026-12-25: "share it, or copy it,
    // or clear it"). Share sends a file; Copy puts the same words on the clipboard so he
    // can paste them into a message. The joined log can reach about 8 MB, and a clip that
    // size is slow to paste and can fail outright, so Copy takes the last 512 KB - the
    // newest lines, which is what a report needs - and its first line says that is what
    // it is, rather than passing a piece off as the whole file. Share sends everything.
    private const val COPY_CHARS = 512 * 1024
    // THE FILES A SHARE OR A COPY SENDS, OLDEST FIRST: the rotated ones, then the current
    // one. Under the writer's own monitor so no rotation moves a file in the middle of the
    // read. Null when there is nothing to send.
    @Synchronized private fun partsOldestFirst(): List<File>? {
        val file = logFile ?: return null
        val parent = file.parentFile ?: return null
        val parts = ArrayList<File>()
        for (idx in 3 downTo 1) { val part = File(parent, "easy_voice.log.$idx"); if (part.exists() && part.length() > 0L) parts.add(part) }
        if (file.exists() && file.length() > 0L) parts.add(file)
        return if (parts.isEmpty()) null else parts
    }
    // THE WHOLE LOG, OLDEST FIRST (2026-11-21). The file rotates at 2 MB into .1, .2 and
    // .3, and Share sent only the current one: once it had rotated, the part that held the
    // problem stayed behind. Now the rotated files and the current one are joined, oldest
    // first, into one file beside them (the folder FileProvider serves). With nothing
    // rotated it is the current file itself, as before. The screen calls this off the main
    // thread.
    @Synchronized fun shareFileOrNull(): File? {
        val parts = partsOldestFirst() ?: return null
        val file = logFile ?: return null
        if (parts.size == 1 && parts[0] == file) return file
        val joined = File(file.parentFile, SHARE_FILE)
        return try {
            java.io.FileOutputStream(joined, false).use { sink -> for (part in parts) java.io.FileInputStream(part).use { it.copyTo(sink) } }
            joined
        } catch (ex: Throwable) {
            Log.e("TtsLogger", "Failed to join the log files", ex)
            if (file.exists()) file else null
        }
    }
    // THE SAME TEXT, FOR THE CLIPBOARD. Read off the main thread by the screen.
    @Synchronized fun textForCopy(maxChars: Int = COPY_CHARS): String? {
        val parts = partsOldestFirst() ?: return null
        val text = try {
            val out = StringBuilder()
            for (part in parts) out.append(part.readText())
            out.toString()
        } catch (ex: Throwable) {
            Log.e("TtsLogger", "Failed to read the log for Copy", ex)
            return null
        }
        if (text.length <= maxChars) return text
        var start = text.length - maxChars
        while (start < text.length && text[start] != '\n') start++
        if (start < text.length) start++
        return "# the last " + (text.length - start) + " of " + text.length +
            " characters of the log; Share logs sends the whole file\n" + text.substring(start)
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
