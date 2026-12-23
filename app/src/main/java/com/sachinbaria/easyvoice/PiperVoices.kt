package com.sachinbaria.easyvoice

import android.content.Context
import android.os.Build
import android.os.storage.StorageManager
import androidx.annotation.RequiresApi
import androidx.core.content.getSystemService
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Locale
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
import okio.ByteString.Companion.toByteString
import okio.blackholeSink
import okio.buffer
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
//  exactly as an engine's voices are. ENGINE is not a package (it is this app's
//  own id plus ".piper", a name and nothing more), and that is the point: no TextToSpeech client may ever be built for it -- AOSP's initTts
//  binds the DEFAULT engine, Easy Voice itself, when the one asked for is not
//  installed -- so it never enters the engine list, the engine pool or a scan's
//  engine list, only the voice rows. The service speaks it itself (PiperEngine).
// ==========================================================================
object PiperVoices {
    // DERIVED FROM THE APP'S OWN ID (2026-12-23). It is still not a package: it is
    // a NAME in the voice rows, and no TextToSpeech client is ever built for it
    // (see the header). Typed out by hand it would survive an applicationId change
    // and leave every language set up on Piper pointing at a name the code no
    // longer writes, so it is built from the one value that defines the app. The
    // exact string must not change - it is stored in users' settings as a
    // language's engine - and PiperVoicesTest pins it.
    val ENGINE: String = BuildConfig.APPLICATION_ID + ".piper"
    const val ENGINE_NAME = "Piper"

    // EVERY PIPER VOICE, EACH ONCE (owner, 2026-11-25: "Gujarati ki bhi voice
    // chahie ... Puri list complete A to Z sare voices or sare quality ki ...
    // list mein double double voices Nahin honi chahie"). Three sources, in this
    // order, a voice's key (language_COUNTRY-name-quality) taken from the first
    // that has it:
    //  1. rhasspy's own catalog -- Piper's voices, the original files;
    //  2. IhorShevchuk/piper1-voices-fp16-quantized's catalog, for the voices
    //     rhasspy does not have (Dii and Miro in eight languages, Polish,
    //     Turkish, Persian, English): its own voices.json, each with size and
    //     MD5. (Its other files -- the same rhasspy voices again in fp16, int8
    //     and split -- are the same voices: not listed again.)
    //  3. single voices with no catalog: Gujarati (Nita, Arjun), Odia (Ananya)
    //     and Filipino, the first Piper voices for these languages
    //     (IhorShevchuk/piper-voice-*, November 2026), pinned to a commit, each
    //     file checked by its SHA-256 or git blob hash.
    private const val RHASSPY = "https://huggingface.co/rhasspy/piper-voices/resolve/main/"
    private const val COLLECTION = "https://huggingface.co/IhorShevchuk/piper1-voices-fp16-quantized/resolve/main/"
    private const val SAVED_RHASSPY = "voices.json"
    private const val SAVED_COLLECTION = "voices-more.json"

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

    // A single voice as a catalog entry, in rhasspy's own shape, so the marker
    // file and the screen read it like any other.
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

    // Where a voice's files are (its source's folder) and its recording, kept in
    // its entry so a downloaded voice's marker still knows them. An entry
    // without them is rhasspy's (every voice downloaded before 2026-11-25).
    private const val BASE_KEY = "easyvoice_base"
    private const val PREVIEW_KEY = "easyvoice_preview"

    // Voices whose text is turned into phonemes by something other than eSpeak NG
    // (read in each voice's .onnx.json, 2026-11-25: Hebrew, Japanese, both
    // Lithuanian voices, Thai -- their own phonemizers, each a further model or
    // library -- and two Chinese voices that read pinyin). They cannot speak here,
    // so they are not offered; a download also checks the config itself, for a
    // voice added to the catalog later.
    private val OTHER_PHONEMIZER_FAMILIES = setOf("he", "ja", "lt", "th")
    private val OTHER_PHONEMIZER_KEYS = setOf("zh_CN-chaowen-medium", "zh_CN-xiao_ya-medium")
    private val SPOKEN_PHONEME_TYPES = setOf("espeak", "text")

    // A file of a voice: its path in its source, its size, and the hash it is
    // checked by -- MD5 (the two catalogs), SHA-256 (a single voice's model) or
    // git's blob SHA-1 (a single voice's small config).
    class FileInfo(val path: String, val size: Long, val md5: String, val sha256: String = "", val gitSha1: String = "")

