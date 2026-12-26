package com.sachinbaria.easyvoice
import android.app.Notification
import android.content.Context
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.os.Build
import android.speech.tts.SynthesisCallback
import android.speech.tts.SynthesisRequest
import android.speech.tts.TextToSpeech
import android.speech.tts.TextToSpeechService
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.text.style.LocaleSpan
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.core.content.getSystemService
import androidx.core.text.getSpans
import androidx.core.text.toSpannable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
// HOW LONG A RESTORE'S INIT MAY TAKE BEFORE THE CLOCK GIVES IT UP (J-21). It is
// 30 s because EngineFinder's scan uses 30 s and that is the only number the app
// had; it is NOT derived from anything. The restore now logs the time every init
// actually took (RestoreInitListener), so a week of the owner's own use can set
// this above the slowest legitimate answer instead of guessing it.
private const val RESTORE_INIT_BOUND_MS = 30000L
data class TextChunk(var text: String, var lang: String, var typeCode: Int = 0, var forcedEngine: String? = null, var forcedLocale: String? = null, var forcedVariant: String? = null) {
    // toIso3(lang) worked out once per chunk (owner, 2026-10-06): the prefetch,
    // the queue-ahead, speakChunk and onDone each converted the same chunk's
    // language again. Keyed by `lang` itself, so a chunk whose language is
    // reassigned converts the new one; one immutable pair, so a reader on
    // another thread sees a key and its value together or neither.
    @Volatile private var iso3Memo: Pair<String, String>? = null
    fun iso3(): String {
        val l = lang
        val memo = iso3Memo
        if (memo != null && memo.first == l) return memo.second
        return iso3OfCode(l).also { iso3Memo = Pair(l, it) }
    }
}
// ONE speak() FOR NEIGHBOURING TEXT OF ONE LANGUAGE (owner, 2026-11-06:
// "switching or fast kar dena hai ... latency bilkul bhi nahin chahie").
// The segmenter cuts the text wherever the script buffer changes, and a symbol
// outside c3.w's Latin blocks -- an arrow, a music note, a CJK middle dot --
// is a non-Latin piece of its own. Each detected run became its own chunk, so
// its own speak(): its own utterance in the engine, with its own synthesis
// start, its own AudioTrack and its own sentence-final pause. "Tap → next" was
// three utterances and "lua・13 new messages from 7 chats" three, all of them
// English (the real core, 2026-11-06). Neighbouring DETECTED runs whose final
// language is the same are now one chunk, the text joined exactly as it was.
// Nothing else joins: a locale span, and a number, punctuation or emoji piece
// read in its "Specific language" (types 3/4/5), stay chunks of their own and
// end the run. Mixed and multilingual modes; dual and auto build no such runs.
// Proof: tools/verify/runjoin/run.sh lifts this class.
class ChunkJoiner(private val chunks: MutableList<TextChunk>) {
    private var last: TextChunk? = null
    fun detected(text: String, lang: String) {
        val prev = last
        if (prev != null && prev.lang == lang) prev.text += text
        else { val chunk = TextChunk(text, lang); chunks.add(chunk); last = chunk }
    }
    fun separate(chunk: TextChunk) { chunks.add(chunk); last = null }
}
class EasyVoiceTtsService : TextToSpeechService() {
    private val enginePool = java.util.concurrent.CopyOnWriteArrayList<EngineWrapper>()
    // THE SERVICE'S ONE MAIN-LOOPER HANDLER (2026-09-23). There were three --
    // the init walk's, onMainThread's and the restores' -- plus a new Handler
    // built for every chunk spoken, all on the same looper. One does all of it;
    // every post is removed by identity (removeCallbacks(runnable)), never by
    // clearing the queue, so they cannot disturb each other.
    //
    // ASYNCHRONOUS, from androidx (HandlerCompat.createAsync: the public
    // Handler.createAsync on API 28+, the hidden async constructor below it).
    // The settings screens run in this same process, and while one is drawing,
    // the view system puts a SYNC BARRIER on the main queue that holds every
    // ordinary message until the frame is done. The next chunk's hop, the
    // engine init callbacks and the restores go past that barrier instead of
    // waiting behind a frame. Same thread and the same order among our own
    // posts; the only thing that changes is that UI drawing can no longer delay
    // speech.
    private val mainHandler: android.os.Handler = androidx.core.os.HandlerCompat.createAsync(android.os.Looper.getMainLooper())
    // THE SPEAK THREAD (owner, 2026-10-01). Every step of an utterance after its
    // first chunk -- the next chunk, the prefetch, the chunk queued ahead, the
    // hand-over after an error or an engine's death -- runs here, one at a time,
    // as it used to on the main looper. Those steps share currentPair, the queue
    // and the queued chunk without locks, so they must stay on ONE thread; this
    // one does nothing else, so the settings screens, a restore or a scan on the
    // main thread can no longer hold the next chunk up.
    private val speakThread = android.os.HandlerThread("EasyVoiceSpeak", android.os.Process.THREAD_PRIORITY_AUDIO).also { it.start() }
    private val speakHandler: android.os.Handler = androidx.core.os.HandlerCompat.createAsync(speakThread.looper)
    // NO KEEP-ALIVE, NO COMPONENTS (2026-12-24). engineComponents, engineServicesStarted and
    // engineStartRefused described the engine service we used to resolve, start and watch; with the hold gone
    // there is nothing to resolve and nothing to start. See the commit and the note where the binding used to be.
    // Only a thread that sets this may wait: the synthesis thread, or the speak
    // thread's next-chunk load. Never the main thread, never with a lock held.
    // See docs/CODE_NOTES.md, "The speech service".
    private val mayAwaitEngine = java.lang.ThreadLocal<Boolean>()
    private fun engineSettled() {
        synchronized(syncLock) { syncLock.notifyAll() }
        engineEventsFlow.update { it + 1 }
    }
    private fun engineIsStarting(rawPkg: String): Boolean {
        val norm = normPkg(rawPkg)
        for (wrapper in enginePool) {
            if (wrapper.pkg == norm) return wrapper.state == 0 || wrapper.state == 1
        }
        return false
    }
    private fun awaitEngineStarting(langCode: String?) {
        if (mayAwaitEngine.get() != true || langCode.isNullOrEmpty()) return
        if (android.os.Looper.getMainLooper().isCurrentThread) return
        // Fast path: once every engine has answered there is nothing to wait for.
        var anyStarting = false
        try {
            for (wrapper in enginePool) {
                val state = wrapper.state
                if (state == 0 || state == 1) { anyStarting = true; break }
            }
        } catch (_: Throwable) { anyStarting = true }
        if (!anyStarting) return
        val rawPkg = try { LangStore.engineFor(iso3OfCode(langCode.lowercase()), modeInt) } catch (_: Throwable) { "" }
        if (rawPkg.isEmpty() || rawPkg.equals("disable", true)) return
        awaitEngineSettled(rawPkg, "")
    }
    private fun awaitEngineSettled(rawPkg: String, note: String) {
        val norm = normPkg(rawPkg)
        val generation = synthesisGeneration
        var waitedSince = 0L
        synchronized(syncLock) {
            while (!destroyed && generation == synthesisGeneration && !isStopped && !isFlushed) {
                var settling = false
                try {
                    for (wrapper in enginePool) {
                        if (wrapper.pkg == norm) { settling = wrapper.state == 0 || wrapper.state == 1; break }
                    }
                } catch (_: Throwable) { settling = false }
                if (!settling) break
                if (waitedSince == 0L) {
                    waitedSince = android.os.SystemClock.uptimeMillis()
                    EasyVoiceLogger.error(EasyVoiceLogger.TAG, rawPkg + " is still starting -- waiting for it" + note)
                }
                try { syncLock.wait() } catch (_: InterruptedException) { break }
            }
        }
        if (waitedSince != 0L) EasyVoiceLogger.error(EasyVoiceLogger.TAG, rawPkg + " waited " + (android.os.SystemClock.uptimeMillis() - waitedSince) + " ms")
    }
    // Not the Test button's engine any more: AOSP stops only the caller's own
    // item on a flush, so the reader's speech would queue behind it up to the
    // 30 s init watchdog. Voice setup waits on engineEvents instead.
    private fun awaitAppEngineStarting(rawPkg: String, note: String = " (app voice)") {
        if (rawPkg.isEmpty() || android.os.Looper.getMainLooper().isCurrentThread) return
        awaitEngineSettled(rawPkg, note)
    }
    private fun appEngineUsable(rawPkg: String): Boolean {
        if (InAppVoices.isInApp(rawPkg)) return try { InAppVoices.hasVoices(this, rawPkg) } catch (_: Throwable) { false }
        val norm = normPkg(rawPkg)
        return try {
            var usable = false
            for (wrapper in enginePool) {
                if (wrapper.pkg == norm) { usable = wrapper.state == 0 || wrapper.state == 1 || wrapper.state == 2; break }
            }
            usable
        } catch (_: Throwable) { false }
    }
    @Volatile var engineIndex = -1
    // java.lang.Object on purpose: wait() and notifyAll() are ITS methods and
    // kotlin.Any does not expose them, so this is the one place the compiler's
    // "use kotlin.Any" advice does not apply.
    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
    private val syncLock = Object()
    @Volatile private var isStopped = false
    @Volatile private var isFlushed = false
    // ---- AN INTERRUPT THAT ARRIVES BETWEEN TWO UTTERANCES (owner, 2026-11-04) --
    // "jaldi-jaldi swipe karta hai to ... pahla wala text bolna jari rakhta hai
    // fir dusra wala text bolata hi nahin hai jab tak pahla wala text band nahin
    // ho jata ... kabhi kabhar." Read in AOSP (TextToSpeechService, the same in
    // android-7.0.0_r1, android-10.0.0_r1 and main): SynthesisSpeechItem.playImpl
    // sets mSynthesisCallback under its lock and only THEN calls our
    // onSynthesizeText; stopImpl, on the reader's binder thread, calls
    // synthesisCallback.stop() and then our onStop() as soon as that callback is
    // set. So the reader's next swipe can run our onStop() for an utterance
    // whose onSynthesizeText has not reached its first line yet -- and that
    // first line used to set isStopped/isFlushed back to false. The stop was
    // lost: the utterance spoke to its end with the synthesis thread parked on
    // it, and the next utterance waited in AOSP's queue behind it -- the report,
    // exactly. stopsSeen counts every onStop(); stopsAtLastEnd is its value when
    // the last onSynthesizeText returned. Both under syncLock.
    private var stopsSeen = 0L
    private var stopsAtLastEnd = 0L
    // ---- WHICH UTTERANCE A CALLBACK BELONGS TO ------------------------------
    // Bumped once at the top of every onSynthesizeText and captured by that
    // utterance's listener closures. Three different threads touch the speaking
    // state -- the screen reader's synthesis thread runs onSynthesizeText, the
    // target engine's callbacks arrive on OUR binder threads, and onDone posts
    // the next-chunk step to the main looper -- and until this existed nothing
    // said which utterance an arriving callback belonged to.
    //
    // Only onSynthesizeText writes it, and AOSP guarantees exactly one writer:
    // SynthHandler is a single HandlerThread, SpeechItem.play() throws on a
    // second call, and playImpl() is the only caller of onSynthesizeText. So the
    // read-modify-write needs no lock; @Volatile is for the readers.
    @Volatile private var synthesisGeneration = 0
    // ---- WHO IS SPEAKING, so engine death can unblock the wait ---------------
    // onSynthesizeText ends by parking the SCREEN READER'S synthesis thread on
    // syncLock until the utterance listener sets isStopped or isFlushed. If the
    // target engine accepts a speak() and then never calls back, that thread
    // parks forever -- the screen reader has one synthesis thread, so from that
    // moment the whole device stops speaking. AutoTtsService:2165 has the same
    // bare o.wait() and the same defect.
    //
    // THERE IS NO TIMEOUT HERE, AND THERE MUST NEVER BE ONE. A clock cannot tell
    // "this engine is dead" from "this paragraph is long", so any number picked
    // is a guess that either cuts off real speech or leaves the hang in place.
    // Android already reports the real event.
    //
    // WHY AN EVENT IS ENOUGH -- read from AOSP, not assumed:
    //   * TextToSpeechService dispatches onDone, onError or onStop for every
    //     speech item it processes, and dispatchOnError(ERROR_SERVICE) even for
    //     items it refuses. So a live engine ALWAYS calls back.
    //   * The one path with no callback is the engine's process going away.
    //     TextToSpeech's own Connection.onServiceDisconnected just sets
    //     mService = null and tells the app nothing (dispatchOnInit(ERROR) fires
    //     only if a connect was still in flight), which is exactly why this hung.
    //   * WE USED TO HOLD OUR OWN BINDING to every engine, and this comment used to say so -- bindEngineKeepAlive
    //     was
    //     called for each one as the pool is built, and Android called onServiceDisconnected / onBindingDied on it
    //     the moment that process died. IT IS DELETED (2026-12-24): the research on the documented path says the
    //     client's own answers are the signal - speak returning ERROR, the listener's onError, getLanguage()
    //     null - and that our binding was what kept a wedged engine alive. What this comment described as a free
    //     signal was in fact the mechanism that made the death never happen.
    //
    // speakingPkg names the engine currently holding the utterance, so the
    // connection callback can tell "the engine I am waiting on died" from "some
    // other engine in the pool died". Cleared when the utterance ends.
    // WHO IS SPEAKING, MIRRORED FOR THE SCAN (2026-12-24). The scan must not read an engine while another one holds
    // the utterance, and speakingPkg is an instance field. One property, so every existing assignment keeps working
    // and there is exactly one place that can forget to mirror it.
    @Volatile private var speakingPkgField: String? = null
    private var speakingPkg: String?
        get() = speakingPkgField
        set(value) { speakingPkgField = value; speakingNowForScan = value }
    // The utterance (its generation) that has a Piper chunk queued ahead of its
    // turn -- behind a chunk of any engine, which speakingPkg names (2026-12-08,
    // queuePiperAhead). Written under syncLock with the commit, read by onStop
    // in the same monitor: an interrupt then stops Piper as well.
    @Volatile private var piperAheadGeneration = -1
    // The live utterance's "say this chunk on another engine", so a client found dead hands the chunk over instead of
    // only ending it. Set by the utterance, called by onEngineGoneFromClientAnswers.
    @Volatile private var retryOnEngineDeath: ((String) -> Boolean)? = null
    // `appCtx` USED TO SIT HERE AND IT LEAKED THE WHOLE SERVICE (2026-09-10).
    // It was `lateinit var appCtx: Context`, assigned `appCtx = this` on the
    // first line of onCreate, and read by NOTHING -- swept for readers across
    // the whole app and there are none.
    //
    // It is the vestige of AutoTTS's `this.h = this`, and the difference is the
    // whole defect: AutoTTS's `h` is an INSTANCE field, so it dies with the
    // service, and it exists because `c3.l0.b(this.h)` -- the licence gate,
    // which is this project's standing carve-out -- reads it. Ours was moved
    // into the COMPANION during the port, which makes it a static holding a
    // strong reference to the Service object for the life of the process,
    // surviving onDestroy and every restart of the service. Our refactor's bug,
    // not AutoTTS's, and with no reader there is nothing to keep.
    //
    // `googleEngineIndex` SAT HERE TOO, AND IT WAS THE SAME MISTAKE (J-03,
    // 2026-12-23). AutoTTS's instance field `h` -- the index of the built-in
    // engine in its walk -- was moved into this companion by the port, where it
    // was a static that nothing ever read: the walk keeps `walkList` and
    // `initializingIndex`, which is what it actually uses. Written once in
    // initFinished and read by no one, it only invited the next reader of the walk
    // to keep it in step by hand. Deleted with its one assignment.
    var requestVolume = 1.0f
    var requestRate = 1.0f
    var requestPitch = 1.0f
    @Volatile var requestParams: android.os.Bundle? = null
    var initializingIndex = 0
    // THE WALK OWNS ITS LIST (2026-09-23). The walk below indexes a list by
    // initializingIndex across many main-looper messages, and it used to index
    // the companion's engineList -- which LangStore.persistEngines REPLACES from
    // the settings screens in this same process. A scan finishing mid-walk
    // swapped the list under it, so the next step constructed the wrong engine
    // at the wrong index, or ran off the end and left every later engine at
    // state 0 for the life of the process. The walk takes a copy and reads
    // only that.
    private var walkList: ArrayList<String> = ArrayList()
    // TRUE only once setIsoMap has actually reached the native side. It used to
    // be the emptiness of a scratch HashMap, and that was wrong twice -- see
    // initIsoMaps.
    @Volatile private var isoMapPushed = false
    // Set in onCreate just before the startup walk begins (initAllEngines).
    // recoverEngineNotReadyMain reads it: an engine missing from the pool before
    // then is not missing, the walk has not built the pool yet.
    var initDone = false
    // AutoTtsService.w: set once the language list has actually been read.
    @Volatile private var languagesLoaded = false
    private val FOREGROUND_NOTIFICATION_ID = 136549
    private val FOREGROUND_CHANNEL_ID = "tts_channel"
    @Volatile private var lastEnginePkg = ""

    private fun createNotificationChannel() {
        val channel = NotificationChannelCompat.Builder(FOREGROUND_CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
            .setName(getString(R.string.app_name))
            .build()
        NotificationManagerCompat.from(this).createNotificationChannel(channel)
    }
    // AN UTTERANCE THAT PRODUCED NO AUDIO ENDS AS AN ERROR, NOT AS A DONE (2026-12-26).
    // This was `if (!hasFinished()) done()` and nothing else. done() is the right ending
    // AFTER audio; BEFORE any audio it is a lie to the client, and for a client that asked
    // for a FILE it is an exception inside the framework. AOSP's FileSynthesisCallback
    // writes the WAV header in done() from mSampleRateInHz and mAudioFormat, which only
    // start() sets -- so both are 0, AudioFormat.getBytesPerSample(0) throws
    // IllegalArgumentException("Bad audio format 0") BEFORE dispatchOnSuccess, and the
    // client gets neither onDone nor onError and waits for ever. A bare done() on a
    // playback callback is quieter and just as wrong: PlaybackSynthesisCallback.done()
    // logs "done() was called before start() call" and dispatches SUCCESS, so a reader is
    // told it spoke and heard nothing. AOSP calls that "service bad implementation".
    // The contract in SynthesisCallback is that done() has to be called if start() and/or
    // error() was called, and that error() may be called at any stage -- so an utterance
    // that produced no audio ends with error() and then done(), which the client sees as
    // onError.
    // WHERE THIS WAS FOUND: the emulator matrix said "no callback within 120 s" on all
    // twelve API levels for a week and it was read as an emulator limitation. It was this.
    // Run 51902738931, API 36: the engine refused the language at 05:33:57.025 and the
    // catch below logged "Synthesis ended with error: Bad audio format 0" at
    // 05:33:57.032 -- the throw was AOSP's, on our way out.
    // THE CHECK IS AT RUNTIME, NOT PER CALL SITE. Seventeen places end an utterance here
    // (4386, 4813, 4853, 4859, 4896, 4946, 4954, 4981, 5031, 5648, 5654, 5670, 5700,
    // 6229, 6441, 6453, 6500) and only some of them can know statically whether audio was
    // written; hasStarted() is that fact itself, so a site that has spoken keeps exactly
    // the ending it had and a site that has not now says so. One decision in one place,
    // because seventeen copies is how one of them gets missed.
    // A TRACE SECTION THAT CANNOT COST AN UTTERANCE (2026-12-26). Trace.beginSection is a
    // framework call, and INVARIANTS #27 says nothing that can throw may stand between the
    // platform and this class's guard: a Throwable there is a dead process and a screen
    // reader with no voice. So the section is entered inside the guard, and the section
    // that never began is never ended -- an endSection with no begin corrupts the thread's
    // trace, which is worse than no trace at all. Inline: no call of its own on the path.
    private inline fun <T> traced(name: String, block: () -> T): T {
        var began = false
        try {
            android.os.Trace.beginSection(name)
            began = true
            return block()
        } finally {
            if (began) android.os.Trace.endSection()
        }
    }

    private fun finishCallback(callback: SynthesisCallback?) {
        if (callback == null || callback.hasFinished()) return
        // NOT WHEN THE CLIENT ALREADY STOPPED US. AOSP's stop() sets the callback's status to
        // STOPPED and has already told the client onStop; error() would overwrite that status
        // (FileSynthesisCallback.error and PlaybackSynthesisCallback.error both assign it) and
        // the client would get onError for an interrupt it asked for. stopsSeen counts onStop
        // calls and stopsAtLastEnd is its value when the last onSynthesizeText returned -- the
        // count this utterance began with -- so a stop arriving during it is stopsSeen being
        // above that. Both are read under syncLock, as everywhere else in this class.
        val stopped = synchronized(syncLock) { stopsSeen > stopsAtLastEnd }
        if (!callback.hasStarted() && !stopped) {
            try { callback.error(TextToSpeech.ERROR) } catch (_: Throwable) {}
        }
        callback.done()
    }
    // The rate of the sound actually written, and NO BARE NUMBER IS A RATE (owner, 2026-12-23: "remove the
    // 16 kHz line itself"). 0 means NOT KNOWN YET, and nothing starts a callback at an unknown rate: the rate
    // comes from the voice that produced the sound - the Piper voice's own sample_rate, or the rate a piece
    // arrives with - and until one of those exists there is nothing to play at any rate.
    @Volatile private var callbackRate = 0
    @Volatile private var callbackDirect = false
    @Volatile private var callbackCarriesAudio = false
    // THE RATE THE LATE-STOP PROBE OPENS THE UTTERANCE'S OWN TRACK AT, AND WHY IT IS NOT A RATE OF OURS (2026-12-25).
    // The probe has to call start(), which takes a rate, and it is asked before any sound of this utterance exists:
    // the rate of the sound is the voice's and is not known until its first piece (callbackRate is 0 until then, and
    // the owner's rule of 2026-12-23 is that nothing starts a callback at an unknown rate). What the probe opens is a
    // track that carries NONE of our sound -- the sound of such an utterance plays on the engine's own track, or on
    // the player's -- so the only honest rate for it is the device's own output rate, read from the platform, never a
    // bare number standing in for a voice's.
    // AND requestRate IS NOT THIS, which is the change a careful person would otherwise make (2026-12-25): it is
    // `(request?.speechRate ?: 100) / 100.0f` - the client's speech-rate PERCENTAGE, a speed multiplier, 1.0 at
    // normal - so it names no Hz at all. SynthesisRequest has no sample-rate field; the platform's API there is
    // getSpeechRate() and getPitch(), both percentages. 1.0f passed here is one frame per second, and multiplying it
    // into range is the bare-number species the owner removed on 2026-12-23 wearing a more convincing disguise. The
    // sound's rate is the voice's, and this track carries none of the sound.
    // It cannot become a playback rate later: once the callback has been started, the direct sink is excluded by its
    // own condition (it requires hasStarted() == false), so every piece of this utterance's sound still goes to the
    // track that carries it, at the voice's own rate.
    private val probeTrackRate: Int by lazy {
        val asked = try {
            getSystemService<android.media.AudioManager>()
                ?.getProperty(android.media.AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull()
        } catch (_: Throwable) { null }
        // The platform's own ceiling, used only when it will not answer: still in the range start() accepts, and still
        // not a claim about the sound, which is what the rate above is for.
        if (asked != null && asked in 4000..48000) asked else 48000
    }
    private fun startCallback(callback: SynthesisCallback?) {
        // Nothing to start at an unknown rate: the caller writes its first piece and writeToCallback starts the
        // callback with that piece's own rate.
        if (callbackRate <= 0) return
        if (callback?.hasStarted() == false) callback.start(callbackRate, android.media.AudioFormat.ENCODING_PCM_16BIT, 1)
    }
    // The rate is the voice's, never a constant: 22,050 played as 16,000 is
    // three quarters of the pitch.
    private fun writeToCallback(callback: SynthesisCallback?, pcm: ShortArray, rate: Int, gain: Float): Boolean {
        val cb = callback ?: return false
        if (isStopped || isFlushed) return false
        if (!callbackCarriesAudio) {
            // Somebody else started it: its rate is not ours to change.
            if (cb.hasStarted()) return false
            callbackRate = rate
            if (cb.start(rate, android.media.AudioFormat.ENCODING_PCM_16BIT, 1) != TextToSpeech.SUCCESS) {
                // A TRACK THAT WILL NOT START IS NOT A SILENCE (2026-12-25): the chunk's listener ends the utterance
                // with an error, and this line is what says, in logcat and in the log file, why it was not heard.
                EasyVoiceLogger.info(EasyVoiceLogger.TAG, "the callback refused to start at " + rate + " Hz: this utterance is not spoken")
                return false
            }
            callbackCarriesAudio = true
        }
        val scaled = gain.coerceIn(0f, 1f)
        val maxBytes = (cb.maxBufferSize.coerceAtLeast(2) / 2) * 2
        var offset = 0
        while (offset < pcm.size) {
            if (isStopped || isFlushed) return false
            val n = kotlin.math.min(maxBytes / 2, pcm.size - offset)
            val bytes = ByteArray(n * 2)
            // THE SAMPLES ARE WRITTEN AS SHORTS, NOT AS TWO BYTES BY HAND (2026-12-24). The
            // callback's stream is 16-bit little-endian mono (see startCallback above), which is
            // exactly what a LITTLE_ENDIAN ShortBuffer writes: low byte, then high byte, signed.
            // The ByteArray stays because SynthesisCallback has only the byte[] overload.
            val shorts = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            // At 1.0 the multiply is exact, so the samples are identical either way;
            // below 1.0 it is the only place the per-voice share is applied.
            if (scaled == 1f) {
                shorts.put(pcm, offset, n)
            } else {
                for (i in 0 until n) {
                    shorts.put((pcm[offset + i] * scaled).toInt().coerceIn(-32768, 32767).toShort())
                }
            }
            if (cb.audioAvailable(bytes, 0, bytes.size) != TextToSpeech.SUCCESS) return false
            offset += n
        }
        return true
    }
    private fun endSynthesis(callback: SynthesisCallback?, n: String) {
        // A RELEASE THAT WAITED FOR THIS SENTENCE (2026-12-24, see releaseHeldEngine).
        try {
            for (w in ArrayList(enginePool)) {
                if (!w.releaseWanted) continue
                w.releaseWanted = false
                releaseHeldEngine(w.rawPkg, "released now that its sentence has ended")
            }
        } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "deferred release: " + ex.toString()) }
        // THE RECOVERY A FAILED LOAD DEFERRED (2026-12-24): it happens here, once, and not before the sentence it
        // would have cut. A failure that is set aside for the sentence and then forgotten is worse than the
        // tear-down it replaced, so it is performed on the same main thread the immediate path used.
        val deferredRecover = recoverAfterSentence
        if (deferredRecover != null) {
            recoverAfterSentence = null
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, deferredRecover + ": the sentence that was speaking has" +
                " ended, so the recovery its failed load was owed happens now")
            try { onMainThread { recoverEngineNotReadyMain(deferredRecover) } } catch (ex: Throwable) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "deferred recovery: " + ex.toString())
            }
        }
        // AND THE ENGINE A FAILED LOAD DECIDED TO LET GO OF (2026-12-24): performed here, once, after the sentence
        // that was speaking on it. Swallowed would be worse than the tear-down it replaced.
        val deferredStuck = stuckAfterSentence
        if (deferredStuck != null) {
            stuckAfterSentence = null
            try {
                deferredStuck.stop(); deferredStuck.shutdown()
                deferredStuck.tts = null; deferredStuck.forgetClientState()
                deferredStuck.state = -1
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, deferredStuck.rawPkg + ": the sentence that was speaking" +
                    " has ended, so it is let go of now, as its failed load decided")
            } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "deferred teardown: " + ex.toString()) }
        }
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "endSynthesis #" + n }
        synchronized(syncLock) { isStopped = true; syncLock.notifyAll() }
        // finishCallback, not a bare done(): an utterance that ends here without having
        // started the callback produced no audio, and the client has to be told that
        // rather than handed a done() it cannot use (see finishCallback's comment).
        finishCallback(callback)
    }
    private fun unlockSynthesis(n: String) {
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "unlockSynthesis #" + n }
        synchronized(syncLock) { isStopped = true; syncLock.notifyAll() }
    }
    private val accessibilitySpeech: AudioAttributes by lazy {
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }
    // The bundle key is @hide: "audioAttributes" on the request, merged in by the
    // reader's own client. See docs/CODE_NOTES.md, "The speech service".
    private fun inAppAttributes(force: Boolean, strip: Boolean): AudioAttributes {
        if (force) return accessibilitySpeech
        val params = requestParams
        if (!strip && params != null) {
            val asked = try { androidx.core.os.BundleCompat.getParcelable(params, "audioAttributes", AudioAttributes::class.java) } catch (_: Throwable) { null }
            if (asked != null) return AudioAttributes.Builder().setUsage(asked.usage).setContentType(asked.contentType).build()
        }
        val stream = if (strip || params == null) TextToSpeech.Engine.DEFAULT_STREAM
            else params.getInt(TextToSpeech.Engine.KEY_PARAM_STREAM, TextToSpeech.Engine.DEFAULT_STREAM)
        return AudioAttributes.Builder().setLegacyStreamType(stream).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    }
    private fun readerAsksAccessibility(params: android.os.Bundle?): Boolean = try {
        params != null && androidx.core.os.BundleCompat.getParcelable(params, "audioAttributes", AudioAttributes::class.java)
            ?.usage == AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY
    } catch (_: Throwable) { false }
    // THE NOTIFICATION IS A DOOR, NOT A BADGE (2026-12-24). It carried no
    // contentIntent, so a tap did nothing at all: the one permanent piece of this
    // app a user can see was the one piece they could not use to reach it. The same
    // contentIntent was proposed independently by the accessibility audit
    // (0002-fgs-notification-content-intent); this is the one patch that carries it,
    // together with the two lines below.
    //
    // AND IT IS A DOOR THE APP OTHERWISE DOES NOT HAVE. App Standby puts an app the
    // user has not interacted with into the "rare" bucket and, after 8 days on
    // Android 13+, into "restricted" (developer.android.com/topic/performance/
    // appstandby); in the rare bucket network access is disabled and jobs get 10
    // minutes in a rolling 24 hours, and in the restricted bucket one job a day
    // (power-details, "Resource limits based on app standby bucket"). One of the
    // interactions that promotes an app back to "active" is "the user taps on a
    // notification that your app sends", and that page says plainly that "if the
    // users can't interact with app notifications, users are unable to trigger the
    // app's promotion to the active bucket". A TTS engine is used without ever being
    // opened, so 8 days of screen reading with the app never in front is this app's
    // normal life. With no contentIntent the only route back to "active" is opening
    // the app from the launcher, which is the one thing its users never do.
    //
    // The BAL change that the old comment in CLAUDE.md ("BAL restrictions extended
    // to IntentSender") noted the app was clear of does not touch this one: a
    // notification's contentIntent is the case BAL allows, because the user tapped
    // it. FLAG_IMMUTABLE, as Announcements.kt:191 does. CATEGORY_SERVICE and
    // setShowWhen(false) are what a permanent service notification is: not an
    // event, so no timestamp. The Intent is fully qualified because that is how this
    // file names it everywhere else.
    //
    // NO setForegroundServiceBehavior HERE, AND THAT IS A DECISION, not an
    // omission. Android 12+ defers a foreground service's notification for 10 s by
    // default and the flag exists to opt out, but a mediaPlayback service is
    // already in the platform's always-immediate mask: AOSP
    // services/core/java/com/android/server/am/ActiveServices.java, "Foreground
    // service types that always get immediate notification display ... static final
    // int FGS_IMMEDIATE_DISPLAY_MASK = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
    // | ..._PHONE_CALL | ..._CONNECTED_DEVICE | ..._MEDIA_PROJECTION". The flag
    // would be a no-op that reads like a fix, which is the defect class this file
    // has been bitten by before.
    private fun buildNotification(): Notification {
        val open = android.content.Intent(this, MainActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        val tap = android.app.PendingIntent.getActivity(this, 0, open,
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, FOREGROUND_CHANNEL_ID)
            .setContentTitle("Easy Voice active")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setShowWhen(false)
            .setContentIntent(tap)
            .build()
    }
    private fun notificationsShown(): Boolean = NotificationManagerCompat.from(this).areNotificationsEnabled()
    @Volatile private var foregroundStarted = false
    // The flag alone, never activeNotifications(): that binder call ran on every
    // utterance while the switch was on and the start had been refused.
    private fun isForegroundActive(): Boolean = foregroundStarted
    // A refused start is not retried from an utterance: from the background
    // Android 12+ refuses it every time.
    @Volatile private var foregroundRefused = false
    private fun stopForegroundNow() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        foregroundStarted = false
    }
    // InlinedApi, with a reason: the type is an int constant compiled into the
    // call, and ServiceCompat passes it on only at 29+, so 24-28 never see it.
    @android.annotation.SuppressLint("InlinedApi")
    private fun startForegroundIfPossible() {
        try {
            if (!notificationsShown()) {
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) {
                    "notifications are off: the foreground service runs, its notification is not shown" }
            }
            createNotificationChannel()
            ServiceCompat.startForeground(this, FOREGROUND_NOTIFICATION_ID, buildNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            foregroundStarted = true
            noteForegroundRefused(false)
        } catch (ex: Exception) {
            // THE REFUSAL IS RECORDED IN BOTH PLACES (2026-12-25): the flag a screen can see
            // (foregroundRefusedState, which the Advanced tab's switch reads) and the log line, so a
            // shared log names the refusal too. toString(), not message: it carries the class and is
            // never empty.
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "foreground service refused: " + ex.toString())
            foregroundRefused = true
            noteForegroundRefused(true)
        }
    }

    // Ordering matters: context, logger and the logging flag come before
    // super.onCreate(), and the language sets are pushed only after
    // loadAllSettings has filled them. See docs/CODE_NOTES.md.
    override fun onCreate() {
        EasyVoiceLogger.init(this)
        try { EngineFinder.attach(this) } catch (_: Throwable) {}
        ScanYield.speechInFlight = { synthesizingNow }
        val settings = try { LangStore.prefs(this) }
            catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "reading the settings failed: " + ex.toString()); null }
        if (settings != null) {
            try { EasyVoiceLogger.setLoggingEnabled(LangStore.loggingEnabled(settings)) }
            catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "reading the logging flag failed: " + ex.toString()) }
        }
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "onCreate Version Name: " + BuildConfig.VERSION_NAME + " Version Code: " + BuildConfig.VERSION_CODE }
        super.onCreate()
        // Each step below is guarded separately on purpose: on a device where
        // one fails, the others still run. One try/catch around the block
        // loses that, and a throw anywhere here leaves the phone with no voice.
        // No audio focus is requested here any more: the reader takes it for
        // its own speech, and taking it at service start stopped the music.
        try { initIsoMaps() } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "initIsoMaps failed: " + ex.toString()) }
        try { loadAllSettings(settings) } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "loadAllSettings failed: " + ex.toString()) }
        // AFTER loadAllSettings: showNotificationFlag is a static that
        // loadAllSettings fills, and in a fresh process it was still false here.
        // The catch keeps the message, never `message!!`: many exceptions carry
        // a null message, and this is the reporting path.
        try { if (showNotificationFlag) startForegroundIfPossible() } catch (ex: Exception) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, ex.message ?: ex.toString()) }
        // Asked again in every process: Android drops the request with the
        // process that made it.
        try { PhoneSpeakerRoute.sync(applicationContext) } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "phone speaker route failed: " + ex.toString()) }
        try { pushLanguageSets() } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "pushLanguageSets failed: " + ex.toString()) }
        // THE DETECTOR'S LIBRARY LOADS AT START, NOT ON FIRST USE (2026-12-25).
        // Cld2Bridge.ensureLoaded() used to run on first use, so dlopen and the
        // table warm landed on the first utterance; the core loaded at start. The
        // answer is logged because it is the one line that says, in the log of a
        // real build, whether the phone's CLD2 is there at all.
        try {
            val cld2Loaded = Cld2Bridge.ensureLoaded()
            EasyVoiceLogger.info(EasyVoiceLogger.TAG, "CLD2 " + (if (cld2Loaded) "loaded" else "NOT loaded") + " at start")
        } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "CLD2 load failed: " + ex.toString()) }
        // THE THREE CHECKS IN THE LOG, not only behind the dialog (2026-12-25). They
        // are the only thing that measures the DEVICE's CLD2 against recorded
        // numbers, so one line here puts that measurement in the log of the build he
        // runs, before he opens anything. A check that could not run says so.
        try {
            EasyVoiceLogger.info(EasyVoiceLogger.TAG,
                "detector checks: " + DetectorChecks.run(Detectors.cld2) { iso3OfCode(it) }.summary())
        } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "detector checks failed to run: " + ex.toString()) }
        initDone = true
        try { initAllEngines() } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "initAllEngines failed: " + ex.toString()) }
        try { preloadInAppVoices() } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "In-app voices preload failed: " + ex.toString()) }
        try { watchDefaultEngine() } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "watching the preferred engine failed: " + ex.toString()) }
        try { logRecentExits() } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "exit reasons failed: " + ex.toString()) }
        running = java.lang.ref.WeakReference(this)
        keepStarted("service created")
    }

    @Volatile private var keptStarted = false
    @Volatile private var keepStartTries = 0
    // The first reason a deferred recall is waiting for, reported at the walk's
    // end so a field log says which event it was.
    @Volatile private var pendingRecallWhy: String? = null
    // Two tries per instance: here from onCreate, and at the first utterance if
    // the start has not arrived. A refusal here is harmless, because Android's
    // own restart after a kill keeps the service started itself.
    private fun keepStarted(why: String) {
        if (keptStarted || keepStartTries >= 2) return
        keepStartTries++
        try {
            startService(android.content.Intent(this, EasyVoiceTtsService::class.java).setAction(ACTION_KEEP_STARTED))
        } catch (ex: Throwable) {
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "not started yet (" + why + "): " + ex.toString() }
        }
    }
    // Off the main thread (a binder call), and each exit once: the newest
    // timestamp written is kept in the settings.
    private fun logRecentExits() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || !EasyVoiceLogger.isLoggingEnabled()) return
        val app = applicationContext
        backgroundWork.launch {
            try { logRecentExits30(app) }
            catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "exit reasons failed: " + ex.toString()) }
        }
    }
    @androidx.annotation.RequiresApi(Build.VERSION_CODES.R)
    private fun logRecentExits30(app: Context) {
        val manager = app.getSystemService<android.app.ActivityManager>() ?: return
        val seen = LangStore.lastExitLogged(app)
        var newest = seen
        // Newest first from the platform; written oldest first.
        for (info in manager.getHistoricalProcessExitReasons(app.packageName, 0, 5).reversed()) {
            if (info.timestamp <= seen) continue
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Earlier process ended: $info" }
            if (info.timestamp > newest) newest = info.timestamp
        }
        if (newest > seen) LangStore.persistLastExitLogged(app, newest)
    }
    // Cancelled in onDestroy: structured concurrency, not a GlobalScope launch.
    private val backgroundWork = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    // Three kinds of start arrive here: a screen's, ours (ACTION_KEEP_STARTED),
    // and Android's restart after a kill (intent == null). Only a screen's clears
    // an earlier foreground refusal. Switching the notification off drops the
    // foreground only, never the start: the start is what Android restarts us on.
    override fun onStartCommand(intent: android.content.Intent?, flags: Int, startId: Int): Int {
        keptStarted = true
        try {
            val fromScreen = intent != null && intent.action != ACTION_KEEP_STARTED
            if (showNotificationFlag) {
                if (fromScreen) { foregroundRefused = false; noteForegroundRefused(false) }
                if (!isForegroundActive() && !foregroundRefused) startForegroundIfPossible()
            } else if (isForegroundActive()) {
                stopForegroundNow()
            }
            if (intent == null) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Android restarted Easy Voice after its process was killed")
                recallWhenEveryEngineIsHeld("restarted after a kill")
            }
            intent?.getStringExtra(EXTRA_RECALL)?.let { recallWhenEveryEngineIsHeld(it) }
        } catch (ex: Throwable) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "onStartCommand: " + ex.toString())
        }
        return START_STICKY
    }
    // A start does not recall by itself: the walk's own end does, and that is the
    // first moment every engine it knows is bound. Recalling earlier tears an
    // engine down mid-sentence (docs/INVARIANTS.md #45, #49) and it comes back
    // refusing every language. See docs/CODE_NOTES.md.
    private fun recallWhenEveryEngineIsHeld(why: String) {
        if (initializingIndex < walkList.size || enginePool.isEmpty()) {
            // Kept, not dropped: the walk's end recalls, and the first reason
            // names the event that started this process.
            if (pendingRecallWhy == null) pendingRecallWhy = why
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "the walk has not held every engine yet -- no recall (" + why + ")" }
            return
        }
        recallScreenReader(this, why)
    }

    // ==========================================================================
    //  THE ENGINE POOL
    //  One TextToSpeech client per installed engine. state == 2 means ready.
    // ==========================================================================
    inner class EngineWrapper(pkgName: String) {
        val pkg: String = normPkg(pkgName)
        // THE NAME AS ANDROID KNOWS IT, KEPT BESIDE THE NORMALISED ONE: construct a
        // TextToSpeech with this, compare engines with `pkg`. `pkg` is stripped and
        // is not a package name any more; the constructor needs the real one.
        // See docs/CODE_NOTES.md.
        val rawPkg: String = pkgName
        var tts: TextToSpeech? = null
        var state: Int = 0
        var locale: java.util.Locale? = null
        var voiceName: String = ""
        // WHICH OF THE THREE WAYS CHOSE THIS CLIENT'S VOICE, for the utterance log line: a recorded
        // voice set by name, the engine's own default name for the language (2026-12-23), or the
        // language itself (setLanguage). A log then says at a glance whether the name path carries the
        // load, and the owner's -2 case shows as "by the engine's own default name" after the first
        // success instead of as a refusal.
        var voicePath: String = ""
        var localeSet: Boolean = false
        var listenerSet: Boolean = false
        // True while the client in `tts` carries our USAGE_ASSISTANCE_ACCESSIBILITY
        // attributes. Cleared wherever `tts` is replaced (RestoreInitListener).
        var audioAttrSet: Boolean = false
        // ONE RESTORE PER EPISODE (owner, 2026-09-23) -- read restoreEngine and
        // docs/CODE_NOTES.md before changing any of these.
        //   restoring     a restore of THIS engine is in flight
        //   restoreWanted an event arrived mid-restore; a failed restore is made once more
        //   needRetryUsed the language's one extra restore after a failed one is used
        //   notInstalled  the package was gone when a restore's init never answered (J-21)
        @Volatile var restoring: Boolean = false
        //   voicesSeen    this client has listed voices since it was built. FALSE on a fresh client (see
        //                 forgetClientState), so the stale-client question is asked once per client and never
        //                 once per utterance.
        @Volatile var voicesSeen: Boolean = false
        // THE ANSWER THIS LOAD GOT FROM THE CLIENT (2026-12-24). One load asks the engine
        // for its voice list at up to three places - a refused setVoice, a refused
        // setLanguage, and the stale-client test on a successful load - and every read
        // marshals EVERY Voice the engine has (hundreds on Google TTS) across a binder.
        // They are one question to one client inside one load, so the first answer is
        // kept and the others use it. Cleared by forgetClientState (the client is gone)
        // and at the top of EVERY function that can read it: loadVoiceImpl,
        // loadVoiceOriginal and loadVoiceDedicated. Each one clears it itself, so a new
        // load can never answer from the last one's read.
        var loadVoices: Set<android.speech.tts.Voice>? = null
        var loadVoicesRead = false
        @Volatile var restoreWanted: Boolean = false
        @Volatile var needRetryUsed: Boolean = false
        @Volatile var notInstalled: Boolean = false
        //   newClientAfterRelease  a client has been BUILT on the engine instance the release let go of (see
        //                 releasedEngineRefusesRebuild). The release's own answer, spent by that one construction
        //                 and cleared by the next release. It is not a count and not a clock: it says which of the
        //                 two states this engine is in, and the state changes on the two events that change it.
        @Volatile var newClientAfterRelease: Boolean = false
        //   failedBuilds  how many clients have been built and then found unable to answer since this engine last
        //                 SPOKE (onStart). At FAILED_BUILDS_MAX the engine is marked `wedged` and the language is
        //                 spoken on another engine instead, which is TalkBack's own answer (MAX_TTS_FAILURES, then
        //                 move the failed engine to the back of the list). Counted from events, never from a clock.
        @Volatile var releaseWanted: Boolean = false
        @Volatile var failedBuilds: Int = 0
        //                 `wedged` IS A DESCRIPTION NOW, NOT A REFUSAL (owner, 2026-12-24). Three clients that could
        //                 not answer is evidence that the engine is COLD, and cold is the one state where the rebuild
        //                 has to keep being asked for, so it no longer refuses anything (see
        //                 releasedEngineRefusesRebuild). It is still counted, still logged, and still cleared by a
        //                 sound (onStart).
        @Volatile var wedged: Boolean = false
        //   answered      THE ENGINE'S LAST ANSWER, as EVIDENCE rather than as a connection (owner, 2026-12-24, his
        //                 1227 log). "Answering" has exactly two proofs: setLanguage returned SUCCESS, or the client
        //                 LISTED VOICES. The two opposite proofs are a refusal (-2) and an empty list, and either of
        //                 them makes the engine COLD whatever else is true about its connection. For forty minutes
        //                 his Google gave both while this file called it "connected and answering", kept the client,
        //                 and then refused the restore that asks again - 21 times. Set where an answer is actually
        //                 read (languageLoaded, setLanguageFailed, setVoiceFailed, clientListsNoVoices, speakRefused,
        //                 onStart), and NOT cleared by forgetClientState: the question is about the engine INSTANCE
        //                 the release let go of, and a new client on that instance does not change what the engine
        //                 last answered.
        @Volatile var answered: Boolean = false
        // THE REFUSAL CACHE. Describes this client, so forgetClientState clears it;
        // a load of the same language ends it (loadSucceeded). Set by
        // setLanguageFailed. See docs/CODE_NOTES.md.
        //   refusedLocale  the last locale this client refused while provably live
        //   refusedLasting waiting will not end it: voices exist, none for that language
        //   refusedIso3   the refused locale's ISO3, so another spelling is recognised
        //   refusedWhy    what the engine said when it first refused
        @Volatile var refusedLocale: String? = null
        @Volatile var refusedLasting: Boolean = false
        @Volatile var refusedIso3: String? = null
        @Volatile var refusedWhy: String? = null
        // A LOAD OF THAT LANGUAGE SUCCEEDED ON THIS CLIENT: the refusal above is
        // the engine's own answer that it is over, so it is dropped. Another
        // language's success leaves it alone, which is what keeps the marshal off
        // mixed text. See docs/CODE_NOTES.md.
        fun loadSucceeded(loc: java.util.Locale?) {
            val refused = refusedLocale ?: return
            val same = loc != null && (refused == loc.toString() ||
                (refusedIso3 != null && try { loc.cachedIso3Language() == refusedIso3 } catch (_: Exception) { false }))
            if (same) { refusedLocale = null; refusedLasting = false; refusedIso3 = null; refusedWhy = null }
        }
        // WHAT `TextToSpeech.getVoice()` WOULD ANSWER, WITHOUT ASKING (2026-09-11):
        // the name it looks up is AOSP's KEY_PARAM_VOICE_NAME, which is written in
        // exactly two places, so this pair mirrors it rather than approximating it.
        // A binder call only where the answer is genuinely unknown, never on the
        // repeat path. See docs/CODE_NOTES.md.
        @Volatile var currentVoice: android.speech.tts.Voice? = null
        @Volatile var currentVoiceKnown: Boolean = true
            set(value) { field = value; if (!value) paramLocale = null }
        // The current voice's locale as loadVoice last read it from the client's
        // params while the voice NAME was unknown. Kept exactly as long as
        // voiceNow() would keep the voice it reads, and with the client.
        @Volatile var paramLocale: Array<String>? = null
        // WHOSE NAMED VOICE THE CLIENT IS ON (per-app voice, owner 2026-11-11):
        // 0 the engine's own default for its language, or nothing loaded yet;
        // 1 a named voice a language's MAIN setup asked for; 2 a named voice an
        // APP's voice (or its Test) asked for. See docs/CODE_NOTES.md.
        @Volatile var namedBy: Int = 0
        // The last change to the client's voice was an APP's load (its own voice
        // or its Test), named or the engine's default. "Use dedicated engines"
        // keeps whatever a language loaded first; a voice an app put on the engine
        // is not that, so the language's own voice is loaded back first and then
        // kept again.
        @Volatile var appLoaded: Boolean = false
        // CALLED WHEREVER `tts` IS REPLACED. A new TextToSpeech is a new connection
        // with empty mParams, so everything cleared here describes the client that
        // just went away. localeSet belongs in this set because a stale true is
        // fatal, not merely untidy, once "use dedicated engines" is on. See
        // docs/CODE_NOTES.md.
        fun forgetClientState() {
            currentVoice = null
            currentVoiceKnown = true
            localeSet = false
            paramLocale = null
            refusedLocale = null
            refusedLasting = false
            refusedIso3 = null
            refusedWhy = null
            namedBy = 0
            appLoaded = false
            voicesSeen = false
            loadVoices = null
            loadVoicesRead = false
        }
        // The locale of the voice the client's params name, read with
        // TextToSpeech.getLanguage(), whose body is "No service call, but we're
        // accessing mParams". It STAYS DEPRECATED ON PURPOSE: its replacement,
        // getVoice(), marshals the engine's whole voice set on the load path that
        // was cleared of exactly that marshal. It also answers null where
        // getLanguage answered the params' locale, and its only caller handles
        // that. The full reasoning, and why the allowlist names this call, is in
        // docs/CODE_NOTES.md and tools/check/deprecated-allowlist.txt.
        @Suppress("DEPRECATION")
        fun paramsLocaleNow(): Array<String>? {
            val l = try { tts?.language } catch (_: Exception) { null } ?: return null
            return arrayOf(l.language, l.country, l.variant)
        }
        fun voiceNow(): android.speech.tts.Voice? {
            if (currentVoiceKnown) return currentVoice
            val asked = try { tts?.voice } catch (_: Exception) { null }
            currentVoice = asked
            currentVoiceKnown = true
            return asked
        }
        // AutoTTS's c3.k0.java:78 is ThreadPoolExecutor(0, 5, 60s, LinkedBlockingQueue,
        // h0) with daemon "TtsStop" threads, and k0.m() is just i.execute(new i0(this)).
        // Queuing is right -- onStop() must return promptly, so the binder call into the
        // other engine cannot happen on the caller's thread.
        //
        // DELIBERATE DEPARTURE (owner request, 2026-09-02): the core size is 1, not 0,
        // and the thread is prestarted. With a core of 0 the FIRST stop after an idle
        // spell has to construct a thread before it can even issue the stop, which is
        // pure added delay on the one call that must not be slow. One idle daemon
        // thread per engine wrapper is the price, and it is blocked on the queue.
        //
        // AT AUDIO PRIORITY (owner, 2026-10-15: "lamba rasta ... directly"). On every
        // interrupt onStop() hands the speaking engine's stop to this thread, and the
        // reader's next utterance then speaks to the same engine under the same
        // speakLock -- so when the stop holds the lock, the next word waits for it.
        // The thread was made at the default priority (nice 0) while the synthesis
        // and speak threads run at THREAD_PRIORITY_AUDIO, so on a busy phone (a
        // swipe is exactly when TalkBack and the focus highlight are drawing) the
        // stop could be scheduled late and hold the next word up behind it. Same
        // priority as the two threads it serves; nothing it does changes.
        // ONE THREAD, SAID ONCE (2026-12-25). It was ThreadPoolExecutor(1, 5, 60 s,
        // unbounded queue): an unbounded queue's offer() never fails, so execute()
        // never reaches addWorker and the pool can never grow past one -- the
        // maximum of 5 and the 60 s keep-alive were configuration that could not be
        // reached, and the comment below this block already said so. The numbers now
        // say the same thing the code does. Nothing changes at run time: no thread
        // above the core ever existed, so there is no keep-alive to shorten, and
        // prestartCoreThread still makes the one thread now, at audio priority.
        val stopExec: java.util.concurrent.ThreadPoolExecutor =
            java.util.concurrent.ThreadPoolExecutor(1, 1, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
                java.util.concurrent.LinkedBlockingQueue<Runnable>(),
                java.util.concurrent.ThreadFactory { runnable ->
                    Thread({
                        try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO) } catch (_: Throwable) {}
                        runnable.run()
                    }, "TtsStop").apply { isDaemon = true }
                })
                .apply { prestartCoreThread() }
        // THE CLIENT IS CAPTURED HERE, NOT READ INSIDE THE RUNNABLE (2026-09-16).
        //
        // `tts!!` inside the lambda is a read of this wrapper's FIELD at the
        // moment the worker runs it, which can be long after the call: stopExec
        // is ThreadPoolExecutor(core 1, max 5, UNBOUNDED LinkedBlockingQueue),
        // and an unbounded queue's offer() never fails, so execute() never
        // reaches addWorker and the pool can never grow past one. maximumPoolSize
        // = 5 is dead config -- every stop and shutdown for this engine runs
        // strictly FIFO on ONE thread, behind whatever is already queued.
        //
        // restoreEngine is the site where that matters, because it is the only
        // one that REUSES the wrapper: it queues stop() and shutdown() and then
        // immediately builds a replacement client, and RestoreInitListener
        // assigns `tts = <the new client>` on the main looper. If the queued
        // shutdown has not run by then -- one stop already ahead of it in the
        // queue is enough -- it reads the field and shuts down THE BRAND NEW
        // CLIENT. The wrapper is then at state 2 holding an unbound client, which
        // is the state the localeSet fix above describes.
        //
        // Capturing removes the window outright: these methods are asked to stop
        // or shut down the client the wrapper holds NOW, and that is what they
        // do. A null client is nothing to shut down, so there is no work to
        // queue -- which is also what the old `tts!!` achieved, by throwing an
        // NPE into its own catch and logging a failure that had not happened.
        //
        // initAllEngines and onDestroy were never exposed to this: neither
        // reassigns the wrapper's client afterwards.
        // A STOP ORDERED FOR ONE UTTERANCE MUST NOT LAND ON THE NEXT ONE
        // (owner, 2026-09-17: "explore by touch karte hain vahan per ... stop ho
        // jata hai ... jahan per on stop do bar do teen bar ho raha hoga na usko
        // sahi karo").
        //
        // stopExec is ONE thread, and our onStop() override queues here and then
        // releases the wait in its finally. AOSP calls stopForApp SYNCHRONOUSLY on
        // the binder thread before the next item can play, so the screen reader's
        // NEXT utterance can already be speaking by the time this runnable finally
        // runs -- and then it stops THAT one. The engine dispatches onStop for it,
        // and that callback is not stale: it carries the LIVE utterance's id and
        // matches its expectedId exactly.
        //
        // Explore-by-touch is a continuous stream of interrupts, so this fires
        // constantly there, which is precisely where the owner sees it.
        //
        // THE LATE STOP IS REDUNDANT AS WELL AS HARMFUL, which is what makes
        // skipping it correct rather than merely convenient: every speakChunk
        // issues speak(..., QUEUE_FLUSH, ...), so the new utterance has ALREADY
        // flushed whatever the old one left behind. There is nothing for the late
        // stop to cancel except the wrong thing.
        //
        // NO CLOCK. The generation advancing IS the event -- if it has moved, a
        // newer utterance owns the engine and this order is spent. `forGeneration
        // < 0` means "unconditional", which is what the two shutdown callers
        // (initAllEngines and restoreEngine) need, and they are unchanged.
        //
        // THE CORNER THIS LEAVES, stated rather than hidden: if the interrupt is
        // followed by an utterance that resolves NO engine (engineIndex < 0), that
        // generation never issues a speak, so nothing flushes the old audio and
        // the skipped order is not replaced by anything. It needs the pool to be
        // in the state where nothing can speak at all -- already the broken case
        // -- and it is bounded by the reader's next interrupt.
        // The newest utterance that flushed this engine (speak QUEUE_FLUSH, or the
        // empty-text flush), written under speakLock together with that call.
        @Volatile var flushedGeneration: Int = -1
        val speakLock = Any()
        fun stop(forGeneration: Int = -1) {
            val client = tts ?: return
            // A released wrapper (release) takes no more work: its client is being
            // shut down already, so there is nothing to stop.
            if (stopExec.isShutdown) return
            try { stopExec.execute {
                // A stop ordered for an older utterance runs only if no newer
                // utterance has flushed this engine since (owner, 2026-10-01).
                // If one has, that flush already ended the old audio, and the stop
                // would cut the NEW utterance -- the explore-by-touch regression of
                // 2026-09-17. If none has -- the new utterance has not reached this
                // engine yet, or speaks on another one -- the old audio is still
                // playing, and skipping the stop (as the old test
                // `forGeneration != synthesisGeneration` did) left it playing over
                // the new utterance. Under speakLock, so a flush cannot slip in
                // between the test and the stop.
                synchronized(speakLock) {
                    if (forGeneration >= 0 && flushedGeneration > forGeneration) {
                        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) {
                            "stop for generation " + forGeneration + " is spent (flushed by " +
                            flushedGeneration + ") -- skipping " + pkg }
                        return@execute
                    }
                    try { client.stop() }
                    catch (ex: Exception) { android.util.Log.w("EasyVoice", "Stop failed for " + pkg, ex) }
                }
            } } catch (_: java.util.concurrent.RejectedExecutionException) {}
        }
        fun shutdown() {
            val client = tts ?: return
            val work = Runnable {
                try { client.shutdown() }
                catch (ex: Exception) { android.util.Log.w("EasyVoice", "Shutdown failed for " + pkg, ex) }
            }
            // After release the stop thread is gone, and a client must still be
            // shut down: here, on the caller's thread.
            try { stopExec.execute(work) } catch (_: java.util.concurrent.RejectedExecutionException) { work.run() }
        }
        // THIS WRAPPER LEAVES THE POOL (2026-11-21: the owner's bug list, "har
        // engine ka ek thread kabhi band nahi hota"). stopExec's one thread is a
        // CORE thread, prestarted, and a ThreadPoolExecutor never ends a core
        // thread by itself (keepAliveTime applies to core threads only with
        // allowCoreThreadTimeOut). The service is destroyed and created again
        // inside one process -- a screen reader unbinding and binding, an
        // engine's update -- and each new instance builds a new pool, so every
        // engine wrapper ever made kept its "TtsStop" thread for the life of the
        // process. release() queues the client's shutdown behind whatever is
        // still queued (a stop ordered a moment ago runs first) and then lets
        // the thread end: ThreadPoolExecutor.shutdown() runs what was queued and
        // takes nothing new.
        fun release() {
            shutdown()
            try { stopExec.shutdown() } catch (_: Throwable) {}
        }
    }

    // ==========================================================================
    //  VOICE LOADING               AutoTTS f0, and its two helpers
    //  An empty package means "keep the last one". The "do nothing" short-circuit
    //  fires when the current voice already matches language, country and name.
    // ==========================================================================
    // EngineWrapper.pkg strips "-" and "_", so every comparison against it must
    // strip them too. Comparing a RAW package name against a wrapper's is the
    // exact defect that made onEngineProcessGone unable to match its own engine.
    // Equal strings normalise equally, so the common case -- the client bound
    // to exactly the package it was built for -- answers without the four
    // String.replace allocations normPkg makes (owner, 2026-10-01).
    private fun isSameEnginePkg(one: String, other: String): Boolean =
        one == other || normPkg(one) == normPkg(other)

    // THE BACKSTOP FOR THE SAME DEFECT, AND IT NEEDS NO REFLECTION.
    //
    // The cause is fixed where the client is accepted -- see the two init
    // listeners and EngineFinder.boundEngineOf -- but that test is a read of a
    // NON-SDK field, and a platform that blocks it makes boundEngineOf answer
    // "the engine we asked for" and the guard pass. This one cannot be blocked.
    //
    // WHAT THE LOOP ACTUALLY IS -- CORRECTED 2026-09-23. The first version of this
    // backstop refused a loadVoice that re-entered itself on one stack, on the
    // belief that the 707 cycles in the owner's log (2026-09-21, 1.644 seconds,
    // not one onSynthesizeText) were one call nesting 707 deep. THE LOG SAYS
    // OTHERWISE, and it says so in one line:
    //
    //     Set voice 3: eng_USA res = 0 ...
    //      -success                       <- onLoadVoice RETURNS here
    //     onLoadVoice eng                 <- and only THEN does the next one start
    //
    // Nested calls would print every "onLoadVoice" first and every "-success" at
    // the unwind. So each cycle finishes before the next begins, and the reason is
    // in AOSP: the Stub's loadVoice ENQUEUES a LoadVoiceItem on our own
    // SynthHandler and returns (TextToSpeechService.java, `loadVoice` ->
    // `enqueueSpeechItem(QUEUE_ADD, new LoadVoiceItem(...))`). The self-bound
    // client's setLanguage therefore queued one more onLoadVoice for our own
    // synthesis thread, every time, for ever. The old refusal could not fire on
    // that -- its flag was cleared by the finally before the queued item ran.
    //
    // WHAT DOES RUN INLINE, and is the detector now. An in-process binder call is
    // a direct Java call (Stub.asInterface answers queryLocalInterface, i.e. our
    // own Stub object), so the part of setLanguage/setVoice that is NOT queued
    // runs on the calling thread: isLanguageAvailable, getDefaultVoiceNameFor,
    // the loadVoice binder method's onIsValidVoiceName, and getVoices. The log
    // shows exactly those -- "onIsLanguageAvailable: eng USA",
    // "onGetDefaultVoiceNameFor", "onGetVoices" -- inside one loadVoice, at one
    // timestamp. For a REAL engine those four are answered in ANOTHER process and
    // can never reach our overrides on this thread. So:
    //
    //     one of our engine-facing overrides runs while THIS thread is inside
    //     loadVoiceImpl  <=>  the client loadVoice is driving is bound to us.
    //
    // Nothing in loadVoiceImpl, loadVoiceOriginal or loadVoiceDedicated calls
    // those overrides directly -- onLoadLanguage asks onIsLanguageAvailable
    // BEFORE it calls loadVoice, outside the flag -- which is what makes the
    // equivalence exact rather than likely.
    //
    // THE ANSWER IS "NOT SUPPORTED", and that is what ends it at the source. A
    // refused isLanguageAvailable makes setLanguage return LANG_NOT_SUPPORTED
    // BEFORE it reaches the binder loadVoice, so no LoadVoiceItem is queued; and
    // a negative result is exactly what loadVoice's own failure branch turns into
    // restoreEngine(), which rebuilds the client from rawPkg. setVoice fails the
    // same way through onIsValidVoiceName. The restore is ONE per episode (see
    // restoreEngine), so even an engine that stays missing costs one rebuild,
    // and not a core.
    private val insideLoadVoice = java.lang.ThreadLocal<Boolean>()

    private fun calledFromOwnClient(what: String): Boolean {
        if (insideLoadVoice.get() != true) return false
        EasyVoiceLogger.error(EasyVoiceLogger.TAG,
            what + " was called from inside loadVoice on the same thread -- an engine " +
            "client is bound back to Easy Voice; refusing it")
        return true
    }

    // Set when the load just made could not put the language on its engine: the
    // engine had no live client ("TTS is not ready"), or setLanguage failed. Read
    // by onLoadLanguage straight after its own loadVoice, on the same thread and
    // under the same monitor, to decide whether to use another engine.
    @Volatile private var voiceLoadFailed = false
    // ... and that failure will not end by waiting: the engine answered and has
    // no data for the language, or lists voices and none installed for it
    // (setLanguageFailed). An engine that is away -- not ready, restoring,
    // dead, or up and still loading its voices -- leaves it false. Read with
    // voiceLoadFailed, by failureIsLasting.
    @Volatile private var voiceLoadLasting = false
    // THE IN-APP VOICE THE LAST LOAD CHOSE (owner, 2026-11-25: inbuilt Piper
    // voices; since 2026-12-03 Piper's alone), or null when it chose
    // an engine's client. Such a voice is no engine in the pool: loadVoice sets
    // this instead of engineIndex (which it sets to -1), and speakChunk speaks
    // the chunk through PiperEngine -- its key, and the speaker of a Piper voice
    // with several. Like engineIndex it is "the last load": the prefetch of the
    // next chunk sets it.
    @Volatile private var piperChoice: InAppVoices.Choice? = null
    // Whether the last load chose a voice Easy Voice speaks itself (not set when
    // an engine's client was chosen).
    private fun inAppChosen(): Boolean = piperChoice != null
    // The order PiperEngine stops by: this instance's serial above every earlier
    // instance's, then the utterance's generation (a new instance starts its
    // generations at 0 again).
    private val instanceSerial = nextInstanceSerial.incrementAndGet()
    private fun orderOf(generation: Int): Long = (instanceSerial.toLong() shl 32) or (generation.toLong() and 0xffffffffL)
    // What the utterance listener is built over for an in-app chunk: no client
    // (tts null), never in the pool; its name -- the in-app engine's (Piper)
    // -- is what speakingPkg holds while it speaks, so the
    // listener's checks read it as they read an engine's. One per engine.
    private val inAppWrappers = HashMap<String, EngineWrapper>()
    private fun inAppWrapper(engine: String): EngineWrapper =
        synchronized(inAppWrappers) { inAppWrappers.getOrPut(engine) { EngineWrapper(engine).also { it.state = 2 } } }

    // `exact`: the variant is the one to load, as asked -- an app's own voice
    // (and its Test), never replaced by the main setup's variant for the same
    // engine and locale (see loadVoiceImpl).
    private fun loadVoice(pkg: String, locale: java.util.Locale, variant: String, dedicated: Boolean, exact: Boolean = false) {
        val outer = insideLoadVoice.get() == true
        if (!outer) { voiceLoadFailed = false; voiceLoadLasting = false }
        insideLoadVoice.set(true)
        try {
            val target = if (pkg.isEmpty()) lastEnginePkg else pkg
            if (InAppVoices.isInApp(target)) { loadInApp(target, locale, variant); return }
            piperChoice = null
            loadVoiceImpl(pkg, locale, variant, dedicated, exact)
        } finally { if (!outer) insideLoadVoice.set(false) }
    }
    // A language set up on an in-app voice (Piper): the voice it
    // names if it is on the phone, else the first one of its language
    // (InAppVoices.resolve). None at all is a failure waiting will not mend (the
    // voice was deleted): lasting. The voice is loaded into memory now, on
    // PiperEngine's own thread, so its first chunk does not wait for the model.
    private fun loadInApp(engine: String, locale: java.util.Locale, variant: String) {
        lastEnginePkg = engine
        engineIndex = -1
        val choice = try { InAppVoices.resolve(this, engine, locale, variant) } catch (_: Throwable) { null }
        piperChoice = choice
        if (choice == null) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "No " + (InAppVoices.engineName(engine) ?: engine) + " voice on the phone for " + locale + " " + variant)
            voiceLoadFailed = true
            voiceLoadLasting = true
            return
        }
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { choice.label + " for " + locale }
        // HELD, so a language switch loads the new voice once and keeps it: the voice
        // that is being spoken with is never the one memory pressure takes away, and the
        // next utterance in this language does not load anything.
        PiperEngine.hold(this, choice.key)
    }

    // A NEGATIVE setLanguage IS NOT ALWAYS A DEAD CLIENT (2026-09-23, read from
    // AOSP's TextToSpeech.setLanguage). AutoTTS's f0 answers every failure with a
    // restore (m0 -> k0.h), and we copied that. But the number says which failure
    // it was, and exactly one of them is something a restore can fix:
    //
    //     -2  LANG_NOT_SUPPORTED  runAction's errorResult for setLanguage, i.e. the
    //                             client is not connected -- or the engine refused
    //     -1  LANG_MISSING_DATA   ONLY ever the engine's own isLanguageAvailable
    //                             answer: setLanguage returns `result` unchanged
    //                             when it is below LANG_AVAILABLE, and every other
    //                             exit in the method is LANG_NOT_SUPPORTED
    //
    // So -1 means a LIVE engine, answering on a healthy connection, that has not
    // downloaded that language's voice. Restoring it cannot bring the data back;
    // what it does do is shut down the one client that engine has and bind a new
    // one -- cutting off whatever else that engine is saying (Hindi, while this
    // was Gujarati on the same Google TTS) and paying a bind plus an init, for
    // every attempt at that language, for as long as the process lived.
    //
    // DELIBERATE DEPARTURE. Since 2026-09-23 a -2 from a client that is still
    // connected to its own engine is kept too (see inside); only a dead or
    // re-bound client is restored.
    // WHAT A SUCCESSFUL setLanguage DOES TO THE WRAPPER, IN ONE PLACE (seam 1, 2026-12-23). This was five copies
    // of the same four statements, each with its own small difference; the five are one function now, and that
    // part is proven and stays.
    //
    // THE EMPTY-VOICE-LIST TEST THAT WAS HERE IS GONE, AND WHY IT LEFT IS WRITTEN DOWN: it needed the client's
    // whole voice list on the speaking path, which INVARIANT #32 forbids for a measured reason, and no window in
    // the rig can reach the shape it was for. docs/jugaad.md J-56 carries the defect, the reason, and what a
    // window would have to do to prove a fix. Code that cannot be proved does not ship on a guess.
    // THE ONE READ OF AN ENGINE'S VOICE LIST ON THE SPEAKING PATH (G2, 2026-12-23). INVARIANT #32 forbids it
    // there, and the rule is right for the per-utterance path: hundreds of Voice objects across a binder, on
    // the path the first word waits on. This is the exception, and it is as small as the question it answers -
    // a client that answered setLanguage SUCCESS and lists NOTHING is the owner's stale client, and at load
    // time the list is the only evidence of it. It is allowlisted by name in tools/check/invariants.sh, and
    // INVARIANTS.md says beside #32 why this one call is allowed.
    //
    // IT CAN FIRE ONCE PER CLIENT: voicesSeen is false only until a read sees voices, and a client that lists
    // nothing is asked once per rebind, never once per utterance.
    // LET GO OF WHAT WE HOLD (owner, 2026-12-24: "If I force-stop Easy Voice ... then it starts working ...
    // it looks like Easy Voice is getting Google shut down"). Force-stopping us releases every handle we hold,
    // and the engine comes back; that is the whole diagnosis. So when an engine answers with an EMPTY voice
    // list - the engine saying "I have none", not a read that failed - we stop holding it: the client is shut
    // down, the service we started is stopped, and our binding is released. The system then creates the engine
    // fresh the next time anything needs it, which is what force-stop was doing for him by hand.
    //
    // THE GUARD IS WHICH ENGINE, NOT HOW LONG (owner, 2026-12-24: "a timing-based system should not exist").
    // No window, no stopwatch. What is remembered is the service instance we let go of: if the engine that is
    // answering now is that same instance, we have already done our one thing and doing it again would only
    // cycle a connection that is not the problem - the engine itself cannot produce voices. If it is a
    // different instance, the system has created a fresh engine since, and a release is a new question.
    private val releasedInstance = java.util.concurrent.ConcurrentHashMap<String, android.os.IBinder>()
    // THE RELEASE REFUSES ONE REBUILD, NOT EVERY REBUILD (2026-12-24, his 1216 log). The release is only half of
    // the cure: it drops the client, the started service and our binding so the system can build the engine
    // fresh, and the system builds an engine ONLY when somebody constructs a TextToSpeech and asks. So the
    // rebuild that follows a release is the other half, and refusing it is what left Google dead behind a
    // correct release - his log has "not ready" at startup, three refusals, and not one construction.
    //
    // What made the old refusal permanent: it asked whether the engine's SERVICE BINDER was the instance we let go
    // of, and our own keep-alive binding hands that same binder back for an engine whose process never died
    // (recoverEngineNotReadyMain binds before it restores). The binder is therefore not evidence that the release
    // failed - it is the same engine, and a new client on the same engine is a new question, which is what the
    // release exists to ask. The release's own answer is the flag on the wrapper: a client has been built since.
    private fun releasedEngineRefusesRebuild(pkg: String): Boolean {
        val wrapper = wrapperFor(pkg) ?: return false
        // THE GUARD ASKS THE QUESTION IT ALWAYS MEANT TO ASK (owner, 2026-12-24, his 1227 log). Its premise was that
        // "the same instance is still answering", and it never tested the answer: a client that exists and is bound
        // was taken for an engine that answers. On his phone that client listed 0 voices and refused setLanguage for
        // forty minutes, and this guard refused the restore that asks again 21 times, each refusal repeating the
        // claim that the engine was answering. A connection is not an answer; EngineWrapper.answered is, and it is
        // the engine's own two proofs - a voice list, or a setLanguage SUCCESS. So the guard refuses only when a
        // client has been built since the release AND the engine has answered since: cycling a connection that
        // answers is the thing worth avoiding, and cycling one that does not answer is the ask itself.
        //
        // A WEDGED ENGINE IS THE CLEAREST CASE OF THE OTHER SIDE (owner, 2026-12-24: "being left open must not mean
        // never restored"). Three clients built and none of them able to answer is evidence that the engine is COLD,
        // which is exactly when the rebuild is the one thing that asks the system for it. So `wedged` no longer
        // refuses here; it is counted and logged, and it is not a reason to stop asking.
        if (!wrapper.newClientAfterRelease) return false
        return wrapper.answered
    }
    private fun releaseHeldEngine(pkg: String, why: String): Boolean {
        // THE HOLD IS GONE, SO THE RELEASE IS THE CLIENT (2026-12-24, the research on the documented path). It used
        // to drop three things: its client, the engine service we started, and our binding. The last two existed
        // only because of the keep-alive, and the keep-alive is what made this release permanent - it started the
        // engine's service again two seconds later and the system handed back the same binder, so the engine was
        // never rebuilt (his 1217 log). Now there is nothing of ours to stop and nothing of ours to unbind, and the
        // only thing that asks the system for an engine is a new client's constructor.
        EasyVoiceLogger.error(EasyVoiceLogger.TAG, pkg + ": " + why + " -- letting go of the client we hold for it, so" +
            " the system can build the engine fresh: no service of ours is started and no binding of ours is made" +
            " (2026-12-24), and a new client is the only thing that asks for an engine")
        // THE ENGINE THAT IS SPEAKING IS RELEASED WHEN THE SENTENCE ENDS (2026-12-24, his "mTTSIndex refers null tts").
        // Shutting a client while the utterance that is using it is still running left the utterance holding a null
        // client a moment later. The release is remembered instead, and endSynthesis performs it.
        val speakingNow = speakingPkgField
        if (speakingNow != null && isSameEnginePkg(speakingNow, pkg)) {
            for (w in ArrayList(enginePool)) if (w.rawPkg == pkg) w.releaseWanted = true
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, pkg + ": " + why + " -- it is holding the utterance, so it is" +
                " released when that sentence ends rather than under it")
            return true
        }
        // 1. THE CLIENT. Shut down, so its own connection to the engine goes with it.
        for (w in ArrayList(enginePool)) {
            if (w.rawPkg != pkg) continue
            try { w.stop() } catch (_: Throwable) {}
            try { w.shutdown() } catch (_: Throwable) {}
            // AND THE WRAPPER NO LONGER HOLDS A CLIENT (2026-12-24). A shut client left at state 2 is a wrapper
            // that claims to be ready and cannot speak: the language's next ask has to be the one that BUILDS the
            // replacement, not a speak into a client we shut a moment ago.
            w.tts = null; w.forgetClientState(); w.state = -1
            // A RELEASE RE-OPENS THE QUESTION of whether a client may be built on this engine (see
            // releasedEngineRefusesRebuild): the instance is the same, and the ask is new - up to FAILED_BUILDS_MAX.
            w.newClientAfterRelease = false
            w.failedBuilds++
            if (w.failedBuilds >= FAILED_BUILDS_MAX && !w.wedged) {
                w.wedged = true
                // THE PERSON HEARS WHY (2026-12-24). This used to be a log line and nothing
                // else; the voice rows read the mark and say the engine has stopped
                // answering, so its voices cannot be used right now. The line below says the
                // same thing to whoever reads the log he sends.
                EngineFinder.markUnavailable(w.pkg, EngineFinder.Unavailable(EngineFinder.WHY_WEDGED, null))
                // THE TRUTH, IN THE LOG HE WILL READ (owner via main, 2026-12-24): a client cannot force another
                // app's process to die, so when the engine keeps answering with nothing, something outside Easy
                // Voice is keeping it alive. That is a fact about the engine, not a reason to stop asking for it: the
                // rebuild still happens (releasedEngineRefusesRebuild), and this language is moved to another engine
                // where one can take it.
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, pkg + ": " + w.failedBuilds + " clients have been built and" +
                    " none of them could answer -- the engine itself is wedged, and something outside Easy Voice is" +
                    " keeping its process alive. It is asked for a client again rather than never - a cold engine is" +
                    " not a reason to stop asking - and this language goes to another engine when one can take it.")
            }
        }
        return true
    }
    // A CLIENT THAT ANSWERS "NO CONNECTION" IS THE WITNESS, NOT OUR SERVICE CONNECTION (2026-12-24). We deleted the
    // keep-alive binding today because a SERVICE CONNECTION is the wrong witness: it is a fact about our own plumbing,
    // and holding it kept a foreign process alive so the fact never changed (his 1217 log: the same binder before and
    // after a release, because our startService kept the engine's service from ever being destroyed). The client's own
    // answers are the right witness - getVoices and getLanguage answer null when its session is gone, and a speak that
    // returns ERROR says so - and they are what TalkBack uses ("Bad TextToSpeech instance detected. Re-creating.").
    // They cost nothing in lifecycle: nothing of ours is bound and nothing is started.
    //
    // What is kept from the deleted handler is its BODY, because the behaviour was right and only its witness was
    // wrong: the cached voice describes a connection that is gone, so it is cleared; the wrapper stops being
    // selectable; and the utterance it was holding is unblocked, with the chunk handed to another engine when one can
    // take it. Never called from a ServiceConnection, and never a licence to retry in place: three failed clients for
    // one engine is a wedged engine (releasedEngineRefusesRebuild). The name is the one the deleted handler had, so
    // the harness that proved its body still proves it; the witness in front of it is what changed.
    private fun onEngineProcessGone(pkg: String) {
        // GUARDED LIKE THE SERVICE-CONNECTION CALLBACKS IT REPLACED (2026-12-24, invariant #27). It runs on the main
        // looper from a binder callback (the scan) and from speakRefused, and an escape here is an uncaught exception
        // on the main thread, which is the death of this process and a screen reader with no voice.
        try {
        val normPkg = normPkg(pkg)
        for (dead in enginePool) {
            if (dead.pkg != normPkg) continue
            dead.forgetClientState()
            if (dead.state == 2) dead.state = -1
            break
        }
        EasyVoiceLogger.error(EasyVoiceLogger.TAG, pkg + ": its client answers that it has no connection -- the cached" +
            " voice is cleared, the wrapper is not selectable, and the utterance it held is released")
        if (speakingPkg != normPkg) return
        speakingPkg = null
        val retry = retryOnEngineDeath
        if (retry != null && retry(pkg)) return
        synchronized(syncLock) { isStopped = true; syncLock.notifyAll() }
        } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "onEngineProcessGone: " + ex.toString()) }
    }
    // THE ENGINE'S VOICE LIST, READ ONCE PER LOAD. The three readers below (this one, a
    // refused setLanguage, a refused setVoice) ask the same client the same question
    // inside one load, so the first read answers for all of them. What can change an
    // engine's list between those points is a voice-data install (its own broadcast,
    // which starts a new load) or the client being replaced (cleared by
    // forgetClientState); neither can happen between two reads of one load.
    private fun voicesOf(wrapper: EngineWrapper): Set<android.speech.tts.Voice>? {
        if (wrapper.loadVoicesRead) return wrapper.loadVoices
        val read = try { wrapper.tts?.voices } catch (_: Exception) { null }
        wrapper.loadVoices = read
        wrapper.loadVoicesRead = true
        return read
    }
    private fun clientListsNoVoices(wrapper: EngineWrapper): Boolean {
        if (wrapper.voicesSeen) return false
        // BOTH SIDES (2026-12-24): the tracing's read and answer line, and the liveness rule's record of whether the
        // engine ANSWERED. Taking either alone would be a silent revert of the other - the tracing without
        // EngineWrapper.answered is the pre-fix app with new log lines, and the liveness rule without the read is
        // a rule with nothing to read.
        val voicesRead = voicesOf(wrapper)
        val voices = voicesRead ?: return false
        if (voices.isNotEmpty()) { wrapper.voicesSeen = true; wrapper.answered = true; return false }
        // IT LISTED NOTHING: the opposite of an answer, and the same rule (EngineWrapper.answered).
        wrapper.answered = false
        return true
    }
    // THE EPISODE'S RESTORE, BOUGHT BY EVIDENCE (G2/G3, 2026-12-23). One place, because there are TWO shapes
    // that identify a stale client and they must spend the same budget and say the same thing:
    //   * a SUCCESSFUL load on a client that lists no voices, and
    //   * a REFUSAL while the engine itself says the language IS available - the owner's shape on 1185:
    //     isLanguageAvailable(hin) = 0 and setLanguage(hi_IN) = -2, nine times in 22 seconds, because the
    //     client's cached list holds an hi_IN voice whose locale is zxx, so the platform cannot find the name.
    // The second was the missing one: clientListsNoVoices was only asked on the success path, so his case never
    // reached it - the same mistake as 463f5f3e, in the other branch.
    // ONE RESTORE PATH, AND NO BUDGET (owner, 2026-12-23: "why are you making double clients? There should be
    // only ONE client. And whatever happens -- update, or restore, or closed, or anything at all -- the client
    // should restore again, meaning refresh again. That is how it should work."). This function used to decide
    // whether the episode could still afford a restore: the first was bought, the second was "the SECOND and
    // last", and after that it returned in silence until an event handed the budget back. The one event that
    // matters is the one a wedged-but-alive engine never produces - Google's client goes stale while its process
    // stays up - so the state it created was permanent: a stale client, no line saying why nothing was done, and
    // nothing but killing the process to clear it (Clear all from Recents fixed the owner's phone; an app update
    // broke it again). Now every refusal that names a stale client asks for the one restore path, and the only
    // guard left is the coalescing inside it (restoring, restoreWanted), which stops two refreshes at the same
    // instant rather than counting them.
    // THE THREE TRIGGERS ARE NAMED IN THE LOG (owner via main, 2026-12-23), because his next log has to say WHICH one
    // his phone is on instead of us inferring it from a build that works: refresh[ask-refused] - the engine refused the
    // language it says is available; refresh[spoke-nothing] - the sentence did not speak on a client that answers every
    // call; refresh[stale-client] - the language loaded and the client lists no voices at all. Each site logs its own
    // tag and calls clientIsDead directly (2026-12-24): the wrapper that used to sit here was the budget's last
    // remains, and a wrapper whose body is "log, then call" is a name to keep in step with the thing it wraps.
    private fun languageLoaded(wrapper: EngineWrapper, locale: java.util.Locale, appLoaded: Boolean) {
        wrapper.localeSet = true
        wrapper.loadSucceeded(locale)
        // IT ANSWERED: setLanguage returned SUCCESS, which is one of the two proofs (EngineWrapper.answered). The
        // list read below is the other, and the later of the two wins - a client that answers SUCCESS and lists
        // NOTHING is the stale client, not an engine that answered.
        wrapper.answered = true
        wrapper.currentVoiceKnown = false
        wrapper.namedBy = 0
        wrapper.appLoaded = appLoaded
        // G2 AND G3, IN THE ONE PLACE EVERY SUCCESSFUL LOAD PASSES (2026-12-23). 463f5f3e asked this inside the
        // REFUSAL branch only, so a client that answers SUCCESS and lists nothing - the owner's shape, which
        // 1181 did not fix - was never tested. The question is asked here, once, for every way a language loads.
        if (!clientListsNoVoices(wrapper)) return
        val staleWhy = "refresh[stale-client] setLanguage(" + locale + ") answered SUCCESS and the client lists NO voices at all"
        EasyVoiceLogger.error(EasyVoiceLogger.TAG, wrapper.rawPkg + " " + staleWhy + " -- the engine is fine and" +
            " the client is stale, so the client is refreshed")
        clientIsDead(wrapper, staleWhy)
    }
    private fun setLanguageFailed(wrapper: EngineWrapper, locale: java.util.Locale, result: Int?) {
        voiceLoadFailed = true
        // ASKED ONCE, NOT ON EVERY CHUNK (2026-09-23). The test below reads the
        // engine's WHOLE voice set across a binder -- hundreds of Voice objects on
        // Google TTS -- and a language the engine refuses fails here on every
        // chunk of it. -1 needs no test at all (it is only ever the engine's own
        // answer, above); and a refusal already found to come from a live client
        // is the same answer from the same client until that client is replaced
        // or its process dies, both of which clear refusedLocale.
        if (result == TextToSpeech.LANG_MISSING_DATA) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, wrapper.rawPkg + " setLanguage(" + locale + ") = -1: the engine has no data for it -- kept, not restored")
            voiceLoadLasting = true
            return
        }
        // THE "AGAIN -- KEPT" SHORT CUT IS GONE (owner, 2026-12-23: "whatever happens -- update, or restore, or closed,
        // or anything at all -- the client should restore again, meaning refresh again"). It existed because the test
        // below reads the engine's whole voice list, and a refused language fails on every chunk of it. But it also
        // meant that only the FIRST refusal of a given client could ever refresh it: every later one was answered
        // from the memory of the first, with the client stale the whole time. His phone's shape is exactly that - the
        // same refusal nine times in 22 s - so each refusal is examined now, and the cheap answers (-1, a call, a
        // session) still cost no read.
        // A LIVE ENGINE THAT SAYS NO IS NOT RESTORED (2026-09-23, owner: "force stop
        // karta hun to Google mar jata hai ... aapko find karna chahie ki TTS mar
        // kyon jaate hain"). The owner's log: Google failed setLanguage on every
        // Hindi chunk, the restore answered "not applicable" because its ten were
        // already spent, yet speak() on the SAME client returned SUCCESS -- a dead
        // client cannot do that. And the scan's fresh clients got SUCCESS from
        // Google with ZERO voices. AOSP's setLanguage returns LANG_NOT_SUPPORTED
        // (-2) not only for a dead client but also when the engine's
        // getDefaultVoiceNameFor is empty or its getVoices() lacks that name --
        // i.e. an engine that is up but has not loaded its voices yet, which is a
        // cold Google after a reboot or after this app was force-stopped.
        //
        // Restoring that engine shut its client down and built a new one, over
        // and over, while it was still starting: each one a new session through
        // the system's TTS manager, and after ten the engine was given up on for
        // the life of the process. It never helped -- the engine was alive -- and
        // it kept the engine from ever settling.
        //
        // The test is AOSP's own: getVoices()'s runAction error result is NULL (no
        // connection, or the call threw), while a connected engine answers a Set,
        // empty or not. So: connected AND bound to the engine we asked for ->
        // keep the client; the next utterance calls setLanguage again (curLocale
        // stays unknown), and speaks the moment the engine has its voices. Dead,
        // or re-bound elsewhere (the AOSP fallback to the default engine, i.e. us)
        // -> restore exactly as before.
        try {
            val client = wrapper.tts
            val available = try { client?.isLanguageAvailable(locale) } catch (_: Exception) { null }
            // THE LOAD'S ONE READ (see voicesOf): a refused setVoice earlier in this same
            // load already asked, and this is that answer.
            val voices = voicesOf(wrapper)
            val forLang = voices?.count { v -> try { v.locale.cachedIso3Language() == locale.cachedIso3Language() } catch (_: Exception) { false } }
            // THE ENGINE'S ANSWER, RECORDED WHERE IT IS READ (owner, 2026-12-24). This is the read that says whether
            // the engine answered - a voice list - or refused: -2 or an empty list is COLD, and the restore guard
            // asks exactly this (EngineWrapper.answered). A list that could not be read is neither.
            wrapper.answered = voices != null && voices.isNotEmpty()
            val engineSays = "isLanguageAvailable = " + available +
                ", voices = " + (voices?.size?.toString() ?: "null (no connection)") +
                (if (forLang != null) ", for this language = " + forLang else "")
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, wrapper.rawPkg + " setLanguage(" + locale + ") = " + result +
                "; engine says " + engineSays)
            if (client != null && voices != null &&
                isSameEnginePkg(EngineFinder.boundEngineOf(client, wrapper.rawPkg), wrapper.rawPkg)) {
                // LASTING OR FOR NOW (Invert TTS, 2026-11-12; see
                // failureIsLasting). A live engine that lists voices and NONE
                // installed for this language cannot speak it, and waiting will
                // not change that. One with no voices at all is still loading
                // them -- a cold start after a reboot, an update or a kill: the
                // 2026-09-23 log above, "SUCCESS with 0 voices" -- and one that
                // has an installed voice for it refused only for now. A voice
                // listed with KEY_FEATURE_NOT_INSTALLED ("notInstalled", AOSP
                // TextToSpeech.Engine: "may need to download additional data to
                // be fully functional") is not one it can speak.
                val installedForLang = voices.count { v ->
                    try { v.locale.cachedIso3Language() == locale.cachedIso3Language() &&
                          v.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) != true } catch (_: Exception) { false }
                }
                val lasting = voices.isNotEmpty() && installedForLang == 0
                // A CLIENT THAT LISTS NO VOICES HAS NOT ANSWERED (owner via main, 2026-12-23). The rule below was
                // written for a COLD engine - "SUCCESS with 0 voices" after a reboot - and it keeps the client
                // and waits. On the owner's phone the same shape is a STALE client: Google's process was killed
                // (his log, 17:00:06, ten engines inside 300 ms), the client still answers, its voice list is
                // empty, and it never speaks again until Easy Voice's own process dies - which is why Clear all
                // from Recents fixed it and an app update, which kills the process, broke it again.
                //
                // So an empty voice list no longer means "be patient" on its own: it buys ONE restore, through
                // the same one restore path every other refusal uses (clientIsDead -> restoreEngine) - the engine
                // spoke, its process came back, it was updated), so this cannot become the 2026-09-23 loop of
                // ten restores that gave an engine up for the life of the process. A cold engine costs one
                // restore and settles; a stale client is replaced and speaks.
                // HIS OWN PHONE DEMONSTRATED IT BEFORE WE WROTE IT. In the log of 2026-12-23 the only time
                // Google spoke Hindi in the whole file - 17:00:22, first sound 1799.9 ms - was 2.5 seconds
                // after "com.google.android.tts restored" at 17:00:19, on the fresh client that restore built.
                // The same engine then went stale again and hung, five times, with no onStop at all: never
                // stopped, never started. The five utterances on the other engine that produced no sound in
                // that log all DO have an onStop - they were cut off by the next announcement, which is the
                // app working normally. That is the difference between "we stopped it" and "it never started".
                // THE ENGINE SAYS YES AND THE CLIENT SAYS NO (2026-12-23, the owner's log on 1185): the engine
                // answers isLanguageAvailable = 0 - available - while this same call returns -2. WHAT THE TWO
                // ANSWERS MEAN IS READ OFF AOSP, NOT GUESSED (TextToSpeech.java 1579-1630): setLanguage asks the
                // engine FOUR questions - isLanguageAvailable, getDefaultVoiceNameFor, loadVoice(name), then
                // getVoice(name) against a freshly read getVoices() - and returns -2 at three of them after the
                // first has already said yes. Which one disagreed is recorded nowhere. And the "zxx" the log
                // printed is not a locale any list holds: it is this file's own placeholder for "no voice was
                // read" (see curLocale's declaration), because getVoice() answers null when no voice name was
                // ever written into the client's params and setLanguage writes that name only after all four
                // pass. So the honest reading is "the platform's own answers contradicted each other and this
                // client ended up with no voice at all" - a client to replace, not an engine to blame. It comes
                // BEFORE the empty-list test because his list is NOT empty.
                if (result == TextToSpeech.LANG_NOT_SUPPORTED && available != null && available >= TextToSpeech.LANG_AVAILABLE) {
                    val askWhy = "refresh[ask-refused] setLanguage(" + locale + ") = -2 while isLanguageAvailable = " + available +
                        " (the engine says available, the client refuses: its list is stale)"
                    EasyVoiceLogger.error(EasyVoiceLogger.TAG, wrapper.rawPkg + " " + askWhy + " -- the engine is fine" +
                        " and the client is stale, so the client is refreshed")
                    clientIsDead(wrapper, askWhy)
                    return
                }
                if (voices.isEmpty()) {
                    // AN EMPTY LIST IS THE ONE PIECE OF EVIDENCE (owner, 2026-12-24). Let go of the engine
                    // before deciding anything else: a client rebuilt over a connection we never dropped is
                    // what kept Google dead behind a live binder on his phone.
                    if (releaseHeldEngine(wrapper.rawPkg, "setLanguage(" + locale + ") refused and the engine lists" +
                            " NO voices at all (voices = 0)")) {
                        wrapper.refusedLocale = locale.toString()
                        wrapper.refusedLasting = false
                        wrapper.refusedIso3 = try { locale.cachedIso3Language() } catch (_: Throwable) { null }
                        wrapper.refusedWhy = "released: setLanguage = " + result + ", " + engineSays
                        voiceLoadLasting = false
                        return
                    }
                    // AND THEN IT IS NOT RESTORED (2026-12-24, his 1215 log). The release decides "this engine
                    // instance has no voices" and the very next line used to refresh it: clientIsDead -> restoreEngine
                    // -> bindEngineKeepAlive on the SAME instance, which is the connection the release had just
                    // dropped. That is how a release is defeated - his log shows the guard saying "not released
                    // again" eight times over sixteen restores and no first sound from Google at all. So the
                    // decision stands: the client is shut down and left, and the system gets its chance to build
                    // a fresh engine. The next load asks again; if it answers, we speak.
                    EasyVoiceLogger.error(EasyVoiceLogger.TAG, wrapper.rawPkg +
                        " setLanguage(" + locale + ") refused and the client lists NO voices at all -- the engine was" +
                        " let go of and is NOT restored: rebuilding a client over the same connection is what" +
                        " defeated the release, so this instance is left to the system")
                    // SAID PLAINLY, BECAUSE IT IS THE ONLY THING THAT WORKS (owner, 2026-12-24: "force stop karta
                    // hun to Google mar jata hai ... chalna shuru ho jata hai"). An engine that answers with an
                    // empty voice list is stuck INSIDE ITS OWN PROCESS, and nothing this app can call repairs that:
                    // the process has to go. Telling him beats silence, and it is not an engine switch - the words
                    // for this language end here, with a reason on screen.
                    EasyVoiceLogger.error(EasyVoiceLogger.TAG, "ACTION: " + wrapper.rawPkg + " is stuck (no voices for" +
                        " any language). Force-stop it in Android Settings > Apps > " + wrapper.rawPkg + " > Force stop." +
                        " That clears it; nothing inside Easy Voice can.")
                    // NOT UNDER THE SENTENCE HE IS HEARING (owner via main, 2026-12-24). This is a load that
                    // failed, and the chunk in his ear belongs to this same engine: stopping and shutting it
                    // here cuts that chunk to fix a load for the NEXT one. The decision is recorded now, the
                    // teardown waits for the end of the sentence, and endSynthesis performs it.
                    val speakingNow = speakingPkgField
                    if (speakingNow != null && isSameEnginePkg(speakingNow, wrapper.rawPkg)) {
                        stuckAfterSentence = wrapper
                        EasyVoiceLogger.error(EasyVoiceLogger.TAG, wrapper.rawPkg + ": it is speaking, so it is let go" +
                            " of when this sentence ends rather than under it -- the chunk in his ear is not cut to" +
                            " repair a load for the next one")
                    } else {
                        try { wrapper.stop(); wrapper.shutdown() } catch (_: Throwable) {}
                        wrapper.tts = null; wrapper.forgetClientState()
                        wrapper.state = -1
                    }
                    wrapper.refusedLocale = locale.toString()
                    wrapper.refusedLasting = false
                    wrapper.refusedIso3 = try { locale.cachedIso3Language() } catch (_: Throwable) { null }
                    wrapper.refusedWhy = "released, not restored: setLanguage = " + result + ", " + engineSays
                    voiceLoadLasting = false
                    return
                }
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, wrapper.rawPkg + " is connected and answering -- kept, not restored" +
                    (if (lasting) "; it cannot speak this language" else "; it may speak it once it is ready"))
                wrapper.refusedLocale = locale.toString()
                wrapper.refusedLasting = lasting
                wrapper.refusedIso3 = try { locale.cachedIso3Language() } catch (_: Exception) { null }
                wrapper.refusedWhy = "setLanguage = " + result + ", " + engineSays + ", installed for this language = " + installedForLang +
                    (if (lasting) " (it cannot speak this language)" else " (it may speak it once it is ready)")
                voiceLoadLasting = lasting
                return
            }
        } catch (_: Throwable) {}
        clientIsDead(wrapper, "setLanguage failed and the engine does not answer")
    }
    // setVoice FAILED. Its -1 is ERROR, which is both runAction's dead-client
    // answer and a live engine refusing that voice (not downloaded, or gone
    // since the scan). The same test as setLanguageFailed tells them apart:
    // a client that still answers getVoices() through its own engine is kept,
    // because a restore cannot give an engine a voice it does not have.
    // True when the ENGINE ANSWERED - it listed voices - and only the name was
    // refused: the client is kept. False when it has not answered: a client with no
    // connection is dead and its restore is asked for, and one that lists NO voices
    // is a cold engine, which is let go of so the system can build it fresh.
    private fun setVoiceFailed(wrapper: EngineWrapper, voice: android.speech.tts.Voice, result: Int?): Boolean {
        // A REFUSAL IS NOT AN ANSWER (owner, 2026-12-24, his 1227 log). This used to read the return value as the
        // answer - "the engine answered and refused this name" - and then KEEP the client on that word. His log has
        // "setVoice(hi-IN-language) = -1 (the engine answered and refused this name)" followed immediately by
        // "is connected and answering -- kept, not restored", and 2 ms later the same client answered
        // "isLanguageAvailable = -2, voices = 0". AOSP says why a -1 cannot be read that way: setVoice passes
        // LANG_NOT_SUPPORTED as runAction's errorResult, so a client that is gone answers -2, and ERROR (-1) comes
        // back from the engine refusing that name OR from an engine with no voices to load - the cold Google in that
        // very log. So the answer is read the way setLanguageFailed reads it: the voice list. One read, on a path
        // that has already failed, never per utterance - INVARIANT #32 names this function as one of the places
        // allowed to ask. What it answers is recorded on the wrapper (EngineWrapper.answered), which is what the
        // restore guard asks.
        val client = wrapper.tts
        val returned = result != null && result >= TextToSpeech.ERROR
        // THE LOAD'S ONE READ (see voicesOf): the first read of this load answers here
        // too, so a load whose setVoice is refused and whose setLanguage is refused
        // marshals the list once instead of twice.
        val voices = voicesOf(wrapper)
        val answered = voices != null && voices.isNotEmpty()
        wrapper.answered = answered
        EasyVoiceLogger.error(EasyVoiceLogger.TAG, wrapper.rawPkg + " setVoice(" + voice.name + ") = " + result +
            (if (returned) "; the engine refused this name" else "; no client answered") +
            "; engine says voices = " + (voices?.size?.toString() ?: "null (no connection)"))
        try {
            if (answered && client != null &&
                isSameEnginePkg(EngineFinder.boundEngineOf(client, wrapper.rawPkg), wrapper.rawPkg)) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, wrapper.rawPkg + " is connected and answering -- kept, not" +
                    " restored (it listed " + voices.size + " voices)")
                return true
            }
            // COLD, SO THE SAME ACTION setLanguageFailed TAKES (owner, 2026-12-24: one rule, applied everywhere). An
            // engine that lists no voices has not answered, and the answer to a cold engine is to let go of the
            // client we hold so the system can build it fresh - not to keep it, and not to restore over the
            // connection we never dropped. releaseHeldEngine defers itself when this engine is holding the sentence
            // he is hearing, and the deferred release is performed by endSynthesis.
            if (client != null && voices != null && voices.isEmpty() &&
                isSameEnginePkg(EngineFinder.boundEngineOf(client, wrapper.rawPkg), wrapper.rawPkg)) {
                releaseHeldEngine(wrapper.rawPkg, "setVoice(" + voice.name + ") refused and the engine lists NO" +
                    " voices at all (voices = 0)")
                return false
            }
        } catch (_: Throwable) {}
        clientIsDead(wrapper, "setVoice failed and the engine does not answer")
        return false
    }
    // THE CLIENT IN THIS WRAPPER CAN NO LONGER BE USED. It stops being selectable
    // at once -- state -1, so no loader hands it another chunk and nothing speaks
    // into a dead connection -- and the engine's ONE restore is asked for.
    // Whether that runs now or when the engine's process is back is
    // restoreEngine's decision, not the caller's.
    //
    // The client is shut down HERE rather than when the restore runs, which may
    // be much later: a client that reconnected behind our back (runAction's
    // reconnect) holds a live session -- to Easy Voice itself, or through the
    // system's TTS manager, which keeps its own binding to the engine until the
    // client asks to disconnect. Nothing waits for that to be released.
    // `releaseUtterance`: the client was found dead BY THE SENTENCE IT WAS HOLDING (a
    // refused speak, the scan finding it not answering), so the utterance is released
    // before the client is taken out of use rather than at its next error callback. The
    // two calls that used to stand side by side at those sites are one call now, in the
    // one order that is safe: onEngineProcessGone marks the wrapper BEFORE it releases,
    // so the hand-over cannot pick this same client again, and the marking below then
    // finds it already at -1 and only shuts the client down.
    private fun clientIsDead(wrapper: EngineWrapper, why: String, releaseUtterance: Boolean = false) {
        if (wrapper.restoring || (wrapper.state == -1 && wrapper.tts == null)) return
        if (releaseUtterance) onEngineProcessGone(wrapper.rawPkg)
        wrapper.state = -1
        try { wrapper.stop(); wrapper.shutdown() } catch (_: Exception) {}
        wrapper.tts = null; wrapper.forgetClientState()
        restoreEngine(wrapper.pkg, why)
    }
    // A READY CLIENT THAT REFUSES TO SPEAK (owner, 2026-11-11: "update ... vah
    // Nahin chalta hai ... ram ko clear Karke ... Chalna shuru ho jata hai").
    // Only a failed setLanguage / setVoice, a re-bound client and our binding's
    // death notice ever took a ready (2) wrapper out of use. But a load that
    // finds the voice already in place makes no call at all (the params-locale
    // and "Do nothing!" paths), and a client whose system session went away
    // answers every call with its error value -- AOSP TextToSpeech.Connection.
    // runAction: `if (mService == null) return errorResult`, no reconnect -- so
    // speak() failed on every utterance, the wrapper stayed at 2, and nothing
    // looked at it again: every event that hands a restore back acts only on
    // a -1 wrapper. Only this process dying cleared it. Now the refusal is
    // checked the way setVoiceFailed checks a refused voice: a client that
    // still answers getVoices() through its own engine is kept (the engine
    // refused this request); one that does not is dead, and its engine's
    // restore is asked for.
    private fun speakRefused(wrapper: EngineWrapper, client: TextToSpeech, why: String) {
        try {
            if (wrapper.tts !== client || wrapper.state != 2) return
            val voices = try { client.voices } catch (_: Exception) { null }
            // THE ENGINE'S ANSWER, RECORDED (owner, 2026-12-24): a voice list is one, nothing back is not.
            wrapper.answered = voices != null && voices.isNotEmpty()
            if (voices != null && isSameEnginePkg(EngineFinder.boundEngineOf(client, wrapper.rawPkg), wrapper.rawPkg)) {
                // A SENTENCE THAT DID NOT SPEAK IS THE PLAINEST EVIDENCE OF A STALE CLIENT (owner, 2026-12-23: "whatever
                // happens ... the client should restore again, meaning refresh again"; and his phone: "Hindi does not
                // read at all"). This used to answer "kept" - a client that still lists voices was believed - so a
                // client that answered every call and spoke nothing was never refreshed, and no ask ever happened.
                // It refreshes now. The coalescing in restoreEngine (restoring, restoreWanted) is what stops a storm:
                // one refresh per client at a time, and the utterance that failed is handed on as before.
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, wrapper.rawPkg + " " + why + " while it is connected and" +
                    " answering -- the client is stale, so it is refreshed")
                val spokeWhy = "refresh[spoke-nothing] " + why + " while the engine answers"
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, wrapper.rawPkg + " " + spokeWhy + " -- the engine is fine" +
                    " and the client is stale, so the client is refreshed")
                clientIsDead(wrapper, spokeWhy)
                return
            }
            // THE CLIENT ITSELF SAYS IT HAS NO CONNECTION: that is the witness, and the handler is told before the
            // client is taken out of use, so the utterance it was holding is released now rather than at its next
            // error callback.
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, wrapper.rawPkg + ": the client says it has no connection (" + why +
                ") -- evidence: speak() returned an error and the client's own getVoices answered nothing")
            clientIsDead(wrapper, why + " and the engine does not answer", releaseUtterance = true)
        } catch (ex: Throwable) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "speakRefused: " + ex.toString())
        }
    }
    // THE SCAN FOUND OUR READY CLIENT NOT ANSWERING (EngineFinder, through the
    // companion). It read getVoices() on the client liveClient handed it and got
    // nothing back, which a connected client never answers (an engine with no
    // voices answers an empty set). Same evidence as a refused speak, and the
    // same handling: clientIsDead takes the client out of use and asks for the
    // engine's restore, which runs now if our binding sees the engine's process
    // up and otherwise when that process comes back. The scan's own answer
    // restores nothing (owner, 2026-11-19; see easyVoiceChosen).
    private fun onLiveClientFailed(rawPkg: String, client: TextToSpeech) {
        onMainThread {
            try {
                val wrapper = wrapperFor(rawPkg) ?: return@onMainThread
                if (wrapper.tts !== client || wrapper.state != 2 || wrapper.restoring) return@onMainThread
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, rawPkg + ": the scan found our client not answering")
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, rawPkg + ": the client says it has no connection -- evidence: the" +
                " scan's own getVoices call on that client answered nothing")
                clientIsDead(wrapper, "the scan found its client not answering", releaseUtterance = true)
            } catch (ex: Throwable) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "onLiveClientFailed: " + ex.toString())
            }
        }
    }

    private fun loadVoiceImpl(pkg: String, locale: java.util.Locale, variant: String, dedicated: Boolean, exact: Boolean = false) {
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "LoadVoice " + pkg + " " + locale + " " + variant }
        if (dedicated && modeInt != 3) { loadVoiceDedicated(pkg, locale, variant, dedicated); return }
        val normPkg = normPkg(if (pkg.isEmpty()) lastEnginePkg else { lastEnginePkg = pkg; pkg })
        val poolEntry = enginePool.withIndex().firstOrNull { it.value.pkg == normPkg && it.value.state == 2 }
        if (poolEntry != null) {
            engineIndex = poolEntry.index
            val wrapper = poolEntry.value
            // A NEW LOAD, A NEW ANSWER (see voicesOf): nothing read for the last one is used.
            wrapper.loadVoicesRead = false; wrapper.loadVoices = null
            if (variant.isEmpty() && wrapper.voiceName.isNotEmpty()) { EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Load voice original" }; loadVoiceOriginal(normPkg, locale); return }
            // A PLACEHOLDER, NOT A LOCALE (2026-12-23): nothing ever reports zxx. It stands for "no voice was
            // read from this client", and getVoice() answers null exactly when setLanguage returned before it
            // wrote the voice name into the client's params (AOSP TextToSpeech.java 1630, 1774-1783).
            var curLocale = localeOf("zxx")
            var curVoiceName = ""
            // THE CURRENT VOICE'S LOCALE WITHOUT A VOICE-SET MARSHAL (owner,
            // 2026-10-06: "performance top notch ... koi jugaad nahin").
            // After a successful setLanguage the voice name in the client's
            // params is one we were never told, so voiceNow() below asks
            // getVoice() -- AOSP's getVoices() marshal of the engine's whole voice
            // set -- and on a *Default language the only thing used from that
            // answer is its LOCALE. AOSP's setLanguage writes that locale into the
            // same params (KEY_PARAM_LANGUAGE/COUNTRY/VARIANT = the chosen
            // voice's getISO3Language / getISO3Country / getVariant), and
            // getLanguage() reads them back with "No service call". So when the
            // name cannot matter -- the request is *Default, which no engine
            // voice is called, so the "Do nothing!" test below cannot fire --
            // the locale comes from there. The name is fetched later, exactly as
            // before, if the variant this engine stores for the locale turns out
            // to be a named voice. Logging on keeps the old read and its line.
            //
            // AND A NAMED VOICE IN ANOTHER LANGUAGE (owner, 2026-10-15: "jo
            // lambi process ... jo directly ho jata hoga"). The name cannot
            // matter there either: the voice in the params is of the params'
            // language, the one asked for is of the request's, so "Do nothing!"
            // cannot fire and a named request goes to setVoice whatever the
            // current name is. Switching from a *Default language to a named one
            // on the same engine (Hindi on *Default, Gujarati on a named voice,
            // both on Google) no longer marshals Google's whole voice set first.
            // Same language: the name can matter, the old read stays.
            //
            // LOGGING ON TAKES THE SAME PATH (owner, 2026-12-17: "language
            // switching ... voice switching ... usmein bhi thodi deri hai"). It
            // used to keep the old read so the log could print the voice's name:
            // with logging on -- the state the owner's delay reports are taken in
            // -- every switch of a *Default language on a shared engine read the
            // engine's WHOLE voice set (getVoice is AOSP's getVoices marshal, ~470
            // voices on Google TTS) before its setLanguage, only to write a log
            // line. The log now prints the locale the client's params hold; what
            // is loaded is decided exactly as with logging off (tools/verify/
            // voicenow compares both modes with the commit before).
            var nameOwed = false
            var paramsLocale: Array<String>? = null
            if (wrapper.voiceName.isNotEmpty() && !wrapper.currentVoiceKnown) {
                val p = wrapper.paramLocale ?: wrapper.paramsLocaleNow()
                if (p != null && (variant == "*Default" || languageDiffersFromParams(locale, p))) {
                    nameOwed = true; paramsLocale = p; wrapper.paramLocale = p
                }
            }
            if (nameOwed) {
                // compared through localeMatchesParams; curLocale is not read
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " last " + paramsLocale!!.joinToString("_") + " (from the client's params)" }
            } else if (wrapper.voiceName.isNotEmpty()) {
                // voiceNow(), not `wrapper.tts!!.voice` -- see the field for why that
                // read is a full voice-set marshal and how this mirrors it exactly.
                // (It also fixes a second defect: `!!` on a client that state == 2
                // does NOT guarantee is non-null, because restoreEngine shuts the old
                // one down and constructs a replacement without clearing state, and
                // both init listeners assign cell[0], which is null on AOSP's
                // inline-ERROR dispatch.)
                val curVoice = wrapper.voiceNow()
                if (curVoice != null) {
                    curLocale = curVoice.locale
                    curVoiceName = curVoice.name
                    EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " last " + curLocale + " " + curVoiceName }
                    val curCountry = try { curLocale.cachedIso3Country() } catch (_: Exception) { "" }
                    val reqCountry = try { locale.cachedIso3Country() } catch (_: Exception) { "" }
                    if (localeIso3(curLocale) == localeIso3(locale) &&
                        (curCountry == reqCountry || reqCountry == "") &&
                        curVoiceName == variant) {
                        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " Do nothing!" }; return
                    }
                }
            }
            var effectiveVariant = variant
            // THE MAIN SETUP'S VARIANT REPLACED THE ONE ASKED FOR (per-app voice,
            // owner 2026-11-11). AutoTTS's f0 looks the variant up again here --
            // the first language entry on this engine and locale -- and loads
            // THAT, whatever the caller asked. For a language's own load it is the
            // same entry, so nothing changes; for an app's voice it was the main
            // setup's variant, so WhatsApp's Samantha and Telegram's Lekha both
            // spoke whatever the Configuration tab had for that language (and the
            // app's Test button too). An exact load keeps what it asked for.
            if (!exact) run {
                val localeTag = locale.toString()
                val stored = parsedVoiceList().firstOfPkgLocale[Pair(normPkg, localeTag)]
                if (stored != null) {
                    EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "voice: " + stored.raw }
                    // THE LAST TWO UNSYNCHRONIZED WALKS OF LangStore.languages WERE
                    // HERE AND IN loadVoiceDedicated (2026-09-11), and they were the
                    // two on the SPEAKING path -- the one place this hole costs a
                    // blind user speech rather than a settings screen.
                    //
                    // The 2026-09-10 pass closed every other reader and made
                    // LangStore.replaceAll the only writer, precisely so a rebuild on
                    // the main thread cannot tear a walk on another one. It missed
                    // these two. A bare `size` read followed by `get(index)` against a
                    // clear()+addAll is not a stale element, it is
                    // IndexOutOfBoundsException -- thrown out of loadVoice, which is
                    // reached from onLoadLanguage on binder threads, from the main
                    // looper inside onDone's post, and from speakChunk's bypass branch
                    // on the synthesis thread itself.
                    //
                    // entryAt was the element accessor that pass introduced, and it is
                    // gone (2026-12-25): nothing called it. The lookup below needs no
                    // element accessor -- variantForEngineLocale takes the list monitor
                    // ONCE and answers from the engine index, so no lock is held across
                    // the body and the logging inside the sibling loop cannot nest the
                    // logger's monitor inside this one (INVARIANTS #3).
                    // One lookup under one lock, the locale written once (owner,
                    // 2026-10-01; the language index since 2026-11-19): this was a
                    // lock per entry and a toString() per entry on every switch.
                    val found = LangStore.variantForEngineLocale(normPkg, localeTag)
                    if (found != null) effectiveVariant = found
                }
            }
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " variant " + effectiveVariant }
            // The client is on a named voice that is not this load's to keep: an
            // app's (for anyone), or any named voice (for an app's own load). The
            // engine's default voice for the language is then loaded even when the
            // language already matches (namedBy).
            val otherNamedVoice = wrapper.namedBy == 2 || (exact && wrapper.namedBy != 0)
            if (nameOwed && effectiveVariant != "*Default" &&
                (effectiveVariant.isEmpty() || !languageDiffersFromParams(locale, paramsLocale!!))) {
                // A named voice in the SAME language is wanted after all: the
                // comparison needs the name, so read the voice exactly as the old
                // path did (the "Do nothing!" test it carried cannot fire for a
                // *Default request). In another language the name cannot match,
                // so it stays unread and setVoice decides below.
                nameOwed = false
                val curVoice = wrapper.voiceNow()
                if (curVoice != null) { curLocale = curVoice.locale; curVoiceName = curVoice.name }
            }
            if (effectiveVariant == "*Default") {
                // ALWAYS ASKED, EVEN WHEN THE CLIENT ALREADY HOLDS THE LANGUAGE (owner, 2026-12-23). This branch used to
                // skip the ask whenever the client's locale matched - and a client that already "has" the language is
                // exactly what a stale client looks like: it answers nothing, because nothing is asked. His phone had
                // Hindi chosen, the client held Hindi, and no call was ever made again, so no refusal was ever seen and
                // no refresh could follow however the budget was arranged. The ask is the documented way to find out
                // (setLanguage, AOSP TextToSpeech 1579-1650), and it costs one binder call per load - the same order as
                // the speak that follows it - so the stale client is caught the moment it goes stale.
                // NOT "vs zxx" ANY MORE (2026-12-23): zxx was this file's placeholder printing itself as if
                // it were a locale the engine had reported, and it sent three readers after a sentinel that
                // does not exist in any voice list. Say what it means: this client has no voice name recorded.
                // WHY THIS IS setLanguage AND NOT setVoice (owner, 2026-12-23, build 1188): this call chose
                // the voice itself from the scan's ranking - not network-required, highest quality, lowest
                // latency - and handed it to setVoice. He heard the consequence immediately: "why has
                // reloq's voice become thin?" The engine's own default for that language WAS the voice he
                // had, and the ranking replaced it. A ranking must never override a voice a person already
                // had, and for a language with no recorded voice the engine's default is that voice. It is
                // also the documented way to ask: getDefaultVoiceNameFor is on ITextToSpeechService and
                // TextToSpeechService, not on TextToSpeech (docs/jugaad.md J-19), so the official path and
                // his ear agree here. A language whose voice IS recorded by name still goes through setVoice
                // above, unchanged.
                // THE ENGINE'S OWN DEFAULT NAME FOR THIS LANGUAGE, IF ONE IS RECORDED (owner, 2026-12-23:
                // setVoice with the engine's own default name, no ranking of ours). setLanguage is the call
                // that ASKS an engine for that answer, and on his phone it started answering -2 for a
                // language whose voices are there (his 1185 log: -2 nine times in 22 s). The name the first
                // success produced is kept with the scan, so from then on the voice is set by NAME and
                // setLanguage is not needed for that language again.
                val recordedDefault = EngineFinder.knownDefaultVoice(wrapper.rawPkg, locale)
                // Re-checked against the voices the scan recorded for this engine before it is used: a name
                // from a previous process may be gone (engine updated, voice deleted). A name that is not
                // there is not guessed at and nothing is ranked - it falls through to setLanguage, which is
                // the documented way to ask.
                val recordedVoice = if (recordedDefault != null) EngineFinder.knownVoice(wrapper.rawPkg, recordedDefault) else null
                var choseByItsOwnName = false
                if (recordedVoice != null) {
                    val setVoiceResult = try { wrapper.tts?.setVoice(recordedVoice) } catch (_: Exception) { null }
                    if (setVoiceResult != null && setVoiceResult >= TextToSpeech.SUCCESS) {
                        choseByItsOwnName = true
                        wrapper.localeSet = true; wrapper.loadSucceeded(recordedVoice.locale); wrapper.currentVoice = recordedVoice; wrapper.currentVoiceKnown = true; wrapper.namedBy = if (exact) 2 else 1; wrapper.appLoaded = exact
                        wrapper.voicePath = "by the engine's own default name"
                    } else if (!setVoiceFailed(wrapper, recordedVoice, setVoiceResult)) {
                        // The client is gone; setLanguage cannot be asked of it either.
                        choseByItsOwnName = true
                    }
                }
                if (!choseByItsOwnName) {
                    val setLangResult = wrapper.tts?.setLanguage(locale)
                    if (setLangResult != null && setLangResult >= TextToSpeech.LANG_AVAILABLE) {
                        languageLoaded(wrapper, locale, exact)
                        wrapper.voicePath = "by language"
                        // THE ONE MARSHAL THIS COSTS, ONCE PER ENGINE AND LANGUAGE: ask the engine which voice
                        // its own answer chose, and keep the name. getVoice() reads the client's params and
                        // then the engine's list, so it is asked only when no name is recorded yet - never on
                        // the speaking path, and never again for this language once the name is held.
                        if (recordedDefault == null) {
                            wrapper.currentVoiceKnown = false
                            val chosen = wrapper.voiceNow()
                            if (chosen != null && chosen.name.isNotEmpty()) {
                                EngineFinder.rememberDefaultVoice(this@EasyVoiceTtsService, wrapper.rawPkg, locale, chosen.name)
                            }
                        }
                    } else setLanguageFailed(wrapper, locale, setLangResult)
                }
            } else if (effectiveVariant != curVoiceName) {
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Check voice 1" }
                // f0 leaves the voice loop with `break block32` only when a voice
                // MATCHED the variant -- success or failure. A list that holds no
                // voice by that name falls straight through to the setLanguage
                // below, and so does a null list. Making the fallback the `else`
                // of `voices != null` cut off the first of those two: with a
                // stored variant naming a voice the engine no longer has --
                // renamed or dropped by an engine update -- AutoTTS still moves
                // the engine to the right LANGUAGE, and we left it wherever it
                // happened to be.
                var matchedAVoice = false
                // THE NAMED VOICE COMES FROM MEMORY (owner, 2026-11-19: "Ram mein le
                // jaane layak ... purana wala kuchh nahin rakhna hai"). The engine was
                // asked for its WHOLE voice list -- TextToSpeech.getVoices(), a binder
                // call marshalling every Voice, hundreds on Google TTS -- to find one
                // voice by name: at least once per client, and again for a variant
                // that copy lacked. The scan is the one place engines' voices are read;
                // it keeps them in memory (EngineFinder.knownVoices, saved with the
                // scan, so a new process has them at once), and setVoice needs only
                // what is kept -- read in AOSP: it sends the NAME to the engine and
                // puts the ISO3 parts of the LOCALE in the client's params. A voice the
                // engine refuses (gone since the scan, or not loadable now) leaves the
                // language to the setLanguage below; a dead client does not (its
                // restore is asked for in setVoiceFailed).
                val voiceObj = EngineFinder.knownVoice(wrapper.rawPkg, effectiveVariant)
                if (voiceObj != null) {
                    val setVoiceResult = try { wrapper.tts?.setVoice(voiceObj) } catch (_: Exception) { null }
                    if (setVoiceResult != null && setVoiceResult >= TextToSpeech.SUCCESS) {
                        matchedAVoice = true
                        wrapper.localeSet = true; wrapper.loadSucceeded(voiceObj.locale); wrapper.currentVoice = voiceObj; wrapper.currentVoiceKnown = true; wrapper.namedBy = if (exact) 2 else 1; wrapper.appLoaded = exact
                        wrapper.voicePath = "by name"
                        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "setVoice(" + voiceObj.name + ") = " + setVoiceResult + "; a named voice from the scan" }
                    } else matchedAVoice = !setVoiceFailed(wrapper, voiceObj, setVoiceResult)
                }
                if (!matchedAVoice && (otherNamedVoice || !(if (nameOwed) localeMatchesParams(locale, paramsLocale!!) else localeMatches(locale, curLocale)))) {
                    val setLangResult = wrapper.tts?.setLanguage(locale)
                    if (setLangResult != null && setLangResult >= TextToSpeech.LANG_AVAILABLE) { languageLoaded(wrapper, locale, exact); EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "setLanguage(" + locale + ") = " + setLangResult + "; on " + wrapper.tts.toString() } } else setLanguageFailed(wrapper, locale, setLangResult)
                }
            }
            wrapper.locale = locale; wrapper.voiceName = effectiveVariant
        } else { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "TTS is not ready"); engineIndex = -1; voiceLoadFailed = true; recoverEngineNotReady(if (pkg.isEmpty()) lastEnginePkg else pkg) }
    }
    // THE CONFIGURED ENGINE IS NOT READY: ASK FOR IT BACK (2026-09-23, owner:
    // "Google ... uska voice sab ko chala jata hai ... aisa kuchh karo ki vah
    // jaaye hi na"). "TTS is not ready" used to be the end of it: the utterance
    // was released unspoken and nothing tried again. A wrapper that reached -1
    // could only come back through onEngineProcessBack, which needs the
    // keep-alive binding to connect -- and when that bindService itself failed
    // (engine mid-update, the one case the owner keeps hitting) no callback is
    // ever delivered. An engine the scan found AFTER this service started was
    // never in the pool at all. Either way every language configured on it
    // stayed silent until the process died.
    //
    // A language asking for its engine IS the event. So:
    //   state -1      -> the keep-alive binding is made if it is missing (a bind
    //                    that works delivers onServiceConnected, which is an
    //                    event of its own), and restoreEngine is ASKED -- it
    //                    runs only if this episode's one restore is unused and
    //                    the process is not known to be down;
    //   not in pool   -> added (only once the init walk has finished, so the
    //                    walk's indices cannot move) and handled the same way;
    //   state 0, 1, 2 -> nothing: not reached yet, restoring, or fine.
    // SINCE 2026-09-23 THIS NO LONGER RESTORES ON EVERY UTTERANCE (owner:
    // "restore wala baar-baar try mat karaya karo, is vajah se hi problem ho
    // rahi hai"). A language on a dead engine asks here once per chunk; the
    // first ask spends the restore and every later one is a log line.
    // This utterance is still released unspoken, as before; the next one finds
    // the engine back. No clock, and nothing on the healthy path runs.
    // It runs on the main looper, which is where the pool is grown and the walk
    // runs; the callers are the synthesis and binder threads.
    // A FAILED LOAD DOES NOT GET TO STOP THE SENTENCE HE IS HEARING (owner via main, 2026-12-24). A load that
    // fails while its own engine is speaking used to recover that engine on the spot -- stop and shut -- which
    // cut the chunk in the listener's ear in order to fix a load for the NEXT chunk. tools/verify/prefetch seed
    // 4227 is the case: the prefetch for chunk 4 failed while chunk 3 spoke, and chunk 3 was the one lost. The
    // failure is recorded and the recovery waits for the end of the sentence, so the switch happens where the
    // next chunk is spoken (switchToAlternative, :2958) - one switch path, not a second one invented here.
    // The record is NOT swallowed: endSynthesis performs the recovery it deferred.
    @Volatile private var recoverAfterSentence: String? = null
    // the same rule for the engine a failed load decided to let go of: the teardown waits for the end of the
    // sentence that is speaking on it, and endSynthesis performs it.
    @Volatile private var stuckAfterSentence: EngineWrapper? = null
    private fun recoverEngineNotReady(rawPkg: String) {
        val speakingNow = speakingPkgField
        if (speakingNow != null && rawPkg.isNotEmpty() && isSameEnginePkg(speakingNow, rawPkg)) {
            recoverAfterSentence = rawPkg
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, rawPkg + ": a load failed while it is speaking -- recovering" +
                " it would stop the sentence he is hearing, so the recovery waits for the end of this sentence")
            return
        }
        onMainThread { recoverEngineNotReadyMain(rawPkg) }
    }
    private fun recoverEngineNotReadyMain(rawPkg: String) {
        try {
            if (rawPkg.isEmpty() || rawPkg.equals("disable", true) || rawPkg == packageName) return
            // An in-app voice (Piper) is no engine to bind or restore:
            // it is spoken here.
            if (InAppVoices.isInApp(rawPkg)) return
            val normPkg = normPkg(rawPkg)
            var wrapper: EngineWrapper? = null
            for (candidate in enginePool) { if (candidate.pkg.equals(normPkg, true)) { wrapper = candidate; break } }
            if (wrapper == null) {
                // NOT BEFORE THE STARTUP WALK HAS BEGUN (2026-12-15). AOSP's own
                // TextToSpeechService.onCreate ends with onLoadLanguage(the default
                // locale), i.e. inside our super.onCreate(), before initAllEngines
                // has built the pool. In a process whose language list is already
                // loaded -- a screen opened first, or this service made again in a
                // living process -- that load found no engine, and this added it
                // with a restore. initAllEngines, a moment later, clears the pool:
                // the restore's client then landed in a wrapper nothing held and
                // was never shut down, not even by onDestroy -- one more client to
                // the engine per service start, for the life of the process. The
                // walk starts that engine itself. Found running the real service on
                // the JVM with fake engines: 3 clients for 2 engines, one left open.
                if (!initDone || initializingIndex < walkList.size) return
                if (!EngineFinder.isTtsEngine(this, rawPkg)) return
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, rawPkg + " is configured but was not in the engine pool -- adding it")
                val added = EngineWrapper(rawPkg)
                added.state = -1
                enginePool.add(added)
                wrapper = added
            }
            if (wrapper.state != -1) return
            // A RESTORE THAT FAILED WITH THE PROCESS UP WAITED FOR AN EVENT THAT
            // MAY NEVER COME (owner, 2026-10-01: "update karta hun ... tab kaam
            // nahin karta"). Nothing else hands the restore back when the engine
            // simply answered badly once -- no death, no package event, no scan
            // while the app stays closed -- so the language stayed silent until
            // the app was opened. A language asking for the engine now gets ONE
            // more restore per episode (needRetryUsed), never one per utterance.
            //
            // AND THE SAME ONE ATTEMPT WHEN OUR BINDING SAYS THE PROCESS IS DOWN
            // (2026-11-11). Waiting for it is right only while it can still see
            // the process come back; parked or refused (see restoreEngine) it
            // never does, and with no package event and no scan the language
            // stayed silent until this process died. So the language's need is
            // the event: one restore through the system, quiet -- this utterance
            // is already released, and no later one waits on an engine that may
            // still be mid-install. If it fails, the episode waits for events as
            // before (the binding, the package, the scan, the engine speaking).
            // THE BINDING THAT USED TO ANSWER "IS ITS PROCESS BACK" IS GONE (2026-12-24), and with it the wait that
            // hung on it: the constructor is what brings an engine up, so the language's need is answered now,
            // through the system, once per episode (needRetryUsed).
            if (!wrapper.restoring && !wrapper.needRetryUsed) {
                wrapper.needRetryUsed = true
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "restoreTts " + wrapper.pkg + ": a language needs it and its" +
                    " client is not ready -- one restore, through the system")
                restoreEngine(wrapper.pkg, "not ready when a language asked for it", viaSystem = true, quiet = true)
                return
            }
            restoreEngine(wrapper.pkg, "not ready when a language asked for it")
        } catch (ex: Throwable) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "recoverEngineNotReady: " + ex.toString())
        }
    }
    private fun loadVoiceOriginal(pkg: String, locale: java.util.Locale) {
        val normPkg = normPkg(if (pkg.isEmpty()) lastEnginePkg else { lastEnginePkg = pkg; pkg })
        val poolEntry = enginePool.withIndex().firstOrNull { it.value.pkg == normPkg && it.value.state == 2 }
        if (poolEntry != null) {
            engineIndex = poolEntry.index; val wrapper = poolEntry.value
            // A NEW LOAD, A NEW ANSWER (see voicesOf). Its one caller clears it too; this
            // clears it again so the function is right on its own, whatever calls it next.
            wrapper.loadVoicesRead = false; wrapper.loadVoices = null
            // g0 runs the comparison unconditionally: the wrapper's locale can
            // be null, and n.e(null) is "zxx" while n.d(null) is "". Skipping
            // the whole test on null is not the same thing -- a request whose
            // own iso3 also resolves to "zxx" would match and AutoTTS would do
            // nothing, where a null check falls through to setLanguage.
            val wrapperLocale = wrapper.locale
            val reqCountry = nullableIso3Country(locale)
            if (nullableIso3(wrapperLocale) == nullableIso3(locale) &&
                (nullableIso3Country(wrapperLocale) == reqCountry || reqCountry.isEmpty())) return
            val setLangResult = wrapper.tts?.setLanguage(locale)
            if (setLangResult != null && setLangResult >= TextToSpeech.LANG_AVAILABLE) { languageLoaded(wrapper, locale, false); wrapper.locale = locale; wrapper.voiceName = "" } else setLanguageFailed(wrapper, locale, setLangResult)
        } else { engineIndex = -1; voiceLoadFailed = true; recoverEngineNotReady(if (pkg.isEmpty()) lastEnginePkg else pkg) }
    }
    private fun loadVoiceDedicated(pkg: String, locale: java.util.Locale, variant: String, dedicated: Boolean) {
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "loadVoice_Secondary " + pkg + " " + locale + " " + variant }
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Current Engine " + lastEnginePkg }
        val normPkg = normPkg(if (pkg.isEmpty()) lastEnginePkg else { lastEnginePkg = pkg; pkg })
        val poolEntry = enginePool.withIndex().firstOrNull { it.value.pkg == normPkg && it.value.state == 2 }
        if (poolEntry == null) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "TTS is not ready: " + normPkg + " is not a ready engine")
            engineIndex = -1; voiceLoadFailed = true; recoverEngineNotReady(if (pkg.isEmpty()) lastEnginePkg else pkg); return
        }
        val previousEngineIndex = engineIndex
        engineIndex = poolEntry.index
        val wrapper = poolEntry.value
        // A NEW LOAD, A NEW ANSWER (see voicesOf).
        wrapper.loadVoicesRead = false; wrapper.loadVoices = null
        // THIS GUARD PINS ONE VOICE PER **ENGINE**, NOT PER LANGUAGE, and until
        // 2026-09-11 it was the only path in the app that could keep the wrong
        // voice while writing NOTHING to the log.
        //
        // It is AutoTTS's, byte for byte -- h0 (noexc:1023) wraps its whole body
        // in `if (!bl || !((k0)f.get(d)).f)`, which is `if (dedicated &&
        // localeSet) skip` written the other way round, and `localeSet` is
        // assigned at the SAME seven sites in both apps (three in loadVoice, one
        // in loadVoiceOriginal, three here). So the guard itself is parity and
        // stays.
        //
        // WHAT WAS A DEFECT WAS THE FLAG IT READS, and that is fixed upstream in
        // forgetClientState() (2026-09-16) -- read the comment there before
        // touching anything here. In short: restoring an engine replaces `tts`
        // without clearing localeSet, so this guard would return for a client
        // that had never had a language loaded into it, and -- because the guard
        // returns BEFORE any setLanguage or setVoice -- nothing could ever
        // discover that the client was dead, so the restoreEngine those failures
        // trigger never ran either. The plain loadVoice path heals itself from a
        // bad restore precisely because it does make those calls and does see
        // them fail; this path could not, and that is why "Use dedicated
        // engines" went permanently silent where the normal path only stuttered.
        //
        // What it MEANS is worth stating, because it is surprising and it
        // matches a real report: "Use dedicated engines" assumes one engine per
        // language. Put Hindi, Gujarati and Marathi all on Google TTS and the
        // FIRST of them to load pins that engine's voice; every other language
        // on it is skipped here and speaks in the first one's voice, for the
        // life of the process, whatever the detector said. The owner reported
        // exactly that on 2026-09-11 (Marathi read in the Hindi voice, either
        // order), and detection was measured clean -- see
        // tools/verify/devanagari/run.sh.
        //
        // The line below is a LOG, not a behaviour change. Without it the one
        // path that can silently keep the wrong voice left no trace at all, so
        // no log the owner sends could ever name it.
        // A voice an app put on the engine (appLoaded) is not the voice this
        // guard keeps: the language's own voice is loaded back first, then kept.
        if (dedicated && wrapper.localeSet && !wrapper.appLoaded) {
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) {
                " *dedicated: keeping " + wrapper.voiceName + " on " + wrapper.pkg +
                ", not loading " + locale.toString() + " " + variant }
            return
        }
        // voiceNow(), for the reason written on the field: `tts.voice` is a full
        // voice-set marshal, and this path runs on every language change when
        // "Use dedicated engines" is on.
        val engineVoice = wrapper.voiceNow()
        val engineLocale = engineVoice?.locale ?: localeOf("zxx")
        val engineName = engineVoice?.name ?: ""
        if (previousEngineIndex == engineIndex && engineVoice != null) {
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " Engine Variant " + engineName }
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " Engine Locale " + engineLocale }
            if (localeMatches(locale, engineLocale) &&
                (engineName == variant || ((variant == "*Default" || variant.isEmpty()) && wrapper.namedBy != 2))) {
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " *0 Do nothing" }; wrapper.appLoaded = false; return
            }
        }
        var effectiveVariant = variant
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Searching " + normPkg + " " + locale }
        run {
            val stored = parsedVoiceList().firstOfPkg[normPkg]
            if (stored != null) {
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " *" + stored.raw }
                // The languages set up on this engine, in list order, from the
                // language index (owner, 2026-11-20): this walked every language
                // with a lock per entry to find them.
                for (entry in LangStore.entriesOnEngine(normPkg)) {
                    EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "  -" + entry.enginePkg + " " + entry.localeTag + " " + entry.variant }
                    if (!localeMatches(locale, parseVoiceNameAsLocale(entry.localeTag)) || entry.variant.isEmpty()) continue
                    effectiveVariant = entry.variant
                    break
                }
            }
        }
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " Variant " + effectiveVariant }
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " Locale " + locale }
        if ((effectiveVariant == "*Default" || effectiveVariant.isEmpty()) && (wrapper.namedBy == 2 || !localeMatches(locale, engineLocale))) {
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " *1" }
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { locale.toString() + " vs " + engineLocale }
            val setLangResult = wrapper.tts?.setLanguage(locale)
            if (setLangResult != null && setLangResult >= TextToSpeech.LANG_AVAILABLE) { languageLoaded(wrapper, locale, false); wrapper.locale = locale; wrapper.voiceName = locale.variant } else setLanguageFailed(wrapper, locale, setLangResult)
            return
        }
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " *2" }
        if (engineVoice != null) {
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " Engine Variant " + engineName }
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " Engine Locale " + engineLocale }
            if (localeMatches(locale, engineLocale) &&
                (engineName == effectiveVariant || effectiveVariant == "*Default" || effectiveVariant.isEmpty())) {
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " *2.1 Do nothing" }; wrapper.appLoaded = false; return
            }
        }
        // FROM MEMORY, as in loadVoiceImpl (owner, 2026-11-19): the engine's voice
        // list is not asked for; the voice is the scan's own, kept in memory.
        val voiceObj = EngineFinder.knownVoice(wrapper.rawPkg, effectiveVariant)
        if (voiceObj != null) {
            val setVoiceResult = try { wrapper.tts?.setVoice(voiceObj) } catch (_: Exception) { null }
            if (setVoiceResult != null && setVoiceResult >= TextToSpeech.SUCCESS) {
                wrapper.voicePath = "by name"
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "setVoice(" + voiceObj.name + ") = " + setVoiceResult + "; a named voice from the scan" }
                wrapper.currentVoice = voiceObj; wrapper.currentVoiceKnown = true; wrapper.namedBy = 1; wrapper.appLoaded = false
                wrapper.locale = voiceObj.locale; wrapper.voiceName = effectiveVariant; wrapper.localeSet = true; wrapper.loadSucceeded(voiceObj.locale)
                return
            }
            setVoiceFailed(wrapper, voiceObj, setVoiceResult)
        }
        if (wrapper.namedBy == 2 || !localeMatches(locale, engineLocale)) {
            val setLangResult = wrapper.tts?.setLanguage(locale)
            if (setLangResult != null && setLangResult >= TextToSpeech.LANG_AVAILABLE) { languageLoaded(wrapper, locale, false); wrapper.locale = locale; wrapper.voiceName = locale.variant; EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "setLanguage(" + locale + ") = " + setLangResult } } else setLanguageFailed(wrapper, locale, setLangResult)
        }
    }

    // ==========================================================================
    //  ENGINE INIT, RESTORE AND KEEP-ALIVE
    // ==========================================================================
    private fun initAllEngines() {
        synchronized(this) {
            for (wrapper in enginePool) {
                try {
                    wrapper.stop()
                    wrapper.release()
                } catch (_: Exception) {}
            }
            enginePool.clear(); initializingIndex = 0
            // THE FIRST ENGINE'S CONSTRUCTOR IS GUARDED NOW (2026-09-10), and it
            // was the last bare one in the app. restoreEngine's own comment even
            // claimed "initAllEngines already guards the identical call" -- it
            // did not: only EngineInitListener's walk over engines 2..N was
            // wrapped, and engine ONE was constructed bare, right here.
            //
            // A TextToSpeech constructor does real work: it reads
            // Settings.Secure, resolves the engine and calls bindService, so it
            // throws when that engine is mid-update -- exactly what a Play Store
            // update of a TTS engine produces, because the package is briefly
            // unresolvable. And this runs from the SERVICE's onCreate, which
            // does not wrap it either, so the throw killed onCreate: the TTS
            // service dead at startup, the phone with no voice at all, and
            // START_STICKY restarting it straight back into the same state.
            //
            // The recovery is not invented -- it is byte for byte the loop
            // EngineInitListener already uses for every OTHER engine: log, step
            // initializingIndex, try the next one. On the happy path this is
            // what the old code did, statement for statement. A wrapper left in
            // the pool at state 0 is inert: loadVoice* only ever matches
            // state == 2 and onEngineProcessBack only acts on state == -1, which
            // is already true of the listener's failure path.
            walkList = ArrayList(engineList)
            startNextInitEngine()
        }
    }
    // One step of the walk: construct the client for walkList[initializingIndex],
    // skipping (at state -1) any engine whose constructor throws.
    //
    // state = -1, NOT the 0 it was left at (2026-09-16). See the
    // note above: a state-0 wrapper is inert, but it is also
    // INVISIBLE TO EVERY RECOVERY PATH -- onEngineProcessBack acts
    // only on -1, and initAllEngines runs once from onCreate. So a
    // constructor that threw because the engine was mid-update left
    // that engine dead for the life of the process even after it
    // came back. -1 is what "this wrapper has no usable client"
    // already means, and it is what the listener's own failure path
    // writes; 0 now means only "the walk has not reached it yet",
    // which is what keeps onEngineProcessBack's -1 test correct.
    //
    // AND EVERY STEP HAS A 30 s WATCHDOG NOW (2026-09-23, owner: "aur bhi TTS
    // honge, aise to nahin jaane chahie"). Engine N+1 is constructed ONLY inside
    // engine N's onInit, and AOSP's initTts dispatches nothing when the bind
    // succeeds but the engine process never comes up -- the case already written
    // up in restoreEngine. So one engine that never answered left EVERY engine
    // after it at state 0 for the life of the process: all their languages
    // silent, and nothing able to recover them, because onEngineProcessBack acts
    // only on -1. The watchdog is restoreEngine's own, same number, same
    // mechanism: shutdown() on the abandoned client prevents the late callback,
    // and the one-shot flag discards one already queued. That engine goes to -1,
    // where the reconnect and the speak-time recovery can still bring it back,
    // and the walk moves on. Nothing new waits on the healthy path.
    // EVERY ENGINE STARTS AT ONCE NOW (2026-09-23, owner: "phone restart ke bad
    // ... jaldi bolata nahin hai ... aur bhi TTS ko default rakhta hun to lock
    // kholte hi turant bolane lag jata hai"). The walk used to construct engine
    // N+1 only inside engine N's onInit, so the engine a language needs waited
    // for every engine ahead of it in engine_N order to finish its own cold
    // start -- Google TTS alone can take seconds after a reboot. Each client
    // already owns its cell, its index, its one-shot flag and its 30 s watchdog
    // (see EngineInitListener), so nothing they share needs the order; the pool
    // is filled up front, so no index moves while inits land. initializingIndex
    // now COUNTS finished inits, which keeps its one meaning for its readers
    // (walkPending, recoverEngineNotReady): "the startup walk is still running"
    // while it is below walkList.size. All of it runs on the main looper.
    private fun startNextInitEngine() {
        val count = walkList.size
        for (myIndex in 0 until count) enginePool.add(EngineWrapper(walkList[myIndex]))
        // TWO WAVES (owner, 2026-10-01: "process over kar raha ho ... latency").
        // Every installed engine used to be bound and built at once at a cold
        // start, the ones no language uses included, so the first utterance
        // waited behind that crowd. The engines a language is set up on start
        // now; the rest start the moment the last of those has answered (its
        // init, its failure or its 30 s watchdog -- initFinished counts them).
        // An EVENT, not a clock. No language maps to a second-wave engine, so
        // nothing waits for one; until it starts it is state 0, which only
        // awaitEngineStarting reads, and only for a language's own engine.
        // EVERY ENGINE IS HELD AGAIN (owner, 2026-12-10: "binding wala jo hai vah
        // sahi tarike se nahin hua hai ... application update ke bad Google TTS kam
        // kar raha tha but ab ... fir se gadbadi"). Build 1042 held only the
        // engines a language used and left the rest unbound (no client, no
        // keep-alive, no start), with BIND_INCLUDE_CAPABILITIES and the binding's
        // callbacks on their own thread. Google then went silent after an update
        // of Easy Voice again -- in the two updates whose OLD process ran that
        // code (1042 -> 1043 -> 1044): what decides whether an engine's service
        // survives the update is what the dying process held. The engines it no
        // longer held include other TTS apps that bind Google themselves (a
        // router such as AutoTTS), which our process used to keep up AND started
        // (keepEngineStarted), so their own bindings outlived our death. All
        // three pieces are undone: every engine is bound and started as through
        // build 1041. docs/INVARIANTS.md #52.
        val first = firstWaveOf(walkList, usedEnginePkgs())
        secondWave = (0 until count).filter { it !in first }
        firstWaveSize = first.size
        for (myIndex in first) startEngineClient(myIndex)
        if (count == 0) {
            // No engine to hold: the scan is asked for, the reader is NOT called
            // back (recallWhenEveryEngineIsHeld). A reader told to come back with
            // nothing of ours behind it is the teardown that silences the engine
            // it leaves -- the same rule, at the one branch that had no engine to
            // point at. startupScan's result can fill the pool later, and the
            // walk's end recalls then.
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "All tts engines have been initialized. (2)" }
            startupScan()
        }
    }
    // Indices of walk to start first: every engine a language is set up on,
    // in walk order. None of them installed -> all of them, the old behaviour.
    private fun firstWaveOf(walk: List<String>, used: Set<String>): List<Int> {
        val first = ArrayList<Int>()
        for (index in walk.indices) if (normPkg(walk[index]) in used) first.add(index)
        if (first.isEmpty()) for (index in walk.indices) first.add(index)
        return first
    }
    // Normalised packages of the engines the language list routes to, plus the
    // built-in engine in Google mode, plus the device language's engine (walk
    // position 0, which buildEngineList puts first).
    private fun usedEnginePkgs(): Set<String> {
        val used = HashSet<String>()
        try {
            synchronized(LangStore.languages) {
                for (index in 0 until LangStore.languages.size) {
                    val entry = LangStore.languages[index]
                    if (entry.disabled || entry.enginePkg.isEmpty() || entry.enginePkg.equals("disable", true)) continue
                    used.add(normPkg(entry.enginePkg))
                }
            }
            if (modeInt == 3 && EngineFinder.builtInEngine.isNotEmpty()) used.add(normPkg(EngineFinder.builtInEngine))
            if (perAppVoiceFlag) for (setup in perAppSetups.values) for (voice in setup.langs)
                if (voice.configured()) used.add(normPkg(voice.enginePkg))
            if (walkList.isNotEmpty()) used.add(normPkg(walkList[0]))
        } catch (_: Throwable) { used.clear() }
        return used
    }
    @Volatile private var secondWave: List<Int> = emptyList()
    @Volatile private var firstWaveSize = 0
    // CLIENTS WHOSE INIT HAS NOT ARRIVED (2026-11-21). Built by the startup walk
    // and by a restore, held by their cell until their init hands them to a
    // wrapper. onDestroy shut down only what the wrappers hold, so a client
    // still connecting then was never released, and its late init -- on a dead
    // service -- put it into the pool and started the walk's second wave: new
    // clients and keep-alive bindings after onDestroy, none of them ever
    // released. Main looper only.
    private val pendingClients = HashSet<TextToSpeech>()
    private fun startEngineClient(myIndex: Int) {
        if (destroyed) return
        val enginePkg = walkList[myIndex]
        val cell = arrayOfNulls<TextToSpeech>(1)
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        try {
            cell[0] = TextToSpeech(applicationContext, EngineInitListener(cell, myIndex, done), enginePkg)
            // An ERROR dispatched inside the constructor has already been handled.
            if (!done.get()) cell[0]?.let { pendingClients.add(it) }
            mainHandler.postDelayed({
                if (!done.compareAndSet(false, true)) return@postDelayed
                cell[0]?.let { pendingClients.remove(it) }
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "init never arrived for " + enginePkg + " -- marking it not ready")
                try { cell[0]?.shutdown() } catch (_: Throwable) {}
                if (myIndex < enginePool.size) { enginePool[myIndex].tts = null; enginePool[myIndex].forgetClientState(); enginePool[myIndex].state = -1; afterStartupFailure(enginePool[myIndex], "its first start never answered") }
                initFinished()
            }, 30000L)
        } catch (_: Exception) {
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Error when initializing " + enginePkg }
            if (done.compareAndSet(false, true)) {
                if (myIndex < enginePool.size) enginePool[myIndex].state = -1
                if (myIndex < enginePool.size) afterStartupFailure(enginePool[myIndex], "its client could not be built")
                initFinished()
            }
        }
    }
    private fun liveClient(rawPkg: String): TextToSpeech? {
        if (destroyed) return null
        val norm = normPkg(rawPkg)
        for (wrapper in enginePool) {
            if (wrapper.pkg != norm) continue
            val client = wrapper.tts ?: return null
            if (wrapper.state != 2 || wrapper.restoring) return null
            if (!isSameEnginePkg(EngineFinder.boundEngineOf(client, wrapper.rawPkg), wrapper.rawPkg)) return null
            return client
        }
        return null
    }
    // One line per engine of the pool, for logStateNow: its state, and the
    // language it refused with the engine's own answers at the time.
    private fun logEngines() {
        for (wrapper in enginePool.toList()) {
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) {
                val state = when (wrapper.state) { 2 -> "ready"; 1 -> "restoring"; 0 -> "starting"; else -> "not ready" }
                "engine " + wrapper.rawPkg + ": " + state +
                    (if (wrapper.restoring) ", a restore is running" else "") +
                    (wrapper.refusedLocale?.let { refused -> ", refused " + refused + (wrapper.refusedWhy?.let { why -> " (" + why + ")" } ?: "") } ?: "")
            }
        }
    }
    private fun afterStartupFailure(wrapper: EngineWrapper, why: String) {
        try {
            if (destroyed) return
            restoreEngine(wrapper.pkg, why)
        } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "afterStartupFailure: " + ex.toString()) }
    }
    private fun initFinished() {
        // A destroyed service starts nothing: not the second wave, not the scan.
        if (destroyed) return
        engineSettled()
        initializingIndex++
        if (initializingIndex == firstWaveSize && secondWave.isNotEmpty()) {
            val rest = secondWave
            secondWave = emptyList()
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "first engines answered -- starting the other " + rest.size }
            for (myIndex in rest) startEngineClient(myIndex)
        }
        if (initializingIndex == walkList.size) {
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "All tts engines have been initialized. (2)" }
            startupScan()
            // THE WALK'S END REPORTS THE REASON, NOT THE MOMENT (2026-12-23). After an
            // update the pending why is "Easy Voice was updated", so the INFO line a field
            // log carries names the update. Cleared as it is used: this walk's end has no
            // business reporting a start that belongs to an earlier one.
            val recallWhy = pendingRecallWhy ?: "its engines are ready"
            pendingRecallWhy = null
            recallScreenReader(this, recallWhy)
        }
    }

    // ==========================================================================
    //  THE SERVICE STARTS NO SCAN OF ITS OWN ANY MORE (owner, 2026-11-19:
    //  "sirf ek hi jagah per scanning honi chahie vah bhi Ram Ke Andar")
    //
    //  The scan runs in the background from its start in 2026-09-24 ("jaise hi
    //  RAM clear ho jaaye to automatically scanning shuru ho jaani chahie"), and
    //  the service's start is still one of the events that asks for it: the
    //  process starting is the first change EngineFinder counts, and the end of
    //  the startup walk (every engine then has a ready client of ours, which the
    //  scan reads instead of binding every engine again) asks EngineFinder's
    //  scanIfOwed. So does Easy Voice being chosen in the system's TTS settings
    //  (easyVoiceChosen). An engine's package changing is counted by EngineFinder's
    //  own receiver, which lives as long as the process. Deciding whether a scan
    //  runs, when, and when its result is applied is EngineFinder's alone; the
    //  service only adds to its pool the engines a finished scan found
    //  (onScanFinished). The scan itself restores nothing (owner, 2026-11-19):
    //  restores come from events, and from Easy Voice being chosen.
    //
    //  WHAT IT CANNOT DO, stated: if the phone's maker does not let Easy Voice start
    //  by itself (Auto-start on Xiaomi, Oppo, Realme, Vivo, Huawei and others),
    //  the system never starts the service after a restart or a RAM clear, and
    //  nothing inside the app can run until the app or a screen reader starts it.
    // ==========================================================================
    private fun startupScan() {
        EngineFinder.scanIfOwed(applicationContext, "the service's engines are ready")
        // Firebase never starts with the process (the manifest removes its start-up
        // provider); here, once the engines are ready, on its own background thread.
        Announcements.refresh(applicationContext, "the service is ready")
    }
    private fun onScanFinished() {
        onMainThread {
            if (destroyed) return@onMainThread
            try {
                if (initializingIndex >= walkList.size) {
                    for (rawPkg in ArrayList(engineList)) {
                        if (rawPkg == packageName || EngineFinder.isSelfEngine(rawPkg) || wrapperFor(rawPkg) != null) continue
                        // NO RESTORE THROUGH THE SYSTEM HERE (owner, 2026-11-19:
                        // "system se jo ... scanning ke time per vah Nahin Rakhna
                        // hai"). The keep-alive binding starts the engine's
                        // process, and its onServiceConnected (the process is
                        // back) restores it, as for any engine; Easy Voice being
                        // chosen in the settings, and a language that needs it,
                        // do too.
                        EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Scan found " + rawPkg + ", which the engine pool did not have -- adding it; its binding starts it")
                        val added = EngineWrapper(rawPkg)
                        added.state = -1
                        enginePool.add(added)
                    }
                    // THE POOL CHANGED, SO THE BINDINGS FOLLOW IT - one decision, after the loop, instead of
                    // one bind per engine it happened to add.
                    //
                    // AND IT FOLLOWS THE SCAN IN THE OTHER DIRECTION TOO (owner, 2026-12-24). The loop above only
                    // ADDS: an engine uninstalled while this process lived kept its wrapper for the rest of the
                    // process, client and all, so a language still configured on it asked a package that is not
                    // there on every utterance -- setLanguage -2, a restore, a bind that cannot connect, the 30 s
                    // watchdog -- until the process died. The scan already knows which engines are gone: it drops
                    // them from lastScanEngines and moves their languages to another engine (repointUninstalled),
                    // and persistEngines has just replaced engineList with what it kept. So the pool is told the
                    // same thing, once, when that result is applied.
                    //
                    // MARKED, NOT REMOVED. engineIndex and walkList are indexes into this list, and dropping an
                    // entry would move every engine after it; `notInstalled` is the flag restoreEngine already
                    // refuses on, and rearmRestore clears it the moment an event says the engine is back (an
                    // install, a package change, Easy Voice being chosen).
                    //
                    // AND ONLY ON A LIST THAT NAMED SOMETHING: an applied scan that lists no engine at all is the
                    // floor's own last word (see publishScan), and reading it as "every engine is gone" would
                    // release the whole pool.
                    if (EngineFinder.lastScanEngines.isNotEmpty()) {
                        val kept = HashSet(EngineFinder.lastScanEngines)
                        for (wrapper in ArrayList(enginePool)) {
                            if (wrapper.rawPkg == packageName || EngineFinder.isSelfEngine(wrapper.rawPkg)) continue
                            if (InAppVoices.isInApp(wrapper.rawPkg)) continue
                            if (wrapper.rawPkg in kept) {
                                // Listed again: whatever made it "not installed" is over. Nothing is restored
                                // here -- a language that needs it asks, and an install event re-arms it.
                                if (wrapper.notInstalled) {
                                    wrapper.notInstalled = false
                                    EasyVoiceLogger.error(EasyVoiceLogger.TAG, wrapper.rawPkg + " is in the scan again --" +
                                        " the engine is installed, so it may be asked for a client again")
                                }
                                continue
                            }
                            if (wrapper.notInstalled) continue
                            // AND ONLY WHEN THE PACKAGE MANAGER AGREES (2026-12-24): a scan can leave an engine out
                            // for a moment (mid-update it is briefly not a TTS service, and publishScan already
                            // adds those back), and taking a live engine's client away on the strength of one
                            // omission is how a language goes silent for no reason. The scan says which engines it
                            // kept; the package manager says whether the package is really gone.
                            // KNOWN GONE, not "not installed" (2026-12-24): with UNKNOWN read as
                            // absent, one unreadable answer would take a live engine's client away.
                            if (!EngineFinder.isKnownAbsent(this@EasyVoiceTtsService, wrapper.rawPkg)) continue
                            wrapper.notInstalled = true
                            try { wrapper.stop() } catch (_: Throwable) {}
                            try { wrapper.shutdown() } catch (_: Throwable) {}
                            wrapper.tts = null; wrapper.forgetClientState(); wrapper.state = -1
                            EasyVoiceLogger.error(EasyVoiceLogger.TAG, wrapper.rawPkg + " is not in the scan any more --" +
                                " the engine is gone, so its client is released and it is not asked again until an" +
                                " install says it is back")
                        }
                    }
                }
            } catch (ex: Throwable) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "onScanFinished: " + ex.toString())
            }
        }
    }

    // ==========================================================================
    //  EASY VOICE CHOSEN IN THE SYSTEM'S TTS SETTINGS MAKES EVERY ENGINE READY
    //  (owner, 2026-11-19: "system ka jo Text tu speech output Mein jakar Ham Jab
    //  yah iji voice ko chalu karte hain use time per hi yah sari prakriya Ho
    //  Jaani chahie")
    //
    //  Read in AOSP's Settings, main, not assumed. TtsEnginePreferenceFragment:
    //  picking an engine runs updateDefaultEngine(), which builds
    //  `new TextToSpeech(mContext, mUpdateListener, engine)` -- that binds this
    //  service, so this process is running -- and only on that client's SUCCESS
    //  does onUpdateEngine() write Settings.Secure.TTS_DEFAULT_SYNTH. And
    //  SettingsProvider notifies observers only when a value really changes
    //  (SettingsState.Setting.update: "Is something gonna change?" -> false, no
    //  notify). So TTS_DEFAULT_SYNTH turning INTO this package is exactly "the
    //  user has just chosen Easy Voice", and it reaches this observer while
    //  Settings' own client still holds the service. No clock.
    //
    //  At that moment everything is made ready: every engine's restore is handed
    //  back, every engine without a client is restored through the system at
    //  once, and the engines are scanned again. When the choice itself started
    //  this process, the startup walk is building every engine's client and
    //  startupScan runs when it ends, so the scan waits for that instead of
    //  competing with it (the change is counted first, so that scan covers it).
    //
    //  A notifyChange that leaves the value as it was -- recallScreenReader's own,
    //  or Settings writing the same engine again -- is not a choice and does
    //  nothing. Choosing another engine does nothing either.
    // ==========================================================================
    @Volatile private var defaultEngineSeen: String? = null
    @Volatile private var defaultEngineWatched = false
    private val defaultEngineObserver = object : android.database.ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            try { onDefaultEngineChanged() } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "preferred engine observer: " + ex.toString()) }
        }
    }
    private fun readDefaultEngine(): String? = try {
        android.provider.Settings.Secure.getString(contentResolver, android.provider.Settings.Secure.TTS_DEFAULT_SYNTH)
    } catch (_: Throwable) { null }
    private fun watchDefaultEngine() {
        defaultEngineSeen = readDefaultEngine()
        contentResolver.registerContentObserver(
            android.provider.Settings.Secure.getUriFor(android.provider.Settings.Secure.TTS_DEFAULT_SYNTH), false, defaultEngineObserver)
        defaultEngineWatched = true
    }
    private fun onDefaultEngineChanged() {
        if (destroyed) return
        val now = readDefaultEngine()
        val was = defaultEngineSeen
        defaultEngineSeen = now
        if (now != packageName || was == packageName) return
        easyVoiceChosen()
    }
    private fun easyVoiceChosen() {
        val why = "Easy Voice was chosen in the system's TTS settings"
        EasyVoiceLogger.error(EasyVoiceLogger.TAG, why + " -- making every engine ready")
        // rearmRestore hands each engine's restore back, restores one without a
        // client (-1) now, and marks one being restored (1) for one more try if
        // that restore fails. An engine whose first start is still running (0)
        // or that is ready (2) is left as it is.
        for (wrapper in ArrayList(enginePool)) rearmRestore(wrapper, why, viaSystem = true)
        // Numbered first, so the scan that runs covers it: now, or -- when the
        // choice itself started this process -- when the startup walk ends.
        EngineFinder.changeSeq.incrementAndGet()
        EngineFinder.scanIfOwed(applicationContext, why)
    }
    // onInit IS NOT ALWAYS ON THE MAIN THREAD, and both listeners below assume
    // it is (2026-09-23, read from AOSP main). The public
    // TextToSpeech(Context, OnInitListener, String) constructor passes
    // isSystem = TRUE, so every client connects through SystemConnection: the
    // system's TextToSpeechManagerService binds the engine for us and answers
    // over ITextToSpeechSessionCallback. A SUCCESS still arrives on the main
    // thread (SetupConnectionAsyncTask.onPostExecute), but
    //
    //     public void onError(String errorInfo) { ... dispatchOnInit(ERROR); }
    //
    // runs on the BINDER thread that callback lands on, and dispatchOnInit calls
    // the listener inline when there is no executor. So an engine that could not
    // be bound -- mid-update, frozen, missing -- ran these listeners on a binder
    // thread, where they grow enginePool (a plain ArrayList the main thread also
    // walks), step initializingIndex, and construct the NEXT engine's client
    // while the main thread may be doing the same. Everything they touch is
    // main-thread state, so they are moved onto it. On the main thread already,
    // nothing changes: the body runs inline exactly as before.
    private fun onMainThread(block: () -> Unit) {
        if (android.os.Looper.getMainLooper().isCurrentThread) block() else mainHandler.post { block() }
    }
    // EACH INIT OWNS ITS CLIENT, and the shared field it replaces was a real
    // cross-engine bug (2026-09-09). `initializingTts` was ONE field written by
    // the pool walk here AND by restoreEngine, and read back by both listeners
    // in their onInit -- with no mutual exclusion between them, because
    // initAllEngines and restoreEngine each take `this` while the listeners do
    // not. Both run on the main thread, so they interleave at message
    // boundaries, which is exactly where this lands:
    //
    //   pool walk constructs TextToSpeech(engine3) and returns to the looper
    //   engine5 dies -> onServiceDisconnected -> restoreEngine overwrites the field
    //   engine3's onInit arrives and does enginePool[3].tts = <engine5's client>
    //
    // Engine 3's wrapper then holds a client bound to engine 5, so every
    // utterance routed to engine 3 is spoken by engine 5 -- wrong voice, wrong
    // language -- and once the restore lands too, two wrappers share one client
    // and each one's setLanguage/setVoice clobbers the other's.
    //
    // The holder array is the same shape the engine scan uses, and for the same
    // AOSP reason: onInit can fire INLINE on the constructing thread, but only
    // ever with ERROR (TextToSpeech.java 871, 877, 907, 2385, 2476 -- the only
    // dispatch that can carry SUCCESS is inside SetupConnectionAsyncTask.
    // onPostExecute, which is always asynchronous). So on SUCCESS the
    // constructor has long returned and cell[0] is set; on the inline ERROR path
    // cell[0] is still null, and storing null there is strictly better than
    // storing some other engine's client on a wrapper we are marking dead.
    inner class EngineInitListener(
        private val cell: Array<TextToSpeech?>,
        private val myIndex: Int,
        private val done: java.util.concurrent.atomic.AtomicBoolean
    ) : TextToSpeech.OnInitListener {
        // Guarded 2026-09-11 for the same two reasons as RestoreInitListener: this
        // is the main looper, so an escape is a process death, and it is also the
        // only thing that advances the pool walk -- every engine after the one that
        // threw would never be initialised, and every language on those engines
        // would answer "TTS is not ready" for the life of the process.
        override fun onInit(status: Int) { onMainThread { handleInit(status) } }
        private fun handleInit(status: Int) {
            // One shot: an onInit that lands after the watchdog gave up on this
            // engine belongs to a step the walk has already left.
            if (!done.compareAndSet(false, true)) {
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Init arrived after the walk moved on; discarding that client" }
                try { cell[0]?.shutdown() } catch (_: Throwable) {}
                return
            }
            cell[0]?.let { pendingClients.remove(it) }
            // A service destroyed meanwhile releases the client and touches no
            // wrapper, as RestoreInitListener does.
            if (destroyed) { try { cell[0]?.shutdown() } catch (_: Throwable) {}; return }
            var finished = false
            try {
            val initializingTts = cell[0]
            if (myIndex >= walkList.size || myIndex >= enginePool.size) { initFinished(); return }
            val wrapper = enginePool[myIndex]
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Init " + wrapper.pkg }
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "res " + status }
            val wantedPkg = walkList[myIndex]
            val boundPkg = if (status == TextToSpeech.SUCCESS) EngineFinder.boundEngineOf(initializingTts, wantedPkg) else wantedPkg
            if (status == TextToSpeech.SUCCESS && !isSameEnginePkg(boundPkg, wantedPkg)) {
                // AOSP HANDED US SOMEBODY ELSE'S ENGINE AND CALLED IT SUCCESS.
                // See EngineFinder.boundEngineOf for the two AOSP lines that make
                // this reachable; what it costs is in the note above onInit.
                EasyVoiceLogger.error(EasyVoiceLogger.TAG,
                    "asked for " + wantedPkg + " and got a client bound to " + boundPkg + " -- refusing it")
                try { initializingTts?.shutdown() } catch (_: Throwable) {}
                wrapper.tts = null; wrapper.forgetClientState(); wrapper.state = -1
                afterStartupFailure(wrapper, "its first start came back bound to " + boundPkg)
            } else if (status == TextToSpeech.SUCCESS) {
                if (forceAccessibilityFlag) { try { initializingTts?.setAudioAttributes(accessibilitySpeech); wrapper.audioAttrSet = true } catch (ex: Exception) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, ex.toString()) } }
                wrapper.tts = initializingTts; wrapper.forgetClientState(); wrapper.state = 2
            } else {
                wrapper.tts = initializingTts; wrapper.forgetClientState(); wrapper.state = -1
                afterStartupFailure(wrapper, "its first start answered " + status)
            }
            finished = true
            initFinished()
            } catch (ex: Throwable) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Engine init failed: " + ex.toString())
                // The walk must still end, or walkPending stays true for the life
                // of the process and the startup scan never runs.
                if (!finished) { finished = true; try { initFinished() } catch (_: Throwable) {} }
            }
        }
    }
    // ==========================================================================
    //  RESTORE: ONE PER EPISODE, EVERY ENGINE ON ITS OWN, AND ONLY ON AN EVENT
    //  (owner, 2026-09-23: "restore wala baar-baar try mat karaya karo, is vajah
    //  se hi problem ho rahi hai ... ek bar mein sab restore ho jaaye").
    // ==========================================================================
    //
    // WHAT A RESTORE IS FOR, read from AOSP rather than assumed. Every client
    // connects through the system's TextToSpeechManagerService, whose session
    // connection does, when the engine's process dies:
    //
    //     if (!connected) { runSessionCallbackMethod(mCallback::onDisconnected);
    //                       ...; mCallback = null; }
    //
    // so the client's Connection loses mService AND mServiceConnection, and
    // nothing ever reconnects it -- the manager has dropped the callback. A
    // client whose engine died is dead for good, and building a new one is the
    // only cure. That is what a restore is. It cures NOTHING else: a live engine
    // that says no (no voice data, still loading its voices) is kept, never
    // restored -- setLanguageFailed / setVoiceFailed decide that first.
    //
    // WHAT WAS WRONG WITH THE OLD ONE. AutoTTS's shape, carried over: one global
    // slot (restoringIndex), so a second engine could not be restored while the
    // first was in flight; ten tries per engine, refilled every time the engine
    // said anything (onStart) or reconnected; and called from every failure
    // path, so a language on a broken engine tore that engine down again on
    // every utterance until the ten ran out -- each teardown a new session
    // through the system's TTS manager, each cutting off whatever else the
    // engine was saying. And on a process death it restored TWICE: once from
    // onServiceDisconnected, while the process was still down and the new bind
    // could only wait for the system's own restart (a bind to a service pending
    // restart does nothing, ActiveServices.bringUpServiceLocked), and again from
    // onServiceConnected when it came back.
    //
    // WHAT IT IS NOW:
    //   * per engine: `restoring` instead of the global slot, so every engine
    //     that needs one restores at the same time, and one engine's slow bind
    //     never holds another's back;
    //   * NO BUDGET (owner, 2026-12-23: "the client should restore again, meaning refresh again. That is how it
    //     should work."). A restore used to be spent once per episode and handed back only by an event; an engine
    //     that stayed alive and wedged never produced one, so the client stayed stale until its process was
    //     killed. Every event below still refreshes, and a refusal that names a stale client refreshes too.
    //     What is coalesced, not counted, is a second refresh while one is in flight (restoring, restoreWanted).
    //         Easy Voice was chosen in the system's TTS settings (easyVoiceChosen)
    //   * a known-dead process is waited for: `processGone` is set by the
    //     keep-alive binding's death callbacks, and the restore runs from
    //     onServiceConnected instead of racing the system's restart;
    //   * state 1 while in flight, so no loader picks the wrapper (they all
    //     match state 2) and recovery does not start a second one (it acts on
    //     -1 only).
    // No cap, no counter and no clock on the speaking path: nothing can loop,
    // because nothing but an event can hand the restore back.
    //
    // It runs on the main looper, like every callback that ends it: the flags
    // are then only ever touched on one thread, and a caller on the synthesis
    // or binder thread never builds a TextToSpeech inside onLoadLanguage.
    // THROUGH THE SYSTEM, NOT AFTER OUR OWN BINDING (owner, 2026-11-11: "Google
    // TTS ... update ... scan Karke restore bhi nahin kar raha hai ... ram ko
    // clear Karke ... fir Chalna shuru ho jata hai"). Every client we build goes
    // through the system's TTS manager (TextToSpeech's public constructor:
    // isSystem = true; TextToSpeechManagerPerUserService binds the engine), and
    // system_server starts the engine's process itself. Our keep-alive binding
    // is an app's own bind, and two things can keep it from ever seeing the
    // process come back, read in AOSP main (ActiveServices):
    //   * a bind made while the package is FROZEN for its install is parked in
    //     mPendingBringups (deferServiceBringupIfFrozenLocked) and is brought up
    //     only by a PACKAGE_CHANGED for that package
    //     (BroadcastController -> schedulePendingServiceStartLocked), or dropped
    //     when the record is brought down;
    //   * a phone maker's auto-start control may refuse one app starting another
    //     app's process, and our bind is such a start; the system's is not.
    // Before this, a restore waited for that binding (processGone /
    // engineProcessUp) and refused otherwise -- also when the engine's package
    // had just been replaced and when the settings scan had just read the engine
    // through a fresh client. Nothing else could start the engine (the reader
    // speaks to us, not to it), so its languages stayed silent until this
    // process died. `viaSystem`: an event says the engine can be reached (its
    // package was installed, replaced or changed; the scan read it), so the
    // restore is made now and the system brings the engine up. `quiet`: the
    // wrapper stays at -1 while the restore is in flight, so no utterance waits
    // for a restore whose engine may still be mid-install (awaitEngineStarting
    // waits on 0 and 1 only).
    private fun restoreEngine(pkg: String, why: String, viaSystem: Boolean = false, quiet: Boolean = false) {
        onMainThread { restoreEngineMain(pkg, why, viaSystem, quiet) }
    }
    private fun wrapperFor(rawPkg: String): EngineWrapper? {
        val norm = normPkg(rawPkg)
        for (wrapper in enginePool) { if (wrapper.pkg.equals(norm, ignoreCase = true)) return wrapper }
        return null
    }
    // Set in onDestroy: no restore starts after it, and one still in flight
    // releases its client instead of handing it to a dead service.
    @Volatile private var destroyed = false
    private fun restoreEngineMain(pkg: String, why: String, viaSystem: Boolean = false, quiet: Boolean = false) {
        if (destroyed) return
        // A NEW CLIENT IS NOT THE RELEASED CLIENT (2026-12-24, his 1216 log). The release drops our client, the
        // started service and our binding so the system can build the engine fresh - and then SOMETHING HAS TO ASK.
        // AOSP builds an engine for a TextToSpeech constructor and for nothing else, so refusing the rebuild left
        // his phone with a released engine, no replacement, and Hindi silent: "not ready" at startup, three
        // refusals, zero constructions. His 1215 loop (sixteen restores, zero sounds) was a rebuild over a release
        // that never happened - the release is performed now, so the rebuild that follows it is the other half of
        // the cure, not the defeat of it. See releasedEngineRefusesRebuild for what may still refuse, and why.
        val released = releasedInstance.containsKey(pkg)
        if (releasedEngineRefusesRebuild(pkg)) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "restoreTts " + pkg + " (" + why + "): NOT restored -- a client" +
                " has already been built on the engine instance the release let go of and that engine has ANSWERED" +
                " since (it listed voices, or setLanguage returned SUCCESS): asking again would only cycle a" +
                " connection that works")
            return
        }
        if (released) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "restoreTts " + pkg + " (" + why + "): the release let go of this" +
                " engine instance and nothing has been built on it since -- a NEW client is constructed, which is the" +
                " one thing that asks the system to bring the engine up")
        }
        // A RELEASED ENGINE IS ASKED FOR THROUGH THE SYSTEM (see restoreEngine). The two waits below are about our
        // own keep-alive binding, and that is the handle the release just dropped; the constructor's bind is the
        // system's, and it is the one that starts the engine even where a maker's auto-start control refuses ours.
        val via = viaSystem || released
        try {
            // NORMALISED, like every other pool lookup in this file (2026-09-16):
            // the keep-alive callbacks hand over the RAW name out of engineList.
            val wrapper = wrapperFor(pkg)
            if (wrapper == null) { EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "restoreTts " + pkg + ": not in the engine pool" }; return }
            if (wrapper.restoring) { EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "restoreTts " + wrapper.pkg + " (" + why + "): already being restored" }; return }
            // NOT STARTED YET (owner, 2026-10-01). State 0 with no client is an
            // engine whose first start is still pending -- in flight, or in the
            // second wave of startNextInitEngine. A restore here built a second
            // client beside the one being built; the first start's own answer
            // (initFinished, afterStartupFailure) is what follows instead.
            if (wrapper.state == 0 && wrapper.tts == null) { EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "restoreTts " + wrapper.pkg + " (" + why + "): its first start is still pending" }; return }
            // NOT INSTALLED ANY MORE (J-21, 2026-12-23): the watchdog asked the
            // package manager when this engine's init never answered and found it
            // gone. Waiting for it again is what the clock already proved
            // pointless; rearmRestore clears the flag the moment an event says the
            // engine is back.
            if (wrapper.notInstalled) { EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "restoreTts " + wrapper.pkg + " (" + why + "): its package is not installed any more" }; return }
            // NOTHING IS WAITED FOR ANY MORE (2026-12-24). These two branches waited for our keep-alive binding to
            // say the engine's process was up, and that binding is gone. It was also the wrong thing to wait on: the
            // constructor IS the ask - "This will also initialize the associated TextToSpeech engine if it isn't
            // already running" (TextToSpeech.java, AOSP) - so a client built now is what starts the engine, and
            // waiting for a process before asking for it was backwards.
            wrapper.restoring = true
            // A quiet restore leaves the wrapper at -1 (see restoreEngine): no
            // loader picks it either way, and no utterance waits for it.
            wrapper.state = if (quiet) -1 else 1
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "restoreTts " + wrapper.pkg + " (" + why + ")" +
                (if (via) " through the system" else "") + (if (quiet) ", not waited for" else ""))
            // stop() and shutdown() capture the client at call time (see
            // EngineWrapper.stop), so dropping it from the wrapper right after is
            // safe, and nothing can speak into it while the new one binds.
            // THE OLD CONNECTION IS CLOSED BEFORE THE NEW ONE EXISTS (2026-12-24). shutdown() used to be queued on the
            // wrapper's stop thread, so the constructor below could open a second connection to the same engine while
            // the first was still closing - two connections to one engine, one dying, one starting. It is called
            // inline here, on the main thread, exactly as TalkBack does it ("shutdown the old instance, then construct
            // a NEW TextToSpeech"). stop() stays queued: it only silences audio.
            try { wrapper.stop() } catch (_: Exception) {}
            val old = wrapper.tts
            try { old?.shutdown() } catch (_: Exception) {}
            wrapper.tts = null; wrapper.forgetClientState()
            wrapper.voiceName = ""; wrapper.locale = null
            // THE WATCHDOG STAYS, and it is not a clock on the speaking path.
            // AOSP's initTts returns SUCCESS the moment bindService does and
            // dispatches NOTHING; the init callback comes later, from the
            // connection. A bind that succeeds against a process that never
            // starts therefore never calls back, and TextToSpeech has no timeout
            // of its own. EngineFinder's scan uses the same 30 s. shutdown() on
            // the abandoned client is AOSP's own way to prevent the late callback
            // (it disconnects the pending connection), and the one-shot flag is
            // the belt to that brace for a callback already queued.
            val cell = arrayOfNulls<TextToSpeech>(1)
            val done = java.util.concurrent.atomic.AtomicBoolean(false)
            val armedAt = android.os.SystemClock.uptimeMillis()
            // TWO SILENCES, TWO ANSWERS (J-21, 2026-12-23). The clock is the only
            // signal the platform gives for a bind that never connects, but it does
            // not have to be the answer: when it fires, the engine's own package
            // says which silence this was. An engine that is no longer installed
            // cannot be restored by waiting for it, so that is not a timeout -- the
            // wrapper is marked and no later restore tries it until an event says
            // it is back. An engine that is installed and never connected is the
            // engine's own failure, and stays a timeout.
            val watchdog = Runnable {
                if (!done.compareAndSet(false, true)) return@Runnable
                cell[0]?.let { pendingClients.remove(it) }
                // whenUnknown = true: a query that cannot answer is not evidence
                // that the engine is gone, and this must not throw a restore away.
                val installed = EngineFinder.isTtsEngine(applicationContext, wrapper.rawPkg, whenUnknown = true)
                // An event that arrived while this restore was in flight already
                // says the engine is reachable (restoreWanted), and that event is
                // answered below -- so it is not overruled by this query.
                if (!installed && !wrapper.restoreWanted) wrapper.notInstalled = true
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "restore init never arrived for " + wrapper.pkg +
                    " in " + RESTORE_INIT_BOUND_MS + " ms -- " + (if (installed)
                        "the engine is installed and never connected: giving that client up"
                    else "its package is not installed any more: not restoring it again until it is"))
                try { cell[0]?.shutdown() } catch (_: Throwable) {}
                wrapper.tts = null; wrapper.forgetClientState()
                wrapper.state = -1
                wrapper.restoring = false
                engineSettled()
                restoreFailed(wrapper, if (installed) "no answer in " + RESTORE_INIT_BOUND_MS + " ms"
                                          else "its package is not installed any more")
            }
            try {
                cell[0] = TextToSpeech(applicationContext, RestoreInitListener(cell, wrapper, done, watchdog, armedAt), wrapper.rawPkg)
                // THE RELEASE'S ANSWER IS NOW SPENT (see releasedEngineRefusesRebuild): set after the constructor
                // returned, so a constructor that threw leaves the question open rather than answered.
                if (released) wrapper.newClientAfterRelease = true
                if (!done.get()) cell[0]?.let { pendingClients.add(it) }
                mainHandler.postDelayed(watchdog, RESTORE_INIT_BOUND_MS)
            } catch (ex: Throwable) {
                // The constructor reads Settings.Secure, resolves the engine and
                // calls bindService, so it can throw exactly when the engine is
                // mid-update. The wrapper goes to -1, where an event finds it.
                // Throwable, not Exception: an Error escaping here would leave
                // `restoring` set, and this engine could never be restored again.
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Error when restoring " + wrapper.pkg + ": " + ex.message)
                done.set(true)
                wrapper.state = -1
                wrapper.restoring = false
                engineSettled()
                restoreFailed(wrapper, "the client could not be built")
            }
        } catch (ex: Throwable) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "restoreEngine: " + ex.toString())
        }
    }
    // A RESTORE THAT FAILED keeps the episode's one restore spent -- that is the
    // 2026-09-23 rule, and it is what stops a broken engine being torn down and
    // rebuilt on every utterance. Two things decide what happens next, both
    // events rather than clocks:
    //   * an event that gives the restore back arrived while this one was in
    //     flight (restoreWanted): it was not answered, so it is answered now,
    //     once -- before 2026-09-24 it was lost, and with it the engine;
    //   * the engine's process is not up (its keep-alive IBinder is dead or
    //     missing): the failure is the process, not the engine, so it waits for
    //     the binding to report the process back (processGone), which restores.
    // Otherwise the process is up and refused a client: the next event -- the
    // engine speaks, its package changes, a language asks for it, Easy Voice is
    // chosen in the settings -- gives the restore back.
    private fun restoreFailed(wrapper: EngineWrapper, why: String) {
        if (destroyed) return
        if (wrapper.restoreWanted) {
            wrapper.restoreWanted = false
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "restore of " + wrapper.pkg + " failed (" + why + "); an event came in meanwhile -- restoring it again")
            // Every event that sets restoreWanted says the engine is wanted now
            // (its process back, its package installed, Easy Voice chosen), so
            // the repeat goes through the system rather than waiting on our
            // binding.
            restoreEngine(wrapper.pkg, "an event arrived during the last restore", viaSystem = true)
            return
        }
        EasyVoiceLogger.error(EasyVoiceLogger.TAG, "restore of " + wrapper.pkg + " failed (" + why + ") -- the next event" +
            " (its package changes, a language asks for it, Easy Voice is chosen in the settings) gives the restore back")
    }
    // THE ONE WAY AN EVENT GIVES THE RESTORE BACK. While a restore is in flight
    // the event is remembered (restoreFailed answers it) instead of dropped.
    // `viaSystem`: the event says the engine should be started now rather than
    // after our keep-alive binding sees its process -- its package was
    // installed, replaced or changed, or Easy Voice was just chosen in the
    // system's TTS settings (see restoreEngine).
    private fun rearmRestore(wrapper: EngineWrapper, why: String, viaSystem: Boolean = false) {
        wrapper.needRetryUsed = false
        // An event that says the engine can be reached again also unsays "its
        // package is gone" (J-21): an install, a process that came back, Easy
        // Voice being chosen in the settings.
        wrapper.notInstalled = false
        if (wrapper.restoring) { wrapper.restoreWanted = true; return }
        if (wrapper.state == -1) restoreEngine(wrapper.pkg, why, viaSystem)
    }
    // THE ENGINE'S PACKAGE WAS INSTALLED, UPDATED OR CHANGED. An update kills
    // the engine's process and the keep-alive's re-bind in onBindingDied can
    // fail while the package is being replaced -- after which no binding exists
    // to report the return, and the engine used to stay dead until something
    // restored it on speculation. The system's own package broadcast IS that
    // report. Registered at runtime (a manifest receiver cannot get these since
    // API 26), not exported: AOSP delivers a system broadcast to a non-exported
    // receiver anyway -- ActivityManager.checkComponentPermission, "Root, system
    // server get to do everything".
    // AN ENGINE'S PACKAGE CHANGED, OR ITS VOICES WERE INSTALLED. EngineFinder's own
    // receiver -- one for the process -- hands both here (see the statics below), on the
    // main thread. This class registered a second receiver for the same broadcasts until
    // 2026-12-24: one broadcast delivered twice, to do one rearm and one change number.
    private fun handlePackageIntent(intent: android.content.Intent) {
        // THE DOCUMENTED EVENT FOR "THIS ENGINE'S VOICES CHANGED" (owner, 2026-12-23, via main:
        // "for detection too ... remove that too"). A package event says an ENGINE was installed or
        // updated; it says nothing about VOICE DATA being downloaded inside an engine that was already
        // there, which is the common case for a Google voice and the one that changes what getVoices()
        // answers. TextToSpeech.Engine.ACTION_TTS_DATA_INSTALLED is the platform's own broadcast for
        // exactly that, so we stop inferring it from a call that failed.
        if (intent.action == android.speech.tts.TextToSpeech.Engine.ACTION_TTS_DATA_INSTALLED) {
            voiceDataInstalled()
            return
        }
        val changed = intent.data?.schemeSpecificPart ?: return
        // The engine lists are read again by EngineFinder's own receiver (one scan,
        // 2026-11-19); this half makes the pool's engine ready again.
        val replacing = intent.getBooleanExtra(android.content.Intent.EXTRA_REPLACING, false)
        if (intent.action == android.content.Intent.ACTION_PACKAGE_REMOVED) return
        // ONE REBIND PER UPDATE (2026-09-30, "koi chijen double double nahin honi
        // chahie"). An update sends ADDED(replacing) and then REPLACED; both used to
        // unbind and bind the keep-alive and ask for the restore, the second while the
        // first bind was still connecting. The ADDED half is skipped here, as
        // EngineFinder's receiver skips it; REPLACED does the work.
        if (intent.action == android.content.Intent.ACTION_PACKAGE_ADDED && replacing) return
        val wrapper = wrapperFor(changed) ?: return
        EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Package " + changed + ": " + intent.action)
        enginePackageChanged(wrapper, intent.action?.substringAfterLast('_')?.lowercase() ?: "changed")
    }
    // An engine's package was installed, replaced or changed (the install is
    // over: the system sends these after it, AOSP InstallPackageHelper's post-
    // install step). A live keep-alive binding reports the process itself; only
    // a missing or dead one is made again. The restore it gives back goes through
    // the system at once (rearmRestore, viaSystem): before 2026-11-11 it waited
    // for that binding to connect, and a binding that never did -- parked while
    // the package was frozen, or refused by the phone maker -- left the engine
    // silent until this process died.
    // AN ENGINE'S VOICE DATA WAS INSTALLED, SO EVERY CLIENT'S ANSWER MAY HAVE CHANGED (2026-12-23). The
    // broadcast carries no package name - it is sent by the engine's own data-install screen - so this is
    // deliberately every wrapper rather than one: a client that listed no voices now lists some, and a client
    // that refused a language may accept it. The restore budget is handed back rather than spent, and the scan
    // is asked to run again, because the voice list is what the voice rows and the language list are built
    // from. This is the documented event; the watchdog beside the restore stays as the guard for the promise
    // the platform does not always keep (onInit always arriving).
    private fun voiceDataInstalled() {
        EasyVoiceLogger.error(EasyVoiceLogger.TAG, "TTS data installed: every engine's voices may have changed")
        for (wrapper in ArrayList(enginePool)) {
            try { rearmRestore(wrapper, "voice data was installed", viaSystem = true) } catch (_: Throwable) {}
        }
        // ONE WAY IN (2026-12-23). This used to mark the return (rescanWhenBack) AND
        // ask for a scan now, so an event that arrived while a scan was already owed
        // ran one then and another when the main screen came back. The change is
        // numbered and the scan that runs covers it -- now, or when the startup walk
        // ends -- which is easyVoiceChosen's own shape (see its note above).
        try { EngineFinder.voiceDataChanged(this, "an engine's voice data was installed") } catch (_: Throwable) {}
    }
    private fun enginePackageChanged(wrapper: EngineWrapper, what: String) {
        rearmRestore(wrapper, "its package was " + what, viaSystem = true)
    }
    // Its own client and its own wrapper, captured: several restores can be in
    // flight at once, so nothing here may read a shared field to learn which
    // restore it is finishing.
    inner class RestoreInitListener(
        private val cell: Array<TextToSpeech?>,
        private val wrapper: EngineWrapper,
        private val done: java.util.concurrent.atomic.AtomicBoolean,
        private val watchdog: Runnable,
        private val armedAt: Long
    ) : TextToSpeech.OnInitListener {
        // ERROR arrives on a BINDER thread (SystemConnection's onError dispatches
        // inline); everything below is main-thread state.
        override fun onInit(status: Int) { onMainThread { handleInit(status) } }
        private fun handleInit(status: Int) {
            // ONE SHOT. A callback that arrives after the watchdog gave this
            // client up must touch nothing -- it releases its own client.
            if (!done.compareAndSet(false, true)) {
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Restore init arrived after it was given up; discarding that client" }
                try { cell[0]?.shutdown() } catch (_: Throwable) {}
                return
            }
            mainHandler.removeCallbacks(watchdog)
            // HOW LONG A RESTORE'S INIT ACTUALLY TOOK (J-21): the number the bound
            // above should be derived from, logged for every restore so a week of
            // the owner's use can set it instead of the 30 s guess.
            EasyVoiceLogger.error(EasyVoiceLogger.TAG,
                "restore init for " + wrapper.pkg + " answered after " + (android.os.SystemClock.uptimeMillis() - armedAt) + " ms")
            cell[0]?.let { pendingClients.remove(it) }
            if (destroyed) { try { cell[0]?.shutdown() } catch (_: Throwable) {}; wrapper.restoring = false; return }
            var failure: String? = null
            try {
                val initializingTts = cell[0]
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Restore " + wrapper.pkg }
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "res " + status }
                // DELIBERATE DEPARTURE (owner request, 2026-09-03). Audio
                // attributes live in the client's mParams, and this is a brand new
                // client, so whatever the old one carried is gone. AutoTTS never
                // clears k0.h here, which left the force-accessibility switch dead
                // on this engine after a restore made while it was OFF.
                wrapper.audioAttrSet = false
                val restoredPkg = if (status == TextToSpeech.SUCCESS) EngineFinder.boundEngineOf(initializingTts, wrapper.rawPkg) else wrapper.rawPkg
                if (status == TextToSpeech.SUCCESS && !isSameEnginePkg(restoredPkg, wrapper.rawPkg)) {
                    // THE AOSP FALLBACK: the public constructor passes
                    // useFallback = true, so an engine missing at this instant --
                    // exactly when a restore runs -- binds the default engine,
                    // i.e. Easy Voice, and reports SUCCESS. Refused; -1 leaves it
                    // for the next event.
                    EasyVoiceLogger.error(EasyVoiceLogger.TAG,
                        "restore of " + wrapper.pkg + " came back bound to " + restoredPkg + " -- refusing it")
                    try { initializingTts?.shutdown() } catch (_: Throwable) {}
                    wrapper.tts = null; wrapper.forgetClientState()
                    wrapper.state = -1
                    failure = "it came back bound to " + restoredPkg
                } else if (status == TextToSpeech.SUCCESS) {
                    if (forceAccessibilityFlag) { try { initializingTts?.setAudioAttributes(accessibilitySpeech); wrapper.audioAttrSet = true } catch (ex: Exception) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, ex.toString()) } }
                    wrapper.tts = initializingTts; wrapper.forgetClientState()
                    wrapper.state = 2
                    wrapper.voiceName = ""
                    wrapper.locale = null
                    wrapper.restoreWanted = false
                    // Its process is up: the client just connected to it.
                    EasyVoiceLogger.error(EasyVoiceLogger.TAG, wrapper.pkg + " restored")
                } else {
                    try { initializingTts?.shutdown() } catch (_: Throwable) {}
                    wrapper.tts = null; wrapper.forgetClientState()
                    wrapper.state = -1
                    failure = "init answered " + status
                }
            } catch (ex: Throwable) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Restore init failed: " + ex.toString())
                if (wrapper.state == 1) wrapper.state = -1
                failure = "init threw " + ex.javaClass.simpleName
            } finally {
                wrapper.restoring = false
                engineSettled()
            }
            if (failure != null) restoreFailed(wrapper, failure)
        }
    }

    // ==========================================================================
    //  THE TextToSpeechService API SURFACE
    //  onIsLanguageAvailable answers only 0 or -2, which is why two whole branches
    //  of AutoTTS's d0 are unreachable and must not be ported. See AUTOTTS_MAP.
    // ==========================================================================
    override fun onGetLanguage(): Array<String> {
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "onGetLanguage" }
        val iso3 = localeIso3()
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " -" + iso3 }
        return arrayOf(iso3)
    }
    override fun onIsLanguageAvailable(langCode: String?, countryCode: String?, variantName: String?): Int {
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "onIsLanguageAvailable: " + langCode + " " + countryCode + " " + variantName }
        // Our own engine client, driven by loadVoice, is bound back to us -- see
        // calledFromOwnClient. Refusing here is what stops setLanguage before it
        // queues another onLoadVoice, and what hands loadVoice its restore.
        if (calledFromOwnClient("onIsLanguageAvailable")) return TextToSpeech.LANG_NOT_SUPPORTED
        val raw = langCode ?: ""
        val result = if (LangStore.isAvailable(raw)) TextToSpeech.LANG_AVAILABLE else TextToSpeech.LANG_NOT_SUPPORTED
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " -res: " + result }
        return result
    }
    override fun onLoadLanguage(langCode: String?, countryCode: String?, variantName: String?): Int =
        loadLanguage(langCode, countryCode, variantName, false) ?: TextToSpeech.LANG_NOT_SUPPORTED
    // onLoadLanguage's body. Everything it needs comes from ONE lookup in the
    // language index (LangStore.loadPlan, owner 2026-10-06; an index, not a
    // walk, since 2026-11-19): availability, the target voice, and -- for the
    // prefetch (`needEngine`) -- whether the raw code has an engine; null then
    // means "no engine", decided before anything is loaded. Logging on or off,
    // the same path: the log records what the plan says.
    // tools/verify/langstore proves loadPlan.
    //
    // `stale` (owner, 2026-10-06): the prefetch passes "my utterance has ended".
    // It is asked AFTER the monitor is taken, because that is where a stale
    // prefetch used to lose the time: it waited for the lock behind some other
    // load, a swipe ended its utterance meanwhile, and Java monitors are not
    // fair -- it could win the lock over the NEW utterance's own load and then
    // make an engine's whole setLanguage (four binder calls) for a chunk that
    // will never be spoken, while the new utterance waited. Its result was
    // never used either way (loadOrPrefetched belongs to the utterance that
    // started it), so skipping it changes nothing that is heard.
    private fun loadLanguage(langCode: String?, countryCode: String?, variantName: String?, needEngine: Boolean,
                             stale: (() -> Boolean)? = null): Int? {
        awaitEngineStarting(langCode)
        // A CLIENT ASKS THIS BEFORE IT DECIDES TO SPEAK (2026-12-26): answering "not supported" here is how a
        // client is lost before any synthesis happens, so the seed is asked at this entry too - outside the
        // service monitor, and cheap once its marker is written.
        seedLanguagesOnce()
        return synchronized(this) {
            if (stale != null && stale()) return@synchronized null
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "onLoadLanguage: " + langCode + " " + countryCode + " " + variantName }
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "loadLanguage " + langCode + " " + countryCode + " " + variantName }
            val ownClient = calledFromOwnClient("onIsLanguageAvailable")
            val plan = LangStore.loadPlan(langCode ?: "",
                if (langCode.isNullOrEmpty()) "" else iso3OfCode(langCode.lowercase()), modeInt)
            if (needEngine && plan.rawEngine.isEmpty()) return@synchronized null
            // NOTHING KNOWN IS NOT "NOT SUPPORTED" (2026-12-26). An empty language list means the engine scan has
            // not been applied in this process yet - a fresh install whose app has never been opened, which is
            // every new user. Answering "unsupported" from an empty list is a guess, and it is the guess that
            // silenced them: run 51909270746 on API 36 has "Languge is not supported: eng" at 06:35:59.869 and
            // "Scan finished: 70 languages" at 06:36:03.211 - the engine refused a language it was about to have.
            // HERE, AND NOT AT THE CALL SITES: five places ask this question (the mix and multilingual preflights,
            // the multilingual first-load, the none-mode request check, and the framework's own
            // onIsLanguageAvailable through onLoadLanguage), and teaching one of them was the first fix - it left
            // the multilingual branch still refusing. The answer is the same question wherever it is asked, so it
            // is answered once. A language nothing can actually speak still fails later, at speak time, with a
            // reason that is real. Nothing is loaded here either: there is nothing in an empty list to load, and
            // the seed (seedLanguagesOnce, asked here and from reloadLanguagesIfMissing) fills it as soon as the
            // scan is applied.
            if (!ownClient && synchronized(LangStore.languages) { LangStore.languages.isEmpty() })
                return@synchronized TextToSpeech.LANG_AVAILABLE
            // WHAT THE LIST HOLDS WHEN THE ANSWER IS NO (2026-12-26). Two things can make plan.available false
            // with a list that is NOT empty, and they are different bugs: no entry whose iso3 is this code (the
            // scan filled a different form of it), or entries that are all DISABLED (rebuildFromScan starts every
            // language CLEARED and enables only the ones the mode requires). Run 51910364993 refused "eng" after
            // the scan had reported ready, so it is one of those two and this line says which.
            if (!ownClient && !plan.available) {
                val asked = langCode ?: ""
                val size = synchronized(LangStore.languages) { LangStore.languages.size }
                val forIt = synchronized(LangStore.languages) { LangStore.languages.count { it.iso3.equals(asked, true) } }
                val enabled = synchronized(LangStore.languages) { LangStore.languages.count { it.iso3.equals(asked, true) && !it.disabled } }
                EasyVoiceLogger.info(EasyVoiceLogger.TAG, "language " + asked + " is not available: list " + size +
                    ", entries for it " + forIt + ", of them enabled " + enabled + ", mode " + modeInt +
                    ", list " + System.identityHashCode(LangStore.languages) + " version " + LangStore.listVersion.get())
            }
            val result = if (ownClient) TextToSpeech.LANG_NOT_SUPPORTED
                else if (plan.available) TextToSpeech.LANG_AVAILABLE else TextToSpeech.LANG_NOT_SUPPORTED
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " isLanguageAvailable = " + result }
            // No "is the service set up yet" guard here, and there must not be one:
            // if it were ever false this method would report the language
            // available and load no voice at all, silently. AOSP's own
            // TextToSpeechService.onCreate ENDS with
            //     onLoadLanguage(defaultLocale[0], defaultLocale[1], defaultLocale[2]);
            // so the earliest possible call is our own `super.onCreate()`, after
            // the logger and the logging flag, and no binder call can arrive
            // before onCreate returns. AutoTTS's onCreate has the same shape --
            // logger, version log, super.onCreate(), and only then e0()/n.o()/n.q().
            if ((result == TextToSpeech.LANG_AVAILABLE || result == TextToSpeech.LANG_COUNTRY_AVAILABLE || result == TextToSpeech.LANG_COUNTRY_VAR_AVAILABLE) && !langCode.isNullOrEmpty()) {
                val lang = iso3OfCode(langCode.lowercase())
                val variantOrEmpty = variantName ?: ""
                val autoIso3 = iso3OfCode(autoLang)
                // The language's own voice, from the plan; with no engine set up
                // for it, the auto-mode language's locale and engine.
                var voiceLoc = plan.locale
                var enginePkg = plan.engine
                val variantOut = if (variantOrEmpty.isEmpty()) plan.variant else variantOrEmpty
                if (enginePkg.isEmpty()) {
                    val auto = LangStore.voiceTargetFor(autoIso3, modeInt)
                    voiceLoc = auto[0]
                    enginePkg = auto[1]
                }
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "engine: " + enginePkg + " voice " + voiceLoc + " variant " + variantOut }
                try {
                    val loc = parseVoiceNameAsLocale(voiceLoc) ?: return@synchronized TextToSpeech.LANG_NOT_SUPPORTED
                    if (localeIso3(loc) == lang) {
                        // WHY THIS ENGINE (owner, 2026-12-24): the language, the
                        // engines that were candidates, the one that won and the
                        // fact that decided it. This is the question of the whole
                        // day, answerable from the file: why Google, and why not
                        // something else. Every value is read here.
                        loadVoice(enginePkg, loc, variantOut, dedicatedEnginesFlag)
                        if (lastEnginePkg != enginePkg) lastEnginePkg = enginePkg
                        if (voiceLoadFailed) switchToAlternative(lang, setOf(normPkg(enginePkg)), mayMoveSetting(lang, enginePkg, FAIL_LOAD), enginePkg + " could not load " + lang)
                    } else {
                        val langOnly = localeOf(lang)
                        val foundPkg = findEngineForLocale(langOnly)
                        loadVoice(foundPkg, langOnly, variantOut, dedicatedEnginesFlag)
                        if (voiceLoadFailed) switchToAlternative(lang, setOf(normPkg(foundPkg)), mayMoveSetting(lang, foundPkg, FAIL_LOAD), foundPkg + " could not load " + lang)
                    }
                } catch (ex: Throwable) {
                    // Silent until 2026-09-11, and this is the one place a "wrong
                    // voice" or "no voice" bug can start: a throw here means the
                    // voice was never loaded, engineIndex may already have been
                    // written, and the utterance goes on to speak with whatever the
                    // engine happened to be set to. Catching is right -- this runs
                    // on binder threads, where an escape is returned to the CALLER,
                    // i.e. it would surface as a crash inside the screen reader --
                    // but swallowing it without a line meant the log the owner
                    // shares said nothing about it. Throwable for the same reason
                    // as everywhere else on this path.
                    EasyVoiceLogger.error(EasyVoiceLogger.TAG, "loadVoice failed for " + lang + ": " + ex.toString())
                }
            }
            result
        }
    }
    override fun onGetDefaultVoiceNameFor(langCode: String?, countryCode: String?, variantName: String?): String {
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "onGetDefaultVoiceNameFor " + langCode + " " + countryCode + " " + variantName }
        if (calledFromOwnClient("onGetDefaultVoiceNameFor")) return ""
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " -" + langCode }
        return langCode ?: ""
    }
    override fun onGetVoices(): MutableList<Voice> {
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "onGetVoices" }
        if (calledFromOwnClient("onGetVoices")) return mutableListOf()
        // A CLIENT THAT ENUMERATES BEFORE IT SPEAKS (2026-12-26): the list below comes from
        // LangStore.availableLanguages(), and a phone whose every language is cleared answers with nothing, so the
        // client gives up before synthesis is ever asked for. Same question, asked at the third entry a client has.
        seedLanguagesOnce()
        // Built once per language-list version (owner, 2026-10-01): a screen
        // reader's every setLanguage asks for the whole list, and it was rebuilt
        // -- one Voice and one Locale per language -- each time. The names come
        // only from iso3 and disabled, and LangStore.listVersion moves on every
        // write to either. A Voice is immutable; each caller gets its own list.
        val version = LangStore.listVersion.get()
        val cached = serviceVoices
        if (cached != null && cached.first == version) return ArrayList(cached.second)
        val names = LangStore.availableLanguages()
        val list = mutableListOf<Voice>()
        for (nameIdx in names.indices) {
            list.add(Voice(names[nameIdx], localeOf(names[nameIdx]), Voice.QUALITY_HIGH, Voice.LATENCY_VERY_LOW, false, HashSet<String>()))
        }
        serviceVoices = Pair(version, ArrayList(list))
        return list
    }
    @Volatile private var serviceVoices: Pair<Long, List<Voice>>? = null
    override fun onIsValidVoiceName(name: String?): Int {
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "onIsValidVoiceName " + name }
        if (calledFromOwnClient("onIsValidVoiceName")) return TextToSpeech.ERROR
        val result = if (LangStore.isAvailable(name)) TextToSpeech.SUCCESS else TextToSpeech.ERROR
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " -res " + result }
        return result
    }
    // THE VOICE LIST, SPLIT ONCE (owner, 2026-10-01). loadVoice, loadVoiceDedicated,
    // findEngineForLocale and switchToAlternative each walked voiceList -- every
    // voice of every engine, hundreds -- calling split("#") on every entry, and
    // findEngineForLocale walked it THREE times, building a Locale and its ISO
    // codes for every entry each time. That ran on the main looper between two
    // chunks. Each entry is now split once, and its Locale and ISO codes are
    // worked out the first time something asks, for as long as the list lasts.
    // A new list (persistVoiceList assigns one) or a grown one (loadVoiceList
    // appends to the empty list it starts from) is parsed again. The answers are
    // the ones split / parseVoiceNameAsLocale / localeIso3 / isO3Country give:
    // tools/verify/voicelist/run.sh.
    private inner class VoiceEntry(val raw: String) {
        val parts: List<String> = raw.split("#")
        val storedLocale: java.util.Locale? by lazy { parseVoiceNameAsLocale(parts[1]) }
        val storedIso3: String by lazy { storedLocale?.let { localeIso3(it) } ?: "" }
        val storedCountry: String by lazy { storedLocale?.let { try { it.cachedIso3Country() } catch (_: Exception) { "" } } ?: "" }
    }
    // With the split list, two lookups made when it is parsed (owner, 2026-11-20:
    // "jo bhi item mili hai sabhi fix kar do"): the first entry of an engine and
    // locale, and the first entry of an engine. A load walked the whole list for
    // them -- loadVoice for every load that was not "Do nothing!", which is every
    // utterance of a *Default language, and loadVoiceDedicated likewise -- and the
    // walk's answer is exactly the first entry in list order (tools/verify/voicelist).
    private class ParsedVoices(val source: ArrayList<String>, val entries: List<VoiceEntry>,
                               val firstOfPkgLocale: Map<Pair<String, String>, VoiceEntry>,
                               val firstOfPkg: Map<String, VoiceEntry>)
    @Volatile private var parsedVoices: ParsedVoices? = null
    private fun parsedVoiceList(): ParsedVoices {
        val list = voiceList
        val cached = parsedVoices
        if (cached != null && cached.source === list && cached.entries.size == list.size) return cached
        val parsed = ArrayList<VoiceEntry>(list.size)
        val byPkgLocale = HashMap<Pair<String, String>, VoiceEntry>()
        val byPkg = HashMap<String, VoiceEntry>()
        for (index in 0 until list.size) {
            val entry = VoiceEntry(list[index])
            parsed.add(entry)
            if (entry.parts.size < 2) continue
            byPkgLocale.putIfAbsent(Pair(entry.parts[0], entry.parts[1]), entry)
            byPkg.putIfAbsent(entry.parts[0], entry)
        }
        return ParsedVoices(list, parsed, byPkgLocale, byPkg).also { parsedVoices = it }
    }
    private fun voiceEntries(): List<VoiceEntry> = parsedVoiceList().entries
    // Answers cached by the string (owner, 2026-10-06): every language switch
    // parsed the same few stored locale tags again -- a split and a new Locale
    // each -- and loadVoiceDedicated parsed one per list entry. A Locale is
    // immutable and compared by value, so handing back the same object is the
    // same answer; NO_LOCALE stands in for null (a cache holds no null).
    // Bounded like iso3OfCode's: androidx.collection's LruCache, which parses a
    // missing tag itself (create) and keeps the 256 used most recently (owner,
    // 2026-11-19: the library's cache, not a hand-written cap).
    private fun parseVoiceNameAsLocale(voiceName: String?): java.util.Locale? {
        if (voiceName == null) return null
        val parsed = parsedLocales[voiceName] ?: return parseVoiceNameAsLocaleUncached(voiceName)
        return if (parsed === NO_LOCALE) null else parsed
    }
    private val parsedLocales = androidx.collection.lruCache<String, java.util.Locale>(256, create = { parseVoiceNameAsLocaleUncached(it) ?: NO_LOCALE })
    private val NO_LOCALE: java.util.Locale = localeOf("x-none")
    private fun parseVoiceNameAsLocaleUncached(voiceName: String): java.util.Locale? {
        return try {
            val parts = voiceName.split("_")
            when (parts.size) {
                1 -> localeOf(parts[0])
                2 -> localeOf(parts[0], parts[1])
                3 -> if (parts[2].isEmpty()) localeOf(parts[0], parts[1]) else localeOf(parts[0], parts[1], parts[2])
                else -> null
            }
        } catch (_: Exception) { null }
    }
    // A TTS THAT STOPS WORKING HANDS ITS LANGUAGE TO ANOTHER ONE, AT THAT MOMENT
    // (owner, 2026-09-23: "achanak se vahan per kuchh TTS ki awaaz nahin a rahi
    // hai ... Google TTS nahin chal raha hai to automatically scan karen aur use
    // language ke liye jo bhi TTS available ho pahle ... vah setup ho jana
    // chahie usi time per ... aur settings bhi update ho jaani chahie"). DELIBERATE
    // DEPARTURE -- AutoTTS stays on the configured engine and says nothing.
    //
    // Called from two places, both at the moment of failure: onLoadLanguage, when
    // its load could not put the language on its engine (no live client, or
    // setLanguage failed -- including "no voice data"), and the speak path, when
    // the engine fails the chunk it was given (onError, speak() failing, its
    // process dying, its client re-bound elsewhere). The speak path then says the
    // same chunk again on the engine chosen here.
    //
    // THE SCAN, DONE THEN AND THERE: first the voices the last full scan saved
    // (voice_N, in scan order -- "jo pahle mil jaaye scanning mein"), then every
    // engine that is live right now, asked directly with isLanguageAvailable. An
    // engine that is not live is asked to come back and skipped for this chunk.
    // Easy Voice itself and every engine already failed for this chunk are
    // skipped, so the search always ends.
    //
    // THE SETTING IS UPDATED AT ONCE (setUpAlternative) -- except in Google mode,
    // whose engine is fixed, and while the startup walk has simply not reached
    // the configured engine yet, which is not a failure.
    private fun normPkg(pkg: String): String = pkg.replace("-", "").replace("_", "")
    private fun walkPending(rawPkg: String): Boolean {
        if (InAppVoices.isInApp(rawPkg)) return false
        if (initializingIndex >= walkList.size) return false
        val norm = normPkg(rawPkg)
        for (wrapper in enginePool) {
            if (wrapper.pkg == norm) return wrapper.state == 0
        }
        return true
    }
    // INVERT TTS: SPEAK ELSEWHERE AT ONCE, MOVE THE SETTING ONLY WHEN IT WILL
    // NOT COME BACK (owner, 2026-11-12: "backup TTS ki jagah per invert TTS ...
    // uska koi error Ho Kuchh bag ho to usko fix kar dena"; the switch's name).
    // It switches the language to another engine while its own is not working,
    // and back when it works again. The switch did the first half and not the
    // second: every failure moved the language's setting to the engine that took
    // over (setUpAlternative), so an engine that was only AWAY lost its
    // languages for good. That is what an
    // update does -- AOSP's PackageFreezer kills the engine's process and the
    // install runs before the package broadcasts are sent -- and a cold start
    // after a reboot or a kill: the engine is up and lists NO voices until it has
    // loaded them (setLanguage -2, the 2026-09-23 log), and the startup walk or a
    // restore holds its client at state 0/1/-1. With the switch on, one Google TTS
    // update from the Play Store while Hindi was being read left Hindi on another
    // engine from then on. Now the chunk is still spoken elsewhere at once, and
    // the setting moves only when the language's OWN engine (the one the setting
    // names: a stand-in that fails must not cost the language its engine) failed
    // in a way waiting will not mend:
    //
    //   gone for good  the package manager no longer resolves it as a TTS
    //                  service (uninstalled, turned off)             -> move
    //   FAIL_AWAY      no client, not ready, re-bound, its process died, no
    //                  engine could take the language, or "voice data not
    //                  installed yet" (ERROR_NOT_INSTALLED_YET)       -> stay
    //   FAIL_LOAD      it answered and refused the language: move only for a
    //                  lasting refusal (voiceLoadLasting: no data, or voices
    //                  listed and none installed for it)
    //   FAIL_SPEAK     it took the chunk and failed it (onError, a refused or
    //                  throwing speak): move while it is up and answering; one
    //                  found dead on the way (clientIsDead) is away    -> stay
    //
    // Staying costs nothing audible: the next load finds the engine still away
    // and the same search speaks with the engine that took over, until the
    // engine is back (its restore, the scan, its package broadcasts) and the
    // language is read with its own voice again. The startup walk's own
    // exemption (walkPending) is unchanged; Google mode never moves a setting.
    // An in-app voice is gone for good when nothing of it is left on the phone
    // (Piper: no voice).
    private fun engineGoneForGood(rawPkg: String): Boolean =
        if (InAppVoices.isInApp(rawPkg)) (try { !InAppVoices.hasVoices(this, rawPkg) } catch (_: Throwable) { false })
        else rawPkg.isNotEmpty() && !EngineFinder.isTtsEngine(this, rawPkg, whenUnknown = true)
    private fun engineUpAndAnswering(rawPkg: String): Boolean {
        // An in-app chunk that failed to synthesize or play is not a lasting
        // failure of the language's setting.
        if (InAppVoices.isInApp(rawPkg)) return false
        val wrapper = wrapperFor(rawPkg) ?: return false
        return wrapper.state == 2 && !wrapper.restoring && wrapper.tts != null
    }
    // The answers that need no call first; the package manager (one binder call)
    // only when they say "for now", which is the only case it can change.
    private fun failureIsLasting(rawPkg: String, kind: Int): Boolean {
        if (rawPkg.isEmpty()) return false
        val byKind = when (kind) {
            FAIL_LOAD -> voiceLoadLasting
            FAIL_SPEAK -> engineUpAndAnswering(rawPkg)
            else -> false
        }
        return byKind || engineGoneForGood(rawPkg)
    }
    // The engine standing in for an app's language while its own is away, kept
    // from one utterance to the next ("appPkg|iso3" -> (engine, locale)), so the
    // search (and the load it proves the engine with) runs once per outage and
    // not on every utterance for every language of the app -- what the old
    // rewrite cost once. Dropped when the app's own engine is usable again, or
    // when the stand-in itself cannot be used.
    private val appStandInCache = java.util.concurrent.ConcurrentHashMap<String, Pair<String, String>>()
    private fun mayMoveSetting(lang: String, rawPkg: String, kind: Int): Boolean =
        !walkPending(rawPkg) && rawPkg.isNotEmpty() && isSameEnginePkg(LangStore.engineFor(lang, modeInt), rawPkg) &&
            failureIsLasting(rawPkg, kind)
    private fun switchToAlternative(lang: String, excluded: Set<String>, setUp: Boolean, why: String): String? {
        if (!backupFor(lang)) return null
        try {
            val tried = HashSet<String>(excluded)
            val target = findBackupEngine(lang, tried) ?: run {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, why + " -- no other working engine speaks " + lang)
                return null
            }
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, why + " -- speaking " + lang + " with " + target.first + " " + target.second +
                (if (setUp && modeInt != 3) "" else " for now; its setting stays"))
            if (setUp && modeInt != 3) setUpAlternative(lang, target.first, target.second)
            return target.first
        } catch (ex: Throwable) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "switchToAlternative: " + ex.toString())
        }
        return null
    }
    // THE BACKUP SEARCH, REWRITTEN (owner, 2026-10-06: "purana delete karke
    // bilkul nai tarike se ... acche se likhna"). One question per engine, in a
    // fixed order, and the language LOADED on the first engine that can take it
    // -- loadVoice is the only thing that proves an engine can speak it now.
    // `tried` grows with every engine asked, so nothing is asked twice and the
    // search always ends. Answers the engine and the locale it was loaded with.
    //
    //   1. the voices the last full scan saved, in scan order -- the user's own
    //      engines first, with the locale the scan found for the language;
    //   2. every engine that is live right now, asked isLanguageAvailable;
    //   3. installed TTS services that are not live are brought up (bound and
    //      restored) for the NEXT chunk: a bind is asynchronous, so this chunk
    //      cannot wait for one, and the next finds it live in step 2.
    //
    // It is loaded at "*Default", the variant setUpAlternative stores, so the
    // backup speaks this chunk with the voice the next utterance will get too.
    // (It used to pass "", which loadVoice treats as "keep the voice this engine
    // already has" -- another language's named voice could be kept.)
    private fun findBackupEngine(lang: String, tried: HashSet<String>): Pair<String, Locale>? {
        fun usable(rawPkg: String): Boolean {
            if (rawPkg.isEmpty() || tried.contains(normPkg(rawPkg))) return false
            return rawPkg != packageName && !EngineFinder.isSelfEngine(rawPkg)
        }
        fun live(rawPkg: String): EngineWrapper? {
            val norm = normPkg(rawPkg)
            for (wrapper in enginePool) {
                if (wrapper.pkg != norm) continue
                val client = wrapper.tts ?: return null
                if (wrapper.state != 2) return null
                if (!isSameEnginePkg(EngineFinder.boundEngineOf(client, wrapper.rawPkg), wrapper.rawPkg)) return null
                return wrapper
            }
            return null
        }
        fun load(rawPkg: String, loc: Locale): Pair<String, Locale>? {
            tried.add(normPkg(rawPkg))
            loadVoice(rawPkg, loc, "*Default", false)
            return if (voiceLoadFailed || (engineIndex < 0 && !inAppChosen())) null else Pair(rawPkg, loc)
        }
        // 1. the last full scan
        for (voice in voiceEntries()) {
            val rawPkg = voice.parts[0]
            if (voice.parts.size < 2 || !usable(rawPkg)) continue
            val loc = voice.storedLocale ?: continue
            if (localeIso3(loc) != lang) continue
            // A downloaded in-app voice of the language (Piper) is
            // ready whenever it is on the phone.
            if (InAppVoices.isInApp(rawPkg)) { load(rawPkg, loc)?.let { return it }; continue }
            if (live(rawPkg) == null) { tried.add(normPkg(rawPkg)); recoverEngineNotReady(rawPkg); continue }
            load(rawPkg, loc)?.let { return it }
        }
        // 2. every live engine, asked now
        val wanted = localeOf(lang)
        for (wrapper in ArrayList(enginePool)) {
            if (!usable(wrapper.rawPkg)) continue
            val client = live(wrapper.rawPkg)?.tts ?: continue
            val answer = try { client.isLanguageAvailable(wanted) } catch (_: Exception) { TextToSpeech.LANG_NOT_SUPPORTED }
            if (answer < TextToSpeech.LANG_AVAILABLE) { tried.add(wrapper.pkg); continue }
            load(wrapper.rawPkg, wanted)?.let { return it }
        }
        // 3. engines on the phone that are not up, for the next chunk
        val started = ArrayList<String>()
        for (info in EngineFinder.installedEngines(this, withLabels = false)) {
            if (!usable(info.pkg) || live(info.pkg) != null) continue
            recoverEngineNotReady(info.pkg)
            started.add(info.pkg)
        }
        if (started.isNotEmpty()) EasyVoiceLogger.error(EasyVoiceLogger.TAG,
            "bringing up " + started.joinToString(", ") + " to look for " + lang + " on the next chunk")
        return null
    }
    // The same write the Voice setup screen makes when a voice is picked there:
    // "<iso3>" = "<pkg>#<locale>", and the variant back to the engine's default,
    // because a variant name belongs to the engine it came from. The in-memory
    // entry is updated under the list monitor (this -> languages, the order
    // onLoadLanguage already uses), so the very next utterance routes to it.
    private fun setUpAlternative(lang: String, pkg: String, loc: Locale) {
        synchronized(LangStore.languages) {
            for (entry in LangStore.languages) {
                if (entry.iso3 != lang) continue
                entry.enginePkg = pkg
                entry.localeTag = loc.toString()
                entry.variant = "*Default"
            }
        }
        val stored = pkg + "#" + loc.toString()
        LangStore.writeLater(this) {
            it[stringPreferencesKey(lang)] = stored
            it[stringPreferencesKey(lang + "_variant")] = "*Default"
        }
        EasyVoiceLogger.error(EasyVoiceLogger.TAG, lang + " is now set up on " + pkg + " " + loc)
    }
    // AN APP'S BACKUP TTS (per-app voice, 2026-11-10, second pass: the app's
    // voice screen has every option the main one has). The same search as the
    // main Backup TTS (findBackupEngine: the last scan's voices, then every live
    // engine, loaded at "*Default"); the engine found is set up for the APP's
    // language (setUpAppAlternative), never the main one.
    private fun findAppBackup(lang: String, excluded: Set<String>, why: String): Pair<String, Locale>? {
        return try {
            val target = findBackupEngine(lang, HashSet(excluded))
            if (target == null) EasyVoiceLogger.error(EasyVoiceLogger.TAG, why + " -- no other working engine speaks " + lang + " (app voice)")
            else EasyVoiceLogger.error(EasyVoiceLogger.TAG, why + " -- speaking " + lang + " with " + target.first + " " + target.second + " (app voice)")
            target
        } catch (ex: Throwable) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "findAppBackup: " + ex.toString())
            null
        }
    }
    // The app's voice for the language now names the engine that took over,
    // written the way setUpAlternative writes the main one: at once in memory
    // (the object the next utterance reads), queued to the file.
    private fun setUpAppAlternative(appPkg: String, voice: LangStore.AppLangVoice, pkg: String, loc: String) {
        voice.enginePkg = pkg
        voice.localeTag = loc
        voice.variant = "*Default"
        try { LangStore.persistAppLangVoice(this, appPkg, voice.iso3, later = true) } catch (_: Throwable) { }
        EasyVoiceLogger.error(EasyVoiceLogger.TAG, voice.iso3 + " in " + appPkg + " is now set up on " + pkg + " " + loc)
    }
    // THE ENGINE-GONE FALLBACK WAS HERE AND IS REMOVED (owner, 2026-09-17:
    // "vah sahi tarike se hua nahin hai ... to usko code hata dena, uski jarurat
    // nahin hai").
    //
    // It was `engineIsLive(pkg)` plus `findLiveEngineForLocale(locale)`, called
    // from onLoadLanguage: when the configured engine was not in the pool at
    // state 2, it searched voiceList for another LIVE engine speaking the same
    // language and silently used that instead. It was a DELIBERATE DEPARTURE --
    // AutoTTS's `d0` falls back only when the engine string is EMPTY, never when
    // it names something absent -- and it did not do what the owner asked for on
    // their device, so the departure is withdrawn and this path is AutoTTS's
    // again.
    //
    // DO NOT REINSTATE IT WITHOUT THE OWNER ASKING. The gap it aimed at is real
    // and is written down so the next session does not rediscover it as a bug: a
    // LangStore entry keeps the package it was configured with, so if that engine
    // is uninstalled or mid-update, `engineFor` still answers it, `loadVoice`
    // finds no wrapper at state 2, `engineIndex` goes to -1 and the utterance
    // ends through `releaseWaitWithoutSpeaking`. That language stays silent until
    // the engine is back or the configuration changes. THAT IS AutoTTS'S
    // BEHAVIOUR TOO. Repairing it properly is a STORAGE change -- the stored
    // entry re-pointed and persisted, which is what a fresh engine scan already
    // does -- not a substitution made silently on the speaking path, which is
    // what this was and is why it did not hold up.
    private fun findEngineForLocale(locale: java.util.Locale): String {
        val requestedIso3 = localeIso3(locale)
        val requestedCountry = try { locale.cachedIso3Country() } catch (_: Exception) { "" }
        val requestedVariant = locale.variant
        val voices = voiceEntries()
        for (voice in voices) {
            val parts = voice.parts
            if (parts.size != 2 && parts.size != 3) continue
            val storedLocale = voice.storedLocale ?: return ""
            if (requestedIso3 == voice.storedIso3 && requestedCountry == voice.storedCountry && requestedVariant == storedLocale.variant) return parts[0]
        }
        for (voice in voices) {
            val parts = voice.parts
            if (parts.size != 2 && parts.size != 3) continue
            voice.storedLocale ?: return ""
            if (requestedIso3 == voice.storedIso3 && requestedCountry == voice.storedCountry) return parts[0]
        }
        for (voice in voices) {
            val parts = voice.parts
            if (parts.size != 2 && parts.size != 3) continue
            voice.storedLocale ?: return ""
            if (requestedIso3 == voice.storedIso3) return parts[0]
        }
        return ""
    }
    override fun onLoadVoice(name: String?): Int {
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "onLoadVoice " + name }
        val locale = parseVoiceNameAsLocale(name)
        if (locale == null) { EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " -error" }; return TextToSpeech.ERROR }
        val iso3Lang = localeIso3(locale)
        val iso3Country = try { locale.cachedIso3Country() } catch (_: Exception) { "" }
        val loadRes = onLoadLanguage(iso3Lang, iso3Country, locale.variant)
        if (loadRes != TextToSpeech.LANG_AVAILABLE &&
            loadRes != TextToSpeech.LANG_COUNTRY_AVAILABLE &&
            loadRes != TextToSpeech.LANG_COUNTRY_VAR_AVAILABLE) {
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " -error" }; return TextToSpeech.ERROR
        }
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " -success" }
        return TextToSpeech.SUCCESS
    }
    override fun onStop() {
        // onStop logs, then calls q0(TRUE), which logs and only then clears R.
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "onStop calling!!!" }
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "stopAllTts " + true }
        // THE RELEASE, AND WHAT IT NEEDS TO KNOW, IN ONE MONITOR ENTRY (owner,
        // 2026-11-04: "stop wala sahi tarike se nahin hai ... jaldi-jaldi swipe").
        //
        // AOSP runs stopForApp -> current.stop() -> stopImpl() -> this override
        // SYNCHRONOUSLY on the reader's binder thread, before the next item's
        // runnable is posted. Three things happen under syncLock, together:
        //  * stopsSeen counts it, so an interrupt that lands before an
        //    utterance's first line is still seen by that utterance;
        //  * the flags end the utterance and wake the parked synthesis thread;
        //  * speakingPkg and the generation are read. They used to be read
        //    BEFORE the release, outside the monitor, so a chunk committed in
        //    between (speakChunk sets speakingPkg under this same monitor now)
        //    could be spoken with nothing left to stop it. Read here, after a
        //    commit or before it: a commit before means its engine is stopped
        //    below; a commit after finds the flags set and does not speak.
        //
        // The queue is cleared FIRST: once the thread is woken the next
        // utterance may fill it, and a clear after that would drop its chunks.
        // Each step on its own try (2026-09-11): the release must run whatever
        // throws before it, or the reader's one synthesis thread stays parked.
        var speakingNow: String? = null
        var stoppingGeneration = -1
        var piperAhead = false
        try {
            synchronized(chunkQueue) { chunkQueue.clear() }
        } catch (ex: Throwable) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "onStop failed before releasing: " + ex.toString())
        } finally {
            synchronized(syncLock) {
                stopsSeen++
                isStopped = true; isFlushed = true
                speakingNow = speakingPkg
                stoppingGeneration = synthesisGeneration
                piperAhead = piperAheadGeneration == stoppingGeneration
                syncLock.notifyAll()
            }
        }
        // A Piper chunk queued ahead behind another engine's chunk is this
        // utterance's too (queuePiperAhead): it is stopped with it.
        if (piperAhead && (speakingNow == null || !InAppVoices.isInApp(speakingNow))) {
            try { InAppVoices.stop(PiperVoices.ENGINE, orderOf(stoppingGeneration)) } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "In-app voice stop: " + ex.toString()) }
        }
        // ONLY THE ENGINE THAT IS SPEAKING (owner, 2026-10-14). Nothing of this
        // utterance plays until speakingPkg is set, so with none there is nothing
        // to stop. Queued on its own thread (EngineWrapper.stop): onStop must
        // return at once. STAMPED WITH THE GENERATION: a newer utterance that has
        // already flushed that engine makes this stop spent, so it cannot cut
        // the new one (EngineWrapper.stop). Not gated on isSpeaking() (AutoTTS's
        // third condition, dropped 2026-09-02): that binder query answers false
        // between a speak() and the engine's first audio, exactly when a fast
        // swipe lands.
        val pkg = speakingNow ?: return
        // An in-app chunk: its engine stops it (its inference and its track).
        if (InAppVoices.isInApp(pkg)) {
            try { InAppVoices.stop(pkg, orderOf(stoppingGeneration)) } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "In-app voice stop: " + ex.toString()) }
            return
        }
        try {
            for (wrapper in enginePool) {
                if (wrapper.pkg == pkg && wrapper.state == 2 && wrapper.listenerSet) {
                    EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " - calling stop for " + wrapper.pkg }
                    EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "stop " + utteranceId }
                    wrapper.stop(stoppingGeneration)
                }
            }
        } catch (ex: Throwable) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Stop failed for " + pkg + "\n  " + ex.toString())
        }
    }

    // ==========================================================================
    //  LOCALE SPANS                began as AutoTTS e0.g
    //  The text is cut where a LocaleSpan begins and ends. Until 2026-11-11 it
    //  carried e0.g's two quirks, and with them three faults (ours now, rule 5
    //  retired on 2026-11-03):
    //   - `prevEnd = end + 1`: the character right after every span was DROPPED
    //     (a span's end is exclusive, so that character belongs to what follows);
    //   - spans were taken in the order they were SET, not in the order of the
    //     text (SpannableString.getSpans), so one set out of order repeated or
    //     skipped text; a span inside another repeated it;
    //   - LocaleSpan.getLocale() is null for a span built from an empty
    //     LocaleList, and `!!` threw the whole utterance away.
    //  Now: spans in text order, an overlap spoken once, the gap between two
    //  spans kept whole, a span with no locale detected like unmarked text. A
    //  piece of only white space -- a gap or a span -- says nothing and is no
    //  chunk (it was an empty speak() to an engine); a text that is nothing
    //  else stays one chunk, as before. Proof: tools/verify/localespans.
    //  The callers' half of this is in the mix and multilingual branches: the
    //  span's language is the locale's TWO-letter code and the language list is
    //  keyed by three letters -- see spanLang there.
    // ==========================================================================
    // plainText is input.toString(), which the caller already made: with locale
    // spans off the chunk is that string, not a second copy (owner, 2026-10-01).
    private fun splitByLocaleSpans(input: CharSequence, plainText: String): MutableList<TextChunk> {
        val result = mutableListOf<TextChunk>()
        if (localeSpansFlag) {
            // core-ktx (2026-10-07): toSpannable() and the reified getSpans<T>(),
            // the same SpannableString and the same getSpans(start, end, class).
            val span = input.toSpannable()
            val spans = span.getSpans<LocaleSpan>(0, span.length).sortedBy { span.getSpanStart(it) }
            var prevEnd = 0
            fun unmarked(from: Int, to: Int) {
                val text = span.subSequence(from, to).toString()
                if (text.isNotBlank()) result.add(TextChunk(text, "UNKNOWN"))
            }
            for (localeSpan in spans) {
                val start = maxOf(span.getSpanStart(localeSpan), prevEnd)
                val end   = span.getSpanEnd(localeSpan)
                if (end <= start) continue
                if (start > prevEnd) unmarked(prevEnd, start)
                val text = span.subSequence(start, end).toString()
                if (text.isNotBlank()) result.add(TextChunk(text,
                    localeSpan.locale?.language.orEmpty().ifEmpty { "UNKNOWN" }))
                prevEnd = end
            }
            if (prevEnd < span.length) unmarked(prevEnd, span.length)
            if (result.isEmpty() && plainText.isNotEmpty()) result.add(TextChunk(plainText, "UNKNOWN"))
            return result
        }
        result.add(TextChunk(plainText, "UNKNOWN"))
        return result
    }

    // ==========================================================================
    //  DETECTION                   AutoTTS clsCLD2.d / clsCLD2.e / clsCLD2.f
    //  detectLanguage is the windowed detect, forEachRun the per-span reader,
    //  detectLanguageAggregate the most-text-wins fallback. They are hinted
    //  DIFFERENTLY in the native half -- see docs/AUTOTTS_MAP.md.
    // ==========================================================================
    // Auto and Google mode: clsCLD2.d's windowed answer and, when that is
    // unknown, clsCLD2.f's (5.7.7.26's third step). ONE crossing does both
    // (owner, 2026-10-01): detectWindowOrSpans answers the windowed result and,
    // only when it is unknown, the fold and spans clsCLD2.f weighs up -- the
    // same thing nativeFoldAndDetect would have answered for this text. The
    // two early answers (empty text, a lone character under quick read) are
    // clsCLD2.d's own, made here without the core, exactly as before.
    private fun detectWindowThenAggregate(text: String, latinFallback: String, nonLatinFallback: String): String {
        if (text.isEmpty()) return detectLanguageAggregate(text)
        val quick = quickCharacterFlag
        if (text.length == 1 && quick) return detectLanguageAggregate(text)
        try {
            initIsoMaps()
            // wantLog IS FALSE (2026-12-25). It is the native detector's own switch, and asking
            // for it would let the logging setting change what the detector RETURNS - the one
            // thing this restore must not do. False is exactly what the app passed before the
            // restore, so a logged run stays the same program as a shipped one.
            val out = PortDirect.windowed(text, latinFallback, nonLatinFallback, disableAdvancedFlag, quick)
            val head = out[0]
            // THE MARKER AND ITS LINES ARE GONE WITH wantLog (2026-12-25). The core appends its
            // own log text after a \u0001 marker only when wantLog is true, and it is false now,
            // so a line that printed those would never print. What is kept is the strip: the
            // answer is the text before a marker if one is ever there.
            val markerIdx = head.indexOf('\u0001')
            val lang = if (markerIdx >= 0) head.substring(0, markerIdx) else head
            if (!lang.equals("unknown", ignoreCase = true)) return lang
            if (out.size >= 2) return aggregateOf(out.asList(), 1, quick)
        } catch (_: Throwable) {  }
        return detectLanguageAggregate(text)
    }
    // THE "ALREADY DONE" FLAG USED TO BE SET BEFORE THE WORK, AND THE MAP IT
    // TESTED WAS A PLAIN HashMap WRITTEN FROM TWO THREADS (2026-09-11).
    //
    //     if (isoToIso3.isNotEmpty()) return                 <- the flag
    //     for (...) isoToIso3[iso2] = iso3                   <- sets the flag
    //     try { setIsoMap(...) } catch (_: Throwable) {}     <- the actual work
    //
    // Two defects, and the first one is permanent. If setIsoMap threw -- an
    // OutOfMemoryError out of the JNI reads guarded on 2026-09-10, or an
    // UnsatisfiedLinkError -- the Kotlin map was already full, so the guard was
    // satisfied and THE NATIVE SIDE KEPT AN EMPTY ISO MAP FOR THE LIFE OF THE
    // PROCESS. Every toIso3() in the core then answers the code unchanged, so no
    // detected language resolves to anything the engine list knows and the app
    // reads everything in the fallback language, or nothing at all, until it is
    // force-stopped. One transient failure, permanent damage.
    //
    // Second: initIsoMaps is called from onCreate on the main thread AND from
    // every onSynthesizeText on the synthesis thread, and java.util.HashMap is
    // not safe for concurrent writes -- two threads resizing one together is the
    // classic livelock, which on this path is a spinning synthesis thread and a
    // silent phone.
    //
    // Both go away by making the flag mean what it says and dropping the map,
    // which had no other reader: it existed only to build the two arrays and to
    // be its own "done" marker. The retry is free -- onSynthesizeText calls this
    // once per utterance, so a transient failure is repaired by the next thing
    // the user reads instead of lasting until a restart.
    private fun initIsoMaps() {
        if (isoMapPushed) return
        try {
            val pairs = IsoCodes.iso2Pairs().toList()
            val iso2Arr = pairs.map { it.first }.toTypedArray()
            val iso3Arr = pairs.map { it.second }.toTypedArray()
            setIsoMap(iso2Arr, iso3Arr)
            feedPortSettings("setIsoMap") { EngineSettings.setIsoMap(iso2Arr, iso3Arr) }
            isoMapPushed = true
        } catch (ex: Throwable) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "setIsoMap failed, will retry: " + ex.toString())
        }
    }
    // IS THIS LANGUAGE THE APP IN FRONT'S OWN? (J-11, 2026-12-23) The same test
    // was written out three times -- in hasEngineForLang, in
    // languageForDetectedRun and in the auto branch of buildMixChunks -- with the
    // same shape, which is how the three drift apart. One predicate, beside the
    // field it reads: appRoutedLangs is replaced whole at the top of every
    // utterance on the synthesis thread, and every reader of it is on that thread.
    // The isNotEmpty() the three copies carried is gone because an empty set
    // contains nothing: the two tests answer the same.
    private fun appRoutesLanguage(lang: String): Boolean = appRoutedLangs.contains(iso3OfCode(lang))
    private fun hasEngineForLang(lang: String): Boolean {
        if (appRoutesLanguage(lang)) return true
        val engine = LangStore.engineFor(lang, modeInt)
        return engine.isNotEmpty() && engine != "Disable"
    }
    private fun buildEngineList(stored: androidx.datastore.preferences.core.Preferences) {
        synchronized(this) {
            val rebuiltEngineList = ArrayList<String>()
            val isGoogleMode = modeInt == 3
            val defaultEngine = LangStore.engineFor(localeIso3(), if (isGoogleMode) 3 else 0)
            for (pkg in LangStore.storedList(stored, "engine_", "end")) {
                if (pkg != defaultEngine && !InAppVoices.isInApp(pkg)) rebuiltEngineList.add(pkg)
            }
            // NEVER A CLIENT FOR AN IN-APP VOICE (2026-11-25). The phone language set
            // up on a Piper voice made it the "default engine" here,
            // and a TextToSpeech client for a name that is no installed engine binds
            // the DEFAULT engine -- Easy Voice itself (AOSP initTts). Those voices
            // are spoken in this process (PiperEngine); the engine
            // list is the one source of clients. A removed in-app engine's name
            // (Supertonic 2026-11-26, Meta MMS 2026-12-02) is no package either: a
            // language still set up on one waits for the scan to move it
            // (EngineFinder.repointUninstalled).
            if (defaultEngine.isNotEmpty() && !InAppVoices.isRemoved(defaultEngine) && defaultEngine != "Disable" && !InAppVoices.isInApp(defaultEngine)) {
                rebuiltEngineList.add(0, defaultEngine)
            }
            if (rebuiltEngineList.isEmpty() && EngineFinder.builtInEngine.isNotEmpty()) {
                rebuiltEngineList.add(EngineFinder.builtInEngine)
            }
            engineList = rebuiltEngineList
        }
    }
    private fun loadVoiceList(stored: androidx.datastore.preferences.core.Preferences) {
        synchronized(this) {
            if (!voiceList.isEmpty()) return
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "LoadVoices" }
            // The terminator is the empty value. "Use dedicated engines" stored
            // beside it is read by LangStore.loadFlags (ensureSettings, above in
            // loadAllSettings) in every process; reading it again here put the
            // stored copy over a change still on its way to the file (2026-12-16).
            val voices = LangStore.storedList(stored, "voice_", "")
            for (voice in voices) EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " -" + voice }
            voiceList.addAll(voices)
        }
    }
    // Per utterance. Detect sets only -- pushing the hints from here was a
    // regression: LangStore.languages is a shared static that the settings
    // screens rebuilt then, and not always whole (a two-entry Dual list, an
    // enabled-only list), so re-deriving the hints on every utterance let a visit
    // to the Configuration tab leave CLD2 hinting at two languages for the rest of
    // the process. Since 2026-11-20 it is one list, built only when its inputs
    // change (LangStore.ensureList), and the rule stands. AutoTTS rebuilds its hint set
    // (c3.n.f) only inside s0(), which it never calls from onSynthesizeText.
    private fun refreshEnabledLangs() {
        pushDetectSetsOnly()
    }
    // PER-APP VOICE, SECOND PASS (owner, 2026-11-10: "add language per click
    // karta hun ... Puri list aani chahie"): the languages the app in front reads
    // with a voice of its own, for this utterance. An app may tick a language the
    // main setup does not have, so while it is in front these are routed as the
    // app's (languageForDetectedRun, hasEngineForLang, the auto branch) and are in
    // the detector's sets (applyAppLanguages). Set at the top of every utterance
    // on the synthesis thread, read only there; empty -- the switch off, no
    // access, no setup, the Test button -- and every one of those reads is the
    // line it was before.
    @Volatile private var appRoutedLangs: Set<String> = emptySet()
    // processDirect's answer, one record at a time: each record is the number
    // of fields that follow, then the fields (type, kind, lang, text and, for a
    // detected chunk, its fold and spans). A count that runs past the end ends
    // the walk rather than reading what is not there.
    // READ IN PLACE (owner, 2026-10-07, item 5): `block` gets the record's
    // first field and its field count, so no list, view or run object is made
    // per record or per span -- the answer is walked by index, once.
    private inline fun forEachRecord(flat: Array<String>, block: (at: Int, n: Int) -> Unit) {
        var at = 0
        while (at < flat.size) {
            val n = fieldInt(flat[at]) ?: break
            if (n < 0 || at + 1 + n > flat.size) break
            block(at + 1, n)
            at += 1 + n
        }
    }
    // toIntOrNull, with the one-digit case (every type, most counts) answered
    // without a parse. Same answer for every string.
    private fun fieldInt(s: String): Int? =
        if (s.length == 1 && s[0] in '0'..'9') s[0] - '0' else s.toIntOrNull()
    // The runs of a fold-and-detect answer: flat[first] is the folded text,
    // lang / latin / text triples follow up to `end`. One reader for both
    // carriers -- nativeFoldAndDetect's array and a processDirect record -- so
    // the two cannot read the same answer two ways.
    // `sameAs` (processDirect records only, owner 2026-10-01): the core sends
    // the fold, and a span covering the whole fold, as "" there, because both
    // are the record's own text; a real fold or span text is never empty.
    private inline fun forEachRun(flat: Array<String>, first: Int, end: Int, quick: Boolean, sameAs: String?,
                                  block: (lang: String, latin: Boolean, text: String) -> Unit) {
        val folded = if (sameAs != null && flat[first].isEmpty()) sameAs else flat[first]
        // clsCLD2.e folds first and only then measures the length. A lone
        // maths-bold letter is two UTF-16 units, so testing the raw text would
        // miss the single-character case that folding creates.
        if (quick && folded.length == 1) {
            block("un", UnicodeTables.isLatinCommonInherited(folded.codePointAt(0)), folded)
            return
        }
        var index = first + 1
        while (index + 2 < end) {
            val spanText = flat[index + 2]
            block(flat[index], flat[index + 1] == "1", if (sameAs != null && spanText.isEmpty()) folded else spanText)
            index += 3
        }
    }
    // A processDirect record of type 0, 1 or 2 at flat[at], n fields: type /
    // kind / lang / text, then (owner, 2026-10-01, one crossing per span) the
    // chunk's fold and spans, exactly what nativeFoldAndDetect would answer for
    // that text. A record without them -- the empty chunk, which the core
    // skips -- is detected here as before: an empty text is one "un" span
    // without the core, anything else one trip into it (fold and spans together).
    private inline fun forEachDetectedRun(flat: Array<String>, at: Int, n: Int, quick: Boolean,
                                          block: (lang: String, latin: Boolean, text: String) -> Unit) {
        val text = flat[at + 3]
        if (n < 5 || text.isEmpty()) {
            if (text.isEmpty()) { block("un", false, ""); return }
            val answer = foldAndDetect(text)
            forEachRun(answer, 0, answer.size, quickCharacterFlag, null, block)
            return
        }
        forEachRun(flat, at + 4, at + n, quick, text, block)
    }
    // AutoTTS 5.7.7.26 clsCLD2.f. Ask for every span the detector can see, add up
    // how much text each language covers, and take the biggest -- except that a
    // real language beats "un" even when "un" covers more, which is what the two
    // separate best-so-far candidates below are for.
    private fun detectLanguageAggregate(text: String): String {
        if (text.isEmpty()) return "un"
        return aggregateOf(foldAndDetect(text).asList(), 0, quickCharacterFlag)
    }
    // clsCLD2.f's weighing, over a fold-and-detect answer whose element `first`
    // is the folded text -- nativeFoldAndDetect's array, or the tail of
    // detectWindowOrSpans's.
    private fun aggregateOf(flat: List<String>, first: Int, quick: Boolean): String {
        if (quick && flat[first].length == 1) return "un"
        val size = flat.size - first
        if (size < 4) return "un"
        // One triple means one span, so there is nothing to weigh up.
        if (size == 4) return flat[first + 1]
        // A plain HashMap, as clsCLD2.f uses: both best-so-far scans below
        // replace only on a strict >, so an exact tie is settled by whichever
        // entry entrySet() yields first, and that is HashMap's bucket order --
        // not insertion order. Kotlin's HashMap is java.util.HashMap, so the
        // same keys inserted in the same order iterate in the same sequence.
        val totals = HashMap<String, Int>()
        var index = first + 1
        while (index + 2 < flat.size) {
            val key = flat[index] + "|" + flat[index + 1]
            totals[key] = (totals[key] ?: 0) + flat[index + 2].length
            index += 3
        }
        var bestAny: String? = null
        var bestAnyTotal = -1
        var bestReal: String? = null
        var bestRealTotal = -1
        for (entry in totals.entries) {
            if (entry.value > bestAnyTotal) { bestAny = entry.key; bestAnyTotal = entry.value }
            if (entry.key.startsWith("un|")) continue
            if (entry.value > bestRealTotal) { bestReal = entry.key; bestRealTotal = entry.value }
        }
        val winner = bestReal ?: bestAny ?: return "un"
        return winner.substring(0, winner.indexOf('|'))
    }
    // nativeFoldAndDetect: element 0 is the folded text, the triples follow.
    // It is the only route to the span detector (owner, 2026-09-30: no second
    // path). If it throws, the text goes on unfolded as ONE "un" span, so the
    // caller reads it in the preferred language (Latin when its first code
    // point is Latin/Common/Inherited, as the detector's script-0 rule does).
    // Answering the folded text alone -- the first version -- gave the mix and
    // multilingual loops no span at all, and that chunk was never spoken.
    private fun foldAndDetect(text: String): Array<String> =
        try { PortDirect.foldAndSpans(text, quickCharacterFlag) } catch (ex: Throwable) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "nativeFoldAndDetect failed: $ex")
            if (text.isEmpty()) arrayOf(text)
            else arrayOf(text, "un", if (UnicodeTables.isLatinCommonInherited(text.codePointAt(0))) "1" else "0", text)
        }

    // A detected run's final iso3, as the mix and multilingual loops add it:
    // iso3OfCode(languageForDetectedRun(...)). The answer depends only on the
    // run's language and latin flag within one utterance, so with a `memo` it is
    // worked out once per (language, latin) instead of once per run -- each
    // time an ISO conversion and a walk of the language list (owner,
    // 2026-10-01). While logging is on the callers pass no memo, so the log
    // keeps every getEngine4Language block it had. One map per latin flag
    // (owner, 2026-10-07): the key is the language itself, no string is joined.
    private class RunLangMemo { val latin = HashMap<String, String>(); val nonLatin = HashMap<String, String>() }
    private fun detectedLangOf(lang: String, latin: Boolean, latinFallback: String, nonLatinFallback: String, memo: RunLangMemo?): String {
        if (memo == null) return iso3OfCode(languageForDetectedRun(lang, latin, latinFallback, nonLatinFallback))
        return (if (latin) memo.latin else memo.nonLatin).getOrPut(lang) {
            iso3OfCode(languageForDetectedRun(lang, latin, latinFallback, nonLatinFallback))
        }
    }
    private fun languageForDetectedRun(lang: String, latin: Boolean, latinFallback: String, nonLatinFallback: String): String {
        val byScript = if (latin) latinFallback else nonLatinFallback
        var resolved = IsoCodes.toIso3(lang) ?: byScript
        // A language the app in front reads with its own voice is its own,
        // whether or not the main setup has it (per-app voice). Empty -- the
        // switch off, or no app setup -- and this is the line before it.
        if (appRoutesLanguage(resolved)) return resolved
        val enginePkg = LangStore.engineFor(iso3OfCode(resolved), modeInt)
        if (enginePkg.isEmpty() || enginePkg == "Disable") resolved = byScript
        return resolved
    }
    // languageForSegmentKind is gone: it applied the number/punctuation/emoji
    // mode ints a second time, after buildMixChunks had already applied them
    // exactly as c3.d0.t does. The resolved type and language now come straight
    // from the segmenter, which is what AutoTTS reads.
    private fun preflightLanguage(lang: String): Boolean {
        // Interrupted while the text was being split (owner, 2026-11-04: "TTS
        // ke pass text jaldi pahunch nahin raha"): this utterance will not speak
        // (speakChunk's commit refuses it), and the reader's next one waits in
        // AOSP's queue behind this thread. A language load here can be several
        // binder calls (setLanguage on *Default is four), all in front of the
        // next word. Nothing to load: the speak loop ends it at once.
        if (isStopped || isFlushed) return true
        val loaded = onLoadLanguage(lang, "", "")
        return loaded != TextToSpeech.LANG_MISSING_DATA && loaded != TextToSpeech.LANG_NOT_SUPPORTED
    }

    // ==========================================================================
    //  SETTINGS
    //  Loaded once into the companion statics and never re-read from prefs on the
    //  synthesis path. INVARIANTS #4 -- prefs hold what was last persisted, the
    //  statics hold what the user has just chosen.
    // ==========================================================================
    // ONE SNAPSHOT PER LOADER (2026-10-08): LangStore's loaders -- the same
    // functions the screens load with (ensureSettings), same keys, same defaults.
    //
    // ONCE PER PROCESS (owner, 2026-11-19: "Ram mein le jaane layak"). The mode
    // and the flags were read again here even when the app had loaded them, and
    // the language list was replaced by the file's: a change the app had made
    // but not yet saved (writeLater) went back to the older copy the moment the
    // service started -- the Test button starts it. What memory already holds
    // is kept: ensureSettings reads only in a process that has read nothing, and
    // the language list is read only when there is none. The engine order is
    // still built here (the device language's engine first), and the voice list
    // has always been read only when empty.
    private fun loadAllSettings(given: androidx.datastore.preferences.core.Preferences?) {
        val settings = given ?: LangStore.prefs(this)
        synchronized(this) { if (LangStore.languages.isEmpty()) LangStore.loadLanguages(settings) }
        languagesLoaded = true
        // The Backup TTS set is inside it (loadFlags).
        LangStore.ensureSettings(applicationContext, settings)
        // AFTER the languages, the mode and the built-in engine (2026-11-21).
        // buildEngineList puts the phone language's engine first (engineFor(
        // the device language, the mode)) and falls back to the built-in engine
        // when nothing is stored; it ran first, so in a fresh process the
        // language list was still empty, modeInt was 0 and EngineFinder.attach
        // had not run: no engine was put first, and engine_0 -- whatever the
        // scan stored first, used or not -- was started in the first wave as
        // "the phone language's engine" (usedEnginePkgs).
        buildEngineList(settings)
        loadVoiceList(settings)
    }
    // c3.n.e and c3.n.d, which both accept null: "zxx" and "" respectively.
    private fun nullableIso3(locale: java.util.Locale?): String =
        if (locale == null) "zxx" else localeIso3(locale)
    private fun nullableIso3Country(locale: java.util.Locale?): String =
        if (locale == null) "" else try { locale.cachedIso3Country() } catch (_: Exception) { "" }
    private fun localeIso3(locale: java.util.Locale = java.util.Locale.getDefault()): String {
        return try {
            // The Chinese fold is IsoCodes.foldChinese's, once for the whole app (2026-12-25).
            IsoCodes.foldChinese(locale.cachedIso3Language())
        } catch (_: Exception) { "zxx" }
    }
    // localeMatches against the client's params: p = the current voice's ISO3
    // language, ISO3 country and variant, which AOSP computed from that voice's
    // locale with the same getISO3Language / getISO3Country localeMatches calls
    // ("" where those threw -- and a candidate that throws answers false there,
    // as "" never equals a requested code here).
    // True only when the request's ISO3 language provably differs from the
    // params' (which getLanguage() gives as ISO3); a locale that cannot answer
    // counts as "not provably different", so the caller keeps the old read.
    private fun languageDiffersFromParams(requested: java.util.Locale, p: Array<String>): Boolean =
        try { requested.cachedIso3Language() != p[0] } catch (_: Exception) { false }
    private fun localeMatchesParams(requested: java.util.Locale, p: Array<String>): Boolean {
        return try {
            if (requested.cachedIso3Language() != p[0]) return false
            val matchCountry = requested.cachedIso3Country()
            if (matchCountry.isEmpty()) return true
            if (matchCountry != p[1]) return false
            val matchVariant = requested.variant
            if (matchVariant.isEmpty()) return true
            matchVariant == p[2]
        } catch (_: Exception) { false }
    }
    private fun localeMatches(requested: java.util.Locale?, candidate: java.util.Locale?): Boolean {
        if (requested == null || candidate == null) return false
        return try {
            if (requested.cachedIso3Language() != candidate.cachedIso3Language()) return false
            val matchCountry = requested.cachedIso3Country()
            if (matchCountry.isEmpty()) return true
            if (matchCountry != candidate.cachedIso3Country()) return false
            val matchVariant = requested.variant
            if (matchVariant.isEmpty()) return true
            matchVariant == candidate.variant
        } catch (_: Exception) { false }
    }
    private fun normalizeLangCode(code: String): String = IsoCodes.toIso2(code) ?: code
    // THE READING SETTINGS, WORKED OUT WHEN THEY CHANGE (owner, 2026-11-20: "jo
    // bhi item mili hai sabhi fix kar do"). Every mix, multilingual and dual
    // utterance normalized the two fallback languages and the three specific
    // ones, looked up the auto language's code and the phone's own, and handed
    // seven strings to processDirect -- each read across JNI twice -- though they
    // change only when the user changes a setting. The fallbacks are now kept
    // with the settings they come from (one comparison per utterance), and the
    // segmenter's settings are handed to the core only when they differ from
    // what it was last told (setReadingSettings); processDirect takes the text.
    private class Fallbacks(val readingMode: String, val mixLatinRaw: String, val mixNonLatinRaw: String,
                            val dualRaw: String, val autoRaw: String,
                            val latin: String, val nonLatin: String, val autoIso3: String)
    // What fallbacksFor worked out last, and what the core's segmenter was last
    // told (tellCoreReading); both used on the synthesis thread. A new service
    // instance starts without them and tells the core once.
    @Volatile private var readingFallbacks: Fallbacks? = null
    @Volatile private var coreReading: CoreReadingKey? = null
    // THE LANGUAGE A DUAL-MODE CHUNK LOADS, BY ITS TYPE CODE (J-29, 2026-12-23).
    // This mapping was written out at three places in the speaking path -- the
    // prefetch, the queue-ahead and onDone's own advance -- with the comment "the
    // same three branches" beside two of them. Three copies of one rule is how the
    // rule drifts, and a drift here loads the wrong language before the chunk that
    // needs it. One function; the callers keep their own comments about WHEN the
    // load runs, which is what actually differs between them.
    private fun dualLoadLang(typeCode: Int): String = when (typeCode) {
        1 -> "eng"
        2 -> dualLang
        3 -> numberSpecificLang
        4 -> puncSpecificLang
        5 -> emojiSpecificLang
        else -> ""
    }
    // THE LANGUAGE A CHUNK IS SPOKEN IN (J-29, 2026-12-23). Dual mode reads by type
    // code, every other mode takes the chunk's own language; also written out at
    // three places (the queue-ahead's handover and the two speakChunk paths).
    private fun effectiveLangOf(chunk: TextChunk): String =
        if (modeInt == 1) when (chunk.typeCode) {
            2 -> iso3OfCode(dualLang)
            3, 4, 5 -> chunk.iso3()
            else -> "eng"
        } else chunk.iso3()
    private fun fallbacksFor(readingMode: String): Fallbacks {
        val mixLatin = mixLatinLang; val mixNonLatin = mixNonLatinLang; val dual = dualLang; val auto = autoLang
        val held = readingFallbacks
        if (held != null && held.readingMode == readingMode && held.mixLatinRaw == mixLatin &&
            held.mixNonLatinRaw == mixNonLatin && held.dualRaw == dual && held.autoRaw == auto) return held
        val latin = when (readingMode) { "mix", "multilingual" -> normalizeLangCode(mixLatin); "dual" -> "en"; else -> auto }
        val nonLatin = when (readingMode) { "mix", "multilingual" -> normalizeLangCode(mixNonLatin); "dual" -> dual; else -> auto }
        return Fallbacks(readingMode, mixLatin, mixNonLatin, dual, auto, latin, nonLatin, iso3OfCode(auto)).also { readingFallbacks = it }
    }
    // Everything the core's segmenter reads, as the service has it: raw, so
    // the comparison costs no conversion. Equal to the last key = the core
    // holds exactly these settings already.
    private data class CoreReadingKey(
        val latin: String, val nonLatin: String, val mode: String,
        val numberSpecific: String, val puncSpecific: String, val emojiSpecific: String, val neutralDefault: String,
        val numberMode: Int, val puncMode: Int, val emojiMode: Int, val punctuationInFlow: Boolean,
        val smartNumber: Boolean, val smartNumberGroupSize: Int, val disableAdvanced: Boolean,
        val detect: Boolean, val singleStops: Boolean, val deviceLocale: java.util.Locale)
    private fun tellCoreReading(latin: String, nonLatin: String, mode: String, requestedLang: String,
                                detect: Boolean, singleStops: Boolean) {
        val key = CoreReadingKey(latin, nonLatin, mode, numberSpecificLang, puncSpecificLang, emojiSpecificLang,
            requestedLang.ifEmpty { latin }, numberModeInt, punctuationModeInt, emojiModeInt, punctuationInFlowFlag,
            smartNumberFlag, smartNumberGroupSize, disableAdvancedFlag, detect, singleStops, java.util.Locale.getDefault())
        if (key == coreReading) return
        coreReading = null
        // The phone's own language against the non-Latin fallback, as AutoTTS's
        // d0.t sets its neutral type (2 when they match, else 1).
        val neutralType = if (localeIso3(key.deviceLocale) == iso3OfCode(nonLatin)) 2 else 1
        // THE SAME VALUES GO TO BOTH (2026-12-25). The Kotlin detector reads
        // EngineSettings; the native path, still linked and the fallback, reads its
        // own copy through setReadingSettings. Feeding both from one place is what
        // makes the next commit a change of READER rather than of behaviour, and
        // what lets the fallback answer with the settings the ported path was given.
        val readingCodes = arrayOf(latin, nonLatin, mode, normalizeLangCode(key.numberSpecific), normalizeLangCode(key.puncSpecific),
                normalizeLangCode(key.emojiSpecific), key.neutralDefault)
        val readingValues = intArrayOf(key.numberMode, key.puncMode, key.emojiMode, if (key.punctuationInFlow) 1 else 0,
                if (key.smartNumber) 1 else 0, key.smartNumberGroupSize, neutralType, if (key.disableAdvanced) 1 else 0,
                if (detect) 1 else 0, if (singleStops) 1 else 0)
        setReadingSettings(readingCodes, readingValues)
        feedPortSettings("setReadingSettings") { EngineSettings.setReadingSettings(readingCodes, readingValues) }
        coreReading = key
    }
    // AutoTtsService.P(), new in 5.7.7.26 and called from exactly here -- after
    // the opening log line and before anything else:
    //
    //     synchronized (c3.n.c) {
    //         if (!this.w || c.isEmpty()) { log(...); this.e0(); }
    //     }
    //
    // w is set at the end of e0(), the loader. So the list is reloaded at the
    // point of use if it was never loaded or has come back empty, rather than
    // synthesising with nothing to route by. Ours loaded once in onCreate and
    // never looked again, so a service that started before the scan had written
    // anything kept an empty list for the rest of its life.
    //
    // The guard is read under the list's monitor and the reload then runs
    // OUTSIDE it, which is deliberate. Holding the list monitor across
    // loadLanguages would take `this` while holding `languages`, and
    // onLoadLanguage takes them the other way round -- `this` first, then
    // `languages` inside LangStore.loadPlan / engineFor. Android
    // calls onLoadLanguage on binder threads, so the two orders can meet and
    // deadlock, and speech would stop with no error at all. AutoTTS has no such
    // hazard: its P() holds only the list monitor and e0() re-enters the same
    // one.
    // THE SEED, CALLABLE FROM EVERY ENTRY A CLIENT CAN REACH (2026-12-26). It sat behind three guards in a row and
    // each one asked "is there work to do" instead of "has anyone ever decided": the list is empty (it is not, a
    // scan fills it), no language_0 key (an internal persist writes one), the list is missing (it is not, the scan
    // filled it 38 s before the client spoke - run 51912827366). The marker makes the question cheap, so it is
    // asked from both entries a client has: onSynthesizeText through reloadLanguagesIfMissing, and onLoadLanguage
    // through loadLanguage, which is what a client calls BEFORE it decides to speak at all.
    private fun seedLanguagesOnce(): Int {
        return try {
            val enabled = LangStore.seedIfNeverConfigured(applicationContext, modeInt,
                LangStore.prefs(applicationContext))
            val seeded = synchronized(LangStore.languages) { LangStore.languages.size }
            // ONLY WHEN THE SEED DECIDED (-1 = already seeded, or no scan yet). "list N", NOT "seeded N": the size
            // is what the list holds, not what the seed did, and the old wording read as work done when the seed
            // had enabled nothing (run 51916849636).
            if (enabled >= 0) EasyVoiceLogger.info(EasyVoiceLogger.TAG,
                "no language list on this phone yet: list " + seeded + " from the engine scan, enabled " +
                enabled + " of them, so a client is served before the app has ever been opened")
            enabled
        } catch (ex: Throwable) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "seeding the language list: " + ex.toString())
            0
        }
    }

    private fun reloadLanguagesIfMissing() {
        // THE SEED RUNS BEFORE "IS ANYTHING MISSING" (2026-12-26). It used to sit after that test, and the test is
        // false on the one path the seed exists for: EngineFinder builds the list the moment a scan lands, so by
        // the time a client speaks nothing is "missing" and the seed was never called. Run 51912827366 on API 36
        // says exactly that - "language eng is not available: list 70, entries for it 1, of them enabled 0, mode 3",
        // 38 s after "Scan finished: 70 languages", with no "seeded" line in the log at all.
        // It is cheap where it matters: after its marker is written it is one prefs read per utterance, and on a
        // phone a person has set up it returns before it touches anything.
        // AN ENGINE THAT WAS INSTALLED AND CHOSEN BEFORE ITS UI EVER OPENED MUST STILL SPEAK (2026-12-26).
        // LangStore.languages is written by the app's own SCREENS: the engine scan fills EngineFinder's lists
        // and nothing else. So a phone that installs Easy Voice, picks it in the system's TTS settings and
        // never opens the app had an EMPTY language list, and every client utterance ended at the language
        // check with "Languge is not supported" - silence with an error attached, for every new user. Found by
        // the emulator harness on API 36 (run 51907716481), where no screen is ever opened: the scan finished
        // with 70 languages 1.5 s before the client's utterance, and the engine still refused it.
        // ONCE PER PHONE, BY ITS OWN MARK. "The list is empty" was the first rule and it was wrong twice over:
        // EngineFinder fills the list the moment a scan lands, and a list whose every entry is CLEARED is empty in
        // effect - rebuildFromScan starts them that way - so the test was false exactly where the seed was needed.
        // The seed now decides for itself from a marker it writes and nothing else writes, so a person's own
        // choices are never touched and nothing is resurrected on a later start (see LangStore.seedIfNeverConfigured).
        // THE SEEDED LIST IS THE LIST TO SERVE, WHETHER OR NOT IT ENABLED ANYTHING (2026-12-26). Run 51917971767:
        // the seed found eng already on ("code:held/off=[eng:1/0]", enabled 0), returned, and the reload below
        // replaced the list with the stored one - whose flags had not been written yet - and 3 s later the entry
        // was off again. -1 means the seed did not decide, and only then is a reload the right thing.
        if (seedLanguagesOnce() >= 0) {
            pushLanguageSets()
            languagesLoaded = true
            return
        }

        val missing = synchronized(LangStore.languages) {
            !languagesLoaded || LangStore.languages.isEmpty()
        }
        if (!missing) return
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "languages missing at point of use - reloading" }
        synchronized(this) { LangStore.loadLanguages(LangStore.prefs(applicationContext)) }
        // e0() ends with s0(); this is that.
        pushLanguageSets()
        languagesLoaded = true
    }

    // ==========================================================================
    //  SYNTHESIS                   AutoTTS onSynthesizeText
    //  The one entry point. Order: reload the list if missing, read the request,
    //  pick the mode, build the chunk list in one of five branches below, then
    //  speakChunk walks the queue.
    // ==========================================================================
    // AN EXCEPTION THROWN OUT OF HERE KILLED THE PROCESS, AND A DEAD PROCESS IS A
    // SILENT PHONE (2026-09-11, owner: "achanak se bolna band ho jata hai").
    //
    // AOSP does not catch anything on this path. SynthesisSpeechItem.playImpl()
    // calls onSynthesizeText directly, SpeechItem.play() calls playImpl, and
    // play() is invoked from a Runnable on SynthHandler -- a plain HandlerThread.
    // An uncaught Throwable there goes to the default handler and takes the whole
    // engine process down. The screen reader's TextToSpeech then loses its
    // binding and stays mute until it is re-initialised, which for the owner is
    // "it suddenly stopped and only a restart fixes it".
    //
    // The body is 570 lines and most of it is NOT inside the one try it already
    // has. That try covers segmentation only; everything before it
    // (reloadLanguagesIfMissing, the foreground check, the params bundle read,
    // which unparcels another app's Bundle) and everything after it
    // (onLoadLanguage, the queue fill, the whole of speakChunk with its
    // loadVoice call, its Bundle copy and its parcelable put) is bare.
    //
    // So the whole method moves into onSynthesizeTextImpl and this wrapper is the
    // net. It converts "the process dies and the phone goes silent" into "this
    // one utterance is dropped", which is the same trade every other fix in this
    // file makes, and it is judged by the same test the owner set for
    // releaseWaitWithoutSpeaking: it can never fire while speech is healthy, so
    // it costs nothing on the happy path and cannot cut an utterance short.
    //
    // Throwable, not Exception, on purpose. The failures that actually reach here
    // are Errors: NoClassDefFoundError from an API above minSdk (two of those
    // were found on 2026-09-10), OutOfMemoryError raised by the JNI guards added
    // the same day, and ArrayIndexOutOfBounds/NPE from the races this session
    // closed. Catching Exception alone would have held none of the first two.
    //
    // The catch does exactly what every other "this utterance cannot speak" exit
    // does: release the parked thread, then finish the callback. Both are
    // idempotent -- finishCallback tests hasFinished, and the wait
    // below rechecks isStopped -- so the normal ending is unaffected.
    override fun onSynthesizeText(request: SynthesisRequest?, callback: SynthesisCallback?) {
        // PERFETTO SEES THE SYNTHESIS NOW (2026-12-26). Until this, the app timed itself
        // into its own log and a system trace showed nothing of the engine at all, so the
        // latency work could only be read afterwards, from a file, on the phone it came
        // from. android.os.Trace is API 18 with no dependency and no cost when nobody is
        // tracing. ONE SECTION PER PHASE, never per character and never per chunk: a trace
        // that adds a call on the hot path is a different program from the one that ships.
        // The sections are EV.synthesize (the utterance, entered below inside the guard),
        // EV.langload and EV.segment.
        mayAwaitEngine.set(true)
        // An utterance is in flight: a background scan does not read an engine
        // now (ScanYield). Its end, below, is the event that lets it go on.
        synthesizingNow = true
        // THE BOOST MOVED INSIDE THE GUARD (owner via main, 2026-12-24). It is a function call sitting on the TTS
        // entry point, and it was outside the try: a Throwable escaping here is the process dying with no voice,
        // on the one method where that is least affordable. Moving it in changes nothing it does - the boost is a
        // priority nudge for the synthesis thread that starts on the delegate call just below, and it still runs
        // before the delegate, in the same order.
        // WHAT IS STILL BEFORE THE GUARD, and why none of it can escape: mayAwaitEngine.set and synthesizingNow
        // are a ThreadLocal write and a field write. Nothing else stands between the platform and the guard.
        try {
            boostSynthesisThread()
            // INSIDE THE GUARD, because INVARIANTS #27 says nothing that can throw stands
            // between the platform and this guard: Trace.beginSection is a framework call,
            // and a Throwable here is a dead process and a screen reader with no voice. The
            // first version of this put the beginSection before the try and the app's own
            // invariant checker caught it on the push.
            traced("EV.synthesize") { onSynthesizeTextImpl(request, callback) }
        } catch (ex: Throwable) {
            EasyVoiceLogger.errorWithStack(EasyVoiceLogger.TAG, "onSynthesizeText failed: " + ex.toString(), ex)
            speakingPkg = null
            synchronized(syncLock) { isStopped = true; syncLock.notifyAll() }
            try { finishCallback(callback) } catch (_: Throwable) {}
        } finally {
            // Every stop counted so far belonged to this utterance (AOSP had it
            // current until now); one counted after this line arrived between
            // utterances, and the next onSynthesizeText asks whose it was.
            synchronized(syncLock) { stopsAtLastEnd = stopsSeen }
            mayAwaitEngine.set(false)
            synthesizingNow = false
            if (ScanYield.hasParked()) onMainThread { ScanYield.speechEnded() }
        }
    }
    // ==========================================================================
    //  THE SCHEDULER IS TOLD WHICH THREADS THE SCREEN READER IS WAITING ON
    //  (owner, 2026-10-07: "Karnal level per ... bahut jyada hi fast").
    //
    //  1. AOSP builds the synthesis thread at THREAD_PRIORITY_DEFAULT
    //     (TextToSpeechService.SynthThread: super(SYNTH_THREAD_NAME,
    //     Process.THREAD_PRIORITY_DEFAULT)), and onSynthesizeText runs on it --
    //     segmentation, detection, the language load and the first speak(). It is
    //     raised to THREAD_PRIORITY_AUDIO, the priority the speak thread already
    //     has, once, the first time this thread enters (the thread lives as long
    //     as the service). A phone busy with something else no longer runs that
    //     work after its own.
    //
    //  2. Android 12+: an ADPF hint session (PerformanceHintManager) for the
    //     synthesis and speak threads. Each utterance reports how long its work
    //     took, from entering onSynthesizeText to the first speak() accepted; the
    //     kernel's scheduler raises those threads' CPU floor (uclamp) when that
    //     is over the target and lowers it again when it is under. The target is
    //     the session's required parameter, not a wait: nothing here waits.
    //     A device that does not support it answers null and nothing changes.
    // ==========================================================================
    private val synthesisThreadBoosted = ThreadLocal<Boolean>()
    @Volatile private var hintSession: Any? = null          // PerformanceHintManager.Session, API 31+
    private var hintSessionTried = false
    private fun boostSynthesisThread() {
        if (synthesisThreadBoosted.get() == true) return
        synthesisThreadBoosted.set(true)
        try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO) } catch (ex: Throwable) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "synthesis thread priority: " + ex.toString())
        }
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S && !hintSessionTried) {
            hintSessionTried = true
            try { hintSession = createHintSession31(intArrayOf(android.os.Process.myTid(), speakThread.threadId)) } catch (ex: Throwable) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "hint session: " + ex.toString())
            }
        }
    }
    @androidx.annotation.RequiresApi(android.os.Build.VERSION_CODES.S)
    private fun createHintSession31(threads: IntArray): Any? {
        val manager = getSystemService<android.os.PerformanceHintManager>() ?: return null
        return manager.createHintSession(threads, HINT_TARGET_NANOS)
    }
    // How long this utterance's work took, up to the first speak() accepted.
    private fun reportSynthesisWork(nanos: Long) {
        val session = hintSession ?: return
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S) return
        try { reportWork31(session, nanos) } catch (_: Throwable) {}
    }
    @androidx.annotation.RequiresApi(android.os.Build.VERSION_CODES.S)
    private fun reportWork31(session: Any, nanos: Long) {
        if (nanos > 0) (session as android.os.PerformanceHintManager.Session).reportActualWorkDuration(nanos)
    }
    // THE CALLBACK ID, IN ONE PLACE (2026-12-25). Four sites in onSynthesizeTextImpl built this
    // string by hand -- the ahead chunk, the ordinary chunk, the Piper chunk and the engine's
    // speak -- and the four were verified IDENTICAL character for character before folding,
    // retry suffix included: the utterance, the generation, the chunk, and "_r<retry>" only
    // when a retry happened. The format is copied verbatim, so each listener still matches the
    // id its own speaker declared. Four copies is how one of them gets changed and the other
    // three stop matching their own listeners, which costs a chunk its end.
    private fun callbackId(utteranceId: String, generation: Int, chunk: Int, retry: Int): String =
        "${utteranceId}_${generation}_${chunk}" + (if (retry > 0) "_r$retry" else "")

    private fun onSynthesizeTextImpl(request: SynthesisRequest?, callback: SynthesisCallback?) {
        val workStart = System.nanoTime()
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "\n-------------------------------\nonSynthesizeText" }
        traced("EV.langload") { reloadLanguagesIfMissing() }
        // The start onCreate asked for, once more if it has not arrived (a
        // volatile read once it has): a screen reader speaking through us means
        // our uid is active, which is when Android allows it.
        if (!keptStarted) keepStarted("utterance")
        if (showNotificationFlag && !isForegroundActive()) {
            if (!foregroundRefused) startForegroundIfPossible()
        } else if (!showNotificationFlag && foregroundStarted) {
            // The flag, not isForegroundActive(): with the switch OFF (the
            // default) that asked the notification service over binder on EVERY
            // utterance (owner, 2026-09-30: "bulane mein der"). Only this service
            // starts its foreground state and a new instance starts without it,
            // so the flag alone is exact.
            // ServiceCompat.stopForeground with STOP_FOREGROUND_REMOVE, the value
            // 1 this once passed by hand.
            stopForegroundNow()
        }
        // THIS utterance's identity, for the rest of this method and for every
        // closure it creates, taken in the SAME monitor entry that resets the
        // flags (owner, 2026-11-04). Separately, a late step of the utterance
        // before (a posted next chunk) could run between the two, find the
        // flags cleared and the generation still its own, and speak.
        // stoppedBeforeStart: an onStop() came after the last utterance ended
        // and before this line -- see stopsSeen. It is answered in speakChunk,
        // at the first chunk, where the callback can be asked (2026-12-25).
        val myGeneration: Int
        val stoppedBeforeStart: Boolean
        val stopsWhenThisBegan: Long
        val stopsAtLastEndWhenThisBegan: Long
        synchronized(syncLock) {
            myGeneration = ++synthesisGeneration
            stoppedBeforeStart = stopsSeen != stopsAtLastEnd
            stopsWhenThisBegan = stopsSeen
            stopsAtLastEndWhenThisBegan = stopsAtLastEnd
            isStopped = false; isFlushed = false
            speakingPkg = null
            // This utterance's own: no sound of ours in the callback yet, and the
            // format it is started with is the keep-alive's until a piece says
            // otherwise.
            callbackDirect = false
            callbackCarriesAudio = false
            callbackRate = 0
            syncLock.notifyAll()
        }
        val rawCharSeq = request?.charSequenceText ?: ""
        val rawText = rawCharSeq.toString()
        requestRate = (request?.speechRate ?: 100) / 100.0f
        requestPitch = (request?.pitch ?: 100) / 100.0f
        requestParams = request?.params
        requestVolume = requestParams?.getFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 0f) ?: 0f; if (requestVolume == 0f) requestVolume = 1.0f
        utteranceId = (request?.params?.getString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID)).toString()
        val trimmedText = rawText.trim()
        if (trimmedText.isEmpty()) {
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Speak text is empty" }
            // NOTHING IS FLUSHED HERE (owner, 2026-10-14: "jo screen reader kar sakta
            // hai vah bhi ham likh rahe hain ... is vajah se thoda delay ho raha hai").
            // A screen reader interrupts with an empty utterance at QUEUE_FLUSH, and
            // AOSP's stopForApp has already run our onStop() for it, which stopped
            // the engine that was speaking. This branch then flushed engines AGAIN
            // with speak("", QUEUE_FLUSH) -- and EVERY engine in the pool, because
            // speakingPkg is cleared when the previous utterance ends, so the
            // 2026-09-17 "only the engine that was speaking" narrowing never applied
            // here. That was one binder call per engine on this thread, before the
            // reader's next utterance could start, plus an empty request queued in
            // every engine. AutoTTS's q0(FALSE) flushes: DELIBERATE DEPARTURE.
            synchronized(chunkQueue) { chunkQueue.clear() }
            synchronized(syncLock) { isStopped = true; isFlushed = true; syncLock.notifyAll() }
            // FINISHED WITHOUT BEING STARTED (owner, 2026-10-14: "aur bhi fast").
            // start() is what makes AOSP build an AudioTrack in this process
            // (PlaybackSynthesisCallback.start -> SynthesisPlaybackQueueItem.run ->
            // BlockingAudioTrack.init: createTrack, stop, release in audioserver)
            // -- for an utterance with no audio. TalkBack's interrupt IS this
            // utterance (FailoverTextToSpeech.stopAll / stopFromTalkBack:
            // speak("", ..., null), no utterance id), on every touch and gesture
            // that cuts speech off. done() alone is AOSP's own path for this
            // ("done() was called before start() call. Treat it as successful
            // synthesis for a client"): a caller that did give an id still gets
            // onDone; no AudioTrack is made. AutoTTS's N starts it: DELIBERATE
            // DEPARTURE.
            // AND IT STAYS A BARE done(), WHICH IS NOW THE ONE EXCEPTION to the rule in
            // finishCallback (2026-12-26). Every other ending tells a client that got no
            // audio by calling error() first; this one must not, because it is not a
            // failure -- it is the screen reader's own interrupt, speak("", ..., null),
            // where the client asked for nothing and an onError would be a failure the
            // reader never had. A client that asked for a FILE does not come through this
            // branch: synthesizeToFile has no interrupt and its text is not empty.
            if (callback?.hasFinished() == false) callback.done()
            return
        }
        // WHOSE WAS THE STOP THAT CAME BETWEEN UTTERANCES (owner, 2026-11-04).
        // An onStop() after the last utterance ended is one of two things, and
        // only this utterance's callback can tell them apart:
        //  * the reader's interrupt of THIS utterance, in the window before our
        //    first line (see stopsSeen): AOSP has called its callback's stop(),
        //    which set STOPPED and told the reader onStop;
        //  * a late stop of the utterance BEFORE, which AOSP still held for a
        //    moment after our onSynthesizeText returned: its callback was
        //    finished, so stop() did nothing, and this one is fresh.
        // THE COUNTER CANNOT ANSWER IT, AND IT USED TO PRETEND TO (2026-12-25).
        // stopsSeen against stopsAtLastEnd is a bare count with no utterance
        // identity: both readings move it while synthesisGeneration still names
        // the PREVIOUS utterance, so even the generation onStop() records
        // (stoppingGeneration) is this one's minus one either way. It says only
        // "a stop landed in the gap", which is the ambiguity itself. Measured,
        // run 51793930889: stops 2/1, the stop a client's shutdown left behind,
        // charged to the utterance that came 14 ms later.
        // AND start() CANNOT BE ASKED HERE, because it takes a rate and at this
        // line no sound of this utterance exists: callbackRate is 0 until the
        // first piece is written, and since 2026-12-23 ("no bare number is a
        // rate") nothing starts a callback at an unknown rate. The guard that
        // used to stand here read that unknown as "stopped", so every late stop
        // of the utterance before dropped this one with no done(), no start()
        // and no error -- and at a debug level, so the log said nothing either.
        // The question is answered in speakChunk, where a track can be opened
        // for it at a rate that is real (probeTrackRate), and the answer is
        // start()'s own return there. This line only records that it must be
        // asked, and says so where a person can read it.
        if (stoppedBeforeStart) {
            EasyVoiceLogger.info(EasyVoiceLogger.TAG, "a stop landed between utterances (stops " + stopsWhenThisBegan +
                ", last balanced at " + stopsAtLastEndWhenThisBegan + "): the callback decides at the first chunk, gen " + myGeneration)
        }
        // The CLD2 tables are re-warmed only for text that will be detected; the
        // empty interrupt above has none (it used to signal the worker too).
        try { nativeRewarmTables() } catch (_: Throwable) {}
        val readingMode = when (modeInt) { 1 -> "dual"; 2 -> "auto"; 3 -> "google"; 4 -> "mix"; 5 -> "multilingual"; else -> "none" }
        val isStripAudioAttr      = stripAudioAttrFlag
        // "Force to use audio accessibility stream" forces OUR attributes only
        // when the screen reader has not asked for that stream itself (owner,
        // 2026-10-15: what the reader does, we do not do again). TalkBack sets
        // USAGE_ASSISTANCE_ACCESSIBILITY + FLAG_LOW_LATENCY on its own client
        // (FailoverTextToSpeech, setAudioAttributes after its engine is up), so
        // every request of its carries them; forcing replaced them with ours,
        // which have no FLAG_LOW_LATENCY, and the engine lost its fast output
        // track. The switch still forces ours for a reader that sends none or
        // another usage, and with strip on (the reader's are removed then).
        val isForceAccessibility  = forceAccessibilityFlag && (isStripAudioAttr || !readerAsksAccessibility(requestParams))
        val fallbacks = fallbacksFor(readingMode)
        val latinFallback = fallbacks.latin
        val nonLatinFallback = fallbacks.nonLatin
        initIsoMaps()
        refreshEnabledLangs()
        val chunks = mutableListOf<TextChunk>()
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Speak: " + EasyVoiceLogger.shape(trimmedText) + " id: " + utteranceId }
        var requestedLang = request?.language ?: ""
        val bypassPrefix = trimmedText.length >= 11 && trimmedText.substring(0, 11) == "[EasyVoice:"
        // PER-APP VOICE (owner, 2026-11-10): the app in front, and the languages
        // set up for it there. Resolved once per utterance. The switch off (the
        // default), no Usage Access, the Test button's own text, or an app with
        // nothing set up leave it null, and then nothing below differs from the
        // path without the feature -- no query runs either.
        val appSetup: LangStore.AppSetup? =
            if (!bypassPrefix && perAppVoiceFlag && perAppSetups.isNotEmpty() && hasUsageAccess(this))
                foregroundAppPackage(this)?.let { perAppSetups[it] }?.takeIf { it.langs.isNotEmpty() }
            else null
        // ONE decision per language for the whole utterance, so a first-chunk
        // load below and the forcing after the split cannot disagree: the app's
        // voice when one is chosen and its engine is one we hold (ready or still
        // starting), else null -- the language's main voice. A dead or
        // uninstalled engine therefore costs the app its own voice, never the
        // speech.
        val appVoiceMemo = HashMap<String, LangStore.AppLangVoice?>()
        // The engine an app's language is read with for THIS utterance while its
        // own engine is away (Invert TTS): (engine, locale). The app's voice
        // keeps naming its own engine, so it is back the moment that engine is.
        val appStandIns = HashMap<String, Pair<String, String>>()
        fun appVoiceForLang(iso3: String): LangStore.AppLangVoice? {
            if (appSetup == null) return null
            if (appVoiceMemo.containsKey(iso3)) return appVoiceMemo[iso3]
            val voice = appSetup.voiceFor(iso3)
            // The stand-in key is built only where a stand-in can be involved:
            // every utterance of an app built it for every language just to
            // remove nothing from an empty cache (owner, 2026-11-20).
            val usable = if (voice == null || !voice.configured()) null
                else if (appEngineUsable(voice.enginePkg)) {
                    if (appStandInCache.isNotEmpty()) appStandInCache.remove(appSetup.pkg + "|" + iso3)
                    voice
                }
                // The app's Invert TTS: its engine is not one we can speak with
                // now (not one we hold, or dead), so another engine that speaks
                // the language takes over. The app's voice is moved to it only
                // when its engine is gone for good (failureIsLasting); otherwise
                // that engine stands in until the app's own is usable again. Not
                // while the startup walk has simply not reached the engine.
                else if (voice.backup && !walkPending(voice.enginePkg)) {
                    val standInKey = appSetup.pkg + "|" + iso3
                    val kept = appStandInCache[standInKey]
                    if (kept != null && appEngineUsable(kept.first)) { appStandIns[iso3] = kept; voice }
                    else {
                        val target = synchronized(this) {
                            findAppBackup(voice.iso3, setOf(normPkg(voice.enginePkg)), voice.enginePkg + " is not available")
                        }
                        if (target == null) { appStandInCache.remove(standInKey); null }
                        else {
                            if (failureIsLasting(voice.enginePkg, FAIL_AWAY)) {
                                appStandInCache.remove(standInKey)
                                setUpAppAlternative(appSetup.pkg, voice, target.first, target.second.toString())
                            } else {
                                val standIn = Pair(target.first, target.second.toString())
                                appStandIns[iso3] = standIn
                                appStandInCache[standInKey] = standIn
                            }
                            voice
                        }
                    }
                }
                else null
            appVoiceMemo[iso3] = usable
            return usable
        }
        // Every language the app reads with its own voice now, routed as the
        // app's and handed to the detector for this utterance. Nothing at all
        // when there is no app setup: applyAppLanguages returns at once unless an
        // earlier utterance left an app's languages in the detector.
        // The same set as the last utterance's is kept AS THE SAME OBJECT, which
        // is how applyAppLanguages knows nothing changed (owner, 2026-11-20).
        // Each language is still decided afresh above: an engine can go away at
        // any moment, and that decision is the only way to notice it.
        val routedNow = if (appSetup == null) emptySet()
            else appSetup.langs.mapNotNullTo(HashSet()) { voice -> if (appVoiceForLang(voice.iso3) != null) voice.iso3 else null }
        if (routedNow != appRoutedLangs) appRoutedLangs = routedNow
        applyAppLanguages(appRoutedLangs)
        // The chunks spoken with an app's voice, and that voice: its rate,
        // volume and pitch are read from it live, as a language's are read from
        // its LangEntry. Filled before the chunks are queued and never changed
        // after, so the speak thread reads it without a lock.
        val appChunkVoices = java.util.IdentityHashMap<TextChunk, LangStore.AppLangVoice>()
        var bypassed = false
        if (bypassPrefix) {
            // limit = 2 (2026-11-11): only the FIRST "]" ends the prefix. A sample
            // sentence that itself holds a "]" made three parts, the test was not
            // recognised and the prefix was read aloud as text.
            val splitParts = trimmedText.split("]", limit = 2).dropLastWhile { it.isEmpty() }
            if (splitParts.size == 2) {
                var forcedEng = ""
                var forcedLoc = ""
                var forcedVariant = ""
                // A fifth field names the app whose voice screen pressed Test:
                // the rate, volume and pitch then come from that app's voice for
                // the language, as they come from the language's own otherwise.
                var testAppPkg = ""
                val innerParts = splitParts[0].substring(1).split(":").dropLastWhile { it.isEmpty() }
                if (innerParts.size == 4 || innerParts.size == 5) {
                    forcedEng     = innerParts[1]
                    forcedLoc     = innerParts[2]
                    forcedVariant = innerParts[3]
                    if (innerParts.size == 5) testAppPkg = innerParts[4]
                    requestedLang      = localeIso3(parseVoiceNameAsLocale(forcedLoc) ?: localeOf(""))
                    EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "FIXED: " + forcedEng + " " + forcedLoc + " " + forcedVariant }
                }
                val stripped = splitParts[1]
                val baseLang: String = run {
                    val loc = forcedLoc
                    if (loc.isBlank()) normalizeLangCode((request?.language ?: "").ifBlank { latinFallback })
                    else try {
                        val localeParts = loc.split("_")
                        val locale: Locale = when (localeParts.size) {
                            1 -> localeOf(localeParts[0])
                            2 -> localeOf(localeParts[0], localeParts[1])
                            else -> if (localeParts[2].isNotEmpty()) localeOf(localeParts[0], localeParts[1], localeParts[2]) else localeOf(localeParts[0], localeParts[1])
                        }
                        val iso3 = locale.getISO3Language()
                        when {
                            // The Chinese fold is IsoCodes.foldChinese's, once for the whole app (2026-12-25).
                            iso3.isEmpty() -> latinFallback
                            else -> IsoCodes.foldChinese(iso3)
                        }
                    } catch (_: Exception) { latinFallback }
                }
                if (stripped.isNotEmpty()) {
                    val testChunk = TextChunk(stripped, baseLang,
                        forcedEngine = forcedEng.ifEmpty { null },
                        forcedLocale = forcedLoc.ifEmpty { null },
                        forcedVariant = forcedVariant.ifEmpty { null })
                    chunks.add(testChunk)
                    if (testAppPkg.isNotEmpty()) {
                        val testVoice = perAppSetups[testAppPkg]?.voiceFor(iso3OfCode(baseLang))
                        if (testVoice != null) appChunkVoices[testChunk] = testVoice
                    }
                }
                bypassed = true
            }
        }
        val forceGoogle = readingMode == "google"
        val effectiveMode = when {
            (requestedLang == "zxx" && readingMode != "dual") || readingMode == "auto" || readingMode == "google" -> "auto"
            readingMode == "dual" -> "dual"
            readingMode == "mix" -> "mix"
            readingMode == "multilingual" -> "multilingual"
            else -> "none"
        }
        android.os.Trace.beginSection("EV.segment")
        try {
        if (!bypassed) when (effectiveMode) {
            "none" -> {
                val noneLang = normalizeLangCode(request?.language ?: latinFallback)
                chunks.add(TextChunk(trimmedText, noneLang))
                    }

            // ==========================================================================
            //  branch: MIXED               spans, then segment, then detect each run
            // ==========================================================================
            "mix" -> {
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Mixed mode" }
                val localeChunks = splitByLocaleSpans(rawCharSeq, rawText)
                val quick = quickCharacterFlag
                val autoModeF = fallbacks.autoIso3
                val runLangMemo = RunLangMemo()
                // The segmenter's settings, handed to the core only when they
                // changed (tellCoreReading).
                tellCoreReading(latinFallback, nonLatinFallback, "mix", requestedLang, detect = true, singleStops = quick)
                val joiner = ChunkJoiner(chunks)
                for (spanChunk in localeChunks) {
                    if (isFlushed) break
                    if (!spanChunk.lang.equals("unknown", ignoreCase = true) && spanChunk.lang != "") {
                        // THE SPAN'S LANGUAGE, AS THE LIST KEYS IT (2026-11-11). A
                        // LocaleSpan names its language with the locale's two-letter
                        // code ("hi"); the language list, the engines and
                        // appRoutedLangs are keyed by three ("hin"). The check below
                        // compared the two-letter code with that list (AutoTTS's
                        // Q(e0.b()) does the same), so it never matched and EVERY
                        // span was read in the auto-mode language, whatever it said.
                        val spanLang = iso3OfCode(spanChunk.lang.lowercase())
                        val resolved = if (hasEngineForLang(spanLang)) spanLang else autoModeF
                        joiner.separate(TextChunk(spanChunk.text, resolved))
                    } else {
                        val chunkOutput = PortDirect.records(spanChunk.text)
                        forEachRecord(chunkOutput) { at, n ->
                            if (n >= 4) {
                                // AutoTTS branches on the type d0.t RESOLVED, never on what
                                // the text looks like. A type of 3, 4 or 5 survives only when
                                // that mode int is 3 ("Specific language"), and the caller
                                // then maps 3 -> K, 4 -> M, 5 -> O -- which is already the
                                // language the segmenter put in this chunk. Types 0, 1 and 2
                                // all go to clsCLD2.e, and modes 1 and 2 rely on that: the
                                // segment was re-typed so it MERGES with the Latin or the
                                // non-Latin run and is detected together with it.
                                val spanMixType = fieldInt(chunkOutput[at]) ?: 0
                                if (spanMixType == 3 || spanMixType == 4 || spanMixType == 5) {
                                    joiner.separate(TextChunk(chunkOutput[at + 3], iso3OfCode(normalizeLangCode(chunkOutput[at + 2]))))
                                } else {
                                    forEachDetectedRun(chunkOutput, at, n, quick) { lang, latin, text ->
                                        joiner.detected(text, detectedLangOf(lang, latin, latinFallback, nonLatinFallback, runLangMemo))
                                    }
                                }
                            }
                        }
                    }
                }
                if (chunks.isNotEmpty()) {
                    val firstLang = iso3OfCode(chunks[0].lang)
                    EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "language: " + firstLang }
                    EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "engine: " + LangStore.engineFor(firstLang, modeInt) }
                    if (appVoiceForLang(firstLang) == null && !preflightLanguage(firstLang)) {
                        EasyVoiceLogger.error(EasyVoiceLogger.TAG,
                            // 5.7.7.26 fixed AutoTTS's "Languge" typo at seven of its
                            // nine sites and left it at two: the mix preflight (line
                            // 1962 of the noexc decompile) and the auto/Google one
                            // (1677). Those two are these two.
                            "Language is not supported: " + firstLang + ", text: " + chunks[0].text)
                        finishCallback(callback)
                        return
                    }
                }
            }

            // ==========================================================================
            //  branch: MULTILINGUAL        as mixed, but a locale span with an engine wins
            // ==========================================================================
            "multilingual" -> {
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Multilingual mode" }
                val localeChunks = splitByLocaleSpans(rawCharSeq, rawText)
                val quick = quickCharacterFlag
                val runLangMemo = RunLangMemo()
                tellCoreReading(latinFallback, nonLatinFallback, "mix", requestedLang, detect = true, singleStops = quick)
                val joiner = ChunkJoiner(chunks)
                for (spanChunk in localeChunks) {
                    if (isFlushed) break
                    // the span's language as the list keys it: see the mix branch
                    val spanLang = if (spanChunk.lang.equals("unknown", ignoreCase = true)) "" else iso3OfCode(spanChunk.lang.lowercase())
                    if (spanLang.isNotEmpty() && hasEngineForLang(spanLang)) {
                        joiner.separate(TextChunk(spanChunk.text, spanLang))
                    } else {
                        val chunkOutput = PortDirect.records(spanChunk.text)
                        forEachRecord(chunkOutput) { at, n ->
                            if (n < 4) return@forEachRecord
                            // Same branch as mixed above, and for the same reason.
                            val spanMixType = fieldInt(chunkOutput[at]) ?: 0
                            if (spanMixType == 3 || spanMixType == 4 || spanMixType == 5) {
                                joiner.separate(TextChunk(chunkOutput[at + 3], iso3OfCode(normalizeLangCode(chunkOutput[at + 2]))))
                            } else {
                                forEachDetectedRun(chunkOutput, at, n, quick) { lang, latin, text ->
                                    joiner.detected(text, detectedLangOf(lang, latin, latinFallback, nonLatinFallback, runLangMemo))
                                }
                            }
                        }
                    }
                }
                if (chunks.isEmpty()) {
                    EasyVoiceLogger.error(EasyVoiceLogger.TAG, "lstLanString is empty!")
                    finishCallback(callback)
                    return
                }
                if (appVoiceForLang(iso3OfCode(chunks[0].lang)) == null && !preflightLanguage(chunks[0].lang)) {
                    EasyVoiceLogger.error(EasyVoiceLogger.TAG,
                        "Language is not supported: " + chunks[0].lang + ", text: " + chunks[0].text)
                    finishCallback(callback)
                    return
                }
            }

            // ==========================================================================
            //  branch: DUAL                no detection at all -- the segment TYPE picks it
            // ==========================================================================
            "dual" -> {
                run {
                    EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Dual mode" }
                    tellCoreReading(latinFallback, nonLatinFallback, "dual", requestedLang, detect = false, singleStops = false)
                    val chunkOutput = PortDirect.records(trimmedText)
                    forEachRecord(chunkOutput) { at, n ->
                        if (n == 4) {
                            val resolved = normalizeLangCode(chunkOutput[at + 2])
                            chunks.add(TextChunk(chunkOutput[at + 3], resolved, typeCode = fieldInt(chunkOutput[at]) ?: 0))
                        }
                    }
                    val segmenterEmpty = chunks.isEmpty()
                    if (segmenterEmpty) {
                        chunks.add(TextChunk(trimmedText, requestedLang.ifEmpty { latinFallback }))
                    }
                    if (!segmenterEmpty) {
                        val preflight = when (chunks[0].typeCode) {
                            1 -> "eng"
                            2 -> dualLang
                            3 -> numberSpecificLang
                            4 -> puncSpecificLang
                            5 -> emojiSpecificLang
                            else -> ""
                        }
                        if (preflight.isNotEmpty()) {
                            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "language: " + preflight }
                            if (appVoiceForLang(iso3OfCode(preflight)) == null && !preflightLanguage(preflight)) {
                                EasyVoiceLogger.error(EasyVoiceLogger.TAG,
                                    "Language is not supported: " + preflight + ", text: " + chunks[0].text)
                                finishCallback(callback)
                                return
                            }
                        }
                    }
                }
            }
            else -> {
                val autoModeF = iso3OfCode(autoLang)
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Auto mode || Google mode" }
                val localeChunks = splitByLocaleSpans(rawCharSeq, rawText)
                for (spanChunk in localeChunks) {
                    if (isFlushed) break
                    val detected = if (spanChunk.lang.equals("unknown", ignoreCase = true)) {
                        // 5.7.7.26 adds a third step here: when the span carries no
                        // language of its own AND the main detector still says
                        // unknown, the aggregate detector gets a turn. Both are in
                        // detectWindowThenAggregate, in one crossing.
                        val rawDetected = detectWindowThenAggregate(spanChunk.text, latinFallback, nonLatinFallback)
                        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Cld2: " + rawDetected + " " + EasyVoiceLogger.shape(spanChunk.text) }
                        // THE WHOLE CODE, NOT ITS FIRST TWO LETTERS (owner, 2026-10-16:
                        // "sabhi mod mein"). AutoTTS cut every answer to two letters to
                        // drop a subtag (zh-Hant, sr-ME, xx-Olck), and that also cut a
                        // three-letter language into a different one: fil (Filipino) into
                        // fi (Finnish), kok (Konkani) into ko (Korean), sat (Santali) into
                        // sa (Sanskrit), new (Newari) into ne (Nepali). toIso3 below already
                        // drops a subtag itself (normalizeTag cuts at '-' or '_'), so the
                        // two-letter answers and the subtagged ones resolve exactly as
                        // before. DELIBERATE DEPARTURE.
                        rawDetected
                    } else spanChunk.lang
                    var resolved = IsoCodes.toIso3(detected) ?: autoModeF
                    // The app in front's own language (per-app voice) needs no
                    // engine in the main setup.
                    if (!appRoutesLanguage(resolved)) {
                        val engAuto = LangStore.engineFor(resolved, modeInt)
                        if (engAuto.isEmpty() || engAuto == "Disable") resolved = autoModeF
                    }
                    chunks.add(TextChunk(spanChunk.text, resolved))
                }
                // Not after an interrupt: see preflightLanguage. A first chunk the
                // app in front reads with its own voice is loaded by speakChunk
                // (the forced load), as in the other branches.
                if (chunks.isNotEmpty() && !isStopped && !isFlushed && appVoiceForLang(iso3OfCode(chunks[0].lang)) == null) {
                    val firstLoad = onLoadLanguage(chunks[0].lang, "", "")
                    EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "load " + firstLoad }
                    if (firstLoad == TextToSpeech.LANG_MISSING_DATA || firstLoad == TextToSpeech.LANG_NOT_SUPPORTED) {
                        // The second surviving "Languge" -- see the mix branch above.
                        EasyVoiceLogger.error(EasyVoiceLogger.TAG,
                            "Language is not supported: " + chunks[0].lang + ", text: " + chunks[0].text)
                        finishCallback(callback)
                        return
                    }
                }
            }
        }
        } catch (ex: Exception) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Synthesis ended with error: " + ex.message)
            finishCallback(callback)
            return
        } finally {
            // However the phase ends -- and the refusals inside it return -- the section
            // ends here. An unbalanced beginSection corrupts the thread's trace, which is
            // worse than no trace at all.
            android.os.Trace.endSection()
        }
        if (forceGoogle && !bypassed) { chunks.forEach { it.forcedEngine = EngineFinder.builtInEngine } }
        // A language the app in front has its own voice for is read with it:
        // the chunk carries the app's engine, voice and variant (the same forced
        // load the Test button uses), and its rate, volume and pitch come from
        // the app's voice. The language is the one speakChunk speaks it as.
        if (appSetup != null) for (chunk in chunks) {
            val appLang = effectiveLangOf(chunk)
            val voice = appVoiceForLang(appLang) ?: continue
            val standIn = appStandIns[appLang]
            chunk.forcedEngine = standIn?.first ?: voice.enginePkg
            chunk.forcedLocale = standIn?.second ?: voice.localeTag
            chunk.forcedVariant = if (standIn != null) "*Default" else voice.variant
            appChunkVoices[chunk] = voice
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "app " + appSetup.pkg + ": " + appLang + " -> " + voice.enginePkg + " " + voice.localeTag + " " + voice.variant }
        }
        var firstChunkForced = false
        if (chunks.isNotEmpty()) {
            firstChunkForced = (bypassed || appChunkVoices.containsKey(chunks[0])) && (chunks[0].forcedEngine != null || chunks[0].forcedLocale != null)
            if (!firstChunkForced && (bypassed || effectiveMode == "none") && !isStopped && !isFlushed) {
                val requestLang = request?.language ?: ""
                val firstLangLoad = onLoadLanguage(requestLang, request?.country ?: "", request?.variant ?: "")
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "load " + firstLangLoad }
                if (firstLangLoad == TextToSpeech.LANG_NOT_SUPPORTED || firstLangLoad == TextToSpeech.LANG_MISSING_DATA) {
                    EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Language is not supported: " + requestLang + ", " + EasyVoiceLogger.shape(chunks[0].text))
                    finishCallback(callback)
                    return
                }
            }
        }
        val sysRate  = requestRate
        val sysPitch = requestPitch
        synchronized(chunkQueue) {
            chunkQueue.clear()
            chunkQueue.addAll(chunks.mapIndexed { chunkIdx, queued -> (chunkIdx + 1) to queued })
        }

        // ==========================================================================
        //  THE SPEAK LOOP
        //  Rate, pitch and volume are each the system request times the per-language
        //  setting. onDone arrives on a BINDER thread and posts the next chunk to the
        //  speak thread, because the next step may create or shut down a TextToSpeech.
        // ==========================================================================
        // DELIBERATE DEPARTURE, and the fix for "beech mein TTS ruk jata hai,
        // force stop karne ke baad phir chalta hai" (owner, 2026-09-03).
        //
        // onSynthesizeText ends by parking THE SCREEN READER'S ONE synthesis
        // thread on syncLock until a callback sets isStopped or isFlushed. Both
        // are set to false at the top of every utterance, so the wait is only
        // ever released by an engine that has actually been handed the text.
        // Every exit from speakChunk that does NOT reach speak() therefore has
        // to release it by hand. The `isStopped || isFlushed` returns are safe
        // because whoever set the flag already notified; these three were not:
        //
        //   engineIndex = -1 ("TTS is not ready") is set whenever no wrapper
        //   matches the package in state 2 -- which is exactly what restoreEngine
        //   leaves behind while an engine re-initialises after a failed
        //   setLanguage. The NEXT utterance then hit "mTTSIndex out of range",
        //   logged it, finished the callback and returned... into the wait, with
        //   both flags false, no speak() issued, no callback coming, and
        //   speakingPkg null so onEngineProcessGone could not match either. The
        //   thread parked for ever, and since a screen reader has ONE synthesis
        //   thread the whole device went silent until our process was killed.
        //
        // AutoTTS does not hang here, and not because it releases anything: its
        // two guards (noexc:2074 and :2176) are inline in onSynthesizeText and
        // `return` from the METHOD, so the wait is never entered. Ours is a
        // shared local fun used for the first chunk AND for the next-chunk step,
        // where `return` only leaves speakChunk. The hang is our refactor's, not
        // AutoTTS's, which is why fixing it is not a parity break.
        fun releaseWaitWithoutSpeaking(why: String) {
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "unlockSynthesis: " + why }
            // The flag BEFORE the done(), as endSynthesis does: on the speak thread
            // a done() first could let the keep-alive start the callback after it.
            synchronized(syncLock) { isStopped = true; syncLock.notifyAll() }
            finishCallback(callback)
        }
        // The app's voice a chunk is spoken with, or null: the language's main
        // voice, and the whole path exactly as it is without per-app voice.
        fun appVoiceOf(chunk: TextChunk): LangStore.AppLangVoice? =
            if (appChunkVoices.isEmpty()) null else appChunkVoices[chunk]
        // THE NEXT CHUNK'S LANGUAGE IS LOADED WHILE THIS ONE IS STILL SPEAKING
        // (owner, 2026-09-16: "alag-alag bhashaen read karne ke liye jo TTS change
        // hote hain to vah time thoda lagata hai ... switching bahut fast honi
        // chahie").
        //
        // WHERE THE TIME WENT, read out of AOSP rather than guessed. The whole
        // chain after chunk N's audio stops was serial:
        //     onDone (binder) -> post to the main looper -> onLoadLanguage(N+1)
        //     -> loadVoice -> setLanguage/setVoice -> speak()
        // and `TextToSpeech.setLanguage` is FOUR blocking binder round trips:
        //     service.isLanguageAvailable(...)
        //     service.getDefaultVoiceNameFor(...)
        //     service.loadVoice(...)
        //     getVoice(service, voiceName)   <-- a FULL service.getVoices() marshal
        // The last one is the engine's entire voice set -- hundreds of Voice
        // objects for Google TTS -- and it exists only so getLanguage() reports the
        // right locale afterwards, which nothing in this app reads. It cannot be
        // removed from inside the framework, so the only lever is WHEN it runs.
        //
        // IT IS SAFE TO RUN IT EARLY, and that is AOSP's own contract rather than a
        // hope. TextToSpeechService.Stub.loadVoice and loadLanguage both enqueue at
        // **QUEUE_ADD**; only QUEUE_FLUSH calls stopForApp. And isLanguageAvailable
        // and getDefaultVoiceNameFor are plain binder methods answered off the
        // binder thread pool, never touching SynthHandler. So nothing on this path
        // can flush, stop or delay an utterance already playing -- on this engine or
        // any other.
        //
        // IT RUNS ON THE ENGINE THAT IS SPEAKING TOO (owner, 2026-10-01: Hindi and
        // Gujarati both on one engine paid the four calls after every switch). It
        // used to stop at a different engine, because loadVoice restored the
        // engine whenever setLanguage failed and a restore shuts the client down,
        // which would have cut the chunk it was playing. That is no longer so:
        // setLanguageFailed / setVoiceFailed KEEP a client that is connected and
        // bound to its own engine, and only clientIsDead shuts one down -- when
        // getVoices answers null (no connection) or the client was re-bound, i.e.
        // the engine is already gone and so is the chunk it was playing. And
        // speakChunk never speaks through a re-bound client, so "playing and
        // re-bound" cannot happen. Proof: tools/verify/prefetch/run.sh lifts the
        // whole loadVoice family and runs it in the old order and this one against
        // an AOSP-shaped engine: 200,000 scenarios x logging off/on, every chunk
        // spoken with the same engine, language and voice, none cut, every
        // wrapper / restore / recover the same. Negative tests: an engine that
        // applied a load to the playing utterance, and setLanguageFailed shutting
        // a live client down, are both caught.
        //
        // The result is REMEMBERED, not just the fact of loading, so onDone's three
        // branches keep every check they had -- including LANG_NOT_SUPPORTED and its
        // release of the parked thread. They ask `loadOrPrefetched`, which answers
        // from the prefetch only when it was for the same language.
        var prefetchedLang = ""
        var prefetchedResult = 0
        // The chunk whose APP voice the prefetch loaded (prefetchAppVoice), or
        // null. The same one slot as prefetchedLang: at most one of the two is
        // set, and only ever for the chunk at the head of the queue.
        var prefetchedApp: TextChunk? = null
        // A prefetch that ran while the engine was still starting found no
        // client (engineIndex -1). Its answer is not reused: the chunk loads
        // again, now able to wait for that engine, instead of being dropped.
        var prefetchedReady = false
        fun loadOrPrefetched(lang: String): Int {
            if (prefetchedLang == lang && prefetchedReady) { val cached = prefetchedResult; prefetchedLang = ""; return cached }
            prefetchedLang = ""
            mayAwaitEngine.set(true)
            try { return onLoadLanguage(lang, "", "") } finally { mayAwaitEngine.set(false) }
        }
        // Runs on the SPEAK THREAD, posted from onStart -- never on the binder thread
        // the callback arrives on, for the same reason onDone posts: this can
        // construct or shut down a TextToSpeech and that must not happen inside an
        // engine callback.
        // AN APP'S OWN VOICE IS LOADED AHEAD TOO (owner, 2026-11-19: "kisi
        // application ke liye ... language aur voice setup kar rakhe ... swiping
        // mein ... system mein ... turant bolane lag jata hai, to aisa nahin ho
        // raha hai, thoda time lagata hai"). Until now a chunk read with an app's
        // voice was loaded only when its turn came (speakChunk's forced load):
        // after the chunk before it had ENDED, the load ran -- setVoice or
        // setLanguage, binder calls and the engine's own load queued in front of
        // the speech -- and only then the speak; and such a chunk could never be
        // queued ahead on the engine that was speaking. So an app's text was read
        // in pieces with a gap at every change of voice, where the same text
        // without the app's voices ran on. This is that same forced load (the
        // same engine, locale, variant, exact), made while the chunk before is
        // still being heard -- the language prefetch's reason and AOSP's
        // guarantee: a load only changes the client's own params and queues the
        // engine's load at QUEUE_ADD, behind what is playing, so the chunk on the
        // speaker is untouched (tools/verify/prefetch proves app loads too).
        // Under the service's monitor and not for an utterance that has ended,
        // as the language prefetch's load is (loadLanguage): a reader's
        // setLanguage on a binder thread cannot interleave with it. It does not
        // wait for an engine that is still starting -- that chunk's own load in
        // speakChunk does, as before.
        fun prefetchAppVoice(next: TextChunk) {
            val engine = next.forcedEngine ?: return
            try {
                val forcedLocale = parseVoiceNameAsLocale(next.forcedLocale ?: "") ?: localeOf("")
                // Written as "live", not as the commit's "!= ... false" line: that
                // line is the one tools/check/selftest.sh breaks to wake #30, and
                // a twin of it here took the hit instead (2026-11-19).
                val loaded = synchronized(this) {
                    val live = myGeneration == synthesisGeneration && !isStopped && !isFlushed
                    if (live) loadVoice(engine, forcedLocale, next.forcedVariant ?: "", false, exact = true)
                    live
                }
                if (!loaded) return
                prefetchedReady = engineIndex >= 0 || inAppChosen()
                prefetchedApp = next
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "prefetch app voice " + next.forcedLocale + " " + next.forcedVariant + " on " + engine + " ready=" + prefetchedReady }
            } catch (ex: Throwable) {
                prefetchedApp = null
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "prefetch failed for an app voice on " + engine + ": " + ex.toString())
            }
        }
        fun prefetchNextLanguage() {
            if (myGeneration != synthesisGeneration) return
            if (isStopped || isFlushed) return
            if (prefetchedLang.isNotEmpty() || prefetchedApp != null) return
            val next = synchronized(chunkQueue) { chunkQueue.firstOrNull()?.second } ?: return
            // An app's own voice: its own load, not the language's main voice.
            if (appVoiceOf(next) != null) { prefetchAppVoice(next); return }
            // The same three branches onDone resolves the next language with, and
            // they must stay the same three: this only decides WHEN the load runs.
            val lang = if (modeInt == 1) dualLoadLang(next.typeCode) else next.iso3()
            if (lang.isEmpty()) return
            // NEVER INTO ANOTHER ENGINE'S SENTENCE (2026-12-24, his 1215 log at 08:56:29.836). This prefetch loads the
            // NEXT chunk's language while the current one is still playing - which is right when the next chunk goes
            // to the SAME engine, and wrong when it goes to another: the load is a setVoice and a setLanguage into
            // that engine from inside someone else's utterance, and it was the FIRST thing we ever did to Google in
            // that session. A different engine waits for its own turn: the next utterance's load starts the moment
            // this one ends (onDone -> speakChunk), so nothing is lost but the overlap.
            val speaking = speakingPkg
            if (speaking != null && !isSameEnginePkg(LangStore.engineFor(lang, modeInt), speaking)) {
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "prefetch " + lang + " waits: " + speaking + " is still speaking, and that load belongs to another engine" }
                return
            }
            // loadLanguage(needEngine = true) finds "no engine" in the same lookup
            // the load uses and answers null (owner, 2026-10-06: one, not two).
            try {
                val stale = { myGeneration != synthesisGeneration || isStopped || isFlushed }
                prefetchedResult = loadLanguage(lang, "", "", true, stale) ?: return
                prefetchedReady = engineIndex >= 0 || inAppChosen()
                prefetchedLang = lang
                // The number is the language's availability in Easy Voice's own
                // list, not the engine's answer: a load the engine refused still
                // reads 0 (owner's log, 2026-11-25), so the refusal is named here.
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) {
                    val w = enginePool.getOrNull(engineIndex)
                    "prefetch " + lang + " on " + w?.rawPkg + " = " + prefetchedResult +
                        (if (w != null && w.refusedIso3 != null && w.refusedIso3 == iso3OfCode(lang)) " -- but the engine refused this language" else "")
                }
            } catch (ex: Throwable) {
                prefetchedLang = ""
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "prefetch failed for " + lang + ": " + ex.toString())
            }
        }
        // THE CHUNK BEING SPOKEN, KEPT SO A FAILING ENGINE CAN HAND IT OVER (owner,
        // 2026-09-23: "usi dauran ... turant usi kshan per"). When the engine the
        // chunk went to fails it -- onError, speak() failing, its process dying,
        // its client re-bound elsewhere, or no client at all -- the same chunk is
        // put back at the head of the queue and spoken again on the engine
        // switchToAlternative chooses, which also updates the setting. Every
        // engine that failed this utterance is excluded from the search, so it
        // always ends; the id gets a retry suffix, so a late callback from the
        // failed engine cannot match the new attempt.
        var currentPair: Pair<Int, TextChunk>? = null
        var currentPairFirst = false
        var currentPairLang = ""
        var retryCount = 0
        val failedThisUtterance = HashSet<String>()
        lateinit var speakChunkRef: (Boolean) -> Unit
        fun retryChunkElsewhere(failedRawPkg: String, why: String, kind: Int): Boolean {
            if (myGeneration != synthesisGeneration || isStopped || isFlushed) return false
            if (bypassed) return false
            val pair = currentPair ?: return false
            // A chunk spoken with an app's own voice follows THAT voice's Backup
            // TTS, and the engine taking over is set up for the app -- never the
            // language's main setup (switchToAlternative rewrites that).
            val appVoice = appVoiceOf(pair.second)
            if (appVoice != null) {
                if (!appVoice.backup || failedRawPkg.isEmpty() || appSetup == null) return false
                failedThisUtterance.add(normPkg(failedRawPkg))
                val target = synchronized(this) { findAppBackup(appVoice.iso3, failedThisUtterance, why) } ?: return false
                val loc = target.second.toString()
                // The app's voice moves only when ITS engine failed for good (see
                // failureIsLasting); a stand-in failing leaves it naming its own.
                if (!walkPending(failedRawPkg) && isSameEnginePkg(appVoice.enginePkg, failedRawPkg) &&
                    failureIsLasting(failedRawPkg, kind)) {
                    appStandInCache.remove(appSetup.pkg + "|" + appVoice.iso3)
                    setUpAppAlternative(appSetup.pkg, appVoice, target.first, loc)
                } else appStandInCache[appSetup.pkg + "|" + appVoice.iso3] = Pair(target.first, loc)
                // This chunk and every later one with this voice go to the engine
                // that took over (the chunks carry the engine they load).
                pair.second.forcedEngine = target.first; pair.second.forcedLocale = loc; pair.second.forcedVariant = "*Default"
                synchronized(chunkQueue) {
                    for (queued in chunkQueue) if (appVoiceOf(queued.second) === appVoice) {
                        queued.second.forcedEngine = target.first; queued.second.forcedLocale = loc; queued.second.forcedVariant = "*Default"
                    }
                }
                // Both prefetches are "the last load", and neither is one now:
                // this retry loads elsewhere, and the chunks behind it with this
                // voice now name the engine that took over.
                prefetchedLang = ""
                prefetchedApp = null
                retryCount++
                // Back at the head only while this utterance is the current one:
                // the queue is shared, and the engine search above can take long
                // enough for the reader to have moved on (see cancelAhead).
                synchronized(chunkQueue) { if (myGeneration == synthesisGeneration) chunkQueue.add(0, pair) }
                speakChunkRef(currentPairFirst)
                return true
            }
            if (!backupFor(currentPairLang)) return false
            if (currentPairLang.isEmpty() || failedRawPkg.isEmpty()) return false
            failedThisUtterance.add(normPkg(failedRawPkg))
            synchronized(this) {
                switchToAlternative(currentPairLang, failedThisUtterance, mayMoveSetting(currentPairLang, failedRawPkg, kind), why)
            } ?: return false
            // A prefetch is "the last load", and it is only reusable while it still
            // is: switchToAlternative has just loaded this chunk's language on
            // another engine and moved engineIndex there. Kept, the next chunk would
            // be spoken (or queued ahead) on the engine this retry chose, with the
            // language loaded on a different one. Dropped, the next chunk loads
            // again -- and the retry's own speak() starts that load at once. The
            // same for an app's voice loaded ahead (prefetchAppVoice).
            prefetchedLang = ""
            prefetchedApp = null
            retryCount++
            synchronized(chunkQueue) { if (myGeneration == synthesisGeneration) chunkQueue.add(0, pair) }
            speakChunkRef(currentPairFirst)
            return true
        }
        // ==========================================================================
        //  THE NEXT CHUNK, ALREADY IN THE ENGINE'S QUEUE (owner, 2026-10-01: "court
        //  mein jo donon chijen ... properli test ... simulator bhi aap banaa sakte
        //  hain ... complete karke kariye").
        //
        //  When the next chunk goes to the SAME engine that is speaking now, it is
        //  handed to that engine with QUEUE_ADD while this one plays, instead of
        //  after onDone. AOSP's TextToSpeechService runs a queued item's synthesis
        //  while the one before it is still playing (its playback queue holds about
        //  half a second of audio), so the engine's own time to first audio -- and
        //  our onDone -> post -> speak round trip -- is no longer a gap between the
        //  chunks. The request is built exactly as speakChunk would build it then:
        //  the client's rate and pitch live in its mParams, which speak() copies,
        //  so setting them for the next chunk does not touch the one playing.
        //
        //  It is done only when onDone would have spoken it with nothing in
        //  between: the language it needs is already loaded by the prefetch (with
        //  an answer that is not "not supported"), that load put engineIndex on the
        //  engine now speaking, and the client is live and bound to it. Anything
        //  else is left to onDone, as before.
        //
        //  EVERY WAY BACK:
        //  - onDone of the chunk in front: the queued one becomes the current one
        //    (promote) -- its listener alone on the client, as speakChunk leaves it.
        //  - the chunk in front FAILS (onError): the queued one is stopped at once
        //    and taken back (cancelAhead) before the error is handled, so the error
        //    path sees exactly the queue it saw before.
        //  - the engine DIES: the queued one died with it; taken back, then the
        //    retry as before.
        //  - the queued one fails before its turn (an engine can report an error
        //    without starting): held, and handled when the chunk in front is done.
        //  - an interrupt flushes the engine, which takes both.
        //  tools/verify/speakpipe/run.sh drives the real code against an
        //  AOSP-shaped engine and compares it with the code before this.
        // ==========================================================================
        class AheadChunk(val pair: Pair<Int, TextChunk>, val wrapper: EngineWrapper, val lang: String,
                         val savedCounter: Int, val savedPrefetchLang: String, val savedPrefetchResult: Int,
                         val savedPrefetchApp: TextChunk?) {
            lateinit var listener: UtteranceProgressListener
            var handOver: (Int, String) -> Unit = { _, _ -> }
            // A Piper chunk queued ahead (queuePiperAhead): its request, held by
            // PiperEngine until promote lets it play. null for an engine's chunk.
            var piperRequest: PiperEngine.Request? = null
            @Volatile var takenBack = false
            private var promoted = false
            private var failure: Pair<Int, String>? = null
            @Synchronized fun deferFailure(code: Int, n: String): Boolean {
                if (promoted) return false
                failure = Pair(code, n); return true
            }
            @Synchronized fun takeTurn(): Pair<Int, String>? { promoted = true; return failure }
        }
        val ahead = java.util.concurrent.atomic.AtomicReference<AheadChunk?>(null)
        // A CHUNK BETWEEN THE QUEUE AND `ahead` (2026-12-16). queueNextAhead and
        // queuePiperAhead take the next chunk off chunkQueue and publish it in
        // `ahead` only after building its listener and parameters. In between
        // the queue is empty and nothing is ahead, and onDone's binder-thread
        // ending read exactly that as "no more text": it ended the utterance,
        // the chunk being queued was taken back after the end, and the rest of
        // the text was never spoken (found by the JVM torture test: Gujarati
        // then Hindi on one engine, the Hindi lost). Set with the pop and
        // cleared with the publish, both under chunkQueue's monitor; onDone
        // reads it under the same monitor and, while a hand-over is in flight,
        // leaves the step to the speak thread, which runs after the hand-over.
        var handingAhead = false
        var currentListener: UtteranceProgressListener? = null
        lateinit var queueNextAheadRef: () -> Unit
        // Puts the queued chunk back where it was, as if it had never been queued:
        // at the head of chunkQueue, with the counter and the prefetch it used.
        fun cancelAhead(stopEngine: Boolean) {
            // Taken out of `ahead` and put back at the head of the queue, with
            // the counter it used, in one step, so onDone's ending never finds
            // the chunk in neither place -- and only while this utterance is
            // still the current one. The queue and the counter are shared: once
            // the next utterance has begun they are its own, and a hand-over
            // whose commit failed after an interrupt put this utterance's chunk
            // in front of the next one's (the next element read with a piece of
            // the last). The next utterance takes its generation before it
            // clears and fills the queue under this same monitor, so a chunk
            // put back here is either cleared by it or not put back at all.
            val queued = synchronized(chunkQueue) {
                ahead.getAndSet(null)?.also {
                    if (myGeneration == synthesisGeneration) { chunkQueue.add(0, it.pair); chunkCounter = it.savedCounter }
                }
            } ?: return
            queued.takenBack = true
            val piper = queued.piperRequest
            if (piper != null) {
                // A Piper chunk: that one request is dropped (its inference ended,
                // nothing of it heard); the utterance's other chunks go on.
                try { PiperEngine.cancel(piper) } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "take-back of the queued Piper chunk: " + ex.toString()) }
            } else {
                if (stopEngine) {
                    try { queued.wrapper.tts?.stop() } catch (ex: Exception) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "stop of the queued chunk: " + ex.toString()) }
                }
                try { queued.wrapper.tts?.setOnUtteranceProgressListener(currentListener) } catch (_: Exception) {}
            }
            prefetchedLang = queued.savedPrefetchLang
            prefetchedResult = queued.savedPrefetchResult
            prefetchedApp = queued.savedPrefetchApp
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "queued chunk taken back: " + EasyVoiceLogger.shape(queued.pair.second.text) }
        }
        fun promote(queued: AheadChunk) {
            if (!ahead.compareAndSet(queued, null)) return
            val failure = queued.takeTurn()
            val piper = queued.piperRequest
            if (piper == null) try { queued.wrapper.tts?.setOnUtteranceProgressListener(queued.listener) } catch (_: Exception) {}
            currentPair = queued.pair
            currentPairFirst = false
            currentPairLang = queued.lang
            currentListener = queued.listener
            if (piper != null) {
                // A PIPER CHUNK QUEUED AHEAD BECOMES THE ONE SPOKEN: the same
                // commit as speakChunk's Piper branch -- still this utterance,
                // and speakingPkg names Piper, so an interrupt from here on
                // stops it -- and then it may be heard (startHeld). Before a
                // failure it held is handed over too: the hand-over looks at
                // speakingPkg.
                val live = synchronized(syncLock) {
                    val ok = myGeneration == synthesisGeneration && !isStopped && !isFlushed
                    if (ok) speakingPkg = queued.wrapper.pkg
                    ok
                }
                if (!live) return
                if (failure == null) {
                    try { PiperEngine.startHeld(piper) } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper chunk queued ahead: " + ex.toString()) }
                }
            }
            if (failure != null) { queued.handOver(failure.first, failure.second); return }
            // THE NEXT CHUNK'S WORK STARTS HERE (owner, 2026-11-19: "turant").
            // From this moment the chunk in front is done and this one is the
            // current one -- nothing can take it back -- which is the earliest the
            // next chunk's load and its queueing ahead may start (the chunk queued
            // ahead held the one prefetch slot until now). It used to wait for this
            // chunk's onStart, which comes later whenever this chunk's first audio
            // was not ready when the chunk in front ended: the next chunk's load
            // and synthesis then began that much later (speakpipe, before this
            // line: the chunk after such a chunk began 1.3-1.6 ms later at 17
            // boundaries). A chunk spoken the ordinary way starts this work at its
            // speak(); this is the same moment for a chunk queued ahead. The
            // onStart post stays for the order where it comes first, and does
            // nothing when this already queued the next one (it holds the slot).
            if (synchronized(chunkQueue) { chunkQueue.isNotEmpty() }) { prefetchNextLanguage(); queueNextAheadRef() }
        }
        // The engine's process died while this utterance held it. Run on the speak
        // thread with every other step of this utterance (they share currentPair,
        // the queue and the chunk queued ahead, none of which is locked); the
        // answer is therefore always "handled here", and when no other engine can
        // take the chunk the wait is released here, as onEngineProcessGone did.
        val retryOnDeath: (String) -> Boolean = { rawPkg ->
            speakHandler.post {
                if (myGeneration != synthesisGeneration) return@post
                val moved = try {
                    cancelAhead(false)
                    retryChunkElsewhere(rawPkg, rawPkg + " died while speaking", FAIL_AWAY)
                } catch (ex: Throwable) {
                    EasyVoiceLogger.error(EasyVoiceLogger.TAG, "retry after engine death: " + ex.toString()); false
                }
                if (!moved) synchronized(syncLock) { isStopped = true; syncLock.notifyAll() }
            }
            true
        }
        retryOnEngineDeath = retryOnDeath
        // The bundle handed to speak(), the same for the chunk queued ahead.
        fun buildParams(wrapper: EngineWrapper, finalVolume: Float): android.os.Bundle {
            val params = android.os.Bundle(requestParams ?: android.os.Bundle())
            params.remove("pitch"); params.remove("rate")
            params.remove("language"); params.remove("country")
            params.remove("variant"); params.remove("voiceName"); params.remove(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID)
            // "Force to use audio accessibility stream" DID NOT WORK whenever
            // the screen reader supplied its own audio attributes, and that is
            // most of the time. Traced through AOSP rather than guessed:
            //
            //   TextToSpeech.setAudioAttributes() stores the attributes in the
            //   client's own mParams (TextToSpeech.java:1522), and speak() then
            //   merges them with the bundle we hand it:
            //       Bundle bundle = new Bundle(mParams);
            //       bundle.putAll(params);          // TextToSpeech.getParams()
            //   mParams is the BASE and our bundle OVERWRITES it. The bundle we
            //   forward is a copy of the caller's request params, so TalkBack's
            //   own KEY_PARAM_AUDIO_ATTRIBUTES landed on top of the accessibility
            //   attributes this switch had just set, and the downstream engine's
            //   TextToSpeechService.AudioOutputParams.createFromParamsBundle read
            //   the caller's, never ours. The switch was silently a no-op.
            //
            // So forcing the accessibility stream means clearing the caller's
            // attributes out of the forwarded bundle too -- exactly what the
            // strip option already does -- and letting mParams through. The two
            // switches share this line because they need the same removal for
            // opposite reasons: strip so the engine falls back to
            // Engine.DEFAULT_STREAM (STREAM_MUSIC) + CONTENT_TYPE_SPEECH, force
            // so our USAGE_ASSISTANCE_ACCESSIBILITY survives. (Since 2026-10-15
            // force is off for a request whose own attributes already ask for
            // the accessibility stream -- TalkBack's do -- see where
            // isForceAccessibility is read: those are forwarded as they are.)
            //
            // The keys: KEY_PARAM_STREAM, KEY_PARAM_UTTERANCE_ID and
            // KEY_PARAM_VOLUME are public in TextToSpeech.Engine and are used by
            // name. "pitch", "rate", "language", "country", "variant",
            // "voiceName" and "audioAttributes" are the SAME class's @hide keys --
            // not in the SDK (read from API 37's android.jar with javap) -- so
            // they stay as the literal strings AOSP itself defines them as.
            if (isStripAudioAttr || isForceAccessibility) { params.remove(TextToSpeech.Engine.KEY_PARAM_STREAM); params.remove("audioAttributes") }
            // ...and turning the switch back OFF has to undo it, which is the
            // other half of the same AOSP fact and is NOT free. DELIBERATE
            // DEPARTURE (owner request, 2026-09-03).
            //
            // setAudioAttributes writes into the client's mParams and there is
            // no way to take it back out: TextToSpeech.java:1522 answers ERROR
            // for a null argument and leaves mParams untouched, and mParams
            // lives as long as the TextToSpeech object. So an engine that was
            // ever spoken to with the force switch on keeps
            // USAGE_ASSISTANCE_ACCESSIBILITY in its mParams for the life of the
            // process, and getParams() hands it downstream whenever the merged
            // bundle carries no attributes of its own -- either because the
            // strip switch just removed the caller's, or because the caller
            // never set any. The user turns the switch off and still hears the
            // accessibility routing.
            //
            // Overwriting the key is the only way to beat mParams in that
            // merge, so we put back exactly what AOSP itself would have built
            // had the key been absent: TextToSpeechService's
            // AudioOutputParams.createFromParamsBundle falls back to
            // `setLegacyStreamType(KEY_PARAM_STREAM, default Engine.DEFAULT_STREAM
            // = STREAM_MUSIC = 3).setContentType(CONTENT_TYPE_SPEECH = 1)`.
            // Inert unless this wrapper really is carrying our attributes.
            if (!isForceAccessibility && wrapper.audioAttrSet && !params.containsKey("audioAttributes")) {
                try { params.putParcelable("audioAttributes", AudioAttributes.Builder().setLegacyStreamType(params.getInt(TextToSpeech.Engine.KEY_PARAM_STREAM, TextToSpeech.Engine.DEFAULT_STREAM)).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()) } catch (ex: Exception) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, ex.toString()) }
            }
            if (finalVolume != 0f) { params.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, finalVolume) }
            return params
        }
        // ONE CHUNK'S LISTENER. It used to be built inline in speakChunk; it is a
        // function now because the chunk queued AHEAD (below) needs the very same
        // listener, built the very same way. `mine` is that ahead chunk, or null.
        // `appVoice` is the app's voice the chunk is spoken with, or null: an
        // app's language has its OWN Backup TTS switch (see handOver).
        fun makeListener(wrapper: EngineWrapper, expectedId: String, mine: AheadChunk?, lang: String,
                         appVoice: LangStore.AppLangVoice? = null): UtteranceProgressListener =
            object : UtteranceProgressListener() {
                init { mine?.handOver = { code, n -> handOver(code, n) } }
                override fun onStart(id: String) {
                    // The engine really spoke, so its episode is over and its
                    // one restore is handed back: an event that means exactly
                    // "it worked", instead of a "healthy for N seconds" clock.
                    // True whichever utterance it belongs to, so it is not gated.
                    try {
                        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "onStart " + id }
                        // IT SPOKE: the engine is not wedged and its failed builds are history (2026-12-24).
                        if (wrapper.failedBuilds != 0 || wrapper.wedged) {
                            wrapper.failedBuilds = 0; wrapper.wedged = false
                            EasyVoiceLogger.error(EasyVoiceLogger.TAG, wrapper.rawPkg + " spoke: it is not a wedged engine any more")
                        }
                        // AND IT HAS ANSWERED: the plainest proof there is, and the restore guard's question. Not
                        // gated on the utterance, for the same reason the reset above is not.
                        wrapper.answered = true
                        if (id != expectedId) return
                        // No callback.start() here any more: see finishCallback.
                        // The engine has begun audio, so the whole of this chunk is
                        // free time to load the next one, on this engine or any
                        // other. Posted rather than run here: this is a binder callback.
                        // Then the next chunk, if it goes to this same engine, is handed
                        // to it now with QUEUE_ADD, so it starts the moment this one ends.
                        // Not for a queued chunk that was taken back: it started only
                        // because the chunk in front failed, and it is spoken again later.
                        //
                        // ONLY FOR A CHUNK QUEUED AHEAD now (owner, 2026-10-07). A chunk
                        // spoken the ordinary way starts this work the moment its
                        // speak() is accepted (speakChunk, below): from that instant the
                        // engine owns it, and waiting for its first audio only spent
                        // the engine's own start-up time doing nothing. A queued chunk
                        // cannot start it earlier -- until it is promoted, the chunk in
                        // front still holds the one prefetch slot.
                        // Not when no chunk is waiting: both return at once on an empty
                        // queue (see speakChunk). A taken-back chunk returns anyway.
                        if (mine != null && synchronized(chunkQueue) { chunkQueue.isNotEmpty() }) speakHandler.post {
                            // Taken back, or the next chunk is already queued
                            // ahead (promote did this work first): it holds the slot.
                            if (mine.takenBack || ahead.get() != null) return@post
                            prefetchNextLanguage(); queueNextAheadRef()
                        }
                    } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "onStart failed: " + ex.toString()) }
                }
                override fun onDone(id: String) {
                    EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "onDone " + id }
                    // STALE CALLBACK. setOnUtteranceProgressListener stores ONE
                    // volatile listener per TextToSpeech and the framework reads
                    // it at dispatch time, so a callback for the utterance we
                    // just interrupted is delivered to the listener the NEXT
                    // utterance installed -- carrying the next utterance's
                    // `callback` and `chunkQueue` in its closure. Acting on it
                    // spoke the new utterance's chunk against the old, already
                    // finished callback, which is the text that gets cut off.
                    // The id is unique now, so this tells the two apart.
                    if (id != expectedId) return
                    // THE BINDER-THREAD HALF IS GUARDED TOO (2026-09-11). This is
                    // the engine's own oneway callback, so an escape is logged by
                    // Binder.execTransact and does NOT crash -- it just stops. And
                    // stopping here is the hang: the post below is what ends the
                    // utterance when the queue is empty and what starts the next
                    // chunk, so losing
                    // either leaves the synthesis thread parked with no callback
                    // left to come.
                    try {
                    // THE LAST CHUNK ENDS HERE, ON THE BINDER THREAD (owner,
                    // 2026-10-01). With nothing queued and nothing queued ahead,
                    // the posted step below would only reach speakChunk(false),
                    // find the queue empty and call endSynthesis #7 -- one thread
                    // hop later, while the screen reader's synthesis thread (and
                    // its next utterance behind it) waits. Same checks, same
                    // ending, no hop. Nothing can refill the queue after this
                    // point: a pending queueNextAhead finds it empty, and a
                    // retry only follows an error, not this onDone. A
                    // queueNextAhead already past its pop holds handingAhead:
                    // then the posted step below decides, after the hand-over.
                    if (myGeneration == synthesisGeneration && !isStopped && !isFlushed &&
                        synchronized(chunkQueue) { !handingAhead && ahead.get() == null && chunkQueue.isEmpty() }) {
                        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "No more text to read." }
                        endSynthesis(callback, "7")
                        return
                    }
                    speakHandler.post {
                        try {
                        // Posted while THIS utterance was live; it runs on the
                        // speak thread, which is neither the synthesis thread nor
                        // the binder thread, so an interrupt in between means it
                        // arrives after the utterance ended and the next one has
                        // already refilled chunkQueue. The id check above cannot
                        // see that -- it was true when we posted.
                        if (myGeneration != synthesisGeneration) return@post
                        // The next chunk is already in this engine's queue (and
                        // starting now): it only becomes the current one.
                        val queued = ahead.get()
                        if (queued != null) { promote(queued); return@post }
                        val next = synchronized(chunkQueue) { chunkQueue.firstOrNull()?.second }
                        if (next == null) { speakChunkRef(false); return@post }
                        chunkCounter++
                        // An app's own voice: its load is speakChunk's forced load,
                        // or the one prefetchAppVoice already made for it.
                        if (appVoiceOf(next) != null) { speakChunkRef(false); return@post }
                        var advance = true
                        if (modeInt == 1) {
                            val nextLang = dualLoadLang(next.typeCode)
                            if (nextLang.isNotEmpty()) {
                                val loadRes = loadOrPrefetched(nextLang)
                                if (loadRes == TextToSpeech.LANG_NOT_SUPPORTED || loadRes == TextToSpeech.LANG_MISSING_DATA) {
                                    EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Language " + nextLang + " is not supported. " + EasyVoiceLogger.shape(next.text))
                                    endSynthesis(callback, if (next.typeCode == 1) "2" else "3")
                                    advance = false
                                }
                            }
                        } else if (modeInt == 4 || modeInt == 5) {
                            val nextLang = next.iso3()
                            // (AutoTTS asks Q(lang) here and discards the answer: it
                            // feeds only a fallback by segment type that cannot fire,
                            // every chunk of these modes carrying a language and a type
                            // of -1. Its log lines were the one effect; with the
                            // language index, 2026-11-19, the lookup is not made.)
                            val loadRes = loadOrPrefetched(nextLang)
                            if (loadRes == TextToSpeech.LANG_NOT_SUPPORTED || loadRes == TextToSpeech.LANG_MISSING_DATA) {
                                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Language " + nextLang + " is not supported. " + EasyVoiceLogger.shape(next.text))
                                // Same hole as the two guards above: this ends the
                                // utterance without speaking, so the parked thread
                                // has to be released here too. Its sibling branch
                                // (the auto/Google one just below) always did.
                                releaseWaitWithoutSpeaking("next chunk language not supported")
                                advance = false
                            }
                        } else {
                            val nextLang = next.iso3()
                            val loadRes = loadOrPrefetched(nextLang)
                            if (loadRes == TextToSpeech.LANG_NOT_SUPPORTED || loadRes == TextToSpeech.LANG_MISSING_DATA) {
                                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Language " + nextLang + " is not supported. " + EasyVoiceLogger.shape(next.text))
                                endSynthesis(callback, "4")
                                advance = false
                            }
                        }
                        if (advance) speakChunkRef(false)
                        } catch (ex: Throwable) {
                            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "onDone Error: " + ex.toString())
                            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "endSynthesis #6" }
                            synchronized(syncLock) { isStopped = true; syncLock.notifyAll() }
                            try { finishCallback(callback) } catch (_: Throwable) {}
                        }
                    }
                    } catch (ex: Throwable) {
                        EasyVoiceLogger.error(EasyVoiceLogger.TAG, "onDone failed: " + ex.toString())
                        synchronized(syncLock) { isStopped = true; syncLock.notifyAll() }
                        try { finishCallback(callback) } catch (_: Throwable) {}
                    }
                }
                // The engine could not say this chunk. Unless the failure is not
                // the engine's -- ERROR_OUTPUT (-5) is the audio device, and
                // ERROR_INVALID_REQUEST (-8) the request itself, and another engine
                // would fail both the same way -- the chunk goes to another engine,
                // posted off this binder callback because that may build a client.
                fun handOver(code: Int, n: String) {
                    // THE SOUND IS ALREADY IN THE CLIENT'S OWN QUEUE (the direct
                    // path): another engine speaking this chunk again would play
                    // over the end of it. End the utterance instead, which is what
                    // this does anyway when no backup is left. Before the first
                    // piece the callback has not been started, so a hand-over is
                    // as safe as it ever was.
                    if (callbackCarriesAudio) {
                        if (myGeneration == synthesisGeneration) endSynthesis(callback, n) else finishCallback(callback)
                        return
                    }
                    // This chunk is the one queued AHEAD and failed before its
                    // turn: it is acted on when the chunk in front of it is done,
                    // which is when it would have been spoken and failed before.
                    if (mine != null && mine.deferFailure(code, n)) return
                    // A chunk queued ahead behind this failed one must not play:
                    // stop it now, from this thread, before it can start.
                    val queued = ahead.get()
                    if (queued != null && queued.wrapper === wrapper) {
                        try { wrapper.tts?.stop() } catch (ex: Exception) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "stop of the queued chunk: " + ex.toString()) }
                    }
                    // Switch OFF: straight to endSynthesis on this thread, which
                    // is exactly what onError did before the hand-over existed.
                    // THE SWITCH IS THE CHUNK'S OWN (2026-11-11). A chunk spoken
                    // with an app's voice asked the MAIN language's switch here,
                    // so an app with Backup TTS on (and the main one off) ended
                    // at the engine's error instead of being retried elsewhere --
                    // retryChunkElsewhere, which this gate guards, reads the
                    // app's switch. Read live, as backupFor is.
                    if (!(appVoice?.backup ?: backupFor(lang)) || code == TextToSpeech.ERROR_OUTPUT || code == TextToSpeech.ERROR_INVALID_REQUEST) {
                        // ONLY WHILE THIS IS STILL THE UTTERANCE (owner, 2026-11-04).
                        // A chunk the interrupt did not stop in time can fail after
                        // the reader's next utterance has begun -- on another engine,
                        // whose client this listener does not hear -- and
                        // endSynthesis sets the flags every utterance shares: the new
                        // one ended at once, its text cut. Its own callback is
                        // finished either way.
                        if (queued == null) {
                            if (myGeneration == synthesisGeneration) endSynthesis(callback, n) else finishCallback(callback)
                            return
                        }
                        speakHandler.post {
                            if (myGeneration != synthesisGeneration) return@post
                            cancelAhead(true)
                            endSynthesis(callback, n)
                        }
                        return
                    }
                    speakHandler.post {
                        if (myGeneration != synthesisGeneration || isStopped || isFlushed) return@post
                        cancelAhead(true)
                        // Already handed over (its process died first, and that
                        // path moved the chunk): the chunk is someone else's now.
                        if (speakingPkg != wrapper.pkg) return@post
                        val kind = if (code == TextToSpeech.ERROR_NOT_INSTALLED_YET) FAIL_AWAY else FAIL_SPEAK
                        val moved = try { retryChunkElsewhere(wrapper.rawPkg, wrapper.rawPkg + " failed with error " + code, kind) } catch (ex: Throwable) {
                            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "retry after error: " + ex.toString()); false
                        }
                        if (!moved) endSynthesis(callback, n)
                    }
                }
                @Deprecated("Deprecated in Java")
                override fun onError(id: String) {
                    EasyVoiceLogger.error(EasyVoiceLogger.TAG, "onError " + id)
                    if (id != expectedId) return
                    handOver(TextToSpeech.ERROR, "8")
                }
                override fun onError(id: String, errorCode: Int) {
                    EasyVoiceLogger.error(EasyVoiceLogger.TAG, "onError " + id + " code " + errorCode)
                    if (id != expectedId) return
                    handOver(errorCode, "9")
                }
                // LOG ONLY, exactly as AutoTTS's listener does
                // (decompiled_java_noexc/.../AutoTtsService.java:2770 is a bare
                // log). This DID release the wait for one commit on 2026-09-03
                // and it was REVERTED the same day, because it broke
                // explore-by-touch on the owner's device: "thoda sa bhi agar
                // next element per jata hun ... to jo pehla text hai vah bilkul
                // stop ho jata hai ... button read hi nahin karta".
                //
                // WHY IT BROKE, so nobody writes it again the same way. A screen
                // reader interrupts by stopping us and immediately sending the
                // next utterance, and the engine's onStop for the OLD utterance
                // lands on a binder thread afterwards. The released version
                // guarded that with `if (id != expectedId) return`, believing
                // expectedId identified the utterance. **It does not.**
                // `expectedId` is "${utteranceId}_${chunkCounter}", and
                // `utteranceId` is
                //     (request?.params?.getString("utteranceId")).toString()
                // -- a STATIC, and literally the string "null" whenever the
                // caller sets no utteranceId param. So consecutive utterances
                // share the id, the stale callback matched the NEW listener's
                // expectedId, and it set isStopped on an utterance that had not
                // spoken yet. Explore-by-touch is a continuous stream of
                // interruptions, which is why it failed there every time and
                // survived a slower swipe.
                //
                // The hang it was written for is real in principle -- AOSP's
                // SynthesisSpeechItem.stopImpl() dispatches onStop and NEITHER
                // onDone NOR onError, so an utterance stopped by something that
                // is not us leaves the wait unwoken -- but it was found by
                // reading, never in any log the owner sent, while the regression
                // was immediate and total. AutoTTS carries the same shape, and
                // rule 5 says mirror it.
                //
                // THE ID IS UNIQUE NOW (see expectedId above), so if that hang
                // ever does show up in a real log, `id != expectedId` here is
                // finally a correct guard and this can release the wait. It is
                // still NOT done, because AutoTTS's listener is a bare log and
                // no log the owner has sent contains the hang -- only the
                // interruption the id fixes. Do not add it on theory.
                //
                // THE LINE BELOW IS A DIAGNOSTIC, NOT A FIX (2026-09-16), and it is
                // here because the hole above is REAL and reachable and the fix for
                // it is the one change that has already broken this app once.
                //
                // How it is reached, without inventing anything: our own onStop()
                // override QUEUES wrapper.stop() on the one stopExec thread and then
                // releases the wait in its finally. AOSP calls stopForApp
                // SYNCHRONOUSLY on the binder thread before posting the next item, so
                // the screen reader's NEXT utterance can be speaking by the time that
                // queued stop finally runs -- and it then stops THAT utterance, for
                // which stopImpl dispatches onStop and NEITHER onDone NOR onError.
                // Nothing else is coming, so that utterance's synthesis thread parks.
                // It recovers on the reader's next interrupt, so it costs an utterance
                // rather than the process, which is why it reads as "text skipped"
                // rather than "dead".
                //
                // WHAT IS LOGGED IS THE ONE THING THAT TELLS THE TWO APART: whether
                // the wait was still parked when this arrived. `parked=true` on a
                // matching id IS the hang; anything else is a stale callback doing no
                // harm. One line in the log the owner already shares settles it.
                //
                // THE OWNER GAVE THAT WORD ON 2026-09-17, so this releases the wait
                // now. The note above said the fix waits "for that log, or for the
                // owner's word", and the report is this symptom exactly: "bolte bolte
                // atak jata hai ... bilkul freeze ho jata hai ... force stop karta hun
                // fir tab shuru ho jata hai."
                //
                // FORCE STOP BEING THE CURE IS THE WHOLE DIAGNOSIS. Nothing is broken
                // on disk and nothing retries -- a thread is parked, and it is the
                // screen reader's ONE synthesis thread, so the device goes silent and
                // stays silent until the process dies.
                //
                // THE PRECONDITION IS MET AND THAT IS WHAT MAKES THIS SAFE NOW. The
                // 2026-09-03 attempt at this killed explore-by-touch outright, and the
                // reason was NOT the guard -- it was the id. `expectedId` was
                // "${utteranceId}_${chunkCounter}" where utteranceId is a static that
                // is literally "null" when the caller sets no param, and chunkCounter
                // resets to 1 per utterance, so two consecutive screen-reader
                // utterances both spoke under "null_1": a stale callback matched the
                // NEW listener and set isStopped on an utterance that had not spoken.
                // Since 2026-09-09 the id carries synthesisGeneration, which is bumped
                // once per onSynthesizeText and can never repeat, so `id == expectedId`
                // finally means what it says.
                //
                // IT MIRRORS onError ABOVE, LINE FOR LINE -- same id guard, same
                // release under syncLock, same conditional done() -- because both are
                // AutoTTS's `O(cb, n)` shape: log, set the stopped flag, notify, and
                // call done() only if the callback has already started.
                //
                // DELIBERATE DEPARTURE: AutoTTS's own listener onStop is a bare log
                // (noexc:2770). This is the class the owner has overridden rule 5 for
                // repeatedly -- the outcome is the whole device mute and only a force
                // stop clears it.
                //
                // TO REVERT, delete from the `if (id != expectedId) return` down, and
                // the diagnostic line above it goes back to doing the whole job.
                // LOG ONLY, AND IT IS BACK TO LOG ONLY (owner, 2026-09-17:
                // "explore by touch karte hain vahan per ... stop ho jata hai ...
                // vah problem fir se a gai hai").
                //
                // On 2026-09-17 this released the wait under `id == expectedId`,
                // reasoning that the generation in the id made the guard finally
                // mean what it says. The guard IS correct now. The change was
                // still wrong, and the reason is worth keeping because the note
                // that used to sit here described the mechanism and I shipped it
                // anyway.
                //
                // The callback this fires on is NOT stale. Our own onStop()
                // override QUEUES wrapper.stop() on the one stopExec thread and
                // releases the wait immediately; the reader's NEXT utterance can
                // already be speaking when that queued stop runs, so it stops the
                // NEW one -- and the engine then dispatches onStop carrying the
                // NEW utterance's id, which matches its expectedId exactly. The
                // release therefore cut off a live utterance. Explore-by-touch is
                // a continuous stream of interrupts, so it fired there constantly:
                // the 2026-09-03 regression, reproduced from the other end.
                //
                // THE ROOT CAUSE IS FIXED WHERE IT BELONGS instead -- see
                // EngineWrapper.stop, which now skips an order whose generation is
                // spent. With the late stop gone, the spurious onStop is gone with
                // it, and the utterance that used to park because nothing followed
                // that stop is never stopped in the first place.
                //
                // So this is AutoTTS's shape again (its listener's onStop is a
                // bare log, noexc:2770), and `parked=` still settles from the
                // owner's own log whether anything is left to fix here at all.
                override fun onStop(id: String, interrupted: Boolean) {
                    val parked = !isStopped && !isFlushed
                    EasyVoiceLogger.debug(EasyVoiceLogger.TAG) {
                        "onStop " + id + " interrupted=" + interrupted +
                        " mine=" + (id == expectedId) + " parked=" + parked }
                }
                // THE ENGINE'S FIRST SOUND IS NOT TIMED HERE (2026-12-25). The stamp this
                // read was gated on the logging switch, so a logged run was a different
                // program; it is one of the three flag branches that did not come back with
                // the log. The listener routes the engine's own audio through unchanged, and
                // the latency workstream reintroduces the measurement with a consumer
                // (todo-01MAGHCW7P8SD78GTCAZMDC10N).
            }
        // A PIPER CHUNK QUEUED AHEAD (owner, 2026-12-08: "paper voices ki bhi
        // apni speak wali aur Hamara speakpipe wala Agar donon mix hota hai ...
        // processing Thodi Jyada Ho Jaati Hai To time Jyada Lagta Hai ... speak
        // wala Jo system Hai vah Ek Hi Jagah ka use Karen"). An engine's next
        // chunk on the same engine has been queued ahead since 2026-10-01
        // (QUEUE_ADD): the engine makes it while the one in front plays, and it
        // is heard the moment that one ends. A Piper chunk was handed over only
        // when the one in front had ENDED, and was heard only after its own
        // first synthesis (phonemes, encoder, first decoder chunk): a silence at
        // every change into a Piper voice and between two Piper chunks. Now it
        // goes the same way: the same id, listener, rate, pitch, volume and
        // commit as speakChunk's Piper branch, handed to PiperEngine HELD --
        // made at once, its sound kept in memory -- and let play by promote
        // when the chunk in front ends, on whichever engine that one is (Piper
        // plays on its own track, so it can wait; an engine's chunk queued on
        // ANOTHER engine could not, and still is not). The commit does not move
        // speakingPkg (the chunk in front still speaks); it records the
        // utterance in piperAheadGeneration, so an interrupt stops Piper too.
        // The request is the real next chunk, made from its own text by Piper's
        // own steps -- not a guess made ahead (CLAUDE.md, 2026-12-03).
        fun queuePiperAhead(pair: Pair<Int, TextChunk>, nextApp: LangStore.AppLangVoice?, loadLang: String, voice: InAppVoices.Choice) {
            val savedCounter = chunkCounter
            val savedLang = prefetchedLang
            val savedResult = prefetchedResult
            val savedApp = prefetchedApp
            synchronized(chunkQueue) {
                if (chunkQueue.firstOrNull() !== pair) return
                chunkQueue.removeAt(0)
                handingAhead = true
            }
            if (nextApp != null) prefetchedApp = null
            else if (loadLang.isNotEmpty()) prefetchedLang = ""
            chunkCounter++
            val chunk = pair.second
            val effectiveLang = effectiveLangOf(chunk)
            // An app's voice reads at its own rate, pitch and volume, as in speakChunk.
            val voiceParams = nextApp?.let { intArrayOf(it.speed, it.pitch, it.volume) } ?: LangStore.voiceParamsFor(effectiveLang)
            val expectedId = callbackId(utteranceId, myGeneration, chunkCounter, retryCount)
            val wrapper = inAppWrapper(voice.engine)
            val queued = AheadChunk(pair, wrapper, effectiveLang, savedCounter, savedLang, savedResult, savedApp)
            val listener = makeListener(wrapper, expectedId, queued, effectiveLang, nextApp)
            queued.listener = listener
            val request = PiperEngine.Request(voice.key, chunk.text,
                sysRate * (voiceParams[0] / 100.0f), sysPitch * (voiceParams[1] / 100.0f), requestVolume * (voiceParams[2] / 100.0f),
                inAppAttributes(isForceAccessibility, isStripAudioAttr), orderOf(myGeneration), expectedId, listener, voice.speaker,
                held = true)
            queued.piperRequest = request
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "speak 2: " + EasyVoiceLogger.shape(chunk.text) }
            synchronized(chunkQueue) { ahead.set(queued); handingAhead = false }
            // Written as "live", not as the engine commit's line (selftest #30).
            val committed = synchronized(syncLock) {
                val live = myGeneration == synthesisGeneration && !isStopped && !isFlushed
                if (live) piperAheadGeneration = myGeneration
                live
            }
            if (!committed) { cancelAhead(false); return }
            try {
                PiperEngine.speak(this, request)
            } catch (ex: Throwable) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, voice.label + " did not take the next chunk ahead -- it waits its turn: " + ex.toString())
                cancelAhead(false)
                return
            }
            // An interrupt between the commit and the hand-over: stopped again.
            if (isFlushed) InAppVoices.stop(voice.engine, orderOf(myGeneration))
        }
        fun queueNextAheadUnguarded() {
            if (myGeneration != synthesisGeneration || isStopped || isFlushed) return
            if (bypassed || ahead.get() != null) return
            val current = currentListener ?: return
            val pair = synchronized(chunkQueue) { chunkQueue.firstOrNull() } ?: return
            val next = pair.second
            // A chunk with an app's own voice goes ahead only when THAT voice is
            // the load the prefetch made (prefetchAppVoice), as a language's chunk
            // goes only when its language is; the checks of engineIndex below then
            // hold for both.
            val nextApp = appVoiceOf(next)
            if (nextApp != null && prefetchedApp !== next) return
            // The language onDone would load for it, by the same three branches.
            val loadLang = if (nextApp != null) "" else if (modeInt == 1) dualLoadLang(next.typeCode) else next.iso3()
            if (loadLang.isNotEmpty()) {
                if (prefetchedLang != loadLang) return
                if (prefetchedResult == TextToSpeech.LANG_NOT_SUPPORTED || prefetchedResult == TextToSpeech.LANG_MISSING_DATA) return
            }
            // A PIPER CHUNK NEXT: queued ahead too (owner, 2026-12-08), behind a
            // chunk of Piper's own or of any engine (queuePiperAhead).
            val piperNext = piperChoice
            if (piperNext != null) { queuePiperAhead(pair, nextApp, loadLang, piperNext); return }
            val wrapper = enginePool.getOrNull(engineIndex) ?: return
            if (wrapper.pkg != speakingPkg) return
            val tts = wrapper.tts ?: return
            if (wrapper.state != 2) return
            if (!isSameEnginePkg(EngineFinder.boundEngineOf(tts, wrapper.rawPkg), wrapper.rawPkg)) return
            // From here on, what onDone's step and speakChunk(false) do, in order.
            val savedCounter = chunkCounter
            val savedLang = prefetchedLang
            val savedResult = prefetchedResult
            val savedApp = prefetchedApp
            synchronized(chunkQueue) {
                if (chunkQueue.firstOrNull() !== pair) return
                chunkQueue.removeAt(0)
                handingAhead = true
            }
            if (nextApp != null) prefetchedApp = null
            else if (loadLang.isNotEmpty()) prefetchedLang = ""
            chunkCounter++
            val chunk = pair.second
            val effectiveLang = effectiveLangOf(chunk)
            // An app's voice reads at its own rate, pitch and volume, as speakChunk
            // reads it (chunkAppVoice).
            val voiceParams = nextApp?.let { intArrayOf(it.speed, it.pitch, it.volume) } ?: LangStore.voiceParamsFor(effectiveLang)
            val finalRate   = sysRate  * (voiceParams[0] / 100.0f)
            val finalPitch  = sysPitch * (voiceParams[1] / 100.0f)
            val finalVolume = requestVolume * (voiceParams[2] / 100.0f)
            tts.setSpeechRate(finalRate); tts.setPitch(finalPitch)
            // ONE LINE PER UTTERANCE, AND IT ANSWERS THE QUESTION THREE OF US ARGUED ABOUT (owner via main,
            // 2026-12-23): which voice is speaking and at what rate. It reads only values already in hand - the
            // requested variant, the voice this client is KNOWN to hold, and the rate/pitch multipliers - so it
            // adds no binder call: asking the client for its voice (voiceNow) would marshal the whole voice list
            // on the speaking path, which is the cost this app has spent the day removing. The ENGINE'S OWN
            // OUTPUT RATE IS NOT PRINTABLE from a chained client - the engine plays its own audio - so the line
            // prints the callback rate we would declare for our own sound, and says so.
            val expectedId = callbackId(utteranceId, myGeneration, chunkCounter, retryCount)
            val queued = AheadChunk(pair, wrapper, effectiveLang, savedCounter, savedLang, savedResult, savedApp)
            val listener = makeListener(wrapper, expectedId, queued, effectiveLang, nextApp)
            queued.listener = listener
            // Until the chunk in front is done the client carries both listeners:
            // the queued chunk's id goes to its own, everything else to the one
            // that was there -- exactly what that one received before.
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                fun route(id: String?): UtteranceProgressListener = if (id == expectedId) listener else current
                override fun onStart(id: String) { route(id).onStart(id) }
                override fun onDone(id: String) { route(id).onDone(id) }
                @Deprecated("Deprecated in Java")
                override fun onError(id: String) { @Suppress("DEPRECATION") route(id).onError(id) }
                override fun onError(id: String, errorCode: Int) { route(id).onError(id, errorCode) }
                override fun onStop(id: String, interrupted: Boolean) { route(id).onStop(id, interrupted) }
                // The chunk in front's first sound, which usually comes after
                // this routing listener is installed (it is queued the moment the
                // engine accepts the chunk in front).
                override fun onAudioAvailable(id: String?, audio: ByteArray?) { route(id).onAudioAvailable(id, audio) }
            })
            val params = buildParams(wrapper, finalVolume)
            wrapper.listenerSet = true
            if (isForceAccessibility && !wrapper.audioAttrSet) {
                try { tts.setAudioAttributes(accessibilitySpeech); wrapper.audioAttrSet = true } catch (ex: Exception) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, ex.toString()) }
            }
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "speak 2: " + EasyVoiceLogger.shape(chunk.text) }
            synchronized(chunkQueue) { ahead.set(queued); handingAhead = false }
            // THE COMMIT, as speakChunk's (owner, 2026-11-04). An interrupt before
            // it: the chunk is taken back unspoken. After it: onStop stops this
            // engine (speakingPkg is it), and if that stop ran before the add
            // landed, the check after the add stops it again.
            val committed = synchronized(syncLock) {
                myGeneration == synthesisGeneration && !isStopped && !isFlushed && speakingPkg == wrapper.pkg
            }
            if (!committed) { cancelAhead(false); return }
            val accepted = try {
                synchronized(wrapper.speakLock) { tts.speak(chunk.text, TextToSpeech.QUEUE_ADD, params, expectedId) } == TextToSpeech.SUCCESS
            } catch (ex: Exception) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "queueing the next chunk: " + ex.toString()); false
            }
            if (isFlushed) { wrapper.stop(myGeneration); return }
            if (!accepted) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "the engine did not take the next chunk ahead -- it waits its turn"); cancelAhead(false) }
        }
        // A THROW HERE MUST NOT KILL THE SPEAK THREAD (service audit C3, 2026-12-23). This runs on the speak
        // HandlerThread's looper, and an uncaught exception there ends that thread for good: the first chunk
        // speaks, the rest of the text never does, and only force-stopping the app brings it back -- "bolte
        // bolte ruk jata hai, force stop karke phir chalta hai". The body makes real binder calls
        // (boundEngineOf reads a field through reflection, tts.speak crosses the binder) with no guard of its
        // own. handingAhead is cleared on the way out because a throw between setting it and publishing the
        // chunk ahead leaves the parked synthesis thread waiting for a hand-over that never comes.
        fun queueNextAhead() {
            try { queueNextAheadUnguarded() } catch (ex: Throwable) {
                synchronized(chunkQueue) { handingAhead = false }
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "queueing the next chunk ahead failed: " + ex)
            }
        }
        queueNextAheadRef = { queueNextAhead() }
        fun speakChunk(first: Boolean) {
            // The one place that pops chunkQueue and speaks, and it is reached
            // from two threads: the synthesis thread for the first chunk, and the
            // speak thread for every chunk after it (and for the end). Once this utterance has ended the
            // queue belongs to the next one, so a late caller must not pop it.
            if (myGeneration != synthesisGeneration) return
            if (isStopped || isFlushed) return
            // THE STOP THAT LANDED BETWEEN UTTERANCES IS ANSWERED HERE, ONCE (2026-12-25), and this is the first
            // moment it can be: the utterance has a callback, and a track can be opened for the probe at a rate that
            // is real (probeTrackRate). start() is the one call that answers it -- PlaybackSynthesisCallback has no
            // getter for STOPPED, and once stop() has set it start() returns errorCodeOnStop() before it makes an
            // AudioTrack or queues an item (AOSP main and android-7.0.0_r1).
            //
            // Asked BEFORE any engine is handed this text, not at the first piece of sound: on an utterance whose
            // sound plays on the engine's or the player's own track, our callback never receives a piece, so a probe
            // deferred to the first piece would never run on exactly the paths where speaking a stopped utterance is
            // the 2026-11-04 report. Asked outside syncLock, because opening a track can take a moment and onStop()
            // must never wait on it; a stop arriving during the probe is caught by the commit below, like any stop.
            //
            // hasStarted() means the callback was started while fresh -- start() after stop() is refused -- so an
            // utterance whose callback has already started is this one, and is spoken.
            if (first && stoppedBeforeStart && callback != null) {
                if (callback.hasFinished()) {
                    // A callback that is already finished cannot carry this utterance. Ended, not spoken, for the same
                    // reason the stopped one is: the reader asked for silence and the utterance is not this one's to
                    // speak. Said at INFO, like every ending of this kind.
                    EasyVoiceLogger.info(EasyVoiceLogger.TAG, "stopped before it began: the callback was already finished, not spoken, gen " + myGeneration)
                    synchronized(syncLock) { isStopped = true; isFlushed = true; syncLock.notifyAll() }
                    return
                }
                if (!callback.hasStarted()) {
                    val probe = try {
                        callback.start(probeTrackRate, android.media.AudioFormat.ENCODING_PCM_16BIT, 1)
                    } catch (ex: Throwable) {
                        EasyVoiceLogger.error(EasyVoiceLogger.TAG, "the late-stop probe threw: " + ex.toString())
                        TextToSpeech.ERROR
                    }
                    if (probe != TextToSpeech.SUCCESS) {
                        // THIS utterance's stop, not the utterance before's: it must not be spoken. It ends here, before
                        // any engine has the text, with the flags set and the parked synthesis thread released so the
                        // reader's next utterance is not held behind it -- and with a line at INFO, which logcat carries
                        // and the log file carries, because the reason this took a whole evening to find is that the
                        // drop left no line a person could see.
                        EasyVoiceLogger.info(EasyVoiceLogger.TAG, "stopped before it began: not spoken, gen " + myGeneration)
                        synchronized(syncLock) { isStopped = true; isFlushed = true; syncLock.notifyAll() }
                        return
                    }
                    EasyVoiceLogger.info(EasyVoiceLogger.TAG, "a late stop of the utterance before: this one is spoken, gen " + myGeneration)
                }
            }
            // Nothing may still be queued ahead when a chunk is spoken normally;
            // every path that leads here has already taken it back.
            if (!first) cancelAhead(true)
            val pair = synchronized(chunkQueue) { if (chunkQueue.isEmpty()) null else chunkQueue.removeAt(0) }
            if (pair == null) {
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "No more text to read." }
                // Was four lines with two early returns. Identical in all four
                // cases -- null callback, not started, already finished, and
                // started-and-unfinished -- because the block ends in `return`
                // either way, so the guards' only effect was the done() call.
                endSynthesis(callback, "7")
                return
            }
            val (currentChunk, chunk) = pair
            val effectiveLang = effectiveLangOf(chunk)
            val chunkText = chunk.text
            currentPair = pair
            currentPairFirst = first
            currentPairLang = effectiveLang
            // AutoTTS's bypass branch runs f0 only when the prefix actually
            // carried an engine or a locale, and hands the parsed fields
            // straight through:
            //     if (!engine.isEmpty() || !locale.isEmpty())
            //         f0(engine, j0(locale), variant, false);
            // An empty engine means "keep the last one" inside loadVoice, and
            // j0("") is Locale(""). Ours used to substitute the resolved engine
            // and, with no locale in the prefix, read one back out of the stored
            // settings -- a runtime read, which is exactly what the
            // settings-live-in-statics rule forbids, and on the Test button
            // of all places: the user changes a voice and presses Test before
            // anything has been persisted.
            val chunkAppVoice = appVoiceOf(chunk)
            // Its app voice already loaded while the chunk before was heard
            // (prefetchAppVoice) -- that load is this one, and engineIndex is where
            // it put it, as loadOrPrefetched uses a language's prefetch. The mark
            // is for the chunk at the head of the queue, so whatever was taken it
            // is spent now.
            val appLoadedAhead = chunkAppVoice != null && prefetchedApp === chunk && prefetchedReady
            prefetchedApp = null
            if ((bypassed || chunkAppVoice != null) && (chunk.forcedEngine != null || chunk.forcedLocale != null) && !appLoadedAhead) {
                // After a cold start the app's engine may still be starting, as a
                // language's may: wait for it the same way (awaitEngineStarting).
                // The Test (bypassed) never waits here: Voice setup has already
                // waited for its engine on its own screen (2026-12-11).
                if (chunkAppVoice != null) awaitAppEngineStarting(chunk.forcedEngine ?: "")
                val forcedLocale = parseVoiceNameAsLocale(chunk.forcedLocale ?: "") ?: localeOf("")
                loadVoice(chunk.forcedEngine ?: "", forcedLocale, chunk.forcedVariant ?: "", false, exact = chunkAppVoice != null)
            }
            // A VOICE EASY VOICE SPEAKS ITSELF -- Piper's (owner, 2026-11-25):
            // the chunk is spoken here, by
            // PiperEngine, with the same id, listener, commit and rate, pitch and
            // volume an engine's chunk gets; its end comes from its own track
            // (onDone at the last frame), and a failure is handed over like an
            // engine's (onError -> handOver -> another engine for this chunk).
            val piperVoice = piperChoice
            if (piperVoice != null) {
                val ownEngine = piperVoice.engine
                val ownName = piperVoice.label
                val ownLang = if (bypassed) chunk.iso3() else effectiveLang
                val ownParams = chunkAppVoice?.let { intArrayOf(it.speed, it.pitch, it.volume) } ?: LangStore.voiceParamsFor(ownLang)
                if (currentChunk == 1) chunkCounter = 1
                val ownId = callbackId(utteranceId, myGeneration, chunkCounter, retryCount)
                val ownListener = makeListener(inAppWrapper(ownEngine), ownId, null, effectiveLang, chunkAppVoice)
                currentListener = ownListener
                if (isStopped || isFlushed) return
                if (first) {
                    EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Current engine: " + ownName }
                    EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { ownId }
                    EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "speak 1: " + EasyVoiceLogger.shape(chunkText) }
                } else EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "speak 2: " + EasyVoiceLogger.shape(chunkText) }
                // The same commit as an engine's speak: an interrupt before it and
                // nothing is spoken; after it, onStop finds speakingPkg = this
                // engine and stops it up to this utterance.
                // Written as "live", not as the engine commit's "!= ... false" line:
                // that line is the one tools/check/selftest.sh breaks to wake #30,
                // and a twin of it here would take the hit instead (as 2026-11-19).
                val ownCommitted = synchronized(syncLock) {
                    val live = myGeneration == synthesisGeneration && !isStopped && !isFlushed
                    if (live) speakingPkg = ownEngine
                    live
                }
                if (!ownCommitted) return
                val ownRate = sysRate * (ownParams[0] / 100.0f)
                val ownPitch = sysPitch * (ownParams[1] / 100.0f)
                val ownVolume = requestVolume * (ownParams[2] / 100.0f)
                val ownAttributes = inAppAttributes(isForceAccessibility, isStripAudioAttr)
                // THE SOUND GOES STRAIGHT OUT OF THE SERVICE (owner, 2026-12-22:
                // "jo Piper direct player mein baj raha hai ... wo direct service
                // ke through hona chahiye ... player mein latency aati hai").
                //
                // The callback is ONE stream at ONE rate for the whole utterance,
                // and it has no "played" event, so it can carry Piper only when
                // nothing else will be spoken in this utterance: the queue is
                // empty after this chunk (a screen reader's label is exactly
                // that), no chunk is queued ahead, and nobody has started the
                // callback yet (a started one has its rate fixed -- the late-stop
                // probe or an engine's keep-alive). A pitch other than the
                // request's own stays on the player, which is the only one of the
                // two that can bend it. Everything else is unchanged.
                // The per-voice volume only: the request's own volume is applied by
                // AOSP to the client's track (KEY_PARAM_VOLUME), and applying it
                // here as well would square it.
                //
                // AT 100% THERE IS NOTHING TO MULTIPLY (owner, 2026-12-23: "stop
                // processing the same audio twice"). The sink exists to apply the
                // per-voice share to every sample, and at 100% that share is 1, so
                // writeToCallback takes a branch with no multiply at all. Below 100%
                // the multiply stays: on this path it is the ONLY place the per-voice
                // share is applied (the request's own volume is AOSP's, KEY_PARAM_VOLUME),
                // so it is not duplication and removing it would change the sound. The
                // direct path is therefore NOT gated on the volume: a voice with its own
                // volume keeps the fast path rather than being sent back to the player.
                val voiceGain = (ownParams[2] / 100.0f).coerceIn(0f, 1f)
                val direct = callback != null && callback.hasStarted() == false &&
                    kotlin.math.abs(ownPitch - 1f) < 0.001f &&
                    synchronized(chunkQueue) { first && !handingAhead && ahead.get() == null && chunkQueue.isEmpty() }
                if (direct) callbackDirect = true
                var sink: ((ShortArray, Int) -> Boolean)? = null
                // At 100% the sink still carries the sound to the callback, but it has no gain to
                // apply: writeToCallback skips the per-sample multiply when the gain is 1.
                if (direct) sink = { pcm, rate -> writeToCallback(callback, pcm, rate, voiceGain) }
                try {
                    PiperEngine.speak(this, PiperEngine.Request(piperVoice.key, chunkText,
                        ownRate, ownPitch, ownVolume, ownAttributes, orderOf(myGeneration), ownId, ownListener, piperVoice.speaker, sink = sink))
                } catch (ex: Throwable) {
                    EasyVoiceLogger.error(EasyVoiceLogger.TAG, ownName + " speak: " + ex.toString())
                    if (retryChunkElsewhere(ownEngine, ownName + " could not take the chunk", FAIL_SPEAK)) return
                    if (first) { finishCallback(callback); unlockSynthesis("12") } else endSynthesis(callback, "5")
                    return
                }
                // An interrupt between the commit and the hand-over: stopped again.
                if (isFlushed) { InAppVoices.stop(ownEngine, orderOf(myGeneration)); return }
                if (first) reportSynthesisWork(System.nanoTime() - workStart)
                // As after an engine accepts a chunk: the next chunk's language
                // loads while this one is made and played.
                if (synchronized(chunkQueue) { chunkQueue.isNotEmpty() }) {
                    speakHandler.post { prefetchNextLanguage(); queueNextAheadRef() }
                }
                return
            }
            val wrapper = enginePool.getOrNull(engineIndex)
            if (wrapper == null) {
                // THE ENGINE THAT FAILED IS THE CHUNK'S OWN (2026-11-11). For a
                // chunk spoken with an app's voice that is the APP's engine, the
                // one the forced load above could not use. Naming the main
                // setup's engine for the language instead kept the app's dead
                // engine in the search, took the main engine -- often the best
                // backup -- out of it, and for a language with no main engine
                // (an app may have any language) was "" = no retry at all.
                val failedPkg = if (chunkAppVoice != null) chunk.forcedEngine ?: "" else LangStore.engineFor(effectiveLang, modeInt)
                if (retryChunkElsewhere(failedPkg, "no engine could take " + effectiveLang, FAIL_AWAY)) return
                releaseWaitWithoutSpeaking("engine index out of range")
                return
            }
            val tts = wrapper.tts ?: run {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "mTTSIndex refers null tts.")
                if (retryChunkElsewhere(wrapper.rawPkg, wrapper.rawPkg + " has no client", FAIL_AWAY)) return
                releaseWaitWithoutSpeaking("engine has no TextToSpeech")
                return
            }
            // A client this utterance's own load just found dead (clientIsDead
            // sets -1 at once), or one being restored (1), is not spoken into:
            // speak() on it can only fail, one binder call later.
            if (wrapper.state != 2) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, wrapper.rawPkg + " is not ready (state " + wrapper.state + ")")
                if (retryChunkElsewhere(wrapper.rawPkg, wrapper.rawPkg + " is not ready", FAIL_AWAY)) return
                releaseWaitWithoutSpeaking("engine is not ready")
                return
            }
            // A CLIENT CAN BE RE-BOUND BEHIND OUR BACK, AND THIS IS THE ONLY PLACE
            // THAT CAN SEE IT (2026-09-23, from AOSP's TextToSpeech.Connection).
            //
            //     } catch (RemoteException ex) {
            //         Log.e(TAG, method + " failed", ex);
            //         if (reconnect) { disconnect(); initTts(); }
            //         return errorResult;
            //     }
            //
            // Every ordinary client call -- speak, stop, setLanguage, setVoice,
            // getVoices -- goes through runAction with reconnect = true. So a call
            // that lands on an engine as its process dies (DeadObjectException, a
            // RemoteException) makes the framework run initTts() AGAIN, with the
            // same useFallback = true that the init listeners guard against -- and
            // this time mInitListener is already null (dispatchOnInit clears it
            // after the first init), so NO listener of ours hears about it. If the
            // engine is not installed at that instant, which is what an update
            // looks like, the client comes back bound to the default engine: Easy
            // Voice. The wrapper still says state 2 and still names the engine.
            //
            // Speaking through that client is not a wrong voice, it is a hang: our
            // own Stub enqueues the chunk on OUR SynthHandler, behind the very
            // onSynthesizeText that is parked waiting for it. loadVoice's inline
            // detector cannot help when the voice cache says "Do nothing!" and no
            // setLanguage is made, so the check is here, on the client that is
            // about to speak. One Field.get per chunk (the Field is cached in
            // EngineFinder).
            //
            // The cure is the one every other failure on this path already uses:
            // clientIsDead takes the wrapper out of use and asks for the engine's
            // one restore, and this chunk ends through releaseWaitWithoutSpeaking
            // (or goes to another engine) so nothing is left parked.
            val boundNow = EngineFinder.boundEngineOf(tts, wrapper.rawPkg)
            if (!isSameEnginePkg(boundNow, wrapper.rawPkg)) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG,
                    "client for " + wrapper.rawPkg + " is bound to " + boundNow +
                    " -- not speaking through it")
                try { clientIsDead(wrapper, "its client was re-bound to " + boundNow) } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "restore after re-bind: " + ex.toString()) }
                if (retryChunkElsewhere(wrapper.rawPkg, wrapper.rawPkg + " is not reachable", FAIL_AWAY)) return
                releaseWaitWithoutSpeaking("engine client re-bound to another engine")
                return
            }
            // "Current engine: " logs the wrapper that is about to speak --
            // AutoTTS reads f.get(d).e() here, the engine actually selected, not
            // the one the language asked for. Resolving a "preferred" package
            // instead meant a whole getEngine4Language block (the header, one
            // line per enabled language, and the result) in the log for every
            // chunk, which AutoTTS never emits at this point.
            val pkg = wrapper.pkg
            // EVERY CHUNK READS WITH ITS OWN LANGUAGE'S SLIDERS (2026-11-21). The
            // first chunk used to take another language's: in Dual mode the
            // request's language (the screen reader's, English), so a Hindi label
            // was read at English's speed, pitch and volume and Hindi's sliders did
            // nothing for it; in Auto mode with locale spans the LAST chunk's.
            // AutoTTS's, and wrong. The Test button's chunk (bypassed) is its own
            // language whatever the mode: in Dual mode effectiveLang would read
            // its type, which a Test chunk does not have, as English.
            val paramLang = if (bypassed) chunk.iso3() else effectiveLang
            // One walk for all three (owner, 2026-10-01): speed, pitch, volume.
            val voiceParams = chunkAppVoice?.let { intArrayOf(it.speed, it.pitch, it.volume) } ?: LangStore.voiceParamsFor(paramLang)
            val appRate   = voiceParams[0] / 100.0f
            val appPitch  = voiceParams[1] / 100.0f
            val appVolume = voiceParams[2] / 100.0f
            val finalRate   = sysRate  * appRate
            val finalPitch  = sysPitch * appPitch
            val finalVolume = requestVolume * appVolume
            tts.setSpeechRate(finalRate); tts.setPitch(finalPitch)
            if (currentChunk == 1) chunkCounter = 1
            // THE UTTERANCE ID IS NOW UNIQUE, AND IT WAS NOT (owner, 2026-09-09:
            // "speech interruption ka problem").
            //
            // It used to be "${utteranceId}_${chunkCounter}", and neither half
            // separates one utterance from the next: `utteranceId` is a static
            // read from the caller's params and is literally the string "null"
            // whenever the caller sets none, and `chunkCounter` is reset to 1 for
            // every utterance by the line above -- so two consecutive
            // screen-reader utterances, which are one chunk each, both spoke
            // under the id "null_1".
            //
            // That is why the 2026-09-03 attempt to drop stale callbacks with
            // `id != expectedId` broke explore-by-touch instead of fixing it: the
            // check was right and the id was not. The generation makes the id
            // genuinely unique, and the guards below then mean what they say.
            //
            // The framework hands this string back verbatim and cannot alter it:
            // TextToSpeech.speak() passes it as its own AIDL argument, not inside
            // params; TextToSpeechService stores it in UtteranceSpeechItemWith-
            // Params.mUtteranceId, which is protected final on a PRIVATE class of
            // the framework; and every dispatchOn* sends getUtteranceId(). An
            // engine implementation overrides onSynthesizeText, never those.
            val expectedId = callbackId(utteranceId, myGeneration, chunkCounter, retryCount)
            // THE MOMENT THE ENGINE'S FIRST BUFFER ARRIVES. Nothing reads it since
            // the log went, and it stays for one named owner: the latency
            // workstream - the producer gap between text and sound,
            // todo-01MAGHCW7P8SD78GTCAZMDC10N - which measures the gap this stamp
            // is the sound end of. The owner's instruction (2026-12-24) keeps
            // timing-based systems out of the app until that work measures them
            // properly, so the stamp waits for its consumer rather than being
            // rebuilt from nothing. If that work is dropped, this goes with it.
            val listener = makeListener(wrapper, expectedId, null, effectiveLang, chunkAppVoice)
            currentListener = listener
            tts.setOnUtteranceProgressListener(listener)
            val params = buildParams(wrapper, finalVolume)
            if (isStopped || isFlushed) return
            wrapper.listenerSet = true
            if (isForceAccessibility && !wrapper.audioAttrSet) {
                try { tts.setAudioAttributes(accessibilitySpeech); wrapper.audioAttrSet = true } catch (ex: Exception) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, ex.toString()) }
            }
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) {
                (if (first) "speak 1" else "speak 2") + ": " + EasyVoiceLogger.shape(chunkText) +
                    " id=" + expectedId + " engine=" + pkg
            }
            val speakRunnable = Runnable {
                try {
                    // THE COMMIT (owner, 2026-11-04: "stop wala sahi tarike se
                    // nahin hai"). Under syncLock, the monitor onStop releases in,
                    // so the two are ordered: an interrupt first and this chunk is
                    // not spoken; this first and onStop reads speakingPkg = this
                    // engine and stops it. The check above (and the two at the top)
                    // left a window where onStop could read speakingPkg before it
                    // was set, stop nothing, and the chunk played on.
                    // speakingPkg also names whose death would strand this
                    // utterance; set before the call, so a process that dies during
                    // it is still matched.
                    val committed = synchronized(syncLock) {
                        if (myGeneration != synthesisGeneration || isStopped || isFlushed) false
                        else { speakingPkg = pkg; true }
                    }
                    if (!committed) return@Runnable
                    // Under the wrapper's speak lock, with the generation that
                    // flushed it: a late stop for an older utterance sees it and
                    // leaves this one alone (EngineWrapper.stop).
                    val speakResult = synchronized(wrapper.speakLock) {
                        wrapper.flushedGeneration = myGeneration
                        tts.speak(chunkText, TextToSpeech.QUEUE_FLUSH, params, expectedId)
                    }
                    // WHOEVER COMES SECOND STOPS IT. An interrupt after the commit
                    // queued a stop of this engine, and the stop thread can take
                    // speakLock before this speak does: that stop then found
                    // nothing and the chunk would play on. isFlushed is set by an
                    // interrupt (onStop, or the reader's empty utterance after
                    // it); seen now, the engine is stopped again, after the speak.
                    // Stamped like onStop's, so it cannot cut a newer utterance.
                    if (isFlushed) { wrapper.stop(myGeneration); return@Runnable }
                    if (speakResult == 0) {
                        if (first) reportSynthesisWork(System.nanoTime() - workStart)
                        // The engine has the chunk. Everything until its last word is
                        // free time to load the next chunk's language and, on this same
                        // engine, to hand it over with QUEUE_ADD -- so it starts now,
                        // not at onStart. Posted: the speak thread is the one thread
                        // that owns the prefetch slot and the ahead chunk.
                        //
                        // ONLY WHEN A CHUNK IS WAITING (owner, 2026-10-14: "aur bhi aisi
                        // chijen ... faltu mein time badhati hogi ... usi jagah per").
                        // prefetchNextLanguage and queueNextAhead both return at once on
                        // an empty queue, so for the last (or only) chunk -- every swipe
                        // over a one-language label -- the post woke the speak thread to
                        // do nothing, at the moment the engine starts speaking. Nothing
                        // can refill the queue behind this check without posting itself:
                        // retryChunkElsewhere speaks (and so posts) the chunk it puts
                        // back, and a chunk queued ahead exists only when one was waiting.
                        if (synchronized(chunkQueue) { chunkQueue.isNotEmpty() }) {
                            speakHandler.post { prefetchNextLanguage(); queueNextAheadRef() }
                        }
                    } else {
                        EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Speaking failed!!!")
                        speakRefused(wrapper, tts, "refused to speak")
                        if (retryChunkElsewhere(wrapper.rawPkg, wrapper.rawPkg + " refused to speak", FAIL_SPEAK)) {
                            // the chunk is being spoken elsewhere
                        } else if (first) {
                            finishCallback(callback)
                            unlockSynthesis("12")
                        } else {
                            endSynthesis(callback, "5")
                        }
                    }
                } catch (ex: Exception) {
                    speakRefused(wrapper, tts, "threw on speak")
                    if (retryChunkElsewhere(wrapper.rawPkg, wrapper.rawPkg + " threw on speak", FAIL_SPEAK)) {
                        // the chunk is being spoken elsewhere
                    } else if (first) {
                        EasyVoiceLogger.error(EasyVoiceLogger.TAG, "onSynthesis Error: " + ex.message)
                        finishCallback(callback)
                        unlockSynthesis("14")
                    } else {
                        EasyVoiceLogger.error(EasyVoiceLogger.TAG, "onDone Error: " + ex.message)
                        endSynthesis(callback, "6")
                    }
                }
            }
            speakRunnable.run()
        }
        speakChunkRef = { isFirst -> speakChunk(isFirst) }
        speakChunk(true)
        // NO TIMING IN THE KEEP-ALIVE (owner, 2026-12-23: "timing wala jo hai wo
        // nahi rehna chahiye, timing se delay aata hai, mujhe delay nahi chahiye aur
        // kaam sahi chahiye"). This used to feed 32 bytes of silence every 100 ms to
        // keep the client's utterance open, and it is gone: nothing in the framework
        // needs it. Read at android-14.0.0_r1 and at main (frameworks/base,
        // core/java/android/speech/tts), PlaybackSynthesisCallback.audioAvailable
        // answers non-SUCCESS only when the queue item is gone (mItem == null, :179)
        // or the utterance was stopped (mStatusCode != SUCCESS, :183) -- there is no
        // "you have not fed me recently" condition and no timer -- and
        // SynthesisPlaybackQueueItem's playback thread waits on mReadReady while its
        // list is empty and !mStopped && !mDone (:293) with no timeout. mDone is set
        // by done() alone (:193), so an utterance ends when the service says so or
        // the client stops it: an event, never a silence.
        // So the keep-alive holds the utterance the way the path beside it already
        // holds it -- woken by the utterance listener, by onStop and by
        // onEngineProcessGone -- and nothing is polled, paced or delayed. One fewer
        // thread waking ten times a second for the length of every utterance, no
        // queue of silence in front of the first word, and the buffer and the write
        // path untouched.
        if (keepAliveFlag && !callbackDirect) {
            // AutoTTS logs this immediately before k0(callback), and spells it
            // "Keep-live", not "Keep-alive".
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Keep-live activated" }
            synchronized(syncLock) { if (!isStopped && !isFlushed && callback?.hasFinished() == false) startCallback(callback) }
        }
        // Byte for byte AutoTtsService:2165. It is woken by the utterance listener,
        // by onStop, or by onEngineProcessGone -- never by a clock.
        synchronized(syncLock) {
            while (!isStopped && !isFlushed) {
                try { syncLock.wait() } catch (ex: InterruptedException) { break }
            }
        }
        speakingPkg = null
        if (retryOnEngineDeath === retryOnDeath) retryOnEngineDeath = null
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "onSynthesizeText ended" }
        finishCallback(callback)
    }

    // ==========================================================================
    //  SHUTDOWN
    // ==========================================================================
    // THE PIPER VOICES THE LANGUAGE LIST USES, LOADED AS THE SERVICE STARTS
    // (owner, 2026-11-25): a model takes a second or two to load, and the first
    // utterance after a reboot or a kill should not wait for it. At most
    // PiperEngine.KEEP_LOADED, the order the list has them in, on PiperEngine's
    // own thread; the list is read here, the voices on the phone off this thread.
    private fun preloadInAppVoices() {
        val wanted = ArrayList<Triple<String, java.util.Locale, String>>()
        synchronized(LangStore.languages) {
            for (index in 0 until LangStore.languages.size) {
                val entry = LangStore.languages[index]
                if (entry.disabled) continue
                if (!InAppVoices.isInApp(entry.enginePkg)) continue
                val loc = parseVoiceNameAsLocale(entry.localeTag) ?: continue
                wanted.add(Triple(entry.enginePkg, loc, entry.variant))
            }
        }
        backgroundWork.launch {
            // The removed engines' folders, left on the phone by the builds that
            // had them (sherpa-onnx's Piper voices taken back first).
            InAppVoices.deleteRemovedFiles(this@EasyVoiceTtsService)
            val keys = LinkedHashSet<String>()
            for ((engine, loc, variant) in wanted) InAppVoices.resolve(this@EasyVoiceTtsService, engine, loc, variant)?.let { keys.add(it.key) }
            // THE VOICE THIS ENGINE WILL SPEAK WITH IS HELD, NOT MERELY PRELOADED
            // (owner, 2026-12-23: "warm-cold ka jhanjhat hi na ho, seedha chal jaye").
            // preload() loads it too, but a preloaded voice is evicted to make room and
            // is closed when the phone reports memory pressure - and either one puts the
            // whole load back on the next utterance's path. The first voice in the list is
            // the one the engine speaks with; the rest stay preloaded, so they are warm
            // without being held.
            // EVERY ENABLED LANGUAGE, NOT A COUNT AND NOT THE TWO MOST RECENT: holdAll
            // loads every one of them, in the list's order, and logs the set by name with the
            // PSS it costs. Nothing is refused for being large (owner, 2026-12-23 at 11:46).
            //
            // THE FLOOR, SAID PLAINLY, BECAUSE IT IS THE LIMIT OF THIS FIX: a hold cannot
            // outlive the process. When Android reclaims the service, the first utterance
            // after the restart pays the whole load again -- 752 ms to the first word on
            // API 34, 649 ms of it the load, and 475 ms on API 30 (436 ms the load),
            // measured on the emulator; a phone will be worse, not better. Holding takes the
            // load off every utterance the process survives. It does not take it off that
            // one, and nothing here pretends it does.
            PiperEngine.holdAll(this@EasyVoiceTtsService, keys.toList())
            // A voice downloaded before streaming (or whose split did not finish)
            // is split now, in the background (PiperEngine.prepare).
            for (key in InAppVoices.allKeys(this@EasyVoiceTtsService)) {
                if (!InAppVoices.isSplit(this@EasyVoiceTtsService, key)) PiperEngine.prepare(this@EasyVoiceTtsService, key)
            }
        }
    }
    // MEMORY IS SHORT WHILE THE SCREEN READER NEEDS US: a loaded Piper voice is
    // tens of megabytes, given back here (the next chunk loads its voice again).
    //
    // THE LEVELS THAT SAID SO STOPPED ARRIVING (2026-12-23). TRIM_MEMORY_RUNNING_CRITICAL
    // and TRIM_MEMORY_COMPLETE are deprecated in API 35, and from API 34 the
    // platform stopped delivering them, so on Android 14+ the old branch could
    // never be true: a loaded voice was never given back at all, in the process a
    // screen reader depends on. What is still delivered is used instead --
    // onLowMemory(), which the system still calls when it is genuinely short, and
    // TRIM_MEMORY_RUNNING_MODERATE, the highest running level that still arrives.
    // The two old levels are asked for only BELOW API 34, where they still arrive, and
    // TRIM_MEMORY_RUNNING_MODERATE only from API 34 up, so an older phone behaves
    // exactly as it did - it is not made to release its voice at a level it used to
    // ignore. TRIM_MEMORY_UI_HIDDEN is
    // deliberately not one of them: a screen of ours closing says nothing about
    // memory, and giving the voice back there would put a model load in front of
    // the next thing the user hears.
    override fun onLowMemory() {
        super.onLowMemory()
        EasyVoiceLogger.info(EasyVoiceLogger.TAG, "the system is low on memory: giving the loaded voice back")
        releaseLoadedVoice()
    }

    // THE SUPPRESSION COVERS THE WHOLE FUNCTION, NOT ONE STATEMENT (2026-12-23, run
    // #1163). TRIM_MEMORY_RUNNING_CRITICAL, TRIM_MEMORY_COMPLETE and
    // TRIM_MEMORY_RUNNING_MODERATE are ALL deprecated in API 35, and the annotation sat
    // on the first val only, so -Werror failed the build on the MODERATE read while the
    // deprecated-API gate counted the file's suppressions and passed: a gate that counts
    // per file cannot see which line an annotation covers, and the compiler can. One
    // annotation on the function covers both reads, and the count in
    // tools/check/deprecated-allowlist.txt stays three.
    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "onTrimMemory level " + level }
        val legacyCritical = Build.VERSION.SDK_INT < 34 && (
            level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                level >= android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
        // MODERATE IS A 34+ LEVEL HERE (2026-12-23): it is the lowest of the running
        // levels and so arrives far more often than RUNNING_CRITICAL did, and an API
        // 24-33 phone was never missing the old ones. Scoping it keeps the promise
        // above - an older phone releases the voice exactly where it used to.
        val runningModerate = Build.VERSION.SDK_INT >= 34 &&
            level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE
        if (legacyCritical || runningModerate) {
            releaseLoadedVoice()
        }
    }

    private fun releaseLoadedVoice() {
        try { PiperEngine.trim() } catch (_: Throwable) {}
    }
    override fun onDestroy() {
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "onDestroy" }
        // Each step on its own, for the same reason onCreate's steps are: they are
        // independent, and a failure in one must not skip the others. Shutting the
        // engine clients down and releasing the bindings is what stops this
        // process leaking a connection into every TTS engine on the phone, and
        // until 2026-09-11 a throw from stopForeground (or the audio focus
        // release, gone with the request on 2026-10-15) skipped the pool walk
        // that follows.
        try { stopForegroundNow() } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "stopForeground: " + ex.toString()) }
        // Every client the pool still holds, not only the ready ones: a wrapper
        // at -1 can still hold the client that failed, and shutdown() is what
        // releases its session with the system's TTS manager.
        destroyed = true
        try { engineSettled() } catch (_: Throwable) {}
        // Nothing will be spoken by this instance any more: a parked background
        // scan step goes on now instead of waiting for an utterance end.
        try { synthesizingNow = false; ScanYield.speechInFlight = { false }; ScanYield.speechEnded() } catch (_: Throwable) {}
        try { (hintSession as? java.io.Closeable)?.close() } catch (_: Throwable) {}
        hintSession = null
        try { for (wrapper in enginePool) wrapper.release() } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "engine shutdown: " + ex.toString()) }
        try { PiperEngine.release(orderOf(-1)) } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper release: " + ex.toString()) }
        // A client still connecting is in no wrapper yet: its init has not
        // arrived. Its init callback, posted or not yet sent, is dropped with the
        // main handler's messages below, and nothing else would ever release it.
        try { for (client in pendingClients) try { client.shutdown() } catch (_: Throwable) {} } catch (_: Throwable) {}
        pendingClients.clear()
        try { if (defaultEngineWatched) { defaultEngineWatched = false; contentResolver.unregisterContentObserver(defaultEngineObserver) } } catch (_: Throwable) {}
        try { mainHandler.removeCallbacksAndMessages(null) } catch (_: Throwable) {}
        try { speakHandler.removeCallbacksAndMessages(null); speakThread.quitSafely() } catch (_: Throwable) {}
        try { backgroundWork.cancel() } catch (_: Throwable) {}
        if (running?.get() === this) running = null
        super.onDestroy()
    }

    // ==========================================================================
    //  STATICS                     AutoTtsService's fields
    //  pushLanguageSets is s0(): detect sets AND hints, and it may only be called
    //  where the language list was just rebuilt. pushDetectSetsOnly is the
    //  per-utterance one. INVARIANTS #1 and #2.
    // ==========================================================================
    companion object {
        // THREE CLIENTS THAT CANNOT ANSWER IS AN ENGINE THAT IS WEDGED (2026-12-24, TalkBack's MAX_TTS_FAILURES).
        private const val FAILED_BUILDS_MAX = 3
        // Read by EngineFinder's scan: which engine is holding the utterance right now, or null. Written only by
        // speakingPkg's setter above.
        @Volatile @JvmStatic var speakingNowForScan: String? = null
        // THE RUNNING SERVICE, WEAKLY, for the settings scan (EngineFinder, same
        // process): it reads engines through our live clients, hands their voices
        // over, reports a live client that does not answer, and says when it has
        // finished. Weak and cleared in onDestroy, so
        // it never keeps the service alive (the 2026-09-10 appCtx leak was a
        // STRONG static reference to it).
        @Volatile private var running: java.lang.ref.WeakReference<EasyVoiceTtsService>? = null
        // THE TEST BUTTON WAITS ON ITS OWN SCREEN (2026-12-11). Ticks every
        // time an engine of the running service answers (engineSettled); Voice
        // setup collects it with coroutines and asks engineStarting again on
        // each tick, so a Test of a voice whose engine is still starting is
        // spoken once that engine has answered, and the synthesis thread --
        // which the screen reader shares -- never waits for it.
        private val engineEventsFlow = kotlinx.coroutines.flow.MutableStateFlow(0L)
        @JvmStatic val engineEvents: kotlinx.coroutines.flow.StateFlow<Long> get() = engineEventsFlow
        @JvmStatic fun engineStarting(rawPkg: String): Boolean {
            if (rawPkg.isEmpty()) return false
            val svc = running?.get() ?: return false
            return try { svc.engineIsStarting(rawPkg) } catch (_: Throwable) { false }
        }
        // Each instance's serial (orderOf), rising for the life of the process.
        private val nextInstanceSerial = java.util.concurrent.atomic.AtomicInteger()
        // ADPF's target for one utterance's work (see boostSynthesisThread): under
        // it the scheduler eases off, over it it raises the CPU floor.
        //
        // 1 ms IS A CHOSEN TARGET, NOT A MEASURED ONE AND NOT A PLATFORM CONSTANT
        // (2026-12-23). The session's work is measured from entering
        // onSynthesizeText to the first speak() the engine accepts, and nothing
        // waits on this number - it only decides how eagerly the scheduler helps.
        // The app already reports each utterance's actual duration back
        // (reportWork31); nothing reads those reports out or compares them with
        // this target, and that comparison is what would settle the value.
        const val HINT_TARGET_NANOS = 1_000_000L
        // True while onSynthesizeText runs (there is one synthesis thread).
        @Volatile @JvmStatic var synthesizingNow = false
        // THE SCAN READS A LIVE ENGINE THROUGH THE CLIENT WE ALREADY HOLD
        // (owner, 2026-10-01). EngineFinder built a NEW TextToSpeech per engine
        // for every scan -- the background scan right after a cold start
        // included, so every engine was bound twice exactly while the first
        // utterances waited. A client that is ready (state 2), not mid-restore
        // and still bound to its own engine answers getVoices the same way; the
        // scan reads it off the main thread and never shuts it down. Anything
        // less than that and the scan builds its own client, as before.
        @JvmStatic fun liveClientFor(rawPkg: String): TextToSpeech? {
            val svc = running?.get() ?: return null
            return try { svc.liveClient(rawPkg) } catch (_: Throwable) { null }
        }
        @JvmStatic fun liveClientFailed(rawPkg: String, client: TextToSpeech) {
            try { running?.get()?.onLiveClientFailed(rawPkg, client) } catch (_: Throwable) {}
        }
        // "Show persistent notification" was switched, on one of the app's own
        // screen (the Advanced tab). ON: a start is sent while the
        // screen shows, so the foreground service begins now rather than on the
        // next utterance in the background (see onStartCommand). OFF: only a
        // running service is told, so switching it off never creates one just to
        // stop it again.
        // OFF ended the STARTED state too from 2026-11-06 to 2026-11-11 (stopSelf).
        // It no longer does: the service keeps itself started while it is in use,
        // so that Android restarts it after a kill (keepStarted), and OFF only
        // drops the foreground state and its notification.
        @JvmStatic fun applyForegroundSetting(ctx: android.content.Context) {
            try {
                if (showNotificationFlag) ctx.startService(android.content.Intent(ctx, EasyVoiceTtsService::class.java))
                else running?.get()?.let { service -> service.onMainThread {
                    if (service.isForegroundActive()) service.stopForegroundNow()
                } }
            } catch (ex: Throwable) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "applyForegroundSetting: " + ex.toString())
            }
        }

        // OUR OWN START (keepStarted); onStartCommand tells it from a screen's.
        private const val ACTION_KEEP_STARTED = "com.sachinbaria.easyvoice.action.KEEP_STARTED"
        // Carried by that start when the screen reader is to be recalled once the
        // service holds its engines (recallWhenBound); the value says why.
        private const val EXTRA_RECALL = "com.sachinbaria.easyvoice.extra.RECALL"

        // TALKBACK COMES BACK TO EASY VOICE BY ITSELF (2026-11-11). Read in
        // TalkBack's source (FailoverTextToSpeech): after three failed speaks it
        // moves to the next installed engine and stays there; what brings it back
        // is its ContentObserver on Settings.Secure.TTS_DEFAULT_SYNTH, whose
        // updateDefaultEngine() switches to the system's default engine -- and
        // does NOTHING when it is already on it ("if (ttsEngine == null ||
        // !ttsEngine.equals(defaultTtsEngine))"). So when Easy Voice IS the
        // default engine, telling that setting's observers to look again
        // (ContentResolver.notifyChange, flags 0: no sync) brings TalkBack back
        // if a kill moved it away, and changes nothing if it did not. Allowed for
        // any app (AOSP ContentService.notifyChange -> checkContentProviderAccess:
        // the "settings" provider is exported and asks no permission). Nothing is
        // written. Sent at the moments a screen reader may have moved away:
        // Android restarting us after a kill, the app being opened, Easy Voice
        // being updated (afterAppUpdated), and this process's engines becoming
        // ready (the startup walk's end, 2026-11-21: a reader that failed over
        // while we were starting cold comes back once we can answer).
        @JvmStatic fun recallScreenReader(ctx: android.content.Context, why: String) {
            try {
                val resolver = ctx.contentResolver
                val default = android.provider.Settings.Secure.getString(
                    resolver, android.provider.Settings.Secure.TTS_DEFAULT_SYNTH)
                if (default != ctx.packageName) return
                resolver.notifyChange(android.provider.Settings.Secure.getUriFor(
                    android.provider.Settings.Secure.TTS_DEFAULT_SYNTH), null, 0)
                // AT INFO, SO A FIELD REPORT CAN BE SETTLED FROM LOGCAT (owner, 2026-12-23:
                // "engines stop binding after an update"). This is the one event that answers
                // whether the recall ran and why; at debug it reached the log file only when
                // logging was switched on, and never logcat at all. One line, nothing else.
                EasyVoiceLogger.info(EasyVoiceLogger.TAG, "asked the screen reader to use the default engine again (" + why + ")")
            } catch (ex: Throwable) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "recallScreenReader: " + ex.toString())
            }
        }
        // THE FOREGROUND SERVICE IS STARTED AGAIN WHENEVER ONE OF THE APP'S SCREENS
        // SHOWS (owner, 2026-11-06), from EvActivity.onResume.
        //
        // Read in AOSP main (ActiveServices, ServiceRecord), not assumed: from
        // Android 15, for an app targeting 35+ (USE_NEW_BFSL_LOGIC, ours is 37),
        // startForeground() from the background is allowed only by the reasons
        // getFgsAllowStart_new() combines -- [no-binding] and [by-bindings], NOT
        // [in-bind-service]. TalkBack's TextToSpeech binds us THROUGH the system
        // (TextToSpeech's isSystem = true -> TextToSpeechManagerPerUserService,
        // BIND_AUTO_CREATE | BIND_SCHEDULE_LIKE_TOP_APP), so the binder is
        // system_server: its REASON_SYSTEM_UID lands only in [in-bind-service],
        // and canBindingClientStartFgsLocked() skips a persistent client. So every
        // cold start by TalkBack -- reboot, update, a kill -- had its foreground
        // start refused, unless battery optimization is off
        // (isAllowlistedForFgsStartLOSP: the device-idle except-idle allowlist) --
        // exactly what the owner saw on 2026-09-17. On Android 12-14 the legacy
        // logic counted [in-bind-service], so it worked there.
        //
        // A screen in front is the documented exemption (REASON_PROC_STATE_TOP):
        // startService() -> onStartCommand -> startForeground() is allowed. It
        // also makes the service STARTED, which is what START_STICKY restarts.
        // Nothing is sent when the service already runs in the foreground.
        // EASY VOICE WAS UPDATED (owner, 2026-11-21: "application update hone ke
        // time per Kuchh TTS fail ho Jaate Hain"). Read in AOSP main, not assumed:
        //   * InstallPackageHelper.commitInstallPackages freezes the package
        //     (freezePackageForInstall, REASON_PACKAGE_UPDATED); PackageFreezer
        //     calls killApplication, whose KILL_APPLICATION_MSG is
        //     forceStopPackageLocked. Our process dies, our started service is
        //     brought down WITHOUT a restart, so keepStarted cannot help, and
        //     nothing of ours runs until something binds us again.
        //   * TalkBack's FailoverTextToSpeech (master): every speak on the dead
        //     client is ERROR -> attemptTtsFailover; the first two re-create the
        //     client to us (setTtsEngine shuts the one still connecting down),
        //     the third moves to the next engine (Google) with the failures
        //     reset, and it stays there until TTS_DEFAULT_SYNTH changes
        //     (updateDefaultEngine) or TalkBack restarts. A package installer's
        //     own screens are read out during the install, so three failures
        //     come at once: after the update every language was read by Google
        //     until Easy Voice was opened.
        //   * BroadcastHelper sends ACTION_MY_PACKAGE_REPLACED to this package
        //     alone (targetPackage) once the install is done, with a temporary
        //     allowlist (getTemporaryAppAllowlistBroadcastOptions(
        //     REASON_PACKAGE_REPLACED)), so a manifest receiver gets it and may
        //     start the service.
        // So the update itself is the event (AppUpdatedReceiver): the reader is
        // recalled (a reader that already failed over comes back), and the
        // service is started, so the reader's next connection finds this process
        // and its engines already running instead of a cold start it can fail
        // over during. Only when Easy Voice is the default engine.
        @JvmStatic fun afterAppUpdated(ctx: android.content.Context) {
            val app = ctx.applicationContext
            val default = try {
                android.provider.Settings.Secure.getString(app.contentResolver, android.provider.Settings.Secure.TTS_DEFAULT_SYNTH)
            } catch (_: Throwable) { null }
            if (default != app.packageName) return
            recallWhenBound(app, "Easy Voice was updated")
        }
        // THE SCREEN READER IS RECALLED ONLY ONCE EASY VOICE HOLDS ITS ENGINES
        // (owner's log, 2026-11-25: "jaise hi application ko update kiya ... us
        // TTS se koi language read nahin kari" -- Google TTS refused Hindi,
        // setLanguage = -2, and never answered a speak, not even with onStop,
        // until its process was killed; the same as "force stop karta hun to
        // Google mar jata hai", 2026-09-23, and "ram ko clear karke ... fir
        // chalna shuru ho jata hai", 2026-11-11).
        //
        // The order was the fault, and it is read in the sources, not assumed:
        //   * during the install our process is dead, so TalkBack fails over to
        //     the next engine -- Google -- and reads the installer's own screens
        //     with it (see afterAppUpdated above);
        //   * the recall (notifyChange of TTS_DEFAULT_SYNTH) reaches TalkBack's
        //     FailoverTextToSpeech.updateDefaultEngine -> setTtsEngine, whose
        //     first act is TextToSpeechUtils.attemptTtsShutdown(tts): its
        //     Google client is shut down AT ONCE, while it may still be speaking;
        //   * that client was the only binding Google's TTS service had (ours
        //     died with our process), and AOSP's ActiveServices brings a service
        //     that is neither started nor bound down -- Google's service was
        //     destroyed mid-sentence, and re-created a moment later in the same
        //     process by our own bind. Google came out of that refusing Hindi.
        // Recalling AFTER our own keep-alive binding to every engine a language
        // uses is in place (onCreate's initAllEngines binds the first wave
        // before it returns; onStartCommand always runs after onCreate) means
        // TalkBack leaving Google takes away one binding of two: the service
        // stays, TalkBack's request is only stopped (stopForApp). So the recall
        // goes through the service's own start: onStartCommand does it.
        // WHAT A LOG STARTS WITH WHEN IT IS SWITCHED ON (owner's log, 2026-11-25).
        // That log was switched on after the problem began, so it named neither
        // the build nor what any engine had answered: the one line that said why
        // Google was refusing Hindi had been written before logging was on.
        // Called by the Advanced tab's switch; a process that starts with
        // logging on writes its version in onCreate instead.
        @JvmStatic fun logStateNow() {
            try {
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) {
                    "Logging on: Easy Voice " + BuildConfig.VERSION_NAME + " build " + BuildConfig.VERSION_CODE +
                        ", Android " + android.os.Build.VERSION.RELEASE + " (API " + android.os.Build.VERSION.SDK_INT + ")"
                }
                val service = running?.get()
                if (service == null || service.destroyed) {
                    EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "the TTS service is not running" }
                    return
                }
                service.onMainThread { service.logEngines() }
            } catch (ex: Throwable) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "logStateNow: " + ex.toString())
            }
        }
        // THE START THAT HAPPENS WHILE THE APP IS VISIBLE (owner, 2026-12-23, via main: "for foreground services
        // there are already APIs ... use them"). While-in-use capability is conferred by starting the service
        // while the app is on screen, and today every start is a background one: from onCreate after TalkBack
        // binds us, and from recallWhenBound. This is the same start made at a moment the platform counts, and
        // it is ADDITIVE - nothing is removed, because the started state is what makes the system restart us
        // after a kill, which is the recovery path the owner relies on. Whether it can be the only start is a
        // measurement (open the app, leave it, kill it, see whether the service comes back), not an opinion.
        @JvmStatic fun startFromVisibleMoment(ctx: android.content.Context) {
            try {
                val app = ctx.applicationContext
                val intent = android.content.Intent(app, EasyVoiceTtsService::class.java).setAction(ACTION_KEEP_STARTED)
                // THE RECALL A COLD OPEN WANTED RIDES THIS START (2026-12-24). It used to
                // make a start of its own, so opening the app sent two starts and two
                // onStartCommands for one moment. One moment, one start: the reason is
                // carried here and onStartCommand does the recall, exactly as before.
                recallOnNextStart?.let { why -> recallOnNextStart = null; intent.putExtra(EXTRA_RECALL, why) }
                app.startService(intent)
            } catch (ex: Throwable) {
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "visible-moment start: " + ex.toString() }
            }
        }
        // A recall asked for while no service instance exists (MainActivity, on a cold
        // open). Cleared as it is used; if no start follows, nothing is lost, because the
        // startup walk's own end recalls anyway.
        @Volatile private var recallOnNextStart: String? = null
        // THE RECALL, WITHOUT A START OF ITS OWN (2026-12-24). It used to start the
        // service with EXTRA_RECALL, and every screen's resume already starts it, so an
        // app open sent two starts for one moment. Now: with the service up, the running
        // instance recalls directly (no start at all); with none up, the reason is left
        // for the start that follows, which is the visible-moment one every screen makes.
        @JvmStatic fun recallWhenBound(ctx: android.content.Context, why: String) {
            try {
                val app = ctx.applicationContext
                val default = android.provider.Settings.Secure.getString(
                    app.contentResolver, android.provider.Settings.Secure.TTS_DEFAULT_SYNTH)
                if (default != app.packageName) return
                val service = running?.get()
                if (service != null && !service.destroyed) {
                    service.onMainThread { service.recallWhenEveryEngineIsHeld(why) }
                    return
                }
                recallOnNextStart = why
            } catch (ex: Throwable) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "recallWhenBound: " + ex.toString())
            }
        }
        // THE ONE PLACE A SCREEN'S RESUME IS HANDLED (2026-12-23). A cold open made three onStartCommands
        // for one moment - MainActivity's recallWhenBound, EngineFinder.mainScreen's visible-moment start,
        // and restoreForegroundFromScreen - and every later return made two. Now there is one function, and
        // what it does is exactly what happened before, not more:
        //   * notification switch ON: one visible-moment start per resume (that is the start that confers
        //     while-in-use), and the foreground is put up on the instance already there instead of asking
        //     for a second start;
        //   * notification switch OFF: NO start from here. That start stays where it already was - the main
        //     screen's own visible moment (EngineFinder.mainScreen) - so a screen that never started the
        //     service still does not. Widening it to every screen would be a behaviour change nobody asked
        //     for, and this function is named for where it is called, not for how wide it reaches.
        @JvmStatic fun screenInFront(ctx: android.content.Context) {
            if (!showNotificationFlag) return
            startFromVisibleMoment(ctx)
            val service = running?.get() ?: return
            if (service.destroyed || service.isForegroundActive()) return
            service.onMainThread {
                // A screen in front is allowed to start it, so an earlier refusal
                // is cleared here, as onStartCommand clears it for a screen's start.
                service.foregroundRefused = false
                noteForegroundRefused(false)
                if (!service.isForegroundActive()) service.startForegroundIfPossible()
            }
        }
        // ONE RECEIVER FOR THE PROCESS, BOTH JOBS ON IT (2026-12-24). This class used to
        // register a receiver of its own for the same four package actions plus the
        // voice-data one: one broadcast delivered twice while the service ran, and this
        // half of it missing entirely while it did not. EngineFinder's receiver lives as
        // long as the process, so it hands this half here, through the running instance.
        @JvmStatic fun enginePackageEvent(intent: android.content.Intent?) {
            val event = intent ?: return
            try { running?.get()?.let { service -> service.onMainThread { service.handlePackageIntent(event) } } } catch (_: Throwable) {}
        }
        @JvmStatic fun voiceDataInstalledFromSystem() {
            try { running?.get()?.let { service -> service.onMainThread { service.voiceDataInstalled() } } } catch (_: Throwable) {}
        }
        // Every scan ends here, whichever screen or service started it.
        @JvmStatic fun scanFinished() {
            try { running?.get()?.onScanFinished() } catch (_: Throwable) {}
        }
        // Is the running service's startup walk still building its engines'
        // clients? EngineFinder's scan waits for it rather than binding every
        // engine a second time; the walk's end asks for the scan again.
        @JvmStatic fun startupWalkPending(): Boolean = try {
            running?.get()?.let { !it.destroyed && it.initializingIndex < it.walkList.size } ?: false
        } catch (_: Throwable) { false }
        // THE NATIVE METHODS LIVE HERE, NOT IN A CLASS OF THEIR OWN (owner,
        // 2026-09-09: "vah sari native method aa jaaye, alag se class na bane").
        // They used to sit in a `NativeEngine` object, which survived R8 as its
        // own class in the decompiled APK -- a class carrying native methods
        // cannot be renamed or merged away, because JNI resolves by symbol name.
        //
        // @JvmStatic ON A COMPANION `external fun` IS THE ONE FORM THAT WORKS,
        // and the other two were compiled and rejected rather than reasoned
        // about (kotlinc 2.4.20, read back with javap):
        //
        //   instance member          -> native on the class, but needs an
        //                               instance, and nine call sites are
        //                               instance methods while three are here
        //   plain companion member   -> native lands on EasyVoiceTtsService$Companion,
        //                               so the separate class is still there and
        //                               the symbol gains _00024Companion
        //   @JvmStatic companion     -> `public static final native` on
        //                               EasyVoiceTtsService ITSELF. One class,
        //                               callable unqualified from both scopes.
        //
        // System.loadLibrary is safe where it is, and that was verified too: the
        // companion's init block compiles INTO EasyVoiceTtsService.<clinit>
        // (javap shows the ldc "easyvoice" + invokestatic System.loadLibrary
        // right there), so touching any of these statics initialises the class
        // and loads the library first. It is not left to the companion being
        // touched separately.
        init { System.loadLibrary("easyvoice") }

        // The segmenter's settings, held by the core until the next call (owner,
        // 2026-11-20): codes = latinFallback, nonLatinFallback, mode,
        // numberSpecific, punctuationSpecific, emojiSpecific, neutralDefault;
        // values = numberMode, punctuationMode, emojiMode, punctuationInFlow,
        // smartNumber, smartNumberGroupSize, neutralType,
        // disableAdvancedDetection, detect, singleStops (booleans 0/1).
        @JvmStatic external fun setReadingSettings(codes: Array<String>, values: IntArray)
        // processDirect, nativeFoldAndDetect AND detectWindowOrSpans ARE NO LONGER DECLARED
        // HERE (2026-12-25). The app reads through PortDirect, in Kotlin, and naming the
        // native entry points was the last thing that made the C++ the app's detector. The
        // C++ bodies are still compiled, because eight harnesses in tools/verify link those
        // three symbols by name - that deletion is its own change, with the retirement of
        // those harnesses in it. Nothing below this line calls them.
        @JvmStatic external fun setIsoMap(iso2: Array<String>, iso3: Array<String>)
        @JvmStatic external fun setLanguageHints(langs: Array<String>)
        @JvmStatic external fun setDetectSets(detectOkIso3: Array<String>, enabledLangs: Array<String>)
        // An utterance is starting: the core's own worker checks that the
        // detector's tables are still in the page cache and reads back what the
        // kernel dropped (image_warm.h). One mutex and a signal here.
        @JvmStatic external fun nativeRewarmTables()

        // AutoTtsService.s0, "updateLanguage2LetterCodes". It rebuilds the enabled
        // two-letter set from the language list and pushes it to the detector:
        //
        //     n.f.clear(); n.f.addAll(codes);
        //     clsCLD2.i(c3.n.f);        // -> nativeSetLanguageHints
        //
        // AutoTTS runs it from eleven places -- every radio in
        // onRadioButtonClicked, the Modes and Voices tab builds, and the
        // service's own list loader -- so it is a companion function here rather
        // than a private method: the settings screens rebuild the list too, and
        // they have no service instance to call.
        //
        // Ours used to push the hints only in onCreate, so a mode switch left the
        // native detector running on the hints it was given at process start.
        @JvmStatic
        fun pushLanguageSets(): HashSet<String> {
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "updateLanguage2LetterCodes" }
            val version = LangStore.listVersion.get()
            val enabledSet = refillEnabledIso2(true)
            val detectOk = detectOkIso3()
            if (sendDetectSets(detectOk, enabledSet, always = true)) {
                synchronized(sentDetectLock) { pushedListVersion = version }
            }
            // The SAME hints in the SAME order are not sent again (owner,
            // 2026-10-01). setLanguageHints builds a new HintState, and a new
            // HintState drops the native CLD2 answer cache's span table -- so
            // every screen resume, which rebuilds an identical list, emptied the
            // cache the next utterance would have hit. Order is compared, not
            // just membership: it decides which 64 survive the native cap.
            val hints = enabledSet.toTypedArray()
            // The main setup's sets and hints, for applyAppLanguages to add an
            // app's languages to (per-app voice).
            synchronized(sentDetectLock) { mainDetectOk = HashSet(detectOk); mainEnabled = HashSet(enabledSet); mainHints = hints }
            val sameHints = synchronized(sentDetectLock) { sentHints?.contentEquals(hints) == true }
            if (!sameHints) {
                try {
                    setLanguageHints(hints)
                    feedPortSettings("setLanguageHints") { EngineSettings.setLanguageHints(hints) }
                    synchronized(sentDetectLock) { sentHints = hints }
                } catch (_: Throwable) { synchronized(sentDetectLock) { sentHints = null } }
            }
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " " + enabledSet.toString() }
            return enabledSet
        }
        // c3.n.f: ONE HashSet for the life of the process, cleared and refilled
        // by s0() rather than replaced. That is not a detail -- a HashMap's
        // table never shrinks on clear(), so the iteration order of a later
        // refill depends on how large the set has ever been, and the order is
        // what decides WHICH 64 codes survive nativeSetLanguageHints' cap when
        // more than 64 languages are enabled. A fresh HashSet each time would
        // always iterate at the small table size and keep a different 64.
        @JvmField val enabledIso2: HashSet<String> = HashSet()
        private fun refillEnabledIso2(logUnmapped: Boolean): HashSet<String> {
            val ordered = ArrayList<String>()
            synchronized(LangStore.languages) {
                var enabledIdx = 0
                while (enabledIdx < LangStore.languages.size) {
                    val entry = LangStore.languages[enabledIdx]
                    enabledIdx++
                    if (entry.disabled || entry.enginePkg.isEmpty() || entry.enginePkg.equals("disable", true)) continue
                    val iso2 = IsoCodes.toIso2(entry.iso3)
                    if (iso2 != null) { if (!ordered.contains(iso2)) ordered.add(iso2) }
                    else if (logUnmapped) EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "unmapped language code: " + entry.iso3 }
                }
                enabledIso2.clear()
                enabledIso2.addAll(ordered)
            }
            return enabledIso2
        }
        private fun detectOkIso3(): ArrayList<String> {
            val detectOkList = ArrayList<String>()
            synchronized(LangStore.languages) {
                var detectIdx = 0
                while (detectIdx < LangStore.languages.size) {
                    val entry = LangStore.languages[detectIdx]
                    detectIdx++
                    if (!entry.disabled) detectOkList.add(entry.iso3)
                }
            }
            return detectOkList
        }
        // The detect sets ALONE. This has no AutoTTS counterpart: their detector
        // reads c3.n.c and c3.n.f live from Java, ours lives in C++ and has to be
        // told, so the sets are refreshed per utterance. The HINTS are not
        // refreshed here, and that distinction matters -- see pushLanguageSets.
        // NOT EVEN BUILT when the list has not changed (owner, 2026-10-01):
        // the sets come only from entries' iso3 / engine / disabled and from
        // which entries are in the list, and LangStore.listVersion moves on
        // every one of those writes. Read BEFORE the walk, so a change during
        // it leaves the recorded version behind and the next utterance builds
        // again. Recorded only when the core holds the sets (sendDetectSets
        // true), so a push that threw is retried.
        @JvmStatic
        fun pushDetectSetsOnly() {
            val version = LangStore.listVersion.get()
            synchronized(sentDetectLock) { if (version == pushedListVersion) return }
            val enabledSet = refillEnabledIso2(false)
            val detectOk = detectOkIso3()
            synchronized(sentDetectLock) { mainDetectOk = HashSet(detectOk); mainEnabled = HashSet(enabledSet) }
            if (sendDetectSets(detectOk, enabledSet, always = false)) {
                synchronized(sentDetectLock) { pushedListVersion = version }
            }
        }
        // AN APP'S LANGUAGES IN THE DETECTOR (per-app voice, owner 2026-11-10:
        // "add language per click karta hun ... Puri list aani chahie"). An app
        // may tick a language the main setup does not have; while that app is in
        // front the detector must be able to name it, so the core holds the main
        // sets and hints PLUS the app's languages -- the same additions ticking
        // them on the Configuration tab would make -- and the main ones again as
        // soon as no such app is in front. Called once per utterance with the
        // languages the app in front reads with its own voice (none: no app).
        // Nothing is sent when nothing changes: compared, as the per-utterance
        // push is, with what the core holds. With no app languages and none left
        // in the core, it returns before taking the lock -- the switch off costs
        // one boolean read.
        @JvmStatic
        fun applyAppLanguages(appIso3: Collection<String>) {
            if (appIso3.isEmpty() && !appSetsActive) return
            synchronized(sentDetectLock) {
                val okMain = mainDetectOk ?: return
                val enabledMain = mainEnabled ?: return
                val hintsMain = mainHints ?: return
                // NOTHING CHANGED SINCE THE LAST CALL (owner, 2026-11-20): the same
                // app languages (the caller keeps an equal set as the same object)
                // over the same main sets (every push replaces them) with the core
                // still holding what that call sent. Every utterance with an app in
                // front copied the main sets, compared them and built the hints again.
                if (appIso3 === appAppliedFor && okMain === appAppliedOk && enabledMain === appAppliedEnabled &&
                    hintsMain === appAppliedHints && sentDetectOk != null && sentHints != null) return
                val ok = HashSet(okMain)
                val enabled = HashSet(enabledMain)
                val hints = ArrayList(hintsMain.asList())
                for (iso3 in appIso3) {
                    ok.add(iso3)
                    val iso2 = IsoCodes.toIso2(iso3) ?: continue
                    enabled.add(iso2)
                    if (!hints.contains(iso2)) hints.add(iso2)
                }
                if (ok != sentDetectOk || enabled != sentEnabled) {
                    try {
                        setDetectSets(ok.toTypedArray(), enabled.toTypedArray())
                        feedPortSettings("setDetectSets") { EngineSettings.setDetectSets(ok.toTypedArray(), enabled.toTypedArray()) }
                        sentDetectOk = ok
                        sentEnabled = enabled
                    } catch (_: Throwable) {
                        sentDetectOk = null
                        sentEnabled = null
                        pushedListVersion = -1L
                    }
                }
                val hintArray = hints.toTypedArray()
                if (sentHints?.contentEquals(hintArray) != true) {
                    try {
                        setLanguageHints(hintArray)
                        feedPortSettings("setLanguageHints") { EngineSettings.setLanguageHints(hintArray) }
                        sentHints = hintArray
                    } catch (_: Throwable) { sentHints = null }
                }
                appSetsActive = appIso3.isNotEmpty()
                if (sentDetectOk != null && sentHints != null) {
                    appAppliedFor = appIso3; appAppliedOk = okMain; appAppliedEnabled = enabledMain; appAppliedHints = hintsMain
                } else appAppliedFor = null
            }
        }
        private var appAppliedFor: Collection<String>? = null
        private var appAppliedOk: Set<String>? = null
        private var appAppliedEnabled: Set<String>? = null
        private var appAppliedHints: Array<String>? = null
        // WHAT THE CORE HOLDS NOW (owner, 2026-10-01: "jab badle tabhi bhejo").
        // The per-utterance push marshalled both arrays across JNI and rebuilt
        // two unordered_sets in C++ every time, though the language list changes
        // only when a settings screen rebuilds it. Compared as SETS: the core
        // stores them as unordered_sets, so order cannot change what it holds,
        // and enabledIso2 is one HashSet refilled in place whose iteration order
        // may move. A push that throws is not remembered, so the next utterance
        // tries again. pushLanguageSets (= s0) always sends, as AutoTTS's s0 does,
        // and records what it sent.
        private val sentDetectLock = Any()
        private var sentDetectOk: Set<String>? = null
        private var sentEnabled: Set<String>? = null
        private var sentHints: Array<String>? = null
        private var pushedListVersion = -1L
        // The main setup's sets and hints as last worked out (pushLanguageSets,
        // pushDetectSetsOnly), and whether the core may hold an app's languages
        // on top of them (applyAppLanguages).
        private var mainDetectOk: Set<String>? = null
        private var mainEnabled: Set<String>? = null
        private var mainHints: Array<String>? = null
        @Volatile private var appSetsActive = false
        // True when the core now holds these sets (already did, or just sent).
        private fun sendDetectSets(detectOk: List<String>, enabled: Set<String>, always: Boolean): Boolean {
            val okNow = HashSet(detectOk)
            val enabledNow = HashSet(enabled)
            synchronized(sentDetectLock) {
                if (!always && okNow == sentDetectOk && enabledNow == sentEnabled) return true
                try {
                    setDetectSets(okNow.toTypedArray(), enabledNow.toTypedArray())
                    feedPortSettings("setDetectSets") { EngineSettings.setDetectSets(okNow.toTypedArray(), enabledNow.toTypedArray()) }
                    sentDetectOk = okNow
                    sentEnabled = enabledNow
                    return true
                } catch (_: Throwable) {
                    sentDetectOk = null
                    sentEnabled = null
                    pushedListVersion = -1L
                    return false
                }
            }
        }
        @JvmField val chunkQueue: ArrayList<Pair<Int, TextChunk>> = ArrayList()
        @Volatile @JvmField var engineList: ArrayList<String> = ArrayList()
        @Volatile @JvmField var voiceList: ArrayList<String> = ArrayList()
        @Volatile @JvmField var dedicatedEnginesFlag = false
        // @Volatile ADDED ON THE OWNER'S OVERRIDE (2026-09-10). This file used
        // to record it as "left alone deliberately" because AutoTTS's K is a
        // plain static and rule 5 forbids a "defensive" change. The owner has
        // reversed that, and the read is genuinely cross-thread: speakChunk
        // WRITES it (`if (currentChunk == 1) chunkCounter = 1`) and READS it
        // into expectedId, and speakChunk is reached from three threads -- the
        // synthesis thread for the first chunk and the SPEAK THREAD from onDone's
        // post (which also does chunkCounter++; until 2026-10-01 that was the main
        // looper, and an empty queue was ended on a BINDER thread directly).
        // The main-looper write and the binder-thread read are ordered only by
        // the two binder round trips that happen to sit between them, which is
        // a practical barrier and not a guarantee. A stale read builds the
        // wrong expectedId, and every callback for that chunk is then dropped
        // by the id guard -- silence, not a crash, which is the failure this
        // app can least afford to leave to luck.
        @Volatile @JvmField var chunkCounter = 0
        @Volatile @JvmField var utteranceId = ""
        // ANDROID 17 AND ABOVE: THE FOREGROUND SERVICE IS THE DEFAULT (2026-12-24, the build the
        // owner asked for). From API 37 the platform silences an app's own audio playback unless
        // a foreground service of type mediaPlayback is up while the app is in the background,
        // so "Show persistent notification" is ON there from the start rather than OFF; below 37
        // nothing changes, because nothing there needs it and the switch is the owner's choice.
        // One place answers the question, so the stored default, the field's own initial value
        // and any later reader cannot disagree.
        @JvmStatic fun notificationDefaultOn(): Boolean = android.os.Build.VERSION.SDK_INT >= 37
        @Volatile @JvmField var showNotificationFlag = notificationDefaultOn()
        // THE REFUSAL, WHERE A SCREEN CAN READ IT (2026-12-24). foregroundRefused is per instance
        // and decides whether an utterance retries the start; this is the same fact made
        // observable, so the switch on the Advanced screen can stop claiming ON while the start
        // is being refused. A StateFlow, not a re-read on resume: the refusal happens on this
        // process's main thread while that screen is in front, and the screen has to be honest
        // the moment it latches.
        private val foregroundRefusedFlow = MutableStateFlow(false)
        @JvmStatic val foregroundRefusedState: StateFlow<Boolean> = foregroundRefusedFlow.asStateFlow()
        @JvmStatic fun noteForegroundRefused(refused: Boolean) {
            if (foregroundRefusedFlow.value != refused) foregroundRefusedFlow.value = refused
        }
        // Announcements from the developer (Announcements.kt): on unless switched off.
        @Volatile @JvmField var announcementsFlag = true
        @Volatile @JvmField var localeSpansFlag = false
        // PER-APP VOICE (owner, 2026-11-10). When the master switch is ON and the
        // app in front has languages set up for it, those languages are read with
        // THE APP'S voice for each (engine, voice, variant, speed, volume, pitch).
        // Every language not set up for the app, every app with nothing set up --
        // and the whole service when the switch is OFF or Usage Access is not
        // granted -- behaves exactly as before: a pure override, never a change to
        // the normal path. The map is replaced whole, never changed in place,
        // like backupLangs (LangStore's per-app functions are its only writers).
        @Volatile @JvmField var perAppVoiceFlag = false
        @Volatile @JvmField var perAppSetups: Map<String, LangStore.AppSetup> = emptyMap()

        // The foreground app the user is reading, for the per-app voice feature.
        // THERE IS NO TIMER HERE ANY MORE (J-24, 2026-12-23; owner: "timing only
        // adds delay, I want no delay and the work correct"). It used to keep the
        // answer for 800 ms, then read a ten-minute window that moved forward, with
        // five seconds of slack for events the store received late -- three
        // timers, and every one of them could answer with the previous app: a
        // switch that happened inside any of those windows was invisible. The read
        // is now the whole history the store holds, every time, and the last
        // resume in it is the answer. Nothing is cached, so nothing can be stale,
        // and a late-stored event is inside the next read by construction rather
        // than by a slack constant.
        //
        // WHAT IT COSTS, said plainly: below Android 15 the full query sends every
        // event of every app in the store's history (Android 15 filters it to
        // resumes in the system, UsageEventsQuery), so on those phones this is one
        // expensive read per utterance where there used to be a cached answer.
        // That is the trade the owner chose, and it is the only correct route
        // available: see docs/jugaad.md J-24 for why no event callback exists for
        // a non-system app (ActivityManager's uid-importance listener is
        // @SystemApi; an AccessibilityService is a different kind of app; the
        // maintained libraries wrap this same query).
        // What kind of failure handed a chunk over (failureIsLasting).
        private const val FAIL_AWAY = 0
        private const val FAIL_LOAD = 1
        private const val FAIL_SPEAK = 2
        // Only the idle fallback has a span, and it is not a foreground signal:
        // "no resume anywhere in the store" means the app was foregrounded before
        // the store's own retention, so the answer is the most recently used app.
        private const val FG_STATS_WINDOW_MS = 4L * 60L * 60L * 1000L

        // USAGE ACCESS, decided the way the system itself decides it (2026-11-11).
        // AOSP's UsageStatsService (BinderService.hasQueryPermission) allows a
        // query when the app op is ALLOWED, and when it is DEFAULT it asks the
        // PACKAGE_USAGE_STATS permission instead. This read only ALLOWED, so a
        // phone where the op stays DEFAULT and the permission is granted (a
        // grant through adb or a device policy, some makers' builds) was told
        // "no access" and per-app voice never ran there. The op is read with
        // checkOpNoThrow(String, int, String) on every Android: deprecated at
        // API 29 for unsafeCheckOpNoThrow and current again -- in the SDK 37 jar
        // unsafeCheckOpNoThrow is the deprecated one (read with javap).
        //
        // ANSWERED FROM MEMORY ON THE SPEAKING PATH (owner, 2026-11-19: "Ram mein le
        // jaane layak ... application ko aur fast"). With App configuration on, the
        // question went across a binder to AppOps before the first word every time
        // the 800 ms foreground answer had aged. The answer changes only when usage
        // access is switched for this app, and AppOpsManager.startWatchingMode
        // reports exactly that -- read in AOSP main: public, "you can watch op
        // changes only for your UID", the callback arriving on a binder thread.
        // So the answer lives in memory -- the screens read the same one -- and is
        // forgotten on that callback; the generation stops an answer read just
        // before a change from being kept after it. The callback lands long before
        // a user switching access in Settings can come back to the app.
        //
        // The watch is registered once, before the first read, under a lock (two
        // threads ask: the synthesis thread and the screens). An answer is kept
        // only once the watch is in place and only if no change arrived while it
        // was being read; were Android ever to refuse the watch (it does not for
        // our own uid), nothing would be kept, rather than an answer that could
        // go stale. The PACKAGE_USAGE_STATS permission itself changes only with
        // a reinstall or an adb grant, which starts or follows a new process.
        @Volatile private var usageAccessKnown: Boolean? = null
        @Volatile private var usageAccessWatched = false
        private val usageAccessChanges = java.util.concurrent.atomic.AtomicInteger()
        private val usageAccessWatcher = android.app.AppOpsManager.OnOpChangedListener { _, _ ->
            usageAccessChanges.incrementAndGet()
            usageAccessKnown = null
        }
        private fun watchUsageAccess(ops: android.app.AppOpsManager, pkg: String) = synchronized(usageAccessWatcher) {
            if (!usageAccessWatched) try {
                ops.startWatchingMode(android.app.AppOpsManager.OPSTR_GET_USAGE_STATS, pkg, usageAccessWatcher)
                usageAccessWatched = true
            } catch (ex: Throwable) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "usage access cannot be watched: " + ex.toString())
            }
        }
        fun hasUsageAccess(ctx: Context): Boolean {
            usageAccessKnown?.let { return it }
            return try {
                val ops = ctx.getSystemService<android.app.AppOpsManager>()
                if (ops == null) false else {
                    watchUsageAccess(ops, ctx.packageName)
                    val before = usageAccessChanges.get()
                    val mode = ops.checkOpNoThrow(android.app.AppOpsManager.OPSTR_GET_USAGE_STATS,
                        android.os.Process.myUid(), ctx.packageName)
                    val answer = if (mode == android.app.AppOpsManager.MODE_DEFAULT)
                        ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.PACKAGE_USAGE_STATS) ==
                            android.content.pm.PackageManager.PERMISSION_GRANTED
                    else mode == android.app.AppOpsManager.MODE_ALLOWED
                    if (usageAccessWatched && usageAccessChanges.get() == before) usageAccessKnown = answer
                    answer
                }
            } catch (_: Throwable) { false }
        }

        // THE LAST APP BROUGHT TO THE FRONT in [begin, end). ACTIVITY_RESUMED is
        // the current name of MOVE_TO_FOREGROUND (the same value, 1; a constant
        // the compiler copies in, so it is read on every Android). From Android
        // 15 the system filters the events itself (UsageEventsQuery with only
        // that type): ten minutes of every event used to be sent across to us
        // for every utterance burst, and only these few are needed. If that
        // query finds nothing -- or a phone cannot answer it -- the full query
        // runs as before, so the answer is never different from the old one
        // (until the filtered query has answered on this phone: below).
        //
        // ONE QUERY, NOT TWO, ONCE THE FILTERED ONE HAS ANSWERED ON THIS PHONE
        // (owner, 2026-11-19: per-app swipes "thoda time lagata hai"). Staying in
        // one app -- every swipe but the first after a switch -- the filtered
        // query finds no resume, and the full query ran after it every time: two
        // binder calls into UsageStatsService before the first word. Read in AOSP
        // main: queryEvents and queryEventsWithFilter both reach
        // queryEventsHelper -> queryEventsWithQueryFilters ->
        // UserUsageStatsService.queryEvents, with the same permission check, the
        // same flags (instant apps, shortcuts, locus, notifications) and the same
        // events; the type filter only skips the other types. So on a phone where
        // the filtered query works, its "no resume" IS the full query's. It is
        // trusted once it has found one resume (resumedQueryAnswered); until then,
        // and whenever it throws, the full query runs as before -- a build that
        // answers it wrongly keeps the old two queries.
        @Volatile private var resumedQueryAnswered = false
        private fun lastResumedPackage(usm: android.app.usage.UsageStatsManager, begin: Long, end: Long): String? {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                var answered = false
                val found = try { val r = lastResumedIn(queryResumed35(usm, begin, end)); answered = true; r } catch (_: Throwable) { null }
                if (found != null) { resumedQueryAnswered = true; return found }
                if (answered && resumedQueryAnswered) return null
            }
            return lastResumedIn(usm.queryEvents(begin, end))
        }
        @androidx.annotation.RequiresApi(android.os.Build.VERSION_CODES.VANILLA_ICE_CREAM)
        private fun queryResumed35(usm: android.app.usage.UsageStatsManager, begin: Long, end: Long): android.app.usage.UsageEvents? =
            usm.queryEvents(android.app.usage.UsageEventsQuery.Builder(begin, end)
                .setEventTypes(android.app.usage.UsageEvents.Event.ACTIVITY_RESUMED).build())
        private fun lastResumedIn(events: android.app.usage.UsageEvents?): String? {
            if (events == null) return null
            var found: String? = null
            val ev = android.app.usage.UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(ev)
                if (ev.eventType == android.app.usage.UsageEvents.Event.ACTIVITY_RESUMED) found = ev.packageName
            }
            return found
        }

        fun foregroundAppPackage(ctx: Context): String? {
            val pkg = try {
                val usm = ctx.getSystemService<android.app.usage.UsageStatsManager>()
                if (usm == null) null else {
                    val end = System.currentTimeMillis()
                    // THE WHOLE HISTORY, IN ORDER, EVERY TIME (J-24, 2026-12-23).
                    // AOSP's UsageStatsService stores an event from its handler
                    // with the time it HAPPENED, so an event can land in the store
                    // after a read that already ran past its time. Re-reading the
                    // whole retained history every time means such an event is in
                    // the next read whatever its timestamp; a moving window is
                    // exactly what used to walk past it.
                    // DIAGNOSTIC, NOT A DECISION (J-24, 2026-12-23): how long this
                    // read actually takes on the phone, in milliseconds. The number
                    // cannot be worked out from here -- it is a binder call whose
                    // cost is the events it returns and the service-side walk over
                    // the store's retention -- so the owner's own phone is where it
                    // is measured, and nothing below reads this value.
                    val readStarted = android.os.SystemClock.uptimeMillis()
                    var found: String? = lastResumedPackage(usm, 0L, end)
                    if (found == null) {
                        // Idle reading: no resume in the store at all, so the app in
                        // front was foregrounded before its retention. The most
                        // recently used app is the answer.
                        val stats = usm.queryUsageStats(
                            android.app.usage.UsageStatsManager.INTERVAL_BEST,
                            end - FG_STATS_WINDOW_MS, end)
                        var best = 0L
                        if (stats != null) for (st in stats) {
                            if (st.lastTimeUsed > best) { best = st.lastTimeUsed; found = st.packageName }
                        }
                    }
                    // AT INFO, NOT DEBUG (2026-12-23). This is the one number the owner asked for -
                    // how long the app-in-front read takes - and debug never reaches logcat, so a
                    // phone's log could not show it: the harness wrote the logging switch into the
                    // app's own store, correctly, and the line still never appeared because the file
                    // log is only written when that switch is on. One line per utterance, the same
                    // precedent as the recall line and the playback trace. The switch still governs
                    // everything else.
                    EasyVoiceLogger.info(EasyVoiceLogger.TAG,
                        "foreground read: " + (android.os.SystemClock.uptimeMillis() - readStarted) + " ms, answer " + found)
                    found
                }
            } catch (_: Throwable) { null }
            return pkg
        }
        @Volatile @JvmField var stripAudioAttrFlag = false
        @Volatile @JvmField var forceAccessibilityFlag = false
        @JvmField var numberModeInt = 0
        @JvmField var punctuationModeInt = 0
        @JvmField var emojiModeInt = 0
        @Volatile @JvmField var numberSpecificLang = ""
        @Volatile @JvmField var puncSpecificLang = ""
        @Volatile @JvmField var emojiSpecificLang = ""
        @Volatile @JvmField var punctuationInFlowFlag = true
        @Volatile @JvmField var smartNumberFlag = false
        // AutoTtsService.f0, new in 5.7.7.26. Spaces go in every N digits
        // instead of after every one; 1 reproduces the old behaviour exactly.
        @Volatile @JvmField var smartNumberGroupSize = 1
        @Volatile @JvmField var modeInt = 0
        @Volatile @JvmField var autoLang = ""
        @Volatile @JvmField var dualLang = ""
        @Volatile @JvmField var mixLatinLang = ""
        @Volatile @JvmField var mixNonLatinLang = ""
        @Volatile @JvmField var keepAliveFlag = false
        // "Screen reader voice on the phone" (2026-11-21, PhoneSpeakerRoute): a
        // separate feature, tied to no other setting.
        @Volatile @JvmField var phoneSpeakerFlag = false
        // "Backup TTS", PER LANGUAGE (owner, 2026-10-06; it was one global
        // switch on the Advanced tab from 2026-09-23). Shown as "Invert TTS"
        // since 2026-11-12 (the owner's name; the key and these names stay, so
        // nothing stored changes) -- and since then a failure moves the setting
        // only when the language's own engine failed for good (failureIsLasting).
        // The iso3 codes it is on
        // for, set on the Voice setup screen of each language; an immutable set
        // replaced whole, so a reader on any thread sees one consistent answer.
        // Gates every automatic engine substitution for THAT language:
        // switchToAlternative, retryChunkElsewhere, the onError hand-over and the
        // scan's repointUninstalled. Off (the default, empty) is the behaviour
        // from before the feature -- the configured engine is kept.
        @Volatile @JvmField var backupLangs: Set<String> = emptySet()
        @JvmStatic fun backupFor(lang: String): Boolean = lang.isNotEmpty() && backupLangs.contains(lang)
        // OFF, AS THE STORE LOADS IT AND AS THE OWNER ASKED (2026-12-24). This initializer said `true` while
        // LangStore's loadFlags reads the key with `?: false`, so on a fresh install the app ran the CRUDER
        // detection path - the detector's first answer, with no check that the language is one the user enabled -
        // until a stored value arrived to correct it. The owner's instruction is written where the load is
        // (LangStore: "arrives OFF ... do not restore it to true"); this field was the one place that disagreed.
        @Volatile @JvmField var disableAdvancedFlag = false
        @Volatile @JvmField var quickCharacterFlag = false
    }
}

// THE KOTLIN STATE IS FED IN PARALLEL, AND A FAILURE THERE MUST NOT STOP SPEECH (2026-12-25). The native path is
// still the one that answers in this commit, so anything thrown while feeding the ported setters would turn a
// working utterance into a crash and gain nothing.
//
// AT FILE SCOPE ON PURPOSE. It was first written inside the class, and three of the five call sites live in the
// companion object, which cannot see an instance method: the app compile said so in as many words -
// "Unresolved reference 'feedPortSettings'" three times, at the three companion call sites, while the two in the
// class resolved. A helper both halves of one file call belongs to neither of them.
private inline fun feedPortSettings(what: String, block: () -> Unit) {
    try { block() } catch (ex: Throwable) {
        EasyVoiceLogger.error(EasyVoiceLogger.TAG, "EngineSettings " + what + " failed: " + ex.toString())
    }
}
