package com.sachinbaria.easyvoice
import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale
import android.content.Intent
import androidx.datastore.preferences.core.stringPreferencesKey
object VoiceRows {
    private fun voiceKey(row: EngineFinder.ScanVoice?, selectedIso: String): String =
        if (row == null) "Disable#" + localeOf(selectedIso).toString() else row.pkg + "#" + row.locale.toString()
    // THE ENGINE'S WHOLE NAME (owner, 2026-09-29): Compose's Text wraps by itself, so the name is shown and read whole,
    // with no "..." for a reader to speak. Rows of one weight are in the alphabetical order of that whole name.
    fun label(context: Context, row: EngineFinder.ScanVoice?): String {
        if (row == null) return context.getString(R.string.voice_disabled)
        val name = row.engineName
        val base = if (row.locale.country.isNotEmpty()) context.getString(R.string.name_and_detail, name, LangStore.countryName(row.locale.country)) else name
        val shown = if (row.notFound) context.getString(R.string.voice_not_found, base) else base
        // An engine the phone will not connect to stays listed and says so, chosen where it is picked (owner via main, 2026-12-23). CODE_NOTES, VOICEROWS SLICE RZ.
        val why = EngineFinder.unavailableEngine(row.pkg)
        val tail = when (why?.reason) {
            EngineFinder.WHY_SYSTEM -> context.getString(R.string.voice_engine_not_recognised, name)
            EngineFinder.WHY_BOUND -> context.getString(R.string.voice_engine_unavailable, name)
            EngineFinder.WHY_WEDGED -> context.getString(R.string.voice_engine_wedged, name)
            else -> null
        }
        return if (tail == null) shown else shown + ". " + tail
    }
    fun load(context: Context, readingMode: String, selectedIso: String): List<EngineFinder.ScanVoice?> {
        if (selectedIso.isEmpty()) { LangStore.currentVoiceRows = emptyList(); return emptyList() }
        LangStore.currentVoiceIso = selectedIso
        LangStore.currentVoiceChosen = false
        val settings = LangStore.prefs(context)
        val allVoices = EngineFinder.rowsFor(selectedIso)
        val filtered = if (readingMode == "google") allVoices.filter { it.pkg.equals(EngineFinder.builtInEngine, true) } else allVoices
        val rows = ArrayList<EngineFinder.ScanVoice?>(filtered)
        val autoModeC = EasyVoiceTtsService.autoLang
        val mixLatinIso3 = EasyVoiceTtsService.mixLatinLang
        val mixNonLatinIso3 = EasyVoiceTtsService.mixNonLatinLang
        if (readingMode == "auto" && selectedIso != autoModeC) rows.add(null)
        if ((readingMode == "mix" || readingMode == "multilingual") && selectedIso != mixLatinIso3 && selectedIso != mixNonLatinIso3) rows.add(null)
        val sorted = sortedRows(settings, rows, selectedIso)
        val stored = try { settings[stringPreferencesKey(selectedIso)] ?: "" } catch (_: Exception) { "" }
        val pinned = pinConfigured(context, sorted, stored, selectedIso, readingMode) {
            try { settings[stringPreferencesKey(selectedIso + "_variant")] ?: "*Default" }
            catch (_: Exception) { "*Default" }
        }
        LangStore.currentVoiceRows = pinned
        var weightIdx = 0
        while (weightIdx < pinned.size) { EngineFinder.voiceWeights[voiceKey(pinned[weightIdx], selectedIso)] = weightIdx; weightIdx++ }
        return pinned
    }
    // An app's voice walks the same rows and touches none of the language's main setup (owner, 2026-11-10). CODE_NOTES, VOICEROWS SLICE SA.
    fun loadForApp(context: Context, readingMode: String, selectedIso: String, voice: LangStore.AppLangVoice?): List<EngineFinder.ScanVoice?> {
        if (selectedIso.isEmpty()) return emptyList()
        val settings = LangStore.prefs(context)
        val allVoices = EngineFinder.rowsFor(selectedIso)
        val filtered = if (readingMode == "google") allVoices.filter { it.pkg.equals(EngineFinder.builtInEngine, true) } else allVoices
        val rows = ArrayList<EngineFinder.ScanVoice?>(filtered)
        rows.add(null)
        val sorted = sortedRows(settings, rows, selectedIso)
        if (voice == null || !voice.configured()) {
            val out = ArrayList(sorted)
            val at = out.indexOf(null)
            if (at > 0) out.add(0, out.removeAt(at))
            return out
        }
        return pinConfigured(context, sorted, voice.enginePkg + "#" + voice.localeTag, selectedIso, readingMode) { voice.variant }
    }
    // The picked row to the front, without the main setup's bookkeeping.
    fun pickForApp(rows: List<EngineFinder.ScanVoice?>, position: Int): List<EngineFinder.ScanVoice?> {
        val reordered = ArrayList<EngineFinder.ScanVoice?>(rows)
        reordered.add(0, reordered.removeAt(position))
        return reordered
    }
    // The rows in the stored weight order, ties by engine name.
    private fun sortedRows(settings: androidx.datastore.preferences.core.Preferences,
                           rows: List<EngineFinder.ScanVoice?>, selectedIso: String): List<EngineFinder.ScanVoice?> {
        fun voiceOrder(key: String): Int {
            val cached = EngineFinder.voiceWeights[key]
            if (cached != null) return cached
            // Reading a stored weight cannot take the screen down; 1000 is a missing key. CODE_NOTES, VOICEROWS SLICE SB.
            val storedWeight = try {
                (settings[stringPreferencesKey(key)] ?: "1000").toIntOrNull() ?: 1000
            } catch (_: Exception) { 1000 }
            EngineFinder.voiceWeights[key] = storedWeight
            return storedWeight
        }
        // ROWS OF ONE WEIGHT IN THE PHONE LANGUAGE'S ALPHABETICAL ORDER (owner, 2026-11-20): java.text.Collator's own keys,
        // as the language list and the Add app list are sorted.
        fun tieBreakLabel(row: EngineFinder.ScanVoice?): String = if (row == null) "*Disabled" else row.engineName
        // Each row's key and weight are worked out once, then a stable sort (owner, 2026-10-01). CODE_NOTES, VOICEROWS SLICE SC.
        val sorted = if (rows.size < 2) ArrayList(rows) else {
            val collator = java.text.Collator.getInstance()
            val keyed = rows.map { row -> Triple(voiceOrder(voiceKey(row, selectedIso)), collator.getCollationKey(tieBreakLabel(row)), row) }
            keyed.sortedWith(compareBy<Triple<Int, java.text.CollationKey, EngineFinder.ScanVoice?>> { it.first }.thenBy { it.second })
                .map { it.third }
        }
        return sorted
    }
    // The configured voice is always the first row, because the first row is what gets saved (owner, 2026-09-23). CODE_NOTES, VOICEROWS SLICE SD.
    private fun pinConfigured(context: Context, rows: List<EngineFinder.ScanVoice?>, stored: String, selectedIso: String,
                              readingMode: String, savedVariantOf: () -> String): List<EngineFinder.ScanVoice?> {
        val parts = stored.split("#")
        if (parts.size < 2 || parts[0].isEmpty()) return rows
        val out = ArrayList<EngineFinder.ScanVoice?>(rows)
        if (parts[0].equals("disable", true)) {
            val at = out.indexOf(null)
            if (at > 0) out.add(0, out.removeAt(at))
            return out
        }
        if (readingMode == "google" && !parts[0].equals(EngineFinder.builtInEngine, true)) return rows
        val at = out.indexOfFirst { it != null && it.pkg == parts[0] && it.locale.toString() == parts[1] }
        if (at == 0) return rows
        if (at > 0) { out.add(0, out.removeAt(at)); return out }
        val locale = EngineFinder.parseStoredLocale(parts[1])
        if (EngineFinder.iso3Of(locale) != selectedIso) return rows
        val engineName = EngineFinder.engineLabel(context, parts[0])
        val variants = arrayListOf("*Default")
        val savedVariant = savedVariantOf()
        if (savedVariant.isNotEmpty() && savedVariant != "*Default") variants.add(savedVariant)
        out.add(0, EngineFinder.ScanVoice(parts[0], engineName, locale, variants, notFound = true))
        return out
    }
    fun moveToFront(rows: List<EngineFinder.ScanVoice?>, position: Int, selectedIso: String, entry: LangEntry): List<EngineFinder.ScanVoice?> {
        val reordered = ArrayList<EngineFinder.ScanVoice?>(rows)
        val picked = reordered.removeAt(position)
        reordered.add(0, picked)
        LangStore.currentVoiceRows = reordered
        LangStore.currentVoiceChosen = true
        var weightIdx = 0
        while (weightIdx < reordered.size) { EngineFinder.voiceWeights[voiceKey(reordered[weightIdx], selectedIso)] = weightIdx; weightIdx++ }
        // "*Disabled" is a choice: memory says what the file says (2026-11-21). CODE_NOTES, VOICEROWS SLICE SE.
        if (picked != null) { entry.enginePkg = picked.pkg; entry.localeTag = picked.locale.toString() }
        else { entry.enginePkg = "Disable"; entry.localeTag = localeOf(selectedIso).toString() }
        return reordered
    }
    // A variant belongs to one engine's voice; false sends the caller back to *Default (2026-11-11). CODE_NOTES, VOICEROWS SLICE SF.
    fun offersVariant(rows: List<EngineFinder.ScanVoice?>, variant: String): Boolean {
        if (variant.isEmpty() || variant == "*Default") return true
        val picked = rows.firstOrNull() ?: return true
        return picked.variants.any { it.equals(variant, ignoreCase = true) }
    }
    // The saved variant first, then every other one in order (2026-11-21): the sort used to stop one short
    // (AutoTTS's b3() off-by-one), so the last name stayed unsorted at the bottom, and a saved variant the voice no
    // longer offers took a slot of its own - leaving the voice's LAST variant out, unpickable.
    fun variantsFor(rows: List<EngineFinder.ScanVoice?>, savedVariant: String): List<String> {
        if (rows.isEmpty()) return emptyList()
        val picked = rows[0] ?: return emptyList()
        val base = picked.variants.toList()
        if (base.isEmpty()) return emptyList()
        val head = if (savedVariant.isNotEmpty()) savedVariant else base[0]
        val rest = if (savedVariant.isNotEmpty()) base.filter { it != savedVariant } else base.drop(1)
        return listOf(head) + rest.sorted()
    }
    // The Test sentence is the engine's own; sampleProvider answers string, "" or null. CODE_NOTES, VOICEROWS SLICE SG.
    fun speakTest(
        rows: List<EngineFinder.ScanVoice?>,
        variant: String,
        selectedIso: String,
        testClient: TextToSpeech?,
        sampleProvider: ((String, Locale, () -> Unit) -> String?)? = null,
        appPkg: String = "",
        onNoSample: () -> Unit = {},
        // THE WAIT FOR A STARTING ENGINE IS THE SCREEN'S (2026-12-11): true when it has kept the Test to say once that
        // engine has answered (VoiceSetupActivity's testWhenReady); null speaks at once.
        whenReady: ((String, () -> Unit) -> Boolean)? = null,
        // Called with the text about to be spoken, immediately before the client is asked for it: the voice screen takes the
        // audio there (AudioFocus). The retry carries it too, so a Test held for a starting engine asks at the moment it
        // is really said.
        beforeSpeak: ((String) -> Unit)? = null
    ) {
        val row = rows.firstOrNull()
        if (testClient == null || row == null) return
        val voiceLocale = row.locale
        val qualityTag = variant
        val fromEngine = if (sampleProvider == null) "" else {
            val retry = { speakTest(rows, variant, selectedIso, testClient, sampleProvider, appPkg, onNoSample, whenReady, beforeSpeak) }
            sampleProvider(row.pkg, voiceLocale, retry) ?: return
        }
        if (fromEngine.isEmpty()) { onNoSample(); return }
        val spoken = "[EasyVoice:" + row.pkg + ":" + voiceLocale.toString() + ":" + qualityTag + (if (appPkg.isNotEmpty()) ":" + appPkg else "") + "]" + fromEngine
        if (whenReady != null && whenReady(row.pkg) {
                speakTest(rows, variant, selectedIso, testClient, sampleProvider, appPkg, onNoSample, whenReady, beforeSpeak) }) return
        try { beforeSpeak?.invoke(spoken) } catch (_: Throwable) { }
        testClient.speak(spoken, TextToSpeech.QUEUE_FLUSH, null, "EasyVoice_Test")
    }
}

