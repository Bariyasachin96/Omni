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
//  itself, one button each, each opening its own screen -- Piper's (a language,
//  a voice, a quality; each voice its own download). A sentence under each says
//  what it is, read on its own swipe after the button. Supertonic's button stood
//  here from 2026-11-25 and went with Supertonic on 2026-11-26 (owner); Ninada's
//  came the same day ("jo acche se chal sakte hain ... fast chalne wale ... vah
//  Sare add kar do"), its own screen. Meta MMS's stood here from 2026-11-26 and
//  went with MMS on 2026-12-02 (owner: "MMS voice ... pura delete hi kar do").
//  The third button, Downloaded voices (owner, 2026-12-02), opens the list of
//  every voice on the phone, each with its own Delete button.
// ==========================================================================
class DownloadVoicesActivity : EvActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            EasyVoiceTheme {
                DownloadVoicesScreen(
                    onPiper = { startActivity(Intent(this, PiperVoicesActivity::class.java)) },
                    onNinada = { startActivity(Intent(this, NinadaVoicesActivity::class.java)) },
                    onDownloaded = { startActivity(Intent(this, DownloadedVoicesActivity::class.java)) }
                )
            }
        }
    }
}

@Composable
fun DownloadVoicesScreen(onPiper: () -> Unit, onNinada: () -> Unit = {}, onDownloaded: () -> Unit = {}) {
    ResponsiveContent {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            SectionHeader(stringResource(R.string.download_voices_title))
            ActionButton(stringResource(R.string.download_piper_button), 0, onPiper)
            SettingDescription(stringResource(R.string.download_piper_description))
            ActionButton(stringResource(R.string.download_ninada_button), 0, onNinada)
            SettingDescription(stringResource(R.string.download_ninada_description))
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
//  front of you, Piper's and Ninada's under their own headings: what it is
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
                val piper by PiperVoices.installedVoices.collectAsStateWithLifecycle()
                val ninada by VitsVoices.installedVoices(VitsVoices.Family.NINADA).collectAsStateWithLifecycle()
                LaunchedEffect(Unit) {
                    withContext(Dispatchers.IO) {
                        PiperVoices.installed(context)
                        VitsVoices.installed(context, VitsVoices.Family.NINADA)
                    }
                }
                val sizes by produceState(emptyMap<String, Long>(), piper, ninada) {
                    value = withContext(Dispatchers.IO) {
                        (piper.orEmpty() + ninada.orEmpty()).associate { it.key to InAppVoices.sizeOnPhone(context, it.key) }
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
                    ninada = rows(ninada),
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
fun DownloadedVoicesScreen(piper: List<DownloadedVoiceRow>?, ninada: List<DownloadedVoiceRow>?, onDelete: (DownloadedVoiceRow) -> Unit) {
    ResponsiveContent {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            SettingDescription(stringResource(R.string.downloaded_voices_intro))
            when {
                piper == null || ninada == null -> SettingDescription(stringResource(R.string.piper_loading))
                piper.isEmpty() && ninada.isEmpty() -> SettingDescription(stringResource(R.string.downloaded_voices_none))
                else -> {
                    if (piper.isNotEmpty()) {
                        SectionHeader(stringResource(R.string.piper_header))
                        for (row in piper) DownloadedVoiceItem(row, onDelete)
                    }
                    if (ninada.isNotEmpty()) {
                        SectionHeader(stringResource(R.string.ninada_header))
                        for (row in ninada) DownloadedVoiceItem(row, onDelete)
                    }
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
