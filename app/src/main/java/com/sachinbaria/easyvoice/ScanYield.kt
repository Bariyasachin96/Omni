package com.sachinbaria.easyvoice

// ==========================================================================
//  A BACKGROUND SCAN READS AN ENGINE ONLY WHILE NOTHING IS BEING SPOKEN
//  (owner, 2026-10-07: "logically ... performance bahut hi fast").
//
//  The scan the service runs on its own -- once per process start, on a TTS
//  package change, when the app's screens close -- asks every engine for its
//  whole voice set. That is the most expensive call an engine answers, and
//  right after a cold start it landed while the screen reader's first
//  utterances were being synthesised by the same engines.
//
//  The order is decided by what each piece of work is FOR: speech is what the
//  user is waiting for, the scan is bookkeeping nobody is waiting for. So a
//  background scan's walk takes its next engine only when no utterance is in
//  flight; otherwise that step is parked and is run by the event that frees
//  the engines -- an utterance ending (EasyVoiceTtsService, the end of
//  onSynthesizeText). No clock decides anything here.
//
//  The scan's own 180 s watchdog bounds a walk that is STUCK, and a walk that
//  is waiting for speech to end is not stuck, so the watchdog counts walking
//  time only: it is taken down while a step is parked and put back with what
//  was left when the step runs.
//
//  Since 2026-11-19 there is ONE scan (EngineFinder.runScan) and no "user's
//  scan", and whether it yields is asked at every step (yieldToSpeech is a
//  question, not a fixed answer): it yields only while memory already holds a
//  scan result. With nothing in memory -- a first run -- the scanning page and
//  the voices the speaking path sets from memory are both waiting for exactly
//  this scan, so it does not yield; once a result is in memory (applied, or
//  the saved one restored) it does. The answer only ever goes from "no" to
//  "yes", so a parked step never has to be called back. The overlap left is at
//  most ONE engine read -- one that started in a gap between two utterances; a
//  read in flight cannot be taken back.
//
//  Pure Kotlin on purpose: tools/verify/scanyield/run.sh compiles this very
//  file against a virtual clock.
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
        // At most one parked step per scan (a walk has one next step).
        private val parked = LinkedHashMap<ScanYield, () -> Unit>()

        /** Is a step waiting? (So an utterance end posts nothing when none is.) */
        @JvmStatic fun hasParked(): Boolean = synchronized(parked) { parked.isNotEmpty() }

        /** An utterance ended: the parked steps run, unless another began. Main thread. */
        @JvmStatic fun speechEnded() {
            if (speechInFlight()) return
            val steps = synchronized(parked) { val list = parked.map { it.key to it.value }; parked.clear(); list }
            for ((scan, run) in steps) {
                try { scan.step(run) } catch (ex: Throwable) {
                    EasyVoiceLogger.error(EasyVoiceLogger.TAG, "parked scan step: " + ex.toString())
                }
            }
        }
    }
}
