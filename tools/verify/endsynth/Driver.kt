// THE END OF AN UTTERANCE, PROVEN WITHOUT A PHONE (2026-12-27, piper #82 / INVARIANTS #73).
//
// The ordering under test: endSynthesis answers the client (finishCallback -> callback.done()) and
// THEN releases the synthesis thread (the synchronized block that marks endedByEngine and notifies).
// AOSP's SynthesisToFileOutputStreamSpeechItem closes its FileOutputStream as the last statement of
// playImpl, i.e. the moment our onSynthesizeText returns, and FileSynthesisCallback.closeFile() only
// drops its own reference - so if the thread is released first, done() writes the WAV header into a
// closed channel, throws ClosedChannelException, and the framework returns ERROR without
// dispatchOnSuccess: the client waits for an onDone that never comes.
//
// WHAT THIS FILE IS. gen.py lifts finishCallback, endSynthesis, unlockSynthesis and the tail of
// onSynthesizeText out of EasyVoiceTtsService.kt. This file supplies everything they touch and the
// two AOSP callback classes, with AOSP's own class NAMES - the app branches on
// `callback.javaClass.simpleName == "FileSynthesisCallback"`, so the names are part of the input,
// not decoration. The channel is a real java.nio.channels.FileChannel over a real file, so
// position(0) on a closed channel really throws.
//
// HOW THE ORDER IS FORCED TO BE DECIDABLE. Two threads race in the device; a harness that raced
// them would pass sometimes and fail sometimes, and a control that fails sometimes proves nothing.
// So the fake done() takes the worst schedule the device can produce and makes it certain: if the
// synthesis thread has ALREADY been released when the answer begins (Svc.isStopped, which the
// release sets in the same block as the notify), done() waits for that thread to reach its close
// before it touches the channel. Answer-first, that condition is false by construction and nothing
// waits; release-first, the close has provably landed before the header write, every run.
//
// WHAT THIS DOES NOT PROVE. That AOSP closes the stream when onSynthesizeText returns. That is an
// assumption about the platform, and the emulator test PiperSpeakTest:t4c is the only thing that
// checks it (docs/CODE_NOTES.md, "the callback is answered before the synthesis thread is released").
// This harness protects the ORDER. If AOSP ever changed, this harness would stay green and t4c would
// go red - which is why neither replaces the other.
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

// ---- the app's symbols, as stubs -------------------------------------------------------------
// NONE OF THESE CAN CHANGE THE ORDER the harness is about: the engine pool is empty (the deferred
// release loop runs zero times), the deferred recovery and teardown are null, and the logger,
// InAppVoices and TextToSpeech are names only.

object TextToSpeech {
    const val SUCCESS = 0
    const val ERROR = -1
    const val ERROR_INVALID_REQUEST = -2
    const val ERROR_SYNTHESIS = -3
    const val ERROR_SERVICE = -4
    const val ERROR_OUTPUT = -5
}

interface SynthesisCallback {
    fun start(sampleRateInHz: Int, audioFormat: Int, channelCount: Int): Int
    fun audioAvailable(buffer: ByteArray, offset: Int, length: Int): Int
    fun done(): Int
    fun error(errorCode: Int): Int
    fun hasStarted(): Boolean
    fun hasFinished(): Boolean
}

object EasyVoiceLogger {
    const val TAG = "EasyVoice"
    fun info(tag: String, msg: String) {}
    fun error(tag: String, msg: String) {}
    fun debug(tag: String, msg: () -> String) {}
}

// STAND-IN, NOT THE APP'S FILE (2026-12-30): the real InAppVoices.kt is NOT executed by this harness. This object is
// what this harness's lifted code calls, and it is here so that code compiles. A stand-in carrying the real file's
// name is how a reader comes to believe the real file is covered - there were six of these on 2026-12-29 and eight on
// 2026-12-30, and nothing said so - so tools/ci/standins.sh now fails any harness that declares one without this line.
object InAppVoices {
    fun isInApp(pkg: String): Boolean = false
}

class Wrapper(val rawPkg: String) {
    var releaseWanted = false
}

val enginePool = java.util.concurrent.CopyOnWriteArrayList<Wrapper>()
var recoverAfterSentence: String? = null

class EngineWrapper(val rawPkg: String) {
    var tts: Any? = null
    var state = 0
    fun stop() {}
    fun shutdown() {}
    fun forgetClientState() {}
}

var stuckAfterSentence: EngineWrapper? = null

