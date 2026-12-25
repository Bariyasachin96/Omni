// THE REAL InAppPlayer, DRIVEN ON THE JVM, WITH EVERY SAMPLE IT HANDS THE TRACK
// KEPT.
//
// WHAT THE PLATFORM BELOW IS, AND IS NOT. It is a MODEL of AOSP, read from the
// source lines named where each piece is defined, and written so the player meets
// what it meets on a phone. It cannot check AOSP for itself, so a run here proves
// the APP is right under this model; it does not settle what a phone does. Where
// the model matters to a measurement, the comment says so and names the line it
// came from. InAppPlayer.kt is lifted unmodified by run.sh (its package and imports
// dropped) and compiled against the platform below: an AudioTrack that records
// the format it was built with and every frame written to it, and consumes what
// it is given at once (playbackHeadPosition follows the writes), so a chunk's
// end marker -- the player's end-of-chunk event -- fires as it would on a phone
// with an idle track.
//
// What this proves, per fixture: the rate the player asks Android for, the
// encoding and the channel mask, and that the frames it writes are the voice's
// own samples in order (audio.py compares them to the source, estimates the
// pitch of the result at that rate, and counts clipping and the tail).
//
//   Driver <manifest.tsv> <workdir> <sdkInt> [declare16000]
//
// manifest.tsv: name <TAB> sourceRate <TAB> f0.  With declare16000 the player is
// told 16,000 Hz for every voice -- the mistake this harness exists to catch,
// the service's fixed start(16000, ...) applied to a 22,050 Hz voice -- and the
// run must FAIL in audio.py.

// ---------------------------------------------------------------- the platform
class AudioAttributes
object AudioFormat {
    const val ENCODING_PCM_16BIT = 2
    const val CHANNEL_OUT_MONO = 4
    class Format(val rate: Int, val encoding: Int, val channels: Int)
    class Builder {
        private var rate = 0
        private var encoding = 0
        private var channels = 0
        fun setSampleRate(r: Int): Builder { rate = r; return this }
        fun setEncoding(e: Int): Builder { encoding = e; return this }
        fun setChannelMask(c: Int): Builder { channels = c; return this }
        fun build() = Format(rate, encoding, channels)
    }
}
class PlaybackParams {
    var speed = 1f
    var pitch = 1f
    // Naming a rate here does not move the track's data rate, in this model: the
    // JNI reads speed, pitch, the fallback mode and the stretch mode out of
    // PlaybackParams and nothing else (android_media_AudioTrack.cpp:839-864), so
    // the rate a track plays at stays the one setPlaybackRate(int) set. Kept so
    // the call is accepted, as it is on a phone.
    var sampleRate = 0
    fun setSpeed(s: Float): PlaybackParams { speed = s; return this }
    fun setPitch(p: Float): PlaybackParams { pitch = p; return this }
    fun setSampleRate(r: Int): PlaybackParams { sampleRate = r; return this }
}
object Build {
    object VERSION { @JvmField var SDK_INT = 31 }
    object VERSION_CODES { const val O = 26; const val S = 31 }
}
object Process { const val THREAD_PRIORITY_AUDIO = -16 }
// EV_NEG=paramsreset: a PlaybackParams write puts the track back to the rate it
// was CREATED with. That is not what AOSP does; the harness must fail on it.
var RESET_ON_PARAMS = false
annotation class RequiresApi(val api: Int)
class Looper
class HandlerThread(val name: String, val prio: Int) { fun start() {}; val looper = Looper() }
// The player posts to its own handler; a queue keeps the posts in order and
// makes the marker callback land after the write that set it, never inside it.
class Handler {
    private val q = java.util.ArrayDeque<Runnable>()
    init { Handlers.all.add(this) }
    fun post(r: Runnable): Boolean { q.addLast(r); return true }
    fun drain(limit: Int = 1_000_000) {
        var n = 0
        while (q.isNotEmpty() && n++ < limit) q.removeFirst().run()
    }
    fun idle() = q.isEmpty()
}
object Handlers {
    val all = ArrayList<Handler>()
    fun clear() = all.clear()
    fun drainAll() {
        var n = 0
        while (all.any { !it.idle() } && n++ < 100) all.forEach { it.drain() }
    }
}
object HandlerCompat { fun createAsync(l: Looper) = Handler() }
object TextToSpeech { const val ERROR_SYNTHESIS = -3 }
abstract class UtteranceProgressListener {
    abstract fun onStart(id: String)
    abstract fun onDone(id: String)
    abstract fun onError(id: String)
    open fun onError(id: String, errorCode: Int) { onError(id) }
    open fun onAudioAvailable(id: String?, audio: ByteArray?) {}
}
object EasyVoiceLogger {
    fun shape(text: CharSequence?): String = ""
    const val TAG = "EasyVoice"
    val errors = ArrayList<String>()
    fun debug(tag: String, msg: () -> String) {}
    val infos = ArrayList<String>()
    fun info(tag: String, msg: String) { infos.add(msg) }
    fun error(tag: String, msg: String) { errors.add(msg) }
}

