package com.sachinbaria.easyvoice

import android.annotation.SuppressLint

// CLD2, called from Kotlin. This is the whole native surface the detector needs:
// bytes in, numbers out. See app/src/main/cpp/bridge/cld2_bridge.cpp.
internal object Cld2Bridge {

    external fun detect(utf8: ByteArray, hint: Int): IntArray?
    external fun languageCode(lang: Int): String
    external fun languageFromCode(code: String): Int

    // CLD2's own reading of one window: DetectLanguageSummaryV2 with the hints
    // detectWindowLang uses. Same 8-int layout as detect. `private` for the same
    // reason as hintedScoreNative below -- it keeps the JVM name unmangled.
    private external fun detectWindowNative(utf8: ByteArray): IntArray?

    fun detectWindowSummary(utf8: ByteArray): Summary? {
        if (!ensureLoaded()) return null
        val r = detectWindowNative(utf8) ?: return null
        return Summary(r[0], intArrayOf(r[1], r[2], r[3]), intArrayOf(r[4], r[5], r[6]), (r[7] and 1) != 0, r[7] ushr 1)
    }

    // CLD2's own score for these bytes read as `lang` (0 when it names another
    // language even then). One native call, only on the Hindi/Marathi/Nepali
    // tiebreak -- see bridge/cld2_bridge.cpp.
    //
    // `private` IS LOAD-BEARING, NOT STYLE. The JVM name the C++ defines is
    // Java_com_sachinbaria_easyvoice_Cld2Bridge_hintedScoreNative, and a private
    // member keeps that name unmangled. Make it internal (or public) and Kotlin
    // is free to mangle it: the binding then breaks at the first call on the
    // phone, not at compile and not in any harness.
    private external fun hintedScoreNative(utf8: ByteArray, lang: Int): Double

    fun hintedScore(utf8: ByteArray, lang: Int): Double {
        check(ensureLoaded()) { "CLD2 is not loaded, so a sentence cannot be scored" }
        return hintedScoreNative(utf8, lang)
    }

    @Volatile private var loaded = false

    // On a device the library is libeasyvoice.so. The harnesses build the same
    // shim for the host and point -Dev.cld2 at it.
    fun ensureLoaded(): Boolean {
        if (loaded) return true
        synchronized(this) {
            if (loaded) return true
            val path = System.getProperty("ev.cld2")
            // THE PROPERTY PATH IS DELIBERATE AND STAYS (2026-12-25). System.load of an absolute path is
            // how a harness points the bridge at the library it just built (tools/verify/*/run.sh set
            // ev.cld2); production never sets it and takes loadLibrary below. Lint's
            // UnsafeDynamicallyLoadedCode is asking for a reason, and this is it, so it is suppressed with
            // the reason written down rather than the load being removed.
            @SuppressLint("UnsafeDynamicallyLoadedCode")
            loaded = try {
                if (path != null) System.load(path) else System.loadLibrary("easyvoice")
                true
            } catch (t: Throwable) {
                false
            }
            return loaded
        }
    }

    const val UNKNOWN_LANGUAGE = 0

    class Summary(val summary: Int, val lang3: IntArray, val percent3: IntArray, val reliable: Boolean, val textBytes: Int)

    fun summary(utf8: ByteArray, hint: Int): Summary? {
        if (!ensureLoaded()) return null
        val r = detect(utf8, hint) ?: return null
        return Summary(r[0], intArrayOf(r[1], r[2], r[3]), intArrayOf(r[4], r[5], r[6]), (r[7] and 1) != 0, r[7] ushr 1)
    }

    fun code(lang: Int): String = if (!ensureLoaded()) "" else languageCode(lang)
    fun langOf(code: String): Int = if (!ensureLoaded()) UNKNOWN_LANGUAGE else languageFromCode(code)
}
