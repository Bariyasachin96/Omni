// THE PORT'S WINDOW: the Kotlin span walk, answered from the corpus, no CLD2.
//
//   PortCheck <corpus> [window]
//
// tools/verify/replay records what CLD2 and the native span walk answered for
// 1,752 cases. Its own replay_check proves the corpus is complete and the stub
// faithful -- but it runs the NATIVE functions. This runs the Kotlin port's
// function over the same cases, in the same order, and compares the same
// recorded line, so "ported" stops being a claim about source and becomes a
// printed result.
//
// THE INPUTS ARE THE SAME INPUTS. The window does not invent a text or a chunk
// list: it builds the chunks with the port's own MixChunker, exactly as
// expose.inc builds them with the core's buildMixChunks, and it scans runs with
// the port's own Spans.scanScriptRuns, exactly as expose.inc calls
// scanScriptRuns. Only then does it ask sentenceEndBetween, over every pair of
// named chunks, in the order expose.inc asks it.
//
// IT FAILS BY NAME. The first disagreement in a window is printed with the
// window's name, the case number, the hints and both values. A red that says
// "the port differs" would send someone through 1,752 cases; this does not.
//
// A CRASH IS A FAILURE, NOT A SILENCE. A broken port can throw where the native
// one would have answered (an index off the end of a run list is the easy one),
// and a harness that dies with it cannot say which case failed. Every case is
// caught and named.
package replay

import com.sachinbaria.easyvoice.MixChunker
import com.sachinbaria.easyvoice.ReadingModes
import com.sachinbaria.easyvoice.SpanText
import com.sachinbaria.easyvoice.Spans
import java.io.File
import kotlin.system.exitProcess

private class Case(val n: Long, val hints: String, val text: String) {
    val fns = ArrayList<String>()
}

// The corpus's escaping, undone: expose.inc's rpEscape writes \n, \t, \r, \\
// and \xNN for other control characters, and nothing else is escaped.
private fun unescape(s: String): String {
    val out = StringBuilder(s.length)
    var i = 0
    while (i < s.length) {
        val c = s[i]
        if (c == '\\' && i + 1 < s.length) {
            when (val n = s[i + 1]) {
                'n' -> { out.append('\n'); i += 2 }
                't' -> { out.append('\t'); i += 2 }
                'r' -> { out.append('\r'); i += 2 }
                '\\' -> { out.append('\\'); i += 2 }
                'x' -> {
                    if (i + 3 >= s.length) { out.append(c); i++ }
                    else { out.append(s.substring(i + 2, i + 4).toInt(16).toChar()); i += 4 }
                }
                else -> { out.append('\\').append(n); i += 2 }
            }
        } else {
            out.append(c); i++
        }
    }
    return out.toString()
}

private fun field(line: String, at: Int): String {
    val f = line.split('\t')
    return if (at < f.size) f[at] else ""
}

// The value the corpus recorded for this window in this case, or null when the
// case holds no record for it (which is a failure in its own right: a window
// that is not asked about a case asserts nothing about it).
private fun recorded(c: Case, window: String): String? {
    for (line in c.fns) if (line.startsWith("fn\t") && field(line, 1) == window) return field(line, 2)
    return null
}

