package com.sachinbaria.easyvoice

// THE okIso3 FAMILY SELECTION (tts_engine_core.cpp:2113, familyLangForCp).
//
// The detector's family fallback when NOTHING is enabled: the family's primary
// language if its ISO3 is in okIso3, else the first member IN FAMILY ORDER whose
// ISO3 is, else "". It is the same walk Families.resolve does for the enabled
// set, with a different predicate and no gate -- the gate is a property of the
// ENABLED list, and there is no enabled list here.
//
// The order it walks is proven against AutoTTS's own a.java by
// tools/verify/scriptfamily, over every code point, iteration order included.
// The selection itself is measured by tools/verify/familyselect, whose reference
// is AutoTTS's own a.java - not the core's answer, and no longer the core at all.
// It covers both shapes the app has: five sets chosen to separate the three okIso3
// outcomes, and eighteen gate sets for the filtered walk the app actually runs.
internal object FamilySelection {

    // `iso3Of` is a parameter, not a hard-wired call, so the gate can compare
    // against the reference with the identity mapping it was recorded with while
    // the app passes the map it hands the core. A hard-wired lookup would make
    // the gate measure a different function from the one that ships.
    fun select(cp: Int, okIso3: Set<String>, iso3Of: (String) -> String): String {
        val family = Families.familyOf(cp)
        if (family.isEmpty()) return ""
        val bar = family.indexOf('|')
        val primary = if (bar < 0) family else family.substring(0, bar)
        if (okIso3.contains(iso3Of(primary))) return primary
        if (bar < 0) return ""
        var at = bar + 1
        while (at <= family.length) {
            var end = family.indexOf(',', at)
            if (end < 0) end = family.length
            val member = family.substring(at, end)
            if (okIso3.contains(iso3Of(member))) return member
            at = end + 1
        }
        return ""
    }
}
