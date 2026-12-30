// The two app classes PhoneSpeakerRoute reads: the switch and the logger. The
// logger keeps every line, so the simulation can count what the route did.
package com.sachinbaria.easyvoice
class EasyVoiceTtsService {
    companion object { @Volatile @JvmStatic var phoneSpeakerFlag: Boolean = false }
}
object EasyVoiceLogger {
    fun shape(text: CharSequence?): String = ""
    const val TAG = "EasyVoice"
    val lines = ArrayList<String>()
    inline fun debug(tag: String, msg: () -> String) { lines.add("D " + msg()) }
    fun error(tag: String, msg: String) { lines.add("E " + msg) }
    // The diagnostic watchdog asks whether there is a log to write to before it starts a timer at all; the
    // simulation leaves logging off, so the watchdog never runs in a history and no count here moves.
    var logging = false
    fun isLoggingEnabled(): Boolean = logging
    fun info(tag: String, msg: String) { lines.add("I " + msg) }
}

// STAND-IN FOR SpeechRoute's PAIR (2026-12-31). The real one builds the reader's accessibility pair once, in
// SpeechRoute.kt, which this harness does not compile; the route file takes the pair from there rather than building a
// second copy (#84 keeps that copy out of the tree). This stand-in exists so the route file compiles here and so the
// keeper's own attributes are the accessibility pair in the model too. It proves nothing about the real pair - #84 and
// the dex do that - and it says so rather than looking like the real thing.
object SpeechRoute {
    private val accessibility = android.media.AudioAttributes.Builder()
        .setUsage(android.media.AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val media = android.media.AudioAttributes.Builder()
        .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build()
    fun forStrip(stripOn: Boolean): android.media.AudioAttributes = if (stripOn) media else accessibility
}
