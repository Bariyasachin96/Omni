// tools/verify/scriptroute: A LATIN RUN INSIDE A SCRIPT THE VOICE CANNOT SAY IS SPOKEN (2026-12-28).
//
//   Driver.kt <zh.onnx> <zh.onnx.json> <en.onnx> <en.onnx.json> <zh_phrases.tsv.gz> <cases.tsv> <ipa.tsv> <out.tsv>
//
// THE APP'S OWN FILES, COMPILED UNMODIFIED: ScriptRoute (the route), Spans (the script walk it uses) and Pinyin (the
// Chinese frontend that drops the word). Three streams per case, on the real voice models through ONNX Runtime at
// noise 0:
//
//   old    Pinyin.tokens(text)                       -- what the tree did before today: the Chinese voice reads the
//                                                       whole text, counts the Latin letters, says nothing for them
//   base   Pinyin.tokens(without)                    -- the same text with the Latin word removed: the sound the
//                                                       old stream must be, sample for sample, if the word is absent
//   new    ScriptRoute.route(...) then each piece    -- the Chinese pieces by the Chinese voice, the routed Latin
//                                                       piece by the ENGLISH voice with eSpeak's own phonemes
//
// and the last columns are the measurement that answers the question: how many samples of sound the routed piece
// carries and its RMS. A word that is dropped has no samples; a word that is spoken has at least 50 ms above the
// floor compare.py sets.
//
// WHAT THIS DOES NOT PROVE: the service's own call into this route is Android and cannot be compiled here, so the
// capability answers the driver gives ScriptRoute are the two the app would give (a pinyin voice drops Latin, an
// eSpeak voice does not), read from the two voices' real configs. That the app's call site passes the enabled
// languages is not measured here; it is ScriptRoute and Spans that are.
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.sachinbaria.easyvoice.Pinyin
import com.sachinbaria.easyvoice.ScriptRoute
import java.io.File
import java.io.FileInputStream
import java.nio.FloatBuffer
import java.nio.LongBuffer
import org.json.JSONArray
import org.json.JSONObject

// A WORD IS A WHITESPACE-SEPARATED TOKEN, TRIMMED OF PUNCTUATION AT BOTH ENDS -- the same rule record.py writes
// ipa.tsv with. A combining mark is part of its word and is not trimmed.
private fun isWordChar(ch: Char): Boolean {
    if (Character.isLetterOrDigit(ch)) return true
    return when (Character.getType(ch).toByte()) {
        Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK -> true
        else -> false
    }
}

private fun words(run: String): List<String> {
    val out = ArrayList<String>()
    for (raw in run.split(' ', '\t', '\n', '\r', '\u00A0')) {
        var token = raw
        while (token.isNotEmpty() && !isWordChar(token[0])) token = token.substring(1)
        while (token.isNotEmpty() && !isWordChar(token[token.length - 1])) token = token.substring(0, token.length - 1)
        if (token.isNotEmpty()) out.add(token)
    }
    return out
}

private class Voice(modelPath: String, configPath: String, env: OrtEnvironment) {
    val config = JSONObject(File(configPath).readText())
    val phonemeType: String = if (!config.has("phoneme_type") || config.isNull("phoneme_type")) "espeak"
        else config.optString("phoneme_type", "espeak")
    val sampleRate: Int = config.getJSONObject("audio").getInt("sample_rate")
    val idMap = config.getJSONObject("phoneme_id_map")
    val session = env.createSession(File(modelPath).absolutePath, OrtSession.SessionOptions())

    fun known(symbol: String): Boolean = idMap.has(symbol)

