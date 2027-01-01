package com.sachinbaria.easyvoice

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.speech.tts.TextToSpeech
import androidx.core.os.HandlerCompat
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

// ==========================================================================
//  PHONON SPEAKING, AS THIS APP DOES IT: the in-app engine beside PiperEngine, and deliberately much smaller. Piper needs
//  phonemisation, model splitting, streaming windows and a voice per speaker; Phonon's library takes text and hands back
//  audio, so this file is: keep a model loaded, hand its frames to the in-app player at the model's own rate, and stop
//  when told.
//
//  ONE REQUEST TYPE, NOT TWO. The service builds a PiperEngine.Request for every in-app utterance - it carries the text,
//  the utterance's order, its listener, its audio attributes and, when the service wants the sound itself, a sink. That
//  type is an InAppPlayer.Item already, so Phonon speaks the same request rather than a parallel one: the service's
//  dispatch is one `if`, and there is no second place where an utterance's ordering or its callbacks could differ.
//
//  THE RATE IS PHONON'S OWN, 24 kHz (PhononTTS.SAMPLE_RATE). InAppPlayer gives a voice of another rate its own track
//  ("THE RATE IS THE VOICE'S... no setPlaybackRate, no conversion"), so nothing here resamples and AudioFocus is not
//  touched. What the library hands out is 24 kHz mono FLOAT; the player takes 16-bit mono, so the one conversion in the
//  path is [toPcm16].
// ==========================================================================

object PhononEngine {

    // ONE MODEL IN MEMORY, AND THE SAME ONE REUSED: Phonon's checkpoint is four files and 75 MB, its load is the slow
    // part, and this app offers one voice per language. A second voice replaces the first rather than growing a list -
    // the memory a phone has for this is not the six Piper is allowed.
    @Volatile private var loaded: Pair<String, PhononTTS>? = null

    // What is speaking now, so a stop can reach the library: Phonon's callback returns false to stop early, and that
    // is the only way to end an utterance that is being made.
    private val runLock = Any()
    @Volatile private var current: PhononTTS? = null
    @Volatile private var currentRequest: PiperEngine.Request? = null
    private val speaksWaiting = AtomicInteger(0)

    private val synthHandler: Handler by lazy {
        // createAsync already answers a Handler, which is what PiperEngine's own line does.
        HandlerCompat.createAsync(HandlerThread("EasyVoicePhonon", Process.THREAD_PRIORITY_AUDIO).also { it.start() }.looper)
    }
    // The sound is played, and its stop order kept, by the same in-app player the Piper engine uses, on its own thread.
    private val player = InAppPlayer("EasyVoicePhononPlay")

    private fun dead(request: PiperEngine.Request) = player.stopped(request.order) || request.cancelled

    // ----- the voice in memory ----------------------------------------------

