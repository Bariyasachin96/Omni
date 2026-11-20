// ---- hand-written driver; everything above is lifted from LangStore.kt ----
import com.ibm.icu.text.ListFormatter
import com.ibm.icu.util.ULocale
import java.util.Locale

fun localeOf(language: String, country: String = "", variant: String = ""): Locale = Locale(language, country, variant)
// libcore's Locale.getDisplayLanguage(Locale) and getDisplayCountry(Locale), with
// LocaleNative's ICU call (ICU getDisplayLanguage/Country on the BCP 47 tags).
fun bcp47Alpha(s: String, low: Int, high: Int) = s.length in low..high && s.all { it in 'a'..'z' || it in 'A'..'Z' }
fun androidLanguage(target: Locale, display: Locale): String {
    val code = target.language
    if (code.isEmpty()) return ""
    val normalized = code.lowercase(Locale.ROOT)
    if (!bcp47Alpha(normalized, 2, 3) || normalized == "und") return code
    return ULocale.forLanguageTag(target.toLanguageTag()).getDisplayLanguage(ULocale.forLanguageTag(display.toLanguageTag()))
}
fun androidCountry(country: String, display: Locale): String {
    if (country.isEmpty()) return ""
    val upper = country.uppercase(Locale.ROOT)
    if (!bcp47Alpha(upper, 2, 2) && !(upper.length == 3 && upper.all { it in '0'..'9' })) return country
    return ULocale.forLanguageTag(Locale("", upper).toLanguageTag()).getDisplayCountry(ULocale.forLanguageTag(display.toLanguageTag()))
}

fun main() {
    val codes = java.util.TreeSet(Locale.getISOLanguages().toList())
    for (u in ULocale.getAvailableLocales()) codes.add(u.language)
    codes.addAll(listOf("iw", "in", "ji", "jw", "mo", "tl", "fil", "no", "nb", "nn", "zxx", "und", "cmn", "yue", "hne", "bho", "awa", "sat",
        "mni", "x", "abcd", "abcde", "toolongcode", "q1", ""))
    val displays = java.util.TreeSet<String>(); for (u in ULocale.getAvailableLocales()) displays.add(u.toLanguageTag())
    var same = 0L; var capitals = 0L; var other = 0L; var countrySame = 0L; var countryOther = 0L
    val capitalsBy = java.util.TreeMap<String, Long>(); val examples = ArrayList<String>(); val otherExamples = ArrayList<String>()
    for (tag in displays) {
        val display = Locale.forLanguageTag(tag)
        Locale.setDefault(display)
        for (code in codes) {
            val target = Locale(code)
            val before = androidLanguage(target, display); val now = Names.languageName(target)
            when {
                before == now -> same++
                before.lowercase(display) == now.lowercase(display) -> {
                    capitals++; capitalsBy.merge(display.language, 1L, Long::plus)
                    if (examples.size < 6 && display.language in listOf("fr", "es", "ru")) examples.add("$tag $code: '$before' -> '$now'")
                }
                else -> { other++; if (otherExamples.size < 10) otherExamples.add("$tag $code: '$before' vs '$now'") }
            }
        }
        for (region in Locale.getISOCountries().toList() + listOf("419", "001", "xx", "XYZ", "12", "")) {
            if (androidCountry(region, display) == Names.countryName(region)) countrySame++
            else { countryOther++; if (otherExamples.size < 10) otherExamples.add("$tag region $region: '${androidCountry(region, display)}' vs '${Names.countryName(region)}'") }
        }
    }
    println("languages: ${displays.size} phone languages x ${codes.size} codes: same $same, capitals only $capitals, otherwise $other")
    println("  capitals changed by phone language: $capitalsBy")
    for (e in examples) println("  $e")
    println("countries: same $countrySame, otherwise $countryOther")
    for (e in otherExamples) println("  differs: $e")
    // ListFormatter (Android 8+) for an app's languages
    val lists = listOf("en", "hi", "gu", "fr", "ar").map { tag ->
        val l = Locale.forLanguageTag(tag); Locale.setDefault(l)
        tag + ": " + ListFormatter.getInstance(l).format(listOf("hi", "mr", "ne").map { Names.languageName(Locale(it)) })
    }
    for (line in lists) println("  list $line")
    val ok = other == 0L && countryOther == 0L && capitals > 0L && (capitalsBy["fr"] ?: 0L) > 0L
    println(if (ok) "ALL PASS" else "FAILED")
    if (!ok) kotlin.system.exitProcess(1)
}
