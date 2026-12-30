// ---- the platform under the REAL AudioFocus.kt, as far as that file needs it ----
//
// Only what AudioFocus.kt touches, and each piece modelled on what Android really
// does where the file depends on it:
//  - AudioManager keeps a focus STACK (AudioService.requestAudioFocus): a new
//    holder is put on top, and the holder below is told what it lost --
//    LOSS_TRANSIENT_CAN_DUCK for a request that may duck, LOSS_TRANSIENT for a
//    transient one, LOSS for a permanent one. An abandon pops the holder and the
//    new top is told GAIN.
//  - an API 26+ request carries its listener AND the Handler it must be called
//    on; the legacy one (Android 7) has no Handler, so its callback arrives on a
//    binder thread -- delivered here straight from the caller's stack, which is
//    what makes the file's move to the main looper observable.
//  - Handler.post QUEUES; the driver drains it, standing in for the main looper.
//  - a listener that has abandoned its request is never called again (Android
//    removes it), and the harness counts it if it ever is.
//
// Every name is in the default package: run.sh strips the real file's package and
// import lines, so `AudioManager`, `AudioAttributes`, `Build`, `Handler` and
// `getSystemService` resolve to these.
class Context {
    val applicationContext: Context get() = this
}

object SystemServices {
    var audio: AudioManager? = null
}

inline fun <reified T : Any> Context.getSystemService(): T? = SystemServices.audio as T?

annotation class RequiresApi(val api: Int)

object Build {
    object VERSION { @JvmField var SDK_INT = 33 }
    object VERSION_CODES { const val O = 26 }
}

object Looper {
    fun getMainLooper(): Looper = Looper
}

class Handler(private val looper: Looper) {
    companion object {
        private val queue = ArrayDeque<Runnable>()
        // The main looper running: every posted callback, in order.
        fun drain(): Int {
            var n = 0
            while (queue.isNotEmpty()) { queue.removeFirst().run(); n++ }
            return n
        }
        fun pending(): Int = queue.size
        fun reset() = queue.clear()
    }
    fun post(r: Runnable) { queue.addLast(r) }
}

class AudioAttributes private constructor(val usage: Int, val contentType: Int) {
    class Builder {
        private var usage = 0
        private var contentType = 0
        fun setUsage(u: Int): Builder { usage = u; return this }
        fun setContentType(c: Int): Builder { contentType = c; return this }
        fun build() = AudioAttributes(usage, contentType)
    }
    companion object {
        const val USAGE_ASSISTANCE_ACCESSIBILITY = 11
        // THE OTHER ROUTE'S CONSTANT (2026-12-30): SpeechRoute names both pairs, and this harness now lifts the owner whole
        // instead of a copy of it, so the media usage has to exist here too - with the platform's own value (1), because a
        // pair that reads the same number as the accessibility pair would make the two routes indistinguishable in this
        // harness's own attribute assertions.
        const val USAGE_MEDIA = 1
        const val CONTENT_TYPE_SPEECH = 1
    }
    override fun toString(): String = "usage=" + usage + " contentType=" + contentType
}

class AudioFocusRequest private constructor(
    val gain: Int,
    val attributes: AudioAttributes?,
    val listener: AudioManager.OnAudioFocusChangeListener?,
    val handler: Handler?,
    val willPauseWhenDucked: Boolean
) {
    class Builder(private val gain: Int) {
        private var attributes: AudioAttributes? = null
        private var listener: AudioManager.OnAudioFocusChangeListener? = null
        private var handler: Handler? = null
        private var willPause = false
        fun setAudioAttributes(a: AudioAttributes): Builder { attributes = a; return this }
        fun setOnAudioFocusChangeListener(l: AudioManager.OnAudioFocusChangeListener, h: Handler): Builder {
            listener = l; handler = h; return this
        }
        fun setWillPauseWhenDucked(p: Boolean): Builder { willPause = p; return this }
        fun build() = AudioFocusRequest(gain, attributes, listener, handler, willPause)
    }
}

// The focus stack, and the counters the driver judges.
class AudioManager {
    fun interface OnAudioFocusChangeListener { fun onAudioFocusChange(focusChange: Int) }

    companion object {
        const val AUDIOFOCUS_GAIN = 1
        const val AUDIOFOCUS_GAIN_TRANSIENT = 2
        const val AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK = 3
        const val AUDIOFOCUS_LOSS = -1
        const val AUDIOFOCUS_LOSS_TRANSIENT = -2
        const val AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK = -3
        const val AUDIOFOCUS_REQUEST_GRANTED = 1
        const val AUDIOFOCUS_REQUEST_FAILED = 0
        const val STREAM_MUSIC = 3
    }

    private class Holder(val listener: OnAudioFocusChangeListener, val handler: Handler?, val tag: String, val owner: Any?)

