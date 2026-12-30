// ---- hand-written driver; the function above it is lifted verbatim ----
//
// The three names loadMode reads out of the settings, stubbed to the shape the
// real DataStore API has, so this harness needs no jar and no network: it asks one
// question -- which reading mode comes out of loadMode, and does it survive a
// query the app could not answer (J-51).
//
// THE STUB STAYS, AND THIS IS THE REASON WRITTEN DOWN (owner via main, 2026-12-23).
// A check that needs a jar and a network before it can run stops being a check - that
// is J-50's lesson, learned the hard way. The stub covers exactly what the lifted code
// touches: a key constructor and a read. Nothing else is faked, and the lifted
// function compiling against it is what keeps the two in step. Do not "fix" this into
// the real library: settingsread and persist are the harnesses for the store itself.
class PrefKey<T>(val name: String)
fun intPreferencesKey(name: String): PrefKey<Int> = PrefKey(name)
fun booleanPreferencesKey(name: String): PrefKey<Boolean> = PrefKey(name)
class Preferences(val map: Map<String, Any?> = emptyMap()) {
    @Suppress("UNCHECKED_CAST")
    operator fun <T> get(key: PrefKey<T>): T? = map[key.name] as T?
}

class Context

// The two statics loadMode writes, and nothing else.
object EasyVoiceTtsService {
    var modeInt = -1
    var localeSpansFlag = false
}

// EngineFinder as loadMode sees it: was the question answered, and what was the
// answer. attach() is where the real one asks the package manager; here the
// harness decides the answer, which is the variable under test.
object EngineFinder {
    var builtInEngine: String = ""
    var known = false
    fun builtInEngineKnown(): Boolean = known
    var attachCalls = 0
    fun attach(ctx: Context) { attachCalls++ }
}

private var failures = 0
private fun check(what: String, got: Any?, want: Any?) {
    if (got == want) println("  ok    $what -> $got")
    else { failures++; println("  FAIL  $what -> $got, wanted $want") }
}

fun main() {
    // THE ONE QUESTION NOW (2026-12-30): what survives a round trip. loadMode no longer asks the engine finder
    // anything - none mode and the fallback that reached it were deleted - so "the query could not be answered"
    // is not a case any more; "the stored value comes back unchanged, and the screen is told a mode that exists"
    // is, and it is asserted for every value the app can hold.
    fun run(stored: Int?, wantMode: Int, wantName: String, what: String) {
        EngineFinder.known = false
        EngineFinder.builtInEngine = ""
        EngineFinder.attachCalls = 0
        EasyVoiceTtsService.modeInt = -1
        val map = HashMap<String, Any?>()
        if (stored != null) map["auto_mode"] = stored
        map["locale_spans"] = true
        loadMode(Context(), Preferences(map))
        check("$what: the stored value comes back unchanged", EasyVoiceTtsService.modeInt, wantMode)
        check("$what: the screen is told", readingMode(), wantName)
        check("$what: nothing asks the engine finder", EngineFinder.attachCalls, 0)
        if (!EasyVoiceTtsService.localeSpansFlag) { failures++; println("  FAIL  $what: locale_spans was not read") }
    }

    println("J-51, after none mode was deleted: the mode a user chose survives, and nothing rewrites it")
    // EVERY MODE THAT EXISTS, each by its own number. A walk that visited one mode twice would prove nothing, so
    // each is a case of its own and the name is asserted with it.
    run(1, 1, "dual", "stored 1 (dual)")
    run(2, 2, "auto", "stored 2 (auto)")
    run(3, 3, "google", "stored 3 (google)")
    run(4, 4, "mix", "stored 4 (mixed)")
    run(5, 5, "multilingual", "stored 5 (multilingual)")
    // THE HOLE NONE MODE LEFT (owner, 2026-12-30): a stored 0 is left exactly as it was found - the file keeps what
    // it had - and the screen is told google, the same answer an unset key gets. Both halves are asserted, because
    // "reads as google" without "and is not rewritten" would let the app move the file under the user.
    run(0, 0, "google", "stored 0 (the hole none left)")
    run(null, 3, "google", "no stored key at all")
    // THE WRITE SIDE: "none" can no longer be written, and it lands on google rather than on a mode that is gone.
    for (pair in listOf("dual" to 1, "auto" to 2, "google" to 3, "mix" to 4, "multilingual" to 5, "none" to 3)) {
        val name = pair.first
        setReadingMode(name)
        check("setReadingMode(\"$name\")", EasyVoiceTtsService.modeInt, pair.second)
        check("setReadingMode(\"$name\") reads back as", readingMode(), if (name == "none") "google" else name)
    }
    println(if (failures == 0) "MODE KEPT: every case passed" else "FAILED: $failures")
    if (failures != 0) throw AssertionError("$failures failed")
}
