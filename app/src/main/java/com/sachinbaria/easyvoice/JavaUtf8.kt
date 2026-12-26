package com.sachinbaria.easyvoice

// THE TEXT processDirect READS, AS String.getBytes(UTF_8) WROTE IT (2026-12-26).
//
// The core's processDirect took a String and encoded it with javaUtf8Bytes
// (tts_engine_core.cpp:1558, used at 1671): real UTF-8, U+0000 as one 0x00, a
// supplementary character as four bytes, and **a surrogate with no partner as
// '?'**, which the owner chose on 2026-10-01 because that is what the JDK and
// Android's libcore write for malformed input. Every chunk the core built was
// cut from those bytes.
//
// The port takes the String directly, so it was the first version of this
// program to see an unpaired surrogate at all - and it did the worst thing with
// it. A lone surrogate is not a Latin character, so MixChunker made it a
// non-Latin buffer of its own, gave it the non-Latin fallback as its language,
// and cut one record into three. Measured: oldnewreplay compares the port
// against the recorded core, and every one of the 36 P/Q rows of the four
// corpus texts that carry an unpaired surrogate differed, in all 8 language
// sets - 1,152 answers (tools/verify/oldnewreplay/DECISIONS.md, F1). The
// recording has one record with a '?' in it; the port had three with a Hindi
// one in the middle.
//
// WHY NOT WTF-8. Wtf8.encode, which the span walk uses, keeps a lone surrogate
// as a three-byte sequence - correct for that path, because the core's span
// walk read UTF-16 units and kept them (tts_engine_core.cpp:1775). The two
// paths are different on purpose and this file is only the processDirect one.
//
// WHY NOT SEND A LONE SURROGATE TO THE ENGINE EITHER WAY. Whatever reads a
// record next encodes it, and a UTF-8 encoder turns a lone surrogate into a
// replacement byte or an error. '?' is a character, with an offset and a width,
// and it is what every other malformed input to this path already becomes.
internal object JavaUtf8 {

    /** The text as the core's javaUtf8Bytes carried it: an unpaired surrogate becomes '?'. */
    fun text(text: String): String {
        var i = 0
        var first = -1
        while (i < text.length) {
            if (Character.isSurrogate(text[i])) { first = i; break }
            i++
        }
        // Nothing to change: the overwhelmingly common case, and it copies nothing.
        if (first < 0) return text
        val out = StringBuilder(text.length)
        out.append(text, 0, first)
        i = first
        while (i < text.length) {
            val c = text[i]
            if (Character.isHighSurrogate(c)) {
                if (i + 1 < text.length && Character.isLowSurrogate(text[i + 1])) {
                    out.append(c).append(text[i + 1]); i += 2; continue
                }
                out.append('?'); i++; continue
            }
            if (Character.isLowSurrogate(c)) { out.append('?'); i++; continue }
            out.append(c); i++
        }
        return out.toString()
    }
}
