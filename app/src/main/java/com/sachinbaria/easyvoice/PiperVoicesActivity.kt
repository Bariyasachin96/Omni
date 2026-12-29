package com.sachinbaria.easyvoice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Bundle
import android.text.format.Formatter
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ==========================================================================
//  DOWNLOAD PIPER VOICES (owner, 2026-11-25: "more option ke andar Jo
//  download Piper voices ... language iska drop down voice iska drop downlis
//  aur quality ke top down list aur vah preview button aur download button").
//
//  Three dropdowns, chosen in order -- a language, then one of its voices, then
//  one of that voice's qualities (each quality is its own download, its size
//  shown with it) -- and two buttons: Preview plays the recording the voice's
//  publisher publishes of it (streamed, nothing kept), Download fetches the voice
//  (Cancel while it runs, Delete once it is on the phone). A downloaded voice
//  appears for its language in System voice configuration, beside the other
//  engines' voices, the next time the main screen shows (EngineFinder.
//  piperVoicesChanged).
//
//  The progress line is a polite live region and moves in steps of ten per
//  cent, so a screen reader hears the download go on without being talked over.
// ==========================================================================
class PiperVoicesActivity : EvActivity() {
    private var player: MediaPlayer? = null
    private val previewing = mutableStateOf<String?>(null)
    // THE SAMPLE TAKES THE AUDIO (2026-12-22, AudioFocus). Before this it took
    // nothing: a call, a navigation prompt or another app's speech played over
    // the sample, the music under it was never ducked, and a call that arrived
    // while it streamed was played over. Now the sample asks for the audio when
    // it starts and gives it back when it ends; another app's ducking request
    // lowers it; a call or another app's own sound pauses it, and the rest of
    // the sample plays when the audio comes back.
    private val sound = object : AudioFocus.Sound {
        override val playing: Boolean
            get() = try { player?.isPlaying == true } catch (_: Exception) { false }
        override fun setVolume(volume: Float) { try { player?.setVolume(volume, volume) } catch (_: Exception) { } }
        override fun pause() { try { player?.pause() } catch (_: Exception) { } }
        override fun resume() { try { player?.start() } catch (_: Exception) { stopPreview() } }
        override fun end() { stopPreview() }
    }
    private val sample by lazy { AudioFocus.Sample { sound } }
    // THE OUTPUT LEAVES AND THE SAMPLE GOES WITH IT (2026-12-25). Android sends
    // ACTION_AUDIO_BECOMING_NOISY when headphones are unplugged or a Bluetooth output
    // goes away. Registered only while a sample is playing, and it ends the sample
    // instead of pausing it: an audition has nothing to resume into, and end() is the
    // ending that gives the audio back and puts the button back.
    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) sample.noisy()
        }
    }
    private var noisyRegistered = false
    private val focus by lazy { AudioFocus(this, SpeechRoute.accessibility, sample) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PiperVoices.loadCatalog(this)
        setContent {
            EasyVoiceTheme {
                val catalog by PiperVoices.catalog.collectAsStateWithLifecycle()
                val metered by PiperVoices.meteredWaiting.collectAsStateWithLifecycle()
                val failed by PiperVoices.catalogFailed.collectAsStateWithLifecycle()
                val installed by PiperVoices.installedVoices.collectAsStateWithLifecycle()
                val downloads by PiperVoices.downloads.collectAsStateWithLifecycle()
                val failures by PiperVoices.failures.collectAsStateWithLifecycle()
                val context = LocalContext.current
                LaunchedEffect(Unit) { withContext(Dispatchers.IO) { PiperVoices.installed(context) } }
                PiperVoicesScreen(
                    catalog = catalog,
                    listFailed = failed,
                    installedKeys = installed?.map { it.key }?.toSet() ?: emptySet(),
                    downloads = downloads,
                    failures = failures,
                    previewing = previewing.value,
                    onRetry = { PiperVoices.loadCatalog(context) },
                    onPreview = { voice, speaker -> togglePreview(voice, speaker) },
                    onDownload = { voice -> PiperVoices.download(context, voice) },
                    // Two transports, two cancels: the in-place fetch closes its
                    // connection, the system downloader is told to remove its requests.
                    onCancel = { voice -> PiperVoices.cancel(voice.key); PiperVoices.cancelSystemDownload(context, voice.key) },
                    onDelete = { voice -> deleteVoice(voice) }
                )
                // MOBILE DATA IS ASKED FOR, NOT REFUSED. The copy of the question is
                // the owner's: res/values/strings.xml, piper_metered_question.
                metered?.let { voice ->
                    AlertDialog(
                        onDismissRequest = { PiperVoices.dismissMetered() },
                        confirmButton = {
                            TextButton(onClick = { PiperVoices.downloadAnyway(context) }) {
                                Text(stringResource(R.string.piper_metered_continue))
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { PiperVoices.dismissMetered() }) {
                                Text(stringResource(R.string.piper_cancel))
                            }
                        },
                        title = { Text(stringResource(R.string.piper_metered_title)) },
                        text = {
                            Text(stringResource(
                                R.string.piper_metered_question,
                                InAppVoices.fullLabel(context, voice),
                                Formatter.formatShortFileSize(context, voice.downloadSize)
                            ))
                        }
                    )
                }
            }
        }
    }

    // Off the phone, said once (a message, which a screen reader reads): the
    // button turning back into Download says nothing on its own.
    // THE TOAST SAYS WHAT HAPPENED, NOT WHAT WAS ASKED FOR (2026-12-24). The delete is
    // queued behind the engine letting the voice go, and it can fail: the folder may not
    // come off the phone. "Deleted" was said before either was known.
    private fun deleteVoice(voice: PiperVoices.Voice) {
        val label = InAppVoices.fullLabel(this, voice)
        InAppVoices.delete(this, voice.key) { gone ->
            runOnUiThread {
                InAppMessage.show(getString(if (gone) R.string.voice_deleted else R.string.voice_delete_failed, label))
            }
        }
    }

    private fun togglePreview(voice: PiperVoices.Voice, speaker: Long) {
        val key = previewKey(voice, speaker)
        if (previewing.value == key) { stopPreview(); return }
        stopPreview()
        val url = PiperVoices.previewUrlFor(voice, speaker) ?: return
        val mp = MediaPlayer()
        try {
            // Accessibility speech, not media: the sample is the voice the screen
            // reader will use, so it is routed to the same device the reader's
            // voice goes to (AppSpeech says why that matters).
            mp.setAudioAttributes(SpeechRoute.accessibility)
            mp.setDataSource(url)
            mp.setOnPreparedListener { if (player === it) it.start() }
            mp.setOnCompletionListener { if (player === it) stopPreview() }
            mp.setOnErrorListener { which, _, _ ->
                if (player === which) {
                    stopPreview()
                    InAppMessage.show(getString(R.string.piper_preview_failed))
                }
                true
            }
            player = mp
            previewing.value = key
            sample.ended()
            focus.request()
            try {
                ContextCompat.registerReceiver(this, noisy,
                    IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
                noisyRegistered = true
            } catch (_: Throwable) {}
            mp.prepareAsync()
        } catch (ex: Exception) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper preview: " + ex.toString())
            if (player === mp) stopPreview() else try { mp.release() } catch (_: Exception) {}
            InAppMessage.show(getString(R.string.piper_preview_failed))
        }
    }

    private fun stopPreview() {
        if (noisyRegistered) {
            noisyRegistered = false
            try { unregisterReceiver(noisy) } catch (_: Throwable) {}
        }
        sample.ended()
        focus.abandon()
        val mp = player ?: return
        player = null
        previewing.value = null
        try { mp.stop() } catch (_: Exception) {}
        try { mp.release() } catch (_: Exception) {}
    }

    // THE SCREEN'S RESUME, NOT ONLY ITS CREATE (2026-12-24, build 1238). The user sits
    // here while a voice downloads, so this is the moment to look: a download that
    // finished while this process was dead is the initializer's job
    // (LangStore.SettingsPreload), and one that finishes while the process lives is the
    // completion receiver's, but the person in front of the screen must not depend on
    // either -- coming back to it is enough, and it is what they will do.
    override fun onResume() {
        super.onResume()
        PiperVoices.reconcile(this)
    }

    override fun onStop() {
        super.onStop()
        stopPreview()
    }
}

