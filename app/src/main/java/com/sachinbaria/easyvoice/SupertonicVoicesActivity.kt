package com.sachinbaria.easyvoice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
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
//  DOWNLOAD SUPERTONIC VOICES (owner, 2026-11-25: "super tonic ke liye Sare
//  languages aur Sara drop down list Hoga ... super tonic ka full version
//  chahiye bilkul theek hai jismein Sare bhashaon ke sare voices aur sab
//  Kuchh").
//
//  Two dropdowns -- the 31 languages (their names in the phone's language) and
//  the 10 voices -- and two buttons: Preview speaks Supertone's own sentence for
//  the language with that voice, and Download fetches the whole model, every
//  language and every voice at once (Cancel while it runs, Delete once it is on
//  the phone). Supertone publishes no recording of its preset voices, so Preview
//  is made here, on the phone, and works once the model is downloaded; until
//  then the line below the buttons says so. After the download every language
//  has its ten voices in System voice configuration (EngineFinder.
//  inAppVoicesChanged).
//
//  The status line is a polite live region and the download moves in steps of
//  ten per cent, as on the Piper screen.
// ==========================================================================
class SupertonicVoicesActivity : EvActivity() {
    private var track: AudioTrack? = null
    // What Preview is doing: 0 idle, 1 making the sound, 2 playing it.
    private val previewState = mutableIntStateOf(0)
    private var previewToken = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            EasyVoiceTheme {
                val installed by SupertonicVoices.installedState.collectAsStateWithLifecycle()
                val progress by SupertonicVoices.progress.collectAsStateWithLifecycle()
                val failure by SupertonicVoices.failure.collectAsStateWithLifecycle()
                val context = LocalContext.current
                LaunchedEffect(Unit) { withContext(Dispatchers.IO) { SupertonicVoices.isInstalled(context) } }
                SupertonicVoicesScreen(
                    installed = installed == true,
                    progress = progress,
                    failure = failure,
                    previewState = previewState.intValue,
                    onPreview = { lang, style -> togglePreview(lang, style) },
                    onDownload = { SupertonicVoices.download(context) },
                    onCancel = { SupertonicVoices.cancel() },
                    onDelete = { stopPreview(); SupertonicVoices.delete(context) }
                )
            }
        }
    }

    private fun togglePreview(lang: String, style: String) {
        if (previewState.intValue != 0) { stopPreview(); return }
        val token = ++previewToken
        previewState.intValue = 1
        val text = SupertonicVoices.sample(this, SupertonicVoices.localeFor(lang))
        SupertonicEngine.render(this, lang, style, text) { pcm, rate ->
            if (token != previewToken) return@render
            if (pcm == null || pcm.isEmpty()) {
                previewState.intValue = 0
                Toast.makeText(this, getString(R.string.piper_preview_failed), Toast.LENGTH_SHORT).show()
                return@render
            }
            play(pcm, rate, token)
        }
    }

    // The whole preview at once (a static track), USAGE_MEDIA like Piper's
    // preview: its end is the marker at its last frame.
    private fun play(pcm: ShortArray, rate: Int, token: Int) {
        try {
            val t = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(pcm.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            t.write(pcm, 0, pcm.size)
            t.notificationMarkerPosition = pcm.size
            t.setPlaybackPositionUpdateListener(object : AudioTrack.OnPlaybackPositionUpdateListener {
                override fun onMarkerReached(which: AudioTrack?) { if (token == previewToken) stopPreview() }
                override fun onPeriodicNotification(which: AudioTrack?) {}
            })
            track = t
            previewState.intValue = 2
            t.play()
        } catch (ex: Exception) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Supertonic preview: " + ex.toString())
            stopPreview()
            Toast.makeText(this, getString(R.string.piper_preview_failed), Toast.LENGTH_SHORT).show()
        }
    }

    private fun stopPreview() {
        previewToken++
        previewState.intValue = 0
        val t = track ?: return
        track = null
        try { t.stop() } catch (_: Exception) {}
        try { t.release() } catch (_: Exception) {}
    }

    override fun onStop() {
        super.onStop()
        stopPreview()
    }
}

@Composable
fun SupertonicVoicesScreen(
    installed: Boolean,
    progress: SupertonicVoices.Progress?,
    failure: Int?,
    previewState: Int,
    onPreview: (String, String) -> Unit,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit
) {
    val context = LocalContext.current
    val size = Formatter.formatShortFileSize(context, SupertonicVoices.downloadSize)
    // The languages by their names in the phone's language, sorted as the
    // Languages screen sorts.
    val languages = remember {
        val labels = SupertonicVoices.LANGUAGES.associateWith { code ->
            LangStore.languageName(SupertonicVoices.localeFor(code)).ifEmpty { code }
        }
        val collator = java.text.Collator.getInstance()
        SupertonicVoices.LANGUAGES.sortedWith { a, b -> collator.compare(labels[a] ?: a, labels[b] ?: b) }.map { it to (labels[it] ?: it) }
    }
    val voices = remember { SupertonicVoices.STYLES.map { it to SupertonicVoices.styleLabel(context, it) } }
    var languageIndex by rememberSaveable { mutableIntStateOf(0) }
    var voiceIndex by rememberSaveable { mutableIntStateOf(0) }
    val lang = languages[languageIndex.coerceIn(0, languages.size - 1)].first
    val style = voices[voiceIndex.coerceIn(0, voices.size - 1)].first
    ResponsiveContent {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            SectionHeader(stringResource(R.string.supertonic_header))
            SettingDescription(stringResource(R.string.supertonic_intro, size))
            LabeledDropdown(stringResource(R.string.piper_language), languages.map { it.second }, languageIndex.coerceIn(0, languages.size - 1)) {
                languageIndex = it
            }
            LabeledDropdown(stringResource(R.string.piper_voice), voices.map { it.second }, voiceIndex.coerceIn(0, voices.size - 1)) {
                voiceIndex = it
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (installed) {
                    EvButton(
                        label = stringResource(if (previewState != 0) R.string.piper_stop_preview else R.string.piper_preview),
                        modifier = Modifier.weight(1f),
                        outlined = true
                    ) { onPreview(lang, style) }
                }
                when {
                    progress != null -> EvButton(stringResource(R.string.piper_cancel), Modifier.weight(1f)) { onCancel() }
                    installed -> EvButton(stringResource(R.string.piper_delete), Modifier.weight(1f), outlined = true) { onDelete() }
                    else -> EvButton(stringResource(R.string.piper_download), Modifier.weight(1f)) { onDownload() }
                }
            }
            // What is happening, said once per change.
            val status = when {
                progress != null -> {
                    val percent = if (progress.total > 0) (progress.done * 100 / progress.total).toInt() else 0
                    stringResource(R.string.piper_downloading, java.text.NumberFormat.getPercentInstance().format((percent / 10) * 10 / 100.0))
                }
                failure != null -> if (failure == R.string.supertonic_failed_space) stringResource(failure, size) else stringResource(failure)
                previewState == 1 -> stringResource(R.string.supertonic_preparing)
                installed -> stringResource(R.string.supertonic_downloaded)
                else -> stringResource(R.string.supertonic_not_downloaded)
            }
            Text(
                text = status,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
    }
}
