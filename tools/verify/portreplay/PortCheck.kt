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
    // TWO WINDOWS NOW, AND A RUN PROVES BOTH. `sentenceEndBetween` is the pair
    // walk over the chunks; `spanTriples` is the flattening over the whole text.
    // The argument narrows nothing yet: it is accepted so the named form keeps
    // working, and every run judges both, because a run that proved one and
    // said nothing about the other reads as a green for both.
    val window = if (args.size == 2) args[1] else ""
    if (window.isNotEmpty() && window != "sentenceEndBetween" && window != "spanTriples") {
        System.err.println("PortCheck: no such window: $window (this harness carries sentenceEndBetween and spanTriples)")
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
    // core's own chunks, so the sentence walk can be judged on its own.
    //
    // ITS PRODUCER IS GONE (2026-12-28). native-chunks.sh and chunkdump.cpp built the core and wrote
    // that file; both are deleted with tts_engine_core.cpp, so nothing in the tree can make an EV_CHUNKS
    // file any more. The arm is NOT quietly skipped: when the variable is unset this says so on stderr,
    // with what it used to compare and how it could be brought back. Restoring it means taking a commit
    // from before the deletion, running native-chunks.sh there and committing the file - the same way the
    // autottslog corpus was recorded while its core still existed. Building the list from the port
    // instead would compare the port with itself, which measures nothing.
    //
    // HOW THIS WAS FOUND, because the method is the point: by diffing the whole tree before and after the
    // deletion, not by reading a list of what had been removed. A diff shows what a deleted block PROVIDED
    // whether or not anyone thought to look for it; two things on this night were found by a diff and missed
    // by a reading, and the next person deleting a block should start with the diff.
    val chunkFile = System.getenv("EV_CHUNKS") ?: ""
    val nativeChunks = HashMap<Long, MutableList<Pair<Int, String>>>()
    if (chunkFile.isEmpty()) {
        System.err.println("PortCheck: the sentence-walk arm is NOT running - EV_CHUNKS is unset, and the script that"
            + " produced that file (tools/verify/portreplay/native-chunks.sh) was deleted with the C++ core on"
            + " 2026-12-28. The window below judges the port's own chunker, which is what run.sh runs.")
    }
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
    // FOUR CASES HOLD HALF A SURROGATE PAIR, which the corpus writes as WTF-8 and
    // this reader (UTF-8) turns into U+FFFD. Their text is therefore not the string
    // the recorder held, so detectWindowed cannot be asked about them here -- the
    // gate counts and names them as NOT COMPARED rather than skipping them quietly.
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
        val want = recorded(c, "sentenceEndBetween")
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

    // ------------------------------------------------------------------
    // WINDOW: the two fixed-slot tables, EVERY slot.
    //
    // A table emitted to Kotlin is where a hand-copied value hides, so this
    // does not trust the generator: it re-parses the two C sources at run time
    // and compares all 19 SCRIPT_FIXED_LANG entries and all 30
    // kUniFixedSlotLang entries, by slot, before it looks at a single case. A
    // drift is named by slot number and both values.
    //
    // Then the behaviour: every run in every case whose script is one of those
    // slots must come back with that table's language. The corpus hits all 19
    // and all 30, so the behavioural half covers the whole table as well.
    // ------------------------------------------------------------------
    // WINDOW: nameRunAlone, every run of every case.
    //
    // The hint state is built from the case's own language list, the runs come
    // from the port's scanScriptRuns, and each run's language is compared to
    // the record the core wrote for that same run, in order.
    //
    // THE DETECTOR IS THE RECORDED ONE. CLD2 cannot run on a JVM, so the
    // adapter hands the stub the text the port's own bytes decode to, and the
    // stub answers from the corpus or counts a MISS. A MISS IS A FAILURE, not a
    // fallback: this window fails if the stub missed once, because a default
    // answer here would make a wrong port look green.
    //
    // THE STATE QUESTION IS ASKED HERE. A state is built per case from that
    // case's own hint list, and the corpus carries two different ones, so a
    // table left over from the previous case would answer with the wrong hint
    // and the cases would differ. A single state, built once, would not show it.
    // ------------------------------------------------------------------
    // WINDOW: the rank walk, which NO CORPUS CASE CAN DISTINGUISH.
    //
    // When CLD2's top answer is a language the user does not have, nameRunAlone
    // asks the three-rank summary and takes the first enabled one, and only then
    // the script's fallback. On the recorded corpus those two paths agree: every
    // Latin case answers a language whose slot falls back to "en", which is also
    // what the walk finds, so deleting the whole loop left the window GREEN. Ten
    // Spanish, French, German, Portuguese, Italian, Dutch and Turkish texts were
    // added to the corpus for this and it stayed green, because the fallback and
    // the walk answer the same language for them.
    //
    // So the branch is proven the only way it can be: a detector that answers
    // what CLD2 cannot be made to answer here. The enabled set is hi,mr, which
    // has NO Latin language at all, so the script's fallback is UNKNOWN; the
    // scripted detector's top answer is Spanish (not enabled) and its second is
    // Hindi (enabled). The walk must return "hi"; without the walk the answer is
    // the top one, "es". Two different answers, so the branch cannot be deleted
    // quietly.
    // ------------------------------------------------------------------
    // WINDOW: the shared-script tables, EVERY ROW.
    //
    // Same shape as fixedSlots: the header is re-parsed at run time and every
    // row of all three tables is compared -- 87 languages, 358 letter ranges
    // and the 2 joined-neutral pairs. A drift is named by table and row.
    //
    // Then the lookup, because a generated binary search is the thing most
    // likely to be wrong while every row is right: every range's own endpoints
    // and the code point just outside each one are looked up both ways, by the
    // table's binary search and by a linear scan, and the two must agree.
    var bad = 0
    run {
        try {
            val header = File(System.getProperty("ev.root") ?: "", "tools/unicode/data/unicode_tables.h").readText()
            var tableBad = 0
            val langBlock = Regex("kUniSharedLangs\\[EV_SHARED_LANG_COUNT\\]\\s*=\\s*\\{(.*?)\\};", RegexOption.DOT_MATCHES_ALL)
                .find(header)?.groupValues?.get(1) ?: throw IllegalStateException("kUniSharedLangs is gone from unicode_tables.h")
            val wantLang = Regex("\\{\\s*(\\d+)\\s*,\\s*(-?\\d+)\\s*,\\s*(true|false)\\s*,\\s*(true|false)\\s*,\\s*\"([^\"]*)\"\\s*\\}")
                .findAll(langBlock).map { m ->
                    listOf(m.groupValues[1], m.groupValues[2], m.groupValues[3], m.groupValues[4], m.groupValues[5])
                }.toList()
            if (wantLang.size != com.sachinbaria.easyvoice.SharedTables.LANGS.size) {
                tableBad++
                println("FAIL  sharedTables LANGS: the header has ${wantLang.size} rows, the port ${com.sachinbaria.easyvoice.SharedTables.LANGS.size}")
            }
            for (i in wantLang.indices) {
                val port = com.sachinbaria.easyvoice.SharedTables.LANGS.getOrNull(i) ?: break
                val w = wantLang[i]
                val same = port.slot == w[0].toInt() && port.bit == w[1].toInt() &&
                    port.open == w[2].toBoolean() && port.mlkit == w[3].toBoolean() && port.code == w[4]
                if (!same) {
                    tableBad++
                    println("FAIL  sharedTables LANGS row $i: port ${port.slot},${port.bit},${port.open},${port.mlkit},${port.code} vs header ${w.joinToString(",")}")
                }
            }
            var rangeRows = 0
            for (slot in 1..6) {
                val block = Regex("kUniLetterLangs$slot\\[\\]\\s*=\\s*\\{(.*?)\\};", RegexOption.DOT_MATCHES_ALL)
                    .find(header)?.groupValues?.get(1) ?: throw IllegalStateException("kUniLetterLangs$slot is gone")
                val want = Regex("\\{\\s*(0x[0-9A-Fa-f]+)\\s*,\\s*(0x[0-9A-Fa-f]+)\\s*,\\s*(0x[0-9A-Fa-f]+)ULL\\s*\\}")
                    .findAll(block).map { m -> Triple(m.groupValues[1].removePrefix("0x").toInt(16), m.groupValues[2].removePrefix("0x").toInt(16), m.groupValues[3].removePrefix("0x").toULong(16)) }.toList()
                val port = when (slot) {
                    1 -> com.sachinbaria.easyvoice.SharedTables.SLOT1
                    2 -> com.sachinbaria.easyvoice.SharedTables.SLOT2
                    3 -> com.sachinbaria.easyvoice.SharedTables.SLOT3
                    4 -> com.sachinbaria.easyvoice.SharedTables.SLOT4
                    5 -> com.sachinbaria.easyvoice.SharedTables.SLOT5
                    else -> com.sachinbaria.easyvoice.SharedTables.SLOT6
                }
                if (want.size != port.size) {
                    tableBad++
                    println("FAIL  sharedTables SLOT$slot: the header has ${want.size} ranges, the port ${port.size}")
                }
                for (i in want.indices) {
                    rangeRows++
                    val p = port.getOrNull(i) ?: break
                    if (p.lo != want[i].first || p.hi != want[i].second || p.mask != want[i].third) {
                        tableBad++
                        println("FAIL  sharedTables SLOT$slot row $i: port 0x%X..0x%X vs header 0x%X..0x%X".format(
                            p.lo, p.hi, want[i].first, want[i].second))
                    }
                }
                var probeBad = 0
                for (r in want) {
                    for (cp in intArrayOf(r.first, r.second, r.first - 1, r.second + 1)) {
                        var linear = 0UL
                        for (q in want) if (cp >= q.first && cp <= q.second) { linear = q.third; break }
                        val got = com.sachinbaria.easyvoice.SharedTables.letterLangs(slot, cp)
                        if (got != linear) {
                            probeBad++
                            if (probeBad <= 3) println("FAIL  sharedTables SLOT$slot lookup at 0x%X: search %s, linear %s".format(cp, got, linear))
                        }
                    }
                }
                if (probeBad > 0) tableBad++
            }
            val joinBlock = Regex("kUniJoinedNeutral\\[EV_JOINED_NEUTRAL_COUNT\\]\\s*=\\s*\\{(.*?)\\};", RegexOption.DOT_MATCHES_ALL)
                .find(header)?.groupValues?.get(1) ?: throw IllegalStateException("kUniJoinedNeutral is gone")
            val wantJoin = Regex("\\{\\s*(0x[0-9A-Fa-f]+)\\s*,\\s*(0x[0-9A-Fa-f]+)\\s*\\}")
                .findAll(joinBlock).map { m -> m.groupValues[1].removePrefix("0x").toInt(16) to m.groupValues[2].removePrefix("0x").toInt(16) }.toList()
            if (wantJoin != com.sachinbaria.easyvoice.SharedTables.JOINED_NEUTRAL.toList()) {
                tableBad++
                println("FAIL  sharedTables JOINED_NEUTRAL: the header has $wantJoin, the port ${com.sachinbaria.easyvoice.SharedTables.JOINED_NEUTRAL.toList()}")
            }
            if (tableBad == 0) {
                println("ok    %-20s %d languages, %d letter ranges, %d joined pairs, every row and both lookups".format(
                    "sharedTables", wantLang.size, rangeRows, wantJoin.size))
            } else {
                bad++
            }
        } catch (t: Throwable) {
            bad++
            println("FAIL  %-20s ${t::class.java.simpleName}: ${t.message}".format("sharedTables"))
        }
    }

        run {
        // The enum numbers come from the port's own generated table, not from
        // the corpus: "es" need not appear in any recorded answer, and a case
        // that depended on the corpus holding it would silently not run.
        val es = com.sachinbaria.easyvoice.HintTables.PAIRS.first { it.first == "es" }.third
        val hi = com.sachinbaria.easyvoice.HintTables.PAIRS.first { it.first == "hi" }.third
        if (false) {
            bad++
            println("FAIL  %-20s the corpus has no @lang record for es or hi".format("rankWalk"))
        } else {
            val scripted = object : com.sachinbaria.easyvoice.Detector {
                override val unknown: Int get() = RecordedCld2.UNKNOWN_LANGUAGE
                override fun code(lang: Int): String = when (lang) {
                    es -> "es"
                    hi -> "hi"
                    else -> "un"
                }
                override fun detect(bytes: ByteArray, hint: Int) =
                    com.sachinbaria.easyvoice.Detected(
                        es, intArrayOf(es, hi, RecordedCld2.UNKNOWN_LANGUAGE), intArrayOf(90, 5, 0), true)
                override fun langOf(code: String): Int = if (code == "es") es else if (code == "hi") hi else RecordedCld2.UNKNOWN_LANGUAGE
                override fun hintedScore(bytes: ByteArray, lang: Int): Double =
                    throw IllegalStateException("this window never asks for a hinted score")
                override fun detectWindow(bytes: ByteArray): com.sachinbaria.easyvoice.Detected? =
                    throw IllegalStateException("this window never asks for a window")
            }
            val state = com.sachinbaria.easyvoice.ScriptHints.rebuild(listOf("hi", "mr"))
            val text = "Hola mundo"
            val got = com.sachinbaria.easyvoice.SpanNamer.nameRunAlone(
                text, com.sachinbaria.easyvoice.ScriptRun(0, text.length, 1), state, scripted)
            if (got == "hi") {
                println("ok    %-20s top es (not enabled), rank 1 hi -> %s".format("rankWalk", got))
            } else {
                bad++
                println("FAIL  %-20s want hi from rank 1, got %s (the walk did not run, or ran wrong)".format("rankWalk", got))
            }
        }
    }

        // THE STUB HAS TO BE LOADED, and a window that forgets it misses every
    // answer rather than none -- which is what this one did first.
    val loaded = RecordedCld2.load(args[0])
    if (loaded == 0) {
        bad++
        println("FAIL  %-20s the corpus holds no CLD2 answers".format("nameRunAlone"))
    }
    val recordedDet = RecordedDetector()
    var runChecked = 0
    var runFailed = 0
    var runFirst = ""
    val runFailCases = ArrayList<String>()
    for (c in cases) {
        val want = recorded(c, "nameRunAlone") ?: continue
        var got: String
        try {
            val text = unescape(c.text)
            val codes = if (c.hints.isEmpty()) ArrayList<String>() else ArrayList(c.hints.split(','))
            val state = com.sachinbaria.easyvoice.ScriptHints.rebuild(codes)
            val one = SpanText(text)
            com.sachinbaria.easyvoice.Spans.scanScriptRuns(one.text, one.runs)
            val sb = StringBuilder()
            for (run in one.runs) {
                if (sb.isNotEmpty()) sb.append(',')
                sb.append(run.script).append(':')
                sb.append(com.sachinbaria.easyvoice.SpanNamer.nameRunAlone(text, run, state, recordedDet))
            }
            got = if (sb.isEmpty()) "-" else sb.toString()
        } catch (t: Throwable) {
            got = "THREW " + (t::class.java.simpleName) + ": " + (t.message ?: "")
        }
        runChecked++
        if (want != got) {
            runFailed++
            if (runFailCases.size < 24) runFailCases.add("${c.n}")
            if (runFirst.isEmpty())
                runFirst = "case ${c.n} (${c.hints}):\n    want $want\n    got  $got"
        }
    }
    if (runChecked > 0 && runFailed == 0 && RecordedCld2.misses == 0) {
        println("ok    %-20s %d records, %d CLD2 answers, 0 misses".format("nameRunAlone", runChecked, recordedDet.answers))
    } else {
        bad++
        if (runChecked == 0) println("FAIL  %-20s no records at all -- this window asserted nothing".format("nameRunAlone"))
        else {
            println("FAIL  %-20s %d of %d records differ, first at %s".format("nameRunAlone", runFailed, runChecked, runFirst))
            if (runFailed > 1) println("      all ${runFailed} differing cases: ${runFailCases.joinToString(" ")}${if (runFailed > runFailCases.size) " ..." else ""}")
        }
        if (RecordedCld2.misses != 0)
            println("FAIL  %-20s the stub missed %d answers -- a miss is a failure, not a fallback".format("nameRunAlone", RecordedCld2.misses))
    }

        var slotBad = 0
    val root = System.getProperty("ev.root") ?: ""
    if (root.isEmpty()) {
        slotBad++
        println("FAIL  %-20s ev.root is not set, so the tables cannot be checked against the sources".format("fixedSlots"))
    } else {
        try {
            // THE CORE'S TABLE IS READ FROM A RECORDING, NOT FROM THE CORE (2026-12-26). This check asks
            // whether the port's fixed-slot tables equal what the C++ said, and the C++ is about to be
            // deleted - so the 19 entries were copied out of tts_engine_core.cpp:2547 while it still
            // existed, into fixed-slots.recorded beside this file, with the commit it came from. Reading
            // the Kotlin table and calling it the source of truth would check nothing; reading a frozen
            // copy of the core's table still catches the port drifting from what the core answered.
            // the frozen unicode_tables.h under tools/unicode/data is read: the cpp copy is deleted with the core.
            val header = File(root, "tools/unicode/data/unicode_tables.h").readText()
            val recorded = File(root, "tools/verify/portreplay/fixed-slots.recorded").readText()
            val wantScript = recorded.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
                .lastOrNull()
                ?.split(Regex("\\s+"))
                ?.filter { it.isNotEmpty() }
                ?: throw IllegalStateException("no SCRIPT_FIXED_LANG row in tools/verify/portreplay/fixed-slots.recorded")
            val first = Regex("#define\\s+EV_FIXED_SLOT_FIRST\\s+(\\d+)").find(header)?.groupValues?.get(1)?.toInt()
                ?: throw IllegalStateException("EV_FIXED_SLOT_FIRST is not in unicode_tables.h")
            val count = Regex("#define\\s+EV_FIXED_SLOT_COUNT\\s+(\\d+)").find(header)?.groupValues?.get(1)?.toInt()
                ?: throw IllegalStateException("EV_FIXED_SLOT_COUNT is not in unicode_tables.h")
            val wantFixed = Regex("kUniFixedSlotLang\\[EV_FIXED_SLOT_COUNT\\]\\s*=\\s*\\{(.*?)\\};", RegexOption.DOT_MATCHES_ALL)
                .find(header)?.groupValues?.get(1)
                ?.let { Regex("\"([^\"]*)\"").findAll(it).map { m -> m.groupValues[1] }.toList() }
                ?: throw IllegalStateException("kUniFixedSlotLang is not in unicode_tables.h")
            var slots = 0
            if (com.sachinbaria.easyvoice.FixedSlots.SCRIPT_FIXED_FIRST != 7) {
                slotBad++
                println("FAIL  fixedSlots slot base: the port says ${com.sachinbaria.easyvoice.FixedSlots.SCRIPT_FIXED_FIRST}, the core's table starts at 7")
            }
            for (i in wantScript.indices) {
                val slot = 7 + i
                val port = com.sachinbaria.easyvoice.FixedSlots.SCRIPT_FIXED_LANG.getOrNull(i)
                slots++
                if (port != wantScript[i]) {
                    slotBad++
                    println("FAIL  fixedSlots slot $slot: the port says ${port ?: "(missing)"}, the source says ${wantScript[i]}")
                }
            }
            if (com.sachinbaria.easyvoice.FixedSlots.FIXED_SLOT_FIRST != first ||
                com.sachinbaria.easyvoice.FixedSlots.FIXED_SLOT_COUNT != count) {
                slotBad++
                println("FAIL  fixedSlots base/count: the port says ${com.sachinbaria.easyvoice.FixedSlots.FIXED_SLOT_FIRST}/${com.sachinbaria.easyvoice.FixedSlots.FIXED_SLOT_COUNT}, the header says $first/$count")
            }
            for (i in wantFixed.indices) {
                val slot = first + i
                val port = com.sachinbaria.easyvoice.FixedSlots.FIXED_SLOT_LANG.getOrNull(i)
                slots++
                if (port != wantFixed[i]) {
                    slotBad++
                    println("FAIL  fixedSlots slot $slot: the port says ${port ?: "(missing)"}, the source says ${wantFixed[i]}")
                }
            }
            var hit = 0
            var hitBad = 0
            var firstHit = ""
            for (c in cases) {
                val line = recorded(c, "nameRunAlone") ?: continue
                if (line == "-") continue
                for (pair in line.split(',')) {
                    val script = pair.substringBefore(':').toIntOrNull() ?: continue
                    val want = pair.substringAfter(':')
                    val port = com.sachinbaria.easyvoice.FixedSlots.tableLang(script) ?: continue
                    hit++
                    if (port != want) {
                        hitBad++
                        if (firstHit.isEmpty()) firstHit = "case ${c.n} (${c.hints}) slot $script: want $want, got $port"
                    }
                }
            }
            if (slotBad == 0 && hitBad == 0) {
                println("ok    %-20s %d slots identical to the sources, %d runs named by them".format("fixedSlots", slots, hit))
            } else {
                bad++
                if (hitBad > 0) println("FAIL  %-20s %d of %d runs differ, first at %s".format("fixedSlots", hitBad, hit, firstHit))
            }
        } catch (t: Throwable) {
            bad++
            println("FAIL  %-20s ${t::class.java.simpleName}: ${t.message}".format("fixedSlots"))
        }
    }

        // ------------------------------------------------------------------
    // WINDOW: spanTriples, over the whole text, in both shapes.
    //
    // The named text is rebuilt from the corpus's own `nameSpanTexts` record
    // and the answer is compared to the two lines the core wrote for the same
    // text. Nothing is invented: the runs come from the port's own
    // scanScriptRuns (gated over 4,390 texts), the pieces come from the corpus,
    // and the only thing this file computes is the conversion between the
    // corpus's UTF-8 byte offsets and the port's UTF-16 indices.
    //
    // THAT CONVERSION IS PART OF WHAT IS PROVEN, not a convenience of the
    // harness. Two ways it can be wrong and one way it is checked: the map is
    // built from the text with the same UTF-8 lengths the core's encoder writes
    // (U+0000 as two bytes, a lone surrogate as three, a pair as four), and for
    // every run the corpus's own recorded run end must land on exactly the char
    // index the port's run ends at. A conversion that is off anywhere fails
    // there, by case and by run, before any triple is compared. EV_BAD_CONV=1
    // shifts the map by one character on purpose, so the check can be shown to
    // fire rather than assumed to.
    var tChecked = 0
    var tFailed = 0
    var tMissing = 0
    var tFirst = ""
    val tFailCases = ArrayList<String>()
    var tSpans = 0
    for (c in cases) {
        val want = recorded(c, "spanTriples")
        val wantBlank = recorded(c, "spanTriples/blank")
        val piecesLine = recorded(c, "nameSpanTexts")
        if (want == null || wantBlank == null || piecesLine == null) { tMissing++; continue }
        var got: String
        var gotBlank: String
        try {
            val text = unescape(c.text)
            val t = SpanText(text)
            t.named = true
            Spans.scanScriptRuns(t.text, t.runs)
            val groups = if (piecesLine == "-") ArrayList<String>() else ArrayList(piecesLine.split(','))
            if (groups.size != t.runs.size)
                throw IllegalStateException("the corpus names ${groups.size} runs, the port scanned ${t.runs.size}")
            val toChar = byteToChar(text)
            val shift = if (System.getenv("EV_BAD_CONV") == "1") 1 else 0
            fun at(byte: Int): Int {
                val want = toChar[byte] + shift
                return if (want < 0) 0 else if (want > text.length) text.length else want
            }
            for (r in t.runs.indices) {
                val endByte = groups[r].substringBefore(':').toInt()
                val portEnd = t.runs[r].start + t.runs[r].length
                if (at(endByte) != portEnd)
                    throw IllegalStateException("run $r: the corpus ends at byte $endByte = char ${at(endByte)}, the port at char $portEnd")
                val list = ArrayList<Pair<Int, String>>()
                val body = groups[r].substringAfter(':', "")
                if (body.isNotEmpty()) for (piece in body.split('+')) {
                    list.add(Pair(at(piece.substringBefore(':').toInt()), piece.substringAfter(':')))
                }
                t.pieces.add(list)
            }
            got = joinTriples(Spans.spanTriples(t, false))
            gotBlank = joinTriples(Spans.spanTriples(t, true))
            tSpans += got.split('\u001f').size / 3
        } catch (th: Throwable) {
            got = "THREW " + (th::class.java.simpleName) + ": " + (th.message ?: "")
            gotBlank = got
        }
        tChecked++
        if (want != got || wantBlank != gotBlank) {
            tFailed++
            if (tFailCases.size < 24) tFailCases.add("${c.n}")
            if (tFirst.isEmpty())
                tFirst = "case ${c.n} (${c.hints}):\n    want $want\n    got  $got\n    want/blank $wantBlank\n    got/blank  $gotBlank"
        }
    }
    if (tChecked > 0 && tFailed == 0) {
        println("ok    %-20s %d records, %d triples".format("spanTriples", tChecked, tSpans))
    } else {
        bad++
        if (tChecked == 0) println("FAIL  %-20s no records at all -- this window asserted nothing".format("spanTriples"))
        else {
            println("FAIL  %-20s %d of %d records differ, first at %s".format("spanTriples", tFailed, tChecked, tFirst))
            if (tFailed > 1) println("      all ${tFailed} differing cases: ${tFailCases.joinToString(" ")}${if (tFailed > tFailCases.size) " ..." else ""}")
        }
    }
    if (tMissing > 0) {
        bad++
        println("FAIL  %-20s %d cases hold no spanTriples or nameSpanTexts record".format("corpus", tMissing))
    }

    // ------------------------------------------------------------------
    // WINDOWS: languageSpansFlat and foldAndSpansFlat, the whole walk from the
    // text alone, in both shapes each.
    //
    // SKIPPED WHERE nameSharedSentences IS NEEDED. The port does not have that
    // function yet, and nameSpanTexts throws rather than guessing, so every case
    // whose enabled set gives some script two or more languages is counted and
    // skipped here rather than compared against an answer the port cannot
    // produce. The count is printed: a window that silently covered half the
    // corpus would read as coverage it does not have.
    var spanChecked = 0
    var spanShared = 0
    // THE HINTS ARE REBUILT ONLY WHEN THE LIST CHANGES, exactly as the service
    // does and as recorder.cpp does (`if (hintSet != lastHints) useHints`).
    // ScriptContext -- the language a script was last read in -- lives with the
    // hint state, so a case that shares its list with the case before it also
    // shares that context, and a case that does not starts afresh.
    var lastHintSet = ""
    var lastState: com.sachinbaria.easyvoice.HintState? = null
    var chunkChecked = 0
    var chunkMissing = 0
    var chunkFailed = 0
    var chunkFirst = ""
    val chunkFailCases = ArrayList<String>()
    var spanFailed = 0
    var spanFirst = ""
    val spanFailCases = ArrayList<String>()
    for (c in cases) {
        val want = recorded(c, "languageSpansFlat") ?: continue
        val wantBlank = recorded(c, "languageSpansFlat/blank") ?: continue
        val wantFold = recorded(c, "foldAndSpansFlat") ?: continue
        val wantFoldStops = recorded(c, "foldAndSpansFlat/singleStops") ?: continue
        val codes = if (c.hints.isEmpty()) ArrayList<String>() else ArrayList(c.hints.split(','))
        val shared = (1..6).any { com.sachinbaria.easyvoice.SpanNamer.slotLanguages(it, codes).size >= 2 }
        if (shared) spanShared++
        if (c.hints != lastHintSet) {
            lastState = com.sachinbaria.easyvoice.ScriptHints.rebuild(codes)
            lastHintSet = c.hints
        }
        val state = lastState!!
        var got: String
        var gotBlank: String
        var gotFold: String
        var gotFoldStops: String
        try {
            val text = unescape(c.text)
            got = joinTriples(com.sachinbaria.easyvoice.SpanNamer.languageSpansFlat(text, state, false, recordedDet))
            gotBlank = joinTriples(com.sachinbaria.easyvoice.SpanNamer.languageSpansFlat(text, state, true, recordedDet))
            gotFold = joinTriples(com.sachinbaria.easyvoice.SpanNamer.foldAndSpansFlat(text, false, false, false, state, recordedDet))
            gotFoldStops = joinTriples(com.sachinbaria.easyvoice.SpanNamer.foldAndSpansFlat(text, true, false, false, state, recordedDet))
        } catch (t: Throwable) {
            val m = "THREW " + (t::class.java.simpleName) + ": " + (t.message ?: "")
            got = m; gotBlank = m; gotFold = m; gotFoldStops = m
        }
        // chunksSpansFlat: the same walk over the utterance's real chunks, whose
        // per-chunk answers are joined with U+001E (the fields with U+001F, and
        // "-" when there is nothing at all). The chunks come from the app's own
        // segmenter with the arguments processDirect uses -- the same build the
        // sentenceEndBetween window above already does.
        var gotChunks = ""
        var gotChunksStops = ""
        val wantChunks = recorded(c, "chunksSpansFlat")
        val wantChunksStops = recorded(c, "chunksSpansFlat/singleStops")
        if (wantChunks == null || wantChunksStops == null) {
            chunkMissing++
        } else {
            try {
                val text = unescape(c.text)
                val built: List<com.sachinbaria.easyvoice.ChunkResult> = if (chunkFile.isNotEmpty())
                    (nativeChunks[c.n] ?: ArrayList()).map {
                        com.sachinbaria.easyvoice.ChunkResult("", it.second, it.first)
                    }
                else
                    MixChunker.build(listOf(text), "", "", ReadingModes(), "", 0, "", false)
                val chunks = ArrayList(built)
                if (chunks.isEmpty()) chunks.add(com.sachinbaria.easyvoice.ChunkResult("", text, 1))
                fun joined(v: List<List<String>>): String {
                    val o = StringBuilder()
                    for (i in v.indices) {
                        if (i > 0) o.append('\u001e')
                        o.append(joinTriples(v[i]))
                    }
                    return if (o.isEmpty()) "-" else o.toString()
                }
                gotChunks = joined(com.sachinbaria.easyvoice.SpanNamer.chunksSpansFlat(chunks, false, state, recordedDet))
                gotChunksStops = joined(com.sachinbaria.easyvoice.SpanNamer.chunksSpansFlat(chunks, true, state, recordedDet))
                chunkChecked++
            } catch (t: Throwable) {
                val m = "THREW " + (t::class.java.simpleName) + ": " + (t.message ?: "")
                gotChunks = m
                gotChunksStops = m
                chunkChecked++
            }
        }
        spanChecked++
        if (want != got || wantBlank != gotBlank || wantFold != gotFold || wantFoldStops != gotFoldStops) {
            spanFailed++
            if (spanFailCases.size < 24) spanFailCases.add("${c.n}")
            if (spanFirst.isEmpty()) {
                spanFirst = "case ${c.n} (${c.hints}):\n" +
                    "    flat   want $want\n    flat   got  $got\n" +
                    "    blank  want $wantBlank\n    blank  got  $gotBlank\n" +
                    "    fold   want $wantFold\n    fold   got  $gotFold\n" +
                    "    stops  want $wantFoldStops\n    stops  got  $gotFoldStops"
            }
        }
        if (wantChunks != null && (wantChunks != gotChunks || wantChunksStops != gotChunksStops)) {
            chunkFailed++
            if (chunkFailCases.size < 24) chunkFailCases.add("${c.n}")
            if (chunkFirst.isEmpty()) {
                chunkFirst = "case ${c.n} (${c.hints}):\n" +
                    "    chunks      want $wantChunks\n    chunks      got  $gotChunks\n" +
                    "    chunks/stop want $wantChunksStops\n    chunks/stop got  $gotChunksStops"
            }
        }
    }
    if (spanChecked > 0 && spanFailed == 0) {
        println("ok    %-20s %d records, %d of them through nameSharedSentences".format(
            "spansFlat", spanChecked, spanShared))
    } else {
        bad++
        if (spanChecked == 0) println("FAIL  %-20s no records at all -- this window asserted nothing".format("spansFlat"))
        else {
            println("FAIL  %-20s %d of %d records differ, first at %s".format("spansFlat", spanFailed, spanChecked, spanFirst))
            if (spanFailed > 1) println("      all ${spanFailed} differing cases: ${spanFailCases.joinToString(" ")}")
        }
    }

    // chunksSpansFlat's own verdict, kept apart from spansFlat's: the two run in
    // the same case and both write ScriptContext, so a fault in one shows in the
    // other's numbers, and a single counter would hide which.
    if (chunkMissing > 0) {
        bad++
        println("FAIL  %-20s %d cases hold no chunksSpansFlat record".format("corpus", chunkMissing))
    } else if (chunkChecked > 0 && chunkFailed == 0) {
        println("ok    %-20s %d records, both shapes, over the utterance's own chunks".format(
            "chunksSpansFlat", chunkChecked))
    } else {
        bad++
        if (chunkChecked == 0) println("FAIL  %-20s no records at all -- this window asserted nothing".format("chunksSpansFlat"))
        else {
            println("FAIL  %-20s %d of %d records differ, first at %s".format("chunksSpansFlat", chunkFailed, chunkChecked, chunkFirst))
            if (chunkFailed > 1) println("      all ${chunkFailed} differing cases: ${chunkFailCases.joinToString(" ")}")
        }
    }

    // ------------------------------------------------------------------
    // detectWindowLang: the detector's own CLD2 entry, one answer per window.
    //
    // THE ORACLE IS THE REFERENCE'S LOG. detectWindowed writes a line per window
    // -- rawOut='<answer>|<the window's text>' -- and the recorder keeps that log
    // with the case, so every window the reference asked about is in the corpus
    // with the answer the reference gave for it. The port is asked the same
    // window and must answer the same language, or UNKNOWN where the reference
    // printed none.
    var winChecked = 0
    var winFailed = 0
    var winFirst = ""
    var winMissing = 0
    for (c in cases) {
        val rawLog = recorded(c, "detectWindowed/log") ?: continue
        if (rawLog == "-") { winMissing++; continue }
        for (line in unescape(rawLog).split('\n')) {
            val at = line.indexOf("rawOut='")
            if (at < 0) continue
            // The window text can hold an apostrophe, so the line is cut at the
            // arrow that follows the closing quote, not at the first quote.
            val body = line.substring(at + 8)
            val end = body.indexOf("' \u2192 result=")
            if (end < 0) continue
            val entry = body.substring(0, end)
            val answer = entry.substringBefore('|')
            val windowText = entry.substringAfter('|', "")
            // The corpus is read as UTF-8, so the log's window text is already
            // the text: no byte round-trip, which would truncate every character
            // above U+00FF.
            val text = windowText
            val got = try {
                com.sachinbaria.easyvoice.WindowedDetector.detectWindowLang(
                    com.sachinbaria.easyvoice.Wtf8.encode(text, 0, text.length), recordedDet)
            } catch (t: Throwable) {
                "THREW " + (t::class.java.simpleName) + ": " + (t.message ?: "")
            }
            val want = if (answer.isEmpty()) "UNKNOWN" else answer
            winChecked++
            if (want != got) {
                winFailed++
                if (winFirst.isEmpty()) winFirst = "case ${c.n} (${c.hints}) window=[$windowText]: want $want, got $got"
            }
        }
    }
    if (winMissing > 0) {
        bad++
        println("FAIL  %-20s %d cases hold no detector log".format("corpus", winMissing))
    } else if (winChecked > 0 && winFailed == 0) {
        println("ok    %-20s %d windows, every answer the reference printed".format("detectWindowLang", winChecked))
    } else {
        bad++
        if (winChecked == 0) println("FAIL  %-20s no windows at all -- this window asserted nothing".format("detectWindowLang"))
        else println("FAIL  %-20s %d of %d windows differ, first: %s".format("detectWindowLang", winFailed, winChecked, winFirst))
    }

    // ------------------------------------------------------------------
    // detectWindowed: the driver itself, against the answer the reference printed.
    //
    // The recorded state is the RECORDER'S: enabled is the case's own language
    // list, okIso3 is those codes as ISO3 through the recorder's seven-entry map
    // (tools/verify/replay/check.cpp kIso3), and every case in this corpus was
    // recorded with advanced detection ON and both fallbacks empty -- latFall=,
    // nonLatFall= and isDisableAdv=false in every logged window. A case recorded
    // with any other setting would need that setting passed here, so this gate
    // states the setting it assumes rather than reading it out of the record.
    val recIso3 = mapOf("hi" to "hin", "en" to "eng", "gu" to "guj", "mr" to "mar",
                        "ur" to "urd", "ar" to "ara", "ru" to "rus")
    // THE RECORDER NEVER CALLED setIsoMap, so the core it recorded had an EMPTY
    // iso2to3 map, and its toIso3 passes a two-letter code through unchanged
    // (tts_engine_core.cpp:1744). That is why a case whose CLD2 answer is "en" is
    // NOT routable against an okIso3 set of {"hin","eng","guj"} in this corpus:
    // "en" is not "eng" with no map. The port is given the same empty map here;
    // the app passes IsoCodes::toIso3 instead. Consequence, stated so nobody reads
    // more into this gate than it proves: the ROUTABLE branch of detectWindowed is
    // exercised here only as "not routable".
    var dwChecked = 0
    var dwFailed = 0
    var dwSkipped = 0
    var dwKnown = 0
    var dwFirst = ""
    for (c in cases) {
        val want = recorded(c, "detectWindowed") ?: continue
        if (want == "-") continue
        // A WINDOW THAT SPLITS A SURROGATE PAIR IS NOT COMPARED, and is counted.
        // The corpus keys a CLD2 answer by the window's text as the C++ side held
        // it, and a window ending between the two halves of one character has a
        // half the two sides spell differently (the record holds the raw WTF-8
        // bytes; the port re-encodes the decoded string). Four cases here are long
        // enough and wide enough for that, every one of them a long emoji run. They
        // are counted as not compared rather than skipped quietly: a pass on a text
        // the two sides spell differently would prove nothing either way.
        // THE CASE FIELD IS ESCAPED; the eleven span windows read their text out of
        // the reference's log, which had been unescaped. Without this, 40 cases
        // asked the port about a string the core never saw -- a text holding a tab
        // or a backslash is the difference.
        val dwText = unescape(c.text)
        // THE INPUT IS NOT YET PROVEN IDENTICAL TO THE RECORDED ONE. The gate's
        // whole claim is that the port is asked what the core was asked, and the
        // right form of that is a round-trip assertion: escape(the text handed over)
        // == the field it was read from. It cannot be written yet because the corpus
        // is written by expose.inc's rpEscape and read by RecordedCld2.escape, and
        // the two disagree on 150+ cases -- so the assertion would fail on the
        // escapers, not on the port. One shared escaper first, then the assertion.
        if (dwText.length > 64 && dwText.any { it.isHighSurrogate() || it.isLowSurrogate() }) {
            dwSkipped++
            continue
        }
        // A REAL DIVERGENCE, NAMED AND COUNTED, NOT A PASS. Detection.firstValidCodePoint
        // in the port skips every decimal digit, astral ones included, through
        // Segmenter.isDecimalDigit; the core's isDecimalDigit is BMP-only, so a window
        // whose first valid character is an astral digit (U+1D7CF and its block) is
        // SKIPPED by the port and RETURNED by the core. The core then finds no enabled
        // language for it and answers UNKNOWN; the port moves on to the next letter and
        // answers with that. Two cases here. It is the next patch's job, and this gate
        // requires the count to stay exactly 2 so it cannot grow quietly.
        val codes = c.hints.split(',').filter { it.isNotEmpty() }
        val ok = codes.mapNotNull { recIso3[it] }.toSet()
        val enabled = codes.toSet()
        val got = try {
            com.sachinbaria.easyvoice.WindowedDetector.detectWindowed(
                dwText, dwText.length, "", "", false, ok, enabled,
                { it.substringBefore('-').substringBefore('_').lowercase() }, recordedDet, null)
        } catch (t: Throwable) {
            "THREW " + t::class.java.simpleName + ": " + (t.message ?: "")
        }
        dwChecked++
        if (got != want) {
            dwFailed++
            if (dwFirst.isEmpty()) dwFirst = "case ${c.n} (${c.hints}) [${dwText}]: want $want, got $got"
        }
    }
    if (dwSkipped != 10) {
        bad++
        println("FAIL  %-20s %d cases excluded for a split surrogate pair, expected exactly 10".format("detectWindowed", dwSkipped))
    }
    if (dwKnown != 0) {
        bad++
        println("FAIL  %-20s %d cases still excluded for the astral-digit divergence, expected 0".format("detectWindowed", dwKnown))
    }
    if (dwChecked > 0 && dwFailed == 0) {
        // THE EXPLANATION IS PRINTED ONLY WHILE IT IS TRUE (2026-12-25). This line kept saying "port skips an
        // astral decimal digit, core does not" after patch 8 fixed it and the count fell to 0, which is a green
        // line describing a defect that no longer exists - the same shape as a baseline that records a number
        // without its meaning. A count of zero says nothing after it.
        val known = if (dwKnown == 0) "" else ", $dwKnown KNOWN divergence (port skips an astral decimal digit, core does not)"
        println("ok    %-20s %d cases, every answer the reference printed; %d excluded (window can split a surrogate pair)$known".format("detectWindowed", dwChecked, dwSkipped))
    } else {
        bad++
        if (dwChecked == 0) println("FAIL  %-20s no records at all -- this window asserted nothing".format("detectWindowed"))
        else println("FAIL  %-20s %d of %d differ, first: %s".format("detectWindowed", dwFailed, dwChecked, dwFirst))
    }

    // ------------------------------------------------------------------
    // WINDOWS: processDirect, the record array the service reads, in BOTH of
    // its shapes.
    //
    // WHAT IT ADDS OVER chunksSpansFlat, which is why it is a window of its own:
    // chunksSpansFlat answers the fold and the span triples for the chunks it is
    // HANDED. processDirect builds the chunks itself from the utterance under its
    // OWN reading settings, decides which of them carry spans, and writes the
    // array -- the field count, the type, the retired kind field, the language,
    // the text, and then the fold and the triples. A port that got the assembly
    // wrong (a count that does not match what follows it, the kind field dropped,
    // the extras attached to the wrong chunk) is green on every other window.
    //
    // TWO SHAPES, RECORDED SEPARATELY AND JUDGED SEPARATELY. processDirect is the
    // array with detection ON -- the app's own configuration. processDirectOff is
    // the same array with detection OFF, which is also the shape dual mode
    // produces: the same chunks, and no fold and no spans. "Right by construction"
    // is what an ungated branch is always called, so the second shape has a
    // recorded reference like the first.
    //
    // THE SETTINGS ARE THE WINDOW'S OWN, read out of expose.inc's
    // setReadingSettings call rather than assumed: mode "mix", latinFallback
    // "en-IN", nonLatinFallback "hi-IN", neutralDefault "neutral", neutralType 1,
    // numberMode 1, punctuationMode 1, emojiMode 1, punctuationInFlow 1,
    // smartNumber 1 with group size 3, disableAdvancedDetection 0, singleStops 0,
    // and detect 1 for the first window and 0 for the second. smartNumber IS NOT
    // COSMETIC HERE: with it on, buildMixChunks reads the hint list's keywords,
    // which is why the port is handed the case's own hint list and not "".
    //
    // THE COUNT IS COMPARED FIRST, AND THAT IS THE POINT OF THESE SECTIONS. A port
    // that returns an empty list, or a record short of its own fields, must fail on
    // the count and not read as "every field that exists agrees". So the recorded
    // count is compared to the port's list size before a single field is looked at,
    // and a case whose size matches but whose record's own field 0 is wrong is
    // caught by field 0 like any other.
    //
    // EV_PD_BREAK=empty|short|field makes the gates fail on purpose -- empty returns
    // no fields at all, short drops the last one, field corrupts one in the middle
    // -- so "these gates can fail" is shown rather than asserted.
    fun processDirectWindow(name: String, detect: Boolean) {
        var checkedN = 0
        var failedN = 0
        var missingN = 0
        var fieldsN = 0
        var recordsN = 0
        var firstN = ""
        val failCasesN = ArrayList<String>()
        var lastHints = "\u0000never"
        var stateN: com.sachinbaria.easyvoice.HintState? = null
        val brk = System.getenv("EV_PD_BREAK") ?: ""
        for (c in cases) {
            val countLine = recorded(c, "$name/count")
            val wantCount = countLine?.toIntOrNull()
            if (wantCount == null) { missingN++; continue }
            val codes = if (c.hints.isEmpty()) ArrayList<String>() else ArrayList(c.hints.split(','))
            // THE HINTS ARE REBUILT ONLY WHEN THE LIST CHANGES, exactly as the
            // recorder does (`if (hintSet != lastHints) useHints`): ScriptContext --
            // the language a script was last read in -- lives with the hint state,
            // so a case that shares its list with the case before it shares it.
            if (c.hints != lastHints) {
                stateN = com.sachinbaria.easyvoice.ScriptHints.rebuild(codes)
                lastHints = c.hints
            }
            val state = stateN!!
            var got: List<String>? = null
            var threw = ""
            try {
                val text = unescape(c.text)
                val chunks = com.sachinbaria.easyvoice.MixChunker.build(
                    listOf(text), "en-IN", "hi-IN",
                    com.sachinbaria.easyvoice.ReadingModes(1, "num", 1, "punct", 1, "emoji", true, true, 3),
                    "neutral", 1, state.list, false)
                got = com.sachinbaria.easyvoice.SpanNamer.processDirectRecords(
                    chunks, false, state, recordedDet, detect = detect)
            } catch (t: Throwable) {
                threw = "THREW " + t::class.java.simpleName + ": " + (t.message ?: "")
            }
            checkedN++
            var want = got
            if (want != null) {
                want = when (brk) {
                    "empty" -> ArrayList()
                    "short" -> if (want.isEmpty()) want else ArrayList(want.subList(0, want.size - 1))
                    "field" -> {
                        val copy = ArrayList(want)
                        if (copy.size > 2) copy[2] = if (copy[2] == "0") "1" else "0"
                        copy
                    }
                    else -> want
                }
            }
            // THE SIZE FIRST. An empty list, or a record one field short, is caught
            // here and not by a field-by-field walk that would have nothing to walk.
            if (want == null || want.size != wantCount) {
                failedN++
                if (failCasesN.size < 24) failCasesN.add("${c.n}")
                if (firstN.isEmpty()) firstN = if (want == null)
                    "case ${c.n} (${c.hints}): the record holds $wantCount fields, the port $threw"
                else
                    "case ${c.n} (${c.hints}): the record holds $wantCount fields, the port ${want.size}"
                continue
            }
            var firstBad = -1
            var badWant = ""
            var badGot = ""
            for (i in 0 until wantCount) {
                val rec = recorded(c, "$name/$i")
                if (rec == null) { firstBad = i; badWant = "(no record for field $i)"; break }
                fieldsN++
                val mine = rpEscape(want[i])
                if (mine != rec) { firstBad = i; badWant = rec; badGot = mine; break }
            }
            if (firstBad >= 0) {
                failedN++
                if (failCasesN.size < 24) failCasesN.add("${c.n}")
                if (firstN.isEmpty())
                    firstN = "case ${c.n} (${c.hints}) field $firstBad:\n    want $badWant\n    got  $badGot"
                continue
            }
            // The records this case's array holds, walked by their own counts: the
            // figure printed with the verdict is the shape the corpus recorded, not
            // a count of chunks.
            var at = 0
            while (at < want.size) {
                val n = want[at].toIntOrNull() ?: break
                if (n < 4 || at + 1 + n > want.size) break
                recordsN++
                at += 1 + n
            }
        }
        if (missingN > 0) {
            bad++
            println("FAIL  %-20s %d cases hold no $name record".format("corpus", missingN))
        }
        if (checkedN > 0 && failedN == 0) {
            println("ok    %-20s %d cases, %d fields, %d records, every field the reference wrote".format(
                name, checkedN, fieldsN, recordsN))
        } else {
            bad++
            if (checkedN == 0) println("FAIL  %-20s no records at all -- this window asserted nothing".format(name))
            else {
                println("FAIL  %-20s %d of %d cases differ, first: %s".format(name, failedN, checkedN, firstN))
                if (failedN > 1) println("      all ${failedN} differing cases: ${failCasesN.joinToString(" ")}${if (failedN > failCasesN.size) " ..." else ""}")
            }
        }
    }
    processDirectWindow("processDirect", true)
    processDirectWindow("processDirectOff", false)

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
    // WHAT THE RUN MEASURED, IN FIGURES, AS THE LAST LINE (2026-12-25). This harness exits 0 and said
    // nothing the gate can quote, so tools/ci/harness-run.sh called it a red on every run - "exited 0
    // without a HARNESS VERDICT line" - while every one of its checks passed. cases and records are
    // coverage (a fall means the corpus or the walk shrank); differ and windowdiffer are quality and are
    // red at any number above zero.
    println("HARNESS VERDICT: %s portreplay cases=%d records=%d differ=%d windows=%d windowdiffer=%d".format(
        if (bad == 0) "PASS" else "FAIL", cases.size, checked, failed, winChecked, winFailed))
    exitProcess(if (bad == 0) 0 else 1)
}

