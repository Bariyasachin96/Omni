package com.sachinbaria.easyvoice
import android.content.Context
import android.media.AudioAttributes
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
    // Lint follows neither control flow into an object it cannot see called nor a field's absence of a level,
    // so the annotation the guarded functions carry is repeated here: the poll only ever runs from that guarded start.
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private val poll = object : Runnable {
        override fun run() {
            try {
                val app = appContext ?: return
                val am = app.getSystemService<AudioManager>() ?: return
                val now = if (am.isSpeakerphoneOn) 1 else 0
                if (now != lastSeen) {
                    lastSeen = now
                    val since = if (askedAt == 0L) -1L else android.os.SystemClock.elapsedRealtime() - askedAt
                    EasyVoiceLogger.info(EasyVoiceLogger.TAG, "phone speaker watch: the speakerphone is " + (if (now == 1) "on" else "off") +
                        " (mode " + am.mode + "; " + (if (since < 0) "no ask yet" else since.toString() + " ms after our ask") +
                        "; switch " + (if (EasyVoiceTtsService.phoneSpeakerFlag) "on" else "off") +
                        ", our request " + (if (requested) "made" else "not made") + ")")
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

    // THE ASK AT THE SENTENCE (owner, 2026-12-30, through main). TalkBack asks the selected engine for the words
    // milliseconds before it plays them, so the engine's own onSynthesizeText is the last moment before the first
    // syllable - and a fresh request always gets its six seconds (AOSP's CHECK_CLIENT_STATE_DELAY_MS in
    // AudioDeviceBroker), which covers the window whatever it was that dropped the last one. NO TRACK AND NO TIMER:
    // nothing runs between sentences, and nothing is kept alive for this.
    // IT RUNS OFF THE SYNTHESIS THREAD: the device reads here can take milliseconds and that thread is delivering
    // the syllable this is trying to save, so the ask is handed to one named thread and the caller returns.
    private val asker: java.util.concurrent.ExecutorService by lazy {
        java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "EasyVoiceRouteAsk").also { it.isDaemon = true } }
    }
    // THE OLD API, ON PURPOSE (owner, 2026-12-30, through main: "if it is the old API then it will work ... do the
    // old-API route", and the new one is removed rather than kept beside it). setSpeakerphoneOn is deprecated and it
    // reaches the same client stack as setCommunicationDevice from Android 12, and the same six-second idle check from
    // Android 15, so on a current phone it holds exactly as long and no longer: CODE_NOTES, "the phone speaker route".
    @Suppress("DEPRECATION")
    private fun askSpeakerphone(am: AudioManager): Boolean {
        am.setSpeakerphoneOn(true)
        return am.isSpeakerphoneOn
    }
    @Suppress("DEPRECATION")
    private fun giveBackSpeakerphone(am: AudioManager) { am.setSpeakerphoneOn(false) }

    @JvmStatic fun speakNow(ctx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val app = ctx.applicationContext
        try {
            asker.execute {
                try {
                    sync33(app)
                    val am = app.getSystemService<AudioManager>()
                    // THE LINE HE PROVES IT WITH: the ask, whether the platform took it, and what it says now.
                    EasyVoiceLogger.info(EasyVoiceLogger.TAG, "phone speaker at the sentence: asked " +
                        (if (requested) "accepted" else "not accepted") + ", the speakerphone is " +
                        (if (am?.isSpeakerphoneOn == true) "on" else "off") + ", mode " + (am?.mode ?: -1) + ", switch " +
                        (if (EasyVoiceTtsService.phoneSpeakerFlag) "on" else "off"))
                } catch (ex: Throwable) {
                    EasyVoiceLogger.error(EasyVoiceLogger.TAG, "phone speaker at the sentence: " + ex.toString())
                }
            }
        } catch (ex: Throwable) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "phone speaker ask could not be queued: " + ex.toString())
        }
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
                    lastSeen = if (am.isSpeakerphoneOn) 1 else 0
                    watchDog = Handler(android.os.HandlerThread("EasyVoiceWatch").also { it.start() }.looper)
                    watchDog?.post(poll)
                }
            } else if (!on && watchDog != null) {
                watchDog?.removeCallbacksAndMessages(null)
                watchDog?.looper?.quitSafely()
                watchDog = null
            }
            // Bluetooth outputs that carry media (A2DP, LE audio). A hearing aid or
            // a calls-only headset is not one: the speech stays where Android puts it.
            val bluetoothMedia = intArrayOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_BLE_BROADCAST)
            // A CALL IS NEVER OURS TO MOVE (owner, 2026-12-30, through main): the speakerphone IS the route a call uses,
            // so the ask is made only in MODE_NORMAL, and anything else takes the route back at once. The platform would
            // protect the call anyway - the client whose uid owns the mode is the one that decides - but this is the
            // guard that does not depend on that.
            val callUp = am.mode != AudioManager.MODE_NORMAL
            val want = on && !callUp && am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in bluetoothMedia }
            if (want) {
                if (!requested) {
                    // The route holds while we speak and nothing props it open while we are silent (owner, 2026-12-23). CODE_NOTES, PHONESPEAKER SLICE SY.
                    requested = askSpeakerphone(am)
                    if (requested) askedAt = android.os.SystemClock.elapsedRealtime()
                    EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "screen reader voice on the phone speaker: " + (if (requested) "asked" else "refused") }
                }
            } else if (requested) {
                giveBackSpeakerphone(am)
                requested = false
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "screen reader voice on the phone speaker: given back" + (if (callUp) " for a call" else "") }
            }
        }
    }

    // The device is asked only off the main thread and never under the lock; the read can wait 3 s. CODE_NOTES, PHONESPEAKER SLICE SZ.
    // A voice session ending is answered at once; another app's request waits for the next playback or recording change. CODE_NOTES, PHONESPEAKER SLICE TA.
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun recheck(app: Context, why: String) {
        try {
            val am = app.getSystemService<AudioManager>() ?: return
            synchronized(lock) { if (!requested || !watching || !EasyVoiceTtsService.phoneSpeakerFlag) return }
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) {
                val at = askedAt
                "phone speaker: the speakerphone is " + (if (am.isSpeakerphoneOn) "on" else "off") + ", mode " + am.mode + " (" + why + "; " +
                    (if (at == 0L) "no request made yet" else ((android.os.SystemClock.elapsedRealtime() - at) / 1000).toString() + " s after our request") +
                    "; media playing: " + (if (mediaPlaying(am)) "yes" else "no") + ")"
            }
            if (am.isSpeakerphoneOn) return
            synchronized(lock) {
                if (!requested || !watching || !EasyVoiceTtsService.phoneSpeakerFlag) return
                if (am.mode != AudioManager.MODE_NORMAL) {
                    EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "phone speaker: a call or voice chat has the route now -- asked again when it ends" }
                    return
                }
                if (inVoiceSession(am)) {
                    EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "phone speaker: another app is in a voice session -- asked again when it ends" }
                    watch?.waitForPlayback(sessionEnd = true)
                    return
                }
                requested = askSpeakerphone(am)
                if (requested) askedAt = android.os.SystemClock.elapsedRealtime()
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "phone speaker: asked again (" + why + "; mode " + am.mode + "): " + (if (requested) "asked" else "refused"))
            }
        } catch (ex: Throwable) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "phone speaker recheck: " + ex.toString())
        }
    }

    // On one output media and the reader share a device by strategy order, and no request changes that. CODE_NOTES, PHONESPEAKER SLICE TB.
    // NO @RequiresApi HERE (2026-12-29): it held the API-O floor on its own because a runtime check could never be
    // reached (2026-12-25), and minSdk 26 is that floor, so the annotation says nothing now and lint's ObsoleteSdkInt
    // is right to call it.
    private fun mediaPlaying(am: AudioManager): Boolean = am.activePlaybackConfigurations.any {
        val usage = it.audioAttributes.usage
        usage == AudioAttributes.USAGE_MEDIA || usage == AudioAttributes.USAGE_GAME
    }
    // Someone talking: a voice-communication player, or a recording for one.
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun inVoiceSession(am: AudioManager): Boolean =
        am.activePlaybackConfigurations.any { voicePlayer(it) } || am.activeRecordingConfigurations.any { voiceRecording(it) }
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun voicePlayer(config: AudioPlaybackConfiguration): Boolean {
        val usage = config.audioAttributes.usage
        return usage == AudioAttributes.USAGE_VOICE_COMMUNICATION || usage == AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING
    }
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun voiceRecording(config: AudioRecordingConfiguration): Boolean =
        config.clientAudioSource == MediaRecorder.AudioSource.VOICE_COMMUNICATION

    // The listeners run only while the switch is on; their types live here so older Androids still load the object. CODE_NOTES, PHONESPEAKER SLICE TD.
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private class Watch33(val am: AudioManager) {
        private val thread = HandlerThread("EasyVoiceRoute").also { it.start() }
        private val handler = Handler(thread.looper)
        // A rejection after quitSafely() is caught by Binder and never reaches the system. CODE_NOTES, PHONESPEAKER SLICE TE.
        private val executor = androidx.core.os.ExecutorCompat.create(handler)
        // A CALL TAKES THE ROUTE AND WE GIVE IT BACK (owner, 2026-12-30, through main): leaving MODE_NORMAL clears the
        // speakerphone at once instead of waiting for the next ask, and coming back to it asks again.
        private val mode = AudioManager.OnModeChangedListener { now ->
            if (now == AudioManager.MODE_NORMAL) again("the call or voice chat ended")
            else drop("a call or voice chat took the route", now)
        }
        // Registered only while the next playback change, or the end of another
        // app's voice session, is waited for.
        private var waiting = false
        private val playback = object : AudioManager.AudioPlaybackCallback() {
            override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) { sessionChanged() }
        }
        private val recording = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) { sessionChanged() }
        }
        fun start() {
            am.registerAudioDeviceCallback(devices, handler)
            am.addOnModeChangedListener(executor, mode)
        }
        fun stop() {
            try { am.unregisterAudioDeviceCallback(devices) } catch (_: Throwable) {}
            try { am.removeOnModeChangedListener(mode) } catch (_: Throwable) {}
            handler.post { endWait() }
            thread.quitSafely()
        }
        // The next playback or recording change is the next event; a session that ended in between is still seen. CODE_NOTES, PHONESPEAKER SLICE TF.
        fun waitForPlayback(sessionEnd: Boolean) {
            handler.post {
                if (!waiting) {
                    waiting = true
                    am.registerAudioPlaybackCallback(playback, handler)
                    am.registerAudioRecordingCallback(recording, handler)
                }
                if (sessionEnd && !inVoiceSession(am)) {
                    endWait()
                    again("the other app's voice session ended")
                }
            }
        }
        private fun sessionChanged() {
            if (!waiting || inVoiceSession(am)) return
            endWait()
            again("a playback change with no voice session")
        }
        // The application context the route keeps (appContext), not one of its own:
        // this object lives in a static field.
        private fun again(why: String) {
            appContext?.let { recheck(it, why) }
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
        private fun endWait() {
            if (!waiting) return
            waiting = false
            try { am.unregisterAudioPlaybackCallback(playback) } catch (_: Throwable) {}
            try { am.unregisterAudioRecordingCallback(recording) } catch (_: Throwable) {}
        }
    }
}
