package com.sachinbaria.easyvoice

// THE SEGMENTER, ported from buildMixChunks in app/src/main/cpp/tts_engine_core.cpp.
//
// One utterance in, typed chunks out: trim, collapse whitespace, fold decorated
// letters, strip bidi controls, cut Latin from non-Latin, split numbers,
// punctuation and emoji, re-space phone-shaped and keyword-context digits, settle
// which clock times end a text, give every segment a type 0..5 and a language,
// merge neighbours of one type. AutoTTS 5.7.7.26 c3.d0.t is the specification and
// tools/verify/segmenter/run.sh is the proof: 202,176 cases, byte-identical.
//
// The Unicode data is UnicodeData (generated from the same UCD 18 the native core
// read), not Character: the answer must not change with the phone's Unicode
// version. tools/verify/unicode2/run.sh proves the two agree wherever the platform
// is new enough to know a code point.

internal class ReadingModes(
    var numberMode: Int = 0,
    var numberSpecific: String = "",
    var punctuationMode: Int = 0,
    var punctuationSpecific: String = "",
    var emojiMode: Int = 0,
    var emojiSpecific: String = "",
    var punctuationInFlow: Boolean = true,
    var smartNumber: Boolean = false,
    var smartNumberGroupSize: Int = 1,
)

internal class ChunkResult(var lang: String, var text: String, var type: Int)
internal class TextSegment(var text: String, var type: Int, var lang: String)

internal object Segmenter {

    // ---------------------------------------------------------------- predicates

    fun isLetter(cp: Int): Boolean {
        if (cp < 0x80) return (cp in 0x41..0x5A) || (cp in 0x61..0x7A)
        // THE PLATFORM'S CLASS FIRST, OUR TABLE WHERE THE PLATFORM HAS NO ANSWER
        // (2026-12-26). Character.isLetter is the class this table replicates - the
        // header says so - and it is on the phone and on the JVM. The fallback is the
        // one thing a direct class cannot do: it does not know a character added after
        // the Unicode version it carries, and says UNASSIGNED rather than "no".
        //
        // WHY THE FALLBACK IS SOUND, AND WHEN IT STOPS BEING SOUND: it works because
        // our table is Unicode 18 and newer than any phone's. If the tables are ever
        // regenerated from an older UCD, or the platform overtakes us, this check stops
        // being a fallback and becomes a silent truncation - the platform would answer
        // for a character it half-knows and we would never ask the table. Whoever moves
        // the UCD version moves this sentence with it.
        if (Character.getType(cp) == Character.UNASSIGNED.toInt()) return UnicodeData.inRanges(UnicodeData.letter, cp)
        return Character.isLetter(cp)
    }

    fun digitValue(cp: Int): Int {
        if (cp in 0x30..0x39) return cp - 0x30
        if (cp < 0x80) return -1
        // THE PLATFORM'S CLASS FIRST, OUR TABLE WHERE IT HAS NO ANSWER (2026-12-26).
        if (Character.getType(cp) != Character.UNASSIGNED.toInt()) return Character.digit(cp, 10)
        // kUniDigit: {lo, hi, value-at-lo}; the value runs with the code point.
        val t = UnicodeData.digit
        var a = 0
        var b = t.size / 3
        while (a < b) {
            val m = (a + b) ushr 1
            val lo = t[m * 3]
            val hi = t[m * 3 + 1]
            if (cp < lo) b = m else if (cp > hi) a = m + 1 else return t[m * 3 + 2] + (cp - lo)
        }
        return -1
    }

    fun isDecimalDigit(cp: Int): Boolean = digitValue(cp) >= 0
    fun isCurrencySymbol(cp: Int): Boolean =
        (cp in 0x20A0..0x20CF) || UnicodeData.inRanges(UnicodeData.currency, cp)
    // THE PLATFORM'S OWN TEST (2026-12-26): the table was generated from it, and
    // Character.isWhitespace answers the same on every code point of both releases.
    fun isJavaWhitespace(cp: Int): Boolean = Character.isWhitespace(cp)
    // KEPT OURS (2026-12-26). The platform class is android.icu.lang.UCharacter with
    // UProperty.EXTENDED_PICTOGRAPHIC | EMOJI_COMPONENT, and its answer is not ours:
    // measured against ICU 72.1 over every code point, 660 characters both sides know
    // answer differently, because Unicode 18's emoji-data is smaller than Unicode 15's
    // (U+2605 BLACK STAR is emoji in 15, not in 18). A swap would start or stop an emoji
    // run on those 660. The property constants also came in later ICU releases than the
    // one API 24 shipped.
    fun isEmoji(cp: Int): Boolean = UnicodeData.inRanges(UnicodeData.emoji, cp)
    // THE PLATFORM'S CLASS FIRST, OUR TABLE WHERE IT HAS NO ANSWER (2026-12-26).
    fun isMark(cp: Int): Boolean {
        val t = Character.getType(cp)
        if (t == Character.UNASSIGNED.toInt()) return UnicodeData.inRanges(UnicodeData.mark, cp)
        return t == Character.NON_SPACING_MARK.toInt() || t == Character.COMBINING_SPACING_MARK.toInt() ||
            t == Character.ENCLOSING_MARK.toInt()
    }

