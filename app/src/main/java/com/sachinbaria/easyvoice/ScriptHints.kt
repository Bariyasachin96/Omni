package com.sachinbaria.easyvoice

// THE PER-SCRIPT HINT TABLES, AND WHEN THEY ARE VALID TO READ.
//
// rebuildScriptLanguageTables (tts_engine_core.cpp:2298) turns the enabled
// language list into two arrays indexed by script slot: the one language this
// script implies, and the first enabled language of that script as a fallback.
// nameRunAlone reads both, once per script run, on the synthesis thread.
//
// THE STATE IS IMMUTABLE AND PUBLISHED IN ONE ASSIGNMENT. The native code keeps
// a shared_ptr<const HintState> and swaps it under a mutex, because the setter
// runs from two threads and a reader may be inside a detection at the same
// time. Kotlin has the same guarantee without the mutex: the fields below are
// val, the arrays are never written after the constructor returns, and the
// holder publishes the whole object with a single volatile write. A reader
// therefore sees either the previous complete table or the new complete one,
// never a half-built one, and what makes the tables valid to read at any moment
// is exactly that: they were built whole, off to the side, and published after
// the last write.
internal class HintState(
    val codes: List<String>,
    val hint: IntArray,
    val fallback: IntArray,
) {
    // What setLanguageHints joined with commas, for the callers that log it.
    val list: String = codes.joinToString(",")
}

internal object ScriptHints {

    val EMPTY = rebuild(emptyList())

    // The second half of setLanguageHints, on a state nobody else can see yet.
    fun rebuild(codes: List<String>): HintState {
        val unknown = Detectors.UNKNOWN_LANGUAGE
        val hint = IntArray(HintTables.SLOTS) { unknown }
        val fallback = IntArray(HintTables.SLOTS) { unknown }
        if (codes.isEmpty()) return HintState(codes, hint, fallback)
        val matched = IntArray(HintTables.SLOTS)
        for ((code, slot, lang) in HintTables.PAIRS) {
            if (codes.none { it == code }) continue
            if (slot < 0 || slot >= HintTables.SLOTS) continue
            hint[slot] = lang
            matched[slot]++
            if (fallback[slot] == unknown) fallback[slot] = lang
        }
        // The language hint is kept only where exactly one enabled language
        // uses that script; anywhere else it goes back to UNKNOWN, because a
        // hint that names one of two candidates is a guess.
        for (slot in 0 until HintTables.SLOTS) if (matched[slot] != 1) hint[slot] = unknown
        return HintState(codes, hint, fallback)
    }

    fun hintOf(state: HintState, script: Int): Int =
        if (script < 0 || script >= HintTables.SLOTS) Detectors.UNKNOWN_LANGUAGE else state.hint[script]

    fun fallbackOf(state: HintState, script: Int): Int =
        if (script < 0 || script >= HintTables.SLOTS) Detectors.UNKNOWN_LANGUAGE else state.fallback[script]
}
