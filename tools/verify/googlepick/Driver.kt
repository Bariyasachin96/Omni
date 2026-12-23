// ---- hand-written driver; the function above it is lifted verbatim ----
//
// What Google mode reads with, driven over the engine sets a phone can actually
// present (J-08/A2, 2026-12-23): Google's own engine, or nothing.

// The two pieces of the real class pickBuiltIn touches.
class EngineService(val pkg: String, val system: Boolean, val priority: Int)
const val GOOGLE_NAMESPACE = "com.google."
object BuildConfig { const val APPLICATION_ID = "com.sachinbaria.easyvoice" }
// The real isSelfEngine asks the package manager; the only fact this harness needs
// is that our own package is never an engine, and it is filtered before ranking.
fun isSelfEngine(pkg: String): Boolean = pkg == BuildConfig.APPLICATION_ID

private var failures = 0
private fun check(what: String, got: String, want: String) {
    if (got == want) println("  ok    $what -> \"$got\"")
    else { failures++; println("  FAIL  $what -> \"$got\", wanted \"$want\"") }
}

fun main() {
    fun e(pkg: String, system: Boolean, priority: Int = 0) = EngineService(pkg, system, priority)

    println("J-08/A2: Google mode reads with Google's engine, or with nothing")
    // The phone the mode exists for: Google's engine present, a maker's engine
    // ranked above it (system, higher priority) - Google still wins.
    check("google + maker, maker ranks higher",
        pickBuiltIn(listOf(e("com.samsung.tts", true, 100), e("com.google.android.tts", true, 0))),
        "com.google.android.tts")
    // Google updated from Play (not a system app any more) beside the maker's engine.
    check("google updated, not system",
        pickBuiltIn(listOf(e("com.samsung.tts", true, 50), e("com.google.android.tts", false, 0))),
        "com.google.android.tts")
    // THE CASE A2 EXISTS FOR: no Google engine at all. The answer is nothing, not
    // the maker's engine - the field must not name an engine the mode's own screen
    // says it does not use.
    check("maker only", pickBuiltIn(listOf(e("com.samsung.tts", true, 0))), "")
    check("nothing installed", pickBuiltIn(emptyList()), "")
    // Our own service is an engine by the platform's definition and is never the
    // answer, even when it is the only one.
    check("only us", pickBuiltIn(listOf(e(BuildConfig.APPLICATION_ID, false, 0))), "")
    // Ordering among several Google engines stays: system first, then priority.
    check("two google engines",
        pickBuiltIn(listOf(e("com.google.other", false, 999), e("com.google.android.tts", true, 0))),
        "com.google.android.tts")
    println(if (failures == 0) "GOOGLE OR NOTHING: every case passed" else "FAILED: $failures")
    if (failures != 0) throw AssertionError("$failures failed")
}
