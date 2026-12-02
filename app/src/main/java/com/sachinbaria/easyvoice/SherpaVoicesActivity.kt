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
//  DOWNLOAD SHERPA-ONNX VOICES (owner, 2026-12-02: "Sherpa library add karte
//  hain ... ismein Sabhi voices aur Sabhi languages a Jata Hai ... Sabhi voice
//  speed download kar sakte hain language is bhi download kar sakte hain"; the
//  screen's shape is the owner's of 2026-11-25: "language iska drop down voice
//  iska drop downlis aur quality ke top down list aur vah preview button aur
//  download button").
//
//  Dropdowns chosen in order -- a language, then one of its voices (named with
//  its family: "rohan, Piper", "Kokoro 1.0"), then one of that voice's qualities
//  (each its own download, its size shown with it), and for a voice of several
//  speakers the speaker -- and two buttons: Preview plays the recording the
//  voice's source publishes (streamed, nothing kept; a voice with none has
//  Preview turned off), Download fetches the voice (Cancel while it runs, Delete
//  once it is on the phone). A voice that speaks several languages is offered
//  under each of them. A downloaded voice appears for its language in System
//  voice configuration, beside the other engines' voices (EngineFinder.
//  inAppVoicesChanged).
//
//  The progress line is a polite live region and moves in steps of ten per
//  cent, so a screen reader hears the download go on without being talked over.
// ==========================================================================
class SherpaVoicesActivity : EvActivity() {
    private var player: MediaPlayer? = null
    private val previewing = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SherpaVoices.loadCatalog(this)
        setContent {
            EasyVoiceTheme {
                val catalog by SherpaVoices.catalog.collectAsStateWithLifecycle()
                val failed by SherpaVoices.catalogFailed.collectAsStateWithLifecycle()
                val installed by SherpaVoices.installedVoices.collectAsStateWithLifecycle()
                val downloads by SherpaVoices.downloads.collectAsStateWithLifecycle()
                val failures by SherpaVoices.failures.collectAsStateWithLifecycle()
                val context = LocalContext.current
                LaunchedEffect(Unit) { withContext(Dispatchers.IO) { SherpaVoices.installed(context) } }
                SherpaVoicesScreen(
                    catalog = catalog,
                    listFailed = failed,
                    installedKeys = installed?.map { it.key }?.toSet() ?: emptySet(),
                    downloads = downloads,
                    failures = failures,
                    previewing = previewing.value,
                    onRetry = { SherpaVoices.loadCatalog(context) },
                    onPreview = { voice, speaker -> togglePreview(voice, speaker) },
                    onDownload = { voice -> SherpaVoices.download(context, voice) },
                    onCancel = { voice -> SherpaVoices.cancel(voice.key) },
                    onDelete = { voice -> deleteVoice(voice) }
                )
            }
        }
    }

    // Off the phone, said once (a Toast, which a screen reader reads): the
    // button turning back into Download says nothing on its own.
    private fun deleteVoice(voice: SherpaVoices.Voice) {
        InAppVoices.delete(this, voice.key)
        Toast.makeText(this, getString(R.string.voice_deleted, InAppVoices.fullLabel(this, voice)), Toast.LENGTH_SHORT).show()
    }

    private fun togglePreview(voice: SherpaVoices.Voice, speaker: Long) {
        val key = previewKey(voice, speaker)
        if (previewing.value == key) { stopPreview(); return }
        stopPreview()
        val url = SherpaVoices.previewUrlFor(voice, speaker) ?: return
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
                    Toast.makeText(this, getString(R.string.sherpa_preview_failed), Toast.LENGTH_SHORT).show()
                }
                true
            }
            player = mp
            previewing.value = key
            mp.prepareAsync()
        } catch (ex: Exception) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Voice preview: " + ex.toString())
            try { mp.release() } catch (_: Exception) {}
            if (player === mp) { player = null; previewing.value = null }
            Toast.makeText(this, getString(R.string.sherpa_preview_failed), Toast.LENGTH_SHORT).show()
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

// The order the qualities are offered in, smallest first; a model with no
// quality of its own ("Standard") and the rest after.
private val QUALITY_ORDER = listOf("x_low", "low", "medium", "high", "")
private fun qualityRank(quality: String): Int = QUALITY_ORDER.indexOf(quality.substringBefore(' ')).let { if (it < 0) 99 else it }

// What is being previewed: a voice, and the speaker of one with several.
private fun previewKey(voice: SherpaVoices.Voice, speaker: Long): String = if (voice.speakers.isEmpty()) voice.key else voice.key + "#" + speaker

