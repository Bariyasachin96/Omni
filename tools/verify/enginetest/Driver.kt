// ---- hand-written driver; everything above is lifted from the real files ----
// THE TEST SENTENCE IS THE ENGINE'S OWN (owner, 2026-11-20), and the check that
// it is in the language's own script now asks the SYSTEM which script that is
// (ICU's UScript.getCode, through the app's own Unicode 18 table) instead of the
// table of sample sentences the app no longer has. Every pair of (a language the
// table had, a sentence of any of those languages) is judged by both:
//   * each language's own sentence must be accepted by the new check;
//   * a sentence in another script must be refused where the old check refused it;
//   * every other difference is listed, with the language, so it can be read.
fun main() {
    val samples = LinkedHashMap<String, String>()
    for (code in OldSampleKeys.keys) { val s = SampleTexts.get(code); if (s.isNotEmpty()) samples[code] = s }
    var cases = 0; var ownRefused = 0; var foreignAccepted = 0; var otherDiff = 0
    val ownRefusedLangs = ArrayList<String>(); val foreignLangs = HashMap<String, Int>(); val looser = HashMap<String, Int>()
    for ((code, own) in samples) {
        val iso2 = IsoCodes.toIso2(code) ?: code
        val locale = Locale(iso2)
        if (!NewCheck.fitsLanguage(own, locale)) { ownRefused++; ownRefusedLangs.add(code) }
        for ((other, text) in samples) {
            cases++
            val a = OldCheck.fitsLanguage(text, locale); val b = NewCheck.fitsLanguage(text, locale)
            if (a == b) continue
            if (!a && b) { foreignAccepted++; foreignLangs[code] = (foreignLangs[code] ?: 0) + 1 }
            else { otherDiff++; looser[code] = (looser[code] ?: 0) + 1 }
        }
    }
    println("enginetest: " + samples.size + " languages, " + cases + " (language, sentence) pairs")
    println("  own sentence refused by the new check: " + ownRefused + (if (ownRefusedLangs.isEmpty()) "" else " " + ownRefusedLangs))
    println("  refused before, accepted now (the system knows no script for the language): " + foreignAccepted +
        (if (foreignLangs.isEmpty()) "" else " " + foreignLangs.toSortedMap()))
    println("  accepted before, refused now: " + otherDiff + (if (looser.isEmpty()) "" else " " + looser.toSortedMap()))
    val hindiEnglish = NewCheck.fitsLanguage("This is an example of speech synthesis.", Locale("hi"))
    val japanese = NewCheck.fitsLanguage(SampleTexts.get("jpn"), Locale("ja"))
    println("  English for Hindi: " + (if (hindiEnglish) "ACCEPTED (wrong)" else "refused") + "; Japanese for Japanese: " + (if (japanese) "accepted" else "REFUSED (wrong)"))
    val serbianLatin = NewCheck.fitsLanguage("Ovo je primer govora.", Locale.Builder().setLanguage("sr").setScript("Latn").build())
    println("  Latin Serbian for an sr-Latn voice: " + (if (serbianLatin) "accepted" else "REFUSED (wrong)"))
    // The two differences the system explains, and nothing else:
    //   pas  the old table's Pashto sentence sat under "pas", which is Papasena
    //        (Latin, Indonesia) -- Pashto voices are "pus", so none ever reached
    //        it; the system says Latin for "pas" and Arabic for Pashto itself.
    //   sat  Santali: the table's sentence was Devanagari; the system's own
    //        script for it is Ol Chiki (CLDR likely subtags: sat_Olck_IN).
    val explained = setOf("pas", "sat")
    val unexplained = (ownRefusedLangs + foreignLangs.keys + looser.keys).filter { it !in explained }
    val pashto = NewCheck.fitsLanguage(SampleTexts.get("pas"), Locale("ps"))
    println("  Pashto's own sentence for a Pashto voice (ps): " + (if (pashto) "accepted" else "REFUSED (wrong)"))
    println("  differences outside the two the system explains: " + unexplained)
    val ok = unexplained.isEmpty() && !hindiEnglish && japanese && serbianLatin && pashto
    println(if (ok) "SAME DECISIONS" else "DIFFER")
    if (!ok) System.exit(1)
}
