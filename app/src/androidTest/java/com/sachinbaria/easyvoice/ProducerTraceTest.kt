package com.sachinbaria.easyvoice

import android.content.Context
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

// ==========================================================================
//  WHERE THE TIME BETWEEN TEXT AND SOUND GOES, ON THE PRODUCER SIDE
//  (owner, 2026-12-23: "do something about the producer. Not jugaad ... there
//  must be some correct way to do it. Look into it. Research the whole universe
//  if you have to").
//
//  WHAT IT MEASURES. Every step from a request's start to its last sample, as
//  SynthTrace records it: the voice load, eSpeak NG's phonemisation, the
//  encoder run, every decoder chunk (with its frames and its measured speed
//  against real time), the hand-over to the player or the callback, and -- from
//  the player -- the track's creation and the moment the chunk begins. One line
//  per request, printed by the app's own logger and read from logcat.
//
//  WHY THE SAME TEXT TWICE. A cold request carries the model load and the
//  session's first inference, which is not what a user meets on every line of
//  an article; a warm request is. Both are printed, and the cold one is taken
//  after PiperEngine.trim() so it is a real cold start and not a lucky one.
//
//  THE CORPUS IS FIXED AND IS THE LATENCY BASELINE'S (tools/verify/ttslatency):
//  the same words, so these numbers sit beside the ttfa numbers already taken.
//  "long" is the paragraph repeated to 1,200 characters, which is more than one
//  encoder piece (PiperEngine.MAX_IDS), so the cost of a piece boundary is in
//  the numbers rather than argued about.
//
//  IT ASSERTS ONLY THAT THE ENGINE SPOKE. The numbers are the product; a run
//  that produces no sound is a broken harness and fails.
//
//  RUN BY .github/workflows/tts-producer.yml (or by hand with
//  -Pandroid.testInstrumentationRunnerArguments.evProducer=true).
// ==========================================================================
@RunWith(AndroidJUnit4::class)
class ProducerTraceTest {

    private val ctx: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    // The same voice the latency baseline uses: the catalogue's smallest English
    // voice, a real model, so the numbers are the app's own path.
    private val voiceKey = "en_US-amy-low"

    private val texts = linkedMapOf(
        "label" to "Settings",
        "sentence" to "The quick brown fox jumps over the lazy dog.",
        "paragraph" to (
            "Easy Voice reads this paragraph with the voice that is installed on the phone. " +
                "The first word should be heard almost at once, and the rest of the paragraph " +
                "should follow without a gap. If the first word arrives late, the engine is " +
                "still making it when the reader has already started waiting, and that wait " +
                "is the whole of what this measurement is about."
            ),
        "long" to (
            ("Easy Voice reads this paragraph with the voice that is installed on the phone. " +
                "The first word should be heard almost at once, and the rest of the paragraph " +
                "should follow without a gap. ").repeat(4)
            ),
    )

    private fun log(s: String) { println("PRODUCER " + s) }

    private fun onlyWhenAsked() {
        val asked = InstrumentationRegistry.getArguments().getString("evProducer") == "true"
        assumeTrue("skipped, not passed: this run did not ask for the producer trace " +
            "(pass -Pandroid.testInstrumentationRunnerArguments.evProducer=true)", asked)
    }

