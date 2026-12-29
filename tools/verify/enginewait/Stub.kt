// Scaffolding for tools/verify/enginewait: every member the lifted
// retryOrFail/applyRead reads and writes, plus the engine and the main looper
// behind them. None of this is the decision under test -- that text is lifted
// verbatim from EngineFinder.kt (see gen.py).
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice

// THE SERVICE'S OWN HOLD ON AN ENGINE (2026-12-24): the cold-engine branch asks whether another binding to the
// engine survives before shutting the scan's temporary client. Nothing is held here, which is the case the rule
// is about: with no other binding, the temporary client is the last one and stays open.
object EasyVoiceTtsService {
    @JvmStatic fun liveClientFor(rawPkg: String): TextToSpeech? = null
}

object EasyVoiceLogger {
    fun shape(text: CharSequence?): String = ""
    const val TAG = "t"
    val lines = ArrayList<String>()
    fun error(t: String, m: String) { lines.add(m) }
}

object ScanMemory {
    class SavedVoice(val name: String, val locale: java.util.Locale, val quality: Int,
                     val latency: Int, val needsNetwork: Boolean)
}

object LangStore {
    class Shown(val shown: String)
    fun languageNames(l: java.util.Locale) = Shown(l.isO3Language)
}

// THE MAIN LOOPER, with a clock the harness moves by hand: postDelayed is what
// the empty-list wait uses, and the harness has to be able to run it.
// THE CLOCK THE CODE UNDER TEST READS (2026-12-24). applyRead now measures how long a read took with
// android.os.SystemClock.elapsedRealtime(), which does not exist on the JVM; the harness drives time
// through its Handler, so the stand-in shares that clock. gen.py rewrites the call to this object.
object SystemClock { var now = 0L; fun uptimeMillis() = now; fun elapsedRealtime() = now }
// The per-engine bound the app reads from ScanYield; a value here, not the constant's home, because a JVM
// harness cannot compile the Android module.
object ScanYield { const val PER_ENGINE_BUDGET_MS = 2000L }

class Handler {
    private var seq = 0
    var now = 0L
    private class Task(val due: Long, val seq: Int, val r: Runnable)
    private val queue = ArrayList<Task>()
    fun post(r: Runnable) { queue.add(Task(now, seq++, r)) }
    fun postDelayed(r: Runnable, ms: Long) { queue.add(Task(now + ms, seq++, r)) }
    fun removeCallbacks(r: Runnable) { queue.removeAll { it.r === r } }
    fun runNext(): Boolean {
        val t = queue.minWithOrNull(compareBy({ it.due }, { it.seq })) ?: return false
        queue.remove(t); now = t.due; t.r.run(); return true
    }
}

// A fresh bind: what getVoices answers, and how many reads this client has had.
class EngineModel(val emptyReadsPerBind: Int, val mode: String = "empty") {
    var binds = 0
    var reads = 0
    companion object { val VOICES: Set<Voice> = setOf(Voice("en-us-x-sfg#female_1-local", java.util.Locale.US)) }
    fun newClient(): TextToSpeech {
        binds++
        var n = 0
        return TextToSpeech {
            reads++
            when (mode) {
                "null" -> null
                "unusable" -> setOf(Voice("", null))
                else -> if (n++ < emptyReadsPerBind) emptySet() else VOICES
            }
        }
    }
}

open class World(val model: EngineModel) {
    // `read` is how World reaches whichever applyRead was lifted into the subclass.
    var read: (Set<Voice>?) -> Unit = {}

    val pkg = "com.test.tts"
    val myIndex = 0
    val engines = listOf(EngineRow(pkg, "Test TTS"))
    class EngineRow(val pkg: String, val name: String)

    val cell = arrayOfNulls<TextToSpeech>(1)
    var liveClient: TextToSpeech? = null
    var handled = false
    var readStarted = false
    var finalized = false
    val EMPTY_VOICES_WAIT_MS = 250L
    val EMPTY_VOICES_ATTEMPTS = 8

    val mainHandler = Handler()
    object engineCalls { fun execute(r: Runnable) { r.run() } }
    object walk { fun step(block: () -> Unit) { block() } }

