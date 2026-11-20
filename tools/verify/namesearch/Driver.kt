// ---- hand-written driver; everything above is lifted from NameSearch.kt ----
import com.ibm.icu.text.DisplayContext
import com.ibm.icu.text.LocaleDisplayNames
import com.ibm.icu.util.ULocale

// The rule the lists used before (2026-11-20): both lowered in the phone's language.
fun oldRule(label: String, query: String, locale: Locale): Boolean = label.lowercase(locale).contains(query.lowercase(locale))

fun main() {
    val phones = listOf("en", "hi", "gu", "mr", "bn", "ta", "te", "kn", "ml", "pa", "ur", "ar", "fa", "fr", "es", "de", "it", "pt", "ru", "uk",
        "cs", "sk", "pl", "tr", "vi", "th", "zh", "ja", "ko", "he", "el", "sv", "da", "fi", "hu", "ro", "hr", "sr", "id", "ms", "ne", "si",
        "my", "km", "lo", "am", "ka", "hy")
    val apps = listOf("WhatsApp", "Google Maps", "YouTube Music", "Gmail", "Instagram", "पेटीएम", "फ़ोनपे", "ગૂગલ પે", "Ölçüm", "Café Coffee Day")
    var typed = 0L; var notFound = 0L; var pairs = 0L; var lost = 0L; var gained = 0L
    val notFoundBy = java.util.TreeMap<String, Long>(); val lostBy = java.util.TreeMap<String, Long>(); val examples = ArrayList<String>()
    for (phone in phones) {
        val locale = Locale.forLanguageTag(phone)
        val names = LocaleDisplayNames.getInstance(ULocale.forLanguageTag(phone), DisplayContext.CAPITALIZATION_FOR_UI_LIST_OR_MENU)
        val labels = Locale.getISOLanguages().map { names.languageDisplayName(it) + " (" + it + ")" } + apps
        val search = NameSearch(locale)
        val primary = (com.ibm.icu.text.Collator.getInstance(locale) as com.ibm.icu.text.RuleBasedCollator).also { it.strength = com.ibm.icu.text.Collator.PRIMARY }
        fun finds(label: String, query: String): Boolean = when (NEG) {
            "old" -> oldRule(label, query, locale)
            "stringsearch" -> com.ibm.icu.text.StringSearch(query, java.text.StringCharacterIterator(label), primary).first() != com.ibm.icu.text.SearchIterator.DONE
            else -> query.isEmpty() || NameSearch.holds(search.weights(label), search.weights(query))
        }
        val queries = LinkedHashSet<String>()
        for (label in labels) {
            val lower = label.lowercase(locale)
            for (start in label.indices) {
                if (start > 0 && !Character.isWhitespace(label[start - 1]) && label[start - 1] != '(') continue
                for (end in start + 1..label.length) for (query in listOf(label.substring(start, end), lower.substring(start, minOf(end, lower.length)))) {
                    if (query.isBlank()) continue
                    queries.add(query)
                    typed++
                    if (!finds(label, query)) { notFound++; notFoundBy.merge(phone, 1L, Long::plus); if (examples.size < 8) examples.add("$phone '$query' did not find '$label'") }
                }
            }
        }
        val sample = queries.shuffled(java.util.Random(phone.hashCode().toLong())).take(1500)
        val labelWeights = labels.map { search.weights(it) }
        for (query in sample) {
            val queryWeights = search.weights(query)
            for ((index, label) in labels.withIndex()) {
                pairs++
                val before = oldRule(label, query, locale)
                val now = if (NEG == "old" || NEG == "stringsearch") finds(label, query) else NameSearch.holds(labelWeights[index], queryWeights)
                if (before && !now) { lost++; lostBy.merge(phone, 1L, Long::plus); if (examples.size < 16) examples.add("$phone '$query' lost '$label'") }
                if (now && !before) gained++
            }
        }
    }
    val en = NameSearch(Locale.ENGLISH); val fr = NameSearch(Locale.FRENCH); val hi = NameSearch(Locale.forLanguageTag("hi"))
    fun shows(s: NameSearch, label: String, query: String) = "'$query' in '$label': " + NameSearch.holds(s.weights(label), s.weights(query))
    println(shows(fr, "Français (fr)", "francais") + ", " + shows(en, "Norwegian Bokmål (nb)", "bokmal") + ", " + shows(hi, "फ़्रेंच (fr)", "फ") +
        ", " + shows(hi, "हिन्दी (hi)", "हिन्") + ", " + shows(en, "Hindi (hi)", "HIN"))
    println("a name typed from a word's start: $typed tries, not found $notFound $notFoundBy")
    println("against the old rule: $pairs pairs, found before and not now $lost $lostBy, found now and not before $gained")
    for (example in examples) println("  $example")
    val ok = notFound == 0L && lost == 0L && gained > 0L
    println(if (ok) "ALL PASS" else "FAILED")
    if (!ok) kotlin.system.exitProcess(1)
}
