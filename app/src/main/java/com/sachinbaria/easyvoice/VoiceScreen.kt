package com.sachinbaria.easyvoice
import android.speech.tts.TextToSpeech
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

// No LazyColumn in here: a DropdownMenu asks its content for an INTRINSIC width and a lazy list cannot answer it.
// OptIn is required - the pinned material3 still carries @ExperimentalMaterial3Api at Level.ERROR. CODE_NOTES, "no lazy list in a menu".
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LabeledDropdown(
    label: String,
    options: List<String>,
    selectedIndex: Int,
    enabled: Boolean = true,
    // A state per option, said as a STATE and not folded into the name (2026-12-31). The app already states a row's
    // condition this way - the anchor below states expanded/collapsed, the voice rows state not-found and
    // unavailable-engine - and a reader walking the list hears it after the name: "amy, Not downloaded".
    optionStates: List<String>? = null,
    onSelect: (Int) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    val selectedText = if (selectedIndex >= 0 && selectedIndex < options.size) options[selectedIndex] else ""
    val labelName = label.trimEnd(' ', ':')
    val selectedState = optionStates?.getOrNull(selectedIndex)?.takeIf { it.isNotEmpty() }
    val spokenName = stringResource(R.string.name_and_detail, labelName, selectedText) +
        if (selectedState == null) "" else ", " + selectedState
    val expandedWord = stringResource(R.string.state_expanded)
    val collapsedWord = stringResource(R.string.state_collapsed)
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        // The label is announced as part of the button, not on its own: two clickable views with the same speakable text
        // is the duplicate-speakable warning.
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(top = 4.dp, bottom = 2.dp).clearAndSetSemantics { }
        )
        // Material's own menu: the box owns the role, the click, the keys, back and the scroll state. onClick is deliberately
        // empty - menuAnchor consumes the gesture. Added here: the NAME (INVARIANTS #7) and the expanded state, which
        // material3 states only on its SecondaryEditable anchor. CODE_NOTES, "the dropdown".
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
                // menuAnchor before fillMaxWidth: that is what decides the anchor's measured width.
                modifier = Modifier
                    .semantics {
                        contentDescription = spokenName
                        stateDescription = if (expanded) expandedWord else collapsedWord
                    }
                    .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled)
                    .fillMaxWidth()
            ) {
                SilentText(selectedText, modifier = Modifier.weight(1f))
                ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded)
            }
            ExposedDropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                scrollState = menuScroll
            ) {
                // The list opens at the chosen language, at a MEASURED offset (a label can wrap, so a row height would drift),
                // keyed on the measurement as well as on `expanded`.
                LaunchedEffect(expanded, selectedTop) {
                    if (expanded && selectedTop >= 0) menuScroll.scrollTo(selectedTop)
                }
            // collectionInfo AND collectionItemInfo, by hand on a plain Column: a lazy list would set neither, and without
            // them a reader has no structure and no way out of a 137-language menu.
            Column(
                modifier = Modifier.semantics {
                    collectionInfo = CollectionInfo(rowCount = options.size, columnCount = 1)
                }
            ) {
                for (index in options.indices) {
                    // The label is a contentDescription because a merging node's replacedChildren is never empty. CODE_NOTES,
                    // "the menu item's name".
                    DropdownMenuItem(
                        text = { SilentText(options[index]) },
                        onClick = {
                            if (index != selectedIndex) haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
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
                            // Added: the name, the position in the list, and SELECTED on the chosen item only - `selected = false` on the
                            // others makes the delegate say "Not selected" on all 136.
                            .semantics {
                                contentDescription = options[index]
                                collectionItemInfo = CollectionItemInfo(index, 1, 0, 1)
                                val state = optionStates?.getOrNull(index)
                                if (!state.isNullOrEmpty()) stateDescription = state
                                if (index == selectedIndex) selected = true
                            }
                    )
                }
            }
            }
        }
    }
}

// The range starts at 0 (AutoTTS never calls setMin) and the 10 floor is a SNAP-BACK, not part of it: starting at
// the floor made the increment 24.5, and an Int cannot keep the half. Do not add a step size of ours here.

private const val SLIDER_MIN = 10          // AutoTTS's own floor (c3.k.P1())
private const val SLIDER_BUTTON_STEP = 5   // AutoTTS's I1/J1/K1/L1/M1/N1

@Composable
fun ValueSlider(label: String, decrease: String, increase: String, value: Int, maxValue: Int, onValue: (Int) -> Unit) {
    val resources = LocalResources.current
    val stateText = stringResource(R.string.slider_state, value, maxValue)
    val clamp = { picked: Int ->
        if (picked < SLIDER_MIN) SLIDER_MIN else if (picked > maxValue) maxValue else picked
    }
    val step = { picked: Int ->
        val next = clamp(picked)
        // Every way the slider moves comes through here, so this is one line per change.
        onValue(next)
        InAppMessage.show(resources.getString(R.string.slider_state, next, maxValue))
    }
    // The Slider below is already named `label`: a heading here was a second node saying "Speed" right before it.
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
        // The name goes on the button and the icon stays without one, so the button has no children and the role and
        // the name land on the node a reader focuses.
        OutlinedIconButton(
            onClick = { step(value - SLIDER_BUTTON_STEP) },
            modifier = Modifier.semantics { contentDescription = decrease }
        ) { Icon(painterResource(R.drawable.ic_remove), contentDescription = null) }
        // material3 1.5.0's SliderState: the value-and-callback overload is deprecated and allWarningsAsErrors stops the
        // build on it. With an onValueChange the state is NOT written by a drag or setProgress, so the value stays the
        // caller's and is told to the state on every composition.
        val sliderState = remember(maxValue) { SliderState(value.toFloat(), 0, 0f..maxValue.toFloat()) }
        sliderState.value = value.toFloat()
        Slider(
            state = sliderState,
            // roundToInt, not toInt, and then the same clamp P1() applies.
            onValueChange = { picked -> onValue(clamp(picked.roundToInt())) },
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp).semantics {
                contentDescription = label
                // Ours REPLACES the library's percentage: 100 on Speed is the engine's own rate, not 20 per cent.
                stateDescription = stateText
            }
        )
        OutlinedIconButton(
            onClick = { step(value + SLIDER_BUTTON_STEP) },
            modifier = Modifier.semantics { contentDescription = increase }
        ) { Icon(painterResource(R.drawable.ic_add), contentDescription = null) }
    }
}

