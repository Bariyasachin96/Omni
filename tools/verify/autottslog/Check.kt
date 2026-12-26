package com.sachinbaria.easyvoice

import java.io.File
import kotlin.system.exitProcess

// THE HARNESS, ON A JVM, WITH NO C++ IN THE PROCESS (2026-12-26).
//
//   CheckKt corpus <reference.tsv> <texts.txt>   the core's recorded answers for stress.txt
//   CheckKt log    <cases.tsv>                   the chunks AutoTTS itself spoke, from a device log
//
// WHAT IT DOES. One text at a time it walks OUR mixed path in the port - PortDirect.records (the
// chunks), then PortDirect.foldAndSpans on every type 0/1/2 chunk, then languageForDetectedRun's rule -
// and compares the resulting list of (language, text) with the reference's, chunk for chunk.
//
// THE REFERENCE IS NEVER COMPUTED HERE. <reference.tsv> is either what the C++ core answered
// (corpus/stress.core.tsv, recorded by record.sh at the commit in corpus/MANIFEST) or what AutoTTS
// spoke (what extract.py makes of a log). Nothing in this file can invent an expected answer, which is
// the whole point: a harness whose expectations come from the implementation under test prints a green
// whatever that implementation does.
//
// TWO COMPARISONS, BECAUSE THE TWO REFERENCES DIFFER IN WHAT THEY CAN SAY:
//   * corpus  - a recording of the full answer, so it must match exactly: same count, same order, same
//               language, same text. A chunk the port drops, adds or renames is a difference.
//   * log     - a screen reader often cuts an utterance off, so AutoTTS's list can be a PREFIX of the
//               full split. Only that prefix is compared; a port that produces fewer chunks than
//               AutoTTS spoke still fails.
//
// THE CORPUS MUST COVER THE TEXTS, AND THAT IS ASSERTED BEFORE ANY COMPARISON. The recording and
// stress.txt are two files that can drift apart; if they have, the run fails by name and says which
// text, rather than silently comparing the texts both happen to share.
//
// THE STRUCTURAL CHECKS ARE ON THE OUTPUT ALONE: no chunk starts inside an emoji sequence or ends on a
// zero-width joiner, a flag's two regional indicators are never split across chunks, every chunk has a
// three-letter language, and no chunk carries an unpaired surrogate (which no engine can speak). They
// need no reference and they cannot be satisfied by the port agreeing with itself.
//
// WHAT IS NOT CHECKED HERE, AND WHY: the old stress mode also asserted that the chunks added up to the
// input after the core's own fold. That sum was computed with the core's fold, and the port's fold is
// the port's own - so after the re-point it would be the port checking the port. The exact comparison
// with the recording subsumes it: a chunk that was lost, added or changed no longer matches a
// reference that came from the core.

private class Chunk(val lang: String, val text: String)
private class Expected(val text: String, val chunks: List<Chunk>)

private fun unescape(s: String): String {
    val out = StringBuilder(s.length)
    var i = 0
    while (i < s.length) {
        val c = s[i]
        if (c == '\\' && i + 1 < s.length) {
            val n = s[i + 1]
            when (n) {
                't' -> out.append('\t')
                'n' -> out.append('\n')
                '0' -> out.append('\u0000')
                else -> out.append(n)
            }
            i += 2
        } else { out.append(c); i++ }
    }
    return out.toString()
}

private fun escape(s: String): String {
    val out = StringBuilder(s.length + 8)
    for (c in s) when (c) {
        '\\' -> out.append("\\\\")
        '\t' -> out.append("\\t")
        '\n' -> out.append("\\n")
        '\u0000' -> out.append("\\0")
        else -> out.append(c)
    }
    return out.toString()
}

