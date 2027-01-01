package com.sachinbaria.easyvoice
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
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
// The mechanism, put back to the one his working builds shipped (owner, 2026-12-30, through main: "take yesterday's
// build's function - only that Bluetooth function"): setCommunicationDevice with the built-in speaker, which sets the
// preferred device of the ACCESSIBILITY strategy and of nothing else, so media keeps its own route. It was moved onto
// the deprecated setSpeakerphoneOn earlier the same evening and moved back here, because every build made after that
// move was one he reported broken. From Android 15 the stack re-checks the client after six seconds
// (CHECK_CLIENT_STATE_DELAY_MS) and gives an idle client's route back, so an ask alone does not hold: the recheck below
// is what puts it back on Android's own events. Below Android 13 the switch is not shown.
// A CALL IS NEVER OURS TO MOVE: the speakerphone is the route a call uses, so every ask is made only in
// MODE_NORMAL and the mode listener gives the route back the moment the mode leaves it.
// The AOSP classes, the six-second window, the empty player that was removed: CODE_NOTES, "the phone
// speaker route".
object PhoneSpeakerRoute {
    private val lock = Any()
    private var lastUsages: List<Int> = emptyList()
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
    // @RequiresApi BECAUSE IT READS getCommunicationDevice (API 31), the same read the ask and the recheck make. The
    // guarded start in sync33 is the only way in, which is what minsdk-guards follows.
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private val poll = object : Runnable {
        override fun run() {
            try {
                val app = appContext ?: return
                val am = app.getSystemService<AudioManager>() ?: return
                val now = strategyDevice(am)
                if (now != lastSeen) {
                    val expired = now != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER &&
                        lastSeen == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER && requested
                    lastSeen = now
                    val since = if (askedAt == 0L) -1L else android.os.SystemClock.elapsedRealtime() - askedAt
                    EasyVoiceLogger.info(EasyVoiceLogger.TAG, "phone speaker watch: Android uses " + deviceName(now) + " for communication" +
                        (if (expired) " - IT MOVED OFF THE PHONE SPEAKER and no other app's ask is on record" else "") +
                        " (mode " + am.mode + "; " + (if (since < 0) "no ask yet" else since.toString() + " ms after our ask") +
                        "; switch " + (if (EasyVoiceTtsService.phoneSpeakerFlag) "on" else "off") +
                        ", our request " + (if (requested) "made" else "not made") + ")")
                }
                // IS OUR OWN SILENT TRACK COUNTED? (2026-12-30.) The whole shape rests on the platform treating a static
                // track of zeros as playback by our uid; an OEM that does not would let the six-second check drop the
                // route. The app can read its own playback configurations, so this answers it from his phone instead of
                // from an assumption - once per change, in the log he already has.
                // WHICH STREAM IS THE READER'S VOICE ON? Our engine service produces that playback, so its usage is
                // visible to us: 11 is USAGE_ASSISTANCE_ACCESSIBILITY, the stream the ask moves, and 1 is USAGE_MEDIA,
                // which no ask can separate from music. Logged whenever the set changes, because that single number
                // decides whether the route work is even addressing the right stream.
                val usages = am.activePlaybackConfigurations.map { it.audioAttributes.usage }.sorted()
                if (usages != lastUsages) {
                    lastUsages = usages
                    EasyVoiceLogger.info(EasyVoiceLogger.TAG, "phone speaker watch: our playback usages are " + usages +
                        " (11 = accessibility, the stream the ask moves; 1 = media, which no ask separates)")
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
    // THE RECHECK: YESTERDAY'S FUNCTION, PORTED INTO THIS FILE (owner, 2026-12-30, through main: "take yesterday's
    // build's function - only that Bluetooth function"). It is the one piece of the file that did the work in builds 1364
    // to 1406 and was missing from every build after 1407. It answers the two events that actually move the route - the
    // communication device changing, and a playback or recording change once another app's voice session is over - and it
    // never asks at a sentence and never waits on a clock.
    // WHAT IT WILL NOT DO: ask during a call (the mode guard) or over another app's voice session (the session guard);
    // both are the route-thief stop. A device change on its own only ARMS the wait, because an app asks for its device
    // just before it talks and answering at once would take that app's route - measured at 3136 overrides in the harness.
    // WHY A RETRY CANNOT BECOME A LOOP (2026-12-30): nothing here runs on a timer. Every ask is caused by an event - a
    // device change, a playback change, a mode change, another app's voice session ending - and a SUCCESSFUL ask ends the
    // chain, because the next recheck finds the phone speaker already in place and returns at the first comparison. A
    // REFUSED ask changes nothing on the platform, so it cannot produce the event that would ask again: the worst case is
    // one ask per event. The 500 ms poll above is a log line and never asks for anything.
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun recheck(app: Context, knownType: Int?, why: String, immediate: Boolean) {
        try {
            val am = app.getSystemService<AudioManager>() ?: return
            // A REFUSAL IS NOT REMEMBERED AS DONE (2026-12-30, the rule the restore dropped and the owner's last report
            // named: "occasionally the voice still goes to the Bluetooth speaker"). This used to return when !requested,
            // so a REFUSED ask disabled the one path that could retry it, and the route stayed on Bluetooth until an
            // unrelated event. What is required instead is that the route is still WANTED: the switch on and a Bluetooth
            // media output connected. That keeps the retry alive after a refusal and still keeps a wired-headset user's
            // voice on their headphones, because with no Bluetooth media output there is nothing to move.
            synchronized(lock) { if (!watching || !EasyVoiceTtsService.phoneSpeakerFlag || !hasBluetoothMedia(am)) return }
            val type = knownType ?: strategyDevice(am)
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) {
                val at = askedAt
                "phone speaker: Android uses " + deviceName(type) + " for communication, mode " + am.mode + " (" + why + "; " +
                    (if (at == 0L) "no request made yet" else ((android.os.SystemClock.elapsedRealtime() - at) / 1000).toString() + " s after our request") +
                    "; media playing: " + (if (mediaPlaying(am)) "yes" else "no") + ")"
            }
            if (type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) return
            synchronized(lock) {
                if (!watching || !EasyVoiceTtsService.phoneSpeakerFlag) return
                if (am.mode != AudioManager.MODE_NORMAL) {
                    EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "phone speaker: a call or voice chat has the route now -- asked again when it ends" }
                    return
                }
                if (inVoiceSession(am)) {
                    EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "phone speaker: another app is in a voice session -- asked again when it ends" }
                    watch?.waitForPlayback(sessionEnd = true)
                    return
                }
                if (!immediate) {
                    EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "phone speaker: another app asked for " + deviceName(type) + " -- the next playback decides" }
                    watch?.waitForPlayback(sessionEnd = false)
                    return
                }
                val hadRequest = requested
                val speaker = am.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER } ?: return
                requested = am.setCommunicationDevice(speaker)
                if (requested) askedAt = android.os.SystemClock.elapsedRealtime()
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "phone speaker: asked again (" + why + "; Android was using " +
                    deviceName(type) + "; " + (if (hadRequest) "a request was in place" else "NO REQUEST WAS IN PLACE - the last ask was refused") +
                    "): " + (if (requested) "asked" else "refused"))
            }
        } catch (ex: Throwable) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "phone speaker recheck: " + ex.toString())
        }
    }

    // Someone talking: a voice-communication player, or a recording for one. Read from our own view of the platform,
    // which lists every app's active players and recordings, not only ours.
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun inVoiceSession(am: AudioManager): Boolean =
        am.activePlaybackConfigurations.any {
            it.audioAttributes.usage == AudioAttributes.USAGE_VOICE_COMMUNICATION ||
                it.audioAttributes.usage == AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING
        } || am.activeRecordingConfigurations.any { it.clientAudioSource == MediaRecorder.AudioSource.VOICE_COMMUNICATION }

    // ONE ASK, ONE CALL (restored 2026-12-30): setCommunicationDevice with the built-in speaker - the call every build
    // from 1364 to 1406 made, and the one in the build he reported working at 14:07 ("अच्छा चल रहा है, बहुत बढ़िया चल रहा
    // है"). It is not deprecated, so it needs no suppression; it names a device, not a port, so nothing on our side can be
    // stale; and both places that ask record what the platform answered.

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
                    lastSeen = strategyDevice(am)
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
                // THE ASK AND THE TRACK, AND NOTHING ELSE (owner, 2026-12-31: the switch is a state, not a lease). The
                // track keeps our uid a playing client so the ask does not expire after six seconds; the ask is
                // setCommunicationDevice with the built-in speaker and the platform's own answer is what the state
                // records. Sync runs on the rare events only - the service starting, the switch, and a device coming or
                // going. NOT A TIMER. (The track was blamed in 2026-12-30 for "state 2 on every attempt" and removed; the
                // state 2 was our own pre-write guard, not the platform. See keeperUp.)
                keeperUp()
                val speaker = am.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                requested = speaker != null && am.setCommunicationDevice(speaker)
                askedAt = android.os.SystemClock.elapsedRealtime()
                EasyVoiceLogger.info(EasyVoiceLogger.TAG, "phone speaker: asked for the phone speaker: " +
                    (if (requested) "asked" else "refused") + " (mode " + am.mode +
                    ", outputs " + am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type } + ")")
            } else if (on) {
                // NOTHING ASKED, AND WHY (2026-12-30, from his phone: "with the switch on it does not separate at all").
                // The old code was silent in this branch when nothing had been asked yet, which is the one state that
                // cannot be told apart from a request that was made and dropped. One line, only when the switch is on.
                EasyVoiceLogger.info(EasyVoiceLogger.TAG, "phone speaker: nothing asked yet (mode " + am.mode +
                    ", outputs " + am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type } +
                    ", switch on, call " + (if (callUp) "up" else "none") + ")")
                if (requested) {
                    am.clearCommunicationDevice()
                    requested = false
                    keeperDown()
                    EasyVoiceLogger.info(EasyVoiceLogger.TAG, "phone speaker: given back (" +
                        (if (callUp) "a call took the route" else if (!on) "the switch is off" else "no Bluetooth output is connected") + ")")
                }
            } else if (requested) {
                am.clearCommunicationDevice()
                requested = false
                keeperDown()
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
        // THE DEVICE MOVED OFF THE SPEAKER: ANSWER IT THERE AND THEN (2026-12-30, owner: the six-second drop must not be
        // audible, and the next sentence's first syllable cannot go to Bluetooth). The change is posted when the route
        // reverts - six seconds into a pause, not when the next sentence starts - so an ask made here is early by the
        // length of the pause. The guards are the ones that stop it becoming a route thief: never during a call, never
        // while another app is in a voice session. The one case they cannot tell apart is an app that has just asked for
        // the route and has not started talking yet; that is the residual, and tools/verify/phoneroute counts it.
        private val comm = AudioManager.OnCommunicationDeviceChangedListener { device ->
            // device is nullable in the framework's Kotlin signature; a null device is not the speaker, but with no device
            // named there is nothing to answer either, so it is treated as "not ours to move".
            again(device?.type ?: NONE, "the communication device changed", immediate = false)
        }
        private var waiting = false
        private val playback = object : AudioManager.AudioPlaybackCallback() {
            override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) { sessionChanged() }
        }
        private val recording = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) { sessionChanged() }
        }
        // The next playback or recording change is the next event; a session that ended in between is still seen.
        fun waitForPlayback(sessionEnd: Boolean) {
            handler.post {
                if (!waiting) {
                    waiting = true
                    am.registerAudioPlaybackCallback(playback, handler)
                    am.registerAudioRecordingCallback(recording, handler)
                }
                if (sessionEnd && !inVoiceSession(am)) {
                    endWait()
                    again(null, "the other app's voice session ended", immediate = true)
                }
            }
        }
        private fun sessionChanged() {
            if (!waiting || inVoiceSession(am)) return
            endWait()
            again(null, "a playback change with no voice session", immediate = true)
        }
        // The application context the route keeps (appContext), not one of its own: this object lives in a static field.
        private fun again(knownType: Int?, why: String, immediate: Boolean) {
            appContext?.let { recheck(it, knownType, why, immediate) }
        }
        private fun endWait() {
            if (!waiting) return
            waiting = false
            try { am.unregisterAudioPlaybackCallback(playback) } catch (_: Throwable) {}
            try { am.unregisterAudioRecordingCallback(recording) } catch (_: Throwable) {}
        }
        fun start() {
            am.registerAudioDeviceCallback(devices, handler)
            am.addOnModeChangedListener(executor, mode)
            am.addOnCommunicationDeviceChangedListener(executor, comm)
        }
        fun stop() {
            try { am.unregisterAudioDeviceCallback(devices) } catch (_: Throwable) {}
            try { am.removeOnModeChangedListener(mode) } catch (_: Throwable) {}
            try { am.removeOnCommunicationDeviceChangedListener(comm) } catch (_: Throwable) {}
            thread.quitSafely()
        }
        // The mode left MODE_NORMAL: the speakerphone goes back before anything of ours is asked again.
        private fun drop(why: String, mode: Int) {
            handler.post {
                synchronized(lock) {
                    if (requested) {
                        appContext?.getSystemService<AudioManager>()?.clearCommunicationDevice()
                        requested = false
                        EasyVoiceLogger.error(EasyVoiceLogger.TAG, "phone speaker: given back (" + why + ", mode " + mode + ")")
                    }
                }
            }
        }
    }
    // THE ONLY HONEST JUDGE OF THE ROUTE (2026-12-31, through main). With a client permanently in the stack,
    // getCommunicationDevice() and isSpeakerphoneOn() report the device that was REQUESTED, not the one applied, so any
    // "is it already right" gate built on them answers yes and never asks - which is how 1415 looked like the keeper had
    // broken the route when the keeper was hiding the loss. getAudioDevicesForAttributes asks the audio policy what the
    // strategy is actually on. Every decision in this file goes through it; nothing reads the requested device.
    // THE READER'S OWN PAIR, FROM THE ONE PLACE IT IS BUILT (SpeechRoute; #84 keeps a second copy out of the tree). This
    // is the pair TalkBack's playback carries, which is why it is the pair the strategy is asked about.
    private val readerAttributes: AudioAttributes get() = SpeechRoute.forStrip(false)

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun strategyDevice(am: AudioManager): Int = try {
        am.getAudioDevicesForAttributes(readerAttributes).firstOrNull()?.type ?: NONE
    } catch (ex: Throwable) {
        NONE
    }

    // THE KEEPER TRACK (owner, 2026-12-31, through main: the switch is a state, not a lease). A static track of silence,
    // looping forever, whose only job is to keep our uid a PLAYING client: while it plays, AudioDeviceBroker's six-second
    // check finds us active and never takes the communication route back, so the split holds with no timer and no
    // re-assert. Nothing audible: the buffer is zeros and the volume is a thousandth.
    // WHAT WENT WRONG THE FIRST TIME (52565f9, and this is why it never ran on his phone): keeperUp() built the track and
    // then tested `track.state != AudioTrack.STATE_INITIALIZED` BEFORE writing. A MODE_STATIC track is
    // STATE_NO_STATIC_DATA (2) until write() has given it data - that is the state 2 in his log - so the guard rejected
    // every good track on every build. The write's return is the test now, and the state is read AFTER it.
    private const val KEEPER_RATE = 8000
    private const val KEEPER_FRAMES = 120000       // fifteen seconds of silence at 8 kHz, looped forever (240 KB)
    private const val KEEPER_VOLUME = 0.001f
    private var keeper: AudioTrack? = null
    // The count of utterances that started while the strategy was not the wanted device. It should be zero; if it is
    // not, it is small and named, and the log line beside it says which device it was.
    @Volatile private var utterancesOnWrongDevice = 0

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun keeperUp(): Boolean {
        keeper?.let { if (it.playState == AudioTrack.PLAYSTATE_PLAYING) return true else { it.release(); keeper = null } }
        return try {
            val bytes = KEEPER_FRAMES * 2                    // 16-bit mono
            val track = AudioTrack(
                // ACCESSIBILITY, NOT SONIFICATION (2026-12-31, through main): sonification is SUPPRESSIBLE_SYSTEM, so the
                // platform may suppress it while another app holds focus; the player is then not active and the route
                // drops exactly when another app is playing, the opposite of what this is for. Accessibility is
                // SUPPRESSIBLE_NEVER and lands on the very strategy we pin. THE COST: the phone's own output stays open
                // while the switch is on. That is the trade, stated in the commit message rather than called free.
                // THE READER'S OWN PAIR (SpeechRoute, the one place it is built - #84 keeps a second copy out of the tree).
                // Accessibility and not sonification, because sonification is SUPPRESSIBLE_SYSTEM and the platform may
                // suppress it while another app holds focus - the player is then not active and the route drops exactly
                // when another app is playing. THE COST: the phone's own output stays open while the switch is on.
                SpeechRoute.forStrip(false),
                AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(KEEPER_RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
                bytes, AudioTrack.MODE_STATIC, AudioManager.AUDIO_SESSION_ID_GENERATE)
            track.setVolume(KEEPER_VOLUME)
            val written = track.write(ByteArray(bytes), 0, bytes)
            if (written != bytes || track.state != AudioTrack.STATE_INITIALIZED) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "phone speaker: the silent track did not take its data (wrote " +
                    written + " of " + bytes + ", state " + track.state + ")")
                track.release()
                return false
            }
            if (track.setLoopPoints(0, KEEPER_FRAMES, -1) != AudioTrack.SUCCESS) { track.release(); return false }
            track.play()
            keeper = track
            EasyVoiceLogger.info(EasyVoiceLogger.TAG, "phone speaker: the silent track is up (" + KEEPER_FRAMES +
                " frames of silence, looped forever, state " + track.state + ", playing " +
                (track.playState == AudioTrack.PLAYSTATE_PLAYING) + ")")
            true
        } catch (ex: Throwable) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "phone speaker: the silent track could not start: " + ex.toString())
            false
        }
    }

    private fun keeperDown() {
        keeper?.let {
            try { it.stop() } catch (_: Throwable) {}
            try { it.release() } catch (_: Throwable) {}
            EasyVoiceLogger.info(EasyVoiceLogger.TAG, "phone speaker: the silent track is down")
        }
        keeper = null
    }

    // THE SENTENCE'S OWN GATE (2026-12-31, through main: "the route is right before the first buffer of a sentence
    // leaves"). Every other path in this file answers an EVENT, and the one event that matters here arrives too late: our
    // playback callback runs after the platform has already started the sentence's player, so the first buffer is written
    // to whatever route was in place and the ask that follows repairs the route behind the sound. That is measured, not
    // argued: with the check armed per request and the route read at the instant a sentence starts, this tree put 1462
    // sentences of 5084 on the wrong device against 1419 for the build before the keeper (tools/verify/phoneroute).
    // THE LAST MOMENT WE OWN is the synthesis thread just before SynthesisCallback.start(): start() enqueues the item whose
    // run() creates the platform's AudioTrack, so a route settled before it is the route the first buffer takes.
    // IT ASKS NOTHING WHEN THE ROUTE IS ALREADY RIGHT, which is the common case with the silent track up: one read and no
    // binder write, no sleep, no ask. When the route is wrong it asks ONCE and waits for the APPLIED route, never for the
    // request: isSpeakerphoneOn and getCommunicationDevice report what was asked for, and reading those is what hid this
    // leak from the app in build 1415.
    // THE GUARDS ARE THE RECHECK'S, so this cannot become a route thief: never during a call or a voice chat, never over
    // another app's voice session, never with no Bluetooth media output to move away from.
    @JvmStatic fun recheckAtSentence(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return try {
            recheckAtSentence33(ctx.applicationContext)
        } catch (ex: Throwable) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "phone speaker at the sentence: " + ex.toString()); false
        }
    }

    // BOUNDED, AND THE BOUND IS THE POINT: a sentence may start late, it may never start on the wrong device. The wait is
    // spent only when the route is actually wrong, and 120 ms is about twice the longest output latency the platform
    // itself allows a route change (AudioPolicyManager's own touch-sound delay is 100 ms).
    private const val SENTENCE_GATE_MS = 120L
    private const val SENTENCE_GATE_STEP_MS = 5L

    // THE DEVICE-TYPE ASK, for the one case the port-id ask cannot cover: the platform's list is not up yet.
    @Suppress("DEPRECATION")
    private fun askByType(am: AudioManager) { am.setSpeakerphoneOn(true) }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun recheckAtSentence33(app: Context): Boolean {
        if (!EasyVoiceTtsService.phoneSpeakerFlag) return true
        val am = app.getSystemService<AudioManager>() ?: return true
        if (am.mode != AudioManager.MODE_NORMAL) return true
        if (!hasBluetoothMedia(am)) return true
        if (inVoiceSession(am)) return true
        if (strategyDevice(am) == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) return true
        val was = strategyDevice(am)
        val speaker = am.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            ?: return false
        var accepted = am.setCommunicationDevice(speaker)
        // A REFUSED PORT ID IS NOT A REFUSED ROUTE (2026-12-31). setCommunicationDevice hands the platform a port id and
        // the platform resolves it against ITS OWN list, which is empty for a few seconds after the process starts - his
        // log of build 1407 has fourteen seconds of "invalid portID" for exactly this. setSpeakerphoneOn names a device
        // TYPE instead: the broker builds AudioDeviceAttributes(DEVICE_OUT_SPEAKER, "") itself (AudioDeviceBroker
        // 310-318), so there is no id to resolve and nothing to be stale. Same client stack, same request, same six
        // second rule. It is used ONLY where the other one was refused, so the ask stays the modern one on every path
        // that works today.
        if (!accepted) {
            askByType(am)
            accepted = true
        }
        synchronized(lock) { requested = accepted; askedAt = android.os.SystemClock.elapsedRealtime() }
        val start = android.os.SystemClock.elapsedRealtime()
        var settled = false
        while (android.os.SystemClock.elapsedRealtime() - start < SENTENCE_GATE_MS) {
            if (strategyDevice(am) == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) { settled = true; break }
            try { Thread.sleep(SENTENCE_GATE_STEP_MS) } catch (ex: InterruptedException) {
                Thread.currentThread().interrupt(); break
            }
        }
        val took = android.os.SystemClock.elapsedRealtime() - start
        if (settled) {
            EasyVoiceLogger.info(EasyVoiceLogger.TAG, "phone speaker at the sentence: the strategy was " +
                deviceName(was) + ", asked and settled in " + took + " ms")
        } else {
            utterancesOnWrongDevice++
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "phone speaker at the sentence: the strategy was " +
                deviceName(was) + " and is " + deviceName(strategyDevice(am)) + " after " + took + " ms (" +
                (if (requested) "the ask was accepted" else "THE ASK WAS REFUSED") +
                "); this sentence's first buffer goes there (" + utterancesOnWrongDevice + " so far)")
        }
        return settled
    }

    // ONE READ, NO ASK, PER UTTERANCE (owner, 2026-12-31, through main: "हर वाक्य पे कुछ भी माँगना नहीं चाहिए"): this
    // never asks for anything and never delays a word. It exists so that afterwards the claim "not one utterance started
    // on the wrong device" can be read from his log instead of believed.
    @JvmStatic fun noteUtteranceStart(ctx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (!EasyVoiceTtsService.phoneSpeakerFlag) return
        try {
            val am = ctx.applicationContext.getSystemService<AudioManager>() ?: return
            val on = strategyDevice(am)
            if (on != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
                utterancesOnWrongDevice++
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "phone speaker: an utterance started while the strategy was on " +
                    deviceName(on) + " (" + utterancesOnWrongDevice + " so far)")
            }
        } catch (ex: Throwable) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "phone speaker: utterance check failed: " + ex.toString())
        }
    }

    // The listener's "no communication device" (it may hand over null).
    private const val NONE = -1

    // On one output media and the reader share a device by strategy order, and no request changes that: the recheck's
    // line says whether media is playing, so a route that moved can be read against it.
    private fun mediaPlaying(am: AudioManager): Boolean = am.activePlaybackConfigurations.any {
        val usage = it.audioAttributes.usage
        usage == AudioAttributes.USAGE_MEDIA || usage == AudioAttributes.USAGE_GAME
    }

    // THE DEVICE IN WORDS (owner, 2026-12-10): the log line and the route's own lines name the device a person would
    // name, not a number. Restored with the recheck, which logs the device it found.
    private fun deviceName(type: Int?): String = when (type) {
        null, NONE -> "no device"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "the phone speaker"
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "the earpiece"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "a Bluetooth headset for calls"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth audio"
        AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER -> "Bluetooth LE audio"
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "wired headphones"
        else -> "device type " + type
    }
}
