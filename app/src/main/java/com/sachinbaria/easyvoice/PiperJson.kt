package com.sachinbaria.easyvoice

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// ==========================================================================
//  THE PIPER JSON, READ BY A LIBRARY (2026-12-28).
//
//  Three files of JSON cross this app's path and all three were read and written
//  with org.json by hand: a voice's own config (the .onnx.json beside its model),
//  the catalogue asset (piper/voices.json, 228 entries), and the two small files
//  this app writes itself - voice.json, the installed marker, and split.json, the
//  checked split. kotlinx-serialization is already applied to :app and
//  ScanMemory was moved onto it for exactly this reason on 2026-12-25; these are
//  the classes that move was made for.
//
//  WHAT THE LIBRARY DOES NOT DECIDE, AND WHAT STAYS OURS:
//
//  - ignoreUnknownKeys: a Piper config carries many keys this app never reads
//    (dataset, model_type, audio's other fields). org.json ignored them by never
//    asking; the classes ignore them by name.
//  - coerceInputValues: an explicit null still means "the default", which is what
//    optInt(key, default) answered and what phonemeType tested with isNull. It is
//    the only reason this Json differs from ScanMemory's.
//  - A REQUIRED FIELD STAYS REQUIRED. audio.sample_rate, language.code and files
//    were getJSONObject / getInt, which threw, and that voice was skipped. They
//    carry no default here, so a malformed file still fails that voice instead of
//    being spoken at a made-up sample rate.
//  - ONE BAD CATALOGUE ENTRY DOES NOT TAKE THE REST. parseCatalog decodes the root
//    as a map of JsonElements and then each entry on its own, which is the `?:` and
//    `continue` the org.json version had. A single decode of Map<String, Entry>
//    would turn one broken entry into no voices at all, and "no voices" is a screen
//    a blind user cannot get past.
//
//  THE TWO FILES THIS APP WRITES ARE REWRITTEN WITH THESE CLASSES, and that is the
//  accepted cost. A marker written by an older build still reads: every field it
//  carries is one of these, and the rest is ignored. A split.json written by an
//  older build reads too, and its own version field already decides whether the
//  split is used. Nothing the user chose lives in either file.
// ==========================================================================

// The two keys the catalogue carries for this app's own additions: the base a
// voice's files are fetched from, and the preview clip. They are ours, not
// Piper's, so they are named here, where the format is.
internal const val EASYVOICE_BASE_KEY = "easyvoice_base"
internal const val EASYVOICE_PREVIEW_KEY = "easyvoice_preview"

internal val piperJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    encodeDefaults = true
}

/** A voice's own config: the .onnx.json beside its model. Public: PiperVoices.phonemeType takes one. */
@Serializable
data class PiperConfigJson(
    val audio: Audio,
    @SerialName("num_speakers") val numSpeakers: Int = 1,
    val espeak: Espeak? = null,
    @SerialName("phoneme_type") val phonemeType: String? = null,
    val inference: Inference? = null,
    @SerialName("default_speaker_id") val defaultSpeakerId: Long = 0L,
    @SerialName("phoneme_id_map") val phonemeIdMap: Map<String, List<Int>> = emptyMap(),
    @SerialName("vowel_clusters") val vowelClusters: List<List<String>> = emptyList(),
    @SerialName("hop_length") val hopLength: Int = 256,
) {
    // No default: a config without a sample rate is not a voice, and the app used
    // to refuse it rather than guess one.
    @Serializable data class Audio(@SerialName("sample_rate") val sampleRate: Int)

    @Serializable data class Espeak(val voice: String = "")

    @Serializable data class Inference(
        @SerialName("noise_scale") val noiseScale: Double = 0.667,
        @SerialName("length_scale") val lengthScale: Double = 1.0,
        @SerialName("noise_w") val noiseW: Double = 0.8,
    )
}

/** One entry of the catalogue asset, and the same shape the installed marker holds.
 *  Public: PiperVoices.Voice carries one. */
@Serializable
data class PiperCatalogueEntry(
    val key: String = "",
    val name: String = "",
    val quality: String = "",
    // No default on language or its code, and none on files: an entry without them
    // is not a voice (see the header).
    val language: Language,
    val files: Map<String, FileEntry>,
    @SerialName("num_speakers") val numSpeakers: Int = 1,
    @SerialName("speaker_id_map") val speakerIdMap: Map<String, Long> = emptyMap(),
    @SerialName(EASYVOICE_BASE_KEY) val base: String = "",
    @SerialName(EASYVOICE_PREVIEW_KEY) val preview: String = "",
) {
    @Serializable data class Language(
        val code: String,
        val family: String = "",
        @SerialName("name_english") val nameEnglish: String = "",
        @SerialName("name_native") val nameNative: String = "",
        @SerialName("country_english") val countryEnglish: String = "",
    )

    // -1 and "" are what optLong(key, -1) and optString(key, "") answered for a
    // field the catalogue does not carry.
    @Serializable data class FileEntry(
        @SerialName("size_bytes") val sizeBytes: Long = -1L,
        @SerialName("md5_digest") val md5Digest: String = "",
        @SerialName("sha256_digest") val sha256Digest: String = "",
        @SerialName("git_sha1") val gitSha1: String = "",
    )
}

