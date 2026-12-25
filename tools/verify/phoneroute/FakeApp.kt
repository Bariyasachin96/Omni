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
}
