package com.sachinbaria.easyvoice

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.storage.StorageManager
import androidx.core.content.getSystemService
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okio.ByteString.Companion.toByteString
import okio.Path.Companion.toOkioPath

// ==========================================================================
//  PHONON'S VOICES: which exist, and which are on the phone. The catalogue is one asset,
//  phonon/voices.json, built by tools/ci/phonon-catalogue.py from the repository that hosts the models, so the list is
//  never read from the network and every size and sha256 in it is the repository's own. A voice is a FOLDER of four
//  files under files/phonon/voices/<key>/, with voice.json written LAST so an unfinished download is never used.
//
//  THIS FILE IS THE TRANSPORT, AND IT IS PIPER'S TRANSPORT WRITTEN OUT AGAIN RATHER THAN SHARED (main, 2026-12-31:
//  "Piper का transport दोबारा लिखोगे, PiperVoices से निकालकर साझा नहीं करोगे"). The two engines keep their files in
//  different folders, mark them differently and will drift - Piper's model is one file plus a config and it can be
//  split, Phonon's is four files and a tokenizer - so the shared part would be a function with two of everything in
//  it, and moving code out of PiperVoices.kt is the one thing that must not happen to it: eight harnesses lift it and
//  267 plants anchor its lines. WHAT IS THE SAME, AND HAS TO STAY THE SAME: the whole folder is deleted on any
//  failure, every file arrives as "<name>.part" and is renamed into place only after its size and sha256 check, the
//  free space is asked for before the first byte, and a download over mobile data is asked about first.
// ==========================================================================

/** One voice's entry. The same shape is written into its folder as voice.json, so an installed voice is read without
 *  the asset. `language` and `files` have no defaults: an entry without them is not a voice. */
@Serializable
internal data class PhononEntry(
    val key: String = "",
    val language: PhononLanguage,
    val files: Map<String, PhononFile> = emptyMap(),
    // The files a download fetches, in this order. The catalogue names it rather than the app: the weights are one of
    // three formats and which one ships is the catalogue's decision, not a rule to guess here.
    val download: List<String> = emptyList(),
    val license: String = "",
    @SerialName("num_speakers") val numSpeakers: Int = 1,
    // WHICH FILE IS WHICH QUALITY (2027-01-01, main: "make the download install the tier that is chosen"): tier name ->
    // the weights file that IS that tier. The catalogue publishes three for the checkpoints it has heard, and a
    // checkpoint that publishes none installs its download list as it stands.
    val tiers: Map<String, String> = emptyMap(),
    // THE FILES EVERY TIER NEEDS - the config, the tokenizer and the default voice. Named rather than inferred, so a
    // future weights format is not read as a shared file just because it is not a .gguf.
    val shared: List<String> = emptyList(),
) {
    @Serializable data class PhononLanguage(
        val code: String,
        @SerialName("name_english") val nameEnglish: String = "",
    )

    // -1 and "" are what a catalogue without the field means: no size known, no hash to check.
    @Serializable data class PhononFile(
        @SerialName("size_bytes") val sizeBytes: Long = -1L,
        @SerialName("sha256_digest") val sha256Digest: String = "",
    )
}

/** ONE VOICE FROM THE CATALOGUE, WHICH IS NOT A FOLDER (2027-01-01). The 165 voices in gradium/phonon-voices are one
 *  .safetensors each - a 256 KB speaker embedding the engine adds by name - where the older entries above describe a
 *  checkpoint folder of four files. The two are different things and stay different types: a folder is installed,
 *  a catalog voice is downloaded and handed to ptts_add_voice.
 *
 *  The numbers are the mirror's, not upstream's: tools/ci/phonon-catalogue.py writes a voice only when its file is in
 *  our own repository, so an entry here is one the app can actually fetch. */
@Serializable
internal data class PhononCatalogVoice(
    val id: String = "",
    val name: String = "",
    val locale: String = "",
    val language: String = "",
    val gender: String = "",
    val age: String = "",
    val description: String = "",
    // THE MODEL IT WAS MADE FOR, recorded by the catalogue from the voices README ("31m" or "40m"). It is what says
    // whether this voice depends on the non-commercial family, and what the row announces.
    @SerialName("intended_model") val intendedModel: String = "",
    // Relative to the catalogue's url_base, and always under phonon/voices/ (the check enforces both).
    val file: String = "",
    @SerialName("size_bytes") val sizeBytes: Long = -1L,
    @SerialName("sha256_digest") val sha256Digest: String = "",
) {
    /** The identity a row on the screen is one of: the same name in the same locale is the same voice, whichever way
     *  it reached the list. Lowercased because two spellings of one name are one voice to a reader. */
    val rowKey: String get() = locale + "/" + name.lowercase()
}

/** What an installed voice's folder carries: its own entry, and the base its files came from (which the entry itself
 *  does not hold - it is the catalogue's, and a voice read back from its folder must still know its own URL). */
@Serializable
internal data class PhononMarker(val base: String = "", val entry: JsonElement)

/** ONE TIER OF ONE MODEL, as the catalogue states it: the file, its size and its sha256. */
@Serializable
internal data class PhononTier(
    val file: String = "",
    @SerialName("size_bytes") val sizeBytes: Long = -1L,
    @SerialName("sha256_digest") val sha256Digest: String = "",
)

/** ONE RUNG OF THE MODEL LADDER (2027-01-01): a checkpoint the mirror carries, with the tiers it really has and its
 *  licence. [key] is the folder name a request names (PhononVoices.phononKey). */
@Serializable
internal data class PhononModel(
    val key: String = "",
    val language: String = "",
    val licence: String = "",
    val path: String = "",
    val tiers: Map<String, PhononTier> = emptyMap(),
)

/** WHAT THE SCREEN MAY OFFER (2027-01-01, main: "a check that every model the screen can offer resolves to a checkpoint
 *  the engine can actually load ... not a reading of the diff"). The ladder describes twenty checkpoints; the engine
 *  can load the ones the catalogue carries a voice folder for, and a folder is what makes a checkpoint installable at
 *  all. Offering a rung with no folder is offering a voice that will not speak, so the offered list is the ladder
 *  filtered by what can load - one row per checkpoint, in the ladder's own order.
 *
 *  [loadable] is the catalogue's `voices` keys, read by [loadableKeys] from the same asset. */
internal fun offeredModels(models: List<PhononModel>, loadable: Set<String>): List<PhononModel> = models.filter { it.key in loadable }

/** THE CHECKPOINTS THE CATALOGUE CAN INSTALL: the keys of its `voices` map. An entry with no download list is not one -
 *  a folder nothing fills is a row that installs nothing. */
