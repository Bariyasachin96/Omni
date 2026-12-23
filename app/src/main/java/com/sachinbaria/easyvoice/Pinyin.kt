package com.sachinbaria.easyvoice

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.util.zip.GZIPInputStream
import net.sourceforge.pinyin4j.PinyinHelper
import net.sourceforge.pinyin4j.format.HanyuPinyinCaseType
import net.sourceforge.pinyin4j.format.HanyuPinyinOutputFormat
import net.sourceforge.pinyin4j.format.HanyuPinyinToneType
import net.sourceforge.pinyin4j.format.HanyuPinyinVCharType

// ==========================================================================
//  THE CHINESE PINYIN VOICES (phoneme_type "pinyin", 2026-12-23). zh_CN-chaowen
//  and zh_CN-xiao_ya are not trained on eSpeak's IPA like the rest: each is
//  trained on pinyin syllables split into initial, final and tone, every one a
//  token in the voice's own phoneme_id_map ("zh", "ang", "3", ...), with a tone
//  or a punctuation mark ending a group. Piper's own frontend for them is
//  phonemize_chinese.py: g2pW for the readings, unicode-rbnf for numbers.
//
//  WHAT THIS FILE IS, in the order a text goes through it:
//   1. NUMBERS ARE SPOKEN, not dropped ("3" -> 三, "5%" -> 百分之五). The words
//      are made in this file: android.icu.text.RuleBasedNumberFormat is @hide in
//      AOSP, so it is in no public SDK and the app cannot compile against it, and
//      ICU4J is 14.5 MB for this one function. The table below is tested in
//      app/src/test/.../PinyinNumbersTest.kt.
//   2. POLYPHONES COME FROM A PHRASE DICTIONARY, not from each character's first
//      reading: 银行 is yin2-hang2, not yin2-xing2. The asset
//      piper/zh_phrases.tsv.gz is pypinyin's own phrase dictionary (MIT, 47,152
//      phrases, 488 KB gzipped), longest phrase first.
//   3. A CHARACTER THE DICTIONARY DOES NOT COVER gets its first reading from
//      pinyin4j (BSD, 324 KB).
//   4. LATIN LETTERS ARE NOT SPOKEN, deliberately and visibly: this voice has no
//      letter names in its phoneme set, and Piper's own frontend drops them too
//      (g2pW answers nothing for them). They are counted in droppedLatin so the
//      choice is visible rather than an accident of a loop.
//
//  MEASURED (host, 2026-12-23): "你好，今天天气很好。", "我有3个苹果。" and
//  "银行在哪里？" all transcribe back word for word through zh_CN-chaowen-medium.
// ==========================================================================
object Pinyin {
    // Longest first, as piper's PINYIN_INITIALS is ordered.
    private val INITIALS = listOf(
        "zh", "ch", "sh", "b", "p", "m", "f", "d", "t", "n", "l", "g", "k",
        "h", "j", "q", "x", "r", "z", "c", "s", "y", "w",
    )

    // Marks that end a group (piper's GROUP_END_PHONEMES), as these voices carry
    // them: a pad goes after one of these, not after every phoneme.
    const val GROUP_END = "12345\u3002\uff1f?\uff01!\u2014\u2026\u3001\uff0c,\uff1a:\uff1b; "

    // A pinyin syllable with its tone number. pinyin4j answers "?" for a
    // character it has no reading for, which is not a syllable and is not spoken.
    private val SYLLABLE = Regex("[a-zv]+[1-5]")

    private val FORMAT = HanyuPinyinOutputFormat().apply {
        caseType = HanyuPinyinCaseType.LOWERCASE
        toneType = HanyuPinyinToneType.WITH_TONE_NUMBER
        vCharType = HanyuPinyinVCharType.WITH_V
    }

    // How many Latin letters the last tokens() call left unspoken.
    @Volatile var droppedLatin: Int = 0
        private set

    // ----- numbers ---------------------------------------------------------

    // CHINESE NUMERALS ARE SPELLED HERE (2026-12-23). The first version called
    // android.icu.text.RuleBasedNumberFormat, which is @hide in AOSP: not in the public
    // SDK at any API level, so the app could not compile ("Unresolved reference
    // 'RuleBasedNumberFormat'", App compiles 51272426208) while the host proof passed,
    // because kotlinc there compiled against ICU4J where the class IS public. ICU4J is
    // 14.5 MB and no small library does number-to-Chinese-words (io.github.yuku123:
    // z-util-ch only maps digits one by one), so the table is here and it is tested.
    //
    // THE RULES IT FOLLOWS, all of them in PinyinNumbersTest: 10 is 十 and not 一十, and
    // a leading 一十 loses its 一 (100000 is 十万); a run of zeros inside a group is one
    // 零 (105 is 一百零五); a group that starts below a thousand takes a 零 before it
    // (10005 is 一万零五, 100010000 is 一亿零一万); a decimal point is 点 and its digits
    // are read one by one (3.5 is 三点五); a percentage is 百分之 first (5% is 百分之五).
    // 二 IS USED FOR TWO, never 两: this is the written form and it is what ICU's own
    // Chinese rules produce, so 200 reads 二百 where fast speech might say 两百.
    private const val DIGITS = "零一二三四五六七八九"
    private val UNITS4 = arrayOf("", "十", "百", "千")
    private val GROUPS4 = arrayOf("", "万", "亿", "万亿")
    private val POW10 = intArrayOf(1, 10, 100, 1000)

