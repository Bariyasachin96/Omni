package com.sachinbaria.easyvoice

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.Normalizer
import java.util.zip.ZipInputStream
import org.json.JSONArray
import org.json.JSONObject

// eSpeak NG, which turns text into phonemes (app/src/main/cpp/piper_bridge.c), built
// at the commit the newest Piper -- OHF-Voice/piper1-gpl, piper-tts 1.8.0 -- builds it
// at. Loaded the first time a voice that reads phonemes speaks.
object PiperNative {
    init { System.loadLibrary("easyvoicepiper") }
    @JvmStatic external fun espeakInit(dir: ByteArray): Int
    @JvmStatic external fun espeakVoice(name: ByteArray): Int
    @JvmStatic external fun espeakPhonemes(text: ByteArray): ByteArray?
}

// ==========================================================================
//  TEXT TO PHONEMES, AS THE NEWEST PIPER DOES IT (owner, 2026-12-02: "Jo naya hai
//  Vaisa hi Rakho na purane Ki Tarah Kyon karna hai ... upgrade hona hai na").
//
//  sherpa-onnx 2.0 removed eSpeak NG from itself (its changelog, #4055): a model
//  that reads phonemes speaks only when the caller gives them
//  (GenerationConfig.phonemeCodepoints, one array of code points a sentence). Its
//  own TTS app gets them from the piper-phonemize library 1.6.1 -- an OLDER
//  eSpeak NG: measured against piper-tts 1.8.0 over Piper's test sentences in all
//  63 eSpeak voices its voices use, 1,503 of 4,599 differ ("ʲ" added, "o" -> "ɔ"
//  and more). So the phonemes come from Easy Voice's own build of piper1-gpl's
//  eSpeak NG, read exactly as piper1-gpl's phonemize_espeak.py reads them:
//   1. eSpeak NG gives the text's IPA clause by clause, each with its terminator
//      and whether it ends a sentence (piper_bridge.c);
//   2. every "(xx)" language-switch flag is removed, the terminator appended (and
//      a space after , : ;), and the string decomposed (NFD) into code points; a
//      sentence end closes a sentence;
//   3. a voice's vowel clusters ("aɪ" in the newest voices' configs) are joined
//      back into one token (Tokens.merge).
//  Proven: sherpa-onnx speaking hi_IN-rohan-medium with these code points equals
//  piper-tts 1.8.0 sample for sample (noise 0; tools/verify/sherpa).
//
//  A RAW PIPER VOICE SPEAKS IN SHERPA-ONNX after sherpa-onnx's own conversion
//  (its docs, tts/piper.html), done on the phone when the voice is downloaded:
//  tokens.txt from the config's phoneme_id_map, and the model's metadata
//  (model_type, comment "piper", language, voice, has_espeak, n_speakers,
//  sample_rate) appended to the .onnx file as ModelProto field 14 entries -- a
//  protobuf message takes its fields in any order. sherpa-onnx reads ONE code point
//  a token, and the newest voices' clusters are two ("aɪ"): each such token gets a
//  code point of Unicode's private use area instead, and the same code point is
//  what Tokens.merge puts in the phonemes. The model is given the same ids.
// ==========================================================================
object PiperText {
    // ----- eSpeak NG (the synthesis thread only) -------------------------

    @Volatile private var espeakReady = false
    private var voiceSet: String? = null

