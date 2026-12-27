package com.sachinbaria.easyvoice

import java.text.Normalizer

// ==========================================================================
//  HEBREW TO IPA (2026-12-23). A port of Piper's own Hebrew rules,
//  piper_tts/hebrew/hebrew_ipa.py (MIT, Elazar Gershuni's Nakdimon project),
//  because the Hebrew voice was trained on their output and on nothing else:
//  eSpeak's Hebrew voice reads words wrong ("בוקר" came out vvkr) and is not the
//  frontend this voice knows.
//
//  WHAT IT DOES, in order: strip cantillation, split a word into letters and
//  their points, collapse the three geresh digraphs (ג׳ ז׳ צ׳), map consonants
//  with the dagesh alternations, map the vowel points, resolve sheva (na -> e,
//  nach -> silent, closing the previous syllable), place the stress (ultimate,
//  except the two-syllable segholate), and drop the affricate tie bar so that
//  t͡s and t͡ʃ are two symbols the voice's id map already has.
//
//  THIS FILE IS A PORT, NOT AN IMPROVEMENT. Where the Python has a quirk the
//  Kotlin has the same quirk, because the voice was trained on the quirk; the
//  harness compares both on the same sentences, and any difference is a bug
//  here, not a fix there.
// ==========================================================================
object HebrewRules {
    private const val TAAMIM = "[\u0591-\u05AF]"
    private const val DAGESH = '\u05BC'
    private const val SHIN_DOT = '\u05C1'
    private const val SIN_DOT = '\u05C2'
    private const val GERESH = '\u05F3'

    private const val SHEVA = '\u05B0'
    private const val HATAF_SEGOL = '\u05B1'
    private const val HATAF_PATAH = '\u05B2'
    private const val HATAF_QAMATS = '\u05B3'
    private const val HIRIQ = '\u05B4'
    private const val TSERE = '\u05B5'
    private const val SEGOL = '\u05B6'
    private const val PATAH = '\u05B7'
    private const val QAMATS = '\u05B8'
    private const val HOLAM = '\u05B9'
    private const val QUBUTZ = '\u05BB'
    private const val QAMATS_QATAN = '\u05C7'

    private val VOWEL_MARKS = setOf(
        SHEVA, HATAF_SEGOL, HATAF_PATAH, HATAF_QAMATS, HIRIQ, TSERE, SEGOL,
        PATAH, QAMATS, HOLAM, QUBUTZ, QAMATS_QATAN,
    )

    // THE PATTERNS ARE BUILT ONCE (2026-12-27). Four Regex constructions ran per word and per sentence, three of
    // them the same pattern compiled again for every call; a Regex is immutable, so one instance serves every
    // thread that synthesises.
    private val TAAMIM_RE = Regex(TAAMIM)
    private val GLOTTAL_BEFORE_CONSONANT = Regex("ʔ(?=[^aeiouəˈ]|$)")
    private val SPACES = Regex("\\s+")

    private const val ALEF = 'א'
    private const val BET = 'ב'
    private const val GIMEL = 'ג'
    private const val DALET = 'ד'
    private const val HE = 'ה'
    private const val VAV = 'ו'
    private const val ZAYIN = 'ז'
    private const val HET = 'ח'
    private const val TET = 'ט'
    private const val YOD = 'י'
    private const val KAF = 'כ'
    private const val KAF_FINAL = 'ך'
    private const val LAMED = 'ל'
    private const val MEM = 'מ'
    private const val MEM_FINAL = 'ם'
    private const val NUN = 'נ'
    private const val NUN_FINAL = 'ן'
    private const val SAMEKH = 'ס'
    private const val AYIN = 'ע'
    private const val PE = 'פ'
    private const val PE_FINAL = 'ף'
    private const val TSADI = 'צ'
    private const val TSADI_FINAL = 'ץ'
    private const val QOF = 'ק'
    private const val RESH = 'ר'
    private const val SHIN = 'ש'
    private const val TAV = 'ת'

    private val FINAL_FORM_BASE = mapOf(
        KAF_FINAL to KAF, MEM_FINAL to MEM, NUN_FINAL to NUN, PE_FINAL to PE, TSADI_FINAL to TSADI,
    )

    private val GERESH_DIGRAPHS = mapOf(
        "" + GIMEL + GERESH to "dʒ", "" + ZAYIN + GERESH to "ʒ", "" + TSADI + GERESH to "tʃ",
    )

    private class Glyph(val base: Char, val marks: MutableList<Char>) {
        fun has(mark: Char) = marks.contains(mark)
        fun any(set: Set<Char>) = marks.any { it in set }
    }

