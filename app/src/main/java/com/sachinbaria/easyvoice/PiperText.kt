package com.sachinbaria.easyvoice

import android.icu.text.BreakIterator
import android.icu.text.DateFormatSymbols
import android.icu.text.NumberFormat
import android.icu.util.GregorianCalendar
import android.icu.util.ULocale
import java.util.Locale

// ==========================================================================
//  THE TEXT A PIPER VOICE IS HANDED, BEFORE eSPEAK NG SEES IT
//  (owner, 2026-12-22: "Hindi aur English theek se bole", then "wherever a
//  library or component already does the job, use it instead of hand-written
//  code").
//
//  A Piper voice reads eSpeak NG's phonemes (piper_bridge.c) and there is no
//  engine after it to repair anything, so anything eSpeak gets wrong here is
//  heard. Three defects were measured on the real path -- tools/verify/speechtext
//  prints the IPA of the app's own chunks through eSpeak NG at the commit the
//  APK carries -- and are fixed in the text:
//
//  1. AN ABBREVIATION'S FULL STOP ENDS THE SENTENCE. "डॉ. शर्मा आए।" was "ḍo" +
//     a sentence end + "शर्मा आए"; "कि.मी." was "ki" and "mi"; "No. 5" was "no"
//     + a full stop + "five"; "Rd." the letters R D. Each is expanded to the
//     word it stands for and the mark goes with it. NO LIBRARY DOES THIS -- an
//     abbreviation expander for speech is not in ICU or anywhere on the device,
//     so the table below is ours and stays ours.
//  2. A NUMERIC DATE IS READ AS THE WORD "SLASH". "22/12/2026" came out
//     "bāis (en)slˈaʃ(hi) bārah ..." -- English words inside a Hindi sentence.
//     The month names are android.icu's now (DateFormatSymbols, in the voice's
//     own locale, so a Marathi, Gujarati or Bengali voice gets ITS month names)
//     and the date's validity is the platform Calendar's. The two sets of twelve
//     strings this file used to carry are gone.
//  3. "₹" IS SILENT, AND eSPEAK'S HINDI DECIMAL IS WRONG. "₹500" was read "five
//     hundred" with no currency; "12.5" was "dəsəmlo" instead of दशमलव. The
//     amount is formatted by android.icu's NumberFormat (the locale's own
//     grouping and digits); the two words a speaker actually says -- रुपये and
//     दशमलव -- are not in any library, so they are here.
//
//  WHY THIS IS KOTLIN AND NOT THE NATIVE CORE. ICU4C is not in the NDK's public
//  API, so the platform's locale data is reachable only from Kotlin. The native
//  side now takes plain text: piper_bridge.c no longer rewrites anything.
//
//  WHAT IS DELIBERATELY NOT REWRITTEN, because eSpeak already reads it right and
//  the harness keeps a case for each: "$500" ("five hundred dollars"), "12.5" in
//  English, "10:30", "1,00,000" ("ek lakh"), "%", and the danda.
//
//  PROVEN BY: app/src/androidTest/.../PiperTextTest.kt, which runs on an
//  emulator in CI and holds what each case must produce, and
//  tools/verify/speechtext, which phonemises both the raw and the prepared text
//  with the real eSpeak NG and asserts the raw run gets the same cases wrong.
// ==========================================================================
object PiperText {
    // One abbreviation and what it is read as. `needs` is how the next word has
    // to look for the entry to apply, so "no." at the end of a sentence stays a
    // word and "No. 5" becomes a number.
    private class Abbrev(val from: String, val to: String, val needs: Int = ANY)

    private const val ANY = 0
    private const val CAPITAL = 1
    private const val DIGIT = 2

    // Devanagari first: the owner's language, and the one where a stem is not a
    // word of its own, so an abbreviation read as a stem is never a near miss.
    // "कि." alone is the common word "that", which is why the multi-part forms
    // are matched whole ("कि.मी.") rather than stem by stem.
    private val ABBREVIATIONS = listOf(
        Abbrev("कि.मी.", "किलोमीटर"), Abbrev("कि॰मी॰", "किलोमीटर"),
        Abbrev("कि.ग्रा.", "किलोग्राम"), Abbrev("कि॰ग्रा॰", "किलोग्राम"),
        Abbrev("डॉ.", "डॉक्टर"), Abbrev("डॉ॰", "डॉक्टर"),
        Abbrev("प्रो.", "प्रोफेसर"), Abbrev("प्रो॰", "प्रोफेसर"),
        Abbrev("नं.", "नंबर"), Abbrev("नं॰", "नंबर"),
        Abbrev("पृ.", "पृष्ठ"), Abbrev("पृ॰", "पृष्ठ"),
        Abbrev("ई.", "ईस्वी"), Abbrev("ई॰", "ईस्वी"),
        Abbrev("कु.", "कुमारी"), Abbrev("कु॰", "कुमारी"),
        // English: each one is here because the IPA showed eSpeak getting it
        // wrong, not because a style guide would expand it.
        Abbrev("Mr.", "Mister", CAPITAL), Abbrev("Mrs.", "Misses", CAPITAL),
        Abbrev("Dr.", "Doctor", CAPITAL), Abbrev("Prof.", "Professor", CAPITAL),
        Abbrev("St.", "Saint", CAPITAL), Abbrev("Rd.", "Road"), Abbrev("Ave.", "Avenue"),
        Abbrev("No.", "Number", DIGIT),
        Abbrev("e.g.", "for example"), Abbrev("i.e.", "that is"), Abbrev("etc.", "et cetera"),
        Abbrev("vs.", "versus"), Abbrev("Ltd.", "Limited", CAPITAL), Abbrev("Pvt.", "Private", CAPITAL),
    ).sortedByDescending { it.from.length }        // the longest match wins

