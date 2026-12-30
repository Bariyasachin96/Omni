package com.sachinbaria.easyvoice
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import androidx.annotation.RequiresApi
import androidx.core.content.getSystemService
// THE SCREEN READER'S VOICE ON THE PHONE, MEDIA ON BLUETOOTH (owner, 2026-11-21: "phone per apna
// screen reader ki awaaz aana aur media volume ... bluetooth speaker per aana"). Its own switch on the
// Advanced tab, tied to no other setting, called by NOTHING that speaks (owner, 2026-11-24: "Kahin per
// bhi call mat karo ... simple Rakho"); two places start it - the switch, and the service starting,
// because Android drops the request with the process that made it.
// The mechanism, read in AOSP and changed on the owner's word (2026-12-30, through main): setSpeakerphoneOn,
// the deprecated call, NOT setCommunicationDevice. Both reach the same client stack in AudioDeviceBroker from
// Android 12, and that stack sets the preferred device of the ACCESSIBILITY strategy as well as the phone one,
// which is the whole reason the screen reader's voice moves while media keeps its own route. From Android 15
// the stack re-checks the client after six seconds (CHECK_CLIENT_STATE_DELAY_MS) and gives an idle client's
// route back, which is why an ask alone does not hold: see the tick below. Below Android 13 the switch is not
// shown, and on 13 and 14 the six-second check does not exist.
// A CALL IS NEVER OURS TO MOVE: the speakerphone is the route a call uses, so every ask is made only in
// MODE_NORMAL and the mode listener gives the route back the moment the mode leaves it.
// The AOSP classes, the six-second window, the empty player that was removed: CODE_NOTES, "the phone
// speaker route".
object PhoneSpeakerRoute {
    private val lock = Any()
    private var requested = false
    // askedAt is the log's diagnostic: a route lost six seconds after a request means we were not counted as playing. CODE_NOTES, PHONESPEAKER SLICE SX.
    @Volatile private var askedAt = 0L
    private var watching = false
    private var appContext: Context? = null
    // The listeners and their thread (Android 13+ only, made when watching starts).
    private var watch: Watch33? = null

