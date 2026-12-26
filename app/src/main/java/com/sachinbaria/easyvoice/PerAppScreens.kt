package com.sachinbaria.easyvoice

// ==========================================================================
//  PER-APP VOICE: ITS OWN TAB AND ITS OWN SCREENS (owner, 2026-11-10: "per app
//  voice iske liye Hamen Ek alag sa hi tab Rakhna chahie aur alag Sahi setup
//  ... add application ka button ... jaise ki language ki list khulati Hai
//  vaise ki vaise Hi Ek application ki list ... chuni Hui app ke andar Jaenge
//  to add language iska Ek button ... more action button ke sath ... TTS select
//  karo ... variant select karo ... slider").
//
//  The same shape as the main setup, one level down -- and since the second
//  pass the same SCREENS (owner, same day: "extra screen banane ki jarurat Kyon
//  Padi ... add language per click karta hun to ... Puri list aani chahie ...
//  voice setup wali Jo screen Hai vaise hi aani chahie ... sare option Sab
//  Kuchh"):
//    Per-app voice tab      the switch, usage access, the chosen apps
//                           (ConfigurationScreen's list), Add app
//    Add app (AppsActivity) every launchable app, ticked like Languages
//    an app (AppConfig...)  its languages with their voices and the same More
//                           actions as a language, Add language
//    its Add language       LanguagesActivity with the app: the main Add
//                           language screen, every language, the app's ticks
//    a language             VoiceSetupActivity with the app: the main voice
//                           screen, every option, the app's voice
//
//  The speaking side is EasyVoiceTtsService.onSynthesizeTextImpl (appSetup,
//  appChunkVoices); the storage is LangStore's per-app block. Which app is in
//  front is read on the phone only (UsageStatsManager, the user's own Usage
//  Access grant), and only while the switch is on.
// ==========================================================================

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// The user's launchable apps for the Add app list, as (package, label), sorted
// by label. Made visible by the manifest's MAIN/LAUNCHER <queries>, the
// documented alternative to QUERY_ALL_PACKAGES. Easy Voice itself is left out.
//
// It reads every app's label, i.e. every app's resources: on a slow phone that
// takes seconds, so AppsScreen runs it OFF the main thread (2026-11-11; it ran
// in composition, and the screen stood still until it was done).
//
// KEPT IN MEMORY (owner, 2026-11-19: "Ram mein le jaane layak"): the list and
// every app's name are read once per process, for the phone language they
// were read in, and forgotten when any app is installed, updated or removed
// (AppNames.forget, from EngineFinder's package receiver, which lives as long
// as the process). Add app showed "Reading the apps on this phone" on every
// open, and the App configuration tab read each configured app's name again
// on every refresh.
object AppNames {
    @Volatile private var apps: Pair<String, List<Pair<String, String>>>? = null
    private val labels = java.util.concurrent.ConcurrentHashMap<String, Pair<String, String>>()
    private fun language(): String = Locale.getDefault().toLanguageTag()
    // The list if memory holds it for the phone's language now, else null.
    fun cachedLauncherApps(): List<Pair<String, String>>? = apps?.takeIf { it.first == language() }?.second
    fun launcherApps(ctx: Context): List<Pair<String, String>> {
        cachedLauncherApps()?.let { return it }
        val tag = language()
        val list = readLauncherApps(ctx)
        apps = tag to list
        return list
    }
    fun label(pm: PackageManager, pkg: String): String {
        val tag = language()
        labels[pkg]?.let { if (it.first == tag) return it.second }
        val label = readAppLabel(pm, pkg)
        labels[pkg] = tag to label
        return label
    }
    // Any app installed, updated or removed: the list goes, and that app's name.
    fun forget(pkg: String) {
        apps = null
        labels.remove(pkg)
    }
}
private fun readLauncherApps(ctx: Context): List<Pair<String, String>> {
    val pm = ctx.packageManager
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    // ONE CALL, THE ONE THAT EXISTS ON EVERY LEVEL THIS APP INSTALLS ON (2026-12-23).
    // This used to branch at API 33 for the ResolveInfoFlags form, on the belief that
    // the int form was deprecated there. It is not: read in AOSP's PackageManager.java
    // (refs/heads/main), neither queryIntentActivities(Intent, int) nor
    // getApplicationInfo(String, int) carries @Deprecated, and the flags form's own
    // javadoc says what it is for - "use queryIntentActivities(Intent,
    // ResolveInfoFlags) when long flags are needed". Flags 0 is not a long flag, and
    // the same int call with no suppression already compiled in this module
    // (EngineFinder.isInstalled, ConfigurationScreen's resolveActivity), which is what
    // settled it. So the branch and its two helpers are gone rather than kept beside
    // a call that never needed them.
    val found = try { pm.queryIntentActivities(intent, 0) } catch (_: Throwable) { emptyList() }
    // In the phone language's alphabetical order: java.text.Collator, as the
    // language list is sorted (LangStore.sortedByName), not lowercased text
    // compared character by character, which put every accented or non-Latin
    // name after "z" (owner, 2026-11-19: the library's way, not a hand-made one).
    val collator = java.text.Collator.getInstance(Locale.getDefault())
    return found.asSequence()
        .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
        .filter { it.first != ctx.packageName }
        .distinctBy { it.first }
        .sortedWith(compareBy(collator) { it.second })
        .toList()
}

