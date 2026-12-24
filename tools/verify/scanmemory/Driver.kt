// See run.sh. Appended to the REAL ScanMemory.kt (package line stripped).

// IsoCodes.localeOf below Android 16; Locale.of above it gives an equal Locale
// (tools/verify/toiso3 proves the two the same over every input shape).
@Suppress("DEPRECATION")
fun localeOf(language: String, country: String = "", variant: String = ""): Locale = Locale(language, country, variant)

fun main(args: Array<String>) {
    val n = args.getOrNull(0)?.toInt() ?: 20000
    val r = java.util.Random(11)
    var bad = 0; var checked = 0; var garbage = 0; var threw = 0
    fun fail(what: String) { bad++; if (bad <= 8) println("WRONG: $what") }
    fun same(a: ScanMemory.Saved, b: ScanMemory.Saved?): Boolean = b != null && a.engines == b.engines &&
        a.groups.size == b.groups.size && a.groups.indices.all { i -> val x = a.groups[i]; val y = b.groups[i]
            x.pkg == y.pkg && x.engineName == y.engineName && x.locale == y.locale && x.variants == y.variants } &&
        a.voices.keys.toList() == b.voices.keys.toList() && a.voices.all { (k, v) -> b.voices[k] == v } &&
        // THE TWO KEYS ADDED WITH THE LOGGING'S REMOVAL (2026-12-24). Without these
        // two clauses a key dropped from encode or decode round-trips silently:
        // both sides default to empty and every other field still matches.
        a.unread == b.unread && a.bounds == b.bounds
    fun roundTrip(saved: ScanMemory.Saved, what: String) {
        checked++
        val text = try { ScanMemory.encode(saved) } catch (ex: Throwable) { fail("$what: encode threw $ex"); return }
        val back = try { ScanMemory.decode(text) } catch (ex: Throwable) { fail("$what: decode threw $ex"); return }
        if (!same(saved, back)) { fail("$what: did not come back equal"); return }
        val again = ScanMemory.encode(back!!)
        if (again != text) fail("$what: a second encode gave other text")
    }
    fun one(locale: Locale, what: String) = roundTrip(ScanMemory.Saved(listOf("com.e.tts"),
        listOf(ScanMemory.Group("com.e.tts", "E", locale, listOf("v1", "*Default"))),
        mapOf("com.e.tts" to listOf(ScanMemory.SavedVoice("v1", locale, 400, 100, false)))), what + " " + locale.toLanguageTag() + " / " + locale)

    // 1. every locale the JVM knows (scripts, legacy variants and all)
    val available = Locale.getAvailableLocales()
    for (locale in available) one(locale, "available")
    // 2. the shapes TTS engines give their voices
    val engineLocales = listOf(Locale("hin", "IND"), Locale("eng", "USA"), Locale("guj", "IND"), Locale("en", "US", "POSIX"),
        Locale("cmn", "CN"), Locale("yue", "HK"), Locale.forLanguageTag("sr-Latn-RS"), Locale.forLanguageTag("zh-Hant-TW"),
        Locale.forLanguageTag("uz-Cyrl"), Locale("", ""), Locale("en", "", "x"), Locale("es", "419"), Locale("de", "DE", "1996"),
        Locale.forLanguageTag("ca-ES-valencia"), Locale("ja", "JP", "JP"), Locale("th", "TH", "TH"), Locale("no", "NO", "NY"),
        Locale("hi", "IN", "x-hia-local"), Locale("en", "us", "f001"), Locale("ar", "", "XA"), Locale("fil", "PH"),
        Locale("mni", "IN"), Locale("zh", "CN", "x-ccc-network"), Locale("en", "IN", "Lekha"), Locale("hi", "IN", "Samantha"))
    for (locale in engineLocales) one(locale, "engine")
    // 3. random scans: names with quotes, backslashes, control characters,
    // Devanagari and emoji; any ints; engines in any order
    val pieces = listOf("a", "Z", "\"", "\\", "/", "\n", "\t", "\u0000", "\u001f", " ", "हिंदी", "ગુજરાતી", "😀", "#", ":", " ", "{", "]")
    fun word(): String { val sb = StringBuilder(); repeat(r.nextInt(6)) { sb.append(pieces[r.nextInt(pieces.size)]) }; return sb.toString() }
    val locales = available.toList() + engineLocales
    repeat(n) { k ->
        val engines = (0 until r.nextInt(5)).map { "com.e$it." + word() }.distinct()
        val groups = (0 until r.nextInt(8)).map {
            ScanMemory.Group(if (engines.isEmpty()) "x" else engines[r.nextInt(engines.size)], word(), locales[r.nextInt(locales.size)],
                (0 until r.nextInt(4)).map { word() })
        }
        val voices = LinkedHashMap<String, List<ScanMemory.SavedVoice>>()
        for (pkg in engines) if (r.nextInt(4) > 0) voices[pkg] = (0 until r.nextInt(6)).map {
            ScanMemory.SavedVoice(word(), locales[r.nextInt(locales.size)], r.nextInt(), r.nextInt(), r.nextBoolean())
        }
        roundTrip(ScanMemory.Saved(engines, groups, voices), "random scan $k")
    }
    // 3b. the scan's own read outcomes: which engines it could not read, and which
    // engine the platform bound us to instead. Both are read off the device by
    // tools/ci/engine-scenarios.sh now that the log they came from is gone, so a
    // key that stopped surviving the round trip would make that assertion lie.
    roundTrip(ScanMemory.Saved(listOf("com.a", "com.b"), emptyList(), emptyMap(),
        unread = listOf("com.b"), bounds = mapOf("com.b" to ("com.google.android.tts" to "bound"))),
        "unread and bounds")
    roundTrip(ScanMemory.Saved(listOf("com.a"), emptyList(), emptyMap(),
        unread = listOf("com.a"), bounds = mapOf("com.a" to ("" to "system"))), "unread only, no bound engine")
    // 4. what this build did not write: null, never a throw
    val good = ScanMemory.encode(ScanMemory.Saved(listOf("com.e"), listOf(ScanMemory.Group("com.e", "E", Locale("hi", "IN"), listOf("v"))),
        mapOf("com.e" to listOf(ScanMemory.SavedVoice("v", Locale("hi", "IN"), 400, 100, false)))))
    val junk = ArrayList<String>()
    junk.addAll(listOf("", "{}", "[]", "null", "{\"v\":2}", good.replace("\"v\":1", "\"v\":2"), good.replace("\"v\":1", "\"v\":\"x\""),
        "{\"v\":1}", "{\"v\":1,\"engines\":[],\"groups\":[],\"voices\":{}}", "\u0000", "{\"v\":1,\"engines\":[1],\"groups\":[[1]],\"voices\":[]}"))
    for (cut in 0 until good.length) junk.add(good.substring(0, cut))
    repeat(2000) { val sb = StringBuilder(good); repeat(1 + r.nextInt(3)) { sb.setCharAt(r.nextInt(sb.length), "{}[],:\"x1".random(kotlin.random.Random(r.nextLong()))) }; junk.add(sb.toString()) }
    for (text in junk) {
        garbage++
        val back = try { ScanMemory.decode(text) } catch (ex: Throwable) { threw++; if (threw <= 3) println("THREW on ${text.take(60)}: $ex"); null }
        // a mutated text may still be well formed: then it must at least decode to a Saved
        if (back != null && text != good && !text.startsWith("{\"v\":1")) fail("decoded something this build did not write: ${text.take(60)}")
    }
    println("${available.size} JVM locales and ${engineLocales.size} engine shapes, $n random scans: $checked round trips, $bad wrong")
    println("$garbage texts this build did not write: decode threw on $threw")
    val ok = bad == 0 && threw == 0
    println(if (ok) "PASS" else "FAIL")
    if (!ok) kotlin.system.exitProcess(1)
}
