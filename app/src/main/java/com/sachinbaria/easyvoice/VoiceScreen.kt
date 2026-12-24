package com.sachinbaria.easyvoice
import com.sachinbaria.easyvoice.trace.Trace
import android.speech.tts.TextToSpeech
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.CollectionItemInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.collectionItemInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.roundToInt

// Material's own exposed dropdown menu, with an OutlinedButton as the anchor.
//
// This WAS a hand-wired OutlinedButton plus a DropdownMenu, with the role, the
// expanded state and the click all written here. The owner asked for the library
// component instead (2026-09-03: "properly library ke through hi karvaiye ...
// apne haath se kuchh bhi nahin"), and they were right -- see the block at the
// call to ExposedDropdownMenuBox for the list of things it now owns.
//
// NO LazyColumn in here, and it must not come back. A DropdownMenu sizes itself
// to its widest item, which means it asks its content for an INTRINSIC width,
// and a lazy list is a SubcomposeLayout that cannot answer that:
//
//   IllegalStateException: Asking for intrinsic measurements of SubcomposeLayout
//   layouts is not supported... such as lazy lists, BoxWithConstraints, TabRow
//
// The exception suggests "adding a size modifier ... to fast return the queried
// intrinsic measurement", and that was tried -- width(280.dp) on the list -- and
// the app still crashed in the same place. The menu's measurement is not
// something a size modifier on the child can satisfy here, so the lazy list is
// out. A crash is worse than a verbose announcement, and this arrangement is
// the one that ran for many builds.
//
// The long-list announcement problem is therefore still open and is being
// solved elsewhere, not by nesting a lazy list in a menu.
// OptIn is REQUIRED and its absence is what broke build 827. androidx-main has
// dropped @ExperimentalMaterial3Api from ExposedDropdownMenuBox, menuAnchor and
// ExposedDropdownMenu, and reading it there is how this was missed -- but the
// version the BOM actually pins is material3 1.4.0, where all three still carry
// it, and the annotation is Level.ERROR so the compile fails outright. This is
// the trap CLAUDE.md already records for TabRow: check the api/*.txt of the
// version the BOM pins, NEVER androidx-main.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LabeledDropdown(
    label: String,
    options: List<String>,
    selectedIndex: Int,
    // AutoTTS disables the group-size spinner whenever smart number reading
    // is off (c3.k.D0.setEnabled(AutoTtsService.e0)). Passing it to the button
    // is what marks the node disabled for a screen reader, and the menu has no
    // other way in, so the whole control goes with it.
    enabled: Boolean = true,
    onSelect: (Int) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    val selectedText = if (selectedIndex >= 0 && selectedIndex < options.size) options[selectedIndex] else ""
    // "Select language for reading numbers:" -> "Select language for reading numbers"
    // so the name does not read as "... numbers colon, comma, Auto language".
    val labelName = label.trimEnd(' ', ':')
    val spokenName = stringResource(R.string.name_and_detail, labelName, selectedText)
    val expandedWord = stringResource(R.string.state_expanded)
    val collapsedWord = stringResource(R.string.state_collapsed)
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        // The label is announced as part of the button below, not on its own.
        //
        // It used to be a separate leaf node with the button named by its VALUE
        // alone. That is what a user hears three times on the mode settings
        // screen, because "Select language for reading numbers / punctuations /
        // emojis" all default to "Auto language", and twice more when the Latin
        // and non-Latin preferred languages are both English. Google's
        // DuplicateSpeakableTextCheck reports exactly that as a WARNING:
        // two clickable views with the same speakable text.
        //
        // Silencing it with clearAndSetSemantics -- rather than
        // hideFromAccessibility(), whose own KDoc says to use
        // clearAndSetSemantics for content that is redundant with its parent --
        // leaves the text on screen and lets the button own the whole name.
        // The visible label of an option: light purple, and already the small
        // regular-weight bodyMedium role (owner, 2026-09-17). Only the colour
        // moves. `primary` is PaletteTokens.Primary80 #D0BCFF, 12.32:1 on the
        // black page.
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(top = 4.dp, bottom = 2.dp).clearAndSetSemantics { }
        )
        // THE MENU IS MATERIAL'S OWN NOW, not a Button plus a DropdownMenu wired
        // together here. `ExposedDropdownMenuBox` owns everything that used to
        // be hand-written on this control:
        //   * `role = Role.DropdownList` and the accessibility click action,
        //     from Modifier.expandable inside menuAnchor;
        //   * opening on touch, in the Initial pointer pass;
        //   * Enter / space / arrow key handling;
        //   * `BackHandler(enabled = expanded)`, so back closes the menu;
        //   * focus, and `exposedDropdownSize`, which measures the menu against
        //     the anchor instead of leaving it to size itself;
        //   * a scrollState on the menu, which a 137-language list needs.
        // The two expand/collapse ACTIONS added on 2026-09-03 are GONE with it:
        // TalkBack announced the state twice, once from stateDescription and
        // once from the action it was offering, which is what the owner heard.
        //
        // onClick is deliberately EMPTY. menuAnchor consumes the gesture in the
        // Initial pass and toggles the menu itself, so a real onClick here would
        // toggle a second time and the menu would open and shut in one tap.
        //
        // Two things are added, and both are what the accessibility guideline
        // REQUIRES of a dropdown (owner, 2026-09-30: "accessibility ki guideline
        // padhakar hi karna chahie tha"):
        //   * the NAME (INVARIANTS #7): this node merges its children and
        //     carries no name of its own;
        //   * the EXPANDED / COLLAPSED state. W3C's combobox pattern: "When the
        //     combobox popup is not visible, the element with role combobox has
        //     aria-expanded set to false. When the popup element is visible,
        //     aria-expanded is set to true." Compose has no expanded property,
        //     and material3 1.4.0's own `Modifier.expandable` answers this with
        //     `stateDescription = if (expanded) expandedDescription else
        //     collapsedDescription` -- the words "Expanded" / "Collapsed" -- but
        //     only on its SecondaryEditable branch; for this PrimaryNotEditable
        //     anchor it sets the DropdownList role and the click and states
        //     nothing. So the library's own line is written here, with the
        //     library's own words. (Its string resources are private to the aar
        //     -- public.txt is empty -- so the words are spelled out.)
        // The 2026-09-29 removal of this state was wrong: a component that
        // does not supply a state the guideline requires is not a reason to
        // leave the state out. What made TalkBack say it twice on 2026-09-03 was
        // the expand/collapse ACTIONS beside it, and those stay gone.
        // Held here rather than inside the menu so the measured position
        // survives the menu closing and reopening.
        val menuScroll = rememberScrollState()
        var selectedTop by remember(options, selectedIndex) { mutableIntStateOf(-1) }
        ExposedDropdownMenuBox(
            expanded = expanded,
            onExpandedChange = { wanted: Boolean -> if (enabled) expanded = wanted },
            modifier = Modifier.fillMaxWidth()
        ) {
            OutlinedButton(
                onClick = { },
                enabled = enabled,
                // menuAnchor sits before fillMaxWidth, which is what decides the
                // anchor's measured width.
                modifier = Modifier
                    .semantics {
                        contentDescription = spokenName
                        stateDescription = if (expanded) expandedWord else collapsedWord
                    }
                    .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled)
                    .fillMaxWidth()
            ) {
                SilentText(selectedText, modifier = Modifier.weight(1f))
                // Material's own dropdown arrow (owner, 2026-09-29: the library's
                // piece, not a copy of it). It is the same ArrowDropDown glyph,
                // and it turns over while the menu is open. No description of
                // its own: the button already says what it is.
                ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded)
            }
            ExposedDropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                scrollState = menuScroll
            ) {
                // THE LIST OPENS AT THE LANGUAGE THAT IS ALREADY CHOSEN, which is
                // what AutoTTS does and what ours did not (owner, 2026-09-04:
                // "jab dropdown list open karte hain to jo language select kari
                // hui hai vahan se hi shuru hota hai ... hamare mein pahli
                // language se aata hai"). A 137-language menu that always starts
                // at the top means scrolling past everything to find out what is
                // set, every single time.
                //
                // The offset is MEASURED, not computed from an assumed row
                // height: a language label can wrap to two lines, so counting
                // 48dp per item would drift further wrong the further down the
                // list the answer is. `onGloballyPositioned` on the selected row
                // reports where it really is, and `positionInParent()` is taken
                // inside the content Column, so it does not move when the menu
                // scrolls and there is no feedback loop.
                //
                // The effect is keyed on the measurement as well as on `expanded`
                // precisely because layout has not happened yet when the menu
                // first composes: the position arrives a frame later, the key
                // changes, and the scroll runs then. No delay, no timing
                // constant, no guess about frames.
                LaunchedEffect(expanded, selectedTop) {
                    if (expanded && selectedTop >= 0) menuScroll.scrollTo(selectedTop)
                }
            // Declared by hand on a plain Column, which is not a SubcomposeLayout
            // and answers intrinsic measurement fine. Without them TalkBack has
            // no structure for the list and cannot say where you are in it,
            // which is what made a fast swipe through 130 languages
            // unintelligible.
            //
            // BOTH halves are needed, and neither comes free from a lazy list
            // either: LazyLayoutSemantics sets `collectionInfo` on the layout
            // node and nothing else -- there is no collectionItemInfo anywhere
            // in that file -- so per-item positions are always the caller's job.
            // That is also why the section headings inside the Languages screen's
            // LazyColumn do not claim a row of their own.
            //
            // collectionInfo is what makes this a TalkBack CONTAINER as well:
            // its Role.java resolves a node carrying collection info to
            // ROLE_LIST, which is in both FILTER_CONTAINER and the auto-scroll
            // set. Without it a 137-language menu would be a list you can only
            // leave by swiping to the end of.
            Column(
                modifier = Modifier.semantics {
                    collectionInfo = CollectionInfo(rowCount = options.size, columnCount = 1)
                }
            ) {
                for (index in options.indices) {
                    // Why the label is spelled out as a contentDescription here,
                    // and why the children are silenced. Read from the androidx
                    // source, not assumed:
                    //
                    // The a11y delegate walks semanticsOwner.unmergedRootSemanticsNode,
                    // so for a merging node replacedChildren is the real child list
                    // and is never empty. That matters twice:
                    //   info.contentDescription is assigned only under
                    //     !isMergingSemanticsOfDescendants || replacedChildren.isEmpty()
                    //   info.text  = getInfoText(node), which reads the node's OWN
                    //     unmerged config -- a merging container has no Text of its own.
                    // So a menu item, a Button or a clickable row carries NO name of
                    // its own; the label lives on the "fake" child nodes Compose
                    // emits. TalkBack walks those, which is why it reads fine there,
                    // while a reader that only inspects the focused node announces
                    // the bare role -- the "button, button, button" that was
                    // reported with another screen reader.
                    //
                    // Setting contentDescription here makes Compose emit the
                    // "contentDescription clobbering" fake node carrying it, and
                    // Google's Accessibility Scanner reads that back verbatim on
                    // device, so it really is exposed. clearAndSetSemantics on the
                    // Text does NOT remove it from replacedChildren -- any child
                    // with a semantics node counts -- it is there to stop the label
                    // being announced twice. The visible text is untouched.
                    DropdownMenuItem(
                        text = { SilentText(options[index]) },
                        onClick = {
                            // "Items in a list" -- SegmentTick's own KDoc.
                            if (index != selectedIndex) haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
                            // Which option was chosen, and which one it replaced.
                            Trace.note(Trace.UI, "dropdown") {
                                "name=" + label + " from=" + selectedIndex + " to=" + index +
                                    " option=" + (options.getOrNull(index) ?: "-")
                            }
                            onSelect(index); expanded = false
                        },
                        trailingIcon = {
                            if (index == selectedIndex) {
                                Icon(painterResource(R.drawable.ic_check), contentDescription = null)
                            }
                        },
                        modifier = Modifier
                            .then(
                                if (index == selectedIndex) {
                                    Modifier.onGloballyPositioned { placed ->
                                        selectedTop = placed.positionInParent().y.toInt()
                                    }
                                } else {
                                    Modifier
                                }
                            )
                            // The click is DropdownMenuItem's own. Added: the name,
                            // the position in the list, and SELECTED on the one
                            // item that is chosen.
                            //
                            // The chosen item carries a check icon, so the choice
                            // is shown on screen; W3C's combobox and listbox
                            // patterns require that an option "visually indicated
                            // as the currently selected value" has aria-selected
                            // set to true. Without it the check mark told a blind
                            // user nothing. material3 1.4.0's DropdownMenuItem has
                            // no selected parameter, so it is declared here.
                            //
                            // ONLY on the chosen item, and never `false` on the
                            // others: `selected = false` makes the delegate say
                            // "Not selected" on all 136 other languages (the
                            // 2026-09-29 complaint). An item with no Selected
                            // property says nothing about selection at all.
                            .semantics {
                                contentDescription = options[index]
                                collectionItemInfo = CollectionItemInfo(index, 1, 0, 1)
                                if (index == selectedIndex) selected = true
                            }
                    )
                }
            }
            }
        }
    }
}

