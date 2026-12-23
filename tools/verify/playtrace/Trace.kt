// THE PLAYBACK TRACE, ASSERTED (2026-12-23). See run.sh for what this proves and for
// the one number it cannot: "write blocked" needs a write that holds the thread for
// time, and the fake defers the thread instead of moving the clock inside the write.

class TraceListener : UtteranceProgressListener() {
    val events = ArrayList<String>()
    override fun onStart(id: String) { events.add("start $id") }
    override fun onDone(id: String) { events.add("done $id") }
    @Deprecated("Deprecated in Java") override fun onError(id: String) { events.add("error $id") }
}

class TraceItem(override val order: Long, override val id: String,
                override val listener: UtteranceProgressListener,
                override val speed: Float = 1f) : InAppPlayer.Item {
    override val attributes = AudioAttributes()
    override val pitch = 1f
    override val volume = 1f
    @Volatile override var released = true
    @Volatile override var cancelled = false
}

private var failures = 0

private fun check(what: String, ok: Boolean, detail: String) {
    if (ok) println("ok    $what ($detail)") else { failures++; println("FAIL  $what ($detail)") }
}

private fun play(rate: Int, pieces: List<Pair<Double, Int>>, endAt: Double): String {
    Clock.reset(); EasyVoiceLogger.infos.clear(); EasyVoiceLogger.errors.clear(); AudioTrack.all.clear()
    val p = InAppPlayer("playtrace")
    val item = TraceItem(1L, "u1", TraceListener())
    for ((t, samples) in pieces) Clock.at(t) { p.play(item, rate, ShortArray(samples) { 1 }) }
    Clock.at(endAt) { p.end(item) }
    val idle = Clock.runUntilIdle()
    check("the clock drains", idle, "events left: ${if (idle) "none" else "some"}")
    p.release()
    check("no error was logged", EasyVoiceLogger.errors.isEmpty(), EasyVoiceLogger.errors.joinToString("; "))
    return EasyVoiceLogger.infos.lastOrNull() ?: run {
        failures++; println("FAIL  the trace reported nothing"); ""
    }
}

private fun num(line: String, re: Regex, what: String): Int {
    val m = re.find(line) ?: run { failures++; println("FAIL  the trace has no $what: $line"); return -1 }
    return m.groupValues[1].toInt()
}

fun frames(line: String): Int =
    Regex("buffer \\d+ ms \\((\\d+) frames\\)").find(line)?.groupValues?.get(1)?.toInt() ?: -1

