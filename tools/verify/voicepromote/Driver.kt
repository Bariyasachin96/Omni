// ==========================================================================
//  VoiceStaging.promote, run on a desktop JVM (2026-12-24).
//
//  The rule this proves: a voice's file reaches its place only after the bytes
//  copied from the downloader's staging are the published size and hash, and
//  nothing of a failed attempt is left behind. promote() takes no Android type,
//  which is why this runs off-device. DownloadManager itself is not reachable
//  here: the manual check on the phone is a real voice over a connection killed
//  mid-download, then a reboot, then a launch with no broadcast arriving.
//
//  run.sh compiles this together with VoiceStaging.kt and runs it.
// ==========================================================================
package com.sachinbaria.easyvoice

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

private var failures = 0

private fun check(name: String, ok: Boolean, detail: String = "") {
    if (ok) println("ok    " + name) else { failures++; println("FAIL  " + name + " " + detail) }
}

private fun sha(): MessageDigest = MessageDigest.getInstance("SHA-256")

private fun hex(bytes: ByteArray): String = bytes.joinToString("") { String.format("%02x", it) }

private fun hashOf(text: String): String = hex(sha().digest(text.toByteArray()))

private fun work(): File {
    val dir = File(System.getProperty("java.io.tmpdir"), "voicepromote-" + System.nanoTime())
    dir.mkdirs()
    return dir
}

private fun write(file: File, text: String) {
    file.parentFile?.mkdirs()
    file.writeText(text)
}

