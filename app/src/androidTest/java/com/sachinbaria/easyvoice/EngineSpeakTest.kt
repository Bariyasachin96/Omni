package com.sachinbaria.easyvoice

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

// ==========================================================================
//  CAN THE APP ACTUALLY SPEAK, ENGINE BY ENGINE (owner via main, 2026-12-23).
//
//  Every verdict this rig has produced so far came from a voice LIST: an engine
//  answered a query, so the app was called able to speak with it. That is not the
//  same claim. An engine can list a hundred voices and produce no sound, and this
//  app's owner is complaining about silence, so "it lists voices" has been grading
//  the easy half all day.
//
//  This speaks. For every engine the app itself lists, it builds a client ON that
//  engine with the same 3-arg constructor the scan uses, waits for init, speaks one
//  short phrase, and waits for the engine's own onDone or onError. One line per
//  engine, written to logcat under EVSPEAK so the rig can read it off the device
//  without the instrumentation stream:
//
//    SPEAK pkg=<pkg> init=ok|error:<code> spoke=ok|error:<code>|timeout bound=<pkg> ms=<n> timeout_ms=<n>
//
//  THREE THINGS IT REPORTS THAT A LIST CANNOT:
//   * spoke=error:<code>, the engine's own error, because "no sound" and "refused"
//     are different findings and the code is the difference.
//   * bound=<pkg>, read with EngineFinder.boundEngineOrNull: when the platform
//     silently hands back another engine, this says which one, at the moment of
//     speaking rather than at the moment of scanning.
//   * ms, the time from speak() to the callback, so a slow engine and a silent one
//     are not the same number;
//   * ttfa_ms and audio_ms, from the engine's own onStart: time to the first sound and
//     the utterance's own length. THESE ARE THE CLOSEST THIS RIG GETS TO PROVING SOUND.
//     onDone says a client finished, not that anything was audible - an engine that
//     returns silence still fires it. A phrase of nineteen characters that reports
//     audio_ms in single digits played nothing, and that is the difference the number
//     is here to show. What it cannot do is record the speaker: there is no audio
//     capture on this image, so "audible" is the engine's own timing, said as such.
//
//  IT ASSERTS ALMOST NOTHING ON PURPOSE. The rig owns the verdict; this writes the
//  numbers. Its one assertion is that at least one engine was found, because a test
//  that tested nothing and passed is the failure this file exists to stop.
//
//  THE TIMEOUTS ARE GENEROUS AND THEY ARE IN THE OUTPUT. A cold engine on a slow
//  emulator can take seconds to answer, and reading that as silence would be the
//  same mistake in the other direction: init 15 s, speak 20 s, both printed on every
//  line. A test that has to be re-run because its own timeout was tight teaches
//  nothing.
// ==========================================================================
@RunWith(AndroidJUnit4::class)
class EngineSpeakTest {

    private val initTimeoutMs = 15_000L
    private val speakTimeoutMs = 20_000L
    private val phrase = "Easy Voice speaks."