    fun isLatinBufferCp(cp: Int): Boolean =
        cp <= 0x024F || (cp in 0x1E00..0x1EFF) || (cp in 0x2000..0x206F) ||
        (cp in 0x20A0..0x20CF) || (cp in 0x2C60..0x2C7F) || (cp in 0xA720..0xA7FF) ||
        UnicodeData.inRanges(UnicodeData.latin, cp)

    fun isAsciiPunct(cp: Int): Boolean =
        (cp in 0x21..0x2F) || (cp in 0x3A..0x40) || cp == 0x5B || (cp in 0x5D..0x60) || (cp in 0x7B..0x7E)

    fun isPosixPunct(cp: Int): Boolean = isAsciiPunct(cp) || cp == 0x5C

    // Punctuation and the spaces between words: General_Category P* or Zs, from
    // the UCD, for every script. This used to be the block U+2000-206F, which
    // counted unassigned code points, format characters and the line separator as
    // punctuation, and missed the Arabic comma, the danda and every other script's
    // punctuation. A thin space between digit groups (U+2009) stays in, as it was.
    // THE PLATFORM'S CLASS FIRST, OUR TABLE WHERE IT HAS NO ANSWER (2026-12-26).
    fun isPunctOrSpace(cp: Int): Boolean {
        val t = Character.getType(cp)
        if (t == Character.UNASSIGNED.toInt()) return UnicodeData.inRanges(UnicodeData.punctSpace, cp)
        return t == Character.CONNECTOR_PUNCTUATION.toInt() || t == Character.DASH_PUNCTUATION.toInt() ||
            t == Character.START_PUNCTUATION.toInt() || t == Character.END_PUNCTUATION.toInt() ||
            t == Character.INITIAL_QUOTE_PUNCTUATION.toInt() || t == Character.FINAL_QUOTE_PUNCTUATION.toInt() ||
            t == Character.OTHER_PUNCTUATION.toInt() || t == Character.SPACE_SEPARATOR.toInt()
    }
    fun isPosixSpace(cp: Int): Boolean = cp == 0x20 || (cp in 0x09..0x0D)
    // TWO THINGS THE UCD TEST LOST (2026-12-24, found by tools/verify/portreplay).
    // Replacing the block with General_Category was right for the danda and the
    // Arabic comma, and it also moved two classes of character the core never
    // moved: the backslash became a punct run (the core keeps it out of an ASCII
    // punct run on purpose -- cpIsAsciiPunct excludes U+005C while cpIsPosixPunct
    // includes it), and U+200B..U+200F, U+2028..U+202E, U+2044, U+2052 and
    // U+2060..U+206F stopped being punct runs, because they are format
    // characters, not punctuation. Both change how a text is chunked, and the
    // replay window saw it on 14 of 1,776 cases: every one of them holds a
    // backslash or a zero-width joiner and nothing else. The UCD test stays for
    // every script's punctuation; these two keep the rest where the core had it.
    fun isPunctRun(cp: Int): Boolean =
        cp != 0x5C &&
            (isPunctOrSpace(cp) || isAsciiPunct(cp) || isPosixSpace(cp) || (cp in 0x2000..0x206F))
    fun isJavaSpace(cp: Int): Boolean = isJavaWhitespace(cp)
    fun isEmojiRunChar(cp: Int): Boolean = isEmoji(cp) || cp == 0x200D
    // AutoTTS counts three symbols as part of a number though Unicode calls them
    // symbols, not digits: degree (5°), multiplication (3×4), division (6÷2). The
    // table cannot justify it and the behaviour stays, so they are named here
    // rather than left as bare code points inside a boolean chain.
    private val numericSymbols = intArrayOf(0x00B0, 0x00D7, 0x00F7)

    fun isNumericCore(cp: Int): Boolean =
        isDecimalDigit(cp) || isCurrencySymbol(cp) || numericSymbols.contains(cp)
    fun isLetterOrDigitForNumberEdge(cp: Int): Boolean = isDecimalDigit(cp) || isLetter(cp)

    fun isUnicodeWs(cp: Int): Boolean =
        (cp in 0x09..0x0D) || cp == 0x20 || cp == 0x00A0 || cp == 0x2007 || cp == 0x202F || cp == 0xFEFF

    // ------------------------------------------------------------ emoji runs

    fun emojiRunLength(text: String, offset: Int, cp: Int, cpLen: Int): Int {
        val len = text.length
        if (cp == 0x23 || cp == 0x2A || (cp in 0x30..0x39)) {
            var at = offset + cpLen
            if (at < len) {
                var next = text.codePointAt(at)
                var nextLen = Character.charCount(next)
                if (next == 0xFE0F) {
                    at += nextLen
                    if (at >= len) return 0
                    next = text.codePointAt(at)
                    nextLen = Character.charCount(next)
                }
                if (next == 0x20E3) return at + nextLen - offset
            }
            return 0
        }
        if (isEmojiRunChar(cp)) return cpLen
        return 0
    }

