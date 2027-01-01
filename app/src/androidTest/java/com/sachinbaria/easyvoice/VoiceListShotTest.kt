package com.sachinbaria.easyvoice

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.Locale
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

// THE VOICE LIST, AS HE WALKS IT, WITH PHONON IN IT (2027-01-01). The owner installed 1449 and found no Phonon in the
// dropdown he uses - the list was right and the work had gone into a second list under it. This renders that same
// VoiceScreen for English and photographs the open list, so the thing he was promised is a picture before it is a claim:
// the engine rows, the countries, then Phonon's voices, each option the sentence the row announces.
//
// A COMPOSE TEST AND NOT A TAP-THROUGH OF THE WHOLE APP: what is being proved is the list's contents, and the screen is
// the real composable with the real catalogue behind it. The screenshot is the whole device screen
// (uiAutomation.takeScreenshot), because the dropdown is a popup window and a capture of the main window alone would
// photograph the screen with the list closed.
@RunWith(AndroidJUnit4::class)
// The deprecated rule is the one this module's other tests use; the v2 rule queues coroutines instead of running them,
// which is a different test than the one written here.
@Suppress("DEPRECATION")
class VoiceListShotTest {

    @get:Rule
    val rule = createComposeRule()

    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext

    /** The whole device screen, because the dropdown is a popup window and a capture of the main window alone would
     *  photograph the screen with the list closed. */
    private fun shot(name: String) {
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        val out = File(ctx.getExternalFilesDir(null), name)
        out.parentFile?.mkdirs()
        out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("VOICE-LIST-SHOT " + name + " bytes=" + out.length())
    }

