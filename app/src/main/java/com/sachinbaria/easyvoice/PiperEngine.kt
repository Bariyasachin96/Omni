package com.sachinbaria.easyvoice

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import androidx.core.content.ContextCompat
import android.media.AudioAttributes
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.os.HandlerCompat
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.nio.ShortBuffer
import java.security.MessageDigest
import java.text.Normalizer
import java.util.zip.ZipInputStream
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.ByteString.Companion.toByteString
import okio.Path.Companion.toOkioPath
import org.json.JSONObject
import org.tukaani.xz.XZInputStream

// eSpeak NG, which turns text into the phonemes a Piper voice reads
// (app/src/main/cpp/piper_bridge.c). Loaded the first time a Piper voice speaks.
object PiperNative {
    init { System.loadLibrary("easyvoicepiper") }
    @JvmStatic external fun espeakInit(dir: ByteArray): Int
    @JvmStatic external fun espeakVoice(name: ByteArray): Int
    // eSpeak NG reads the language files when it first needs its voice list and
    // then keeps that list for the life of the process. This reads the data
    // directory again, which is what makes a language installed on the phone
    // AFTER eSpeak NG started speakable without a restart (2026-12-22):
    // espeak_SetVoiceByName only looks for <data>/voices/<name> and
    // <data>/lang/<name> as files, and nearly every language lives in a group
    // subdirectory of lang/, so the cached list is the only route to it.
    // 0 on success, -3 when eSpeak NG is not started.
    @JvmStatic external fun espeakReload(): Int
    @JvmStatic external fun espeakPhonemes(text: ByteArray): ByteArray?
    // One dictionary compiled from its sources in `dir` (ends with the separator)
    // into the data directory espeakInit named: 0 on success
    // (PiperEngine.ensureLanguage). -1, -3, -4 and -5 are the bridge's own codes,
    // named in piper_bridge.c: -5 alone means the compile itself refused, and the
    // two below say what it refused with.
    @JvmStatic external fun espeakCompile(dir: ByteArray, name: ByteArray): Int
    // The espeak_ng_STATUS behind the last -5, and eSpeak NG's own sentence for it
    // with the file its error context named when it named one ("" when it filled
    // none). Read straight after a non-zero espeakCompile; both are empty/0 after a
    // compile that succeeded.
    @JvmStatic external fun espeakCompileStatus(): Int
    @JvmStatic external fun espeakCompileMessage(): ByteArray?
}

// ==========================================================================
//  A PIPER VOICE SPEAKING (owner, 2026-11-25: "inbuild hi Rakhna Hai"): the text
//  becomes IPA phonemes through eSpeak NG, the phonemes become the model's ids, the
//  ONNX model makes the sound, and the sound is played here by the in-app player
//  whose end is an EVENT (the track's marker), never a clock. Two threads: one makes
//  the sound and loads voices, one plays it and receives the marker.
//  STOP IS BY ORDER: every request carries the utterance's order, and stop(order)
//  ends every request up to it while a newer utterance's is left alone.
//  ONE SPEAK PIPELINE (owner, 2026-12-08): the next chunk is handed over while this
//  one is still heard, as an engine's next chunk is handed with QUEUE_ADD - made at
//  once, in order, and held by the player until the service lets it play.
//  Piper's own five steps, the one place this departs from it, what is deliberately
//  not taken from it: CODE_NOTES, "a Piper voice speaking".
// ==========================================================================
object PiperEngine {
    class Request(
        val key: String,
        val text: String,
        val rate: Float,
        override val pitch: Float,
        override val volume: Float,
        override val attributes: AudioAttributes,
        override val order: Long,
        override val id: String,
        override val listener: UtteranceProgressListener,
        // The speaker of a voice with several (PiperVoices.speakerOf); -1: the
        // voice's own default.
        val speaker: Long = -1L,
        // Queued ahead by the speak pipeline (owner, 2026-12-08: one speak
        // system): made now, heard when the service lets it (startHeld).
        held: Boolean = false,
        // THE SOUND GOES HERE INSTEAD OF THE PLAYER (owner, 2026-12-22: "jo Piper
        // direct player mein baj raha hai ... wo direct service ke through hona
        // chahiye ... player mein latency aati hai"). Called on this thread with
        // 16-bit mono PCM and the voice's own rate; false means the other end
        // cannot take it (stopped, or the callback refused) and the request ends
        // there. null: the in-app player plays it, as before.
        val sink: ((ShortArray, Int) -> Boolean)? = null
    ) : InAppPlayer.Item {
        // Piper makes the whole rate itself (length_scale).
        override val speed: Float get() = 1f
        @Volatile private var mayPlay = !held
        override val released: Boolean get() = mayPlay
        @Volatile private var takenBack = false
        override val cancelled: Boolean get() = takenBack
        internal fun letPlay() { mayPlay = true }
        internal fun takeBack() { takenBack = true }
    }

    // A voice's configuration: its .onnx.json.
    private class Config(json: JSONObject) {
        val sampleRate: Int = json.getJSONObject("audio").getInt("sample_rate")
        val numSpeakers: Int = json.optInt("num_speakers", 1)
        val espeakVoice: String = json.optJSONObject("espeak")?.optString("voice", "") ?: ""
        val phonemeType: String = PiperVoices.phonemeType(json)
        private val inference: JSONObject? = json.optJSONObject("inference")
        val noiseScale: Float = (inference?.optDouble("noise_scale", 0.667) ?: 0.667).toFloat()
        val lengthScale: Float = (inference?.optDouble("length_scale", 1.0) ?: 1.0).toFloat()
        val noiseW: Float = (inference?.optDouble("noise_w", 0.8) ?: 0.8).toFloat()
        val defaultSpeaker: Long = json.optLong("default_speaker_id", 0L)
        val idMap: Map<String, IntArray> = HashMap<String, IntArray>().also { map ->
            val ids = json.optJSONObject("phoneme_id_map")
            if (ids != null) {
                val keys = ids.keys()
                while (keys.hasNext()) {
                    val phoneme = keys.next()
                    val array = ids.optJSONArray(phoneme) ?: continue
                    map[phoneme] = IntArray(array.length()) { array.getInt(it) }
                }
            }
        }
        val vowelClusters: Set<List<String>> = HashSet<List<String>>().also { set ->
            val clusters = json.optJSONArray("vowel_clusters")
            if (clusters != null) for (i in 0 until clusters.length()) {
                val one = clusters.optJSONArray(i) ?: continue
                set.add(List(one.length()) { one.getString(it) })
            }
        }
        val maxCluster: Int = vowelClusters.maxOfOrNull { it.size } ?: 0
        // Sound samples per latent frame (libpiper's DEFAULT_HOP_LENGTH when the
        // config does not say).
        val hopLength: Int = json.optInt("hop_length", 256).coerceAtLeast(1)
    }

    // A voice in memory: the whole model (`session`), or the two halves a split
    // voice streams with (`encoder`, `decoder`; PiperSplit).
    private class Loaded(val key: String, val config: Config, val session: OrtSession?,
                         val encoder: OrtSession? = null, val decoder: OrtSession? = null, split: PiperVoices.SplitInfo? = null,
                         // The decoder keeps its working memory between runs (every
                         // split voice's: sessionOptions), given back at a request's end.
                         val decoderKeepsMemory: Boolean = false) {
        val float16: Boolean = split?.float16 ?: false
        // The loudest raw sound this voice has made: a streamed chunk is scaled
        // by it (STREAMED SOUND'S LEVEL, below). Starts from the split check's.
        var peak: Float = split?.peak ?: 0f
        // THE SLOWEST THIS VOICE'S DECODER HAS BEEN MEASURED, seconds a latent frame, across every
        // request since it was loaded: the first chunk is sized from it (StreamClock.firstFrames).
        // Zero until one chunk has been decoded, and the first chunk is libpiper's until then.
        var secondsPerFrame: Double = 0.0
        fun close() {
            for (s in listOf(session, encoder, decoder)) try { s?.close() } catch (_: Throwable) {}
        }
    }

    // ----- threads ------------------------------------------------------------

    private val synthHandler: Handler by lazy {
        HandlerCompat.createAsync(HandlerThread("EasyVoicePiper", Process.THREAD_PRIORITY_AUDIO).also { it.start() }.looper)
    }
    // The sound is played, and its stop order kept, by the in-app player
    // (InAppPlayer.kt), on its own thread.
    private val player = InAppPlayer("EasyVoicePiperPlay")

    // THE STAGES OF ONE REQUEST, MEASURED WHERE THEY HAPPEN (2026-12-27). The latency lane could say, from a desktop,
    // that the decoder is most of what the producer does; it could not say what the producer costs on HIS phone, and
    // the two levers it has (a faster execution provider, fewer chunk boundaries) cannot be chosen between without
    // that. So every stage a request already passes is recorded: the voice's load, the phonemes, the chunker's pieces,
    // the encoder, the first chunk, every later chunk's decode, how many latent frames of context those re-decoded,
    // and the hand-off to the player. Every number is a nanoTime pair the engine already takes; nothing new is timed
    // on the path, no flag chooses a different program, and a shipped build fills the record exactly as a measured one
    // does. Read it after the utterance's end (TtsLatencyTest writes it into its report): it is the LAST request's.
    class Stages {
        @Volatile var order = Long.MIN_VALUE
        @Volatile var loadNs = 0L
        @Volatile var phonemesNs = 0L
        @Volatile var pieces = 0
        @Volatile var encoderNs = 0L
        @Volatile var firstChunkNs = 0L
        @Volatile var decodeNs = 0L
        @Volatile var deliverNs = 0L
        @Volatile var chunks = 0
        @Volatile var ownFrames = 0
        @Volatile var contextFrames = 0
        // The voice's slowest measured decoder, milliseconds a latent frame, as the first chunk's sizing sees it:
        // the one number that says whether this phone's decoder is at a fifth of real time or at three quarters of
        // it, and therefore whether its chunk boundaries or its kernels are the thing to change.
        @Volatile var frameMs = 0.0
    }
    @Volatile private var stages = Stages()

    // The last request's stages. One request at a time is what a measurement reads, and a
    // screen reader's utterances are ordered: the record says which order it belongs to.
    @JvmStatic fun lastStages(): Stages = stages

    // Everything up to this order is stopped.
    private fun stopped(order: Long) = player.stopped(order)
    // A request stopped with its utterance, or taken back alone (cancel).
    private fun dead(request: Request) = stopped(request.order) || request.cancelled

    // ----- the voices in memory (synthesis thread only) --------------------

    // The voices kept loaded, most recently used first (a model is 20 to 140 MB
    // in memory). SIX when all are split, three when one is whole (owner,
    // 2026-12-02: "hamare pass already Ram jyada hi hai ... Sabhi Ke Pass 4GB ki
    // to Ram already hoti hi hai" -- it was three and two): a split voice
    // speaking needs far less on top than a whole one (measured,
    // hi_IN-rohan-medium, x86, a swipe's labels and sentences: whole model
    // +167 MB while speaking, split +31 MB). Loading one costs 0.3 to 1.1 s
    // (measured, x86, the same voice: 308-326 ms, 1,148 ms with the file not yet
    // in the page cache; a phone is slower), so every language set up on an
    // in-app voice, and the voice or two tried with Voice setup's Test, stay
    // loaded and moving between them loads nothing. Android's memory trim
    // still unloads them all (trim).
    const val KEEP_LOADED = 6
    private val loaded = ArrayList<Loaded>(KEEP_LOADED)
    private fun keepLoaded(): Int = if (loaded.all { it.decoder != null }) KEEP_LOADED else 3
    @Volatile private var env: OrtEnvironment? = null
    @Volatile private var espeakReady = false
    // The pinyin voices' phrase dictionary, read from the APK once (Pinyin.kt).
    @Volatile private var zhPhrases: Pinyin.Phrases? = null
    private var espeakVoiceSet: String? = null
    // The inference running now, so stop can end it. Set, used and closed under
    // runLock: a terminate sent to options already closed would reach freed
    // native memory.
    private val runLock = Any()
    private var currentRun: OrtSession.RunOptions? = null
    private var currentRunOrder = Long.MIN_VALUE
    private var currentRunRequest: Request? = null

    private fun environment(): OrtEnvironment {
        env?.let { return it }
        val made = OrtEnvironment.getEnvironment()
        // ONNX Runtime's telemetry off (its Android provider is removed from the
        // manifest as well): nothing about the voices leaves the phone.
        try { made.setTelemetry(false) } catch (_: Throwable) {}
        env = made
        return made
    }

    // ONNX Runtime's options for a voice's model(s).
    //  - No arena and no memory pattern: a voice's inputs change length with every text, and an arena keeps the
    //    largest one's memory for the life of the process - this process, which the screen reader needs. EXCEPT A
    //    SPLIT VOICE'S DECODER (`keepWorkingMemory`), whose working memory is kept for one request and given back at
    //    its end: 13% less per chunk and no page faults, +86-94 MB while speaking against +32-52, not an arena's
    //    memory for good. The ENCODER keeps the old way; measured, it gains nothing.
    //  - No spinning: after a run ONNX Runtime's threads otherwise busy-wait, and a split voice's two models each
    //    have their own - the decoder's first chunk waited for the encoder's spinning threads (43 ms against 15).
    //    On a phone it also spends battery for nothing.
    // The owner's words, every figure and the file-versus-RAM test: CODE_NOTES, "ONNX Runtime's options".
    // THE RUNTIME THAT IS RUNNING, in the shape PiperVoices.opensWith already keys its answer by: an artefact one
    // ONNX Runtime serialised is only read by the runtime that wrote it (see writeEncoderOrt).
    private fun runtimeId(): String = environment().version + " " + BuildConfig.VERSION_CODE

