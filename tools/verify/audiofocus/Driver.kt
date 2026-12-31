// ---- the driver: the REAL AudioFocus.kt on the model above ----
//
// Two halves, both against the file the app ships:
//   1. SCRIPTED: the exact events the two sounds meet on a phone -- another app
//      ducking, a call arriving and ending, a permanent loss, the screen leaving
//      -- with the expected answer written out.
//   2. RANDOM HISTORIES: the same objects through random interleavings, judged by
//      invariants that hold whatever the order was (no leaked request, no second
//      request while one stands, no callback after an abandon, a resumed sound at
//      full volume, a sentence never said while its screen is away).
//
// A violation prints `FAIL <what> <detail>` and the run ends non-zero.
import kotlin.random.Random

// ----- the sounds the app plays, as the driver sees them --------------------

class RecSound : AudioFocus.Sound {
    var level = 1f
    var isPlaying = false
    var ends = 0
    var pauses = 0
    var resumes = 0
    override val playing: Boolean get() = isPlaying
    override fun setVolume(volume: Float) { level = volume }
    override fun pause() { pauses++; isPlaying = false }
    override fun resume() { resumes++; isPlaying = true }
    override fun end() { ends++; isPlaying = false }
}

class RecSpeech {
    val said = ArrayList<String>()
    var stops = 0
    var inFront = true
    var saidAway = 0
    // A SENTENCE CUT BY A TRANSIENT LOSS IS SAID AGAIN FROM ITS START (AudioFocus.kt:72). `stops` says it was cut; this
    // says it came back, which is the half nothing recorded: the same text said twice is a re-say.
    var resaid = 0
    // A RE-SAY IS A SAY THAT FOLLOWS A STOP, not a repeat of a text: a sentence cut before it was ever spoken is said
    // for the first time when the focus comes back, and counting that as "not said again" was 679 histories of a clean
    // tree reading as swallowed sentences.
    private var cutSeen = false
    val sentence = AudioFocus.Sentence({ t ->
        if (!inFront) saidAway++
        if (cutSeen) { resaid++; cutSeen = false }
        said.add(t)
    }, { stops++; cutSeen = true }, { inFront })
}

// ----- judging ---------------------------------------------------------------

class Judge {
    var fails = 0
    fun expect(what: String, ok: Boolean, detail: String = "") {
        if (!ok) { fails++; println("FAIL " + what + (if (detail.isEmpty()) "" else " " + detail)) }
    }
    fun eq(what: String, want: Any?, got: Any?) = expect(what, want == got, "want=" + want + " got=" + got)
}

fun newManager(): AudioManager {
    val am = AudioManager()
    SystemServices.audio = am
    Handler.reset()
    return am
}