// An app's name, or its package when it is not installed any more (kept in
// memory, see AppNames).
fun appLabel(pm: PackageManager, pkg: String): String = AppNames.label(pm, pkg)
private fun readAppLabel(pm: PackageManager, pkg: String): String =
    try { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() } catch (_: Throwable) { pkg }

// A language's name: the row's (the language index), else the language's own
// (kept per phone language), both from memory (2026-11-19); its code at worst.
fun appLanguageName(iso3: String): String = (LangStore.nameOf(iso3) ?: "").ifEmpty {
    try { LangStore.languageNames(localeOf(iso3)).listName } catch (_: Exception) { "" }
}.ifEmpty { iso3 }

// "Hindi (hin)": the name the Configuration tab gives a language.
fun appLanguageLabel(iso3: String): String = "${appLanguageName(iso3)} ($iso3)"

// NAMES AS A LIST, IN THE PHONE LANGUAGE'S OWN WAY (owner, 2026-11-20): "Hindi,
// Marathi and Nepali"; in Hindi "हिन्दी, मराठी और नेपाली" -- android.icu's
// ListFormatter, which is what a screen reader then says. It is Android 8's (API
// 26); below it the names are joined with commas, as before.
fun namesAsList(names: List<String>, locale: Locale): String =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) listFormat26(names, locale) else names.joinToString(", ")

@androidx.annotation.RequiresApi(Build.VERSION_CODES.O)
private fun listFormat26(names: List<String>, locale: Locale): String =
    android.icu.text.ListFormatter.getInstance(locale).format(names)

// ---------------------------------------------------------------------------
//  THE TAB
// ---------------------------------------------------------------------------
// The switch, usage access while it is missing, and the chosen apps -- the
// Configuration tab's own list, one row per app, its languages under its name.
// Tapping an app opens its setup; More actions deletes it or takes it off.
// USAGE ACCESS OPENS EASY VOICE'S OWN PAGE, NOT THE LIST (owner,
// 2026-11-12: "Puri app ki list khulati hai ... mujhe aisa Nahin chahie Direct
// Access"). Read in AOSP's Settings, not assumed: its manifest has TWO activities
// for android.settings.USAGE_ACCESS_SETTINGS -- Settings$UsageAccessSettingsActivity
// (no <data>: the list of every app that asks for usage access) and, since
// Android 10 (in android-10.0.0_r1, still in main), Settings$AppUsageAccessSettings-
// Activity with <data android:scheme="package"/>, whose fragment is
// UsageAccessDetails: that one app's switch. AppInfoBase.retrieveAppEntry takes
// the package from intent.getData().getSchemeSpecificPart(). An intent with data
// cannot match a filter that has no <data> (IntentFilter.matchData), so on
// Android 7-9, or a maker's Settings without that page, the first start throws
// ActivityNotFoundException and the list opens as before. Starting an activity
// is not limited by package visibility, so no <queries> entry is needed.
// False when neither page could be opened.
private fun openUsageAccess(context: Context): Boolean {
    try {
        context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
        return true
    } catch (_: Throwable) { }
    return try {
        context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        true
    } catch (_: Throwable) { false }
}

