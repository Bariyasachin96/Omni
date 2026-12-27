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

    // THE WHOLE TEXT AS ONE SEQUENCE, of its own length (2026-12-26). This ONNX
    // export takes a variable-length batch - Piper's own diacritizer hands it
    // `[[id for c in letters]]` and nothing else - while upstream Nakdimon pads
    // every 80-character row, because that is what ITS graph was trained to see.
    // Padding here was not harmless: the harness caught the same sentence pointed
    // differently from Piper's ("בישראל" -> bejisʁaˈel against bejisʁeelˈe),
    // because a padded attention window is a different context for every letter in
    // it. The ids are the model's alphabet, in its own order.
    private fun ids(normalized: String): IntArray {
        val out = IntArray(normalized.length)
        for (i in normalized.indices) out[i] = TOKEN_INDEX[normalized[i].toString()] ?: TOKEN_INDEX["O"]!!
        return out
    }

    // The pointed text, for one row at a time.
    // THE THREE CASTS BELOW CANNOT BE CHECKED AT COMPILE TIME, because ORT's Java API
    // hands back Object and the shape is the model's, not the type system's: each of the
    // three outputs is a float tensor [1, length, 3] and getValue() returns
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
        val row = ids(normalized)
        if (row.isEmpty()) return undotted
        val input = FloatArray(row.size) { row[it].toFloat() }
        val tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(input), longArrayOf(1, row.size.toLong()))
        val outputs = session.run(mapOf("input_1" to tensor))
        try {
            val niqqud = (outputs[0].value as Array<Array<FloatArray>>)[0]
            val dagesh = (outputs[1].value as Array<Array<FloatArray>>)[0]
            val sin = (outputs[2].value as Array<Array<FloatArray>>)[0]
            // The row's characters are walked in step with the row's tokens, one
            // classification per input character, as the Python zips them.
            for ((position, c) in undotted.withIndex()) {
                result.append(c)
                if (c in HEBREW) {
                    if (c in CAN_DAGESH) result.append(DAGESH[argmax(dagesh[position])])
                    if (c in CAN_SIN) result.append(SIN[argmax(sin[position])])
                    if (c in CAN_NIQOUD) result.append(NIQOUD[argmax(niqqud[position])])
                }
            }
        } finally {
            outputs.close()
            tensor.close()
        }
        return result.toString()
    }

    private fun argmax(scores: FloatArray): Int {
        var best = 0
        for (i in scores.indices) if (scores[i] > scores[best]) best = i
        return best
    }

    // ----- the whole frontend, for one chunk (2026-12-26) --------------------

    // ONE CHUNK IN, THE VOICE'S PHONEMES OUT, in Piper's own order
    // (phonemize_hebrew.py): the numbers are spoken first, then Nakdimon points the
    // text, then HebrewRules makes the IPA, and that IPA is the phoneme stream -
    // one list, because Piper's Hebrew frontend returns one sentence and the app's
    // chunker has already cut the text.
    //
    // THE NUMBER SPELLING IS NOT PIPER'S (HebrewNumbers.kt), and it is here because
    // Piper's frontend drops a digit: it reaches the model as the token "5" and
    // comes back as nothing. A screen reader that reads "יש לי 3 תפוחים" as "יש לי
    // תפוחים" has lost the number, so the number is spelled as the Hebrew word a
    // speaker says, and it then goes through Nakdimon like any other word, so the
    // phonemes stay the voice's own.
    //
    // LATIN LETTERS ARE STILL DROPPED HERE, AS PIPER DROPS THEM. There used to be a HebrewLatin.kt beside this
    // file that spelled a Latin word a letter at a time by its name ("iPhone" -> איי-פי-איי-או-אן-איי), which is
    // how an acronym is read and not how a word is; it was never wired, and it was deleted on 2026-12-27 rather
    // than fixed, because the answer to a Latin word is not a transliteration this tree does not have - it is the
    // caller's own eSpeak voice, which is what the four-argument overload below does.
    //
    // WHAT CHANGED ON 2026-12-27: dropping them is still what THIS call does, and it
    // is no longer the end of the story, because a dropped word is a silent word.
    // The four-argument overload below cuts the text at the script change and hands
    // each Latin run to the caller (eSpeak, in PiperEngine), which is the app's own
    // English voice saying the word instead of nobody saying it.
    // WHERE THE SCRIPT CHANGES, AND WHAT LEAVES THE HEBREW SIDE (2026-12-27). The Hebrew voice's frontend says
    // Hebrew and nothing else -- Piper's own hebrew_to_ipa turns "שָׁלוֹם iPhone" into "ʃˈalom " -- so a Latin word
    // inside a Hebrew utterance was not mispronounced, it was absent, and the sentence was read with a hole in it.
    // This cuts the text where the script changes, so a run of Latin words can be handed to the caller's own eSpeak
    // and its phonemes merged back in order (PiperEngine's Hebrew branch).
    //
    // WHAT LEAVES THE HEBREW SIDE IS A WORD AND ONLY A WORD: a run is the caller's business only if it holds a
    // letter of its own. Spaces, commas, digits and a lone dash belong to the side they sit in, so "שלום, iPhone!"
    // keeps its comma with the Hebrew and its exclamation with the Latin, and a text that is only digits stays on
    // the Hebrew side, where HebrewNumbers spells it as the Hebrew word this voice was trained to say.
    class Run(val hebrew: Boolean, val text: String)

    private fun isHebrew(cp: Int) = cp in 0x0590..0x05FF

    private fun hasLetter(text: String) = text.any { Character.isLetter(it) }

    fun runs(text: String): List<Run> {
        val raw = ArrayList<Run>()
        var at = 0
        while (at < text.length) {
            val hebrew = isHebrew(text.codePointAt(at))
            var end = at
            while (end < text.length && isHebrew(text.codePointAt(end)) == hebrew) end += Character.charCount(text.codePointAt(end))
            raw.add(Run(hebrew, text.substring(at, end)))
            at = end
        }
        val out = ArrayList<Run>(raw.size)
        val pending = StringBuilder()
        for (one in raw) {
            if (!one.hebrew && !hasLetter(one.text)) {
                // A SPACE OR A MARK STAYS WITH THE WORD BEFORE IT ("שלום, iPhone!" keeps its comma in the Hebrew
                // sentence and its exclamation in the Latin one); at the very start of the text there is no word
                // before it yet, so it waits for the first one.
                val last = out.lastOrNull()
                if (last != null) out[out.size - 1] = Run(last.hebrew, last.text + one.text) else pending.append(one.text)
                continue
            }
            val joined = pending.toString() + one.text
            pending.setLength(0)
            val last = out.lastOrNull()
            if (last != null && last.hebrew == one.hebrew) out[out.size - 1] = Run(one.hebrew, last.text + joined)
            else out.add(Run(one.hebrew, joined))
        }
        if (pending.isNotEmpty()) {
            val last = out.lastOrNull()
            if (last != null) out[out.size - 1] = Run(last.hebrew, last.text + pending.toString())
            else out.add(Run(true, pending.toString()))
        }
        return out
    }

    fun sentences(text: String, session: OrtSession, env: OrtEnvironment): List<List<String>> {
        val spelled = HebrewNumbers.spell(text)
        // PIPER'S OWN TEST for "already pointed" (its _NIQQUD_PATTERN), with one
        // addition: a spelled number or letter is a NEW word with no points, so a
        // pointed sentence that gained one is pointed again whole rather than left
        // with a vowelless word in it. Nakdimon strips what is there first, so
        // re-pointing costs the original points nothing.
        val pointed = if (spelled == text && hasNiqqud(text)) spelled else diacritize(spelled, session, env)
        val ipa = HebrewRules.toIpa(pointed)
        if (ipa.isEmpty()) return emptyList()
        return listOf(codePoints(ipa))
    }

    // THE SAME FRONTEND, WITH EVERYTHING THAT IS NOT HEBREW SPOKEN BY [latin] (2026-12-27). Piper's frontend has
    // no phonemes for a Latin word and drops it; this app's rule is that nothing goes silent, so each Latin run is
    // handed to [latin] (eSpeak, in PiperEngine) and its phonemes are put back in the order the text was read. A run
    // whose phonemes come back empty is left out rather than kept as a gap, and a frontend that throws for one run
    // does not take the Hebrew down with it. A text with no Latin word in it is exactly the three-argument call, so
    // a Hebrew sentence is pointed and read whole, as before.
    fun sentences(text: String, session: OrtSession, env: OrtEnvironment, latin: (String) -> List<String>): List<List<String>> {
        val out = ArrayList<List<String>>()
        for (run in runs(text)) {
            if (run.hebrew) {
                for (one in sentences(run.text, session, env)) if (one.isNotEmpty()) out.add(one)
            } else {
                val phonemes = try { latin(run.text) } catch (_: Throwable) { emptyList() }
                if (phonemes.isNotEmpty()) out.add(phonemes)
            }
        }
        return out
    }

    // A niqqud mark, the rafe, the two shin dots or the qamats qatan: the marks
    // that say what the vowels are. Cantillation alone does not count, and neither
    // does a dagesh on its own.
    private val NIQQUD = Regex("[\u05B0-\u05BC\u05BF\u05C1\u05C2\u05C7]")
    fun hasNiqqud(text: String): Boolean = NIQQUD.containsMatchIn(text)

    // The IPA as single codepoints, which is what the voice's id map is keyed by
    // and what Piper's own frontend returns (list(ipa)).
    private fun codePoints(text: String): List<String> {
        val out = ArrayList<String>(text.length)
        var index = 0
        while (index < text.length) {
            val cp = text.codePointAt(index)
            out.add(String(Character.toChars(cp)))
            index += Character.charCount(cp)
        }
        return out
    }
}
