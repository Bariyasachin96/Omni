package com.sachinbaria.easyvoice
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.startup.Initializer
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.IOException

// THE SETTINGS ARE JETPACK DATASTORE, AND ONLY DATASTORE (owner, 2026-10-07:
// "jo library behtarin hai vahi use karte hain, shared preferences nahin use
// karna"; 2026-10-08: "shared preferences, retry ... kuchh bhi purana nahin
// rakhna"). The library's own delegate makes the one DataStore for the process,
// in files/datastore/easy_voice_settings.preferences_pb, and a damaged file is
// replaced with an empty one by the library's ReplaceFileCorruptionHandler
// instead of crashing.
//
// THERE IS NO MIGRATION FROM THE OLD STORAGE ANY MORE. Every build since
// 2026-10-07 moved the old XML into this file on its first start and deleted
// it, so a phone that has run one of those builds has nothing left to move.
// A phone that jumps straight from an older build starts with default settings.
val Context.settingsStore: DataStore<Preferences> by preferencesDataStore(
    name = LangStore.SETTINGS_NAME,
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)
// THE SCAN RESULT HAS ITS OWN FILE (2026-12-25). It used to be one ~49 KB string value inside
// the settings file, so every settings write -- every onPause, every switch tap -- rewrote it:
// measured, 49,040 of the file's 49,075 bytes were the scan, and one setting change rewrote all
// of them (tools/verify/scanblob). The library's own delegate, a name of its own, the same
// corruption handler: DataStore's typed store per file, which is what the guide asks for when a
// value is a cache rather than a setting. See LangStore.migrateScan for the one move.
val Context.scanStore: DataStore<Preferences> by preferencesDataStore(
    name = LangStore.SCAN_NAME,
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)
// THE PRELOAD'S ENTRY POINT IS THE LIBRARY'S (androidx.startup, 2026-10-08).
// App Startup's InitializationProvider -- already in the APK for emoji2,
// lifecycle-process and profileinstaller -- creates this from its manifest entry
// as the process starts, before the TTS service's onCreate and before any
// screen, and it only starts LangStore.preload's background read. The class is
// the Initializer contract itself (a public no-argument constructor named in the
// manifest; startup-runtime's own R8 rules keep it), not a wrapper.
//
// THE LOG FILE IS SET HERE TOO (2026-12-11, found by running the Advanced tab
// with no TTS service: Share logs answered "No log file to share" with logging
// on). Only the service's onCreate set it, so in a process a SCREEN started --
// Easy Voice opened before the screen reader binds it, or not yet the phone's
// engine -- every line the screens and the scan logged was dropped, and Share
// logs found nothing. AutoTTS's logger is a lazily made singleton seeded by
// whichever of the screens or the service touches it first (c3.p.f(context));
// the process start is the earliest such moment, for every component.
class SettingsPreload : Initializer<Unit> {
    override fun create(context: Context) {
        EasyVoiceLogger.init(context)
        LangStore.preload(context)
        // A VOICE WHOSE DOWNLOAD FINISHED IS INSTALLED HERE, not by a screen or the
        // service (2026-12-24): this runs on every process start, whichever component
        // started it, so a phone where Easy Voice is not the engine -- no bind, no
        // service, no screen -- still installs it. Cheap when there is nothing staged:
        // one directory listing. PiperVoices.reconcile does the rest on its own thread.
        PiperVoices.reconcile(context)
    }
    override fun dependencies(): List<Class<out Initializer<*>>> = emptyList()
}
class LangEntry(
    @JvmField var displayName: String,
    iso3: String,
    @JvmField var speed: Int,
    @JvmField var volume: Int,
    @JvmField var pitch: Int,
    enginePkg: String,
    @JvmField var localeTag: String,
    @JvmField var variant: String
) {
    // The three fields the detector's language sets are built from. Writing
    // any of them moves LangStore.listVersion, so the per-utterance push can
    // tell "nothing changed" without walking the list (owner, 2026-10-01).
    // A setter rather than a bump at each call site: the list is edited from
    // the UI, the scan and the loaders, and a site that forgot would leave the
    // detector on old sets.
    //
    // Only while the entry IS in LangStore.languages (`attached`). A rebuild
    // fills a fresh list -- disabled from prefs, the engine from the stored
    // voice -- before replaceAll swaps it in, and those writes bumped the
    // version on every screen resume although replaceAll then found the
    // content identical; replaceAll alone decides for an entry it brings in.
    @Volatile @JvmField var attached = false
    var iso3: String = iso3
        set(value) { field = value; if (attached) LangStore.listVersion.incrementAndGet() }
    var enginePkg: String = enginePkg
        set(value) { field = value; if (attached) LangStore.listVersion.incrementAndGet() }
    var disabled: Boolean = false
        set(value) { field = value; if (attached) LangStore.listVersion.incrementAndGet() }
    @JvmField val enginePkgs: java.util.LinkedHashSet<String> = java.util.LinkedHashSet()
}
object LangStore {
    // The DataStore's name: files/datastore/easy_voice_settings.preferences_pb.
    // It is the name the settings have always had, so it stays.
    const val SETTINGS_NAME = "easy_voice_settings"
    // files/datastore/easy_voice_scan.preferences_pb: the saved scan, and nothing else.
    const val SCAN_NAME = "easy_voice_scan"
    // THE SETTINGS AS THEY ARE NOW: DataStore's own snapshot (data.first()). The
    // first call in a process reads the file; after that DataStore answers from
    // memory. The app reads its settings once into the statics and the screens
    // read on open, so this is never per utterance.
    //
    // A READ THAT FAILS IS HANDLED EXACTLY THE WAY THE LIBRARY SAYS, and nothing
    // more. The DataStore guide: "DataStore reads data from a file, IOExceptions
    // are thrown when an error occurs while reading data. You can handle these by
    // using the catch() Flow operator ... and emitting emptyPreferences()" -- any
    // other exception is rethrown. Without it the exception came out of this
    // call, and the service's onCreate reads here first, so one failed read was
    // a TTS service that could not start. (The read is not repeated: the guide
    // does not, and the next process reads the file afresh.)
    //
    // AND WHILE IT RUNS ON DEFAULTS IT WRITES NOTHING (`readFailed`). The statics
    // were loaded from those defaults; persisting them -- every onPause does --
    // would put defaults over the user's real settings the moment the file can
    // be read again. So a process that once could not read keeps its hands off
    // the file; the next process reads it afresh.
    @Volatile private var readFailed = false
    @JvmStatic
    fun prefs(ctx: Context): Preferences = runBlocking {
        ctx.applicationContext.settingsStore.data
            .catch { ex ->
                if (ex !is IOException) throw ex
                readFailed = true
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "settings could not be read -- using defaults, saving nothing: $ex")
                emit(emptyPreferences())
            }
            .first()
    }
    // READ AHEAD, OFF THE MAIN THREAD (2026-10-08): the guide's own advice for
    // code that reads DataStore synchronously -- start the read early and
    // asynchronously, so the blocking read later is answered from memory.
    // SettingsPreload (an androidx.startup Initializer) calls this as the
    // process starts, before the TTS service's onCreate or the first screen, so
    // opening the file and loading DataStore's and protobuf's classes overlap
    // with the rest of the start instead of waiting on the main thread. A
    // failure here is ignored: the synchronous read that follows meets it again
    // and handles it as above.
    //
    // THE SAVED SCAN COMES BACK WITH IT (owner, 2026-11-19: "Ram mein le jaane
    // layak"): the last scan's result -- engines, voice rows and every engine's
    // voices -- is read from the same file here, off the main thread
    // (EngineFinder.readMemory), and applied on the main thread
    // (EngineFinder.applyMemory), so the screens and the speaking path have it
    // before anything reads an engine. See ScanMemory, and ensureLoaded for the
    // screen that opens before the apply has run.
    private val preloads = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @JvmStatic
    fun preload(ctx: Context) {
        val app = ctx.applicationContext
        val read = preloads.async {
            try {
                val settings = app.settingsStore.data.first()
                val key = stringPreferencesKey(SCAN_MEMORY_KEY)
                // The move happens before the read, and the snapshot read above is the fallback:
                // after the migration the settings file no longer holds the key.
                migrateScan(app.settingsStore, app.scanStore, key)
                (app.scanStore.data.first()[key] ?: settings[key])?.let { EngineFinder.readMemory(app, it) }
            } catch (_: Throwable) { null }
        }
        preloaded = read
        preloads.launch { try { read.await()?.let { EngineFinder.applyMemoryLater(it) } } catch (_: Throwable) {} }
        // THE ANNOUNCEMENTS CHANNEL, BEFORE THE FIRST ANNOUNCEMENT (2026-12-24): on
        // this same background thread, so a process start pays nothing for it, and
        // so the channel is in system Settings from the first run rather than from
        // the developer's first message. See Announcements.ensureChannel.
        preloads.launch { try { Announcements.ensureChannel(app) } catch (_: Throwable) {} }
        // THE DOWNLOAD CHANNEL, FOR THE SAME REASON (2026-12-24): a voice's progress is
        // announced on Easy Voice's own channel now, not the downloader's (see
        // VoiceDownloadNotice), and a channel first created by a notification keeps
        // whatever importance it was first created with. Made here, on the same
        // background thread, so it is in the phone's Settings before the first download.
        preloads.launch { try { VoiceDownloadNotice.ensureChannel(app) } catch (_: Throwable) {} }
    }
    // This process's read of the saved scan, the one a screen waits for when it
    // opens before the read's apply has run (ensureLoaded). Set once per process
    // by the preload; a screen that finds none starts it.
    @Volatile private var preloaded: Deferred<EngineFinder.Restored?>? = null
    // THE ONE MOVE, IN THE ORDER IT HAS TO HAPPEN (2026-12-25). A phone that ran an earlier build
    // has the scan inside the settings file. Read it there, write it to the scan's own file, and
    // only THEN remove it from the settings file: the removal is the one write that still pays the
    // whole ~49 KB, and doing it before the copy lands would lose the scan outright. It is a plain
    // suspend function over two DataStores so tools/verify/scanblob can drive this exact body
    // against two real files.
    //   A DOWNGRADE FINDS NOTHING and rescans on first start: a slower first open, and the engine's
    //   default voice until the scan lands. Accepted, and written here so it is not rediscovered.
    @JvmStatic
    suspend fun migrateScan(settings: DataStore<Preferences>, scan: DataStore<Preferences>,
                            key: Preferences.Key<String>) {
        if (scan.data.first()[key] != null) return
        val old = settings.data.first()[key] ?: return
        scan.edit { it[key] = old }
        settings.edit { it.remove(key) }
    }
    private const val SCAN_MEMORY_KEY = "scan_memory"
    // True once the owner has moved the persistent-notification switch themselves. Its only job is to tell the
    // migration above apart from a value the old default wrote (2026-12-25, bug 3).
    const val NOTIFICATION_CHOSEN_KEY = "notification_switch_chosen"
    // Called by the persistent-notification switch, and only by it: the key is LangStore's business, not a screen's.
    @JvmStatic
    fun markNotificationChosen(ctx: Context) =
        writeLater(ctx) { it[booleanPreferencesKey(NOTIFICATION_CHOSEN_KEY)] = true }
    // The scan's result as ScanMemory writes it; queued like every write, and
    // WRITTEN ON THE QUEUE (owner, 2026-11-20: "jo bhi item mili hai sabhi fix
    // kar do"): the whole scan as JSON -- every voice of every engine, ~49 KB
    // for 550 voices -- and its comparison with the last text saved were built on
    // the main thread at every scan. `build` runs on the queue's own thread and
    // answers the text to save, or null for "nothing changed".
    @JvmStatic
    fun saveScanMemory(ctx: Context, build: () -> String?) {
        if (refusedAfterFailedRead(ctx)) return
        val app = ctx.applicationContext
        writes.launch {
            val text = build() ?: return@launch
            app.scanStore.edit { it[stringPreferencesKey(SCAN_MEMORY_KEY)] = text }
        }
    }

    // EVERY WRITE GOES THROUGH ONE QUEUE, so the file sees them in the order the
    // app made them (DataStore's edit {} is atomic per call; the queue orders the
    // calls). write() waits for its edit to reach the disk -- the screens' onPause
    // and the scan, where the next thing may be the process going away;
    // writeLater() does not -- the speaking path and a switch tap. A failed
    // write is logged, never thrown into the caller.
    private val writes = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1) +
        CoroutineExceptionHandler { _, ex -> EasyVoiceLogger.error(EasyVoiceLogger.TAG, "settings write failed: $ex") })
    @JvmStatic
    fun write(ctx: Context, block: (MutablePreferences) -> Unit) {
        if (refusedAfterFailedRead(ctx)) return
        val app = ctx.applicationContext
        try {
            runBlocking {
                writes.launch {
                    app.settingsStore.edit { prefs ->
                        block(prefs)
                    }
                }.join()
            }
        }
        catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "settings write failed: $ex") }
    }
    @JvmStatic
    fun writeLater(ctx: Context, block: (MutablePreferences) -> Unit) {
        if (refusedAfterFailedRead(ctx)) return
        val app = ctx.applicationContext
        writes.launch {
            app.settingsStore.edit { prefs ->
                block(prefs)
            }
        }
    }
    // A WRITE THAT WILL NOT HAPPEN IS SAID OUT LOUD, ONCE (2026-12-24). The refusal is
    // right - a process that could not read the settings file must not overwrite it - but
    // it was silent to the person: the screen had already moved the switch and the write
    // was dropped, so the change was heard to take and was gone after a restart. Once per
    // process, because every later tap is refused for the same reason.
    private fun refusedAfterFailedRead(ctx: Context?): Boolean {
        if (!readFailed) return false
        if (ctx != null) warnWriteRefused(ctx)
        EasyVoiceLogger.error(EasyVoiceLogger.TAG, "settings write skipped: this process could not read the settings file")
        return true
    }
    private val writeRefusalShown = java.util.concurrent.atomic.AtomicBoolean()
    private fun warnWriteRefused(ctx: Context) {
        if (!writeRefusalShown.compareAndSet(false, true)) return
        try {
            val app = ctx.applicationContext
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                try {
                    android.widget.Toast.makeText(app, app.getString(R.string.toast_settings_not_saved), android.widget.Toast.LENGTH_LONG).show()
                } catch (_: Throwable) { }
            }
        } catch (_: Throwable) { }
    }
    @JvmStatic val languages: java.util.ArrayList<LangEntry> = java.util.ArrayList()
    @JvmStatic var currentVoiceIso: String = ""
    @JvmStatic var currentVoiceRows: List<EngineFinder.ScanVoice?> = emptyList()
    // True only once the user has PICKED a voice for currentVoiceIso on this
    // screen (VoiceRows.moveToFront). VoiceRows.load clears it.
    @JvmStatic var currentVoiceChosen: Boolean = false
    @JvmStatic
    fun loadLanguages(settings: Preferences) {
        val parsed = parseLanguages(settings)
        // THE OTHER SILENT WRITER: this replaces the whole list with what the file holds, so it can take the list
        // back to an earlier state without a word (run 51918838233 lost eng to something between two log lines).
        EasyVoiceLogger.info(EasyVoiceLogger.TAG, "loadLanguages: " + parsed.size + " stored, enabled " +
            parsed.count { !it.disabled } + " of them")
        replaceAll(parsed)
    }
    // The stored list, parsed and nothing else: loadLanguages puts it in memory,
    // CheckVoiceData only reads it (2026-11-21).
    fun parseLanguages(settings: Preferences): ArrayList<LangEntry> {
        val parsed = ArrayList<LangEntry>()
        // e0() reads language_0 upward and stops at the FIRST empty key. There
        // is no cap and no tolerance for a gap, and three things that were here
        // instead are gone, because none of them is AutoTTS's and two were
        // doing real damage:
        //
        //   while (index < 64)   -- a device with more than 64 scanned
        //     languages lost every one past the 64th. The service reads this
        //     list, so engineFor, n.n() and the detect sets all missed them,
        //     and the next persistLanguages wrote the truncated list back.
        //   emptyRun < 8         -- reading past the terminator to tolerate a
        //     gap that persistLanguages never leaves. When the list SHRANK the
        //     stale keys of the longer one were still there, and this read
        //     them back in.
        //   two "keep the previous state" early returns -- e0 always clears and
        //     replaces, even with nothing parsed.
        var index = 0
        while (true) {
            val iso = settings[stringPreferencesKey("language_$index")] ?: ""
            if (iso.isEmpty()) break
            val speed = settings[intPreferencesKey(iso + "_speed")] ?: 100
            val pitch = settings[intPreferencesKey(iso + "_pitch")] ?: 100
            val volume = settings[intPreferencesKey(iso + "_volume")] ?: 100
            val variant = settings[stringPreferencesKey(iso + "_variant")] ?: "*Default"
            val stored = settings[stringPreferencesKey(iso)] ?: ""
            var engine = ""
            var locale = ""
            if (stored.isNotEmpty()) {
                val parts = stored.split("#")
                if (parts.size >= 2) { engine = parts[0]; locale = parts[1] }
            }
            val entry = LangEntry("", iso, speed, volume, pitch, engine, locale, variant)
            entry.disabled = settings[booleanPreferencesKey(iso + "_disabled")] ?: false
            parsed.add(entry)
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " - " + iso + " " + engine + " " + locale + " " + variant }
            index++
        }
        return parsed
    }
    // THE ONE WAY THE LIST IS EVER REPLACED (2026-09-10), and it exists because
    // every writer skipped the monitor that every reader takes.
    //
    // `languages` is a shared static and the app is ONE process, so the settings
    // screens on the main thread, the synthesis thread inside
    // reloadLanguagesIfMissing, and Android's BINDER threads inside onGetVoices
    // / onIsValidVoiceName / onIsLanguageAvailable all reach it. Those three
    // engine-facing overrides go through availableLanguages, which walks by
    // index under synchronized(languages) precisely so a rebuild cannot tear the
    // walk -- but `clear()` followed by `addAll()` was written bare at all five
    // sites, so the writer never took the lock the readers were waiting on. A
    // clear() landing between a reader's size read and its get() is not a lost
    // element, it is IndexOutOfBoundsException thrown inside a binder call.
    //
    // AutoTTS does NOT have this hole at the site that matters. Its P() is
    //     synchronized (c3.n.c) { if (!w || c.isEmpty()) { log(...); e0(); } }
    // i.e. it holds the list monitor ACROSS the loader, so e0's own clear and
    // refill are inside it. Ours moved the reload out of that monitor on purpose
    // -- holding it across loadLanguages would take `this` while holding
    // `languages`, and onLoadLanguage takes them the other way round -- so this
    // is our refactor's hole, not AutoTTS's, the same split as
    // releaseWaitWithoutSpeaking and the double scan.
    //
    // The list is BUILT outside the monitor and only the swap is inside it, so
    // nothing else is ever taken while holding it: `languages` stays the leaf
    // lock every order already recorded in this project depends on.
    @JvmStatic
    fun replaceAll(fresh: List<LangEntry>) {
        // THE ONE PLACE THE LIST IS REPLACED, SO EVERY REPLACEMENT SAYS SO (2026-12-26). Run 51919828836: eng was
        // on at the seed (08:18:51.843) and off at the check (08:18:55.748) with NO rebuild and NO loadLanguages line
        // between them - so the list was replaced by a caller neither of those lines covers, or it was not replaced
        // at all and something else moved the flag. This line answers which, for every caller there will ever be.
        EasyVoiceLogger.info(EasyVoiceLogger.TAG, "replaceAll: " + fresh.size + " entries, enabled " +
            fresh.count { !it.disabled } + ", version " + listVersion.get() + ", list " + System.identityHashCode(languages))
        listBuiltFrom = null
        languagesKnown = true
        val changed = synchronized(languages) {
            val differs = !sameDerivedContent(languages, fresh)
            for (entry in languages) entry.attached = false
            languages.clear()
            languages.addAll(fresh)
            for (entry in fresh) entry.attached = true
            // The index describes the entries it was built from; these are new.
            index = null
            differs
        }
        // ONLY WHEN WHAT THE VERSION GUARDS ACTUALLY CHANGED (owner, 2026-10-01).
        // Every screen resume rebuilds the list from the same scan, and bumping
        // anyway threw away the service's detect sets and its onGetVoices list
        // for nothing. Everything keyed on the version is derived from iso3,
        // the engine package(s) and disabled, in list order -- exactly what
        // sameDerivedContent compares.
        if (changed) listVersion.incrementAndGet()
    }
    private fun sameDerivedContent(old: List<LangEntry>, fresh: List<LangEntry>): Boolean {
        if (old.size != fresh.size) return false
        for (index in old.indices) {
            val one = old[index]; val other = fresh[index]
            if (one.iso3 != other.iso3 || one.enginePkg != other.enginePkg || one.disabled != other.disabled ||
                one.enginePkgs != other.enginePkgs) return false
        }
        return true
    }
    // Moves whenever the list is replaced or an entry's iso3, engine or
    // disabled flag is written (LangEntry's setters). Only ever compared for
    // equality, so a lost race between two writers still leaves it changed.
    @JvmField val listVersion = java.util.concurrent.atomic.AtomicLong()
    // THE LANGUAGE LIST IS BUILT WHEN WHAT IT IS BUILT FROM CHANGES, NOT PER SCREEN
    // (owner, 2026-11-20: "Ram mein ... vah Charon chijon kar do"). Every return to
    // the main screen, every visit to the System voice configuration tab, every
    // Voice setup, Languages and Mode settings screen rebuilt the whole list from
    // the scan and the stored settings -- after a save the screen waited for --
    // and threw the language index away, although the list in memory already was
    // that list. It is ONE list now, every language of the scan for the mode, kept
    // in memory; the screens that show only the selected languages filter it
    // (voiceView), where the list used to be rebuilt as a second, shorter list.
    //
    // It is rebuilt only when one of its inputs changed: the scan applied (a new
    // list object, so compared by identity), the reading mode, the languages the
    // mode needs (requiredLangs), Google mode's built-in engine, and the phone's
    // language -- the names (languageNames, by the DISPLAY locale) and their order
    // (the Collator, by the default locale) come from it. Any other way the list
    // is replaced (the service's loadLanguages) forgets this, so the next screen
    // builds it again.
    //
    // A rebuild reads every language's settings from the stored copy, so the list
    // in memory is saved first, WAITING: the write queue is one at a time and in
    // order, so this also lands every save still queued (taps, a screen's leave)
    // before the read. That wait is on this rare path only.
    private data class ListInputs(
        val voices: List<EngineFinder.ScanVoice>,
        val modeInt: Int,
        val required: List<String>,
        val builtIn: String,
        val displayLocale: String,
        val defaultLocale: String
    )
    @Volatile private var listBuiltFrom: ListInputs? = null
    // The mark seedIfNeverConfigured leaves so it runs at most once on a phone.
    private const val SEEDED_KEY = "languages_seeded"
    // A PHONE THAT HAS NEVER BEEN SET UP SPEAKS ITS OWN LANGUAGE (2026-12-26). THE DEFECT THIS EXISTS FOR:
    // rebuildFromScan starts every language CLEARED (the owner asked for that on the screen, 2026-11-04: the
    // Languages screen used to open with all ~137 boxes ticked), and `available` in loadPlan is
    // "some entry for this code is not disabled". So a list that was never touched by a person refuses EVERY
    // language, and an engine installed and chosen before its screen was ever opened answers "not supported" to
    // everything - run 51910364993 on API 36, after the scan had found 70 languages. Seeding the list from the
    // scan is not enough on its own: seeding the KNOWN set is not ENABLING a voice.
    // ONCE PER PHONE, AND THE MARK IS WRITTEN HERE AND NOWHERE ELSE. "Nothing has ever been saved" cannot be read
    // off the stored list: rebuildFromScan WRITES a `_disabled = true` flag for every language it builds whose
    // stored flag is missing, so the first build of a list leaves a phone that has made no choice looking exactly
    // like a phone whose owner ticked everything off. `language_0` is no better - an internal persist writes it
    // too, including the empty-list terminator - so a detector built on it is already closed by the time the
    // engine asks (EngineFinder calls ensureList the moment a scan lands, before any client speaks).
    // So the seed leaves its own mark: it runs when that mark is absent, writes it, and never runs again. A person
    // who then turns every language off keeps them off, and nothing is resurrected on a later start.
    // IT RECORDS THE DECISION, NOT THE STATE - that is the whole reason it works. "Nobody has ever decided" and
    // "somebody decided nothing" are the same bytes in the stored list, so a check on the list cannot tell them
    // apart, and both detectors that tried to were wrong. Do not simplify this back into a check on the list.
    // THE ONE PATH THAT CAN STILL TURN A CLEARED LANGUAGE BACK ON IS THE LOADER, not this: rebuildFromScan enables
    // what the reading mode REQUIRES as it fills a fresh list (see `required.contains` below), and writes that
    // flag. That is the owner's design - the mode cannot run without them - and it only fires when the list is
    // rebuilt (a new scan, a mode change), never on a plain restart.
    // Returns how many languages it enabled, or -1 when it did NOT DECIDE (already seeded, or no scan yet). The
    // difference matters to the caller: a decided seed has just built the list this process should serve, and a
    // caller that then reloads from prefs replaces it with a list whose flags were written asynchronously and may
    // not be there yet - which is exactly how run 51917971767 lost the language 3 s after the seed turned it on.
    @JvmStatic
    fun seedIfNeverConfigured(ctx: Context, modeInt: Int, settings: Preferences): Int {
        if (settings[booleanPreferencesKey(SEEDED_KEY)] == true) return -1
        ensureList(ctx, modeInt)
        if (synchronized(languages) { languages.isEmpty() }) return -1
        val wanted = HashSet<String>()
        // NOT `for (locale in LocaleList.getDefault())`: LocaleList is not Iterable - the platform gives size() and
        // get() and nothing else - so that loop cannot compile, however right the intent reads. The app-compile
        // gate refused it in seconds on 8a7b7904, which is the gate doing its job: the real platform is stricter
        // than the world the code was written against.
        val device = android.os.LocaleList.getDefault()
        for (i in 0 until device.size()) {
            val iso = EngineFinder.iso3Of(device[i]).lowercase()
            if (iso.isNotEmpty() && iso != "zxx") wanted.add(iso)
        }
        for (code in requiredLangs(modeInt, EasyVoiceTtsService.autoLang, EasyVoiceTtsService.dualLang,
                EasyVoiceTtsService.mixLatinLang, EasyVoiceTtsService.mixNonLatinLang))
            if (code.isNotEmpty()) wanted.add(code.lowercase())
        // THROUGH setLanguageOn, NOT BY CLEARING THE FLAG HERE (invariant #62): a language is off through two
        // carriers - `disabled` and the "Disable" sentinel in enginePkg - and an ON path that clears only the
        // first leaves a language that never speaks again. The check that enforces that went red on the first
        // version of this function, which is the check doing its job.
        // WHAT THE DEVICE SAID, AND WHAT THE LIST HELD FOR IT, IN ONE LINE (2026-12-26). Run 51916849636 came back
        // "seeded 70 ... enabled 0": the list was there, the seed ran, and nothing was turned on. Two different
        // bugs look exactly like that from outside - the device's own languages came back empty (so nothing was
        // asked for), or they came back as codes the list has no entry for - and only the data says which. This is
        // the line that answers it next time instead of another run.
        val deviceTags = StringBuilder()
        for (i in 0 until device.size()) { if (i > 0) deviceTags.append(','); deviceTags.append(device[i].toLanguageTag()) }
        val perCode = StringBuilder()
        for (iso in wanted) {
            val held = synchronized(languages) { languages.count { it.iso3.equals(iso, true) } }
            val off = synchronized(languages) { languages.count { it.iso3.equals(iso, true) && it.disabled } }
            if (perCode.isNotEmpty()) perCode.append(' ')
            perCode.append(iso).append(':').append(held).append('/').append(off)
        }
        EasyVoiceLogger.info(EasyVoiceLogger.TAG, "seed: device=[" + deviceTags + "] wanted=[" +
            wanted.joinToString(",") + "] code:held/off=[" + perCode + "]")
        var enabled = 0
        for (iso in wanted) {
            val wasOff = synchronized(languages) { languages.any { it.iso3.equals(iso, true) && it.disabled } }
            if (!wasOff) continue
            setLanguageOn(iso)
            enabled++
        }
        // THE CHOICE IS WRITTEN AS THE FLAGS rebuildFromScan READS BACK (2026-12-26). Enabling in memory alone is
        // not enough: a rebuild replaces every entry with `storedDisabled ?: true`, so a language this phone needs
        // can be cleared again by the next scan and the marker then stops the seed from ever restoring it. Writing
        // the flag is how the app remembers a choice everywhere else.
        val keepOn = synchronized(languages) { languages.filter { e -> wanted.contains(e.iso3.lowercase()) && !e.disabled }.map { it.iso3 } }
        if (keepOn.isNotEmpty()) write(ctx) { ed -> for (iso in keepOn) ed[booleanPreferencesKey(iso + "_disabled")] = false }
        // THE MARK, BEFORE THE LIST: written even when nothing was enabled (the phone speaks a language the scan
        // does not list), because the decision has been made either way and a second attempt would only repeat it.
        write(ctx) { it[booleanPreferencesKey(SEEDED_KEY)] = true }
        if (enabled > 0) persistLanguages(ctx)
        return enabled
    }

    @JvmStatic
    fun ensureList(ctx: Context, modeInt: Int) {
        val inputs = ListInputs(
            EngineFinder.lastScanVoices,
            modeInt,
            requiredLangs(modeInt, EasyVoiceTtsService.autoLang, EasyVoiceTtsService.dualLang,
                EasyVoiceTtsService.mixLatinLang, EasyVoiceTtsService.mixNonLatinLang),
            if (modeInt == 3) EngineFinder.builtInEngine else "",
            java.util.Locale.getDefault(java.util.Locale.Category.DISPLAY).toLanguageTag(),
            java.util.Locale.getDefault().toLanguageTag()
        )
        // Nothing to build from yet: no scan has been applied or restored in this
        // process (a screen brought back straight after the process was ended,
        // before the saved scan is read). The list loaded from the stored copy
        // stays, and nothing is written -- a rebuild here would be an empty list
        // saved over the stored one.
        val nothingKnown = inputs.voices.isEmpty() && EngineFinder.scanState.value.applied == 0
        val built = listBuiltFrom
        if (!nothingKnown && (built == null || built.voices !== inputs.voices || built != inputs)) {
            persistLanguages(ctx)
            replaceAll(rebuildFromScan(ctx, false, modeInt, inputs.required, inputs.voices))
            listBuiltFrom = inputs
            persistLanguages(ctx, later = true)
        }
        // Told every time, as every rebuild told it: a language selected or
        // disabled since (Languages screen, the configuration menu) changes the
        // detector's hints, and they reach the native core only here (s0(), see
        // pushLanguageSets). An unchanged set of hints costs no call. The scan's
        // own rebuild is told here too, which is AutoTTS's shape (it pushes in
        // the same block as its post-scan rebuild, NewSettingsActivity:483); the
        // scan therefore no longer pushes a second time after calling this.
        EasyVoiceTtsService.pushLanguageSets()
    }
    // What the System voice configuration tab and Voice setup show, in list order:
    // the selected languages (Google mode: those the built-in engine speaks); in
    // Dual languages mode the two it reads, English and the dual language. The
    // index a row has here is the `lang_index` Voice setup is opened with. One
    // definition for the labels, the engines and the entries, where three walks
    // used to repeat it. Mode 0 ("none") is not reachable from the screens; it
    // keeps what its enabled-only list gave.
    @JvmStatic
    fun voiceView(modeInt: Int): List<LangEntry> = synchronized(languages) {
        val builtIn = EngineFinder.builtInEngine
        val dual = EasyVoiceTtsService.dualLang
        val out = ArrayList<LangEntry>()
        var position = 0
        while (position < languages.size) {
            val entry = languages[position]
            position++
            val dualPair = entry.iso3.equals("eng", true) || entry.iso3.equals(dual, true)
            val shown = when (modeInt) {
                2, 4, 5 -> !entry.disabled
                3 -> !entry.disabled && entry.enginePkgs.contains(builtIn)
                1 -> dualPair
                else -> dualPair && !entry.disabled
            }
            if (shown) out.add(entry)
        }
        out
    }
    @JvmStatic
    fun voiceEntryAt(modeInt: Int, position: Int): LangEntry? = voiceView(modeInt).getOrNull(position)
    // THE LANGUAGE LIST, INDEXED IN MEMORY (owner, 2026-11-19: "Ram mein le jaane
    // layak ... application ko aur fast"). Every lookup -- a language's engine,
    // locale, variant and sliders, whether a language is available, the voice a
    // load wants -- walked the whole list under its monitor, several times per
    // utterance and two or three times per screen-reader language change. Now
    // each is a map read: the entries of every language code in list order, the
    // first position of every code, and the entries set up on every engine.
    // Built under the same monitor the first time a lookup needs it after the
    // list was replaced (replaceAll drops it) or a code, engine or disabled flag
    // was written (listVersion moves; the version is read BEFORE building, so a
    // write during the build only costs one more build). Every other field --
    // sliders, locale, variant -- is read from the entry itself, as the walks
    // read it, so an edit is seen at once. Each lookup keeps its own rule (the
    // first entry of the code, or the first with a usable engine);
    // tools/verify/langstore checks every one against the walks it replaced.
    private class Index(@JvmField val version: Long, @JvmField val byIso3: HashMap<String, ArrayList<LangEntry>>, @JvmField val firstAt: HashMap<String, Int>, @JvmField val byEngine: HashMap<String, ArrayList<LangEntry>>)
    // Guarded by `languages`, like the list it describes.
    private var index: Index? = null
    private fun indexed(): Index {
        val version = listVersion.get()
        index?.let { if (it.version == version) return it }
        val byIso3 = HashMap<String, ArrayList<LangEntry>>()
        val firstAt = HashMap<String, Int>()
        val byEngine = HashMap<String, ArrayList<LangEntry>>()
        for (position in 0 until languages.size) {
            val entry = languages[position]
            byIso3.getOrPut(entry.iso3) { ArrayList(1) }.add(entry)
            if (!firstAt.containsKey(entry.iso3)) firstAt[entry.iso3] = position
            byEngine.getOrPut(entry.enginePkg) { ArrayList() }.add(entry)
        }
        return Index(version, byIso3, firstAt, byEngine).also { index = it }
    }
    // An entry a voice can be loaded from: an engine set, not "Disable", not disabled.
    private fun usable(entry: LangEntry): Boolean =
        !(entry.enginePkg.isEmpty() || entry.enginePkg.equals("disable", true) || entry.disabled)
    // The first entry set up on this engine (normalised package) with exactly
    // this locale tag: its variant, or null.
    @JvmStatic
    fun variantForEngineLocale(enginePkg: String, localeTag: String): String? = synchronized(languages) {
        indexed().byEngine[enginePkg]?.firstOrNull { it.localeTag == localeTag }?.variant
    }
    // The languages set up on one engine, in list order (a copy, read outside
    // the lock): loadVoiceDedicated's search for a variant (owner, 2026-11-20).
    @JvmStatic
    fun entriesOnEngine(enginePkg: String): List<LangEntry> = synchronized(languages) {
        indexed().byEngine[enginePkg]?.toList() ?: emptyList()
    }
    // THE DISK WRITE HAPPENS OUTSIDE THE LIST MONITOR (owner, 2026-10-01).
    // `languages` is the leaf lock the service's binder and synthesis threads
    // take on every utterance (engineFor, voiceParamsFor, onGetVoices), and
    // edit(commit = true) is a SYNCHRONOUS write to flash. Holding the monitor
    // across it made the next utterance wait for the settings screen's onPause
    // write. The values are copied under the monitor and written after it, in
    // the same order, so the file is byte for byte what it was
    // (tools/verify/persist/run.sh).
    private class Persisted(val iso3: String, val speed: Int, val volume: Int, val pitch: Int, val variant: String, val disabled: Boolean)
    private fun snapshot(): List<Persisted> = synchronized(languages) {
        val out = ArrayList<Persisted>(languages.size)
        var index = 0
        while (index < languages.size) {
            val entry = languages[index]; index++
            out.add(Persisted(entry.iso3, entry.speed, entry.volume, entry.pitch, entry.variant, entry.disabled))
        }
        out
    }
    // `later`: a tap or a screen opening, where nothing reads these keys back
    // before the next waiting write -- and every write goes through the one
    // queue, so that write (the screen's onPause, a rebuild's own persist) runs
    // after this one has (owner, 2026-11-11: "language setting mein bhi thodi
    // si speed nahin hai"). A waiting write is a whole-file rewrite and an fsync
    // on the main thread: 2.7 ms median, 8.4 ms p90 for one changed flag on a
    // desktop with the real DataStore 1.3.0 (a phone's flash is slower), on
    // every tick of the Languages list.
    // NO LIST IN THIS PROCESS, NOTHING TO WRITE (2026-12-16). Only the service
    // loads the stored list (loadLanguages) and only a screen with a scan known
    // builds one (ensureList); a process a SCREEN started holds an empty list
    // until then. Writing it made language_0 the terminator: the main screen left
    // while no scan was known yet (no saved scan, the scanning page showing), or a
    // screen brought back straight after the process ended, emptied the stored
    // list, and the next service start had no language at all -- every utterance
    // silent until a scan rebuilt it. Measured by a round-trip test: 20 of 20
    // such restarts lost all 12 languages; 0 with this guard. The engine and voice
    // lists have had the same guard since 2026-09-23 (enginesToWrite).
    @Volatile private var languagesKnown = false
    @JvmStatic
    fun persistLanguages(ctx: Context, later: Boolean = false) {
        if (!languagesKnown) return
        val list = snapshot()
        if (later) writeLater(ctx) { putLanguages(it, list) } else write(ctx) { putLanguages(it, list) }
    }
    private fun putLanguages(editor: MutablePreferences, list: List<Persisted>) {
        for (index in list.indices) {
            val entry = list[index]
            editor[stringPreferencesKey("language_$index")] = entry.iso3
            editor[intPreferencesKey(entry.iso3 + "_speed")] = entry.speed
            editor[intPreferencesKey(entry.iso3 + "_volume")] = entry.volume
            editor[intPreferencesKey(entry.iso3 + "_pitch")] = entry.pitch
            editor[stringPreferencesKey(entry.iso3 + "_variant")] = entry.variant
        }
        editor[stringPreferencesKey("language_${list.size}")] = ""
    }
    // Everything "set up" means for one language, undone: the chosen voice, the
    // variant and the three sliders, in memory AND in prefs. The stored keys
    // have to be removed rather than just blanked, because rebuildFromScan
    // reads them straight back in.
    // `later`: see persistLanguages.
    @JvmStatic
    fun clearConfiguration(ctx: Context, entry: LangEntry, later: Boolean = false) {
        entry.enginePkg = ""
        entry.localeTag = ""
        entry.variant = "*Default"
        entry.speed = 100
        entry.volume = 100
        entry.pitch = 100
        val iso3 = entry.iso3
        val put: (MutablePreferences) -> Unit = {
            it.remove(stringPreferencesKey(iso3))
            it.remove(intPreferencesKey(iso3 + "_speed"))
            it.remove(intPreferencesKey(iso3 + "_volume"))
            it.remove(intPreferencesKey(iso3 + "_pitch"))
            it.remove(stringPreferencesKey(iso3 + "_variant"))
        }
        if (later) writeLater(ctx) { put(it) } else write(ctx) { put(it) }
    }
    // `later`: see persistLanguages.
    @JvmStatic
    fun persistDisabled(ctx: Context, later: Boolean = false) {
        val list = snapshot()
        val put: (MutablePreferences) -> Unit = {
            var index = 0
            while (index < list.size) { val entry = list[index]; index++; it[booleanPreferencesKey(entry.iso3 + "_disabled")] = entry.disabled }
        }
        if (later) writeLater(ctx) { put(it) } else write(ctx) { put(it) }
    }
    @JvmStatic
    fun requiredLangs(modeInt: Int, autoLang: String, dualLang: String, mixLatin: String, mixNonLatin: String): ArrayList<String> {
        val out = ArrayList<String>()
        when (modeInt) {
            1 -> { out.add(dualLang); out.add("eng") }
            2, 3 -> { out.add(autoLang); return out }
            4, 5 -> { out.add(mixLatin); out.add(mixNonLatin) }
            else -> return out
        }
        if (EasyVoiceTtsService.numberModeInt == 3) out.add(EasyVoiceTtsService.numberSpecificLang)
        if (EasyVoiceTtsService.punctuationModeInt == 3) out.add(EasyVoiceTtsService.puncSpecificLang)
        if (EasyVoiceTtsService.emojiModeInt == 3) out.add(EasyVoiceTtsService.emojiSpecificLang)
        return out
    }
    // SORTED BY THE COLLATOR'S OWN KEYS (owner, 2026-11-19: "manual code likhane
    // ki jarurat nahin hai ... library ke hisab se"). Each name used to be folded
    // by hand first -- NFD, then every combining mark (\p{M}) removed -- and the
    // folds compared with the Collator. A Collator already compares accents and
    // case only where the base letters tie, so for English, French, Spanish,
    // German, Arabic, Japanese and Chinese names the fold changed nothing
    // (measured with ICU4J 79.1, the library behind Android's own Collator: 0 of
    // 184 language names moved). Everywhere else it was wrong: \p{M} includes the
    // Indic vowel signs and the virama, so Hindi, Gujarati, Marathi, Bengali,
    // Tamil and Telugu names were sorted as if their matras were not there (117 to
    // 126 of 184 names out of place), and it turned Russian й into и and Swedish
    // ä/ö, Polish ó and Turkish İ into the letters those languages sort them apart
    // from (4 to 26 names each, Urdu too). A CollationKey is the library's own way
    // to compare each name once, which is what the 2026-10-01 fold-once change
    // did by hand; the sort is stable, as before (tools/verify/sortkeys/run.sh).
    @JvmStatic
    fun <T> sortedByName(items: Collection<T>, name: (T) -> String): List<T> {
        val collator = java.text.Collator.getInstance()
        return items.map { Pair(collator.getCollationKey(name(it)), it) }.sortedBy { it.first }.map { it.second }
    }
    // Three-letter code -> the platform's own two-letter code for it
    // (Locale.getISOLanguages), so a language's row has one name whichever engine
    // spelled it: zho -> zh, deu -> de, nob -> nb. A code with no two-letter form
    // (fil, yue, haw ...) is not in it.
    private val twoLetterOf: Map<String, String> by lazy {
        val map = HashMap<String, String>(256)
        for (iso2 in java.util.Locale.getISOLanguages()) {
            val iso3 = try { localeOf(iso2).isO3Language } catch (_: Exception) { "" }
            if (iso3.isNotEmpty() && !map.containsKey(iso3)) map[iso3] = iso2
        }
        map
    }
    // The name a language's row shows: the display name of its two-letter code
    // when it has one, else the voice's own. For a voice that already uses the
    // two-letter code (every Google voice) this is exactly the name it had.
    @JvmStatic
    fun languageListName(locale: java.util.Locale, iso3: String): String {
        val iso2 = twoLetterOf[iso3]
        if (iso2 != null && !iso2.equals(locale.language, true)) {
            val name = try { languageName(localeOf(iso2)) } catch (_: Exception) { "" }
            if (name.isNotEmpty() && !name.equals(iso2, true)) return name
        }
        return languageName(locale)
    }
    // A LANGUAGE'S AND A COUNTRY'S NAME IN THE PHONE'S LANGUAGE, AS A LIST OR A MENU
    // SHOWS IT (owner, 2026-11-20: "aur bhi aise classes ... sab kuchh kar do").
    // Locale.getDisplayLanguage() is ICU's display name with no context -- read in
    // libcore: Locale.getDisplayLanguage -> com.android.icu.util.LocaleNative ->
    // ICU getDisplayLanguage on the two BCP 47 tags, after answering the code
    // itself for "" and for a code BCP 47 cannot hold. Where the phone's language
    // writes language names in lower case inside a sentence, that is the name it
    // gave -- French "anglais", Spanish "inglés", Russian "английский" -- at the head
    // of every row. ICU's LocaleDisplayNames, told the name is an item of a list or
    // a menu (DisplayContext.CAPITALIZATION_FOR_UI_LIST_OR_MENU), applies the
    // language's own CLDR rule for that place: "Anglais", "Inglés", "Английский".
    // Measured with ICU4J 79.1 over 305 codes in 906 phone languages
    // (tools/verify/langnames): 239,084 names identical, 37,246 differ in their
    // capitals only (cs da es fi fr hr it kgp pt ru sk sv uk yrl), none otherwise;
    // country names identical everywhere (231,030). One LocaleDisplayNames per phone
    // language, kept with the names table below.
    // The same answers as libcore's for what is not a name: "" for no code, and the
    // code itself for one BCP 47 cannot hold (a language of other than two or
    // three letters, "und"; a region of other than two letters or three digits).
    // The language subtag alone is named, as the row it names is keyed by it: the
    // JDK's old spelling of Nynorsk, Locale("no", "NO", "NY"), is BCP 47 "nn-NO",
    // and getDisplayLanguage() called it Norwegian Nynorsk in the row "nor"
    // (tools/verify/rebuild found it; the table above is per language subtag).
    @JvmStatic
    fun languageName(locale: java.util.Locale): String {
        val code = locale.language
        if (code.isEmpty()) return ""
        val language = android.icu.util.ULocale.forLanguageTag(localeOf(code).toLanguageTag()).language
        if (code.length !in 2..3 || !code.all { it in 'a'..'z' || it in 'A'..'Z' } || language.isEmpty() || language == "und") return code
        return namesTable().third.languageDisplayName(language)
    }
    @JvmStatic
    fun countryName(country: String): String = when {
        country.isEmpty() -> ""
        !(country.length == 2 && country.all { it in 'a'..'z' || it in 'A'..'Z' }) && !(country.length == 3 && country.all { it in '0'..'9' }) -> country
        else -> namesTable().third.regionDisplayName(country.uppercase(java.util.Locale.ROOT))
    }
    // A LANGUAGE'S NAMES, KEPT IN MEMORY PER PHONE LANGUAGE (owner, 2026-11-19:
    // "Ram mein le jaane layak ... application ko aur fast"). What a list needs
    // of a voice's language -- the voice's own display name, its three-letter
    // code, and the name the language's row shows -- depends only on the
    // locale's language subtag and on the phone's language. Every rebuild (each
    // open of the Configuration tab, the Languages screen and Voice setup) and
    // every scan asked the locale data for them again: two display names and a
    // code per language, some 150 languages. Now each subtag is worked out once
    // for the phone's language and kept for the process; when the phone's
    // language changes (it changes every name), the table starts afresh.
    // getDisplayLanguage() names in the DISPLAY category's default locale, so
    // that is the key (tools/verify/rebuild runs under four default locales).
    class LanguageNames(@JvmField val shown: String, @JvmField val iso3: String, @JvmField val listName: String)
    // The phone's language, its names so far, and its LocaleDisplayNames.
    @Volatile private var namesTable: Triple<String, java.util.concurrent.ConcurrentHashMap<String, LanguageNames>,
        android.icu.text.LocaleDisplayNames>? = null
    private fun namesTable(): Triple<String, java.util.concurrent.ConcurrentHashMap<String, LanguageNames>, android.icu.text.LocaleDisplayNames> {
        val phone = java.util.Locale.getDefault(java.util.Locale.Category.DISPLAY).toLanguageTag()
        var table = namesTable
        if (table == null || table.first != phone) {
            table = Triple(phone, java.util.concurrent.ConcurrentHashMap(), android.icu.text.LocaleDisplayNames.getInstance(
                android.icu.util.ULocale.forLanguageTag(phone), android.icu.text.DisplayContext.CAPITALIZATION_FOR_UI_LIST_OR_MENU))
            namesTable = table
        }
        return table
    }
    @JvmStatic
    fun languageNames(locale: java.util.Locale): LanguageNames =
        namesTable().second.computeIfAbsent(locale.language) {
            val code = EngineFinder.iso3Of(locale)
            LanguageNames(languageName(locale), code, languageListName(locale, code))
        }
    @JvmStatic
    @Synchronized
    fun rebuildFromScan(ctx: Context, onlyEnabled: Boolean, modeInt: Int, required: List<String>,
                        voices: List<EngineFinder.ScanVoice>): ArrayList<LangEntry> {
        // LESS WORK PER VOICE, SAME LIST (owner, 2026-10-01). This runs over
        // every scanned voice -- hundreds -- each time the Configuration tab,
        // the Languages screen or Voice setup builds its list, and it did three
        // things per voice that grow with the list: an ArrayList.contains over
        // every name seen so far, a walk of `out` for the language's first entry,
        // and a fresh display-name and ISO lookup although both depend only on
        // the locale's language subtag. A HashSet answers the same "seen?", a
        // map remembers the first entry of each iso3 as it is added (the walk's
        // answer: the FIRST entry with that iso3, compared ignoring case), and
        // the names come from languageNames, worked out once per language for
        // the phone's language (2026-11-19). Same entries, same order
        // (tools/verify/rebuild/run.sh).
        //
        // ONE ROW PER LANGUAGE (owner, 2026-11-04: "Chinese language select Nahin
        // ho rahi ... jahan jahan per bhi problem ... Sabhi language"). Every
        // setting of a language is keyed by its three-letter code -- "zho_disabled",
        // "zho" (its voice), "zho_speed" -- but the list was de-duplicated by the
        // DISPLAY NAME alone, and one code can arrive under several names: Google
        // lists Mandarin as zh_CN ("Chinese"), an engine that keys its voices with
        // three letters lists zho_CHN (Android names that "zho") or cmn ("cmn"),
        // and cmn / hak / gan / lzh all fold to zho. Each name became its own row,
        // all of them over the one "zho_disabled": ticking one row was undone by
        // the other row's flag when the list was saved, and onRowToggled always
        // changed the FIRST row of that code -- so such a language could never be
        // ticked at all, and in Voice setup each row edited the same settings.
        // The same holds for any language two engines spell differently (de and
        // deu, nb and nob, ff and ful ...). Now a voice whose code already has a
        // row joins that row (its engine is added, as a second voice of the same
        // name always was), and the row is named after the code's two-letter
        // language when it has one (zho -> "Chinese", deu -> "German"), so the
        // name no longer depends on which engine was scanned first. A voice whose
        // OWN name another code already took is still left out, as before.
        val seenNames = HashSet<String>()
        val builtIso3 = HashSet<String>()
        val firstByIso3 = HashMap<String, LangEntry>()
        val out = ArrayList<LangEntry>()
        // The "_disabled" flag of every language built here whose stored flag is
        // missing or was just changed, written below (see the end of this function).
        val flagsToWrite = LinkedHashMap<String, Boolean>()
        val settings = prefs(ctx)
        for (scanVoice in voices) {
            val named = languageNames(scanVoice.locale)
            val name = named.shown
            val iso3 = named.iso3
            val iso3Key = iso3.lowercase(java.util.Locale.ROOT)
            val pkg = scanVoice.pkg
            if (modeInt == 3 && !pkg.equals(EngineFinder.builtInEngine, true)) continue
            if (!builtIso3.contains(iso3Key) && !seenNames.contains(name)) {
                seenNames.add(name)
                builtIso3.add(iso3Key)
                val entry = LangEntry(named.listName, iso3, 100, 100, 100, "", "", "*Default")
                entry.volume = settings[intPreferencesKey(iso3 + "_volume")] ?: 100
                entry.pitch = settings[intPreferencesKey(iso3 + "_pitch")] ?: 100
                entry.speed = settings[intPreferencesKey(iso3 + "_speed")] ?: 100
                entry.variant = settings[stringPreferencesKey(iso3 + "_variant")] ?: "*Default"
                entry.enginePkg = ""
                entry.localeTag = ""
                // Default TRUE = start cleared. AutoTTS defaults this to false, so
                // every scanned language arrived ticked and the Languages screen
                // opened with all ~137 boxes checked; the user asked for the
                // opposite. The line below already re-enables whatever the mode
                // actually requires -- autoLang for auto/google, dualLang + "eng"
                // for dual, mixLatin + mixNonLatin for mix/multilingual -- so the
                // default language stays ticked and nothing else does.
                // Only applies where the key has never been written: an install
                // that already has choices saved keeps them. "Clear all" produces
                // this same state on demand.
                val storedDisabled = settings[booleanPreferencesKey(iso3 + "_disabled")]
                entry.disabled = storedDisabled ?: true
                if (entry.disabled && required.contains(iso3)) entry.disabled = false
                if (storedDisabled != entry.disabled) flagsToWrite[iso3] = entry.disabled
                entry.enginePkgs.add(pkg)
                val stored = settings[stringPreferencesKey(iso3)] ?: ""
                if (stored != "") {
                    val parts = stored.split("#")
                    if (parts.size >= 2) { entry.enginePkg = parts[0]; entry.localeTag = parts[1] }
                }
                if (!onlyEnabled || !entry.disabled) {
                    out.add(entry)
                    firstByIso3.putIfAbsent(iso3Key, entry)
                }
            } else {
                firstByIso3[iso3Key]?.enginePkgs?.add(pkg)
            }
        }
        val sorted = sortedByName(out) { it.displayName }
        out.clear(); out.addAll(sorted)
        // A LANGUAGE NOBODY TICKED STAYS UNTICKED AFTER A RESTART (owner,
        // 2026-11-04: "jab tak ... check na lagaen tab tak ... language
        // configuration wale screen Mein Nahin aani chahie ... select all Ho Jata
        // Hai by default"). The flags built here -- a language never ticked starts
        // cleared, a language the mode needs is ticked -- were kept only in memory,
        // and what was written instead was persistDisabled(): the flags of the list
        // in memory BEFORE this rebuild. On a fresh install the scan saved
        // language_0.. (every scanned language) with no "_disabled" key at all, so
        // the next process -- the TTS service a screen reader starts, or the app
        // reopened -- read them all back as ticked (loadLanguages' default), and
        // the next rebuild's persistDisabled() wrote that "ticked" for every one of
        // them: every language on the phone in the Configuration list until the
        // user cleared them in Add language. Now the flags this rebuild decided are
        // the ones written, for each language whose stored flag was missing or
        // changed; a flag the user set is read back as it is and never rewritten.
        if (flagsToWrite.isNotEmpty()) write(ctx) { editor ->
            for ((iso3, disabled) in flagsToWrite) editor[booleanPreferencesKey(iso3 + "_disabled")] = disabled
        }
        // WHO REBUILT THE LIST, AND WHAT IT DID TO THE PHONE'S OWN LANGUAGE (2026-12-26). Run 51918838233 enabled eng
        // at the seed, and five seconds later the entry was off with nothing in the log saying who turned it off. A
        // rebuild replaces every entry from `storedDisabled ?: true`, so it is the only silent writer of "off" there
        // is; this line names it, with its inputs and the state it left the device's languages in.
        run {
            val dev = HashSet<String>()
            val dl = android.os.LocaleList.getDefault()
            for (i in 0 until dl.size()) dev.add(EngineFinder.iso3Of(dl[i]).lowercase())
            val devState = StringBuilder()
            for (code in dev) {
                val held = out.count { it.iso3.equals(code, true) }
                val on = out.count { it.iso3.equals(code, true) && !it.disabled }
                if (devState.isNotEmpty()) devState.append(' ')
                devState.append(code).append(':').append(held).append('/').append(on)
            }
            EasyVoiceLogger.info(EasyVoiceLogger.TAG, "rebuild: voices " + voices.size + ", mode " + modeInt +
                ", required " + required + ", enabled " + out.count { !it.disabled } + " of " + out.size +
                ", device held/on [" + devState + "]")
        }
        return out
    }
    // 5.7.7.26 wraps every c3.n accessor that walks the language list in
    // synchronized (c) -- eleven methods, all reads and persists. The writes
    // live outside c3.n and stay unguarded there, so they stay unguarded here
    // too. Kotlin monitors are reentrant, so nesting these costs nothing.
    @JvmStatic
    fun languageLabelsFor(pkg: String?): ArrayList<String> {
        synchronized(languages) {
            val out = ArrayList<String>()
            var index = 0
            while (index < languages.size) { val entry = languages[index]; index++; if (pkg != null && !entry.enginePkgs.contains(pkg)) continue; out.add(entry.displayName + " (" + entry.iso3 + ")") }
            return out
        }
    }
    @JvmStatic
    fun languageCodesFor(pkg: String?): ArrayList<String> {
        synchronized(languages) {
            val out = ArrayList<String>()
            var index = 0
            while (index < languages.size) { val entry = languages[index]; index++; if (pkg != null && !entry.enginePkgs.contains(pkg)) continue; out.add(entry.iso3) }
            return out
        }
    }
    @JvmStatic
    fun checkedStatesFor(pkg: String?, modeInt: Int, autoLang: String, dualLang: String, mixLatin: String, mixNonLatin: String): ArrayList<Boolean> {
        synchronized(languages) {
            val out = ArrayList<Boolean>()
            var index = 0
            while (index < languages.size) {
                val entry = languages[index]
                index++
                if (pkg != null && !entry.enginePkgs.contains(pkg)) continue
                when (modeInt) {
                    1 -> if (entry.iso3.equals(dualLang, true)) setLanguageOn(entry.iso3)
                    2, 3 -> if (entry.iso3.equals(autoLang, true)) setLanguageOn(entry.iso3)
                    4, 5 -> if (entry.iso3.equals(mixLatin, true) || entry.iso3.equals(mixNonLatin, true)) setLanguageOn(entry.iso3)
                }
                out.add(!entry.disabled)
            }
            return out
        }
    }
    // The three-letter codes of every language whose row is not disabled, in list
    // order: what this engine offers Android (onGetVoices, CheckVoiceData). It
    // took an engine filter and could build "Name (code)" labels; every caller
    // passed neither (owner, 2026-11-20: nothing unused kept).
    @JvmStatic
    // ANSWERED FROM THE FILE WHEN NOTHING IS LOADED YET (2026-11-21, for
    // CheckVoiceData). Android's TTS settings, or any app, may ask which
    // languages Easy Voice speaks in a process where neither the service nor a
    // screen has loaded the list -- and it was told "none". The file is read, not
    // loaded: the list in memory is the service's and the screens' to fill.
    fun availableLanguagesOrStored(ctx: Context): ArrayList<String> {
        val loadedNow = synchronized(languages) { languages.isNotEmpty() }
        if (loadedNow) return availableLanguages()
        val out = ArrayList<String>()
        for (entry in parseLanguages(prefs(ctx))) if (!entry.disabled) out.add(entry.iso3)
        return out
    }
    fun availableLanguages(): ArrayList<String> {
        synchronized(languages) {
            val out = ArrayList<String>()
            var index = 0
            while (index < languages.size) {
                val entry = languages[index]
                index++
                if (!entry.disabled) out.add(entry.iso3)
            }
            return out
        }
    }
    @JvmStatic
    fun loadModeLangs(settings: Preferences) {
        val deviceIso3 = try {
            // The Chinese fold is IsoCodes.foldChinese's, once for the whole app (2026-12-25).
            IsoCodes.foldChinese(java.util.Locale.getDefault().cachedIso3Language())
        } catch (_: Exception) { "zxx" }
        EasyVoiceTtsService.autoLang = (settings[stringPreferencesKey("auto_mode_language")] ?: "").ifEmpty { deviceIso3 }
        EasyVoiceTtsService.mixLatinLang = (settings[stringPreferencesKey("mixed_mode_latin_language")] ?: "").ifEmpty { deviceIso3 }
        EasyVoiceTtsService.mixNonLatinLang = (settings[stringPreferencesKey("mixed_mode_non_latin_language")] ?: "").ifEmpty { deviceIso3 }
        EasyVoiceTtsService.dualLang = (settings[stringPreferencesKey("dual_mode_language")] ?: "").ifEmpty { deviceIso3 }
        EasyVoiceTtsService.numberModeInt = (settings[intPreferencesKey("number_mode_language")] ?: 0)
        EasyVoiceTtsService.punctuationModeInt = (settings[intPreferencesKey("punc_mode_language")] ?: 0)
        EasyVoiceTtsService.emojiModeInt = (settings[intPreferencesKey("emoji_mode_language")] ?: 0)
        EasyVoiceTtsService.numberSpecificLang = (settings[stringPreferencesKey("number_specific_language")] ?: "").ifEmpty { deviceIso3 }
        EasyVoiceTtsService.puncSpecificLang = (settings[stringPreferencesKey("punc_specific_language")] ?: "").ifEmpty { deviceIso3 }
        EasyVoiceTtsService.emojiSpecificLang = (settings[stringPreferencesKey("emoji_specific_language")] ?: "").ifEmpty { deviceIso3 }
    }
    @JvmStatic
    fun loadMode(ctx: Context, settings: Preferences) {
        var index = (settings[intPreferencesKey("auto_mode")] ?: 3)
        if (index == 3) {
            EngineFinder.attach(ctx)
            // A QUESTION THAT COULD NOT BE ANSWERED IS NOT AN ANSWER (J-51,
            // 2026-12-23). This used to fall back to mode 0 whenever the engine
            // field was empty, and modeInt is what putMode/persistAll write back to
            // the file -- so one refused package-manager query moved the user off
            // the mode he chose, for good, with nothing said. The field is empty
            // for two reasons and only one of them is an answer:
            //   * the query WAS answered and this phone has no other engine
            //     (builtInEngineKnown) -- mode 3 has nothing to speak with, and 0 is
            //     the mode it has always fallen to;
            //   * the query could not be asked at all -- the mode stays 3, because
            //     nothing has been learned. attach() asks again on the next screen,
            //     on the service's own start and on every package change, and until
            //     one answers, an empty built-in engine means "no forced engine":
            //     the utterance is spoken with the engine its language loaded, the
            //     path Auto takes, rather than not at all.
            if (EngineFinder.builtInEngineKnown() && EngineFinder.builtInEngine.isEmpty()) index = 0
        }
        EasyVoiceTtsService.modeInt = index
        EasyVoiceTtsService.localeSpansFlag = (settings[booleanPreferencesKey("locale_spans")] ?: false)
    }
    // The reading mode by the name the screens use. It lives in the static the
    // service reads (EasyVoiceTtsService.modeInt) and reaches the file with the
    // other settings, in persistMode / persistAll.
    @JvmStatic
    fun readingMode(): String = when (EasyVoiceTtsService.modeInt) {
        0 -> "none"; 1 -> "dual"; 2 -> "auto"; 3 -> "google"; 4 -> "mix"; 5 -> "multilingual"; else -> "auto"
    }
    @JvmStatic
    fun setReadingMode(mode: String) {
        EasyVoiceTtsService.modeInt = when (mode) {
            "none" -> 0; "dual" -> 1; "auto" -> 2; "google" -> 3; "mix" -> 4; "multilingual" -> 5; else -> 2
        }
    }
    // THE LOGGING SWITCH is the one setting saved the moment it changes, as
    // AutoTTS's logger (c3.p) does, and read before anything else -- first in
    // the service's onCreate and in MainActivity's -- to seed EasyVoiceLogger.
    @JvmStatic
    fun loggingEnabled(settings: Preferences): Boolean = (settings[booleanPreferencesKey("logging_enabled")] ?: false)
    @JvmStatic
    fun persistLogging(ctx: Context, on: Boolean) = writeLater(ctx) { it[booleanPreferencesKey("logging_enabled")] = on }
    // The newest process-exit record the service has already written to the log
    // (EasyVoiceTtsService.logRecentExits), so each one is written once.
    @JvmStatic
    fun lastExitLogged(ctx: Context): Long = (prefs(ctx)[longPreferencesKey("last_exit_logged")] ?: 0L)
    @JvmStatic
    fun persistLastExitLogged(ctx: Context, at: Long) = writeLater(ctx) { it[longPreferencesKey("last_exit_logged")] = at }
    // Load the statics ONLY if this process has never loaded them.
    //
    // AutoTTS has one settings screen, NewSettingsActivity, and it both loads
    // (onCreate) and persists (onPause -> n.t). We split that screen into four
    // activities and all four persist in onPause, but only MainActivity loads.
    // Android restores the TOP activity of a task after the process is killed,
    // not the whole stack, so ModeSettings / Languages / VoiceSetup can each
    // come back in a process where nothing has loaded -- statics at their
    // declared defaults, modeInt 0, every mode language "", every Advanced flag
    // false -- and their onPause would then write all of that over the user's
    // real settings. That is a silent wipe, and for someone whose only TTS
    // engine this is, it is not a recoverable one.
    //
    // The guard is autoLang, because that is exactly the marker the service's
    // loadAllSettings guards loadModeLangs with: it is "" only before anything has loaded,
    // and both loaders end with ifEmpty { deviceIso3 }, so it can never be
    // empty afterwards. That matters more than convenience -- reloading over a
    // LIVE edit is its own bug, the one that made the service route to the
    // previously stored language while the UI showed the new one, and this
    // cannot do that: if anything is loaded, this returns immediately.
    //
    // THE ONE LOAD, FOR EVERYONE (owner, 2026-11-19: "Ram mein le jaane layak").
    // The main screen read the mode, the flags and the logging switch from the
    // file on EVERY open -- a rotation included -- and the service read the mode
    // and the flags again when it started, though this process already held
    // them. DataStore keeps the file in memory after its first read, so that
    // cost little; what it could do is worse: a change still on its way to the
    // file (writeLater) was overwritten in memory by the older copy. Every
    // screen and the service come through here, and only the first one reads.
    // The service comes through ensureSettings; a screen through ensureLoaded,
    // which is ensureSettings and what a screen shows besides.
    @JvmStatic
    fun ensureSettings(ctx: Context, given: Preferences? = null) {
        // Every screen reaches here, so every screen knows which engines are
        // the phone's built-in one and ours, even when the statics were loaded
        // earlier by another path.
        EngineFinder.attach(ctx)
        if (EasyVoiceTtsService.autoLang.isNotEmpty()) return
        // ONE settings snapshot for all four (owner, 2026-11-20): each took its
        // own. The service hands in the one it read at its start.
        val settings = given ?: prefs(ctx)
        loadModeLangs(settings)
        loadMode(ctx, settings)
        loadFlags(ctx, settings)
        EasyVoiceLogger.setLoggingEnabled(loggingEnabled(settings))
    }
    // A SCREEN BROUGHT BACK STRAIGHT INTO A NEW PROCESS SHOWS WHAT WAS SAVED
    // (2026-12-16, found by recreating every screen in a fresh process). Android
    // ends the app in the background and, when the user returns, recreates the
    // screen they were on, in a new process: nothing in memory but what that
    // screen loads. Every screen comes through here first (onCreate), before it
    // builds a list.
    //
    // 1. THE SAVED SCAN, BEFORE THE SCREEN DRAWS. Screens build their lists from
    //    the scan (ensureList), and a new process has it only once the preload's
    //    read is applied on the main thread -- which, on a phone, comes AFTER the
    //    screen's onCreate: the screen's launch is already queued on the main
    //    thread behind the process start, and reading and parsing the saved scan
    //    takes longer. The screen then built nothing and never looked again:
    //    Voice setup said "This mode has no voice settings.", the Languages list
    //    "No languages match your search." with nothing typed, Mode settings
    //    showed both preferred languages blank, an app's voice was "not found in
    //    the last scan" -- until the screen was left and opened again. So a screen
    //    waits for this process's read (the preload's, started at the process
    //    start; one is started if none was) and applies it itself, now. Once a
    //    scan is applied this costs one read of a field; the wait is at most what
    //    remains of the read, once per process. The service does not come here:
    //    it needs the scan only for named voices, and its start is what a screen
    //    reader is waiting on.
    // 2. NO SCAN AT ALL (none saved, or it could not be read): the list the file
    //    holds, as the service holds it, named. The file keeps the codes, not the
    //    names (a rebuild names them from the scan), so a list read from it showed
    //    " (hin)" on every screen; such a list is named here the way the App voice
    //    configuration names a code it has no entry for (appLanguageName).
    @JvmStatic
    fun ensureLoaded(ctx: Context) {
        ensureSettings(ctx)
        if (EngineFinder.scanState.value.applied == 0 && android.os.Looper.getMainLooper().isCurrentThread) {
            val read = preloaded ?: run { preload(ctx); preloaded }
            val restored = try { if (read == null) null else runBlocking { read.await() } } catch (_: Throwable) { null }
            if (restored != null) EngineFinder.applyMemory(restored)
        }
        if (EngineFinder.scanState.value.applied == 0) {
            val empty = synchronized(languages) { languages.isEmpty() }
            if (empty) loadLanguages(prefs(ctx))
            // Named in the phone's language of the moment; a change of it names
            // them again (with a scan, ensureList's rebuild does that).
            val shownIn = java.util.Locale.getDefault(java.util.Locale.Category.DISPLAY).toLanguageTag()
            val again = shownIn != storedNamesIn
            val unnamed = synchronized(languages) { languages.filter { again || it.displayName.isEmpty() } }
            // Names worked out outside the list's monitor (ICU, the names
            // table's own lock), only written under it.
            val names = unnamed.map { it to storedListName(it.iso3) }
            synchronized(languages) { for ((entry, name) in names) if (again || entry.displayName.isEmpty()) entry.displayName = name }
            storedNamesIn = shownIn
        }
    }
    @Volatile private var storedNamesIn = ""
    @JvmStatic
    fun storedListName(iso3: String): String =
        (try { languageNames(localeOf(iso3)).listName } catch (_: Exception) { "" }).ifEmpty { iso3 }
    // "Disable advanced language detection" arrives OFF (owner, 2026-09-02:
    // "already by default off hona chahie, hamare mein on rahata hai") -- the
    // `?: false` loadFlags reads it with. This is a DELIBERATE DEPARTURE:
    // AutoTTS's own default is ON (c3/n.java: getBoolean(
    // "disable_advanced_detection", true)). Do not "restore" it to true.
    //
    // What the flag actually gates, read from the native window detector: with
    // it ON, detectWindowOrSpans (detectWindowed) takes the detector's first
    // reliable answer and stops -- no check that the language is one the user
    // enabled, and no script-family fallback. With it OFF, the answer must be in
    // the enabled set, and if it is not, a.e(cp, n.f) resolves the window by its
    // script instead. So ON is the CRUDER path, and it can route a span to a
    // language the user never ticked.
    //
    // BACKUP TTS IS A PER-LANGUAGE SETTING (owner, 2026-10-06: "backup TTS ka
    // option ... voice wali activity ... jahan per ham voice select karte hain
    // ... us language ke liye"). The set of iso3 codes it is on for, kept as one
    // comma-separated key and read into EasyVoiceTtsService.backupLangs, the
    // static every reader uses (the settings-live-in-statics rule). Nothing
    // stored means off for every language.
    const val BACKUP_KEY = "backup_languages"
    private fun backupLanguagesIn(settings: Preferences): Set<String> =
        (settings[stringPreferencesKey(BACKUP_KEY)] ?: "").split(",").filter { it.isNotEmpty() }.toHashSet()
    @JvmStatic
    fun setBackup(ctx: Context, iso3: String, on: Boolean) {
        val next = HashSet(EasyVoiceTtsService.backupLangs)
        if (on) next.add(iso3) else next.remove(iso3)
        EasyVoiceTtsService.backupLangs = next
        val joined = next.sorted().joinToString(",")
        writeLater(ctx) { it[stringPreferencesKey(BACKUP_KEY)] = joined }
    }
    // ANNOUNCEMENTS FROM THE DEVELOPER (owner, 2026-12-16; Announcements.kt). The
    // switch (on by default) is a static like every other setting and is also
    // written at once, because an arriving announcement may start a process that
    // loaded no settings; "applied" is what the topic was last brought to ("on",
    // "off", or "" when nothing was applied yet), "asked" that the notification
    // permission was asked once, "installation" the Firebase installation id.
    const val ANNOUNCEMENTS_KEY = "announcements"
    private const val ANNOUNCEMENTS_APPLIED_KEY = "announcements_applied"
    private const val ANNOUNCEMENTS_ASKED_KEY = "announcements_asked"
    private const val ANNOUNCEMENTS_INSTALLATION_KEY = "announcements_installation"
    // The switch as this process knows it: the static once the settings are loaded
    // (autoLang is set by the first load), else the file.
    @JvmStatic
    fun announcementsWanted(ctx: Context): Boolean =
        if (EasyVoiceTtsService.autoLang.isNotEmpty()) EasyVoiceTtsService.announcementsFlag
        else prefs(ctx)[booleanPreferencesKey(ANNOUNCEMENTS_KEY)] ?: true
    @JvmStatic
    fun setAnnouncements(ctx: Context, on: Boolean) {
        EasyVoiceTtsService.announcementsFlag = on
        writeLater(ctx) { it[booleanPreferencesKey(ANNOUNCEMENTS_KEY)] = on }
    }
    @JvmStatic
    fun announcementsApplied(ctx: Context): String = prefs(ctx)[stringPreferencesKey(ANNOUNCEMENTS_APPLIED_KEY)] ?: ""
    @JvmStatic
    fun setAnnouncementsApplied(ctx: Context, state: String) = write(ctx) { it[stringPreferencesKey(ANNOUNCEMENTS_APPLIED_KEY)] = state }
    @JvmStatic
    fun announcementsAsked(ctx: Context): Boolean = prefs(ctx)[booleanPreferencesKey(ANNOUNCEMENTS_ASKED_KEY)] ?: false
    @JvmStatic
    fun setAnnouncementsAsked(ctx: Context) = writeLater(ctx) { it[booleanPreferencesKey(ANNOUNCEMENTS_ASKED_KEY)] = true }
    // The Firebase installation id the topic was joined with (a new one has none).
    @JvmStatic
    fun announcementsInstallation(ctx: Context): String = prefs(ctx)[stringPreferencesKey(ANNOUNCEMENTS_INSTALLATION_KEY)] ?: ""
    @JvmStatic
    fun setAnnouncementsInstallation(ctx: Context, id: String) = write(ctx) { it[stringPreferencesKey(ANNOUNCEMENTS_INSTALLATION_KEY)] = id }
    @JvmStatic
    fun loadFlags(ctx: Context, settings: Preferences) {
        EasyVoiceTtsService.stripAudioAttrFlag = (settings[booleanPreferencesKey("strip_audio_attr")] ?: false)
        EasyVoiceTtsService.forceAccessibilityFlag = (settings[booleanPreferencesKey("force_accessibility_stream")] ?: false)
        EasyVoiceTtsService.keepAliveFlag = (settings[booleanPreferencesKey("keep_alive_mode")] ?: false)
        EasyVoiceTtsService.phoneSpeakerFlag = (settings[booleanPreferencesKey("speech_on_phone_speaker")] ?: false)
        EasyVoiceTtsService.backupLangs = backupLanguagesIn(settings)
        // THE NEW DEFAULT HAS TO REACH A PHONE THAT ALREADY HAS A false (2026-12-25, bug 3). putFlags writes
        // show_notification on every persist, so any phone that has ever left a screen holds an explicit false
        // written by the OLD default - and `?: notificationDefaultOn()` never applies to it. On Android 17 that
        // phone runs no foreground service and the inbuilt voices stay silenced until someone finds the switch.
        // The switch now records that the USER chose (NOTIFICATION_CHOSEN_KEY), so a stored false without that
        // marker is the old default rather than a decision, and the new default applies once. A phone whose owner
        // actually turned it off carries the marker and keeps their choice.
        val storedNotification = settings[booleanPreferencesKey("show_notification")]
        val notificationChosen = settings[booleanPreferencesKey(NOTIFICATION_CHOSEN_KEY)] ?: false
        val unDecided = storedNotification == false && !notificationChosen
        EasyVoiceTtsService.showNotificationFlag =
            if (unDecided) EasyVoiceTtsService.notificationDefaultOn()
            else (storedNotification ?: EasyVoiceTtsService.notificationDefaultOn())
        // Written back once, so the migration is a one-time event and not a rule that keeps overriding a value.
        if (unDecided && EasyVoiceTtsService.showNotificationFlag) {
            writeLater(ctx) { it[booleanPreferencesKey("show_notification")] = true }
        }
        EasyVoiceTtsService.announcementsFlag = (settings[booleanPreferencesKey(ANNOUNCEMENTS_KEY)] ?: true)
        EasyVoiceTtsService.disableAdvancedFlag = (settings[booleanPreferencesKey("disable_advanced_detection")] ?: false)
        EasyVoiceTtsService.quickCharacterFlag = (settings[booleanPreferencesKey("quick_character_reading")] ?: false)
        EasyVoiceTtsService.punctuationInFlowFlag = (settings[booleanPreferencesKey("punctuation_with_sentence")] ?: true)
        EasyVoiceTtsService.smartNumberFlag = (settings[booleanPreferencesKey("smart_number_reading")] ?: false)
        EasyVoiceTtsService.smartNumberGroupSize = (settings[intPreferencesKey("smart_number_reading_group_size")] ?: 1)
        EasyVoiceTtsService.perAppVoiceFlag = (settings[booleanPreferencesKey("per_app_voice")] ?: false)
        // "Use dedicated engines" is loaded HERE, with every other setting, once per
        // process (2026-12-16). It was read only by the service's voice-list loader,
        // and only when that list was still empty -- so a process a screen started
        // (Easy Voice not the phone's TTS, or the service not started yet) showed the
        // switch OFF on Voice setup, and the first save -- leaving any screen, the
        // scan's publish -- wrote false over the stored true (putVoiceList writes it).
        // A round-trip test lost it in 10 of 20 such restarts; 0 now. AutoTTS reads
        // it in its service only too (AutoTtsService:1421) and carries the same hole.
        EasyVoiceTtsService.dedicatedEnginesFlag = (settings[booleanPreferencesKey("dedicated_engines")] ?: false)
        // Loaded ONCE per process. Every change goes to the static and the file
        // together (the functions below), so the static is never older than the
        // file; reading the file again -- MainActivity and the service both call
        // here -- could only put an older copy over a newer one, or replace the
        // objects a voice screen is editing.
        if (!perAppLoaded) {
            perAppLoaded = true
            val setups = perAppSetupsIn(settings)
            EasyVoiceTtsService.perAppSetups = setups
        }
    }
    // ==========================================================================
    //  PER-APP VOICE (owner, 2026-11-10, redesigned the same day: "per app voice
    //  iske liye Hamen Ek alag sa hi tab Rakhna chahie ... add application ka
    //  button ... chuni Hui app ke andar Jaenge to add language ... TTS select
    //  karo ... variant select karo ... slider"). Each chosen app keeps its OWN
    //  list of languages, and each of those languages its own voice -- the same
    //  fields a language's main voice screen sets. While the app is in front, a
    //  language set up for it is read with the app's voice; every other
    //  language, and every other app, uses the main setup unchanged.
    //
    //  The keys, and nowhere else (INVARIANTS #4b):
    //    per_app_voice                  the switch
    //    per_app_list                   the chosen apps, comma-separated, in order
    //    app_<pkg>_langs                the app's languages (iso3), comma-separated
    //    app_<pkg>_<iso3>               "<engine>#<locale>", the app's voice for it
    //    app_<pkg>_<iso3>_variant, _speed, _volume, _pitch, _backup
    //  An app or a language taken off its list keeps its keys, so ticking it
    //  again brings its voices back -- the way a language's own settings survive
    //  being unticked. Delete configuration is what removes them.
    //
    //  SECOND PASS, SAME DAY (owner: "add language per click karta hun to vahi
    //  language Aati Hai Jo configuration mein add kar rakhi hai ... Puri list
    //  aani chahie ... voice setup wali Jo screen Hai vaise hi aani chahie"): an
    //  app's Add language is the main Add language screen (every language), its
    //  voice screen is the main voice screen, and a language ticked only for an
    //  app is recognised while that app is in front (the service adds it to the
    //  detector's sets then).
    //
    //  THIRD PASS (owner, 2026-11-11: "voice wale screen open karta hun ... Pahle
    //  Se Hi sari chijen setup Ho Rakhi Hoti Hai vaise set Nahin honi chahie ...
    //  Kyunki Har app mein Ham alag-alag setting Karenge ... default setting honi
    //  chahie"): a language ticked for an app starts with NOTHING of the app's
    //  own -- no voice, the *Default variant, every slider at 100 -- exactly as a
    //  language that has never been set up does, and keeps its main voice in the
    //  app until a voice is picked for it there. The second pass had copied the
    //  main setup into it (its voice, variant and sliders), so its voice screen
    //  opened with the Configuration tab's values. That copy is gone from the
    //  writer, and the one-time undo of what it left on a phone went with it
    //  (owner, 2026-12-24: a guard for a build two days old is a pile).
    // ==========================================================================
    // One language's voice inside one app. Mutable like LangEntry, because the
    // voice screen moves the sliders live and Test must hear them; @Volatile
    // because the speaking path reads it with no lock.
    class AppLangVoice(@JvmField val iso3: String) {
        @Volatile @JvmField var enginePkg: String = ""
        @Volatile @JvmField var localeTag: String = ""
        @Volatile @JvmField var variant: String = "*Default"
        @Volatile @JvmField var speed: Int = 100
        @Volatile @JvmField var volume: Int = 100
        @Volatile @JvmField var pitch: Int = 100
        // Backup TTS for this language in this app (2026-11-10, second pass:
        // "sare option Sab Kuchh"): if the app's engine stops working, another
        // engine that speaks the language takes over and is set up for the app.
        @Volatile @JvmField var backup: Boolean = false
        // A voice is chosen. Without one the language uses its main voice in
        // this app too.
        fun configured(): Boolean =
            enginePkg.isNotEmpty() && !enginePkg.equals("disable", true) && localeTag.isNotEmpty()
    }
    // An app's languages in the order they were ticked. The list is replaced
    // whole, never changed in place, so a reader on the speaking path sees one
    // consistent list.
    class AppSetup(@JvmField val pkg: String, @JvmField val langs: List<AppLangVoice>) {
        fun voiceFor(iso3: String): AppLangVoice? {
            for (voice in langs) if (voice.iso3 == iso3) return voice
            return null
        }
    }
    @Volatile private var perAppLoaded = false
    private const val PER_APP_LIST_KEY = "per_app_list"
    private fun appLangsKey(pkg: String) = "app_" + pkg + "_langs"
    private fun appVoiceKey(pkg: String, iso3: String) = "app_" + pkg + "_" + iso3
    private fun csvIn(settings: Preferences, key: String): List<String> =
        (settings[stringPreferencesKey(key)] ?: "").split(",").filter { it.isNotEmpty() }.distinct()
    private fun appLangVoiceIn(settings: Preferences, pkg: String, iso3: String): AppLangVoice {
        val voice = AppLangVoice(iso3)
        val key = appVoiceKey(pkg, iso3)
        val parts = (settings[stringPreferencesKey(key)] ?: "").split("#")
        if (parts.size >= 2) { voice.enginePkg = parts[0]; voice.localeTag = parts[1] }
        voice.variant = settings[stringPreferencesKey(key + "_variant")] ?: "*Default"
        voice.speed = settings[intPreferencesKey(key + "_speed")] ?: 100
        voice.volume = settings[intPreferencesKey(key + "_volume")] ?: 100
        voice.pitch = settings[intPreferencesKey(key + "_pitch")] ?: 100
        voice.backup = settings[booleanPreferencesKey(key + "_backup")] ?: false
        return voice
    }
    private fun appSetupIn(settings: Preferences, pkg: String): AppSetup =
        AppSetup(pkg, csvIn(settings, appLangsKey(pkg)).map { appLangVoiceIn(settings, pkg, it) })
    private fun perAppSetupsIn(settings: Preferences): Map<String, AppSetup> {
        val out = LinkedHashMap<String, AppSetup>()
        for (pkg in csvIn(settings, PER_APP_LIST_KEY)) out[pkg] = appSetupIn(settings, pkg)
        return out
    }
    // Written and waited for, not queued: a rotation right after the switch
    // reloads the flags, and a queued write could still be on its way.
    @JvmStatic
    fun persistPerAppFlag(ctx: Context, on: Boolean) {
        EasyVoiceTtsService.perAppVoiceFlag = on
        write(ctx) { it[booleanPreferencesKey("per_app_voice")] = on }
    }
    // The chosen apps, exactly as listed (the Add app screen). An app already
    // chosen keeps its objects -- a voice screen may be editing them -- and one
    // chosen again gets back what was set up for it before.
    @JvmStatic
    fun setChosenApps(ctx: Context, chosen: List<String>) {
        val current = EasyVoiceTtsService.perAppSetups
        val updated = LinkedHashMap<String, AppSetup>()
        var settings: Preferences? = null
        for (pkg in chosen) {
            if (pkg.isEmpty() || updated.containsKey(pkg)) continue
            updated[pkg] = current[pkg] ?: appSetupIn(settings ?: prefs(ctx).also { settings = it }, pkg)
        }
        EasyVoiceTtsService.perAppSetups = updated
        val joined = updated.keys.joinToString(",")
        write(ctx) {
            if (joined.isEmpty()) it.remove(stringPreferencesKey(PER_APP_LIST_KEY))
            else it[stringPreferencesKey(PER_APP_LIST_KEY)] = joined
        }
    }
    // The app's languages, exactly as listed (its own Add language screen). A
    // language new to the app starts with nothing of the app's own (no voice,
    // *Default, sliders at 100); one ticked again gets back what was set for it
    // in this app before -- its keys survive unticking -- never the main setup.
    @JvmStatic
    fun setAppLanguages(ctx: Context, pkg: String, langs: List<String>) {
        val setup = EasyVoiceTtsService.perAppSetups[pkg] ?: return
        val voices = ArrayList<AppLangVoice>()
        var settings: Preferences? = null
        for (iso3 in langs) {
            if (iso3.isEmpty() || voices.any { it.iso3 == iso3 }) continue
            val kept = setup.voiceFor(iso3)
            if (kept != null) { voices.add(kept); continue }
            voices.add(appLangVoiceIn(settings ?: prefs(ctx).also { settings = it }, pkg, iso3))
        }
        val updated = LinkedHashMap(EasyVoiceTtsService.perAppSetups)
        updated[pkg] = AppSetup(pkg, voices)
        EasyVoiceTtsService.perAppSetups = updated
        val joined = voices.joinToString(",") { it.iso3 }
        // A tick or a menu action; the static above is what everything reads
        // (see persistLanguages for `later`).
        writeLater(ctx) {
            if (joined.isEmpty()) it.remove(stringPreferencesKey(appLangsKey(pkg)))
            else it[stringPreferencesKey(appLangsKey(pkg))] = joined
        }
    }
    @JvmStatic
    fun appVoice(pkg: String, iso3: String): AppLangVoice? = EasyVoiceTtsService.perAppSetups[pkg]?.voiceFor(iso3)
    // What the voice screen set, to the file. Read from the object the static
    // holds NOW, so it is always the one the speaking path reads.
    // `later`: queued, not waited for -- the speaking path's Backup TTS writes
    // this way, as setUpAlternative writes the main setup.
    @JvmStatic
    fun persistAppLangVoice(ctx: Context, pkg: String, iso3: String, later: Boolean = false) {
        val voice = appVoice(pkg, iso3) ?: return
        // A copy, filled on the caller's thread: the queued edit only merges it.
        val copy = copyOf(voice)
        if (later) writeLater(ctx) { putAppLangVoice(it, pkg, copy) } else write(ctx) { putAppLangVoice(it, pkg, copy) }
    }
    private fun copyOf(voice: AppLangVoice): AppLangVoice {
        val copy = AppLangVoice(voice.iso3)
        copy.enginePkg = voice.enginePkg; copy.localeTag = voice.localeTag; copy.variant = voice.variant
        copy.speed = voice.speed; copy.volume = voice.volume; copy.pitch = voice.pitch; copy.backup = voice.backup
        return copy
    }
    private fun putAppLangVoice(editor: MutablePreferences, pkg: String, voice: AppLangVoice) {
        val key = appVoiceKey(pkg, voice.iso3)
        if (voice.enginePkg.isEmpty() || voice.localeTag.isEmpty()) editor.remove(stringPreferencesKey(key))
        else editor[stringPreferencesKey(key)] = voice.enginePkg + "#" + voice.localeTag
        editor[stringPreferencesKey(key + "_variant")] = voice.variant
        editor[intPreferencesKey(key + "_speed")] = voice.speed
        editor[intPreferencesKey(key + "_volume")] = voice.volume
        editor[intPreferencesKey(key + "_pitch")] = voice.pitch
        editor[booleanPreferencesKey(key + "_backup")] = voice.backup
    }
    // The Backup TTS switch on an app's voice screen, written at once like the
    // main one (setBackup).
    @JvmStatic
    fun setAppBackup(ctx: Context, pkg: String, iso3: String, on: Boolean) {
        val voice = appVoice(pkg, iso3) ?: return
        voice.backup = on
        val key = appVoiceKey(pkg, iso3)
        writeLater(ctx) { it[booleanPreferencesKey(key + "_backup")] = on }
    }
    // Everything set up for one language in one app, undone (the app screen's
    // Delete configuration, which then takes the language off the app's list as
    // the main one does). Ticked again later, it starts with nothing of its own.
    @JvmStatic
    fun clearAppLangVoice(ctx: Context, pkg: String, iso3: String) {
        val voice = appVoice(pkg, iso3)
        if (voice != null) {
            voice.enginePkg = ""; voice.localeTag = ""; voice.variant = "*Default"
            voice.speed = 100; voice.volume = 100; voice.pitch = 100; voice.backup = false
        }
        val key = appVoiceKey(pkg, iso3)
        write(ctx) {
            it.remove(stringPreferencesKey(key))
            it.remove(stringPreferencesKey(key + "_variant"))
            it.remove(intPreferencesKey(key + "_speed"))
            it.remove(intPreferencesKey(key + "_volume"))
            it.remove(intPreferencesKey(key + "_pitch"))
            it.remove(booleanPreferencesKey(key + "_backup"))
        }
    }
    // An app and everything set up for it, gone: off the list, and every key it
    // has -- its language list and the voice of every language it ever had,
    // ticked now or not. Matched by those exact shapes, so another app whose
    // package merely starts the same way ("com.x" and "com.x_y") is untouched.
    //
    // THE SHAPES ARE A LIST, ONE LINE EACH (2026-12-23). The first one-voice-per-app
    // design's six keys (app_<pkg>_engine, _locale, _variant, _speed, _volume, _pitch)
    // were retired on 2026-11-10 and are no longer matched: nothing has written them
    // since, and an install that still holds them keeps three unused strings rather
    // than losing a setting it can reach. A new shape is one line here.
    //
    // "[a-z]{3}" is the language code as the settings key it: three letters, which
    // is what every stored row and every engine uses (IsoCodes.toIso3). A key
    // whose code is any other length is not one this app wrote.
    private val APP_KEY_SHAPES = listOf(
        "langs",                                                     // the app's own language list
        "[a-z]{3}",                                                  // a language's voice: "<pkg>#<locale>"
        "[a-z]{3}_variant", "[a-z]{3}_speed", "[a-z]{3}_volume", "[a-z]{3}_pitch",  // that voice's settings
        "[a-z]{3}_backup",                                           // Invert TTS for that language
    )
    // Anchored on both ends and escaped, so another app whose package merely
    // starts the same way ("com.x" and "com.x_y") is untouched.
    private fun appSetupKeys(pkg: String): Regex =
        Regex("^app_" + Regex.escape(pkg) + "_(" + APP_KEY_SHAPES.joinToString("|") + ")$")
    @JvmStatic
    fun deleteAppSetup(ctx: Context, pkg: String) {
        val updated = LinkedHashMap(EasyVoiceTtsService.perAppSetups)
        updated.remove(pkg)
        EasyVoiceTtsService.perAppSetups = updated
        val joined = updated.keys.joinToString(",")
        val own = appSetupKeys(pkg)
        write(ctx) {
            if (joined.isEmpty()) it.remove(stringPreferencesKey(PER_APP_LIST_KEY))
            else it[stringPreferencesKey(PER_APP_LIST_KEY)] = joined
            for (key in it.asMap().keys.toList()) if (own.matches(key.name)) it -= key
        }
    }
    // The engine list the service should hold and the file should list; null
    // when there is nothing to write.
    private fun enginesToWrite(): ArrayList<String>? {
        // NO SCAN IN THIS PROCESS, NOTHING TO WRITE (2026-09-23). lastScanEngines
        // is filled only by a finished scan, and four screens persist in onPause
        // without scanning -- Voice setup, Mode settings and Languages when
        // Android restores the process straight onto them, and the main screen
        // when it is left before its scan ends. Writing then put "end" at
        // engine_0 and handed the running service an EMPTY engine list, so the
        // next service start bound only the device language's engine and every
        // other engine -- Google on the owner's phone -- was never bound again.
        // persistVoiceList has always had this guard; this is the same one.
        if (EngineFinder.lastScanEngines.isEmpty()) return null
        val newEngineList = ArrayList<String>()
        for (pkg in EngineFinder.lastScanEngines) {
            if (pkg == BuildConfig.APPLICATION_ID) continue
            newEngineList.add(pkg)
        }
        return newEngineList
    }
    private fun putEngines(editor: MutablePreferences, engines: List<String>) {
        for (index in engines.indices) editor[stringPreferencesKey("engine_$index")] = engines[index]
        editor[stringPreferencesKey("engine_${engines.size}")] = "end"
    }
    // ONE READER FOR A LIST STORED AS NUMBERED KEYS (2026-12-23). The engine list
    // and the voice list are stored the way AutoTTS stored them - engine_0..n-1
    // with engine_n = "end", voice_0..n-1 with voice_n = "" - and four places
    // parsed that shape by hand: two for the engines (the service's startup list
    // and EngineFinder's "everything we know"), two for the voices (the service's
    // list and the scan's keep-the-failed-engine's-voices step). Each had its own
    // stop rule, none had a bound, and one wrapped the loop in a catch that could
    // only ever hide a mistake.
    //
    // This is the one parser. It stops on a missing key or on the terminator (an
    // empty value stops it too, so the voice list needs no separate rule), and it
    // never reads past `limit` entries, so a corrupt or hand-edited file cannot
    // make a startup path loop. The stored shape itself does not change: the keys
    // are shared with every saved installation.
    @JvmStatic
    fun storedList(prefs: Preferences, prefix: String, terminator: String, limit: Int = 4096): ArrayList<String> {
        val out = ArrayList<String>()
        var index = 0
        while (index < limit) {
            val value = prefs[stringPreferencesKey(prefix + index)] ?: break
            if (value.isEmpty() || value == terminator) break
            out.add(value)
            index++
        }
        return out
    }
    private fun voicesToWrite(): ArrayList<String>? {
        val voices = EngineFinder.lastScanVoices
        if (voices.isEmpty()) return null
        val newVoiceList = ArrayList<String>()
        for (index in voices.indices) newVoiceList.add(voices[index].pkg + "#" + voices[index].locale.toString())
        return newVoiceList
    }
    private fun putVoiceList(editor: MutablePreferences, voices: List<String>, dedicated: Boolean) {
        for (index in voices.indices) editor[stringPreferencesKey("voice_$index")] = voices[index]
        editor[stringPreferencesKey("voice_" + voices.size)] = ""
        editor[booleanPreferencesKey("dedicated_engines")] = dedicated
    }
    private fun putModeLangs(editor: MutablePreferences) {
        editor[stringPreferencesKey("auto_mode_language")] = EasyVoiceTtsService.autoLang
        editor[stringPreferencesKey("dual_mode_language")] = EasyVoiceTtsService.dualLang
        editor[stringPreferencesKey("mixed_mode_latin_language")] = EasyVoiceTtsService.mixLatinLang
        editor[stringPreferencesKey("mixed_mode_non_latin_language")] = EasyVoiceTtsService.mixNonLatinLang
        editor[intPreferencesKey("number_mode_language")] = EasyVoiceTtsService.numberModeInt
        editor[intPreferencesKey("punc_mode_language")] = EasyVoiceTtsService.punctuationModeInt
        editor[intPreferencesKey("emoji_mode_language")] = EasyVoiceTtsService.emojiModeInt
        editor[stringPreferencesKey("number_specific_language")] = EasyVoiceTtsService.numberSpecificLang
        editor[stringPreferencesKey("punc_specific_language")] = EasyVoiceTtsService.puncSpecificLang
        editor[stringPreferencesKey("emoji_specific_language")] = EasyVoiceTtsService.emojiSpecificLang
    }
    private fun putMode(editor: MutablePreferences) {
        editor[intPreferencesKey("auto_mode")] = EasyVoiceTtsService.modeInt
        editor[booleanPreferencesKey("locale_spans")] = EasyVoiceTtsService.localeSpansFlag
    }
    private fun putFlags(editor: MutablePreferences) {
        editor[booleanPreferencesKey("strip_audio_attr")] = EasyVoiceTtsService.stripAudioAttrFlag
        editor[booleanPreferencesKey("force_accessibility_stream")] = EasyVoiceTtsService.forceAccessibilityFlag
        editor[booleanPreferencesKey("keep_alive_mode")] = EasyVoiceTtsService.keepAliveFlag
        editor[booleanPreferencesKey("speech_on_phone_speaker")] = EasyVoiceTtsService.phoneSpeakerFlag
        editor[stringPreferencesKey(BACKUP_KEY)] = EasyVoiceTtsService.backupLangs.sorted().joinToString(",")
        editor[booleanPreferencesKey("show_notification")] = EasyVoiceTtsService.showNotificationFlag
        editor[booleanPreferencesKey(ANNOUNCEMENTS_KEY)] = EasyVoiceTtsService.announcementsFlag
        editor[booleanPreferencesKey("disable_advanced_detection")] = EasyVoiceTtsService.disableAdvancedFlag
        editor[booleanPreferencesKey("quick_character_reading")] = EasyVoiceTtsService.quickCharacterFlag
        editor[booleanPreferencesKey("punctuation_with_sentence")] = EasyVoiceTtsService.punctuationInFlowFlag
        editor[booleanPreferencesKey("smart_number_reading")] = EasyVoiceTtsService.smartNumberFlag
        editor[intPreferencesKey("smart_number_reading_group_size")] = EasyVoiceTtsService.smartNumberGroupSize
    }
    @JvmStatic
    fun voiceRowKey(row: EngineFinder.ScanVoice?): String =
        if (row == null) "Disable#" + localeOf(currentVoiceIso).toString() else row.pkg + "#" + row.locale.toString()
    // Voice setup's rows: every row's order weight (its key -> its index) and,
    // with row 0, the language's own key. Only persistVoiceSetup writes them.
    private fun putVoiceRows(ctx: Context, editor: MutablePreferences) {
        // ONE COMMIT FOR ALL ROWS (owner, 2026-10-01). This was one synchronous
        // disk write PER ROW -- dozens on a language with many voices, on the
        // main thread, on every Previous/Next. The only read below (the
        // language's own key) happens at index 0, before any write, so
        // collecting the puts and committing once leaves the same file.
        //
        // THE STORED COPY IS READ ONLY FOR THAT QUESTION, AND ONLY WHEN NO VOICE
        // WAS PICKED (owner, 2026-11-20): a pick writes the key whatever is
        // stored, so the read is skipped then.
        val rows = currentVoiceRows
        var index = 0
        while (index < rows.size) {
            val row = rows[index]
            val key = voiceRowKey(row)
            // THE LANGUAGE'S OWN KEY IS WRITTEN ONLY ON A CHOICE (2026-09-23).
            // This ran on every persist -- every onPause, every Previous/Next --
            // so merely opening Voice setup wrote whatever row happened to be
            // first over the configuration: in Google mode the rows are Google's
            // alone, so a language set up on any other engine was rewritten to
            // Google; with Google unread, the other way round. Now it is written
            // when the user picked a voice here, or when nothing was stored yet
            // (the first-use default AutoTTS relies on). The order weight (the
            // row's key -> its index) is still written every time; it only sorts
            // the list.
            val ownKey = if (row == null) currentVoiceIso else EngineFinder.iso3Of(row.locale)
            val writeOwn = index == 0 && (currentVoiceChosen || (prefs(ctx)[stringPreferencesKey(ownKey)] ?: "").isEmpty())
            editor[stringPreferencesKey(key)] = index.toString()
            if (writeOwn) editor[stringPreferencesKey(ownKey)] = key
            index++
        }
    }
    // What the screens hold, to the file, in one write -- WITHOUT Voice setup's
    // rows, and so with no read of the stored copy.
    //
    // VOICE SETUP'S ROWS ARE WRITTEN BY VOICE SETUP ALONE (owner, 2026-11-20:
    // "prasist all yah Baki Kyon Rakha"). currentVoiceRows describes the language
    // last open on that screen and stays in memory after the screen is gone, and
    // this function used to write them on every call -- leaving the main screen,
    // Languages and Mode settings, and the scan's publish. So that language's
    // voice was written again over any change made since: a "Delete
    // configuration" made after visiting the language came back at the next
    // start (nothing stored -> the first-use default wrote row 0 again), and,
    // after a pick, a move by Invert TTS or by the scan (an uninstalled engine)
    // was put back. The stored copy was read on every call only for that
    // rows' question. tools/verify/persist/run.sh, "after a visit".
    @JvmStatic
    fun persistAll(ctx: Context) { persistEverything(ctx, withVoiceRows = false) }
    // Voice setup's own save -- its onPause and every Previous/Next: persistAll's
    // write plus that screen's rows. Called from Voice setup only (invariants #34).
    @JvmStatic
    fun persistVoiceSetup(ctx: Context) { persistEverything(ctx, withVoiceRows = true) }
    // ONE COMMIT, NOT SEVEN (owner, 2026-10-01). Every onPause, and every
    // Previous/Next on Voice setup, made seven synchronous disk writes on the
    // main thread, one per part. The parts write disjoint keys in the same
    // order into one editor, and the one read among them (putVoiceRows's own
    // key) is of a key none of the parts before it writes -- so the file is the
    // one the seven commits left (tools/verify/persist/run.sh).
    private fun persistEverything(ctx: Context, withVoiceRows: Boolean) {
        val editor = mutablePreferencesOf()
        val engines = enginesToWrite()?.also { putEngines(editor, it) }
        val voices = voicesToWrite()?.also { putVoiceList(editor, it, EasyVoiceTtsService.dedicatedEnginesFlag) }
        if (withVoiceRows) putVoiceRows(ctx, editor)
        putModeLangs(editor)
        if (languagesKnown) putLanguages(editor, snapshot())
        putMode(editor)
        putFlags(editor)
        // QUEUED, NOT WAITED FOR (owner, 2026-11-20). Memory is the truth since the
        // settings are read once per process; this is its copy on disk. Every
        // leave of four screens and every Previous/Next on Voice setup used to
        // stand the main thread still until the file was written (measured with
        // DataStore 1.3.0: 1.0-1.5 ms with nothing changed, ~2.4 ms with one value).
        // The queue is one write at a time and in order, so nothing that reads the
        // stored copy afterwards (ensureList's rebuild, the scan's) reads it before
        // this has landed. Stated: a process killed within milliseconds of leaving
        // a screen can lose that last change; the file itself is never torn
        // (DataStore writes a temporary file and renames it).
        writeLater(ctx) { it += editor }
        if (engines != null) publishEngines(engines)
        if (voices != null) publishVoices(voices)
    }
    // A content-equal list keeps the OBJECT the service already holds (owner,
    // 2026-10-01). The service caches its parsed voice list by identity
    // (voiceEntries), so handing it a fresh but equal ArrayList on every
    // onPause made the next language switch re-split hundreds of entries.
    private fun publishEngines(engines: ArrayList<String>) {
        if (engines != EasyVoiceTtsService.engineList) EasyVoiceTtsService.engineList = engines
    }
    private fun publishVoices(voices: ArrayList<String>) {
        if (voices != EasyVoiceTtsService.voiceList) EasyVoiceTtsService.voiceList = voices
    }
    @JvmStatic
    fun indexOf(iso3: String): Int = synchronized(languages) { indexed().firstAt[iso3] ?: -1 }
    // The name a language's row shows (its first entry's), or null with no row.
    @JvmStatic
    fun nameOf(iso3: String): String? = synchronized(languages) { indexed().byIso3[iso3]?.get(0)?.displayName }
    // ONE PLACE THAT TURNS A LANGUAGE BACK ON (2026-12-24). "A language is off" had TWO carriers: `disabled`,
    // which the Languages screen and the Home screen write, and the "Disable" sentinel in `enginePkg`, which the
    // voice setup screen's Disable row writes (VoiceRows). Every path that turned a language ON cleared `disabled`
    // and nothing else - so a language switched off from that row and then switched on anywhere else kept
    // enginePkg = "Disable", and every consumer returns early on that string (EasyVoiceTtsService 132, 1908, 4015,
    // 4831), so it never spoke again. One fact, one place: every ON path calls this, so a fourth ON path added
    // later cannot forget the sentinel, which is the failure mode that produced the bug.
    const val DISABLED_ENGINE = "Disable"
    @JvmStatic
    fun setLanguageOn(iso3: String) {
        synchronized(languages) {
            for (entry in languages) {
                if (!entry.iso3.equals(iso3, true)) continue
                entry.disabled = false
                if (entry.enginePkg.equals(DISABLED_ENGINE, true)) {
                    // THE SENTINEL BECOMES AN ENGINE THAT CAN SPEAK IT. An empty package is not "on" either -
                    // every consumer treats it as off - so the choice is the first engine the scan knows speaks
                    // this language, and the built-in engine when the scan knows none.
                    entry.enginePkg = entry.enginePkgs.firstOrNull() ?: EngineFinder.builtInEngine
                }
            }
        }
    }
    // The engine of a language: the FIRST entry with that code -- "Disable" when
    // it is disabled -- or "" when there is none; the built-in engine in Google
    // mode. The header and the answer are logged; the walk that also logged
    // every language before the match is gone with the walk.
    @JvmStatic
    fun engineFor(lang: String, modeInt: Int): String {
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "getEngine4Language " + lang }
        if (modeInt == 3) return EngineFinder.builtInEngine
        var found = false; var disabled = false; var pkg = ""
        synchronized(languages) { indexed().byIso3[lang]?.get(0)?.let { found = true; disabled = it.disabled; pkg = it.enginePkg } }
        if (!found) { EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " res ''" }; return "" }
        if (disabled) { EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " res1 Disable" }; return "Disable" }
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " res " + pkg }
        return pkg
    }
    // The three one-at-a-time slider accessors that stood here (speedFor, volumeFor,
    // pitchFor) are gone (2026-12-25): nothing called them, and voiceParamsFor below is
    // the only reader of the sliders -- one lock for all three.
    // onIsLanguageAvailable / onIsValidVoiceName's question: an entry with that
    // code that is not disabled.
    @JvmStatic
    fun isAvailable(name: String?): Boolean = synchronized(languages) {
        if (name == null) false else indexed().byIso3[name]?.any { !it.disabled } ?: false
    }
    // A language's speed, pitch and volume at once: the first entry whose iso3 is
    // `lang`, else 100 each. Order: speed, pitch, volume.
    @JvmStatic
    fun voiceParamsFor(lang: String): IntArray = synchronized(languages) {
        val entry = indexed().byIso3[lang]?.get(0)
        if (entry == null) intArrayOf(100, 100, 100) else intArrayOf(entry.speed, entry.pitch, entry.volume)
    }
    // What one language load needs, under ONE lock (owner, 2026-10-06: "double
    // double ... ek hi bar mein"):
    //   available  = isAvailable(raw)
    //   rawEngine  = engineFor(raw, modeInt)
    //   locale / engine / variant = voiceTargetFor(lang, modeInt)
    // `raw` is the code as the caller passed it, `lang` its iso3; they are
    // usually the same string.
    class LoadPlan(@JvmField val available: Boolean, @JvmField val rawEngine: String,
                   @JvmField val locale: String, @JvmField val engine: String, @JvmField val variant: String)
    @JvmStatic
    fun loadPlan(raw: String, lang: String, modeInt: Int): LoadPlan = synchronized(languages) {
        val found = indexed()
        val rawEntries = found.byIso3[raw]
        val available = rawEntries?.any { !it.disabled } ?: false
        if (modeInt == 3) return@synchronized LoadPlan(available, EngineFinder.builtInEngine, lang, EngineFinder.builtInEngine, lang)
        val rawFirst = rawEntries?.get(0)
        val entries = found.byIso3[lang]
        val first = entries?.get(0)
        val target = entries?.firstOrNull { usable(it) }
        LoadPlan(available, if (rawFirst == null) "" else if (rawFirst.disabled) "Disable" else rawFirst.enginePkg,
            target?.localeTag ?: "", if (first == null) "" else if (first.disabled) "Disable" else first.enginePkg, target?.variant ?: "")
    }
    // The voice a language loads with. Each part keeps its own rule: the engine
    // is the FIRST entry with that iso3 ("Disable" if it is disabled), while
    // locale and variant come from the first entry that also has a usable
    // engine. Order: locale, engine, variant.
    @JvmStatic
    fun voiceTargetFor(lang: String, modeInt: Int): Array<String> {
        if (modeInt == 3) return arrayOf(lang, EngineFinder.builtInEngine, lang)
        synchronized(languages) {
            val entries = indexed().byIso3[lang] ?: return arrayOf("", "", "")
            val first = entries[0]
            val target = entries.firstOrNull { usable(it) }
            return arrayOf(target?.localeTag ?: "", if (first.disabled) "Disable" else first.enginePkg, target?.variant ?: "")
        }
    }
}
