package com.sachinbaria.easyvoice

// ==========================================================================
//  PER-APP VOICE: ITS OWN TAB AND ITS OWN SCREENS (owner, 2026-11-10: "per app
//  voice iske liye Hamen Ek alag sa hi tab Rakhna chahie aur alag Sahi setup
//  ... add application ka button ... jaise ki language ki list khulati Hai
//  vaise ki vaise Hi Ek application ki list ... chuni Hui app ke andar Jaenge
//  to add language iska Ek button ... more action button ke sath ... TTS select
//  karo ... variant select karo ... slider").
//
//  The same shape as the main setup, one level down:
//    Per-app voice tab      the switch, usage access, the chosen apps
//                           (ConfigurationScreen's list), Add app
//    Add app (AppsActivity) every launchable app, ticked like Languages
//    an app (AppConfig...)  its languages with their voices and More actions,
//                           Add language
//    its Add language       the Configuration tab's languages, ticked
//    a language             VoiceSetupActivity with the app: engine and voice,
//                           variant, Test, speed, volume, pitch
//
//  The speaking side is EasyVoiceTtsService.onSynthesizeTextImpl (appSetup,
//  appChunkVoices); the storage is LangStore's per-app block. Which app is in
//  front is read on the phone only (UsageStatsManager, the user's own Usage
//  Access grant), and only while the switch is on.
// ==========================================================================

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.util.Locale

// The user's launchable apps for the Add app list, as (package, label), sorted
// by label. Made visible by the manifest's MAIN/LAUNCHER <queries>, the
// documented alternative to QUERY_ALL_PACKAGES. Easy Voice itself is left out.
fun launcherApps(ctx: Context): List<Pair<String, String>> {
    val pm = ctx.packageManager
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    @Suppress("DEPRECATION")
    val found = try { pm.queryIntentActivities(intent, 0) } catch (_: Throwable) { emptyList() }
    return found.asSequence()
        .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
        .filter { it.first != ctx.packageName }
        .distinctBy { it.first }
        .sortedBy { it.second.lowercase(Locale.getDefault()) }
        .toList()
}

// An app's name, or its package when it is not installed any more.
fun appLabel(pm: PackageManager, pkg: String): String =
    try {
        @Suppress("DEPRECATION")
        val info = pm.getApplicationInfo(pkg, 0)
        pm.getApplicationLabel(info).toString()
    } catch (_: Throwable) { pkg }

// "Hindi (hin)": the name the Configuration tab gives a language.
fun appLanguageLabel(iso3: String): String {
    val known = synchronized(LangStore.languages) {
        var name = ""
        for (index in 0 until LangStore.languages.size) {
            val entry = LangStore.languages[index]
            if (entry.iso3 == iso3) { name = entry.displayName; break }
        }
        name
    }
    val name = known.ifEmpty {
        try { LangStore.languageListName(localeOf(iso3), iso3) } catch (_: Exception) { "" }
    }.ifEmpty { iso3 }
    return "$name ($iso3)"
}

