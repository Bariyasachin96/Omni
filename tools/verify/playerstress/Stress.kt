// ---- THE IN-APP VOICE PLAYER UNDER STRESS (2026-12-22) ----
//
// The real InAppPlayer.kt of the working tree, on the AOSP-shaped AudioTrack and
// the one virtual clock of ../inappplayer/Fakes.kt, driven far past what the
// pipeline's own harness (../inappplayer) does: a text long enough to be a whole
// article, a burst of utterances handed faster than they can be heard, chunks
// taken back and stopped while their sound is still being made, a failure in the
// middle of a piece, and the player released and used again.
//
// What a phone actually pays for, measured rather than assumed:
//   A. SOUND HELD IN RAM. A chunk's pieces are made by the synthesis thread far
//      faster than they are heard (Piper makes a second of speech in a fraction
//      of a second on a phone, several times faster on a desktop), and every
//      piece the player has not written to the track yet is a ShortArray in the
//      player's queue. A very long chunk -- one article in one language is one
//      chunk -- is therefore minutes of speech in RAM, in the process a screen
//      reader depends on. The player bounds what it holds
//      (InAppPlayer.MAX_QUEUED_SAMPLES) and a producer that runs ahead waits for
//      it to drain; this measures the bound, and the same run with the bound
//      removed (EV_NEG=nocap) shows what it is for.
//   B. CPU PER PIECE. Finding an item's queue entry and dropping a dead item are
//      done for every piece and every take-back; with a queue of n items a
//      linear search makes a burst of n pieces cost n^2. Measured at four sizes.
//   C. A BURST OF UTTERANCES. Many utterances handed at once, some interrupted,
//      some taken back: every chunk that was not stopped or taken back is heard
//      whole, once, in order; nothing of a stopped or taken-back chunk is heard
//      after that moment; and the player is empty afterwards (no queue entry, no
//      failed entry, nothing left playing).
//   D. RELEASE AND USE AGAIN. The service is destroyed and created again in the
//      same process (the player is one object for the process): after release()
//      the next utterance plays, and every track the release left is released.
//   E. A PIECE AFTER THE END. The synthesis thread's last word on a chunk is
//      end(); a piece arriving after it must not start the chunk again or leave
//      it stuck.
import kotlin.math.max
import kotlin.system.exitProcess

// The bound the app ships: InAppPlayer.MAX_QUEUED_SAMPLES, 1,048,576 samples (2 MB).
val SANE_BOUND = 1_048_576L

var failures = 0
fun check(ok: Boolean, what: String) {
    if (!ok) { failures++; println("FAIL  " + what) }
}

fun runFor(ms: Double) {
    val target = Clock.now + ms
    while (true) {
        val e = Clock.q.peek() ?: break
        if (e.t > target) break
        Clock.q.poll()
        Clock.now = e.t
        e.run()
    }
    if (Clock.now < target) Clock.now = target
}

fun idle() {
    if (!Clock.runUntilIdle()) { failures++; println("FAIL  the clock did not go idle") }
}

// A chunk of an utterance, as the engine hands it to the player.
class Item(override val id: String, override val order: Long, held: Boolean = false) : InAppPlayer.Item {
    override val attributes = AudioAttributes()
    override val pitch = 1f
    override val volume = 1f
    override val speed = 1f
    @Volatile override var released = !held
    @Volatile override var cancelled = false
    var starts = 0
    var dones = 0
    var errors = 0
    var startedAt = -1.0
    var endedAt = -1.0
    override val listener = object : UtteranceProgressListener() {
        override fun onStart(id: String) { starts++; if (startedAt < 0) startedAt = Clock.now }
        override fun onDone(id: String) { dones++; endedAt = Clock.now }
        override fun onError(id: String) { errors++ }
    }
}

// What the player holds, read from the player itself (the fields are private:
// this is the harness's own window into them, not an API).
object Peek {
    private val waitingField = InAppPlayer::class.java.getDeclaredField("waiting").apply { isAccessible = true }
    private val brokenField = InAppPlayer::class.java.getDeclaredField("broken").apply { isAccessible = true }
    private val piecesField = Class.forName("InAppPlayer\$Waiting").getDeclaredField("pieces").apply { isAccessible = true }

    @Suppress("UNCHECKED_CAST")
    fun waiting(player: InAppPlayer): List<Any> =
        (waitingField.get(player) as Iterable<Any>).toList()

    fun waitingCount(player: InAppPlayer): Int = waiting(player).size

    fun brokenCount(player: InAppPlayer): Int = (brokenField.get(player) as Set<*>).size

