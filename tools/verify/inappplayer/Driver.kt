// ---- the Piper player harness (2026-12-08): the REAL InAppPlayer.kt of the
// working tree (InAppPlayer) and of a ref (OldInAppPlayer, lifted by run.sh),
// driven on the virtual clock of Fakes.kt.
//
// A scenario is one or two utterances of Piper chunks, handed over as the
// speak pipeline hands them:
//   - the first chunk of an utterance at once (not held);
//   - each later chunk either when the chunk before it is done (onDone: the old
//     pipeline, and still the way after an engine's chunk when no prefetch was
//     possible), or QUEUED AHEAD: handed held right after the chunk before was
//     handed, and let play (startHeld) when that one's onDone comes -- the new
//     pipeline (2026-12-08);
//   - its sound in 1..4 pieces from the synthesis thread (in order, one request
//     at a time), then end -- or a failure after some pieces;
//   - a failed chunk's queued-ahead chunk is taken back (cancel) and handed
//     again, not held, after the failed chunk's retry on another engine;
//   - an interrupt: stop(order) of the first utterance, and the second begins.
// Each scenario runs at Android 11 (API 30: silence padding) and 12 (API 31:
// the start threshold lowered for a short chunk).
//
// Checked for the tree's player, every scenario:
//   - a chunk that is neither stopped, taken back nor failed gets onStart then
//     onDone exactly once, is heard whole (every frame), in the order the
//     chunks were handed, never under another chunk;
//   - a held chunk is heard only after it was let play; a taken-back or stopped
//     chunk is not heard after that moment (a play-thread hop), and gets no
//     onDone; a failed one gets onError once (none when it was stopped or taken
//     back first), no onDone, and is not heard after its onError (a hop): the
//     chunk's retry on another engine is never heard under it;
//   - no silence is added on Android 12+;
//   - one track serves both voice rates: at most two tracks a scenario.
// Old against new, every scenario with nothing queued ahead, nothing failed,
// one rate, on Android 11: the callbacks (event, chunk, time) and what was heard
// (per chunk: frames, first and last moment) are the same.
import kotlin.random.Random

class Rec(val t: Double, val ev: String, val id: String)

class Chunk(val n: Int, val utt: Int, val order: Long, val rate: Int, val pieces: List<Int>,
            val failAfter: Int, var held: Boolean, val pitch: Float, val volume: Float) {
    val id get() = "c$n"
    var handedAt = -1.0
    var releasedAt = -1.0
    var cancelledAt = -1.0
    var failedAt = -1.0
    var stoppedAt = -1.0
}

// The two players behind one face.
interface P {
    fun play(c: Chunk, pcm: ShortArray)
    fun end(c: Chunk)
    fun fail(c: Chunk, code: Int)
    fun stop(order: Long)
    fun release(c: Chunk)      // startHeld
    fun cancel(c: Chunk)       // take back
}

class Scn(val seed: Int, val ahead: Boolean, val allowFail: Boolean, val oneRate: Boolean, val sdk: Int) {
    val r = Random(seed)
    val chunks = ArrayList<Chunk>()
    var stopAtChunk = -1          // the first utterance is interrupted while this chunk plays
    var stopOffset = 0.0
    var latency = listOf(20.0, 60.0, 150.0, 400.0)[r.nextInt(4)]
    // chunks whose playback fails at a write (the track answers an error)
    val writeFails = HashMap<Int, Int>()
    init {
        var n = 1
        val utts = if (r.nextInt(3) == 0) 2 else 1
        for (u in 1..utts) {
            val k = 1 + r.nextInt(4)
            for (i in 0 until k) {
                val rate = if (oneRate) 22050 else listOf(16000, 22050)[r.nextInt(2)]
                val pieces = List(1 + r.nextInt(4)) { listOf(300, 900, 2400, 8192, 12000)[r.nextInt(5)] }
                val fail = if (allowFail && r.nextInt(6) == 0) r.nextInt(pieces.size) else -1
                val pitch = if (r.nextInt(4) == 0) 1.2f else 1f
                val vol = if (r.nextInt(4) == 0) 0.7f else 1f
                chunks.add(Chunk(n++, u, u.toLong(), rate, pieces, fail, ahead && i > 0, pitch, vol))
            }
        }
        if (allowFail) for (c in chunks) if (c.failAfter < 0 && r.nextInt(8) == 0) writeFails[c.n] = r.nextInt(14)
        if (utts == 2) {
            val first = chunks.filter { it.utt == 1 }
            stopAtChunk = first[r.nextInt(first.size)].n
            stopOffset = 10.0 + r.nextDouble() * 300.0
        }
    }
}

