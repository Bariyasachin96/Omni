package com.sachinbaria.easyvoice

import org.junit.Assert.assertEquals
import org.junit.Test

// A SILENTLY DROPPED ROW IS THE BUG THIS PINS (2026-12-26). tools/unicode/emit_kotlin.py's row
// pattern had no minus sign in it, so every kUniLowerDelta row with a NEGATIVE delta matched nothing
// and was dropped without a word when UnicodeData.kt was generated: 68 of the header's 697 rows,
// 186 code points, and 180 of them lowercased differently in the Kotlin than in the native core.
// The parser is fixed and the table regenerated; these assertions are the few code points that make
// the loss visible if it ever comes back, because a table that is 186 entries short still compiles,
// still looks complete, and still answers - just wrongly.
class UnicodeDataTest {

    /** The core's answer: cp + the delta the header carries for it. */
    private fun lower(cp: Int): Int = cp + UnicodeData.valueOf(UnicodeData.lowerDelta, cp, 0)

    @Test
    fun lowerDeltaCarriesEveryRowOfTheHeader() {
        // 697 ranges in unicode_tables.h, three ints each. 629 was the count while the negative
        // deltas were being dropped.
        assertEquals(697 * 3, UnicodeData.lowerDelta.size)
    }

    @Test
    fun latinCapitalIWithDotAbove() {
        // U+0130 -> U+0069, the row that was dropped: {0x130, 0x130, -199}
        assertEquals(0x69, lower(0x130))
    }

    @Test
    fun georgianMtavruli() {
        // U+1C90..U+1CBA, one dropped row of 43 code points: {0x1C90, 0x1CBA, -3008}
        assertEquals(0x10D0, lower(0x1C90))
        assertEquals(0x10FA, lower(0x1CBA))
    }

    @Test
    fun capitalSharpSAndOhmSign() {
        // {0x1E9E, 0x1E9E, -7615} and {0x2126, 0x2126, -7517}
        assertEquals(0xDF, lower(0x1E9E))
        assertEquals(0x3C9, lower(0x2126))
    }

    @Test
    fun greekCapitalsWithPsili() {
        // U+1F08..U+1F0F, the first of the Greek blocks: {0x1F08, 0x1F0F, -8}
        assertEquals(0x1F00, lower(0x1F08))
        assertEquals(0x1F07, lower(0x1F0F))
    }

    @Test
    fun aCodePointWithNoRowIsUnchanged() {
        // The delta is 0 where the table has nothing, which is how the segmenter reads it. A CJK
        // ideograph is such a point; 'A' is NOT, it is in the first row ({0x41, 0x5A, 32}) and
        // lowercases to 'a' - the first version of this test asserted otherwise and the table
        // corrected it.
        assertEquals(0x4E00, lower(0x4E00))
        assertEquals(0x61, lower(0x41))
    }
}
