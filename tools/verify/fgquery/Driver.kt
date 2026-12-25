// The per-app voice's foreground-app lookup, old against new. The two objects
// below hold the REAL functions of two versions of EasyVoiceTtsService.kt
// (gen.py); the fake below them is a UsageStatsManager whose events reach its
// store late, as AOSP's UsageStatsService stores them from its handler with the
// time they happened.
typealias Context = Any
fun <T> Any.getSystemService(): T? = null

// The lifted function logs its own cost (J-24's diagnostic); the harness needs the
// logger's shape, and nothing else of it.
object EasyVoiceLogger {
    fun shape(text: CharSequence?): String = ""
    const val TAG = "t"
    inline fun debug(tag: String, msg: () -> String) { }
    // THE FOREGROUND READ LOGS AT INFO NOW (2026-12-23), because debug never reaches logcat and
    // the owner's phone log has to show the number. The harness copies that line, so its stub
    // needs the method the line calls - without it the copy does not compile, which is how this
    // harness went red: "unresolved reference 'info'".
    fun info(tag: String, msg: String) { }
}
object Fake {
    var uptime = 0L
    var wall = 0L
    var sdk = 34
    var usm: FUsm? = null
}
class FEvent {
    var eventType = 0
    var packageName: String? = null
    companion object { const val ACTIVITY_RESUMED = 1; const val ACTIVITY_PAUSED = 2; const val OTHER = 7 }
}
class FEvents(private val list: List<Ev>) {
    private var i = 0
    fun hasNextEvent() = i < list.size
    fun getNextEvent(e: FEvent) { e.eventType = list[i].type; e.packageName = list[i].pkg; i++ }
}
class FQuery(val begin: Long, val end: Long, val types: IntArray?) {
    class Builder(private val b: Long, private val e: Long) {
        private var types: IntArray? = null
        fun setEventTypes(vararg t: Int): Builder { types = t; return this }
        fun build() = FQuery(b, e, types)
    }
}
class FStats(val packageName: String, val lastTimeUsed: Long)
class Ev(val time: Long, val type: Int, val pkg: String, val storedAt: Long)
// filterMode (Android 15's filtered query, 2026-11-19): 0 it works, as AOSP's
// does; 1 a build where it answers nothing at all; 2 one where it throws now
// and then. The new code trusts an empty filtered answer only once the filtered
// query has found a resume on that phone, and never when it threw.
class FUsm(private val events: List<Ev>, private val filterMode: Int = 0, seed: Long = 0L) {
    private val throwRnd = java.util.Random(seed)
    var eventsSent = 0L        // events marshalled to the caller (the binder cost)
    var eventQueries = 0
    var statsQueries = 0
    private fun visible(b: Long, e: Long, types: IntArray?): List<Ev> =
        events.filter { it.storedAt <= Fake.wall && it.time >= b && it.time < e && (types == null || it.type in types) }
    fun queryEvents(b: Long, e: Long): FEvents { eventQueries++; val l = visible(b, e, null); eventsSent += l.size; return FEvents(l) }
    fun queryEvents(q: FQuery): FEvents {
        eventQueries++
        if (filterMode == 1) return FEvents(emptyList())
        if (filterMode == 2 && throwRnd.nextInt(10) < 3) throw IllegalStateException("filtered query failed")
        val l = visible(q.begin, q.end, q.types); eventsSent += l.size; return FEvents(l)
    }
    fun queryUsageStats(interval: Int, b: Long, e: Long): List<FStats> {
        statsQueries++
        val last = HashMap<String, Long>()
        for (ev in visible(b, e, null)) if (ev.type != FEvent.OTHER) last[ev.pkg] = maxOf(last[ev.pkg] ?: 0L, ev.time)
        eventsSent += last.size
        return last.map { FStats(it.key, it.value) }
    }
}

object OldFg {
//OLD//
}
object NewFg {
//NEW//
}

