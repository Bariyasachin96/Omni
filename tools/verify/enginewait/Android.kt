// The Android surface the lifted code touches, and nothing else. TextToSpeech is
// a client of the engine; `answer` is what the engine behind it says, so a client
// can be made to answer an empty list while its voices are still loading.
package android.speech.tts

class Voice(val name: String?, val locale: java.util.Locale?, val quality: Int = 2,
            val latency: Int = 1, val isNetworkConnectionRequired: Boolean = false)

class TextToSpeech(private val answer: () -> Set<Voice>?) {
    var shutDown = false
    val voices: Set<Voice>? get() = answer()
    fun shutdown() { shutDown = true }
}
