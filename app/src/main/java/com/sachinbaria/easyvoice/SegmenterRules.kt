package com.sachinbaria.easyvoice

// The rules the segmenter applies around its splits, ported from
// tts_engine_core.cpp: clock times, phone-shaped numbers, digit re-spacing,
// String.toLowerCase(Locale.ROOT) and the smart-number keyword context.

internal object SegmenterRules {

    // AutoTTS c3.d0.b, used with Matcher.matches():
    //   Pattern.compile("[0-9]{1,2}:[0-9]{2}(:[0-9]{2})?")
    // ASCII digits only (that pattern carries no UNICODE_CASE flag), and
    // matches() means the whole string.
    fun looksLikeClockTime(text: String): Boolean {
        var at = 0
        fun digitsFrom(): Int {
            var n = 0
            while (at < text.length && Segmenter.digitValue(text.codePointAt(at)) >= 0) {
                at += Character.charCount(text.codePointAt(at)); n++
            }
            return n
        }
        val digits = digitsFrom()
        if (digits < 1 || digits > 2) return false
        if (at >= text.length || text[at] != ':') return false
        at++
        if (digitsFrom() != 2) return false
        if (at == text.length) return true
        if (text[at] != ':') return false
        at++
        return digitsFrom() == 2 && at == text.length
    }

    fun isPhoneShaped(raw: String): Boolean {
        var begin = 0
        var finish = raw.length
        while (begin < finish && raw[begin].code <= 0x20) begin++
        while (finish > begin && raw[finish - 1].code <= 0x20) finish--
        val text = raw.substring(begin, finish)
        if (text.isEmpty()) return false
        if (looksLikeClockTime(text)) return false
        var digits = 0; var run = 0; var longestRun = 0
        var sawComma = false; var sawDot = false; var sawCurrency = false
        var at = 0
        while (at < text.length) {
            val cp = text.codePointAt(at)
            val cpLen = Character.charCount(cp)
            when {
                Segmenter.isDecimalDigit(cp) -> { digits++; run++; if (run > longestRun) longestRun = run }
                cp == 0x2C -> { run = 0; sawComma = true }
                cp == 0x2E -> { run = 0; sawDot = true }
                cp == 0x25 || cp == 0x24 || Segmenter.isCurrencySymbol(cp) -> { run = 0; sawCurrency = true }
                else -> run = 0
            }
            at += cpLen
        }
        if (digits == 0) return false
        if (sawCurrency) return false
        if ((text.startsWith("+") || text.startsWith("00")) && digits >= 8) return true
        var body = text
        if (body[0] == '+' || body[0] == '-') body = body.substring(1)
        if (body.isNotEmpty() && Segmenter.digitValue(body.codePointAt(0)) == 0 && digits >= 5) return true
        if (!sawComma && !sawDot) {
            if (longestRun >= 7) return true
            val parts = ArrayList<String>()
            var current = StringBuilder()
            for (ch in body) {
                if (ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r' || ch == '-') {
                    if (current.isNotEmpty()) { parts.add(current.toString()); current = StringBuilder() }
                } else current.append(ch)
            }
            if (current.isNotEmpty()) parts.add(current.toString())
            if (parts.size >= 3 && digits >= 7) {
                var grouped = true
                for (part in parts) {
                    val cps = part.codePointCount(0, part.length)
                    if (cps < 2 || cps > 4) { grouped = false; break }
                    var p = 0
                    while (p < part.length) {
                        val cp = part.codePointAt(p)
                        if (Segmenter.digitValue(cp) < 0) { grouped = false; break }
                        p += Character.charCount(cp)
                    }
                    if (!grouped) break
                }
                if (grouped) return true
            }
        }
        return false
    }

    fun respaceDigits(text: String, groupSize: Int): String {
        val size = if (groupSize > 1) groupSize else 1
        val out = StringBuilder(text.length * 2)
        var run = 0
        var at = 0
        while (at < text.length) {
            val cp = text.codePointAt(at)
            val cpLen = Character.charCount(cp)
            if (Segmenter.digitValue(cp) >= 0) {
                if (run > 0 && run % size == 0) out.append(' ')
                run++
            } else run = 0
            out.append(text, at, at + cpLen)
            at += cpLen
        }
        return out.toString()
    }

