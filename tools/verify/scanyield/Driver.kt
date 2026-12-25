// See run.sh. Appended to the REAL ScanYield.kt (package line stripped).
object EasyVoiceLogger { const val TAG = "t"; fun error(t: String, m: String) {}; fun shape(text: CharSequence?): String = "" }

class Ev(val t: Long, val seq: Long, val run: () -> Unit)
class Clock {
    var now = 0L; var seq = 0L
    val q = java.util.PriorityQueue<Ev>(compareBy<Ev>({ it.t }, { it.seq }))
    fun at(t: Long, r: () -> Unit) { q.add(Ev(t, seq++, r)) }
    fun loop(limit: Int = 100000) { var n = 0; while (q.isNotEmpty() && n++ < limit) { val e = q.poll(); now = e.t; e.run() } }
}

fun main(args: Array<String>) {
    val n = args.getOrNull(0)?.toInt() ?: 100000
    var readsDuringSpeech = 0; var notFinished = 0; var watchdogWrong = 0; var watchdogMissed = 0; var watchdogAtBudget = 0
    var parkedSteps = 0; var scans = 0; var emptyScans = 0; var emptyScanParked = 0
    var speechMs = 0L; var pastBudget = 0
    var cutWithinBound = 0
    for (seed in 1..n) {
        val r = java.util.Random(seed.toLong())
        val c = Clock()
        // speech: utterances, back to back or with gaps
        var speaking = false
        ScanYield.speechInFlight = { speaking }
        val nUtt = r.nextInt(12)
        var t = r.nextInt(500).toLong()
        val utts = ArrayList<Pair<Long, Long>>()
        repeat(nUtt) {
            val dur = 50L + r.nextInt(if (r.nextInt(5) == 0) 120000 else 4000)
            utts.add(Pair(t, t + dur)); t += dur + listOf(0L, 1L, 30L, 400L, 5000L)[r.nextInt(5)]
        }
        for ((s, e) in utts) {
            c.at(s) { speaking = true }
            c.at(e) { speaking = false; if (ScanYield.hasParked()) c.at(c.now + 1) { ScanYield.speechEnded() } }
        }
        // one scan (since 2026-11-19 there is only one): it yields to speech only
        // while memory holds a scan result -- from the start (the saved scan was
        // restored, or one was applied), from some moment of the walk (the saved
        // scan is restored while it runs), or never (a first run: the scanning
        // page and the voices set from memory wait for this very scan)
        val memoryFrom = when (r.nextInt(4)) { 0 -> -1L; 1 -> r.nextInt(8000).toLong(); else -> 0L }
        var memory = memoryFrom == 0L
        if (memoryFrom > 0) c.at(memoryFrom) { memory = true }
        // UP TO NINE ENGINES (J-23): seven at the per-engine bound is 210 s, which
        // is past the 180 s the budget used to be -- the case that made the
        // watchdog cut a walk that was working.
        val engines = 1 + r.nextInt(9)
        // each engine read takes this long; a stuck one takes forever (30 s per-engine timeout cuts it).
        // ONE WALK IN TEN IS SLOW BUT LEGITIMATE (J-23): every engine takes its
        // whole per-engine bound and answers. Seven of those is 210 s, which is
        // what a 180 s budget cut in the middle of -- the reported symptom.
        val slowWalk = r.nextInt(10) == 0
        val reads = (0 until engines).map {
            if (slowWalk) 30000L
            else when (r.nextInt(15)) { 0 -> 30000L; 1 -> 100000L; else -> 5L + r.nextInt(400) }
        }
        val budget = ScanYield.budgetFor(engines)
        var watchdogAt = -1L; var watchdogToken = 0
        var finished = false; var firedWatchdog = false
        var walkTime = 0L
        val parkedBefore = parkedSteps
        var emptyParked = false
        lateinit var walk: ScanYield
        walk = ScanYield({ memory }, { budget }, { c.now },
            { ms -> val tok = ++watchdogToken; watchdogAt = c.now + ms; c.at(c.now + ms) { if (tok == watchdogToken && !finished) { firedWatchdog = true; finished = true; walk.finish() } } },
            { watchdogToken++; watchdogAt = -1L })
        scans++
        var index = 0
        lateinit var readEngine: () -> Unit
        readEngine = {
            if (memory && speaking) readsDuringSpeech++
            val i = index; val d = reads[i]
            val start = c.now
            walkTime += d
            c.at(start + d) {
                if (!finished) {
                    index++
                    if (index >= engines) { finished = true; walk.finish() }
                    else {
                        walk.step { if (!finished) readEngine() }
                        if (memoryFrom < 0 && ScanYield.hasParked()) emptyParked = true
                    }
                }
            }
        }
        c.at(r.nextInt(300).toLong()) {
            walk.start()
            val before = ScanYield.hasParked()
            walk.step { if (!finished) readEngine() }
            if (!before && ScanYield.hasParked()) parkedSteps++
        }
        c.loop()
        speechMs += utts.sumOf { it.second - it.first }
        if (!finished) notFinished++
        if (memoryFrom < 0) { emptyScans++; if (parkedSteps > parkedBefore || emptyParked) emptyScanParked++ }
        // AT THE BUDGET IS NOT INSIDE IT (2026-12-24). The walk used its whole budget, so the watchdog firing
        // there is the watchdog working. `<=` counted that as an early cut: seeds 59255, 67944 and 71171 reach
        // walking time exactly == budget (the budget is a multiple of the read durations) and were reported as
        // "fired inside the budget". A fire at the budget is counted apart and printed, so the case stays
        // visible; cutWithinBound still fails a fire whose every read was inside the per-engine bound.
        if (firedWatchdog && walkTime == budget) watchdogAtBudget++
        if (firedWatchdog && walkTime < budget) watchdogWrong++
        // A walk whose every read finished inside the per-engine bound was never
        // stuck, so the watchdog must not have ended it (J-23).
        if (firedWatchdog && reads.all { it <= ScanYield.PER_ENGINE_BUDGET_MS }) cutWithinBound++
        if (walkTime > budget + 1000) pastBudget++
        if (!firedWatchdog && walkTime > budget + 1000) watchdogMissed++
        ScanYield.speechInFlight = { false }; ScanYield.speechEnded()
    }
    println("$scans scans, $speechMs ms of speech")
    println("  engine reads started while an utterance was in flight (background scans): $readsDuringSpeech")
    println("  scans that never finished: $notFinished; scans with nothing in memory that waited for speech: $emptyScanParked of $emptyScans")
    println("  watchdog fired with walking time inside the budget: $watchdogWrong; not fired past it: $watchdogMissed (of $pastBudget walks past it)")
    println("  steps parked for speech: $parkedSteps")
    println("  walks cut by the watchdog although every read was inside the per-engine bound: $cutWithinBound")
    println("  walks cut at exactly the budget (their whole budget used, so the cut is correct): $watchdogAtBudget")
    val ok = readsDuringSpeech == 0 && notFinished == 0 && emptyScanParked == 0 && emptyScans > 0 && parkedSteps > 0 && watchdogWrong == 0 && watchdogMissed == 0 && cutWithinBound == 0
    println(if (ok) "PASS" else "FAIL")
    if (!ok) kotlin.system.exitProcess(1)
}
