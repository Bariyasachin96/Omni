// See run.sh. Appended after the lifted code (Merge.kt); no imports here.

// Locale's ISO3 getters as ANDROID answers them (libcore Locale.java, AOSP main):
// a three-letter code is returned as is, an empty one is "", anything else asks
// ICU (counted here), which throws MissingResourceException for an unknown
// code. The ICU answer itself comes from the JDK's table.
var icuQuestions = 0L
var localesBuilt = 0L
fun java.util.Locale.androidIso3Language(): String {
    val lang = language
    if (lang.length == 3) return lang
    if (lang.isEmpty()) return ""
    icuQuestions++
    return java.util.Locale(lang).isO3Language
}
fun java.util.Locale.androidIso3Country(): String {
    val region = country
    if (region.length == 3) return region
    if (region.isEmpty()) return ""
    icuQuestions++
    return java.util.Locale("", region).isO3Country
}
@Suppress("DEPRECATION")
fun countedLocaleOf(language: String, country: String = "", variant: String = ""): java.util.Locale {
    localesBuilt++
    return java.util.Locale(language, country, variant)
}

typealias Voices = List<Pair<String, java.util.Locale>>

// HEAD's applyRead loop, line for line, around its list walk.
fun oldRead(rows: ArrayList<ScanVoice>, pkg: String, engine: String, voices: Voices) {
    for ((voiceName, loc) in voices) {
        if (voiceName.isEmpty()) continue
        Old.iso3Of(loc)                       // applyRead's own `code` (langs, display names)
        if (Old.addVoiceToMatchingEntry(rows, loc, pkg, voiceName)) continue
        rows.add(ScanVoice(pkg, engine, loc, arrayListOf("*Default")))
        Old.addVoiceToMatchingEntry(rows, loc, pkg, voiceName)
    }
}
// The tree's applyRead loop.
fun newRead(rows: ArrayList<ScanVoice>, byKey: MutableMap<Triple<String, String, String>, ScanVoice>,
            pkg: String, engine: String, voices: Voices) {
    for ((voiceName, loc) in voices) {
        if (voiceName.isEmpty()) continue
        val code = New.iso3Of(loc)
        New.mergeVoice(rows, byKey, pkg, engine, loc, code, voiceName)
    }
}
fun same(a: List<ScanVoice>, b: List<ScanVoice>): Boolean = a.size == b.size && a.indices.all { i ->
    val x = a[i]; val y = b[i]
    x.pkg == y.pkg && x.engineName == y.engineName && x.locale == y.locale && x.variants == y.variants && x.notFound == y.notFound
}

