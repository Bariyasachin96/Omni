// The stream clock's chunk sizes, simulated: a decoder that makes a latent
// frame in r of the frame's own playing time (with +-noise per chunk), an
// encoder before each piece, and a player that plays every delivered chunk
// at once and goes silent when nothing is left (a gap). The SAME requests go
// through the ref's clock (libpiper's rule) and the tree's, each with the
// bookkeeping streamPiece does (gen.py checks it is still the same).

object Sim { var t = 0L; fun now(): Long = t }

const val CONTEXT = 16

interface Clock { fun next(remaining: Int): Int; fun piece(frameSeconds: Double); fun decoded(start: Long, end: Long, contextFrames: Int, sound: Double) }
class OldAdapter : Clock {
    val c = OldClock()
    override fun next(remaining: Int) = c.nextFrames()
    override fun piece(frameSeconds: Double) {}
    override fun decoded(start: Long, end: Long, contextFrames: Int, sound: Double) {
        c.secondsPerFrame = (end - start) / 1e9 / contextFrames.coerceAtLeast(1)
        if (!c.started) { c.started = true; c.startNanos = end }
        c.audioSeconds += sound
    }
}
class NewAdapter(private val measured: Double = 0.0) : Clock {
    val c = NewClock(measured)
    // The slowest chunk of this request, which is what the app keeps on the voice
    // (Loaded.secondsPerFrame) and hands to the next request's first chunk.
    var slowest = 0.0
    override fun next(remaining: Int) = c.nextFrames(remaining)
    override fun piece(frameSeconds: Double) { c.frameSeconds = frameSeconds }
    override fun decoded(start: Long, end: Long, contextFrames: Int, sound: Double) {
        c.secondsPerFrame = (end - start) / 1e9 / contextFrames.coerceAtLeast(1)
        if (c.secondsPerFrame > slowest) slowest = c.secondsPerFrame
        if (!c.started) { c.started = true; c.startNanos = end }
        c.audioSeconds += sound
    }
}

class Result(val firstSound: Double, val gaps: Int, val gapSeconds: Double, val sizes: List<Int>, val total: Double)

// One request: its pieces' frame counts; the noise is drawn from `seed`, so the
// two clocks meet the same decoder.
fun run(clock: Clock, pieces: List<Int>, r: Double, frameSeconds: Double, noise: Double, seed: Long): Result {
    val rng = java.util.Random(seed)
    Sim.t = 0L
    var first = -1.0
    var playEnd = 0.0
    var gaps = 0
    var gapSeconds = 0.0
    val sizes = ArrayList<Int>()
    for (frames in pieces) {
        // The encoder: tens of milliseconds a piece, slower with the decoder.
        Sim.t += ((0.01 + 0.03 * r * frames * frameSeconds) * 1e9).toLong()
        clock.piece(frameSeconds)
        var pos = 0
        while (pos < frames) {
            val n = clock.next(frames - pos)
            val end = minOf(frames, pos + n)
            sizes.add(end - pos)
            val contextFrames = minOf(frames, end + CONTEXT) - maxOf(0, pos - CONTEXT)
            val perFrame = r * frameSeconds * (1 + noise * (rng.nextDouble() * 2 - 1))
            val start = Sim.t
            Sim.t += (contextFrames * perFrame * 1e9).toLong()
            val sound = (end - pos) * frameSeconds
            clock.decoded(start, Sim.t, contextFrames, sound)
            val now = Sim.t / 1e9
            if (first < 0) { first = now; playEnd = now + sound }
            else if (now > playEnd) {
                val gap = now - playEnd
                if (gap > 0.001) { gaps++; gapSeconds += gap }
                playEnd = now + sound
            } else playEnd += sound
            pos = end
        }
    }
    return Result(first, gaps, gapSeconds, sizes, playEnd)
}