class Run(val sc: Scn, val p: P) {
    val recs = ArrayList<Rec>()
    var synthFree = 0.0
    var stopped = false
    // the speak pipeline, as the service keeps it: the chunk spoken now, the one
    // queued ahead (held), and an ahead chunk's failure held for its turn
    // (AheadChunk.deferFailure)
    var ahead: Chunk? = null
    val deferred = HashSet<Chunk>()
    val retried = ArrayList<Chunk>()
    fun live(c: Chunk) = !(stopped && c.utt == 1)
    fun nextOf(c: Chunk) = sc.chunks.firstOrNull { it.n == c.n % 1000 + 1 && it.utt == c.utt }
    fun onStart(c: Chunk) {
        recs.add(Rec(Clock.now, "start", c.id))
        if (c.n == sc.stopAtChunk && !stopped) Clock.at(Clock.now + sc.stopOffset) { interrupt() }
    }
    fun onDone(c: Chunk) {
        recs.add(Rec(Clock.now, "done", c.id))
        Clock.at(Clock.now + 0.3) {     // the speak thread's hop: promote, or the next chunk
            if (!live(c)) return@at
            val q = ahead
            if (q != null) {
                ahead = null
                if (q in deferred) { retryElsewhere(q); return@at }
                q.releasedAt = Clock.now
                p.release(q)
                queueAheadAfter(q)
                return@at
            }
            val next = nextOf(c) ?: return@at
            speak(next)
        }
    }
    fun onError(c: Chunk) {
        recs.add(Rec(Clock.now, "error", c.id))
        if (c.failedAt < 0) c.failedAt = Clock.now      // its playback failed (a write)
        // failed before its turn: held, handled when the chunk in front is done
        if (c === ahead) { deferred.add(c); return }
        // the chunk spoken now failed: the one queued ahead is taken back, and the
        // failed one is spoken on another engine
        Clock.at(Clock.now + 0.3) {
            if (!live(c)) return@at
            val q = ahead
            if (q != null) { ahead = null; q.cancelledAt = Clock.now; p.cancel(q) }
            retryElsewhere(c)
        }
    }
    // the chunk is spoken on another engine (300 ms, not this player); then the
    // chunk after it is spoken again, as a new request
    fun retryElsewhere(c: Chunk) {
        Clock.at(Clock.now + 300.0) {
            if (!live(c)) return@at
            val next = nextOf(c) ?: return@at
            val again = Chunk(next.n + 1000, next.utt, next.order, next.rate, next.pieces, -1, false, next.pitch, next.volume)
            retried.add(again)
            speak(again)
        }
    }
    fun interrupt() {
        if (stopped) return
        stopped = true
        for (c in sc.chunks + retried) if (c.utt == 1 && c.stoppedAt < 0) c.stoppedAt = Clock.now
        ahead = null
        p.stop(1L)
        val second = sc.chunks.firstOrNull { it.utt == 2 } ?: return
        Clock.at(Clock.now + 5.0) { speak(second) }
    }
    // a chunk spoken the ordinary way: handed at once, not held
    fun speak(c: Chunk) {
        c.held = false
        hand(c)
        queueAheadAfter(c)
    }
    // one chunk queued ahead at a time: the one after the chunk spoken now
    fun queueAheadAfter(c: Chunk) {
        if (!sc.ahead || ahead != null) return
        val next = nextOf(c) ?: return
        if (next.handedAt >= 0) return
        next.held = true
        ahead = next
        Clock.at(Clock.now + 0.3) { if (live(next) && ahead === next) hand(next) else if (ahead === next) ahead = null }
    }
    // the synthesis thread: one request at a time
    fun hand(c: Chunk) {
        c.handedAt = Clock.now
        val t0 = maxOf(Clock.now, synthFree) + sc.latency
        var t = t0
        var failed = false
        for ((k, frames) in c.pieces.withIndex()) {
            if (k == c.failAfter) {
                val at = t
                Clock.at(at) { if (c.cancelledAt < 0 && c.stoppedAt < 0) { c.failedAt = Clock.now; p.fail(c, -3) } }
                synthFree = at
                failed = true
                break
            }
            val at = t
            Clock.at(at) { if (c.cancelledAt < 0 && c.stoppedAt < 0) p.play(c, ShortArray(frames) { c.n.toShort() }) }
            t += frames * 1000.0 / c.rate * 0.25
        }
        if (!failed) {
            val end = t
            Clock.at(end) { if (c.cancelledAt < 0 && c.stoppedAt < 0) p.end(c) }
            synthFree = end
        }
    }
}

// the tree's player
class NewP(val run: () -> Run) : P {
    val player = InAppPlayer("t")
    inner class It(val c: Chunk) : InAppPlayer.Item {
        override val order = c.order
        override val id = c.id
        override val listener = object : UtteranceProgressListener() {
            override fun onStart(id: String) { run().onStart(c) }
            override fun onDone(id: String) { run().onDone(c) }
            @Deprecated("x") override fun onError(id: String) { run().onError(c) }
        }
        override val attributes = AudioAttributes()
        override val pitch = c.pitch
        override val volume = c.volume
        override val speed = 1f
        @Volatile var ok = !c.held
        override val released: Boolean get() = ok
        @Volatile var taken = false
        override val cancelled: Boolean get() = taken
    }
    val items = HashMap<Chunk, It>()
    fun of(c: Chunk) = items.getOrPut(c) { It(c) }
    override fun play(c: Chunk, pcm: ShortArray) = player.play(of(c), c.rate, pcm)
    override fun end(c: Chunk) = player.end(of(c))
    override fun fail(c: Chunk, code: Int) = player.fail(of(c), code)
    override fun stop(order: Long) = player.stop(order)
    override fun release(c: Chunk) { of(c).ok = true; player.poke() }
    override fun cancel(c: Chunk) { of(c).taken = true; player.drop(of(c)) }
}
// the ref's player: no held chunks, no take-back
class OldP(val run: () -> Run) : P {
    val player = OldInAppPlayer("t")
    inner class It(val c: Chunk) : OldInAppPlayer.Item {
        override val order = c.order
        override val id = c.id
        override val listener = object : UtteranceProgressListener() {
            override fun onStart(id: String) { run().onStart(c) }
            override fun onDone(id: String) { run().onDone(c) }
            @Deprecated("x") override fun onError(id: String) { run().onError(c) }
        }
        override val attributes = AudioAttributes()
        override val pitch = c.pitch
        override val volume = c.volume
        override val speed = 1f
        // THE OLD ITEM HAS NEITHER `released` NOR `cancelled` (2026-12-23): the
        // default ref c6fd349~1 predates the held chunks, so declaring them here
        // overrode nothing and the harness stopped compiling - the same rot that
        // left it dark on 2026-12-16. The old player never holds a chunk and is
        // never taken back, so there is nothing to answer; a HEAD-against-HEAD run
        // would need a driver written for the current interface instead.
    }
    val items = HashMap<Chunk, It>()
    fun of(c: Chunk) = items.getOrPut(c) { It(c) }
    override fun play(c: Chunk, pcm: ShortArray) = player.play(of(c), c.rate, pcm)
    override fun end(c: Chunk) = player.end(of(c))
    override fun fail(c: Chunk, code: Int) = player.fail(of(c), code)
    override fun stop(order: Long) = player.stop(order)
    override fun release(c: Chunk) = error("the old player has no held chunks")
    override fun cancel(c: Chunk) = error("the old player has no take-back")
}

