package com.sachinbaria.easyvoice

// NAMING A SCRIPT TWO OR MORE LANGUAGES SHARE (tts_engine_core.cpp:3138).
//
// nameRunAlone names a run of a script one enabled language writes. When two or
// more write the same script -- English and French, Hindi and Marathi, Arabic
// and Urdu -- a run is not the unit: a sentence is. This walks every run of the
// script over every text of the utterance, cuts the words into sentences, and
// names each sentence once, so an English word inside an Urdu sentence does not
// leave the Urdu on either side of it to be guessed alone.
//
// The order of the answers, and why each comes where it does:
//
//   1. THE LETTERS. A language's letters rule it out; when one is left, it is
//      that language. `open` languages (no CLDR locale, so nothing says which
//      letters they never write) are never ruled out.
//   2. CLD2, told the script's hint, on the whole sentence. Its answer counts
//      only if the letters allow it, it is the first answer, CLD2 calls itself
//      reliable, and the sentence has enough lettered words (kSureWords: three
//      on Devanagari, one everywhere else).
//   3. THE OTHER KEYBOARD (Arabic script). Letters the sentence's own spelling
//      rules out, but another keyboard types, are counted as their counterparts
//      -- only for CLD2's own first answer, and only with kKeyboardWords words.
//   4. HINDI BESIDE MARATHI OR NEPALI. CLD2 reads most short Marathi as Hindi.
//      A sentence CLD2 calls Hindi is Marathi when CLD2's score for the text
//      read as Marathi beats its score read as Hindi by more than kCloseScoreLog
//      in the log. It does not become sure: it does not set the context.
//   5. THE CONTEXT. A sentence nothing names is read in the language the script
//      was last read in -- unless it is a guest (see below), where the context
//      is exactly what must not apply.
//   6. GUESTS. Where another script has more lettered words in the sentence than
//      this one, this script's words are guests: each run of them is its own
//      text, named by its letters and CLD2, never by the context.
//
// NOT PORTED HERE: the core's CLD2 answer cache (cld2Unit/cld2HintedScore cache
// by bytes and hint). It is a cache, not a decision: same bytes and hint, same
// answer, only slower. It comes back with the call site.
internal object SharedSentences {

    // kSureWords (tts_engine_core.cpp:3098), indexed by slot.
    private val SURE_WORDS = intArrayOf(1, 1, 1, 1, 3, 1, 1)

    // kKeyboardWords (tts_engine_core.cpp:3113).
    private const val KEYBOARD_WORDS = 2

    // kCloseScoreLog (tts_engine_core.cpp:3136).
    private const val CLOSE_SCORE_LOG = -0.1

    private class Word(val t: Int, val r: Int, val w: RunWord, val sentence: Boolean)

    // RunWord (tts_engine_core.cpp:2914): a word's range in UTF-16 units, whether
    // a sentence end stands before its first letter or after its last, whether it
    // holds a letter at all, which sentence end ended it, and its first letter.
    private class RunWord(
        var start: Int,
        var end: Int,
        var endBefore: Boolean,
        var endAfter: Boolean,
        var letters: Boolean,
        var lastEnd: Int = 0,
        var first: Int = 0,
    )

    private class LetterLang(val bit: Int, val open: Boolean)

    private class Unit(
        var own: ULong,
        var lang: Int,
        var sure: Boolean,
        var pick: Int,
        var guest: Boolean,
        var lettered: Int,
        var kb: Boolean,
    )

    private class Pick(val at: Int, val top: Boolean)

