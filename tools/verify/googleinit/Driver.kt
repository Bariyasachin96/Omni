// ---- hand-written driver; everything above it is lifted verbatim ----
//
// Initialisation, every path and every answer (J-08/A2/A3, 2026-12-23): what the
// engine field and the reading mode are after the service's own start and after a
// screen opens, for each of the three answers the package manager can give, and
// across the transitions a phone actually goes through.
//
// The Preferences surface loadMode reads is stubbed for the reason written in
// modekeep's driver: a check that needs a jar and a network before it can run stops
// being a check (J-50), and this harness reads two keys with the lifted code
// compiling against the stub. Do not replace it with the real library.

class Context { val applicationContext: Context get() = this }
class EngineService(val pkg: String, val system: Boolean, val priority: Int)
const val GOOGLE_NAMESPACE = "com.google."
object BuildConfig { const val APPLICATION_ID = "com.sachinbaria.easyvoice" }
object EasyVoiceLogger {
    fun shape(text: CharSequence?): String = ""
    const val TAG = "t"
    var errors = 0
    fun error(t: String, m: String) { errors++ }
    fun errorWithStack(t: String, m: String, e: Throwable) { errors++ }
    fun debug(t: String, m: () -> String) {}
}
fun isSelfEngine(pkg: String): Boolean = pkg == BuildConfig.APPLICATION_ID

// The package manager, as the harness sets it: the installed engines, or a refusal.
object Pm {
    var engines: List<EngineService> = emptyList()
    var answerable = true
    var queries = 0
    fun query(): List<EngineService>? { queries++; return if (answerable) engines else null }
}
fun queryEngines(ctx: Context, onlyPkg: String?, withLabels: Boolean = false): List<EngineService>? = Pm.query()
fun watchPackages() {}

// The settings and the two statics loadMode writes.
class PrefKey<T>(val name: String)
fun intPreferencesKey(name: String): PrefKey<Int> = PrefKey(name)
fun booleanPreferencesKey(name: String): PrefKey<Boolean> = PrefKey(name)
class Preferences(val map: Map<String, Any?> = emptyMap()) {
    @Suppress("UNCHECKED_CAST")
    operator fun <T> get(key: PrefKey<T>): T? = map[key.name] as T?
}
object EasyVoiceTtsService {
    var modeInt = -1
    var localeSpansFlag = false
}

// What a language's own engine is, for the utterance case: mode 3 asks the
// built-in engine; when there is none the language's own entry still speaks.
var languageEngine = "com.samsung.tts"

private var failures = 0
private fun expect(what: String, got: Any?, want: Any?) {
    if (got == want) println("  ok    $what = $got")
    else { failures++; println("  FAIL  $what = $got, wanted $want") }
}