    // Piper's phonemes_to_ids, which is the app's ids(): BOS, a pad, then each phoneme and a pad (a pinyin voice pads
    // after a group end only), then EOS. An unknown symbol is skipped in silence, which is why the harness counts them.
    fun ids(phonemes: List<String>): LongArray {
        val out = ArrayList<Long>(phonemes.size * 2 + 4)
        fun put(symbol: String) { idMap.optJSONArray(symbol)?.let { for (i in 0 until it.length()) out.add(it.getLong(i)) } }
        put("^"); put("_")
        for (phoneme in phonemes) {
            if (!known(phoneme)) continue
            put(phoneme)
            if (phonemeType != "pinyin" || (phoneme.length == 1 && phoneme[0] in Pinyin.GROUP_END)) put("_")
        }
        put("$")
        return out.toLongArray()
    }

    fun synth(phonemes: List<String>, env: OrtEnvironment): FloatArray {
        if (phonemes.isEmpty()) return FloatArray(0)
        val idArray = ids(phonemes)
        OnnxTensor.createTensor(env, LongBuffer.wrap(idArray), longArrayOf(1, idArray.size.toLong())).use { input ->
            OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(idArray.size.toLong())), longArrayOf(1)).use { lengths ->
                OnnxTensor.createTensor(env, FloatBuffer.wrap(floatArrayOf(0f, 1f, 0f)), longArrayOf(3)).use { scales ->
                    session.run(mapOf("input" to input, "input_lengths" to lengths, "scales" to scales)).use { result ->
                        val buffer = (result[0] as OnnxTensor).floatBuffer
                        val floats = FloatArray(buffer.remaining())
                        buffer.get(floats)
                        return floats
                    }
                }
            }
        }
    }
}

private fun rms(floats: FloatArray): Double {
    if (floats.isEmpty()) return 0.0
    var sum = 0.0
    for (x in floats) sum += x.toDouble() * x
    return Math.sqrt(sum / floats.size)
}

// A hash of the sound itself, so "the same audio" is an equality and not a resemblance: FNV-1a over the samples'
// exact bits. Two runs of the same ids at noise 0 are the same bytes; the hebrewlatin harness found that the hard
// way (a run compared with itself came out 256 samples apart until noise_w was pinned to 0 as well).
private fun hash(floats: FloatArray): String {
    var h = -0x340d631b7bdddcdbL
    for (x in floats) {
        var bits = java.lang.Float.floatToIntBits(x).toLong()
        for (i in 0 until 4) { h = h xor (bits and 0xFF); h *= 0x100000001b3L; bits = bits ushr 8 }
    }
    return java.lang.Long.toHexString(h)
}