// The order the qualities are offered in, smallest first.
private val QUALITY_ORDER = listOf("x_low", "low", "medium", "high")

// What is being previewed: a voice, and the speaker of one with several.
private fun previewKey(voice: PiperVoices.Voice, speaker: Long): String = if (voice.speakers.isEmpty()) voice.key else voice.key + "#" + speaker

@Composable
fun PiperVoicesScreen(
    catalog: List<PiperVoices.Voice>?,
    listFailed: Boolean,
    installedKeys: Set<String>,
    downloads: Map<String, PiperVoices.Progress>,
    failures: Map<String, Int>,
    previewing: String?,
    onRetry: () -> Unit,
    onPreview: (PiperVoices.Voice, Long) -> Unit,
    onDownload: (PiperVoices.Voice) -> Unit,
    onCancel: (PiperVoices.Voice) -> Unit,
    onDelete: (PiperVoices.Voice) -> Unit
) {
    val context = LocalContext.current
    ResponsiveContent {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            SectionHeader(stringResource(R.string.piper_header))
            SettingDescription(stringResource(R.string.piper_intro))
            when {
                catalog == null && listFailed -> {
                    SettingDescription(stringResource(R.string.piper_list_failed))
                    ActionButton(stringResource(R.string.piper_try_again), 0, onRetry)
                }
                catalog == null -> Text(
                    text = stringResource(R.string.piper_loading),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                )
                else -> PiperChooser(context, catalog, installedKeys, downloads, failures, previewing,
                    onPreview, onDownload, onCancel, onDelete)
            }
        }
    }
}