fun releaseHeldEngine(pkg: String, why: String): Boolean = true
// THE REBUILD 0178 ADDED AT THE RELEASE (2026-12-30): the app now calls restoreEngine right after a release, so the lift
// names it and this stand-in is what provides it. It records nothing and does nothing - endsynth's subject is the end of
// an utterance, not the client's lifecycle - but a lift that names something nothing provides is a build failure, which
// is exactly how this was found: "/tmp/ev-verify-endsynth/Svc.kt:83:23: unresolved reference 'restoreEngine'".
fun restoreEngine(pkg: String, why: String, viaSystem: Boolean = false, quiet: Boolean = false) { }
fun onMainThread(block: () -> Unit) { block() }
fun recoverEngineNotReadyMain(rawPkg: String) {}

// THE ONE HOOK gen.py INSERTS, immediately before the lifted syncLock.wait(): the driver must know
// the synthesis thread is parked before the engine's end can arrive, or the notify is issued with no
// waiter and the harness hangs on a lost wakeup instead of testing anything.
object Ev {
    @Volatile private var parked = CountDownLatch(1)
    fun newUtterance() { parked = CountDownLatch(1) }
    fun parked() { parked.countDown() }
    fun awaitParked(ms: Long): Boolean = parked.await(ms, TimeUnit.MILLISECONDS)
}

// ---- what happened, recorded once per case ----------------------------------------------------
class Obs {
    private val seq = AtomicLong()
    val errors: MutableList<Int> = Collections.synchronizedList(ArrayList<Int>())
    @Volatile var answers = 0
    @Volatile var answerInFlight = false
    @Volatile var closeDuringAnswer = false
    @Volatile var answerFailed: Throwable? = null
    @Volatile var doneResult = Int.MIN_VALUE
    @Volatile var answerExitSeq = -1L
    @Volatile var closeSeq = -1L
    // THE THREAD THE FRAMEWORK CLOSES ON: the synthesis thread. An answer running ON it cannot be overtaken by the
    // close, because the close is what happens after our method returns; an answer on any other thread can be.
    @Volatile var synthesisThread: Thread? = null
    private val closed = CountDownLatch(1)

    fun answerEnter() { answerInFlight = true; answers++; seq.incrementAndGet() }
    fun answerExit() { answerExitSeq = seq.incrementAndGet(); answerInFlight = false }
    fun answerFailed(ex: Throwable) { answerFailed = ex }
    fun close(ch: FileChannel) {
        if (answerInFlight) closeDuringAnswer = true
        closeSeq = seq.incrementAndGet()
        ch.close()
        closed.countDown()
    }
    fun awaitClose(ms: Long): Boolean = closed.await(ms, TimeUnit.MILLISECONDS)
    // THE RELEASE HAS BEEN ISSUED: isStopped is set in the same synchronized block as the notify, so
    // this is exact - not "the thread has woken up", which is the race itself.
    fun releaseIssued(): Boolean = Svc.isStopped
    fun awaitRelease(ms: Long) {
        val end = System.nanoTime() + ms * 1_000_000
        while (!releaseIssued() && System.nanoTime() < end) Thread.yield()
    }
}

// ---- AOSP's two callbacks, by their own names -------------------------------------------------
// FileSynthesisCallback: audio goes to the channel as it arrives; done() sets mDone first (AOSP does,
// under mStateLock) and THEN seeks to 0 and writes the 44-byte header, outside that lock - which is
// the write that a closed channel turns into ClosedChannelException.
class FileSynthesisCallback(private val ch: FileChannel, private val obs: Obs) : SynthesisCallback {
    private var started = false
    private var doneFlag = false
    private var status = TextToSpeech.SUCCESS
    private var rate = 0

    override fun start(sampleRateInHz: Int, audioFormat: Int, channelCount: Int): Int {
        if (audioFormat != 2 || channelCount != 1) return TextToSpeech.ERROR_OUTPUT
        if (started) return TextToSpeech.ERROR_INVALID_REQUEST
        started = true
        rate = sampleRateInHz
        return TextToSpeech.SUCCESS
    }

    override fun audioAvailable(buffer: ByteArray, offset: Int, length: Int): Int {
        if (!started || doneFlag) return TextToSpeech.ERROR_INVALID_REQUEST
        ch.write(ByteBuffer.wrap(buffer, offset, length))
        return TextToSpeech.SUCCESS
    }

