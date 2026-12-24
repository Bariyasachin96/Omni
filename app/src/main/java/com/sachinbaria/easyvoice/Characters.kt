package com.sachinbaria.easyvoice

// WHAT A CHARACTER IS, BY NAME, IN EVERY SCRIPT THE APP HAS VOICES FOR.
//
// One entry per character in CharactersData: its class, the script that owns it
// and the scripts that also use it. No names: the class is the identification,
// and a name string in the app would be data no call site reads. The UCD's names
// live in the generator and in the gate, which is where a failure is reported.
// A decision can then be made about the character rather than about a range it
// happens to fall in, and a shared character -- the danda, the double danda, the
// Vedic stress signs -- is never claimed by one script: Unicode says the danda's
// script is Common and its Script_Extensions are the nineteen scripts that write
// it, and so does this table.
//
// This is identification and nothing else. No character is rewritten, and what a
// voice pronounces for it is the voice's business. The owner's words, 2026-12-23:
// "पहचानेगा तो सही" -- it has to identify it correctly; the speaking is the TTS's.
//
// The data is generated from the UCD by tools/unicode/gen_chars.py and checked
// character by character by tools/verify/chars.
internal object Characters {

    private val CODE_POINTS = CharactersData.CODE_POINTS

    private fun indexOf(cp: Int): Int {
        var a = 0
        var b = CODE_POINTS.size
        while (a < b) {
            val m = (a + b) ushr 1
            if (cp < CODE_POINTS[m]) b = m else if (cp > CODE_POINTS[m]) a = m + 1 else return m
        }
        return -1
    }

    fun classOf(cp: Int): CharactersData.Class {
        val i = indexOf(cp)
        return if (i < 0) CharactersData.Class.UNASSIGNED
        else CharactersData.Class.entries[CharactersData.CLASSES[i].toInt()]
    }

    // The script that owns the character, or null when it is a shared one.
    fun scriptOf(cp: Int): String? {
        val i = indexOf(cp)
        if (i < 0) return null
        val own = CharactersData.OWN[i].toInt()
        return if (own < 0) null else CharactersData.SCRIPT_NAMES[own]
    }

    // Does the script use this character -- as its owner or through
    // Script_Extensions? The danda answers yes for Devanagari and Bengali alike.
    fun usedBy(cp: Int, script: String): Boolean {
        val i = indexOf(cp)
        if (i < 0) return false
        val bit = 1 shl CharactersData.SCRIPT_NAMES.indexOf(script)
        return CharactersData.SHARED[i] and bit != 0
    }

    // Is this character the script's own, rather than one it shares?
    fun owns(cp: Int, script: String): Boolean {
        val i = indexOf(cp)
        if (i < 0) return false
        val own = CharactersData.OWN[i].toInt()
        return own >= 0 && CharactersData.SCRIPT_NAMES[own] == script
    }

    // Is anything in this text the script's own? Shared characters do not count,
    // which is what keeps a danda from making a sentence Devanagari.
    fun containsOwn(text: String, script: String): Boolean {
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (owns(cp, script)) return true
            i += Character.charCount(cp)
        }
        return false
    }

    // Does the script write anything in this text, shared characters included?
    fun containsUsed(text: String, script: String): Boolean {
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (usedBy(cp, script)) return true
            i += Character.charCount(cp)
        }
        return false
    }
}
