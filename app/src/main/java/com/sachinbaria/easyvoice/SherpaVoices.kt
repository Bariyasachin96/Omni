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
import org.json.JSONArray
import org.json.JSONObject

// ==========================================================================
//  THE VOICES EASY VOICE SPEAKS ITSELF: WHICH EXIST, AND WHICH ARE ON THE PHONE
//  (owner, 2026-12-02: "Sherpa library add karte hain ... ismein Sabhi voices aur
//  Sabhi languages a Jata Hai ... Sabhi voice speed download kar sakte hain language
//  is bhi download kar sakte hain"). Every voice is spoken by sherpa-onnx
//  (SherpaEngine); nothing is shipped in the APK -- the user downloads the voices
//  they want.
//
//  FOUR SOURCES, each key once, the first source's:
//   1. rhasspy's own Piper catalog (huggingface.co/rhasspy/piper-voices, its
//      voices.json, read as it is) -- the NEWEST Piper voices, whose files are
//      converted for sherpa-onnx on the phone after the download (PiperText);
//   2. IhorShevchuk/piper1-voices-fp16-quantized's catalog, for the Piper voices
//      rhasspy does not have (Dii and Miro in eight languages, Polish, Turkish,
//      Persian, English);
//   3. single Piper voices with no catalog: Gujarati (Nita, Arjun), Odia (Ananya)
//      and Filipino, pinned to a commit, each file checked by its SHA-256 or git
//      blob hash;
//   4. sherpa-onnx's own models (assets/sherpa/models.json, written by
//      tools/sherpa/catalog.py from huggingface.co/csukuangfj, every repository
//      pinned to its commit and every file to its hash): Kokoro, Kitten, Matcha,
//      Coqui, MMS, Mimic 3, MeloTTS, the Chinese and other VITS voices, and the
//      Piper voices only sherpa-onnx publishes.
//
//  ON THE PHONE a voice is the folder files/sherpa/voices/<key>/ with its files and
//  voice.json (the catalog's entry for it, written LAST, so a folder without it is a
//  download that did not finish and is never used).
//
//  IN THE LANGUAGE LIST a downloaded voice is a voice row of the engine ENGINE
//  (rows): one row per language and country, its voices as the row's variants,
//  exactly as an engine's voices are. ENGINE is not a package, and that is the
//  point: no TextToSpeech client may ever be built for it -- AOSP's initTts binds
//  the DEFAULT engine, Easy Voice itself, when the one asked for is not installed --
//  so it never enters the engine list, the engine pool or a scan's engine list,
//  only the voice rows.
// ==========================================================================
object SherpaVoices {
    // The in-app engine's name in the settings since 2026-11-25 (when Easy Voice's
    // own Piper spoke it): kept, so a language set up on a voice stays set up.
    const val ENGINE = "com.sachinbaria.easyvoice.piper"
    const val ENGINE_NAME = "Sherpa-ONNX"

    private const val RHASSPY = "https://huggingface.co/rhasspy/piper-voices/resolve/main/"
    private const val COLLECTION = "https://huggingface.co/IhorShevchuk/piper1-voices-fp16-quantized/resolve/main/"
    private const val SAVED_RHASSPY = "voices.json"
    private const val SAVED_COLLECTION = "voices-more.json"
    private const val SHERPA_ASSET = "sherpa/models.json"

    private class Single(val repo: String, val revision: String, val key: String, val name: String,
                         val code: String, val nameNative: String, val nameEnglish: String, val countryEnglish: String,
                         val model: String, val modelSize: Long, val modelSha256: String,
                         val config: String, val configSize: Long, val configGitSha1: String, val sample: String)