    override fun done(): Int {
        obs.answerEnter()
        try {
            // mDone FIRST, UNDER THE LOCK, as AOSP's FileSynthesisCallback does: the header write
            // below happens outside it, and hasFinished() is already true while that write is in
            // flight. The framework's own safety net (playImpl's `if (hasStarted() && !hasFinished())
            // done()`) therefore does not answer a second time.
            synchronized(this) {
                if (doneFlag) return TextToSpeech.ERROR_INVALID_REQUEST
                doneFlag = true
            }
            // THE WORST SCHEDULE, MADE CERTAIN: released first means the close has landed before
            // this answer touches the channel. Answer-first means this is false and nothing waits.
            if (obs.releaseIssued() && Thread.currentThread() !== obs.synthesisThread &&
                !obs.awaitClose(10000)) obs.answerFailed(IllegalStateException("the released synthesis thread never closed the stream"))
            try {
                ch.position(0)
                ch.write(ByteBuffer.wrap(wavHeader(rate)))
            } catch (ex: java.io.IOException) {
                obs.answerFailed(ex)
                obs.doneResult = TextToSpeech.ERROR
                return TextToSpeech.ERROR
            }
            obs.doneResult = status
            return status
        } finally {
            obs.answerExit()
        }
    }

    override fun error(errorCode: Int): Int {
        status = errorCode
        obs.errors.add(errorCode)
        return TextToSpeech.SUCCESS
    }

    override fun hasStarted(): Boolean = started
    override fun hasFinished(): Boolean = doneFlag
}

// PlaybackSynthesisCallback: done() only enqueues, so the ordering cannot hurt it. It is here to
// show the harness is not simply red about everything, and that the mark still answers a playback
// client exactly once.
class PlaybackSynthesisCallback(private val obs: Obs) : SynthesisCallback {
    private var started = false
    private var doneFlag = false
    private var status = TextToSpeech.SUCCESS

    override fun start(sampleRateInHz: Int, audioFormat: Int, channelCount: Int): Int {
        if (started) return TextToSpeech.ERROR_INVALID_REQUEST
        started = true
        return TextToSpeech.SUCCESS
    }

    override fun audioAvailable(buffer: ByteArray, offset: Int, length: Int): Int {
        if (!started || doneFlag) return TextToSpeech.ERROR_INVALID_REQUEST
        return TextToSpeech.SUCCESS
    }

    override fun done(): Int {
        obs.answerEnter()
        try {
            if (doneFlag) return TextToSpeech.ERROR_INVALID_REQUEST
            doneFlag = true
            obs.doneResult = status
            return status
        } finally {
            obs.answerExit()
        }
    }

    override fun error(errorCode: Int): Int {
        status = errorCode
        obs.errors.add(errorCode)
        return TextToSpeech.SUCCESS
    }

    override fun hasStarted(): Boolean = started
    override fun hasFinished(): Boolean = doneFlag
}

// AOSP's addWavHeader, 44 bytes, little-endian.
fun wavHeader(sampleRate: Int): ByteArray {
    val b = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
    b.put("RIFF".toByteArray(Charsets.US_ASCII)); b.putInt(0)
    b.put("WAVE".toByteArray(Charsets.US_ASCII))
    b.put("fmt ".toByteArray(Charsets.US_ASCII)); b.putInt(16)
    b.putShort(1); b.putShort(1)
    b.putInt(sampleRate); b.putInt(sampleRate * 2)
    b.putShort(2); b.putShort(16)
    b.put("data".toByteArray(Charsets.US_ASCII)); b.putInt(0)
    return b.array()
}

class Report {
    var fails = 0
    var cases = 0
    var casesWrong = 0
    private var thisCase = 0
    fun case(block: () -> Unit) {
        cases++
        thisCase = fails
        block()
        if (fails != thisCase) casesWrong++
    }
    fun fail(msg: String) {
        fails++
        if (fails <= 12) println("FAIL " + msg)
    }
}

// THE RESET the app performs at the top of onSynthesizeText, on the fields this lift carries: an
// utterance starts with neither flag set and no mark left by the utterance before.
fun resetUtterance() {
    Ev.newUtterance()
    Svc.isStopped = false
    Svc.isFlushed = false
    Svc.endedByEngine = null
    Svc.callbackCarriesAudio = false
    Svc.stoppedByClient = false
}

val AUDIO = ByteArray(1600) { (it and 0xFF).toByte() }