@Suppress("DEPRECATION")
fun main(args: Array<String>) {
    val n = args.getOrNull(0)?.toInt() ?: 3000
    val r = java.util.Random(20261120)

    // 1. The measured case, first, while the Locale cache is empty: an engine
    // shaped like Google's (75 languages, 471 voices), voices in random order.
    val jdk = java.util.Locale.getAvailableLocales().filter { it.language.length == 2 && it.country.length == 2 && it.variant.isEmpty() && it.script.isEmpty() }
        .distinctBy { it.language + "_" + it.country }.sortedBy { it.toString() }
    run {
        val rr = java.util.Random(1)
        val langs = jdk.distinctBy { it.language }.take(75)
        val per = IntArray(langs.size) { maxOf(1, (rr.nextGaussian() * 3.25 + 6.5).toInt()) }
        var voices = ArrayList<Pair<String, java.util.Locale>>()
        for ((i, l) in langs.withIndex()) for (k in 0 until per[i]) voices.add("${l.language}-${l.country.lowercase()}-x-v$k-local" to java.util.Locale(l.language, l.country))
        java.util.Collections.shuffle(voices, java.util.Random(7))
        icuQuestions = 0; localesBuilt = 0
        val oldRows = ArrayList<ScanVoice>(); oldRead(oldRows, "com.google.android.tts", "Google", voices)
        val oldQ = icuQuestions; val oldL = localesBuilt
        icuQuestions = 0; localesBuilt = 0
        val newRows = ArrayList<ScanVoice>(); newRead(newRows, HashMap(), "com.google.android.tts", "Google", voices)
        println("Google-sized engine (${voices.size} voices, ${langs.size} languages): ICU questions $oldQ -> $icuQuestions, Locales built $oldL -> $localesBuilt, rows ${oldRows.size} / ${newRows.size}" +
            (if (same(oldRows, newRows)) ", IDENTICAL" else ", DIFFER"))
        if (!same(oldRows, newRows)) { println("FAIL"); kotlin.system.exitProcess(1) }
    }

    // 2. Every shape: all JVM locales plus the awkward ones.
    val synthetic = listOf(
        java.util.Locale("hin", "IND"), java.util.Locale("en", "419"), java.util.Locale("es", "419"), java.util.Locale("", "US"),
        java.util.Locale("", ""), java.util.Locale("zz", "QQ"), java.util.Locale("xx"), java.util.Locale("cmn", "CN"),
        java.util.Locale("lzh"), java.util.Locale("zh", "CN"), java.util.Locale("zh", "TW"), java.util.Locale("ÄBC", "IN"),
        java.util.Locale("äbc", "IN"), java.util.Locale("Äbc"), java.util.Locale("e"), java.util.Locale("engl", "US"),
        java.util.Locale("en", "USA"), java.util.Locale("eng", "USA"), java.util.Locale("en", "us"), java.util.Locale("EN", "US"),
        java.util.Locale("en", "US", "POSIX"), java.util.Locale("ja", "JP", "JP"), java.util.Locale("th", "TH", "TH"),
        java.util.Locale.Builder().setLanguage("sr").setScript("Latn").setRegion("RS").build(), java.util.Locale("sr", "RS"),
        java.util.Locale("iw", "IL"), java.util.Locale("he", "IL"), java.util.Locale("in", "ID"), java.util.Locale("id", "ID"),
        java.util.Locale("no", "NO"), java.util.Locale("nb", "NO"), java.util.Locale("fil", "PH"), java.util.Locale("tl", "PH"),
        java.util.Locale("de", "DE", "1996"), java.util.Locale("x-none"), java.util.Locale("en", "ÄB"), java.util.Locale("en", "äb"),
        java.util.Locale("en", "ÄBC"), java.util.Locale("en", "äbc"), java.util.Locale("en", "GB"), java.util.Locale("en", "IN"),
        java.util.Locale("hi", "IN"), java.util.Locale("gu", "IN"), java.util.Locale("yue", "HK"), java.util.Locale("gan"))
    val pool = java.util.Locale.getAvailableLocales().toList() + synthetic
    val names = (1..40).map { "v$it" } + listOf("V1", "V2", "*Default", "", "vÄ", "vä")
    val pkgs = listOf("com.google.android.tts", "com.vocalizer", "com.eloquence")
    var scans = 0; var voicesSeen = 0L; var rowsSeen = 0L; var bad = 0
    fun check(what: String, reads: List<Triple<String, String, Voices>>) {
        val oldRows = ArrayList<ScanVoice>(); val newRows = ArrayList<ScanVoice>(); val byKey = java.util.TreeMap<Triple<String, String, String>, ScanVoice>(New.rowKeyOrder)
        for ((pkg, engine, voices) in reads) { oldRead(oldRows, pkg, engine, voices); newRead(newRows, byKey, pkg, engine, voices) }
        scans++; voicesSeen += reads.sumOf { it.third.size }; rowsSeen += oldRows.size
        if (!same(oldRows, newRows)) {
            bad++
            if (bad <= 5) println("DIFFER ($what): old ${oldRows.size} rows, new ${newRows.size} rows; first old " +
                oldRows.take(3).map { it.locale.toString() + it.variants } + " new " + newRows.take(3).map { it.locale.toString() + it.variants })
        }
    }
    // the awkward pairs, each on its own
    for (a in synthetic) for (b in synthetic) check("pair $a / $b", listOf(Triple(pkgs[0], "G", listOf("p" to a, "q" to b, "p" to b, "Q" to a))))
    // every JVM locale, one engine, twice over in another order
    val all = pool.mapIndexed { i, l -> names[i % names.size] to l }
    check("all locales", listOf(Triple(pkgs[0], "G", all), Triple(pkgs[1], "V", all.shuffled(r)), Triple(pkgs[0], "G", all.shuffled(r))))
    repeat(n) {
        val reads = ArrayList<Triple<String, String, Voices>>()
        repeat(1 + r.nextInt(4)) {
            val pkg = pkgs[r.nextInt(pkgs.size)]
            val k = r.nextInt(150)
            val locs = (0 until 1 + r.nextInt(30)).map { pool[r.nextInt(pool.size)] }
            reads.add(Triple(pkg, pkg.substringAfterLast('.'), (0 until k).map { names[r.nextInt(names.size)] to locs[r.nextInt(locs.size)] }))
        }
        check("random", reads)
    }
    println("$scans scans, $voicesSeen voices, $rowsSeen rows: " + (if (bad == 0) "IDENTICAL" else "$bad DIFFER"))
    if (bad != 0) { println("FAIL"); kotlin.system.exitProcess(1) }
    println("ALL PASS")
}
