package com.sachinbaria.easyvoice

import android.content.Intent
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
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// ==========================================================================
//  DOWNLOAD VOICES (owner, 2026-11-25: "Ham option ka naam change kar dete Hain
//  download voice ... Piper voice ka section alag aur yah Jo super tonic Hai
//  Uska section alag matlab donon ke alag-alag option aaega").
//
//  More options -> Download voices: the voices Easy Voice downloads and speaks
//  itself. Since 2026-12-02 every one is sherpa-onnx's (owner: "Sherpa library
//  add karte hain ... baki sab Hata Do"), one screen for all of them -- a
//  language, a voice, a quality; each voice its own download. The second
//  button, Downloaded voices (owner, 2026-12-02), opens the list of every voice
//  on the phone, each with its own Delete button. A sentence under each button
//  says what it is, read on its own swipe after the button. Before: Piper's,
//  Supertonic's, Ninada's and Meta MMS's screens, each its own button.
// ==========================================================================
class DownloadVoicesActivity : EvActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            EasyVoiceTheme {
                DownloadVoicesScreen(
                    onSherpa = { startActivity(Intent(this, SherpaVoicesActivity::class.java)) },
                    onDownloaded = { startActivity(Intent(this, DownloadedVoicesActivity::class.java)) }
                )
            }
        }
    }
}

@Composable
fun DownloadVoicesScreen(onSherpa: () -> Unit, onDownloaded: () -> Unit = {}) {
    ResponsiveContent {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            SectionHeader(stringResource(R.string.download_voices_title))
            ActionButton(stringResource(R.string.download_sherpa_button), 0, onSherpa)
            SettingDescription(stringResource(R.string.download_sherpa_description))
            ActionButton(stringResource(R.string.downloaded_voices_button), 0, onDownloaded)
            SettingDescription(stringResource(R.string.downloaded_voices_description))
        }
    }
}

// ==========================================================================
//  DOWNLOADED VOICES (owner, 2026-12-02: "downloaded voice ... list Nahin dikh
//  rahi hai vahan per delete voice ka matlab Aata hi Nahin Hai button ... han
//  use time per Aata Hai Jab voice download ho jata hai ... but Jab fir se
//  Dekhte Hain To Nahin Dikhta Hai ... uski Ek vaisi list honi chahie Jo
//  downloaded voice Iske Ek list dikhayen Jahan se Ham voice isko delete Kar
//  Paye").
//
//  The download screens open on a language, a voice and a quality, and Delete
//  is offered for the one shown -- so a voice downloaded earlier was several
//  dropdowns away from its Delete button. Here every voice on the phone is in
//  front of you, under its family's heading (Piper, Kokoro ...): what it is
//  (language, voice, quality), its size on the phone, the languages that speak
//  with it now, and a Delete button named for that voice (several buttons share
//  the word Delete, so each one's name carries its voice). A deleted voice says
//  so (a Toast, which a screen reader reads) and leaves the list.
// ==========================================================================
class DownloadedVoicesActivity : EvActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The languages that speak with each voice come from the language list.
        LangStore.ensureLoaded(this)
        setContent {
            EasyVoiceTheme {
                val context = LocalContext.current
                val voices by SherpaVoices.installedVoices.collectAsStateWithLifecycle()
                LaunchedEffect(Unit) { withContext(Dispatchers.IO) { SherpaVoices.installed(context) } }
                val sizes by produceState(emptyMap<String, Long>(), voices) {
                    value = withContext(Dispatchers.IO) {
                        voices.orEmpty().associate { it.key to InAppVoices.sizeOnPhone(context, it.key) }
                    }
                }
                val locale = LocalLocale.current.platformLocale
                // Words through LocalResources, which follows a change of the
                // phone's language (lint LocalContextGetResourceValueCall).
                val resources = LocalResources.current
                fun rows(voices: List<SherpaVoices.Voice>): List<DownloadedVoiceRow> = voices.map { voice ->
                    val size = sizes[voice.key]?.let { resources.getString(R.string.downloaded_voice_size, Formatter.formatShortFileSize(context, it)) } ?: ""
                    val using = InAppVoices.languagesUsing(context, voice.key)
                    val used = if (using.isEmpty()) "" else resources.getString(R.string.downloaded_voice_used_for, namesAsList(using, locale))
                    val detail = when {
                        size.isEmpty() -> used
                        used.isEmpty() -> size
                        else -> resources.getString(R.string.name_and_detail, size, used)
                    }
                    DownloadedVoiceRow(voice.key, InAppVoices.fullLabel(context, voice), detail)
                }
                // Each family under its own heading, in alphabetical order.
                val collator = java.text.Collator.getInstance()
                DownloadedVoicesScreen(
                    families = voices?.groupBy { it.engineFamily }?.toSortedMap { a, b -> collator.compare(a, b) }
                        ?.map { (family, ofIt) -> family to rows(ofIt) },
                    onDelete = { row ->
                        InAppVoices.delete(context, row.key)
                        Toast.makeText(context, resources.getString(R.string.voice_deleted, row.title), Toast.LENGTH_SHORT).show()
                    }
                )
            }
        }
    }
}

// One downloaded voice as the list shows it.
class DownloadedVoiceRow(val key: String, val title: String, val detail: String)

@Composable
fun DownloadedVoicesScreen(families: List<Pair<String, List<DownloadedVoiceRow>>>?, onDelete: (DownloadedVoiceRow) -> Unit) {
    ResponsiveContent {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            SettingDescription(stringResource(R.string.downloaded_voices_intro))
            when {
                families == null -> SettingDescription(stringResource(R.string.sherpa_loading))
                families.isEmpty() -> SettingDescription(stringResource(R.string.downloaded_voices_none))
                else -> for ((family, rows) in families) {
                    SectionHeader(family)
                    for (row in rows) DownloadedVoiceItem(row, onDelete)
                }
            }
        }
    }
}

// What the voice is, read as one stop, then its Delete button.
@Composable
private fun DownloadedVoiceItem(row: DownloadedVoiceRow, onDelete: (DownloadedVoiceRow) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
            Text(row.title, style = MaterialTheme.typography.bodyLarge)
            if (row.detail.isNotEmpty()) {
                Text(row.detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        EvButton(
            label = stringResource(R.string.sherpa_delete),
            outlined = true,
            name = stringResource(R.string.downloaded_voice_delete, row.title)
        ) { onDelete(row) }
    }
}
