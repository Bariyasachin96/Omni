// The restored logger, checked by behaviour rather than by comparison with a
// past build. See run.sh for what each check stands for.
import java.io.File

object FakeClock {
    var t = 1_700_000_000_000L
    fun reset() { t = 1_700_000_000_000L }
    fun nowMillis(): Long { t += 7; return t }
}

private var bad = 0
private var checks = 0
private fun fail(m: String) { println("FAIL: " + m); bad++; checks++ }
private fun ok(m: String) { println("ok   " + m); checks++ }
private fun expect(cond: Boolean, m: String) { if (cond) ok(m) else fail(m) }

private val LINE = Regex("""^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3} \[[DEWI]\] EasyVoice: .*""")
private const val HEAD = "# easy voice log, "
private const val HEAD2 = "# Oldest first."

private fun parts(dir: File): List<File> {
    val logs = File(dir, "logs")
    return (3 downTo 1).map { File(logs, "easy_voice.log.$it") } + File(logs, "easy_voice.log")
}

private fun joined(dir: File): String {
    val out = StringBuilder()
    for (f in parts(dir)) if (f.exists() && f.length() > 0L) out.append(f.readText())
    return out.toString()
}

// THE LOGGER IS ONE OBJECT FOR THE WHOLE PROCESS, so each run in this file has to
// start it again: the file it was given, the writer it holds and the flag are put back
// to their first values. Without this the second run would write into the first run's
// directory and the determinism check would compare a run with itself.
private fun resetLogger() {
    val c = Class.forName("new.EasyVoiceLogger")
    val inst = c.getField("INSTANCE").get(null)
    fun set(name: String, v: Any?) {
        val f = c.getDeclaredField(name); f.isAccessible = true
        when (v) {
            null -> f.set(inst, null)
            is Long -> f.setLong(inst, v)
            is Boolean -> f.setBoolean(inst, v)
            else -> f.set(inst, v)
        }
    }
    set("logFile", null); set("writer", null); set("writtenBytes", 0L); set("loggingOn", false)
}

// 200 lines of a fixed shape: long enough to rotate at the harness's 4096-byte cap.
private fun writeMany(dir: File, n: Int) {
    resetLogger()
    val ctx = android.content.Context(dir)
    new.EasyVoiceLogger.init(ctx)
    new.EasyVoiceLogger.setLoggingEnabled(true)
    for (i in 1..n) new.EasyVoiceLogger.debug("EasyVoice") {
        "line " + i + " engine=com.google.android.tts state=ready field=" + "x".repeat(40)
    }
    new.EasyVoiceLogger.setLoggingEnabled(false)
}

