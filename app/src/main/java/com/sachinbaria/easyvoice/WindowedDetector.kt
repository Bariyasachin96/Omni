package com.sachinbaria.easyvoice

// THE WINDOWED DETECTOR'S CLD2 CALL (tts_engine_core.cpp:2206, detectWindowLang).
//
// The windowed detector cuts the text into 64-character windows and asks CLD2
// about each one with a DIFFERENT entry point from the span walk's: a
// DetectLanguageSummaryV2 with an empty tld hint rather than a null one,
// encoding 0 (ISO_8859_1, not UNKNOWN_ENCODING), is_plain_text false and
// plus_one unknown. The answer is CLD2's first language, and only when CLD2
// calls itself reliable -- otherwise the window says UNKNOWN and the detector
// moves on to the next window.
//
// This is the piece the corpus could not measure until 2026-12-25: the record
// held the span walk's eleven functions and not one shape-2 answer. The window
// compares it against the answers the reference itself printed, one per window,
// in the log line detectWindowed keeps.
internal object WindowedDetector {

    fun detectWindowLang(utf8: ByteArray, detector: Detector = Detectors.cld2): String {
        val bytes = SpanNamer.clean(utf8, utf8.size)
        // NO ANSWER IS A FAILURE, not a default: the core always has CLD2 in
        // process, so a null here means the port asked something the core never
        // asked, and "UNKNOWN" would hide it.
        val answer = detector.detectWindow(bytes)
            ?: throw IllegalStateException("CLD2 gave no answer for a window")
        if (!answer.reliable) return "UNKNOWN"
        val code = detector.code(answer.lang3[0])
        return if (code.isEmpty()) "UNKNOWN" else code
    }
}
