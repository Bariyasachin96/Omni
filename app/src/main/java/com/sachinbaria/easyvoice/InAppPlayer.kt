package com.sachinbaria.easyvoice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.PlaybackParams
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.annotation.RequiresApi
import androidx.core.os.HandlerCompat

// THE SOUND OF A VOICE EASY VOICE SPEAKS ITSELF is played here, on our own AudioTrack: the utterance's
// SynthesisCallback cannot carry it in order with other engines' chunks, and its end is the track's marker at the
// chunk's last frame, never a clock. The next chunk waits here, made, for its turn (owner, 2026-12-08);
// stop(order) ends every item up to it.
// THREE RULES THE BUFFER DEPENDS ON, all read from AOSP: the buffer is the platform's getMinBufferSize for the
// rate; the start threshold is set ONCE when the track is made (31+); and A VOICE OF ANOTHER RATE GETS ITS OWN
// TRACK - the setPlaybackRate path was the shifting, and it is gone. CODE_NOTES, "the sound of a voice".
class InAppPlayer(threadName: String,
                  // The defaults are the app's; the stress harness (tools/verify/playerstress) drives other values.
                  private val maxQueuedSamples: Long = MAX_QUEUED_SAMPLES,
                  private val maxWaitMillis: Long = MAX_WAIT_MILLIS) {
    companion object {
        // THE SOUND A CHUNK IS AHEAD BY IS KEPT HERE, AND IT HAS TO BE BOUNDED (2026-12-22): every piece not yet written is
        // a ShortArray in `waiting`, and one chunk is one language's run of text - measured in tools/verify/playerstress,
        // 3,000 pieces (18.5 minutes, 47 MB of PCM) were all held in RAM before this bound.
        const val MAX_QUEUED_SAMPLES = 1048576L
        const val MAX_WAIT_MILLIS = 3_000L

        // THE BUFFER FLOOR IS ONE NUMBER, AND IT IS BEING STEPPED DOWN (owner, 2026-12-23). 44 IS THE LANDED VALUE, the
        // smallest any supported platform accepts: measured with tools/ci/platform-min.sh, API 24-29 -> 48 ms, 30-33 ->
        // 44 ms, 34-36 -> 91.5 ms. bufferFrames takes maxOf(platform, floor), so 44 stops being ours where the images
        // accept it and is the platform's everywhere else: 4 ms on 30-33, nothing on 24-29 and nothing on 34 and up.
        // CODE_NOTES, "the buffer floor".
        const val BUFFER_FLOOR_MS = 44.0
    }

    interface Item {
        val order: Long
        val id: String
        val listener: UtteranceProgressListener
        val attributes: AudioAttributes
        val pitch: Float
        val volume: Float
        // Played faster (> 1) or slower than it was made: the part of the speech rate the voice cannot make (PlaybackParams
        // keeps the pitch).
        val speed: Float
        // May be heard: false for a chunk queued ahead until the service lets it play (startHeld).
        val released: Boolean
        // Taken back by the service (cancel): nothing of it is heard.
        val cancelled: Boolean
    }

    private val playHandler: Handler by lazy {
        HandlerCompat.createAsync(HandlerThread(threadName, Process.THREAD_PRIORITY_AUDIO).also { it.start() }.looper)
    }

    // Everything up to this order is stopped.
    @Volatile private var stoppedThrough = Long.MIN_VALUE
    fun stopped(order: Long) = order <= stoppedThrough
    @Synchronized fun markStopped(order: Long) { if (order > stoppedThrough) stoppedThrough = order }
    private fun dead(item: Item) = stopped(item.order) || item.cancelled

    // ----- from the engine's synthesis thread -----------------------------------

    // A piece of the item's sound, 16-bit mono at `rate`, from the synthesis thread, which waits here while the player
    // holds its bound: the piece is never dropped, only its making is slowed.
    fun play(item: Item, rate: Int, pcm: ShortArray) {
        awaitRoom(item, pcm.size)
        // Counted from HERE, not when the play thread gets to it: until then the piece is a message holding its ShortArray in
        // the play thread's queue.
        queued(pcm.size.toLong())
        // The producer's side of the trace: when this piece arrived and the gap since the one before, read on the playing
        // ORDER rather than `playing`, because this is the synthesis thread.
        val tr = trace
        if (tr != null && item.order == playingOrder) {
            val now = nowNs()
            if (tr.t0 == 0L) tr.t0 = now
            else {
                val gap = now - tr.lastArrivalNs
                if (gap > tr.gapMaxNs) tr.gapMaxNs = gap
                if (gap > bufferNsOf(tr)) tr.gapsOverBuffer++
            }
            tr.lastArrivalNs = now
            tr.pieces++
            tr.samples += pcm.size
        }
        playHandler.post { sound(item, rate, pcm) }
    }

    // The producer's wait returns when there is room, when the item is already dead, or after maxWaitMillis - never
    // longer, so nothing can wedge the synthesis thread.
    private fun awaitRoom(item: Item, samples: Int) {
        if (samples >= maxQueuedSamples) return
        queueLock.lock()
        try {
            if (queuedSamples + samples <= maxQueuedSamples) return
            val deadline = System.nanoTime() + maxWaitMillis * 1_000_000L
            while (queuedSamples + samples > maxQueuedSamples && !dead(item)) {
                val left = deadline - System.nanoTime()
                if (left <= 0) return
                try {
                    if (!room.await(left, java.util.concurrent.TimeUnit.NANOSECONDS)) return
                } catch (ex: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return
                }
            }
        } finally { queueLock.unlock() }
    }
    // The item's sound is all made: it ends at its last frame.
    fun end(item: Item) { playHandler.post { ended(item) } }
    // The item could not be made (unless it was stopped meanwhile).
    fun fail(item: Item, code: Int) { playHandler.post { failed(item, code) } }

    // ----- from the service --------------------------------------------------

    // The item (its `released` already set) may be heard now.
    fun poke() { playHandler.post { startNext() } }
    // The item (its `cancelled` already set) is dropped, heard or not.
    fun drop(item: Item) {
        playHandler.post {
            if (playing === item) dropTrackContent()
            dropWaiting(item)
            startNext()
        }
        wakeProducers()
    }

    // ----- playback (play thread only, except stop's pause) -------------------

    // The items whose sound is waiting for its turn, in the order they came.
    private class Waiting(val item: Item) {
        var rate = 0
        val pieces = ArrayDeque<ShortArray>()
        var samples = 0L
        var ended = false
    }
    private val waiting = ArrayDeque<Waiting>()
    // The same entries by item: a piece finds its own entry in one step, where a search made a burst of n chunks cost
    // n^2 (measured, tools/verify/playerstress: 0.4 us a piece at 250 entries, 3.1 us at 2,000).
    private val waitingByItem = java.util.IdentityHashMap<Item, Waiting>()
    // The samples those entries hold, and the lock the producer's wait uses.
    private val queueLock = java.util.concurrent.locks.ReentrantLock()
    private val room = queueLock.newCondition()
    private var queuedSamples = 0L

    private fun waitingFor(item: Item): Waiting = waitingByItem[item] ?: Waiting(item).also {
        waiting.addLast(it)
        waitingByItem[item] = it
    }
    private fun takeFirst(): Waiting? {
        val w = waiting.removeFirstOrNull() ?: return null
        waitingByItem.remove(w.item)
        queued(-w.samples)
        return w
    }
    private fun dropWaiting(item: Item) {
        val w = waitingByItem.remove(item) ?: return
        waiting.remove(w)
        queued(-w.samples)
    }
    private fun dropDeadWaiting() {
        if (waiting.isEmpty()) return
        for (w in waiting.filter { dead(it.item) }) {
            waiting.remove(w)
            waitingByItem.remove(w.item)
            queued(-w.samples)
        }
    }
    // A producer waiting for room is told when the queue drains or when what it waits for is dead.
    private fun queued(delta: Long) {
        queueLock.lock()
        try {
            queuedSamples += delta
            if (delta < 0) room.signalAll()
        } finally { queueLock.unlock() }
        // DEPTH AT EVERY OFFER AND EVERY TAKE (owner, 2026-12-24): "no sound" can start here as easily as at the engine.
    }
    private fun wakeProducers() {
        queueLock.lock()
        try { room.signalAll() } finally { queueLock.unlock() }
    }
    // Items whose playback failed: the rest of their sound is not played, because it would start the chunk again from
    // the middle under its retry on another engine.
    private val broken: MutableSet<Item> = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Item, Boolean>())

    private val trackLock = Any()
    private var track: AudioTrack? = null
    private var trackRate = 0
    private var trackAttributes: AudioAttributes? = null
    private var trackPitch = 1f
    private var trackSpeed = 1f
    // The item whose sound is on the track, the head position where it began, the frames written for it, and the one
    // whose end marker is set.
    private var playing: Item? = null
    @Volatile private var playingOrder = Long.MIN_VALUE
    private var playBase = 0
    private var playFrames = 0

    // WHO IS LATE, IN ONE PLACE (2026-12-23): two buffer sizes ran dry identically, so the size is not the variable.
    // Three things answer it and only together - the producer's gaps, the writer's own blocking, and the track's
    // underrun count sampled at every write - and a STARVATION WINDOW is where they meet. CODE_NOTES, "who is late".
    private class Trace(val rate: Int, val capFrames: Int, val underrunsAtStart: Int, val sinceMarkerNs: Long) {
        var t0 = 0L
        @Volatile var pieces = 0
        @Volatile var samples = 0L
        @Volatile var lastArrivalNs = 0L
        @Volatile var gapMaxNs = 0L
        @Volatile var gapsOverBuffer = 0
        var writeNs = 0L
        var writeMaxNs = 0L
        var starvedWindows = 0
        var starvedNs = 0L
        var starvedMaxNs = 0L
        var dispatchMaxNs = 0L
        var underruns = 0
        var firstUnderrunAtNs = -1L
        var lastWriteEndNs = 0L
    }
    @Volatile private var trace: Trace? = null
    // When the last chunk's end marker was reached (the play thread).
    private var lastMarkerNs = 0L
    // One clock, so a harness can drive it: tools/verify/inappplayer replaces this line with its own virtual clock.
    private fun nowNs(): Long = System.nanoTime()
    private fun bufferNsOf(tr: Trace): Long = if (tr.rate > 0) tr.capFrames.toLong() * 1_000_000_000L / tr.rate else 0L
    private fun msOf(ns: Long): String = (ns / 1_000_000L).toString() + " ms"
    private var marked: Item? = null

    private val markerListener = object : AudioTrack.OnPlaybackPositionUpdateListener {
        override fun onMarkerReached(t: AudioTrack?) {
            lastMarkerNs = nowNs()
            val done = marked ?: return
            marked = null
            if (playing === done) playing = null
            if (!dead(done)) done.listener.onDone(done.id)
            startNext()
        }
        override fun onPeriodicNotification(t: AudioTrack?) {}
    }

    private fun sound(item: Item, rate: Int, pcm: ShortArray) {
        if (dead(item)) { queued(-pcm.size.toLong()); forget(item); flushIfDead(); return }
        if (item in broken) { queued(-pcm.size.toLong()); return }
        if (playing === item) {
            val tr = trace
            if (tr != null && tr.lastArrivalNs != 0L) {
                val d = nowNs() - tr.lastArrivalNs
                if (d > tr.dispatchMaxNs) tr.dispatchMaxNs = d
            }
            // Written now: no longer held (the track's own buffer holds it).
            write(item, pcm)
            queued(-pcm.size.toLong())
            return
        }
        val w = waitingFor(item)
        w.rate = rate
        w.pieces.addLast(pcm)
        w.samples += pcm.size
        startNext()
    }

    private fun ended(item: Item) {
        if (dead(item)) { forget(item); flushIfDead(); return }
        if (broken.remove(item)) return
        if (playing === item) { finish(item); return }
        waitingFor(item).ended = true
        startNext()
    }

    private fun failed(item: Item, code: Int) {
        if (dead(item)) { forget(item); flushIfDead(); return }
        if (broken.remove(item)) return
        // What was heard of it stops: the chunk is spoken again on another engine, from its start.
        if (playing === item) dropTrackContent()
        reportTrace("failed")
        forget(item)
        item.listener.onError(item.id, code)
        startNext()
    }

    private fun forget(item: Item) { dropWaiting(item) }

    // The next waiting item starts when nothing plays, it may be heard, and its first sound is here.
    private fun startNext() {
        while (playing == null) {
            val next = waiting.firstOrNull() ?: return
            if (dead(next.item)) { takeFirst(); continue }
            if (!next.item.released) return
            if (next.pieces.isEmpty() && !next.ended) return
            takeFirst()
            val item = next.item
            if (next.pieces.isEmpty()) {
                // Nothing to hear (a chunk of nothing but punctuation can be silent).
                item.listener.onStart(item.id)
                item.listener.onDone(item.id)
                continue
            }
            if (!begin(item, next.rate)) { if (next.ended) broken.remove(item); continue }
            for (pcm in next.pieces) {
                write(item, pcm)
                if (playing !== item) break
            }
            if (next.ended) { if (playing === item) finish(item) else broken.remove(item) }
        }
    }

    private fun trackFor(rate: Int, attributes: AudioAttributes): AudioTrack {
        val held = track
        // THE RATE IS THE VOICE'S, AND A VOICE OF ANOTHER RATE GETS ITS OWN TRACK: no setPlaybackRate, no conversion.
        if (held != null && trackRate == rate && trackAttributes == attributes && held.state == AudioTrack.STATE_INITIALIZED) return held
        synchronized(trackLock) {
            track = null
            held?.let { try { it.release() } catch (_: Throwable) {} }
        }
        val builder = AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(bufferFrames(rate) * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
        // ANDROID'S OWN LOW-LATENCY REQUEST (owner, 2026-12-22): PERFORMANCE_MODE_LOW_LATENCY is API 26, and the buffer
        // asked for above is what it may not exceed. 16-bit PCM mono is the only encoding a TTS callback can carry.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        val made = builder.build()
        // bufferFrames takes maxOf(min / 2, floor), so only this line says which one the phone played - once per track, at
        // INFO, in the log he can send.
        try {
            val minBytes = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val minFrames = minBytes / 2
            EasyVoiceLogger.info(EasyVoiceLogger.TAG,
                "track " + rate + " Hz: platform minimum " + minBytes + " bytes (" + minFrames + " frames, " +
                (if (minBytes > 0) minFrames.toLong() * 1000L / rate else -1L) + " ms); asked " +
                bufferFrames(rate) + " frames (" + BUFFER_FLOOR_MS + " ms floor); the track holds " +
                made.bufferCapacityInFrames + " frames (" + made.bufferCapacityInFrames.toLong() * 1000L / rate + " ms)")
        } catch (_: Throwable) {}
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try { startThreshold31(made, startThresholdFrames(rate)) } catch (_: Throwable) {}
        }
        made.setPlaybackPositionUpdateListener(markerListener, playHandler)
        synchronized(trackLock) { track = made }
        trackRate = rate
        trackAttributes = attributes
        trackPitch = 1f
        trackSpeed = 1f
        return made
    }

    // AudioTrack.setStartThresholdInFrames is API 31: called only behind SDK_INT >= S, from its own method.
    @RequiresApi(Build.VERSION_CODES.S)
    private fun startThreshold31(t: AudioTrack, frames: Int): Int = t.setStartThresholdInFrames(frames)

    // THE BUFFER IS THE PLATFORM'S OWN MINIMUM, NOT OURS (owner, 2026-12-22: "buffer bahut problem hota hai" ...
    // "jitna chhota ho sake"): the track takes exactly getMinBufferSize at this rate, and a rate it refuses answers
    // < 0, which is the only case where the old 100 ms stands.
    private fun bufferFrames(rate: Int): Int {
        val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val floor = (rate * BUFFER_FLOOR_MS / 1000.0).toInt().coerceAtLeast(1)
        // The floor is BUFFER_FLOOR_MS, and a device with a bigger minimum keeps its own: the track takes the larger of
        // the two, so this is the number to step down against the same criterion.
        if (min <= 0) return floor
        return maxOf(min / 2, floor)
    }

    // THE TRACK STARTS ON ITS FIRST BURST, NOT ON A FULL BUFFER (owner, 2026-12-22: a one-word label took 840 ms). Below
    // Android 12 the threshold is the whole buffer and cannot be set; from 12 it is set once, at creation, to the
    // smaller of 10 ms and the buffer, and begin() no longer puts it back.
    private fun startThresholdFrames(rate: Int): Int =
        minOf(bufferFrames(rate), (rate / 100).coerceAtLeast(1))

    // THE PITCH AND THE SPEED GO TO THE TRACK TOGETHER, AND THE RATE NEVER MOVES (owner, 2026-12-22): a PlaybackParams
    // write does NOT touch the sample rate - AudioTrack resamples by adjustSampleRate(mSampleRate, pitch) - and the
    // track is created at the voice's rate, so this call carries only the item's own pitch and speed.
    private fun applyParams(t: AudioTrack, pitch: Float, speed: Float) {
        val p = pitch.coerceIn(0.25f, 4f)
        val s = speed.coerceIn(0.25f, 4f)
        if (p == trackPitch && s == trackSpeed) return
        try {
            t.playbackParams = PlaybackParams().setSpeed(s).setPitch(p)
            trackPitch = p
            trackSpeed = s
        } catch (ex: Throwable) {
            // A device that refuses the combination keeps the rate it was given and no pitch or speed change, which is the
            // state before this call rather than a wrong pitch.
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "In-app voice rate/pitch/speed: " + ex.toString())
        }
    }

    // A chunk starts on an idle track; false when it could not, its error already told.
    private fun begin(item: Item, rate: Int): Boolean {
        try {
            val trackStart = nowNs()
            val t = trackFor(rate, item.attributes)
            synchronized(trackLock) {
                if (dead(item)) return false
                playingOrder = item.order
                if (t.playState != AudioTrack.PLAYSTATE_PLAYING) t.play()
            }
            applyParams(t, item.pitch, item.speed)
            t.setVolume(item.volume.coerceIn(0f, 1f))
            playing = item
            playBase = t.playbackHeadPosition
            playFrames = 0
            trace = Trace(rate, t.bufferCapacityInFrames, t.underrunCount,
                if (lastMarkerNs != 0L) nowNs() - lastMarkerNs else -1L)
            item.listener.onStart(item.id)
            return true
        } catch (ex: Throwable) {
            if (dead(item)) return false
            // Not stop(order): the utterance goes on, and a later chunk may be this engine's again.
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "In-app voice playback: " + ex.toString())
            dropTrackContent()
            broken.add(item)
            item.listener.onError(item.id, TextToSpeech.ERROR_SYNTHESIS)
            return false
        }
    }

    private fun write(item: Item, pcm: ShortArray) {
        val t = track ?: return
        val tr = trace
        try {
            var offset = 0
            val piece = (trackRate / 10).coerceAtLeast(256)
            // Read BEFORE anything else touches the track: a real track raises this count from the mixer's own thread at the
            // moment it starves.
            var underrunsSeen = if (tr != null) t.underrunCount else 0
            // A WRITE THAT BEGINS ON AN EMPTY TRACK IS THE STARVATION ITSELF: the head has already played everything written
            // to this item, and the gap since the previous write returned is how long it was empty.
            if (tr != null && playFrames > 0 && t.playbackHeadPosition - playBase >= playFrames) {
                val now = nowNs()
                tr.starvedWindows++
                val d = if (tr.lastWriteEndNs != 0L) now - tr.lastWriteEndNs else 0L
                tr.starvedNs += d
                if (d > tr.starvedMaxNs) tr.starvedMaxNs = d
            }
            while (offset < pcm.size) {
                if (dead(item)) { flushIfDead(); return }
                val w0 = nowNs()
                val n = t.write(pcm, offset, minOf(piece, pcm.size - offset))
                if (n < 0) EasyVoiceLogger.error(EasyVoiceLogger.TAG, "AudioTrack.write returned " + n + " at " + trackRate + " Hz")
                if (tr != null) {
                    val w1 = nowNs()
                    val d = w1 - w0
                    tr.writeNs += d
                    if (d > tr.writeMaxNs) tr.writeMaxNs = d
                    val u = t.underrunCount
                    if (u > underrunsSeen) {
                        tr.underruns += u - underrunsSeen
                        if (tr.firstUnderrunAtNs < 0 && tr.t0 != 0L) tr.firstUnderrunAtNs = w1 - tr.t0
                        underrunsSeen = u
                    }
                }
                if (n < 0) throw IllegalStateException("AudioTrack.write = " + n)
                if (n == 0 && dead(item)) { flushIfDead(); return }
                offset += n
                playFrames += n
            }
            if (tr != null) tr.lastWriteEndNs = nowNs()
        } catch (ex: Throwable) {
            if (dead(item)) return
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "In-app voice playback: " + ex.toString())
            dropTrackContent()
            broken.add(item)
            item.listener.onError(item.id, TextToSpeech.ERROR_SYNTHESIS)
        }
    }

    // The chunk's sound is all written: its end is the marker at its last frame.
    private fun finish(item: Item) {
        val t = track
        if (t == null || playFrames == 0) {
            playing = null
            reportTrace("ended")
            item.listener.onDone(item.id)
            startNext()
            return
        }
        try {
            // A stream track does not start until its start threshold is reached: a chunk shorter than it lowers the threshold
            // (12+) or is filled out with silence.
            val capacity = t.bufferCapacityInFrames
            if (playFrames < capacity && Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                // Below Android 12 a stream track starts only when its buffer is full and that threshold cannot be set, so a short
                // chunk is filled out with silence to the platform's minimum - the smallest that wait can be.
                run {
                    val pad = ShortArray(capacity - playFrames)
                    var offset = 0
                    while (offset < pad.size) {
                        if (dead(item)) { flushIfDead(); return }
                        val n = t.write(pad, offset, pad.size - offset)
                        if (n <= 0) break
                        offset += n
                        playFrames += n
                    }
                }
            }
            marked = item
            t.notificationMarkerPosition = playBase + playFrames
        } catch (ex: Throwable) {
            if (dead(item)) return
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "In-app voice playback end: " + ex.toString())
            dropTrackContent()
            item.listener.onError(item.id, TextToSpeech.ERROR_SYNTHESIS)
        }
        reportTrace("ended")
    }

    // ONE LINE PER CHUNK, in the log the owner can send: every number above, so a run can say who was late instead of
    // a buffer size being guessed at.
    private fun reportTrace(why: String) {
        val tr = trace ?: return
        trace = null
        EasyVoiceLogger.info(EasyVoiceLogger.TAG,
            "playback " + why + ": " + tr.rate + " Hz, buffer " + msOf(bufferNsOf(tr)) +
            " (" + tr.capFrames + " frames); pieces " + tr.pieces + ", samples " + tr.samples +
            "; producer gap max " + msOf(tr.gapMaxNs) + " (" + tr.gapsOverBuffer + " over the buffer)" +
            "; write blocked " + msOf(tr.writeNs) + ", max " + msOf(tr.writeMaxNs) +
            "; starved " + tr.starvedWindows + " windows, " + msOf(tr.starvedNs) + ", max " + msOf(tr.starvedMaxNs) +
            "; dispatch max " + msOf(tr.dispatchMaxNs) +
            "; underruns +" + tr.underruns + (if (tr.firstUnderrunAtNs >= 0) " first at " + msOf(tr.firstUnderrunAtNs) else "") +
            (if (tr.sinceMarkerNs >= 0) "; " + msOf(tr.sinceMarkerNs) + " after the last chunk's end" else ""))
    }

    // Whatever a stopped or taken-back chunk left on the track goes, and so does what of them waits.
    private fun flushIfDead() {
        dropDeadWaiting()
        broken.removeAll { dead(it) }
        val current = playing ?: return
        if (!dead(current)) return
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

    // Ends every item up to `order`, at once: the track is paused (a write in progress returns), and the play thread
    // flushes what was written and drops what waits. A newer utterance's sound is not touched.
    fun stop(order: Long) {
        markStopped(order)
        // A producer waiting for room on a chunk this stop ends returns at once instead of waiting out its timeout.
        wakeProducers()
        synchronized(trackLock) {
            if (playingOrder <= order) try { track?.pause() } catch (_: Throwable) {}
        }
        playHandler.post { flushIfDead(); startNext() }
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
            waiting.clear()
            waitingByItem.clear()
            queueLock.lock()
            try { queuedSamples = 0; room.signalAll() } finally { queueLock.unlock() }
            broken.clear()
        }
    }
}
