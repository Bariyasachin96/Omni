package com.sachinbaria.easyvoice

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
// The v2 rule (compose ui-test 1.12): the v1 one is deprecated and v2 is its
// named replacement. Same return type, so nothing below changed. v2 queues
// coroutines on a StandardTestDispatcher instead of running them at once, and
// every test here already waits for that -- each state change is followed by
// rule.waitForIdle() or by an onNode lookup, which synchronises.
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.tryPerformAccessibilityChecks
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.foundation.layout.width
import androidx.compose.ui.unit.dp
// NOT androidx.compose.ui.test -- enableAccessibilityChecks lives in its own
// package, androidx.compose.ui.test.junit4.accessibility, because it ships in
// the separate ui-test-junit4-accessibility artifact and extends ComposeTestRule
// rather than SemanticsNodeInteraction. Importing it from androidx.compose.ui.test
// alongside tryPerformAccessibilityChecks compiles for the latter and fails for
// this one, which is exactly how run 785 and 786 failed. Verified against the
// declaration in ComposeTestRuleExt.android.kt, not guessed.
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

// Every screen, through Google's Accessibility Test Framework.
//
// This is the same engine that powers Accessibility Scanner, and it checks the
// four things this project has been checking BY HAND for months, one screen at
// a time, in CLAUDE.md: missing labels, colour contrast, touch target size and
// traversal order. Doing it by hand is how the contrast ratios in that document
// got computed and how every contentDescription got audited. A test does it on
// every push instead, and does not get tired.
//
// It needs a real device or emulator at API 34 or above -- the checks are a
// no-op under Robolectric -- which is why the workflow runs this in its own job
// with an emulator. That job failing FAILS THE RUN; it is separate only so it
// runs in parallel with the APK build.
//
// WHAT THIS DOES NOT REPLACE. The framework cannot tell whether a label is the
// RIGHT label, whether a heading is in the right place, or whether the reading
// order makes sense to someone who cannot see the screen. Everything in
// docs/INVARIANTS.md #6, #7, #9 and #18 is still the owner's ear and a careful
// read. This catches the mechanical half so the judgement half gets the
// attention.
//
// enableAccessibilityChecks is @RequiresApi(34) and the checks are a no-op below
// that, so this is gated rather than left to run and quietly pass on an older
// device: SdkSuppress reports it as SKIPPED there, which is the truth, while a
// silent pass would be a lie. The workflow's emulator is API 34.
// @SdkSuppress ALONE, no @RequiresApi beside it (lint UseSdkSuppress,
// 2026-10-08): the test runner reads only SdkSuppress, and lint's API check
// accepts it as the guard for the API-34 calls inside the class.
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 34)
class AccessibilityChecksTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    // The screens read shared statics and the scan results, so an unseeded run
    // would render empty lists and check almost nothing. This puts a small but
    // realistic configuration in place -- three languages across two engines,
    // which is the shape the owner actually runs (English on a dedicated
    // engine, Gujarati and Hindi on Google).
    private val deviceLocale: Locale = Locale.getDefault()

    @Before
    fun seed() {
        val context = rule.activity.applicationContext
        // THE DEVICE LOCALE DECIDES WHICH LIST BRANCH RENDERS, so it is
        // pinned here for the same reason the reading mode is. The
        // Languages list groups the device REGION's languages above the
        // rest, and it only groups when both sides are non-empty --
        // `regionLangs` is built from voices whose `locale.country` equals
        // `Locale.getDefault().country`. So on an en_US image the GROUPED
        // branch renders and the flat one never does, and on an image with
        // no country it is the other way round. Neither is a choice we
        // were making. en_US is stated, `languagesListUngrouped` states
        // the other, and each asserts which branch it got.
        Locale.setDefault(localeOf("en", "US"))
        LangStore.ensureLoaded(context)

        EngineFinder.lastScanVoices = listOf(
            EngineFinder.ScanVoice(
                "com.google.android.tts", "Google Speech Services",
                localeOf("en", "US"), arrayListOf("*Default")
            ),
            EngineFinder.ScanVoice(
                "com.google.android.tts", "Google Speech Services",
                localeOf("hi", "IN"), arrayListOf("*Default")
            ),
            EngineFinder.ScanVoice(
                "com.google.android.tts", "Google Speech Services",
                localeOf("gu", "IN"), arrayListOf("*Default")
            )
        )
        EngineFinder.lastScanEngines = listOf("com.google.android.tts")

        synchronized(LangStore.languages) {
            LangStore.languages.clear()
            LangStore.languages.add(entry("English", "eng", "en_US"))
            LangStore.languages.add(entry("Hindi", "hin", "hi_IN"))
            LangStore.languages.add(entry("Gujarati", "guj", "gu_IN"))
        }

        EasyVoiceTtsService.autoLang = "eng"
        EasyVoiceTtsService.mixLatinLang = "eng"
        EasyVoiceTtsService.mixNonLatinLang = "hin"
        // These are companion statics, so they survive from one test to the
        // next in the same process -- and the mode ints decide whether the
        // "Specific language for ..." dropdowns are on screen at all. Reset
        // them here or the tests depend on the order JUnit happens to run in.
        EasyVoiceTtsService.numberModeInt = 0
        EasyVoiceTtsService.punctuationModeInt = 0
        EasyVoiceTtsService.emojiModeInt = 0
        EasyVoiceTtsService.numberSpecificLang = "eng"
        EasyVoiceTtsService.puncSpecificLang = "eng"
        EasyVoiceTtsService.emojiSpecificLang = "eng"
        // THE READING MODE HAS TO BE STATED, and leaving it out was a real hole
        // rather than an omission. `LangStore.readingMode()` reads
        // `EasyVoiceTtsService.modeInt`, which `LangStore.ensureLoaded` sets from
        // `auto_mode` (3 when the key is absent). So the mode was whatever the
        // device and the previous test left behind, and `LanguagesScreen` answers
        // "dual" with a one-line "not available" message INSTEAD of the list (dual is deleted since 2026-12-30)
        // (none mode, which answered the same way, was deleted on 2026-12-30).
        // The 137-row list, its
        // search field, its filter chip and its buttons could therefore have
        // been going unchecked without anything saying so.
        //
        // Mix is the mode to seed: it is the one the owner runs, it has a
        // language list, and it is the mode in which MainScreen shows the
        // "Add language" button. Tests that need another mode set it themselves.
        EasyVoiceTtsService.modeInt = 4
        EasyVoiceTtsService.dedicatedEnginesFlag = false
        // The strip switch is seeded off, which is the default the accessibility attributes are put on with (2026-12-30).
        // The force switch is gone: OFF is the force now, so there is no flag to seed for it.
        EasyVoiceTtsService.stripAudioAttrFlag = false
        EasyVoiceTtsService.backupLangs = emptySet()
        EasyVoiceTtsService.showNotificationFlag = false
        EasyVoiceTtsService.disableAdvancedFlag = false
        EasyVoiceTtsService.quickCharacterFlag = false
        EasyVoiceTtsService.punctuationInFlowFlag = true
        EasyVoiceTtsService.smartNumberFlag = false
        EasyVoiceTtsService.smartNumberGroupSize = 1
        // App configuration (per-app voice): no apps and the switch off, unless a test sets them.
        EasyVoiceTtsService.perAppVoiceFlag = false
        EasyVoiceTtsService.perAppSetups = emptyMap()
    }

    @After
    fun restoreLocale() {
        Locale.setDefault(deviceLocale)
    }

    private fun entry(name: String, iso3: String, tag: String) =
        LangEntry(name, iso3, 100, 100, 100, "com.google.android.tts", tag, "*Default")

    // EVERY SCREEN IS RENDERED TWICE THROUGH THE SCHEME PARAMETER, and since
    // 2026-09-22 the two passes are two real schemes again: the app follows the
    // phone, so a colour is only half measured until it has been measured in
    // LIGHT and in DARK.
    //
    // The parameter is why this is possible at all. An emulator image is in
    // exactly one mode, so leaving the scheme to the device would mean one of
    // the two never being rendered under ATF with nothing saying which -- the
    // same hole the reading mode, the Languages list layout and the locale each
    // turned out to have, and each of which is stated in seed() for the same
    // reason. It kept earning its place through the five days the app had one
    // scheme, because the sweep's assertion pinned that scheme and needed both
    // passes to make the point. Read the note in sweepSchemes().
    //
    // setContent can only be called once per test, so the switch is a state
    // object the composition reads: flipping it recomposes the same tree into
    // the other scheme, and every remembered value -- a typed query, an open
    // menu -- survives, so an interaction test keeps whatever it set up.
    private val darkScheme = mutableStateOf(false)

    // What the composition ACTUALLY resolved `background` to on its last pass.
    // Written from inside the theme, which is the only place a ColorScheme can
    // be read, and it is what lets sweepSchemes() prove the flip landed.
    private var composedBackground: ULong = 0uL

    private fun themed(content: @androidx.compose.runtime.Composable () -> Unit) {
        rule.setContent {
            EasyVoiceTheme(darkTheme = darkScheme.value) {
                composedBackground = MaterialTheme.colorScheme.background.value
                content()
            }
        }
    }

    // EVERY CONTROL IS ONE NODE (owner, 2026-09-30: "Sabhi screen reader ke
    // sath ... jaldi-jaldi swipe ... Puri item Sahi tarike se bolata tha").
    // A clickable node with semantics CHILDREN is the shape that broke it: its
    // role and name then reach a reader only through Compose's fake child nodes
    // (SemanticsNode.emitFakeNodes), the delegate puts neither on the focused
    // node, and a fast swipe or another reader gets half the control or the
    // role twice. So in the UNMERGED tree every node a reader can press must
    // have no children and must carry its own name. Text fields are left out:
    // their label and icons are children by design, and the field is named by
    // its label.
    private fun assertEveryControlIsOneNode() {
        rule.waitForIdle()
        val pressable = rule.onAllNodes(
            SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)
                .and(SemanticsMatcher.keyNotDefined(SemanticsActions.SetText)),
            useUnmergedTree = true
        ).fetchSemanticsNodes()
        // `children` in the unmerged tree still lists what a clearing node
        // dropped; the accessibility delegate reads `replacedChildren`, which is
        // EMPTY for a node whose config clears (SemanticsNode.getChildren, Compose
        // UI 1.12.1). So a cleared row has no children as far as a reader goes.
        val wrong = pressable.mapNotNull { node ->
            val name = node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
            val kids = if (node.config.isClearingSemantics) emptyList() else node.children
            when {
                kids.isNotEmpty() ->
                    "'" + name + "' has " + kids.size + " semantics children (" +
                        kids.joinToString { k -> k.config.joinToString { e -> e.key.name } } + ")"
                name.isNullOrEmpty() -> "a control (role " +
                    node.config.getOrNull(SemanticsProperties.Role) + ") has no name of its own"
                else -> null
            }
        }
        if (wrong.isNotEmpty()) {
            throw AssertionError(
                "Controls that are not ONE node, so a screen reader cannot read them " +
                    "whole: " + wrong.joinToString("; ") + ". Draw a label inside a " +
                    "component with SilentText, and put a row's name in a clearing " +
                    "node AFTER toggleable/selectable/clickable (ComposeTheme.kt)."
            )
        }
    }

    private fun sweepSchemes() {
        assertEveryControlIsOneNode()
        darkScheme.value = false
        rule.waitForIdle()
        val light = composedBackground
        rule.onRoot().tryPerformAccessibilityChecks()

        darkScheme.value = true
        rule.waitForIdle()
        val dark = composedBackground
        rule.onRoot().tryPerformAccessibilityChecks()

        // THE SWEEP HAS TO PROVE WHAT IT SWEPT, and what it has to prove has now
        // turned over twice -- read this before editing it a third time.
        //
        // It asserted `light != dark` until 2026-09-17, because the app followed
        // the phone and the two passes really were two schemes. Without that, a
        // flip that stopped reaching the composition would have made every
        // "light" check a second dark one and the run would still have gone
        // green. On 2026-09-17 the app became pitch black in EVERY system mode,
        // one scheme, so that assertion would have failed all 29 tests on the app
        // being CORRECT, and it was replaced by `light == dark && dark is black`.
        //
        // The owner has now asked for the app to follow the phone again
        // (2026-09-22: "jab ham system se light mode karte hain to app light mode
        // mein nahin jaati hai"), so there are two schemes and the original
        // assertion is the right one again -- with the pitch-black check KEPT and
        // pointed at the dark pass, because the 2026-09-17 request was not
        // reversed, it became the dark half.
        //
        // Three things have to hold, and each catches a different regression:
        //   * the two passes DIFFER -- so a flip that stops reaching the
        //     composition, or a collapse back to one scheme, cannot leave half
        //     this run silently measuring the same palette twice;
        //   * the dark pass is pitch black -- so a theme edit that moves the dark
        //     `background` off #000000 is caught even though every contrast ratio
        //     would still pass;
        //   * the light pass is pure white -- the same guard for the other half,
        //     and the one that would have caught the whole of this bug: while the
        //     theme was hardcoded, asking for light simply gave black back.
        val black = androidx.compose.ui.graphics.Color.Black.value
        val white = androidx.compose.ui.graphics.Color.White.value
        if (light == dark) {
            throw AssertionError(
                "EasyVoiceTheme resolved the SAME background (" + light + ") for " +
                    "darkTheme=false and darkTheme=true. The app is meant to follow " +
                    "the system again (owner, 2026-09-22), so the two passes must be " +
                    "two schemes. If one scheme was restored on purpose, restore the " +
                    "light == dark assertion this replaced."
            )
        }
        if (dark != black) {
            throw AssertionError(
                "EasyVoiceTheme resolved dark background " + dark + ", expected pitch " +
                    "black " + black + ". The owner asked for a pure black background " +
                    "(2026-09-17) and that is now the DARK half; see ComposeTheme.kt."
            )
        }
        if (light != white) {
            throw AssertionError(
                "EasyVoiceTheme resolved light background " + light + ", expected pure " +
                    "white " + white + ". See the palette note in ComposeTheme.kt."
            )
        }
    }

    // enableAccessibilityChecks() also runs on every action, so a screen with no
    // interaction still needs the explicit sweep to be checked at all.
    private fun check(content: @androidx.compose.runtime.Composable () -> Unit) {
        themed(content)
        rule.enableAccessibilityChecks()
        sweepSchemes()
    }

    @Test
    fun modesList() {
        check { ModesScreen(0) { } }
    }

    // One per mode, because the settings screen shows a different set of
    // controls for each and they are built by different branches: mix has the
    // Latin/non-Latin pair, and auto hides the numbers-punctuation-emojis block
    // entirely. Dual and multilingual had a test each until both modes were
    // deleted on 2026-12-30 (owner, through main), and those went with them.
    @Test
    fun autoModeSettings() {
        check { ModeSettingsScreen("auto") }
    }

    @Test
    fun mixedModeSettings() {
        check { ModeSettingsScreen("mix") }
    }

    @Test
    fun advancedTab() {
        check { AdvancedScreen(0, { }) }
    }

    // The About screen, added 2026-09-03 and made the Vision Hacks page on
    // 2026-10-14/15: the highlighted developer line, the people thanked one per
    // line, the Telegram channel and the user guide buttons, and since
    // 2026-12-09 the donation. Their contrast in both schemes, and every button
    // one node with its name.
    @Test
    fun aboutScreen() {
        check { AboutScreen() }
        rule.onNodeWithText("Developer and maintainer: Sachin Baria").assertExists()
        for (name in listOf("Adil Hussain Shaikh", "Naresh Kushmi", "Rini Singh", "Syed Sharib Ali"))
            rule.onNodeWithText(name).assertExists()
        rule.onNodeWithContentDescription("Join our Telegram channel: @visionhacks").assertExists()
        rule.onNodeWithContentDescription("Read user guide").assertExists()
        rule.onNodeWithContentDescription("Make a donation").assertDoesNotExist()
        // The donation is part of this page since 2026-12-09 (owner: "donate
        // wali screen alag se nahin about wali screen Mein Hi"): its heading and
        // the one button that opens the phone's UPI apps.
        rule.onNode(hasText("Support Easy Voice").and(isHeading())).assertExists()
        rule.onNodeWithContentDescription("Donate with UPI").assertExists()
        // EVERY BUTTON AT THE FOOT (owner, 2026-12-10: "user guide aur Telegram
        // ... donation ke niche ... copyright ke just upar"): the Telegram / user
        // guide pair below the Donate button, the copyright below them, last.
        val donate = rule.onNodeWithContentDescription("Donate with UPI").getUnclippedBoundsInRoot()
        val copyright = rule.onNodeWithText("Copyright © 2026 Sachin Baria. All rights reserved.").getUnclippedBoundsInRoot()
        for (name in listOf("Join our Telegram channel: @visionhacks", "Read user guide")) {
            val button = rule.onNodeWithContentDescription(name).getUnclippedBoundsInRoot()
            if (button.top < donate.bottom || button.bottom > copyright.top)
                throw AssertionError("'" + name + "' is not between the Donate button and the copyright")
        }
    }

    // THE USER GUIDE DIALOG (owner, 2026-10-14). It exists only after the tap,
    // so aboutScreen never draws it. Every paragraph of the owner's file is its
    // own Text and its four title lines are headings -- a heading lost is a
    // section a screen reader can no longer jump to, with nothing on screen to
    // show it. The dialog is its own window; tryPerformAccessibilityChecks
    // checks every compose root, so sweepSchemes covers it and the page behind.
    @Test
    fun aboutUserGuideDialogOpen() {
        themed { AboutScreen() }
        rule.enableAccessibilityChecks()
        rule.onNodeWithContentDescription("Read user guide").performScrollTo().performClick()
        rule.onNodeWithText("Hello user, welcome to Easy Voice!").assertExists()
        for (title in listOf("What is Easy Voice?", "Dual Languages Mode:", "Auto Language Mode:", "Mixed Mode (Widely Preferred):")) {
            rule.onNode(hasText(title).and(isHeading())).assertExists()
        }
        rule.onNode(hasText("Limitation:", substring = true).and(isHeading())).assertDoesNotExist()
        sweepSchemes()
    }

    @Test
    fun configurationTab() {
        check {
            ConfigurationScreen(
                labels = listOf("English (eng)", "Hindi (hin)", "Gujarati (guj)"),
                engines = listOf("com.google.android.tts", "com.google.android.tts", ""),
                onLanguage = { }, onDeleteConfiguration = { }, onDisable = { }
            )
        }
    }

    // The one screen with an empty state worth checking as well: with no engine
    // chosen the voice list collapses to an explanatory line, and that line has
    // to be reachable and readable too.
    @Test
    fun voiceSetup() {
        check { VoiceScreen(0, 3, { }) { null } }
    }

    // The per-language Invert TTS switch ON (it moved here from the Advanced
    // tab on 2026-10-06), so its checked state is measured too.
    @Test
    fun voiceSetupBackupOn() {
        EasyVoiceTtsService.backupLangs = setOf(LangStore.languages.firstOrNull()?.iso3 ?: "eng")
        check { VoiceScreen(0, 3, { }) { null } }
    }

    @Test
    fun languagesList() {
        check { LanguagesScreen() }
    }

    // ======================================================================
    //  THE FRONT DOOR
    //  MainScreen was the one screen with no test, and it is the first thing a
    //  blind user meets: the startup scan, then the tab strip and whichever page
    //  is selected. Both of its states are checked, because they share no views
    //  at all -- the scan state is a centred column with a live region, and the
    //  settled state is the app bar plus PrimaryTabRow plus a page.
    //
    //  appIcon is null on purpose. The real one is loaded from PackageManager,
    //  and its Image carries contentDescription = null because the app name is
    //  written beside it; passing null exercises the same branch without needing
    //  a bitmap, and the label under test is the Text, not the icon.
    // ======================================================================

    private fun mainScreen(scanning: Boolean, scanLine: String) = @androidx.compose.runtime.Composable {
        MainScreen(
            scanning = scanning,
            scanLine = scanLine,
            modeRefresh = 0,
            appIcon = null,
            onOpenModeSettings = { },
            onAddLanguage = { },
            onLanguage = { },
            onDeleteConfiguration = { },
            onDisableLanguage = { },
            requestNotificationPermission = { }
        )
    }

    @Test
    fun mainScreenScanning() {
        check(mainScreen(scanning = true, scanLine = "Checking your TTS engines"))
    }

    // THE SCAN SCREEN OFFERS NOTHING BUT THE SCAN (owner, 2026-09-17: "jab
    // language aur voice scan hota hai ... tab to koi tab vagaira kuchh nahin
    // aata to fir More option ka button kyon aata hai").
    //
    // The tab row and both FABs were already gated on `!scanning`; the overflow
    // menu was not, because the app bar held nothing but a title until the menu
    // was added to it. This asserts the whole set is absent TOGETHER, so the next
    // control added to that bar cannot quietly appear on the scan screen -- which
    // is exactly how this one got there.
    @Test
    fun mainScreenScanningOffersNothingElse() {
        themed(mainScreen(scanning = true, scanLine = "Checking your TTS engines"))
        rule.onNodeWithContentDescription("More options").assertDoesNotExist()
        rule.onNodeWithText("Modes").assertDoesNotExist()
    }

    @Test
    fun mainScreenSettled() {
        check(mainScreen(scanning = false, scanLine = ""))
    }

    // THE "MORE OPTIONS" MENU, OPEN (owner, 2026-09-17). mainScreenSettled
    // renders the app bar, so the three-dot button's own contrast and 48dp
    // target are already measured -- but the MENU it opens is a Popup in its
    // own window and nothing else in this suite draws it, exactly as
    // configurationRowMenuOpen exists for the other menu in the app.
    //
    // It is worth its own test for a reason beyond coverage: a DropdownMenu
    // draws on `surfaceContainer`, not on the page, so its two items are the
    // only text in MainScreen measured against a different background. The
    // click also proves the button is reachable BY ITS NAME in the merged tree,
    // which is the exact assertion that caught evControl wrapping an
    // interactive child in build 832.
    @Test
    fun mainScreenMoreOptionsMenuOpen() {
        themed(mainScreen(scanning = false, scanLine = ""))
        rule.enableAccessibilityChecks()
        rule.onNodeWithContentDescription("More options").performClick()
        // About and help is in the menu again (owner, 2026-12-08: "about and
        // help wala Jo aapane tab banaya tha vah fir se Mor option Mein Hi Dal
        // Do"), and it is no tab: its name is on the menu alone. Since
        // 2026-12-09 the menu holds nothing else but the TTS settings: the
        // donation is part of About, and Download voices is a tab -- so its name
        // is found once, on the tab, while the menu is open.
        rule.onNodeWithContentDescription("About and help").assertExists()
        rule.onNodeWithContentDescription("Text to speech settings").assertExists()
        rule.onNodeWithContentDescription("Donate").assertDoesNotExist()
        org.junit.Assert.assertEquals(1, rule.onAllNodesWithContentDescription("About and help").fetchSemanticsNodes().size)
        org.junit.Assert.assertEquals(1, rule.onAllNodesWithContentDescription("Download voices").fetchSemanticsNodes().size)
        sweepSchemes()
    }

    // EVERY TAB ON SCREEN, NO WORD BROKEN, ON EVERY WIDTH (owner, 2026-12-03,
    // when there were five: "screen per 5 tab completely dikhni chahie ... compose ka ...
    // Jo automatically size Tay ho sakti hai screen ke hisab se"). The same
    // main screen is laid out at the narrowest phone width still sold (320dp),
    // the common ones and the emulator's own, and at a larger font setting;
    // each time every tab must be on screen, and each label -- sized by
    // Compose's text auto-size -- must break only between words and never be
    // cut short. The labels are read in the UNMERGED tree, where a tab's
    // cleared label is still listed with its text layout.
    private val tabRowWidth = mutableStateOf(0)
    private val tabFontScale = mutableStateOf(1f)

    @Test
    fun mainScreenTabsFitEveryWidth() {
        themed {
            val density = androidx.compose.ui.platform.LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides
                    androidx.compose.ui.unit.Density(density.density, tabFontScale.value)
            ) {
                androidx.compose.foundation.layout.Box(
                    if (tabRowWidth.value > 0)
                        androidx.compose.ui.Modifier.width(tabRowWidth.value.dp)
                    else androidx.compose.ui.Modifier
                ) { mainScreen(scanning = false, scanLine = "")() }
            }
        }
        // The four main tabs (owner, 2026-12-09), and the Configuration tab's
        // own two at its top -- on screen once Configuration is selected, and
        // held to the same rule.
        val titles = listOf("Modes", "Configuration", "Download voices", "Advanced",
            "System voice configuration", "App voice configuration")
        val isTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        rule.onNode(hasContentDescription("Configuration").and(isTab)).performClick()
        val shapes = listOf(320 to 1f, 360 to 1f, 393 to 1f, 0 to 1f, 360 to 1.3f, 0 to 1.3f)
        for ((width, scale) in shapes) {
            tabRowWidth.value = width
            tabFontScale.value = scale
            rule.waitForIdle()
            val where = (if (width == 0) "the device's own width" else width.toString() + "dp") +
                ", font scale " + scale
            val chosen = ArrayList<String>()
            for (title in titles) {
                rule.onNode(hasContentDescription(title).and(isTab)).assertIsDisplayed()
                val label = rule.onNode(hasText(title).and(hasAnyAncestor(isTab)), useUnmergedTree = true)
                    .fetchSemanticsNode()
                val layouts = ArrayList<TextLayoutResult>()
                val laidOut = label.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts) == true
                if (!laidOut || layouts.size != 1) {
                    throw AssertionError("'" + title + "' gave no text layout at " + where)
                }
                val layout = layouts[0]
                // THE SIZE THE FIT PICKED, NOT THE SIZE THE TEST ASKED FOR (2026-12-27, build #1298). This line
                // used to record `layoutInput.style.fontSize`, which is the style handed to Text - the CEILING the
                // auto-size is allowed to use, not the size it chose. Build 1298 printed 14.0sp for all six labels at
                // all six shapes, and that cannot be true: at 320dp a tab gives 72dp of text width, "Configuration"
                // at 14sp needs roughly 85-90dp on one line, and mainScreenTabsFitEveryWidth passes at 320dp - so the
                // label that fit was not laid out at 14sp. Six identical values across six widths is the signature
                // of reading the request instead of the result.
                //
                // WHAT REPLACES IT is measured off the paragraph the app actually laid out, and the PX figures are
                // the direct answer to the question this item asks: if the phone's font scale reached nothing, the
                // same label at the same width would measure the same in PIXELS at 1.0x and at 1.3x; if it reaches
                // the label, they scale with it. Compare px, or sp x fontScale - never raw sp, where a smaller
                // number at 1.3x is the SAME physical label and reads as a regression.
                val lines = layout.lineCount.coerceAtLeast(1)
                val pxPerLine = layout.size.height.toFloat() / lines
                // THE WIDTH OF THE FIRST LINE, FROM TWO MEMBERS THAT ARE ON THE LAYOUT (2026-12-27, App compiles
                // #52124410709: "Unresolved reference 'getLineWidth' on receiver of type 'TextLayoutResult'"). The
                // compiler is the evidence here: getLineEnd, getLineTop, getLineBottom and getLineBaseline are all on
                // TextLayoutResult and all compiled, and getLineWidth is not one of them. Right minus left is the same
                // number by definition and uses the two members beside the ones the compiler just accepted.
                val lineWidth = layout.getLineRight(0) - layout.getLineLeft(0)
                val maxWidth = layout.layoutInput.constraints.maxWidth.toFloat()
                // The longest word at the size that was picked: the width the auto-size's own fit test compares
                // against the line (WholeWordsAutoSize.fits requires minIntrinsicWidth <= maxWidth).
                val longestWord = layout.multiParagraph.intrinsics.minIntrinsicWidth
                // NO DERIVED sp COLUMN, DELIBERATELY (2026-12-27, build #1300). The first version divided the line
                // box by the style's lineHeight:fontSize ratio and printed a size in sp. It was wrong in a way that
                // reads as a fact: it printed 14.13sp for all six labels at 1.0x, INCLUDING Configuration, which was
                // width-bound at 208 of its 214px and therefore cannot have been picked at the ceiling. It tracks the
                // style's own line box (53px at 1.0x, 71px at 1.3x - 14sp carried through the line height), not the
                // size the fit chose, and its small spread at 1.3x was line-height rounding rather than six different
                // sizes. A column that reads the same for a width-bound label and a free one will mislead the next
                // reader exactly as it misled this one, so it is gone rather than annotated.
                //
                // WHAT REPLACES IT IS NOTHING, ON PURPOSE. The px columns answer the question and cannot be wrong
                // about what they measured: a label whose `word=` grows with the font scale is one the setting
                // reaches, and one whose `word=` stays put is one it does not. The picked size itself is not exposed
                // on TextLayoutResult - layoutInput.style.fontSize is the ceiling, which is the mistake this whole
                // item started with - and guessing at another member on another type is what cost two red builds
                // tonight. If the size is ever wanted here, it comes from the app's own WholeWordsAutoSize, recorded
                // by the app, not re-derived by the test.
                chosen.add(title + " line=" + pxPerLine.toInt() + "px/" + lines + "L" +
                    " w=" + lineWidth.toInt() + "/" + maxWidth.toInt() + "px word=" + longestWord.toInt() + "px")
                for (line in 0 until layout.lineCount - 1) {
                    val end = layout.getLineEnd(line)
                    if (end in 1 until title.length && !title[end - 1].isWhitespace()) {
                        throw AssertionError("'" + title + "' is broken inside a word at " + where + ": '" +
                            title.substring(0, end) + "' / '" + title.substring(end) + "'")
                    }
                }
                if (layout.lineCount > 0 && layout.isLineEllipsized(layout.lineCount - 1)) {
                    throw AssertionError("'" + title + "' is cut short at " + where)
                }
            }
            // THE SIZE ACTUALLY PICKED, RECORDED RATHER THAN ASSERTED (2026-12-27). The item this test was written for
            // is about a label that can shrink below what is readable, and nothing in the tree has ever measured the
            // size the auto-size lands on: this test proves the label is WHOLE and not ellipsized, which a 7sp label
            // passes exactly as easily as a 14sp one. So the size goes into the run's output at every shape, and the
            // question that decides the item - does the person's own font scale reach these labels at all - becomes a
            // comparison of two figures instead of an argument. Nothing here asserts: a number first, a rule after.
            // The density and the scale the layout was ACTUALLY made under, printed once per shape: it is the
            // evidence that the harness's font-scale override reached the label at all, which is half of this
            // item's question and was never recorded.
            val d0 = rule.onNode(hasText(titles[0]).and(hasAnyAncestor(isTab)), useUnmergedTree = true)
                .fetchSemanticsNode()
            var densityLine = ""
            val l0 = ArrayList<TextLayoutResult>()
            if (d0.config[SemanticsActions.GetTextLayoutResult].action?.invoke(l0) == true && l0.size == 1) {
                val dd = l0[0].layoutInput.density
                densityLine = " [density " + String.format(java.util.Locale.US, "%.2f", dd.density) +
                    ", fontScale " + String.format(java.util.Locale.US, "%.2f", dd.fontScale) +
                    // The ceiling the auto-size was allowed, kept as the CEILING and nothing else - the one thing
                    // layoutInput.style is good for. The floor is WholeWordsAutoSize's own 6sp.
                    ", ceiling " + l0[0].layoutInput.style.fontSize.value + "sp]"
            }
            // UNDER THE APP'S OWN TAG, WITH THE PREFIX KEPT (2026-12-27). Invariant #14 allows exactly one tag in this
            // tree, EasyVoiceLogger.TAG (or AutoTTS's "TTS"), and the app now prints its picked sizes under that same
            // tag with an "EVTABS" prefix in the message. Two tags existing so a workflow could filter one of them was
            // the alternative; one tag and a grep is easier to keep true.
            android.util.Log.i(EasyVoiceLogger.TAG,
                "EVTABS tab label sizes at " + where + densityLine + ": " + chosen.joinToString(", "))
        }
    }

    // THE DOWNLOAD VOICES TAB (owner, 2026-12-09: "download voiceis wala uska
    // alag se tab rakhiye"): its two buttons on the main screen, and no floating
    // button of another tab with them.
    @Test
    fun mainScreenDownloadVoicesTab() {
        themed { mainScreen(scanning = false, scanLine = "")() }
        rule.enableAccessibilityChecks()
        rule.onNodeWithContentDescription("Download voices").performClick()
        rule.onNodeWithContentDescription("Piper voices").assertExists()
        rule.onNodeWithContentDescription("Downloaded voices").assertExists()
        rule.onNodeWithContentDescription("Add language").assertDoesNotExist()
        rule.onNodeWithContentDescription("Add app").assertDoesNotExist()
        sweepSchemes()
    }

    // A SWIPE MOVES BETWEEN THE FOUR MAIN TABS ONLY (owner, 2026-12-10:
    // "configuration Mein Jaate Hain FIR Jo donon system voice Mein bich mein jo
    // swiping Hoti Hai vah swiping nahin rakhni hai"): from Modes a swipe
    // leftwards goes to Configuration, Download voices, Advanced, and back the
    // same way. Configuration's own two tabs are chosen on their own row, a
    // swipe never moves between them, and the one last chosen is the one a
    // swipe into Configuration shows again.
    @Test
    fun mainScreenSwipeFollowsTheTabs() {
        themed { mainScreen(scanning = false, scanLine = "")() }
        val isTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        val pane = rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.PaneTitle))
        fun on(main: String, sub: String?) {
            rule.waitForIdle()
            rule.onNode(hasContentDescription(main).and(isTab)).assertIsSelected()
            if (sub != null) rule.onNode(hasContentDescription(sub).and(isTab)).assertIsSelected()
        }
        on("Modes", null)
        for ((main, sub) in listOf("Configuration" to "System voice configuration",
                "Download voices" to null, "Advanced" to null)) {
            pane.performTouchInput { swipeLeft() }
            on(main, sub)
        }
        for ((main, sub) in listOf("Download voices" to null,
                "Configuration" to "System voice configuration", "Modes" to null)) {
            pane.performTouchInput { swipeRight() }
            on(main, sub)
        }
        // The second of Configuration's own tabs, chosen on its row, is kept
        // through a swipe out and back.
        pane.performTouchInput { swipeLeft() }
        rule.onNode(hasContentDescription("App voice configuration").and(isTab)).performClick()
        on("Configuration", "App voice configuration")
        pane.performTouchInput { swipeLeft() }
        on("Download voices", null)
        pane.performTouchInput { swipeRight() }
        on("Configuration", "App voice configuration")
        pane.performTouchInput { swipeRight() }
        on("Modes", null)
    }

    // THE MODE SETTINGS FAB FOLLOWS THE SELECTED MODE (owner, 2026-09-09).
    // Page 0 draws it and mainScreenSettled starts there, so ATF already
    // measures its contrast and touch target. What that cannot see is the
    // WIRING: the radio writes the mode straight to the store without bumping
    // modeRefresh, so MainScreen only learns about it through onModeChanged.
    // Drop that callback and the button silently keeps opening the settings of
    // the mode you left -- a failure with nothing visible about it.
    // TWO MODES, BOTH DIRECTIONS (2026-12-30). This used to go mix -> dual; dual and
    // multilingual were deleted on 2026-12-30 (owner, through main), so the second mode
    // is AUTO. Auto is the only other mode that can be picked here: google is not drawn
    // as a row at all (ModesScreen's HIDDEN_MODES), so a click on it cannot be injected.
    // The seed is mix, so the name starts as "Mixed mode settings"; picking "Auto language
    // detect" must change it to "Auto language detect settings", and picking "Mixed mode"
    // again must change it back. One direction alone would pass on a FAB that simply
    // never updates after the first change, which is the failure this test exists for.
    @Test
    fun mainScreenModeSettingsFabFollowsMode() {
        themed { mainScreen(scanning = false, scanLine = "")() }
        rule.enableAccessibilityChecks()
        rule.onNodeWithContentDescription("Mixed mode settings").assertExists()
        rule.onNodeWithContentDescription("Auto language detect").performClick()
        rule.onNodeWithContentDescription("Auto language detect settings").assertExists()
        rule.onNodeWithContentDescription("Mixed mode").performClick()
        rule.onNodeWithContentDescription("Mixed mode settings").assertExists()
        sweepSchemes()
    }

    // ======================================================================
    //  THE POPUPS
    //  Everything above renders one composition and checks what is on screen,
    //  which means a menu that has not been opened is never looked at. That was
    //  the whole of the gap: the language dropdown -- the control a blind user
    //  spends the longest in, because it can hold every language an engine
    //  speaks -- the per-language overflow menu, and the required-engines
    //  dialog were all unchecked.
    //
    //  A popup lives in its OWN view, so onRoot().tryPerformAccessibilityChecks()
    //  would not reach it. What does reach it is that enableAccessibilityChecks
    //  runs the checks before every action performed through the test API: the
    //  click that opens the menu checks the screen behind it, and a click on
    //  something INSIDE the open menu checks the menu's own view.
    // ======================================================================

    // THE SECONDARY-LANGUAGE DROPDOWN IS GONE WITH DUAL (owner, 2026-12-30, through main), and this test went with it
    // rather than being repointed: its whole subject was that one control, and no surviving mode draws it. The same
    // widget is still exercised through mix by specificLanguageDropdownOpen below, and the two-dropdown screen by
    // mixedModeSettings. What is lost is the W3C collapsed/expanded/selected state sweep on a LANGUAGE dropdown, which
    // no test performs any more - said here so the gap is on the record rather than hidden by a green run.

    // Mode 3 is a screen STATE nothing else covers: choosing "Specific language"
    // for numbers reveals a second dropdown, and with all three set it reveals
    // three. None of the mode-settings tests above ever renders them, because
    // the seed leaves every mode int at 0. Rendered through mix, a mode that still
    // draws ReadingSettings; it was dual until dual was deleted (2026-12-30).
    @Test
    fun specificLanguageDropdownOpen() {
        EasyVoiceTtsService.numberModeInt = 3
        EasyVoiceTtsService.punctuationModeInt = 3
        EasyVoiceTtsService.emojiModeInt = 3
        themed { ModeSettingsScreen("mix") }
        rule.enableAccessibilityChecks()
        rule.onNodeWithContentDescription("Specific language for reading numbers, English (eng)")
            .performClick()
        rule.onNodeWithContentDescription("Hindi (hin)").performClick()
        sweepSchemes()
    }

    @Test
    fun configurationRowMenuOpen() {
        themed {
            ConfigurationScreen(
                labels = listOf("English (eng)", "Hindi (hin)"),
                engines = listOf("com.google.android.tts", ""),
                onLanguage = { }, onDeleteConfiguration = { }, onDisable = { }
            )
        }
        rule.enableAccessibilityChecks()
        rule.onNodeWithContentDescription("More actions for English (eng)").performClick()
        rule.onNodeWithContentDescription("Disable language").performClick()
        sweepSchemes()
    }

    // The menu left OPEN, so its items are what ATF measures, including
    // "Download voice data" when the emulator's engine has an
    // INSTALL_TTS_DATA screen. Whether it is offered must agree with the
    // package manager, in both directions.
    @Test
    fun configurationRowMenuShowsVoiceData() {
        val pkg = "com.google.android.tts"
        val ctx = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val hasInstaller = ctx.packageManager.resolveActivity(
            android.content.Intent(android.speech.tts.TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA).setPackage(pkg), 0) != null
        themed {
            ConfigurationScreen(
                labels = listOf("English (eng)"),
                engines = listOf(pkg),
                onLanguage = { }, onDeleteConfiguration = { }, onDisable = { }
            )
        }
        rule.enableAccessibilityChecks()
        rule.onNodeWithContentDescription("More actions for English (eng)").performClick()
        val shown = rule.onAllNodesWithContentDescription("Download voice data").fetchSemanticsNodes().isNotEmpty()
        org.junit.Assert.assertEquals("Download voice data offered", hasInstaller, shown)
        sweepSchemes()
    }

    // ======================================================================
    //  THE STATES, not just the screens
    //  Everything above renders each screen ONCE, in whatever state its seeded
    //  statics put it in. That checks the screen but not the app: a control
    //  that only exists after a tap, a switch's other position, an empty list
    //  and a mode's alternative branch are all views a blind user really meets
    //  and none of them was ever rendered here.
    //
    //  Each test below exists because it puts a DIFFERENT view on screen, and
    //  says which one.
    // ======================================================================

    // THE "ADD LANGUAGE" BUTTON HAD NEVER BEEN CHECKED. It is MainScreen's
    // floating action button and it is drawn only when `currentPage == 1`
    // (`!scanning && currentPage == 1 && showAddLanguage`), while
    // mainScreenSettled starts on page 0 -- so no test had ever put it on
    // screen. That matters here more than most: this exact control shipped
    // invisible once, because Material3 fills an ExtendedFloatingActionButton
    // with `primaryContainer`, which is 1.28:1 on this background, and it took
    // a device to notice. Contrast is precisely what this framework measures.
    @Test
    fun mainScreenAddLanguageButton() {
        themed { mainScreen(scanning = false, scanLine = "")() }
        rule.enableAccessibilityChecks()
        // Moving to Configuration is what draws the button; the click itself
        // also puts page 0 through the checks.
        // The tab's name is the title ALONE since 2026-09-09 -- the ", 2 of 3"
        // it used to carry doubled the position the delegate already derives
        // from PrimaryTabRow's selectableGroup.
        // Since 2026-12-09 the languages are Configuration's first tab.
        rule.onNodeWithContentDescription("Configuration").performClick()
        rule.onNodeWithContentDescription("System voice configuration").performClick()
        // Acting on the button is what puts the page that CONTAINS it through
        // them.
        rule.onNodeWithContentDescription("Add language").performClick()
        sweepSchemes()
    }

    // Every switch in its other position, and the Group size dropdown ENABLED.
    // A Material switch draws different colours checked and unchecked -- this
    // palette states four of them by hand (checked thumb #00325A on a #82C7FF
    // track, unchecked #4FD8EB on #2A2D31) and all four ratios in CLAUDE.md
    // were computed with a calculator, never measured on a real screen. The
    // seeded run only ever showed the unchecked half.
    @Test
    fun advancedTabEverythingOn() {
        // The strip switch is still rendered and is turned on here (2026-12-30). The force switch is gone, so this test
        // renders ONE fewer switch than it did - a real loss of rendered coverage on the Advanced tab, named rather than
        // left to be discovered as a smaller screen.
        EasyVoiceTtsService.stripAudioAttrFlag = true
        EasyVoiceTtsService.showNotificationFlag = true
        EasyVoiceTtsService.disableAdvancedFlag = true
        EasyVoiceTtsService.quickCharacterFlag = true
        EasyVoiceTtsService.punctuationInFlowFlag = true
        EasyVoiceTtsService.smartNumberFlag = true
        EasyVoiceTtsService.smartNumberGroupSize = 3
        check { AdvancedScreen(0, { }) }
    }

    // The one DISABLED control on that tab: "Read punctuation in flow with
    // text" is greyed out exactly when the punctuation mode is "Specific
    // language" (mode 3), mirroring c3.k:833-843. A disabled control is exempt
    // from the contrast floor but not from having a name or a 48dp target, and
    // that state had never been rendered.
    // A switch must CHANGE its state description when it is toggled (owner, 2026-10-07:
    // TalkBack on a Samsung phone said nothing on switch on/off). Compose UI 1.11+ reports a
    // toggle only through CONTENT_CHANGE_TYPE_CHECKED, an API 36 flag that Android 15 and
    // older TalkBack builds drop; a StateDescription change is reported through
    // CONTENT_CHANGE_TYPE_STATE_DESCRIPTION, which every TalkBack speaks. So the state
    // description is what has to move, and this asserts that it does.
    @Test
    fun switchStateDescriptionChangesOnToggle() {
        // THE SWITCH THIS TEST TOGGLES (2026-12-30): it was "Keep alive" until that switch was deleted with its
        // mechanism. This one is rendered unconditionally, so the rule it asserts - a toggle moves the state
        // description, which every TalkBack speaks - is still covered.
        EasyVoiceTtsService.disableAdvancedFlag = false
        check { AdvancedScreen(0, { }) }
        val label = "Disable advanced language detection"
        fun state() = rule.onNodeWithContentDescription(label).fetchSemanticsNode()
            .config.getOrNull(SemanticsProperties.StateDescription)
        val before = state()
        rule.onNodeWithContentDescription(label).performClick()
        rule.waitForIdle()
        val after = state()
        org.junit.Assert.assertNotNull("a switch carries no state description", before)
        org.junit.Assert.assertNotNull("a switch carries no state description", after)
        org.junit.Assert.assertNotEquals("toggling did not change the state description", before, after)
        EasyVoiceTtsService.disableAdvancedFlag = false
    }

    @Test
    fun advancedTabPunctuationLocked() {
        EasyVoiceTtsService.punctuationModeInt = 3
        check { AdvancedScreen(0, { }) }
    }

    // The filter ON. A selected FilterChip is drawn with
    // `secondaryContainer` as its whole boundary -- `FlatSelectedOutlineWidth`
    // is 0.dp and `selectedBorderColor` is Transparent -- so the fill is the
    // only thing separating it from the page. That value was changed to
    // #42707F for a hand-computed 3.44:1, which is close enough to the 3.0
    // floor to be worth a real measurement.
    @Test
    fun languagesListFiltered() {
        themed { LanguagesScreen() }
        rule.enableAccessibilityChecks()
        rule.onNodeWithContentDescription("My languages").performClick()
        rule.onNodeWithContentDescription("My languages").performClick()
        sweepSchemes()
    }

    // The CLEAR button inside the search field, which exists only once
    // something has been typed -- "only offered once there is something to
    // clear, so it is not a dead stop for a screen reader on an empty field".
    // Nothing had ever typed, so nothing had ever seen it.
    @Test
    fun languagesListSearching() {
        themed { LanguagesScreen() }
        rule.enableAccessibilityChecks()
        rule.onNode(hasSetTextAction()).performTextInput("Hin")
        // Clicking the clear button checks the screen while it is on it.
        rule.onNodeWithContentDescription("Clear search").performClick()
        sweepSchemes()
    }

    // The OTHER half of LanguagesScreen. Until 2026-12-30 "dual" and "none" replaced
    // the whole list with one explanatory line; both modes are deleted, so that
    // line is gone from the app and this comment now covers only the list itself --
    // if it is unreadable there is nothing else to fall back on.
    // The Languages list has TWO layouts and only one of them could ever run
    // on a given device, so one of the two has always gone unchecked. Both are
    // stated here, and each asserts the branch it got rather than trusting the
    // emulator image.
    //
    // Grouped is the one with the accessibility machinery in it: two
    // SectionHeaders live INSIDE the LazyColumn, which is the one thing this
    // project's own rule forbids, and it is allowed here only because the list
    // overrides `collectionInfo` with the real row count and each row carries a
    // `collectionItemInfo` index that runs continuously ACROSS both groups. If
    // any of that is wrong, a reader counts the headings as rows and every
    // announced position is off. Nothing had ever rendered it under ATF.
    @Test
    fun languagesListGrouped() {
        check { LanguagesScreen() }
        rule.onNodeWithText("United States languages").assertExists()
        rule.onNodeWithText("All languages").assertExists()
    }

    // No country means no region to group by, so the flat list renders. This is
    // a real device state, not a contrivance: a user whose language is set
    // without a region gets it.
    @Test
    fun languagesListUngrouped() {
        Locale.setDefault(localeOf("en"))
        check { LanguagesScreen() }
        rule.onNodeWithText("All languages").assertDoesNotExist()
    }

    // A search that matches nothing. The list is empty and this one line is the
    // only thing on the screen below the controls -- it exists precisely so a
    // blind user can tell an empty result from a frozen screen, which makes it
    // the last place an unchecked label should be sitting.
    @Test
    fun languagesListNoMatch() {
        themed { LanguagesScreen() }
        rule.enableAccessibilityChecks()
        rule.onNode(hasSetTextAction()).performTextInput("zzzz")
        rule.onNodeWithText("No languages match your search.").assertExists()
        sweepSchemes()
    }

    // The SAME empty list under the "My languages" filter says something else,
    // and that second string had no way of being rendered by any test: in mix
    // mode the required languages are always ticked, so the filter alone can
    // never empty the list. Filter plus a search that matches nothing can.
    @Test
    fun languagesListFilteredNoMatch() {
        themed { LanguagesScreen() }
        rule.enableAccessibilityChecks()
        rule.onNodeWithContentDescription("My languages").performClick()
        rule.onNode(hasSetTextAction()).performTextInput("zzzz")
        rule.onNodeWithText("No languages are selected yet.").assertExists()
        sweepSchemes()
    }

    @Test
    fun languagesListNotAvailable() {
        EasyVoiceTtsService.modeInt = 1
        check { LanguagesScreen() }
    }

    // Configuration with nothing configured yet. This is what a user sees on a
    // first run before picking any language, so it is the first thing the
    // screen ever says to them.
    @Test
    fun configurationTabEmpty() {
        check {
            ConfigurationScreen(
                labels = emptyList(), engines = emptyList(),
                onLanguage = { }, onDeleteConfiguration = { }, onDisable = { }
            )
        }
    }

    // A language the scan found no voice for. VoiceRows.load filters
    // lastScanVoices by iso3, so an entry with no match collapses the screen to
    // the explanatory line and hides Test, the three sliders and Default --
    // "never leave the screen with nothing to perceive" is the rule, and this
    // is the branch that has to honour it.
    @Test
    fun voiceSetupNoVoices() {
        synchronized(LangStore.languages) {
            LangStore.languages.add(entry("Marathi", "mar", "mr_IN"))
        }
        check { VoiceScreen(3, 4, { }) { null } }
    }

    // And the branch above that one: no entry at all at that index, which is
    // what a mode with no voice settings produces.
    @Test
    fun voiceSetupNoLanguage() {
        check { VoiceScreen(99, 1, { }) { null } }
    }

    // ======================================================================
    //  PER-APP VOICE (owner, 2026-11-10): its tab, its two tick lists and
    //  its two screens, each in the states it can show. The packages are not
    //  installed on the emulator, so the apps are named by their packages --
    //  exactly what the screens show for an app that has been uninstalled.
    // ======================================================================
    private fun seedApps() {
        val hindi = LangStore.AppLangVoice("hin").also { it.enginePkg = "com.google.android.tts"; it.localeTag = "hi_IN" }
        val english = LangStore.AppLangVoice("eng")
        EasyVoiceTtsService.perAppSetups = linkedMapOf(
            "com.example.chat" to LangStore.AppSetup("com.example.chat", listOf(hindi, english)),
            "com.example.mail" to LangStore.AppSetup("com.example.mail", emptyList())
        )
    }

    // The switch on and usage access not granted (an emulator never has it):
    // the tab turns the switch off when it is shown (2026-11-19: the switch asks
    // for usage access itself, there is no separate button) and says why.
    @Test
    fun perAppTab() {
        seedApps()
        EasyVoiceTtsService.perAppVoiceFlag = true
        check { PerAppScreen(0) { } }
        org.junit.Assert.assertFalse("the switch stayed on without usage access", EasyVoiceTtsService.perAppVoiceFlag)
    }

    @Test
    fun perAppTabEmpty() {
        check { PerAppScreen(0) { } }
    }

    // An app row's More actions: Delete configuration and Remove app, on the
    // menu's own surface.
    @Test
    fun perAppRowMenuOpen() {
        seedApps()
        themed { PerAppScreen(0) { } }
        rule.enableAccessibilityChecks()
        rule.onNodeWithContentDescription("More actions for com.example.chat").performClick()
        sweepSchemes()
    }

    // The tab's Add app button exists only on that tab.
    @Test
    fun mainScreenAddAppButton() {
        themed { mainScreen(scanning = false, scanLine = "")() }
        rule.enableAccessibilityChecks()
        rule.onNodeWithContentDescription("Configuration").performClick()
        rule.onNodeWithContentDescription("App voice configuration").performClick()
        rule.onNodeWithContentDescription("Add app").performClick()
        sweepSchemes()
    }

    // Every launchable app on the emulator, as a tick list.
    @Test
    fun appsList() {
        // The list is read off the main thread (2026-11-11); the checks run on
        // the list itself, once its "reading" line has gone.
        themed { AppsScreen() }
        val reading = rule.activity.getString(R.string.loading_apps)
        rule.waitUntil(10_000) { rule.onAllNodesWithText(reading).fetchSemanticsNodes().isEmpty() }
        rule.enableAccessibilityChecks()
        sweepSchemes()
    }

    @Test
    fun appConfigScreen() {
        seedApps()
        check { AppConfigScreen("com.example.chat", "com.example.chat", 0) }
    }

    @Test
    fun appConfigScreenEmpty() {
        seedApps()
        check { AppConfigScreen("com.example.mail", "com.example.mail", 0) }
    }

    // The app's Add language is the main Add language screen (every language),
    // ticked with the app's own languages (owner, second pass the same day).
    @Test
    fun appLanguagesList() {
        seedApps()
        check { LanguagesScreen("com.example.chat", "com.example.chat") }
        rule.onNodeWithText("com.example.chat languages").assertExists()
    }

    // THE DUAL VARIANT IS GONE WITH THE MODE (2026-12-30): it rendered the app's language
    // list in dual mode, where the screen used to say the list is not used, and dual was
    // deleted with multilingual on 2026-12-30 (owner, through main). Every surviving mode
    // draws the same list for an app, which appLanguagesList above already covers; keeping
    // this test would have meant asserting a mode the app cannot enter.

    // The app's voice for a language is the main voice screen with every
    // option: the voice, variant, Test, the sliders, Default, Invert TTS,
    // Dedicated engines, Previous/Next.
    @Test
    fun appVoiceSetup() {
        seedApps()
        check { VoiceScreen(0, 2, { }, appPkg = "com.example.chat", appName = "com.example.chat") { null } }
        rule.onNodeWithContentDescription("Invert TTS").assertExists()
    }

    // A language with no voice of the app's own: "*Disabled" chosen and the
    // main screen's own line in place of the controls.
    @Test
    fun appVoiceSetupNoVoice() {
        seedApps()
        check { VoiceScreen(1, 2, { }, appPkg = "com.example.chat", appName = "com.example.chat") { null } }
    }

    // THE DOWNLOAD PIPER VOICES SCREEN (owner, 2026-11-25), in each of its
    // states: the list loading, the list failed (its Try again button), the
    // chooser with a voice on the phone (Delete and the "Downloaded" line), and
    // a download running (Cancel and the progress line). A catalog of two
    // voices in rhasspy's own voices.json shape stands in for the network.
    private val piperCatalog: List<PiperVoices.Voice> by lazy {
        fun entry(key: String, name: String, quality: String, code: String, family: String, english: String, country: String) = """
            "$key": {"key": "$key", "name": "$name", "quality": "$quality", "num_speakers": 1,
              "language": {"code": "$code", "family": "$family", "region": "${code.substringAfter('_')}",
                "name_native": "$english", "name_english": "$english", "country_english": "$country"},
              "files": {"$family/$code/$name/$quality/$key.onnx": {"size_bytes": 63000000, "md5_digest": ""},
                        "$family/$code/$name/$quality/$key.onnx.json": {"size_bytes": 5000, "md5_digest": ""}}}"""
        PiperVoices.parseCatalog("{" +
            entry("en_US-kathleen-low", "kathleen", "low", "en_US", "en", "English", "United States") + "," +
            entry("hi_IN-rohan-medium", "rohan", "medium", "hi_IN", "hi", "Hindi", "India") + "}")
    }
    private fun piperScreen(catalog: List<PiperVoices.Voice>?, failed: Boolean = false, installed: Set<String> = emptySet(),
                            downloads: Map<String, PiperVoices.Progress> = emptyMap(), failures: Map<String, Int> = emptyMap()) {
        check {
            PiperVoicesScreen(catalog, failed, installed, downloads, failures, null,
                onRetry = { }, onPreview = { _, _ -> }, onDownload = { }, onCancel = { }, onDelete = { })
        }
    }

    @Test
    fun piperVoicesLoading() {
        piperScreen(null)
    }

    @Test
    fun piperVoicesListFailed() {
        piperScreen(null, failed = true)
        rule.onNodeWithContentDescription("Try again").assertExists()
    }

    @Test
    fun piperVoicesDownloaded() {
        piperScreen(piperCatalog, installed = setOf("en_US-kathleen-low"))
        rule.onNodeWithContentDescription("Preview").assertExists()
        rule.onNodeWithContentDescription("Delete").assertExists()
    }

    @Test
    fun piperVoicesDownloading() {
        piperScreen(piperCatalog, downloads = mapOf("en_US-kathleen-low" to PiperVoices.Progress(50, 100)))
        rule.onNodeWithContentDescription("Cancel download").assertExists()
        rule.onNodeWithText("Downloading: " + java.text.NumberFormat.getPercentInstance().format(0.5)).assertExists()
    }

    // Every byte is on the phone and the voice is being made ready to speak (its
    // open check, and eSpeak NG's dictionaries compiled on a phone that never had
    // them, 2026-12-16): the line says so, not "100%", and Cancel stays.
    @Test
    fun piperVoicesPreparing() {
        piperScreen(piperCatalog, downloads = mapOf("en_US-kathleen-low" to PiperVoices.Progress(100, 100, preparing = true)))
        rule.onNodeWithContentDescription("Cancel download").assertExists()
        rule.onNodeWithText("Preparing the voice").assertExists()
    }

    @Test
    fun piperVoicesSetupFailed() {
        piperScreen(piperCatalog, failures = mapOf("en_US-kathleen-low" to R.string.piper_failed_setup))
        rule.onNodeWithContentDescription("Download").assertExists()
        rule.onNodeWithText("Easy Voice could not set up the speech data this voice needs, so it was not installed. " +
            "Check that the phone has free storage and try again.").assertExists()
    }

    // THE DOWNLOAD VOICES SCREEN (owner, 2026-11-25; Downloaded voices came on
    // 2026-12-02; since 2026-12-03 Piper's voices alone -- Ninada and MMS stood
    // beside them until 2026-12-02): its two buttons, each with its sentence, and
    // no button of a removed engine.
    @Test
    fun downloadVoicesScreen() {
        check { DownloadVoicesScreen(onPiper = { }, onDownloaded = { }) }
        rule.onNodeWithContentDescription("Piper voices").assertExists()
        rule.onNodeWithContentDescription("Downloaded voices").assertExists()
        rule.onNodeWithContentDescription("Ninada voices").assertDoesNotExist()
        rule.onNodeWithContentDescription("MMS voices by Meta").assertDoesNotExist()
    }

    // THE DOWNLOADED VOICES SCREEN (owner, 2026-12-02: "uski Ek vaisi list honi
    // chahie ... Jahan se Ham voice isko delete Kar Paye"): every voice on the
    // phone under Piper's heading, each Delete button named for its voice
    // (several share the word, so DuplicateSpeakableTextCheck would otherwise
    // flag them); the empty list; the list still being read.
    @Test
    fun downloadedVoicesScreen() {
        check {
            DownloadedVoicesScreen(
                piper = listOf(
                    DownloadedVoiceRow("hi_IN-rohan-medium", "Hindi, India, rohan, Medium", "61 MB on the phone, Used for Hindi"),
                    DownloadedVoiceRow("en_US-kathleen-low", "English, United States, kathleen, Low", "20 MB on the phone")
                ),
                onDelete = { }
            )
        }
        rule.onNodeWithContentDescription("Delete Hindi, India, rohan, Medium").assertExists()
        rule.onNodeWithContentDescription("Delete English, United States, kathleen, Low").assertExists()
    }

    @Test
    fun downloadedVoicesEmpty() {
        check { DownloadedVoicesScreen(piper = emptyList(), onDelete = { }) }
        rule.onNodeWithText("No voices are downloaded yet. Download them from Piper voices.").assertExists()
    }

    @Test
    fun downloadedVoicesLoading() {
        check { DownloadedVoicesScreen(piper = null, onDelete = { }) }
    }

    // THE SCREEN OPENS ON A DOWNLOADED VOICE (owner, 2026-12-02): Hindi's voice
    // is on the phone and Hindi comes after English in the list -- the dropdowns
    // move to it, so its Delete button is in front without one being touched.
    @Test
    fun piperVoicesOpensOnDownloaded() {
        piperScreen(piperCatalog, installed = setOf("hi_IN-rohan-medium"))
        rule.onNodeWithContentDescription("Delete").assertExists()
    }
}
