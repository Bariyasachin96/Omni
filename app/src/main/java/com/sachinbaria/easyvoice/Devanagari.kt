package com.sachinbaria.easyvoice

// WHAT A DEVANAGARI CHARACTER IS, BY NAME.
//
// Every character of the Devanagari blocks has an entry in DevanagariData with
// its Unicode name and its class, so a decision can be made about the character
// rather than about a range it happens to fall in. A hrasva vowel and a deergha
// vowel are different entries with different names ("I" and "II"), anusvara,
// candrabindu and visarga are three classes, and every matra is named after the
// vowel it carries.
//
// This is identification and nothing else: no character is rewritten, and what a
// voice pronounces for it is the voice's business. The owner's words, 2026-12-23:
// "पहचानेगा तो सही" -- it has to identify it correctly; the speaking is the TTS's.
//
// The data is generated from the UCD by tools/unicode/gen_devanagari.py and
// proved character by character by tools/verify/devaclass.
internal object Devanagari {

    private val CODE_POINTS = DevanagariData.CODE_POINTS

    private fun indexOf(cp: Int): Int {
        var a = 0
        var b = CODE_POINTS.size
        while (a < b) {
            val m = (a + b) ushr 1
            if (cp < CODE_POINTS[m]) b = m else if (cp > CODE_POINTS[m]) a = m + 1 else return m
        }
        return -1
    }

    fun classOf(cp: Int): DevanagariData.Class {
        val i = indexOf(cp)
        return if (i < 0) DevanagariData.Class.UNASSIGNED
        else DevanagariData.Class.entries[DevanagariData.CLASSES[i].toInt()]
    }

    // The Unicode name, which is what distinguishes two characters of one class:
    // "DEVANAGARI LETTER I" from "DEVANAGARI LETTER II".
    fun nameOf(cp: Int): String? {
        val i = indexOf(cp)
        return if (i < 0) null else DevanagariData.NAMES[i]
    }

    // Is this character Devanagari's own, rather than one it shares with other
    // scripts? The danda and double danda are Script=Common (Bengali, Gujarati,
    // Odia and more use them), and the abbreviation sign is a shared sign; the
    // unassigned code points inside the block are nobody's. Everything else --
    // letters, matras, the three signs, virama, nukta, avagraha, OM, the digits,
    // the Vedic marks -- is Devanagari's.
    fun isOwn(cp: Int): Boolean = when (classOf(cp)) {
        DevanagariData.Class.UNASSIGNED,
        DevanagariData.Class.DANDA,
        DevanagariData.Class.DOUBLE_DANDA,
        DevanagariData.Class.ABBREVIATION_SIGN,
        DevanagariData.Class.OTHER_SIGN -> false
        else -> true
    }

    fun containsOwn(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (isOwn(cp)) return true
            i += Character.charCount(cp)
        }
        return false
    }

    fun isIndependentVowel(cp: Int) = classOf(cp) == DevanagariData.Class.INDEPENDENT_VOWEL
    fun isConsonant(cp: Int) = classOf(cp) == DevanagariData.Class.CONSONANT
    fun isVowelSign(cp: Int) = classOf(cp) == DevanagariData.Class.VOWEL_SIGN
    fun isAnusvara(cp: Int) = classOf(cp) == DevanagariData.Class.ANUSVARA
    fun isCandrabindu(cp: Int) = classOf(cp) == DevanagariData.Class.CANDRABINDU
    fun isVisarga(cp: Int) = classOf(cp) == DevanagariData.Class.VISARGA
    fun isVirama(cp: Int) = classOf(cp) == DevanagariData.Class.VIRAMA
    fun isDigit(cp: Int) = classOf(cp) == DevanagariData.Class.DIGIT
}
