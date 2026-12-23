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

    fun firstValidCodePoint(units: CharSequence, start: Int, end: Int): Int {
        var i = start
        while (i < end) {
            val cp = Character.codePointAt(units, i)
            if (!Segmenter.isJavaWhitespace(cp) && !Segmenter.isDecimalDigit(cp) && !isLatinPunctuation(cp)) {
                return cp
            }
            i += Character.charCount(cp)
        }
        return -1
    }

    // ASCII punctuation with the backslash: AutoTTS's own set, which includes
    // backslash here although the segmenter's cpIsAsciiPunct excludes it.
    private fun isLatinPunctuation(cp: Int): Boolean =
        (cp in 33..47) || (cp in 58..64) || (cp in 91..96) || (cp in 123..126)
}
