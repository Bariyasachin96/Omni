import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.io.File
// THE SCREENS DO NOT WAIT FOR THE DISK (owner, 2026-11-20): persistAll -- every
// leave of four screens and every Previous/Next on Voice setup -- is queued
// (writeLater) where it was waited for (write). What keeps that safe is the
// queue's order: one write at a time, first in first out, so a WAITING write
// made after any number of queued ones returns only when all of them have
// landed (ensureList's flush before it reads the stored copy relies on this).
// LangStore's own write and writeLater, against the real DataStore 1.3.0:
//   * after every waiting write, every queued write before it is in the file;
//   * the main thread's cost of a save: waited for vs queued.
class Context
object EasyVoiceLogger { const val TAG = "t"; fun error(t: String, m: String) { }; fun shape(text: CharSequence?): String = "" }
lateinit var store: DataStore<Preferences>
val Context.settingsStore: DataStore<Preferences> get() = store
val Context.applicationContext: Context get() = this
object LangStore {
    var readFailed = false
    // THE APP'S SIGNATURE, AS THE APP HAS IT (2026-12-24). refusedAfterFailedRead takes the Context it uses to
    // announce a refusal, and this stub still answered the no-argument form, so lifting write/writeLater - which
    // now pass ctx - failed with "too many arguments". The refusal decision itself is settingsread's subject, not
    // this harness's: here it answers false, and the parameter is present so the lift type-checks against the
    // app's real shape instead of the shape the stub wished for.
    fun refusedAfterFailedRead(ctx: Context?) = false
//@@LIFTED@@
}
fun main() {
    val dir = File(System.getProperty("java.io.tmpdir"), "ev-writequeue").apply { deleteRecursively(); mkdirs() }
    val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    store = PreferenceDataStoreFactory.create(scope = scope, produceFile = { File(dir, "s.preferences_pb") })
    val ctx = Context()
    val rnd = java.util.Random(5)
    var checks = 0; var missing = 0
    repeat(400) { round ->
        val queued = LinkedHashMap<String, Int>()
        repeat(1 + rnd.nextInt(12)) { i ->
            val key = "k" + rnd.nextInt(40); val v = round * 100 + i
            queued[key] = v
            LangStore.writeLater(ctx) { it[intPreferencesKey(key)] = v }
        }
        LangStore.write(ctx) { it[intPreferencesKey("marker")] = round }
        val now = runBlocking { store.data.first() }
        for ((k, v) in queued) { checks++; if (now[intPreferencesKey(k)] != v) missing++ }
    }
    // the main thread's cost of one save the size of persistAll's (~1,000 keys)
    fun big(p: MutablePreferences, salt: Int) { for (i in 0 until 1000) p[intPreferencesKey("b$i")] = i + salt }
    repeat(30) { LangStore.write(ctx) { big(it, it.hashCode()) } }
    val waited = LongArray(100); val queuedT = LongArray(100)
    for (i in 0 until 100) { val t0 = System.nanoTime(); LangStore.write(ctx) { big(it, i) }; waited[i] = System.nanoTime() - t0 }
    for (i in 0 until 100) { val t0 = System.nanoTime(); LangStore.writeLater(ctx) { big(it, 1000 + i) }; queuedT[i] = System.nanoTime() - t0 }
    LangStore.write(ctx) { }
    waited.sort(); queuedT.sort()
    println(String.format("writequeue: %d queued writes checked after a waiting write, %d not landed", checks, missing))
    println(String.format("  main thread per save (1,000 keys, one changed): waited median %.2f ms, queued median %.3f ms", waited[50] / 1e6, queuedT[50] / 1e6))
    println(if (missing == 0) "IN ORDER" else "OUT OF ORDER")
    scope.cancel()
    // WHAT WAS CHECKED, IN FIGURES, AS THE LAST LINE (2026-12-25). The run ended on the word IN ORDER or OUT OF ORDER, with the
    // counts two lines above it, so a red run's annotation carried a word and no figure. `checks` is coverage - a fall means
    // fewer queued writes were checked - and `missing` is quality, red at any number. The main-thread cost stays above: it is
    // information, not a pass mark.
    println("HARNESS VERDICT: " + (if (missing == 0) "PASS" else "FAIL") + " writequeue checks=$checks missing=$missing")
    if (missing != 0) System.exit(1)
}
