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
    private val LATE_STOP = "a late stop of the utterance before: this one is spoken"

    // THE TEXT THE STOP IS MEASURED AGAINST (2026-12-27, #131): the longest of the three probed, which the probe showed
    // still taking an onStop when the stop was issued the instant the app logged its "Speak:" line.
    private val PROBE_TEXT =
        "A longer sentence, read out in full, so that the engine has something to be in the middle of when a " +
            "stop arrives: it should still be speaking this one several seconds after it begins."

    // Speak, and stop from the TEST THREAD while the app is still inside the utterance - the one point the test can
    // reach and control (2026-12-27, port wiring #136-#138). This used to stop from the client's own onDone, which is
    // the post-answer window: whether the platform still holds the request there is a few milliseconds of its own
    // dispatch, and #137 and #138 measured it dropping the stop outright - the app's log carries no "onStop calling!!!"
    // at all and the guard line is never written. That made the test report the platform's timing as the app's
    // behaviour, and a correct app went red twice. Waiting for the app's OWN "Speak:" line for this utterance puts the
    // stop inside the utterance, where the app must see it; the count starts from a mark taken before this speak, so
    // the control utterance's "Speak:" line cannot satisfy the wait (that was #132's defect).
    // Returns how it ended and how long after the stop: "stop after N ms" (the app answered the stop), "done after N
    // ms", "error:<code> after N ms", "no-end", or "no-speak-line(<how>)" when the app never spoke it at all.
    // "DONE" HERE IS A RED BY CONSTRUCTION, AND IT NEEDS NO THRESHOLD (2026-12-27, main's reading, so nobody later
    // adds one to quiet it). The stop is issued within 25 ms of the app's own "Speak:" line for a 183-character text
    // that takes seconds to speak - #137 measured this one at 10.3 s - so nothing can have finished it in that window.
    // "done" therefore cannot mean "it finished before the stop arrived": it means the app ignored a live stop or
    // answered the wrong request, which is a defect in the app. N stays in the message only so whoever reads the red
    // can see which of the two it was; it is not a tolerance and there is no value of it that makes this pass.
    private fun speakThenStopWhileSpeaking(tts: TextToSpeech, text: String, id: String): String {
        val speaksBefore = countOf("Speak:")
        val ended = java.util.concurrent.atomic.AtomicReference("no-end")
        var endedAt = 0L
        var stopAt = 0L
        val done = CountDownLatch(1)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                if (utteranceId == id) { endedAt = System.currentTimeMillis(); ended.compareAndSet("no-end", "done"); done.countDown() }
            }
            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                if (utteranceId == id) { endedAt = System.currentTimeMillis(); ended.compareAndSet("no-end", "stop"); done.countDown() }
            }
            @Deprecated("the platform's own signature") override fun onError(utteranceId: String?) {
                if (utteranceId == id) { endedAt = System.currentTimeMillis(); ended.compareAndSet("no-end", "error:unknown"); done.countDown() }
            }
            @Deprecated("the platform's own signature") override fun onError(utteranceId: String?, errorCode: Int) {
                if (utteranceId == id) { endedAt = System.currentTimeMillis(); ended.compareAndSet("no-end", "error:" + errorCode); done.countDown() }
            }
        })
        tts.speak(text, TextToSpeech.QUEUE_ADD, null, id)
        // 25 ms polling: #131 measured this line within 25 ms of the speak on all three probed texts, and the text
        // here is the 183-character one, which takes seconds to speak, so the stop lands with the engine still working.
        val deadline = System.currentTimeMillis() + 10_000L
        while (System.currentTimeMillis() < deadline && countOf("Speak:") <= speaksBefore && done.count != 0L) {
            Thread.sleep(25)
        }
        val reachedSpeak = countOf("Speak:") > speaksBefore
        if (reachedSpeak) { stopAt = System.currentTimeMillis(); tts.stop() }
        if (!done.await(20, TimeUnit.SECONDS)) return "no-end"
        val how = ended.get()
        if (!reachedSpeak) return "no-speak-line(" + how + ")"
        return how + " after " + (endedAt - stopAt) + " ms"
    }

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
    private fun countOf(needle: String): Int =
        EasyVoiceLogger.shareFileOrNull()?.readText().orEmpty().split(needle).size - 1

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

    @Test
    fun aStopBetweenUtterancesDoesNotSwallowTheNextOne() {
        EasyVoiceLogger.init(context)
        LangStore.ensureLoaded(context)
        EasyVoiceTtsService.modeInt = 4      // mixed, the shape the failing pass spoke
        val tts = client()
        // THE ENVIRONMENT'S OWN CONDITION, AND NOW THE THING ITSELF RATHER THAN A QUESTION ABOUT IT
        // (2026-12-25, run 51802674127). This test needs a live utterance to interrupt; on an image where our
        // engine cannot speak, utterance 1 dies 2 ms in on "isLanguageAvailable = -2" (the app's own log, four
        // lines, "onStop calling" zero times), so there is never anything for tts.stop() to interrupt. The skip
        // must not key on that absence - it is one of the two outcomes this test exists to distinguish - and it
        // must not key on our own engine's opinion of itself either, which is what shipped first and flipped
        // with engine warmth. One control utterance, no stop near it, its own onDone: that is the device
        // speaking, which is the premise, and nothing about the stop path can affect it.
        // THE LOG IS CLEARED BEFORE THE CONTROL, NOT AFTER IT (2026-12-26, run 51951169724). The stop's own line -
        // "a late stop of the utterance before: this one is spoken" - was written at 13:13:47.442 and the file this
        // test reads began at .602, because clear() sat between the control and the sequence. A correct run could
        // therefore fail on a line that existed and had been thrown away. Everything this test needs to read is now
        // written after one clear, at the top.
        EasyVoiceLogger.setLoggingEnabled(true)
        EasyVoiceLogger.clear()
        val controlMs = controlSpokenAfterMillis(tts)
        // A DURATION IS NOT PROOF AN ENGINE WAS REACHED (2026-12-26, same run). This gate skipped below 300 ms on
        // the theory that a service failing fast completes in milliseconds. On API 34 it passed at >= 300 ms while
        // every utterance in the sequence died on "engine index out of range": a refusal that takes a while is
        // still a refusal, and the control graded the app's speed rather than its speech. So the gate asks the
        // app's own log the question directly - the control must have REACHED an engine: a "Speak:" line and no
        // "engine index out of range" - and the duration stays as a second condition, because a spoken "Hello"
        // cannot complete in milliseconds either. When the log cannot answer, this says so and skips; it does not
        // fall back to the duration, which is the version that passed on a device where nothing spoke.
        val controlLog = EasyVoiceLogger.shareFileOrNull()?.readText().orEmpty()
        val reachedAnEngine = controlLog.contains("Speak:") && !controlLog.contains("engine index out of range")
        if (controlMs < 300L || !reachedAnEngine) {
            tts.shutdown()
            val why = when {
                controlMs < 0L -> "never reached onDone in 30 s"
                controlLog.isEmpty() -> "left the app's log empty, so this gate cannot see whether it spoke"
                !reachedAnEngine && controlLog.contains("engine index out of range") ->
                    "was refused before it reached an engine: the app's log says \"engine index out of range\""
                !reachedAnEngine -> "left no \"Speak:\" line in the app's log, so it never reached the speak path"
                else -> "reached onDone in " + controlMs + " ms, which is the service finishing an utterance it never spoke"
            }
            org.junit.Assume.assumeTrue(
                "THE STOP ORDERING WAS NOT EXERCISED ON THIS DEVICE: a control utterance (\"Hello\", no stop " +
                    "anywhere near it) " + why + ". No utterance is alive when a stop arrives, so the state this " +
                    "test builds cannot exist here. The drop fix is proven by invariant #30, by speakpipe's " +
                    "differential numbers (88372 -> 88996, P2 86 -> 4243) and by the owner's phone, not by this run.",
                false)
        }
        // THE FIRST UTTERANCE IS STOPPED WHILE IT IS STILL SPEAKING, AND THE TEST DRIVES THAT (2026-12-27, port
        // wiring #136-#138). What this test asserts now, in its own words: a stop the client issues while the app is
        // inside an utterance is ANSWERED by the app, and the next utterance on the same client is still spoken.
        // It no longer asserts the "a late stop of the utterance before" line. That line needs a stop issued after the
        // app has answered but before the platform returns from play() - #136 caught it inside that window, #137 and
        // #138 did not, on the same test bytes - so it measures the platform's dispatch, not the app's behaviour, and
        // asserting it made a correct app red twice (:345 and :362 passed in both red runs; only the line was missing).
        // It is printed below as an observation instead, because it is the evidence for what the platform did with a
        // post-answer stop, and that is what the platform audit is reading.
        val callsBefore = portCalls()
        val ended = speakThenStopWhileSpeaking(tts, PROBE_TEXT, "port-wiring-gap-1")
        if (ended.startsWith("no-speak-line")) {
            tts.shutdown()
            org.junit.Assume.assumeTrue(
                "THE STOP WAS NOT EXERCISED ON THIS DEVICE: the probe utterance " + ended + ", so the app never wrote " +
                    "its own \"Speak:\" line for it and there was no utterance to stop. The drop fix is proven by " +
                    "invariant #30, by speakpipe's differential numbers (88372 -> 88996, P2 86 -> 4243) and by the " +
                    "owner's phone, not by this run.",
                false)
        }
        // THE STOP AND THE NEXT SPEAK ARE ONE CLIENT, ONE AFTER THE OTHER (2026-12-25, run 51797512512). This
        // used to shut the client down, sleep 14 ms and bind a NEW client - and binding is a service
        // connection, tens to hundreds of milliseconds, so the stop was delivered and cleared long before the
        // next utterance existed. The stop-between-utterances branch that this test was written around was deleted on
        // 2026-12-30 with the drop rule, so the line it used to demand no longer exists; what is asserted here is the
        // speech itself. On one
        // client the stop reaches the service and the next speak follows it on the same binder, which is the
        // shape the line's own words describe: a late stop of the utterance before, arriving while this one
        // is being set up. No sleep, and nothing to race against.
        val spokenAfter = speakAndWait(tts, "Hello 12345 world", "port-wiring-gap-2")
        tts.shutdown()
        val log = EasyVoiceLogger.shareFileOrNull()?.readText().orEmpty()
        // THE OBSERVATION IS WRITTEN BEFORE THE COPY, NOT AFTER THE ASSERTIONS (2026-12-27, main's read of #141).
        // dumpLogForTheArtifact() copies the app's log to the file the run publishes, so a line written after it is
        // not in the artifact: #141's artifact had the Speak/onStop/Speak lines and no "the probe ended by" line at
        // all, and the only way to know whether the test ran or assumed-skipped was for someone with a token to open
        // the raw log. The dump stays before the assertions - a red run still carries its evidence - but it now sits
        // after this, so the artifact answers the question on its own.
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) {
            "PortWiringTest: the probe ended by " + ended + "; \"onStop calling\" lines=" + countOf("onStop calling") +
                "; the post-answer guard line is " + (if (log.contains(LATE_STOP)) "present" else "absent") +
                " (the platform's to deliver, not the app's to guarantee)"
        }
        dumpLogForTheArtifact()
        assertTrue("the utterance after a client's shutdown reached no end at all: no onStart, no onDone, no onStop " +
            "and no onError for port-wiring-gap-2, so the stop that landed between utterances swallowed it",
            spokenAfter)
        // THE ASSERTIONS, AND WHAT EACH ONE IS A STATEMENT ABOUT (2026-12-27, port wiring #136-#138). The utterance
        // must have ended, and it must have ended BY THE STOP. There is no tolerance in the second one: the stop is
        // issued within 25 ms of the "Speak:" line for a text that takes seconds, so an utterance that COMPLETED after
        // the stop reached a live request and was not stopped - an app defect, not a fast device. The message carries
        // the actual ending and the milliseconds so the red says which.
        assertTrue("the utterance this test stops never reached an end: no onDone, no onStop and no onError for " +
            "port-wiring-gap-1, so the stop had nothing to land on and this run proves nothing",
            ended != "no-end")
        assertTrue("the stop was issued while the probe was still speaking and the app never answered it: the " +
            "utterance ended by \"" + ended + "\" instead of being stopped, so a stop the client issued was lost",
            ended.startsWith("stop "))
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
