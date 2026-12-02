package com.sachinbaria.easyvoice

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.media.AudioAttributes
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.os.HandlerCompat
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.nio.ShortBuffer
import java.text.Normalizer
import java.util.zip.ZipInputStream
import org.json.JSONObject

// eSpeak NG, which turns text into the phonemes a Piper voice reads
// (app/src/main/cpp/piper_bridge.c). Loaded the first time a Piper voice speaks.
object PiperNative {
    init { System.loadLibrary("easyvoicepiper") }
    @JvmStatic external fun espeakInit(dir: ByteArray): Int
    @JvmStatic external fun espeakVoice(name: ByteArray): Int
    @JvmStatic external fun espeakPhonemes(text: ByteArray): ByteArray?
}

// ==========================================================================
//  A PIPER VOICE SPEAKING (owner, 2026-11-25: "inbuild hi Rakhna Hai").
//
//  TEXT TO SOUND, as Piper itself does it -- OHF-Voice/piper1-gpl's
//  phonemize_espeak.py, phoneme_ids.py and voice.py, read in piper-tts 1.8.0:
//   1. eSpeak NG gives the text's IPA phonemes clause by clause, each with its
//      terminator and whether it ends a sentence (piper_bridge.c);
//   2. every "(xx)" language-switch flag is removed, the terminator appended
//      (and a space after , : ;), and the string split into code points after
//      NFD; a sentence end closes a sentence; the voice's vowel clusters are
//      joined back;
//   3. each sentence becomes ids: ^ _ then each phoneme's ids followed by _,
//      then $ (a phoneme the voice does not know is skipped);
//   4. the model runs on them (ONNX Runtime): input, input_lengths, scales =
//      [noise_scale, length_scale, noise_w] from the voice's config, and sid
//      for a voice with several speakers;
//   5. the sound is scaled to its own peak, clipped, and made 16-bit.
//  ONE difference, on the owner's word: the sentences of a chunk are not read
//  one by one but JOINED, as Piper's training joins them (see pieces).
//  Deliberately not taken from Piper: [[ phonemes ]] blocks in the text (a
//  screen reader's text is text: wiki markup would be read as phonemes), and
//  Arabic's diacritizer (another model; Arabic reads without it).
//
//  THE SOUND IS PLAYED HERE, AND IT HAS TO BE: by the in-app player
//  (InAppPlayer.kt, which says why), its end an EVENT -- the track's marker at
//  the chunk's last frame, no clock.
//
//  Two threads: "EasyVoicePiper" turns text into sound (and loads voices), and
//  the player's "EasyVoicePiperPlay" writes the sound and receives the marker,
//  so a long chunk's next piece is made while this one plays.
//
//  STOP is by ORDER: every request carries the utterance's order (rising, also
//  across service instances), and stop(order) ends every request up to it -- a
//  running inference is told to terminate, the track is paused and flushed --
//  while a newer utterance's request is left alone.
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
        val speaker: Long = -1L
    ) : InAppPlayer.Item {
        // Piper makes the whole rate itself (length_scale).
        override val speed: Float get() = 1f
    }

    // A voice's configuration: a Piper voice's .onnx.json, or (`vits`) what a
    // Ninada voice is (VitsVoices.spec) -- its noise as its own library speaks
    // it: Ninada's engine.stream (0.40, English 0.56 and its duration noise
    // 0.56 x 1.1), length 1.
    private class Config(json: JSONObject, val vits: VitsVoices.Spec? = null) {
        val sampleRate: Int = vits?.sampleRate ?: json.getJSONObject("audio").getInt("sample_rate")
        val numSpeakers: Int = if (vits != null) 1 else json.optInt("num_speakers", 1)
        val espeakVoice: String = json.optJSONObject("espeak")?.optString("voice", "") ?: ""
        val phonemeType: String = if (vits != null) "vits" else PiperVoices.phonemeType(json)
        private val inference: JSONObject? = json.optJSONObject("inference")
        val noiseScale: Float = when (vits?.family) {
            VitsVoices.Family.NINADA -> if (vits.lang == "en") 0.56f else 0.40f
            null -> (inference?.optDouble("noise_scale", 0.667) ?: 0.667).toFloat()
        }
        val lengthScale: Float = if (vits != null) 1f else (inference?.optDouble("length_scale", 1.0) ?: 1.0).toFloat()
        val noiseW: Float = when (vits?.family) {
            VitsVoices.Family.NINADA -> if (vits.lang == "en") minOf(0.80f, 0.56f * 1.10f) else 0f
            null -> (inference?.optDouble("noise_w", 0.8) ?: 0.8).toFloat()
        }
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

    // Everything up to this order is stopped.
    private fun stopped(order: Long) = player.stopped(order)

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
    private var espeakVoiceSet: String? = null
    // The inference running now, so stop can end it. Set, used and closed under
    // runLock: a terminate sent to options already closed would reach freed
    // native memory.
    private val runLock = Any()
    private var currentRun: OrtSession.RunOptions? = null
    private var currentRunOrder = Long.MIN_VALUE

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
    //  - No arena and no memory pattern: a voice's inputs change length with
    //    every text, and an arena keeps the largest one's memory for the life of
    //    the process -- this process, which the screen reader needs.
    //  - EXCEPT A SPLIT VOICE'S DECODER (`keepWorkingMemory`; owner, 2026-12-02:
    //    "phone ki memory se bilkul najdeek ... Karnal se bilkul najdi Ho Taki
    //    fast chale", Ninada's first; then, the same day, "Jaise abhi yah fast
    //    Kiya Hai Vaisa Sab Kuchh fast kar do ... Ram jyada hi hai", Piper's).
    //    Without an arena every run asks the kernel for fresh pages for its
    //    working memory and frees them after it: measured, Ninada studio, x86 4
    //    threads, 14.5 s of speech in six chunks -- 412,451 page faults (1.6 GB of
    //    pages the kernel zero-filled) and 2,396 ms; with the arena 0 page faults
    //    and 2,046-2,060 ms (14-15% faster; mobile 818 -> 733 ms). Piper's
    //    hi_IN-rohan-medium, 15.8 s of speech in six chunks: 268-275 ms without,
    //    228-239 ms with (13% less; 13,792-17,248 page faults a 288-frame chunk
    //    without, 0 with); a request's first chunk -- what a swipe waits for --
    //    14-15 ms either way. The kept memory is given back to the kernel at the
    //    end of each request (runStoppable's `giveBack`): RAM while speaking, Ninada
    //    +87 MB against +60, Piper +86-94 against +32-52; after it +34 against
    //    +24 and +40-49 against +32-35 -- not the arena's +112 MB for good. The
    //    ENCODER keeps the old way: measured, it gains nothing (Piper's, a stream
    //    of labels: 20.2-21.4 ms in all three ways, 0 page faults either way).
    //    Where the file is makes no difference: the same decoder from its file
    //    and from bytes already in RAM ran 2,452 and 2,567 ms (a model is read
    //    into memory once, when it loads).
    //  - No spinning: after a run ONNX Runtime's threads otherwise busy-wait for
    //    the next one, and a split voice's two models each have their own: the
    //    decoder's first chunk then waited for the encoder's spinning threads
    //    (measured, x86 4 cores, hi_IN-rohan-medium, a new 1-9 word label each
    //    time: first chunk 43 ms spinning, 15 ms not). On a phone it also spends
    //    battery for nothing.
    private fun sessionOptions(threads: Int, keepWorkingMemory: Boolean = false): OrtSession.SessionOptions {
        val options = OrtSession.SessionOptions()
        try {
            options.setIntraOpNumThreads(threads)
            options.setInterOpNumThreads(1)
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            options.setCPUArenaAllocator(keepWorkingMemory)
            options.setMemoryPatternOptimization(false)
            options.addConfigEntry("session.intra_op.allow_spinning", "0")
            options.addConfigEntry("session.inter_op.allow_spinning", "0")
        } catch (ex: Throwable) { options.close(); throw ex }
        return options
    }
    private fun speakingThreads(): Int = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)

    private fun createSession(file: java.io.File, threads: Int, keepWorkingMemory: Boolean = false): OrtSession {
        val options = sessionOptions(threads, keepWorkingMemory)
        try { return environment().createSession(file.absolutePath, options) } finally { options.close() }
    }

    // ----- a key's files: a Piper voice's (PiperVoices), or a Ninada voice's
    // (VitsVoices: keys "ninada-...") -----------------------------------------
    private fun isVits(key: String): Boolean = VitsVoices.familyOfKey(key) != null
    private fun modelFileOf(ctx: Context, key: String): File = if (isVits(key)) VitsVoices.modelFile(ctx, key) else PiperVoices.modelFile(ctx, key)
    private fun encoderFileOf(ctx: Context, key: String): File = if (isVits(key)) VitsVoices.encoderFile(ctx, key) else PiperVoices.encoderFile(ctx, key)
    private fun decoderFileOf(ctx: Context, key: String): File = if (isVits(key)) VitsVoices.decoderFile(ctx, key) else PiperVoices.decoderFile(ctx, key)
    private fun splitInfoOf(ctx: Context, key: String): PiperVoices.SplitInfo? = if (isVits(key)) VitsVoices.splitInfo(ctx, key) else PiperVoices.splitInfo(ctx, key)
    private fun splitInfoFileOf(ctx: Context, key: String): File = if (isVits(key)) VitsVoices.splitInfoFile(ctx, key) else PiperVoices.splitInfoFile(ctx, key)
    private fun splitFailedOf(ctx: Context, key: String): Boolean = if (isVits(key)) VitsVoices.splitFailed(ctx, key) else PiperVoices.splitFailed(ctx, key)
    private fun markSplitFailedOf(ctx: Context, key: String) { if (isVits(key)) VitsVoices.markSplitFailed(ctx, key) else PiperVoices.markSplitFailed(ctx, key) }
    private fun writeSplitInfoOf(ctx: Context, key: String, info: PiperVoices.SplitInfo) { if (isVits(key)) VitsVoices.writeSplitInfo(ctx, key, info) else PiperVoices.writeSplitInfo(ctx, key, info) }
    private fun calibrationTextOf(ctx: Context, key: String): String = if (isVits(key)) VitsVoices.calibrationText(ctx, key) else PiperVoices.calibrationText(ctx, key)

    // A voice's configuration, or null when it cannot be spoken here.
    private fun configOf(ctx: Context, key: String): Config? {
        if (isVits(key)) return VitsVoices.spec(key)?.let { Config(JSONObject(), it) }
        val configFile = PiperVoices.configFile(ctx, key)
        if (!configFile.isFile) return null
        val config = Config(JSONObject(configFile.readText()))
        if (config.idMap.isEmpty() || config.phonemeType !in setOf("espeak", "text")) {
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
        val split = splitInfoOf(ctx, key)
        val made = if (split != null) {
            val encoder = createSession(encoderFileOf(ctx, key), speakingThreads())
            val decoder = try { createSession(decoderFileOf(ctx, key), speakingThreads(), keepWorkingMemory = true) } catch (ex: Throwable) { encoder.close(); throw ex }
            Loaded(key, config, null, encoder, decoder, split, decoderKeepsMemory = true)
        } else {
            val model = modelFileOf(ctx, key)
            if (!model.isFile) return null
            Loaded(key, config, createSession(model, speakingThreads()))
        }
        loaded.add(0, made)
        while (loaded.size > keepLoaded()) loaded.removeAt(loaded.size - 1).close()
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Piper voice " + key + (if (split != null) " (streamed)" else "") + " loaded in " + (android.os.SystemClock.uptimeMillis() - started) + " ms" }
        if (split == null) scheduleSplit(ctx, key, config)
        return made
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
        if (splitFailedOf(ctx, key) || !splitTried.add(key)) return
        val ids = try {
            piecesFor(ctx, config, calibrationTextOf(ctx, key)).firstOrNull()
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
        val model = modelFileOf(ctx, key)
        val encoderFile = encoderFileOf(ctx, key)
        val decoderFile = decoderFileOf(ctx, key)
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
            writeSplitInfoOf(ctx, key, PiperVoices.SplitInfo(peak, result.float16))
            model.delete()
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Piper voice " + key + " split for streaming in " + (android.os.SystemClock.uptimeMillis() - started) + " ms (largest difference " + worst + ")" }
            // The whole model in memory goes; the next chunk loads the halves.
            synthHandler.post {
                val index = loaded.indexOfFirst { it.key == key && it.session != null }
                if (index >= 0) loaded.removeAt(index).close()
            }
        } catch (ex: Throwable) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper voice " + key + " cannot stream, it reads whole: " + ex.toString())
            encoderFile.delete()
            decoderFile.delete()
            splitInfoFileOf(ctx, key).delete()
            if (model.isFile) markSplitFailedOf(ctx, key)
        }
    }

    // eSpeak NG's data comes with the app (assets/piper/espeak-ng-data.zip) and
    // is unpacked into files/piper/espeak once per version of it.
    private fun ensureEspeak(ctx: Context): Boolean {
        if (espeakReady) return true
        val dir = File(ctx.filesDir, "piper/espeak")
        val stamp = File(dir, "version")
        val wanted = ctx.assets.open("piper/espeak-ng-data.version").use { it.readBytes().decodeToString().trim() }
        if (!stamp.isFile || stamp.readText().trim() != wanted) {
            dir.deleteRecursively()
            dir.mkdirs()
            val base = dir.canonicalPath + File.separator
            ZipInputStream(ctx.assets.open("piper/espeak-ng-data.zip").buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val out = File(dir, entry.name)
                    if (!out.canonicalPath.startsWith(base)) continue
                    if (entry.isDirectory) { out.mkdirs(); continue }
                    out.parentFile?.mkdirs()
                    out.outputStream().use { zip.copyTo(it) }
                }
            }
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
    private fun phonemize(ctx: Context, config: Config, text: String): List<List<String>> {
        if (config.phonemeType == "text") return listOf(codePoints(Normalizer.normalize(text, Normalizer.Form.NFD)))
        if (!ensureEspeak(ctx)) throw IllegalStateException("eSpeak NG is not ready")
        if (espeakVoiceSet != config.espeakVoice) {
            val set = PiperNative.espeakVoice(config.espeakVoice.toByteArray(Charsets.UTF_8))
            if (set != 0) throw IllegalStateException("eSpeak NG has no voice " + config.espeakVoice + " (" + set + ")")
            espeakVoiceSet = config.espeakVoice
        }
        // A NUL would end the C string early.
        val bytes = PiperNative.espeakPhonemes(text.replace('\u0000', ' ').toByteArray(Charsets.UTF_8))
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

    private fun ids(config: Config, phonemes: List<String>): LongArray {
        val out = ArrayList<Long>(phonemes.size * 2 + 3)
        fun put(symbol: String) { config.idMap[symbol]?.forEach { out.add(it.toLong()) } }
        put("^"); put("_")
        for (phoneme in phonemes) {
            if (!config.idMap.containsKey(phoneme)) continue
            put(phoneme); put("_")
        }
        put("$")
        return out.toLongArray()
    }

    // ONE CHUNK, ONE PIECE (owner, 2026-11-25: "hamara Easy Voice break kar raha
    // tha vah theek tha ... voice ke liye tukra wala logic nahin sahi hai"). Easy
    // Voice already cuts the text by language; a chunk is not cut again into
    // sentences. Its sentences' ids are JOINED and the model reads them at once --
    // exactly the form Piper's own training gives a text of several sentences
    // (piper1-gpl train/vits/dataset.py: itertools.chain of phonemes_to_ids of
    // each sentence, each with its own ^ _ ... $). Measured with hi_IN-rohan-
    // medium: sentence by sentence put about half a second of the model's own
    // silence at every sentence end (160 Hindi characters: 16.7 s of speech
    // against 12.9 s joined); joined, the pauses are the ones it learned.
    //
    // UP TO MAX_IDS. One reading costs time before the first word and memory
    // for as long as it runs, both growing with its length (x86, 4 threads,
    // joined: 160 characters 0.60 s and +245 MB; 470 characters 1.97 s and
    // +665 MB; 800 characters 5.05 s and +943 MB -- a phone is slower, and that
    // memory is in the process the screen reader depends on). So a chunk longer
    // than that -- a long message, a page -- is read in pieces at its sentence
    // ends, each piece made while the one before plays. A sentence is never cut
    // (it is read whole, as Piper reads it) unless it alone is longer than
    // MAX_SENTENCE_IDS -- text with no sentence end, which Piper would read at
    // once whatever its length -- and then at its last clause mark (, ; :) or
    // space. So a chunk has more pieces than Piper's own sentences only for such
    // a sentence, and a label, a notification or a short message is one piece.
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

    // A chunk's pieces of model input: Piper's phonemes and ids, or Ninada's
    // characters (VitsText.kt).
    private fun piecesFor(ctx: Context, config: Config, text: String): List<LongArray> {
        val vits = config.vits ?: return pieces(config, phonemize(ctx, config, text))
        return when (vits.family) {
            VitsVoices.Family.NINADA -> NinadaText.pieces(text, vits.lang)
        }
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
    // A Ninada voice's inputs: input_ids and scales = [length_scale, noise,
    // duration noise] (its engine.stream).
    private fun inputsFor(config: Config, ids: LongArray, scales: FloatArray, made: Tensors, speaker: Long = -1L): Map<String, OnnxTensor> {
        val environment = environment()
        val inputs = HashMap<String, OnnxTensor>()
        when (config.vits?.family) {
            VitsVoices.Family.NINADA -> {
                inputs["input_ids"] = made.add(OnnxTensor.createTensor(environment, LongBuffer.wrap(ids), longArrayOf(1, ids.size.toLong())))
                inputs["scales"] = made.add(OnnxTensor.createTensor(environment, FloatBuffer.wrap(floatArrayOf(scales[1], scales[0], scales[2])), longArrayOf(3)))
                return inputs
            }
            null -> {}
        }
        inputs["input"] = made.add(OnnxTensor.createTensor(environment, LongBuffer.wrap(ids), longArrayOf(1, ids.size.toLong())))
        inputs["input_lengths"] = made.add(OnnxTensor.createTensor(environment, LongBuffer.wrap(longArrayOf(ids.size.toLong())), longArrayOf(1)))
        inputs["scales"] = made.add(OnnxTensor.createTensor(environment, FloatBuffer.wrap(scales), longArrayOf(3)))
        if (config.numSpeakers > 1) inputs["sid"] = made.add(speakerTensor(config, speaker))
        return inputs
    }
    private fun speakerTensor(config: Config, speaker: Long): OnnxTensor =
        OnnxTensor.createTensor(environment(), LongBuffer.wrap(longArrayOf(if (speaker in 0 until config.numSpeakers) speaker else config.defaultSpeaker)), longArrayOf(1))

    // A run that stop(order) can end: its RunOptions are where stop finds them
    // (set, used and closed under runLock). `order` null: a run nothing stops.
    // `giveBack`: the session's kept working memory (its arena -- only a session
    // made with keepWorkingMemory has one: ONNX Runtime refuses the run
    // otherwise) goes back to the kernel when this run ends.
    private fun runStoppable(session: OrtSession, inputs: Map<String, OnnxTensor>, order: Long?, giveBack: Boolean = false): OrtSession.Result {
        if (order == null) return session.run(inputs)
        val run = OrtSession.RunOptions()
        try {
            if (giveBack) run.addRunConfigEntry("memory.enable_memory_arena_shrinkage", "cpu:0")
            synchronized(runLock) { currentRun = run; currentRunOrder = order }
            // A stop that came while the run was being set up.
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

    // One piece of sound from the whole model (Piper's phoneme_ids_to_audio and
    // the steps after it: scaled to its own loudest sample, clipped, 16-bit).
    private fun infer(voice: Loaded, ids: LongArray, lengthScale: Float, order: Long, speaker: Long = -1L): ShortArray {
        val session = voice.session ?: throw IllegalStateException("not a whole model")
        val floats = Tensors().use { made ->
            runStoppable(session, inputsFor(voice.config, ids, floatArrayOf(voice.config.noiseScale, lengthScale, voice.config.noiseW), made, speaker), order).use { floatsOf(it) }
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

    // One request's clock (libpiper's stream_* fields): when its first chunk was
    // ready, how much sound it has made since, the decoder's last speed, and how
    // much sound one latent frame makes (hop / sample rate).
    //
    // A HEAVY DECODER NEVER GOES INTO libpiper's SPIRAL (owner, 2026-12-02:
    // Ninada "बड़े-बड़े text per chal Nahin Raha ... Atak Atak Ke Chalti Hai", then
    // "Jo run time per Kam Nahin kar raha hai ... sab Kuchh Sahi kar do").
    // libpiper sizes a chunk so that making it takes half the sound not yet
    // played, at least 24 frames -- and every chunk decodes 16 frames of context
    // on each side, so a 24-frame chunk decodes 56 (2.3x its own). With a
    // decoder that makes a frame in r of the frame's own time, the buffer of a
    // 32-frame start is too small for libpiper's rule once r passes 1/3, the
    // chunks fall to 24, and from r above 24/56 = 0.43 every one of them takes
    // longer to make than to play: a gap after every quarter second -- the
    // stutter. (Measured, x86, per second of speech: Piper medium 0.03 s,
    // Ninada Fast 0.08, Ninada Studio 0.22 -- 0.63 to 0.74 on one thread; a
    // phone is slower, so Studio can cross 0.43 there.)
    //
    // So before each chunk the rest of the piece is played through on paper,
    // with the decoder's last speed (`outcome`): with libpiper's chunks, and
    // with chunks that keep up (`keepUp`: the smallest made in at most
    // STREAM_KEEP_UP of its own playing time, (n + 32) r <= 0.8 n; when that
    // one is not ready before the sound runs out, one chunk large enough that
    // the ones after it follow without a gap, r (keepUp + 32) -- one pause
    // instead of a pause every chunk; a decoder slower than 0.8 of real time
    // takes the largest chunk, the least context made again). libpiper's chunk
    // is taken whenever its way leaves no gap, or no more gaps and silence than
    // the other way. For r <= 0.34 keepUp is at most 24 and the two ways are
    // the same: a fast voice -- every Piper voice measured -- streams exactly as
    // libpiper.
    private class StreamClock {
        var started = false
        var startNanos = 0L
        var audioSeconds = 0.0
        var secondsPerFrame = 0.0
        var frameSeconds = 0.0
        // `remaining`: the frames of the piece not made yet.
        fun nextFrames(remaining: Int): Int {
            if (!started || secondsPerFrame <= 0.0) return STREAM_FIRST_CHUNK_FRAMES
            val elapsed = (System.nanoTime() - startNanos) / 1e9
            val buffered = audioSeconds - elapsed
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
    private fun decodeRange(decoder: OrtSession, config: Config, z: Latent, from: Int, to: Int, order: Long?, speaker: Long = -1L, giveBack: Boolean = false): FloatArray {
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
            runStoppable(decoder, inputs, order, giveBack).use { floatsOf(it) }
        }
    }

    // One chunk, frames [start, end), decoded with its context on both sides and
    // only its own samples kept (libpiper: "Keep only the samples belonging to
    // [start, end)").
    private fun decodeChunk(decoder: OrtSession, config: Config, z: Latent, start: Int, end: Int, order: Long?, speaker: Long = -1L, giveBack: Boolean = false): FloatArray {
        val from = maxOf(0, start - STREAM_CONTEXT_FRAMES)
        val to = minOf(z.frames, end + STREAM_CONTEXT_FRAMES)
        val sound = decodeRange(decoder, config, z, from, to, order, speaker, giveBack)
        val offset = minOf(sound.size, (start - from) * config.hopLength)
        val count = minOf(sound.size - offset, (end - start) * config.hopLength)
        return sound.copyOfRange(offset, offset + count)
    }

    // One piece of a split voice: the encoder once, then the decoder chunk by
    // chunk, each chunk's raw sound handed on (`deliver`) as soon as it is made,
    // so the first word is heard while the rest is still being made. The last
    // chunk of a request's last piece (`lastPiece`) gives a kept decoder memory
    // back (sessionOptions).
    private fun streamPiece(voice: Loaded, ids: LongArray, lengthScale: Float, order: Long, clock: StreamClock, speaker: Long, lastPiece: Boolean, deliver: (FloatArray) -> Unit) {
        val encoder = voice.encoder ?: throw IllegalStateException("not a split voice")
        val decoder = voice.decoder ?: throw IllegalStateException("not a split voice")
        val config = voice.config
        val z = Tensors().use { made ->
            runStoppable(encoder, inputsFor(config, ids, floatArrayOf(config.noiseScale, lengthScale, config.noiseW), made, speaker), order)
                .use { Latent.of(it, voice.float16) }
        }
        clock.frameSeconds = config.hopLength.toDouble() / config.sampleRate
        var pos = 0
        while (pos < z.frames) {
            if (stopped(order)) throw InterruptedException()
            val end = minOf(z.frames, pos + clock.nextFrames(z.frames - pos))
            val decodeStart = System.nanoTime()
            val sound = decodeChunk(decoder, config, z, pos, end, order, speaker, lastPiece && end >= z.frames && voice.decoderKeepsMemory)
            val decodeEnd = System.nanoTime()
            val contextFrames = minOf(z.frames, end + STREAM_CONTEXT_FRAMES) - maxOf(0, pos - STREAM_CONTEXT_FRAMES)
            clock.secondsPerFrame = (decodeEnd - decodeStart) / 1e9 / contextFrames.coerceAtLeast(1)
            if (!clock.started) { clock.started = true; clock.startNanos = decodeEnd }
            clock.audioSeconds += sound.size.toDouble() / config.sampleRate
            deliver(sound)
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
    @JvmStatic fun preload(context: Context, key: String) {
        val ctx = context.applicationContext
        synthHandler.post(object : Runnable {
            override fun run() {
                if (speaksWaiting.get() > 0) { synthHandler.post(this); return }
                try { load(ctx, key); if (!isVits(key)) ensureEspeak(ctx) } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper preload " + key + ": " + ex.toString()) }
            }
        })
    }

    // A voice on the phone that is not split yet (just downloaded, or from a
    // build before streaming): split now, without loading it to speak.
    @JvmStatic fun prepare(context: Context, key: String) {
        val ctx = context.applicationContext
        synthHandler.post {
            try {
                if (splitInfoOf(ctx, key) != null || !modelFileOf(ctx, key).isFile) return@post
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
        if (stopped(request.order)) return
        try {
            val voice = load(ctx, request.key)
            if (voice == null) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper voice " + request.key + " is not on the phone")
                request.listener.onError(request.id, TextToSpeech.ERROR_NOT_INSTALLED_YET)
                return
            }
            val lengthScale = voice.config.lengthScale / request.rate.coerceIn(0.1f, 6f)
            val clock = StreamClock()
            val pieces = piecesFor(ctx, voice.config, request.text)
            for ((index, piece) in pieces.withIndex()) {
                if (stopped(request.order)) return
                if (voice.decoder != null) {
                    streamPiece(voice, piece, lengthScale, request.order, clock, request.speaker, index == pieces.lastIndex) { sound ->
                        val pcm = level(voice, sound)
                        player.play(request, voice.config.sampleRate, pcm)
                    }
                    continue
                }
                val pcm = infer(voice, piece, lengthScale, request.order, request.speaker)
                player.play(request, voice.config.sampleRate, pcm)
            }
            player.end(request)
        } catch (ex: InterruptedException) {
            // stopped while it ran
        } catch (ex: Throwable) {
            if (stopped(request.order)) return
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper could not speak with " + request.key + ": " + ex.toString())
            player.fail(request, TextToSpeech.ERROR_SYNTHESIS)
        }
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

    // The voice was deleted: it is unloaded.
    @JvmStatic fun forget(key: String) {
        synthHandler.post {
            val index = loaded.indexOfFirst { it.key == key }
            if (index >= 0) loaded.removeAt(index).close()
            // Downloaded again later, it is split again.
            splitTried.remove(key)
        }
    }

    // Memory is short: the voices are unloaded (the next chunk loads its own).
    @JvmStatic fun trim() {
        synthHandler.post {
            for (voice in loaded) voice.close()
            loaded.clear()
        }
    }

    // The service is going: nothing is left playing, nothing kept loaded.
    @JvmStatic fun release() {
        stop(Long.MAX_VALUE - 1)
        trim()
        player.release()
    }
}
