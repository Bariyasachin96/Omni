// The stubs the lifted functions read, and the sweep that compares them.
object LangStore {
    var answer: (String, Int) -> String = { _, _ -> "" }
    fun engineFor(lang: String, mode: Int): String = answer(lang, mode)
}
object IsoCodes {
    var toIso3Answer: (String) -> String? = { it }
    fun toIso3(lang: String): String? = toIso3Answer(lang)
}
// The routed set and the mode int are what the lifted code reads; they are reset
// for every case, and both arms are asked the same question.
var appRoutedLangs: Set<String> = emptySet()
var modeInt: Int = 0
// The app's own converter, as a table: the point of the sweep is the comparison,
// not the ISO tables (tools/verify/toiso3 covers those).
val ISO3 = mapOf("hi" to "hin", "en" to "eng", "mr" to "mar", "unknown" to "und", "" to "")
fun iso3OfCode(lang: String): String = ISO3[lang] ?: lang

object OldSvc {
//OLD//
}
object NewSvc {
//NEW//
}

var bad = 0
fun check(what: String, ok: Boolean) { if (!ok) { println("FAIL " + what); bad++ } }

fun main() {
    val routedSets = listOf(emptySet(), setOf("hin"), setOf("hin", "eng"), setOf("xxx"))
    val modes = listOf(0, 3)
    val answers = listOf("", "Disable", "com.google.android.tts")
    val langs = listOf("hi", "hin", "en", "eng", "mr", "unknown", "")
    val iso3s = listOf("hi", "hin", "en", "eng", "unknown", "")
    var cases = 0
    for (routed in routedSets) for (mode in modes) for (answer in answers) for (lang in langs) for (latin in listOf(true, false)) {
        appRoutedLangs = routed; modeInt = mode
        LangStore.answer = { _, _ -> answer }
        IsoCodes.toIso3Answer = { l -> if (l == "mr") "mar" else l }
        cases++
        val o = OldSvc.hasEngineForLang(lang); val n = NewSvc.hasEngineForLang(lang)
        check("hasEngineForLang($lang) routed=$routed mode=$mode engine='$answer': old=$o new=$n", o == n)
        val o2 = OldSvc.languageForDetectedRun(lang, latin, "en", "hi")
        val n2 = NewSvc.languageForDetectedRun(lang, latin, "en", "hi")
        check("languageForDetectedRun($lang, latin=$latin) routed=$routed mode=$mode engine='$answer': old=$o2 new=$n2", o2 == n2)
    }
    // The routed set is what makes the difference between the two answers, so a
    // sweep where it never matters would prove nothing: count the cases where it
    // does.
    var routedMatters = 0
    for (iso3 in iso3s) {
        appRoutedLangs = emptySet(); modeInt = 0; LangStore.answer = { _, _ -> "" }
        val none = NewSvc.hasEngineForLang(iso3)
        appRoutedLangs = setOf(iso3)
        val some = NewSvc.hasEngineForLang(iso3)
        if (none != some) routedMatters++
    }
    println("$cases combinations, the routed set changes the answer in $routedMatters languages")
    if (routedMatters == 0) { println("FAIL the sweep never exercised the routed test"); bad++ }
    println(if (bad == 0) "PASS" else "FAILED ($bad)")
    kotlin.system.exitProcess(if (bad == 0) 0 else 1)
}
