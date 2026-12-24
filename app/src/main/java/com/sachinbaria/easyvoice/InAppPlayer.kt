package com.sachinbaria.easyvoice
import com.sachinbaria.easyvoice.trace.Trace as TraceLog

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

// ==========================================================================
//  THE SOUND OF A VOICE EASY VOICE SPEAKS ITSELF (Piper's, since 2026-11-25):
//  played here, on our own AudioTrack.
//
//  Every other engine plays its own audio and tells us when it is done; an
//  in-app voice is not another app, and the utterance's SynthesisCallback
//  cannot carry it in order with other engines' chunks (one start() per
//  utterance, one sample rate, and no "played" signal). So a chunk plays on our
//  own AudioTrack (the request's attributes, as AOSP builds them), and its end
//  is an EVENT: the track's marker at the chunk's last frame (onMarkerReached)
//  -- no clock.
//
//  One player per engine (PiperEngine's), each with its own
//  thread: written by the engine's synthesis thread through play/end/fail, so
//  the next piece of a long chunk is made while this one plays.
//
//  THE NEXT CHUNK WAITS HERE, MADE, FOR ITS TURN (owner, 2026-12-08: "paper
//  voices ki bhi apni speak wali aur Hamara speakpipe wala ... speak wala Jo
//  system Hai vah Ek Hi Jagah ka use Karen"). The speak pipeline hands an
//  engine its next chunk while the current one plays (QUEUE_ADD), and from
//  2026-12-08 it hands Piper its next chunk the same way: HELD (Item.released
//  false). Its sound is made at once on the synthesis thread and kept here, in
//  memory, in the order it came; it starts when the service lets it
//  (startHeld, at the chunk in front's end -- an engine's or Piper's own) and
//  nothing in front of it is still playing. So a Piper chunk after another
//  chunk is heard the moment that one ends, instead of after its own synthesis.
//  A chunk that is not held starts as soon as its first sound is here.
//
//  STOP is by ORDER: every item carries its utterance's order (rising, also
//  across service instances), and stop(order) ends every item up to it -- the
//  track is paused and flushed, and what waits is dropped -- while a newer
//  utterance's item is left alone. One item is ended by cancel (the service
//  took back the chunk queued ahead): it is dropped and never heard. The
//  engine stops its own running inference with the same order (stopped) or
//  item (cancelled).
//
//  THE BUFFER, from AOSP's own source (frameworks/av, read 2026-12-08 at main
//  and at android-7.0.0_r1, 8.0.0_r1, 11.0.0_r1, 12.0.0_r1):
//   - A stream track starts once its written frames reach its start threshold
//     (Track::isReady): the effective buffer size on Android 7 to 10
//     (getBufferSizeInFrames), min(start threshold, buffer size) from 11; the
//     threshold defaults to the whole buffer (createTrack_l passes SIZE_MAX,
//     clamped to frameCount). After a flush it is FS_FILLING again (reset());
//     after an underrun's BUFFER TIMEOUT (kMaxTrackRetries, 50 mixer cycles)
//     the track is only disabled and plays at once when written again.
//   - A Piper chunk's first sound is one decoder chunk, 32 latent frames x 256
//     = 8,192 samples (371 ms at 22,050 Hz, 512 ms at 16,000 Hz), written at
//     once: it fills any buffer below that, so the buffer size does not delay
//     the first word. The buffer is now exactly what the platform's own
//     getMinBufferSize answers for this rate, mono 16-bit -- the smallest buffer
//     the platform will play without underrunning (owner, 2026-12-22: "buffer
//     bahut problem hota hai" ... "jitna chhota ho sake"). AOSP's 100 ms floor
//     stands only where the platform refuses to answer (a negative minimum), so
//     a device that cannot answer still speaks. PERFORMANCE_MODE_LOW_LATENCY is
//     asked for on API 26+, which lets the framework pick the mixer's low-latency
//     path; it changes no sample and no rate.
//   - A chunk SHORTER than the start threshold never starts by itself, so the
//     threshold is set ONCE, when the track is made: the smaller of the buffer
//     and 10 ms of the rate, through setStartThresholdInFrames (API 31+).
//     begin() no longer raises it per chunk, and on Android 12+ nothing is
//     padded: a short chunk starts as soon as its frames are written. Below API
//     31 there is no such setter, so a short chunk is still filled out with
//     silence to the buffer (finish()), and that is the only place silence is
//     added. AOSP's own BlockingAudioTrack stop()s a short utterance instead,
//     which this track cannot do: stop() pauses AudioTrack's callback thread,
//     and the chunk's end marker would never come.
//   - It can never be a FAST track (FastMixer): Threads.cpp createTrack_l
//     requires the output's own sample rate, and a Piper voice is 16,000 or
//     22,050 Hz.
//   - A VOICE OF ANOTHER RATE GETS ITS OWN TRACK (owner, 2026-12-22: "jo
//     shifting wala code hai jo 16 pe baj raha tha, wo sab kuch jo low-high kar
//     raha tha, wo hata hi do"). The track used to be kept and setPlaybackRate()d
//     to the next voice's rate, which converts one rate into another; that is the
//     shifting, and it is gone. The track is made again at the rate of the voice
//     about to speak, so no sample is ever converted. Mixed 16,000 and 22,050 Hz
//     voices cost one createTrack at the change and nothing else.
// ==========================================================================
class InAppPlayer(threadName: String,
                  // WHAT THIS PLAYER HOLDS, AND HOW LONG A PRODUCER WAITS FOR ROOM
                  // (STRESS, below). Both are the defaults for the app; the stress
                  // harness (tools/verify/playerstress) drives other values.
                  private val maxQueuedSamples: Long = MAX_QUEUED_SAMPLES,
                  private val maxWaitMillis: Long = MAX_WAIT_MILLIS) {
    companion object {
        // THE SOUND A CHUNK IS AHEAD BY IS KEPT HERE, AND IT HAS TO BE BOUNDED
        // (2026-12-22). The synthesis thread makes a chunk's pieces far faster
        // than they are heard -- a phone makes a second of speech in a fraction
        // of a second -- and every piece not yet written to the track is a
        // ShortArray in `waiting`. One chunk is one language's run of text, so a
        // long article is ONE chunk: measured in tools/verify/playerstress, 3,000
        // pieces (18.5 minutes of speech, 47 MB of PCM) were all held in RAM
        // before this bound, in the process a screen reader depends on. A chunk
        // queued ahead (held) is the same: all of its sound is made at once.
        // So a producer that runs past the bound waits for the player to drain
        // (play), and at most MAX_WAIT_MILLIS for it: a chunk that never plays
        // (never let play, never cancelled) cannot wedge the synthesis thread,
        // it only lets the queue past the bound one piece every MAX_WAIT_MILLIS.
        // 1,048,576 samples is 47 s of speech at 22,050 Hz, 2 MB.
        const val MAX_QUEUED_SAMPLES = 1048576L
        const val MAX_WAIT_MILLIS = 3_000L

        // THE BUFFER FLOOR IS ONE NUMBER, AND IT IS BEING STEPPED DOWN (owner,
        // 2026-12-23: "buffer ke saath kuch tareeka hoga, dhang se dekho", and on the
        // measurement: "try it, then we'll see"). It was the literal `rate / 10`; it is
        // named here so a step is one number and a review of a step is one line.
        //
        // WHAT IS MEASURED SO FAR (emulator, API 30 and API 34, the 32-line sweep, run
        // 51241511550): at 100 ms every line reported underruns +0 and starved 0
        // windows, 0 ms - the track never ran dry at this size, so this floor is not
        // what starves it. That is emulator evidence, not a phone's: the value that
        // lands is the one the owner tests on his own device, and the rule stands that
        // no glitch is bought with a smaller buffer.
        // 44 IS THE LANDED VALUE, AND IT IS THE SMALLEST NUMBER ANY SUPPORTED PLATFORM
        // ACCEPTS (owner, 2026-12-23). Measured, not picked: every Android level the app
        // supports was asked its own getMinBufferSize at 16 kHz, one utterance each
        // (tools/ci/platform-min.sh, twelve levels):
        //   API 24, 25, 26, 28, 29 -> 48 ms (776 frames; 29 gives 774)
        //   API 30, 31, 32, 33     -> 44 ms (716 frames; 33 gives 712)
        //   API 34, 35, 36         -> 91.5 ms (1464 frames)
        // At 44 the floor stops being ours on the images that accept it and becomes the
        // platform's everywhere else, because bufferFrames takes maxOf(platform, floor).
        // 48 would only be a smaller arbitrary number; 44 is the one with a reason.
        //
        // WHAT IT BUYS, STATED PLAINLY SO NOBODY OVERREADS IT LATER: 4 ms on API 30 to 33.
        // Nothing on 24 to 29, nothing on 34 and up - and on Android 14 and 15 the
        // platform's own 91.5 ms stands whatever this constant says, so the buffer cannot be
        // the reason for lag on those phones. The descent was clean at every step on API 30
        // (91.5, 80, 64, 48, 44: all 32 lines, underruns +0, starved 0 windows, 0 ms), which
        // is what makes 44 safe rather than merely small.
        const val BUFFER_FLOOR_MS = 44.0
    }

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
        // May be heard: false for a chunk queued ahead until the service lets it
        // play (startHeld). Set from the service's thread, read here.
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

    // A piece of the item's sound, 16-bit mono at `rate`. Called by the
    // synthesis thread, which waits here while the player holds its bound
    // (STRESS, at the top): the piece is never dropped, only its making is
    // slowed to the speed it is heard.
    fun play(item: Item, rate: Int, pcm: ShortArray) {
        awaitRoom(item, pcm.size)
        // Counted from HERE, not when the play thread gets to it: until then the
        // piece is a message holding its ShortArray in the play thread's queue,
        // which grows exactly as `waiting` does -- a chunk's whole sound, while
        // the play thread is busy in a blocking write.
        queued(pcm.size.toLong())
        // The producer's side of the trace: when this piece arrived, and the gap
        // since the one before it. Read on the playing ORDER, not on `playing`:
        // this is the synthesis thread and only a volatile read is safe here.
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

    // The producer's wait (play). Returns when there is room, when the item is
    // already dead (stopped or taken back), or after maxWaitMillis -- never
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

    // The items whose sound is waiting for its turn, in the order they came:
    // each one's pieces, its rate, and whether all of it is made.
    private class Waiting(val item: Item) {
        var rate = 0
        val pieces = ArrayDeque<ShortArray>()
        var samples = 0L
        var ended = false
    }
    private val waiting = ArrayDeque<Waiting>()
    // The same entries by item (STRESS, at the top): a piece finds its own entry
    // in one step and a take-back drops it in one. A search for each made a
    // burst of n chunks cost n^2 (measured, tools/verify/playerstress: 0.4 us a
    // piece at 250 entries, 3.1 us at 2,000 before this).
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
    // A producer waiting for room (play) is told when the queue drains or when
    // what it waits for is dead.
    private fun queued(delta: Long) {
        queueLock.lock()
        try {
            queuedSamples += delta
            if (delta < 0) room.signalAll()
        } finally { queueLock.unlock() }
        // DEPTH AT EVERY OFFER AND EVERY TAKE (owner, 2026-12-24): "no sound" can
        // start here as easily as at the engine, and a queue that is full or empty
        // at the wrong moment says which.
        TraceLog.event(TraceLog.AUDIO, "queue") { "delta=" + delta + " samples=" + queuedSamples }
    }
    private fun wakeProducers() {
        queueLock.lock()
        try { room.signalAll() } finally { queueLock.unlock() }
    }
    // Items whose playback failed (their error already told): the rest of their
    // sound, still coming from the synthesis thread, is not played -- it would
    // start the chunk again from the middle, under its retry on another engine.
    // Each leaves at its end() or fail(), the synthesis thread's last word on it.
    private val broken: MutableSet<Item> = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Item, Boolean>())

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

    // WHO IS LATE, IN ONE PLACE (2026-12-23; owner: "buffer ke saath kuch tareeka
    // hoga, dhang se dekho"). Two buffer sizes were measured on the same boot and
    // both ran dry identically, so the size is not the variable: the question is
    // who does not write in time. Three things answer it and they only answer
    // together, so one record per chunk holds all three:
    //   - the producer's gaps: when each piece of sound arrived from the synthesis
    //     thread, and how many gaps were longer than the track's own buffer;
    //   - the writer's own blocking: how long AudioTrack.write took, because a
    //     writer stuck inside a write is a writer not feeding the track;
    //   - the track's own underrun count, sampled at every write, with the moment
    //     it rose.
    // A STARVATION WINDOW is where they meet: a write that begins after the track
    // has already played everything written to it. The track was empty, and the two
    // numbers that say why are the producer gap before that write (the producer was
    // late) and the time spent inside the previous write (the writer was). Nothing
    // here changes what is played or when; it is one log line per chunk.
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
    // One clock, so a harness can drive it: tools/verify/inappplayer replaces this
    // line with its own virtual clock, which is how the trace is proven to count
    // what it says it counts.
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
        // What was heard of it so far stops: the chunk is spoken again on another
        // engine (the service's hand-over), from its start, and must not be
        // heard under it.
        if (playing === item) dropTrackContent()
        reportTrace("failed")
        forget(item)
        item.listener.onError(item.id, code)
        startNext()
    }

    private fun forget(item: Item) { dropWaiting(item) }

    // The next waiting item starts when nothing plays, it may be heard, and its
    // first sound is here (or it is all made and silent).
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
        // THE RATE IS THE VOICE'S, AND A VOICE OF ANOTHER RATE GETS ITS OWN TRACK
        // (see the header). No setPlaybackRate, no conversion, nothing to get
        // wrong: the track the samples are written to was created at the rate they
        // were made at.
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
        // ANDROID'S OWN LOW-LATENCY REQUEST (owner, 2026-12-22: "Android ka buffer
        // size aur encoding ... taki latency bahut kam aaye"). PERFORMANCE_MODE_
        // LOW_LATENCY is API 26: the framework then picks the mixer's low-latency
        // path when the rate allows one and sizes the track's own buffer small,
        // and the buffer asked for above is what it may not exceed. The encoding
        // is the one Android plays natively and the only one a TTS callback can
        // carry: 16-bit PCM, mono. It changes no sample and no rate.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        val made = builder.build()
        // WHAT THE PLATFORM'S OWN MINIMUM IS ON THIS DEVICE (owner, 2026-12-23: he tests the
        // buffer on his own phone). This is the one number an emulator cannot answer for him:
        // bufferFrames takes maxOf(min / 2, floor), so a phone whose minimum is below the floor
        // plays the floor and a phone whose minimum is above it plays its own, and only this
        // line says which happened. Once per track, at INFO, in the log he can send.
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

    // AudioTrack.setStartThresholdInFrames is API 31: called only behind
    // SDK_INT >= S, from its own method (the verifier resolves it only there).
    @RequiresApi(Build.VERSION_CODES.S)
    private fun startThreshold31(t: AudioTrack, frames: Int): Int = t.setStartThresholdInFrames(frames)

    // THE BUFFER IS THE PLATFORM'S OWN MINIMUM, NOT OURS (owner, 2026-12-22:
    // "buffer bahut problem hota hai" ... "jitna chhota ho sake"). It was AOSP's
    // minimum raised to 100 ms "so one late write does not underrun"; on a phone
    // that 100 ms is what the owner hears as lag, and it is also the floor a short
    // chunk was padded up to. The track now takes exactly what getMinBufferSize
    // asks for at this rate, mono 16-bit -- the smallest buffer the platform
    // itself will play without underrunning. A rate it refuses answers < 0, and
    // only then does the old 100 ms stand, so a device that cannot answer still
    // speaks.
    private fun bufferFrames(rate: Int): Int {
        val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val floor = (rate * BUFFER_FLOOR_MS / 1000.0).toInt().coerceAtLeast(1)
        // THE FLOOR IS BUFFER_FLOOR_MS, AND A DEVICE WITH A BIGGER MINIMUM KEEPS ITS OWN. The track
        // takes the larger of the platform's own minimum and the floor: a phone whose minimum is
        // already bigger than the floor is unaffected by it, and the emulator's 91.5 ms minimum
        // becomes the floor. The floor was 100 ms because an earlier measurement showed both sizes
        // running dry on the same boot; the run of 2026-12-23 showed neither running dry at 100 ms, so
        // the number is being stepped down against the same criterion - underruns +0 and starved 0
        // windows on both API levels - and the owner tests the value that lands on his own phone.
        if (min <= 0) return floor
        return maxOf(min / 2, floor)
    }

    // THE TRACK STARTS ON ITS FIRST BURST, NOT ON A FULL BUFFER (owner,
    // 2026-12-22: a one-word label took 840 ms to be heard). Below Android 12 the
    // start threshold is the whole buffer and cannot be set; from 12 it can, so it
    // is set once, at creation, to the smaller of 10 ms and the buffer -- the
    // lowest that still leaves the mixer a burst to work with. Nothing raises it
    // again: begin() used to put it back to the whole buffer for the next chunk,
    // which is the wait this removes.
    private fun startThresholdFrames(rate: Int): Int =
        minOf(bufferFrames(rate), (rate / 100).coerceAtLeast(1))

    // THE PITCH AND THE SPEED GO TO THE TRACK TOGETHER, AND THE RATE NEVER
    // MOVES (owner, 2026-12-22). WHAT AOSP ACTUALLY DOES, read at main and
    // measured on this class by tools/verify/audioemit (2026-12-22): the rate a
    // track plays at is its own sample rate, which setPlaybackRate sets and which
    // a PlaybackParams write does NOT touch -- AudioTrack never reads
    // PlaybackParams' sample rate, it resamples by adjustSampleRate(mSampleRate,
    // pitch). Since the track is created at the voice's rate and a voice of
    // another rate gets its own track (see the header), no rate is converted
    // anywhere; this call carries only the item's own pitch and speed.
    private fun applyParams(t: AudioTrack, pitch: Float, speed: Float) {
        val p = pitch.coerceIn(0.25f, 4f)
        val s = speed.coerceIn(0.25f, 4f)
        if (p == trackPitch && s == trackSpeed) return
        try {
            t.playbackParams = PlaybackParams().setSpeed(s).setPitch(p)
            trackPitch = p
            trackSpeed = s
        } catch (ex: Throwable) {
            // A device that refuses the combination keeps the rate it was given
            // (trackFor's setPlaybackRate) and no pitch or speed change, which
            // is the state before this call rather than a wrong pitch.
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "In-app voice rate/pitch/speed: " + ex.toString())
        }
    }

    // A chunk starts: on an idle track (the chunk before ended at its marker, or
    // was stopped and flushed). False when it could not, its error already told.
    private fun begin(item: Item, rate: Int): Boolean {
        try {
            val trackStart = nowNs()
            val t = trackFor(rate, item.attributes)
            SynthTrace.span(item.id, "track", trackStart)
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
            SynthTrace.at(item.id, "begin")
            return true
        } catch (ex: Throwable) {
            if (dead(item)) return false
            // Not stop(order): the utterance goes on (the chunk is retried on
            // another engine, and a later chunk may be this engine's again).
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
            // Read BEFORE anything else touches the track: a real track raises this
            // count from the mixer's own thread at the moment it starves, and the
            // starvation check below asks the track for its head position.
            var underrunsSeen = if (tr != null) t.underrunCount else 0
            // A WRITE THAT BEGINS ON AN EMPTY TRACK IS THE STARVATION ITSELF: the
            // head has already played everything written to this item, so the track
            // had nothing while the app was not writing to it. How long it was
            // empty, and who was late, is the gap since the previous write returned.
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
                if (n < 0) {
                    // TraceLog, not Trace: this file has a private class of that name.
                    TraceLog.warn(TraceLog.AUDIO, "write.failed") { "ret=" + n + " rate=" + trackRate }
                }
                if (tr != null) {
                    val w1 = nowNs()
                    val d = w1 - w0
                    tr.writeNs += d
                    if (d > tr.writeMaxNs) tr.writeMaxNs = d
                    val u = t.underrunCount
                    if (u > underrunsSeen) {
                        TraceLog.warn(TraceLog.AUDIO, "underrun") { "count=" + u + " delta=" + (u - underrunsSeen) + " rate=" + trackRate }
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
            // A stream track does not start until its start threshold is reached
            // (see the header): a chunk shorter than it starts with the threshold
            // lowered to it (Android 12+), or filled out with silence.
            val capacity = t.bufferCapacityInFrames
            if (playFrames < capacity && Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                // Below Android 12 a stream track starts only when its buffer is
                // full and that threshold cannot be set, so a short chunk is filled
                // out with silence to the buffer. The buffer is the platform's
                // minimum now (bufferFrames), so this is the smallest that wait can
                // be; from 12 the track starts on its first burst and nothing is
                // added.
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

    // ONE LINE PER CHUNK, in the log the owner can send: every number above, so a
    // run can say who was late instead of a buffer size being guessed at.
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

    // On the play thread: whatever a stopped or taken-back chunk left on the
    // track goes, and so does what of them waits.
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

    // Ends every item up to `order`, at once: the track is paused (a write in
    // progress returns), and the play thread flushes what was written and
    // drops what waits. A newer utterance's sound is not touched.
    fun stop(order: Long) {
        markStopped(order)
        // A producer waiting for room on a chunk this stop ends returns at once
        // (awaitRoom's dead(item)) instead of waiting out its timeout.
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
