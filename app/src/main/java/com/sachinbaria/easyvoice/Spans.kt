package com.sachinbaria.easyvoice

// THE SCRIPT OF ONE CHARACTER, for the span walk.
//
// libcld2's getLanguageSpans classifies each character into a script slot and
// then groups runs of the same slot. This is that classification, and it is the
// first piece of the span walk to come across.
//
// A letter below U+0080 is Latin - the folded byte is in A-Z - and anything else
// below U+0080 carries no script information, which is why a digit or a space
// never starts a run. Above ASCII the slot comes from the generated table
// (UnicodeData.spanSlot): a character takes its Script's slot, and a
// Common/Inherited one the single slot its Script_Extensions names, or none. That
// is why the danda stays neutral - a dozen scripts write it, so it names none.
internal data class ScriptRun(val start: Int, val length: Int, val script: Int)

// A text whose runs are named: `named` false for one that only lies between
// others (a number or punctuation chunk of processDirect), read only for its
// sentence ends; `pieces` per run: where each piece of it ends, and its language.
internal class SpanText(
    val text: CharSequence,
    var named: Boolean = false,
    val runs: MutableList<ScriptRun> = ArrayList(),
    val pieces: MutableList<MutableList<Pair<Int, String>>> = ArrayList(),
)

internal object Spans {

    fun scriptSlot(cp: Int): Int {
        if (cp < 0x80) {
            val folded = cp and 0x5F
            return if (folded in 0x41..0x5A) 1 else -1
        }
        return UnicodeData.valueOf(UnicodeData.spanSlot, cp, -1)
    }

    // Runs of one script. A character with no script of its own - a space, a
    // digit, the danda - stays in the run it is in; a character whose script
    // differs from the run's starts a new run. Offsets are UTF-16 indices, not
    // the core's byte offsets: the text is already decoded here, so the whole
    // UTF-8 decoder the core carries (with its overlong-sequence handling for
    // modified UTF-8) has nothing to do and does not come across.
    fun scanScriptRuns(text: CharSequence, runs: MutableList<ScriptRun>) {
        val len = text.length
        var spanStart = 0
        var curScript = 0
        var i = 0
        while (i < len) {
            val cp = Character.codePointAt(text, i)
            val cpLen = Character.charCount(cp)
            var script = scriptSlot(cp)
            if (script < 0) script = curScript
            else if (curScript != 0 && script != curScript) {
                if (i - spanStart >= 1) runs.add(ScriptRun(spanStart, i - spanStart, curScript))
                spanStart = i
            }
            i += cpLen
            curScript = script
        }
        if (len - spanStart >= 1) runs.add(ScriptRun(spanStart, len - spanStart, curScript))
    }

    // The characters that end a sentence, from the core's own list: the ASCII
    // stop, the Arabic ones, the danda and the double danda, and the CJK and
    // fullwidth forms.
    private val SENTENCE_END = intArrayOf(
        0x0A, 0x21, 0x2E, 0x3B, 0x3F, 0x61B, 0x61F, 0x6D4, 0x964, 0x965,
        0x3002, 0xFF01, 0xFF1F)

    fun isSentenceEnd(cp: Int): Boolean {
        for (mark in SENTENCE_END) if (cp == mark) return true
        return false
    }

    // Does a sentence end stand between run `a` of text `ta` and run `b` of text
    // `tb`? Within one text it is the gap between them; across texts it is the
    // tail of the first, every text between, and the head of the last. A shared
    // script split into sentences asks exactly this.
    fun sentenceEndBetween(texts: List<SpanText>, ta: Int, a: Int, tb: Int, b: Int): Boolean {
        fun scan(t: CharSequence, from: Int, to: Int): Boolean {
            var i = from
            val end = if (to > t.length) t.length else to
            while (i < end) {
                val cp = Character.codePointAt(t, i)
                if (isSentenceEnd(cp)) return true
                i += Character.charCount(cp)
            }
            return false
        }
        val ra = texts[ta].runs[a]
        val rb = texts[tb].runs[b]
        if (ta == tb) return scan(texts[ta].text, ra.start + ra.length, rb.start)
        if (scan(texts[ta].text, ra.start + ra.length, texts[ta].text.length)) return true
        for (t in ta + 1 until tb) if (scan(texts[t].text, 0, texts[t].text.length)) return true
        return scan(texts[tb].text, 0, rb.start)
    }

    // THE NAMED RUNS AS THE APP CARRIES THEM: lang, latin flag, text, flattened.
    //
    // Pure text surgery over what the naming left, which is why it is the one
    // piece of the walk that can be judged with no detector in the process. A
    // piece that continues the span before it, with the same language and the
    // same flag, is merged into it; past 128 spans the last one stretches,
    // because a caller reads a fixed number of triples and dropping the tail
    // would silently lose text.
    //
    // `latin` is the run's script, not the language: script 1 is Latin and
    // script 0 is "nothing classified" (a digit, a space, an emoji), and both
    // carry the flag. That is why a bare number is read in the Latin voice.
    //
    // Offsets here are UTF-16 indices, as everywhere else in this port. The
    // core works in UTF-8 bytes and the difference is invisible only while the
    // text is ASCII, so the window that judges this function converts the
    // corpus's byte offsets and fails loudly when the two disagree.
    fun spanTriples(t: SpanText, blankWhole: Boolean): List<String> {
        class Span(var start: Int, var len: Int, val lang: String, val latin: Boolean)
        val spans = ArrayList<Span>()
        val maxSpans = 128
        fun push(start: Int, len: Int, lang: String, latin: Boolean) {
            val last = if (spans.isEmpty()) null else spans[spans.size - 1]
            if (last != null && last.start + last.len == start && last.latin == latin && last.lang == lang) {
                last.len += len
                return
            }
            if (spans.size >= maxSpans) {
                if (last != null) last.len = (start + len) - last.start
                return
            }
            spans.add(Span(start, len, lang, latin))
        }
        for (r in t.runs.indices) {
            val run = t.runs[r]
            val latin = run.script == 1 || run.script == 0
            var at = run.start
            if (r < t.pieces.size) for (piece in t.pieces[r]) {
                if (piece.first > at) push(at, piece.first - at, piece.second, latin)
                at = piece.first
            }
        }
        val text = t.text
        val total = text.length
        val flat = ArrayList<String>(spans.size * 3)
        for (span in spans) {
            if (span.start < 0) continue
            if (total <= span.start) continue
            var len = span.len
            if (span.start + len > total) len = total - span.start
            if (len < 1) continue
            flat.add(span.lang)
            flat.add(if (span.latin) "1" else "0")
            if (blankWhole && span.start == 0 && len == total) flat.add("") else
                flat.add(text.subSequence(span.start, span.start + len).toString())
        }
        return flat
    }

}
