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

// WHICH MODEL DOES A CATALOGUE VOICE BELONG TO (2027-01-01).
//
// The question is a licence question with an engineering answer. gradium/phonon-voices publishes 165 voices in one
// Apache-2.0 repository, and its README says the Italian, Arabic, Hindi, Swedish, Korean, Polish, Dutch, Finnish,
// Norwegian and Japanese voices are for "the Phonon 40m model of their language" while "the others" are for
// "Phonon S (31M)". Only phonon-31m-en is published as a 31M checkpoint - there is no 31m-fr, 31m-de, 31m-es or
// 31m-pt - so a README sentence is not enough to say whether French, German, Spanish and Portuguese voices (65 of
// the 165) can ship on an Apache-2.0 model or whether their only model is the CC BY-NC 4.0 40m family.
//
// ptts.h answers it: "Add the voice file at path ... as name. A file made for another model is refused." So the
// library itself knows which model a voice file was made for, and this test asks it, on 31m-en, for one English
// voice and one French one.
//
// WHAT IT ASSERTS. Both voices: the English one must be added AND speak, and the French one must be accepted. That
// was a probe first - run 53044623807 printed "fr-fr ACCEPTED on 31m-en", which is the answer the licence question
// needed - and it is an assertion now so that a library or checkpoint change that re-locks voices to one model size
// is caught here rather than discovered when 65 voices stop installing.
//
// WHAT ACCEPTANCE DOES NOT MEAN: that a French voice speaks good French on an English model. The library takes any
// voice that fits the shape, whatever the language of the checkpoint; whether the result sounds right in that
// language is a listening judgement and not something this test can make.
@RunWith(AndroidJUnit4::class)
class PhononVoiceTest {

    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun anEnglishCatalogueVoiceRunsOn31mAndAFrenchOneIsAsked() {
        assertTrue(
            "libptts_ffi.so is not in this APK for ${android.os.Build.SUPPORTED_ABIS.joinToString()} -- " +
                "build with -PevEmulatorAbis=x86_64 (app/src/emulatorX86)",
            PhononTTS.available(),
        )

        val dir = File(ctx.filesDir, "phonon-voices-31m").apply { mkdirs() }
        download("$MODEL/config.json", File(dir, "config.json"))
        download("$MODEL/tokenizer.json", File(dir, "tokenizer.json"))
        download("$MODEL/model.q8.gguf", File(dir, "model.q8.gguf"))

        val voices = File(ctx.filesDir, "phonon-voices-files").apply { mkdirs() }
        val english = File(voices, ENGLISH_ID + ".safetensors")
        download("$VOICES/$ENGLISH_ID.safetensors", english)
        val french = File(voices, FRENCH_ID + ".safetensors")
        download("$VOICES/$FRENCH_ID.safetensors", french)

        val model = PhononTTS.load(dir.absolutePath, "en")
            ?: throw AssertionError("ptts_new refused ${dir.absolutePath}")
        try {
            note("before any add: voices=${model.voices}")

            // THE ONE THAT MUST WORK, because 42 of the 165 voices depend on it.
            model.addVoice(ENGLISH_NAME, english.absolutePath)
            note("added $ENGLISH_NAME; voices=${model.voices}")
            assertTrue("$ENGLISH_NAME was not listed after addVoice", ENGLISH_NAME in model.voices)
            model.setVoice(ENGLISH_NAME)
            var samples = 0L
            var peak = 0f
            val result = model.speak(SPOKEN) { pcm ->
                samples += pcm.size
                for (v in pcm) if (v > peak) peak = v
                true
            }
            note("$ENGLISH_NAME: frames=${result.frames} samples=${result.samples} peak=$peak")
            assertTrue("$ENGLISH_NAME produced no samples", result.samples.toLong() > 0)
            assertTrue("$ENGLISH_NAME produced only zeroes", peak > 0f)

            // THE LICENCE QUESTION, ANSWERED BY THE LIBRARY: a voice file is not locked to one model size, so the 65
            // French, German, Spanish and Portuguese voices can run on the Apache-2.0 checkpoint instead of the
            // CC BY-NC 4.0 40m family. If this ever refuses, that answer changes and so does what may ship.
            try {
                model.addVoice(FRENCH_NAME, french.absolutePath)
                note("fr-fr ACCEPTED on 31m-en: voices are not locked to one model size")
            } catch (e: IllegalStateException) {
                throw AssertionError("a French catalogue voice was refused by 31m-en: ${e.message}", e)
            }
        } finally {
            model.close()
        }
    }

    private fun note(message: String) {
        android.util.Log.i(TAG, message)
        println("VOICE-PROBE $message")
    }

    private fun download(url: String, dest: File) {
        if (dest.isFile && dest.length() > 0) return
        var conn = URL(url).openConnection() as HttpURLConnection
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
        } finally {
            conn.disconnect()
        }
    }

    private companion object {
        const val TAG = "PhononVoiceTest"
        const val MODEL = "https://huggingface.co/gradium/phonon-31m-en/resolve/main"
        const val VOICES = "https://huggingface.co/gradium/phonon-voices/resolve/main/voices"

        // From gradium/phonon-voices' own voices.jsonl: the first en-us and the first fr-fr entry in it.
        const val ENGLISH_ID = "NbpkqMVS3CJeq2j8"
        const val ENGLISH_NAME = "Zoey"
        const val FRENCH_ID = "FXxJ9mANRq6BCTX5"
        const val FRENCH_NAME = "Noémie"

        const val SPOKEN = "The quick brown fox jumps over the lazy dog."
    }
}
