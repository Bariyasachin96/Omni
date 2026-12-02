package com.sachinbaria.easyvoice

import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKittenModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsMatchaModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import java.io.File
import org.json.JSONObject

// ==========================================================================
//  HOW A DOWNLOADED VOICE IS GIVEN TO SHERPA-ONNX (owner, 2026-12-02: "Sherpa
//  library add karte hain ... isko hi integrate karo"). Pure: a voice's entry (its
//  voice.json) and folder in, sherpa-onnx's own OfflineTtsConfig out, and how its
//  text is fed. tools/verify/sherpa runs this very file on the desktop.
//
//  Two kinds of voice:
//   - a raw Piper voice (rhasspy's, IhorShevchuk's, a pinned single; no "sherpa"
//     object in its entry), converted when it was downloaded (PiperText): VITS,
//     its model and tokens.txt, its config's own noise and length, its phonemes
//     from PiperText with the voice's eSpeak voice and vowel clusters;
//   - a sherpa-onnx model (assets/sherpa/models.json, tools/sherpa/catalog.py),
//     its "sherpa" object saying the family (vits, matcha, kokoro, kitten), its
//     files, and how its text is read: "phonemize" (PiperText, with the model's
//     own eSpeak voice) or "text" (sherpa-onnx's own frontend: characters, a
//     lexicon, jieba, with its rule FSTs).
// ==========================================================================
object SherpaConfig {
    // What a voice needs to speak: sherpa-onnx's config, and its text step.
    class Plan(
        val config: OfflineTtsConfig,
        // The eSpeak voice its phonemes are made with; null: no eSpeak.
        val espeakVoice: String?,
        // A raw Piper voice whose phonemes are the text's own letters (its config's
        // phoneme_type "text": the text, decomposed, is its one sentence).
        val textCodepoints: Boolean,
        // A raw Piper voice's tokens (its vowel clusters joined); null otherwise.
        val tokens: PiperText.Tokens?,
        // The speaker a request without one is given.
        val defaultSpeaker: Int,
        // Text read by sherpa-onnx's own frontend: its silence scale.
        val silenceScale: Float,
    )

    // A raw Piper voice's files in its folder (named so on download).
    fun piperModel(dir: File, key: String) = File(dir, "$key.onnx")
    fun piperConfig(dir: File, key: String) = File(dir, "$key.onnx.json")
    fun piperTokens(dir: File) = File(dir, "tokens.txt")

    // Kokoro's lexicons by the speaker's language (its entry's "lexicon" map):
    // British speakers read with the British lexicon.
    fun lexiconVariant(entry: JSONObject, speaker: Int): String {
        val sherpa = entry.optJSONObject("sherpa") ?: return ""
        if (sherpa.opt("lexicon") !is JSONObject) return ""
        val names = entry.optJSONObject("speaker_id_map")
        val langs = entry.optJSONObject("speaker_language")
        if (names != null && langs != null) {
            val keys = names.keys()
            while (keys.hasNext()) {
                val name = keys.next()
                if (names.optInt(name, -1) == speaker) return langs.optString(name, "")
            }
        }
        return entry.optJSONObject("language")?.optString("code", "") ?: ""
    }

    fun plan(entry: JSONObject, dir: File, lexiconVariant: String, threads: Int): Plan {
        val sherpa = entry.optJSONObject("sherpa")
        if (sherpa == null) return piperPlan(entry, dir, threads)
        fun path(name: String) = if (name.isEmpty()) "" else File(dir, name).absolutePath
        fun paths(names: String) = names.split(',').filter { it.isNotBlank() }.joinToString(",") { path(it.trim()) }
        val phonemize = sherpa.optString("frontend") == "phonemize"
        val espeak = if (phonemize) sherpa.optString("espeak_voice", "").lowercase() else null
        // One lexicon list, or (Kokoro) one per speaker language.
        val lexiconByLanguage = sherpa.optJSONObject("lexicon")
        val lexicon = if (lexiconByLanguage != null) {
            val first = lexiconByLanguage.keys().next()
            paths(lexiconByLanguage.optString(lexiconVariant, "").ifEmpty { lexiconByLanguage.optString(first, "") })
        } else paths(sherpa.optString("lexicon", ""))
        val tokens = path("tokens.txt")
        val model = when (sherpa.optString("family")) {
            "vits" -> OfflineTtsModelConfig(vits = OfflineTtsVitsModelConfig(
                model = path(sherpa.getString("model")), lexicon = lexicon, tokens = tokens,
                noiseScale = sherpa.optDouble("noise_scale", 0.667).toFloat(),
                noiseScaleW = sherpa.optDouble("noise_scale_w", 0.8).toFloat(),
                lengthScale = sherpa.optDouble("length_scale", 1.0).toFloat()), numThreads = threads)
            "matcha" -> OfflineTtsModelConfig(matcha = OfflineTtsMatchaModelConfig(
                acousticModel = path(sherpa.getString("acoustic_model")), vocoder = path(sherpa.getString("vocoder")),
                lexicon = lexicon, tokens = tokens), numThreads = threads)
            "kokoro" -> OfflineTtsModelConfig(kokoro = OfflineTtsKokoroModelConfig(
                model = path(sherpa.getString("model")), voices = path(sherpa.getString("voices")),
                tokens = tokens, lexicon = lexicon), numThreads = threads)
            "kitten" -> OfflineTtsModelConfig(kitten = OfflineTtsKittenModelConfig(
                model = path(sherpa.getString("model")), voices = path(sherpa.getString("voices")), tokens = tokens), numThreads = threads)
            else -> throw IllegalArgumentException("unknown family " + sherpa.optString("family"))
        }
        val config = OfflineTtsConfig(model = model, ruleFsts = paths(sherpa.optString("rule_fsts", "")),
            ruleFars = paths(sherpa.optString("rule_fars", "")),
            // Phonemes: the pieces Easy Voice makes are read one run each (PIECES).
            // Text: sherpa-onnx's own sentences, each read and played as it is made.
            maxNumSentences = if (phonemize) MANY_SENTENCES else 1,
            silenceScale = if (phonemize) 1f else TEXT_SILENCE_SCALE)
        return Plan(config, espeak, false, null, 0, if (phonemize) 1f else TEXT_SILENCE_SCALE)
    }

