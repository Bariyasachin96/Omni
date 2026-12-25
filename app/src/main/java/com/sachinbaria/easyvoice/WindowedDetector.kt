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

    // THE WINDOWED DRIVER (tts_engine_core.cpp:2418, detectWindowed).
    //
    // 64-CHARACTER WINDOWS over the UTF-16 text, walked from the front: ask CLD2
    // about each window, and the first answer wins if it is usable -- any answer
    // when advanced detection is off, else only an answer that is a language the
    // caller has. When the answer is not usable, the window's first letter decides
    // through the script family, and when that has nothing to say either, the walk
    // moves on by the whole window. If no window answered and advanced detection is
    // on, the WHOLE TEXT's first letter gets the same fallback; the result is that,
    // or "UNKNOWN".
    //
    // The sets come in as parameters rather than out of a global: the core reads
    // them from setDetectSets under a mutex, and the port has no such global yet --
    // when the setter is ported it will hand its two sets here. The gate passes the
    // same two sets the recorder did: enabled is the case's own language list, and
    // okIso3 is those codes as ISO3.
    fun detectWindowed(chars: CharSequence, textLen: Int,
                       latinFallback: String, nonLatinFallback: String, disableAdvanced: Boolean,
                       okIso3: Set<String>, enabled: Set<String>,
                       iso3Of: (String) -> String,
                       detector: Detector = Detectors.cld2, log: StringBuilder? = null): String {
        var result = "UNKNOWN"
        var done = false
        var winStart = 0
        // Once per decision, not once per window: the mask is a property of the set.
        val gateMask = Families.gatesOf(enabled)
        while (winStart < textLen && !done) {
            val windowEndRaw = winStart + 64
            val windowEnd = if (windowEndRaw < textLen) windowEndRaw else textLen
            val windowUtf8 = Wtf8.encode(chars, winStart, windowEnd)
            if (log != null) {
                val snippetLen = if (windowEnd - winStart < 30) windowEnd - winStart else 30
                log.append("[CLD2] cld2DetectWindow windowLen=").append(windowEnd - winStart)
                    .append(" latFall=").append(latinFallback)
                    .append(" nonLatFall=").append(nonLatinFallback)
                    .append(" isDisableAdv=").append(if (disableAdvanced) "true" else "false")
                    .append(" snip='").append(chars, winStart, winStart + snippetLen).append("'\n")
            }
            val detectedLang = detectWindowLang(windowUtf8, detector)
            val answered = detectedLang.isNotEmpty() && detectedLang != "UNKNOWN"
            if (log != null) {
                log.append("[CLD2] cld2DetectWindow rawOut='")
                    .append(if (answered) detectedLang else "UNKNOWN")
                    .append('|').append(chars, winStart, windowEnd)
                    .append("' \u2192 result=").append(if (answered) detectedLang else "null").append('\n')
            }
            if (answered) {
                if (disableAdvanced) { result = detectedLang; done = true; break }
                if (okIso3.contains(iso3Of(detectedLang))) { result = detectedLang; done = true; break }
                val windowFirstCp = Detection.firstValidCodePoint(chars, winStart, windowEnd)
                if (windowFirstCp != -1) {
                    val scriptLang = scriptLangForCp(windowFirstCp, enabled, okIso3, gateMask, iso3Of, log)
                    if (scriptLang.isNotEmpty()) { result = scriptLang; done = true; break }
                }
            }
            winStart = windowEndRaw
        }
        if (!done && !disableAdvanced) {
            val firstCp = Detection.firstValidCodePoint(chars, 0, textLen)
            if (firstCp != -1) {
                val scriptLang = scriptLangForCp(firstCp, enabled, okIso3, gateMask, iso3Of, log)
                if (scriptLang.isNotEmpty()) result = scriptLang
            }
        }
        return result
    }

    // scriptLangForCpFiltered (tts_engine_core.cpp:2122): the okIso3 selection when
    // nothing is enabled, the enabled-set selection otherwise, and the [SCRIPT] line
    // when there is a log to put it in. The hex is unpadded lowercase, as %x is.
    private fun scriptLangForCp(cp: Int, enabled: Set<String>, okIso3: Set<String>,
                                gateMask: Int, iso3Of: (String) -> String,
                                log: StringBuilder?): String {
        val res = if (enabled.isEmpty()) FamilySelection.select(cp, okIso3, iso3Of)
                  else Families.resolve(cp, enabled, gateMask)
        if (log != null) {
            log.append("[SCRIPT] a.e cp=U+").append(Integer.toHexString(cp))
                .append(" \u2192 ").append(if (res.isEmpty()) "null" else res).append('\n')
        }
        return res
    }
}
