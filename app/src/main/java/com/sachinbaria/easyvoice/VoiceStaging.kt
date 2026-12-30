package com.sachinbaria.easyvoice

import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import okio.ByteString.Companion.toByteString
import okio.Path.Companion.toOkioPath

// ==========================================================================
//  A VOICE'S FILES ARE VERIFIED AS THEY ARE PROMOTED, AND ONLY THEN NAMED
//  (2026-12-24).
//
//  The transport is the system's DownloadManager: it resumes a dropped
//  connection from the byte it stopped at, retries by itself, and survives our
//  process being killed and a reboot. Its own notification is hidden (its tap
//  opened the phone's Downloads screen; Easy Voice posts its own instead,
//  VoiceDownloadNotice). What it cannot do is verify bytes, and it writes
//  into the destination it is given while they arrive -- so the destination is
//  app-private staging, getExternalFilesDir("piper-staging")/<key>/ (no storage
//  permission from API 19, minSdk 24), and nothing reads it.
//
//  promote() is the whole of the rule that gets a file out of there:
//   - it reads the downloader's file through ContentResolver (the caller passes
//     the opener), copies it to <name>.part beside its place while feeding the
//     published digest and counting bytes -- one pass, and no half-checked file
//     ever has a voice's name;
//   - a size or hash that is not the published one deletes the .part and
//     reports why, so the voice never appears;
//   - the .part is moved into place, atomically, only after both checks pass.
//  voice.json is still written last, by PiperVoices.finishInstall: that stays
//  the ONE gate that says a voice is installed, and nothing here adds a second.
//
//  It takes no Android type, so tools/verify/voicepromote runs it on a desktop
//  JVM: a good file promotes, a bad hash leaves nothing, a source that fails
//  mid-read leaves nothing, and a retry after a bad attempt completes.
//  DownloadManager itself is not reachable from a JVM: the manual check on the
//  phone is a real voice over a connection killed mid-download, then a reboot,
//  then a launch with no broadcast arriving -- the voice either finishes or is
//  absent and re-downloadable, never half-spoken.
// ==========================================================================
object VoiceStaging {
    const val DIR = "piper-staging"

    // null: the file is in place. Anything else is why it is not, and nothing of
    // it is left behind. `open` returns the staged bytes (ContentResolver on the
    // downloader's COLUMN_LOCAL_URI on the phone, a File on a JVM), and `digest`
    // arrives already seeded for the hash's kind (PiperVoices.digestFor: MD5,
    // SHA-256, or git's blob SHA-1).
    fun promote(open: () -> InputStream?, dest: File, size: Long, hash: String, digest: MessageDigest): String? {
        val input = try { open() } catch (ex: Exception) { return "copy: " + ex }
        if (input == null) return "no staged file"
        val part = File(dest.parentFile, dest.name + ".part")
        part.delete()
        dest.parentFile?.mkdirs()
        try {
            // THE DIGEST IS THE PLATFORM'S STREAM, NOT A LOOP OF OURS (2026-12-31). DigestInputStream updates the
            // digest as the bytes pass through it, and Kotlin's copyTo reads the file through that stream, which is
            // how PiperVoices.hexDigest reads a file for the same reason. The count is the file's own length below.
            java.security.DigestInputStream(input, digest).use { through ->
                part.outputStream().use { to -> through.copyTo(to) }
            }
        } catch (ex: Exception) {
            part.delete()
            return "copy: " + ex
        }
        val got = if (part.isFile) part.length() else 0L
        if (size >= 0 && got != size) {
            part.delete()
            return "size " + got + " of " + size
        }
        if (hash.isNotEmpty()) {
            // OKIO WRITES THE HEX, NOT US (2026-12-27). PiperVoices.hexDigest has done it this way since 2026-12-11,
            // for the same reason and with the same result: one call instead of a per-byte String.format, and the
            // digits are ASCII whatever the phone's locale says. "%02x" localizes its digits, so on a phone whose
            // locale writes Arabic-Indic or Devanagari numerals the old line produced a hash that could not equal the
            // published one and every download was thrown away as "hash".
            val actual = digest.digest().toByteString().hex()
            if (!actual.equals(hash, ignoreCase = true)) {
                part.delete()
                return "hash"
            }
        }
        // Checked bytes, and only now does the old file go: a rename over an existing
        // name is not something every file system does.
        dest.delete()
        // THE MOVE IS THE PLATFORM'S, WITH ITS OWN REASON (2026-12-30). File.renameTo answers false and nothing
        // else, so a move that failed said the word "rename" and not why; okio's atomicMove carries the
        // platform's exception, which is what "Anything else is why it is not" above promises the caller.
        // PiperSplit.kt:194 has moved a file into place this way since 2026-12-22.
        try {
            okio.FileSystem.SYSTEM.atomicMove(part.toOkioPath(), dest.toOkioPath())
        } catch (ex: Exception) {
            part.delete()
            return "move: " + ex
        }
        return null
    }
}