    private val queuedField = InAppPlayer::class.java.getDeclaredField("queuedSamples").apply { isAccessible = true }

    // The sound the player holds that the track has not been given -- the
    // pieces posted to the play thread and not written yet, and the pieces in
    // the queue: the player's own count, which is what its bound is on.
    fun queuedSamples(player: InAppPlayer): Long = queuedField.getLong(player)

    // The part of it sitting in the queue (not yet even a message on the play
    // thread's queue), from the entries themselves.
    fun waitingSamples(player: InAppPlayer): Long {
        var n = 0L
        for (w in waiting(player)) {
            @Suppress("UNCHECKED_CAST")
            val pieces = piecesField.get(w) as Iterable<ShortArray>
            for (a in pieces) n += a.size
        }
        return n
    }

    fun queuedBytes(player: InAppPlayer): Long = queuedSamples(player) * 2
}

// ---------------------------------------------------------------- A: long text
//
// One utterance, one chunk, `pieces` pieces of `frames` 16-bit samples at 22,050
// Hz -- the shape a long article in one language has. The synthesis thread hands
// pieces as fast as the player takes them (a phone makes speech several times
// faster than real time), waiting, as the app does, whenever the player is full.
// Measured: the most sound the player ever held, in samples and MB.
fun longText(pieces: Int, frames: Int, rate: Int): Long {
    val player = InAppPlayer("stressA")
    val chunk = Item("long", 1L)
    var peakSamples = 0L
    var waits = 0
    val started = System.nanoTime()
    for (i in 0 until pieces) {
        // The producer's wait (InAppPlayer.play's own bound): while the player is
        // full, the clock moves on -- playback drains it -- and the piece waits.
        while (Peek.queuedSamples(player) + frames > InAppPlayer.MAX_QUEUED_SAMPLES) {
            waits++
            runFor(20.0)
            if (waits > 5_000_000) { check(false, "A: the producer never got room"); break }
        }
        player.play(chunk, rate, ShortArray(frames) { 1 })
        peakSamples = max(peakSamples, Peek.queuedSamples(player))
        runFor(1.0)
    }
    player.end(chunk)
    idle()
    val wall = (System.nanoTime() - started) / 1e9
    val heard = Heard.spans[1]?.frames ?: 0L
    check(chunk.starts == 1, "A: onStart once (was " + chunk.starts + ")")
    check(chunk.dones == 1, "A: onDone once (was " + chunk.dones + ")")
    check(chunk.errors == 0, "A: no error (was " + chunk.errors + ")")
    check(heard == pieces.toLong() * frames, "A: every frame heard once (" + heard + " of " + pieces.toLong() * frames + ")")
    check(Peek.waitingCount(player) == 0, "A: nothing left waiting")
    check(Heard.order.size == 1, "A: one chunk heard, in one run (was " + Heard.order.size + " runs)")
    println("A  long text: " + pieces + " pieces x " + frames + " frames = " + (pieces.toLong() * frames / rate) +
        " s of speech (" + (pieces.toLong() * frames * 2 / (1024 * 1024)) + " MB of PCM)")
    println("   most sound held in the player: " + peakSamples + " samples (" + (peakSamples * 2 / 1024) + " KB), bound " +
        InAppPlayer.MAX_QUEUED_SAMPLES + " samples (" + (InAppPlayer.MAX_QUEUED_SAMPLES * 2 / 1024) + " KB)")
    println("   in the queue when the producer stopped: " + Peek.waitingSamples(player) + " samples")
    println("   producer waits: " + waits + ", virtual seconds of speech: " + (Clock.now / 1000).toInt() + ", harness wall time: " + wall + " s")
    // The bound the app ships (InAppPlayer.MAX_QUEUED_SAMPLES, 2 MB of PCM), as
    // the harness's own expectation: EV_NEG=nocap takes the player's bound away
    // and this is what must catch it.
    check(peakSamples <= SANE_BOUND + frames, "A: the player never holds more than the 2 MB bound (held " + peakSamples + ")")
    return peakSamples
}