@Composable
fun SherpaVoicesScreen(
    catalog: List<SherpaVoices.Voice>?,
    listFailed: Boolean,
    installedKeys: Set<String>,
    downloads: Map<String, SherpaVoices.Progress>,
    failures: Map<String, Int>,
    previewing: String?,
    onRetry: () -> Unit,
    onPreview: (SherpaVoices.Voice, Long) -> Unit,
    onDownload: (SherpaVoices.Voice) -> Unit,
    onCancel: (SherpaVoices.Voice) -> Unit,
    onDelete: (SherpaVoices.Voice) -> Unit
) {
    val context = LocalContext.current
    ResponsiveContent {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            SectionHeader(stringResource(R.string.sherpa_header))
            SettingDescription(stringResource(R.string.sherpa_intro))
            // The network list failed and none was saved: the voices that come with
            // the app are still offered, and the rest can be asked for again.
            if (listFailed) {
                SettingDescription(stringResource(R.string.sherpa_list_failed))
                ActionButton(stringResource(R.string.sherpa_try_again), 0, onRetry)
            }
            if (catalog == null) {
                Text(
                    text = stringResource(R.string.sherpa_loading),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                )
            } else {
                SherpaChooser(context, catalog, installedKeys, downloads, failures, previewing,
                    onPreview, onDownload, onCancel, onDelete)
            }
        }
    }
}

