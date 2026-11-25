package com.sachinbaria.easyvoice

import android.content.Context
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject

// ==========================================================================
//  THE INBUILT PIPER VOICES: WHICH EXIST, AND WHICH ARE ON THE PHONE (owner,
//  2026-11-25: "inbuild hi Rakhna Hai ... more option ke andar Jo download
//  Piper voices ... language ... voice ... quality ... preview button aur
//  download button ... ek hi app Mein Sab Kuchh").
//
//  The voices are rhasspy's own published set (huggingface.co/rhasspy/
//  piper-voices): its voices.json is the catalog, read as it is; a voice is
//  three files beside it -- the model (.onnx), its config (.onnx.json) and a
//  model card -- and a recording of it (samples/speaker_0.mp3). Nothing is
//  shipped in the APK: the user downloads the voices they want.
//
//  ON THE PHONE a voice is the folder files/piper/voices/<key>/ with the model,
//  the config and voice.json (the catalog's entry for it, written LAST, so a
//  folder without it is a download that did not finish and is never used).
//
//  IN THE LANGUAGE LIST a downloaded voice is a voice row of the engine ENGINE
//  (rows): one row per language and country, its voices as the row's variants,
//  exactly as an engine's voices are. ENGINE is not a package, and that is the
//  point: no TextToSpeech client may ever be built for it -- AOSP's initTts
//  binds the DEFAULT engine, Easy Voice itself, when the one asked for is not
//  installed -- so it never enters the engine list, the engine pool or a scan's
//  engine list, only the voice rows. The service speaks it itself (PiperEngine).
// ==========================================================================
object PiperVoices {
    const val ENGINE = "com.sachinbaria.easyvoice.piper"
    const val ENGINE_NAME = "Piper"
    private const val BASE = "https://huggingface.co/rhasspy/piper-voices/resolve/main/"
    private const val CATALOG_URL = BASE + "voices.json"

    // Voices whose text is turned into phonemes by something other than eSpeak NG
    // (read in each voice's .onnx.json, 2026-11-25: Hebrew, Japanese, both
    // Lithuanian voices, Thai -- their own phonemizers, each a further model or
    // library -- and two Chinese voices that read pinyin). They cannot speak here,
    // so they are not offered; a download also checks the config itself, for a
    // voice added to the catalog later.
    private val OTHER_PHONEMIZER_FAMILIES = setOf("he", "ja", "lt", "th")
    private val OTHER_PHONEMIZER_KEYS = setOf("zh_CN-chaowen-medium", "zh_CN-xiao_ya-medium")
    private val SPOKEN_PHONEME_TYPES = setOf("espeak", "text")

    class FileInfo(val path: String, val size: Long, val md5: String)

    class Voice(val key: String, val name: String, val quality: String, val code: String, val family: String,
                val nameEnglish: String, val nameNative: String, val countryEnglish: String,
                val numSpeakers: Int, val files: List<FileInfo>, val entry: JSONObject) {
        val model: FileInfo? = files.firstOrNull { it.path.endsWith(".onnx") }
        val config: FileInfo? = files.firstOrNull { it.path.endsWith(".onnx.json") }
        val locale: Locale = localeOfCode(code, family)
        // The recording rhasspy publishes beside every voice, of its first speaker.
        val previewUrl: String? = model?.let { urlOf(it.path.substringBeforeLast('/') + "/samples/speaker_0.mp3") }
        val downloadSize: Long = (model?.size ?: 0L) + (config?.size ?: 0L)
    }

    // A file's address. A path can hold letters outside ASCII (Portuguese's
    // "tugão"), and URL sends a path as it is given: each part is percent-encoded.
    @JvmStatic fun urlOf(path: String): String = BASE + path.split('/').joinToString("/") { android.net.Uri.encode(it) }

    // "hi_IN" -> hi_IN. Norwegian's voices are Bokmål (their eSpeak voice is "nb"),
    // so they join Bokmål's row, as Norwegian text does (IsoCodes: no -> nob).
    @JvmStatic fun localeOfCode(code: String, family: String): Locale {
        val parts = code.split('_')
        val language = if (family == "no" || parts[0] == "no") "nb" else parts[0]
        return localeOf(language, parts.getOrElse(1) { "" })
    }

    // ----- the catalog ----------------------------------------------------

