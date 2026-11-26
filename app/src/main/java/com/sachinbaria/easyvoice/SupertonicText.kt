package com.sachinbaria.easyvoice

import java.text.Normalizer

// ==========================================================================
//  SUPERTONIC'S OWN TEXT STEPS (owner, 2026-11-25: "super tonic ka full version
//  chahiye ... Sare bhashaon ke sare voices aur sab Kuchh").
//
//  Supertonic reads characters, not phonemes: no eSpeak, no dictionary. Text is
//  cut into chunks, each chunk cleaned, wrapped in its language's tags and turned
//  into the model's character ids. Every step here is Supertone's own SDK,
//  supertonic 1.3.1 on PyPI (the package their model card's Quick Start
//  installs), read 2026-11-25:
//    utils.py chunk_text                       -> chunkText
//    core.py UnicodeProcessor._preprocess_text -> preprocess
//    core.py UnicodeProcessor.__call__         -> ids
//  in the same order, with the same characters, and tools/verify/supertonic
//  proves the output equal to the SDK's own for every language.
//
//  PYTHON'S MEANINGS, KEPT. The SDK is Python, so its regexes mean Python's
//  `re`: `\s` and str.strip() are str.isspace() (isPySpace, below -- wider than
//  Java's ASCII `\s` and different from Java's White_Space), `\w` is a Unicode
//  word character, and len() counts code points, not UTF-16 units. Each is
//  written out here instead of trusting a regex engine's flags.
//
//  WHAT THE SDK REFUSES, EASY VOICE READS (readable): the SDK raises an error for
//  a text holding any character its model has no id for (TTS.synthesize ->
//  validate_text). A screen reader cannot refuse a label, so such a character
//  is changed where the SDK would stop: a joiner or mark is dropped (it is part
//  of the word around it), a digit of another script becomes its ASCII digit,
//  anything else becomes a space. A text the SDK accepts is not changed.
// ==========================================================================
object SupertonicText {
    // The SDK's per-language chunk length (config.py DEFAULT_MAX_CHUNK_LENGTH,
    // DEFAULT_MAX_CHUNK_LENGTH_KO: "Korean requires shorter chunks").
    const val MAX_CHUNK = 300
    const val MAX_CHUNK_KO = 120
    @JvmStatic fun maxChunkFor(lang: String): Int = if (lang == "ko") MAX_CHUNK_KO else MAX_CHUNK

    // ----- Python's own character classes -----------------------------------

    // str.isspace(): general category Zs, or bidirectional class WS, B or S.
    // Listed from Python 3 itself ([c for c in range(0x110000) if chr(c).isspace()]).
    @JvmStatic fun isPySpace(cp: Int): Boolean = when (cp) {
        in 9..13, in 28..32, 133, 160, 5760, in 8192..8202, 8232, 8233, 8239, 8287, 12288 -> true
        else -> false
    }

    // `\w` of a str pattern: alphanumeric (a letter, or a character with a
    // numeric value) or the underscore.
    private fun isPyWord(cp: Int): Boolean {
        if (cp == '_'.code || Character.isLetter(cp)) return true
        return when (Character.getType(cp).toByte()) {
            Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER -> true
            else -> false
        }
    }

    // str.strip(): Python's whitespace from both ends (every such character is
    // in the BMP, so one UTF-16 unit each).
    @JvmStatic fun pyStrip(text: String): String {
        var start = 0
        var end = text.length
        while (start < end && isPySpace(text[start].code)) start++
        while (end > start && isPySpace(text[end - 1].code)) end--
        return text.substring(start, end)
    }

    // len(): code points.
    @JvmStatic fun pyLen(text: String): Int = text.codePointCount(0, text.length)

    // ----- chunk_text ---------------------------------------------------------

