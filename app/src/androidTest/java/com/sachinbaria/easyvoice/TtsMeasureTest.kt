package com.sachinbaria.easyvoice

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioTrack
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

// THE MEASUREMENTS THE OWNER'S COLD-START AND BUFFER NOTES NEED, ON AN ANDROID DEVICE (2026-12-23).
//
// Two questions, and this test answers both on the same device in the same run, which is the only way
// a comparison between them means anything:
//
//  1. WHAT THE OPTIMISATION LEVEL COSTS. PiperEngine asks ONNX Runtime for ALL_OPT, and the desktop
//     measurement put session creation at 322-363 ms for ALL_OPT against 204-239 ms for BASIC_OPT on
//     desktop x86-64. Those are desktop numbers and prove nothing about a phone. This test opens the SAME
//     model at BOTH levels, interleaved
//     and repeated, and reports every run: session creation cold (the first in the process) and warm, and
//     the synthesis time per run, and it compares the PCM the two levels produce sample for sample, so a
//     cheaper graph can never be adopted without its sound being proven identical.
//
//  2. WHAT A SHORT LABEL COSTS BEFORE IT IS HEARD, and whether the buffer starves. It speaks a one-word
//     label and a sentence through the real PiperEngine and records, per utterance, the time to onStart
//     (first audio) and to onDone, and the audio's own duration from the voice's sample rate. onDone later
//     than the audio's duration is silence at the END (the start-threshold padding); that is a different
//     thing from starvation DURING speech, which is what the player harness counts and what a listener
//     hears as a glitch.
//
// IT MEASURES, IT DOES NOT ASSERT A WIN. The assertions here are only that the engine worked at all
// (audio was produced, every utterance ended with onDone, both levels produced identical samples). The
// numbers go into the log; the decision is made from them.
//
// Runs in .github/workflows/tts-measure.yml on an API 34 x86_64 emulator with the host ABI added
// (-PevEmulatorAbis=x86_64), because the APK ships armeabi-v7a and arm64-v8a only. Emulator evidence,
// not a phone.
// THE ORDER MATTERS AND IS NOT LEFT TO THE RUNNER (run 51161529625): the level measurement opens
// the voice's own .onnx, and PiperEngine splits that file into halves the first time it speaks the
// voice, so anything that synthesises first takes the model away from it. a, b, c run in that order.
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class TtsMeasureTest {

    private val ctx: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    // The catalogue's smallest English voice, the same one EngineCompatTest uses: a real model, so the
    // numbers are the app's own path and not a fixture.
    private val voiceKey = "en_US-amy-low"

    private fun log(s: String) { println("TTSMEASURE " + s) }

    // ----- the voice ---------------------------------------------------------

    private fun ensureVoice() {
        if (PiperVoices.isInstalled(ctx, voiceKey)) return
        PiperVoices.loadCatalog(ctx)
        awaitTrue("the voice list") {
            PiperVoices.catalogFailed.value || PiperVoices.catalog.value?.any { it.key == voiceKey } == true
        }
        assertTrue("the voice list could not be read", PiperVoices.catalogFailed.value.not())
        val voice = PiperVoices.catalog.value?.firstOrNull { it.key == voiceKey }
        assertNotNull("the catalogue does not list $voiceKey", voice)
        var attempt = 0
        while (true) {
            PiperVoices.download(ctx, voice!!)
            val reason = awaitDownload(20 * 60 * 1000)
            if (reason == null) break
            if (reason != "network" || attempt >= 1) throw AssertionError("the voice download failed: $reason")
            attempt++
            Thread.sleep(5000)
        }
        assertTrue("$voiceKey is not installed", PiperVoices.isInstalled(ctx, voiceKey))
    }

    // ----- 1. the optimisation level ----------------------------------------

    private fun sessionOptions(level: OrtSession.SessionOptions.OptLevel): OrtSession.SessionOptions {
        // The app's own settings (PiperEngine.sessionOptions), with the level as the only difference.
        val o = OrtSession.SessionOptions()
        o.setIntraOpNumThreads(2)
        o.setInterOpNumThreads(1)
        o.setOptimizationLevel(level)
        o.setCPUArenaAllocator(false)
        o.setMemoryPatternOptimization(false)
        o.addConfigEntry("session.intra_op.allow_spinning", "0")
        o.addConfigEntry("session.inter_op.allow_spinning", "0")
        return o
    }

    private fun open(env: OrtEnvironment, model: File, level: OrtSession.SessionOptions.OptLevel): Pair<OrtSession, Long> {
        val o = sessionOptions(level)
        try {
            val t0 = System.nanoTime()
            val s = env.createSession(model.absolutePath, o)
            return Pair(s, (System.nanoTime() - t0) / 1_000_000)
        } finally {
            o.close()
        }
    }

    // THE MODEL'S OWN INPUTS, ASKED OF THE MODEL (run 51151894576): a single-speaker voice takes three
    // (input, input_lengths, scales) and no sid, and handing ONNX Runtime a fourth it does not declare
    // is OrtException "Unexpected number of inputs, expected [1,3) found 4". The names come from the
    // session, and an input this test has never seen stops it rather than being guessed at.
    private fun inputs(env: OrtEnvironment, session: OrtSession, ids: LongArray): Map<String, OnnxTensor> {
        val m = HashMap<String, OnnxTensor>()
        for (name in session.inputNames) {
            m[name] = when (name) {
                "input" -> OnnxTensor.createTensor(env, LongBuffer.wrap(ids), longArrayOf(1, ids.size.toLong()))
                "input_lengths" -> OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(ids.size.toLong())), longArrayOf(1))
                "scales" -> OnnxTensor.createTensor(env, FloatBuffer.wrap(floatArrayOf(0.667f, 1.0f, 0.8f)), longArrayOf(3))
                "sid" -> OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(0)), longArrayOf(1))
                else -> throw AssertionError("the model has an input this test does not know: " + name)
            }
        }
        return m
    }

    // What one run of the model produced, as samples: the comparison is on these.
    private fun samples(result: OrtSession.Result): ShortArray {
        val first = result.get(0) as OnnxTensor
        val buf = first.floatBuffer
        val floats = FloatArray(buf.remaining()) { buf.get() }
        // The same scaling PiperEngine.level() does, so the comparison is of the sound the app would play.
        var peak = 1e-8f
        for (x in floats) { val a = kotlin.math.abs(x); if (a > peak) peak = a }
        return ShortArray(floats.size) { i -> ((floats[i] / peak).coerceIn(-1f, 1f) * 32767f).toInt().toShort() }
    }

    // OPT-IN, AND SAID SO OUT LOUD. build.yml's accessibility job runs the WHOLE androidTest set
    // (:app:connectedDebugAndroidTest, no class filter), and its APK carries no native engine for the
    // ABIs it runs on, so this test there could only fail -- after downloading a 63 MB voice. It runs
    // when the run asks for it (-Pandroid.testInstrumentationRunnerArguments.evMeasure=true, which is
    // what .github/workflows/tts-measure.yml passes) and otherwise is SKIPPED, not passed: assumeTrue's
    // message is what the report shows.
    private fun onlyWhenAsked() {
        val asked = InstrumentationRegistry.getArguments().getString("evMeasure") == "true"
        assumeTrue("skipped, not passed: this run did not ask for the TTS measurement " +
            "(pass -Pandroid.testInstrumentationRunnerArguments.evMeasure=true)", asked)
    }

    @Test
    fun aTheOptimisationLevelOnThisDevice() {
        onlyWhenAsked()
        ensureVoice()
        val model = PiperVoices.modelFile(ctx, voiceKey)
        assertTrue("the model is not on the phone", model.isFile)
        val env = OrtEnvironment.getEnvironment()
        val ids = LongArray(40) { 20L + (it % 30) }
        val levels = listOf(OrtSession.SessionOptions.OptLevel.BASIC_OPT, OrtSession.SessionOptions.OptLevel.ALL_OPT)

        // COLD: the very first session this process opens, at BASIC_OPT and at ALL_OPT, and then the
        // second of each. Alternated run to run so neither the level nor the order can be mistaken for
        // the page cache warming the file.
        var firstSamples: ShortArray? = null
        for (round in 1..2) {
            for (level in if (round % 2 == 1) levels else levels.reversed()) {
                val (session, created) = open(env, model, level)
                try {
                    val in0 = inputs(env, session, ids)
                    try {
                        // one warm-up run, then five timed runs: the app's own shape (a chunk is one run)
                        session.run(in0).use { }
                        var total = 0L
                        var best = Long.MAX_VALUE
                        var last: ShortArray? = null
                        repeat(5) {
                            val t0 = System.nanoTime()
                            session.run(in0).use { r -> last = samples(r) }
                            val dt = (System.nanoTime() - t0) / 1_000_000
                            total += dt
                            if (dt < best) best = dt
                        }
                        log("level=$level round=$round created=${created}ms inferenceAvg=${total / 5}ms inferenceBest=${best}ms samples=${last?.size}")
                        if (level == levels[0] && firstSamples == null) firstSamples = last
                        else if (level == levels[1] && firstSamples != null && last != null) {
                            // OUTPUT EQUIVALENCE: the cheaper graph must produce the same sound.
                            val a = firstSamples
                            val b = last
                            assertTrue("the two levels produced different lengths: ${a.size} against ${b.size}", a.size == b.size)
                            var diff = 0
                            var worst = 0
                            for (i in a.indices) {
                                val d = kotlin.math.abs(a[i].toInt() - b[i].toInt())
                                if (d != 0) diff++
                                if (d > worst) worst = d
                            }
                            log("output: BASIC_OPT against ALL_OPT, samples=${a.size}, differing=$diff, worst=$worst")
                            assertEquals("the two optimisation levels do not produce the same samples", 0, diff)
                        }
                    } finally {
                        in0.values.forEach { it.close() }
                    }
                } finally {
                    session.close()
                }
            }
        }
    }

    // ----- 2. what a label costs before it is heard -------------------------

    // A UTTERANCE, AND WHAT THE TRACK ITSELF DID WITH IT.
    //
    // onStart is the TTS service's CALLBACK timestamp: it says the engine handed the first piece of
    // sound over, not that a frame left the speaker. So beside it this reads the playing track's own
    // evidence, from the InAppPlayer the utterance runs on (the player whose buffer this branch
    // changed): the first moment its playback head is past zero is the first frame actually rendered,
    // to the test's 25 ms polling, and AudioTrack.getUnderrunCount() is the platform's own count of
    // times that track ran dry. headFrames at the end is what the track rendered, against the frames
    // the buffer was asked to hold, so terminal silence is visible as a head that stops rather than as
    // a starvation.
    private class Spoken(val startCbMs: Long, val firstHeadMs: Long, val endCbMs: Long,
                         val underruns: Int, val headFrames: Int, val rate: Int, val bufferFrames: Int,
                         val freshTrack: Boolean, val underrunsBefore: Int)

    // PiperEngine's own player, and its track: the utterance is played on it (Request.sink is null
    // here), so this is the buffer under test. Reflection keeps the production class untouched.
    private fun piperPlayer(): InAppPlayer? = try {
        val f = PiperEngine::class.java.getDeclaredField("player")
        f.isAccessible = true
        f.get(PiperEngine) as? InAppPlayer
    } catch (_: Throwable) { null }

    private fun playingTrack(): AudioTrack? = try {
        val f = PiperEngine::class.java.getDeclaredField("player")
        f.isAccessible = true
        val player = f.get(PiperEngine)
        val t = player.javaClass.getDeclaredField("track")
        t.isAccessible = true
        t.get(player) as? AudioTrack
    } catch (_: Throwable) { null }

    private fun speakAndTime(text: String, id: String): Spoken {
        val started = AtomicLong(0)
        val ended = AtomicLong(0)
        val error = AtomicInteger(-1)
        val t0 = System.nanoTime()
        val done = CountDownLatch(1)
        val listener = object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) { started.compareAndSet(0, System.nanoTime()) }
            override fun onDone(utteranceId: String?) { ended.compareAndSet(0, System.nanoTime()); done.countDown() }
            // onError(String) is ABSTRACT as well as deprecated, so an object expression must implement it
            // or the file does not compile; the annotation is what keeps the deprecated-API gate quiet,
            // the same way EngineCompatTest and the service itself do it. The two-argument form is the
            // one the framework calls.
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { error.set(TextToSpeech.ERROR); done.countDown() }
            override fun onError(utteranceId: String?, errorCode: Int) { error.set(errorCode); done.countDown() }
        }
        val underrunsBefore = playingTrack()?.let { try { it.underrunCount } catch (_: Throwable) { 0 } } ?: 0
        val firstHead = AtomicLong(0)
        // The head when this utterance began. A track is reused between utterances, so the head is a
        // track-lifetime counter: the frames THIS utterance rendered are the difference, and "first
        // presented frame" only means anything on a track that started at zero (a fresh one).
        val headAtBegin = AtomicInteger(-1)
        val underruns = AtomicInteger(0)
        val head = AtomicInteger(0)
        val rate = AtomicInteger(0)
        val bufferFrames = AtomicInteger(0)
        val poller = Thread {
            while (done.count > 0L) {
                val t = playingTrack()
                if (t != null) {
                    try {
                        if (rate.get() == 0) { rate.set(t.sampleRate); bufferFrames.set(t.bufferSizeInFrames) }
                        val u = t.underrunCount
                        if (u > underruns.get()) underruns.set(u)
                        val h = t.playbackHeadPosition
                        if (headAtBegin.get() < 0) headAtBegin.set(h)
                        if (h > 0 && headAtBegin.get() == 0 && firstHead.get() == 0L) firstHead.set(System.nanoTime())
                        if (h > head.get()) head.set(h)
                    } catch (_: Throwable) { }
                }
                try { Thread.sleep(25) } catch (_: InterruptedException) { return@Thread }
            }
        }
        poller.isDaemon = true
        poller.start()
        PiperEngine.speak(ctx, PiperEngine.Request(voiceKey, text, 1f, 1f, 1f,
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
            1L, id, listener))
        assertTrue("$id did not finish in two minutes", done.await(2, TimeUnit.MINUTES))
        poller.join(500)
        assertEquals("$id reported an error instead of speaking", -1, error.get())
        val startCb = if (started.get() == 0L) -1L else (started.get() - t0) / 1_000_000
        val headMs = if (firstHead.get() == 0L) -1L else (firstHead.get() - t0) / 1_000_000
        val endCb = (ended.get() - t0) / 1_000_000
        val begin = if (headAtBegin.get() < 0) 0 else headAtBegin.get()
        return Spoken(startCb, headMs, endCb, underruns.get(), head.get() - begin, rate.get(),
            bufferFrames.get(), begin == 0, underrunsBefore)
    }

    @Test
    fun bWhatALabelAndASentenceCost() {
        onlyWhenAsked()
        ensureVoice()
        // THE PATH: PiperEngine.speak with no sink plays through its own InAppPlayer, which is the player
        // this branch changed (buffer = the platform minimum, start threshold set once). The service's
        // DIRECT callback path (EasyVoiceTtsService, callbackDirect) hands the PCM to the platform TTS
        // service's own AudioTrack instead and is NOT measured here: that track's buffer is not ours to
        // set. Said here so these numbers are never read as the direct path's.
        log("path: PiperEngine -> InAppPlayer (the buffer this branch changed); direct callback path not measured")
        // Alternated, repeated: the same shape as the level measurement, so a first-run effect cannot be
        // read as the label being cheap or expensive.
        for (round in 1..2) {
            val label = speakAndTime("Settings", "label-$round")
            val sentence = speakAndTime("Easy Voice speaks this sentence on the phone.", "sentence-$round")
            for ((what, s2) in listOf("label" to label, "sentence" to sentence)) {
                val bufferMs = if (s2.rate > 0) s2.bufferFrames * 1000.0 / s2.rate else -1.0
                log("round=$round $what: onStartCallback=${s2.startCbMs}ms onDoneCallback=${s2.endCbMs}ms" +
                    " renderedFramesThisUtterance=${s2.headFrames} rate=${s2.rate}" +
                    " trackBufferFrames=${s2.bufferFrames} trackBufferMs=" + String.format("%.1f", bufferMs) +
                    " underrunsCumulative=${s2.underruns}" +
                    (if (s2.freshTrack) " firstPresentedFrame=${s2.firstHeadMs}ms" else " firstPresentedFrame=n/a(track already playing)"))
                assertTrue("$what produced no audio at all", s2.startCbMs >= 0)
                assertTrue("$what never rendered a frame on its track", s2.firstHeadMs >= 0)
            }
        }
        PiperEngine.release(1L)
    }

    // ----- 3. THE BUFFER: the platform minimum against the old 100 ms floor --

    // THE OWNER'S RULE IS NO GLITCH IN EXCHANGE FOR A SMALLER BUFFER (2026-12-23). Run 51151894576
    // counted four underruns in about nine seconds of speech on the platform-minimum track, so before any
    // decision the same utterances are spoken on the same device in the same boot, once at the platform
    // minimum and once at the old 100 ms floor, and the platform's own underrun count is read for each.
    // If both run dry, the writer stalls; if only the small one does, the buffer is the cause.
    @Test
    fun cTheBufferAgainstUnderruns() {
        onlyWhenAsked()
        ensureVoice()
        val player = piperPlayer()
        assertNotNull("PiperEngine has no player to measure", player)
        var rate = 16000
        for (phase in listOf("platformMinimum", "hundredMs")) {
            player!!.dropTrackForTest()
            player.bufferFramesForTest = if (phase == "platformMinimum") 0 else rate / 10
            val label = speakAndTime("Settings", phase + "-label")
            if (label.rate > 0) rate = label.rate
            val sentence = speakAndTime("Easy Voice speaks this sentence on the phone.", phase + "-sentence")
            for ((what, s2) in listOf("label" to label, "sentence" to sentence)) {
                val ms = if (s2.rate > 0) s2.bufferFrames * 1000.0 / s2.rate else -1.0
                log("buffer phase=" + phase + " " + what + ": bufferFrames=" + s2.bufferFrames +
                    " bufferMs=" + String.format("%.1f", ms) +
                    " underrunsDuringUtterance=" + (s2.underruns - s2.underrunsBefore) +
                    " underrunsCumulative=" + s2.underruns +
                    " onStartCallback=" + s2.startCbMs + "ms onDoneCallback=" + s2.endCbMs + "ms")
            }
        }
        // Leave the player as the test found it: the platform minimum again, and a fresh track, but no
        // release. Releasing here left the next utterance waiting forever (run 51161529625: "label-1 did
        // not finish in two minutes"), and the last test in the class does the release.
        player!!.bufferFramesForTest = 0
        player.dropTrackForTest()
    }

    // ----- the same helpers EngineCompatTest uses ---------------------------

    private fun awaitDownload(timeoutMs: Long): String? {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            PiperVoices.failures.value[voiceKey]?.let { return reason(it) }
            if (PiperVoices.isInstalled(ctx, voiceKey)) return null
            Thread.sleep(250)
        }
        throw AssertionError("timed out waiting for the voice download")
    }

    private fun reason(id: Int): String = when (id) {
        R.string.piper_failed_storage -> "not enough storage"
        R.string.piper_failed_network -> "network"
        R.string.piper_failed_damaged -> "the downloaded file did not match its sha256"
        R.string.piper_failed_unsupported -> "the voice's phoneme type is not supported"
        R.string.piper_failed_unusable -> "ONNX Runtime refused the model"
        R.string.piper_failed_setup -> "eSpeak NG's data could not be set up"
        else -> "string id " + id
    }

    private fun awaitTrue(what: String, timeoutMs: Long = 10 * 60 * 1000, poll: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (poll()) return
            Thread.sleep(250)
        }
        throw AssertionError("timed out waiting for $what")
    }
}