internal fun loadableKeys(text: String): Set<String> {
    val root = phononJson.parseToJsonElement(text).jsonObject
    val voices = root["voices"] as? JsonObject ?: return emptySet()
    val out = HashSet<String>(voices.size)
    for ((key, element) in voices) {
        val entry = try { phononJson.decodeFromJsonElement(PhononEntry.serializer(), element) } catch (_: Exception) { null }
        if (entry != null && entry.download.isNotEmpty() && entry.files.isNotEmpty()) out.add(key)
    }
    return out
}

/** The ladder as the catalogue states it, one row per checkpoint, skipping an entry with no key. */
internal fun parseModels(text: String): List<PhononModel> {
    val root = phononJson.parseToJsonElement(text).jsonObject
    val array = root["models"] as? kotlinx.serialization.json.JsonArray ?: return emptyList()
    val out = ArrayList<PhononModel>(array.size)
    val seen = HashSet<String>(array.size)
    for (element in array) {
        val model = try { phononJson.decodeFromJsonElement(PhononModel.serializer(), element) } catch (_: Exception) { null } ?: continue
        if (model.key.isEmpty() || !seen.add(model.key)) continue
        out.add(model)
    }
    return out
}

/** ONE ROW ON THE VOICE SCREEN (2027-01-01). A catalog voice, with the facts the screen shows: its name and locale,
 *  the model it was made for, that model's licence, and the file it installs. The identity is [key] - the same name in
 *  the same locale is the same voice, however it reached the list. */
internal data class PhononRow(
    val key: String,
    val name: String,
    val locale: String,
    val language: String,
    val intendedModel: String,
    val licence: String,
    val catalogId: String,
    val file: String,
    val sizeBytes: Long,
    val sha256Digest: String,
) {
    /** WHAT A SCREEN READER ANNOUNCES FOR THIS ROW (owner through main, 2027-01-01: he navigates by ear, and a
     *  screenshot explains nothing to him). The order is the order that makes sense read aloud - what it is, where it
     *  is from, which model it runs on, how good the chosen quality is, how big the download is, and the licence where
     *  the licence restricts anything. Nothing here is conveyed by colour, icon or position: this string is the row.
     *
     *  It is a VALUE OF THE ROW and not something the composable assembles, so the wording is tested like any other
     *  number this app shows. [quality] is the chosen tier's spoken name ("low", "medium", "high"). */
    fun announce(quality: String): String {
        val parts = ArrayList<String>(6)
        parts.add(name)
        parts.add(localeLabel(locale))
        parts.add(modelSpoken(intendedModel))
        if (quality.isNotEmpty()) parts.add(quality + " quality")
        parts.add(sizeSpoken(sizeBytes))
        parts.add(licenceSpoken(licence))
        return parts.joinToString(", ") + "."
    }
}

/** The model a voice runs on, as a sentence: "31 million model". A number read aloud needs its unit, and "31m" does
 *  not have one. */
internal fun modelSpoken(intendedModel: String): String = when (intendedModel) {
    "31m" -> "31 million model"
    "40m" -> "40 million model"
    else -> intendedModel + " model"
}

/** A download size as a sentence: "256 kilobytes", "60 megabytes". Rounded the way a person says it, because the exact
 *  byte count is not what a reader is deciding on. */
internal fun sizeSpoken(bytes: Long): String = when {
    bytes <= 0L -> "size not stated"
    bytes >= 1_000_000_000L -> (bytes / 100_000_000L / 10.0).toString() + " gigabytes"
    bytes >= 1_000_000L -> (bytes / 100_000L / 10.0).toString() + " megabytes"
    bytes >= 1_000L -> (bytes / 100L / 10.0).toString() + " kilobytes"
    else -> bytes.toString() + " bytes"
}

/** A licence as a sentence, and a restriction is SAID rather than spelled: "non-commercial licence, CC BY-NC 4.0" tells
 *  a reader what it means, where "CC-BY-NC-4.0" read letter by letter does not. */
internal fun licenceSpoken(licence: String): String = when {
    licence.isEmpty() -> "licence not stated upstream"
    licence.equals("Apache-2.0", ignoreCase = true) -> "Apache 2.0 licence"
    licence.startsWith("CC-BY-NC", ignoreCase = true) -> "non-commercial licence, CC BY-NC 4.0"
    else -> licence + " licence"
}

/** The rows the screen shows: ONE PER VOICE, however it reaches the list (owner, through main, 2027-01-01).
 *
 *  Two paths can carry the same voice - the catalogue can list it twice, or a later source can offer a voice the
 *  catalogue already has - and two rows for one voice is the defect this exists to stop. [licenceOf] answers with the
 *  licence of the model a voice was made for, so the row states it rather than the screen recomputing it.
 */
internal fun voiceRows(catalog: List<PhononCatalogVoice>, licenceOf: (String) -> String): List<PhononRow> {
    val seen = HashSet<String>(catalog.size)
    val out = ArrayList<PhononRow>(catalog.size)
    for (v in catalog) {
        if (!seen.add(v.rowKey)) continue
        out.add(
            PhononRow(
                key = v.rowKey,
                name = v.name,
                locale = v.locale,
                language = v.language,
                intendedModel = v.intendedModel,
                licence = licenceOf(v.intendedModel),
                catalogId = v.id,
                file = v.file,
                sizeBytes = v.sizeBytes,
                sha256Digest = v.sha256Digest,
            ),
        )
    }
    out.sortWith(compareBy({ it.locale }, { it.name }))
    return out
}

/** THE FOLDER A CHECKPOINT LIVES IN (2027-01-01). A checkpoint's key is its path in the catalogue
 *  ("phonon/models/phonon-31m-en"), and a key with slashes would nest folders the installed scan never looks into: it
 *  reads one level under phonon/voices and found "phonon" instead of the checkpoint. The folder is the key with its
 *  separators flattened, and the entry inside keeps the real key, which is what a request names. */
internal fun voiceFolder(key: String): String = key.replace('/', '-')

/** ONE ENTRY IN THE FIRST DROPDOWN, whatever engine it belongs to (2027-01-01, the owner's shape through main: "Phonon
 *  should appear exactly the way Piper appears - same three dropdowns, same slots, same behaviour, same download button,
 *  and the name is the only difference"). A source is what the first dropdown shows and what the other two are drawn
 *  from: the label he hears ("Phonon USA"), the voices behind it, the tiers they can be heard at, and the checkpoint they
 *  run on. It is a value so the screen can treat Piper's and Phonon's entries the same way rather than growing a second
 *  copy of the same three dropdowns. */
