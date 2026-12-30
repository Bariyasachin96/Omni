// THE MOBILE-DATA GATE, ASKED THE QUESTION A PERSON ASKS WITH A DOWNLOAD BUTTON (2026-12-30, 0160).
//
// PiperVoices.download() decides whether a tap costs data: over 5 MB, on a metered link, not asked before -> the app
// ASKS and downloads nothing; otherwise it starts. downloadAnyway() is the yes, dismissMetered() is the no. Nothing in
// tools/verify executes any of it: the androidTest asks on a device and asserts no outcome, and the gate has no
// harness at all, so a change that removed the ask, forgot the yes, or moved the 5 MB line by one byte is invisible.
//
// WHAT IS LIFTED (gen.py, from PiperVoices.kt): METERED_ASK_BYTES, meteredFlow, meteredWaiting, root, meteredAsked,
// bestEffort, markMeteredAsked, download, downloadAnyway, dismissMetered, hasInternet, and - since 2026-12-30, when the
// ask became a state of the download path and not only a dialog - downloadStatesFlow, downloadStates and
// DOWNLOAD_METERED_ASKED. The code under test is the app's own.
//
// WHAT IS AN INPUT, AND WHY IT IS NOT AN INVENTED VALUE:
//   * meteredNow() - the platform's own answer about the link (ConnectivityManager, NET_CAPABILITY_NOT_METERED).
//     It is an input here, exactly as the enabled set is an input in tools/verify/route.
//   * start(ctx, voice) - the transport. What start() does is piperfiles' and voicelist's subject; here it is a
//     RECORDER, and what is asserted is whether it was reached and after which answer.
//   * Voice(key, downloadSize) - the gate reads two things off a voice, its key and its size. The size is an input the
//     way a voice list is an input; what a real downloadSize is made of is voicecatalogue's and voicelist's subject.
//   * MutableStateFlow/StateFlow - the type the ask and the download's state travel on, so the screen and every other
//     observer can read them. The lines below are that observation channel and nothing else: no decision is taken by
//     them.
//   * the marker file is REAL: root() is lifted and the driver gives it a fresh temporary directory, so "asked once"
//     is proved by a file that exists or does not, not by a flag the harness keeps.

// ---- the observation channel the ask travels on ----
// ---- the record a download's state travels on, and the ask's channel ----
// The app's own type, narrowed to what this file uses: value, update and asStateFlow. update is the atomic write the app
// makes; one thread here, so the CAS loop it exists for is not modelled.
class MutableStateFlow<T>(var value: T) {
    fun update(f: (T) -> T) { value = f(value) }
}
class StateFlow<T>(private val src: MutableStateFlow<T>) { val value: T get() = src.value }
fun <T> MutableStateFlow<T>.asStateFlow(): StateFlow<T> = StateFlow(this)

class Context(val filesDir: java.io.File) { val applicationContext: Context get() = this }

class Voice(val key: String, val downloadSize: Long)

object Piper {
    // THE LINK, as the platform answers it: true = metered (mobile data), false = not metered.
    var meteredAnswer = false
    // WHAT START WAS ASKED TO DO, in order: one entry per download that actually began.
    val started = ArrayList<String>()
    fun meteredNow(ctx: Context): Boolean = meteredAnswer
    fun start(ctx: Context, voice: Voice) { started.add(voice.key) }
    // A CASE STARTS FROM A FRESH PROCESS (2026-12-30). downloadStates is memory only - a new process begins with an
    // empty one - so every tap below begins from an empty record rather than the previous case's. This is the harness
    // clearing app state between cases; it is not a behaviour the app has, and the app has no public way to clear it.
    fun resetRecord() { downloadStatesFlow.value = emptyMap() }
//PIP//
}

const val MB = 1024L * 1024L
var bad = 0
var cases = 0
var asked = 0
var startedWithoutAsk = 0
fun check(what: String, ok: Boolean) { if (!ok) { println("FAIL " + what); bad++ } }

fun markerFile(dir: java.io.File) = java.io.File(java.io.File(dir, "piper"), "metered-asked")