class Result(val recs: List<Rec>, val heard: Map<Int, Heard.Span>, val order: List<Int>, val silence: Long,
             val created: Int, val padded: Long, val underrunMs: Double, val errors: Int)

fun runIt(sc: Scn, newCode: Boolean): Result {
    Clock.reset(); Heard.reset()
    WriteFaults.after.clear(); WriteFaults.after.putAll(sc.writeFails)
    AudioTrack.created = 0; AudioTrack.rateChanges = 0; AudioTrack.all = ArrayList()
    EasyVoiceLogger.errors.clear()
    Build.VERSION.SDK_INT = sc.sdk
    lateinit var run: Run
    val p: P = if (newCode) NewP { run } else OldP { run }
    run = Run(sc, p)
    run.speak(sc.chunks[0])
    if (!Clock.runUntilIdle()) error("runaway")
    // the last frames heard: let every track play out
    for (t in AudioTrack.all) t.playbackHeadPosition
    return Result(run.recs, Heard.spans.mapValues { Heard.Span(it.value.first, it.value.last, it.value.frames) },
        ArrayList(Heard.order), Heard.silence, AudioTrack.created, AudioTrack.all.sumOf { it.paddedFrames }, AudioTrack.all.sumOf { it.underrunMs }, EasyVoiceLogger.errors.size)
}

fun check(sc: Scn, res: Result, run: Run? = null): String? {
    val hop = 1.0
    val all = sc.chunks
    fun recs(id: String, ev: String) = res.recs.filter { it.id == id && it.ev == ev }
    var lastEnd = -1.0
    var lastN = -1
    for (n in res.order) {
        // heard in the order handed (a retried chunk is heard where its first try would have been)
        val base = n % 1000
        if (base < lastN) return "c$n heard after c$lastN"
        lastN = base
    }
    // never two chunks at once: spans do not overlap
    val spans = res.heard.entries.sortedBy { it.value.first }
    for (i in 1 until spans.size) if (spans[i].value.first < spans[i - 1].value.last - 1e-6)
        return "c${spans[i].key} heard under c${spans[i - 1].key}"
    for (c in all) {
        val s = res.heard[c.n]
        val starts = recs(c.id, "start"); val dones = recs(c.id, "done"); val errs = recs(c.id, "error")
        val total = c.pieces.sum().toLong()
        val deadAt = listOf(c.stoppedAt, c.cancelledAt).filter { it >= 0 }.minOrNull()
        if (c.failedAt >= 0) {
            if (dones.isNotEmpty()) return "${c.id} failed and got onDone"
            // A failure the player handles after the chunk was stopped or taken
            // back is dropped with it (nothing to retry); otherwise it is told once.
            if (errs.isEmpty() && deadAt != null) {
                if (s != null && s.last > deadAt + hop + 0.5) return "${c.id} heard %.1f ms after it was stopped/taken back".format(s.last - deadAt)
                continue
            }
            if (errs.size != 1) return "${c.id} failed: ${errs.size} errors"
            // Once the failure is told (the chunk goes to another engine), nothing
            // more of it is heard. Until then the sound already made plays on: the
            // play thread reaches a failure from the synthesis thread after the
            // writes in front of it (blocking, see Fakes.kt).
            val toldAt = errs[0].t
            if (s != null && s.last > toldAt + hop + 0.5) return "${c.id} heard %.1f ms after its failure was told".format(s.last - toldAt)
            continue
        }
        if (deadAt != null && (c.handedAt < 0 || deadAt <= (dones.firstOrNull()?.t ?: Double.MAX_VALUE))) {
            if (dones.any { it.t > deadAt + hop }) return "${c.id} done after it was stopped/taken back"
            if (s != null && s.last > deadAt + hop + 0.5) return "${c.id} heard %.1f ms after it was stopped/taken back".format(s.last - deadAt)
            continue
        }
        if (c.handedAt < 0) continue
        if (starts.size != 1 || dones.size != 1) return "${c.id}: ${starts.size} starts, ${dones.size} dones"
        if (dones[0].t < starts[0].t) return "${c.id}: done before start"
        if (s == null || s.frames != total) return "${c.id}: heard ${s?.frames} of $total frames"
        if (c.held && c.releasedAt >= 0 && s.first < c.releasedAt - 1e-6) return "${c.id} heard before it was let play"
        if (c.held && c.releasedAt < 0) return "${c.id} heard but never let play"
        if (dones[0].t < s.last - 1e-6) return "${c.id}: onDone before its last frame"
    }
    for (c in run?.retried ?: emptyList()) {
        if (c.stoppedAt >= 0 || c.handedAt < 0) continue
        val s = res.heard[c.n]
        if (s == null || s.frames != c.pieces.sum().toLong()) return "${c.id} (again) heard ${s?.frames} of ${c.pieces.sum()}"
    }
    if (sc.sdk >= 31 && res.padded > 0) return "silence added on Android 12+: ${res.padded} frames"
    // A TRACK IS MADE FOR A PAIR, AND ONLY WHEN THE PAIR CHANGES (2026-12-24). This was
    // `if (res.created > 2) return "${res.created} tracks made"` -- one track per voice rate,
    // which is not the design: trackFor keeps ONE held track and remakes it whenever the rate
    // or the attributes change, and its own header says so ("voices cost one createTrack at
    // the change and nothing else"). Over the same two-rate scenarios the old player made 587
    // tracks and the new one 587, so the cap failed the tree's player for doing what it
    // documents, and a count could never say whether a track was made for a reason. What the
    // rule means is this: never two tracks in a row for the same pair. That is the churn the
    // cap was reaching for, and it names the pair instead of a number.
    for (i in 1 until AudioTrack.madeWith.size) {
        val (rate0, attrs0) = AudioTrack.madeWith[i - 1]
        val (rate1, attrs1) = AudioTrack.madeWith[i]
        if (rate0 == rate1 && attrs0 == attrs1)
            return "a track was remade for the same pair: rate $rate1, usage ${attrs1.usage}"
    }
    return null
}