internal data class VoiceSource(
    val label: String,
    val code: String,
    val engine: String,
    val voices: List<PhononRow>,
    val tiers: List<String>,
    val checkpoint: String,
)

/** THE PHONON ENTRIES FOR A LANGUAGE, one per locale that has voices to offer, named the way Piper's countries are: the
 *  engine's name and the country ("Phonon USA", "Phonon UK"), and the locale's own name where there is no country - the
 *  character voices are not from anywhere, so they say what they are. [rows] are the voices already filtered by the rules
 *  that decide what may be offered at all (a proven checkpoint, its own language); this groups them, it does not filter. */
internal fun phononSources(rows: List<PhononRow>, countryName: (String) -> String, tiersOf: (String) -> List<String>): List<VoiceSource> {
    return rows.groupBy { it.locale }.map { (locale, voices) ->
        val first = voices.first()
        val checkpoint = checkpointFor(first.language, first.intendedModel)
        val country = locale.substringAfter('-', "")
        // A LOCALE'S COUNTRY IS LOWERCASE AND THE PHONE'S NAMES ARE KEYED UPPERCASE ("en-us" -> "US" -> "USA").
        val name = if (country.isEmpty()) locale.replaceFirstChar { it.uppercase() } else countryName(country.uppercase()).ifEmpty { country.uppercase() }
        VoiceSource(
            label = PhononVoices.ENGINE_NAME + " " + name,
            code = locale,
            engine = PhononVoices.ENGINE,
            voices = voices,
            tiers = tiersOf(checkpoint),
            checkpoint = checkpoint,
        )
    }.sortedBy { it.label }
}

/** THE LANGUAGE CODE THE CATALOGUE SPEAKS, WHICH IS NOT THE STORE'S ISO3 (2027-01-01). LangEntry.iso3 is "eng" and
 *  every catalogue voice and checkpoint says "en", so the screen filtered its Phonon list by a code no row carries: the
 *  list was empty for every language and the screen said "There is no Phonon voice for this language yet" - which the
 *  before-picture showed and the owner's missing entry matches. The locale tag is the value that speaks the catalogue's
 *  language ("en-US" -> "en"), and the ISO3 is the fallback for an entry that carries no tag. */
internal fun phononLanguageOf(localeTag: String, iso3: String): String {
    val fromTag = localeTag.substringBefore('-').substringBefore('_').lowercase()
    return if (fromTag.isNotEmpty()) fromTag else iso3.substringBefore('-').lowercase()
}

/** THE QUALITY TIERS IN THE ORDER THEY ARE OFFERED (2027-01-01): lowest first, the way Piper's own quality list reads,
 *  whatever order the catalogue's map happens to hold them in. A tier this app does not know comes after the ones it
 *  does, alphabetically, so a tier added to the catalogue is still reachable rather than dropped. */
internal fun tierOrder(names: Collection<String>): List<String> {
    val known = listOf("x_low", "low", "medium", "high")
    return names.sortedWith(compareBy({ known.indexOf(it).let { i -> if (i < 0) known.size else i } }, { it }))
}

/** WHICH CHECKPOINT A CATALOG VOICE NEEDS (2027-01-01). The catalogue says which model each voice was made for
 *  ("31m", "40m"), and the checkpoint that model ships as is a folder in the same catalogue: the 31m English one under
 *  phonon/models/, and each 40m language at the top level under its own code. This is that mapping in one place, because
 *  a voice offered against the wrong checkpoint is a voice that installs and then speaks in something else. */
internal fun checkpointFor(language: String, intendedModel: String): String = if (intendedModel == "31m") "phonon/models/phonon-31m-en" else language

/** THE PHONON VOICES THE SCREEN MAY OFFER FOR ONE LANGUAGE (2027-01-01): the catalog voices of that language whose
 *  checkpoint has actually spoken on a device - the catalogue's `proven_models` - with the sentence each is announced
 *  by. A voice whose checkpoint is only installable but never heard stays out: he would pick it and hear something we
 *  have never listened to, which is the failure main named before the first APK. */
internal fun offerableRows(catalog: List<PhononCatalogVoice>, proven: Set<String>, language: String, quality: String,
                           licenceOf: (String) -> String, speaks: (String) -> String): List<Pair<PhononRow, String>> {
    // ONE LANGUAGE, ONE MODEL, NOTHING MIXED (2027-01-01, the owner's answer through main): a voice is offered only when
    // the checkpoint it would run on speaks its language. A French voice on an English model would get English
    // normalisation in an English model's phonetics - numbers and dates would come out wrong and the row would not say so.
    // [speaks] answers what a checkpoint's own language is, from the catalogue's entry for it.
    val mine = catalog.filter { v ->
        val key = checkpointFor(v.language, v.intendedModel)
        key in proven && speaks(key).equals(v.language, ignoreCase = true)
    }
    return voiceList(voiceRows(mine, licenceOf), language, quality)
}

