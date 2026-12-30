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
    // THE ROUTE MOVED, SO WE ASK AGAIN - ON THE EVENT, NOT ON A TIMER (2026-12-30, from his own log). In build 1407 the
    // ask was accepted and the phone speaker was used, then the communication device was taken back about 25 seconds
    // later - a recompute, not the six-second idle check - and the app re-asked on that event and got it back. The keeper
    // commit deleted that re-ask along with the per-sentence one, and nothing replaced it, so in 1413/1415 an expiry was
    // permanent. (The keeper itself is gone: it could never be created on his device - AudioTrack state 2, every
    // attempt - so it never ran on any build, and the re-ask is the one mechanism that does.) This is the replacement: it answers the two events that actually move the route, it never runs on a
    // timer, it never asks at a sentence, and it never waits.
    // WHAT IT WILL NOT DO: ask during a call or while another app is talking (that is how a re-ask steals a voice route),
    // and ask when the device is already the phone speaker. Both guards are the ones recheck had.
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun reask(app: Context, why: String) {
        val am = app.getSystemService<AudioManager>() ?: return
        synchronized(lock) { if (!watching || !EasyVoiceTtsService.phoneSpeakerFlag) return }
        if (am.mode != AudioManager.MODE_NORMAL) return
        if (speakerphoneOn(am)) return
        if (inVoiceSession(am)) return
        synchronized(lock) {
            if (!watching || !EasyVoiceTtsService.phoneSpeakerFlag) return
            askSpeakerphone(am)
            requested = true
            askedAt = android.os.SystemClock.elapsedRealtime()
            EasyVoiceLogger.info(EasyVoiceLogger.TAG, "phone speaker: asked again (" + why + ", mode " + am.mode + ")")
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
                // THE ASK, AND NOTHING ELSE (owner, 2026-12-30, through main: "दोनों चीज क्यों, जो चल रही है वही चीज रखो" -
                // why both things, keep the one that is working). The silent track is gone: on his phone it could never be
                // created at all (AudioTrack state 2, every attempt), so it never ran on any build. Sync runs on the rare
                // events only - the service starting, the switch, and a device coming or going. NOT A TIMER.
                askSpeakerphone(am)
                requested = true
                askedAt = android.os.SystemClock.elapsedRealtime()
                EasyVoiceLogger.info(EasyVoiceLogger.TAG, "phone speaker: asked for the phone speaker (mode " + am.mode +
                    ", outputs " + am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type } + ")")
            } else if (on) {
                // NOTHING ASKED, AND WHY (2026-12-30, from his phone: "with the switch on it does not separate at all").
                // The old code was silent in this branch when nothing had been asked yet, which is the one state that
                // cannot be told apart from a request that was made and dropped. One line, only when the switch is on.
                EasyVoiceLogger.info(EasyVoiceLogger.TAG, "phone speaker: nothing asked yet (mode " + am.mode +
                    ", outputs " + am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type } +
                    ", switch on, call " + (if (callUp) "up" else "none") + ")")
                if (requested) {
                    giveBackSpeakerphone(am)
                    requested = false
                    EasyVoiceLogger.info(EasyVoiceLogger.TAG, "phone speaker: given back (" +
                        (if (callUp) "a call took the route" else if (!on) "the switch is off" else "no Bluetooth output is connected") + ")")
                }
            } else if (requested) {
                giveBackSpeakerphone(am)
                requested = false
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
        private val comm = AudioManager.OnCommunicationDeviceChangedListener { d ->
            // d is nullable in the framework's Kotlin signature; a null device is not the speaker, but with no device named
            // there is nothing to answer either, so it is treated as "not ours to move".
            if (d != null && d.type != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) waitForPlayback()
        }
        private var waiting = false
        private val playback = object : AudioManager.AudioPlaybackCallback() {
            override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) { answered() }
        }
        private val recording = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) { answered() }
        }
        private fun waitForPlayback() {
            handler.post {
                if (waiting) return@post
                waiting = true
                am.registerAudioPlaybackCallback(playback, handler)
                am.registerAudioRecordingCallback(recording, handler)
            }
        }
        private fun answered() {
            if (!waiting || inVoiceSession(am)) return
            endWait()
            appContext?.let { reask(it, "a playback change with no voice session") }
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
                        appContext?.getSystemService<AudioManager>()?.let { giveBackSpeakerphone(it) }
                        requested = false
                        EasyVoiceLogger.error(EasyVoiceLogger.TAG, "phone speaker: given back (" + why + ", mode " + mode + ")")
                    }
                }
            }
        }
    }
}
