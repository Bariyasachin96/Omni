// Drives the REAL PhoneSpeakerRoute.kt (run.sh copies the tree's, or HEAD's,
// beside these files) through random histories on the AudioDeviceBroker model in
// FakeMedia.kt, Android 13 to 16, and checks what the owner hears:
//   held      each time the screen reader starts a sentence (its engine's
//             accessibility player starts) with the switch on, Bluetooth media
//             connected, no call or voice chat (mode NORMAL), no other app in a
//             voice session, Android's communication device is the phone speaker;
//   no fight  the request is never made again while a call or voice chat holds
//             the route or another app is in a voice session;
//   settles   every event settles (no endless round of callbacks), each event
//             makes the request again at most once, and an idle phone (time
//             passing, no sentence) never makes it again;
//   one keeper at most one empty player is alive -- a check on the REFERENCE only now: the
//             tree keeps no player of its own (8d0c0e23), so for it this is always 0.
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

var held = 0; var notHeld = 0; var taken = 0; var uncounted = 0; var fights = 0; var unsettled = 0; var doubleAsks = 0; var idleAsks = 0
var keeperLeaks = 0; var checks = 0; var reasks = 0; var heldExcused = 0; var overrides = 0; var askThenTalk = 0
val notHeldExamples = ArrayList<String>()
// THE FIGURE THE FIX ON THE UNCOUNTED PATH HAS TO MOVE (2026-12-31): drops per minute of the switch being on, kept
// apart for the two kinds of phone, because the whole question is whether an OEM that does not count our silent track
// behaves differently from one that does. A boolean cannot be compared to an ear; a rate can.
var dropsCounted = 0
var dropsUncounted = 0
var expiryCounted = 0
var expiryUncounted = 0
var onSecondsCounted = 0L
var onSecondsUncounted = 0L

fun otherVoice(uid: Int) = Broker.players.any { it.uid == uid && it.started && it.usage == AudioAttributes.USAGE_VOICE_COMMUNICATION } ||
    Broker.recordings.any { it.uid == uid && it.source == MediaRecorder.AudioSource.VOICE_COMMUNICATION }
fun anyOtherVoice() = (OTHERS.toList() + TELECOM).any { otherVoice(it) }

// The dedicated six-second scenario's own event helper: run the block and let the route's queue settle.
fun event6(name: String, block: () -> Unit) { Broker.switchOn = EasyVoiceTtsService.phoneSpeakerFlag; block(); Q.drain() }

fun reasksIn(lines: List<String>) = lines.count { it.contains("phone speaker: asked again") }

