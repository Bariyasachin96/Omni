package com.sachinbaria.easyvoice

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.storage.StorageManager
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import androidx.core.net.toUri
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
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
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okio.ByteString.Companion.toByteString
import okio.Path.Companion.toOkioPath
import okio.blackholeSink
import okio.buffer

// ==========================================================================
//  THE INBUILT PIPER VOICES: which exist, and which are on the phone. The catalogue is one asset,
//  piper/voices.json, so the list is never read from the network; a voice is two files under
//  files/piper/voices/<key>/, with voice.json written LAST so an unfinished download is never used.
//  ENGINE IS NOT A PACKAGE, and no TextToSpeech client may ever be built for it (see ENGINE).
//  The rest: CODE_NOTES, "the inbuilt Piper voices".
// ==========================================================================
object PiperVoices {
    // DERIVED FROM THE APP'S OWN ID, and the exact string must not change: it is stored in users' settings as a
    // language's engine (PiperVoicesTest pins it). A NAME in the voice rows, never a package - a TextToSpeech
    // client built for it would find nothing and fall back to the default engine, which is Easy Voice itself.
    val ENGINE: String = BuildConfig.APPLICATION_ID + ".piper"
    const val ENGINE_NAME = "Piper"

    // The catalogue is ours and ships with the app, built by tools/verify/voicecatalogue/make.py from the fp16
    // manifest: every voice we host as a weight-only float16 file, with the size and sha256 of both files a
    // download fetches. Nothing about the list is read from the network. A voice's key is still the name it is
    // known by everywhere - its folder, its row, its variant.
    private const val ASSET = "piper/voices.json"
    // A voice's files' base when its entry carries none: a marker written before
    // 2026-11-25, when every voice came from rhasspy's catalogue.
    private const val LEGACY_SOURCE = "https://huggingface.co/rhasspy/piper-voices/resolve/main/"

    // Voices phonemised by a frontend this app does not have. Piper has eSpeak NG ("espeak"), codepoints
    // ("text") and, since piper1-gpl 1.7, one frontend per language eSpeak cannot read: Japanese (OpenJTalk),
    // Thai (TLTK), pinyin (g2pW) and Hebrew (Nakdimon). We have eSpeak NG, pinyin, Lithuanian's substitution and,
    // since 2026-12-26, Hebrew (Nakdimon.kt + HebrewRules.kt), so a voice whose config names ja or th is not
    // offered; a download reads the config itself, before the model, for a voice added to the catalogue later.
    // LITHUANIAN AND HEBREW ARE NOT IN THIS LIST: CODE_NOTES, "phoneme types".
    private val OTHER_PHONEMIZER_FAMILIES = setOf("ja", "th")
    // The phoneme types this app phonemises itself: Piper's own two, Lithuanian's substitution, pinyin's own
    // frontend and Hebrew's (a model and a rule set, both in this tree's terms).
    private val SPOKEN_PHONEME_TYPES = setOf("espeak", "text", "lithuanian", "pinyin", "hebrew")

    // Whether this app can phonemise a voice whose config says this: PiperEngine's guard and a download ask it.
    @JvmStatic fun spokenPhonemeType(type: String): Boolean = type in SPOKEN_PHONEME_TYPES

    // A file of a voice: its path in its source, its size, and the hash it is checked by (MD5, SHA-256, or git's
    // blob SHA-1 for a single voice's small config).
    class FileInfo(val path: String, val size: Long, val md5: String, val sha256: String = "", val gitSha1: String = "")

    class Voice(val key: String, val name: String, val quality: String, val code: String, val family: String,
                val nameEnglish: String, val nameNative: String, val countryEnglish: String,
                val numSpeakers: Int, val files: List<FileInfo>, val entry: PiperCatalogueEntry,
                val base: String, previewPath: String?) {
        val model: FileInfo? = files.firstOrNull { it.path.endsWith(".onnx") }
        val config: FileInfo? = files.firstOrNull { it.path.endsWith(".onnx.json") }
        val locale: Locale = localeOfCode(code, family)
        // An absolute https address in the catalogue; a path beside the model in a marker written before
        // 2026-12-23. The scheme test is the platform's - startsWith("http") accepted "httpfoo" and "http://" alike.
        val previewUrl: String? = previewPath?.let { if (it.toUri().scheme == "https") it else url(it) }
        // THE HEBREW VOICE'S DOWNLOAD IS THREE FILES, NOT TWO (2026-12-26): its frontend is a second model (Nakdimon,
        // 21.3 MB) fetched with it, so the size the screen shows, the space the phone is asked for and the progress
        // bar all count it. The model is not one of the entry's files - it is shared by every Hebrew voice and lives
        // beside the voices, not inside one - so it is added here rather than in the catalogue.
        val downloadSize: Long = (model?.size ?: 0L) + (config?.size ?: 0L) +
            (if (family == "he") Nakdimon.SIZE else 0L)
        // A voice with several speakers: each speaker's name and id from its speaker_id_map. Empty for one.
        val speakers: List<Pair<String, Long>> = if (numSpeakers <= 1) emptyList() else
            entry.speakerIdMap.entries.filter { it.value >= 0 }.map { it.key to it.value }.sortedBy { it.second }
        // A file's address: each part percent-encoded by Uri.Builder, which does the joining too. It keeps the
        // base's scheme, host and path apart instead of adding two strings, so a trailing slash or a query
        // cannot run a path together with it.
        fun url(path: String): String {
            // toUri(), NOT Uri.parse: the same conversion, and the call lint asks for with warningsAsErrors on.
            val builder = base.toUri().buildUpon()
            for (part in path.split('/')) if (part.isNotEmpty()) builder.appendPath(part)
            return builder.build().toString()
        }
    }

    // Norwegian's voices are Bokmål ("nb") and Filipino's are "fil", so they join those rows, as Android's voices
    // and detected text do (IsoCodes: no -> nob, tl -> fil).
    @JvmStatic fun localeOfCode(code: String, family: String): Locale {
        val parts = code.split('_')
        val language = when {
            family == "no" || parts[0] == "no" -> "nb"
            family == "tl" || parts[0] == "tl" -> "fil"
            else -> parts[0]
        }
        return localeOf(language, parts.getOrElse(1) { "" })
    }

    // ----- the catalog ----------------------------------------------------

    // The catalogue as the asset holds it: an entry carries its own base and recording, so there is nothing to
    // fall back to and no base to impose.
    @JvmStatic fun parseCatalog(text: String): List<Voice> {
        val root = piperJson.decodeFromString(MapSerializer(String.serializer(), JsonElement.serializer()), text)
        val out = ArrayList<Voice>(root.size)
        for ((_, element) in root) {
            // ONE BROKEN ENTRY IS SKIPPED, NOT FATAL (PiperJson's header): the org.json version
            // answered null here and the list went on, and a list of no voices is a screen this
            // app's user cannot get past.
            val entry = try { piperJson.decodeFromJsonElement(PiperCatalogueEntry.serializer(), element) }
                        catch (_: Exception) { continue }
            val voice = parseEntry(entry) ?: continue
            if (!speakable(voice)) continue
            out.add(voice)
        }
        out.sortBy { it.key }
        return out
    }

    private fun speakable(voice: Voice): Boolean =
        voice.family !in OTHER_PHONEMIZER_FAMILIES && voice.model != null && voice.config != null

