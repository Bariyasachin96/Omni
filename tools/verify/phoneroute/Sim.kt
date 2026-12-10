// Drives the REAL PhoneSpeakerRoute.kt (run.sh copies the tree's, or HEAD's,
// beside these files) through random histories on the AudioDeviceBroker model in
// FakeMedia.kt, Android 13 to 16, and checks what the owner hears:
//   held      each time the screen reader starts a sentence (its engine's
//             accessibility player starts) with the switch on, Bluetooth media
//             connected, no call or voice chat (mode NORMAL), no other app in a
//             voice session, and -- from Android 15 -- the empty player counted
//             as playing, Android's communication device is the phone speaker;
//   no fight  the request is never made again while a call or voice chat holds
//             the route or another app is in a voice session;
//   settles   every event settles (no endless round of callbacks), each event
//             makes the request again at most once, and an idle phone (time
//             passing, no sentence) never makes it again;
//   one keeper at most one empty player is alive.
// Prints the counts; run.sh compares the tree's against HEAD's and the negatives.
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.Broker
import android.media.MediaRecorder
import android.media.Player
import android.media.Q
import android.media.Recording
import com.sachinbaria.easyvoice.EasyVoiceLogger
import com.sachinbaria.easyvoice.EasyVoiceTtsService
import com.sachinbaria.easyvoice.PhoneSpeakerRoute

class AppContext : Context() {
    val am = AudioManager()
    @Suppress("UNCHECKED_CAST")
    override fun <T> systemService(c: Class<T>): T? = if (c == AudioManager::class.java) am as T else null
}

const val TELECOM = 1000
const val READER = 200   // the screen reader's engine (its accessibility player)
val OTHERS = intArrayOf(301, 302, 303)

class Other(val uid: Int) { val cb = Any() }

fun resetRoute() {
    for (name in listOf("requested", "watching")) try {
        val f = PhoneSpeakerRoute::class.java.getDeclaredField(name); f.isAccessible = true; f.setBoolean(null, false)
    } catch (_: NoSuchFieldException) {}
    for (name in listOf("appContext", "keeper", "watch")) try {
        val f = PhoneSpeakerRoute::class.java.getDeclaredField(name); f.isAccessible = true; f.set(null, null)
    } catch (_: NoSuchFieldException) {}
}

var held = 0; var notHeld = 0; var fights = 0; var unsettled = 0; var doubleAsks = 0; var idleAsks = 0
var keeperLeaks = 0; var checks = 0; var reasks = 0; var heldExcused = 0; var overrides = 0; var askThenTalk = 0
var uncountedChecks = 0; var uncountedHeld = 0
val notHeldExamples = ArrayList<String>()

fun otherVoice(uid: Int) = Broker.players.any { it.uid == uid && it.started && it.usage == AudioAttributes.USAGE_VOICE_COMMUNICATION } ||
    Broker.recordings.any { it.uid == uid && it.source == MediaRecorder.AudioSource.VOICE_COMMUNICATION }
fun anyOtherVoice() = (OTHERS.toList() + TELECOM).any { otherVoice(it) }

fun reasksIn(lines: List<String>) = lines.count { it.contains("phone speaker: asked again") }

