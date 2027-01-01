package com.sachinbaria.easyvoice

import android.os.Bundle
import android.text.format.Formatter
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
//  A TAB OF THE MAIN SCREEN since 2026-12-09 (owner: "download voiceis wala
//  uska alag se tab rakhiye vah thoda Sahi rahega"); until then More options ->
//  Download voices opened it as its own screen. The voices Easy Voice downloads
//  and speaks itself, one button each, each opening its own screen -- Piper's
//  (a language, a voice, a quality; each voice its own download). A sentence
//  under each says what it is, read on its own swipe after the button.
//  Supertonic's button stood here from 2026-11-25 to 2026-11-26, Ninada's and
//  Meta MMS's from 2026-11-26 to 2026-12-02 (sherpa-onnx's screen replaced them
//  all for one build that day); each went at the owner's word, and since
//  2026-12-03 the voices are Piper's alone (owner: "onley paper voice hi acche
//  kam kar de"). The second button, Downloaded voices (owner, 2026-12-02), opens
//  the list of every voice on the phone, each with its own Delete button.
//
//  Its first heading is "Voices to download", not the tab's own name: the tab
//  above says "Download voices", and a heading repeating the selected tab's
//  name would be heard twice in a row.
// ==========================================================================
@Composable
fun DownloadVoicesScreen(onPiper: () -> Unit, onDownloaded: () -> Unit = {}) {
    ResponsiveContent {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            SectionHeader(stringResource(R.string.download_voices_title))
            ActionButton(stringResource(R.string.download_piper_button), 0, onPiper)
            SettingDescription(stringResource(R.string.download_piper_description))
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
//  front of you: what it is
//  (language, voice, quality), its size on the phone, the languages that speak
//  with it now, and a Delete button named for that voice (several buttons share
//  the word Delete, so each one's name carries its voice). A deleted voice says
//  so (a message, which a screen reader reads) and leaves the list.
// ==========================================================================
class DownloadedVoicesActivity : EvActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The languages that speak with each voice come from the language list.
        LangStore.ensureLoaded(this)
        setContent {
            EasyVoiceTheme {
                val context = LocalContext.current
                val piper by PiperVoices.installedVoices.collectAsStateWithLifecycle()
                LaunchedEffect(Unit) { withContext(Dispatchers.IO) { PiperVoices.installed(context) } }
                val sizes by produceState(emptyMap<String, Long>(), piper) {
                    value = withContext(Dispatchers.IO) {
                        piper.orEmpty().associate { it.key to InAppVoices.sizeOnPhone(context, it.key) }
                    }
                }
                val locale = LocalLocale.current.platformLocale
                // Words through LocalResources, which follows a change of the
                // phone's language (lint LocalContextGetResourceValueCall).
                val resources = LocalResources.current
                fun rows(voices: List<PiperVoices.Voice>?): List<DownloadedVoiceRow>? = voices?.map { voice ->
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
                DownloadedVoicesScreen(
                    piper = rows(piper),
                    onDelete = { row ->
                        InAppVoices.delete(context, row.key)
                        InAppMessage.show(resources.getString(R.string.voice_deleted, row.title))
                    }
                )
            }
        }
    }
}

// One downloaded voice as the list shows it.
class DownloadedVoiceRow(val key: String, val title: String, val detail: String)

@Composable
fun DownloadedVoicesScreen(piper: List<DownloadedVoiceRow>?, onDelete: (DownloadedVoiceRow) -> Unit) {
    ResponsiveContent {
        // A LAZY LIST, BECAUSE THIS IS THE ONE SCREEN THAT GROWS WITHOUT LIMIT (2026-12-27). Every downloaded voice is a
        // row and the catalogue offers up to 228 of them, so a Column composes all of them before the first frame on a
        // cheap phone. A LazyColumn also carries its own collection info, which is the half a blind user notices: the
        // Column announced no position at all, so "row 12 of 40" was never available. The keys are the voice keys, the
        // same rule the other lists in the app follow -- deleting a voice must not move another row's identity.
        LazyColumn(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
            item { SettingDescription(stringResource(R.string.downloaded_voices_intro)) }
            when {
                piper == null -> item { SettingDescription(stringResource(R.string.piper_loading)) }
                piper.isEmpty() -> item { SettingDescription(stringResource(R.string.downloaded_voices_none)) }
                else -> {
                    item { SectionHeader(stringResource(R.string.piper_header)) }
                    items(piper, key = { row -> row.key }) { row -> DownloadedVoiceItem(row, onDelete) }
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
            label = stringResource(R.string.piper_delete),
            outlined = true,
            name = stringResource(R.string.downloaded_voice_delete, row.title)
        ) { onDelete(row) }
    }
}
