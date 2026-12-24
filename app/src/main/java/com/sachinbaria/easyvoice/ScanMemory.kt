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
//  THE LAST SCAN, SAVED SO A NEW PROCESS STARTS WITH IT IN MEMORY
//  (owner, 2026-11-19: "Ram mein le jaane layak ... application ko aur fast")
//
//  After the system cleared the app from memory, the first open showed the
//  scanning page until the one scan had read every engine again, and the first
//  switch to a named voice on each engine fetched that engine's whole voice
//  list across a binder (Google's is hundreds of voices). Both answers were
//  already known -- the last scan had them -- but they lived only in the memory
//  that was cleared: voice_N keeps an engine and a locale, not the voice names
//  under it.
//
//  So the scan's result is saved whole: the engines in their order, the voice
//  rows the screens list (each with the names of its voices), and every voice
//  each engine listed with what TextToSpeech.setVoice uses of it -- read in
//  AOSP: it sends the voice's NAME and puts the ISO3 parts of its LOCALE in the
//  client's params; quality, latency and the network flag are kept as the
//  engine gave them. JSON through kotlinx-serialization (2026-12-25; it was
//  org.json, which Android carries, until the format stopped being hand-written
//  and started being the classes). A locale is kept as its four parts and rebuilt
//  with Locale.Builder when they are well formed (a script survives), else with
//  the constructor -- engines name locales like "hin"/"IND", which Builder
//  refuses.
//
//  Pure on purpose: tools/verify/scanmemory/run.sh round-trips it on the JVM.
// ==========================================================================
object ScanMemory {
    // The format's version, at the root of the wire (see Wire). One build writes one version and
    // reads only that one, as the old decoder did.
    private const val VERSION = 1
    // THE SAVED SCAN IS THE LIBRARY'S NOW (2026-12-25). It was ~90 lines of org.json: a
    // positional array per row, written and read back by hand, with a "v" the reader checked.
    // kotlinx-serialization writes the same data with the field names in the JSON and reads it
    // back into these classes; the only thing still ours is a Locale, which the library has no
    // serializer for and which was already kept as its four parts.
    //
    // THE FORMAT CHANGES WITH THIS, AND THAT IS THE ACCEPTED COST: an older file does not decode
    // (this build answers null, exactly as it did for anything it did not write), so every
    // installed phone rescans once on the first start after the update - a slower first open, and
    // the engine's default voice until the scan lands. A downgrade does the same in the other
    // direction. The scan is a cache; nothing the user chose lives in it.
    @Serializable data class SavedVoice(val name: String, @Serializable(with = LocaleSerializer::class) val locale: Locale,
                                        val quality: Int, val latency: Int, val network: Boolean)
    @Serializable data class Group(val pkg: String, val engineName: String,
                                   @Serializable(with = LocaleSerializer::class) val locale: Locale,
                                   val variants: List<String>)
    // defaults: the engine's OWN default voice name for one language, as setLanguage answered it,
    // keyed by EngineFinder.defaultVoiceKey(pkg, locale). Saved beside the voices because it is the
    // same kind of thing - what an engine told us - and because a new process must not have to ask
    // again for a name it already has (EasyVoiceTtsService, 2026-12-23).
    // unread: the engines this scan LISTED but could not read. Not inferable from
    // voices, because an unread engine keeps the voices it had, so "has voices"
    // and "was read this time" are different facts and the memory only held the
    // first. bounds: the engine the platform actually bound us to when it refused
    // the one we asked for, per engine, with the reason - the identity the log
    // used to be the only record of (owner, 2026-12-24, logging removed).
    // "v" IS CHECKED, NOT IGNORED (2026-12-25): the harness's own assertion is that a text this
    // build did not write decodes to null and never throws. Without the version a mutated or
    // foreign file that still parses structurally would come back as a scan - an empty or wrong
    // one - and be applied as if a scan had run. It is the one field the old format had and it
    // stays, with encodeDefaults so it is always written.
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