fun main(args: Array<String>) {
    if (args.isEmpty() || args.size > 2) {
        System.err.println("usage: PortCheck <corpus> [window]")
        exitProcess(2)
    }
    val corpus = args[0]
    val window = if (args.size == 2) args[1] else "sentenceEndBetween"
    if (window != "sentenceEndBetween") {
        System.err.println("PortCheck: no such window yet: $window (this harness carries sentenceEndBetween)")
        exitProcess(2)
    }
    val file = File(corpus)
    if (!file.isFile) {
        System.err.println("PortCheck: cannot read $corpus")
        exitProcess(2)
    }

    // THE CHUNK LIST CAN COME FROM THE CORE INSTEAD OF THE PORT. sentenceEndBetween
    // is only one link in the walk: the chunks it is asked about are built by
    // buildMixChunks, and a difference in THAT list would be reported here as a
    // difference in the sentence walk. EV_CHUNKS=<file> feeds the window the
    // core's own chunks (tools/verify/portreplay/native-chunks.sh writes them),
    // so the sentence walk can be judged on its own.
    val chunkFile = System.getenv("EV_CHUNKS") ?: ""
    val nativeChunks = HashMap<Long, MutableList<Pair<Int, String>>>()
    if (chunkFile.isNotEmpty()) {
        val cf = File(chunkFile)
        if (!cf.isFile) { System.err.println("PortCheck: cannot read EV_CHUNKS=$chunkFile"); exitProcess(2) }
        cf.forEachLine { line ->
            if (line.startsWith("chunk\t")) {
                val f = line.split('\t')
                if (f.size >= 4) {
                    val list = nativeChunks.getOrPut(f[1].toLong()) { ArrayList() }
                    list.add(Pair(f[2].toInt(), unescape(f[3])))
                }
            }
        }
    }

    val cases = ArrayList<Case>()
    file.forEachLine { line ->
        if (line.isEmpty()) return@forEachLine
        when {
            line.startsWith("case\t") && line.split('\t').size >= 4 ->
                cases.add(Case(field(line, 1).toLong(), field(line, 2), field(line, 3)))
            line.startsWith("fn\t") && cases.isNotEmpty() -> cases[cases.size - 1].fns.add(line)
        }
    }
    if (cases.isEmpty()) {
        System.err.println("PortCheck: the corpus holds no cases")
        exitProcess(2)
    }

    // WHAT THE CORPUS ACTUALLY EXERCISES, printed with the result. The core's
    // list of sentence ends has thirteen characters; a corpus that never puts
    // one of them between two runs cannot see it, and a green that does not say
    // so reads as coverage it does not have. This is the list mirrored from
    // Spans.isSentenceEnd, and gate.sh is what catches it drifting: a character
    // removed from the port and still named here would go green here and red
    // there.
    val marks = intArrayOf(
        0x0A, 0x21, 0x2E, 0x3B, 0x3F, 0x61B, 0x61F, 0x6D4, 0x964, 0x965,
        0x3002, 0xFF01, 0xFF1F)
    val markCases = IntArray(marks.size)

    var checked = 0
    var failed = 0
    var missing = 0
    var ones = 0
    var zeros = 0
    var firstFail = ""
    val failCases = ArrayList<String>()
    val dump = System.getenv("EV_DUMP") ?: ""

    for (c in cases) {
        val want = recorded(c, window)
        var got: String
        try {
            val text = unescape(c.text)
            for (m in marks.indices) if (text.indexOf(marks[m].toChar()) >= 0) markCases[m]++
            val built: List<com.sachinbaria.easyvoice.ChunkResult> = if (chunkFile.isNotEmpty())
                (nativeChunks[c.n] ?: ArrayList()).map {
                    com.sachinbaria.easyvoice.ChunkResult("", it.second, it.first)
                }
            else
                MixChunker.build(listOf(text), "", "", ReadingModes(), "", 0, "", false)
            val chunks = ArrayList(built)
            if (chunks.isEmpty()) {
                chunks.add(com.sachinbaria.easyvoice.ChunkResult("", text, 1))
            }
            val texts = ArrayList<SpanText>(chunks.size)
            for (ch in chunks) texts.add(SpanText(ch.text))
            for (i in chunks.indices) {
                val ch = chunks[i]
                if (ch.type < 0 || ch.type > 2 || ch.text.isEmpty()) continue
                texts[i].named = true
                Spans.scanScriptRuns(texts[i].text, texts[i].runs)
            }
            val named = ArrayList<Int>()
            for (i in texts.indices) if (texts[i].named && texts[i].runs.isNotEmpty()) named.add(i)
            if (dump.isNotEmpty() && dump == c.n.toString()) {
                System.err.println("case ${c.n} hints=${c.hints} chunks=${chunks.size} text=[$text]")
                for ((i, ch) in chunks.withIndex()) {
                    System.err.println("  chunk $i type=${ch.type} lang=${ch.lang} named=${texts[i].named} runs=${texts[i].runs.size} text=[${ch.text}]")
                }
            }
            val bits = StringBuilder()
            for (x in named.indices) {
                for (y in x + 1 until named.size) {
                    val a = named[x]
                    val b = named[y]
                    bits.append(
                        if (Spans.sentenceEndBetween(texts, a, texts[a].runs.size - 1, b, 0)) '1' else '0')
                }
            }
            got = if (bits.isEmpty()) "-" else bits.toString()
        } catch (t: Throwable) {
            got = "THREW " + (t::class.java.simpleName) + ": " + (t.message ?: "")
        }

        if (want == null) {
            missing++
            if (firstFail.isEmpty()) firstFail = "case ${c.n} (${c.hints}): no record in the corpus for $window"
            continue
        }
        checked++
        for (ch in got) { if (ch == '1') ones++ else if (ch == '0') zeros++ }
        if (want == got) continue
        failed++
        if (failCases.size < 24) failCases.add("${c.n}")
        if (firstFail.isEmpty()) {
            firstFail = "case ${c.n} (${c.hints}):\n    want $want\n    got  $got"
        }
    }

    var bad = 0
    if (checked > 0 && failed == 0) {
        println("ok    %-20s %d records".format(window, checked))
    } else {
        bad++
        if (checked == 0) {
            println("FAIL  %-20s no records at all -- this window asserted nothing".format(window))
        } else {
            println("FAIL  %-20s %d of %d records differ, first at %s".format(window, failed, checked, firstFail))
            if (failed > 1) println("      all ${failed} differing cases: ${failCases.joinToString(" ")}${if (failed > failCases.size) " ..." else ""}")
        }
    }
    if (missing > 0) {
        bad++
        println("FAIL  %-20s %d cases hold no record for it".format("corpus", missing))
    }
    val present = StringBuilder()
    val absent = StringBuilder()
    for (m in marks.indices) {
        val b = if (markCases[m] > 0) present else absent
        if (b.isNotEmpty()) b.append(' ')
        // Named by code point, not by character: the JVM's stdout encoding is the
        // platform's, and an ASCII one prints every non-Latin mark as "?" -- a
        // coverage line that cannot be read is not a coverage line.
        b.append("U+%04X".format(marks[m])).append('(').append(markCases[m]).append(')')
    }
    println("chars  sentence ends in the case texts: $present")
    if (absent.isNotEmpty()) println("       never in any case text, so this corpus cannot see them: $absent")
    println("%s: %d cases, %d records, %d yes / %d no across the pairs".format(
        if (bad == 0) "PASSED" else "FAILED", cases.size, checked, ones, zeros))
    exitProcess(if (bad == 0) 0 else 1)
}
