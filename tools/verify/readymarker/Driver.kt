// THE MARKER AS TWO THREADS SEE IT (2026-12-29). The app has two threads on one file: ready() reads
// "lang-<code>.ready" from the fetch half on Dispatchers.IO, and compileLanguage writes it on eSpeak NG's
// thread. The write used to be File.writeText, which truncates before it writes, so a read landing in that
// window saw a short or empty marker, said "not ready", and fetched the language again.
//
// This drives the app's own ready(), writeReadyMarker(), publish() and compileLanguage() - lifted above by
// gen.py - with a real reader thread against a real file, so what is asserted is a file's contents over time
// and not a comment. The marker's CONTENT is what is watched, because that is what ready() compares: the
// reader records every distinct state it ever saw, and the case is "no state but whole old, whole new, or
// absent".
//
// THE WINDOW IS WIDENED BY THE FIXTURE, NOT BY THE CODE (the lesson of native-exports.sh: a control must be
// built from the shape production produces). The marker here is a few megabytes long instead of the 64-character
// SHA-256 the app writes, because a 64-byte write is too short for any reader to land inside reliably. The code
// path is the app's own, unchanged; only the number of bytes it carries is larger, so a reader that lands
// mid-write lands in the same window it would on a phone and has time to look. What that does NOT prove: that
// a 64-byte write is atomic - it is not, and nothing here claims it is. It proves that the write the app makes
// is published by a move, which is atomic for any length.
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

// The app's own two vars, declared here because the halves that use them are not lifted.
private var catalogLoaded: Catalog? = null
private var espeakVoiceSet: String? = null

// The app's logger, printing instead of writing a file.
object EasyVoiceLogger {
    const val TAG = "PiperEngine"
    fun error(tag: String, message: String) { println("  app log: " + message) }
}