    // utils.chunk_text: paragraphs (two or more newlines), then sentences, packed
    // into chunks of at most maxLen characters. A sentence longer than maxLen is a
    // chunk of its own, whatever its length (the SDK's own rule).
    @JvmStatic fun chunkText(text: String, maxLen: Int): List<String> {
        require(maxLen >= 10) { "max_len must be at least 10" }
        val chunks = ArrayList<String>()
        for (part in splitParagraphs(pyStrip(text))) {
            val paragraph = pyStrip(pyStrip(part))
            if (paragraph.isEmpty()) continue
            var current = ""
            for (sentence in splitSentences(paragraph)) {
                val stripped = pyStrip(sentence)
                if (stripped.isEmpty()) continue
                if (pyLen(current) + pyLen(stripped) + 1 <= maxLen) {
                    current += (if (current.isNotEmpty()) " " else "") + stripped
                } else {
                    if (current.isNotEmpty()) chunks.add(pyStrip(current))
                    current = stripped
                }
            }
            if (current.isNotEmpty() && pyStrip(current).isNotEmpty()) chunks.add(pyStrip(current))
        }
        return chunks
    }

    // re.split(r"\n\s*\n+", text): a run of whitespace holding two newlines or
    // more parts paragraphs (from its first newline to its last; what is left of
    // the run on either side is stripped by the caller).
    private fun splitParagraphs(text: String): List<String> {
        val parts = ArrayList<String>()
        var from = 0
        var i = 0
        while (i < text.length) {
            if (!isPySpace(text[i].code)) { i++; continue }
            var end = i
            while (end < text.length && isPySpace(text[end].code)) end++
            val first = text.indexOf('\n', i).takeIf { it in i until end } ?: -1
            val last = text.lastIndexOf('\n', end - 1).takeIf { it >= i } ?: -1
            if (first >= 0 && last > first) {
                parts.add(text.substring(from, first))
                from = last + 1
            }
            i = end
        }
        parts.add(text.substring(from))
        return parts
    }

    // The SDK's sentence split (utils._COMMON_ABBREVIATIONS_PATTERN): a run of
    // whitespace right after . ! or ?, unless what ends there is one of these
    // abbreviations or a single capital letter with its period ("J. Smith").
    private val ABBREVIATIONS = listOf("Mr.", "Mrs.", "Ms.", "Dr.", "Prof.", "Sr.", "Jr.", "Ph.D.", "etc.",
        "e.g.", "i.e.", "vs.", "Inc.", "Ltd.", "Co.", "Corp.", "St.", "Ave.", "Blvd.")

    private fun splitSentences(text: String): List<String> {
        val parts = ArrayList<String>()
        var from = 0
        var i = 0
        while (i < text.length) {
            if (!isPySpace(text[i].code)) { i++; continue }
            var end = i
            while (end < text.length && isPySpace(text[end].code)) end++
            if (i > 0 && text[i - 1] in ".!?" && !endsWithAbbreviation(text, i)) {
                parts.add(text.substring(from, i))
                from = end
            }
            i = end
        }
        parts.add(text.substring(from))
        return parts
    }

    private fun endsWithAbbreviation(text: String, at: Int): Boolean {
        for (abbreviation in ABBREVIATIONS) if (text.startsWith(abbreviation, at - abbreviation.length)) return true
        // (?<!\b[A-Z]\.)
        if (at >= 2 && text[at - 1] == '.' && text[at - 2] in 'A'..'Z') {
            if (at == 2) return true
            val before = text.codePointBefore(at - 2)
            if (!isPyWord(before)) return true
        }
        return false
    }

    // ----- _preprocess_text ----------------------------------------------------

    // _EMOJI_PATTERN's ranges.
    private fun isSdkEmoji(cp: Int): Boolean =
        cp in 0x1F600..0x1F64F || cp in 0x1F300..0x1F5FF || cp in 0x1F680..0x1F6FF || cp in 0x1F700..0x1F77F ||
        cp in 0x1F780..0x1F7FF || cp in 0x1F800..0x1F8FF || cp in 0x1F900..0x1F9FF || cp in 0x1FA00..0x1FA6F ||
        cp in 0x1FA70..0x1FAFF || cp in 0x2600..0x26FF || cp in 0x2700..0x27BF || cp in 0x1F1E6..0x1F1FF

