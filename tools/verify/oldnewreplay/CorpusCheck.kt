package com.sachinbaria.easyvoice

import java.io.File
import java.util.zip.GZIPInputStream

// THE PORT AGAINST THE RECORDED CORE (2026-12-26).
//
// tools/verify/oldnew/corpus/oldnew.corpus.gz holds what the C++ core in this tree answered for
// oldnew's 104,640 cases. This walks the same cases in the same order, asks the port the same
// question, and compares the recorded line. It needs the corpus, kotlinc and libcld2bridge.so -
// not the old core, which is what lets it speak after the C++ is deleted.
//
// THE TRAVERSAL IS ASSERTED BEFORE THE FIRST COMPARISON. The corpus's rows carry no settings: the
// settings exist only as the ORDER of the dump. A reader that walked a different loop would
// compare answers to the wrong cases and still print a number, so every structural fact this
// reader relies on is checked first - the header's counts against the rows, 24 P + 12 Q + 4 A in
// every block, ids monotonic from 0 - and a mismatch stops the run before it compares anything.

private val MODE_TRIPLES = arrayOf(
    intArrayOf(0, 0, 0), intArrayOf(1, 1, 1), intArrayOf(2, 2, 2),
    intArrayOf(3, 3, 3), intArrayOf(0, 3, 1), intArrayOf(2, 0, 3))

private val SETS = arrayOf(
    arrayOf("hi", "en", "gu"), arrayOf("en", "hi", "mr"), arrayOf("en", "ru", "uk"),
    arrayOf("en", "ar", "ur", "fa"), arrayOf("zh", "ja", "ko", "th"), arrayOf(),
    arrayOf("en"), arrayOf("en", "hi", "ar", "zh", "ru", "gu", "ta", "bn"))

// oldnew/main.cpp's E(): printable ASCII as itself, everything else (and the backslash) as \uXXXX
// per UTF-16 unit. EA() joins with a TAB.
private fun escape(s: String): String {
    val b = StringBuilder(s.length + 8)
    for (c in s) {
        if (c.code in 0x20..0x7E && c != '\\') b.append(c)
        else b.append("\\u").append("%04X".format(c.code))
    }
    return b.toString()
}

private fun escapeAll(a: Array<String>?): String = if (a == null) "\\N" else a.joinToString("\t") { escape(it) }

// The corpus's T lines: \\ \t \n \0 and \uXXXX.
private fun unescape(s: String): String {
    val out = StringBuilder(s.length)
    var i = 0
    while (i < s.length) {
        val c = s[i]
        if (c == '\\' && i + 1 < s.length) {
            val n = s[i + 1]
            when {
                n == 'u' && i + 5 < s.length -> { out.append(s.substring(i + 2, i + 6).toInt(16).toChar()); i += 6 }
                n == 't' -> { out.append('\t'); i += 2 }
                n == 'n' -> { out.append('\n'); i += 2 }
                n == '0' -> { out.append('\u0000'); i += 2 }
                else -> { out.append(n); i += 2 }
            }
        } else { out.append(c); i++ }
    }
    return out.toString()
}

private fun iso3Of(code: String): String = when (code) {
    "hi" -> "hin"; "en" -> "eng"; "gu" -> "guj"; "mr" -> "mar"; else -> code
}

// One case's settings, published the way the app publishes them (EasyVoiceTtsService.tellCoreReading).
private fun publish(mode: String, triple: IntArray, sm: Boolean, detect: Boolean, quick: Boolean) {
    EngineSettings.setReadingSettings(
        arrayOf("eng", "hin", mode, "eng", "hin", "guj", "eng"),
        intArrayOf(triple[0], triple[1], triple[2], 1, if (sm) 1 else 0, 2, 1, 0, if (detect) 1 else 0, if (quick) 1 else 0))
}

