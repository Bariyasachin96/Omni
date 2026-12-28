package com.sachinbaria.easyvoice

import java.util.Locale
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json

// ==========================================================================
// The last scan is saved so a new process starts with it in memory (owner, 2026-11-19). CODE_NOTES, SCANMEMORY SLICE UN.
//
// The whole scan is saved, and a locale is rebuilt with Builder when well formed, else the constructor. CODE_NOTES, SCANMEMORY SLICE UO.
//
// Pure on purpose: tools/verify/scanmemory/run.sh round-trips it on the JVM. CODE_NOTES, SCANMEMORY SLICE UP.
object ScanMemory {
    // The format's version, at the root of the wire (see Wire). One build writes one version and
    // reads only that one, as the old decoder did.
    private const val VERSION = 1
    // The saved scan is kotlinx-serialization's now, and the format break is the accepted cost (2026-12-25). CODE_NOTES, SCANMEMORY SLICE UQ.
    @Serializable data class SavedVoice(val name: String, @Serializable(with = LocaleSerializer::class) val locale: Locale,
                                        val quality: Int, val latency: Int, val network: Boolean)
    @Serializable data class Group(val pkg: String, val engineName: String,
                                   @Serializable(with = LocaleSerializer::class) val locale: Locale,
                                   val variants: List<String>)
    // `defaults` holds each engine's own default voice name, keyed by defaultVoiceKey (2026-12-23). CODE_NOTES, SCANMEMORY SLICE UR.
    // `unread` and `bounds` are two facts the memory did not hold; neither is inferable from the voices. CODE_NOTES, SCANMEMORY SLICE US.
    // "v" is checked, not ignored: a text this build did not write decodes to null and never throws. CODE_NOTES, SCANMEMORY SLICE UT.
    @Serializable data class Saved(val engines: List<String>, val groups: List<Group>, val voices: Map<String, List<SavedVoice>>,
                     val defaults: Map<String, String> = emptyMap(),
                     val unread: List<String> = emptyList(),
                     val bounds: Map<String, Pair<String, String>> = emptyMap())

    // A FILE THIS BUILD DID NOT WRITE DECODES TO NULL AND NEVER THROWS, which is what the old
    // decoder did and what its caller relies on: the scan then starts from nothing, as before.
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    // THE VERSION IS AT THE ROOT, WHERE THE OLD FORMAT HAD IT, and it is CHECKED rather than
    // ignored: the harness's own assertion is that a text this build did not write decodes to null
    // and never throws. Without it a mutated or foreign file that still parses would come back as
    // a scan - an empty or wrong one - and be applied as if a scan had run. A wrapper rather than a
    // field on Saved, so Saved's own constructor stays the one every caller already uses.
    // NO DEFAULT ON "v": a text that does not carry it is not this build's, and the library then
    // fails the decode instead of filling the default in and handing back a scan.
    @Serializable private data class Wire(@SerialName("v") val v: Int, val saved: Saved)

    fun encode(saved: Saved): String = json.encodeToString(Wire.serializer(), Wire(VERSION, saved))

    fun decode(text: String): Saved? = try {
        val wire = json.decodeFromString(Wire.serializer(), text)
        if (wire.v != VERSION) null else wire.saved
    } catch (_: Exception) { null }

    // A LOCALE IS ITS FOUR PARTS (the same four the old encoder wrote): the library has no
    // serializer for Locale, and a well-formed four are rebuilt with Locale.Builder so a script
    // survives; anything Builder refuses - engines name locales like "hin"/"IND" - falls back to
    // the constructor, exactly as before.
    object LocaleSerializer : KSerializer<Locale> {
        private val parts = ListSerializer(String.serializer())
        override val descriptor: SerialDescriptor = SerialDescriptor("easyvoice.Locale", parts.descriptor)
        override fun serialize(encoder: Encoder, value: Locale) =
            encoder.encodeSerializableValue(parts, listOf(value.language, value.script, value.country, value.variant))
        override fun deserialize(decoder: Decoder): Locale {
            val p = decoder.decodeSerializableValue(parts)
            return localeFromParts(p[0], p[1], p[2], p[3])
        }
    }

    fun localeFromParts(language: String, script: String, country: String, variant: String): Locale =
        try {
            Locale.Builder().setLanguage(language).setScript(script).setRegion(country).setVariant(variant).build()
        } catch (_: Exception) {
            localeOf(language, country, variant)
        }
}