// An AudioTrack that keeps what it is given. getMinBufferSize is 40 ms, a
// phone's few mixer periods; the builder's buffer is what the player asks for.
class AudioTrack private constructor(val format: AudioFormat.Format, val capacity: Int) {
    companion object {
        const val STATE_INITIALIZED = 1
        const val PLAYSTATE_STOPPED = 1
        const val PLAYSTATE_PAUSED = 2
        const val PLAYSTATE_PLAYING = 3
        const val SUCCESS = 0
        const val MODE_STREAM = 1
        const val PERFORMANCE_MODE_NONE = 0
        const val PERFORMANCE_MODE_LOW_LATENCY = 1
        fun getMinBufferSize(rate: Int, ch: Int, enc: Int) = rate / 25 * 2
        val created = ArrayList<AudioTrack>()
    }
    class Builder {
        private var attrs = AudioAttributes()
        private var format = AudioFormat.Format(16000, 2, 4)
        private var size = 0
        fun setAudioAttributes(a: AudioAttributes): Builder { attrs = a; return this }
        fun setAudioFormat(f: AudioFormat.Format): Builder { format = f; return this }
        fun setBufferSizeInBytes(b: Int): Builder { size = b; return this }
        fun setTransferMode(m: Int): Builder = this
        var performanceMode = 0
        fun setPerformanceMode(m: Int): Builder { performanceMode = m; return this }
        fun build() = AudioTrack(format, size / 2).also { created.add(it) }
    }
    interface OnPlaybackPositionUpdateListener {
        fun onMarkerReached(t: AudioTrack?)
        fun onPeriodicNotification(t: AudioTrack?)
    }
    val state = STATE_INITIALIZED
    // The data rate the track is playing at: the one it was built with, moved by
    // setPlaybackRate(int). The model comes from AOSP's own path for that call --
    // the JNI's native_set_playback_rate to AudioTrack::setSampleRate
    // (android_media_AudioTrack.cpp:810), which assigns mSampleRate
    // (libaudioclient/AudioTrack.cpp:1200) -- and is a model: a phone that moved
    // the rate another way would not be caught here.
    var dataRate = format.rate
    var paramsWrites = 0
    var playState = PLAYSTATE_STOPPED
    var released = false
    var frames = 0                     // frames written since creation or flush
    var flushes = 0
    val samples = ArrayList<Short>()   // every frame written, in order
    // A PlaybackParams write leaves the data rate where setPlaybackRate(int) put
    // it. That is the model, taken from AOSP: android_media_AudioTrack_set_playback_params
    // does a read-modify-write of speed/pitch and calls AudioTrack::setPlaybackRate,
    // whose effective rate is adjustSampleRate(mSampleRate, pitch) -- mSampleRate,
    // the rate the last setSampleRate set, not the one the track was built with
    // (AudioTrack.cpp:1325). RESET_ON_PARAMS is the opposite model, kept so the
    // harness can be shown to catch that bug (EV_NEG=paramsreset).
    var playbackParams = PlaybackParams()
        set(v) {
            field = v
            paramsWrites++
            if (RESET_ON_PARAMS) dataRate = format.rate
        }
    var volume = 1f
    private var listener: OnPlaybackPositionUpdateListener? = null
    private var handler: Handler? = null
    val bufferCapacityInFrames: Int get() = capacity
    val playbackHeadPosition: Int get() = frames   // an idle track plays at once
    // AudioTrack.getUnderrunCount, which the player's trace reads (2026-12-23). This
    // track keeps what it is given and plays it at once, so it never starves: the
    // number is here so the lift compiles, and the harness that models starvation is
    // tools/verify/inappplayer, on its own clock.
    val underrunCount = 0
    var notificationMarkerPosition: Int = 0
        set(v) {
            field = v
            val l = listener
            val h = handler
            if (l != null && h != null && v in 1..frames) h.post(Runnable { l.onMarkerReached(this) })
        }
    fun setPlaybackPositionUpdateListener(l: OnPlaybackPositionUpdateListener, h: Handler) { listener = l; handler = h }
    fun setStartThresholdInFrames(n: Int): Int {
        if (Build.VERSION.SDK_INT < 31) throw NoSuchMethodError("setStartThresholdInFrames")
        return n.coerceIn(1, capacity)
    }
    fun setPlaybackRate(r: Int): Int { dataRate = r; return SUCCESS }
    fun setVolume(v: Float): Int { volume = v; return 0 }
    fun play() { playState = PLAYSTATE_PLAYING }
    fun pause() { playState = PLAYSTATE_PAUSED }
    fun flush() { flushes++; frames = 0; samples.clear() }
    fun release() { released = true }
    fun write(pcm: ShortArray, off: Int, len: Int): Int {
        if (released) return -6
        for (i in off until off + len) samples.add(pcm[i])
        frames += len
        return len
    }
}