    val retried = HashSet<Int>()
    val failed = HashSet<Int>()
    val succeeded = HashSet<Int>()
    val readVoices = HashMap<String, ArrayList<ScanMemory.SavedVoice>>()
    val langs = HashSet<String>()
    val displayNames = HashMap<String, String>()
    val voiceEntries = ArrayList<String>()
    val rowByKey = HashMap<String, String>()
    var advanced = 0
    var binds = 0

    // THE UNAVAILABLE SET, MODELLED RATHER THAN STUBBED (2026-12-23). applyRead clears the engine it has just read
    // from the set of engines the platform will not connect to, and that line is the app's own, lifted. The set
    // and the counter exist here with the app's own shapes (a ConcurrentHashMap of package to the engine it bound
    // instead, and a version the screens observe) so the lifted line does what it does on the device; nothing in
    // this harness reads either, they only have to exist for the lifted code to compile and run.
    val unavailableEngines = java.util.concurrent.ConcurrentHashMap<String, String>()
    var unavailableVersion = 0
    fun bumpUnavailableVersion() { unavailableVersion++ }
    fun release() { cell[0]?.shutdown(); cell[0] = null }
    // THE LATCH AND THE TIMEOUT ARE THE APP'S OWN TEXT NOW (2026-12-29), lifted by gen.py: takeOver() from
    // EngineFinder.kt and the Runnable it arms with postDelayed. These are the fallbacks for the pinned ref, which
    // predates them - so the old side still compiles and the harness says which side it is running.
    // THE LATCH THE APP USES NOW (2026-12-29): EngineFinder.kt holds a CompletableDeferred and takeOver() is its
    // complete(Unit). The stand-in below has the same two members and the same rule - complete once, the first
    // caller wins - so the lifted takeOver() compiles and stays the app's text. What this proves is the PROTOCOL;
    // the library's own atomicity is the library's, and the app-side comment says so.
    class Answered {
        private val done = java.util.concurrent.atomic.AtomicBoolean(false)
        fun complete(u: Unit): Boolean = done.compareAndSet(false, true)
        val isCompleted: Boolean get() = done.get()
    }
    var answered = Answered()
    open fun takeOver(): Boolean = answered.complete(Unit)
    open fun runTimeout() {}
    var timeout: Runnable = Runnable { }   // replaced by arm(); takeOver() removes it either way
    var armedAt = 0L
    val boundMs = ScanYield.PER_ENGINE_BUDGET_MS
    // The app arms the timeout at the moment the attempt starts; the harness does the same and can then decide
    // whether the answer or the timeout gets there first.
    // The app arms the bound as a coroutine that takes the latch and then acts; this models that decision rule
    // (take it, then act) on the harness's clock, because a virtual clock cannot drive withTimeoutOrNull.
    fun arm() {
        armedAt = mainHandler.now
        timeout = Runnable { runTimeout() }
        mainHandler.postDelayed(timeout, boundMs)
    }
    fun fireTimeout() { while (mainHandler.runNext()) {} }
    fun scanNextEngine() { advanced++ }
    fun iso3Of(l: java.util.Locale): String = l.isO3Language
    fun mergeVoice(entries: MutableList<String>, rows: MutableMap<String, String>, pkg: String,
                   engineName: String, loc: java.util.Locale, code: String, voiceName: String) {
        entries.add(voiceName)
    }

    // A bind, its onInit SUCCESS and the read that follows: what the walk does for
    // every attempt, retries included.
    fun startEngine(suffix: String) {
        binds++
        cell[0] = model.newClient()
        handled = false
        answered = Answered()
        readStarted = false
        read(cell[0]?.voices)
    }

    fun run(): World { startEngine("(first)"); while (mainHandler.runNext()) {} ; return this }
    fun unread() = myIndex !in succeeded
    fun waitedMs() = mainHandler.now
}

class OldRead(model: EngineModel) : World(model) {
    init { read = { applyRead(it) } }
    // ---- lifted verbatim from <ref>:EngineFinder.kt ----
    LIFTED
}

class NewRead(model: EngineModel) : World(model) {
    init { read = { applyRead(it) } }
    // ---- lifted verbatim from the working tree:EngineFinder.kt ----
    LIFTED
}
