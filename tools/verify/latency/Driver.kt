package latency

// THE LATENCY HARNESS'S WINDOW: OUR KOTLIN AGAINST THE RECORDED C++ CORE (2026-12-26).
//
// WHAT IT MEASURES. The work that must finish before speakChunk(true) runs on the mix
// path: buildMixChunks through processDirect, then one detection per chunk. It times
// the PORT, through PortDirect -- the seam the service itself reads through -- so the
// subject is the code the phone runs, not a copy of it and not a model of it.
//
// WHAT IT COMPARES, and why the comparison is not decoration. A latency figure whose
// subject changed is not comparable to the old one unless the two did the same work.
// So before any number is printed, the port's own answers are held against what the
// C++ core answered for the same texts (reference/latency.record.gz, recorded by
// record.sh while the core still existed): the chunk list, each chunk's fold and span
// triples, and the whole record array. Green means "this is the same work, timed on
// the other implementation"; a difference means the number would be a number about
// something else, and the harness says FAIL instead of printing it.
//
// THE REFERENCE IS NOT THE PORT. It was recorded from tts_engine_core.cpp through its
// own JNI entry points at the commit in its header, and it is committed in this
// repository. Nothing here records an answer from the port and compares the port to
// it, which would be a harness that can only ever be green.
//
// THE STATE IS PART OF THE MEASUREMENT. The setters are published once, before any
// text, and the sequence per text is the one record.sh ran: S (detect off), D
// (foldAndSpans per chunk), O (detect on). A not-sure unit is read in the language the
// script was last read in, and that state is process-wide, so a different order is a
// different program (oldnewreplay/DECISIONS.md, F2) -- which is also why the warm-up
// pass below is part of the sequence and not an optimisation.
import com.sachinbaria.easyvoice.EngineSettings
import com.sachinbaria.easyvoice.PortDirect
import java.io.File
import java.util.zip.GZIPInputStream

private val SIZES = intArrayOf(1, 2, 3, 5, 10, 20, 30, 60)
private const val TIMED_PASSES = 7
private const val SHOWN = 6          // differences printed in full per section

private class Answer(val seg: List<String>, val det: List<String>, val one: List<String>,
                     val bytes: Long, val units: Long, val chunks: Int)

private fun die(msg: String): Nothing {
    println("FAIL latency: $msg")
    println("HARNESS VERDICT: FAIL latency texts=0 chunks=0 fields=0 differ=1")
    System.exit(1)
    // Unreachable, and written out because a function declared Nothing has to END in a
    // divergence for the compiler to accept it -- System.exit answers Unit.
    throw IllegalStateException(msg)
}

private fun publish() {
    // The four setters, once, exactly as record.sh published them.
    EngineSettings.setLanguageHints(arrayOf("en", "gu", "hi", "mr"))
    EngineSettings.setDetectSets(arrayOf("eng", "guj", "hin", "mar"), arrayOf("en", "gu", "hi", "mr"))
    EngineSettings.setIsoMap(
        arrayOf("hi", "en", "gu", "mr", "ru", "uk", "ar", "ur", "fa", "zh", "ja", "ko", "th", "ta", "bn", "ne"),
        arrayOf("hin", "eng", "guj", "mar", "rus", "ukr", "ara", "urd", "fas", "zho", "jpn", "kor", "tha", "tam", "ben", "nep"))
    EngineSettings.setReadingSettings(
        arrayOf("eng", "guj", "mix", "eng", "eng", "eng", "eng"), intArrayOf(0, 0, 0, 1, 0, 1, 1, 1, 0, 0))
}

private fun reading(detect: Boolean) {
    EngineSettings.setReadingSettings(
        arrayOf("eng", "guj", "mix", "eng", "eng", "eng", "eng"),
        intArrayOf(0, 0, 0, 1, 0, 1, 1, 1, if (detect) 1 else 0, 0))
}

// The chunk texts out of processDirect's flat record array: a field count, then
// type / kind / lang / text [...].
private fun chunkTexts(rec: List<String>): List<String> {
    val out = ArrayList<String>()
    var at = 0
    while (at < rec.size) {
        val n = rec[at].toIntOrNull() ?: 0
        if (n >= 4 && at + 4 < rec.size) out.add(rec[at + 4])
        at += 1 + if (n > 0) n else 0
    }
    return out
}

private fun buildText(paragraphs: List<String>, n: Int): String {
    val b = StringBuilder()
    for (i in 0 until n) {
        b.append(paragraphs[i % paragraphs.size])
        b.append("\n\n")
    }
    return b.toString()
}

private fun unitsOf(s: String): Long {
    var units = 0L
    var i = 0
    while (i < s.length) {
        val cp = s.codePointAt(i)
        units += if (cp >= 0x10000) 2 else 1
        i += Character.charCount(cp)
    }
    return units
}

