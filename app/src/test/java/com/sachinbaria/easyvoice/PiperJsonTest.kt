package com.sachinbaria.easyvoice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

// WHAT A MALFORMED-ISH CONFIG DOES NOW, PINNED (2026-12-28).
//
// org.json answered optInt/optDouble/optString with the default when a value was
// there but of the wrong type, so a voice whose config wrote "num_speakers": "1"
// or "noise_scale": "0.667" spoke. kotlinx.serialization throws on the same input
// and the callers skip the voice - a voice that silently stops existing, which is
// the failure shape this app has spent weeks on. PiperJson coerces exactly the
// fields org.json coerced and stays strict where it was strict; these cases pin
// both halves so a later change to the reader has to say so out loud.

class PiperJsonTest {

    private val minimal = """{"audio":{"sample_rate":22050}}"""

    @Test
    fun aQuotedNumberInAnOptionalFieldStillParses() {
        val config = piperConfig(
            """{"audio":{"sample_rate":22050},"num_speakers":"3","hop_length":"512","default_speaker_id":"2"}""",
        )
        assertEquals(3, config.numSpeakers)
        assertEquals(512, config.hopLength)
        assertEquals(2L, config.defaultSpeakerId)
    }

    @Test
    fun aQuotedNumberInTheInferenceBlockStillParses() {
        val config = piperConfig(
            """{"audio":{"sample_rate":22050},"inference":{"noise_scale":"0.5","length_scale":"1.25","noise_w":"0.9"}}""",
        )
        val inference = config.inference!!
        assertEquals(0.5, inference.noiseScale, 1e-9)
        assertEquals(1.25, inference.lengthScale, 1e-9)
        assertEquals(0.9, inference.noiseW, 1e-9)
    }

    @Test
    fun aNumberWhereAStringBelongsStillParses() {
        val config = piperConfig("""{"audio":{"sample_rate":22050},"phoneme_type":7}""")
        assertEquals("7", config.phonemeType)
    }

    @Test
    fun theRequiredSampleRateIsStillRefused() {
        assertThrows(Exception::class.java) { piperConfig("""{"num_speakers":1}""") }
    }

    @Test
    fun aValueThatIsNeitherANumberNorAStringIsStillRefused() {
        // org.json's optInt answered the default here too, but an object where a
        // scalar belongs is not a config we should guess at.
        assertThrows(Exception::class.java) {
            piperConfig("""{"audio":{"sample_rate":22050},"num_speakers":{"n":1}}""")
        }
    }

    @Test
    fun anOrdinaryConfigIsUnchanged() {
        val config = piperConfig(minimal)
        assertEquals(22050, config.audio.sampleRate)
        assertEquals(1, config.numSpeakers)
        assertEquals(256, config.hopLength)
        assertNull(config.phonemeType)
    }

    @Test
    fun aQuotedSizeInACatalogueEntryStillParses() {
        val entry = piperEntry(
            """{"language":{"code":"en_US"},"files":{"a.onnx":{"size_bytes":"12345","sha256_digest":"ab"}}}""",
        )
        assertEquals(12345L, entry.files["a.onnx"]!!.sizeBytes)
        assertEquals("en_US", entry.language.code)
    }

    @Test
    fun aCatalogueEntryWithoutItsLanguageIsStillRefused() {
        assertThrows(Exception::class.java) { piperEntry("""{"files":{}}""") }
    }
}
