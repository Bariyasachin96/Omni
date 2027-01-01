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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.IOException

// DataStore, and only DataStore (owner, 2026-10-07/08) - the library's delegate, the library's corruption handler,
// and no migration from the old XML: any build since 2026-10-07 already moved it. CODE_NOTES, "the store and the build".
val Context.settingsStore: DataStore<Preferences> by preferencesDataStore(
    name = LangStore.SETTINGS_NAME,
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)
// The scan has its own file: it was 49,040 of the settings file's 49,075 bytes, so every setting change rewrote
// the whole scan (tools/verify/scanblob). LangStore.migrateScan is the one move.
val Context.scanStore: DataStore<Preferences> by preferencesDataStore(
    name = LangStore.SCAN_NAME,
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)
// App Startup's provider starts LangStore.preload before any component; the log file is set here too, or a
// process a SCREEN started drops every line the screens and the scan log (CODE_NOTES, "the store and the build").
class SettingsPreload : Initializer<Unit> {
    override fun create(context: Context) {
        EasyVoiceLogger.init(context)
        LangStore.preload(context)
        // A VOICE WHOSE DOWNLOAD FINISHED IS INSTALLED HERE, on every process start, whichever component started it:
        // a phone where Easy Voice is not the engine - no bind, no service, no screen - still installs it.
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
    // Writing any of these three fields moves listVersion, so a per-utterance push need not walk the list. CODE_NOTES, LANGSTORE SLICE NQ.
    @Volatile @JvmField var attached = false
    var iso3: String = iso3
        set(value) { field = value; if (attached) LangStore.bumpListVersion() }
    var enginePkg: String = enginePkg
        set(value) { field = value; if (attached) LangStore.bumpListVersion() }
    var disabled: Boolean = false
        set(value) {
            // The probe that settles who clears an attached entry's disabled flag, and why only it can. CODE_NOTES, LANGSTORE SLICE NR.
            if (value && attached && !field) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "disabled set on attached " + iso3 + " by " +
                    Throwable().stackTrace.drop(1).take(4).joinToString(" < ") {
                        it.className.substringAfterLast('.') + "." + it.methodName + ":" + it.lineNumber
                    })
            }
            field = value; if (attached) LangStore.bumpListVersion()
        }
    @JvmField val enginePkgs: java.util.LinkedHashSet<String> = java.util.LinkedHashSet()
}
object LangStore {
    // The DataStore's name: files/datastore/easy_voice_settings.preferences_pb.
    // It is the name the settings have always had, so it stays.
    const val SETTINGS_NAME = "easy_voice_settings"
    // files/datastore/easy_voice_scan.preferences_pb: the saved scan, and nothing else.
    const val SCAN_NAME = "easy_voice_scan"
    // The settings snapshot; a failed read emits empty and writes nothing. CODE_NOTES, LANGSTORE SLICE NS.
    @Volatile private var readFailed = false
    // A READ THAT SUCCEEDS CLEARS THE REFUSAL (2026-12-29, defect). It used to be set and never reset, so ONE transient
    // IOException refused every settings write for the life of the process: a switch the user turned went back to its
    // old position the next time a screen was opened, and the only way out was to kill the app. The flag now means
    // "the last read failed", which is what its reader assumes.
    @JvmStatic
    fun settingsReadFailed(): Boolean = readFailed
    @JvmStatic
    fun prefs(ctx: Context): Preferences = runBlocking {
        var failed = false
        val got = ctx.applicationContext.settingsStore.data
            .catch { ex ->
                if (ex !is IOException) throw ex
                failed = true
                readFailed = true
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, "settings could not be read -- using defaults, saving nothing: $ex")
                emit(emptyPreferences())
            }
            .first()
        if (!failed) readFailed = false
        got
    }
    // Read ahead off the main thread, and the saved scan comes back with it. CODE_NOTES, LANGSTORE SLICE NT.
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
        // THE ANNOUNCEMENTS CHANNEL, BEFORE THE FIRST ANNOUNCEMENT (2026-12-24), on this same background thread: it
        // is in system Settings from the first run, not from the developer's first message.
        preloads.launch { try { Announcements.ensureChannel(app) } catch (_: Throwable) {} }
        // THE DOWNLOAD CHANNEL, FOR THE SAME REASON (2026-12-24): a channel first created by a notification keeps
        // whatever importance it was first created with.
        preloads.launch { try { VoiceDownloadNotice.ensureChannel(app) } catch (_: Throwable) {} }
    }
    // This process's read of the saved scan, set once by the preload; a screen that finds none starts it. CODE_NOTES, LANGSTORE SLICE AEH.
    @Volatile private var preloaded: Deferred<EngineFinder.Restored?>? = null
    // The scan's move: copy first, remove from the settings file last. CODE_NOTES, LANGSTORE SLICE NU.
    @JvmStatic
    suspend fun migrateScan(settings: DataStore<Preferences>, scan: DataStore<Preferences>,
                            key: Preferences.Key<String>) {
        if (scan.data.first()[key] != null) return
        val old = settings.data.first()[key] ?: return
        scan.edit { it[key] = old }
        settings.edit { it.remove(key) }
    }
    private const val SCAN_MEMORY_KEY = "scan_memory"
    // True once the owner has moved the persistent-notification switch themselves. Its job now is the reverse of the job
    // it had on 2026-12-25: it tells a choice apart from the true the OLD default wrote, so the migration in loadFlags can
    // clear that one once and keep a real decision (2027-01-01).
    const val NOTIFICATION_CHOSEN_KEY = "notification_switch_chosen"
    // Called by the persistent-notification switch, and only by it: the key is LangStore's business, not a screen's.
    @JvmStatic
    fun markNotificationChosen(ctx: Context) =
        writeLater(ctx) { it[booleanPreferencesKey(NOTIFICATION_CHOSEN_KEY)] = true }
    // The scan's result as ScanMemory writes it, built on the queue's own thread; null means nothing changed. CODE_NOTES, LANGSTORE SLICE AEI.
    @JvmStatic
    fun saveScanMemory(ctx: Context, build: () -> String?) {
        if (refusedAfterFailedRead(ctx)) return
        val app = ctx.applicationContext
        writes.launch {
            val text = build() ?: return@launch
            app.scanStore.edit { it[stringPreferencesKey(SCAN_MEMORY_KEY)] = text }
        }
    }

    // EVERY WRITE GOES THROUGH ONE QUEUE, so the file sees them in the order the app made them. write() waits for its
    // edit to reach the disk (the screens' onPause and the scan, where the next thing may be the process going away);
    // writeLater() does not (the speaking path and a switch tap). A failed write is logged, never thrown into the caller.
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
    // A WRITE THAT WILL NOT HAPPEN IS SAID OUT LOUD, ONCE: a process that could not read it must not overwrite it. CODE_NOTES, LANGSTORE SLICE AEJ.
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
                    InAppMessage.show(app.getString(R.string.toast_settings_not_saved), long = true)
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
        replaceAll(parseLanguages(settings))
    }
    // The stored list, parsed and nothing else: loadLanguages puts it in memory,
    // CheckVoiceData only reads it (2026-11-21).
    fun parseLanguages(settings: Preferences): ArrayList<LangEntry> {
        val parsed = ArrayList<LangEntry>()
        // language_0 upward to the first empty key: no cap, no gap tolerance. CODE_NOTES, LANGSTORE SLICE NV.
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
    // THE ONE WAY THE LIST IS EVER REPLACED (2026-09-10): built outside the monitor, only the swap inside it, so
    // `languages` stays the leaf lock every order here depends on. A bare clear()+addAll() tore the readers' walk
    // with IndexOutOfBoundsException inside a binder call (CODE_NOTES, "the lock on the language list").
    @JvmStatic
    fun replaceAll(fresh: List<LangEntry>) {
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
        // ONLY WHEN WHAT THE VERSION GUARDS ACTUALLY CHANGED (owner, 2026-10-01): every screen resume rebuilds from
        // the same scan, and bumping anyway threw away the service's detect sets and its onGetVoices list for nothing.
        if (changed) bumpListVersion()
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
    // Moves when the list is replaced or an entry is written; only compared for equality; a lost race still counts. CODE_NOTES, LANGSTORE SLICE AEK.
    @JvmField val listVersion = java.util.concurrent.atomic.AtomicLong()
    // THE SAME SIGNAL, IN A SHAPE A SCREEN CAN COLLECT (2026-12-31, owner through main). A screen showing a language's
    // voice is not the only writer of that choice: the service moves a language off an engine that failed to load
    // (EasyVoiceTtsService.setUpAlternative), and before this the screen kept its own copy in composition state and went
    // on showing the voice the service had just replaced. The version is what every writer already moves, so it is the
    // thing to collect - one owner of the value, one place that moves it, and screens that follow it instead of copying
    // it. Bumped only by bumpListVersion(), beside the counter, so the two can never disagree.
    @JvmField val versionFlow = MutableStateFlow(0L)
    @JvmStatic fun bumpListVersion() { versionFlow.value = listVersion.incrementAndGet() }
    // THE LANGUAGE LIST IS BUILT WHEN WHAT IT IS BUILT FROM CHANGES, NOT PER SCREEN (owner, 2026-11-20): one list in
    // memory, filtered by the screens that show fewer, rebuilt only when an input changes (CODE_NOTES, "the list is
    // built from its inputs").
    private data class ListInputs(
        val voices: List<EngineFinder.ScanVoice>,
        val modeInt: Int,
        val required: List<String>,
        val builtIn: String,
        val displayLocale: String,
        val defaultLocale: String
    )
    @Volatile private var listBuiltFrom: ListInputs? = null
    // The mark that records that this phone has been given a starting point, written by rebuildFromScan in
    // the same edit as the flags it decided. See the never-configured rule there.
    private const val SEEDED_KEY = "languages_seeded"
    @JvmStatic
    fun ensureList(ctx: Context, modeInt: Int) {
        val inputs = ListInputs(
            EngineFinder.lastScanVoices,
            modeInt,
            requiredLangs(modeInt, EasyVoiceTtsService.autoLang,
                EasyVoiceTtsService.mixLatinLang, EasyVoiceTtsService.mixNonLatinLang),
            if (modeInt == 3) EngineFinder.builtInEngine else "",
            java.util.Locale.getDefault(java.util.Locale.Category.DISPLAY).toLanguageTag(),
            java.util.Locale.getDefault().toLanguageTag()
        )
        // Nothing to build from yet: no scan has been applied or restored in this process. The list loaded from the
        // stored copy stays, and nothing is written - a rebuild here would save an empty list over the stored one.
        val nothingKnown = inputs.voices.isEmpty() && EngineFinder.scanState.value.applied == 0
        val built = listBuiltFrom
        if (!nothingKnown && (built == null || built.voices !== inputs.voices || built != inputs)) {
            persistLanguages(ctx)
            replaceAll(rebuildFromScan(ctx, false, modeInt, inputs.required, inputs.voices))
            listBuiltFrom = inputs
            persistLanguages(ctx, later = true)
        }
        // THE REBUILD IS THE CHANGE SIGNAL (2026-12-29): a language selected, disabled or given another engine moves
        // listVersion, and this is where the service is told. It is a version compare inside ensureLanguageState, so a
        // rebuild that changed nothing costs one read - and the detector's sets are pushed there, off the utterance
        // path, which is what pushLanguageSets() used to do from the utterance on every one of these.
        EasyVoiceTtsService.languageStateChanged("the list was rebuilt")
    }
    // What the Voice configuration tab and Voice setup show, in list order; a row's index here is its `lang_index`. CODE_NOTES, LANGSTORE SLICE AER.
    @JvmStatic
    fun voiceView(modeInt: Int): List<LangEntry> = synchronized(languages) {
        val builtIn = EngineFinder.builtInEngine
        val out = ArrayList<LangEntry>()
        var position = 0
        while (position < languages.size) {
            val entry = languages[position]
            position++
            // DUAL AND MULTILINGUAL ARE DELETED (owner, 2026-12-30, through main), so the two modes that showed a PAIR
            // of rows are gone with their pair. What is left: auto and mix show the whole list, google shows the rows
            // its engine offers, and an unknown or unset mode answers google - the same rule 0183 gave none.
            val shown = when (modeInt) {
                2, 4 -> !entry.disabled
                else -> !entry.disabled && entry.enginePkgs.contains(builtIn)
            }
            if (shown) out.add(entry)
        }
        out
    }
    @JvmStatic
    fun voiceEntryAt(modeInt: Int, position: Int): LangEntry? = voiceView(modeInt).getOrNull(position)
    // The language list indexed in memory, rebuilt when listVersion moves. CODE_NOTES, LANGSTORE SLICE NW.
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
    // THE DISK WRITE HAPPENS OUTSIDE THE LIST MONITOR (owner, 2026-10-01): copied under it, written after, in order. CODE_NOTES, LANGSTORE SLICE AET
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
    // `later`: the writes that wait, and what a waiting write costs. CODE_NOTES, LANGSTORE SLICE NX.
    // No list in this process, nothing to write: 20 of 20 restarts lost every language without this guard. CODE_NOTES, LANGSTORE SLICE NY.
    @Volatile private var languagesKnown = false
    // A write that did not happen is said out loud, once; invariants #52 pins the shape. CODE_NOTES, LANGSTORE SLICE NZ.
    @Volatile private var persistSkippedNoted = false
    @JvmStatic
    fun persistLanguages(ctx: Context, later: Boolean = false) {
        if (!languagesKnown) {
            if (!persistSkippedNoted) {
                persistSkippedNoted = true
                EasyVoiceLogger.info(EasyVoiceLogger.TAG,
                    "persistLanguages: no language list in this process yet, so nothing was written")
            }
            return
        }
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
    // Everything "set up" means for one language, undone; the keys are removed, not blanked. CODE_NOTES, LANGSTORE SLICE OA.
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
    fun requiredLangs(modeInt: Int, autoLang: String, mixLatin: String, mixNonLatin: String): ArrayList<String> {
        val out = ArrayList<String>()
        when (modeInt) {
            2, 3 -> { out.add(autoLang); return out }
            4 -> { out.add(mixLatin); out.add(mixNonLatin) }
            else -> return out
        }
        if (EasyVoiceTtsService.numberModeInt == 3) out.add(EasyVoiceTtsService.numberSpecificLang)
        if (EasyVoiceTtsService.punctuationModeInt == 3) out.add(EasyVoiceTtsService.puncSpecificLang)
        if (EasyVoiceTtsService.emojiModeInt == 3) out.add(EasyVoiceTtsService.emojiSpecificLang)
        return out
    }
    // Names sorted by the Collator's own keys, not by a hand fold. CODE_NOTES, LANGSTORE SLICE OB.
    @JvmStatic
    fun <T> sortedByName(items: Collection<T>, name: (T) -> String): List<T> {
        val collator = java.text.Collator.getInstance()
        return items.map { Pair(collator.getCollationKey(name(it)), it) }.sortedBy { it.first }.map { it.second }
    }
    // Three-letter code -> the platform's own two-letter code for it (Locale.getISOLanguages), so a language's row has
    // one name whichever engine spelled it: zho -> zh, deu -> de, nob -> nb. A code with no two-letter form is not in it.
    private val twoLetterOf: Map<String, String> by lazy {
        val map = HashMap<String, String>(256)
        for (iso2 in java.util.Locale.getISOLanguages()) {
            val iso3 = try { localeOf(iso2).isO3Language } catch (_: Exception) { "" }
            if (iso3.isNotEmpty() && !map.containsKey(iso3)) map[iso3] = iso2
        }
        map
    }
    // The name a row shows: the display name of its two-letter code when it has one, else the voice's own. CODE_NOTES, LANGSTORE SLICE AEN.
    @JvmStatic
    fun languageListName(locale: java.util.Locale, iso3: String): String {
        val iso2 = twoLetterOf[iso3]
        if (iso2 != null && !iso2.equals(locale.language, true)) {
            val name = try { languageName(localeOf(iso2)) } catch (_: Exception) { "" }
            if (name.isNotEmpty() && !name.equals(iso2, true)) return name
        }
        return languageName(locale)
    }
    // A LANGUAGE'S AND A COUNTRY'S NAME IN THE PHONE'S LANGUAGE, AS A LIST OR A MENU SHOWS IT (owner, 2026-11-20):
    // ICU's LocaleDisplayNames with CAPITALIZATION_FOR_UI_LIST_OR_MENU over getDisplayLanguage, and libcore's answers
    // for what is not a name. Measured over 305 codes in 906 languages: CODE_NOTES, "names as a list shows them".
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
    // A language's names worked out once per phone language. CODE_NOTES, LANGSTORE SLICE OC.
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
        // ONE ROW PER LANGUAGE (owner, 2026-11-04), keyed by the three-letter code and not by the display name:
        // seenNames, builtIso3 and firstByIso3 below are that decision. Why one code used to split into several rows,
        // and the per-voice work this removed: CODE_NOTES, "one row per language".
        val seenNames = HashSet<String>()
        val builtIso3 = HashSet<String>()
        val firstByIso3 = HashMap<String, LangEntry>()
        val out = ArrayList<LangEntry>()
        // The "_disabled" flag of every language built here whose stored flag is
        // missing or was just changed, written below (see the end of this function).
        val flagsToWrite = LinkedHashMap<String, Boolean>()
        val settings = prefs(ctx)
        // The device's languages start on, everything else off (owner, 2026-12-26) - see CODE_NOTES.
        val neverConfigured = settings[booleanPreferencesKey(SEEDED_KEY)] != true
        val deviceLangs = HashSet<String>()
        if (neverConfigured) {
            val dl = android.os.LocaleList.getDefault()
            for (i in 0 until dl.size()) {
                val iso = EngineFinder.iso3Of(dl[i]).lowercase()
                if (iso.isNotEmpty() && iso != "zxx") deviceLangs.add(iso)
            }
        }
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
                // A scanned language starts cleared, against AutoTTS's default. CODE_NOTES, LANGSTORE SLICE OD.
                val storedDisabled = settings[booleanPreferencesKey(iso3 + "_disabled")]
                entry.disabled = storedDisabled ?: true
                // What starts on, in one place: the mode's requirements and, once per phone, the device's languages. CODE_NOTES, LANGSTORE SLICE OE.
                if (entry.disabled && (required.contains(iso3) ||
                        (neverConfigured && deviceLangs.contains(iso3.lowercase())))) entry.disabled = false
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
        EasyVoiceLogger.info(EasyVoiceLogger.TAG, "rebuild: voices " + voices.size + ", mode " + modeInt +
            ", required " + required + ", never configured " + neverConfigured + ", device " + deviceLangs +
            ", enabled " + out.count { !it.disabled } + " of " + out.size + ", flags " + flagsToWrite.size +
            ", list " + System.identityHashCode(languages) + " version " + listVersion.get())
        if (flagsToWrite.isNotEmpty() || neverConfigured) write(ctx) { editor ->
            for ((iso3, disabled) in flagsToWrite) editor[booleanPreferencesKey(iso3 + "_disabled")] = disabled
            if (neverConfigured) editor[booleanPreferencesKey(SEEDED_KEY)] = true
        }
        // Read back what was written: a count of intended writes is not a stored value.
        run {
            val probe = required.firstOrNull { it.isNotEmpty() } ?: deviceLangs.firstOrNull() ?: ""
            if (probe.isNotEmpty()) {
                val back = try { prefs(ctx)[booleanPreferencesKey(probe + "_disabled")] } catch (_: Throwable) { null }
                EasyVoiceLogger.info(EasyVoiceLogger.TAG, "flags read back: " + probe + "_disabled wrote " +
                    (flagsToWrite[probe]?.toString() ?: "nothing (unchanged)") + ", the store says " +
                    (back?.toString() ?: "absent"))
            }
        }
        return out
    }
    // 5.7.7.26 wraps every c3.n accessor that walks the language list in synchronized (c) -- eleven methods, all reads
    // and persists. The writes live outside c3.n and stay unguarded there, so they stay unguarded here too.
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
    fun checkedStatesFor(pkg: String?, modeInt: Int, autoLang: String, mixLatin: String, mixNonLatin: String): ArrayList<Boolean> {
        synchronized(languages) {
            val out = ArrayList<Boolean>()
            var index = 0
            while (index < languages.size) {
                val entry = languages[index]
                index++
                if (pkg != null && !entry.enginePkgs.contains(pkg)) continue
                when (modeInt) {
                    2, 3 -> if (entry.iso3.equals(autoLang, true)) setLanguageOn(entry.iso3)
                    4 -> if (entry.iso3.equals(mixLatin, true) || entry.iso3.equals(mixNonLatin, true)) setLanguageOn(entry.iso3)
                }
                out.add(!entry.disabled)
            }
            return out
        }
    }
    // The three-letter codes of every language whose row is not disabled, in list order: what this engine offers. CODE_NOTES, LANGSTORE SLICE AEU.
    @JvmStatic
    // ANSWERED FROM THE FILE WHEN NOTHING IS LOADED YET, for CheckVoiceData: the file is read, not loaded. CODE_NOTES, LANGSTORE SLICE AEO.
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
        EasyVoiceTtsService.numberModeInt = (settings[intPreferencesKey("number_mode_language")] ?: 0)
        EasyVoiceTtsService.punctuationModeInt = (settings[intPreferencesKey("punc_mode_language")] ?: 0)
        EasyVoiceTtsService.emojiModeInt = (settings[intPreferencesKey("emoji_mode_language")] ?: 0)
        EasyVoiceTtsService.numberSpecificLang = (settings[stringPreferencesKey("number_specific_language")] ?: "").ifEmpty { deviceIso3 }
        EasyVoiceTtsService.puncSpecificLang = (settings[stringPreferencesKey("punc_specific_language")] ?: "").ifEmpty { deviceIso3 }
        EasyVoiceTtsService.emojiSpecificLang = (settings[stringPreferencesKey("emoji_specific_language")] ?: "").ifEmpty { deviceIso3 }
    }
    @JvmStatic
    fun loadMode(ctx: Context, settings: Preferences) {
        // NONE MODE IS DELETED (owner, 2026-12-30, through main), and nothing replaced it: the fallback that sent a phone
        // with no built-in engine to it went with it. The stored value is read as it is, and the two `when`s below answer
        // a value they do not know with the same mode an unset key gets here - google.
        var index = (settings[intPreferencesKey("auto_mode")] ?: 3)
        // THE DELETED MODES MOVE TO MIX, ONCE (owner, 2026-12-30, through main: "जो लोग मल्टी लैंग्वेज मोड में होंगे, वो
        // ऑटोमैटिकली मिक्स मोड पे चले जाएंगे"). Multilingual (5) was mix's behaviour under a second name, so it lands on
        // mix. DUAL (1) IS INCLUDED BY THIS LANE'S REASONING AND NOT BY HIS WORDS - he named multilingual only; dual was
        // the other two-language mode and mix is the surviving one, so leaving it to fall on google would be the odd
        // one out. The number is WRITTEN, not only interpreted: a deleted value left in the file would be re-read on
        // every start and would come back to life if this branch were ever dropped. Idempotent by construction - after
        // the write the stored value is 4, so this branch is not taken again and a user who picks google afterwards
        // stays on google. Any OTHER unknown value (0, 9, ...) still answers google, as 0183 made it.
        if (index == 1 || index == 5) {
            index = 4
            writeModeOnce(ctx, 4)
        }
        EasyVoiceTtsService.modeInt = index
        EasyVoiceTtsService.localeSpansFlag = (settings[booleanPreferencesKey("locale_spans")] ?: false)
    }
    // THE ONE WRITE THE DELETED MODES NEED (owner, 2026-12-30, through main). It goes through writeLater, not write:
    // loadMode runs while a screen or the service is starting, and a blocking disk write there is the kind of cost this
    // app has spent the day removing. If the write does not land the value in memory is still mix and the next start
    // repeats the migration, which is why it is safe to make it lazy.
    @JvmStatic
    fun writeModeOnce(ctx: Context, mode: Int) {
        writeLater(ctx) { it[intPreferencesKey("auto_mode")] = mode }
    }
    // The reading mode by the name the screens use; it reaches the file with the other settings. CODE_NOTES, LANGSTORE SLICE AEM.
    // NONE IS GONE (owner, 2026-12-30, through main: "उसका वो मोड ही नहीं चाहिए हमें"). 0 is a hole: nothing writes it,
    // loadMode leaves a stored 0 as it found it, and a value this does not know answers google - the same mode an unset
    // key gets - rather than a mode that no longer exists.
    @JvmStatic
    fun readingMode(): String = when (EasyVoiceTtsService.modeInt) {
        1, 4, 5 -> "mix"; 2 -> "auto"; 3 -> "google"; else -> "google"
    }
    @JvmStatic
    fun setReadingMode(mode: String) {
        EasyVoiceTtsService.modeInt = when (mode) {
            "auto" -> 2; "google" -> 3; "mix" -> 4; else -> 3
        }
    }
    // THE LOGGING SWITCH is saved the moment it changes and read first, to seed EasyVoiceLogger. CODE_NOTES, LANGSTORE SLICE AEV.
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
    // Load the statics ONLY if this process has never loaded them: the guard is autoLang, "" only before anything
    // loaded, so a screen restored into a new process cannot write its defaults over the user's settings, and a live
    // edit is never reloaded over. THE ONE LOAD, FOR EVERYONE (owner, 2026-11-19): CODE_NOTES, "the one settings load".
    @JvmStatic
    fun ensureSettings(ctx: Context, given: Preferences? = null) {
        // Every screen reaches here, so every screen knows which engines are the phone's built-in one and ours. CODE_NOTES, LANGSTORE SLICE AEQ.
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
    // A SCREEN BROUGHT BACK STRAIGHT INTO A NEW PROCESS SHOWS WHAT WAS SAVED (2026-12-16, INVARIANTS #53): it waits for
    // this process's scan read and applies it before it builds a list (1), and with no scan at all it names the codes
    // the file holds (2). What each screen showed without this: CODE_NOTES, "a screen in a new process".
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
    // Advanced detection arrives OFF, against AutoTTS's default; do not restore it. CODE_NOTES, LANGSTORE SLICE OG.
    // Backup TTS is a per-language set in one key; nothing stored means off everywhere. CODE_NOTES, LANGSTORE SLICE OH.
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
    // ANNOUNCEMENTS FROM THE DEVELOPER: the switch is written at once, because an announcement may start a process. CODE_NOTES, LANGSTORE SLICE AEW.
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
        // The strip switch is still read and still written (2026-12-30): it is the one switch that survived, because
        // on some OEM phones the accessibility stream is not ours to take. force_accessibility_stream is no longer
        // read - OFF is the force now - and a stored value for it stays in DataStore with nothing to read it.
        EasyVoiceTtsService.stripAudioAttrFlag = (settings[booleanPreferencesKey("strip_audio_attr")] ?: false)
        EasyVoiceTtsService.phoneSpeakerFlag = (settings[booleanPreferencesKey("speech_on_phone_speaker")] ?: false)
        EasyVoiceTtsService.backupLangs = backupLanguagesIn(settings)
        // OFF UNLESS THE USER TURNED IT ON (owner, 2027-01-01): a phone that has never chosen stores nothing, and a stored
        // false is a decision or an absence - both mean OFF. CODE_NOTES, LANGSTORE SLICE OI.
        //
        // AND A true THE OLD DEFAULT WROTE IS NOT A CHOICE (2027-01-01). For six days the switch defaulted ON from Android
        // 17 and the old code wrote that true into the store, so a phone that ran one of those builds holds a value its
        // owner never chose. The marker says which is which: markNotificationChosen is written only when the switch itself
        // moves, so a stored true WITHOUT the marker is the old default and is cleared once, exactly as the old migration
        // wrote it once. A phone whose owner did turn it on carries the marker and keeps it.
        val storedNotification = settings[booleanPreferencesKey("show_notification")] ?: false
        val notificationChosen = settings[booleanPreferencesKey(NOTIFICATION_CHOSEN_KEY)] ?: false
        val writtenByTheOldDefault = storedNotification && !notificationChosen
        val notificationBefore = EasyVoiceTtsService.showNotificationFlag
        EasyVoiceTtsService.showNotificationFlag = storedNotification && !writtenByTheOldDefault
        if (writtenByTheOldDefault) writeLater(ctx) { it[booleanPreferencesKey("show_notification")] = false }
        // ARMED ONLY BY A REAL CHANGE (2026-12-29): the utterance's notification retry is one-shot per instance, so
        // something has to arm it again when the user turns the setting on or off - and only then, which is why this
        // compares instead of arming on every settings emission.
        if (notificationBefore != EasyVoiceTtsService.showNotificationFlag) EasyVoiceTtsService.rearmNotification()
        EasyVoiceTtsService.announcementsFlag = (settings[booleanPreferencesKey(ANNOUNCEMENTS_KEY)] ?: true)
        EasyVoiceTtsService.disableAdvancedFlag = (settings[booleanPreferencesKey("disable_advanced_detection")] ?: false)
        EasyVoiceTtsService.quickCharacterFlag = (settings[booleanPreferencesKey("quick_character_reading")] ?: false)
        EasyVoiceTtsService.punctuationInFlowFlag = (settings[booleanPreferencesKey("punctuation_with_sentence")] ?: true)
        EasyVoiceTtsService.smartNumberFlag = (settings[booleanPreferencesKey("smart_number_reading")] ?: false)
        EasyVoiceTtsService.smartNumberGroupSize = (settings[intPreferencesKey("smart_number_reading_group_size")] ?: 1)
        EasyVoiceTtsService.perAppVoiceFlag = (settings[booleanPreferencesKey("per_app_voice")] ?: false)
        // Dedicated engines is loaded with every other setting, once per process (2026-12-16). CODE_NOTES, LANGSTORE SLICE OJ.
        EasyVoiceTtsService.dedicatedEnginesFlag = (settings[booleanPreferencesKey("dedicated_engines")] ?: false)
        // Loaded ONCE per process. Every change goes to the static and the file together, so reading the file again
        // (MainActivity and the service both call here) could only put an older copy over a newer one.
        if (!perAppLoaded) {
            perAppLoaded = true
            val setups = perAppSetupsIn(settings)
            EasyVoiceTtsService.perAppSetups = setups
        }
    }
    // ==========================================================================
    //  APP VOICE CONFIGURATION (owner, 2026-11-10): each chosen app keeps its OWN list of languages and each of those its own
    //  voice, the same fields the main voice screen sets. While the app is in front, a language set up for it is read
    //  with the app's voice; everything else uses the main setup unchanged.
    //  THE KEYS, AND NOWHERE ELSE (INVARIANTS #4b): per_app_voice, per_app_list, app_<pkg>_langs,
    //  app_<pkg>_<iso3> = "<engine>#<locale>", and its _variant, _speed, _volume, _pitch, _backup. An app or language
    //  taken off a list keeps its keys, so ticking it again brings its voices back; only Delete configuration removes
    //  them. A LANGUAGE TICKED FOR AN APP STARTS WITH NOTHING OF ITS OWN (owner, 2026-11-11): no voice, *Default
    //  variant, every slider at 100. The three passes and their owners' words: CODE_NOTES, "App voice configuration".
    // ==========================================================================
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
    // An app's languages in the order they were ticked; the list is replaced whole, never changed in place. CODE_NOTES, LANGSTORE SLICE AEP.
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
    // A SWITCH TAP DOES NOT WAIT (2026-12-30). This was the one switch written and waited for, on the reason that "a
    // rotation right after the switch reloads the flags, and a queued write could still be on its way" - and that reason
    // does not hold: loadFlags runs once per process behind perAppLoaded, and only while the statics are still unloaded,
    // so a rotation cannot reload it. Every sibling switch is queued (setBackup, setAnnouncements, setAppBackup,
    // persistLogging), and this one is the tap the rule over write() names.
    @JvmStatic
    fun persistPerAppFlag(ctx: Context, on: Boolean) {
        EasyVoiceTtsService.perAppVoiceFlag = on
        // A SWITCH TAP DOES NOT WAIT (2026-12-30): this is the case the rule over write() names in its own words -
        // "writeLater() does not (the speaking path and a switch tap)". The static above is what everything reads, the
        // edit goes on the same single queue in the same order, and the tap no longer stops the main thread on an fsync.
        writeLater(ctx) { it[booleanPreferencesKey("per_app_voice")] = on }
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
            // AN APP THE MAP ALREADY KNOWS KEEPS ITS OBJECT, and one it does not know has no setup in the file either:
            // loadFlags fills this map from that file once per process (perAppLoaded) before any screen can tick a row,
            // so the read that used to stand here answered "nothing set up" every time it could run. It stays for the
            // one state where the map was never loaded, and then it is ONE read for the whole call.
            val known = current[pkg]
            updated[pkg] = when {
                known != null -> known
                perAppLoaded -> AppSetup(pkg, emptyList())
                else -> appSetupIn(settings ?: prefs(ctx).also { settings = it }, pkg)
            }
        }
        EasyVoiceTtsService.perAppSetups = updated
        val joined = updated.keys.joinToString(",")
        // A TICK DOES NOT WAIT (2026-12-30): a row in this list is a switch tap, which the rule over write() gives to
        // writeLater. The map above is what every screen and the speaking path read; the file catches up on the queue.
        writeLater(ctx) {
            if (joined.isEmpty()) it.remove(stringPreferencesKey(PER_APP_LIST_KEY))
            else it[stringPreferencesKey(PER_APP_LIST_KEY)] = joined
        }
    }
    // The app's languages, exactly as listed (its own Add language screen). A language new to the app starts with
    // nothing of the app's own (no voice, *Default, sliders at 100); one ticked again gets back what was set for it in
    // this app before - its keys survive unticking - never the main setup.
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
    // What the voice screen set, to the file. Read from the object the static holds NOW, so it is always the one the
    // speaking path reads. `later`: queued, not waited for - the speaking path's Backup TTS writes this way.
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
    // Everything set up for one language in one app, undone; ticked again later, it starts with nothing of its own. CODE_NOTES, LANGSTORE SLICE AES.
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
    // An app and everything set up for it, gone: its keys removed, matched by exact shape. CODE_NOTES, LANGSTORE SLICE OK.
    // The app key shapes are a list, one line each; retired shapes stay matched by nothing. CODE_NOTES, LANGSTORE SLICE OL.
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
        // No scan in this process, nothing to write: writing put "end" at engine_0 and emptied the list. CODE_NOTES, LANGSTORE SLICE OM.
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
    // One reader for a list stored as numbered keys, with a bound. CODE_NOTES, LANGSTORE SLICE ON.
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
        // The one switch that survived (2026-12-30): it is still saved and still read, so a user who turned it on for
        // an OEM phone keeps it across a restart.
        editor[booleanPreferencesKey("strip_audio_attr")] = EasyVoiceTtsService.stripAudioAttrFlag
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
        // One commit for all the voice rows, because the only read happens before any write. CODE_NOTES, LANGSTORE SLICE OO.
        val rows = currentVoiceRows
        var index = 0
        while (index < rows.size) {
            val row = rows[index]
            val key = voiceRowKey(row)
            // The language's own key is written on a choice, not on every persist. CODE_NOTES, LANGSTORE SLICE OP.
            val ownKey = if (row == null) currentVoiceIso else EngineFinder.iso3Of(row.locale)
            val writeOwn = index == 0 && (currentVoiceChosen || (prefs(ctx)[stringPreferencesKey(ownKey)] ?: "").isEmpty())
            editor[stringPreferencesKey(key)] = index.toString()
            if (writeOwn) editor[stringPreferencesKey(ownKey)] = key
            index++
        }
    }
    // ONE NAME FOR THE WHOLE SAVE (2026-12-31, owner through main: "whether they are used or not, there should not be
    // double things"). This was two functions, persistAll and persistVoiceSetup, differing only by a flag - one job with
    // a parameter wearing two names, and a caller had to choose between them. The flag is the parameter it always was,
    // and its default still leaves Voice setup's rows out, because those are that screen's to write (invariants #34).
    @JvmStatic
    fun persistAll(ctx: Context, withVoiceRows: Boolean = false) { persistEverything(ctx, withVoiceRows) }
    // One commit instead of seven: disjoint keys, one editor, one read of a key written after it. CODE_NOTES, LANGSTORE SLICE OR.
    private fun persistEverything(ctx: Context, withVoiceRows: Boolean) {
        val editor = mutablePreferencesOf()
        val engines = enginesToWrite()?.also { putEngines(editor, it) }
        val voices = voicesToWrite()?.also { putVoiceList(editor, it, EasyVoiceTtsService.dedicatedEnginesFlag) }
        if (withVoiceRows) putVoiceRows(ctx, editor)
        putModeLangs(editor)
        if (languagesKnown) putLanguages(editor, snapshot())
        putMode(editor)
        putFlags(editor)
        // Queued, not waited for: memory is the truth, the file its copy. CODE_NOTES, LANGSTORE SLICE OS.
        writeLater(ctx) { it += editor }
        if (engines != null) publishEngines(engines)
        if (voices != null) publishVoices(voices)
    }
    // A CONTENT-EQUAL LIST KEEPS THE OBJECT the service already holds - it caches its voice list by identity. CODE_NOTES, LANGSTORE SLICE AEX.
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
    // One place that turns a language back on, so a new ON path cannot forget the sentinel. CODE_NOTES, LANGSTORE SLICE OT.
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
    // The engine of a language: the FIRST entry with that code -- "Disable" when it is disabled -- or "" when there
    // is none; the built-in engine in Google mode. The header and the answer are logged.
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
    // The one-at-a-time slider accessors that stood here are gone; voiceParamsFor reads the sliders under one lock. CODE_NOTES, LANGSTORE SLICE AEY.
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
    // What one language load needs, under one lock (owner, 2026-10-06). CODE_NOTES, LANGSTORE SLICE OU.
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
    // The voice a language loads with. Each part keeps its own rule: the engine is the FIRST entry with that iso3
    // ("Disable" if it is disabled), while locale and variant come from the first entry that also has a usable engine.
    // Order: locale, engine, variant.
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
