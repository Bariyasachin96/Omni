package com.sachinbaria.easyvoice

import android.content.Context
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

// THE LOG THE OWNER SENDS BACK, LINE BY LINE.
//
// EasyVoiceLogger is the only diagnostic the owner has: "Share" sends this file,
// and the bug reports in CLAUDE.md were read out of it. Three things about it are
// behaviour rather than implementation, and a change to any of them makes an old
// report unreadable or a new one empty:
//   1. one line per call, "<yyyy-MM-dd HH:mm:ss.SSS> [D|E] <tag>: <message>";
//   2. nothing at all while logging is off -- the app ships with it off, and the
//      speaking path calls debug() about 150 times per utterance;
//   3. clear() empties the current file AND removes the rotated parts and the
//      joined copy Share makes; "Clear logs" that left them behind was a real bug
//      (2026-11-21).
//
// Android's own classes on the JVM: a real Context (filesDir), android.util.Log
// and android.icu.text.SimpleDateFormat. That is what Robolectric is for, and why
// this test can exist at all -- the same checks were written by hand and deleted
// after each session while it was not a dependency.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EasyVoiceLoggerTest {

    private lateinit var ctx: Context

    @Before
    fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        EasyVoiceLogger.setLoggingEnabled(false)
        EasyVoiceLogger.init(ctx)
        EasyVoiceLogger.clear()
    }

    @After
    fun tearDown() {
        EasyVoiceLogger.setLoggingEnabled(false)
        EasyVoiceLogger.clear()
    }

    private fun logFile(): File = File(File(ctx.filesDir, "logs"), "easy_voice.log")

    // One call, one line, in the format the owner's reports are read in. The
    // writer is closed (logging off) before the file is read: it is held open on
    // purpose, and every line is flushed as it is written, which is the other half
    // of what this pins.
    @Test
    fun oneLinePerCallInTheFormatTheReportsAreReadIn() {
        EasyVoiceLogger.setLoggingEnabled(true)
        EasyVoiceLogger.debug("EasyVoice") { "first line" }
        EasyVoiceLogger.error("EasyVoice", "second line")
        EasyVoiceLogger.setLoggingEnabled(false)
        val lines = logFile().readLines()
        assertEquals(2, lines.size)
        assertTrue(
            lines[0],
            Regex("""^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3} \[D] EasyVoice: first line$""").matches(lines[0])
        )
        assertTrue(
            lines[1],
            Regex("""^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3} \[E] EasyVoice: second line$""").matches(lines[1])
        )
    }

    // The message lambda must not even be evaluated while logging is off: about
    // 150 call sites on the speaking path build strings, and this is the switch
    // that keeps them free.
    @Test
    fun nothingIsWrittenOrBuiltWhileLoggingIsOff() {
        var built = 0
        EasyVoiceLogger.debug("EasyVoice") {
            built++
            "must not appear"
        }
        EasyVoiceLogger.error("EasyVoice", "must not appear either")
        assertEquals(0, built)
        assertFalse(logFile().exists() && logFile().length() > 0L)
    }

    // "Clear logs" means all of it: the current file, the rotated parts and the
    // joined copy that Share sends.
    @Test
    fun clearEmptiesTheFileAndTheRotatedParts() {
        EasyVoiceLogger.setLoggingEnabled(true)
        EasyVoiceLogger.error("EasyVoice", "before clear")
        EasyVoiceLogger.setLoggingEnabled(false)
        val dir = requireNotNull(logFile().parentFile) { "the log directory must exist after a line was written" }
        val rotated = File(dir, "easy_voice.log.1")
        val joined = File(dir, "easy_voice_share.log")
        rotated.writeText("an older rotation\n")
        joined.writeText("the copy Share made\n")
        assertTrue(logFile().length() > 0L)
        EasyVoiceLogger.clear()
        assertEquals(0L, logFile().length())
        assertFalse(rotated.exists())
        assertFalse(joined.exists())
    }

    // With nothing logged there is nothing to share, and Share must say so rather
    // than hand the owner an empty file.
    @Test
    fun nothingToShareWhenNothingWasLogged() {
        assertNull(EasyVoiceLogger.shareFileOrNull())
    }
}
