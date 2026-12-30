package com.sachinbaria.easyvoice

import android.content.Context
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

// THE ENGINE ON THE OLDEST ANDROID IT INSTALLS ON (2026-12-22).
//
// minSdk is 24 (Android 7.0) and 24 is the floor, not a preference: ONNX Runtime
// 1.32.0's aar, firebase-messaging 26.0.3 and androidx.core 1.20.0 all declare
// minSdkVersion 24, so the manifest merger would refuse anything lower (read out
// of each artifact's own AndroidManifest.xml; docs/android-floor.md has the
// table). What was never done is RUNNING the engine there. Every emulator job in
// build.yml is API 34 x86_64, and the APK ships armeabi-v7a and arm64-v8a only,
// so those jobs never load libeasyvoice.so or libeasyvoicepiper.so at all: a
// native library, an eSpeak table or an ONNX Runtime call that only works on
// Android 12 would ship green and leave an Android 7 phone silent.
//
// This test is the proof, on the API level the app actually promises:
//
//   theDetectorLoadsAndRuns        the CLD2 core library, through its real JNI
//                                  entry points, on a mixed English/Hindi span
//   thePiperBridgeLoads            the eSpeak NG bridge library and its JNI
//   aPiperVoiceDownloadsAndSpeaks  the whole engine: a real voice from the
//                                  catalogue, eSpeak NG phonemes, ONNX Runtime
//                                  inference, and the sound player, ending in
//                                  onDone rather than onError
//
// It runs in .github/workflows/piper-compat.yml on an API 24 emulator with the
// x86_64 ABI added to the debug build (-PevEmulatorAbis), which is the only way
// to execute these libraries on that API level in CI: an arm64 API 24 image
// would have to be fully emulated and would take longer than the whole build.
@RunWith(AndroidJUnit4::class)
class EngineCompatTest {

    private val ctx: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    // The catalogue's smallest English voice, 63,104,526 bytes: the same one a
    // phone downloads, so the test speaks with the real model and the real
    // eSpeak NG data rather than a fixture.
    private val voiceKey = "en_US-amy-low"

    @Test
    fun theDetectorLoadsAndRuns() {
        // THE CORE'S SETTERS ARE GONE FROM THE SERVICE (2026-12-28), so what loads the library here changed - not
        // what this test proves. It used to call EasyVoiceTtsService.setReadingSettings, setIsoMap and
        // setLanguageHints first: touching those statics ran EasyVoiceTtsService's <clinit>, which is what calls
        // System.loadLibrary("easyvoice"), and the calls themselves proved the core still took 7 codes and 10
        // values. Both of those go with the declarations; there is no service setter left to prove anything about.
        //
        // The library still loads inside this test, and it is loaded here by name: nativeRewarmTables, which
        // used to touch the companion and run its <clinit>, went with the core on 2026-12-28, so the load is
        // asked for directly. A missing or broken .so still fails here, on the API level this test promises.
        // And what the detector reads now is EngineSettings - the port's own state - so the settings are
        // published there and nowhere else. The assertions below are unchanged.
        EngineSettings.setReadingSettings(
            arrayOf("en", "hi", "mix", "en", "en", "en", "en"),
            intArrayOf(0, 0, 0, 1, 1, 3, 1, 0, 1, 0))
        EngineSettings.setIsoMap(arrayOf("en", "hi"), arrayOf("eng", "hin"))
        EngineSettings.setLanguageHints(arrayOf("eng", "hin"))

        val records = PortDirect.records("Hello world. यह हिंदी है।")
        assertNotNull("the detector answered nothing at all", records)
        val fields = records
        assertTrue("the detector returned no chunk fields", fields.size > 5)
        assertTrue("the detector did not carry the text through: " + fields.joinToString("|"),
            fields.any { it.contains("Hello") })

        // And the library the detector was built out of is the one on the phone: loading it by name is the other
        // half of "the library works here", and it is the load the rewarm call used to force.
        System.loadLibrary("easyvoice")
    }

    @Test
    fun thePiperBridgeLoads() {
        // PiperNative's init loads libeasyvoicepiper.so (eSpeak NG, statically
        // linked, plus the bridge). Before espeakInit there is no data directory
        // and phonemes answer null -- what this proves is that the library loaded
        // and that its JNI entry point resolved on this API level, which is the
        // one thing that cannot be checked from a build log.
        assertNull(PiperNative.espeakPhonemes("compatibility".toByteArray(Charsets.UTF_8)))
    }

