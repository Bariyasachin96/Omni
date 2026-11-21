package com.sachinbaria.easyvoice
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import android.os.Bundle
import androidx.activity.compose.setContent
fun modeIntOf(mode: String): Int =
    when (mode) { "dual" -> 1; "auto" -> 2; "google" -> 3; "mix" -> 4; "multilingual" -> 5; else -> 0 }
// The mode list offers exactly four: Dual, Auto, Mixed, Multilingual. "None" is
// never a row and a stored "none" resolves to "auto", which the caller writes
// back, so the stored mode and the visible one never disagree.
//
// "Google TTS" is NOT mapped, and that is deliberate (owner, 2026-08-27).
// LangStore.loadMode reads `auto_mode` with a default of 3 -- AutoTTS's own
// c3.n.o -- so a fresh install on a device with Google TTS starts in Google
// mode. AutoTTS starts there too, and its Google radio is gone from the layout,
// so nothing is checked in its list either. The owner wants exactly that:
// "vahi Google wala selected rahana chahie, bus visible nahin hona chahie".
//
// An earlier version mapped google to auto here and wrote it back. It stopped
// the app ever sitting in Google mode, which is a real behaviour change and not
// ours to make. Do not reintroduce it: the mode is hidden, not converted.
private fun shownMode(stored: String): String =
    if (stored == "none") "auto" else stored
