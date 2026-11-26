package com.sachinbaria.easyvoice

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.media.AudioAttributes
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.os.HandlerCompat
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import org.json.JSONArray
import org.json.JSONObject

// ==========================================================================
//  A SUPERTONIC VOICE SPEAKING (owner, 2026-11-25: "super tonic ka full version
//  chahiye ... jismein Sare bhashaon ke sare voices aur sab Kuchh").
//
//  Supertonic 3 (Supertone, huggingface.co/Supertone/supertonic-3, OpenRAIL-M):
//  one model, 31 languages, 10 preset voices, run with ONNX Runtime -- the same
//  runtime Piper uses here. TEXT TO SOUND as Supertone's own SDK does it
//  (supertonic 1.3.1, core.py Supertonic.__call__ and pipeline.py
//  TTS.synthesize, read 2026-11-25):
//   1. the text is cut into chunks and each is cleaned and tagged with its
//      language (SupertonicText: chunk_text, _preprocess_text), then turned into
//      character ids (unicode_indexer.json);
//   2. duration_predictor gives the chunk's length in seconds, divided by the
//      speed (1.05 the SDK's default, times the speech rate);
//   3. text_encoder gives the text's embedding;
//   4. noise of that length (144 channels x one frame per 3072 samples) is
//      turned into speech by vector_estimator, `total_step` = 8 steps (the
//      SDK's default), each step given the step number;
//   5. vocoder turns the result into 44.1 kHz sound;
//   6. chunks are joined with 0.3 s of silence.
//  The voice is a style (voice_styles/<name>.json: style_ttl [1,50,256] and
//  style_dp [1,8,16]). tools/verify/supertonic proves the ids, the lengths and
//  the sound equal to the SDK's own for the same noise.
//
//  THE RATE. The SDK takes speeds 0.7 to 2.0 only (MIN_SPEED, MAX_SPEED): the
//  model makes as much of the rate as that allows, and the player plays the
//  rest faster or slower (PlaybackParams keeps the pitch).
//
//  Two threads: "EasyVoiceSupertonic" makes the sound (and loads the model), and
//  the player's "EasyVoiceSupertonicPlay" plays it (InAppPlayer.kt: its own
//  AudioTrack, the end an event at the last frame, stop by order), so a long
//  text's next chunk is made while this one plays.
// ==========================================================================
object SupertonicEngine {
    class Request(
        // Supertonic's code for the language ("hi") -- the tag the text is
        // wrapped in.
        val lang: String,
        // A voice style ("M1").
        val style: String,
        val text: String,
        val rate: Float,
        override val pitch: Float,
        override val volume: Float,
        override val attributes: AudioAttributes,
        override val order: Long,
        override val id: String,
        override val listener: UtteranceProgressListener
    ) : InAppPlayer.Item {
        val modelSpeed: Float = modelSpeedFor(rate)
        override val speed: Float = playbackSpeedFor(rate)
    }

    // The SDK's defaults (config.py): speed, its limits, steps, the silence
    // between chunks.
    private const val SDK_SPEED = 1.05
    private const val MIN_SPEED = 0.7
    private const val MAX_SPEED = 2.0
    const val STEPS = 8
    private const val SILENCE_SECONDS = 0.3

    // The speech rate (1 = the voice's own) as the model's speed, within the
    // SDK's limits, and the part left over for the player.
    @JvmStatic fun modelSpeedFor(rate: Float): Float = (SDK_SPEED * rate.coerceIn(0.1f, 6f)).coerceIn(MIN_SPEED, MAX_SPEED).toFloat()
    // Exactly 1 when the model makes it all: a speed a rounding away from 1 would
    // still send the sound through Android's time stretcher.
    @JvmStatic fun playbackSpeedFor(rate: Float): Float {
        val rest = SDK_SPEED * rate.coerceIn(0.1f, 6f) / modelSpeedFor(rate)
        return if (kotlin.math.abs(rest - 1.0) < 1e-3) 1f else rest.toFloat()
    }