/** The split check's own record: its version, the loudest raw sample, and whether the latent is float16. */
@Serializable
internal data class PiperSplitJson(
    val version: Int = 0,
    // No default: a split.json without a peak is not this app's check result.
    val peak: Double,
    val float16: Boolean = false,
)

// --------------------------------------------------------------------------
//  WHAT org.json ANSWERED AND THE LIBRARY DOES NOT (2026-12-28).
//
//  optInt, optDouble, optLong and optString answered with their default when the
//  value was there but of the wrong type. A voice config that wrote
//  "num_speakers": "1", "hop_length": "512" or "noise_scale": "0.667" was spoken
//  before this patch; a library throws on the same input, the callers catch it,
//  and the voice would simply not be there - the failure that reads to a user as
//  "this voice stopped working".
//
//  So the coercion comes back, and ONLY for the fields org.json coerced: the
//  optional scalars, and the two string fields a number could land in. What was
//  strict stays strict - audio.sample_rate, language.code, files and the id map
//  were getInt, getString, getJSONObject and array.getInt, which threw, and a
//  config missing them still fails that voice instead of being spoken wrong.
//
//  The catalogue asset and the marker are ours and were checked entry by entry
//  (228 entries, no type that needs this), but a marker written by an older build
//  or by a future one is not ours to assume about, so the same answer applies.
// --------------------------------------------------------------------------

/** A quoted number where a number belongs: "3" becomes 3, 3 stays 3, anything else is left alone. */
private fun JsonElement?.coercedNumber(): JsonElement? {
    val p = this as? JsonPrimitive ?: return this
    if (!p.isString) return p
    val t = p.content.trim()
    return when {
        t.toLongOrNull() != null -> JsonPrimitive(t.toLong())
        t.toDoubleOrNull() != null -> JsonPrimitive(t.toDouble())
        else -> p
    }
}

/** A number where a string belongs: optString answered with the value's own text, and so does this. */
private fun JsonElement?.coercedString(): JsonElement? {
    val p = this as? JsonPrimitive ?: return this
    return if (p.isString) p else JsonPrimitive(p.content)
}

private fun JsonObject.coerceAll(keys: List<String>, f: (JsonElement?) -> JsonElement?): JsonObject {
    val m = toMutableMap()
    for (k in keys) m[k]?.let { m[k] = f(it) ?: it }
    return JsonObject(m)
}

private fun JsonObject.coerceChild(name: String, keys: List<String>, f: (JsonElement?) -> JsonElement?): JsonObject {
    val child = this[name] as? JsonObject ?: return this
    val m = toMutableMap()
    m[name] = child.coerceAll(keys, f)
    return JsonObject(m)
}

private fun normaliseConfig(root: JsonElement): JsonElement {
    val o = root as? JsonObject ?: return root
    return o
        .coerceAll(listOf("num_speakers", "hop_length", "default_speaker_id"), { it.coercedNumber() })
        .coerceAll(listOf("phoneme_type"), { it.coercedString() })
        .coerceChild("espeak", listOf("voice"), { it.coercedString() })
        .coerceChild("inference", listOf("noise_scale", "length_scale", "noise_w"), { it.coercedNumber() })
}

private fun normaliseEntry(root: JsonElement): JsonElement {
    val o = root as? JsonObject ?: return root
    val files = o["files"] as? JsonObject
    var out = o
        .coerceAll(listOf("num_speakers"), { it.coercedNumber() })
        .coerceAll(listOf("name", "quality", EASYVOICE_BASE_KEY, EASYVOICE_PREVIEW_KEY), { it.coercedString() })
        .coerceChild(
            "language",
            listOf("code", "family", "name_english", "name_native", "country_english"),
            { it.coercedString() },
        )
    if (files != null) {
        val m = out.toMutableMap()
        m["files"] = JsonObject(files.mapValues { (_, v) ->
            (v as? JsonObject)?.coerceAll(listOf("size_bytes"), { it.coercedNumber() }) ?: v
        })
        out = JsonObject(m)
    }
    return out
}

/** A voice's config, decoded. Throws what the library throws, which every caller already catches as an Exception. */
internal fun piperConfig(text: String): PiperConfigJson =
    piperJson.decodeFromJsonElement(
        PiperConfigJson.serializer(),
        normaliseConfig(piperJson.parseToJsonElement(text)),
    )

/** One catalogue entry or installed marker, decoded. */
internal fun piperEntry(text: String): PiperCatalogueEntry =
    piperJson.decodeFromJsonElement(
        PiperCatalogueEntry.serializer(),
        normaliseEntry(piperJson.parseToJsonElement(text)),
    )