    private val singles = listOf(
        Single("IhorShevchuk/piper-voice-gu-nita", "404b11175f9fead73581c9092067933c7e49f4fe", "gu_IN-nita-medium", "nita",
            "gu_IN", "ગુજરાતી", "Gujarati", "India",
            "gu_IN-nita-medium-model.onnx", 63516051L, "cd9d84dfad6d2e422a5efe3500b3ab3f401f7f2fbade7fcabb5abf498f1128d1",
            "gu_IN-nita-medium-model.onnx.json", 5268L, "0f673c33ab99abbdc881bb2c040b4a64935b7f3f", "samples/sample.mp3"),
        Single("IhorShevchuk/piper-voice-gu-arjun", "9379c78a2fcb11fbfbaa75044058cef2f827c5d3", "gu_IN-arjun-medium", "arjun",
            "gu_IN", "ગુજરાતી", "Gujarati", "India",
            "gu_IN-arjun-medium-model.onnx", 63516051L, "5640ec18b4925c3b8f544b975d7512352b7ed6f99a036badeb666284fb91f41f",
            "gu_IN-arjun-medium-model.onnx.json", 5270L, "0ad7ff6ba57087b02ac7a3a9ecb98131eab46c69", "samples/sample.mp3"),
        Single("IhorShevchuk/piper-voice-or-ananya", "d401d7620571b72c3ef0c59267ad7ef601577db1", "or_IN-ananya-medium", "ananya",
            "or_IN", "ଓଡ଼ିଆ", "Odia", "India",
            "or_IN-ananya-medium-model.onnx", 63516051L, "b0ea9db1991164fb93ae893804258608009c86441d8277ca4c086b2da31795cd",
            "or_IN-ananya-medium-model.onnx.json", 5261L, "e41bb24ce793619c2e335da2327361cc9c628cf4", "samples/sample.mp3"),
        Single("IhorShevchuk/piper-voice-tl-filipino", "f2cfe5d746916654b656a441bee21d5bb6e0886b", "tl_PH-filipino-medium", "filipino",
            "tl_PH", "Filipino", "Filipino", "Philippines",
            "tl_PH-filipino-medium-model.onnx", 63516051L, "eaf95311ff5c97ee6142440913b2b397986c622abeb1d548bccd896707ffb570",
            "tl_PH-filipino-medium-model.onnx.json", 5265L, "2d47ad17e1ac68a17a184fa43c2d85910860507a", "samples/sample.wav"),
    )

    // A single voice as a catalog entry, in rhasspy's own shape.
    private fun singleEntry(s: Single): JSONObject {
        val language = JSONObject().put("code", s.code).put("family", s.code.substringBefore('_'))
            .put("region", s.code.substringAfter('_', "")).put("name_native", s.nameNative)
            .put("name_english", s.nameEnglish).put("country_english", s.countryEnglish)
        val files = JSONObject()
            .put(s.model, JSONObject().put("size_bytes", s.modelSize).put("sha256_digest", s.modelSha256))
            .put(s.config, JSONObject().put("size_bytes", s.configSize).put("git_sha1", s.configGitSha1))
        return JSONObject().put("key", s.key).put("name", s.name).put("language", language)
            .put("quality", "medium").put("num_speakers", 1).put("speaker_id_map", JSONObject())
            .put("files", files).put(BASE_KEY, "https://huggingface.co/" + s.repo + "/resolve/" + s.revision + "/")
            .put(PREVIEW_KEY, s.sample)
    }

    // Where a voice's files are (its source's folder) and its recording, kept in its
    // entry so a downloaded voice's marker still knows them.
    private const val BASE_KEY = "easyvoice_base"
    private const val PREVIEW_KEY = "easyvoice_preview"

    // Piper voices whose text is turned into phonemes by something other than eSpeak
    // NG (read in each voice's .onnx.json: Hebrew, Japanese, both Lithuanian voices,
    // Thai -- their own phonemizers, each a further model or library -- and two
    // Chinese voices that read pinyin). They cannot speak here, so they are not
    // offered; a download also checks the config itself.
    private val OTHER_PHONEMIZER_FAMILIES = setOf("he", "ja", "lt", "th")
    private val OTHER_PHONEMIZER_KEYS = setOf("zh_CN-chaowen-medium", "zh_CN-xiao_ya-medium")
    private val SPOKEN_PHONEME_TYPES = setOf("espeak", "text")

    // A file of a voice: its path in its source, its size, the hash it is checked by
    // -- MD5 (the two Piper catalogs), SHA-256 (a model) or git's blob SHA-1 (a small
    // file) -- and, for a file kept somewhere else (Matcha's vocoder), its address.
    class FileInfo(val path: String, val size: Long, val md5: String, val sha256: String = "", val gitSha1: String = "",
                   val url: String = "")