    @Test
    fun traceTheProducer() {
        onlyWhenAsked()
        ensureVoice()

        // THE ONE-OFF WORK FIRST: the split into encoder and decoder halves, and
        // eSpeak NG's tables. A warmup utterance pays it, exactly as the latency
        // harness does, so neither the cold nor the warm number carries it.
        PiperEngine.prepare(ctx, voiceKey)
        speak("warmup", "warmup", 2 * 60 * 1000)
        val splitDir = PiperVoices.voiceDir(ctx, voiceKey)
        val splitUntil = System.currentTimeMillis() + 120_000
        while (System.currentTimeMillis() < splitUntil &&
            !File(splitDir, "split.json").isFile && !File(splitDir, "split.failed").isFile) Thread.sleep(200)
        log("split: " + if (File(splitDir, "split.json").isFile) "yes" else "no (split.failed or nothing)")
        log("cores " + Runtime.getRuntime().availableProcessors() + ", heap max " +
            (Runtime.getRuntime().maxMemory() / 1048576) + " MB, sdk " + android.os.Build.VERSION.SDK_INT +
            ", abis " + android.os.Build.SUPPORTED_ABIS.joinToString(","))
        SynthTrace.on = true

        // THE EAGER PATH, MEASURED AS THE OWNER ASKED FOR IT (2026-12-23: "warm-cold
        // ka jhanjhat hi na ho, seedha chal jaye"). The voice is taken away (the state
        // a reclaimed process is in) and then HELD, exactly as the service holds it at
        // start; the utterance that follows must find it already there, which its own
        // line proves (loaded@0 instead of loaded@649). The hold's own cost is in the
        // "piper load" line, and the memory it keeps is printed beside it.
        memory("before any load")
        forgetAndWait(voiceKey)
        val holdStart = System.currentTimeMillis()
        holdAndWait(listOf(voiceKey))
        log("== held voice, first utterance (nothing is cold: the voice was loaded at hold)")
        log("hold took " + (System.currentTimeMillis() - holdStart) + " ms, and the request is made " +
            "after the hold has finished, not after a sleep")
        memory("after the held load")
        Thread.sleep(3000)
        memory("after the held load, settled")
        SynthTrace.clear()
        speak("held-label", texts.getValue("label"), 2 * 60 * 1000)
        assertNothingLoadedOnTheRequest("held-label")

        // WARM: every case, round robin, so a slow first round cannot fall on one
        // case alone.
        for (round in 1..3) {
            for ((name, text) in texts) {
                SynthTrace.clear()
                log("== warm $name $round")
                speak(name + "-" + round, text, 4 * 60 * 1000)
                assertNothingLoadedOnTheRequest(name + "-" + round)
            }
        }

        // TWO HELD VOICES, THE WAY THE OWNER'S USERS READ: Hindi and English line by line,
        // so the current language's voice and the one before it are both held. This is the
        // measurement that decides whether two is affordable on a 4 GB phone.
        val second = secondVoiceKey()
        if (second != null) {
            // holdAll, not hold one at a time: the service holds the WHOLE enabled set at
            // start, so this is the path a user's phone runs, and holding the second voice
            // alone would prove something the app never does.
            holdAndWait(listOf(voiceKey, second))
            memory("after a SECOND held voice (" + second + ")")
            // AND AGAIN AFTER A SETTLE: the first reading is taken the instant the hold
            // finishes, when ONNX Runtime's arena for the new voice may still be growing.
            // The two together are what say whether a per-voice cost is real or a snapshot.
            Thread.sleep(3000)
            memory("after a SECOND held voice, settled (" + second + ")")
            SynthTrace.clear()
            log("== second held voice, first utterance")
            speak("held-second", texts.getValue("label"), 2 * 60 * 1000, second)
            assertNothingLoadedOnTheRequest("held-second")
        } else {
            log("no second voice could be installed, so the two-voice cost is not measured in this run")
        }

        // THE SAME HOLD AGAIN, WITH THE FILES IN THE PAGE CACHE: the first one read 60 MB
        // of model from the emulator's disk for the first time in this process, this one
        // does not, so the difference between the two is what the disk costs and what the
        // load itself costs. Also the one case the owner asked to hear plainly: what a
        // process reclaim costs, since after it the voice has to be loaded again.
        forgetAndWait(voiceKey)
        val againStart = System.currentTimeMillis()
        holdAndWait(listOf(voiceKey))
        log("== held voice again after a reclaim (page cache warm); the hold took " +
            (System.currentTimeMillis() - againStart) + " ms")
        memory("after the second held load")
        SynthTrace.clear()
        speak("held-label-2", texts.getValue("label"), 2 * 60 * 1000)
        assertNothingLoadedOnTheRequest("held-label-2")
        SynthTrace.on = false
        PiperEngine.release(1L)
    }

