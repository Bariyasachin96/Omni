package com.sachinbaria.easyvoice

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.PlaybackParams
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.os.HandlerCompat
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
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
//  THE SOUND IS PLAYED HERE, AND IT HAS TO BE. Every other engine plays its own
//  audio and tells us when it is done; Piper is not another app, and the
//  utterance's SynthesisCallback cannot carry it in order with other engines'
//  chunks (one start() per utterance, one sample rate, and no "played" signal).
//  So a Piper chunk plays on our own AudioTrack, and its end is an EVENT: the
//  track's marker at the chunk's last frame (onMarkerReached) -- no clock.
//
//  Two threads: "EasyVoicePiper" turns text into sound (and loads voices), and
//  "EasyVoicePiperPlay" writes the sound and receives the marker, so a long
//  chunk's next piece is made while this one plays.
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
        val pitch: Float,
        val volume: Float,
        val attributes: AudioAttributes,
        val order: Long,
        val id: String,
        val listener: UtteranceProgressListener
    )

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
    }

    private class Loaded(val key: String, val config: Config, val session: OrtSession)

    // ----- threads ------------------------------------------------------------

    private val synthHandler: Handler by lazy {
        HandlerCompat.createAsync(HandlerThread("EasyVoicePiper", Process.THREAD_PRIORITY_AUDIO).also { it.start() }.looper)
    }
    private val playHandler: Handler by lazy {
        HandlerCompat.createAsync(HandlerThread("EasyVoicePiperPlay", Process.THREAD_PRIORITY_AUDIO).also { it.start() }.looper)
    }

    // Everything up to this order is stopped.
    @Volatile private var stoppedThrough = Long.MIN_VALUE
    private fun stopped(order: Long) = order <= stoppedThrough

    // ----- the voices in memory (synthesis thread only) --------------------

    // At most two voices are kept loaded (a model is 20 to 140 MB in memory):
    // the two used most recently, which is a language and the one it is mixed with.
    private val loaded = ArrayList<Loaded>(2)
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

    private fun load(ctx: Context, key: String): Loaded? {
        val index = loaded.indexOfFirst { it.key == key }
        if (index >= 0) {
            val hit = loaded.removeAt(index)
            loaded.add(0, hit)
            return hit
        }
        val model = PiperVoices.modelFile(ctx, key)
        val configFile = PiperVoices.configFile(ctx, key)
        if (!model.isFile || !configFile.isFile) return null
        val config = Config(JSONObject(configFile.readText()))
        if (config.idMap.isEmpty() || config.phonemeType !in setOf("espeak", "text")) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper voice " + key + " cannot be spoken here (" + config.phonemeType + ")")
            return null
        }
        val started = android.os.SystemClock.uptimeMillis()
        val options = OrtSession.SessionOptions()
        val session = try {
            options.setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
            options.setInterOpNumThreads(1)
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            // No arena and no memory pattern: a voice's inputs change length with
            // every sentence, and an arena keeps the largest one's memory for the
            // life of the process -- this process, which the screen reader needs.
            options.setCPUArenaAllocator(false)
            options.setMemoryPatternOptimization(false)
            environment().createSession(model.absolutePath, options)
        } finally { options.close() }
        while (loaded.size >= 2) closeQuietly(loaded.removeAt(loaded.size - 1))
        val made = Loaded(key, config, session)
        loaded.add(0, made)
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Piper voice " + key + " loaded in " + (android.os.SystemClock.uptimeMillis() - started) + " ms" }
        return made
    }

    private fun closeQuietly(voice: Loaded) {
        try { voice.session.close() } catch (_: Throwable) {}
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

    // One piece of sound (Piper's phoneme_ids_to_audio and the steps after it).
    private fun infer(voice: Loaded, ids: LongArray, lengthScale: Float, order: Long): ShortArray {
        val environment = environment()
        val tensors = ArrayList<OnnxTensor>(4)
        val run = OrtSession.RunOptions()
        try {
            val inputs = HashMap<String, OnnxTensor>()
            OnnxTensor.createTensor(environment, LongBuffer.wrap(ids), longArrayOf(1, ids.size.toLong())).also { tensors.add(it); inputs["input"] = it }
            OnnxTensor.createTensor(environment, LongBuffer.wrap(longArrayOf(ids.size.toLong())), longArrayOf(1)).also { tensors.add(it); inputs["input_lengths"] = it }
            OnnxTensor.createTensor(environment, FloatBuffer.wrap(floatArrayOf(voice.config.noiseScale, lengthScale, voice.config.noiseW)), longArrayOf(3)).also { tensors.add(it); inputs["scales"] = it }
            if (voice.config.numSpeakers > 1) {
                OnnxTensor.createTensor(environment, LongBuffer.wrap(longArrayOf(voice.config.defaultSpeaker)), longArrayOf(1)).also { tensors.add(it); inputs["sid"] = it }
            }
            synchronized(runLock) { currentRun = run; currentRunOrder = order }
            // A stop that came while the run was being set up.
            if (stopped(order)) throw InterruptedException()
            val floats = voice.session.run(inputs, run).use { result ->
                val buffer = (result.get(0) as OnnxTensor).floatBuffer
                FloatArray(buffer.remaining()).also { buffer.get(it) }
            }
            var peak = 0f
            for (x in floats) { val a = kotlin.math.abs(x); if (a > peak) peak = a }
            val out = ShortArray(floats.size)
            if (peak >= 1e-8f) for (i in floats.indices) {
                val x = (floats[i] / peak).coerceIn(-1f, 1f)
                out[i] = (x * 32767f).coerceIn(-32767f, 32767f).toInt().toShort()
            }
            return out
        } finally {
            synchronized(runLock) {
                currentRun = null
                try { run.close() } catch (_: Throwable) {}
            }
            for (tensor in tensors) try { tensor.close() } catch (_: Throwable) {}
        }
    }

    // ----- the requests -----------------------------------------------------

    // Loads a voice ahead of its first chunk (a language set up on it was asked
    // for), so the first word does not wait for the model.
    @JvmStatic fun preload(context: Context, key: String) {
        val ctx = context.applicationContext
        synthHandler.post {
            try { load(ctx, key); ensureEspeak(ctx) } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper preload " + key + ": " + ex.toString()) }
        }
    }

    @JvmStatic fun speak(context: Context, request: Request) {
        val ctx = context.applicationContext
        synthHandler.post { synthesize(ctx, request) }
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
            val sentences = phonemize(ctx, voice.config, request.text)
            val lengthScale = voice.config.lengthScale / request.rate.coerceIn(0.1f, 6f)
            for (piece in pieces(voice.config, sentences)) {
                if (stopped(request.order)) return
                val pcm = infer(voice, piece, lengthScale, request.order)
                playHandler.post { write(request, voice.config.sampleRate, pcm) }
            }
            playHandler.post { finish(request) }
        } catch (ex: InterruptedException) {
            // stopped while it ran
        } catch (ex: Throwable) {
            if (stopped(request.order)) return
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper could not speak with " + request.key + ": " + ex.toString())
            playHandler.post {
                if (!stopped(request.order)) request.listener.onError(request.id, TextToSpeech.ERROR_SYNTHESIS)
            }
        }
    }

    // ----- playback (play thread only, except stop's pause) -------------------

    private val trackLock = Any()
    private var track: AudioTrack? = null
    private var trackRate = 0
    private var trackAttributes: AudioAttributes? = null
    private var trackPitch = 1f
    // The request whose sound is on the track now, the head position where it
    // began, the frames written for it, and whether onStart was sent.
    private var playing: Request? = null
    @Volatile private var playingOrder = Long.MIN_VALUE
    private var playBase = 0
    private var playFrames = 0
    private var marked: Request? = null

    private val markerListener = object : AudioTrack.OnPlaybackPositionUpdateListener {
        override fun onMarkerReached(t: AudioTrack?) {
            val done = marked ?: return
            marked = null
            if (playing === done) playing = null
            if (!stopped(done.order)) done.listener.onDone(done.id)
        }
        override fun onPeriodicNotification(t: AudioTrack?) {}
    }

    private fun trackFor(rate: Int, attributes: AudioAttributes): AudioTrack {
        val held = track
        if (held != null && trackRate == rate && trackAttributes == attributes && held.state == AudioTrack.STATE_INITIALIZED) return held
        synchronized(trackLock) {
            track = null
            held?.let { try { it.release() } catch (_: Throwable) {} }
        }
        val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val made = AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(maxOf(min, rate / 10 * 2))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        made.setPlaybackPositionUpdateListener(markerListener, playHandler)
        synchronized(trackLock) { track = made }
        trackRate = rate
        trackAttributes = attributes
        trackPitch = 1f
        return made
    }

    private fun write(request: Request, rate: Int, pcm: ShortArray) {
        if (stopped(request.order)) { flushIfStopped(); return }
        val t: AudioTrack
        try {
            if (playing !== request) {
                // A new chunk: the track is idle (the chunk before ended at its
                // marker, or was stopped and flushed).
                t = trackFor(rate, request.attributes)
                synchronized(trackLock) {
                    if (stopped(request.order)) return
                    playingOrder = request.order
                    if (t.playState != AudioTrack.PLAYSTATE_PLAYING) t.play()
                }
                if (request.pitch != trackPitch) {
                    try { t.playbackParams = PlaybackParams().setSpeed(1f).setPitch(request.pitch.coerceIn(0.25f, 4f)); trackPitch = request.pitch }
                    catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper pitch: " + ex.toString()) }
                }
                t.setVolume(request.volume.coerceIn(0f, 1f))
                playing = request
                playBase = t.playbackHeadPosition
                playFrames = 0
                request.listener.onStart(request.id)
            } else t = track ?: return
            var offset = 0
            val piece = (rate / 10).coerceAtLeast(256)
            while (offset < pcm.size) {
                if (stopped(request.order)) { flushIfStopped(); return }
                val n = t.write(pcm, offset, minOf(piece, pcm.size - offset))
                if (n < 0) throw IllegalStateException("AudioTrack.write = " + n)
                if (n == 0 && stopped(request.order)) { flushIfStopped(); return }
                offset += n
                playFrames += n
            }
        } catch (ex: Throwable) {
            if (stopped(request.order)) return
            // Not stop(order): the utterance goes on (the chunk is retried on
            // another engine, and a later chunk may be Piper's again).
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper playback: " + ex.toString())
            dropTrackContent()
            request.listener.onError(request.id, TextToSpeech.ERROR_SYNTHESIS)
        }
    }

    // The chunk's sound is all written: its end is the marker at its last frame.
    private fun finish(request: Request) {
        if (stopped(request.order)) { flushIfStopped(); return }
        val t = track
        if (playing !== request || t == null || playFrames == 0) {
            // Nothing was heard (a chunk of nothing but punctuation can be silent).
            if (playing !== request) request.listener.onStart(request.id)
            playing = null
            request.listener.onDone(request.id)
            return
        }
        try {
            // A stream track does not start until its buffer is full once
            // (AudioFlinger's start threshold; AOSP's own BlockingAudioTrack stops
            // short utterances for the same reason): a chunk shorter than the
            // buffer is filled out with silence.
            val capacity = t.bufferCapacityInFrames
            if (playFrames < capacity) {
                val pad = ShortArray(capacity - playFrames)
                var offset = 0
                while (offset < pad.size) {
                    if (stopped(request.order)) { flushIfStopped(); return }
                    val n = t.write(pad, offset, pad.size - offset)
                    if (n <= 0) break
                    offset += n
                    playFrames += n
                }
            }
            marked = request
            t.notificationMarkerPosition = playBase + playFrames
        } catch (ex: Throwable) {
            if (stopped(request.order)) return
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper playback end: " + ex.toString())
            dropTrackContent()
            request.listener.onError(request.id, TextToSpeech.ERROR_SYNTHESIS)
        }
    }

    // On the play thread: whatever a stopped chunk left on the track goes.
    private fun flushIfStopped() {
        val current = playing ?: return
        if (!stopped(current.order)) return
        dropTrackContent()
    }
    private fun dropTrackContent() {
        playing = null
        marked = null
        synchronized(trackLock) {
            val t = track ?: return
            try { t.pause(); t.flush() } catch (_: Throwable) {}
        }
    }

    // Ends every request up to `order`, at once: a running inference is told to
    // terminate, the track is paused (a write in progress returns), and the play
    // thread flushes what was written. A newer utterance's sound is not touched.
    @JvmStatic fun stop(order: Long) {
        if (order > stoppedThrough) stoppedThrough = order
        synchronized(runLock) {
            try { if (currentRunOrder <= order) currentRun?.setTerminate(true) } catch (_: Throwable) {}
        }
        synchronized(trackLock) {
            if (playingOrder <= order) try { track?.pause() } catch (_: Throwable) {}
        }
        playHandler.post { flushIfStopped() }
    }

    // The voice was deleted: it is unloaded.
    @JvmStatic fun forget(key: String) {
        synthHandler.post {
            val index = loaded.indexOfFirst { it.key == key }
            if (index >= 0) closeQuietly(loaded.removeAt(index))
        }
    }

    // Memory is short: the voices are unloaded (the next chunk loads its own).
    @JvmStatic fun trim() {
        synthHandler.post {
            for (voice in loaded) closeQuietly(voice)
            loaded.clear()
        }
    }

    // The service is going: nothing is left playing, nothing kept loaded.
    @JvmStatic fun release() {
        stop(Long.MAX_VALUE - 1)
        trim()
        playHandler.post {
            synchronized(trackLock) {
                try { track?.release() } catch (_: Throwable) {}
                track = null
            }
            trackRate = 0
            trackAttributes = null
            playing = null
            marked = null
        }
    }
}