// The reference, and what it says it is. A reference that cannot name its own arm and
// its own pin is not a reference this harness will measure against.
private class Reference(val arm: String, val appCommit: String, val core: String, val cld2: String,
                        val answers: Map<Int, Answer>)

private fun loadReference(path: String): Reference {
    val file = File(path)
    if (!file.isFile) die("no reference at $path -- record.sh writes it while the C++ core exists, " +
        "and this harness will not run without one (a skip here would be a green that measured nothing)")
    val lines = ArrayList<String>()
    try {
        GZIPInputStream(file.inputStream().buffered()).bufferedReader(Charsets.UTF_8).use { r ->
            while (true) lines.add(r.readLine() ?: break)
        }
    } catch (t: Throwable) {
        die("the reference at $path could not be read as gzip: $t")
    }
    var format = ""; var arm = ""; var app = ""; var core = ""; var cld2 = ""
    val answers = HashMap<Int, Answer>()
    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        if (line.startsWith("@")) {
            val f = line.split("\t")
            when (f[0]) {
                "@format" -> format = f.getOrElse(1) { "" }
                "@arm" -> arm = f.getOrElse(1) { "" }
                "@app-commit" -> app = f.getOrElse(1) { "" }
                "@core" -> core = f.getOrElse(1) { "" } + " " + f.getOrElse(2) { "" }
                "@cld2-commit" -> cld2 = f.getOrElse(1) { "" }
            }
            i++
            continue
        }
        if (line.isEmpty()) { i++; continue }
        val f = line.split("\t")
        when (f[0]) {
            "T" -> {
                val p = f[1].toInt()
                answers[p] = Answer(emptyList(), emptyList(), emptyList(),
                    f[2].toLong(), f[3].toLong(), f[4].toInt())
                i++
            }
            "S", "D", "O" -> {
                val p = f[1].toInt(); val n = f[2].toInt()
                val body = lines.subList(i + 1, minOf(i + 1 + n, lines.size))
                if (body.size != n) die("the reference at $path is truncated: ${f[0]} $p says $n fields and ${body.size} follow")
                val a = answers[p] ?: die("the reference has ${f[0]} for text $p with no T line")
                answers[p] = when (f[0]) {
                    "S" -> Answer(body, a.det, a.one, a.bytes, a.units, a.chunks)
                    "D" -> Answer(a.seg, body, a.one, a.bytes, a.units, a.chunks)
                    else -> Answer(a.seg, a.det, body, a.bytes, a.units, a.chunks)
                }
                i += 1 + n
            }
            else -> die("the reference at $path has a row that is neither a header, T, S, D nor O: [" +
                line.take(60) + "]")
        }
    }
    if (format != "1") die("the reference at $path states format [$format], and this harness reads format 1")
    if (arm.isEmpty()) die("the reference at $path does not say which arm it recorded")
    if (answers.size != SIZES.size) die("the reference holds ${answers.size} texts and this harness times ${SIZES.size}")
    for (p in SIZES) if (answers[p] == null) die("the reference has no answer for a $p-paragraph text")
    return Reference(arm, app, core, cld2, answers)
}

private class Diff(val name: String, val detail: String)

