package com.sachinbaria.easyvoice

import android.content.Intent
import android.os.Bundle
import android.text.format.Formatter
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

// ==========================================================================
//  DOWNLOAD VOICES (owner, 2026-11-25: "Ham option ka naam change kar dete Hain
//  download voice ... Piper voice ka section alag aur yah Jo super tonic Hai
//  Uska section alag matlab donon ke alag-alag option aaega").
//
//  More options -> Download voices: the voices Easy Voice downloads and speaks
//  itself, one button each, each opening its own screen -- Piper's (a language,
//  a voice, a quality; each voice its own download) and Supertonic's (31
//  languages and 10 voices in one download). A sentence under each says what it
//  is, read on its own swipe after the button.
// ==========================================================================
class DownloadVoicesActivity : EvActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            EasyVoiceTheme {
                DownloadVoicesScreen(
                    onPiper = { startActivity(Intent(this, PiperVoicesActivity::class.java)) },
                    onSupertonic = { startActivity(Intent(this, SupertonicVoicesActivity::class.java)) }
                )
            }
        }
    }
}

@Composable
fun DownloadVoicesScreen(onPiper: () -> Unit, onSupertonic: () -> Unit) {
    val context = LocalContext.current
    ResponsiveContent {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            SectionHeader(stringResource(R.string.download_voices_title))
            ActionButton(stringResource(R.string.download_piper_button), 0, onPiper)
            SettingDescription(stringResource(R.string.download_piper_description))
            OptionGap()
            ActionButton(stringResource(R.string.download_supertonic_button), 0, onSupertonic)
            SettingDescription(stringResource(R.string.download_supertonic_description,
                Formatter.formatShortFileSize(context, SupertonicVoices.downloadSize)))
        }
    }
}
