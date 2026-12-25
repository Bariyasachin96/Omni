package com.sachinbaria.easyvoice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.speech.tts.TextToSpeech
import java.util.Locale
import androidx.core.content.ContextCompat
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
object EngineFinder {
    data class EngineInfo(val pkg: String, val name: String) { override fun toString() = name }
    // NO PACKAGE NAME IS WRITTEN IN THIS APP (owner, 2026-09-24: "kisi bhi TTS ka
    // package name likhane ki jarurat nahin ... package name change hote rahte
    // hain ... pura system sahi uthao"). The table of forty engine packages that
    // sat here (AutoTTS's c3.v) is gone: an engine is named by Android's own
    // label for its TTS service, and a package that is not installed at all is
    // named from the package itself (friendlyName). "Which engine is ours" and
    // "which engine is the phone's built-in one" are asked of the system too --
    // see isSelfEngine and builtInEngine below.
    //
    // The application context, for the two questions above that need the
    // package manager from places that have no Context (LangStore.engineFor runs
    // on binder threads). The APPLICATION context only -- never an Activity or
    // the Service, which is what the 2026-09-10 appCtx leak held.
    @Volatile private var appContext: Context? = null
    // ASKED ONCE, NOT ON EVERY SCREEN (owner, 2026-10-01). Every screen's
    // onCreate, the service's onCreate and loadMode all came through here, and
    // each one re-asked the package manager three times for every engine AND
    // loaded every engine's label -- another app's resources, on the main
    // thread -- although nothing about the engines had changed. The answer can
    // only change when a package changes, and this object's own package
    // receiver refreshes it then for as long as the process lives (2026-11-19:
    // a scan no longer asks again), so attach asks only the first time in this
    // process.
    @Volatile private var builtInKnown = false
    // WAS THE QUESTION ANSWERABLE AT ALL (J-51, 2026-12-23). builtInEngine is empty
    // for two different reasons and only one of them is an answer: the query was
    // answered and this phone has no engine, or the package manager could not be
    // asked. A caller that is about to ACT on the empty field - LangStore.loadMode
    // changes the stored mode with it - has to be able to tell them apart.
    @JvmStatic fun builtInEngineKnown(): Boolean = builtInKnown
    @JvmStatic fun attach(ctx: Context) {
        if (appContext == null) appContext = ctx.applicationContext
        refreshBuiltInEngine()
        watchPackages()
    }
    // THE ENGINE'S OWN NAME, AS ANDROID GIVES IT (2026-09-24). The scan has always
    // names every engine with resolveInfo.loadLabel -- the label of the engine's
    // TTS service, the same name Android's own TTS settings list it under. So
    // the Voice setup screen named an engine one way and the Configuration list
    // another, and an engine newer than the table got a name built from its
    // package. This answers what Android answers: the last scan's label, else
    // the installed service's own label (cached; a label changes only with an
    // update), and for a package that is not installed at all -- an imported
    // configuration can name one -- a name built from the package itself.
    private val labelCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    // The last scan's label for a package: the FIRST voice of that package in
    // lastScanVoices, as `firstOrNull { it.pkg == pkg }` gave it -- but looked
    // up in a map built once per scan result, instead of walking every scanned
    // voice for every row of the Configuration list on every recomposition
    // (owner, 2026-10-01). A new scan result is a new list, which rebuilds it.
    @Volatile private var scanLabels: Pair<List<ScanVoice>, Map<String, String>>? = null
    private fun scanLabelOf(pkg: String): String? {
        val voices = lastScanVoices
        var cached = scanLabels
        if (cached == null || cached.first !== voices) {
            val map = HashMap<String, String>()
            for (voice in voices) if (!map.containsKey(voice.pkg)) map[voice.pkg] = voice.engineName
            cached = Pair(voices, map)
            scanLabels = cached
        }
        return cached.second[pkg]
    }
    @JvmStatic
    fun engineLabel(ctx: Context, pkg: String?): String {
        if (pkg.isNullOrEmpty()) return friendlyName(pkg)
        InAppVoices.engineName(pkg)?.let { return it }
        scanLabelOf(pkg)?.takeIf { it.isNotBlank() }?.let { return it }
        labelCache[pkg]?.let { return it }
        val label = installedEngines(ctx, pkg).firstOrNull()?.label?.takeIf { it.isNotBlank() }
        if (label != null) { labelCache[pkg] = label; return label }
        // NOT A NAME DERIVED FROM THE PACKAGE (J-55, 2026-12-24). friendlyName() turned
        // "com.foo.tts" into "Foo Tts" and the row drew it as the engine's own name, so a
        // reader heard a name the engine never called itself. The row now says the name is
        // unknown and names the package, which is the one fact here.
        return ctx.getString(R.string.engine_name_unknown, pkg)
    }
    // A PACKAGE THAT CHANGED IS ASKED AGAIN (2026-09-24). Both caches above and
    // below were kept for the life of the process: an engine updated to a new
    // label kept its old name, and a package removed and installed again signed
    // by someone else kept its old "is it ours" answer. The service's package
    // receiver calls this on every add, replace, change and removal.
    @JvmStatic fun forget(pkg: String) {
        labelCache.remove(pkg)
        selfCache.remove(pkg)
        clearUnavailable(pkg)
    }