    @Test
    fun aPiperVoiceDownloadsAndSpeaks() {
        if (!PiperVoices.isInstalled(ctx, voiceKey)) {
            PiperVoices.loadCatalog(ctx)
            awaitTrue("the voice list") {
                PiperVoices.catalogFailed.value ||
                    PiperVoices.catalog.value?.any { it.key == voiceKey } == true
            }
            assertTrue("the voice list could not be read", PiperVoices.catalogFailed.value.not())
            val voice = PiperVoices.catalog.value?.first { it.key == voiceKey }
            assertNotNull("the catalogue does not list $voiceKey", voice)

            // THE RUNNER'S NETWORK, SAID OUT LOUD BEFORE ANYTHING WAITS (2026-12-29, run 52520385032). That run
            // failed here with "timed out waiting for the voice download (no state recorded)", and the message
            // described the wrong thing: PiperVoices.download() returns BEFORE any download state exists when the
            // voice is bigger than its metered threshold and the active network is metered, because the app asks the
            // user first. Nothing in the log said whether this runner's emulator was metered, so the only reading of
            // the failure was a guess between "the download never started" and "the app is waiting for a person".
            // Both facts are printed now, so the next red answers that itself.
            val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java)
            val caps = cm?.let { it.getNetworkCapabilities(it.activeNetwork) }
            val notMetered = caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            println("EVNET: active network capabilities=$caps notMetered=$notMetered")
            // A DOWNLOAD THAT FAILS MUST SAY WHY. Run 51101002444 failed here with
            // "string id 2131493114", which is a resource id and nothing a person
            // can act on; the app already records the reason, so name it. A network
            // failure is retried once -- an emulator that has just booted can lose
            // the first connection it makes -- and every other reason fails at once,
            // because it is a fact about the device, not a hiccup.
            var attempt = 0
            while (true) {
                PiperVoices.download(ctx, voice!!)
                // THE ASK IS NOT A STALL. When the app has asked whether to spend mobile data, this answers it the
                // way a person answers it - the test's subject is the engine speaking, not the question - and says so
                // in the log, because a download that only started because the test said yes is a different fact
                // about the device than one that started on its own.
                val waiting = PiperVoices.meteredWaiting.value
                if (waiting != null) {
                    // AN OBSERVER THAT IS NOT THIS SCREEN ASKS WHAT THE ASK IS DOING (2026-12-30). The screen reads
                    // meteredWaiting; everything else in the app reads downloadStates, and there a voice waiting for an
                    // answer and a voice nobody started were the same fact - nothing was recorded. This is the
                    // assertion the 29 Dec red could not make: it failed with "no state recorded" twenty minutes later.
                    assertEquals("a metered ask is not on the download record, so nothing outside the voice screen can see it",
                        PiperVoices.DOWNLOAD_METERED_ASKED, PiperVoices.downloadStates.value[waiting.key])
                    println("EVNET: the app asked before downloading ${waiting.key} (metered network); answering yes")
                    PiperVoices.downloadAnyway(ctx)
                }
                val reason = awaitDownload(timeoutMs = 20 * 60 * 1000)
                if (reason == null) break
                if (reason != "network" || attempt >= 1) throw AssertionError("the voice download failed: $reason")
                attempt++
                Thread.sleep(5000)
            }
        }
        assertTrue("$voiceKey is not installed", PiperVoices.isInstalled(ctx, voiceKey))

        val done = CountDownLatch(1)
        val error = AtomicInteger(-1)
        val listener = object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) { done.countDown() }
            // THE BASE CLASS MAKES US IMPLEMENT THIS ONE, AND THE PLATFORM CALLS THE TWO-ARG FORM since
            // API 21. @Suppress says exactly that; @Deprecated would say "do not call this", which is true
            // of the platform's method and false of ours (owner via main, 2026-12-23).
            @Suppress("OVERRIDE_DEPRECATION")
            override fun onError(utteranceId: String?) { error.set(TextToSpeech.ERROR); done.countDown() }
            override fun onError(utteranceId: String?, errorCode: Int) { error.set(errorCode); done.countDown() }
        }
        val request = PiperEngine.Request(
            voiceKey,
            "Easy Voice speaks on Android 7.",
            1f,
            1f,
            1f,
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
            1L,
            "compat-1",
            listener)
        PiperEngine.speak(ctx, request)
        assertTrue("Piper did not finish the sentence in five minutes", done.await(5, TimeUnit.MINUTES))
        assertEquals("Piper reported an error instead of speaking", -1, error.get())
        PiperEngine.release(1L)
    }

    // null when the voice is installed, else the app's own reason for the failure.
    private fun awaitDownload(timeoutMs: Long): String? {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            // THE SENTENCE AND THE HALF (2026-12-24): "eSpeak NG's data could not be set
            // up" is one sentence for six different failures, and PiperVoices records which
            // one beside it (PiperEngine.SetupFailure). Without it this test reports the
            // sentence and leaves the reader to guess between the network and the app.
            PiperVoices.failures.value[voiceKey]?.let { id ->
                val half = PiperVoices.setupFailures.value[voiceKey]
                return if (half != null) reason(id) + " (" + half + ")" else reason(id)
            }
            if (PiperVoices.isInstalled(ctx, voiceKey)) return null
            Thread.sleep(250)
        }
        // WHY IT TIMED OUT, NOT JUST THAT IT DID (2026-12-24, run 51619355590). On API 24 this line was the only
        // witness to a download that ended with neither outcome, and it said nothing a reader could act on. The
        // download path now records the state it is in; the last one it wrote is what this says. WATCHING means the
        // downloader never called us at all; TERMINAL_STATUS means a completion arrived and its row said it ended
        // unsuccessfully; QUERY_EMPTY means the downloader had no row for our ids; no state at all means the path
        // never got as far as listening.
        val state = PiperVoices.downloadStates.value[voiceKey]
        // AND THE ASK IS NAMED IN THE MESSAGE TOO (2026-12-29): "no state recorded" is true of a download the app is
        // waiting to be allowed to start, and that is not the same defect as one that never got as far as listening.
        val asking = PiperVoices.meteredWaiting.value
        throw AssertionError("timed out waiting for the voice download" +
            (if (state != null) " (last state: $state)" else " (no state recorded)") +
            (if (asking != null) " (the app is waiting for an answer about mobile data for ${asking.key})" else ""))
    }

    // PiperVoices' failures are string resources (its screens show them); a test
    // needs the words.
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