fun main() {
    Build.VERSION.SDK_INT = 31
    val buffer = Regex("buffer (\\d+) ms")
    val bufferFramesRe = Regex("buffer \\d+ ms \\((\\d+) frames\\)")

    // THE FLOOR IS ONE NUMBER IN THE CODE, SO THE EXPECTATION IS COMPUTED FROM IT. A step of
    // the sweep changes BUFFER_FLOOR_MS and nothing in this file, and the check still means
    // "the track's buffer is the floor at this rate" rather than "the number is 100". The
    // frames are computed the way bufferFrames does, and the milliseconds the way the line
    // prints them (whole milliseconds, truncated), so the two are checked separately: a
    // truncation that lost a frame shows up in the frames, not hidden by the rounding.
    fun floorFrames(rate: Int): Int =
        (rate * InAppPlayer.BUFFER_FLOOR_MS / 1000.0).toInt().coerceAtLeast(1)
    fun floorMs(rate: Int): Int =
        (floorFrames(rate).toLong() * 1_000_000_000L / rate / 1_000_000L).toInt()
    val gap = Regex("producer gap max (\\d+) ms")
    val starved = Regex("starved (\\d+) windows")
    val starvedMax = Regex("windows, (\\d+) ms, max (\\d+) ms")
    val underruns = Regex("underruns \\+(\\d+)")
    val pieces = Regex("pieces (\\d+)")
    fun starvedMax(line: String) = Regex("windows, (\\d+) ms")

    val keepsUp = play(16000, listOf(0.0 to 320, 10.0 to 320, 20.0 to 320, 30.0 to 320, 40.0 to 320), 60.0)
    println("keepsUp   $keepsUp")
    check("keepsUp: the buffer is the floor at this rate", num(keepsUp, buffer, "buffer") == floorMs(16000),
        "${floorMs(16000)} ms for BUFFER_FLOOR_MS ${InAppPlayer.BUFFER_FLOOR_MS}")
    check("keepsUp: and it is the floor's own frames", frames(keepsUp) == floorFrames(16000),
        "${frames(keepsUp)} frames, the floor is ${floorFrames(16000)}")
    check("keepsUp: pieces were counted", num(keepsUp, pieces, "pieces") >= 1, "${num(keepsUp, pieces, "pieces")} of 5")
    check("keepsUp: the track never starved", num(keepsUp, starved, "starved") == 0, "0 windows")
    check("keepsUp: no underrun", num(keepsUp, underruns, "underruns") == 0, "+0")
    check("keepsUp: no gap longer than the buffer", num(keepsUp, gap, "gap") <= num(keepsUp, buffer, "buffer"),
        "${num(keepsUp, gap, "gap")} ms against a ${num(keepsUp, buffer, "buffer")} ms buffer")

    val pause = play(16000, listOf(0.0 to 320, 300.0 to 320), 340.0)
    println("pause     $pause")
    check("pause: the track starved", num(pause, starved, "starved") >= 1, "${num(pause, starved, "starved")} windows")
    check("pause: the track underran", num(pause, underruns, "underruns") >= 1, "+${num(pause, underruns, "underruns")}")
    // The gap counts arrivals while the chunk is the playing one, so a chunk whose
    // only earlier piece was queued before it started reports no gap at all: the
    // starvation window is what answers "who was late" there, and it did.
    check("pause: the window is the whole empty time", num(pause, starvedMax(pause), "window") >= 290, "${num(pause, starvedMax(pause), "window")} ms")

    val big = play(16000, listOf(0.0 to 1600), 200.0)
    println("bigPiece  $big")
    check("bigPiece: the track never starved", num(big, starved, "starved") == 0, "0 windows")
    check("bigPiece: no underrun", num(big, underruns, "underruns") == 0, "+0")

    // A CHUNK WHOSE SOUND ARRIVED BEFORE IT STARTED IS SILENT ABOUT THE PRODUCER, and
    // the line must not be read as a healthy one. Every piece here is handed over at
    // t=0, before the track starts, so the trace records no arrival, no gap and no
    // dispatch: pieces 0, samples 0. The starvation and underrun counts are still
    // measured - they are the track's - but the producer side of the line says nothing.
    // This is asserted rather than assumed, because a sweep line that looks like a pass
    // and measured nothing is the trap that costs a whole measurement run.
    val queuedAhead = play(16000, listOf(0.0 to 320, 0.0 to 320, 0.0 to 320), 60.0)
    println("queuedAhead $queuedAhead")
    check("queuedAhead: the producer side of the line is empty", num(queuedAhead, pieces, "pieces") == 0, "pieces 0")
    check("queuedAhead: and the track still reports no starvation", num(queuedAhead, starved, "starved") == 0, "0 windows")

    val other = play(22050, listOf(0.0 to 441, 10.0 to 441), 60.0)
    println("otherRate $other")
    check("otherRate: the line carries the voice's own rate", other.contains("22050 Hz"), other.take(40))
    check("otherRate: its buffer is the floor at that rate", num(other, buffer, "buffer") == floorMs(22050),
        "${floorMs(22050)} ms for BUFFER_FLOOR_MS ${InAppPlayer.BUFFER_FLOOR_MS}")
    check("otherRate: and it is the floor's own frames at 22050", frames(other) == floorFrames(22050),
        "${frames(other)} frames, the floor is ${floorFrames(22050)}")

    println(if (failures == 0) "the playback trace says what it claims: all checks passed" else "$failures checks failed")
    if (failures != 0) throw IllegalStateException("$failures checks failed")
}
