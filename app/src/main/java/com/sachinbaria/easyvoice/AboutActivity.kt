package com.sachinbaria.easyvoice
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri

// About is a screen of its own, and the one place that says whose app this is. CODE_NOTES, ABOUTACTIVITY SLICE QF.
//
// About and help lives in More options, not as a main-screen tab (owner, 2026-12-08). CODE_NOTES, ABOUTACTIVITY SLICE QG.
//
// The donation is part of this page, not its own screen (owner, 2026-12-09). CODE_NOTES, ABOUTACTIVITY SLICE QH.
//
// No licence section: the button, its dialog and the licence text are gone; only the owner brings them back. CODE_NOTES, ABOUTACTIVITY SLICE QI.
//
// What the page holds, its one-line thanks, its two buttons and its colours (owner, 2026-10-14/15). CODE_NOTES, ABOUTACTIVITY SLICE QJ.
class AboutActivity : EvActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { EasyVoiceTheme { AboutScreen() } }
    }
}

// The names as the owner spelled them (2026-10-15), one after another, as the
// page first showed them (owner, same day: back to one name per line).
private val THANKS = listOf("Adil Hussain Shaikh", "Naresh Kushmi", "Rini Singh", "Syed Sharib Ali")

private const val CHANNEL_URL = "https://t.me/visionhacks"

// The owner's own UPI link, as they sent it (2026-12-03). Not in strings.xml:
// it is an address, not words, and must never be translated.
private const val DONATE_UPI_LINK = "upi://pay?pa=bariyasachin143-1@okaxis&pn=Sachin&cu=INR"

// The owner's own lines stay in code, untranslated; the labels stay in strings.xml (owner, 2026-11-04). CODE_NOTES, ABOUTACTIVITY SLICE QK.
private const val ABOUT_PART_OF = "Easy Voice is a part of Vision Hacks."
private const val ABOUT_DEVELOPER = "Developer and maintainer: Sachin Baria"
private const val ABOUT_THANKS = "Huge thanks to"
private const val ABOUT_TELEGRAM = "Join our Telegram channel: @visionhacks"
private const val ABOUT_COPYRIGHT = "Copyright © 2026 Sachin Baria. All rights reserved."

// The version comes from the build, with no PackageManager call and no API-33 branch. CODE_NOTES, ABOUTACTIVITY SLICE QL.
@Composable
fun AboutScreen() {
    val context = LocalContext.current
    // Words for the click handler through LocalResources, which follows a
    // change of the phone's language (lint LocalContextGetResourceValueCall).
    val resources = LocalResources.current
    val versionName = BuildConfig.VERSION_NAME
    // Saveable: a rotation or a theme change keeps the guide open.
    var guideOpen by rememberSaveable { mutableStateOf(false) }
    ResponsiveContent {
        Column(
            modifier = Modifier.fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 16.dp)
        ) {
            // The heading names the SCREEN, as every other screen's first heading
            // does; the app's name sits under it as the page's title.
            SectionHeader(stringResource(R.string.about_header))
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)
            )
            SettingDescription(ABOUT_PART_OF)
            SettingDescription(stringResource(R.string.about_version, versionName))
            // In the centre and highlighted, as asked: larger, bold and in the
            // theme's accent, `primary` (12.32:1 on the dark page, 6.68:1 on the
            // light one). One Text, so a screen reader says it in one stop.
            Text(
                text = ABOUT_DEVELOPER,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp)
            )
            SectionHeader(ABOUT_THANKS)
            for (name in THANKS) SettingDescription(name)
            SectionHeader(stringResource(R.string.about_this_app_header))
            SettingDescription(stringResource(R.string.about_this_app))
            // The donation hands the payment to the phone's UPI apps through a chooser; nothing is paid from here. CODE_NOTES, ABOUTACTIVITY SLICE QM.
            SectionHeader(stringResource(R.string.donate_header))
            SettingDescription(stringResource(R.string.donate_intro))
            SettingDescription(stringResource(R.string.donate_why))
            SettingDescription(stringResource(R.string.donate_how))
            Spacer(Modifier.height(8.dp))
            EvButton(stringResource(R.string.donate_button), Modifier.padding(horizontal = 16.dp)) {
                openUpiApps(context, resources.getString(R.string.donate_chooser), resources.getString(R.string.toast_no_upi_app))
            }
            // Every button is at the page's foot, just above the copyright (owner, 2026-12-10). CODE_NOTES, ABOUTACTIVITY SLICE QN.
            // The pair is side by side and even, at the tallest button's height (owner, 2026-10-15). CODE_NOTES, ABOUTACTIVITY SLICE QO.
            Row(
                modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                EvButton(ABOUT_TELEGRAM, Modifier.weight(1f).fillMaxHeight()) {
                    openLink(context, CHANNEL_URL)
                }
                EvButton(stringResource(R.string.about_read_guide), Modifier.weight(1f).fillMaxHeight()) { guideOpen = true }
            }
            Spacer(Modifier.height(8.dp))
            SettingDescription(ABOUT_COPYRIGHT)
        }
    }
    if (guideOpen) UserGuideDialog(onDismiss = { guideOpen = false })
}

// The links open in Telegram when it is installed (t.me is its own link
// domain), otherwise in the browser.
private fun openLink(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
    } catch (_: ActivityNotFoundException) {
        InAppMessage.show(context.getString(R.string.toast_no_link_app))
    }
}

// The manifest's <queries> names the upi scheme, so the package manager can say whether any app takes it. CODE_NOTES, ABOUTACTIVITY SLICE QP.
private fun openUpiApps(context: Context, chooserTitle: String, noUpiApp: String) {
    val pay = Intent(Intent.ACTION_VIEW, DONATE_UPI_LINK.toUri())
    val taker = try { pay.resolveActivity(context.packageManager) } catch (_: Throwable) { null }
    if (taker == null) {
        InAppMessage.show(noUpiApp)
        return
    }
    try {
        context.startActivity(Intent.createChooser(pay, chooserTitle))
    } catch (_: ActivityNotFoundException) {
        InAppMessage.show(noUpiApp)
    }
}

// The user guide is the owner's own file, byte for byte, one Text per line and a heading per title. CODE_NOTES, ABOUTACTIVITY SLICE QQ.
@Composable
fun UserGuideDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val paragraphs = remember { readUserGuide(context) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.guide_title), modifier = Modifier.semantics { heading() }) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for (paragraph in paragraphs) {
                    if (isGuideHeading(paragraph)) {
                        Text(
                            text = paragraph,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 8.dp, bottom = 4.dp).semantics { heading() }
                        )
                    } else {
                        Text(text = paragraph, modifier = Modifier.padding(bottom = 8.dp))
                    }
                }
            }
        },
        confirmButton = { EvButton(label = stringResource(R.string.close), onClick = onDismiss) }
    )
}

private fun readUserGuide(context: Context): List<String> =
    context.resources.openRawResource(R.raw.user_guide).bufferedReader().use { it.readLines() }
        .filter { it.isNotBlank() }

internal fun isGuideHeading(line: String): Boolean =
    line.length <= 40 && (line.endsWith(':') || line.endsWith('?'))
