
// ---- hand-written driver; everything above is lifted verbatim ----
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
class LangEntry(var iso3: String, var speed: Int, var volume: Int, var pitch: Int, var variant: String, var disabled: Boolean)
const val BACKUP_KEY = "backup_languages"

// THE LOGGER THE LIFTED persistLanguages NOW CALLS (2026-12-26, run 51977379455). The notice that says the write did
// nothing is said through EasyVoiceLogger.info, and this harness lifts LangStore's functions without the class body
// that carries the logger, so the object has to exist here. It keeps the message out of anything this harness
// compares: the assertions read the stored values, not the log, and nothing here asserts on the notice.
object EasyVoiceLogger {
    const val TAG = "t"
    fun info(tag: String, msg: String) {}
}
object Lists { val languages = ArrayList<LangEntry>() }
class Context
object BuildConfig { const val APPLICATION_ID = "com.sachinbaria.easyvoice" }
object EasyVoiceTtsService {
    var engineList: List<String> = emptyList(); var voiceList: List<String> = emptyList(); var dedicatedEnginesFlag = false
    var autoLang = "eng"; var dualLang = "hin"; var mixLatinLang = "eng"; var mixNonLatinLang = "guj"
    var numberModeInt = 0; var punctuationModeInt = 1; var emojiModeInt = 2
    var numberSpecificLang = "eng"; var puncSpecificLang = "hin"; var emojiSpecificLang = "guj"
    var modeInt = 4; var localeSpansFlag = false
    // the strip switch survives (2026-12-30); the force switch it sat beside is gone
    var stripAudioAttrFlag = false
    // THE PINNED REF'S OWN FIELD (2026-12-30, 0157a): the old side's putFlags writes force_accessibility_stream from
    // EasyVoiceTtsService.forceAccessibilityFlag, and the setting was removed from the tree on 2026-12-30. The field stays
    // here so the OLD side compiles, exactly as speakpipe's old arm keeps its own flags; the new side never reads it, and
    // the assertion in main() proves the new side no longer writes the row - so this stand-in cannot hide the setting
    // coming back. Without it the harness does not build at all: "unresolved reference 'forceAccessibilityFlag'".
    var forceAccessibilityFlag = false
    // keepAliveFlag IS THE SAME KIND OF STAND-IN (2026-12-30): the old side's putFlags writes keep_alive_mode from it,
    // and the keep-alive was deleted from the tree that day. The new side neither reads nor writes it, so it cannot hide
    // the setting coming back, and without it the old arm does not build at all: "unresolved reference 'keepAliveFlag'".
    var keepAliveFlag = false
    // engineFallbackFlag IS GONE FROM THE APP (2026-12-30): backup_languages replaced the old global engine_fallback
    // boolean on 2026-10-06, and nothing this harness lifts reads the field any more - the one hit for it in the
    // generated file was this declaration itself. A fake field naming a symbol the tree does not have is a stand-in
    // for nothing, and it is the kind of thing that later reads as coverage.
    var phoneSpeakerFlag = true
    var backupLangs: Set<String> = setOf("hin", "eng")
    var showNotificationFlag = false; var disableAdvancedFlag = false; var quickCharacterFlag = true; var punctuationInFlowFlag = true
    var smartNumberFlag = false; var smartNumberGroupSize = 2
    // the announcements toggle, added with Announcements.kt (2026-12-23): persistFlags
    // writes it, so the stand-in has to hold it.
    var announcementsFlag = true
}
object EngineFinder {
    class ScanVoice(val pkg: String, val locale: java.util.Locale)
    var lastScanEngines: List<String> = emptyList()
    var lastScanVoices: List<ScanVoice> = emptyList()
    fun iso3Of(l: java.util.Locale): String = l.isO3Language
}
fun localeOf(l: String) = java.util.Locale(l)
var currentVoiceRows: List<EngineFinder.ScanVoice?> = emptyList()
var currentVoiceIso = ""
var currentVoiceChosen = false
// A stand-in for the key-value store LangStore used before DataStore (an old
// ref only): puts are buffered per editor, commit applies them in order and
// records whether the list monitor was held at that moment.
class Prefs {
    val map = LinkedHashMap<String, Any>()
    var commits = 0; var commitsUnderLock = 0
    fun getString(k: String, d: String?): String? = map[k] as String? ?: d
    inner class Ed {
        val ops = ArrayList<Pair<String, Any>>()
        fun putString(k: String, v: String) = apply { ops.add(k to v) }
        fun putInt(k: String, v: Int) = apply { ops.add(k to v) }
        fun putBoolean(k: String, v: Boolean) = apply { ops.add(k to v) }
        fun remove(k: String) = apply { ops.add(k to REMOVED) }
        fun commit(): Boolean {
            commits++; if (Thread.holdsLock(Lists.languages)) commitsUnderLock++
            for ((k, v) in ops) if (v === REMOVED) map.remove(k) else map[k] = v; return true
        }
    }
    fun edit() = Ed()
}
inline fun Prefs.edit(commit: Boolean = false, action: Prefs.Ed.() -> Unit) { val e = edit(); e.action(); e.commit() }
val REMOVED = Any()
var current = Prefs()
// Backup TTS became per language on 2026-10-06: the old global
// "engine_fallback" boolean was replaced by "backup_languages". Against a ref
// from before that, those two keys are the intended change and are left out of
// the comparison; every other key must still match. Against a DataStore ref
// every key is compared.
// The screen-reader-on-the-phone switch (2026-11-21) is a key no ref has; it is
// left out here and checked on its own below.
const val PHONE_SPEAKER_KEY = "speech_on_phone_speaker"
// THE ROW A REMOVED SETTING USED TO BE WRITTEN UNDER (2026-12-30, 0157a). The pinned ref writes it; this tree does not,
// because the force switch no longer exists. It is dropped from the comparison by name AND asserted absent on the new side
// in main() - a departure that is only dropped from the comparison is a departure nothing checks, and this one has to stay
// a fact about the tree rather than a licence for the row to come back.
const val FORCE_KEY = "force_accessibility_stream"
// THE KEEP-ALIVE WENT THE SAME WAY, ONE COMMIT LATER (2026-12-30). a62120b6 removed the keep-alive from the app on
// the owner's order, so persistFlags no longer writes this row - and the old side still does, which put the key in
// `lost` on every case that reaches it and read as 4000 differences that said nothing was wrong. Dropped from the
// comparison for the same reason FORCE_KEY is, and ASSERTED the same way below: a row for a setting that no longer
// exists being written again is a failure, not a diff.
const val KEEPALIVE_KEY = "keep_alive_mode"
// THE ANNOUNCEMENTS FLAG'S KEY, NAMED HERE SO A FAILURE CAN NAME IT (2026-12-24): persistFlags began writing
// it in 4c8c9e42, and it is the one key the tip persists that the harness's October ref does not.
const val ANNOUNCEMENTS_KEY = "announcements"
// THE ONE KEY THE TIP NO LONGER WRITES (2026-12-30). dual_mode_language went with dual mode, in d7a175e5 ("dual and
// multilingual modes deleted, and a stored 1 or 5 becomes mix once"). It is named here rather than excused by a
// wildcard, and the set is asserted to be exactly this one entry below, so a SECOND key disappearing fails by name.
const val DUAL_LANG_KEY = "dual_mode_language"
// A VOICE SETUP ROW'S KEY. voiceRowKey builds "<pkg>#<locale>" (or "Disable#<locale>"), and with row 0 the
// language's own key holds that row key - so a row key is one that contains '#' or whose value does.
fun rowKeys(m: Map<String, Any>): Set<String> {
    // "<pkg>#<locale>" or "Disable#<locale>" is a row key by its own shape; the language's own key holds a
    // row key only when it POINTS AT ONE THAT IS IN THE MAP, which is why a seeded "com.before#hi_IN" on a
    // key nothing else names is not counted - a seeded value must not be able to look like a written row.
    val shaped = m.keys.filter { it.contains("#") }.toSet()
    return m.filter { (k, v) -> k.contains("#") || (v is String && v in shaped) }.keys
}
fun comparable(m: Map<String, Any>): HashMap<String, Any> =
    HashMap(m).also { it.remove(PHONE_SPEAKER_KEY); it.remove(FORCE_KEY); it.remove(KEEPALIVE_KEY); if (!OLD_DS) { it.remove("engine_fallback"); it.remove("backup_languages") } }