fun main(args: Array<String>) {
    val histories = args.getOrNull(0)?.toInt() ?: 20000
    val steps = args.getOrNull(1)?.toInt() ?: 60
    val rnd = java.util.Random(20261210L)
    val ctx = AppContext()
    for (h in 0 until histories) {
        val version = intArrayOf(33, 34, 35, 36)[h % 4]
        val counted = (h / 4) % 5 != 0       // one history in five: an OEM that does not count it
        android.os.Build.VERSION.SDK_INT = version
        Q.clear(); Broker.reset(version, counted); resetRoute(); EasyVoiceLogger.lines.clear()
        val others = OTHERS.map { Other(it) }
        val telecomCb = Any()
        var inCall = false
        val readerPlayer = Player(READER, AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
        val trail = ArrayList<String>()
        fun event(name: String, idle: Boolean = false, block: () -> Unit) {
            trail.add(name)
            val before = EasyVoiceLogger.lines.size
            // a fight: made again while someone else talks -- checked at the request
            val fightBefore = fights
            block()
            if (!Q.drain()) unsettled++
            val asked = reasksIn(EasyVoiceLogger.lines.subList(before, EasyVoiceLogger.lines.size))
            reasks += asked
            if (asked > 1) doubleAsks++
            if (idle && asked > 0) idleAsks++
            if (fights != fightBefore && notHeldExamples.size < 5) notHeldExamples.add("FIGHT v$version: " + trail.takeLast(8).joinToString(" > "))
            if (Broker.tracksMade - Broker.tracksReleased > 1) keeperLeaks++
        }
        // Watch every request the route makes: a re-ask while someone talks is a fight.
        Broker.onOurRequest = {
            if (Throwable().stackTrace.any { it.methodName.startsWith("recheck") } &&
                (Broker.mode != AudioManager.MODE_NORMAL || anyOtherVoice())) fights++
        }
        // Start: the switch is on and the service has started.
        EasyVoiceTtsService.phoneSpeakerFlag = true
        event("switch on") { PhoneSpeakerRoute.sync(ctx) }
        if (rnd.nextInt(4) != 0) event("bt on") { Broker.bluetooth(true) }
        for (s in 0 until steps) {
            val o = others[rnd.nextInt(others.size)]
            when (rnd.nextInt(17)) {
                0 -> event("bt on") { Broker.bluetooth(true) }
                1 -> if (rnd.nextInt(3) == 0) event("bt off") { Broker.bluetooth(false) }
                2 -> {
                    event("${o.uid} asks earpiece") { Broker.add(o.cb, o.uid, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, false) }
                    // An app asks for its device just before it talks (a voice note held
                    // to the ear): its voice must then go where it asked, not to our speaker.
                    if (rnd.nextBoolean() && !otherVoice(o.uid)) {
                        event("${o.uid} voice plays") {
                            val p = Player(o.uid, AudioAttributes.USAGE_VOICE_COMMUNICATION); p.started = true; Broker.players.add(p); Broker.playbackChanged()
                        }
                        askThenTalk++
                        if (Broker.top()?.uid == Broker.APP_UID) { overrides++; if (notHeldExamples.size < 5) notHeldExamples.add("OVERRIDE v$version: " + trail.takeLast(8).joinToString(" > ")) }
                    }
                }
                3 -> event("${o.uid} asks speaker") { Broker.add(o.cb, o.uid, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, false) }
                4 -> event("${o.uid} clears") { Broker.remove(o.cb) }
                5 -> event("${o.uid} voice plays") {
                    if (Broker.players.none { it.uid == o.uid && it.usage == AudioAttributes.USAGE_VOICE_COMMUNICATION }) {
                        val p = Player(o.uid, AudioAttributes.USAGE_VOICE_COMMUNICATION); p.started = true; Broker.players.add(p); Broker.playbackChanged()
                    }
                }
                6 -> event("${o.uid} voice stops") {
                    if (Broker.players.removeAll { it.uid == o.uid && it.usage == AudioAttributes.USAGE_VOICE_COMMUNICATION }) Broker.playbackChanged()
                }
                7 -> event("${o.uid} records voice") {
                    if (Broker.recordings.none { it.uid == o.uid }) { Broker.recordings.add(Recording(o.uid, MediaRecorder.AudioSource.VOICE_COMMUNICATION)); Broker.recordingChanged() }
                }
                8 -> event("${o.uid} stops recording") { if (Broker.recordings.removeAll { it.uid == o.uid }) Broker.recordingChanged() }
                9 -> event("${o.uid} media") {
                    val p = Broker.players.firstOrNull { it.uid == o.uid && it.usage == AudioAttributes.USAGE_MEDIA }
                    if (p == null) { val n = Player(o.uid, AudioAttributes.USAGE_MEDIA); n.started = true; Broker.players.add(n) } else Broker.players.remove(p)
                    Broker.playbackChanged()
                }
                10 -> event("${o.uid} voice chat") { Broker.setMode(o.uid, AudioManager.MODE_IN_COMMUNICATION) }
                11 -> event("${o.uid} chat ends") { if (Broker.modeOwnerUid == o.uid) Broker.setMode(o.uid, AudioManager.MODE_NORMAL) }
                12 -> event(if (inCall) "call ends" else "call") {
                    if (!inCall) {
                        inCall = true
                        Broker.setMode(TELECOM, AudioManager.MODE_IN_CALL)
                        Broker.add(telecomCb, TELECOM, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, true)
                        val p = Player(TELECOM, AudioAttributes.USAGE_VOICE_COMMUNICATION); p.started = true; Broker.players.add(p); Broker.playbackChanged()
                    } else {
                        inCall = false
                        Broker.players.removeAll { it.uid == TELECOM }; Broker.playbackChanged()
                        Broker.remove(telecomCb)
                        Broker.setMode(TELECOM, AudioManager.MODE_NORMAL)
                    }
                }
                13 -> event("${o.uid} dies") {
                    Broker.remove(o.cb)
                    val p = Broker.players.removeAll { it.uid == o.uid }
                    val r = Broker.recordings.removeAll { it.uid == o.uid }
                    if (p) Broker.playbackChanged()
                    if (r) Broker.recordingChanged()
                    if (Broker.modeOwnerUid == o.uid) Broker.setMode(o.uid, AudioManager.MODE_NORMAL)
                }
                14 -> event("6 s", idle = !readerPlayer.started) { Broker.sixSeconds() }
                15 -> if (rnd.nextInt(10) == 0) event(if (EasyVoiceTtsService.phoneSpeakerFlag) "switch off" else "switch on") {
                    EasyVoiceTtsService.phoneSpeakerFlag = !EasyVoiceTtsService.phoneSpeakerFlag; PhoneSpeakerRoute.sync(ctx)
                }
                else -> {
                    // The screen reader speaks a sentence: its engine's player starts.
                    if (readerPlayer.started) event("reader stops") { readerPlayer.started = false; Broker.players.remove(readerPlayer); Broker.playbackChanged() }
                    event("reader speaks") { readerPlayer.started = true; Broker.players.add(readerPlayer); Broker.playbackChanged() }
                    val bt = Broker.outputs.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
                    val expected = EasyVoiceTtsService.phoneSpeakerFlag && bt && Broker.mode == AudioManager.MODE_NORMAL &&
                        !anyOtherVoice() && (version < 35 || counted)
                    if (expected) {
                        checks++
                        if (Broker.commDevice() == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) held++
                        else { notHeld++; if (notHeldExamples.size < 5) notHeldExamples.add("NOT HELD v$version: " + trail.takeLast(8).joinToString(" > ")) }
                    } else if (EasyVoiceTtsService.phoneSpeakerFlag && bt) {
                        heldExcused++
                        // Reported apart, not required: a phone that does not count the
                        // empty player (Android 15+) -- the request lapses 6 s after it is made.
                        if (Broker.mode == AudioManager.MODE_NORMAL && !anyOtherVoice()) {
                            uncountedChecks++
                            if (Broker.commDevice() == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) uncountedHeld++
                        }
                    }
                }
            }
        }
        // Then the phone sits idle: time passes, nothing is said -- no request may be made again.
        if (readerPlayer.started) event("reader stops") { readerPlayer.started = false; Broker.players.remove(readerPlayer); Broker.playbackChanged() }
        repeat(5) { event("6 s", idle = true) { Broker.sixSeconds() } }
        // Clean up through the real code.
        EasyVoiceTtsService.phoneSpeakerFlag = false
        event("switch off") { PhoneSpeakerRoute.sync(ctx) }
    }
    println("histories $histories x $steps events, Android 13-16, one in five with the empty player not counted")
    println("sentences checked $checks: on the phone speaker $held, NOT $notHeld (excused: a call, a voice session or an uncounted player $heldExcused)")
    println("requests made again $reasks; while someone talked $fights; more than once for one event $doubleAsks; on an idle phone $idleAsks")
    println("an app asked for the earpiece and talked at once: $askThenTalk times; its voice sent to our speaker instead $overrides")
    println("(reported only) a phone that does not count the empty player, Android 15+: on the phone speaker at $uncountedHeld of $uncountedChecks sentences")
    println("events that never settled $unsettled; more than one empty player alive $keeperLeaks")
    for (e in notHeldExamples) println("  " + e)
    println("RESULT held=$held notheld=$notHeld fights=$fights overrides=$overrides double=$doubleAsks idle=$idleAsks unsettled=$unsettled leaks=$keeperLeaks")
}
