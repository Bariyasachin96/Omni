package com.sachinbaria.easyvoice

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

// DO THE THREE QUALITY TIERS ACTUALLY SPEAK (2027-01-01).
//
// The catalogue offers the owner a choice of quality, and each choice is one file in a checkpoint folder:
// model.q4k.gguf (low), model.q8.gguf (medium), model.safetensors (high). Two things were true before this test and
// neither of them proved anything about sound: the library builds with the q4k entry (phonon-lib.yml says so), and
// the app does not crash when the library is missing (tools/verify/phononload). What nobody had asked is the only
// question that matters to him -- does a folder holding that one file produce audio.
//
// WHY 31m-en. It is the smallest model that publishes all three files (the 4.5m, 6.8m and 13.3m checkpoints have
// no model.q4k.gguf at all), it is open - Apache-2.0, no token, no gate - and its three files are 55.1 MB, 64.5 MB
// and 102.8 MB. The 40m family is the one the catalogue will actually offer, and it is gated on the Hub, so this
// test proves the tier mechanism on the model that can be fetched without a credential. A pass here says the tiers
// load and synthesise; it does not say the 40m files do, and it is not a claim about his phone.
//
// EACH TIER GETS ITS OWN FOLDER with config.json and tokenizer.json and exactly ONE weight file, because that is
// what makes the test mean something: if the q4k folder also held the q8 file, the loader would pick q8 and the
// test would pass with the tier it was not asked about.
//
// WHY IT RUNS ON AN EMULATOR AT ALL: CI's emulators are x86_64 and the shipping APK has no x86_64 library, so
// Phonon is absent there by design. app/src/emulatorX86 carries the same build for the emulator variant only
// (-PevEmulatorAbis), and tools/check/phonon-abis.sh proves it never reaches a published file.
@RunWith(AndroidJUnit4::class)
class PhononTierTest {

    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext

    private class Tier(val name: String, val file: String)

    @Test
    fun everyQualityTierLoadsAndSynthesises() {
        // NOT assumeTrue: this test exists to answer the tier question, and a device without the library would
        // otherwise pass by skipping. The job that runs it builds the emulator variant on purpose.
        assertTrue(
            "libptts_ffi.so is not in this APK for ${android.os.Build.SUPPORTED_ABIS.joinToString()} -- " +
                "build with -PevEmulatorAbis=x86_64 (app/src/emulatorX86)",
            PhononTTS.available(),
        )

        val root = File(ctx.filesDir, "phonon-tiers").apply { mkdirs() }
        for (tier in TIERS) {
            val dir = File(root, tier.name).apply { mkdirs() }
            download("config.json", File(dir, "config.json"))
            download("tokenizer.json", File(dir, "tokenizer.json"))
            download(tier.file, File(dir, tier.file))
            // The folder must hold ONE weight file. A stray file from an earlier attempt would make the loader pick
            // a tier this test did not ask for, and the assertion would pass about the wrong file.
            val weights = dir.listFiles().orEmpty().map { it.name }
                .filter { it.endsWith(".gguf") || it.endsWith(".safetensors") }
            assertEquals("${tier.name}: the folder must hold exactly one weight file, found $weights", 1, weights.size)

            // throw rather than assertTrue: assertTrue does not tell Kotlin the value is non-null, and a `!!` here
            // would report a NullPointerException where the useful sentence is which folder was refused.
            val model = PhononTTS.load(dir.absolutePath, "en")
                ?: throw AssertionError("${tier.name}: ptts_new refused ${dir.absolutePath}")
            var samples = 0L
            var frames = 0
            var peak = 0f
            try {
                val result = model.speak(SPOKEN) { pcm ->
                    frames++
                    samples += pcm.size
                    for (v in pcm) if (v > peak) peak = v
                    true
                }
                note("${tier.name}: ptts_speak returned frames=${result.frames} samples=${result.samples} " +
                    "ttfa=${result.ttfaMs}ms total=${result.totalMs}ms; callback got $frames frame(s), " +
                    "$samples sample(s), peak=$peak")
                assertTrue("${tier.name}: ptts_speak produced no samples", result.samples.longValue() > 0)
                assertTrue("${tier.name}: the callback received no audio", samples > 0)
                // NOT a silence test: a peak of exactly 0 would mean the model produced nothing audible, which is a
                // different failure from "no audio at all" and worth separating. Anything above 0 is not that.
                assertTrue("${tier.name}: every sample was 0 -- the model produced no audible signal", peak > 0f)
            } finally {
                model.close()
            }
        }
    }

    private fun note(message: String) {
        android.util.Log.i(TAG, message)
        println("PHONON-TIER $message")
    }

    // The same shape PiperSpeakTest uses: follow redirects by hand (the Hub answers 302 to its CDN), download to a
    // .part file and rename, and say which URL failed rather than "assertion failed".
    private fun download(name: String, dest: File) {
        if (dest.isFile && dest.length() > 0) {
            note("$name already here (${dest.length()} bytes)")
            return
        }
        val url = URL("$BASE/$name")
        note("downloading $url")
        var conn = url.openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = true
        conn.connectTimeout = 30_000
        conn.readTimeout = 180_000
        try {
            var code = conn.responseCode
            var hop = 0
            while (code in 300..399 && hop < 5) {
                val next = conn.getHeaderField("Location") ?: break
                conn.disconnect()
                conn = (URL(next).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 30_000
                    readTimeout = 180_000
                }
                code = conn.responseCode
                hop++
            }
            assertEquals("HTTP $code for $url", 200, code)
            val part = File(dest.absolutePath + ".part")
            conn.inputStream.use { input -> part.outputStream().use { output -> input.copyTo(output) } }
            if (!part.renameTo(dest)) { part.copyTo(dest, overwrite = true); part.delete() }
            note("$name: ${dest.length()} bytes")
        } finally {
            conn.disconnect()
        }
    }

    private companion object {
        const val TAG = "PhononTierTest"
        const val BASE = "https://huggingface.co/gradium/phonon-31m-en/resolve/main"
        const val SPOKEN = "The quick brown fox jumps over the lazy dog."

        // The three tiers as the catalogue names them, and the one file each is.
        val TIERS = listOf(
            Tier("low", "model.q4k.gguf"),
            Tier("medium", "model.q8.gguf"),
            Tier("high", "model.safetensors"),
        )
    }
}