    class Voice(val key: String, val name: String, val quality: String, val code: String, val family: String,
                val nameEnglish: String, val nameNative: String, val countryEnglish: String,
                val numSpeakers: Int, val files: List<FileInfo>, val entry: JSONObject,
                val base: String, previewPath: String?) {
        // A sherpa-onnx model's own description (SherpaConfig); null: a raw Piper
        // voice, converted when it is downloaded.
        val sherpa: JSONObject? = entry.optJSONObject("sherpa")
        // Its family's name: "Piper", "Kokoro", "Mimic 3" ...
        val engineFamily: String = entry.optString("engine_family", "").ifEmpty { "Piper" }
        val model: FileInfo? = if (sherpa != null) null else files.firstOrNull { it.path.endsWith(".onnx") }
        val config: FileInfo? = if (sherpa != null) null else files.firstOrNull { it.path.endsWith(".onnx.json") }
        val locale: Locale = localeOfCode(code, family)
        // Every language it speaks: its own, and a multilingual model's others.
        val locales: List<Locale> = run {
            val more = entry.optJSONArray("languages")
            if (more == null) listOf(locale) else {
                val out = ArrayList<Locale>()
                for (i in 0 until more.length()) {
                    val c = more.optString(i, "")
                    if (c.isNotEmpty()) out.add(localeOfCode(c, c.substringBefore('_')))
                }
                if (out.isEmpty()) listOf(locale) else out
            }
        }
        // A recording of the voice its source publishes (rhasspy's of its first speaker).
        val previewUrl: String? = previewPath?.let { url(it) }
        val downloadSize: Long = files.sumOf { it.size.coerceAtLeast(0L) }
        // A voice with several speakers: each speaker's name and id, by id. A
        // voice whose speakers have no names: "" a name.
        val speakers: List<Pair<String, Long>> = run {
            val map = entry.optJSONObject("speaker_id_map")
            val out = ArrayList<Pair<String, Long>>()
            val names = map?.keys()
            while (names != null && names.hasNext()) { val n = names.next(); out.add(n to map.optLong(n, -1L)) }
            val named = out.filter { it.second >= 0 }.sortedBy { it.second }
            when {
                named.size > 1 || (named.isNotEmpty() && entry.has("speaker_language")) -> named
                numSpeakers > 1 -> (0 until numSpeakers).map { "" to it.toLong() }
                else -> emptyList()
            }
        }
        // The language a speaker speaks (a multilingual model's), else the voice's.
        fun speakerLocale(name: String): Locale {
            val code = entry.optJSONObject("speaker_language")?.optString(name, "") ?: ""
            return if (code.isEmpty()) locale else localeOfCode(code, code.substringBefore('_'))
        }
        // A file's address. A path can hold letters outside ASCII (Portuguese's
        // "tugão"), and URL sends a path as it is given: each part is
        // percent-encoded.
        fun url(path: String): String = base + path.split('/').joinToString("/") { android.net.Uri.encode(it) }
        fun urlOf(info: FileInfo): String = info.url.ifEmpty { url(info.path) }
    }

    // "hi_IN" -> hi_IN. Norwegian's voices are Bokmål (their eSpeak voice is "nb"),
    // so they join Bokmål's row, as Norwegian text does (IsoCodes: no -> nob);
    // Filipino's ("tl_PH") join Filipino's row, "fil", as Android's voices and
    // detected Filipino text do (IsoCodes: tl -> fil). A three-letter code (Meta
    // MMS's models: "deu", "tha") is its two-letter one where there is one, as an
    // engine's voices are written; only a code that is that language's own
    // (round trip): Min Nan's "nan" is folded to "zh" for detection and stays "nan".
    @JvmStatic fun localeOfCode(code: String, family: String): Locale {
        val parts = code.split('_')
        val language = when {
            family == "no" || parts[0] == "no" -> "nb"
            family == "tl" || parts[0] == "tl" -> "fil"
            parts[0].length == 3 -> IsoCodes.toIso2(parts[0])?.takeIf { it.length == 2 && IsoCodes.toIso3(it) == parts[0] } ?: parts[0]
            else -> parts[0]
        }
        return localeOf(language, parts.getOrElse(1) { "" })
    }

    // ----- the catalog ----------------------------------------------------

    @JvmStatic fun parseCatalog(text: String): List<Voice> = parseCatalog(text, RHASSPY, "samples/speaker_0.mp3")

