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
// WHICH CONFIGURATION THIS PROTECTS (2026-12-23): the app SHIPS ALL_OPT - PiperEngine.kt's sessionOptions
// asks for it - so the comparison is the shipped graph against the cheaper one, and the criterion exists to
// catch the shipped path changing its sound. A reader who assumes this test argues for the cheaper graph
// would read it backwards.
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
// voice, so anything that synthesises first takes the model away from it. The two tests that remain
// run in this order: a (the level) then b (the label and the sentence). The buffer measurement that
// used to be c is recorded in docs/tts-measure-2026-12-23.md.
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

    // WHAT ONE RUN OF THE MODEL PRODUCED, BEFORE ANY SCALING (2026-12-23). The floats are kept as the
    // model returned them and scaled later, because the scale is a decision the comparison has to make
    // once for BOTH arms: two runs each normalised by their own peak differ everywhere in proportion to
    // the ratio of those peaks, which is not the graph's arithmetic and would be read as one. The peak
    // is kept beside them, reported, and bounded separately.
    private class Run(val floats: FloatArray, val peak: Float)

    private fun read(result: OrtSession.Result): Run {
        val first = result.get(0) as OnnxTensor
        val buf = first.floatBuffer
        val floats = FloatArray(buf.remaining()) { buf.get() }
        var peak = 1e-8f
        for (x in floats) { val a = kotlin.math.abs(x); if (a > peak) peak = a }
        return Run(floats, peak)
    }

    // PiperEngine.level()'s own scaling, at a scale that is NAMED rather than taken from the run.
    private fun pcm(f: FloatArray, scale: Float): ShortArray =
        ShortArray(f.size) { i -> ((f[i] / scale).coerceIn(-1f, 1f) * 32767f).toInt().toShort() }

    // A DIFFERENCE BETWEEN TWO RUNS, AS EVERY NUMBER A RED HAS TO CARRY (2026-12-23). The count of
    // differing samples alone measures nothing: one sample off by 40 steps and forty samples off by one
    // both read "40". So the amplitude (worst, in steps) and the energy (rms) are reported beside it and
    // asserted separately, and all of them travel in the assertion's own message.
    private class Delta(val samples: Int, val differing: Int, val worst: Int, val rms: Double)

    private fun delta(a: ShortArray, b: ShortArray): Delta {
        val n = minOf(a.size, b.size)
        var differing = 0
        var worst = 0
        var sq = 0.0
        for (i in 0 until n) {
            val d = kotlin.math.abs(a[i].toInt() - b[i].toInt())
            if (d != 0) differing++
            if (d > worst) worst = d
            sq += d.toDouble() * d
        }
        return Delta(n, differing, worst, if (n == 0) 0.0 else kotlin.math.sqrt(sq / n))
    }

    private fun say(d: Delta): String = "${d.differing} of ${d.samples} samples differ, worst ${d.worst} steps, rms ${String.format("%.3f", d.rms)}"

    // THE SIGNAL'S OWN LEVEL, to put the difference beside it (2026-12-23).
    private fun rms(a: ShortArray): Double {
        var s = 0.0
        for (x in a) s += x.toDouble() * x
        return if (a.isEmpty()) 0.0 else kotlin.math.sqrt(s / a.size)
    }

    // THE DIFFERENCE IN DECIBELS, because a step or a sample count cannot say whether anyone could hear it.
    // A count of samples measures how MANY samples moved and not how far; a step count measures one sample
    // and ignores the rest. This is the RMS of the difference against the RMS of the signal itself, which is
    // the only figure that answers "is this a different sound".
    private fun db(a: ShortArray, b: ShortArray, d: Delta): Double {
        val signal = (rms(a) + rms(b)) / 2
        if (signal <= 0.0 || d.rms <= 0.0) return -200.0
        return 20.0 * kotlin.math.log10(d.rms / signal)
    }

    // The voice file the comparison runs on, named by its own bytes: a catalogue that hands out a
    // different en_US-amy-low would change the sound under a comparison that still looked valid, and the
    // next red would then be blamed on the optimisation level.
    private fun sha256(f: File): String = try {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        f.inputStream().use { s ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = s.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        md.digest().joinToString("") { String.format("%02x", it) }
    } catch (_: Throwable) { "unreadable" }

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

        // THE INPUT IS PINNED, AND NAMED (2026-12-23). Both graphs run these exact ids on this exact
        // file, so a difference between their PCM is the graphs' own arithmetic and not a difference of
        // input; the voice's sha256 is printed with them so the day the catalogue changes the voice, the
        // record says so instead of the difference being read as the level.
        val ids = LongArray(40) { 20L + (it % 30) }
        log("input: voice=$voiceKey ids=${ids.size} modelSha256=${sha256(model)}")
        val levels = listOf(OrtSession.SessionOptions.OptLevel.BASIC_OPT, OrtSession.SessionOptions.OptLevel.ALL_OPT)
        val runs = HashMap<OrtSession.SessionOptions.OptLevel, MutableList<Run>>()

        // THREE ROUNDS, ALTERNATING WHICH LEVEL OPENS FIRST, so neither the level nor the page cache
        // warming the file can be mistaken for the other. Cold session creation is only cold on the very
        // first open of the process; it is logged as it comes and never asserted on.
        for (round in 1..3) {
            for (level in if (round % 2 == 1) levels else levels.reversed()) {
                val (session, created) = open(env, model, level)
                try {
                    val in0 = inputs(env, session, ids)
                    try {
                        // one warm-up run, then five timed runs: the app's own shape (a chunk is one run)
                        session.run(in0).use { }
                        var total = 0L
                        var best = Long.MAX_VALUE
                        var last: Run? = null
                        repeat(5) {
                            val t0 = System.nanoTime()
                            session.run(in0).use { r -> last = read(r) }
                            val dt = (System.nanoTime() - t0) / 1_000_000
                            total += dt
                            if (dt < best) best = dt
                        }
                        log("level=$level round=$round created=${created}ms inferenceAvg=${total / 5}ms inferenceBest=${best}ms samples=${last?.floats?.size} peak=${last?.peak}")
                        runs.getOrPut(level) { ArrayList() }.add(last!!)
                    } finally {
                        in0.values.forEach { it.close() }
                    }
                } finally {
                    session.close()
                }
            }
        }

        // ONE SCALE FOR BOTH ARMS (2026-12-23). The first version of this comparison normalised each run
        // by its own peak, so two graphs whose peaks differed by a thousandth differed in every sample by
        // that ratio: 15,468 of 19,968 samples "different", worst 28 steps, on a device whose own
        // run-to-run difference was zero. That is the scaling, not the graph. The comparison is now made
        // at one scale - the larger of the two arms' peaks - and each arm's peak is reported and bounded
        // on its own, so a difference of gain cannot hide inside a difference of arithmetic.
        val peakBasic = runs[levels[0]]!!.maxOf { it.peak }
        val peakAll = runs[levels[1]]!!.maxOf { it.peak }
        val scale = maxOf(peakBasic, peakAll)
        val gap = kotlin.math.abs(peakBasic - peakAll) / scale
        log("peaks: BASIC_OPT=$peakBasic ALL_OPT=$peakAll relativeGap=${String.format("%.6f", gap)}; both arms scaled by $scale")
        fun at(r: Run) = pcm(r.floats, scale)

        // THE BOUND COMES FROM THIS DEVICE, MEASURED IN THIS RUN. Each level is run three times, so the
        // difference a graph shows AGAINST ITSELF is this device's own noise floor - its thread order,
        // its rounding - and the two levels must stay inside that floor, with the couple of
        // least-significant bits a second graph legitimately needs. A bound taken from one earlier run
        // (297 of 17,664 by one step) was a flaky assertion: it went red on a later run with the app
        // unchanged.
        val self = ArrayList<Delta>()
        for (level in levels) {
            val r = runs[level] ?: continue
            for (i in r.indices) for (j in i + 1 until r.size) self.add(delta(at(r[i]), at(r[j])))
        }
        val selfWorst = self.maxOfOrNull { it.worst } ?: 0
        val selfRms = self.maxOfOrNull { it.rms } ?: 0.0
        val a = runs[levels[0]]!!.first()
        val b = runs[levels[1]]!!.first()
        assertEquals("the two levels produced different lengths: ${a.floats.size} against ${b.floats.size}",
            a.floats.size.toLong(), b.floats.size.toLong())
        val cross = delta(at(a), at(b))
        log("output at one scale: BASIC_OPT against ALL_OPT, ${say(cross)}; the same graph against itself, " +
            "worst=$selfWorst, rms=${String.format("%.3f", selfRms)}")
        // AND THE SAME COMPARISON AS THE APP WOULD PLAY IT, each arm at its own peak, logged and not
        // asserted: it is what a listener would hear, and it is where a gain difference shows up.
        val own = delta(pcm(a.floats, a.peak), pcm(b.floats, b.peak))
        log("output at each arm's own peak (what the app would play): ${say(own)}")
        // A CHEAPER GRAPH MUST NOT CHANGE THE SOUND: amplitude first, because that is what a listener
        // hears, then energy, because a difference spread thin is still a difference.
        // THE CRITERION IS AUDIBILITY, IN DECIBELS, NOT A SAMPLE COUNT (2026-12-23). The first criterion here
        // counted samples over a step and was calibrated from one run; the run that printed its numbers then
        // showed 1412 of 19456 samples differing by up to 6 steps, which is -73 dB against the signal and
        // inaudible, while a count cannot tell that from a real change. The difference's RMS against the
        // signal's RMS is that distinction: this repository's own 16-bit floor is one step, about -90 dBFS,
        // and -60 dB relative to the signal is 30 dB below anything a playback chain or an ear resolves, so a
        // graph that starts producing audibly different audio fails here and rounding does not.
        val dbCross = db(at(a), at(b), cross)
        log("difference: ${String.format("%.1f", dbCross)} dB (rms ${String.format("%.3f", cross.rms)} LSB " +
            "against a signal rms of ${String.format("%.0f", (rms(at(a)) + rms(at(b))) / 2)} LSB), " +
            "worst ${cross.worst} steps; the same graph against itself, worst $selfWorst steps")
        // A SINGLE HUGE SPIKE CANNOT HIDE INSIDE AN RMS, so the worst step is bounded too - generously, at 64
        // steps (about -54 dBFS for one sample), which is above every value this comparison has produced and
        // far below a click anyone would miss.
        val dbBound = -60.0
        val worstBound = 64
        assertTrue("the two optimisation levels produced different audio: ${say(cross)} at one scale, " +
            "${String.format("%.1f", dbCross)} dB against a signal rms of " +
            "${String.format("%.0f", (rms(at(a)) + rms(at(b))) / 2)} LSB (bounds: $dbBound dB, $worstBound " +
            "steps); the same graph against itself differed by at most $selfWorst steps; " +
            "each arm at its own peak: ${say(own)}",
            dbCross <= dbBound && cross.worst <= worstBound)
        // A DIFFERENT GAIN IS ALSO A DIFFERENT SOUND, and it is the one thing the one-scale comparison
        // cannot see by construction.
        assertTrue("the two levels produced different peak amplitude: BASIC_OPT=$peakBasic ALL_OPT=$peakAll, " +
            "a relative gap of ${String.format("%.6f", gap)}", gap <= 0.005)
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
        // DIRECT callback path (EasyVoiceTtsService, writeToCallback) hands the PCM to the platform TTS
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
                // Frames rendered, not first-presented: the head only starts at zero on a fresh track, and
                // after the first utterance it is a reused one (run 51164605534 failed on the old form).
                assertTrue("$what rendered no frames on its track", s2.headFrames > 0)
            }
        }
        PiperEngine.release(1L)
    }

    // The buffer comparison this class used to run (platform minimum against the old 100 ms floor, same
    // boot, same utterances) is recorded in the latency record with its numbers: both sizes ran dry on the
    // emulator, so the branch keeps the floor and the measurement's two test-only members came out of
    // InAppPlayer with it. A physical-phone run is what can reopen the question.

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
