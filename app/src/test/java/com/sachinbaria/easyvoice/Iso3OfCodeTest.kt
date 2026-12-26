package com.sachinbaria.easyvoice

import org.junit.Assert.assertEquals
import org.junit.Test

// THE SEAM'S OWN CONVERSION, PINNED (2026-12-26). PortDirect.windowed hands iso3OfCode to the windowed
// detector, which matches its answers against the enabled and routable ISO3 sets. That function used to
// answer a whole tag as itself, so a detected "zh-Hant" or "sr-ME" matched neither set and the text
// routed as if the phone had no voice for it - while the core's toIso3 cut the tag and answered "zho"
// and "srp". These are the cases that were wrong, pinned so the cut cannot be removed quietly.
//
// The last one is here to say what this change did NOT do: "no" still answers what ICU says ("nor"), not
// the app's own "nob", because the map that carries the owner's no -> nob fix is not consulted at this
// seam. That is a separate change with its own decision (tools/verify/toiso3 pins this function's answers
// against the class it replaced), and pinning "nor" here is how the next person finds out it is still open.
class Iso3OfCodeTest {
    @Test fun aTagIsCutAtItsSeparatorLikeTheCoresToIso3() {
        assertEquals("zho", iso3OfCodeUncached("zh-Hant"))
        assertEquals("zho", iso3OfCodeUncached("zh_Hant"))
        assertEquals("srp", iso3OfCodeUncached("sr-ME"))
        assertEquals("eng", iso3OfCodeUncached("en-US"))
    }

    @Test fun aBareCodeAnswersWhatItAlwaysDid() {
        assertEquals("eng", iso3OfCodeUncached("en"))
        assertEquals("zho", iso3OfCodeUncached("cmn"))
        assertEquals("zho", iso3OfCodeUncached("zh"))
        assertEquals("", iso3OfCodeUncached(""))
        assertEquals("zzz", iso3OfCodeUncached("zzz"))
    }
}
