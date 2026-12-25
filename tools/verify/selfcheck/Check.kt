package replay

// THE SELF-CHECK'S OWN WINDOW (2026-12-25). Runs DetectorChecks against the
// RECORDED detector: what it proves is the engine's logic, not the phone's
// bindings. A check that answers right is PASS, one that answers wrong is FAIL,
// and one that cannot reach its entry point is COULD NOT RUN and is not counted.
import com.sachinbaria.easyvoice.CheckState
import com.sachinbaria.easyvoice.Detected
import com.sachinbaria.easyvoice.Detector
import com.sachinbaria.easyvoice.DetectorChecks

private class Recorded(private val cheat: Boolean) : Detector {
    override val unknown: Int get() = RecordedCld2.UNKNOWN_LANGUAGE
    override fun code(lang: Int): String = RecordedCld2.languageCode(lang)
    override fun detect(bytes: ByteArray, hint: Int): Detected? = null
    override fun langOf(code: String): Int = RecordedCld2.languageFromCode(code)
    override fun hintedScore(bytes: ByteArray, lang: Int): Double {
        val a = RecordedCld2.extDetect(com.sachinbaria.easyvoice.Wtf8.decode(bytes), lang)
            ?: throw IllegalStateException("no record")
        val v = if (a.summary == lang) a.score3[0] else 0.0
        return if (cheat) v + 1.0 else v
    }
    override fun detectWindow(bytes: ByteArray): Detected? =
        RecordedCld2.detectWindow(com.sachinbaria.easyvoice.Wtf8.decode(bytes))?.let {
            Detected(it.summary, it.language3, it.percent3, it.reliable)
        }
}

fun main(args: Array<String>) {
    // A REAL CHECK COUNT, SO THE VERDICT CAN MOVE (2026-12-25). Every assertion below goes through
    // expect(), which counts itself: a figure the harness prints has to be one it computed, not one it
    // asserted in a string.
    var checks = 0
    fun expect(cond: Boolean, msg: String) {
        checks++
        if (!cond) { println("FAIL " + msg); bad++ }
    }
    val loaded = RecordedCld2.load(args[0])
    println("  corpus: " + loaded + " answers")
    var bad = 0
    val ok = DetectorChecks.run(Recorded(false))
    println("  honest:  " + ok.results.joinToString("; ") { "${it.name}=${it.state}" } + " | " + ok.summary())
    expect(ok.results[0].state == CheckState.PASS, "score check not PASS")
    expect(ok.results[1].state == CheckState.PASS, "window check not PASS")
    expect(ok.results[2].state == CheckState.COULD_NOT_RUN, "family check not COULD NOT RUN")
    expect(ok.summary() == "2 of 3 proven, 1 could not run", "summary [" + ok.summary() + "]")

    val wrong = DetectorChecks.run(Recorded(true))
    println("  lying:   " + wrong.results.joinToString("; ") { "${it.name}=${it.state}" } + " | " + wrong.summary())
    expect(wrong.results[0].state == CheckState.FAIL, "a wrong score was not FAIL")
    expect(wrong.summary() == "1 of 3 proven, 1 failed, 1 could not run", "lying summary [" + wrong.summary() + "]")

    if (bad == 0) println("ok    selfcheck            the three states, and a could-not-run that is not a pass")
    else println("FAIL  selfcheck            " + bad + " assertion(s)")
    // THE GATE READS THIS LINE AND NOTHING ELSE (2026-12-25): an exit code is not a measurement, and a
    // harness that exits 0 without a figure reads as a red on every run - which is what happened to the
    // logger, familyselect, portreplay and this file. corpus= is the recorded answers loaded, so a
    // corpus that shrank is visible beside the checks.
    println("HARNESS VERDICT: %s selfcheck checks=%d fails=%d corpus=%d".format(
        if (bad == 0) "PASS" else "FAIL", checks, bad, loaded))
    if (bad != 0) System.exit(1)
}