    // A KEY IS A PLAIN NAME. It is a folder on the phone and Delete removes the folder whole, so a path separator,
    // NUL, "." or ".." - or "#", which splits a variant (keyOf) - makes the entry unusable.
    private fun plainName(name: String): Boolean =
        name.isNotEmpty() && name != "." && name != ".." && name.none { it == '/' || it == '\\' || it == '\u0000' }

    private fun parseEntry(entry: PiperCatalogueEntry): Voice? = try {
        val key = entry.key
        require(plainName(key) && SPEAKER_MARK !in key) { "unusable key" }
        val language = entry.language
        val files = ArrayList<FileInfo>(entry.files.size)
        for ((path, info) in entry.files) {
            files.add(FileInfo(path, info.sizeBytes, info.md5Digest, info.sha256Digest, info.gitSha1))
        }
        val base = entry.base.ifEmpty { LEGACY_SOURCE }
        val model = files.firstOrNull { it.path.endsWith(".onnx") }
        val preview = entry.preview.ifEmpty { model?.let { it.path.substringBeforeLast('/') + "/samples/speaker_0.mp3" } ?: "" }
        Voice(key, entry.name, entry.quality,
            language.code, language.family,
            language.nameEnglish, language.nameNative,
            language.countryEnglish, entry.numSpeakers, files, entry,
            base, preview.ifEmpty { null })
    } catch (_: Exception) { null }

    // The catalogue as read from the asset. null until the first read answers.
    private val catalogFlow = MutableStateFlow<List<Voice>?>(null)
    val catalog: StateFlow<List<Voice>?> = catalogFlow.asStateFlow()
    // true when the asset could not be read: a build that shipped without it, or a list that parsed to nothing. The
    // screen says so rather than showing an empty list as if the app had no voices.
    private val catalogFailedFlow = MutableStateFlow(false)
    val catalogFailed: StateFlow<Boolean> = catalogFailedFlow.asStateFlow()
    @Volatile private var catalogJob: Job? = null

    // Downloads and the catalog read run here, not in a screen's scope: a voice keeps downloading when the screen is
    // turned or left.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun root(ctx: Context): File = File(ctx.filesDir, "piper")
    private fun voicesDir(ctx: Context): File = File(root(ctx), "voices")
    @JvmStatic fun voiceDir(ctx: Context, key: String): File = File(voicesDir(ctx), key)
    @JvmStatic fun modelFile(ctx: Context, key: String): File = File(voiceDir(ctx, key), "$key.onnx")
    @JvmStatic fun configFile(ctx: Context, key: String): File = File(voiceDir(ctx, key), "$key.onnx.json")
    // WHAT A VOICE'S FRONTEND IS, READ FROM ITS OWN CONFIG AND KEPT (2026-12-28). The speaking path asks this once
    // per chunk of a reading that may have to route a run the voice cannot say (ScriptRoute), and a config is a few
    // kilobytes of JSON with a large id map: it is parsed once per voice per process, keyed by the file's own size
    // and time so a re-downloaded voice is read again. null: no config on the phone, or it cannot be read, and the
    // caller then leaves the text alone rather than guessing what the voice can say.
    private val phonemeTypes = java.util.concurrent.ConcurrentHashMap<String, Pair<String, String>>()
    @JvmStatic fun phonemeTypeOf(ctx: Context, key: String): String? {
        val file = configFile(ctx, key)
        if (!file.isFile) return null
        val stamp = file.length().toString() + "@" + file.lastModified()
        phonemeTypes[key]?.let { if (it.first == stamp) return it.second }
        return try {
            val type = phonemeType(piperConfig(file.readText()))
            phonemeTypes[key] = Pair(stamp, type)
            type
        } catch (_: Exception) { null }
    }
    private fun markerFile(ctx: Context, key: String): File = File(voiceDir(ctx, key), "voice.json")
    // A voice split for streaming (PiperSplit): its two halves, and split.json written last, saying they were checked.
    @JvmStatic fun encoderFile(ctx: Context, key: String): File = File(voiceDir(ctx, key), "$key.encoder.onnx")
    @JvmStatic fun decoderFile(ctx: Context, key: String): File = File(voiceDir(ctx, key), "$key.decoder.onnx")
    // THE ENCODER'S PRE-OPTIMISED COPY, AND THE STAMP THAT SAYS WHICH RUNTIME WROTE IT: opening it skips the
    // optimisation pass (measured 85-89 ms sooner, latents BIT-IDENTICAL to the .onnx's), and a file serialised by
    // another ONNX Runtime is never read - the .onnx is used instead. CODE_NOTES, PIPERVOICES SLICE ADX.
    @JvmStatic fun encoderOrtFile(ctx: Context, key: String): File = File(voiceDir(ctx, key), "$key.encoder.ort")
    // THE TEMP IT IS WRITTEN TO MUST STILL END IN `.ort` - DO NOT RENAME IT: ONNX Runtime picks its parser from the
    // file name, and a flatbuffer called `....ort.part` was handed to the protobuf reader and failed with
    // ORT_INVALID_PROTOBUF. The write was never broken; the name was. CODE_NOTES, PIPERVOICES SLICE ADY.
    @JvmStatic fun encoderOrtPartFile(ctx: Context, key: String): File = File(voiceDir(ctx, key), "$key.encoder.part.ort")
    private fun encoderOrtStampFile(ctx: Context, key: String): File = File(voiceDir(ctx, key), "encoder.ort.runtime")
    @JvmStatic fun encoderOrtIsCurrent(ctx: Context, key: String, runtime: String): Boolean =
        encoderOrtFile(ctx, key).isFile &&
            (try { encoderOrtStampFile(ctx, key).readText().trim() == runtime } catch (_: Exception) { false })
    // The stamp goes with the copy: a copy whose stamp is gone is never read, so deleting the stamp retires it.
    @JvmStatic fun forgetEncoderOrt(ctx: Context, key: String) {
        try { encoderOrtStampFile(ctx, key).delete() } catch (_: Exception) {}
    }
    @JvmStatic fun markEncoderOrt(ctx: Context, key: String, runtime: String) {
        try { encoderOrtStampFile(ctx, key).writeText(runtime) } catch (_: Exception) {}
    }
    // WHICH VOICE HOLDS THE ONE COPY (PiperEngine's budget): read from the disk, because the voice that owns it may
    // not have been loaded in this process yet - and a process that speaks Hindi first must still know that the copy
    // on the phone belongs to English, or it would evict a copy it never used.
    @JvmStatic fun encoderOrtOwner(ctx: Context, runtime: String): String? {
        val dirs = voicesDir(ctx).listFiles() ?: return null
        for (dir in dirs) {
            val key = dir.name
            if (encoderOrtIsCurrent(ctx, key, runtime)) return key
        }
        return null
    }
    // THE FILE A SPLIT VOICE'S ENCODER IS OPENED FROM: the pre-optimised copy when this runtime wrote it, else the .onnx.
    @JvmStatic fun encoderSessionFile(ctx: Context, key: String, runtime: String): File =
        if (encoderOrtIsCurrent(ctx, key, runtime)) encoderOrtFile(ctx, key) else encoderFile(ctx, key)
    @JvmStatic fun splitInfoFile(ctx: Context, key: String): File = File(voiceDir(ctx, key), "split.json")

    // A checked split: the loudest raw sample of the check, and whether the latent is float16.
    class SplitInfo(val peak: Float, val float16: Boolean)

    // A split made by another version is not used, and a voice whose split failed this version's check is not retried.
    private const val SPLIT_VERSION = 1

