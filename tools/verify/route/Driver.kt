// WHERE A RUN IS SPOKEN, ASSERTED AGAINST THE RULE THE MODES MEAN (2026-12-29).
//
// The app routes: it detects a run's language, then decides which language that run is spoken in, then which engine
// or in-app voice speaks it. Everything in tools/verify that touches this asks whether a chunk was SPOKEN
// (scriptroute synthesises and measures the sound), whether a table matches AutoTTS (familyselect), or whether a
// predicate still agrees with itself (approute). None of them says where a run should go.
//
// THE EXPECTATION IS NOT A RECORDING OF THE APP. It is the rule the reading modes mean, written here:
//
//   * a run the app in front reads with its own voice is spoken in that voice's language, whatever the mode says;
//   * a run whose language this setup has an engine for, in this mode, is spoken in that language;
//   * anything else is spoken in the fallback the user chose for that script (the latin fallback for a latin run,
//     the non-latin fallback for the rest), and never in a language nothing can speak;
//   * and the answer is total: every input comes back as one of those three, never as empty and never as the
//     detected language when nothing can speak it.
//
// What the stubs are: the enabled set and the app's routed set are INPUTS, the same way a voice list is an input.
// The function under test is the app's own languageForDetectedRun, lifted by gen.py.

// ---- the stubs the lifted function reads, each one an input the driver sets ----
object LangStore {
    var answer: (String, Int) -> String = { _, _ -> "" }
    fun engineFor(lang: String, mode: Int): String = answer(lang, mode)
}

object IsoCodes {
    // The real converter is measured by tools/verify/toiso3 and langcodes; here it is the identity over three-letter
    // codes and a table for the two-letter ones the cases use, because what this harness asks is the routing
    // decision, not the ISO tables.
    fun toIso3(lang: String): String? = when (lang) {
        "hi" -> "hin"; "en" -> "eng"; "mr" -> "mar"; "gu" -> "guj"; "zh" -> "zho"; "ja" -> "jpn"
        "hin", "eng", "mar", "guj", "zho", "jpn" -> lang
        "und", "zxx" -> null
        else -> null
    }
}

val ISO3 = mapOf("hi" to "hin", "en" to "eng", "mr" to "mar", "gu" to "guj", "zh" to "zho", "ja" to "jpn",
                 "hin" to "hin", "eng" to "eng", "mar" to "mar", "guj" to "guj", "zho" to "zho", "jpn" to "jpn",
                 "und" to "und", "zxx" to "zxx")
fun iso3OfCode(lang: String): String = ISO3[lang] ?: lang

var appRoutedLangs: Set<String> = emptySet()
fun appRoutesLanguage(lang: String): Boolean = lang in appRoutedLangs
var modeInt: Int = 2

object Svc {
//SVC//
}

// ---- the rule the modes mean, as an independent statement ----
fun expected(detected: String, latin: Boolean, latinFallback: String, nonLatinFallback: String,
             enabled: Set<String>, appRouted: Set<String>): String {
    val byScript = if (latin) latinFallback else nonLatinFallback
    val iso3 = IsoCodes.toIso3(detected) ?: return byScript
    if (iso3 in appRouted) return iso3
    return if (iso3 in enabled) iso3 else byScript
}

var bad = 0
var cases = 0
fun check(what: String, ok: Boolean) { if (!ok) { println("FAIL " + what); bad++ } }

fun main() {
    val detected = listOf("hi", "hin", "en", "eng", "mr", "gu", "zh", "ja", "und", "zxx", "", "xx-unknown")
    val fallbacks = listOf(Pair("eng", "hin"), Pair("guj", "mar"), Pair("eng", "eng"))
    val modes = listOf(0, 1, 2, 3, 4, 5)
    // THE ENABLED SETS ARE THE INPUT, and they are chosen to exercise each branch: nothing enabled, one language,
    // the two the fallbacks name, and a set the fallbacks do not name at all.
    val enabledSets = listOf(emptySet(), setOf("hin"), setOf("eng"), setOf("hin", "eng"), setOf("jpn"), setOf("zho"))
    val appSets = listOf(emptySet(), setOf("hin"), setOf("eng"), setOf("jpn"))

    var routedToEngine = 0
    var routedToFallback = 0
    var routedToApp = 0

    for (mode in modes) for (enabled in enabledSets) for (app in appSets) for (f in fallbacks) for (lang in detected) for (latin in listOf(true, false)) {
        modeInt = mode
        appRoutedLangs = app
        // engineFor answers for exactly the enabled languages: that is what "this setup has an engine for it" means.
        LangStore.answer = { l, _ -> if (l in enabled) "com.example.tts" else "" }
        cases++
        val got = Svc.languageForDetectedRun(lang, latin, f.first, f.second)
        val want = expected(lang, latin, f.first, f.second, enabled, app)
        check("mode=$mode enabled=$enabled app=$app latin=$latin lang='$lang' fallbacks=${f.first}/${f.second}: " +
              "spoke '$got', the rule says '$want'", got == want)

        // THE ANSWER IS TOTAL AND SPEAKABLE: never empty, and never a language nothing can speak. An empty answer
        // is the shape that reaches the engine as "no language" and comes out as silence.
        check("mode=$mode lang='$lang': the answer is not empty", got.isNotEmpty())
        val byScript = if (latin) f.first else f.second
        check("mode=$mode enabled=$enabled app=$app lang='$lang': the answer is one of the three the rule allows",
              got == byScript || got == want)

        val iso3 = IsoCodes.toIso3(lang)
        when {
            iso3 != null && iso3 in app -> routedToApp++
            iso3 != null && iso3 in enabled -> routedToEngine++
            else -> routedToFallback++
        }
    }

    // A SWEEP WHERE EVERY BRANCH IS NEVER TAKEN PROVES NOTHING. These counts are the proof that the space above
    // reaches the app's own voice, the engine's own language, and the fallback - each of them a different line of
    // the lifted function.
    println("$cases cases: $routedToApp to the app in front's own voice, $routedToEngine to an enabled engine, " +
            "$routedToFallback to the script's fallback")
    if (routedToApp == 0) { println("FAIL the sweep never reached the app in front's own voice"); bad++ }
    if (routedToEngine == 0) { println("FAIL the sweep never reached an enabled language's own engine"); bad++ }
    if (routedToFallback == 0) { println("FAIL the sweep never reached a script fallback"); bad++ }

    // THE VERDICT CARRIES ITS FIGURES, so a green says what it measured rather than "ok".
    println("HARNESS VERDICT: " + (if (bad == 0) "PASS" else "FAIL") +
            " route cases=$cases app=$routedToApp engine=$routedToEngine fallback=$routedToFallback wrong=$bad")
    kotlin.system.exitProcess(if (bad == 0) 0 else 1)
}
