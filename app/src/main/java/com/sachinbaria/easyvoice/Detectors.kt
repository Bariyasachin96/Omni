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
    }
}