    // THE MEASUREMENT (owner, 2026-12-30, through main): how long does our selection actually survive?
    // While the logging switch is on and the reader's switch is on, this reads the platform's communication
    // device every 500 ms and writes a line ONLY when it changes, with the time since our last ask and what our
    // own state says. IT IS A MEASUREMENT AND NOT A MECHANISM: it never asks for anything, and with logging off
    // there is no timer at all. What it settles is whether the selection dies at six seconds (AOSP's
    // CHECK_CLIENT_STATE_DELAY_MS), at screen-off, or when something else takes it - three different bugs with
    // three different answers, which no amount of reading the javadoc can tell apart.
    private var watchDog: Handler? = null
    private var lastSeen = -1
    // NO @RequiresApi HERE (2026-12-30): it existed only because this poll read getCommunicationDevice (API 31). It now
    // reads the speakerphone, which is API 3, so there is nothing here for lint's NewApi or minsdk-guards to find and an
    // annotation would be a guard over nothing. One guard per site, and this site needs none.
    private val poll = object : Runnable {
        override fun run() {
            try {
                val app = appContext ?: return
                val am = app.getSystemService<AudioManager>() ?: return
                val now = if (speakerphoneOn(am)) 1 else 0
                if (now != lastSeen) {
                    val expired = now == 0 && lastSeen == 1 && requested
                    lastSeen = now
                    val since = if (askedAt == 0L) -1L else android.os.SystemClock.elapsedRealtime() - askedAt
                    EasyVoiceLogger.info(EasyVoiceLogger.TAG, "phone speaker watch: the speakerphone is " + (if (now == 1) "on" else "off") +
                        (if (expired) " - OUR OWN REQUEST EXPIRED and the platform took its preferred device back, nobody else asked" else "") +
                        " (mode " + am.mode + "; " + (if (since < 0) "no ask yet" else since.toString() + " ms after our ask") +
                        "; switch " + (if (EasyVoiceTtsService.phoneSpeakerFlag) "on" else "off") +
                        ", our request " + (if (requested) "made" else "not made") + ")")
                }
                // IS OUR OWN SILENT TRACK COUNTED? (2026-12-30.) The whole shape rests on the platform treating a static
                // track of zeros as playback by our uid; an OEM that does not would let the six-second check drop the
                // route. The app can read its own playback configurations, so this answers it from his phone instead of
                // from an assumption - once per change, in the log he already has.
                // IS THE TRACK ACTUALLY BEING SERVED? (2026-12-30.) A static loop can be accepted by setLoopPoints and then
                // shut down by the server if the loop end is outside the frame count the server computed for the buffer
                // ("client pushed an invalid state, shutting down", AudioTrackShared.cpp 1139-1146) - the client-side
                // playState stays PLAYING, so nothing in the app would ever notice. The playback head moving is the proof
                // that the platform is really replaying our zeros; frozen means the track is dead and the route will go.
                val head = keeper?.playbackHeadPosition ?: -1
                if (head >= 0 && head == lastHead) stalled++ else { if (head != lastHead) stalled = 0; lastHead = head }
                if (stalled == 4) {
                    EasyVoiceLogger.error(EasyVoiceLogger.TAG, "phone speaker watch: the silent track is NOT being served " +
                        "(the playback head has not moved from " + head + " for two seconds, playState " +
                        (keeper?.playState ?: 0) + ") - the platform stopped it, so the route will expire")
                }
                val configs = am.activePlaybackConfigurations
                // WHICH STREAM IS THE READER'S VOICE ACTUALLY ON? (2026-12-30.) Our engine service produces that playback,
                // so its usage is visible to us: 11 is USAGE_ASSISTANCE_ACCESSIBILITY, the stream the ask moves, and 1 is
                // USAGE_MEDIA, which no ask can separate from music. Logged whenever the set changes, because that single
                // number decides whether the route work is even addressing the right stream.
                val usages = configs.map { it.audioAttributes.usage }.sorted()
                if (usages != lastUsages) {
                    lastUsages = usages
                    EasyVoiceLogger.info(EasyVoiceLogger.TAG, "phone speaker watch: our playback usages are " + usages +
                        " (11 = accessibility, the stream the ask moves; 1 = media, which no ask separates)")
                }
                val ours = configs.any { it.audioAttributes.usage == AudioAttributes.USAGE_ASSISTANCE_SONIFICATION }
                if (ours != countedSeen) {
                    countedSeen = ours
                    EasyVoiceLogger.info(EasyVoiceLogger.TAG, "phone speaker watch: the silent track is " +
                        (if (ours) "COUNTED as playing by the platform, so the request cannot expire" else "NOT counted as playing - the request will expire after six seconds") +
                        " (our active players " + configs.size + ", usages " + configs.map { it.audioAttributes.usage } +
                        ", track " + (if (keeper == null) "absent" else if (keeper?.playState == AudioTrack.PLAYSTATE_PLAYING) "playing" else "not playing") +
                        ", head " + head + ")")
                }
                watchDog?.postDelayed(this, 500L)
            } catch (ex: Throwable) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "phone speaker watch: " + ex.toString())
            }
        }
    }

    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>?) { appContext?.let { sync(it) } }
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>?) { appContext?.let { sync(it) } }
    }

    // The switch was turned, the service started, or an output came or went.
    @JvmStatic fun sync(ctx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        try { sync33(ctx.applicationContext) }
        catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "phone speaker route: " + ex.toString()) }
    }

    // Bluetooth outputs that carry media (A2DP, LE audio). A hearing aid or a calls-only headset is not one: the speech
    // stays where Android puts it.
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun hasBluetoothMedia(am: AudioManager): Boolean = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
        it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
            it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER || it.type == AudioDeviceInfo.TYPE_BLE_BROADCAST
    }
    // THE OLD API, ON PURPOSE (owner, 2026-12-30, through main: "if it is the old API then it will work ... do the
    // old-API route", and the new one is removed rather than kept beside it). setSpeakerphoneOn is deprecated and it
    // reaches the same client stack as setCommunicationDevice from Android 12, with the same six-second idle check from
    // Android 15 - which is why the track above exists: it is what stops that check from taking the route back.
    // IT NAMES A DEVICE TYPE, NOT A DEVICE: the platform builds the attributes itself (AudioDeviceBroker.java 311-318),
    // so there is no port id to resolve and nothing on our side that can be stale. That is the startup refusal of build
    // 1407 gone at the root.
    @Suppress("DEPRECATION")
    private fun askSpeakerphone(am: AudioManager) { am.setSpeakerphoneOn(true) }
    @Suppress("DEPRECATION")
    private fun giveBackSpeakerphone(am: AudioManager) { am.setSpeakerphoneOn(false) }
    // The getter is deprecated for the same reason the setter is, and it is read in five places, so it is named once here
    // rather than suppressed five times.
    @Suppress("DEPRECATION")
    private fun speakerphoneOn(am: AudioManager): Boolean = am.isSpeakerphoneOn

    // THE TRACK THAT KEEPS THE ROUTE (owner, 2026-12-30, through main: "the empty track", and "is there something
    // cheaper"). WHY A TRACK AT ALL: the platform keeps a communication request only while the requesting uid is playing
    // or recording - AudioDeviceBroker's CommunicationRouteClient.isActive() is `privileged || recording || playback` -
    // and it re-checks six seconds after the ask. A uid that is not playing loses the route, which is exactly what his
    // log showed. The cheapest thing that makes us a playing uid is a track that plays silence, and the cheapest such
    // track is a STATIC one looping forever: a short buffer of zeros, loop points set while it is stopped, played once,
    // never touched again. NO THREAD, NO WRITES, no app-side work after it is up.
    // THE VOLUME IS NOT ZERO, AND THAT IS LOAD-BEARING: AudioPlaybackConfiguration.isActive() answers
    // !isMuteAffectingActiveState(), and a player muted by its own volume (MUTED_BY_CLIENT_VOLUME) is NOT active. A track
    // at 0f would be a track that holds nothing. The buffer is silence, so a small non-zero volume is inaudible.
    // WHAT IT COSTS IS UNMEASURED: the output stream and the mixer stay open, so the audio hardware is in the same power
    // state as any playing track; what is saved is app-side CPU and wakeups. Nobody has measured the delta on a phone.
    private const val KEEPER_RATE = 8000
    // FIFTEEN SECONDS OF ZEROS, AND WHY THAT LONG (owner, 2026-12-30, through main: "ten to twenty seconds is what he
    // wants, and he is fine with the loop happening that often"). At 8 kHz mono 16-bit that is 120 000 frames, 240 000
    // bytes, allocated once and never written again - length costs only the allocation. The loop point is fifteen seconds
    // apart on a buffer of pure zeros, so the seam has nothing to cut.
    // THE BUFFER IS PROVABLY ALL ZEROS: it is a fresh ByteArray, which Kotlin zero-fills, written once in full, and no
    // code path ever writes to it again - there is no writer thread and no top-up. tools/verify/phoneroute reads every
    // byte the app writes and fails on a single non-zero one.
    // AND THE LOOP POINT IS NOT A GAP: a static track's loop is served by the mixer reading the same buffer again
    // (AudioTrackShared.cpp's StaticAudioTrackServerProxy::getNextBuffer wraps to the loop start and counts the loops;
    // AudioTrack's own state does not leave PLAYSTATE_PLAYING, and with a loop count of -1 the track is never stopped).
    // Nothing restarts, so there is no window in which the track is not playing - which matters here because that window
    // is exactly what would drop the route.
    private const val KEEPER_FRAMES = 120000       // fifteen seconds of silence at 8 kHz, looped forever (240 KB)
    private const val KEEPER_VOLUME = 0.001f
    private var keeper: AudioTrack? = null
    // null, not false: the first poll must print what it sees even when it sees "not counted", or the one line that
    // answers whether this shape works on a phone stays silent exactly when the answer is the bad one.
    private var countedSeen: Boolean? = null
    private var lastHead = -1
    private var lastUsages: List<Int> = emptyList()
    private var stalled = 0

    // PLAYED ONCE, AND THE LOOP POINTS SET BEFORE IT PLAYS. The order in keeperUp is the whole safety property: write the
    // zeros, set the loop points WHILE THE TRACK IS STOPPED, then play. Nothing in this file plays it a second time or
    // touches the loop points again: the first line of keeperUp returns early while it is already playing, and
    // setLoopPoints is called nowhere else. If that ever changes - a re-play, or a loop point moved while playing - it
    // becomes audible at the seam, so the harness fails on any play() after the first and on any setLoopPoints while
    // playing rather than trusting this comment.
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun keeperUp(): Boolean {
        keeper?.let { return it.playState == AudioTrack.PLAYSTATE_PLAYING }
        return try {
            val bytes = KEEPER_FRAMES * 2                    // 16-bit mono
            val track = AudioTrack(
                // NOT THE SPEECH PAIR: this track carries no speech, so it must not borrow the usage the reader's voice
                // is routed by (SpeechRoute.forStrip owns that pair). Sonification says "a sound of ours, not a voice",
                // and the buffer is zeros, so the usage is the only thing that names it.
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
                AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(KEEPER_RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
                bytes, AudioTrack.MODE_STATIC, AudioManager.AUDIO_SESSION_ID_GENERATE)
            // EVERY WAY THIS CAN FAIL SAYS WHICH WAY IT FAILED (2026-12-30, from his phone: no separation at all). The
            // shipped code returned false in silence on all three of these, so "the track never started" reached the log
            // only as "NO SILENT TRACK" and never as the reason. One line each, and the state is named by number.
            if (track.state != AudioTrack.STATE_INITIALIZED) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "phone speaker: the silent track could not be created (state " + track.state + ")")
                track.release(); return false
            }
            track.setVolume(KEEPER_VOLUME)
            val wrote = track.write(ByteArray(bytes), 0, bytes)
            if (wrote != bytes) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "phone speaker: the silent track took " + wrote + " of " + bytes + " bytes")
                track.release(); return false
            }
            // THE LOOP END COMES FROM THE TRACK, NOT FROM OUR CONSTANT (2026-12-30). The server validates the loop window
            // against the frame count IT computed for the static buffer and shuts the track down without telling the
            // client if the window falls outside it (AudioTrackShared.cpp 1087, 1139-1146). Asking the track for the size
            // it accepted makes both sides compare the same number, whatever the device's frame size is; if the platform
            // rounded our buffer down, the loop simply spans what is really there, and it is still all zeros.
            val loopEnd = if (track.bufferSizeInFrames > 0) track.bufferSizeInFrames else KEEPER_FRAMES
            val loop = track.setLoopPoints(0, loopEnd, -1)
            if (loop != AudioTrack.SUCCESS) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "phone speaker: the silent track refused its loop points 0.." + loopEnd + " (" + loop + ")")
                track.release(); return false
            }
            track.play()
            keeper = track
            EasyVoiceLogger.info(EasyVoiceLogger.TAG, "phone speaker: the silent track is up (" + loopEnd +
                " frames of silence, looped forever, volume " + KEEPER_VOLUME + ", buffer " + track.bufferSizeInFrames + " frames)")
            true
        } catch (ex: Throwable) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "phone speaker: the silent track could not start: " + ex.toString())
            false
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun keeperDown(why: String) {
        val track = keeper ?: return
        keeper = null
        try { track.stop() } catch (_: Throwable) {}
        try { track.release() } catch (_: Throwable) {}
        EasyVoiceLogger.info(EasyVoiceLogger.TAG, "phone speaker: the silent track is down (" + why + ")")
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun sync33(app: Context) {
        val am = app.getSystemService<AudioManager>() ?: return
        synchronized(lock) {
            val on = EasyVoiceTtsService.phoneSpeakerFlag
            if (on && !watching) {
                appContext = app
                watching = true
                // Answers at once with the outputs connected now (onAudioDevicesAdded),
                // on the route's own thread.
                watch = Watch33(am).also { it.start() }
            } else if (!on && watching) {
                watch?.stop()
                watch = null
                watching = false
            }
            // The measurement runs only while there is something to measure and a log to put it in.
            if (on && EasyVoiceLogger.isLoggingEnabled()) {
                if (watchDog == null) {
                    lastSeen = if (speakerphoneOn(am)) 1 else 0
                    watchDog = Handler(android.os.HandlerThread("EasyVoiceWatch").also { it.start() }.looper)
                    watchDog?.post(poll)
                }
            } else if (!on && watchDog != null) {
                watchDog?.removeCallbacksAndMessages(null)
                watchDog?.looper?.quitSafely()
                watchDog = null
            }
            // A CALL IS NEVER OURS TO MOVE (owner, 2026-12-30, through main): the speakerphone IS the route a call uses,
            // so the ask is made only in MODE_NORMAL, and anything else takes the route back at once. The platform would
            // protect the call anyway - the client whose uid owns the mode is the one that decides - but this is the
            // guard that does not depend on that.
            val callUp = am.mode != AudioManager.MODE_NORMAL
            val want = on && !callUp && hasBluetoothMedia(am)
            if (want) {
                // THE TRACK FIRST, THEN THE ASK: the request is kept only while our uid plays, so a track that is up is
                // what makes the ask survive past six seconds. Both are re-applied on every sync, and sync runs on the
                // three rare events only - the service starting, the switch, and a device coming or going. NOT A TIMER.
                val playing = keeperUp()
                askSpeakerphone(am)
                requested = true
                askedAt = android.os.SystemClock.elapsedRealtime()
                EasyVoiceLogger.info(EasyVoiceLogger.TAG, "phone speaker: asked for the phone speaker" +
                    (if (playing) ", the silent track is up so the request cannot expire" else ", NO SILENT TRACK - the request will expire after six seconds"))
            } else if (on) {
                // NOTHING ASKED, AND WHY (2026-12-30, from his phone: "with the switch on it does not separate at all").
                // The old code was silent in this branch when nothing had been asked yet, which is the one state that
                // cannot be told apart from a request that was made and dropped. One line, only when the switch is on.
                EasyVoiceLogger.info(EasyVoiceLogger.TAG, "phone speaker: nothing asked yet (mode " + am.mode +
                    ", outputs " + am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type } +
                    ", switch on, call " + (if (callUp) "up" else "none") + ")")
                if (requested || keeper != null) {
                    giveBackSpeakerphone(am)
                    requested = false
                    keeperDown(if (callUp) "a call took the route" else "the switch or the Bluetooth output went")
                    EasyVoiceLogger.info(EasyVoiceLogger.TAG, "phone speaker: given back (" +
                        (if (callUp) "a call took the route" else if (!on) "the switch is off" else "no Bluetooth output is connected") + ")")
                }
            } else if (requested || keeper != null) {
                giveBackSpeakerphone(am)
                requested = false
                keeperDown(if (callUp) "a call took the route" else "the switch or the Bluetooth output went")
                EasyVoiceLogger.info(EasyVoiceLogger.TAG, "phone speaker: given back (" +
                    (if (callUp) "a call took the route" else if (!on) "the switch is off" else "no Bluetooth output is connected") + ")")
            }
        }
    }

    // The listeners run only while the switch is on; their types live here so older Androids still load the object. CODE_NOTES, PHONESPEAKER SLICE TD.
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private class Watch33(val am: AudioManager) {
        private val thread = HandlerThread("EasyVoiceRoute").also { it.start() }
        private val handler = Handler(thread.looper)
        // A rejection after quitSafely() is caught by Binder and never reaches the system. CODE_NOTES, PHONESPEAKER SLICE TE.
        private val executor = androidx.core.os.ExecutorCompat.create(handler)
        // A CALL TAKES THE ROUTE AND WE GIVE IT BACK (owner, 2026-12-30, through main): leaving MODE_NORMAL clears the
        // speakerphone at once.
        // AND THE WAY BACK IS ONE MORE SYNC, BECAUSE THE TRACK DOES NOT COVER IT (owner asked which of these is
        // load-bearing, and this one is): the call's own sync gave the route back AND took the silent track down - a call
        // is never ours to hold - so when the call ends there is no active request of ours left for the platform to fall
        // back on. Without this line the route stays on the earpiece until some unrelated device change, which is what
        // tools/verify/phoneroute measured. It is the same rare-event re-apply as a device change, not a re-ask per
        // sentence and not a timer: sync puts the track up and makes the request once.
        private val mode = AudioManager.OnModeChangedListener { now ->
            if (now != AudioManager.MODE_NORMAL) drop("a call or voice chat took the route", now)
            else appContext?.let { sync(it) }
        }
        fun start() {
            am.registerAudioDeviceCallback(devices, handler)
            am.addOnModeChangedListener(executor, mode)
        }
        fun stop() {
            try { am.unregisterAudioDeviceCallback(devices) } catch (_: Throwable) {}
            try { am.removeOnModeChangedListener(mode) } catch (_: Throwable) {}
            thread.quitSafely()
        }
        // The mode left MODE_NORMAL: the speakerphone goes back before anything of ours is asked again.
        private fun drop(why: String, mode: Int) {
            handler.post {
                synchronized(lock) {
                    if (requested) {
                        appContext?.getSystemService<AudioManager>()?.let { giveBackSpeakerphone(it) }
                        requested = false
                        EasyVoiceLogger.error(EasyVoiceLogger.TAG, "phone speaker: given back (" + why + ", mode " + mode + ")")
                    }
                }
            }
        }
    }
}
