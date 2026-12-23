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
    private val enginePool = ArrayList<EngineWrapper>()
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
    private val engineBinders = java.util.concurrent.ConcurrentHashMap<String, android.content.ServiceConnection>()
    // The engine's own IBinder, as the keep-alive binding received it in
    // onServiceConnected; removed when that binding reports a death or is
    // unbound. IBinder.isBinderAlive() answers "is the engine's process up right
    // now" locally, with no IPC -- the framework's own answer, used by
    // restoreEngine so a restore is never made into a process that is not there.
    private val engineServiceBinders = java.util.concurrent.ConcurrentHashMap<String, android.os.IBinder>()
    private fun engineProcessUp(rawPkg: String): Boolean =
        try { engineServiceBinders[rawPkg]?.isBinderAlive == true } catch (_: Throwable) { false }
    // The engine's TTS service, as the keep-alive binding resolved it, and the
    // engines whose service this process has STARTED as well (keepEngineStarted)
    // or found it may never start (refused for good: no such service, or a
    // permission). Keyed like engineBinders, by the raw package.
    private val engineComponents = java.util.concurrent.ConcurrentHashMap<String, android.content.ComponentName>()
    private val engineServicesStarted: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private val engineStartRefused: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    // ==========================================================================
    //  A CHUNK WAITS FOR ITS ENGINE TO FINISH STARTING (owner, 2026-10-01:
    //  "package se jo scan ... restore ... kuchh to problem ho rahi hai ...
    //  start aur close ... koi gap"). After every cold start of this process --
    //  boot, Clear all, a memory kill, an update -- the screen reader binds us
    //  and speaks AT ONCE, while every engine's client is still being built
    //  (state 0) or restored (state 1). loadVoice only takes state 2, so those
    //  first utterances found "TTS is not ready" and were dropped in silence,
    //  which is exactly the moment a blind user needs to hear where they are.
    //  Now the synthesis thread (the first chunk) and the speak thread (a next
    //  chunk) WAIT for that one engine to settle instead.
    //
    //  NO NEW CLOCK. The wait ends only on events that already exist: the
    //  engine's init or restore answering (initFinished / the restore listener
    //  call engineSettled), the 30 s init and restore watchdogs that are already
    //  there (they settle the state too), an interrupt (onStop sets isStopped and
    //  notifies syncLock), the next utterance (a new generation), and onDestroy.
    //  It waits on syncLock, which every one of those already notifies.
    //
    //  ONLY where a wait is safe: a thread that set mayAwaitEngine (the
    //  synthesis thread inside onSynthesizeText, the speak thread inside its
    //  next-chunk load), never the main thread (the init callbacks run there),
    //  and with no other lock held -- it is called BEFORE onLoadLanguage takes
    //  `this`. AOSP's queued LoadLanguageItems run on the synthesis thread
    //  outside onSynthesizeText, where an interrupt does not reach our onStop,
    //  so they do not wait.
    // ==========================================================================
    private val mayAwaitEngine = java.lang.ThreadLocal<Boolean>()
    // An engine answered (init, restore, its watchdog, onDestroy): the waits on
    // syncLock wake, and so does Voice setup's Test, which waits on its own
    // screen for this same event (engineEvents) instead of on the synthesis
    // thread (2026-12-11).
    private fun engineSettled() {
        synchronized(syncLock) { syncLock.notifyAll() }
        engineEventsFlow.update { it + 1 }
    }
    // Whether the pool holds this engine and it is still starting (0) or being
    // restored (1) -- the same test awaitEngineSettled waits on.
    private fun engineIsStarting(rawPkg: String): Boolean {
        val norm = normPkg(rawPkg)
        for (index in 0 until enginePool.size) {
            val wrapper = enginePool[index]
            if (wrapper.pkg == norm) return wrapper.state == 0 || wrapper.state == 1
        }
        return false
    }
    private fun awaitEngineStarting(langCode: String?) {
        if (mayAwaitEngine.get() != true || langCode.isNullOrEmpty()) return
        if (android.os.Looper.getMainLooper().isCurrentThread) return
        // FAST PATH (owner, 2026-10-01): once every engine has answered there is
        // nothing to wait for, and asking which engine the language uses walks
        // the whole language list on every load. A wrapper only ever ENTERS
        // state 0 or 1 on the main looper (pool fill, restore), and the loop
        // below re-reads the state under syncLock, so skipping here can only
        // miss a start that also began after this utterance asked -- which the
        // old code would equally have found settled.
        var anyStarting = false
        try {
            for (index in 0 until enginePool.size) {
                val state = enginePool[index].state
                if (state == 0 || state == 1) { anyStarting = true; break }
            }
        } catch (_: Throwable) { anyStarting = true }
        if (!anyStarting) return
        val rawPkg = try { LangStore.engineFor(iso3OfCode(langCode.lowercase()), modeInt) } catch (_: Throwable) { "" }
        if (rawPkg.isEmpty() || rawPkg.equals("disable", true)) return
        awaitEngineSettled(rawPkg, "")
    }
    // THE WAIT ITSELF, for one engine by package: the language's engine
    // (awaitEngineStarting) and an app's own engine (awaitAppEngineStarting)
    // waited in two copies of this loop until 2026-11-11; it is one loop now.
    // `note` only marks the log line.
    private fun awaitEngineSettled(rawPkg: String, note: String) {
        val norm = normPkg(rawPkg)
        val generation = synthesisGeneration
        var waitedSince = 0L
        synchronized(syncLock) {
            while (!destroyed && generation == synthesisGeneration && !isStopped && !isFlushed) {
                var settling = false
                try {
                    for (index in 0 until enginePool.size) {
                        val wrapper = enginePool[index]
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
    // THE SAME WAIT FOR AN APP'S OWN ENGINE (per-app voice, 2026-11-10). A
    // chunk spoken with an app's voice is loaded by package, not through
    // onLoadLanguage, so it gets the wait by package: the same loop, the same
    // events, the same syncLock. Not on the main thread. Unlike the language
    // load it also runs on the speak thread's next-chunk step, which holds no
    // lock there, so a wait is safe.
    // NOT the Test button's engine any more (2026-12-11). The Test utterance is
    // Easy Voice's OWN request, and AOSP stops only the caller's own current
    // item on a flush (TextToSpeechService.stopForApp ->
    // maybeRemoveCurrentSpeechItem), so while it waited here the screen
    // reader's speech queued behind it -- up to the engine's 30 s init
    // watchdog when the engine never answered (measured 28.8 s on the JVM).
    // Voice setup now waits for the engine on its own screen
    // (VoiceSetupActivity.testWhenReady, on engineEvents) and speaks once it
    // has settled; this thread never waits for a Test.
    private fun awaitAppEngineStarting(rawPkg: String, note: String = " (app voice)") {
        if (rawPkg.isEmpty() || android.os.Looper.getMainLooper().isCurrentThread) return
        awaitEngineSettled(rawPkg, note)
    }
    // An app's engine we can speak with: one the pool holds, ready (2) or
    // still starting (0 / 1). A dead (-1) or uninstalled one is not used -- the
    // language keeps its main voice there rather than going silent.
    private fun appEngineUsable(rawPkg: String): Boolean {
        if (InAppVoices.isInApp(rawPkg)) return try { InAppVoices.hasVoices(this, rawPkg) } catch (_: Throwable) { false }
        val norm = normPkg(rawPkg)
        return try {
            var usable = false
            for (index in 0 until enginePool.size) {
                val wrapper = enginePool[index]
                if (wrapper.pkg == norm) { usable = wrapper.state == 0 || wrapper.state == 1 || wrapper.state == 2; break }
            }
            usable
        } catch (_: Throwable) { false }
    }
    private val keepAliveLocks = java.util.concurrent.ConcurrentHashMap<String, Any>()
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
    //   * But we hold our OWN binding to every engine -- bindEngineKeepAlive is
    //     called for each one as the pool is built, not only in keep-alive mode
    //     -- and Android calls onServiceDisconnected / onBindingDied on it the
    //     moment that process dies. That is the missing signal, it is free, and
    //     it arrives sooner than any timeout could have fired.
    //
    // speakingPkg names the engine currently holding the utterance, so the
    // connection callback can tell "the engine I am waiting on died" from "some
    // other engine in the pool died". Cleared when the utterance ends.
    @Volatile private var speakingPkg: String? = null
    // The utterance (its generation) that has a Piper chunk queued ahead of its
    // turn -- behind a chunk of any engine, which speakingPkg names (2026-12-08,
    // queuePiperAhead). Written under syncLock with the commit, read by onStop
    // in the same monitor: an interrupt then stops Piper as well.
    @Volatile private var piperAheadGeneration = -1
    // The live utterance's "say this chunk on another engine", so the death of
    // the engine holding it hands the chunk over instead of only ending it.
    @Volatile private var retryOnEngineDeath: ((String) -> Boolean)? = null
    // Called from a ServiceConnection callback on the main thread. Ends the
    // utterance the dead engine was holding; does nothing for any other engine.
    private fun onEngineProcessGone(pkg: String) {
        // NORMALISED, because the two sides were not (2026-09-11). speakingPkg is
        // assigned `wrapper.pkg`, and EngineWrapper's constructor strips "-" and
        // "_" from the package name; this callback is handed the RAW name out of
        // engineList. For any engine package containing an underscore the compare
        // could never match, so the one mechanism that unparks the synthesis
        // thread when an engine dies was silently disabled for exactly those
        // engines -- and a missed match here is the total failure this whole
        // field exists to prevent.
        val normPkg = normPkg(pkg)
        // THE CACHED VOICE DESCRIBES A CONNECTION, AND THE CONNECTION IS GONE
        // (2026-09-16). forgetClientState() ran only where `tts` was REPLACED, and
        // a process death does not replace it -- the same object is still there,
        // now dead. So currentVoice/currentVoiceKnown survived it, and loadVoice's
        // "Do nothing!" short-circuit twenty lines into the method answered from
        // that cache and RETURNED WITHOUT TOUCHING THE ENGINE. The utterance then
        // spoke into a dead client.
        //
        // The 2026-09-11 caching change is what opened this. Before it, that test
        // read `tts.voice` LIVE, and AOSP answers null on a client whose service
        // connection is gone, so the short-circuit could not fire and the method
        // fell through to setLanguage -- which failed, which called restoreEngine.
        // Caching removed the app's only way to notice on the ordinary path.
        //
        // Clearing it HERE keeps the whole caching win: this runs on a process
        // death, never on the speaking path. It also clears localeSet, so
        // loadVoiceDedicated stops skipping the load for an engine that just died.
        // Both callbacks that reach here are on the main looper, which is where
        // enginePool is appended to, so this walk cannot tear.
        //
        // AND THE CLIENT ITSELF IS DEAD, so the wrapper stops being selectable
        // (2026-09-23). Every client connects through the system's TTS manager,
        // whose session answers a process death with onDisconnected and then
        // drops the callback (`mCallback = null`), so nothing reconnects it. The
        // wrapper goes to -1 and processGone is set: the restore is made ONCE,
        // from onEngineProcessBack, when the process is back -- not now, while a
        // new bind could only wait for the system's own restart.
        for (index in 0 until enginePool.size) {
            val dead = enginePool[index]
            if (dead.pkg != normPkg) continue
            dead.forgetClientState()
            dead.processGone = true
            if (dead.state == 2) dead.state = -1
            break
        }
        if (speakingPkg != normPkg) return
        EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Engine holding this utterance died: " + pkg)
        speakingPkg = null
        val retry = retryOnEngineDeath
        if (retry != null && retry(pkg)) return
        synchronized(syncLock) { isStopped = true; syncLock.notifyAll() }
    }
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

    // ==========================================================================
    //  FOREGROUND NOTIFICATION AND AUDIO FOCUS
    // ==========================================================================
    // THE CHANNEL COMES FROM androidx.core NOW (owner, 2026-09-23: a library
    // rather than code written by hand). NotificationChannel is API 26 against
    // minSdk 24 -- the second of the two Android 7 crashes found on 2026-09-10 --
    // and NotificationChannelCompat carries that check itself: below 26
    // createNotificationChannel does nothing, which is what the hand-written
    // guard and its separate API-26 method did. Its defaults were read in the
    // core 1.19.0 source and are the platform's own (the default notification
    // sound, no lights, no vibration, badge on), so the channel is unchanged.
    private fun createNotificationChannel() {
        val channel = NotificationChannelCompat.Builder(FOREGROUND_CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
            .setName(getString(R.string.app_name))
            .build()
        NotificationManagerCompat.from(this).createNotificationChannel(channel)
    }
    // AN UTTERANCE IS FINISHED WITH done() ALONE -- NO AudioTrack PER UTTERANCE
    // (owner, 2026-10-14: "yah TalkBack wala jo audio wala hai na vah to jugaadu
    // lag raha hai ... 1 MS ka bhi latency nahin hona chahie"). Easy Voice plays
    // nothing itself; the engine it hands each chunk to plays it. AOSP's
    // PlaybackSynthesisCallback, read at the line in AOSP main:
    //   done() with no start()  dispatches the caller's onDone AT ONCE (and logs
    //                           one Log.w, "done() was called before start() call")
    //   stop() with no start()  dispatches onStop AT ONCE
    // start() would have queued a SynthesisPlaybackQueueItem whose run() builds a
    // real AudioTrack in THIS process (BlockingAudioTrack: createTrack in
    // audioserver and a native thread), writes nothing to it, then stops and
    // releases it -- on every swipe, in audioserver beside the ENGINE's own
    // createTrack for the same words, and with the screen reader's onDone held
    // behind that release. All it gave the caller was onStart (and
    // onBeginSynthesis), and TalkBack's own source uses onStart only for its
    // latency statistics: FailoverTextToSpeech -> SpeechControllerImpl runs
    // utterance start actions that nothing registers (SpeakOptions.
    // setStartingAction has no caller in the tree) and TtsLogger's is empty; its
    // queue moves on onDone/onStop alone. isSpeaking() is unchanged: SynthHandler
    // holds the item for as long as onSynthesizeText waits. DELIBERATE DEPARTURE:
    // AutoTTS starts the callback in the engine's onStart.
    private fun finishCallback(callback: SynthesisCallback?) {
        if (callback?.hasFinished() == false) callback.done()
    }
    // ONLY THE KEEP-ALIVE STARTS THE CALLBACK: its audioAvailable() refuses every
    // buffer of silence without start(). The format declared here is the format of
    // the sound that goes into it, and that is what it now says: callbackRate is
    // the rate of the PCM the direct path below writes, and 16 kHz only while the
    // callback carries nothing but the keep-alive's silence (an utterance another
    // engine speaks; the framework names no sample rate or channel count, and
    // silence has no pitch). It used to declare 16 kHz always -- the owner's "16
    // kbps" (2026-12-22) -- which is a pitch an octave's fraction low the moment
    // real sound of another rate is written under it. Its caller starts it under
    // syncLock and only while the utterance is still running: start() after a
    // done() would queue an item no done() ever finishes, and that would block
    // AOSP's playback thread.
    @Volatile private var callbackRate = 16000
    // This utterance's sound is written here by us (the direct path below), and
    // whether it has started: the keep-alive stays out of its way, and a failure
    // after the first piece is not handed to another engine (which would play
    // over the end of it).
    @Volatile private var callbackDirect = false
    @Volatile private var callbackCarriesAudio = false
    private fun startCallback(callback: SynthesisCallback?) {
        if (callback?.hasStarted() == false) callback.start(callbackRate, android.media.AudioFormat.ENCODING_PCM_16BIT, 1)
    }
    // PIPER'S OWN SOUND, INTO THE SERVICE'S OUTPUT (the direct path in speakChunk).
    // AOSP builds the client's track from the format started above and from the
    // request's own attributes -- TalkBack's carry FLAG_LOW_LATENCY -- and plays
    // what is written with its own buffer, so there is no player, no 100 ms buffer
    // and no marker between the model and the reader.
    //
    // The rate is the VOICE's, taken from the first piece: it is what the samples
    // are, and declaring anything else is what makes a voice sound low (22,050
    // played as 16,000 is three quarters of the pitch). The volume is applied to
    // the samples here, because the client's track has no per-voice volume of
    // ours. False: it cannot take it (stopped, or the callback refused), and the
    // request ends there.
    private fun writeToCallback(callback: SynthesisCallback?, pcm: ShortArray, rate: Int, gain: Float): Boolean {
        val cb = callback ?: return false
        if (isStopped || isFlushed) return false
        if (!callbackCarriesAudio) {
            // Somebody else started it (the late-stop probe above, or the
            // keep-alive): its rate is not ours to change.
            if (cb.hasStarted()) return false
            callbackRate = rate
            if (cb.start(rate, android.media.AudioFormat.ENCODING_PCM_16BIT, 1) != TextToSpeech.SUCCESS) return false
            callbackCarriesAudio = true
        }
        val scaled = gain.coerceIn(0f, 1f)
        val maxBytes = (cb.maxBufferSize.coerceAtLeast(2) / 2) * 2
        var offset = 0
        while (offset < pcm.size) {
            if (isStopped || isFlushed) return false
            val n = kotlin.math.min(maxBytes / 2, pcm.size - offset)
            val bytes = ByteArray(n * 2)
            // NO MULTIPLY AT 100% (owner, 2026-12-23). The gain is the per-voice share,
            // ownParams[2] / 100, coerced to 0..1 just above, so this branch can only be
            // entered at exactly 1.0 - and multiplying a short by 1.0f is exact for every
            // one of the 65,536 values it can hold, so the bytes are identical either way.
            // Below 1.0 the multiply stays, and on this path it is the ONLY place the
            // per-voice share is applied: the request's own volume is AOSP's
            // KEY_PARAM_VOLUME, on the client's track.
            if (scaled == 1f) {
                for (i in 0 until n) {
                    val s = pcm[offset + i].toInt()
                    bytes[i * 2] = (s and 0xff).toByte()
                    bytes[i * 2 + 1] = ((s shr 8) and 0xff).toByte()
                }
            } else {
                for (i in 0 until n) {
                    val s = (pcm[offset + i] * scaled).toInt().coerceIn(-32768, 32767)
                    bytes[i * 2] = (s and 0xff).toByte()
                    bytes[i * 2 + 1] = ((s shr 8) and 0xff).toByte()
                }
            }
            if (cb.audioAvailable(bytes, 0, bytes.size) != TextToSpeech.SUCCESS) return false
            offset += n
        }
        return true
    }
    // ==========================================================================
    //  THE TWO WAYS AN UTTERANCE ENDS          AutoTTS O(cb,int) and r0(int)
    //
    //  Owner, 2026-09-17: "on stop wala bahut sari jagahon per ... on done on
    //  event is sab chijen lagi hui hai ... call back yah thoda ek bar research
    //  karke complete karo properly TTS ka jo properly jo system hota hai na
    //  exactly A to Z."
    //
    //  THEY ARE RIGHT, AND THE COUNT IS THE PROOF. This file had NINETEEN places
    //  that wrote `synchronized(syncLock) { isStopped = true; syncLock.notifyAll() }`
    //  by hand. AutoTTS has FOUR, and three of them are these two named functions
    //  plus the empty-text flush:
    //
    //      O(cb, n)  noexc:300  "endSynthesis #n", set the flag, notify, and then
    //                           done() ONLY if the callback has already started
    //                           and has not finished (ours: whenever it has not
    //                           finished -- nothing starts it since 2026-10-14)
    //      r0(n)     noexc:2250 "unlockSynthesis #n", set the flag, notify, and
    //                           touch the callback NOT AT ALL
    //
    //  So AutoTTS funnels; we inlined. That is the whole of the owner's
    //  complaint, and the repair is a REFACTOR WITH NO BEHAVIOUR CHANGE that
    //  moves us TOWARDS AutoTTS rather than away: our sites already wrote the
    //  identical log lines, in the identical order, with the identical guard --
    //  they simply spelled the body out instead of calling the function.
    //
    //  Eight sites are now endSynthesis(): #2/#3, #4, #5, #6, #7, #8, #9, #14.
    //  Two are unlockSynthesis(): #12 and #14.
    //
    //  WHAT DELIBERATELY DID NOT MOVE, because the body genuinely differs:
    //    * our own onStop() override and the empty-text flush set BOTH flags --
    //      that is AutoTTS's q0, a third shape;
    //    * releaseWaitWithoutSpeaking and the onSynthesizeText catch-all
    //      finish the callback themselves (AutoTTS's N, which also STARTED it;
    //      nothing starts an utterance's callback since 2026-10-14 -- see
    //      finishCallback);
    //    * onEngineProcessGone releases on an event rather than at an exit.
    //
    //  `n` is a String, not an Int, because one site computes its own number
    //  (`if (next.typeCode == 1) 2 else 3`), exactly as AutoTTS's caller does.
    private fun endSynthesis(callback: SynthesisCallback?, n: String) {
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "endSynthesis #" + n }
        synchronized(syncLock) { isStopped = true; syncLock.notifyAll() }
        if (callback?.hasFinished() == false) callback.done()
    }
    private fun unlockSynthesis(n: String) {
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "unlockSynthesis #" + n }
        synchronized(syncLock) { isStopped = true; syncLock.notifyAll() }
    }
    // USAGE_ASSISTANCE_ACCESSIBILITY + CONTENT_TYPE_SPEECH, built ONCE (2026-09-24).
    // The same attributes were built four times over -- the old audio focus request
    // and the three places that install them on an engine client -- and three of those
    // spelled the constants as 11 and 1 (a leftover from an API-15 check jar that
    // had no AudioAttributes; the values were right). AudioAttributes is
    // immutable, so one instance serves every caller.
    private val accessibilitySpeech: AudioAttributes by lazy {
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }
    // TRUE when the reader's own request already asks for the accessibility
    // stream: KEY_PARAM_AUDIO_ATTRIBUTES ("audioAttributes", @hide), which its
    // TextToSpeech client merges in from setAudioAttributes. BundleCompat reads
    // the typed parcelable on every API level; a bundle that cannot be read
    // answers false, i.e. ours are forced as before.
    // The attributes an in-app voice's chunk (Piper) plays with, as AOSP's TextToSpeechService
    // builds them for an engine's own playback (AudioOutputParams.
    // createFromParamsBundle): the request's audioAttributes, else its stream
    // type (default STREAM_MUSIC) with CONTENT_TYPE_SPEECH -- after our two
    // switches: "Force to use audio accessibility stream" plays it as
    // accessibility speech, "strip audio attributes" drops the request's.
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
    private fun buildNotification(): Notification {
        return NotificationCompat.Builder(this, FOREGROUND_CHANNEL_ID)
            .setContentTitle("Easy Voice active")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .build()
    }
    // Only for the log: from Android 13 notifications need POST_NOTIFICATIONS to
    // SHOW. The foreground service does not need it (below).
    private fun notificationsShown(): Boolean = NotificationManagerCompat.from(this).areNotificationsEnabled()
    // True while THIS instance runs in the foreground. Only this service starts
    // and stops its foreground state, so the flag is exact; the notification
    // check beside it (AutoTTS's a0()) cannot see a notification the user has
    // blocked, and would ask for startForeground again on every utterance.
    @Volatile private var foregroundStarted = false
    // The flag alone (owner, 2026-10-01). Only this service starts its foreground
    // state, a new instance starts without it, and stopping the service removes
    // it, so foregroundStarted is exact -- the reasoning the OFF branch of
    // onSynthesizeText already uses. The activeNotifications() binder call it
    // replaces ran on EVERY utterance while the switch was on and the start had
    // been refused.
    private fun isForegroundActive(): Boolean = foregroundStarted
    // A refused start is not retried from an utterance: from the background
    // Android 12+ refuses it every time, so each retry was an exception and a
    // log line per utterance. Cleared by onStartCommand (an app screen asked,
    // which Android allows); a new instance starts with it clear.
    @Volatile private var foregroundRefused = false
    private fun stopForegroundNow() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        foregroundStarted = false
    }
    // THE FOREGROUND SERVICE NO LONGER WAITS FOR THE NOTIFICATION PERMISSION
    // (2026-09-24). It used to return at once when POST_NOTIFICATIONS was not
    // granted, so on Android 13+ a user who switched "Show persistent
    // notification" on and then said "Don't allow" got nothing at all: no
    // foreground service, and Android free to stop Easy Voice again. Android's
    // own page says otherwise, verbatim: "Apps don't need to request the
    // POST_NOTIFICATIONS permission in order to launch a foreground service.
    // However, apps must include a notification" -- which is still passed. With
    // the permission off the notification is kept out of the drawer (the app is
    // listed in the Task Manager instead) and the service is foreground all the
    // same. developer.android.com/develop/ui/views/notifications/notification-permission
    //
    // A refusal is still logged by class and message: a TTS engine is NOT on
    // Android 12's exemption list for starting a foreground service from the
    // background, so ForegroundServiceStartNotAllowedException is a real outcome
    // when this runs from an utterance. The app's own screens start it while
    // they are showing instead (onStartCommand), which Android allows.
    //
    // InlinedApi is suppressed with a reason, not to hide a defect: the type is
    // an int constant (API 29) compiled into the call, and ServiceCompat's own
    // source passes it on only at 29+ ("Api29Impl"/"Api34Impl") and calls the
    // plain startForeground(id, notification) below that, so on API 24-28 the
    // number is never handed to the platform.
    @android.annotation.SuppressLint("InlinedApi")
    private fun startForegroundIfPossible() {
        try {
            if (!notificationsShown()) {
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) {
                    "notifications are off: the foreground service runs, its notification is not shown" }
            }
            createNotificationChannel()
            // ONE CALL FOR EVERY API LEVEL: ServiceCompat picks the platform
            // overload itself -- the typed one on 29+, the plain one below.
            ServiceCompat.startForeground(this, FOREGROUND_NOTIFICATION_ID, buildNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            foregroundStarted = true
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "foreground service started (mediaPlayback)" }
        } catch (ex: Exception) {
            // `ex.toString()` carries the class and the message and is never
            // empty, which `ex.message` can be.
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "foreground service refused: " + ex.toString())
            foregroundRefused = true
        }
    }

    // ==========================================================================
    //  LIFECYCLE
    //  onCreate is ordering-critical: context, logger and the logging flag
    //  come BEFORE super.onCreate(), and the language sets are pushed only after
    //  loadAllSettings has filled them.
    // ==========================================================================
    override fun onCreate() {
        EasyVoiceLogger.init(this)
        // Which installed engine is the phone's built-in one, and which are ours,
        // are asked of the package manager -- see EngineFinder.attach.
        try { EngineFinder.attach(this) } catch (_: Throwable) {}
        ScanYield.speechInFlight = { synthesizingNow }
        // Guarded like every step below (2026-10-08): this is the process's first
        // settings read, and before DataStore that read could not throw.
        // ONE settings snapshot for the whole start (owner, 2026-11-20): the
        // logging flag, the engine order, the voice list, the language list and
        // ensureSettings's four loaders each took their own -- eight blocking reads.
        val settings = try { LangStore.prefs(this) }
            catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "reading the settings failed: " + ex.toString()); null }
        if (settings != null) {
            try { EasyVoiceLogger.setLoggingEnabled(LangStore.loggingEnabled(settings)) }
            catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "reading the logging flag failed: " + ex.toString()) }
        }
        // AutoTtsService.onCreate opens with c3.a0.c/c3.a0.b, so every log a
        // user shares names the build it came from -- "Unknown" and -1 are the
        // values a0 answers with when PackageManager cannot find the package.
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "onCreate Version Name: " + BuildConfig.VERSION_NAME + " Version Code: " + BuildConfig.VERSION_CODE }
        super.onCreate()
        // THE `!!` HERE WAS A CRASH, AND THE OWNER OVERRODE THE PARITY DEFENCE
        // (2026-09-10). It was `ex.message!!`, which is AutoTTS's own
        // `Objects.requireNonNull(exception2.getMessage())` byte for byte -- and
        // that is exactly what makes it a defect rather than a style point: a
        // great many exceptions carry a NULL message (a bare SecurityException,
        // a framework NullPointerException, any `throw Foo()`), so on the one
        // path that exists to REPORT a failure it would throw a second
        // exception, out of onCreate, and take the whole TTS service down with
        // it. The phone would then have no voice at all.
        //
        // I had answered this with "unreachable", and the reachability argument
        // is real but it is not a licence to leave a landmine on the reporting
        // path: startForegroundIfPossible() wraps its whole body in its own
        // `catch (Exception)`, so the only things that reach here are an Error
        // (which `catch (ex: Exception)` does not hold anyway) or a throw from
        // EasyVoiceLogger inside that inner catch. The owner asked for it fixed
        // and they are right -- the cost of being wrong is total.
        //
        // `?: ""` is what AutoTTS's OWN p0() does at the identical site
        // (`c3.n.a.d("AutoTTS", exception2.getMessage())`, no requireNonNull),
        // so this is not even a shape AutoTTS lacks; it is the one of its two
        // spellings that does not crash.
        // Through the app's one logger, as AutoTTS's p0() writes it through its
        // own (c3.n.a.d): logcat as before, and the shared log file as well.
        // (The foreground start moved below loadAllSettings -- see there.)
        // EVERY STEP IS GUARDED SEPARATELY (2026-09-11), and this is the most
        // catastrophic failure in the whole app: a throw anywhere in onCreate
        // leaves the TTS service dead, the phone with no voice at all, and
        // START_STICKY restarting it straight back into the same state. Two real
        // crashes of exactly this shape were found on 2026-09-10 (AudioFocusRequest
        // and NotificationChannel, both API 26 against minSdk 24), and both were
        // total for every Android 7 device.
        //
        // Guarding each step SEPARATELY rather than the block as a whole is the
        // point: these steps are independent, so a device on which one of them
        // fails should still get the others. An app that has loaded its settings
        // but whose ISO maps failed still starts its engines, and the reverse.
        //
        // NO AUDIO FOCUS HERE ANY MORE (owner, 2026-10-15: what the screen reader
        // does itself, we do not). AutoTTS's l0() asked for permanent
        // AUDIOFOCUS_GAIN the moment the service was created, i.e. every time our
        // process started: whatever was playing (music, a podcast) got
        // AUDIOFOCUS_LOSS and stopped for good, and it did nothing for the speech,
        // which the engine plays in its own process. The reader takes focus for
        // its own speech: TalkBack's SpeechControllerImpl.handleSpeechStarting
        // requests AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK and handleSpeechCompleted
        // abandons it (its "Audio ducking" setting), around every utterance.
        // From Android 15 the request was refused in the background anyway.
        // DELIBERATE DEPARTURE.
        try { initIsoMaps() } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "initIsoMaps failed: " + ex.toString()) }
        try { loadAllSettings(settings) } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "loadAllSettings failed: " + ex.toString()) }
        // AFTER loadAllSettings, not before it (owner, 2026-10-01). The flag is a
        // static that loadAllSettings fills, so in a fresh process -- boot, Clear
        // all, a memory kill: exactly when it matters -- it was still false
        // above and the foreground service never started at service start, only
        // at the first utterance. AutoTTS has the same order (onCreate tests a0
        // before n.q() loads it); a DELIBERATE DEPARTURE.
        try { if (showNotificationFlag) startForegroundIfPossible() } catch (ex: Exception) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, ex.message ?: ex.toString()) }
        // The screen reader's voice on the phone while Bluetooth carries the media
        // (PhoneSpeakerRoute): asked again in every process, since Android drops
        // the request with the process that made it.
        try { PhoneSpeakerRoute.sync(applicationContext) } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "phone speaker route failed: " + ex.toString()) }
        // e0() ends with s0(): the list has just been loaded, so hints go too.
        try { pushLanguageSets() } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "pushLanguageSets failed: " + ex.toString()) }
        initDone = true
        try { initAllEngines() } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "initAllEngines failed: " + ex.toString()) }
        try { preloadInAppVoices() } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "In-app voices preload failed: " + ex.toString()) }
        // The two event sources restoreEngine waits on besides the keep-alive
        // bindings: an engine's package being installed or updated, and Easy
        // Voice being chosen in the system's TTS settings. Each its own step, like
        // the five above.
        try { registerPackageReceiver() } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "registerPackageReceiver failed: " + ex.toString()) }
        try { watchDefaultEngine() } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "watching the preferred engine failed: " + ex.toString()) }
        try { logRecentExits() } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "exit reasons failed: " + ex.toString()) }
        running = java.lang.ref.WeakReference(this)
        keepStarted("service created")
    }

    // ==========================================================================
    //  STAYING STARTED, SO ANDROID BRINGS EASY VOICE BACK AFTER A KILL
    //  (owner, 2026-11-11: "Xiaomi jaise devices mein app apne aap band ho jaati
    //  hai ... Android ka jo source hai usi ko chhan maro")
    //
    //  Read in AOSP main, not assumed:
    //   - ActiveServices.scheduleServiceRestartLocked: after a process dies, a
    //     service is brought back ONLY if it was STARTED and not stop-if-killed
    //     (START_STICKY), or while a BIND_AUTO_CREATE connection is still there
    //     ("start-requested" / "connection"); bringDownServiceIfNeededLocked
    //     cancels the restart once neither is left.
    //   - Easy Voice was never started, only BOUND: TalkBack's TextToSpeech binds
    //     us through the system (TextToSpeechManagerPerUserService, a
    //     ServiceConnector.Impl), and ServiceConnector.binderDied() calls unbind()
    //     the moment our process dies. So no connection was left either, and the
    //     START_STICKY we have always returned never applied: after ANY kill --
    //     an OEM's, the low-memory killer's -- Easy Voice stayed dead until
    //     TalkBack tried again, and then started cold while TalkBack was speaking.
    //   - TalkBack's FailoverTextToSpeech counts every failed speak against the
    //     dead client (trySpeak returns ERROR, attemptTtsFailover), and at
    //     MAX_TTS_FAILURES = 3 it moves to the next engine (Google) and stays
    //     there until TTS_DEFAULT_SYNTH changes or TalkBack restarts. A cold start
    //     that takes a few utterances is all it needs.
    //
    //  So the service starts ITSELF while it is in use (startService of its own
    //  class, the documented way a bound service also becomes started). Android
    //  allows that only while our uid is active (ActiveServices.startServiceLocked
    //  -> getAppStartModeLOSP: a uid that is not idle), which it is whenever the
    //  system binds us for a screen reader (IMPORTANT_FOREGROUND) or a screen of
    //  ours is in front. Then a kill is followed by Android's own restart
    //  ("start-requested"), and the screen reader's next attempt finds us running.
    //  It ends by itself, too: when nothing binds us any more the uid goes idle
    //  and ActiveServices.stopInBackgroundLocked stops the service ("Stopping
    //  service due to app idle") -- nothing of ours keeps it, no clock, no
    //  notification, no permission.
    //  Two tries per service instance: from onCreate, and at the first utterance
    //  if the start has not arrived. Android's own restart after a kill creates
    //  us while the uid is still idle, so the onCreate try is refused there --
    //  harmless, that restart keeps the service started itself (onStartCommand
    //  with a null intent sets keptStarted) -- hence a debug line, not an error.
    // ==========================================================================
    @Volatile private var keptStarted = false
    @Volatile private var keepStartTries = 0
    // THE REASON A START COULD NOT RECALL YET (owner, 2026-12-23: "engines stop binding
    // after an update" -- and the log should say which event that was). A start that
    // arrives before the walk holds every engine defers the recall
    // (recallWhenEveryEngineIsHeld), and the walk's end is what recalls; that line used to
    // name only the moment ("its engines are ready"), never the cause, so a field report
    // could not be settled from logcat. The first reason to arrive is kept and reported at
    // the walk's end. The deferral itself is unchanged: the recall still waits for every
    // engine.
    @Volatile private var pendingRecallWhy: String? = null
    private fun keepStarted(why: String) {
        if (keptStarted || keepStartTries >= 2) return
        keepStartTries++
        try {
            startService(android.content.Intent(this, EasyVoiceTtsService::class.java).setAction(ACTION_KEEP_STARTED))
        } catch (ex: Throwable) {
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "not started yet (" + why + "): " + ex.toString() }
        }
    }
    // WHY THE LAST PROCESS ENDED, IN THE LOG THE OWNER SHARES (2026-10-08).
    // Android 11+ keeps the reason each of the app's processes ended --
    // killed for memory, by Clear all or force stop, by the freezer, a crash, an
    // ANR -- in ActivityManager.getHistoricalProcessExitReasons (the platform's
    // own record; there is no androidx form). A "it suddenly stopped speaking"
    // report is very often one of those, and until now the log could not say
    // which. With logging ON, each service start writes the exits since the last
    // one it wrote (ApplicationExitInfo's own toString: reason name, status,
    // importance, memory, description). Off the main thread -- it is a binder
    // call -- and each exit once: the newest timestamp written is kept in the
    // settings.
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
    // THE SERVICE'S OWN BACKGROUND WORK HAS A SCOPE THAT ENDS WITH IT (2026-10-13).
    // A throwaway CoroutineScope(...).launch belongs to nothing -- it is the
    // GlobalScope pattern kotlinx.coroutines warns about, outliving the service
    // that started it. This one is cancelled in onDestroy (structured
    // concurrency). SupervisorJob: one failed job does not cancel the others.
    private val backgroundWork = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    // THE VERSION IN THAT LOG LINE COMES FROM THE BUILD (2026-09-24). It used to be
    // c3.a0.a/b/c ported: ask PackageManager for our OWN PackageInfo -- a binder
    // call, and an API-33 branch for PackageInfoFlags -- with "Unknown" / -1 for
    // a lookup that cannot fail for the package asking about itself.
    // BuildConfig.VERSION_NAME / VERSION_CODE are written by AGP from the same
    // versionName / versionCode in app/build.gradle.kts, so the line prints the
    // same two values, the way the About screen already reads them.
    // "SHOW PERSISTENT NOTIFICATION" TAKES EFFECT THE MOMENT IT IS SWITCHED ON
    // (2026-09-24). It used to wait for the next utterance, which is in the
    // background, where Android 12+ may refuse a foreground start -- so the one
    // setting that keeps Easy Voice alive through Clear all and battery
    // optimization could stay off without a word. The app's screens now send a
    // start (applyForegroundSetting) while they are showing, and Android lets an
    // app on screen start its foreground service. Switched off, the foreground
    // is dropped.
    //
    // THE START IS NO LONGER UNDONE WHEN THE SWITCH IS OFF (2026-11-11). It was
    // (stopSelf), so that "off" meant "only as long as the system keeps us
    // bound". The service now keeps itself started while it is in use
    // (keepStarted, above), because the start is what makes Android restart it
    // after a kill; the switch decides only the FOREGROUND state and its
    // notification. Android ends the start itself once nothing uses us.
    //
    // Three kinds of start arrive here: a screen's (applyForegroundSetting), ours
    // (ACTION_KEEP_STARTED) and Android's restart after a kill (intent == null:
    // START_STICKY with no pending start). Only a screen's clears an earlier
    // foreground refusal -- Android lets a screen in front start the foreground
    // service; for the other two onCreate has just tried, from the background.
    override fun onStartCommand(intent: android.content.Intent?, flags: Int, startId: Int): Int {
        keptStarted = true
        try {
            val fromScreen = intent != null && intent.action != ACTION_KEEP_STARTED
            if (showNotificationFlag) {
                if (fromScreen) foregroundRefused = false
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
    // THE RECALL WAITS FOR THE WHOLE WALK, NOT FOR onCreate (owner, 2026-12-23:
    // "jaise hi main application ko update karta hun ... turant Google TTS mar
    // jata hai, vo bind hi nahin ho pata").
    //
    // onCreate binds only the FIRST wave: the engines a language is set up on
    // (startNextInitEngine -> startEngineClient). Every other installed engine
    // is bound later, and only once EVERY first-wave init has landed
    // (initFinished -> startEngineClient, when initializingIndex reaches
    // firstWaveSize). onCreate and onStartCommand are back-to-back messages on
    // the main looper (handleCreateService, then handleServiceArgs), and each
    // first-wave init is a binder round trip through the system's TTS manager,
    // so the second wave is certainly not bound when the start's recall runs.
    //
    // What that costs is docs/INVARIANTS.md #45 and #49, read in AOSP: the recall
    // (notifyChange of TTS_DEFAULT_SYNTH) reaches TalkBack's
    // FailoverTextToSpeech.updateDefaultEngine -> setTtsEngine, whose first act is
    // attemptTtsShutdown on the client it failed over to; and ActiveServices
    // brings a service that is neither STARTED nor bound down at once
    // (bringDownServiceIfNeededLocked -> isServiceNeededLocked). The engine torn
    // down mid-sentence is the one that comes back refusing every language and
    // never answering -- the reported symptom, on every engine the walk had not
    // reached yet.
    //
    // So a start does not recall by itself: the walk's own end does, and it is
    // the first moment every engine the walk knows is bound. A warm process (the
    // walk long over) recalls at once, which is what a screen opening the app
    // needs. An empty pool recalls nothing: calling the reader back with no
    // engine of ours behind it is the same teardown with nothing to lose.
    //
    // THE TRADE, stated: an engine whose init never lands holds the recall back
    // until its own 30 s watchdog gives up (startEngineClient's postDelayed), so
    // a reader that failed over can wait that much longer than it used to. That
    // is the price of never calling it back before we hold anything, and it is
    // the right way round: late speech is recoverable, an engine torn down under
    // its own sentence is not.
    private fun recallWhenEveryEngineIsHeld(why: String) {
        if (initializingIndex < walkList.size || enginePool.isEmpty()) {
            // KEPT, NOT DROPPED (2026-12-23): this start cannot recall yet, and the walk's
            // end will. Without this the end would report only that the engines were ready,
            // which is true of every cold start and names no cause. The first reason wins:
            // it is the event that started this process, and a later one is an addition.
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
        // THE NAME AS ANDROID KNOWS IT, KEPT BESIDE THE NORMALISED ONE.
        //
        // `pkg` above is AutoTTS's own loose comparison key and every lookup in
        // this file matches on it, so it must stay stripped. But it is NOT a
        // package name any more: "_" is legal in an Android package and "com.x
        // .my_tts" normalises to "com.x.mytts", which is not installed.
        //
        // restoreEngine used to hand `pkg` straight to the TextToSpeech
        // constructor, and that is the SECOND way into the defect the init
        // guards now catch: an engine name the system cannot resolve makes
        // AOSP's initTts() fall through step 1 and bind the USER'S DEFAULT
        // engine instead -- Easy Voice -- and report SUCCESS. So for any engine
        // with an underscore in its package, every restore produced a client
        // pointed back at us. Construct with this one; compare with the other.
        val rawPkg: String = pkgName
        var tts: TextToSpeech? = null
        var state: Int = 0
        var locale: java.util.Locale? = null
        var voiceName: String = ""
        var localeSet: Boolean = false
        var listenerSet: Boolean = false
        // TRUE means "the TextToSpeech client currently in `tts` has had our
        // USAGE_ASSISTANCE_ACCESSIBILITY attributes installed on it". AutoTTS's
        // k0.h is the same flag, but it is only ever set to true (AutoTtsService
        // noexc:2052, :2130, :2438) and never cleared, which is wrong for a
        // field that describes a client object AutoTTS itself replaces on
        // restore. Cleared wherever `tts` is replaced -- see RestoreInitListener.
        var audioAttrSet: Boolean = false
        // ONE RESTORE PER EPISODE (owner, 2026-09-23) -- read restoreEngine.
        //   restoring     a restore of THIS engine is in flight
        //   restoreSpent  this episode's one restore has been used; only an
        //                 event clears it (the engine spoke, its process came
        //                 back, its package was updated, Easy Voice was chosen
        //                 in the system's TTS settings)
        //   processGone   our keep-alive binding saw the process die and has
        //                 not seen it come back; a restore now would only wait
        //                 for the same restart, so it waits for the event
        @Volatile var restoring: Boolean = false
        @Volatile var restoreSpent: Boolean = false
        //   restoreSpentSecond  the SECOND and last restore of this episode has been used (G3, 2026-12-23).
        //                 One restore was not enough: a wedged-but-alive engine answers setLanguage SUCCESS
        //                 with no voices, never speaks and never dies, so the one event that would hand the
        //                 budget back can never arrive and the second wedge in an episode was permanent.
        //                 The second restore is bought by the event that engine CAN produce (see languageLoaded).
        @Volatile var restoreSpentSecond: Boolean = false
        @Volatile var processGone: Boolean = false
        //   voicesSeen    this client has listed voices since it was built. FALSE on a fresh client (see
        //                 forgetClientState), so the stale-client question is asked once per client and never
        //                 once per utterance.
        @Volatile var voicesSeen: Boolean = false
        //   restoreWanted an event that hands the restore back arrived WHILE a
        //                 restore was in flight; if that restore fails, it is
        //                 made once more instead of the event being lost
        @Volatile var restoreWanted: Boolean = false
        //   needRetryUsed  the one extra restore a language may ask for after a
        //                  restore FAILED with the engine's process up has been
        //                  used. Given back with the restore by every event
        //                  (rearmRestore), so it is at most two per episode.
        @Volatile var needRetryUsed: Boolean = false
        //   notInstalled   the engine's package was gone when a restore's init
        //                  never answered (J-21). Not a timeout: no restore is
        //                  tried again until an event says it is back
        //                  (rearmRestore clears it).
        @Volatile var notInstalled: Boolean = false
        // The last locale this client refused while provably live (see
        // setLanguageFailed). Describes the client, so forgetClientState clears it.
        @Volatile var refusedLocale: String? = null
        // That refusal would not end by waiting (Invert TTS, failureIsLasting):
        // the engine lists voices and none installed for that language. False
        // while it has no voices at all yet (still loading them) or one for it.
        @Volatile var refusedLasting: Boolean = false
        // The refused locale's ISO3 language, so a success of the same language
        // in another spelling (a voice's hi_IN against a refused hin_IND) is
        // recognised by loadSucceeded.
        @Volatile var refusedIso3: String? = null
        // WHAT THE ENGINE ITSELF SAID WHEN IT FIRST REFUSED (owner's log,
        // 2026-11-25). The refusal above is asked about once, so every later
        // failure of that language logged only "again -- kept" -- and a log
        // switched on after the first refusal (the owner's, after an update)
        // never showed the engine's own answers at all. Kept with the refusal,
        // printed with every repeat and in the "Logging on" summary.
        @Volatile var refusedWhy: String? = null
        // A LOAD OF THAT LANGUAGE SUCCEEDED ON THIS CLIENT (2026-11-21). The
        // refusal above is cached so a language the engine refuses does not pay
        // a getVoices marshal per chunk -- "the same answer from the same client
        // until that client is replaced or its process dies". It was not: an
        // engine that refused while it was still loading its voices (a cold
        // start), or before its voice data was downloaded, later loads that
        // language, and the refusal stayed. The next failure of that language on
        // this client then skipped the probe -- a dead client was "kept" instead
        // of restored -- and reused the old "lasting", with which Invert TTS
        // moves the language off this engine for good. A success is the engine's
        // own answer that the refusal is over. Another language's success leaves
        // it alone (that is what keeps the marshal off mixed text).
        fun loadSucceeded(loc: java.util.Locale?) {
            val refused = refusedLocale ?: return
            val same = loc != null && (refused == loc.toString() ||
                (refusedIso3 != null && try { loc.cachedIso3Language() == refusedIso3 } catch (_: Exception) { false }))
            if (same) { refusedLocale = null; refusedLasting = false; refusedIso3 = null; refusedWhy = null }
        }
        // WHAT `TextToSpeech.getVoice()` WOULD ANSWER, WITHOUT ASKING (2026-09-11).
        //
        // getVoice() is NOT a local read. AOSP:
        //     public Voice getVoice() { ... return getVoice(service, voiceName); }
        //     private Voice getVoice(service, name) { List<Voice> voices = service.getVoices(); ... }
        // -- so every call marshals the engine's ENTIRE voice set across a binder
        // and then picks one entry out of it by name, client-side. For Google TTS
        // that is hundreds of Voice objects, each with a name, a Locale, two ints,
        // a boolean and a feature Set. It is the same expensive call the 2026-09-02
        // pass already cached for the VARIANT SCAN, and it was left uncached here.
        //
        // The name it looks up is `mParams[KEY_PARAM_VOICE_NAME]`, which AOSP writes
        // in exactly two places, so this pair can mirror it EXACTLY rather than
        // approximately:
        //   setVoice(v)      -> on SUCCESS only, param = v.name  => currentVoice = v
        //   setLanguage(loc) -> on success, param = the engine's own
        //                       getDefaultVoiceNameFor(...), a name we are never
        //                       told  => currentVoiceKnown = false, ask next time
        //   a failed call writes nothing                         => leave both alone
        //   a replaced `tts` is a new client with no params       => null, known
        //
        // So a binder call happens only where we genuinely do not know the answer,
        // and never on the repeat path.
        @Volatile var currentVoice: android.speech.tts.Voice? = null
        @Volatile var currentVoiceKnown: Boolean = true
            set(value) { field = value; if (!value) paramLocale = null }
        // The current voice's locale as loadVoice last read it from the client's
        // params (paramsLocaleNow) while the voice NAME was unknown. Kept exactly
        // as long as voiceNow() would keep the voice it reads: dropped whenever a
        // setLanguage makes the voice unknown again, and with the client.
        @Volatile var paramLocale: Array<String>? = null
        // WHOSE NAMED VOICE THE CLIENT IS ON (per-app voice, owner 2026-11-11:
        // "WhatsApp ke liye Samantha ... Telegram ke liye Lekha ... donon app mein
        // alag-alag kaam nahin kar rahe"). 0: the engine's own default voice for
        // its language (the last change was a setLanguage), or nothing loaded
        // yet; 1: a named voice a language's MAIN setup asked for (setVoice);
        // 2: a named voice an APP's voice (or its Test) asked for. A *Default
        // request whose locale matches the current voice did nothing at all, so
        // once two apps -- or an app and the main setup -- put different voices
        // of ONE engine and ONE language on the client, the named one stayed for
        // whoever came next. With 2 here the main setup puts its own voice back;
        // an app's load puts back the engine's default over any named voice.
        // Nothing sets 2 without an app's voice, so without per-app voice every
        // load is decided exactly as before.
        @Volatile var namedBy: Int = 0
        // The last change to the client's voice was an APP's load (its own voice
        // or its Test), named or the engine's default. "Use dedicated engines"
        // keeps whatever a language loaded first (loadVoiceDedicated's guard);
        // a voice an app put on the engine is not that, so the language's own
        // voice is loaded back first and then kept again.
        @Volatile var appLoaded: Boolean = false
        // Called wherever `tts` is replaced. A new TextToSpeech is a new connection
        // with empty mParams, so getVoice() would answer null and the old engine's
        // Voice objects belong to the old connection.
        //
        // localeSet JOINED THIS SET ON 2026-09-16, AND IT IS THE "USE DEDICATED
        // ENGINES" SILENCE (owner: "jaise hi maine on kiya tha to vah sabhi TTS
        // bolna band ho gaya tha").
        //
        // localeSet means "setLanguage or setVoice has succeeded on the client
        // currently in `tts`". Replace `tts` and that is simply no longer true --
        // the new client has had neither call made on it. RestoreInitListener
        // already clears voiceName, locale and audioAttrSet for exactly this
        // reason; localeSet is the one field of that set the 2026-09-03 pass
        // missed. Putting it HERE rather than at the listener is what stops it
        // being missed again: this function's whole contract is "the client was
        // replaced", and all four replacement sites go through it.
        //
        // WHY A STALE `true` IS FATAL RATHER THAN UNTIDY. loadVoiceDedicated's
        // first act is `if (dedicated && localeSet) return` -- so with the switch
        // ON, a wrapper carrying a stale true is never handed a language or a
        // voice again, and, far worse, NEVER CALLS setLanguage OR setVoice AT
        // ALL. Those two calls are the only things that can notice the client is
        // dead, and their failure branch is the only thing that calls
        // restoreEngine. So the ordinary loadVoice path heals itself after a bad
        // restore -- it tries, fails, and restores again -- and the dedicated
        // path cannot: it returns before it can discover anything. The engine
        // stays at state 2 holding a client that can never speak, nothing in the
        // app looks at it again, and only force-stopping the process clears it.
        //
        // AutoTTS leaves its k0.f stale here too, and its restore listener
        // (noexc:2404-2406) clears only `e` and `d`. This is the same DELIBERATE
        // DEPARTURE already taken for audioAttrSet on 2026-09-03, on the same
        // reasoning and at the same site: a flag that describes a client must not
        // outlive the client it describes.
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
        }
        // The locale of the voice the client's params name, as AOSP wrote it there
        // (ISO3 language, ISO3 country, variant of that voice), read with
        // TextToSpeech.getLanguage(), whose body is "No service call, but we're
        // accessing mParams". Null when there is no client or no connection.
        //
        // IT STAYS DEPRECATED ON PURPOSE (2026-12-23). getLanguage() is deprecated
        // since API 21 in favour of getVoice().getLocale(), but getVoice() is not the
        // same read: it marshals getVoices (about 470 voices on Google TTS, as this
        // file says at :1002 and :1980), and this runs on the load path right after
        // setLanguage, the path the 2026-12-17 commit cleared of exactly that marshal
        // so logging would stop slowing language switching. getVoice() also answers
        // null when the params hold no voice name or the named voice is no longer
        // installed, which would send the caller on to voiceNow() and two more
        // marshals where this pays none. No current call reads the client's params
        // without a getVoices marshal, which is the case a deprecated-API allowlist
        // exists for: this one is allowlisted with that reason, and
        // tools/verify/voicenow/run.sh fails on any increase in marshal count.
        // IT ANSWERS NULL WHERE getLanguage ANSWERED THE PARAMS' LOCALE (2026-12-23):
        // getLanguage reported the client's own locale even with no engine voice
        // behind it, while this asks the engine and gives up when the engine has no
        // language - which is the case getVoice needs the named voice in the engine's
        // cached list for. Its only caller (loadVoice) handles the null, so this is a
        // narrower path, not a crash; it is written down here so nobody "restores" it.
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
        val stopExec: java.util.concurrent.ThreadPoolExecutor =
            java.util.concurrent.ThreadPoolExecutor(1, 5, 60L, java.util.concurrent.TimeUnit.SECONDS,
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
    private fun clientListsNoVoices(wrapper: EngineWrapper): Boolean {
        if (wrapper.voicesSeen) return false
        val voices = try { wrapper.tts?.voices } catch (_: Exception) { null } ?: return false
        if (voices.isNotEmpty()) { wrapper.voicesSeen = true; return false }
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
    private fun buyRestore(wrapper: EngineWrapper, evidence: String) {
        if (wrapper.restoreSpentSecond) return
        val second = wrapper.restoreSpent
        if (second) { wrapper.restoreSpent = false; wrapper.restoreSpentSecond = true }
        EasyVoiceLogger.error(EasyVoiceLogger.TAG, wrapper.rawPkg + " " + evidence + " -- the engine is fine and" +
            " the client is stale, so this buys " + (if (second) "the SECOND and last" else "the one") +
            " restore the episode allows and asks again on the new client")
        clientIsDead(wrapper, evidence)
    }
    // THE LANGUAGE IS LOADED BY SETTING THE VOICE THE SCAN ALREADY KNOWS (owner, 2026-12-23, via main:
    // "everything in the whole application should use the official way, whatever the segment"). There is no
    // client API for "the engine's default voice for this locale" - getDefaultVoiceNameFor is on
    // ITextToSpeechService and TextToSpeechService, not on TextToSpeech - so the app chooses from the scan's
    // own record (EngineFinder.bestVoiceFor: not network-required, highest quality, lowest latency) and calls
    // setVoice, whose single loadVoice binder call cannot contradict itself. setLanguage stays as the
    // fallback for the two cases the scan cannot answer: no voice recorded for the language, and the engine
    // refusing the name it was given. The audible consequence - the app now picks the voice for a language
    // left on *Default, where the engine used to pick - is the owner's ruling of 2026-12-23, taken with both
    // sides in front of him.
    private fun loadLanguageByVoice(wrapper: EngineWrapper, locale: java.util.Locale, appLoaded: Boolean): Boolean {
        val chosen = EngineFinder.bestVoiceFor(wrapper.rawPkg, locale)
        if (chosen != null) {
            val result = try { wrapper.tts?.setVoice(chosen) } catch (_: Exception) { null }
            if (result != null && result >= TextToSpeech.SUCCESS) {
                wrapper.localeSet = true
                wrapper.loadSucceeded(chosen.locale)
                wrapper.currentVoice = chosen
                wrapper.currentVoiceKnown = true
                wrapper.namedBy = 0
                wrapper.appLoaded = appLoaded
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Set voice 1: " + chosen.name + " res=" + result }
                // G2 AND G3 HERE TOO: a client that answers SUCCESS and lists nothing is the owner's shape,
                // and this is now the path every *Default language takes.
                if (clientListsNoVoices(wrapper)) buyRestore(wrapper, "setVoice(" + chosen.name + ") answered SUCCESS and the client lists NO voices at all")
                return true
            }
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, wrapper.rawPkg + " setVoice(" + chosen.name + ") = " + result +
                " for " + locale + "; no voice of that name will be used, asking for the engine's default instead")
        }
        val setLangResult = wrapper.tts?.setLanguage(locale)
        if (setLangResult != null && setLangResult >= TextToSpeech.LANG_AVAILABLE) { languageLoaded(wrapper, locale, appLoaded); return true }
        setLanguageFailed(wrapper, locale, setLangResult)
        return false
    }
    private fun languageLoaded(wrapper: EngineWrapper, locale: java.util.Locale, appLoaded: Boolean) {
        wrapper.localeSet = true
        wrapper.loadSucceeded(locale)
        wrapper.currentVoiceKnown = false
        wrapper.namedBy = 0
        wrapper.appLoaded = appLoaded
        // G2 AND G3, IN THE ONE PLACE EVERY SUCCESSFUL LOAD PASSES (2026-12-23). 463f5f3e asked this inside the
        // REFUSAL branch only, so a client that answers SUCCESS and lists nothing - the owner's shape, which
        // 1181 did not fix - was never tested. The question is asked here, once, for every way a language loads.
        if (!clientListsNoVoices(wrapper)) return
        buyRestore(wrapper, "setLanguage(" + locale + ") answered SUCCESS and the client lists NO voices at all")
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
        if (wrapper.tts != null && wrapper.refusedLocale == locale.toString()) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, wrapper.rawPkg + " setLanguage(" + locale + ") = " + result + " again -- kept" +
                (wrapper.refusedWhy?.let { "; when it first refused: $it" } ?: ""))
            voiceLoadLasting = wrapper.refusedLasting
            return
        }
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
            val voices = try { client?.voices } catch (_: Exception) { null }
            val forLang = voices?.count { v -> try { v.locale.cachedIso3Language() == locale.cachedIso3Language() } catch (_: Exception) { false } }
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
                // the same budget every other restore uses (restoreSpent, cleared only by an event - the engine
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
                    buyRestore(wrapper, "setLanguage(" + locale + ") = -2 while isLanguageAvailable = " + available +
                        " (the engine says available, the client refuses: its list is stale)")
                    return
                }
                if (voices.isEmpty() && !wrapper.restoreSpent) {
                    EasyVoiceLogger.error(EasyVoiceLogger.TAG, wrapper.rawPkg +
                        " setLanguage(" + locale + ") refused and the client lists NO voices at all -- a stale" +
                        " client and a cold engine look identical here, so this buys the one restore the episode" +
                        " allows and asks again on the new client")
                    clientIsDead(wrapper, "setLanguage refused and the client lists no voices")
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
    // True when the client is connected and answering -- kept, the voice merely
    // refused -- and false when it was found dead (its restore is asked for).
    private fun setVoiceFailed(wrapper: EngineWrapper, voice: android.speech.tts.Voice, result: Int?): Boolean {
        try {
            val client = wrapper.tts
            val voices = try { client?.voices } catch (_: Exception) { null }
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, wrapper.rawPkg + " setVoice(" + voice.name + ") = " + result +
                "; voices = " + (voices?.size?.toString() ?: "null (no connection)"))
            if (client != null && voices != null &&
                isSameEnginePkg(EngineFinder.boundEngineOf(client, wrapper.rawPkg), wrapper.rawPkg)) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, wrapper.rawPkg + " is connected and answering -- kept, not restored")
                return true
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
    private fun clientIsDead(wrapper: EngineWrapper, why: String) {
        if (wrapper.restoring || (wrapper.state == -1 && wrapper.tts == null)) return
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
            if (voices != null && isSameEnginePkg(EngineFinder.boundEngineOf(client, wrapper.rawPkg), wrapper.rawPkg)) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, wrapper.rawPkg + " " + why + " but is connected and answering -- kept")
                return
            }
            clientIsDead(wrapper, why + " and the engine does not answer")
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
                clientIsDead(wrapper, "the scan found its client not answering")
            } catch (ex: Throwable) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "onLiveClientFailed: " + ex.toString())
            }
        }
    }

    private fun loadVoiceImpl(pkg: String, locale: java.util.Locale, variant: String, dedicated: Boolean, exact: Boolean = false) {
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "LoadVoice " + pkg + " " + locale + " " + variant }
        if (dedicated && modeInt != 3) { loadVoiceDedicated(pkg, locale, variant, dedicated); return }
        val normPkg = normPkg(if (pkg.isEmpty()) lastEnginePkg else { lastEnginePkg = pkg; pkg })
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " current engine: " + normPkg }
        var idx = -1
        for (index in 0 until enginePool.size) { if (enginePool[index].pkg == normPkg && enginePool[index].state == 2) { EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " found!" }; idx = index; break } }
        if (idx != -1) {
            engineIndex = idx
            val wrapper = enginePool[idx]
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
                    // entryAt is the accessor the same pass introduced: it takes the
                    // list monitor for ONE element and answers null past the end, so
                    // no lock is held across the body and the logging inside the
                    // sibling loop cannot nest the logger's monitor inside this one
                    // (INVARIANTS #3).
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
                if (otherNamedVoice || (if (nameOwed) !localeMatchesParams(locale, paramsLocale!!) else !localeMatches(locale, curLocale))) {
                    // NOT "vs zxx" ANY MORE (2026-12-23): zxx was this file's placeholder printing itself as if
                    // it were a locale the engine had reported, and it sent three readers after a sentinel that
                    // does not exist in any voice list. Say what it means: this client has no voice name recorded.
                    EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { locale.toString() + " vs " + (if (curVoiceName.isEmpty()) "no voice name recorded on this client" else curLocale.toString()) + (if (otherNamedVoice) " (" + curVoiceName + " is not this voice)" else "") }
                    loadLanguageByVoice(wrapper, locale, exact)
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
                        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Set voice 2: " + voiceObj.name + " res=" + setVoiceResult }
                    } else matchedAVoice = !setVoiceFailed(wrapper, voiceObj, setVoiceResult)
                }
                if (!matchedAVoice && (otherNamedVoice || !(if (nameOwed) localeMatchesParams(locale, paramsLocale!!) else localeMatches(locale, curLocale)))) {
                    val setLangResult = wrapper.tts?.setLanguage(locale)
                    if (setLangResult != null && setLangResult >= TextToSpeech.LANG_AVAILABLE) { languageLoaded(wrapper, locale, exact); EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Set voice 3: " + locale + " res = " + setLangResult + " " + wrapper.tts.toString() } } else setLanguageFailed(wrapper, locale, setLangResult)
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
    private fun recoverEngineNotReady(rawPkg: String) { onMainThread { recoverEngineNotReadyMain(rawPkg) } }
    private fun recoverEngineNotReadyMain(rawPkg: String) {
        try {
            if (rawPkg.isEmpty() || rawPkg.equals("disable", true) || rawPkg == packageName) return
            // An in-app voice (Piper) is no engine to bind or restore:
            // it is spoken here.
            if (InAppVoices.isInApp(rawPkg)) return
            val normPkg = normPkg(rawPkg)
            var wrapper: EngineWrapper? = null
            for (index in 0 until enginePool.size) { if (enginePool[index].pkg.equals(normPkg, true)) { wrapper = enginePool[index]; break } }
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
            bindEngineKeepAlive(wrapper.rawPkg)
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
            val keepAliveSaysDown = wrapper.processGone || !engineProcessUp(wrapper.rawPkg)
            if (!wrapper.restoring && !wrapper.needRetryUsed && (wrapper.restoreSpent || keepAliveSaysDown)) {
                wrapper.needRetryUsed = true
                wrapper.restoreSpent = false
                wrapper.restoreSpentSecond = false
                if (keepAliveSaysDown) {
                    EasyVoiceLogger.error(EasyVoiceLogger.TAG, "restoreTts " + wrapper.pkg + ": a language needs it and our binding has not seen its process back -- once through the system")
                    restoreEngine(wrapper.pkg, "not ready when a language asked for it", viaSystem = true, quiet = true)
                    return
                }
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "restoreTts " + wrapper.pkg + ": its last restore failed and a language needs it -- one more")
            }
            restoreEngine(wrapper.pkg, "not ready when a language asked for it")
        } catch (ex: Throwable) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "recoverEngineNotReady: " + ex.toString())
        }
    }
    private fun loadVoiceOriginal(pkg: String, locale: java.util.Locale) {
        val normPkg = normPkg(if (pkg.isEmpty()) lastEnginePkg else { lastEnginePkg = pkg; pkg })
        var idx = -1
        for (index in 0 until enginePool.size) { if (enginePool[index].pkg == normPkg && enginePool[index].state == 2) { idx = index; break } }
        if (idx != -1) {
            engineIndex = idx; val wrapper = enginePool[idx]
            // g0 runs the comparison unconditionally: the wrapper's locale can
            // be null, and n.e(null) is "zxx" while n.d(null) is "". Skipping
            // the whole test on null is not the same thing -- a request whose
            // own iso3 also resolves to "zxx" would match and AutoTTS would do
            // nothing, where a null check falls through to setLanguage.
            val wrapperLocale = wrapper.locale
            val reqCountry = nullableIso3Country(locale)
            if (nullableIso3(wrapperLocale) == nullableIso3(locale) &&
                (nullableIso3Country(wrapperLocale) == reqCountry || reqCountry.isEmpty())) return
            if (loadLanguageByVoice(wrapper, locale, false)) { wrapper.locale = locale; wrapper.voiceName = "" }
        } else { engineIndex = -1; voiceLoadFailed = true; recoverEngineNotReady(if (pkg.isEmpty()) lastEnginePkg else pkg) }
    }
    private fun loadVoiceDedicated(pkg: String, locale: java.util.Locale, variant: String, dedicated: Boolean) {
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "loadVoice_Secondary " + pkg + " " + locale + " " + variant }
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Current Engine " + lastEnginePkg }
        val normPkg = normPkg(if (pkg.isEmpty()) lastEnginePkg else { lastEnginePkg = pkg; pkg })
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " current engine: " + normPkg }
        var idx = -1
        for (index in 0 until enginePool.size) { if (enginePool[index].pkg == normPkg && enginePool[index].state == 2) { EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " found!" }; idx = index; break } }
        if (idx == -1) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "TTS is not ready"); engineIndex = -1; voiceLoadFailed = true; recoverEngineNotReady(if (pkg.isEmpty()) lastEnginePkg else pkg); return }
        val previousEngineIndex = engineIndex
        engineIndex = idx
        val wrapper = enginePool[idx]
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
            if (loadLanguageByVoice(wrapper, locale, false)) { wrapper.locale = locale; wrapper.voiceName = locale.variant }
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
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Set voice 2: " + voiceObj.name }
                wrapper.currentVoice = voiceObj; wrapper.currentVoiceKnown = true; wrapper.namedBy = 1; wrapper.appLoaded = false
                wrapper.locale = voiceObj.locale; wrapper.voiceName = effectiveVariant; wrapper.localeSet = true; wrapper.loadSucceeded(voiceObj.locale)
                return
            }
            setVoiceFailed(wrapper, voiceObj, setVoiceResult)
        }
        if (wrapper.namedBy == 2 || !localeMatches(locale, engineLocale)) {
            val setLangResult = wrapper.tts?.setLanguage(locale)
            if (setLangResult != null && setLangResult >= TextToSpeech.LANG_AVAILABLE) { languageLoaded(wrapper, locale, false); wrapper.locale = locale; wrapper.voiceName = locale.variant; EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Set voice 3" } } else setLanguageFailed(wrapper, locale, setLangResult)
        }
    }

    // ==========================================================================
    //  ENGINE INIT, RESTORE AND KEEP-ALIVE
    // ==========================================================================
    private fun initAllEngines() {
        synchronized(this) {
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "initAllTTS" }
            var index = 0
            while (index < enginePool.size) {
                try {
                    enginePool[index].stop()
                    enginePool[index].release()
                } catch (_: Exception) {}
                index++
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
        bindEngineKeepAlive(enginePkg)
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
        for (index in 0 until enginePool.size) {
            val wrapper = enginePool[index]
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
                    (if (wrapper.processGone) ", its process is gone" else "") +
                    (wrapper.refusedLocale?.let { refused -> ", refused " + refused + (wrapper.refusedWhy?.let { why -> " (" + why + ")" } ?: "") } ?: "")
            }
        }
    }
    private fun afterStartupFailure(wrapper: EngineWrapper, why: String) {
        try {
            if (destroyed) return
            if (engineProcessUp(wrapper.rawPkg)) restoreEngine(wrapper.pkg, why)
            else { wrapper.processGone = true; bindEngineKeepAlive(wrapper.rawPkg); EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "restoreTts " + wrapper.pkg + " (" + why + "): restoring it when its process is up" } }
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
                        bindEngineKeepAlive(rawPkg)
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
    //   * ONE per episode: `restoreSpent`. The first failure spends it; every
    //     later failure in the same episode is a log line. It is given back
    //     only by an EVENT that means the engine can be reached again:
    //         the engine spoke (onStart)
    //         its process came back (keep-alive onServiceConnected)
    //         its package was installed, updated or changed (packageReceiver)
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
        for (index in 0 until enginePool.size) { if (enginePool[index].pkg.equals(norm, ignoreCase = true)) return enginePool[index] }
        return null
    }
    // Set in onDestroy: no restore starts after it, and one still in flight
    // releases its client instead of handing it to a dead service.
    @Volatile private var destroyed = false
    private fun restoreEngineMain(pkg: String, why: String, viaSystem: Boolean = false, quiet: Boolean = false) {
        if (destroyed) return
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
            if (wrapper.restoreSpent) { EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "restoreTts " + wrapper.pkg + " (" + why + "): restored once already -- waiting for it to come back" }; return }
            // NOT INSTALLED ANY MORE (J-21, 2026-12-23): the watchdog asked the
            // package manager when this engine's init never answered and found it
            // gone. Waiting for it again is what the clock already proved
            // pointless; rearmRestore clears the flag the moment an event says the
            // engine is back.
            if (wrapper.notInstalled) { EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "restoreTts " + wrapper.pkg + " (" + why + "): its package is not installed any more" }; return }
            if (viaSystem) {
                // The system binds it (see restoreEngine); our binding's view of
                // the process is not asked. A failure sets processGone again
                // (restoreFailed) when the binding does not show the process up.
                wrapper.processGone = false
            } else if (wrapper.processGone) {
                // Waiting needs a binding that can report the return. One that
                // is missing (its bind failed mid-update) is made again here;
                // if that fails too, the package receiver reports the install.
                bindEngineKeepAlive(wrapper.rawPkg)
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "restoreTts " + wrapper.pkg + " (" + why + "): its process is down -- restoring it when it is back" }
                return
            }
            // ONLY INTO A PROCESS THAT IS UP (2026-09-24). The keep-alive binding
            // holds the engine's IBinder, and isBinderAlive() says whether that
            // process is running now. When it is not -- the binding is still
            // connecting, or its bind failed while the engine was being updated
            // -- a client built now can only wait for the same start, and when
            // its init fails the episode's one restore is gone with no event
            // left to give it back. So it waits instead: processGone is set, the
            // binding is made if missing, and its onServiceConnected (the
            // process is up) makes this restore. The restore is not spent.
            if (!viaSystem && !engineProcessUp(wrapper.rawPkg)) {
                wrapper.processGone = true
                bindEngineKeepAlive(wrapper.rawPkg)
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "restoreTts " + wrapper.pkg + " (" + why + "): its process is not up yet -- restoring it when it is" }
                return
            }
            wrapper.restoring = true
            wrapper.restoreSpent = true
            // A quiet restore leaves the wrapper at -1 (see restoreEngine): no
            // loader picks it either way, and no utterance waits for it.
            wrapper.state = if (quiet) -1 else 1
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "restoreTts " + wrapper.pkg + " (" + why + ")" +
                (if (viaSystem) " through the system" else "") + (if (quiet) ", not waited for" else ""))
            // stop() and shutdown() capture the client at call time (see
            // EngineWrapper.stop), so dropping it from the wrapper right after is
            // safe, and nothing can speak into it while the new one binds.
            try { wrapper.stop(); wrapper.shutdown() } catch (_: Exception) {}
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
            wrapper.restoreSpent = false
            wrapper.restoreSpentSecond = false
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "restore of " + wrapper.pkg + " failed (" + why + "); an event came in meanwhile -- restoring it again")
            // Every event that sets restoreWanted says the engine is wanted now
            // (its process back, its package installed, Easy Voice chosen), so
            // the repeat goes through the system rather than waiting on our
            // binding.
            restoreEngine(wrapper.pkg, "an event arrived during the last restore", viaSystem = true)
            return
        }
        if (!engineProcessUp(wrapper.rawPkg)) {
            wrapper.processGone = true
            bindEngineKeepAlive(wrapper.rawPkg)
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "restore of " + wrapper.pkg + " failed (" + why + ") and its process is not up -- restoring it when it is")
            return
        }
        EasyVoiceLogger.error(EasyVoiceLogger.TAG, "restore of " + wrapper.pkg + " failed (" + why + ") with its process up -- waiting for the next event")
    }
    // THE ONE WAY AN EVENT GIVES THE RESTORE BACK. While a restore is in flight
    // the event is remembered (restoreFailed answers it) instead of dropped.
    // `viaSystem`: the event says the engine should be started now rather than
    // after our keep-alive binding sees its process -- its package was
    // installed, replaced or changed, or Easy Voice was just chosen in the
    // system's TTS settings (see restoreEngine).
    private fun rearmRestore(wrapper: EngineWrapper, why: String, viaSystem: Boolean = false) {
        wrapper.restoreSpent = false
        wrapper.restoreSpentSecond = false
        wrapper.needRetryUsed = false
        // An event that says the engine can be reached again also unsays "its
        // package is gone" (J-21): an install, a process that came back, Easy
        // Voice being chosen in the settings.
        wrapper.notInstalled = false
        if (wrapper.restoring) { wrapper.restoreWanted = true; return }
        if (wrapper.state == -1) restoreEngine(wrapper.pkg, why, viaSystem)
    }
    // THE ENGINE'S PROCESS IS BACK (keep-alive onServiceConnected). The event
    // that ends a death episode: the restore is handed back, and a wrapper left
    // without a client (-1) is restored now, once. It is also the first connect
    // of every startup bind, while the init is still running -- that wrapper is
    // at 0 or 2, and -1 is the exact test, so nothing is done for it.
    //
    // This is also what made -1 recoverable in the first place (2026-09-03):
    // before it, a wrapper that reached -1 was terminal, because every other
    // restore site found its wrapper with `state == 2`.
    private fun onEngineProcessBack(pkg: String) {
        val wrapper = wrapperFor(pkg) ?: return
        wrapper.processGone = false
        rearmRestore(wrapper, "its process is back")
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
    private val packageReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
            try {
                val changed = intent?.data?.schemeSpecificPart ?: return
                // The engine lists are read again by EngineFinder's own receiver
                // (one scan, 2026-11-19); this one makes the pool's engine ready
                // again.
                val replacing = intent.getBooleanExtra(android.content.Intent.EXTRA_REPLACING, false)
                if (intent.action == android.content.Intent.ACTION_PACKAGE_REMOVED) return
                // ONE REBIND PER UPDATE (2026-09-30, "koi chijen double double
                // nahin honi chahie"). An update sends ADDED(replacing) and then
                // REPLACED; both used to unbind and bind the keep-alive and ask for
                // the restore, the second while the first bind was still
                // connecting. The ADDED half is skipped here, as EngineFinder's
                // receiver skips it; REPLACED does the work.
                if (intent.action == android.content.Intent.ACTION_PACKAGE_ADDED && replacing) return
                val wrapper = wrapperFor(changed) ?: return
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Package " + changed + ": " + intent.action)
                enginePackageChanged(wrapper, intent.action?.substringAfterLast('_')?.lowercase() ?: "changed")
            } catch (ex: Throwable) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "packageReceiver: " + ex.toString())
            }
        }
    }
    // An engine's package was installed, replaced or changed (the install is
    // over: the system sends these after it, AOSP InstallPackageHelper's post-
    // install step). A live keep-alive binding reports the process itself; only
    // a missing or dead one is made again. The restore it gives back goes through
    // the system at once (rearmRestore, viaSystem): before 2026-11-11 it waited
    // for that binding to connect, and a binding that never did -- parked while
    // the package was frozen, or refused by the phone maker -- left the engine
    // silent until this process died.
    private fun enginePackageChanged(wrapper: EngineWrapper, what: String) {
        // An update or a force stop of the engine ended its started state with
        // its process: the next connect starts it again (keepEngineStarted).
        engineServicesStarted.remove(wrapper.rawPkg)
        engineStartRefused.remove(wrapper.rawPkg)
        if (wrapper.processGone || !engineBinders.containsKey(wrapper.rawPkg)) {
            unbindEngineKeepAlive(wrapper.rawPkg)
            bindEngineKeepAlive(wrapper.rawPkg)
        }
        rearmRestore(wrapper, "its package was " + what, viaSystem = true)
    }
    @Volatile private var packageReceiverRegistered = false
    private fun registerPackageReceiver() {
        val filter = android.content.IntentFilter()
        filter.addAction(android.content.Intent.ACTION_PACKAGE_ADDED)
        filter.addAction(android.content.Intent.ACTION_PACKAGE_REPLACED)
        filter.addAction(android.content.Intent.ACTION_PACKAGE_CHANGED)
        filter.addAction(android.content.Intent.ACTION_PACKAGE_REMOVED)
        filter.addDataScheme("package")
        ContextCompat.registerReceiver(this, packageReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        packageReceiverRegistered = true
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
                    // Its process is up: the client just connected to it. A
                    // keep-alive binding that does not show it -- missing, or
                    // parked (see restoreEngine) -- is made again now, into a
                    // running process, so the next death is seen again.
                    wrapper.processGone = false
                    if (!engineProcessUp(wrapper.rawPkg)) {
                        unbindEngineKeepAlive(wrapper.rawPkg)
                        bindEngineKeepAlive(wrapper.rawPkg)
                    }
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
    private fun keepAliveLockFor(pkg: String): Any {
        return keepAliveLocks.computeIfAbsent(pkg) { Any() }
    }
    private fun bindEngineKeepAlive(pkg: String) {
        synchronized(keepAliveLockFor(pkg)) {
        if (engineBinders.containsKey(pkg)) return
        try {
            val intent = android.content.Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE).setPackage(pkg)
            val resolveInfo = packageManager.resolveService(intent, 0)
            if (resolveInfo == null || resolveInfo.serviceInfo == null) { EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "No TTS service found in " + pkg }; return }
            val component = android.content.ComponentName(resolveInfo.serviceInfo.packageName, resolveInfo.serviceInfo.name)
            intent.component = component
            engineComponents[pkg] = component
            // ALL FOUR ARE GUARDED (2026-09-11). Android delivers every
            // ServiceConnection callback on the MAIN LOOPER, so an escape from any
            // of them is an uncaught exception on the main thread and therefore the
            // death of this process -- and a dead TTS engine process is a screen
            // reader with no voice. onServiceDisconnected is the worst of the four:
            // it is the path that unparks a waiting synthesis thread
            // (onEngineProcessGone).
            //
            // NONE OF THEM RESTORES ON A DEATH ANY MORE (2026-09-23). A death marks
            // the wrapper dead and waits; onServiceConnected -- the process is back
            // -- is where the one restore of that episode is made. See restoreEngine.
            val conn = object : android.content.ServiceConnection {
                override fun onServiceConnected(name: android.content.ComponentName?, service: android.os.IBinder?) { try { EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Keep-alive bound to " + name?.flattenToShortString() }; onKeepAliveConnected(pkg, service) } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "onServiceConnected: " + ex.toString()) } }
                override fun onServiceDisconnected(name: android.content.ComponentName?) { try { EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Engine process died: " + name?.flattenToShortString() }; onKeepAliveLost(pkg) } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "onServiceDisconnected: " + ex.toString()) } }
                // A binding death is what a Play Store update or a force stop of
                // the engine produces. onEngineProcessGone takes the wrapper to -1
                // (state 2 over a dead process was the one state recovery could not
                // see, 2026-09-16), and the fresh binding reports the return. If
                // the fresh bind fails mid-update, packageReceiver reports it.
                override fun onBindingDied(name: android.content.ComponentName?) { try { EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Binding died: " + name?.flattenToShortString() }; onKeepAliveLost(pkg); unbindEngineKeepAlive(pkg); bindEngineKeepAlive(pkg) } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "onBindingDied: " + ex.toString()) } }
                override fun onNullBinding(name: android.content.ComponentName?) { try { EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Service returned null binding" }; unbindEngineKeepAlive(pkg) } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "onNullBinding: " + ex.toString()) } }
            }
            // The plain binding, on the main looper (2026-12-10: the executor
            // and BIND_INCLUDE_CAPABILITIES of build 1042 are undone with its
            // unheld engines -- see startNextInitEngine). Never BIND_ABOVE_CLIENT:
            // AOSP ProcessServiceRecord.modifyRawOomAdj makes the BINDING app one
            // level less important, so Easy Voice would be killed before its
            // engines and the screen reader would fail over.
            val bound = try { bindService(intent, conn, android.content.Context.BIND_AUTO_CREATE or android.content.Context.BIND_IMPORTANT) } catch (_: Exception) { false }
            if (bound) {
                engineBinders[pkg] = conn
            } else {
                // A FAILED bindService STILL LEAVES THE CONNECTION REGISTERED,
                // and only unbindService takes it back. Read from AOSP rather
                // than from the return value's wording: ContextImpl.
                // bindServiceCommon calls mPackageInfo.getServiceDispatcher(conn,
                // ...) -- which registers it -- BEFORE it asks the
                // ActivityManager, and when the AM answers 0 (this false) that
                // registration is NOT undone. unbindService is what calls
                // forgetServiceDispatcher.
                //
                // So every failed bind leaked one dispatcher entry, and this is
                // not a one-shot path: onBindingDied does unbind-then-bind, so a
                // flaky engine leaks one per cycle on a START_STICKY service that
                // can run for days, until the context is destroyed and logcat
                // says "ServiceConnection ... leaked".
                try { unbindService(conn) } catch (_: Exception) {}
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "bindService failed for " + pkg }
            }
        } catch (_: Exception) { EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "bindService failed for " + pkg } }
        }
    }
    // THE KEEP-ALIVE BINDING SAW THE ENGINE'S PROCESS UP (its connect): its
    // binder is kept for engineProcessUp, its service is started as well
    // (keepEngineStarted), and the episode's restore is handed back.
    private fun onKeepAliveConnected(pkg: String, service: android.os.IBinder?) {
        if (service != null) engineServiceBinders[pkg] = service
        keepEngineStarted(pkg)
        onEngineProcessBack(pkg)
    }
    // ... SAW IT GO (a disconnect, or the binding died): the process and its
    // started state are gone; the wrapper is marked dead (onEngineProcessGone).
    private fun onKeepAliveLost(pkg: String) {
        engineServiceBinders.remove(pkg)
        engineServicesStarted.remove(pkg)
        onEngineProcessGone(pkg)
    }
    // ==========================================================================
    //  AN ENGINE'S SERVICE OUTLIVES THIS PROCESS (owner, 2026-12-03: "update ke
    //  bad Google TTS Nahin bola ... ek hi bar Mein vah zero Dikhai Hi Na ...
    //  working zero Mein Aisa Hona Hi Nahin chahie", and "Clear all" on OnePlus).
    //
    //  The owner's three reports of an engine gone silent all came after THIS
    //  process was killed while the screen reader spoke through it: a force
    //  stop (2026-09-23), and an update of Easy Voice (2026-11-25, 2026-12-03).
    //  Each time the engine came back answering, listing NO voices, accepting
    //  speech and never saying a word -- until its OWN process died (Clear all
    //  on the owner's phone). Read in AOSP, not assumed:
    //    * ActiveServices.killServicesLocked: a dying client's connections are
    //      all removed (removeConnectionLocked), and a service left with no
    //      BIND_AUTO_CREATE connection that was never STARTED is brought down
    //      at once (isServiceNeededLocked) -- whatever it is in the middle of.
    //      TalkBack binds US, not the engine, so our bindings are usually the
    //      engine's only ones: its service was destroyed under the sentence it
    //      was saying, and a fresh one made in the same process a moment later
    //      (TalkBack's failover, our restart). What breaks inside the engine
    //      then is its own code, closed; that the teardown happens, and why, is
    //      AOSP's.
    //    * Service (class doc): "A service can be both started and have
    //      connections bound to it. In such a case, the system will keep the
    //      service running as long as either it is started or there are one or
    //      more connections to it with the Context.BIND_AUTO_CREATE flag."
    //    * ActiveServices.startServiceLocked checks the ENGINE's uid
    //      (getAppStartModeLOSP(appUid = r.appInfo.uid)): while a reader's
    //      session or our binding uses the engine its uid is active, and the
    //      start is allowed. Service.onStartCommand's default only returns
    //      START_STICKY; TextToSpeechService does not override it.
    //    * Nothing is kept for ever: when nothing uses the engine its uid goes
    //      idle and ActiveServices.stopInBackgroundLocked stops the started
    //      service ("Stopping service due to app idle") -- quietly, with nothing
    //      being spoken.
    //  So every engine we bind is also STARTED. Our death takes away only our
    //  connections; the engine's service stays up and finishes its stop the
    //  ordinary way (our caller identity dies: TextToSpeechService's CallbackMap
    //  stops our speech), and the reader's failover client and our next process
    //  find that same, working service. Asked when the keep-alive binding sees
    //  the engine up: one ask per engine per process. A death of the engine's
    //  process forgets it, and the next connect asks again. A second ask after
    //  the engine's first accepted speech, for an ask refused while its app was
    //  in the background, was written and REMOVED on the owner's word
    //  (2026-12-03: "background mein mana hone par bolne ke baad dobara poochna
    //  ... sirf Hata Do"): nothing on the speaking path touches this.
    //  docs/INVARIANTS.md #49, invariants.sh #39.
    // ==========================================================================
    private fun keepEngineStarted(pkg: String) {
        if (engineServicesStarted.contains(pkg) || engineStartRefused.contains(pkg)) return
        val component = engineComponents[pkg] ?: return
        try {
            val started = startService(android.content.Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE).setComponent(component))
            if (started != null) {
                engineServicesStarted.add(pkg)
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Keep-alive: " + pkg + " started as well, so its service outlives Easy Voice")
            } else {
                // Not found (or dropped by the system): nothing to ask again.
                engineStartRefused.add(pkg)
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Keep-alive: " + pkg + " could not be started (no such service)")
            }
        } catch (ex: SecurityException) {
            engineStartRefused.add(pkg)
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Keep-alive: " + pkg + " may not be started: " + ex.message)
        } catch (ex: IllegalStateException) {
            // Its app is in the background now (ServiceStartNotAllowedException
            // from API 31 is one of these): asked again at its next connect.
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Keep-alive: " + pkg + " not started yet (its app is in the background): " + ex.message)
        } catch (ex: Throwable) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Keep-alive: starting " + pkg + " failed: " + ex.toString())
        }
    }
    private fun unbindEngineKeepAlive(pkg: String) {
        synchronized(keepAliveLockFor(pkg)) {
            engineServiceBinders.remove(pkg)
            val conn = engineBinders.remove(pkg) ?: return
            try { unbindService(conn) } catch (_: Exception) {}
        }
    }
    private fun unbindAllEngineKeepAlive() { for (boundPkg in engineBinders.keys.toList()) unbindEngineKeepAlive(boundPkg) }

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
        return synchronized(this) {
            if (stale != null && stale()) return@synchronized null
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "onLoadLanguage: " + langCode + " " + countryCode + " " + variantName }
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "loadLanguage " + langCode + " " + countryCode + " " + variantName }
            val plan = LangStore.loadPlan(langCode ?: "",
                if (langCode.isNullOrEmpty()) "" else iso3OfCode(langCode.lowercase()), modeInt)
            if (needEngine && plan.rawEngine.isEmpty()) return@synchronized null
            val result = if (calledFromOwnClient("onIsLanguageAvailable")) TextToSpeech.LANG_NOT_SUPPORTED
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
        for (index in 0 until enginePool.size) {
            val wrapper = enginePool[index]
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
        return wrapper.state == 2 && !wrapper.restoring && !wrapper.processGone && wrapper.tts != null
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
            for (index in 0 until enginePool.size) {
                val wrapper = enginePool[index]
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
            var index = 0
            while (index < enginePool.size) {
                val wrapper = enginePool[index]
                if (wrapper.pkg == pkg && wrapper.state == 2 && wrapper.listenerSet) {
                    EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " - calling stop for " + wrapper.pkg }
                    EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "stop " + utteranceId }
                    wrapper.stop(stoppingGeneration)
                }
                index++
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
            val out = detectWindowOrSpans(text, latinFallback, nonLatinFallback, disableAdvancedFlag,
                EasyVoiceLogger.isLoggingEnabled(), quick)
            val head = out[0]
            val markerIdx = head.indexOf('\u0001')
            var lang = head
            if (markerIdx >= 0) {
                if (markerIdx + 1 < head.length) for (line in head.substring(markerIdx + 1).split('\n')) if (line.isNotEmpty()) EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { line }
                lang = head.substring(0, markerIdx)
            }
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
            setIsoMap(pairs.map { it.first }.toTypedArray(), pairs.map { it.second }.toTypedArray())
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
            block("un", isLatinCommonInherited(folded.codePointAt(0)), folded)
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
        try { nativeFoldAndDetect(text, quickCharacterFlag) } catch (ex: Throwable) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "nativeFoldAndDetect failed: $ex")
            if (text.isEmpty()) arrayOf(text)
            else arrayOf(text, "un", if (isLatinCommonInherited(text.codePointAt(0))) "1" else "0", text)
        }
    // clsCLD2.g: Script is Latin, Common or Inherited. From the app's own
    // generated table (UnicodeTables, owner 2026-10-06) rather than
    // Character.UnicodeScript, whose answer is whatever Unicode the phone's
    // Android carries -- a character newer than that was "Unknown" there.
    private fun isLatinCommonInherited(codePoint: Int): Boolean = UnicodeTables.isLatinCommonInherited(codePoint)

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
            val iso3 = locale.cachedIso3Language()
            when (iso3) { "cmn", "lzh", "gan", "hak" -> "zho"; else -> iso3 }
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
        setReadingSettings(
            arrayOf(latin, nonLatin, mode, normalizeLangCode(key.numberSpecific), normalizeLangCode(key.puncSpecific),
                normalizeLangCode(key.emojiSpecific), key.neutralDefault),
            intArrayOf(key.numberMode, key.puncMode, key.emojiMode, if (key.punctuationInFlow) 1 else 0,
                if (key.smartNumber) 1 else 0, key.smartNumberGroupSize, neutralType, if (key.disableAdvanced) 1 else 0,
                if (detect) 1 else 0, if (singleStops) 1 else 0))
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
    private fun reloadLanguagesIfMissing() {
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
        mayAwaitEngine.set(true)
        // An utterance is in flight: a background scan does not read an engine
        // now (ScanYield). Its end, below, is the event that lets it go on.
        synthesizingNow = true
        boostSynthesisThread()
        try {
            onSynthesizeTextImpl(request, callback)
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
    private fun onSynthesizeTextImpl(request: SynthesisRequest?, callback: SynthesisCallback?) {
        val workStart = System.nanoTime()
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "\n-------------------------------\nonSynthesizeText" }
        reloadLanguagesIfMissing()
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
        // and before this line -- see stopsSeen. It is answered below, once the
        // text is known to be worth speaking.
        val myGeneration: Int
        val stoppedBeforeStart: Boolean
        synchronized(syncLock) {
            myGeneration = ++synthesisGeneration
            stoppedBeforeStart = stopsSeen != stopsAtLastEnd
            isStopped = false; isFlushed = false
            speakingPkg = null
            // This utterance's own: no sound of ours in the callback yet, and the
            // format it is started with is the keep-alive's until a piece says
            // otherwise.
            callbackDirect = false
            callbackCarriesAudio = false
            callbackRate = 16000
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
        // PlaybackSynthesisCallback has no getter for STOPPED; start() is the one
        // call that answers it without starting anything: once stopped it
        // returns errorCodeOnStop() before it makes an AudioTrack or queues an
        // item (read in AOSP main and android-7.0.0_r1). So it is asked here,
        // only after such a stop. Stopped: this utterance ends at once, unheard,
        // and the next one is not held behind it. Fresh: start() has started it
        // (one AudioTrack, on this rare path only) and done() at the end
        // finishes it, as for every utterance; it is spoken normally.
        if (stoppedBeforeStart) {
            val started = callback?.start(callbackRate, android.media.AudioFormat.ENCODING_PCM_16BIT, 1) ?: TextToSpeech.SUCCESS
            if (started != TextToSpeech.SUCCESS) {
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Interrupted before it began: not spoken" }
                synchronized(syncLock) { isStopped = true; isFlushed = true; syncLock.notifyAll() }
                return
            }
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "A late stop of the utterance before: this one is spoken" }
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
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Speak: " + trimmedText + " id: " + utteranceId }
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
                            iso3 == "cmn" || iso3 == "lzh" || iso3 == "gan" || iso3 == "hak" -> "zho"
                            iso3.isEmpty() -> latinFallback
                            else -> iso3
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
                val runLangMemo = if (EasyVoiceLogger.isLoggingEnabled()) null else RunLangMemo()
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
                        val chunkOutput = processDirect(spanChunk.text)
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
                            "Languge is not supported: " + firstLang + ", text: " + chunks[0].text)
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
                val runLangMemo = if (EasyVoiceLogger.isLoggingEnabled()) null else RunLangMemo()
                tellCoreReading(latinFallback, nonLatinFallback, "mix", requestedLang, detect = true, singleStops = quick)
                val joiner = ChunkJoiner(chunks)
                for (spanChunk in localeChunks) {
                    if (isFlushed) break
                    // the span's language as the list keys it: see the mix branch
                    val spanLang = if (spanChunk.lang.equals("unknown", ignoreCase = true)) "" else iso3OfCode(spanChunk.lang.lowercase())
                    if (spanLang.isNotEmpty() && hasEngineForLang(spanLang)) {
                        joiner.separate(TextChunk(spanChunk.text, spanLang))
                    } else {
                        val chunkOutput = processDirect(spanChunk.text)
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
                    val chunkOutput = processDirect(trimmedText)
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
                        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Cld2: " + rawDetected + " '" + spanChunk.text + "'" }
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
                            "Languge is not supported: " + chunks[0].lang + ", text: " + chunks[0].text)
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
                    EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Language is not supported: " + requestLang + ", text: " + chunks[0].text)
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
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "queued chunk taken back: " + queued.pair.second.text }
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
                         appVoice: LangStore.AppLangVoice? = null,
                         firstSound: java.util.concurrent.atomic.AtomicLong? = null): UtteranceProgressListener =
            object : UtteranceProgressListener() {
                init { mine?.handOver = { code, n -> handOver(code, n) } }
                override fun onStart(id: String) {
                    // The engine really spoke, so its episode is over and its
                    // one restore is handed back: an event that means exactly
                    // "it worked", instead of a "healthy for N seconds" clock.
                    // True whichever utterance it belongs to, so it is not gated.
                    try {
                        wrapper.restoreSpent = false
                        wrapper.restoreSpentSecond = false
                        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "onStart " + id }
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
                                    EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Language " + nextLang + " is not supported.\n Text: " + next.text)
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
                                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Language " + nextLang + " is not supported.\n Text: " + next.text)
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
                                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Language " + nextLang + " is not supported.\n Text: " + next.text)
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
                // THE ENGINE'S OWN TIME TO ITS FIRST SOUND, IN THE LOG (owner,
                // 2026-12-17: "next element ... previous element ... Thode Se deri
                // hoti hai ... language switching ya FIR voice switching ... usmein
                // bhi Thodi deri hai"). Our side is measured -- request to speak()
                // is a few tenths of a millisecond -- but no log could say how long
                // the ENGINE then took: onStart only means the engine called
                // start(). AOSP's PlaybackSynthesisCallback.audioAvailable hands
                // every buffer it plays to the client too (dispatchOnAudioAvailable,
                // a copy, for speak() as for synthesizeToFile), so the first one
                // arriving is the moment the engine's sound exists. One line per
                // chunk spoken with QUEUE_FLUSH, only while logging is on:
                // firstSound is null otherwise, and a chunk queued ahead has none
                // (its sound waits for the chunk in front, so the time would mean
                // nothing).
                override fun onAudioAvailable(id: String?, audio: ByteArray?) {
                    if (firstSound == null || id != expectedId) return
                    val at = firstSound.getAndSet(0L)
                    if (at == 0L) return
                    EasyVoiceLogger.debug(EasyVoiceLogger.TAG) {
                        "first sound from " + wrapper.rawPkg + ": " + (System.nanoTime() - at) / 100_000 / 10.0 + " ms after speak " + id }
                }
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
            val expectedId = "${utteranceId}_${myGeneration}_${chunkCounter}" + (if (retryCount > 0) "_r$retryCount" else "")
            val wrapper = inAppWrapper(voice.engine)
            val queued = AheadChunk(pair, wrapper, effectiveLang, savedCounter, savedLang, savedResult, savedApp)
            val listener = makeListener(wrapper, expectedId, queued, effectiveLang, nextApp)
            queued.listener = listener
            val request = PiperEngine.Request(voice.key, chunk.text,
                sysRate * (voiceParams[0] / 100.0f), sysPitch * (voiceParams[1] / 100.0f), requestVolume * (voiceParams[2] / 100.0f),
                inAppAttributes(isForceAccessibility, isStripAudioAttr), orderOf(myGeneration), expectedId, listener, voice.speaker,
                held = true)
            queued.piperRequest = request
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "speak 2: " + chunk.text }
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
            val index = engineIndex
            if (index < 0 || index >= enginePool.size) return
            val wrapper = enginePool[index]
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
            val expectedId = "${utteranceId}_${myGeneration}_${chunkCounter}" + (if (retryCount > 0) "_r$retryCount" else "")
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
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "speak 2: " + chunk.text }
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
                val ownId = "${utteranceId}_${myGeneration}_${chunkCounter}" + (if (retryCount > 0) "_r$retryCount" else "")
                val ownListener = makeListener(inAppWrapper(ownEngine), ownId, null, effectiveLang, chunkAppVoice)
                currentListener = ownListener
                if (isStopped || isFlushed) return
                if (first) {
                    EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Current engine: " + ownName }
                    EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { ownId }
                    EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "speak 1: " + chunkText }
                } else EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "speak 2: " + chunkText }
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
            if (engineIndex < 0 || engineIndex >= enginePool.size) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "mTTSIndex out of range.")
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
            val wrapper = enginePool[engineIndex]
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
            val expectedId = "${utteranceId}_${myGeneration}_${chunkCounter}" + (if (retryCount > 0) "_r$retryCount" else "")
            val firstSound = if (EasyVoiceLogger.loggingOn) java.util.concurrent.atomic.AtomicLong() else null
            val listener = makeListener(wrapper, expectedId, null, effectiveLang, chunkAppVoice, firstSound)
            currentListener = listener
            tts.setOnUtteranceProgressListener(listener)
            val params = buildParams(wrapper, finalVolume)
            if (isStopped || isFlushed) return
            wrapper.listenerSet = true
            if (isForceAccessibility && !wrapper.audioAttrSet) {
                try { tts.setAudioAttributes(accessibilitySpeech); wrapper.audioAttrSet = true } catch (ex: Exception) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, ex.toString()) }
            }
            if (first) {
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Current engine: " + pkg }
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { expectedId }
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "speak 1: " + chunkText }
            } else {
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "speak 2: " + chunkText }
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
                        firstSound?.set(System.nanoTime())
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
        try { for (index in 0 until enginePool.size) enginePool[index].release() } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "engine shutdown: " + ex.toString()) }
        try { PiperEngine.release(orderOf(-1)) } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Piper release: " + ex.toString()) }
        // A client still connecting is in no wrapper yet: its init has not
        // arrived. Its init callback, posted or not yet sent, is dropped with the
        // main handler's messages below, and nothing else would ever release it.
        try { for (client in pendingClients) try { client.shutdown() } catch (_: Throwable) {} } catch (_: Throwable) {}
        pendingClients.clear()
        try { unbindAllEngineKeepAlive() } catch (_: Throwable) {}
        try { if (packageReceiverRegistered) { packageReceiverRegistered = false; unregisterReceiver(packageReceiver) } } catch (_: Throwable) {}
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
        @JvmStatic fun recallWhenBound(ctx: android.content.Context, why: String) {
            try {
                val app = ctx.applicationContext
                val default = android.provider.Settings.Secure.getString(
                    app.contentResolver, android.provider.Settings.Secure.TTS_DEFAULT_SYNTH)
                if (default != app.packageName) return
                app.startService(android.content.Intent(app, EasyVoiceTtsService::class.java)
                    .setAction(ACTION_KEEP_STARTED).putExtra(EXTRA_RECALL, why))
            } catch (ex: Throwable) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "recallWhenBound: " + ex.toString())
            }
        }
        @JvmStatic fun restoreForegroundFromScreen(ctx: android.content.Context) {
            if (!showNotificationFlag) return
            val service = running?.get()
            if (service != null && service.isForegroundActive()) return
            applyForegroundSetting(ctx)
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
        @JvmStatic external fun processDirect(text: String): Array<String>
        // clsCLD2.b's fold, then the span detector, in one call.
        @JvmStatic external fun nativeFoldAndDetect(text: String, singleStops: Boolean): Array<String>
        @JvmStatic external fun setIsoMap(iso2: Array<String>, iso3: Array<String>)
        @JvmStatic external fun setLanguageHints(langs: Array<String>)
        @JvmStatic external fun setDetectSets(detectOkIso3: Array<String>, enabledLangs: Array<String>)
        // clsCLD2.d's windowed detect and, only when it answers unknown, the fold
        // and spans clsCLD2.f weighs up -- one crossing (owner, 2026-10-01).
        @JvmStatic external fun detectWindowOrSpans(text: String, latinFallback: String, nonLatinFallback: String,
            disableAdvancedDetection: Boolean, wantLog: Boolean, singleStops: Boolean): Array<String>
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
        @Volatile @JvmField var showNotificationFlag = false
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
        @Volatile @JvmField var disableAdvancedFlag = true
        @Volatile @JvmField var quickCharacterFlag = false
    }
}