    class Voice(val key: String, val name: String, val quality: String, val code: String, val family: String,
                val nameEnglish: String, val nameNative: String, val countryEnglish: String,
                val numSpeakers: Int, val files: List<FileInfo>, val entry: JSONObject,
                val base: String, previewPath: String?) {
        val model: FileInfo? = files.firstOrNull { it.path.endsWith(".onnx") }
        val config: FileInfo? = files.firstOrNull { it.path.endsWith(".onnx.json") }
        val locale: Locale = localeOfCode(code, family)
        // A recording of the voice its source publishes (rhasspy's of its first
        // speaker).
        val previewUrl: String? = previewPath?.let { url(it) }
        val downloadSize: Long = (model?.size ?: 0L) + (config?.size ?: 0L)
        // A voice with several speakers: each speaker's name and id, by id (its
        // speaker_id_map). Empty for a voice of one speaker.
        val speakers: List<Pair<String, Long>> = if (numSpeakers <= 1) emptyList() else {
            val map = entry.optJSONObject("speaker_id_map")
            val out = ArrayList<Pair<String, Long>>()
            val names = map?.keys()
            while (names != null && names.hasNext()) { val name = names.next(); out.add(name to map.optLong(name, -1L)) }
            out.filter { it.second >= 0 }.sortedBy { it.second }
        }
        // A file's address. A path can hold letters outside ASCII (Portuguese's
        // "tugão"), and URL sends a path as it is given: each part is
        // percent-encoded.
        fun url(path: String): String = base + path.split('/').joinToString("/") { android.net.Uri.encode(it) }
    }

    // "hi_IN" -> hi_IN. Norwegian's voices are Bokmål (their eSpeak voice is "nb"),
    // so they join Bokmål's row, as Norwegian text does (IsoCodes: no -> nob);
    // Filipino's ("tl_PH") join Filipino's row, "fil", as Android's voices and
    // detected Filipino text do (IsoCodes: tl -> fil).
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

    // One source's catalog (rhasspy's when none is named). `preview`: where a
    // voice's recording is beside its model.
    @JvmStatic fun parseCatalog(text: String): List<Voice> = parseCatalog(text, RHASSPY, "samples/speaker_0.mp3")

    private fun parseCatalog(text: String, base: String, preview: String): List<Voice> {
        val root = JSONObject(text)
        val out = ArrayList<Voice>(root.length())
        val keys = root.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val entry = root.optJSONObject(key) ?: continue
            // A list from the network does not choose where its files come from
            // or which recording is its preview: its source's are set here,
            // whatever the entry says (only a voice.json we wrote carries ours).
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

    private fun speakable(voice: Voice): Boolean =
        voice.family !in OTHER_PHONEMIZER_FAMILIES && voice.key !in OTHER_PHONEMIZER_KEYS && voice.model != null && voice.config != null

    // The three sources as one list, each key once, the first source's.
    private fun merged(rhasspy: List<Voice>?, collection: List<Voice>?): List<Voice> {
        val byKey = LinkedHashMap<String, Voice>()
        for (voice in rhasspy.orEmpty()) byKey.putIfAbsent(voice.key, voice)
        for (voice in collection.orEmpty()) byKey.putIfAbsent(voice.key, voice)
        for (single in singles) parseEntry(singleEntry(single))?.takeIf { speakable(it) }?.let { byKey.putIfAbsent(it.key, it) }
        return byKey.values.sortedBy { it.key }
    }

    // A KEY IS A PLAIN NAME. A voice's key is its folder on the phone, the lists
    // come from the network (rhasspy's, and a third party's collection), and
    // Delete removes a voice's folder whole: a key with a path separator, NUL,
    // "." or ".." -- or "#", which splits a variant (keyOf) -- makes the entry
    // unusable. Every real key passes ("pt_PT-tugão-medium" included).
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
        val base = entry.optString(BASE_KEY, "").ifEmpty { RHASSPY }
        val model = files.firstOrNull { it.path.endsWith(".onnx") }
        val preview = entry.optString(PREVIEW_KEY, "").ifEmpty { model?.let { it.path.substringBeforeLast('/') + "/samples/speaker_0.mp3" } ?: "" }
        Voice(key, entry.optString("name", ""), entry.optString("quality", ""),
            language.getString("code"), language.optString("family", ""),
            language.optString("name_english", ""), language.optString("name_native", ""),
            language.optString("country_english", ""), entry.optInt("num_speakers", 1), files, entry,
            base, preview.ifEmpty { null })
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
    // A voice split for streaming (PiperSplit): its two halves, and split.json,
    // written last, saying the halves were checked (PiperEngine.splitVoice).
    @JvmStatic fun encoderFile(ctx: Context, key: String): File = File(voiceDir(ctx, key), "$key.encoder.onnx")
    @JvmStatic fun decoderFile(ctx: Context, key: String): File = File(voiceDir(ctx, key), "$key.decoder.onnx")
    @JvmStatic fun splitInfoFile(ctx: Context, key: String): File = File(voiceDir(ctx, key), "split.json")

    // A checked split: the loudest raw sample of the check (where the voice's
    // streamed level starts) and whether the latent is float16.
    class SplitInfo(val peak: Float, val float16: Boolean)

    // The split's own version: a split made by another version is not used, and
    // a voice whose split failed this version's check is not tried again.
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
        if (!tmp.renameTo(splitInfoFile(ctx, key))) { tmp.delete(); throw IOException("could not write split.json") }
    }

