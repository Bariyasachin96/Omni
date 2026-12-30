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

    // THE ASK AT THE SENTENCE, AND THE WAIT (owner, 2026-12-30, through main: "ask at onSynthesizeText ... and do not
    // call the first audioAvailable until the platform reports the speaker. Then stream as normal. The first syllable
    // cannot go out on Bluetooth because the audio does not exist yet"). TalkBack asks us for the words before it plays
    // them, so onSynthesizeText is the last moment we own, and it is the synthesis thread - so the ask and the wait both
    // happen ON IT, and the wait finishes before the service writes its first chunk. That order is the whole fix: the
    // callback's start() is what creates and plays the track (PlaybackSynthesisCallback.start enqueues the item,
    // SynthesisPlaybackQueueItem.run creates the AudioTrack), so anything that arrives after it is too late.
    // NO TRACK AND NO TIMER: nothing runs between sentences, and nothing is kept alive for this.
    private const val WAIT_MS = 1500L
    private const val WAIT_STEP_MS = 10L
    // THE SETTLE IS A WAIT, NOT A CONFIRMATION, and that is worth saying plainly. The platform REPORTS the request one
    // broker message before it applies it: isSpeakerphoneOn() is isDeviceOnForCommunication(BUILTIN_SPEAKER), which
    // reads the client's stored device (AudioDeviceBroker.java line 809), and the route itself is written by the
    // message after it, which then sleeps about twice the output latency inside AudioPolicyManager::setOutputDevices.
    // Nothing public reports the applied route afterwards - no device callback fires for it - so this is the honest
    // best available: wait for the report, then give the move the time the framework itself gives it.
    private const val SETTLE_MS = 100L

    // Returns how long it waited, 0 when there was nothing to wait for, and -1 when the cap ran out.
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun waitForSpeaker(am: AudioManager): Long {
        if (speakerphoneOn(am)) return 0L
        val start = android.os.SystemClock.elapsedRealtime()
        while (android.os.SystemClock.elapsedRealtime() - start < WAIT_MS) {
            if (speakerphoneOn(am)) {
                try { Thread.sleep(SETTLE_MS) } catch (ex: InterruptedException) { Thread.currentThread().interrupt() }
                return android.os.SystemClock.elapsedRealtime() - start
            }
            try { Thread.sleep(WAIT_STEP_MS) } catch (ex: InterruptedException) { Thread.currentThread().interrupt(); return -1L }
        }
        return -1L
    }
    // THE OLD API, ON PURPOSE (owner, 2026-12-30, through main: "if it is the old API then it will work ... do the
    // old-API route", and the new one is removed rather than kept beside it). setSpeakerphoneOn is deprecated and it
    // reaches the same client stack as setCommunicationDevice from Android 12, and the same six-second idle check from
    // Android 15, so on a current phone it holds exactly as long and no longer: CODE_NOTES, "the phone speaker route".
    // IT RETURNS NOTHING ON PURPOSE: the broker answers on its own thread, so a read straight after setSpeakerphoneOn
    // is the OLD state. The ask is recorded as made here and the WAIT below is what finds out whether it was taken.
    @Suppress("DEPRECATION")
    private fun askSpeakerphone(am: AudioManager) { am.setSpeakerphoneOn(true) }
    @Suppress("DEPRECATION")
    private fun giveBackSpeakerphone(am: AudioManager) { am.setSpeakerphoneOn(false) }
    // The getter is deprecated for the same reason the setter is, and it is read in five places, so it is named once here
    // rather than suppressed five times.
    @Suppress("DEPRECATION")
    private fun speakerphoneOn(am: AudioManager): Boolean = am.isSpeakerphoneOn

    @JvmStatic fun speakNow(ctx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val app = ctx.applicationContext
        try {
            // REFRESH, EVERY SENTENCE (2026-12-30). This is the one trigger that must never be skipped: another app's
            // request can hide ours at any moment, and with no communication-device listener to hear it, the sentence's
            // own ask is what puts the route back. tools/verify/phoneroute caught the version that skipped it - 1,349 of
            // 5,084 sentences on the wrong device, every one of them after somebody else had asked.
            sync33(app, refresh = true)
            val am = app.getSystemService<AudioManager>() ?: return
            val waited = if (requested) waitForSpeaker(am) else 0L
            // A REFUSAL IS NEVER REMEMBERED AS DONE (owner's log, 2026-12-30, through main): build 1407 logged "asked
            // not accepted" for fourteen seconds at startup and the state kept saying a request had been made. If the
            // wait ran out with the platform still not reporting the speaker, the next sync asks again.
            if (waited < 0L) requested = false
            // THE LINE HE PROVES IT WITH: what was asked, what the platform reports, and what the wait cost.
            EasyVoiceLogger.info(EasyVoiceLogger.TAG, "phone speaker at the sentence: " +
                (if (!requested) "nothing to ask" else "asked") + ", the speakerphone is " +
                (if (speakerphoneOn(am)) "on" else "off") + ", waited " +
                (if (waited < 0L) "the whole " + WAIT_MS + " ms and it never reported the speaker" else waited.toString() + " ms") +
                ", mode " + am.mode + ", switch " + (if (EasyVoiceTtsService.phoneSpeakerFlag) "on" else "off"))
        } catch (ex: Throwable) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "phone speaker at the sentence: " + ex.toString())
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun sync33(app: Context, refresh: Boolean = false) {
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
                if (!requested || refresh) {
                    // The route holds while we speak and nothing props it open while we are silent (owner, 2026-12-23). CODE_NOTES, PHONESPEAKER SLICE SY.
                    askSpeakerphone(am)
                    requested = true
                    askedAt = android.os.SystemClock.elapsedRealtime()
                    EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "screen reader voice on the phone speaker: asked" + (if (refresh) " at the sentence" else "") }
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
                "phone speaker: the speakerphone is " + (if (speakerphoneOn(am)) "on" else "off") + ", mode " + am.mode + " (" + why + "; " +
                    (if (at == 0L) "no request made yet" else ((android.os.SystemClock.elapsedRealtime() - at) / 1000).toString() + " s after our request") +
                    "; media playing: " + (if (mediaPlaying(am)) "yes" else "no") + ")"
            }
            if (speakerphoneOn(am)) return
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
                askSpeakerphone(am)
                requested = true
                askedAt = android.os.SystemClock.elapsedRealtime()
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
