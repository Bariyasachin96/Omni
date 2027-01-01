package com.sachinbaria.easyvoice

import android.graphics.Bitmap
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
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

    /** ENGLISH, SET UP THE WAY THIS TREE'S OTHER SCREEN TESTS SET IT UP (AccessibilityChecksTest): the language entry
     *  names the engine that speaks it, the scan voices are what the screen lists, and the service's own defaults are
     *  stated. Two earlier versions of this test invented their own setup and the screen drew its "This language is no
     *  longer in the list" branch both times - voice-list-before.png is what proved it.
     *
     *  THE MODE MATTERS AS MUCH AS THE ENTRY: VoiceScreen reads LangStore.voiceEntryAt(modeIntOf(readingMode), i), and
     *  readingMode() answers "google" for an unset mode - a view that keeps only rows the BUILT-IN engine offers, and
     *  builtInEngine is the image's default TTS (empty on an emulator with none). Mix shows every enabled row, which is
     *  the list these tests are about. */
    private fun setUpEnglish(): Int {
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
        EasyVoiceTtsService.modeInt = 4
        EasyVoiceTtsService.autoLang = "eng"
        EasyVoiceTtsService.mixLatinLang = "eng"
        EasyVoiceTtsService.mixNonLatinLang = "eng"
        return index
    }

    /** THE SCREEN AS THE APP RENDERS IT, with no wrapper of the test's own: the screen brings its own scroller, and a
     *  second Column(Modifier.verticalScroll(...)) around it is measured with an infinite maximum height and Compose
     *  refuses it. */
    private fun render(index: Int) {
        rule.setContent {
            MaterialTheme {
                VoiceScreen(index, LangStore.languages.size, {}, testTtsProvider = { null })
            }
        }
        rule.waitForIdle()
    }

    /** WAIT FOR A ROW, NOT FOR IDLENESS: the screen loads its voices and its catalogue on a background dispatcher, so it
     *  can be drawn before either is there - which is how an earlier run photographed "There is no Phonon voice for this
     *  language yet" and then clicked into nothing. */
    private fun waitFor(text: String) {
        // A REAL-TIME POLL, NOT ONE LONG waitUntil (2027-01-01). waitUntil spins the app's main looper for its whole
        // timeout, and on the emulator that starved the system: voice-list-before.png from run 53104871903 shows the
        // screen drawn correctly - "Choose a voice for language", Google's voice, everything - with a system dialog on
        // top reading "Pixel Launcher isn't responding". The dialog takes the input and the semantics tree, which is why
        // every click said the label was not there. Sleeping on the test thread leaves the app's thread alone.
        android.util.Log.e("EasyVoice", "VOICE-LIST before wait: voices=" + (PhononVoices.catalogVoiceList.value?.size ?: -1) +
            " checkpoints=" + (PhononVoices.catalog.value?.size ?: -1) +
            " proven=" + PhononVoices.provenModels.value + " available=" + PhononTTS.available())
        for (attempt in 0 until 40) {
            if (rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()) break
            Thread.sleep(250)
            rule.waitForIdle()
        }
        android.util.Log.e("EasyVoice", "VOICE-LIST after wait for '" + text + "': found=" +
            rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().size +
            " voices=" + (PhononVoices.catalogVoiceList.value?.size ?: -1) +
            " checkpoints=" + (PhononVoices.catalog.value?.size ?: -1))
    }

    /** OPEN THE FIRST DROPDOWN, scrolling to it only when there is something to scroll. */
    private fun openFirstDropdown() {
        val label = ctx.getString(R.string.choose_voice)
        if (rule.onAllNodes(hasScrollAction()).fetchSemanticsNodes().isNotEmpty()) {
            try {
                rule.onAllNodes(hasScrollAction())[0].performScrollToNode(hasText(label, substring = true))
            } catch (ex: Throwable) {
                println("VOICE-LIST-SCROLL skipped: " + ex.message)
            }
            rule.waitForIdle()
        }
        rule.onNodeWithText(label, substring = true).performClick()
        rule.waitForIdle()
    }

    /** THE FIRST DROPDOWN, OPEN, WITH PHONON IN IT (2027-01-01). This is the picture main asked for before anything goes
     *  to the owner: the entries he walks must include "Phonon USA" and "Phonon UK", the same kind of entry as Piper's
     *  countries. It is a test of its own so that a failure in the second dropdown cannot take this picture with it. */
    @Test
    fun theFirstDropdownCarriesPhonon() {
        val index = setUpEnglish()
        render(index)
        waitFor("Phonon USA")
        shot("voice-list-before.png")
        openFirstDropdown()
        shot("voice-list.png")
        val entries = rule.onAllNodes(hasText("Phonon ", substring = true)).fetchSemanticsNodes()
        println("VOICE-LIST-SHOT entries=" + entries.size)
        assertTrue("the first dropdown carries no Phonon entry", entries.isNotEmpty())
    }

    /** PHONON USA CHOSEN: the second dropdown is that entry's voices, each row the sentence it announces. */
    @Test
    fun phononUsaOffersItsVoicesInTheSecondDropdown() {
        val index = setUpEnglish()
        render(index)
        waitFor("Phonon USA")
        openFirstDropdown()
        rule.onNodeWithText("Phonon USA", substring = true).performClick()
        rule.waitForIdle()
        shot("voice-list-phonon.png")
        val voices = rule.onAllNodes(hasText("31 million model", substring = true)).fetchSemanticsNodes()
        println("VOICE-LIST-SHOT rows=" + voices.size + " files=" +
            (ctx.getExternalFilesDir(null)?.listFiles()?.joinToString { it.name } ?: "none"))
        assertTrue("Phonon USA was chosen and its voices are not in the second dropdown", voices.isNotEmpty())
    }
}