    private fun splitFailedFile(ctx: Context, key: String): File = File(voiceDir(ctx, key), "split.failed")
    @JvmStatic fun splitFailed(ctx: Context, key: String): Boolean =
        try { splitFailedFile(ctx, key).readText().trim() == SPLIT_VERSION.toString() } catch (_: Exception) { false }
    @JvmStatic fun markSplitFailed(ctx: Context, key: String) {
        try { splitFailedFile(ctx, key).writeText(SPLIT_VERSION.toString()) } catch (_: Exception) {}
    }

    // A whole model this build's ONNX Runtime has opened (PiperEngine.checkOpens):
    // not asked again until the build changes.
    private fun opensFile(ctx: Context, key: String): File = File(voiceDir(ctx, key), "opens")
    @JvmStatic fun opensWith(ctx: Context, key: String, runtime: String): Boolean =
        try { opensFile(ctx, key).readText().trim() == runtime } catch (_: Exception) { false }
    @JvmStatic fun markOpens(ctx: Context, key: String, runtime: String) {
        try { opensFile(ctx, key).writeText(runtime) } catch (_: Exception) {}
    }

    // The text a split is checked with: Piper's own test sentence for the
    // voice's language, else the language's own name.
    @JvmStatic fun calibrationText(ctx: Context, key: String): String {
        val voice = installedVoice(ctx, key) ?: return "a"
        return sample(ctx, voice.locale).ifEmpty { voice.nameNative }.ifEmpty { voice.nameEnglish }.ifEmpty { "a" }
    }

