package com.sachinbaria.easyvoice

// THE FOUR SETTERS (tts_engine_core.cpp:1612, 2331, 2389, 2415), in Kotlin.
//
// setReadingSettings, setLanguageHints, setIsoMap and setDetectSets are the only
// way the app tells the detector what it is reading. Each one BUILDS a complete
// new value and publishes it with one write, which is what the core does with a
// shared_ptr swap under a mutex: a reader either sees the whole old value or the
// whole new one, never a half-built one.
//
// THE SEMANTICS ARE MEASURED, NOT GUESSED (tools/verify/setters, 2026-12-25):
//   - reading settings: exactly 7 codes and 10 values or it THROWS, and a refused
//     call leaves the previous settings in place;
//   - hints: a code is kept only when its length is 1..7 (a longer one is SKIPPED,
//     not truncated), A-Z is folded to lower case, and at most 64 are kept;
//   - iso map: it MERGES. The new map starts as a copy of the current one and the
//     new pairs overwrite what they collide with -- it never clears;
//   - detect sets: both or neither, and that guards a FAILED READ, not a null
//     array. A null array is a successful read of nothing, so the set becomes
//     empty. The old sets are replaced, not kept.
internal class ReadingSettings(
    val latinFallback: String,
    val nonLatinFallback: String,
    val mode: String,
    val numberSpecific: String,
    val punctuationSpecific: String,
    val emojiSpecific: String,
    val neutralDefault: String,
    val numberMode: Int,
    val punctuationMode: Int,
    val emojiMode: Int,
    val punctuationInFlow: Boolean,
    val smartNumber: Boolean,
    val smartNumberGroupSize: Int,
    val neutralType: Int,
    val disableAdvancedDetection: Boolean,
    val detect: Boolean,
    val singleStops: Boolean,
)

internal object EngineSettings {

    @Volatile
    var reading = ReadingSettings(
        "", "", "", "", "", "", "",
        0, 0, 0, false, false, 0, 0, false, false, false)

    @Volatile
    var hints: HintState = ScriptHints.EMPTY

    @Volatile
    var iso2to3: Map<String, String> = emptyMap()

    @Volatile
    var detectOkIso3: Set<String> = emptySet()

    @Volatile
    var enabledLangs: Set<String> = emptySet()

    // 7 codes and 10 values, in the core's own order. The message is the core's
    // message, character for character: it is what the harness compares.
    fun setReadingSettings(codes: Array<String>, values: IntArray) {
        if (codes.size != 7 || values.size != 10) {
            throw IllegalArgumentException("setReadingSettings takes 7 codes and 10 values")
        }
        reading = ReadingSettings(
            latinFallback = codes[0],
            nonLatinFallback = codes[1],
            mode = codes[2],
            numberSpecific = codes[3],
            punctuationSpecific = codes[4],
            emojiSpecific = codes[5],
            neutralDefault = codes[6],
            numberMode = values[0],
            punctuationMode = values[1],
            emojiMode = values[2],
            punctuationInFlow = values[3] != 0,
            smartNumber = values[4] != 0,
            smartNumberGroupSize = values[5],
            neutralType = values[6],
            disableAdvancedDetection = values[7] != 0,
            detect = values[8] != 0,
            singleStops = values[9] != 0,
        )
    }

    // 1..7 characters, lower case, at most 64 kept. Then the two per-script tables
    // are rebuilt off to the side and published whole with the codes they came
    // from, because the tables and the list must never disagree.
    fun setLanguageHints(langs: Array<String>?) {
        val codes = ArrayList<String>()
        if (langs != null) {
            for (raw in langs) {
                if (codes.size >= 64) break
                if (raw.isEmpty() || raw.length > 7) continue
                codes.add(raw.lowercase(java.util.Locale.ROOT))
            }
        }
        hints = ScriptHints.rebuild(codes)
    }

    // A COPY WITH THE NEW PAIRS OVERLAID. Both arrays null means no call at all;
    // the pair count is the shorter of the two.
    fun setIsoMap(iso2: Array<String>?, iso3: Array<String>?) {
        if (iso2 == null || iso3 == null) return
        val next = HashMap(iso2to3)
        val n = if (iso2.size < iso3.size) iso2.size else iso3.size
        for (i in 0 until n) next[iso2[i]] = iso3[i]
        iso2to3 = next
    }

    // Both sets are built first and published together: a half-read pair would
    // leave the detector filtering against a set that does not match the language
    // list it came from. A null array reads as an empty set.
    fun setDetectSets(ok: Array<String>?, enabled: Array<String>?) {
        val okSet = ok?.toSet() ?: emptySet()
        val enabledSet = enabled?.toSet() ?: emptySet()
        detectOkIso3 = okSet
        enabledLangs = enabledSet
    }
}