// ---------------------------------------------------------------- the driver
class Item(
    override val order: Long,
    override val id: String,
    override val listener: UtteranceProgressListener,
    override val attributes: AudioAttributes,
    override val pitch: Float,
    override val volume: Float,
    override val speed: Float,
    override val released: Boolean,
    override val cancelled: Boolean
) : InAppPlayer.Item

fun readPcm(f: java.io.File): ShortArray {
    val b = f.readBytes()
    val out = ShortArray(b.size / 2)
    for (i in out.indices) {
        val lo = b[2 * i].toInt() and 0xff
        val hi = b[2 * i + 1].toInt()
        out[i] = ((hi shl 8) or lo).toShort()
    }
    return out
}

fun main(args: Array<String>) {
    val manifest = java.io.File(args[0])
    val work = java.io.File(args[1])
    Build.VERSION.SDK_INT = args[2].toInt()
    val neg = args.getOrNull(3) ?: ""
    if (neg == "paramsreset") RESET_ON_PARAMS = true
    val outDir = java.io.File(work, "out").also { it.mkdirs() }
    val json = StringBuilder("[")
    var first = true
    for (line in manifest.readLines()) {
        if (line.isBlank()) continue
        val (name, sourceRate, f0) = line.split("\t")
        val voiceRate = sourceRate.toInt()
        // What the player is told. PiperEngine passes voice.config.sampleRate.
        val declared = if (neg == "declare16000") 16000 else voiceRate
        val pcm = readPcm(java.io.File(java.io.File(work, "fixtures"), name + ".pcm"))
        AudioTrack.created.clear()
        Handlers.clear()
        EasyVoiceLogger.errors.clear()
        val events = ArrayList<String>()
        val listener = object : UtteranceProgressListener() {
            override fun onStart(id: String) { events.add("start") }
            override fun onDone(id: String) { events.add("done") }
            override fun onError(id: String) { events.add("error") }
        }
        val player = InAppPlayer("audioemit")
        val item = Item(1L, "u1", listener, AudioAttributes(), 1f, 1f, 1f, true, false)
        player.play(item, declared, pcm)
        player.end(item)
        Handlers.drainAll()
        player.release()
        Handlers.drainAll()
        val track = AudioTrack.created.firstOrNull()
        val emitted = java.io.File(outDir, name + "-emitted.pcm")
        val all = ShortArray(track?.samples?.size ?: 0)
        if (track != null) for (i in all.indices) all[i] = track.samples[i]
        val bytes = ByteArray(all.size * 2)
        for (i in all.indices) {
            val v = all[i].toInt()
            bytes[2 * i] = (v and 0xff).toByte()
            bytes[2 * i + 1] = ((v shr 8) and 0xff).toByte()
        }
        emitted.writeBytes(bytes)
        if (!first) json.append(",")
        first = false
        json.append("{\"name\":\"").append(name).append("\",")
        json.append("\"sourceRate\":").append(voiceRate).append(",")
        json.append("\"declaredRate\":").append(declared).append(",")
        json.append("\"events\":[").append(events.joinToString(",") { "\"" + it + "\"" }).append("],")
        json.append("\"errors\":[").append(EasyVoiceLogger.errors.joinToString(",") { "\"" + it + "\"" }).append("],")
        json.append("\"tracks\":[")
        AudioTrack.created.forEachIndexed { i, t ->
            if (i > 0) json.append(",")
            json.append("{\"rate\":").append(t.format.rate)
            json.append(",\"encoding\":").append(t.format.encoding)
            json.append(",\"channels\":").append(t.format.channels)
            json.append(",\"createdRate\":").append(t.format.rate)
            json.append(",\"dataRate\":").append(t.dataRate)
            json.append(",\"paramsWrites\":").append(t.paramsWrites)
            json.append(",\"capacity\":").append(t.capacity)
            json.append(",\"frames\":").append(t.frames).append("}")
        }
        json.append("],\"framesWritten\":").append(all.size).append("}")
    }
    // ---- ONE TRACK, TWO VOICES, THEN A PlaybackParams WRITE ------------------
    // The latency agent's claim, tested in both orders. A voice builds the track,
    // a voice of another rate plays on the same player, and a PlaybackParams
    // write follows, because the second item's pitch differs from the first's
    // (0.95 -> 1.0). Two facts decide it:
    //  * the player reuses a track only when its buffer holds 100 ms at the new
    //    rate (InAppPlayer.trackFor), so 22,050 -> 16,000 reuses and 16,000 ->
    //    22,050 builds a second track;
    //  * in this model a PlaybackParams write keeps the rate setPlaybackRate(int)
    //    last set (from adjustSampleRate(mSampleRate, pitch), AudioTrack.cpp:1325),
    //    and that call has already moved mSampleRate to the new voice's rate
    //    (AudioTrack.cpp:1200) -- so a reused track keeps playing the second voice
    //    at the second voice's rate. Whether a phone does the same is what the
    //    model assumes, not what this harness proves.
    // EV_NEG=paramsreset makes the write reset the rate to the creation rate
    // instead, and the run must FAIL.
    fun reuseCase(tag: String, rateA: Int, rateB: Int, fixA: String, fixB: String) {
        AudioTrack.created.clear()
        Handlers.clear()
        EasyVoiceLogger.errors.clear()
        val player = InAppPlayer("audioemit-" + tag)
        val fixtures = java.io.File(work, "fixtures")
        fun quiet() = object : UtteranceProgressListener() {
            override fun onStart(id: String) {}
            override fun onDone(id: String) {}
            override fun onError(id: String) {}
        }
        // ONE attributes instance, as the service keeps one (accessibilitySpeech):
        // the player reuses a track only for the same attributes.
        val attrs = AudioAttributes()
        val ia = Item(1L, tag + "-A", quiet(), attrs, 0.95f, 1f, 1f, true, false)
        player.play(ia, rateA, readPcm(java.io.File(fixtures, fixA + ".pcm")))
        player.end(ia)
        Handlers.drainAll()
        val trackA = AudioTrack.created.first()
        val cutA = trackA.samples.size
        val rateAseen = trackA.dataRate
        val paramsA = trackA.paramsWrites
        val ib = Item(2L, tag + "-B", quiet(), attrs, 1f, 1f, 1f, true, false)
        player.play(ib, rateB, readPcm(java.io.File(fixtures, fixB + ".pcm")))
        player.end(ib)
        Handlers.drainAll()
        val trackB = AudioTrack.created.last()
        val reused = AudioTrack.created.size == 1
        val from = if (reused) cutA else 0
        val to = trackB.samples.size
        val rateBseen = trackB.dataRate
        val paramsB = trackB.paramsWrites
        player.release()
        Handlers.drainAll()
        fun dump(src: AudioTrack, a: Int, b: Int, name: String): Int {
            val bytes = ByteArray((b - a) * 2)
            for (i in a until b) {
                val v = src.samples[i].toInt()
                bytes[2 * (i - a)] = (v and 0xff).toByte()
                bytes[2 * (i - a) + 1] = ((v shr 8) and 0xff).toByte()
            }
            java.io.File(outDir, name + "-emitted.pcm").writeBytes(bytes)
            return b - a
        }
        val framesA = dump(trackA, 0, cutA, tag + "-A")
        val framesB = dump(trackB, from, to, tag + "-B")
        if (!first) json.append(",")
        first = false
        json.append("{\"name\":\"").append(tag).append("\",\"sourceRate\":").append(rateA)
        json.append(",\"declaredRate\":").append(rateA).append(",\"events\":[],\"errors\":[],")
        json.append("\"items\":[")
        json.append("{\"name\":\"").append(tag).append("-A\",\"sourceRate\":").append(rateA)
        json.append(",\"dataRate\":").append(rateAseen).append(",\"createdRate\":").append(trackA.format.rate)
        json.append(",\"tracks\":").append(if (reused) 1 else 2).append(",\"pitch\":0.95")
        json.append(",\"paramsWrites\":").append(paramsA).append(",\"frames\":").append(framesA).append("},")
        json.append("{\"name\":\"").append(tag).append("-B\",\"sourceRate\":").append(rateB)
        json.append(",\"dataRate\":").append(rateBseen).append(",\"createdRate\":").append(trackB.format.rate)
        json.append(",\"tracks\":").append(if (reused) 1 else 2).append(",\"pitch\":1.0")
        json.append(",\"paramsWrites\":").append(paramsB).append(",\"frames\":").append(framesB).append("}")
        json.append("],\"tracks\":[{\"rate\":").append(trackB.dataRate)
        json.append(",\"createdRate\":").append(trackB.format.rate)
        json.append(",\"dataRate\":").append(trackB.dataRate)
        json.append(",\"encoding\":").append(trackB.format.encoding)
        json.append(",\"channels\":").append(trackB.format.channels)
        json.append(",\"capacity\":").append(trackB.capacity)
        json.append(",\"frames\":").append(trackB.frames).append("}]}")
    }
    reuseCase("reuse22050", 22050, 16000, "tone22050", "tone16000")
    reuseCase("reuse16000", 16000, 22050, "tone16000", "tone22050")
    json.append("]")
    val emit = java.io.File(work, if (neg.isEmpty()) "emit.json" else "emit-$neg.json")
    emit.writeText(json.toString())
    println(json)
}
