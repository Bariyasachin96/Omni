package com.sachinbaria.easyvoice

import android.graphics.Bitmap
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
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

    @Test
    fun theVoiceListCarriesThePhononVoices() {
        // ENGLISH, SET UP THE WAY THE APP SETS IT UP, so the screen has a language to draw.
        LangStore.ensureLoaded(ctx)
        val index = synchronized(LangStore.languages) {
            var at = LangStore.languages.indexOfFirst { it.iso3 == "eng" }
            if (at < 0) {
                LangStore.languages.add(LangEntry("English", "eng", 100, 100, 100, "", "en-US", "*Default"))
                at = LangStore.languages.size - 1
            }
            at
        }
        LangStore.persistLanguages(ctx)

        rule.setContent {
            MaterialTheme {
                VoiceScreen(index, LangStore.languages.size, {}, testTtsProvider = { null })
            }
        }
        rule.waitForIdle()

        // THE ONE LIST, OPENED THE WAY HE OPENS IT.
        // IT IS BELOW THE FOLD ON A PHONE, and a click on a node outside the viewport cannot be injected (the first run
        // said so: "Failed to inject touch input"). Scrolled to first, the way he scrolls to it.
        rule.onNodeWithText(ctx.getString(R.string.choose_voice), substring = true).performScrollTo().performClick()
        rule.waitForIdle()

        val phononRows = rule.onAllNodes(hasText("31 million model", substring = true)).fetchSemanticsNodes()
        assertTrue("the voice list carries no Phonon row: the list is " +
            rule.onAllNodes(hasText("", substring = true)).fetchSemanticsNodes().size + " entries and none of them " +
            "is a Phonon voice", phononRows.isNotEmpty())

        val shot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        val out = File(ctx.getExternalFilesDir(null), "voice-list.png")
        out.parentFile?.mkdirs()
        out.outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("VOICE-LIST-SHOT " + out.absolutePath + " bytes=" + out.length() + " phononRows=" + phononRows.size)
    }
}
