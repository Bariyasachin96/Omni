package com.sachinbaria.easyvoice

// THE REFERENCE HALF OF tools/verify/allscripts: the REAL IsoCodes (and the generated
// UnicodeTables) turn the detector's code into the language a voice is looked up by, as
// languageForDetectedRun (mix, multilingual) and the auto branch (auto, Google) do, and the
// answer is compared with the CLDR language langs.py read for that script.
//
// IT COMPILES BESIDE THE APP'S OWN FILES (2026-12-26). It used to be appended to a lifted copy
// of IsoCodes.kt and UnicodeTables.kt, with the Build SDK test rewritten to `true` and Locale.of
// rewritten to the constructor, because the harness had no android.os.Build to compile against.
// run.sh compiles the app's IsoCodes.kt and UnicodeTables.kt unmodified now, beside
// shim/android/os/Build.kt, so the file the check reads is the file the phone runs and there is
// no lift left to drift. The one platform stand-in is the SDK number, which chooses between
// Locale.of and the constructor; toiso3 proves the two build the same Locale for every code.
//
//   prep  <langs.tsv>             -> script, iso2 (hint), iso3 (detect set) of each living script
//   check <langs.tsv> <probe.txt> -> one verdict per living script; exit 1 on any miss
fun autoCode(raw: String): String = if (System.getenv("EV_NEG") == "truncate" && raw.length > 2) raw.substring(0, 2) else raw
fun main(args: Array<String>) {
    val langs = java.io.File(args[1]).readLines().map { it.split('\t') }.filter { it.size >= 3 }
    val living = langs.filter { it[1].isNotEmpty() && (it[2] == "RECOMMENDED" || it[2] == "LIMITED_USE") }.associate { it[0] to it[1] }
    if (args[0] == "prep") {
        for ((script, lang) in living) { val iso3 = iso3OfCode(lang); println(script + "\t" + (IsoCodes.toIso2(iso3) ?: lang) + "\t" + iso3) }
        return
    }
    var miss = 0; var ok = 0; var checked = 0
    // WHAT BROKE, COUNTED BY KIND (2026-12-25). This harness printed one MISS line per script and a summary, so a red run's
    // annotation carried "living scripts: 30 right, 2 wrong" and nothing about which of the four rules had been broken -
    // a count with no subject. The kinds are the four things a script is asked here, and the verdict line below carries
    // each one's count, so a red names the rule as well as the total.
    val kinds = java.util.TreeMap<String, Int>()
    fun count(kind: String) { kinds[kind] = (kinds[kind] ?: 0) + 1 }
    for (line in java.io.File(args[2]).readLines()) {
        val f = line.split('\t')
        val script = f[0]; val want = living[script] ?: continue
        checked++
        fun first(col: String) = col.substringAfter('=').split(',')[0].substringBefore('/')
        fun resolved(code: String) = IsoCodes.toIso3(code)?.let { iso3OfCode(it) } ?: "-"
        val expected = iso3OfCode(IsoCodes.toIso3(want) ?: want)
        val mixOwner = first(f[2]); val mixOwn = first(f[5])
        val autoOwn = f[6].substringAfter("auto=").let { if (" -> " in it) it.substringAfter(" -> ").substringBefore('/') else it }
        val dual = f[4].substringAfter("dual=")
        val problems = ArrayList<String>()
        if (resolved(mixOwn) != expected) problems.add("mix " + mixOwn + "->" + resolved(mixOwn))
        if (resolved(autoCode(autoOwn)) != expected) problems.add("auto " + autoOwn + "->" + resolved(autoCode(autoOwn)))
        if (dual.any { it != '2' }) problems.add("dual " + dual)
        // a script that names its language says so whatever is enabled; only the
        // scripts CLD2 shares out among several languages answer by the hints
        if (script !in setOf("Arabic", "Bengali", "Cyrillic", "Devanagari", "Han", "Hiragana", "Katakana", "Bopomofo")
            && resolved(mixOwner) != expected) problems.add("owner-set mix " + mixOwner)
        if (problems.isEmpty()) ok++ else {
            miss++
            for (p in problems) count(p.substringBefore(' '))
            println("MISS  %-24s want %-4s %s".format(script, expected, problems.joinToString("; ")))
        }
    }
    println("living scripts: $ok right, $miss wrong")
    // A GREEN THAT MEASURED NOTHING (2026-12-25). Every figure below counts scripts EXAMINED, so a probe that answered
    // nothing - or a sample list that lost every living script - would print "0 right, 0 wrong" and exit 0. That is the one
    // green this harness must never give, so it is refused before any verdict is stated rather than after.
    if (checked == 0) {
        println("CANNOT SEE: no living script reached the check (0 scripts examined), so a detector that answered nothing would read as a pass")
        kotlin.system.exitProcess(1)
    }
    println("HARNESS VERDICT: " + (if (miss == 0) "PASS" else "FAIL") + " allscripts scripts=$checked wrong=$miss" +
        " mix=${kinds["mix"] ?: 0} auto=${kinds["auto"] ?: 0} dual=${kinds["dual"] ?: 0} ownerset=${kinds["owner-set"] ?: 0}")
    if (miss > 0) kotlin.system.exitProcess(1)
}