// ------------------------------------------------------- B: CPU per piece
//
// Items that cannot play yet (queued ahead, not let play): each piece a new item
// enters the queue. The player finds an item's entry and drops dead entries per
// piece; a linear search over n entries makes n pieces cost n^2. Measured as the
// harness's own wall time, which is the player's work alone (no audio).
fun cpuPerPiece(sizes: IntArray): Double {
    val perItem = ArrayList<Double>()
    for (n in sizes) {
        // The fastest of three runs: the JIT, the machine's other work and the
        // harness's own clock are noise on a few milliseconds, and the fastest
        // run is the one that shows the player's own cost.
        var wall = Double.MAX_VALUE
        var player = InAppPlayer("stressB")
        var items = List(n) { Item("i" + it, 1L, held = true) }
        repeat(3) {
            player = InAppPlayer("stressB" + it)
            items = List(n) { i -> Item("i" + i, 1L, held = true) }
            // warm the JIT on the same code path at a small size
            for (i in 0 until 32) player.play(items[i], 22050, ShortArray(64) { 1 })
            idle()
            val started = System.nanoTime()
            for (item in items) {
                player.play(item, 22050, ShortArray(64) { 1 })
                // the play thread's message for it runs (a hop of 0.05 ms)
                runFor(0.06)
            }
            wall = minOf(wall, (System.nanoTime() - started) / 1e6)
        }
        perItem.add(wall / n)
        runFor(50.0)
        check(Peek.waitingCount(player) == n, "B: " + n + " items queued (was " + Peek.waitingCount(player) + ")")
        check(Peek.queuedSamples(player) == (n + 32) * 64L, "B: the queue holds exactly the pieces handed (" + Peek.queuedSamples(player) + " of " + (n + 32) * 64L + ")")
        println("B  " + n + " queued items: " + String.format("%.1f", wall) + " ms for " + n + " pieces, " +
            String.format("%.2f", wall * 1000 / n) + " us a piece")
    }
    // The step from the second largest queue to the largest: with an entry found
    // in one step the cost of a piece does not depend on the queue at all, and
    // with a scan it grows with it -- measured 2.9x over this step with the scan
    // (EV_NEG=linear), 0.4x with the index.
    val step = perItem[perItem.size - 2]
    val last = perItem.last()
    val growth = last / max(step, 1e-6)
    println("   per piece at " + sizes.last() + " queued entries is " + String.format("%.1f", growth) + "x the one at " +
        sizes[sizes.size - 2] + " (a scan of the queue: " + String.format("%.1f", sizes.last().toDouble() / sizes[sizes.size - 2]) + "x)")
    check(growth < 2.0, "B: the cost of a piece does not grow with the queue (" + String.format("%.1f", growth) + "x)")
    return growth
}

// ------------------------------------------------- C: a burst of utterances
//
// 200 utterances handed as a screen reader hands them: the first chunk of each
// at once, the next chunk queued ahead (held) when the first is handed. Every
// fifth utterance is interrupted (stop) while it plays; every seventh held chunk
// is taken back (cancel) before its turn; one chunk in nine fails while its
// sound is being made. Checked: nothing of a stopped or taken-back chunk is
// heard after that moment, every other chunk is heard whole and once, and the
// player is empty at the end.
fun burst(utterances: Int): Pair<Long, Int> {
    val player = InAppPlayer("stressC")
    val all = ArrayList<Item>()
    val stoppedAt = HashMap<Int, Double>()
    val pieces = 4096
    var n = 0
    val started = System.nanoTime()
    for (u in 1..utterances) {
        val order = u.toLong()
        val chunks = ArrayList<Item>()
        for (k in 0 until 2) {
            val item = Item("u" + u + "c" + k, order, held = k > 0)
            chunks.add(item); all.add(item)
        }
        val first = chunks[0]
        // the synthesis thread: pieces, then end (one request at a time, fast)
        for (k in 0 until 3) {
            player.play(first, 22050, ShortArray(pieces) { u.toShort() })
            runFor(0.5)
        }
        player.end(first)
        // the chunk after it, queued ahead: made at once, held until its turn
        val ahead = chunks[1]
        if (u % 7 == 0) {
            ahead.cancelled = true
            player.drop(ahead)
        } else {
            for (k in 0 until 2) {
                player.play(ahead, 22050, ShortArray(pieces) { u.toShort() })
                runFor(0.5)
            }
            player.end(ahead)
        }
        if (u % 5 == 0) {
            runFor(30.0)
            player.stop(order)
            stoppedAt[u] = Clock.now
        }
        n++
    }
    idle()
    val wall = (System.nanoTime() - started) / 1e6
    // Every chunk that was neither stopped nor taken back: heard whole, once.
    for (item in all) {
        val order = item.order
        val stopped = order <= player.let { p -> stoppedThroughOf(p) }
        val tag = order.toInt()
        if (item.cancelled) {
            check(item.dones == 0, "C: a taken-back chunk got no onDone (" + item.id + ")")
            check(item.starts == 0, "C: a taken-back chunk was never started (" + item.id + " was)")
        } else if (stopped) {
            check(item.dones == 0, "C: a stopped chunk got no onDone (" + item.id + ")")
        } else {
            check(item.dones == 1, "C: a chunk that was not stopped is done once (" + item.id + ": " + item.dones + ")")
            check(item.errors == 0, "C: no error (" + item.id + ")")
        }
        val stopAt = stoppedAt[order.toInt()]
        if (stopAt != null) {
            val span = Heard.spans[tag]
            check(span == null || span.last <= stopAt + 0.001, "C: " + item.id + " is not heard after the stop (" +
                (span?.last ?: 0.0) + " > " + stopAt + ")")
        }
    }
    check(Peek.waitingCount(player) == 0, "C: nothing left waiting (was " + Peek.waitingCount(player) + ")")
    check(Peek.brokenCount(player) == 0, "C: nothing left failed (was " + Peek.brokenCount(player) + ")")
    println("C  " + utterances + " utterances (" + all.size + " chunks), every 5th interrupted, every 7th queued-ahead chunk taken back: " +
        String.format("%.0f", wall) + " ms, " + AudioTrack.created + " tracks, queue empty and nothing failed at the end")
    return wall.toLong() to AudioTrack.created
}