// THE FILE CLIENT: the case piper #82 lost. audio arrives, the engine says the sentence ended, and
// AOSP closes the stream the moment our method returns.
fun fileCase(r: Report, round: Int, base: File, started: Boolean, spoken: Boolean) {
    val tag = "file started=$started spoken=$spoken #$round"
    val f = File(base, "out-$round.wav")
    resetUtterance()
    val obs = Obs()
    val fos = FileOutputStream(f)
    val cb = FileSynthesisCallback(fos.channel, obs)
    val synthesis = Thread {
        obs.synthesisThread = Thread.currentThread()
        if (started) {
            cb.start(22050, 2, 1)
            cb.audioAvailable(AUDIO, 0, AUDIO.size)
            Svc.callbackCarriesAudio = true
        }
        Svc.tail(cb) // the park, the mark-and-clear, the tail's own answer
        // AOSP's SynthesisToFileOutputStreamSpeechItem, after onSynthesizeText returns: the safety
        // net first, then the stream closes - the last statement of playImpl.
        if (cb.hasStarted() && !cb.hasFinished()) cb.done()
        obs.close(fos.channel)
    }
    synthesis.start()
    if (!Ev.awaitParked(10000)) { r.fail("$tag: the synthesis thread never reached its park"); return }
    Svc.endSynthesis(cb, "$round")
    if (!obs.awaitClose(10000)) { r.fail("$tag: the stream never closed"); return }
    synthesis.join(10000)

    if (obs.closeDuringAnswer) r.fail("$tag: the stream closed while an answer was in flight")
    if (obs.answerFailed != null) r.fail("$tag: the answer failed: " + obs.answerFailed)
    // AOSP's done() returns the callback's own status: SUCCESS when the sound went into the file,
    // and the -5 finishCallback set when it did not.
    val wantDone = if (started) TextToSpeech.SUCCESS else TextToSpeech.ERROR_OUTPUT
    if (obs.doneResult != wantDone) r.fail("$tag: done() answered " + obs.doneResult + ", not " + wantDone)
    if (obs.answers != 1) r.fail("$tag: the client was answered " + obs.answers + " times")
    if (obs.answerExitSeq < 0) r.fail("$tag: no answer completed")
    if (obs.closeSeq < obs.answerExitSeq) r.fail("$tag: the close landed before the answer finished (close " +
        obs.closeSeq + ", answer " + obs.answerExitSeq + ")")
    if (Svc.endedByEngine != null) r.fail("$tag: the mark was left behind")
    if (!Svc.isStopped) r.fail("$tag: the synthesis thread was never released")

    val bytes = f.readBytes()
    if (started) {
        if (bytes.size != AUDIO.size) r.fail("$tag: the file is " + bytes.size + " bytes, not " + AUDIO.size)
        else {
            val h = wavHeader(22050)
            for (i in 0 until 44) if (bytes[i] != h[i]) { r.fail("$tag: no WAV header at byte $i"); break }
            for (i in 44 until AUDIO.size) if (bytes[i] != AUDIO[i]) { r.fail("$tag: the audio at byte $i was lost"); break }
        }
        if (obs.errors.isNotEmpty()) r.fail("$tag: a file client that spoke was told errors " + obs.errors)
    } else {
        // NOTHING SPOKE: the file client is told -5 (no audio went into its file) and then done(),
        // never -3, and never silence. done() still writes the header, so the close still matters.
        if (obs.errors.size != 1 || obs.errors[0] != TextToSpeech.ERROR_OUTPUT) r.fail("$tag: the client was told " + obs.errors + ", not just " + TextToSpeech.ERROR_OUTPUT)
        val h = wavHeader(0)
        if (bytes.size < 44) r.fail("$tag: the file is " + bytes.size + " bytes, shorter than a header")
        else for (i in 0 until 4) if (bytes[i] != h[i]) { r.fail("$tag: no WAV header at byte $i"); break }
    }
    f.delete()
}

// THE PLAYBACK CLIENT: done() only enqueues, so the order cannot hurt it - and it must still be
// answered exactly once, by the answer and not by the tail's -3.
fun playbackCase(r: Report, round: Int) {
    val tag = "playback #$round"
    resetUtterance()
    val obs = Obs()
    val cb = PlaybackSynthesisCallback(obs)
    val synthesis = Thread {
        obs.synthesisThread = Thread.currentThread()
        cb.start(22050, 2, 1)
        cb.audioAvailable(AUDIO, 0, AUDIO.size)
        Svc.callbackCarriesAudio = true
        Svc.tail(cb)
        if (cb.hasStarted() && !cb.hasFinished()) cb.done()
    }
    synthesis.start()
    if (!Ev.awaitParked(10000)) { r.fail("$tag: the synthesis thread never reached its park"); return }
    Svc.endSynthesis(cb, "$round")
    obs.awaitRelease(10000)
    synthesis.join(10000)
    if (obs.answers != 1) r.fail("$tag: the client was answered " + obs.answers + " times")
    if (obs.errors.isNotEmpty()) r.fail("$tag: a playback client that spoke was told " + obs.errors)
    if (obs.doneResult != TextToSpeech.SUCCESS) r.fail("$tag: done() answered " + obs.doneResult)
    if (Svc.endedByEngine != null) r.fail("$tag: the mark was left behind")
}