/** The proven checkpoints a catalogue names, or none when it names none. */
internal fun provenCheckpoints(text: String): Set<String> {
    val root = phononJson.parseToJsonElement(text).jsonObject
    val array = root["proven_models"] as? kotlinx.serialization.json.JsonArray ?: return emptySet()
    val out = HashSet<String>(array.size)
    for (element in array) {
        val key = (element as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull.orEmpty()
        if (key.isNotEmpty()) out.add(key)
    }
    return out
}

/** WHICH IN-APP ENGINE TAKES A REQUEST (2027-01-01). The service has two engines inside it and one dispatch, and the
 *  rule is a value so it can be tested with the engines' own names: the names are parameters rather than constants
 *  because this function must not be the second place that decides what they are called. An engine name that is
 *  neither is a fault, not a silence - it throws, and the caller's own catch answers it the way it answers any engine
 *  that will not take a chunk. */
internal inline fun routeInApp(engine: String, piper: String, phonon: String, toPiper: () -> Unit, toPhonon: () -> Unit) {
    when (engine) {
        piper -> toPiper()
        phonon -> toPhonon()
        else -> throw IllegalStateException("no in-app engine " + engine)
    }
}

/** A PHONON REQUEST'S KEY NAMES TWO THINGS (2027-01-01): the checkpoint folder the model is loaded from ("en", the
 *  one folder the catalogue has) and, after a colon, the catalog voice to speak with ("en:tXOcU3EZ6Iigoooy"). A key
 *  with no colon is the checkpoint alone - the voices it ships with - so every key written before this change still
 *  means what it meant. It is one string because PiperEngine.Request carries one, and the service, the engine and the
 *  screen all have to agree on it: that agreement is what these three functions are, so it is tested rather than
 *  re-derived at each end. */
internal const val PHONON_KEY_SEP = ':'

internal fun phononKey(checkpoint: String, catalogId: String): String = if (catalogId.isEmpty()) checkpoint else checkpoint + PHONON_KEY_SEP + catalogId

/** The checkpoint folder a key loads from: the whole key when it names no voice. */
internal fun phononCheckpointOf(key: String): String = key.substringBefore(PHONON_KEY_SEP)

/** The catalog voice a key speaks with, or "" when it speaks with the checkpoint's own voices. */
internal fun phononVoiceIdOf(key: String): String = key.substringAfter(PHONON_KEY_SEP, "")

/** THE LIST THE SCREEN SHOWS FOR ONE LANGUAGE (2027-01-01): the rows whose locale belongs to [language] (a code like
 *  "en", which both "en-us" and "en-gb" belong to), in the order [voiceRows] already put them, each paired with the
 *  sentence it is announced by. The label is built here rather than in the composable so it can be tested: a row that
 *  reads badly aloud is a fault, not a matter of taste.
 *
 *  An empty [language] means every voice - the screen shows the whole catalogue before a language is chosen, which is
 *  how a reader finds out what exists. */
internal fun voiceList(rows: List<PhononRow>, language: String, quality: String): List<Pair<PhononRow, String>> {
    val want = language.substringBefore('-').lowercase()
    val out = ArrayList<Pair<PhononRow, String>>(rows.size)
    for (row in rows) {
        if (want.isNotEmpty() && row.locale.substringBefore('-').lowercase() != want) continue
        out.add(row to row.announce(quality))
    }
    return out
}

/** What the screen calls a locale, in Piper's shape: "Phonon USA", "Phonon UK", "Phonon English" for the character
 *  voices, and the language name for everything else. */
internal fun localeLabel(locale: String): String = when (locale) {
    "en-us" -> "Phonon USA"
    "en-gb" -> "Phonon UK"
    "characters" -> "Phonon English"
    else -> "Phonon " + locale.substringBefore('-').replaceFirstChar { it.uppercase() }
}

internal val phononJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

object PhononVoices {
    const val ENGINE_NAME = "Phonon"
    // THE NAME A LANGUAGE IS SET UP ON, shaped like Piper's: a name no package has, so a TextToSpeech client can never
    // be built for it (AOSP's initTts would bind this app). It is not the display name: the row says "Phonon".
    const val ENGINE = "com.sachinbaria.easyvoice.phonon"

    private const val ASSET = "phonon/voices.json"
    // The file written LAST, the one that makes a folder a voice.
    private const val MARKER = "voice.json"

    // A file of a voice: where it goes in the voice's folder, its published size and its published sha256.
    class FileInfo(val path: String, val size: Long, val sha256: String)

    class Voice(
        val key: String,
        val languageCode: String,
        val nameEnglish: String,
        val license: String,
        val files: List<FileInfo>,
        val download: List<String>,
        val base: String,
        val numSpeakers: Int,
        // The catalogue's own JSON for this entry, written into the folder as it stands. Keeping the element rather
        // than re-encoding the fields means the marker is exactly what the catalogue said.
        val entry: JsonElement,
        // THE QUALITY TIERS THIS CHECKPOINT PUBLISHES: tier name -> the weights file that IS that tier, and the files
        // every tier needs. Both are defaulted so a checkpoint that publishes no tiers - and a harness fixture written
        // before they existed - installs its own download list and nothing changes for it.
        val tiers: Map<String, String> = emptyMap(),
        val shared: List<String> = emptyList(),
    ) {
        // THE FILES THIS VOICE ACTUALLY FETCHES, in the catalogue's order. A name in `download` that the entry has no
        // size or hash for is dropped rather than fetched unchecked: a file the app cannot verify is not a file the
        // app should install.
        val wanted: List<FileInfo> = download.mapNotNull { name -> files.firstOrNull { it.path == name } }

        // What the whole download is, for the bar and for the space check. A file whose published size is unknown
        // counts as nothing here, so the space check is an UNDERESTIMATE rather than a refusal.
        val downloadSize: Long = wanted.sumOf { it.size.coerceAtLeast(0L) }

        /** THE FILES ONE TIER OF THIS CHECKPOINT FETCHES (2027-01-01): the shared files, then that tier's one weights
         *  file - and only that one, because a folder holding two weights files is a folder the loader reads a tier out
         *  of that nobody chose (it prefers q8). [tier] names one of [tiers]; anything else, including "" and a name
         *  this checkpoint does not publish, is the catalogue's own download list, which is also the whole of it for a
         *  checkpoint that publishes no tiers. */
        fun wantedFor(tier: String): List<FileInfo> {
            val weights = tiers[tier] ?: return wanted
            val names = (if (shared.isNotEmpty()) shared else download.filter { it !in tiers.values }) + weights
            return names.mapNotNull { name -> files.firstOrNull { it.path == name } }
        }

        /** What one tier's download is, for the bar and for the space check. */
        fun sizeFor(tier: String): Long = wantedFor(tier).sumOf { it.size.coerceAtLeast(0L) }

        /** THE TIER THIS CHECKPOINT INSTALLS WHEN NOTHING HAS BEEN CHOSEN: the one whose weights file the catalogue's
         *  own download list names, else the first it publishes, else "" (no tiers). */
        val defaultTier: String get() = tiers.entries.firstOrNull { it.value in download }?.key ?: tiers.keys.firstOrNull().orEmpty()

        fun url(path: String): String = base.trimEnd('/') + "/" + key + "/" + path
    }

    // ----- the catalogue ---------------------------------------------------

    private val catalogFlow = MutableStateFlow<List<Voice>?>(null)
    val catalog: StateFlow<List<Voice>?> = catalogFlow.asStateFlow()
    // THE LIST FAILED, SAID RATHER THAN SHOWN AS AN EMPTY ONE: an asset that cannot be read and a catalogue with no
    // voices are different things, and only one of them is the user's situation.
    private val catalogFailedFlow = MutableStateFlow(false)
    val catalogFailed: StateFlow<Boolean> = catalogFailedFlow.asStateFlow()
    private var catalogJob: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // THE VOICE LAYER AS STATE (2027-01-01): what the screen reads. One read of the asset fills all three - the voices,
    // the checkpoints that have spoken on a device, and the base their files come from - so a screen can never show a
    // voice from one read beside a licence from another.
    private val catalogVoiceFlow = MutableStateFlow<List<PhononCatalogVoice>?>(null)
    internal val catalogVoiceList: StateFlow<List<PhononCatalogVoice>?> = catalogVoiceFlow.asStateFlow()
    private val provenFlow = MutableStateFlow<Set<String>>(emptySet())
    val provenModels: StateFlow<Set<String>> = provenFlow.asStateFlow()
    private val modelFlow = MutableStateFlow<List<PhononModel>>(emptyList())
    internal val phononModels: StateFlow<List<PhononModel>> = modelFlow.asStateFlow()
    private val baseFlow = MutableStateFlow("")
    val catalogBase: StateFlow<String> = baseFlow.asStateFlow()
    private var voiceJob: Job? = null

    fun loadCatalogVoices(context: Context) {
        val ctx = context.applicationContext
        if (catalogVoiceFlow.value != null || voiceJob?.isActive == true) return
        voiceJob = scope.launch {
            try {
                val text = ctx.assets.open(ASSET).use { it.reader().readText() }
                val root = phononJson.parseToJsonElement(text).jsonObject
                baseFlow.value = (root["url_base"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                provenFlow.value = provenCheckpoints(text)
                modelFlow.value = parseModels(text)
                catalogVoiceFlow.value = parseCatalogVoices(text)
            } catch (ex: Exception) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Phonon voices: " + ex.toString())
                catalogVoiceFlow.value = emptyList()
            }
        }
    }

    fun loadCatalog(context: Context) {
        val ctx = context.applicationContext
        if (catalogFlow.value != null || catalogJob?.isActive == true) return
        catalogFailedFlow.value = false
        catalogJob = scope.launch {
            try {
                val text = ctx.assets.open(ASSET).use { it.reader().readText() }
                val voices = parseCatalogue(text)
                if (voices.isEmpty()) throw IOException("the Phonon voice list is empty")
                catalogFlow.value = voices
            } catch (ex: Exception) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Phonon voice list: " + ex.toString())
                catalogFailedFlow.value = true
            }
        }
    }

    // ONE BAD ENTRY DOES NOT TAKE THE REST: the catalogue is generated, but a single voice that lost its language or
    // its files is that voice's problem, and the other voices still work.
    private fun parseCatalogue(text: String): List<Voice> {
        val root = phononJson.parseToJsonElement(text).jsonObject
        // url_base + key + "/" + the file's name is the whole of a file's URL (tools/ci/phonon-catalogue.py).
        val base = (root["url_base"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val voices = root["voices"] as? JsonObject ?: return emptyList()
        val out = ArrayList<Voice>(voices.size)
        for ((key, element) in voices) {
            val voice = try { entryVoice(element, base) } catch (_: Exception) { null } ?: continue
            if (voice.key != key) continue
            out.add(voice)
        }
        out.sortBy { it.key }
        return out
    }

    // THE VOICE LAYER, PARSED BY THE SAME RULE: one bad entry does not take the rest, and the list is one row per
    // voice. A voice with no id, no name, no file, no size or no sha256 is dropped rather than offered, because every
    // one of those is something the download needs; a second entry with the same id, or the same name in the same
    // locale, is the same voice and is kept once (the owner's rule: one row per voice, however it reaches the list).
    internal fun parseCatalogVoices(text: String): List<PhononCatalogVoice> {
        val root = phononJson.parseToJsonElement(text).jsonObject
        val array = root["catalog_voices"] as? kotlinx.serialization.json.JsonArray ?: return emptyList()
        val out = ArrayList<PhononCatalogVoice>(array.size)
        val ids = HashSet<String>(array.size)
        val named = HashSet<String>(array.size)
        for (element in array) {
            val voice = try { phononJson.decodeFromJsonElement(PhononCatalogVoice.serializer(), element) }
            catch (_: Exception) { null } ?: continue
            if (voice.id.isEmpty() || voice.name.isEmpty() || voice.file.isEmpty()) continue
            if (voice.sizeBytes <= 0L || voice.sha256Digest.isEmpty()) continue
            if (!ids.add(voice.id)) continue
            if (!named.add(voice.rowKey)) continue
            out.add(voice)
        }
        out.sortWith(compareBy({ it.locale }, { it.name }))
        return out
    }

    private fun entryVoice(element: JsonElement, base: String): Voice? = try {
        val entry = phononJson.decodeFromJsonElement(PhononEntry.serializer(), element)
        if (entry.key.isEmpty() || entry.language.code.isEmpty()) null else Voice(
            key = entry.key,
            languageCode = entry.language.code,
            nameEnglish = entry.language.nameEnglish,
            license = entry.license,
            files = entry.files.map { (path, f) -> FileInfo(path, f.sizeBytes, f.sha256Digest) }.sortedBy { it.path },
            download = entry.download,
            base = base,
            numSpeakers = entry.numSpeakers,
            entry = element,
            tiers = entry.tiers,
            shared = entry.shared,
        )
    } catch (_: Exception) { null }

    // ----- the voices on the phone -----------------------------------------

    private val installedFlow = MutableStateFlow<List<Voice>?>(null)
    val installedVoices: StateFlow<List<Voice>?> = installedFlow.asStateFlow()

    fun installed(ctx: Context): List<Voice> {
        installedFlow.value?.let { return it }
        return readInstalled(ctx).also { installedFlow.value = it }
    }

    private fun readInstalled(ctx: Context): List<Voice> {
        val out = ArrayList<Voice>()
        val dirs = voicesDir(ctx).listFiles() ?: return out
        for (dir in dirs) {
            if (!dir.isDirectory) continue
            val key = dir.name
            val voice = try { markerVoice(ctx, key) } catch (_: Exception) { null } ?: continue
            // THE FOLDER'S NAME IS THE KEY WITH ITS SEPARATORS FLATTENED, and the entry inside keeps the real key: what
            // has to match is the folder that key names, not the key itself.
            if (voiceFolder(voice.key) != key) continue
            out.add(voice)
        }
        out.sortBy { it.key }
        return out
    }

    // A voice's folder holds a voice that can be read: its marker (written last), and every file the download names at
    // its published size. The size is checked, the sha256 is not: hashing 75 MB at every start would cost the phone
    // seconds of the user's time to re-prove what the download already proved. The hash is checked once, when the file
    // arrives, and again whenever a file has to be fetched again.
    private fun markerVoice(ctx: Context, key: String): Voice? {
        val marker = markerFile(ctx, key)
        if (!marker.isFile) return null
        val m = phononJson.decodeFromJsonElement(PhononMarker.serializer(), phononJson.parseToJsonElement(marker.readText()))
        val voice = entryVoice(m.entry, m.base) ?: return null
        val dir = voiceDir(ctx, key)
        val tier = tierInFolder(dir, voice) ?: return null
        val ok = voice.wantedFor(tier).all { info ->
            val f = File(dir, info.path)
            f.isFile && (info.size < 0L || f.length() == info.size)
        }
        return if (ok) voice else null
    }

    /** WHICH TIER A FOLDER HOLDS, read the way the loader reads it (2027-01-01). One weights file is what a folder this
     *  app wrote holds; two is a folder an older build or a failed switch left, and the loader would then speak a tier
     *  nobody chose - so the answer here is the file the catalogue's own download list names first (the q8 build), then
     *  the order the entry lists its tiers. null when the folder holds no weights file at all, which is a folder that
     *  cannot speak and is not an installed checkpoint. "" for a checkpoint that publishes no tiers. */
    internal fun tierInFolder(dir: File, voice: Voice): String? {
        if (voice.tiers.isEmpty()) return ""
        val present = voice.tiers.filterValues { name -> File(dir, name).isFile }
        if (present.isEmpty()) return null
        return present.keys.firstOrNull { voice.tiers[it] in voice.download }
            ?: voice.tiers.keys.firstOrNull { it in present }
    }

    /** THE CHECKPOINT ON THE PHONE, INSTALLED IF IT IS NOT (2027-01-01, the audit's first finding: "nothing in the app ever
     *  installs a Phonon checkpoint ... he would pick a voice, be told it downloaded, and hear nothing").
     *
     *  A voice's file is 256 KB and useless without the folder the engine loads, so picking a voice installs BOTH: this
     *  runs the same install a download button would (offline, room, every file, the marker last, the folder gone on any
     *  failure) and hands back the voice the engine will load. The scan's cache is cleared afterwards, because a folder
     *  that has just appeared is a folder the next reader must find.
     */
    internal suspend fun ensureCheckpoint(ctx: Context, key: String, tier: String): Voice {
        installedVoice(ctx, key)?.let { if (installedTier(ctx, key) == tier || tier.isEmpty()) return it }
        val text = ctx.assets.open(ASSET).use { it.reader().readText() }
        val voice = parseCatalogue(text).firstOrNull { it.key == key }
            ?: throw IOException("the catalogue carries no checkpoint " + key)
        install(ctx, voice, tier)
        installedFlow.value = null
        return installedVoice(ctx, key) ?: throw IOException("the checkpoint did not install: " + key)
    }

    fun isInstalled(ctx: Context, key: String): Boolean = installed(ctx).any { it.key == key }
    fun installedVoice(ctx: Context, key: String): Voice? = installed(ctx).firstOrNull { it.key == key }

    /** WHICH TIER OF A CHECKPOINT IS ON THE PHONE, or null when the checkpoint is not installed at all (2027-01-01). The
     *  screen asks this rather than isInstalled: a checkpoint holding the medium weights is not a low download, and a
     *  quality dropdown that says otherwise is the same defect as one that offers three tiers and delivers one. */
    fun installedTier(ctx: Context, key: String): String? {
        val voice = installedVoice(ctx, key) ?: return null
        return tierInFolder(voiceDir(ctx, key), voice)
    }

    /** Whether that exact tier is the one on the phone. */
    fun isInstalledAt(ctx: Context, key: String, tier: String): Boolean = installedTier(ctx, key) == tier

    // FOLDERS NO VOICE WILL EVER BE READ FROM, deleted as the service starts: a download the process died in, or a
    // folder whose files did not all arrive. A voice downloading right now is never touched - the decision and the
    // deletion are one step under filesLock, which a download takes to register itself before its first byte.
    fun deleteUnfinished(ctx: Context) {
        val dirs = voicesDir(ctx).listFiles() ?: return
        for (dir in dirs) {
            if (!dir.isDirectory) continue
            val key = dir.name
            synchronized(filesLock) {
                if (downloadsFlow.value.containsKey(key) || jobs.containsKey(key)) return@synchronized
                if (markerVoice(ctx, key) != null) return@synchronized
                val bytes = dir.walkBottomUp().filter { it.isFile }.sumOf { it.length() }
                dir.deleteRecursively()
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Phonon: an unfinished voice folder " + key + " deleted (" + bytes + " bytes)")
            }
        }
    }

    fun delete(context: Context, key: String, onDone: (Boolean) -> Unit = {}) {
        val ctx = context.applicationContext
        cancel(key)
        try { voiceDir(ctx, key).deleteRecursively() }
        catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Phonon voice " + key + " delete: " + ex.toString()) }
        changed(ctx)
        onDone(!voiceDir(ctx, key).exists())
    }

    private fun changed(ctx: Context) {
        installedFlow.value = readInstalled(ctx)
    }

    // ----- downloading ------------------------------------------------------

    class Progress(val done: Long, val total: Long)
    private val downloadsFlow = MutableStateFlow<Map<String, Progress>>(emptyMap())
    val downloads: StateFlow<Map<String, Progress>> = downloadsFlow.asStateFlow()
    // Why the last download of a voice failed (a string resource), until it is tried again.
    private val failuresFlow = MutableStateFlow<Map<String, Int>>(emptyMap())
    val failures: StateFlow<Map<String, Int>> = failuresFlow.asStateFlow()

    private val jobs = ConcurrentHashMap<String, Job>()
    // The connection a download is reading now, by voice, so Cancel can close it: a read blocked on a stalled network
    // ends only with its socket.
    private val connections = ConcurrentHashMap<String, HttpURLConnection>()

    // Held while a download registers itself, and while the clean-up decides on and deletes a folder.
    private val filesLock = Any()

    // NOBODY IS ASKED ABOUT MOBILE DATA (owner, 2027-01-01, through main: "चाहे Piper हो या Phonon हो, ऐसा कुछ भी नहीं
    // रखना"). A download starts on whatever link the phone has, exactly as in PiperVoices, and there is no marker, no
    // question and no record of one. THE SPACE IS STILL CHECKED before the first byte (roomFor, below): that is not a
    // permission but whether the bytes will fit, and the owner's instruction was about the ask, not about that.
    fun download(context: Context, voice: Voice, tier: String) {
        start(context.applicationContext, voice, tier)
    }

    private fun start(ctx: Context, voice: Voice, tier: String) {
        downloadInPlace(ctx, voice, tier)
    }

    private fun downloadInPlace(ctx: Context, voice: Voice, tier: String) {
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                install(ctx, voice, tier)
                changed(ctx)
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                // Cancel closed the connection under a read (cancel): the read's IOException is the Cancel, not a failure.
                if (!isActive) return@launch
                failuresFlow.update { it + (voice.key to failureKey(ex)) }
            } finally {
                downloadsFlow.update { it - voice.key }
                jobs.remove(voice.key, coroutineContext[Job])
            }
        }
        if (jobs.putIfAbsent(voice.key, job) != null) { job.cancel(); return }
        failuresFlow.update { it - voice.key }
        synchronized(filesLock) { downloadsFlow.update { it + (voice.key to Progress(0, voice.sizeFor(tier))) } }
        job.start()
    }

    // THE WHOLE FOLDER GOES ON ANY FAILURE, and the cleanup is HERE rather than in the job that called it, so it holds
    // for every way in: offline, no room, a refused status, a body cut short, a file that does not check. A half-folder
    // on the phone is a voice the screen would have to explain, and nothing here may leave one.
    private suspend fun install(ctx: Context, voice: Voice, tier: String) {
        val dir = voiceDir(ctx, voice.key)
        val wanted = voice.wantedFor(tier)
        val total = voice.sizeFor(tier)
        // WHAT THE FOLDER ALREADY HELD, and whether it already spoke: a switch from one tier to another must not take
        // away the voice he is hearing unless the new one arrives whole (2027-01-01).
        val before = dir.listFiles()?.map { it.name }?.toHashSet() ?: HashSet()
        val keep = markerFile(ctx, voice.key).isFile
        try {
            if (wanted.isEmpty()) throw IOException("no files to download for " + voice.key)
            // NO NETWORK, SAID AT ONCE: otherwise the first thing the app learns about being offline is the connect
            // timeout, and it then says "Check the internet connection" after making a blind user wait. Asked BEFORE
            // the folder exists, so a download that never started leaves nothing behind.
            if (!online(ctx)) throw OfflineException()
            dir.mkdirs()
            // ROOM FOR THE VOICE, ASKED BEFORE IT IS FETCHED: 75 MB is long enough that downloading it and then saying
            // "not enough storage" wastes the user's time and data both.
            if (!roomFor(ctx, total)) throw NoRoomException()
            // THE MARKER GOES FIRST ONLY WHEN THERE IS NOTHING TO KEEP. A folder without it is a folder no voice is read
            // from, so taking it away from a voice that already speaks would silence it for the length of the download.
            if (!keep) markerFile(ctx, voice.key).delete()
            var done = 0L
            for (info in wanted) {
                fetch(voice, info, File(dir, info.path), done, total)
                done += info.size.coerceAtLeast(0L)
            }
            // ONE WEIGHTS FILE, AND IT IS THE CHOSEN TIER'S (main, 2027-01-01: "the loader prefers q8 when both are
            // present, and that trap is the reason"). The other tiers go only once every byte of this one is on the
            // phone, so a switch that fails partway leaves the folder as it was.
            for ((name, file) in voice.tiers) if (name != tier) File(dir, file).delete()
            writeMarker(ctx, voice)
        } catch (ex: Throwable) {
            // UNDO ONLY WHAT THIS DOWNLOAD ADDED when the folder already spoke: the voice he had stays playable, and a
            // download that failed costs him the bytes and not the voice.
            if (keep) dir.listFiles()?.forEach { f -> if (f.name !in before) f.delete() } else dir.deleteRecursively()
            throw ex
        }
    }

    // The marker LAST: a folder without it is a folder no voice is ever read from, whatever it holds.
    private fun writeMarker(ctx: Context, voice: Voice) {
        val dest = markerFile(ctx, voice.key)
        val part = File(dest.parentFile, dest.name + ".part")
        part.writeText(phononJson.encodeToString(PhononMarker.serializer(), PhononMarker(voice.base, voice.entry)))
        try { okio.FileSystem.SYSTEM.atomicMove(part.toOkioPath(), dest.toOkioPath()) }
        catch (ex: IOException) { part.delete(); throw IOException("could not save " + dest.name, ex) }
    }

    // ----- the transport ----------------------------------------------------

    // Configured, not yet connected: the first call that needs the answer (responseCode) connects. The two timeouts are
    // the numbers Piper's transport already uses - 20 s is a handshake, 30 s survives a long silence on a mobile link
    // carrying tens of megabytes, and every read checks cancellation per 64 KiB, so only a connection that has stopped
    // is cut.
    private const val CONNECT_TIMEOUT_MS = 20_000
    private const val READ_TIMEOUT_MS = 30_000
    private fun open(url: String): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = CONNECT_TIMEOUT_MS
        conn.readTimeout = READ_TIMEOUT_MS
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("Accept-Encoding", "identity")
        return conn
    }
    private fun answered(conn: HttpURLConnection, url: String): HttpURLConnection {
        val code = conn.responseCode
        if (code !in 200..299) { conn.disconnect(); throw HttpStatusException(code, url) }
        return conn
    }

    private fun sha256(): MessageDigest = MessageDigest.getInstance("SHA-256")

    private suspend fun fetch(voice: Voice, info: FileInfo, dest: File, before: Long, total: Long) {
        fetchFile(voice.key, voice.url(info.path), dest, info.size, info.sha256, sha256(), before, total, info.path)
    }

    // ONE FILE: opened, streamed into "<name>.part" while the digest and the bar advance, stopped when the job is
    // cancelled, then renamed into place ONLY if its size and its sha256 are the published ones.
    private suspend fun fetchFile(key: String, url: String, dest: File, size: Long, expected: String,
                                  digest: MessageDigest, before: Long, total: Long, label: String): Long {
        val part = File(dest.parentFile, dest.name + ".part")
        var received = 0L
        val conn = open(url)
        connections[key] = conn
        try {
            kotlin.coroutines.coroutineContext.ensureActive()
            answered(conn, url)
            // The platform's DigestInputStream feeds the digest as the bytes pass; the loop itself honours Cancel and
            // reports the progress.
            DigestInputStream(conn.inputStream, digest).use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var lastShown = 0L
                    while (true) {
                        kotlin.coroutines.coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        received += read
                        if (received - lastShown >= 256 * 1024) {
                            lastShown = received
                            downloadsFlow.update { it + (key to Progress(before + received, total)) }
                        }
                    }
                }
            }
        } finally { connections.remove(key, conn); conn.disconnect() }
        val hash = digest.digest().toByteString().hex()
        // FEWER BYTES THAN PUBLISHED IS THE CONNECTION: the body ended early, and "the downloaded file was damaged"
        // would send the user looking at the file instead of at the network. More bytes than published, or the right
        // size with the wrong hash, is a damaged file.
        if (size >= 0 && received < size) {
            part.delete()
            throw ShortBodyException(label + ": the connection ended after " + received + " of " + size + " bytes")
        }
        if ((size >= 0 && received != size) || (expected.isNotEmpty() && !hash.equals(expected, ignoreCase = true))) {
            part.delete()
            throw BadFileException(label + ": " + received + " bytes, SHA-256 " + hash)
        }
        try { okio.FileSystem.SYSTEM.atomicMove(part.toOkioPath(), dest.toOkioPath()) }
        catch (ex: IOException) { part.delete(); throw IOException("could not save " + dest.name, ex) }
        downloadsFlow.update { it + (key to Progress(before + received, total)) }
        return received
    }

    // ----- what went wrong, and the room and the link -----------------------

    // The three kinds of failure the transport can tell apart, plus the two it refuses before it starts.
    private class OfflineException : IOException("no network")
    private class NoRoomException : IOException("not enough free storage")
    private class HttpStatusException(code: Int, url: String) : IOException("HTTP " + code + " for " + url)
    private class ShortBodyException(message: String) : IOException(message)
    private class BadFileException(message: String) : IOException(message)

    // What a failed download says, from the exception that ended it. The six sentences are Phonon's own resources, so
    // the two engines' wording can move apart without either one changing the other's message.
    fun failureKey(ex: Throwable): Int = when {
        ex is OfflineException -> R.string.phonon_failed_offline
        ex is NoRoomException -> R.string.phonon_failed_storage
        ex is BadFileException -> R.string.phonon_failed_damaged
        ex is HttpStatusException -> R.string.phonon_failed_status
        ex is ShortBodyException -> R.string.phonon_failed_partway
        noSpace(ex) -> R.string.phonon_failed_storage
        else -> R.string.phonon_failed_network
    }

    // WHETHER THE PHONE CAN REACH THE INTERNET, asked of the platform: NET_CAPABILITY_VALIDATED is its own answer to
    // "does traffic actually leave this phone", so a Wi-Fi with no route or a captive portal's sign-in page is not
    // online. No answer is no verdict.
    private fun online(ctx: Context): Boolean {
        val manager = ctx.getSystemService<ConnectivityManager>() ?: return true
        val network = manager.activeNetwork ?: return false
        val caps = manager.getNetworkCapabilities(network) ?: return false
        return hasInternet(caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
    }
    fun hasInternet(internet: Boolean, validated: Boolean): Boolean = internet && validated

    // THE GUESS IS GONE (minSdk 26): the allocation call is always there, so the only remaining uncertainty is the call
    // itself throwing, and that answers TRUE - the download is attempted and fails with its own message. Refusing on a
    // guess is the worse outcome: it tells the reader there is no room when nobody measured the disk.
    private fun roomFor(ctx: Context, bytes: Long): Boolean {
        if (bytes <= 0L) return true
        return try { allocate26(ctx, root(ctx), bytes) } catch (_: Exception) { true }
    }
    private fun allocate26(ctx: Context, dir: File, bytes: Long): Boolean {
        val storage = ctx.getSystemService<StorageManager>() ?: throw IOException("no StorageManager")
        val uuid = storage.getUuidForPath(dir)
        if (storage.getAllocatableBytes(uuid) < bytes) return false
        storage.allocateBytes(uuid, bytes)
        return true
    }

    // A write that failed for want of space: ENOSPC, wherever it is in the causes.
    private fun noSpace(ex: Throwable): Boolean {
        var at: Throwable? = ex
        while (at != null) {
            if (at is android.system.ErrnoException && at.errno == android.system.OsConstants.ENOSPC) return true
            at = at.cause
        }
        return false
    }

    fun cancel(key: String) {
        jobs[key]?.cancel()
        val conn = connections[key] ?: return
        scope.launch { conn.disconnect() }
    }

    // ----- the folders ------------------------------------------------------

    private fun root(ctx: Context): File = File(ctx.filesDir, "phonon")
    private fun voicesDir(ctx: Context): File = File(root(ctx), "voices")
    // Internal: PhononEngine loads the model from this folder (it is the voice).
    // THE FOLDER BELONGS TO THE CHECKPOINT, NOT TO THE REQUEST (2027-01-01): a request's key may carry a voice's name
    // after a colon (phononKey), and the folder is still the checkpoint's - the voice's own file lives in catalog/. The
    // emulator found this as "no Phonon voice folder for phonon/models/phonon-31m-en:dGyGDKo2osj7h3s7": the engine was
    // looking in a folder named after the voice.
    internal fun voiceDir(ctx: Context, key: String): File = File(voicesDir(ctx), voiceFolder(phononCheckpointOf(key)))
    // WHERE A CATALOG VOICE'S ONE FILE LIVES: files/phonon/catalog/<id>.safetensors. Its own folder, because it is not
    // a checkpoint and nothing about the folder layout above applies to it.
    internal fun catalogDir(ctx: Context): File = File(root(ctx), "catalog")
    // ONE PLACE THE FILE'S PATH IS BUILT: the install writes here, and the engine reads the same path when a request
    // names this voice. A second spelling of it would be a voice that installs and then cannot be found.
    internal fun catalogFile(ctx: Context, id: String): File = File(catalogDir(ctx), id + ".safetensors")

    /** Download one catalog voice and hand back the file, ready for ptts_add_voice.
     *
     *  The transport is the one every other download in this file uses: refuse without a network, ask for the room,
     *  stream into "<name>.part", check the size and the sha256, then rename into place. A voice is 256 KB, so this is
     *  one fetch rather than a loop, but every rule about what the phone is left with is the same rule.
     */
    internal suspend fun installCatalogVoice(ctx: Context, voice: PhononCatalogVoice, base: String): File {
        val dir = catalogDir(ctx)
        val dest = catalogFile(ctx, voice.id)
        if (dest.isFile && dest.length() == voice.sizeBytes) return dest
        if (!online(ctx)) throw OfflineException()
        dir.mkdirs()
        if (!roomFor(ctx, voice.sizeBytes)) throw NoRoomException()
        try {
            fetchFile(voice.id, base + voice.file, dest, voice.sizeBytes, voice.sha256Digest, sha256(), 0L,
                voice.sizeBytes, voice.file.substringAfterLast('/'))
        } catch (ex: Throwable) {
            dest.delete()
            throw ex
        }
        return dest
    }

    private fun markerFile(ctx: Context, key: String): File = File(voiceDir(ctx, key), MARKER)
}
