package com.sachinbaria.easyvoice

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge

// EVERY Compose screen extends this, so the window behaves the SAME on every Android the app installs on.
// targetSdk is 37: from Android 15 (API 35) the system draws every app edge to edge whether it is asked to or not,
// and below API 35 it does not - so without this the app had two window shapes and only one of them exercised
// EasyVoiceTheme's padding. enableEdgeToEdge() is androidx's own API for declaring it: one shape, one code path.
//
// THE BARS FOLLOW THE SYSTEM AGAIN (owner, 2026-09-22). This has flipped THREE times - always dark (09-08: dark()),
// follows system (09-08: auto()), always BLACK (09-17: dark()), follows system (09-22: auto()) - so READ THAT
// BEFORE FLIPPING IT A FOURTH TIME. The bare call is the only form that says "this app follows the system": auto()
// decides the icon colour with the same predicate isSystemInDarkTheme() reads, so the icons and the page behind
// them cannot disagree, and DefaultLightScrim is used only on API 28 and below. The padding that keeps content out
// of those bars is NOT here - one line in EasyVoiceTheme. The full history: CODE_NOTES, "one window shape".
// ABSTRACT, because it is never a screen of its own (lint Registered, 2026-10-08).
abstract class EvActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
    }
    // EVERY SCREEN BRINGS THE FOREGROUND SERVICE BACK (owner, 2026-11-06). With "Show persistent notification" ON,
    // Android 15+ refuses the foreground start when TalkBack is what starts Easy Voice - after a reboot, an update,
    // a kill - unless battery optimization is off; a screen in front is allowed to start it. Before, only switching
    // the setting started it again. One field read when it is already running, and one call per resume, not two:
    // this is also the visible-moment start (EasyVoiceTtsService.screenInFront).
    override fun onResume() {
        super.onResume()
        EasyVoiceTtsService.screenInFront(this)
    }
    // THE DETECTOR IS TOLD ON THE WAY OUT (2026-11-21): a language ticked or unticked, a voice set to *Disabled, a
    // language picked for the mode - each changes which languages the detector is hinted with, and those hints reach
    // the native core only from ensureList. Until then Marathi just ticked beside Hindi was still read as Hindi, and
    // with the Home button pressed it stayed so. ONCE, HERE, FOR EVERY SCREEN (2026-12-23): three screens carried
    // this line each, after their own save, and it is the same work for the same leave.
    override fun onPause() {
        super.onPause()
        try { EasyVoiceTtsService.pushLanguageSets() } catch (_: Throwable) { }
    }
}