// THE DEPARTURES: EVERY DIFFERENCE THIS READER ALLOWS, NAMED, COUNTED, AND WITH ITS REASON (2026-12-26).
//
// The gate is not `differ == 0`, because some differences are decisions and pretending otherwise
// would keep it red forever. It is also not a tolerance: the run passes only when EVERY difference
// belongs to one of these families AND each family's count is exactly the number below. So a family
// that shrinks or grows, a difference that belongs to no family, or a new kind of difference fails
// BY NAME, rather than hiding inside a total that nobody re-adds. Changing a number here is a
// decision with a reason, which is why the reason is a field and not a comment.
private class Departure(val name: String, val expected: Int, val reason: String)

// THE LIST IS EMPTY, AND THAT IS THE MEASUREMENT (2026-12-26). The corpus was re-recorded in the
// state the app is actually in - the iso map published, which the first recording never did - and
// against it this reader compares 115,104 answers and finds NONE that differ: P 0, Q 0, A-windowed
// 0, A-fold 0. So there is nothing to excuse, and the six families that stood here were the
// recording's, not the port's (tools/verify/oldnewreplay/DECISIONS.md tells that story).
//
// THE MECHANISM STAYS BECAUSE IT IS THE PART THAT CAN FAIL. A difference today belongs to no family,
// so it fails BY NAME and the run goes red: naming it is then a decision with a reason and a count,
// taken deliberately, not a number edited to make a red go away.
private val DEPARTURES = listOf<Departure>(
    Departure("the-port-answered-nothing-where-the-recording-has-an-answer", 0,
        "A LABEL, NOT A TOLERANCE (2026-12-30). It exists so that a mode the app deletes cannot disappear into " +
            "UNCLASSIFIED: when dual and multilingual went, 31,200 Q rows landed in the catch-all and the run could " +
            "only say the list did not add up. Pinned at 0 on purpose - any case where the port answers nothing and " +
            "the recording has an answer fails by name here, which is exactly what a second deletion must do."))

