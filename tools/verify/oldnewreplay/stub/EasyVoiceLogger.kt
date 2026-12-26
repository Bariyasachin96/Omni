package com.sachinbaria.easyvoice
// The harness's stand-in for the app's logger: PortDirect names TAG, debug, info and error,
// and nothing else it does matters to an answer.
object EasyVoiceLogger {
    const val TAG = "PortDirect"
    var loggingOn = false
    inline fun debug(tag: String, msg: () -> String) { }
    fun info(tag: String, msg: String) { }
    fun error(tag: String, msg: String) { }
}
