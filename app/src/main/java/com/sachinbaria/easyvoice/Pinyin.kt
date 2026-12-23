package com.sachinbaria.easyvoice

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
//  phonemize_chinese.py, which reads the characters with g2pW and expands
//  numbers with unicode-rbnf.
//
//  THIS IS THE PART THE IDS NEED: the reading of each character comes from
//  pinyin4j (BSD, 324 KB, no model), the split and the tones are here. What it
//  does not have yet is g2pW's polyphone choice (it takes each character's
//  first reading) and the number-to-words expansion; both are later steps, and
//  the comment on Pinyin.tokens says so.
//
//  MEASURED (host, 2026-12-23): "你好，今天天气很好。" -> the tokens this file
//  makes -> zh_CN-chaowen-medium's ids -> the model -> the audio transcribes
//  back as "你好，今天天气很好。", where the same voice fed eSpeak's IPA said
//  "可以录音吗？".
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

    // A character's reading, or null when it has none.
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

    // The tokens for a text: one reading per character, punctuation as itself.
    fun tokens(text: String): List<String> {
        val out = ArrayList<String>()
        for (c in text) {
            if (c in GROUP_END) { out.add(c.toString()); continue }
            val pinyin = reading(c)
            if (pinyin != null && SYLLABLE.matches(pinyin)) out.addAll(tokens(pinyin))
        }
        return out
    }
}