    // A raw Piper voice: its config's own noise and length, as Piper reads it, and
    // its own default speaker.
    private fun piperPlan(entry: JSONObject, dir: File, threads: Int): Plan {
        val key = entry.getString("key")
        val json = JSONObject(piperConfig(dir, key).readText())
        val inference = json.optJSONObject("inference")
        val vits = OfflineTtsVitsModelConfig(
            model = piperModel(dir, key).absolutePath, tokens = piperTokens(dir).absolutePath,
            noiseScale = (inference?.optDouble("noise_scale", 0.667) ?: 0.667).toFloat(),
            noiseScaleW = (inference?.optDouble("noise_w", 0.8) ?: 0.8).toFloat(),
            lengthScale = (inference?.optDouble("length_scale", 1.0) ?: 1.0).toFloat())
        val config = OfflineTtsConfig(model = OfflineTtsModelConfig(vits = vits, numThreads = threads),
            maxNumSentences = MANY_SENTENCES, silenceScale = 1f)
        val text = json.optString("phoneme_type", "espeak") == "text"
        val espeak = if (text) null else json.optJSONObject("espeak")?.optString("voice", "") ?: ""
        return Plan(config, espeak, text, PiperText.Tokens(json), json.optInt("default_speaker_id", 0), 1f)
    }

    // ----- PIECES: one chunk, one piece (owner, 2026-11-25) ------------------
    //
    // A chunk's sentences are not read one by one: they are given to the model
    // together, in exactly the form Piper's training gives a text of several
    // sentences (each sentence its own ^ _ ... $, joined; sherpa-onnx's Process does
    // the same with one batch). Up to MAX_IDS ids a reading: a longer chunk is read
    // in pieces at its sentence ends, each made while the one before plays. A
    // sentence alone longer than MAX_SENTENCE_IDS is cut at its last , ; : or space.
    const val MAX_IDS = 300
    const val MAX_SENTENCE_IDS = 600
    const val MANY_SENTENCES = 100000
    // sherpa-onnx's own default (GenerationConfig): a pause of 0.2 s or more is
    // shortened to a fifth. Only text read by sherpa-onnx's frontend, a sentence a
    // run; a phoneme piece keeps the model's own pauses, as Piper makes them.
    const val TEXT_SILENCE_SCALE = 0.2f

    // A sentence's ids: ^ _ then two a known token (the token and _), then $.
    private fun cost(cp: Int, known: (Int) -> Boolean) = if (known(cp)) 2 else 0

    fun pieces(sentences: List<IntArray>, known: (Int) -> Boolean): List<Array<IntArray>> {
        val out = ArrayList<Array<IntArray>>()
        val piece = ArrayList<IntArray>()
        var ids = 0
        for (sentence in sentences) {
            if (sentence.isEmpty()) continue
            for (part in splitLong(sentence, known)) {
                val partIds = 3 + part.sumOf { cost(it, known) }
                if (piece.isNotEmpty() && ids + partIds > MAX_IDS) {
                    out.add(piece.toTypedArray()); piece.clear(); ids = 0
                }
                piece.add(part); ids += partIds
            }
        }
        if (piece.isNotEmpty()) out.add(piece.toTypedArray())
        return out
    }

    private fun splitLong(sentence: IntArray, known: (Int) -> Boolean): List<IntArray> {
        val parts = ArrayList<IntArray>()
        var start = 0
        while (start < sentence.size) {
            var count = 3
            var end = start
            var lastClause = -1
            var lastSpace = -1
            while (end < sentence.size) {
                val c = cost(sentence[end], known)
                if (count + c > MAX_SENTENCE_IDS && end > start) break
                count += c
                when (sentence[end]) {
                    ','.code, ';'.code, ':'.code -> lastClause = end
                    ' '.code -> lastSpace = end
                }
                end++
            }
            val cut = when {
                end >= sentence.size -> end
                lastClause > start -> lastClause + 1
                lastSpace > start -> lastSpace + 1
                else -> end
            }
            parts.add(sentence.copyOfRange(start, cut))
            start = cut
        }
        return parts
    }

    // The code points tokens.txt knows (its first symbol a line).
    fun knownOf(tokensFile: File): Set<Int> {
        val out = HashSet<Int>()
        tokensFile.forEachLine { line ->
            if (line.isNotEmpty()) out.add(line.codePointAt(0))
        }
        return out
    }
}