    // ULongArray IS STILL EXPERIMENTAL (unsigned ARRAYS are, though ULong itself
    // has been stable since Kotlin 1.5), so the two masks below need the opt-in.
    // The annotation sits on this function and not on the file because these are
    // the only two declarations that need it.
    @OptIn(ExperimentalUnsignedTypes::class)
    fun name(
        texts: MutableList<SpanText>,
        s: Int,
        langs: List<String>,
        hints: HintState,
        detector: Detector,
    ) {
        // THE WORDS OF THE SCRIPT, in the order the texts and runs carry them,
        // each with whether a sentence starts at it.
        val words = ArrayList<Word>()
        var havePrev = false
        var prevT = 0
        var prevR = 0
        val inRun = ArrayList<RunWord>()
        for (t in texts.indices) {
            if (!texts[t].named) continue
            for (r in texts[t].runs.indices) {
                val run = texts[t].runs[r]
                if (run.script != s) continue
                runWords(texts[t].text, run.start, run.start + run.length, inRun)
                val between = havePrev && Spans.sentenceEndBetween(texts, prevT, prevR, t, r)
                for (k in inRun.indices) {
                    var sentence = words.isNotEmpty() && endsSentence(words[words.size - 1].w, inRun[k])
                    if (k == 0) sentence = sentence || between
                    words.add(Word(t, r, inRun[k], sentence))
                }
                havePrev = true
                prevT = t
                prevR = r
            }
        }
        val wCount = words.size
        val lCount = langs.size

        // GUESTS: in a sentence where another script has more lettered words than
        // this one, this script's words are guests.
        val guest = BooleanArray(wCount)
        run {
            val sentOf = ArrayList<Int>()
            val counts = ArrayList<IntArray>()
            counts.add(IntArray(64))
            val all = ArrayList<RunWord>()
            var anyRun = false
            var anyWord = false
            var lastEndAfter = false
            var lastWord = RunWord(-1, -1, false, false, false)
            var pT = 0
            var pR = 0
            for (t in texts.indices) {
                if (!texts[t].named) continue
                for (r in texts[t].runs.indices) {
                    val run = texts[t].runs[r]
                    if (anyRun && Spans.sentenceEndBetween(texts, pT, pR, t, r)) counts.add(IntArray(64))
                    runWords(texts[t].text, run.start, run.start + run.length, all)
                    for (w in all) {
                        if (anyWord && (lastEndAfter || w.endBefore) &&
                            !(lastWord.lastEnd == '.'.code && !w.endBefore && w.letters && smallLetter(w.first))
                        ) counts.add(IntArray(64))
                        if (w.letters && run.script in 0..63) counts[counts.size - 1][run.script]++
                        if (run.script == s) sentOf.add(counts.size - 1)
                        lastEndAfter = w.endAfter
                        lastWord = w
                        anyWord = true
                    }
                    anyRun = true
                    pT = t
                    pR = r
                }
            }
            if (sentOf.size == wCount) {
                for (i in 0 until wCount) {
                    val c = counts[sentOf[i]]
                    for (x in 0 until 64) if (x != s && c[x] > c[s]) { guest[i] = true; break }
                }
            }
        }

        // THE UNITS: a sentence of the script; a guest run on its own.
        val unitFirst = ArrayList<Int>()
        val unitLast = ArrayList<Int>()
        for (i in 0 until wCount) {
            val runChange = i > 0 && (words[i].t != words[i - 1].t || words[i].r != words[i - 1].r)
            val start = i == 0 || words[i].sentence || ((guest[i] || guest[i - 1]) && runChange)
            if (start) {
                unitFirst.add(i)
                unitLast.add(i)
            } else {
                unitLast[unitLast.size - 1] = i
            }
        }

        val info = letterLangs(s, langs)
        val everyLang = allOf(lCount)

        // Each word's letters, and on the Arabic script also with the other
        // keyboard's letters counted as their counterparts.
        val letters = ULongArray(wCount) { everyLang }
        val lettersKb = ULongArray(wCount) { everyLang }
        for (i in 0 until wCount) {
            if (!words[i].w.letters) continue
            val text = texts[words[i].t].text
            val a = lettersAllow(s, text, words[i].w.start, words[i].w.end, info, true, false)
            letters[i] = if (a != 0UL) a else everyLang
            if (s == 3) {
                val k = lettersAllow(s, text, words[i].w.start, words[i].w.end, info, true, true)
                lettersKb[i] = if (k != 0UL) k else everyLang
            }
        }

        fun sameRun(x: Int, y: Int) = words[x].t == words[y].t && words[x].r == words[y].r

        // A unit's text: each run's part of it -- a whole run with the spaces and
        // marks around its words -- joined by a space between runs.
        fun unitText(first: Int, last: Int): String {
            val joined = StringBuilder()
            var i = first
            while (i <= last) {
                var end = i
                while (end < last && sameRun(end + 1, i)) end++
                val run = texts[words[i].t].runs[words[i].r]
                val from = if (i == 0 || !sameRun(i - 1, i)) run.start else words[i].w.start
                val to = if (end + 1 >= wCount || !sameRun(end + 1, i)) run.start + run.length else words[end].w.end
                if (joined.isNotEmpty()) joined.append(' ')
                joined.append(texts[words[i].t].text, from, to)
                i = end + 1
            }
            return joined.toString()
        }

        val named = ArrayList<Unit>(unitFirst.size)
        for (u in unitFirst.indices) {
            val n = Unit(0UL, lCount, false, lCount, false, 0, false)
            var lettered = 0
            for (i in unitFirst[u]..unitLast[u]) lettered += if (words[i].w.letters) 1 else 0
            n.lettered = lettered
            val joined = unitText(unitFirst[u], unitLast[u])
            // The sentence's letters and marks together (the danda, the Arabic
            // full stop, count here).
            n.own = lettersAllow(s, joined, 0, joined.length, info)
            if (n.own == 0UL) n.own = everyLang // letters that rule each other out say nothing
            var ownKb = n.own
            if (s == 3) {
                ownKb = lettersAllow(s, joined, 0, joined.length, info, false, true)
                if (ownKb == 0UL) ownKb = everyLang
            }
            n.guest = guest[unitFirst[u]]
            if (ownKb == n.own && n.own != everyLang && oneBit(n.own)) {
                n.lang = firstBit(n.own)
                n.sure = true
                named.add(n)
                continue
            }
            val answer = answer(joined, s, hints, detector)
            if (ownKb != n.own) {
                // Letters another keyboard types ruled a language out: CLD2's own
                // reliable first answer may still name it; else the letters decide.
                val kbPick = pick(answer, langs, ownKb, detector)
                if (kbPick.at < lCount && !allows(n.own, kbPick.at) && kbPick.top && answer.reliable &&
                    n.lettered >= KEYBOARD_WORDS
                ) {
                    n.lang = kbPick.at
                    n.sure = true
                    n.own = ownKb
                    n.kb = true
                    named.add(n)
                    continue
                }
                if (n.own != everyLang && oneBit(n.own)) {
                    n.lang = firstBit(n.own)
                    n.sure = true
                    named.add(n)
                    continue
                }
            }
            val top = pick(answer, langs, n.own, detector)
            n.pick = top.at
            var closeScore = false
            if (s == 4 && n.pick < lCount && SpanNamer.canonicalLanguage(langs[n.pick]) == "hi") {
                // Hindi beside Marathi or Nepali: CLD2's scores read as each.
                val bytes = detectorBytes(joined)
                var hindi = -1.0
                var best = CLOSE_SCORE_LOG
                var to = lCount
                for (l in 0 until lCount) {
                    val c = SpanNamer.canonicalLanguage(langs[l])
                    if ((c != "mr" && c != "ne") || !allows(n.own, l)) continue
                    if (hindi < 0) hindi = detector.hintedScore(bytes, detector.langOf("hi"))
                    val other = detector.hintedScore(bytes, detector.langOf(c))
                    val v = Math.log((other + 1.0) / (hindi + 1.0))
                    if (v > best) { best = v; to = l }
                }
                if (to < lCount) {
                    n.pick = to
                    closeScore = true
                }
            }
            if (n.pick < lCount && top.top && answer.reliable && n.lettered >= SURE_WORDS[s] && !closeScore) {
                n.lang = n.pick
                n.sure = true
            }
            named.add(n)
        }

        // The script's first enabled language, where nothing else names one.
        var fallback = lCount
        run {
            val f = ScriptHints.fallbackOf(hints, s)
            if (f != detector.unknown) {
                val code = detector.code(f)
                if (code.isNotEmpty()) {
                    val canonical = SpanNamer.canonicalLanguage(code)
                    for (l in 0 until lCount) if (SpanNamer.canonicalLanguage(langs[l]) == canonical) { fallback = l; break }
                }
            }
        }
        val context = ScriptContext.language(s, hints)
        var contextAt = lCount
        if (context.isNotEmpty()) {
            val canonical = SpanNamer.canonicalLanguage(context)
            for (l in 0 until lCount) if (SpanNamer.canonicalLanguage(langs[l]) == canonical) contextAt = l
        }
        for (u in named.indices) {
            val n = named[u]
            if (n.sure) continue
            var lang = lCount
            // Not sure: the language the script was last read in (not for a guest);
            // then CLD2's best guess; then the script's first enabled language.
            if (!n.guest && contextAt < lCount && allows(n.own, contextAt)) lang = contextAt
            if (lang == lCount) lang = n.pick
            if (lang == lCount && fallback < lCount && allows(n.own, fallback)) lang = fallback
            if (lang == lCount) lang = if (n.own != everyLang) firstBit(n.own) else if (fallback < lCount) fallback else 0
            n.lang = lang
        }

        // What the script was last read in: the last sentence that was sure (not
        // a guest). A label read again on its own does not move it.
        for (u in named.size - 1 downTo 0) {
            if (named[u].sure && !named[u].guest) {
                ScriptContext.remember(s, langs[named[u].lang], hints)
                break
            }
        }

        val wordLang = IntArray(wCount)
        for (u in unitFirst.indices) for (i in unitFirst[u]..unitLast[u]) wordLang[i] = named[u].lang

        // A word whose letters say it is one other language is read in it; the
        // words between two such words of the same language join them.
        if (lettersSwitchWords(s) && lCount >= 2) {
            for (u in unitFirst.indices) {
                val own = named[u].lang
                var lastForeign = wCount
                var lastLang = lCount
                for (i in unitFirst[u]..unitLast[u]) {
                    if (!words[i].w.letters) continue
                    // In a sentence CLD2 named against another keyboard's letters,
                    // those letters do not take a word away from it.
                    val a = if (named[u].kb) lettersKb[i] else letters[i]
                    if (a == everyLang || allows(a, own) || !oneBit(a)) continue
                    val f = firstBit(a)
                    if (lastForeign < wCount && lastLang == f) {
                        var fits = true
                        var k = lastForeign + 1
                        while (k < i && fits) {
                            if (words[k].w.letters && !allows(if (named[u].kb) lettersKb[k] else letters[k], f)) fits = false
                            k++
                        }
                        if (fits) for (k2 in lastForeign + 1 until i) wordLang[k2] = f
                    }
                    wordLang[i] = f
                    lastForeign = i
                    lastLang = f
                }
            }
        }

        // Pieces: a word ends where the next word of its run starts, the run's
        // last word at the run's end.
        for (i in 0 until wCount) {
            val w = words[i]
            val run = texts[w.t].runs[w.r]
            val lastOfRun = i + 1 >= wCount || words[i + 1].t != w.t || words[i + 1].r != w.r
            val end = if (lastOfRun) run.start + run.length else words[i + 1].w.start
            texts[w.t].pieces[w.r].add(Pair(end, langs[wordLang[i]]))
        }
        // A run with no word in it (none can have one: a run starts at a letter)
        // still gets its language.
        for (t in texts) {
            if (!t.named) continue
            for (r in t.runs.indices) {
                if (t.runs[r].script == s && t.pieces[r].isEmpty()) {
                    val lang = if (wCount > 0) langs[wordLang[0]] else langs[0]
                    t.pieces[r].add(Pair(t.runs[r].start + t.runs[r].length, lang))
                }
            }
        }
    }