fun main() {
    val root = work()
    val good = "the bytes of a model\n"

    // 1. Published size and hash: it is in place, whole, and no .part is left.
    run {
        val source = File(root, "1/staging/v.onnx")
        val dest = File(root, "1/voices/v/v.onnx")
        write(source, good)
        val why = VoiceStaging.promote({ source.inputStream() }, dest, good.length.toLong(), hashOf(good), sha())
        check("1 a published file moves into place", why == null && dest.isFile, "why=" + why)
        check("1 the bytes are the same", dest.isFile && dest.readText() == good)
        check("1 no .part is left", !File(dest.path + ".part").exists())
    }

    // 2. Wrong hash: nothing in the voice's folder, and no .part.
    run {
        val source = File(root, "2/staging/v.onnx")
        val dest = File(root, "2/voices/v/v.onnx")
        write(source, "a truncated or damaged model\n")
        val why = VoiceStaging.promote({ source.inputStream() }, dest, source.length(), hashOf(good), sha())
        check("2 a wrong hash is refused", why == "hash", "why=" + why)
        check("2 nothing is in the voice's folder", !dest.exists())
        check("2 no .part is left", !File(dest.path + ".part").exists())
    }

    // 3. Wrong size: refused, nothing in place.
    run {
        val source = File(root, "3/staging/v.onnx")
        val dest = File(root, "3/voices/v/v.onnx")
        write(source, "short\n")
        val why = VoiceStaging.promote({ source.inputStream() }, dest, good.length.toLong(), "irrelevant", sha())
        check("3 a wrong size is refused", why != null && why.startsWith("size"), "why=" + why)
        check("3 nothing is in the voice's folder", !dest.exists())
        check("3 no .part is left", !File(dest.path + ".part").exists())
    }

    // 4. The downloader has no file for this URL (the row was for something else,
    //    or the file is gone): refused, and nothing is created.
    run {
        val dest = File(root, "4/voices/v/v.onnx")
        val why = VoiceStaging.promote({ null }, dest, good.length.toLong(), hashOf(good), sha())
        check("4 no staged file is refused", why == "no staged file", "why=" + why)
        check("4 nothing is in the voice's folder", !dest.exists())
    }

    // 5. The read fails halfway (a resolver that drops, a disk that fills): the
    //    .part goes, and the voice's folder stays empty.
    run {
        val dest = File(root, "5/voices/v/v.onnx")
        val half = good.substring(0, 5).toByteArray()
        val why = VoiceStaging.promote({
            object : InputStream() {
                var served = false
                override fun read(): Int = throw IllegalStateException("unreachable")
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (served) throw java.io.IOException("connection dropped")
                    served = true
                    System.arraycopy(half, 0, b, off, half.size)
                    return half.size
                }
            }
        }, dest, good.length.toLong(), hashOf(good), sha())
        check("5 a failed read is refused", why != null && why.startsWith("copy:"), "why=" + why)
        check("5 nothing is in the voice's folder", !dest.exists())
        check("5 no .part is left", !File(dest.path + ".part").exists())
    }

    // 6. Interrupted before, good now: the retry completes, and the folder holds
    //    the good file only.
    run {
        val source = File(root, "6/staging/v.onnx")
        val dest = File(root, "6/voices/v/v.onnx")
        write(source, "damaged\n")
        VoiceStaging.promote({ source.inputStream() }, dest, source.length(), hashOf(good), sha())
        check("6 a failed attempt leaves nothing", !dest.exists() && !File(dest.path + ".part").exists())
        write(source, good)
        val why = VoiceStaging.promote({ source.inputStream() }, dest, good.length.toLong(), hashOf(good), sha())
        check("6 the retry completes", why == null && dest.readText() == good, "why=" + why)
    }

    // 7. A voice installed before: the checked file replaces it, and the old one
    //    is not left beside the new.
    run {
        val source = File(root, "7/staging/v.onnx")
        val dest = File(root, "7/voices/v/v.onnx")
        write(dest, "the old model\n")
        write(source, good)
        val why = VoiceStaging.promote({ source.inputStream() }, dest, good.length.toLong(), hashOf(good), sha())
        check("7 a new file replaces the old one", why == null && dest.readText() == good, "why=" + why)
    }

    // 8. No published hash (a catalogue that carries none): the size is the check,
    //    and an empty hash is not a mismatch.
    run {
        val source = File(root, "8/staging/v.onnx")
        val dest = File(root, "8/voices/v/v.onnx")
        write(source, good)
        val why = VoiceStaging.promote({ source.inputStream() }, dest, good.length.toLong(), "", sha())
        check("8 an unpublished hash promotes on size", why == null && dest.isFile, "why=" + why)
    }

    // 9. Unknown size (-1): neither check can fail, and the file still lands.
    run {
        val source = File(root, "9/staging/v.onnx")
        val dest = File(root, "9/voices/v/v.onnx")
        write(source, good)
        val why = VoiceStaging.promote({ source.inputStream() }, dest, -1L, "", sha())
        check("9 an unknown size promotes", why == null && dest.isFile, "why=" + why)
    }

    // 10. The digest that arrives seeded (git's blob SHA-1, the small configs) is
    //     used as it comes: a seeded digest and an unseeded one do not agree.
    run {
        val source = File(root, "10/staging/v.onnx.json")
        val dest = File(root, "10/voices/v/v.onnx.json")
        write(source, good)
        val seeded = sha().apply { update("blob 22\u0000".toByteArray()) }
        val expected = hex(seeded.digest(good.toByteArray()))
        val why = VoiceStaging.promote({ source.inputStream() }, dest, good.length.toLong(), expected,
            sha().apply { update("blob 22\u0000".toByteArray()) })
        check("10 a seeded digest is honoured", why == null && dest.isFile, "why=" + why)
        // The same file and the same bytes, but the digest is not seeded this time:
        // the seeded hash does not match, which is what proves the seeding matters.
        val wrong = VoiceStaging.promote({ source.inputStream() }, dest, good.length.toLong(), expected, sha())
        check("10 an unseeded digest does not match a seeded hash", wrong == "hash", "why=" + wrong)
    }


    // 11. The file cannot be put in place (its place is occupied by a directory,
    //     the shape a damaged unpack leaves): the reason names the step that
    //     failed and carries the platform's own message, and nothing of the
    //     attempt is left behind. Until 2026-12-30 this answered the bare word
    //     "rename", which says a move failed and not why.
    run {
        val source = File(root, "11/staging/v.onnx")
        val dest = File(root, "11/voices/v/v.onnx")
        write(source, good)
        dest.mkdirs()
        write(File(dest, "occupied"), "something is already here\n")
        val why = VoiceStaging.promote({ source.inputStream() }, dest, good.length.toLong(), hashOf(good), sha())
        check("11 a place that cannot be taken is refused", why != null, "why=" + why)
        check("11 the reason names the move and carries the platform's message",
            why != null && why.startsWith("move: ") && why.length > "move: ".length + 5, "why=" + why)
        check("11 no .part is left", !File(dest.path + ".part").exists())
        check("11 what was in the way is still there", File(dest, "occupied").isFile)
    }


    // 12. A file larger than one copy buffer (64 KB). The digest must cover every buffer, not the first one: a wrong
    //     hash on a big file is still refused, and the right one still promotes with the whole file in place.
    run {
        val source = File(root, "12/staging/v.onnx")
        val dest = File(root, "12/voices/v/v.onnx")
        val big = "x".repeat(200 * 1024)
        write(source, big)
        val wrong = VoiceStaging.promote({ source.inputStream() }, dest, big.length.toLong(), hashOf(good), sha())
        check("12 a wrong hash on a file bigger than one buffer is refused", wrong == "hash", "why=" + wrong)
        check("12 nothing is in the voice's folder", !dest.exists())
        val right = VoiceStaging.promote({ source.inputStream() }, dest, big.length.toLong(), hashOf(big), sha())
        check("12 a file bigger than one buffer promotes whole",
            right == null && dest.length() == big.length.toLong(), "why=" + right)
    }

    root.deleteRecursively()
    println(if (failures == 0) "voicepromote: ok" else "voicepromote: " + failures + " FAIL")
    if (failures != 0) kotlin.system.exitProcess(1)
}
