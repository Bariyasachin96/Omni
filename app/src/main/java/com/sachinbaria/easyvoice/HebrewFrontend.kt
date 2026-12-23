package com.sachinbaria.easyvoice

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer

// ==========================================================================
//  THE HEBREW FRONTEND (2026-12-23): Nakdimon, then Piper's Hebrew rules.
//
//  he_IL-saspeech-medium was trained on this pair and on nothing else. Nakdimon
//  restores the niqqud a Hebrew text is written without (a 21.3 MB ONNX model,
//  MIT, elazarg/nakdimon v2, downloaded on demand like a voice, never in the
//  APK), and HebrewRules turns the pointed text into IPA.
//
//  THE INPUT ALPHABET IS THE MODEL'S OWN (nakdimon-onnx config.json, embedded
//  below so nothing has to be parsed at run time): Hebrew letters, a handful of
//  punctuation marks, and two placeholder tokens -- "5" for a digit, "O" for
//  anything else it does not know. So a digit is not dropped here, it is marked;
//  what it sounds like is decided by HebrewNumbers BEFORE the model sees it, and
//  anything that lands on "O" (Arabic, Cyrillic, a stray symbol) is counted in
//  droppedOther so the loss is visible rather than silent.
//
//  THE OUTPUT IS THREE CLASSIFICATIONS per input character (niqqud, dagesh, sin)
//  which are put back on the letter, dagesh first, then the sin dot, then the
//  point, exactly as the Python does.
// ==========================================================================
object HebrewFrontend {
    // ----- the model's alphabet (nakdimon-onnx config.json v0.1.0) ----------

    private const val MAX_LEN = 80
    private val NIQOUD = listOf(
        "", "", "\u05B0", "\u05B1", "\u05B2", "\u05B3", "\u05B4", "\u05B5", "\u05B6",
        "\u05B7", "\u05B8", "\u05B9", "\u05BA", "\u05BB", "\u05BC", "\u05B7",
    )
    private val DAGESH = listOf("", "", "\u05BC")
    private val SIN = listOf("", "", "\u05C1", "\u05C2")
    private const val HEBREW = "אבגדהוזחטיךכלםמןנסעףפץצקרשת"
    private const val VALID = " !\"'(),-.:;?"
    private val SPECIAL = listOf("H", "O", "5")
    private val CAN_NIQOUD = "אבגדהוזחטיכלמנסעפצקרשתךן"
    private val CAN_DAGESH = "בגדהוזטיכלמנספצקשתךף"
    private const val CAN_SIN = "ש"
    private const val NIQQUD_FIRST = '\u0591'
    private const val NIQQUD_LAST = '\u05C7'

    // The characters the model knows, in the id order it was trained with:
    // "" (pad), the specials, then the valid ones and the letters.
    private val TOKENS: List<String> = listOf("") + SPECIAL + (VALID + HEBREW).map { it.toString() }
    private val TOKEN_INDEX: Map<String, Int> = TOKENS.withIndex().associate { it.value to it.index }

    // How many characters the last call could not place (they became "O").
    @Volatile var droppedOther: Int = 0
        private set

    private fun normalize(c: Char): String {
        // nakdimon's normalize_map: the same folding, and "O" for everything else.
        return when {
            c == '\n' || c == '\t' -> " "
            c == '-' || c == '\u05BE' || c == '\u2012' || c == '\u2013' || c == '\u2014' ||
                c == '\u2015' || c == '\u2212' -> "-"
            c == '[' -> "("
            c == ']' -> ")"
            c == '\u00B4' || c == '\u2018' || c == '\u2019' -> "'"
            c == '\u201C' || c == '\u201D' || c == '\u05F4' -> "\""
            c.isDigit() -> "5"
            c == '\u2026' -> ","
            c == '\u05F2' || c == '\u05F0' || c == '\u05F1' -> "H"
            c in HEBREW || c in VALID -> c.toString()
            else -> "O"
        }
    }

    private fun removeNiqqud(text: String): String =
        text.filter { it < NIQQUD_FIRST || it > NIQQUD_LAST }

    // Rows of MAX_LEN token ids: the model's own split_to_rows, spaces between
    // words included, a row broken when the next word would overflow.
    private fun rows(normalized: String): List<IntArray> {
        val out = ArrayList<IntArray>()
        var row = ArrayList<Int>()
        for (word in normalized.split(" ")) {
            val ids = word.map { TOKEN_INDEX[it.toString()] ?: TOKEN_INDEX["O"]!! }
            if (row.size + ids.size + 1 > MAX_LEN) {
                while (row.size < MAX_LEN) row.add(0)
                out.add(row.toIntArray())
                row = ArrayList()
            }
            row.addAll(ids)
            row.add(TOKEN_INDEX[" "]!!)
        }
        while (row.size < MAX_LEN) row.add(0)
        out.add(row.toIntArray())
        return out
    }

    // The pointed text, for one row at a time.
    // THE THREE CASTS BELOW CANNOT BE CHECKED AT COMPILE TIME, because ORT's Java API
    // hands back Object and the shape is the model's, not the type system's: each of the
    // three outputs is a float tensor [1, MAX_LEN, 3] and getValue() returns
    // float[][][], which Kotlin spells Array<Array<FloatArray>>. The suppression is the
    // honest way to say that -- the alternative is a build that fails on -Werror for a
    // cast the library makes unavoidable, or a run-time wrapper that adds nothing.
    @Suppress("UNCHECKED_CAST")
    fun diacritize(text: String, session: OrtSession, env: OrtEnvironment): String {
        val undotted = removeNiqqud(text)
        var dropped = 0
        val normalized = buildString {
            for (c in undotted) {
                val n = normalize(c)
                if (n == "O" && c != ' ' && c !in HEBREW && c !in VALID) dropped++
                append(n)
            }
        }
        droppedOther = dropped
        val result = StringBuilder(undotted.length * 2)
        for (row in rows(normalized)) {
            val input = FloatArray(row.size) { row[it].toFloat() }
            val tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(input), longArrayOf(1, MAX_LEN.toLong()))
            val outputs = session.run(mapOf("input_1" to tensor))
            try {
                val niqqud = (outputs[0].value as Array<Array<FloatArray>>)[0]
                val dagesh = (outputs[1].value as Array<Array<FloatArray>>)[0]
                val sin = (outputs[2].value as Array<Array<FloatArray>>)[0]
                var position = 0
                for (i in row.indices) {
                    if (row[i] == 0) continue
                    // The row's characters are walked in step with the row's tokens.
                    if (position >= undotted.length) break
                    val c = undotted[position]
                    position++
                    result.append(c)
                    if (c in HEBREW) {
                        if (c in CAN_DAGESH) result.append(DAGESH[argmax(dagesh[i])])
                        if (c in CAN_SIN) result.append(SIN[argmax(sin[i])])
                        if (c in CAN_NIQOUD) result.append(NIQOUD[argmax(niqqud[i])])
                    }
                }
            } finally {
                outputs.close()
                tensor.close()
            }
        }
        return result.toString()
    }

    private fun argmax(scores: FloatArray): Int {
        var best = 0
        for (i in scores.indices) if (scores[i] > scores[best]) best = i
        return best
    }
}
