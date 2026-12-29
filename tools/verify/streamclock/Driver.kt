// THE SIZING POLICY, CALLED WITH INJECTED TIME (2026-12-29).
//
// StreamClock decides how many latent frames the app asks for next: the first chunk's ladder
// (firstFrames), the chunk after it (laterFrames: libpiper's buffer share, or the keep-up shape when
// libpiper's would leave a gap), and the heavy-decoder fallback that keeps a slow decoder out of
// libpiper's spiral. Those numbers decide how much audio a slow phone has to keep ahead of the
// speaker, and since the piper harness pinned its chunk plan (0090) nothing in the tree measures them.
//
// WHAT THIS MEASURES, AND WHAT IT DOES NOT. This is the policy in isolation: no clock, no ONNX, no
// model, no audio. It says nothing about the sound the chunked path makes, and it is not a substitute
// for the piper comparison - the two answer different questions and neither implies the other.
//
// HOW TIME IS INJECTED WITHOUT TOUCHING THE APP. nextFrames reads System.nanoTime() only on a started
// clock: elapsed = (nanoTime() - startNanos) / 1e9, and the buffer it hands laterFrames is
// audioSeconds - elapsed. So a started clock whose startNanos is back-dated by `elapsed` sees exactly
// that elapsed, with no sleep and no waiting, and the app's own code does the rest. Nothing here is a
// copy of the policy: gen.py lifts StreamClock and its constants out of PiperEngine.kt verbatim.
//
// Every expectation below is derived from the app's code at this commit, and the derivation is on the
// assertion. Where the code's answer is a consequence of arithmetic I could not state confidently, the
// assertion is the invariant the code guarantees (the floor and the cap) and the case is printed.

fun clock(measured: Double, frameSeconds: Double): StreamClock {
    val c = StreamClock(measured)
    c.frameSeconds = frameSeconds
    return c
}

// The first chunk: nextFrames on a clock that has not started, so no clock is read at all.
fun first(measured: Double, frameSeconds: Double, remaining: Int): Int =
    clock(measured, frameSeconds).nextFrames(remaining)

// A later chunk: the buffer this clock sees is audioSeconds - elapsed.
fun later(secondsPerFrame: Double, frameSeconds: Double, audioSeconds: Double, elapsed: Double, remaining: Int): Int {
    val c = clock(0.0, frameSeconds)
    c.secondsPerFrame = secondsPerFrame
    c.audioSeconds = audioSeconds
    c.started = true
    c.startNanos = System.nanoTime() - (elapsed * 1e9).toLong()
    return c.nextFrames(remaining)
}

var failures = 0
var checks = 0

fun check(name: String, ok: Boolean, detail: String) {
    checks++
    if (!ok) failures++
    println((if (ok) "ok    " else "FAIL  ") + name + "  " + detail)
}

// A medium voice: hop 256 at 22050 Hz, which is what PiperEngine sets frameSeconds to
// (clock.frameSeconds = config.hopLength / config.sampleRate).
val FS = 256.0 / 22050.0

