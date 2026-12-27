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
// "None" is never a row and a stored "none" resolves to "auto", which the caller writes back, so the stored and
// the visible mode never disagree. "Google TTS" is NOT mapped (owner, 2026-08-27): LangStore.loadMode's default of
// 3 puts a fresh install on a device with Google TTS into Google mode, and AutoTTS starts there too with its
// Google radio gone from the layout. An earlier version mapped google to auto and wrote it back, which stopped
// the app ever sitting in Google mode - a behaviour change that is not ours to make. The mode is hidden, not
// converted.
private fun shownMode(stored: String): String =
    if (stored == "none") "auto" else stored
// THE MODE'S SETTINGS ARE REACHED FROM THE FAB, NOT FROM A BUTTON IN THE ROW (owner, 2026-09-09): it sat on the
// SELECTED radio's own row, so its position moved every time the mode changed - the hardest kind of control to
// find again. Material's FAB is the primary action anchored bottom right, and `onModeChanged` is what keeps it
// honest: the radio writes the mode straight to the store, so this screen cannot learn it from a refresh key.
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
        // The bottom padding is the FAB's clearance, the same 88dp the Configuration list gives its own floating button.
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .selectableGroup().padding(bottom = 88.dp)
        ) {
            SectionHeader(stringResource(R.string.modes_header))
            for (spec in modeRowSpecs) {
                val mode = spec.first
                // Google TTS is NEVER a row, exactly like None (AutoTTS's own radio is android:visibility="gone" and setVisibility
                // is never called on it). It was briefly drawn while google was the mode in force, to keep its
                // preferred-language setting reachable, and the owner rejected that. So when google IS the mode - the default on
                // a fresh install - the list shows no checked radio at all.
                if (mode in HIDDEN_MODES) continue
                val modeName = stringResource(spec.second)
                val pick = {
                    // The system's toggle tick, only when the choice really changes.
                    if (mode != selectedMode) haptic.toggled(true)
                    selectedMode = mode
                    LangStore.setReadingMode(mode)
                    LangStore.ensureList(context, modeIntOf(mode))
                    onModeChanged(mode)
                }
                // `selectable` is the control - the touch, the RadioButton role, the selected state and the click - inside the
                // selectableGroup above that gives the position; only the NAME is added (INVARIANTS #7).
                Row(
                    // The name goes LAST, as a clearing node - see SettingSwitch in AdvancedScreen.kt.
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
// A LANGUAGE PICKED HERE IS ONE THE MODE READS, SO IT IS TICKED AT ONCE (2026-11-21): the list ticks required
// languages only when it is built again, on the next screen, and until then a language that was unticked stayed
// off - its text went to another voice. Ticked now, saved like a tap on the Languages screen.
private fun tickPicked(context: android.content.Context, iso3: String) {
    val changed = synchronized(LangStore.languages) {
        var hit = false
        var index = 0
        while (index < LangStore.languages.size) {
            val entry = LangStore.languages[index]
            index++
            if (entry.iso3.equals(iso3, true)) { LangStore.setLanguageOn(iso3); hit = true }
        }
        hit
    }
    if (changed) LangStore.persistDisabled(context, later = true)
}
// A radio group rather than a dropdown (owner, 2026-08-27): four options are small enough that a list is faster than
// a menu. `title` is a real heading, so a reader can jump between the three groups, and it is the only thing
// naming the group - a plain Text with heading(), not a SectionHeader, because this is a group's NAME and not a
// section. A row is named by its OPTION ALONE ("Auto language", not "Numbers, Auto language"): the first
// version carried the group name on every row for Google's DuplicateSpeakableTextCheck, and the owner used it and
// rejected it (2026-08-27) - hearing "Numbers, Numbers, Numbers" down the list is noise, and the heading plus
// the selectableGroup's own position announcement carry the context. Answer a duplicate-name warning with the
// headings, never with the prefix.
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
                // Role, selected state and click are `selectable`'s; the name is the one thing added, as on the mode rows.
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
                // bodyMedium in `primary` (PaletteTokens.Primary80 #D0BCFF, 12.32:1 on the black page) for an option label; the
                // GROUP's title above keeps titleSmall in onSurfaceVariant, because it is a heading naming the group.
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
    // The four options and their order are AutoTTS's number_mode_* strings, and the index written to each static is
    // what d0.t re-types a segment with: 0 auto, 1 primary, 2 secondary, 3 specific. Neither may be reordered.
    val modeOptions = listOf(stringResource(R.string.reading_auto_language), stringResource(R.string.reading_primary_language),
        stringResource(R.string.reading_secondary_language), stringResource(R.string.reading_specific_language))
    // NO SectionHeader here (owner, 2026-09-03: "yah dono heading ko hata do"): the three groups below each carry
    // their own heading already, so a heading on top of them was a second level for the same content and heading
    // navigation stopped on it before every group. That is about the NAVIGATION, not the look, so the 2026-09-16
    // change to how a SectionHeader is drawn does not reopen it.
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
        LangStore.setReadingMode(mode)
        LangStore.ensureList(context, modeInt)
        val loadedCodes = ArrayList<String>()
        // Under the list monitor - see LangStore.replaceAll.
        synchronized(LangStore.languages) {
            var codeIdx = 0
            while (codeIdx < LangStore.languages.size) { loadedCodes.add(LangStore.languages[codeIdx].iso3); codeIdx++ }
        }
        val loadedLabels = LangStore.languageLabelsFor(if (mode == "google") EngineFinder.builtInEngine else null)
        Pair(loadedCodes, loadedLabels)
    }
    val codes = loaded.first
    val labels = loaded.second
    // The heading names the mode you opened. It used to read the generic "Mode Settings", so the window title was the
    // only thing saying which mode's settings these were.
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
                // NO SectionHeader here either (owner, 2026-09-03): both dropdowns are already named in full ("Preferred language
                // for Latin text"), so it only repeated them.
                LanguageChoice(stringResource(R.string.preferred_latin), codes, labels,
                    EasyVoiceTtsService.mixLatinLang) { EasyVoiceTtsService.mixLatinLang = it }
                LanguageChoice(stringResource(R.string.preferred_non_latin), codes, labels,
                    EasyVoiceTtsService.mixNonLatinLang) { EasyVoiceTtsService.mixNonLatinLang = it }
                ReadingSettings(codes, labels)
            }
            // onRadioButtonClicked assigns CommonSettings for every mode except google, which leaves it at the layout's gone.
            // Same for ReadingSettings above.
            if (mode != "google") {
                // Through the one component, for the same reason "Experimental" is: it introduces a group of settings, so it is a
                // section header, and a second hand-rolled heading style is how the two drift apart.
                SectionHeader(stringResource(R.string.other_options))
                LocaleSpanRow()
            }
        }
    }
}

// The two modes that are NEVER drawn as a row, and therefore never get a settings button either (owner, 2026-09-09):
// "none" because the owner had it removed outright, "google" because AutoTTS's own radio is gone from its
// layout. Both still EXIST in the store and in the service; only the UI refuses to show them. ONE list, read by
// ModesScreen's row loop and by MainScreen's settings FAB, so the button cannot outlive the row it belongs to.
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
        // This screen persists in onPause, so it must not run with unloaded statics: Android can restore it alone into a
        // fresh process. No-op whenever anything is already loaded (LangStore.ensureLoaded).
        LangStore.ensureLoaded(this)
        val mode = intent.getStringExtra("mode") ?: LangStore.readingMode()
        // NO setTitle HERE ANY MORE: the window already has a title from the manifest and a reader speaks it when the
        // window appears, so changing it during onCreate produced a SECOND window-state-changed event and therefore a
        // second announcement - the doubling the owner reported on 2026-09-04. The mode's own name is the screen's first
        // heading, "<Mode> settings", which is where the reader lands.
        setContent { EasyVoiceTheme { ModeSettingsScreen(mode) } }
    }
    override fun onPause() {
        LangStore.persistAll(this)
        super.onPause()
    }
}