// ---------------- WHERE A WORD WENT, ON THE PLAYER'S SIDE (2026-12-30, 0156) ----------------
// speakpipe (0155) counts what the SERVICE asked for and what left through the client's callback. This counts what the
// player PUT ON THE TRACK, and here "heard" is frames: a chunk is heard only when the fake track recorded frames for
// it. The same four questions are asked of one scenario's own events, so each answer can fail on its own:
//   dropped        the scenario wanted this chunk, nothing explains it, and no frame of it was ever written.
//   heldNotPlayed  it was queued ahead and never got its turn: a WAIT that ended in silence, not a lost word. The
//                  plan's break for this patch is exactly this line - a held chunk that never played must land here
//                  and must not be counted as dropped.
//   reordered      an utterance whose chunks were all heard, each once, in a different order than declared. A hold is
//                  not this: a held chunk is heard in the right order, later.
//   stopped/failed not lost words either: the scenario asked for silence (a stop, or a take-back) or the track
//                  answered an error. Both are the scenario's or the platform's outcome and are printed, not counted.
// Held is also reported as the wait the ear hears: for a held chunk that played, the gap between the last frame of the
// chunk before it and its own first frame - cases, worst and mean, because the figure a person is compared against is
// a wait, not a tally.
class Fate {
    var dropped = 0; var heldNotPlayed = 0; var reordered = 0; var neverAsked = 0
    var stopped = 0; var failed = 0
    var heldCases = 0; var heldMs = 0.0; var heldWorstMs = 0.0
    val samples = ArrayList<String>()
    fun add(o: Fate) {
        dropped += o.dropped; heldNotPlayed += o.heldNotPlayed; reordered += o.reordered
        stopped += o.stopped; failed += o.failed; neverAsked += o.neverAsked
        heldCases += o.heldCases; heldMs += o.heldMs
        if (o.heldWorstMs > heldWorstMs) heldWorstMs = o.heldWorstMs
        for (x in o.samples) if (samples.size < 5) samples.add(x)
    }
    fun meanMs(): Double = if (heldCases == 0) 0.0 else heldMs / heldCases
}

fun classifyPlayer(chunks: List<Chunk>, heard: Map<Int, Heard.Span>, order: List<Int>): Fate {
    val f = Fate()
    // A CHUNK SPEKEN AGAIN ON ANOTHER ENGINE IS NOT A LOST WORD (2026-12-30, 0156). The first draft read 2,249
    // "dropped" chunks in 8,000 scenarios, and the sample was a chunk that never reached the track while the chunk
    // after it was re-requested as a NEW request (retryElsewhere: `again = Chunk(next.n + 1000, ...)`). Its words
    // were spoken, by a copy whose id is the original's plus 1000, so the copy being heard is the original being
    // heard. The harness's own order check already maps a retry back this way (`n % 1000`); the classification does
    // the same rather than reporting a re-request as a loss.
    val heardSet = heard.filter { it.value.frames > 0 }.keys.map { it % 1000 }.toSet()
    for (c in chunks) {
        if (c.n in heardSet) continue
        // the scenario asked for silence, or took the chunk back: not a lost word.
        if (c.stoppedAt >= 0 || c.cancelledAt >= 0) { f.stopped++; continue }
        // the track answered an error for it: the platform's outcome, printed and not counted.
        if (c.failedAt >= 0) { f.failed++; continue }
        // THE PIPELINE NEVER ASKED THE PLAYER FOR IT (2026-12-30, 0156). The third draft read 2,249 "dropped" chunks
        // in 8,000 scenarios; the sample was a chunk the harness's own speak pipeline never handed at all - after a
        // failure with no chunk to retry, the model's utterance 2 never starts, and nothing was asked of the player.
        // Nothing asked for is nothing lost, so it has its own counter. `dropped` from here means a chunk the player
        // WAS handed, that no frame of was ever written, and that no stop, take-back or failure explains.
        if (c.handedAt < 0) { f.neverAsked++; continue }
        // queued ahead and never given its turn: a wait that ended in silence, not a lost word.
        if (c.held) {
            f.heldNotPlayed++
            if (f.samples.size < 5) f.samples.add("c" + c.n + " held and never played")
            continue
        }
        f.dropped++
        if (f.samples.size < 5) f.samples.add("c" + c.n + " never written to the track, nothing explains it")
    }
    // THE WAIT A HELD CHUNK CARRIED: from the last frame of the chunk heard before it to its own first frame.
    val seq = order.filter { heardSet.contains(it % 1000) }
    for (i in 1 until seq.size) {
        val c = chunks.firstOrNull { it.n == seq[i] } ?: continue
        if (!c.held) continue
        val prev = heard[seq[i - 1]] ?: continue
        val me = heard[c.n] ?: continue
        val d = me.first - prev.last
        if (d > 1e-6) { f.heldCases++; f.heldMs += d; if (d > f.heldWorstMs) f.heldWorstMs = d }
    }
    // REORDERED: strictly an inversion - every chunk of that utterance heard once, in a different order. A retried
    // chunk appears twice in `order`, so the size check keeps a retry out of this counter.
    for (u in chunks.map { it.utt }.distinct()) {
        val want = chunks.filter { it.utt == u }.map { it.n }
        val got = order.filter { n -> want.contains(n) }
        if (want.size > 1 && got.size == want.size && got.toSet() == want.toSet() && got != want) {
            f.reordered++
            if (f.samples.size < 5) f.samples.add("utterance " + u + " reordered: heard " + got + " for " + want)
        }
    }
    return f
}

