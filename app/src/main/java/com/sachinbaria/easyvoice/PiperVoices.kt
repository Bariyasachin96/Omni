package com.sachinbaria.easyvoice

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.storage.StorageManager
import androidx.annotation.RequiresApi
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okio.ByteString.Companion.toByteString
import okio.Path.Companion.toOkioPath
import okio.blackholeSink
import okio.buffer
import org.json.JSONObject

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

    // What an entry of ours adds to rhasspy's own shape: the folder its files are in, and its recording.
    private const val BASE_KEY = "easyvoice_base"
    private const val PREVIEW_KEY = "easyvoice_preview"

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
                val numSpeakers: Int, val files: List<FileInfo>, val entry: JSONObject,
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
        val speakers: List<Pair<String, Long>> = if (numSpeakers <= 1) emptyList() else {
            val map = entry.optJSONObject("speaker_id_map")
            val out = ArrayList<Pair<String, Long>>()
            val names = map?.keys()
            while (names != null && names.hasNext()) { val name = names.next(); out.add(name to map.optLong(name, -1L)) }
            out.filter { it.second >= 0 }.sortedBy { it.second }
        }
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
        val root = JSONObject(text)
        val out = ArrayList<Voice>(root.length())
        val keys = root.keys()
        while (keys.hasNext()) {
            val entry = root.optJSONObject(keys.next()) ?: continue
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

    private fun parseEntry(entry: JSONObject): Voice? = try {
        val key = entry.getString("key")
        require(plainName(key) && SPEAKER_MARK !in key) { "unusable key" }
        val language = entry.getJSONObject("language")
        val files = ArrayList<FileInfo>()
        val fileMap = entry.getJSONObject("files")
        val paths = fileMap.keys()
        while (paths.hasNext()) {
            val path = paths.next()
            val info = fileMap.getJSONObject(path)
            files.add(FileInfo(path, info.optLong("size_bytes", -1L), info.optString("md5_digest", ""),
                info.optString("sha256_digest", ""), info.optString("git_sha1", "")))
        }
        val base = entry.optString(BASE_KEY, "").ifEmpty { LEGACY_SOURCE }
        val model = files.firstOrNull { it.path.endsWith(".onnx") }
        val preview = entry.optString(PREVIEW_KEY, "").ifEmpty { model?.let { it.path.substringBeforeLast('/') + "/samples/speaker_0.mp3" } ?: "" }
        Voice(key, entry.optString("name", ""), entry.optString("quality", ""),
            language.getString("code"), language.optString("family", ""),
            language.optString("name_english", ""), language.optString("name_native", ""),
            language.optString("country_english", ""), entry.optInt("num_speakers", 1), files, entry,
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
    private fun markerFile(ctx: Context, key: String): File = File(voiceDir(ctx, key), "voice.json")
    // A voice split for streaming (PiperSplit): its two halves, and split.json written last, saying they were checked.
    @JvmStatic fun encoderFile(ctx: Context, key: String): File = File(voiceDir(ctx, key), "$key.encoder.onnx")
    @JvmStatic fun decoderFile(ctx: Context, key: String): File = File(voiceDir(ctx, key), "$key.decoder.onnx")
    // THE ENCODER'S PRE-OPTIMISED COPY, AND THE STAMP THAT SAYS WHICH RUNTIME WROTE IT (2026-12-28). ONNX Runtime
    // can serialise the graph it optimised, and opening that file skips the optimisation pass: measured on the real
    // voices, the encoder's session opens 85-89 ms sooner (257.2 -> 168.1 ms on en_US-amy-low, 262.7 -> 178.1 ms on
    // hi_IN-rohan-medium, one thread, desktop), and the latents it produces are BIT-IDENTICAL to the .onnx's -
    // max|d| 0.000e+00 over 10/40/120 ids on both voices. The stamp is the runtime that wrote it, in the shape
    // opensWith already uses: a file serialised by another ONNX Runtime is never read, and the .onnx is used instead.
    @JvmStatic fun encoderOrtFile(ctx: Context, key: String): File = File(voiceDir(ctx, key), "$key.encoder.ort")
    // THE TEMP IT IS WRITTEN TO MUST STILL END IN `.ort` (2026-12-28). ONNX Runtime picks its parser from the file
    // name: a 57 MB ORT-format flatbuffer called `....ort.part` was handed to the protobuf reader, which failed with
    // ORT_INVALID_PROTOBUF - measured on the emulator (run 52228695265) and then reproduced on a desktop JVM with the
    // same jar: `enc.part` fails to load, `enc.part.ort` loads, and so does the same file after it is moved to
    // `enc.ort`. The write was never broken; the name was.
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
            val json = JSONObject(info.readText())
            if (json.optInt("version", 0) != SPLIT_VERSION) null else SplitInfo(json.getDouble("peak").toFloat(), json.optBoolean("float16", false))
        } catch (_: Exception) { null }
    }

    @JvmStatic fun writeSplitInfo(ctx: Context, key: String, info: SplitInfo) {
        val tmp = File(voiceDir(ctx, key), "split.json.part")
        tmp.writeText(JSONObject().put("version", SPLIT_VERSION).put("peak", info.peak.toDouble()).put("float16", info.float16).toString())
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

    // Configured, not yet connected: the first call that needs the answer
    // (responseCode, answered) connects.
    // THE TWO TIMEOUTS ARE THIS APP'S OWN NUMBERS (J-42, 2026-12-23), not a platform default: a bound that turns a
    // dead connection into a reported failure. 20 s is a handshake, which answers quickly or not at all; 30 s
    // survives a long silence on a mobile link carrying tens of megabytes, and every read checks cancellation per
    // 64 KiB, so only a connection that has stopped is cut.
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
    // A VOICE CAN BE WRITTEN OUTSIDE THE DOWNLOADER, AND THEN THIS LIST HAS TO BE TOLD (2026-12-27). installed() caches
    // its answer in a flow for the life of the process, and only the downloader, the delete path and adoptSherpaVoices
    // refresh it - so a voice written by any other route (the adopt path is the production example, a test that
    // installs one by writing its files is the other) stays invisible: rows() returns nothing and InAppVoices.hasVoices
    // answers false, which makes the app refuse a language it can speak. This is that refresh, public, and it changes
    // nothing unless someone calls it.
    @JvmStatic fun refreshInstalled(ctx: Context) { changed(ctx) }

    private fun readInstalled(ctx: Context): List<Voice> {
        val out = ArrayList<Voice>()
        // A LISTING THAT FAILS IS REPORTED AS "NO VOICES" (2026-12-27). listFiles() answers null when it cannot read the
        // directory, and this returns an empty list - a statement about the world rather than about the read. The cache
        // above then records "the user has none" instead of "could not read", and until something refreshes it (the
        // next download, the next delete, the next process start) InAppVoices.hasVoices answers false and the app
        // refuses a language it can speak. It needs the filesystem to fail a listing, so it is a narrow window and it
        // self-heals; it is written down because anything that treats an empty list as "the user has no voices" should
        // know the difference between that and a read that did not happen. Made visible by a test that wrote a voice
        // past the cache (PiperSpeakTest.t2/t4c), which is the same defect in a test's clothes.
        val dirs = voicesDir(ctx).listFiles() ?: return out
        for (dir in dirs) {
            if (!dir.isDirectory) continue
            val key = dir.name
            if (!finished(ctx, key)) continue
            val voice = try { parseEntry(JSONObject(markerFile(ctx, key).readText())) } catch (_: Exception) { null } ?: continue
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

    // FOLDERS NO VOICE WILL EVER BE READ FROM (2026-12-11), deleted as the service starts: a download the process
    // died in, or a folder a split was still writing into while the voice was deleted. Such a folder was listed
    // nowhere - not on the Downloaded voices list, so no Delete could reach it - and was never removed. A voice being
    // downloaded right now is never touched: the decision and the deletion are one step under filesLock, which a
    // download takes to register itself before its first file.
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
    // ready to speak (its open check and, on a phone that never had it, eSpeak NG's data). `system`: the system
    // downloader has it, so this map carries no percentage of its own - the notification reads the downloader's row.
    class Progress(val done: Long, val total: Long, val preparing: Boolean = false, val system: Boolean = false)
    private val downloadsFlow = MutableStateFlow<Map<String, Progress>>(emptyMap())
    val downloads: StateFlow<Map<String, Progress>> = downloadsFlow.asStateFlow()
    // Why the last download of a voice failed (a string resource), until it is tried again.
    private val failuresFlow = MutableStateFlow<Map<String, Int>>(emptyMap())
    val failures: StateFlow<Map<String, Int>> = failuresFlow.asStateFlow()
    // WHICH HALF OF THE SETUP FAILED, beside the sentence the person is shown (2026-12-24). piper_failed_setup is one
    // sentence for six different things - a file that never arrived, wrong bytes, a compiler that refused, a dictionary
    // that compiled into something else, the build's manifest, eSpeak NG itself - and the screen is right to say the
    // same thing about all of them. This is the record for everything that is not a person: a test says which half
    // failed instead of "could not be set up", and nothing is written to a log to get it (PiperEngine.SetupFailure).
    private val setupFailuresFlow = MutableStateFlow<Map<String, String>>(emptyMap())
    val setupFailures: StateFlow<Map<String, String>> = setupFailuresFlow.asStateFlow()
    // WHY A DOWNLOAD ENDED, AS A VALUE (2026-12-24, run 51619355590). On API 24 the download ended with NEITHER
    // outcome: no failure recorded, never installed, and the test waited out its own twenty minutes - the same
    // silence as build 1238. So the state the path is actually in is written down as it goes, and the three ways it
    // can end without a voice are told apart. Nothing here is logged; the test reads it.
    private val downloadStatesFlow = MutableStateFlow<Map<String, String>>(emptyMap())
    val downloadStates: StateFlow<Map<String, String>> = downloadStatesFlow.asStateFlow()
    // The codes, as constants so a reader and a check can both name them exactly.
    // WHICH TRANSPORT A DOWNLOAD WENT TO (2026-12-24): "no state recorded" is two different defects - the downloader
    // never took the voice, or the download was never begun - and these say which, written where the transport is chosen.
    const val DOWNLOAD_STARTING = "STARTING"
    const val DOWNLOAD_CLAIMED = "CLAIMED"
    const val DOWNLOAD_INPLACE = "INPLACE"
    const val DOWNLOAD_WATCHING = "WATCHING"
    const val DOWNLOAD_NO_CALLBACK = "NO_CALLBACK"
    const val DOWNLOAD_TERMINAL_STATUS = "TERMINAL_STATUS"
    const val DOWNLOAD_QUERY_EMPTY = "QUERY_EMPTY"
    private val jobs = ConcurrentHashMap<String, Job>()
    // The connection a download is reading now, by voice, so Cancel can close it: a read blocked on a stalled network
    // ends only with its socket.
    private val connections = ConcurrentHashMap<String, HttpURLConnection>()

    // Held while a download registers itself, and while the clean-up decides on and deletes a folder: one never meets
    // the other halfway.
    private val filesLock = Any()

    // ONE DOWNLOAD OF A VOICE AT A TIME, UNTIL IT HAS ENDED (2026-12-16): "a job that is still active" was the wrong
    // test, because a cancelled download lives on until its read returns. THE DOWNLOAD GOES THROUGH THE SYSTEM'S OWN
    // DOWNLOADER (2026-12-24): it resumes, retries and finishes with our process dead, and both requests are hidden -
    // Easy Voice posts its own notification. THE IN-PLACE FETCH BELOW IS NOT DEAD CODE (a phone with no external files
    // directory, or not twice the voice's size). MOBILE DATA IS ASKED, NOT REFUSED: CODE_NOTES, "one download at a time".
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
    @JvmStatic fun dismissMetered() { meteredFlow.value = null }

    private fun start(ctx: Context, voice: Voice) {
        // BEFORE ANYTHING IS CHOSEN (2026-12-24): a download that writes nothing further never got as far as picking a
        // transport, which is a different defect from one that picked the in-place fetch and stalled.
        downloadStatesFlow.update { it + (voice.key to DOWNLOAD_STARTING) }
        // Both ways into a download pass here - download() and downloadAnyway() - so this is where the notice machinery
        // is started and the voice is named.
        startNotices(ctx)
        noteLabel(ctx, voice)
        // A SECOND TAP WHILE THIS ONE IS IN FLIGHT DOES NOTHING (taps arrive on the main thread, so there is no window
        // between the check and the take). THE CLAIM REFUSED IT (2026-12-24): record that, rather than returning silently.
        if (claimed.putIfAbsent(voice.key, true) != null) {
            downloadStatesFlow.update { it + (voice.key to DOWNLOAD_CLAIMED) }
            return
        }
        // Mobile data is allowed when the connection is not metered, or when the question was answered yes.
        if (enqueue(ctx, voice, !meteredNow(ctx) || meteredAsked(ctx))) return
        // The fallback needs the space once; a phone that cannot give twice the voice's size is told so rather than
        // filling its disk.
        if (!roomFor(ctx, voice.downloadSize)) {
            failuresFlow.update { it + (voice.key to R.string.piper_failed_storage_double) }
            // NOTHING WAS ENQUEUED AND NOTHING WAS STARTED: the claim goes back, or the voice could never be tried again.
            claimed.remove(voice.key)
            return
        }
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
                val type = phonemeType(JSONObject(configFile(ctx, voice.key).readText()))
                if (type !in SPOKEN_PHONEME_TYPES) {
                    failuresFlow.update { it + (voice.key to R.string.piper_failed_unsupported) }
                    dir.deleteRecursively()
                    return@launch
                }
                fetch(voice, model, modelFile(ctx, voice.key), config.size.coerceAtLeast(0L))
                // Every byte is here; the rest is the same for both transports.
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
                claimed.remove(voice.key)
                jobs.remove(voice.key, coroutineContext[Job])
            }
        }
        if (jobs.putIfAbsent(voice.key, job) != null) { job.cancel(); return }
        failuresFlow.update { it - voice.key }
        setupFailuresFlow.update { it - voice.key }
        // THIS ROUTE IS THE IN-PLACE FETCH (2026-12-24): the downloader did not take the voice, so the coroutine below
        // fetches it - and if that stalls, this is the value the record holds instead of nothing.
        downloadStatesFlow.update { it + (voice.key to DOWNLOAD_INPLACE) }
        // From here until the download ends the clean-up leaves the voice's folder alone.
        synchronized(filesLock) { downloadsFlow.update { it + (voice.key to Progress(0, voice.downloadSize)) } }
        job.start()
    }

    // The job first, then the connection: a fetch that registers after this read finds the job cancelled when it
    // checks, right after registering; one that registered before is closed. Android's HttpURLConnection is OkHttp's,
    // whose disconnect() closes the raw socket (HttpEngine.cancel -> StreamAllocation.cancel -> RealConnection.cancel),
    // so the read fails at once. It is done off the caller's thread: Cancel is a tap on the main thread.
    // ROOM FOR THE VOICE, ASKED BEFORE IT IS FETCHED (2026-12-16): a phone without the space downloaded for minutes and
    // failed at the end with "Check the internet connection", the wrong advice. StorageManager's getAllocatableBytes
    // (API 26, its own documented pre-flight use) counts the cache the system may clear, and allocateBytes clears it;
    // below 26, the file system's usable space; no answer at all is no verdict, and the download meets the disk itself.
    private fun roomFor(ctx: Context, bytes: Long): Boolean {
        if (bytes <= 0L) return true
        val dir = root(ctx)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try { return allocate26(ctx, dir, bytes) } catch (_: Exception) { }
        }
        val free = try { dir.usableSpace } catch (_: Exception) { 0L }
        return free == 0L || free >= bytes
    }
    @RequiresApi(Build.VERSION_CODES.O)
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
    @JvmStatic fun phonemeType(config: JSONObject): String =
        if (!config.has("phoneme_type") || config.isNull("phoneme_type")) "espeak" else config.optString("phoneme_type", "espeak")

    // ----- the system's DownloadManager (2026-12-24) ------------------------

    // A request over this much is asked about on a metered connection before it is made: setAllowedOverMetered(false)
    // alone holds a request until Wi-Fi, which is not the same as asking; a yes turns the flag back on for that request.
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

    // WHERE THE DOWNLOADER WRITES: app-private external files (no storage permission
    // from API 19; minSdk 24), read by nothing. A file leaves it only through
    // VoiceStaging.promote, after its size and hash are the published ones.
    @JvmStatic fun stagingDir(ctx: Context): File? = ctx.getExternalFilesDir(VoiceStaging.DIR)

    // A VOICE'S IDENTITY IN THE DOWNLOADER IS ITS TWO URLS, NOT AN ID: enqueue() returns an id, but a process death
    // between the call and writing it down loses it for good, and the catalogue already carries both URLs. So no
    // request state is persisted: a finished download is found by its COLUMN_URI, and read through COLUMN_LOCAL_URI.
    //
    // DO NOT "SIMPLIFY" THAT BACK TO COLUMN_LOCAL_FILENAME. It is deprecated at API 24 and it is the wrong question:
    // a row's file can be a content:// the downloader owns rather than a path, so a filename is empty or unreadable.
    // COLUMN_LOCAL_URI plus ContentResolver.openInputStream is the documented way to read a finished download's bytes.
    private fun urlsOf(voice: Voice): List<String>? {
        val config = voice.config ?: return null
        val model = voice.model ?: return null
        return listOf(voice.url(config.path), voice.url(model.path))
    }

    // One row of the downloader, as this class needs it.
    private class Row(val id: Long, val status: Int, val local: String?)

    // Every row, by URL: DownloadManager.Query filters by id and status only, so the URL is matched here. A phone has
    // a handful of rows, and this is read once per reconcile, not per voice.
    // downloaderRows, NOT rows: this class already has rows(ctx), the scan's voice rows, which callers outside this
    // file use, and Kotlin does not disambiguate two functions on their return type.
    private fun downloaderRows(ctx: Context): Map<String, List<Row>> {
        val dm = ContextCompat.getSystemService(ctx, android.app.DownloadManager::class.java) ?: return emptyMap()
        val out = HashMap<String, MutableList<Row>>()
        try {
            dm.query(android.app.DownloadManager.Query()).use { c ->
                if (c == null) return emptyMap()
                val iId = c.getColumnIndexOrThrow(android.app.DownloadManager.COLUMN_ID)
                val iUri = c.getColumnIndexOrThrow(android.app.DownloadManager.COLUMN_URI)
                val iStatus = c.getColumnIndexOrThrow(android.app.DownloadManager.COLUMN_STATUS)
                val iLocal = c.getColumnIndexOrThrow(android.app.DownloadManager.COLUMN_LOCAL_URI)
                while (c.moveToNext()) {
                    val url = c.getString(iUri) ?: continue
                    out.getOrPut(url) { ArrayList() }.add(Row(c.getLong(iId), c.getInt(iStatus), c.getString(iLocal)))
                }
            }
        } catch (ex: Exception) {
            // A downloader this process cannot read has no rows, which the caller reads as "nothing finished".
            return emptyMap()
        }
        return out
    }

    // The newest finished row for a URL: the last request is the one that counts.
    private fun finished(rows: List<Row>?): Row? =
        rows.orEmpty().filter { it.status == android.app.DownloadManager.STATUS_SUCCESSFUL && it.local != null }.maxByOrNull { it.id }

    // A row that is still going, or waiting for a network: whatever is on disk belongs to it and is left alone.
    private fun running(rows: List<Row>?): Boolean = rows.orEmpty().any {
        it.status == android.app.DownloadManager.STATUS_PENDING ||
            it.status == android.app.DownloadManager.STATUS_RUNNING ||
            it.status == android.app.DownloadManager.STATUS_PAUSED
    }

    // THE ONE PLACE A DOWNLOAD IS FINISHED, and it runs on every process start: the androidx.startup initializer calls
    // it (LangStore.SettingsPreload), so a phone where Easy Voice is not the default engine still installs a voice
    // whose download finished while nothing of ours was running. A staged folder is resolved from the downloader's
    // own rows, never from a record of ours: both files must have a finished row behind them; a folder with a live
    // row is left alone; one with no finished row behind it is deleted, because it cannot be checked against anything.
    // One at a time, but a call that finds a pass running is NOT DROPPED: its snapshot of the rows may predate what
    // just happened, so the running pass goes once more when it ends (reconcileAgain) - the event is never lost.
    @JvmStatic fun reconcile(context: Context) {
        val ctx = context.applicationContext
        // A pass at process start is also the first thing this process does about downloads:
        // the notice machinery starts here (once), which clears what a killed process left
        // in the shade before anything is drawn again.
        startNotices(ctx)
        if (!reconciling.compareAndSet(false, true)) {
            reconcileAgain.set(true)
            return
        }
        scope.launch {
            try {
                do {
                    reconcileAgain.set(false)
                    reconcilePass(ctx)
                } while (reconcileAgain.get())
            } finally {
                reconciling.set(false)
                // An event that arrived as the last pass was ending: run it now that the guard is free, not in the gap.
                if (reconcileAgain.compareAndSet(true, false)) reconcile(ctx)
                unwatchIfIdle(ctx)
            }
        }
    }

    private suspend fun reconcilePass(ctx: Context) {
        val dir = stagingDir(ctx) ?: return
        val staged = dir.listFiles() ?: return
        if (staged.isEmpty()) return
        val catalog = catalogFlow.value ?: catalogue(ctx) ?: return
        val rows = downloaderRows(ctx)
        for (one in staged) {
            val voice = catalog.firstOrNull { it.key == one.name } ?: continue
            // One voice that cannot be finished must not stop the others, and a cancellation passing through here has
            // to keep going (bestEffort rethrows it).
            bestEffort { finishSystemDownload(ctx, voice, rows) }
        }
    }

    // ----- completion (2026-12-24, build 1238) ------------------------------

    // NOTHING OBSERVED COMPLETION. On build 1238 the downloader finished both files in three seconds and the app said
    // nothing for twenty minutes. The app now listens while it has something to listen for: a receiver registered when
    // a voice is enqueued (or when a pass finds one still running), filtered to this app's own download ids, and
    // removed as soon as nothing of ours is in flight - a receiver that outlives what it waits for is a leak with a
    // battery cost. Registered at RUNTIME, not in the manifest: a manifest receiver would be created for the system's
    // every download, in every process. A process killed mid-download needs no receiver - the next process start's
    // reconcile reads the downloader's rows by URL and finishes the voice with no broadcast at all.
    private val waitingLock = Any()
    private val waiting = HashMap<String, MutableSet<Long>>()
    private var completionReceiver: BroadcastReceiver? = null
    private val reconciling = AtomicBoolean(false)
    // ONE PAIR OF REQUESTS PER VOICE AT A TIME (owner, 2026-12-24): a second tap while the first was still going
    // enqueued a SECOND pair - two notifications, and the model fetched twice, on mobile data. A screen reader user
    // tapping twice is ordinary, not an edge case. The claim is held for exactly as long as the work.
    private val claimed = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    private val reconcileAgain = AtomicBoolean(false)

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
    private val noticeBytes = ConcurrentHashMap<String, Long>()
    private var noticeTicker: Job? = null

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
            // The system transport's bytes come from the downloader's own row (the ticker); the in-place one counts them.
            showNotice(ctx, key, progress, if (progress.system) noticeBytes[key] ?: -1L else progress.done)
        }
        // EVERY WAY A DOWNLOAD ENDS: the voice is not in the map any more.
        for (key in noticeKeys.toList()) {
            if (map.containsKey(key)) continue
            noticeKeys.remove(key)
            noticeBytes.remove(key)
            bestEffort { VoiceDownloadNotice.cancel(ctx, key) }
        }
        val downloading = map.values.any { it.system && !it.preparing }
        if (downloading) startNoticeTicker() else stopNoticeTicker()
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
        if (done < 0L || total <= 0L) {
            // No number yet: the downloader has not been asked, or it has not counted.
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

    // A REAL NUMBER, NOT A SPINNER: DownloadManager keeps the count on its own row and broadcasts nothing while bytes
    // arrive, so it is asked - once a second, only while a system download is in the map. Two requests are two rows.
    private fun startNoticeTicker() {
        if (noticeTicker?.isActive == true) return
        noticeTicker = scope.launch {
            while (isActive) {
                delay(1000L)
                val ctx = appContext ?: break
                val map = downloadsFlow.value
                if (map.values.none { it.system && !it.preparing }) break
                val ids = synchronized(waitingLock) { waiting.mapValues { it.value.toSet() } }
                for ((key, progress) in map) {
                    if (!progress.system || progress.preparing) continue
                    val got = bytesOf(ctx, ids[key].orEmpty()) ?: continue
                    noticeBytes[key] = got
                    showNotice(ctx, key, progress, got)
                }
            }
        }
    }

    private fun stopNoticeTicker() {
        noticeTicker?.cancel()
        noticeTicker = null
    }

    // How many bytes the downloader has for these rows, or null when it will not say: a number not shown, never a
    // download that stopped.
    private fun bytesOf(ctx: Context, ids: Collection<Long>): Long? {
        if (ids.isEmpty()) return null
        val dm = ContextCompat.getSystemService(ctx, android.app.DownloadManager::class.java) ?: return null
        return try {
            dm.query(android.app.DownloadManager.Query().setFilterById(*ids.toLongArray())).use { c ->
                if (c == null || !c.moveToFirst()) return null
                val i = c.getColumnIndexOrThrow(android.app.DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                var sum = 0L
                do { sum += c.getLong(i) } while (c.moveToNext())
                sum
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun watchCompletion(ctx: Context, key: String, ids: List<Long>) {
        if (ids.isEmpty()) return
        // THIS PROCESS IS LISTENING FOR THESE IDS AND NOTHING HAS COME BACK YET (2026-12-24): if it stays this way, the
        // downloader never called us at all - which is what API 24 looked like from the outside.
        downloadStatesFlow.update { it + (key to DOWNLOAD_WATCHING) }
        // Replaces what this voice was waiting for: a re-enqueue's old ids are gone and must not keep the receiver alive.
        synchronized(waitingLock) { waiting[key] = ids.toMutableSet() }
        if (completionReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action != android.app.DownloadManager.ACTION_DOWNLOAD_COMPLETE) return
                val id = intent.getLongExtra(android.app.DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
                if (id < 0L) return
                // Only this app's own requests: a download the user started elsewhere is not ours to reconcile.
                val ours = synchronized(waitingLock) {
                    val key = waiting.entries.firstOrNull { id in it.value }?.key
                    if (key != null) waiting[key]?.remove(id)
                    key != null
                }
                if (!ours) return
                // One file of a voice, not the voice: reconcile reads both rows and finishes the voice only when both
                // are there.
                reconcile(context)
            }
        }
        try {
            // EXPORTED: this broadcast is sent by DownloadManager, a different process.
            // It is a protected broadcast, so only the system can send it.
            ContextCompat.registerReceiver(ctx, receiver,
                IntentFilter(android.app.DownloadManager.ACTION_DOWNLOAD_COMPLETE),
                ContextCompat.RECEIVER_EXPORTED)
            completionReceiver = receiver
        } catch (ex: Exception) {
            // No receiver this time: the download still finishes - the screen's resume and the next process start both
            // reconcile, so the voice still installs.
            completionReceiver = null
        }
    }

    private fun forgetCompletion(ctx: Context, key: String) {
        synchronized(waitingLock) { waiting.remove(key) }
        unwatchIfIdle(ctx)
    }

    // The ids a pass found still running, so this process hears about them too (it started mid-download, with no record
    // of them otherwise).
    private fun runningIds(rows: Map<String, List<Row>>, urls: List<String>): List<Long> =
        urls.flatMap { url -> rows[url].orEmpty().filter { running(listOf(it)) }.map { it.id } }

    private fun unwatchIfIdle(ctx: Context) {
        val idle = synchronized(waitingLock) {
            val idle = waiting.values.all { it.isEmpty() }
            if (idle) waiting.clear()
            idle
        }
        if (!idle) return
        val receiver = synchronized(waitingLock) { completionReceiver.also { completionReceiver = null } } ?: return
        bestEffort { ctx.unregisterReceiver(receiver) }
    }

    // The catalogue for a process no screen has run in (the initializer): the asset itself, read where its answer is
    // needed rather than put on a flow and waited for.
    private fun catalogue(ctx: Context): List<Voice>? =
        try { parseCatalog(ctx.assets.open(ASSET).use { it.reader().readText() }) } catch (_: Exception) { null }

    private suspend fun finishSystemDownload(ctx: Context, voice: Voice, rows: Map<String, List<Row>>) {
        val urls = urlsOf(voice) ?: return
        val config = voice.config ?: return
        val model = voice.model ?: return
        val dir = File(stagingDir(ctx) ?: return, voice.key)
        val found = urls.map { finished(rows[it]) }
        if (found.any { it == null }) {
            // Still downloading (or waiting for Wi-Fi): leave it, and listen for it - a pass that started after the
            // download did has no ids of its own.
            if (urls.any { running(rows[it]) }) {
                noteLabel(ctx, voice)
                // THE ROW MUST SAY IT IS DOWNLOADING, NOT OFFER DOWNLOAD (owner, 2026-12-24): a download running before
                // this process started is in the downloader but our map knew nothing about it, so the screen offered
                // Download - and a tap enqueued a second pair. The entry is what the screen reads for "downloading",
                // and the claim is taken with it, so the guard covers the same window.
                downloadsFlow.update { it + (voice.key to Progress(0, voice.downloadSize, system = true)) }
                claimed.putIfAbsent(voice.key, true)
                watchCompletion(ctx, voice.key, runningIds(rows, urls))
                return
            }
            // Nothing finished for these URLs: the folder is rubbish, it goes, and the failure is SAID - silence here is
            // what a person read as "still downloading" for twenty minutes on build 1238.
            // WHY, BEFORE IT IS CLEANED UP (2026-12-24): a query that answered no row for our ids is a different fault from
            // a row that ended in a terminal status which was not success - the downloader forgot it, or it gave up.
            val why = if (urls.any { rows[it].isNullOrEmpty() }) DOWNLOAD_QUERY_EMPTY else DOWNLOAD_TERMINAL_STATUS
            downloadStatesFlow.update { it + (voice.key to why) }
            dir.deleteRecursively()
            downloadsFlow.update { it - voice.key }
            claimed.remove(voice.key)
            failuresFlow.update { it + (voice.key to R.string.piper_failed_network) }
            forgetCompletion(ctx, voice.key)
            return
        }
        downloadsFlow.update { it + (voice.key to Progress(voice.downloadSize, voice.downloadSize, preparing = true, system = true)) }
        val configBad = VoiceStaging.promote({ open(ctx, found[0]!!.local) }, configFile(ctx, voice.key),
            config.size, expectedHash(config), digestFor(config))
        if (configBad != null) return systemFailed(ctx, voice, configBad, meteredNow(ctx))
        val modelBad = VoiceStaging.promote({ open(ctx, found[1]!!.local) }, modelFile(ctx, voice.key),
            model.size, expectedHash(model), digestFor(model))
        if (modelBad != null) return systemFailed(ctx, voice, modelBad, meteredNow(ctx))
        if (!finishInstall(ctx, voice)) {
            // THE ROW ENDS HERE TOO (2026-12-24): this returned without clearing it, so a voice whose install failed sat
            // at "preparing" until the process restarted, and with a claim taken it would never be retryable at all.
            downloadsFlow.update { it - voice.key }
            claimed.remove(voice.key)
            return
        }
        dropSystemDownload(ctx, voice.key)
    }

    // The bytes, through the resolver on the row's own local URI.
    private fun open(ctx: Context, local: String?): java.io.InputStream? =
        local?.let { try { ctx.contentResolver.openInputStream(it.toUri()) } catch (_: Exception) { null } }

    // A DOWNLOADED FILE THAT DOES NOT MATCH IS DOWNLOADED ONCE MORE: the downloader retries a dropped connection by
    // itself, but it cannot verify bytes - a file whose size or hash is not the published one is deleted here and its
    // row removed, and the request is made again, once, so a source that serves a bad file is not hammered.
    private fun systemFailed(ctx: Context, voice: Voice, why: String, metered: Boolean) {
        voiceDir(ctx, voice.key).deleteRecursively()
        stagingDir(ctx)?.let { File(it, voice.key).deleteRecursively() }
        downloadsFlow.update { it - voice.key }
        if (!reEnqueued(ctx, voice.key) && enqueue(ctx, voice, metered)) {
            // The retry is the same download carrying on, so the claim stays taken.
            markReEnqueued(ctx, voice.key)
            return
        }
        claimed.remove(voice.key)
        failuresFlow.update { it + (voice.key to when {
            why == "no staged file" || why.startsWith("copy:") -> R.string.piper_failed_network
            else -> R.string.piper_failed_damaged
        }) }
    }

    private fun reEnqueued(ctx: Context, key: String): Boolean = File(root(ctx), "re-enqueued-" + key).isFile

    // Best-effort, as the metered marker is: a marker that cannot be written costs one more re-download at worst.
    private fun markReEnqueued(ctx: Context, key: String) {
        bestEffort { root(ctx).mkdirs(); File(root(ctx), "re-enqueued-" + key).writeText("") }
    }

    private fun dropSystemDownload(ctx: Context, key: String) {
        stagingDir(ctx)?.let { File(it, key).deleteRecursively() }
        try { File(root(ctx), "re-enqueued-" + key).delete() } catch (_: Exception) {}
        downloadsFlow.update { it - key }
        claimed.remove(key)
        forgetCompletion(ctx, key)
    }

    // Cancel is a tap on the main thread: the rows are read, and the catalogue may have to come off disk, so it all
    // happens on the class's own scope.
    @JvmStatic fun cancelSystemDownload(context: Context, key: String) {
        val ctx = context.applicationContext
        scope.launch {
            val voice = catalogFlow.value?.firstOrNull { it.key == key } ?: catalogue(ctx)?.firstOrNull { it.key == key }
            val urls = voice?.let { urlsOf(it) }
            val dm = ContextCompat.getSystemService(ctx, android.app.DownloadManager::class.java)
            if (urls != null && dm != null) {
                val rows = downloaderRows(ctx)
                for (url in urls) for (row in rows[url].orEmpty()) {
                    if (running(listOf(row))) try { dm.remove(row.id) } catch (_: Exception) {}
                }
            }
            dropSystemDownload(ctx, key)
        }
    }

    // The request itself: the title and the description are what a row of the downloader's own bookkeeping says, and
    // what the notification WOULD say - the voice in words ("Hindi, India, rohan, Medium") and its size.
    //
    // BOTH OF A VOICE'S REQUESTS ARE HIDDEN, AND THAT IS THE OWNER'S RULING (2026-12-24). Visibility is the downloader's
    // notification and its entry in the phone's Downloads list, and nothing else: the bytes arrive, the row is finished
    // and the local URI resolves exactly as before - proven by the API 34 engine run, where the config's request is
    // hidden and both of the voice's rows finished SUCCESSFUL. What it takes away is the announcement that opened
    // Downloads instead of Easy Voice, and the list that made every voice look like a file in the user's Downloads
    // folder, where none of them are: the destination below is app-specific storage.
    private fun request(ctx: Context, voice: Voice, info: FileInfo, metered: Boolean): android.app.DownloadManager.Request =
        android.app.DownloadManager.Request(voice.url(info.path).toUri())
            .setTitle(InAppVoices.fullLabel(ctx, voice))
            .setDescription(android.text.format.Formatter.formatShortFileSize(ctx, info.size))
            .setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_HIDDEN)
            .setAllowedOverMetered(metered)
            .setAllowedOverRoaming(false)
            .setDestinationInExternalFilesDir(ctx, VoiceStaging.DIR, voice.key + "/" + info.path.substringAfterLast('/'))

    // Hands the voice to the downloader, or says it cannot: no external files directory, or not TWICE the voice's size
    // free (the download is promoted by a copy across volumes, so the staged file and the promoted one exist together).
    // false means the caller falls back to the in-place fetch, which needs the space once - that fallback is not dead
    // code and must not be deleted later.
    private fun enqueue(ctx: Context, voice: Voice, metered: Boolean): Boolean {
        val config = voice.config ?: return false
        val model = voice.model ?: return false
        if (stagingDir(ctx) == null) return false
        if (!roomFor(ctx, voice.downloadSize * 2)) return false
        val dm = ContextCompat.getSystemService(ctx, android.app.DownloadManager::class.java) ?: return false
        return try {
            // ONE VOICE, ONE DOWNLOAD, ONE NOTIFICATION (owner, 2026-12-24): a voice is two files, so it is two requests,
            // and both are hidden - the notification is Easy Voice's own, drawn from this voice's single map entry.
            val configId = dm.enqueue(request(ctx, voice, config, metered))
            val modelId = dm.enqueue(request(ctx, voice, model, metered))
            // Both ids, so a completion that arrives while this process lives is heard.
            watchCompletion(ctx, voice.key, listOf(configId, modelId))
            File(root(ctx), "re-enqueued-" + voice.key).delete()
            markerFile(ctx, voice.key).delete()
            downloadsFlow.update { it + (voice.key to Progress(0, voice.downloadSize, system = true)) }
            true
        } catch (ex: Exception) {
            // The system refused it: nothing is left staged, and the caller falls back.
            stagingDir(ctx)?.let { File(it, voice.key).deleteRecursively() }
            downloadsFlow.update { it - voice.key }
            false
        }
    }

    // From "every byte is here" to "installed": the same steps whichever transport brought the bytes, so a voice
    // installed either way ends in the same state. The marker is written last, and only after the language's eSpeak
    // data is on the phone.
    private suspend fun finishInstall(ctx: Context, voice: Voice): Boolean {
        val dir = voiceDir(ctx, voice.key)
        downloadsFlow.update { it + (voice.key to Progress(voice.downloadSize, voice.downloadSize, preparing = true)) }
        val type = phonemeType(JSONObject(configFile(ctx, voice.key).readText()))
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
        // never said of a voice that cannot speak yet (PiperEngine.ensureLanguage). English comes with every language,
        // because eSpeak speaks an English word inside another language only while English's dictionary is there.
        // THE HEBREW VOICE IS ONE OF THEM, WITH ENGLISH RATHER THAN HEBREW (2026-12-27). Until today it was left
        // out entirely, because its phonemes never reach eSpeak - true, and no longer the whole story: a Latin word
        // inside its text is said by eSpeak's English voice (PiperEngine.espeakRun), so English's data is what this
        // voice needs, and Hebrew's dictionary is still the download that would change nothing.
        val espeak = JSONObject(configFile(ctx, voice.key).readText())
            .optJSONObject("espeak")?.optString("voice", "").orEmpty()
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
        tmp.writeText(voice.entry.toString())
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
        val key = voice.key
        val dest = Nakdimon.file(ctx)
        val dir = dest.parentFile ?: throw IOException("no folder for " + dest.name)
        dir.mkdirs()
        val part = File(dir, dest.name + ".part")
        val digest = MessageDigest.getInstance("SHA-256")
        var received = 0L
        val total = voice.downloadSize
        val before = (total - Nakdimon.SIZE).coerceAtLeast(0L)
        val conn = open(Nakdimon.URL)
        connections[key] = conn
        try {
            kotlin.coroutines.coroutineContext.ensureActive()
            answered(conn, Nakdimon.URL)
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
        if (received < Nakdimon.SIZE) {
            part.delete()
            throw ShortBodyException("nakdimon.onnx: the connection ended after " + received + " of " + Nakdimon.SIZE + " bytes")
        }
        if (received != Nakdimon.SIZE || !hash.equals(Nakdimon.SHA256, ignoreCase = true)) {
            part.delete()
            throw BadFileException("nakdimon.onnx: " + received + " bytes, SHA-256 " + hash)
        }
        try { okio.FileSystem.SYSTEM.atomicMove(part.toOkioPath(), dest.toOkioPath()) }
        catch (ex: IOException) { part.delete(); throw IOException("could not save " + dest.name, ex) }
        downloadsFlow.update { it + (key to Progress(before + received, total)) }
        EasyVoiceLogger.info(EasyVoiceLogger.TAG, "Nakdimon installed: " + received + " bytes, SHA-256 " + hash)
    }

    // One file: fetched into "<name>.part", its size and hash checked against its source's, then renamed into place.
    private suspend fun fetch(voice: Voice, info: FileInfo, dest: File, before: Long) {
        val key = voice.key
        val total = voice.downloadSize
        val part = File(dest.parentFile, dest.name + ".part")
        val digest = digestFor(info)
        val expected = expectedHash(info)
        var received = 0L
        val url = voice.url(info.path)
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
        if (info.size >= 0 && received < info.size) {
            part.delete()
            throw ShortBodyException(info.path + ": the connection ended after " + received + " of " + info.size + " bytes")
        }
        if ((info.size >= 0 && received != info.size) || (expected.isNotEmpty() && !hash.equals(expected, ignoreCase = true))) {
            part.delete()
            throw BadFileException(info.path + ": " + received + " bytes, " + digest.algorithm + " " + hash)
        }
        try { okio.FileSystem.SYSTEM.atomicMove(part.toOkioPath(), dest.toOkioPath()) }
        catch (ex: IOException) { part.delete(); throw IOException("could not save " + dest.name, ex) }
        downloadsFlow.update { it + (key to Progress(before + received, total)) }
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
    // That build kept a Piper voice in files/sherpa/voices/<key>/ with sherpa-onnx's metadata APPENDED to the model
    // (protobuf entries after the model's own bytes), so the first size_bytes of its model are the published model:
    // each such voice is taken back - cut to its published size, checked by its published hashes, moved here with its
    // entry - and split at the service's start like any voice not yet split. A "sherpa" plan of its own, a voice
    // already here, or a file that does not check is left to be deleted with that folder (InAppVoices.deleteRemovedFiles).
    // A DATED MIGRATION (J-42, 2026-12-23): retire it in the first build cut after 2027-03-23 (three months from this
    // decision), by which time every installation that could hold those folders has updated twice. The evidence is the
    // debug line below - nothing adopted for months means the code is dead and the folders are gone; something still
    // adopted moves the date, with the reason written here rather than silently.
    @JvmStatic fun adoptSherpaVoices(ctx: Context) {
        val dirs = File(ctx.filesDir, "sherpa/voices").listFiles() ?: return
        var adopted = 0
        for (dir in dirs) {
            try {
                if (!dir.isDirectory) continue
                val marker = File(dir, "voice.json")
                if (!marker.isFile) continue
                val entry = JSONObject(marker.readText())
                if (entry.has("sherpa")) continue
                val voice = parseEntry(entry) ?: continue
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
                tmp.writeText(entry.toString())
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

    // The voices on the phone changed: read them again, and put them in the language list.
    // EngineFinder.inAppVoicesChanged
    // Whether a voice still on the phone needs Nakdimon: read from each installed voice's own config, which is where
    // the phoneme type lives (the entry's marker carries the catalogue's shape, not the config's).
    private fun hebrewInstalled(ctx: Context): Boolean {
        val dirs = voicesDir(ctx).listFiles() ?: return false
        for (dir in dirs) {
            val config = File(dir, dir.name + ".onnx.json")
            if (!config.isFile) continue
            try { if (phonemeType(JSONObject(config.readText())) == "hebrew") return true } catch (_: Exception) { }
        }
        return false
    }

    // THE ONE PLACE THE VOICE LIST IS REFRESHED, AND WHY IT IS ENOUGH (2026-12-27). Every route that puts a finished
    // voice on disk ends here: the app's own downloader (the finalize renames voice.json into place and calls this on
    // the next line), the system downloader's completion and its process-restart reconcile (both go through the same
    // finalize), delete, and adopt. The flow is set FIRST, before EngineFinder is told, so the cache is correct before
    // anything else in here can fail.
    // THE GUARANTEE RESTS ON ONE FACT OUTSIDE THIS FILE: there is no android:process anywhere in AndroidManifest.xml,
    // so the UI, the TTS service and the downloader share one process and one flow. If a downloader process is ever
    // split out, this function stops being reached in the service's process and the service goes on answering from a
    // list that will never change - hasVoices false for a voice that is on disk. Split the process and this breaks
    // silently, which is why it is written here rather than left to be re-derived.
    private fun changed(ctx: Context) {
        installedFlow.value = readInstalled(ctx)
        EngineFinder.inAppVoicesChanged(ctx)
    }
}
