// tools/verify/hebrewlatin: A LATIN WORD INSIDE A HEBREW UTTERANCE IS NOT SILENT (2026-12-27).
//
//   Driver.kt <nakdimon.onnx> <voice.onnx> <voice.onnx.json> <texts.tsv> <latin.tsv> <out.tsv>
//
// THE APP'S OWN FILES, COMPILED UNMODIFIED: HebrewFrontend (the four-argument sentences and the runs it
// cuts), HebrewRules, HebrewNumbers, HebrewLatin. Two streams per case, on the real Nakdimon model and the
// real voice config:
//
//   old   HebrewFrontend.sentences(text, session, env)        -- what the tree did before today: the Hebrew
//                                                                 words, and a Latin word dropped in silence
//   new   HebrewFrontend.sentences(text, session, env) { ... } -- the same, with every Latin run handed to
//                                                                 eSpeak, whose recorded phonemes go back in
//
// and then each stream is SYNTHESISED with the real voice model through ONNX Runtime (noise 0, so both runs
// are deterministic and comparable), which is the only way to answer the question that matters: is there
// sound where the Latin word is. The last column is the measurement that answers it -- the RMS of the sound
// that exists in the new stream after the point where the old stream ended. If the Latin word is dropped,
// that region is empty; if it is spoken, it carries the word.
//
// WHAT THIS DOES NOT PROVE: the app's own call into eSpeak (PiperEngine.espeakRun) is Android and cannot be
// compiled here, so the phonemes it would receive are the recorded ones in latin.tsv. That the app's eSpeak
// call matches Piper's for the voices it serves is tools/verify/piper's first section.
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.sachinbaria.easyvoice.HebrewFrontend
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import org.json.JSONArray
import org.json.JSONObject

// A WORD IS A WHITESPACE-SEPARATED TOKEN, TRIMMED OF PUNCTUATION AT BOTH ENDS (2026-12-27), and it is the same
// rule record.py writes the table with. A Latin-alphabet regex splits Devanagari at every vowel sign (a combining
// mark is not \w), so "नमस्ते" would be looked up as two words that are not words. A COMBINING MARK IS PART OF ITS
// WORD and is not trimmed, or the word loses its final vowel.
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