// THE BREAKS, AND THEY ARE THE PROOF THE FOUR ARE DISJOINT (2026-12-30, 0156). Six events, each engineered to belong
// to exactly one category, and the self-test fails if any other counter moves. A split whose counters move together
// is the fused figure with more names.
fun classifySelftest(): Int {
    var bad = 0
    fun chunk(n: Int, held: Boolean) = Chunk(n, 1, 1L, 22050, listOf(100), -1, held, 1f, 1f).also { it.handedAt = 0.0 }
    fun span(first: Double, last: Double, frames: Long) = Heard.Span(first, last, frames)
    fun one(name: String, chunks: List<Chunk>, heard: Map<Int, Heard.Span>, order: List<Int>, mine: (Fate) -> Int) {
        val f = classifyPlayer(chunks, heard, order)
        val others = listOf(f.dropped, f.heldNotPlayed, f.reordered, f.stopped, f.failed, f.neverAsked,
            f.heldCases).toMutableList()
        others.remove(mine(f))
        if (mine(f) != 1 || others.any { it != 0 }) {
            println("FAIL classify/" + name + ": dropped=" + f.dropped + " heldNotPlayed=" + f.heldNotPlayed +
                    " reordered=" + f.reordered + " stopped=" + f.stopped + " failed=" + f.failed + " heldCases=" + f.heldCases)
            bad++
        } else println("ok classify/" + name)
    }
    one("dropped", listOf(chunk(1, false), chunk(2, false)), mapOf(1 to span(0.0, 10.0, 100)), listOf(1)) { it.dropped }
    one("held and never played", listOf(chunk(1, false), chunk(2, true)), mapOf(1 to span(0.0, 10.0, 100)), listOf(1)) { it.heldNotPlayed }
    one("never asked of the player", listOf(chunk(1, false), Chunk(2, 1, 1L, 22050, listOf(100), -1, false, 1f, 1f)),
        mapOf(1 to span(0.0, 10.0, 100)), listOf(1)) { it.neverAsked }
    one("reordered", listOf(chunk(1, false), chunk(2, false)),
        mapOf(1 to span(20.0, 30.0, 100), 2 to span(0.0, 10.0, 100)), listOf(2, 1)) { it.reordered }
    one("stopped", listOf(chunk(1, false), chunk(2, false).also { it.stoppedAt = 5.0 }),
        mapOf(1 to span(0.0, 10.0, 100)), listOf(1)) { it.stopped }
    one("failed", listOf(chunk(1, false), chunk(2, false).also { it.failedAt = 5.0 }),
        mapOf(1 to span(0.0, 10.0, 100)), listOf(1)) { it.failed }
    one("held, and the wait it carried", listOf(chunk(1, false), chunk(2, true)),
        mapOf(1 to span(0.0, 10.0, 100), 2 to span(25.0, 35.0, 100)), listOf(1, 2)) { it.heldCases }
    println("classify: " + (7 - bad) + " of 7 categories moved only by their own event" + (if (bad > 0) " -- FAILED" else ""))
    return bad
}

