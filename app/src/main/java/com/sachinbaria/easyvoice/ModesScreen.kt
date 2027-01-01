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
// NONE MODE WAS DELETED (owner, 2026-12-30, through main), so an unknown name is no longer a mode: it resolves to the
// same mode an unset setting gets, google, exactly as `LangStore.readingMode()` answers an unknown integer.
// "Google TTS" is NOT mapped (owner, 2026-08-27): the mode is hidden, not converted. CODE_NOTES, MODES SCREEN SLICE.
fun modeIntOf(mode: String): Int =
    when (mode) { "auto" -> 2; "google" -> 3; "mix" -> 4; else -> 3 }
// THE MODE'S SETTINGS ARE REACHED FROM THE FAB, NOT FROM A BUTTON IN THE ROW (owner, 2026-09-09): on the selected row its position moved every time the mode changed. CODE_NOTES, MODES SCREEN SLICE.
@Composable
fun ModesScreen(
    refreshKey: Int,
    onModeChanged: (String) -> Unit
) {
    val context = LocalContext.current
    var selectedMode by remember { mutableStateOf(LangStore.readingMode()) }
    val haptic = LocalHapticFeedback.current
    // EACH MODE'S OWN LIST, SNAPSHOTTED (owner, 2027-01-01, through main): every mode's settings are drawn under it now,
    // and a mode's language list is built by ensureList for that mode. The store keeps ONE list, so the last build wins -
    // so each section's codes and labels are copied here, and the SELECTED mode's list is built again last, which is the
    // list the rest of the app reads. Without that last call, drawing the Modes tab would leave the store on another
    // mode's list.
    val sectionLists = remember(refreshKey, selectedMode) {
        val out = HashMap<String, Pair<List<String>, List<String>>>()
        for (spec in modeRowSpecs) {
            val mode = spec.first
            if (mode in HIDDEN_MODES) continue
            LangStore.ensureList(context, modeIntOf(mode))
            out[mode] = Pair(LangStore.languageCodesFor(null), LangStore.languageLabelsFor(null))
        }
        LangStore.ensureList(context, modeIntOf(selectedMode))
        out
    }
    LaunchedEffect(refreshKey) {
        val mode = LangStore.readingMode()
        selectedMode = mode
        LangStore.setReadingMode(mode)
        LangStore.ensureList(context, modeIntOf(mode))
        onModeChanged(mode)
    }
    ResponsiveContent {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .selectableGroup()
        ) {
            SectionHeader(stringResource(R.string.modes_header))
            for (spec in modeRowSpecs) {
                val mode = spec.first
                // Google TTS is NEVER a row, like None: when google IS the mode - the default on a fresh install - the list shows no checked radio at all. CODE_NOTES, MODES SCREEN SLICE.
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
                // `selectable` is the control and `selectableGroup` gives the position; only the NAME is added (INVARIANTS #7). CODE_NOTES, MODES SCREEN SLICE.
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
                // THE MODE'S SETTINGS, UNDER THE MODE (owner, 2027-01-01, through main): the button that opened them on a
                // screen of its own is gone, and the heading and rows sit here, after the description, exactly as that
                // screen drew them. Nothing is relabelled or reordered.
                val lists = sectionLists[mode]
                if (lists != null) ModeSettingsSection(mode, lists.first, lists.second)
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
// A LANGUAGE PICKED HERE IS ONE THE MODE READS, SO IT IS TICKED AT ONCE (2026-11-21): the list ticks required languages only when it is built again. CODE_NOTES, MODES SCREEN SLICE.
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
// A radio group rather than a dropdown (owner, 2026-08-27): four options, and a row is named by its OPTION ALONE - answer a duplicate-name warning with the headings, never with a prefix. CODE_NOTES, MODES SCREEN SLICE.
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
                // Role, selected state and click are `selectable`'s; only the name is added, as on the mode rows. CODE_NOTES, MODES SCREEN SLICE.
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
                // An option label is bodyMedium in `primary` (12.32:1 on the black page); the group's title stays titleSmall, because it is a heading. CODE_NOTES, MODES SCREEN SLICE.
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
    // The four options and their order are AutoTTS's number_mode_* strings, and the index written to each static is what d0.t re-types a segment with: 0 auto, 1 primary, 2 secondary, 3 specific. NEITHER MAY BE REORDERED. CODE_NOTES, MODES SCREEN SLICE.
    val modeOptions = listOf(stringResource(R.string.reading_auto_language), stringResource(R.string.reading_primary_language),
        stringResource(R.string.reading_secondary_language), stringResource(R.string.reading_specific_language))
    // NO SectionHeader here (owner, 2026-09-03): the three groups carry their own headings, so it was a second level for the same content. About the NAVIGATION, not the look. CODE_NOTES, MODES SCREEN SLICE.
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
/** ONE MODE'S SETTINGS, AS A BLOCK: the heading the screen used to carry, then exactly the rows it drew, in the same
 *  order and with the same labels. It no longer loads anything and no longer sets the reading mode - the Modes tab draws
 *  one of these under each mode, and a section that wrote the mode would move the user's selection as it was drawn
 *  (owner, 2027-01-01, through main: the button that opened these is gone, the settings sit under their mode). */
@Composable
fun ModeSettingsSection(mode: String, codes: List<String>, labels: List<String>) {
    val modeTitle = modeRowSpecs.firstOrNull { it.first == mode }?.second
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SectionHeader(if (modeTitle == null) stringResource(R.string.mode_settings)
                      else stringResource(R.string.mode_settings_of, stringResource(modeTitle)))
        if (mode == "auto" || mode == "google") {
            LanguageChoice(stringResource(R.string.preferred_language), codes, labels,
                EasyVoiceTtsService.autoLang) { EasyVoiceTtsService.autoLang = it }
        }
        if (mode == "mix") {
            // NO SectionHeader here either (owner, 2026-09-03): both dropdowns are already named in full, so it only repeated them. CODE_NOTES, MODES SCREEN SLICE.
            LanguageChoice(stringResource(R.string.preferred_latin), codes, labels,
                EasyVoiceTtsService.mixLatinLang) { EasyVoiceTtsService.mixLatinLang = it }
            LanguageChoice(stringResource(R.string.preferred_non_latin), codes, labels,
                EasyVoiceTtsService.mixNonLatinLang) { EasyVoiceTtsService.mixNonLatinLang = it }
            ReadingSettings(codes, labels)
        }
        // onRadioButtonClicked assigns CommonSettings for every mode except google, which leaves it at the layout's gone - same for ReadingSettings. CODE_NOTES, MODES SCREEN SLICE.
        if (mode != "google") {
            // Through the one component, for the same reason "Experimental" is: it introduces a group, and a second hand-rolled heading style is how the two drift apart. CODE_NOTES, MODES SCREEN SLICE.
            SectionHeader(stringResource(R.string.other_options))
            LocaleSpanRow()
        }
    }
}

// THE ONE MODE NEVER DRAWN AS A ROW, and never given a settings button: "google" still exists in the store and the service, and ONE list is read by this screen's row loop and MainScreen's FAB. "none" was the other until it was deleted (owner, 2026-12-30, through main). CODE_NOTES, MODES SCREEN SLICE.
val HIDDEN_MODES = setOf("google")
// Each mode's key, its name and its description (res/values/strings.xml).
val modeRowSpecs = listOf(
    Triple("auto", R.string.mode_auto, R.string.mode_auto_description),
    Triple("google", R.string.mode_google, R.string.mode_google_description),
    Triple("mix", R.string.mode_mix, R.string.mode_mix_description)
)

