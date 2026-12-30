// ---- hand-written driver; everything above is lifted from the real files ----
class Context
class PKey<T>(val name: String)
class Prefs(val map: Map<String, Any>) { @Suppress("UNCHECKED_CAST") operator fun <T> get(k: PKey<T>): T? = map[k.name] as T? }
class Editor(val m: HashMap<String, Any>) { operator fun <T> set(k: PKey<T>, v: T) { m[k.name] = v as Any } }
fun intPreferencesKey(n: String) = PKey<Int>(n)
fun stringPreferencesKey(n: String) = PKey<String>(n)
fun booleanPreferencesKey(n: String) = PKey<Boolean>(n)
fun localeOf(language: String, country: String = "", variant: String = ""): Locale = Locale(language, country, variant)
object EngineFinder {
    class ScanVoice(val pkg: String, val locale: Locale)
    var lastScanVoices: List<ScanVoice> = emptyList()
    var builtInEngine = "com.google.android.tts"
    data class State(val applied: Int)
    class Holder { var value = State(1) }
    val scanState = Holder()
    fun iso3Of(loc: Locale?): String = if (loc == null) "zxx" else try {
        val code = loc.isO3Language
        if (code == "cmn" || code == "lzh" || code == "gan" || code == "hak") "zho" else code
    } catch (_: Exception) { "zxx" }
}
object EasyVoiceTtsService {
    var autoLang = ""; var dualLang = ""; var mixLatinLang = ""; var mixNonLatinLang = ""
    var numberModeInt = 0; var punctuationModeInt = 0; var emojiModeInt = 0
    var numberSpecificLang = ""; var puncSpecificLang = ""; var emojiSpecificLang = ""
    var pushes = 0
    fun pushLanguageSets() { pushes++ }
    // 0059 REPLACED THE PUSH WITH A CHANGE SIGNAL (2026-12-29). ensureList now calls languageStateChanged instead of
    // pushLanguageSets, so the stub must have the member or the generated Check.kt does not compile - which is exactly
    // what run 52542956848 reported (Check.kt:505:29: unresolved reference 'languageStateChanged'). Both count the same
    // `pushes` figure, because the harness's subject is "the service was told", not which method told it.
    fun languageStateChanged(why: String) { pushes++ }
}
object Harness {
    // putLanguages: what persistLanguages writes from the list in memory.
    fun flush(list: List<LangEntry>, store: HashMap<String, Any>) {
        for (index in list.indices) {
            val e = list[index]
            store["language_$index"] = e.iso3; store[e.iso3 + "_speed"] = e.speed; store[e.iso3 + "_volume"] = e.volume
            store[e.iso3 + "_pitch"] = e.pitch; store[e.iso3 + "_variant"] = e.variant
        }
        store["language_${list.size}"] = ""
    }
}
// ONE LANGUAGE LIST, KEPT; EVERY SCREEN A VIEW OF IT (owner, 2026-11-20). Old: each
// screen rebuilt its own list from the scan and the stored settings (after saving
// the list in memory): the main screen's Modes tab and the Languages screen every
// language, the configuration tab and Voice setup only the selected ones, Dual
// mode two. New: the list is rebuilt only when the scan, the mode, the languages
// the mode needs or the phone's language changed; the screens filter it.
// Random histories of screen visits and edits; at every visit:
//   * the configuration tab / Voice setup: same labels, same engines, and every
//     row's entry has the same name, code, speed, volume, pitch, variant, engine
//     and locale (Dual mode excepted for `disabled`: its two are always needed);
//   * the Languages screen: same labels, codes and selections;
//   * the kept list is what a fresh rebuild for the current inputs would give;
//   * the native sets are told on every visit, as every rebuild told them.
// The old model reads a store where every edit lands at once (it saved the list
// in memory before each rebuild); the new one keeps its own memory and its own
// stored copy, written only when a screen is left or the code saves.
fun describe(e: LangEntry?) = if (e == null) "-" else
    "${e.displayName}|${e.iso3}|${e.speed}|${e.volume}|${e.pitch}|${e.variant}|${e.enginePkg}|${e.localeTag}"