    // ---- the pieces of the walk ---------------------------------------------

    // runWords (tts_engine_core.cpp:2910): the words of [from, to): cut at
    // whitespace, and after a sentence end that a letter follows with no space
    // between. A full stop between digits ("3.5") ends nothing: a digit after it
    // takes that back.
    private fun runWords(text: CharSequence, from: Int, to: Int, out: MutableList<RunWord>) {
        out.clear()
        var cur = RunWord(-1, -1, false, false, false)
        fun close(at: Int) {
            if (cur.start >= 0) {
                cur.end = at
                out.add(cur)
            }
            cur = RunWord(-1, -1, false, false, false)
        }
        var pos = from
        while (pos < to) {
            val cp = Character.codePointAt(text, pos)
            val used = Character.charCount(cp)
            if (Segmenter.isJavaWhitespace(cp)) {
                close(pos)
                pos += used
                continue
            }
            val letter = Segmenter.isLetter(cp)
            if (letter && cur.start >= 0 && cur.endAfter) close(pos)
            if (cur.start < 0) cur.start = pos
            if (Spans.isSentenceEnd(cp)) {
                if (!cur.letters) cur.endBefore = true
                cur.endAfter = true
                cur.lastEnd = cp
            } else if (letter || Segmenter.isDecimalDigit(cp)) {
                cur.endAfter = false
                if (letter && !cur.letters) cur.first = cp
                cur.letters = cur.letters || letter
            }
            pos += used
        }
        close(to)
    }