// THE SLIDER IS AUTOTTS'S OWN MECHANISM, AND AOSP'S (owner, 2026-09-10:
// "han bilkul kar dijiye AutoTTS slider"). Read out of c3/k.java and confirmed
// against AbsSeekBar; every line below traces to one of them.
//
//   the range      AutoTTS calls setMax(500)/setMax(100)/setMax(200) and NEVER
//                  calls setMin, so each bar runs 0..max. Ours does too, and
//                  that zero is load-bearing -- see the increment below.
//   the floor      10 is NOT part of the range. P1() enforces it inside
//                  onProgressChanged by calling setProgress(10) on the bar, so
//                  a drag to 3 snaps back to 10. Our clamp in onValueChange is
//                  that same snap-back: the value we keep never goes under 10
//                  and the thumb re-renders where the value really is.
//   - and +        I1/J1 pitch, K1/L1 speed, M1/N1 volume all move by FIVE,
//                  floor 10, cap getMax(), then Toast "<n> of <max>".
//   one swipe      AOSP decides this, not us. AbsSeekBar's
//                  performAccessibilityActionInternal answers SCROLL_FORWARD
//                  and SCROLL_BACKWARD with
//                      int range = getMax() - getMin();
//                      int increment = Math.max(1, Math.round((float) range / 20));
//                  (AbsSeekBar.java:1125-1126), and setMax() seeds
//                  mKeyProgressIncrement the same way so a D-pad matches. With
//                  a range of 0..500 that is a whole 25; 5 on Volume, 10 on
//                  Pitch.
//   the write      straight into the live LangStore entry, no persist here --
//                  AutoTTS's onStartTrackingTouch and onStopTrackingTouch are
//                  both empty and the value reaches disk with n.y() later.
//
// THIS REPLACED TWO NUMBERS OF OUR OWN, AND THE REASON THEY EXISTED IS WORTH
// KEEPING. The buttons used to move 1 and a swipe used to move 5, both asked
// for on 2026-09-02 after the owner heard a swipe "aage piche ho jata hai" --
// up then down did not return. That was real, and its CAUSE was the range: ours
// started at the floor, 10..500, so Compose's own increment was (max-min)/20 =
// 24.5, and an Int cannot keep the half. Starting at 0 makes every increment a
// whole number, so the defect cannot arise and the hand-written setProgress
// override that used to work around it is GONE -- Material3's own
// sliderSemantics answers the action now, and its code carries the comment
// "This is to keep it consistent with AbsSeekbar.java: return false if no
// change from current." That is the library doing what the owner asked for.
//
// Do not reintroduce a step size of ours here without the owner saying so.
// Said by the switch AND drawn under it, so there is one string rather than two
// copies that can drift apart.