    @Test
    fun theVoiceListCarriesThePhononVoices() {
        // ENGLISH, SET UP THE WAY THIS TREE'S OTHER SCREEN TESTS SET IT UP (AccessibilityChecksTest): the language entry
        // names the engine that speaks it, the scan voices are what the screen lists, and the service's own defaults
        // are stated. The first version invented an entry with NO ENGINE and relied on persistLanguages, and the screen
        // drew its "This language is no longer in the list" branch - which voice-list-before.png proved, instead of the
        // two guesses before it (a missing scrollable, then a row below the fold) that were both wrong.
        Locale.setDefault(Locale.forLanguageTag("en-US"))
        LangStore.ensureLoaded(ctx)
        EngineFinder.lastScanVoices = listOf(
            EngineFinder.ScanVoice("com.google.android.tts", "Google Speech Services",
                Locale.forLanguageTag("en-US"), arrayListOf("*Default")),
            EngineFinder.ScanVoice("com.google.android.tts", "Google Speech Services",
                Locale.forLanguageTag("en-GB"), arrayListOf("*Default")),
        )
        EngineFinder.lastScanEngines = listOf("com.google.android.tts")
        val index = synchronized(LangStore.languages) {
            LangStore.languages.clear()
            LangStore.languages.add(
                LangEntry("English", "eng", 100, 100, 100, "com.google.android.tts", "en-US", "*Default"))
            0
        }
        // THE MODE THE SCREEN READS THE LIST THROUGH. VoiceScreen asks LangStore.voiceEntryAt(modeIntOf(readingMode), i),
        // and readingMode() answers "google" for an unset mode - a view that shows only rows the BUILT-IN engine offers,
        // and builtInEngine is whatever the image's default TTS is (empty on an emulator with none). The list was then
        // empty and the screen drew its "language is gone" branch. Mix (4) shows every enabled row, which is the list
        // this test is about; AccessibilityChecksTest sets modeInt the same way.
        EasyVoiceTtsService.modeInt = 4
        EasyVoiceTtsService.autoLang = "eng"
        EasyVoiceTtsService.mixLatinLang = "eng"
        EasyVoiceTtsService.mixNonLatinLang = "eng"

        // THE SCREEN GETS A SCROLLER WITH A HEIGHT, NOT A SCROLLER ON INFINITE CONSTRAINTS (2027-01-01). A bare
        // Column(Modifier.verticalScroll()) inside the test rule is measured with an infinite maximum height, and
        // Compose refuses that: "Vertically scrollable component was measured with an infinity maximum height
        // constraints, which is disallowed" - which is how the run before this one died, before a single picture was
        // taken. The height is what the app's own page gives it, so the dropdown can be scrolled to and clicked.
        rule.setContent {
            MaterialTheme {
                Column(Modifier.height(2000.dp).verticalScroll(rememberScrollState())) {
                    VoiceScreen(index, LangStore.languages.size, {}, testTtsProvider = { null })
                }
            }
        }
        rule.waitForIdle()
        // WHAT THE SCREEN DRAWS BEFORE ANYTHING IS TOUCHED, always: the run that failed said the voice dropdown's own
        // label was not on screen at all, and a picture answers "what is there instead" without another guess.
        shot("voice-list-before.png")

        // THE FIRST DROPDOWN, OPEN: it must carry "Phonon USA" and "Phonon UK" beside "Piper USA" and "Piper UK".
        val label = ctx.getString(R.string.choose_voice)
        // THE LISTS ARE LOADED ON A BACKGROUND DISPATCHER, so the screen can be drawn before they are there: wait for
        // the row rather than for idleness, and say so when it never comes.
        try {
            rule.waitUntil(timeoutMillis = 20_000) {
                rule.onAllNodes(hasText(label, substring = true)).fetchSemanticsNodes().isNotEmpty()
            }
        } catch (ex: Throwable) {
            println("VOICE-LIST-NO-LABEL " + ex.message)
        }
        // A SCROLLABLE IS NOT ASSUMED (2027-01-01): onNode(hasScrollAction()) threw "Failed: performScrollToNode(...)"
        // on the first run of this test because the screen did not have one, and that told us nothing about the list.
        // Scroll only when there is something to scroll, and when the row is missing print the tree so the next run
        // reads the screen instead of guessing at it again.
        if (rule.onAllNodes(hasScrollAction()).fetchSemanticsNodes().isNotEmpty()) {
            // A PLAIN try, NOT runCatching: this module builds with -Werror, and runCatching's result is a value nothing
            // reads ("Unused return value of 'runCatching'"), which is a warning and therefore a red.
            try {
                rule.onAllNodes(hasScrollAction())[0].performScrollToNode(hasText(label, substring = true))
            } catch (ex: Throwable) {
                println("VOICE-LIST-SCROLL skipped: " + ex.message)
            }
            rule.waitForIdle()
        }
        // NO TREE DUMP OF OUR OWN: Compose's own failure message already prints the semantics tree when a matcher finds
        // nothing, and instrument-phonon.log keeps it. printToString and onRoot are extensions this module would have to
        // import one by one - two of them cost two red androidTest compiles in a row (2027-01-01), and neither added a
        // fact the compiler's own message does not.
        rule.onNodeWithText(label, substring = true).performClick()
        rule.waitForIdle()
        shot("voice-list.png")
        val phononEntries = rule.onAllNodes(hasText("Phonon ", substring = true)).fetchSemanticsNodes()
        println("VOICE-LIST-SHOT entries=" + phononEntries.size)

        // PHONON USA CHOSEN: the second dropdown now lists its voices, and the picture is of that.
        rule.onNodeWithText("Phonon USA", substring = true).performClick()
        rule.waitForIdle()
        shot("voice-list-phonon.png")
        val voices = rule.onAllNodes(hasText("31 million model", substring = true)).fetchSemanticsNodes()
        assertTrue("Phonon USA was chosen and its voices are not in the second dropdown", voices.isNotEmpty())
        println("VOICE-LIST-SHOT rows=" + voices.size + " files=" +
            (ctx.getExternalFilesDir(null)?.listFiles()?.joinToString { it.name } ?: "none"))
    }
}
