package com.sachinbaria.easyvoice
import java.util.Locale
object IsoCodes {
    private val bibliographicToTerminological = listOf("alb" to "sqi", "arm" to "hye", "baq" to "eus", "bur" to "mya", "chi" to "zho", "cze" to "ces", "dut" to "nld", "fre" to "fra", "geo" to "kat", "ger" to "deu", "gre" to "ell", "ice" to "isl", "mac" to "mkd", "mao" to "mri", "may" to "msa", "per" to "fas", "rum" to "ron", "slo" to "slk", "tib" to "bod", "wel" to "cym")
    private val iso2ToTerminological = listOf("sq" to "sqi", "hy" to "hye", "eu" to "eus", "my" to "mya", "zh" to "zho", "cs" to "ces", "nl" to "nld", "fr" to "fra", "ka" to "kat", "de" to "deu", "el" to "ell", "is" to "isl", "mk" to "mkd", "mi" to "mri", "ms" to "msa", "fa" to "fas", "ro" to "ron", "sk" to "slk", "bo" to "bod", "cy" to "cym")
    private val chineseVariants = listOf("cmn", "lzh", "gan", "hak", "wuu", "hsn", "cjy", "nan", "mnp")
    private val codesWithoutIso2 = listOf("fil", "ceb", "haw", "hmn", "war", "nso", "syr", "chr", "lus", "sco")
    private val toIso3Map = HashMap<String, String>(256)
    private val toIso2Map = HashMap<String, String>(320)
    init {
        for (iso2 in Locale.getISOLanguages()) {
            val iso3 = try { localeOf(iso2).isO3Language } catch (_: Exception) { "" }
            if (iso3.isEmpty()) continue
            toIso3Map[iso2] = iso3
            if (!toIso2Map.containsKey(iso3)) toIso2Map[iso3] = iso2
        }
        for ((iso2, iso3) in iso2ToTerminological) {
            toIso3Map[iso2] = iso3
            toIso2Map[iso3] = iso2
        }
        for ((bibliographic, terminological) in bibliographicToTerminological) {
            val iso2 = toIso2Map[terminological] ?: continue
            toIso2Map[bibliographic] = iso2
        }
        toIso3Map["iw"] = "heb"
        toIso3Map["he"] = "heb"
        toIso3Map["in"] = "ind"
        toIso3Map["id"] = "ind"
        toIso3Map["ji"] = "yid"
        toIso3Map["yi"] = "yid"
        // CLD2 ANSWERS IN ITS OWN SPELLING; THE VOICES USE ANOTHER (owner,
        // 2026-11-06: "Norwegian, Filipino aur Javanese ke code jodna ... ab
        // apna design hai to theek ho sakta hai"). CLD2 names Norwegian "no",
        // Tagalog "tl" and Javanese "jw", while the installed voices -- and
        // Locale -- spell them "nb"/nob, "fil" and "jv"/jav. So a span CLD2
        // named reached neither the enabled voice nor the detector's own hint
        // tables, and the text fell to the script's first enabled language
        // (English for a Latin set). These three send CLD2's code to the
        // voice's iso3; toIso3 feeds BOTH the Kotlin routing and the core's own
        // iso map (iso2Pairs -> setIsoMap, so auto mode routes too), and the
        // core's canonicalLanguage() now matches the hint/filter side on the
        // same equivalences (nb/no, fil/tl, jv/jw).
        //
        // This REPLACES the 2026-09-09 note that left "jw" unhandled for
        // AutoTTS (c3.e) parity: that pair was kept only because rule 5 then
        // governed detection, and the owner retired rule 5 on 2026-11-03
        // ("ab apna design hai"). The fourth pre-1989 pair (jw) is ours to add
        // now, together with the two code-vocabulary fixes it belongs with.
        toIso3Map["no"] = "nob"   // Norwegian (CLD2 "no") -> Bokmål voice
        toIso3Map["tl"] = "fil"   // Tagalog  (CLD2 "tl") -> Filipino voice
        toIso3Map["jw"] = "jav"   // Javanese (CLD2 "jw") -> jav voice
        toIso2Map["heb"] = "he"
        toIso2Map["ind"] = "id"
        toIso2Map["yid"] = "yi"
        for (variant in chineseVariants) toIso2Map[variant] = "zh"
        toIso2Map["zho"] = "zh"
        toIso2Map["yue"] = "yue"
        for (code in codesWithoutIso2) {
            toIso2Map[code] = code
            toIso3Map[code] = code
        }
        // The language of every script in use today (CLDR's, UnicodeTables): one of
        // three letters with no ISO 639-1 code (sat, mni, lif ...) is known by
        // itself, as codesWithoutIso2 are, so a span the detector names after its
        // script reaches that language's voice (owner, 2026-10-16). Nothing the
        // tables above already know is touched.
        for (code in UnicodeTables.SCRIPT_LANGUAGES) {
            if (code.length != 3 || toIso3Map.containsKey(code) || toIso2Map.containsKey(code)) continue
            toIso2Map[code] = code
            toIso3Map[code] = code
        }
    }
    // KOTLIN'S OWN SPLIT AT THE FIRST SEPARATOR (2026-12-23). The loop that walked
    // the tag to find the first '-' or '_' was substringBefore written out by hand;
    // "en-US" and "en_US" both answer "en", and a tag that starts with a separator
    // still answers "" exactly as the loop did.
    fun normalizeTag(tag: String?): String? {
        val trimmed = tag?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return trimmed.substringBefore('-').substringBefore('_').lowercase(Locale.ROOT)
    }
    fun toIso2(tag: String?): String? {
        val normalized = normalizeTag(tag) ?: return null
        val mapped = toIso2Map[normalized]
        if (mapped != null) return mapped
        if (normalized.length == 2 && toIso3Map.containsKey(normalized)) return normalized
        return null
    }
    fun toIso3(tag: String?): String? {
        val normalized = normalizeTag(tag) ?: return null
        val mapped = toIso3Map[normalized]
        if (mapped != null) return mapped
        if (normalized.length == 3) {
            val iso2 = toIso2Map[normalized] ?: return null
            return toIso3Map[iso2] ?: normalized
        }
        return null
    }
    fun iso2Pairs(): List<Pair<String, String>> = toIso3Map.entries.map { it.key to it.value }
    // THE CHINESE FOLD, IN ONE PLACE (2026-12-25). Mandarin, Literary Chinese, Gan and Hakka are
    // named "zho" to an engine that offers Chinese; the other Chinese variants (wuu, hsn, cjy, nan,
    // mnp) are NOT folded and never were. Four sites outside this file -- EngineFinder.iso3Of,
    // EasyVoiceTtsService.localeIso3 and its stored-tag path, and LangStore.loadModeLangs --
    // carried their own copy of exactly this test, character for character. They now call this.
    // It takes and returns any string unchanged unless it is one of the four: the call sites pass
    // the three-letter code an engine reported, and the fold answers the same for every input the
    // old copies saw, two-letter codes and the empty string included (tools/verify/toiso3's fold
    // table, which is a gate).
    fun foldChinese(iso3: String): String = when (iso3) { "cmn", "lzh", "gan", "hak" -> "zho"; else -> iso3 }
}