fun main(args: Array<String>) {
    val root = File(args[0]); root.deleteRecursively(); root.mkdirs()
    val sampleDir = File(args[1]); sampleDir.deleteRecursively(); sampleDir.mkdirs()

    // ---- 1. LOGGING OFF: no file, and the message is not even built ----
    val offCtx = android.content.Context(File(root, "off"))
    new.EasyVoiceLogger.init(offCtx)
    var built = 0
    new.EasyVoiceLogger.debug("EasyVoice") { built++; "x" }
    new.EasyVoiceLogger.error("EasyVoice", "x")
    expect(!File(root, "off/logs/easy_voice.log").exists(), "logging off writes no file")
    expect(built == 0, "logging off never builds the message (built " + built + " times)")

    // ---- 2. THE FILE: header, line format, rotation, order ----
    FakeClock.reset()
    writeMany(File(root, "a"), 200)
    val a = File(root, "a")
    val current = File(a, "logs/easy_voice.log")
    val rotated = File(a, "logs/easy_voice.log.1")
    expect(current.exists(), "logging on writes easy_voice.log")
    expect(rotated.exists(), "the file rotated into easy_voice.log.1 at the cap")
    // A MISSING PART IS A FAILED CHECK, NOT A CRASH (2026-12-25). These reads were unconditional, so
    // a logger that stopped rotating threw out of main and the run ended with a stack trace and no
    // verdict - which reads like a broken harness rather than a broken logger. The EV_NEG=bigcap
    // control found it: with the cap raised nothing rotates and the old code died on the .1 read.
    val cur = if (current.exists()) current.readText().split("\n").filter { it.isNotEmpty() } else emptyList()
    val rot = if (rotated.exists()) rotated.readText().split("\n").filter { it.isNotEmpty() } else emptyList()
    expect(cur.size >= 2 && cur[0].startsWith(HEAD), "the current file starts with the header line")
    expect(cur.size >= 2 && cur[1].startsWith(HEAD2), "the header's second line says what the order is")
    expect(rot.size >= 2 && rot[0].startsWith(HEAD), "a rotated part starts with the same header")
    val body = cur.filter { !it.startsWith("#") }
    expect(body.isNotEmpty() && body.all { LINE.matches(it) }, "every line is <time> [L] EasyVoice: <message>")
    expect(body.isNotEmpty() && body.last().contains("line 200 "), "the newest line is last in the current file")
    expect(current.length() <= 4096L + 200L, "the current file stays at the cap (it is " + current.length() + " bytes)")

    // ---- 3. SHARE: the parts joined, oldest first, byte for byte ----
    val want = joined(a)
    val got = new.EasyVoiceLogger.shareFileOrNull()
    expect(got != null && got.readText() == want, "Share joins the parts oldest first (" + (got?.length() ?: 0) + " bytes)")

    // ---- 4. COPY: the whole text, and over the cap the last part with a first line that says so ----
    val full = new.EasyVoiceLogger.textForCopy(1_000_000)
    expect(full == want, "Copy with room returns the whole log")
    val tail = new.EasyVoiceLogger.textForCopy(500)
    val tailLines = tail?.split("\n")?.filter { it.isNotEmpty() } ?: emptyList()
    expect(tailLines.isNotEmpty() && tailLines[0].startsWith("# the last "), "Copy over its cap says it is the last part, on its first line")
    expect(tailLines.isNotEmpty() && tailLines.last() == (want.split("\n").filter { it.isNotEmpty() }.last()),
        "Copy over its cap ends with the log's newest line")

    // ---- 5. CLEAR: the log, its rotations and the share copy all go ----
    new.EasyVoiceLogger.clear()
    val left = parts(a).filter { it.exists() && it.length() > 0L }
    expect(left.isEmpty(), "Clear empties the log and removes the rotations and the share copy")
    new.EasyVoiceLogger.setLoggingEnabled(true)
    new.EasyVoiceLogger.debug("EasyVoice") { "after clear" }
    new.EasyVoiceLogger.setLoggingEnabled(false)
    val after = if (current.exists()) current.readText().split("\n").filter { it.isNotEmpty() } else emptyList()
    expect(after.isNotEmpty() && after[0].startsWith(HEAD), "a log written after Clear starts with the header again")

    // ---- 6. SHAPE: characters, words, script - and never the words ----
    val hindi = "नमस्ते आप कैसे हैं"
    expect(new.EasyVoiceLogger.shape(hindi) == "chars=18 words=4 script=DEVANAGARI", "shape() names a Devanagari text's size and script: " + new.EasyVoiceLogger.shape(hindi))
    expect(new.EasyVoiceLogger.shape("hello world") == "chars=11 words=2 script=LATIN", "shape() names a Latin text's size and script")
    expect(new.EasyVoiceLogger.shape("") == "chars=0 words=0 script=-", "shape() of empty text")
    expect(new.EasyVoiceLogger.shape(null) == "chars=0 words=0 script=-", "shape() of null")
    expect(!new.EasyVoiceLogger.shape(hindi).contains("नमस्ते"), "shape() never carries the words themselves")

    // ---- 7. TWO IDENTICAL RUNS PRODUCE IDENTICAL FILES ----
    // Two fresh runs, not the one above: that one was cleared on purpose in check 5.
    FakeClock.reset()
    writeMany(File(root, "c"), 200)
    FakeClock.reset()
    writeMany(File(root, "d"), 200)
    val c = File(root, "c"); val d = File(root, "d")
    var same = true
    for (name in listOf("easy_voice.log", "easy_voice.log.1", "easy_voice.log.2", "easy_voice.log.3")) {
        val fa = File(c, "logs/$name"); val fb = File(d, "logs/$name")
        if (fa.exists() != fb.exists()) { same = false; fail("$name exists in one run only") }
        else if (fa.exists() && fa.readText() != fb.readText()) { same = false; fail("$name differs between two identical runs") }
    }
    if (same) ok("two identical runs write identical files")

    // ---- THE SAMPLE THE OWNER'S LOG WILL LOOK LIKE ----
    writeSample(sampleDir)

    // A VERDICT LINE, BECAUSE THE GATE READS THIS AND NOTHING ELSE (2026-12-25). This harness
    // printed "ok   logger" and exited 0, and tools/ci/harness-run.sh treats a run that exits 0
    // without a HARNESS VERDICT line as a RED - rightly: an exit code is not a measurement, and
    // a number nobody can quote is a number nobody can hold to account. So it was red on every
    // run while every one of its checks passed, which is the shape of a red that stops being read.
    // The count is printed with the verdict so the figure can move down as well as up.
    if (bad == 0) println("HARNESS VERDICT: PASS logger checks=$checks fails=0")
    else println("HARNESS VERDICT: FAIL logger checks=$checks fails=$bad")
    kotlin.system.exitProcess(if (bad == 0) 0 else 1)
}