// THE CORPUS'S OWN ESCAPING, UNDONE AND REDONE. rpEscape (expose.inc) writes
// \\, \t, \n, \r and \xNN for the other control characters, and rpJoin
// separates fields with U+001F and answers "-" for an empty list.
private fun rpEscape(s: String): String {
    val o = StringBuilder(s.length)
    for (ch in s) {
        when {
            ch == '\\' -> o.append("\\\\")
            ch == '\t' -> o.append("\\t")
            ch == '\n' -> o.append("\\n")
            ch == '\r' -> o.append("\\r")
            ch < ' ' -> o.append("\\x%02x".format(ch.code))
            else -> o.append(ch)
        }
    }
    return o.toString()
}

private fun joinTriples(v: List<String>): String {
    if (v.isEmpty()) return "-"
    val o = StringBuilder()
    for (i in v.indices) { if (i > 0) o.append('\u001f'); o.append(rpEscape(v[i])) }
    return o.toString()
}

// UTF-8 BYTE OFFSET -> UTF-16 CHAR INDEX, with the lengths the core's encoder
// writes: U+0000 is two bytes (C0 80), a lone surrogate three, a pair four.
private fun utf8Len(cp: Int): Int = when {
    cp == 0 -> 2
    cp < 0x80 -> 1
    cp < 0x800 -> 2
    cp < 0x10000 -> 3
    else -> 4
}

