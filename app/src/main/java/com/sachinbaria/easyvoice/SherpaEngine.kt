package com.sachinbaria.easyvoice

import android.content.Context
import android.media.AudioAttributes
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.os.HandlerCompat
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

// ==========================================================================
//  THE VOICES EASY VOICE SPEAKS ITSELF, SPOKEN BY SHERPA-ONNX (owner, 2026-12-02:
//  "Sherpa library add karte hain theek hai yah Sahi Rahega ismein Sabhi voices aur
//  Sabhi languages a Jata Hai ... isko hi integrate karo aur Sahi tarike se
//  properli baki sab Hata Do").
//
//  sherpa-onnx (k2-fsa, Apache-2.0), 2.0.3, its Android library with ONNX Runtime
//  linked in: one model runtime for every family it has -- Piper and the other VITS
//  voices, Matcha, Kokoro, Kitten. A voice is loaded once as an OfflineTts
//  (SherpaConfig.plan) and kept (KEEP_LOADED); a request's text is read as the voice
//  reads it: phonemes from Piper's own eSpeak NG (PiperText) in pieces of joined
//  sentences (SherpaConfig.pieces), or plain text to sherpa-onnx's own frontend.
//
//  THE SOUND IS PLAYED HERE, AND IT HAS TO BE: by the in-app player (InAppPlayer.kt,
//  which says why), its end an EVENT -- the track's marker at the chunk's last
//  frame, no clock. Two threads: "EasyVoiceSherpa" makes the sound (and loads
//  voices), the player's "EasyVoiceSherpaPlay" writes it and receives the marker, so
//  a long chunk's next piece is made while this one plays.
//
//  STOP is by ORDER: every request carries the utterance's order (rising, also
//  across service instances), and stop(order) ends every request up to it -- the
//  track is paused and flushed at once, and the sound being made is dropped at its
//  first callback (sherpa-onnx has no way to end a model run in the middle: a run is
//  one piece, a sentence or a few) -- while a newer utterance's request is left alone.
// ==========================================================================
object SherpaEngine {
    class Request(
        val key: String,
        val text: String,
        // sherpa-onnx's speed: the rate.
        val rate: Float,
        override val pitch: Float,
        override val volume: Float,
        override val attributes: AudioAttributes,
        override val order: Long,
        override val id: String,
        override val listener: UtteranceProgressListener,
        // The speaker of a voice with several (SherpaVoices.speakerOf); -1: the
        // voice's own default.
        val speaker: Long = -1L
    ) : InAppPlayer.Item {
        // sherpa-onnx makes the whole rate itself.
        override val speed: Float get() = 1f
    }

    // A voice in memory.
    private class Loaded(val cacheKey: String, val key: String, val tts: OfflineTts, val plan: SherpaConfig.Plan,
                         val known: Set<Int>?, val bytes: Long) {
        val sampleRate: Int = tts.sampleRate()
        // The loudest raw sound this voice has made (LEVEL, below).
        var peak: Float = 0f
        fun close() { try { tts.release() } catch (_: Throwable) {} }
    }

    // sherpa-onnx's JNI looks the callback up as invoke([F)Ljava/lang/Integer;
    // (jni/offline-tts.cc). A Kotlin 2 lambda (invokedynamic) has only the erased
    // invoke(Object), so the callback is a class of its own (proguard-rules.pro
    // keeps the method). Answering 0 tells sherpa-onnx to stop.
    private class Sound(val sink: (FloatArray) -> Boolean) : (FloatArray) -> Int {
        override fun invoke(samples: FloatArray): Int = if (sink(samples)) 1 else 0
    }

    // ----- threads ------------------------------------------------------------

    private val synthHandler: Handler by lazy {
        HandlerCompat.createAsync(HandlerThread("EasyVoiceSherpa", Process.THREAD_PRIORITY_AUDIO).also { it.start() }.looper)
    }
    private val player = InAppPlayer("EasyVoiceSherpaPlay")
    private fun stopped(order: Long) = player.stopped(order)

    // ----- the voices in memory (synthesis thread only) --------------------

    // The voices kept loaded, most recently used first: every language set up on
    // an in-app voice moves between them without loading (owner, 2026-12-02:
    // "hamare pass already Ram jyada hi hai ... Sabhi Ke Pass 4GB ki to Ram"). Up
    // to SIX, and no more than KEEP_BYTES of model files together (a Kokoro model
    // alone is 330 MB). Android's memory trim still unloads them all (trim).
    const val KEEP_LOADED = 6
    private const val KEEP_BYTES = 1_200_000_000L
    private val loaded = ArrayList<Loaded>(KEEP_LOADED)