    // _SYMBOL_REPLACEMENTS, in its order.
    private val SYMBOLS = listOf(
        "\u2013" to "-", "\u2011" to "-", "\u2014" to "-", "\u00af" to " ", "_" to " ",
        "\u201c" to "\u0022", "\u201d" to "\u0022", "\u2018" to "'", "\u2019" to "'", "\u00b4" to "'", "`" to "'",
        "[" to " ", "]" to " ", "|" to " ", "/" to " ", "#" to " ", "\u2192" to " ", "\u2190" to " ")
    // _SPECIAL_SYMBOLS_PATTERN: [♥☆♡©\\]
    private const val SPECIAL = "\u2665\u2606\u2661\u00a9\\"
    // _expand_abbreviations' table, in its order.
    private val EXPANSIONS = listOf("@" to " at ", "e.g.," to "for example, ", "i.e.," to "that is, ")
    // _PUNCTUATION_SPACING_PATTERNS, in their order.
    private val SPACING = listOf(" ," to ",", " ." to ".", " !" to "!", " ?" to "?", " ;" to ";", " :" to ":", " '" to "'")
    // _ENDING_PUNCTUATION_PATTERN's characters.
    private const val ENDINGS = ".!?;:,'\u0022)]}\u2026\u3002\u300d\u300f\u3011\u3009\u300b\u203a\u00bb"

    // The SDK's ten steps, in its order; `lang` null leaves the language tags off
    // (the SDK's own single-character check runs that way). `addPeriod` false
    // stops before the period an unfinished text is given: what is left to say.
    @JvmStatic fun preprocess(text: String, lang: String?, addPeriod: Boolean = true): String {
        var t = Normalizer.normalize(text, Normalizer.Form.NFKD)
        t = mapCodePoints(t) { cp -> if (isSdkEmoji(cp)) "" else null }
        for ((old, new) in SYMBOLS) t = t.replace(old, new)
        t = mapCodePoints(t) { cp -> if (cp < 0x10000 && SPECIAL.indexOf(cp.toChar()) >= 0) "" else null }
        for ((old, new) in EXPANSIONS) t = t.replace(old, new)
        for ((old, new) in SPACING) t = t.replace(old, new)
        t = withoutRepeatedQuotes(t)
        t = cleanWhitespace(t)
        if (!addPeriod) return t
        if (t.isEmpty() || ENDINGS.indexOf(t[t.length - 1]) < 0) t += "."
        if (lang != null) t = "<$lang>$t</$lang>"
        return t
    }

    // _DUPLICATE_QUOTES_PATTERN: a run of one quote character (the straight
    // double quote, the straight single quote, the backtick) is one.
    private fun withoutRepeatedQuotes(text: String): String {
        val out = StringBuilder(text.length)
        for (i in text.indices) {
            val c = text[i]
            if ((c == '\u0022' || c == '\'' || c == '`') && i > 0 && text[i - 1] == c) continue
            out.append(c)
        }
        return out.toString()
    }

    // \s+ -> " ", then strip().
    private fun cleanWhitespace(text: String): String {
        val out = StringBuilder(text.length)
        var inSpace = false
        for (c in text) {
            if (isPySpace(c.code)) { if (!inSpace) out.append(' '); inSpace = true }
            else { out.append(c); inSpace = false }
        }
        return pyStrip(out.toString())
    }

