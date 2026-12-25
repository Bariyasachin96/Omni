// ---- the platform under the REAL InAppPlayer.kt, on one virtual clock ----
//
// An AudioTrack that behaves as AOSP's does where the player depends on it
// (frameworks/av, read 2026-12-08: Track::isReady, Threads.cpp prepareTracks_l,
// AudioTrack.cpp start/flush/setSampleRate/processAudioBuffer):
//  - a stream track starts once the frames written since its creation or its
//    last flush reach min(start threshold, buffer); the threshold defaults to
//    the whole buffer; after that it plays whatever is written, also after an
//    underrun (a disabled track keeps FS_ACTIVE and restarts on its next write);
//  - pause() stops the head; flush() drops what is unplayed and the next play()
//    counts the head from 0 again;
//  - the notification marker fires (posted to its handler) when the head
//    reaches it; a flush clears it;
//  - setPlaybackRate changes the rate the frames are consumed at;
//  - write blocks (WRITE_BLOCKING, write(short[], int, int)'s mode) until its
//    last frame fits in the buffer: the play thread's later messages wait for
//    it; pause() interrupts it (AudioTrack::pause -> mProxy->interrupt()).
// Every written sample is the number of the chunk it belongs to (0 for the
// player's silence), so what is heard, and when, is known per chunk.
import java.util.PriorityQueue

object Clock {
    var now = 0.0
    var seq = 0L
    class Ev(val t: Double, val seq: Long, val run: () -> Unit)
    val q = PriorityQueue<Ev>(compareBy<Ev>({ it.t }, { it.seq }))
    fun at(t: Double, r: () -> Unit) { q.add(Ev(t, seq++, r)) }
    // The same clock in nanoseconds, for the player's playback trace (2026-12-23):
    // the harness replaces InAppPlayer's nowNs() with this, so the gaps, the time
    // inside a write and the starvation windows it reports are the ones this clock
    // made, not the wall clock of a machine running the test.
    fun nowNs(): Long = (now * 1_000_000.0).toLong()
    fun reset() { now = 0.0; seq = 0; q.clear() }
    fun runUntilIdle(limit: Int = 2_000_000): Boolean {
        var n = 0
        while (q.isNotEmpty()) {
            val e = q.poll(); now = e.t; e.run()
            if (++n > limit) return false
        }
        return true
    }
}

data class AudioAttributes(val usage: Int = 11)
object AudioFormat {
    const val ENCODING_PCM_16BIT = 2
    const val CHANNEL_OUT_MONO = 4
    class Format(val rate: Int)
    class Builder {
        var rate = 0
        fun setSampleRate(r: Int): Builder { rate = r; return this }
        fun setEncoding(e: Int) = this
        fun setChannelMask(m: Int) = this
        fun build() = Format(rate)
    }
}
class PlaybackParams {
    var speed = 1f; var pitch = 1f
    fun setSpeed(s: Float): PlaybackParams { speed = s; return this }
    fun setPitch(p: Float): PlaybackParams { pitch = p; return this }
}
object Build {
    object VERSION { @JvmField var SDK_INT = 30 }
    object VERSION_CODES { const val S = 31; const val O = 26 }
}
object Process { const val THREAD_PRIORITY_AUDIO = -16 }
annotation class RequiresApi(val api: Int)
class Looper
class HandlerThread(val name: String, val prio: Int) { fun start() {}; val looper = Looper() }
class Handler(val looper: Looper) {
    // A thread's message queue: each message runs a moment (0.05 ms) after it was
    // posted and after the one before. A blocking AudioTrack.write keeps the
    // thread busy until the frames it wrote fit in the buffer (block), so the
    // messages behind it wait; pause() of that track makes the write return at
    // once (AudioTrack::pause -> mProxy->interrupt(): the blocked obtainBuffer
    // returns), and the thread is free again (interrupt).
    private class Msg(val posted: Double, val r: Runnable)
    private val q = ArrayDeque<Msg>()
    private var last = 0.0
    private var busyUntil = 0.0
    private var gen = 0
    private var pending = false
    private var running = false
    fun post(r: Runnable): Boolean { q.addLast(Msg(Clock.now, r)); if (!running && !pending) schedule(); return true }
    fun block(until: Double) { if (until > busyUntil) busyUntil = until }
    fun interrupt() {
        if (busyUntil <= Clock.now) return
        busyUntil = Clock.now
        if (pending) schedule()
    }
    private fun schedule() {
        val head = q.firstOrNull() ?: run { pending = false; return }
        pending = true
        val my = ++gen
        Clock.at(maxOf(head.posted, last, busyUntil) + 0.05) {
            if (my != gen) return@at
            pending = false
            val m = q.removeFirst()
            last = Clock.now
            running = true
            try { m.r.run() } finally { running = false }
            schedule()
        }
    }
}
// The real HandlerCompat.createAsync builds a Handler on that Looper, and the
// real Handler's no-argument constructor is deprecated since API 30, so the fake
// takes the Looper the same way the platform's current constructor does.
object HandlerCompat { fun createAsync(l: Looper) = Handler(l) }
object TextToSpeech { const val ERROR_SYNTHESIS = -3 }
abstract class UtteranceProgressListener {
    abstract fun onStart(id: String)
    abstract fun onDone(id: String)
    @Deprecated("Deprecated in Java") abstract fun onError(id: String)
    open fun onError(id: String, errorCode: Int) { @Suppress("DEPRECATION") onError(id) }
    // AOSP's own empty default (API 24): a copy of each audio buffer the engine plays.
    open fun onAudioAvailable(id: String?, audio: ByteArray?) {}
}
object EasyVoiceLogger {
    fun shape(text: CharSequence?): String = ""
    const val TAG = "EasyVoice"
    val errors = ArrayList<String>()
    // A STUB WITH NOTHING BEHIND IT (2026-12-24): the player's per-chunk trace went with the
    // logging layer, and this object is kept only because the lifted code still names it. What
    // this harness asserts about the sound comes from the fake track's own writes (Heard), not
    // from anything the player reports about itself.
    val infos = ArrayList<String>()
    fun info(tag: String, msg: String) { infos.add(msg) }
    fun error(tag: String, msg: String) { errors.add(msg) }
}

