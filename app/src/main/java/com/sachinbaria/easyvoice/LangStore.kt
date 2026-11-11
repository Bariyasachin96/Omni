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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
// THE PRELOAD'S ENTRY POINT IS THE LIBRARY'S (androidx.startup, 2026-10-08).
// App Startup's InitializationProvider -- already in the APK for emoji2,
// lifecycle-process and profileinstaller -- creates this from its manifest entry
// as the process starts, before the TTS service's onCreate and before any
// screen, and it only starts LangStore.preload's background read. The class is
// the Initializer contract itself (a public no-argument constructor named in the
// manifest; startup-runtime's own R8 rules keep it), not a wrapper.
class SettingsPreload : Initializer<Unit> {
    override fun create(context: Context) = LangStore.preload(context)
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
    private val preloads = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @JvmStatic
    fun preload(ctx: Context) {
        val app = ctx.applicationContext
        preloads.launch { try { app.settingsStore.data.first() } catch (_: Throwable) {} }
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
        if (refusedAfterFailedRead()) return
        val app = ctx.applicationContext
        try { runBlocking { writes.launch { app.settingsStore.edit { block(it) } }.join() } }
        catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "settings write failed: $ex") }
    }
    @JvmStatic
    fun writeLater(ctx: Context, block: (MutablePreferences) -> Unit) {
        if (refusedAfterFailedRead()) return
        val app = ctx.applicationContext
        writes.launch { app.settingsStore.edit { block(it) } }
    }
    private fun refusedAfterFailedRead(): Boolean {
        if (!readFailed) return false
        EasyVoiceLogger.error(EasyVoiceLogger.TAG, "settings write skipped: this process could not read the settings file")
        return true
    }
    @JvmStatic val languages: java.util.ArrayList<LangEntry> = java.util.ArrayList()
    @JvmStatic var currentVoiceIso: String = ""
    @JvmStatic var currentVoiceRows: List<EngineFinder.ScanVoice?> = emptyList()
    // True only once the user has PICKED a voice for currentVoiceIso on this
    // screen (VoiceRows.moveToFront). VoiceRows.load clears it.
    @JvmStatic var currentVoiceChosen: Boolean = false
    @JvmStatic
    fun loadLanguages(ctx: Context) {
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "loadLanguages" }
        val parsed = ArrayList<LangEntry>()
        val settings = prefs(ctx)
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
        // An older build could save one code twice (two rows of one language, see
        // rebuildFromScan); both rows read the same keys, so the second is the
        // first again and is skipped.
        val loadedCodes = HashSet<String>()
        while (true) {
            val iso = settings[stringPreferencesKey("language_$index")] ?: ""
            if (iso.isEmpty()) break
            if (!loadedCodes.add(iso.lowercase(java.util.Locale.ROOT))) { index++; continue }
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
        replaceAll(parsed)
    }
    // THE ONE WAY THE LIST IS EVER REPLACED (2026-09-10), and it exists because
    // every writer skipped the monitor that every reader takes.
    //
    // `languages` is a shared static and the app is ONE process, so the settings
    // screens on the main thread, the synthesis thread inside
    // reloadLanguagesIfMissing, and Android's BINDER threads inside onGetVoices
    // / onIsValidVoiceName / onIsLanguageAvailable all reach it. Those three
    // engine-facing overrides go through availableLanguagesFor, which walks by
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
        val changed = synchronized(languages) {
            val differs = !sameDerivedContent(languages, fresh)
            for (entry in languages) entry.attached = false
            languages.clear()
            languages.addAll(fresh)
            for (entry in fresh) entry.attached = true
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
    // getOrNull is `if (index in 0..lastIndex) get(index) else null` -- two
    // steps against a list another thread can replace between them, so it can
    // throw rather than answer null. Under the monitor it cannot.
    @JvmStatic
    fun entryAt(index: Int): LangEntry? = synchronized(languages) { languages.getOrNull(index) }
    // The first entry set up on this engine (normalised package) with exactly
    // this locale tag: its variant, or null. One walk under the monitor, which
    // stays the leaf lock -- nothing else is taken inside it.
    @JvmStatic
    fun variantForEngineLocale(enginePkg: String, localeTag: String): String? = synchronized(languages) {
        for (index in 0 until languages.size) {
            val entry = languages[index]
            if (entry.enginePkg == enginePkg && entry.localeTag == localeTag) return@synchronized entry.variant
        }
        null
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
    @JvmStatic
    fun persistLanguages(ctx: Context, later: Boolean = false) {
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
    // Compiled ONCE. `"\\p{M}".toRegex()` inside sortKey compiled a fresh Pattern
    // on every call, and sortKey is called from inside a Collator comparator over
    // ~137 languages -- about 2,000 compilations per rebuild, on the path the app
    // takes when it opens. Java's String.replaceAll compiles per call too, so
    // AutoTTS's `c3.n.g` pays the same cost; the output is identical either way,
    // which is what makes hoisting it a speed change and not a behaviour one.
    private val COMBINING_MARKS = "\\p{M}".toRegex()
    private fun sortKey(text: String): String =
        java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFD).replace(COMBINING_MARKS, "")
    // EACH NAME IS FOLDED ONCE, NOT ONCE PER COMPARISON (owner, 2026-10-01).
    // The comparator used to run Normalizer + the regex on BOTH sides of every
    // comparison: about 2,000 folds for ~137 languages, at every rebuild and at
    // the end of every scan. The fold is a pure function of the name, and the
    // sort is the same stable TimSort with the same Collator.compare on the same
    // folded strings, so the order is identical (tools/verify/sortkeys/run.sh).
    @JvmStatic
    fun <T> sortedByName(items: Collection<T>, name: (T) -> String): List<T> {
        val collator = java.text.Collator.getInstance()
        val keyed = items.map { Pair(sortKey(name(it)), it) }
        return keyed.sortedWith { left, right -> collator.compare(left.first, right.first) }.map { it.second }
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
            val name = try { localeOf(iso2).getDisplayLanguage() } catch (_: Exception) { "" }
            if (name.isNotEmpty() && !name.equals(iso2, true)) return name
        }
        return locale.getDisplayLanguage()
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
        // the two lookups are made once per language. Same entries, same order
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
        val namesOf = HashMap<String, Triple<String, String, String>>()
        val out = ArrayList<LangEntry>()
        // The "_disabled" flag of every language built here whose stored flag is
        // missing or was just changed, written below (see the end of this function).
        val flagsToWrite = LinkedHashMap<String, Boolean>()
        val settings = prefs(ctx)
        for (scanVoice in voices) {
            val named = namesOf.getOrPut(scanVoice.locale.language) {
                val code = EngineFinder.iso3Of(scanVoice.locale)
                Triple(scanVoice.locale.getDisplayLanguage(), code, languageListName(scanVoice.locale, code))
            }
            val name = named.first
            val iso3 = named.second
            val iso3Key = iso3.lowercase(java.util.Locale.ROOT)
            val pkg = scanVoice.pkg
            if (modeInt == 3 && !pkg.equals(EngineFinder.builtInEngine, true)) continue
            if (!builtIso3.contains(iso3Key) && !seenNames.contains(name)) {
                seenNames.add(name)
                builtIso3.add(iso3Key)
                val entry = LangEntry(named.third, iso3, 100, 100, 100, "", "", "*Default")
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
        return out
    }
    @JvmStatic
    fun dualLangList(ctx: Context, dualLang: String, voices: List<EngineFinder.ScanVoice>): ArrayList<LangEntry> {
        // One row per language here too (see rebuildFromScan): English listed as
        // en_US by one engine and eng_USA by another is ONE row, named "English".
        val seenNames = ArrayList<String>()
        val builtIso3 = HashSet<String>()
        val out = ArrayList<LangEntry>()
        val settings = prefs(ctx)
        for (scanVoice in voices) {
            val name = scanVoice.locale.getDisplayLanguage()
            val iso3 = EngineFinder.iso3Of(scanVoice.locale)
            if (!iso3.equals("eng", true) && !iso3.equals(dualLang, true) || seenNames.contains(name)) continue
            if (!builtIso3.add(iso3.lowercase(java.util.Locale.ROOT))) continue
            seenNames.add(name)
            val entry = LangEntry(languageListName(scanVoice.locale, iso3), iso3, 100, 100, 100, "", "", "*Default")
            entry.volume = settings[intPreferencesKey(iso3 + "_volume")] ?: 100
            entry.pitch = settings[intPreferencesKey(iso3 + "_pitch")] ?: 100
            entry.speed = settings[intPreferencesKey(iso3 + "_speed")] ?: 100
            entry.variant = settings[stringPreferencesKey(iso3 + "_variant")] ?: "*Default"
            entry.enginePkg = ""
            entry.localeTag = ""
            entry.disabled = settings[booleanPreferencesKey(iso3 + "_disabled")] ?: false
            val stored = settings[stringPreferencesKey(iso3)] ?: ""
            if (stored != "") {
                val parts = stored.split("#")
                if (parts.size >= 2) { entry.enginePkg = parts[0]; entry.localeTag = parts[1] }
            }
            out.add(entry)
        }
        val sorted = sortedByName(out) { it.displayName }
        out.clear(); out.addAll(sorted)
        return out
    }
    @JvmStatic
    // 5.7.7.26 wraps every c3.n accessor that walks the language list in
    // synchronized (c) -- eleven methods, all reads and persists. The writes
    // live outside c3.n and stay unguarded there, so they stay unguarded here
    // too. Kotlin monitors are reentrant, so nesting these costs nothing.
    fun dualLanguageLabels(dualLang: String): ArrayList<String> {
        synchronized(languages) {
            val out = ArrayList<String>()
            var index = 0
            while (index < languages.size) {
                val entry = languages[index]
                index++
                if (!entry.iso3.equals("eng", true) && !entry.iso3.equals(dualLang, true)) continue
                out.add(entry.displayName + " (" + entry.iso3 + ")")
            }
            return out
        }
    }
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
                    1 -> if (entry.iso3.equals(dualLang, true)) entry.disabled = false
                    2, 3 -> if (entry.iso3.equals(autoLang, true)) entry.disabled = false
                    4, 5 -> if (entry.iso3.equals(mixLatin, true) || entry.iso3.equals(mixNonLatin, true)) entry.disabled = false
                }
                out.add(!entry.disabled)
            }
            return out
        }
    }
    @JvmStatic
    fun availableLanguagesFor(pkg: String?, iso3Only: Boolean): ArrayList<String> {
        synchronized(languages) {
            val out = ArrayList<String>()
            var index = 0
            while (index < languages.size) {
                val entry = languages[index]
                index++
                if (pkg != null && !entry.enginePkgs.contains(pkg) || entry.disabled) continue
                if (!iso3Only) out.add(entry.displayName + " (" + entry.iso3 + ")") else out.add(entry.iso3)
            }
            return out
        }
    }
    @JvmStatic
    fun loadModeLangs(ctx: Context) {
        val settings = prefs(ctx)
        val deviceIso3 = try {
            val index = java.util.Locale.getDefault().isO3Language
            if (index == "cmn" || index == "lzh" || index == "gan" || index == "hak") "zho" else index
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
    fun loadMode(ctx: Context) {
        val settings = prefs(ctx)
        var index = (settings[intPreferencesKey("auto_mode")] ?: 3)
        if (index == 3) {
            EngineFinder.attach(ctx)
            if (EngineFinder.builtInEngine.isEmpty()) index = 0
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
    fun loggingEnabled(ctx: Context): Boolean = (prefs(ctx)[booleanPreferencesKey("logging_enabled")] ?: false)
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
    @JvmStatic
    fun ensureLoaded(ctx: Context) {
        // Every screen reaches here, so every screen knows which engines are
        // the phone's built-in one and ours, even when the statics were loaded
        // earlier by another path.
        EngineFinder.attach(ctx)
        if (EasyVoiceTtsService.autoLang.isNotEmpty()) return
        loadModeLangs(ctx)
        loadMode(ctx)
        loadFlags(ctx)
    }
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
    @JvmStatic
    fun loadFlags(ctx: Context) {
        val settings = prefs(ctx)
        EasyVoiceTtsService.stripAudioAttrFlag = (settings[booleanPreferencesKey("strip_audio_attr")] ?: false)
        EasyVoiceTtsService.forceAccessibilityFlag = (settings[booleanPreferencesKey("force_accessibility_stream")] ?: false)
        EasyVoiceTtsService.keepAliveFlag = (settings[booleanPreferencesKey("keep_alive_mode")] ?: false)
        EasyVoiceTtsService.backupLangs = backupLanguagesIn(settings)
        EasyVoiceTtsService.showNotificationFlag = (settings[booleanPreferencesKey("show_notification")] ?: false)
        EasyVoiceTtsService.disableAdvancedFlag = (settings[booleanPreferencesKey("disable_advanced_detection")] ?: false)
        EasyVoiceTtsService.quickCharacterFlag = (settings[booleanPreferencesKey("quick_character_reading")] ?: false)
        EasyVoiceTtsService.punctuationInFlowFlag = (settings[booleanPreferencesKey("punctuation_with_sentence")] ?: true)
        EasyVoiceTtsService.smartNumberFlag = (settings[booleanPreferencesKey("smart_number_reading")] ?: false)
        EasyVoiceTtsService.smartNumberGroupSize = (settings[intPreferencesKey("smart_number_reading_group_size")] ?: 1)
        EasyVoiceTtsService.perAppVoiceFlag = (settings[booleanPreferencesKey("per_app_voice")] ?: false)
        // Loaded ONCE per process. Every change goes to the static and the file
        // together (the functions below), so the static is never older than the
        // file; reading the file again -- MainActivity and the service both call
        // here -- could only put an older copy over a newer one, or replace the
        // objects a voice screen is editing.
        if (!perAppLoaded) {
            perAppLoaded = true
            val setups = perAppSetupsIn(settings)
            if (settings[booleanPreferencesKey(MAIN_COPIES_UNDONE_KEY)] != true) undoMainCopies(ctx, settings, setups)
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
    //  opened with the Configuration tab's values; that copy is gone, and what
    //  it left behind is undone once (undoMainCopies).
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
    // WHAT THE SECOND PASS COPIED IN, UNDONE ONCE (owner, 2026-11-11). That
    // build started every language ticked for an app as a copy of its main setup
    // -- the main voice (engine, locale and variant), speed, volume and pitch --
    // and saved the copy, so those voice screens still open with the
    // Configuration tab's values. Whatever is still exactly the main setup goes
    // back to the default: each slider that equals the main one, and the voice
    // (engine, locale and variant, as one) when nothing at all of it was changed
    // for the app. Anything set differently for the app -- another voice, another
    // variant, a slider moved -- stays as it is. Without that build nothing here
    // is the main setup's copy except what was set to match it, which reads the
    // same with no voice of the app's own (the language then keeps its main
    // voice in the app). Every language an app ever had is looked at, ticked
    // now or not, since ticking one again brings its keys back. Marked done in
    // the same write, so it runs once.
    private const val MAIN_COPIES_UNDONE_KEY = "per_app_main_copies_undone"
    private fun undoMainCopies(ctx: Context, settings: Preferences, setups: Map<String, AppSetup>) {
        val undone = ArrayList<Pair<String, AppLangVoice>>()
        for (pkg in csvIn(settings, PER_APP_LIST_KEY)) {
            val own = Regex("^" + Regex.escape(appVoiceKey(pkg, "")) + "([a-z]{3})_variant$")
            val iso3s = LinkedHashSet<String>()
            setups[pkg]?.langs?.forEach { iso3s.add(it.iso3) }
            for (key in settings.asMap().keys) own.matchEntire(key.name)?.let { iso3s.add(it.groupValues[1]) }
            for (iso3 in iso3s) {
                val voice = setups[pkg]?.voiceFor(iso3) ?: appLangVoiceIn(settings, pkg, iso3)
                val main = (settings[stringPreferencesKey(iso3)] ?: "").split("#")
                val sameVoice = main.size >= 2 && voice.enginePkg == main[0] && voice.localeTag == main[1] &&
                    voice.variant == (settings[stringPreferencesKey(iso3 + "_variant")] ?: "*Default")
                val sameSpeed = voice.speed == (settings[intPreferencesKey(iso3 + "_speed")] ?: 100)
                val sameVolume = voice.volume == (settings[intPreferencesKey(iso3 + "_volume")] ?: 100)
                val samePitch = voice.pitch == (settings[intPreferencesKey(iso3 + "_pitch")] ?: 100)
                var changed = false
                // The voice only when NOTHING of it was changed for the app: with a
                // slider moved or Backup TTS on, the copied voice is the one those
                // were set for, and without it they would do nothing.
                if (voice.configured() && sameVoice && sameSpeed && sameVolume && samePitch && !voice.backup) {
                    voice.enginePkg = ""; voice.localeTag = ""; voice.variant = "*Default"; changed = true
                }
                if (sameSpeed && voice.speed != 100) { voice.speed = 100; changed = true }
                if (sameVolume && voice.volume != 100) { voice.volume = 100; changed = true }
                if (samePitch && voice.pitch != 100) { voice.pitch = 100; changed = true }
                if (changed) undone.add(pkg to copyOf(voice))
            }
        }
        writeLater(ctx) {
            for ((pkg, voice) in undone) putAppLangVoice(it, pkg, voice)
            it[booleanPreferencesKey(MAIN_COPIES_UNDONE_KEY)] = true
        }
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
    // ticked now or not, and the six keys of the first one-voice-per-app design
    // (app_<pkg>_engine, _locale, _variant, _speed, _volume, _pitch). Matched by
    // those exact shapes, so another app whose package merely starts the same
    // way ("com.x" and "com.x_y") is untouched.
    @JvmStatic
    fun deleteAppSetup(ctx: Context, pkg: String) {
        val updated = LinkedHashMap(EasyVoiceTtsService.perAppSetups)
        updated.remove(pkg)
        EasyVoiceTtsService.perAppSetups = updated
        val joined = updated.keys.joinToString(",")
        val own = Regex("^app_" + Regex.escape(pkg) +
            "_(langs|engine|locale|variant|speed|volume|pitch|[a-z]{3}(_variant|_speed|_volume|_pitch|_backup)?)$")
        write(ctx) {
            if (joined.isEmpty()) it.remove(stringPreferencesKey(PER_APP_LIST_KEY))
            else it[stringPreferencesKey(PER_APP_LIST_KEY)] = joined
            for (key in it.asMap().keys.toList()) if (own.matches(key.name)) it -= key
        }
    }
    @JvmStatic
    fun persistEngines(ctx: Context) {
        val engines = enginesToWrite() ?: return
        write(ctx) { putEngines(it, engines) }
        publishEngines(engines)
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
    @JvmStatic
    fun persistVoiceList(ctx: Context) {
        val voices = voicesToWrite() ?: return
        val dedicated = EasyVoiceTtsService.dedicatedEnginesFlag
        write(ctx) { putVoiceList(it, voices, dedicated) }
        publishVoices(voices)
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
    @JvmStatic
    fun persistModeLangs(ctx: Context) {
        // Filled HERE, on the caller's thread, from the statics as they are now;
        // the queued write only merges it in.
        val delta = mutablePreferencesOf()
        putModeLangs(delta)
        write(ctx) { it += delta }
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
    @JvmStatic
    fun persistMode(ctx: Context) {
        // Filled HERE, on the caller's thread, from the statics as they are now;
        // the queued write only merges it in.
        val delta = mutablePreferencesOf()
        putMode(delta)
        write(ctx) { it += delta }
    }
    private fun putMode(editor: MutablePreferences) {
        editor[intPreferencesKey("auto_mode")] = EasyVoiceTtsService.modeInt
        editor[booleanPreferencesKey("locale_spans")] = EasyVoiceTtsService.localeSpansFlag
    }
    @JvmStatic
    fun persistFlags(ctx: Context) {
        // Filled HERE, on the caller's thread, from the statics as they are now;
        // the queued write only merges it in.
        val delta = mutablePreferencesOf()
        putFlags(delta)
        write(ctx) { it += delta }
    }
    private fun putFlags(editor: MutablePreferences) {
        editor[booleanPreferencesKey("strip_audio_attr")] = EasyVoiceTtsService.stripAudioAttrFlag
        editor[booleanPreferencesKey("force_accessibility_stream")] = EasyVoiceTtsService.forceAccessibilityFlag
        editor[booleanPreferencesKey("keep_alive_mode")] = EasyVoiceTtsService.keepAliveFlag
        editor[stringPreferencesKey(BACKUP_KEY)] = EasyVoiceTtsService.backupLangs.sorted().joinToString(",")
        editor[booleanPreferencesKey("show_notification")] = EasyVoiceTtsService.showNotificationFlag
        editor[booleanPreferencesKey("disable_advanced_detection")] = EasyVoiceTtsService.disableAdvancedFlag
        editor[booleanPreferencesKey("quick_character_reading")] = EasyVoiceTtsService.quickCharacterFlag
        editor[booleanPreferencesKey("punctuation_with_sentence")] = EasyVoiceTtsService.punctuationInFlowFlag
        editor[booleanPreferencesKey("smart_number_reading")] = EasyVoiceTtsService.smartNumberFlag
        editor[intPreferencesKey("smart_number_reading_group_size")] = EasyVoiceTtsService.smartNumberGroupSize
    }
    @JvmStatic
    fun voiceRowKey(row: EngineFinder.ScanVoice?): String =
        if (row == null) "Disable#" + localeOf(currentVoiceIso).toString() else row.pkg + "#" + row.locale.toString()
    @JvmStatic
    fun persistVoiceRows(ctx: Context) {
        val delta = mutablePreferencesOf()
        if (putVoiceRows(prefs(ctx), delta)) write(ctx) { it += delta }
    }
    // True when there was a row to write.
    private fun putVoiceRows(settings: Preferences, editor: MutablePreferences): Boolean {
        // ONE COMMIT FOR ALL ROWS (owner, 2026-10-01). This was one synchronous
        // disk write PER ROW -- dozens on a language with many voices, on the
        // main thread, on every Previous/Next. The only read below (the
        // language's own key) happens at index 0, before any write, so
        // collecting the puts and committing once leaves the same file.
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
            val writeOwn = index == 0 && (currentVoiceChosen || (settings[stringPreferencesKey(ownKey)] ?: "").isEmpty())
            editor[stringPreferencesKey(key)] = index.toString()
            if (writeOwn) editor[stringPreferencesKey(ownKey)] = key
            index++
        }
        return rows.isNotEmpty()
    }
    @JvmStatic
    // ONE COMMIT, NOT SEVEN (owner, 2026-10-01). Every onPause, and every
    // Previous/Next on Voice setup, made seven synchronous disk writes on the
    // main thread, one per part. The parts write disjoint keys in the same
    // order into one editor, and the one read among them (putVoiceRows's own
    // key) is of a key none of the parts before it writes -- so the file is the
    // one the seven commits left (tools/verify/persist/run.sh).
    fun persistAll(ctx: Context) {
        val settings = prefs(ctx)
        val editor = mutablePreferencesOf()
        val engines = enginesToWrite()?.also { putEngines(editor, it) }
        val voices = voicesToWrite()?.also { putVoiceList(editor, it, EasyVoiceTtsService.dedicatedEnginesFlag) }
        putVoiceRows(settings, editor)
        putModeLangs(editor)
        putLanguages(editor, snapshot())
        putMode(editor)
        putFlags(editor)
        write(ctx) { it += editor }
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
    fun indexOf(iso3: String): Int {
        synchronized(languages) {
            for (index in languages.indices) if (iso3 == languages[index].iso3) return index
            return -1
        }
    }
    @JvmStatic
    fun engineFor(lang: String, modeInt: Int): String {
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "getEngine4Language " + lang }
        if (modeInt == 3) return EngineFinder.builtInEngine
        // The per-entry test below decides only whether to LOG the entry, so it
        // is not evaluated at all while logging is off (owner, 2026-10-01): it
        // was a case-insensitive compare per language per call, for nothing.
        val logging = EasyVoiceLogger.isLoggingEnabled()
        synchronized(languages) {
            var index = 0
            while (index < languages.size) {
                val entry = languages[index]
                index++
                if (logging && entry.enginePkg.isNotEmpty() && !entry.enginePkg.equals("disable", true) && !entry.disabled) EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "- " + entry.iso3 + " " + entry.enginePkg }
                if (lang == entry.iso3) {
                    if (entry.disabled) { EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " res1 Disable" }; return "Disable" }
                    EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " res " + entry.enginePkg }
                    return entry.enginePkg
                }
            }
        }
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " res ''" }
        return ""
    }
    @JvmStatic
    fun localeFor(lang: String, modeInt: Int): String {
        synchronized(languages) {
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "getVoice4Language " + lang }
            if (modeInt == 3) return lang
            var index = 0
            while (index < languages.size) {
                val entry = languages[index]
                index++
                if (entry.enginePkg.isEmpty() || entry.enginePkg.equals("disable", true) || entry.disabled) continue
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " -" + entry.iso3 + " -> " + entry.localeTag }
                if (lang != entry.iso3) continue
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " Found " + entry.localeTag }
                return entry.localeTag
            }
            return ""
        }
    }
    @JvmStatic
    fun variantFor(lang: String, modeInt: Int): String {
        synchronized(languages) {
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { "getVariant4Language " + lang }
            if (modeInt == 3) return lang
            var index = 0
            while (index < languages.size) {
                val entry = languages[index]
                index++
                if (entry.enginePkg.isEmpty() || entry.enginePkg.equals("disable", true) || entry.disabled) continue
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " -" + entry.iso3 + " -> " + entry.variant }
                if (lang != entry.iso3) continue
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { " Found " + entry.variant }
                return entry.variant
            }
            return ""
        }
    }
    @JvmStatic fun speedFor(lang: String): Int = synchronized(languages) { var index = 0; while (index < languages.size) { val entry = languages[index]; index++; if (lang == entry.iso3) return@synchronized entry.speed }; return@synchronized 100 }
    @JvmStatic fun volumeFor(lang: String): Int = synchronized(languages) { var index = 0; while (index < languages.size) { val entry = languages[index]; index++; if (lang == entry.iso3) return@synchronized entry.volume }; return@synchronized 100 }
    @JvmStatic fun pitchFor(lang: String): Int = synchronized(languages) { var index = 0; while (index < languages.size) { val entry = languages[index]; index++; if (lang == entry.iso3) return@synchronized entry.pitch }; return@synchronized 100 }
    // onIsLanguageAvailable / onIsValidVoiceName's question, answered without
    // building the list: availableLanguagesFor(null, true).contains(name) made
    // a fresh ArrayList of every enabled iso3 on each call, and a screen
    // reader's one language change asks it two or three times (owner,
    // 2026-10-01). Same test: an entry that is not disabled, iso3 equal.
    @JvmStatic
    fun isAvailable(name: String?): Boolean = synchronized(languages) {
        var index = 0
        while (index < languages.size) {
            val entry = languages[index]
            index++
            if (!entry.disabled && entry.iso3 == name) return@synchronized true
        }
        return@synchronized false
    }
    // speedFor, pitchFor and volumeFor in one walk: the first entry whose iso3
    // is `lang`, else 100 each -- exactly what the three separate walks give.
    // Order: speed, pitch, volume.
    @JvmStatic
    fun voiceParamsFor(lang: String): IntArray = synchronized(languages) {
        var index = 0
        while (index < languages.size) {
            val entry = languages[index]
            index++
            if (lang == entry.iso3) return@synchronized intArrayOf(entry.speed, entry.pitch, entry.volume)
        }
        return@synchronized intArrayOf(100, 100, 100)
    }
    // What one language load needs, in ONE walk under ONE lock (owner,
    // 2026-10-06: "double double ... ek hi bar mein"). onLoadLanguage used to
    // walk the list for isAvailable(raw), again for voiceTargetFor(lang), and
    // the prefetch a third time for engineFor(raw) before calling it. Each
    // field keeps the rule of the function it replaces:
    //   available  = isAvailable(raw)
    //   rawEngine  = engineFor(raw, modeInt) with logging off
    //   locale / engine / variant = voiceTargetFor(lang, modeInt)
    // `raw` is the code as the caller passed it, `lang` its iso3; they are
    // usually the same string and the walk serves both.
    class LoadPlan(@JvmField val available: Boolean, @JvmField val rawEngine: String,
                   @JvmField val locale: String, @JvmField val engine: String, @JvmField val variant: String)
    @JvmStatic
    fun loadPlan(raw: String, lang: String, modeInt: Int): LoadPlan = synchronized(languages) {
        val google = modeInt == 3
        var available = false
        var rawEngine: String? = if (google) EngineFinder.builtInEngine else null
        var engine: String? = if (google) EngineFinder.builtInEngine else null
        var locale: String? = if (google) lang else null
        var variant: String? = if (google) lang else null
        var index = 0
        while (index < languages.size && (!available || rawEngine == null || engine == null || locale == null)) {
            val entry = languages[index]
            index++
            val iso3 = entry.iso3
            if (iso3 == raw) {
                if (!available && !entry.disabled) available = true
                if (rawEngine == null) rawEngine = if (entry.disabled) "Disable" else entry.enginePkg
            }
            if (iso3 == lang) {
                if (engine == null) engine = if (entry.disabled) "Disable" else entry.enginePkg
                if (locale == null && !(entry.enginePkg.isEmpty() || entry.enginePkg.equals("disable", true) || entry.disabled)) {
                    locale = entry.localeTag
                    variant = entry.variant
                }
            }
        }
        LoadPlan(available, rawEngine ?: "", locale ?: "", engine ?: "", variant ?: "")
    }
    // localeFor, engineFor and variantFor in one walk, without their log lines
    // (onLoadLanguage calls the three logging ones while logging is on, so the
    // log stays what it was). Each keeps its own rule: the engine is the FIRST
    // entry with that iso3 ("Disable" if it is disabled), while locale and
    // variant come from the first entry that also has a usable engine.
    // Order: locale, engine, variant.
    @JvmStatic
    fun voiceTargetFor(lang: String, modeInt: Int): Array<String> {
        if (modeInt == 3) return arrayOf(lang, EngineFinder.builtInEngine, lang)
        synchronized(languages) {
            var engine: String? = null
            var locale: String? = null
            var variant: String? = null
            var index = 0
            while (index < languages.size && (engine == null || locale == null)) {
                val entry = languages[index]
                index++
                if (lang != entry.iso3) continue
                if (engine == null) engine = if (entry.disabled) "Disable" else entry.enginePkg
                if (locale == null && !(entry.enginePkg.isEmpty() || entry.enginePkg.equals("disable", true) || entry.disabled)) {
                    locale = entry.localeTag
                    variant = entry.variant
                }
            }
            return arrayOf(locale ?: "", engine ?: "", variant ?: "")
        }
    }
}