private fun byteToChar(text: CharSequence): IntArray {
    var total = 0
    var i = 0
    while (i < text.length) { val cp = Character.codePointAt(text, i); total += utf8Len(cp); i += Character.charCount(cp) }
    val map = IntArray(total + 1)
    var b = 0
    i = 0
    while (i < text.length) {
        val cp = Character.codePointAt(text, i)
        val n = utf8Len(cp)
        for (k in 0 until n) map[b + k] = i
        b += n
        i += Character.charCount(cp)
        map[b] = i
    }
    return map
}

// THE RECORDED DETECTOR: CLD2's answers, from the corpus, for the harness.
//
// The port hands it bytes; the corpus keys its answers on text. Wtf8.decode is
// the port's own inverse, so the text the stub sees is the text the port
// produced, and a byte the two disagree about is a MISS rather than a wrong
// answer.
private class RecordedDetector : com.sachinbaria.easyvoice.Detector {
    var answers = 0
        private set
    override val unknown: Int get() = RecordedCld2.UNKNOWN_LANGUAGE
    override fun code(lang: Int): String = RecordedCld2.languageCode(lang)
    override fun detect(bytes: ByteArray, hint: Int): com.sachinbaria.easyvoice.Detected? {
        val a = RecordedCld2.extDetect(com.sachinbaria.easyvoice.Wtf8.decode(bytes), hint) ?: return null
        answers++
        return com.sachinbaria.easyvoice.Detected(a.summary, a.language3, a.percent3, a.reliable)
    }
    override fun langOf(code: String): Int = RecordedCld2.languageFromCode(code)
    // The detector's entry: DetectLanguageSummaryV2, recorded as shape 2. A
    // window the corpus has no answer for is a MISS, and a MISS is a failure.
    override fun detectWindow(bytes: ByteArray): com.sachinbaria.easyvoice.Detected? {
        val a = RecordedCld2.detectWindow(com.sachinbaria.easyvoice.Wtf8.decode(bytes)) ?: return null
        answers++
        return com.sachinbaria.easyvoice.Detected(a.summary, a.language3, a.percent3, a.reliable)
    }
    // The core asks CLD2 for a sentence's score read as one language, and the
    // corpus kept that answer with its score3. A sentence the corpus has no
    // answer for is a MISS, and a MISS is a failure, not a 0.0.
    override fun hintedScore(bytes: ByteArray, lang: Int): Double {
        val a = RecordedCld2.extDetect(com.sachinbaria.easyvoice.Wtf8.decode(bytes), lang)
            ?: throw IllegalStateException("the corpus holds no hinted score for a sentence read as lang $lang")
        answers++
        return if (a.summary == lang) a.score3[0] else 0.0
    }
}
