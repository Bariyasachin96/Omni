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
    // ---- the inputs the lifted iterators read (2026-12-30, 0159) ----
    // The quick-character flag is an INPUT, and it is false: the single-character path belongs to the unicode
    // harnesses' subject, and exercising it here would only test a stub of a table they already measure.
    var quickCharacterFlag = false
    // THE PORT'S ANSWER, IN THE SHAPE THE LIFTED CODE READS IT (2026-12-30, 0159). foldAndDetect is the CLD2 port's
    // crossing - measured by portreplay and portwiring, not here - and what this harness takes from it is its RETURN
    // SHAPE, the same way the enabled set is an input above: element 0 is the folded text and the triples follow,
    // which is the contract forEachRun walks. It is set by the driver and used only by the branch that calls it, and
    // that branch is NOT part of this check: see the note at the sweep below.
    var portAnswer: (String) -> Array<String> = { arrayOf(it) }
    fun foldAndDetect(text: String): Array<String> = portAnswer(text)
//SVC//
}

// ---- the rule the modes mean, as an independent statement ----
fun expected(detected: String, latin: Boolean, latinFallback: String, nonLatinFallback: String,
             enabled: Set<String>, appRouted: Set<String>, disabled: Set<String> = emptySet()): String {
    val byScript = if (latin) latinFallback else nonLatinFallback
    val iso3 = IsoCodes.toIso3(detected) ?: return byScript
    if (iso3 in appRouted) return iso3
    // A LANGUAGE THE SETUP TURNED OFF IS SPOKEN IN THE FALLBACK, whatever else the setup has an engine for: "Disable"
    // is the user's answer, and it wins over an engine that happens to be installed.
    return if (iso3 in enabled && iso3 !in disabled) iso3 else byScript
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
    // THE THIRD ANSWER engineFor CAN GIVE (2026-12-30, 0159). It was never an input: LangStore answered "com.example
    // .tts" or nothing, so the "Disable" branch of the lifted function could not be reached and EV_NEG=disable - a
    // break the run.sh header advertises - PASSED on the committed tree. A control that cannot fail is not a control,
    // and this one had never failed since it was written. The sets below include ones that OVERLAP the enabled set,
    // which is the only way the branch is visible: a language with an engine that the user turned off.
    val disabledSets = listOf(emptySet(), setOf("hin"), setOf("eng"), setOf("hin", "eng"))

    var routedToEngine = 0
    var disabledCases = 0
    var routedToFallback = 0
    var routedToApp = 0

    for (mode in modes) for (enabled in enabledSets) for (disabled in disabledSets) for (app in appSets) for (f in fallbacks) for (lang in detected) for (latin in listOf(true, false)) {
        modeInt = mode
        appRoutedLangs = app
        // engineFor answers for exactly the enabled languages, and "Disable" for exactly the turned-off ones: that is
        // what "this setup has an engine for it" and "the user turned it off" mean to the lifted function.
        LangStore.answer = { l, _ -> if (l in disabled) "Disable" else if (l in enabled) "com.example.tts" else "" }
        cases++
        val got = Svc.languageForDetectedRun(lang, latin, f.first, f.second)
        val want = expected(lang, latin, f.first, f.second, enabled, app, disabled)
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
            iso3 != null && iso3 in enabled && iso3 !in disabled -> routedToEngine++
            else -> routedToFallback++
        }
        if (iso3 != null && iso3 in enabled && iso3 in disabled) disabledCases++
    }

    // A SWEEP WHERE EVERY BRANCH IS NEVER TAKEN PROVES NOTHING. These counts are the proof that the space above
    // reaches the app's own voice, the engine's own language, and the fallback - each of them a different line of
    // the lifted function.
    println("$cases cases: $routedToApp to the app in front's own voice, $routedToEngine to an enabled engine, " +
            "$routedToFallback to the script's fallback")
    if (routedToApp == 0) { println("FAIL the sweep never reached the app in front's own voice"); bad++ }
    if (routedToEngine == 0) { println("FAIL the sweep never reached an enabled language's own engine"); bad++ }
    if (routedToFallback == 0) { println("FAIL the sweep never reached a script fallback"); bad++ }
    // AND THE SWEEP MUST REACH THE THIRD ANSWER, or the disable control is dead again without anyone noticing.
    if (disabledCases == 0) { println("FAIL the sweep never reached a language the setup has an engine for and the user turned off"); bad++ }

    // ---- THE RUNS OF A MIXED SENTENCE, IN THE ORDER THEY WERE DETECTED (2026-12-30, 0159) ----
    // 0147 asked where ONE detected run goes. This asks the question a mixed sentence raises and nothing answered:
    // given a sentence detected as a sequence of runs, does every run reach the speaker ONCE, IN ORDER, WITH ITS OWN
    // TEXT, and in the language the mode's rule gives it? The expectation is still the rule, not a recording: each
    // run's language comes from `expected`, the same independent statement the sweep above uses.
    //
    // WHAT IS AN INPUT HERE: the sentence's runs, as the port reports them. The port's own answer is portreplay's and
    // portwiring's subject. What is asserted is the iteration and the routing of those runs.
    //
    // NOT COVERED, SAID HERE: forEachDetectedRun's short-answer branch (n < 5), where the port returned a single run
    // with no spans, calls foldAndDetect and would only exercise the stub above. Covering it needs the real port,
    // which is a different harness's job; leaving it unstated is how a branch disappears.
    class Run(val text: String, val lang: String, val latin: Boolean)
    fun flatOf(sentence: String, runs: List<Run>): Pair<Array<String>, Int> {
        val a = ArrayList<String>()
        a.add("0"); a.add("0"); a.add("un"); a.add(sentence); a.add(sentence)
        for (r in runs) { a.add(r.lang); a.add(if (r.latin) "1" else "0"); a.add(r.text) }
        return Pair(a.toTypedArray(), 5 + 3 * runs.size)
    }
    // WHAT THIS CORPUS IS, FOR WHOEVER READS A GREEN HERE IN SIX MONTHS (2026-12-30, 0159). Four sentences, written
    // by hand, and nothing else:
    //   1. "the quick brown fox " + a Hindi run + "and back again"   (English, Hindi, English)
    //   2. a Hindi run + "hello"                                     (Hindi, English)
    //   3. a single English run
    //   4. a Gujarati run + a Marathi run + "english tail"           (Gujarati, Marathi, English)
    // The detector is NOT exercised: the runs are inputs, as the port reports them, and the port's own answers are
    // portreplay's and portwiring's subject. No real text is used anywhere in this harness. forEachDetectedRun's
    // short-answer branch (n < 5) is not covered at all.
    // A GREEN ON THIS HARNESS IS A GREEN ABOUT FOUR SENTENCES AND THE RULE'S CROSS PRODUCT. It is not coverage of
    // routing, and any baseline row set against it must carry that sentence in its reason line, or the first person
    // to read a green without this conversation will read it as one.
    val mixed = listOf(
        listOf(Run("the quick brown fox ", "en", true), Run("नमस्ते दुनिया ", "hi", false), Run("and back again", "en", true)),
        listOf(Run("नमस्ते ", "hi", false), Run("hello", "en", true)),
        listOf(Run("hello there", "en", true)),
        listOf(Run("गुजरात ", "gu", false), Run("मराठी ", "mr", false), Run("english tail", "en", true))
    )
    val mixedEnabled = setOf("hin", "eng")
    // THE FALLBACKS ARE THE OTHER HALF OF THE BREAK (2026-12-30, 0159). With a non-latin fallback that is itself Hindi,
    // a Hindi run sent to the fallback still comes out Hindi and the mis-route is invisible - the first version of this
    // section used exactly that pair and its break passed. The fallbacks here are English for both scripts, which is the
    // configuration where "a Hindi run in the English voice" is a sentence someone can actually hear.
    val mixedFallbacks = Pair("eng", "eng")
    // THE STUBS ARE SET FOR THIS SECTION, NOT INHERITED FROM THE SWEEP (2026-12-30, 0159). The first version of this
    // left LangStore.answer bound to the LAST enabled set the sweep tried, so a Hindi run had no engine here and the
    // non-latin fallback happened to be Hindi: the check passed while testing nothing, and the hindi break below did
    // not fail on it. A check whose inputs are left over from another loop is a check that cannot fail for the right
    // reason, which is the defect this whole programme exists to find - so the inputs are set here, and the break is
    // what proves they are.
    modeInt = 2
    appRoutedLangs = emptySet()
    LangStore.answer = { l, _ -> if (l in mixedEnabled) "com.example.tts" else "" }
    var runsSeen = 0
    for ((si, runs) in mixed.withIndex()) {
        val sentence = runs.joinToString("") { it.text }
        val (flat, n) = flatOf(sentence, runs)
        val got = ArrayList<Triple<String, String, String>>()   // text emitted, language it would be spoken in, detected
        Svc.forEachDetectedRun(flat, 0, n, false) { lang: String, latin: Boolean, text: String ->
            got.add(Triple(text, Svc.languageForDetectedRun(lang, latin, mixedFallbacks.first, mixedFallbacks.second), lang))
        }
        runsSeen += got.size
        check("sentence $si: " + got.size + " run(s) emitted, the sentence was detected as " + runs.size, got.size == runs.size)
        if (got.size == runs.size) {
            for (i in runs.indices) {
                val want = runs[i]
                // THE ORDER AND THE TEXT, run by run: an iteration that emitted the right runs in the wrong order, or
                // one run's text twice, fails HERE and names the run.
                check("sentence $si run $i: emitted '" + got[i].first + "', the run is '" + want.text + "'",
                      got[i].first == want.text)
                // THE LANGUAGE, from the mode's rule rather than from what the app answered.
                val rule = expected(want.lang, want.latin, mixedFallbacks.first, mixedFallbacks.second, mixedEnabled, emptySet())
                check("sentence $si run $i ('" + want.text.trim() + "'): spoke '" + got[i].second +
                      "', the rule says '" + rule + "'", got[i].second == rule)
            }
            check("sentence $si: the runs read back as the sentence", got.joinToString("") { it.first } == sentence)
        }
    }
    // A SWEEP THAT NEVER EMITTED A RUN PROVES NOTHING.
    if (runsSeen == 0) { println("FAIL the mixed-sentence sweep emitted no run at all"); bad++ }
    println("mixed sentences: " + mixed.size + " sentences, " + runsSeen + " runs emitted")

    // THE VERDICT CARRIES ITS FIGURES, so a green says what it measured rather than "ok".
    println("HARNESS VERDICT: " + (if (bad == 0) "PASS" else "FAIL") +
            " route cases=$cases app=$routedToApp engine=$routedToEngine fallback=$routedToFallback disabled=$disabledCases runs=$runsSeen wrong=$bad")
    kotlin.system.exitProcess(if (bad == 0) 0 else 1)
}