// THE MODE'S SETTINGS ARE REACHED FROM THE FAB, NOT FROM A BUTTON IN THE ROW
// (owner, 2026-09-09): *"har ek mode ka jo settings button aata hai ... thoda
// upar ki taraf hai ... jahan per FAB button aata hai, bottom right corner per,
// vahan per hona chahie ... jo bhi mode mein change karunga uske hisab se vah
// button vahan per change hoga."*
//
// It used to sit right-aligned on the SELECTED radio's own row, so its position
// moved every time the mode changed -- it was beside Dual on one visit and
// beside Multilingual on the next, three rows further down. A control that
// moves is the hardest kind to find again, by touch or by eye. The FAB is
// always in the same corner, and Material's own definition is what makes it the
// right component here: a FAB "lets the user perform a primary action" and is
// "typically found anchored to the bottom right".
//
// `onModeChanged` is what keeps the FAB honest. The radio writes the mode
// straight to the store, so MainScreen cannot learn about it by re-reading
// the store on a refresh key -- it has to be told, or the FAB would go on offering
// the settings of the mode you just left.
@Composable
fun ModesScreen(
    refreshKey: Int,
    onModeChanged: (String) -> Unit
) {
    val context = LocalContext.current
    var selectedMode by remember { mutableStateOf(shownMode(LangStore.readingMode())) }
    val haptic = LocalHapticFeedback.current
    LaunchedEffect(refreshKey) {
        val mode = shownMode(LangStore.readingMode())
        selectedMode = mode
        LangStore.setReadingMode(mode)
        LangStore.ensureList(context, modeIntOf(mode))
        onModeChanged(mode)
    }
    ResponsiveContent {
        // The bottom padding is the FAB's clearance, the same 88dp the
        // Configuration list gives its own floating button, so the last mode's
        // description can always be scrolled out from under it.
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .selectableGroup().padding(bottom = 88.dp)
        ) {
            SectionHeader(stringResource(R.string.modes_header))
            for (spec in modeRowSpecs) {
                val mode = spec.first
                // Google TTS is NEVER a row, exactly like None. AutoTTS does the
                // same: its Google radio is android:visibility="gone" in
                // fragment_modes.xml and setVisibility is never called on it
                // anywhere, so that mode is not offered there either.
                //
                // It was briefly drawn here while google was the mode in force,
                // to keep its preferred-language setting reachable. The owner
                // rejected that -- the list must show four modes and only four.
                // So when Google IS the mode, which is the default on a fresh
                // install, the list shows no checked radio at all. AutoTTS does
                // the same, for the same reason, and that is the intent.
                if (mode in HIDDEN_MODES) continue
                val modeName = stringResource(spec.second)
                val pick = {
                    // The system's toggle tick, only when the choice really
                    // changes -- picking the radio that is already on turns
                    // nothing on.
                    if (mode != selectedMode) haptic.toggled(true)
                    selectedMode = mode
                    LangStore.setReadingMode(mode)
                    LangStore.ensureList(context, modeIntOf(mode))
                    onModeChanged(mode)
                }
                // ONE Row, not two. There used to be an outer Row holding this
                // one at weight(1f) beside the selected mode's Settings button;
                // with that button gone to the FAB there is nothing to share the
                // line with, and a wrapper with a single child would only add a
                // layout node.
                //
                // `selectable` is the control: the touch, the RadioButton role,
                // the selected state and the click, inside the selectableGroup
                // above that gives the position (owner, 2026-09-29: components,
                // not states written by hand). Only the NAME is added
                // (INVARIANTS #7), with a block that adds without clearing.
                Row(
                    // The name goes LAST, as a clearing node, so the row keeps no
                    // children and the role, state and name land on one node
                    // -- see SettingSwitch in AdvancedScreen.kt.
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectable(
                            selected = mode == selectedMode,
                            role = Role.RadioButton,
                            onClick = pick
                        )
                        .clearAndSetSemantics { contentDescription = modeName }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = mode == selectedMode, onClick = null)
                    Text(
                        text = modeName,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(start = 12.dp).clearAndSetSemantics { }
                    )
                }
                Text(
                    text = stringResource(spec.third),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
            }
        }
    }
}
@Composable
private fun LanguageChoice(
    label: String,
    codes: List<String>,
    labels: List<String>,
    initialIso3: String,
    onPick: (String) -> Unit
) {
    val context = LocalContext.current
    var index by remember { mutableIntStateOf(LangStore.indexOf(initialIso3)) }
    LabeledDropdown(label, labels, index) { picked ->
        index = picked
        if (picked >= 0 && picked < codes.size) { onPick(codes[picked]); tickPicked(context, codes[picked]) }
    }
}
// A LANGUAGE PICKED HERE IS ONE THE MODE READS, SO IT IS TICKED AT ONCE
// (2026-11-21). Every picker on this screen chooses a language the mode needs
// (LangStore.requiredLangs: the preferred, Dual, Latin / non-Latin and specific
// languages), and the list ticks those -- but only when it is built again, on
// the next screen. Until then a language that was unticked stayed off: its text
// went to another voice, and with the Home button pressed here it stayed that
// way. Ticked now, saved like a tap on the Languages screen.
private fun tickPicked(context: android.content.Context, iso3: String) {
    val changed = synchronized(LangStore.languages) {
        var hit = false
        var index = 0
        while (index < LangStore.languages.size) {
            val entry = LangStore.languages[index]
            index++
            if (entry.disabled && entry.iso3.equals(iso3, true)) { entry.disabled = false; hit = true }
        }
        hit
    }
    if (changed) LangStore.persistDisabled(context, later = true)
}
// One of the three choices under "Numbers, punctuation and emojis", as a radio
// group rather than a dropdown (owner request, 2026-08-27). Four options is
// small enough that a list is faster than opening a menu, and every option is
// then reachable by one swipe instead of a menu round trip.
//
// `title` is a real heading, so a screen reader can jump between the three
// groups instead of swiping through twelve rows to find out which is which --
// that was the other half of the request. It is a plain Text with heading()
// rather than a SectionHeader, and it stays one: this is the accessible NAME of
// a radio group, not a section header, and it is the only thing naming the
// group at all. The original reason given here was that SectionHeader drew a
// filled bar; that bar is gone as of 2026-09-16, so the reason is now the job
// rather than the look. It sits one level BELOW SectionHeader in weight, which
// is the hierarchy these two ranks should read in.
//
// A row is named by its OPTION ALONE -- "Auto language", not "Numbers, Auto
// language". The first version carried the group name on every row, for
// Google's DuplicateSpeakableTextCheck: all three groups offer the identical
// four options, so twelve rows share four names between them. The owner used it
// and rejected it (2026-08-27) -- with a heading already above each group,
// hearing "Numbers, Numbers, Numbers" down the list is noise, and they are
// right. The heading plus the selectableGroup's own position announcement carry
// the context, which is the conventional Android radio-group pattern and is how
// the mode radios on the previous screen already read. Do not put the prefix
// back; if the duplicate-name warning ever has to be answered, answer it with
// the headings, not by lengthening twelve names.
//
// The name still has to be set explicitly rather than left to the child Text:
// a merged node with children carries neither text nor contentDescription for a
// screen reader that only inspects the focused node. See INVARIANTS #7.
@Composable
private fun LabeledRadioGroup(
    title: String,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit
) {
    val haptic = LocalHapticFeedback.current
    Column(modifier = Modifier.fillMaxWidth().selectableGroup()) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).semantics { heading() }
        )
        for (index in options.indices) {
            Row(
                // Role, selected state and click are `selectable`'s; the name is
                // the one thing added, as on the mode rows.
                modifier = Modifier
                    .fillMaxWidth()
                    .selectable(
                        selected = index == selectedIndex,
                        role = Role.RadioButton,
                        onClick = {
                            if (index != selectedIndex) haptic.toggled(true)
                            onSelect(index)
                        }
                    )
                    .clearAndSetSemantics { contentDescription = options[index] }
                    .padding(horizontal = 24.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(selected = index == selectedIndex, onClick = null)
                // An option label: small, regular weight, light purple
                // (owner, 2026-09-17). It was bodyLarge, 16sp, in the body
                // colour. `primary` here is PaletteTokens.Primary80 #D0BCFF at
                // 12.32:1 on the black page. The GROUP's title above keeps
                // titleSmall in onSurfaceVariant -- it is a heading naming the
                // group, not one of the options.
                Text(
                    text = options[index],
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 12.dp).clearAndSetSemantics { }
                )
            }
        }
    }
}
@Composable
private fun ReadingSettings(codes: List<String>, labels: List<String>) {
    // The four options and their order are AutoTTS's number_mode_* strings, and
    // the index written to each static is what d0.t re-types a segment with, so
    // neither may be reordered: 0 auto, 1 primary, 2 secondary, 3 specific.
    val modeOptions = listOf(stringResource(R.string.reading_auto_language), stringResource(R.string.reading_primary_language),
        stringResource(R.string.reading_secondary_language), stringResource(R.string.reading_specific_language))
    // NO SectionHeader here (owner, 2026-09-03: "yah dono heading ko hata do").
    // It used to read "Numbers, punctuation and emojis". The three groups below
    // each carry their own heading already -- "Select language for reading
    // numbers / punctuations / emojis" are real headings via LabeledRadioGroup --
    // so a heading on top of them was a second level for the same content, and
    // heading navigation stopped on it before every group. That is about the
    // NAVIGATION, not the look, so the 2026-09-16 change to how a SectionHeader
    // is drawn does not reopen it. Do not add one back.
    var numberMode by remember { mutableIntStateOf(EasyVoiceTtsService.numberModeInt) }
    var puncMode by remember { mutableIntStateOf(EasyVoiceTtsService.punctuationModeInt) }
    var emojiMode by remember { mutableIntStateOf(EasyVoiceTtsService.emojiModeInt) }
    LabeledRadioGroup(stringResource(R.string.reading_numbers), modeOptions, numberMode) { picked ->
        numberMode = picked
        EasyVoiceTtsService.numberModeInt = picked
    }
    if (numberMode == 3) {
        LanguageChoice(stringResource(R.string.reading_numbers_specific), codes, labels,
            EasyVoiceTtsService.numberSpecificLang) { EasyVoiceTtsService.numberSpecificLang = it }
    }
    LabeledRadioGroup(stringResource(R.string.reading_punctuation), modeOptions, puncMode) { picked ->
        puncMode = picked
        EasyVoiceTtsService.punctuationModeInt = picked
    }
    if (puncMode == 3) {
        LanguageChoice(stringResource(R.string.reading_punctuation_specific), codes, labels,
            EasyVoiceTtsService.puncSpecificLang) { EasyVoiceTtsService.puncSpecificLang = it }
    }
    LabeledRadioGroup(stringResource(R.string.reading_emojis), modeOptions, emojiMode) { picked ->
        emojiMode = picked
        EasyVoiceTtsService.emojiModeInt = picked
    }
    if (emojiMode == 3) {
        LanguageChoice(stringResource(R.string.reading_emojis_specific), codes, labels,
            EasyVoiceTtsService.emojiSpecificLang) { EasyVoiceTtsService.emojiSpecificLang = it }
    }
}
@Composable
private fun LocaleSpanRow() {
    var localeSpans by remember { mutableStateOf(EasyVoiceTtsService.localeSpansFlag) }
    SettingSwitch(stringResource(R.string.locale_spans), localeSpans) { picked ->
        localeSpans = picked
        EasyVoiceTtsService.localeSpansFlag = picked
    }
}
@Composable
fun ModeSettingsScreen(mode: String) {
    val context = LocalContext.current
    val modeInt = modeIntOf(mode)
    val loaded = remember(mode) {
        // Exactly what onModeSelected(settingsOnlyForMode) did in the View version:
        // write the reading mode, then rebuild the language list for it.
        LangStore.setReadingMode(mode)
        LangStore.ensureList(context, modeInt)
        val loadedCodes = ArrayList<String>()
        // Under the list monitor -- see LangStore.replaceAll.
        synchronized(LangStore.languages) {
            var codeIdx = 0
            while (codeIdx < LangStore.languages.size) { loadedCodes.add(LangStore.languages[codeIdx].iso3); codeIdx++ }
        }
        val loadedLabels = LangStore.languageLabelsFor(if (mode == "google") EngineFinder.builtInEngine else null)
        Pair(loadedCodes, loadedLabels)
    }
    val codes = loaded.first
    val labels = loaded.second
    // Name the heading after the mode you opened. It used to read the generic
    // "Mode Settings", so the only thing identifying which mode's settings
    // these are was the window title, announced once on entry and easy to miss.
    val modeTitle = modeRowSpecs.firstOrNull { it.first == mode }?.second
    ResponsiveContent {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            SectionHeader(if (modeTitle == null) stringResource(R.string.mode_settings)
                          else stringResource(R.string.mode_settings_of, stringResource(modeTitle)))
            if (mode == "auto" || mode == "google") {
                LanguageChoice(stringResource(R.string.preferred_language), codes, labels,
                    EasyVoiceTtsService.autoLang) { EasyVoiceTtsService.autoLang = it }
            }
            if (mode == "dual") {
                LanguageChoice(stringResource(R.string.secondary_language), codes, labels,
                    EasyVoiceTtsService.dualLang) { EasyVoiceTtsService.dualLang = it }
                ReadingSettings(codes, labels)
            }
            if (mode == "mix" || mode == "multilingual") {
                // NO SectionHeader here either (owner, 2026-09-03). It read
                // "Preferred languages" and was added on 2026-08-27 so that
                // heading navigation had a stop before these two dropdowns.
                // The owner has used it and does not want it: both dropdowns
                // are already named in full ("Preferred language for Latin
                // text"), so the heading only repeated them.
                LanguageChoice(stringResource(R.string.preferred_latin), codes, labels,
                    EasyVoiceTtsService.mixLatinLang) { EasyVoiceTtsService.mixLatinLang = it }
                LanguageChoice(stringResource(R.string.preferred_non_latin), codes, labels,
                    EasyVoiceTtsService.mixNonLatinLang) { EasyVoiceTtsService.mixNonLatinLang = it }
                ReadingSettings(codes, labels)
            }
            // onRadioButtonClicked assigns CommonSettings for every mode except
            // google, which leaves it at the layout's gone. Same for ReadingSettings
            // above, which auto hides outright.
            if (mode != "google") {
                // Through the one component, for the same reason "Experimental"
                // is: it introduces a group of settings, so it is a section
                // header, and a second hand-rolled heading style is how the two
                // drift apart.
                SectionHeader(stringResource(R.string.other_options))
                LocaleSpanRow()
            }
        }
    }
}

