package com.sachinbaria.easyvoice
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri

// DONATE (owner, 2026-12-03: "Mor option mein aapko Ek donation wali screen
// banani hai ... donate button ... project ko help karne ke liye ek Achcha
// discription ... upi ID ... jitne bhi application list ho phone mein"). Opened
// from the three-dot menu, its own screen as every other screen here is: a
// screen reader speaks the window's title ("Donate") as it appears, and the
// system back gesture leaves it.
//
// The button hands the payment to the phone's UPI apps through the platform's
// own pieces, nothing of ours in between: an ACTION_VIEW intent with the UPI
// "pay" link (the scheme every UPI app on the phone registers for), shown
// through Intent.createChooser so EVERY such app is listed and none is picked
// for the user. Nothing is paid from here; the amount is chosen and the
// payment confirmed in the app the user picks. The manifest's <queries> names
// the upi scheme, so the package manager can say whether any app takes it
// (Android 11's package visibility); with none, a Toast says so.
class DonateActivity : EvActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { EasyVoiceTheme { DonateScreen() } }
    }
}

// The owner's own UPI link, as they sent it. Not in strings.xml: it is an
// address, not words, and must never be translated.
private const val DONATE_UPI_LINK = "upi://pay?pa=bariyasachin143-1@okaxis&pn=Sachin&cu=INR"

@Composable
fun DonateScreen() {
    val context = LocalContext.current
    val chooserTitle = stringResource(R.string.donate_chooser)
    val noUpiApp = stringResource(R.string.toast_no_upi_app)
    ResponsiveContent {
        Column(
            modifier = Modifier.fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 16.dp)
        ) {
            SectionHeader(stringResource(R.string.donate_header))
            SettingDescription(stringResource(R.string.donate_intro))
            SettingDescription(stringResource(R.string.donate_why))
            SettingDescription(stringResource(R.string.donate_how))
            Spacer(Modifier.height(8.dp))
            EvButton(stringResource(R.string.donate_button), Modifier.padding(horizontal = 16.dp)) {
                openUpiApps(context, chooserTitle, noUpiApp)
            }
        }
    }
}

private fun openUpiApps(context: Context, chooserTitle: String, noUpiApp: String) {
    val pay = Intent(Intent.ACTION_VIEW, DONATE_UPI_LINK.toUri())
    // The platform's own answer, Intent.resolveActivity (seen through the
    // manifest's <queries>): null when no app takes the upi scheme -> say so
    // instead of an empty chooser.
    val taker = try { pay.resolveActivity(context.packageManager) } catch (_: Throwable) { null }
    if (taker == null) {
        Toast.makeText(context, noUpiApp, Toast.LENGTH_SHORT).show()
        return
    }
    try {
        context.startActivity(Intent.createChooser(pay, chooserTitle))
    } catch (_: android.content.ActivityNotFoundException) {
        Toast.makeText(context, noUpiApp, Toast.LENGTH_SHORT).show()
    }
}