    private fun parseCatalog(text: String, base: String, preview: String): List<Voice> {
        val root = JSONObject(text)
        val out = ArrayList<Voice>(root.length())
        val keys = root.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val entry = root.optJSONObject(key) ?: continue
            // A list from the network names raw Piper voices and nothing else: where
            // its files come from is the app's (its source's base), and an entry
            // cannot pass itself off as one of the bundled sherpa-onnx models (whose
            // "sherpa" plan names the files the model reads).
            entry.remove("sherpa")
            entry.put(BASE_KEY, base)
            entry.remove(PREVIEW_KEY)
            var model: String? = null
            val paths = entry.optJSONObject("files")?.keys()
            while (paths != null && paths.hasNext()) {
                val path = paths.next()
                if (path.endsWith(".onnx")) { model = path; break }
            }
            if (model != null) entry.put(PREVIEW_KEY, model.substringBeforeLast('/') + "/" + preview)
            val voice = parseEntry(entry) ?: continue
            if (!speakable(voice)) continue
            out.add(voice)
        }
        out.sortBy { it.key }
        return out
    }

    // sherpa-onnx's own models (the asset), each its own entry.
    @JvmStatic fun parseSherpa(text: String): List<Voice> {
        val models = JSONObject(text).optJSONArray("models") ?: JSONArray()
        val out = ArrayList<Voice>(models.length())
        for (i in 0 until models.length()) parseEntry(models.optJSONObject(i) ?: continue)?.let { out.add(it) }
        return out
    }

    private fun speakable(voice: Voice): Boolean =
        voice.sherpa != null || (voice.family !in OTHER_PHONEMIZER_FAMILIES && voice.key !in OTHER_PHONEMIZER_KEYS && voice.model != null && voice.config != null)

    // The four sources as one list, each key once, the first source's.
    private fun merged(rhasspy: List<Voice>?, collection: List<Voice>?, sherpa: List<Voice>): List<Voice> {
        val byKey = LinkedHashMap<String, Voice>()
        for (voice in rhasspy.orEmpty()) byKey.putIfAbsent(voice.key, voice)
        for (voice in collection.orEmpty()) byKey.putIfAbsent(voice.key, voice)
        for (single in singles) parseEntry(singleEntry(single))?.takeIf { speakable(it) }?.let { byKey.putIfAbsent(it.key, it) }
        for (voice in sherpa) byKey.putIfAbsent(voice.key, voice)
        return byKey.values.sortedBy { it.key }
    }

    // A name the phone's files are kept under: a voice's key is its folder
    // (voiceDir), and a sherpa-onnx model's files keep their own names in it. The
    // lists come from the network (rhasspy's, and a third party's collection), so a
    // name that could leave its folder -- a path separator, "." or ".." -- makes
    // the entry unusable (Delete removes a voice's folder whole).
    private fun plainName(name: String): Boolean =
        name.isNotEmpty() && name != "." && name != ".." && name.none { it == '/' || it == '\\' || it == '\u0000' }

    private fun parseEntry(entry: JSONObject): Voice? = try {
        val key = entry.getString("key")
        // ... and no "#": a variant is "<key>#<speaker>" (keyOf).
        require(plainName(key) && SPEAKER_MARK !in key) { "unusable key" }
        val language = entry.getJSONObject("language")
        val isSherpa = entry.has("sherpa")
        val files = ArrayList<FileInfo>()
        val fileMap = entry.getJSONObject("files")
        val paths = fileMap.keys()
        while (paths.hasNext()) {
            val path = paths.next()
            if (isSherpa) require(plainName(path.substringAfterLast('/'))) { "unusable file name" }
            val info = fileMap.getJSONObject(path)
            files.add(FileInfo(path, info.optLong("size_bytes", -1L), info.optString("md5_digest", ""),
                info.optString("sha256_digest", ""), info.optString("git_sha1", ""), info.optString("url", "")))
        }
        val base = entry.optString(BASE_KEY, "").ifEmpty { RHASSPY }
        val model = files.firstOrNull { it.path.endsWith(".onnx") }
        val preview = entry.optString(PREVIEW_KEY, "").ifEmpty {
            if (isSherpa) "" else model?.let { it.path.substringBeforeLast('/') + "/samples/speaker_0.mp3" } ?: ""
        }
        Voice(key, entry.optString("name", ""), entry.optString("quality", ""),
            language.getString("code"), language.optString("family", ""),
            language.optString("name_english", ""), language.optString("name_native", ""),
            language.optString("country_english", ""), entry.optInt("num_speakers", 1), files, entry,
            base, preview.ifEmpty { null })
    } catch (_: Exception) { null }

    // The catalog as last read: from the network, else the copy saved with the last
    // successful read; sherpa-onnx's own models always (they come with the app).
    // null while nothing has answered.
    private val catalogFlow = MutableStateFlow<List<Voice>?>(null)
    val catalog: StateFlow<List<Voice>?> = catalogFlow.asStateFlow()
    // true when the network read failed and there is no saved copy either (the
    // sherpa-onnx models are shown all the same).
    private val catalogFailedFlow = MutableStateFlow(false)
    val catalogFailed: StateFlow<Boolean> = catalogFailedFlow.asStateFlow()
    @Volatile private var catalogJob: Job? = null
    @Volatile private var sherpaModels: List<Voice>? = null

    private fun sherpaModels(ctx: Context): List<Voice> = sherpaModels ?: try {
        ctx.assets.open(SHERPA_ASSET).use { parseSherpa(it.readBytes().decodeToString()) }
    } catch (ex: Exception) {
        EasyVoiceLogger.error(EasyVoiceLogger.TAG, "sherpa-onnx model list: " + ex.toString())
        emptyList()
    }.also { sherpaModels = it }

    // Downloads and the catalog read run here, not in a screen's scope: a voice keeps
    // downloading when the screen is turned or left.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun root(ctx: Context): File = File(ctx.filesDir, "sherpa")
    private fun voicesDir(ctx: Context): File = File(root(ctx), "voices")
    @JvmStatic fun voiceDir(ctx: Context, key: String): File = File(voicesDir(ctx), key)
    private fun markerFile(ctx: Context, key: String): File = File(voiceDir(ctx, key), "voice.json")
    // Where a file of a voice is kept in its folder: a raw Piper voice's model and
    // config under its key (SherpaConfig), a sherpa-onnx model's under their own
    // names.
    private fun localFile(ctx: Context, voice: Voice, info: FileInfo): File = when {
        voice.sherpa != null -> File(voiceDir(ctx, voice.key), info.path.substringAfterLast('/'))
        info === voice.model -> SherpaConfig.piperModel(voiceDir(ctx, voice.key), voice.key)
        else -> SherpaConfig.piperConfig(voiceDir(ctx, voice.key), voice.key)
    }

    // Shows the saved copies at once, then asks the network; a screen calls it when
    // it opens. One read at a time. rhasspy's list is the one that must answer; the
    // collection's adds its voices when it does.
    @JvmStatic fun loadCatalog(context: Context) {
        val ctx = context.applicationContext
        if (catalogJob?.isActive == true) return
        catalogFailedFlow.value = false
        catalogJob = scope.launch {
            val sherpa = sherpaModels(ctx)
            val savedRhasspy = File(root(ctx), SAVED_RHASSPY)
            val savedCollection = File(root(ctx), SAVED_COLLECTION)
            fun readSaved(file: File, base: String, preview: String): List<Voice>? =
                if (file.isFile) try { parseCatalog(file.readText(), base, preview) } catch (_: Exception) { null } else null
            if (catalogFlow.value == null) {
                val rhasspy = readSaved(savedRhasspy, RHASSPY, "samples/speaker_0.mp3")
                catalogFlow.value = merged(rhasspy, readSaved(savedCollection, COLLECTION, "sample.mp3"), sherpa)
            }
            fun save(file: File, text: String) {
                root(ctx).mkdirs()
                val tmp = File(root(ctx), file.name + ".part")
                tmp.writeText(text)
                if (!tmp.renameTo(file)) tmp.delete()
            }
            try {
                val text = httpGetText(RHASSPY + "voices.json")
                val rhasspy = parseCatalog(text, RHASSPY, "samples/speaker_0.mp3")
                if (rhasspy.isEmpty()) throw IOException("the voice list is empty")
                save(savedRhasspy, text)
                val collection = try {
                    val more = httpGetText(COLLECTION + "voices.json")
                    parseCatalog(more, COLLECTION, "sample.mp3").also { save(savedCollection, more) }
                } catch (ex: Exception) {
                    EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper voice list (more voices): " + ex.toString())
                    readSaved(savedCollection, COLLECTION, "sample.mp3")
                }
                catalogFlow.value = merged(rhasspy, collection, sherpa)
            } catch (ex: Exception) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper voice list: " + ex.toString())
                if (!savedRhasspy.isFile) catalogFailedFlow.value = true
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
    // The downloaded voices, for the screens (null until first read).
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
            if (!marker.isFile) continue
            val voice = try { parseEntry(JSONObject(marker.readText())) } catch (_: Exception) { null } ?: continue
            if (voice.key != key) continue
            if (!voice.files.all { localFile(ctx, voice, it).isFile }) continue
            if (voice.sherpa == null && !SherpaConfig.piperTokens(dir).isFile) continue
            out.add(voice)
        }
        out.sortBy { it.key }
        return out
    }

    @JvmStatic fun isInstalled(ctx: Context, key: String): Boolean = installed(ctx).any { it.key == key }
    @JvmStatic fun installedVoice(ctx: Context, key: String): Voice? = installed(ctx).firstOrNull { it.key == key }

    private fun speaks(voice: Voice, lang: String, country: String): Boolean = voice.locales.any {
        EngineFinder.iso3Of(it) == lang && (country.isEmpty() || EngineFinder.iso3CountryOf(it) == country)
    }

    // The voice a language set up on the engine speaks with: the variant it names
    // when that voice is on the phone; else ("*Default", or a voice deleted since)
    // the first voice of its language and country, then of its language.
    @JvmStatic fun resolve(ctx: Context, locale: Locale, variant: String): Voice? {
        val voices = installed(ctx)
        val key = keyOf(variant)
        if (key.isNotEmpty()) voices.firstOrNull { it.key == key }?.let { return it }
        val lang = EngineFinder.iso3Of(locale)
        val country = EngineFinder.iso3CountryOf(locale)
        voices.firstOrNull { speaks(it, lang, country) }?.let { return it }
        return voices.firstOrNull { speaks(it, lang, "") }
    }

    // The speaker a language's choice speaks with: the variant's own, else -- a
    // multilingual model's -- its first speaker of the language; -1 otherwise (the
    // voice's own default).
    @JvmStatic fun speakerFor(voice: Voice, locale: Locale, variant: String): Long {
        if (keyOf(variant) == voice.key) speakerOf(variant).let { if (it >= 0) return it }
        if (!voice.entry.has("speaker_language")) return -1L
        val lang = EngineFinder.iso3Of(locale)
        return voice.speakers.firstOrNull { EngineFinder.iso3Of(voice.speakerLocale(it.first)) == lang }?.second ?: -1L
    }

    // The downloaded voices as the scan's voice rows: one row per language and
    // country, "*Default" first and then each voice, as an engine's are.
    @JvmStatic fun rows(ctx: Context): List<EngineFinder.ScanVoice> {
        val rows = LinkedHashMap<String, EngineFinder.ScanVoice>()
        for (voice in installed(ctx)) {
            for (locale in voice.locales) {
                val row = rows.getOrPut(locale.toString()) {
                    EngineFinder.ScanVoice(ENGINE, ENGINE_NAME, locale, arrayListOf("*Default"))
                }
                if (voice.speakers.isEmpty()) { if (!row.variants.contains(voice.key)) row.variants.add(voice.key); continue }
                for ((name, id) in voice.speakers) {
                    if (voice.entry.has("speaker_language") && voice.speakerLocale(name) != locale) continue
                    val v = voice.key + SPEAKER_MARK + id
                    if (!row.variants.contains(v)) row.variants.add(v)
                }
            }
        }
        return ArrayList(rows.values)
    }

    // A VOICE OF SEVERAL SPEAKERS is one variant per speaker in the language's list:
    // "<key>#<speaker id>" (a key has no "#"). The speaker is the model's sid.
    private const val SPEAKER_MARK = '#'
    @JvmStatic fun keyOf(variant: String): String = variant.substringBefore(SPEAKER_MARK)
    // The speaker a variant names, or -1 for the voice's own default.
    @JvmStatic fun speakerOf(variant: String): Long =
        if (SPEAKER_MARK in variant) variant.substringAfter(SPEAKER_MARK).toLongOrNull() ?: -1L else -1L

    // The recording of one speaker: rhasspy publishes one per speaker
    // (samples/speaker_<id>.mp3); the other sources one per voice, or none.
    @JvmStatic fun previewUrlFor(voice: Voice, speaker: Long): String? {
        val model = voice.model ?: return voice.previewUrl
        if (voice.speakers.isEmpty() || speaker < 0 || voice.base != RHASSPY) return voice.previewUrl
        return voice.url(model.path.substringBeforeLast('/') + "/samples/speaker_" + speaker + ".mp3")
    }

    // A speaker's name as the screens show it: its own, else its number.
    @JvmStatic fun speakerLabel(ctx: Context, name: String, id: Long): String =
        name.ifEmpty { ctx.getString(R.string.sherpa_speaker_number, (id + 1).toString()) }

    // A voice's name with its family: "rohan, Piper"; a model named after its
    // family alone ("Kokoro 1.0") is its name.
    @JvmStatic fun nameWithFamily(ctx: Context, voice: Voice): String =
        if (voice.name.startsWith(voice.engineFamily)) voice.name
        else ctx.getString(R.string.name_and_detail, voice.name, voice.engineFamily)

    // A voice's name as the Voice setup screen's variant list shows it: "rohan,
    // Piper, Medium" instead of "hi_IN-rohan-medium". Any other engine's variant is
    // shown as it is.
    @JvmStatic fun variantLabel(ctx: Context, variant: String): String {
        val voice = installedFlow.value?.firstOrNull { it.key == keyOf(variant) } ?: return variant
        val label = ctx.getString(R.string.name_and_detail, nameWithFamily(ctx, voice), qualityLabel(ctx, voice.quality))
        val speaker = speakerOf(variant)
        val named = voice.speakers.firstOrNull { it.second == speaker } ?: return label
        return ctx.getString(R.string.name_and_detail, label, ctx.getString(R.string.sherpa_speaker_named, speakerLabel(ctx, named.first, named.second)))
    }

    @JvmStatic fun qualityLabel(ctx: Context, quality: String): String {
        val word = quality.substringBefore(' ')
        val rest = quality.substringAfter(' ', "")
        val named = when (word) {
            "x_low" -> ctx.getString(R.string.sherpa_quality_x_low)
            "low" -> ctx.getString(R.string.sherpa_quality_low)
            "medium" -> ctx.getString(R.string.sherpa_quality_medium)
            "high" -> ctx.getString(R.string.sherpa_quality_high)
            "" -> ctx.getString(R.string.sherpa_quality_standard)
            else -> word
        }
        return if (rest.isEmpty()) named else ctx.getString(R.string.name_and_detail, named, rest)
    }

    // THE TEST BUTTON'S SENTENCE. Piper's own test sentences (its repository's
    // etc/test_sentences/<language>.txt, the first sentence of each), shipped as the
    // asset piper/test_sentences.tsv: the engine's own sample, as every other engine's
    // Test reads its own (EngineSample). "" when there is none.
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
                dir.mkdirs()
                markerFile(ctx, voice.key).delete()
                if (voice.sherpa == null) downloadPiper(ctx, voice, dir) else downloadSherpa(ctx, voice)
                val tmp = File(dir, "voice.json.part")
                tmp.writeText(voice.entry.toString())
                if (!tmp.renameTo(markerFile(ctx, voice.key))) throw IOException("could not finish " + voice.key)
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Voice downloaded: " + voice.key }
                changed(ctx)
            } catch (ex: CancellationException) {
                dir.deleteRecursively()
                throw ex
            } catch (ex: UnsupportedException) {
                dir.deleteRecursively()
                failuresFlow.update { it + (voice.key to R.string.sherpa_failed_unsupported) }
            } catch (ex: Exception) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Voice " + voice.key + " download failed: " + ex.toString())
                dir.deleteRecursively()
                failuresFlow.update { it + (voice.key to if (ex is BadFileException) R.string.sherpa_failed_damaged else R.string.sherpa_failed_network) }
            } finally {
                downloadsFlow.update { it - voice.key }
                jobs.remove(voice.key)
            }
        }
        jobs[voice.key] = job
    }

    private class UnsupportedException : IOException("not speakable here")

    // A raw Piper voice: the config first (it is small, and it says whether the voice
    // can be spoken here at all, before 60 MB are fetched for nothing), then the
    // model; then sherpa-onnx's conversion (PiperText): tokens.txt and the model's
    // metadata.
    private suspend fun downloadPiper(ctx: Context, voice: Voice, dir: File) {
        val config = voice.config ?: throw IOException("no config")
        val model = voice.model ?: throw IOException("no model")
        val configFile = SherpaConfig.piperConfig(dir, voice.key)
        fetch(voice, config, configFile, 0L)
        val json = JSONObject(configFile.readText())
        if (phonemeType(json) !in SPOKEN_PHONEME_TYPES) throw UnsupportedException()
        val modelFile = SherpaConfig.piperModel(dir, voice.key)
        fetch(voice, model, modelFile, config.size.coerceAtLeast(0L))
        val tokens = PiperText.Tokens(json)
        val tokensTmp = File(dir, "tokens.txt.part")
        tokensTmp.writeText(tokens.text)
        PiperText.appendMetadata(modelFile, PiperText.metadataOf(json))
        if (!tokensTmp.renameTo(SherpaConfig.piperTokens(dir))) throw IOException("could not write tokens.txt")
    }

    // A sherpa-onnx model: every file it lists, each checked.
    private suspend fun downloadSherpa(ctx: Context, voice: Voice) {
        var before = 0L
        for (info in voice.files) {
            fetch(voice, info, localFile(ctx, voice, info), before)
            before += info.size.coerceAtLeast(0L)
        }
    }

    @JvmStatic fun cancel(key: String) { jobs[key]?.cancel() }

    @JvmStatic fun delete(context: Context, key: String) {
        val ctx = context.applicationContext
        scope.launch {
            SherpaEngine.forget(key)
            voiceDir(ctx, key).deleteRecursively()
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Voice deleted: " + key }
            changed(ctx)
        }
    }

    // The phoneme type as Piper's PiperConfig.from_dict reads it: absent means eSpeak.
    @JvmStatic fun phonemeType(config: JSONObject): String =
        if (!config.has("phoneme_type") || config.isNull("phoneme_type")) "espeak" else config.optString("phoneme_type", "espeak")

    private class BadFileException(message: String) : IOException(message)

    // One file: fetched into "<name>.part", its size and hash checked against its
    // source's, then renamed into place.
    private suspend fun fetch(voice: Voice, info: FileInfo, dest: File, before: Long) {
        val key = voice.key
        val total = voice.downloadSize
        val part = File(dest.parentFile, dest.name + ".part")
        val digest = MessageDigest.getInstance(when {
            info.md5.isNotEmpty() -> "MD5"
            info.sha256.isNotEmpty() -> "SHA-256"
            else -> "SHA-1"
        })
        val expected = info.md5.ifEmpty { info.sha256 }.ifEmpty { info.gitSha1 }
        // git's blob hash covers a header and then the content.
        if (info.md5.isEmpty() && info.sha256.isEmpty() && info.gitSha1.isNotEmpty()) digest.update(("blob " + info.size + "\u0000").toByteArray(Charsets.US_ASCII))
        var received = 0L
        val conn = connect(voice.urlOf(info))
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
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        if ((info.size >= 0 && received != info.size) || (expected.isNotEmpty() && !hash.equals(expected, ignoreCase = true))) {
            part.delete()
            throw BadFileException(info.path + ": " + received + " bytes, " + digest.algorithm + " " + hash)
        }
        if (!part.renameTo(dest)) { part.delete(); throw IOException("could not save " + dest.name) }
        downloadsFlow.update { it + (key to Progress(before + received, total)) }
    }

    // The voices on the phone changed: read them again, and put them in the
    // language list (EngineFinder.inAppVoicesChanged).
    private fun changed(ctx: Context) {
        installedFlow.value = readInstalled(ctx)
        EngineFinder.inAppVoicesChanged(ctx)
    }

    // THE OLD ENGINES' FILES (as the service starts): Easy Voice's own Piper kept its
    // voices split for streaming in files/piper (the whole model was deleted after
    // the split, so sherpa-onnx cannot read them -- they are downloaded again), and
    // Ninada's, Meta MMS's and Supertonic's models their own folders.
    @JvmStatic fun deleteOldFiles(ctx: Context) {
        for (dir in listOf("piper", "ninada", "mms", "supertonic")) {
            try { File(ctx.filesDir, dir).let { if (it.exists()) it.deleteRecursively() } } catch (_: Throwable) {}
        }
    }
}