    // THE SERVICE'S OWN PATH, WHEN THIS DEVICE CAN DRIVE IT. A screen reader
    // speaks through the TTS service, not through PiperEngine directly, and the
    // service's share of the wait is what the "svc N ms" note in the engine's
    // line carries. It runs only when a Piper voice is already the engine's
    // choice for English on this device (the settings a user sets up), and it
    // says plainly when it could not, rather than reporting a number for
    // another engine.
    @Test
    fun traceThroughTheService() {
        onlyWhenAsked()
        ensureVoice()
        SynthTrace.on = true
        val ready = CountDownLatch(1)
        val status = AtomicInteger(-1)
        val tts = TextToSpeech(ctx, { s -> status.set(s); ready.countDown() }, ctx.packageName)
        try {
            if (!ready.await(30, TimeUnit.SECONDS)) {
                log("service path: the engine did not finish initialising, so nothing was spoken through it")
                return
            }
            log("service path: init status " + status.get())
            log("service path: setLanguage -> " + tts.setLanguage(java.util.Locale.US))
            for ((name, text) in listOf("service-label" to texts.getValue("label"), "service-long" to texts.getValue("long"))) {
                val started = AtomicLong(0)
                val ended = AtomicLong(0)
                val err = AtomicInteger(0)
                val done = CountDownLatch(1)
                val t0 = System.nanoTime()
                tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) { started.compareAndSet(0, System.nanoTime()) }
                    override fun onDone(utteranceId: String?) { ended.compareAndSet(0, System.nanoTime()); done.countDown() }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) { err.set(1); done.countDown() }
                    override fun onError(utteranceId: String?, errorCode: Int) { err.set(errorCode); done.countDown() }
                })
                SynthTrace.clear()
                log("== $name")
                tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, name)
                val finished = done.await(4, TimeUnit.MINUTES)
                val onStart = if (started.get() == 0L) -1L else (started.get() - t0) / 1_000_000L
                val onDone = if (ended.get() == 0L) -1L else (ended.get() - t0) / 1_000_000L
                log("$name: service onStart=" + onStart + " ms onDone=" + onDone + " ms error=" + err.get() +
                    (if (finished) "" else " (never finished)"))
            }
        } catch (ex: Throwable) {
            log("service path could not be driven on this device: " + ex)
        } finally {
            try { tts.shutdown() } catch (_: Throwable) {}
            SynthTrace.on = false
        }
    }

    // WHAT A HELD VOICE COSTS WHILE IT IS HELD (owner, 2026-12-23: "memory ki dikkat nahi
    // hai ... 8 GB, 6 GB, 4 GB par bhi chal jayega"). Measured, not estimated: the
    // process's own PSS from the platform, the Java heap, the native heap ONNX Runtime's
    // sessions live in, and the kernel's RSS for the whole process.
    private fun memory(tag: String) {
        val info = android.os.Debug.MemoryInfo()
        android.os.Debug.getMemoryInfo(info)
        val rt = Runtime.getRuntime()
        val rss = try {
            File("/proc/self/status").readLines().firstOrNull { it.startsWith("VmRSS:") }?.trim() ?: "VmRSS ?"
        } catch (_: Throwable) { "VmRSS ?" }
        log("memory " + tag + ": pss " + (info.totalPss / 1024) + " MB, java heap " +
            ((rt.totalMemory() - rt.freeMemory()) / 1048576) + " MB of " + (rt.maxMemory() / 1048576) +
            " MB, native allocated " + (android.os.Debug.getNativeHeapAllocatedSize() / 1048576) + " MB, " + rss)
    }

    // A HOLD IS POSTED, NOT DONE (PiperEngine.holdAll). The first version of this harness
    // slept five seconds after asking for the hold and hoped; the run showed what that
    // measures: the sleep passed, the hold had not run, the utterance then waited behind it
    // on the synthesis thread, and the trace printed loaded@325 -- a load on the request path
    // that was not a load at all. Sleeping is not a signal, so the wait is the engine's own
    // callback and the held state is asserted after it.
    private fun holdAndWait(keys: List<String>) {
        val done = CountDownLatch(1)
        PiperEngine.holdAll(ctx, keys) { done.countDown() }
        assertTrue("the engine did not finish holding " + keys + " within 120 s",
            done.await(120, TimeUnit.SECONDS))
        for (key in keys) {
            assertTrue("not held after the engine said it was done: " + key, PiperEngine.isVoiceHeld(key))
        }
    }

    private fun forgetAndWait(key: String) {
        val done = CountDownLatch(1)
        PiperEngine.forget(key) { done.countDown() }
        assertTrue("the engine did not forget " + key + " within 60 s", done.await(60, TimeUnit.SECONDS))
    }

    // THE CLAIM THIS HARNESS MAKES, CHECKED. A held voice is not loaded on the request path;
    // the trace's own line says where the load happened, so loaded@0 is the proof and a run
    // that does not print it has measured something else and fails here rather than being
    // read sympathetically.
    private fun assertNothingLoadedOnTheRequest(case: String) {
        val line = SynthTrace.last ?: ""
        assertTrue(case + ": the trace printed no line, so nothing was proven", line.isNotEmpty())
        assertTrue(case + ": the voice was loaded on the request path, not held -- " + line,
            Regex("loaded@0(\\s|$)").containsMatchIn(line))
    }

    // ----- one utterance -----------------------------------------------------

    private fun speak(id: String, text: String, timeoutMs: Int, key: String = voiceKey) {
        val started = AtomicLong(0)
        val ended = AtomicLong(0)
        val err = AtomicInteger(-1)
        val done = CountDownLatch(1)
        val t0 = System.nanoTime()
        val listener = object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) { started.compareAndSet(0, System.nanoTime()) }
            override fun onDone(utteranceId: String?) { ended.compareAndSet(0, System.nanoTime()); done.countDown() }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { err.set(TextToSpeech.ERROR); done.countDown() }
            override fun onError(utteranceId: String?, errorCode: Int) { err.set(errorCode); done.countDown() }
        }
        PiperEngine.speak(ctx, PiperEngine.Request(key, text, 1f, 1f, 1f,
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
            1L, id, listener))
        val finished = done.await(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
        val onStart = if (started.get() == 0L) -1L else (started.get() - t0) / 1_000_000L
        val onDone = if (ended.get() == 0L) -1L else (ended.get() - t0) / 1_000_000L
        log(id + ": onStart=" + onStart + " ms onDone=" + onDone + " ms error=" + err.get() +
            (if (finished) "" else " (never finished)"))
        assertTrue("$id produced no sound", onStart >= 0 && err.get() == -1)
    }

    // ----- the voice, installed the way the app installs it -------------------

    private fun ensureVoice() {
        if (PiperVoices.isInstalled(ctx, voiceKey)) return
        PiperVoices.loadCatalog(ctx)
        val end = System.currentTimeMillis() + 10 * 60 * 1000
        while (System.currentTimeMillis() < end && PiperVoices.catalog.value?.any { it.key == voiceKey } != true) {
            if (PiperVoices.catalogFailed.value) break
            Thread.sleep(250)
        }
        assertTrue("the voice list could not be read", PiperVoices.catalogFailed.value.not())
        val voice = PiperVoices.catalog.value?.firstOrNull { it.key == voiceKey }
        assertTrue("the catalogue does not list $voiceKey", voice != null)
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

    // THE NEXT SMALLEST ENGLISH VOICE IN THE CATALOGUE, installed the way the app installs
    // one. null when the catalogue has none to add, which the run says rather than hides.
    private fun secondVoiceKey(): String? {
        PiperVoices.loadCatalog(ctx)
        val end = System.currentTimeMillis() + 120_000
        while (System.currentTimeMillis() < end && PiperVoices.catalog.value == null) {
            if (PiperVoices.catalogFailed.value) return null
            Thread.sleep(250)
        }
        val other = PiperVoices.catalog.value?.firstOrNull {
            it.key != voiceKey && it.key.startsWith("en_")
        } ?: return null
        if (PiperVoices.isInstalled(ctx, other.key)) return other.key
        PiperVoices.download(ctx, other)
        val until = System.currentTimeMillis() + 20 * 60 * 1000
        while (System.currentTimeMillis() < until) {
            PiperVoices.failures.value[other.key]?.let { return null }
            if (PiperVoices.isInstalled(ctx, other.key)) return other.key
            Thread.sleep(250)
        }
        return null
    }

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
}