    // `optimizedModelPath`: ask ONNX Runtime to serialise the graph it optimised into that file (ORT's own format),
    // which is what makes the next session open skip the optimisation pass. Nothing else about the session changes.
    private fun sessionOptions(threads: Int, keepWorkingMemory: Boolean = false, optimizedModelPath: String? = null): OrtSession.SessionOptions {
        val options = OrtSession.SessionOptions()
        try {
            options.setIntraOpNumThreads(threads)
            options.setInterOpNumThreads(1)
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            options.setCPUArenaAllocator(keepWorkingMemory)
            options.setMemoryPatternOptimization(false)
            options.addConfigEntry("session.intra_op.allow_spinning", "0")
            options.addConfigEntry("session.inter_op.allow_spinning", "0")
            if (optimizedModelPath != null) {
                options.setOptimizedModelFilePath(optimizedModelPath)
                options.addConfigEntry("session.save_model_format", "ORT")
            }
        } catch (ex: Throwable) { options.close(); throw ex }
        return options
    }
    private fun speakingThreads(): Int = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)

    private fun createSession(file: java.io.File, threads: Int, keepWorkingMemory: Boolean = false, optimizedModelPath: String? = null): OrtSession {
        val options = sessionOptions(threads, keepWorkingMemory, optimizedModelPath)
        try { return environment().createSession(file.absolutePath, options) } finally { options.close() }
    }

    // A MODEL THIS RUNTIME CANNOT OPEN (2026-12-10). Opens the model the way a
    // voice is loaded to speak (the same session options, ORT_ENABLE_ALL) and
    // closes it again; answers true only when ONNX Runtime refuses the MODEL
    // itself: an invalid graph (the fp16 copy of fa_IR-haaniye-low in
    // IhorShevchuk's collection ran CumSum on float16 while declaring opset 13,
    // whose CumSum takes no float16 -- a defect in the file's declaration, since
    // corrected to opset 14, not a property of the voice: docs/INVARIANTS.md 53),
    // an operator it has no kernel for, or a file that is not a model. Anything else -- memory, a thread -- is no verdict on the voice, and
    // answers false. A download asks it before the voice is installed
    // (PiperVoices.download), and a voice already on the phone is asked once
    // (prepare), so a voice that can never speak is never listed as one that can.
    @JvmStatic fun cannotOpen(model: java.io.File): Boolean = opens(model) == false

    // The answer behind cannotOpen: true opened, false refused, null no verdict
    // (memory, a thread, anything that says nothing about the model).
    private fun opens(model: java.io.File): Boolean? {
        return try {
            createSession(model, 1).close()
            true
        } catch (ex: ai.onnxruntime.OrtException) {
            val refused = ex.code == ai.onnxruntime.OrtException.OrtErrorCode.ORT_INVALID_GRAPH ||
                ex.code == ai.onnxruntime.OrtException.OrtErrorCode.ORT_NOT_IMPLEMENTED ||
                ex.code == ai.onnxruntime.OrtException.OrtErrorCode.ORT_INVALID_PROTOBUF ||
                ex.code == ai.onnxruntime.OrtException.OrtErrorCode.ORT_NO_MODEL
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "ONNX Runtime " + (if (refused) "cannot open " else "did not open ") +
                model.name + ": " + ex.code + " " + ex.message)
            if (refused) false else null
        } catch (ex: Throwable) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "ONNX Runtime did not open " + model.name + ": " + ex.toString())
            null
        }
    }

    // Split thread: a voice on the phone that reads whole (its split failed) and
    // was downloaded before downloads asked whether ONNX Runtime can open it.
    // Asked once per build of the app (PiperVoices.opensWith, keyed by ONNX
    // Runtime's version and the build number, so a build that brings another
    // ONNX Runtime -- the official package or the smaller one -- asks again): opening a whole
    // model is tens of megabytes and up to a second, which must not come back at
    // every start of the process a screen reader depends on, and must not sit on
    // the thread speech waits on. A voice ONNX Runtime refuses can never speak:
    // it is removed, and a language set up on it moves as for any voice taken off
    // the phone (PiperVoices.delete -> the next scan, EngineFinder.repointUninstalled).
    private fun checkOpens(ctx: Context, key: String) {
        try {
            val model = PiperVoices.modelFile(ctx, key)
            val runtime = environment().version + " " + BuildConfig.VERSION_CODE
            if (!model.isFile || PiperVoices.opensWith(ctx, key, runtime)) return
            when (opens(model)) {
                false -> {
                    EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper voice " + key + " cannot be opened by ONNX Runtime " + runtime + " -- removing it")
                    PiperVoices.delete(ctx, key)
                }
                true -> PiperVoices.markOpens(ctx, key, runtime)
                null -> {}
            }
        } catch (ex: Throwable) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper open check " + key + ": " + ex.toString())
        }
    }

    // A voice's configuration, or null when it cannot be spoken here.
    private fun configOf(ctx: Context, key: String): Config? {
        val configFile = PiperVoices.configFile(ctx, key)
        if (!configFile.isFile) return null
        val config = Config(JSONObject(configFile.readText()))
        if (config.idMap.isEmpty() || !PiperVoices.spokenPhonemeType(config.phonemeType)) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper voice " + key + " cannot be spoken here (" + config.phonemeType + ")")
            return null
        }
        return config
    }

    private fun load(ctx: Context, key: String): Loaded? {
        val index = loaded.indexOfFirst { it.key == key }
        if (index >= 0) {
            val hit = loaded.removeAt(index)
            loaded.add(0, hit)
            return hit
        }
        val config = configOf(ctx, key) ?: return null
        val started = android.os.SystemClock.uptimeMillis()
        val split = PiperVoices.splitInfo(ctx, key)
        val made = if (split != null) {
            // THE TWO HALVES ARE TWO INDEPENDENT MODELS, SO THEY ARE OPENED TOGETHER
            // (2026-12-23, measured). A cold first word was 475 ms on API 30 and 752 ms
            // on API 34, and 87% of it was this load - while everything the synthesiser
            // does warm is 40-150 ms. The encoder and the decoder share nothing at open
            // time: each reads its own file, parses its own graph and registers its own
            // kernels. Opened one after the other that work is added; opened together it
            // overlaps, and the load costs the longer of the two instead of both. Nothing
            // about the sessions themselves changes: same files, same options, same
            // threads, and either failing closes the other and throws as before.
            // THE ENCODER FROM ITS PRE-OPTIMISED COPY WHEN THIS RUNTIME WROTE ONE (writeEncoderOrt): same graph, same
            // sound (bit-identical latents), 85-89 ms less to open. A copy another runtime wrote, or none, is the .onnx.
            val encoderFile = PiperVoices.encoderSessionFile(ctx, key, runtimeId())
            if (encoderFile == PiperVoices.encoderOrtFile(ctx, key)) ortOwner = key
            val decoderFile = PiperVoices.decoderFile(ctx, key)
            val enc = arrayOfNulls<OrtSession>(1)
            val dec = arrayOfNulls<OrtSession>(1)
            // THE TWO HALVES ARE STILL OPENED TOGETHER; THE FUTURES CARRY THE FAILURE AND THE WAIT
            // (2026-12-24). Same two loads in parallel, same files, same options, same threads.
            // Two things change, and both are about what happens when one of them fails or the
            // caller is interrupted: the failure is the future's instead of a Throwable cell under
            // a lock, and the wait is join(), which is not interruptible. The old join() was: an
            // interrupt threw out of here with one session already made and nobody left to close
            // it, and a session is 20-140 MB resident. Now the load finishes and is handed back,
            // and the caller's own isStopped / dead(request) checks are what stop the utterance,
            // exactly as before. tools/verify/pipersplitload drives this block with a fake
            // createSession: both succeed, either one fails, both fail, and an interrupt.
            val halvesStartNs = System.nanoTime()
            val pool = java.util.concurrent.Executors.newFixedThreadPool(2) { r ->
                Thread(r, "EasyVoicePiperLoad").apply { isDaemon = true }
            }
            val encFuture = java.util.concurrent.CompletableFuture.supplyAsync(
                { createSession(encoderFile, speakingThreads()) }, pool)
            val decFuture = java.util.concurrent.CompletableFuture.supplyAsync(
                { createSession(decoderFile, speakingThreads(), keepWorkingMemory = true) }, pool)
            var problem: Throwable? = null
            try { enc[0] = encFuture.join() } catch (ex: java.util.concurrent.CompletionException) { problem = ex.cause ?: ex }
            try { dec[0] = decFuture.join() } catch (ex: java.util.concurrent.CompletionException) { if (problem == null) problem = ex.cause ?: ex }
            pool.shutdown()
            if (problem != null) {
                try { enc[0]?.close() } catch (_: Throwable) {}
                try { dec[0]?.close() } catch (_: Throwable) {}
                throw problem
            }
            // THE TWO HALVES OPENED TOGETHER, AND WHAT IT COST (owner, 2026-12-23). One number,
            // measured here: the two sessions are opened on two threads, and the line says how
            // long the pair took. Per-half times are not reported because nothing times them -
            // a number nobody measured is worse than no number.
            EasyVoiceLogger.info(EasyVoiceLogger.TAG,
                "piper load " + key + ": both halves opened in " +
                    ((System.nanoTime() - halvesStartNs) / 1_000_000L) + " ms")
            Loaded(key, config, null, enc[0], dec[0], split, decoderKeepsMemory = true)
        } else {
            val model = PiperVoices.modelFile(ctx, key)
            if (!model.isFile) return null
            Loaded(key, config, createSession(model, speakingThreads()))
        }
        loaded.add(0, made)
        // A HELD VOICE IS NEVER THE ONE EVICTED (see hold): the list's last non-held
        // voice goes instead, and when every loaded voice is held nothing does.
        while (loaded.size > keepLoaded()) {
            val victim = loaded.indexOfLast { !isHeld(it.key) }
            if (victim < 0) break
            loaded.removeAt(victim).close()
        }
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Piper voice " + key + (if (split != null) " (streamed)" else "") + " loaded in " + (android.os.SystemClock.uptimeMillis() - started) + " ms" }
        if (split == null) scheduleSplit(ctx, key, config)
        return made
    }

    // ----- the encoder's pre-optimised copy (ORT's own format) ----------------

    // THE COPY IS BUDGETED TO ONE VOICE (2026-12-28). ONNX Runtime's own format costs 57.1 MB for a 28.6 MB fp16
    // encoder -- it writes the weights as float32, at ALL and at EXTENDED alike, so the size is not a level's doing
    // and cannot be compressed away -- and a phone that holds ten voices must not pay that ten times (286 MB -> 857
    // MB is the trade that was refused). So exactly ONE voice has a copy, the voice spoken most recently, and it
    // moves only when another voice is spoken in a process where the current owner was NOT -- which is what keeps a
    // mixed-language reader from rewriting 57 MB every time the language changes under it.
    private val spokenThisProcess: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet<String>())
    @Volatile private var ortOwner: String? = null
    // ONE ATTEMPT PER VOICE PER PROCESS, AND NEVER WHILE SOMETHING IS WAITING TO SPEAK (2026-12-28, from a run that
    // measured the cost of forgetting both). A copy written right after an utterance collides with the next one: the
    // write is a full session open (~400 ms) plus 57 MB, and on a phone that is the synthesis thread's own CPU. The
    // run of 52221535838 read cold load 2054.6 ms and warm medians 64.9 / 130.5 / 185.7 against 444.1 and 47.6 / 83.4
    // / 116.3 - because every utterance re-posted an attempt that the next utterance then raced. So: attempted once,
    // three seconds after a voice has spoken, re-posted while speech is waiting, never retried after a failure.
    private val ortTried: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet<String>())
    // WHAT THE ATTEMPT DECIDED, FOR THE REPORT AND NOT ONLY FOR LOGCAT (2026-12-28). A run came back with
    // `encoderOrtBytes` 0 and every silent exit of the writer looked the same from the outside: an early return on a
    // missing file, a budget refusal, and a swallowed exception are one 0 in an artefact and one line in a logcat the
    // harness does not capture. So each exit names itself here, `lastOrtNote()` hands it to the report, and the next
    // run says which one it was instead of leaving it to be guessed.
    @Volatile private var ortNote = "not attempted"
    @JvmStatic fun lastOrtNote(): String = ortNote
    private fun noteOrt(note: String) { ortNote = note }

    // WHEN A VOICE THAT HAS ALREADY SPOKEN GETS ITS COPY, IF IT WAS SPLIT BEFORE THIS EXISTED: once per process,
    // three seconds after the utterance, and not at all while anything is waiting to speak - the attempt is put back
    // two seconds at a time until the engine is idle. A failed attempt is not retried in this process.
    private fun scheduleEncoderOrt(ctx: Context, key: String) {
        if (!ortTried.add(key)) return
        val attempt = object : Runnable {
            override fun run() {
                if (speaksWaiting.get() > 0) { splitThread.postDelayed(this, 2000); return }
                // THE WRITE'S OWN LINE IS NOT OVERWRITTEN BY A LATER NO-OP (2026-12-28). The split-time write runs
                // first and this check runs three seconds after the first utterance; when both fire, the second used
                // to replace "written, 54 MB, loaded from its final name in N ms" with "already current", so the run
                // that finally had a copy could not say what writing it cost (run 52326357108: 56,987,856 bytes and
                // the note "already current"). A note that already describes a write for this key stands.
                if (PiperVoices.encoderOrtIsCurrent(ctx, key, runtimeId())) {
                    if (!ortNote.startsWith(key + ": written")) noteOrt(key + ": already current")
                    return
                }
                writeEncoderOrt(ctx, key)
            }
        }
        splitThread.postDelayed(attempt, 3000)
    }

    // ONE OFF PER VOICE, ON THE SPLIT THREAD: serialise the encoder's optimised graph, prove the file opens from
    // where it will live, and only then stamp it (PiperVoices.encoderOrtFile). A failure writes nothing, says why,
    // and leaves the voice on its .onnx -- so the only states are "no copy" and "a copy this runtime has opened".
    // The .onnx is KEPT: it is the fallback if a later runtime refuses the copy, and it costs nothing at speak time.
    private fun writeEncoderOrt(ctx: Context, key: String): Boolean {
        val source = PiperVoices.encoderFile(ctx, key)
        val target = PiperVoices.encoderOrtFile(ctx, key)
        val part = PiperVoices.encoderOrtPartFile(ctx, key)
        if (!source.isFile) { noteOrt(key + ": no encoder .onnx to serialise"); EasyVoiceLogger.info(EasyVoiceLogger.TAG, "piper " + ortNote) ; return false }
        // THE ONE-COPY BUDGET: another voice's copy goes only if that voice has not been spoken in this process.
        val owner = ortOwner ?: PiperVoices.encoderOrtOwner(ctx, runtimeId())
        if (owner != null && owner != key) {
            if (spokenThisProcess.contains(owner)) {
                noteOrt(key + ": budget held by " + owner + ", which has spoken this process")
                EasyVoiceLogger.info(EasyVoiceLogger.TAG, "piper " + ortNote)
                return false
            }
            PiperVoices.encoderOrtFile(ctx, owner).delete()
            PiperVoices.forgetEncoderOrt(ctx, owner)
        }
        val started = android.os.SystemClock.uptimeMillis()
        // WHICH STEP, NOT JUST THAT IT FAILED: each step names itself, and the outer catch keeps that name instead of
        // overwriting it with a bare "failed" (run 52228695265 cost an emulator run to learn nothing but the exception).
        var step = "write"
        return try {
            part.delete()
            createSession(source, 2, optimizedModelPath = part.absolutePath).close()
            if (!part.isFile || part.length() == 0L) throw IOException("no .ort was written")
            step = "move"
            okio.FileSystem.SYSTEM.atomicMove(part.toOkioPath(), target.toOkioPath())
            // THE FILE THAT IS PROVED IS THE FILE THAT WILL BE OPENED: the check loads it from its final name, because
            // that is the name load() hands ONNX Runtime, and the parser is chosen by the name.
            step = "verify"
            createSession(target, 2).close()
            PiperVoices.markEncoderOrt(ctx, key, runtimeId())
            ortOwner = key
            noteOrt(key + ": written, " + (target.length() / 1048576L) + " MB, loaded from its final name in " +
                (android.os.SystemClock.uptimeMillis() - started) + " ms")
            EasyVoiceLogger.info(EasyVoiceLogger.TAG,
                "piper " + key + ": encoder .ort written in " + (android.os.SystemClock.uptimeMillis() - started) +
                    " ms, " + (target.length() / 1048576L) + " MB beside the " + (source.length() / 1048576L) + " MB .onnx")
            true
        } catch (ex: Throwable) {
            part.delete()
            if (step == "verify") target.delete()
            noteOrt(key + ": " + step + " failed, " + ex.toString())
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "piper " + key + ": no encoder .ort (" + step + " failed), reading the .onnx: " + ex.toString())
            false
        }
    }

    // ----- splitting a voice for streaming (PiperSplit) ----------------------

    // The split runs on its own thread, the voice meanwhile reading whole. Once
    // per voice per process: a voice that cannot be split stays whole.
    private val splitThread: Handler by lazy {
        HandlerCompat.createAsync(HandlerThread("EasyVoicePiperSplit", Process.THREAD_PRIORITY_BACKGROUND).also { it.start() }.looper)
    }
    private val splitTried = HashSet<String>()

    // Synthesis thread: the text the split is checked with -- Piper's own test
    // sentence for the voice's language, else the language's own name --
    // turned into ids here, where eSpeak NG lives.
    private fun scheduleSplit(ctx: Context, key: String, config: Config) {
        if (PiperVoices.splitFailed(ctx, key) || !splitTried.add(key)) return
        val ids = try {
            pieces(config, phonemize(ctx, config, PiperVoices.calibrationText(ctx, key), key)).firstOrNull()
        } catch (ex: Throwable) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper split " + key + ": " + ex.toString())
            null
        } ?: return
        splitThread.post { splitVoice(ctx, key, config, ids) }
    }

    // Split thread: the cut, then the check that it changes nothing -- with no
    // noise (noise_scale and noise_w 0, so every run is the same) the whole
    // model's sound, the split's sound decoded at once, and the split's sound
    // decoded in chunks as it will be spoken, must agree. Only then is the whole
    // model replaced by the two halves (its file deleted: the halves are the
    // same weights again). The whole model's loudest sample here is where the
    // voice's level starts (STREAMED SOUND'S LEVEL).
    private fun splitVoice(ctx: Context, key: String, config: Config, ids: LongArray) {
        val model = PiperVoices.modelFile(ctx, key)
        val encoderFile = PiperVoices.encoderFile(ctx, key)
        val decoderFile = PiperVoices.decoderFile(ctx, key)
        val started = android.os.SystemClock.uptimeMillis()
        try {
            if (!model.isFile) return
            val result = PiperSplit.split(model, encoderFile, decoderFile)
            val scales = floatArrayOf(0f, config.lengthScale, 0f)
            val whole = createSession(model, 2).use { session ->
                Tensors().use { made -> session.run(inputsFor(config, ids, scales, made)).use { out -> floatsOf(out) } }
            }
            val peak = whole.maxOfOrNull { kotlin.math.abs(it) } ?: 0f
            val (atOnce, inChunks) = createSession(encoderFile, 2).use { encoder ->
                createSession(decoderFile, 2).use { decoder ->
                    val z = Tensors().use { made -> encoder.run(inputsFor(config, ids, scales, made)).use { out -> Latent.of(out, result.float16) } }
                    val atOnce = decodeRange(decoder, config, z, 0, z.frames, null)
                    val chunks = ArrayList<FloatArray>()
                    var pos = 0
                    var size = STREAM_FIRST_CHUNK_FRAMES
                    while (pos < z.frames) {
                        val end = minOf(z.frames, pos + size)
                        chunks.add(decodeChunk(decoder, config, z, pos, end, null))
                        pos = end
                        size = (size * 2).coerceAtMost(STREAM_MAX_CHUNK_FRAMES)
                    }
                    atOnce to chunks.flatMap { it.asIterable() }.toFloatArray()
                }
            }
            val tolerance = 1e-3f * maxOf(peak, 1e-3f)
            if (atOnce.size != whole.size || inChunks.size != whole.size) throw IllegalStateException("lengths " + whole.size + " / " + atOnce.size + " / " + inChunks.size)
            var worst = 0f
            for (i in whole.indices) worst = maxOf(worst, kotlin.math.abs(whole[i] - atOnce[i]), kotlin.math.abs(atOnce[i] - inChunks[i]))
            if (worst > tolerance) throw IllegalStateException("split sound differs by " + worst)
            // THE COPY IS MADE WHERE THE HALVES ARE MADE, BEFORE split.json SAYS THE SPLIT IS DONE (2026-12-28). This
            // is the quiet moment - a download or a split, not an utterance - and writing it before the marker means
            // the first utterance after a split cannot race it: whatever waits for split.json (the latency harness
            // does) waits for the copy too. A voice split and never used can still take the copy from another voice;
            // that is a download the owner asked for, and the alternative was paying for the copy on the utterance
            // path, which cost 1.6 s (run 52221535838).
            writeEncoderOrt(ctx, key)
            PiperVoices.writeSplitInfo(ctx, key, PiperVoices.SplitInfo(peak, result.float16))
            model.delete()
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Piper voice " + key + " split for streaming in " + (android.os.SystemClock.uptimeMillis() - started) + " ms (largest difference " + worst + ")" }
            // A HELD VOICE STAYS HELD ACROSS ITS SPLIT (2026-12-23). Holding a voice that has
            // not been split yet holds the WHOLE model, and this step used to close it and
            // leave the next chunk to load the halves -- so a voice the engine had just
            // reported as held was loaded again on the first request that used it (measured:
            // held-second, loaded@306 on the request path, 361 ms of it a load that should not
            // have happened). A held voice is re-loaded here as its halves, on the synthesis
            // thread, with the whole one closed first, so no request can run between the two
            // and the voice is held continuously in the form the requests will use. A voice
            // nobody holds keeps the old behaviour: the whole model goes and the next chunk
            // loads the halves.
            synthHandler.post {
                val index = loaded.indexOfFirst { it.key == key && it.session != null }
                if (index >= 0) {
                    val wasHeld = isHeld(key)
                    loaded.removeAt(index).close()
                    if (wasHeld) {
                        try {
                            load(ctx, key)
                        } catch (ex: Throwable) {
                            EasyVoiceLogger.error(EasyVoiceLogger.TAG,
                                "Piper hold " + key + " after its split: " + ex.toString())
                        }
                    }
                }
            }
        } catch (ex: Throwable) {
            // The split itself failed, so the writer was never reached: the note says so, because from the report's
            // 0 bytes that case and a failed write look identical.
            noteOrt(key + ": split failed, " + ex.toString())
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper voice " + key + " cannot stream, it reads whole: " + ex.toString())
            encoderFile.delete()
            decoderFile.delete()
            PiperVoices.splitInfoFile(ctx, key).delete()
            if (model.isFile) PiperVoices.markSplitFailed(ctx, key)
        }
    }

    // eSPEAK NG'S DATA, IN TWO PARTS (owner, 2026-12-22: "नहीं नहीं नहीं, डेटा हमें ऐप में
    // नहीं रखना है"). The tables EVERY language shares ship in the APK
    // (assets/piper/espeak-ng-core.zip.xz, written by tools/ci/espeak-data.py): phondata,
    // phontab, phonindex, intonations, plus the voice variants. phondata-manifest is not
    // there: only eSpeak's own phoneme compile reads it, and a phone compiles dictionaries.
    // They are eSpeak NG's own build products, not files in its repository, and eSpeak
    // cannot start without them -- the one part that genuinely cannot leave the APK.
    // What a LANGUAGE needs -- its language file and its dictionary's sources -- is
    // downloaded when a voice of that language is downloaded (ensureLanguage), from
    // eSpeak NG's own repository at the commit the APK was built against, each file
    // checked by the SHA-256 the build wrote into assets/piper/espeak-languages.txt.xz,
    // and the dictionary compiled on the phone by eSpeak's own compiler and checked
    // against that manifest's SHA-256 and size.
    private const val CORE_ASSET = "piper/espeak-ng-core.zip.xz"
    private const val CATALOG_ASSET = "piper/espeak-languages.txt.xz"
    private const val DATA_VERSION_ASSET = "piper/espeak-ng-data.version"
    // eSpeak NG's own repository, at the commit espeak-ng-data.version names (the one
    // Piper's build pins, so our phonemes stay Piper's phonemes).
    private const val ESPEAK_REPO = "https://raw.githubusercontent.com/espeak-ng/espeak-ng/"
    // Every language needs English's dictionary too: eSpeak switches language per clause
    // when that language's dictionary is present, so a Hindi voice reading
    // "नमस्ते, Hello how are you?" says the English words in English only while en_dict
    // is there -- without it the clause comes out empty (measured with eSpeak NG from the
    // same commit; docs/INVARIANTS.md, "the data a language needs").
    private const val SHARED_LANGUAGE = "en"
    private const val DOWNLOAD_TIMEOUT = 30_000

    private class LanguageData(val code: String, val langFile: String, val dict: String,
                               val dictSha256: String, val dictSize: Long, val sources: List<String>)
    private class FileNeed(val path: String, val sha256: String, val size: Long)

    // assets/piper/espeak-languages.txt.xz, written by the build: one L line per language
    // (its code, language file, dictionary, the dictionary's SHA-256 and size as the
    // build compiled it, its source files) and one F line per file the phone downloads
    // (its path in eSpeak NG's repository, its SHA-256 and size).
    private class Catalog(val languages: Map<String, LanguageData>, val files: Map<String, FileNeed>) {
        fun language(code: String): LanguageData? = languages[code.lowercase()]
    }

    @Volatile private var catalogLoaded: Catalog? = null

    // ONE FETCH AT A TIME, PROCESS-WIDE (2026-12-24). Two downloads of voices that share a
    // language -- and every language shares English -- write the same .part files and the same
    // dictsource entries; two fetches of one path corrupt each other's .part and one deletes
    // the other's work in its finally. That used to be serialised only because the whole setup
    // ran on eSpeak NG's single thread, and this keeps exactly that order.
    //
    // ONE lock, not one per language: this is the ordering the app has always had, it cannot
    // be coarser than the single thread was, and a per-language map would have to be built with
    // ConcurrentHashMap.computeIfAbsent (getOrPut is not atomic on a concurrent map) to buy
    // concurrency the app has never had and does not need. It is held across the fetch only:
    // the compile is already serialised by synthHandler (see awaitLanguage).
    private val installLock = Mutex()

    private fun catalog(ctx: Context): Catalog {
        catalogLoaded?.let { return it }
        val languages = HashMap<String, LanguageData>()
        val files = HashMap<String, FileNeed>()
        XZInputStream(ctx.assets.open(CATALOG_ASSET).buffered()).buffered().use { input ->
            input.bufferedReader().forEachLine { line ->
                val f = line.trim().split(' ')
                when {
                    f.size >= 7 && f[0] == "L" -> {
                        val sources = if (f[6] == "-") emptyList() else f[6].split(',')
                        languages[f[1].lowercase()] = LanguageData(f[1], f[2], f[3], f[4], f[5].toLong(), sources)
                    }
                    f.size == 4 && f[0] == "F" -> files[f[1]] = FileNeed(f[1], f[2], f[3].toLong())
                }
            }
        }
        val loaded = Catalog(languages, files)
        catalogLoaded = loaded
        return loaded
    }

    private fun espeakDir(ctx: Context): File = File(ctx.filesDir, "piper/espeak")

    // eSpeak NG's own layout: espeak_Initialize(<dir>) sets its data directory to
    // <dir>/espeak-ng-data (speech.c, "%s/espeak-ng-data"), so the tables, the
    // languages and the compiled dictionaries all live there, and the sources the
    // compiler reads are kept beside it in <dir>/dictsource.
    private fun dataDir(dir: File): File = File(dir, "espeak-ng-data")

    private fun tablesHere(dir: File): Boolean = File(dataDir(dir), "phondata").isFile &&
        File(dataDir(dir), "phontab").isFile && File(dataDir(dir), "phonindex").isFile &&
        File(dataDir(dir), "intonations").isFile

    // The tables, once per eSpeak NG version. A phone that already has them keeps them,
    // including every phone that had the whole data before this change: nothing here
    // deletes a file it did not write, so an upgrade never takes a language away from a
    // voice that already speaks. The version file is written only after the tables are
    // unpacked, so a setup that did not finish starts again.
    private fun ensureEspeak(ctx: Context): Boolean {
        if (espeakReady) return true
        val dir = espeakDir(ctx)
        val stamp = File(dir, "version")
        val wanted = ctx.assets.open(DATA_VERSION_ASSET).use { it.reader().readText().trim() }
        if (!tablesHere(dir) || !stamp.isFile || stamp.readText().trim() != wanted) {
            dir.mkdirs()
            unpackCore(ctx, dir)
            stamp.writeText(wanted)
        }
        val result = PiperNative.espeakInit(dir.absolutePath.toByteArray(Charsets.UTF_8))
        if (result != 0) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "eSpeak NG did not start: " + result)
            return false
        }
        espeakReady = true
        espeakVoiceSet = null
        return true
    }

    // The shared tables and the voice variants, written as they are (a stored zip
    // compressed whole with xz, so it is read once).
    private fun unpackCore(ctx: Context, dir: File) {
        val base = dir.canonicalPath + File.separator
        ZipInputStream(XZInputStream(ctx.assets.open(CORE_ASSET).buffered()).buffered(1 shl 16)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val out = File(dir, entry.name)
                if (!out.canonicalPath.startsWith(base)) continue
                if (entry.isDirectory) { out.mkdirs(); continue }
                out.parentFile?.mkdirs()
                out.outputStream().use { zip.copyTo(it) }
            }
        }
    }

    // A language's data, set up for a download that is finishing (PiperVoices.download) and awaited by it, so a
    // voice is marked installed only once it can speak; a Cancel ends the wait, and the setup itself finishes and
    // serves the next voice.
    // THE NETWORK IS NOT eSPEAK NG'S THREAD'S WORK (2026-12-24): the files are fetched on the IO dispatcher, and only
    // eSpeak NG's own start, reload and dictionary compile run on its thread - so a screen reader asking for a word
    // no longer waits behind a 30 s read timeout on a link that has merely gone quiet.
    // WHY THE SETUP FAILED, AS A VALUE (2026-12-24): one code per site that can fail, so a test can tell the network
    // from the app and the screen's one sentence is not the only answer. The old single `false` and what it hid:
    // CODE_NOTES, "why the setup failed".
    enum class SetupFailure {
        CATALOGUE,      // the build's own manifest: no entry for a file, no language for the voice, or it would not read
        FETCH,          // a file did not arrive: HTTP status, timeout, a short read, or no room to write it
        FETCH_BYTES,    // it arrived, and it was not the bytes the build wrote
        ESPEAK_FAULT,   // eSpeak NG itself: its tables would not start, or a call into it faulted
        COMPILE,        // its compiler returned non-zero for the dictionary
        COMPILE_BYTES,  // the dictionary compiled, and was not the one the build compiled
        // THE SOURCES WERE TAKEN BETWEEN THE FETCH AND THE COMPILE (2026-12-24). Not a failure: awaitLanguage
        // turns it into one re-fetch and one retry, which is what a cold install would have done, and only a
        // second one in the same attempt reaches the record. It exists because a language's sources can be
        // deleted by ANOTHER language's install between the moment its own fetch checked them and the moment
        // its compile is handed them - which is the ENOENT that took four runs to name.
        SOURCES_GONE,
    }

    // A failure that already knows which site it came from, so fetchLanguage and compileLanguage
    // can throw from anywhere inside and still answer with the right code.
    // THE REASON, AND THE ONE NUMBER THAT SAYS WHY (2026-12-24). A code alone says which site refused; for the
    // compiler it does not say what it refused with, and that number is the only thing in the failure that could
    // tell a reader why. `label()` is what goes on the record: the code, and the detail after it when there is
    // one - "COMPILE:8". The code stays the whole of the part before the colon, so anything that reads codes keeps
    // working, and the number is what gets read while the code is the index.
    class Setup(val code: SetupFailure, val detail: String? = null) {
        fun label(): String = if (detail == null) code.name else code.name + ":" + detail
        override fun toString(): String = label()
    }

    private class SetupReason(val code: SetupFailure, val detail: String?, message: String) : IOException(message) {
        fun setup(): Setup = Setup(code, detail)
    }

    suspend fun awaitLanguage(context: Context, espeakVoice: String): Setup? {
        val ctx = context.applicationContext
        // THE LOCK COVERS THE FETCH, NOT THE HOP (2026-12-24). Compiles are already serialised
        // by synthHandler itself, so holding a lock across the suspension buys nothing and costs
        // a lock held while a message is queued -- the shape that would stall every later install
        // if that message ever failed to come back.
        val fetched = try {
            installLock.withLock { withContext(Dispatchers.IO) { fetchLanguages(ctx, espeakVoice) } }
        } catch (ex: CancellationException) {
            // A CANCEL IS NOT A FAILURE AND IS NOT SWALLOWED HERE (2026-12-24): the download's
            // own catch already turns a cancelled job into "nothing left behind", and turning it
            // into `false` would keep it waiting for a post it no longer wants.
            throw ex
        } catch (ex: Throwable) {
            // This half reads the build's manifest before it moves a byte, so a throw here is
            // that manifest, not a file off the network.
            Setup(SetupFailure.CATALOGUE)
        }
        fetched?.let { return it }
        // ONE RE-FETCH AND ONE RETRY, BOUNDED (2026-12-24). A compile can find its sources gone because another
        // language's install deleted them between this language's fetch and this compile; the answer is what a
        // cold install does - fetch again, compile again - and never a third time. A second SOURCES_GONE returns
        // as it is, so a missing file ends as a reason rather than as a spinner.
        var attempt = 0
        while (true) {
        // `answer`, not `why`: the message body below has its own `why`, and a shadowed name is a warning,
        // which this build makes an error.
        val answer: Setup? = suspendCancellableCoroutine { waiting ->
            // ON eSPEAK'S OWN THREAD, AND IT CANNOT LEAVE WITHOUT ANSWERING (2026-12-24). This
            // lambda runs as a Handler message: a throw escaping it takes the Piper synthesis
            // thread down for the life of the process, and every Piper voice goes silent with
            // nothing on screen. So the compile is caught to a value here -- a
            // CancellationException included -- and the resume is in a finally, which is what
            // makes "answers once" true of every way out of the message.
            synthHandler.post {
                // Every site inside answers with a value; a throw out of them is a call into
                // eSpeak NG faulting, which is what this starts as.
                var why: Setup? = Setup(SetupFailure.ESPEAK_FAULT)
                try {
                    why = ensureLanguage(ctx, espeakVoice)
                } catch (ex: Throwable) {
                    why = Setup(SetupFailure.ESPEAK_FAULT)
                } finally {
                    waiting.resume(why)
                }
            }
        }
        if (answer?.code != SetupFailure.SOURCES_GONE || attempt > 0) return answer
        attempt = 1
        val again = try {
            installLock.withLock { withContext(Dispatchers.IO) { fetchLanguages(ctx, espeakVoice) } }
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: Throwable) {
            Setup(SetupFailure.CATALOGUE)
        }
        again?.let { return it }
        }
    }

    // The files the voice's language still needs, fetched. Off the synthesis thread: nothing
    // here calls into eSpeak NG, so it cannot hold up a word.
    private fun fetchLanguages(ctx: Context, espeakVoice: String): Setup? {
        val cat = catalog(ctx)
        val dir = espeakDir(ctx)
        for (language in languagesFor(cat, espeakVoice) ?: return Setup(SetupFailure.CATALOGUE)) {
            if (ready(dir, language)) continue
            fetchLanguage(ctx, dir, language, cat)?.let { return it }
        }
        return null
    }

    // The languages a voice needs: its own, and English beside it (SHARED_LANGUAGE). A voice
    // names its eSpeak voice in its config ("espeak": {"voice": "en-us"}), and every voice
    // the app lists names one eSpeak knows. A name it does not know falls back to English
    // rather than failing the download: eSpeak itself falls back to its default voice for a
    // name it cannot resolve, so that is what the voice did before this change, and it still
    // speaks.
    private fun languagesFor(cat: Catalog, espeakVoice: String): List<LanguageData>? {
        val named = espeakVoice.ifEmpty { SHARED_LANGUAGE }
        val one = cat.language(named) ?: cat.language(SHARED_LANGUAGE) ?: return null
        val wanted = ArrayList<LanguageData>(2)
        wanted.add(one)
        if (one.code.lowercase() != SHARED_LANGUAGE) cat.language(SHARED_LANGUAGE)?.let { wanted.add(it) }
        return wanted
    }

    // What is left for eSpeak NG's own thread: start it if it is not up, and compile the
    // dictionaries of the languages whose files the fetch above has put on the phone.
    private fun ensureLanguage(ctx: Context, espeakVoice: String): Setup? {
        if (!ensureEspeak(ctx)) return Setup(SetupFailure.ESPEAK_FAULT)
        val dir = espeakDir(ctx)
        val cat = catalog(ctx)
        val languages = languagesFor(cat, espeakVoice) ?: return Setup(SetupFailure.CATALOGUE)
        for (language in languages) {
            if (ready(dir, language)) continue
            compileLanguage(dir, language)?.let { return it }
        }
        // THE SOURCES GO ONCE, AFTER EVERY LANGUAGE THIS VOICE NEEDS HAS COMPILED (2026-12-26). The delete used
        // to run inside compileLanguage, per language - and a voice needs TWO languages, its own and English,
        // which for an English voice SHARE English's three dictsource files. So compiling en-US deleted the
        // files "en" was about to compile, "en" found them gone, and awaitLanguage's retry downloaded the same
        // three again: for the commonest case there is - an English voice - the app deleted what it had just
        // verified and fetched it back, and a network that dropped between the two failed the install with
        // FETCH although the first language had compiled. Deleting after the loop costs the same disk and one
        // download instead of two. A failed compile still deletes that language's own sources in its own catch,
        // which is where a retry should start from bytes the catalogue vouches for.
        for (language in languages) deleteOwnSources(dir, language)
        // The voice this phone had set may have just gained its dictionary.
        espeakVoiceSet = null
        return null
    }

    // A language is ready when its marker says the dictionary the build compiled is the
    // one on the phone: the SHA-256 is the marker's content, so a language set up once is
    // never downloaded again -- not even after the app is updated, as long as the eSpeak
    // NG version has not changed.
    private fun ready(dir: File, one: LanguageData): Boolean {
        val marker = File(dir, "lang-" + one.code + ".ready")
        if (!marker.isFile || marker.readText().trim() != one.dictSha256) return false
        if (one.dict == "-") return true
        return File(dataDir(dir), one.dict + "_dict").length() == one.dictSize
    }

    // A LANGUAGE'S FILES, AND ONLY ITS FILES (2026-12-24): the language file and the
    // dictionary's sources, each checked against the SHA-256 and size the build wrote. A file
    // already on the phone with those bytes is not fetched again. This is the half that talks
    // to the network, so it is the half that runs off eSpeak NG's thread.
    private fun fetchLanguage(ctx: Context, dir: File, one: LanguageData, cat: Catalog): Setup? {
        val version = ctx.assets.open(DATA_VERSION_ASSET).use { it.reader().readText().trim() }
        val base = dir.canonicalPath + File.separator
        val sources = File(dir, "dictsource")
        try {
            // 1. The language file and the dictionary's sources.
            for (path in listOf(one.langFile) + one.sources) {
                val need = cat.files[path] ?: throw SetupReason(SetupFailure.CATALOGUE, null, "no catalogue entry for " + path)
                val local = if (path.startsWith("dictsource/")) File(sources, path.substringAfterLast('/'))
                            else File(dir, path)
                if (!local.canonicalPath.startsWith(base)) throw SetupReason(SetupFailure.CATALOGUE, null, "outside the data directory: " + path)
                if (local.isFile && local.length() == need.size &&
                    PiperVoices.hexDigest(local, MessageDigest.getInstance("SHA-256")) == need.sha256) continue
                fetch(ESPEAK_REPO + version + "/" + path, local, need)
            }
            return null
        } catch (ex: SetupReason) {
            // NOTHING HALF-INSTALLED, AND NOTHING OF ANYONE ELSE'S (2026-12-24). This attempt's sources go
            // and no marker is written, so the next try starts from the first byte; the language file, when
            // it did arrive, is a file the catalogue vouches for and is kept. What used to go with them was
            // the WHOLE dictsource directory - every other language's sources, fetched for languages that
            // had nothing to do with this failure. One language's failed fetch could leave another language
            // unable to compile, a multi-language outage out of a single error.
            deleteOwnSources(dir, one)
            return ex.setup()
        } catch (ex: Exception) {
            deleteOwnSources(dir, one)
            return Setup(SetupFailure.FETCH)
        }
    }

    // The rest of a compile's refusal, or "" when there is nothing to add: ":ENS_COMPILE_ERROR:Compile
    // error: /data/.../en_rules.txt". Only -5 has a status behind it (-1, -3 and -4 never reached the
    // compiler at all), and eSpeak NG's message may be empty even then - it fills the status for every
    // refusal and an error context only for some - so an empty message is a fact about that path and not a
    // gap, and the status name alone is then what a reader works from. The number for ENS_COMPILE_ERROR is
    // espeak_ng.h's at the pinned eSpeak NG commit; it is the only named status this path can produce, the
    // other two possibilities being plain errno values from a file that would not open.
    private fun compileRefusal(status: Int): String {
        if (status != -5) return ""
        val raw = PiperNative.espeakCompileStatus()
        val name = if (raw == 0x100001FF) "ENS_COMPILE_ERROR" else "0x" + Integer.toHexString(raw)
        val message = try { PiperNative.espeakCompileMessage()?.toString(Charsets.UTF_8).orEmpty() } catch (ex: Throwable) { "" }
        // AN EMPTY SENTENCE IS SAID AS AN EMPTY SENTENCE, NOT LEFT BLANK. eSpeak fills the status for every
        // refusal and an error context only for some, so no message here is a fact about this path rather
        // than a missing value, and the record has to read as that fact: a reader who sees the words knows
        // eSpeak answered and named nothing, instead of wondering whether the bridge failed to carry it.
        return ":" + name + (if (message.isEmpty()) ":eSpeak named no message for this refusal" else ":" + message)
    }

    // eSPEAK NG'S OWN HALF, on its own thread (2026-12-24): the reload, the compile and the
    // marker that says the language is ready. Everything here calls into eSpeak NG, which is
    // why it cannot run where the bytes are fetched.
    private fun compileLanguage(dir: File, one: LanguageData): Setup? {
        val sources = File(dir, "dictsource")
        try {
            // 1b. eSpeak NG's voice list was read when it started, and this language
            //     was not on the phone then: read the data directory again before
            //     anything tries to select it. The compile below selects the voice
            //     itself, so without this the second language installed in one
            //     process cannot be compiled at all (2026-12-22).
            val reloaded = PiperNative.espeakReload()
            if (reloaded != 0)
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "eSpeak NG could not re-read its languages: " + reloaded)
            // The reload FREES the list the current voice may still point into, and
            // only the compile below re-selects a voice. If that compile fails, this
            // function returns a reason and ensureLanguage never reaches its own reset, so
            // the claim has to go now: the next utterance must re-select rather than
            // trust a voice whose data has just been freed (2026-12-22).
            espeakVoiceSet = null
            // ARE ITS SOURCES STILL THERE? (2026-12-24). The fetch that ran before this checked them and found
            // them; another language's install can have deleted them since - fetched, saw them present, fetched
            // nothing, and then its own compile cleaned up after itself. Checked here, against the catalogue's own
            // sizes, BEFORE the compiler is handed anything: a file at the wrong size counts as missing, and
            // nothing is compared that the fetch does not already carry (no mtimes, no checksums). A path the
            // manifest has no size for is not checked at all, so an entry it does not know still reaches the
            // compiler and fails there, as it did before - the check cannot invent a refusal for a file it knows
            // nothing about. Outside the dictionary branch below on purpose: it is a fact about the files, not
            // about compiling, and it has to be checkable without a compiler.
            if (one.dict != "-") {
                catalogLoaded?.let { cat ->
                    val gone = one.sources.firstOrNull { path ->
                        val need = cat.files[path] ?: return@firstOrNull false
                        val local = File(sources, path.substringAfterLast('/'))
                        !local.isFile || local.length() != need.size
                    }
                    if (gone != null) throw SetupReason(SetupFailure.SOURCES_GONE, gone.substringAfterLast('/'),
                        "the sources went between the fetch and the compile: " + gone)
                }
            }
            // 2. The dictionary, compiled here by eSpeak NG's own compiler -- the call
            //    `espeak-ng --compile` makes -- and checked against the manifest, so the
            //    phone never speaks with a dictionary unlike Piper's.
            if (one.dict != "-") {
                // HOW MUCH THERE WAS TO COMPILE, IN THE SAME RECORD AS A REFUSAL (2026-12-24). Tonight's
                // COMPILE:-5:0x2 named a file that was not on disk, and the one thing that would have said
                // whether the fetch never left it there or a clean-up took it away is how many files were in
                // dictsource at this moment. It is a count of what the compiler was given, not a new reason
                // code: -1 means the directory could not be listed at all, 0 means it was empty.
                val sourcesHere = sources.list()?.size ?: -1
                val status = PiperNative.espeakCompile((sources.absolutePath + File.separator).toByteArray(Charsets.UTF_8),
                    one.dict.toByteArray(Charsets.UTF_8))
                val made = File(dataDir(dir), one.dict + "_dict")
                // Two ways this can be wrong, and they are not the same thing: the compiler
                // refusing (COMPILE) and the compiler finishing with something else
                // (COMPILE_BYTES). The first is eSpeak NG's own error; the second is the build's
                // manifest disagreeing with what this phone's eSpeak NG produces.
                // WHAT IT REFUSED WITH, NOT ONLY THAT IT REFUSED (2026-12-24). -5 is the bridge's own
                // code: the voice was selected and the compile call answered something that was not
                // ENS_OK. Which refusal that was is the only thing that can say why, and until now it was
                // thrown away in C - every API level of the emulator matrix reported the same bare
                // "COMPILE:-5". It is kept by the bridge and read here, so the record reads
                // "COMPILE:-5:ENS_COMPILE_ERROR:Compile error" or
                // "COMPILE:-5:0x2:No such file or directory: /data/.../dictsource/en_rules.txt".
                if (status != 0)
                    throw SetupReason(SetupFailure.COMPILE, status.toString() + compileRefusal(status) + ":dictsource=" + sourcesHere,
                        "eSpeak NG refused to compile " + one.dict + " (" + status + ", dictsource=" + sourcesHere + ")")
                if (made.length() != one.dictSize ||
                    PiperVoices.hexDigest(made, MessageDigest.getInstance("SHA-256")) != one.dictSha256)
                    throw SetupReason(SetupFailure.COMPILE_BYTES, made.length().toString() + "/" + one.dictSize,
                        "eSpeak NG's " + one.dict + "_dict is not the one the build compiled")
                // THE SOURCES ARE NOT DELETED HERE (2026-12-26): see ensureLanguage, which deletes them once
                // every language this voice needs has compiled.
            }
            // THE MARKER HAS TWO THREADS ON IT SINCE 2026-12-24: ready() reads it from the fetch
            // half, on Dispatchers.IO, while this writes it here, and File.writeText truncates
            // before it writes. A read landing in that window sees a short or empty marker, says
            // "not ready", and fetches the language again -- idempotent, so wrong in no way, but
            // it is a read/write race the single thread used to make impossible. The fix, when it
            // is worth taking, is .part + rename as fetch does for its own files; it is written
            // down rather than done here because this line is also what #49's ordering check reads.
            File(dir, "lang-" + one.code + ".ready").writeText(one.dictSha256)
            return null
        } catch (ex: SetupReason) {
            // ONE LANGUAGE'S SOURCES, NOT EVERY LANGUAGE'S (2026-12-24): a refusal here used to empty the
            // whole dictsource directory. This language's own sources do go, deliberately - they are the
            // input the compiler just refused, and ready() answers false without a marker, so the retry
            // re-fetches them and starts from bytes the catalogue vouches for rather than from those.
            deleteOwnSources(dir, one)
            return ex.setup()
        } catch (ex: Exception) {
            // Nothing half-installed: the sources go and no marker is written, so the next
            // attempt compiles again. The files the fetch vouched for are kept.
            deleteOwnSources(dir, one)
            return Setup(SetupFailure.ESPEAK_FAULT)
        }
    }

    // THE .part + RENAME IS LOAD-BEARING FOR MORE THAN A HALF-WRITTEN DOWNLOAD (2026-12-24).
    // Since the fetch runs off eSpeak NG's thread, a language file is written while the synthesis
    // thread may read that directory: the rename is what makes a reader see the old file or the
    // new one and never a partial. Writing in place would make the split unsafe, with no test
    // standing between the two.
    // THE FILES A FAILED LANGUAGE MAY TAKE WITH IT: its own sources and their .part files, and nothing else.
    // One definition used by both halves' failure paths, because the scope of a clean-up is the same question
    // in both, and two answers to it is how the directory-wide delete happened in the first place.
    private fun deleteOwnSources(dir: File, one: LanguageData) {
        val sources = File(dir, "dictsource")
        for (path in one.sources) {
            val local = File(sources, path.substringAfterLast('/'))
            local.delete()
            File(local.parentFile, local.name + ".part").delete()
        }
    }

    private fun fetch(url: String, local: File, need: FileNeed) {
        // ONE LINE PER FILE ACTUALLY DOWNLOADED (2026-12-26), at INFO so logcat has it: a file that is
        // already on the phone with the catalogue's bytes never reaches here, so the presence of this
        // line IS the fetch and its absence IS the proof that none happened. The emulator harness stages
        // a language's data before the test and then asserts this line appears zero times; a silent
        // success was the one thing that could not be told apart from a step that bought nothing.
        EasyVoiceLogger.info(EasyVoiceLogger.TAG, "espeak fetch " + local.name + " for " + url)
        local.parentFile?.mkdirs()
        val part = File(local.parentFile, local.name + ".part")
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = DOWNLOAD_TIMEOUT
            readTimeout = DOWNLOAD_TIMEOUT
            instanceFollowRedirects = true
            requestMethod = "GET"
        }
        try {
            val status = conn.responseCode
            // THE STATUS AND THE URL ARE THE REASON, NOT A STRING THAT DIES HERE (2026-12-26). This used
            // to throw a bare IOException and fetchLanguage's catch-all turned it into FETCH with no
            // detail, so two failures in two days arrived as "could not be set up (FETCH)" with the one
            // fact that would have told them apart thrown away at this line: run 51882761761's eSpeak
            // fetch from raw.githubusercontent.com while the phone's network was up and huggingface.co
            // had just served the voice body. SetupReason carries the detail to the record and to the
            // test's own message ("FETCH:HTTP 429 for <url>"), the way COMPILE already carries its
            // status ("COMPILE:8").
            if (status != HttpURLConnection.HTTP_OK) {
                throw SetupReason(SetupFailure.FETCH, null, "HTTP " + status + " for " + url)
            }
            val digest = MessageDigest.getInstance("SHA-256")
            var size = 0L
            // THE DIGEST IS THE STREAM'S, NOT OURS (2026-12-24): DigestInputStream updates it on
            // every read, which is the loop this used to do by hand. The same app already digests
            // this way on the voice path (PiperVoices.kt:724-735, since 2026-12-11). What is
            // checked afterwards is unchanged: the size and the sha256 the build wrote.
            java.security.DigestInputStream(conn.inputStream, digest).use { input ->
                part.outputStream().use { out ->
                    val buffer = ByteArray(1 shl 16)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        size += read
                    }
                }
            }
            if (size != need.size || digest.digest().toByteString().hex() != need.sha256) throw SetupReason(SetupFailure.FETCH_BYTES, null, "not the bytes the build wrote: " + url)
            // okio's atomicMove: Files.move(ATOMIC_MOVE) on API 26+, renameTo below, and it throws instead of
            // answering a boolean. CODE_NOTES, "the voice install".
            try { okio.FileSystem.SYSTEM.atomicMove(part.toOkioPath(), local.toOkioPath()) }
            catch (ex: IOException) { throw IOException("could not write " + local, ex) }
        } catch (ex: SetupReason) {
            throw ex
        } catch (ex: IOException) {
            // A TIMEOUT, A SHORT READ OR A WRITE THAT FAILED: the same code as before, with the URL and
            // the failure's own words beside it, because "FETCH" alone names none of them.
            throw SetupReason(SetupFailure.FETCH, null, (ex.message ?: ex.javaClass.simpleName) + " for " + url)
        } finally {
            part.delete()
            conn.disconnect()
        }
    }

    // ----- text to phonemes to ids (Piper's own steps) ----------------------

    private val languageFlag = Regex("\\([^)]+\\)")

    private fun codePoints(text: String): ArrayList<String> {
        val out = ArrayList<String>(text.length)
        var index = 0
        while (index < text.length) {
            val cp = text.codePointAt(index)
            out.add(String(Character.toChars(cp)))
            index += Character.charCount(cp)
        }
        return out
    }

    private fun mergeClusters(phones: List<String>, config: Config): ArrayList<String> {
        val out = ArrayList<String>(phones.size)
        if (config.vowelClusters.isEmpty()) { out.addAll(phones); return out }
        var i = 0
        while (i < phones.size) {
            var match: List<String>? = null
            var n = minOf(config.maxCluster, phones.size - i)
            while (n > 1) {
                val candidate = phones.subList(i, i + n)
                if (candidate in config.vowelClusters) { match = candidate; break }
                n--
            }
            if (match != null) { out.add(match.joinToString("")); i += match.size }
            else { out.add(phones[i]); i++ }
        }
        return out
    }

    // Phonemes grouped by sentence (Piper's PiperVoice.phonemize).
    // The locale a chunk is written out in: the voice's own, from its key
    // ("hi_IN-rohan-medium" -> hi_IN), else its eSpeak voice's language.
    private fun localeOfVoice(key: String, config: Config): java.util.Locale {
        val code = key.substringBefore('-')
        if (code.contains('_')) {
            // Locale.Builder, not the two-argument constructor: that one is
            // deprecated and CI compiles with -Werror (run #1135 caught it).
            val parts = code.split('_')
            val region = parts.getOrElse(1) { "" }
            try {
                val builder = java.util.Locale.Builder().setLanguage(parts[0])
                if (region.isNotEmpty()) builder.setRegion(region)
                return builder.build()
            } catch (_: java.util.IllformedLocaleException) {
                // A malformed key falls through to the eSpeak voice's language.
            }
        }
        return java.util.Locale.forLanguageTag(config.espeakVoice.ifEmpty { "en" })
    }

    // THE PINYIN DICTIONARY IS READ WHEN THE VOICE IS HELD, NOT WHEN IT SPEAKS (owner via
    // main, 2026-12-23). 483 KB gzipped in the APK, decompressed once per process, and the
    // rule is the one the voice's own model follows since this morning: nothing loads on the
    // request path, so the first Chinese sentence costs what the second one costs. phonemize
    // keeps the lazy load as the fallback for a voice that is not held -- a per-app voice, a
    // stand-in -- where a request is the only place it can happen.
    private fun ensureZhPhrases(ctx: Context) {
        if (zhPhrases != null) return
        try {
            zhPhrases = Pinyin.Phrases.load(ctx.assets.open("piper/zh_phrases.tsv.gz"))
        } catch (ex: Throwable) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "piper pinyin phrases: " + ex.toString())
        }
    }

    // THE HEBREW VOICE'S FRONTEND IS A SECOND MODEL, NOT A SECOND VOICE (2026-12-26). Its phonemes come from
    // Nakdimon (a 21.3 MB ONNX model downloaded with the voice, Nakdimon.kt) and then from HebrewRules.kt, and
    // neither is eSpeak. ONE SESSION FOR THE PROCESS, opened on first use: the model is a frontend, so nothing
    // about it changes with which Hebrew voice is loaded, and a Hebrew voice's first word should not pay 21 MB of
    // model parsing that its second word would not. It is closed when Android trims memory (trim) and when the
    // last Hebrew voice is deleted (PiperVoices.delete), and reopened on the next word - the same life a voice has.
    @Volatile private var nakdimonSession: OrtSession? = null
    private val nakdimonLock = Any()

    private fun nakdimon(ctx: Context): OrtSession? {
        nakdimonSession?.let { return it }
        synchronized(nakdimonLock) {
            nakdimonSession?.let { return it }
            val model = Nakdimon.file(ctx)
            if (!model.isFile) {
                // NOT A CRASH AND NOT A SILENT WORD: the voice's own download fetches this model, so a phone that
                // has the voice and not this file has had its folder edited, and the line says which file is missing.
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Nakdimon is not on the phone: " + model.absolutePath)
                return null
            }
            val started = android.os.SystemClock.uptimeMillis()
            val made = createSession(model, 1)
            nakdimonSession = made
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Nakdimon opened in " + (android.os.SystemClock.uptimeMillis() - started) + " ms" }
            return made
        }
    }

    // Closed with the voice's folder (PiperVoices.delete) and on memory pressure (trim). A word spoken afterwards
    // opens it again; a model this small is a fraction of a voice's load.
    @JvmStatic fun forgetNakdimon() {
        synchronized(nakdimonLock) {
            try { nakdimonSession?.close() } catch (_: Throwable) {}
            nakdimonSession = null
        }
    }

    private fun phonemize(ctx: Context, config: Config, text: String, key: String = ""): List<List<String>> {
        if (config.phonemeType == "text") return listOf(codePoints(Normalizer.normalize(text, Normalizer.Form.NFD)))
        // THE PINYIN VOICES HAVE THEIR OWN FRONTEND (Pinyin.kt, 2026-12-23): their
        // phonemes are pinyin syllables split into initial, final and tone, which
        // eSpeak cannot give. One chunk, its tokens in order; eSpeak is not asked.
        if (config.phonemeType == "pinyin") {
            // The phrase dictionary ships in the APK (pypinyin's, MIT, 483 KB
            // gzipped): polyphones need it, and it is read once.
            val phrases = zhPhrases ?: Pinyin.Phrases.load(ctx.assets.open("piper/zh_phrases.tsv.gz")).also { zhPhrases = it }
            return listOf(Pinyin.tokens(text, phrases))
        }
        // THE HEBREW VOICE HAS ITS OWN FRONTEND (Nakdimon + HebrewRules, 2026-12-26): eSpeak's Hebrew voice reads
        // words wrong (the port's own header records "בוקר" coming out vvkr) and is not the frontend this voice was
        // trained on. Its phonemes are Piper's, and so is the shape: one list, no vowel clusters (Piper hands
        // vowel_clusters to its eSpeak phonemizer only), each symbol one codepoint in the voice's id map.
        if (config.phonemeType == "hebrew") {
            val session = nakdimon(ctx)
                ?: throw IllegalStateException("Nakdimon is not on the phone (" + Nakdimon.file(ctx).absolutePath + ")")
            // LATIN WORDS INSIDE A HEBREW UTTERANCE ARE SPOKEN, NOT DROPPED (2026-12-27). Piper's Hebrew frontend
            // has no phonemes for a Latin word and drops it, which was silence for that word and, for a text with
            // no Hebrew in it at all, silence for the whole utterance. eSpeak says the run instead, and its
            // phonemes are merged into the Hebrew stream in the order the text was read.
            val sentences = HebrewFrontend.sentences(text, session, environment()) { run -> espeakRun(ctx, run) }
            // THE PHONEME COUNT, SO A SILENT UTTERANCE SAYS WHICH HALF WAS EMPTY (2026-12-27). The harness proves
            // the frontend on a host; what it cannot prove is what a phone did with one text. From outside, "the
            // frontend made nothing" and "synthesis made no sound" are the same silence, so this line carries the
            // fact that decides between them, plus the one that says whether the text could have been Hebrew at
            // all: phonemes=0 with hebrewLetters=0 is a Latin word handed to a Hebrew voice, which this frontend
            // drops as Piper drops it (a routing question, not a frontend fault); phonemes=0 with hebrewLetters>0
            // is the frontend or the model. Debug, and the lambda is not run unless the log is on.
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) {
                "hebrew phonemes=" + sentences.fold(0) { n, one -> n + one.size } +
                    " sentences=" + sentences.size + " chars=" + text.length +
                    " hebrewLetters=" + text.count { it in '\u0590'..'\u05FF' }
            }
            return sentences
        }
        if (!ensureEspeak(ctx)) throw IllegalStateException("eSpeak NG is not ready")
        if (espeakVoiceSet != config.espeakVoice) {
            val set = PiperNative.espeakVoice(config.espeakVoice.toByteArray(Charsets.UTF_8))
            if (set != 0) throw IllegalStateException("eSpeak NG has no voice " + config.espeakVoice + " (" + set + ")")
            espeakVoiceSet = config.espeakVoice
        }
        // A NUL would end the C string early.
        val spoken = text.replace('\u0000', ' ')
        // WHAT eSPEAK NG IS GIVEN (owner, 2026-12-22: "Hindi aur English theek se
        // bole"): an abbreviation read as a word instead of ending the sentence,
        // a date instead of the word "slash", ₹ read as rupees, the Hindi
        // decimal read as दशमलव -- in the voice's own locale, by PiperText.
        val prepared = PiperText.prepare(spoken, localeOfVoice(key, config))
        val bytes = PiperNative.espeakPhonemes(prepared.toByteArray(Charsets.UTF_8))
            ?: throw IllegalStateException("eSpeak NG gave no phonemes")
        val all = ArrayList<List<String>>()
        var sentence = ArrayList<String>()
        var start = 0
        for (end in bytes.indices) {
            if (bytes[end] != 0x1E.toByte()) continue
            val fields = String(bytes, start, end - start, Charsets.UTF_8).split('\u001F')
            start = end + 1
            if (fields.size < 3) continue
            val terminator = fields[1]
            var phonemes = languageFlag.replace(fields[0], "") + terminator
            if (terminator == "," || terminator == ":" || terminator == ";") phonemes += " "
            // LITHUANIAN'S ONE RULE (piper_tts/phonemize_lithuanian.py, its step 1):
            // eSpeak NG writes ʂ where Lithuanian writes a plain s ("sveiki" ->
            // ʂvʲeˈɪkʲi), and the Lithuanian voices were trained on LIEPA, which has
            // no ʂ: the voice makes nothing intelligible of it, and "Sveiki, kaip
            // šiandien sekasi?" came out as "Eveke, ..." on the host 2026-12-23.
            // Piper's Lithuanian phonemizer keeps eSpeak's phonemes and swaps this
            // one symbol back to s; with that, the same sentence transcribes back
            // word for word. The rest of that frontend -- the stress dictionary that
            // moves the accent -- is not here yet.
            if (config.phonemeType == "lithuanian") phonemes = phonemes.replace('ʂ', 's')
            sentence.addAll(codePoints(Normalizer.normalize(phonemes, Normalizer.Form.NFD)))
            if (fields[2] == "1") {
                all.add(mergeClusters(sentence, config))
                sentence = ArrayList()
            }
        }
        if (sentence.isNotEmpty()) all.add(mergeClusters(sentence, config))
        if (all.isNotEmpty() && all.last().isEmpty()) all.removeAt(all.size - 1)
        return all
    }

    // ONE RUN OF NON-HEBREW TEXT, IN eSPEAK'S ENGLISH (2026-12-27). The Hebrew voice's frontend says Hebrew and
    // nothing else, so a Latin word inside its text was silence, and silence is the one thing this app may not do.
    // eSpeak says the run instead, with the ENGLISH voice: a Latin word gets the same phonemes from "en" as from
    // this voice's own "he" (measured 2026-12-27, "iPhone" is ˈ a ɪ f ˈ ə ʊ n under both), and English's data is
    // the one set a voice's setup already brings, while this voice deliberately never asks for Hebrew's
    // (PiperVoices.finishInstall). The voice is put back by the eSpeak path's own check before it speaks again.
    //
    // WHY THIS IS NOT THE eSPEAK PATH ABOVE, VERBATIM: that path splits a text into sentences and applies the
    // voice's vowel clusters and Lithuanian's substitution. A Latin run is a few words inside one sentence of a
    // voice that declares no clusters, and a second copy of the sentence logic would be a second place to keep
    // right. What it does share is the call, the language flag and the field split, which is where the format is.
    // An eSpeak that will not answer costs the Latin word and not the Hebrew one: this returns nothing rather than
    // throwing, so the rest of the utterance still speaks.
    private fun espeakRun(ctx: Context, text: String): List<String> {
        if (!ensureEspeak(ctx)) return emptyList()
        if (espeakVoiceSet != "en") {
            val set = PiperNative.espeakVoice("en".toByteArray(Charsets.UTF_8))
            if (set != 0) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG,
                    "eSpeak NG has no voice en (" + set + "), so a Latin word in a Hebrew text is not spoken")
                return emptyList()
            }
            espeakVoiceSet = "en"
        }
        val prepared = PiperText.prepare(text.replace('\u0000', ' '), java.util.Locale.ENGLISH)
        val bytes = PiperNative.espeakPhonemes(prepared.toByteArray(Charsets.UTF_8)) ?: return emptyList()
        val out = ArrayList<String>()
        var start = 0
        for (end in bytes.indices) {
            if (bytes[end] != 0x1E.toByte()) continue
            val fields = String(bytes, start, end - start, Charsets.UTF_8).split('\u001F')
            start = end + 1
            if (fields.size < 3) continue
            val terminator = fields[1]
            var phonemes = languageFlag.replace(fields[0], "") + terminator
            if (terminator == "," || terminator == ":" || terminator == ";") phonemes += " "
            out.addAll(codePoints(Normalizer.normalize(phonemes, Normalizer.Form.NFD)))
        }
        return out
    }

    private fun ids(config: Config, phonemes: List<String>): LongArray {
        val out = ArrayList<Long>(phonemes.size * 2 + 3)
        fun put(symbol: String) { config.idMap[symbol]?.forEach { out.add(it.toLong()) } }
        put("^"); put("_")
        for (phoneme in phonemes) {
            if (!config.idMap.containsKey(phoneme)) continue
            put(phoneme)
            // A pinyin voice pads after a tone or a punctuation mark, not after
            // every phoneme (its syllables are initial+final+tone groups); every
            // other voice pads after each phoneme, as eSpeak's output expects.
            if (config.phonemeType != "pinyin" || (phoneme.length == 1 && phoneme[0] in Pinyin.GROUP_END)) put("_")
        }
        put("$")
        return out.toLongArray()
    }

    // ONE CHUNK, ONE PIECE (owner, 2026-11-25: "voice ke liye tukra wala logic nahin sahi hai"): a chunk's
    // sentences' ids are JOINED and the model reads them at once - the form Piper's own training gives a text of
    // several sentences. Sentence by sentence put about half a second of the model's own silence at every end (160
    // Hindi characters: 16.7 s against 12.9 s joined).
    // UP TO MAX_IDS, because a reading's time and memory grow with its length (160/470/800 characters: 0.60 s and
    // +245 MB, 1.97 s and +665 MB, 5.05 s and +943 MB), so a longer chunk is read in pieces at its sentence ends; a
    // sentence is never cut unless it alone is longer than MAX_SENTENCE_IDS. The measurements in full and the
    // training source: CODE_NOTES, "one chunk, one piece".
    private const val MAX_IDS = 300
    private const val MAX_SENTENCE_IDS = 600

    private fun pieces(config: Config, sentences: List<List<String>>): List<LongArray> {
        val out = ArrayList<LongArray>()
        val joined = ArrayList<Long>()
        for (sentence in sentences) {
            if (sentence.isEmpty()) continue
            for (part in splitLong(config, sentence)) {
                val partIds = ids(config, part)
                if (joined.isNotEmpty() && joined.size + partIds.size > MAX_IDS) {
                    out.add(joined.toLongArray())
                    joined.clear()
                }
                for (id in partIds) joined.add(id)
            }
        }
        if (joined.isNotEmpty()) out.add(joined.toLongArray())
        return out
    }

    // A sentence whose ids alone would pass MAX_SENTENCE_IDS, cut into parts that do not:
    // after the last clause mark that fits, else the last space, else where it
    // is full.
    private fun splitLong(config: Config, sentence: List<String>): List<List<String>> {
        val pad = config.idMap["_"]?.size ?: 0
        val frame = (config.idMap["^"]?.size ?: 0) + pad + (config.idMap["$"]?.size ?: 0)
        val parts = ArrayList<List<String>>()
        var start = 0
        while (start < sentence.size) {
            var count = frame
            var end = start
            var lastClause = -1
            var lastSpace = -1
            while (end < sentence.size) {
                val cost = config.idMap[sentence[end]]?.let { it.size + pad } ?: 0
                if (count + cost > MAX_SENTENCE_IDS && end > start) break
                count += cost
                when (sentence[end]) {
                    ",", ";", ":" -> lastClause = end
                    " " -> lastSpace = end
                }
                end++
            }
            val cut = when {
                end >= sentence.size -> end
                lastClause > start -> lastClause + 1
                lastSpace > start -> lastSpace + 1
                else -> end
            }
            parts.add(sentence.subList(start, cut))
            start = cut
        }
        return parts
    }

    // The tensors one run is given, closed together after it.
    private class Tensors : java.io.Closeable {
        private val made = ArrayList<OnnxTensor>(4)
        fun add(tensor: OnnxTensor): OnnxTensor { made.add(tensor); return tensor }
        override fun close() { for (t in made) try { t.close() } catch (_: Throwable) {} }
    }

    // The model's inputs for one piece (Piper's phoneme_ids_to_audio): input,
    // input_lengths, scales = [noise_scale, length_scale, noise_w] and, for a
    // voice with several speakers, sid.
    private fun inputsFor(config: Config, ids: LongArray, scales: FloatArray, made: Tensors, speaker: Long = -1L): Map<String, OnnxTensor> {
        val environment = environment()
        val inputs = HashMap<String, OnnxTensor>()
        inputs["input"] = made.add(OnnxTensor.createTensor(environment, LongBuffer.wrap(ids), longArrayOf(1, ids.size.toLong())))
        inputs["input_lengths"] = made.add(OnnxTensor.createTensor(environment, LongBuffer.wrap(longArrayOf(ids.size.toLong())), longArrayOf(1)))
        inputs["scales"] = made.add(OnnxTensor.createTensor(environment, FloatBuffer.wrap(scales), longArrayOf(3)))
        if (config.numSpeakers > 1) inputs["sid"] = made.add(speakerTensor(config, speaker))
        return inputs
    }
    private fun speakerTensor(config: Config, speaker: Long): OnnxTensor =
        OnnxTensor.createTensor(environment(), LongBuffer.wrap(longArrayOf(if (speaker in 0 until config.numSpeakers) speaker else config.defaultSpeaker)), longArrayOf(1))

    // A run that stop(order) -- or cancel of its own request -- can end: its
    // RunOptions are where they find them (set, used and closed under runLock).
    // `request` null: a run nothing stops.
    // `giveBack`: the session's kept working memory (its arena -- only a session
    // made with keepWorkingMemory has one: ONNX Runtime refuses the run
    // otherwise) goes back to the kernel when this run ends.
    private fun runStoppable(session: OrtSession, inputs: Map<String, OnnxTensor>, request: Request?, giveBack: Boolean = false): OrtSession.Result {
        if (request == null) return session.run(inputs)
        val run = OrtSession.RunOptions()
        try {
            if (giveBack) run.addRunConfigEntry("memory.enable_memory_arena_shrinkage", "cpu:0")
            synchronized(runLock) { currentRun = run; currentRunOrder = request.order; currentRunRequest = request }
            // A stop (or a take-back) that came while the run was being set up.
            if (dead(request)) throw InterruptedException()
            return session.run(inputs, run)
        } finally {
            synchronized(runLock) {
                currentRun = null
                currentRunRequest = null
                try { run.close() } catch (_: Throwable) {}
            }
        }
    }

    private fun floatsOf(result: OrtSession.Result): FloatArray {
        val buffer = (result.get(0) as OnnxTensor).floatBuffer
        return FloatArray(buffer.remaining()).also { buffer.get(it) }
    }

    // One piece of sound from the whole model (Piper's phoneme_ids_to_audio and
    // the steps after it: scaled to its own loudest sample, clipped, 16-bit).
    private fun infer(voice: Loaded, ids: LongArray, lengthScale: Float, request: Request, speaker: Long = -1L): ShortArray {
        val session = voice.session ?: throw IllegalStateException("not a whole model")
        val floats = Tensors().use { made ->
            runStoppable(session, inputsFor(voice.config, ids, floatArrayOf(voice.config.noiseScale, lengthScale, voice.config.noiseW), made, speaker), request).use { floatsOf(it) }
        }
        var peak = 0f
        for (x in floats) { val a = kotlin.math.abs(x); if (a > peak) peak = a }
        val out = ShortArray(floats.size)
        if (peak >= 1e-8f) for (i in floats.indices) {
            val x = (floats[i] / peak).coerceIn(-1f, 1f)
            out[i] = (x * 32767f).coerceIn(-32767f, 32767f).toInt().toShort()
        }
        return out
    }

    // ----- streaming a split voice (libpiper's synthesize_next_streaming) ----

    // libpiper's chunking (piper1-gpl libpiper/src/piper.cpp, read 2026-11-25):
    // a context of STREAM_CONTEXT_FRAMES latent frames on each side makes a
    // chunk's sound the same as decoding the whole piece at once (the decoder's
    // receptive field is smaller); the first chunk is small for a fast first
    // sound; later chunks are sized from the measured decoder speed so that
    // making one takes at most STREAM_BUFFER_SHARE of the sound not yet played.
    // The context is 16, not libpiper's 12: a "high" voice's decoder reaches
    // further. Measured with Piper's own split (en_US-lessac-high, 4 texts x 13
    // chunk schedules, largest difference from decoding the piece at once):
    // context 12 -> 1.6e-4, 16 -> 4.0e-6, 24 -> 3.1e-6; medium, low and x_low
    // voices are already exact at 12. Four more frames cost the first chunk
    // about a millisecond.
    private const val STREAM_CONTEXT_FRAMES = 16
    private const val STREAM_FIRST_CHUNK_FRAMES = 32
    private const val STREAM_MIN_CHUNK_FRAMES = 24
    private const val STREAM_MAX_CHUNK_FRAMES = 256
    private const val STREAM_BUFFER_SHARE = 0.5
    private const val STREAM_KEEP_UP = 0.8
    private const val STREAM_IN_TIME_SHARE = 0.8
    private const val STREAM_GAP_SECONDS = 0.1

    // One request's clock (libpiper's stream_* fields): when its first chunk was ready, how much sound it has made
    // since, the decoder's last speed, and how much sound one latent frame makes (hop / sample rate).
    // A HEAVY DECODER NEVER GOES INTO libpiper's SPIRAL (owner, 2026-12-02: a voice that "Atak Atak Ke Chalti Hai"):
    // a 24-frame chunk decodes 56 frames with its context, so once a decoder needs more than 0.43 of a frame's own
    // time the chunks take longer to make than to play and there is a gap after every quarter second. So the rest of
    // the piece is played through on paper before each chunk, and a keep-up or one-large-chunk shape is chosen when
    // libpiper's leaves a gap. The arithmetic, the measurements and the owner's words: CODE_NOTES, "a heavy decoder".
    private class StreamClock(
        // This voice's slowest measured decoder, seconds a latent frame (Loaded.secondsPerFrame);
        // 0 until one chunk of it has been decoded.
        private val measured: Double = 0.0) {
        var started = false
        var startNanos = 0L
        var audioSeconds = 0.0
        var secondsPerFrame = 0.0
        var frameSeconds = 0.0
        // The slowest chunk of THIS request: what the voice is left remembering for the next one
        // (synthesize), so a phone that had one bad moment is not made conservative for good.
        var slowest = 0.0
        // `remaining`: the frames of the piece not made yet.
        fun nextFrames(remaining: Int): Int {
            if (!started) return firstFrames(remaining)
            if (secondsPerFrame <= 0.0) return STREAM_FIRST_CHUNK_FRAMES
            val elapsed = (System.nanoTime() - startNanos) / 1e9
            return laterFrames(audioSeconds - elapsed, remaining)
        }

        // THE FIRST CHUNK IS AS SMALL AS THIS VOICE'S OWN DECODER ALLOWS (2026-12-26). libpiper's 32 frames is
        // 8,192 samples -- 512 ms of sound at 16 kHz -- and the first sound waits for ALL of it, because nothing is
        // played until the chunk is made. Measured on the real voice (en_US-amy-low's fp16 file, the one the
        // catalogue installs): a decoder makes a frame-unit in about 0.5 ms, so 32 frames cost 24.7 ms of decoding
        // before anything is heard and 8 frames cost 11.5 -- and a smaller first chunk costs nothing in sound, only
        // a second chunk boundary (4.0e-6 of peak) and the context that boundary re-decodes.
        // WHAT IT COSTS WHEN THE DECODER IS SLOW is not sound but silence: the 512 ms is the runway the next chunk
        // is made in. With a first chunk of 8 frames the simulation of this class's own rule
        // (tools/verify/streamsched) leaves a gap in 38 of 40 requests at r = 0.2 and in every one at r = 0.3,
        // against none at all with libpiper's 32. So the size is not a constant and not a guess: it is the
        // smallest of the ladder whose piece, played through on paper at this voice's measured speed, has no more
        // gaps and no more silence than libpiper's 32 would have. Until a speed is measured -- a voice's first
        // request, and every voice too slow for a smaller chunk to be free -- it is libpiper's 32.
        fun firstFrames(remaining: Int): Int {
            val ladder = intArrayOf(8, 16, 24)
            if (measured <= 0.0 || frameSeconds <= 0.0) return STREAM_FIRST_CHUNK_FRAMES
            if (remaining <= ladder[0] || remaining <= STREAM_FIRST_CHUNK_FRAMES) return STREAM_FIRST_CHUNK_FRAMES
            val libpiper = outcomeAfterFirst(remaining, STREAM_FIRST_CHUNK_FRAMES, measured)
            for (size in ladder) {
                if (size >= remaining) break
                val trial = outcomeAfterFirst(remaining, size, measured)
                if (trial.first <= libpiper.first && trial.second <= libpiper.second) return size
            }
            return STREAM_FIRST_CHUNK_FRAMES
        }

        // The piece played through on paper after a first chunk of `first` frames made at `perFrame` seconds a
        // frame-unit: its gaps, and its seconds of silence -- the same account `outcome` keeps for a later chunk.
        private fun outcomeAfterFirst(remaining: Int, first: Int, perFrame: Double): Pair<Int, Double> {
            val size = minOf(first, remaining)
            val make = (size + STREAM_CONTEXT_FRAMES + minOf(STREAM_CONTEXT_FRAMES, remaining - size)) * perFrame
            var sound = size * frameSeconds - make
            var gaps = 0
            var silence = 0.0
            if (sound < 0.0) { gaps = 1; silence = -sound; sound = 0.0 }
            val left = remaining - size
            if (left <= 0) return gaps to silence
            val rest = outcome(sound, left, libpiperFrames(sound), ::libpiperFrames, perFrame)
            return (gaps + rest.first) to (silence + rest.second)
        }

        // The chunk after the first: libpiper's, or the one that keeps up.
        private fun laterFrames(buffered: Double, remaining: Int): Int {
            val libpiper = libpiperFrames(buffered)
            if (frameSeconds <= 0.0) return libpiper
            val viaLibpiper = outcome(buffered, remaining, libpiper, ::libpiperFrames, secondsPerFrame)
            if (viaLibpiper.first == 0) return libpiper
            val keeping = keepUpFrames(buffered)
            val viaKeeping = outcome(buffered, remaining, keeping, ::keepUpFrames, secondsPerFrame)
            val better = viaKeeping.second + viaKeeping.first * STREAM_GAP_SECONDS < viaLibpiper.second + viaLibpiper.first * STREAM_GAP_SECONDS
            return if (better) keeping else libpiper
        }
        // libpiper's: making the chunk takes STREAM_BUFFER_SHARE of the sound not yet played.
        fun libpiperFrames(buffered: Double): Int {
            val budget = (STREAM_BUFFER_SHARE * buffered / secondsPerFrame).toLong()
            return (budget - 2 * STREAM_CONTEXT_FRAMES).coerceIn(STREAM_MIN_CHUNK_FRAMES.toLong(), STREAM_MAX_CHUNK_FRAMES.toLong()).toInt()
        }
        fun keepUpFrames(buffered: Double): Int {
            val libpiper = libpiperFrames(buffered)
            val r = secondsPerFrame / frameSeconds
            // Worked out as a Double and compared before it becomes an Int: near
            // r = 0.8 it grows without bound (an Int of it overflowed, and a
            // decoder at 0.8 of real time was given the smallest chunks).
            val exact = if (r < STREAM_KEEP_UP) 2.0 * STREAM_CONTEXT_FRAMES * r / (STREAM_KEEP_UP - r) else Double.POSITIVE_INFINITY
            // No chunk is made that quickly: the largest, the least context made again.
            if (exact > STREAM_MAX_CHUNK_FRAMES) return STREAM_MAX_CHUNK_FRAMES
            val keepUp = kotlin.math.ceil(exact).toInt()
            if (keepUp <= libpiper) return libpiper
            val inTime = kotlin.math.floor(STREAM_IN_TIME_SHARE * buffered / secondsPerFrame).toInt() - 2 * STREAM_CONTEXT_FRAMES
            if (inTime >= keepUp) return keepUp.coerceIn(STREAM_MIN_CHUNK_FRAMES, STREAM_MAX_CHUNK_FRAMES)
            val after = kotlin.math.ceil(r * (keepUp + 2 * STREAM_CONTEXT_FRAMES)).toInt()
            return maxOf(after, libpiper).coerceIn(STREAM_MIN_CHUNK_FRAMES, STREAM_MAX_CHUNK_FRAMES)
        }
        // The rest of the piece made with `first` and then `rule`'s chunks, at the
        // decoder's last speed: how many gaps, and how many seconds of silence.
        fun outcome(buffered: Double, remaining: Int, first: Int, rule: (Double) -> Int, perFrame: Double): Pair<Int, Double> {
            var sound = buffered
            var left = remaining
            var gaps = 0
            var silence = 0.0
            var next = first
            while (left > 0) {
                val size = minOf(next, left)
                val make = (size + STREAM_CONTEXT_FRAMES + minOf(STREAM_CONTEXT_FRAMES, left - size)) * perFrame
                if (make > sound) { gaps++; silence += make - sound; sound = 0.0 } else sound -= make
                sound += size * frameSeconds
                left -= size
                if (left > 0) next = rule(sound)
            }
            return gaps to silence
        }
    }

    // The encoder's output for one piece, [1, channels, frames], kept in the
    // decoder's own type (float, or float16's raw bits) so a chunk of it is
    // handed on unchanged.
    private class Latent(val channels: Int, val frames: Int, val floats: FloatArray?, val halves: ShortArray?) {
        companion object {
            fun of(result: OrtSession.Result, float16: Boolean): Latent {
                val tensor = result.get(0) as OnnxTensor
                val shape = tensor.info.shape
                if (shape.size != 3) throw IllegalStateException("latent shape " + shape.contentToString())
                val channels = shape[1].toInt()
                val frames = shape[2].toInt()
                return if (float16) {
                    val buffer = tensor.shortBuffer ?: throw IllegalStateException("no float16 latent")
                    Latent(channels, frames, null, ShortArray(buffer.remaining()).also { buffer.get(it) })
                } else {
                    val buffer = tensor.floatBuffer
                    Latent(channels, frames, FloatArray(buffer.remaining()).also { buffer.get(it) }, null)
                }
            }
        }
    }

    // The decoder on frames [from, to) of the latent: their raw sound.
    private fun decodeRange(decoder: OrtSession, config: Config, z: Latent, from: Int, to: Int, request: Request?, speaker: Long = -1L, giveBack: Boolean = false): FloatArray {
        val n = to - from
        val shape = longArrayOf(1, z.channels.toLong(), n.toLong())
        return Tensors().use { made ->
            val tensor = if (z.halves != null) {
                val part = ShortArray(z.channels * n)
                for (c in 0 until z.channels) System.arraycopy(z.halves, c * z.frames + from, part, c * n, n)
                OnnxTensor.createTensor(environment(), ShortBuffer.wrap(part), shape, OnnxJavaType.FLOAT16)
            } else {
                val floats = z.floats ?: throw IllegalStateException("empty latent")
                val part = FloatArray(z.channels * n)
                for (c in 0 until z.channels) System.arraycopy(floats, c * z.frames + from, part, c * n, n)
                OnnxTensor.createTensor(environment(), FloatBuffer.wrap(part), shape)
            }
            val inputs = HashMap<String, OnnxTensor>()
            inputs["z"] = made.add(tensor)
            if (config.numSpeakers > 1) inputs["sid"] = made.add(speakerTensor(config, speaker))
            runStoppable(decoder, inputs, request, giveBack).use { floatsOf(it) }
        }
    }

    // One chunk, frames [start, end), decoded with its context on both sides and
    // only its own samples kept (libpiper: "Keep only the samples belonging to
    // [start, end)").
    private fun decodeChunk(decoder: OrtSession, config: Config, z: Latent, start: Int, end: Int, request: Request?, speaker: Long = -1L, giveBack: Boolean = false): FloatArray {
        val from = maxOf(0, start - STREAM_CONTEXT_FRAMES)
        val to = minOf(z.frames, end + STREAM_CONTEXT_FRAMES)
        val sound = decodeRange(decoder, config, z, from, to, request, speaker, giveBack)
        val offset = minOf(sound.size, (start - from) * config.hopLength)
        val count = minOf(sound.size - offset, (end - start) * config.hopLength)
        return sound.copyOfRange(offset, offset + count)
    }

    // One piece of a split voice: the encoder once, then the decoder chunk by
    // chunk, each chunk's raw sound handed on (`deliver`) as soon as it is made,
    // so the first word is heard while the rest is still being made. The last
    // chunk of a request's last piece (`lastPiece`) gives a kept decoder memory
    // back (sessionOptions).
    private fun streamPiece(voice: Loaded, ids: LongArray, lengthScale: Float, request: Request, clock: StreamClock, speaker: Long, lastPiece: Boolean, stage: Stages, deliver: (FloatArray) -> Unit) {
        val encoder = voice.encoder ?: throw IllegalStateException("not a split voice")
        val decoder = voice.decoder ?: throw IllegalStateException("not a split voice")
        val config = voice.config
        val encodeStart = System.nanoTime()
        val z = Tensors().use { made ->
            runStoppable(encoder, inputsFor(config, ids, floatArrayOf(config.noiseScale, lengthScale, config.noiseW), made, speaker), request)
                .use { Latent.of(it, voice.float16) }
        }
        stage.encoderNs += System.nanoTime() - encodeStart
        clock.frameSeconds = config.hopLength.toDouble() / config.sampleRate
        var pos = 0
        while (pos < z.frames) {
            if (dead(request)) throw InterruptedException()
            val end = minOf(z.frames, pos + clock.nextFrames(z.frames - pos))
            val decodeStart = System.nanoTime()
            val sound = decodeChunk(decoder, config, z, pos, end, request, speaker, lastPiece && end >= z.frames && voice.decoderKeepsMemory)
            val decodeEnd = System.nanoTime()
            val contextFrames = minOf(z.frames, end + STREAM_CONTEXT_FRAMES) - maxOf(0, pos - STREAM_CONTEXT_FRAMES)
            clock.secondsPerFrame = (decodeEnd - decodeStart) / 1e9 / contextFrames.coerceAtLeast(1)
            // The slowest chunk of this request, kept for the next request's first chunk (firstFrames).
            if (clock.secondsPerFrame > clock.slowest) clock.slowest = clock.secondsPerFrame
            if (!clock.started) { clock.started = true; clock.startNanos = decodeEnd; stage.firstChunkNs = decodeEnd - decodeStart }
            stage.decodeNs += decodeEnd - decodeStart
            stage.chunks++
            stage.ownFrames += end - pos
            stage.contextFrames += contextFrames - (end - pos)
            clock.audioSeconds += sound.size.toDouble() / config.sampleRate
            val deliverStart = System.nanoTime()
            deliver(sound)
            stage.deliverNs += System.nanoTime() - deliverStart
            pos = end
        }
    }

    // STREAMED SOUND'S LEVEL. Piper's own synthesize scales each sentence to its
    // own loudest sample (piper1-gpl voice.py, normalize_audio), which a stream
    // cannot: a piece's end is not made when its start is played. libpiper
    // plays the model's raw sound, and that differs a lot between voices (raw
    // peaks measured: hi_IN-rohan-medium about 0.8, en_US-kathleen-low about
    // 0.2 -- a fifth as loud as Piper's own scaling). So a streamed voice is
    // scaled by the loudest raw sample it has made so far, starting from its
    // split check's: that is a sentence's own peak for its loudest sentence, and
    // nothing clips -- a louder chunk raises it before it is scaled.
    private fun level(voice: Loaded, sound: FloatArray): ShortArray {
        var peak = voice.peak
        for (x in sound) { val a = kotlin.math.abs(x); if (a > peak) peak = a }
        voice.peak = peak
        val out = ShortArray(sound.size)
        if (peak < 1e-8f) return out
        for (i in sound.indices) {
            val x = (sound[i] / peak).coerceIn(-1f, 1f)
            out[i] = (x * 32767f).coerceIn(-32767f, 32767f).toInt().toShort()
        }
        return out
    }

    // ----- the requests -----------------------------------------------------

    // Loads a voice ahead of its first chunk (a language set up on it was asked
    // for, or the service started), so the first word does not wait for the
    // model. A PRELOAD STEPS ASIDE FOR SPEECH: the service starts with up to six
    // of them queued on the synthesis thread, and a request that arrives
    // meanwhile -- the screen reader's first word after a restart -- was queued
    // behind every one (0.3 to 1.1 s each, measured above). A preload that finds
    // a request waiting goes back to the end of the queue, behind it.
    private val speaksWaiting = java.util.concurrent.atomic.AtomicInteger()
    // A VOICE THE ENGINE IS GOING TO SPEAK WITH IS LOADED AND HELD, NOT WARMED UP (owner, 2026-12-23: "warm wali
    // cheez theek nahi lag rahi ... seedha chal jaye ... memory ki dikkat nahi hai"). A cold first word measured 475
    // ms on API 30 and 752 ms on API 34, 87% of it this load, against 40-150 ms once the voice is in memory - so the
    // load must not be on an utterance's path at all. hold() is that load; a held voice is not evicted for room and
    // not closed on memory pressure.
    // EVERY ENABLED LANGUAGE IS HELD, NO CAP AND NO REFUSAL, and what is measured is SAID, not enforced: each voice's
    // added PSS is logged, the set's total is logged by name, and HELD_REFERENCE_FLOOR_BYTES is only a scale in that
    // line - the reference is the larger of the measured floor and twice the memory class, read from the phone,
    // because a fixed number is wrong for a 4 GB and an 8 GB phone at once. It closes nothing and refuses nothing. A
    // voice that cannot be allocated is logged as an ERROR, so a failure looks like one.
    // THE PRICE, SAID PLAINLY: a fatter process is likelier to be reclaimed, and a reclaim costs the full load again
    // for EVERY language at once. The owner took that trade knowingly. The figures (62/64 MB for the first voice,
    // 123-182 MB for the second), the test that produced them and why it is gone, and the whole of the reasoning:
    // CODE_NOTES, "a voice is loaded and held".
    private const val HELD_REFERENCE_FLOOR_BYTES = 400L * 1024 * 1024
    private class HeldScale(val referenceBytes: Long, val totalMb: Long, val classMb: Int, val largeClassMb: Int)
    private fun heldScale(ctx: Context): HeldScale {
        var totalMb = 0L
        var classMb = 0
        var largeMb = 0
        try {
            val am = ContextCompat.getSystemService(ctx, android.app.ActivityManager::class.java)
                ?: throw IllegalStateException("no ActivityManager")
            classMb = am.memoryClass
            largeMb = am.largeMemoryClass
            val info = android.app.ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            totalMb = info.totalMem / 1048576L
        } catch (ex: Throwable) {
            // A READING THAT FAILS LEAVES THE FLOOR IN PLACE AND SAYS SO, rather than quietly
            // pretending the phone is small.
            EasyVoiceLogger.error(EasyVoiceLogger.TAG,
                "piper hold: this phone's memory class could not be read (" + ex.toString() +
                    "), so the reference stays at the " + (HELD_REFERENCE_FLOOR_BYTES / 1048576L) + " MB floor")
        }
        val fromClass = if (classMb > 0) classMb.toLong() * 2L * 1048576L else 0L
        return HeldScale(maxOf(HELD_REFERENCE_FLOOR_BYTES, fromClass), totalMb, classMb, largeMb)
    }
    private val heldOrder = java.util.ArrayDeque<String>()
    // internal, not private: ProducerTraceTest asserts a hold through it, and the one-line isVoiceHeld
    // wrapper that existed only for that test is gone (2026-12-24).
    internal fun isHeld(key: String): Boolean = synchronized(heldOrder) { heldOrder.contains(key) }
    private fun markHeld(key: String) = synchronized(heldOrder) {
        heldOrder.remove(key)
        heldOrder.addLast(key)
    }
    private fun pssKb(): Long {
        val info = android.os.Debug.MemoryInfo()
        android.os.Debug.getMemoryInfo(info)
        return info.totalPss.toLong()
    }
    private fun closeVoice(key: String) {
        val index = loaded.indexOfFirst { it.key == key }
        if (index >= 0) loaded.removeAt(index).close()
    }

    // THE WHOLE ENABLED SET, IN THE LANGUAGE LIST'S ORDER, UP TO THE BUDGET.
    //
    // A HOLD IS POSTED, NOT DONE WHEN IT RETURNS (2026-12-23). It runs on the synthesis
    // thread, so the caller learns nothing from the call itself -- and the producer trace
    // learned it the hard way: the harness held a second voice, slept five seconds, and the
    // utterance still read `loaded@325`, because the hold had not run yet and the request
    // then waited behind it on that same thread. Sleeping is not a signal. `then` runs on the
    // synthesis thread when the last voice is in (or has failed), so a caller that needs to
    // know says so instead of guessing, and isHeld() answers it afterwards.
    @JvmStatic @JvmOverloads fun holdAll(context: Context, keys: List<String>, then: (() -> Unit)? = null) {
        val ctx = context.applicationContext
        val wanted = LinkedHashSet(keys)
        val release = ArrayList<String>()
        synchronized(heldOrder) {
            for (key in heldOrder.toList()) if (!wanted.contains(key)) release.add(key)
            for (key in release) heldOrder.remove(key)
        }
        synthHandler.post {
            try {
                for (old in release) closeVoice(old)
                val baseline = pssKb()
                val scale = heldScale(ctx)
                var spent = 0L
                val held = ArrayList<String>()
                val failed = ArrayList<String>()
                for (key in wanted) {
                    // PSS, because that is what the platform's killer and its trim callbacks
                    // count. Native allocation is printed beside it as the engine's own share,
                    // not as the cost.
                    val before = pssKb()
                    val nativeBefore = android.os.Debug.getNativeHeapAllocatedSize()
                    try {
                        load(ctx, key)
                        ensureEspeak(ctx)
                        // The phrase dictionary is part of holding a pinyin voice: it is what
                        // its first request would otherwise read (ensureZhPhrases).
                        if (configOf(ctx, key)?.phonemeType == "pinyin") ensureZhPhrases(ctx)
                    } catch (ex: Throwable) {
                        // A VOICE THAT CANNOT BE ALLOCATED IS A FAILURE, SAID OUT LOUD (owner,
                        // 2026-12-23): named here with its exception, and named again in the
                        // summary below, so it can never read as a language that is simply
                        // held less.
                        failed.add(key)
                        EasyVoiceLogger.error(EasyVoiceLogger.TAG,
                            "Piper hold " + key + ": " + ex.toString())
                        continue
                    }
                    val cost = (pssKb() - before).coerceAtLeast(0L) * 1024L
                    val nativeCost = (android.os.Debug.getNativeHeapAllocatedSize() - nativeBefore).coerceAtLeast(0L)
                    spent += cost
                    held.add(key)
                    markHeld(key)
                    EasyVoiceLogger.info(EasyVoiceLogger.TAG,
                        "piper hold " + key + ": pss +" + (cost / 1048576L) + " MB (native +" + (nativeCost / 1048576L) +
                            " MB), " + held.size + " held, " + (spent / 1048576L) + " MB pss above the " +
                            (baseline / 1024L) + " MB this process used before the first hold")
                }
                // THE WHOLE SET, BY NAME, WITH WHAT IT COSTS: the decision to hold everything
                // is only honest if the bill is on the record.
                EasyVoiceLogger.info(EasyVoiceLogger.TAG,
                    "piper hold: " + held.size + " of " + wanted.size + " enabled voice(s) held: " +
                        held.joinToString(", ") + " - " + (spent / 1048576L) + " MB pss above the " +
                        (baseline / 1024L) + " MB the process used before the first hold, now " +
                        (pssKb() / 1024L) + " MB pss" +
                        " (reference " + (scale.referenceBytes / 1048576L) + " MB on this phone: " +
                        scale.totalMb + " MB total memory, " + scale.classMb + " MB memory class, " +
                        scale.largeClassMb + " MB large class, floor " +
                        (HELD_REFERENCE_FLOOR_BYTES / 1048576L) + " MB" +
                        (if (spent > scale.referenceBytes) "; past it, held anyway" else "") + ")")
                if (failed.isNotEmpty()) EasyVoiceLogger.error(EasyVoiceLogger.TAG,
                    "piper hold: " + failed.size + " of " + wanted.size + " enabled voice(s) could NOT be held: " +
                        failed.joinToString(", ") + " - every utterance in those languages pays the load, and the " +
                        "error above says why")
            } finally {
                then?.invoke()
            }
        }
    }

    // ONE VOICE, HELD NOW: the language the service is about to speak with, when that language
    // is not in the enabled list it already held (a per-app voice, a stand-in).
    // `then` for the same reason as holdAll's: the load is posted, so a caller that has to
    // know when the voice is really in is told, and does not sleep and hope.
    @JvmStatic @JvmOverloads fun hold(context: Context, key: String, then: (() -> Unit)? = null) {
        val ctx = context.applicationContext
        markHeld(key)
        synthHandler.post {
            try {
                load(ctx, key); ensureEspeak(ctx)
                if (configOf(ctx, key)?.phonemeType == "pinyin") ensureZhPhrases(ctx)
            } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper hold " + key + ": " + ex.toString()) } finally { then?.invoke() }
        }
    }

    // Is this voice resident now? Marked when a hold is accepted, so this answers "the
    // engine is not going to load it on the request path" only once the load has finished;
    // a hold still in flight reports true, which is why the callback above exists.

    @JvmStatic fun preload(context: Context, key: String) {
        val ctx = context.applicationContext
        synthHandler.post(object : Runnable {
            override fun run() {
                if (speaksWaiting.get() > 0) { synthHandler.post(this); return }
                try { load(ctx, key); ensureEspeak(ctx) } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper preload " + key + ": " + ex.toString()) }
            }
        })
    }

    // A voice on the phone that is not split yet (just downloaded, or from a
    // build before streaming): split now, without loading it to speak.
    @JvmStatic fun prepare(context: Context, key: String) {
        val ctx = context.applicationContext
        synthHandler.post {
            // The shared eSpeak NG tables are unpacked now, after the download, so
            // the voice's first word never waits for them (PiperEngine.ensureEspeak).
            try {
                if (configOf(ctx, key)?.phonemeType != "text") ensureEspeak(ctx)
            } catch (ex: Throwable) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper prepare " + key + ", eSpeak NG data: " + ex.toString())
            }
            try {
                if (PiperVoices.splitInfo(ctx, key) != null) return@post
                if (!PiperVoices.modelFile(ctx, key).isFile) return@post
                // A voice whose split failed reads whole and is not split again;
                // whether ONNX Runtime can open it at all is asked on the split
                // thread (checkOpens).
                if (PiperVoices.splitFailed(ctx, key)) {
                    splitThread.post { checkOpens(ctx, key) }
                    return@post
                }
                val config = configOf(ctx, key) ?: return@post
                scheduleSplit(ctx, key, config)
            } catch (ex: Throwable) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper prepare " + key + ": " + ex.toString())
            }
        }
    }

    @JvmStatic fun speak(context: Context, request: Request) {
        val ctx = context.applicationContext
        speaksWaiting.incrementAndGet()
        synthHandler.post {
            speaksWaiting.decrementAndGet()
            synthesize(ctx, request)
        }
    }

    private fun synthesize(ctx: Context, request: Request) {
        if (dead(request)) return
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) {
            "Piper speaking " + request.key + " on " + Runtime.getRuntime().availableProcessors() + " cores"
        }
        val stage = Stages()
        stage.order = request.order
        stages = stage
        try {
            val loadStart = System.nanoTime()
            val voice = load(ctx, request.key)
            stage.loadNs = System.nanoTime() - loadStart
            if (voice == null) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper voice " + request.key + " is not on the phone")
                request.listener.onError(request.id, TextToSpeech.ERROR_NOT_INSTALLED_YET)
                return
            }
            val lengthScale = voice.config.lengthScale / request.rate.coerceIn(0.1f, 6f)
            val clock = StreamClock(voice.secondsPerFrame)
            val phonemesStart = System.nanoTime()
            val phonemes = phonemize(ctx, voice.config, request.text, voice.key)
            val pieces = pieces(voice.config, phonemes)
            stage.phonemesNs = System.nanoTime() - phonemesStart
            stage.pieces = pieces.size
            for ((index, piece) in pieces.withIndex()) {
                if (dead(request)) return
                if (voice.decoder != null) {
                    streamPiece(voice, piece, lengthScale, request, clock, request.speaker, index == pieces.lastIndex, stage) { sound ->
                        val pcm = level(voice, sound)
                        if (!playPiece(request, voice.config.sampleRate, pcm)) { stopRequest(request); throw InterruptedException() }
                    }
                    continue
                }
                val inferStart = System.nanoTime()
                val pcm = infer(voice, piece, lengthScale, request, request.speaker)
                stage.decodeNs += System.nanoTime() - inferStart
                stage.chunks++
                if (!playPiece(request, voice.config.sampleRate, pcm)) { stopRequest(request); return }
            }
            // THE VOICE REMEMBERS THIS REQUEST'S SPEED, NOT THE SLOWEST IT HAS EVER BEEN (2026-12-27). A running
            // maximum is a ratchet: one throttled paragraph would keep the first chunk at libpiper's 32 for the
            // life of the process, and the first chunk is the one thing a fast decoder can have smaller. Each
            // request replaces it with its own slowest chunk, which is what tools/verify/streamsched's driver has
            // always assumed the engine keeps.
            if (voice.decoder != null && clock.slowest > 0.0) voice.secondsPerFrame = clock.slowest
            stage.frameMs = voice.secondsPerFrame * 1000.0
            // THIS VOICE IS THE ONE THE COPY BELONGS TO, once it has actually spoken: the first utterance pays the
            // cold load as it always did, and the copy is ready for the next one (and for the next process start,
            // which is where a cold load is met).
            spokenThisProcess.add(request.key)
            if (!PiperVoices.encoderOrtIsCurrent(ctx, request.key, runtimeId())) scheduleEncoderOrt(ctx, request.key)
            endRequest(request)
        } catch (ex: InterruptedException) {
            // stopped while it ran
        } catch (ex: Throwable) {
            if (dead(request)) return
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper could not speak with " + request.key + ": " + ex.toString())
            // A request the service carries itself has no track to fail on: the
            // error goes straight to the listener, as the player's would.
            if (request.sink != null) request.listener.onError(request.id, TextToSpeech.ERROR_SYNTHESIS)
            else player.fail(request, TextToSpeech.ERROR_SYNTHESIS)
        }
    }

    // ONE PIECE OF A REQUEST'S SOUND, AND THE END OF IT. A request with a sink
    // (EasyVoiceTtsService's direct path) is written there instead of the player:
    // the PCM as it is made, at the voice's own rate, and false when the other
    // end cannot take it. Its end is the listener's, dispatched here -- a request
    // with a sink has no track, so there is no marker to come.
    private fun playPiece(request: Request, rate: Int, pcm: ShortArray): Boolean {
        val sink = request.sink
        if (sink == null) {
            val t = System.nanoTime()
            player.play(request, rate, pcm)
            return true
        }
        val t = System.nanoTime()
        val took = sink(pcm, rate)
        return took
    }
    private fun endRequest(request: Request) {
        if (request.sink == null) { player.end(request); return }
        if (dead(request)) return
        request.listener.onDone(request.id)
    }
    // THE OTHER END CANNOT TAKE ANY MORE OF THIS REQUEST'S SOUND. A request that
    // was stopped needs nothing -- the service's own stop ended its utterance --
    // but any other one must end with a callback of some kind, or the screen
    // reader's one synthesis thread waits for one that never comes (the hang
    // EasyVoiceTtsService's exits are all shaped around).
    private fun stopRequest(request: Request) {
        if (request.sink == null) return
        if (dead(request)) return
        request.listener.onError(request.id, TextToSpeech.ERROR_SYNTHESIS)
    }

    // Ends every request up to `order`, at once: a running inference is told to
    // terminate, and the player pauses the track (a write in progress returns)
    // and flushes what was written. A newer utterance's sound is not touched.
    @JvmStatic fun stop(order: Long) {
        player.markStopped(order)
        synchronized(runLock) {
            try { if (currentRunOrder <= order) currentRun?.setTerminate(true) } catch (_: Throwable) {}
        }
        player.stop(order)
    }

    // A request queued ahead (held) may be heard now: the chunk in front of it
    // has ended (the speak pipeline's promote). Heard at once when its first
    // sound is made, which it usually is.
    @JvmStatic fun startHeld(request: Request) {
        request.letPlay()
        player.poke()
    }

    // A request queued ahead is taken back (the chunk in front failed, or the
    // engine of the chunk in front died): its inference ends if it runs, and
    // nothing of it is heard. Only this request: its utterance goes on.
    @JvmStatic fun cancel(request: Request) {
        request.takeBack()
        synchronized(runLock) {
            try { if (currentRunRequest === request) currentRun?.setTerminate(true) } catch (_: Throwable) {}
        }
        player.drop(request)
    }

    // The voice is being deleted: it is unloaded here, and `then` (the folder's
    // deletion, PiperVoices.delete) runs on the split thread after any split of
    // the voice in flight -- a split writes its two halves into the voice's
    // folder, and one still writing while the folder was deleted left a folder
    // of tens of megabytes that no list showed.
    @JvmStatic fun forget(key: String, then: () -> Unit) {
        synthHandler.post {
            val index = loaded.indexOfFirst { it.key == key }
            if (index >= 0) loaded.removeAt(index).close()
            // Downloaded again later, it is split again.
            splitTried.remove(key)
            splitThread.post { then() }
        }
    }

    // Memory is short: the voices are unloaded (the next chunk loads its own).
    @JvmStatic fun trim() {
        synthHandler.post {
            // THE HEBREW FRONTEND GOES TOO (2026-12-26): 21.3 MB of model that no loaded voice needs until the
            // next Hebrew word, which is exactly the memory this callback is about. It is reopened on that word.
            forgetNakdimon()
            // A HELD VOICE STAYS (hold). Memory pressure used to close every voice, so
            // the next utterance after it paid the whole load again - the cold/warm
            // split the owner does not want to exist. The voices nobody is going to
            // speak with still go: that is the memory the pressure is about.
            val keep = ArrayList<Loaded>(loaded.size)
            for (voice in loaded) if (isHeld(voice.key)) keep.add(voice) else voice.close()
            loaded.clear()
            loaded.addAll(keep)
        }
    }

    // The service is going: nothing of its utterances is left playing, nothing
    // kept loaded. `through`: the instance's own last order (the service's
    // orderOf(-1)) -- not every order there is: the stop mark is the player's,
    // for the life of the process, and a later service instance in the same
    // process speaks with orders above this one's (until 2026-12-02 it stopped
    // through Long.MAX_VALUE - 1, and every later instance's Piper chunks were
    // taken as stopped: silent until the process died).
    @JvmStatic fun release(through: Long) {
        stop(through)
        trim()
        player.release()
    }
}
