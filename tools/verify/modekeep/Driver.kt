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
data class PrefKey<T>(val name: String)
fun intPreferencesKey(name: String): PrefKey<Int> = PrefKey(name)
fun booleanPreferencesKey(name: String): PrefKey<Boolean> = PrefKey(name)
class Preferences(val map: Map<String, Any?> = emptyMap()) {
    @Suppress("UNCHECKED_CAST")
    operator fun <T> get(key: PrefKey<T>): T? = map[key.name] as T?
}

class Context

// THE WRITE THE MIGRATION MAKES (2026-12-30). writeModeOnce goes through writeLater, so the stand-in is writeLater:
// it runs the block against a map and records the value it was given. That makes "the migration writes mix once, and
// does not write again on the next read" a thing this harness can fail on rather than a claim.
val modeWrites = ArrayList<Int>()
fun writeLater(ctx: Context, block: (MutableMap<PrefKey<*>, Any?>) -> Unit) {
    val m = HashMap<PrefKey<*>, Any?>()
    block(m)
    (m[PrefKey<Int>("auto_mode")] as? Int)?.let { modeWrites.add(it) }
}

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
    fun run(stored: Int?, wantMode: Int, wantName: String, what: String, wantWrites: Int = 0) {
        EngineFinder.known = false
        EngineFinder.builtInEngine = ""
        EngineFinder.attachCalls = 0
        EasyVoiceTtsService.modeInt = -1
        modeWrites.clear()
        val map = HashMap<String, Any?>()
        if (stored != null) map["auto_mode"] = stored
        map["locale_spans"] = true
        loadMode(Context(), Preferences(map))
        check("$what: the mode it comes back with", EasyVoiceTtsService.modeInt, wantMode)
        check("$what: the screen is told", readingMode(), wantName)
        check("$what: nothing asks the engine finder", EngineFinder.attachCalls, 0)
        check("$what: the migration's writes", modeWrites.size, wantWrites)
        if (wantWrites > 0) check("$what: what it wrote", modeWrites[0], 4)
        if (!EasyVoiceTtsService.localeSpansFlag) { failures++; println("  FAIL  $what: locale_spans was not read") }
    }

    println("J-51, after none mode was deleted: the mode a user chose survives, and nothing rewrites it")
    // EVERY MODE THAT EXISTS, each by its own number. A walk that visited one mode twice would prove nothing, so
    // each is a case of its own and the name is asserted with it.
    // A STORED 1 OR 5 IS MIGRATED TO MIX, AND THE MIGRATION IS WRITTEN (owner, 2026-12-30). Both are modes the app no
    // longer has; leaving the number in the file would bring it back if the branch were ever dropped, so loadMode writes
    // 4 once. Asserted here as both the value that comes out and the write that was made.
    run(1, 4, "mix", "stored 1 (the deleted dual), migrated", wantWrites = 1)
    run(5, 4, "mix", "stored 5 (the deleted multilingual), migrated", wantWrites = 1)
    run(2, 2, "auto", "stored 2 (auto)")
    run(3, 3, "google", "stored 3 (google)")
    run(4, 4, "mix", "stored 4 (mixed)")
    // THE HOLE NONE MODE LEFT (owner, 2026-12-30): a stored 0 is left exactly as it was found - the file keeps what
    // it had - and the screen is told google, the same answer an unset key gets. Both halves are asserted, because
    // "reads as google" without "and is not rewritten" would let the app move the file under the user.
    run(0, 0, "google", "stored 0 (the hole none left)")
    run(null, 3, "google", "no stored key at all")
    // AND THE MIGRATION DOES NOT REPEAT: after it, the stored value is 4, so a second read takes the 4 case and writes
    // nothing. That is the half that stops a write loop on every start.
    run(4, 4, "mix", "the migrated value, read again")
    // THE WRITE SIDE: "none" can no longer be written, and it lands on google rather than on a mode that is gone.
    // THE WRITE SIDE, AND ONLY THE NAMES THAT STILL EXIST GET THEIR OWN NUMBER (2026-12-30): dual, multilingual and
    // none were deleted, and each of them now lands on google rather than on a mode that is gone. The three that
    // remain are asserted by name AND number, so a future deletion cannot quietly repoint one of them.
    for (pair in listOf("auto" to 2, "google" to 3, "mix" to 4)) {
        val name = pair.first
        setReadingMode(name)
        check("setReadingMode(\"$name\")", EasyVoiceTtsService.modeInt, pair.second)
        check("setReadingMode(\"$name\") reads back as", readingMode(), name)
    }
    for (name in listOf("dual", "multilingual", "none")) {
        setReadingMode(name)
        check("setReadingMode(\"$name\") lands on google", EasyVoiceTtsService.modeInt, 3)
        check("setReadingMode(\"$name\") reads back as", readingMode(), "google")
    }
    println(if (failures == 0) "MODE KEPT: every case passed" else "FAILED: $failures")
    if (failures != 0) throw AssertionError("$failures failed")
}