    @Test
    fun everyListedEngineSpeaks() {
        val args = InstrumentationRegistry.getArguments()
        // THE GATE: it runs only when the rig asks for it, so it costs nothing in a
        // build's own emulator job (the same gate TtsLatencyTest uses).
        assumeTrue("this test runs only when the rig asks for it", args.getString("evSpeak") == "1")

        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        // THE APP'S OWN LIST, from the same query the scan uses, minus ourselves: an
        // engine the app does not list is not one a user can choose.
        // THE TWO QUERIES, SIDE BY SIDE (2026-12-23). The framework finds engines with MATCH_DEFAULT_ONLY and
        // this app finds them with MATCH_ALL, and the difference is not academic: an engine whose intent
        // filter has no DEFAULT category is listed by the app and invisible to TextToSpeech, which then falls
        // back to the default engine with no error. That is how every stub window came out bound[google]
        // while the app listed the stub. Printed once per window so the rig sees it rather than reasoning
        // about it.
        val ttsIntent = android.content.Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE)
        val defaultOnly = ctx.packageManager
            .queryIntentServices(ttsIntent, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
            .mapNotNull { it.serviceInfo?.packageName }.distinct().sorted()
        val matchAll = ctx.packageManager
            .queryIntentServices(ttsIntent, android.content.pm.PackageManager.MATCH_ALL)
            .mapNotNull { it.serviceInfo?.packageName }.distinct().sorted()
        line("SPEAK queries framework_default_only=[" + defaultOnly.joinToString(",") +
            "] app_match_all=[" + matchAll.joinToString(",") + "]")
        val engines = EngineFinder.installedEngines(ctx).filter { it.pkg != ctx.packageName }
        line("SPEAK begin engines=" + engines.size + " init_timeout_ms=" + initTimeoutMs +
            " speak_timeout_ms=" + speakTimeoutMs)
        var spoke = 0
        for (engine in engines) {
            val r = speakThrough(ctx, engine.pkg)
            if (r.spokeOk) spoke++
            // THE VERDICT, IN WORDS THE RIG CAN PRINT PER ENGINE (owner via main, 2026-12-23): "1/2" says
            // nothing about where to look, "stub=not-bindable-by-system" does. The first question is the one
            // AOSP asks - can the framework see this engine at all - because an engine it cannot see is never
            // asked to speak, and calling that "silent" would merge two different faults.
            val systemSees = engine.pkg in defaultOnly
            val verdict = when {
                !systemSees -> "not-bindable-by-system"
                r.bound != null && r.bound != engine.pkg -> "bound-to-" + shortPkg(r.bound)
                !r.spokeOk -> "no-sound"
                r.audio < 100L -> "reported-done-but-not-audible"
                else -> "spoke"
            }
            line("SPEAK pkg=" + engine.pkg +
                " name=\"" + engine.label.replace('"', ' ') + "\"" +
                " init=" + r.init +
                " spoke=" + r.spoke +
                " bound=" + (r.bound ?: "unknown") +
                " system=" + (if (systemSees) "yes" else "no") +
                " verdict=" + verdict +
                " ms=" + r.ms +
                " ttfa_ms=" + r.ttfa +
                " audio_ms=" + r.audio +
                " timeout_ms=" + speakTimeoutMs +
                (r.detail?.let { " detail=\"" + it.replace('"', ' ') + "\"" } ?: ""))
        }
        line("SPEAK end spoke=" + spoke + "/" + engines.size)
        assertTrue("no engine was found, so this test proved nothing", engines.isNotEmpty())
    }

