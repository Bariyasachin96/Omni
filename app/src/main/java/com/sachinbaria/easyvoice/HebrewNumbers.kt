package com.sachinbaria.easyvoice

// ==========================================================================
//  HEBREW NUMBERS (2026-12-23). The Hebrew path drops digits: Nakdimon's
//  alphabet is Hebrew letters, so a "3" is normalised away and the phonemes for
//  it never exist. Measured: "זה 5% מהמחיר" came out as zˈe mehameχˈiʁ, the 5
//  and the % gone. So the digits are turned into Hebrew words BEFORE Nakdimon
//  sees the text, and Nakdimon points them like any other word.
//
//  GENDER IS THE DECISION. Hebrew cardinals agree with the noun: שלושה תפוחים
//  (m) but שלוש נשים (f), and 2, 11 to 19 the same. A number with no noun in
//  front of it cannot be resolved, so this table speaks the MASCULINE forms
//  (how Hebrew counts abstractly), and the caller can ask for feminine where
//  the app knows the noun. Runs of digits that are identifiers rather than
//  quantities (phone numbers, IDs) are read digit by digit, which has no
//  gender at all -- the caller says which with Mode.
//
//  Nothing here is ICU: the words are a table, and HebrewNumbersTest pins 41
//  cases (the same shape as the Chinese number tests).
// ==========================================================================
object HebrewNumbers {
    // 1..10, 11..19 built from the unit and עשרה/עשר.
    private val M = listOf(
        "", "אחד", "שניים", "שלושה", "ארבעה", "חמישה", "שישה", "שבעה", "שמונה", "תשעה", "עשרה",
    )
    private val F = listOf(
        "", "אחת", "שתיים", "שלוש", "ארבע", "חמש", "שש", "שבע", "שמונה", "תשע", "עשר",
    )
    private val TENS = listOf(
        "", "עשרה", "עשרים", "שלושים", "ארבעים", "חמישים", "שישים", "שבעים", "שמונים", "תשעים",
    )
    private val HUNDREDS = listOf(
        "", "מאה", "מאתיים", "שלוש מאות", "ארבע מאות", "חמש מאות", "שש מאות", "שבע מאות", "שמונה מאות", "תשע מאות",
    )

    enum class Mode { MASCULINE, FEMININE, DIGITS }

    // One to nineteen, which Hebrew does not compose. 2 is the construct form
    // here (שנים עשר, שתים עשרה), not the standalone שניים/שתיים.
    private fun teens(n: Int, feminine: Boolean): String {
        val units = if (feminine) F else M
        if (n <= 10) return units[n]
        val unit = if (n - 10 == 2) (if (feminine) "שתים" else "שנים") else units[n - 10]
        return if (feminine) "$unit עשרה" else "$unit עשר"
    }

    // A whole number below a million.
    private fun below1000(n: Int, feminine: Boolean): String {
        val parts = ArrayList<String>()
        val hundreds = n / 100
        val rest = n % 100
        if (hundreds > 0) parts.add(HUNDREDS[hundreds])
        if (rest > 0) {
            val word = when {
                rest <= 19 -> teens(rest, feminine)
                rest % 10 == 0 -> TENS[rest / 10]
                // 21..99: tens, then ו, then the unit.
                else -> TENS[rest / 10] + " ו" + (if (feminine) F[rest % 10] else M[rest % 10])
            }
            // After a hundreds word the last part takes a ו: מאה ואחד.
            parts.add(if (parts.isEmpty()) word else "ו" + word)
        }
        return parts.joinToString(" ")
    }

    // A whole number up to 999,999,999.
    private fun whole(n: Long, feminine: Boolean): String {
        if (n == 0L) return "אפס"
        val parts = ArrayList<String>()
        val millions = n / 1_000_000
        val thousands = (n / 1000) % 1000
        val rest = (n % 1000).toInt()
        if (millions > 0) {
            parts.add(if (millions == 1L) "מיליון" else "${below1000(millions.toInt(), false)} מיליון")
        }
        if (thousands > 0) {
            parts.add(
                when (thousands) {
                    1L -> "אלף"
                    2L -> "אלפיים"
                    3L -> "שלושת אלפים"
                    4L -> "ארבעת אלפים"
                    5L -> "חמשת אלפים"
                    6L -> "ששת אלפים"
                    7L -> "שבעת אלפים"
                    8L -> "שמונת אלפים"
                    9L -> "תשעת אלפים"
                    10L -> "עשרת אלפים"
                    else -> "${below1000(thousands.toInt(), false)} אלף"
                },
            )
        }
        if (rest > 0) {
            val word = below1000(rest, feminine)
            // The last part of a compound takes a ו ("מאה ואחד").
            if (parts.isEmpty()) parts.add(word) else parts.add("ו" + word)
        }
        return parts.joinToString(" ")
    }

    // Digit by digit, for a run that is an identifier rather than a quantity.
    private val DIGIT_NAMES = listOf("אפס", "אחד", "שניים", "שלושה", "ארבעה", "חמישה", "שישה", "שבעה", "שמונה", "תשעה")
    private val DIGIT_NAMES_F = listOf("אפס", "אחת", "שתיים", "שלוש", "ארבע", "חמש", "שש", "שבע", "שמונה", "תשע")

    private fun digitByDigit(digits: String, feminine: Boolean): String =
        digits.filter { it.isDigit() }.map { d -> (if (feminine) DIGIT_NAMES_F else DIGIT_NAMES)[d.digitToInt()] }.joinToString(" ")

    private val NUMBER = Regex("\\d+(?:[.,]\\d+)?")

    // The text with every number read out. A decimal point is נקודה, a percent
    // sign is אחוז after the number (the Hebrew order, unlike Chinese).
    fun spell(text: String, mode: Mode = Mode.MASCULINE): String {
        val feminine = mode == Mode.FEMININE
        var out = text
        out = Regex("(\\d+(?:[.,]\\d+)?)\\s*[%％]").replace(out) { m ->
            val value = m.groupValues[1]
            val words = if (mode == Mode.DIGITS) digitByDigit(value, false) else spokenNumber(value, feminine)
            "$words אחוז"
        }
        if (mode == Mode.DIGITS) {
            // An identifier keeps its digits only: 052-1234567 is read as digits,
            // and the hyphen is not spoken.
            out = Regex("\\d[\\d-]*").replace(out) { m -> digitByDigit(m.value, false) }
        } else {
            out = NUMBER.replace(out) { m -> spokenNumber(m.value, feminine) }
        }
        return out
    }

    // A whole number in the caller's gender; a decimal in the feminine, which is
    // how Hebrew reads fractions (שלוש נקודה חמש).
    private fun spokenNumber(value: String, feminine: Boolean): String {
        val parts = value.split('.', ',')
        if (parts.size == 1) return whole(parts[0].toLong(), feminine)
        return whole(parts[0].toLong(), true) + " נקודה " + digitByDigit(parts[1], true)
    }

}