    private fun threads(): Int = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)

    private fun load(ctx: Context, key: String, speaker: Long): Loaded? {
        val voice = SherpaVoices.installedVoice(ctx, key) ?: return null
        val entry = voice.entry
        val variant = SherpaConfig.lexiconVariant(entry, speaker.toInt())
        val cacheKey = "$key|$variant"
        val index = loaded.indexOfFirst { it.cacheKey == cacheKey }
        if (index >= 0) {
            val hit = loaded.removeAt(index)
            loaded.add(0, hit)
            return hit
        }
        val dir = SherpaVoices.voiceDir(ctx, key)
        val started = System.nanoTime()
        val plan = SherpaConfig.plan(entry, dir, variant, threads())
        val tts = OfflineTts(config = plan.config)
        val known = if (plan.espeakVoice != null || plan.textCodepoints) SherpaConfig.knownOf(File(dir, "tokens.txt")) else null
        val bytes = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        val made = Loaded(cacheKey, key, tts, plan, known, bytes)
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Sherpa voice loaded: " + cacheKey + " in " + (System.nanoTime() - started) / 1_000_000 + " ms" }
        loaded.add(0, made)
        var total = 0L
        var keep = 0
        while (keep < loaded.size && keep < KEEP_LOADED && (keep == 0 || total + loaded[keep].bytes <= KEEP_BYTES)) {
            total += loaded[keep].bytes
            keep++
        }
        while (loaded.size > keep) loaded.removeAt(loaded.size - 1).close()
        return made
    }

    // ----- LEVEL ------------------------------------------------------------
    //
    // Piper's own Python scales each sentence to its own peak; voices' raw sound
    // differs a lot (hi_IN-rohan-medium about 0.8, en_US-kathleen-low about 0.2).
    // A voice is scaled by the loudest raw sample it has made so far: a piece's own
    // peak for its loudest piece, and nothing clips -- a louder piece raises it
    // before it is scaled.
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

    // Loads a voice ahead of its first chunk, so the first word does not wait for
    // the model. A PRELOAD STEPS ASIDE FOR SPEECH: a preload that finds a request
    // waiting goes back to the end of the queue, behind it.
    private val speaksWaiting = AtomicInteger()
    @JvmStatic fun preload(context: Context, key: String, speaker: Long = -1L) {
        val ctx = context.applicationContext
        synthHandler.post(object : Runnable {
            override fun run() {
                if (speaksWaiting.get() > 0) { synthHandler.post(this); return }
                try {
                    val voice = load(ctx, key, speaker)
                    if (voice?.plan?.espeakVoice != null) PiperText.ensureEspeak(ctx)
                } catch (ex: Throwable) {
                    EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Sherpa preload " + key + ": " + ex.toString())
                }
            }
        })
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
            val voice = load(ctx, request.key, request.speaker)
            if (voice == null) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Voice " + request.key + " is not on the phone")
                request.listener.onError(request.id, TextToSpeech.ERROR_NOT_INSTALLED_YET)
                return
            }
            val sid = if (request.speaker >= 0) request.speaker.toInt() else voice.plan.defaultSpeaker
            val speed = request.rate.coerceIn(0.1f, 6f)
            var delivered = false
            val sound = Sound { samples ->
                if (stopped(request.order)) false
                else { if (samples.isNotEmpty()) { delivered = true; player.play(request, voice.sampleRate, level(voice, samples)) }; true }
            }
            // One run of the model. Its sound comes through the callback as it is
            // made -- except Kitten's: sherpa-onnx 2.0.3's Kitten never calls it
            // (offline-tts-kitten-impl.h's Generate returns Process's whole sound
            // and nothing else), so a run whose callback said nothing is played
            // from what it returns.
            fun run(text: String, config: GenerationConfig) {
                delivered = false
                val audio = voice.tts.generateWithConfigAndCallback(text, config, sound)
                if (!delivered && !stopped(request.order) && audio.samples.isNotEmpty())
                    player.play(request, voice.sampleRate, level(voice, audio.samples))
            }
            val espeak = voice.plan.espeakVoice
            if (espeak != null || voice.plan.textCodepoints) {
                val tokens = voice.plan.tokens
                val sentences = if (espeak != null) {
                    if (!PiperText.ensureEspeak(ctx)) throw IllegalStateException("eSpeak NG is not ready")
                    PiperText.phonemize(request.text, espeak).map { tokens?.merge(it) ?: it }
                } else listOf(java.text.Normalizer.normalize(request.text, java.text.Normalizer.Form.NFD).codePoints().toArray())
                val known = voice.known ?: emptySet()
                for (piece in SherpaConfig.pieces(sentences) { it in known }) {
                    if (stopped(request.order)) return
                    run("", GenerationConfig(silenceScale = voice.plan.silenceScale, speed = speed, sid = sid, phonemeCodepoints = piece))
                }
            } else {
                run(request.text, GenerationConfig(silenceScale = voice.plan.silenceScale, speed = speed, sid = sid))
            }
            if (stopped(request.order)) return
            player.end(request)
        } catch (ex: Throwable) {
            if (stopped(request.order)) return
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Sherpa could not speak with " + request.key + ": " + ex.toString())
            player.fail(request, TextToSpeech.ERROR_SYNTHESIS)
        }
    }

    // Ends every request up to `order`, at once: the player pauses the track (a
    // write in progress returns) and flushes what was written; the sound being made
    // is dropped at its next callback. A newer utterance's sound is not touched.
    @JvmStatic fun stop(order: Long) = player.stop(order)

    // The voice was deleted: it is unloaded.
    @JvmStatic fun forget(key: String) {
        synthHandler.post {
            val it = loaded.iterator()
            while (it.hasNext()) { val v = it.next(); if (v.key == key) { it.remove(); v.close() } }
        }
    }

    // Memory is short: the voices are unloaded (the next chunk loads its own).
    @JvmStatic fun trim() {
        synthHandler.post {
            for (voice in loaded) voice.close()
            loaded.clear()
        }
    }

    // The service is going: nothing of it is left playing, nothing kept loaded.
    // `through` is the last order of THAT instance (the service's orderOf(-1)):
    // an instance made later in the same process has higher orders, so its
    // speech is not taken for stopped. (Until 2026-12-02 this stopped through
    // Long.MAX_VALUE - 1, and every later instance's in-app chunks were dropped
    // as stopped -- a Test after the service had once been destroyed while a
    // screen of ours kept the process alive said nothing and waited for an
    // interrupt.)
    @JvmStatic fun release(through: Long) {
        stop(through)
        trim()
        player.release()
    }
}