    // ==========================================================================
    //  THE SYSTEM'S OWN LIST OF VOICE ENGINES, ASKED IN ONE PLACE (2026-09-24)
    //
    //  Five places used to ask the package manager "which apps are voice
    //  engines" each in its own way -- three queryIntentServices with different
    //  flags, and four copies of resolveService(...) != null. They are these two
    //  functions now, shaped after AOSP's own TtsEngines (the class behind
    //  TextToSpeech.getEngines(), which is PUBLIC API since API 14 -- this
    //  comment said @hide until 2026-12-23, and that wrong belief is why the
    //  empty-list floor below fell back to reading Settings.Secure instead of
    //  asking the framework): an engine is an app with a
    //  service for TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE; its name is
    //  that service's label; it is a system engine when its app is in the system
    //  image; and the intent filter's priority ranks it.
    //
    //  ONE query, WITHOUT MATCH_DEFAULT_ONLY (owner, 2026-11-20: "jo bhi item mili
    //  hai sabhi fix kar do"). THE WIDTH COMES FROM OMITTING MATCH_DEFAULT_ONLY, NOT
    //  FROM MATCH_ALL (audit, 2026-12-23): this comment used to credit MATCH_ALL, and
    //  for a SERVICE query that flag is a no-op - the text further down says as much,
    //  that it is read only for activities' browser candidates. MATCH_ALL is still
    //  passed because it costs nothing and says the intent of the call, but nothing
    //  here should be read as depending on it. It was the union of three AutoTTS's B0() makes -- MATCH_ALL,
    //  GET_META_DATA and no flags -- three binder calls to the package manager
    //  each time. Read in AOSP (android-7.0.0_r1, android-10.0.0_r1 and main)
    //  before dropping two: a service query is filtered by updateFlagsForResolve
    //  and the service resolver's isEnabledAndMatches / PackageUserState.isMatch,
    //  which read the direct-boot, system-only, disabled, uninstalled, any-user,
    //  known-packages and instant-app flags and nothing else -- MATCH_ALL is read
    //  only for activities' browser candidates, and GET_META_DATA only fills
    //  ServiceInfo.metaData, which nothing here reads. The three answered the same
    //  services in the same order, and the first pass gave every label, system
    //  flag and priority (the later two only repeated packages already seen).
    //  The order is the system's own resolution order (the scan walks engines in
    //  it, so it is NOT re-sorted here).
    //  The manifest's <queries> TTS_SERVICE intent makes every engine visible,
    //  in the background as well as the foreground (QUERY_ALL_PACKAGES went on
    //  2026-10-08: AOSP's AppsFilter matches that intent against each app's own
    //  manifest, so no engine needs the Play-restricted permission).
    // ==========================================================================
    data class EngineService(val pkg: String, val label: String, val system: Boolean, val priority: Int)
    @JvmStatic
    fun installedEngines(ctx: Context, onlyPkg: String? = null, withLabels: Boolean = true): List<EngineService> =
        queryEngines(ctx, onlyPkg, withLabels) ?: emptyList()
    // Null only when the package manager could not be asked at all (the query
    // threw), which callers that would otherwise MOVE a configuration read as
    // "unknown", never as "not installed".
    // withLabels = false leaves `label` empty: loadLabel opens the ENGINE's own
    // resources, which is the slow part of this question, and only callers
    // that show a name need it.
    private fun queryEngines(ctx: Context, onlyPkg: String?, withLabels: Boolean = true): List<EngineService>? {
        val out = ArrayList<EngineService>()
        val seen = HashSet<String>()
        var answered = false
        val pm = ctx.packageManager
        val intent = Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE)
        if (onlyPkg != null) intent.setPackage(onlyPkg)
        try {
            for (resolveInfo in pm.queryIntentServices(intent, android.content.pm.PackageManager.MATCH_ALL)) {
                val service = resolveInfo.serviceInfo ?: continue
                if (!seen.add(service.packageName)) continue
                val appFlags = service.applicationInfo?.flags ?: 0
                out.add(EngineService(
                    service.packageName,
                    if (!withLabels) "" else try { resolveInfo.loadLabel(pm).toString() } catch (_: Exception) { "" },
                    appFlags and (android.content.pm.ApplicationInfo.FLAG_SYSTEM or android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0,
                    resolveInfo.priority))
            }
            answered = true
        } catch (ex: Exception) {
            EasyVoiceLogger.errorWithStack(EasyVoiceLogger.TAG, "Error in service discovery", ex)
        }
        // SET BOTH WAYS (2026-12-23): the first version only ever set it to true, so one throw in a process made
        // every later decline line claim the query had thrown. A diagnostic that goes stale is how this
        // afternoon was spent.
        queryThrewLastTime = !answered
        return if (answered) out else null
    }
    // AN ENGINE THAT IS INSTALLED AND THAT THE PLATFORM WILL NOT CONNECT US TO (owner via main, 2026-12-23).
    // pkg -> the engine we were actually bound to. The scan sees the silent fallback (the 3-arg constructor
    // hands back a client on the platform's default engine when the engine asked for will not connect), and
    // the voice list says so on that engine's row, because a silent fallback the user never hears about is
    // the complaint itself. IN MEMORY ON PURPOSE: a fresh process rescans at start and rebuilds this, and a
    // stale mark is worse than no mark. Cleared by the next scan that reads the engine, and by a package
    // change (forget).
    // TWO REASONS, BECAUSE THEY ARE TWO DIFFERENT THINGS TO A USER (owner via main, 2026-12-23): an engine the
    // framework cannot see at all, and an engine that was asked for and handed back as another. The advice
    // differs - one is only the engine's own developer's to fix, the other can change on its own - so the mark
    // carries which one it is rather than a single sentence doing both jobs badly.
    // A DATA CLASS so a second scan that finds the same reason does not count as a change: the mark is
    // compared by value, and an unchanged one neither bumps the version nor logs again.
    data class Unavailable(val reason: String, val boundTo: String?)
    const val WHY_SYSTEM = "system"
    const val WHY_BOUND = "bound"
    // THE ENGINE THAT STOPPED ANSWERING (2026-12-24). WHY_BOUND's sentence says the
    // phone would not connect, and for a wedged engine that is false: the phone DID
    // connect and the engine then answered with nothing. The service marks it here so
    // the person hears why its voices cannot be used - this used to be a log line, and
    // when the logging went it was the only report the engine had.
    const val WHY_WEDGED = "wedged"
    private val unavailableEngines = java.util.concurrent.ConcurrentHashMap<String, Unavailable>()
    // THE MARK MOVES A COMPOSE STATE, NOT JUST A NUMBER, SO THE SCREEN CANNOT MISS IT (owner via main,
    // 2026-12-23). The voice list builds its row text once and only rebuilds it when the row list changes;
    // a scan that marks an engine while that screen is open leaves the rows exactly as they were, so a plain
    // counter read there would show the sentence only after the user left the screen and came back. A mark
    // that does not appear when the condition does is the same silent failure the sentence exists to fix,
    // which is why this is a state and not an AtomicInteger. A Compose state is written safely from the
    // scan's own thread and read by VoiceScreen inside composition, so the write invalidates the screen and
    // the row text is built again. This object carries it rather than the UI because the mark is set deep in
    // the scan, and a second copy of the truth in the UI layer is how the two drift apart.
    private val unavailableVersionState = androidx.compose.runtime.mutableIntStateOf(0)
    @JvmStatic fun unavailableEngine(pkg: String): Unavailable? = unavailableEngines[pkg]
    @JvmStatic fun unavailableVersion(): Int = unavailableVersionState.intValue
    private fun bumpUnavailableVersion() {
        unavailableVersionState.intValue = unavailableVersionState.intValue + 1
    }
    fun markUnavailable(pkg: String, why: Unavailable) {
        if (unavailableEngines.put(pkg, why) != why) {
            bumpUnavailableVersion()
            // THE NAME AS WELL AS THE PACKAGE (owner via main, 2026-12-23): a person reading logcat sees
            // "Speech Services by Google", not only com.google.android.tts. engineLabel reads the engine's
            // label out of its APK through PackageManager and never starts or binds its process, so this is
            // safe on the path where we have just decided not to bind it again.
            val name = appContext?.let { engineLabel(it, pkg) } ?: friendlyName(pkg)
            val said = if (why.reason == WHY_SYSTEM)
                "is installed and the framework does not list it as a voice engine -- its service has no" +
                    " android.intent.category.DEFAULT on its TTS intent filter, which is the category AOSP's" +
                    " TtsEngines requires, so TextToSpeech cannot see it and asking for it falls through to" +
                    " the default engine with no error"
            else
                "is installed and the platform will not connect to it -- it bound us to " + why.boundTo +
                    " instead"
            EasyVoiceLogger.error(EasyVoiceLogger.TAG,
                "Scan: " + name + " (" + pkg + ") " + said + ", so this engine's voices are marked unusable" +
                    " in the voice list")
        }
    }
    // WHAT THE FRAMEWORK ITSELF CAN SEE (owner via main, 2026-12-23). AOSP's TtsEngines.getEngineInfo - the
    // call behind TextToSpeech's isEngineInstalled - asks with MATCH_DEFAULT_ONLY, so a service whose TTS
    // intent filter has no android.intent.category.DEFAULT is invisible to TextToSpeech while this app's own
    // MATCH_ALL query still finds it. The app keeps listing such an engine, because hiding something the user
    // can see in their system settings makes the app silently disagree with the platform; it says instead why
    // the engine cannot speak. Null means the question could not be asked, and nothing is marked from that.
    private fun frameworkVisible(ctx: Context): Set<String>? {
        return try {
            val intent = Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE)
            val out = HashSet<String>()
            for (info in ctx.packageManager.queryIntentServices(
                intent, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)) {
                info.serviceInfo?.packageName?.let { out.add(it) }
            }
            out
        } catch (ex: Exception) {
            EasyVoiceLogger.errorWithStack(EasyVoiceLogger.TAG,
                "Scan: could not ask the framework which engines it can see", ex)
            null
        }
    }
    private fun clearUnavailable(pkg: String) {
        if (unavailableEngines.remove(pkg) != null) bumpUnavailableVersion()
    }
    // THE FRAMEWORK'S OWN ANSWERS, PUBLIC SINCE API 14 (owner via main, 2026-12-23).
    // getEngines() and getDefaultEngine() are INSTANCE methods of TextToSpeech, not statics: asking them as
    // TextToSpeech.getEngines() does not compile, and that is why these go through one instance. The instance
    // is constructed with OUR OWN package, so the connection its constructor opens is to us and no other
    // engine's process is started; both calls read TtsEngines on the context and do not wait for that
    // connection. Neither binds or wakes another app the way getVoices/synthesize can, which is why they may
    // run where the scan runs. getEngines() is filtered by package visibility under our uid, so it can only
    // ever be a SUBSET of installedEngines(): never present it as more.
    class FrameworkEngines(val defaultEngine: String?, val names: List<String>)
    private fun frameworkEngines(ctx: Context): FrameworkEngines {
        var tts: android.speech.tts.TextToSpeech? = null
        return try {
            tts = android.speech.tts.TextToSpeech(ctx.applicationContext, { }, BuildConfig.APPLICATION_ID)
            FrameworkEngines(tts.defaultEngine, tts.engines?.mapNotNull { it.name } ?: emptyList())
        } catch (ex: Throwable) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Scan: the framework's engines could not be asked: " + ex)
            FrameworkEngines(null, emptyList())
        } finally {
            try { tts?.shutdown() } catch (_: Throwable) { }
        }
    }
    // Did OUR OWN query throw? queryEngines answers null only when it did, and a scan
    // that found nothing because the question could not be asked is a different finding
    // from one that asked and got an empty answer. Kept for the floor's own log line.
    @Volatile private var queryThrewLastTime = false
    // Is this package a voice engine the system can bind right now? False for an
    // app that is uninstalled, turned off, or no longer has a TTS service.
    // `whenUnknown` is the answer if the package manager could not be asked.
    @JvmStatic fun isTtsEngine(ctx: Context, pkg: String, whenUnknown: Boolean = false): Boolean {
        if (pkg.isEmpty()) return false
        val found = queryEngines(ctx, pkg, withLabels = false) ?: return whenUnknown
        return found.isNotEmpty()
    }

    // EVERY CALL INTO ANOTHER ENGINE THAT CAN BLOCK RUNS HERE, NOT ON THE MAIN
    // THREAD (2026-09-24). TextToSpeech.getVoices, isLanguageAvailable,
    // setLanguage and synthesizeToFile are binder calls into the engine's own
    // process and wait for its answer; an engine that is wedged answers never.
    // On the main thread that froze the screen -- and the 30 s timeout that is
    // meant to give up on such an engine runs on that same thread, so it could
    // not fire: "Easy Voice isn't responding". shutdown() takes the same lock
    // those calls hold (TextToSpeech.mStartLock), so it goes here too.
    // kotlinx.coroutines' IO dispatcher (owner, 2026-10-07: the library's pool,
    // not one of ours): it is made for blocking calls and grows a thread per
    // waiting call, so an engine that never answers keeps only its own thread
    // and every other engine is still read -- what the hand-made cached pool did.
    //
    // ITS OWN ELASTIC VIEW, NOT Dispatchers.IO ITSELF (2026-10-08). Plain IO is
    // capped at 64 threads SHARED by everything on it -- and DataStore runs its
    // file work on Dispatchers.IO too. Engines that never answer would hold IO
    // threads and could starve the settings read the TTS service waits for. The
    // library's own rule for this ("Elasticity for limited parallelism": a view
    // from Dispatchers.IO.limitedParallelism is NOT counted against IO's 64) is
    // the answer; a parallelism at or above the scheduler's maximum returns the
    // unlimited IO scheduler itself under the given name (read in kotlinx-
    // coroutines 1.11.0's Dispatcher.kt, UnlimitedIoScheduler.limitedParallelism).
    @JvmStatic val engineCalls: java.util.concurrent.Executor =
        kotlinx.coroutines.Dispatchers.IO.limitedParallelism(Int.MAX_VALUE, "EasyVoiceEngineCall").asExecutor()
    @JvmStatic fun shutdownLater(client: TextToSpeech?) {
        if (client == null) return
        try { engineCalls.execute { try { client.shutdown() } catch (_: Exception) {} } }
        catch (_: Exception) { try { client.shutdown() } catch (_: Exception) {} }
    }
    // A name for an engine with no label of its own, from its package: each part
    // capitalised, joined by spaces, a leading com/org/net/io/ru/jp left out.
    // Kotlin's own joinToString and replaceFirstChar (2026-12-16; was a
    // StringBuilder loop of ours -- the same names for 1,000,000 inputs).
    fun friendlyName(pkg: String?): String {
        if (pkg.isNullOrEmpty()) return "Unknown"
        val parts = pkg.split(".")
        val start = if (parts.size > 1 && parts[0].lowercase(Locale.getDefault()) in setOf("com", "org", "net", "io", "ru", "jp")) 1 else 0
        return parts.drop(start).filter { it.isNotEmpty() }.joinToString(" ") { it.replaceFirstChar(Char::uppercaseChar) }.trim()
    }
    // THE SCAN'S STATE IS PER SCAN, NOT SHARED (owner, 2026-09-09: "double
    // triple baar jab bhi application open karte hain to 2 3 4 5 6 7"): its
    // index, failed lists, dedupe map and clients are runScan's own locals. Two
    // scans used to run at once over shared fields, and then superseded each
    // other by a generation number; since 2026-11-19 only one ever runs
    // (scanIfOwed), so there is nothing left to supersede it.
    // A scan is walking the engines, or has read them and its result waits to be
    // applied (see runScan's finalize). No scan starts while one is: scanIfOwed
    // is asked again when it ends. Set when a scan starts, cleared when its
    // result is applied.
    @Volatile @JvmStatic var scanRunning = false
        private set
    // The engines the running scan has NOT started reading yet. A package event
    // for one of them needs no second scan: this one will read it as it is now.
    private val scanPending: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    @JvmStatic fun runningScanWillRead(pkg: String): Boolean = scanRunning && scanPending.contains(pkg)
    // WHAT A SCAN STILL OWES (owner, 2026-10-01: "scanning ... background aur
    // foreground mein ... chhote mote gap"). Every change that needs the engines
    // read again -- the process starting, a TTS engine installed, updated or
    // removed -- takes the next number here; a scan covers every change numbered
    // up to the value it saw when it started. So a scan is owed exactly while
    // changeSeq > coveredSeq, whoever's scan it is (the main screen's or the
    // service's). It starts at 1 with nothing covered: the process starting is
    // the first change, and the first scan to finish in it covers that.
    @JvmStatic val changeSeq = java.util.concurrent.atomic.AtomicLong(1)
    @Volatile @JvmStatic var coveredSeq = 0L
        private set
    @JvmStatic fun scanOwed(): Boolean = changeSeq.get() > coveredSeq

    // ==========================================================================
    //  ONE SCAN, IN THE BACKGROUND, ITS RESULT KEPT IN MEMORY (owner, 2026-11-19:
    //  "jitni bhi double double scanning Jagah Jagah per ho rahi na vah Sab Hata
    //  Dena sirf ek hi Jagah per scanning honi chahie vah bhi Ram Ke Andar")
    //
    //  WHAT WAS DOUBLE. The main screen started a scan of its own in EVERY
    //  onCreate -- a rotation and a return to the app included -- although this
    //  process already held a finished scan and nothing had changed; when the
    //  service's background scan was still walking, the screen's scan superseded
    //  it, so the engines were read twice and the first walk's work was thrown
    //  away; and the service put its own scans off while the app was open,
    //  because the screen scanned anyway.
    //
    //  NOW there is one scan (runScan) and one way into it (scanIfOwed), and no
    //  screen starts one:
    //    * a scan runs only when a change no finished scan has covered is owed:
    //      the process starting, a TTS engine installed, updated, turned on or
    //      off, or removed (this object's own package receiver, below), Easy
    //      Voice being chosen in the system's TTS settings (the service), and the
    //      app coming back from an engine's voice data screen or the system's TTS
    //      settings (rescanWhenBack), where voices are installed;
    //    * never over a running one (it is asked again when that one ends), and
    //      never while the service's startup walk is still building every
    //      engine's client (the walk's end asks again, and the scan then reads
    //      those clients instead of binding every engine a second time);
    //    * the result lives in memory -- lastScanVoices, lastScanEngines and
    //      scanState, which the screens read -- so opening the app shows it at
    //      once and reads nothing. Only a process with no finished scan at all
    //      shows the scanning page, and that page waits for this same scan.
    //
    //  THE PACKAGE RECEIVER LIVES AS LONG AS THE MEMORY IT GUARDS. It was the
    //  service's alone, so an engine changed while the app was open without the
    //  service (Easy Voice not the screen reader's engine), or after the service
    //  had stopped, reached nobody -- the screen's scan on every open hid that.
    //  Registered once per process here, with the application context, it
    //  numbers every engine change for as long as this process and the result in
    //  its memory live; a new process starts with the process-start change owed.
    // ==========================================================================
    /** What the screens show of the scan: how many results this process has applied, and the running scan's line. */
    data class ScanState(val applied: Int = 0, val progress: String = "")
    private val scanFlow = MutableStateFlow(ScanState())
    @JvmStatic val scanState: StateFlow<ScanState> = scanFlow.asStateFlow()

    // The one way into the scan. On the main thread, where every caller already
    // is (the service's events, the receiver, the main screen's lifecycle); a
    // call from elsewhere is handed there.
    @JvmStatic fun scanIfOwed(ctx: Context, why: String) {
        if (!android.os.Looper.getMainLooper().isCurrentThread) {
            globalTimeoutHandler.post { scanIfOwed(ctx, why) }
            return
        }
        attach(ctx)
        watchAppScreens()
        if (!scanOwed()) return
        if (scanRunning) {
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Scan (" + why + "): one is running -- asked again when it ends" }
            return
        }
        if (EasyVoiceTtsService.startupWalkPending()) {
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Scan (" + why + "): the service is still starting its engines -- asked again when it is done" }
            return
        }
        EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Scan: " + why)
        runScan(ctx.applicationContext)
    }

    // A TTS engine's package changed (main thread: a receiver runs there). One
    // the running scan will read anyway -- it has not reached that engine yet, or
    // the package is gone and applying the result drops it -- owes nothing; any
    // other is numbered, and the next scan covers it.
    @JvmStatic fun engineChanged(ctx: Context, pkg: String, why: String) {
        // KNOWN GONE, not "not installed": a package manager that could not answer is not
        // evidence the running scan covers this change, and reading it as covered would
        // swallow an update silently (2026-12-24).
        if (scanRunning && (runningScanWillRead(pkg) || isKnownAbsent(ctx, pkg))) {
            return
        }
        changeSeq.incrementAndGet()
        scanIfOwed(ctx, why)
    }
    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            try {
                // THE ENGINE'S VOICES CHANGED: its own broadcast, with no package name in
                // it. The service's half (every client's answer may have changed) is the
                // same hand-over as below.
                if (intent?.action == android.speech.tts.TextToSpeech.Engine.ACTION_TTS_DATA_INSTALLED) {
                    EasyVoiceTtsService.voiceDataInstalledFromSystem()
                    return
                }
                val changed = intent?.data?.schemeSpecificPart ?: return
                // Any app at all: the phone's app list and that app's name, which
                // the App configuration screens keep in memory, are read again.
                AppNames.forget(changed)
                val ctx = appContext ?: return
                // Its name and whether it is ours are asked again, not remembered.
                forget(changed)
                // An engine installed, updated or turned on can change which one
                // is the phone's built-in engine; ask again.
                refreshBuiltInEngine(force = true)
                // The halves of an update (REMOVED and ADDED while replacing) are
                // skipped; REPLACED follows them. A removed package is known only
                // by our own lists, since the system no longer resolves it.
                val replacing = intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
                val isEngine = !isSelfEngine(changed) && when (intent.action) {
                    Intent.ACTION_PACKAGE_REMOVED -> !replacing &&
                        (changed in lastScanEngines || EasyVoiceTtsService.engineList.contains(changed))
                    Intent.ACTION_PACKAGE_ADDED -> !replacing && isTtsEngine(ctx, changed)
                    else -> isTtsEngine(ctx, changed)
                }
                // THE SERVICE'S HALF OF THE SAME BROADCAST (the restore it gives back),
                // through the running instance. It used to be a second receiver
                // registered for these same four actions.
                EasyVoiceTtsService.enginePackageEvent(intent)
                if (isEngine) engineChanged(ctx, changed, "package " + changed + ": " + intent.action?.substringAfterLast('_')?.lowercase())
            } catch (ex: Throwable) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "package receiver: " + ex.toString())
            }
        }
    }
    @Volatile private var packagesWatched = false
    private fun watchPackages() {
        if (packagesWatched) return
        val ctx = appContext ?: return
        synchronized(this) {
            if (packagesWatched) return
            try {
                val filter = IntentFilter()
                filter.addAction(Intent.ACTION_PACKAGE_ADDED)
                filter.addAction(Intent.ACTION_PACKAGE_REPLACED)
                filter.addAction(Intent.ACTION_PACKAGE_CHANGED)
                filter.addAction(Intent.ACTION_PACKAGE_REMOVED)
                filter.addDataScheme("package")
                ContextCompat.registerReceiver(ctx, packageReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
                // THE VOICE-DATA BROADCAST CARRIES NO DATA, and a filter with a data scheme
                // matches only intents that have one, so it gets its own filter on the SAME
                // receiver rather than a second receiver.
                ContextCompat.registerReceiver(ctx, packageReceiver,
                    IntentFilter(android.speech.tts.TextToSpeech.Engine.ACTION_TTS_DATA_INSTALLED),
                    ContextCompat.RECEIVER_NOT_EXPORTED)
                packagesWatched = true
            } catch (ex: Throwable) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "watching packages failed: " + ex.toString())
            }
        }
    }

    // WHEN A RESULT MAY BE APPLIED. Applying rebuilds the language list, and a
    // screen opened from the main screen (Languages, Voice setup, Mode settings,
    // an app's configuration) holds entries of the list it opened with: replaced
    // under it, its changes would land on entries nothing reads any more. So a
    // result is applied at once only while the main screen is the one in front,
    // or while none of the app's screens shows; otherwise it waits for the main
    // screen to come back or for the app to close -- events, not a delay.
    @Volatile private var mainScreenInFront = false
    private var heldApply: (() -> Unit)? = null
    private fun appOnScreen(): Boolean = try {
        ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    } catch (_: Throwable) { false }
    private fun mayApplyNow(): Boolean = mainScreenInFront || !appOnScreen()
    // The walk is over: its result is applied now, or held until it may be.
    private fun applyOrHold(apply: () -> Unit) {
        if (mayApplyNow()) apply()
        else {
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Scan read the engines; its result is applied when the main screen is in front or the app closes" }
            heldApply = apply
        }
    }
    // A result was applied (scanRunning cleared, its changes covered, the lists
    // rebuilt and saved). The running service adds any engine it found that its
    // pool does not have yet; the result is in memory, so the screens that show
    // it hear about it; and a change that arrived during the scan is scanned now.
    private fun resultApplied(ctx: Context, languages: Int) {
        EasyVoiceTtsService.scanFinished()
        scanFlow.update { ScanState(applied = it.applied + 1) }
        // AT INFO, NOT DEBUG, BECAUSE THIS IS THE ONE LINE A READER OF LOGCAT NEEDS (owner via main,
        // 2026-12-23). A debug line reaches only the app's own log file, so neither the owner reading
        // `adb logcat` nor the engine-scenarios harness could see that a scan had finished and saved; the
        // harness was left comparing the saved file with what it held before, which calls a correct scan
        // "not written" whenever its answer is the same as the last one. One line per scan is the cost.
        EasyVoiceLogger.info(EasyVoiceLogger.TAG, "Scan finished: " + languages + " languages")
        scanIfOwed(ctx, "a change arrived during the last scan")
    }
    private fun applyHeld() {
        val apply = heldApply
        heldApply = null
        if (apply != null) try { apply() } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "applying the scan: " + ex.toString()) }
        if (inAppOwed) applyInAppVoices()
    }
    // THE DOWNLOADED PIPER VOICES JOIN THE VOICE ROWS (owner,
    // 2026-11-25). A download or a delete changes them; they are put into the
    // last scan's rows the way a scan's result is applied -- now while the main
    // screen is in front or no screen of ours shows, else when it is back or the
    // app closes (applyHeld) -- so a screen holding entries of the language list
    // is never rebuilt under. Every scan result and the saved scan bring them too.
    @Volatile private var inAppOwed = false
    @JvmStatic fun inAppVoicesChanged(ctx: Context) {
        if (appContext == null) appContext = ctx.applicationContext
        globalTimeoutHandler.post {
            inAppOwed = true
            if (mayApplyNow()) applyInAppVoices()
        }
    }
    private fun applyInAppVoices() {
        inAppOwed = false
        val ctx = appContext ?: return
        // No scan applied in this process yet: the scan (or the saved one) brings
        // them, and nothing may be written over the stored lists before it.
        if (scanFlow.value.applied == 0) return
        try {
            lastScanVoices = lastScanVoices.filter { !InAppVoices.isInApp(it.pkg) } + InAppVoices.rows(ctx)
            LangStore.ensureList(ctx, EasyVoiceTtsService.modeInt)
            LangStore.persistAll(ctx)
            scanFlow.update { it.copy(applied = it.applied + 1) }
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "In-app voices applied to the voice rows" }
        } catch (ex: Throwable) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "applying the in-app voices: " + ex.toString())
        }
    }
    private val appScreens = object : DefaultLifecycleObserver {
        override fun onStop(owner: LifecycleOwner) { applyHeld() }
    }
    @Volatile private var appScreensWatched = false
    private fun watchAppScreens() {
        if (appScreensWatched) return
        try {
            ProcessLifecycleOwner.get().lifecycle.addObserver(appScreens)
            appScreensWatched = true
        } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "watching the app's screens failed: " + ex.toString()) }
    }
    // An engine's voice data screen and the system's TTS settings are where
    // voices are installed, so coming back from either is a change the next scan
    // must see (no package event says so: voice data lives inside the engine).
    @Volatile private var rescanOnReturn = false
    @JvmStatic fun rescanWhenBack() { rescanOnReturn = true }
    // A CHANGE THE PLATFORM ANNOUNCES WITH NO PACKAGE EVENT: voice data installed
    // inside an engine that was already there. One event, one way in -- the change
    // is numbered here and the scan that runs covers it, now or when the startup
    // walk ends. The service used to also set rescanOnReturn for the same event, so
    // a scan that was already owed ran once for the ask and again on the return.
    @JvmStatic fun voiceDataChanged(ctx: Context, why: String) {
        changeSeq.incrementAndGet()
        scanIfOwed(ctx, why)
    }
    // THE MAIN SCREEN'S LIFECYCLE (it adds this observer in onCreate). In front:
    // a return from installing voices is counted, a held result is applied, and
    // an owed scan starts (a process with no scan in memory at all -- the
    // scanning page is showing -- or that return). Nothing is owed on an
    // ordinary open, so it reads nothing.
    @JvmStatic val mainScreen: DefaultLifecycleObserver = object : DefaultLifecycleObserver {
        override fun onResume(owner: LifecycleOwner) {
            mainScreenInFront = true
            val back = rescanOnReturn
            if (back) { rescanOnReturn = false; changeSeq.incrementAndGet() }
            // Applying asks for the next scan itself when one is owed, so a scan
            // started there already covers the return counted above.
            applyHeld()
            val ctx = appContext ?: (owner as? Context)?.applicationContext
            // THE APP IS ON SCREEN: start the service here, where the platform counts it as a while-in-use
            // start (see startFromVisibleMoment). This is the ONLY start a resume makes while the notification
            // switch is OFF; with it ON the screen's own entry point (EvActivity.onResume -> screenInFront)
            // makes that start, and doing it here too is what made a cold open start the service twice.
            if (ctx != null && !EasyVoiceTtsService.showNotificationFlag) try { EasyVoiceTtsService.startFromVisibleMoment(ctx) } catch (_: Throwable) {}
            if (ctx != null) scanIfOwed(ctx, when {
                back -> "the app came back from installing voices"
                scanFlow.value.applied == 0 -> "the app is open and no scan has finished in this process"
                else -> "the app is open and a change is still owed"
            })
        }
        override fun onPause(owner: LifecycleOwner) { mainScreenInFront = false }
    }
    // OURS, ASKED OF THE SYSTEM: our own package, or any package signed with our
    // own certificate -- an older install of this app under its previous package
    // name is one, and a package-name fragment could never say so reliably.
    // PackageManager.checkSignatures compares the signing certificates; the
    // answer is cached per package, since a certificate changes only with a
    // reinstall.
    private val selfCache = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    @JvmStatic fun isSelfEngine(pkg: String): Boolean {
        if (pkg == BuildConfig.APPLICATION_ID) return true
        if (pkg.isEmpty()) return false
        selfCache[pkg]?.let { return it }
        val ctx = appContext ?: return false
        val same = try {
            ctx.packageManager.checkSignatures(BuildConfig.APPLICATION_ID, pkg) == android.content.pm.PackageManager.SIGNATURE_MATCH
        } catch (_: Exception) { false }
        selfCache[pkg] = same
        return same
    }
    // THE ENGINE "GOOGLE TTS" MODE READS WITH (owner, 2026-12-02: "Samsung ka
    // phone hoga to Samsung ka TTS dhundhega ... Google ko to Leta hi Nahin Hai
    // ... Google ka TTS to aana hi chahie Har halat mein"): GOOGLE'S OWN TTS
    // whenever it is installed -- the voice engine whose package is in Google's
    // namespace (GOOGLE_NAMESPACE: a vendor's prefix, not one package name, so a
    // renamed Google engine is still found), engines in the system image first,
    // then by the intent filter's priority. Until 2026-12-02 the answer was only
    // what AOSP ranks first -- TtsEngines.getEngines() sorts installed engines
    // with EngineInfoComparator: engines in the SYSTEM IMAGE first, then by
    // priority -- and on a phone whose maker's engine ranks above Google's
    // (Samsung's, Xiaomi's) Google mode, its language list, its voice rows and
    // its restores all named the maker's engine. That ranking is now only the
    // answer on a phone without Google's TTS. Ours is never it. Empty when the
    // phone has neither, which is where "Google installed" used to be false.
    // Asked on the first attach and on a package change.
    private const val GOOGLE_NAMESPACE = "com.google."

    // AN ENGINE THAT ANSWERED BEFORE ITS VOICES WERE LOADED IS NOT A FAILURE
    // (J-22, 2026-12-23). It used to be retried the same way an ERROR was - with a
    // fresh bind - which starts the same race again and, when it lost twice, left
    // the engine out of the list the scan persists. It is asked again on the
    // client it already answered on, eight times at a quarter second: two seconds
    // is far past any real engine's voice load, and the per-engine bound still
    // covers an engine that never answers at all.
    @Volatile @JvmStatic var builtInEngine: String = ""
        private set
    // WHICH ENGINE GOOGLE MODE READS WITH: GOOGLE'S OWN, OR NONE (2026-12-23).
    //
    // One rule in one place, so a harness can drive it. It used to end
    // `?: ranked.firstOrNull { it.system }`, so a phone with no Google engine had
    // mode 3 speaking with the maker's engine while the screen said "it only uses
    // Google's voices" - a lie the field told, not a behaviour anyone chose (owner,
    // 2026-12-23: every phone has Google TTS, so fetch it properly and run with it;
    // nothing special is built for its absence). An empty answer is not a fallback:
    // the speaking path already treats an empty built-in engine as "no forced
    // engine" and speaks with the engine the language loaded (EasyVoiceTtsService,
    // the forced-load branch), which is the behaviour the J-51 fix depends on.
    @JvmStatic fun pickBuiltIn(engines: List<EngineService>): String {
        return engines.filter { !isSelfEngine(it.pkg) }
            .sortedWith(compareByDescending<EngineService> { it.system }.thenByDescending { it.priority })
            .firstOrNull { it.pkg.startsWith(GOOGLE_NAMESPACE) }?.pkg ?: ""
    }

    // ONE ENTRY, ONE CONDITION. Every caller used to carry its own test for when
    // the answer may be asked again -- attach asked only while it was unknown, the
    // package receiver asked every time -- so the rule lived in two places. It lives
    // here now: asked when it is not known yet, or when the caller says the reason it
    // may have changed (a package was installed, replaced or removed).
    @JvmStatic fun refreshBuiltInEngine(force: Boolean = false) {
        if (builtInKnown && !force) return
        val ctx = appContext ?: return
        try {
            // null = the package manager could not be asked at all: the answer
            // stays what it was, and the next attach asks again -- which is how a
            // first failure heals without the user opening a screen: the service's
            // own onCreate calls attach(), and attach() asks again while this is
            // false.
            // WITHOUT LABELS, AND THAT IS WHY THIS IS NOT THE SCAN'S QUERY (2026-12-24, asked and
            // answered). The scan asks the same question with labels (getEngines ->
            // installedEngines), so a process start asks the package manager twice. The two
            // cannot share one answer: a label is another app's resource, loaded on the thread
            // that asks, and this runs on the main thread at process start (attach, from a
            // screen's onCreate or the service's). Taking the labelled answer here would move
            // every engine's label load onto that thread; taking this one there would lose the
            // names the language list shows. Two queries, one on the main thread and cheap,
            // one on the scan's thread with the labels it needs.
            val engines = queryEngines(ctx, null, withLabels = false) ?: return
            builtInEngine = pickBuiltIn(engines)
            builtInKnown = true
        } catch (ex: Exception) {
            // The answer stays what it was and the next attach asks again; this
            // line is the only trace of a query that failed, and without it a
            // phone whose package manager refused looked exactly like a phone
            // with no Google engine.
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "built-in engine: the package manager could not be asked: " + ex.toString())
        }
    }

    // THE 3-ARG TextToSpeech CONSTRUCTOR SILENTLY FALLS BACK TO ANOTHER ENGINE,
    // AND ON THIS APP'S OWN PHONE THAT OTHER ENGINE IS US. Read out of AOSP
    // rather than recalled -- TextToSpeech.java:761 is
    //
    //     public TextToSpeech(Context context, OnInitListener listener, String engine) {
    //         this(context, listener, engine, null, true);   // useFallback = TRUE
    //     }
    //
    // and initTts() then reads, verbatim: step 1 tries the requested engine, and
    // if it "is not installed" OR connectToEngine fails, `mUseFallback` being true
    // means it FALLS THROUGH; step 2 is `connectToEngine(getDefaultEngine())`,
    // which sets `mCurrentEngine = defaultEngine` and returns SUCCESS. AOSP's own
    // comment sits three lines below it: "NOTE: The API currently does not allow
    // the caller to query whether they are actually connected to any engine."
    //
    // Easy Voice IS the default engine on any phone where it is doing its job, so
    // an engine that cannot bind for a moment -- mid-update, or frozen by an OEM
    // battery manager -- hands back SUCCESS and a client bound to EASY VOICE while
    // the caller still believes it holds that engine. Driving such a client calls
    // straight back into our own service.
    //
    // There is no public getter for it, so `mCurrentEngine` is read reflectively.
    // This is the app's ONE reflection, it is a READ and never a write, and it is
    // wrapped: a non-SDK block throws NoSuchFieldException, which is an Exception,
    // so it degrades to "assume we got the engine we asked for" -- exactly what
    // every caller did before this function existed.
    //
    // IT IS NOT BLOCKED TODAY, and that was read rather than assumed: the field is
    // `@UnsupportedAppUsage private volatile String mCurrentEngine` with NO
    // maxTargetSdk, which is the "unsupported" list -- readable by an app at any
    // targetSdk, with a logcat warning. Only a future platform moving it to
    // "blocked" would make this answer expectedPkg.
    //
    // THE Field IS LOOKED UP ONCE (2026-09-23). The speak site now calls this for
    // EVERY chunk (see speakChunk), so the lookup and setAccessible are paid once
    // per process and a chunk costs one Field.get. It also means a platform that
    // does block it logs the stack trace ONCE, not once per chunk into the file
    // the owner shares.
    //
    // lint's DiscouragedPrivateApi is suppressed on that statement for the
    // reason above: the platform offers no public way to ask which engine a
    // client is bound to (AOSP's own comment says so), the read is guarded, and
    // a blocked field degrades to the caller's own answer.
    // THE NAMED "WE CANNOT TELL" STATE (owner via main, 2026-12-23). boundEngineOf answers the expected
    // package when the platform will not say which engine a client is on. That is right for the SERVICE --
    // refusing to speak because a private field became unreadable is worse, and the service has a
    // reflection-free backstop of its own -- but it is wrong for the SCAN, which is the thing that decides
    // whether an engine can be listed. A check that fails open on the exact thing it exists to detect is
    // worse than no check, so the scan asks this instead and treats null as its own answer.
    // THE REFLECTION IS GONE (2026-12-24, the owner's instruction: "remove all the old ways, use only the official
    // ones"). This read TextToSpeech.mCurrentEngine through a private field, the one hidden-API access on the engine
    // path. The platform offers no public way to ask which engine a client is bound to, so there is no official
    // replacement and the capability goes with it: THE SCAN CAN NO LONGER DETECT A SILENT FALLBACK - a client the
    // platform quietly bound to the default engine instead of the one we asked for now looks like the engine we
    // asked for. What is left is the named state below, said once per process, so a reader of the log knows the
    // question was asked and could not be answered rather than inferring it from silence. Do not re-add the field
    // thinking it was dropped by accident: it was removed, and this paragraph is the record.
    fun boundEngineOrNull(client: TextToSpeech?): String? {
        if (client == null) return null
        saidCannotTell()
        return null
    }
    @Volatile private var cannotTellSaid = false
    private fun saidCannotTell() {
        if (cannotTellSaid) return
        cannotTellSaid = true
        EasyVoiceLogger.error(EasyVoiceLogger.TAG,
            "Scan: the platform offers no public way to say which engine a client is bound to (the private field" +
                " that answered this was removed on the owner's instruction, 2026-12-24), so a silent fallback to" +
                " another engine CANNOT be detected by the scan. Said once per process.")
    }
    // The SERVICE's answer: the engine it is on, or the one it asked for when the platform will not say.
    // Refusing to speak is worse than speaking on a client whose engine we cannot name, and the service has a
    // reflection-free backstop for the fallback itself. The scan uses boundEngineOrNull above, which does not
    // fail open.
    fun boundEngineOf(client: TextToSpeech?, expectedPkg: String): String =
        boundEngineOrNull(client) ?: expectedPkg
    // `seen` is the caller's, so two overlapping scans cannot clear each
    // other's half-built set. It used to be an object-level HashMap that this
    // function cleared on entry, and nothing outside EngineFinder ever read it.
    private fun getEngines(ctx: Context, seen: HashMap<String, EngineInfo>): List<EngineInfo> {
        val list = mutableListOf<EngineInfo>()
        // THE ONE LABELLED QUERY (2026-12-24). refreshBuiltInEngine asks the same question
        // without labels at process start, on the main thread, and the two are kept apart on
        // purpose -- see the note there. This one runs on the scan's own thread, which is what
        // makes the label loads affordable.
        for (engine in installedEngines(ctx)) {
            if (seen.containsKey(engine.pkg)) continue
            if (isSelfEngine(engine.pkg)) {
                // THE FACT THAT WOULD HAVE ANSWERED THIS IN ONE MINUTE (owner via main, 2026-12-23):
                // an engine the platform lists and that is signed with THIS APP'S KEY is dropped here as
                // ourselves, by design. Silent for our own application id, which the platform lists on
                // every phone that has this app installed and which is not news.
                if (engine.pkg != BuildConfig.APPLICATION_ID) {
                    EasyVoiceLogger.error(EasyVoiceLogger.TAG,
                        "Scan: " + engine.pkg + " is a TTS engine the platform lists and it is signed with" +
                            " this app's key, so it is US -- dropped as ourselves, not as a broken engine")
                }
                continue
            }
            val info = EngineInfo(engine.pkg, engine.label)
            seen[engine.pkg] = info
            list.add(info)
        }
        return list
    }
    // `notFound` marks a voice that is only here because a language is CONFIGURED
    // on it: the engine could not be read this time, but the configuration is
    // the user's and is shown rather than silently replaced (2026-09-23).
    data class ScanVoice(val pkg: String, val engineName: String, val locale: Locale, val variants: ArrayList<String>,
                         val notFound: Boolean = false)
    // "pkg#locale" -> the Locale it names, the inverse of how voice_N and the
    // per-language key are written.
    @JvmStatic fun parseStoredLocale(tag: String): Locale {
        val localeParts = tag.split("_")
        return when (localeParts.size) {
            1 -> localeOf(localeParts[0])
            2 -> localeOf(localeParts[0], localeParts[1])
            else -> localeOf(localeParts[0], localeParts[1], localeParts.drop(2).joinToString("_"))
        }
    }
    @Volatile @JvmStatic var lastScanVoices: List<ScanVoice> = emptyList()
    @Volatile @JvmStatic var lastScanEngines: List<String> = emptyList()
    // The engines THIS scan listed but could not read. Persisted beside the list
    // because it cannot be inferred from the voices: an unread engine keeps the
    // ones it had (2026-12-24, so the harness can assert it from memory instead of
    // from a log line that no longer exists).
    @Volatile @JvmStatic var lastScanUnread: List<String> = emptyList()
    // EVERY ENGINE'S VOICES AS THE LAST SCAN READ THEM (owner, 2026-11-19: "Ram mein
    // le jaane layak"), by package: what TextToSpeech.setVoice uses of a voice --
    // read in AOSP, it sends the NAME to the engine and puts the ISO3 parts of the
    // LOCALE in the client's params -- with quality, latency and the network flag
    // as the engine gave them. The speaking path sets a named voice from here and
    // never asks an engine for its voice list (Google's is hundreds of voices); the
    // scan is the one place engines' voices are read, and it is run again whenever
    // they can have changed. Saved with the scan (ScanMemory), so a new process has
    // them before its own scan.
    @Volatile @JvmStatic var knownVoices: Map<String, List<ScanMemory.SavedVoice>> = emptyMap()
    // THE ENGINE'S OWN DEFAULT VOICE NAME FOR A LANGUAGE (owner, 2026-12-23: setVoice with the engine's
    // own default name, no ranking of ours). A client cannot ask for it: TextToSpeech.getDefaultVoice()
    // answers only for the engine's CLIENT-default language, and getDefaultVoiceNameFor is on
    // ITextToSpeechService, the engine side (AOSP TextToSpeech 1817-1837). What does answer it is
    // setLanguage itself: on success it stores the name the engine chose in its own params. So the load
    // that succeeds BY LANGUAGE records that name here - once per engine and language, one voice-list
    // marshal in the whole life of the install - and every later load of that language sets THAT name,
    // which is why a setLanguage that starts refusing (the owner's own log: -2 nine times in 22 s) no
    // longer costs the language its voice. Saved with the scan, for the same reason the voices are.
    @Volatile @JvmStatic var defaultVoiceNames: Map<String, String> = emptyMap()
    @JvmStatic fun defaultVoiceKey(pkg: String, locale: java.util.Locale): String = pkg + "\u0000" + locale.toLanguageTag()
    @JvmStatic fun knownDefaultVoice(pkg: String, locale: java.util.Locale): String? = defaultVoiceNames[defaultVoiceKey(pkg, locale)]
    // Main thread, and only from a load that just succeeded by language, so the write is one entry in a
    // map that is otherwise read-only, then the scan memory written whole by the same writer the scan
    // uses. The name is re-checked by its CALLER against the recorded voices before it is ever set: a
    // name from a previous process may be gone, and a gone name falls back to setLanguage.
    @JvmStatic fun rememberDefaultVoice(app: Context, pkg: String, locale: java.util.Locale, name: String) {
        val key = defaultVoiceKey(pkg, locale)
        if (defaultVoiceNames[key] == name) return
        defaultVoiceNames = LinkedHashMap(defaultVoiceNames).also { it[key] = name }
        val saved = ScanMemory.Saved(lastScanEngines,
            lastScanVoices.filter { !InAppVoices.isInApp(it.pkg) }
                .map { ScanMemory.Group(it.pkg, it.engineName, it.locale, it.variants.toList()) },
            knownVoices, defaultVoiceNames,
            unread = lastScanUnread,
            bounds = unavailableEngines.mapValues { (_, why) -> (why.boundTo ?: "") to why.reason })
        LangStore.saveScanMemory(app) {
            val memory = ScanMemory.encode(saved)
            if (memory == lastSavedMemory) null else { lastSavedMemory = memory; memory }
        }
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "recorded " + pkg + "'s own default voice for " + locale + ": " + name }
    }
    // A named voice by its name, from a map (owner, 2026-11-20: "jo bhi item mili
    // hai sabhi fix kar do"): every switch to a named voice compared the name
    // with every voice of the engine (Google's ~470), ignoring case, and built a
    // new Voice. Each engine's voices are now kept once per scan result in a map
    // ordered by String.CASE_INSENSITIVE_ORDER -- Java's own comparator, equal
    // exactly where String.equalsIgnoreCase is (read in libcore: both compare
    // char by char, equal, or equal upper case, or equal lower case of the upper
    // case) -- the first voice of a name winning, as the walk's first match did;
    // each Voice is built once -- setVoice reads only its name and Locale, so one
    // object serves every switch.
    @Volatile private var voiceByName: Pair<Map<String, List<ScanMemory.SavedVoice>>,
        java.util.concurrent.ConcurrentHashMap<String, Map<String, android.speech.tts.Voice>>>? = null
    @JvmStatic fun knownVoice(pkg: String, name: String): android.speech.tts.Voice? {
        val known = knownVoices
        val held = voiceByName?.takeIf { it.first === known }
            ?: Pair(known, java.util.concurrent.ConcurrentHashMap<String, Map<String, android.speech.tts.Voice>>()).also { voiceByName = it }
        val byName = held.second.computeIfAbsent(pkg) {
            val map = java.util.TreeMap<String, android.speech.tts.Voice>(String.CASE_INSENSITIVE_ORDER)
            known[pkg]?.forEach { saved ->
                if (!map.containsKey(saved.name)) map[saved.name] =
                    android.speech.tts.Voice(saved.name, saved.locale, saved.quality, saved.latency, saved.network, HashSet())
            }
            map
        }
        return byName[name]
    }
    // THE SAVED SCAN, BACK IN MEMORY AS THE PROCESS STARTS (owner, 2026-11-19).
    // LangStore.preload reads the settings file off the main thread the moment
    // the process starts and hands the saved scan here, still off it: it is
    // parsed, and engines no longer installed are left out (the package manager
    // knows; a removal while the process was dead sent nobody a broadcast). It
    // goes into memory on the main thread, where a scan's result is applied too,
    // and only if no scan has been applied in this process by then -- a fresh
    // result always wins. The screens then show it at once (scanState), the
    // speaking path sets named voices from it, and the process-start scan still
    // runs once, in the background, to bring it up to date.
    //
    // In two steps (2026-12-16), so a SCREEN can take it before it draws: the
    // read (readMemory, off the main thread, inside the preload) and the apply
    // (applyMemory, on the main thread). The preload posts the apply; a screen
    // that opens before that post has run waits for the read and applies it
    // itself (LangStore.ensureLoaded) -- see there for why it must.
    class Restored(val text: String, val engines: List<String>, val groups: List<ScanVoice>,
                   val voices: Map<String, List<ScanMemory.SavedVoice>>,
                   val defaults: Map<String, String> = emptyMap(),
                   // The scan's own read outcomes, carried through the same round trip as
                   // everything else: which engines it could not read, and which engine the
                   // platform bound us to instead. Without these the persistence added to
                   // ScanMemory would have nothing to land in when a new process starts.
                   val unread: List<String> = emptyList(),
                   val bounds: Map<String, Pair<String, String>> = emptyMap())
    @JvmStatic fun readMemory(app: Context, text: String): Restored? {
        val saved = ScanMemory.decode(text) ?: return null
        val installed = saved.engines.filter { !isKnownAbsent(app, it) }.toHashSet()
        val engines = saved.engines.filter { it in installed }
        val groups = saved.groups.filter { it.pkg in installed }
            .map { ScanVoice(it.pkg, it.engineName, it.locale, ArrayList(it.variants)) }
        val voices = saved.voices.filterKeys { it in installed }
        // A name for an engine that is no longer installed is left out with the rest of that engine's
        // memory: its key starts with the package and a NUL, so the package is the part before it.
        val defaults = saved.defaults.filterKeys { it.substringBefore('\u0000') in installed }
        return Restored(text, engines, groups + InAppVoices.rows(app), voices, defaults,
            unread = saved.unread.filter { it in installed },
            bounds = saved.bounds.filterKeys { it in installed })
    }
    // Main thread only. Nothing happens once a scan has been applied in this
    // process -- a fresh result always wins, and a second apply of the same
    // memory (the preload's post after a screen took it) changes nothing.
    @JvmStatic fun applyMemory(restored: Restored) {
        if (scanFlow.value.applied > 0) return
        lastScanVoices = restored.groups
        lastScanEngines = restored.engines
        lastScanUnread = restored.unread
        knownVoices = restored.voices
        defaultVoiceNames = restored.defaults
        lastSavedMemory = restored.text
        // THE UNAVAILABLE MARKS COME BACK TOO (2026-12-24, found by tools/check/restored-fields.py). A scan saves
        // why an engine could not be used and which engine the platform bound instead; readMemory carried it in
        // `bounds`, and applyMemory - the only thing that puts a restored memory on the statics - never read it.
        // So a preloaded memory had the rows but not their sentences: an engine the phone would not connect to was
        // shown as an ordinary engine until a fresh scan marked it again. The mark is compared by value, so
        // restoring one that is already there changes nothing and logs nothing.
        for ((pkg, why) in restored.bounds) {
            unavailableEngines[pkg] = Unavailable(why.second, why.first.ifEmpty { null })
        }
        scanFlow.update { ScanState(applied = maxOf(it.applied, 1), progress = it.progress) }
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "Scan from memory: " + restored.engines.size + " engines, " + restored.groups.size + " voice rows" }
    }
    @JvmStatic fun applyMemoryLater(restored: Restored) { globalTimeoutHandler.post { applyMemory(restored) } }
    // What the file holds now, so an unchanged result is not written again.
    @Volatile private var lastSavedMemory: String? = null
    // A LANGUAGE'S VOICE ROWS FROM AN INDEX (owner, 2026-11-20: "Ram mein ...").
    // Voice setup asked every scan row for its three-letter code on every
    // language it showed -- each open, each Previous/Next, each swipe; the index
    // is built once per applied scan (lastScanVoices is a new list each time, so
    // it is compared by identity) and keeps the rows in scan order, as the walk
    // found them. The lists it hands out are never changed by their readers.
    @Volatile private var rowsByIso3: Pair<List<ScanVoice>, Map<String, List<ScanVoice>>>? = null
    @JvmStatic fun rowsFor(iso3: String): List<ScanVoice> {
        val voices = lastScanVoices
        val held = rowsByIso3
        val index = if (held != null && held.first === voices) held.second else {
            val built = LinkedHashMap<String, ArrayList<ScanVoice>>()
            for (voice in voices) built.getOrPut(iso3Of(voice.locale)) { ArrayList(4) }.add(voice)
            rowsByIso3 = voices to built
            built
        }
        return index[iso3] ?: emptyList()
    }
    @JvmStatic val voiceWeights: HashMap<String, Int> = HashMap()
    private val globalTimeoutHandler = androidx.core.os.HandlerCompat.createAsync(android.os.Looper.getMainLooper())
    // The scan's 180 s watchdog, and scanIfOwed's hand-off to the main thread.
    @JvmStatic fun iso3Of(loc: Locale?): String = if (loc == null) "zxx" else try {
        // The Chinese fold is IsoCodes.foldChinese's, once for the whole app (2026-12-25).
        IsoCodes.foldChinese(loc.cachedIso3Language())
    } catch (_: Exception) { "zxx" }
    @JvmStatic fun iso3CountryOf(loc: Locale?): String = if (loc == null) "" else try { loc.cachedIso3Country() } catch (_: Exception) { "" }
    // ONE VOICE INTO THE SCAN'S ROWS, found through a map (owner, 2026-11-20:
    // "jo bhi item mili hai sabhi fix kar do"). A row is an engine's voices of
    // one language and country. The voice joins the row of its engine whose
    // ISO3 language and country equal its own, compared as String.equalsIgnoreCase
    // compares them (the map's order, rowKeyOrder), else it starts a new row with
    // "*Default" first; its name is added once.
    //
    // It used to walk every row of the list for every voice, rebuilding each
    // row's Locale from its ISO3 codes (normalizeLocale) and asking ICU for the
    // codes of that copy -- two native calls and a new Locale per row per voice,
    // on the main thread -- and after adding a row it walked the whole list
    // again to put the name in it. Measured on the lifted code: an engine
    // shaped like Google's (431 voices, 75 languages) asked ICU 33,039 times and
    // built 15,798 Locales in one scan; now 150 and none. The
    // copy's codes are the row's own codes (a code is three letters or empty,
    // and Locale answers a three-letter code itself), equalsIgnoreCase is an
    // equivalence (String.CASE_INSENSITIVE_ORDER is equal exactly where it is),
    // and a row is only ever added where none
    // matched, so the first matching row the walk found is the one row of its
    // key: the map gives the same rows, in the same order, with the same names
    // (tools/verify/scanmerge). Each voice now asks for its own two codes once,
    // and those come from the Locale cache (IsoCodes.cachedIso3Language).
    @JvmStatic fun mergeVoice(rows: ArrayList<ScanVoice>, byKey: MutableMap<Triple<String, String, String>, ScanVoice>,
                              pkg: String, engineName: String, loc: Locale, iso3: String, voiceName: String) {
        val row = byKey.getOrPut(Triple(pkg, iso3, iso3CountryOf(loc))) {
            ScanVoice(pkg, engineName, loc, arrayListOf("*Default")).also { rows.add(it) }
        }
        if (!row.variants.contains(voiceName)) row.variants.add(voiceName)
    }
    // The scan's row keys: the engine as it is, the ISO3 language and country
    // ignoring case as String.equalsIgnoreCase does (String.CASE_INSENSITIVE_ORDER,
    // Java's own comparator; it replaced a hand-written case key, 2026-11-20).
    @JvmStatic val rowKeyOrder: Comparator<Triple<String, String, String>> =
        compareBy<Triple<String, String, String>> { it.first }
            .thenBy(String.CASE_INSENSITIVE_ORDER) { it.second }
            .thenBy(String.CASE_INSENSITIVE_ORDER) { it.third }
    // Only for a language whose Backup TTS is on (EasyVoiceTtsService.backupLangs),
    // and for one set up on a removed in-app engine whatever its switch says
    // (InAppVoices.isRemoved: Supertonic 2026-11-26, Meta MMS 2026-12-02): with no
    // voice of the language in the scan, that one goes back to not set up instead
    // of naming an engine that will never exist again.
    private fun repointUninstalled(ctx: Context, prefs: androidx.datastore.preferences.core.Preferences, voices: List<ScanVoice>) {
        try {
            val editor = mutablePreferencesOf()
            val cleared = ArrayList<String>()
            var changed = false
            for ((prefKey, value) in prefs.asMap()) {
                val key = prefKey.name
                if (key.length != 3 || value !is String) continue
                val parts = value.split("#")
                val removed = parts.size >= 2 && InAppVoices.isRemoved(parts[0])
                if (!removed && !EasyVoiceTtsService.backupFor(key)) continue
                if (parts.size < 2 || parts[0].isEmpty() || parts[0].equals("disable", true) || isSelfEngine(parts[0])) continue
                // An in-app voice is no installed engine: the speaking path finds a
                // deleted one itself (lasting, for Invert TTS).
                if (InAppVoices.isInApp(parts[0])) continue
                if (isTtsEngine(ctx, parts[0], whenUnknown = true)) continue
                val replacement = voices.firstOrNull { !isSelfEngine(it.pkg) && it.pkg != parts[0] && iso3Of(it.locale) == key }
                if (replacement == null) {
                    if (removed) {
                        cleared.add(key)
                        changed = true
                        EasyVoiceLogger.error(EasyVoiceLogger.TAG, InAppVoices.removedName(parts[0]) + " is removed -- " + key + " is not set up any more")
                    }
                    continue
                }
                editor[stringPreferencesKey(key)] = replacement.pkg + "#" + replacement.locale.toString()
                editor[stringPreferencesKey(key + "_variant")] = "*Default"
                changed = true
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, parts[0] + " is not installed any more -- " + key +
                    " is now set up on " + replacement.pkg + " " + replacement.locale)
            }
            if (changed) LangStore.write(ctx) {
                it += editor
                for (key in cleared) { it.remove(stringPreferencesKey(key)); it.remove(stringPreferencesKey(key + "_variant")) }
            }
        } catch (ex: Exception) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG, "repointUninstalled: " + ex.toString())
        }
    }
    // The engines the last saved scan found, from every place they are kept, in
    // the order the walk should read them (J-12, 2026-12-23).
    //
    // THREE SOURCES, AND WHY EACH ONE IS HERE. They agree in the normal case; they
    // differ only in the windows where one of them is the only survivor:
    //   lastScanEngines        this process's own scan result, or the scan saved by
    //                          the last one -- the newest, so it goes first and the
    //                          walk reads those engines first;
    //   the service's engineList  the live list the service is binding from, built
    //                          by buildEngineList from the stored list WITH THE
    //                          DEVICE'S DEFAULT ENGINE PREPENDED -- the one entry
    //                          the stored list can lack, when the engine chosen in
    //                          the system's TTS settings could not be read by the
    //                          last scan;
    //   the stored engine_N list  the durable list persistAll writes, and the only
    //                          one that survives a process started on a sub-screen
    //                          before the service has built its list.
    // A UNION AND NOT A PRECEDENCE. "The newer result wins" cannot be expressed on
    // sets without dropping engines the newer scan merely could not READ -- an
    // engine mid-update is absent from the scan result and present in the other two,
    // and dropping it is the defect the union was added for. So nothing is dropped
    // and the order is the precedence: the newest result first.
    private fun previousEngines(prefs: androidx.datastore.preferences.core.Preferences): LinkedHashSet<String> {
        val out = LinkedHashSet<String>(lastScanEngines)
        out.addAll(EasyVoiceTtsService.engineList)
        out.addAll(LangStore.storedList(prefs, "engine_", "end"))
        return out
    }
    // "NOT INSTALLED" IS AN ANSWER; A REFUSED QUERY IS NOT (owner via main, 2026-12-23). NameNotFoundException
    // is the package manager SAYING there is no such app. Any other exception is the question not being asked,
    // and it used to be read as "not installed" -- which at the empty-list floor below means "decline, and
    // persist an empty engine list", so a package-manager hiccup could write silence to disk. The two are
    // caught apart, and an unasked question answers TRUE: every caller either keeps an engine or drops one, and
    // keeping costs a stale row where dropping costs a silent phone.
    @Volatile private var installedUnknownSaid = false
    private fun saidInstalledUnknown(pkg: String) {
        if (installedUnknownSaid) return
        installedUnknownSaid = true
        EasyVoiceLogger.error(EasyVoiceLogger.TAG,
            "Scan: the package manager could not be asked whether " + pkg + " is installed, so it is treated as" +
                " installed -- nothing is dropped and no empty engine list is written from an unasked question." +
                " Said once per process.")
    }
    // ONE ANSWER TO "WHAT IS THIS PACKAGE, AS FAR AS THE SYSTEM IS CONCERNED" (owner, 2026-12-23, via main:
    // "for this too PackageManager is used, right? Use PackageManager properly for everything"). Package-level
    // state is decided here and only here, from PackageManager calls and nothing else - not from binding to it
    // to see whether it answers, not from getVoices returning something, not from an isLanguageAvailable probe.
    //
    // WHY THIS IS NOT A BOOLEAN: a disabled application still resolves getApplicationInfo, so a yes/no answered
    // YES for an engine the system will not bind - the same fault as a log line claiming a state the client is
    // not in. Each state, and the case that produces it:
    //   NOT_INSTALLED               getApplicationInfo threw NameNotFoundException - the package is not here
    //   INSTALLED_BUT_DISABLED      it resolves and its ApplicationInfo says enabled = false - present, and the
    //                               system will not run it
    //   INSTALLED_NOT_A_TTS_ENGINE  present and enabled, and the package manager's own TTS query returns no
    //                               enabled service for it - which covers "it never was an engine" and "its
    //                               engine service is disabled at the component level"
    //   PRESENT_AS_TTS_ENGINE       present, enabled, and listed as an engine
    //   UNKNOWN                     the package manager could not be asked at all (it threw something that is
    //                               not NameNotFoundException). A FIFTH STATE, because the old code treated this
    //                               as "installed" on purpose: nothing is dropped and no empty engine list is
    //                               written from a question that was never answered. Folding it into either of
    //                               the others would turn an unasked question into an answer.
    //
    // AND THE TWO QUESTIONS THIS DOES NOT ANSWER, deliberately: whether the FRAMEWORK can see and bind it (an
    // engine with no CATEGORY_DEFAULT on its filter is present as a TTS engine and invisible to TextToSpeech -
    // run 51339650800), and whether it is WORKING (a present engine can answer nothing at all - the owner's
    // fault). Those stay where they are, with their own names.
    enum class EnginePresence { NOT_INSTALLED, INSTALLED_BUT_DISABLED, INSTALLED_NOT_A_TTS_ENGINE, PRESENT_AS_TTS_ENGINE, UNKNOWN }
    @JvmStatic fun presenceOf(ctx: Context, pkg: String): EnginePresence {
        val info = try { ctx.packageManager.getApplicationInfo(pkg, 0) }
        catch (_: android.content.pm.PackageManager.NameNotFoundException) { return EnginePresence.NOT_INSTALLED }
        catch (_: Exception) { saidInstalledUnknown(pkg); return EnginePresence.UNKNOWN }
        if (!info.enabled) return EnginePresence.INSTALLED_BUT_DISABLED
        return if (isTtsEngine(ctx, pkg)) EnginePresence.PRESENT_AS_TTS_ENGINE else EnginePresence.INSTALLED_NOT_A_TTS_ENGINE
    }
    // AN ANSWER THAT COULD NOT BE READ IS NOT AN ANSWER (2026-12-24). UNKNOWN used to
    // count as installed, so a package manager that threw made every engine look present.
    //
    // THE CALLERS ASK THE QUESTION THEY MEAN. Every one of them wants "is this package
    // KNOWN to be gone", because only a NOT_INSTALLED answer is evidence - the rule that
    // stopped Google vanishing after one bad read (2026-09-23) - and a change the package
    // manager could not explain must still be numbered rather than swallowed as covered.
    // isInstalled stays as the probe the package-visibility harness asserts on.
    @JvmStatic fun isInstalled(ctx: Context, pkg: String): Boolean = when (presenceOf(ctx, pkg)) {
        EnginePresence.NOT_INSTALLED, EnginePresence.UNKNOWN -> false
        else -> true
    }
    @JvmStatic fun isKnownAbsent(ctx: Context, pkg: String): Boolean =
        presenceOf(ctx, pkg) == EnginePresence.NOT_INSTALLED
    // THE scan: every engine's voices, read one engine at a time. Only
    // scanIfOwed starts it, and only when none is running.
    private fun runScan(ctx: Context) {
        attach(ctx)
        // The built-in engine is NOT asked again here (owner, 2026-11-19: "Ram mein
        // le jaane layak"): it changes only with a package, and the package
        // receiver -- registered by the attach above, alive with the process --
        // asks again on every one. A scan used to cost three more package-manager
        // queries for an answer memory already held.
        val engines = ArrayList<EngineInfo>()
        val seen = HashMap<String, EngineInfo>()
        val startSeq = changeSeq.get()
        scanRunning = true
        // This scan's own watchdog, so finalize cancels exactly that one. A cell
        // rather than a val because finalizeScan is declared above it.
        val myTimeout = arrayOfNulls<Runnable>(1)
        // Which engine the walk is on, for the watchdog's own log line: a fired
        // watchdog must say what it cut short, or it is a silent truncation
        // (J-23, 2026-12-23).
        var walkingPkg = ""
        // The walk's pacing: the scan reads an engine only while nothing is being
        // spoken (ScanYield) -- once memory holds a scan result. With nothing in
        // memory, the scanning page and the voices set from memory are waiting for
        // exactly this scan, so it does not wait for speech. Its watchdog counts
        // walking time only.
        scanFlow.update { it.copy(progress = "") }
        val walk = ScanYield({ scanFlow.value.applied > 0 }, { ScanYield.budgetFor(engines.size) }, { android.os.SystemClock.uptimeMillis() },
            { ms -> myTimeout[0]?.let { globalTimeoutHandler.removeCallbacks(it); globalTimeoutHandler.postDelayed(it, ms) } },
            { myTimeout[0]?.let { globalTimeoutHandler.removeCallbacks(it) } })
        val langs = LinkedHashSet<String>()
        val displayNames = HashMap<String, String>()
        val voiceEntries = ArrayList<ScanVoice>()
        val rowByKey = java.util.TreeMap<Triple<String, String, String>, ScanVoice>(rowKeyOrder)
        val readVoices = HashMap<String, List<ScanMemory.SavedVoice>>()
        val failed = HashSet<Int>()
        val retried = HashSet<Int>()
        val succeeded = HashSet<Int>()
        val mainHandler = androidx.core.os.HandlerCompat.createAsync(android.os.Looper.getMainLooper())
        var index = 0
        // ONCE. The 180 s watchdog finalizes a scan whose walk is still going, and
        // the walk used to reach its own end later and finalize a second time --
        // saving again and calling the caller back twice.
        var finalized = false
        fun publishScan() {
            // Cleared when the result is applied, not when the scan starts: a scan
            // can start while Voice setup is open (2026-11-19), and the order a
            // pick there just set must not go from under it. Applying happens only
            // while no such screen is in front.
            voiceWeights.clear()
            scanRunning = false
            if (startSeq > coveredSeq) coveredSeq = startSeq
            scanPending.clear()
            // AN ENGINE THE SYSTEM DID NOT LIST THIS TIME BUT THAT IS STILL
            // INSTALLED KEEPS ITS PLACE (2026-09-24, owner: "TTS mis ho jata hai
            // ... uske voice delete ho jaate hain"). During an update the package
            // is briefly not a TTS service at all, so queryIntentServices leaves it
            // out -- and a scan that ran then (the background scan can, now) saved
            // the lists without it: its voices gone, its languages dropped from
            // the language list, and the service no longer binding it. It is
            // added here as an engine this scan could not read, which keeps the
            // voices it had exactly as a failed read does. Only a package that is
            // really gone -- the package manager has no such app -- is dropped.
            val listed = engines.map { it.pkg }.toHashSet()
            // THE ENGINE THE FRAMEWORK CANNOT SEE AT ALL, marked once per scan, from one query (owner via
            // main, 2026-12-23). This is the other half of the silent fallback: an engine with no DEFAULT
            // category on its TTS filter is found by this app's MATCH_ALL query and by nothing in
            // TextToSpeech, so asking for it falls through to the default engine and the user is told nothing.
            frameworkVisible(ctx)?.let { visible ->
                for (pkg in listed) {
                    if (isSelfEngine(pkg)) continue
                    if (pkg in visible) {
                        // It became visible again (an update added the category): drop only the mark this
                        // rule owns, never the fallback one.
                        if (unavailableEngines[pkg]?.reason == WHY_SYSTEM) clearUnavailable(pkg)
                    } else {
                        markUnavailable(pkg, Unavailable(WHY_SYSTEM, null))
                    }
                }
            }
            // ONE settings snapshot for every read this publish makes: it took
            // one here, two per engine that could not be read, one more in
            // repointUninstalled, and persistAll one after that (owner,
            // 2026-11-20). persistAll reads nothing now -- its only read was
            // Voice setup's rows, which it no longer writes.
            val stored = LangStore.prefs(ctx)
            for (pkg in previousEngines(stored)) {
                if (pkg in listed || isSelfEngine(pkg) || isKnownAbsent(ctx, pkg)) continue
                listed.add(pkg)
                engines.add(EngineInfo(pkg, engineLabel(ctx, pkg)))
            }
            // AN EMPTY LIST IS NEVER WRITTEN OVER A PLATFORM THAT NAMES AN ENGINE
            // (owner via main, 2026-12-23). Engine scenario 1 of run 51267731211: Google's
            // engine disabled, a second engine installed and listed by the platform, and
            // this scan persisted an EMPTY list -- so nothing bound and every language
            // went silent. The rule is: the app either lists what the platform lists or
            // records why it dropped each one.
            //
            // The second opinion is the FRAMEWORK'S OWN, on public API (owner via main,
            // 2026-12-23): TextToSpeech.getDefaultEngine() and TextToSpeech.getEngines()
            // are public since API 14 -- the comment above said @hide, which is what made
            // this fall back to a raw settings read.
            //
            // getDefaultEngine() is strictly better than tts_default_synth: it returns the
            // setting's engine only if that engine is installed, and otherwise the
            // highest-ranked system engine -- it answers "which engine would the framework
            // actually bind", not "which name is written down".
            //
            // WHAT IT IS NOT: getEngines() runs under OUR uid, so package visibility filters
            // it exactly as it filters our own query. It is a subset of our own answer, not a
            // superset and not a way around visibility. It is still worth asking, because it
            // is the framework's own filter (a service with no CATEGORY_DEFAULT is absent
            // from it, and the framework would never bind such a service), so a disagreement
            // between the two lists is a fact worth logging.
            //
            // And if it is still empty, this says SO IN WORDS. The silence was the defect:
            // a scan that wrote an empty list and logged nothing looked exactly like a scan
            // that never finished.
            if (engines.isEmpty()) {
                val rawSetting = try {
                    android.provider.Settings.Secure.getString(ctx.contentResolver, "tts_default_synth")
                } catch (ex: Throwable) { null }
                val framework = frameworkEngines(ctx)
                val defaultEngine = framework.defaultEngine
                val named = defaultEngine ?: rawSetting
                // WHY IT DECLINED, IN WORDS (owner via main, 2026-12-23). A floor that declines silently
                // is indistinguishable from a scan that never finished -- that is exactly how a correct
                // rule (an engine signed with our key IS us) looked like a dead scan for a whole afternoon.
                val declined = when {
                    named.isNullOrEmpty() -> "no engine is named at all"
                    isSelfEngine(named) -> "the engine named is THIS APP ITSELF (" + named + ", signed with this app's key)"
                    // THE RICHER ANSWER, WHERE IT CHANGES WHAT A READER IS TOLD (2026-12-23): "not installed" and
                    // "installed but disabled" are different problems with different fixes, and the boolean
                    // could only say the first.
                    presenceOf(ctx, named) == EnginePresence.NOT_INSTALLED -> "the engine named is not installed (" + named + ")"
                    presenceOf(ctx, named) == EnginePresence.INSTALLED_BUT_DISABLED -> "the engine named is installed but DISABLED (" + named + ")"
                    presenceOf(ctx, named) == EnginePresence.INSTALLED_NOT_A_TTS_ENGINE -> "the engine named is installed but the package manager lists no enabled TTS service for it (" + named + ")"
                    else -> null
                }
                if (declined == null && named != null) {
                    listed.add(named)
                    engines.add(EngineInfo(named, engineLabel(ctx, named)))
                    EasyVoiceLogger.error(EasyVoiceLogger.TAG,
                        "Scan: this scan found NO engine and the framework's default engine is " + named +
                            " -- listing it rather than persisting an empty list")
                } else {
                    EasyVoiceLogger.error(EasyVoiceLogger.TAG,
                        "Scan: this scan found NO engine and the floor declined: " + declined +
                            ". tts_default_synth=[" + (rawSetting ?: "unreadable") + "]" +
                            " getDefaultEngine=[" + (defaultEngine ?: "none") + "]" +
                            " getEngines=" + framework.names.size + " " + framework.names +
                            " our own query threw=" + queryThrewLastTime +
                            " -- persisting the empty list, with this line as the reason")
                }
            }
            // A FAILED ENGINE IS STILL INSTALLED -- it came out of this scan's
            // own queryIntentServices -- so it stays in the engine list and keeps
            // the voices it had (2026-09-23). Dropping it is what made Google
            // vanish from the list and fall silent after one bad attempt: the
            // persisted engine list lost it, so the service never bound it again.
            // Its voices come from the previous scan in this process, or, in a
            // fresh process, from the voice_N entries the last good scan saved.
            // An engine with nothing on record simply contributes nothing, which
            // is what happened before.
            // Every engine this scan did not read successfully counts, not just
            // the ones in `failed`: the 180 s watchdog firing finalizes with
            // engines the walk never reached, and those
            // used to be saved with no voices at all -- the whole list wiped.
            // AN ENGINE UNINSTALLED WHILE THE SCAN RAN IS DROPPED HERE, whether it
            // was read or not: its voices are not kept from before, and none it
            // answered earlier in this scan survive either. This is what lets a
            // package REMOVED mid-scan be left to this scan instead of a second one.
            val gone = engines.map { it.pkg }.filter { !isSelfEngine(it) && isKnownAbsent(ctx, it) }.toHashSet()
            val notRead = engines.indices.filter { !succeeded.contains(it) }
                .map { engines[it].pkg }.filter { !isSelfEngine(it) && it !in gone }.distinct()
            lastScanUnread = notRead
            val keptVoices = ArrayList<ScanVoice>()
            for (failedPkg in notRead) {
                val label = engines.firstOrNull { it.pkg == failedPkg }?.name ?: failedPkg
                val previous = lastScanVoices.filter { it.pkg == failedPkg }
                if (previous.isNotEmpty()) { keptVoices.addAll(previous) }
                else {
                    for (key in LangStore.storedList(stored, "voice_", "")) {
                        val parts = key.split("#")
                        if (parts.size < 2 || parts[0] != failedPkg) continue
                        keptVoices.add(ScanVoice(failedPkg, label, parseStoredLocale(parts[1]), arrayListOf("*Default")))
                    }
                }
                // THE CONFIGURATION IS THE LAST RECORD AND IT IS KEPT TOO. voice_N
                // is rewritten by every persist, so a build that once dropped an
                // engine from the scan left it with no voice_N history at all --
                // and then this engine contributed nothing, its languages lost the
                // voice, and the owner heard Google "go away" for every language
                // configured on it. Each language's own "<pkg>#<locale>" key names
                // the voice it was set up with, so that voice is kept as well.
                for ((prefKey, value) in stored.asMap()) {
                    if (prefKey.name.length != 3 || value !is String) continue
                    val parts = value.split("#")
                    if (parts.size < 2 || parts[0] != failedPkg || parts[1].isEmpty()) continue
                    val loc = parseStoredLocale(parts[1])
                    if (keptVoices.any { it.pkg == failedPkg && it.locale.toString() == loc.toString() }) continue
                    keptVoices.add(ScanVoice(failedPkg, label, loc, arrayListOf("*Default")))
                }
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Scan could not read " + failedPkg + "; keeping it with " +
                    keptVoices.count { it.pkg == failedPkg } + " voices from before")
            }
            for (kept in keptVoices) {
                val code = iso3Of(kept.locale)
                if (code.isNotEmpty() && langs.add(code)) displayNames[code] = LangStore.languageNames(kept.locale).shown
            }
            val surviving = engines.map { it.pkg }.filter { !isSelfEngine(it) && it !in gone }.distinct()
            // Each name is folded once (LangStore.sortedByName), not twice per comparison.
            val sorted = LangStore.sortedByName(langs) { displayNames[it] ?: it }
            val orderedLangs: Set<String> = LinkedHashSet(sorted)
            lastScanVoices = voiceEntries.filter { !notRead.contains(it.pkg) && it.pkg !in gone } + keptVoices +
                InAppVoices.rows(ctx)
            lastScanEngines = surviving
            // An engine read now gives its voices; one not read keeps those it had.
            val previousVoices = knownVoices
            knownVoices = LinkedHashMap<String, List<ScanMemory.SavedVoice>>().also { map ->
                for (pkg in surviving) (readVoices[pkg] ?: previousVoices[pkg])?.let { map[pkg] = it }
            }
            // A LANGUAGE WHOSE ENGINE IS NO LONGER INSTALLED MOVES TO THE FIRST ONE
            // THIS SCAN FOUND FOR IT (owner, 2026-09-23: "system mein jo TTS
            // available ho usko scan karke ... jo pahle mil jaaye scanning mein vah
            // setup ho jaaye"). Only an engine the package manager no longer
            // resolves as a TTS service -- uninstalled or disabled -- counts: one
            // that is installed but could not be read this time keeps its place
            // (above), because moving languages off an engine that merely hiccuped
            // is how Google's configuration used to vanish. The service does the
            // same at speaking time for an engine that dies while it runs.
            repointUninstalled(ctx, stored, lastScanVoices)
            // The one way the language list is built (LangStore.ensureList): this
            // scan is a new list object, so the list is rebuilt, and the screens
            // opened after it find it built.
            LangStore.ensureList(ctx, EasyVoiceTtsService.modeInt)
            LangStore.persistAll(ctx)
            // The result is saved whole, so the next process starts with it in
            // memory. Only the snapshot is taken here (each row's names copied);
            // the JSON is built, compared and written on the write queue.
            // A name recorded for an engine that is gone goes with it, so the memory does not grow
            // names for engines the phone no longer has.
            defaultVoiceNames = defaultVoiceNames.filterKeys { it.substringBefore('\u0000') in surviving }
            val saved = ScanMemory.Saved(lastScanEngines,
                lastScanVoices.filter { !InAppVoices.isInApp(it.pkg) }
                    .map { ScanMemory.Group(it.pkg, it.engineName, it.locale, it.variants.toList()) },
                knownVoices, defaultVoiceNames,
                unread = lastScanUnread,
                bounds = unavailableEngines.mapValues { (_, why) -> (why.boundTo ?: "") to why.reason })
            LangStore.saveScanMemory(ctx) {
                val memory = ScanMemory.encode(saved)
                if (memory == lastSavedMemory) null else { lastSavedMemory = memory; memory }
            }
            resultApplied(ctx, orderedLangs.size)
        }
        fun finalizeScan() {
            // Once: the 180 s watchdog and the walk's own end can both get here.
            if (finalized) return
            finalized = true
            // removeCallbacks, NOT removeCallbacksAndMessages(null): the handler
            // is shared, and clearing it wholesale cancelled the OTHER scan's
            // watchdog too.
            myTimeout[0]?.let { globalTimeoutHandler.removeCallbacks(it) }
            walk.finish()
            // The walk is over: an engine it never reached (the watchdog ended it)
            // will not be read by it, so a change to that engine is owed again.
            scanPending.clear()
            applyOrHold { publishScan() }
        }
        val globalTimeout = Runnable {
            // WHAT IT CUT SHORT, before it finalises (J-23): the budget is derived
            // now, so a fire here means the walk really did not finish, and the
            // engine it was on is the one whose voices this scan will not have.
            EasyVoiceLogger.error(EasyVoiceLogger.TAG,
                "Scan watchdog: the walk was cut with " + (if (walkingPkg.isEmpty()) "no engine in hand" else walkingPkg + " still unread") +
                    " (" + engines.size + " engines, budget " + ScanYield.budgetFor(engines.size) + " ms)")
            finalizeScan()
        }
        myTimeout[0] = globalTimeout
        walk.start()
        engines.addAll(getEngines(ctx, seen))
        // THE FRAMEWORK'S OWN LIST WHEN OURS COMES BACK EMPTY (owner via main, 2026-12-23).
        // Added BEFORE the walk starts, so an engine the floor lists is read and BOUND by the
        // same walk every other engine goes through: a bind is the only thing that proves an
        // engine bindable, and this way there is exactly one of them, in the one place that
        // already knows how. publishScan's floor below stays as the last word for the case
        // where even this found nothing.
        //
        // TextToSpeech.getEngines() runs under OUR uid, so it is a SUBSET of the query above,
        // not a way around package visibility: it can only ever add what our own query missed
        // for a different reason (the framework's own filter, which drops a service with no
        // CATEGORY_DEFAULT -- a service the framework would never bind either).
        if (engines.isEmpty()) {
            val framework = frameworkEngines(ctx).names
            var added = 0
            for (pkg in framework) {
                if (isSelfEngine(pkg) || seen.containsKey(pkg) || isKnownAbsent(ctx, pkg)) continue
                val info = EngineInfo(pkg, engineLabel(ctx, pkg))
                seen[pkg] = info
                engines.add(info)
                added++
            }
            EasyVoiceLogger.error(EasyVoiceLogger.TAG,
                "Scan: our own engine query returned nothing; TextToSpeech.getEngines() lists " +
                    framework.size + " " + framework + " and " + added +
                    " of them can be listed here (our query threw=" + queryThrewLastTime + ")")
        }
        scanPending.clear()
        for (info in engines) if (!isSelfEngine(info.pkg)) scanPending.add(info.pkg)
        lateinit var startEngine: (String) -> Unit
        fun scanNextEngine() {
            // Stop once the scan is finalized (its watchdog ended it).
            if (finalized) return
            index++
            while (index < engines.size && isSelfEngine(engines[index].pkg)) index++
            if (index >= engines.size) {
                globalTimeoutHandler.removeCallbacks(globalTimeout)
                finalizeScan()
                return
            }
            walk.step { if (!finalized) startEngine("(2)") }
        }
        // ONE ENGINE, ONE LISTENER, ONE TIMEOUT, ONE CLIENT -- all captured
        // together (owner, 2026-09-09, explicitly overriding rule 5 here:
        // "properly sources ke through fix karo ... latency bilkul nahin aani
        // chahie").
        //
        // WHAT WAS WRONG. There was ONE shared listener reading the mutable
        // `index`, and the 30 s timeout advanced the walk WITHOUT shutting the
        // abandoned client down. So a slow engine's onInit arrived after the walk
        // had moved on and was attributed to the NEXT engine: it set the shared
        // `initFired`, masking that engine's own timeout; it read `holder[0]`,
        // which by then held a different engine's client; it could mark the wrong
        // index failed; and it called scanNextEngine() a second time, so the walk
        // skipped an engine. Every abandoned client also stayed bound for the life
        // of the process.
        //
        // THE FIX IS AOSP'S OWN, read from TextToSpeech.java rather than invented:
        //
        //   shutdown()  "Special case, we are asked to shutdown connection that
        //               did finalize its connection" -- while still connecting it
        //               does mConnectingServiceConnection.disconnect(), which is
        //               unbindService(). After that onServiceConnected never
        //               arrives, so dispatchOnInit never runs. Shutting the
        //               abandoned client down at timeout is what PREVENTS the late
        //               callback, and it releases the binding at the same time.
        //
        //   dispatchOnInit  calls the listener and then sets mInitListener = null,
        //               so a client fires onInit at most once.
        //
        //   every INLINE dispatchOnInit is ERROR (lines 871, 877, 907, 2385,
        //               2476). The only one that can carry SUCCESS is inside
        //               SetupConnectionAsyncTask.onPostExecute, which is always
        //               asynchronous -- so on SUCCESS the constructor has long
        //               returned and `cell[0]` is set. On the inline ERROR path
        //               `cell[0]` is still null, and that path needs no client.
        //
        // `handled` is the belt to shutdown()'s braces: unbindService stops future
        // callbacks, but one already queued on the main looper can still land.
        // Both this flag and the callbacks run on the main thread, so the check is
        // a plain read -- no lock, no clock, nothing to tune.
        //
        // NO LATENCY IS ADDED. Nothing new waits. The 30 s per-engine and 180 s
        // overall timeouts are AutoTTS's own numbers and are untouched; this only
        // stops abandoned work from continuing, so it does strictly less than
        // before.
        startEngine = startEngine@{ suffix ->
            val myIndex = index
            val pkg = engines[myIndex].pkg
            walkingPkg = pkg
            scanPending.remove(pkg)
            val cell = arrayOfNulls<TextToSpeech>(1)
            // The client this attempt is reading: cell[0] when the walk bound one
            // itself, or the service's ready client when one was lent (2026-10-01).
            // The waits in applyRead read the SAME client again, so they need
            // whichever it was (J-22).
            var liveClient: TextToSpeech? = null
            var readStarted = false
            var handled = false

            // Off the main thread: shutdown() waits on the same lock a stuck
            // getVoices() holds (see engineCalls).
            fun release() {
                shutdownLater(cell[0])
                cell[0] = null
            }
            // The walk takes this attempt's result exactly once: the answer, or
            // the timeout, whichever comes first.
            lateinit var timeout: Runnable
            fun takeOver(): Boolean {
                if (handled) return false
                handled = true
                mainHandler.removeCallbacks(timeout)
                return true
            }

            // THE BOUND THIS ATTEMPT ACTUALLY USED, and when it was armed (2026-12-24). The line below printed the
            // CONSTANT, so a 3.9 s wait was reported as "no answer in 30000 ms" - a witness that states a wait that
            // never happened, in the code that reports what happened. Both numbers now come from the attempt.
            val boundMs = ScanYield.PER_ENGINE_BUDGET_MS
            val armedAt = android.os.SystemClock.uptimeMillis()
            timeout = Runnable {
                if (handled) return@Runnable
                handled = true
                // A SILENT ENGINE IS THE ONE CASE THAT IS NOT AN ANSWER (J-22): it
                // keeps the bound, and the bound now says so in the log instead of
                // dropping the engine with no trace.
                EasyVoiceLogger.error(EasyVoiceLogger.TAG,
                    "Scan of " + pkg + ": no answer in " + (android.os.SystemClock.uptimeMillis() - armedAt) +
                        " ms (the bound was " + boundMs + " ms) -- this scan leaves it unread")
                release()
                failed.add(myIndex)
                scanNextEngine()
            }
            mainHandler.postDelayed(timeout, boundMs)

            // ONE RETRY, then give up on THIS scan only (2026-09-23, owner:
            // "Google baar-baar skip ho jata hai ... Google fir ismein dikhta hi
            // nahin hai"). A single failed attempt used to drop the engine from
            // the scan, and finalizeScan then PERSISTED the list without it: its
            // languages vanished and, through persistEngines, the service stopped
            // binding it at all, so every language configured on it went silent
            // until some later scan happened to succeed. The causes are all
            // transient -- an engine mid-update or frozen, the system session
            // answering ERROR, a read that came back null. One fresh bind clears
            // them. The 30 s timeout does NOT retry: an engine that hung once
            // would cost the scan another 30 s.
            //
            // AN EMPTY VOICE LIST IS NOT ONE OF THEM ANY MORE (J-22, 2026-12-23):
            // the engine answered SUCCESS and had nothing loaded yet, so a fresh
            // bind starts the same race over. That case waits on the client it
            // already answered on -- see applyRead.
            fun retryOrFail(why: String): Boolean {
                if (!retried.add(myIndex)) {
                    EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Scan of " + pkg + " failed again (" + why + ")")
                    failed.add(myIndex); return false
                }
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Scan of " + pkg + " failed (" + why + "), retrying once")
                release()
                walk.step { if (!finalized) startEngine("(retry)") }
                return true
            }
            fun applyRead(engineVoices: Set<android.speech.tts.Voice>?, attempt: Int = 0, threw: String? = null) {
                // The per-engine timeout got there first: it already released the
                // client and moved the walk on. Checked rather than taken over,
                // because the empty-list wait below runs with that bound still
                // armed (J-22) -- and the attempt is claimed here, once, so a
                // second answer cannot drive the same step twice.
                if (handled) return
                if (attempt == 0) {
                    if (readStarted) return
                    readStarted = true
                }
                val expectedPkg = engines[myIndex].pkg
                var added = 0
                // null and empty are different failures and the log said "no
                // voices yet" for both.
                // A THROW IS NOT "CONNECTION LOST" (owner via main, 2026-12-23). This line used to give a cause
                // it had never established: on the owner's rig the read threw a NullPointerException and the log
                // said the connection was lost, which sent two people looking at the wrong thing for an hour.
                val noVoicesWhy = when {
                    threw != null -> "the voice read THREW (" + threw + ")"
                    engineVoices == null -> "no voices yet: getVoices gave null, connection lost"
                    else -> "no voices yet: the engine listed 0 voices"
                }
                val saved = ArrayList<ScanMemory.SavedVoice>()
                try {
                    if (engineVoices != null) for (voice in engineVoices) {
                        val scannedVoiceName = voice.name ?: ""
                        if (scannedVoiceName.isEmpty()) continue
                        val loc = voice.locale ?: continue
                        saved.add(ScanMemory.SavedVoice(scannedVoiceName, loc, voice.quality, voice.latency, voice.isNetworkConnectionRequired))
                        val code = iso3Of(loc)
                        if (code.isNotEmpty() && langs.add(code)) displayNames[code] = LangStore.languageNames(loc).shown
                        added++
                        mergeVoice(voiceEntries, rowByKey, expectedPkg, engines[myIndex].name, loc, code, scannedVoiceName)
                    }
                } catch (ex: Exception) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, ex.message ?: "") }
                if (added == 0) {
                    // A COLD ENGINE IS NOT A BROKEN ONE (owner via main, 2026-12-24). This used to ask again on the
                    // same client eight times, 250 ms apart, then fail the engine for this scan. His 1222 log shows
                    // what that costs: Google spoke Hindi at 12:14:37, was idle while another engine talked, and at
                    // 12:15:06 listed zero voices -- a cold process, not a wedged one. Eight asks inside two seconds
                    // cannot outwait a cold start, and counting to eight is exactly the clock-driven behaviour he
                    // has ruled out. So it is asked ONCE.
                    //
                    // The empty answer is recorded as cold and the engine is left alone: it is NOT failed for this
                    // scan and its saved voice list is NOT touched, so nothing is dropped from the language list and
                    // nothing is poisoned. The next thing that asks is the utterance that needs the engine, and by
                    // then it is warm because we are speaking to it. release() here shuts only the temporary client
                    // THIS scan built for the read; it is not the engine's own client and it is not the release that
                    // put Google back to sleep.
                    val answeredEmpty = engineVoices != null && engineVoices.isEmpty()
                    if (answeredEmpty) {
                        if (!takeOver()) return
                        // ONE BINDING MUST SURVIVE (owner via main, 2026-12-24). A client may be shut when another
                        // binding to that engine survives it, and never when it is the last one: shutting the last
                        // one lets the process die, which is exactly what put Google back to sleep. So the scan's
                        // temporary client is shut only when the app still holds a live client of its own for this
                        // engine; when it does not, the temporary one IS the last binding and it stays open.
                        val heldElsewhere = try { EasyVoiceTtsService.liveClientFor(pkg) } catch (_: Throwable) { null }
                        val lastBinding = heldElsewhere == null || heldElsewhere === cell[0]
                        if (lastBinding) {
                            EasyVoiceLogger.error(EasyVoiceLogger.TAG,
                                "Scan of " + pkg + ": cold -- it listed 0 voices, so this scan leaves it unanswered:" +
                                    " not failed, its saved voices kept, and the utterance that needs it asks next," +
                                    " when the engine is warm (no retry, no wait). Its client is the only binding left" +
                                    " to the engine, so it is left OPEN: shutting the last binding is what lets the" +
                                    " process die")
                        } else {
                            EasyVoiceLogger.error(EasyVoiceLogger.TAG,
                                "Scan of " + pkg + ": cold -- it listed 0 voices, so this scan leaves it unanswered:" +
                                    " not failed, its saved voices kept, and the utterance that needs it asks next," +
                                    " when the engine is warm (no retry, no wait). Another binding to the engine" +
                                    " survives, so this scan's temporary client is shut")
                            release()
                        }
                        scanNextEngine()
                        return
                    }
                    // Null (the read threw, or the connection is not up) and a list
                    // whose voices are all unusable are the failures a fresh bind
                    // does clear: unchanged, one retry (2026-09-23).
                    if (retryOrFail(noVoicesWhy)) return
                    failed.add(myIndex)
                    release()
                    scanNextEngine()
                    return
                }
                if (!takeOver()) return
                succeeded.add(myIndex)
                clearUnavailable(expectedPkg)
                readVoices[expectedPkg] = saved
                release()
                scanNextEngine()
            }
            fun onInitMain(status: Int) {
                if (handled) {
                    // A callback that beat the unbind. It belongs to an engine the
                    // walk has already left, so it must not touch `failed` and must
                    // not advance the walk -- just let its client go.
                    release()
                    return
                }
                if (status != TextToSpeech.SUCCESS) {
                    takeOver()
                    if (retryOrFail("init status " + status)) return
                    release()
                    scanNextEngine()
                    return
                }
                val client = cell[0]
                val expectedPkg = engines[myIndex].pkg
                if (client == null) {
                    // No client at all is a transient failure like any other: retry once, then move on.
                    takeOver()
                    if (retryOrFail("no client")) return
                    release()
                    scanNextEngine()
                    return
                }
                val actualEngine = boundEngineOrNull(client)
                if (actualEngine != null && actualEngine != expectedPkg) {
                    // A SILENT FALLBACK IS FINAL FOR THIS SCAN (owner via main, 2026-12-23). The 3-arg
                    // constructor falls back to the platform's default engine when the engine asked for will
                    // not connect, and re-binding with the SAME constructor does exactly the same thing --
                    // the retry cost two binds and up to 60 s to arrive back here. A transient read failure
                    // is still retried above; this is not that.
                    takeOver()
                    EasyVoiceLogger.error(EasyVoiceLogger.TAG,
                        "Scan of " + expectedPkg + " failed: the platform bound this client to " + actualEngine +
                            " instead. That is a silent fallback, not a slow engine, so it is not retried --" +
                            " the same constructor would do the same thing again")
                    markUnavailable(expectedPkg, Unavailable(WHY_BOUND, actualEngine))
                    failed.add(myIndex)
                    release()
                    scanNextEngine()
                    return
                }
                if (actualEngine == null) {
                    EasyVoiceLogger.error(EasyVoiceLogger.TAG,
                        "Scan of " + expectedPkg + ": which engine this client is actually on could not be" +
                            " read, so a fallback cannot be ruled out here. Reading it anyway.")
                }
                // NOT WHILE ANOTHER ENGINE IS SPEAKING (2026-12-24, his 1215 log): a background read of an engine that
                // is not the one holding the utterance is exactly the touch that put Google in the state it is in.
                // This engine is left unread for THIS pass and picked up by the next one (the scan is re-armed by
                // every change, and by the end of the walk), so nothing is lost but the overlap.
                val speaking = EasyVoiceTtsService.speakingNowForScan
                if (speaking != null && speaking != pkg) {
                    EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Scan of " + pkg + ": left unread, " + speaking +
                        " is speaking right now -- an engine is not read while another one holds the utterance")
                    takeOver()
                    release()
                    scanNextEngine()
                    return
                }
                // THE TIMEOUT STAYS ARMED while the engine is read: a wedged engine
                // answers getVoices never, and the walk must still move on.
                try {
                    engineCalls.execute {
                        var threw: String? = null
                        val voices = try { client.voices } catch (ex: Exception) {
                            threw = ex.toString()
                            EasyVoiceLogger.error(EasyVoiceLogger.TAG, ex.message ?: ""); null
                        }
                        mainHandler.post { applyRead(voices, threw = threw) }
                    }
                } catch (ex: Exception) {
                    // The pool refused the job (never, for an unbounded cached pool);
                    // treat it like a failed read rather than stall the walk.
                    applyRead(null)
                }
            }
            // ERROR arrives on a BINDER thread: every client here connects through
            // SystemConnection, whose ITextToSpeechSessionCallback.onError calls
            // dispatchOnInit inline. Everything above is main-thread state
            // (`handled`, `failed`, the walk, the next constructor, the progress
            // line), so it is handed to the main looper -- inline when already there.
            val listener = TextToSpeech.OnInitListener { status ->
                if (android.os.Looper.getMainLooper().isCurrentThread) onInitMain(status)
                else mainHandler.post { onInitMain(status) }
            }

            scanFlow.update { it.copy(progress = ctx.getString(R.string.scan_progress, pkg, suffix)) }
            // A READY CLIENT THE SERVICE ALREADY HOLDS IS READ INSTEAD OF A NEW
            // ONE (owner, 2026-10-01; see EasyVoiceTtsService.liveClientFor).
            // cell[0] stays null, so release() never shuts the service's client
            // down; a retry (no voices) builds its own, exactly as before.
            val live = if (suffix == "(retry)") null else EasyVoiceTtsService.liveClientFor(pkg)
            if (live != null) {
                liveClient = live
                try {
                    engineCalls.execute {
                        var threw: String? = null
                        val voices = try { live.voices } catch (ex: Exception) {
                            threw = ex.toString()
                            EasyVoiceLogger.error(EasyVoiceLogger.TAG, ex.message ?: ""); null
                        }
                        mainHandler.post {
                            // A ready client of the service that answers nothing is
                            // dead (see EasyVoiceTtsService.onLiveClientFailed); told
                            // before this read retries with a fresh client, so that
                            // client's answer gives the engine's restore back.
                            if (voices == null) EasyVoiceTtsService.liveClientFailed(pkg, live)
                            applyRead(voices, threw = threw)
                        }
                    }
                } catch (ex: Exception) { applyRead(null) }
                return@startEngine
            }
            // THE CONSTRUCTOR IS GUARDED (2026-09-10): `new TextToSpeech(...)` reads
            // Settings.Secure, resolves the engine and binds it, so it can throw
            // when that engine is mid-update. The recovery is what the timeout
            // does: mark this engine failed and advance the walk.
            //
            // THE APPLICATION CONTEXT, NOT THE SCREEN (2026-09-24). Up to Android
            // 11 a TextToSpeech binds the engine with the context it is given; the
            // main screen scans with ITSELF as that context, so rotating the phone
            // or closing the screen mid-scan destroyed the Activity and unbound
            // every engine still being read ("has leaked ServiceConnection") -- the
            // scan then failed them and saved the lists without their voices. The
            // scan outlives the screen by design, so its clients hang off the
            // application.
            try {
                cell[0] = TextToSpeech(ctx.applicationContext, listener, pkg)
            } catch (ex: Exception) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "Error when initialize " + pkg + "\n" + ex.message)
                if (takeOver()) {
                    if (!retryOrFail("constructor threw")) scanNextEngine()
                }
            }
        }
        // An empty engine list -- a phone with no other TTS engine -- finalizes at
        // once. It used to index engines[0] and throw on the main thread.
        fun scanFirstEngine() {
            index = 0
            while (index < engines.size && isSelfEngine(engines[index].pkg)) index++
            if (index >= engines.size) {
                globalTimeoutHandler.removeCallbacks(globalTimeout)
                finalizeScan()
                return
            }
            walk.step { if (!finalized) startEngine("(3)") }
        }
        // THE ENGINE LIST IS THE PACKAGE MANAGER'S, ONCE (2026-09-30, owner: "koi
        // chijen double double nahin honi chahie"). A second list used to be
        // asked for first: a TextToSpeech bound to OUR OWN service, only to call
        // getEngines() -- which asks the package manager the same TTS-service
        // question getEngines(ctx) above already asked.
        // It cost a bind of Easy Voice on every open, and when it failed the
        // whole scan finalized having read no engine at all.
        scanFirstEngine()
    }
}
