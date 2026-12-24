package com.sachinbaria.easyvoice.sender

import java.io.ByteArrayOutputStream
import java.io.InputStream

// A READ THAT CANNOT BE TALKED INTO READING FOREVER (2026-12-24).
//
// KeyFile.import reads the key the owner picked through the Storage Access Framework, and until
// this existed it called readBytes() and checked the size afterwards: the cap ran once the whole
// stream was already in memory, so a content provider serving an endless or very large stream
// out-of-memory-killed the sender before the check could refuse it. A provider is another app's
// code and may answer any way it likes; the bound has to be the reader's.
//
// THE COUNT IS THE BOUND, NOT A DECLARED LENGTH. AssetFileDescriptor.getLength() is a hint that a
// provider answers UNKNOWN_LENGTH (-1) for and can answer wrongly, which is why KeyFile reads it
// only to refuse early and this decides for itself. One buffer past the cap is read at most --
// enough to know the stream is too long -- and then it is refused.
//
// Pure java.io on purpose: tools/verify/keybytes compiles THIS FILE and runs it on the JVM against
// streams that are hostile the way a provider can be, so the bound is proven rather than argued.
internal object KeyBytes {
    // The same cap KeyFile has always had: a service-account key is a few kilobytes.
    const val MAX = 64 * 1024
    private const val CHUNK = 8 * 1024

    fun readAtMost(input: InputStream, max: Int = MAX): ByteArray {
        val out = ByteArrayOutputStream(minOf(max, CHUNK))
        val buffer = ByteArray(CHUNK)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > max) throw IllegalArgumentException("it is too large for a key")
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }
}