    private class Segment(
        val onset: MutableList<String>,
        var nucleus: String,
        val coda: MutableList<String>,
        var dagesh: Boolean = false,
    )

    private fun nfc(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFC)

    // ----- the word, as letters with their points -------------------------

    private fun iterGlyphs(word: String): List<Glyph> {
        val cleaned = nfc(word).replace(TAAMIM_RE, "")
        val glyphs = ArrayList<Glyph>(cleaned.length)
        for (ch in cleaned) {
            val type = Character.getType(ch)
            if (type == Character.NON_SPACING_MARK.toInt() || type == Character.COMBINING_SPACING_MARK.toInt()) {
                if (glyphs.isNotEmpty()) glyphs.last().marks.add(ch)
            } else {
                glyphs.add(Glyph(ch, ArrayList()))
            }
        }
        return glyphs
    }

    private fun applyGereshDigraphs(glyphs: List<Glyph>): List<Glyph> {
        val out = ArrayList<Glyph>(glyphs.size)
        var i = 0
        while (i < glyphs.size) {
            val g = glyphs[i]
            if (i + 1 < glyphs.size && glyphs[i + 1].base == GERESH) {
                val pair = "" + g.base + glyphs[i + 1].base
                val ipa = GERESH_DIGRAPHS[pair]
                if (ipa != null) {
                    out.add(placeholder(ipa))
                    i += 2
                    continue
                }
            }
            out.add(g)
            i++
        }
        return out
    }

    // A glyph standing for a whole IPA string, written as <IPA:...> in the base.
    private fun placeholder(ipa: String): Glyph {
        val g = Glyph('<', ArrayList())
        // base holds only the first char in the Python; keep the token in a one-char
        // marker and look it up by identity through the map below.
        PLACEHOLDERS[g] = ipa
        return g
    }

    private val PLACEHOLDERS = java.util.IdentityHashMap<Glyph, String>()

    private fun isPlaceholder(g: Glyph): String? = PLACEHOLDERS[g]

    // ----- consonants ------------------------------------------------------

    private fun mapConsonant(base: Char, marks: List<Char>, isFinal: Boolean): String {
        val b = FINAL_FORM_BASE[base] ?: base
        if (b == ALEF || b == AYIN) return "<GLT>"
        if (b == HE) {
            if (isFinal && DAGESH !in marks) return ""
            return "h"
        }
        if (b == YOD) return "j"
        if (b == VAV) return "v"
        if (b == SHIN) {
            if (SHIN_DOT in marks) return "ʃ"
            if (SIN_DOT in marks) return "s"
            return "ʃ"
        }
        if (b == BET) return if (DAGESH in marks) "b" else "v"
        if (b == KAF) return if (DAGESH in marks) "k" else "χ"
        if (b == PE) return if (DAGESH in marks) "p" else "f"
        return when (b) {
            GIMEL -> "g"
            DALET -> "d"
            HET -> "χ"
            TET -> "t"
            LAMED -> "l"
            MEM -> "m"
            NUN -> "n"
            SAMEKH -> "s"
            TSADI -> "t͡s"
            QOF -> "k"
            RESH -> "ʁ"
            TAV -> "t"
            ZAYIN -> "z"
            else -> ""
        }
    }

    private fun isVowelMark(m: Char) = m in VOWEL_MARKS
    private fun hasVowelMarks(marks: List<Char>) = marks.any { isVowelMark(it) }

    private fun isHiriqYod(curr: Glyph, next: Glyph?): Boolean =
        curr.has(HIRIQ) && next != null && next.base == YOD && !hasVowelMarks(next.marks)

    private fun isHolamMale(g: Glyph): Boolean = g.base == VAV && g.has(HOLAM) && !g.has(DAGESH)

    private fun isShuruk(curr: Glyph): Boolean =
        curr.base == VAV && curr.has(DAGESH) && curr.marks.none {
            it == HOLAM || it == HIRIQ || it == TSERE || it == SEGOL || it == PATAH ||
                it == QAMATS || it == QUBUTZ || it == QAMATS_QATAN || it == SHEVA ||
                it == HATAF_SEGOL || it == HATAF_PATAH || it == HATAF_QAMATS
        }

    // (ipa, isVocalic)
    private fun basicVowel(g: Glyph): Pair<String, Boolean> = when {
        g.has(QAMATS_QATAN) -> "o" to true
        g.has(QUBUTZ) -> "u" to true
        g.has(HIRIQ) -> "i" to true
        g.has(TSERE) -> "e" to true
        g.has(SEGOL) -> "e" to true
        g.has(PATAH) -> "a" to true
        g.has(QAMATS) -> "a" to true
        g.has(HATAF_PATAH) -> "a" to true
        g.has(HATAF_SEGOL) -> "e" to true
        g.has(HATAF_QAMATS) -> "o" to true
        g.has(SHEVA) -> "ə" to false
        else -> "" to false
    }

