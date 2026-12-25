package com.sachinbaria.easyvoice

import android.content.Context
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

// THE LOG THE OWNER SENDS BACK, CHECKED AS BEHAVIOUR.
//
// EasyVoiceLogger is the only diagnostic the owner has: "Share" sends this file,
// and the bug reports in CLAUDE.md were read out of it. Four things about it are
// behaviour rather than implementation, and a change to any of them makes an old
// report unreadable or a new one empty:
//   1. one line per call, "<yyyy-MM-dd HH:mm:ss.SSS> [D|E] <tag>: <message>";
//   2. nothing built and nothing written while logging is off -- the app ships
//      with it off and the speaking path calls debug() about 150 times per
//      utterance, so the message lambda must not even run;
//   3. clear() empties the current file AND removes the rotated parts and the
//      joined copy Share makes; "Clear logs" that left them behind was a real bug
//      (2026-11-21);
//   4. with nothing logged there is nothing to share, so Share must say so rather
//      than hand the owner an empty file.
//
// ONE TEST METHOD, ON PURPOSE. EasyVoiceLogger caches its file on the first
// init() and never re-reads it (it is a process-wide object, which is the point),
// while Robolectric builds a fresh temp data directory when it sets up the
// application state for each test method. With four methods the second one asked
// for a path the logger had stopped writing to -- run 1141 failed exactly there,
// with FileNotFoundException on the read, while the other three checks passed in
// the same run. So the four checks are sequential steps here, and the file is
// asked for through the logger's own shareFileOrNull() instead of being built
// from a path this test assumes.
//
// Android's own classes on the JVM -- a real Context (filesDir), android.util.Log
// and android.icu.text.SimpleDateFormat. That is what Robolectric is for, and why
// this test can exist at all: the same checks were written by hand and deleted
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

    @Test
    fun theLogTheOwnerSendsBackBehaves() {
        // 1. Logging off: nothing is written, and the message lambda is not even
        //    evaluated (about 150 call sites on the speaking path depend on it).
        var built = 0
        EasyVoiceLogger.debug("EasyVoice") {
            built++
            "must not appear"
        }
        EasyVoiceLogger.error("EasyVoice", "must not appear either")
        assertEquals("the message lambda must not run while logging is off", 0, built)
        assertNull("nothing to share when nothing was logged", EasyVoiceLogger.shareFileOrNull())

        // 2. One line per call, in the format every report here is read in.
        EasyVoiceLogger.setLoggingEnabled(true)
        EasyVoiceLogger.debug("EasyVoice") { "first line" }
        EasyVoiceLogger.error("EasyVoice", "second line")
        EasyVoiceLogger.setLoggingEnabled(false)
        val file = EasyVoiceLogger.shareFileOrNull()
        assertNotNull("a line was written, so there must be something to share", file)
        val lines = requireNotNull(file).readLines()
        // THE FILE EXPLAINS ITSELF FIRST (2026-12-25): two header lines, then the
        // owner's own lines. The header is written when the file is created and again
        // after every rotation, so no part of a log can be read without knowing what
        // it is - he reads this file himself before he sends it.
        assertEquals("the header and the two lines", 4, lines.size)
        assertTrue("the first line is the log's own header: " + lines[0], lines[0].startsWith("# easy voice log, pid="))
        assertTrue("the second line says what the order is: " + lines[1], lines[1].startsWith("# Oldest first."))
        assertTrue(
            "the debug line must carry the timestamp, the level, the tag and the message: " + lines[2],
            Regex("""^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3} \[D] EasyVoice: first line$""").matches(lines[2])
        )
        assertTrue(
            "the error line must carry the timestamp, the level, the tag and the message: " + lines[3],
            Regex("""^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3} \[E] EasyVoice: second line$""").matches(lines[3])
        )
        // COPY (2026-12-25): the same words on the clipboard, header and all, so what he
        // pastes into a message is the file he would have sent.
        val copied = requireNotNull(EasyVoiceLogger.textForCopy())
        assertTrue("Copy carries the header", copied.startsWith("# easy voice log, pid="))
        assertTrue("Copy carries the last line written", copied.contains("second line"))

        // 3. "Clear logs" means all of it: the current file, the rotated parts and
        //    the joined copy that Share sends.
        val dir = requireNotNull(requireNotNull(file).parentFile)
        val rotated = File(dir, "easy_voice.log.1")
        val joined = File(dir, "easy_voice_share.log")
        rotated.writeText("an older rotation\n")
        joined.writeText("the copy Share made\n")
        EasyVoiceLogger.clear()
        assertEquals("clear() must empty the current log", 0L, requireNotNull(file).length())
        assertFalse("clear() must remove the rotated parts", rotated.exists())
        assertFalse("clear() must remove the copy Share made", joined.exists())
    }
}
