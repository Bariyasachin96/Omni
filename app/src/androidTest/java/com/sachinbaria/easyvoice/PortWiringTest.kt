package com.sachinbaria.easyvoice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

// DOES THE SERVICE ACTUALLY REACH THE PORTED DETECTOR (owner, 2026-12-25: "आप भी test
// करो सारी चीज़ें, emulator, simulator सारी चीज़ों पे").
//
// The owner should not be the harness. This drives the SERVICE the way an app drives
// it - a TextToSpeech client on our own engine package, so onSynthesizeText runs with
// the app's own reading mode - in the four shapes that reach the three entry points,
// and then reads the log the service itself writes:
//
//   mix        plain text, no locale spans -> the chunk is UNKNOWN -> PortDirect.records
//   auto       ordinary text               -> the windowed detector -> PortDirect.windowed
//   auto+quick one character               -> the aggregate detector -> PortDirect.foldAndSpans
//   dual       any sentence                -> PortDirect.records, unconditionally
//
// WHAT IT ASSERTS, and it is the whole point: three lines - "PORT processDirect
// answered", "PORT detectWindowOrSpans answered", "PORT nativeFoldAndDetect answered" -
// and NO "PORT FALLBACK" line. Before those, each of the four reads is spoken until its
// OWN call line is in the log (the dual read's is attributed by mode, since processDirect
// is also the mixed read's entry point); a read whose line never appears fails on the
// three lines below, with the entry point named. It asserts on the log
// text rather than on a counter the test can read directly, because the log is the
// channel a person reads; a test that reads a different channel proves a different
// thing. A missing line fails with the name of the entry point that was not reached,
// not with a count.
//
// WHAT IT CANNOT PROVE, said here rather than discovered later: an emulator has no real
// engines and no speaker, so this proves the WIRING and nothing about how speech sounds
// on a phone. The engine work happens after detection, so a synthesis that fails on an
// emulator still leaves the detection lines this test reads.
@RunWith(AndroidJUnit4::class)
class PortWiringTest {

    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    // One client for the whole test: binding our engine per case would cost a service
    // start each time, and the mode is read per utterance, not per client.
    private fun client(): TextToSpeech {
        val ready = CountDownLatch(1)
        val tts = TextToSpeech(context, { status -> if (status == TextToSpeech.SUCCESS) ready.countDown() else ready.countDown() },
            "com.sachinbaria.easyvoice")
        assertTrue("our engine did not answer the client's init in 30 s", ready.await(30, TimeUnit.SECONDS))
        return tts
    }