fun main(args: Array<String>) {
    // THE DETECTOR IS A HARD REQUIREMENT, CHECKED BEFORE ANY CASE. The port reaches CLD2 through
    // Cld2Bridge, which loads -Dev.cld2 when it is set; a harness whose library failed to load
    // would compare against a port that cannot answer, so this fails here instead.
    check(Cld2Bridge.ensureLoaded()) {
        "CANNOT SEE: libcld2bridge.so did not load (run.sh passes it as -Dev.cld2), so the port cannot answer"
    }
    val root = System.getProperty("ev.root") ?: "."
    val corpus = args.getOrNull(0) ?: "$root/tools/verify/oldnew/corpus/oldnew.corpus.gz"

    val header = LinkedHashMap<String, MutableList<String>>()
    val body = ArrayList<String>()
    GZIPInputStream(File(corpus).inputStream()).bufferedReader(Charsets.UTF_8).forEachLine { line ->
        when {
            line.startsWith("@count\t") -> { val f = line.split('\t'); header.getOrPut("@count." + f[1]) { ArrayList() } += f[2] }
            line.startsWith("@") -> { val f = line.split('\t'); header.getOrPut(f[0]) { ArrayList() } += (if (f.size > 1) f[1] else "") }
            line.isNotEmpty() -> body += line
        }
    }
    fun h(key: String): String = header[key]?.firstOrNull() ?: error("the corpus header has no $key")
    fun hc(kind: String): Int = h("@count." + kind).toInt()

    val texts = h("@texts").toInt()
    val sets = h("@sets").toInt()
    val wantT = hc("T"); val wantP = hc("P"); val wantQ = hc("Q"); val wantA = hc("A")
    val wantCases = h("@cases").toInt()

    var bad = 0
    fun must(ok: Boolean, what: String) { if (!ok) { println("FAIL  $what"); bad = 1 } }

    // ---- the traversal, asserted before anything is compared -------------------------
    must(sets == SETS.size, "the corpus says $sets language sets, this reader knows ${SETS.size}")
    val blockTexts = ArrayList<String>()
    var blockRows = ArrayList<MutableList<String>>()
    for (line in body) {
        if (line.startsWith("T\t")) { blockTexts += line.substringAfter("T\t"); blockRows.add(ArrayList()) }
        else if (blockRows.isEmpty()) must(false, "a row before the first T line") else blockRows.last() += line
    }
    must(blockTexts.size == texts * sets, "the corpus has ${blockTexts.size} blocks, texts x sets is ${texts * sets}")
    // One block is oldnew/main.cpp's own loop, and the counts follow from its shape rather than
    // from a number copied out of the corpus: for each dual, each of the 6 modes, each quick and
    // each sm, skipping dual+quick - so 6*2*2 P (detect on) and 6*2 Q (detect off) - then
    // dis x quick for A. The reader walks that same loop below; if the two ever disagree the
    // block counts catch it here, before a single answer is compared.
    val wantPerBlockP = MODE_TRIPLES.size * 2 * 2
    val wantPerBlockQ = MODE_TRIPLES.size * 2
    val wantPerBlockA = 4
    var nP = 0; var nQ = 0; var nA = 0
    for ((bi, rows) in blockRows.withIndex()) {
        val p = rows.count { it.startsWith("P\t") }; val q = rows.count { it.startsWith("Q\t") }; val a = rows.count { it.startsWith("A\t") }
        nP += p; nQ += q; nA += a
        if (p != wantPerBlockP || q != wantPerBlockQ || a != wantPerBlockA) {
            must(false, "block $bi has P=$p Q=$q A=$a, the traversal's own loop gives $wantPerBlockP/$wantPerBlockQ/$wantPerBlockA"); break
        }
    }
    must(blockTexts.size == wantT, "T lines: walked ${blockTexts.size}, header says $wantT")
    must(nP == wantP, "P lines: walked $nP, header says $wantP")
    must(nQ == wantQ, "Q lines: walked $nQ, header says $wantQ")
    must(nA == wantA, "A lines: walked $nA, header says $wantA")
    must(wantP + wantQ + wantA == wantCases, "header cases $wantCases is not P+Q+A")
    var expectId = 0
    outer@ for (rows in blockRows) for (row in rows) {
        val id = row.split('\t')[1].toInt()
        if (id != expectId) { must(false, "ids are not the traversal's: expected $expectId, found $id"); break@outer }
        expectId++
    }
    if (bad != 0) { println("NOT COMPARED: the traversal does not match the corpus, so nothing was checked"); kotlin.system.exitProcess(1) }
    println("traversal ok: $texts texts x $sets sets, T=${blockTexts.size} P=$nP Q=$nQ A=$nA, $wantCases cases")

    // ---- the walk -------------------------------------------------------------------
    var compared = 0; var differ = 0
    // WHERE A DIFFERENCE IS, not only how many: a count over four different comparisons says
    // nothing about which of them the port gets wrong.
    val byKind = LinkedHashMap<String, IntArray>()   // kind -> [compared, differ]
    var tailRows = 0
    // THE DUAL ARM IS RETIRED, COUNTED, AND SAID OUT LOUD (2026-12-30). Dual and multilingual were deleted on the
    // owner's order, so the Q rows - which are the dual arm of this traversal - are a recording of a mode the app no
    // longer has. They are still READ, so the block accounting and the traversal assertions are untouched, and they
    // are counted here rather than quietly skipped: a future reader must be able to see how many rows left and why.
    var retiredDual = 0
    val families = LinkedHashMap<String, Int>()
    // A lone surrogate is the one input family the port and the core are known to treat
    // differently, so the P/Q differences are counted against it rather than assumed to be it.
    val pqFamily = LinkedHashMap<String, Int>()
    fun hasLoneSurrogate(t: String): Boolean {
        var i = 0
        while (i < t.length) {
            val c = t[i]
            if (Character.isHighSurrogate(c)) {
                if (i + 1 < t.length && Character.isLowSurrogate(t[i + 1])) { i += 2; continue }
                return true
            }
            if (Character.isLowSurrogate(c)) return true
            i++
        }
        return false
    }
    val examples = ArrayList<String>()
    // EVERY DIFFERENCE, IN FULL, WHEN ASKED FOR. A count says how many; attributing them needs
    // the case, the text and the settings, which is more than a sample can carry.
    val dump = System.getProperty("ev.dump")?.let { StringBuilder() }
    val loneTexts = HashSet<String>()
    val examplesBy = HashMap<String, Int>()
    fun cmp(kind: String, what: String, want: String, got: String) {
        compared++
        val k = byKind.getOrPut(kind) { IntArray(2) }
        k[0]++
        if (want != got) {
            differ++; k[1]++
            // A WHOLE MODE CAN NO LONGER HIDE IN UNCLASSIFIED (2026-12-30). When dual was deleted, 31,200 Q rows
            // went to "unclassified" and the run said "THE LIST DOES NOT ADD UP" without naming why. This label
            // says what happened in one phrase, and DEPARTURES pins it at 0, so a mode deletion fails BY NAME.
            if (got.isEmpty() && want.isNotEmpty()) {
                families["the-port-answered-nothing-where-the-recording-has-an-answer"] =
                    (families["the-port-answered-nothing-where-the-recording-has-an-answer"] ?: 0) + 1
            }
            dump?.let { d ->
                d.append(kind).append('|').append(what).append('|')
                    .append(want.replace("\n", "\\n")).append('|')
                    .append(got.replace("\n", "\\n")).append('\n')
            }
            examplesBy[kind] = (examplesBy[kind] ?: 0) + 1
            if (examplesBy[kind]!! <= 2) examples += "$what\n      recorded: ${want.take(400)}\n      port:     ${got.take(400)}"
        }
    }

    // THE ISO MAP IS LEFT EMPTY, because oldnew/main.cpp never publishes one: tts_engine_core.cpp
    // starts with an empty map (1743) and toIso3 leaves a two-letter code as it is when the map has
    // nothing for it. Publishing {en->eng, hi->hin} here was this reader's second bug and put
    // three-letter codes where the core answered two.
    var appliedSet = -1
    for ((bi, rows) in blockRows.withIndex()) {
        val setIdx = bi / texts
        val set = SETS[setIdx]
        val iso3 = set.map { iso3Of(it) }.toTypedArray()
        // THE SETTERS RUN ONCE PER LANGUAGE SET, NOT ONCE PER BLOCK, AND THAT IS NOT TIDYING
        // (2026-12-26). oldnew/main.cpp publishes setDetectSets and setLanguageHints BEFORE its
        // texts loop, so the core kept ONE hint state - and one process-wide ScriptContext - across
        // all 327 texts of a set. A harness that publishes them once per block and a core that
        // publishes them once per set are running DIFFERENT PROGRAMS, and the difference shows up
        // only in the not-sure chain, which reads "the language the script was last read in" from a
        // context that a new HintState CLEARS. So every block started empty and a one-word
        // Devanagari text fell through to CLD2's pick (mr) where the recording, with the context its
        // set had built, answered hi. 28 differences (F2), all of them this reader's.
        // Nobody would find that from the numbers: it needed one case run twice in one process with
        // one variable changed. Do not move these back inside the loop.
        // The hints are the TWO-LETTER set, as main.cpp publishes them; the iso3 array is for the
        // detect sets only. Passing the three-letter codes here was this reader's first bug.
        if (setIdx != appliedSet) {
            EngineSettings.setDetectSets(iso3, set.copyOf())
            EngineSettings.setLanguageHints(set.copyOf())
            appliedSet = setIdx
        }
        val text = unescape(blockTexts[bi])
        var r = 0
        for (dual in 0..1) for (m in 0 until MODE_TRIPLES.size) for (quick in 0..1) for (sm in 0..1) {
            if (dual == 1 && quick == 1) continue
            val row = rows[r++]
            val f = row.split('\t', limit = 4)
            // RETIRED: THE DUAL ARM, because the app deleted dual mode (2026-12-30). The row is consumed above so
            // the block still accounts for every row it holds; what stops is the comparison, not the traversal.
            if (dual == 1) { retiredDual++; continue }
            publish("mix", MODE_TRIPLES[m], sm == 1, dual == 0, quick == 1)
            EasyVoiceTtsService.modeInt = MODE_TRIPLES[m][0]
            if (hasLoneSurrogate(text)) loneTexts.add(blockTexts[bi])
            val kind = if (dual == 1) "Q" else "P"
            val gotR = escapeAll(PortDirect.records(text))
            if (f[3] != gotR) {
                val k = if (hasLoneSurrogate(text)) "text has a lone surrogate" else "text has none"
                pqFamily[k] = (pqFamily[k] ?: 0) + 1
            }
            cmp(kind,
                "case " + f[1] + " " + row[0] + " dual=" + dual + " mode=" + m + " quick=" + quick + " sm=" + sm,
                f[3], gotR)
        }
        for (dis in 0..1) for (quick in 0..1) {
            val row = rows[r++]
            val rest = row.substringAfter('\t').substringAfter('\t').substringAfter('\t')
            val at = rest.indexOf("\t\\X\t")
            val wantFull = rest.substring(0, at)
            val wantFold = rest.substring(at + 4)
            val id = row.split('\t')[1]
            // THE RECORDING'S WINDOWED FIELD CARRIES THE CORE'S OWN DIAGNOSTIC AFTER A \u0001:
            // the C++ put the log line it wrote into the same array element as the answer. The
            // answer is what this harness compares; the tail is counted and printed rather than
            // silently dropped, because a run that ignored it without saying so would be hiding
            // how much of the recording it did not read.
            // ELEMENT 0 CARRIES THE CORE'S LOG AFTER A \u0001 (tts_engine_core.cpp:2510 pushes
            // result + "\x01" + log); the elements after it are the fold's spans and ARE
            // compared. So the tail is cut out of element 0 and the array is put back together,
            // which compares the whole recorded answer rather than its first word.
            val parts = wantFull.split('\t')
            val cut = parts[0].indexOf("\\u0001")
            if (cut >= 0) tailRows++
            val wantAnswer = if (cut < 0) parts[0] else parts[0].substring(0, cut)
            val wantWhole = (listOf(wantAnswer) + parts.drop(1)).joinToString("\t")
            val gotW = escapeAll(PortDirect.windowed(text, "eng", "hin", dis == 1, quick == 1))
            val gotAnswer = gotW.substringBefore("\t")
            if (wantAnswer != gotAnswer) {
                // EVERY DIFFERENCE GETS A FAMILY, AND THE FAMILY IS THE KEY THE GATE CHECKS. The
                // recorded fold's first span language is element 2 (element 1 is the folded text).
                val foldFirst = parts.getOrNull(2) ?: ""
                val name = when {
                    wantAnswer == "UNKNOWN" && gotAnswer != "UNKNOWN" ->
                        if (gotAnswer == foldFirst) "f3-names-what-the-fallback-named"
                        else "f3-unknown-to-another-language"
                    wantAnswer == "UNKNOWN" || gotAnswer == "UNKNOWN" -> "unclassified"
                    wantAnswer == "ar" && gotAnswer != "ar" -> "f4-recording-answers-arabic-for-a-text-with-none"
                    wantAnswer == "zh-Hant" || (wantAnswer == "ja" && gotAnswer == "zh") ->
                        "f4-recording-answers-a-code-the-set-cannot-use"
                    wantAnswer == "en" -> "f4-mixed-script-recording-names-the-latin-part"
                    else -> "f4-sibling-languages-on-a-shared-script"
                }
                families[name] = (families[name] ?: 0) + 1
            }
            cmp("A-windowed", "case $id A dis=$dis quick=$quick (windowed)", wantWhole, gotW)
            cmp("A-fold", "case $id A dis=$dis quick=$quick (fold)", wantFold,
                escapeAll(PortDirect.foldAndSpans(text, quick == 1)))
        }
        if (rows.size != r) { println("FAIL  block $bi consumed $r of ${rows.size} rows"); bad = 1; break }
    }

    for (e in examples) println("DIFFER\n    $e")
    System.getProperty("ev.dump")?.let { java.io.File(it).writeText(dump.toString()) }
    println("retired-dual=$retiredDual (dual mode deleted 2026-12-30; those rows are read and not compared)")
    println("compared=$compared differ=$differ  by kind: " +
        byKind.entries.joinToString(" ") { "${it.key} ${it.value[1]}/${it.value[0]}" })
    println("P/Q differences by family: " + pqFamily.entries.joinToString(" ") { "${it.key}=${it.value}" } +
        " (distinct texts with a lone surrogate in the corpus: " + loneTexts.size + ")")

    println("A rows whose recording carried the core's diagnostic tail (answer compared, tail not): $tailRows")
    // THE GATE: every difference in a named family, every family's count exact, and the families
    // adding up to what the run actually saw. Anything else fails by name.
    // A CASE FOR A MODE THAT NO LONGER EXISTS PRODUCES NO CHUNKS, AND MUST KEEP DOING SO (2026-12-30). Retiring the
    // dual arm above takes the rows out of the comparison; this is the half that fails if the mode comes back. It
    // asks the port for both deleted modes directly, with a text the corpus uses, and any record at all is a red.
    publish("dual", MODE_TRIPLES[0], false, false, false)
    val dualNow = PortDirect.records(blockTexts[0])
    publish("multilingual", MODE_TRIPLES[0], false, false, false)
    val multiNow = PortDirect.records(blockTexts[0])
    if (dualNow.isNotEmpty() || multiNow.isNotEmpty()) {
        bad = 1
        println("FAIL  a mode that no longer exists answered again: dual=[" + escapeAll(dualNow) +
            "] multilingual=[" + escapeAll(multiNow) + "]")
    } else {
        println("deleted modes answer nothing: dual and multilingual each produced no records, as they must")
    }

    val expectedTotal = DEPARTURES.sumOf { it.expected }
    var gateOk = bad == 0 && compared > 0
    val observedTotal = families.values.sum()
    println("DEPARTURES - each a decision, not a tolerance:")
    for (d in DEPARTURES) {
        val got = families[d.name] ?: 0
        val ok = got == d.expected
        if (!ok) gateOk = false
        println("  " + (if (ok) "ok      " else "MISMATCH") + " " + d.name + ": " + got +
            " (expected " + d.expected + ") - " + d.reason)
    }
    for ((name, n) in families) if (DEPARTURES.none { it.name == name }) {
        gateOk = false
        println("  UNNAMED $name: $n difference(s) belong to no family in the table")
    }
    val unclassified = differ - observedTotal
    if (unclassified != 0) {
        gateOk = false
        println("  UNCLASSIFIED: $unclassified difference(s) counted but in no family")
    }
    if (differ != expectedTotal) {
        gateOk = false
        println("  THE LIST DOES NOT ADD UP: the families name $expectedTotal, this run has $differ")
    }
    val verdict = if (gateOk) "PASS" else "FAIL"
    println("HARNESS VERDICT: $verdict oldnewreplay cases=${wantCases} compared=$compared differ=$differ departures=$expectedTotal")
    kotlin.system.exitProcess(if (verdict == "PASS") 0 else 1)
}
