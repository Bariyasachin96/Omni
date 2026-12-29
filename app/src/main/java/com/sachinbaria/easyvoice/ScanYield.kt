package com.sachinbaria.easyvoice

// ==========================================================================
//  A BACKGROUND SCAN READS AN ENGINE ONLY WHILE NOTHING IS BEING SPOKEN
//  (owner, 2026-10-07: "logically ... performance bahut hi fast").
//
//  The scan asks every engine for its whole voice set - the most expensive call
//  an engine answers - and after a cold start that landed while the reader's
//  first utterances were being synthesised by the same engines. Speech is what
//  the user waits for; the scan is bookkeeping nobody waits for. So the walk
//  takes its next engine only when no utterance is in flight, and a parked step
//  is run by the event that frees the engines - an utterance ending. NO CLOCK
//  DECIDES ANYTHING HERE, and the 180 s watchdog counts walking time only.
//  Since 2026-11-19 there is ONE scan, and yieldToSpeech is a QUESTION asked at
//  every step: it yields only while memory already holds a scan result (a first
//  run's page and voices are waiting for exactly this scan), and the answer only
//  goes "no" -> "yes", so a parked step is never called back. The overlap left is
//  one engine read already in flight.
//  Pure Kotlin on purpose: tools/verify/scanyield/run.sh compiles this file
//  against a virtual clock. The account: CODE_NOTES, "a scan waits for silence".
// ==========================================================================
class ScanYield(
    private val yieldToSpeech: () -> Boolean,
    // THE BUDGET IS ASKED FOR WHEN THE WALK STARTS, not fixed when this object is
    // made (J-23, 2026-12-23): the engine list is filled after this constructor
    // runs, and the budget is derived from how many engines there are.
    private val budgetMs: () -> Long,
    private val now: () -> Long,
    private val armWatchdog: (Long) -> Unit,
    private val disarmWatchdog: () -> Unit,
) {
    private var walkedMs = 0L
    private var walkingSince = -1L
    private var done = false
    private var budget = -1L

    // Asked once per walk, and only when a walk needs it: the engine list is
    // complete by then.
    private fun budgetNow(): Long {
        if (budget < 0L) budget = budgetMs().coerceAtLeast(0L)
        return budget
    }

    /** The walk starts: the watchdog gets the whole budget. */
    fun start() {
        walkingSince = now()
        armWatchdog(budgetNow())
    }

    /** The walk is over (finalized, or a newer scan took over). */
    fun finish() {
        done = true
        disarmWatchdog()
        synchronized(parked) { parked.remove(this) }
    }

    /** Runs the walk's next step now, or parks it until speech ends. */
    fun step(run: () -> Unit) {
        if (done) return
        if (yieldToSpeech() && speechInFlight()) {
            if (walkingSince >= 0) { walkedMs += now() - walkingSince; walkingSince = -1L }
            disarmWatchdog()
            synchronized(parked) { parked[this] = run }
            return
        }
        if (walkingSince < 0) {
            walkingSince = now()
            armWatchdog(maxOf(0L, budgetNow() - walkedMs))
        }
        run()
    }

    companion object {
        // THE WALK'S BUDGET IS DERIVED, NOT CHOSEN (J-23, 2026-12-23). It used to
        // be 180 s, a number picked once, and it is smaller than a legitimate walk
        // can be: every engine may spend its per-engine bound, so with seven
        // engines at 30 s a real walk takes 210 s. The watchdog then finalises a
        // walk that was working, and the list written from that scan has no entry
        // for the engines it never reached -- an engine that is installed, present
        // and working, missing after an update, which is the symptom the owner
        // reported. It is now engines x the per-engine bound, plus slack for the
        // work between steps. The per-engine 30 s is untouched: it is AutoTTS's
        // own number, and the walk's steps are the same steps.
        const val PER_ENGINE_BUDGET_MS = 30_000L
        // Ours, not AutoTTS's: the room between steps (a bind, a publish, the
        // main-looper hops), which no per-engine bound covers.
        const val WALK_SLACK_MS = 30_000L

        /** The whole walk's budget for a list of `engines` engines. */
        fun budgetFor(engines: Int): Long =
            (if (engines < 1) 1 else engines) * PER_ENGINE_BUDGET_MS + WALK_SLACK_MS

        /** Set by the service: is an utterance being synthesised right now? */
        @JvmStatic @Volatile var speechInFlight: () -> Boolean = { false }

        // A STEP THAT IS NOT A SCAN, AND THE SAME YIELD (2026-12-29). The language pushes are state-based and idempotent
        // - they read listVersion and send what is there - so one parked step is enough and the LATEST wins: parking a
        // second one replaces the first, and running it once after speech is the same as running both. It rides the
        // utterance-end hook and the onDestroy drain that already exist, so nothing new is posted anywhere.
        private val parkedStep = java.util.concurrent.atomic.AtomicReference<(() -> Unit)?>(null)

        /** Runs the work now, or parks it until no utterance is in flight. Main thread, or any thread. */
        @JvmStatic fun runWhenSilent(work: () -> Unit) {
            if (!speechInFlight()) { work(); return }
            parkedStep.set(work)
        }
        // At most one parked step per scan (a walk has one next step).
        private val parked = LinkedHashMap<ScanYield, () -> Unit>()

        /** Is a step waiting? (So an utterance end posts nothing when none is.) */
        @JvmStatic fun hasParked(): Boolean = synchronized(parked) { parked.isNotEmpty() } || parkedStep.get() != null

        /** An utterance ended: the parked steps run, unless another began. Main thread. */
        @JvmStatic fun speechEnded() {
            if (speechInFlight()) return
            // The non-scan step first: it is the one an utterance-end hook was posted for when nothing was scanning.
            try { parkedStep.getAndSet(null)?.invoke() } catch (ex: Throwable) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "parked language step: " + ex.toString())
            }
            val steps = synchronized(parked) { val list = parked.map { it.key to it.value }; parked.clear(); list }
            for ((scan, run) in steps) {
                try { scan.step(run) } catch (ex: Throwable) {
                    EasyVoiceLogger.error(EasyVoiceLogger.TAG, "parked scan step: " + ex.toString())
                }
            }
        }
    }
}
