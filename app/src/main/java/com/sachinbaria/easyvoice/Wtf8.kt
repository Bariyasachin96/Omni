package com.sachinbaria.easyvoice

// THE BYTES CLD2 IS HANDED, and the way back.
//
// The core encodes a run with ART's modified UTF-8: a supplementary character
// as four bytes, a LONE SURROGATE as three (the standard encoder cannot write
// one at all), and U+0000 as C0 80. That is what cld2Bytes validates and what
// ExtDetectLanguageSummary reads, so the port has to write the same bytes or
// the detector is looking at a different string.
//
// decode() is the inverse and exists for the harness: the recorded corpus keys
// its answers on the text, so a byte the port produced has to come back as the
// character the recorder saw. It is not used on the device path.
internal object Wtf8 {

    fun encode(text: CharSequence, from: Int, to: Int): ByteArray {
        var n = 0
        var i = from
        val end = if (to > text.length) text.length else to
        while (i < end) {
            val cp = Character.codePointAt(text, i)
            n += when {
                cp == 0 -> 2
                cp < 0x80 -> 1
                cp < 0x800 -> 2
                cp < 0x10000 -> 3
                else -> 4
            }
            i += Character.charCount(cp)
        }
        val out = ByteArray(n)
        var at = 0
        i = from
        while (i < end) {
            val cp = Character.codePointAt(text, i)
            when {
                cp == 0 -> { out[at++] = 0xC0.toByte(); out[at++] = 0x80.toByte() }
                cp < 0x80 -> out[at++] = cp.toByte()
                cp < 0x800 -> {
                    out[at++] = (0xC0 or (cp shr 6)).toByte()
                    out[at++] = (0x80 or (cp and 0x3F)).toByte()
                }
                cp < 0x10000 -> {
                    out[at++] = (0xE0 or (cp shr 12)).toByte()
                    out[at++] = (0x80 or ((cp shr 6) and 0x3F)).toByte()
                    out[at++] = (0x80 or (cp and 0x3F)).toByte()
                }
                else -> {
                    out[at++] = (0xF0 or (cp shr 18)).toByte()
                    out[at++] = (0x80 or ((cp shr 12) and 0x3F)).toByte()
                    out[at++] = (0x80 or ((cp shr 6) and 0x3F)).toByte()
                    out[at++] = (0x80 or (cp and 0x3F)).toByte()
                }
            }
            i += Character.charCount(cp)
        }
        return out
    }

    fun decode(bytes: ByteArray): String {
        val out = StringBuilder(bytes.size)
        var i = 0
        while (i < bytes.size) {
            val b = bytes[i].toInt() and 0xFF
            val cp: Int
            var len: Int
            when {
                b < 0x80 -> { cp = b; len = 1 }
                b in 0xC0..0xDF && i + 1 < bytes.size -> {
                    cp = ((b and 0x1F) shl 6) or (bytes[i + 1].toInt() and 0x3F); len = 2
                }
                b in 0xE0..0xEF && i + 2 < bytes.size -> {
                    cp = ((b and 0x0F) shl 12) or ((bytes[i + 1].toInt() and 0x3F) shl 6) or
                        (bytes[i + 2].toInt() and 0x3F)
                    len = 3
                }
                b in 0xF0..0xF7 && i + 3 < bytes.size -> {
                    cp = ((b and 0x07) shl 18) or ((bytes[i + 1].toInt() and 0x3F) shl 12) or
                        ((bytes[i + 2].toInt() and 0x3F) shl 6) or (bytes[i + 3].toInt() and 0x3F)
                    len = 4
                }
                else -> { cp = 0xFFFD; len = 1 }
            }
            if (cp < 0x10000) out.append(cp.toChar()) else out.appendCodePoint(cp)
            i += len
        }
        return out.toString()
    }
}
