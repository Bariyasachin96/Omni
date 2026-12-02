package com.sachinbaria.easyvoice

// What PiperText.kt calls outside itself, for the desktop: its log.
object EasyVoiceLogger {
    const val TAG = "EasyVoice"
    fun error(tag: String, message: String) { System.err.println("$tag: $message") }
}