fun main(args: Array<String>) {
    val textsPath = System.getProperty("ev.texts") ?: args.getOrNull(0)
        ?: die("no texts file: pass it as the first argument or -Dev.texts=<path>")
    val refPath = System.getProperty("ev.ref") ?: args.getOrNull(1)
        ?: die("no reference: pass it as the second argument or -Dev.ref=<path>")
    val paragraphs = File(textsPath).takeIf { it.isFile }?.readLines(Charsets.UTF_8)
        ?.filter { it.isNotBlank() && !it.startsWith("#") } ?: die("no texts file at $textsPath")
    if (paragraphs.isEmpty()) die("no paragraphs to read in $textsPath")
    val ref = loadReference(refPath)

    println("subject:   our Kotlin PortDirect.records + PortDirect.foldAndSpans " +
        "(app/src/main/java/com/sachinbaria/easyvoice/PortDirect.kt)")
    println("against:   the C++ core's recorded answers, $refPath")
    println("pinned at: app ${ref.appCommit.take(8)}, ${ref.core.take(80)}, CLD2 ${ref.cld2.take(8)}")
    println("           ${ref.arm}")
    publish()

    // The sequence, once per text: S, D, O. Timed when `timing` is not null.
    fun run(p: Int, timing: DoubleArray?): Answer {
        val text = buildText(paragraphs, p)
        var t0 = 0L
        if (timing != null) t0 = System.nanoTime()
        reading(false)
        val seg = PortDirect.records(text).toList()
        if (timing != null) { timing[0] = (System.nanoTime() - t0) / 1e6; t0 = System.nanoTime() }
        val det = ArrayList<String>()
        for (c in chunkTexts(seg)) {
            if (c.isEmpty()) continue
            det.addAll(PortDirect.foldAndSpans(c, false).toList())
        }
        if (timing != null) { timing[1] = (System.nanoTime() - t0) / 1e6; t0 = System.nanoTime() }
        reading(true)
        val one = PortDirect.records(text).toList()
        if (timing != null) { timing[2] = (System.nanoTime() - t0) / 1e6 }
        return Answer(seg, det, one, text.toByteArray(Charsets.UTF_8).size.toLong(), unitsOf(text),
            chunkTexts(seg).size)
    }

    // THE WARM-UP IS PART OF THE SEQUENCE, not a courtesy to the JIT: the recorded
    // answers are the second pass, so the state the first timed pass starts from is the
    // state the recorder's recorded pass started from.
    for (p in SIZES) run(p, null)

    val diffs = ArrayList<Diff>()
    var compared = 0
    var differ = 0
    var chunks = 0
    val samples = HashMap<Int, ArrayList<DoubleArray>>()
    for (p in SIZES) samples[p] = ArrayList()

    fun hold(what: String, p: Int, port: List<String>, rec: List<String>) {
        compared += port.size
        val shown = ArrayList<String>()
        if (port.size != rec.size) {
            differ++
            shown.add("$what size: port ${port.size}, recorded ${rec.size}")
        }
        for (k in 0 until minOf(port.size, rec.size)) {
            if (port[k] == rec[k]) continue
            differ++
            if (shown.size < SHOWN) shown.add("$what field $k: port [${port[k].take(60)}] recorded [${rec[k].take(60)}]")
        }
        if (shown.isNotEmpty()) {
            diffs.add(Diff("p$p/$what", shown.first()))
            for (s in shown) println("FAIL  text $p  $s")
        }
    }

    for (pass in 0 until TIMED_PASSES) {
        for (p in SIZES) {
            val t = DoubleArray(3)
            val a = run(p, t)
            samples[p]!!.add(t)
            val rec = ref.answers[p]!!
            if (pass == 0) chunks += a.chunks
            if (pass == 0) {
                if (a.bytes != rec.bytes || a.units != rec.units || a.chunks != rec.chunks)
                    die("text $p is ${a.bytes} bytes / ${a.units} units / ${a.chunks} chunks, the reference says " +
                        "${rec.bytes} / ${rec.units} / ${rec.chunks} -- the two sides did not read the same text")
                hold("S", p, a.seg, rec.seg)
                hold("D", p, a.det, rec.det)
                hold("O", p, a.one, rec.one)
            }
        }
    }

    // THE MINIMUM, NOT THE MEDIAN (2026-12-26). Every source of noise in this measurement
    // -- HotSpot still compiling, a GC, the scheduler on a shared box -- can only ADD
    // time, so the smallest of the passes is the closest thing to the cost of the work.
    // Measured: the median of three passes moved by a factor of two between runs on the
    // same box (a 60-paragraph total of 13.2 ms, then 8.0 ms), which is the median
    // reading the warm-up rather than the work.
    fun best(xs: List<Double>): Double = xs.min()

    println()
    println(String.format("%-10s %8s %8s %7s %11s %10s %10s %12s",
        "paragraphs", "bytes", "units", "chunks", "segment_ms", "detect_ms", "total_ms", "one_call_ms"))
    for (p in SIZES) {
        val s = samples[p]!!
        val seg = best(s.map { it[0] })
        val det = best(s.map { it[1] })
        val one = best(s.map { it[2] })
        println(String.format("%-10d %8d %8d %7d %11.3f %10.3f %10.3f %12.3f",
            p, ref.answers[p]!!.bytes, ref.answers[p]!!.units, ref.answers[p]!!.chunks, seg, det, seg + det, one))
    }
    println()
    println("the smallest of $TIMED_PASSES timed passes, after one warm-up pass; the answers above were compared on")
    println("the first timed pass, which is the pass the reference was recorded on. Kotlin on a desktop JVM: see run.sh")

    if (diffs.isEmpty()) {
        println("HARNESS CASES: latency none")
        println("HARNESS VERDICT: PASS latency texts=${SIZES.size} chunks=$chunks fields=$compared differ=0")
    } else {
        println("HARNESS CASES: latency " + diffs.size + "+" + diffs.map { it.name }.joinToString("+"))
        println("HARNESS VERDICT: FAIL latency texts=${SIZES.size} chunks=$chunks fields=$compared differ=$differ")
        System.exit(1)
    }
}
