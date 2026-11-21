// Old logger vs new logger: the same random operations, then every log file
// compared byte for byte. See run.sh.
import java.io.File

object FakeClock {
    var t = 1_700_000_000_000L
    fun now(): java.util.Date { t += 7; return java.util.Date(t) }
    // The same tick for a java.time logger (2026-10-07).
    fun nowLocal(): java.time.LocalDateTime { t += 7; return java.time.LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(t), java.time.ZoneId.systemDefault()) }
    // And for the ICU logger (2026-11-06): epoch milliseconds.
    fun nowMillis(): Long { t += 7; return t }
    // EV_CLOCK_BASE moves the start, so a run can cross a DST change.
    val base: Long = System.getenv("EV_CLOCK_BASE")?.takeIf { it.isNotEmpty() }?.toLong() ?: 1_700_000_000_000L
    // A DST run keeps every line: clear() would wipe the lines before the change.
    val keepAll = System.getenv("EV_CLOCK_BASE")?.isNotEmpty() == true
}

fun main(args: Array<String>) {
    val root = File(args[0])
    val ops = args[1].toInt()
    val pool = listOf(
        "onLoadLanguage: hin IND", "speak 1: नमस्ते आप कैसे हैं", "કેમ છો મજામાં",
        "emoji 😀👍🏽 🇮🇳 family 👨‍👩‍👧", "lone high \uD800 end", "lone low \uDC00 x",
        "trailing high \uD83D", "", "a".repeat(250), "मराठी ".repeat(40), "tab\tnl\nmid")
    var shares = 0; var shareBad = 0; var joinedShares = 0
    val rnd = java.util.Random(args[2].toLong())
    val plan = ArrayList<Int>()
    repeat(ops) { plan.add(rnd.nextInt(1000)) }
    fun run(dir: File, which: String) {
        dir.deleteRecursively(); dir.mkdirs()
        FakeClock.t = FakeClock.base
        val ctx = android.content.Context(dir)
        val r = java.util.Random(args[2].toLong() + 1)
        if (which == "old") { old.EasyVoiceLogger.init(ctx); old.EasyVoiceLogger.setLoggingEnabled(true) }
        else { new.EasyVoiceLogger.init(ctx); new.EasyVoiceLogger.setLoggingEnabled(true) }
        for (p in plan) {
            val msg = pool[r.nextInt(pool.size)] + " " + p
            when {
                // Since 2026-11-21 "Clear logs" removes the rotated files too: the
                // old logger is given that one rule here, so the rest compares.
                p < 3 -> if (FakeClock.keepAll) {} else if (which == "old") {
                    old.EasyVoiceLogger.clear()
                    for (idx in 1..3) File(dir, "logs/easy_voice.log.$idx").delete()
                } else new.EasyVoiceLogger.clear()
                // Share (new only): the rotated files and the current one, oldest
                // first, joined; just the current file when nothing rotated.
                p in 8..11 -> if (which == "new") {
                    val want = java.io.ByteArrayOutputStream()
                    val parts = (3 downTo 1).map { File(dir, "logs/easy_voice.log.$it") } + File(dir, "logs/easy_voice.log")
                    for (f in parts) if (f.exists() && f.length() > 0L) want.write(f.readBytes())
                    if (parts.count { it.exists() && it.length() > 0L } > 1) joinedShares++
                    val got = new.EasyVoiceLogger.shareFileOrNull()
                    shares++
                    if (want.size() == 0) { if (got != null) { shareBad++; if (shareBad <= 3) println("DIFF: share gave a file with no log") } }
                    else if (got == null || !got.readBytes().contentEquals(want.toByteArray())) {
                        shareBad++; if (shareBad <= 3) println("DIFF: shared ${got?.length()} bytes, the log is ${want.size()}")
                    }
                }
                p < 8 -> { val on = p % 2 == 0; if (which == "old") old.EasyVoiceLogger.setLoggingEnabled(on) else new.EasyVoiceLogger.setLoggingEnabled(on) }
                p < 500 -> if (which == "old") old.EasyVoiceLogger.debug("EasyVoice", msg) else new.EasyVoiceLogger.debug("EasyVoice") { msg }
                else -> if (which == "old") old.EasyVoiceLogger.error("EasyVoice", msg) else new.EasyVoiceLogger.error("EasyVoice", msg)
            }
        }
        if (which == "old") old.EasyVoiceLogger.setLoggingEnabled(false) else new.EasyVoiceLogger.setLoggingEnabled(false)
    }
    val a = File(root, "old"); val b = File(root, "new")
    run(a, "old"); run(b, "new")
    var bad = 0; var bytes = 0L; var files = 0
    for (name in listOf("easy_voice.log", "easy_voice.log.1", "easy_voice.log.2", "easy_voice.log.3")) {
        val fa = File(a, "logs/$name"); val fb = File(b, "logs/$name")
        if (fa.exists() != fb.exists()) { println("DIFF: $name exists in only one"); bad++; continue }
        if (!fa.exists()) continue
        files++; bytes += fa.length()
        if (!fa.readBytes().contentEquals(fb.readBytes())) { println("DIFF: $name (${fa.length()} vs ${fb.length()} bytes)"); bad++ }
    }
    // #2: with logging off the message must not even be built.
    var built = 0
    new.EasyVoiceLogger.setLoggingEnabled(false)
    new.EasyVoiceLogger.debug("EasyVoice") { built++; "x" }
    new.EasyVoiceLogger.setLoggingEnabled(true)
    new.EasyVoiceLogger.debug("EasyVoice") { built++; "x" }
    new.EasyVoiceLogger.setLoggingEnabled(false)
    if (built != 1) { println("DIFF: message built $built times, want 1 (only while logging is on)"); bad++ }
    bad += shareBad
    println("$ops operations, $files files, $bytes bytes, $shares shares checked ($joinedShares of them joined files): " + (if (bad == 0) "IDENTICAL" else "$bad DIFFER"))
    kotlin.system.exitProcess(if (bad == 0) 0 else 1)
}
