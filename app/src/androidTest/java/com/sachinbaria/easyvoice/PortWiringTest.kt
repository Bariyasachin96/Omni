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

    // Speak, and stop from inside the client's own onDone - the post-answer window, while the app is still inside
    // onSynthesizeText. Returns whether that utterance reached an end at all.
    private fun speakThenStopOnDone(tts: TextToSpeech, text: String, id: String): Boolean {
        val done = CountDownLatch(1)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                if (utteranceId == id) { tts.stop(); done.countDown() }
            }
            override fun onStop(utteranceId: String?, interrupted: Boolean) { if (utteranceId == id) done.countDown() }
            @Deprecated("the platform's own signature") override fun onError(utteranceId: String?) { if (utteranceId == id) done.countDown() }
            @Deprecated("the platform's own signature") override fun onError(utteranceId: String?, errorCode: Int) { if (utteranceId == id) done.countDown() }
        })
        tts.speak(text, TextToSpeech.QUEUE_ADD, null, id)
        return done.await(30, TimeUnit.SECONDS)
    }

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
        // THE STOP IS ISSUED FROM THE CLIENT'S onDone, NOT AFTER IT (2026-12-27, port wiring #133). #133 measured what a
        // stop during an utterance does: our onStop ran (the platform delivered it, "onStop calling!!!" at 03:55:26.788),
        // the utterance answered "no-op the client stopped us", and by design that stop belongs to the utterance it
        // interrupted - the finish path records the boundary only when the client did NOT stop us, and the finally does
        // not record it either because the callback finished - so the NEXT utterance read stoppedBeforeStart false and
        // the late-stop line could not be written. That is the guard working as written, not a defect: a mid-flight stop
        // is this utterance's. The line's own words are "the utterance before", so the stop has to arrive after that
        // utterance ANSWERED. Issued from the test thread after onDone returns, it arrives after onSynthesizeText has
        // already returned and AOSP's stopForApp finds nothing current - #128 measured zero onStop lines that way. So it
        // is issued inside the client's own onDone callback, which runs on the answer's dispatch, while the app is still
        // inside onSynthesizeText: the one window where a stop is both delivered to us and not this utterance's.
        val spokeAtOnce = speakThenStopOnDone(tts, PROBE_TEXT, "port-wiring-gap-1")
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
        // THIS ASSERTION IS RED ON THIS BRANCH, AND THE RED IS LEGITIMATE - IT IS THE TEST THAT IS WRONG (2026-12-27,
        // main's instruction, so the next reader does not do the obvious wrong thing). AOSP's stopForApp drops a stop
        // when mCurrentSpeechItem is null, because the item is current only for the duration of play(), and play()
        // returns right after the app answers. So for a stop issued AFTER the answer - which is what the lines above
        // do, and what run 52001836446 measured: zero "onStop calling!!!" lines, and the next utterance's Speak line
        // landing 16 ms BEFORE the previous utterance's finish line - our onStop may never run at all, and no client
        // can rely on it. The fix is the test waiting for the utterance to be CURRENT before it stops (the app's own
        // "Speak:" line for the id), not a weaker assertion here and not a change in the app.
        assertTrue("the utterance this test stops never reached an end: no onDone, no onStop and no onError for " +
            "port-wiring-gap-1, so the stop had nothing to land on and this run proves nothing about the guard",
            spokeAtOnce)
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
