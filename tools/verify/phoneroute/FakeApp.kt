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
