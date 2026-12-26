package com.sachinbaria.easyvoice

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

// A ROW THAT IS ITS POSITION IS A ROW THAT CAN ACT ON THE WRONG LANGUAGE (2026-12-26).
//
// The configuration list used items(count) with no key, so the composable at position N
// WAS position N and everything remembered inside a row belonged to the position. The
// three-dot menu is where that stops being cosmetic: its items close over the row's own
// index (onDisable / onDeleteConfiguration), so a menu left open while a language is
// added above it stays on screen and acts on whichever language moved into its place.
//
// THIS TEST IS THE GATE. It opens the menu on the second row, inserts a language above
// it, then clicks Disable and asserts the row that was asked for is the row that was
// acted on. Without the key it disables the wrong language -- index 1, which is now the
// language that was inserted -- and this assertion says so.
//
// It needs no voice and no network, so it runs in the routine instrumentation job on
// every build, not only in the emulator matrix.
@RunWith(AndroidJUnit4::class)
class RowKeyTest {

    @get:Rule
    val rule = createComposeRule()

    @Test
    fun aMenuLeftOpenDoesNotMoveToAnotherLanguage() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val disabled = AtomicInteger(-1)
        var labels by mutableStateOf(listOf("English", "Hindi"))
        rule.setContent {
            EasyVoiceTheme {
                ConfigurationScreen(
                    labels = labels,
                    engines = List(labels.size) { "" },
                    onLanguage = {},
                    onDeleteConfiguration = {},
                    onDisable = { index -> disabled.set(index) },
                )
            }
        }

        // The menu on the SECOND row, the one that says Hindi.
        rule.onNodeWithContentDescription(ctx.getString(R.string.config_more_actions, "Hindi"))
            .performClick()

        // A language arrives above it, the way the Add language button delivers one.
        labels = listOf("Arabic", "English", "Hindi")
        rule.waitForIdle()

        // The menu is still the open one; its Disable has to mean Hindi, which is now
        // the third row, and not the language that took the second row over.
        rule.onNodeWithContentDescription(ctx.getString(R.string.config_disable))
            .performClick()

        assertEquals(
            "the open menu followed the position, not the language: Disable was asked " +
                "for Hindi and landed on row " + disabled.get() + " of " + labels,
            2, disabled.get()
        )
    }
}
