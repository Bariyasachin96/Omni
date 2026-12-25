// ---- hand-written driver; everything above is lifted from the real files ----
// A LANGUAGE'S VOICE ROWS FROM AN INDEX, and Test's country code from a map
// (owner, 2026-11-20). Old: every Voice setup step walked every scan row asking
// its three-letter code; Test walked every country of the system. New: an index
// per applied scan, a map built once. Over random scans and every code:
//   * rowsFor(code) is the same rows, in the same order, as the walk;
//   * a new scan (a new list) is answered from a new index;
//   * countryIso2 gives the walk's answer for every three-letter code the system
//     knows, in both cases, and for other strings.
fun main() {
    val rnd = java.util.Random(23)
    val pool = Locale.getAvailableLocales().toList() + listOf(Locale("hin", "IND"), Locale("eng", "USA"), Locale("cmn"),
        Locale("hak"), Locale("zho", "CHN"), Locale("xx"), Locale(""), Locale("jw"), Locale("he"), Locale("iw", "IL"))
    val pkgs = listOf("com.google.android.tts", "com.eloq", "com.voc", "com.x.my_tts")
    var cases = 0; var bad = 0; var lookups = 0
    fun fail(m: String) { bad++; if (bad < 6) println("DIFF " + m) }
    repeat(3000) {
        val voices = List(rnd.nextInt(300)) { ScanVoice(pkgs[rnd.nextInt(pkgs.size)], pool[rnd.nextInt(pool.size)]) }
        EngineFinder.lastScanVoices = voices
        val codes = (voices.map { EngineFinder.iso3Of(it.locale) } + listOf("hin", "eng", "zzz", "")).distinct()
        for (c in codes) {
            lookups++
            val a = OldRows.rowsFor(c); val b = EngineFinder.rowsFor(c)
            if (a.size != b.size || a.indices.any { a[it] !== b[it] }) fail("rows for '" + c + "': " + a.size + " vs " + b.size)
        }
        cases++
    }
    val inputs = ArrayList<String>()
    for (c in Locale.getISOCountries()) {
        val iso3 = try { Locale("", c).isO3Country } catch (_: Exception) { "" }
        if (iso3.isNotEmpty()) { inputs.add(iso3); inputs.add(iso3.lowercase()); inputs.add(iso3.lowercase().replaceFirstChar { it.uppercase() }) }
        inputs.add(c)
    }
    inputs.addAll(listOf("", "X", "XYZ", "ABC", "ind", "IND", "Ind", "usa", "zzz", "123", "IN", "INDIA"))
    var countries = 0
    for (s in inputs) {
        countries++
        val a = OldRows.countryIso2(s); val b = NewRows.countryIso2(s)
        if (a != b) fail("country '" + s + "': '" + a + "' vs '" + b + "'")
    }
    println("voicerows: " + cases + " scans, " + lookups + " row lookups, " + countries + " country codes -- " + (if (bad == 0) "IDENTICAL" else "$bad DIFFER"))
    // WHAT WAS WALKED, IN FIGURES, AS THE LAST LINE (2026-12-25). The line above already carries the counts, but it ends on a
    // WORD, so a red run's annotation carried "N DIFFER" and the figures were one line up where nothing quotes them. scans,
    // lookups and countries are coverage - a fall in any of them is this harness walking less than it claims - and differ is
    // quality, red at any number.
    println("HARNESS VERDICT: " + (if (bad == 0) "PASS" else "FAIL") + " voicerows scans=$cases lookups=$lookups" +
        " countries=$countries differ=$bad")
    if (bad != 0) System.exit(1)
}
