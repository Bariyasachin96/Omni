package com.sachinbaria.easyvoice
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.CollectionItemInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.collectionItemInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
class LanguagesActivity : EvActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // This screen persists in onPause, so it must not run with unloaded statics: Android can restore it alone into
        // a fresh process.
        LangStore.ensureLoaded(this)
        // PER-APP VOICE (owner, 2026-11-10): opened from an app's screen this is that app's Add language - the same screen
        // and the same list, the ticks being the app's own languages.
        val appPkg = intent.getStringExtra(IntentExtras.APP_PKG)?.takeIf { it.isNotEmpty() }
        val appName = if (appPkg != null) appLabel(packageManager, appPkg) else ""
        setContent { EasyVoiceTheme { LanguagesScreen(appPkg, appName) } }
    }
    override fun onPause() {
        LangStore.persistAll(this)
        super.onPause()
    }
}
// A heading is a Text with Modifier.semantics { heading() }: a Text is a LEAF and already named, so a
// contentDescription on it only overrides its own text - the opposite of a merged clickable row, where the extra
// name IS needed (INVARIANTS #7).
// DO NOT put focusOnOpen back: a reader has already put its initial focus on the first element of a new window, so
// the name was read twice (owner, 2026-09-04); the heading under the status bar was the insets fix. CODE_NOTES,
// "a heading and nothing more".
@Composable
fun SectionHeader(title: String) {
    Text(
        text = title,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.titleSmall.copy(
            fontWeight = FontWeight.Normal,
            letterSpacing = 0.5.sp
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp)
            .semantics { heading() }
    )
}
// `position` is the row's index across the WHOLE list, not within its group, so the announced position stays
// continuous.
@Composable
fun LanguageCheckRow(label: String, checked: Boolean, position: Int, onToggle: (Boolean) -> Unit) {
    val haptic = LocalHapticFeedback.current
    ListItem(
        // bodyMedium in `primary` (12.32:1), through ListItemDefaults' contentColor hook so the disabled treatment stays
        // Material's (owner, 2026-09-17).
        leadingContent = { Checkbox(checked = checked, onCheckedChange = null) },
        colors = ListItemDefaults.colors(
            containerColor = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.primary
        ),
        modifier = Modifier
            // MATERIAL3 1.5.0 (2026-11-20): the headlineContent ListItem is deprecated and the new one puts its merge AFTER
            // the caller's modifier, where the clearing node below resets it. The old ListItem's Surface carried the same
            // merge node AHEAD of it, so it stays here, first.
            .semantics(mergeDescendants = true) {}
            // `toggleable` is the control; added are the NAME (INVARIANTS #7) and the row's position, which no component sets
            // on a lazy item. Both go LAST, as a clearing node, so the role, state and name land on the one focused node.
            .toggleable(
                value = checked,
                role = Role.Checkbox,
                onValueChange = { picked -> haptic.toggled(picked); onToggle(picked) }
            )
            .clearAndSetSemantics {
                contentDescription = label
                collectionItemInfo = CollectionItemInfo(position, 1, 0, 1)
            }
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.clearAndSetSemantics { }
        )
    }
}
@Composable
fun LanguagesScreen(appPkg: String? = null, appName: String = "") {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val readingMode = remember { LangStore.readingMode() }
    // An app in Dual languages mode is offered the two languages that mode reads.
    if (readingMode == "none" || (readingMode == "dual" && appPkg == null)) {
        ResponsiveContent {
            Column(modifier = Modifier.fillMaxWidth()) {
                SectionHeader(stringResource(R.string.languages_header))
                Text(
                    text = stringResource(R.string.languages_not_used),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(16.dp)
                )
            }
        }
        return
    }
    val modeInt = when (readingMode) { "dual" -> 1; "auto" -> 2; "google" -> 3; "mix" -> 4; "multilingual" -> 5; else -> 0 }
    val loaded = remember {
        LangStore.ensureList(context, modeInt)
        val pkgFilter = if (readingMode == "google") EngineFinder.builtInEngine else null
        val dualPair = if (modeInt == 1) LangStore.voiceView(1) else null
        val loadedLabels = dualPair?.map { it.displayName + " (" + it.iso3 + ")" } ?: LangStore.languageLabelsFor(pkgFilter)
        val loadedCodes = dualPair?.map { it.iso3 } ?: LangStore.languageCodesFor(pkgFilter)
        val loadedChecked = if (appPkg != null) {
            val mine = EasyVoiceTtsService.perAppSetups[appPkg]?.langs?.map { it.iso3 }?.toHashSet() ?: HashSet()
            ArrayList(loadedCodes.map { mine.contains(it) })
        } else LangStore.checkedStatesFor(pkgFilter, modeInt, EasyVoiceTtsService.autoLang,
            EasyVoiceTtsService.dualLang, EasyVoiceTtsService.mixLatinLang, EasyVoiceTtsService.mixNonLatinLang)
        Triple(loadedLabels, loadedCodes, loadedChecked)
    }
    val labels = loaded.first
    val codes = loaded.second
    val checked = remember { mutableStateListOf<Boolean>().also { it.addAll(loaded.third) } }
    // Saveable: what was typed and the filter survive a rotation or a font change, as Compose keeps UI state.
    var query by rememberSaveable { mutableStateOf("") }
    var showSelectedOnly by rememberSaveable { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    // The region comes from the device; which languages belong to it has to come from the voices, because LangEntry
    // has no country and rebuildFromScan de-duplicates on getDisplayLanguage(), so en_US and en_IN are one row.
    val deviceCountry = remember { Locale.getDefault().country }
    val regionName = remember(deviceCountry) {
        LangStore.countryName(deviceCountry)
    }
    val regionLangs = remember(deviceCountry) {
        val out = HashSet<String>()
        if (deviceCountry.isNotEmpty()) {
            for (voice in EngineFinder.lastScanVoices) {
                if (voice.locale.country.equals(deviceCountry, true)) out.add(EngineFinder.iso3Of(voice.locale))
            }
        }
        out
    }
    fun requiredNow(): ArrayList<String> = LangStore.requiredLangs(modeInt,
        EasyVoiceTtsService.autoLang, EasyVoiceTtsService.dualLang,
        EasyVoiceTtsService.mixLatinLang, EasyVoiceTtsService.mixNonLatinLang)
    // The app's languages from the ticks: those it had, in their order, then the new ones in list order. An app has
    // no required languages.
    fun saveAppLanguages() {
        val pkg = appPkg ?: return
        val ticked = codes.indices.filter { it < checked.size && checked[it] }.map { codes[it] }
        val tickedSet = ticked.toHashSet()
        val kept = (EasyVoiceTtsService.perAppSetups[pkg]?.langs ?: emptyList()).map { it.iso3 }.filter { it in tickedSet }
        val keptSet = kept.toHashSet()
        LangStore.setAppLanguages(context, pkg, kept + ticked.filter { it !in keptSet })
    }
    fun onRowToggled(orig: Int, isChecked: Boolean) {
        if (appPkg != null) {
            if (orig < checked.size) { checked[orig] = isChecked; saveAppLanguages() }
            return
        }
        // Under the list monitor (LangStore.replaceAll): the bounds test and the read below it were two steps against a
        // list another thread can replace between them.
        val code = synchronized(LangStore.languages) {
            if (orig < LangStore.languages.size) LangStore.languages[orig].iso3 else null
        } ?: return
        if (requiredNow().contains(code)) {
            if (orig < checked.size) checked[orig] = true
            return
        }
        if (orig < checked.size) checked[orig] = isChecked
        // AN ON TICK GOES THROUGH setLanguageOn (2026-12-25): writing entry.disabled inline is not the same thing - a
        // language the Voice setup screen disabled carries the DISABLED_ENGINE sentinel, and only setLanguageOn replaces
        // it with an engine that can speak it. So untick-then-tick brought the row back ticked and unable to speak.
        var hit = false
        if (isChecked) {
            synchronized(LangStore.languages) {
                var langIdx = 0
                while (langIdx < LangStore.languages.size) {
                    if (code.equals(LangStore.languages[langIdx].iso3, true)) { hit = true; break }
                    langIdx++
                }
            }
            if (hit) LangStore.setLanguageOn(code)
        } else {
            hit = synchronized(LangStore.languages) {
                var langIdx = 0
                var found = false
                while (langIdx < LangStore.languages.size) {
                    val entry = LangStore.languages[langIdx]
                    langIdx++
                    if (code.equals(entry.iso3, true)) { entry.disabled = true; found = true; break }
                }
                found
            }
        }
        if (hit) LangStore.persistDisabled(context, later = true)
    }
    // The search ignores case and accents as the phone's language does (NameSearch, owner 2026-11-20); the labels are
    // read once per list.
    val nameMatch = rememberNameMatch(labels, query)
    val visibleIdx = labels.indices.filter { index ->
        val matches = nameMatch(index)
        val selected = if (showSelectedOnly) (index < checked.size && checked[index]) else true
        matches && selected
    }
    ResponsiveContent {
        // The heading, the note, the three list actions and the search field are NOT members of the language collection:
        // a LazyColumn publishes collectionInfo over everything it holds, so as item{} entries they were counted as rows
        // and shifted every language's position. Keeping them fixed also keeps search and select-all reachable.
        Column(modifier = Modifier.fillMaxSize()) {
            // Capped and independently scrollable, so a large font scale cannot squeeze the list to nothing; the cap adapts
            // because 280dp is most of a LANDSCAPE phone (compact height is anything under 480dp), where the list became a
            // sliver - on a short window the header keeps 140dp.
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = if (evIsCompactHeight()) 140.dp else 280.dp)
                    .verticalScroll(rememberScrollState())
            ) {
            SectionHeader(if (appPkg != null) stringResource(R.string.app_languages_header, appName) else stringResource(R.string.languages_header))
            Text(
                text = if (appPkg != null) stringResource(R.string.app_languages_intro) else stringResource(R.string.languages_intro),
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
                        // ONLY THE ROWS ON SCREEN (2026-11-21): with a search or "My languages" in force this ticked the rows shown and
                        // enabled EVERY language in the store, the hidden ones too, so the list said one thing and the reading did
                        // another. Without a filter every row is shown, so it is all of them.
                        val shownCodes = visibleIdx.filter { it < codes.size }.map { codes[it] }.toHashSet()
                        for (index in visibleIdx) if (index < checked.size) checked[index] = true
                        if (appPkg != null) { saveAppLanguages(); return@EvButton }
                        synchronized(LangStore.languages) {
                            var enableIdx = 0
                            while (enableIdx < LangStore.languages.size) {
                                val entry = LangStore.languages[enableIdx]
                                enableIdx++
                                if (shownCodes.contains(entry.iso3)) LangStore.setLanguageOn(entry.iso3)
                            }
                        }
                        LangStore.persistDisabled(context, later = true)
                    }
                )
                EvButton(
                    stringResource(R.string.clear_all),
                    Modifier.weight(1f),
                    onClick = {
                        val shownCodes = visibleIdx.filter { it < codes.size }.map { codes[it] }.toHashSet()
                        for (index in visibleIdx) if (index < checked.size) checked[index] = false
                        if (appPkg != null) { saveAppLanguages(); return@EvButton }
                        val requiredForClear = requiredNow()
                        synchronized(LangStore.languages) {
                            var disableIdx = 0
                            while (disableIdx < LangStore.languages.size) {
                                val entry = LangStore.languages[disableIdx]
                                disableIdx++
                                if (shownCodes.contains(entry.iso3)) entry.disabled = true
                            }
                            var keepIdx = 0
                            while (keepIdx < LangStore.languages.size) {
                                val entry = LangStore.languages[keepIdx]
                                keepIdx++
                                if (requiredForClear.contains(entry.iso3)) LangStore.setLanguageOn(entry.iso3)
                            }
                        }
                        for (index in codes.indices) {
                            if (!requiredForClear.contains(codes[index])) continue
                            if (index < checked.size) checked[index] = true
                        }
                        LangStore.persistDisabled(context, later = true)
                    }
                )
                // A FilterChip, not a Button whose label flipped: a chip carries a real selected state, so a reader says
                // "selected". The label is "My languages", NOT "Show selected", because a chip already publishes `selected`
                // and a label carrying the state word announces it twice (RedundantDescriptionCheck); WCAG 2.5.3 forbids fixing
                // that by changing only the contentDescription, so the visible text changed with it.
                val myLanguages = stringResource(R.string.my_languages)
                FilterChip(
                    selected = showSelectedOnly,
                    onClick = {
                        showSelectedOnly = !showSelectedOnly
                        haptic.toggled(showSelectedOnly)
                    },
                    // THE CHECK SITS IN THE LABEL SLOT, not leadingIcon (2026-09-30): Material animates leadingIcon in and out with
                    // AnimatedVisibility, whose fade is a graphicsLayer - a semantics node - so a SELECTED chip had a semantics child
                    // and a reader that looks only at the focused node lost its role and name. The label slot is a plain Row, so the
                    // chip stays ONE node.
                    label = {
                        if (showSelectedOnly) {
                            Icon(
                                painterResource(R.drawable.ic_check),
                                contentDescription = null,
                                modifier = Modifier.size(FilterChipDefaults.IconSize)
                            )
                            Spacer(Modifier.width(8.dp))
                        }
                        SilentText(myLanguages)
                    },
                    // FilterChip itself sets the Checkbox role, the selected state and the click; the delegate turns the state into
                    // "Selected" / "Not selected" from androidx's own strings, so the label stays free of a state word.
                    modifier = Modifier.weight(1f).semantics { contentDescription = myLanguages }
                )
            }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text(stringResource(R.string.search_languages)) },
                singleLine = true,
                // THE KEYBOARD'S OWN SEARCH KEY DOES WHAT THE FIELD IS FOR (2026-12-27): with no IME action, the action key and
                // enter did nothing, so the only way out of the field was to reach for the list.
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                // The magnifier is load-bearing rather than decoration: Material's search pattern leads with it, and
                // contentDescription is null on purpose - the field is already named by its label.
                leadingIcon = {
                    Icon(painterResource(R.drawable.ic_search), contentDescription = null)
                },
                // Only offered once there is something to clear, so it is not a dead stop on an empty field. The name goes on the
                // IconButton and the FIELD must stay without a contentDescription (EditableContentDescCheck).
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
            // An empty result was silent: a blind user who mistypes heard nothing and could not tell the filter from a frozen
            // screen. Nothing to list at all is its own state (2026-12-16), where it read "No languages match your search."
            // with nothing typed.
            if (visibleIdx.isEmpty()) {
                Text(
                    text = if (labels.isEmpty()) stringResource(R.string.no_languages_found)
                           else if (showSelectedOnly) stringResource(R.string.no_languages_selected)
                           else stringResource(R.string.no_languages_match),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
            // The device region's languages first, everything else below; splitting AFTER the search and filter means both
            // groups follow it.
            val regionIdx = visibleIdx.filter { it < codes.size && regionLangs.contains(codes[it]) }
            val otherIdx = visibleIdx.filter { !(it < codes.size && regionLangs.contains(codes[it])) }
            // Only group when there is something on both sides, otherwise the headings are noise on a flat list.
            val grouped = regionName.isNotEmpty() && regionIdx.isNotEmpty() && otherIdx.isNotEmpty()
            // A ROW IS ITS LANGUAGE, NOT ITS POSITION (2026-12-26): without keys the row at position N is position N, so a
            // tick, a reader's focus and the scroll anchor all stay at the position when the search or a filter adds or drops
            // a language above them - and a tick lands on another language. rowKeysOf() is the same key the configuration
            // list uses.
            val regionKeys = remember(regionIdx) { rowKeysOf(regionIdx.map { codes.getOrElse(it) { "" } }) }
            val otherKeys = remember(otherIdx) { rowKeysOf(otherIdx.map { codes.getOrElse(it) { "" } }) }
            val visibleKeys = remember(visibleIdx) { rowKeysOf(visibleIdx.map { codes.getOrElse(it) { "" } }) }
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    // Overrides the count LazyColumn publishes for itself, which would include the two headings.
                    .semantics { collectionInfo = CollectionInfo(rowCount = visibleIdx.size, columnCount = 1) }
            ) {
                if (grouped) {
                    item { SectionHeader(stringResource(R.string.region_languages, regionName)) }
                    items(regionIdx.size, key = { position -> regionKeys[position] }) { position ->
                        val index = regionIdx[position]
                        LanguageCheckRow(labels[index], index < checked.size && checked[index],
                            position) { newValue -> onRowToggled(index, newValue) }
                    }
                    item { SectionHeader(stringResource(R.string.all_languages)) }
                    items(otherIdx.size, key = { position -> otherKeys[position] }) { position ->
                        val index = otherIdx[position]
                        LanguageCheckRow(labels[index], index < checked.size && checked[index],
                            regionIdx.size + position) { newValue -> onRowToggled(index, newValue) }
                    }
                } else {
                    items(visibleIdx.size, key = { position -> visibleKeys[position] }) { position ->
                        val index = visibleIdx[position]
                        LanguageCheckRow(labels[index], index < checked.size && checked[index],
                            position) { newValue -> onRowToggled(index, newValue) }
                    }
                }
            }
        }
    }
}