    // ----- a word into segments -------------------------------------------

    private fun wordToSegments(word: String): MutableList<Segment> {
        val glyphs = applyGereshDigraphs(iterGlyphs(word))
        val segs = ArrayList<Segment>()
        var onset = ArrayList<String>()
        var i = 0
        while (i < glyphs.size) {
            val g = glyphs[i]
            val next = if (i + 1 < glyphs.size) glyphs[i + 1] else null
            val isFinal = i == glyphs.size - 1
            val ph = isPlaceholder(g)

            if (ph != null) {
                onset.add(ph)
                i++
                continue
            }
            if (isShuruk(g)) {
                segs.add(Segment(onset, "u", ArrayList()))
                onset = ArrayList()
                i++
                continue
            }
            if (isHiriqYod(g, next)) {
                val cons = mapConsonant(g.base, g.marks, false)
                if (cons.isNotEmpty() && cons != "<GLT>") onset.add(cons)
                segs.add(Segment(onset, "i", ArrayList()))
                onset = ArrayList()
                i += 2
                continue
            }
            if (isHolamMale(g)) {
                segs.add(Segment(onset, "o", ArrayList()))
                onset = ArrayList()
                i++
                continue
            }

            val cons = mapConsonant(g.base, g.marks, isFinal)
            val (v, isVoc) = basicVowel(g)
            if (isVoc) {
                if (cons.isNotEmpty() && cons != "<GLT>") onset.add(cons)
                segs.add(Segment(onset, v, ArrayList()))
                onset = ArrayList()
            } else if (g.has(SHEVA)) {
                if (cons.isNotEmpty() && cons != "<GLT>") onset.add(cons)
                segs.add(Segment(onset, "ə", ArrayList(), g.has(DAGESH)))
                onset = ArrayList()
            } else {
                when {
                    cons == "<GLT>" -> onset.add("ʔ")
                    cons.isNotEmpty() -> onset.add(cons)
                }
            }
            i++
        }
        if (onset.isNotEmpty() && segs.isNotEmpty()) {
            segs.last().coda.addAll(onset)
        }
        return segs
    }

    private fun resolveSheva(segs: MutableList<Segment>): MutableList<Segment> {
        var prevSilenced = false
        for ((i, s) in segs.withIndex()) {
            if (s.nucleus != "ə") {
                prevSilenced = false
                continue
            }
            val dageshChazak = s.dagesh && i > 0
            val na = i == 0 || dageshChazak || prevSilenced
            if (na) {
                s.nucleus = "e"
                prevSilenced = false
            } else {
                if (i - 1 >= 0) segs[i - 1].coda.addAll(s.onset)
                s.onset.clear()
                s.nucleus = ""
                prevSilenced = true
            }
        }
        val merged = ArrayList<Segment>(segs.size)
        for (s in segs) {
            if (s.nucleus.isEmpty()) {
                if (merged.isNotEmpty()) merged.last().coda.addAll(s.onset) else merged.add(s)
                continue
            }
            merged.add(s)
        }
        return merged
    }

    private fun syllabify(segs: List<Segment>): String {
        var stressIndex = segs.size - 1
        if (segs.size == 2 && segs.last().coda.isNotEmpty()) stressIndex = 0
        val out = StringBuilder()
        for ((idx, s) in segs.withIndex()) {
            val before = s.onset.joinToString("")
            val after = s.coda.joinToString("")
            if (idx == stressIndex) out.append(before).append('ˈ').append(s.nucleus).append(after)
            else out.append(before).append(s.nucleus).append(after)
        }
        return out.toString()
    }

    // One fully pointed word to IPA.
    fun wordToIpa(word: String): String {
        val segs = resolveSheva(wordToSegments(word))
        var ipa = syllabify(segs)
        // The placeholder glottals the Python drops before consonants and at the end.
        ipa = GLOTTAL_BEFORE_CONSONANT.replace(ipa, "")
        // The affricate tie bar: t͡s and t͡ʃ are two symbols in the voice's id map.
        ipa = ipa.replace("͡", "")
        return ipa
    }

    // A sentence: words separated by spaces, each converted, joined by one space.
    fun toIpa(text: String): String {
        val cleaned = nfc(text).replace(TAAMIM_RE, "")
        return cleaned.split(SPACES).filter { it.isNotEmpty() }.joinToString(" ") { wordToIpa(it) }
    }
}