fun main(args: Array<String>) {
    val perR = if (args.isNotEmpty()) args[0].toInt() else 400
    val rng = java.util.Random(20261202)
    val rs = listOf(0.02, 0.05, 0.1, 0.2, 0.3, 0.33, 0.34, 0.36, 0.4, 0.45, 0.5, 0.6, 0.7, 0.8, 0.9, 1.0, 1.2)
    val frameSecondsOf = listOf(256.0 / 22050, 256.0 / 24000, 256.0 / 16000)
    var failures = 0
    var firstDiffer = 0
    // EV_COLD_ALL=1 asks the cold run to be libpiper's at EVERY speed, which is only
    // true when the ref IS the tree before this change (run.sh takes the ref as its
    // second argument): with libpiper's own rule as the ref the tree differs from it
    // at slow decoders by design (keepUpFrames).
    val allR = System.getenv("EV_COLD_ALL") != null
    var coldChecked = 0
    var coldDiffer = 0
    var laterSound = 0
    var faster = 0.0
    var fasterCount = 0
    var fasterWorst = 0.0
    var oldGapsAll = 0; var newGapsAll = 0
    var oldGapSecAll = 0.0; var newGapSecAll = 0.0
    var worseCases = 0
    var worseNoiseFree = 0
    var worstExtra = 0.0
    var bandFailures = 0
    println("   r     requests   gaps old -> new        gap seconds old -> new      most gaps in one request old -> new      first sound saved (mean)")
    for (r in rs) {
        var og = 0; var ng = 0; var ogs = 0.0; var ngs = 0.0; var omax = 0; var nmax = 0
        var savedHere = 0.0; var savedHereN = 0; var smallerHere = 0
        repeat(perR) { i ->
            // A label, a sentence, or a paragraph of several pieces.
            val pieces = when (rng.nextInt(3)) {
                0 -> listOf(15 + rng.nextInt(140))
                1 -> listOf(150 + rng.nextInt(450))
                else -> List(2 + rng.nextInt(5)) { 300 + rng.nextInt(1100) }
            }
            val fs = frameSecondsOf[rng.nextInt(frameSecondsOf.size)]
            val noise = if (i % 2 == 0) 0.0 else 0.15
            val seed = rng.nextLong()
            val o = run(OldAdapter(), pieces, r, fs, noise, seed)
            // COLD: this voice has no measured speed yet, so the first chunk is libpiper's
            // 32 and the whole run must be libpiper's, chunk for chunk.
            val coldClock = NewAdapter(0.0)
            val cold = run(coldClock, pieces, r, fs, noise, seed)
            // A fast decoder streams exactly as libpiper: noise-free up to r 0.34, with
            // +-15% noise while even the noisiest reading stays below it. The cold run is
            // where this change must change nothing at all.
            if (allR || (noise == 0.0 && r <= 0.34) || r * 1.15 <= 0.34) {
                coldChecked++
                if (o.firstSound != cold.firstSound || o.sizes != cold.sizes) coldDiffer++
            }
            // WARM: the same request again, with the speed the cold one measured -- what the
            // app does with the second utterance of a voice and every one after it.
            val n = run(NewAdapter(coldClock.slowest), pieces, r, fs, noise, seed)
            if (n.firstSound > o.firstSound + 1e-9) laterSound++
            val saved = (o.firstSound - n.firstSound) * 1000
            if (saved > 0.0) { faster += saved; fasterCount++; fasterWorst = maxOf(fasterWorst, saved) }
            savedHere += saved; savedHereN++
            if ((n.sizes.firstOrNull() ?: 32) < 32) smallerHere++
            // A fast decoder streams as libpiper after its first chunk: the first chunk is
            // the only size this rule chooses, and it is never larger than libpiper's.
            if (n.sizes.firstOrNull() ?: 0 > (o.sizes.firstOrNull() ?: 0)) firstDiffer++
            og += o.gaps; ng += n.gaps; ogs += o.gapSeconds; ngs += n.gapSeconds
            if (System.getenv("EV_SHOWMAX") != null && n.gaps > 30) println("  many: r=$r noise=$noise fs=${"%.4f".format(fs)} pieces=$pieces new ${n.gaps} gaps ${n.sizes.take(40)}")
            omax = maxOf(omax, o.gaps); nmax = maxOf(nmax, n.gaps)
            // A steady decoder: never more gaps than libpiper's rule, and never a
            // worse total of silence plus 0.1 s a gap (STREAM_GAP_SECONDS: one
            // pause is better than several short breaks).
            if (noise == 0.0 && (n.gaps > o.gaps || n.gapSeconds + 0.1 * n.gaps > o.gapSeconds + 0.1 * o.gaps + 0.001)) {
                worseNoiseFree++
                if (System.getenv("EV_SHOW") != null && worseNoiseFree <= 8) println("  steady worse: r=$r fs=${"%.4f".format(fs)} pieces=$pieces old ${o.gaps} gaps ${"%.3f".format(o.gapSeconds)} s ${o.sizes.take(12)} | new ${n.gaps} gaps ${"%.3f".format(n.gapSeconds)} s ${n.sizes.take(12)}")
            }
            worstExtra = maxOf(worstExtra, n.gapSeconds - o.gapSeconds)
            if (n.gapSeconds > o.gapSeconds + 0.05) {
                worseCases++
                if (System.getenv("EV_SHOW") != null && worseCases <= 12) println("  worse: r=$r noise=$noise fs=${"%.4f".format(fs)} pieces=$pieces old ${o.gaps} gaps ${"%.2f".format(o.gapSeconds)} s ${o.sizes.take(14)} | new ${n.gaps} gaps ${"%.2f".format(n.gapSeconds)} s ${n.sizes.take(14)}")
            }
        }
        oldGapsAll += og; newGapsAll += ng; oldGapSecAll += ogs; newGapSecAll += ngs
        // Where libpiper's rule stutters, the new one must not: a tenth of the gaps at most.
        if (og > 0 && (ng * 10 > og || ngs >= ogs)) { println("FAIL at r $r: $og -> $ng gaps, ${"%.1f".format(ogs)} -> ${"%.1f".format(ngs)} s"); bandFailures++ }
        println(String.format("  %4.2f  %8d   %7d -> %-7d       %8.1f -> %-8.1f         %4d -> %d        %6.1f ms, %d of %d first chunks smaller",
            r, perR, og, ng, ogs, ngs, omax, nmax, if (savedHereN > 0) savedHere / savedHereN else 0.0, smallerHere, savedHereN))
    }
    println("cold (no measured speed): $coldChecked fast-decoder requests, $coldDiffer differ from libpiper's rule")
    println("warm (measured speed): first sound later than libpiper's in $laterSound requests; earlier in $fasterCount, mean ${String.format("%.1f", if (fasterCount > 0) faster / fasterCount else 0.0)} ms, most ${String.format("%.1f", fasterWorst)} ms")
    println("first chunk larger than libpiper's in $firstDiffer requests")
    println("all: gaps $oldGapsAll -> $newGapsAll, ${"%.1f".format(oldGapSecAll)} s -> ${"%.1f".format(newGapSecAll)} s of silence")
    println("steady decoder, requests worse than libpiper's rule (more gaps, or more silence + 0.1 s a gap): $worseNoiseFree; with +-15% noise, over 50 ms more: $worseCases (at most ${"%.2f".format(worstExtra)} s more -- one pause where libpiper made several short ones)")
    if (coldDiffer != 0) { println("FAIL: without a measured speed a fast decoder no longer streams as libpiper"); failures++ }
    if (laterSound != 0) { println("FAIL: a measured voice's first sound is later than libpiper's"); failures++ }
    if (firstDiffer != 0) { println("FAIL: the first chunk is larger than libpiper's"); failures++ }
    if (bandFailures != 0) failures++
    if (newGapSecAll * 2 > oldGapSecAll || newGapsAll * 10 > oldGapsAll) { println("FAIL: not even half the silence and a tenth of the gaps gone"); failures++ }
    if (worseNoiseFree != 0) { println("FAIL: with a steady decoder some request is worse than with libpiper's rule"); failures++ }
    println(if (failures == 0) "ALL PASS" else "FAILED ($failures)")
    if (failures != 0) kotlin.system.exitProcess(1)
}