@Composable
private fun PiperChooser(
    context: Context,
    catalog: List<PiperVoices.Voice>,
    installedKeys: Set<String>,
    downloads: Map<String, PiperVoices.Progress>,
    failures: Map<String, Int>,
    previewing: String?,
    onPreview: (PiperVoices.Voice, Long) -> Unit,
    onDownload: (PiperVoices.Voice) -> Unit,
    onCancel: (PiperVoices.Voice) -> Unit,
    onDelete: (PiperVoices.Voice) -> Unit
) {
    // The languages, by their names in the phone's language ("Hindi, India"),
    // sorted as the Languages screen sorts.
    val languages = remember(catalog) {
        val byCode = catalog.groupBy { it.code }
        val labels = byCode.mapValues { (_, voices) -> InAppVoices.languageLabel(context, voices.first()) }
        val collator = java.text.Collator.getInstance()
        byCode.keys.sortedWith { a, b -> collator.compare(labels[a] ?: a, labels[b] ?: b) }.map { it to (labels[it] ?: it) }
    }
    if (languages.isEmpty()) return
    var languageIndex by rememberSaveable { mutableIntStateOf(0) }
    var voiceIndex by rememberSaveable { mutableIntStateOf(0) }
    var qualityIndex by rememberSaveable { mutableIntStateOf(0) }
    var speakerIndex by rememberSaveable { mutableIntStateOf(0) }
    // THE SCREEN OPENS ON A DOWNLOADED VOICE (owner, 2026-12-02: "han use time
    // per Aata Hai Jab voice download ho jata hai ... but Jab fir se Dekhte Hain
    // To Nahin Dikhta Hai"): it used to open on the first language of the list,
    // so a voice downloaded earlier -- and its Delete button -- was several
    // dropdowns away. Once the voices on the phone are known, the dropdowns move
    // to the first of them; never after a dropdown was changed by hand.
    var placed by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(installedKeys, languages) {
        if (placed || installedKeys.isEmpty()) return@LaunchedEffect
        placed = true
        val at = languages.indexOfFirst { (c, _) -> catalog.any { it.code == c && it.key in installedKeys } }
        if (at < 0) return@LaunchedEffect
        val ofIt = catalog.filter { it.code == languages[at].first }
        val itsNames = ofIt.map { it.name }.distinct().sorted()
        val nameAt = itsNames.indexOfFirst { n -> ofIt.any { it.name == n && it.key in installedKeys } }.coerceAtLeast(0)
        val itsQualities = ofIt.filter { it.name == itsNames[nameAt] }.sortedBy { QUALITY_ORDER.indexOf(it.quality).let { i -> if (i < 0) 99 else i } }
        languageIndex = at
        voiceIndex = nameAt
        qualityIndex = itsQualities.indexOfFirst { it.key in installedKeys }.coerceAtLeast(0)
        speakerIndex = 0
    }
    val code = languages[languageIndex.coerceIn(0, languages.size - 1)].first
    val ofLanguage = catalog.filter { it.code == code }
    val names = ofLanguage.map { it.name }.distinct().sorted()
    val name = names[voiceIndex.coerceIn(0, names.size - 1)]
    val qualities = ofLanguage.filter { it.name == name }.sortedBy { QUALITY_ORDER.indexOf(it.quality).let { i -> if (i < 0) 99 else i } }
    val voice = qualities[qualityIndex.coerceIn(0, qualities.size - 1)]
    val downloaded = stringResource(R.string.piper_downloaded_short)

    // A language with a voice on the phone says so, as its voices and qualities do.
    LanguagePicker(
        label = stringResource(R.string.piper_language),
        options = languages.map { (c, label) ->
            if (catalog.any { it.code == c && it.key in installedKeys }) context.getString(R.string.name_and_detail, label, downloaded) else label
        },
        selectedIndex = languageIndex.coerceIn(0, languages.size - 1)
    ) {
        placed = true
        languageIndex = it; voiceIndex = 0; qualityIndex = 0; speakerIndex = 0
    }
    LabeledDropdown(stringResource(R.string.piper_voice), names.map { n ->
        if (ofLanguage.any { it.name == n && it.key in installedKeys }) context.getString(R.string.name_and_detail, n, downloaded) else n
    }, voiceIndex.coerceIn(0, names.size - 1)) {
        placed = true
        voiceIndex = it; qualityIndex = 0; speakerIndex = 0
    }
    LabeledDropdown(stringResource(R.string.piper_quality), qualities.map { q ->
        val label = context.getString(R.string.name_and_detail, PiperVoices.qualityLabel(context, q.quality),
            Formatter.formatShortFileSize(context, q.downloadSize))
        if (q.key in installedKeys) context.getString(R.string.name_and_detail, label, downloaded) else label
    }, qualityIndex.coerceIn(0, qualities.size - 1)) {
        placed = true
        qualityIndex = it; speakerIndex = 0
    }
    // A voice of several speakers: which one Preview plays (the download holds
    // them all; each is its own choice in System voice configuration).
    val speakers = voice.speakers
    val speaker = if (speakers.isEmpty()) -1L else speakers[speakerIndex.coerceIn(0, speakers.size - 1)].second
    if (speakers.size > 1) {
        LabeledDropdown(stringResource(R.string.piper_speaker), speakers.mapIndexed { i, (speakerName, _) ->
            context.getString(R.string.name_and_detail, (i + 1).toString(), speakerName)
        }, speakerIndex.coerceIn(0, speakers.size - 1)) {
            placed = true
            speakerIndex = it
        }
    }

    val progress = downloads[voice.key]
    val isInstalled = voice.key in installedKeys
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        EvButton(
            label = stringResource(if (previewing == previewKey(voice, speaker)) R.string.piper_stop_preview else R.string.piper_preview),
            modifier = Modifier.weight(1f),
            outlined = true,
            enabled = PiperVoices.previewUrlFor(voice, speaker) != null
        ) { onPreview(voice, speaker) }
        when {
            progress != null -> EvButton(stringResource(R.string.piper_cancel), Modifier.weight(1f)) { onCancel(voice) }
            isInstalled -> EvButton(stringResource(R.string.piper_delete), Modifier.weight(1f), outlined = true) { onDelete(voice) }
            else -> EvButton(stringResource(R.string.piper_download), Modifier.weight(1f)) { onDownload(voice) }
        }
    }
    // What is happening to this voice, said once per change.
    val status = when {
        progress?.preparing == true -> stringResource(R.string.piper_preparing)
        // The system downloader has it: no percentage on this row, because the real one is
        // in Easy Voice's own notification (VoiceDownloadNotice) and a second number here
        // could only disagree with it -- and would chatter at a screen reader once a second.
        progress != null && progress.system -> stringResource(R.string.piper_downloading_system)
        progress != null -> {
            val percent = if (progress.total > 0) (progress.done * 100 / progress.total).toInt() else 0
            // The phone's own way of writing a percentage ("40%", "٤٠٪").
            stringResource(R.string.piper_downloading, java.text.NumberFormat.getPercentInstance().format((percent / 10) * 10 / 100.0))
        }
        isInstalled -> stringResource(R.string.piper_downloaded)
        failures[voice.key] != null -> stringResource(failures[voice.key] ?: R.string.piper_failed_network)
        else -> ""
    }
    if (status.isNotEmpty()) {
        Text(
            text = status,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
                .semantics { liveRegion = LiveRegionMode.Polite }
        )
    }
    // A DETERMINATE BAR IS THE NUMBER A READER CAN ASK FOR (2026-12-27). The line above steps in tens and speaks when it
    // changes, which is right for a live region and no use to anyone who wants the figure now; a LinearProgressIndicator
    // carries ProgressBarRangeInfo, so the value is on the node whenever a screen reader asks. No liveRegion on the bar,
    // or the same percentage would be announced twice, once by each. Drawn only where a real fraction exists: the system
    // downloader's row says so in words and has no number of its own to draw.
    if (progress != null && !progress.system && progress.total > 0) {
        LinearProgressIndicator(
            progress = { (progress.done.toFloat() / progress.total).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
        )
    }
}

