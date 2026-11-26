package com.sachinbaria.easyvoice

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

// ==========================================================================
//  THE SOUND OF A VOICE EASY VOICE SPEAKS ITSELF (Piper's since 2026-11-25,
//  Supertonic's since the same day): played here, on our own AudioTrack.
//
//  Every other engine plays its own audio and tells us when it is done; an
//  in-app voice is not another app, and the utterance's SynthesisCallback
//  cannot carry it in order with other engines' chunks (one start() per
//  utterance, one sample rate, and no "played" signal). So a chunk plays on our
//  own AudioTrack (the request's attributes, as AOSP builds them), and its end
//  is an EVENT: the track's marker at the chunk's last frame (onMarkerReached)
//  -- no clock. A chunk shorter than the buffer is padded with silence
//  (AudioFlinger's start threshold).
//
//  One player per engine (PiperEngine's, SupertonicEngine's), each with its own
//  thread: written by the engine's synthesis thread through play/end/fail, so
//  the next piece of a long chunk is made while this one plays.
//
//  STOP is by ORDER: every item carries its utterance's order (rising, also
//  across service instances), and stop(order) ends every item up to it -- the
//  track is paused and flushed -- while a newer utterance's item is left alone.
//  The engine stops its own running inference with the same order (stopped).
// ==========================================================================
class InAppPlayer(threadName: String) {
    // What a chunk is played with.
    interface Item {
        val order: Long
        val id: String
        val listener: UtteranceProgressListener
        val attributes: AudioAttributes
        val pitch: Float
        val volume: Float
        // Played faster (> 1) or slower than it was made: the part of the speech
        // rate the voice itself cannot make (PlaybackParams keeps the pitch).
        val speed: Float
    }

    private val playHandler: Handler by lazy {
        HandlerCompat.createAsync(HandlerThread(threadName, Process.THREAD_PRIORITY_AUDIO).also { it.start() }.looper)
    }

    // Everything up to this order is stopped.
    @Volatile private var stoppedThrough = Long.MIN_VALUE
    fun stopped(order: Long) = order <= stoppedThrough
    @Synchronized fun markStopped(order: Long) { if (order > stoppedThrough) stoppedThrough = order }

    // ----- from the engine's synthesis thread -----------------------------------

    // A piece of the item's sound, 16-bit mono at `rate`.
    fun play(item: Item, rate: Int, pcm: ShortArray) { playHandler.post { write(item, rate, pcm) } }
    // The item's sound is all made: it ends at its last frame.
    fun end(item: Item) { playHandler.post { finish(item) } }
    // The item could not be made (unless it was stopped meanwhile).
    fun fail(item: Item, code: Int) { playHandler.post { if (!stopped(item.order)) item.listener.onError(item.id, code) } }

    // ----- playback (play thread only, except stop's pause) -------------------

    private val trackLock = Any()
    private var track: AudioTrack? = null
    private var trackRate = 0
    private var trackAttributes: AudioAttributes? = null
    private var trackPitch = 1f
    private var trackSpeed = 1f
    // The item whose sound is on the track now, the head position where it
    // began, the frames written for it, and the one whose end marker is set.
    private var playing: Item? = null
    @Volatile private var playingOrder = Long.MIN_VALUE
    private var playBase = 0
    private var playFrames = 0
    private var marked: Item? = null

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
        trackSpeed = 1f
        return made
    }

    private fun write(item: Item, rate: Int, pcm: ShortArray) {
        if (stopped(item.order)) { flushIfStopped(); return }
        val t: AudioTrack
        try {
            if (playing !== item) {
                // A new chunk: the track is idle (the chunk before ended at its
                // marker, or was stopped and flushed).
                t = trackFor(rate, item.attributes)
                synchronized(trackLock) {
                    if (stopped(item.order)) return
                    playingOrder = item.order
                    if (t.playState != AudioTrack.PLAYSTATE_PLAYING) t.play()
                }
                if (item.pitch != trackPitch || item.speed != trackSpeed) {
                    try {
                        t.playbackParams = PlaybackParams().setSpeed(item.speed.coerceIn(0.25f, 4f)).setPitch(item.pitch.coerceIn(0.25f, 4f))
                        trackPitch = item.pitch
                        trackSpeed = item.speed
                    } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "In-app voice pitch/speed: " + ex.toString()) }
                }
                t.setVolume(item.volume.coerceIn(0f, 1f))
                playing = item
                playBase = t.playbackHeadPosition
                playFrames = 0
                item.listener.onStart(item.id)
            } else t = track ?: return
            var offset = 0
            val piece = (rate / 10).coerceAtLeast(256)
            while (offset < pcm.size) {
                if (stopped(item.order)) { flushIfStopped(); return }
                val n = t.write(pcm, offset, minOf(piece, pcm.size - offset))
                if (n < 0) throw IllegalStateException("AudioTrack.write = " + n)
                if (n == 0 && stopped(item.order)) { flushIfStopped(); return }
                offset += n
                playFrames += n
            }
        } catch (ex: Throwable) {
            if (stopped(item.order)) return
            // Not stop(order): the utterance goes on (the chunk is retried on
            // another engine, and a later chunk may be this engine's again).
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "In-app voice playback: " + ex.toString())
            dropTrackContent()
            item.listener.onError(item.id, TextToSpeech.ERROR_SYNTHESIS)
        }
    }

    // The chunk's sound is all written: its end is the marker at its last frame.
    private fun finish(item: Item) {
        if (stopped(item.order)) { flushIfStopped(); return }
        val t = track
        if (playing !== item || t == null || playFrames == 0) {
            // Nothing was heard (a chunk of nothing but punctuation can be silent).
            if (playing !== item) item.listener.onStart(item.id)
            playing = null
            item.listener.onDone(item.id)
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
                    if (stopped(item.order)) { flushIfStopped(); return }
                    val n = t.write(pad, offset, pad.size - offset)
                    if (n <= 0) break
                    offset += n
                    playFrames += n
                }
            }
            marked = item
            t.notificationMarkerPosition = playBase + playFrames
        } catch (ex: Throwable) {
            if (stopped(item.order)) return
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "In-app voice playback end: " + ex.toString())
            dropTrackContent()
            item.listener.onError(item.id, TextToSpeech.ERROR_SYNTHESIS)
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

    // Ends every item up to `order`, at once: the track is paused (a write in
    // progress returns), and the play thread flushes what was written. A newer
    // utterance's sound is not touched.
    fun stop(order: Long) {
        markStopped(order)
        synchronized(trackLock) {
            if (playingOrder <= order) try { track?.pause() } catch (_: Throwable) {}
        }
        playHandler.post { flushIfStopped() }
    }

    // The service is going: nothing is left playing, the track is released.
    fun release() {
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