    private val stack = ArrayList<Holder>()

    // What the driver reads afterwards.
    var requests = 0
    var abandons = 0
    var lastGain = 0
    var lastAttributes: AudioAttributes? = null
    var lastWillPause: Boolean? = null
    var legacyStream = 0
    var grant = true
    // A callback that reached a listener which had already abandoned: Android
    // never does that, so the harness fails on it.
    var stale = 0

    private fun tell(h: Holder, change: Int) {
        if (h.handler != null) h.handler.post { h.listener.onAudioFocusChange(change) }
        else h.listener.onAudioFocusChange(change) // the legacy binder thread
    }

    fun requestAudioFocus(request: AudioFocusRequest): Int {
        requests++
        lastGain = request.gain
        lastAttributes = request.attributes
        lastWillPause = request.willPauseWhenDucked
        val l = request.listener ?: return AUDIOFOCUS_REQUEST_FAILED
        if (!grant) return AUDIOFOCUS_REQUEST_FAILED
        stack.lastOrNull()?.let { below ->
            tell(below, if (request.gain == AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK) AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK
            else if (request.gain == AUDIOFOCUS_GAIN_TRANSIENT) AUDIOFOCUS_LOSS_TRANSIENT else AUDIOFOCUS_LOSS)
        }
        stack.add(Holder(l, request.handler, "ours", null))
        return AUDIOFOCUS_REQUEST_GRANTED
    }

    @Suppress("DEPRECATION")
    fun requestAudioFocus(l: OnAudioFocusChangeListener, stream: Int, gain: Int): Int {
        requests++
        legacyStream = stream
        lastGain = gain
        if (!grant) return AUDIOFOCUS_REQUEST_FAILED
        stack.lastOrNull()?.let { below ->
            tell(below, if (gain == AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK) AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK
            else if (gain == AUDIOFOCUS_GAIN_TRANSIENT) AUDIOFOCUS_LOSS_TRANSIENT else AUDIOFOCUS_LOSS)
        }
        stack.add(Holder(l, null, "ours", null))
        return AUDIOFOCUS_REQUEST_GRANTED
    }

    fun abandonAudioFocusRequest(request: AudioFocusRequest): Int {
        abandons++
        return pop()
    }

    @Suppress("DEPRECATION")
    fun abandonAudioFocus(l: OnAudioFocusChangeListener): Int {
        abandons++
        return pop()
    }

    // The abandon removes OURS, wherever it is in the stack (AudioService removes
    // the client's own request), and the holder left on top is told GAIN.
    private fun pop(): Int {
        val at = stack.indexOfLast { it.tag == "ours" }
        if (at < 0) return AUDIOFOCUS_REQUEST_FAILED
        val wasTop = at == stack.size - 1
        stack.removeAt(at)
        if (wasTop) stack.lastOrNull()?.let { if (it.tag == "ours") tell(it, AUDIOFOCUS_GAIN) }
        return AUDIOFOCUS_REQUEST_GRANTED
    }

    // ----- what other apps do (the driver's script) ---------------------------

    // Another app asks for the audio: our request is told what it lost --
    // MAY_DUCK -> CAN_DUCK, GAIN_TRANSIENT -> LOSS_TRANSIENT, GAIN -> LOSS -- and
    // a PERMANENT gain removes ours from the stack, as AudioService does.
    fun otherApp(gain: Int) {
        val top = stack.lastOrNull()
        if (top != null && top.tag == "ours") {
            tell(top, if (gain == AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK) AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK
            else if (gain == AUDIOFOCUS_GAIN_TRANSIENT) AUDIOFOCUS_LOSS_TRANSIENT else AUDIOFOCUS_LOSS)
        }
        if (gain == AUDIOFOCUS_GAIN) stack.removeAll { it.tag == "ours" }
        if (stack.lastOrNull()?.tag != "other") stack.add(Holder({ }, null, "other", null))
    }

    // The other app gives it back: ours, if it is on top again, is told GAIN.
    fun otherAppLeaves() {
        if (stack.lastOrNull()?.tag == "other") stack.removeAt(stack.size - 1)
        stack.lastOrNull()?.let { if (it.tag == "ours") tell(it, AUDIOFOCUS_GAIN) }
    }

    // Does our request stand? (An abandon must remove it, so that a later event
    // can never reach us.)
    fun oursOnTop(): Boolean = stack.lastOrNull()?.tag == "ours"
    fun oursCount(): Int = stack.count { it.tag == "ours" }
}

object EasyVoiceLogger {
    fun shape(text: CharSequence?): String = ""
    const val TAG = "EasyVoice"
    val errors = ArrayList<String>()
    fun error(tag: String, msg: String) { errors.add(msg) }
    inline fun debug(tag: String, msg: () -> String) { }
}