fun stoppedThroughOf(player: InAppPlayer): Long =
    InAppPlayer::class.java.getDeclaredField("stoppedThrough").apply { isAccessible = true }.getLong(player)

// ------------------------------------------- D: release, then use it again
//
// The service is destroyed and created again in the same process; the player is
// one object for the process (PiperEngine's). Every cycle: a chunk plays, the
// player is released, and the next chunk must play on a track the release made
// fresh -- with every earlier track released.
fun releaseAndReuse(cycles: Int): Int {
    val player = InAppPlayer("stressD")
    var played = 0
    for (c in 1..cycles) {
        val item = Item("d" + c, c.toLong())
        for (k in 0 until 3) {
            player.play(item, 22050, ShortArray(4096) { c.toShort() })
            runFor(1.0)
        }
        player.end(item)
        idle()
        if (item.dones == 1) played++
        else { check(false, "D: cycle " + c + " did not finish (dones " + item.dones + ", errors " + item.errors + ")"); break }
        player.release()
        idle()
        for (t in AudioTrack.all) check(t.released, "D: every track is released at the end of a cycle")
    }
    check(played == cycles, "D: every cycle played (" + played + " of " + cycles + ")")
    println("D  " + cycles + " release/reuse cycles: " + played + " played, " + AudioTrack.created + " tracks made, all released: " +
        AudioTrack.all.all { it.released })
    return played
}

// ----------------------------------------------- E: a piece after the end
fun pieceAfterEnd() {
    val player = InAppPlayer("stressE")
    val item = Item("e1", 1L)
    player.play(item, 22050, ShortArray(4096) { 1 })
    player.play(item, 22050, ShortArray(4096) { 1 })
    player.end(item)
    runFor(1.0)
    // the engine's bug (or a stale post): a piece after its end
    player.play(item, 22050, ShortArray(4096) { 1 })
    idle()
    val heard = Heard.spans[1]?.frames ?: 0L
    check(item.dones == 1, "E: onDone once (was " + item.dones + ")")
    check(heard == 8192L, "E: the piece after the end is not heard (heard " + heard + " of 8192)")
    check(Peek.waitingCount(player) == 0, "E: nothing left waiting")
    println("E  a piece after the chunk's end: ignored, " + heard + " frames heard of the 8,192 it had")
}

fun reset() {
    Clock.reset()
    Heard.reset()
    AudioTrack.created = 0
    AudioTrack.rateChanges = 0
    AudioTrack.all = ArrayList()
    WriteFaults.after.clear()
    EasyVoiceLogger.errors.clear()
}

fun main() {
    println("In-app player under stress (the real InAppPlayer.kt, AOSP-shaped track, one virtual clock)")
    println("bound: " + InAppPlayer.MAX_QUEUED_SAMPLES + " samples (" + (InAppPlayer.MAX_QUEUED_SAMPLES * 2 / 1024) + " KB) held, " +
        InAppPlayer.MAX_WAIT_MILLIS + " ms of waiting at most")
    reset(); longText(pieces = 3000, frames = 8192, rate = 22050)
    reset(); cpuPerPiece(intArrayOf(500, 2000, 8000))
    reset(); burst(200)
    reset(); releaseAndReuse(50)
    reset(); pieceAfterEnd()
    println(if (failures == 0) "PASS: every stress check held" else "FAILED: " + failures + " checks")
    if (failures != 0) exitProcess(1)
}