    // ======================================================================
    //  THE BURST: WHAT AN ENGINE DOES WHEN THE READER FLUSHES FASTER THAN IT
    //  CAN SPEAK (2026-12-29).
    //
    //  The owner's report is that a fast swipe drops elements - a word never
    //  spoken, not a word delayed. Two questions hide in that and this test
    //  separates them. The framework answers the first: on QUEUE_FLUSH it stops
    //  the caller's current item and marks queued ones flushed, and a flushed
    //  item is stopped before play() - so an element swiped past before its turn
    //  never reaches ANY engine, ours or Google's. What the framework does not
    //  answer is whether our engine, once an utterance IS handed to it, gives
    //  that utterance up more readily than a native one does.
    //
    //  So: the same burst at the same cadence, on every engine the app lists -
    //  including ourselves, which is the point - and a count of who started and
    //  who never made a sound. The comparison is the measurement; the absolute
    //  numbers on an emulator mean little.
    //
    //  BURST pkg=<pkg> cadence_ms=<n> sent=<n> started=<k> done=<d> errors=<e>
    //        stopped=<s> silent=<n-k> last_started=yes|no
    //
    //  last_started IS THE ONE THE OWNER ASKED ABOUT: the element he lands on is
    //  the last utterance of the burst, and if THAT one is silent the fault is
    //  ours, not the framework's flush. silent counts the elements in between,
    //  which a fast swipe is expected to skip.
    //
    //  It asserts almost nothing, like its neighbour: the rig owns the verdict.
    //  Its one assertion is that at least one engine was measured.
    // ======================================================================
    @Test
    fun burstOfFlushesPerEngine() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("this test runs only when the rig asks for it", args.getString("evBurst") == "1")
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        // OURSELVES INCLUDED, unlike the speak test: the question is whether our engine behaves like the
        // others under the same burst, so leaving ourselves out would leave out the subject.
        val engines = EngineFinder.installedEngines(ctx)
        val count = (args.getString("evBurstCount") ?: "8").toIntOrNull()?.coerceIn(2, 40) ?: 8
        val cadences = (args.getString("evBurstCadences") ?: "300,120")
            .split(",").mapNotNull { it.trim().toLongOrNull() }.filter { it > 0L }
            .ifEmpty { listOf(300L, 120L) }
        val tailMs = (args.getString("evBurstTailMs") ?: "6000").toLongOrNull() ?: 6_000L
        line("BURST begin engines=" + engines.size + " count=" + count +
            " cadences=" + cadences.joinToString(",") + " tail_ms=" + tailMs)
        for (engine in engines) {
            for (cadence in cadences) {
                val r = burst(ctx, engine.pkg, count, cadence, tailMs)
                line("BURST pkg=" + engine.pkg +
                    " cadence_ms=" + cadence +
                    " sent=" + r.sent +
                    " started=" + r.started +
                    " done=" + r.done +
                    " errors=" + r.errors +
                    " stopped=" + r.stopped +
                    " silent=" + (r.sent - r.started) +
                    " last_started=" + (if (r.lastStarted) "yes" else "no") +
                    (r.detail?.let { " detail=" + it.replace(' ', '_') } ?: ""))
            }
        }
        line("BURST end")
        assertTrue("no engine was found, so this test proved nothing", engines.isNotEmpty())
    }

    private class BurstResult(
        val sent: Int,
        val started: Int,
        val done: Int,
        val errors: Int,
        val stopped: Int,
        val lastStarted: Boolean,
        val detail: String?
    )

    // One client, `count` utterances at a fixed gap, every one of them with QUEUE_FLUSH - which is what the
    // reader sends. Counted by utterance id, so an id that never reports anything is visible as itself.
    private fun burst(ctx: Context, pkg: String, count: Int, cadenceMs: Long, tailMs: Long): BurstResult {
        val inited = CountDownLatch(1)
        val initCode = AtomicInteger(Int.MIN_VALUE)
        val startedIds = java.util.Collections.synchronizedSet(HashSet<String>())
        val doneIds = java.util.Collections.synchronizedSet(HashSet<String>())
        val errorIds = java.util.Collections.synchronizedSet(HashSet<String>())
        val stoppedIds = java.util.Collections.synchronizedSet(HashSet<String>())
        var detail: String? = null
        var client: TextToSpeech? = null
        var sent = 0
        try {
            client = TextToSpeech(ctx.applicationContext, { status ->
                initCode.set(status)
                inited.countDown()
            }, pkg)
            if (!inited.await(initTimeoutMs, TimeUnit.MILLISECONDS)) {
                return BurstResult(0, 0, 0, 0, 0, false, "no init callback in " + initTimeoutMs + " ms")
            }
            if (initCode.get() != TextToSpeech.SUCCESS) {
                return BurstResult(0, 0, 0, 0, 0, false, "the engine did not initialise")
            }
            val tts = client
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) { utteranceId?.let { startedIds.add(it) } }
                override fun onDone(utteranceId: String?) { utteranceId?.let { doneIds.add(it) } }
                // onStop is the answer a flushed utterance gets, and it is why a stopped id must be counted
                // apart from a silent one: stopped means the reader's flush reached us, silent means nothing did.
                override fun onStop(utteranceId: String?, interrupted: Boolean) { utteranceId?.let { stoppedIds.add(it) } }
                @Suppress("OVERRIDE_DEPRECATION")
                override fun onError(utteranceId: String?) { utteranceId?.let { errorIds.add(it) } }
                override fun onError(utteranceId: String?, code: Int) { utteranceId?.let { errorIds.add(it) } }
            })
            val locale = tts.voices?.firstOrNull()?.locale ?: Locale.US
            val langResult = tts.setLanguage(locale)
            if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
                detail = "setLanguage(" + locale + ") answered " + langResult
            }
            val ids = ArrayList<String>(count)
            for (i in 0 until count) {
                val id = "burst-" + cadenceMs + "-" + i
                ids.add(id)
                tts.speak(phrase, TextToSpeech.QUEUE_FLUSH, Bundle(), id)
                sent++
                if (i < count - 1) Thread.sleep(cadenceMs)
            }
            // The tail: the last utterance is the one the owner landed on, and it needs time to be spoken or
            // to be flushed by nothing. No latch on purpose - a burst's last item may legitimately never report.
            Thread.sleep(tailMs)
            val last = ids.lastOrNull()
            return BurstResult(
                sent = sent,
                started = startedIds.size,
                done = doneIds.size,
                errors = errorIds.size,
                stopped = stoppedIds.size,
                lastStarted = last != null && startedIds.contains(last),
                detail = detail
            )
        } catch (ex: Throwable) {
            return BurstResult(sent, startedIds.size, doneIds.size, errorIds.size, stoppedIds.size, false, ex.toString())
        } finally {
            try { client?.shutdown() } catch (_: Throwable) { }
        }
    }

    private class Result(
        val init: String,
        val spoke: String,
        val spokeOk: Boolean,
        val bound: String?,
        val ms: Long,
        val detail: String?,
        val ttfa: Long = 0L,
        val audio: Long = 0L
    )

    private fun speakThrough(ctx: Context, pkg: String): Result {
        val inited = CountDownLatch(1)
        val done = CountDownLatch(1)
        val initCode = AtomicInteger(Int.MIN_VALUE)
        // WHEN THE ENGINE SAID THE SOUND HAD BEGUN, so the line can carry time-to-first-sound and the
        // utterance's own length. onDone alone says a client finished; these say how long it was audible.
        val firstSound = AtomicLong(0L)
        val errorCode = AtomicInteger(0)
        var spokeOk = false
        var detail: String? = null
        var client: TextToSpeech? = null
        val started = System.currentTimeMillis()
        var ms = 0L
        var ttfa = 0L
        var audio = 0L
        try {
            client = TextToSpeech(ctx.applicationContext, { status ->
                initCode.set(status)
                inited.countDown()
            }, pkg)
            if (!inited.await(initTimeoutMs, TimeUnit.MILLISECONDS)) {
                return Result("timeout", "not-attempted", false, EngineFinder.boundEngineOrNull(client),
                    System.currentTimeMillis() - started, "no init callback in " + initTimeoutMs + " ms")
            }
            if (initCode.get() != TextToSpeech.SUCCESS) {
                return Result("error:" + initCode.get(), "not-attempted", false,
                    EngineFinder.boundEngineOrNull(client), System.currentTimeMillis() - started,
                    "the engine did not initialise")
            }
            // NO !! HERE: client was assigned the client a few lines above, so the compiler already
            // knows it is non-null and an assertion is a warning, which is an error in this project
            // (run 51312410192: "Unnecessary non-null assertion (!!) on a non-null receiver").
            val tts = client
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    firstSound.set(System.currentTimeMillis())
                }
                override fun onDone(utteranceId: String?) {
                    spokeOk = true
                    done.countDown()
                }
                // THE ONE-ARG onError IS ABSTRACT IN UtteranceProgressListener, so it must be
                // overridden even though the platform has called the two-arg form since API 21
                // (run 51310840723: "Class '<anonymous>' is not abstract and does not implement
                // abstract base class member fun onError(p0: String!)"). TextToSpeech.ERROR is -1.
                // THE BASE CLASS MAKES US IMPLEMENT THIS ONE, AND THE PLATFORM CALLS THE TWO-ARG FORM since
                // API 21. @Suppress says exactly that; @Deprecated would say "do not call this", which is
                // true of the platform's method and false of ours, and would put a deprecated member into a
                // file that has to stay clean under -Werror (owner via main, 2026-12-23).
                @Suppress("OVERRIDE_DEPRECATION")
                override fun onError(utteranceId: String?) {
                    errorCode.set(TextToSpeech.ERROR)
                    done.countDown()
                }
                override fun onError(utteranceId: String?, code: Int) {
                    errorCode.set(code)
                    done.countDown()
                }
            })
            // THE ENGINE'S OWN FIRST VOICE, so a language it does not have is not read as
            // silence. Fall back to US English only when the engine lists no voice at all.
            val locale = tts.voices?.firstOrNull()?.locale ?: Locale.US
            val langResult = tts.setLanguage(locale)
            if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
                detail = "setLanguage(" + locale + ") answered " + langResult
            }
            tts.speak(phrase, TextToSpeech.QUEUE_FLUSH, Bundle(), "evspeak")
            if (!done.await(speakTimeoutMs, TimeUnit.MILLISECONDS)) {
                return Result("ok", "timeout", false, EngineFinder.boundEngineOrNull(tts),
                    System.currentTimeMillis() - started,
                    "no onDone and no onError in " + speakTimeoutMs + " ms")
            }
            ms = System.currentTimeMillis() - started
            if (firstSound.get() > 0L) {
                ttfa = firstSound.get() - started
                audio = System.currentTimeMillis() - firstSound.get()
            }
            if (!spokeOk) {
                return Result("ok", "error:" + errorCode.get(), false, EngineFinder.boundEngineOrNull(tts),
                    ms, "the engine reported error " + errorCode.get() + " instead of speaking")
            }
            return Result("ok", "ok", true, EngineFinder.boundEngineOrNull(tts), ms, detail, ttfa, audio)
        } catch (ex: Throwable) {
            return Result("threw", "threw", false, EngineFinder.boundEngineOrNull(client),
                System.currentTimeMillis() - started, ex.toString())
        } finally {
            try { client?.shutdown() } catch (_: Throwable) { }
        }
    }

    private fun shortPkg(pkg: String?): String = when {
        pkg == null -> "unknown"
        pkg == "com.google.android.tts" -> "google"
        pkg.startsWith("com.sachinbaria.easyvoice.testonly") -> "stub"
        else -> pkg
    }

    private fun line(text: String) {
        Log.i(TAG, text)
        println(text)
    }

    companion object {
        // EVSPEAK, so the rig reads these off the device with `adb logcat -s EVSPEAK:I`
        // and does not have to parse an instrumentation report.
        private const val TAG = "EVSPEAK"
    }
}
