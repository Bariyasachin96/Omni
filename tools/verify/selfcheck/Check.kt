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
    val loaded = RecordedCld2.load(args[0])
    println("  corpus: " + loaded + " answers")
    var bad = 0
    val ok = DetectorChecks.run(Recorded(false)) { it }
    println("  honest:  " + ok.results.joinToString("; ") { "${it.name}=${it.state}" } + " | " + ok.summary())
    if (ok.results[0].state != CheckState.PASS) { println("FAIL score check not PASS"); bad++ }
    if (ok.results[1].state != CheckState.PASS) { println("FAIL window check not PASS"); bad++ }
    if (ok.results[2].state != CheckState.PASS) { println("FAIL family check not PASS"); bad++ }
    if (ok.summary() != "3 of 3 proven") { println("FAIL summary [" + ok.summary() + "]"); bad++ }

    val wrong = DetectorChecks.run(Recorded(true)) { it }
    println("  lying:   " + wrong.results.joinToString("; ") { "${it.name}=${it.state}" } + " | " + wrong.summary())
    if (wrong.results[0].state != CheckState.FAIL) { println("FAIL a wrong score was not FAIL"); bad++ }
    if (wrong.summary() != "2 of 3 proven, 1 failed") { println("FAIL lying summary [" + wrong.summary() + "]"); bad++ }

    // A WRONG MAP MUST FAIL THE FAMILY ROW: this mapper says every code is "xx",
    // so the set holds nothing the family can answer and the row must say FAIL.
    val wrongMap = DetectorChecks.run(Recorded(false)) { "xx" }
    println("  wrong map: " + wrongMap.results.joinToString("; ") { "${it.name}=${it.state}" } + " | " + wrongMap.summary())
    if (wrongMap.results[2].state != CheckState.FAIL) { println("FAIL the family row did not fail on a wrong map"); bad++ }

    if (bad == 0) println("ok    selfcheck            PASS, FAIL on a wrong answer, FAIL on a wrong map, and a summary naming every state")
    else { println("FAIL  selfcheck            " + bad + " assertion(s)"); System.exit(1) }
}
