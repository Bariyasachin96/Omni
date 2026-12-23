// THE STUB THE KOTLIN PORT CALLS INSTEAD OF CLD2.
//
// The port of the eleven span functions has to make the same CLD2 calls the
// native core makes. On a JVM there is no CLD2 to make them to, so it calls
// this instead: the answers recorded by tools/verify/replay/record.sh, keyed by
// the exact bytes and hint, with no detector in the process.
//
// The interface is deliberately the C one, field for field, because the port's
// job is to be indistinguishable from the native code at this boundary:
//
//     extDetect(bytes, hint)        -> ExtDetectLanguageSummary's answer
//     detectWindow(bytes, plusOne)  -> DetectLanguageSummaryV2's answer
//     languageCode(lang)            -> CLD2::LanguageCode
//     languageFromCode(code)        -> the language a hint code names
//
// A MISS IS LOUD. An unrecorded (bytes, hint) returns `null` and counts as a
// miss; it is never quietly answered UNKNOWN_LANGUAGE, because a port that
// invents an answer would look green while proving nothing. StubCheck asserts
// that the misses are zero over the whole corpus.
package replay

import java.io.File

object RecordedCld2 {

    data class Answer(
        val summary: Int,
        val language3: IntArray,
        val percent3: IntArray,
        val score3: DoubleArray,
        val textBytes: Int,
        val reliable: Boolean,
    ) {
        // IntArray/DoubleArray are not data-class equals; compare the fields.
        fun sameAs(o: Answer): Boolean =
            summary == o.summary && textBytes == o.textBytes && reliable == o.reliable &&
                language3.contentEquals(o.language3) && percent3.contentEquals(o.percent3) &&
                score3.contentEquals(o.score3)
    }

    const val UNKNOWN_LANGUAGE = 26
    const val UNKNOWN_ENCODING = 23

    private val answers = HashMap<String, Answer>()
    private val codes = HashMap<Int, String>()
    private val byCode = HashMap<String, Int>()

    var misses = 0
        private set

    val size: Int get() = answers.size
    val languageCount: Int get() = codes.size

    // THE KEY IS THE CORPUS'S OWN ESCAPED TEXT, not the raw bytes. Escaping and
    // then unescaping is two chances to lose a byte (a lone surrogate, an
    // invalid sequence), and the first version of this file did lose them: 819
    // of 7,265 keys collided and 372 answers came back wrong while the miss
    // count stayed at zero. Keying on the corpus's own string means a byte the
    // stub cannot reproduce shows up as a MISS, which is loud, instead of as
    // another answer, which is not.
    private fun key(shape: Int, hint: Int, escaped: String): String =
        shape.toString() + '\u0001' + hint + '\u0001' + escaped

    /**
     * The corpus's escaping (expose.inc's rpEscape), undone -- at the level of
     * CHARACTERS, which is what the app has. The corpus's text field is UTF-8
     * text with only control characters and the backslash escaped, so a text
     * survives this pair exactly; StubCheck asserts that it does, over every
     * recorded answer.
     */
    fun unescape(s: String): String {
        val out = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (val n = s[i + 1]) {
                    'n' -> { out.append('\n'); i += 2 }
                    't' -> { out.append('\t'); i += 2 }
                    'r' -> { out.append('\r'); i += 2 }
                    '\\' -> { out.append('\\'); i += 2 }
                    'x' -> { out.append(s.substring(i + 2, i + 4).toInt(16).toChar()); i += 4 }
                    else -> { out.append('\\').append(n); i += 2 }
                }
            } else {
                out.append(c); i++
            }
        }
        return out.toString()
    }

    /** Escape a text the way the corpus does, so a lookup key can be built. */
    fun escape(text: String): String {
        val b = StringBuilder(text.length)
        for (c in text) {
            when {
                c == '\\' -> b.append("\\\\")
                c == '\t' -> b.append("\\t")
                c == '\n' -> b.append("\\n")
                c == '\r' -> b.append("\\r")
                c.code < 0x20 -> b.append("\\x").append("%02x".format(c.code))
                else -> b.append(c)
            }
        }
        return b.toString()
    }

    /** Load the corpus record.sh wrote. Returns the number of answers held. */
    fun load(path: String): Int {
        answers.clear(); codes.clear(); byCode.clear(); misses = 0
        File(path).forEachLine { line ->
            if (line.isEmpty()) return@forEachLine
            val f = line.split('\t')
            when {
                f[0] == "@lang" && f.size >= 3 -> {
                    codes[f[1].toInt()] = f[2]
                    byCode[f[2]] = f[1].toInt()
                }
                f[0] == "call" && f.size >= 10 -> {
                    val l3 = f[5].split(',').map { byCode[it] ?: UNKNOWN_LANGUAGE }.toIntArray()
                    val p3 = f[6].split(',').map { it.toInt() }.toIntArray()
                    val s3 = f[7].split(',').map { it.toDouble() }.toDoubleArray()
                    val a = Answer(byCode[f[4]] ?: UNKNOWN_LANGUAGE, l3, p3, s3, f[8].toInt(), f[9].toInt() != 0)
                    answers[key(f[1].toInt(), f[2].toInt(), f[3])] = a
                }
            }
        }
        return answers.size
    }

    fun extDetect(text: String, hint: Int = UNKNOWN_LANGUAGE): Answer? {
        val a = answers[key(1, hint, escape(text))]
        if (a == null) misses++
        return a
    }

    fun detectWindow(text: String, plusOne: Int = UNKNOWN_LANGUAGE): Answer? {
        val a = answers[key(2, plusOne, escape(text))]
        if (a == null) misses++
        return a
    }

    fun languageCode(lang: Int): String = codes[lang] ?: "un"

    fun languageFromCode(code: String): Int = byCode[code] ?: UNKNOWN_LANGUAGE
}
