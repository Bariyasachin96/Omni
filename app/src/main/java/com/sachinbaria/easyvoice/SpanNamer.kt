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
    // THE LANGUAGES OF A SHARED SCRIPT (tts_engine_core.cpp:2787-2810).
    //
    // canonicalLanguage folds the codes CLD2 and Android disagree about, so
    // that "he" and "iw" are one language when a slot is asked which languages
    // write it. languageSlot is which slot a code writes: 1..6 for a script
    // several languages share, 7..25 for a script one language is read in.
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

    // EVERY RUN NAMED (tts_engine_core.cpp:3381). A script one enabled language
    // writes is named run by run; a script two or more write is named sentence
    // by sentence over the whole utterance, which is nameSharedSentences.
    //
    // The shared branch is SharedSentences.name: over every text of the
    // utterance together, sentence by sentence.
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

    // The fold, then the walk, in the two shapes the app asks for
    // (tts_engine_core.cpp:3477). With `singleStops` and a fold of exactly one
    // UTF-16 unit the caller answers that case without spans, so they are not
    // computed. `forRecord` is processDirect's shape: the fold slot is empty
    // because the record already carries the text, which IS the fold there.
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

    // processDirect's records (mix and multilingual), for each chunk of type 0, 1
    // or 2 that is not empty: what foldAndSpansFlat(chunk, singleStops, true,
    // true) answers for it -- the fold slot as "" (the record carries the chunk's
    // text, which IS the fold: buildMixChunks folded it), then the triples, a
    // span covering the whole chunk as "" -- and nothing for any other chunk
    // (tts_engine_core.cpp:3510).
    //
    // Unlike foldAndSpansFlat one chunk at a time, the chunks' runs are named
    // TOGETHER: the chunks are one utterance, so a sentence of a shared script
    // that an English word or a number cuts into chunks is still one sentence,
    // named once, and the chunks in between are read for their sentence ends.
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

    // THE RECORD ARRAY THE SERVICE READS (tts_engine_core.cpp:1694-1723).
    //
    // processDirect answers a flat String array: for each chunk, the number of
    // fields that follow it, then type, "0" (the retired kind field), the chunk's
    // language and its text, and then -- for a chunk of type 0, 1 or 2 that is
    // not empty, when detection is on -- the fold and the span triples that
    // chunksSpansFlat answers for that same chunk. One element per field, which
    // is why nothing here is escaped or joined: the old packed string needed
    // U+001D/U+001E/U+001F escaped inside the text, and an unescaped U+001E once
    // cost the rest of the utterance.
    //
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