/** THE VOICE AND QUALITY DROPDOWNS, DRAWN ONCE FOR EVERY SOURCE (2027-01-01, the owner's shape: "Phonon should appear
 *  exactly the way Piper appears - same three dropdowns, same slots, same behaviour"). Piper's voices and Phonon's are
 *  drawn by this one composable, so the two can never drift apart in label, order or state; what differs is only the data
 *  the caller hands it. The speaker dropdown stays with Piper, which is the only source with voices of several speakers. */
@Composable
private fun VoiceAndQualityRows(
    voiceLabel: String, voiceOptions: List<String>, voiceStates: List<String>, voiceIndex: Int, onVoice: (Int) -> Unit,
    qualityLabel: String, qualityOptions: List<String>, qualityStates: List<String>, qualityIndex: Int,
    onQuality: (Int) -> Unit, showQuality: Boolean,
) {
    LabeledDropdown(voiceLabel, voiceOptions, voiceIndex, optionStates = voiceStates) { onVoice(it) }
    if (showQuality && qualityOptions.size > 1) {
        LabeledDropdown(qualityLabel, qualityOptions, qualityIndex, optionStates = qualityStates) { onQuality(it) }
    }
}

// THE SAME SCREEN FOR AN APP: with `appPkg`, langIndex walks the app's own languages and every control writes that
// app's voice (LangStore.appVoice), looked up afresh each time. "*Disabled" in an app keeps the language's own
// main voice.
@Composable
fun VoiceScreen(langIndex: Int, total: Int, onNavigate: (Int) -> Unit,
                sampleProvider: ((String, Locale, () -> Unit) -> String?)? = null,
                appPkg: String? = null, appName: String = "",
                testWhenReady: ((String, () -> Unit) -> Boolean)? = null,
                onTestSpeak: ((String) -> Unit)? = null,
                // The publisher's recording, played by the activity that owns this screen's audio focus. Null only where
                // no one supplies it, and then Test says it cannot play rather than pressing into silence.
                onPreview: ((String, () -> Unit) -> Unit)? = null,
                testTtsProvider: () -> TextToSpeech?) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val readingMode = remember { LangStore.readingMode() }
    val appIso3 = remember(appPkg, langIndex) {
        if (appPkg == null) null else EasyVoiceTtsService.perAppSetups[appPkg]?.langs?.getOrNull(langIndex)?.iso3
    }
    // THE STORE MOVES UNDER THIS SCREEN, SO THE SCREEN FOLLOWS IT (2026-12-31, owner through main): the service moves a
    // language off an engine that failed to load, and that is the same field this screen shows. The version the store
    // already keeps for "the list was replaced or an entry was written" is collected here, the entry is resolved afresh
    // on every move (a rebuild replaces the objects, not just their fields), and the rows are re-read when the engine the
    // store names is not the engine the screen is showing. Nothing here writes: the screen reads, the store owns.
    val storeVersion by LangStore.versionFlow.collectAsStateWithLifecycle()
    val entry = remember(langIndex, storeVersion) {
        if (appPkg == null) LangStore.voiceEntryAt(modeIntOf(readingMode), langIndex) else null
    }
    if ((appPkg == null && entry == null) || (appPkg != null && appIso3 == null)) {
        ResponsiveContent {
            Column(modifier = Modifier.fillMaxWidth()) {
                SectionHeader(stringResource(R.string.voices_header))
                // "This mode has no voice settings" belonged to mode none, which is deleted (owner, 2026-12-30, through
                // main); every mode left has voice settings, so a missing entry here means the language is gone.
                Text(
                    text = stringResource(R.string.voices_language_gone),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(16.dp)
                )
            }
        }
        return
    }
    val selectedIso = entry?.iso3 ?: appIso3 ?: ""
    // Looked up afresh each time: the Add app / Add language screens replace the app's objects as a whole.
    fun appVoice(): LangStore.AppLangVoice? = if (appPkg == null) null else LangStore.appVoice(appPkg, selectedIso)
    val startApp = remember { appVoice() }
    fun variantNow(): String = if (appPkg != null) (appVoice()?.variant ?: "*Default") else entry?.variant ?: "*Default"
    // ---- PIPER, IN THE SAME LIST (owner through main, 2026-12-31) ----
    // The catalogue ships as an asset, so a country whose voices are all still undownloaded gets a row anyway
    // ("Piper USA"), and the voice, its quality and its speaker are three selections here. Together they COMPOSE the
    // variant string the app already stores ("en_US-amy-medium", plus "#<speaker id>"), so no stored setting changes
    // meaning (VoiceChoices).
    val catalog by PiperVoices.catalog.collectAsStateWithLifecycle()
    // THE PHONON VOICES, AS THE SCREEN SEES THEM (2027-01-01): the catalogue's voice layer, the checkpoints that have
    // actually spoken on a device, and the base their files come from - one read, three values.
    val phononVoices by PhononVoices.catalogVoiceList.collectAsStateWithLifecycle()
    val phononProven by PhononVoices.provenModels.collectAsStateWithLifecycle()
    val phononBase by PhononVoices.catalogBase.collectAsStateWithLifecycle()
    val phononModels by PhononVoices.phononModels.collectAsStateWithLifecycle()
    // The checkpoints themselves, for the one thing a model row does not say: which language a checkpoint speaks.
    val phononCheckpoints by PhononVoices.catalog.collectAsStateWithLifecycle()
    val phononDownloads by PhononVoices.downloads.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { PhononVoices.loadCatalogVoices(context) }
    LaunchedEffect(Unit) { PhononVoices.loadCatalog(context) }
    // THE CHOSEN PHONON ROW, as the index in the one list it is shown in (voiceRows, then the countries, then these).
    // THE CHOSEN PHONON SOURCE ("Phonon USA") AND THE VOICE INSIDE IT: the first dropdown's entry and the second's,
    // the same two slots Piper's country and voice use.
    var phononCode by remember(selectedIso) { mutableStateOf<String?>(null) }
    var phononVoiceIndex by remember { mutableIntStateOf(0) }
    // THE CHOSEN QUALITY, as the index in the chosen entry's tier list. It is a real choice (2027-01-01, main: "make the
    // download install the tier that is chosen"): it decides which weights file the download fetches, which tier is on
    // the phone, and what each voice row says it is.
    var phononTierIndex by remember { mutableIntStateOf(0) }
    var phononIndex by remember { mutableIntStateOf(-1) }
    var phononFailed by remember { mutableStateOf<Throwable?>(null) }
    val installedList by PiperVoices.installedVoices.collectAsStateWithLifecycle()
    val downloads by PiperVoices.downloads.collectAsStateWithLifecycle()
    val downloadFailures by PiperVoices.failures.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { PiperVoices.installed(context) } }
    val catalogue = catalog ?: emptyList()
    val installedNow = installedList ?: emptyList()
    val scope = rememberCoroutineScope()
    var voiceRows by remember {
        mutableStateOf(if (appPkg != null) VoiceRows.loadForApp(context, readingMode, selectedIso, startApp)
                       else VoiceRows.load(context, readingMode, selectedIso))
    }
    // Whether the last Test could not play the publisher's recording. A state and not a toast: it is said in a live
    // region beside the button, so a reader who is already there hears it, and it is cleared on the next press.
    var previewFailed by remember { mutableStateOf(false) }
    var voiceIndex by remember { mutableIntStateOf(0) }
    var variantOptions by remember { mutableStateOf(VoiceRows.variantsFor(voiceRows, variantNow())) }
    var variantIndex by remember { mutableIntStateOf(0) }
    var speed by remember { mutableIntStateOf(if (appPkg != null) startApp?.speed ?: 100 else entry?.speed ?: 100) }
    var volume by remember { mutableIntStateOf(if (appPkg != null) startApp?.volume ?: 100 else entry?.volume ?: 100) }
    var pitch by remember { mutableIntStateOf(if (appPkg != null) startApp?.pitch ?: 100 else entry?.pitch ?: 100) }
    var dedicated by remember { mutableStateOf(EasyVoiceTtsService.dedicatedEnginesFlag) }
    var backup by remember { mutableStateOf(if (appPkg != null) startApp?.backup ?: false else EasyVoiceTtsService.backupFor(selectedIso)) }
    // Once per row list, not on every redraw; keyed on the unavailable mark too, because a mark can arrive from a
    // scan without the rows changing.
    val unavailableVersion = EngineFinder.unavailableVersion()
    val voiceLabels = remember(voiceRows, unavailableVersion) { voiceRows.map { VoiceRows.label(context, it) } }
    // The Piper countries the scan did not report: a country whose voices are all still undownloaded still gets a row.
    val scanCodes = remember(voiceRows) {
        voiceRows.filterNotNull().filter { it.pkg == PiperVoices.ENGINE }.map { it.locale.toString() }.toSet()
    }
    val piperCountries = remember(selectedIso, catalogue, scanCodes) {
        VoiceChoices.countriesFor(selectedIso, catalogue, scanCodes)
    }
    // WHICH PHONON VOICES THIS LANGUAGE MAY BE GIVEN: those whose checkpoint has spoken on a device, each with the
    // sentence it is announced by. The licence comes from the model the voice runs on, so a row can never show one
    // model's licence beside another model's voice.
    // THE CATALOGUE'S OWN LANGUAGE CODE (2027-01-01): selectedIso is the store's ISO3 ("eng") and the catalogue says
    // "en", so this used to filter every Phonon voice out of the list while the catalogue was loaded and proven.
    val phononLanguage = phononLanguageOf(
        entry?.localeTag ?: (if (appPkg != null) appVoice()?.localeTag.orEmpty() else ""), selectedIso)
    val phononLicence = remember(phononModels) {
        val byKey = HashMap<String, String>(phononModels.size)
        for (m in phononModels) byKey[m.key] = m.licence
        byKey
    }
    val phononOffered = remember(phononVoices, phononProven, phononLanguage, phononLicence, phononCheckpoints) {
        offerableRows(phononVoices ?: emptyList(), phononProven, phononLanguage, "medium",
            { model -> phononLicence[checkpointFor(phononLanguage, model)].orEmpty() },
            { key -> phononCheckpoints?.firstOrNull { it.key == key }?.languageCode.orEmpty() })
    }
    // THE FIRST DROPDOWN'S PHONON ENTRIES: "Phonon USA", "Phonon UK", one per locale that has voices to offer - the same
    // kind of entry as "Piper USA", and the second and third dropdowns are drawn from whichever one is chosen. Declared
    // before the label list that includes them: Kotlin reads top to bottom, and a local used above its own val is a
    // compile error (this one shipped red on 2027-01-01 and the build said so).
    val phononSourcesNow = remember(phononOffered, phononLanguage) {
        phononSources(phononOffered.map { it.first }, { cc -> LangStore.countryName(cc) },
            { key -> phononModels.firstOrNull { it.key == key }?.tiers?.keys?.let { tierOrder(it) } ?: emptyList() })
    }
    val allVoiceLabels = voiceLabels + piperCountries.map { it.label } + phononSourcesNow.map { it.label }
    val phononSource = remember(phononSourcesNow, phononCode) { phononSourcesNow.firstOrNull { it.code == phononCode } }
    val downloadedWord = stringResource(R.string.piper_state_downloaded)
    val notDownloadedWord = stringResource(R.string.piper_state_not_downloaded)
    // The screen's own convention: the chosen row is rows[0], so a Piper row in front means Piper is the active engine.
    val activePiperCode = voiceRows.firstOrNull()?.takeIf { it.pkg == PiperVoices.ENGINE }?.locale?.toString()
    // A COUNTRY ROW IS A PREVIEW UNTIL ITS VOICE IS ON THE PHONE (2026-12-31, owner through main, by ear on 1427): "it
    // should stay set only if it is downloaded; if it is not downloaded the previous engine should remain". Selecting a
    // country only decides WHICH lists this screen draws. Nothing stored - engine, language tag, variant - moves until
    // the composed voice is actually on the phone, so an undownloaded pick can never leave his screen reader on an
    // engine with no voice behind it. Keyed on the language: the whole subtree is rebuilt per language, but the row list
    // is not, so a preview must not survive a move to the next language.
    var previewCode by remember(selectedIso) { mutableStateOf<String?>(null) }
    // The engine the store names for this language, as a VALUE, so a change in it is a change this screen can see. The
    // refresh below is deliberately narrow: it runs only when the store's engine differs from the row on screen, so this
    // screen's own commit (which sets the engine it just promoted) is not a rebuild, and the service's move is exactly
    // one. A language moved while the screen is open is then shown as the store has it, which is also what will speak.
    val storedEngine = remember(storeVersion, langIndex, appPkg) {
        if (appPkg != null) appVoice()?.enginePkg ?: "" else entry?.enginePkg ?: ""
    }
    LaunchedEffect(storedEngine) {
        val shown = voiceRows.firstOrNull()?.pkg ?: ""
        if (storedEngine.isEmpty() || storedEngine == shown) return@LaunchedEffect
        voiceRows = if (appPkg != null) VoiceRows.loadForApp(context, readingMode, selectedIso, appVoice())
                   else VoiceRows.load(context, readingMode, selectedIso)
        voiceIndex = 0
        variantOptions = VoiceRows.variantsFor(voiceRows, variantNow())
        variantIndex = 0
        previewCode = null
    }
    val piperCode = previewCode ?: activePiperCode
    val piperVoices = remember(piperCode, catalogue, installedNow) {
        piperCode?.let { VoiceChoices.voicesFor(it, catalogue, installedNow) } ?: emptyList()
    }
    // Only a stored variant of the country on screen says anything about these lists; another country's key, or another
    // engine's variant, names no voice here and partsOf returns null for it anyway.
    val savedParts = remember(piperCode, variantNow()) {
        VoiceChoices.partsOf(variantNow())?.takeIf { it.first == piperCode }
    }
    var piperNameIndex by remember(piperCode, piperVoices) {
        mutableIntStateOf(piperVoices.indexOfFirst { it.name == savedParts?.second }.coerceAtLeast(0))
    }
    var piperQualityIndex by remember(piperCode, piperVoices, piperNameIndex) {
        mutableIntStateOf(piperVoices.getOrNull(piperNameIndex)?.qualities?.indexOf(savedParts?.third)?.coerceAtLeast(0) ?: 0)
    }
    var piperSpeakerId by remember(piperCode, piperVoices, piperNameIndex) {
        mutableIntStateOf(PiperVoices.speakerOf(variantNow()).toInt().coerceAtLeast(-1))
    }
    val piperVoice = piperVoices.getOrNull(piperNameIndex)
    val piperQuality = piperVoice?.qualities?.getOrNull(piperQualityIndex.coerceIn(0, (piperVoice.qualities.size - 1).coerceAtLeast(0)))
    val piperComposed = if (piperCode != null && piperVoice != null && piperQuality != null)
        VoiceChoices.keyOf(piperCode, piperVoice.name, piperQuality, piperSpeakerId.toLong()) else null
    // WHAT IS STORED, AND WHEN - HIS RULE (2026-12-31): "do not set it directly; after it downloads he will go into the
    // dropdown and set it himself". So NOTHING SETS ITSELF. A finished download writes nothing; the one writer is a
    // selection he makes, and that is this function. It writes only when the voice it composes is ON THE PHONE, which is
    // what keeps the previous engine speaking when the pick is not downloaded - a previewed country, a tier that is not
    // downloaded and a speaker of a voice that is not downloaded are all refused by the same check. Cancel and failure
    // write nothing because nothing was written to undo.
    //
    // It used to be a LaunchedEffect keyed on the installed list, so a download that finished committed the selection by
    // itself. That is the machinery he told us to remove: the write belongs to the event that caused it, not to a change
    // in the world.
    fun commitPiper(code: String?, name: String?, quality: String?, speakerId: Int) {
        if (code == null || name == null || quality == null) return
        val key = VoiceChoices.keyOf(code, name, quality, speakerId.toLong())
        if (!PiperVoices.isInstalled(context, PiperVoices.keyOf(key))) return
        // A previewed country goes in front, so the rest of this screen - Test, the sliders, the next visit - speaks the
        // voice he just chose, exactly as it does for an engine the scan reported.
        val promoted = previewCode != null
        if (promoted) {
            val loc = PiperVoices.localeOfCode(code, code.substringBefore('_'))
            val row = EngineFinder.ScanVoice(PiperVoices.ENGINE, PiperVoices.ENGINE_NAME, loc, arrayListOf())
            voiceRows = listOf(row) + voiceRows.filterNotNull().filter {
                it.pkg != PiperVoices.ENGINE || it.locale.toString() != code
            }
            previewCode = null
            voiceIndex = 0
            variantIndex = 0
            if (entry != null) { entry.enginePkg = PiperVoices.ENGINE; entry.localeTag = loc.toString() }
            else appVoice()?.let { voice -> voice.enginePkg = PiperVoices.ENGINE; voice.localeTag = loc.toString() }
        }
        if (promoted || variantNow() != key) {
            if (entry != null) { entry.variant = key; LangStore.persistLanguages(context, later = true) }
            else if (appPkg != null) { appVoice()?.variant = key; LangStore.persistAppLangVoice(context, appPkg, selectedIso) }
        }
    }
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
            // A Piper row states whether anything of that country is on the phone, so the voice list says it while it is
            // being walked rather than only at the control below. The engine rows say nothing: their state is the scan's.
            val voiceRowStates = voiceLabels.map { "" } + piperCountries.map { country ->
                val here = installedNow.any { it.code == country.code }
                if (here) downloadedWord else notDownloadedWord
            } + phononSourcesNow.map { source ->
                if (PhononVoices.isInstalled(context, source.checkpoint)) downloadedWord else notDownloadedWord
            }
            // ONE LIST: the engine rows, the countries and Phonon's voices, and whichever of them he chose last is the
            // one it shows as selected.
            LabeledDropdown(stringResource(R.string.choose_voice), allVoiceLabels,
                if (phononIndex >= voiceRows.size + piperCountries.size) phononIndex else voiceIndex,
                optionStates = voiceRowStates) { picked ->
                if (picked >= voiceRows.size + piperCountries.size) {
                    // A PHONON VOICE, IN THE SAME LIST AS EVERY OTHER VOICE (2027-01-01, the owner's own path: Mix mode,
                    // Configuration, System, Add language, English, and the voice dropdown he already walks - "the same
                    // dropdown that lists Google's, the installed ones and ours"). The row IS the sentence it is
                    // announced by; picking it downloads the voice and only then moves the language onto it.
                    // A PHONON SOURCE IS CHOSEN: the second and third dropdowns now draw from it, exactly as they do for a
                    // Piper country. Nothing stored moves yet - a country is a preview until its voice is on the phone.
                    val source = phononSourcesNow.getOrNull(picked - voiceRows.size - piperCountries.size)
                    if (source != null) {
                        phononIndex = picked
                        phononCode = source.code
                        phononVoiceIndex = 0
                        // THE QUALITY HE ALREADY HAS, when this checkpoint is installed: opening the entry must not show
                        // "not downloaded" against the tier that is on the phone.
                        val onPhone = PhononVoices.installedTier(context, source.checkpoint)
                            ?: phononCheckpoints?.firstOrNull { it.key == source.checkpoint }?.defaultTier.orEmpty()
                        phononTierIndex = source.tiers.indexOf(onPhone).coerceAtLeast(0)
                        phononFailed = null
                        previewCode = null
                    }
                } else if (picked >= voiceRows.size) {
                    // A Piper country nothing of which is on the phone: this only chooses which lists the screen draws
                    // below - its Voice, its Quality, its Download. The stored engine stays where it is, so picking a
                    // country with nothing downloaded cannot take his speech away (2026-12-31, owner through main).
                    val country = piperCountries.getOrNull(picked - voiceRows.size)
                    if (country != null) {
                        previewCode = country.code
                        voiceIndex = 0
                        variantIndex = 0
                    }
                } else if (picked != 0 && picked < voiceRows.size) {
                    // A row the scan reported: that engine exists on the phone, so choosing it is a real choice and
                    // moveToFront stores it. Any preview of a country is dropped with it.
                    previewCode = null
                    if (entry != null) {
                        voiceRows = VoiceRows.moveToFront(voiceRows, picked, selectedIso, entry)
                        if (!VoiceRows.offersVariant(voiceRows, entry.variant)) entry.variant = "*Default"
                    } else if (appPkg != null) {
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
            // THE ENGINE THAT IS NOT HERE, AND A DOWNLOAD THAT FAILED, are said in a sentence beside the one list -
            // never as a second list (2027-01-01, the owner: one place, one list).
            if (!PhononTTS.available()) {
                Text(
                    text = stringResource(R.string.phonon_unavailable),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            } else if (phononOffered.isEmpty()) {
                Text(
                    text = stringResource(R.string.phonon_no_voices),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
            phononFailed?.let { failed ->
                Text(
                    text = stringResource(PhononVoices.failureKey(failed)),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
            // Nothing below here means anything until a voice is chosen: firstOrNull() is null then, the same test speakTest
            // and variantsFor use.
            if (voiceRows.firstOrNull() != null) {
                // variantsFor is empty when the engine offers none, and an empty dropdown is still a stop for a reader.
                if (piperCode != null && piperVoice != null) {
                    // THE THREE SELECTIONS, each drawn only when it has something to say: a voice list of names with no
                    // quality in them ("amy"), a quality list of the tiers this voice is actually published in, and a
                    // speaker list only for a voice of several speakers.
                    val voiceStates = piperVoices.map { voice ->
                        if (voice.qualities.any { tier -> PiperVoices.isInstalled(context, VoiceChoices.keyOf(piperCode, voice.name, tier, -1)) })
                            downloadedWord else notDownloadedWord
                    }
                    val onVoice: (Int) -> Unit = { picked ->
                        val voice = piperVoices.getOrNull(picked)
                        val tiers = voice?.qualities ?: emptyList()
                        val code = piperCode
                        val onPhone = { tier: String ->
                            voice != null && PiperVoices.isInstalled(context, VoiceChoices.keyOf(code, voice.name, tier, -1))
                        }
                        // LAND ON A TIER THE PHONE HAS (2026-12-31, owner through main, by ear: "selected a downloaded
                        // voice and nothing changed"). This used to reset the tier to index 0, the LOWEST one, so
                        // picking "amy" with only her medium on the phone composed amy-low - not on the phone, so the
                        // commit was refused and nothing happened, while the row he picked said "Downloaded". The
                        // stored tier wins when it is installed, then any installed tier, then the lowest as before.
                        val storedTier = savedParts?.takeIf { it.second == voice?.name }?.third
                        val landing = tiers.firstOrNull { it == storedTier && onPhone(it) }
                            ?: tiers.firstOrNull { onPhone(it) }
                            ?: storedTier?.takeIf { tiers.contains(it) }
                            ?: tiers.firstOrNull()
                        piperNameIndex = picked
                        piperQualityIndex = tiers.indexOf(landing).coerceAtLeast(0)
                        // The speaker is kept when the stored one belongs to this voice: choosing a voice must not
                        // silently move a voice of several speakers back to its default speaker.
                        val kept = PiperVoices.speakerOf(variantNow()).toInt()
                        piperSpeakerId = if (voice != null && voice.speakers.any { it.second.toInt() == kept }) kept else -1
                        commitPiper(code, voice?.name, landing, piperSpeakerId)
                    }
                    val onQuality: (Int) -> Unit = { picked ->
                        piperQualityIndex = picked
                        commitPiper(piperCode, piperVoice.name, piperVoice.qualities.getOrNull(picked), piperSpeakerId)
                    }
                    VoiceAndQualityRows(
                        stringResource(R.string.piper_voice), piperVoices.map { it.name }, voiceStates, piperNameIndex, onVoice,
                        stringResource(R.string.piper_quality),
                        piperVoice.qualities.map { PiperVoices.qualityLabel(context, it) },
                        piperVoice.qualities.map { tier ->
                            if (PiperVoices.isInstalled(context, VoiceChoices.keyOf(piperCode, piperVoice.name, tier, -1)))
                                downloadedWord else notDownloadedWord
                        },
                        piperQualityIndex, onQuality, true,
                    )
                    if (piperVoice.speakers.size > 1) {
                        val speakerLabels = piperVoice.speakers.map { stringResource(R.string.piper_speaker_named, it.first) }
                        val speakerIndex = piperVoice.speakers.indexOfFirst { it.second.toInt() == piperSpeakerId }.coerceAtLeast(0)
                        LabeledDropdown(stringResource(R.string.piper_speaker), speakerLabels, speakerIndex) { picked ->
                            piperSpeakerId = piperVoice.speakers.getOrNull(picked)?.second?.toInt() ?: -1
                            commitPiper(piperCode, piperVoice.name, piperQuality, piperSpeakerId)
                        }
                    }
                } else if (phononSource != null) {
                    // PHONON IN THE SAME THREE SLOTS (2027-01-01, the owner's shape): its voices in the voice dropdown, the
                    // checkpoint's tiers in the quality one, and the same download button below - the name in the first
                    // dropdown is the only difference. A voice is written onto the language only when its file AND its
                    // checkpoint are on the phone, the rule every other row follows.
                    val rows = phononSource.voices
                    val checkpoint = phononSource.checkpoint
                    // THE TIER IN FORCE: what the quality dropdown shows, what the download fetches, and what every row
                    // and every tier says it is. One value, so the three cannot disagree.
                    val tier = phononSource.tiers.getOrNull(phononTierIndex).orEmpty()
                    val tierWord = if (tier.isEmpty()) "" else PiperVoices.qualityLabel(context, tier)
                    // A ROW IS ON THE PHONE WHEN ITS VOICE FILE AND ITS CHECKPOINT AT THIS TIER ARE: the same rule the
                    // rows have always had, with the tier added - a checkpoint holding the medium weights is not a low
                    // download.
                    val onPhone: (PhononRow) -> Boolean = { row ->
                        PhononVoices.isInstalledAt(context, checkpoint, tier) &&
                            PhononVoices.catalogFile(context, row.catalogId).isFile
                    }
                    val commitPhonon: (PhononRow) -> Unit = { row ->
                        val voice = phononVoices?.firstOrNull { it.id == row.catalogId }
                        if (voice != null) {
                            if (entry != null) {
                                entry.enginePkg = PhononVoices.ENGINE
                                entry.localeTag = row.locale
                                entry.variant = voice.id
                                LangStore.persistLanguages(context, later = true)
                            } else if (appPkg != null) {
                                appVoice()?.let { v -> v.enginePkg = PhononVoices.ENGINE; v.localeTag = row.locale; v.variant = voice.id }
                                LangStore.persistAppLangVoice(context, appPkg, selectedIso)
                            }
                        }
                    }
                    val onVoice: (Int) -> Unit = { picked ->
                        val row = rows.getOrNull(picked)
                        if (row != null) {
                            phononVoiceIndex = picked
                            phononFailed = null
                            if (onPhone(row)) commitPhonon(row)
                        }
                    }
                    // CHOOSING A QUALITY IS CHOOSING A FILE: the language moves onto the voice only when that tier is the
                    // one on the phone, so a tier he has not downloaded never becomes the thing that speaks.
                    val onQuality: (Int) -> Unit = { picked ->
                        phononTierIndex = picked
                        val row = rows.getOrNull(phononVoiceIndex)
                        val now = phononSource.tiers.getOrNull(picked).orEmpty()
                        if (row != null && PhononVoices.isInstalledAt(context, checkpoint, now) &&
                            PhononVoices.catalogFile(context, row.catalogId).isFile) commitPhonon(row)
                    }
                    VoiceAndQualityRows(
                        stringResource(R.string.piper_voice), rows.map { it.announce(tierWord) },
                        rows.map { row -> if (onPhone(row)) downloadedWord else notDownloadedWord },
                        phononVoiceIndex, onVoice,
                        stringResource(R.string.piper_quality), phononSource.tiers.map { PiperVoices.qualityLabel(context, it) },
                        phononSource.tiers.map { t ->
                            // A TIER IS DOWNLOADED WHEN ITS OWN WEIGHTS ARE THE ONES IN THE FOLDER - not when the
                            // checkpoint exists (2027-01-01). A dropdown that lists three tiers and can only ever
                            // deliver the middle one is the defect main named.
                            if (PhononVoices.isInstalledAt(context, checkpoint, t)) downloadedWord else notDownloadedWord
                        },
                        phononTierIndex, onQuality,
                        phononSource.tiers.size > 1,
                    )
                    // THE DOWNLOAD BUTTON, THE SAME ONE PIPER'S ROWS GET (2027-01-01): it appears when the chosen voice is
                    // not on the phone, it says what it is doing while it does it, and when it finishes the language is
                    // moved onto that voice - which is the one writer this screen has, for either engine.
                    val chosen = rows.getOrNull(phononVoiceIndex)
                    val chosenVoice = chosen?.let { row -> phononVoices?.firstOrNull { it.id == row.catalogId } }
                    val here = chosen != null && onPhone(chosen)
                    val progress = phononDownloads[checkpoint]
                    if (!here && chosenVoice != null) {
                        if (progress != null && progress.total > 0) {
                            Text(
                                text = stringResource(R.string.piper_downloading,
                                    java.text.NumberFormat.getPercentInstance()
                                        .format((progress.done * 100 / progress.total) / 100.0)),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                                    .semantics { liveRegion = LiveRegionMode.Polite }
                            )
                        }
                        EvButton(
                            stringResource(R.string.piper_download),
                            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            R.drawable.ic_download
                        ) {
                            phononFailed = null
                            scope.launch {
                                try {
                                    withContext(Dispatchers.IO) {
                                        // THE CHECKPOINT FIRST, AT THE CHOSEN TIER, THEN THE VOICE: the voice file is
                                        // 256 KB and the folder the engine loads is 55 to 103 MB depending on the tier,
                                        // and a voice without its checkpoint is a pick that installs and then speaks
                                        // nothing. The tier is what makes the quality dropdown a choice rather than a
                                        // label (2027-01-01).
                                        PhononVoices.ensureCheckpoint(context, checkpoint, tier)
                                        PhononVoices.installCatalogVoice(context, chosenVoice, phononBase)
                                    }
                                    if (entry != null) {
                                        entry.enginePkg = PhononVoices.ENGINE
                                        entry.localeTag = chosen.locale
                                        entry.variant = chosenVoice.id
                                        LangStore.persistLanguages(context, later = true)
                                    } else if (appPkg != null) {
                                        appVoice()?.let { v ->
                                            v.enginePkg = PhononVoices.ENGINE; v.localeTag = chosen.locale; v.variant = chosenVoice.id
                                        }
                                        LangStore.persistAppLangVoice(context, appPkg, selectedIso)
                                    }
                                } catch (ex: Throwable) {
                                    phononFailed = ex
                                }
                            }
                        }
                    }
                    phononFailed?.let { failed ->
                        Text(
                            text = stringResource(PhononVoices.failureKey(failed)),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite }
                        )
                    }
                } else if (variantOptions.isNotEmpty()) {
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
                // Standard size and centred (owner, 2026-09-17). `Modifier.align` is a ColumnScope member: importing it is an
                // unresolved reference, the scope-only trap ktimports catches.
                // ONE TEST BUTTON, TWO BEHAVIOURS (owner through main, 2026-12-31: "fold Preview into the Test button").
                // The voice on screen is spoken by the engine when it is on the phone, and played from the publisher's own
                // recording when it is not - so a voice can be heard before it is downloaded, and Preview is not a second
                // control. One label, one position, and it says so out loud when it cannot play.
                val shownKey = if (piperCode != null && piperVoice != null) piperComposed else null
                val shownOnPhone = shownKey != null && PiperVoices.isInstalled(context, PiperVoices.keyOf(shownKey))
                EvButton(
                    stringResource(R.string.test_voice),
                    Modifier.align(Alignment.CenterHorizontally).padding(horizontal = 16.dp, vertical = 8.dp),
                    R.drawable.ic_play_arrow,
                    // speakTest reaches a TextToSpeech client that may already be dead; the click is wrapped as 5.7.7.26 does.
                    onClick = {
                        try {
                            previewFailed = false
                            val key = shownKey
                            if (key != null && !shownOnPhone) {
                                val url = catalogue.firstOrNull { it.key == PiperVoices.keyOf(key) }
                                    ?.let { voice -> PiperVoices.previewUrlFor(voice, piperSpeakerId.toLong()) }
                                if (url != null && onPreview != null) onPreview(url) { previewFailed = true }
                                else previewFailed = true
                            } else {
                                // The row list the engine is spoken through: the Piper row for the voice on screen when
                                // one is shown (a previewed country is not in front yet), else the screen's own rows.
                                val code = piperCode
                                val rowsForTest = if (key != null && code != null) {
                                    val loc = PiperVoices.localeOfCode(code, code.substringBefore('_'))
                                    listOf(EngineFinder.ScanVoice(PiperVoices.ENGINE, PiperVoices.ENGINE_NAME, loc,
                                        arrayListOf(key)))
                                } else voiceRows
                                VoiceRows.speakTest(rowsForTest, key ?: variantNow(), selectedIso, testTtsProvider(),
                                    sampleProvider, appPkg ?: "",
                                    onNoSample = {
                                        InAppMessage.show(resources.getString(R.string.toast_test_no_sample))
                                    }, whenReady = testWhenReady, beforeSpeak = onTestSpeak)
                            }
                        } catch (_: Exception) {
                            InAppMessage.show(resources.getString(R.string.toast_test_error))
                        }
                    }
                )
                if (previewFailed) Text(
                    text = stringResource(R.string.preview_unavailable),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                )
                // THE ONE NEW CONTROL (owner through main, 2026-12-31): Download when the chosen voice is not on the
                // phone, Delete when it is, in the same place as Test. A voice that is not downloaded is still in the
                // lists above, carrying that state here rather than being hidden.
                if (piperCode != null && piperComposed != null && piperVoice != null) {
                    val piperKey = PiperVoices.keyOf(piperComposed)
                    // The catalogue's own entry for what is composed: it is what Download fetches, and it is what
                    // InAppVoices.fullLabel needs - a VoiceChoices.Voice is this screen's row, not the catalogue's.
                    val catalogueVoice = catalogue.firstOrNull { it.key == piperKey }
                    val progress = downloads[piperKey]
                    val failure = downloadFailures[piperKey]
                    val onPhone = PiperVoices.isInstalled(context, piperKey)
                    val percent = if (progress != null && progress.total > 0) (progress.done * 100 / progress.total).toInt() else 0
                    when {
                        progress != null -> {
                            // THE SAME TWO NODES THE DOWNLOAD SCREEN HAD, because the first version of this one lost them:
                            // a polite live region that steps in tens (the phone's own percentage format, not a "%" glued
                            // on) and a determinate LinearProgressIndicator, which carries ProgressBarRangeInfo so a reader
                            // can ask for the figure at any moment. No liveRegion on the bar: the same number would be
                            // announced twice.
                            Text(
                                text = if (progress.preparing) stringResource(R.string.piper_preparing)
                                       else stringResource(R.string.piper_downloading,
                                           java.text.NumberFormat.getPercentInstance().format((percent / 10) * 10 / 100.0)),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                                    .semantics { liveRegion = LiveRegionMode.Polite }
                            )
                            if (progress.total > 0) {
                                LinearProgressIndicator(
                                    progress = { (progress.done.toFloat() / progress.total).coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                                )
                            }
                            EvButton(
                                stringResource(R.string.piper_cancel),
                                Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                R.drawable.ic_play_arrow,
                                outlined = true
                            ) {
                                PiperVoices.cancel(piperKey)
                            }
                        }
                        onPhone -> EvButton(
                            stringResource(R.string.piper_delete),
                            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            R.drawable.ic_restore,
                            outlined = true
                        ) {
                            val label = if (catalogueVoice != null) InAppVoices.fullLabel(context, catalogueVoice) else piperKey
                            InAppVoices.delete(context, piperKey) { gone ->
                                scope.launch {
                                    InAppMessage.show(resources.getString(if (gone) R.string.voice_deleted else R.string.voice_delete_failed, label))
                                }
                            }
                        }
                        else -> EvButton(
                            stringResource(R.string.piper_download),
                            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            R.drawable.ic_download
                        ) {
                            catalogueVoice?.let { voice -> PiperVoices.download(context, voice) }
                        }
                    }
                    if (failure != null) Text(
                        text = stringResource(failure),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }
                // Written to the object the service reads, so Test hears it at once; saved when the screen is left.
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
                // Backup TTS is one per language since 2026-10-06, named "Invert TTS" since 2026-11-12, and shown only with a
                // voice chosen: with "*Disabled" there is no chosen TTS for it to stand in for.
                SettingSwitch(
                    label = stringResource(R.string.backup_tts),
                    checked = backup
                ) { picked ->
                    backup = picked
                    if (appPkg != null) LangStore.setAppBackup(context, appPkg, selectedIso, picked)
                    else LangStore.setBackup(context, selectedIso, picked)
                }
                SettingDescription(stringResource(R.string.backup_tts_description))
            } else {
                // Never leave the screen with nothing to perceive.
                Text(
                    text = stringResource(R.string.no_voice_selected),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
            // No "Experimental" heading (owner, 2026-09-17): a heading over a one-member group is a stop that says nothing.
            // The description is its own focus stop, as on the Advanced screen.
            SettingSwitch(
                label = stringResource(R.string.dedicated_engines),
                checked = dedicated,
                enabled = readingMode != "google"
            ) { picked -> dedicated = picked; EasyVoiceTtsService.dedicatedEnginesFlag = picked }
            SettingDescription(stringResource(R.string.dedicated_engines_description))
            // Hidden with one language; at the ends the buttons are disabled rather than removed, so the layout holds and the
            // reader hears "disabled".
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
