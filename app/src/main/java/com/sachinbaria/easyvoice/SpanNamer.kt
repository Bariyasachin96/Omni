package com.sachinbaria.easyvoice

// Naming one script run, ported from nameRunAlone: the three answers that come before CLD2, then CLD2's own. CODE_NOTES, SPANNAMER SLICE QR.
internal object SpanNamer {

    fun nameRunAlone(
        text: CharSequence,
        run: ScriptRun,
        hints: HintState,
        detector: Detector,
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

    // Invalid UTF-8 becomes a space; the original array comes back when nothing needs replacing. CODE_NOTES, SPANNAMER SLICE QS.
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
    // canonicalLanguage folds the codes CLD2 and Android disagree about; languageSlot is which slot a code writes. CODE_NOTES, SPANNAMER SLICE QT.
    fun canonicalLanguage(c: String): String = when (c) {
        "he" -> "iw"
        "tl" -> "fil"
        "jw" -> "jv"
        "nb", "nn" -> "no"
        "in" -> "id"
        "ji" -> "yi"
        "zh-Hant" -> "zh"
        "sr-ME" -> "sr"
        else -> c
    }

    fun languageSlot(code: String): Int {
        val c = canonicalLanguage(code)
        for (row in SharedTables.LANGS) if (c == row.code) return row.slot
        val i = FixedSlots.SCRIPT_FIXED_LANG.indexOf(c)
        if (i >= 0) return FixedSlots.SCRIPT_FIXED_FIRST + i
        if (c == "yi") return 9   // Yiddish: the Hebrew script
        return -1
    }

    // The enabled codes that write `slot`, one per language, in the order they
    // were enabled -- which is the order the tie-breaks read.
    fun slotLanguages(slot: Int, enabled: List<String>): List<String> {
        val out = ArrayList<String>()
        for (code in enabled) {
            val c = canonicalLanguage(code)
            if (languageSlot(c) != slot) continue
            var seen = false
            for (x in out) if (canonicalLanguage(x) == c) seen = true
            if (!seen) out.add(code)
        }
        return out
    }

    // One enabled language names run by run; two or more name sentence by sentence through SharedSentences.name. CODE_NOTES, SPANNAMER SLICE QU.
    fun nameSpanTexts(texts: MutableList<SpanText>, hints: HintState, detector: Detector) {
        val slotLangs = Array(7) { emptyList<String>() }
        for (s in 1..6) slotLangs[s] = slotLanguages(s, hints.codes)
        for (t in texts) {
            if (!t.named) continue
            t.pieces.clear()
            for (r in t.runs.indices) t.pieces.add(ArrayList())
            for (r in t.runs.indices) {
                val run = t.runs[r]
                if (run.script in 1..6 && slotLangs[run.script].size >= 2) continue
                t.pieces[r].add(Pair(run.start + run.length, nameRunAlone(t.text, run, hints, detector)))
            }
        }
        for (s in 1..6) if (slotLangs[s].size >= 2) SharedSentences.name(texts, s, slotLangs[s], hints, detector)
    }

    // The spans of one text, flattened as the app carries them
    // (tts_engine_core.cpp:3458).
    fun languageSpansFlat(
        text: CharSequence,
        hints: HintState,
        blankWhole: Boolean = false,
        detector: Detector,
    ): List<String> {
        val t = SpanText(text)
        t.named = true
        Spans.scanScriptRuns(text, t.runs)
        nameSpanTexts(arrayListOf(t), hints, detector)
        return Spans.spanTriples(t, blankWhole)
    }

    // The fold then the walk, in the two shapes the app asks for; `forRecord` carries the text as the fold. CODE_NOTES, SPANNAMER SLICE QV.
    fun foldAndSpansFlat(
        text: String,
        singleStops: Boolean,
        alreadyFolded: Boolean,
        forRecord: Boolean,
        hints: HintState,
        detector: Detector,
    ): List<String> {
        val fold = !alreadyFolded && FancyFold.needs(text)
        val folded = if (fold) FancyFold.normalize(text) else text
        var units = 0
        var i = 0
        while (i < folded.length && units < 2) {
            val cp = Character.codePointAt(folded, i)
            units += if (cp >= 0x10000) 2 else 1
            i += Character.charCount(cp)
        }
        val flat = ArrayList<String>()
        if (forRecord) flat.add("") else flat.add(folded)
        if (!(singleStops && units == 1)) flat.addAll(languageSpansFlat(folded, hints, forRecord, detector))
        return flat
    }

    // The chunks of one utterance are named together, so a sentence cut by an English word is still one sentence. CODE_NOTES, SPANNAMER SLICE QW.
    fun chunksSpansFlat(
        chunks: List<ChunkResult>,
        singleStops: Boolean,
        hints: HintState,
        detector: Detector,
    ): List<List<String>> {
        val out = ArrayList<ArrayList<String>>(chunks.size)
        for (i in chunks.indices) out.add(ArrayList())
        val texts = ArrayList<SpanText>(chunks.size)
        for (c in chunks) texts.add(SpanText(c.text))
        for (i in chunks.indices) {
            val c = chunks[i]
            if (c.type < 0 || c.type > 2 || c.text.isEmpty()) continue
            out[i].add("")
            // With singleStops a single unit is answered without spans, the same
            // rule foldAndSpansFlat applies.
            var units = 0
            var at = 0
            while (at < c.text.length && units < 2) {
                val cp = Character.codePointAt(c.text, at)
                units += if (cp >= 0x10000) 2 else 1
                at += Character.charCount(cp)
            }
            if (singleStops && units == 1) continue
            texts[i].named = true
            Spans.scanScriptRuns(texts[i].text, texts[i].runs)
        }
        nameSpanTexts(texts, hints, detector)
        for (i in texts.indices) {
            if (!texts[i].named) continue
            out[i].addAll(Spans.spanTriples(texts[i], true))
        }
        return out
    }

    // One element per field, so nothing is escaped or joined; the retired packed string needed the separators escaped. CODE_NOTES, SPANNAMER SLICE QX.
    // `detect` IS A PARAMETER BECAUSE THE C++ READS IT FROM ITS OWN STATE. The
    // core takes it from the reading settings processDirect snapshots; this
    // function has no process state to read, so the caller hands it over. It is
    // required rather than defaulted: with the flag wrong the array is the other
    // shape -- a record with no fold and no spans -- and a default would let a
    // caller that forgot it produce that shape silently. The dual path is this
    // function with detect = false: buildMixChunks(isDual = true) makes the
    // chunks, and the core writes no extras for them either.
    fun processDirectRecords(
        chunks: List<ChunkResult>,
        singleStops: Boolean,
        hints: HintState,
        detector: Detector = Detectors.cld2,
        detect: Boolean,
    ): List<String> {
        val spans = if (detect) chunksSpansFlat(chunks, singleStops, hints, detector) else null
        val flat = ArrayList<String>()
        for (i in chunks.indices) {
            val c = chunks[i]
            // The same three conditions the core applies before it attaches a
            // chunk's spans: detection on, a type the caller detects, text to
            // detect in.
            val extra = if (spans != null && c.type >= 0 && c.type <= 2 && c.text.isNotEmpty()) spans[i] else null
            val n = 4 + (extra?.size ?: 0)
            flat.add(n.toString())
            flat.add(c.type.toString())
            flat.add("0")               // the retired kind field
            flat.add(c.lang)
            flat.add(c.text)
            if (extra != null) flat.addAll(extra)
        }
        return flat
    }

}
