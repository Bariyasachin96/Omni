// See run.sh. Appended after the lifted code; no imports here.
object ScanMemory { data class SavedVoice(val name: String, val locale: java.util.Locale, val quality: Int, val latency: Int, val network: Boolean) }
fun main(args: Array<String>) {
    val n = args.getOrNull(0)?.toInt() ?: 20000
    val r = java.util.Random(5)
    val names = listOf("hi-in-x-hia-local", "HI-IN-X-HIA-LOCAL", "hi-in-x-hia-network", "en-us-x-sfg#male_1-local", "Samantha", "samantha",
        "Lekha", "LEKHA", "Ä-voice", "ä-VOICE", "İstanbul", "istanbul", "ß", "SS", "*Default", "x")
    val pkgs = listOf("com.google.android.tts", "com.vocalizer", "com.eloquence")
    var asked = 0L; var bad = 0
    fun sameVoice(a: android.speech.tts.Voice?, b: android.speech.tts.Voice?) = (a == null && b == null) || (a != null && b != null &&
        a.name == b.name && a.locale == b.locale && a.quality == b.quality && a.latency == b.latency &&
        a.isNetworkConnectionRequired == b.isNetworkConnectionRequired && a.features == b.features)
    repeat(n) {
        val known = LinkedHashMap<String, List<ScanMemory.SavedVoice>>()
        for (p in pkgs) if (r.nextInt(4) != 0) known[p] = (0 until r.nextInt(40)).map {
            ScanMemory.SavedVoice(names[r.nextInt(names.size)], java.util.Locale("hi", if (r.nextBoolean()) "IN" else ""), 100 * r.nextInt(5), 100 * r.nextInt(5), r.nextBoolean())
        }
        Old.knownVoices = known; New.knownVoices = known
        val firstAnswers = HashMap<Pair<String, String>, android.speech.tts.Voice?>()
        repeat(30) {
            val p = (pkgs + "com.none")[r.nextInt(pkgs.size + 1)]; val q = names[r.nextInt(names.size)]
            val a = Old.knownVoice(p, q); val b = New.knownVoice(p, q)
            asked++
            if (!sameVoice(a, b)) { bad++; if (bad <= 5) println("DIFFER $p '$q': old ${a?.name} new ${b?.name}") }
            val k = Pair(p, q)
            if (firstAnswers.containsKey(k) && firstAnswers[k] !== b) { bad++; if (bad <= 5) println("NOT THE SAME OBJECT $p '$q'") }
            firstAnswers[k] = b
        }
    }
    println("$n scan results, $asked asks: " + (if (bad == 0) "IDENTICAL, one Voice per voice" else "$bad WRONG"))
    if (bad != 0) { println("FAIL"); kotlin.system.exitProcess(1) }
    println("ALL PASS")
}
