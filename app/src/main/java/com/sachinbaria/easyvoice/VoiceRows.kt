package com.sachinbaria.easyvoice
import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale
import android.content.Intent
import androidx.datastore.preferences.core.stringPreferencesKey
object VoiceRows {
    private fun voiceKey(row: EngineFinder.ScanVoice?, selectedIso: String): String =
        if (row == null) "Disable#" + localeOf(selectedIso).toString() else row.pkg + "#" + row.locale.toString()
    // THE ENGINE'S WHOLE NAME (owner, 2026-09-29: the component's way, not a
    // hand-made one). This used to be abbreviateEngineName's "Speech ...
    // Google" -- AutoTTS cut the name by hand because its Spinner row was one
    // line wide. Compose's Text wraps a long label by itself, so the name is
    // shown and read whole, with no "..." for a screen reader to speak. Rows of
    // one weight are in the alphabetical order of that whole name (sortedRows).
    // The null row is "*Disabled" on every voice screen, an app's included
    // (owner, 2026-11-10: "voice setup wali Jo screen Hai vaise hi aani chahie
    // Jaise configuration Mein"). In an app it means no voice of the app's own:
    // the language keeps its main voice there.
    fun label(context: Context, row: EngineFinder.ScanVoice?): String {
        if (row == null) return context.getString(R.string.voice_disabled)
        val name = row.engineName
        val base = if (row.locale.country.isNotEmpty()) context.getString(R.string.name_and_detail, name, LangStore.countryName(row.locale.country)) else name
        val shown = if (row.notFound) context.getString(R.string.voice_not_found, base) else base
        // AN ENGINE THE PHONE WILL NOT CONNECT TO SAYS SO, HERE, WHERE IT IS CHOSEN (owner via main, 2026-12-23).
        // The engine stays listed and stays choosable -- dropping it is what made Google vanish before -- but
        // its row carries the sentence, and because this is the row's own text a screen reader speaks it when
        // the row is reached and again when it is chosen. The mark is cleared by the next scan that reads the
        // engine (EngineFinder.unavailableEngine).
        // THE REASON PICKS THE SENTENCE (owner via main, 2026-12-23). They are two different situations with
        // different advice: one is only the engine's own developer's to fix, the other can change on its own.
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
    // AN APP'S VOICE FOR A LANGUAGE (per-app voice, owner 2026-11-10): the same
    // rows as the language's own screen -- the same voices, the same Google-mode
    // filter, the same order -- and the "*Disabled" row, which here means no
    // voice of the app's own (the language keeps its main voice in the app). An
    // app has no required languages, so that row is always offered. The app's
    // chosen voice is pinned first exactly as a language's is (pinConfigured);
    // with none chosen the "*Disabled" row is. Nothing here touches
    // currentVoiceRows, currentVoiceChosen or the weights: those describe the
    // language's MAIN setup, and persistVoiceSetup writes them back as such.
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
    // The picked row to the front, for an app's screen: moveToFront without the
    // main setup's bookkeeping.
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
            // toIntOrNull, and a try, because this reads STORAGE rather than a
            // literal: `.toInt()` threw NumberFormatException on anything that is
            // not a number, and reading the key as a string throws
            // ClassCastException if it was ever stored as a number. Both land inside the Voice
            // setup screen's composition, so they are a crash on a screen the
            // owner opens once per language.
            //
            // 1000 is what a MISSING key already
            // answers -- "unranked" -- so a corrupt entry now sorts last instead
            // of taking the screen down, and valid data behaves exactly as before.
            val storedWeight = try {
                (settings[stringPreferencesKey(key)] ?: "1000").toIntOrNull() ?: 1000
            } catch (_: Exception) { 1000 }
            EngineFinder.voiceWeights[key] = storedWeight
            return storedWeight
        }
        // ROWS OF ONE WEIGHT IN THE PHONE LANGUAGE'S ALPHABETICAL ORDER OF THE
        // ENGINE NAME THEY SHOW (owner, 2026-11-20: "jo Collator jaisi aur bhi
        // classes ... sab kar do"): java.text.Collator's own keys, as the
        // language list (LangStore.sortedByName) and the Add app list are sorted.
        // It compared AutoTTS's abbreviation of the name -- cut for a one-line
        // Spinner, "Speech ... Google" -- letter by letter, ignoring only case.
        fun tieBreakLabel(row: EngineFinder.ScanVoice?): String = if (row == null) "*Disabled" else row.engineName
        // Each row's weight and tie-break key are worked out ONCE (owner,
        // 2026-10-01); the comparator used to rebuild both keys and look both
        // weights up on every comparison. A stable sort, so rows of one weight
        // and one name keep the scan's order (tools/verify/uilists). A single row
        // is never compared, so it is not looked up either -- as before.
        val sorted = if (rows.size < 2) ArrayList(rows) else {
            val collator = java.text.Collator.getInstance()
            val keyed = rows.map { row -> Triple(voiceOrder(voiceKey(row, selectedIso)), collator.getCollationKey(tieBreakLabel(row)), row) }
            keyed.sortedWith(compareBy<Triple<Int, java.text.CollationKey, EngineFinder.ScanVoice?>> { it.first }.thenBy { it.second })
                .map { it.third }
        }
        return sorted
    }
    // THE CONFIGURED VOICE IS ALWAYS THE FIRST ROW (2026-09-23, owner: "Google
    // ... uska voice sab ko chala jata hai ... aisa kuchh karo ki vah jaaye hi
    // na").
    //
    // The first row IS the selection: the screen shows it as the chosen voice,
    // and LangStore.persistVoiceSetup writes it back as "<iso3> = <pkg>#<locale>"
    // on every save of Voice setup -- its onPause, and before EVERY
    // Previous/Next. The rows were built only from what the last scan could read and
    // ordered only by the stored weights, so whenever the configured engine was
    // not read (Google failing a scan, a process restored straight onto this
    // screen with no scan in it) or its weight was missing, some other row came
    // first and was written over the configuration. Walking the languages with
    // Next did that to every one of them in a row -- all of Google's languages
    // reassigned or disabled without the owner touching anything.
    //
    // So the stored configuration decides the first row: the matching row is
    // moved up, and a configured voice the scan did not return is shown anyway,
    // marked as not found. Persisting then writes back exactly what was stored.
    // Only picking a different voice (moveToFront) changes the configuration.
    // With nothing configured the weight order stands, as before.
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
        // "*DISABLED" IS A CHOICE TOO (2026-11-21). The stored key gets
        // "Disable#<locale>" (voiceRowKey), but the entry in memory kept the voice
        // it had, so the language went on speaking with it -- and the Configuration
        // tab showed it -- until the process started again and read the file.
        // Now memory says what the file says.
        if (picked != null) { entry.enginePkg = picked.pkg; entry.localeTag = picked.locale.toString() }
        else { entry.enginePkg = "Disable"; entry.localeTag = localeOf(selectedIso).toString() }
        return reordered
    }
    // A VARIANT IS ONE ENGINE'S VOICE NAME (2026-11-11). Picking another voice
    // used to leave the variant of the one before it in place: the new voice's
    // variant list then opened on a name that voice does not have (variantsFor
    // puts the saved variant first, whatever it is), and the engine was asked
    // for a voice it does not know and fell back to its default. False when the
    // first row is a voice that does not offer `variant`, so the caller goes
    // back to *Default; a variant the new voice does offer stays.
    fun offersVariant(rows: List<EngineFinder.ScanVoice?>, variant: String): Boolean {
        if (variant.isEmpty() || variant == "*Default") return true
        val picked = rows.firstOrNull() ?: return true
        return picked.variants.any { it.equals(variant, ignoreCase = true) }
    }
    // The saved variant first, then every other one in order (2026-11-21). The
    // sort used to stop one short (Arrays.sort(ordered, 1, slotCount - 1): its end
    // is exclusive, AutoTTS's b3() off-by-one), so the last name stayed unsorted at
    // the bottom; and a saved variant the voice no longer offers took a slot of
    // its own, so the voice's LAST variant was left out and could not be picked.
    fun variantsFor(rows: List<EngineFinder.ScanVoice?>, savedVariant: String): List<String> {
        if (rows.isEmpty()) return emptyList()
        val picked = rows[0] ?: return emptyList()
        val base = picked.variants.toList()
        if (base.isEmpty()) return emptyList()
        val head = if (savedVariant.isNotEmpty()) savedVariant else base[0]
        val rest = if (savedVariant.isNotEmpty()) base.filter { it != savedVariant } else base.drop(1)
        return listOf(head) + rest.sorted()
    }
    // THE SENTENCE IS THE ENGINE'S OWN, AND ONLY THE ENGINE'S (owner, 2026-11-20:
    // "auto TTS wala ... test ke liye alag se ... text ... uski koi jarurat hi nahin
    // hai ... jo engine hai vahan se hi directly ... direct uthao"). The table of
    // sentences of our own (AutoTTS's c3.f0, SampleTexts.kt) is gone. See
    // EngineSample for why asking is an activity round trip.
    //
    // `sampleProvider` answers three ways, and the middle one is what makes the
    // window change happen at most once per language:
    //     a non-empty string -> the engine's own sentence, speak it
    //     ""                 -> asked already, the engine gave none (or one in
    //                           another language's script): nothing is spoken,
    //                           and onNoSample says so
    //     null               -> it has gone to ASK; do not speak, it will call
    //                           `retry` when the answer lands
    // With no provider there is nothing to ask, so nothing is spoken either.
    //
    // `retry` is this same call with this same arguments, so the second pass
    // finds the cache populated and speaks. It cannot loop: the provider always
    // writes the key before replaying, even when the engine answered nothing.
    // `variant` is the voice's variant (the language's own, or an app's);
    // `appPkg`, on an app's screen, rides in the prefix as a fifth field so the
    // service reads the rate, volume and pitch from that app's voice.
    fun speakTest(
        rows: List<EngineFinder.ScanVoice?>,
        variant: String,
        selectedIso: String,
        testClient: TextToSpeech?,
        sampleProvider: ((String, Locale, () -> Unit) -> String?)? = null,
        appPkg: String = "",
        onNoSample: () -> Unit = {},
        // THE WAIT FOR A STARTING ENGINE IS THE SCREEN'S (2026-12-11): given the
        // engine's package and a retry, it answers true when it has kept the
        // Test to say it once that engine has answered (VoiceSetupActivity's
        // testWhenReady), false to speak now. Null speaks at once, as before.
        whenReady: ((String, () -> Unit) -> Boolean)? = null,
        // Called with the text about to be spoken, immediately before the client
        // is asked for it: the voice screen takes the audio there (AudioFocus).
        // The retry below carries it too, so a Test held for a starting engine
        // asks for the audio at the moment it is really said.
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

// THE SAMPLE SENTENCE COMES FROM THE ENGINE NOW (owner, 2026-09-16):
// "har TTS ke paas vah sample text rahata hi hai ... hamen alag se likhne ki
// jarurat nahin hai."
//
// They are right, and it is the PLATFORM'S OWN PATTERN: Android Settings does
// exactly this in `TextToSpeechSettings.getSampleText()` -- fire
// ACTION_GET_SAMPLE_TEXT at the engine, read EXTRA_SAMPLE_TEXT off the result.
//
// THREE THINGS FROM THE AOSP SOURCE DECIDE THE SHAPE, and each is why this file
// is bigger than "ask the engine":
//
//  1. IT IS AN ACTIVITY, NOT A BINDER CALL. `ACTION_GET_SAMPLE_TEXT` carries
//     `@SdkConstant(SdkConstantType.ACTIVITY_INTENT_ACTION)`, so the only way to
//     read it is startActivityForResult and a result callback. There is no
//     background API and no method on TextToSpeech -- checked, not assumed.
//  2. THE ANSWER IS OPTIONAL. The Javadoc says the result *may* contain
//     EXTRA_SAMPLE_TEXT, and Settings catches ActivityNotFoundException, because
//     an engine need not declare the activity at all. Since 2026-11-20 nothing of
//     ours stands in: an engine that gives no sentence gets none read for it
//     (speakTest's onNoSample says so), on the owner's word.
//  3. AOSP hedges on the request side: "This is currently a hidden private API.
//     The intent extras and the intent action should be made public if we intend
//     to make this a public API. We fall back to using a canned set of strings if
//     this doesn't work." The extras below are the ones its own Javadoc documents
//     and the ones Settings sends.
//
// WHY IT IS CACHED, and this is the accessibility decision rather than a
// performance one. An activity round trip is a WINDOW CHANGE, and a screen
// reader speaks a window's title when a window appears -- this app has spent
// three sessions making each screen introduce itself exactly once. Caching per
// engine+locale means the round trip happens on the FIRST Test for a language
// and never again for the life of the process: every later press is byte for
// byte the instant, silent path it is today.
//
// An empty string is cached deliberately and means "asked, the engine had
// nothing" -- so a language whose engine declines is not re-asked on every
// press. Only a genuine failure to launch leaves the key absent.
object EngineSample {
    private val cache = HashMap<String, String>()
    @JvmStatic fun key(pkg: String, locale: Locale): String = pkg + "|" + locale.toString()
    // null  = never asked, ask now
    // ""    = asked, engine gave nothing -> nothing is read
    // other = the engine's own sentence
    @JvmStatic @Synchronized fun cached(key: String): String? = cache[key]
    @JvmStatic @Synchronized fun put(key: String, text: String) { cache[key] = text }
    // The three extras are what TextToSpeech.Engine.ACTION_GET_SAMPLE_TEXT's own
    // Javadoc lists -- language, country, variant -- and `setPackage` is what
    // aims it at the engine that will actually speak, rather than at whichever
    // engine the system would resolve. Both are copied from Settings.
    //
    // TWO-LETTER CODES, as Settings sends (2026-09-24, owner: "Vocalizer ... Hindi
    // ke liye configure ... test button ... English ke liye bol raha hai"). Settings
    // passes the voice's Locale.getLanguage()/getCountry(), which for the locales
    // Android builds are "hi" / "IN". Some engines name their voices with
    // three-letter locales ("hin" / "IND"), and passing those back unchanged asked
    // the engine for a language it does not recognise under that spelling -- and
    // an engine that does not recognise the request answers with its default
    // sentence, which is English. So the codes are turned into the two-letter
    // form first; a code with no two-letter form is sent as it is.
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
        // A country whose three-letter form could not be read, ahead of this one
        // in the system's list, ended the old walk early (its try answered the code
        // unchanged); the map keeps that answer exactly.
        return if (found.first < countryCodes.second) found.second else country
    }
    // Every country's three-letter code -> (its position in the system's list,
    // its two-letter code), the first one for each, and the position of the first
    // country with no three-letter code. Built once, when Test first asks
    // (owner, 2026-11-20: "Ram mein ..."); the walk asked ICU about every country
    // on every Test press.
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
    // THE ENGINE'S SENTENCE IS USED ONLY WHEN IT IS WRITTEN IN THE LANGUAGE'S OWN
    // SCRIPT. An engine that does not know the language it was asked for can still
    // answer LANG_AVAILABLE with its default sentence, and the owner then heard
    // the Hindi voice read English. Which script to expect comes from the SYSTEM
    // (2026-11-20, the table of our own sentences being gone): ICU's
    // UScript.getCode for the language (Android's CLDR data: Devanagari for Hindi,
    // Latin for French; Katakana, Hiragana and Han for Japanese; the voice's own
    // script when its locale names one, as sr-Latn does), each script
    // turned into the app's own Unicode 18 script (UnicodeTables.scriptOf) through
    // the first letter the system lists for it (UnicodeSet of that script). The
    // engine's text must be mostly in one of them, counted with the same table,
    // whose Han, kana and Hangul are one script. A language the system knows no
    // script for gives nothing to compare against, and the engine's sentence is
    // taken as it is. Not caught: an English sentence for another Latin-script
    // language -- the script cannot tell those apart.
    @JvmStatic fun fitsLanguage(text: String, locale: Locale): Boolean {
        val expected = expectedScripts(locale) ?: return true
        return dominantScript(text) in expected
    }
    private fun expectedScripts(locale: Locale): Set<Int>? = try {
        val iso2 = IsoCodes.toIso2(EngineFinder.iso3Of(locale)) ?: locale.language
        // A voice whose locale names its script (sr-Latn) is that script; else the
        // language's own, as the system's likely-subtags data gives it.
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
    // The app's own Unicode 18 Script table (UnicodeTables.scriptOf), not the
    // phone's: Han, kana, Hangul and Bopomofo are one id there already, and
    // Common, Inherited and Unknown answer -1 (owner, 2026-10-07).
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