// THE TAIL'S OWN ANSWER: an utterance that was STOPPED rather than ended. unlockSynthesis releases the
// synthesis thread and nothing answers the client from outside, so the tail is the only answer - exactly
// once, done() for a client that spoke and -5 then done() for one that never started. It is also the one
// path where an answer legitimately runs ON the synthesis thread, after the release.
fun stoppedCase(r: Report, round: Int, base: File, started: Boolean) {
    val tag = "stopped started=$started #$round"
    val f = File(base, "stop-$round.wav")
    resetUtterance()
    val obs = Obs()
    val fos = FileOutputStream(f)
    val cb = FileSynthesisCallback(fos.channel, obs)
    val synthesis = Thread {
        obs.synthesisThread = Thread.currentThread()
        if (started) {
            cb.start(22050, 2, 1)
            cb.audioAvailable(AUDIO, 0, AUDIO.size)
            Svc.callbackCarriesAudio = true
        }
        Svc.tail(cb)
        if (cb.hasStarted() && !cb.hasFinished()) cb.done()
        obs.close(fos.channel)
    }
    synthesis.start()
    if (!Ev.awaitParked(10000)) { r.fail("$tag: the synthesis thread never reached its park"); return }
    Svc.unlockSynthesis("$round")
    if (!obs.awaitClose(10000)) { r.fail("$tag: the stream never closed"); return }
    synthesis.join(10000)
    if (obs.answers != 1) r.fail("$tag: the tail answered the client " + obs.answers + " times, not once")
    if (obs.answerFailed != null) r.fail("$tag: the answer failed: " + obs.answerFailed)
    if (obs.closeDuringAnswer) r.fail("$tag: the stream closed while an answer was in flight")
    val wantDone = if (started) TextToSpeech.SUCCESS else TextToSpeech.ERROR_OUTPUT
    if (obs.doneResult != wantDone) r.fail("$tag: done() answered " + obs.doneResult + ", not " + wantDone)
    if (started && obs.errors.isNotEmpty()) r.fail("$tag: a client that spoke was told " + obs.errors)
    if (!started && (obs.errors.size != 1 || obs.errors[0] != TextToSpeech.ERROR_OUTPUT))
        r.fail("$tag: the client was told " + obs.errors + ", not just " + TextToSpeech.ERROR_OUTPUT)
    if (Svc.endedByEngine != null) r.fail("$tag: a mark was left behind by an utterance no engine ended")
    f.delete()
}

fun main(args: Array<String>) {
    val rounds = args.getOrNull(0)?.toInt() ?: 200
    val base = File(System.getProperty("java.io.tmpdir"), "ev-endsynth-" + ProcessHandle.current().pid())
    base.mkdirs()
    val r = Report()
    for (i in 0 until rounds) r.case { fileCase(r, i, base, started = true, spoken = true) }
    for (i in 0 until rounds) r.case { fileCase(r, rounds + i, base, started = false, spoken = true) }
    for (i in 0 until rounds) r.case { playbackCase(r, i) }
    for (i in 0 until rounds) r.case { stoppedCase(r, i, base, started = true) }
    for (i in 0 until rounds) r.case { stoppedCase(r, rounds + i, base, started = false) }
    base.deleteRecursively()
    println("cases: " + r.cases + " (an ended utterance: a file client that spoke, a file client that did not, a " +
        "playback client; a stopped utterance: a file client that spoke, a file client that did not), " +
        "cases wrong " + r.casesWrong + ", checks failed " + r.fails)
    println("RESULT fails=" + r.fails + " cases=" + r.cases + " wrong=" + r.casesWrong)
    // A VERDICT LINE ON BOTH COLOURS, WITH FIGURES (2026-12-27). tools/ci/harness-run.sh quotes this
    // line and nothing else, and a red that states no number cannot be baselined or attributed.
    if (r.fails != 0) {
        println("HARNESS VERDICT: FAIL endsynth fails=" + r.fails + " cases=" + r.cases + " wrong=" + r.casesWrong)
        kotlin.system.exitProcess(1)
    }
    println("HARNESS VERDICT: PASS endsynth fails=0 cases=" + r.cases + " wrong=0")
}
