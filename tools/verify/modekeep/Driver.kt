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
private fun check(what: String, got: Int, want: Int) {
    if (got == want) println("  ok    $what -> mode $got")
    else { failures++; println("  FAIL  $what -> mode $got, wanted $want") }
}

fun main() {
    fun run(stored: Int?, known: Boolean, engine: String, want: Int, what: String, wantAttach: Int) {
        EngineFinder.known = known
        EngineFinder.builtInEngine = engine
        EngineFinder.attachCalls = 0
        EasyVoiceTtsService.modeInt = -1
        val map = HashMap<String, Any?>()
        if (stored != null) map["auto_mode"] = stored
        map["locale_spans"] = true
        loadMode(Context(), Preferences(map))
        check(what, EasyVoiceTtsService.modeInt, want)
        if (!EasyVoiceTtsService.localeSpansFlag) { failures++; println("  FAIL  $what: locale_spans was not read") }
        // Only Google mode asks the package manager at all: the other modes read
        // their languages, and a failed query has nothing to do with them.
        if (EngineFinder.attachCalls != wantAttach) { failures++; println("  FAIL  $what: attach was called ${EngineFinder.attachCalls} times, wanted $wantAttach") }
    }

    println("J-51: the reading mode a user chose survives a question the app could not answer")
    // THE CASE THIS EXISTS FOR: mode 3 stored, the package manager refused the
    // query. The mode must stay 3 -- nothing has been learned about the phone.
    run(3, known = false, engine = "", want = 3, what = "google mode, query not answerable", wantAttach = 1)
    // The answered cases keep the behaviour they always had.
    run(3, known = true, engine = "com.google.android.tts", want = 3, what = "google mode, engine present", wantAttach = 1)
    run(3, known = true, engine = "", want = 0, what = "google mode, answered: no engine", wantAttach = 1)
    // Every other mode is untouched by any of this.
    run(2, known = false, engine = "", want = 2, what = "auto mode, query not answerable", wantAttach = 0)
    run(4, known = true, engine = "com.google.android.tts", want = 4, what = "mixed mode, engine present", wantAttach = 0)
    // No stored value at all: the default is Google mode, and it stays that way
    // when the query cannot be answered.
    run(null, known = false, engine = "", want = 3, what = "no stored mode, query not answerable", wantAttach = 1)
    println(if (failures == 0) "MODE KEPT: every case passed" else "FAILED: $failures")
    if (failures != 0) throw AssertionError("$failures failed")
}