    // The model in memory: its four parts, the character table and tts.json's
    // numbers.
    private class Model(val dp: OrtSession, val encoder: OrtSession, val estimator: OrtSession, val vocoder: OrtSession,
                        val indexer: IntArray, val sampleRate: Int, val baseChunkSize: Int, val chunkCompressFactor: Int,
                        val latentDim: Int) {
        // Whether the SDK would take a character (SupertonicText.charReadable),
        // asked once per character.
        private val readableCache = HashMap<Int, Boolean>()
        fun readable(cp: Int): Boolean = readableCache.getOrPut(cp) { SupertonicText.charReadable(cp, indexer) }
        fun close() { for (s in listOf(dp, encoder, estimator, vocoder)) try { s.close() } catch (_: Throwable) {} }
    }

    // A voice: its two style vectors and their shapes.
    private class Style(val ttl: FloatArray, val ttlShape: LongArray, val dp: FloatArray, val dpShape: LongArray)

    // ----- threads ------------------------------------------------------------

    private val synthHandler: Handler by lazy {
        HandlerCompat.createAsync(HandlerThread("EasyVoiceSupertonic", Process.THREAD_PRIORITY_AUDIO).also { it.start() }.looper)
    }
    private val player = InAppPlayer("EasyVoiceSupertonicPlay")
    private fun stopped(order: Long) = player.stopped(order)

    // ----- the model in memory (synthesis thread only) -------------------------

    private var model: Model? = null
    private val styles = HashMap<String, Style>()
    @Volatile private var env: OrtEnvironment? = null
    // The inference running now, so stop can end it (as PiperEngine's).
    private val runLock = Any()
    private var currentRun: OrtSession.RunOptions? = null
    private var currentRunOrder = Long.MIN_VALUE

    private fun environment(): OrtEnvironment {
        env?.let { return it }
        val made = OrtEnvironment.getEnvironment()
        // ONNX Runtime's telemetry off: nothing about the voices leaves the phone.
        try { made.setTelemetry(false) } catch (_: Throwable) {}
        env = made
        return made
    }