    fun hasEnoughDigits(text: String): Boolean {
        var digits = 0
        var at = 0
        while (at < text.length) {
            val cp = text.codePointAt(at)
            if (Segmenter.isDecimalDigit(cp)) digits++
            else if (cp == 0x2C || cp == 0x2E || cp == 0x3A || cp == 0x25 || cp == 0x24) return false
            else if (Segmenter.isCurrencySymbol(cp)) return false
            at += Character.charCount(cp)
        }
        return digits >= 4
    }

    // String.toLowerCase(Locale.ROOT): the simple Lowercase_Mapping, U+0130's
    // one unconditional special mapping, and Final_Sigma.
    fun lowerCaseRoot(text: String): String {
        val cps = IntArray(text.codePointCount(0, text.length))
        var at = 0; var k = 0
        while (at < text.length) {
            val cp = text.codePointAt(at)
            cps[k++] = cp
            at += Character.charCount(cp)
        }
        val out = StringBuilder(text.length + 4)
        for (i in cps.indices) {
            val cp = cps[i]
            if (cp == 0x130) { out.append('i').appendCodePoint(0x307); continue }
            if (cp == 0x3A3) {
                var before = false
                var b = i
                while (b > 0) {
                    val c = cps[b - 1]
                    if (UnicodeData.inRanges(UnicodeData.caseIgnorable, c)) { b--; continue }
                    before = UnicodeData.inRanges(UnicodeData.cased, c); break
                }
                var after = false
                var f = i + 1
                while (f < cps.size) {
                    val c = cps[f]
                    if (UnicodeData.inRanges(UnicodeData.caseIgnorable, c)) { f++; continue }
                    after = UnicodeData.inRanges(UnicodeData.cased, c); break
                }
                out.appendCodePoint(if (before && !after) 0x3C2 else 0x3C3)
                continue
            }
            var lowered = cp
            if (cp in 0x41..0x5A) lowered = cp + 0x20
            else if (cp >= 0x80) lowered = cp + UnicodeData.valueOf(UnicodeData.lowerDelta, cp, 0)
            out.appendCodePoint(lowered)
        }
        return out.toString()
    }

    // Does the keyword start in a script written without spaces, where it can sit
    // inside a word? The six blocks AutoTTS named (Thai, Myanmar, Khmer, CJK,
    // Hangul, CJK compatibility) are replaced by the scripts themselves, derived
    // from Line_Break: a script is written without spaces when more than half of
    // its letters are (kUniNoSpaceScript). That covers the digits and signs of
    // those scripts too, and the scripts the blocks missed -- Tai Le, Tai Tham,
    // Tai Viet, New Tai Lue, Bopomofo, and every ideograph above U+9FFF.
    fun keywordMatchesAnywhere(keyword: String): Boolean {
        if (keyword.isEmpty()) return false
        return UnicodeData.inRanges(UnicodeData.noSpaceScript, keyword.codePointAt(0))
    }

    fun contextHasKeyword(text: String, keywords: List<String>): Boolean {
        if (text.isEmpty()) return false
        for (keyword in keywords) {
            var at = text.indexOf(keyword)
            if (at < 0) continue
            if (keywordMatchesAnywhere(keyword)) return true
            while (at >= 0) {
                val before = if (at > 0) text.codePointBefore(at) else -1
                val openBefore = before < 0 || !Segmenter.isLetter(before)
                val afterAt = at + keyword.length
                var openAfter = true
                if (afterAt < text.length) openAfter = !Segmenter.isLetter(text.codePointAt(afterAt))
                if (openBefore && openAfter) return true
                at = text.indexOf(keyword, at + 1)
            }
        }
        return false
    }

    // The keyword list for the enabled languages, rebuilt when the hint list
    // changes (J-48). One immutable list per hint string, swapped whole.
    @Volatile private var cachedHints: String? = null
    @Volatile private var cachedList: List<String> = emptyList()

    fun keywordsFor(hints: String): List<String> {
        val have = cachedHints
        if (have == hints) return cachedList
        val enabled = HashSet<String>()
        for (one in hints.split(',')) if (one.isNotEmpty()) enabled.add(one)
        val collected = ArrayList<String>()
        for (row in SmartNumberKeywords.ROWS) {
            val tag = row[0]
            if (tag != "*" && !enabled.contains(tag)) continue
            for (i in 1 until row.size) collected.add(row[i])
        }
        val list = collected.toList()
        cachedList = list
        cachedHints = hints
        return list
    }
}