fun main(args: Array<String>) {
    val zh = Voice(args[0], args[1], OrtEnvironment.getEnvironment())
    val env = OrtEnvironment.getEnvironment()
    val en = Voice(args[2], args[3], env)
    val phrases = Pinyin.Phrases.load(FileInputStream(args[4]))
    val cases = File(args[5]).readLines(Charsets.UTF_8).filter { it.isNotBlank() && !it.startsWith("name\t") }
    val ipa = HashMap<String, List<String>>()
    for (line in File(args[6]).readLines(Charsets.UTF_8)) {
        if (line.startsWith("#") || line.isBlank()) continue
        val tab = line.indexOf('\t')
        if (tab < 0) continue
        val array = JSONArray(line.substring(tab + 1))
        ipa[line.substring(0, tab)] = List(array.length()) { array.getString(it) }
    }

    // THE CAPABILITY ANSWERS THE APP WOULD GIVE, from the voices' own configs: ScriptRoute's table, not a copy of it.
    val typeOf = mapOf("zho" to zh.phonemeType, "eng" to en.phonemeType)
    val canSay: (String, Int) -> Boolean = { lang, script ->
        val type = typeOf[lang] ?: "espeak"
        !ScriptRoute.dropsScript(type, script)
    }

    fun speakZh(text: String): List<String> = Pinyin.tokens(text, phrases)
    fun speakEn(run: String): List<String> {
        val out = ArrayList<String>()
        for (word in words(run)) {
            val phonemes = ipa[word] ?: continue
            if (out.isNotEmpty()) out.add(" ")
            out.addAll(phonemes)
        }
        return out
    }

    File(args[7]).bufferedWriter().use { w ->
        w.write("name\tstream\tphonemes\tunknown\tids\tsamples\trms\thash\tpieces\troute\tlatinSamples\tlatinRms\tzhPhonemes\n")
        for (line in cases) {
            val parts = line.split('\t')
            if (parts.size < 5) continue
            val name = parts[0]
            val text = parts[2]
            val without = parts[3]
            val candidates = parts[4].split(',').map { it.trim() }.filter { it.isNotEmpty() }

            val oldTokens = speakZh(text)
            val baseTokens = speakZh(without)
            val oldSound = zh.synth(oldTokens, env)
            val baseSound = zh.synth(baseTokens, env)

            val pieces = ScriptRoute.route(text, "zho", candidates, canSay)
            val newPhonemes = ArrayList<String>()
            val newSound = ArrayList<Float>()
            var latinSamples = 0
            var latinRms = 0.0
            var zhPhonemes = 0
            // SYMBOLS THE VOICE THAT SPOKE THEM DOES NOT HAVE. ids() skips an unknown symbol in silence, so a phoneme
            // outside its own voice's map is a word with a hole in it -- which is what the mergeipa control must show.
            var unknownZh = 0
            var unknownEn = 0
            val routes = ArrayList<String>()
            // EV_NEG IS THE FAULT THIS HARNESS MUST CATCH, one stream at a time: drop is the routed run answered by
            // nothing (the tree before today), mergeipa is the routed run answered in eSpeak's IPA and synthesised
            // with the CHINESE voice -- the fix the Hebrew voice could take and this one cannot, because the pinyin
            // id map has no English IPA mark.
            val negative = System.getenv("EV_NEG") ?: ""
            for (piece in pieces) {
                if (piece.lang == "zho") {
                    val tokens = speakZh(piece.text)
                    zhPhonemes += tokens.size
                    unknownZh += tokens.count { !zh.known(it) }
                    newPhonemes.addAll(tokens)
                    for (x in zh.synth(tokens, env)) newSound.add(x)
                } else {
                    routes.add(piece.lang)
                    val tokens = speakEn(piece.text)
                    if (negative == "drop") continue
                    newPhonemes.addAll(tokens)
                    val intoZh = negative == "mergeipa"
                    if (intoZh) unknownZh += tokens.count { !zh.known(it) } else unknownEn += tokens.count { !en.known(it) }
                    val sound = if (intoZh) zh.synth(tokens, env) else en.synth(tokens, env)
                    latinSamples += sound.size
                    latinRms = Math.max(latinRms, rms(sound))
                    for (x in sound) newSound.add(x)
                }
            }
            val newFloats = FloatArray(newSound.size) { newSound[it] }

            fun row(stream: String, phonemes: List<String>, sound: FloatArray, unknown: Int): String {
                return name + "\t" + stream + "\t" + phonemes.size + "\t" + unknown + "\t" +
                    zh.ids(phonemes).size + "\t" + sound.size + "\t" + String.format("%.6f", rms(sound)) + "\t" +
                    hash(sound) + "\t" + pieces.size + "\t" + routes.joinToString(",") + "\t" + latinSamples +
                    "\t" + String.format("%.6f", latinRms) + "\t" + zhPhonemes + "\n"
            }
            w.write(row("old", oldTokens, oldSound, oldTokens.count { !zh.known(it) }))
            w.write(row("base", baseTokens, baseSound, baseTokens.count { !zh.known(it) }))
            w.write(row("new", newPhonemes, newFloats, unknownZh + unknownEn))
            println(name + ": old " + oldSound.size + " samples, base " + baseSound.size + ", new " + newFloats.size +
                ", routed " + latinSamples + " samples at rms " + String.format("%.6f", latinRms) +
                " in " + pieces.size + " piece(s) " + routes.joinToString(","))
        }
    }
    zh.session.close()
    en.session.close()
    println("scriptroute: " + cases.size + " cases, zh " + zh.phonemeType + " (" + zh.idMap.length() + " symbols), en " +
        en.phonemeType + " (" + en.idMap.length() + " symbols)")
}