fun main(args: Array<String>) {
    val histories = args.getOrNull(0)?.toInt() ?: 20000
    val steps = args.getOrNull(1)?.toInt() ?: 60
    val rnd = java.util.Random(20261210L)
    val ctx = AppContext()
    for (h in 0 until histories) {
        val version = intArrayOf(33, 34, 35, 36)[h % 4]
        // ONE HISTORY IN FIVE: AN OEM THAT DOES NOT COUNT THE SILENT PLAYER - AND IT MUST LAND ON EVERY VERSION (2026-12-30).
        // The old expression was (h / 4) % 5 != 0, and because h steps by one while the version is h % 4, every uncounted
        // history landed on version 33, where a client is active regardless. So the dimension that models his phone never
        // reached the versions where the six-second check exists: with the keeper not counted the model still held every
        // sentence, and a check that cannot see the failure cannot prove a fix for it. h % 5 cycles against h % 4 with
        // period 20, so every version gets both kinds.
        val counted = h % 5 != 0
        android.os.Build.VERSION.SDK_INT = version
        Q.clear(); Broker.reset(version, counted); resetRoute(); EasyVoiceLogger.lines.clear()
        val others = OTHERS.map { Other(it) }
        val telecomCb = Any()
        var inCall = false
        val readerPlayer = Player(READER, AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
        val trail = ArrayList<String>()
        fun event(name: String, idle: Boolean = false, block: () -> Unit) {
            trail.add(name)
            Broker.switchOn = EasyVoiceTtsService.phoneSpeakerFlag
            // ONE EVENT IS ONE SECOND OF THE BROKER'S CLOCK (2026-12-31). The platform's six-second check is armed per
            // request and this is the time that makes it expire; without a clock the check only ran when the scenario
            // remembered to call it, and a re-ask's forced activity was never looked at again.
            Broker.advance(1000)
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
            // THE SERVICE'S DEVICE LIST COMES UP A FEW EVENTS IN (2026-12-30): that is what the fourteen seconds at
            // startup were. When it does, the device callbacks fire exactly as the client's port cache filling fires
            // them on a phone, and whatever the tree does with that event is what the model then measures.
            if (!Broker.serviceReady && s == 3) event("device list ready") {
                Broker.serviceReady = true
                val now = Broker.outputs.toTypedArray()
                for (cb in Broker.deviceCallbacks.toList()) Q.post { cb.onAudioDevicesAdded(now) }
            }
            val o = others[rnd.nextInt(others.size)]
            var startDevice = AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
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
                14 -> event("6 s", idle = !readerPlayer.started) { Broker.advance(5000) }
                15 -> if (rnd.nextInt(10) == 0) event(if (EasyVoiceTtsService.phoneSpeakerFlag) "switch off" else "switch on") {
                    EasyVoiceTtsService.phoneSpeakerFlag = !EasyVoiceTtsService.phoneSpeakerFlag; PhoneSpeakerRoute.sync(ctx)
                }
                else -> {
                    // The screen reader speaks a sentence: its engine's player starts.
                    if (readerPlayer.started) event("reader stops") { readerPlayer.started = false; Broker.players.remove(readerPlayer); Broker.playbackChanged() }
                    // NOTHING ASKS AT THE SENTENCE (2026-12-30, the owner's restore: "take yesterday's build's
                    // function"). The tree is back to the file builds 1364-1406 shipped - it asks in sync33 and answers
                    // Android's own events, and nothing that speaks calls it - so the model asks nowhere. Asking here
                    // would measure a route the app never has.
                    event("reader speaks") {
                        readerPlayer.started = true; Broker.players.add(readerPlayer); Broker.playbackChanged()
                        // READ THE ROUTE AT THE INSTANT THE SENTENCE STARTS, BEFORE THE APP'S QUEUE DRAINS (2026-12-31).
                        // This is the rule the SIXSEC scenario already applied and the sweep did not: draining first
                        // lets the app's own re-ask repair the route inside the same step, so a repair counted as held
                        // and the model could not see the failure it exists for. On the phone the first buffer is
                        // already out by the time the re-ask lands.
                        // THE APP'S SENTENCE GATE, WHEN THE BUILD HAS ONE (2026-12-31). The fix under test is an entry
                        // point the synthesis path calls before SynthesisCallback.start(); a build without it - the
                        // reference - is measured exactly as before, which is why this is reflection and not a
                        // compile-time reference: the reference arm must not gain a hook it never had.
                        try {
                            PhoneSpeakerRoute::class.java
                                .getMethod("recheckAtSentence", Context::class.java)
                                .invoke(null, ctx)
                        } catch (_: NoSuchMethodException) { }
                        startDevice = Broker.commDevice()
                    }
                    val bt = Broker.outputs.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
                    // NO EMPTY PLAYER IS PART OF THIS ANY MORE (2026-12-23, CI health): the app stopped
                    // creating one (8d0c0e23), so whether a phone "counts" a player that never plays a sample is
                    // no longer a dimension of the tree's behaviour. What decides the route now is AOSP's own
                    // rule, which the model already applies: from Android 14 an app that is not playing or
                    // recording is active for six seconds after it asks and not after that.
                    val expected = EasyVoiceTtsService.phoneSpeakerFlag && bt && Broker.mode == AudioManager.MODE_NORMAL &&
                        !anyOtherVoice()
                    if (expected) {
                        checks++
                        if (startDevice == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) held++
                        else if (!Broker.keeperCounted) uncounted++
                        // THE SAME DEAD COUNTER AS `uncounted` (2026-12-31): this read `else if (Broker.otherOnTop()) taken`
                        // with no ++, so "taken by a newer ask from another app 0" in every run this harness printed was a
                        // constant too. Two counters in one file assigned by naming themselves; both were quoted as
                        // evidence. A counter is proved by a run in which it is not zero, or it is not a counter.
                        else if (Broker.otherOnTop()) taken++
                        else {
                            notHeld++
                            if (notHeldExamples.size < 5) notHeldExamples.add("NOT HELD v$version: " + trail.takeLast(8).joinToString(" > "))
                            if (System.getenv("EV_DEBUG") != null && notHeld <= 3) println("DEBUG v$version switch=${EasyVoiceTtsService.phoneSpeakerFlag} mode=${Broker.mode} bt=${bt} outputs=${Broker.outputs.map { it.type }} clients=${Broker.clients.map { "${it.uid}:${it.device}:${it.active(version)}:${it.forced}" }} players=${Broker.players.map { "${it.uid}:${it.active()}" }} keeper=${Broker.keeperPlays}")
                        }
                    } else if (EasyVoiceTtsService.phoneSpeakerFlag && bt) {
                        heldExcused++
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
        if (counted) { dropsCounted += Broker.drops; onSecondsCounted += Broker.onSeconds; expiryCounted += Broker.expiryDrops }
        else { dropsUncounted += Broker.drops; onSecondsUncounted += Broker.onSeconds; expiryUncounted += Broker.expiryDrops }
    }
    // THE SIX-SECOND DROP, ON ITS OWN (owner, 2026-12-31, through main: "the switch is a state, not a lease"). Every other
    // scenario in this file mixes causes, so a keeper that does nothing can still look green. This one is the drop and
    // nothing else: switch on, the ask accepted, then six seconds of silence with nothing playing on our uid - the client
    // goes inactive and the accessibility strategy falls back - and only then does a sentence start. The FIRST buffer of
    // that sentence must be on the phone speaker with the keeper and on the wrong device without it.
    var dropHeld = 0; var dropNot = 0; var dropWrongName = ""
    for (h in 0 until histories) {
        val version = intArrayOf(33, 34, 35, 36)[h % 4]
        android.os.Build.VERSION.SDK_INT = version
        Q.clear(); Broker.reset(version, true); Broker.serviceReady = true; resetRoute(); EasyVoiceLogger.lines.clear()
        EasyVoiceTtsService.phoneSpeakerFlag = true
        event6("switch on") { PhoneSpeakerRoute.sync(ctx) }
        event6("bt on") { Broker.bluetooth(true) }
        val asked = Broker.commDevice() == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        // SIX SECONDS OF SILENCE: nothing of ours is playing, so the check has to decide about our client on its own.
        repeat(3) { event6("6 s") { Broker.sixSeconds() } }
        val before = Broker.commDevice()
        // THE ROUTE AT THE INSTANT THE FIRST BUFFER GOES OUT, read BEFORE the app's queue is drained: the reader's player
        // starting is what tells the app to re-ask, and on the phone the first buffer is already written by then. Draining
        // first would let the app's own re-ask repair the route inside the same step and hide the leak - which is exactly
        // the kind of model that passes while the phone fails.
        val p = Player(READER, AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
        p.started = true; Broker.players.add(p); Broker.playbackChanged()
        val firstBuffer = Broker.commDevice()
        Q.drain()
        Broker.players.remove(p); Broker.playbackChanged()
        if (!asked) {
            dropNot++
            if (dropWrongName.isEmpty()) dropWrongName = "the ask was never accepted"
        } else if (firstBuffer == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) dropHeld++ else {
            dropNot++
            if (dropWrongName.isEmpty()) dropWrongName = "after six seconds of silence the first buffer went to " +
                "device type " + firstBuffer + " (it was " + before + " before the sentence)"
        }
        EasyVoiceTtsService.phoneSpeakerFlag = false
        event6("switch off") { PhoneSpeakerRoute.sync(ctx) }
    }
    println("SIXSEC held=$dropHeld not=$dropNot" + (if (dropNot > 0) " first=" + dropWrongName else ""))
    fun perMin(d: Int, sec: Long): String = if (sec <= 0) "n/a" else String.format("%.2f", d * 60.0 / sec)
    println("DROPS per minute of the switch being on: counted-OEM " + perMin(dropsCounted, onSecondsCounted) +
        " (" + dropsCounted + " drops in " + onSecondsCounted + " s), uncounted-OEM " + perMin(dropsUncounted, onSecondsUncounted) +
        " (" + dropsUncounted + " drops in " + onSecondsUncounted + " s). A drop is a route that was on the speaker and left it while the switch was on.")
    println("DROPS BY THE SIX-SECOND EXPIRY ITSELF, per minute: counted-OEM " + perMin(expiryCounted, onSecondsCounted) +
        " (" + expiryCounted + "), uncounted-OEM " + perMin(expiryUncounted, onSecondsUncounted) + " (" + expiryUncounted + ").")
    println("histories $histories x $steps events, Android 13-16; the tree keeps no player of its own, so on 14+ its route lives six seconds past each request")
    println("sentences checked $checks: on the phone speaker $held, taken by a newer ask from another app $taken, on an OEM that does not count the silent track $uncounted, NOT $notHeld (excused: a call or a voice session $heldExcused)")
    println("requests made again $reasks; while someone talked $fights; more than once for one event $doubleAsks; on an idle phone $idleAsks")
    println("an app asked for the earpiece and talked at once: $askThenTalk times; its voice sent to our speaker instead $overrides")
    println("events that never settled $unsettled; more than one empty player alive $keeperLeaks")
    println("TRACKS bytes ${Broker.keeperBytes} (the route keeps no player of its own, so this must be 0), non-zero bytes ${Broker.keeperNonZeroBytes}, plays ${Broker.keeperPlays}, loop points touched while playing ${Broker.keeperLoopWhilePlaying}")
    for (e in notHeldExamples) println("  " + e)
    println("RESULT held=$held taken=$taken uncounted=$uncounted notheld=$notHeld fights=$fights overrides=$overrides double=$doubleAsks idle=$idleAsks unsettled=$unsettled leaks=$keeperLeaks")
}