    fun emojiRunLengthAt(text: String, offset: Int): Int {
        if (offset >= text.length) return 0
        val cp = text.codePointAt(offset)
        return emojiRunLength(text, offset, cp, Character.charCount(cp))
    }

    // ------------------------------------------------------- segment typing

    fun segmentTypeOf(text: String): Int {
        var allSpace = true; var allPunct = true; var allNumber = true; var allEmoji = true
        var sawDigit = false; var sawAny = false
        var at = 0
        val len = text.length
        while (at < len) {
            val cp = text.codePointAt(at)
            val cpLen = Character.charCount(cp)
            sawAny = true
            if (!isJavaSpace(cp)) allSpace = false
            if (!isPunctRun(cp)) allPunct = false
            if (isDecimalDigit(cp)) sawDigit = true
            else if (!(isNumericCore(cp) || isPunctOrSpace(cp) || isPosixPunct(cp) || isPosixSpace(cp))) allNumber = false
            if (allEmoji) {
                val emojiLen = emojiRunLength(text, at, cp, cpLen)
                if (emojiLen <= 0) allEmoji = false
                else if (emojiLen > cpLen) { at += emojiLen; continue }
            }
            at += cpLen
        }
        if (!sawAny) return 1
        if (allSpace) return 0
        if (allPunct) return 4
        if (allNumber && sawDigit) return 3
        if (allEmoji) return 5
        return 1
    }

    fun splitByPunct(text: String, out: MutableList<TextSegment>) {
        var at = 0; var prev = 0
        val len = text.length
        while (at < len) {
            val cp = text.codePointAt(at)
            if (!isPunctRun(cp)) { at += Character.charCount(cp); continue }
            val runStart = at
            var runAllSpace = true
            while (at < len) {
                val next = text.codePointAt(at)
                if (!isPunctRun(next)) break
                if (!isJavaSpace(next)) runAllSpace = false
                at += Character.charCount(next)
            }
            if (runStart != prev) {
                val piece = text.substring(prev, runStart)
                out.add(TextSegment(piece, segmentTypeOf(piece), ""))
            }
            val run = text.substring(runStart, at)
            out.add(TextSegment(run, if (runAllSpace) 0 else 4, ""))
            prev = at
        }
        if (prev < len) {
            val piece = text.substring(prev)
            out.add(TextSegment(piece, segmentTypeOf(piece), ""))
        }
    }

    fun matchNumberRun(text: String, start: Int, end: IntArray): Boolean {
        val len = text.length
        val before = if (start > 0) text.codePointBefore(start) else -1
        if (before >= 0 && isLetterOrDigitForNumberEdge(before)) return false
        var at = start
        var cp = text.codePointAt(at)
        var cpLen = Character.charCount(cp)
        if (cp == 0x2B || cp == 0x2D) {
            at += cpLen
            if (at >= len) return false
            cp = text.codePointAt(at)
            cpLen = Character.charCount(cp)
        }
        if (!isNumericCore(cp)) return false
        at += cpLen
        val coreEnd = at
        var bestEnd = -1
        var scan = at
        while (scan < len) {
            val scanCp = text.codePointAt(scan)
            if (!(isNumericCore(scanCp) || isPosixSpace(scanCp) || isAsciiPunct(scanCp))) break
            scan += Character.charCount(scanCp)
            if (isNumericCore(scanCp)) bestEnd = scan
        }
        val endAt = if (bestEnd > 0) bestEnd else coreEnd
        if (endAt < len && isLetterOrDigitForNumberEdge(text.codePointAt(endAt))) return false
        end[0] = endAt
        return true
    }

    fun splitByNumber(text: String, out: MutableList<TextSegment>) {
        var at = 0; var prev = 0
        val len = text.length
        val end = IntArray(1)
        while (at < len) {
            if (matchNumberRun(text, at, end)) {
                if (at != prev) splitByPunct(text.substring(prev, at), out)
                out.add(TextSegment(text.substring(at, end[0]), 3, ""))
                prev = end[0]
                at = prev
                continue
            }
            at += Character.charCount(text.codePointAt(at))
        }
        if (prev < len) splitByPunct(text.substring(prev), out)
    }

    fun splitByEmoji(text: String, out: MutableList<TextSegment>) {
        var at = 0; var prev = 0
        val len = text.length
        while (at < len) {
            val cp = text.codePointAt(at)
            val startLen = emojiRunLength(text, at, cp, Character.charCount(cp))
            if (startLen <= 0) { at += Character.charCount(cp); continue }
            val runStart = at
            while (at < len) {
                val nextLen = emojiRunLengthAt(text, at)
                if (nextLen <= 0) break
                at += nextLen
            }
            if (runStart != prev) out.add(TextSegment(text.substring(prev, runStart), 2, ""))
            out.add(TextSegment(text.substring(runStart, at), 5, ""))
            prev = at
        }
        if (prev < len) out.add(TextSegment(text.substring(prev), 2, ""))
    }
}
