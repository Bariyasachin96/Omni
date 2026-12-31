// android.media stand-ins plus Broker: a model of AOSP's AudioDeviceBroker
// communication-route rules, read in frameworks/base services/core/java/com/
// android/server/audio/AudioDeviceBroker.java (android13-release,
// android14-release, android15-release, android16-release):
//   * addCommunicationRouteClient puts a request FIRST (removing the same
//     binder's old one); removeCommunicationRouteClient takes it out by binder.
//   * topCommunicationRouteClient: the audio-mode owner's request if there is a
//     mode owner (a call, a voice chat); else the FIRST request -- on Android 15+
//     only while it is active (CommunicationRouteClient.isActive: privileged, or
//     its uid plays or records); else none.
//   * Android 15+: a request added while inactive, or one whose uid stops
//     playing, is counted active for CHECK_CLIENT_STATE_DELAY_MS (6 s) and then
//     looked at again (setForceCommunicationClientStateAndDelayedCheck).
//   * getCommunicationDevice: the top request's device, else the phone
//     strategy's own (the earpiece here).
//   * a player counts while STARTED and not muted by its own volume
//     (AudioPlaybackConfiguration.isActive); getActivePlaybackConfigurations
//     hands an app only the active ones, anonymized (usage kept), and
//     getActiveRecordingConfigurations keeps the audio source.
// Every callback an app registered is posted to the one queue Q.
@file:Suppress("unused", "UNUSED_PARAMETER")
package android.media

object Q {
    private val queue = ArrayDeque<Runnable>()
    fun post(r: Runnable) { queue.addLast(r) }
    // Runs everything queued, and what that queues; false if it never settles.
    fun drain(limit: Int = 100000): Boolean {
        var n = 0
        while (queue.isNotEmpty()) {
            if (++n > limit) { queue.clear(); return false }
            queue.removeFirst().run()
        }
        return true
    }
    fun clear() = queue.clear()
}

class AudioDeviceInfo(val type: Int) {
    companion object {
        const val TYPE_BUILTIN_EARPIECE = 1
        const val TYPE_BUILTIN_SPEAKER = 2
        const val TYPE_WIRED_HEADSET = 3
        const val TYPE_WIRED_HEADPHONES = 4
        const val TYPE_BLUETOOTH_SCO = 7
        const val TYPE_BLUETOOTH_A2DP = 8
        const val TYPE_BLE_HEADSET = 26
        const val TYPE_BLE_SPEAKER = 27
        const val TYPE_BLE_BROADCAST = 30
    }
}

abstract class AudioDeviceCallback {
    open fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {}
    open fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {}
}

class AudioAttributes private constructor(val usage: Int, val contentType: Int) {
    class Builder {
        private var usage = 0
        private var content = 0
        fun setUsage(u: Int): Builder { usage = u; return this }
        fun setContentType(c: Int): Builder { content = c; return this }
        fun build() = AudioAttributes(usage, content)
    }
    companion object {
        const val USAGE_MEDIA = 1
        const val USAGE_GAME = 14
        const val USAGE_VOICE_COMMUNICATION = 2
        const val USAGE_VOICE_COMMUNICATION_SIGNALLING = 3
        const val USAGE_ASSISTANCE_ACCESSIBILITY = 11
        const val USAGE_ASSISTANCE_SONIFICATION = 12
        const val CONTENT_TYPE_SPEECH = 1
        const val CONTENT_TYPE_SONIFICATION = 4
    }
}

class AudioFormat private constructor() {
    class Builder {
        fun setEncoding(e: Int) = this
        fun setSampleRate(r: Int) = this
        fun setChannelMask(m: Int) = this
        fun build() = AudioFormat()
    }
    companion object {
        const val CHANNEL_OUT_MONO = 4
        const val ENCODING_PCM_16BIT = 2
    }
}

class AudioPlaybackConfiguration(val audioAttributes: AudioAttributes)
class AudioRecordingConfiguration(val clientAudioSource: Int)

class MediaRecorder {
    class AudioSource { companion object { const val MIC = 1; const val VOICE_COMMUNICATION = 7 } }
}

// A player as AudioService's PlaybackActivityMonitor sees it.
class Player(val uid: Int, val usage: Int) {
    var started = false
    // false: muted by its own volume or the like -- or an OEM that does not count
    // a player that never plays a sample (Sim's `keeperCounted`)
    var counted = true
    fun active() = started && counted
}
class Recording(val uid: Int, val source: Int)