// Chunks whose playback fails at a write (AudioTrack.write < 0): after how many
// of its writes, once each.
object WriteFaults { val after = HashMap<Int, Int>() }

// What was heard: per chunk number, its frames heard and the times of its first
// and last frame; and silence (0) heard.
object Heard {
    class Span(var first: Double = -1.0, var last: Double = -1.0, var frames: Long = 0)
    val spans = HashMap<Int, Span>()
    var silence = 0L
    val order = ArrayList<Int>()   // the chunk heard, each time it changes
    fun reset() { spans.clear(); silence = 0; order.clear() }
    fun hear(tag: Int, frames: Long, t0: Double, t1: Double) {
        if (frames <= 0) return
        if (tag == 0) { silence += frames; return }
        val s = spans.getOrPut(tag) { Span() }
        if (s.first < 0) s.first = t0
        s.last = t1
        s.frames += frames
        if (order.lastOrNull() != tag) order.add(tag)
    }
}

class AudioTrack private constructor(val attrs: AudioAttributes, var rate: Int, val capacity: Int) {
    companion object {
        const val STATE_INITIALIZED = 1
        // API 26, the mode the player asks for: the fake records nothing, it only
        // has to exist for the real InAppPlayer to compile against it.
        const val PERFORMANCE_MODE_LOW_LATENCY = 1
        const val PLAYSTATE_STOPPED = 1; const val PLAYSTATE_PAUSED = 2; const val PLAYSTATE_PLAYING = 3
        const val SUCCESS = 0
        const val MODE_STREAM = 1
        // 40 ms: a phone's minimum is a few mixer periods
        fun getMinBufferSize(rate: Int, ch: Int, enc: Int) = rate / 25 * 2
        var created = 0
        var rateChanges = 0
        var all = ArrayList<AudioTrack>()
        // THE PAIR EACH TRACK WAS MADE FOR, in the order they were made (2026-12-24): the
        // rule that a track is made only when the pair changes is checked from this, and a
        // rate the player changes later (setPlaybackRate) does not rewrite what it was made with.
        var madeWith = ArrayList<Pair<Int, AudioAttributes>>()
    }
    class Builder {
        var a = AudioAttributes(); var f = AudioFormat.Format(16000); var size = 0
        fun setAudioAttributes(x: AudioAttributes): Builder { a = x; return this }
        fun setAudioFormat(x: AudioFormat.Format): Builder { f = x; return this }
        fun setBufferSizeInBytes(b: Int): Builder { size = b; return this }
        fun setTransferMode(m: Int) = this
        fun setPerformanceMode(m: Int) = this
        fun build(): AudioTrack {
            created++
            madeWith.add(f.rate to a)
            return AudioTrack(a, f.rate, size / 2).also { all.add(it) }
        }
    }
    interface OnPlaybackPositionUpdateListener {
        fun onMarkerReached(t: AudioTrack?)
        fun onPeriodicNotification(t: AudioTrack?)
    }
    val state = STATE_INITIALIZED
    var playState = PLAYSTATE_STOPPED
    var released = false
    // frames written since the last flush, as runs of (chunk number, frames)
    private val runs = ArrayDeque<LongArray>()
    private var written = 0L
    private var played = 0L
    private var frac = 0.0                 // a frame's part still to play (no frame lost to rounding)
    private var lastT = 0.0
    private var filled = false            // FS_FILLING passed since creation / flush
    private var threshold = capacity
    private var marker = 0L
    private var listener: OnPlaybackPositionUpdateListener? = null
    private var handler: Handler? = null
    var paddedFrames = 0L                  // silence written by the player
    var underrunMs = 0.0                   // time a playing track had nothing to play
    // AudioTrack.getUnderrunCount, which the player's trace reads (2026-12-23): the
    // number of times a PLAYING track ran out of frames, not the time it spent empty.
    // Counted on the transition, the way the platform counts it: one per episode, so
    // a track empty for 300 ms and one empty for 3 ms are both one underrun.
    var underrunCount = 0
    private var starving = false
    val bufferCapacityInFrames: Int get() = capacity
    val playbackHeadPosition: Int get() { advance(); return played.toInt() }
    var notificationMarkerPosition: Int
        get() = marker.toInt()
        set(v) { advance(); marker = v.toLong(); schedule() }
    var playbackParams = PlaybackParams()
    var volume = 1f
    fun setVolume(v: Float): Int { volume = v; return 0 }
    fun setPlaybackPositionUpdateListener(l: OnPlaybackPositionUpdateListener, h: Handler) { listener = l; handler = h }
    fun setStartThresholdInFrames(n: Int): Int {
        if (Build.VERSION.SDK_INT < 31) throw NoSuchMethodError("setStartThresholdInFrames")
        threshold = n.toLong().coerceIn(1L, capacity.toLong()).toInt(); advance(); schedule(); return threshold
    }
    fun setPlaybackRate(r: Int): Int { advance(); rate = r; rateChanges++; schedule(); return SUCCESS }
    private fun ready() = filled || written >= minOf(threshold, capacity).toLong()
    // the head moves from lastT to now
    private fun advance() {
        val now = Clock.now
        if (playState == PLAYSTATE_PLAYING && !released) {
            if (!filled && ready()) filled = true
            if (filled) {
                val exact = (now - lastT) * rate / 1000.0 + frac
                var budget = (exact + 1e-6).toLong()
                frac = maxOf(0.0, exact - budget)
                var t = lastT
                while (budget > 0 && runs.isNotEmpty()) {
                    val r = runs.first()
                    val n = minOf(budget, r[1])
                    val dt = n * 1000.0 / rate
                    Heard.hear(r[0].toInt(), n, t, t + dt)
                    t += dt; played += n; budget -= n; r[1] -= n
                    if (r[1] == 0L) runs.removeFirst()
                }
                if (runs.isEmpty()) {
                    frac = 0.0
                    if (filled) underrunMs += (now - lastT)   // an underrun: nothing waits to be played
                    if (filled && !starving) { starving = true; underrunCount++ }
                } else starving = false
            }
        }
        lastT = now
    }
    private var pending: Clock.Ev? = null
    private var gen = 0
    private fun schedule() {
        gen++
        val my = gen
        if (playState != PLAYSTATE_PLAYING || released || marker <= played || marker > written) return
        if (!filled && !ready()) return
        val t = Clock.now + (marker - played) * 1000.0 / rate
        Clock.at(t) {
            if (my != gen) return@at
            advance()
            if (played < marker) { schedule(); return@at }
            if (played >= marker && marker > 0) {
                val l = listener; val h = handler
                marker = 0
                if (l != null && h != null) h.post(Runnable { l.onMarkerReached(this) })
            }
        }
    }
    fun play() { advance(); playState = PLAYSTATE_PLAYING; lastT = Clock.now; advance(); schedule() }
    fun pause() { advance(); playState = PLAYSTATE_PAUSED; gen++; handler?.interrupt() }
    fun flush() { advance(); runs.clear(); written = 0; played = 0; frac = 0.0; filled = false; marker = 0; gen++ }
    fun write(pcm: ShortArray, off: Int, len: Int): Int {
        if (released) return -6
        // a write that fails (once, at the chosen write of a chunk chosen by the scenario)
        if (len > 0) {
            val tag = pcm[off].toInt()
            val left = WriteFaults.after[tag]
            if (left != null) { if (left <= 0) { WriteFaults.after.remove(tag); return -6 } else WriteFaults.after[tag] = left - 1 }
        }
        advance()
        var i = off
        while (i < off + len) {
            val tag = pcm[i].toLong()
            var j = i
            while (j < off + len && pcm[j].toLong() == tag) j++
            val last = runs.lastOrNull()
            if (last != null && last[0] == tag) last[1] += (j - i).toLong() else runs.addLast(longArrayOf(tag, (j - i).toLong()))
            if (tag == 0L) paddedFrames += (j - i).toLong()
            i = j
        }
        written += len
        if (!filled && playState == PLAYSTATE_PLAYING && ready()) { filled = true; lastT = Clock.now }
        // A blocking write returns when its last frame is in the buffer: the
        // writing thread is busy until the head has made room (while it plays).
        if (playState == PLAYSTATE_PLAYING && filled) {
            val over = (written - played) - capacity
            if (over > 0) handler?.block(Clock.now + over * 1000.0 / rate)
        }
        schedule()
        return len
    }
    fun release() { advance(); released = true; gen++ }
}