    // ONNX Runtime's options, as PiperEngine's and for the same reasons: no
    // arena or memory pattern (an input's length changes with every text, and an
    // arena keeps the largest one's memory in the process the screen reader
    // needs), no spinning threads.
    private fun sessionOptions(threads: Int): OrtSession.SessionOptions {
        val options = OrtSession.SessionOptions()
        try {
            options.setIntraOpNumThreads(threads)
            options.setInterOpNumThreads(1)
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            options.setCPUArenaAllocator(false)
            options.setMemoryPatternOptimization(false)
            options.addConfigEntry("session.intra_op.allow_spinning", "0")
            options.addConfigEntry("session.inter_op.allow_spinning", "0")
        } catch (ex: Throwable) { options.close(); throw ex }
        return options
    }
    private fun speakingThreads(): Int = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)

    private fun createSession(file: File, threads: Int): OrtSession {
        val options = sessionOptions(threads)
        try { return environment().createSession(file.absolutePath, options) } finally { options.close() }
    }

    private fun load(ctx: Context): Model? {
        model?.let { return it }
        if (!SupertonicVoices.isInstalled(ctx)) return null
        val started = android.os.SystemClock.uptimeMillis()
        val config = JSONObject(SupertonicVoices.file(ctx, "onnx/tts.json").readText())
        val indexer = parseIntArray(SupertonicVoices.file(ctx, "onnx/unicode_indexer.json").readText())
        val threads = speakingThreads()
        val sessions = ArrayList<OrtSession>(4)
        try {
            for (part in listOf("duration_predictor", "text_encoder", "vector_estimator", "vocoder")) {
                sessions.add(createSession(SupertonicVoices.file(ctx, "onnx/$part.onnx"), threads))
            }
        } catch (ex: Throwable) {
            for (s in sessions) try { s.close() } catch (_: Throwable) {}
            throw ex
        }
        val ae = config.getJSONObject("ae")
        val ttl = config.getJSONObject("ttl")
        val made = Model(sessions[0], sessions[1], sessions[2], sessions[3], indexer, ae.getInt("sample_rate"),
            ae.getInt("base_chunk_size"), ttl.getInt("chunk_compress_factor"), ttl.getInt("latent_dim"))
        model = made
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Supertonic loaded in " + (android.os.SystemClock.uptimeMillis() - started) + " ms" }
        return made
    }

    // unicode_indexer.json: one integer per UTF-16 code unit, 65536 of them.
    private fun parseIntArray(text: String): IntArray {
        val out = IntArray(65536)
        var n = 0
        var i = text.indexOf('[') + 1
        while (i < text.length && n < out.size) {
            val c = text[i]
            if (c == '-' || c in '0'..'9') {
                var j = i + 1
                while (j < text.length && text[j] in '0'..'9') j++
                out[n++] = text.substring(i, j).toInt()
                i = j
            } else if (c == ']') break else i++
        }
        return if (n == out.size) out else out.copyOf(n)
    }

    private fun style(ctx: Context, name: String): Style? {
        styles[name]?.let { return it }
        val file = SupertonicVoices.styleFile(ctx, name)
        if (!file.isFile) return null
        val json = JSONObject(file.readText())
        fun part(key: String): Pair<FloatArray, LongArray> {
            val o = json.getJSONObject(key)
            val dims = o.getJSONArray("dims")
            val shape = LongArray(dims.length()) { dims.getLong(it) }
            val values = ArrayList<Float>(12800)
            fun flatten(a: JSONArray) { for (i in 0 until a.length()) { val v = a.get(i); if (v is JSONArray) flatten(v) else values.add((v as Number).toDouble().toFloat()) } }
            flatten(o.getJSONArray("data"))
            return values.toFloatArray() to shape
        }
        val (ttlValues, ttlShape) = part("style_ttl")
        val (dpValues, dpShape) = part("style_dp")
        val made = Style(ttlValues, ttlShape, dpValues, dpShape)
        styles[name] = made
        return made
    }

    // ----- one chunk's sound (the SDK's Supertonic.__call__) -------------------

    // The tensors one step is given, closed together after it.
    private class Tensors : java.io.Closeable {
        private val made = ArrayList<OnnxTensor>(8)
        fun add(tensor: OnnxTensor): OnnxTensor { made.add(tensor); return tensor }
        override fun close() { for (t in made) try { t.close() } catch (_: Throwable) {} }
    }

    // A run that stop(order) can end (as PiperEngine's runStoppable). `order`
    // null: a run nothing stops (a preview).
    private fun runStoppable(session: OrtSession, inputs: Map<String, OnnxTensor>, order: Long?): OrtSession.Result {
        if (order == null) return session.run(inputs)
        val run = OrtSession.RunOptions()
        try {
            synchronized(runLock) { currentRun = run; currentRunOrder = order }
            if (stopped(order)) throw InterruptedException()
            return session.run(inputs, run)
        } finally {
            synchronized(runLock) {
                currentRun = null
                try { run.close() } catch (_: Throwable) {}
            }
        }
    }

    private fun floatsOf(result: OrtSession.Result): FloatArray {
        val buffer = (result.get(0) as OnnxTensor).floatBuffer
        return FloatArray(buffer.remaining()).also { buffer.get(it) }
    }

    // One chunk's raw sound (44.1 kHz floats): the SDK's __call__ for one text,
    // with its arithmetic in float32 as numpy does it. `noise(n)`: n standard
    // normal values (the SDK's np.random.randn).
    private fun infer(model: Model, ids: LongArray, style: Style, speed: Float, steps: Int, order: Long?, noise: (Int) -> FloatArray): FloatArray {
        val environment = environment()
        Tensors().use { made ->
            val n = ids.size.toLong()
            val textIds = made.add(OnnxTensor.createTensor(environment, LongBuffer.wrap(ids), longArrayOf(1, n)))
            val textMask = made.add(OnnxTensor.createTensor(environment, FloatBuffer.wrap(FloatArray(ids.size) { 1f }), longArrayOf(1, 1, n)))
            val styleDp = made.add(OnnxTensor.createTensor(environment, FloatBuffer.wrap(style.dp), style.dpShape))
            val styleTtl = made.add(OnnxTensor.createTensor(environment, FloatBuffer.wrap(style.ttl), style.ttlShape))
            // duration_predictor, then / speed.
            val duration = runStoppable(model.dp, mapOf("text_ids" to textIds, "style_dp" to styleDp, "text_mask" to textMask), order)
                .use { floatsOf(it)[0] } / speed
            val textEmb = runStoppable(model.encoder, mapOf("text_ids" to textIds, "style_ttl" to styleTtl, "text_mask" to textMask), order).use {
                val tensor = it.get(0) as OnnxTensor
                made.add(OnnxTensor.createTensor(environment, FloatBuffer.wrap(floatsOf(it)), tensor.info.shape))
            }
            // sample_noisy_latent: one latent frame per base_chunk_size x
            // chunk_compress_factor samples of the duration; the mask from the
            // whole samples (for one text both give the same length).
            val chunkSize = model.baseChunkSize * model.chunkCompressFactor
            val wavLenMax = duration * model.sampleRate
            val latentLen = ((wavLenMax + (chunkSize - 1)) / chunkSize).toInt()
            if (latentLen <= 0) return FloatArray(0)
            val maskLen = (((duration * model.sampleRate).toLong() + chunkSize - 1) / chunkSize).toInt()
            val channels = model.latentDim * model.chunkCompressFactor
            val mask = FloatArray(latentLen) { if (it < maskLen) 1f else 0f }
            var xt = noise(channels * latentLen)
            for (c in 0 until channels) for (t in 0 until latentLen) xt[c * latentLen + t] *= mask[t]
            val shape = longArrayOf(1, channels.toLong(), latentLen.toLong())
            val latentMask = made.add(OnnxTensor.createTensor(environment, FloatBuffer.wrap(mask), longArrayOf(1, 1, latentLen.toLong())))
            val totalStep = made.add(OnnxTensor.createTensor(environment, FloatBuffer.wrap(floatArrayOf(steps.toFloat())), longArrayOf(1)))
            for (step in 0 until steps) {
                if (order != null && stopped(order)) throw InterruptedException()
                xt = Tensors().use { one ->
                    val noisy = one.add(OnnxTensor.createTensor(environment, FloatBuffer.wrap(xt), shape))
                    val current = one.add(OnnxTensor.createTensor(environment, FloatBuffer.wrap(floatArrayOf(step.toFloat())), longArrayOf(1)))
                    runStoppable(model.estimator, mapOf("noisy_latent" to noisy, "text_emb" to textEmb, "style_ttl" to styleTtl,
                        "text_mask" to textMask, "latent_mask" to latentMask, "current_step" to current, "total_step" to totalStep), order)
                        .use { floatsOf(it) }
                }
            }
            return Tensors().use { one ->
                val latent = one.add(OnnxTensor.createTensor(environment, FloatBuffer.wrap(xt), shape))
                runStoppable(model.vocoder, mapOf("latent" to latent), order).use { floatsOf(it) }
            }
        }
    }

    // A piece's ids, or null when it has nothing to say: cleaned to nothing
    // (emoji only), where the SDK would read the period it adds to an empty text.
    private fun idsOf(model: Model, piece: String, lang: String): LongArray? {
        if (SupertonicText.preprocess(piece, null, addPeriod = false).isEmpty()) return null
        return SupertonicText.ids(SupertonicText.preprocess(piece, lang), model.indexer).takeIf { it.isNotEmpty() }
    }

    // 16-bit sound, `silence` samples of it first.
    private fun pcmOf(wav: FloatArray, silence: Int): ShortArray {
        val out = ShortArray(silence + wav.size)
        for (i in wav.indices) out[silence + i] = (wav[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
        return out
    }
    private fun silenceSamples(model: Model): Int = (SILENCE_SECONDS * model.sampleRate).toInt()

    private val random = java.util.Random()
    private val gaussian: (Int) -> FloatArray = { n -> FloatArray(n) { random.nextGaussian().toFloat() } }

    // ----- the requests -----------------------------------------------------

    // The model and the default voice loaded ahead of the first chunk (a
    // language set up on Supertonic was asked for).
    @JvmStatic fun preload(context: Context) {
        val ctx = context.applicationContext
        synthHandler.post {
            try { load(ctx); style(ctx, SupertonicVoices.DEFAULT_STYLE) } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Supertonic preload: " + ex.toString()) }
        }
    }

    @JvmStatic fun speak(context: Context, request: Request) {
        val ctx = context.applicationContext
        synthHandler.post { synthesize(ctx, request) }
    }

    private fun synthesize(ctx: Context, request: Request) {
        if (stopped(request.order)) return
        try {
            val loaded = load(ctx)
            if (loaded == null) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Supertonic is not on the phone")
                request.listener.onError(request.id, TextToSpeech.ERROR_NOT_INSTALLED_YET)
                return
            }
            val voice = style(ctx, request.style) ?: style(ctx, SupertonicVoices.DEFAULT_STYLE)
                ?: throw IllegalStateException("no voice style " + request.style)
            val text = SupertonicText.readable(request.text) { loaded.readable(it) }
            var heard = false
            for (piece in SupertonicText.pieces(text, request.lang)) {
                if (stopped(request.order)) return
                val ids = idsOf(loaded, piece, request.lang) ?: continue
                val wav = infer(loaded, ids, voice, request.modelSpeed, STEPS, request.order, gaussian)
                if (stopped(request.order)) return
                player.play(request, loaded.sampleRate, pcmOf(wav, if (heard) silenceSamples(loaded) else 0))
                heard = true
            }
            player.end(request)
        } catch (ex: InterruptedException) {
            // stopped while it ran
        } catch (ex: Throwable) {
            if (stopped(request.order)) return
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Supertonic could not speak: " + ex.toString())
            player.fail(request, TextToSpeech.ERROR_SYNTHESIS)
        }
    }

    // A PREVIEW (the Supertonic voices screen): the text's whole sound with one
    // voice, made on the synthesis thread and handed to `done` on the main
    // thread (null if it could not be made). Nothing stops it; it is short.
    @JvmStatic fun render(context: Context, lang: String, styleName: String, text: String, done: (ShortArray?, Int) -> Unit) {
        val ctx = context.applicationContext
        val main = Handler(Looper.getMainLooper())
        synthHandler.post {
            var rate = 44100
            val sound = try {
                val loaded = load(ctx) ?: throw IllegalStateException("not on the phone")
                rate = loaded.sampleRate
                val voice = style(ctx, styleName) ?: throw IllegalStateException("no voice style " + styleName)
                val parts = ArrayList<ShortArray>()
                for (piece in SupertonicText.pieces(SupertonicText.readable(text) { loaded.readable(it) }, lang)) {
                    val ids = idsOf(loaded, piece, lang) ?: continue
                    parts.add(pcmOf(infer(loaded, ids, voice, modelSpeedFor(1f), STEPS, null, gaussian), if (parts.isEmpty()) 0 else silenceSamples(loaded)))
                }
                val all = ShortArray(parts.sumOf { it.size })
                var at = 0
                for (p in parts) { System.arraycopy(p, 0, all, at, p.size); at += p.size }
                all
            } catch (ex: Throwable) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Supertonic preview: " + ex.toString())
                null
            }
            main.post { done(sound, rate) }
        }
    }

    // Ends every request up to `order`, at once: a running inference is told to
    // terminate, the player pauses and flushes the track.
    @JvmStatic fun stop(order: Long) {
        player.markStopped(order)
        synchronized(runLock) {
            try { if (currentRunOrder <= order) currentRun?.setTerminate(true) } catch (_: Throwable) {}
        }
        player.stop(order)
    }

    // Memory is short, or the model was deleted: it is unloaded (the next chunk
    // loads it again, if it is still on the phone).
    @JvmStatic fun trim() {
        synthHandler.post {
            model?.close()
            model = null
            styles.clear()
        }
    }

    // The service is going: nothing is left playing, nothing kept loaded.
    @JvmStatic fun release() {
        stop(Long.MAX_VALUE - 1)
        trim()
        player.release()
    }
}