// THE 137-ITEM PICKER IS A SHEET, NOT A MENU (2026-12-27). A DropdownMenu asks its content for an INTRINSIC width, and a
// lazy list is a SubcomposeLayout that cannot answer it -- VoiceScreen.kt records the IllegalStateException and the size
// modifier that did not fix it. So the language list had to be composed IN FULL inside a menu, with hand-written
// CollectionInfo and a measured open offset to keep it usable at 137 rows. A ModalBottomSheet is a container a LazyColumn
// is allowed in: rows compose as they scroll, the sheet owns the scrim, back and the drag handle, and the list publishes
// its own position information instead of having it written by hand.
//
// NAMED, BOTH WAYS. The heading above the list is the group's name, and the rows are selectable with Role.RadioButton
// inside a selectableGroup, so a reader says "Hindi, 12 of 137, selected" -- the same information the menu gave, without
// the menu's limit. The button below the label keeps the dropdown's name: label and current value, one node, the same
// string the dropdown used, so what a screen reader hears on the closed control has not changed.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LanguagePicker(label: String, options: List<String>, selectedIndex: Int, onSelect: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    // HIDDEN OR EXPANDED, NEVER HALF (2026-12-27). rememberModalBottomSheetState's skipPartiallyExpanded is deprecated
    // in material3 1.5.0 and -Werror makes that fatal, and the replacement is not a rename: SheetState no longer has a
    // skipPartiallyExpanded flag at all - it decides which rest positions EXIST by the set of enabled values, so leaving
    // PartiallyExpanded out of that set is how the same choice is said now. It matters here rather than being a
    // formality: this sheet is 137 rows and taller than the screen, so with PartiallyExpanded enabled it would open at
    // half height and the list would stay in a half sheet until the reader dragged or double-tapped it open - a
    // different surface and an extra gesture, for a blind user first.
    val sheet = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
    )
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val labelName = label.trimEnd(' ', ':')
    val selected = if (selectedIndex >= 0 && selectedIndex < options.size) options[selectedIndex] else ""
    // The same string the dropdown named itself with, so the closed control has not changed what it says.
    val spokenName = stringResource(R.string.name_and_detail, labelName, selected)
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(top = 4.dp, bottom = 2.dp).clearAndSetSemantics { }
        )
        // THE BUTTON'S LABEL IS DRAWN, NOT A NODE (2026-12-27). The ATF check named this control and not the list: the
        // string it reports is the NAME, "Language, English, United States" - spokenName on the modifier below - and a
        // Text inside a button is a semantics child whatever that modifier says, because clearAndSetSemantics clears
        // what a node SAYS without removing it. SilentText is a Layout with content = {} and no semantics modifier, so
        // the button carries its name and has nothing inside it. Same package, and OutlinedButton supplies the
        // LocalContentColor and LocalTextStyle it draws with, so it looks unchanged.
        OutlinedButton(
            onClick = { open = true },
            modifier = Modifier.fillMaxWidth()
                .semantics { contentDescription = spokenName }
        ) { SilentText(selected) }
    }
    if (open) {
        ModalBottomSheet(onDismissRequest = { open = false }, sheetState = sheet) {
            Text(
                text = labelName,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).semantics { heading() }
            )
            LazyColumn(Modifier.fillMaxWidth()) {
                itemsIndexed(options) { index, option ->
                    Row(
                        // ONE NODE, THE SAME WAY EVERY OTHER SELECTABLE ROW IN THIS APP IS ONE NODE (2026-12-27). The
                        // ATF check named this row: "Language, English, United States" had 1 semantics child, the Text,
                        // so a reader met the row and then a second stop inside it. selectable carries the role, the
                        // selected state and the click; the clearing node AFTER it adds the name and takes the
                        // descendants out of the tree, and the Text is silenced for the same reason - this is
                        // LabeledRadioGroup's shape in ModesScreen.kt, which the same check already passes.
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(
                                selected = index == selectedIndex,
                                role = Role.RadioButton,
                                onClick = {
                                    if (index != selectedIndex) haptic.toggled(true)
                                    onSelect(index)
                                    scope.launch { sheet.hide() }
                                    open = false
                                }
                            )
                            .clearAndSetSemantics { contentDescription = option }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            option,
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.clearAndSetSemantics { }
                        )
                    }
                }
            }
        }
    }
}
