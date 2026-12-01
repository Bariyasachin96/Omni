package com.sachinbaria.easyvoice

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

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
//  and Meta MMS's came the same day ("jo acche se chal sakte hain ... fast
//  chalne wale ... vah Sare add kar do"), each its own screen.
// ==========================================================================
class DownloadVoicesActivity : EvActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            EasyVoiceTheme {
                DownloadVoicesScreen(
                    onPiper = { startActivity(Intent(this, PiperVoicesActivity::class.java)) },
                    onNinada = { startActivity(Intent(this, NinadaVoicesActivity::class.java)) },
                    onMms = { startActivity(Intent(this, MmsVoicesActivity::class.java)) }
                )
            }
        }
    }
}

@Composable
fun DownloadVoicesScreen(onPiper: () -> Unit, onNinada: () -> Unit = {}, onMms: () -> Unit = {}) {
    ResponsiveContent {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            SectionHeader(stringResource(R.string.download_voices_title))
            ActionButton(stringResource(R.string.download_piper_button), 0, onPiper)
            SettingDescription(stringResource(R.string.download_piper_description))
            ActionButton(stringResource(R.string.download_ninada_button), 0, onNinada)
            SettingDescription(stringResource(R.string.download_ninada_description))
            ActionButton(stringResource(R.string.download_mms_button), 0, onMms)
            SettingDescription(stringResource(R.string.download_mms_description))
        }
    }
}