fun prefs(ctx: Context) = current
// The NEW side (2026-10-07) reads and writes the REAL Jetpack DataStore, one
// fresh store file per case, through the library's own PreferenceDataStoreFactory.
val dsDir: java.io.File = java.nio.file.Files.createTempDirectory("ev-persist-ds").toFile()
var dsSerial = 0
var dsScope: CoroutineScope? = null
lateinit var dsStore: DataStore<Preferences>
var dsCommits = 0; var dsCommitsUnderLock = 0
fun freshStore(seed: Map<String, Any>) {
    dsScope?.cancel()
    val scope = CoroutineScope(Dispatchers.IO + SupervisorJob()); dsScope = scope
    val file = java.io.File(dsDir, "s${dsSerial++}.preferences_pb")
    dsStore = PreferenceDataStoreFactory.create(scope = scope, produceFile = { file })
    runBlocking { dsStore.edit { p -> for ((k, v) in seed) p[stringPreferencesKey(k)] = v as String } }
}
var dsReads = 0
fun dsPrefs(ctx: Context): Preferences { dsReads++; return runBlocking { dsStore.data.first() } }
fun dsWrite(ctx: Context, block: (MutablePreferences) -> Unit) {
    dsCommits++; if (Thread.holdsLock(Lists.languages)) dsCommitsUnderLock++
    runBlocking { dsStore.edit { block(it) } }
}
// What the store holds, as the old file's name -> value map.
fun dsMap(): LinkedHashMap<String, Any> {
    val out = LinkedHashMap<String, Any>()
    for ((k, v) in dsPrefs(Context()).asMap()) out[k.name] = v
    return out
}
fun main() {
    val rnd = java.util.Random(11)
    val isos = listOf("eng", "hin", "guj", "mar", "ara", "zho", "rus")
    val pkgs = listOf("com.google.android.tts", "com.eloq", "com.voc", BuildConfig.APPLICATION_ID)
    val locs = listOf(java.util.Locale("en", "US"), java.util.Locale("hi", "IN"), java.util.Locale("gu"), java.util.Locale("ar"))
    var bad = 0; var cases = 0; var rowsSeen = 0; var oldUnder = 0; var newUnder = 0; var oldCommits = 0; var newCommits = 0; var replacedSame = 0
    var allReads = 0
    val ctx = Context()
    repeat((System.getenv("EV_STEPS") ?: "2000").toInt()) { step ->
        Lists.languages.clear()
        repeat(rnd.nextInt(10)) {
            Lists.languages.add(LangEntry(isos[rnd.nextInt(isos.size)], rnd.nextInt(500), rnd.nextInt(100), rnd.nextInt(200), "v" + rnd.nextInt(4), rnd.nextBoolean()))
        }
        EngineFinder.lastScanEngines = List(rnd.nextInt(5)) { pkgs[rnd.nextInt(pkgs.size)] }
        EngineFinder.lastScanVoices = List(rnd.nextInt(6)) { EngineFinder.ScanVoice(pkgs[rnd.nextInt(pkgs.size)], locs[rnd.nextInt(locs.size)]) }
        EasyVoiceTtsService.dedicatedEnginesFlag = rnd.nextBoolean()
        EasyVoiceTtsService.modeInt = rnd.nextInt(6); EasyVoiceTtsService.autoLang = isos[rnd.nextInt(isos.size)]
        EasyVoiceTtsService.quickCharacterFlag = rnd.nextBoolean(); EasyVoiceTtsService.smartNumberGroupSize = 1 + rnd.nextInt(3)
        currentVoiceRows = List(rnd.nextInt(8)) { if (rnd.nextInt(5) == 0) null else EngineFinder.ScanVoice(pkgs[rnd.nextInt(pkgs.size)], locs[rnd.nextInt(locs.size)]) }
        currentVoiceIso = isos[rnd.nextInt(isos.size)]
        currentVoiceChosen = rnd.nextBoolean()
        // the same starting file for both, sometimes holding the language's own key already
        val seed = LinkedHashMap<String, Any>()
        if (rnd.nextBoolean()) for (iso in isos) if (rnd.nextBoolean()) seed[iso] = "x#y"
        val runs = listOf<(Any) -> Unit>(
            { o -> if (o === OldP) OldP.persistLanguages(ctx) else NewP.persistLanguages(ctx) },
            { o -> if (o === OldP) OldP.persistDisabled(ctx) else NewP.persistDisabled(ctx) },
            // persistEngines and persistVoiceList were compared here until
            // 2026-12-23: they had no caller in the app, so they were removed and
            // the new side has nothing to compare. The keys they wrote are still
            // covered -- persistAll writes engines and voice list through
            // putEngines/putVoiceList, which the two runs below exercise.
            // persistAll writes everything but Voice setup's rows (2026-11-20), and
            // reads nothing: the old one with no rows on screen is what it must equal.
            { o -> if (o === OldP) { val keep = currentVoiceRows; currentVoiceRows = emptyList(); OldP.persistAll(ctx); currentVoiceRows = keep }
                   else { val before = dsReads; NewP.persistAll(ctx); allReads += dsReads - before } },
            // Voice setup's own save is everything the old persistAll wrote, rows included.
            { o -> if (o === OldP) OldP.persistAll(ctx) else NewP.persistAll(ctx, withVoiceRows = true) })
        for ((i, r) in runs.withIndex()) {
            cases++
            EasyVoiceTtsService.engineList = emptyList(); EasyVoiceTtsService.voiceList = emptyList()
            val oldMap: LinkedHashMap<String, Any>
            if (OLD_DS) {
                freshStore(seed); dsCommits = 0; dsCommitsUnderLock = 0; r(OldP)
                oldMap = dsMap(); oldUnder += dsCommitsUnderLock; oldCommits += dsCommits
            } else {
                current = Prefs().also { it.map.putAll(seed) }; r(OldP)
                oldMap = LinkedHashMap(current.map); oldUnder += current.commitsUnderLock; oldCommits += current.commits
            }
            val oldE = EasyVoiceTtsService.engineList; val oldV = EasyVoiceTtsService.voiceList
            EasyVoiceTtsService.engineList = emptyList(); EasyVoiceTtsService.voiceList = emptyList()
            freshStore(seed); dsCommits = 0; dsCommitsUnderLock = 0; r(NewP)
            newUnder += dsCommitsUnderLock; newCommits += dsCommits
            val newMap = dsMap()
            // THE REMOVED SETTING'S ROW IS NOT WRITTEN BY THIS TREE (2026-12-30, 0157a): the force switch is gone, so
            // persistFlags must write no force_accessibility_stream at all. This is what makes dropping the key from the
            // comparison a check rather than a silence.
            if (newMap.containsKey(FORCE_KEY)) {
                bad++
                if (bad < 5) println("DIFF fn#$i step $step: the removed force switch's row is written again: " + FORCE_KEY)
            }
            // AND THE KEEP-ALIVE'S ROW, BY THE SAME RULE (2026-12-30): the setting is gone from the app, so the tip must
            // not write it. Without this the drop above would be a silence rather than a check.
            if (newMap.containsKey(KEEPALIVE_KEY)) {
                bad++
                if (bad < 5) println("DIFF fn#$i step $step: the removed keep-alive's row is written again: " + KEEPALIVE_KEY)
            }
            // #6: the same persist again must keep the service's list OBJECTS
            // (the service caches parsed voices by identity) when content-equal.
            val e1 = EasyVoiceTtsService.engineList; val v1 = EasyVoiceTtsService.voiceList
            freshStore(seed); r(NewP)
            if (EasyVoiceTtsService.engineList == e1 && EasyVoiceTtsService.engineList !== e1) replacedSame++
            if (EasyVoiceTtsService.voiceList == v1 && EasyVoiceTtsService.voiceList !== v1) replacedSame++
            if (EasyVoiceTtsService.engineList != e1 || EasyVoiceTtsService.voiceList != v1) { bad++; println("DIFF repeat persist changed the lists") }
            EasyVoiceTtsService.engineList = e1; EasyVoiceTtsService.voiceList = v1
            // compared as maps: name -> value, what the settings file holds
            // WHAT IS ASSERTED, AND WHY IT IS NOT EQUALITY ANY MORE (2026-12-24). This compared the two
            // maps for equality, which was true when the harness was written and stopped being true twice,
            // both deliberately:
            //   announcements  4c8c9e42 (2026-12-17) made the tip persist a preference the October ref never
            //                  had. Equality turned that into 4000 red cases that said nothing was wrong.
            //                  (speech_on_phone_speaker, a7ac3dcd, is already dropped by comparable().)
            //   the rows       persistAll stopped writing Voice setup's rows on 2026-11-20; the voice-setup save
            //                  writes them, and fn#3 compares those two functions.
            // So each run states what it expects to differ, by name. A THIRD key appearing later is a
            // failure, not a diff nobody reads - which is the whole point of naming these two.
            val a = comparable(oldMap); val b = comparable(newMap)
            val added = b.keys - a.keys; val lost = a.keys - b.keys
            val changed = a.keys.intersect(b.keys).filter { a[it] != b[it] }.toSet()
            val allowed: Set<String> = when (i) {
                // persistAll, both sides: only the announcements flag is new.
                2 -> setOf(ANNOUNCEMENTS_KEY)
                // Voice setup's save against the old persistAll: the flag, and the row keys the old one
                // stopped writing on 2026-11-20.
                3 -> setOf(ANNOUNCEMENTS_KEY) + rowKeys(b)
                else -> emptySet()
            }
            // A LOST KEY IS A DEPARTURE TOO, AND IT IS COUNTED (2026-12-30). Until dual mode went, `lost` was never
            // allowed and a single removed key turned 4000 cases red with the reason only in the dump. It is allowed
            // now BY NAME, and the list is asserted to hold exactly that entry: if a fourth key goes, this fails on
            // the list itself before any case is compared. A named list that cannot grow silently is a record; one
            // that can is a place to hide - the same lesson as oldnewreplay's unclassified family.
            val allowedLost: Set<String> = setOf(DUAL_LANG_KEY)
            if (allowedLost.size != 1) { bad++; println("DIFF the lost-key list grew: " + allowedLost) }
            val unexpectedLost = lost - allowedLost
            val unexpectedAdded = added - allowed
            if (unexpectedAdded.isNotEmpty() || unexpectedLost.isNotEmpty() || changed.isNotEmpty() ||
                oldE != EasyVoiceTtsService.engineList || oldV != EasyVoiceTtsService.voiceList) {
                bad++
                if (bad < 5) println("DIFF fn#$i step $step\n added $added\n unexpected $unexpectedAdded" +
                        "\n lost $lost\n unexpected lost $unexpectedLost\n changed $changed\n old $oldMap\n new $newMap")
            }
            // PERSISTALL DOES NOT WRITE THE VOICE SETUP ROWS, AND THAT IS THE ASSERTION (2026-12-24). fn#3's
            // two sides are different functions on purpose since 2026-11-20: Voice setup's own save writes the
            // rows, persistAll does not. Asserting only that the old arm lacks them would say nothing about the
            // tip, because the harness's ref is older than the change. So the tip's own persistAll is run here
            // and must write no row key at all - the day someone makes persistAll write them again, this fails.
            if (i == 3) {
                freshStore(seed); NewP.persistAll(ctx)
                val rowsInAll = rowKeys(dsMap())
                val rowsInSetup = rowKeys(newMap)
                if (rowsInAll.isNotEmpty()) {
                    bad++
                    if (bad < 5) println("DIFF fn#3 step $step: persistAll wrote voice setup rows again: " +
                            rowsInAll.sorted() + " (persistAll(ctx, true) wrote " + rowsInSetup.sorted() + ")")
                }
                if (rowsInSetup.isNotEmpty()) rowsSeen++
            }
            // written exactly where the other flags are, with the switch's value
            if (newMap.containsKey(PHONE_SPEAKER_KEY) != oldMap.containsKey("keep_alive_mode") ||
                (newMap.containsKey(PHONE_SPEAKER_KEY) && newMap[PHONE_SPEAKER_KEY] != EasyVoiceTtsService.phoneSpeakerFlag)) {
                bad++; if (bad < 5) println("DIFF fn#$i step $step: $PHONE_SPEAKER_KEY")
            }
        }
    }
    // AFTER A VISIT (owner, 2026-11-20): Voice setup is left, the language's own
    // key is then changed somewhere else -- Delete configuration (removed), or
    // Invert TTS / the scan's move off an uninstalled engine (rewritten) -- and
    // another screen is left. That change must stand. The old persistAll wrote
    // the rows of the language last opened on Voice setup on every call.
    var oldUndone = 0; var newUndone = 0; var histories = 0
    repeat((System.getenv("EV_STEPS") ?: "2000").toInt()) {
        val loc = locs[rnd.nextInt(locs.size)]; val iso = loc.isO3Language
        currentVoiceIso = iso
        currentVoiceRows = List(1 + rnd.nextInt(4)) { if (rnd.nextInt(4) == 0) null else EngineFinder.ScanVoice(pkgs[rnd.nextInt(pkgs.size)], loc) }
        currentVoiceChosen = rnd.nextBoolean()
        val seed = LinkedHashMap<String, Any>(); if (rnd.nextBoolean()) seed[iso] = "com.before#" + loc
        val delete = rnd.nextBoolean(); val moved = "com.moved#" + loc
        for (side in listOf<Any>(OldP, NewP)) {
            if (side === OldP && !OLD_DS) continue
            freshStore(seed)
            if (side === OldP) OldP.persistAll(ctx) else NewP.persistAll(ctx, withVoiceRows = true)   // Voice setup left
            dsWrite(ctx) { if (delete) it.remove(stringPreferencesKey(iso)) else it[stringPreferencesKey(iso)] = moved }
            if (side === OldP) OldP.persistAll(ctx) else NewP.persistAll(ctx)          // another screen left
            val now = dsMap()[iso]
            if (if (delete) now != null else now != moved) { if (side === OldP) oldUndone++ else newUndone++ }
        }
        histories++
    }
    // NO LIST IN THIS PROCESS (2026-12-16): a process a screen started holds no
    // language list until the service loads the stored one or a screen with a
    // scan known builds one. Leaving a screen then -- persistAll, Voice setup's
    // save, persistLanguages -- must leave the stored list as it is; the old
    // functions wrote the empty list, so language_0 became the terminator and
    // the next service start had no language at all.
    var oldEmptied = 0; var newEmptied = 0; var noListCases = 0
    repeat((System.getenv("EV_STEPS") ?: "2000").toInt()) {
        val seed = LinkedHashMap<String, Any>()
        val n = 1 + rnd.nextInt(isos.size)
        for (k in 0 until n) seed["language_$k"] = isos[k]
        seed["language_$n"] = ""
        Lists.languages.clear(); currentVoiceRows = emptyList(); currentVoiceChosen = false
        val how = rnd.nextInt(3)
        for (side in listOf<Any>(OldP, NewP)) {
            if (side === OldP && !OLD_DS) continue
            freshStore(seed)
            NewP.languagesKnown = false
            when (how) {
                0 -> if (side === OldP) OldP.persistAll(ctx) else NewP.persistAll(ctx)
                1 -> if (side === OldP) OldP.persistLanguages(ctx) else NewP.persistLanguages(ctx)
                else -> if (side === OldP) OldP.persistAll(ctx) else NewP.persistAll(ctx, withVoiceRows = true)
            }
            val stored = dsMap()
            if ((0..n).any { stored["language_$it"] != seed["language_$it"] }) { if (side === OldP) oldEmptied++ else newEmptied++ }
        }
        NewP.languagesKnown = true
        noListCases++
    }
    println("no list in this process: $noListCases saves, the stored list emptied: old $oldEmptied, new $newEmptied")
    if (newEmptied != 0) bad++
    println("after a visit: $histories histories, the later change undone: old $oldUndone, new $newUndone")
    println("persistAll's reads of the stored copy (new): $allReads")
    if (newUndone != 0 || allReads != 0) bad++
    // THE LABEL SAID ONE THING AND THE FIGURE MEANT ANOTHER (2026-12-25). This line read "rows persistAll must not write seen
    // $rowsSeen", which reads as 1747 violations of the rule that persistAll must not write voice setup rows - and it is not
    // that at all: rowsSeen counts the cases in which the voice-setup save wrote any rows, so it is coverage, and the violation
    // check is the one above that compares the two sets. A figure whose own line names the wrong cause is the same defect as
    // a fetch that blames the network for a missing directory.
    println("cases $cases  differ $bad  cases where the voice setup wrote rows $rowsSeen  content-equal lists replaced on a repeat persist: $replacedSame")
    if (replacedSame != 0) bad++
    println("commits: old $oldCommits ($oldUnder under the list lock)  new $newCommits ($newUnder under the list lock)")
    // WHAT WAS COMPARED, IN FIGURES, AS THE LAST LINE (2026-12-25). The run ended on "IDENTICAL, never under the lock" or the
    // word FAILED, so a red run's annotation carried a word and no figure. `cases` and `voicesetup` are coverage - a fall in
    // either is this harness walking less than it claims - and the four differ figures are quality, red at any number.
    println("HARNESS VERDICT: " + (if (bad == 0 && newUnder == 0) "PASS" else "FAIL") + " persist cases=$cases differ=$bad" +
        " voicesetup=$rowsSeen replaced=$replacedSame underlock=$newUnder allreads=$allReads")
    if (bad != 0 || newUnder != 0) kotlin.system.exitProcess(1)
}
