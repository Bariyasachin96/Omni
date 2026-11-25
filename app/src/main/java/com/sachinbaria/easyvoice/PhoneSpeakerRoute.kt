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
object PhoneSpeakerRoute {
    private val lock = Any()
    private var requested = false
    private var watching = false
    private var appContext: Context? = null
    private var keeper: AudioTrack? = null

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
            val speaker = if (want) am.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER } else null
            if (want && !requested) {
                if (speaker != null) {
                    // From Android 14 the request counts only while this app plays: the
                    // empty player starts first, so it counts the moment it arrives.
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        try { startKeeper(speaker) }
                        catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "phone speaker: the empty player did not start: " + ex.toString()) }
                    }
                    requested = am.setCommunicationDevice(speaker)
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

    // Starts the empty player if it is not started already. It is never written to.
    private fun startKeeper(speaker: AudioDeviceInfo) {
        val old = keeper
        if (old != null && old.state == AudioTrack.STATE_INITIALIZED && old.playState == AudioTrack.PLAYSTATE_PLAYING) return
        stopKeeper()
        val rate = 16000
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
