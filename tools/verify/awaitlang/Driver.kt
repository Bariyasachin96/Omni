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

    // A CANCEL IS NOT A FAILURE (2026-12-25). A CancellationException out of the fetch must leave the function by the
    // throw, not be turned into a reason: a reason would put an error on screen for a job the caller abandoned, and it
    // is the one shape where "no retry" and "no answer" look identical from outside. The case asserts the exception
    // comes out AND that it is a CancellationException - any other throw would be a different bug wearing its coat.
    fun cancelled(name: String, compiles: List<PiperEngine.Setup?>, fetches: List<Throwable?>, wantFetched: Int, wantCompiled: Int) {
        PiperEngine.script = compiles
        PiperEngine.fetchScript = fetches
        PiperEngine.fetched.set(0); PiperEngine.compiled.set(0)
        var thrown: Throwable? = null
        var answered: PiperEngine.Setup? = null
        try {
            answered = runBlocking { PiperEngine.awaitLanguage(ctx, "en-us") }
        } catch (ex: Throwable) {
            thrown = ex
        }
        val f = PiperEngine.fetched.get(); val c = PiperEngine.compiled.get()
        val why = "fetched=$f (want $wantFetched) compiled=$c (want $wantCompiled) threw=${thrown?.javaClass?.simpleName ?: "nothing"} answer=${answered?.code ?: "none"}"
        if (thrown !is kotlinx.coroutines.CancellationException || f != wantFetched || c != wantCompiled) {
            fails++
            notes.add("$name: $why")
        } else {
            println("ok    $name: $why")
        }
    }

    // The fetch is cancelled: one fetch, no compile, the exception out - not a reason, and not a second fetch.
    cancelled("a cancelled fetch is rethrown, not turned into a reason",
        listOf(null), listOf(kotlinx.coroutines.CancellationException("abandoned")), 1, 0)
    // The RE-FETCH is cancelled: the retry's own fetch is the second place a cancel can arrive, and it is a separate
    // catch - so it gets a case rather than riding on the first one's.
    cancelled("a cancelled re-fetch is rethrown too",
        listOf(PiperEngine.Setup(PiperEngine.SetupFailure.SOURCES_GONE), null),
        listOf(null, kotlinx.coroutines.CancellationException("abandoned")), 2, 1)

    // THE GUARD'S OWN STATE HAS TO BE VISIBLE OR NONE OF THE ABOVE MEANS ANYTHING: if the retry counter could not be
    // read from here, these four lines would be four assertions about a function nobody can watch. The counters are
    // this harness's, incremented by the fakes the lifted code calls, so a retry that did not happen cannot hide.
    if (PiperEngine.fetched.get() == 0 && PiperEngine.compiled.get() == 0) {
        println("CANNOT SEE: the counters never moved, so nothing above measured the retry")
        kotlin.system.exitProcess(1)
    }
    for (n in notes) println("FAIL  $n")
    if (fails == 0) {
        println("HARNESS VERDICT: PASS awaitlang cases=6 fails=0")
    } else {
        println("HARNESS VERDICT: FAIL awaitlang cases=6 fails=$fails")
        kotlin.system.exitProcess(1)
    }
}