fun main(args: Array<String>) {
    val nakdimon = File(args[0])
    val model = File(args[1])
    val configPath = File(args[2])
    val texts = File(args[3]).readLines(Charsets.UTF_8).filter { it.isNotBlank() && !it.startsWith("name\t") }
    val latinPath = File(args[4])
    val out = File(args[5])

    val latin = HashMap<String, List<String>>()
    for (line in latinPath.readLines(Charsets.UTF_8)) {
        if (line.startsWith("#") || line.isBlank()) continue
        val tab = line.indexOf('\t')
        if (tab < 0) continue
        val array = JSONArray(line.substring(tab + 1))
        latin[line.substring(0, tab)] = List(array.length()) { array.getString(it) }
    }

    val env = OrtEnvironment.getEnvironment()
    val options = OrtSession.SessionOptions()
    val nakdimonSession = env.createSession(nakdimon.absolutePath, options)
    val voice = env.createSession(model.absolutePath, options)
    val config = JSONObject(configPath.readText())
    val idMap = config.getJSONObject("phoneme_id_map")
    val known = HashSet<String>()
    val keys = idMap.keys()
    while (keys.hasNext()) known.add(keys.next())

    // Piper's phonemes_to_ids, which is the app's ids(): BOS, a pad, then each phoneme and a pad, then EOS.
    fun ids(phonemes: List<String>): LongArray {
        val out = ArrayList<Long>(phonemes.size * 2 + 4)
        fun put(symbol: String) { idMap.optJSONArray(symbol)?.let { for (i in 0 until it.length()) out.add(it.getLong(i)) } }
        put("^"); put("_")
        for (p in phonemes) { put(p); put("_") }
        put("$")
        return out.toLongArray()
    }

    // One stream's sound: the model at noise 0 AND duration noise 0, so two runs of the same phonemes are the
    // same bytes. noise_w is not optional here: with noise_scale 0 the durations are still drawn with it, and the
    // first version of this harness compared two runs of one stream and found them 256 samples apart.
    fun synth(phonemes: List<String>): FloatArray {
        if (phonemes.isEmpty()) return FloatArray(0)
        val idArray = ids(phonemes)
        OnnxTensor.createTensor(env, LongBuffer.wrap(idArray), longArrayOf(1, idArray.size.toLong())).use { input ->
            OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(idArray.size.toLong())), longArrayOf(1)).use { lengths ->
                OnnxTensor.createTensor(env, FloatBuffer.wrap(floatArrayOf(0f, 1f, 0f)), longArrayOf(3)).use { scales ->
                    voice.run(mapOf("input" to input, "input_lengths" to lengths, "scales" to scales)).use { result ->
                        val tensor = result[0] as OnnxTensor
                        val buffer = tensor.floatBuffer
                        val floats = FloatArray(buffer.remaining())
                        buffer.get(floats)
                        return floats
                    }
                }
            }
        }
    }

    fun rms(floats: FloatArray, from: Int = 0): Double {
        if (floats.size <= from) return 0.0
        var sum = 0.0
        for (i in from until floats.size) sum += floats[i].toDouble() * floats[i]
        return Math.sqrt(sum / (floats.size - from))
    }

    fun peak(floats: FloatArray): Double {
        var p = 0.0
        for (x in floats) { val a = Math.abs(x.toDouble()); if (a > p) p = a }
        return p
    }

    out.bufferedWriter().use { w ->
        w.write("name\tstream\tphonemes\tunknown\tids\tsamples\trms\tpeak\tbaseSamples\ttailSamples\ttailRms\n")
        for (line in texts) {
            val parts = line.split('\t')
            if (parts.size < 3) continue
            val name = parts[0]
            val text = parts[2]
            // The Latin side of the harness: every word of the run looked up in the recording, joined by the
            // space phoneme, which is what eSpeak's own output carries between words.
            val provider: (String) -> List<String> = { run ->
                val out2 = ArrayList<String>()
                // EV_NEG=drop IS THE FAULT THIS HARNESS MUST CATCH (2026-12-27): the same run with the Latin side
                // answered by nothing, which is exactly what the tree did before today. The comparison below must
                // then fail, naming the case.
                if (System.getenv("EV_NEG") == "drop") {
                    out2
                } else {
                    for (word in words(run)) {
                        val phonemes = latin[word] ?: continue
                        if (out2.isNotEmpty()) out2.add(" ")
                        out2.addAll(phonemes)
                    }
                    out2
                }
            }
            val streams = listOf(
                "old" to HebrewFrontend.sentences(text, nakdimonSession, env),
                "new" to HebrewFrontend.sentences(text, nakdimonSession, env, provider),
            )
            // WHERE THE LATIN SOUND BEGINS: the app's own runs() cut the Hebrew side out, that side alone is
            // synthesised, and its length is the point in the new stream after which only Latin can be heard. This
            // is why the measurement does not lean on the old stream's length: a digit inside a Latin run leaves the
            // Hebrew side (HebrewNumbers no longer spells it), so the two streams are not one plus a tail.
            val hebrewOnly = HebrewFrontend.runs(text).filter { it.hebrew }.joinToString("") { it.text }
            val base = synth(HebrewFrontend.sentences(hebrewOnly, nakdimonSession, env).flatten())
            val sounds = HashMap<String, FloatArray>()
            val lines = ArrayList<String>()
            for ((which, sentences) in streams) {
                val phonemes = sentences.flatten()
                val unknown = phonemes.count { it !in known }
                val sound = synth(phonemes)
                sounds[which] = sound
                lines.add(name + "\t" + which + "\t" + phonemes.size + "\t" + unknown + "\t" +
                    ids(phonemes).size + "\t" + sound.size + "\t" + String.format("%.6f", rms(sound)) + "\t" +
                    String.format("%.4f", peak(sound)))
            }
            // THE MEASUREMENT THAT ANSWERS THE QUESTION: the sound the new stream has after the Hebrew side ends.
            // Written on the new row, because it is a property of the pair.
            val before = sounds["old"] ?: FloatArray(0)
            val after = sounds["new"] ?: FloatArray(0)
            val tailFrom = base.size
            val tailSamples = if (after.size > tailFrom) after.size - tailFrom else 0
            val tail = if (tailSamples > 0) rms(after, tailFrom) else 0.0
            w.write(lines[0] + "\t" + before.size + "\t0\t0\n")
            w.write(lines[1] + "\t" + base.size + "\t" + tailSamples + "\t" + String.format("%.6f", tail) + "\n")
            println(name + ": old " + before.size + " samples, hebrew side " + base.size + ", new " + after.size +
                ", after the Hebrew " + tailSamples + " samples at rms " + String.format("%.6f", tail))
        }
    }
    nakdimonSession.close()
    voice.close()
    println("hebrewlatin: " + texts.size + " cases, " + latin.size + " recorded words, " + known.size + " symbols in the id map")
}
