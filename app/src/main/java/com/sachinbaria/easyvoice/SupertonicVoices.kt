package com.sachinbaria.easyvoice

import android.content.Context
import android.os.StatFs
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

// ==========================================================================
//  THE INBUILT SUPERTONIC VOICES: THE MODEL, AND WHETHER IT IS ON THE PHONE
//  (owner, 2026-11-25: "bye per voice ka section alag aur yah Jo super tonic Hai
//  Uska section alag ... super tonic ka full version chahiye bilkul theek hai
//  jismein Sare bhashaon ke sare voices aur sab Kuchh").
//
//  Supertone's Supertonic 3 (huggingface.co/Supertone/supertonic-3, OpenRAIL-M)
//  is ONE model for 31 languages and 10 preset voices, so it is ONE download --
//  the whole of it, every language and every voice -- pinned to the revision
//  Supertone's own SDK pins (supertonic 1.3.1 config.py, MODEL_CONFIGS
//  "supertonic-3"), each file checked by its size and its SHA-256 (the models)
//  or git blob hash (the small files), as the repository lists them.
//
//  ON THE PHONE it is files/supertonic/3/ with the repository's own layout
//  (onnx/, voice_styles/) and model.json, written LAST: a folder without it is
//  a download that did not finish and is never used. A download that failed on
//  the way keeps what it has and goes on from there next time (HTTP Range);
//  Cancel deletes it.
//
//  IN THE LANGUAGE LIST the model is 31 voice rows of the engine ENGINE, one per
//  language, its 10 voices the row's variants -- as Piper's voices are, and for
//  the same reason ENGINE is no package (PiperVoices.kt): no TextToSpeech client
//  is ever built for it; the service speaks it itself (SupertonicEngine).
// ==========================================================================
object SupertonicVoices {
    const val ENGINE = "com.sachinbaria.easyvoice.supertonic"
    const val ENGINE_NAME = "Supertonic"

    private const val REVISION = "724fb5abbf5502583fb520898d45929e62f02c0b"
    private const val BASE = "https://huggingface.co/Supertone/supertonic-3/resolve/$REVISION/"

    // The 31 languages, in the SDK's own order (config.py SUPPORTED_LANGUAGES).
    val LANGUAGES = listOf("en", "ko", "ja", "ar", "bg", "cs", "da", "de", "el", "es", "et", "fi", "fr", "hi", "hr", "hu",
        "id", "it", "lt", "lv", "nl", "pl", "pt", "ro", "ru", "sk", "sl", "sv", "tr", "uk", "vi")
    // The 10 preset voices ("M1-M5, F1-F5"); M1 is the SDK's default voice.
    val STYLES = listOf("M1", "M2", "M3", "M4", "M5", "F1", "F2", "F3", "F4", "F5")
    const val DEFAULT_STYLE = "M1"

    // A file of the model: its path in the repository, its size and its hash.
    class FileInfo(val path: String, val size: Long, val sha256: String = "", val gitSha1: String = "")
    // The small files first: a download that cannot work fails before 400 MB.
    private val FILES = listOf(
        FileInfo("onnx/tts.json", 8253L, gitSha1 = "28575b0793c92607a0f0a292550df9bd17709a79"),
        FileInfo("onnx/unicode_indexer.json", 277676L, gitSha1 = "3aaf4d33024aff0be455633c24b3636b3a810150"),
        FileInfo("voice_styles/M1.json", 291748L, gitSha1 = "bddfff85a7c4c140c11620bd7005d86681dccdac"),
        FileInfo("voice_styles/M2.json", 292055L, gitSha1 = "602ff6c4d6d48cdb71c37461f7c175d71fe8b34b"),
        FileInfo("voice_styles/M3.json", 290198L, gitSha1 = "000b60436b77619b933fdc33628ad737595e6794"),
        FileInfo("voice_styles/M4.json", 291522L, gitSha1 = "aae253ae81185fa06a6469c3f1cdff04ed121ddf"),
        FileInfo("voice_styles/M5.json", 291469L, gitSha1 = "0536b252698830f8536c077edcb94e1ce4768ab6"),
        FileInfo("voice_styles/F1.json", 292046L, gitSha1 = "421365f307ed1535d8da16845031d0e9fa3e60c5"),
        FileInfo("voice_styles/F2.json", 292423L, gitSha1 = "b09a3a433df8a4856d1d7d64736a56ddf37a4ea3"),
        FileInfo("voice_styles/F3.json", 290794L, gitSha1 = "a366f94c77c4b440404071f1a52bed3ccf83a5ff"),
        FileInfo("voice_styles/F4.json", 291808L, gitSha1 = "39c78a52795320c6101b7eaf984c0e2352fbdc18"),
        FileInfo("voice_styles/F5.json", 291479L, gitSha1 = "06983f8816ad00a8eeb7efd37a33d457587e16f8"),
        FileInfo("onnx/duration_predictor.onnx", 3700147L, sha256 = "c3eb91414d5ff8a7a239b7fe9e34e7e2bf8a8140d8375ffb14718b1c639325db"),
        FileInfo("onnx/text_encoder.onnx", 36416150L, sha256 = "c7befd5ea8c3119769e8a6c1486c4edc6a3bc8365c67621c881bbb774b9902ff"),
        FileInfo("onnx/vocoder.onnx", 101424195L, sha256 = "085de76dd8e8d5836d6ca66826601f615939218f90e519f70ee8a36ed2a4c4ba"),
        FileInfo("onnx/vector_estimator.onnx", 256534781L, sha256 = "883ac868ea0275ef0e991524dc64f16b3c0376efd7c320af6b53f5b780d7c61c"),
    )
    @JvmStatic val downloadSize: Long = FILES.sumOf { it.size }