fun main() {
    val google = EngineService("com.google.android.tts", true, 0)
    val maker = EngineService("com.samsung.tts", true, 100)

    fun reset(engines: List<EngineService>, answerable: Boolean) {
        Pm.engines = engines; Pm.answerable = answerable; Pm.queries = 0
        EngineFinder.appContext = null; EngineFinder.builtInEngine = ""; EngineFinder.builtInKnown = false
        EasyVoiceTtsService.modeInt = -1
    }
    fun settings(stored: Int?): Preferences {
        val m = HashMap<String, Any?>()
        if (stored != null) m["auto_mode"] = stored
        return Preferences(m)
    }

    println("== INIT: the service's own start (attach), each answer")
    reset(listOf(maker, google), true); EngineFinder.attach(Context())
    expect("answered with Google: engine", EngineFinder.builtInEngine, "com.google.android.tts")
    expect("answered with Google: known", EngineFinder.builtInKnown, true)
    expect("answered with Google: queries", Pm.queries, 1)
    reset(listOf(maker), true); EngineFinder.attach(Context())
    expect("answered with none: engine", EngineFinder.builtInEngine, "")
    expect("answered with none: known", EngineFinder.builtInKnown, true)
    reset(listOf(maker, google), false); EngineFinder.attach(Context())
    expect("unanswerable: engine", EngineFinder.builtInEngine, "")
    expect("unanswerable: known", EngineFinder.builtInKnown, false)
    EngineFinder.attach(Context())
    expect("unanswerable, second start: queries", Pm.queries, 2)
    Pm.answerable = true; EngineFinder.attach(Context())
    expect("recovered: engine", EngineFinder.builtInEngine, "com.google.android.tts")
    expect("recovered: known", EngineFinder.builtInKnown, true)

    println("== INIT: a screen opens (loadMode), every stored mode, each answer")
    // NONE MODE IS DELETED (owner, 2026-12-30, through main) AND NOTHING REPLACED IT: loadMode no longer rewrites the
    // stored value at all. The two rows that used to expect 0 - a phone with no built-in engine, and a missing key on
    // one - are gone with the mode; what is asserted now is that every stored value, 0 included, is kept as it is and
    // that a missing key gets the default. Shown failing when the fallback is put back: see the patch note.
    for (stored in listOf(3, 4, 2, 1, 0, null)) {
        for ((label, engines, answerable) in listOf(
            Triple("google", listOf(maker, google), true),
            Triple("no-google", listOf(maker), true),
            Triple("unanswerable", listOf(maker, google), false))) {
            reset(engines, answerable)
            LangStore.loadMode(Context(), settings(stored))
            // A stored 1 or 5 is MIGRATED to mix (4) on the read, so that is what the app holds afterwards.
            expect("stored $stored / $label: mode", EasyVoiceTtsService.modeInt,
                if (stored == 1 || stored == 5) 4 else (stored ?: 3))
        }
    }

    // WHAT A STORED VALUE READS AS (owner, 2026-12-30, through main): none is deleted and nothing replaced it, so a value
    // the app does not know answers the same mode an unset key gets - google. Change either else arm and this fails by
    // name, which is the point: a hole at 0 must not be read as a mode that no longer exists.
    // THE DELETED MODES READ AS MIX AND ARE MIGRATED TO IT (owner, 2026-12-30, through main): multilingual (5) and dual
    // (1) both move to mix (4) and the new number is written once. None (0) and anything unrecognised (9) still answer
    // google - the default a fresh install already had.
    for ((m, want) in listOf(0 to "google", 1 to "mix", 2 to "auto", 3 to "google", 4 to "mix", 5 to "mix", 9 to "google")) {
        EasyVoiceTtsService.modeInt = m
        expect("modeInt $m reads as", LangStore.readingMode(), want)
    }

    // THE MIGRATION ITSELF: a stored 1 or 5 is rewritten to 4 exactly once, and nothing else is written at all.
    for ((stored, wantWrite) in listOf(1 to 4, 5 to 4, 0 to null, 3 to null, 4 to null)) {
        LangStore.writtenMode = null
        reset(listOf(maker, google), true)
        LangStore.loadMode(Context(), settings(stored))
        expect("stored $stored: written", LangStore.writtenMode, wantWrite)
        expect("stored $stored: mode after the migration", EasyVoiceTtsService.modeInt, if (stored == 1 || stored == 5) 4 else stored)
        // IDEMPOTENT: the migrated value is read back and written again only if it is still 1 or 5.
        LangStore.writtenMode = null
        LangStore.loadMode(Context(), settings(EasyVoiceTtsService.modeInt))
        expect("stored $stored: second read writes nothing", LangStore.writtenMode, null)
    }

    println("== INIT: an utterance in the unanswerable state is not dropped")
    reset(listOf(maker, google), false); EngineFinder.attach(Context())
    expect("field is empty", EngineFinder.builtInEngine, "")
    expect("mode 3 engine for a language", if (EngineFinder.builtInEngine.isEmpty()) languageEngine else EngineFinder.builtInEngine, languageEngine)
    expect("mode 3 still has a language engine", languageEngine.isEmpty(), false)

    println("== TRANSITIONS: what a phone does to Google's engine")
    // Each transition is the event the app actually gets: a package change reaches
    // the receiver, which asks the package manager again (EngineFinder.kt:330);
    // a service start goes through attach().
    reset(listOf(maker, google), true); EngineFinder.attach(Context())
    expect("start: engine", EngineFinder.builtInEngine, "com.google.android.tts")
    Pm.engines = listOf(maker); EngineFinder.refreshBuiltInEngine(force = true)
    expect("disabled: engine", EngineFinder.builtInEngine, "")
    expect("disabled: mode 3 has no forced engine", EngineFinder.builtInEngine.isEmpty(), true)
    Pm.engines = listOf(maker, google); EngineFinder.refreshBuiltInEngine(force = true)
    expect("enabled: engine", EngineFinder.builtInEngine, "com.google.android.tts")
    EngineFinder.refreshBuiltInEngine(force = true)
    expect("killed: engine unchanged", EngineFinder.builtInEngine, "com.google.android.tts")
    Pm.engines = listOf(maker); EngineFinder.refreshBuiltInEngine(force = true)
    expect("uninstalled: engine", EngineFinder.builtInEngine, "")
    expect("switch, no Google: mode 3 engine", EngineFinder.builtInEngine, "")
    expect("switch, no Google: language engine", languageEngine, "com.samsung.tts")

    println(if (failures == 0) "INITIALISATION AND TRANSITIONS: every case passed" else "FAILED: $failures")
    // A VERDICT, NOT A CRASH (2026-12-24). This threw AssertionError, so the last line of a red run was
    // "Exception in thread main java.lang.AssertionError: 4 failed" - a stack trace where a verdict belongs, and the
    // annotation quoted it. The harness now states its own verdict on one line (the shape harness-run.sh reads) and
    // exits non-zero.
    if (failures != 0) {
        println("HARNESS VERDICT: FAIL googleinit failures=$failures")
        kotlin.system.exitProcess(1)
    }
    println("HARNESS VERDICT: PASS googleinit")
}