@Composable
fun PerAppScreen(modeRefresh: Int, onOpenApp: (String) -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    // THE SWITCH ASKS FOR USAGE ACCESS ITSELF (owner, 2026-11-19: "switch chalu
    // karne ke time per hi a Jana chahie ... alag se button aur alag se yah thoda
    // time kharab karta hai"). Android has no dialog for this permission:
    // PACKAGE_USAGE_STATS is signature|privileged|development|appop|retailDemo
    // (frameworks/base core/res/AndroidManifest.xml, main: "device can grant
    // permission through the Settings application"), so its page IS the request.
    // Turning the switch on without access opens Easy Voice's own page at once.
    // When the screen comes back (ON_RESUME: back from that page, or the app
    // opened again) with the switch on and no access, the switch is turned off
    // and a short message says why: a switch that says On while nothing can work
    // would tell a screen reader the wrong thing. ON_RESUME, not modeRefresh: a
    // scan can finish while the page is in front, and that must not turn the
    // switch off under the user.
    var accessOff by remember { mutableIntStateOf(0) }
    var on by remember(modeRefresh, accessOff) { mutableStateOf(EasyVoiceTtsService.perAppVoiceFlag) }
    // lifecycle-runtime-compose's own effect (owner, 2026-11-19: "manual code
    // likhane ki jarurat nahin hai"): it runs the block at every ON_RESUME of
    // the screen's LocalLifecycleOwner, which is what a hand-written walk to the
    // activity behind LocalContext + DisposableEffect + LifecycleEventObserver
    // did. Read in the library: an observer added to a resumed lifecycle is
    // handed ON_RESUME at once, so the check also runs when the tab first
    // shows, as before; and the block is held with rememberUpdatedState, so the
    // newest one runs without registering again.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (EasyVoiceTtsService.perAppVoiceFlag && !EasyVoiceTtsService.hasUsageAccess(context)) {
            LangStore.persistPerAppFlag(context, false)
            accessOff++
            Toast.makeText(context, resources.getString(R.string.per_app_usage_access_off), Toast.LENGTH_LONG).show()
        }
    }
    var changed by remember { mutableIntStateOf(0) }
    val setups = remember(modeRefresh, changed) { EasyVoiceTtsService.perAppSetups.values.toList() }
    val labels = remember(setups) { setups.map { appLabel(context.packageManager, it.pkg) } }
    val noLanguages = stringResource(R.string.per_app_no_languages)
    val locale = LocalLocale.current.platformLocale
    val statuses = remember(setups, noLanguages, locale) {
        setups.map { setup ->
            if (setup.langs.isEmpty()) noLanguages
            else namesAsList(setup.langs.map { appLanguageName(it.iso3) }, locale)
        }
    }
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
            ) { picked ->
                on = picked
                LangStore.persistPerAppFlag(context, picked)
                if (picked && !EasyVoiceTtsService.hasUsageAccess(context) && !openUsageAccess(context)) {
                    on = false
                    LangStore.persistPerAppFlag(context, false)
                    Toast.makeText(context, resources.getString(R.string.per_app_usage_access_unavailable), Toast.LENGTH_LONG).show()
                }
            }
            SettingDescription(stringResource(R.string.per_app_voice_description))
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
    // The same search as the Languages screen's (NameSearch, owner 2026-11-20).
    val nameMatch = rememberNameMatch(labels, query)
    val visibleIdx = labels.indices.filter { index ->
        nameMatch(index) &&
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
            // A ROW IS ITS LANGUAGE, NOT ITS POSITION (2026-12-26): the same key the
            // configuration list uses (rowKeysOf, ConfigurationScreen.kt), so a tick
            // does not move to another language when the filter or the search changes
            // what is above it.
            val rowKeys = remember(visibleIdx, labels) { rowKeysOf(visibleIdx.map { labels.getOrElse(it) { "" } }) }
            LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f)) {
                items(visibleIdx.size, key = { position -> rowKeys[position] }) { position ->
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
    // Read on Dispatchers.IO (see launcherApps); null until it is done, and the
    // list's own empty-state line says so meanwhile.
    // A list memory already holds is shown at once, with no reading line.
    val loaded by produceState(initialValue = AppNames.cachedLauncherApps(), context) {
        if (value == null) value = withContext(Dispatchers.IO) { AppNames.launcherApps(context) }
    }
    val apps = loaded ?: emptyList()
    val listed = remember(apps) { apps.map { it.first }.toHashSet() }
    val labels = remember(apps) { apps.map { it.second } }
    val checked = remember(apps) {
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
        nothingToList = stringResource(if (loaded == null) R.string.loading_apps else R.string.no_apps_found)
    ) {
        if (loaded == null) return@CheckListScreen   // nothing read yet: nothing to save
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
        val pkg = intent.getStringExtra(IntentExtras.APP_PKG).orEmpty()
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
    // The engine of a language's voice in this app; "" -> "Not set up", as on
    // the Configuration tab (such a language keeps its main voice here).
    val engines = voices.map { if (it.configured()) it.enginePkg else "" }
    val addLanguage = stringResource(R.string.add_language)
    Scaffold(
        floatingActionButton = {
            // The Configuration tab's Add language button, opening the same
            // screen for this app.
            ExtendedFloatingActionButton(
                onClick = {
                    // Where the app went next: this app's own language list.
                    context.startActivity(Intent(context, LanguagesActivity::class.java).putExtra(IntentExtras.APP_PKG, pkg))
                },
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
                        .putExtra(IntentExtras.APP_PKG, pkg).putExtra(IntentExtras.LANG_INDEX, index))
                },
                // The Configuration tab's two actions, for this app: Delete
                // configuration wipes the language's voice here AND drops it from
                // the app's list; Disable language drops it and keeps its voice,
                // so ticking it again brings that back.
                onDeleteConfiguration = { index ->
                    voices.getOrNull(index)?.let { voice ->
                        LangStore.clearAppLangVoice(context, pkg, voice.iso3)
                        LangStore.setAppLanguages(context, pkg, voices.map { it.iso3 }.filter { it != voice.iso3 })
                        Toast.makeText(context, resources.getString(R.string.toast_configuration_deleted, labels[index]), Toast.LENGTH_SHORT).show()
                        changed++
                    }
                },
                onDisable = { index ->
                    voices.getOrNull(index)?.let { voice ->
                        LangStore.setAppLanguages(context, pkg, voices.map { it.iso3 }.filter { it != voice.iso3 })
                        Toast.makeText(context, resources.getString(R.string.toast_language_disabled, labels[index]), Toast.LENGTH_SHORT).show()
                        changed++
                    }
                },
                header = stringResource(R.string.app_voices_header, appName),
                intro = stringResource(R.string.app_voices_list_intro),
                empty = stringResource(R.string.app_languages_empty)
            )
        }
    }
}