    @JvmStatic fun parseCatalog(text: String): List<Voice> {
        val root = JSONObject(text)
        val out = ArrayList<Voice>(root.length())
        val keys = root.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val entry = root.optJSONObject(key) ?: continue
            val voice = parseEntry(entry) ?: continue
            if (voice.family in OTHER_PHONEMIZER_FAMILIES || voice.key in OTHER_PHONEMIZER_KEYS) continue
            if (voice.model == null || voice.config == null) continue
            out.add(voice)
        }
        out.sortBy { it.key }
        return out
    }

    private fun parseEntry(entry: JSONObject): Voice? = try {
        val language = entry.getJSONObject("language")
        val files = ArrayList<FileInfo>()
        val fileMap = entry.getJSONObject("files")
        val paths = fileMap.keys()
        while (paths.hasNext()) {
            val path = paths.next()
            val info = fileMap.getJSONObject(path)
            files.add(FileInfo(path, info.optLong("size_bytes", -1L), info.optString("md5_digest", "")))
        }
        Voice(entry.getString("key"), entry.optString("name", ""), entry.optString("quality", ""),
            language.getString("code"), language.optString("family", ""),
            language.optString("name_english", ""), language.optString("name_native", ""),
            language.optString("country_english", ""), entry.optInt("num_speakers", 1), files, entry)
    } catch (_: Exception) { null }

    // The catalog as last read: from the network, else the copy saved with the
    // last successful read. null while neither has answered.
    private val catalogFlow = MutableStateFlow<List<Voice>?>(null)
    val catalog: StateFlow<List<Voice>?> = catalogFlow.asStateFlow()
    // true when the network read failed and there is no saved copy either.
    private val catalogFailedFlow = MutableStateFlow(false)
    val catalogFailed: StateFlow<Boolean> = catalogFailedFlow.asStateFlow()
    @Volatile private var catalogJob: Job? = null

    // Downloads and the catalog read run here, not in a screen's scope: a voice
    // keeps downloading when the screen is turned or left. Process-wide, like the
    // rest of the app's state.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun root(ctx: Context): File = File(ctx.filesDir, "piper")
    private fun voicesDir(ctx: Context): File = File(root(ctx), "voices")
    @JvmStatic fun voiceDir(ctx: Context, key: String): File = File(voicesDir(ctx), key)
    @JvmStatic fun modelFile(ctx: Context, key: String): File = File(voiceDir(ctx, key), "$key.onnx")
    @JvmStatic fun configFile(ctx: Context, key: String): File = File(voiceDir(ctx, key), "$key.onnx.json")
    private fun markerFile(ctx: Context, key: String): File = File(voiceDir(ctx, key), "voice.json")

    // Shows the saved copy at once, then asks the network; a screen calls it when
    // it opens. One read at a time.
    @JvmStatic fun loadCatalog(context: Context) {
        val ctx = context.applicationContext
        if (catalogJob?.isActive == true) return
        catalogFailedFlow.value = false
        catalogJob = scope.launch {
            val saved = File(root(ctx), "voices.json")
            if (catalogFlow.value == null && saved.isFile) {
                try { catalogFlow.value = parseCatalog(saved.readText()) } catch (_: Exception) {}
            }
            try {
                val text = httpGetText(CATALOG_URL)
                val parsed = parseCatalog(text)
                if (parsed.isEmpty()) throw IOException("the voice list is empty")
                catalogFlow.value = parsed
                root(ctx).mkdirs()
                val tmp = File(root(ctx), "voices.json.part")
                tmp.writeText(text)
                if (!tmp.renameTo(saved)) tmp.delete()
            } catch (ex: Exception) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper voice list: " + ex.toString())
                if (catalogFlow.value == null) catalogFailedFlow.value = true
            }
        }
    }

    private fun connect(url: String): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 20_000
        conn.readTimeout = 30_000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("Accept-Encoding", "identity")
        val code = conn.responseCode
        if (code !in 200..299) { conn.disconnect(); throw IOException("HTTP $code for $url") }
        return conn
    }

    private fun httpGetText(url: String): String {
        val conn = connect(url)
        try { return conn.inputStream.use { it.readBytes().decodeToString() } } finally { conn.disconnect() }
    }

    // ----- the voices on the phone ----------------------------------------

    private val installedFlow = MutableStateFlow<List<Voice>?>(null)
    // The keys of the downloaded voices, for the screen (null until first read).
    val installedVoices: StateFlow<List<Voice>?> = installedFlow.asStateFlow()

    @JvmStatic fun installed(ctx: Context): List<Voice> {
        installedFlow.value?.let { return it }
        return readInstalled(ctx).also { installedFlow.value = it }
    }

    private fun readInstalled(ctx: Context): List<Voice> {
        val out = ArrayList<Voice>()
        val dirs = voicesDir(ctx).listFiles() ?: return out
        for (dir in dirs) {
            if (!dir.isDirectory) continue
            val key = dir.name
            val marker = markerFile(ctx, key)
            if (!marker.isFile || !modelFile(ctx, key).isFile || !configFile(ctx, key).isFile) continue
            val voice = try { parseEntry(JSONObject(marker.readText())) } catch (_: Exception) { null } ?: continue
            if (voice.key != key) continue
            out.add(voice)
        }
        out.sortBy { it.key }
        return out
    }

    @JvmStatic fun isInstalled(ctx: Context, key: String): Boolean = installed(ctx).any { it.key == key }
    @JvmStatic fun installedVoice(ctx: Context, key: String): Voice? = installed(ctx).firstOrNull { it.key == key }

    // The voice a language set up on Piper speaks with: the variant it names when
    // that voice is on the phone; else ("*Default", or a voice deleted since) the
    // first voice of its language and country, then of its language.
    @JvmStatic fun resolve(ctx: Context, locale: Locale, variant: String): Voice? {
        val voices = installed(ctx)
        if (variant.isNotEmpty()) voices.firstOrNull { it.key == variant }?.let { return it }
        val lang = EngineFinder.iso3Of(locale)
        val country = EngineFinder.iso3CountryOf(locale)
        voices.firstOrNull { EngineFinder.iso3Of(it.locale) == lang && (country.isEmpty() || EngineFinder.iso3CountryOf(it.locale) == country) }?.let { return it }
        return voices.firstOrNull { EngineFinder.iso3Of(it.locale) == lang }
    }

    // The downloaded voices as the scan's voice rows: one row per language and
    // country, "*Default" first and then each voice, as an engine's are.
    @JvmStatic fun rows(ctx: Context): List<EngineFinder.ScanVoice> {
        val rows = LinkedHashMap<String, EngineFinder.ScanVoice>()
        for (voice in installed(ctx)) {
            val row = rows.getOrPut(voice.locale.toString()) {
                EngineFinder.ScanVoice(ENGINE, ENGINE_NAME, voice.locale, arrayListOf("*Default"))
            }
            if (!row.variants.contains(voice.key)) row.variants.add(voice.key)
        }
        return ArrayList(rows.values)
    }

    // A voice's name as the Voice setup screen's variant list shows it: "rohan,
    // Medium" instead of "hi_IN-rohan-medium". Any other engine's variant is
    // shown as it is.
    @JvmStatic fun variantLabel(ctx: Context, variant: String): String {
        val voice = installedFlow.value?.firstOrNull { it.key == variant } ?: return variant
        return ctx.getString(R.string.name_and_detail, voice.name, qualityLabel(ctx, voice.quality))
    }

    @JvmStatic fun qualityLabel(ctx: Context, quality: String): String = when (quality) {
        "x_low" -> ctx.getString(R.string.piper_quality_x_low)
        "low" -> ctx.getString(R.string.piper_quality_low)
        "medium" -> ctx.getString(R.string.piper_quality_medium)
        "high" -> ctx.getString(R.string.piper_quality_high)
        else -> quality
    }

    // THE TEST BUTTON'S SENTENCE. Piper's own test sentences (its repository's
    // etc/test_sentences/<language>.txt, the first sentence of each), shipped
    // as the asset piper/test_sentences.tsv: the engine's own sample, as every
    // other engine's Test reads its own (EngineSample). "" when there is none.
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

    // A download in progress: bytes received of the total.
    class Progress(val done: Long, val total: Long)
    private val downloadsFlow = MutableStateFlow<Map<String, Progress>>(emptyMap())
    val downloads: StateFlow<Map<String, Progress>> = downloadsFlow.asStateFlow()
    // Why the last download of a voice failed (a string resource), until it is
    // tried again.
    private val failuresFlow = MutableStateFlow<Map<String, Int>>(emptyMap())
    val failures: StateFlow<Map<String, Int>> = failuresFlow.asStateFlow()
    private val jobs = ConcurrentHashMap<String, Job>()

    @JvmStatic fun download(context: Context, voice: Voice) {
        val ctx = context.applicationContext
        if (jobs[voice.key]?.isActive == true) return
        failuresFlow.update { it - voice.key }
        downloadsFlow.update { it + (voice.key to Progress(0, voice.downloadSize)) }
        val job = scope.launch {
            val dir = voiceDir(ctx, voice.key)
            try {
                val config = voice.config ?: throw IOException("no config")
                val model = voice.model ?: throw IOException("no model")
                dir.mkdirs()
                markerFile(ctx, voice.key).delete()
                // The config first: it is small, and it says whether the voice can
                // be spoken here at all, before 60 MB are fetched for nothing.
                fetch(config, configFile(ctx, voice.key), voice.key, 0L, voice.downloadSize)
                val type = phonemeType(JSONObject(configFile(ctx, voice.key).readText()))
                if (type !in SPOKEN_PHONEME_TYPES) {
                    failuresFlow.update { it + (voice.key to R.string.piper_failed_unsupported) }
                    dir.deleteRecursively()
                    return@launch
                }
                fetch(model, modelFile(ctx, voice.key), voice.key, config.size.coerceAtLeast(0L), voice.downloadSize)
                val tmp = File(dir, "voice.json.part")
                tmp.writeText(voice.entry.toString())
                if (!tmp.renameTo(markerFile(ctx, voice.key))) throw IOException("could not finish " + voice.key)
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Piper voice downloaded: " + voice.key }
                changed(ctx)
            } catch (ex: CancellationException) {
                dir.deleteRecursively()
                throw ex
            } catch (ex: Exception) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper voice " + voice.key + " download failed: " + ex.toString())
                dir.deleteRecursively()
                failuresFlow.update { it + (voice.key to if (ex is BadFileException) R.string.piper_failed_damaged else R.string.piper_failed_network) }
            } finally {
                downloadsFlow.update { it - voice.key }
                jobs.remove(voice.key)
            }
        }
        jobs[voice.key] = job
    }

    @JvmStatic fun cancel(key: String) { jobs[key]?.cancel() }

    @JvmStatic fun delete(context: Context, key: String) {
        val ctx = context.applicationContext
        scope.launch {
            PiperEngine.forget(key)
            voiceDir(ctx, key).deleteRecursively()
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Piper voice deleted: " + key }
            changed(ctx)
        }
    }

    // The phoneme type as Piper's PiperConfig.from_dict reads it: absent means eSpeak.
    @JvmStatic fun phonemeType(config: JSONObject): String =
        if (!config.has("phoneme_type") || config.isNull("phoneme_type")) "espeak" else config.optString("phoneme_type", "espeak")

    private class BadFileException(message: String) : IOException(message)

    // One file: fetched into "<name>.part", its size and MD5 checked against the
    // catalog, then renamed into place.
    private suspend fun fetch(info: FileInfo, dest: File, key: String, before: Long, total: Long) {
        val part = File(dest.parentFile, dest.name + ".part")
        val digest = MessageDigest.getInstance("MD5")
        var received = 0L
        val conn = connect(urlOf(info.path))
        try {
            conn.inputStream.use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var lastShown = 0L
                    while (true) {
                        kotlin.coroutines.coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        received += read
                        if (received - lastShown >= 256 * 1024) {
                            lastShown = received
                            downloadsFlow.update { it + (key to Progress(before + received, total)) }
                        }
                    }
                }
            }
        } finally { conn.disconnect() }
        val md5 = digest.digest().joinToString("") { "%02x".format(it) }
        if ((info.size >= 0 && received != info.size) || (info.md5.isNotEmpty() && !md5.equals(info.md5, ignoreCase = true))) {
            part.delete()
            throw BadFileException(info.path + ": " + received + " bytes, md5 " + md5)
        }
        if (!part.renameTo(dest)) { part.delete(); throw IOException("could not save " + dest.name) }
        downloadsFlow.update { it + (key to Progress(before + received, total)) }
    }

    // The voices on the phone changed: read them again, and put them in the
    // language list (EngineFinder.piperVoicesChanged).
    private fun changed(ctx: Context) {
        installedFlow.value = readInstalled(ctx)
        EngineFinder.piperVoicesChanged(ctx)
    }
}