    // dd/mm/yyyy, dd-mm-yyyy, dd.mm.yyyy: the same separator twice, a four-digit
    // year, and no digit or letter glued to either end ("3/4" is a fraction,
    // "10-12" a range, "1.2.3" a version, and none of them is a date).
    // A full stop AFTER the year is the sentence's, not the number's: it ends a
    // date ("Meeting on 22/12/2026.") unless another digit follows it, which is
    // what makes "1.2.3.4" one number. The same on both sides. yyyy-mm-dd is the
    // other order. (Run #1150 caught the first version of this: it refused the
    // sentence-ending full stop, so an English date was never rewritten.)
    private val DATE = Regex("""(?<![\p{L}\p{N}])(?<!\p{N}\.)(\d{1,2})([/.\-])(\d{1,2})\2(\d{4})(?!\p{N})(?!\.\p{N})""")
    private val ISO_DATE = Regex("""(?<![\p{L}\p{N}])(?<!\p{N}\.)(\d{4})-(\d{2})-(\d{2})(?!\p{N})(?!\.\p{N})""")

    // "₹500", "₹ 500", "₹1,00,000.50": the amount is formatted by ICU and the
    // word a speaker says follows it. "₹" alone is read as the word.
    private val CURRENCY = Regex("""₹\s?(\d[\d,]*(?:\.\d+)?)""")

    // A decimal in Devanagari text: eSpeak's own word for the point is
    // "dəsəmlo"; the written word is read correctly.
    private val DECIMAL = Regex("""(?<![\p{L}\p{N}.])(\d+)\.(\d+)(?![\p{N}.])""")

    // The Devanagari BLOCK, by the platform's own name for it (2026-12-25):
    // 0x0900..0x097F IS Character.UnicodeBlock.DEVANAGARI, so this is the same
    // predicate over every code point -- checked exhaustively, 0 of 1,114,112
    // differ -- and the range no longer has to be written out here.
    //
    // NOT Character.UnicodeScript.DEVANAGARI: danda and double danda (U+0964,
    // U+0965) are script COMMON and sit inside this block, so a script test would
    // stop every Hindi sentence counting as Devanagari, and Vedic Extensions and
    // Devanagari Extended sit outside the block and would start counting. The
    // script enum also gains constants per platform release.
    //
    // The digits and danda are inside this block, so they still answer yes. A
    // letter or digit of any script is java.util.regex's \p{L} and \p{N} where a
    // word boundary is tested, not a hand-rolled byte walk.
    private fun isDevanagari(text: String): Boolean =
        text.any { Character.UnicodeBlock.of(it.code) == Character.UnicodeBlock.DEVANAGARI }

    // The voice's own locale, pinned to two things a written numeric date needs:
    // Latin digits (every eSpeak voice reads those, whatever the locale's default
    // numbering system is) and the Gregorian calendar. "22/12/2026" is a
    // Gregorian date; a voice whose locale defaults to another calendar (Thai
    // Buddhist, Japanese imperial, Hijri) must not have it read or named by that
    // one, so the chronology is asked for explicitly and only the month's WORD
    // comes from the locale.
    private fun dateLocale(locale: Locale): ULocale = ULocale.forLocale(locale)
        .setKeywordValue("numbers", "latn")
        .setKeywordValue("calendar", "gregorian")

    private fun writeDate(day: Int, month: Int, year: Int, locale: Locale): String? {
        if (day < 1 || day > 31 || month < 1 || month > 12 || year < 1000) return null
        val ulocale = dateLocale(locale)
        // Is it a real date? A non-lenient GregorianCalendar is the platform's own
        // answer: it throws for 31 February and for 29 February in a common year,
        // which is exactly the check this needs. clear() first, so no field of
        // today's date survives into the comparison.
        // (Not SimpleDateFormat: lint's SimpleDateFormat rule wants a
        // java.util.Locale and cannot see a ULocale, and the repo's lint gate is
        // fatal -- run #1140's accessibility job died on it.)
        val calendar = GregorianCalendar(ulocale).apply { isLenient = false }
        calendar.clear()
        calendar.set(year, month - 1, day)
        try { calendar.time } catch (_: IllegalArgumentException) { return null }
        // The month name is the locale's, from ICU's own symbols table.
        val months = DateFormatSymbols(ulocale).months
        if (month > months.size || months[month - 1].isEmpty()) return null
        return "$day ${months[month - 1]} $year"
    }

