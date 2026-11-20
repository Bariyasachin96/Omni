// See run.sh. Appended after the lifted cache (Cache.kt); no imports here.
fun outcome(f: () -> String): String = try { "=" + f() } catch (ex: java.util.MissingResourceException) { "!MissingResource" } catch (ex: Exception) { "!" + ex.javaClass.simpleName }

@Suppress("DEPRECATION")
fun main(args: Array<String>) {
    val n = args.getOrNull(0)?.toInt() ?: 200000
    val pool = ArrayList<java.util.Locale>(java.util.Locale.getAvailableLocales().toList())
    pool += listOf(java.util.Locale("hin", "IND"), java.util.Locale("en", "419"), java.util.Locale("", "US"), java.util.Locale("", ""),
        java.util.Locale("zz", "QQ"), java.util.Locale("xx"), java.util.Locale("cmn", "CN"), java.util.Locale("ÄBC", "IN"),
        java.util.Locale("e"), java.util.Locale("engl", "US"), java.util.Locale("en", "USA"), java.util.Locale("en", "us"),
        java.util.Locale("EN", "US"), java.util.Locale("en", "US", "POSIX"), java.util.Locale("ja", "JP", "JP"),
        java.util.Locale("th", "TH", "TH"), java.util.Locale("iw", "IL"), java.util.Locale("x-none"), java.util.Locale("en", "ÄB"),
        java.util.Locale.forLanguageTag("en-US-u-nu-thai"), java.util.Locale.Builder().setLanguage("sr").setScript("Latn").setRegion("RS").build())
    for (c in java.util.Locale.getISOCountries()) pool += java.util.Locale("", c)
    for (l in java.util.Locale.getISOLanguages()) pool += java.util.Locale(l)
    val r = java.util.Random(11)
    val letters = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
    repeat(400) { pool += java.util.Locale((0 until r.nextInt(5)).map { letters[r.nextInt(letters.length)] }.joinToString(""),
        (0 until r.nextInt(4)).map { letters[r.nextInt(letters.length)] }.joinToString("")) }
    // what the getters themselves answer
    val wantLang = pool.associateWith { l -> outcome { l.isO3Language } }
    val wantCountry = pool.associateWith { l -> outcome { l.isO3Country } }
    val bad = java.util.concurrent.atomic.AtomicInteger(); val asked = java.util.concurrent.atomic.AtomicLong()
    val threads = (0 until 4).map { t -> Thread {
        val tr = java.util.Random(100L + t)
        for (i in 0 until n / 4) {
            // a fresh, equal Locale half the time: the cache is keyed by value
            val base = pool[tr.nextInt(pool.size)]
            val copy = java.util.Locale(base.language, base.country, base.variant)
            val l = if (tr.nextBoolean() && copy == base) copy else base
            val gotLang = outcome { l.cachedIso3Language() }; val gotCountry = outcome { l.cachedIso3Country() }
            asked.addAndGet(2)
            if (gotLang != wantLang[base] || gotCountry != wantCountry[base]) {
                if (bad.incrementAndGet() <= 5) println("WRONG for $base: language $gotLang (getter ${wantLang[base]}), country $gotCountry (getter ${wantCountry[base]})")
            }
        }
    } }
    threads.forEach { it.start() }; threads.forEach { it.join() }
    val throws = wantLang.values.count { it.startsWith("!") } + wantCountry.values.count { it.startsWith("!") }
    println("${pool.size} locales (${throws} getter answers are throws), ${asked.get()} cached answers from 4 threads: " +
        (if (bad.get() == 0) "IDENTICAL" else "${bad.get()} WRONG"))
    if (bad.get() != 0) { println("FAIL"); kotlin.system.exitProcess(1) }
    println("ALL PASS")
}
