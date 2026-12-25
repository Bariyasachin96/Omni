package com.sachinbaria.easyvoice

// buildMixChunks, ported line for line from tts_engine_core.cpp. The rules it
// applies are Segmenter's; this file is the sequence they run in, and the
// sequence is the behaviour.
internal object MixChunker {

    private fun utf16LengthOf(text: String): Int = text.length

    private fun lastUtf16Units(text: String, want: Int): String {
        var start = text.length
        var units = 0
        while (start > 0 && units < want) {
            val cp = text.codePointBefore(start)
            val cost = Character.charCount(cp)
            if (units + cost > want) break
            units += cost
            // THE STEP IS THE CODE POINT'S OWN LENGTH, NOT ITS VALUE (2026-12-25).
            // `start -= cp` is the same number only while the text is ASCII: the
            // core's lastUtf16Units steps back to the code point's first byte
            // (tts_engine_core.cpp:929), and a supplementary character made this
            // subtract 119810 from a 50-unit string. It threw
            // StringIndexOutOfBoundsException on the two corpus cases whose
            // smart-number context holds U+1D400-block letters -- reachable only
            // with smartNumber on, which is why nothing had hit it before the
            // processDirect window, and why the window was written first.
            start -= cost
        }
        return text.substring(start)
    }

    private fun firstUtf16Units(text: String, want: Int): String {
        var at = 0
        var units = 0
        while (at < text.length && units < want) {
            val cp = text.codePointAt(at)
            val cost = Character.charCount(cp)
            if (units + cost > want) break
            units += cost
            at += cost
        }
        return text.substring(0, at)
    }