// Our app's AudioTrack: a player of the app's uid. The keeper is the only one.
// MODELLED ON THE REAL ONE AS THE APP USES IT NOW (2026-12-30, the owner's "empty track"): a MODE_STATIC track with a
// buffer of zeros, loop points set while it is stopped, played once, and never written again. Two properties matter to the
// model and both are the real platform's: play() makes our uid a playing client, and a track whose own volume is 0 is
// MUTED_BY_CLIENT_VOLUME, which AudioPlaybackConfiguration.isActive() discounts (APC.java 781-783, 795-798) - so the
// volume check here is not decoration, it is the reason the app does not use 0f.
class AudioTrack private constructor(val usage: Int) {
    constructor(attributes: AudioAttributes, format: AudioFormat, bufferSizeInBytes: Int, mode: Int, sessionId: Int)
        : this(attributes.usage) {
            this.mode = mode; this.bufferBytes = bufferSizeInBytes; Broker.tracksMade++
            this.state = if (mode == MODE_STATIC) STATE_NO_STATIC_DATA else STATE_INITIALIZED
        }
    private val player = Player(Broker.APP_UID, usage)
    // THE STATE MACHINE THE PLATFORM ACTUALLY HAS (2026-12-31, and it is why the last keeper never ran): a MODE_STATIC
    // track is STATE_NO_STATIC_DATA (2) when it is constructed, and it becomes STATE_INITIALIZED (1) inside write() once
    // it has data. The stand-in used to report 1 from the start, so the app's pre-write state guard passed here and
    // failed on his phone, and the harness could not see it. The mode is set by the constructor below, so the state is
    // read after that: this field is initialised in initState() from the mode.
    var state = STATE_INITIALIZED
    // The size the platform accepted for this buffer, in frames - the number the server validates the loop window
    // against. The real one reports what it allocated; here it is what was asked for, in the track's own frame size.
    var bufferBytes = 0
    val bufferSizeInFrames: Int get() = if (mode == MODE_STATIC) bufferBytes / 2 else 0
    // The head the mixer has consumed: it advances only while the track is really being served, which is the thing the
    // app's new watch line reads to tell a served static loop from one the server shut down.
    var playbackHeadPosition: Int = 0
        get() = if (playState == PLAYSTATE_PLAYING) field + Broker.headStep else field
    var playState = PLAYSTATE_STOPPED
    var mode = MODE_STREAM
    private var vol = 1.0f
    private var looped = false
    fun setVolume(v: Float) { vol = v }
    fun write(buffer: ByteArray, offset: Int, size: Int): Int {
        // THE WRITE IS WHAT MAKES A STATIC TRACK INITIALIZED (AudioTrack.java: MODE_STATIC stays STATE_NO_STATIC_DATA
        // until it has data). This is the transition the app's guard has to be written against.
        if (mode == MODE_STATIC && state == STATE_NO_STATIC_DATA) state = STATE_INITIALIZED
        Broker.keeperBytes += size
        for (i in offset until offset + size) if (buffer[i].toInt() != 0) { Broker.keeperNonZeroBytes++; break }
        return size
    }
    fun setLoopPoints(start: Int, end: Int, count: Int): Int {
        if (playState == PLAYSTATE_PLAYING) Broker.keeperLoopWhilePlaying++
        looped = count == -1 && end > start; return SUCCESS
    }
    fun setPreferredDevice(d: AudioDeviceInfo?): Boolean = true
    fun play() {
        Broker.keeperPlays++
        playState = PLAYSTATE_PLAYING
        // A client-muted player is not active; a player the harness is told not to count is not either.
        player.counted = Broker.keeperCounted && vol != 0f
        player.started = true
        Broker.players.add(player)
        Broker.playbackChanged()
    }
    fun stop() {
        if (playState != PLAYSTATE_PLAYING) return
        playState = PLAYSTATE_STOPPED
        Broker.players.remove(player)
        Broker.playbackChanged()
    }
    fun release() {
        if (state == STATE_UNINITIALIZED) return
        stop()
        state = STATE_UNINITIALIZED
        Broker.tracksReleased++
    }
    class Builder {
        private var usage = 0
        fun setAudioAttributes(a: AudioAttributes): Builder { usage = a.usage; return this }
        fun setAudioFormat(f: AudioFormat) = this
        fun setTransferMode(m: Int) = this
        fun setBufferSizeInBytes(n: Int) = this
        fun build(): AudioTrack { Broker.tracksMade++; return AudioTrack(usage) }
    }
    companion object {
        const val STATE_UNINITIALIZED = 0
        const val STATE_INITIALIZED = 1
        // THE THIRD STATE, AND THE ONE THE LAST KEEPER DIED ON (2026-12-31): a MODE_STATIC track sits here from its
        // constructor until write() gives it data. AudioTrack.java, STATE_NO_STATIC_DATA = 2.
        const val STATE_NO_STATIC_DATA = 2
        const val PLAYSTATE_STOPPED = 1
        const val PLAYSTATE_PLAYING = 3
        const val MODE_STREAM = 1
        const val MODE_STATIC = 0
        const val SUCCESS = 0
        fun getMinBufferSize(rate: Int, ch: Int, enc: Int) = 1280
    }
}

