package com.sachinbaria.easyvoice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

// AN UNPAIRED SURROGATE IS '?' BEFORE THE CHUNKER SEES IT.
//
// processDirect took a String and encoded it with javaUtf8Bytes, which writes a
// surrogate with no partner as '?' (tts_engine_core.cpp:1558, owner 2026-10-01:
// that is what the JDK and libcore write for malformed input). The port reads
// the String directly, so this is the one step it has to do for itself. Without
// it the surrogate is not a Latin character, the chunker gives it a run and the
// non-Latin fallback as its language, and one record becomes three - measured
// against the recorded core as 1,152 differing answers
// (tools/verify/oldnewreplay/DECISIONS.md, F1).
class JavaUtf8Test {

    @Test
    fun aLoneHighSurrogateBecomesAQuestionMark() {
        assertEquals("lone high ? in the middle", JavaUtf8.text("lone high \uD800 in the middle"))
    }

    @Test
    fun aLoneLowSurrogateBecomesAQuestionMark() {
        assertEquals("? lone low at the start", JavaUtf8.text("\uDC00 lone low at the start"))
    }

    @Test
    fun aTrailingLoneHighBecomesAQuestionMark() {
        assertEquals("trailing lone high ?", JavaUtf8.text("trailing lone high \uD83D"))
    }

    @Test
    fun aRealPairIsKept() {
        // A pair is one character and must survive: the emoji is the case that
        // must not be caught by a surrogate test that only looks at one unit.
        assertEquals("grin \uD83D\uDE00 here", JavaUtf8.text("grin \uD83D\uDE00 here"))
    }

    @Test
    fun aLowSurrogateAfterAHighOneIsOneCharacterNotTwoFixes() {
        // The pair must be consumed together: a high followed by a low is not two
        // malformed units, and reading them one at a time would give "??".
        assertEquals("\uD83D\uDE00", JavaUtf8.text("\uD83D\uDE00"))
    }

    @Test
    fun nothingElseIsTouched() {
        // U+0000 is a byte the core's encoder writes as itself, and the rest of
        // the text is copied: offsets and lengths are what the record carries.
        val text = "a\u0000b नमस्ते 123 \uD83C\uDFFB"
        assertEquals(text, JavaUtf8.text(text))
    }

    @Test
    fun aTextWithNoSurrogateIsNotCopiedAtAll() {
        val text = "Hello नमस्ते"
        assertSame(text, JavaUtf8.text(text))
    }
}
