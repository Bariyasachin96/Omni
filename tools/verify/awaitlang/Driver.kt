// The cases the retry has to answer, one per line in the verdict. Every count here is a call the app makes, so the
// rule "one re-fetch and one retry, never a third" is a number rather than a reading of the code.
import kotlinx.coroutines.runBlocking

fun main() {
    val ctx = Context()
    var fails = 0
    val notes = ArrayList<String>()

    fun case(name: String, script: List<PiperEngine.Setup?>, wantFetched: Int, wantCompiled: Int, wantAnswer: PiperEngine.SetupFailure?, wantSame: Boolean = false) {
        PiperEngine.script = script
        PiperEngine.fetched.set(0); PiperEngine.compiled.set(0)
        val answer = runBlocking { PiperEngine.awaitLanguage(ctx, "en-us") }
        val f = PiperEngine.fetched.get(); val c = PiperEngine.compiled.get()
        val got = answer?.code
        if (f != wantFetched || c != wantCompiled || got != wantAnswer) {
            fails++
            notes.add("$name: fetched=$f (want $wantFetched) compiled=$c (want $wantCompiled) answer=$got (want $wantAnswer)")
        } else {
            println("ok    $name: fetched=$f compiled=$c answer=$got")
        }
    }

    // A clean compile: one fetch, one compile, no retry.
    case("a clean install fetches once and compiles once", listOf(null), 1, 1, null)
    // SOURCES_GONE once: exactly one re-fetch and one retry, then it succeeds.
    case("SOURCES_GONE once re-fetches once and retries once", listOf(PiperEngine.Setup(PiperEngine.SetupFailure.SOURCES_GONE), null), 2, 2, null)
    // SOURCES_GONE twice: the guard stops it - two fetches, two compiles, and the second answer comes back as it is.
    case("a second SOURCES_GONE returns as it is, and never a third", listOf(PiperEngine.Setup(PiperEngine.SetupFailure.SOURCES_GONE), PiperEngine.Setup(PiperEngine.SetupFailure.SOURCES_GONE)), 2, 2, PiperEngine.SetupFailure.SOURCES_GONE)
    // A failure that is not SOURCES_GONE is not retried at all.
    case("any other failure is not retried", listOf(PiperEngine.Setup(PiperEngine.SetupFailure.COMPILE)), 1, 1, PiperEngine.SetupFailure.COMPILE)

    // THE GUARD'S OWN STATE HAS TO BE VISIBLE OR NONE OF THE ABOVE MEANS ANYTHING: if the retry counter could not be
    // read from here, these four lines would be four assertions about a function nobody can watch. The counters are
    // this harness's, incremented by the fakes the lifted code calls, so a retry that did not happen cannot hide.
    if (PiperEngine.fetched.get() == 0 && PiperEngine.compiled.get() == 0) {
        println("CANNOT SEE: the counters never moved, so nothing above measured the retry")
        kotlin.system.exitProcess(1)
    }
    for (n in notes) println("FAIL  $n")
    if (fails == 0) {
        println("HARNESS VERDICT: PASS awaitlang cases=4 fails=0")
    } else {
        println("HARNESS VERDICT: FAIL awaitlang cases=4 fails=$fails")
        kotlin.system.exitProcess(1)
    }
}