// The settings the log itself shows and the ones the recording was taken under: mixed mode with Latin
// eng and non-Latin guj, [hi, en, gu] for the enabled set, smart number reading at group size 2
// ("83201" is spoken "83 20 1"), no advanced detection, no single stops. The iso map is left empty,
// which is the state record.cpp recorded in - a reference and a run under different settings are two
// different programs, and that is how six harnesses went wrong in one morning.
private fun publish() {
    EngineSettings.setDetectSets(arrayOf("hin", "eng", "guj"), arrayOf("hi", "en", "gu"))
    EngineSettings.setLanguageHints(arrayOf("hi", "en", "gu"))
    EngineSettings.setReadingSettings(
        arrayOf("eng", "guj", "mix", "", "", "", "eng"),
        intArrayOf(0, 0, 0, 1, 1, 2, 1, 0, 0, 0))
    EasyVoiceTtsService.modeInt = 0
}

// languageForDetectedRun with only eng and guj configured: a language that has an engine answers
// itself, every other one falls back by the script it was read in.
private fun resolve(lang: String, latin: Boolean): String = when (lang) {
    "en" -> "eng"
    "gu" -> "guj"
    "hi" -> "hin"
    else -> if (latin) "eng" else "guj"
}

// processDirect's answer is one flat array: a field count, then the fields, per record. Read the same
// way the old C++ arm read the JNI array, so a record with a count that runs past the end stops the walk
// rather than inventing fields.
private fun parseRecords(a: Array<String>): List<List<String>> {
    val out = ArrayList<List<String>>()
    var at = 0
    while (at < a.size) {
        val n = a[at].toIntOrNull() ?: break
        if (n < 0 || at + 1 + n > a.size) break
        out.add((1..n).map { a[at + it] })
        at += 1 + n
    }
    return out
}

private fun ours(text: String): List<Chunk> {
    val out = ArrayList<Chunk>()
    for (rec in parseRecords(PortDirect.records(text))) {
        if (rec.size < 4) continue
        val type = rec[0].toIntOrNull() ?: continue
        if (type >= 3) { out.add(Chunk(rec[2], rec[3])); continue }
        val flat = PortDirect.foldAndSpans(rec[3], singleStops = false)
        var i = 1
        while (i + 2 < flat.size) {
            out.add(Chunk(resolve(flat[i], flat[i + 1] == "1"), flat[i + 2]))
            i += 3
        }
    }
    return out
}

// ---- the structural checks: the output alone, no reference ------------------------------
private fun codePoints(s: String): List<Int>? {
    val out = ArrayList<Int>(s.length)
    var i = 0
    while (i < s.length) {
        val c = s[i]
        if (Character.isHighSurrogate(c)) {
            if (i + 1 >= s.length || !Character.isLowSurrogate(s[i + 1])) return null
            out.add(Character.toCodePoint(c, s[i + 1])); i += 2
        } else if (Character.isLowSurrogate(c)) return null
        else { out.add(c.code); i++ }
    }
    return out
}

private fun isSpace(c: Int) = c == 0x20 || (c in 9..13) || (c in 0x1C..0x1F) || c == 0x85 || c == 0xA0 ||
    c == 0x1680 || (c in 0x2000..0x200A) || c == 0x2028 || c == 0x2029 || c == 0x202F ||
    c == 0x205F || c == 0x3000 || c == 0xFEFF

private fun continuesEmoji(c: Int) = c == 0x200D || c == 0xFE0F || c == 0xFE0E ||
    (c in 0x1F3FB..0x1F3FF) || c == 0x20E3 || (c in 0xE0020..0xE007F)

private fun isRegionalIndicator(c: Int) = c in 0x1F1E6..0x1F1FF

private fun structural(got: List<Chunk>): List<String> {
    val why = ArrayList<String>()
    var riRun = 0
    for ((i, chunk) in got.withIndex()) {
        val c = codePoints(chunk.text)
        if (c == null) { why.add("chunk $i carries an unpaired surrogate"); continue }
        if (chunk.lang.length != 3) why.add("chunk $i has language '${chunk.lang}'")
        val ink = c.filter { !isSpace(it) }
        if (i > 0 && ink.isNotEmpty() && continuesEmoji(ink[0])) why.add("chunk $i starts inside an emoji sequence")
        if (i > 0 && ink.isNotEmpty() && isRegionalIndicator(ink[0]) && riRun % 2 == 1) why.add("a flag is split before chunk $i")
        if (ink.isNotEmpty() && ink.last() == 0x200D && i + 1 < got.size) why.add("chunk $i ends on a zero-width joiner")
        for (x in ink) riRun = if (isRegionalIndicator(x)) riRun + 1 else 0
        if (c.isNotEmpty() && isSpace(c.last())) riRun = 0
    }
    return why
}

