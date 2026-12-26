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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
class LanguagesActivity : EvActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // This screen persists in onPause, so it must not run with unloaded
        // statics: Android can restore it alone into a fresh process. No-op
        // whenever anything is already loaded -- see LangStore.ensureLoaded.
        LangStore.ensureLoaded(this)
        // PER-APP VOICE (owner, 2026-11-10: "add language per click karta hun ...
        // Puri list aani chahie Jaise add language per click karte hain
        // configuration Mein"): opened from an app's screen, this is that app's
        // Add language -- the same screen and the same list, the ticks being the
        // app's own languages.
        val appPkg = intent.getStringExtra(IntentExtras.APP_PKG)?.takeIf { it.isNotEmpty() }
        val appName = if (appPkg != null) appLabel(packageManager, appPkg) else ""
        setContent { EasyVoiceTheme { LanguagesScreen(appPkg, appName) } }
    }
    override fun onPause() {
        LangStore.persistAll(this)
        super.onPause()
    }
}
// The documented way to mark a heading, and nothing more:
// developer.android.com/develop/ui/compose/accessibility/semantics shows exactly
// this shape -- a Text with Modifier.semantics { heading() }.
//
// A previous version merged at the Surface and set contentDescription on it, to
// chase a report that headings were spoken but never took focus. That was the
// wrong fix and it broke a different rule. The API-defaults page says
// contentDescription "is mainly meant to be used for graphic elements, such as
// images. Material components, like Button or Text ... come with other
// predefined semantics", and a Text is a LEAF: the delegate sets info.text from
// it unconditionally, so it is already both named and focusable. Merging a leaf
// buys nothing, and contentDescription on it only overrides the text it already
// has.
//
// Contrast with a merged clickable row, where the extra contentDescription IS
// needed and is INVARIANTS #7: there the node merges descendants AND has
// children, so the delegate skips its contentDescription (it goes to a fake
// leaf child) and info.text comes from the unmerged config, which is empty.
// The two cases are opposite; do not apply one rule to the other.
//
// THE SCREEN'S NAME IS SPOKEN ONCE, and `focusOnOpen` is why it used to be
// spoken twice (owner, 2026-09-04: "settings wali activity open karun to Mode
// settings double double announce kyon ho raha hai").
//
// It gave the first heading of a stand-alone screen `Modifier.focusRequester()
// .focusable()` and requested Compose input focus in a LaunchedEffect. That
// works -- the delegate sends TYPE_VIEW_FOCUSED when SemanticsProperties.Focused
// turns true, which is the event every reader follows -- and that is exactly the
// problem: a screen reader has ALREADY placed its initial focus on the first
// element of a new window, which is this same heading. So the heading was read
// once by the reader's own initial focus and again by ours, a frame later.
//
// It was added on 2026-09-03 for a symptom that turned out to be something else
// entirely: the heading was drawn UNDERNEATH the status bar, because the app
// was edge-to-edge from targetSdk 35 and consumed no insets. That is fixed in
// EasyVoiceTheme, with `windowInsetsPadding(WindowInsets.safeDrawing)`, so the
// heading is on screen and reachable on every device and there is nothing left
// for a focus request to rescue. Removing it also takes the heading back out of
// keyboard and Switch Access focus order, where it never belonged.
//
// DO NOT put it back without a report that the heading is genuinely unreachable
// again, and check the insets first.
//
// THE LOOK IS A QUIET LABEL, NOT A BAR (owner, 2026-09-16): "smaller,
// regular-weight, and neutral-colored titles that maintain their semantic
// heading structure for screen readers without being visually prominent."
// So the filled `primaryContainer` Surface is gone and what is left is one
// plain Text. UI carve-out; nothing about the semantics moved.
//
//     was    titleMedium  16sp  Medium  onPrimaryContainer on a full-width fill
//     is     titleSmall   14sp  Normal  onSurfaceVariant   on the page itself
//
// `letterSpacing` is the ONLY thing separating this from body text, and that is
// deliberate: every other candidate -- a heavier weight, a larger size, an
// accent colour, a rule above -- is the visual prominence the owner asked to be
// rid of. It is Material3's own `labelMedium`/`labelSmall` value (0.5.sp), not
// a number of ours, and it is purely visual: it changes the glyph advance and
// not one character of the string, so a screen reader announces exactly what it
// announced before. Without it a heading would be pixel-identical to the
// SettingDescription directly beneath it on the Advanced tab -- same size, same
// weight, same colour -- and the section structure would disappear for a
// sighted user while staying perfectly navigable for a blind one.
//
// The horizontal padding is 16.dp and was 8.dp. Every other element in the app
// -- SettingDescription, ActionButton, LabeledRadioGroup, every LanguageChoice
// -- sits at 16, so the old 8 left the heading hanging half an indent to the
// left of the content it names. Without the fill behind it that misalignment is
// the thing the eye lands on, so it is corrected here rather than accepted.
// 16 above and 4 below is the compact part: the space belongs to the break
// BETWEEN sections, not between a heading and the content it introduces.
//
// Contrast is not argued: `onSurfaceVariant` on the page is the pair
// SettingDescription already draws on every screen, measured at 8.88:1 light
// and 10.91:1 dark against floors of 4.5, and `AccessibilityChecksTest` runs
// ATF's TextContrastCheck over 29 screen states in BOTH schemes on every CI
// run -- so this is checked by the build, not by this comment.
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
// One row, used by both groups. `position` is the row's index across the WHOLE
// list, not within its group, so the announced position stays continuous. The
// per-app checklists (PerAppScreens.kt) use the same row for apps and languages.
@Composable
fun LanguageCheckRow(label: String, checked: Boolean, position: Int, onToggle: (Boolean) -> Unit) {
    val haptic = LocalHapticFeedback.current
    ListItem(
        // Small, regular weight, light purple -- the same option-label
        // treatment every other selectable option in the app carries
        // (owner, 2026-09-17). bodyMedium is Material's 14sp Normal role and
        // `primary` is PaletteTokens.Primary80 #D0BCFF, 12.32:1 on the black
        // page. Through ListItemDefaults' own contentColor hook rather than a
        // colour on the Text, so the disabled treatment stays Material's.
        leadingContent = { Checkbox(checked = checked, onCheckedChange = null) },
        colors = ListItemDefaults.colors(
            containerColor = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.primary
        ),
        modifier = Modifier
            // MATERIAL3 1.5.0 (BOM 2026.11.01, 2026-11-20): the headlineContent ListItem is
            // deprecated, and the new one puts its own semantics(mergeDescendants = true)
            // AFTER the caller's modifier -- read in 1.5.0's InteractiveListItem -- where
            // the clearing node below resets it (Compose UI 1.13.0's
            // LayoutNode.calculateSemanticsConfiguration walks tail to head and a clearing
            // node starts the config afresh). The old ListItem's Surface carried the same
            // merge node AHEAD of the caller's modifier, so it stays here, first: the row
            // is the one merging, cleared node it always was.
            .semantics(mergeDescendants = true) {}
            // `toggleable` is the control: the touch, the Checkbox role, the
            // checked state and the click (owner, 2026-09-29: components, not
            // states written by hand). Added: the NAME (INVARIANTS #7) and the
            // row's position -- declared here because the section headings are
            // `item {}` entries and a LazyColumn counts everything it holds, and
            // because no component sets a position on a lazy item.
            //
            // Both go LAST, as a clearing node, so the row has no children and
            // the Checkbox role, state and name all land on the one focused
            // node -- see SettingSwitch in AdvancedScreen.kt.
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
    val readingMode = remember { LangStore.readingMode() }
    // An app in Dual languages mode is offered the two languages that mode
    // reads (English and the dual language), the list the Configuration tab
    // shows then; the main list itself is not used in that mode.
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
        // The list kept in memory (LangStore.ensureList builds it only when the
        // scan, the mode, the languages the mode needs or the phone's language
        // changed). An app in Dual languages mode is offered the two languages
        // that mode reads, the Dual view of the same list -- not a second list
        // put in its place.
        LangStore.ensureList(context, modeInt)
        val pkgFilter = if (readingMode == "google") EngineFinder.builtInEngine else null
        val dualPair = if (modeInt == 1) LangStore.voiceView(1) else null
        val loadedLabels = dualPair?.map { it.displayName + " (" + it.iso3 + ")" } ?: LangStore.languageLabelsFor(pkgFilter)
        val loadedCodes = dualPair?.map { it.iso3 } ?: LangStore.languageCodesFor(pkgFilter)
        val loadedChecked = if (appPkg != null) {
            // The app's own ticks; the main list's flags are not touched.
            val mine = EasyVoiceTtsService.perAppSetups[appPkg]?.langs?.map { it.iso3 }?.toHashSet() ?: HashSet()
            ArrayList(loadedCodes.map { mine.contains(it) })
        } else LangStore.checkedStatesFor(pkgFilter, modeInt, EasyVoiceTtsService.autoLang,
            EasyVoiceTtsService.dualLang, EasyVoiceTtsService.mixLatinLang, EasyVoiceTtsService.mixNonLatinLang)
        Triple(loadedLabels, loadedCodes, loadedChecked)
    }
    val labels = loaded.first
    val codes = loaded.second
    val checked = remember { mutableStateListOf<Boolean>().also { it.addAll(loaded.third) } }
    // Saveable: what was typed and the filter survive a rotation or a font
    // change, the way Compose keeps UI state itself.
    var query by rememberSaveable { mutableStateOf("") }
    var showSelectedOnly by rememberSaveable { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    // The region comes from the device, not from the scan: Locale.getDefault()
    // is whatever the user has set. Which languages belong to it has to come
    // from the voices, because LangEntry has no country -- rebuildFromScan
    // de-duplicates on getDisplayLanguage(), so en_US and en_IN are one row.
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
    // The app's languages from the ticks: those it had, in their order, then
    // the new ones in list order. An app has no required languages.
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
        // Under the list monitor -- see LangStore.replaceAll. The bounds test
        // and the read below it were two separate steps against a list another
        // thread can replace between them.
        val code = synchronized(LangStore.languages) {
            if (orig < LangStore.languages.size) LangStore.languages[orig].iso3 else null
        } ?: return
        if (requiredNow().contains(code)) {
            if (orig < checked.size) checked[orig] = true
            return
        }
        if (orig < checked.size) checked[orig] = isChecked
        // AN ON TICK GOES THROUGH setLanguageOn, LIKE THE OTHER THREE PATHS (2026-12-25). This row used to write
        // `entry.disabled = !isChecked` inline, and that is not the same thing as switching a language on: a
        // language the Voice setup screen disabled carries the DISABLED_ENGINE sentinel, and only setLanguageOn
        // replaces it with an engine that can speak it. So untick-then-tick here brought the row back ticked and
        // left the language unable to speak - the Disable row could not be undone from this screen, which is the
        // bug the owner reported. Select all at :389 has always called setLanguageOn; this is the path that did not.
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
    // The search ignores case and accents as the phone's language does
    // (NameSearch, owner 2026-11-20); the labels are read once per list.
    val nameMatch = rememberNameMatch(labels, query)
    val visibleIdx = labels.indices.filter { index ->
        val matches = nameMatch(index)
        val selected = if (showSelectedOnly) (index < checked.size && checked[index]) else true
        matches && selected
    }
    ResponsiveContent {
        // The heading, the note, the three list actions and the search field are
        // NOT members of the language collection, so they sit above the list
        // instead of inside it. A LazyColumn publishes collectionInfo covering
        // everything it holds, so as `item {}` entries they were counted as rows
        // and shifted every language's reported position. Keeping them fixed
        // also means search and select-all stay reachable without scrolling back
        // up through 130 languages.
        Column(modifier = Modifier.fillMaxSize()) {
            // Capped and independently scrollable, so a large font scale can
            // never squeeze the list to nothing. Its natural height is about
            // 235dp, so at the default scale the cap is never reached and this
            // behaves exactly like a plain column; past roughly 1.5x the header
            // scrolls within itself and the list keeps the rest of the screen.
            //
            // The cap itself has to adapt. 280dp is most of a LANDSCAPE PHONE --
            // compact height is anything under 480dp -- so a fixed 280 left the
            // language list a sliver on exactly the window where the list is
            // already hardest to use. On a short window the header keeps 140dp
            // and scrolls inside that instead.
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
                        // ONLY THE ROWS ON SCREEN (2026-11-21). With a search or "My
                        // languages" in force this ticked the rows shown and enabled
                        // EVERY language in the store, the hidden ones too: the list
                        // said one thing and the reading did another, which showed
                        // only once the filter was taken off. Without a filter every
                        // row is shown, so it is all of them, as before.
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
                        // Only the rows on screen, as Select all (2026-11-21). The
                        // languages the mode needs stay ticked wherever they are.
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
                // This one FILTERS the list, it does not perform an action.
                // Material: "Filter chips use tags or descriptive words to
                // filter content... a good alternative to toggle buttons or
                // checkboxes." As a Button whose label flipped between
                // "Show selected" and "Show all", nothing announced whether
                // the filter was ON; a chip carries a real selected state,
                // so TalkBack says "selected" and the label can stay fixed.
                //
                // The label is "My languages", NOT "Show selected", and the
                // reason is the state word. A FilterChip already publishes
                // `selected`, so TalkBack says the state itself; a label that
                // also contains "selected" makes it announce twice, and that is
                // precisely what Google's RedundantDescriptionCheck reports --
                // it matches checked/unchecked/selected/unselected inside a
                // content description, case-insensitively, on word boundaries.
                // It was the last such warning left in the app and was carried
                // as accepted for a while, because WCAG 2.5.3 Label in Name
                // forbids fixing it by changing only the contentDescription:
                // the VISIBLE text has to change with it. Both change here, so
                // the two stay identical. "My languages" also says what the
                // filter actually leaves on screen, which "Show selected" never
                // did. (Owner asked for the accessibility attributes to be put
                // right everywhere, 2026-09-02.)
                val myLanguages = stringResource(R.string.my_languages)
                FilterChip(
                    selected = showSelectedOnly,
                    onClick = {
                        showSelectedOnly = !showSelectedOnly
                        haptic.toggled(showSelectedOnly)
                    },
                    // THE CHECK SITS IN THE LABEL SLOT, not in `leadingIcon`
                    // (2026-09-30). Material animates `leadingIcon` in and out with
                    // AnimatedVisibility, whose fade is a `graphicsLayer` -- and
                    // graphicsLayer is a semantics node (GraphicsLayerModifier.kt,
                    // Compose UI 1.12.1). So a SELECTED chip had a semantics child,
                    // its role and name went to fake child nodes, and a reader that
                    // looks only at the focused node lost both. The label slot is a
                    // plain Row: the icon (no description, no semantics) and the
                    // drawn label add nothing, and the chip stays ONE node. Same
                    // icon, same size, Material's 8dp label spacing.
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
                    // FilterChip itself sets Role.Checkbox, the selected state and
                    // the click; the delegate turns that state into "Selected" /
                    // "Not selected" from androidx's own strings, which is why the
                    // label stays free of a state word. Only the name is added.
                    modifier = Modifier.weight(1f).semantics { contentDescription = myLanguages }
                )
            }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text(stringResource(R.string.search_languages)) },
                singleLine = true,
                // A search field is the one place in this app where an icon is
                // genuinely load-bearing rather than decoration: Material's own
                // search pattern leads with the magnifier, and it is what makes
                // the field readable as "search" at a glance instead of "some
                // text box". contentDescription is null on purpose -- the field
                // is already named by its label, and naming the icon as well
                // would add a second speakable string to the same control.
                leadingIcon = {
                    Icon(painterResource(R.drawable.ic_search), contentDescription = null)
                },
                // Only offered once there is something to clear, so it is not a
                // dead stop for a screen reader on an empty field. The name goes
                // on the IconButton and the Icon is left null: the button merges
                // its children, so a description on the icon alone never reaches
                // the node a screen reader focuses. The FIELD itself must stay
                // without a contentDescription -- EditableContentDescCheck.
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
            // An empty result was silent: a blind user who mistypes in the
            // search field heard nothing at all and could not tell the filter
            // from a frozen screen. This is the only state on the screen with
            // nothing to perceive, so it gets a message.
            // Nothing to list at all is its own state (2026-12-16): it read "No
            // languages match your search." with nothing typed.
            if (visibleIdx.isEmpty()) {
                Text(
                    text = if (labels.isEmpty()) stringResource(R.string.no_languages_found)
                           else if (showSelectedOnly) stringResource(R.string.no_languages_selected)
                           else stringResource(R.string.no_languages_match),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
            // The device region's languages first, everything else below.
            // Splitting AFTER the search/filter means both groups follow it.
            val regionIdx = visibleIdx.filter { it < codes.size && regionLangs.contains(codes[it]) }
            val otherIdx = visibleIdx.filter { !(it < codes.size && regionLangs.contains(codes[it])) }
            // Only group when there is something on both sides -- otherwise the
            // headings would just add noise to a single flat list.
            val grouped = regionName.isNotEmpty() && regionIdx.isNotEmpty() && otherIdx.isNotEmpty()
            // A ROW IS ITS LANGUAGE, NOT ITS POSITION (2026-12-26). Without keys the
            // row at position N is position N, so a tick, a reader's focus and the
            // scroll anchor all stay at the position when the search or a filter adds
            // or drops a language above them -- and a tick that lands on another
            // language turns one off while turning another on. rowKeysOf() (see
            // ConfigurationScreen.kt) is the same key the configuration list uses.
            val regionKeys = remember(regionIdx) { rowKeysOf(regionIdx.map { codes.getOrElse(it) { "" } }) }
            val otherKeys = remember(otherIdx) { rowKeysOf(otherIdx.map { codes.getOrElse(it) { "" } }) }
            val visibleKeys = remember(visibleIdx) { rowKeysOf(visibleIdx.map { codes.getOrElse(it) { "" } }) }
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    // Overrides the count LazyColumn publishes for itself, which
                    // would include the two headings.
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