fun main() {
    val sizes = listOf(Pair("5MB-1", 5 * MB - 1), Pair("5MB exactly", 5 * MB), Pair("5MB+1", 5 * MB + 1), Pair("60MB", 60 * MB))
    for ((sizeName, size) in sizes) for (metered in listOf(true, false)) for (marker in listOf(false, true)) {
        val label = "size=$sizeName metered=$metered marker=$marker"
        // ---- A TAP ----
        run {
            val dir = java.nio.file.Files.createTempDirectory("dg").toFile()
            if (marker) { markerFile(dir).parentFile.mkdirs(); markerFile(dir).writeText("") }
            val ctx = Context(dir)
            Piper.meteredAnswer = metered
            Piper.started.clear()
            // THE ASK IS ONE PIECE OF APP STATE, SHARED BY EVERY CASE (2026-12-30, 0160). The first version of this
            // driver left it set between cases, so a case that should not ask inherited the previous case's question
            // and failed for the wrong reason. Clearing it through the app's own dismissMetered() is the no path, and
            // it is the only public way to clear it - which is itself worth knowing.
            Piper.dismissMetered()
            Piper.resetRecord()
            val v = Voice("en_US-amy", size)
            Piper.download(ctx, v)
            cases++
            // THE ASK IS EXACTLY: over 5 MB, on a metered link, not asked before. At exactly 5 MB there is no ask.
            val wantAsk = size > 5 * MB && metered && !marker
            if (wantAsk) {
                asked++
                check("$label: the ask was raised", Piper.meteredWaiting.value != null)
                check("$label: nothing was downloaded before the answer", Piper.started.isEmpty())
                // THE SIZE THAT WOULD HAVE GONE OUT is the voice the question is about, not some other one.
                check("$label: the question is about this voice and this size",
                    Piper.meteredWaiting.value?.key == "en_US-amy" && Piper.meteredWaiting.value?.downloadSize == size)
                check("$label: no marker was written by asking", !markerFile(dir).isFile)
                // ---- AN OBSERVER THAT IS NOT THE PIPERVOICES SCREEN (2026-12-30) ----
                // The screen reads meteredWaiting. Everything else in the app reads downloadStates, and there a voice
                // waiting for an answer and a voice nobody had started recorded the same thing: nothing. That is the
                // red the CI lane hit on 29 Dec ("timed out waiting for the voice download (no state recorded)"),
                // and this is the question its timeout could not ask until the record carried the ask.
                check("$label: the record says the ask is pending, to an observer that is not the screen",
                    Piper.downloadStates.value[v.key] == Piper.DOWNLOAD_METERED_ASKED)
            } else {
                check("$label: no question, so the download started", Piper.started == listOf("en_US-amy"))
                check("$label: nothing is waiting for an answer", Piper.meteredWaiting.value == null)
                // AND NOTHING IS RECORDED AS ASKING: the state is written only where the question is actually raised.
                check("$label: a tap that did not ask is not recorded as an ask",
                    Piper.downloadStates.value[v.key] != Piper.DOWNLOAD_METERED_ASKED)
                startedWithoutAsk++
            }

            // ---- THE YES, where there was a question ----
            if (wantAsk) {
                Piper.downloadAnyway(ctx)
                cases++
                check("$label/yes: the download started", Piper.started == listOf("en_US-amy"))
                check("$label/yes: the question was cleared", Piper.meteredWaiting.value == null)
                check("$label/yes: the yes was remembered on disk", markerFile(dir).isFile)
                // WHAT THE YES LEAVES ON THE RECORD is start()'s first write (STARTING), which this harness does not
                // lift - start() here is the recorder. The other half, that no answer leaves the record claiming a
                // question is still pending, is proved on the no path below, where the app's own dismissMetered() is
                // what takes it back.
                // A YES IS NOT ASKED TWICE: the next tap starts immediately.
                Piper.download(ctx, v)
                cases++
                check("$label/yes: the next tap did not ask again", Piper.meteredWaiting.value == null)
                check("$label/yes: the next tap started", Piper.started.size == 2)
            }

            // ---- THE NO, on a fresh tap ----
            if (wantAsk) {
                val dir2 = java.nio.file.Files.createTempDirectory("dg").toFile()
                val ctx2 = Context(dir2)
                Piper.meteredAnswer = metered
                Piper.started.clear()
                Piper.dismissMetered()
                Piper.resetRecord()
                Piper.download(ctx2, v)
                cases++
                // THE SAME OBSERVER, ON A FRESH TAP AND A FRESH DIRECTORY: the ask is recorded again, so what the
                // no path below clears is this case's record and not a leftover.
                check("$label/no: the fresh tap records the ask",
                    Piper.downloadStates.value[v.key] == Piper.DOWNLOAD_METERED_ASKED)
                Piper.dismissMetered()
                cases++
                check("$label/no: nothing was downloaded", Piper.started.isEmpty())
                check("$label/no: the question was cleared", Piper.meteredWaiting.value == null)
                // A NO ENDS THE WAIT, SO THE RECORD MUST NOT GO ON SAYING ONE IS PENDING: an observer that reads it
                // after the person declined would otherwise be told a question is waiting for an answer nobody is
                // going to give.
                check("$label/no: the record stops saying a question is pending",
                    Piper.downloadStates.value[v.key] != Piper.DOWNLOAD_METERED_ASKED)
                check("$label/no: a no sets nothing, so the marker is still absent", !markerFile(dir2).isFile)
                // AND THE NEXT TAP ASKS AGAIN: a no used nothing, so there is nothing to remember.
                Piper.download(ctx2, v)
                cases++
                check("$label/no: the next tap asks again", Piper.meteredWaiting.value != null)
                check("$label/no: the next tap downloaded nothing", Piper.started.isEmpty())
                check("$label/no: the next tap records the ask again",
                    Piper.downloadStates.value[v.key] == Piper.DOWNLOAD_METERED_ASKED)
            }
        }
    }
    // ---- WHETHER THE PHONE IS ACTUALLY ONLINE (2026-12-30, 0160) ----
    // hasInternet is the app's own answer, and the platform gives it two facts: the network says it has internet, and
    // it says its traffic is validated. A Wi-Fi with no route, or a captive portal's sign-in page, is the second
    // without the first - and a download started there fails after the connect timeout, which is the wait a blind
    // user is made to sit through before being told to check the connection.
    var onlineCases = 0
    for (internet in listOf(true, false)) for (validated in listOf(true, false)) {
        onlineCases++
        val want = internet && validated
        check("online(internet=$internet validated=$validated) is $want", Piper.hasInternet(internet, validated) == want)
    }
    if (onlineCases != 4) { println("FAIL the online sweep did not cover the four answers"); bad++ }

    // A SWEEP THAT NEVER RAISED THE ASK, OR NEVER TOOK THE OTHER BRANCH, PROVES NOTHING.
    if (asked == 0) { println("FAIL the sweep never raised the ask"); bad++ }
    if (startedWithoutAsk == 0) { println("FAIL the sweep never took the branch that starts without asking"); bad++ }
    println("$cases cases, $asked taps that must ask, $startedWithoutAsk taps that must not")
    println("HARNESS VERDICT: " + (if (bad == 0) "PASS" else "FAIL") +
            " downloadgate cases=$cases asked=$asked direct=$startedWithoutAsk online=$onlineCases wrong=$bad")
    kotlin.system.exitProcess(if (bad == 0) 0 else 1)
}