    // A letter of a script with case, written small: after an abbreviation's full
    // stop ("натис. для") the sentence goes on, where after a sentence's it would
    // start with a capital (tts_engine_core.cpp:2942).
    // KEPT OURS (2026-12-26). The nearest platform answer is
    // UCharacter.hasBinaryProperty(cp, UProperty.LOWERCASE), and it differs on 550
    // characters both sides know: the core asks "cased, with no lowercase mapping",
    // which is not "is this lowercase". After an abbreviation's full stop that decides
    // whether the sentence goes on, so the table stays.
    private fun smallLetter(cp: Int): Boolean {
        if (cp in 'a'.code..'z'.code) return true
        if (cp < 0x80) return false
        return UnicodeData.inRanges(UnicodeData.cased, cp) && UnicodeData.valueOf(UnicodeData.lowerDelta, cp, 0) == 0
    }

    // Whether the full stop that ended word `prev` ends its sentence before word
    // `next` (tts_engine_core.cpp:2950).
    private fun endsSentence(prev: RunWord, next: RunWord): Boolean {
        if (!(prev.endAfter || next.endBefore)) return false
        if (next.endBefore) return true
        return !(prev.lastEnd == '.'.code && next.letters && smallLetter(next.first))
    }

    // A letter beside one sign that says nothing there (tts_engine_core.cpp:2841):
    // Bengali's ra as reph or ra-phala looks like Assamese's, and Assamese text
    // has it; Devanagari's candra e after aa is Hindi's other spelling of the
    // candra o, not Marathi's candra e.
    private fun joinedNeutral(cp: Int, prev: Int, next: Int): Boolean {
        for ((letter, virama) in SharedTables.JOINED_NEUTRAL)
            if (cp == letter && (prev == virama || next == virama)) return true
        return false
    }

