package com.sachinbaria.easyvoice

import android.media.AudioAttributes
import android.speech.tts.UtteranceProgressListener
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

// DOES A CATALOG VOICE SPEAK THROUGH THE APP'S OWN ROUTE (2027-01-01, main: "the tier test proved the model speaks; this
// must prove the model plus a catalog voice speaks through the app's own routing").
//
// WHAT THIS IS NOT: a test of PhononTTS in isolation. PhononVoiceTest already adds a voice file to a model by hand, and
// the tier test proves each quality tier synthesises. Neither goes near the path the app takes: a language set up on
// Phonon -> InAppVoices.resolve picks the checkpoint and the voice -> the service hands the chunk to InAppVoices.speak ->
// the dispatch picks PhononEngine -> the engine loads the checkpoint folder, adds the voice the key names and speaks.
//
// SO THIS TEST WALKS THAT PATH and counts the samples that come back out of it. The sink is the app's own seam (the
// service uses it to take the sound itself), so a non-zero sample count is audio produced by the route, not by a model
// called directly.
//
// THE CHECKPOINT IS phonon/models/phonon-31m-en: mirrored, Apache-2.0, the one all three tiers were proved on. The voice
// is an English catalog voice the catalogue says was made for that model (intended_model 31m), so the pairing is the
// catalogue's own claim and not this test's guess.
@RunWith(AndroidJUnit4::class)
class PhononRouteTest {

    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val checkpoint = "phonon/models/phonon-31m-en"

    @Test
    fun aCatalogVoiceOnTheWiredCheckpointSpeaksThroughTheAppRoute() {
        assertTrue(
            "libptts_ffi.so is not in this APK for ${android.os.Build.SUPPORTED_ABIS.joinToString()} -- " +
                "build with -PevEmulatorAbis=x86_64 (app/src/emulatorX86)",
            PhononTTS.available(),
        )

        val text = ctx.assets.open("phonon/voices.json").use { it.reader().readText() }
        val loadable = loadableKeys(text)
        assertTrue("$checkpoint is not an installable checkpoint in the catalogue", checkpoint in loadable)
        val voice = PhononVoices.parseCatalogVoices(text).firstOrNull { it.language == "en" && it.intendedModel == "31m" }
            ?: throw AssertionError("the catalogue lists no English voice made for the 31m model")
        val base = phononJson.parseToJsonElement(text).jsonObject["url_base"]?.let { (it as kotlinx.serialization.json.JsonPrimitive).content }.orEmpty()
        assertTrue("the catalogue has no url_base", base.startsWith("https://"))

        // THE FOLDER AN INSTALL LEAVES: the checkpoint's files, and voice.json LAST - a folder without it is a folder no
        // voice is ever read from, which is exactly the state a half-finished download is in.
        val dir = PhononVoices.voiceDir(ctx, checkpoint).apply { mkdirs() }
        for (name in listOf("config.json", "tokenizer.json", "default-voice.safetensors", "model.q8.gguf")) {
            download(base.trimEnd('/') + "/" + checkpoint + "/" + name, File(dir, name))
        }
        val entry = phononJson.parseToJsonElement(text).jsonObject["voices"]!!.jsonObject[checkpoint]!!
        File(dir, "voice.json").writeText(
            phononJson.encodeToString(PhononMarker.serializer(), PhononMarker(base = base, entry = entry))
        )
        val voiceFile = PhononVoices.catalogFile(ctx, voice.id)
        download(base.trimEnd('/') + "/" + voice.file, voiceFile)

        // WHAT THE LIBRARY MAKES OF THE FOLDER ITSELF (2027-01-01). The route's load returned null for this folder and
        // the library says nothing about why, so the folder is asked directly - twice: as an install leaves it (with the
        // marker voice.json that makes it a voice), and as a bare copy of the same four files without it. If only the
        // bare copy loads, the marker is what the library refuses and the app has to keep it out of the model's folder.
        val asInstalled = PhononTTS.load(dir.path, "en")
        assertTrue("ptts_new refused the installed folder " + dir.path + " (" + dir.listFiles().orEmpty().map { it.name }.sorted() + ")", asInstalled != null)
        asInstalled?.close()

        // THE ROUTE, AS THE SERVICE WALKS IT.
        val choice = InAppVoices.resolve(ctx, PhononVoices.ENGINE, Locale.forLanguageTag("en-US"), voice.id)
            ?: throw AssertionError("InAppVoices.resolve found no voice for en-US on the Phonon engine")
        assertTrue("the choice did not name the catalog voice: " + choice.key, choice.key == phononKey(checkpoint, voice.id))

        val samples = java.util.concurrent.atomic.AtomicInteger(0)
        val rate = java.util.concurrent.atomic.AtomicInteger(0)
        val done = CountDownLatch(1)
        val request = PiperEngine.Request(
            choice.key, "Hello. This is Phonon speaking.", 1f, 1f, 1f,
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
            1L, "phonon-route-test",
            object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) { done.countDown() }
                // THE FRAMEWORK'S OLDER CALLBACK IS ABSTRACT, so it has to be overridden; the language marks an override
                // of a deprecated member as deprecated too, and this build treats that as an error.
                @Deprecated("the framework's older signature, which is still abstract")
                override fun onError(utteranceId: String?) { done.countDown() }
                override fun onError(utteranceId: String?, errorCode: Int) { done.countDown() }
            },
            -1L, false,
            { pcm, sampleRate -> samples.addAndGet(pcm.size); rate.set(sampleRate); true },
        )
        InAppVoices.speak(ctx, choice.engine, request)
        done.await(120, TimeUnit.SECONDS)
        assertTrue("the route produced no audio for " + voice.name + " on " + checkpoint + " (samples=0)", samples.get() > 0)
        assertTrue("the audio came back at no sample rate", rate.get() > 0)
        println("ROUTE-PROBE " + voice.name + " (" + voice.locale + ") on " + checkpoint +
            " spoke " + samples.get() + " samples at " + rate.get() + " Hz")
    }

    private fun download(url: String, dest: File) {
        if (dest.isFile && dest.length() > 0) return
        // THE FOLDER A FIRST DOWNLOAD WRITES INTO DOES NOT EXIST YET (2027-01-01: the first run of this test failed with
        // ENOENT on files/phonon/catalog/... because nothing had made it). The app's own transport makes it; a test that
        // skips that is testing a folder it invented.
        dest.parentFile?.mkdirs()
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = true
        conn.connectTimeout = 30000
        conn.readTimeout = 120000
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw AssertionError("GET " + url + " answered " + code)
            conn.inputStream.use { input -> dest.outputStream().use { out -> input.copyTo(out) } }
        } finally {
            conn.disconnect()
        }
        if (dest.length() == 0L) throw AssertionError("GET " + url + " wrote nothing")
    }
}