// THE SAMPLE SENTENCE COMES FROM THE ENGINE NOW (owner, 2026-09-16: "har TTS ke paas vah sample text rahata hi hai ...
// hamen alag se likhne ki jarurat nahin hai"). It is the PLATFORM'S OWN PATTERN - Settings'
// getSampleText() fires ACTION_GET_SAMPLE_TEXT and reads EXTRA_SAMPLE_TEXT - and it is an ACTIVITY intent, so
// startActivityForResult is the only way to read it: no background API, no TextToSpeech method, checked in AOSP.
// The answer is OPTIONAL, and since 2026-11-20 nothing of ours stands in.
// WHY IT IS CACHED, an accessibility decision rather than a performance one: an activity round trip is a WINDOW
// CHANGE, and a reader speaks a window's title when it appears. Per engine+locale, so it happens on the FIRST Test
// for a language and never again in the process. An EMPTY string is cached deliberately: "asked, the engine had
// nothing", so a declining engine is not re-asked on every press. CODE_NOTES, "the sample sentence".
object EngineSample {
    private val cache = HashMap<String, String>()
    @JvmStatic fun key(pkg: String, locale: Locale): String = pkg + "|" + locale.toString()
    // null  = never asked, ask now
    // ""    = asked, engine gave nothing -> nothing is read
    // other = the engine's own sentence
    @JvmStatic @Synchronized fun cached(key: String): String? = cache[key]
    @JvmStatic @Synchronized fun put(key: String, text: String) { cache[key] = text }
    // Two-letter language and country codes are sent, as Settings does (owner, 2026-09-24). CODE_NOTES, VOICEROWS SLICE SH.
    @JvmStatic fun intentFor(pkg: String, locale: Locale): Intent {
        val intent = Intent(android.speech.tts.TextToSpeech.Engine.ACTION_GET_SAMPLE_TEXT)
        intent.putExtra("language", IsoCodes.toIso2(EngineFinder.iso3Of(locale)) ?: locale.language)
        intent.putExtra("country", countryIso2(locale.country))
        intent.putExtra("variant", locale.variant)
        intent.setPackage(pkg)
        return intent
    }
    private fun countryIso2(country: String): String {
        if (country.length != 3) return country
        val found = countryCodes.first[country.uppercase(Locale.ROOT)] ?: return country
        // A country whose three-letter form could not be read, ahead of this one in the system's list, ended the old walk
        // early; the map keeps that answer exactly.
        return if (found.first < countryCodes.second) found.second else country
    }
    // Every country's three-letter code -> (its position in the system's list, its two-letter code), the first one for
    // each, built once when Test first asks (owner, 2026-11-20: "Ram mein ..."): the walk asked ICU about every
    // country on every Test press.
    private val countryCodes: Pair<Map<String, Pair<Int, String>>, Int> by lazy {
        val out = HashMap<String, Pair<Int, String>>()
        var firstBad = Int.MAX_VALUE
        val all = Locale.getISOCountries()
        for (position in all.indices) {
            val iso3 = try { localeOf("", all[position]).isO3Country } catch (_: Exception) { firstBad = minOf(firstBad, position); continue }
            out.putIfAbsent(iso3.uppercase(Locale.ROOT), position to all[position])
        }
        out to firstBad
    }
    // The engine's sentence counts only when it is in the language's own script. CODE_NOTES, VOICEROWS SLICE SI.
    @JvmStatic fun fitsLanguage(text: String, locale: Locale): Boolean {
        val expected = expectedScripts(locale) ?: return true
        return dominantScript(text) in expected
    }
    private fun expectedScripts(locale: Locale): Set<Int>? = try {
        val iso2 = IsoCodes.toIso2(EngineFinder.iso3Of(locale)) ?: locale.language
        // A voice whose locale names its script (sr-Latn) is that script; else the language's own, as the system's
        // likely-subtags data gives it.
        val codes = if (locale.script.isNotEmpty()) intArrayOf(android.icu.lang.UScript.getCodeFromName(locale.script))
            else android.icu.lang.UScript.getCode(android.icu.util.ULocale(iso2))
        val ids = HashSet<Int>()
        if (codes != null) for (code in codes) {
            val letters = android.icu.text.UnicodeSet().applyIntPropertyValue(android.icu.lang.UProperty.SCRIPT, code)
            if (letters.size() == 0) continue
            val id = UnicodeTables.scriptOf(letters.charAt(0))
            if (id >= 0) ids.add(id)
        }
        ids.ifEmpty { null }
    } catch (_: Throwable) { null }
    // The app's own Unicode 18 Script table (UnicodeTables.scriptOf), not the phone's: Han, kana, Hangul and Bopomofo
    // are one id there already, and Common, Inherited and Unknown answer -1 (owner, 2026-10-07).
    private fun dominantScript(text: String): Int? {
        val counts = HashMap<Int, Int>()
        var offset = 0
        while (offset < text.length) {
            val cp = text.codePointAt(offset)
            offset += Character.charCount(cp)
            val script = UnicodeTables.scriptOf(cp)
            if (script < 0) continue
            counts[script] = (counts[script] ?: 0) + 1
        }
        return counts.maxByOrNull { it.value }?.key
    }
}

fun voiceLanguageLabels(context: Context, modeInt: Int): List<String> {
    LangStore.ensureList(context, modeInt)
    return LangStore.voiceView(modeInt).map { it.displayName + " (" + it.iso3 + ")" }
}
fun voiceLanguageEngines(modeInt: Int): List<String> =
    LangStore.voiceView(modeInt).map { val pkg = it.enginePkg; if (pkg.isNotEmpty() && !pkg.equals("disable", true)) pkg else "" }
