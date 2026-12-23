package com.sachinbaria.easyvoice
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.AudioRecordingConfiguration
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import androidx.annotation.RequiresApi
import androidx.core.content.getSystemService
// THE SCREEN READER'S VOICE ON THE PHONE, MEDIA ON BLUETOOTH (owner, 2026-11-21:
// "phone per apna screen reader ki awaaz aana aur media volume jo hai vah
// bluetooth speaker per aana bus Yahi kam hai"). A separate feature: its own
// switch on the Advanced tab, tied to no other setting, and called by nothing
// that speaks (owner, 2026-11-24: "Kahin per bhi call mat karo ... simple
// Rakho"). Two places start it: the switch, and the service starting (Android
// drops the request with the process that made it).
//
// Read in AOSP (main, and the android-13/14/15/16 tags), not assumed:
//   * Engine.cpp: the accessibility strategy picks its device in the same case
//     as media, so with Bluetooth audio connected a screen reader's speech goes
//     to Bluetooth with the music.
//   * AudioDeviceBroker.updateCommunicationRoute (Android 13 on): the device
//     chosen for communication (AudioManager.setCommunicationDevice, what
//     setSpeakerphoneOn does from Android 12) is set as the preferred device of
//     the ACCESSIBILITY strategy too, and of nothing else -- media keeps its own.
//     setCommunicationDevice asks for no permission.
//   * topCommunicationRouteClient: with no call going on, the request counts on
//     Android 13 as it is; from Android 14 only while the client is active
//     (CommunicationRouteClient.isActive: this app's uid plays or records), and
//     for 6 s after (CHECK_CLIENT_STATE_DELAY_MS).
//   * "Plays" is Android's own bookkeeping, nothing more: a player counts while
//     its state is STARTED and it is not muted by its own volume, a volume shaper
//     or the PLAY_AUDIO op (AudioPlaybackConfiguration.isActive). That state comes
//     from the app's play() (AudioTrack.startImpl -> PlayerBase.baseStart); no one
//     checks that a sample ever flows.
//   * Threads.cpp (PlaybackThread::prepareTracks_l): a started stream track that is
//     given no data is retried kMaxTrackRetries (50) mixer cycles, then removed from
//     the mixer ("BUFFER TIMEOUT ... due to underrun") with AudioSystem::stopOutput,
//     and the output goes to standby. The app's player stays STARTED.
// So from Android 14 an empty player of ours is started and never given a single
// sample -- not even silence (owner, 2026-11-24: "lagatar awaaz bahane na pade").
// Nothing plays, the audio hardware sleeps, and Android keeps counting this app as
// playing, so the request holds with no 6-second lapse. It is started BEFORE the
// request, so the request counts the moment it arrives: no wait of ours anywhere.
// Never write to it and never set its volume: a sample would be sound, and volume 0
// (MUTED_BY_CLIENT_VOLUME) would stop Android counting it.
//   * AudioService.getActiveStreamType (android14-release) has no branch for the
//     accessibility stream, and the empty player leaves the mixer anyway, so the
//     volume keys stay on media.
//   * During a call the calling app's route is the one used; this request is not.
// So: while the switch is on and a Bluetooth audio output is connected, the
// built-in speaker is asked for; otherwise nothing is asked and Android routes as
// it always does (wired headphones, a hearing aid, no Bluetooth: untouched).
// Below Android 13 nothing can do this and the switch is not shown.
//
// ANOTHER APP'S REQUEST HID OURS, AND NOTHING ASKED AGAIN (owner, 2026-12-10:
// "kabhi phone mein a jata hai kabhi speaker mein ... jyadatar TalkBack ka ...
// speaker per chala jata hai"). Read in AOSP (AudioDeviceBroker, android13 to
// android16-release and main): topCommunicationRouteClient honours, when no app
// owns the audio mode (a call or a voice chat), ONLY the newest request --
// mCommunicationRouteClients.get(0); addCommunicationRouteClient always puts a
// request first -- and from Android 15 only while that newest one is active.
// So any app that asked for a communication device after us (a voice note held
// to the ear, a VoIP call, an app that never clears its request) put ours
// behind it for as long as its process lives, and with an inactive request on
// top Android routes as if nobody had asked: TalkBack back on Bluetooth. Ours
// was asked once and never again. Now Android's own events decide it, with no
// clock: the communication device changing, the audio mode changing, an
// output coming or going (OnCommunicationDeviceChangedListener,
// OnModeChangedListener, AudioDeviceCallback, on our own thread). When the
// device is no longer the built-in speaker while our request stands, it is
// made again -- which puts it first again -- unless someone is in a call or a
// voice chat: the mode is not NORMAL, or a voice-communication player or
// recording is active; then the end of that session is waited for (playback
// and recording callbacks, registered only meanwhile). And a change of the
// device alone is never answered at once -- an app asks for its device just
// before it plays, and answering would put its voice note on the speaker --
// but at the next playback change: a voice session then is waited out,
// anything else (the screen reader's next sentence) makes the request again.
// Every step is in the log when logging is on.
object PhoneSpeakerRoute {
    private val lock = Any()
    private var requested = false
    // When the request was last made (elapsedRealtime), for the log only: from
    // Android 15 AudioDeviceBroker checks the requesting app's activity 6 s after a
    // request (CHECK_CLIENT_STATE_DELAY_MS), so a route lost about 6 s after every
    // request says the empty player is not counted on that phone.
    @Volatile private var askedAt = 0L
    private var watching = false
    private var appContext: Context? = null
    private var keeper: AudioTrack? = null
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
                    // From Android 14 the request counts only while this app plays (AOSP 43e951b21d7d: an
                    // idle app's routing request is ignored), so the empty player starts first and it counts
                    // the moment it arrives. Deleting the keeper does not simplify this, it silently stops it.
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        try { startKeeper(speaker) }
                        catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "phone speaker: the empty player did not start: " + ex.toString()) }
                    }
                    requested = am.setCommunicationDevice(speaker)
                    if (requested) askedAt = android.os.SystemClock.elapsedRealtime()
                }
                if (!requested) stopKeeper()
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "screen reader voice on the phone speaker: " + (if (requested) "asked" else "refused") }
            } else if (!want && requested) {
                am.clearCommunicationDevice()
                requested = false
                stopKeeper()
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "screen reader voice on the phone speaker: given back" }
            } else if (requested && speaker != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                // The request stands: the empty player must still be started (the audio
                // server restarting kills it).
                startKeeper(speaker)
            }
        }
    }

    // AN EVENT SAID THE ROUTE MAY HAVE MOVED (the route's own thread). `knownType`
    // is the device the listener was handed; otherwise it is asked -- and
    // AudioDeviceBroker.getCommunicationDevice waits while an update is pending
    // (up to SET_COMMUNICATION_DEVICE_TIMEOUT_MS, 3 s), so never on the main
    // thread and never under the lock.
    // `immediate`: the event says a call, a voice chat or another app's voice
    // session has just ENDED, so the request is made again now. A change of the
    // communication device itself may be another app about to talk -- an app asks
    // for its device first and plays after (a voice note held to the ear) -- so
    // then the NEXT playback or recording change decides: a voice session is
    // waited out, anything else (the screen reader's own next sentence) makes the
    // request again. No clock: each request made again follows one of Android's
    // events, and the next sentence is the moment it matters.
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
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) startKeeper(speaker)
                requested = am.setCommunicationDevice(speaker)
                if (requested) askedAt = android.os.SystemClock.elapsedRealtime()
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "phone speaker: asked again (" + why + "; Android was using " + deviceName(type) + "): " + (if (requested) "asked" else "refused"))
            }
        } catch (ex: Throwable) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "phone speaker recheck: " + ex.toString())
        }
    }

    // Media playing now (the log only). On a phone where media and the screen
    // reader's voice play through ONE audio output, Android gives that output the
    // device of the first of their strategies in its list (AudioPolicyManager.
    // getNewOutputDevices): Android 14 and 15 number the strategies in the config's
    // order, accessibility before media, so media comes to the phone speaker while
    // the screen reader talks; Android 16 numbers them by their fixed ids, media 0
    // and accessibility 7, so the screen reader follows media to Bluetooth while
    // media plays. No app chooses another app's output, so no request changes that.
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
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

    private fun keeperPlaying(): Boolean {
        val old = keeper ?: return false
        return old.state == AudioTrack.STATE_INITIALIZED && old.playState == AudioTrack.PLAYSTATE_PLAYING
    }

    // Starts the empty player if it is not started already. DO NOT DELETE THIS AS DEAD CODE: an idle app's
    // setCommunicationDevice request is ignored by the platform. AOSP "AudioDeviceBroker: ignore communication
    // route requests by idle apps" (Eric Laurent, June 2023, bug 286545833): "Monitor playback and recording
    // activity for apps in the communication clients stack. If the client is not the audio mode owner or not
    // privileged, do not take its routing request into account. The inactive client remains in the stack."
    // (https://android.googlesource.com/platform/frameworks/base/+/43e951b21d7d%5E%21/)
    // The two other ways to count are owning MODE_IN_COMMUNICATION, which as a screen reader would change how
    // every other app on the phone routes its own audio, and MODIFY_PHONE_STATE, which we do not hold. So this
    // empty track is the documented way for us to be playing. Device check, not build check: speech from the
    // speaker, and from a headset when one is connected.
    // It is never written to, so ITS RATE CANNOT COLOUR ANYTHING - and it is not a bare number either (owner,
    // 2026-12-23: "remove the 16 kHz line itself"). The rate asked for is the one the platform reports for this
    // output; if the platform does not answer, the track is not made at all rather than made at a number we
    // invented.
    private fun startKeeper(speaker: AudioDeviceInfo) {
        if (keeperPlaying()) return
        stopKeeper()
        val rate = try { speaker.sampleRates.firstOrNull { it > 0 } } catch (_: Throwable) { null }
        if (rate == null || rate <= 0) {
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "keeper: the platform reported no sample rate for this output; not making the track" }
            return
        }
        val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(rate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(min, 2048))
            .build()
        try {
            // On the phone speaker from the start: the empty player never wakes Bluetooth.
            track.setPreferredDevice(speaker)
            track.play()
        } catch (ex: Throwable) {
            track.release()
            throw ex
        }
        keeper = track
    }

    private fun stopKeeper() {
        keeper?.let { try { it.release() } catch (_: Throwable) {} }
        keeper = null
    }
}