    // letterLangs (tts_engine_core.cpp:2815): the bit each of `langs` has in the
    // slot's letter table (-1 when CLDR has no letters for it), and whether no
    // letter ever rules it out.
    private fun letterLangs(s: Int, langs: List<String>): List<LetterLang> {
        val info = ArrayList<LetterLang>(langs.size)
        for (code in langs) {
            val canonical = SpanNamer.canonicalLanguage(code)
            var row: LetterLang? = null
            for (x in SharedTables.LANGS) if (x.slot == s && canonical == x.code) { row = LetterLang(x.bit, x.open); break }
            info.add(row ?: LetterLang(-1, true))
        }
        return info
    }

    // Which of `langs` write every letter (and CLDR mark) of the text, as bits
    // (tts_engine_core.cpp:2874). A letter none of them writes, or a character
    // the table has nothing for, rules nothing out; an open language is never
    // ruled out; 0 when two letters rule each other out.
    //
    // `lettersOnly`: a word's own letters and marks alone, not the punctuation
    // around them. `fold`: the same letter on another keyboard counts too.
    private fun lettersAllow(
        s: Int,
        text: CharSequence,
        from: Int,
        to: Int,
        info: List<LetterLang>,
        lettersOnly: Boolean = false,
        fold: Boolean = false,
    ): ULong {
        val lCount = minOf(info.size, 64)
        var allowed = allOf(lCount)
        var open = 0UL
        for (l in 0 until lCount) if (info[l].open) open = open or (1UL shl l)
        val cps = ArrayList<Int>()
        var at = from
        while (at < to) {
            val cp = Character.codePointAt(text, at)
            cps.add(cp)
            at += Character.charCount(cp)
        }
        for (k in cps.indices) {
            val cp = cps[k]
            if (lettersOnly && !Segmenter.isLetter(cp) && !UnicodeData.inRanges(UnicodeData.mark, cp)) continue
            val prev = if (k > 0) cps[k - 1] else -1
            val next = if (k + 1 < cps.size) cps[k + 1] else -1
            var writers = if (joinedNeutral(cp, prev, next)) 0UL else SharedTables.letterLangs(s, cp)
            if (fold && s == 3 && writers != 0UL) {
                // kbCounterparts (tts_engine_core.cpp:2863): ي ى and ی, ك and ک.
                when (cp) {
                    0x64A, 0x649 -> writers = writers or SharedTables.letterLangs(s, 0x6CC)
                    0x6CC -> writers = writers or SharedTables.letterLangs(s, 0x64A) or SharedTables.letterLangs(s, 0x649)
                    0x643 -> writers = writers or SharedTables.letterLangs(s, 0x6A9)
                    0x6A9 -> writers = writers or SharedTables.letterLangs(s, 0x643)
                }
            }
            if (writers == 0UL) continue
            var claim = 0UL
            for (l in 0 until lCount) {
                if (info[l].bit >= 0 && ((writers shr info[l].bit) and 1UL) == 1UL) claim = claim or (1UL shl l)
            }
            if (claim != 0UL) allowed = allowed and (claim or open)
        }
        return allowed
    }

