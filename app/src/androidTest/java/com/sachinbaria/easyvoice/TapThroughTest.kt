package com.sachinbaria.easyvoice

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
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

// THE GROUP SIZE BUTTONS, TAPPED THROUGH INSTEAD OF LOOKED AT (2026-12-27, owner: "reading the code and measuring is
// not enough -- run it on the machine, emulator, simulator, all of it, and check properly"). Everything this repository
// had on that control until then was a statement about the NODE TREE: AccessibilityChecksTest proves the three buttons
// are three named nodes, and no test tapped one and checked that anything happened.
//
// WHAT THIS ASSERTS: each of the three buttons is tapped, and after each tap BOTH the value the screen holds
// (EasyVoiceTtsService.smartNumberGroupSize, which is what the service reads when it groups digits) and the drawn
// selection have moved to that button. It does NOT re-assert the node tree - the ATF sweep owns that, and a second
// opinion here would be two tests disagreeing about the same property.
//
// FOUND BY ITS NAME, NOT BY ITS TEXT. Since 2026-12-27 the buttons draw their labels with SilentText, which is a
// TextMeasurer drawing and NOT a semantics node, so onNodeWithText finds nothing. They are found by the
// contentDescription they set, which is also the only channel a screen reader has.
//
// THE LANGUAGE PICKER THIS FILE USED TO COVER WENT WITH THE PIPER VOICES SCREEN (2026-12-31); that case is deleted,
// not rewritten, because its subject no longer exists.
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

    // THE LANGUAGE PICKER'S CASE WENT WITH THE PIPER VOICES SCREEN (2026-12-31). That picker was the deleted screen's
    // own Language button; the setup screen's language list is a different control with its own coverage, and a tap
    // through a screen that no longer exists proves nothing. What stays here is the other control this file was
    // written for, tapped through to the value the service holds.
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
