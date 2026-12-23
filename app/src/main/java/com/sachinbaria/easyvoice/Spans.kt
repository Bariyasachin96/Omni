package com.sachinbaria.easyvoice

// THE SCRIPT OF ONE CHARACTER, for the span walk.
//
// libcld2's getLanguageSpans classifies each character into a script slot and
// then groups runs of the same slot. This is that classification, and it is the
// first piece of the span walk to come across.
//
// A letter below U+0080 is Latin - the folded byte is in A-Z - and anything else
// below U+0080 carries no script information, which is why a digit or a space
// never starts a run. Above ASCII the slot comes from the generated table
// (UnicodeData.spanSlot): a character takes its Script's slot, and a
// Common/Inherited one the single slot its Script_Extensions names, or none. That
// is why the danda stays neutral - a dozen scripts write it, so it names none.
internal data class ScriptRun(val start: Int, val length: Int, val script: Int)

internal object Spans {

    fun scriptSlot(cp: Int): Int {
        if (cp < 0x80) {
            val folded = cp and 0x5F
            return if (folded in 0x41..0x5A) 1 else -1
        }
        return UnicodeData.valueOf(UnicodeData.spanSlot, cp, -1)
    }

    // Runs of one script. A character with no script of its own - a space, a
    // digit, the danda - stays in the run it is in; a character whose script
    // differs from the run's starts a new run. Offsets are UTF-16 indices, not
    // the core's byte offsets: the text is already decoded here, so the whole
    // UTF-8 decoder the core carries (with its overlong-sequence handling for
    // modified UTF-8) has nothing to do and does not come across.
    fun scanScriptRuns(text: CharSequence, runs: MutableList<ScriptRun>) {
        val len = text.length
        var spanStart = 0
        var curScript = 0
        var i = 0
        while (i < len) {
            val cp = Character.codePointAt(text, i)
            val cpLen = Character.charCount(cp)
            var script = scriptSlot(cp)
            if (script < 0) script = curScript
            else if (curScript != 0 && script != curScript) {
                if (i - spanStart >= 1) runs.add(ScriptRun(spanStart, i - spanStart, curScript))
                spanStart = i
            }
            i += cpLen
            curScript = script
        }
        if (len - spanStart >= 1) runs.add(ScriptRun(spanStart, len - spanStart, curScript))
    }
}