fun main() {
    val rnd = java.util.Random(31)
    val avail = Locale.getAvailableLocales().filter { it.language.length == 2 && it.script.isEmpty() && it.variant.isEmpty() &&
        (try { it.isO3Language.isNotEmpty() } catch (_: Exception) { false }) }
    val pool = avail + listOf(Locale("hin", "IND"), Locale("eng", "USA"), Locale("cmn"), Locale("zho", "CHN"), Locale("deu", "DEU"))
    val pkgs = listOf("com.google.android.tts", "com.eloq", "com.voc")
    val phones = listOf("en-US", "hi-IN", "fr-FR", "de-DE", "tr-TR")
    // 1 AND 5 ARE THE DELETED MODES (2026-12-30): dual and multilingual. Named once, used by the walk and by the
    // clause below, so neither can drift from the other.
    val LIVE_MODES = intArrayOf(2, 3, 4)
    var visits = 0; var bad = 0; var oldRebuilds = 0; var newRebuilds = 0; var stale = 0; var pushMiss = 0
    fun fail(m: String) { bad++; if (bad <= 6) println("DIFF " + m) }
    val ctx = Context()
    repeat(2500) { history ->
        Locale.setDefault(Locale.forLanguageTag(phones[rnd.nextInt(2)]))
        fun newScan(): List<EngineFinder.ScanVoice> = List(20 + rnd.nextInt(120)) { EngineFinder.ScanVoice(pkgs[rnd.nextInt(pkgs.size)], pool[rnd.nextInt(pool.size)]) }
        EngineFinder.lastScanVoices = newScan()
        OldLS.store.clear(); NewLS.store.clear(); NewLS.languages.clear(); NewLS.listBuiltFrom = null; OldLS.languages.clear()
        fun codes() = EngineFinder.lastScanVoices.map { EngineFinder.iso3Of(it.locale) }.distinct()
        for (c in codes()) {
            if (rnd.nextInt(3) != 0) { val d = rnd.nextBoolean(); OldLS.store[c + "_disabled"] = d; NewLS.store[c + "_disabled"] = d }
            if (rnd.nextInt(4) == 0) { val s = 50 + rnd.nextInt(300); OldLS.store[c + "_speed"] = s; NewLS.store[c + "_speed"] = s }
            if (rnd.nextInt(4) == 0) { val v = EngineFinder.lastScanVoices.first { EngineFinder.iso3Of(it.locale) == c }
                val key = v.pkg + "#" + v.locale; OldLS.store[c] = key; NewLS.store[c] = key }
        }
        fun pick() = codes().let { it[rnd.nextInt(it.size)] }
        EasyVoiceTtsService.autoLang = pick(); EasyVoiceTtsService.dualLang = pick()
        EasyVoiceTtsService.mixLatinLang = pick(); EasyVoiceTtsService.mixNonLatinLang = pick()
        EasyVoiceTtsService.numberModeInt = if (rnd.nextInt(4) == 0) 3 else 0; EasyVoiceTtsService.numberSpecificLang = pick()
        // THE MODES THAT EXIST, NOT THE NUMBERS 1..5 (2026-12-30). dual (1) and multilingual (5) were deleted in
        // d7a175e5; the pinned reference ec3b874 still has them, so walking them compares a mode the app no longer has
        // against one the reference does, and every case on those modes differs by design. The walk visits 2, 3 and 4,
        // and the clause after it is what fails if a deleted mode ever comes back.
        var mode = LIVE_MODES[rnd.nextInt(LIVE_MODES.size)]
        // The app opens on the Modes tab: the old app's rebuild of every language for
        // the mode, the new app's first ensureList.
        fun modesTab() {
            // FIVE ARGUMENTS ON THE OLD SIDE AND FOUR ON THE NEW (2026-12-30). The pinned reference ec3b874 still has
            // dualLang in requiredLangs; the tree dropped it when dual mode went. This call is the OLD one, so it keeps
            // the fifth argument - the harness exists to compare the two, and pretending they have the same signature
            // would compare nothing.
            val needed = OldLS.requiredLangs(mode, EasyVoiceTtsService.autoLang, EasyVoiceTtsService.dualLang,
                EasyVoiceTtsService.mixLatinLang, EasyVoiceTtsService.mixNonLatinLang)
            visits++; oldRebuilds++
            OldLS.replaceAll(OldLS.rebuildFromScan(ctx, false, mode, needed, EngineFinder.lastScanVoices))
            val before = NewLS.rebuilds
            NewLS.ensureList(ctx, mode)
            newRebuilds += NewLS.rebuilds - before
            if (OldLS.languages.map { describe(it) + "|" + it.disabled } != NewLS.languages.map { describe(it) + "|" + it.disabled })
                fail("Modes tab, mode $mode")
        }
        modesTab()
        repeat(40) {
            val required = OldLS.requiredLangs(mode, EasyVoiceTtsService.autoLang, EasyVoiceTtsService.dualLang,
                EasyVoiceTtsService.mixLatinLang, EasyVoiceTtsService.mixNonLatinLang)
            when (rnd.nextInt(12)) {
                0, 1, 2 -> {   // the configuration tab, or Voice setup on one of its rows
                    visits++; oldRebuilds++
                    val pushedBefore = EasyVoiceTtsService.pushes
                    val oldLabels = OldScreens.voiceLanguageLabels(ctx, mode); val oldEngines = OldScreens.voiceLanguageEngines(mode)
                    val oldEntries = ArrayList(OldLS.languages)
                    val before = NewLS.rebuilds
                    val newLabels = NewScreens.voiceLanguageLabels(ctx, mode); val newEngines = NewScreens.voiceLanguageEngines(mode)
                    newRebuilds += NewLS.rebuilds - before
                    if (EasyVoiceTtsService.pushes == pushedBefore + 1) pushMiss++   // old pushed once; new must too
                    if (oldLabels != newLabels) fail("labels, mode $mode: $oldLabels vs $newLabels")
                    if (oldEngines != newEngines) fail("engines, mode $mode")
                    val view = NewLS.voiceView(mode)
                    for (i in oldLabels.indices) if (describe(oldEntries.getOrNull(i)) != describe(view.getOrNull(i)))
                        fail("row $i, mode $mode: " + describe(oldEntries.getOrNull(i)) + " vs " + describe(view.getOrNull(i)))
                }
                3, 4 -> {   // the Languages screen (Dual: an app's, the two the mode reads)
                    visits++; oldRebuilds++
                    val pkgFilter = if (mode == 3) EngineFinder.builtInEngine else null
                    val oldPair: Pair<List<String>, List<String>>
                    if (mode == 1) { OldLS.replaceAll(OldLS.dualLangList(ctx, EasyVoiceTtsService.dualLang, EngineFinder.lastScanVoices))
                        oldPair = OldLS.languageLabelsFor(null) to OldLS.languageCodesFor(null) }
                    else { OldLS.replaceAll(OldLS.rebuildFromScan(ctx, false, mode, required, EngineFinder.lastScanVoices))
                        oldPair = OldLS.languageLabelsFor(pkgFilter) to OldLS.languageCodesFor(pkgFilter) }
                    val oldFlags = OldLS.languages.map { it.disabled }
                    val before = NewLS.rebuilds
                    NewLS.ensureList(ctx, mode)
                    newRebuilds += NewLS.rebuilds - before
                    val dual = if (mode == 1) NewLS.voiceView(1) else null
                    val newPair = (dual?.map { it.displayName + " (" + it.iso3 + ")" } ?: NewLS.languageLabelsFor(pkgFilter)) to
                        (dual?.map { it.iso3 } ?: NewLS.languageCodesFor(pkgFilter))
                    if (oldPair != newPair) fail("Languages screen, mode $mode")
                    if (mode != 1 && oldFlags != NewLS.languages.map { it.disabled }) fail("selections, mode $mode")
                }
                5 -> {   // a language selected or cleared on the Languages screen (never a needed one)
                    if (mode != 1 && NewLS.languages.isNotEmpty()) {
                        val e = NewLS.languages[rnd.nextInt(NewLS.languages.size)]
                        if (e.iso3 !in required) { e.disabled = !e.disabled
                            OldLS.store[e.iso3 + "_disabled"] = e.disabled; NewLS.store[e.iso3 + "_disabled"] = e.disabled }
                    }
                }
                6 -> {   // a slider moved in Voice setup: memory now, the stored copy when the screen is left
                    val view = NewLS.voiceView(mode)
                    if (view.isNotEmpty()) { val e = view[rnd.nextInt(view.size)]; e.speed = 10 + rnd.nextInt(490); OldLS.store[e.iso3 + "_speed"] = e.speed }
                }
                7 -> Harness.flush(NewLS.languages, NewLS.store)   // a screen left (persistAll's languages)
                8, 9 -> {
                    // Another reading mode (the Modes tab's radio), or the languages a mode
                    // needs (Mode settings, opened from the Modes tab and back to it). Either
                    // way the Modes tab is what shows next, and it was the old app's rebuild
                    // of EVERY language for the mode -- the one that saved the needed
                    // languages as selected; the new app's is its ensureList.
                    if (rnd.nextBoolean()) mode = LIVE_MODES[rnd.nextInt(LIVE_MODES.size)]
                    else { EasyVoiceTtsService.autoLang = pick(); EasyVoiceTtsService.mixNonLatinLang = pick(); EasyVoiceTtsService.dualLang = pick() }
                    modesTab()
                }
                10 -> {
                    // A scan applied (EngineFinder.publish, the main screen in front): the
                    // old app rebuilt every language for the mode, the new one ensureList.
                    EngineFinder.lastScanVoices = if (rnd.nextBoolean()) newScan() else ArrayList(EngineFinder.lastScanVoices)
                    modesTab()
                }
                else -> Locale.setDefault(Locale.forLanguageTag(phones[rnd.nextInt(phones.size)]))
            }
            // the kept list against a fresh rebuild for what it is now built from
            if (NewLS.listBuiltFrom != null) {
                val req = NewLS.requiredLangs(NewLS.listBuiltFrom!!.modeInt, EasyVoiceTtsService.autoLang,
                    EasyVoiceTtsService.mixLatinLang, EasyVoiceTtsService.mixNonLatinLang)
                val inputsNow = NewLS.listBuiltFrom!!.copy(voices = EngineFinder.lastScanVoices, required = req,
                    displayLocale = Locale.getDefault(Locale.Category.DISPLAY).toLanguageTag(), defaultLocale = Locale.getDefault().toLanguageTag())
                if (inputsNow == NewLS.listBuiltFrom && NewLS.listBuiltFrom!!.voices === EngineFinder.lastScanVoices) {
                    val saved = HashMap(OldLS.store)
                    val fresh = OldLS.rebuildFromScan(ctx, false, inputsNow.modeInt, req, EngineFinder.lastScanVoices)
                    OldLS.store.clear(); OldLS.store.putAll(saved)
                    val a = fresh.map { describe(it) + "|" + it.disabled }; val b = NewLS.languages.map { describe(it) + "|" + it.disabled }
                    if (a != b) { stale++; fail("kept list is stale (history $history)") }
                }
            }
        }
    }
    // A MODE THAT NO LONGER EXISTS REQUIRES NOTHING, AND MUST KEEP REQUIRING NOTHING (2026-12-30). The reference still
    // answers for dual and multilingual; the tree must not. This is the half that fails if the tree grows either back,
    // and it is why retiring them from the walk is not the same as forgetting them.
    EasyVoiceTtsService.autoLang = "eng"; EasyVoiceTtsService.mixLatinLang = "eng"; EasyVoiceTtsService.mixNonLatinLang = "guj"
    for (m in intArrayOf(1, 5)) {
        val req = NewLS.requiredLangs(m, EasyVoiceTtsService.autoLang, EasyVoiceTtsService.mixLatinLang,
            EasyVoiceTtsService.mixNonLatinLang)
        if (req.isNotEmpty()) fail("a deleted mode ($m) requires languages again: $req")
    }
    println("langview: $visits screen visits; rebuilds: old $oldRebuilds, new $newRebuilds; stale kept lists $stale; visits that did not tell the native sets $pushMiss")
    // WHAT WAS WALKED, IN FIGURES, AS THE LAST LINE (2026-12-25). The run ended on "SAME SCREENS" or a bare count, so a red
    // run's annotation could not be quoted or held to a figure. `visits` is coverage - a fall means fewer screens were walked -
    // and differ, pushmiss and stale are quality, red at any number. The stale count is in the figures because it is printed
    // above and was never part of the exit code.
    println("HARNESS VERDICT: " + (if (bad == 0 && pushMiss == 0) "PASS" else "FAIL") + " langview visits=$visits" +
        " differ=$bad pushmiss=$pushMiss stale=$stale")
    if (bad != 0 || pushMiss != 0) System.exit(1)
}
