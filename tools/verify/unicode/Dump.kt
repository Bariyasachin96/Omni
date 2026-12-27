package com.sachinbaria.easyvoice

// THE KOTLIN'S OWN ANSWERS, one line per code point, for reference.py.
//
// Every column is a call into the app's shipped Kotlin, never a copy of it:
//   fold      FancyFold.fold            (clsCLD2.a's table, then UnicodeData.fold)
//   emoji     Segmenter.isEmoji
//   letter    Segmenter.isLetter
//   slot      Spans.scriptSlot          (the span walk's classifyScript)
//   latinbuf  Segmenter.isLatinBufferCp (buildMixChunks' buffer split)
//   bidi      UnicodeData.bidiControl   (the table MixChunker's strip reads)
//   attach    UnicodeData.attach        (the core's kUniAttach; nothing reads it yet)
//
// AND THE LAST FOUR ARE THE TABLES THEMSELVES, not the functions that read them.
// mark, digit, punctSpace and currency are asked through Segmenter, which asks the
// PLATFORM first and falls back to the table only where the platform says
// UNASSIGNED - the owner's decision of 2026-12-26. So the function's answer cannot
// be compared with the UCD on a JVM at all: it is the platform's answer wherever
// the platform has one. The TABLE can be, and nothing compared it with the UCD
// before 2026-12-27: gen_tables.py --check proves the tables match their generator,
// and nothing proved the generator matches the UCD.
//
// The first line names the Unicode version UnicodeData was generated from, so the
// harness can hold it to the UCD it is measured against (reference.py checks it).
fun main() {
    val out = StringBuilder(1 shl 20)
    out.append("#kotlin-unicode\t").append(UnicodeData.VERSION).append('\n')
    var cp = 0
    while (cp < 0x110000) {
        if (cp in 0xD800..0xDFFF) { cp++; continue }
        out.append(Integer.toHexString(cp)).append('\t')
        out.append(Integer.toHexString(FancyFold.fold(cp))).append('\t')
        out.append(if (Segmenter.isEmoji(cp)) '1' else '0').append('\t')
        out.append(if (Segmenter.isLetter(cp)) '1' else '0').append('\t')
        out.append(Spans.scriptSlot(cp)).append('\t')
        out.append(if (Segmenter.isLatinBufferCp(cp)) '1' else '0').append('\t')
        out.append(if (UnicodeData.inRanges(UnicodeData.bidiControl, cp)) '1' else '0').append('\t')
        out.append(UnicodeData.valueOf(UnicodeData.attach, cp, -1)).append('\t')
        out.append(if (UnicodeData.inRanges(UnicodeData.mark, cp)) '1' else '0').append('\t')
        out.append(if (UnicodeData.valueOf(UnicodeData.digit, cp, -1) >= 0) '1' else '0').append('\t')
        out.append(if (UnicodeData.inRanges(UnicodeData.punctSpace, cp)) '1' else '0').append('\t')
        out.append(if (UnicodeData.inRanges(UnicodeData.currency, cp)) '1' else '0').append('\t')
        out.append(if (UnicodeData.inRanges(UnicodeData.cased, cp)) '1' else '0').append('\t')
        out.append(UnicodeData.valueOf(UnicodeData.lowerDelta, cp, 0)).append('\n')
        if (out.length > (1 shl 20)) { print(out); out.setLength(0) }
        cp++
    }
    print(out)
}
