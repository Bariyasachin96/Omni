
// ---- hand-written driver; everything above is lifted verbatim ----
// The reference is the library's own comparison: the names sorted (stably) with
// java.text.Collator.compare on the names themselves. `run.sh broken` sorts with
// the hand fold that LangStore had until 2026-11-19 (NFD, combining marks
// removed) and must FAIL: that fold dropped Indic vowel signs and folded letters
// several languages sort apart (Swedish a-ring/a-umlaut, Turkish dotted I).
val COMBINING_MARKS = "\\p{M}".toRegex()
fun oldFold(text: String): String =
    java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFD).replace(COMBINING_MARKS, "")
fun librarySort(names: List<String>): List<String> {
    val collator = java.text.Collator.getInstance()
    return names.sortedWith { l, r -> collator.compare(l, r) }
}
fun librarySortCodes(codes: Collection<String>, map: Map<String, String>): List<String> {
    val collator = java.text.Collator.getInstance()
    return codes.sortedWith { l, r -> collator.compare(map[l] ?: l, map[r] ?: r) }
}
fun oldSort(names: List<String>): List<String> {
    val collator = java.text.Collator.getInstance()
    return names.map { oldFold(it) to it }.sortedWith { l, r -> collator.compare(l.first, r.first) }.map { it.second }
}
fun main(args: Array<String>) {
    val broken = args.isNotEmpty()
    val rnd = java.util.Random(5)
    val locales = java.util.Locale.getAvailableLocales()
    val defaults = listOf("en-US", "hi-IN", "gu-IN", "ar", "de", "sv", "tr", "zh-CN", "ja", "fr", "es", "th", "vi", "ru", "pl", "mr-IN", "bn-IN", "ta-IN", "te-IN", "ur").map { java.util.Locale.forLanguageTag(it) }
    var cases = 0; var bad = 0
    for (def in defaults) {
        java.util.Locale.setDefault(def)
        // every language name Java knows, in this display locale, plus odd ones
        val all = locales.map { it.getDisplayLanguage(def) }.filter { it.isNotEmpty() }.distinct() +
            listOf("", "\u00c5ngstr\u00f6m", "angstrom", "\u00c9w\u00e9", "ewe", "Ewe", "\u0152", "oe", "\u00df", "ss", "\u0130", "i", "\u0131",
                   "\u0939\u093f\u0928\u094d\u0926\u0940", "\u0939\u0902\u0917\u0947\u0930\u0940", "\u0438\u0439", "\u0438\u0438")
        repeat(400) {
            val n = 1 + rnd.nextInt(200)
            val names = MutableList(n) { all[rnd.nextInt(all.size)] }   // duplicates allowed: stability matters
            val a = librarySort(names)
            val b = if (broken) oldSort(names) else sortedByName(names) { it }
            cases++; if (a != b) { bad++; if (bad < 3) println("DIFF $def") }
            // the EngineFinder shape: codes in a LinkedHashSet, names in a map, some missing
            val codes = LinkedHashSet<String>(); val map = HashMap<String, String>()
            repeat(n) { val c = "c" + rnd.nextInt(300); codes.add(c); if (rnd.nextInt(6) != 0) map[c] = all[rnd.nextInt(all.size)] }
            val c1 = librarySortCodes(codes, map)
            val c2 = if (broken) codes.map { oldFold(map[it] ?: it) to it }.sortedWith { l, r -> java.text.Collator.getInstance().compare(l.first, r.first) }.map { it.second }
                     else sortedByName(codes) { map[it] ?: it }
            cases++; if (c1 != c2) { bad++; if (bad < 3) println("DIFF codes $def") }
        }
    }
    // WHAT WAS COMPARED, IN FIGURES, AS THE LAST LINE (2026-12-25). The run ended on the word IDENTICAL or FAILED, so a red
    // run's annotation carried a word and no count. `cases` is coverage - a fall means fewer cases were walked - and `differ`
    // is quality, red at any number. A run that compared nothing is refused rather than read as agreement.
    if (cases == 0) {
        println("CANNOT SEE: no case was compared, so two sides that did nothing would read as identical")
        kotlin.system.exitProcess(1)
    }
    println("HARNESS VERDICT: " + (if (bad == 0) "PASS" else "FAIL") + " sortkeys cases=$cases differ=$bad")
    if (bad != 0) kotlin.system.exitProcess(1)
}