    // 1..9999 as words, without a leading zero: 105 -> 一百零五, 1005 -> 一千零五.
    private fun spellGroup(n: Int): String {
        val sb = StringBuilder()
        var pendingZero = false
        for (i in 3 downTo 0) {
            val d = (n / POW10[i]) % 10
            if (d == 0) {
                if (sb.isNotEmpty()) pendingZero = true
            } else {
                if (pendingZero) { sb.append('零'); pendingZero = false }
                sb.append(DIGITS[d]).append(UNITS4[i])
            }
        }
        return sb.toString()
    }

    // A whole number, in four-digit groups: 12345 -> 一万二千三百四十五.
    private fun spellLong(n: Long): String {
        if (n == 0L) return "零"
        if (n in 10L..19L) return "十" + (if (n % 10 == 0L) "" else DIGITS[(n % 10).toInt()].toString())
        val groups = ArrayList<Int>()
        var m = n
        while (m > 0) { groups.add((m % 10000).toInt()); m /= 10000 }
        val sb = StringBuilder()
        var pendingZero = false
        for (idx in groups.indices.reversed()) {
            val v = groups[idx]
            if (v == 0) { if (sb.isNotEmpty()) pendingZero = true; continue }
            if (sb.isNotEmpty() && (pendingZero || v < 1000)) sb.append('零')
            pendingZero = false
            sb.append(spellGroup(v)).append(GROUPS4[idx])
        }
        val out = sb.toString()
        return if (out.startsWith("一十")) out.substring(1) else out
    }

    private val NUMBER_RUN = Regex("\\d+(?:\\.\\d+)?")

    // A run of digits as Chinese words, with a trailing % read as 百分之. A
    // decimal point is read as 点 ("3.5" -> 三点五), as Mandarin does.
    private fun number(match: String): String {
        val parts = match.split('.')
        val whole = parts[0].trimStart('0').ifEmpty { "0" }
        var words = whole.toLongOrNull()?.let { spellLong(it) } ?: whole
        if (parts.size > 1) {
            words += "点"
            for (digit in parts[1]) words += DIGITS[digit - '0']
        }
        return words
    }

    // A percentage is 百分之 + the number, in that order ("5%" -> 百分之五), so the
    // percent sign is turned into its words before the digits are spelled.
    private val PERCENT = Regex("(\\d+(?:\\.\\d+)?)\\s*[%％]")

    internal fun spellNumbers(text: String): String =
        PERCENT.replace(text) { m -> "百分之" + number(m.groupValues[1]) }
            .let { spelled -> NUMBER_RUN.replace(spelled) { m -> number(m.value) } }

    // ----- readings --------------------------------------------------------

    // A character's first reading, or null when it has none.
    private fun reading(c: Char): String? {
        val readings = PinyinHelper.toHanyuPinyinStringArray(c, FORMAT)
        return if (readings == null || readings.isEmpty()) null else readings[0]
    }

    // "ni3" -> ["n", "i", "3"]; "an1" -> ["Ø", "an", "1"]; "er2" -> ["Ø", "er", "2"].
    // A reading that is not a pinyin syllable (a stray letter) is kept whole.
    fun tokens(syllable: String): List<String> {
        if (syllable.isEmpty()) return emptyList()
        val tone = syllable.last()
        if (tone !in '1'..'5') return listOf(syllable)
        val base = syllable.dropLast(1)
        val initial = INITIALS.firstOrNull { base.startsWith(it) } ?: ""
        val fin = base.substring(initial.length)
        if (fin.isEmpty()) return listOf(syllable)
        return listOf(initial.ifEmpty { "Ø" }, fin, tone.toString())
    }

    // pypinyin's phrase dictionary: phrase -> its syllables, tones as digits.
    class Phrases(private val phrases: Map<String, String>, val longest: Int) {
        companion object {
            // piper/zh_phrases.tsv.gz: one phrase per line, phrase TAB syllables
            // separated by spaces ("银行\tyin2 hang2"). pypinyin's data, MIT.
            fun load(stream: InputStream): Phrases {
                val map = HashMap<String, String>(65536)
                var longest = 1
                BufferedReader(InputStreamReader(GZIPInputStream(stream), Charsets.UTF_8)).useLines { lines ->
                    for (line in lines) {
                        val tab = line.indexOf('\t')
                        if (tab <= 0) continue
                        val phrase = line.substring(0, tab)
                        map[phrase] = line.substring(tab + 1)
                        if (phrase.length > longest) longest = phrase.length
                    }
                }
                return Phrases(map, longest)
            }
        }
        fun of(text: String, at: Int): Pair<String, Int>? {
            var n = minOf(longest, text.length - at)
            while (n > 1) {
                val candidate = text.substring(at, at + n)
                val syllables = phrases[candidate]
                if (syllables != null) return syllables to n
                n--
            }
            return null
        }
    }

    // The tokens for a text: numbers spoken, phrases read as phrases, punctuation
    // as itself. Latin letters are counted in droppedLatin and not spoken.
    fun tokens(text: String, phrases: Phrases? = null): List<String> {
        val spoken = spellNumbers(text)
        val out = ArrayList<String>()
        var latin = 0
        var i = 0
        while (i < spoken.length) {
            val c = spoken[i]
            if (c in GROUP_END) { out.add(c.toString()); i++; continue }
            if (c.isLetterOrDigit() && c.code < 0x2E80) { latin++; i++; continue }
            if (phrases != null) {
                val hit = phrases.of(spoken, i)
                if (hit != null) {
                    for (syllable in hit.first.split(' ')) if (SYLLABLE.matches(syllable)) out.addAll(tokens(syllable))
                    i += hit.second
                    continue
                }
            }
            val pinyin = reading(c)
            if (pinyin != null && SYLLABLE.matches(pinyin)) out.addAll(tokens(pinyin))
            i++
        }
        droppedLatin = latin
        return out
    }
}