    fun build(
        sentences: List<String>,
        latinFallback: String,
        nonLatinFallback: String,
        modes: ReadingModes,
        neutralDefault: String,
        neutralType: Int,
        hints: String,
        isDual: Boolean = false,
    ): List<ChunkResult> {
        val result = ArrayList<ChunkResult>()
        val joined = StringBuilder()
        for (s in sentences) if (s.isNotEmpty()) { joined.append(s); joined.append(' ') }
        if (joined.isEmpty()) return result
        var fullText = joined.toString()

        // trim() -- ASCII space and control only, as String.trim() is.
        var textBegin = 0
        var textEnd = fullText.length
        while (textBegin < textEnd && fullText[textBegin].code <= 0x20) textBegin++
        while (textEnd > textBegin && fullText[textEnd - 1].code <= 0x20) textEnd--
        if (textBegin == textEnd) return result
        fullText = fullText.substring(textBegin, textEnd)

        // The two replaceAll calls: collapse Unicode whitespace to one space.
        run {
            val collapsed = StringBuilder(fullText.length)
            var prevWs = false
            var at = 0
            while (at < fullText.length) {
                val cp = fullText.codePointAt(at)
                val cpLen = Character.charCount(cp)
                if (Segmenter.isUnicodeWs(cp)) {
                    if (!prevWs) collapsed.append(' ')
                    prevWs = true
                } else {
                    collapsed.append(fullText, at, at + cpLen)
                    prevWs = false
                }
                at += cpLen
            }
            fullText = collapsed.toString()
        }

        // clsCLD2.b between them.
        if (FancyFold.needs(fullText)) fullText = FancyFold.normalize(fullText)
        if (fullText.isEmpty()) return result

        // q(): cut out the bidi controls.
        run {
            var cut = false
            val clean = StringBuilder(fullText.length)
            var at = 0
            while (at < fullText.length) {
                val cp = fullText.codePointAt(at)
                val cpLen = Character.charCount(cp)
                if (UnicodeData.inRanges(UnicodeData.bidiControl, cp)) cut = true
                else clean.append(fullText, at, at + cpLen)
                at += cpLen
            }
            if (cut) fullText = clean.toString()
        }
        if (fullText.isEmpty()) return result

        var segs: MutableList<TextSegment> = ArrayList()
        val endingClocks = ArrayList<Int>()
        var nativeClocksToCut: List<Int> = ArrayList()
        var cutEveryNativeClock = modes.numberMode == 0
        var nativeCut = 0

        while (true) {
            segs = ArrayList()
            val nativeAt = ArrayList<Int>()
            nativeCut = 0
            run {
                var bufStart = 0
                var bufKind = -1
                fun flushBuf(bufEnd: Int) {
                    if (bufKind == -1 || bufEnd <= bufStart) return
                    val buf = fullText.substring(bufStart, bufEnd)
                    if (bufKind == 1) Segmenter.splitByEmoji(buf, segs) else Segmenter.splitByNumber(buf, segs)
                }
                var i = 0
                while (i < fullText.length) {
                    val cp = fullText.codePointAt(i)
                    val cpLen = Character.charCount(cp)
                    if (modes.numberMode == 0 && cp >= 0x80 && Segmenter.isDecimalDigit(cp) &&
                        (cutEveryNativeClock || nativeClocksToCut.binarySearch(i) >= 0)) {
                        val clockLen = nativeClockLengthAt(fullText, i)
                        if (clockLen > 0) {
                            flushBuf(i)
                            while (nativeAt.size < segs.size) nativeAt.add(-1)
                            segs.add(TextSegment(asciiDigitsOf(fullText.substring(i, i + clockLen)), 3, ""))
                            nativeAt.add(i)
                            nativeCut++
                            i += clockLen
                            bufStart = i
                            bufKind = -1
                            continue
                        }
                    }
                    val kind = if (Segmenter.isLatinBufferCp(cp)) 0 else 1
                    if (bufKind != -1 && bufKind != kind) { flushBuf(i); bufStart = i }
                    bufKind = kind
                    i += cpLen
                }
                flushBuf(fullText.length)
                if (nativeCut > 0) while (nativeAt.size < segs.size) nativeAt.add(-1)
            }

            val nativeIn = ArrayList<MutableList<Int>>()
            run {
                val merged = ArrayList<TextSegment>(segs.size)
                var segIdx = 0
                val segCount = segs.size
                while (segIdx < segCount) {
                    var runText = segs[segIdx].text
                    val runType = segs[segIdx].type
                    var runEnd = segIdx + 1
                    while (runEnd < segCount && segs[runEnd].type != -1 &&
                        (segs[runEnd].type == runType || segs[runEnd].type == 0)) {
                        runText += segs[runEnd].text
                        runEnd++
                    }
                    if (nativeCut > 0) {
                        val list = ArrayList<Int>()
                        for (pieceIdx in segIdx until runEnd) if (nativeAt[pieceIdx] >= 0) list.add(nativeAt[pieceIdx])
                        nativeIn.add(list)
                    }
                    merged.add(TextSegment(runText, runType, ""))
                    segIdx = runEnd
                }
                segs = merged
            }
            if (segs.isEmpty()) return result

            if (modes.smartNumber) {
                val keywords = SegmenterRules.keywordsFor(hints)
                for (segPos in segs.indices) {
                    if (segs[segPos].type != 3) continue
                    val numberText = segs[segPos].text
                    var respace = SegmenterRules.isPhoneShaped(numberText)
                    if (!respace && keywords.isNotEmpty() && SegmenterRules.hasEnoughDigits(numberText)) {
                        var beforeUnits = 0
                        var firstBack = segPos
                        while (firstBack > 0 && beforeUnits < 48) { firstBack--; beforeUnits += utf16LengthOf(segs[firstBack].text) }
                        var before = StringBuilder()
                        for (backIdx in firstBack until segPos) before.append(segs[backIdx].text)
                        var beforeText = before.toString()
                        if (beforeUnits > 48) beforeText = lastUtf16Units(beforeText, 48)
                        var afterUnits = 0
                        var nextIdx = segPos + 1
                        val after = StringBuilder()
                        while (nextIdx < segs.size && afterUnits < 24) {
                            after.append(segs[nextIdx].text)
                            afterUnits += utf16LengthOf(segs[nextIdx].text)
                            nextIdx++
                        }
                        var afterText = after.toString()
                        if (afterUnits > 24) afterText = firstUtf16Units(afterText, 24)
                        respace = SegmenterRules.contextHasKeyword(SegmenterRules.lowerCaseRoot(beforeText), keywords) ||
                            SegmenterRules.contextHasKeyword(SegmenterRules.lowerCaseRoot(afterText), keywords)
                    }
                    if (respace) segs[segPos].text = SegmenterRules.respaceDigits(numberText, modes.smartNumberGroupSize)
                }
            }

            endingClocks.clear()
            if (modes.numberMode == 0) {
                for (clockIdx in segs.indices) {
                    if (segs[clockIdx].type != 3 || !isClockTimeText(segs[clockIdx].text)) continue
                    var textBefore = 0
                    var scan = clockIdx - 1
                    while (scan >= 0) {
                        val type = segs[scan].type
                        if (type != 3 && type != 4 && type != 5) { textBefore = type; break }
                        scan--
                    }
                    if (textBefore != 1 && textBefore != 2) continue
                    var textAfter = 0
                    scan = clockIdx + 1
                    while (scan < segs.size) {
                        val type = segs[scan].type
                        if (type != 3 && type != 4 && type != 5) { textAfter = type; break }
                        scan++
                    }
                    if (textAfter != textBefore) endingClocks.add(clockIdx)
                }
            }

            if (nativeCut == 0) break
            val stillCut = ArrayList<Int>()
            for (clockIdx in endingClocks) stillCut.addAll(nativeIn[clockIdx])
            if (stillCut.size == nativeCut) break
            stillCut.sort()
            nativeClocksToCut = stillCut
            cutEveryNativeClock = false
        }

        for (clockIdx in endingClocks) segs[clockIdx].type = 1

        val originalTypes = IntArray(segs.size) { segs[it].type }
        fun isTypedRun(type: Int) = type != 3 && type != 4 && type != 5
        fun typeBefore(segPos: Int): Int {
            var prevIdx = segPos - 1
            while (prevIdx >= 0) {
                val type = originalTypes[prevIdx]
                if (type != 3 && type != 4 && type != 5) return type
                prevIdx--
            }
            return 0
        }
        fun typeAnywhere(): Int {
            for (type in originalTypes) if (type != 3 && type != 4 && type != 5) return type
            return 0
        }
        fun surroundingType(segPos: Int): Int {
            var found = typeBefore(segPos)
            if (found == 0) found = typeAnywhere()
            if (found == 0) return neutralType
            return found
        }

        for (segPos in segs.indices) {
            val segType = originalTypes[segPos]
            if (isTypedRun(segType)) continue
            val typeMode = when (segType) {
                3 -> modes.numberMode
                4 -> modes.punctuationMode
                else -> modes.emojiMode
            }
            if (typeMode == 3) continue
            segs[segPos].type = if (typeMode == 0) surroundingType(segPos) else typeMode
        }

        for (seg in segs) {
            seg.lang = when (seg.type) {
                1 -> latinFallback
                2 -> nonLatinFallback
                3 -> modes.numberSpecific
                4 -> modes.punctuationSpecific
                5 -> modes.emojiSpecific
                else -> neutralDefault
            }
        }

        val punctuationApart = modes.punctuationMode != 0 && !modes.punctuationInFlow
        var mergePos = 0
        val segTotal = segs.size
        while (mergePos < segTotal) {
            var runText = segs[mergePos].text
            val runType = segs[mergePos].type
            val runLang = if (segs[mergePos].lang.isEmpty()) latinFallback else segs[mergePos].lang
            if (punctuationApart && originalTypes[mergePos] == 4) {
                result.add(ChunkResult(runLang, runText, runType))
                mergePos++
                continue
            }
            mergePos++
            while (mergePos < segTotal && segs[mergePos].type == runType &&
                !(punctuationApart && originalTypes[mergePos] == 4)) {
                runText += segs[mergePos].text
                mergePos++
            }
            result.add(ChunkResult(runLang, runText, runType))
        }
        return result
    }