    @JvmStatic fun splitInfo(ctx: Context, key: String): SplitInfo? {
        val info = splitInfoFile(ctx, key)
        if (!info.isFile || !encoderFile(ctx, key).isFile || !decoderFile(ctx, key).isFile) return null
        return try {
            val json = piperJson.decodeFromString(PiperSplitJson.serializer(), info.readText())
            if (json.version != SPLIT_VERSION) null else SplitInfo(json.peak.toFloat(), json.float16)
        } catch (_: Exception) { null }
    }

    @JvmStatic fun writeSplitInfo(ctx: Context, key: String, info: SplitInfo) {
        val tmp = File(voiceDir(ctx, key), "split.json.part")
        tmp.writeText(piperJson.encodeToString(PiperSplitJson.serializer(),
            PiperSplitJson(SPLIT_VERSION, info.peak.toDouble(), info.float16)))
        // THE MOVE INTO PLACE IS THE LIBRARY'S (2026-12-27): okio's atomicMove uses java.nio.file's
        // Files.move(ATOMIC_MOVE) where the platform has it (API 26 and above) and renameTo below that, and
        // answers by throwing instead of with a boolean; the .part file is deleted and the same message
        // thrown, as the boolean version did. CODE_NOTES, "the voice install".
        try { okio.FileSystem.SYSTEM.atomicMove(tmp.toOkioPath(), splitInfoFile(ctx, key).toOkioPath()) }
        catch (ex: IOException) { tmp.delete(); throw IOException("could not write split.json", ex) }
    }

    private fun splitFailedFile(ctx: Context, key: String): File = File(voiceDir(ctx, key), "split.failed")
    @JvmStatic fun splitFailed(ctx: Context, key: String): Boolean =
        try { splitFailedFile(ctx, key).readText().trim() == SPLIT_VERSION.toString() } catch (_: Exception) { false }
    @JvmStatic fun markSplitFailed(ctx: Context, key: String) {
        try { splitFailedFile(ctx, key).writeText(SPLIT_VERSION.toString()) } catch (_: Exception) {}
    }

    // A whole model this build's ONNX Runtime has opened (PiperEngine.checkOpens): not asked again until the build changes.
    private fun opensFile(ctx: Context, key: String): File = File(voiceDir(ctx, key), "opens")
    @JvmStatic fun opensWith(ctx: Context, key: String, runtime: String): Boolean =
        try { opensFile(ctx, key).readText().trim() == runtime } catch (_: Exception) { false }
    @JvmStatic fun markOpens(ctx: Context, key: String, runtime: String) {
        try { opensFile(ctx, key).writeText(runtime) } catch (_: Exception) {}
    }

    // The text a split is checked with: Piper's own test sentence for the language, else the language's own name.
    @JvmStatic fun calibrationText(ctx: Context, key: String): String {
        val voice = installedVoice(ctx, key) ?: return "a"
        return sample(ctx, voice.locale).ifEmpty { voice.nameNative }.ifEmpty { voice.nameEnglish }.ifEmpty { "a" }
    }

