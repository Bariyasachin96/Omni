package com.sachinbaria.easyvoice

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

// THE TWO CONTROLS CHANGED ON 2026-12-27, TAPPED THROUGH INSTEAD OF LOOKED AT.
//
// Owner, 2026-12-27: "reading the code and measuring is not enough -- run it on the machine, emulator, simulator,
// all of it, and check properly". Everything this repository had on these two controls until now was a statement
// about the NODE TREE: AccessibilityChecksTest proves the language button is one named node and that the group-size
// buttons are three named nodes, and not one test opened the picker, tapped a language, or changed the group size
// and checked that anything happened. So the suite could have been green on both while the picker was broken in
// the hand, and nothing would have said so.
//
// WHAT THIS ASSERTS, AND WHAT IT DELIBERATELY DOES NOT.
//   * the language picker: the closed control opens, a different language can be tapped in the sheet, the closed
//     control then SAYS the language that was tapped, and the sheet is gone behind it. The label is the screen's
//     own reading of the selection, so a label that moved is a selection that moved.
//   * the group size: each of the three buttons is tapped, and after each tap BOTH the value the screen holds
//     (EasyVoiceTtsService.smartNumberGroupSize, which is what the service reads when it groups digits) and the
//     drawn selection have moved to that button.
//   * the sheet's own mark on the row: opened again after the tap, the row that was chosen is the SELECTED one and
//     the other is not. That is a state a reader hears, not a node count - the ATF sweep owns how many nodes a row
//     is, this owns what the row says.
//   * NOT the node tree. The ATF sweep owns that, and a second opinion here would be two tests disagreeing about
//     the same property.
//
// FOUND BY ITS NAME, NOT BY ITS TEXT. Since 2026-12-27 the closed language button draws its label with SilentText,
// which is a TextMeasurer drawing and NOT a semantics node -- that is the whole point of the change. So
// onNodeWithText would not find it, and a test that looked for it by text would fail and read as though the fix
// broke the picker. It is found by the contentDescription the button sets, which is label + ", " + the chosen
// language, and that is also the only channel a screen reader has.
//
// THIS FILE HAS NEVER RUN ON A MACHINE OF MINE: there is no Android SDK or emulator in the environment it was
// written in, so CI's emulator is its first execution. That is stated rather than hidden -- the run's own JUnit
// XML is the proof it ran and what it asserted.
@RunWith(AndroidJUnit4::class)
class TapThroughTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    // The service's statics are process-wide and the accessibility tests in this same run read them, so whatever
    // this class changes is put back before it leaves.
    private var savedGroupSize = 1
    private var savedSmartNumber = false

    @Before
    fun rememberTheStatics() {
        savedGroupSize = EasyVoiceTtsService.smartNumberGroupSize
        savedSmartNumber = EasyVoiceTtsService.smartNumberFlag
    }

    @After
    fun restoreTheStatics() {
        EasyVoiceTtsService.smartNumberGroupSize = savedGroupSize
        EasyVoiceTtsService.smartNumberFlag = savedSmartNumber
    }

    // Two voices in rhasspy's own voices.json shape, the same two AccessibilityChecksTest uses: one English and
    // one Hindi, so the picker has a second language to choose and the labels are the app's own.
    private val catalog: List<PiperVoices.Voice> by lazy {
        fun entry(key: String, name: String, quality: String, code: String, family: String,
                  english: String, country: String) = """
            "$key": {"key": "$key", "name": "$name", "quality": "$quality", "num_speakers": 1,
              "language": {"code": "$code", "family": "$family", "region": "${code.substringAfter('_')}",
                "name_native": "$english", "name_english": "$english", "country_english": "$country"},
              "files": {"$family/$code/$name/$quality/$key.onnx": {"size_bytes": 63000000, "md5_digest": ""},
                        "$family/$code/$name/$quality/$key.onnx.json": {"size_bytes": 5000, "md5_digest": ""}}}"""
        PiperVoices.parseCatalog("{" +
            entry("en_US-kathleen-low", "kathleen", "low", "en_US", "en", "English", "United States") + "," +
            entry("hi_IN-rohan-medium", "rohan", "medium", "hi_IN", "hi", "Hindi", "India") + "}")
    }

    // The label the screens give a language, computed the way the screens compute it ("Hindi, India"), so this
    // test does not hardcode a string the app builds from the device's own locale tables.
    private fun languageLabel(code: String): String =
        InAppVoices.languageLabel(rule.activity.applicationContext, catalog.first { it.code == code })

    // The closed control's name: what the button puts in contentDescription, built from the same two strings.
    private fun buttonName(language: String): String = rule.activity.applicationContext.getString(
        R.string.name_and_detail,
        rule.activity.applicationContext.getString(R.string.piper_language),
        language
    )

    @Test
    fun theLanguagePickerChangesTheChosenLanguage() {
        val english = languageLabel("en_US")
        val hindi = languageLabel("hi_IN")
        rule.setContent {
            EasyVoiceTheme(darkTheme = false) {
                PiperVoicesScreen(
                    catalog, listFailed = false, installedKeys = emptySet(), downloads = emptyMap(),
                    failures = emptyMap(), previewing = null,
                    onRetry = { }, onPreview = { _, _ -> }, onDownload = { }, onCancel = { }, onDelete = { }
                )
            }
        }

        // WHICH LANGUAGE IT OPENS ON IS THE APP'S OWN SORT (a Collator over the language labels), so this test reads
        // it rather than pinning it: the language the closed control names is the one it opened on, and the other
        // one is what gets tapped. Pinning "English is first" would make this a test of the emulator's locale.
        val openedOnEnglish = rule.onAllNodesWithContentDescription(buttonName(english))
            .fetchSemanticsNodes().isNotEmpty()
        val from = if (openedOnEnglish) english else hindi
        val to = if (openedOnEnglish) hindi else english
        rule.onNodeWithContentDescription(buttonName(from)).assertExists()

        // TAP: open the picker. The rows carry the language's name in their contentDescription.
        rule.onNodeWithContentDescription(buttonName(from)).performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription(to).assertExists()

        // THE SHEET MARKS THE LANGUAGE THAT IS CURRENTLY CHOSEN, which is the one thing this sheet has to get right
        // for someone who cannot see it. The row's clearing node does NOT wipe the role and the selected state:
        // the modifier walk in LayoutNode.calculateSemanticsConfiguration is tailToHead (compose-ui 1.13.1), so
        // clearAndSetSemantics reaches an EMPTY config first, sets isClearingSemantics and adds the name, and
        // selectable then adds role, selected and click on top. The row announces "English, United States,
        // selected, radio button".
        rule.onNodeWithContentDescription(from).assertIsSelected()
        rule.onNodeWithContentDescription(to).assertIsNotSelected()

        // TAP: choose the other language.
        rule.onNodeWithContentDescription(to).performClick()
        rule.waitForIdle()

        // THE CHOICE STUCK: the closed control now says the language that was tapped, and the one it said before
        // is gone. A selection that did not land would leave the old label on the button.
        rule.onNodeWithContentDescription(buttonName(to)).assertExists()
        rule.onAllNodesWithContentDescription(buttonName(from)).assertCountEquals(0)

        // AND THE SHEET CLOSED BEHIND IT: the row is not in the tree any more. The button's name is a different
        // string ("Language, Hindi, India"), so this counts the ROW and nothing else.
        rule.onAllNodesWithContentDescription(to).assertCountEquals(0)

        // AND IT STUCK IN THE SHEET TOO, not only on the closed control: opened again, the row that was tapped is
        // the selected one and the other is not. Asserting the button alone would pass on a sheet that marks every
        // row selected, which is the one state a reader cannot recover from by trial.
        rule.onNodeWithContentDescription(buttonName(to)).performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription(to).assertIsSelected()
        rule.onNodeWithContentDescription(from).assertIsNotSelected()
    }

    @Test
    fun everyGroupSizeButtonChangesTheValueTheScreenHolds() {
        EasyVoiceTtsService.smartNumberFlag = true
        EasyVoiceTtsService.smartNumberGroupSize = 1
        rule.setContent {
            EasyVoiceTheme(darkTheme = false) { AdvancedScreen(0, { }) }
        }

        // Each of the three, in an order that is not 1, 2, 3, so a tap that did nothing cannot be mistaken for one
        // that landed on the value the screen already held.
        for (option in intArrayOf(2, 3, 1)) {
            // SCROLL THE SCREEN, NOT THE NODE (2026-12-27, run 52072285925). This was performScrollTo() on the
            // button itself, and on this screen it failed with "Action performScrollTo() failed." - asking a node
            // inside the tab's verticalScroll Column to scroll ITSELF into view is the call that broke, not the tap.
            // performScrollToNode asks the SCROLLABLE to bring the node into view, which is the call that exists for
            // a plain (non-lazy) scrolling column.
            //
            // AND IT MATCHES ON THE NAME, NOT ON THE TEXT (2026-12-27, run 52074224545). The matcher here was
            // hasText("2"), which found nothing: since 05bcdb0f the button's label is drawn by SilentText and its
            // name is the contentDescription, so the button publishes NO text at all - the accessibility fix took
            // the node the old matcher was reading. "No node found that matches (Text ... contains '2') && (Selected
            // is defined) in scrollable container" is the app being right and the test asking the wrong question.
            // hasContentDescription asks for the name the control actually carries, and isSelectable is kept so the
            // matcher cannot land on anything else that happens to be called "2".
            rule.onNode(hasScrollAction())
                .performScrollToNode(hasContentDescription(option.toString()) and isSelectable())
            val button = rule.onNode(hasContentDescription(option.toString()) and isSelectable())
            // SAID OUT LOUD, so a scroll that did not reach it is its own failure rather than a tap that silently
            // landed nowhere and a value assertion that reads like the app ignoring the tap.
            button.assertIsDisplayed()
            button.performClick()
            rule.waitForIdle()

            // THE VALUE THE SCREEN HOLDS, which is the one the service groups digits by -- not a copy drawn on
            // screen. This is the assertion the old sweep could not make.
            assertEquals(
                "the tap on group size $option never reached the value the screen holds",
                option,
                EasyVoiceTtsService.smartNumberGroupSize
            )

            // AND WHAT IS DRAWN agrees with it: the tapped button is the selected one and the other two are not.
            rule.onNode(hasContentDescription(option.toString()) and isSelectable()).assertIsSelected()
            for (other in 1..3) {
                if (other != option) {
                    rule.onNode(hasContentDescription(other.toString()) and isSelectable()).assertIsNotSelected()
                }
            }
        }
    }
}
