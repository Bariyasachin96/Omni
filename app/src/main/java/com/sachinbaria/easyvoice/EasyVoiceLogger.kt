package com.sachinbaria.easyvoice
import android.content.Context
import android.icu.text.SimpleDateFormat
import android.icu.util.TimeZone
import android.util.Log
import java.io.File
import java.io.FileWriter
import java.io.IOException
import java.util.Locale
import okio.buffer
import okio.utf8Size
import okio.Path.Companion.toOkioPath
object EasyVoiceLogger {
    const val TAG = "EasyVoice"
    private const val MAX_LOG_BYTES = 2L * 1024L * 1024L
    // THE TIMESTAMP IS THE PLATFORM'S OWN ICU (owner, 2026-11-06): java.time was API 26 and cost 72 KB of the APK; android.icu.text is in the framework since 24, with the same pattern letters and the same text. CODE_NOTES, "the logger's timestamp".
    private val timestampFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    private var logFile: File? = null
    @PublishedApi @Volatile internal var loggingOn = false
    // THE WRITER IS HELD OPEN, a deliberate departure (owner, 2026-09-02): five syscalls per line against one held writer plus flush, measured 1.177 ms against 0.170 ms for 32 lines. The file stays byte-identical - the open and the close go, not the durability. CODE_NOTES, "the held writer".
    private var writer: java.io.BufferedWriter? = null
    private var writtenBytes = 0L
    // The held handle is CLOSED on every path that makes it wrong: logging switched off, the file cleared, or the file rotated out from under it - an unlinked inode after clear() is the bug this guards. CODE_NOTES, LOGGER SLICE.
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
    // @Synchronized, the same monitor writeLine takes: logFile is written on the main thread and read on the synthesis and binder threads. GUARDED 2026-09-11 - it is the first line of the service's onCreate, and logging must never be why the app cannot speak. CODE_NOTES, LOGGER SLICE.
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
    // EVERY LINE USED TO ASK THE FILESYSTEM TWICE (owner, 2026-10-01): the count is BYTES now, exactly as UTF-8 writes them, so rotate() is asked only when the writer opens or the cap is reached. The file is byte-identical. CODE_NOTES, LOGGER SLICE.
    @PublishedApi @Synchronized internal fun writeLine(level: String, tag: String, msg: String) {
        // INFO REACHES LOGCAT TOO (2026-12-23): the recall on the update path is what a field report of "engines stop binding" turns on, and debug never reaches logcat. CODE_NOTES, LOGGER SLICE.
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
                // THE FILE EXPLAINS ITSELF (2026-12-24): written when the file is created and again after every rotation, so no part of the log is read without knowing what it is. CODE_NOTES, LOGGER SLICE.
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
    // WHAT A READER NEEDS TO KNOW BEFORE THE FIRST LINE. Short, and only what is not obvious from the line itself.
    private fun headerLines(): List<String> {
        // NO TIME IN THE HEADER (2026-12-25): the header is written as the first line is appended, so a time in it reads as a clock that went backwards. The first data line is the honest start. CODE_NOTES, LOGGER SLICE.
        return listOf(
            "# easy voice log, pid=" + android.os.Process.myPid() +
                ", format: <yyyy-MM-dd HH:mm:ss.SSS> [L] EasyVoice: <message>",
            "# Oldest first. The file rotates at 2 MB into easy_voice.log.1, .2 and .3, and Share logs" +
                " joins them into one file, oldest first. Lines beginning with # are this header."
        )
    }
    // THE SHAPE OF A PIECE OF TEXT, NEVER THE TEXT ITSELF (owner, 2026-12-25): he is blind and sends this log to other people, so a line prints how many characters, how many words and which script - the words stay on his phone. CODE_NOTES, LOGGER SLICE.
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
    // THE BYTE COUNT IS OKIO'S, not a counter of ours (owner, 2026-11-19): String.utf8Size() is the count Okio encodes by, and DataStore already ships Okio. Byte-identical, tools/verify/logger. CODE_NOTES, LOGGER SLICE.
    private val LINE_SEPARATOR_BYTES = System.lineSeparator().utf8Size()
    // THE MOVES ARE THE PLATFORM'S, AND A MOVE THAT FAILS SAYS SO (2026-12-30). File.renameTo answers false and
    // nothing else, so a rotation that could not shift a part left the four files where they were and said nothing
    // anywhere: the log the owner sends would then be missing the part the problem is in, and no line would say why.
    // okio's atomicMove carries the platform's exception, which goes to Log.e. VoiceStaging.kt and PiperSplit.kt:194
    // move their files this way.
    private fun rotate(file: File) {
        if (!file.exists() || file.length() < MAX_LOG_BYTES) return
        closeWriter()
        val parent = file.parent ?: return
        // The delete is okio's too, beside the moves (2026-12-31): delete(mustExist = false) is the same
        // "remove it if it is there" the exists() test and File.delete() spelled out.
        okio.FileSystem.SYSTEM.delete(File(parent, "easy_voice.log.3").toOkioPath())
        for (idx in 2 downTo 1) {
            val src = File(parent, "easy_voice.log.$idx")
            if (src.exists()) move(File(parent, "easy_voice.log.${idx + 1}"), src)
        }
        move(File(parent, "easy_voice.log.1"), file)
    }
    private fun move(to: File, from: File) {
        try {
            okio.FileSystem.SYSTEM.atomicMove(from.toOkioPath(), to.toOkioPath())
        } catch (ex: Exception) {
            Log.e("TtsLogger", "Failed to rotate " + from.name + " to " + to.name, ex)
        }
    }
    // THE MESSAGE IS BUILT ONLY WHEN IT WILL BE WRITTEN (owner, 2026-10-01): inline with a lambda, so nothing is joined and no lambda is allocated when logging is off. Every message expression was checked: none has a side effect. CODE_NOTES, LOGGER SLICE.
    inline fun debug(tag: String, msg: () -> String) { if (loggingOn) writeLine("D", tag, msg()) }
    fun info(tag: String, msg: String) = writeLine("I", tag, msg)
    fun error(tag: String, msg: String) = writeLine("E", tag, msg)
    fun errorWithStack(tag: String, msg: String, throwable: Throwable) = writeLine("E", tag, msg + "\n" + Log.getStackTraceString(throwable))
    private const val SHARE_FILE = "easy_voice_share.log"
    // COPY TAKES THE NEWEST PART, AND SAYS SO (owner, 2026-12-25): the joined log can reach 8 MB, so Copy takes the last 512 KB - the newest lines - and says so in its first line. Share sends everything. CODE_NOTES, LOGGER SLICE.
    private const val COPY_CHARS = 512 * 1024
    // The files a share or a copy sends, OLDEST FIRST, under the writer's own monitor so no rotation moves a file in the middle of the read. CODE_NOTES, LOGGER SLICE.
    @Synchronized private fun partsOldestFirst(): List<File>? {
        val file = logFile ?: return null
        val parent = file.parentFile ?: return null
        val parts = ArrayList<File>()
        for (idx in 3 downTo 1) { val part = File(parent, "easy_voice.log.$idx"); if (part.exists() && part.length() > 0L) parts.add(part) }
        if (file.exists() && file.length() > 0L) parts.add(file)
        return if (parts.isEmpty()) null else parts
    }
    // THE WHOLE LOG, OLDEST FIRST (2026-11-21): the file rotates at 2 MB, and Share used to send only the current one, so the part holding the problem stayed behind. They are joined into one file beside them. CODE_NOTES, LOGGER SLICE.
    @Synchronized fun shareFileOrNull(): File? {
        val parts = partsOldestFirst() ?: return null
        val file = logFile ?: return null
        if (parts.size == 1 && parts[0] == file) return file
        val joined = File(file.parentFile, SHARE_FILE)
        return try {
            // OKIO JOINS THEM (2026-12-31): its sink truncates the joined file and its source reads a part, the
            // same two calls the platform's FileOutputStream and FileInputStream made, in the library the app
            // already ships and the one its rotation uses.
            okio.FileSystem.SYSTEM.sink(joined.toOkioPath()).buffer().use { sink ->
                for (part in parts) okio.FileSystem.SYSTEM.source(part.toOkioPath()).buffer().use { sink.writeAll(it) }
            }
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
            for (part in parts) out.append(okio.FileSystem.SYSTEM.read(part.toOkioPath()) { readUtf8() })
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
        // Before truncating: the held writer has its own offset, so writing through it after the file is emptied would leave a hole of NUL bytes. CODE_NOTES, LOGGER SLICE.
        closeWriter()
        // The rotated files and the joined copy go too (2026-11-21): Share sends them, and "Clear logs" used to leave them behind. CODE_NOTES, LOGGER SLICE.
        file.parentFile?.let { parent ->
            for (idx in 1..3) try { okio.FileSystem.SYSTEM.delete(File(parent, "easy_voice.log.$idx").toOkioPath()) } catch (_: Throwable) {}
            try { okio.FileSystem.SYSTEM.delete(File(file.parentFile, SHARE_FILE).toOkioPath()) } catch (_: Throwable) {}
        }
        if (!file.exists()) return
        // The empty file is okio's sink opened and closed: the same truncate FileWriter(file, false).close() made.
        try { okio.FileSystem.SYSTEM.sink(file.toOkioPath()).close() } catch (ex: IOException) { Log.e("TtsLogger", "Failed to clear log", ex) }
    }
}