    // THE LIST A SCREEN SHOWS: the asset, read once. There is nothing to fetch and nothing to save, so it answers on
    // a phone that has never been online; the only way it fails is an asset this build did not ship, which
    // catalogFailed says rather than showing an empty list.
    @JvmStatic fun loadCatalog(context: Context) {
        val ctx = context.applicationContext
        if (catalogFlow.value != null || catalogJob?.isActive == true) return
        catalogFailedFlow.value = false
        catalogJob = scope.launch {
            try {
                val text = ctx.assets.open(ASSET).use { it.reader().readText() }
                val voices = parseCatalog(text)
                if (voices.isEmpty()) throw IOException("the voice list is empty")
                catalogFlow.value = voices
            } catch (ex: Exception) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper voice list: " + ex.toString())
                catalogFailedFlow.value = true
            }
        }
    }

    // Configured, not yet connected: the first call that needs the answer (responseCode, answered) connects.
    // THE TWO TIMEOUTS ARE THIS APP'S OWN NUMBERS (J-42, 2026-12-23), not a platform default: 20 s is a handshake, 30 s
    // survives a long silence on a mobile link carrying tens of megabytes, and every read checks cancellation per
    // 64 KiB, so only a connection that has stopped is cut. CODE_NOTES, PIPERVOICES SLICE AEF.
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

    // ----- the voices on the phone ----------------------------------------

    private val installedFlow = MutableStateFlow<List<Voice>?>(null)
    // The keys of the downloaded voices, for the screen (null until first read).
    val installedVoices: StateFlow<List<Voice>?> = installedFlow.asStateFlow()

    @JvmStatic fun installed(ctx: Context): List<Voice> {
        installedFlow.value?.let { return it }
        return readInstalled(ctx).also { installedFlow.value = it }
    }
    // A VOICE CAN BE WRITTEN OUTSIDE THE DOWNLOADER, AND THEN THIS LIST HAS TO BE TOLD: installed() caches its answer
    // for the life of the process and only the downloader, the delete path and adopt refresh it, so a voice written any
    // other way (adopt, or a test that writes its files) stays invisible and the app refuses a language it can speak.
    // This is that refresh, public, and it changes nothing unless called. CODE_NOTES, PIPERVOICES SLICE AEG.
    @JvmStatic fun refreshInstalled(ctx: Context) { changed(ctx) }

    private fun readInstalled(ctx: Context): List<Voice> {
        val out = ArrayList<Voice>()
        // A LISTING THAT FAILS IS REPORTED AS "NO VOICES": listFiles() answers null when it cannot read the directory,
        // and this returns an empty list - a statement about the world rather than about the read - so the cache records
        // "the user has none", InAppVoices.hasVoices answers false and the app refuses a language it can speak, until the
        // next download, delete or process start refreshes it. Narrow and self-healing, but anything that treats an
        // empty list as "the user has no voices" should know the difference. CODE_NOTES, PIPERVOICES SLICE ADW.
        val dirs = voicesDir(ctx).listFiles() ?: return out
        for (dir in dirs) {
            if (!dir.isDirectory) continue
            val key = dir.name
            if (!finished(ctx, key)) continue
            val voice = try { parseEntry(piperEntry(markerFile(ctx, key).readText())) } catch (_: Exception) { null } ?: continue
            if (voice.key != key) continue
            out.add(voice)
        }
        out.sortBy { it.key }
        return out
    }

    // A voice's folder holds a voice that can be read: its entry (voice.json, written LAST), its config, and the
    // whole model or the two halves it was split into. The list above and the clean-up below ask the same question.
    private fun finished(ctx: Context, key: String): Boolean =
        markerFile(ctx, key).isFile && configFile(ctx, key).isFile &&
            (modelFile(ctx, key).isFile || splitInfo(ctx, key) != null)

    // FOLDERS NO VOICE WILL EVER BE READ FROM, deleted as the service starts: a download the process died in, or a
    // folder a split was still writing into when the voice was deleted - listed nowhere, so no Delete could reach it.
    // A voice downloading right now is never touched: decision and deletion are one step under filesLock, which a
    // download takes to register itself before its first file. CODE_NOTES, PIPERVOICES SLICE AEB.
    @JvmStatic fun deleteUnfinished(ctx: Context) {
        val dirs = voicesDir(ctx).listFiles() ?: return
        for (dir in dirs) {
            if (!dir.isDirectory) continue
            val key = dir.name
            synchronized(filesLock) {
                if (downloadsFlow.value.containsKey(key) || jobs.containsKey(key) || finished(ctx, key)) return@synchronized
                val bytes = dir.walkBottomUp().filter { it.isFile }.sumOf { it.length() }
                dir.deleteRecursively()
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper: an unfinished voice folder " + key + " deleted (" + bytes + " bytes)")
            }
        }
    }

    @JvmStatic fun isInstalled(ctx: Context, key: String): Boolean = installed(ctx).any { it.key == key }
    @JvmStatic fun installedVoice(ctx: Context, key: String): Voice? = installed(ctx).firstOrNull { it.key == key }

    // The voice a language set up on Piper speaks with: the variant it names when that voice is on the phone; else
    // ("*Default", or a voice deleted since) the first voice of its language and country, then of its language.
    @JvmStatic fun resolve(ctx: Context, locale: Locale, variant: String): Voice? {
        val voices = installed(ctx)
        val key = keyOf(variant)
        if (key.isNotEmpty()) voices.firstOrNull { it.key == key }?.let { return it }
        val lang = EngineFinder.iso3Of(locale)
        val country = EngineFinder.iso3CountryOf(locale)
        voices.firstOrNull { EngineFinder.iso3Of(it.locale) == lang && (country.isEmpty() || EngineFinder.iso3CountryOf(it.locale) == country) }?.let { return it }
        return voices.firstOrNull { EngineFinder.iso3Of(it.locale) == lang }
    }

    // The downloaded voices as the scan's voice rows: one per language and country, "*Default" first, as an engine's.
    @JvmStatic fun rows(ctx: Context): List<EngineFinder.ScanVoice> {
        val rows = LinkedHashMap<String, EngineFinder.ScanVoice>()
        for (voice in installed(ctx)) {
            val row = rows.getOrPut(voice.locale.toString()) {
                EngineFinder.ScanVoice(ENGINE, ENGINE_NAME, voice.locale, arrayListOf("*Default"))
            }
            if (voice.speakers.isEmpty()) { if (!row.variants.contains(voice.key)) row.variants.add(voice.key) }
            else for ((_, id) in voice.speakers) { val v = voice.key + SPEAKER_MARK + id; if (!row.variants.contains(v)) row.variants.add(v) }
        }
        return ArrayList(rows.values)
    }

    // A VOICE OF SEVERAL SPEAKERS (owner, 2026-11-25: "sare voices") is one variant per speaker: "<key>#<speaker id>"
    // (a key has no "#"), and the speaker is what the model's sid input is given.
    private const val SPEAKER_MARK = '#'
    @JvmStatic fun keyOf(variant: String): String = variant.substringBefore(SPEAKER_MARK)
    // The other half of the same format, beside the parse: a voice key plus the speaker the variant names, or the key
    // itself for a voice of one speaker. Nothing else in the tree writes this separator (2026-12-31).
    @JvmStatic fun keyWithSpeaker(key: String, speakerId: Long): String =
        if (speakerId < 0) key else key + SPEAKER_MARK + speakerId
    // The speaker a variant names, or -1 for the voice's own default.
    @JvmStatic fun speakerOf(variant: String): Long =
        if (SPEAKER_MARK in variant) variant.substringAfter(SPEAKER_MARK).toLongOrNull() ?: -1L else -1L

    // The recording of one speaker: rhasspy publishes one per speaker (samples/speaker_<id>.mp3), and the catalogue's
    // recording of a voice of several speakers is its first speaker's - the others are that file's name with the
    // speaker's id, which is how the publisher names them. One recording, or one speaker, plays it as it is.
    @JvmStatic fun previewUrlFor(voice: Voice, speaker: Long): String? {
        val url = voice.previewUrl ?: return null
        if (voice.speakers.isEmpty() || speaker < 0) return url
        val at = url.lastIndexOf("speaker_0.mp3")
        return if (at < 0) url else url.substring(0, at) + "speaker_" + speaker + ".mp3"
    }

    // A voice's name as the Voice setup screen's list shows it ("rohan, Medium"); any other engine's variant as it is.
    @JvmStatic fun variantLabel(ctx: Context, variant: String): String {
        val voice = installedFlow.value?.firstOrNull { it.key == keyOf(variant) } ?: return variant
        val label = ctx.getString(R.string.name_and_detail, voice.name, qualityLabel(ctx, voice.quality))
        val speaker = speakerOf(variant)
        val name = voice.speakers.firstOrNull { it.second == speaker }?.first ?: return label
        return ctx.getString(R.string.name_and_detail, label, ctx.getString(R.string.piper_speaker_named, name))
    }

    @JvmStatic fun qualityLabel(ctx: Context, quality: String): String = when (quality) {
        "x_low" -> ctx.getString(R.string.piper_quality_x_low)
        "low" -> ctx.getString(R.string.piper_quality_low)
        "medium" -> ctx.getString(R.string.piper_quality_medium)
        "high" -> ctx.getString(R.string.piper_quality_high)
        else -> quality
    }

    // THE TEST BUTTON'S SENTENCE: Piper's own test sentences (etc/test_sentences/<language>.txt, the first sentence
    // of each), shipped as piper/test_sentences.tsv - the engine's own sample, as every other engine's Test reads
    // its own (EngineSample). "" when there is none.
    @Volatile private var samples: Map<String, String>? = null
    @JvmStatic fun sample(ctx: Context, locale: Locale): String {
        val table = samples ?: try {
            ctx.assets.open("piper/test_sentences.tsv").bufferedReader().useLines { lines ->
                lines.mapNotNull { line -> line.split('\t', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
            }
        } catch (_: Exception) { emptyMap() }
        samples = table
        val family = installedFlow.value?.firstOrNull { it.locale == locale }?.family
        return table[family ?: ""] ?: table[locale.language] ?: table[if (locale.language == "nb") "no" else ""] ?: ""
    }

    // ----- downloading and deleting -----------------------------------------

    // A download in progress: bytes received of the total, and whether every byte is here and the voice is being made
    // ready to speak (its open check and, on a phone that never had it, eSpeak NG's data). ONE PROGRESS MODEL: the fetch
    // counts its own bytes into this map, and the screen and the notification both read it (2026-12-31).
    class Progress(val done: Long, val total: Long, val preparing: Boolean = false)
    private val downloadsFlow = MutableStateFlow<Map<String, Progress>>(emptyMap())
    val downloads: StateFlow<Map<String, Progress>> = downloadsFlow.asStateFlow()
    // Why the last download of a voice failed (a string resource), until it is tried again.
    private val failuresFlow = MutableStateFlow<Map<String, Int>>(emptyMap())
    val failures: StateFlow<Map<String, Int>> = failuresFlow.asStateFlow()
    // WHICH HALF OF THE SETUP FAILED, beside the sentence the person is shown: piper_failed_setup is one sentence for
    // six different things, and the screen is right to say the same thing about all of them - this is the record for
    // everything that is not a person, with nothing written to a log to get it (PiperEngine.SetupFailure).
    // CODE_NOTES, PIPERVOICES SLICE ADZ.
    private val setupFailuresFlow = MutableStateFlow<Map<String, String>>(emptyMap())
    val setupFailures: StateFlow<Map<String, String>> = setupFailuresFlow.asStateFlow()
    private val jobs = ConcurrentHashMap<String, Job>()
    // The connection a download is reading now, by voice, so Cancel can close it: a read blocked on a stalled network
    // ends only with its socket.
    private val connections = ConcurrentHashMap<String, HttpURLConnection>()

    // Held while a download registers itself, and while the clean-up decides on and deletes a folder: one never meets
    // the other halfway.
    private val filesLock = Any()

    // ONE DOWNLOAD OF A VOICE AT A TIME, UNTIL IT HAS ENDED (2026-12-16): "a job that is still active" was the wrong
    // test, because a cancelled download lives on until its read returns. ONE TRANSPORT SINCE 2026-12-31, AND IT IS
    // OURS: the owner chose the in-place fetch and the phone's downloader was deleted with everything that watched it.
    // What that cost is written where the transport is, below. MOBILE DATA IS ASKED, NOT REFUSED: CODE_NOTES, "one
    // download at a time".
    @JvmStatic fun download(context: Context, voice: Voice) {
        val ctx = context.applicationContext
        if (voice.downloadSize > METERED_ASK_BYTES && meteredNow(ctx) && !meteredAsked(ctx)) {
            meteredFlow.value = voice
            return
        }
        start(ctx, voice)
    }

    // The user said yes to the mobile-data question. The flag is set HERE, after the ask and only on a yes: a download
    // over mobile data is never started without having asked, and a yes is not asked about twice. A no sets nothing.
    @JvmStatic fun downloadAnyway(context: Context) {
        val voice = meteredFlow.value ?: return
        meteredFlow.value = null
        markMeteredAsked(context.applicationContext)
        start(context.applicationContext, voice)
    }

    // The user said no (or dismissed it): nothing is downloaded, nothing is left behind.
    @JvmStatic fun dismissMetered() {
        meteredFlow.value = null
    }

    private fun start(ctx: Context, voice: Voice) {
        // Both ways into a download pass here - download() and downloadAnyway() - so this is where the notice machinery
        // is started and the voice is named.
        startNotices(ctx)
        noteLabel(ctx, voice)
        // A SECOND TAP WHILE THIS ONE IS IN FLIGHT DOES NOTHING, and the fetch's own job map is the claim: it is taken
        // before the first byte and the folder is registered under filesLock before it exists.
        downloadInPlace(ctx, voice)
    }

    private fun downloadInPlace(ctx: Context, voice: Voice) {
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val dir = voiceDir(ctx, voice.key)
            // A VOICE THAT DOES NOT ARRIVE MUST LEAVE A LINE (owner, 2026-12-24): the catalogue offers more voices than
            // the phone can speak, and the difference was invisible - the download simply did not finish.
            try {
                val config = voice.config ?: throw IOException("no config")
                val model = voice.model ?: throw IOException("no model")
                // NO NETWORK, SAID AT ONCE (2026-12-24): otherwise the first thing the app learns about being offline is
                // the connect timeout, and it then says "Check the internet connection" after making a blind user wait.
                // Asked BEFORE the folder exists, so a download that never started leaves nothing behind.
                if (!online(ctx)) {
                    failuresFlow.update { it + (voice.key to R.string.piper_failed_offline) }
                    return@launch
                }
                dir.mkdirs()
                if (!roomFor(ctx, voice.downloadSize)) {
                    failuresFlow.update { it + (voice.key to R.string.piper_failed_storage) }
                    dir.deleteRecursively()
                    return@launch
                }
                markerFile(ctx, voice.key).delete()
                // The config first: it is small, and it says whether the voice can be spoken here before 60 MB are fetched.
                fetch(voice, config, configFile(ctx, voice.key), 0L)
                val type = phonemeType(piperConfig(configFile(ctx, voice.key).readText()))
                if (type !in SPOKEN_PHONEME_TYPES) {
                    failuresFlow.update { it + (voice.key to R.string.piper_failed_unsupported) }
                    dir.deleteRecursively()
                    return@launch
                }
                fetch(voice, model, modelFile(ctx, voice.key), config.size.coerceAtLeast(0L))
                // Every byte is here; the rest is installing it.
                if (!finishInstall(ctx, voice)) return@launch
            } catch (ex: CancellationException) {
                dir.deleteRecursively()
                throw ex
            } catch (ex: Exception) {
                dir.deleteRecursively()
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
        setupFailuresFlow.update { it - voice.key }
        // From here until the download ends the clean-up leaves the voice's folder alone: the entry is written under the
        // same lock the clean-up decides and deletes under, and the folder is not created until after this line.
        synchronized(filesLock) { downloadsFlow.update { it + (voice.key to Progress(0, voice.downloadSize)) } }
        job.start()
    }

    // The job first, then the connection: a fetch that registers after this read finds the job cancelled when it
    // checks, one registered before is closed (HttpURLConnection is OkHttp's; disconnect() closes the raw socket), and
    // it runs off the caller's thread because Cancel is a tap on the main one. ROOM FOR THE VOICE, ASKED BEFORE IT IS
    // FETCHED: a phone without the space used to download for minutes and then say "Check the internet connection",
    // the wrong advice. CODE_NOTES, PIPERVOICES SLICE AEC.
    // THE GUESS IS GONE (2026-12-29, minSdk 26): the free-space reading existed for phones without
    // allocateBytes, and it answered true when it could not read the disk either. With the floor at 26 the
    // allocation call is always there, so the only remaining uncertainty is the call itself throwing (a phone
    // with no StorageManager), and that still answers TRUE - the download is attempted and fails with its own
    // message. Refusing on a guess is the worse outcome: it tells the reader there is no room when nobody
    // measured the disk.
    private fun roomFor(ctx: Context, bytes: Long): Boolean {
        if (bytes <= 0L) return true
        val dir = root(ctx)
        return try { allocate26(ctx, dir, bytes) } catch (_: Exception) { true }
    }
    private fun allocate26(ctx: Context, dir: File, bytes: Long): Boolean {
        val storage = ctx.getSystemService<StorageManager>() ?: throw IOException("no StorageManager")
        val uuid = storage.getUuidForPath(dir)
        if (storage.getAllocatableBytes(uuid) < bytes) return false
        storage.allocateBytes(uuid, bytes)
        return true
    }
    // WHAT WENT WRONG, AS THREE DIFFERENT THINGS (2026-12-24): a 404, a body the network cut in half and a phone with no
    // network all said "Check the internet connection", so a blind user was told to check a connection that was fine.
    private class HttpStatusException(code: Int, url: String) : IOException("HTTP " + code + " for " + url)
    private class ShortBodyException(message: String) : IOException(message)

    // What a failed download says, from the exception that ended it: the three messages it already had (a damaged
    // file, a full disk, the network) and the three the platform can now tell apart (no network, a status, a short body).
    @JvmStatic fun failureKey(ex: Throwable): Int = when {
        ex is BadFileException -> R.string.piper_failed_damaged
        ex is HttpStatusException -> R.string.piper_failed_status
        ex is ShortBodyException -> R.string.piper_failed_partway
        noSpace(ex) -> R.string.piper_failed_storage
        else -> R.string.piper_failed_network
    }

    // WHETHER THE PHONE CAN REACH THE INTERNET, asked of the platform (2026-12-24). ConnectivityManager answers with
    // the network Android would use, and NET_CAPABILITY_VALIDATED is its own answer to "does traffic actually leave
    // this phone" - a Wi-Fi with no route, or a captive portal's sign-in page, is not online. No answer is no verdict.
    @JvmStatic fun online(ctx: Context): Boolean {
        val manager = ctx.getSystemService<ConnectivityManager>() ?: return true
        val network = manager.activeNetwork ?: return false
        val caps = manager.getNetworkCapabilities(network) ?: return false
        return hasInternet(caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
    }
    @JvmStatic fun hasInternet(internet: Boolean, validated: Boolean): Boolean = internet && validated

    // A write that failed for want of space: ENOSPC, wherever it is in the causes (FileOutputStream's IOException).
    private fun noSpace(ex: Throwable): Boolean {
        var at: Throwable? = ex
        while (at != null) {
            if (at is android.system.ErrnoException && at.errno == android.system.OsConstants.ENOSPC) return true
            at = at.cause
        }
        return false
    }

    @JvmStatic fun cancel(key: String) {
        jobs[key]?.cancel()
        val conn = connections[key] ?: return
        scope.launch { conn.disconnect() }
    }

    // The voice is unloaded first, and its folder is deleted after any split of it in flight (PiperEngine.forget).
    // THE ANSWER COMES BACK TO THE CALLER (2026-12-24): the delete waits for the engine to let the voice go and can
    // fail - the folder may not come off the phone - and it used to answer nothing, so the screen said "Deleted" first.
    @JvmStatic fun delete(context: Context, key: String, onDone: (Boolean) -> Unit = {}) {
        val ctx = context.applicationContext
        PiperEngine.forget(key) {
            try { voiceDir(ctx, key).deleteRecursively() }
            catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper voice " + key + " delete: " + ex.toString()) }
            // NAKDIMON GOES WITH THE LAST HEBREW VOICE (2026-12-26): 21.3 MB of frontend that no other voice uses, and
            // leaving it behind after the voice is gone is the same defect as a download that leaves a folder. The
            // engine lets go of its session FIRST, so the file is not deleted under an open model.
            if (Nakdimon.installed(ctx) && !hebrewInstalled(ctx)) {
                PiperEngine.forgetNakdimon()
                try { Nakdimon.dir(ctx).deleteRecursively() }
                catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Nakdimon delete: " + ex.toString()) }
            }
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Piper voice deleted: " + key }
            changed(ctx)
            onDone(!voiceDir(ctx, key).exists())
        }
    }

    // The phoneme type as Piper's PiperConfig.from_dict reads it: absent means eSpeak.
    @JvmStatic fun phonemeType(config: PiperConfigJson): String = config.phonemeType ?: "espeak"

    // A DOWNLOAD OVER THIS MUCH IS ASKED ABOUT ON A METERED CONNECTION BEFORE IT IS MADE (owner, 2026-12-30): a yes is
    // remembered, a no sets nothing, and the question is shown once rather than on every tap.
    private const val METERED_ASK_BYTES = 5L * 1024 * 1024

    private val meteredFlow = MutableStateFlow<Voice?>(null)
    val meteredWaiting: StateFlow<Voice?> = meteredFlow.asStateFlow()

    // ASKED ONCE, AND THE FLAG IS SET ONLY AFTER THE ASK (the file "metered-asked" in root()): a yes is not asked
    // about twice, and a no sets nothing, so the next tap asks again - nothing was downloaded, nothing was used.
    private fun meteredAsked(ctx: Context): Boolean = File(root(ctx), "metered-asked").isFile

    // BEST-EFFORT WORK: an Exception here is swallowed, because the caller re-reads the state this tried to write and a
    // failure costs a retry later. A CancellationException is NOT swallowed - it is how a coroutine is told to stop, and
    // runCatching was wrong here for exactly that reason (it catches Throwable), so the net is written out.
    private inline fun bestEffort(block: () -> Unit) {
        try {
            block()
        } catch (ex: CancellationException) {
            throw ex
        } catch (_: Exception) {
            return
        }
    }

    // A marker that cannot be written costs one more question, nothing else.
    private fun markMeteredAsked(ctx: Context) {
        bestEffort { root(ctx).mkdirs(); File(root(ctx), "metered-asked").writeText("") }
    }

    private fun meteredNow(ctx: Context): Boolean {
        val cm = ContextCompat.getSystemService(ctx, android.net.ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return !caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    // A DOWNLOAD THIS PROCESS NEVER STARTED IS NOTHING THIS PROCESS HAS TO FINISH (2026-12-31): with one transport the
    // fetch dies with the process and leaves no request behind, so the process-start pass is the shade-clearing alone -
    // a notification posted by a process that was killed has nothing that would ever cancel it. The androidx.startup
    // initializer still calls this, which is why the name stays.
    @JvmStatic fun reconcile(context: Context) {
        startNotices(context.applicationContext)
    }

    // ----- the app's own notification for a download (2026-12-24) ------------
    //
    // THE OWNER'S COMPLAINT, AND WHY THE NOTIFICATION MOVED INTO THIS FILE. While a voice downloaded, the only progress
    // outside the voices screen was the system downloader's notification: its tap opened the phone's Downloads screen,
    // and it listed the voice there as if Easy Voice had saved a file into the user's Downloads folder. Both requests
    // are hidden now and this is the notification - Easy Voice's own, one per voice, whose tap opens Easy Voice.
    // IT IS DRAWN FROM downloadsFlow AND NOWHERE ELSE, so it cannot disagree with the screen: a voice leaves that map
    // on the last line of every way a download can end, so a notification is cancelled by exactly one rule - its voice
    // is no longer in the map. That is why the cancel cannot be forgotten on a path: no path here cancels anything.
    @Volatile private var appContext: Context? = null
    private val noticeStarted = AtomicBoolean(false)
    private val noticeKeys = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())
    private val noticeLabels = ConcurrentHashMap<String, String>()

    // The voice in words, the same words the list and the screen use, recorded wherever a Voice is in hand: a pass that
    // resumes a download this process never started can run before the catalogue is on catalogFlow.
    private fun noteLabel(ctx: Context, voice: Voice) {
        bestEffort { noticeLabels[voice.key] = InAppVoices.fullLabel(ctx, voice) }
    }

    // Started from the two ways a download can begin (start) and from reconcile, which runs at every process start.
    // Once per process, on this class's own scope: the first call clears what a killed process left in the shade.
    private fun startNotices(ctx: Context) {
        val app = ctx.applicationContext
        appContext = app
        if (!noticeStarted.compareAndSet(false, true)) return
        scope.launch {
            // A NOTIFICATION OUTLIVES THE PROCESS THAT POSTED IT, and a process killed mid-download leaves one in the
            // shade that nothing will ever cancel. The next process start clears the tag before it draws the truth again.
            bestEffort { VoiceDownloadNotice.cancelAll(app) }
            downloadsFlow.collect { map -> bestEffort { syncNotices(app, map) } }
        }
    }

    private fun syncNotices(ctx: Context, map: Map<String, Progress>) {
        for ((key, progress) in map) {
            noticeKeys.add(key)
            showNotice(ctx, key, progress, progress.done)
        }
        // EVERY WAY A DOWNLOAD ENDS: the voice is not in the map any more.
        for (key in noticeKeys.toList()) {
            if (map.containsKey(key)) continue
            noticeKeys.remove(key)
            bestEffort { VoiceDownloadNotice.cancel(ctx, key) }
        }
    }

    private fun showNotice(ctx: Context, key: String, progress: Progress, done: Long) {
        val label = noticeLabels[key]
            ?: catalogFlow.value?.firstOrNull { it.key == key }?.let { InAppVoices.fullLabel(ctx, it) }
            ?: key
        if (progress.preparing) {
            bestEffort { VoiceDownloadNotice.show(ctx, key, label, null, ctx.getString(R.string.piper_preparing)) }
            return
        }
        val total = progress.total
        if (total <= 0L) {
            // No size to divide by: the notice says a download is happening rather than a number it cannot compute.
            bestEffort { VoiceDownloadNotice.show(ctx, key, label, null, ctx.getString(R.string.voice_download_waiting)) }
            return
        }
        // ROUNDED THE WAY THE SCREEN ROUNDS IT, so the notification and the row say the same number rather than two.
        val percent = (((done * 100) / total).toInt() / 10) * 10
        bestEffort {
            VoiceDownloadNotice.show(ctx, key, label, percent.coerceIn(0, 100),
                ctx.getString(R.string.piper_downloading,
                    java.text.NumberFormat.getPercentInstance().format(percent / 100.0)))
        }
    }

    // The catalogue for a process no screen has run in (the initializer): the asset itself, read where its answer is
    // needed rather than put on a flow and waited for.
    private fun catalogue(ctx: Context): List<Voice>? =
        try { parseCatalog(ctx.assets.open(ASSET).use { it.reader().readText() }) } catch (_: Exception) { null }

    // From "every byte is here" to "installed": the same steps whichever transport brought the bytes, so a voice
    // installed either way ends in the same state. The marker is written last, and only after the language's eSpeak
    // data is on the phone.
    private suspend fun finishInstall(ctx: Context, voice: Voice): Boolean {
        val dir = voiceDir(ctx, voice.key)
        downloadsFlow.update { it + (voice.key to Progress(voice.downloadSize, voice.downloadSize, preparing = true)) }
        // ONE READ OF THE CONFIG, NOT TWO (2026-12-28): the type below and eSpeak's voice name
        // further down were two parses of the same file, and they could disagree if it changed
        // between them.
        val config = piperConfig(configFile(ctx, voice.key).readText())
        val type = phonemeType(config)
        if (type !in SPOKEN_PHONEME_TYPES) {
            failuresFlow.update { it + (voice.key to R.string.piper_failed_unsupported) }
            dir.deleteRecursively()
            return false
        }
        // Whether ONNX Runtime can open the model at all: a voice it refuses is not installed to fail at every word.
        if (PiperEngine.cannotOpen(modelFile(ctx, voice.key))) {
            failuresFlow.update { it + (voice.key to R.string.piper_failed_unusable) }
            dir.deleteRecursively()
            return false
        }
        // THE HEBREW VOICE'S SECOND MODEL (2026-12-26): Nakdimon, without which its frontend cannot make a phoneme.
        // Fetched HERE, before the marker, so "Downloaded" is never said of a voice that cannot speak - the same rule
        // the eSpeak data below follows - and checked by the size and hash pinned in Nakdimon.kt the same way the
        // voice's own two files are checked. It is shared by every Hebrew voice and lives beside the voices, so a
        // phone that already has it fetches nothing.
        if (type == "hebrew" && !Nakdimon.installed(ctx)) fetchNakdimon(ctx, voice)
        // Opening it takes up to a second and asks nothing of the job: a Cancel pressed meanwhile is honoured here,
        // before the voice is marked installed.
        kotlin.coroutines.coroutineContext.ensureActive()
        // eSpeak NG's data for this voice's language, without which a voice of eSpeak phonemes cannot speak: its
        // language file and dictionary come from eSpeak NG's own repository and are checked here, so "Downloaded" is
        // never said of a voice that cannot speak yet - and English comes with every language. THE HEBREW VOICE IS ONE
        // OF THEM, WITH ENGLISH RATHER THAN HEBREW: its phonemes never reach eSpeak, but a Latin word inside its text is
        // said by eSpeak's English voice. CODE_NOTES, PIPERVOICES SLICE AEE.
        val espeak = config.espeak?.voice.orEmpty()
        if (type != "text") {
            val wanted = if (type == "hebrew") "en" else espeak.ifEmpty { voice.code.substringBefore('_').lowercase() }
            val why = PiperEngine.awaitLanguage(ctx, wanted)
            if (why != null) {
                failuresFlow.update { it + (voice.key to R.string.piper_failed_setup) }
                // The same sentence on the screen, and the half that failed on the record ("COMPILE:8");
                // PiperEngine.Setup.label().
                setupFailuresFlow.update { it + (voice.key to why.label()) }
                dir.deleteRecursively()
                return false
            }
        }
        kotlin.coroutines.coroutineContext.ensureActive()
        val tmp = File(dir, "voice.json.part")
        tmp.writeText(piperJson.encodeToString(PiperCatalogueEntry.serializer(), voice.entry))
        try { okio.FileSystem.SYSTEM.atomicMove(tmp.toOkioPath(), markerFile(ctx, voice.key).toOkioPath()) }
        catch (ex: IOException) { throw IOException("could not finish " + voice.key, ex) }
        changed(ctx)
        // Split for streaming now, before its first word (PiperEngine).
        PiperEngine.prepare(ctx, voice.key)
        return true
    }

    private class BadFileException(message: String) : IOException(message)

    // NAKDIMON, THE HEBREW VOICE'S FRONTEND MODEL (2026-12-26): one file, its size and sha256 pinned in Nakdimon.kt,
    // fetched with the voice. The machinery is the voice's own - the same connection helper, the same .part renamed
    // into place only after the hash checks, the same Cancel (the connection is registered under the voice's key, so
    // Cancel closes it), the same three failure kinds: a status, a body cut short, a file that does not check. Its
    // progress is the tail of the voice's own bar, because it is part of that download.
    private suspend fun fetchNakdimon(ctx: Context, voice: Voice) {
        val dest = Nakdimon.file(ctx)
        val dir = dest.parentFile ?: throw IOException("no folder for " + dest.name)
        dir.mkdirs()
        val total = voice.downloadSize
        val before = (total - Nakdimon.SIZE).coerceAtLeast(0L)
        val received = fetchFile(voice.key, Nakdimon.URL, dest, Nakdimon.SIZE, Nakdimon.SHA256,
            MessageDigest.getInstance("SHA-256"), before, total, dest.name)
        // The hash in this line is the published one, which the check inside fetchFile has just proved the file carries.
        EasyVoiceLogger.info(EasyVoiceLogger.TAG, "Nakdimon installed: " + received + " bytes, SHA-256 " + Nakdimon.SHA256)
    }

    // One file of a voice: fetched into "<name>.part", its size and hash checked against its source's, then renamed
    // into place.
    private suspend fun fetch(voice: Voice, info: FileInfo, dest: File, before: Long) {
        fetchFile(voice.key, voice.url(info.path), dest, info.size, expectedHash(info), digestFor(info),
            before, voice.downloadSize, info.path)
    }

    // ONE FETCH, WHICHEVER FILE IT IS (2026-12-28). A voice's config, its model and Nakdimon's frontend are the same
    // operation: open, check the status, stream to "<name>.part" while the digest and the bar advance, stop when the
    // job is cancelled, then rename into place only if the size and the hash are the published ones. That loop was
    // written out twice, once for a voice's file and once for Nakdimon's; it is one function now, and Cancel reaches
    // both through the same entry in `connections`.
    private suspend fun fetchFile(key: String, url: String, dest: File, size: Long, expected: String,
                                  digest: MessageDigest, before: Long, total: Long, label: String): Long {
        val part = File(dest.parentFile, dest.name + ".part")
        var received = 0L
        val conn = open(url)
        connections[key] = conn
        try {
            kotlin.coroutines.coroutineContext.ensureActive()
            answered(conn, url)
            // The platform's DigestInputStream feeds the digest as the bytes pass (2026-12-11; a digest.update of our
            // own did it in this loop). The loop itself stays: it honours Cancel and reports the progress.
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
        // FEWER BYTES THAN PUBLISHED IS THE CONNECTION (2026-12-16): the body ended early, and "The downloaded file
        // was damaged" sent the user looking at the file instead of the connection. More bytes than published, or the
        // right size with the wrong hash, is a damaged file.
        if (size >= 0 && received < size) {
            part.delete()
            throw ShortBodyException(label + ": the connection ended after " + received + " of " + size + " bytes")
        }
        if ((size >= 0 && received != size) || (expected.isNotEmpty() && !hash.equals(expected, ignoreCase = true))) {
            part.delete()
            throw BadFileException(label + ": " + received + " bytes, " + digest.algorithm + " " + hash)
        }
        try { okio.FileSystem.SYSTEM.atomicMove(part.toOkioPath(), dest.toOkioPath()) }
        catch (ex: IOException) { part.delete(); throw IOException("could not save " + dest.name, ex) }
        downloadsFlow.update { it + (key to Progress(before + received, total)) }
        return received
    }

    // A file's hash, as its source publishes it: MD5 (the two catalogs), SHA-256 (a single voice's model) or git's
    // blob SHA-1 (a single voice's small config), which covers a header and then the content.
    private fun digestFor(info: FileInfo): MessageDigest {
        val digest = MessageDigest.getInstance(when {
            info.md5.isNotEmpty() -> "MD5"
            info.sha256.isNotEmpty() -> "SHA-256"
            else -> "SHA-1"
        })
        if (info.md5.isEmpty() && info.sha256.isEmpty() && info.gitSha1.isNotEmpty()) digest.update(("blob " + info.size + "\u0000").toByteArray(Charsets.US_ASCII))
        return digest
    }
    private fun expectedHash(info: FileInfo): String = info.md5.ifEmpty { info.sha256 }.ifEmpty { info.gitSha1 }

    // Whether a file on the phone is exactly the published one: its size, and its hash when the source gives one.
    private fun matches(file: File, info: FileInfo): Boolean {
        if (info.size >= 0 && file.length() != info.size) return false
        val expected = expectedHash(info)
        if (expected.isEmpty()) return true
        return hexDigest(file, digestFor(info)).equals(expected, ignoreCase = true)
    }

    // A file's digest as hex: the platform's DigestInputStream feeds the digest, Kotlin's copyTo reads the file through
    // it into Okio's blackhole, and Okio's ByteString writes the hex (2026-12-11: a read loop and "%02x".format of our
    // own did both). PiperEngine checks the eSpeak NG dictionaries with it.
    @JvmStatic fun hexDigest(file: File, digest: MessageDigest): String {
        DigestInputStream(file.inputStream(), digest).use { input ->
            blackholeSink().buffer().outputStream().use { input.copyTo(it, 64 * 1024) }
        }
        return digest.digest().toByteString().hex()
    }

    // ----- voices downloaded with the sherpa-onnx build (2026-12-02) ---------
    // That build kept a Piper voice in files/sherpa/voices/<key>/ with sherpa-onnx's metadata APPENDED to the model, so
    // each such voice is taken back - cut to its published size, checked by its published hashes - and split at the
    // service's start; a "sherpa" plan of its own, a voice already here, or a file that does not check goes with that
    // folder. A DATED MIGRATION (J-42, 2026-12-23): retire it in the first build cut after 2027-03-23, and the debug
    // line below is the evidence - nothing adopted for months means the code is dead and the folders are gone.
    // CODE_NOTES, PIPERVOICES SLICE ADT.
    @JvmStatic fun adoptSherpaVoices(ctx: Context) {
        val dirs = File(ctx.filesDir, "sherpa/voices").listFiles() ?: return
        var adopted = 0
        for (dir in dirs) {
            try {
                if (!dir.isDirectory) continue
                val marker = File(dir, "voice.json")
                if (!marker.isFile) continue
                val element = piperJson.parseToJsonElement(marker.readText())
                // "sherpa" is not a field of a catalogue entry; it is the mark an older
                // build's adopted voice carried, so it is asked of the parsed element.
                if ((element as? JsonObject)?.containsKey("sherpa") == true) continue
                val voice = try { parseEntry(piperJson.decodeFromJsonElement(PiperCatalogueEntry.serializer(), element)) }
                            catch (_: Exception) { null } ?: continue
                if (voice.key != dir.name || !speakable(voice)) continue
                val modelInfo = voice.model ?: continue
                val configInfo = voice.config ?: continue
                val model = File(dir, voice.key + ".onnx")
                val config = File(dir, voice.key + ".onnx.json")
                if (!model.isFile || !config.isFile || modelInfo.size < 0 || model.length() < modelInfo.size) continue
                if (markerFile(ctx, voice.key).isFile) continue
                if (model.length() > modelInfo.size) java.io.RandomAccessFile(model, "rw").use { it.setLength(modelInfo.size) }
                if (!matches(config, configInfo) || !matches(model, modelInfo)) {
                    EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper voice " + voice.key + " from sherpa-onnx does not check: not taken")
                    continue
                }
                val target = voiceDir(ctx, voice.key)
                target.deleteRecursively()
                target.mkdirs()
                try {
                    okio.FileSystem.SYSTEM.atomicMove(model.toOkioPath(), modelFile(ctx, voice.key).toOkioPath())
                    okio.FileSystem.SYSTEM.atomicMove(config.toOkioPath(), configFile(ctx, voice.key).toOkioPath())
                } catch (ex: IOException) { target.deleteRecursively(); continue }
                val tmp = File(target, "voice.json.part")
                tmp.writeText(element.toString())
                try { okio.FileSystem.SYSTEM.atomicMove(tmp.toOkioPath(), markerFile(ctx, voice.key).toOkioPath()) }
                catch (ex: IOException) { target.deleteRecursively(); continue }
                adopted++
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Piper voice " + voice.key + " taken back from sherpa-onnx's folder" }
            } catch (ex: Exception) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper voice from sherpa-onnx " + dir.name + ": " + ex.toString())
            }
        }
        if (adopted > 0) changed(ctx)
    }

    // Whether a voice still on the phone needs Nakdimon: read from each installed voice's own config, which is where
    // the phoneme type lives (the entry's marker carries the catalogue's shape, not the config's).
    private fun hebrewInstalled(ctx: Context): Boolean {
        val dirs = voicesDir(ctx).listFiles() ?: return false
        for (dir in dirs) {
            val config = File(dir, dir.name + ".onnx.json")
            if (!config.isFile) continue
            try { if (phonemeType(piperConfig(config.readText())) == "hebrew") return true } catch (_: Exception) { }
        }
        return false
    }

    // THE ONE PLACE THE VOICE LIST IS REFRESHED, AND WHY IT IS ENOUGH: every route that puts a finished voice on disk
    // ends here, and the flow is set FIRST, before EngineFinder is told. THE GUARANTEE RESTS ON ONE FACT OUTSIDE THIS
    // FILE - there is no android:process anywhere in AndroidManifest.xml, so the UI, the TTS service and the downloader
    // share one process and one flow; split the downloader process out and this stops being reached, and the service
    // answers from a list that never changes, hasVoices false for a voice on disk, silently.
    // CODE_NOTES, PIPERVOICES SLICE ADS.
    private fun changed(ctx: Context) {
        installedFlow.value = readInstalled(ctx)
        EngineFinder.inAppVoicesChanged(ctx)
    }
}