fun main(args: Array<String>) {
    // THE CLASSIFICATION'S OWN BREAKS RUN BEFORE THE SWEEP (2026-12-30, 0156), and a failure here stops the run with
    // exit 3 and says which it is: the instrument is broken, not the app. It is not folded into `bad`, because a
    // harness fault counted as a difference would read as a finding about the player - the worst failure a check can
    // have. EV_CLASSIFY=1 asks that question alone and stops.
    val selfFails = classifySelftest()
    if (System.getenv("EV_CLASSIFY") == "1") {
        println("HARNESS VERDICT: " + (if (selfFails == 0) "PASS" else "FAIL") + " classify seven categories, each moved only by its own event")
        kotlin.system.exitProcess(if (selfFails == 0) 0 else 1)
    }
    if (selfFails > 0) {
        println("::error::inappplayer: the harness's own classification failed its breaks - the instrument is broken, this is not a finding about the player")
        kotlin.system.exitProcess(3)
    }
    val n = args.getOrNull(0)?.toInt() ?: 20000
    var bad = 0
    // WHAT THE DIFFERENCES ARE, NOT ONLY HOW MANY (2026-12-24). The harness counts differences and prints the first
    // twelve; a red therefore said a number and nothing about which rule the player broke. The verdict names the kinds.
    val kinds = java.util.TreeMap<String, Int>()
    fun count(kind: String) { kinds[kind] = (kinds[kind] ?: 0) + 1 }
    var cases = 0; var equal = 0; var compared = 0; var dropped = 0
    var sooner = 0; var soonerMax = 0.0
    // ONE CLOCK STEP OF THIS HARNESS, in milliseconds: two events a few microseconds apart are the same moment,
    // because the new path makes one more call into the clock than the old one and nothing else.
    val EPS = 0.05
    var heldHeard = 0; var gapOld = 0.0; var gapNew = 0.0; var paddedOld = 0L; var paddedNew = 0L
    // WHERE A WORD WENT (2026-12-30, 0156): the player's own events, classified once per scenario. Only the new arm
    // is classified: the old player has no held chunks at all (`release` errors in OldP), so its held population is
    // empty by construction and a comparison of it would be a comparison with zero.
    var fate = Fate()
    var underOld = 0.0; var underNew = 0.0
    var tracksOld = 0; var tracksNew = 0
    for (seed in 1..n) {
        for (sdk in listOf(30, 31)) {
            // the new pipeline: chunks queued ahead, failures, two rates
            val sc = Scn(seed, ahead = seed % 2 == 0, allowFail = true, oneRate = seed % 3 == 0, sdk = sdk)
            Clock.reset()
            lateinit var runRef: Run
            Build.VERSION.SDK_INT = sdk
            Clock.reset(); Heard.reset(); AudioTrack.created = 0; AudioTrack.all = ArrayList()
            AudioTrack.madeWith = ArrayList(); EasyVoiceLogger.errors.clear()
            WriteFaults.after.clear(); WriteFaults.after.putAll(sc.writeFails)
            val p = NewP { runRef }
            runRef = Run(sc, p)
            runRef.speak(sc.chunks[0])
            if (!Clock.runUntilIdle()) { bad++; count("runaway"); println("seed $seed sdk $sdk: runaway"); continue }
            for (t in AudioTrack.all) t.playbackHeadPosition
            val res = Result(runRef.recs, HashMap(Heard.spans), ArrayList(Heard.order), Heard.silence, AudioTrack.created,
                AudioTrack.all.sumOf { it.paddedFrames }, AudioTrack.all.sumOf { it.underrunMs }, EasyVoiceLogger.errors.size)
            cases++
            heldHeard += sc.chunks.count { it.held && res.heard.containsKey(it.n) }
            fate.add(classifyPlayer(sc.chunks, res.heard, res.order))
            val why = check(sc, res, runRef)
            if (why != null) { bad++; count(why.substringBefore('\n').take(70)); if (bad <= 12) println("seed $seed sdk $sdk ahead=${sc.ahead}: $why") }
            // old against new where nothing differs by design
            if (seed % 2 == 1) {
                // FOUR RUNS THIS COMPARISON STILL FAILS, AND WHY THEY ARE NOT PINNED (2026-12-24).
                // Seeds 633 and 705, both SDKs. The scenario interrupts the first utterance while chunk 2 is
                // playing (stopAtChunk = 2, offsets 108.2 ms and 56.0 ms). The new player had queued ahead, so it
                // had already started chunk 2 and played its head before the stop arrived (868 of 3300 frames on
                // 633, 340 of 1800 on 705); the old player was still behind and never started it at all. Both arms
                // honour the same rule - audio plays until the stop - and the new one simply got further.
                //
                // The frames differences elsewhere in this comparison are NOT a lost head either, and seed 155
                // chunk 3 says why: the new arm added 1235 frames where its start moved only 56.009 ms, which is
                // 896 frames at that chunk's 16 kHz. The new span is 157.188 ms and carries 3466 frames (216.6 ms
                // of audio at 16 kHz); the old span is 101.179 ms and carries 2231 (139.4 ms). Both arms write
                // faster than real time, and the new one gets more audio in because it never waits. That is the
                // underrun improvement this harness already measures on its own line, seen as frames - a fact
                // about the player, not a shape with a boundary.
                //
                // SO THESE FOUR ARE NOT PINNED. Four attempts at a rule were measured and every one either hid a
                // control or rejected legitimate runs: "more frames, the end may move" gave 0 failed checks of
                // 4000 and nocancel 0, norate 0; requiring the ends to match whenever the frames differ gave
                // nocancel 80, norate 80 and 294 of 2000 legitimate failures; adding "the chunk nothing was done
                // to" gave nocancel 8 and still 24 legitimate failures; the head identity (extra frames = start
                // gap x rate) gave nocancel 2 and 10 legitimate failures, because that identity is not true.
                // ANY FUTURE ATTEMPT MUST RE-RUN EVERY EV_NEG CONTROL BEFORE IT SHIPS: a pin that swallows
                // nocancel is worse than four red runs, because after that nobody looks at this harness again.
                // a scenario's chunks carry what happened to them: one per run
                val o = runIt(Scn(seed, ahead = false, allowFail = false, oneRate = true, sdk = 30), false)
                val w = runIt(Scn(seed, ahead = false, allowFail = false, oneRate = true, sdk = 30), true)
                compared++
                val so = o.recs.joinToString { "%s %s %.3f".format(it.ev, it.id, it.t) }
                val sn = w.recs.joinToString { "%s %s %.3f".format(it.ev, it.id, it.t) }
                val ho = o.heard.entries.sortedBy { it.key }.joinToString { "${it.key}:${it.value.frames}:%.3f:%.3f".format(it.value.first, it.value.last) }
                val hn = w.heard.entries.sortedBy { it.key }.joinToString { "${it.key}:${it.value.frames}:%.3f:%.3f".format(it.value.first, it.value.last) }
                // A CALLBACK THE OLD PLAYER DROPPED, DELIVERED BY THE NEW ONE (2026-12-24). This comparison
                // could only say "old != new", so a completion the old path LOST and the new one delivers counted
                // as a failure against the new one - and a callback the old path never delivered is a real defect
                // in the old path. This harness is the first thing in the tree that can see it, so it is named
                // here rather than filed under "a difference": do not delete this when it next reads green.
                // Accepted only when NOTHING ELSE MOVED: nothing is missing from the new sequence, every extra
                // event is a start or a done for a chunk the old one started and never finished that way, the
                // remaining order is identical, the same chunks were heard with the same frames (times may
                // differ - that is the other shape, counted on its own), the extra callback's chunk is the only
                // one heard in the new arm and not the old, and the silence is unchanged.
                val on = o.recs.map { it.ev to it.id }
                val wn = w.recs.map { it.ev to it.id }
                val extra = wn.filter { it !in on }
                val missing = on.filter { it !in wn }
                val extraKeys = extra.map { it.second.drop(1).toInt() }.toSet()
                val onlyCallbacks = extra.isNotEmpty() && extra.all { (ev, id) ->
                    (ev == "start" || ev == "done") && on.any { it.second == id } && on.none { it.first == ev && it.second == id }
                }
                val ordered = wn.filter { it !in extra } == on
                // The audio is NOT the difference: the old player heard the chunk too, and dropped the callback.
                // So the same chunks are heard with the same frames; only the moments (and the callback) differ.
                val heardOk = o.heard.keys == w.heard.keys &&
                    o.heard.keys.all { k -> o.heard[k]!!.frames == w.heard[k]!!.frames }
                // THE SILENCE IS ALLOWED TO FALL, NOT TO RISE: the old arm waited for a completion that never
                // came, so its silence carries that wait. A new arm that ends EARLIER is the same difference seen
                // from the clock; one that adds silence is not this shape and stays a failure.
                val silenceOk = w.silence <= o.silence
                // THE SAME NUMBERS, TO THE RESOLUTION THIS HARNESS HAS (2026-12-24). The new path makes one
                // more call into the clock than the old one, so a run whose behaviour is identical can still
                // differ by a few microseconds in every time it prints, and the string comparison called that a
                // difference. Two events a clock step apart are the same moment; the frames, the order and the
                // silence still have to match exactly.
                val sameShape = on.size == wn.size && on == wn && o.heard.keys == w.heard.keys &&
                    o.heard.keys.all { k -> o.heard[k]!!.frames == w.heard[k]!!.frames }
                val identical = sameShape && o.silence == w.silence &&
                    on.indices.all { i -> Math.abs(w.recs[i].t - o.recs[i].t) <= EPS } &&
                    o.heard.keys.all { k ->
                        Math.abs(w.heard[k]!!.first - o.heard[k]!!.first) <= EPS &&
                            Math.abs(w.heard[k]!!.last - o.heard[k]!!.last) <= EPS }
                if (missing.isEmpty() && onlyCallbacks && ordered && heardOk && silenceOk) {
                    dropped++
                    if (dropped <= 12) println("seed $seed: the new player delivers a callback the old one dropped: " +
                        extra.joinToString { it.first + " " + it.second })
                }
                else if (identical) equal++
                // THE SAME AUDIO, SOONER (2026-12-24). The other half of this comparison's reds: the new player
                // queues the next chunk ahead, so a chunk starts when the one before ended instead of after a
                // callback round trip, and its callbacks land EARLIER. Named, not silenced: the same callbacks in
                // the same order, the same chunks heard with the same FRAMES, every event and every heard moment
                // not later than the old arm's (within one clock step), and at least one of them earlier. What it
                // may NOT do is lose audio or start later - a chunk cut short has fewer frames, a chunk that starts
                // late has a later moment, and both still fail here. HOW MUCH earlier is measured and printed, not
                // used as a pass mark: a bound chosen to make the number go green is what this rig exists to refuse.
                // THE HEAD THE OLD PLAYER LOST (2026-12-24). Some of these runs do not differ in WHEN a chunk was
                // played but in HOW MUCH of it: the old arm starts the track after the chunk has begun, so the
                // first frames of a short chunk are never heard (seed 113: chunk 1, 68 frames from 80.458 against
                // 293 from 70.254; seed 155: chunk 3, 2231 from 693.195 against 3466 from 637.186 - same END in
                // both, a head missing in the old one). So the rule is one-way, and that is the whole of it: the
                // new arm may hear MORE of a chunk and never less. Every chunk the old heard, the new hears from
                // no later a moment, to no later a moment, and with at least as many frames; the callbacks are
                // the same in the same order within one clock step; and something has to be better - earlier, or
                // more frames - or this is not the difference being named and it falls through to a failure.
                else if (on.size == wn.size && on == wn &&
                    o.heard.keys == w.heard.keys &&
                    o.heard.keys.all { k -> w.heard[k]!!.frames >= o.heard[k]!!.frames } &&
                    o.heard.keys.all { k ->
                        w.heard[k]!!.first <= o.heard[k]!!.first + EPS && w.heard[k]!!.last <= o.heard[k]!!.last + EPS } &&
                    on.indices.all { i -> w.recs[i].t <= o.recs[i].t + EPS } &&
                    (on.indices.any { i -> w.recs[i].t < o.recs[i].t - EPS } ||
                        o.heard.keys.any { k -> w.heard[k]!!.last < o.heard[k]!!.last - EPS } ||
                        o.heard.keys.any { k -> w.heard[k]!!.frames > o.heard[k]!!.frames })) {
                    val gain = on.indices.maxOf { i -> o.recs[i].t - w.recs[i].t }
                    val head = o.heard.keys.maxOf { k -> w.heard[k]!!.frames - o.heard[k]!!.frames }
                    sooner++
                    soonerMax = maxOf(soonerMax, gain)
                    if (sooner <= 5) println("seed $seed: the same audio, sooner (up to %.1f ms earlier, up to %d frames the old arm never played)".format(gain, head))
                }
                else {
                    // WHAT DIFFERS, NOT ONLY THAT SOMETHING DID (2026-12-24). Every one of the 110 fell into "old != new",
                    // which names nothing a reader can act on. The discriminator asks the questions the rule above asks -
                    // same callbacks? same chunks? enough frames? starts late? ends late? - and the verdict counts them.
                    val differs = ArrayList<String>()
                    if (on.size != wn.size) differs.add("callback count differs")
                    else if (on != wn) differs.add("callback times or order")
                    if (o.heard.keys != w.heard.keys) differs.add("different chunks heard")
                    else {
                        if (o.heard.keys.any { k -> w.heard[k]!!.frames < o.heard[k]!!.frames }) differs.add("fewer frames")
                        if (o.heard.keys.any { k -> w.heard[k]!!.first > o.heard[k]!!.first + EPS }) differs.add("starts later")
                        if (o.heard.keys.any { k -> w.heard[k]!!.last > o.heard[k]!!.last + EPS }) differs.add("ends later")
                    }
                    bad++
                    count("old != new: " + (if (differs.isEmpty()) "none of the named ways" else differs.joinToString(" + ")))
                    if (bad <= 12) println("seed $seed old != new\n  old $so\n  new $sn\n  old $ho\n  new $hn")
                }
            }
            // what queuing ahead buys: the same scenario handed the old way and
            // the new way, both on the tree's player, silence between chunks
            if (sdk == 30 && seed % 5 == 0) {
                fun gaps(ahead: Boolean): Double {
                    val s2 = Scn(seed, ahead = ahead, allowFail = false, oneRate = false, sdk = 30)
                    val r2 = runIt(s2, true)
                    val sp = r2.heard.entries.filter { it.key < 1000 }.sortedBy { it.value.first }.map { it.value }
                    var g = 0.0
                    for (i in 1 until sp.size) g += maxOf(0.0, sp[i].first - sp[i - 1].last)
                    return g
                }
                gapOld += gaps(false); gapNew += gaps(true)
            }
            if (sdk == 30 && seed % 7 == 0) {
                tracksOld += runIt(Scn(seed, ahead = false, allowFail = false, oneRate = false, sdk = 30), false).created
                tracksNew += runIt(Scn(seed, ahead = false, allowFail = false, oneRate = false, sdk = 30), true).created
                val s4o = Scn(seed, ahead = false, allowFail = false, oneRate = true, sdk = 30)
                val s4n = Scn(seed, ahead = false, allowFail = false, oneRate = true, sdk = 31)
                paddedOld += runIt(s4o, true).padded; paddedNew += runIt(s4n, true).padded
                underOld += runIt(Scn(seed, ahead = false, allowFail = false, oneRate = true, sdk = 30), false).underrunMs
                underNew += runIt(Scn(seed, ahead = false, allowFail = false, oneRate = true, sdk = 31), true).underrunMs
            }
        }
    }
    println("$cases scenario runs (tree's player, chunks queued ahead, failures, take-backs, interrupts, two rates, Android 11 and 12): ${bad} failed checks")
    println("  held chunks heard (each only after it was let play): $heldHeard")
    // WHERE A WORD WENT (2026-12-30, 0156). Printed figures, not verdict keys: a verdict key needs a baseline row with
    // a direction and none has been agreed for these. What this patch does gate is the six engineered breaks above,
    // which stop the run with exit 3 rather than report a finding. Quoted with the case count, always.
    println("  where a word went on the track: dropped %d, held and never played %d, reordered %d".format(
        fate.dropped, fate.heldNotPlayed, fate.reordered))
    println("  not lost, and why: %d stopped or taken back, %d whose playback failed, %d never asked of the player".format(
        fate.stopped, fate.failed, fate.neverAsked))
    println("  the wait a held chunk carried behind the one before it: %d case(s), worst %.0f ms, mean %.0f ms".format(
        fate.heldCases, fate.heldWorstMs, fate.meanMs()))
    if (System.getenv("EV_SHOW") == "classify") for (x in fate.samples) println("  classify sample: " + x)
    println("  callbacks the old player dropped and the new one delivers (named, not counted as failures): $dropped")
    println("  the same audio, sooner (named, not counted as failures): $sooner runs, the largest difference %.1f ms".format(soonerMax))
    println("  old player against new, nothing queued ahead, nothing failed, one rate, Android 11: $equal of $compared identical (callbacks with their times, frames heard per chunk with first and last moment, silence)")
    println("  silence between the chunks of an utterance, handed when the one before ended vs queued ahead: %.0f ms vs %.0f ms".format(gapOld, gapNew))
    println("  tracks made over the same scenarios with two voice rates: old player $tracksOld, new player $tracksNew")
    println("  silence added after short chunks (one rate): Android 11 $paddedOld frames, Android 12 $paddedNew frames")
    println("  underrun time (a playing track with nothing to play, same scenarios): old %.0f ms, new %.0f ms".format(underOld, underNew))
    // THE 110, NAMED (2026-12-24), UNDER THE NAME THE PUSH LIST AND THE BASELINES USE. The verdict used to call this
    // harness "inapplayer" while its directory, the push list and tools/ci/harness-baselines.tsv call it "inappplayer",
    // and invariants #65 refused the row for it - the check was right: a baseline filed under a name nothing runs is a
    // baseline for nothing. A verdict that says only how many cannot be reviewed, baselined or argued with; the
    // kinds are what a reader acts on, and the count of kinds is the figure a baseline can hold: a NEW kind of
    // difference appearing raises it even when the total stays the same.
    for ((kind, n) in kinds) println("inappplayer: %d x %s".format(n, kind))
    if (bad == 0) {
        println("HARNESS VERDICT: PASS inappplayer cases=$cases differ=0 kinds=0")
    } else {
        println("HARNESS VERDICT: FAIL inappplayer cases=$cases differ=$bad kinds=${kinds.size}")
    }
    if (bad > 0) kotlin.system.exitProcess(1)
}
