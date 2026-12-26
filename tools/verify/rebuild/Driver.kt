
// ---- hand-written driver; everything above is lifted verbatim ----
object EngineFinder {
    var builtInEngine = "com.google.android.tts"
    class ScanVoice(val pkg: String, val locale: java.util.Locale)
    fun iso3Of(loc: java.util.Locale?): String = if (loc == null) "zxx" else try {
        val code = loc.isO3Language
        if (code == "cmn" || code == "lzh" || code == "gan" || code == "hak") "zho" else code
    } catch (_: Exception) { "zxx" }
}
fun localeOf(language: String, country: String = "", variant: String = ""): java.util.Locale = java.util.Locale(language, country, variant)
class Prefs(val map: Map<String, Any>) {
    // DataStore's read (2026-10-07): prefs[typedKey] answers the value or null,
    // the key's identity being its name -- as androidx Preferences.Key is.
    @Suppress("UNCHECKED_CAST")
    operator fun <T> get(k: PKey<T>): T? = map[k.name] as T?
}
class PKey<T>(val name: String)
class Editor(val m: HashMap<String, Any>) { operator fun <T> set(k: PKey<T>, v: T) { m[k.name] = v as Any } }
fun intPreferencesKey(n: String) = PKey<Int>(n)
fun stringPreferencesKey(n: String) = PKey<String>(n)
fun booleanPreferencesKey(n: String) = PKey<Boolean>(n)
class Context(val prefs: Prefs)
fun describe(list: List<LangEntry>) = list.joinToString("\n") {
    "${it.displayName}|${it.iso3}|${it.speed}|${it.volume}|${it.pitch}|${it.variant}|${it.enginePkg}|${it.localeTag}|${it.disabled}|${it.enginePkgs}"
}
// ONE ROW PER LANGUAGE (owner, 2026-11-04). The tree's rebuildFromScan against
// the reference's:
//   * voices that all use two-letter codes (every Google voice): the SAME list,
//     field for field, names and engines included;
//   * any voices (three-letter codes, cmn/hak, unknown codes, empty): no code
//     twice; every code the reference listed is still listed, with the same
//     settings and at least the same engines; every voice of a listed code
//     reaches that row;
//   * the ticked flags written: exactly the languages whose stored flag was
//     missing or changed, with the flag the row now has.
fun main() {
    val rnd = java.util.Random(13)
    val all = java.util.Locale.getAvailableLocales().toList() + listOf(java.util.Locale("cmn"), java.util.Locale("cmn", "CN"),
        java.util.Locale("hak"), java.util.Locale("zho", "CHN"), java.util.Locale("deu", "DEU"), java.util.Locale("eng", "USA"),
        java.util.Locale("nob"), java.util.Locale("ful"), java.util.Locale("xx"), java.util.Locale(""), java.util.Locale("iw", "IL"),
        java.util.Locale("he"), java.util.Locale("jw"), java.util.Locale("sh"))
    // Two-letter codes the platform knows. One it cannot turn into three letters
    // (jw, sh, xx) is "zxx", and all of them share that one key: those rows are
    // ONE row now, so they belong to the second pool.
    val twoLetter = all.filter { it.language.length == 2 && EngineFinder.iso3Of(it) != "zxx" }
    val pkgs = listOf("com.google.android.tts", "com.eloq", "com.voc", "com.x.my_tts")
    var cases = 0; var bad = 0
    fun fail(msg: String) { bad++; if (bad < 4) println(msg) }
    for ((pool, sameExpected) in listOf(twoLetter to true, all to false)) for (def in listOf("en", "hi", "tr", "de")) {
        java.util.Locale.setDefault(java.util.Locale.forLanguageTag(def))
        repeat(2000) {
            val voices = List(rnd.nextInt(300)) { EngineFinder.ScanVoice(pkgs[rnd.nextInt(pkgs.size)], pool[rnd.nextInt(pool.size)]) }
            val map = HashMap<String, Any>()
            for (v in voices) {
                val iso = EngineFinder.iso3Of(v.locale)
                if (rnd.nextInt(3) == 0) map[iso + "_disabled"] = rnd.nextBoolean()
                if (rnd.nextInt(4) == 0) map[iso + "_speed"] = rnd.nextInt(500)
                if (rnd.nextInt(5) == 0) map[iso] = pkgs[rnd.nextInt(pkgs.size)] + "#" + v.locale
                if (rnd.nextInt(9) == 0) map[iso] = "broken"
            }
            val ctx = Context(Prefs(map))
            val only = rnd.nextBoolean(); val mode = listOf(0, 1, 2, 3, 4, 5)[rnd.nextInt(6)]
            val required = List(rnd.nextInt(4)) { EngineFinder.iso3Of(pool[rnd.nextInt(pool.size)]) }
            NewR.writes.clear()
            val oldList = OldR.rebuildFromScan(ctx, only, mode, required, voices)
            val newList = NewR.rebuildFromScan(ctx, only, mode, required, voices)
            cases++
            if (sameExpected) {
                if (describe(oldList) != describe(newList)) fail("DIFF (two-letter voices)\n${describe(oldList)}\n--\n${describe(newList)}")
            } else {
                val codes = newList.map { it.iso3.lowercase() }
                if (codes.size != codes.toSet().size) fail("a code listed twice: $codes")
                for (o in oldList) {
                    val e = newList.firstOrNull { it.iso3.equals(o.iso3, true) }
                    if (e == null) { fail("lost ${o.iso3}"); continue }
                    if (e.speed != o.speed || e.volume != o.volume || e.pitch != o.pitch || e.variant != o.variant ||
                        e.enginePkg != o.enginePkg || e.localeTag != o.localeTag || e.disabled != o.disabled) fail("settings of ${o.iso3} differ")
                    if (!e.enginePkgs.containsAll(o.enginePkgs)) fail("engines of ${o.iso3} lost: ${o.enginePkgs} -> ${e.enginePkgs}")
                }
                for (e in newList) for (v in voices) {
                    if (mode == 3 && !v.pkg.equals(EngineFinder.builtInEngine, true)) continue
                    if (EngineFinder.iso3Of(v.locale).equals(e.iso3, true) && !e.enginePkgs.contains(v.pkg)) { fail("voice of ${e.iso3} on ${v.pkg} not in its row"); break }
                }
            }
            // The flags written: every code a row was built for, whose stored
            // flag was missing or differs from the row's.
            val built = LinkedHashMap<String, Boolean>()
            val full = NewR.rebuildFromScan(ctx, false, mode, required, voices)
            NewR.writes.clear(); NewR.rebuildFromScan(ctx, only, mode, required, voices)
            for (e in full) built[e.iso3] = e.disabled
            for ((iso, decided) in built) {
                val stored = map[iso + "_disabled"] as Boolean?
                val written = NewR.writes[iso + "_disabled"] as Boolean?
                if (stored != decided && written != decided) fail("$iso: stored $stored, row $decided, written $written")
                if (stored == decided && written != null) fail("$iso: rewritten although unchanged")
            }
            // THE NEVER-CONFIGURED MARK IS A RECORD, NOT A ROW (2026-12-26). rebuildFromScan now writes
            // languages_seeded once, the first time it decides for a phone nobody has set up - and this check
            // called it "wrote languages_seeded for no row" in 16000 of 16002 cases, which is the whole of this
            // harness's red. Measured, so the exclusion is not a guess: forcing the rule off gives "wrong 0", and
            // leaving the rule on with only the mark write removed also gives "wrong 0" - so the mark write is the
            // ONLY difference this comparison sees, and the enabled flags do not move under it (the stand-in
            // reports no device languages, so the rule enables nothing). It is not an output this harness compares:
            // the mark's own behaviour is t0's question on API 36, where a real DataStore records it.
            for (k in NewR.writes.keys)
                if (k != "languages_seeded" && !built.containsKey(k.removeSuffix("_disabled"))) fail("wrote $k for no row")
        }
    }
    // The reported case: Chinese as zh_CN (Google), zho_CHN and cmn (three-letter
    // engines). One row, named Chinese, ticked once ticked, holding all three engines.
    java.util.Locale.setDefault(java.util.Locale.ENGLISH)
    val voices = listOf(EngineFinder.ScanVoice("com.google.android.tts", java.util.Locale("zh", "CN")),
        EngineFinder.ScanVoice("com.eloq", java.util.Locale("zho", "CHN")), EngineFinder.ScanVoice("com.voc", java.util.Locale("cmn")),
        EngineFinder.ScanVoice("com.voc", java.util.Locale("hak")), EngineFinder.ScanVoice("com.google.android.tts", java.util.Locale("zh", "TW")))
    for (ticked in listOf(true, false)) {
        val list = NewR.rebuildFromScan(Context(Prefs(mapOf("zho_disabled" to !ticked))), false, 4, emptyList(), voices)
        cases++
        if (list.size != 1 || list[0].displayName != "Chinese" || list[0].disabled == ticked ||
            list[0].enginePkgs.toSet() != setOf("com.google.android.tts", "com.eloq", "com.voc")) fail("Chinese: ${describe(list)}")
        val oldRows = OldR.rebuildFromScan(Context(Prefs(mapOf("zho_disabled" to !ticked))), false, 4, emptyList(), voices)
        println("Chinese, ticked=$ticked: before ${oldRows.size} rows (${oldRows.joinToString { it.displayName }}), now ${describe(list)}")
    }
    println("cases $cases  wrong $bad")
    println(if (bad == 0) "ALL PASS" else "FAILED")
    if (bad != 0) kotlin.system.exitProcess(1)
}
