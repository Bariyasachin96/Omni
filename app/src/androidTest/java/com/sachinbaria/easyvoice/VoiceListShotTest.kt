package com.sachinbaria.easyvoice

import android.graphics.Bitmap
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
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

// THE VOICE LIST, AS HE WALKS IT (2027-01-01). This renders the real VoiceScreen for English and photographs the open
// list, so what the screen shows is a picture before it is a claim: the engine rows and Piper's countries, each option
// the sentence the row announces. It was written while a second in-app engine sat in the same list; that engine is out
// of the app by the owner's instruction, and the photograph of this screen is worth keeping on its own - it is the
// screen he keeps finding defects in.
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
        // THE APP'S OWN FILES DIRECTORY, NOT THE EXTERNAL ONE (2027-01-01). The external directory needs a mounted
        // sdcard and the pull of it found nothing in the accessibility job - twice the picture that would have explained
        // a red was written somewhere the job never looked. This one is always there, and the job reads it back with
        // `adb shell run-as`, which a debug build allows.
        val out = File(ctx.filesDir, name)
        out.parentFile?.mkdirs()
        out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("VOICE-LIST-SHOT " + name + " bytes=" + out.length())
        keepPastUninstall(name)
    }

    /** THE APP IS NOT ON THE DEVICE WHEN THE JOB LOOKS (2027-01-01, run 53113012964). The read-back answered
     *  `run-as: unknown package: com.sachinbaria.easyvoice` - gradle's connectedDebugAndroidTest uninstalls the app
     *  when it finishes, and the files directory goes with it, so a picture written into it was photographed and
     *  thrown away in the same run. This copies it off the device WHILE the app is still installed: the shell opens
     *  the destination (uid shell can write shared storage), and `run-as` reads the app's own file, so the app needs
     *  no storage permission. The job then pulls /sdcard/Download/evshots, which the uninstall cannot reach.
     *  A picture is evidence, never an assertion: a failure here is printed and the test carries on. */
    private fun keepPastUninstall(name: String) {
        val dir = "/sdcard/Download/evshots"
        try {
            val pfd = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(
                "mkdir -p " + dir + "; run-as " + ctx.packageName + " cat files/" + name + " > " + dir + "/" + name +
                    "; ls -l " + dir + "/" + name + " 2>&1")
            pfd.use { descriptor ->
                java.io.FileInputStream(descriptor.fileDescriptor).use { stream ->
                    // LOGCAT, NOT println (2027-01-01): println goes to the instrumentation's stdout, which the job's
                    // JUnit XML does not carry, so the run that first tried this could not say whether the copy worked.
                    // android.util.Log reaches the logcat the job already reads.
                    android.util.Log.e("EasyVoice", "VOICE-LIST-KEPT " + name + ": " + String(stream.readBytes(), Charsets.UTF_8).trim())
                }
            }
        } catch (ex: Throwable) {
            android.util.Log.e("EasyVoice", "VOICE-LIST-KEPT " + name + " failed: " + ex)
        }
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

    /** THE CATALOGUE, LOADED THE WAY THE REAL SCREEN'S ACTIVITY LOADS IT (2027-01-01, run 53129517055). The Piper
     *  countries in this list come from PiperVoices.catalog, and the only thing in the app that fills that flow is
     *  VoiceSetupActivity.onCreate calling PiperVoices.loadCatalog - VoiceScreen itself only calls installed(). This test
     *  renders VoiceScreen directly, so without this call the list has no Piper country at all and the assertion below
     *  fails on a screen the app never draws. */
    private fun loadCatalogue(): Int {
        PiperVoices.loadCatalog(ctx)
        for (attempt in 0 until 40) {
            val loaded = PiperVoices.catalog.value
            if (loaded != null) return loaded.size
            Thread.sleep(250)
        }
        return -1
    }

    /** THE NAMES THE TREE ACTUALLY CARRIES, one line, texts and content descriptions only. A full printToString is
     *  several thousand characters and logcat cut it in run 53132814995 at the point the open list began, so the dump
     *  has to be the names and nothing else. */
    private fun dumpNames(tag: String) {
        val all = rule.onAllNodes(androidx.compose.ui.test.SemanticsMatcher("any node") { true },
            useUnmergedTree = true).fetchSemanticsNodes()
        val names = ArrayList<String>()
        for (node in all) {
            node.config.getOrNull(SemanticsProperties.ContentDescription)?.forEach { if (it.isNotEmpty()) names.add("cd=" + it) }
            node.config.getOrNull(SemanticsProperties.Text)?.forEach { if (it.isNotEmpty()) names.add("t=" + it.text) }
        }
        android.util.Log.e("EasyVoice", "VOICE-LIST " + tag + " nodes=" + all.size + " names=" + names.joinToString(" ; "))
    }

    /** WAIT FOR A ROW, NOT FOR IDLENESS: the screen loads its voices on a background dispatcher, so it can be drawn
     *  before they are there. A REAL-TIME POLL, NOT ONE LONG waitUntil - waitUntil spins the app's main looper for its
     *  whole timeout, and on the emulator that starved the launcher: a before-picture from an earlier run shows the
     *  screen drawn correctly under a system dialog reading "Pixel Launcher isn't responding", and the dialog takes the
     *  input and the semantics tree with it. Sleeping on the test thread leaves the app's thread alone. */
    private fun waitFor(text: String) {
        for (attempt in 0 until 40) {
            if (rule.onAllNodes(hasContentDescription(text, substring = true)).fetchSemanticsNodes().isNotEmpty()) break
            Thread.sleep(250)
            rule.waitForIdle()
        }
        android.util.Log.e("EasyVoice", "VOICE-LIST after wait for '" + text + "': found=" +
            rule.onAllNodes(hasContentDescription(text, substring = true)).fetchSemanticsNodes().size)
    }

    /** OPEN THE FIRST DROPDOWN, scrolling to it only when there is something to scroll.
     *
     *  BY CONTENT DESCRIPTION, NOT BY TEXT (2027-01-01, run 53125542316): three runs failed here with "Failed to inject
     *  touch input" and the tree dump finally said why - the label is not a Text node at all. The merged dropdown node
     *  reads `ContentDescription = '[Choose a voice for language, Google Speech Services, United States]'`, because
     *  LabeledDropdown clears its children and names the control itself. A test that looked for the label as TEXT was
     *  looking for a node the screen never draws. */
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
        // WHEN THE LABEL IS NOT THERE, SAY WHAT IS (2027-01-01). Three runs have now failed with "could not find any
        // node ... contains 'Choose a voice for language'" while the same test logged label=0 AND gone=0 - neither of the
        // screen's two branches - so the tree itself is the only thing that can say what was drawn instead of it. The
        // whole tree goes to the logcat the job already reads, before the assertion throws it away.
        if (rule.onAllNodes(hasContentDescription(label, substring = true)).fetchSemanticsNodes().isEmpty()) {
            // ONE LINE, BECAUSE THE JOB GREPS FOR ONE (2027-01-01): the dump is a dozen lines, logcat keeps only the
            // first as a VOICE-LIST line and the job's grep drops the rest, which is why the run that first printed this
            // said nothing but "Printing with useUnmergedTree = 'true'". Newlines become " | " so the whole tree arrives.
            android.util.Log.e("EasyVoice", "VOICE-LIST no label on the tree; tree=" +
                rule.onRoot(useUnmergedTree = true).printToString(maxDepth = 14).replace("\n", " | "))
        }
        rule.onNodeWithContentDescription(label, substring = true).performClick()
        rule.waitForIdle()
    }

    /** THE FIRST DROPDOWN, OPEN, WITH PIPER'S COUNTRIES IN IT. Photographed, then asserted: a picture of a list that does
     *  not carry them would be a picture of the wrong thing, and the assertion says which. */
    @Test
    fun theFirstDropdownCarriesPiperCountries() {
        val index = setUpEnglish()
        val catalogueSize = loadCatalogue()
        // What the list must carry, from the same function the screen uses: the catalogue's English countries, none of
        // which the scan reported (the scan here is Google's rows only).
        val expected = VoiceChoices.countriesFor("eng", PiperVoices.catalog.value.orEmpty(), emptySet()).map { it.label }
        android.util.Log.e("EasyVoice", "VOICE-LIST catalogue=" + catalogueSize + " expected=" + expected)
        render(index)
        // WAIT FOR THE LABEL THE MAIN BRANCH DRAWS, and say WHICH branch is on screen when it never comes: the screen's
        // other branch is the "this language is no longer in the list" sentence, and a test that waits for a Piper row
        // cannot tell "the rows have not loaded" from "the screen drew the other branch" - which cost three runs on the
        // engine that has since been removed.
        val label = ctx.getString(R.string.choose_voice)
        val gone = ctx.getString(R.string.voices_language_gone)
        waitFor(label)
        android.util.Log.e("EasyVoice", "VOICE-LIST branch: label=" +
            rule.onAllNodes(hasContentDescription(label, substring = true)).fetchSemanticsNodes().size + " gone=" +
            rule.onAllNodes(hasText(gone, substring = true)).fetchSemanticsNodes().size)
        shot("voice-list-before.png")
        openFirstDropdown()
        shot("voice-list.png")
        // THE ROWS ARRIVE WITH THE CATALOGUE, WHICH IS A FLOW: poll rather than read once, and when nothing comes say
        // what the open list did draw - the picture cannot be relied on to come back from the device.
        var entries = 0
        for (attempt in 0 until 20) {
            // BY CONTENT DESCRIPTION, NOT BY TEXT (2027-01-01, run 53132814995): the menu item's name is its
            // contentDescription and its visible text is SilentText, which draws the glyphs with drawBehind and puts no
            // text in the semantics tree at all - the same trap as the control itself. A hasText lookup here can never
            // find a row, however many rows there are.
            entries = rule.onAllNodes(hasContentDescription("Piper ", substring = true)).fetchSemanticsNodes().size
            if (entries > 0) break
            Thread.sleep(250)
            rule.waitForIdle()
        }
        if (entries == 0) dumpNames("open list")
        assertTrue("the first dropdown carries no Piper country (expected " + expected + ", catalogue entries " +
            catalogueSize + ")", entries > 0)
    }
}