// A short log in the shape the app writes: the build, every engine's state, a
// voice being set, a piece of text going out (as a shape, not as words), the
// phone-speaker route, and one error. Then enough filler to rotate once, so a
// reader sees a part and a current file.
private fun writeSample(dir: File) {
    resetLogger()
    val ctx = android.content.Context(dir)
    // A time a reader recognises, so the sample reads like a log from this morning
    // rather than one from 2023 (the checks above use a fixed epoch of their own).
    FakeClock.t = 1_798_175_462_000L
    new.EasyVoiceLogger.init(ctx)
    new.EasyVoiceLogger.setLoggingEnabled(true)
    val L = new.EasyVoiceLogger
    L.debug("EasyVoice") { "Logging on: Easy Voice 1.0 build 1251, Android 15 (API 35)" }
    L.debug("EasyVoice") { "onCreate Version Name: 1.0 Version Code: 1251" }
    L.debug("EasyVoice") { "engine com.google.android.tts: ready" }
    L.debug("EasyVoice") { "engine com.samsung.android.tts: restoring, a restore is running" }
    L.debug("EasyVoice") { "engine com.vnspeak.autotts: not ready, refused hi-IN (the engine has no data for it)" }
    L.debug("EasyVoice") { "setLanguage(hi_IN) = 0; on com.google.android.tts" }
    L.debug("EasyVoice") { "setVoice(hi-in-x-hie-local) = 0; the engine's own default for hi_IN" }
    L.debug("EasyVoice") { "Speak: " + L.shape("नमस्ते आप कैसे हैं") + " id: utt_1" }
    L.debug("EasyVoice") { "speak 1: " + L.shape("hello, this is the screen being read") + " id=utt_1_1 engine=com.google.android.tts" }
    L.error("EasyVoice", "phone speaker: asked again (the route changed; Android was using Bluetooth): asked")
    L.error("EasyVoice", "com.google.android.tts is connected and answering -- kept, not restored (client 3, listed 41 voices)")
    L.error("EasyVoice", "foreground service refused: java.lang.SecurityException: Not allowed to start service")
    L.debug("EasyVoice") { "playback ended: 24000 Hz, buffer 20 ms; pieces 3, samples 14400; producer gap max 12 ms" }
    for (i in 1..40) L.debug("EasyVoice") { "line " + i + " filler to rotate the file once: engine=com.google.android.tts state=ready" }
    L.setLoggingEnabled(false)
    val copy = new.EasyVoiceLogger.textForCopy(600) ?: ""
    File(dir, "copy-tail.txt").writeText(copy)
    File(dir, "README.txt").writeText(
        "What each file is, for the owner's log after the switch is turned on:\n\n" +
        "easy_voice.log.1  the part that rotated out first (the oldest lines), header at its top\n" +
        "easy_voice.log    the current file (the newest lines), header at its top\n" +
        "copy-tail.txt     what Copy puts on the clipboard when the log is longer than 512 KB:\n" +
        "                  its first line says how much of the file it is, and Share sends everything\n\n" +
        "Clear logs empties the log, removes .1 .2 .3 and the share copy; the next line written\n" +
        "starts the file again with the header.\n")
}
