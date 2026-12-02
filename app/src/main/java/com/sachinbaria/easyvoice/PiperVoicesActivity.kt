package com.sachinbaria.easyvoice
import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Bundle
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// ==========================================================================
//  DOWNLOAD PIPER VOICES (owner, 2026-11-25: "more option ke andar Jo
//  download Piper voices ... language iska drop down voice iska drop downlis
//  aur quality ke top down list aur vah preview button aur download button").
//
//  Three dropdowns, chosen in order -- a language, then one of its voices, then
//  one of that voice's qualities (each quality is its own download, its size
//  shown with it) -- and two buttons: Preview plays the recording rhasspy
//  publishes of the voice (streamed, nothing kept), Download fetches the voice
//  (Cancel while it runs, Delete once it is on the phone). A downloaded voice
//  appears for its language in System voice configuration, beside the other
//  engines' voices, the next time the main screen shows (EngineFinder.
//  piperVoicesChanged).
//
//  The progress line is a polite live region and moves in steps of ten per
//  cent, so a screen reader hears the download go on without being talked over.
//
//  THE SAME SCREEN FOR NINADA'S VOICES (owner, 2026-11-26): its own subclass
//  below, with its own window title in the manifest (a title set in onCreate
//  would make the screen introduce itself twice); its catalog comes with the
//  app (VitsVoices), so there is nothing to load.
// ==========================================================================
open class PiperVoicesActivity : EvActivity() {
    private var player: MediaPlayer? = null
    private val previewing = mutableStateOf<String?>(null)
    // Which in-app engine's voices: Piper's here, Ninada's in the subclass.
    protected open val family: VitsVoices.Family? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val vits = family
        if (vits != null) {
            setContent {
                EasyVoiceTheme {
                    val context = LocalContext.current
                    val catalog by produceState<List<PiperVoices.Voice>?>(null, vits) {
                        value = withContext(Dispatchers.IO) { try { VitsVoices.catalog(vits) } catch (_: Exception) { emptyList() } }
                    }
                    val installed by VitsVoices.installedVoices(vits).collectAsStateWithLifecycle()
                    val downloads by VitsVoices.downloads.collectAsStateWithLifecycle()
                    val failures by VitsVoices.failures.collectAsStateWithLifecycle()
                    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { VitsVoices.installed(context, vits) } }
                    PiperVoicesScreen(
                        catalog = catalog,
                        listFailed = false,
                        installedKeys = installed?.map { it.key }?.toSet() ?: emptySet(),
                        downloads = downloads,
                        failures = failures,
                        previewing = previewing.value,
                        onRetry = {},
                        onPreview = { voice, speaker -> togglePreview(voice, speaker) },
                        onDownload = { voice -> VitsVoices.download(context, voice) },
                        onCancel = { voice -> VitsVoices.cancel(voice.key) },
                        onDelete = { voice -> deleteVoice(voice) },
                        header = stringResource(R.string.ninada_header),
                        intro = stringResource(R.string.ninada_intro),
                        qualityLabel = { VitsVoices.qualityLabel(context, it) },
                        previewUrl = { voice, _ -> voice.previewUrl },
                        nameLabel = { VitsVoices.nameLabel(context, it) }
                    )
                }
            }
            return
        }
        PiperVoices.loadCatalog(this)
        setContent {
            EasyVoiceTheme {
                val catalog by PiperVoices.catalog.collectAsStateWithLifecycle()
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
                    onCancel = { voice -> PiperVoices.cancel(voice.key) },
                    onDelete = { voice -> deleteVoice(voice) }
                )
            }
        }
    }

    // Off the phone, said once (a Toast, which a screen reader reads): the
    // button turning back into Download says nothing on its own.
    private fun deleteVoice(voice: PiperVoices.Voice) {
        InAppVoices.delete(this, voice.key)
        Toast.makeText(this, getString(R.string.voice_deleted, InAppVoices.fullLabel(this, voice)), Toast.LENGTH_SHORT).show()
    }

    private fun togglePreview(voice: PiperVoices.Voice, speaker: Long) {
        val key = previewKey(voice, speaker)
        if (previewing.value == key) { stopPreview(); return }
        stopPreview()
        val url = (if (family != null) voice.previewUrl else PiperVoices.previewUrlFor(voice, speaker)) ?: return
        val mp = MediaPlayer()
        try {
            mp.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            mp.setDataSource(url)
            mp.setOnPreparedListener { if (player === it) it.start() }
            mp.setOnCompletionListener { if (player === it) stopPreview() }
            mp.setOnErrorListener { which, _, _ ->
                if (player === which) {
                    stopPreview()
                    Toast.makeText(this, getString(R.string.piper_preview_failed), Toast.LENGTH_SHORT).show()
                }
                true
            }
            player = mp
            previewing.value = key
            mp.prepareAsync()
        } catch (ex: Exception) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper preview: " + ex.toString())
            try { mp.release() } catch (_: Exception) {}
            if (player === mp) { player = null; previewing.value = null }
            Toast.makeText(this, getString(R.string.piper_preview_failed), Toast.LENGTH_SHORT).show()
        }
    }

    private fun stopPreview() {
        val mp = player ?: return
        player = null
        previewing.value = null
        try { mp.stop() } catch (_: Exception) {}
        try { mp.release() } catch (_: Exception) {}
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
    onDelete: (PiperVoices.Voice) -> Unit,
    header: String? = null,
    intro: String? = null,
    qualityLabel: ((String) -> String)? = null,
    previewUrl: ((PiperVoices.Voice, Long) -> String?)? = null,
    nameLabel: (String) -> String = { it }
) {
    val context = LocalContext.current
    ResponsiveContent {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            SectionHeader(header ?: stringResource(R.string.piper_header))
            SettingDescription(intro ?: stringResource(R.string.piper_intro))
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
                    onPreview, onDownload, onCancel, onDelete,
                    qualityLabel ?: { PiperVoices.qualityLabel(context, it) },
                    previewUrl ?: { voice, speaker -> PiperVoices.previewUrlFor(voice, speaker) },
                    nameLabel)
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
    onDelete: (PiperVoices.Voice) -> Unit,
    qualityLabel: (String) -> String,
    previewUrl: (PiperVoices.Voice, Long) -> String?,
    nameLabel: (String) -> String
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
    LabeledDropdown(stringResource(R.string.piper_language), languages.map { (c, label) ->
        if (catalog.any { it.code == c && it.key in installedKeys }) context.getString(R.string.name_and_detail, label, downloaded) else label
    }, languageIndex.coerceIn(0, languages.size - 1)) {
        placed = true
        languageIndex = it; voiceIndex = 0; qualityIndex = 0; speakerIndex = 0
    }
    LabeledDropdown(stringResource(R.string.piper_voice), names.map { n ->
        if (ofLanguage.any { it.name == n && it.key in installedKeys }) context.getString(R.string.name_and_detail, nameLabel(n), downloaded) else nameLabel(n)
    }, voiceIndex.coerceIn(0, names.size - 1)) {
        placed = true
        voiceIndex = it; qualityIndex = 0; speakerIndex = 0
    }
    LabeledDropdown(stringResource(R.string.piper_quality), qualities.map { q ->
        val label = context.getString(R.string.name_and_detail, qualityLabel(q.quality),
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
            enabled = previewUrl(voice, speaker) != null
        ) { onPreview(voice, speaker) }
        when {
            progress != null -> EvButton(stringResource(R.string.piper_cancel), Modifier.weight(1f)) { onCancel(voice) }
            isInstalled -> EvButton(stringResource(R.string.piper_delete), Modifier.weight(1f), outlined = true) { onDelete(voice) }
            else -> EvButton(stringResource(R.string.piper_download), Modifier.weight(1f)) { onDownload(voice) }
        }
    }
    // What is happening to this voice, said once per change.
    val status = when {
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
}

// The Download Ninada voices screen: the screen above with its own catalog
// (VitsVoices) and its own window title.
class NinadaVoicesActivity : PiperVoicesActivity() {
    override val family: VitsVoices.Family = VitsVoices.Family.NINADA
}