@Composable
private fun SherpaChooser(
    context: Context,
    catalog: List<SherpaVoices.Voice>,
    installedKeys: Set<String>,
    downloads: Map<String, SherpaVoices.Progress>,
    failures: Map<String, Int>,
    previewing: String?,
    onPreview: (SherpaVoices.Voice, Long) -> Unit,
    onDownload: (SherpaVoices.Voice) -> Unit,
    onCancel: (SherpaVoices.Voice) -> Unit,
    onDelete: (SherpaVoices.Voice) -> Unit
) {
    // The languages, by their names in the phone's language ("Hindi, India"),
    // sorted as the Languages screen sorts; a voice of several languages is
    // under each.
    val byLanguage = remember(catalog) {
        val map = LinkedHashMap<String, ArrayList<SherpaVoices.Voice>>()
        for (voice in catalog) for (locale in voice.locales) map.getOrPut(locale.toString()) { ArrayList() }.add(voice)
        map
    }
    val languages = remember(byLanguage) {
        val labels = byLanguage.mapValues { (tag, voices) ->
            val voice = voices.first()
            InAppVoices.languageLabel(context, voice, voice.locales.first { it.toString() == tag })
        }
        val collator = java.text.Collator.getInstance()
        byLanguage.keys.sortedWith { a, b -> collator.compare(labels[a] ?: a, labels[b] ?: b) }.map { it to (labels[it] ?: it) }
    }
    if (languages.isEmpty()) return
    var languageIndex by rememberSaveable { mutableIntStateOf(0) }
    var voiceIndex by rememberSaveable { mutableIntStateOf(0) }
    var qualityIndex by rememberSaveable { mutableIntStateOf(0) }
    var speakerIndex by rememberSaveable { mutableIntStateOf(0) }
    // A language's voices by name with family, sorted by family and then name.
    fun namesOf(voices: List<SherpaVoices.Voice>): List<String> {
        val collator = java.text.Collator.getInstance()
        return voices.sortedWith { a, b ->
            collator.compare(a.engineFamily, b.engineFamily).let { if (it != 0) it else collator.compare(a.name, b.name) }
        }.map { SherpaVoices.nameWithFamily(context, it) }.distinct()
    }
    fun qualitiesOf(voices: List<SherpaVoices.Voice>, name: String) =
        voices.filter { SherpaVoices.nameWithFamily(context, it) == name }.sortedWith(compareBy({ qualityRank(it.quality) }, { it.quality }))
    // THE SCREEN OPENS ON A DOWNLOADED VOICE (owner, 2026-12-02: "han use time
    // per Aata Hai Jab voice download ho jata hai ... but Jab fir se Dekhte Hain
    // To Nahin Dikhta Hai"): once the voices on the phone are known, the
    // dropdowns move to the first of them; never after a dropdown was changed by
    // hand.
    var placed by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(installedKeys, languages) {
        if (placed || installedKeys.isEmpty()) return@LaunchedEffect
        placed = true
        val at = languages.indexOfFirst { (tag, _) -> byLanguage[tag].orEmpty().any { it.key in installedKeys } }
        if (at < 0) return@LaunchedEffect
        val ofIt = byLanguage[languages[at].first].orEmpty()
        val itsNames = namesOf(ofIt)
        val nameAt = itsNames.indexOfFirst { n -> ofIt.any { SherpaVoices.nameWithFamily(context, it) == n && it.key in installedKeys } }.coerceAtLeast(0)
        languageIndex = at
        voiceIndex = nameAt
        qualityIndex = qualitiesOf(ofIt, itsNames[nameAt]).indexOfFirst { it.key in installedKeys }.coerceAtLeast(0)
        speakerIndex = 0
    }
    val tag = languages[languageIndex.coerceIn(0, languages.size - 1)].first
    val ofLanguage = byLanguage[tag].orEmpty()
    val names = remember(ofLanguage) { namesOf(ofLanguage) }
    val name = names[voiceIndex.coerceIn(0, names.size - 1)]
    val qualities = qualitiesOf(ofLanguage, name)
    val voice = qualities[qualityIndex.coerceIn(0, qualities.size - 1)]
    val locale = voice.locales.firstOrNull { it.toString() == tag } ?: voice.locale
    val downloaded = stringResource(R.string.sherpa_downloaded_short)

    // A language with a voice on the phone says so, as its voices and qualities do.
    LabeledDropdown(stringResource(R.string.sherpa_language), languages.map { (t, label) ->
        if (byLanguage[t].orEmpty().any { it.key in installedKeys }) context.getString(R.string.name_and_detail, label, downloaded) else label
    }, languageIndex.coerceIn(0, languages.size - 1)) {
        placed = true
        languageIndex = it; voiceIndex = 0; qualityIndex = 0; speakerIndex = 0
    }
    LabeledDropdown(stringResource(R.string.sherpa_voice), names.map { n ->
        if (ofLanguage.any { SherpaVoices.nameWithFamily(context, it) == n && it.key in installedKeys }) context.getString(R.string.name_and_detail, n, downloaded) else n
    }, voiceIndex.coerceIn(0, names.size - 1)) {
        placed = true
        voiceIndex = it; qualityIndex = 0; speakerIndex = 0
    }
    LabeledDropdown(stringResource(R.string.sherpa_quality), qualities.map { q ->
        val label = context.getString(R.string.name_and_detail, SherpaVoices.qualityLabel(context, q.quality),
            Formatter.formatShortFileSize(context, q.downloadSize))
        if (q.key in installedKeys) context.getString(R.string.name_and_detail, label, downloaded) else label
    }, qualityIndex.coerceIn(0, qualities.size - 1)) {
        placed = true
        qualityIndex = it; speakerIndex = 0
    }
    // A voice of several speakers: which one Preview plays (the download holds
    // them all; each is its own choice in System voice configuration). A voice of
    // several languages: the speakers of this language.
    val speakers = voice.speakers.filter { !voice.entry.has("speaker_language") || voice.speakerLocale(it.first) == locale }
    val speaker = if (speakers.isEmpty()) -1L else speakers[speakerIndex.coerceIn(0, speakers.size - 1)].second
    if (speakers.size > 1) {
        LabeledDropdown(stringResource(R.string.sherpa_speaker), speakers.mapIndexed { i, (speakerName, id) ->
            if (speakerName.isEmpty()) SherpaVoices.speakerLabel(context, speakerName, id)
            else context.getString(R.string.name_and_detail, (i + 1).toString(), speakerName)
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
            label = stringResource(if (previewing == previewKey(voice, speaker)) R.string.sherpa_stop_preview else R.string.sherpa_preview),
            modifier = Modifier.weight(1f),
            outlined = true,
            enabled = SherpaVoices.previewUrlFor(voice, speaker) != null
        ) { onPreview(voice, speaker) }
        when {
            progress != null -> EvButton(stringResource(R.string.sherpa_cancel), Modifier.weight(1f)) { onCancel(voice) }
            isInstalled -> EvButton(stringResource(R.string.sherpa_delete), Modifier.weight(1f), outlined = true) { onDelete(voice) }
            else -> EvButton(stringResource(R.string.sherpa_download), Modifier.weight(1f)) { onDownload(voice) }
        }
    }
    // What is happening to this voice, said once per change.
    val status = when {
        progress != null -> {
            val percent = if (progress.total > 0) (progress.done * 100 / progress.total).toInt() else 0
            // The phone's own way of writing a percentage ("40%", "٤٠٪").
            stringResource(R.string.sherpa_downloading, java.text.NumberFormat.getPercentInstance().format((percent / 10) * 10 / 100.0))
        }
        isInstalled -> stringResource(R.string.sherpa_downloaded)
        failures[voice.key] != null -> stringResource(failures[voice.key] ?: R.string.sherpa_failed_network)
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
