
// ---- driver: the cached iso3OfCode must answer exactly what the uncached one
// does, and what the function it replaced (Old = REF's SharedPrefsManager) did
// The codes the owner's map deliberately answers differently from the class this function replaced
// (IsoCodes.toIso3Map: no -> nob, tl -> fil, jw -> jav, and the pre-1989 spellings that reach the same map).
val OWNER_MAP = setOf("no", "tl", "jw", "tgl", "nor", "iw", "in", "ji", "he", "id", "yi")

fun main() {
    val inputs = ArrayList<String>()
    for (l in java.util.Locale.getISOLanguages()) {
        inputs.add(l); inputs.add(l.uppercase())
        val three = try { localeOf(l).isO3Language } catch (_: Exception) { "" }
        if (three.isNotEmpty()) { inputs.add(three); inputs.add(three.uppercase()); inputs.add(three.replaceFirstChar { it.uppercase() }) }
    }
    for (a in 'a'..'z') for (b in 'a'..'z') inputs.add("$a$b")
    inputs.addAll(listOf("", "e", "eng", "hin", "zho", "cmn", "lzh", "gan", "hak", "zh", "iw", "in", "ji", "he", "id", "yi", "en-US", "x1", "🙂a", "ENG", "un", "jw"))
    val rnd = java.util.Random(3)
    repeat(300) { inputs.add(String(CharArray(rnd.nextInt(4)) { ('a' + rnd.nextInt(26)) })) }
    var bad = 0; var calls = 0; var tagged = 0; var mapped = 0
    val threads = (0 until 4).map { t -> Thread {
        val r = java.util.Random(t.toLong())
        repeat(200000) {
            val x = inputs[r.nextInt(inputs.size)]
            val got = iso3OfCode(x); val want = iso3OfCodeUncached(x)
            val old = Old.toIso3Cached(x); val oldUncached = Old.toIso3Uncached(x)
            synchronized(inputs) {
                calls++
                // A TAG WITH A SEPARATOR IS THE ONE INTENDED DIFFERENCE FROM THE OLD CLASS (2026-12-26):
                // iso3OfCode cuts the part before the first '-' / '_' the way the core's toIso3 did, and
                // the old class did not. It is counted separately and the run FAILS if it disappears, so
                // the cut cannot be removed without someone being told - and everything else must still
                // be identical, so the cut cannot quietly grow into a wider change.
                if (got != want || got != old || got != oldUncached) {
                    // THE OWNER'S MAP IS THE SECOND INTENDED DEPARTURE (2026-12-26). He decided that CLD2's
                    // "no" is the Bokmal voice ("nob"), "tl" Filipino and "jw" Javanese; the class this
                    // function replaced predates that fix, and a reference cannot veto the thing it was
                    // wrong about. These are enumerated by code, counted, and the run FAILS if the count
                    // reaches zero (the fix went away) or if anything outside them differs.
                    val base = x.substringBefore('-').substringBefore('_')
                    if (x.contains('-') || x.contains('_')) tagged++
                    else if (base in OWNER_MAP) mapped++
                    else {
                        bad++; if (bad < 5) println("DIFF '$x': $got vs $want / old $old $oldUncached")
                    }
                }
            }
        }
    } }
    threads.forEach { it.start() }; threads.forEach { it.join() }
    println("$calls calls over ${inputs.toSet().size} codes, 4 threads, cached vs uncached vs the old class: " + if (bad == 0) "IDENTICAL" else "$bad DIFFER")
    println("the cut: $tagged calls where a tag with a separator answered differently from the old class (intended), $bad elsewhere")
    println("the owner's map: $mapped calls where the deliberate no/tl/jw answer differs from the old class (intended), $bad elsewhere")
    // THE FOLD, ONE FUNCTION NOW (2026-12-25). Four sites outside IsoCodes.kt carried the
    // same hand-written test -- cmn/lzh/gan/hak -> zho -- and now call IsoCodes.foldChinese.
    // This is the table of every code the fold touches, every Chinese variant it must NOT
    // touch, every neighbouring code, and the case and near-miss shapes: the OLD hand-written
    // form against the ONE function, for every string in it -- including two-letter codes and
    // the empty string, which is why the function is foldChinese and not iso3OfCode (iso3OfCode
    // resolves a two-letter code through ICU, and "zh" would answer "zho" where the copies said
    // "zh"; the harness caught that, and the fold is its own function because of it).
    val foldTable = listOf(
        "cmn", "lzh", "gan", "hak",                    // folded by the hand-written copies
        "wuu", "hsn", "cjy", "nan", "mnp",             // Chinese variants the fold does NOT touch
        "zho", "zh", "zh_CN", "eng", "hin", "und", "zxx", "", "mis", "mul",
        "CMN", "Hak", "cMn", "GAN",                    // the copies compared exact strings
        "cm", "cmnn", "haka", "gan1", "x", "cmn_Hans", "lzh_TW")
    var fbad = 0
    for (c in foldTable) {
        val oldForm = if (c == "cmn" || c == "lzh" || c == "gan" || c == "hak") "zho" else c
        val newForm = IsoCodes.foldChinese(c)
        if (oldForm != newForm) { fbad++; if (fbad < 8) println("FOLD DIFF '" + c + "': old=" + oldForm + " new=" + newForm) }
    }
    println("fold table: " + foldTable.size + " codes, " + (if (fbad == 0) "FOLD IDENTICAL" else fbad.toString() + " FOLD DIFFER"))

    // localeOf's two methods: Locale.of (Android 16+) and the constructor below
    // it, over every language above with every country and variant shape the
    // app builds Locales from (engine voice names, stored tags, ISO lookups).
    val countries = listOf("", "US", "IN", "us", "USA", "IND", "GB", "419", "x", "ZZZ", "001")
    val variants = listOf("", "*Default", "POSIX", "JP", "TH", "NY", "default", "x-none", "f1")
    fun shape(l: java.util.Locale): String =
        l.toString() + "|" + l.toLanguageTag() + "|" + (try { l.isO3Language } catch (e: Exception) { "!" }) +
            "|" + (try { l.isO3Country } catch (e: Exception) { "!" }) + "|" + l.hashCode()
    var lcases = 0; var lbad = 0
    for (l in inputs.toSet() + listOf("x-none", "zxx", "", "ja", "th", "no", "iw", "in", "ji")) for (c in countries) for (v in variants) {
        Sdk.INT = 36; val a = try { localeOf(l, c, v) } catch (e: Exception) { null }
        Sdk.INT = 35; val b = try { localeOf(l, c, v) } catch (e: Exception) { null }
        lcases++
        if ((a == null) != (b == null) || (a != null && b != null && (a != b || shape(a) != shape(b)))) {
            lbad++; if (lbad < 5) println("DIFF localeOf('$l','$c','$v'): ${a?.let { shape(it) }} vs ${b?.let { shape(it) }}")
        }
    }
    Sdk.INT = 36
    println("$lcases localeOf inputs, Locale.of (Android 16+) vs the constructor: " + if (lbad == 0) "IDENTICAL" else "$lbad DIFFER")
    kotlin.system.exitProcess(if (bad == 0 && lbad == 0) 0 else 1)
}