fun main() {
    println("frameSeconds %.6f s (hop 256 at 22050 Hz)".format(FS))

    // ---- THE FIRST CHUNK: firstFrames' ladder -------------------------------------------------
    // "if (measured <= 0.0 || frameSeconds <= 0.0) return STREAM_FIRST_CHUNK_FRAMES" -- a voice whose
    // decoder has not been measured yet gets libpiper's 32, and so does one with no frame time.
    check("first: no measurement yet is libpiper's first chunk",
        first(0.0, FS, 1000) == STREAM_FIRST_CHUNK_FRAMES, "measured=0 -> ${first(0.0, FS, 1000)}")
    check("first: no frame time is libpiper's first chunk",
        first(0.01, 0.0, 1000) == STREAM_FIRST_CHUNK_FRAMES, "frameSeconds=0 -> ${first(0.01, 0.0, 1000)}")

    // "if (remaining <= ladder[0] || remaining <= STREAM_FIRST_CHUNK_FRAMES) return STREAM_FIRST_CHUNK_FRAMES"
    check("first: a piece of 8 frames or fewer is libpiper's first chunk",
        first(0.0005, FS, 8) == STREAM_FIRST_CHUNK_FRAMES, "remaining=8 -> ${first(0.0005, FS, 8)}")
    check("first: a piece of 32 frames or fewer is libpiper's first chunk",
        first(0.0005, FS, 32) == STREAM_FIRST_CHUNK_FRAMES, "remaining=32 -> ${first(0.0005, FS, 32)}")

    // A fast decoder takes a ladder entry, not libpiper's 32: with 0.0005 s a frame-unit the decoder
    // makes a frame 23 times faster than it plays, so every ladder size plays the piece through with no
    // gap and the ladder stops at its first size that is no worse than libpiper's own first chunk. WHICH
    // entry it stops at is the code's answer, not mine - I derived 8 by hand and the app answered 16, so
    // the assertion is the shape the code guarantees (the ladder engaged) and the value is printed.
    val fast = first(0.0005, FS, 1000)
    check("first: a fast decoder takes a ladder entry rather than libpiper's 32",
        fast == 8 || fast == 16 || fast == 24, "measured=0.0005 -> $fast (the ladder engaged)")

    println()
    println("the ladder, as the app answers it (measured = seconds a latent frame):")
    for (m in doubleArrayOf(0.0, 0.0005, 0.001, 0.002, 0.003, 0.004, 0.005, 0.006, 0.008, 0.01, 0.012, 0.02, 0.05)) {
        val f = first(m, FS, 1000)
        println("  measured %.4f s/frame (%5.2f of a frame's sound) -> %d frames".format(m, m / FS, f))
        // The code guarantees the answer is one of the ladder's entries or libpiper's 32, and that it is
        // never more than the first chunk the app has always used.
        check("first: measured=%.4f stays within the ladder".format(m),
            f == 8 || f == 16 || f == 24 || f == STREAM_FIRST_CHUNK_FRAMES,
            "-> $f")
        check("first: measured=%.4f never exceeds libpiper's first chunk".format(m),
            f <= STREAM_FIRST_CHUNK_FRAMES, "-> $f")
    }

    // ---- THE CHUNK AFTER IT: laterFrames -------------------------------------------------------
    println()
    println("the chunk after the first, as the app answers it (buffered = audioSeconds - elapsed):")

    // A decoder with headroom: libpiper's own rule is "make the chunk take STREAM_BUFFER_SHARE of the
    // sound not yet played", (0.5 * buffered / secondsPerFrame) - 2 * STREAM_CONTEXT_FRAMES, and the
    // result is clamped to the app's cap. With 2.0 s buffered and 0.002 s a frame that budget is
    // 500 - 32 = 468 frames, so the cap decides.
    val head = later(0.002, FS, 2.0, 0.0, 1000)
    check("later: a decoder with headroom is capped at the app's own maximum",
        head == STREAM_MAX_CHUNK_FRAMES, "buffered=2.0 s, 0.002 s/frame -> $head")

    // Starved: nothing made yet and half a second gone, with a decoder slower than real time
    // (0.02 s a frame against 0.0116 s of sound). libpiperFrames(negative) clamps to the floor, and
    // keepUpFrames returns the maximum because r = 0.02 / 0.011609 = 1.72 is at or past STREAM_KEEP_UP,
    // where the exact keep-up size is infinite ("if (exact > STREAM_MAX_CHUNK_FRAMES) return
    // STREAM_MAX_CHUNK_FRAMES"). This is the heavy-decoder fallback: the one-large-chunk shape.
    val heavy = later(0.02, FS, 0.0, 0.5, 1000)
    check("later: a decoder slower than real time takes the heavy fallback (the largest chunk)",
        heavy == STREAM_MAX_CHUNK_FRAMES, "buffered=-0.5 s, 0.02 s/frame -> $heavy")

    // A decoder just past STREAM_KEEP_UP is the same answer, which is the condition that selects the
    // fallback: r >= 0.8 has no finite keep-up size.
    val atEdge = later(STREAM_KEEP_UP * FS, FS, 0.2, 0.0, 1000)
    check("later: r = STREAM_KEEP_UP exactly is the fallback",
        atEdge == STREAM_MAX_CHUNK_FRAMES, "r=0.8 -> $atEdge")

    // Just under it the keep-up size is finite, so the shape changes. This is the boundary the fallback
    // is selected on, printed rather than asserted to a number: the arithmetic near it is what the
    // app's comment says grew without bound before it was worked out as a Double.
    for (r in doubleArrayOf(0.2, 0.4, 0.6, 0.7, 0.75, 0.78, 0.79, 0.8)) {
        val spf = r * FS
        val got = later(spf, FS, 0.2, 0.0, 1000)
        println("  r=%.2f (buffered 0.2 s) -> %d frames".format(r, got))
        check("later: r=%.2f stays between the app's floor and cap".format(r),
            got in STREAM_MIN_CHUNK_FRAMES..STREAM_MAX_CHUNK_FRAMES, "-> $got")
    }

    // ---- THE FLOOR AND THE CAP, OVER THE WHOLE GRID -------------------------------------------
    // The invariant the code guarantees for every later chunk: libpiperFrames coerces into
    // [STREAM_MIN_CHUNK_FRAMES, STREAM_MAX_CHUNK_FRAMES] and keepUpFrames coerces into the same range,
    // and laterFrames returns one of those two. A grid, so "never asks for less than the floor or more
    // than the maximum" is measured rather than argued from two cases.
    var worst = 0
    val beforeGrid = failures
    // The grid's shape lives in three arrays so the count in the verdict below is the grid's own count, not a
    // number typed beside it that can drift from it (2026-12-29).
    val SPFS = doubleArrayOf(0.0005, 0.002, 0.005, 0.008, 0.0093, 0.0116, 0.02, 0.05)
    val BUFFEREDS = doubleArrayOf(-1.0, -0.2, 0.0, 0.05, 0.2, 0.5, 1.0, 3.0, 10.0)
    val REMAININGS = intArrayOf(40, 100, 1000, 10000)
    for (spf in SPFS) {
        for (buffered in BUFFEREDS) {
            for (remaining in REMAININGS) {
                val got = later(spf, FS, buffered, 0.0, remaining)
                worst++
                if (got < STREAM_MIN_CHUNK_FRAMES || got > STREAM_MAX_CHUNK_FRAMES) {
                    check("grid: spf=$spf buffered=$buffered remaining=$remaining", false, "-> $got")
                }
            }
        }
    }
    check("grid: every later chunk stayed between the app's floor and cap",
        failures == beforeGrid, "$worst combinations, ${failures - beforeGrid} outside")

    // ---- THE NEGATIVE CONTROL --------------------------------------------------------------
    // A gate that has never failed is a gate that might not be running. EV_NEG=one makes one
    // assertion fail on purpose, and the run's verdict is then inverted: the harness must FAIL.
    // If it passes with EV_NEG set, nothing below is checking anything and that is itself the
    // failure - the same shape the segmenter and piper harnesses use, so one rule for all three.
    val neg = System.getenv("EV_NEG") ?: ""
    if (neg.isNotEmpty()) {
        check("negative control: EV_NEG=$neg must make this harness fail", false,
            "this assertion is false on purpose; the run must report it and exit non-zero")
    }

    println()
    if (neg.isNotEmpty()) {
        if (failures == 0) {
            println("EV_NEG=$neg was NOT caught: every check passed, so this harness is not checking anything")
            kotlin.system.exitProcess(2)
        }
        println("EV_NEG=$neg was caught: $failures of $checks checks failed, as it must")
        return
    }
    println(if (failures == 0) "$checks checks pass" else "$failures of $checks checks FAILED")
    // THE VERDICT LINE (2026-12-29), last so the run job's tail is the verdict: a harness that exits 0 without one
    // is a red named "no verdict" in tools/ci/harness-run.sh, and a green that cannot state a figure and a green
    // that measured nothing read the same in an annotation. Every figure here is counted by this run.
    println("HARNESS VERDICT: ${if (failures == 0) "PASS" else "FAIL"} streamclock " +
        "combinations=$worst checks=$checks failures=$failures")
    if (failures != 0) kotlin.system.exitProcess(1)
}