    // ----- the files on the phone ---------------------------------------------

    @JvmStatic fun dir(ctx: Context): File = File(ctx.filesDir, "supertonic/3")
    @JvmStatic fun file(ctx: Context, path: String): File = File(dir(ctx), path)
    @JvmStatic fun styleFile(ctx: Context, name: String): File = file(ctx, "voice_styles/$name.json")
    private fun marker(ctx: Context): File = file(ctx, "model.json")

    private val installedFlow = MutableStateFlow<Boolean?>(null)
    // Whether the model is on the phone, for the screen (null until first read).
    val installedState: StateFlow<Boolean?> = installedFlow.asStateFlow()

    @JvmStatic fun isInstalled(ctx: Context): Boolean {
        installedFlow.value?.let { return it }
        return readInstalled(ctx).also { installedFlow.value = it }
    }
    // A file is kept under its own name only after its size and hash were
    // checked, so a complete set of the right sizes is the model.
    private fun readInstalled(ctx: Context): Boolean =
        marker(ctx).isFile && FILES.all { file(ctx, it.path).let { f -> f.isFile && f.length() == it.size } }

    // ----- the languages and voices -------------------------------------------

    // A language's code as a Locale ("id" is Indonesian whatever the platform
    // calls it: EngineFinder.iso3Of reads it as "ind").
    @JvmStatic fun localeFor(code: String): Locale = localeOf(code)

    // Supertonic's code for a language, or null when it does not speak it.
    @JvmStatic fun codeFor(locale: Locale): String? {
        val iso3 = EngineFinder.iso3Of(locale)
        if (iso3.isEmpty()) return null
        return LANGUAGES.firstOrNull { EngineFinder.iso3Of(localeFor(it)) == iso3 }
    }

    // What a language set up on Supertonic speaks with: its code and the voice
    // its variant names (the default voice for "*Default" or a name it does not
    // know). Null when the model is not on the phone or the language is not one
    // of its 31.
    class Choice(val lang: String, val style: String)
    @JvmStatic fun resolve(ctx: Context, locale: Locale, variant: String): Choice? {
        if (!isInstalled(ctx)) return null
        val code = codeFor(locale) ?: return null
        return Choice(code, if (variant in STYLES) variant else DEFAULT_STYLE)
    }

    // The model as the scan's voice rows: one row per language, "*Default" first
    // and then the ten voices, as an engine's are.
    @JvmStatic fun rows(ctx: Context): List<EngineFinder.ScanVoice> {
        if (!isInstalled(ctx)) return emptyList()
        return LANGUAGES.map { code -> EngineFinder.ScanVoice(ENGINE, ENGINE_NAME, localeFor(code), ArrayList(listOf("*Default") + STYLES)) }
    }

    // A voice's name as the screens show it: "Male 1" for M1, "Female 3" for F3.
    @JvmStatic fun styleLabel(ctx: Context, style: String): String = when {
        style !in STYLES -> style
        style.startsWith("F") -> ctx.getString(R.string.supertonic_voice_female, style.substring(1))
        else -> ctx.getString(R.string.supertonic_voice_male, style.substring(1))
    }