// EVERY LOCALE THE APP BUILDS GOES THROUGH HERE, with the CURRENT method
// wherever the phone has it (owner, 2026-10-13: "jo old method hai vah saari
// mat use karo ... jitni bhi new method hai vah saari use karo"). Locale.of is
// the factory that replaced the constructors (Java 19; Android from API 36).
// Below Android 16 the constructor is the only way to build a Locale from these
// three parts (Locale.Builder rejects what engines actually send, such as
// three-letter countries), so a phone on Android 16+ uses the new method and an
// older one the method it has. Both build the same object: BaseLocale.getInstance
// with the same old-ISO-code conversion and the same compatibility extensions
// (checked: tools/verify/toiso3 runs both over every code the app meets).
fun localeOf(language: String, country: String = "", variant: String = ""): Locale =
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.BAKLAVA) Locale.of(language, country, variant)
    else @Suppress("DEPRECATION") Locale(language, country, variant)

// A LANGUAGE CODE AS THE SETTINGS AND THE ENGINES KEY IT: three letters. A
// two-letter code becomes its ISO 639-2 code through Locale, anything else is
// kept as it is, and the Chinese macrolanguage codes fold to "zho".
//
// Called several times per chunk with the same few codes. A code's answer never
// changes within a process (Locale's ISO tables are fixed), so it is remembered:
// a two-letter code built a Locale and looked it up every time (owner,
// 2026-10-01). Same answers -- tools/verify/toiso3. Bounded, because a client
// could send endless odd codes: androidx.collection's LruCache (owner,
// 2026-11-19: "manual code likhane ki jarurat nahin hai"), which computes a
// missing answer itself (create) and keeps the 512 codes used most recently,
// where the hand-written cap kept the first 512 it ever saw for good.
private val iso3OfCodeCache = androidx.collection.lruCache<String, String>(512, create = ::iso3OfCodeUncached)
fun iso3OfCode(lang: String): String = iso3OfCodeCache[lang] ?: iso3OfCodeUncached(lang)
fun iso3OfCodeUncached(lang: String): String {
    // THE PART BEFORE THE FIRST '-' OR '_' FIRST, because that is what the core's toIso3 did
    // (tts_engine_core.cpp:1744, "One copy: the part before any '-' / '_'"). This function did not,
    // and the windowed detector reads it through PortDirect.windowed: a detected "zh-Hant" or "sr-ME"
    // was answered as itself, matched no ISO3 set (which holds "zho" and "srp"), and routed as if the
    // phone had no voice for it. The core answered "zho" and "srp". A code with no separator, and a
    // three-letter code the maps do not know, still answer exactly what they answered before - the
    // case is left alone too, which is the core's one difference that no caller can reach, because
    // every caller lowercases first and the harness pins the uppercase answers as they are.
    val base = lang.substringBefore('-').substringBefore('_')
    // THE OWNER'S MAP FIRST, then ICU: "no" must answer "nob", not ICU's "nor". The core was handed this
    // map through setIsoMap (iso2Pairs), so the core's toIso3 answered "nob" and this seam did not - the
    // owner's Norwegian fix (2026-11-06) was bypassed exactly where the windowed detector asks. The map
    // is the app's own decision about three codes CLD2 spells differently; ICU is the fallback for a
    // two-letter code the map does not carry, which is what this function did for every code before.
    // ONLY FOR THE SPELLING THE APP AND CLD2 USE. toIso3 lowercases the code it is given (normalizeTag), and
    // this function must keep answering an uppercase code exactly what it answered before - no caller can
    // reach the difference, since every caller lowercases first, and the harness pins those answers as they
    // are. So the map is consulted for a code that is already lower case, and ICU for anything else.
    val iso3 = (if (base == base.lowercase(Locale.ROOT)) IsoCodes.toIso3(base) else null)
        ?: if (base.length == 2) try { localeOf(base).isO3Language.ifEmpty { base } } catch (_: Exception) { base } else base
    return IsoCodes.foldChinese(iso3)
}