// ---- the two readers -------------------------------------------------------------------
private fun readCorpus(path: String): List<Expected> {
    val blocks = ArrayList<Expected>()
    val chunks = ArrayList<Chunk>()
    var text: String? = null
    File(path).readLines(Charsets.UTF_8).forEachIndexed { n, line ->
        if (line.isEmpty() || line.startsWith("# ")) return@forEachIndexed
        when {
            line.startsWith("T\t") -> {
                if (text != null) blocks.add(Expected(text, ArrayList(chunks)))
                text = unescape(line.substring(2)); chunks.clear()
            }
            line.startsWith("C\t") -> {
                val f = line.split('\t', limit = 3)
                if (text == null || f.size != 3) {
                    println("THE REFERENCE IS MALFORMED at line ${n + 1}: a C row before any T row, or not three fields")
                    exitProcess(1)
                }
                chunks.add(Chunk(f[1], unescape(f[2])))
            }
            else -> { println("THE REFERENCE IS MALFORMED at line ${n + 1}: '${line.take(40)}'"); exitProcess(1) }
        }
    }
    if (text != null) blocks.add(Expected(text, ArrayList(chunks)))
    return blocks
}

private fun readLog(path: String): List<Expected> {
    val out = ArrayList<Expected>()
    var text: String? = null
    var chunks = ArrayList<Chunk>()
    File(path).readLines(Charsets.UTF_8).forEach { line ->
        when {
            line.startsWith("U\t") -> {
                if (text != null) out.add(Expected(text, chunks))
                text = unescape(line.substring(2)); chunks = ArrayList()
            }
            line.startsWith("E\t") -> {
                val f = line.split('\t', limit = 3)
                if (f.size == 3) chunks.add(Chunk(f[1], unescape(f[2])))
            }
        }
    }
    if (text != null) out.add(Expected(text, chunks))
    return out
}

private fun readTexts(path: String): List<String> =
    File(path).readLines(Charsets.UTF_8).filter { it.isNotEmpty() && !it.startsWith("# ") }.map { unescape(it) }

