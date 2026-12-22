package com.sachinbaria.easyvoice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// THE APP'S OWN COPY OF THE UNICODE TABLES, CHECKED WHERE IT MATTERS.
//
// UnicodeTables exists so that a phone with an old or a stripped Unicode
// database answers the same as a new one: the segmenter asks it whether a
// character is Latin/Common/Inherited (which decides whether a run of text is
// "one language"), and the voice list asks it which script a code point belongs
// to (which decides which language's voices a script's span reaches).
//
// The tables are generated (tools/unicode/gen_tables.py, checked by check-all),
// so what is worth testing is the LOOKUP: the binary search over the ranges, its
// behaviour at a range's own bounds, and the script ids the app depends on.
class UnicodeTablesTest {

    @Test
    fun theTablesAreTheUnicodeVersionTheGeneratorPinned() {
        assertEquals("18.0.0", UnicodeTables.VERSION)
    }

    @Test
    fun latinCommonAndInheritedAreRecognised() {
        assertTrue("A", UnicodeTables.isLatinCommonInherited('A'.code))
        assertTrue("z", UnicodeTables.isLatinCommonInherited('z'.code))
        assertTrue("accented Latin", UnicodeTables.isLatinCommonInherited(0x00E9))     // é
        assertTrue("a digit", UnicodeTables.isLatinCommonInherited('7'.code))
        assertTrue("a combining mark", UnicodeTables.isLatinCommonInherited(0x0301))    // combining acute
        assertTrue("an emoji joiner", UnicodeTables.isLatinCommonInherited(0x200D))
    }

    @Test
    fun aScriptOfItsOwnIsNotLatinCommonOrInherited() {
        assertFalse("Devanagari", UnicodeTables.isLatinCommonInherited(0x0905))         // अ
        assertFalse("Han", UnicodeTables.isLatinCommonInherited(0x4E00))                // 一
        assertFalse("Arabic", UnicodeTables.isLatinCommonInherited(0x0627))             // ا
        assertFalse("Hebrew", UnicodeTables.isLatinCommonInherited(0x05D0))             // א
        assertFalse("Tamil", UnicodeTables.isLatinCommonInherited(0x0B85))
        assertFalse("Hangul", UnicodeTables.isLatinCommonInherited(0xAC00))
    }

    @Test
    fun theBoundsOfARangeAreInsideIt() {
        // 0x41..0x5A is Latin A-Z; 0x40 and 0x5B are Common, just outside it.
        assertTrue(UnicodeTables.isLatinCommonInherited(0x41))
        assertTrue(UnicodeTables.isLatinCommonInherited(0x5A))
        assertFalse("the char below A is not Latin A", UnicodeTables.scriptOf(0x40) != -1)
        assertTrue("the char below A is Common", UnicodeTables.isLatinCommonInherited(0x40))
        assertTrue("the char above Z is Common", UnicodeTables.isLatinCommonInherited(0x5B))
    }

    @Test
    fun theScriptsTheVoiceListDependsOnAreFound() {
        val latin = UnicodeTables.scriptOf('A'.code)
        val devanagari = UnicodeTables.scriptOf(0x0905)
        val han = UnicodeTables.scriptOf(0x4E00)
        val arabic = UnicodeTables.scriptOf(0x0627)
        val hebrew = UnicodeTables.scriptOf(0x05D0)
        val tamil = UnicodeTables.scriptOf(0x0B85)
        val hangul = UnicodeTables.scriptOf(0xAC00)
        val thai = UnicodeTables.scriptOf(0x0E01)
        for ((name, id) in listOf(
            "Latin" to latin, "Devanagari" to devanagari, "Han" to han, "Arabic" to arabic,
            "Hebrew" to hebrew, "Tamil" to tamil, "Hangul" to hangul, "Thai" to thai,
        )) {
            assertTrue("$name has a script id", id >= 0)
        }
        // Latin, Devanagari, Arabic, Hebrew and Tamil are five scripts; Han,
        // Hangul and the two kana are one (asserted below).
        assertTrue("Latin is not Devanagari", latin != devanagari)
        assertTrue("Devanagari is not Han", devanagari != han)
        assertTrue("Arabic is not Hebrew", arabic != hebrew)
        assertTrue("Tamil is not Thai", tamil != thai)
    }

    @Test
    fun commonAndUnassignedCodePointsHaveNoScript() {
        assertEquals("a space is Common", -1, UnicodeTables.scriptOf(0x20))
        assertEquals("a digit is Common", -1, UnicodeTables.scriptOf('0'.code))
        assertEquals("an unassigned code point", -1, UnicodeTables.scriptOf(0x0378))
        assertEquals("beyond the last range", -1, UnicodeTables.scriptOf(0x110000))
    }

    @Test
    fun hanKanaHangulAndBopomofoShareOneId() {
        // The comment on SCRIPT_RANGES says they are one script on purpose: the
        // app treats a run of CJK as one language, not three.
        val han = UnicodeTables.scriptOf(0x4E00)
        assertEquals("hiragana", han, UnicodeTables.scriptOf(0x3041))
        assertEquals("katakana", han, UnicodeTables.scriptOf(0x30A1))
        assertEquals("hangul syllables", han, UnicodeTables.scriptOf(0xAC00))
        assertEquals("bopomofo", han, UnicodeTables.scriptOf(0x3105))
    }

    @Test
    fun everyScriptLanguageIsACodeAndNoneRepeats() {
        val languages = UnicodeTables.SCRIPT_LANGUAGES
        assertTrue("there are languages for the scripts", languages.size > 40)
        for (code in languages) {
            assertTrue("'$code' is a 2- or 3-letter code", code.length == 2 || code.length == 3)
            assertTrue("'$code' is lowercase", code == code.lowercase())
        }
        assertEquals("no code is listed twice", languages.size, languages.toSet().size)
        for (expected in listOf("hi", "ar", "zh", "ja", "ko", "ta", "bn", "gu", "pa", "te", "kn", "ml", "th", "he", "el", "ru"))
            assertTrue("$expected is there", expected in languages)
    }
}
