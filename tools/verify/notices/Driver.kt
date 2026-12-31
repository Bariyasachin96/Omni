// THE DOWNLOAD NOTICE (2026-12-30, 0164).
//
// Nothing in tools/verify executed VoiceDownloadNotice.kt or the code that drives it: the CI lane's read found zero
// occurrences of it or AnnouncementService in 368 files under tools/verify. What a person sees while a voice downloads -
// a notice that shows progress, says "preparing" before there is a number, and GOES AWAY when the download ends however
// it ends - had no check at all.
//
// WHAT IS LIFTED: syncNotices and showNotice, the app's own. WHAT IS STUBBED, and each stub is an input the driver sets:
// the flows and sets they read, VoiceDownloadNotice (a RECORDER - what Android does with a notification is the
// platform's), the ticker (a recorder), and Context.getString, which returns the app's own R id so the text asserted is
// the id the app asked for and not a string this harness wrote.
// THE APP'S Progress, FIELD FOR FIELD (2026-12-31): `system` went with the in-place fetch (d8ec678, "voice setup: one
// downloader - the phone's"), so this stand-in must not carry it either - a stand-in with a field the app deleted
// lets a case construct a state the app cannot be in, and then measure the app against it.
class Progress(val done: Long, val total: Long, val preparing: Boolean = false)
class CatalogueVoice(val key: String)
// THE APP'S OWN STRINGS, by id: getString returns the id it was asked for, so a check can say WHICH string the app
// asked for without this harness inventing text a person would read.
class Context {
    fun getString(id: Int): String = "R.string." + id
    fun getString(id: Int, vararg args: Any?): String = "R.string." + id
}

object R {
    object string {
        const val piper_preparing = 101
        const val voice_download_waiting = 102
        const val piper_downloading = 103
    }
}

// THE NOTICE ITSELF, as a recorder: what Android does with it is the platform's, what this asserts is WHAT THE APP ASKED FOR.
object VoiceDownloadNotice {
    val shown = ArrayList<Triple<String, Int?, String>>()   // key, percent, text
    val cancelled = ArrayList<String>()
    fun show(ctx: Context, key: String, label: String, percent: Int?, text: String) { shown.add(Triple(key, percent, text)) }
    fun cancel(ctx: Context, key: String) { cancelled.add(key) }
    fun cancelAll(ctx: Context) { }
}

// STAND-IN, NOT THE APP'S FILE (2026-12-30): the real InAppVoices.kt is NOT executed by this harness. This object is
// what this harness's lifted code calls, and it is here so that code compiles - what the harness asserts is what the
// app ASKED a notice to say, not how a voice label is built. tools/ci/standins.sh fails any harness that declares one
// of these without this line.
object InAppVoices { fun fullLabel(ctx: Context, v: CatalogueVoice): String = v.key }

class MutableStateFlow<T>(var value: T)
class StateFlow<T>(val value: T)

object Piper {
    val ctx = Context()
    val downloadsFlow = MutableStateFlow<Map<String, Progress>>(emptyMap())
    val noticeKeys = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())
    val noticeBytes = HashMap<String, Long>()
    val noticeLabels = HashMap<String, String>()
    val catalogFlow = MutableStateFlow<List<CatalogueVoice>?>(listOf(CatalogueVoice("en_US-amy")))
    var tickerStarts = 0; var tickerStops = 0
    fun startNoticeTicker() { tickerStarts++ }
    fun stopNoticeTicker() { tickerStops++ }
//PIP//
}

var bad = 0
var cases = 0
fun check(what: String, ok: Boolean) { if (!ok) { println("FAIL " + what); bad++ } }

fun reset() {
    Piper.downloadsFlow.value = emptyMap()
    Piper.noticeKeys.clear(); Piper.noticeBytes.clear(); Piper.noticeLabels.clear()
    Piper.tickerStarts = 0; Piper.tickerStops = 0
    VoiceDownloadNotice.shown.clear(); VoiceDownloadNotice.cancelled.clear()
}

fun main() {
    // ---- 1. a download with no number yet says it is waiting, and one that is preparing says so ----
    run {
        reset()
        Piper.syncNotices(Piper.ctx, mapOf("en_US-amy" to Progress(0, 0)))
        cases++
        check("a download with no number shows the waiting text",
            VoiceDownloadNotice.shown == listOf(Triple("en_US-amy", null, "R.string.102")))
        reset()
        Piper.syncNotices(Piper.ctx, mapOf("en_US-amy" to Progress(0, 100, preparing = true)))
        cases++
        check("a download that is preparing says so rather than showing 0%",
            VoiceDownloadNotice.shown == listOf(Triple("en_US-amy", null, "R.string.101")))
    }

    // ---- 2. progress is shown as a percentage, rounded the way the screen rounds it ----
    run {
        reset()
        Piper.syncNotices(Piper.ctx, mapOf("en_US-amy" to Progress(46, 100)))
        cases++
        val p = VoiceDownloadNotice.shown.singleOrNull()
        check("a download in flight shows a percentage", p?.second == 40)
        check("and the text is the app's own downloading string", p?.third?.startsWith("R.string.103") == true)
    }

    // ---- 3. WHEN THE DOWNLOAD ENDS, THE NOTICE GOES ----
    // This is the case every ending shares: success, a failed write, an error from the downloader, a cancellation all
    // take the key out of the map, and this function is the only thing that cancels the notice.
    run {
        reset()
        Piper.syncNotices(Piper.ctx, mapOf("en_US-amy" to Progress(46, 100)))
        check("the notice is up while the download runs", VoiceDownloadNotice.cancelled.isEmpty())
        Piper.syncNotices(Piper.ctx, emptyMap())
        cases++
        check("a download that ended leaves no notice behind", VoiceDownloadNotice.cancelled == listOf("en_US-amy"))
        check("and the key is forgotten, so the next download starts clean", Piper.noticeKeys.isEmpty())
        // a second call with the same empty map must not cancel again: one ending, one cancel
        Piper.syncNotices(Piper.ctx, emptyMap())
        cases++
        check("an ending is cancelled once, not on every pass", VoiceDownloadNotice.cancelled.size == 1)
    }

    // ---- 4. the ticker runs while a download is in flight, and stops when nothing is ----
    run {
        reset()
        Piper.syncNotices(Piper.ctx, mapOf("en_US-amy" to Progress(0, 100)))
        cases++
        check("a download in flight starts the ticker", Piper.tickerStarts == 1)
        Piper.syncNotices(Piper.ctx, emptyMap())
        cases++
        check("nothing in flight stops the ticker", Piper.tickerStops >= 1)
        // THE IN-PLACE CASE WENT WITH ITS SUBJECT (2026-12-31). It asserted that a download which is NOT the phone's
        // downloader leaves the ticker alone. d8ec678 removed the in-place fetch - "drop ours, keep the phone's
        // downloader" - so there is no such download any more, Progress has no `system` field, and syncNotices starts
        // the ticker for every download that is not preparing. A case kept here would have had to invent a state the
        // app cannot be in. Deleted rather than re-aimed: nothing is left of the distinction it was written against.
    }

    println("$cases cases: waiting, preparing, a percentage, an ending cancels, the ticker")
    println("HARNESS VERDICT: " + (if (bad == 0) "PASS" else "FAIL") + " notices cases=$cases wrong=$bad")
    kotlin.system.exitProcess(if (bad == 0) 0 else 1)
}