    private fun rewriteDates(text: String, locale: Locale): String {
        var out = text
        for (match in DATE.findAll(text).toList().asReversed()) {
            val day = match.groupValues[1].toIntOrNull() ?: continue
            val month = match.groupValues[3].toIntOrNull() ?: continue
            val year = match.groupValues[4].toIntOrNull() ?: continue
            val written = writeDate(day, month, year, locale) ?: continue
            out = out.replaceRange(match.range, written)
        }
        for (match in ISO_DATE.findAll(out).toList().asReversed()) {
            val year = match.groupValues[1].toIntOrNull() ?: continue
            val month = match.groupValues[2].toIntOrNull() ?: continue
            val day = match.groupValues[3].toIntOrNull() ?: continue
            val written = writeDate(day, month, year, locale) ?: continue
            out = out.replaceRange(match.range, written)
        }
        return out
    }

    private fun rewriteCurrency(text: String): String {
        if (!text.contains('₹')) return text
        val devanagari = isDevanagari(text)
        val word = if (devanagari) "रुपये" else "rupees"
        val number = NumberFormat.getNumberInstance(
            if (devanagari) Locale.forLanguageTag("hi-IN") else Locale.ENGLISH)
        return CURRENCY.replace(text) { match ->
            val amount = match.groupValues[1].replace(",", "").toDoubleOrNull()
            if (amount == null) {
                word
            } else {
                // The amount in the locale's own grouping and digits; a fraction
                // is spoken with the same word the decimal rule uses, never with
                // eSpeak's own Hindi word for the point.
                val formatted = number.format(amount)
                val spoken = if (formatted.contains('.')) {
                    formatted.substringBefore('.') + (if (devanagari) " दशमलव " else " point ") +
                        formatted.substringAfter('.')
                } else formatted
                spoken + " " + word
            }
        }
    }

    private fun rewriteDecimals(text: String): String {
        if (!isDevanagari(text)) return text
        return DECIMAL.replace(text) { match ->
            match.groupValues[1] + " दशमलव " + match.groupValues[2]
        }
    }

    private fun expandAbbreviations(text: String): String {
        if (text.isEmpty()) return text
        // Word starts, from the platform's own word iterator: a letter or digit
        // of any script means "inside a word", so an abbreviation after a danda,
        // an em dash or a quote is still at the start of one.
        val words = BreakIterator.getWordInstance()
        words.setText(text)
        var start = words.first()
        val starts = HashSet<Int>()
        while (start != BreakIterator.DONE) { starts.add(start); start = words.next() }
        val out = StringBuilder(text.length + 16)
        var at = 0
        while (at < text.length) {
            val hit = if (at in starts) ABBREVIATIONS.firstOrNull { entry ->
                text.startsWith(entry.from, at) && when (entry.needs) {
                    CAPITAL -> nextWordIsCapital(text, at + entry.from.length)
                    DIGIT -> nextIsDigit(text, at + entry.from.length)
                    else -> true
                }
            } else null
            if (hit == null) { out.append(text[at]); at++; continue }
            out.append(hit.to)
            val end = at + hit.from.length
            // The mark that was there is gone; if the abbreviation was the last
            // thing in the text it WAS the sentence end.
            if (text.substring(end).isBlank()) out.append('.')
            at = end
        }
        return out.toString()
    }

    private fun nextWordIsCapital(text: String, from: Int): Boolean {
        var at = from
        while (at < text.length && text[at].isWhitespace()) at++
        return at < text.length && text[at].isUpperCase()
    }

    private fun nextIsDigit(text: String, from: Int): Boolean {
        var at = from
        while (at < text.length && text[at].isWhitespace()) at++
        return at < text.length && text[at].isDigit()
    }

    /** The text a Piper voice is handed, prepared for the voice's own locale. */
    @JvmStatic
    fun prepare(text: String, locale: Locale): String {
        if (text.isEmpty()) return text
        // A quick refusal for the common case: nothing here can change it.
        if (!text.contains('.') && !text.contains('/') && !text.contains('-') &&
            !text.contains('₹') && !isDevanagari(text)) return text
        var out = text
        out = rewriteDates(out, locale)     // before decimals: 22.12.2026 is a date
        out = rewriteCurrency(out)
        out = rewriteDecimals(out)
        out = expandAbbreviations(out)
        return out
    }
}
