package com.sachinbaria.easyvoice
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import androidx.annotation.RequiresApi
// THE SCREEN READER'S VOICE ON THE PHONE, MEDIA ON BLUETOOTH (owner, 2026-11-21:
// "phone per apna screen reader ki awaaz aana aur media volume jo hai vah
// bluetooth speaker per aana bus Yahi kam hai"). A separate feature: its own
// switch on the Advanced tab, tied to no other setting.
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
//     Android 13 as it is; from Android 14 only while this app's own uid plays or
//     records something (CommunicationRouteClient.isActive), and for 6 s after it
//     stops (CHECK_CLIENT_STATE_DELAY_MS). Easy Voice plays no audio of its own
//     -- the engine does, in its process -- so from Android 14 a silent track of
//     ours plays while a text is spoken. It carries no speech.
//   * During a call the calling app's route is the one used; this request is not.
// So: while the switch is on and a Bluetooth audio output is connected, the
// built-in speaker is asked for; otherwise nothing is asked and Android routes as
// it always does (wired headphones, a hearing aid, no Bluetooth: untouched).
// Below Android 13 nothing can do this and the switch is not shown.
object PhoneSpeakerRoute {
    private val lock = Any()
    @Volatile private var requested = false
    private var watching = false
    private var appContext: Context? = null
    private var silence: AudioTrack? = null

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
        val am = app.getSystemService(AudioManager::class.java) ?: return
        synchronized(lock) {
            val on = EasyVoiceTtsService.phoneSpeakerFlag
            if (on && !watching) {
                appContext = app
                watching = true
                // Answers at once with the outputs connected now (onAudioDevicesAdded).
                am.registerAudioDeviceCallback(devices, null)
            } else if (!on && watching) {
                am.unregisterAudioDeviceCallback(devices)
                watching = false
            }
            // Bluetooth outputs that carry media (A2DP, LE audio). A hearing aid or
            // a calls-only headset is not one: the speech stays where Android puts it.
            val bluetoothMedia = intArrayOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_BLE_BROADCAST)
            val want = on && am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in bluetoothMedia }
            if (want && !requested) {
                val speaker = am.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                requested = speaker != null && am.setCommunicationDevice(speaker)
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "screen reader voice on the phone speaker: " + (if (requested) "asked" else "refused") }
            } else if (!want && requested) {
                am.clearCommunicationDevice()
                requested = false
                silence?.let { try { it.pause() } catch (_: Throwable) {} }
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "screen reader voice on the phone speaker: given back" }
            }
            if (!on) { silence?.let { try { it.release() } catch (_: Throwable) {} }; silence = null }
        }
    }

    // A text is about to be spoken / has ended (onSynthesizeText). One volatile
    // read when the feature is not in use.
    @JvmStatic fun speechStarted() {
        if (!requested || Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        try {
            synchronized(lock) {
                if (!requested) return
                val track = silence ?: buildSilence().also { silence = it }
                if (track.playState != AudioTrack.PLAYSTATE_PLAYING) track.play()
            }
        } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "phone speaker silence: " + ex.toString()) }
    }
    @JvmStatic fun speechEnded() {
        if (silence == null) return
        try {
            synchronized(lock) {
                val track = silence ?: return
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) track.pause()
            }
        } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "phone speaker silence: " + ex.toString()) }
    }

    // 100 ms of zeros, looped by the track itself: no thread writes to it.
    private fun buildSilence(): AudioTrack {
        val rate = 16000
        val frames = rate / 10
        val bytes = frames * 2
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(rate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(bytes)
            .build()
        track.write(ByteArray(bytes), 0, bytes)
        track.setLoopPoints(0, frames, -1)
        return track
    }
}