fun main(args: Array<String>) {
    val histories = if (args.isNotEmpty()) args[0].toInt() else 20000
    val rnd = java.util.Random(20261111)
    val apps = listOf("com.whatsapp", "org.telegram", "com.android.chrome", "com.google.android.gm", "com.android.settings")
    var queries = 0L; var cached = 0L
    var fromEventSame = 0L; var fromEventDiffer = 0L
    var fallbackOldRight = 0L; var fallbackNewRight = 0L; var fallbackCases = 0L
    var oldSent = 0L; var newSent = 0L; var oldStats = 0; var newStats = 0
    var newRight = 0L; var newWrong = 0L; var newExamples = 0
    var oldDiffers = 0L
    var oldEventQueries = 0L; var newEventQueries = 0L
    var examples = 0
    for (h in 0 until histories) {
        val sdk = if (h % 2 == 0) 34 else 35
        // on Android 15: mostly a build whose filtered query works, some where it
        // answers nothing, some where it throws now and then
        val filterMode = if (sdk < 35) 0 else when (h % 10) { 1, 3 -> 1; 5 -> 2; else -> 0 }
        // A day of switching between apps: resumes, their pauses, and other
        // events (interactions, notifications) of every app in between.
        val evs = ArrayList<Ev>()
        var t = 1_000_000_000_000L + rnd.nextInt(1_000_000)
        var front = apps[rnd.nextInt(apps.size)]
        val resumes = ArrayList<Pair<Long, String>>()
        // Each resume with the moment the store received it: the best answer any
        // reader could give at time w is the latest resume that has BOTH happened
        // and been stored by then (J-24).
        val resumesStored = ArrayList<Triple<Long, String, Long>>()
        fun delay(): Long = when (rnd.nextInt(20)) { 0 -> 1000L + rnd.nextInt(3000); else -> rnd.nextInt(300).toLong() }
        val startT = t
        run { val rs = t + delay(); evs.add(Ev(t, FEvent.ACTIVITY_RESUMED, front, rs)); resumes.add(t to front); resumesStored.add(Triple(t, front, rs)) }
        repeat(40) {
            // stay in this app for a while: seconds, minutes, sometimes long
            val stay = when (rnd.nextInt(10)) { 0 -> 15L * 60_000 + rnd.nextInt(30 * 60_000); 1, 2 -> 60_000L + rnd.nextInt(5 * 60_000); else -> 2_000L + rnd.nextInt(60_000) }
            val until = t + stay
            var x = t
            while (true) {
                x += 300L + rnd.nextInt(8_000)
                if (x >= until) break
                evs.add(Ev(x, FEvent.OTHER, apps[rnd.nextInt(apps.size)], x + delay()))
            }
            t = until
            val next = apps[rnd.nextInt(apps.size)]
            if (next != front) {
                evs.add(Ev(t, FEvent.ACTIVITY_PAUSED, front, t + delay()))
                front = next
                run { val rs = t + 5 + delay(); evs.add(Ev(t + 5, FEvent.ACTIVITY_RESUMED, front, rs)); resumes.add((t + 5) to front); resumesStored.add(Triple(t + 5, front, rs)) }
            }
        }
        evs.sortBy { it.time }
        fun truthAt(w: Long): String? { var a: String? = null; for (r in resumes) if (r.first <= w) a = r.second; return a }
        fun visibleTruthAt(w: Long): String? { var a: String? = null; for (r in resumesStored) if (r.first <= w && r.third <= w) a = r.second; return a }
        // Both versions start fresh and are asked at the same moments.
        for (side in 0..1) {
            if (side == 0) OldFg.resetFields() else NewFg.resetFields()
        }
        val usmOld = FUsm(evs, filterMode, h.toLong()); val usmNew = FUsm(evs, filterMode, h.toLong())
        var w = startT + 500
        val endT = t
        val uptime0 = 50_000L
        while (w < endT) {
            Fake.wall = w; Fake.uptime = uptime0 + (w - startT); Fake.sdk = sdk
            Fake.usm = usmOld
            val wasCachedOld = OldFg.fgPkgCache != null && Fake.uptime - OldFg.fgPkgCacheAt < 800
            val a = OldFg.foregroundAppPackage(Any())
            Fake.usm = usmNew
            val b = NewFg.foregroundAppPackage(Any())
            queries++
            // WHAT EACH SIDE IS JUDGED ON (J-24, 2026-12-23; owner: "make it
            // correct even if slower"). On Android 15 with a filtered query that
            // works, the new code asks a fixed window every time, so it is judged
            // against the best answer the store allows: the latest resume that has
            // both happened and been stored by now. Everywhere else it must be
            // exactly the old answer, because nothing there changed.
            // WHAT THE NEW CODE IS JUDGED ON (J-24, 2026-12-23; owner: "timing
            // only adds delay, I want no delay and the work correct"). It keeps no
            // timer and no cache, so its answer must be the best answer the store
            // allows at that moment: the latest resume that has both happened and
            // been stored by then. Every level, every history, every lookup.
            val visible = visibleTruthAt(w)
            if (b == visible) newRight++ else {
                newWrong++
                if (newExamples < 5) { newExamples++; println("WRONG: sdk $sdk filterMode $filterMode at +${w - startT} ms new=$b best=$visible old=$a") }
            }
            if (a != b) oldDiffers++
            if (wasCachedOld) cached++
            else {
                // what the old ten-minute event window sees now: its answer came
                // from an event when this is not null
                var lastVisible: String? = null
                for (ev in evs) if (ev.storedAt <= w && ev.time >= w - 600_000 && ev.time < w && ev.type == FEvent.ACTIVITY_RESUMED) lastVisible = ev.pkg
                if (lastVisible != null) {
                    if (a == b) fromEventSame++ else {
                        fromEventDiffer++
                        if (examples < 5) { examples++; println("DIFFER: sdk $sdk, at +${w - startT} ms old=$a new=$b truth=${truthAt(w)}") }
                    }
                } else {
                    fallbackCases++
                    val truth = truthAt(w)
                    if (a == truth) fallbackOldRight++
                    if (b == truth) fallbackNewRight++
                }
            }
            // the reader's next utterance: mostly a swipe or two later
            w += when (rnd.nextInt(12)) { 0 -> 60_000L + rnd.nextInt(10 * 60_000); 1 -> 5_000L + rnd.nextInt(30_000); else -> 200L + rnd.nextInt(2_500) }
        }
        oldSent += usmOld.eventsSent; newSent += usmNew.eventsSent; oldStats += usmOld.statsQueries; newStats += usmNew.statsQueries
        oldEventQueries += usmOld.eventQueries; newEventQueries += usmNew.eventQueries
    }
    println("$histories histories, $queries lookups ($cached answered from the 800 ms cache, the same in both)")
    println("  old answer from an event (a resume in the last ten minutes): new the same $fromEventSame, different $fromEventDiffer")
    println("  old fell back to the most recently used app ($fallbackCases): right old $fallbackOldRight, new $fallbackNewRight")
    println("  events sent to us: old $oldSent, new $newSent; usage-stats queries: old $oldStats, new $newStats")
    println("  event queries (binder calls before the first word): old $oldEventQueries, new $newEventQueries")
    println("  the new answer against the best the store allows: right $newRight, wrong $newWrong")
    println("  where it differs from the old cached answer: $oldDiffers lookups")
    // THE CRITERIA (J-24, reopened 2026-12-23 on the owner's instruction: correct
    // even if slower). On Android 15 the answer must be the best the store allows,
    // every time; everywhere else it must be the old answer exactly. The cost is
    // printed above and is not a failure: on 15 the new code asks one filtered
    // query per utterance instead of reusing an 800 ms answer.
    // Correctness only: the cost is printed above and is the trade the owner chose
    // (one full-history read per utterance below Android 15, one filtered read on
    // 15 and above) - it is not a failure.
    if (newWrong > 0L) { println("FAIL"); kotlin.system.exitProcess(1) }
    println("ALL PASS")
}