    // Shows the saved copies at once, then asks the network; a screen calls it
    // when it opens. One read at a time. rhasspy's list is the one that must
    // answer; the collection's adds its voices when it does.
    @JvmStatic fun loadCatalog(context: Context) {
        val ctx = context.applicationContext
        if (catalogJob?.isActive == true) return
        catalogFailedFlow.value = false
        catalogJob = scope.launch {
            val savedRhasspy = File(root(ctx), SAVED_RHASSPY)
            val savedCollection = File(root(ctx), SAVED_COLLECTION)
            fun readSaved(file: File, base: String, preview: String): List<Voice>? =
                if (file.isFile) try { parseCatalog(file.readText(), base, preview) } catch (_: Exception) { null } else null
            if (catalogFlow.value == null) {
                val rhasspy = readSaved(savedRhasspy, RHASSPY, "samples/speaker_0.mp3")
                if (rhasspy != null) catalogFlow.value = merged(rhasspy, readSaved(savedCollection, COLLECTION, "sample.mp3"))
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
                catalogFlow.value = merged(rhasspy, collection)
            } catch (ex: Exception) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper voice list: " + ex.toString())
                if (catalogFlow.value == null) catalogFailedFlow.value = true
            }
        }
    }

    private fun connect(url: String): HttpURLConnection = answered(open(url), url)
    // Configured, not yet connected: the first call that needs the answer
    // (responseCode, answered) connects.
    // THE TWO TIMEOUTS, NAMED AND EXPLAINED (J-42, 2026-12-23). They are this app's
    // own numbers, not a platform default, and nothing in the sources publishes a
    // recommendation for them -- so they are stated as what they are: a bound that
    // turns a dead connection into a reported failure instead of a download that
    // never finishes. A voice model is tens of megabytes over a mobile link, so the
    // read bound has to survive a long silence on a slow network (30 s) while still
    // being short enough that a stalled socket is retried by the user in the same
    // minute; the connect bound (20 s) is a handshake, which either answers quickly
    // or not at all. Every read is checked for cancellation per 64 KiB, so a long
    // download is never cut by these -- only a connection that has stopped.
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
            if (!finished(ctx, key)) continue
            val voice = try { parseEntry(JSONObject(markerFile(ctx, key).readText())) } catch (_: Exception) { null } ?: continue
            if (voice.key != key) continue
            out.add(voice)
        }
        out.sortBy { it.key }
        return out
    }

    // A voice's folder holds a voice that can be read: its entry (voice.json,
    // written LAST by a download or a take-back), its config, and the whole model
    // or the two halves it was split into. The list above and the clean-up below
    // (deleteUnfinished) ask the same question.
    private fun finished(ctx: Context, key: String): Boolean =
        markerFile(ctx, key).isFile && configFile(ctx, key).isFile &&
            (modelFile(ctx, key).isFile || splitInfo(ctx, key) != null)

    // FOLDERS NO VOICE WILL EVER BE READ FROM (2026-12-11), deleted as the service
    // starts (InAppVoices.deleteRemovedFiles): a download the process died in (its
    // config and up to 60 MB of model left behind, with no voice.json), or a
    // folder a split was still writing into while the voice was deleted. Such a
    // folder was listed nowhere -- not on the Downloaded voices list, so no Delete
    // could reach it -- and was never removed. A voice being downloaded right now
    // is never touched: the decision and the deletion are one step under
    // filesLock, which a download takes to register itself before its first file.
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

    // The voice a language set up on Piper speaks with: the variant it names when
    // that voice is on the phone; else ("*Default", or a voice deleted since) the
    // first voice of its language and country, then of its language.
    @JvmStatic fun resolve(ctx: Context, locale: Locale, variant: String): Voice? {
        val voices = installed(ctx)
        val key = keyOf(variant)
        if (key.isNotEmpty()) voices.firstOrNull { it.key == key }?.let { return it }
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
            if (voice.speakers.isEmpty()) { if (!row.variants.contains(voice.key)) row.variants.add(voice.key) }
            else for ((_, id) in voice.speakers) { val v = voice.key + SPEAKER_MARK + id; if (!row.variants.contains(v)) row.variants.add(v) }
        }
        return ArrayList(rows.values)
    }

    // A VOICE OF SEVERAL SPEAKERS (owner, 2026-11-25: "sare voices") is one
    // variant per speaker in the language's list: "<key>#<speaker id>" (a key
    // has no "#"). The speaker is what the model's sid input is given.
    private const val SPEAKER_MARK = '#'
    @JvmStatic fun keyOf(variant: String): String = variant.substringBefore(SPEAKER_MARK)
    // The speaker a variant names, or -1 for the voice's own default.
    @JvmStatic fun speakerOf(variant: String): Long =
        if (SPEAKER_MARK in variant) variant.substringAfter(SPEAKER_MARK).toLongOrNull() ?: -1L else -1L

    // The recording of one speaker: rhasspy publishes one per speaker
    // (samples/speaker_<id>.mp3); the other sources one per voice.
    @JvmStatic fun previewUrlFor(voice: Voice, speaker: Long): String? {
        val model = voice.model ?: return voice.previewUrl
        if (voice.speakers.isEmpty() || speaker < 0 || voice.base != RHASSPY) return voice.previewUrl
        return voice.url(model.path.substringBeforeLast('/') + "/samples/speaker_" + speaker + ".mp3")
    }

    // A voice's name as the Voice setup screen's variant list shows it: "rohan,
    // Medium" instead of "hi_IN-rohan-medium". Any other engine's variant is
    // shown as it is.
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

    // A download in progress: bytes received of the total, and whether every byte
    // is here and the voice is being made ready to speak (its open check and, on
    // a phone that never had it, eSpeak NG's data), which the screen says.
    class Progress(val done: Long, val total: Long, val preparing: Boolean = false)
    private val downloadsFlow = MutableStateFlow<Map<String, Progress>>(emptyMap())
    val downloads: StateFlow<Map<String, Progress>> = downloadsFlow.asStateFlow()
    // Why the last download of a voice failed (a string resource), until it is
    // tried again.
    private val failuresFlow = MutableStateFlow<Map<String, Int>>(emptyMap())
    val failures: StateFlow<Map<String, Int>> = failuresFlow.asStateFlow()
    private val jobs = ConcurrentHashMap<String, Job>()
    // The connection a download is reading now, by voice, so Cancel can close it
    // (cancel): a read blocked on a stalled network ends only with its socket.
    private val connections = ConcurrentHashMap<String, HttpURLConnection>()

    // Held while a download registers itself, and while the clean-up decides on
    // and deletes a folder (deleteUnfinished): one never meets the other halfway.
    private val filesLock = Any()

    // ONE DOWNLOAD OF A VOICE AT A TIME, UNTIL IT HAS ENDED (2026-12-16, found by a
    // download against a stalled local server). The test used to be "a job that
    // is still active": a cancelled download is not active, yet it lives on until
    // its read returns -- and on a stalled network that read waited out its 30 s
    // timeout, because Cancel did not touch the connection. Download pressed again
    // meanwhile started a second download of the same voice into the same folder;
    // the second finished and said "Downloaded", then the first woke, saw it was
    // cancelled and deleted the folder: the voice was gone. Its finally also took
    // the second one's progress and job off the maps. Now a voice's job is in the
    // map from before it runs (LAZY, then start) until its own finally removes it
    // -- only itself -- and no other download of that voice starts meanwhile; and
    // Cancel closes the connection, so a cancelled download ends at once.
    @JvmStatic fun download(context: Context, voice: Voice) {
        val ctx = context.applicationContext
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val dir = voiceDir(ctx, voice.key)
            try {
                val config = voice.config ?: throw IOException("no config")
                val model = voice.model ?: throw IOException("no model")
                dir.mkdirs()
                if (!roomFor(ctx, voice.downloadSize)) {
                    failuresFlow.update { it + (voice.key to R.string.piper_failed_storage) }
                    dir.deleteRecursively()
                    return@launch
                }
                markerFile(ctx, voice.key).delete()
                // The config first: it is small, and it says whether the voice can
                // be spoken here at all, before 60 MB are fetched for nothing.
                fetch(voice, config, configFile(ctx, voice.key), 0L)
                val type = phonemeType(JSONObject(configFile(ctx, voice.key).readText()))
                if (type !in SPOKEN_PHONEME_TYPES) {
                    failuresFlow.update { it + (voice.key to R.string.piper_failed_unsupported) }
                    dir.deleteRecursively()
                    return@launch
                }
                fetch(voice, model, modelFile(ctx, voice.key), config.size.coerceAtLeast(0L))
                // Every byte is here; what follows makes the voice ready to speak,
                // and the screen says "Preparing the voice" rather than "100%".
                downloadsFlow.update { it + (voice.key to Progress(voice.downloadSize, voice.downloadSize, preparing = true)) }
                // And whether ONNX Runtime can open the model at all: a voice it
                // refuses is not installed to fail at every word
                // (PiperEngine.cannotOpen).
                if (PiperEngine.cannotOpen(modelFile(ctx, voice.key))) {
                    failuresFlow.update { it + (voice.key to R.string.piper_failed_unusable) }
                    dir.deleteRecursively()
                    return@launch
                }
                // Opening it takes up to a second and asks nothing of the job: a
                // Cancel pressed meanwhile is honoured here, before the voice is
                // marked installed (CancellationException below removes it).
                ensureActive()
                // And eSpeak NG's data for this voice's language, without which a
                // voice of eSpeak phonemes cannot speak: its language file and its
                // dictionary come from eSpeak NG's own repository and are checked
                // here, so "Downloaded" is never said of a voice that cannot speak
                // yet (PiperEngine.ensureLanguage). English comes with every
                // language, because eSpeak speaks an English word inside another
                // language only while English's dictionary is there. It runs on
                // Piper's own thread, as every use of eSpeak NG does; a Cancel stops
                // this wait, not the setup.
                val espeak = JSONObject(configFile(ctx, voice.key).readText())
                    .optJSONObject("espeak")?.optString("voice", "").orEmpty()
                if (type != "text" && !PiperEngine.awaitLanguage(ctx, espeak.ifEmpty { voice.code.substringBefore('_').lowercase() })) {
                    failuresFlow.update { it + (voice.key to R.string.piper_failed_setup) }
                    dir.deleteRecursively()
                    return@launch
                }
                ensureActive()
                val tmp = File(dir, "voice.json.part")
                tmp.writeText(voice.entry.toString())
                if (!tmp.renameTo(markerFile(ctx, voice.key))) throw IOException("could not finish " + voice.key)
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Piper voice downloaded: " + voice.key }
                changed(ctx)
                // Split for streaming now, before its first word (PiperEngine).
                PiperEngine.prepare(ctx, voice.key)
            } catch (ex: CancellationException) {
                dir.deleteRecursively()
                throw ex
            } catch (ex: Exception) {
                dir.deleteRecursively()
                // Cancel closed the connection under a read (cancel): the read's
                // IOException is the Cancel, not a failed download.
                if (!isActive) return@launch
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper voice " + voice.key + " download failed: " + ex.toString())
                failuresFlow.update { it + (voice.key to when {
                    ex is BadFileException -> R.string.piper_failed_damaged
                    noSpace(ex) -> R.string.piper_failed_storage
                    else -> R.string.piper_failed_network
                }) }
            } finally {
                downloadsFlow.update { it - voice.key }
                jobs.remove(voice.key, coroutineContext[Job])
            }
        }
        if (jobs.putIfAbsent(voice.key, job) != null) { job.cancel(); return }
        failuresFlow.update { it - voice.key }
        // From here until the download ends (its finally) the clean-up leaves the
        // voice's folder alone.
        synchronized(filesLock) { downloadsFlow.update { it + (voice.key to Progress(0, voice.downloadSize)) } }
        job.start()
    }

    // The job first, then the connection: a fetch that registers its connection
    // after this read the map finds the job cancelled when it checks, right after
    // registering (fetch); one that registered before is closed. Android's
    // HttpURLConnection is OkHttp's, whose disconnect() closes the raw socket
    // (HttpEngine.cancel -> StreamAllocation.cancel -> RealConnection.cancel:
    // "Close the raw socket so we don't end up doing synchronous I/O", read in
    // AOSP external/okhttp), so the read blocked on it fails at once. It is done
    // off the caller's thread -- Cancel is a tap on the main thread, and an
    // implementation may wait in disconnect (the desktop JDK's waits for the read).
    // The connection is the one read here, never a later download's.
    // ROOM FOR THE VOICE, ASKED BEFORE IT IS FETCHED (2026-12-16). A phone without
    // the space downloaded for minutes and failed at the end with "The download
    // failed. Check the internet connection" -- the wrong advice, so a blind user
    // tried again and again. Android's own pre-flight check is StorageManager's
    // getAllocatableBytes (API 26: "best used as a pre-flight check, such as
    // deciding if there is enough space to store an entire music album before you
    // allocate space", read in AOSP), which counts the cache the system may clear,
    // and allocateBytes, which clears it ("will cause the system to delete any
    // cached files necessary to satisfy your request"). Below API 26, and when the
    // volume cannot answer, the file system's usable space; no answer at all is no
    // verdict, and the download goes on to meet the disk itself (noSpace).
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
    // A write that failed for want of space: ENOSPC, wherever it is in the causes
    // (Android's FileOutputStream throws IOException caused by ErrnoException).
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

    // The voice is unloaded first, and its folder is deleted after any split of
    // it in flight (PiperEngine.forget): a split still writing its halves into the
    // folder being deleted left a folder of tens of megabytes behind it.
    @JvmStatic fun delete(context: Context, key: String) {
        val ctx = context.applicationContext
        PiperEngine.forget(key) {
            try { voiceDir(ctx, key).deleteRecursively() }
            catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper voice " + key + " delete: " + ex.toString()) }
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Piper voice deleted: " + key }
            changed(ctx)
        }
    }

    // The phoneme type as Piper's PiperConfig.from_dict reads it: absent means eSpeak.
    @JvmStatic fun phonemeType(config: JSONObject): String =
        if (!config.has("phoneme_type") || config.isNull("phoneme_type")) "espeak" else config.optString("phoneme_type", "espeak")

    private class BadFileException(message: String) : IOException(message)

    // One file: fetched into "<name>.part", its size and hash checked against
    // its source's, then renamed into place.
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
            // The platform's DigestInputStream feeds the digest as the bytes pass
            // (2026-12-11; a digest.update of our own did it in this loop). The
            // loop itself stays: it honours Cancel and reports the progress.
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
        // FEWER BYTES THAN PUBLISHED IS THE CONNECTION (2026-12-16): the body ended
        // early -- the network dropped it -- and "The downloaded file was damaged"
        // sent the user looking at the file instead of the connection. More bytes
        // than published, or the right size with the wrong hash, is a damaged file.
        if (info.size >= 0 && received < info.size) {
            part.delete()
            throw IOException(info.path + ": the connection ended after " + received + " of " + info.size + " bytes")
        }
        if ((info.size >= 0 && received != info.size) || (expected.isNotEmpty() && !hash.equals(expected, ignoreCase = true))) {
            part.delete()
            throw BadFileException(info.path + ": " + received + " bytes, " + digest.algorithm + " " + hash)
        }
        if (!part.renameTo(dest)) { part.delete(); throw IOException("could not save " + dest.name) }
        downloadsFlow.update { it + (key to Progress(before + received, total)) }
    }

    // A file's hash, as its source publishes it: MD5 (the two catalogs), SHA-256
    // (a single voice's model) or git's blob SHA-1 (a single voice's small
    // config), which covers a header and then the content.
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

    // Whether a file on the phone is exactly the published one: its size, and its
    // hash when the source gives one.
    private fun matches(file: File, info: FileInfo): Boolean {
        if (info.size >= 0 && file.length() != info.size) return false
        val expected = expectedHash(info)
        if (expected.isEmpty()) return true
        return hexDigest(file, digestFor(info)).equals(expected, ignoreCase = true)
    }

    // A file's digest as hex. The platform's DigestInputStream feeds the digest,
    // Kotlin's copyTo reads the file through it into Okio's blackhole, and Okio's
    // ByteString writes the hex (2026-12-11: a read loop and "%02x".format of our
    // own did both). PiperEngine checks the eSpeak NG dictionaries with it.
    @JvmStatic fun hexDigest(file: File, digest: MessageDigest): String {
        DigestInputStream(file.inputStream(), digest).use { input ->
            blackholeSink().buffer().outputStream().use { input.copyTo(it, 64 * 1024) }
        }
        return digest.digest().toByteString().hex()
    }

    // ----- voices downloaded with the sherpa-onnx build (2026-12-02) ---------
    // That build kept a Piper voice in files/sherpa/voices/<key>/: the model, its
    // config and voice.json (the catalog's entry) as here, and two things of its
    // own -- tokens.txt, and sherpa-onnx's metadata APPENDED to the model file
    // (protobuf entries after the model's own bytes). So the first size_bytes
    // bytes of its model are the published model unchanged: each such voice is
    // taken back -- the model cut to its published size, it and the config
    // checked by their published hashes exactly as a download is, then moved here
    // with its entry -- and is split for streaming at the service's start like
    // any voice not yet split. A sherpa-onnx model of its own (its entry has a
    // "sherpa" plan), a voice already here, or a file that does not check is
    // left to be deleted with that folder (InAppVoices.deleteRemovedFiles).
    // A DATED MIGRATION (J-42, 2026-12-23). This takes back the folders a build
    // that shipped sherpa-onnx under Piper's name left behind. It is a migration,
    // not a feature, and it has an end: retire it in the first build cut after
    // 2027-03-23 (three months from this decision), by which time every installation
    // that could hold those folders has updated twice. The evidence for retiring it
    // is the debug line below -- if nothing has been adopted for months, the code is
    // dead and the folders it reads are gone; if something is still adopted, the date
    // moves with the reason written here rather than silently.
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
                if (!model.renameTo(modelFile(ctx, voice.key)) || !config.renameTo(configFile(ctx, voice.key))) { target.deleteRecursively(); continue }
                val tmp = File(target, "voice.json.part")
                tmp.writeText(entry.toString())
                if (!tmp.renameTo(markerFile(ctx, voice.key))) { target.deleteRecursively(); continue }
                adopted++
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Piper voice " + voice.key + " taken back from sherpa-onnx's folder" }
            } catch (ex: Exception) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper voice from sherpa-onnx " + dir.name + ": " + ex.toString())
            }
        }
        if (adopted > 0) changed(ctx)
    }

    // The voices on the phone changed: read them again, and put them in the
    // language list (EngineFinder.inAppVoicesChanged).
    private fun changed(ctx: Context) {
        installedFlow.value = readInstalled(ctx)
        EngineFinder.inAppVoicesChanged(ctx)
    }
}