    /** Loaded in the background and kept, as a language switch expects. A failure is logged and not thrown: the next
     *  utterance tries again, and the service's own load already treats "no voice" as a lasting failure. */
    fun hold(context: Context, key: String, then: (() -> Unit)? = null) {
        val ctx = context.applicationContext
        synthHandler.post {
            try { load(ctx, key) } catch (ex: Throwable) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Phonon hold " + key + ": " + ex.toString())
            } finally { then?.invoke() }
        }
    }

    fun isHeld(key: String): Boolean = loaded?.first == key

    // Synthesis thread only. The model's folder is the voice's folder (PhononVoices.voiceDir): the four files the
    // download put there, and nothing else.
    private fun load(ctx: Context, key: String): PhononTTS? {
        loaded?.let { if (it.first == key) return it.second }
        val dir = PhononVoices.voiceDir(ctx, key)
        if (!dir.isDirectory) throw IllegalStateException("no Phonon voice folder for " + key)
        val model = PhononTTS.load(dir.path, languageOf(ctx, key))
            ?: throw IllegalStateException("Phonon could not load " + dir.path)
        // A KEY THAT NAMES A CATALOG VOICE SPEAKS WITH IT (2027-01-01): the checkpoint ships its own voices, and a voice
        // chosen on the screen is a file of its own. It is added and made the current one here, before the model is
        // kept, so a voice file that is missing or refused fails the load instead of speaking in the wrong voice.
        val voiceId = phononVoiceIdOf(key)
        if (voiceId.isNotEmpty()) {
            val file = PhononVoices.catalogFile(ctx, voiceId)
            if (!file.isFile) { try { model.close() } catch (_: Throwable) {}; throw IllegalStateException("no Phonon voice file for " + voiceId) }
            try {
                model.addVoice(voiceId, file.path)
                model.setVoice(voiceId)
            } catch (ex: Throwable) {
                try { model.close() } catch (_: Throwable) {}
                throw ex
            }
        }
        loaded?.second?.let { try { it.close() } catch (_: Throwable) {} }
        loaded = key to model
        return model
    }

    // Phonon's text normalisation takes the checkpoint's own language code. THE CATALOGUE SAYS WHICH LANGUAGE A
    // CHECKPOINT SPEAKS (2027-01-01): a key is a path now ("phonon/models/phonon-31m-en"), so parsing it would hand the
    // engine a path where a language belongs. The installed voice's own entry answers first; the old parse stays as the
    // fallback for a key whose folder carries no entry.
    private fun languageOf(ctx: Context, key: String): String =
        PhononVoices.installedVoice(ctx, phononCheckpointOf(key))?.languageCode?.lowercase(java.util.Locale.ROOT)
            ?: phononCheckpointOf(key).substringBefore('_').lowercase(java.util.Locale.ROOT)

    /** The voice is being deleted: it is unloaded first, so the folder is not removed under an open model. */
    fun forget(key: String, then: () -> Unit) {
        synthHandler.post {
            if (loaded?.first == key) {
                loaded?.second?.let { try { it.close() } catch (_: Throwable) {} }
                loaded = null
            }
            then()
        }
    }

    // Memory is short: the model is unloaded and the next utterance loads its own.
    fun trim() {
        synthHandler.post {
            loaded?.second?.let { try { it.close() } catch (_: Throwable) {} }
            loaded = null
        }
    }

    // ----- speaking ----------------------------------------------------------

    fun speak(context: Context, request: PiperEngine.Request) {
        val ctx = context.applicationContext
        speaksWaiting.incrementAndGet()
        synthHandler.post {
            speaksWaiting.decrementAndGet()
            synthesize(ctx, request)
        }
    }

    // How many requests are queued for this engine: the service asks before it decides what is waiting. (Piper's own
    // count; kept here for the same reason and the same reader.)
    fun speaksWaiting(): Int = speaksWaiting.get()

    private fun synthesize(ctx: Context, request: PiperEngine.Request) {
        if (dead(request)) return
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Phonon speaking " + request.key }
        val voice = try { load(ctx, request.key) } catch (ex: Throwable) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Phonon " + request.key + ": " + ex.toString())
            null
        }
        if (voice == null) { fail(request); return }
        synchronized(runLock) { current = voice; currentRequest = request }
        try {
            voice.speak(request.text) { frames ->
                // FALSE STOPS THE LIBRARY: a stop, a cancelled request or a player that cannot take the sound all end
                // here, and the library returns at once.
                !dead(request) && playPiece(request, toPcm16(frames))
            }
            if (!dead(request)) endRequest(request) else stopRequest(request)
        } catch (ex: Throwable) {
            if (!dead(request)) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Phonon " + request.key + " failed: " + ex.toString())
                fail(request)
            }
        } finally {
            synchronized(runLock) { if (currentRequest === request) { current = null; currentRequest = null } }
        }
    }

    // THE ONE CONVERSION IN THE PATH: the library's 24 kHz mono floats in [-1, 1] to the 16-bit mono the player writes.
    // Clamped, because a sample past full scale would wrap and click instead of clipping.
    private fun toPcm16(frames: FloatArray): ShortArray {
        val out = ShortArray(frames.size)
        for (i in frames.indices) {
            val f = frames[i]
            out[i] = when {
                f >= 1f -> Short.MAX_VALUE
                f <= -1f -> Short.MIN_VALUE
                else -> (f * Short.MAX_VALUE).toInt().toShort()
            }
        }
        return out
    }

    // The same two ways Piper's engine has: the player, or the service's own sink when it asked for the sound itself.
    private fun playPiece(request: PiperEngine.Request, pcm: ShortArray): Boolean {
        val sink = request.sink
        if (sink == null) {
            player.play(request, PhononTTS.SAMPLE_RATE, pcm)
            return true
        }
        return sink(pcm, PhononTTS.SAMPLE_RATE)
    }

    private fun endRequest(request: PiperEngine.Request) {
        if (request.sink == null) { player.end(request); return }
        if (dead(request)) return
        request.listener.onDone(request.id)
    }

    // The other end cannot take any more of this request's sound: it ends with a callback of some kind, or the screen
    // reader's one synthesis thread waits for one that never comes.
    private fun stopRequest(request: PiperEngine.Request) {
        if (request.sink == null) return
        if (dead(request)) return
        request.listener.onError(request.id, TextToSpeech.ERROR_SYNTHESIS)
    }

    private fun fail(request: PiperEngine.Request) {
        if (request.sink == null) { player.fail(request, TextToSpeech.ERROR_SYNTHESIS); return }
        if (dead(request)) return
        request.listener.onError(request.id, TextToSpeech.ERROR_SYNTHESIS)
    }

    /** Ends every request up to `order`, at once: the library is told to stop making sound and the player pauses its
     *  track and flushes what was written. A newer utterance's sound is not touched. */
    fun stop(order: Long) {
        player.markStopped(order)
        synchronized(runLock) {
            val request = currentRequest
            if (request != null && request.order <= order) current?.cancelSpeech()
        }
        player.stop(order)
    }

    /** A request the service took back (a newer utterance, or a cancel): nothing of it is heard. */
    fun cancel(request: PiperEngine.Request) {
        request.takeBack()
        synchronized(runLock) { if (currentRequest === request) current?.cancelSpeech() }
        player.drop(request)
    }
}