    // eSpeak NG's data comes with the app (assets/piper/espeak-ng-data.zip) and is
    // unpacked into files/sherpa/espeak once per version of it.
    @JvmStatic fun ensureEspeak(ctx: Context): Boolean {
        if (espeakReady) return true
        val dir = File(ctx.filesDir, "sherpa/espeak")
        val stamp = File(dir, "version")
        val wanted = ctx.assets.open("piper/espeak-ng-data.version").use { it.readBytes().decodeToString().trim() }
        if (!stamp.isFile || stamp.readText().trim() != wanted) {
            dir.deleteRecursively()
            dir.mkdirs()
            val base = dir.canonicalPath + File.separator
            ZipInputStream(ctx.assets.open("piper/espeak-ng-data.zip").buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val out = File(dir, entry.name)
                    if (!out.canonicalPath.startsWith(base)) continue
                    if (entry.isDirectory) { out.mkdirs(); continue }
                    out.parentFile?.mkdirs()
                    out.outputStream().use { zip.copyTo(it) }
                }
            }
            stamp.writeText(wanted)
        }
        val result = PiperNative.espeakInit(dir.absolutePath.toByteArray(Charsets.UTF_8))
        if (result != 0) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "eSpeak NG did not start: " + result)
            return false
        }
        espeakReady = true
        voiceSet = null
        return true
    }

    private val languageFlag = Regex("\\([^)]+\\)")

    // The text's sentences, each as its phonemes' code points (piper1-gpl's
    // phonemize). eSpeak NG must be ready (ensureEspeak).
    @JvmStatic fun phonemize(text: String, voice: String): List<IntArray> {
        if (voiceSet != voice) {
            val set = PiperNative.espeakVoice(voice.toByteArray(Charsets.UTF_8))
            if (set != 0) throw IllegalStateException("eSpeak NG has no voice " + voice + " (" + set + ")")
            voiceSet = voice
        }
        // A NUL would end the C string early.
        val bytes = PiperNative.espeakPhonemes(text.replace('\u0000', ' ').toByteArray(Charsets.UTF_8))
            ?: throw IllegalStateException("eSpeak NG gave no phonemes")
        return sentencesOf(bytes)
    }

    // piper_bridge.c's answer: per clause "phonemes 0x1F terminator 0x1F ends-a-sentence 0x1E".
    @JvmStatic fun sentencesOf(bytes: ByteArray): List<IntArray> {
        val all = ArrayList<IntArray>()
        val sentence = StringBuilder()
        var start = 0
        for (end in bytes.indices) {
            if (bytes[end] != 0x1E.toByte()) continue
            val fields = String(bytes, start, end - start, Charsets.UTF_8).split('\u001F')
            start = end + 1
            if (fields.size < 3) continue
            val terminator = fields[1]
            var phonemes = languageFlag.replace(fields[0], "") + terminator
            if (terminator == "," || terminator == ":" || terminator == ";") phonemes += " "
            sentence.append(Normalizer.normalize(phonemes, Normalizer.Form.NFD))
            if (fields[2] == "1") { all.add(sentence.codePoints().toArray()); sentence.setLength(0) }
        }
        if (sentence.isNotEmpty()) all.add(sentence.codePoints().toArray())
        if (all.isNotEmpty() && all.last().isEmpty()) all.removeAt(all.size - 1)
        return all
    }

    // ----- a raw Piper voice's tokens, as sherpa-onnx reads them --------------

    class Tokens(config: JSONObject) {
        // A token of more than one code point -> its private-use code point.
        val privateOf: Map<String, Int>
        // tokens.txt: "<symbol> <id>" a line, every symbol one code point.
        val text: String
        private val clusters: List<IntArray>
        private val privateOfCluster = HashMap<String, Int>()

        init {
            val map = config.getJSONObject("phoneme_id_map")
            val sb = StringBuilder()
            val priv = LinkedHashMap<String, Int>()
            var next = PRIVATE_FIRST
            val keys = map.keys()
            while (keys.hasNext()) {
                val symbol = keys.next()
                val ids = map.optJSONArray(symbol) ?: continue
                if (ids.length() == 0) continue
                val one = if (symbol.codePointCount(0, symbol.length) == 1) symbol
                    else { val p = next++; priv[symbol] = p; String(Character.toChars(p)) }
                sb.append(one).append(' ').append(ids.getInt(0)).append('\n')
            }
            privateOf = priv
            text = sb.toString()
            val arr: JSONArray? = config.optJSONArray("vowel_clusters")
            val list = ArrayList<IntArray>()
            if (arr != null) for (i in 0 until arr.length()) {
                val one = arr.optJSONArray(i) ?: continue
                val cps = IntArray(one.length()) { one.getString(it).codePointAt(0) }
                val key = cps.joinToString("") { String(Character.toChars(it)) }
                val p = priv[key] ?: continue
                privateOfCluster[key] = p
                list.add(cps)
            }
            // The longest first, as Piper's merge tries them.
            clusters = list.sortedByDescending { it.size }
        }

        // Piper's vowel clusters joined, each into its private code point.
        fun merge(cps: IntArray): IntArray {
            if (clusters.isEmpty()) return cps
            val out = ArrayList<Int>(cps.size)
            var i = 0
            while (i < cps.size) {
                var hit: IntArray? = null
                for (c in clusters) {
                    if (i + c.size > cps.size) continue
                    var same = true
                    for (k in c.indices) if (cps[i + k] != c[k]) { same = false; break }
                    if (same) { hit = c; break }
                }
                if (hit != null) {
                    out.add(privateOfCluster.getValue(hit.joinToString("") { String(Character.toChars(it)) }))
                    i += hit.size
                } else { out.add(cps[i]); i++ }
            }
            return out.toIntArray()
        }
    }
    private const val PRIVATE_FIRST = 0xE000

    // ----- a raw Piper voice's model, as sherpa-onnx reads it -----------------

    // sherpa-onnx refuses a model whose "language" is empty (offline-tts-vits-
    // model.cc reads it with SHERPA_ONNX_READ_META_DATA_STR), and the
    // IhorShevchuk collection's configs give only the language's code: its
    // English name, else its code.
    @JvmStatic fun metadataOf(config: JSONObject): List<Pair<String, String>> = listOf(
        "model_type" to "vits",
        "comment" to "piper",
        "language" to (config.optJSONObject("language")?.let { it.optString("name_english", "").ifEmpty { it.optString("code", "") } }
            ?: "").ifEmpty { "unknown" },
        "voice" to (config.optJSONObject("espeak")?.optString("voice", "") ?: ""),
        "has_espeak" to "1",
        "n_speakers" to config.optInt("num_speakers", 1).toString(),
        "sample_rate" to config.getJSONObject("audio").getInt("sample_rate").toString())

    private fun varint(out: ByteArrayOutputStream, value: Int) {
        var v = value
        while (v >= 0x80) { out.write((v and 0x7f) or 0x80); v = v ushr 7 }
        out.write(v)
    }
    private fun field(out: ByteArrayOutputStream, tag: Int, bytes: ByteArray) { out.write(tag); varint(out, bytes.size); out.write(bytes) }

    // ModelProto.metadata_props (field 14): StringStringEntryProto { key = 1; value = 2 }.
    @JvmStatic fun metadataBytes(meta: List<Pair<String, String>>): ByteArray {
        val all = ByteArrayOutputStream()
        for ((k, v) in meta) {
            val entry = ByteArrayOutputStream()
            field(entry, 0x0a, k.toByteArray(Charsets.UTF_8))
            field(entry, 0x12, v.toByteArray(Charsets.UTF_8))
            field(all, 0x72, entry.toByteArray())
        }
        return all.toByteArray()
    }

    @JvmStatic fun appendMetadata(model: File, meta: List<Pair<String, String>>) = model.appendBytes(metadataBytes(meta))
}
