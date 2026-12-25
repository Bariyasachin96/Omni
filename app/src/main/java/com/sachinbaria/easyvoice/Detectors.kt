package com.sachinbaria.easyvoice

// WHAT A DETECTOR HAS TO ANSWER, so the span walk can be run against the real
// CLD2 on a phone and against the recorded corpus in a harness.
//
// The production one is Cld2Bridge; the harness one is RecordedCld2, which
// answers from what the core was recorded answering for the same bytes and hint
// and counts a MISS when it has no record. A miss is never an answer: the
// window fails on it, because a default here is the defect this whole port is
// about.
internal class Detected(
    val lang: Int,
    val lang3: IntArray,
    val percent3: IntArray,
    val reliable: Boolean,
)

internal interface Detector {
    val unknown: Int
    fun code(lang: Int): String
    fun detect(bytes: ByteArray, hint: Int): Detected?

    // The language id for an ISO code, so the caller can name the language CLD2
    // is asked to read a sentence as (the Hindi/Marathi/Nepali tiebreak asks).
    fun langOf(code: String): Int

    // CLD2's own reading of one 64-character window of the text, the answer
    // detectWindowLang asks for (DetectLanguageSummaryV2, a different entry from
    // the one above, with its own hints -- see WindowedDetector).
    fun detectWindow(bytes: ByteArray): Detected?

    // CLD2's score for these bytes read as `lang`: CLD2 told (its language hint)
    // that the text is that language, how well the text fits that language's
    // tables -- 0 when even then it names another language
    // (cld2HintedScore, tts_engine_core.cpp:3013).
    fun hintedScore(bytes: ByteArray, lang: Int): Double
}

internal object Detectors {
    // CLD2's UNKNOWN_LANGUAGE, the same value the core compares against.
    const val UNKNOWN_LANGUAGE = 26

    val cld2: Detector = object : Detector {
        override val unknown: Int get() = UNKNOWN_LANGUAGE
        override fun code(lang: Int): String = Cld2Bridge.code(lang)
        override fun detect(bytes: ByteArray, hint: Int): Detected? {
            val s = Cld2Bridge.summary(bytes, hint) ?: return null
            return Detected(s.summary, s.lang3, s.percent3, s.reliable)
        }
        override fun detectWindow(bytes: ByteArray): Detected? {
            val s = Cld2Bridge.detectWindowSummary(bytes) ?: return null
            return Detected(s.summary, s.lang3, s.percent3, s.reliable)
        }
        override fun langOf(code: String): Int = Cld2Bridge.langOf(code)
        override fun hintedScore(bytes: ByteArray, lang: Int): Double = Cld2Bridge.hintedScore(bytes, lang)
    }
}
