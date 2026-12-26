package com.sachinbaria.easyvoice

import org.junit.Assert.assertEquals
import org.junit.Test

// THE ONE WAY THE NO-SPACE DEPARTURE CAN REACH A PHONE, GATED (2026-12-26).
//
// SegmenterRules.keywordMatchesAnywhere asks only UnicodeData.noSpaceScript, while the core asked that
// table OR six hard-coded blocks (Thai, Myanmar, Khmer, CJK, Hangul, CJK compatibility - AutoTTS d0.p's
// own list). 1,334 code points inside those blocks are not in the derived table. That is a real
// difference and it is deliberate: the derived table is the newer source and it also covers 97,049 code
// points the blocks never did.
//
// It can only change an answer if a KEYWORD starts with one of those 1,334 code points, and today none
// does: of the app's keywords, 58 start in a no-space script and every one of them is inside the derived
// table. This test is that fact, made a gate. The day someone adds a keyword starting with CJK
// punctuation or a Thai, Myanmar or Khmer digit, it goes red and names the keyword - instead of the
// difference quietly becoming reachable.
class NoSpaceKeywordReachTest {
    // The six blocks the core carried beside the table, spelled out here so this test does not need the
    // C++ that is being deleted. They are AutoTTS's own (tts_engine_core.cpp:655-668).
    private val coreBlocks = listOf(
        0x0E00 to 0x0EFF, 0x1000 to 0x109F, 0x1780 to 0x17FF,
        0x2E80 to 0x9FFF, 0xAC00 to 0xD7AF, 0xF900 to 0xFAFF)

    private fun inCoreBlocks(cp: Int) = coreBlocks.any { cp >= it.first && cp <= it.second }

    private fun inDerivedTable(cp: Int) = UnicodeData.inRanges(UnicodeData.noSpaceScript, cp)

    private fun keywords(): List<String> =
        SmartNumberKeywords.ROWS.drop(1).flatMap { row -> row.drop(1) }.filter { it.isNotEmpty() }.distinct()

    @Test fun everyKeywordThatTheCoresBlocksWouldHaveCaughtIsInTheDerivedTable() {
        val unreachable = keywords().filter { k ->
            val cp = k.codePointAt(0)
            inCoreBlocks(cp) && !inDerivedTable(cp)
        }
        assertEquals(
            "these keywords start with a code point only the core's six blocks covered, so they would " +
                "have matched anywhere in the core and need a word boundary now: " + unreachable,
            emptyList<String>(), unreachable)
    }

    @Test fun theNoSpaceKeywordsTheAppHasAreCounted() {
        val noSpace = keywords().filter { inDerivedTable(it.codePointAt(0)) }
        assertEquals("keywords starting in a no-space script", 58, noSpace.size)
    }
}
