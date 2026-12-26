package com.sachinbaria.easyvoice

import org.junit.Assert.assertEquals
import org.junit.Test

// THE SEAM'S OWN CONVERSION, PINNED (2026-12-26). PortDirect.windowed hands iso3OfCode to the windowed
// detector, which matches its answers against the enabled and routable ISO3 sets. That function used to
// answer a whole tag as itself, so a detected "zh-Hant" or "sr-ME" matched neither set and the text
// routed as if the phone had no voice for it - while the core's toIso3 cut the tag and answered "zho"
// and "srp". These are the cases that were wrong, pinned so the cut cannot be removed quietly.
//
// AND THE OWNER'S MAP IS CONSULTED, which is the second half of the same fix: "no" answers "nob", the
// Bokmal voice, and not ICU's "nor". The core was handed this map through setIsoMap, so the core's toIso3
// answered "nob" at this seam and the port did not. The map is only consulted for a code that is already
// lower case, so an uppercase code keeps the answer it always had - no caller can reach that difference,
// since every caller lowercases first.
class Iso3OfCodeTest {
    @Test fun aTagIsCutAtItsSeparatorLikeTheCoresToIso3() {
        assertEquals("zho", iso3OfCodeUncached("zh-Hant"))
        assertEquals("zho", iso3OfCodeUncached("zh_Hant"))
        assertEquals("srp", iso3OfCodeUncached("sr-ME"))
        assertEquals("eng", iso3OfCodeUncached("en-US"))
    }

    @Test fun theOwnersCodeFixesReachTheSeam() {
        assertEquals("nob", iso3OfCodeUncached("no"))
        assertEquals("nob", iso3OfCodeUncached("nor"))
        assertEquals("fil", iso3OfCodeUncached("tl"))
        assertEquals("jav", iso3OfCodeUncached("jw"))
        assertEquals("nob", iso3OfCodeUncached("no-NO"))
    }

    @Test fun aBareCodeAnswersWhatItAlwaysDid() {
        assertEquals("eng", iso3OfCodeUncached("en"))
        assertEquals("zho", iso3OfCodeUncached("cmn"))
        assertEquals("zho", iso3OfCodeUncached("zh"))
        assertEquals("", iso3OfCodeUncached(""))
        assertEquals("zzz", iso3OfCodeUncached("zzz"))
    }
}