    // A number segment that is nothing but clock times.
    private fun isClockTimeText(text: String): Boolean {
        var at = 0
        var end = text.length
        while (at < end && text[at].code <= 0x20) at++
        while (end > at && text[end - 1].code <= 0x20) end--
        if (at == end) return false
        fun asciiDigits(pos: IntArray): Int {
            var n = 0
            while (pos[0] < end && text[pos[0]] in '0'..'9') { pos[0]++; n++ }
            return n
        }
        val p = IntArray(1)
        p[0] = at
        while (true) {
            val hour = asciiDigits(p)
            if (hour < 1 || hour > 2 || p[0] >= end || text[p[0]] != ':') return false
            p[0]++
            if (asciiDigits(p) != 2) return false
            if (p[0] < end && text[p[0]] == ':') { p[0]++; if (asciiDigits(p) != 2) return false }
            if (p[0] == end) return true
            val separatorFrom = p[0]
            while (p[0] < end && text[p[0]] !in '0'..'9') {
                val c = text[p[0]].code
                if (c == ':'.code || !(Segmenter.isPosixSpace(c) || Segmenter.isAsciiPunct(c))) return false
                p[0]++
            }
            if (p[0] == separatorFrom || p[0] == end) return false
        }
    }

    // A clock time in a script's own digits: its length in chars, or 0.
    private fun nativeClockLengthAt(text: String, at: Int): Int {
        val before = if (at > 0) text.codePointBefore(at) else -1
        if (before >= 0 && (before == 0x3A || Segmenter.isLetterOrDigitForNumberEdge(before))) return 0
        var pos = at
        fun digits(): Int {
            var n = 0
            while (pos < text.length) {
                val cp = text.codePointAt(pos)
                if (Segmenter.digitValue(cp) < 0) break
                pos += Character.charCount(cp)
                n++
            }
            return n
        }
        val hour = digits()
        if (hour < 1 || hour > 2 || pos >= text.length || text[pos] != ':') return 0
        pos++
        if (digits() != 2) return 0
        if (pos < text.length && text[pos] == ':') { pos++; if (digits() != 2) return 0 }
        if (pos < text.length) {
            val after = text.codePointAt(pos)
            if (after == 0x3A || Segmenter.isLetterOrDigitForNumberEdge(after)) return 0
        }
        return pos - at
    }

    private fun asciiDigitsOf(text: String): String {
        val out = StringBuilder(text.length)
        var at = 0
        while (at < text.length) {
            val cp = text.codePointAt(at)
            val cpLen = Character.charCount(cp)
            val value = Segmenter.digitValue(cp)
            if (value >= 0) out.append(('0' + value)) else out.append(text, at, at + cpLen)
            at += cpLen
        }
        return out.toString()
    }
}