private const val SLIDER_MIN = 10          // AutoTTS's own floor (c3.k.P1())
private const val SLIDER_BUTTON_STEP = 5   // AutoTTS's I1/J1/K1/L1/M1/N1

// THE MINUS AND PLUS BUTTONS' NAMES ARE WHOLE STRINGS (owner, 2026-11-20): they
// were "Decrease " + the slider's name lowered in the phone's language. A
// translation then had to take a lowered word into its sentence -- German writes
// its nouns with a capital ("Geschwindigkeit"), and other languages change the
// word's form or order -- so each button has its own string in strings.xml.
@Composable
fun ValueSlider(label: String, decrease: String, increase: String, value: Int, maxValue: Int, onValue: (Int) -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val stateText = stringResource(R.string.slider_state, value, maxValue)
    val clamp = { picked: Int ->
        if (picked < SLIDER_MIN) SLIDER_MIN else if (picked > maxValue) maxValue else picked
    }
    // The buttons are their own focus stop, so nothing re-reads the slider when
    // one is pressed. The toast is what tells you where you landed.
    val step = { picked: Int ->
        val next = clamp(picked)
        // Every way the slider moves -- the two buttons, a drag, a TalkBack
        // scroll action -- comes through here, so this is one line per change
        // and it carries what it was measured against.
        Trace.note(Trace.UI, "slider") { "name=" + label + " from=" + value + " to=" + next + " max=" + maxValue }
        onValue(next)
        Toast.makeText(context, resources.getString(R.string.slider_state, next, maxValue), Toast.LENGTH_SHORT).show()
    }
    // The Slider below is already named `label`, so this heading was a second
    // node speaking "Speed" right before "Speed, 100 of 500" -- the same
    // duplicate-speakable-text problem as the dropdown label.
    // Same option-label treatment as every other control (owner, 2026-09-17):
    // already bodyMedium, so only the colour moves to `primary`.
    Text(
        text = label,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 16.dp).clearAndSetSemantics { }
    )
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // MATERIAL'S ICON BUTTON, not a text button holding a "-" (owner,
        // 2026-09-29: components, not hand-made ones). The glyph is Material's
        // own "remove" icon, taken verbatim from google/material-design-icons.
        //
        // The name goes on the BUTTON and the icon stays without one, which is
        // the pattern every icon button in this app uses and why: an Icon with
        // no description adds no semantics node, so the button has no children,
        // and the delegate puts both the Button role and the name on the node a
        // screen reader focuses -- for TalkBack and for a reader that looks only
        // at that node. (A text child is what used to keep the role off it.)
        OutlinedIconButton(
            onClick = { step(value - SLIDER_BUTTON_STEP) },
            modifier = Modifier.semantics { contentDescription = decrease }
        ) { Icon(painterResource(R.drawable.ic_remove), contentDescription = null) }
        // MATERIAL3 1.5.0's SLIDER TAKES A SliderState (BOM 2026.11.01, 2026-11-20):
        // the value-and-callback overload is deprecated, and allWarningsAsErrors
        // stops the build on it. Read in 1.5.0's Slider.kt: with an onValueChange
        // the state is NOT written by a drag or a screen reader's setProgress
        // (dispatchRawDeltaInternal and sliderSemantics call onValueChange
        // instead), so the value stays the caller's -- the -/+ buttons, Default
        // and the next language all move it -- and the state is told it on every
        // composition. That is the deprecated overload's own body, word for word:
        // `remember(steps, valueRange) { SliderState(value, steps, valueRange) }`
        // then `state.value = value`. sliderSemantics, the swipe increment and our
        // state description are unchanged (read in the same file).
        // 0, not SLIDER_MIN -- AutoTTS never calls setMin, and starting at zero
        // is what makes AOSP's range/20 increment a whole 25 / 5 / 10.
        val sliderState = remember(maxValue) { SliderState(value.toFloat(), 0, 0f..maxValue.toFloat()) }
        sliderState.value = value.toFloat()
        Slider(
            state = sliderState,
            // roundToInt, not toInt, and then the same clamp P1() applies: the
            // bar runs from 0 like AutoTTS's, and 10 is enforced here instead.
            onValueChange = { picked -> onValue(clamp(picked.roundToInt())) },
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp).semantics {
                contentDescription = label
                // Ours REPLACES the library's percentage, which would be wrong
                // here: 100 on Speed is the engine's own rate, not 20 per cent.
                // AutoTTS says the same thing, from D2()/E2()/C2().
                stateDescription = stateText
            }
        )
        OutlinedIconButton(
            onClick = { step(value + SLIDER_BUTTON_STEP) },
            modifier = Modifier.semantics { contentDescription = increase }
        ) { Icon(painterResource(R.drawable.ic_add), contentDescription = null) }
    }
}

