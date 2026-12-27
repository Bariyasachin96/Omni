package com.sachinbaria.easyvoice

// THE FIRST CHARACTER OF A WINDOW THAT CAN CARRY A SCRIPT.
//
// When the detector has nothing to say about a window, the language is inferred
// from the first character that can carry a script - and only from a character
// that can. Whitespace, every decimal digit in every script, and Latin
// punctuation are skipped: none of them names a script, so none of them may be
// the evidence. A window of nothing but those has no answer, which is -1.
//
// This is the first piece of the span walk, and it is why the digit family in the
// family table is unreachable from the text path: a digit is skipped here before
// the family is ever asked.
internal object Detection {

    // THE TESTS ARE APPLIED TO THE UTF-16 UNIT, NOT TO THE CODE POINT (2026-12-25).
    // The core walks jchars: it tests each unit and only combines a surrogate pair
    // AFTER the three tests have passed on the high half (tts_engine_core.cpp:1757).
    // A surrogate is not whitespace, not a digit and not Latin punctuation, so an
    // ASTRAL character is never skipped, whatever it is -- U+1D7CF, a mathematical
    // bold digit, is returned by the core and was being skipped here. The corpus
    // found it: two cases whose window starts in that block answered UNKNOWN in the
    // core and "en" in the port. docs/FAMILY_DECISIONS.md #6 recommended decoding
    // first and is REVERSED there for this reason: read it before changing this.
    fun firstValidCodePoint(units: CharSequence, start: Int, end: Int): Int {
        var i = start
        while (i < end) {
            val unit = units[i].code
            if (!Segmenter.isJavaWhitespace(unit) && !Segmenter.isDecimalDigit(unit) && !isLatinPunctuation(unit)) {
                if (unit in 0xD800..0xDBFF && i + 1 < end) {
                    val low = units[i + 1].code
                    if (low in 0xDC00..0xDFFF) return 0x10000 + ((unit - 0xD800) shl 10) + (low - 0xDC00)
                }
                return unit
            }
            i++
        }
        return -1
    }

    // ASCII punctuation with the backslash: AutoTTS's own set, which includes
    // backslash here although the segmenter's cpIsAsciiPunct excludes it.
    private fun isLatinPunctuation(cp: Int): Boolean =
        (cp in 33..47) || (cp in 58..64) || (cp in 91..96) || (cp in 123..126)
}
