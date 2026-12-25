package com.sachinbaria.easyvoice

// NAMING ONE SCRIPT RUN: the language a run of one script is read in.
//
// Ported from nameRunAlone (tts_engine_core.cpp:2595). Three answers come
// before the detector is asked at all:
//
//   script 0    nothing classified (digits, ASCII punctuation, spaces, emoji):
//               "un", or the first enabled LATIN language when there is one.
//               That is why a bare number is read in the Latin voice.
//   slots 7..25  SCRIPT_FIXED_LANG, the scripts CLD2 has no model for.
//   slots 34..63 kUniFixedSlotLang, CLD2's own answer for these is "un" or a
//               private tag, so the language is the script's.
//
// Everything else is CLD2's: the run's bytes, cleaned of anything that is not
// UTF-8, at most 1024 of them, with the per-script hint the language list
// derived. The answer is kept only if the user has that language enabled;
// otherwise the first rank of the three-answer summary that is enabled, and
// otherwise the script's fallback. Getting that order wrong changes the voice
// of a span, which is what the whole port is for.
//
// NOT PORTED HERE: the core's thread-local answer cache (cld2Cache). It is a
// cache, not a decision: with it the same bytes and hint answer the same
// language, and without it they answer the same language more slowly. It comes
// back with the call site, where the cost is measurable.
internal object SpanNamer {

    fun nameRunAlone(
        text: CharSequence,
        run: ScriptRun,
        hints: HintState,
        detector: Detector = Detectors.cld2,
    ): String {
        val script = run.script
        if (script == 0) {
            var lang = "un"
            if (hints.codes.isNotEmpty()) {
                val latinFallback = ScriptHints.fallbackOf(hints, 1)
                if (latinFallback != detector.unknown) lang = detector.code(latinFallback)
            }
            return lang
        }
        FixedSlots.tableLang(script)?.let { return it }

        // At most 1024 bytes of the run, and never half a character: the
        // native walk steps back over continuation bytes until it is on one.
        val all = Wtf8.encode(text, run.start, run.start + run.length)
        var detectBytes = all.size
        if (detectBytes > 1024) {
            detectBytes = 1024
            while (detectBytes > 0 && (all[detectBytes].toInt() and 0xC0) == 0x80) detectBytes--
        }
        val bytes = clean(all, detectBytes)

        val hint = if (hints.codes.isEmpty()) detector.unknown else ScriptHints.hintOf(hints, script)
        val answer = detector.detect(bytes, hint) ?: return "un"
        var lang = detector.code(answer.lang)
        if (hints.codes.isEmpty() || hints.codes.any { it == lang }) return lang

        // The top answer is a language the user does not have. The three-rank
        // summary is asked next: a rank counts only when it is a real language
        // and covers at least one percent of the text.
        for (rank in 0 until 3) {
            val candidate = answer.lang3[rank]
            if (candidate == detector.unknown) continue
            if (answer.percent3[rank] < 1) continue
            val other = detector.code(candidate)
            if (other.isEmpty() || other == "un") continue
            if (hints.codes.none { it == other }) continue
            return other
        }
        val fallback = ScriptHints.fallbackOf(hints, script)
        if (fallback != detector.unknown) {
            val code = detector.code(fallback)
            if (code.isNotEmpty()) return code
        }
        return lang
    }

    // cld2Bytes (tts_engine_core.cpp:2170): every byte that does not begin or
    // continue a valid UTF-8 sequence becomes a space. The core does this in
    // place and only when it finds something to replace; this returns the
    // original array when there is nothing to replace.
    fun clean(bytes: ByteArray, n: Int): ByteArray {
        // The answer is exactly n bytes. The core cleans a buffer it already
        // truncated; here the truncation is the first thing this does, or a run
        // longer than 1024 bytes hands the detector the tail the core cut off.
        val buf = if (n == bytes.size) bytes else bytes.copyOf(n)
        fun cont(at: Int) = at < n && (buf[at].toInt() and 0xC0) == 0x80
        var copied: ByteArray? = null
        var i = 0
        while (i < n) {
            val c = buf[i].toInt() and 0xFF
            var len = 0
            if (c < 0x80) len = 1
            else if (c in 0xC2..0xDF) len = if (cont(i + 1)) 2 else 0
            else if (c in 0xE0..0xEF) {
                val d = if (i + 1 < n) buf[i + 1].toInt() and 0xFF else 0
                val ok2 = if (c == 0xE0) d in 0xA0..0xBF else d in 0x80..0xBF
                len = if (ok2 && cont(i + 2)) 3 else 0
            } else if (c in 0xF0..0xF4) {
                val d = if (i + 1 < n) buf[i + 1].toInt() and 0xFF else 0
                val ok2 = when {
                    c == 0xF0 -> d in 0x90..0xBF
                    c == 0xF4 -> d in 0x80..0x8F
                    else -> d in 0x80..0xBF
                }
                len = if (ok2 && cont(i + 2) && cont(i + 3)) 4 else 0
            }
            if (len != 0) { i += len; continue }
            if (copied == null) copied = buf.copyOf()
            copied[i] = 0x20
            i++
        }
        return copied ?: buf
    }
}