// ---------------------------------------------------------------------------
//  THE TAB
// ---------------------------------------------------------------------------
// The switch, usage access while it is missing, and the chosen apps -- the
// Configuration tab's own list, one row per app, its languages under its name.
// Tapping an app opens its setup; More actions deletes it or takes it off.
@Composable
fun PerAppScreen(modeRefresh: Int, onOpenApp: (String) -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    var on by remember(modeRefresh) { mutableStateOf(EasyVoiceTtsService.perAppVoiceFlag) }
    // Read again when the screen comes back (modeRefresh), so returning from
    // Settings with access granted takes the button away at once.
    val hasAccess = remember(modeRefresh, on) { EasyVoiceTtsService.hasUsageAccess(context) }
    var changed by remember { mutableIntStateOf(0) }
    val setups = remember(modeRefresh, changed) { EasyVoiceTtsService.perAppSetups.values.toList() }
    val labels = remember(setups) { setups.map { appLabel(context.packageManager, it.pkg) } }
    val noLanguages = stringResource(R.string.per_app_no_languages)
    val statuses = remember(setups, noLanguages) {
        setups.map { setup ->
            if (setup.langs.isEmpty()) noLanguages
            else setup.langs.joinToString(", ") { appLanguageLabel(it.iso3).substringBefore(" (") }
        }
    }
    val usageAccess = stringResource(R.string.per_app_usage_access)
    ConfigurationScreen(
        labels = labels,
        engines = List(setups.size) { "" },
        onLanguage = { index -> setups.getOrNull(index)?.let { onOpenApp(it.pkg) } },
        onDeleteConfiguration = { index ->
            setups.getOrNull(index)?.let { setup ->
                LangStore.deleteAppSetup(context, setup.pkg)
                Toast.makeText(context, resources.getString(R.string.toast_configuration_deleted, labels[index]), Toast.LENGTH_SHORT).show()
                changed++
            }
        },
        onDisable = { index ->
            setups.getOrNull(index)?.let { setup ->
                LangStore.setChosenApps(context, EasyVoiceTtsService.perAppSetups.keys.filter { it != setup.pkg })
                Toast.makeText(context, resources.getString(R.string.per_app_removed, labels[index]), Toast.LENGTH_SHORT).show()
                changed++
            }
        },
        header = stringResource(R.string.per_app_voice_header),
        intro = "",
        empty = stringResource(R.string.per_app_no_apps),
        disableLabel = stringResource(R.string.per_app_remove_app),
        statuses = statuses,
        clickLabel = stringResource(R.string.per_app_open),
        showVoiceData = false,
        listHeader = stringResource(R.string.per_app_apps_header),
        topContent = {
            SettingSwitch(
                label = stringResource(R.string.per_app_voice),
                checked = on
            ) { picked -> on = picked; LangStore.persistPerAppFlag(context, picked) }
            SettingDescription(stringResource(R.string.per_app_voice_description))
            if (on && !hasAccess) {
                SettingDescription(stringResource(R.string.per_app_usage_access_description))
                EvButton(usageAccess, Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    try {
                        context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                    } catch (_: Throwable) {
                        Toast.makeText(context, usageAccess, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    )
}

// ---------------------------------------------------------------------------
//  A TICK LIST, THE LANGUAGES SCREEN'S OWN SHAPE
// ---------------------------------------------------------------------------
// Heading, a line of help, Select all / Clear all / the filter chip, the search
// field, then one checkbox row per item -- the Add language screen's pieces
// (LanguageCheckRow, the capped header, the same empty messages), for a list
// that is not the main language list. `onChanged` runs after every change and
// reads `checked` itself.
@Composable
fun CheckListScreen(
    header: String,
    intro: String,
    labels: List<String>,
    checked: SnapshotStateList<Boolean>,
    filterLabel: String,
    searchLabel: String,
    noneSelected: String,
    noMatch: String,
    nothingToList: String,
    onChanged: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    var query by rememberSaveable { mutableStateOf("") }
    var showSelectedOnly by rememberSaveable { mutableStateOf(false) }
    val locale = LocalLocale.current.platformLocale
    val lowerLabels = remember(labels, locale) { labels.map { it.lowercase(locale) } }
    val lowerQuery = query.lowercase(locale)
    val visibleIdx = labels.indices.filter { index ->
        (query.isEmpty() || lowerLabels[index].contains(lowerQuery)) &&
            (!showSelectedOnly || (index < checked.size && checked[index]))
    }
    ResponsiveContent {
        Column(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = if (evIsCompactHeight()) 140.dp else 280.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                SectionHeader(header)
                Text(
                    text = intro,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    EvButton(
                        stringResource(R.string.select_all),
                        Modifier.weight(1f),
                        onClick = {
                            for (index in visibleIdx) if (index < checked.size) checked[index] = true
                            onChanged()
                        }
                    )
                    EvButton(
                        stringResource(R.string.clear_all),
                        Modifier.weight(1f),
                        onClick = {
                            for (index in visibleIdx) if (index < checked.size) checked[index] = false
                            onChanged()
                        }
                    )
                    // The Languages screen's "My languages" chip, for this list:
                    // the check in the label slot keeps the chip one node.
                    FilterChip(
                        selected = showSelectedOnly,
                        onClick = {
                            showSelectedOnly = !showSelectedOnly
                            haptic.toggled(showSelectedOnly)
                        },
                        label = {
                            if (showSelectedOnly) {
                                Icon(
                                    painterResource(R.drawable.ic_check),
                                    contentDescription = null,
                                    modifier = Modifier.size(FilterChipDefaults.IconSize)
                                )
                                Spacer(Modifier.width(8.dp))
                            }
                            SilentText(filterLabel)
                        },
                        modifier = Modifier.weight(1f).semantics { contentDescription = filterLabel }
                    )
                }
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text(searchLabel) },
                    singleLine = true,
                    leadingIcon = { Icon(painterResource(R.drawable.ic_search), contentDescription = null) },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            val clearSearch = stringResource(R.string.clear_search)
                            IconButton(
                                onClick = { query = "" },
                                modifier = Modifier.semantics { contentDescription = clearSearch }
                            ) {
                                Icon(painterResource(R.drawable.ic_close), contentDescription = null)
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
            // Never a screen with nothing to perceive: an empty list, a filter
            // with nothing ticked and a search that matches nothing each say so.
            if (labels.isEmpty() || visibleIdx.isEmpty()) {
                Text(
                    text = if (labels.isEmpty()) nothingToList else if (showSelectedOnly) noneSelected else noMatch,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
            // Only rows in the list, so the LazyColumn's own count is the
            // number of items.
            LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f)) {
                items(visibleIdx.size) { position ->
                    val index = visibleIdx[position]
                    LanguageCheckRow(labels[index], index < checked.size && checked[index], position) { picked ->
                        if (index < checked.size) { checked[index] = picked; onChanged() }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
//  ADD APP
// ---------------------------------------------------------------------------
class AppsActivity : EvActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LangStore.ensureLoaded(this)
        setContent { EasyVoiceTheme { AppsScreen() } }
    }
}

@Composable
fun AppsScreen() {
    val context = LocalContext.current
    val apps = remember { launcherApps(context) }
    val listed = remember(apps) { apps.map { it.first }.toHashSet() }
    val labels = remember(apps) { apps.map { it.second } }
    val checked = remember {
        mutableStateListOf<Boolean>().also { list ->
            val chosen = EasyVoiceTtsService.perAppSetups.keys
            for (app in apps) list.add(chosen.contains(app.first))
        }
    }
    CheckListScreen(
        header = stringResource(R.string.apps_header),
        intro = stringResource(R.string.apps_intro),
        labels = labels,
        checked = checked,
        filterLabel = stringResource(R.string.my_apps),
        searchLabel = stringResource(R.string.search_apps),
        noneSelected = stringResource(R.string.no_apps_selected),
        noMatch = stringResource(R.string.no_apps_match),
        nothingToList = stringResource(R.string.no_apps_found)
    ) {
        // The chosen apps in the order they were chosen. One that is not on
        // this list any more (uninstalled) stays until it is removed on the tab.
        val ticked = apps.indices.filter { it < checked.size && checked[it] }.map { apps[it].first }
        val tickedSet = ticked.toHashSet()
        val kept = EasyVoiceTtsService.perAppSetups.keys.filter { it !in listed || it in tickedSet }
        val keptSet = kept.toHashSet()
        LangStore.setChosenApps(context, kept + ticked.filter { it !in keptSet })
    }
}

// ---------------------------------------------------------------------------
//  ONE APP: ITS LANGUAGES AND THEIR VOICES
// ---------------------------------------------------------------------------
class AppConfigActivity : EvActivity() {
    private var refresh by mutableIntStateOf(0)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LangStore.ensureLoaded(this)
        val pkg = intent.getStringExtra("app_pkg").orEmpty()
        val name = appLabel(packageManager, pkg)
        setContent { EasyVoiceTheme { AppConfigScreen(pkg, name, refresh) } }
    }
    // Back from a language's voice or from the language list: show what changed.
    override fun onResume() {
        super.onResume()
        refresh++
    }
}

@Composable
fun AppConfigScreen(pkg: String, appName: String, refresh: Int) {
    val context = LocalContext.current
    val resources = LocalResources.current
    var changed by remember { mutableIntStateOf(0) }
    val voices = remember(refresh, changed) { EasyVoiceTtsService.perAppSetups[pkg]?.langs ?: emptyList() }
    val labels = remember(voices) { voices.map { appLanguageLabel(it.iso3) } }
    // The engine of a language with a voice of the app's own; "" -> "Main voice".
    val engines = voices.map { if (it.configured()) it.enginePkg else "" }
    val addLanguage = stringResource(R.string.add_language)
    Scaffold(
        floatingActionButton = {
            // The Configuration tab's Add language button, for this app.
            ExtendedFloatingActionButton(
                onClick = { context.startActivity(Intent(context, AppLanguagesActivity::class.java).putExtra("app_pkg", pkg)) },
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.semantics { contentDescription = addLanguage },
            ) { FabLabel(R.drawable.ic_add, addLanguage) }
        }
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding)) {
            ConfigurationScreen(
                labels = labels,
                engines = engines,
                onLanguage = { index ->
                    context.startActivity(Intent(context, VoiceSetupActivity::class.java)
                        .putExtra("app_pkg", pkg).putExtra("lang_index", index))
                },
                onDeleteConfiguration = { index ->
                    voices.getOrNull(index)?.let { voice ->
                        LangStore.clearAppLangVoice(context, pkg, voice.iso3)
                        Toast.makeText(context, resources.getString(R.string.toast_configuration_deleted, labels[index]), Toast.LENGTH_SHORT).show()
                        changed++
                    }
                },
                onDisable = { index ->
                    voices.getOrNull(index)?.let { voice ->
                        LangStore.setAppLanguages(context, pkg, voices.map { it.iso3 }.filter { it != voice.iso3 })
                        Toast.makeText(context, resources.getString(R.string.per_app_removed, labels[index]), Toast.LENGTH_SHORT).show()
                        changed++
                    }
                },
                header = stringResource(R.string.app_voices_header, appName),
                intro = stringResource(R.string.app_voices_list_intro),
                empty = stringResource(R.string.app_languages_empty),
                disableLabel = stringResource(R.string.app_remove_language),
                notSetUpLabel = stringResource(R.string.app_voice_main)
            )
        }
    }
}

// ---------------------------------------------------------------------------
//  ONE APP'S ADD LANGUAGE
// ---------------------------------------------------------------------------
// The choices are the Configuration tab's languages: those are the ones Easy
// Voice detects, so a voice for any other could never be heard. A language the
// app still has but the main list has lost stays listed, so it can be unticked.
class AppLanguagesActivity : EvActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LangStore.ensureLoaded(this)
        val pkg = intent.getStringExtra("app_pkg").orEmpty()
        val name = appLabel(packageManager, pkg)
        setContent { EasyVoiceTheme { AppLanguagesScreen(pkg, name) } }
    }
}

@Composable
fun AppLanguagesScreen(pkg: String, appName: String) {
    val context = LocalContext.current
    val choices = remember {
        val modeInt = modeIntOf(LangStore.readingMode())
        // Rebuilds the list exactly as the Configuration tab does, and walks it
        // the same way, so the codes line up with the labels.
        val labels = voiceLanguageLabels(context, modeInt)
        val codes = voiceLanguageCodes(modeInt)
        val out = ArrayList<Pair<String, String>>()
        for (index in codes.indices) out.add(codes[index] to labels.getOrElse(index) { appLanguageLabel(codes[index]) })
        for (voice in EasyVoiceTtsService.perAppSetups[pkg]?.langs ?: emptyList()) {
            if (out.none { it.first == voice.iso3 }) out.add(voice.iso3 to appLanguageLabel(voice.iso3))
        }
        out
    }
    val labels = remember(choices) { choices.map { it.second } }
    val checked = remember {
        mutableStateListOf<Boolean>().also { list ->
            val mine = EasyVoiceTtsService.perAppSetups[pkg]?.langs?.map { it.iso3 }?.toHashSet() ?: HashSet()
            for (choice in choices) list.add(choice.first in mine)
        }
    }
    CheckListScreen(
        header = stringResource(R.string.app_languages_header, appName),
        intro = stringResource(R.string.app_languages_intro),
        labels = labels,
        checked = checked,
        filterLabel = stringResource(R.string.my_languages),
        searchLabel = stringResource(R.string.search_languages),
        noneSelected = stringResource(R.string.no_languages_selected),
        noMatch = stringResource(R.string.no_languages_match),
        nothingToList = stringResource(R.string.app_languages_none)
    ) {
        // The app's languages in the order they were ticked.
        val ticked = choices.indices.filter { it < checked.size && checked[it] }.map { choices[it].first }
        val tickedSet = ticked.toHashSet()
        val kept = (EasyVoiceTtsService.perAppSetups[pkg]?.langs ?: emptyList()).map { it.iso3 }.filter { it in tickedSet }
        val keptSet = kept.toHashSet()
        LangStore.setAppLanguages(context, pkg, kept + ticked.filter { it !in keptSet })
    }
}

// ---------------------------------------------------------------------------
//  ONE LANGUAGE'S VOICE IN ONE APP
// ---------------------------------------------------------------------------
// The language's own voice screen, for an app: the same voices (plus "Main
// voice", which means none of the app's own), variant, Test, the three sliders
// and Default, and Previous/Next through the app's languages. Every change goes
// to the app's voice object the service reads (LangStore.appVoice), looked up
// afresh each time; picks are saved at once, the sliders when the screen is
// left or the language changes (VoiceSetupActivity).
@Composable
fun AppVoiceScreen(appPkg: String, appName: String, langIndex: Int, total: Int, onNavigate: (Int) -> Unit,
                   sampleProvider: ((String, Locale, () -> Unit) -> String?)? = null,
                   testTtsProvider: () -> TextToSpeech?) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val iso3 = remember { EasyVoiceTtsService.perAppSetups[appPkg]?.langs?.getOrNull(langIndex)?.iso3 }
    if (iso3 == null) {
        ResponsiveContent {
            Column(modifier = Modifier.fillMaxWidth()) {
                SectionHeader(stringResource(R.string.voices_header))
                Text(
                    text = stringResource(R.string.voices_none),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(16.dp)
                )
            }
        }
        return
    }
    fun current(): LangStore.AppLangVoice? = LangStore.appVoice(appPkg, iso3)
    val startVoice = remember { current() }
    var voiceRows by remember { mutableStateOf(VoiceRows.loadForApp(context, iso3, startVoice)) }
    var voiceIndex by remember { mutableIntStateOf(0) }
    var variantOptions by remember { mutableStateOf(VoiceRows.variantsFor(voiceRows, startVoice?.variant ?: "*Default")) }
    var variantIndex by remember { mutableIntStateOf(0) }
    var speed by remember { mutableIntStateOf(startVoice?.speed ?: 100) }
    var volume by remember { mutableIntStateOf(startVoice?.volume ?: 100) }
    var pitch by remember { mutableIntStateOf(startVoice?.pitch ?: 100) }
    val voiceLabels = voiceRows.map { VoiceRows.label(context, it, R.string.app_voice_main) }
    val languageLabel = remember { appLanguageLabel(iso3) }
    ResponsiveContent {
        Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            SectionHeader(stringResource(R.string.app_language_voices, languageLabel, appName))
            Text(
                text = stringResource(R.string.app_voices_intro),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )
            LabeledDropdown(stringResource(R.string.choose_voice), voiceLabels, voiceIndex) { picked ->
                if (picked != 0 && picked < voiceRows.size) {
                    voiceRows = VoiceRows.pickForApp(voiceRows, picked)
                    voiceIndex = 0
                    val first = voiceRows.firstOrNull()
                    current()?.let { voice ->
                        if (first == null) { voice.enginePkg = ""; voice.localeTag = "" }
                        else { voice.enginePkg = first.pkg; voice.localeTag = first.locale.toString() }
                    }
                    variantOptions = VoiceRows.variantsFor(voiceRows, current()?.variant ?: "*Default")
                    variantIndex = 0
                    LangStore.persistAppLangVoice(context, appPkg, iso3)
                }
            }
            if (voiceRows.firstOrNull() != null) {
                if (variantOptions.isNotEmpty()) {
                    val variantDefault = stringResource(R.string.variant_default)
                    LabeledDropdown(stringResource(R.string.choose_variant), variantOptions.map { if (it == "*Default") variantDefault else it }, variantIndex) { picked ->
                        variantIndex = picked
                        if (picked < variantOptions.size) {
                            current()?.variant = variantOptions[picked]
                            LangStore.persistAppLangVoice(context, appPkg, iso3)
                        }
                    }
                }
                EvButton(
                    stringResource(R.string.test_voice),
                    Modifier.align(Alignment.CenterHorizontally).padding(horizontal = 16.dp, vertical = 8.dp),
                    R.drawable.ic_play_arrow,
                    onClick = {
                        try {
                            VoiceRows.speakTest(voiceRows, current()?.variant ?: "*Default", iso3, testTtsProvider(), sampleProvider, appPkg)
                        } catch (_: Exception) {
                            Toast.makeText(context, resources.getString(R.string.toast_test_error), Toast.LENGTH_SHORT).show()
                        }
                    }
                )
                ValueSlider(stringResource(R.string.speed), speed, 500) { picked -> speed = picked; current()?.speed = picked }
                ValueSlider(stringResource(R.string.volume), volume, 100) { picked -> volume = picked; current()?.volume = picked }
                ValueSlider(stringResource(R.string.pitch), pitch, 200) { picked -> pitch = picked; current()?.pitch = picked }
                EvButton(
                    stringResource(R.string.default_voice_settings),
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    R.drawable.ic_restore,
                    outlined = true,
                    onClick = {
                        speed = 100
                        volume = 100
                        pitch = 100
                        current()?.let { voice -> voice.speed = 100; voice.volume = 100; voice.pitch = 100 }
                    }
                )
            } else {
                Text(
                    text = stringResource(R.string.app_voice_uses_main),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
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