// A LOCALE'S ISO 639-2 LANGUAGE AND ISO 3166 ALPHA-3 COUNTRY, asked of ICU once
// per Locale value (owner, 2026-11-20: "jo bhi item mili hai sabhi fix kar do").
// On Android both getters are NATIVE ICU calls for a two-letter code: libcore's
// Locale.java answers getISO3Language with ICU.getISO3Language(lang) and
// getISO3Country with ICU.getISO3Country("en-" + region), and both are `native`
// in libcore/icu/ICU.java (read in AOSP main, 2026-11-20); a three-letter code
// is returned without them. One language switch asked them three to nine times
// for the same two Locales, every mix/multilingual/dual utterance asked them for
// the phone's own Locale, and the scan asked them twice for every entry it
// compared a voice with. A Locale value's answer never changes (it depends only
// on the language or the region), so it is kept: the first call asks ICU, every
// later one reads memory. NO_CODE remembers "the getter threw"
// (MissingResourceException for a code ICU does not know), and the two
// functions throw again then, so every caller keeps the answer its own catch
// gave -- same value or same failure as calling the getter itself
// (tools/verify/isocache). Bounded like iso3OfCode, with androidx.collection's
// LruCache. The one-time tables built from Locale.getISOLanguages/Countries
// (IsoCodes' own maps, LangStore.twoLetterOf, VoiceRows' country map) and
// iso3OfCodeUncached, the code cache's own compute, still ask the getters:
// each asks once per code and keeps the result itself.
private const val NO_CODE = "\u0000"
private val iso3LanguageCache = androidx.collection.lruCache<Locale, String>(1024,
    create = { try { it.isO3Language } catch (_: Exception) { NO_CODE } })
private val iso3CountryCache = androidx.collection.lruCache<Locale, String>(1024,
    create = { try { it.isO3Country } catch (_: Exception) { NO_CODE } })
/** [Locale.getISO3Language], asked of ICU once per Locale value. */
fun Locale.cachedIso3Language(): String = (iso3LanguageCache[this] ?: NO_CODE).takeIf { it != NO_CODE }
    ?: throw java.util.MissingResourceException("no 3-letter language code for " + language, "Locale", language)
/** [Locale.getISO3Country], asked of ICU once per Locale value. */
fun Locale.cachedIso3Country(): String = (iso3CountryCache[this] ?: NO_CODE).takeIf { it != NO_CODE }
    ?: throw java.util.MissingResourceException("no 3-letter country code for " + country, "Locale", country)
