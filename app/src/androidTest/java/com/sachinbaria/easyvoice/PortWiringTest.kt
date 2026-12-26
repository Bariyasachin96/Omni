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

    // THE PREMISE, ESTABLISHED BY TRYING RATHER THAN BY ASKING (2026-12-25). This test needs an utterance that
    // is ALIVE when a stop arrives. Every way of ASKING the device whether it can speak has now failed us:
    // our own engine's isLanguageAvailable is the app grading its own exam and answers -2 both for a dead
    // client and for one whose voices have not loaded (EasyVoiceTtsService.kt:1400-1404); asking ANOTHER
    // engine flips with that engine's warmth, which is why 239's version skipped at one sha and ran at the
    // next on the same image. So this speaks one short control utterance with NO STOP ANYWHERE NEAR IT and
    // waits for its own onDone. That is not a question, it is the thing itself: if the control completes, the
    // device can speak and the engine is warm by definition.
    // AND IT CANNOT BE TURNED GREEN BY THE DEFECT THIS TEST GUARDS: the drop fix's bug swallows an utterance
    // that follows a stop, and the control utterance follows nothing, so a broken stop path still completes
    // it. "No onDone for the control" is therefore a statement about the device and about nothing else.
    // AND IT HAS TO HAVE TAKEN TIME (2026-12-25, run 51803567996). The first version waited for the control's
    // own onDone and nothing else - and on this emulator that came back in milliseconds, because OUR SERVICE
    // completes the callback on its own failure path: "isLanguageAvailable = -2", "Languge is not supported:
    // eng", and the service finishes the utterance it never spoke. So onDone is evidence that the service
    // finished, not that audio played, and the control was graded by the app just as surely as the language
    // probe was before it.
    // A spoken "Hello" cannot complete in 5 ms; a service failing fast always will. So the control's onDone
    // must arrive at least 300 ms after the speak. Duration is a statement about audio, and the app cannot
    // fake it by being broken - which is the one test the first three versions of this control failed.
    private fun controlSpokenAfterMillis(tts: TextToSpeech): Long {
        val done = CountDownLatch(1)
        var doneAt = 0L
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                if (utteranceId == "port-wiring-control") {
                    doneAt = System.currentTimeMillis()
                    done.countDown()
                }
            }
            override fun onStop(utteranceId: String?, interrupted: Boolean) {}
            @Deprecated("the platform's own signature") override fun onError(utteranceId: String?) {}
        })
        val spokenAt = System.currentTimeMillis()
        tts.speak("Hello", TextToSpeech.QUEUE_FLUSH, null, "port-wiring-control")
        if (!done.await(30, TimeUnit.SECONDS)) return -1L
        return doneAt - spokenAt
    }

    // WAIT FOR THE APP'S OWN LOG TO SAY SOMETHING, BOUNDED (2026-12-27). The file is the channel this test
    // asserts on, so the wait is on the file rather than on a clock: no sleep decides anything, and a marker
    // that never arrives fails with the wait named, not with a timeout the reader has to interpret.
    private fun awaitLog(marker: String, timeoutMs: Long = 15_000L): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (EasyVoiceLogger.shareFileOrNull()?.readText().orEmpty().contains(marker)) return true
            Thread.sleep(20)
        }
        return false
    }

    // THE PREMISE, ESTABLISHED BY TRYING RATHER THAN BY ASKING (2026-12-25). Both cases below need an utterance
    // that is ALIVE when a stop arrives, and every way of ASKING the device whether it can speak has failed us:
    // our own engine's isLanguageAvailable is the app grading its own exam (EasyVoiceTtsService.kt:1400-1404),
    // and asking ANOTHER engine flips with that engine's warmth. So one short control utterance with NO STOP
    // ANYWHERE NEAR IT, waited for by its own onDone, is the thing itself rather than a question about it.
    // AND IT HAS TO HAVE TAKEN TIME (2026-12-25, run 51803567996): this emulator's service finishes an utterance
    // it never spoke in milliseconds, so onDone alone is evidence the service finished, not that audio played.
    // A spoken "Hello" cannot complete in 5 ms; a service failing fast always will. The duration is a statement
    // about audio, and the app cannot fake it by being broken.
    // A DURATION IS NOT PROOF AN ENGINE WAS REACHED (2026-12-26, run 51951169724): on API 34 the duration passed
    // at >= 300 ms while every utterance died on "engine index out of range". So the gate also asks the app's
    // own log - a "Speak:" line and no "engine index out of range" - and when the log cannot answer it says so
    // and skips rather than falling back to the duration. Returns the reason it cannot proceed, or null.
    private fun whyTheDeviceCannotSpeak(tts: TextToSpeech): String? {
        EasyVoiceLogger.setLoggingEnabled(true)
        EasyVoiceLogger.clear()
        val controlMs = controlSpokenAfterMillis(tts)
        val controlLog = EasyVoiceLogger.shareFileOrNull()?.readText().orEmpty()
        val reachedAnEngine = controlLog.contains("Speak:") && !controlLog.contains("engine index out of range")
        if (controlMs >= 300L && reachedAnEngine) return null
        return when {
            controlMs < 0L -> "never reached onDone in 30 s"
            controlLog.isEmpty() -> "left the app's log empty, so this gate cannot see whether it spoke"
            !reachedAnEngine && controlLog.contains("engine index out of range") ->
                "was refused before it reached an engine: the app's log says \"engine index out of range\""
            !reachedAnEngine -> "left no \"Speak:\" line in the app's log, so it never reached the speak path"
            else -> "reached onDone in " + controlMs + " ms, which is the service finishing an utterance it never spoke"
        }
    }

    // CASE 1, THE SHAPE THE OWNER REPORTED: A STOP THAT ARRIVES WHILE THE UTTERANCE IS STILL SPEAKING.
    // WHY THIS REPLACES THE OLD TRIGGER (2026-12-27, port wiring #117, #118, #119). The old case waited for
    // utterance 1's onDone and only then called stop(). AOSP delivers a client's stop only while it still holds
    // the utterance as current: TextToSpeechService.SynthHandler.enqueueSpeechItem runs
    // `setCurrentSpeechItem(item); item.play(); removeCurrentSpeechItem();` (android-14.0.0_r1, :576-586), and
    // stopForApp runs `SpeechItem current = maybeRemoveCurrentSpeechItem(callerIdentity); if (current != null)
    // current.stop();` (:616-636) with maybeRemoveCurrentSpeechItem returning null when nothing is current.
    // play() returns immediately after the app has answered the client, so a stop issued after onDone is one
    // THE PLATFORM MAY NEVER DELIVER - and when it is dropped the service's onStop() is never called, the stop
    // is never counted, and the guard this test asserts on cannot fire. No app change can fix that: #116 was
    // green because the platform delivered a stop it was never obliged to deliver, and #117 and #119 were red on
    // trees whose guard path was byte-identical to #116's.
    // SO THE STOP IS ISSUED WHILE THE UTTERANCE IS CURRENT, which is also what a person does ("jaldi-jaldi
    // swipe"): the item is playing, the stop is delivered, stopsSeen increments, and the next utterance on the
    // same client sees stoppedBeforeStart true by construction. The wait is on the app's own "Speak:" line for
    // this utterance's id - the app saying it reached the speak path - so nothing here is timed by a sleep.
    @Test
    fun aStopWhileSpeakingDoesNotSwallowTheNextOne() {
        EasyVoiceLogger.init(context)
        LangStore.ensureLoaded(context)
        EasyVoiceTtsService.modeInt = 4      // mixed, the shape the failing pass spoke
        val tts = client()
        val why = whyTheDeviceCannotSpeak(tts)
        if (why != null) {
            tts.shutdown()
            org.junit.Assume.assumeTrue(
                "THE STOP ORDERING WAS NOT EXERCISED ON THIS DEVICE: a control utterance (\"Hello\", no stop " +
                    "anywhere near it) " + why + ". The drop fix is proven by invariant #30, by speakpipe's " +
                    "differential numbers (88372 -> 88996, P2 86 -> 4243) and by the owner's phone, not by this run.",
                false)
        }
        val first = "port-wiring-speaking-1"
        val second = "port-wiring-speaking-2"
        // LONG ENOUGH THAT THE UTTERANCE IS STILL PLAYING WHEN THE STOP ARRIVES. Four sentences, not one word:
        // the stop has to land inside play(), and the app has to have reached the speak path first.
        tts.speak("The quick brown fox jumps over the lazy dog. Pack my box with five dozen liquor jugs. " +
            "How vexingly quick daft zebras jump. Sphinx of black quartz, judge my vow.",
            TextToSpeech.QUEUE_FLUSH, null, first)
        assertTrue("the app never reached the speak path for the utterance the stop was aimed at: no \"Speak:\" " +
            "line carrying id: $first, so there was nothing for a stop to interrupt and this run measured nothing",
            awaitLog("id: $first"))
        val callsBefore = portCalls()
        tts.stop()
        val spokenAfter = speakAndWait(tts, "Hello 12345 world", second)
        tts.shutdown()
        // Before the assertions, so a red run still carries the evidence that says why it is red.
        dumpLogForTheArtifact()
        val log = EasyVoiceLogger.shareFileOrNull()?.readText().orEmpty()
        assertTrue("the utterance after the stop reached no end at all: no onStart, no onDone, no onStop and no " +
            "onError for $second, so the stop swallowed it", spokenAfter)
        // A BARE done() IS AN END (2026-12-27). The old first assertion passed on exactly that, so it proved
        // nothing about speech: the app answers a client it will not speak for with done() alone. This asks the
        // app's own log for the utterance's speak path instead, which is the strongest thing the log can say.
        assertTrue("the utterance after the stop never reached the speak path: no \"Speak:\" line carrying id: " +
            "$second, so it was answered with a done() and never spoken, and this run says nothing about speech",
            log.contains("id: $second"))
        assertTrue("the stop was not answered by the callback: the log has no " +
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

    // CASE 2, THE DROPPED STOP, KEPT ON PURPOSE (2026-12-27). A stop issued after the app has answered is one
    // the platform may drop - see case 1 for the AOSP lines - and this is the behaviour port wiring #118 and
    // #119 actually demonstrated: the stop vanished and the next utterance was spoken normally. That is worth
    // asserting because it is what a client can rely on, and it is deterministic in the direction that matters:
    // it does not need the stop to be delivered at all. It deliberately does NOT assert the late-stop line,
    // because whether a dropped stop reaches the service is the platform's decision, not the app's.
    @Test
    fun aStopAfterTheAnswerDoesNotSwallowTheNextOne() {
        EasyVoiceLogger.init(context)
        LangStore.ensureLoaded(context)
        EasyVoiceTtsService.modeInt = 4
        val tts = client()
        val why = whyTheDeviceCannotSpeak(tts)
        if (why != null) {
            tts.shutdown()
            org.junit.Assume.assumeTrue(
                "THE DROPPED STOP WAS NOT EXERCISED ON THIS DEVICE: a control utterance (\"Hello\", no stop " +
                    "anywhere near it) " + why + ".",
                false)
        }
        val first = "port-wiring-dropped-1"
        val second = "port-wiring-dropped-2"
        speakAndWait(tts, "Hello 12345 world", first)
        val callsBefore = portCalls()
        // THE STOP AFTER THE ANSWER: the app has already told AOSP this utterance is over, so the platform is
        // entitled to drop the stop entirely. Whether it does is not this test's business; what it asserts is
        // that the next utterance is not lost either way.
        tts.stop()
        val spokenAfter = speakAndWait(tts, "Hello 12345 world", second)
        tts.shutdown()
        dumpLogForTheArtifact()
        val log = EasyVoiceLogger.shareFileOrNull()?.readText().orEmpty()
        assertTrue("the utterance after a dropped stop reached no end at all: no onStart, no onDone, no onStop " +
            "and no onError for $second", spokenAfter)
        assertTrue("the utterance after a dropped stop never reached the speak path: no \"Speak:\" line " +
            "carrying id: $second, so it was answered with a done() and never spoken", log.contains("id: $second"))
        assertTrue("the utterance after a dropped stop was dropped, not spoken: the log says " +
            "\"stopped before it began\"", !log.contains("stopped before it began"))
        val callsAfter = Regex("PORT processDirect call ").findAll(log).count()
        assertTrue("the read after the dropped stop never reached the port: " + callsAfter +
            " \"PORT processDirect call\" line(s) after it and " + callsBefore + " before",
            callsAfter > callsBefore)
    }
}
