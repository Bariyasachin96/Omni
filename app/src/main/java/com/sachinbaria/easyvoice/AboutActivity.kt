package com.sachinbaria.easyvoice
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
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

// About -- an Easy Voice screen with no AutoTTS counterpart, asked for on
// 2026-09-03: "hamara alag hi proper, hamara standalone hai". It is the one
// place that says whose app this is and what it is built on, and it took over
// the two facts the Advanced tab's "Information" section used to show at the
// bottom, so a screen reader meets them once rather than twice.
//
// ITS OWN SCREEN, OPENED FROM THE THREE-DOT MENU (owner, 2026-12-08: "about
// and help wala Jo aapane tab banaya tha vah fir se Mor option Mein Hi Dal Do
// ... Vahi sahi hai"). From 2026-12-03 to 2026-12-08 it was the main screen's
// fifth tab; it is "About and help" in More options again.
//
// THE DONATION IS PART OF THIS PAGE (owner, 2026-12-09: "donate wali screen
// alag se nahin about wali screen Mein Hi donate wala a Jana chahie"). From
// 2026-12-03 to 2026-12-09 it was its own screen (Donate, in More options);
// its heading, its three paragraphs and its button are here now, after the
// two buttons and before the copyright, which stays the page's last line.
//
// NO LICENCE SECTION (owner, 2026-09-23: "licence wala jo dialog hai vah hata
// do, licence wala jo button hai vah bhi hata do ... licence ke related kuchh
// bhi chijen nahin rakhni hai ... jab rakhni hogi to main bata dunga"). The
// "View Licenses" button, its dialog, res/raw/apache_license_2_0.txt and the
// info icon only that button used are all gone. Put them back only when the
// owner asks.
//
// THE VISION HACKS PAGE (owner, 2026-10-14/15): the developer and maintainer in
// the centre, highlighted; the people thanked, all in ONE line ("ek hi jagah
// per": a stop and a row per name took too much screen); what the app is; and
// two buttons side by side: the Telegram channel, then the user guide (the
// help bot, the group and a first donation button went on the owner's word on
// 2026-10-15; the donation is back since 2026-12-09, as its own section below
// them, see above). Colours are the app's own theme and nothing new ("color aapko
// standard hi rakhna hai"): the highlight is the scheme's `primary`, the
// buttons are EvButton's, and both follow the system's light or dark mode as
// every screen does. The user guide's text is the owner's exactly
// (res/raw/user_guide.txt, byte for byte their file).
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

// THE DEVELOPER'S OWN WORDS STAY IN CODE, NOT IN strings.xml (owner,
// 2026-11-04: "copyright or developer name ... x m l Mein vah chijen Nahin aani
// chahie ... translate nahin karna chahie"). Play Console translates every
// string in strings.xml; these lines are the owner's own -- who made the app,
// whose team it belongs to, the thanks, the channel, the copyright -- and read
// the same in every language. The page's own labels (About, Version, About this
// app, Read user guide) stay in strings.xml and are translated.
private const val ABOUT_PART_OF = "Easy Voice is a part of Vision Hacks."
private const val ABOUT_DEVELOPER = "Developer and maintainer: Sachin Baria"
private const val ABOUT_THANKS = "Huge thanks to"
private const val ABOUT_TELEGRAM = "Join our Telegram channel: @visionhacks"
private const val ABOUT_COPYRIGHT = "Copyright © 2026 Sachin Baria. All rights reserved."

// Version comes from the build itself -- BuildConfig.VERSION_NAME is the
// versionName in app/build.gradle.kts, written by AGP at compile time -- so it
// is this build's real value with no PackageManager call and no API-33 branch
// (it used to read its own PackageInfo, which needs PackageInfoFlags on 33+).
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
            // SUPPORT EASY VOICE (the donation, owner 2026-12-03; on this page
            // since 2026-12-09). Its own heading, so heading navigation reaches
            // it, then what the money does and how the button works, then the
            // button. The button hands the payment to the phone's UPI apps
            // through the platform's own pieces, nothing of ours in between: an
            // ACTION_VIEW intent with the UPI "pay" link (the scheme every UPI
            // app registers for), shown through Intent.createChooser so EVERY
            // such app is listed and none is picked for the user. Nothing is paid
            // from here; the amount is chosen and the payment confirmed in the
            // app the user picks.
            SectionHeader(stringResource(R.string.donate_header))
            SettingDescription(stringResource(R.string.donate_intro))
            SettingDescription(stringResource(R.string.donate_why))
            SettingDescription(stringResource(R.string.donate_how))
            Spacer(Modifier.height(8.dp))
            EvButton(stringResource(R.string.donate_button), Modifier.padding(horizontal = 16.dp)) {
                openUpiApps(context, resources.getString(R.string.donate_chooser), resources.getString(R.string.toast_no_upi_app))
            }
            // EVERY BUTTON OF THE PAGE IS AT ITS FOOT, just above the copyright
            // (owner, 2026-12-10: "user guide aur Telegram ... sabse niche ...
            // donation ke niche ... copyright ke just upar"): Donate, then the
            // Telegram / user guide pair. The facts above read first; the
            // actions follow in one place.
            //
            // The pair is SIDE BY SIDE (owner, 2026-10-15: "upar niche nahin,
            // agal-bagal"): the app's own pair shape (Share logs / Clear logs),
            // each half the row. The Telegram label wraps to more lines than
            // "Read user guide", so the row takes its tallest button's height
            // (IntrinsicSize.Min) and both fill it: one even pair, not two
            // buttons of different heights.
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
        Toast.makeText(context, context.getString(R.string.toast_no_link_app), Toast.LENGTH_SHORT).show()
    }
}

// The manifest's <queries> names the upi scheme, so the package manager can say
// whether any app takes it (Android 11's package visibility): Intent.
// resolveActivity answers null when none does, and a Toast says so instead of an
// empty chooser.
private fun openUpiApps(context: Context, chooserTitle: String, noUpiApp: String) {
    val pay = Intent(Intent.ACTION_VIEW, DONATE_UPI_LINK.toUri())
    val taker = try { pay.resolveActivity(context.packageManager) } catch (_: Throwable) { null }
    if (taker == null) {
        Toast.makeText(context, noUpiApp, Toast.LENGTH_SHORT).show()
        return
    }
    try {
        context.startActivity(Intent.createChooser(pay, chooserTitle))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, noUpiApp, Toast.LENGTH_SHORT).show()
    }
}

// THE USER GUIDE, built into the app (owner, 2026-10-14): the owner's own file,
// res/raw/user_guide.txt, kept byte for byte, so its text is exactly theirs and
// a new guide is a new file with no code change. Every line of it is its own
// Text -- one paragraph, one stop for a screen reader -- and its blank line only
// separates. A short line ending in ':' or '?' ("What is Easy Voice?", "Dual
// Languages Mode:" ...) is a title, so it is a heading: heading navigation then
// jumps from one section to the next. The dialog's text slot does not scroll by
// itself (material3's AlertDialog gives it only a weight), so the Column does.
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
