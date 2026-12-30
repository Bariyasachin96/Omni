package com.sachinbaria.easyvoice

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters

// DOES PIPER REALLY SPEAK ON THIS ANDROID VERSION (owner, 2026-12-22: "verify
// everything on simulators/emulators across Android versions ... include old
// ones"). Run by .github/workflows/piper-emulators.yml on one emulator per API
// level, from the app's own minSdk upwards.
//
// This is the engine's own path, not a mock: a real voice's published files are
// downloaded onto the device, the eSpeak NG language data is fetched and its
// English dictionary compiled on the phone (PiperEngine.awaitLanguage), and then
// PiperEngine.speak runs the same code the screen reader's utterance runs --
// eSpeak phonemes, ONNX inference, the player's AudioTrack -- and the test waits
// for the utterance's own onDone.
//
// WHAT MAKES A PASS MEAN SOMETHING
//   * the native libraries load (an ABI or linker problem on that Android
//     version fails here, by name);
//   * eSpeak gives phonemes for "Hello world" (the native engine and its data
//     work on that Android version);
//   * a short sentence and a long one both reach onDone, and the long one takes
//     measurably longer: onDone is fired when the sound has PLAYED OUT, so a
//     duration that scales with the text is the audio actually going through
//     AudioTrack at real time. A silent engine cannot satisfy that.
// The last three tests ask our own TTS service for a client's audio, which is the
// path the app exists for, and they now assert: a client the engine must refuse is
// told (t4, the gate), a client it can serve gets a WAV with audio in it (t5), and
// the platform's own engine is asked the same way as a control (t6). Until 2026-12-26
// this was one test that asserted nothing, and the column it wrote said "no callback
// within 120 s" on all twelve API levels for a week: the engine ended a refused
// utterance with done() and no start(), AOSP's FileSynthesisCallback.done() threw
// inside it, and the client was told nothing at all. See the note over t4.
//
// THE NUMBERS LIVE IN A COMPANION OBJECT, NOT AN INSTANCE FIELD. JUnit4 makes a
// NEW instance of this class for every test method, so an instance field would
// hand the workflow only the last test's keys -- a table full of blanks beside a
// green run. The companion is the process's, and the file is rewritten after
// every test, so the last write carries everything the earlier tests recorded.
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class PiperSpeakTest {

    private val ctx: Context = InstrumentationRegistry.getInstrumentation().targetContext

    // OPT-IN, BECAUSE THE ROUTINE TEST JOB MUST NOT PAY FOR THIS. app/src/androidTest
    // is run whole by :app:connectedDebugAndroidTest, which the accessibility job in
    // build.yml runs on every build -- and that job builds the debug APK with the two
    // PHONE ABIs, so the native engine is not in the APK it installs and this class
    // could only fail there. It would also download 60 MB of voice and synthesize for
    // twenty seconds on every one of those runs. So every test here is skipped unless
    // the run asks for it by name:
    //     adb shell am instrument -e evPiperSpeak 1 ...
    // which is exactly what .github/workflows/piper-emulators.yml does (through
    // tools/ci/piper-speak.sh). A skipped test is reported as ignored and the run is
    // still OK, so the routine job is untouched.
    @Before
    fun onlyWhenTheMatrixAsks() {
        val asked = InstrumentationRegistry.getArguments().getString("evPiperSpeak")
        assumeTrue(
            "PiperSpeakTest runs only when a run asks for it: -e evPiperSpeak 1 " +
                "(this run passed evPiperSpeak=$asked)",
            asked == "1"
        )
    }

    // THE FRESH-INSTALL GATE (2026-12-26). This is the state every new user is in: the APK is installed, the
    // phone has picked Easy Voice as its TTS engine, and NO SCREEN of the app has ever been opened. Until today
    // the engine's language list was written only by the app's screens, so it was empty, every client utterance
    // ended at the language check with "Languge is not supported", and the answer was silence with an error
    // attached. Nothing here waits for the scan and nothing enables a language: if this test can only pass with
    // help, the app is not fixed. It runs FIRST (t0 sorts before t1) so the process has done as little as
    // possible before the ask.
    @Test
    fun t0_aFreshInstallServesAClient() {
        // THE PLAYBACK CLIENT, BECAUSE THAT IS WHAT A PERSON HAS (2026-12-26). This asked a FILE client, and a file
        // client cannot be served on a fresh install at all - the sound goes to the engine's own AudioTrack and the
        // callback never carries a byte - so t0 was asserting something the app cannot do. fresh_file now belongs to
        // t0b, the file-client case, so that one row never means two things.
        val run = askAPlaybackClient(ctx.packageName, SHORT, 120)
        results.put("fresh_started", if (run.started) "yes" else "no")
        results.put("fresh_error", run.errorCode?.let { "onError $it" } ?: if (run.done) "none" else "no callback")
        results.put("fresh_languages", synchronized(LangStore.languages) { LangStore.languages.size }.toString())
        note("a fresh install, no screen ever opened, PLAYBACK client: onStart=" + run.started + ", done=" + run.done +
            ", error=" + run.errorCode + ", languages in the list when it ran=" +
            synchronized(LangStore.languages) { LangStore.languages.size })
        // THE STARTED REQUIREMENT IS OUT, BY THE OWNER'S DECISION (2026-12-27, 03:54: "one option, remove that thing,
        // it is not necessary"). What this asserts is that a fresh install's first client is ANSWERED - error null and
        // done - and no longer that it was told the utterance started.
        // WHY IT COULD NEVER BE HONESTLY STARTED ON THIS PATH. A playback client here is served by a wrapped engine
        // that plays on its own track, so our callback carries none of that audio and there is no stream of ours to
        // start. The only two ways to make `started` true are to open a callback with an AudioTrack nothing ever
        // writes to, or to serve the bytes ourselves: the first is a lie to the client, and the second is a design
        // decision the owner has declined. So this path reports that the utterance ENDED, and that is the honest
        // thing it can report.
        // THE OBSERVATION IS KEPT, BECAUSE IT IS NOT A SIMPLE NEVER: onStart did not fire in any of the five fresh
        // samples of run #72 (2 x error -3 with no done, 3 x done with no error), and the service's own client cell
        // read onStart=yes on #73 and onStart=no on #74 and #75 - so a single sample cannot settle it either way.
        // WHERE THE STARTED QUESTION IS ASKED INSTEAD: t4c, the in-app Piper voice, where the app really does start a
        // callback and really does serve a file. That assertion stays there and must not be moved here.
        assertTrue("a fresh install answered its first client with error " + run.errorCode + " (onStart=" +
            run.started + ", done=" + run.done + "): the app has to answer before its UI has ever been opened",
            run.errorCode == null && run.done)
    }

    // THE FILE CLIENT ON A FRESH INSTALL, AND THE CODE IT IS OWED (2026-12-26). This is the case t0 used to assert, and
    // it cannot pass: a file client can only be served by a voice this app synthesizes itself - the direct Piper sink -
    // and before t3 downloads the voice there is none, so the engine speaks to its own AudioTrack and the client's
    // callback never carries a byte. THE TEST STAYS, ASSERTING THE HONEST ANSWER RATHER THAN A HOPEFUL ONE: an
    // assertion that documents a boundary is worth having, an assertion that something impossible happened is not.
    // The code is ERROR_SYNTHESIS (-3): the synthesis produced nothing for this client, and no engine fault explains it
    // - the engine spoke fine, just not to us. (It read -9 for every such path until tonight; that default now means
    // the two late-callback sites only, so this asserts the family the fault actually belongs to.)
    // It runs after t0 and before t1/t2/t3, so nothing has downloaded a Piper voice yet - the ordering is the property.
    @Test
    fun t0b_aFileClientIsToldWhyItCannotBeServed() {
        val run = askAClient(ctx.packageName, SHORT, 120)
        results.put("fresh_file", run.errorCode?.let { "file client onError " + it } ?: if (run.done) "file client done" else "file client, no callback")
        note("a fresh install, FILE client (synthesizeToFile): onStart=" + run.started + ", done=" + run.done +
            ", error=" + run.errorCode + ", file=" + describeFile(run.fileBytes))
        // THE CODE IS NOT OBSERVABLE BELOW API 31, AND THE PLATFORM IS WHAT DROPS IT (2026-12-27, run 52081864051).
        // Six of the twelve matrix levels answered -1 and six answered -5, split exactly at 31, and the split is in
        // AOSP, not in this app: TextToSpeech.Connection.onError(utteranceId, errorCode) calls the DEPRECATED
        // listener.onError(utteranceId) on android-11.0.0_r1 :2136-2141, and listener.onError(utteranceId, errorCode)
        // on android-12.0.0_r1 :2195-2200. The engine's code reaches the framework and is thrown away there.
        // The app's own log on the API 30 job says it answered -5 - 08:39:08.113 "exit finish error -5 then done (file
        // client, no audio written): ... callback FileSynthesisCallback" - and the client recorded its no-code
        // listener's -1 three milliseconds later. So below 31 this asserts the fact a client and a user can act on:
        // the client was told an error. From 31 it asserts the exact code, as before. This is a gate on what the
        // platform CARRIES, not a loosened expectation: nothing here excuses an app that says done, or says nothing.
        val owedCode: Int? = if (Build.VERSION.SDK_INT >= 31) TextToSpeech.ERROR_OUTPUT else null
        assertTrue("a file client on a fresh install should be told " + TextToSpeech.ERROR_OUTPUT +
            " (the sound went to a device this client did not ask for, so its file is empty) and was told " + run.errorCode +
            " - onStart=" + run.started + ", done=" + run.done + ", file=" + describeFile(run.fileBytes),
            if (owedCode != null) run.errorCode == owedCode else run.errorCode != null)
    }

    @Test
    fun t1_theNativeLibrariesLoad() {
        val loaded = ArrayList<String>()
        // The three the app itself loads: the detector core, the eSpeak NG bridge and
        // the ONNX Runtime's JNI. libonnxruntime.so is loaded BY the JNI library, so a
        // direct load of it is reported but never fails this test -- its own loader is
        // the path that matters.
        for (lib in listOf("easyvoice", "easyvoicepiper", "onnxruntime4j_jni")) {
            try {
                System.loadLibrary(lib)
                loaded.add(lib)
            } catch (ex: Throwable) {
                results.put("native_load", "failed at $lib: ${ex.javaClass.simpleName}: ${ex.message}")
                note("native libraries: $loaded loaded, $lib FAILED: ${ex.javaClass.simpleName}: ${ex.message}")
                throw AssertionError("lib$lib does not load on API ${Build.VERSION.SDK_INT}", ex)
            }
        }
        val direct = try { System.loadLibrary("onnxruntime"); "ok" } catch (ex: Throwable) { "${ex.javaClass.simpleName}: ${ex.message}" }
        results.put("onnxruntime_direct", direct)
        results.put("native_load", "ok")
        results.put("abi", Build.SUPPORTED_ABIS.firstOrNull() ?: "")
        note("native libraries loaded: ${loaded.joinToString(", ")} on ${Build.SUPPORTED_ABIS.joinToString(", ")}; libonnxruntime.so direct load: $direct")
    }

    // THE VOICE'S OWN LANGUAGE, SET UP THE WAY A DOWNLOAD SETS IT UP, AND BEFORE
    // ANYTHING ELSE TOUCHES eSPEAK. The app's order is PiperVoices.download ->
    // PiperEngine.awaitLanguage(<the name in the voice's own config>) -> speak, and
    // the order matters: eSpeak NG reads its language files when it initialises, so
    // a language installed after that is not in its voice list until the process
    // starts again. The first version of this test set up "en" here and the voice's
    // own "en-us" later, in the same process -- eSpeak was already up, "en-us" was
    // not in its list, and every API level failed with the engine reporting -4.
    @Test
    fun t2_theVoicesLanguageIsReady() {
        val voice = installVoice()
        results.put("voice_mb", "%.1f".format(voice.length() / (1024.0 * 1024.0)))

        val config = JSONObject(PiperVoices.configFile(ctx, VOICE_KEY).readText())
        val espeakVoice = config.optJSONObject("espeak")?.optString("voice") ?: ESPEAK_VOICE
        results.put("voice_language", espeakVoice)

        // The answer is the reason it is not ready, or null when it is (PiperEngine.Setup). label() is what the
        // record carries: the code, and the number that says why when there is one ("COMPILE:8").
        val why = runBlocking { PiperEngine.awaitLanguage(ctx, espeakVoice) }
        results.put("espeak", why?.label() ?: "ok")
        note("eSpeak language for the voice ($espeakVoice) ready: ${why == null}" +
            (why?.let { " ($it)" } ?: ""))
        if (why != null) {
            // WHY, in eSpeak's own words, and what is on the device, and how much room
            // is left for a dictionary compile.
            val dir = File(ctx.filesDir, "piper/espeak")
            note("eSpeak dir ${dir.absolutePath}: exists=${dir.isDirectory}, " +
                "files=" + (dir.listFiles()?.take(20)?.joinToString { "${it.name}(${it.length()})" } ?: "none"))
            note("free space in filesDir: ${ctx.filesDir.usableSpace} bytes")
        }
        assertTrue("eSpeak NG's data for the voice's own language ($espeakVoice) is not ready" +
            (why?.let { " ($it)" } ?: ""), why == null)

        val set = PiperNative.espeakVoice(espeakVoice.toByteArray(Charsets.UTF_8))
        results.put("espeak_voice", "$espeakVoice (set=$set)")
        note("eSpeak takes the voice's own name \"$espeakVoice\": $set")
        assertEquals("eSpeak NG does not take the voice's own name ($espeakVoice)", 0, set)

        val phonemes = PiperNative.espeakPhonemes("Hello world".toByteArray(Charsets.UTF_8))
        assertNotNull("eSpeak NG gave no phonemes for \"Hello world\"", phonemes)
        assertTrue("eSpeak NG gave empty phonemes for \"Hello world\"", (phonemes?.size ?: 0) > 4)
        note("eSpeak phonemes for \"Hello world\": ${phonemes?.size} bytes")
    }

    @Test
    fun t3_piperSpeaksShortAndLong() {
        // t2 has already put the voice on the device and set up its language, in the
        // order the app does it. What is left is the part a screen reader meets.
        val voice = PiperVoices.modelFile(ctx, VOICE_KEY)
        val config = JSONObject(PiperVoices.configFile(ctx, VOICE_KEY).readText())
        val split = PiperVoices.splitInfo(ctx, VOICE_KEY)
        val cannotOpen = PiperEngine.cannotOpen(voice)
        results.put("split", if (split == null) "no" else "yes")
        results.put("opens", if (cannotOpen) "no" else "yes")
        note("voice $VOICE_KEY: split=${split != null}, ONNX Runtime opens the model=${!cannotOpen}, " +
            "phoneme type=${config.optString("phoneme_type", "espeak")}")

        // The first utterance pays for everything a first word pays for: the model
        // load, the streaming split, the dictionary. It is not measured.
        val warmup = speak(SHORT, "warmup", 300)
        results.put("warmup_ms", warmup.first.toString())
        results.put("warmup_error", warmup.second.toString())
        assertEquals("the first Piper utterance reported an error: ${warmup.second}", 0, warmup.second)

        val short = speak(SHORT, "short", 180)
        results.put("short_ms", short.first.toString())
        results.put("short_error", short.second.toString())
        assertEquals("the short Piper utterance reported an error: ${short.second}", 0, short.second)

        val long = speak(LONG, "long", 300)
        results.put("long_ms", long.first.toString())
        results.put("long_error", long.second.toString())
        assertEquals("the long Piper utterance reported an error: ${long.second}", 0, long.second)

        // onDone is fired when the sound has finished playing, so the long
        // utterance must take materially longer than the short one. A run where
        // nothing reached AudioTrack finishes both in about the same time.
        assertTrue(
            "the long utterance played in ${long.first} ms against ${short.first} ms for " +
                "a tenth of the text: no audio was played",
            long.first >= short.first + 1000
        )
        note("Piper spoke: short ${short.first} ms, long ${long.first} ms (warmup ${warmup.first} ms)")
    }

    // WHICH SILENT PATH THIS ROW IS (2026-12-27). A cell that says only "no callback in N s" cost this project a
    // week: it appeared on all twelve API levels and was read as an emulator limitation. There are TWO paths that
    // produce that silence, they have different causes, and the framework's own error lines tell them apart - the
    // cell name never did. So a silent row now names itself, and the next person does not have to go back to AOSP to
    // find out which defect it is looking at.
    //   never-started : the engine ended an utterance it never began, so FileSynthesisCallback.done() built a WAV
    //                   header from a sample rate and an audio format only start() sets. "Bad audio format 0" is
    //                   AudioFormat.getBytesPerSample(0) throwing out of that header write. Fixed at 80aebee1; a
    //                   "Duplicate call to done()" alongside it means two threads answered one client.
    //   closed channel: done() found the file stream already closed ("Failed to write to output file descriptor"
    //                   with a ClosedChannelException) and returned ERROR without dispatching anything. Removed by
    //                   0006; it carries NO duplicate-done line, because mDone was set before the channel was touched.
    // Neither signature present is its own answer, and says so rather than being folded into a generic failure.
    private fun silentPath(): String {
        val log = try { EasyVoiceLogger.shareFileOrNull()?.readText().orEmpty() } catch (_: Throwable) { "" }
        val neverStarted = log.contains("Bad audio format 0")
        val closedChannel = log.contains("Failed to write to output file descriptor") ||
            log.contains("ClosedChannelException")
        val duplicateDone = log.contains("Duplicate call to done()")
        return when {
            neverStarted && duplicateDone ->
                "never-started (Duplicate call to done() + Bad audio format 0)"
            neverStarted -> "never-started (Bad audio format 0, no duplicate done())"
            closedChannel && duplicateDone ->
                "closed channel (Failed to write to output file descriptor + ClosedChannelException, plus a duplicate done())"
            closedChannel -> "closed channel (Failed to write to output file descriptor + ClosedChannelException)"
            else -> "silent, and NEITHER signature is in the app log - a third path that needs its own look"
        }
    }

    // A TTS CLIENT'S VIEW, WHICH IS A SCREEN READER'S VIEW: the platform asks our
    // engine to synthesize and writes the audio to a file, which is then measured.
    //
    // WHAT THIS COLUMN USED TO PROVE (2026-12-26). It said "no callback within 120 s" on
    // all twelve API levels and was read as an emulator limitation. It was not. The
    // engine refused the language, ended the utterance with done() without ever having
    // started it, and AOSP's FileSynthesisCallback.done() then wrote a WAV header from a
    // sample rate and an audio format that only start() sets: both were 0,
    // AudioFormat.getBytesPerSample(0) threw IllegalArgumentException("Bad audio format
    // 0") out of done(), and neither onDone nor onError was ever dispatched. Run
    // 51902738931 on API 36 holds both halves in its log -- the engine's refusal at
    // 05:33:57.025 and "Synthesis ended with error: Bad audio format 0" at 05:33:57.032.
    //
    // SO THERE ARE THREE TESTS HERE NOW, AND THEY ARE THE THREE STATES OF THAT COLUMN:
    //   t4  a client the engine can serve gets a WAV with audio in it;
    //   t5  a client the engine must REFUSE is told, with onError, not silence (the gate);
    //   t6  the same request through the platform's own engine, which separates "this
    //       harness can measure a file synthesis" from "our engine speaks".
    // Each one records whether onStart fired and what the file was, because a cell that
    // says "no callback" cannot tell never-started from started-and-produced-nothing.
    // None of them can run before the app's own engine scan has finished: the engine
    // answers a language out of the list that scan fills, and a fresh install in an
    // emulator never opens a screen, so nothing else would run it. In the run above the
    // client's utterance arrived 0.6 s BEFORE "Scan finished: 70 languages" -- that race
    // is what made a correct refusal look like an emulator limitation.

    // AFTER the success test, because this one changes the app's language list: it disables
    // English to make the engine refuse, and the pool has to reload the language when it is
    // turned back on. Run first, it left the next test asking for audio from an engine that
    // was still settling (API 36, run 51905087535: t5 got onDone and a 44-byte file, no
    // audio). The order is part of the test.
    @Test
    fun t5_aRefusedClientIsTold() {
        awaitTheEngineScan()
        val english = synchronized(LangStore.languages) {
            LangStore.languages.filter { it.iso3 == "eng" }
        }
        val known = synchronized(LangStore.languages) { LangStore.languages.size }
        assertTrue("the scan left no English entry in the app's language list, so this test " +
            "cannot disable it ($known entries)", english.isNotEmpty())
        try {
            for (entry in english) entry.disabled = true
            LangStore.persistLanguages(ctx)
            val run = askAClient(ctx.packageName, SHORT, 60)
            results.put("service_refused_started", if (run.started) "yes" else "no")
            results.put("service_refused_file", describeFile(run.fileBytes))
            results.put("service_refused_error", run.errorCode?.let { "onError $it" }
                ?: "no callback in 60 s - " + silentPath())
            note("a client asked for a language the app has disabled: onStart=" + run.started +
                ", error=" + run.errorCode + ", file=" + describeFile(run.fileBytes) +
                ", " + run.elapsedMs + " ms")
            assertNotNull("the engine refused the language and the client was never told: no " +
                "onError, no onDone and no onStop in 60 s", run.errorCode)
            assertTrue("the client got an error code of 0 for an utterance the engine refused",
                run.errorCode != null && run.errorCode != 0)
        } finally {
            for (entry in english) entry.disabled = false
            LangStore.persistLanguages(ctx)
        }
    }

    @Test
    fun t4_aTtsClientGetsAudio() {
        awaitTheEngineScan()
        val run = askAClient(ctx.packageName, SHORT, 120)
        results.put("service_started", if (run.started) "yes" else "no")
        results.put("service_file", describeFile(run.fileBytes))
        results.put("service_wav", when {
            run.errorCode != null -> "onError " + run.errorCode
            !run.done -> "no callback in 120 s - " + silentPath()
            else -> "done in " + run.elapsedMs + " ms, " + describeFile(run.fileBytes)
        })
        val wav = if (run.fileBytes > 44) readWav(clientFile()) else null
        if (wav != null) {
            val silent = wav.rms <= 1.0
            results.put("service_wav", "%.2f s, rms %.0f%s".format(wav.seconds, wav.rms, if (silent) " (silent)" else ""))
            note("a TTS client got %.2f s of audio (rms %.0f, %d Hz, %d ch, %d bit) in %d ms"
                .format(wav.seconds, wav.rms, wav.sampleRate, wav.channels, wav.bits, run.elapsedMs))
        } else {
            note("a TTS client got no audio: file " + describeFile(run.fileBytes) +
                ", error=" + run.errorCode + ", onStart=" + run.started)
        }
        // assertTrue ON THE FACT, not assertNotNull on an expression: the first version read
        // `run.errorCode ?: if (run.done) null else -1`, which is NULL exactly when onDone
        // DID arrive, so it failed on the one run where the client was answered (API 36,
        // run 51905087535: service_wav "done in 114 ms, 44 bytes"). A test that fails when
        // the thing it waits for happens is worse than no test.
        assertTrue("no callback at all in 120 s for a client the engine can serve (onStart=" +
            run.started + ", file=" + describeFile(run.fileBytes) + ")",
            run.done || run.errorCode != null)
        // WHAT THE APP OWES THIS CLIENT IS -5, AND THIS IS THE CORRECTION (2026-12-26, main's ruling on run#68).
        // This test used to assert errorCode == null, which was a hope, not a fact: a file client can only be served
        // by sound this app makes itself, and on this path it makes none. The evidence, in the tree and in a run:
        //   - the ONLY code that puts our PCM into a callback is writeToCallback (EasyVoiceTtsService.kt:467), and it
        //     has exactly ONE caller: the in-app Piper path's direct sink at :6032, gated on an in-app voice, a single
        //     chunk, pitch 100, nothing queued ahead and a callback that has not started;
        //   - every other path is a wrapped engine: our service calls the engine's speak() as an ordinary client, the
        //     engine plays through its own AudioTrack in its own process, and our callback never carries a byte;
        //   - this test asks for the language the engine scan found, so it is on that wrapped-engine path: run#68 on
        //     API 36 answered "client=onError -5 | onStart=yes | file=absent".
        // -5 is ERROR_OUTPUT - the sound went to a device this client did not ask for - which is the honest answer
        // here and is what t0b asserts on a fresh install. The path where a file client IS served has its own test
        // now (t4c), so this one does not have to pretend to be it.
        // THE SAME GATE AS t0b's, FOR THE SAME REASON - read the comment there: below API 31 the framework hands the
        // listener the deprecated no-code callback, so the exact code cannot reach a client and the observable fact
        // is that it was told an error at all.
        val owedCode: Int? = if (Build.VERSION.SDK_INT >= 31) TextToSpeech.ERROR_OUTPUT else null
        assertTrue("the client was told " + run.errorCode + " (file=" + describeFile(run.fileBytes) + ", onStart=" +
            run.started + "): a file client on this path is owed " + TextToSpeech.ERROR_OUTPUT +
            " (the sound went to a device it did not ask for, so its file is empty)",
            if (owedCode != null) run.errorCode == owedCode else run.errorCode != null)
        assertTrue("the app told the client " + TextToSpeech.ERROR_OUTPUT + " and then wrote audio into its file " +
            "anyway (" + describeFile(run.fileBytes) + "), so one of the two answers is a lie",
            run.fileBytes <= 44)
    }

    // THE PATH WHERE A FILE CLIENT IS ACTUALLY SERVED (2026-12-26, after run#68). t4 proves the app owes a file
    // client -5 on the wrapped-engine path. This is the one path where it does not owe it, and the one that will
    // break without anyone noticing: the app's own Piper voice, a single chunk, pitch 100, nothing queued - the only
    // shape in which the direct sink (EasyVoiceTtsService.kt:6032) runs and writeToCallback, the ONLY code in the
    // tree that puts our PCM into a callback, is reached. It fails on the file the client actually got and on
    // whether the client was told its stream began, not on a log line.
    //
    // IT POINTS eng AT THE APP'S OWN VOICE ITSELF and puts the list back afterwards, the way t5 disables English and
    // restores it: the entry is what the speaking path reads, so the test does not need a screen.
    @Test
    fun t4c_aFileClientIsServedByAnInAppVoice() {
        awaitTheEngineScan()
        installVoice()
        // THE MODE DECIDES WHETHER THE LIST IS ASKED AT ALL (2026-12-27, run #80). This process ran in mode 3, and
        // LangStore.engineFor returns EngineFinder.builtInEngine for mode 3 before it ever looks at the list, so the
        // assignment could be perfect and the utterance would still route to com.google.android.tts. #80 says it in
        // one line each way: "rebuild: ... mode 3" at 03:24:45, the list holding piper at 03:25:16, and the exit at
        // 03:25:18 still "pkg com.google.android.tts, piper false". Mixed (4) is the mode where the list is the
        // answer, and it is the mode PortWiringTest speaks in. Restored in the finally below.
        val savedMode = EasyVoiceTtsService.modeInt
        EasyVoiceTtsService.modeInt = 4
        // THE ROWS DO NOT APPEAR BY THEMSELVES (2026-12-27, run #76/#77: "the app's own Piper engine has no voice row
        // after t2 installed one"). PiperVoices.installed() caches its list in a flow the first time anything reads
        // it, and only the app's own downloader, its delete path and adoptSherpaVoices refresh that cache - a test
        // that writes the files itself writes past the cache, so rows() stayed empty and, worse, InAppVoices.hasVoices
        // would have answered false and the service would have refused the language. refreshInstalled is that refresh,
        // made callable for exactly this: a voice written outside the downloader.
        // AND THE REBUILD IT SCHEDULES IS ASYNCHRONOUS, AND IT OVERWRITES THE LIST (2026-12-27, run#78). t4c set the
        // engine at 23:26:59.689 and the scan's rebuild replaced the list at 23:27:04.495, so the utterance routed to
        // com.google.android.tts and the client was owed -5 on a path that never reached our voice. A fixed sleep would
        // be the same race with a longer fuse, so this waits for the app's OWN record of the rebuild - its "rebuild:"
        // line - before it edits anything. Bounded and non-fatal: if no rebuild was scheduled there is nothing to wait
        // for, and the survival check below is what actually decides.
        val rebuildsBefore = rebuildsLogged()
        PiperVoices.refreshInstalled(ctx)
        val rebuilt = awaitRebuildAfter(rebuildsBefore)
        val row = InAppVoices.rows(ctx).firstOrNull { it.pkg == PiperVoices.ENGINE && it.locale.toString().isNotEmpty() }
        if (row == null) {
            assertTrue("the app's own Piper engine has no voice row after t2 installed one, so this test cannot " +
                "point eng at it", false)
            return
        }
        val english = synchronized(LangStore.languages) { LangStore.languages.filter { it.iso3 == "eng" } }
        assertTrue("the app's language list has no eng entry to point at its own voice", english.isNotEmpty())
        val saved = english.map { Triple(it.enginePkg, it.localeTag, it.variant) }
        val file = clientFile()
        if (file.exists()) file.delete()
        var run = ClientRun()
        try {
            for (entry in english) {
                entry.enginePkg = PiperVoices.ENGINE
                entry.localeTag = row.locale.toString()
                entry.variant = "*Default"
            }
            // THE MEMORY EDIT IS NOT THE ASSIGNMENT: the rebuild reads the STORE, and persistLanguages does not write
            // the language's own key (putLanguages writes iso3, speed, volume, pitch and variant, not "<iso3>"), which
            // is why t4c's edit vanished. This is the key the app's own Voice setup writes when a voice is picked -
            // "<iso3>" = "<pkg>#<locale>" - written with LangStore.write, which is waited for rather than queued.
            LangStore.write(ctx) {
                it[androidx.datastore.preferences.core.stringPreferencesKey("eng")] =
                    PiperVoices.ENGINE + "#" + row.locale.toString()
                it[androidx.datastore.preferences.core.stringPreferencesKey("eng_variant")] = "*Default"
            }
            LangStore.persistLanguages(ctx)
            // AND IT HAS TO HAVE SURVIVED, NOT MERELY BEEN MADE: any later scan, applyInAppVoices or service recreation
            // rebuilds from the store, and this is where that would show up.
            awaitListQuiet()
            val after = synchronized(LangStore.languages) { LangStore.languages.filter { it.iso3 == "eng" } }
            val survived = after.isNotEmpty() && after.all { it.enginePkg == PiperVoices.ENGINE }
            results.put("inapp_routing", if (survived) "eng -> " + PiperVoices.ENGINE else "eng -> " +
                after.joinToString(",") { it.enginePkg.ifEmpty { "(none)" } })
            note("mode " + savedMode + " -> 4 for this utterance (mode 3 answers with the built-in engine before it " +
                "reads the list)")
            note("eng pointed at the app's own voice: engine=" + PiperVoices.ENGINE + ", locale=" + row.locale +
                ", entries=" + english.size + ", rebuild waited for=" + rebuilt + " (rebuild lines " + rebuildsBefore +
                " -> " + rebuildsLogged() + "), assignment survived the list=" + survived)
            assertTrue("the engine this test assigned to eng did not survive the app's rebuild (now " +
                after.joinToString(",") { it.enginePkg.ifEmpty { "(none)" } } + "): the assignment is durable in the " +
                "store, so this means a rebuild is writing something else over it", survived)
            run = askAClient(ctx.packageName, SHORT, 180)
        } finally {
            EasyVoiceTtsService.modeInt = savedMode
            for ((i, entry) in english.withIndex()) {
                val (pkg, tag, variant) = saved[i]
                entry.enginePkg = pkg; entry.localeTag = tag; entry.variant = variant
            }
            LangStore.persistLanguages(ctx)
        }
        results.put("inapp_started", if (run.started) "yes" else "no")
        results.put("inapp_file", describeFile(run.fileBytes))
        results.put("inapp_error", run.errorCode?.let { "onError " + it } ?: if (run.done) "none" else "no callback")
        note("a file client served by the app's own Piper voice: onStart=" + run.started + ", done=" + run.done +
            ", error=" + run.errorCode + ", file=" + describeFile(run.fileBytes) + ", " + run.elapsedMs + " ms")
        assertTrue("a file client the app's own voice spoke for ended with error " + run.errorCode +
            " (file=" + describeFile(run.fileBytes) + ", onStart=" + run.started + ")", run.errorCode == null)
        assertTrue("the app's own voice wrote the client's audio but the client was never told its stream began" +
            " (onStart=" + run.started + ", done=" + run.done + ")", run.started)
        assertTrue("the client got onDone but no audio was written: " + describeFile(run.fileBytes),
            run.fileBytes > 44)
        val wav = readWav(file)
        assertTrue("the client's file is not a WAV this test can read (" + describeFile(run.fileBytes) + ")",
            wav != null)
        assertTrue("the client's file carries no sound (rms " + (wav?.rms ?: -1.0) + ", " +
            describeFile(run.fileBytes) + "): the sink wrote nothing a person could hear",
            (wav?.rms ?: 0.0) > 1.0)
    }

    // THE LATE-STOP PATH, WITH A VOICE THAT CAN SERVE IT (2026-12-27). The guard in speakChunk used to answer a file
    // client -5 by callback class alone, before anything asked whether the app had a voice for the language. This is
    // the case that was wrong for: a stop lands between utterances, the next utterance is a file client's, and an
    // in-app voice can serve it - so the client must get a FILE. Asserted on the file the client actually holds, the
    // way t4c does, and not on "it was not told -5": more than the 44-byte header, a WAV this test can read, sound in it.
    @Test
    fun t4d_aFileClientOnTheLateStopPathIsServed() {
        awaitTheEngineScan()
        installVoice()
        val restore = pointEngAtTheAppVoice()
        assertTrue("the app's own voice could not be pointed at eng, so this test cannot ask its question", restore != null)
        val file = clientFile()
        if (file.exists()) file.delete()
        var run = ClientRun()
        var status = TextToSpeech.ERROR
        val ready = CountDownLatch(1)
        val tts = TextToSpeech(ctx, { s -> status = s; ready.countDown() }, ctx.packageName)
        try {
            assertTrue("a client could not initialise the app (" + status + "), so the late-stop path was never asked",
                ready.await(60, TimeUnit.SECONDS) && status == TextToSpeech.SUCCESS)
            tts.setLanguage(Locale.US)
            run = lateStopThenFile(tts, file, SHORT, SHORT, 180)
        } finally {
            try { tts.shutdown() } catch (_: Throwable) {}
            restore?.invoke()
        }
        results.put("late_stop_file", describeFile(run.fileBytes))
        results.put("late_stop_error", run.errorCode?.let { "onError " + it } ?: if (run.done) "none" else "no callback")
        note("a file client on the late-stop path, served by the app's own voice: onStart=" + run.started + ", done=" +
            run.done + ", error=" + run.errorCode + ", file=" + describeFile(run.fileBytes) + ", " + run.elapsedMs + " ms")
        assertTrue("the file client on the late-stop path was told " + run.errorCode + " (file=" +
            describeFile(run.fileBytes) + ", onStart=" + run.started + "): an in-app voice could serve it, so it was " +
            "owed a file, not " + TextToSpeech.ERROR_OUTPUT, run.errorCode == null)
        assertTrue("the client got onDone but no audio was written: " + describeFile(run.fileBytes), run.fileBytes > 44)
        val wav = readWav(file)
        assertTrue("the client's file is not a WAV this test can read (" + describeFile(run.fileBytes) + ")", wav != null)
        assertTrue("the client's file carries no sound (rms " + (wav?.rms ?: -1.0) + ", " + describeFile(run.fileBytes) +
            "): the sink wrote nothing a person could hear", (wav?.rms ?: 0.0) > 1.0)
    }

    // THE SAME PATH WITH NO VOICE THAT CAN SERVE IT (2026-12-27), and the reason the narrowing is safe. eng points at
    // the wrapped engine, no voice of ours speaks the utterance, and a file client is owed -5 exactly as before - the
    // answer now reached by asking whether we have a voice, not by asking what class the callback is. t0b's fresh
    // install answer is this one, one path over.
    @Test
    fun t4e_aFileClientOnTheLateStopPathWithNoVoiceIsToldWhy() {
        awaitTheEngineScan()
        // THE FIRST UTTERANCE MUST BE ONE THE APP CAN SPEAK (2026-12-27, matrix #88, read from the run's own
        // artifacts). This test's mechanism is to STOP an utterance and then ask again, and a language the app
        // refuses never starts - so with eng unserved, which this test's premise demands, there was nothing to stop.
        // The helper returned at its precondition and the client's silence was then reported as the app's. The
        // artifacts say it in one line each way: on api33 the playback request was stopped 2 ms after it arrived and
        // the file request followed 13 ms later; on api24 the first request reached the app at +30.0 s, exactly when
        // the latch expired, so the stop was never issued and the second request was never sent at all. Twelve
        // levels: the note that says so was present on all seven reds and absent on all five greens.
        //
        // SO THE TEST MAKES BOTH STATES ITSELF, in this order: eng pointed at the app's own voice, so the utterance
        // starts and the stop is real; the stop; then eng put BACK to an engine we do not serve, before the file
        // request. The premise assertion did not go away - it moved to the moment it is about, which is the request
        // that must be refused. Where it sat before, it was true of a state the request was never made in.
        installVoice()
        val restore = pointEngAtTheAppVoice()
        assertTrue("the app's own voice could not be pointed at eng, so this test cannot start the utterance it " +
            "means to stop", restore != null)
        val file = clientFile()
        if (file.exists()) file.delete()
        var run = ClientRun()
        var status = TextToSpeech.ERROR
        val ready = CountDownLatch(1)
        val tts = TextToSpeech(ctx, { s -> status = s; ready.countDown() }, ctx.packageName)
        try {
            assertTrue("a client could not initialise the app (" + status + "), so the late-stop path was never asked",
                ready.await(60, TimeUnit.SECONDS) && status == TextToSpeech.SUCCESS)
            tts.setLanguage(Locale.US)
            run = lateStopThenFile(tts, file, SHORT, SHORT, 180) {
                // THE PREMISE, ASSERTED AT THE MOMENT IT APPLIES (2026-12-27). eng was pointed at our own voice so
                // the utterance could start; it is put back here, before the file request, and the store is asked
                // the question the guard asks. If the restore has not reached the app when the request is planned,
                // the guard's weSynthesize is still true and the request would be SERVED - a different test, whose
                // answer would mean nothing here. So this fails naming the routing rather than reading a green.
                val rebuildsBefore = rebuildsLogged()
                restore?.invoke()
                awaitRebuildAfter(rebuildsBefore)
                val routedTo = LangStore.engineFor("eng", EasyVoiceTtsService.modeInt)
                assertTrue("eng routes to '" + routedTo + "' at mode " + EasyVoiceTtsService.modeInt + ": this " +
                    "test's premise is that no voice of ours speaks the file client's request, so it cannot ask " +
                    "its question while the routing still points at one (or at a refusal)",
                    routedTo.isNotEmpty() && routedTo != "Disable" && !InAppVoices.isInApp(routedTo))
            }
        } finally {
            try { tts.shutdown() } catch (_: Throwable) {}
            // IDEMPOTENT, AND THE between STEP ABOVE HAS USUALLY DONE IT ALREADY: restore is a plain closure over the
            // saved rows, so a second call writes the same values back. It is here for the failure paths that never
            // reach the between step, which must not leave eng pointed at our voice for the next test.
            restore?.invoke()
        }
        results.put("late_stop_novoice_error", run.errorCode?.let { "onError " + it } ?: if (run.done) "none" else "no callback")
        note("a file client on the late-stop path, no in-app voice for it: onStart=" + run.started + ", done=" +
            run.done + ", error=" + run.errorCode + ", file=" + describeFile(run.fileBytes) + ", " + run.elapsedMs + " ms")
        // THE SAME GATE AS t0b's AND t4's, FOR THE SAME REASON - this path has THREE assertions that ask for the
        // exact code and 336 covered two of them (2026-12-27, run 52095998379: seven levels red on this line alone).
        // Below API 31 the code cannot reach a client: TextToSpeech.Connection.onError(utteranceId, errorCode) calls
        // the DEPRECATED listener.onError(utteranceId) on android-11.0.0_r1 :2136-2141, and listener.onError(
        // utteranceId, errorCode) on android-12.0.0_r1 :2195-2200, so the engine's number is thrown away by the
        // framework and not by this app. What a client and a user can act on below 31 is that it was told an error;
        // from 31 it is the exact code, as before. Nothing here excuses done() or silence - a client told nothing
        // still fails this assertion on every level, which is the case t4e exists for.
        val owedCode: Int? = if (Build.VERSION.SDK_INT >= 31) TextToSpeech.ERROR_OUTPUT else null
        assertTrue("the file client was told " + run.errorCode + " (file=" + describeFile(run.fileBytes) + ", onStart=" +
            run.started + "): with no voice of ours to speak it, it is owed " + TextToSpeech.ERROR_OUTPUT +
            " - the sound went to a device it did not ask for",
            if (owedCode != null) run.errorCode == owedCode else run.errorCode != null)
        assertTrue("the app told the client " + TextToSpeech.ERROR_OUTPUT + " and then wrote audio into its file " +
            describeFile(run.fileBytes), run.fileBytes <= 44)
    }

    // A FINISHED UTTERANCE MUST NOT THEN BE TOLD IT FAILED (owner's gap, 2026-12-26). The suite asked, in
    // two separate places, whether a client got audio and whether a client got an error; nothing asked
    // whether the SAME utterance the app finished was then reported to that client as a failure. That is
    // the shape run #66 left behind: an utterance the app's own engine carried to its end, and a client
    // told -3 anyway. This case is that question and only that question.
    //
    // HOW IT SEES endSynthesis: it watches the client's own file while the utterance runs, and takes the
    // first moment the file carries more than the 44-byte header as the moment the app has written audio
    // into it - the app writes the samples before it closes the file, so audio in the file means the
    // synthesis ran. It does not use the app's own log lines: an assertion that reads the diagnostic it is
    // checking would pass on a tree where the diagnostic lies, which is exactly how run #66 read green.
    //
    // WHAT IT DOES NOT PROVE: an app that finishes an utterance and reports the failure on a path that
    // never reaches the client is invisible to a client-side test. The exit lines in the piper workflow's
    // log are the only record of that, and they are read by hand.
    @Test
    fun t4b_aFinishedUtteranceIsNotToldItFailed() {
        awaitTheEngineScan()
        val file = clientFile()
        if (file.exists()) file.delete()
        val began = System.currentTimeMillis()
        val audioAt = java.util.concurrent.atomic.AtomicLong(-1)
        val errorAt = java.util.concurrent.atomic.AtomicLong(-1)
        val stopWatching = java.util.concurrent.atomic.AtomicBoolean(false)
        var started = false
        var done = false
        var stopped = false
        var code: Int? = null
        var status = TextToSpeech.ERROR
        val ready = CountDownLatch(1)
        val ended = CountDownLatch(1)
        val tts = TextToSpeech(ctx, { s -> status = s; ready.countDown() }, ctx.packageName)
        try {
            if (!ready.await(60, TimeUnit.SECONDS) || status != TextToSpeech.SUCCESS) {
                results.put("finished_error", "a file client could not initialise the app: " + status)
                note("t4b: a file client could not initialise the app: " + status)
                org.junit.Assert.fail("t4b could not ask the question: a file client could not " +
                    "initialise the app (" + status + ")")
            }
            tts.setLanguage(Locale.US)
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) { started = true }
                override fun onDone(utteranceId: String?) { done = true; ended.countDown() }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    code = -1
                    errorAt.compareAndSet(-1L, System.currentTimeMillis())
                    ended.countDown()
                }
                override fun onError(utteranceId: String?, errorCode: Int) {
                    code = errorCode
                    errorAt.compareAndSet(-1L, System.currentTimeMillis())
                    ended.countDown()
                }
                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                    stopped = true
                    ended.countDown()
                }
            })
            val queued = tts.synthesizeToFile(SHORT, android.os.Bundle(), file, "t4b-finished")
            if (queued != TextToSpeech.SUCCESS) {
                results.put("finished_error", "synthesizeToFile was refused at once: " + queued)
                note("t4b: synthesizeToFile was refused at once: " + queued)
                org.junit.Assert.fail("t4b could not ask the question: synthesizeToFile was refused " +
                    "at once (" + queued + ")")
            }
            val watch = Thread {
                while (!stopWatching.get()) {
                    if (audioAt.get() < 0L && file.exists() && file.length() > 44) {
                        audioAt.compareAndSet(-1L, System.currentTimeMillis())
                    }
                    try { Thread.sleep(20) } catch (_: InterruptedException) { return@Thread }
                }
            }
            watch.isDaemon = true
            watch.start()
            ended.await(120, TimeUnit.SECONDS)
            stopWatching.set(true)
            watch.join(500)
            val audioSeen = audioAt.get() >= 0L
            val bytes = if (file.exists()) file.length() else -1L
            results.put("finished_started", if (started) "yes" else "no")
            results.put("finished_audio", if (audioSeen) "+" + (audioAt.get() - began) + " ms, " + describeFile(bytes) else describeFile(bytes))
            results.put("finished_error", code?.let { "onError " + it + " at +" + (errorAt.get() - began) + " ms" } ?: "none")
            note("t4b: the app put audio in the client's file at " + results.get("finished_audio") +
                ", the client was told " + (code?.let { "onError " + it + " at +" + (errorAt.get() - began) + " ms" } ?: "no error") +
                ", onStart=" + started + ", onDone=" + done + ", onStop=" + stopped)
            // NOTHING AT ALL IS A RED, not a pass: a case that measures nothing must never read green.
            assertTrue("t4b measured nothing: no callback in 120 s for a client the engine can serve " +
                "(onStart=" + started + ", file=" + describeFile(bytes) + ")", done || code != null)
            // THE QUESTION: an utterance the app carried to the end of its synthesis must not then be
            // reported to that client as a failure.
            assertTrue("the app wrote audio into the client's file (" + results.get("finished_audio") +
                ") and then told the client its utterance had failed: onError " + code + " at +" +
                (errorAt.get() - began) + " ms", !(audioSeen && code != null))
        } finally {
            stopWatching.set(true)
            try { tts.shutdown() } catch (_: Throwable) {}
        }
    }

    // THE CONTROL, AND IT GATES THE COLUMN (2026-12-26). If the platform's own engine cannot write a WAV with
    // audio on this image, then t4's column says nothing about our engine either way: "our engine lied" and "this
    // harness cannot measure a file synthesis here" produce the same row. It was recorded and not asserted, which
    // made that ambiguity silent - a run where BOTH engines produced nothing looked exactly like a run where only
    // ours did. So it asserts, and its failure says what the failure means for the whole run.
    //
    // A MISSING SECOND ENGINE IS NOT EXCUSED EITHER, and it used to be (assumeTrue skipped the test, and a skipped
    // test reads as a green run). Every image this matrix runs carries one - the logs name com.google.android.tts
    // on all twelve levels - and an image that does not is an image whose client columns cannot be read, which is a
    // fact about the RUN. The run should say it, not absorb it.
    @Test
    fun t6_thePlatformEngineSynthesises() {
        val other = anotherEngine()
        assertNotNull("no TTS engine other than this app is installed on this image, so the control has " +
            "nothing to run: every client column in this run is uninterpretable", other)
        val run = askAClient(other, SHORT, 120)
        results.put("service_platform_wav", when {
            run.errorCode != null -> "onError " + run.errorCode
            // NOT silentPath() HERE (2026-12-27). This is the PLATFORM engine's control: our signatures say nothing
            // about it, and a row that named one of them would be worse than the generic wording.
            !run.done -> "no callback in 120 s"
            else -> "done in " + run.elapsedMs + " ms, " + describeFile(run.fileBytes)
        })
        results.put("service_platform_started", if (run.started) "yes" else "no")
        results.put("service_platform_file", describeFile(run.fileBytes))
        note("the platform's own engine (" + other + ") asked the same way: onStart=" + run.started +
            ", done=" + run.done + ", error=" + run.errorCode + ", file=" + describeFile(run.fileBytes))
        assertTrue("the platform's own engine (" + other + ") produced no WAV with audio: onStart=" + run.started +
            ", done=" + run.done + ", error=" + run.errorCode + ", file=" + describeFile(run.fileBytes) +
            " -- the harness cannot measure a file synthesis on this image, so every client column in this run " +
            "is uninterpretable, ours included",
            run.errorCode == null && run.done && run.fileBytes > 44)
    }

    // WHAT SERVING A FILE CLIENT WOULD COST (2026-12-27, main's ask). Option C - use synthesizeToFile only for a
    // client that needs bytes - is a trade between two clocks, and this test reads both on the same device and the
    // same texts: what a playback client waits for its first audio today, and how long the engine takes to hand back
    // a whole file. The second number is the earliest option C could forward a first byte, because a file client can
    // be given nothing before the engine has written something.
    //
    // THE SUBJECT IS THE ENGINE THE APP WRAPS, not our service: our service serves no file today, so asking it would
    // measure the defect. t6's anotherEngine() is that engine, and the control test has already proved it can
    // synthesize a file on this image. If it cannot, this test says so and no number here means anything.
    @Test
    fun t7_whatAFileClientWouldCost() {
        awaitTheEngineScan()
        val other = anotherEngine()
        // THE NULL CHECK IS A RETURN, NOT assertNotNull (2026-12-27, App compiles #436): a second non-null assertion
        // on a val the compiler has already narrowed is a warning, and -Werror makes it a failed build.
        if (other == null) {
            assertTrue("no TTS engine other than this app is installed on this image, so the price of a file " +
                "cannot be measured here", false)
            return
        }
        note("the engine the app wraps for a client's speech: " + other)
        for ((label, text) in listOf("short" to SHORT, "long" to LONG)) {
            val ours = askAPlaybackClient(ctx.packageName, text, 300)
            val speak = engineAsk(other, text, 300, toFile = false)
            val file = engineAsk(other, text, 300, toFile = true)
            results.put("cost_" + label + "_ours", "onStart " + ours.startMs + " ms, done " + ours.elapsedMs + " ms, err " + ours.errorCode)
            results.put("cost_" + label + "_speak", "onStart " + speak.startMs + " ms, done " + speak.elapsedMs + " ms, err " + speak.errorCode)
            results.put("cost_" + label + "_file", "onStart " + file.startMs + " ms, done " + file.elapsedMs + " ms, " + describeFile(file.fileBytes) + ", err " + file.errorCode)
            note("cost " + label + " (" + text.length + " chars): through our app, playback client: first audio " +
                ours.startMs + " ms, done " + ours.elapsedMs + " ms, err " + ours.errorCode +
                " || " + other + " speak: first audio " + speak.startMs + " ms, done " + speak.elapsedMs + " ms" +
                " || " + other + " synthesizeToFile: first byte " + file.startMs + " ms, whole file " +
                file.elapsedMs + " ms, " + describeFile(file.fileBytes) + ", err " + file.errorCode)
            assertTrue("the engine the app wraps could not synthesize a file for " + label + " (error " +
                file.errorCode + ", " + describeFile(file.fileBytes) + "), so option C has no price to quote",
                file.errorCode == null && file.fileBytes > 44)
        }
    }

    // IS THE ENGINE'S FILE READABLE BEFORE IT SAYS DONE - RECORDED, NOT REQUIRED (2026-12-27, main's ruling). t7 says
    // how long the engine takes to hand back a whole file; this asks whether any of it can be read while it is being
    // written, which is what option C would need to forward bytes as they arrive.
    //
    // IT WAS A REQUIREMENT FOR ONE HOUR AND IT WAS WRONG (runs #76 and #77): on API 36 this engine buffers the whole
    // utterance and writes once, so the file was already the full 574,844 bytes the first time a 10 ms poll saw it
    // past its header - and in the next run it was not there at all until done(). A requirement the platform cannot
    // meet is not a standard, it is a permanent red that teaches people to ignore the colour, which is the same
    // reasoning the owner used for the started criterion at 03:54. So streamability is an OBSERVATION, with its
    // numbers, and it changes if the engine changes; what is REQUIRED is the thing that matters for a file client:
    // at done() the file is complete and carries real sound at a usable rate.
    @Test
    fun t8_areTheEnginesBytesUsableBeforeItSaysDone() {
        awaitTheEngineScan()
        val other = anotherEngine()
        if (other == null) {
            assertTrue("no TTS engine other than this app is installed on this image, so there is nothing to read",
                false)
            return
        }
        val file = File(ctx.cacheDir, "engine-tail.wav")
        if (file.exists()) file.delete()
        var status = TextToSpeech.ERROR
        val ready = CountDownLatch(1)
        val ended = CountDownLatch(1)
        val tts = TextToSpeech(ctx, { s -> status = s; ready.countDown() }, other)
        val run = ClientRun()
        val stop = java.util.concurrent.atomic.AtomicBoolean(false)
        var firstAt = -1L
        var midAt = -1L
        var doneAt = -1L
        var first: Peek? = null
        var mid: Peek? = null
        try {
            assertTrue("the engine " + other + " could not be initialised: " + status,
                ready.await(60, TimeUnit.SECONDS) && status == TextToSpeech.SUCCESS)
            tts.setLanguage(Locale.US)
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) { run.started = true; run.startMs = System.currentTimeMillis() - run.callAt }
                override fun onDone(utteranceId: String?) { run.done = true; doneAt = System.currentTimeMillis() - run.callAt; ended.countDown() }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) { run.errorCode = -1; ended.countDown() }
                override fun onError(utteranceId: String?, errorCode: Int) { run.errorCode = errorCode; ended.countDown() }
                override fun onStop(utteranceId: String?, interrupted: Boolean) { run.stopped = true; ended.countDown() }
            })
            run.callAt = System.currentTimeMillis()
            val queued = tts.synthesizeToFile(LONG, android.os.Bundle(), file, "tail-long")
            assertTrue("synthesizeToFile was refused at once: " + queued, queued == TextToSpeech.SUCCESS)
            // Read the file WHILE the engine writes it, the way a forwarder would have to.
            val watch = Thread {
                while (!stop.get()) {
                    val p = peek(file)
                    if (p != null && p.bytes > 44) {
                        if (first == null) { first = p; firstAt = System.currentTimeMillis() - run.callAt }
                        else if (mid == null && p.bytes > 44 + 40_000) { mid = p; midAt = System.currentTimeMillis() - run.callAt }
                    }
                    try { Thread.sleep(10) } catch (_: InterruptedException) { return@Thread }
                }
            }
            watch.isDaemon = true
            watch.start()
            ended.await(300, TimeUnit.SECONDS)
            stop.set(true)
            watch.join(2000)
            val whole = peek(file)
            results.put("tail_started", if (run.started) "yes" else "no")
            results.put("tail_first_ms", firstAt.toString())
            results.put("tail_mid_ms", midAt.toString())
            results.put("tail_done_ms", doneAt.toString())
            results.put("tail_final_bytes", describeFile(whole?.bytes ?: -1L))
            note("tail long, " + other + ": onStart=" + run.started + ", error=" + run.errorCode +
                ", first bytes at " + firstAt + " ms (" + describeFile(first?.bytes ?: -1L) + ")" +
                ", mid sample at " + midAt + " ms (" + describeFile(mid?.bytes ?: -1L) +
                ", rms " + (mid?.rms ?: -1.0) + ", " + (mid?.rate ?: 0) + " Hz, " + (mid?.channels ?: 0) +
                " ch, " + (mid?.bits ?: 0) + " bit)" +
                ", done at " + doneAt + " ms (" + describeFile(whole?.bytes ?: -1L) + ")")
            assertTrue("the engine reported no error and no done, so nothing here can be read", run.done && run.errorCode == null)
            // THE OBSERVATION, with its numbers, recorded whether it holds or not.
            val m = mid
            val streamable = m != null && m.rms > 1.0 && m.rate in 8_000..48_000 && m.channels in 1..2 && m.bits == 16 &&
                (whole?.bytes ?: 0L) > (first?.bytes ?: 0L)
            results.put("tail_streamable", if (streamable) "yes" else "no")
            results.put("tail_first_bytes", describeFile(first?.bytes ?: -1L))
            results.put("tail_mid_rms", (m?.rms ?: -1.0).toString())
            note("tail streamability: " + (if (streamable) "YES - readable before done" else "NO - nothing usable " +
                "before done (the engine buffers the utterance and writes once on this image)") +
                "; first sighting " + describeFile(first?.bytes ?: -1L) + " at " + firstAt + " ms, mid sample " +
                describeFile(m?.bytes ?: -1L) + " at " + midAt + " ms" +
                (if (m == null) "" else " (rms " + m.rms + ", " + m.rate + " Hz, " + m.channels + " ch, " + m.bits + " bit)") +
                ", whole file " + describeFile(whole?.bytes ?: -1L) + " at done " + doneAt + " ms")
            // WHAT IS REQUIRED: at done() the client's file is complete and carries real sound at a usable rate.
            val w = whole
            if (w == null) {
                assertTrue("the file could not be read at all after done, so a file client would have been given " +
                    "nothing", false)
                return
            }
            assertTrue("the file at done is no bigger than its header (" + describeFile(w.bytes) + ")",
                w.bytes > 44)
            assertTrue("the file at done carries no sound (rms " + w.rms + " over " + describeFile(w.bytes) + ")",
                w.rms > 1.0)
            assertTrue("the file at done names no usable format (" + w.rate + " Hz, " + w.channels + " ch, " +
                w.bits + " bit)", w.rate in 8_000..48_000 && w.channels in 1..2 && w.bits == 16)
        } finally {
            stop.set(true)
            try { tts.shutdown() } catch (_: Throwable) {}
            try { file.delete() } catch (_: Throwable) {}
        }
    }

    // ---- a client's view ----------------------------------------------------

    private class ClientRun {
        var started = false
        var done = false
        var stopped = false
        var errorCode: Int? = null
        var fileBytes = -1L
        var elapsedMs = 0L
        // WHEN THE ASK WENT OUT, AND WHEN THE CLIENT WAS FIRST TOLD THE STREAM BEGAN (2026-12-27, t7). startMs is the
        // only "first audio" a client can see: for a playback client the engine's onStart, for a file client the
        // engine's first byte. Both are read against the same clock, callAt, so two columns can be compared.
        var callAt = 0L
        var startMs = -1L
    }

    private fun clientFile(): File =
        File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "client-speech.wav")

    private fun describeFile(bytes: Long): String = if (bytes < 0) "absent" else "$bytes bytes"

    // THE APP'S OWN SCAN, WHICH A PHONE RUNS AND A FRESH EMULATOR INSTALL NEVER DOES.
    private fun awaitTheEngineScan() {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val deadline = System.currentTimeMillis() + 180_000
        while (System.currentTimeMillis() < deadline) {
            var owed = true
            instrument.runOnMainSync {
                EngineFinder.scanIfOwed(ctx, "the TTS client test")
                owed = EngineFinder.scanOwed()
            }
            if (!owed) {
                note("the app's engine scan has finished: " +
                    synchronized(LangStore.languages) { LangStore.languages.size } + " languages")
                return
            }
            Thread.sleep(500)
        }
        note("the app's engine scan did not finish in 180 s")
    }

    private fun anotherEngine(): String? {
        val ready = CountDownLatch(1)
        val probe = TextToSpeech(ctx, { ready.countDown() })
        try {
            ready.await(30, TimeUnit.SECONDS)
            return probe.engines?.map { it.name }?.firstOrNull { it != ctx.packageName }
        } catch (_: Throwable) {
            return null
        } finally {
            try { probe.shutdown() } catch (_: Throwable) {}
        }
    }

    // ONE CLIENT, ONE REQUEST, AND EVERY FACT THE COLUMN NEEDS: whether onStart fired
    // (the engine started the callback), which ending arrived, and what the file was.
    // A PLAYBACK CLIENT, WHICH IS THE USER PATH (2026-12-26). Every client in this suite until tonight was a FILE
    // client (synthesizeToFile), and a file client can only be served by a voice this app synthesizes itself - the
    // direct Piper sink - so on a fresh install, before t3 downloads the voice, it can never be served: the engine
    // speaks to its own AudioTrack and the client's callback never carries a byte. t0 asserted that impossible thing.
    // A playback client is what a screen reader is, so that is what t0 asks now.
    // WHAT THIS PROVES, AND WHAT IT DOES NOT: onStart then onDone with no error proves the engine accepted and finished
    // the utterance through the playback callback. It does NOT measure sound in the air - recording it would need
    // RECORD_AUDIO and would fail for reasons that are not the app, which is the "reports one state while being in
    // another" shape this suite exists to remove. The service's own exit line carries the rest of the proof:
    // "exit end done 0: ... callback PlaybackSynthesisCallback ... carriesAudio true".
    private fun askAPlaybackClient(engine: String?, text: String, waitSeconds: Long): ClientRun {
        val run = ClientRun()
        var status = TextToSpeech.ERROR
        val ready = CountDownLatch(1)
        val ended = CountDownLatch(1)
        val tts = TextToSpeech(ctx, { s -> status = s; ready.countDown() }, engine)
        try {
            if (!ready.await(60, TimeUnit.SECONDS) || status != TextToSpeech.SUCCESS) {
                run.errorCode = -1000
                note("a playback client could not initialise " + (engine ?: "the default engine") + ": " + status)
                return run
            }
            tts.setLanguage(Locale.US)
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) { run.started = true; run.startMs = System.currentTimeMillis() - run.callAt }
                override fun onDone(utteranceId: String?) { run.done = true; ended.countDown() }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) { run.errorCode = -1; ended.countDown() }
                override fun onError(utteranceId: String?, errorCode: Int) { run.errorCode = errorCode; ended.countDown() }
                override fun onStop(utteranceId: String?, interrupted: Boolean) { run.stopped = true; ended.countDown() }
            })
            run.callAt = System.currentTimeMillis()
            val queued = tts.speak(text, TextToSpeech.QUEUE_FLUSH, android.os.Bundle(), "play-" + (engine ?: "default"))
            if (queued != TextToSpeech.SUCCESS) {
                run.errorCode = -1001
                note("speak was refused at once: " + queued)
                return run
            }
            ended.await(waitSeconds, TimeUnit.SECONDS)
            run.elapsedMs = System.currentTimeMillis() - run.callAt
            return run
        } finally {
            try { tts.shutdown() } catch (_: Throwable) {}
        }
    }

    private fun askAClient(engine: String?, text: String, waitSeconds: Long): ClientRun {
        val run = ClientRun()
        val file = clientFile()
        if (file.exists()) file.delete()
        var status = TextToSpeech.ERROR
        val ready = CountDownLatch(1)
        val ended = CountDownLatch(1)
        val tts = TextToSpeech(ctx, { s -> status = s; ready.countDown() }, engine)
        try {
            if (!ready.await(60, TimeUnit.SECONDS) || status != TextToSpeech.SUCCESS) {
                run.errorCode = -1000
                note("a TTS client could not initialise " + (engine ?: "the default engine") + ": " + status)
                return run
            }
            tts.setLanguage(Locale.US)
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) { run.started = true; run.startMs = System.currentTimeMillis() - run.callAt }
                override fun onDone(utteranceId: String?) { run.done = true; ended.countDown() }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) { run.errorCode = -1; ended.countDown() }
                override fun onError(utteranceId: String?, errorCode: Int) { run.errorCode = errorCode; ended.countDown() }
                override fun onStop(utteranceId: String?, interrupted: Boolean) { run.stopped = true; ended.countDown() }
            })
            run.callAt = System.currentTimeMillis()
            val queued = tts.synthesizeToFile(text, android.os.Bundle(), file, "client-" + (engine ?: "default"))
            if (queued != TextToSpeech.SUCCESS) {
                run.errorCode = -1001
                note("synthesizeToFile was refused at once: " + queued)
                return run
            }
            ended.await(waitSeconds, TimeUnit.SECONDS)
            run.elapsedMs = System.currentTimeMillis() - run.callAt
            if (run.done) run.fileBytes = if (file.exists()) file.length() else -1L
            return run
        } finally {
            try { tts.shutdown() } catch (_: Throwable) {}
        }
    }

    // A STOP THAT LANDS BETWEEN UTTERANCES, ON ONE CLIENT (2026-12-27). THE PATH THIS WAS BUILT TO ENTER IS GONE
    // (2026-12-30): the owner removed the drop rule whole - the counters, the boundary and the branch - so an utterance
    // that follows a stop is no longer classified at all. What this test still measures is the app's answer to a stop
    // followed by a second request on one client, and that answer changed with the removal: an utterance whose stop
    // arrived BEFORE it began now waits instead of being ended (see CODE_NOTES, the 76-of-2000 figure). EXPECT THIS
    // TEST TO NEED A DEVICE RE-BASELINE: it waits for the second request's answer, and that answer may no longer come.
    // ONE client, no sleep, no second bind, for the reason it always had: a new client's stop is delivered long before
    // the next utterance exists, so the shape would not be produced at all.
    // A PRECONDITION MAY WAIT AS LONG AS IT LIKES; AN ANSWER MAY NOT BE WAITED FOR LONGER THAN IT IS WORTH
    // (2026-12-27). The wait for the FIRST utterance to start sets up the question and measures nothing about the
    // app, so it is generous: api24 showed the app's own entry arriving at +30.0 s on a slow runner, and a bound
    // that has to beat the platform's dispatch is a race with a stopwatch. The wait for the SECOND request's answer
    // is the measurement and stays exactly where it was.
    private val PRELUDE_SECONDS = 180L

    private fun lateStopThenFile(tts: TextToSpeech, file: File, first: String, second: String, waitSeconds: Long,
                                 between: (() -> Unit)? = null): ClientRun {
        val run = ClientRun()
        val firstId = "late-stop-before"
        val secondId = "late-stop-file"
        val firstStarted = CountDownLatch(1)
        val firstEnded = CountDownLatch(1)
        val secondEnded = CountDownLatch(1)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                if (utteranceId == firstId) firstStarted.countDown() else if (utteranceId == secondId) {
                    run.started = true; run.startMs = System.currentTimeMillis() - run.callAt
                }
            }
            override fun onDone(utteranceId: String?) {
                if (utteranceId == firstId) firstEnded.countDown()
                else { run.done = true; secondEnded.countDown() }
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { onError(utteranceId, -1) }
            override fun onError(utteranceId: String?, errorCode: Int) {
                if (utteranceId == firstId) firstEnded.countDown()
                else { run.errorCode = errorCode; secondEnded.countDown() }
            }
            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                if (utteranceId == firstId) firstEnded.countDown()
                else { run.stopped = true; secondEnded.countDown() }
            }
        })
        tts.speak(first, TextToSpeech.QUEUE_FLUSH, null, firstId)
        // THE STOP IS ISSUED ONLY ONCE THE UTTERANCE HAS BEGUN. A stop before onStart would still leave the gap the
        // guard reads, but it would also leave open whether the app had an utterance to stop at all, and this test is
        // about the guard rather than about the platform's dispatch.
        if (!firstStarted.await(PRELUDE_SECONDS, TimeUnit.SECONDS)) {
            // THE HELPER MUST NOT ANSWER FOR THE TEST IT COULD NOT RUN (2026-12-27, run 52101598635). Returning a
            // ClientRun here left errorCode null and started false, which is character for character what a client
            // the app never answered looks like - so the assertion that reports "the client was told null
            // (file=absent, onStart=false)" could not tell an app that stayed silent from a test that never asked.
            // Seven levels red on that sentence, and the note below goes to the logcat under PIPER-EMULATOR, where
            // nobody was looking - it was grepped for in the instrument log first and read as absent on all twelve
            // levels, reds included, which is exactly what the app being silent would have looked like. The note
            // stays, and the failure now names the state it is in.
            note("the utterance this test stops never began, so no stop was issued and the late-stop path was not entered")
            org.junit.Assert.fail("the late-stop path was never entered: the utterance this test stops never " +
                "began within " + PRELUDE_SECONDS + " s, so no stop was issued and nothing has been asked about " +
                "the client's silence. This is the test's own premise failing, not the app's answer.")
            return run
        }
        tts.stop()
        firstEnded.await(waitSeconds, TimeUnit.SECONDS)
        // THE CALLER'S STEP BETWEEN THE STOP AND THE QUESTION (2026-12-27): t4e changes the routing here, so the
        // file request it then makes is for a language this app does not serve. t4d passes nothing.
        between?.invoke()
        run.callAt = System.currentTimeMillis()
        if (tts.synthesizeToFile(second, android.os.Bundle(), file, secondId) != TextToSpeech.SUCCESS) {
            run.errorCode = -1001
            note("synthesizeToFile was refused at once on the late-stop path")
            return run
        }
        secondEnded.await(waitSeconds, TimeUnit.SECONDS)
        run.elapsedMs = System.currentTimeMillis() - run.callAt
        if (run.done) run.fileBytes = if (file.exists()) file.length() else -1L
        return run
    }

    // POINT eng AT THE APP'S OWN VOICE, AND GIVE BACK THE WAY TO UNDO IT (2026-12-27). t4c does this inline and its
    // comments carry the reasons; this is the same sequence as one helper so the late-stop case can start from the
    // state it means. null means the state could not be made, and the caller fails on that rather than asking its
    // question against a tree that was never set up.
    private fun pointEngAtTheAppVoice(): (() -> Unit)? {
        val savedMode = EasyVoiceTtsService.modeInt
        EasyVoiceTtsService.modeInt = 4
        val rebuildsBefore = rebuildsLogged()
        PiperVoices.refreshInstalled(ctx)
        awaitRebuildAfter(rebuildsBefore)
        val row = InAppVoices.rows(ctx).firstOrNull { it.pkg == PiperVoices.ENGINE && it.locale.toString().isNotEmpty() }
        val english = synchronized(LangStore.languages) { LangStore.languages.filter { it.iso3 == "eng" } }
        if (row == null || english.isEmpty()) {
            EasyVoiceTtsService.modeInt = savedMode
            note("the app's own voice could not be pointed at eng: row=" + (row?.locale?.toString() ?: "none") +
                ", eng entries=" + english.size)
            return null
        }
        val saved = english.map { Triple(it.enginePkg, it.localeTag, it.variant) }
        val restore = {
            EasyVoiceTtsService.modeInt = savedMode
            for ((i, entry) in english.withIndex()) {
                val (pkg, tag, variant) = saved[i]
                entry.enginePkg = pkg; entry.localeTag = tag; entry.variant = variant
            }
            LangStore.persistLanguages(ctx)
            Unit
        }
        for (entry in english) {
            entry.enginePkg = PiperVoices.ENGINE
            entry.localeTag = row.locale.toString()
            entry.variant = "*Default"
        }
        LangStore.write(ctx) {
            it[androidx.datastore.preferences.core.stringPreferencesKey("eng")] =
                PiperVoices.ENGINE + "#" + row.locale.toString()
            it[androidx.datastore.preferences.core.stringPreferencesKey("eng_variant")] = "*Default"
        }
        LangStore.persistLanguages(ctx)
        awaitListQuiet()
        val after = synchronized(LangStore.languages) { LangStore.languages.filter { it.iso3 == "eng" } }
        val survived = after.isNotEmpty() && after.all { it.enginePkg == PiperVoices.ENGINE }
        if (!survived) {
            restore()
            note("the assignment to the app's own voice did not survive the app's rebuild (now " +
                after.joinToString(",") { it.enginePkg.ifEmpty { "(none)" } } + ")")
            return null
        }
        return restore
    }

    // ONE ENGINE, ASKED ONE WAY (2026-12-27, t7). The file is in our own cache: TextToSpeech.synthesizeToFile opens
    // the file in THIS process and passes the descriptor to the engine, which is why an app-private directory works
    // and why the engine does not need to be able to see our storage.
    private fun engineAsk(engine: String, text: String, waitSeconds: Long, toFile: Boolean): ClientRun {
        val run = ClientRun()
        val file = File(ctx.cacheDir, "engine-ask.wav")
        if (file.exists()) file.delete()
        var status = TextToSpeech.ERROR
        val ready = CountDownLatch(1)
        val ended = CountDownLatch(1)
        val tts = TextToSpeech(ctx, { s -> status = s; ready.countDown() }, engine)
        try {
            if (!ready.await(60, TimeUnit.SECONDS) || status != TextToSpeech.SUCCESS) {
                run.errorCode = -1000
                note("the engine " + engine + " could not be initialised for the price measurement: " + status)
                return run
            }
            tts.setLanguage(Locale.US)
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) { run.started = true; run.startMs = System.currentTimeMillis() - run.callAt }
                override fun onDone(utteranceId: String?) { run.done = true; ended.countDown() }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) { run.errorCode = -1; ended.countDown() }
                override fun onError(utteranceId: String?, errorCode: Int) { run.errorCode = errorCode; ended.countDown() }
                override fun onStop(utteranceId: String?, interrupted: Boolean) { run.stopped = true; ended.countDown() }
            })
            run.callAt = System.currentTimeMillis()
            val queued = if (toFile) tts.synthesizeToFile(text, android.os.Bundle(), file, "ask-file")
                         else tts.speak(text, TextToSpeech.QUEUE_FLUSH, android.os.Bundle(), "ask-speak")
            if (queued != TextToSpeech.SUCCESS) {
                run.errorCode = -1001
                note("the engine " + engine + (if (toFile) " refused synthesizeToFile at once: " else " refused speak at once: ") + queued)
                return run
            }
            ended.await(waitSeconds, TimeUnit.SECONDS)
            run.elapsedMs = System.currentTimeMillis() - run.callAt
            if (toFile && run.done) run.fileBytes = if (file.exists()) file.length() else -1L
            return run
        } finally {
            try { tts.shutdown() } catch (_: Throwable) {}
            try { file.delete() } catch (_: Throwable) {}
        }
    }

    // WHAT IS ON DISK RIGHT NOW (2026-12-27, t8): the canonical WAV header's own fields, read from the first 44
    // bytes, and the rms of the samples that follow it. The two size fields are deliberately NOT read - AOSP patches
    // them at done(), which is the whole question - and nothing here trusts the file to be complete.
    private class Peek(val bytes: Long, val rate: Int, val channels: Int, val bits: Int, val rms: Double)

    private fun peek(file: File): Peek? {
        if (!file.isFile) return null
        val len = file.length()
        if (len <= 44) return null
        val cap = minOf(len, 44L + 2_000_000L).toInt()
        val buf = ByteArray(cap)
        var read = 0
        try {
            java.io.FileInputStream(file).use { input ->
                while (read < cap) {
                    val n = input.read(buf, read, cap - read)
                    if (n <= 0) break
                    read += n
                }
            }
        } catch (_: Throwable) { return null }
        if (read <= 44) return null
        fun le16(at: Int) = (buf[at].toInt() and 0xFF) or ((buf[at + 1].toInt() and 0xFF) shl 8)
        fun le32(at: Int) = le16(at) or (le16(at + 2) shl 16)
        if (String(buf, 0, 4, Charsets.US_ASCII) != "RIFF") return null
        if (String(buf, 8, 4, Charsets.US_ASCII) != "WAVE") return null
        if (String(buf, 12, 4, Charsets.US_ASCII) != "fmt ") return null
        val channels = le16(22)
        val rate = le32(24)
        val bits = le16(34)
        var sum = 0.0
        var count = 0
        var at = 44
        while (at + 1 < read) {
            val v = le16(at).let { if (it >= 0x8000) it - 0x10000 else it }
            sum += v.toDouble() * v
            count++
            at += 2
        }
        val rms = if (count == 0) 0.0 else Math.sqrt(sum / count)
        return Peek(len, rate, channels, bits, rms)
    }

    // THE APP'S OWN RECORD OF A REBUILD, AND ITS LIST'S OWN VERSION (2026-12-27, t4c). Both are the app's, not the
    // test's: the rebuild line is what LangStore writes when it rebuilds the language list from the scan, and
    // listVersion is what every write to an entry moves. Waiting on these instead of sleeping is the difference
    // between a test that knows when it is safe to edit the list and one with a longer fuse.
    private fun rebuildsLogged(): Int {
        val text = try { EasyVoiceLogger.shareFileOrNull()?.readText() } catch (_: Throwable) { null } ?: return 0
        return text.split("rebuild: voices").size - 1
    }

    private fun awaitRebuildAfter(before: Int, maxMs: Long = 30_000): Boolean {
        val deadline = System.currentTimeMillis() + maxMs
        while (System.currentTimeMillis() < deadline) {
            if (rebuildsLogged() > before) return true
            try { Thread.sleep(50) } catch (_: InterruptedException) { return false }
        }
        return false
    }

    private fun awaitListQuiet(maxMs: Long = 20_000, quietMs: Long = 300): Boolean {
        val deadline = System.currentTimeMillis() + maxMs
        var last = LangStore.listVersion.get()
        var since = System.currentTimeMillis()
        while (System.currentTimeMillis() < deadline) {
            try { Thread.sleep(25) } catch (_: InterruptedException) { return false }
            val now = LangStore.listVersion.get()
            if (now != last) { last = now; since = System.currentTimeMillis() }
            else if (System.currentTimeMillis() - since >= quietMs) return true
        }
        return false
    }

    @org.junit.After
    fun writeResult() {
        results.put("api", Build.VERSION.SDK_INT)
        results.put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
        val dir = ctx.getExternalFilesDir(null) ?: ctx.filesDir
        val out = File(dir, "piper-emulator-result.json")
        out.writeText(results.toString(2))
        // AND THE SAME JSON IN THE LOG, as one line, because a file is not always
        // reachable from outside: API 30's emulator gave up neither the external
        // copy nor the one inside the app in run 51124481086, so its row arrived
        // with no numbers while its tests had passed. logcat is always there.
        note("PIPER-RESULT " + results.toString())
        note("result written to ${out.absolutePath}: ${results.keys().asSequence().toList()}")
    }

    // ---- speaking -----------------------------------------------------------

    /** Returns (elapsed milliseconds, the error code the listener reported, 0 for none). */
    private fun speak(text: String, id: String, waitSeconds: Long): Pair<Long, Int> {
        val finished = CountDownLatch(1)
        val error = intArrayOf(0)
        val listener = object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) { finished.countDown() }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { error[0] = -1; finished.countDown() }
            override fun onError(utteranceId: String?, errorCode: Int) { error[0] = errorCode; finished.countDown() }
            override fun onStop(utteranceId: String?, interrupted: Boolean) { error[0] = -2; finished.countDown() }
        }
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val request = PiperEngine.Request(
            key = VOICE_KEY,
            text = text,
            rate = 1f,
            pitch = 1f,
            volume = 1f,
            attributes = attributes,
            order = ORDER.incrementAndGet(),
            id = id,
            listener = listener,
        )
        val started = System.currentTimeMillis()
        PiperEngine.speak(ctx, request)
        if (!finished.await(waitSeconds, TimeUnit.SECONDS)) {
            PiperEngine.stop(request.order)
            throw AssertionError("\"${text.take(24)}\" never reached onDone in $waitSeconds s")
        }
        return (System.currentTimeMillis() - started) to error[0]
    }

    // ---- the voice ----------------------------------------------------------

    // The app's own layout (PiperVoices.voiceDir): <key>/<key>.onnx, its config,
    // and voice.json -- the catalog entry, written last, which is what makes the
    // app see a voice as installed. The files are the voice's published ones.
    private fun installVoice(): File {
        val dir = PiperVoices.voiceDir(ctx, VOICE_KEY)
        dir.mkdirs()
        val model = PiperVoices.modelFile(ctx, VOICE_KEY)
        val config = PiperVoices.configFile(ctx, VOICE_KEY)
        if (!model.isFile || model.length() < 1_000_000) download("$VOICE_DIR/$VOICE_KEY.onnx", model)
        if (!config.isFile) download("$VOICE_DIR/$VOICE_KEY.onnx.json", config)
        val marker = File(dir, "voice.json")
        if (!marker.isFile) marker.writeText(voiceEntry())
        val bytes = model.length() + config.length()
        note("voice $VOICE_KEY installed: model ${model.length()} bytes, config ${config.length()} bytes")
        assertTrue("the voice model did not download (${model.length()} bytes)", model.length() > 1_000_000)
        assertTrue("the voice config did not download (${config.length()} bytes)", config.length() > 100)
        results.put("voice_bytes", bytes.toString())
        return model
    }

    // The catalog entry PiperVoices.parseEntry reads: key, language, files. The
    // same shape rhasspy's voices.json carries for this voice.
    private fun voiceEntry(): String = JSONObject()
        .put("key", VOICE_KEY)
        .put("name", "amy")
        .put("quality", "low")
        .put("num_speakers", 1)
        .put("language", JSONObject()
            .put("code", "en_US")
            .put("family", "en")
            .put("name_english", "English")
            .put("name_native", "English")
            .put("country_english", "United States"))
        .put("files", JSONObject()
            .put("$VOICE_DIR/$VOICE_KEY.onnx", JSONObject().put("size_bytes", -1))
            .put("$VOICE_DIR/$VOICE_KEY.onnx.json", JSONObject().put("size_bytes", -1)))
        .toString()

    // THREE TRIES, BECAUSE AN EMULATOR'S FIRST DNS ANSWER IS NOT RELIABLE. Run
    // 51117373895 lost API 34 to "Unable to resolve host huggingface.co" and that is
    // the runner's DNS, not the app: a retry a few seconds later answers. A real
    // failure -- a 404, a wrong size -- still fails all three times and says so.
    private fun download(path: String, dest: File) {
        var last: Throwable? = null
        for (attempt in 1..3) {
            try {
                downloadOnce(path, dest)
                return
            } catch (ex: Throwable) {
                last = ex
                note("download attempt $attempt for $path failed: ${ex.javaClass.simpleName}: ${ex.message}")
                if (attempt < 3) Thread.sleep(3000L * attempt)
            }
        }
        throw AssertionError("could not download $path after 3 attempts", last)
    }

    private fun downloadOnce(path: String, dest: File) {
        val url = URL(VOICE_BASE + path.split('/').joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8") })
        note("downloading $url")
        var conn = url.openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = true
        conn.connectTimeout = 30_000
        conn.readTimeout = 120_000
        try {
            var code = conn.responseCode
            var hop = 0
            while (code in 300..399 && hop < 5) {
                val next = conn.getHeaderField("Location") ?: break
                conn.disconnect()
                conn = (URL(next).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 30_000
                    readTimeout = 120_000
                }
                code = conn.responseCode
                hop++
            }
            assertEquals("HTTP $code for $url", 200, code)
            val part = File(dest.absolutePath + ".part")
            conn.inputStream.use { input -> part.outputStream().use { output -> input.copyTo(output) } }
            if (!part.renameTo(dest)) { part.copyTo(dest, overwrite = true); part.delete() }
        } finally {
            conn.disconnect()
        }
    }

    // ---- reading the client's audio -----------------------------------------

    private class Wav(val sampleRate: Int, val channels: Int, val bits: Int, val seconds: Double, val rms: Double)

    private fun readWav(file: File): Wav? {
        if (!file.isFile || file.length() < 44) return null
        val bytes = file.readBytes()
        if (String(bytes, 0, 4) != "RIFF" || String(bytes, 8, 4) != "WAVE") return null
        var pos = 12
        var sampleRate = 0
        var channels = 0
        var bits = 0
        var dataAt = -1
        var dataLen = 0
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4)
            val size = le32(bytes, pos + 4)
            val body = pos + 8
            when (id) {
                "fmt " -> {
                    channels = le16(bytes, body + 2)
                    sampleRate = le32(bytes, body + 4)
                    bits = le16(bytes, body + 14)
                }
                "data" -> {
                    dataAt = body
                    dataLen = minOf(size, bytes.size - body)
                }
            }
            if (size < 0) break
            pos = body + size + (size and 1)
        }
        if (dataAt < 0 || dataLen <= 0 || sampleRate <= 0 || channels <= 0) return null
        var sum = 0.0
        var count = 0
        if (bits == 16) {
            var i = dataAt
            while (i + 1 < dataAt + dataLen) {
                val sample = le16(bytes, i).toShort().toInt()
                sum += sample.toDouble() * sample
                count++
                i += 2
            }
        }
        val rms = if (count == 0) 0.0 else Math.sqrt(sum / count)
        val seconds = dataLen.toDouble() / (sampleRate * channels * (bits / 8).coerceAtLeast(1))
        return Wav(sampleRate, channels, bits, seconds, rms)
    }

    private fun le16(b: ByteArray, at: Int): Int =
        (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)

    private fun le32(b: ByteArray, at: Int): Int =
        (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8) or
            ((b[at + 2].toInt() and 0xFF) shl 16) or ((b[at + 3].toInt() and 0xFF) shl 24)

    private fun note(line: String) {
        android.util.Log.i(TAG, line)
        println("$TAG $line")
    }

    private companion object {
        const val TAG = "PIPER-EMULATOR"
        const val VOICE_KEY = "en_US-amy-low"
        const val VOICE_DIR = "en/en_US/amy/low"
        const val ESPEAK_VOICE = "en"
        const val VOICE_BASE = "https://huggingface.co/rhasspy/piper-voices/resolve/main/"
        val ORDER = java.util.concurrent.atomic.AtomicLong(1)
        // THE ONE COPY THE WHOLE CLASS SHARES (see the note at the top): JUnit4
        // builds a new instance per test, so this is what carries t1's and t2's
        // facts into the file t4's @After writes.
        val results = JSONObject()
        const val SHORT = "Settings. Battery 87 percent."
        const val LONG = "This is a longer English sentence, read by the Piper engine on this " +
            "Android version, with numbers like 1,250 and 3.5, and enough words that the sound " +
            "cannot be over in the same moment it started."
    }
                     }
