package com.sachinbaria.easyvoice

// WHICH LANGUAGE A CODE POINT POINTS AT, from AutoTTS's own answer.
//
// The detector answers with a language; when that language is not one the user
// has enabled, the core falls back to the script the character is written in and
// picks the first enabled language of that script's family. The fallback used to
// be ninety hand-picked ranges - a-grave French, n-tilde Spanish, sharp s German,
// the Devanagari block with U+0933 carved out for Marathi - which was a copy of
// AutoTTS's a.java, and a copy has to be trusted.
//
// It is no longer a copy. FamiliesData holds a.java's own answer for every code
// point, swept by tools/verify/scriptfamily, plus the gate: whether the code point
// answers at all depends on which script families are enabled. What is left in
// code is the choice - is the gate open, and which enabled member of the family
// wins - and the gate comparison is byte-identical to a.java over every code
// point for every language set in that harness. tools/verify/familyselect is the
// second shape, the okIso3 selection with nothing enabled.
//
// This is identification, not pronunciation: it says which voice the text is
// written in. Nothing here rewrites a character.
internal object Families {

    private val ROWS = FamiliesData.ROWS
    private val FAMILIES = FamiliesData.FAMILIES

    private fun rowOf(cp: Int): Int {
        var a = 0
        var b = ROWS.size / 4
        while (a < b) {
            val m = (a + b) ushr 1
            if (cp < ROWS[m * 4]) b = m
            else if (cp > ROWS[m * 4 + 1]) a = m + 1
            else return m * 4
        }
        return -1
    }

    // The family string, "primary" or "primary|m1,m2,..." in the reference's own
    // order, or "" when a.java has no answer for the code point.
    fun familyOf(cp: Int): String {
        val r = rowOf(cp)
        if (r < 0) return ""
        val id = ROWS[r + 2]
        return if (id == 0 && FAMILIES[0].isEmpty()) "" else FAMILIES[id]
    }

    // The script families whose being enabled lets this code point answer.
    fun gateOf(cp: Int): Int {
        val r = rowOf(cp)
        return if (r < 0) 0 else ROWS[r + 3]
    }

    // Which gates an enabled-language set opens. Called once per decision, not
    // once per code point.
    fun gatesOf(enabled: Set<String>): Int {
        var mask = 0
        val langs = FamiliesData.GATE_LANGS
        for (i in langs.indices) {
            for (lang in langs[i].split(',')) {
                if (enabled.contains(lang)) { mask = mask or (1 shl i); break }
            }
        }
        return mask
    }

    // The language the enabled set picks for this code point, "" when none does.
    // The primary wins when it is enabled, then the members in the reference's
    // iteration order -- the same walk a.java does.
    fun resolve(cp: Int, enabled: Set<String>, gateMask: Int): String {
        val r = rowOf(cp)
        if (r < 0) return ""
        if (gateMask and ROWS[r + 3] == 0) return ""
        val family = FAMILIES[ROWS[r + 2]]
        if (family.isEmpty()) return ""
        val bar = family.indexOf('|')
        val primary = if (bar < 0) family else family.substring(0, bar)
        if (enabled.contains(primary)) return primary
        if (bar < 0) return ""
        var at = bar + 1
        while (at <= family.length) {
            var end = family.indexOf(',', at)
            if (end < 0) end = family.length
            val member = family.substring(at, end)
            if (enabled.contains(member)) return member
            at = end + 1
        }
        return ""
    }

    fun resolve(cp: Int, enabled: Set<String>): String = resolve(cp, enabled, gatesOf(enabled))
}