    // Speaks one text and waits for the engine's own callback, or for the timeout. A
    // timeout is not a failure here: the detection this test measures has already run by
    // then, and a red on "no engine on the emulator" would hide the result it came for.
    // THE ID IS THE CALLBACK'S ONLY NAME FOR AN UTTERANCE (2026-12-25). Every speak used the same id,
    // "port-wiring", and this listener ignored the id it was handed - so a stop from an utterance the
    // emulator had already killed counted as this one finishing, the wait returned early, and the retry
    // that followed could QUEUE_FLUSH the utterance that was about to produce the line. That is the same
    // interruption this test was made to survive, reached from the test's side instead of the service's.
    // Each speak now has its own id and callbacks for any other id are ignored.
    private fun speak(tts: TextToSpeech, text: String, id: String = "port-wiring") {
        val done = CountDownLatch(1)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) { if (utteranceId == id) done.countDown() }
            override fun onStop(utteranceId: String?, interrupted: Boolean) { if (utteranceId == id) done.countDown() }
            @Deprecated("the platform's own signature") override fun onError(utteranceId: String?) { if (utteranceId == id) done.countDown() }
        })
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, id)
        done.await(20, TimeUnit.SECONDS)
    }

    private fun dumpLogForTheArtifact() {
        try {
            val src = EasyVoiceLogger.shareFileOrNull() ?: return
            val dir = context.getExternalFilesDir(null) ?: return
            java.io.File(dir, "port-wiring-log.txt").outputStream().use { out ->
                src.inputStream().use { it.copyTo(out) }
            }
        } catch (t: Throwable) {
            android.util.Log.e("PortWiringTest", "the log could not be copied for the artifact", t)
        }
    }

    // ONE UTTERANCE IS NOT A MEASUREMENT ON AN EMULATOR (2026-12-25, run 51792263643). With no engine
    // installed an utterance errors immediately, and the next speak's QUEUE_FLUSH can reach the service
    // before the previous stop has settled: the app's own log for that run says "Interrupted before it
    // began: not spoken" for the auto-mode read, so detectWindowOrSpans was never called and the gate
    // went red on a coin flip - the same four speaks that produced all three lines 40 minutes earlier.
    // A retry asks the same question again; it does not change what is asserted. Three attempts, and
    // the failure is still the failure.
    // The marker is what THIS read has to produce, not a line any read may have produced. It used to be
    // "PORT <what> answered", which the first read writes - so the dual read at the end, whose whole job is
    // to prove processDirect is reached in mode 1, found its marker already in the log, returned after one
    // speak and measured nothing. A check that can be satisfied by another read's line is not a check.
    private fun speakUntilLogged(tts: TextToSpeech, text: String, marker: String, what: String, attempts: Int = 3) {
        repeat(attempts) { attempt ->
            speak(tts, text, "port-wiring-$what-$attempt")
            val log = EasyVoiceLogger.shareFileOrNull()?.readText().orEmpty()
            if (Regex(marker).containsMatchIn(log)) return
            if (attempt < attempts - 1) {
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) {
                    "PortWiringTest: no \"$marker\" after attempt ${attempt + 1}, speaking it again"
                }
                Thread.sleep(500)
            }
        }
    }

    @Test
    fun theServiceReachesAllThreePortEntryPoints() {
        EasyVoiceLogger.init(context)
        LangStore.ensureLoaded(context)
        // AFTER ensureLoaded: it may set modeInt from the stored auto_mode.
        val tts = client()
        // AFTER THE SERVICE IS UP, not before (2026-12-25, from the first emulator run).
        // The service's onCreate sets logging from the app's own setting, so enabling it
        // before the client started was overwritten and the file stayed empty - the run
        // failed on "the service wrote no log at all" while logcat had the lines. The
        // file is the channel this test asserts on, so it is opened after the thing that
        // decides it, and cleared then so the assertion sees only this run.
        EasyVoiceLogger.setLoggingEnabled(true)
        EasyVoiceLogger.clear()
        try {
            EasyVoiceTtsService.modeInt = 4      // mixed
            speakUntilLogged(tts, "Hello 12345 world", "PORT processDirect call", "processDirect")
            EasyVoiceTtsService.modeInt = 2      // auto
            speakUntilLogged(tts, "The quick brown fox jumps over the lazy dog.", "PORT detectWindowOrSpans call", "detectWindowOrSpans")
            EasyVoiceTtsService.quickCharacterFlag = true
            speakUntilLogged(tts, "a", "PORT nativeFoldAndDetect call", "nativeFoldAndDetect")
            EasyVoiceTtsService.quickCharacterFlag = false
            // The dual read is the fourth shape and the only one whose line can be attributed to it by
            // mode: modeInt 1 is set here and nowhere else, so "in mode 1" is this read's own evidence.
            EasyVoiceTtsService.modeInt = 1      // dual
            speakUntilLogged(tts, "One sentence is enough here.", "PORT processDirect call \\d+ in mode 1\\b", "processDirectDual")
        } finally {
            tts.shutdown()
        }
        val log = EasyVoiceLogger.shareFileOrNull()?.readText().orEmpty()
        // THE LOG GOES WHERE THE ARTIFACT CAN REACH IT (2026-12-25). logcat carries INFO lines
        // only, so on its own it cannot say WHICH read produced a "PORT <what> answered" line -
        // the per-call lines that carry the mode are debug lines and reach this file alone, and
        // the file sits in the app's internal storage where adb cannot pull it. Copied to the
        // app's external files dir, port-wiring.sh pulls it into the artifact. Before the
        // assertions, so a red run still carries the evidence that says why it is red.
        dumpLogForTheArtifact()
        assertTrue("the service wrote no log at all, so nothing was measured", log.isNotEmpty())
        val wanted = listOf("processDirect", "detectWindowOrSpans", "nativeFoldAndDetect")
        for (what in wanted) {
            assertTrue(
                "the port's $what was never reached by the service; the log has no " +
                    "\"PORT $what answered\" line",
                log.contains("PORT $what answered"))
        }
        // THE "(fallbacks so far: N)" ASSERTION IS GONE WITH THE FALLBACK ITSELF (2026-12-25). The app
        // no longer declares the native entry points, so there is nothing for the port to fall back to
        // and nothing to count. What stays is the line that would notice a native path put back without
        // anyone saying so.
        assertTrue("a native call answered instead of the port: the log has a PORT FALLBACK line",
            !log.contains("PORT FALLBACK"))
    }

    // THE STOP THAT LANDS BETWEEN UTTERANCES (2026-12-25, run 51793930889). A client's shutdown() after a finished
    // utterance leaves a stop 0.5 ms after the previous utterance's bookkeeping line and 14 ms before the next speak,
    // and the next utterance used to be dropped with no onStart, no onDone, no onStop and no error - the whole
    // evening's bug. FORCED, not waited for: the ordering is the test's own, so a green run says that utterance was
    // spoken and a red one says it was swallowed. A test that re-runs until a race appears proves nothing.
    // How many times the port's records entry point has been called, from the app's own log. The per-call
    // line carries no "answered" suffix, so it counts reads rather than processes.
    private fun portCalls(): Int =
        Regex("PORT processDirect call ").findAll(EasyVoiceLogger.shareFileOrNull()?.readText().orEmpty()).count()

    private fun speakAndWait(tts: TextToSpeech, text: String, id: String): Boolean {
        val done = CountDownLatch(1)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) { if (utteranceId == id) done.countDown() }
            override fun onStop(utteranceId: String?, interrupted: Boolean) { if (utteranceId == id) done.countDown() }
            @Deprecated("the platform's own signature") override fun onError(utteranceId: String?) { if (utteranceId == id) done.countDown() }
        })
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, id)
        return done.await(20, TimeUnit.SECONDS)
    }

    // ASK THE DEVICE, AND GIVE IT A MOMENT (2026-12-25). A client for an engine that is NOT this app, asked
    // about English with a bounded wait: -2 is a cold engine's answer rather than a refusal, and reading it once
    // was the whole defect above. Returns the last answer it gave, so a skip can say what the device said.
    private fun engineCanSpeakEnglish(engine: String): Int {
        val ready = CountDownLatch(1)
        val probe = TextToSpeech(context, { status ->
            if (status == TextToSpeech.SUCCESS) ready.countDown() else ready.countDown()
        }, engine)
        try {
            ready.await(10, TimeUnit.SECONDS)
            val deadline = System.currentTimeMillis() + 20_000
            var answer = TextToSpeech.LANG_NOT_SUPPORTED
            while (true) {
                answer = try { probe.isLanguageAvailable(Locale.ENGLISH) } catch (t: Throwable) { TextToSpeech.ERROR }
                if (answer >= TextToSpeech.LANG_AVAILABLE) return answer
                if (System.currentTimeMillis() >= deadline) return answer
                Thread.sleep(250)
            }
        } finally {
            try { probe.shutdown() } catch (t: Throwable) { android.util.Log.e("PortWiringTest", "the probe client did not shut down", t) }
        }
    }

    @Test
    fun aStopBetweenUtterancesDoesNotSwallowTheNextOne() {
        EasyVoiceLogger.init(context)
        LangStore.ensureLoaded(context)
        EasyVoiceTtsService.modeInt = 4      // mixed, the shape the failing pass spoke
        val tts = client()
        // THE ENVIRONMENT'S OWN CONDITION, NOT THE APP'S (2026-12-25, run 51798754796). This test needs a
        // live utterance to interrupt, and an emulator with no engine has none: utterance 1 dies 26 ms in on
        // "Language is not supported", so by the time tts.stop() is called there is nothing to stop, the
        // service's onStop is never invoked, and the state the test builds cannot exist. The app's log says
        // so ("onStop calling" appears zero times) - but the skip must NOT key on that line's absence, because
        // that absence is one of the two outcomes this test exists to distinguish: if the stop path were ever
        // dropped, the test would skip instead of going red, and the gate would go green by skipping exactly
        // when the thing is broken. So it keys on the device: an engine that is not this app, and the
        // platform's own answer about English. Neither is anything the app decides.
        // ENUMERATED THROUGH THE PACKAGE MANAGER, NOT TextToSpeech.getEngines: that method does not resolve
        // against this app's compile SDK (app compiles, run 51799932914: "Unresolved reference 'getEngines'"),
        // and the intent query is the documented way to ask the same question on every API level.
        val realEngines = context.packageManager.queryIntentServices(
            android.content.Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE),
            android.content.pm.PackageManager.MATCH_ALL).orEmpty()
            .mapNotNull { it.serviceInfo?.packageName }
            .filter { it != context.packageName }
            .distinct()
        // THE PLATFORM'S ANSWER, NOT OURS (2026-12-25). This read tts.isLanguageAvailable(Locale.ENGLISH), and
        // tts is a client built for OUR package - so the answer was our own engine's opinion of itself at one
        // instant, not a statement about the device. On the emulator it came back -2 at adf113e7, which
        // SKIPPED, and >= 0 at 634d059, which RAN for 47.5 s and failed on the right assertion: same image,
        // opposite answers. -2 is the COLD answer - "an engine that is up but has not loaded its voices yet"
        // (EasyVoiceTtsService.kt:1400-1404), with the owner's own episode at :1333 nine of them in 22 seconds
        // - so the skip fired exactly when the engine was freshest, which is the worst direction a guard can
        // fail in, and it was the app grading its own exam.
        // Now the question goes to the OTHER engine, and that engine is given a bounded moment to load its
        // voices, because -2 before the voices arrive is documented here and is not a statement about the
        // device either. Still an assume: nothing in this test's assertions depends on it, so the wait cannot
        // hide an app defect. If that ever stops being true, the wait becomes a lie and has to go.
        val otherEngine = realEngines.firstOrNull()
        val englishAnswer: Int = otherEngine?.let { engineCanSpeakEnglish(it) } ?: TextToSpeech.LANG_NOT_SUPPORTED
        if (realEngines.isEmpty() || englishAnswer < TextToSpeech.LANG_AVAILABLE) {
            tts.shutdown()
            org.junit.Assume.assumeTrue(
                "THE STOP ORDERING WAS NOT EXERCISED ON THIS DEVICE: " + realEngines.size +
                    " engine(s) besides this app, asked " + otherEngine + " for English after waiting for it to " +
                    "load its voices, and it answered " + englishAnswer + ". An utterance dies at language availability " +
                    "before any stop can interrupt it, so the state this test builds cannot exist here. The " +
                    "drop fix is proven by speakpipe's differential numbers (88372 -> 88996, probeStarts 0 -> " +
                    "8337, counterdecides restoring the drop) and by the owner's phone, not by this run.",
                false)
        }
        EasyVoiceLogger.setLoggingEnabled(true)
        EasyVoiceLogger.clear()
        speakAndWait(tts, "Hello 12345 world", "port-wiring-gap-1")
        val callsBefore = portCalls()
        // THE STOP AND THE NEXT SPEAK ARE ONE CLIENT, ONE AFTER THE OTHER (2026-12-25, run 51797512512). This
        // used to shut the client down, sleep 14 ms and bind a NEW client - and binding is a service
        // connection, tens to hundreds of milliseconds, so the stop was delivered and cleared long before the
        // next utterance existed. stoppedBeforeStart was therefore false for it, the guard's branch was never
        // entered, and the assertion demanded a line that the interleaving had already ruled out. On one
        // client the stop reaches the service and the next speak follows it on the same binder, which is the
        // shape the line's own words describe: a late stop of the utterance before, arriving while this one
        // is being set up. No sleep, and nothing to race against.
        tts.stop()
        val spokenAfter = speakAndWait(tts, "Hello 12345 world", "port-wiring-gap-2")
        tts.shutdown()
        // Before the assertions, so a red run still carries the evidence that says why it is red.
        dumpLogForTheArtifact()
        val log = EasyVoiceLogger.shareFileOrNull()?.readText().orEmpty()
        assertTrue("the utterance after a client's shutdown reached no end at all: no onStart, no onDone, no onStop " +
            "and no onError for port-wiring-gap-2, so the stop that landed between utterances swallowed it",
            spokenAfter)
        assertTrue("the stop between utterances was not answered by the callback: the log has no " +
            "\"a late stop of the utterance before: this one is spoken\" line",
            log.contains("a late stop of the utterance before: this one is spoken"))
        assertTrue("the utterance after the stop was dropped, not spoken: the log says \"stopped before it began\"",
            !log.contains("stopped before it began"))
        // THE READ AFTER THE STOP, NOT THE READ BEFORE IT (2026-12-25). This asserted "PORT processDirect
        // answered", which the FIRST utterance writes - it is once per process - so it passed whether or not
        // the second read ever reached the port. The per-call line is written on every call, so the count has
        // to grow across the stop; that is the only version of this assertion the first read cannot satisfy.
        val callsAfter = Regex("PORT processDirect call ").findAll(log).count()
        assertTrue("the read after the stop never reached the port: " + callsAfter +
            " \"PORT processDirect call\" line(s) after it and " + callsBefore + " before",
            callsAfter > callsBefore)
    }
}
