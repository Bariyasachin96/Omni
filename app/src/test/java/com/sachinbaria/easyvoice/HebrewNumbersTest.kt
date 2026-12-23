package com.sachinbaria.easyvoice

import org.junit.Assert.assertEquals
import org.junit.Test

// THE HEBREW PATH DROPS DIGITS unless they are spoken first: Nakdimon's alphabet
// is Hebrew letters, so "3" normalises away and its phonemes never exist. These
// are the cases the number table is pinned by, in the same shape as the Chinese
// ones: 0 to 10, the teens boundary, tens and units, hundreds, thousands, the
// million, decimals, percentages, and the feminine pair where the noun is known.
//
// GENDER COMES FROM THE NOUN. A bare number takes the masculine forms, which is
// how Hebrew counts abstractly; the caller asks for feminine when it knows the
// noun. Do not "fix" that default without the noun.
class HebrewNumbersTest {
    private val masculine = listOf(
        "0" to "אפס",
        "1" to "אחד",
        "2" to "שניים",
        "3" to "שלושה",
        "4" to "ארבעה",
        "5" to "חמישה",
        "6" to "שישה",
        "7" to "שבעה",
        "8" to "שמונה",
        "9" to "תשעה",
        "10" to "עשרה",
        "11" to "אחד עשר",
        "12" to "שנים עשר",
        "15" to "חמישה עשר",
        "19" to "תשעה עשר",
        "20" to "עשרים",
        "21" to "עשרים ואחד",
        "30" to "שלושים",
        "42" to "ארבעים ושניים",
        "99" to "תשעים ותשעה",
        "100" to "מאה",
        "101" to "מאה ואחד",
        "110" to "מאה ועשרה",
        "200" to "מאתיים",
        "300" to "שלוש מאות",
        "999" to "תשע מאות ותשעים ותשעה",
        "1000" to "אלף",
        "1001" to "אלף ואחד",
        "2000" to "אלפיים",
        "3000" to "שלושת אלפים",
        "12000" to "שנים עשר אלף",
        "10000" to "עשרת אלפים",
        "100000" to "מאה אלף",
        "1000000" to "מיליון",
        "3.5" to "שלוש נקודה חמש",
        "5%" to "חמישה אחוז",
        "12.5%" to "שתים עשרה נקודה חמש אחוז",
    )

    @Test fun masculineCardinals() {
        for ((input, expected) in masculine) {
            assertEquals(input, expected, HebrewNumbers.spell(input))
        }
    }

    @Test fun feminineWhereTheNounIsKnown() {
        assertEquals("שלוש", HebrewNumbers.spell("3", HebrewNumbers.Mode.FEMININE))
        assertEquals("שתיים", HebrewNumbers.spell("2", HebrewNumbers.Mode.FEMININE))
        assertEquals("שתים עשרה", HebrewNumbers.spell("12", HebrewNumbers.Mode.FEMININE))
        assertEquals("עשרים ואחת", HebrewNumbers.spell("21", HebrewNumbers.Mode.FEMININE))
    }

    @Test fun identifiersAreReadDigitByDigit() {
        assertEquals(
            "אפס חמישה שניים אחד שניים שלושה ארבעה חמישה שישה שבעה",
            HebrewNumbers.spell("052-1234567", HebrewNumbers.Mode.DIGITS),
        )
    }

    @Test fun insideASentence() {
        assertEquals("יש לי שלושה תפוחים", HebrewNumbers.spell("יש לי 3 תפוחים"))
        assertEquals("זה חמישה אחוז מהמחיר", HebrewNumbers.spell("זה 5% מהמחיר"))
    }
}
