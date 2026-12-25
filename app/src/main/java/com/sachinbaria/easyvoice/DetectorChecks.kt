package com.sachinbaria.easyvoice

// THE THREE SWITCH-OVER GATES, ASKED BY THE APP ITSELF (2026-12-25).
//
// Two JNI bindings and the family order cannot be proven by any harness on a
// build machine: a binding with a mangled name fails at its first call rather
// than at compile, and the family order depends on the phone's libcore HashSet,
// which no JVM harness can be. The owner has no computer and no logging, so the
// proof has to be something the app can do on a tap and show him.
//
// FOUR STATES PER CHECK, AND THE FOURTH IS THE POINT. PASS, FAIL, and
// COULD NOT RUN. A check that could not reach its binding is never counted as a
// pass: the aggregate counts only checks that RAN, so "2 of 3 proven, 1 could
// not run" is the honest sentence and "3 of 3" is the only thing that reads as
// green. A page that says OK because nothing ran is the defect this whole port
// is about, and it would be the last place it could hide, because it is the one
// thing he would look at.
//
// IT CALLS THE REAL ENTRY POINTS, never a parallel implementation: the same
// Cld2Bridge calls and the same WindowedDetector the detector uses. It sets no
// language hints and no detect sets, so opening it cannot change the voice he
// hears.
//
// WHAT IT DOES NOT PROVE, and this belongs on the page in his language too: that
// the two calls link and answer, and that one family with a real choice resolves
// as expected on THIS phone. Not the port's answers across everything (that is
// the harnesses' job), and not every family.
//
// THE EXPECTED VALUES ARE PINNED, with the record each came from, and
// tools/verify/selfcheck re-derives them from those records and fails if a
// constant has drifted. Without that they would be a second truth nobody checks.
internal enum class CheckState { PASS, FAIL, COULD_NOT_RUN }

internal class CheckResult(
    val name: String,
    val state: CheckState,
    val got: String = "",
    val want: String = "",
    val why: String = "",
)

internal class CheckReport(val results: List<CheckResult>) {
    val ran: Int get() = results.count { it.state != CheckState.COULD_NOT_RUN }
    val proven: Int get() = results.count { it.state == CheckState.PASS }
    val allProven: Boolean get() = results.isNotEmpty() && results.all { it.state == CheckState.PASS }

    // The one line he can read out or copy. It never says OK for a check that did
    // not run.
    fun summary(): String {
        if (allProven) return "${results.size} of ${results.size} proven"
        // EVERY STATE THAT OCCURRED IS NAMED. The window that runs this engine
        // caught the first version dropping the failures whenever a check had
        // also failed to run -- "1 of 3 proven, 1 could not run" for a run with a
        // failure in it. A summary that leaves a state out is the same defect the
        // page exists to avoid, one line further down.
        val failed = results.count { it.state == CheckState.FAIL }
        val couldNot = results.count { it.state == CheckState.COULD_NOT_RUN }
        val parts = ArrayList<String>(3)
        parts.add("$proven of ${results.size} proven")
        if (failed > 0) parts.add("$failed failed")
        if (couldNot > 0) parts.add("$couldNot could not run")
        return parts.joinToString(", ")
    }
}

internal object DetectorChecks {

    // ---- the pinned values, and where each came from -----------------------

    // tools/verify/replay/corpus/replay.corpus, case 1173, fn cld2HintedScore/hi
    // and /mr on this text: CLD2 told the text is Hindi scores it 1181, told it is
    // Marathi 1102. The binding answers both, so a mangled name or a wrong hint
    // cannot pass this.
    const val HINT_TEXT = "नंबर 9876543210"
    const val HINT_HI = 1181.0
    const val HINT_MR = 1102.0

    // The same corpus, case 1173, fn detectWindowed/log: rawOut='hi|...' -- the
    // window entry point names this text Hindi and calls itself reliable.
    const val WINDOW_TEXT = "नंबर 9876543210"
    const val WINDOW_WANT = "hi"

    // tools/verify/familyselect/reference/selection.txt, set "de": the Latin
    // family's primary is "en", which the set does not hold, so the first member
    // in family order that the set holds answers -- and that is "de".
    const val FAMILY_WANT = "de"

    fun run(detector: Detector, iso3Of: (String) -> String): CheckReport {
        val out = ArrayList<CheckResult>(3)
        out.add(hintedScore(detector))
        out.add(window(detector))
        out.add(familyOrder(iso3Of))
        return CheckReport(out)
    }

    private fun bytes(text: String): ByteArray = Wtf8.encode(text, 0, text.length)

    private fun hintedScore(detector: Detector): CheckResult {
        val name = "CLD2 score call"
        val want = "%.0f / %.0f".format(HINT_HI, HINT_MR)
        return try {
            if (detector === Detectors.cld2 && !Cld2Bridge.ensureLoaded())
                return CheckResult(name, CheckState.COULD_NOT_RUN, why = "the detector library is not loaded")
            val hi = detector.hintedScore(bytes(HINT_TEXT), detector.langOf("hi"))
            val mr = detector.hintedScore(bytes(HINT_TEXT), detector.langOf("mr"))
            val got = "%.0f / %.0f".format(hi, mr)
            CheckResult(name, if (got == want) CheckState.PASS else CheckState.FAIL, got, want)
        } catch (t: Throwable) {
            // UnsatisfiedLinkError lands here and names the symbol, which is the
            // exact symptom of a mangled JNI name.
            CheckResult(name, CheckState.COULD_NOT_RUN, why = (t.message ?: t::class.java.simpleName))
        }
    }

    private fun window(detector: Detector): CheckResult {
        val name = "CLD2 window call"
        return try {
            if (detector === Detectors.cld2 && !Cld2Bridge.ensureLoaded())
                return CheckResult(name, CheckState.COULD_NOT_RUN, why = "the detector library is not loaded")
            val got = WindowedDetector.detectWindowLang(bytes(WINDOW_TEXT), detector)
            CheckResult(name, if (got == WINDOW_WANT) CheckState.PASS else CheckState.FAIL, got, WINDOW_WANT)
        } catch (t: Throwable) {
            CheckResult(name, CheckState.COULD_NOT_RUN, why = (t.message ?: t::class.java.simpleName))
        }
    }

    // THE FAMILY CHECK CANNOT RUN YET, and it says so rather than passing. The
    // okIso3 selection (familyLangForCp) is not ported: when it is, this calls it
    // with the Latin family and the set {de} and compares against FAMILY_WANT.
    // Until then the honest state is COULD NOT RUN with the reason -- which is
    // also the only place in the app where that state is exercised in production.
    // THE REAL CALL, with the map the app hands the core: IsoCodes.iso2Pairs is
    // what initIsoMaps pushes through setIsoMap, so the row reads the same map the
    // detector reads and cannot pass on a different one. The code point is 'a',
    // whose family is the Latin one; the set holds only German, whose ISO3 is not
    // the family's primary, so the answer is the first member in family order --
    // "de" -- and a wrong order answers "en" or something else.
    private fun familyOrder(iso3Of: (String) -> String): CheckResult {
        val name = "Family order"
        return try {
            val got = FamilySelection.select('a'.code, setOf(iso3Of("de")), iso3Of)
            CheckResult(name, if (got == FAMILY_WANT) CheckState.PASS else CheckState.FAIL, got, FAMILY_WANT)
        } catch (t: Throwable) {
            CheckResult(name, CheckState.COULD_NOT_RUN, want = FAMILY_WANT,
                why = (t.message ?: t::class.java.simpleName))
        }
    }
}