// The dictionary's digest, for the branch this fixture never takes (dict "-" means there is no dictionary).
fun sha256Of(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    FileInputStream(file).use { input ->
        val buffer = ByteArray(1 shl 16)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

// THE MARKER'S LENGTH IN THE RACE CASE. See the header: the fixture's length, not the app's.
private const val CHARS = 4 * 1024 * 1024
// How many replacements the writer makes while the reader is running.
private const val WRITES = 40

fun main() {
    var fails = 0
    val notes = ArrayList<String>()
    fun check(ok: Boolean, what: String) {
        if (ok) println("ok    " + what) else { println("FAIL  " + what); fails++; notes.add(what) }
    }

    val root = File(System.getProperty("java.io.tmpdir"), "ev-verify-readymarker-" + ProcessHandle.current().pid())
    root.deleteRecursively(); root.mkdirs()
    val oldSha = "a".repeat(CHARS)
    val newSha = "b".repeat(CHARS)
    val oldOne = LanguageData("en", "lang/en", "-", oldSha, 0L, emptyList())
    val newOne = LanguageData("en", "lang/en", "-", newSha, 0L, emptyList())

    // ---- 1. a first write: whole, on its own name, no .part left ------------------------------------
    val first = File(root, "first"); first.mkdirs()
    check(!ready(first, newOne), "with no marker at all, ready() answers false")
    writeReadyMarker(first, newOne)
    val firstMarker = File(first, "lang-en.ready")
    check(firstMarker.isFile && firstMarker.readText() == newSha, "the first write leaves the marker whole")
    check(!File(first, "lang-en.ready.part").exists(), "the first write leaves no .part behind")
    check(ready(first, newOne), "after the first write, ready() answers true")

    // ---- 2. the harm, stated: a short marker is what ready() calls "not ready" -----------------------
    // This is the state the reader is watching for, written here by the fixture so the case below is about
    // something that really is the defect: the app fetches the language again for exactly this.
    val shortDir = File(root, "short"); shortDir.mkdirs()
    File(shortDir, "lang-en.ready").writeText(newSha.substring(0, CHARS / 2))
    check(!ready(shortDir, newOne), "a marker cut short answers not ready, which is the redundant fetch")

    // ---- 3. a replacement under a reader: the name is never half-written ------------------------------
    val race = File(root, "race"); race.mkdirs()
    val marker = File(race, "lang-en.ready")
    writeReadyMarker(race, oldOne)          // the previous complete marker, by the app's own path

    val stop = AtomicBoolean(false)
    val writing = AtomicBoolean(false)
    val sawOld = AtomicInteger(); val sawNew = AtomicInteger(); val sawAbsent = AtomicInteger()
    val sawEmpty = AtomicInteger(); val sawShort = AtomicInteger(); val sawWhole = AtomicInteger()
    val readsDuringWrite = AtomicInteger()
    val readyTrue = AtomicInteger(); val readyFalse = AtomicInteger()
    val samples = ArrayList<String>()
    val reads = AtomicInteger()

    val reader = Thread {
        while (!stop.get()) {
            val during = writing.get()
            // THE LENGTH FIRST, AND IT IS THE SHARP QUESTION: a marker that is not exactly CHARS long is a
            // marker a reader could catch mid-write, and stat answers in microseconds - so the loop looks
            // thousands of times inside one write instead of a handful, and a partial length is reported with
            // the length it saw. The content is read only when the length is right, which is what ready() does
            // with it.
            val here = marker.isFile
            val len = if (here) marker.length() else -1L
            reads.incrementAndGet()
            if (during) readsDuringWrite.incrementAndGet()
            if (!here) { sawAbsent.incrementAndGet(); continue }
            when {
                len == 0L -> { sawEmpty.incrementAndGet(); if (samples.size < 3) samples.add("empty") }
                len != CHARS.toLong() -> { sawShort.incrementAndGet(); if (samples.size < 3) samples.add("len=" + len) }
                else -> {
                    sawWhole.incrementAndGet()
                    // THE CONTENT AND ready() COST A FULL READ EACH, so they are asked for every sixteenth
                    // whole-length look: the length probe is the coverage, and this is the confirmation that
                    // the bytes under it are one marker and not another.
                    if (reads.get() % 16 != 0) continue
                    val text = try { marker.readText() } catch (ex: Exception) { null }
                    when (text) {
                        oldSha -> sawOld.incrementAndGet()
                        newSha -> sawNew.incrementAndGet()
                        null -> { sawShort.incrementAndGet(); if (samples.size < 3) samples.add("unreadable") }
                        else -> { sawShort.incrementAndGet(); if (samples.size < 3) samples.add("len=" + text.length) }
                    }
                    // THE APP'S OWN READER, DRIVEN TOO: ready() is the function whose answer costs the extra fetch.
                    if (ready(race, newOne)) readyTrue.incrementAndGet() else readyFalse.incrementAndGet()
                }
            }
        }
    }
    reader.isDaemon = true
    reader.start()
    Thread.sleep(50)
    for (i in 0 until WRITES) {
        writing.set(true)
        val answer = compileLanguage(race, if (i % 2 == 0) newOne else oldOne)
        writing.set(false)
        if (answer != null) {
            println("FAIL  compileLanguage answered " + answer.label())
            fails++; notes.add("compileLanguage answered " + answer.label())
        }
    }
    stop.set(true)
    reader.join()

    check(sawShort.get() == 0 && sawEmpty.get() == 0,
        "the marker was never seen half-written over " + reads.get() + " reads (short=" + sawShort.get() +
            " empty=" + sawEmpty.get() + ", whole=" + sawWhole.get() + (if (samples.isEmpty()) "" else " " + samples) + ")")
    check(readsDuringWrite.get() > 0,
        "the reader was reading while a write was in flight (" + readsDuringWrite.get() + " reads)")
    check(sawOld.get() > 0 && sawNew.get() > 0,
        "the reader saw both the previous and the new marker (old=" + sawOld.get() + " new=" + sawNew.get() +
            " absent=" + sawAbsent.get() + ")")
    check(!File(race, "lang-en.ready.part").exists(), "the last replacement left no .part behind")
    check(marker.readText() == oldSha, "the last write's marker is the one on the name, whole")
    check(readyTrue.get() > 0 && readyFalse.get() > 0,
        "the app's own ready() answered both ways across the change (true=" + readyTrue.get() +
            " false=" + readyFalse.get() + ")")

    for (n in notes) println("FAIL  " + n)
    val cases = 9
    if (fails == 0) {
        println("HARNESS VERDICT: PASS readymarker cases=" + cases + " fails=0 reads=" + reads.get())
    } else {
        println("HARNESS VERDICT: FAIL readymarker cases=" + cases + " fails=" + fails)
        kotlin.system.exitProcess(1)
    }
}