    // THE TEST BUTTON'S SENTENCE: Supertone's own -- the first sentence of their
    // demo's paragraph in each language (huggingface.co/spaces/Supertone/
    // supertonic-3, preset-texts.js, revision 4402acca), shipped as the asset
    // supertonic/sample_sentences.tsv, as Piper's test sentences are.
    @Volatile private var samples: Map<String, String>? = null
    @JvmStatic fun sample(ctx: Context, locale: Locale): String {
        val table = samples ?: try {
            ctx.assets.open("supertonic/sample_sentences.tsv").bufferedReader().useLines { lines ->
                lines.mapNotNull { line -> line.split('\t', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
            }
        } catch (_: Exception) { emptyMap() }
        samples = table
        return codeFor(locale)?.let { table[it] } ?: ""
    }

    // ----- downloading and deleting -------------------------------------------

    // A download in progress: bytes on the phone of the total.
    class Progress(val done: Long, val total: Long)
    private val progressFlow = MutableStateFlow<Progress?>(null)
    val progress: StateFlow<Progress?> = progressFlow.asStateFlow()
    // Why the last download failed (a string resource), until it is tried again.
    private val failureFlow = MutableStateFlow<Int?>(null)
    val failure: StateFlow<Int?> = failureFlow.asStateFlow()
    @Volatile private var job: Job? = null
    @Volatile private var cancelled = false

    // Downloads run here, not in a screen's scope: the model keeps downloading
    // when the screen is turned or left.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private class BadFileException(message: String) : IOException(message)
    private class NoSpaceException : IOException("not enough free space")

    @JvmStatic fun download(context: Context) {
        val ctx = context.applicationContext
        if (job?.isActive == true) return
        cancelled = false
        failureFlow.value = null
        progressFlow.value = Progress(0, downloadSize)
        job = scope.launch {
            val dir = dir(ctx)
            try {
                dir.mkdirs()
                marker(ctx).delete()
                // What is still to come must fit, with room to spare.
                var have = 0L
                for (info in FILES) {
                    val done = file(ctx, info.path)
                    val part = File(done.parentFile, done.name + ".part")
                    have += if (done.isFile && done.length() == info.size) info.size else if (part.isFile) minOf(part.length(), info.size) else 0L
                }
                if (StatFs(ctx.filesDir.absolutePath).availableBytes < downloadSize - have + 32L * 1024 * 1024) throw NoSpaceException()
                var before = 0L
                for (info in FILES) {
                    val dest = file(ctx, info.path)
                    dest.parentFile?.mkdirs()
                    if (!(dest.isFile && dest.length() == info.size)) fetch(info, dest, before)
                    before += info.size
                    progressFlow.value = Progress(before, downloadSize)
                }
                val tmp = File(dir, "model.json.part")
                tmp.writeText("{\"model\":\"Supertone/supertonic-3\",\"revision\":\"$REVISION\"}")
                if (!tmp.renameTo(marker(ctx))) throw IOException("could not finish the download")
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Supertonic downloaded" }
                installedFlow.value = true
                EngineFinder.inAppVoicesChanged(ctx)
            } catch (ex: CancellationException) {
                if (cancelled) dir.deleteRecursively()
                throw ex
            } catch (ex: Exception) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Supertonic download failed: " + ex.toString())
                failureFlow.value = when (ex) {
                    is NoSpaceException -> R.string.supertonic_failed_space
                    is BadFileException -> R.string.piper_failed_damaged
                    else -> R.string.piper_failed_network
                }
            } finally {
                progressFlow.value = null
                job = null
            }
        }
    }

    // Cancel: the download stops and what it had is deleted.
    @JvmStatic fun cancel() {
        cancelled = true
        job?.cancel()
    }

    @JvmStatic fun delete(context: Context) {
        val ctx = context.applicationContext
        val running = job
        cancelled = true
        running?.cancel()
        scope.launch {
            running?.join()
            SupertonicEngine.trim()
            dir(ctx).deleteRecursively()
            installedFlow.value = false
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Supertonic deleted" }
            EngineFinder.inAppVoicesChanged(ctx)
        }
    }

    private fun connect(url: String, from: Long): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 20_000
        conn.readTimeout = 30_000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("Accept-Encoding", "identity")
        if (from > 0) conn.setRequestProperty("Range", "bytes=$from-")
        val code = conn.responseCode
        if (code !in 200..299) { conn.disconnect(); throw IOException("HTTP $code for $url") }
        return conn
    }

    private fun digestFor(info: FileInfo): MessageDigest {
        val digest = MessageDigest.getInstance(if (info.sha256.isNotEmpty()) "SHA-256" else "SHA-1")
        // git's blob hash covers a header and then the content.
        if (info.sha256.isEmpty()) digest.update(("blob " + info.size + "\u0000").toByteArray(Charsets.US_ASCII))
        return digest
    }

    // One file: fetched into "<name>.part" -- from where an earlier try stopped,
    // when the server answers the range -- its size and hash checked, then
    // renamed into place.
    private suspend fun fetch(info: FileInfo, dest: File, before: Long) {
        val part = File(dest.parentFile, dest.name + ".part")
        var have = if (part.isFile) part.length() else 0L
        if (have > info.size) { part.delete(); have = 0L }
        var digest = digestFor(info)
        if (have > 0) part.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
        }
        var received = have
        if (have < info.size) {
            val conn = connect(BASE + info.path, have)
            try {
                val append = have > 0 && conn.responseCode == HttpURLConnection.HTTP_PARTIAL
                if (!append) { digest = digestFor(info); received = 0L }
                conn.inputStream.use { input ->
                    FileOutputStream(part, append).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var lastShown = received
                        while (true) {
                            kotlin.coroutines.coroutineContext.ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            received += read
                            if (received - lastShown >= 256 * 1024) {
                                lastShown = received
                                progressFlow.value = Progress(before + received, downloadSize)
                            }
                        }
                    }
                }
            } finally { conn.disconnect() }
        }
        // Cut short (the connection ended early): kept, to go on from next time.
        if (received < info.size) throw IOException(info.path + ": " + received + " of " + info.size + " bytes")
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        val expected = info.sha256.ifEmpty { info.gitSha1 }
        if (received != info.size || !hash.equals(expected, ignoreCase = true)) {
            part.delete()
            throw BadFileException(info.path + ": " + received + " bytes, " + digest.algorithm + " " + hash)
        }
        if (!part.renameTo(dest)) { part.delete(); throw IOException("could not save " + dest.name) }
    }
}
