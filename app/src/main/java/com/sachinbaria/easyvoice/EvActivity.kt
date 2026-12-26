package com.sachinbaria.easyvoice

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge

// EVERY Compose screen extends this, so the window behaves the SAME on every Android the app installs on.
// targetSdk is 37: from Android 15 (API 35) the system draws every app edge to edge whether it is asked to or
// not and ignores android:statusBarColor and android:navigationBarColor, and below API 35 it does not - so
// without this the app had two window shapes and only one of them exercised EasyVoiceTheme's padding.
// enableEdgeToEdge() is androidx's own API for declaring it: one shape, one code path, the same first frame.
//
// THE BARS FOLLOW THE SYSTEM AGAIN (owner, 2026-09-22). This has flipped THREE times, and the answer is decided
// entirely by whether the app follows the system: always dark (before 09-08) -> dark() correct; follows system
// (09-08) -> auto() correct; always BLACK (09-17) -> dark() correct; follows system (09-22) -> auto() correct.
// READ THAT BEFORE FLIPPING IT A FOURTH TIME.
// The bare call is the only form that says "this app follows the system", and every value in it is androidx's:
// auto() decides the icon colour with the same predicate isSystemInDarkTheme() reads, so the bar icons and the
// page behind them cannot disagree - the explicit dark() pinned LIGHT icons, which on a white page in light mode
// would have been white on white. DefaultLightScrim is kept for the same reason: it exists for light content
// behind a translucent bar, and it is used only on API 28 and below.
//
// The padding that keeps content out of those bars is NOT here - one line in EasyVoiceTheme, which every screen
// also goes through. The full history and the scrim account: CODE_NOTES, "one window shape".
//
// ABSTRACT, because it is never a screen of its own (lint Registered, 2026-10-08): an open class extending an
// Activity looks to lint like an activity the manifest forgot.
abstract class EvActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
    }
    // EVERY SCREEN BRINGS THE FOREGROUND SERVICE BACK (owner, 2026-11-06:
    // "background or foreground service abhi bhi sahi karni hai"). With "Show
    // persistent notification" ON, Android 15+ refuses the foreground start when
    // TalkBack is what starts Easy Voice -- after a reboot, an update, a kill --
    // unless battery optimization is off; a screen in front is allowed to start
    // it. Before, only switching the setting started it again. One field read
    // when it is already running. This is also the visible-moment start, so it is
    // one call per resume, not two: see EasyVoiceTtsService.screenInFront.
    override fun onResume() {
        super.onResume()
        EasyVoiceTtsService.screenInFront(this)
    }
    // THE DETECTOR IS TOLD ON THE WAY OUT (2026-11-21). A language ticked or
    // unticked, a voice set to *Disabled, a language picked for the mode: each
    // changes which languages the detector is hinted with, and those hints reach the
    // native core only from ensureList -- the next screen that builds the list. Until
    // then Marathi just ticked beside Hindi was still read as Hindi, and with the Home
    // button pressed it stayed so. An unchanged set of hints costs no call.
    // ONCE, HERE, FOR EVERY SCREEN (2026-12-23): three screens carried this line each,
    // after their own save, and it is the same work for the same leave. One place,
    // after the screen has saved (a screen saves before it calls super), and the
    // function decides for itself whether anything changed.
    override fun onPause() {
        super.onPause()
        try { EasyVoiceTtsService.pushLanguageSets() } catch (_: Throwable) { }
    }
}