    // The bytes the detector is handed for a sentence: at most 1024, never half a
    // character, cleaned of anything that is not UTF-8 (tts_engine_core.cpp:2986).
    private fun detectorBytes(joined: String): ByteArray {
        val all = Wtf8.encode(joined, 0, joined.length)
        var detectBytes = all.size
        if (detectBytes > 1024) {
            detectBytes = 1024
            while (detectBytes > 0 && (all[detectBytes].toInt() and 0xC0) == 0x80) detectBytes--
        }
        return SpanNamer.clean(all, detectBytes)
    }

    // cld2Unit: CLD2's answer for one sentence, asked with the per-script hint
    // (UNKNOWN wherever two or more enabled languages write the script).
    //
    // NO ANSWER IS A FAILURE, not a default: the core always has CLD2 in process,
    // so a null here means the port asked something the core never asked, and a
    // plausible answer would hide it.
    private fun answer(joined: String, s: Int, hints: HintState, detector: Detector): Detected {
        val hint = if (hints.codes.isEmpty()) detector.unknown else ScriptHints.hintOf(hints, s)
        return detector.detect(detectorBytes(joined), hint)
            ?: throw IllegalStateException("CLD2 gave no answer for a sentence of slot $s")
    }

    // cld2Pick (tts_engine_core.cpp:3043): the first of `langs` CLD2 names for a
    // sentence -- its summary, then its top three, each covering at least one
    // percent -- that `allowed` allows, and whether that is CLD2's own first
    // answer.
    private fun pick(answer: Detected, langs: List<String>, allowed: ULong, detector: Detector): Pick {
        val lCount = langs.size
        fun indexOf(lang: Int): Int {
            if (lang == detector.unknown) return lCount
            val code = detector.code(lang)
            if (code.isEmpty()) return lCount
            val canonical = SpanNamer.canonicalLanguage(code)
            for (l in 0 until lCount) if (SpanNamer.canonicalLanguage(langs[l]) == canonical) return l
            return lCount
        }
        var l = indexOf(answer.lang)
        if (l < lCount && allows(allowed, l)) return Pick(l, true)
        for (rank in 0 until 3) {
            if (answer.percent3[rank] < 1) continue
            l = indexOf(answer.lang3[rank])
            if (l < lCount && allows(allowed, l)) return Pick(l, rank == 0 && answer.lang3[0] == answer.lang)
        }
        return Pick(lCount, false)
    }

    // lettersSwitchWords (tts_engine_core.cpp:3087): only the scripts whose
    // letters do say so -- Cyrillic, Arabic, Bengali. Not Latin (an accent is a
    // loanword), not Devanagari (the letters say too little), not Han.
    private fun lettersSwitchWords(s: Int) = s == 2 || s == 3 || s == 6

    private fun allOf(n: Int): ULong = if (n >= 64) ULong.MAX_VALUE else (1UL shl n) - 1UL

    private fun allows(allowed: ULong, l: Int): Boolean = l in 0 until 64 && ((allowed shr l) and 1UL) == 1UL

    private fun oneBit(x: ULong): Boolean = x != 0UL && (x and (x - 1UL)) == 0UL

    private fun firstBit(x: ULong): Int {
        var l = 0
        while (l < 64 && ((x shr l) and 1UL) == 0UL) l++
        return l
    }
}

// THE LANGUAGE A SCRIPT WAS LAST READ IN, per slot, for the life of the process;
// a new language list starts afresh (tts_engine_core.cpp:3071). A screen reader
// reads a page and then, label by label, its parts: a label CLD2 cannot be sure
// of ("ब्लूटूथ", written alike in Hindi and Marathi) is read in the language the
// page was.
internal object ScriptContext {
    private var state: HintState? = null
    private val lang = arrayOfNulls<String>(7)

    @Synchronized
    private fun adopt(hints: HintState) {
        if (state !== hints) {
            state = hints
            for (i in lang.indices) lang[i] = null
        }
    }

    @Synchronized
    fun language(s: Int, hints: HintState): String {
        adopt(hints)
        return if (s in 0..6) lang[s] ?: "" else ""
    }

    @Synchronized
    fun remember(s: Int, code: String, hints: HintState) {
        adopt(hints)
        if (s in 0..6) lang[s] = code
    }
}
