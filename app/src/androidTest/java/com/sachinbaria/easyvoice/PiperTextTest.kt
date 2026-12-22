package com.sachinbaria.easyvoice

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

// THE TEXT RULES, RUN ON A DEVICE (owner, 2026-12-22: "Hindi aur English theek
// se bole"). PiperText.prepare rewrites what a Piper voice is handed before
// eSpeak NG sees it, and its month names, dates and numbers come from
// android.icu -- the platform's own locale data, which exists on the device and
// nowhere else. So this is where the rules are proved: an emulator runs them and
// compares the exact text, and tools/verify/speechtext then phonemises the SAME
// expected strings (its cases.tsv third column) with the real eSpeak NG, so the
// sound and the text cannot drift apart without one of the two failing.
//
// Every case below is a defect that was measured on the real path, or a shape
// that must NOT change because eSpeak already reads it right.
@RunWith(AndroidJUnit4::class)
class PiperTextTest {
    // forLanguageTag, not the two-argument constructor: that one is deprecated and
    // this file is compiled with -Werror (run #1147 died here, after lint).
    private val hindi = Locale.forLanguageTag("hi-IN")
    private val english = Locale.US

    private fun check(expected: String, raw: String, locale: Locale = hindi) =
        assertEquals(raw, expected, PiperText.prepare(raw, locale))

    // ---- Devanagari: an abbreviation is a word, not a full stop --------------
    @Test fun doctor() = check("डॉक्टर शर्मा आए।", "डॉ. शर्मा आए।")
    @Test fun kilometres() = check("यह 5 किलोमीटर दूर है।", "यह 5 कि.मी. दूर है।")
    @Test fun abbreviationSign() = check("डॉक्टर शर्मा आए।", "डॉ॰ शर्मा आए।")
    // No space after the danda: the danda ends a word, so the abbreviation
    // after it still starts one.
    @Test fun afterDanda() = check("यह ठीक है।डॉक्टर शर्मा आए।", "यह ठीक है।डॉ. शर्मा आए।")
    @Test fun afterDash() = check("—डॉक्टर शर्मा आए।", "—डॉ. शर्मा आए।")

    // ---- a date is a date, not the word "slash" -----------------------------
    // The month name is android.icu's for hi-IN; the digits are Latin, which
    // every eSpeak voice reads.
    @Test fun date() = check("तारीख 22 दिसंबर 2026 है।", "तारीख 22/12/2026 है।")
    @Test fun dateWithDashes() = check("तारीख 22 दिसंबर 2026 है।", "तारीख 22-12-2026 है।")
    // 2024 is a leap year, so 29 February is a real date and is rewritten. The
    // month's WORD is ICU's and is deliberately not pinned here; what matters is
    // that a real date is recognised, in the Gregorian calendar the digits mean.
    @Test fun leapDay() {
        val prepared = PiperText.prepare("तारीख 29/02/2024 है।", hindi)
        assertTrue(prepared, prepared.startsWith("तारीख 29 "))
        assertTrue(prepared, prepared.endsWith(" 2024 है।"))
        assertTrue(prepared, !prepared.contains('/'))
    }
    // 2023 is not: 29 February does not exist, so the text is left exactly as it
    // is rather than invented into a date.
    @Test fun commonYear29February() = check("तारीख 29/02/2023 है।", "तारीख 29/02/2023 है।")
    // 31 February is not a date either.
    @Test fun thirtyFirstOfFebruary() = check("तारीख 31/02/2026 है।", "तारीख 31/02/2026 है।")

    // ---- ₹ is rupees --------------------------------------------------------
    @Test fun rupees() = check("मेरे पास 500 रुपये हैं।", "मेरे पास ₹500 हैं।")

    // ---- the Hindi decimal word --------------------------------------------
    @Test fun decimal() = check("दाम 12 दशमलव 5 प्रतिशत बढ़ा।", "दाम 12.5 प्रतिशत बढ़ा।")

    // ---- English ------------------------------------------------------------
    @Test fun englishDate() = check("Meeting on 22 December 2026.", "Meeting on 22/12/2026.", english)
    // yyyy-mm-dd is the other order, and the sentence's full stop after the year
    // belongs to the sentence, not to the number.
    @Test fun isoDate() = check("Meeting on 22 December 2026.", "Meeting on 2026-12-22.", english)
    @Test fun isoDateHindi() = check("तारीख 22 दिसंबर 2026 है।", "तारीख 2026-12-22 है।")
    @Test fun doctorEnglish() = check("Doctor Smith arrived at 10:30 a.m.", "Dr. Smith arrived at 10:30 a.m.", english)
    @Test fun number() = check("Number 5 is ready.", "No. 5 is ready.", english)
    @Test fun street() = check("Saint Mary Road is 5 km away.", "St. Mary Rd. is 5 km away.", english)

    // ---- and what must NOT change: eSpeak already reads these --------------
    @Test fun writtenRupees() = check("मेरे पास 500 रुपये हैं।", "मेरे पास 500 रुपये हैं।")
    @Test fun lakhGrouping() = check("कुल 1,00,000 लोग आए।", "कुल 1,00,000 लोग आए।")
    @Test fun clockTime() = check("मीटिंग 10:30 बजे है।", "मीटिंग 10:30 बजे है।")
    @Test fun question() = check("क्या हाल है?", "क्या हाल है?")
    @Test fun englishCurrency() = check("It costs \$500.", "It costs \$500.", english)
    @Test fun englishDecimal() = check("That is 12.5% of the total.", "That is 12.5% of the total.", english)
    // The decimal word follows the CHUNK's language, which is the voice that speaks
    // it: digits have no script of their own (ASCII digits are Common), and the
    // chunker has already decided the language before prepare runs. A Latin chunk
    // keeps its decimal as it is, whatever sentence it came from.
    @Test fun latinDecimalInLatinChunk() = check("Model 12.5 launch", "Model 12.5 launch", english)
    // A fraction and a range are not dates.
    @Test fun fractionIsNotADate() = check("Add 3/4 cup.", "Add 3/4 cup.", english)
    @Test fun rangeIsNotADate() = check("Pages 10-12.", "Pages 10-12.", english)
    // "no." at the end of a sentence is the word, not the number abbreviation.
    @Test fun sentenceEndingNo() = check("I said no.", "I said no.", english)
}