object Broker {
    const val APP_UID = 100
    var version = 35
    var keeperCounted = true
    class Client(val cb: Any, val uid: Int, var device: Int, val privileged: Boolean) {
        var playbackActive = false
        var recordingActive = false
        var forced = false
        // WHEN THIS CLIENT'S OWN SIX-SECOND CHECK IS DUE (2026-12-31). AOSP schedules
        // MSG_CHECK_COMMUNICATION_ROUTE_CLIENT_STATE when a client is ADDED to the route (AudioDeviceBroker), so every
        // request - including the app's own re-ask after a drop - buys six seconds and then is looked at again. The
        // first version of this model ran the check on the scenario's cadence instead, so a re-ask's forced activity
        // was never itself checked and a repair-by-re-ask counted as held. This is the platform's behaviour generating
        // the failure rather than a rule asserted about it.
        var checkAt = -1L
        fun active(v: Int) = if (v < 35) true else (privileged || playbackActive || recordingActive || forced)
    }
    val clients = ArrayList<Client>()
    val players = ArrayList<Player>()
    val recordings = ArrayList<Recording>()
    var mode = AudioManager.MODE_NORMAL
    var modeOwnerUid = 0
    val outputs = arrayListOf(AudioDeviceInfo(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE), AudioDeviceInfo(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
    // the 6 s checks waiting (AudioDeviceBroker's MSG_CHECK_COMMUNICATION_ROUTE_CLIENT_STATE)
    val pendingChecks = LinkedHashSet<Client>()
    var lastDispatched: Int? = null
    // THE BROKER'S OWN CLOCK (2026-12-31): the model's time, advanced by the events the scenario runs.
    var clock = 0L
    const val CHECK_MS = 6000L
    // THE SWITCH, AS THIS FILE CAN SEE IT (2026-12-31): FakeMedia is compiled without EasyVoiceTtsService, so the
    // scenario tells the broker what the switch is on every event rather than this file reaching for the app's field.
    var switchOn = false
    // DROPS: a route that was on the speaker and left it while the switch was on. This is the figure the fix on the
    // uncounted-OEM path has to move - a person hears it as flicker, and a boolean cannot be compared to an ear.
    var drops = 0
    var dropsUncounted = 0
    // DROPS CAUSED BY THE SIX-SECOND EXPIRY ITSELF, which is the failure this model exists for: the route was on the
    // speaker, the platform's check found our client inactive and took it, and the route left. Counted separately from
    // the route-level total because most route changes are legitimate (the switch, Bluetooth, another app) and a figure
    // that mixes them cannot answer whether an OEM that does not count us behaves differently.
    var expiryDrops = 0
    var expiryDropsUncounted = 0
    var onSeconds = 0L
    var tracksMade = 0
    var tracksReleased = 0
    // WHAT THE OWNER ASKED TO BE PROVEN (2026-12-30, through main): the buffer is all zeros, the track is played once,
    // and the loop points are never touched while it plays. Each is counted here from the bytes the app actually writes.
    var keeperBytes = 0
    var keeperNonZeroBytes = 0
    var keeperPlays = 0
    var headStep = 400
    var keeperLoopWhilePlaying = 0
    // our process's AudioManager listeners
    val deviceCallbacks = ArrayList<AudioDeviceCallback>()
    val commListeners = ArrayList<AudioManager.OnCommunicationDeviceChangedListener>()
    val modeListeners = ArrayList<AudioManager.OnModeChangedListener>()
    val playbackCallbacks = ArrayList<AudioManager.AudioPlaybackCallback>()
    val recordingCallbacks = ArrayList<AudioManager.AudioRecordingCallback>()
    var ourRequests = 0
    // THE SERVICE'S OWN DEVICE LIST IS NOT READY AT STARTUP (2026-12-30, from his log of build 1407). AudioService
    // resolves the port id we hand it in ITS list and answers false while that list does not know the id ("invalid
    // portID", AudioService.java 7010-7017), which is what refused every sentence for fourteen seconds on his phone.
    // setSpeakerphoneOn never passes a port id - the broker builds AudioDeviceAttributes(DEVICE_OUT_SPEAKER, "") from a
    // type (AudioDeviceBroker.java 311-318) - so it is not affected, and that difference is what this flag measures.
    var serviceReady = false
    // Sim's look at each request our app makes (who asked, and while what).
    var onOurRequest: () -> Unit = {}

    fun reset(v: Int, counted: Boolean) {
        version = v; keeperCounted = counted
        serviceReady = false
        clients.clear(); players.clear(); recordings.clear(); pendingChecks.clear()
        mode = AudioManager.MODE_NORMAL; modeOwnerUid = 0
        outputs.clear(); outputs.add(AudioDeviceInfo(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)); outputs.add(AudioDeviceInfo(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        lastDispatched = null; tracksMade = 0; tracksReleased = 0; ourRequests = 0
        clock = 0L; drops = 0; dropsUncounted = 0; expiryDrops = 0; expiryDropsUncounted = 0; onSeconds = 0L; switchOn = false
        keeperBytes = 0; keeperNonZeroBytes = 0; keeperPlays = 0; keeperLoopWhilePlaying = 0
        deviceCallbacks.clear(); commListeners.clear(); modeListeners.clear(); playbackCallbacks.clear(); recordingCallbacks.clear()
    }

    fun top(): Client? {
        if (modeOwnerUid != 0) return clients.firstOrNull { it.uid == modeOwnerUid }
        val first = clients.firstOrNull() ?: return null
        return if (first.active(version)) first else null
    }
    fun commDevice(): Int = top()?.device ?: AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
    // IS ANOTHER APP'S REQUEST AHEAD OF OURS RIGHT NOW? AudioDeviceBroker inserts a new request at the FRONT of the list
    // (2676) and makes the top client's device the route (505-523), so a newer ask takes the route until that client goes
    // inactive at the six-second check. The tree does not re-ask (owner, 2026-12-30), so this is the one case where a
    // sentence is not on the speaker and the design accepts it; it is counted apart from a route that is wrong for no
    // reason, which is what the keeper exists to prevent.
    fun otherOnTop(): Boolean = clients.firstOrNull()?.let { it.uid != APP_UID } ?: false

    // The communication device changed: every listener hears it.
    fun routeChanged() {
        val now = commDevice()
        if (now == lastDispatched) return
        // A ROUTE THAT WAS ON THE SPEAKER AND LEFT IT WHILE THE SWITCH IS ON IS A DROP (2026-12-31), counted here at
        // the moment it happens rather than inferred at the end. On a phone that does not count our silent track this
        // is the audible event: the six-second check takes the client, the route goes, the app re-asks, it comes back,
        // and six seconds later it goes again.
        if (lastDispatched == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER && now != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER &&
            switchOn) { drops++; if (!keeperCounted) dropsUncounted++ }
        lastDispatched = now
        for (l in commListeners.toList()) Q.post { l.onCommunicationDeviceChanged(AudioDeviceInfo(now)) }
    }

    fun add(cb: Any, uid: Int, device: Int, privileged: Boolean) {
        clients.removeAll { it.cb === cb }
        val c = Client(cb, uid, device, privileged)
        c.playbackActive = players.any { it.uid == uid && it.active() }
        c.recordingActive = recordings.any { it.uid == uid }
        clients.add(0, c)
        if (version >= 35 && !c.active(version)) { c.forced = true; schedule(c) }
        routeChanged()
    }
    fun remove(cb: Any) {
        val c = clients.firstOrNull { it.cb === cb } ?: return
        clients.remove(c); pendingChecks.remove(c)
        routeChanged()
    }

    // updateCommunicationRouteClientsActivity, on every playback change.
    fun playbackChanged() {
        if (version >= 35) for (c in clients) {
            val was = c.active(version)
            val now = players.any { it.uid == c.uid && it.active() }
            c.playbackActive = now
            if (now) { c.forced = false; c.checkAt = -1L; pendingChecks.remove(c) }
            else if (was && !c.active(version)) { c.forced = true; schedule(c) }
        }
        routeChanged()
        val configs = players.filter { it.active() }.map { AudioPlaybackConfiguration(AudioAttributes.Builder().setUsage(it.usage).build()) }.toMutableList()
        for (cb in playbackCallbacks.toList()) Q.post { cb.onPlaybackConfigChanged(configs) }
    }
    fun recordingChanged() {
        if (version >= 35) for (c in clients) {
            val now = recordings.any { it.uid == c.uid }
            c.recordingActive = now
            if (now) { c.forced = false; pendingChecks.remove(c) }
        }
        routeChanged()
        val configs = recordings.map { AudioRecordingConfiguration(it.source) }.toMutableList()
        for (cb in recordingCallbacks.toList()) Q.post { cb.onRecordingConfigChanged(configs) }
    }
    fun schedule(c: Client) { c.checkAt = clock + CHECK_MS; pendingChecks.add(c) }
    // TIME PASSES, AND EVERY CLIENT WHOSE OWN CHECK IS DUE IS LOOKED AT (2026-12-31). AudioDeviceBroker's
    // MSG_CHECK_COMMUNICATION_ROUTE_CLIENT_STATE removes a client that is not active (2652-2663) and recomputes the
    // route, which is how a silent app's ask stops mattering after six seconds - and why a re-ask buys six more and
    // then expires in turn.
    fun advance(ms: Long) {
        clock += ms
        if (switchOn) onSeconds += ms / 1000
        var removed = false
        for (c in clients.toList()) {
            if (c.checkAt >= 0 && c.checkAt <= clock) {
                c.checkAt = -1L
                c.forced = false
                if (!c.active(version)) {
                    // THE EXPIRY IS ABOUT TO TAKE THE ROUTE, so this is the drop the failure is made of.
                    if (switchOn && lastDispatched == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER && clients.firstOrNull() === c) {
                        expiryDrops++
                        if (!keeperCounted) expiryDropsUncounted++
                    }
                    clients.remove(c); pendingChecks.remove(c); removed = true
                }
            }
        }
        if (removed) routeChanged()
    }
    // Six seconds pass: kept as the name the six-second scenario uses, and it is one advance of one check window.
    fun sixSeconds() = advance(CHECK_MS)
    fun setMode(uid: Int, m: Int) {
        if (m == mode && (m == AudioManager.MODE_NORMAL || uid == modeOwnerUid)) return
        mode = m
        modeOwnerUid = if (m == AudioManager.MODE_NORMAL) 0 else uid
        routeChanged()
        for (l in modeListeners.toList()) Q.post { l.onModeChanged(m) }
    }
    fun bluetooth(on: Boolean) {
        val has = outputs.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
        if (on == has) return
        val bt = AudioDeviceInfo(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        if (on) outputs.add(bt) else outputs.removeAll { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
        for (cb in deviceCallbacks.toList()) Q.post { if (on) cb.onAudioDevicesAdded(arrayOf(bt)) else cb.onAudioDevicesRemoved(arrayOf(bt)) }
    }
}

class AudioManager {
    fun interface OnCommunicationDeviceChangedListener { fun onCommunicationDeviceChanged(device: AudioDeviceInfo?) }
    fun interface OnModeChangedListener { fun onModeChanged(mode: Int) }
    abstract class AudioPlaybackCallback { open fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) {} }
    abstract class AudioRecordingCallback { open fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) {} }

    val mode: Int get() = Broker.mode
    val communicationDevice: AudioDeviceInfo? get() = AudioDeviceInfo(Broker.commDevice())
    val availableCommunicationDevices: List<AudioDeviceInfo> get() = Broker.outputs.filter { it.type != AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
    val activePlaybackConfigurations: List<AudioPlaybackConfiguration>
        get() = Broker.players.filter { it.active() }.map { AudioPlaybackConfiguration(AudioAttributes.Builder().setUsage(it.usage).build()) }
    val activeRecordingConfigurations: List<AudioRecordingConfiguration>
        get() = Broker.recordings.map { AudioRecordingConfiguration(it.source) }
    // THE APPLIED ROUTE, NOT THE REQUESTED ONE (2026-12-31, through main). The accessibility strategy's device is the one
    // the ACTIVE communication client asked for; when no client is active - which is what the six-second check leaves
    // behind, unless something is playing on that uid - the strategy falls back to the earpiece. Returning the requested
    // device unconditionally would make every gate in the app answer "already right", the six-second scenario could never
    // go red, and the sim would pass while the phone fails. This is the thing under test, so it is modelled from the
    // broker's own rule (top() = the active client) rather than from what we wish were true.
    fun getAudioDevicesForAttributes(attributes: AudioAttributes): List<AudioDeviceInfo> =
        listOf(AudioDeviceInfo(Broker.commDevice()))
    fun getDevices(flags: Int): Array<AudioDeviceInfo> = Broker.outputs.toTypedArray()
    fun setCommunicationDevice(device: AudioDeviceInfo): Boolean {
        // Refused while the service's list is not ready: the id we pass does not resolve there.
        if (!Broker.serviceReady) return false
        Broker.ourRequests++
        Broker.onOurRequest()
        Broker.add(this, Broker.APP_UID, device.type, false)
        return true
    }
    fun clearCommunicationDevice() { Broker.remove(this) }
    // THE LEGACY PAIR, modelled as the real broker models it (2026-12-30): from Android 12 AudioService.setSpeakerphoneOn
    // posts the same CommunicationDeviceInfo to the same client stack, so it is the same request for the speaker, and
    // isSpeakerphoneOn() is isDeviceOnForCommunication(TYPE_BUILTIN_SPEAKER) - the device the top client asked for, which
    // turns true as soon as that request is in, before the route is written.
    fun setSpeakerphoneOn(on: Boolean) {
        if (on) {
            Broker.ourRequests++
            Broker.onOurRequest()
            Broker.add(this, Broker.APP_UID, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, false)
        } else {
            Broker.remove(this)
        }
    }
    val isSpeakerphoneOn: Boolean get() = Broker.commDevice() == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
    fun registerAudioDeviceCallback(cb: AudioDeviceCallback, handler: android.os.Handler?) {
        Broker.deviceCallbacks.add(cb)
        val now = Broker.outputs.toTypedArray()
        Q.post { cb.onAudioDevicesAdded(now) }
    }
    fun unregisterAudioDeviceCallback(cb: AudioDeviceCallback) { Broker.deviceCallbacks.remove(cb) }
    fun addOnCommunicationDeviceChangedListener(executor: java.util.concurrent.Executor, l: OnCommunicationDeviceChangedListener) { Broker.commListeners.add(l) }
    fun removeOnCommunicationDeviceChangedListener(l: OnCommunicationDeviceChangedListener) { Broker.commListeners.remove(l) }
    fun addOnModeChangedListener(executor: java.util.concurrent.Executor, l: OnModeChangedListener) { Broker.modeListeners.add(l) }
    fun removeOnModeChangedListener(l: OnModeChangedListener) { Broker.modeListeners.remove(l) }
    fun registerAudioPlaybackCallback(cb: AudioPlaybackCallback, handler: android.os.Handler?) { Broker.playbackCallbacks.add(cb) }
    fun unregisterAudioPlaybackCallback(cb: AudioPlaybackCallback) { Broker.playbackCallbacks.remove(cb) }
    fun registerAudioRecordingCallback(cb: AudioRecordingCallback, handler: android.os.Handler?) { Broker.recordingCallbacks.add(cb) }
    fun unregisterAudioRecordingCallback(cb: AudioRecordingCallback) { Broker.recordingCallbacks.remove(cb) }
    companion object {
        const val GET_DEVICES_OUTPUTS = 2
        const val MODE_NORMAL = 0
        const val MODE_IN_CALL = 2
        const val MODE_IN_COMMUNICATION = 3
        const val AUDIO_SESSION_ID_GENERATE = 0
    }
}