// `total` and `onNavigate` let the screen walk the same language list the
// Configuration tab shows, so several languages can be set up one after another
// without going back each time. testTtsProvider stays last so the existing
// trailing-lambda call site still reads naturally.
//
// THE SAME SCREEN FOR AN APP (owner, 2026-11-10: "voice setup wali Jo screen
// Hai vaise hi aani chahie Jaise configuration Mein Aati Hai ... Sabhi TTS drop
// down list mein ... sare option Sab Kuchh"). With `appPkg`, langIndex walks the
// app's own languages and every control writes that app's voice for the
// language (LangStore.appVoice, looked up afresh each time, the object the
// service reads) instead of the language's main one: the same rows -- "*Disabled"
// and every voice -- the variant, Test, the three sliders, Default, Backup TTS
// (the app's own), Dedicated engines (one switch for the whole app, as here) and
// Previous/Next. "*Disabled" in an app means no voice of the app's own: the
// language keeps its main voice there. Without `appPkg` nothing differs.
@Composable
fun VoiceScreen(langIndex: Int, total: Int, onNavigate: (Int) -> Unit,
                sampleProvider: ((String, Locale, () -> Unit) -> String?)? = null,
                appPkg: String? = null, appName: String = "",
                testWhenReady: ((String, () -> Unit) -> Boolean)? = null,
                // The Test is this app's own sound: it takes the audio just before
                // the client is asked to speak (VoiceSetupActivity.testSpoken).
                onTestSpeak: ((String) -> Unit)? = null,
                testTtsProvider: () -> TextToSpeech?) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val readingMode = remember { LangStore.readingMode() }
    val appIso3 = remember(appPkg, langIndex) {
        if (appPkg == null) null else EasyVoiceTtsService.perAppSetups[appPkg]?.langs?.getOrNull(langIndex)?.iso3
    }
    // A position in the view the System voice configuration tab shows (LangStore.voiceView).
    val entry = remember(langIndex) { if (appPkg == null) LangStore.voiceEntryAt(modeIntOf(readingMode), langIndex) else null }
    if ((appPkg == null && entry == null) || (appPkg != null && appIso3 == null)) {
        ResponsiveContent {
            Column(modifier = Modifier.fillMaxWidth()) {
                SectionHeader(stringResource(R.string.voices_header))
                // "This mode has no voice settings" is true only of mode none; in
                // every other mode the language at this place is no longer in the
                // list (2026-12-16).
                Text(
                    text = stringResource(if (appPkg == null && readingMode == "none") R.string.voices_none else R.string.voices_language_gone),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(16.dp)
                )
            }
        }
        return
    }
    val selectedIso = entry?.iso3 ?: appIso3 ?: ""
    // The app's voice object for this language, looked up afresh each time:
    // the Add app / Add language screens replace the app's objects as a whole.
    fun appVoice(): LangStore.AppLangVoice? = if (appPkg == null) null else LangStore.appVoice(appPkg, selectedIso)
    val startApp = remember { appVoice() }
    fun variantNow(): String = if (appPkg != null) (appVoice()?.variant ?: "*Default") else entry?.variant ?: "*Default"
    var voiceRows by remember {
        mutableStateOf(if (appPkg != null) VoiceRows.loadForApp(context, readingMode, selectedIso, startApp)
                       else VoiceRows.load(context, readingMode, selectedIso))
    }
    var voiceIndex by remember { mutableIntStateOf(0) }
    var variantOptions by remember { mutableStateOf(VoiceRows.variantsFor(voiceRows, variantNow())) }
    var variantIndex by remember { mutableIntStateOf(0) }
    var speed by remember { mutableIntStateOf(if (appPkg != null) startApp?.speed ?: 100 else entry?.speed ?: 100) }
    var volume by remember { mutableIntStateOf(if (appPkg != null) startApp?.volume ?: 100 else entry?.volume ?: 100) }
    var pitch by remember { mutableIntStateOf(if (appPkg != null) startApp?.pitch ?: 100 else entry?.pitch ?: 100) }
    var dedicated by remember { mutableStateOf(EasyVoiceTtsService.dedicatedEnginesFlag) }
    var backup by remember { mutableStateOf(if (appPkg != null) startApp?.backup ?: false else EasyVoiceTtsService.backupFor(selectedIso)) }
    // Once per row list (a pick makes a new one), not on every redraw: a slider
    // step redraws this screen, and each name asks ICU for a country's name.
    // Keyed on the engine-unavailable mark as well as the rows: a mark can arrive from a scan without the
    // row list changing, and a mark that does not appear when the condition does is the silent failure this
    // sentence exists to fix. The counter moves whenever a mark is set or cleared (EngineFinder).
    val unavailableVersion = EngineFinder.unavailableVersion()
    val voiceLabels = remember(voiceRows, unavailableVersion) { voiceRows.map { VoiceRows.label(context, it) } }
    // Name the heading after the language you opened. It used to read the
    // generic "Voices", so the only thing saying which language these voices
    // belong to was the window title -- announced once on entry and easy to
    // miss while setting up several languages in a row. Same fix, same reason,
    // as the Mode settings heading. In an app it names the app too, so the
    // screen says whose voice is being set.
    val languageLabel = if (entry != null) entry.displayName + " (" + entry.iso3 + ")" else appLanguageLabel(selectedIso)
    ResponsiveContent {
        Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            SectionHeader(if (appPkg != null) stringResource(R.string.app_language_voices, languageLabel, appName)
                          else stringResource(R.string.language_voices, languageLabel))
            Text(
                text = stringResource(R.string.voices_intro),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )
            LabeledDropdown(stringResource(R.string.choose_voice), voiceLabels, voiceIndex) { picked ->
                if (picked != 0 && picked < voiceRows.size) {
                    if (entry != null) {
                        voiceRows = VoiceRows.moveToFront(voiceRows, picked, selectedIso, entry)
                        if (!VoiceRows.offersVariant(voiceRows, entry.variant)) entry.variant = "*Default"
                    } else if (appPkg != null) {
                        // The app's voice is the picked row; "*Disabled" clears it.
                        // Saved at once, as a language's own pick is.
                        voiceRows = VoiceRows.pickForApp(voiceRows, picked)
                        val first = voiceRows.firstOrNull()
                        appVoice()?.let { voice ->
                            if (first == null) { voice.enginePkg = ""; voice.localeTag = "" }
                            else { voice.enginePkg = first.pkg; voice.localeTag = first.locale.toString() }
                            if (!VoiceRows.offersVariant(voiceRows, voice.variant)) voice.variant = "*Default"
                        }
                        LangStore.persistAppLangVoice(context, appPkg, selectedIso)
                    }
                    voiceIndex = 0
                    variantOptions = VoiceRows.variantsFor(voiceRows, variantNow())
                    variantIndex = 0
                }
            }
            // Nothing below here means anything until a voice is actually
            // chosen. VoiceRows.firstOrNull() is null in exactly that case --
            // either the language has no voices at all, or the "*Disabled" row
            // sits at the front -- and it is the same test speakTest and
            // variantsFor already use. The variant picker was already hidden;
            // Test, the three sliders and Default were not, so they sat on the
            // screen doing nothing.
            if (voiceRows.firstOrNull() != null) {
                // variantsFor returns an empty list when the engine offers no
                // variants, and an empty dropdown is still a stop for a screen
                // reader, so this stays a separate check.
                if (variantOptions.isNotEmpty()) {
                    val variantDefault = stringResource(R.string.variant_default)
                    LabeledDropdown(stringResource(R.string.choose_variant), variantOptions.map { if (it == "*Default") variantDefault else InAppVoices.variantLabel(context, voiceRows.firstOrNull()?.pkg, it) }, variantIndex) { picked ->
                        variantIndex = picked
                        if (picked < variantOptions.size) {
                            if (entry != null) {
                                entry.variant = variantOptions[picked]
                                LangStore.persistLanguages(context, later = true)
                            } else if (appPkg != null) {
                                appVoice()?.variant = variantOptions[picked]
                                LangStore.persistAppLangVoice(context, appPkg, selectedIso)
                            }
                        }
                    }
                }
                // Standard size rather than full width (owner, 2026-09-17), the
                // same change ActionButton took -- Test was the one remaining
                // button in the app that stretched edge to edge -- and CENTRED in
                // the column ("test button jo hai vah bilkul beecho-beech rahana
                // chahie").
                //
                // `Modifier.align` is a ColumnScope member, so it is called on the
                // scope and never imported: `import ...layout.align` is an
                // unresolved reference, which is the scope-only import trap
                // ktimports was taught to catch. It is also the reason this is not
                // a Row with Arrangement.Center -- the scope already answers it
                // with no extra layout node.
                EvButton(
                    stringResource(R.string.test_voice),
                    Modifier.align(Alignment.CenterHorizontally).padding(horizontal = 16.dp, vertical = 8.dp),
                    R.drawable.ic_play_arrow,
                    // 5.7.7.26 wrapped the Test click in a try/catch that toasts
                    // "Test unknown error". speakTest reaches into a TextToSpeech
                    // client that may already be dead, and before this the whole
                    // settings screen went down with it.
                    onClick = {
                        try {
                            VoiceRows.speakTest(voiceRows, variantNow(), selectedIso, testTtsProvider(), sampleProvider, appPkg ?: "",
                                onNoSample = {
                                    Toast.makeText(context, resources.getString(R.string.toast_test_no_sample), Toast.LENGTH_SHORT).show()
                                }, whenReady = testWhenReady, beforeSpeak = onTestSpeak)
                        } catch (_: Exception) {
                            Toast.makeText(context, resources.getString(R.string.toast_test_error), Toast.LENGTH_SHORT).show()
                        }
                    }
                )
                // Written to the object the service reads, so Test hears them at
                // once; saved to the file when the screen is left or the language
                // changes (VoiceSetupActivity.persistCurrent).
                ValueSlider(stringResource(R.string.speed), stringResource(R.string.slider_decrease_speed),
                    stringResource(R.string.slider_increase_speed), speed, 500) { picked -> speed = picked; if (entry != null) entry.speed = picked else appVoice()?.speed = picked }
                ValueSlider(stringResource(R.string.volume), stringResource(R.string.slider_decrease_volume),
                    stringResource(R.string.slider_increase_volume), volume, 100) { picked -> volume = picked; if (entry != null) entry.volume = picked else appVoice()?.volume = picked }
                ValueSlider(stringResource(R.string.pitch), stringResource(R.string.slider_decrease_pitch),
                    stringResource(R.string.slider_increase_pitch), pitch, 200) { picked -> pitch = picked; if (entry != null) entry.pitch = picked else appVoice()?.pitch = picked }
                EvButton(
                    stringResource(R.string.default_voice_settings),
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    R.drawable.ic_restore,
                    outlined = true,
                    onClick = {
                        speed = 100
                        volume = 100
                        pitch = 100
                        if (entry != null) {
                            entry.speed = 100
                            entry.volume = 100
                            entry.pitch = 100
                        } else appVoice()?.let { voice -> voice.speed = 100; voice.volume = 100; voice.pitch = 100 }
                    }
                )
                // BACKUP TTS LIVES HERE NOW, ONE PER LANGUAGE (owner, 2026-10-06:
                // "voice wali activity ... jahan per ham voice select karte hain
                // ... us language ke liye ... switch hai uske upar rakhna"). It was
                // one switch for every language on the Advanced tab. Written at
                // once (LangStore.setBackup), like the voice picked above it.
                // Named "Invert TTS" since 2026-11-12 (the owner's name), and
                // shown only with a voice chosen, like Test and the sliders: with
                // "*Disabled" there is no chosen TTS for it to stand in for (a
                // language's own "*Disabled" is not read; an app's keeps the
                // main voice, whose own switch is the one that applies), so the
                // switch did nothing at all there.
                SettingSwitch(
                    label = stringResource(R.string.backup_tts),
                    checked = backup
                ) { picked ->
                    backup = picked
                    if (appPkg != null) LangStore.setAppBackup(context, appPkg, selectedIso, picked)
                    else LangStore.setBackup(context, selectedIso, picked)
                }
                // Short, as every other description here, and the language is
                // not named in it again (owner, 2026-11-19): the screen's own
                // heading names it.
                SettingDescription(stringResource(R.string.backup_tts_description))
            } else {
                // Never leave the screen with nothing to perceive.
                Text(
                    text = stringResource(R.string.no_voice_selected),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
            // THE "Experimental" HEADING IS GONE (owner, 2026-09-17: "experimental
            // ki heading lagi hui hai ... vah heading hata deni chahie"). It named
            // a section of exactly one switch, so heading navigation stopped on it
            // to announce a group with a single member -- the same reason
            // "Preferred languages" and "Numbers, punctuation and emojis" were
            // dropped on 2026-09-03. The switch says what it is on its own.
            //
            // The description is its own focus stop, as on the Advanced screen.
            // It was a bare `Text` here rather than a
            // SettingDescription, which is also why it drew in `onSurface` while
            // every other description in the app draws in `onSurfaceVariant` --
            // going through the shared composable fixes that too.
            SettingSwitch(
                label = stringResource(R.string.dedicated_engines),
                checked = dedicated,
                enabled = readingMode != "none" && readingMode != "google"
            ) { picked -> dedicated = picked; EasyVoiceTtsService.dedicatedEnginesFlag = picked }
            SettingDescription(stringResource(R.string.dedicated_engines_description))
            // Move to the next or previous language without returning to the
            // Configuration list. Hidden entirely when there is only one
            // language, where both buttons could never do anything. At the ends
            // they are disabled rather than removed, so the layout does not
            // shift and a screen reader announces "disabled" -- which is itself
            // how you know you are at the first or last language.
            if (total > 1) {
                Text(
                    text = stringResource(R.string.language_position, langIndex + 1, total),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // The visible labels are "Previous" and "Next"; the
                    // accessible names add "language", which the name is allowed
                    // to do because WCAG 2.5.3 asks only that it CONTAIN the
                    // visible label.
                    EvButton(
                        stringResource(R.string.previous_language),
                        Modifier.weight(1f),
                        R.drawable.ic_arrow_back,
                        enabled = langIndex > 0,
                        outlined = true
                    ) { onNavigate(langIndex - 1) }
                    EvButton(
                        stringResource(R.string.next_language),
                        Modifier.weight(1f),
                        R.drawable.ic_arrow_forward,
                        enabled = langIndex < total - 1
                    ) { onNavigate(langIndex + 1) }
                }
            }
        }
    }
}