// The two modes that are NEVER drawn as a row, and therefore never get a
// settings button either (owner, 2026-09-09). "none" because the owner had it
// removed outright, "google" because AutoTTS's own radio is
// android:visibility="gone" in fragment_modes.xml and setVisibility is never
// called on it anywhere -- so that mode is not offered there either. Both still
// EXIST in the store and in the service; only the UI refuses to show them.
//
// One list, read by ModesScreen's row loop and by MainScreen's settings FAB, so
// the button cannot outlive the row it belongs to.
val HIDDEN_MODES = setOf("none", "google")
// Each mode's key, its name and its description (res/values/strings.xml).
val modeRowSpecs = listOf(
    Triple("dual", R.string.mode_dual, R.string.mode_dual_description),
    Triple("auto", R.string.mode_auto, R.string.mode_auto_description),
    Triple("google", R.string.mode_google, R.string.mode_google_description),
    Triple("mix", R.string.mode_mix, R.string.mode_mix_description),
    Triple("multilingual", R.string.mode_multilingual, R.string.mode_multilingual_description)
)

class ModeSettingsActivity : EvActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // This screen persists in onPause, so it must not run with unloaded
        // statics: Android can restore it alone into a fresh process. No-op
        // whenever anything is already loaded -- see LangStore.ensureLoaded.
        LangStore.ensureLoaded(this)
        val mode = intent.getStringExtra("mode") ?: LangStore.readingMode()
        // NO setTitle HERE ANY MORE. The window already has a title from the
        // manifest ("Mode settings"), and a screen reader speaks a window's
        // title when the window appears; changing it during onCreate produced a
        // SECOND window-state-changed event and therefore a second
        // announcement, which is the doubling the owner reported on 2026-09-04.
        // The mode's own name is not lost -- it is the screen's first heading,
        // "<Mode> settings", which is where the reader lands.
        setContent { EasyVoiceTheme { ModeSettingsScreen(mode) } }
    }
    override fun onPause() {
        LangStore.persistAll(this)
        // THE DETECTOR IS TOLD ON THE WAY OUT (2026-11-21). A language ticked or
        // unticked here, a voice set to *Disabled, a language picked for the mode:
        // each changes which languages the detector is hinted with, and those
        // hints reached the native core only from ensureList -- the next screen
        // that builds the list. Until then Marathi just ticked beside Hindi was
        // still read as Hindi, and with the Home button pressed it stayed so.
        // An unchanged set of hints costs no call.
        try { EasyVoiceTtsService.pushLanguageSets() } catch (_: Throwable) { }
        super.onPause()
    }
}