fun main(args: Array<String>) {
    // A DIFF THAT CANNOT PRINT THE TEXT IT NAMES IS NOT A DIFF. The JVM's stdout encoding is the
    // platform's, and an ASCII one prints every Hindi, Gujarati and emoji case as "?", which is most
    // of this corpus. Set it here rather than relying on a -D flag the caller may forget.
    System.setOut(java.io.PrintStream(java.io.FileOutputStream(java.io.FileDescriptor.out), true, "UTF-8"))
    val mode = args.getOrNull(0) ?: "corpus"
    val reference = args.getOrNull(1)
    if (reference == null) {
        println("no reference path given")
        println("HARNESS VERDICT: FAIL autottslog texts=0 chunks=0 differ=0")
        exitProcess(1)
    }
    if (!File(reference).exists()) {
        println("THE REFERENCE IS MISSING: no $reference")
        println("  the corpus is tools/verify/autottslog/corpus/stress.core.tsv, made by record.sh; a log is the")
        println("  file you pass to run.sh. A harness with no reference measures nothing, so this FAILS.")
        println("HARNESS VERDICT: FAIL autottslog texts=0 chunks=0 differ=0")
        exitProcess(1)
    }
    // A HARNESS WHOSE DETECTOR DID NOT LOAD WOULD COMPARE AGAINST A PORT THAT CANNOT ANSWER.
    if (!Cld2Bridge.ensureLoaded()) {
        println("CANNOT SEE: libcld2bridge.so did not load (run.sh passes it as -Dev.cld2), so the port cannot answer")
        println("HARNESS VERDICT: FAIL autottslog texts=0 chunks=0 differ=0")
        exitProcess(1)
    }
    publish()

    val expected: List<Expected>
    if (mode == "corpus") {
        val textsPath = args.getOrNull(2)
        if (textsPath == null || !File(textsPath).exists()) {
            println("THE CORPUS OF TEXTS IS MISSING: no $textsPath")
            println("HARNESS VERDICT: FAIL autottslog texts=0 chunks=0 differ=0")
            exitProcess(1)
        }
        expected = readCorpus(reference)
        val texts = readTexts(textsPath)
        // THE COVERAGE CHECK, BEFORE ANY COMPARISON.
        if (expected.size != texts.size) {
            println("THE REFERENCE DOES NOT COVER THE TEXTS: $reference has ${expected.size} texts, $textsPath has ${texts.size}")
            println("  re-record it with tools/verify/autottslog/record.sh")
            println("HARNESS VERDICT: FAIL autottslog texts=${expected.size} chunks=0 differ=0")
            exitProcess(1)
        }
        for ((i, e) in expected.withIndex()) {
            if (e.text != texts[i]) {
                println("THE REFERENCE IS FOR DIFFERENT TEXTS: text $i is '${escape(e.text).take(60)}' in the reference")
                println("  and '${escape(texts[i]).take(60)}' in $textsPath; re-record it with record.sh")
                println("HARNESS VERDICT: FAIL autottslog texts=${expected.size} chunks=0 differ=0")
                exitProcess(1)
            }
        }
    } else if (mode == "log") {
        expected = readLog(reference)
        if (expected.isEmpty()) {
            println("THE LOG HAS NO CASES: $reference holds no U/E rows, so extract.py found no 'Speak:' lines")
            println("HARNESS VERDICT: FAIL autottslog texts=0 chunks=0 differ=0")
            exitProcess(1)
        }
    } else {
        println("unknown mode '$mode' (corpus or log)")
        println("HARNESS VERDICT: FAIL autottslog texts=0 chunks=0 differ=0")
        exitProcess(1)
    }

    var chunks = 0
    var differ = 0
    var structuralBad = 0
    var cutShort = 0
    val names = ArrayList<String>()
    for (e in expected) {
        chunks += e.chunks.size
        val got = ours(e.text)
        val why = structural(got)
        if (why.isNotEmpty()) {
            structuralBad++
            println("STRUCTURE: ${escape(e.text)}")
            for (w in why) println("   $w")
        }
        val ok: Boolean
        if (mode == "corpus") {
            ok = got.size == e.chunks.size && got.indices.all { got[it].lang == e.chunks[it].lang && got[it].text == e.chunks[it].text }
        } else {
            if (got.size > e.chunks.size) cutShort++
            ok = got.size >= e.chunks.size && e.chunks.indices.all { got[it].lang == e.chunks[it].lang && got[it].text == e.chunks[it].text }
        }
        if (!ok) {
            println("DIFF: ${escape(e.text)}")
            for (c in e.chunks) println("   reference ${c.lang} |${escape(c.text)}|")
            for (c in got) println("   ours      ${c.lang} |${escape(c.text)}|")
        }
        // ONE DIFFERENCE PER TEXT, whether it was structural or a value: a text counted twice reads as
        // two texts gone wrong.
        if (!ok || why.isNotEmpty()) {
            differ++
            if (names.size < 8) names.add(escape(e.text).take(60))
        }
    }
    val what = if (mode == "corpus") "the recorded core" else "AutoTTS's log"
    println()
    println("${expected.size} texts, $chunks chunks against $what: $differ differ" +
        (if (mode == "log") " ($cutShort utterances where AutoTTS stopped early, compared as a prefix)" else ""))
    if (names.isNotEmpty()) println("HARNESS CASES: autottslog " + names.joinToString(","))
    println("HARNESS VERDICT: " + (if (differ == 0) "PASS" else "FAIL") +
        " autottslog texts=${expected.size} chunks=$chunks differ=$differ structural=$structuralBad")
    exitProcess(if (differ == 0) 0 else 1)
}
