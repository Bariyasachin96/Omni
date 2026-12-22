package com.sachinbaria.easyvoice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// THE LANGUAGE CODES THE APP CONVERTS BETWEEN, CHECKED BY NAME.
//
// Every engine speaks ISO 639-3 ("hin", "deu", "cmn") and every settings file,
// voice list and intent carries whatever the engine or the user wrote. IsoCodes
// is the one place that turns any of it into the two forms the app uses, and it
// has to answer for the awkward cases: bibliographic codes ("ger", "fre"), the
// languages that have no two-letter code at all ("sat"), tags with a region or a
// script on them ("en-US", "zh_Hant"), and nothing at all.
//
// Pure JVM (java.util.Locale only), so this runs in seconds on every build.
class IsoCodesTest {

    // ---- reading a tag ----------------------------------------------------

    @Test
    fun aTagIsTrimmedLowercasedAndCutAtItsRegion() {
        assertEquals("en", IsoCodes.normalizeTag("en-US"))
        assertEquals("en", IsoCodes.normalizeTag("  EN  "))
        assertEquals("zh", IsoCodes.normalizeTag("zh_Hant_TW"))
        assertEquals("hin", IsoCodes.normalizeTag(" hin "))
        assertEquals("sr", IsoCodes.normalizeTag("sr-Latn-RS"))
    }

    @Test
    fun nothingIsNotACode() {
        assertNull(IsoCodes.normalizeTag(null))
        assertNull(IsoCodes.normalizeTag(""))
        assertNull(IsoCodes.normalizeTag("   "))
        // A tag that STARTS with a separator normalises to "" rather than null:
        // the cut lands at index 0. Harmless downstream -- toIso2/toIso3 both
        // reject an empty code -- but it is not null, so it is asserted as it is.
        assertEquals("", IsoCodes.normalizeTag("-US"))
    }

    // ---- two letters <-> three -------------------------------------------

    @Test
    fun everyTwoLetterCodeReachesItsThreeLetterForm() {
        for (iso2 in listOf("en", "hi", "de", "fr", "es", "ru", "ja", "zh", "ar", "ta", "bn", "gu", "mr", "te", "kn")) {
            val iso3 = IsoCodes.toIso3(iso2)
            assertTrue("$iso2 has an ISO 639-3 code", iso3 != null && iso3.length == 3)
            assertEquals("$iso2 survives the round trip", iso2, IsoCodes.toIso2(iso3))
        }
    }

    @Test
    fun theBibliographicCodesAnEngineMayUseStillAnswer() {
        // Engines and older Android versions send the bibliographic forms.
        assertEquals("de", IsoCodes.toIso2("ger"))
        assertEquals("fr", IsoCodes.toIso2("fre"))
        assertEquals("cs", IsoCodes.toIso2("cze"))
        assertEquals("zh", IsoCodes.toIso2("chi"))
        assertEquals("deu", IsoCodes.toIso3("ger"))
        assertEquals("fra", IsoCodes.toIso3("fre"))
    }

    @Test
    fun aLanguageWithNoTwoLetterCodeIsItself() {
        // CLDR's likely subtags for scripts with no ISO 639-1 code: the detector
        // names a span after its script, and that name has to reach a voice.
        for (code in listOf("sat", "mni", "lif", "chr", "syr", "nso")) {
            assertEquals("$code is known by itself", code, IsoCodes.toIso3(code))
            assertEquals("$code is its own two-letter answer", code, IsoCodes.toIso2(code))
        }
    }

    @Test
    fun theOldHebrewAndIndonesianCodesMapToTheModernOnes() {
        assertEquals("heb", IsoCodes.toIso3("iw"))
        assertEquals("heb", IsoCodes.toIso3("he"))
        assertEquals("ind", IsoCodes.toIso3("in"))
        assertEquals("ind", IsoCodes.toIso3("id"))
        assertEquals("yid", IsoCodes.toIso3("ji"))
        assertEquals("yid", IsoCodes.toIso3("yi"))
    }

    @Test
    fun aRegionDoesNotStopTheCodeFromBeingRead() {
        assertEquals("deu", IsoCodes.toIso3("de-DE"))
        assertEquals("deu", IsoCodes.toIso3("ger-AT"))
        assertEquals("zh", IsoCodes.toIso2("zh-Hant-TW"))
    }

    @Test
    fun anUnknownCodeIsNullRatherThanAGuess() {
        assertNull(IsoCodes.toIso2("zz"))
        assertNull(IsoCodes.toIso2("zzzz"))
        assertNull(IsoCodes.toIso3("zz"))
        assertNull(IsoCodes.toIso3("zzzz"))
        assertNull(IsoCodes.toIso2(null))
        assertNull(IsoCodes.toIso3(""))
    }

    // ---- the locale helper ------------------------------------------------

    @Test
    fun aLocaleIsBuiltFromItsParts() {
        val locale = localeOf("hin", "IND")
        assertEquals("hin", locale.isO3Language)
        // The country stays the three-letter form the engine sent; isO3Country
        // cannot answer for it (Java only maps ISO 3166-1 alpha-2), which is
        // exactly why the app builds these locales itself.
        assertEquals("IND", locale.country)
        assertEquals("Hindi", locale.displayLanguage)
    }

    @Test
    fun aLocaleWithNoCountryStillHasALanguage() {
        assertEquals("hin", localeOf("hin").isO3Language)
        assertEquals("", localeOf("hin").isO3Country)
    }
}