fun main(args: Array<String>) {
    val n = if (args.isEmpty()) 20000 else args[0].toInt()
    val j = Judge()
    val ctx = Context()
    // Counters the shell reads.
    var leaked = 0
    var doubleask = 0
    var overduck = 0
    // THREE COUNTERS WENT AND TWO CAME BACK (2026-12-31). `stale`, `notresumed` and `notresaid` were declared here,
    // printed in RESULT and
    // summed into `bad`, and none of them was ever assigned - not in this file at any commit back to 1ba57ac. So each read
    // 0 on every run and read as evidence that three properties held, while measuring nothing. tools/ci/counters.sh,
    // which arrived on 2026-12-31, is what found them. Deleted rather than implemented because the properties they name
    // are asserted in the SCRIPTED half already ("sample: resumed after the call", "sentence: said again", "a permanent
    // loss ... is not said again"); covering them over RANDOM histories is a case to write deliberately, with its own
    // notion of when the focus really came back, and that is not something to invent inside a dead counter.
    // `notresumed` and `notresaid` were written that way on the same day and are declared below: each counts a case whose
    // "when the focus really came back" is the platform's own rule (a leave tells us GAIN only when our request is on top)
    // and whose "which path stopped it" is a fact the lift records. `stale` stays out: this model cannot deliver a
    // callback into an abandoned sound, so it cannot be shown non-zero, and a zero that cannot be shown non-zero is the
    // thing counters.sh exists to stop.
    var saidaway = 0
    var unasked = 0
    var wronggain = 0
    var wrongattrs = 0
    // TWO OF THE THREE ARE BACK, AND THEY COUNT NOW (2026-12-31). `notresumed` and `notresaid` were deleted with
    // `stale` when 0222 found them uncounted; these two are the random-history cases, written deliberately on top of a
    // fact the lift records (which path of Sentence called stop()) rather than on a counter left standing. `stale`
    // stays gone and its sentence stays above: this model cannot deliver a callback into an abandoned sound, so a
    // zero there would not be a measurement.
    var notresumed = 0
    var notresaid = 0
    var paused = 0
    var stopped = 0
    var endsOk = 0

    // ----- 1. SCRIPTED: the voice sample ------------------------------------
    run {
        val am = newManager()
        val s = RecSound()
        val sample = AudioFocus.Sample { s }
        val focus = AudioFocus(ctx, SpeechRoute.accessibility, sample)
        // It starts: the audio is asked for once, as a duckable transient, with
        // the app's own speech attributes, and NOT as a pause-on-duck request.
        s.isPlaying = true
        val granted = focus.request()
        j.expect("sample: focus granted", granted)
        j.eq("sample: one request", 1, am.requests)
        j.eq("sample: gain", AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK, am.lastGain)
        j.eq("sample: attributes", SpeechRoute.accessibility.toString(), am.lastAttributes.toString())
        j.eq("sample: willPauseWhenDucked", false, am.lastWillPause)
        // Another app's prompt: the sample lowers itself and keeps playing.
        am.otherApp(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        Handler.drain()
        j.eq("sample: ducked volume", 0.2f, s.level)
        j.expect("sample: still playing while ducked", s.isPlaying)
        // The prompt is over: full volume again, still playing.
        am.otherAppLeaves()
        Handler.drain()
        j.eq("sample: volume back", 1f, s.level)
        j.expect("sample: still playing after the duck", s.isPlaying)
        // A call arrives: the sample stops where it is.
        am.otherApp(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        Handler.drain()
        j.expect("sample: paused for the call", !s.isPlaying && s.pauses == 1)
        // The call ends: the sample plays on from where it stopped.
        am.otherAppLeaves()
        Handler.drain()
        j.expect("sample: resumed after the call", s.isPlaying && s.resumes == 1)
        j.eq("sample: volume after resume", 1f, s.level)
        // It ends by itself: the audio is given back, and a later event of the
        // next app's can never reach it.
        sample.ended()
        focus.abandon()
        j.eq("sample: one abandon", 1, am.abandons)
        am.otherApp(AudioManager.AUDIOFOCUS_GAIN)
        Handler.drain()
        j.expect("sample: nothing after the abandon", s.ends == 0)
    }

    // ----- 1b. SCRIPTED: the output leaves (ACTION_AUDIO_BECOMING_NOISY) -----
    // The headphones come out while the sample plays. Android sends the broadcast,
    // the screen hands it to the sample, and the sample ENDS -- it does not pause,
    // because there is nothing to resume into a room that can hear it -- and a
    // prompt that arrives afterwards cannot bring it back.
    run {
        val am = newManager()
        val s = RecSound()
        val sample = AudioFocus.Sample { s }
        val focus = AudioFocus(ctx, SpeechRoute.accessibility, sample)
        s.isPlaying = true
        focus.request()
        sample.noisy()
        j.expect("noisy: the sample ended", s.ends == 1 && !s.isPlaying)
        am.otherApp(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        Handler.drain()
        am.otherAppLeaves()
        Handler.drain()
        j.expect("noisy: nothing resumes it", s.resumes == 0)
        j.eq("noisy: still ended once", 1, s.ends)
        focus.abandon()
        j.eq("noisy: the audio was given back", 1, am.abandons)
    }

    // ----- 2. SCRIPTED: the Test sentence -----------------------------------
    run {
        val am = newManager()
        val sp = RecSpeech()
        val focus = AudioFocus(ctx, SpeechRoute.accessibility, sp.sentence)
        sp.sentence.spoken("the quick brown fox")
        focus.request()
        sp.sentence.started()
        j.eq("sentence: one request", 1, am.requests)
        // Another app ducking does NOT make speech quieter, and does not stop it.
        am.otherApp(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        Handler.drain()
        j.eq("sentence: not stopped by a duck", 0, sp.stops)
        am.otherAppLeaves()
        Handler.drain()
        // A call: the sentence stops, and is kept.
        am.otherApp(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        Handler.drain()
        j.eq("sentence: stopped for the call", 1, sp.stops)
        // The call ends: it is said again, from its start, once.
        am.otherAppLeaves()
        Handler.drain()
        j.eq("sentence: said again", listOf("the quick brown fox"), sp.said)
        // The second time it ends by itself: the audio goes back.
        sp.sentence.finished()
        focus.abandon()
        j.eq("sentence: one abandon", 1, am.abandons)
        // A permanent loss ends it and is not said again.
        val sp2 = RecSpeech()
        val focus2 = AudioFocus(ctx, SpeechRoute.accessibility, sp2.sentence)
        sp2.sentence.spoken("hello")
        focus2.request()
        sp2.sentence.started()
        am.otherApp(AudioManager.AUDIOFOCUS_GAIN)
        Handler.drain()
        j.eq("sentence: stopped by a permanent loss", 1, sp2.stops)
        am.otherAppLeaves()
        Handler.drain()
        j.eq("sentence: not said after a permanent loss", 0, sp2.said.size)
        // And one that a transient loss cut is NOT said again when the screen is
        // no longer the one in front.
        val sp3 = RecSpeech()
        val focus3 = AudioFocus(ctx, SpeechRoute.accessibility, sp3.sentence)
        sp3.sentence.spoken("again")
        focus3.request()
        sp3.sentence.started()
        am.otherApp(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        Handler.drain()
        sp3.inFront = false
        am.otherAppLeaves()
        Handler.drain()
        j.eq("sentence: not said into another screen", 0, sp3.said.size)
    }

    // ----- 3. SCRIPTED: a refused request still plays, and asks once --------
    run {
        val am = newManager()
        am.grant = false
        val s = RecSound()
        val focus = AudioFocus(ctx, SpeechRoute.accessibility, AudioFocus.Sample { s })
        s.isPlaying = true
        j.expect("refused: request answers false", !focus.request())
        j.expect("refused: the sound still plays", s.isPlaying)
        j.eq("refused: abandoned nothing it does not hold", 0, am.abandons)
        focus.abandon()
        j.eq("refused: abandon reaches the framework once", 1, am.abandons)
    }

    // ----- 4. SCRIPTED: the legacy request is gone (minSdk 26, 2026-12-29) ---
    // The app used to choose between AudioFocusRequest and the deprecated
    // requestAudioFocus(listener, stream, gain) by SDK level, and this scenario
    // used to assert the legacy branch. With the floor at 26 the modern request is
    // the only one there is, so the same scenario now asserts the opposite: the
    // legacy call is never made, even when the fake says it is running on API 24.
    // That is what a missed guard would look like, and it is the assertion the
    // floor change needs rather than a deleted scenario.
    run {
        val am = newManager()
        Build.VERSION.SDK_INT = 24
        val s = RecSound()
        val focus = AudioFocus(ctx, SpeechRoute.accessibility, AudioFocus.Sample { s })
        s.isPlaying = true
        focus.request()
        j.eq("no legacy: one request", 1, am.requests)
        j.eq("no legacy: the stream request was never made", 0, am.legacyStream)
        j.expect("no legacy: the attributes request was", am.lastAttributes != null)
        // The modern request carries a Handler, so its callback still arrives on the
        // main looper and nothing happens before it runs.
        am.otherApp(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        j.expect("no legacy: nothing before the main looper runs", s.pauses == 0)
        Handler.drain()
        j.expect("no legacy: paused on the main thread", s.pauses == 1)
        Build.VERSION.SDK_INT = 33
    }

    // ----- 5. RANDOM HISTORIES ---------------------------------------------
    // One sound at a time, so that "our request" on the stack is unambiguous.
    val rnd = Random(20261222)
    repeat(n) {
        val am = newManager()
        val s = RecSound()
        val focus = AudioFocus(ctx, SpeechRoute.accessibility, AudioFocus.Sample { s })
        var ended = false
        // A TRANSIENT LOSS IS OUTSTANDING BETWEEN THE OTHER APP'S ASK AND ITS LEAVING, and a PERMANENT one, or the
        // output leaving, ENDS the sound for good - after that a sound that stays stopped is the app's correct answer,
        // not a failed resume. Both facts are the platform's, and without them the counter read 1,219 on a clean tree.
        var lossOutstanding = false
        var pausedByLoss = false
        var endedForGood = false
        repeat(18) {
            val pausesBefore = s.pauses; val resumesBefore = s.resumes; val endsBefore = s.ends
            val e = rnd.nextInt(7)
            val otherLeaves = e == 5
            when (e) {
                0 -> if (!ended) { s.isPlaying = true; focus.request() }
                1 -> if (!ended) { ended = true; s.isPlaying = false; focus.abandon() }
                2 -> am.otherApp(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                3 -> { am.otherApp(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT); lossOutstanding = true }
                4 -> { am.otherApp(AudioManager.AUDIOFOCUS_GAIN); endedForGood = true; pausedByLoss = false }
                5 -> am.otherAppLeaves()
                else -> if (!ended) focus.request()
            }
            Handler.drain()
            if (am.oursCount() > 1) doubleask++
            if (ended && am.oursCount() > 0) leaked++
            if (s.level > 1f || s.level < 0f) overduck++
            if (s.ends > endsBefore) endedForGood = true
            if (lossOutstanding && s.pauses > pausesBefore) pausedByLoss = true
            if (s.resumes > resumesBefore) pausedByLoss = false
            if (otherLeaves) {
                if (lossOutstanding && pausedByLoss && !ended && !endedForGood && !s.isPlaying) notresumed++
                lossOutstanding = false; pausedByLoss = false
            }
        }
        if (am.oursCount() > 1) doubleask++
        if (ended && am.oursCount() > 0) leaked++
        if (am.lastGain != 0 && am.lastGain != AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK) wronggain++
        if (am.lastAttributes != null && am.lastAttributes.toString() != SpeechRoute.accessibility.toString()) wrongattrs++
        if (s.pauses > 0) paused++
        if (s.ends > 0) endsOk++
    }
    repeat(n) {
        val am = newManager()
        val sp = RecSpeech()
        val focus = AudioFocus(ctx, SpeechRoute.accessibility, sp.sentence)
        var asked = false
        var lossOutstanding = false
        var cutByPause = false
        var endedForGood = false
        var resaidBefore = 0
        // NOTHING TO SAY AGAIN IS NOT A SWALLOWED SENTENCE: Sentence.onPause copies `last` into `cut`, and `last` is null
        // until the client has spoken a text - so a cut before any text existed cannot be re-said and the app is right
        // not to. `ended()` clears `last`, which is the only other thing that can.
        var textKnown = false
        pausedStop = false
        repeat(18) {
            val stopsBefore = sp.stops
            val e = rnd.nextInt(8)
            val otherLeaves = e == 6
            when (e) {
                0 -> { sp.sentence.spoken("s"); asked = true; textKnown = true; focus.request() }
                1 -> sp.sentence.started()
                2 -> sp.sentence.finished()
                3 -> am.otherApp(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                4 -> { am.otherApp(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT); lossOutstanding = true }
                5 -> { am.otherApp(AudioManager.AUDIOFOCUS_GAIN); endedForGood = true; cutByPause = false }
                6 -> am.otherAppLeaves()
                else -> sp.inFront = rnd.nextBoolean()
            }
            Handler.drain()
            if (am.oursCount() > 1) doubleask++
            saidaway += sp.saidAway
            if (sp.said.isNotEmpty() && !asked) unasked++
            // THE APP ITSELF SAID WHICH PATH STOPPED IT (pausedStop, set by the lift), so this is a recorded fact and
            // not an inference: a pause-cut promises a re-say, an ended-cut does not.
            if (lossOutstanding && sp.stops > stopsBefore) { cutByPause = pausedStop; resaidBefore = sp.resaid }
            if (sp.stops > stopsBefore && !pausedStop) textKnown = false   // ended(): the app cleared `last`
            // A NEW SENTENCE CANCELS THE OLD ONE'S PROMISE: Sentence.spoken() sets `cut = null`, so a client that has
            // moved on is not owed a re-say of what it left behind.
            if (e == 0 || e == 2 || (e == 7 && !sp.inFront)) cutByPause = false
            if (otherLeaves) {
                // "SAID AGAIN FROM ITS START ... AND NEVER INTO ANOTHER SCREEN" (AudioFocus.kt:72): a cut that must be
                // answered, with the screen in front and no re-say since the loss ended, is a swallowed sentence.
                // THE APP IS ONLY TOLD WHEN THE FOCUS ACTUALLY COMES BACK (2026-12-31). otherAppLeaves() tells our
                // client GAIN only if our request is on top of the stack after the other app leaves; when another app
                // asked after us, the loss ends and we are told nothing, so the app cannot re-say and must not be
                // counted for it. That was 679 histories of a clean tree reading as swallowed sentences.
                val told = am.oursOnTop()
                if (told && textKnown && lossOutstanding && cutByPause && !endedForGood && sp.inFront && sp.resaid == resaidBefore) {
                    notresaid++
                }
                lossOutstanding = false; cutByPause = false
            }
        }
        if (sp.stops > 0) stopped++
        if (am.lastGain != 0 && am.lastGain != AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK) wronggain++
    }

    println("scenarios judged, " + n + " random histories")
    println("RESULT leaked=" + leaked + " doubleask=" + doubleask +
        " overduck=" + overduck +
        " notresumed=" + notresumed + " notresaid=" + notresaid +
        " saidaway=" + saidaway + " unasked=" + unasked + " wronggain=" + wronggain +
        " wrongattrs=" + wrongattrs + " paused=" + paused + " stopped=" + stopped + " ends=" + endsOk +
        " fails=" + j.fails)
    if (j.fails > 0) System.exit(1)
    val bad = leaked + doubleask + overduck + notresumed + notresaid + saidaway + unasked + wronggain + wrongattrs
    if (bad > 0) System.exit(1)
    if (paused == 0 || stopped == 0 || endsOk == 0) {
        println("FAIL the histories never exercised a pause, a stop or an end -- the run proves nothing")
        System.exit(1)
    }
}