    private inline fun mapCodePoints(text: String, change: (Int) -> String?): String {
        var out: StringBuilder? = null
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val n = Character.charCount(cp)
            val replacement = change(cp)
            if (replacement != null) {
                if (out == null) out = StringBuilder(text.length).append(text, 0, i)
                out.append(replacement)
            } else out?.append(text, i, i + n)
            i += n
        }
        return out?.toString() ?: text
    }

    // ----- ids -----------------------------------------------------------------

    // __call__: each character's index in unicode_indexer.json (its code point is
    // the position; the SDK casts it to uint16). -1 marks a character the model
    // has no id for; readable() keeps such characters out, so none is met here.
    @JvmStatic fun ids(text: String, indexer: IntArray): LongArray {
        val out = LongArray(pyLen(text))
        var n = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            val id = if (cp < indexer.size) indexer[cp] else -1
            if (id >= 0) out[n++] = id.toLong()
        }
        return if (n == out.size) out else out.copyOf(n)
    }

    // ----- what the SDK refuses ------------------------------------------------

    // validate_text's test for one character: preprocessed alone, everything it
    // becomes has an id.
    @JvmStatic fun charReadable(cp: Int, indexer: IntArray): Boolean {
        val done = preprocess(String(Character.toChars(cp)), null)
        var i = 0
        while (i < done.length) {
            val c = done.codePointAt(i)
            if (c >= indexer.size || indexer[c] < 0) return false
            i += Character.charCount(c)
        }
        return true
    }

    // The text with every character the SDK would refuse changed (see the head of
    // this file): dropped if it is a joiner or a mark, its ASCII digit if it is a
    // digit, else a space. `readable` answers for one character (cached by the
    // caller: charReadable runs the whole preprocess).
    @JvmStatic fun readable(text: String, readable: (Int) -> Boolean): String = mapCodePoints(text) { cp ->
        if (readable(cp)) null else when (Character.getType(cp).toByte()) {
            Character.FORMAT, Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK -> ""
            Character.DECIMAL_DIGIT_NUMBER -> Character.digit(cp, 10).takeIf { it >= 0 }?.let { ('0' + it).toString() } ?: " "
            else -> " "
        }
    }

    // ----- the pieces Easy Voice reads one after another -----------------------

    // A first piece this short is ready sooner: the model makes a piece's whole
    // sound before any of it plays, and its time grows with the piece (measured,
    // x86 4 cores, 8 steps: 8 characters 0.55 s, 47 characters 0.92 s, 126
    // characters 1.93 s). So when the text's first chunk is longer, its first
    // sentences up to this many characters are read first, and the rest of the
    // chunk is made while they play: one more pause (the SDK's own 0.3 s between
    // chunks) for a first word heard much sooner. Shorter texts are as the SDK.
    const val FIRST_PIECE = 100

    // Sentence ends the SDK's split does not know (it splits after . ! ? and a
    // space only): Devanagari's danda, Chinese and Japanese stops, Arabic and
    // Urdu question marks and full stop. Used only to cut what the SDK left
    // longer than its own chunk length, and the first piece.
    private const val MORE_ENDS = "\u0964\u0965\u3002\uff01\uff1f\u061f\u06d4"
    private const val CLAUSES = ",;:\u3001\u060c\u061b"

    // chunkText, then: a chunk the SDK left longer than its length (no sentence
    // end it knows: Hindi's danda, Japanese's 。) cut at its sentence ends, then
    // clause marks, then spaces; and the first piece kept short (FIRST_PIECE).
    @JvmStatic fun pieces(text: String, lang: String): List<String> {
        val maxLen = maxChunkFor(lang)
        val out = ArrayList<String>()
        for (chunk in chunkText(text, maxLen)) {
            if (pyLen(chunk) <= maxLen) out.add(chunk) else out.addAll(cut(chunk, maxLen))
        }
        if (out.isNotEmpty() && pyLen(out[0]) > FIRST_PIECE) {
            val first = cut(out[0], FIRST_PIECE, sentencesOnly = true)
            if (first.size > 1) {
                out.removeAt(0)
                out.add(0, pyStrip(first.drop(1).joinToString(" ")))
                out.add(0, first[0])
            }
        }
        return out.filter { it.isNotEmpty() }
    }

    // `text` cut into parts of at most maxLen characters: after the last sentence
    // end that fits (. ! ? and MORE_ENDS), else (unless sentencesOnly) the last
    // clause mark, else the last space, else where it is full.
    private fun cut(text: String, maxLen: Int, sentencesOnly: Boolean = false): List<String> {
        val parts = ArrayList<String>()
        var rest = text
        while (pyLen(rest) > maxLen) {
            val limit = rest.offsetByCodePoints(0, maxLen)
            var at = -1
            for (i in limit - 1 downTo 1) {
                val c = rest[i - 1]
                if ((c in ".!?" && isPySpace(rest[i].code)) || c in MORE_ENDS) { at = i; break }
            }
            if (at < 0 && sentencesOnly) break
            if (at < 0) for (i in limit - 1 downTo 1) if (rest[i - 1] in CLAUSES) { at = i; break }
            if (at < 0) for (i in limit - 1 downTo 1) if (isPySpace(rest[i].code)) { at = i; break }
            if (at <= 0) at = limit
            if (Character.isLowSurrogate(rest[at]) && Character.isHighSurrogate(rest[at - 1])) at--
            val head = pyStrip(rest.substring(0, at))
            if (head.isNotEmpty()) parts.add(head)
            rest = pyStrip(rest.substring(at))
            if (sentencesOnly) break
        }
        if (rest.isNotEmpty()) parts.add(rest)
        return parts
    }
}
