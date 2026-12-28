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
// The mechanism, read in AOSP: setCommunicationDevice (no permission) sets the preferred device of the
// ACCESSIBILITY strategy and of nothing else, so media keeps its own route; the request counts on
// Android 13 as it is and from 14 only while our uid plays, which it does while the reader speaks.
// Below Android 13 nothing can do this and the switch is not shown.
// ANOTHER APP'S REQUEST HID OURS (owner, 2026-12-10): only the NEWEST request is honoured, so a voice
// note or a VoIP call put ours behind it - and with an inactive request on top Android routes as if
// nobody had asked. Now Android's own events decide it, with no clock, and a device change ALONE is
// answered at the next playback change so another app's voice note never lands on the speaker.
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
            // Bluetooth outputs that carry media (A2DP, LE audio). A hearing aid or
            // a calls-only headset is not one: the speech stays where Android puts it.
            val bluetoothMedia = intArrayOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_BLE_BROADCAST)
            val want = on && am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in bluetoothMedia }
            val speaker = if (want) am.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER } else null
            if (want && !requested) {
                if (speaker != null) {
                    // The route holds while we speak and nothing props it open while we are silent (owner, 2026-12-23). CODE_NOTES, PHONESPEAKER SLICE SY.
                    requested = am.setCommunicationDevice(speaker)
                }
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "screen reader voice on the phone speaker: " + (if (requested) "asked" else "refused") }
            } else if (!want && requested) {
                am.clearCommunicationDevice()
                requested = false
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "screen reader voice on the phone speaker: given back" }
            }
        }
    }

    // The device is asked only off the main thread and never under the lock; the read can wait 3 s. CODE_NOTES, PHONESPEAKER SLICE SZ.
    // `immediate` for a voice session ending; a device change waits for the next playback or recording change. CODE_NOTES, PHONESPEAKER SLICE TA.
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun recheck(app: Context, knownType: Int?, why: String, immediate: Boolean) {
        try {
            val am = app.getSystemService<AudioManager>() ?: return
            synchronized(lock) { if (!requested || !watching || !EasyVoiceTtsService.phoneSpeakerFlag) return }
            val type = knownType ?: am.communicationDevice?.type
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) {
                val at = askedAt
                "phone speaker: Android uses " + deviceName(type) + " for communication, mode " + am.mode + " (" + why + "; " +
                    (if (at == 0L) "no request made yet" else ((android.os.SystemClock.elapsedRealtime() - at) / 1000).toString() + " s after our request") +
                    "; media playing: " + (if (mediaPlaying(am)) "yes" else "no") + ")"
            }
            if (type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) return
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
                if (!immediate) {
                    EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "phone speaker: another app asked for " + deviceName(type) + " -- the next playback decides" }
                    watch?.waitForPlayback(sessionEnd = false)
                    return
                }
                val speaker = am.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER } ?: return
                requested = am.setCommunicationDevice(speaker)
                if (requested) askedAt = android.os.SystemClock.elapsedRealtime()
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "phone speaker: asked again (" + why + "; Android was using " + deviceName(type) + "): " + (if (requested) "asked" else "refused"))
            }
        } catch (ex: Throwable) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "phone speaker recheck: " + ex.toString())
        }
    }

    // On one output media and the reader share a device by strategy order, and no request changes that. CODE_NOTES, PHONESPEAKER SLICE TB.
    // THE FLOOR HERE IS O AND THE ANNOTATION IS THE WHOLE GUARD (2026-12-25). The two members this
    // calls arrived in O, and its only caller is recheck(), which is itself @RequiresApi(TIRAMISU) and
    // is reached only from Watch33 - constructed in sync33, which sync() does not enter below
    // TIRAMISU (line 107). So no 24 or 25 device can reach this line, and a runtime SDK_INT check here
    // would be a guard that can never be reached: it would look like protection and protect nothing.
    @RequiresApi(Build.VERSION_CODES.O)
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

    // THE LISTENERS AND THEIR THREAD (Android 13+; the API-31 listener types live
    // only here, so this object still loads on older Androids). Started when the
    // switch is on, stopped when it is turned off.
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private class Watch33(val am: AudioManager) {
        private val thread = HandlerThread("EasyVoiceRoute").also { it.start() }
        private val handler = Handler(thread.looper)
        // androidx's own Executor over a Handler. After quitSafely() it throws
        // RejectedExecutionException for a callback already in flight; both AOSP
        // dispatchers are oneway (ICommunicationDeviceDispatcher,
        // IAudioModeDispatcher, read at android16-release), so Binder catches and
        // logs it on our side and nothing reaches the system.
        private val executor = androidx.core.os.ExecutorCompat.create(handler)
        private val comm = AudioManager.OnCommunicationDeviceChangedListener { device -> again(device?.type ?: NONE, "the communication device changed", immediate = false) }
        private val mode = AudioManager.OnModeChangedListener { now -> if (now == AudioManager.MODE_NORMAL) again(null, "the call or voice chat ended", immediate = true) }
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
            am.addOnCommunicationDeviceChangedListener(executor, comm)
            am.addOnModeChangedListener(executor, mode)
        }
        fun stop() {
            try { am.unregisterAudioDeviceCallback(devices) } catch (_: Throwable) {}
            try { am.removeOnCommunicationDeviceChangedListener(comm) } catch (_: Throwable) {}
            try { am.removeOnModeChangedListener(mode) } catch (_: Throwable) {}
            handler.post { endWait() }
            thread.quitSafely()
        }
        // From recheck, under the lock: the next playback or recording change is
        // the next event. Waiting for a session's END, it looks once more after
        // registering, so a session that ended in between is not missed.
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
        // The application context the route keeps (appContext), not one of its own:
        // this object lives in a static field.
        private fun again(knownType: Int?, why: String, immediate: Boolean) {
            appContext?.let { recheck(it, knownType, why, immediate) }
        }
        private fun endWait() {
            if (!waiting) return
            waiting = false
            try { am.unregisterAudioPlaybackCallback(playback) } catch (_: Throwable) {}
            try { am.unregisterAudioRecordingCallback(recording) } catch (_: Throwable) {}
        }
    }
    // The listener's "no communication device" (it may hand over null).
    private const val NONE = -1

    // THE DEVICE IN WORDS (owner, 2026-12-10): the log line and the route's own lines name the
    // device a person would name, not a number.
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
