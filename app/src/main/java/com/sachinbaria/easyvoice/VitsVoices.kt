package com.sachinbaria.easyvoice

import android.content.Context
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject

// ==========================================================================
//  NINADA'S AND META MMS'S VOICES (owner, 2026-11-26: "jo bhi ... Chal sakte
//  hain vah Sare add kar do ... Jyada late hi nahin ... fast chalne wale").
//  Measured before they were added (x86, 4 threads, a voice split and streamed
//  as PiperEngine streams Piper's): first sound of a label / a sentence --
//  Ninada mobile 55-66 / 96-111 ms, Ninada studio 85-125 / 122-192 ms, MMS
//  78-111 / 98-152 ms; Piper's is 63 ms, Supertonic's (removed for latency)
//  was 550-640 ms.
//
//  Two in-app engines beside Piper, each its own engine name (a voice row of
//  one is spoken in this process, never by a TextToSpeech client: InAppVoices),
//  its own catalog and its own folder; their models are spoken by PiperEngine
//  (the same split, streaming, level and player as a Piper voice), their text
//  turned into ids by VitsText.kt.
//
//  NINADA (gnumanth/ninada 5.1.2, CC-BY-4.0): twelve languages -- Hindi,
//  Gujarati, Marathi, Indian English, Bengali, Punjabi, Odia, Tamil, Telugu,
//  Kannada, Malayalam, Sanskrit -- each a male and a female voice, each in two
//  qualities: "mobile" (its iSTFTNet decoder, ~23 MB, made for phones) and
//  "studio" (its HiFi-GAN decoder, ~29 MB). Pinned to one commit; every file is
//  checked by the SHA-256 that commit's tree gives.
//
//  MMS (facebook/mms-tts, CC-BY-NC-4.0: Easy Voice is free, owner, 2026-11-26):
//  the ONNX export of willwade/mms-tts-multilingual-models-onnx, pinned to a
//  commit -- proven to sound as Meta's own weights do in transformers (no
//  noise, hi/gu/mr/en: the same length, at most 2.1e-4 apart). Offered: the
//  1,130 languages whose own tokenizer reads their native script
//  (facebook/mms-tts-<iso>: is_uroman false; 8 with no such repository left
//  out). The list with every file's size and hash is the asset mms/voices.tsv
//  (made by tools/vits/mms_catalog.sh). One voice per language, 16 kHz,
//  ~114 MB. Its vocabulary has no digits: a number is not read by an MMS
//  voice (Advanced: the language numbers are read in).
// ==========================================================================
object VitsVoices {
    const val NINADA_ENGINE = "com.sachinbaria.easyvoice.ninada"
    const val NINADA_NAME = "Ninada"
    const val MMS_ENGINE = "com.sachinbaria.easyvoice.mms"
    const val MMS_NAME = "MMS"

    enum class Family(val engine: String, val engineName: String, val dir: String, val prefix: String, val sampleRate: Int) {
        NINADA(NINADA_ENGINE, NINADA_NAME, "ninada", "ninada-", 24000),
        MMS(MMS_ENGINE, MMS_NAME, "mms", "mms-", 16000)
    }
    @JvmStatic fun familyOfKey(key: String): Family? = Family.values().firstOrNull { key.startsWith(it.prefix) }
    @JvmStatic fun familyOfEngine(engine: String?): Family? = Family.values().firstOrNull { it.engine == engine }

    // ----- the catalogs -------------------------------------------------------

    private const val NINADA_REVISION = "25143ee2842dd7bd9e2955b94797d43590ca676e"
    private const val NINADA_BASE = "https://huggingface.co/gnumanth/ninada/resolve/$NINADA_REVISION/"
    private const val MMS_REVISION = "4f49fc254f11ddb0e35fbf25b6e48b04463a6779"
    private const val MMS_BASE = "https://huggingface.co/willwade/mms-tts-multilingual-models-onnx/resolve/$MMS_REVISION/"

    private object Ninada {
        // path, size, SHA-256 (the repository's tree at that commit)
        val FILES: Map<String, Pair<Long, String>> = mapOf(
            "onnx_mobile/hi.onnx" to (22739058L to "8db74fa920214ddb197cc512a3572b2a1252f499019a281c6ecaa434f73b9564"),
            "onnx_mobile/hi_female.onnx" to (22739058L to "41a632eaed40cf592b1233274b438b7af505a5f6369fcf6ef136e4fb91273ce2"),
            "onnx_mobile/gu.onnx" to (22739842L to "012604cb30b155084f09b817ece06d1c2bf447df894eb40f83e16c7d8fe19641"),
            "onnx_mobile/gu_female.onnx" to (22739842L to "8f7e5002103e58cd0391c675546eba69779fdf16afe6bc93d04ca6e275ed9623"),
            "onnx_mobile/mr.onnx" to (22743764L to "ad785c4173255de39eacc8b7442ef13188f7b9db2c272ac4d5a0ebfd6a11ba7e"),
            "onnx_mobile/mr_female.onnx" to (22743764L to "cef3b302ecc271d94b5f2ce7029e7b47820fa4d411262f1bc855eefae3ee2446"),
            "onnx_mobile/en.onnx" to (22735530L to "078fb0d70d5d332f69c7986494a50e1a0fcf30a8a1a2fce02e3e02f1df3d47f6"),
            "onnx_mobile/en_female.onnx" to (22735530L to "47903dbd726e0468d7252c27549741a4945ccdd8cf6d01bd05af2b01ed114da6"),
            "onnx_mobile/bn.onnx" to (22735138L to "5d1f5072041c50a0b525f2c1b9565df8ae7d4ed76df5ed3509968bead61b7c0c"),
            "onnx_mobile/bn_female.onnx" to (22735138L to "d1cf90564107d985daeb3289b33e42e5359c8444bec3190272a7053da5d5dcf7"),
            "onnx_mobile/pa.onnx" to (22732196L to "ecf2b3df620ca0cdc55242423e32cda4a6e0d792834496d8724bfbb1f072188c"),
            "onnx_mobile/pa_female.onnx" to (22732196L to "5afaad854bf06e9e48ed640d12e84863d84984d07ae7a2de58bcf3dd249190c0"),
            "onnx_mobile/or.onnx" to (22733962L to "aedac11174e42e69d2d1406ffea47879d8e19637b88f14984115861fb9b4c969"),
            "onnx_mobile/or_female.onnx" to (22733962L to "7890bcb2d663399df5fe535a2f0b02c6cacdb0e91d8554c31f69f7c66e80da7f"),
            "onnx_mobile/ta.onnx" to (22727492L to "6ba7936b46d47e885c9597f22d42f58fad97ee4919ef73db9f69debca1860d63"),
            "onnx_mobile/ta_female.onnx" to (22727492L to "c9ce3b765c63c5e629c846fa6939ff6233488ea57c27b9ae159cc4b0183d2502"),
            "onnx_mobile/te.onnx" to (22737098L to "a63d1f24d0f4f4110959298c3819b63a0a85b0fa12f7fc46b3538d41afb126ab"),
            "onnx_mobile/te_female.onnx" to (22737098L to "747c815c31044578b9763f04266ca6874e07639740bc11a3051945be806c01c4"),
            "onnx_mobile/kn.onnx" to (22732196L to "771e6f42fec5613b311fb422f69af8496294090730627913372bdd9b9ccfd5ab"),
            "onnx_mobile/kn_female.onnx" to (22732197L to "da05f998c35f19c2fa38d9a1b0b5bdcf7d968c55ce1162e45234bef81946e2e1"),
            "onnx_mobile/ml.onnx" to (22735334L to "31efb32e879339ec5431bcd374ea5d37414ff360e5a63fee1cf8b404716abc54"),
            "onnx_mobile/ml_female.onnx" to (22735334L to "3fd5e51f185f3a2756d80522efca6d1ca5d629efc0f38a9ebf981633e1ff143b"),
            "onnx_mobile/sa.onnx" to (22743764L to "8a68160d7c762bb01bccec637a135bd08a00c76ef993f74bfb37ba0f78f65787"),
            "onnx_mobile/sa_female.onnx" to (22743764L to "cbe8616b290413f42831a7d82b839e854880d261620d98f1270fb4394a5a7c31"),
            "onnx/hi.onnx" to (29283680L to "c4caca31b52c26989a847767b212109b3a8c9aa56ebb8ab78198f8d893378867"),
            "onnx/hi_female.onnx" to (29283680L to "15e63965ba6ae439521594e0f47568d3d2884756c8d10f6dfb044c3cea44f811"),
            "onnx/gu.onnx" to (29284464L to "4cd8d5630a441f0b8334719ad1c6f05d260ba0bafe67aa3253105ba474ad4836"),
            "onnx/gu_female.onnx" to (29284464L to "000f37b2caf6dc405f4cf57e2e25f9b229b90278721a10c7e3f1c0254b08a7d4"),
            "onnx/mr.onnx" to (29288386L to "574c4562b6a800c79c1d674207e724f5168a54de7bd103e392c82278199d364d"),
            "onnx/mr_female.onnx" to (29288386L to "b8a00da03bb9d0eb240236f9f5c6a78bd68f513a9c6cfbb2edf16701f143fec6"),
            "onnx/en.onnx" to (29280152L to "ee8840fe000fed659ddf916f8a070f42b07a6a6c234e5d13209d53c025a95652"),
            "onnx/en_female.onnx" to (29280152L to "3b0adab9fee302e5ea7270a0ac7fb2112b591ed1f06dfdf6a7f88036869bb9b2"),
            "onnx/bn.onnx" to (29279760L to "e37659535ad6c7313af0f896319f3c734a67405bb854289cd0b9fad168f27e89"),
            "onnx/bn_female.onnx" to (29279760L to "64fd74e94b8ceaabe06a9e70d15d6f836cb70465a82f1e1af3f16234021ad4ae"),
            "onnx/pa.onnx" to (29276818L to "fa9f7550f6df13beeac9f9e06282664f735074299576cf365841c3125bec648a"),
            "onnx/pa_female.onnx" to (29276818L to "8f8b9a4ff71191c82ba85a5eda827d1e82a42a542f48001a2b35735b0fc6977a"),
            "onnx/or.onnx" to (29278584L to "a776c6fb1fd3453233971f9ba0b83e3047e332f3c30dcc2d96813ed3fc09173e"),
            "onnx/or_female.onnx" to (29278584L to "8917c8e65af26845462c2ae55535fa37f415900e1f6400b97bd7d58f139542d4"),
            "onnx/ta.onnx" to (29272114L to "81c9b6edd6fec9e6eeb6fd968101e6b2f540a3a5b62a933063cb7b29ac04c54a"),
            "onnx/ta_female.onnx" to (29272114L to "cb358298b87e564adefdda9ca09d62598825910a0bec1472ad977d818d72dfce"),
            "onnx/te.onnx" to (29281720L to "c81240880ee02af0fcb584c68c670b3139f78688b33c09b8e459eced84381902"),
            "onnx/te_female.onnx" to (29281720L to "e8d0f559c80d7bba3be0710d223a7b6fbccb510d8a4707f3e8ff57720e50768c"),
            "onnx/kn.onnx" to (29276818L to "f55899040f6d8afd84607f7adb06244dd26802135fc5820a7253d13c7e461b2c"),
            "onnx/kn_female.onnx" to (29276819L to "a358a307e5ceee860ba5989d30254f39c53978bce750455f40b01212866cbaca"),
            "onnx/ml.onnx" to (29279956L to "7c5adb30b9812052c9c5ee1b3730772850cedd763f650b03270eb0011e1b4fa5"),
            "onnx/ml_female.onnx" to (29279956L to "e70972ab227a7b7d7a0645295713a7b687873696186b1c4a8a9952b0265a1c22"),
            "onnx/sa.onnx" to (29288386L to "4e5b9aa10c53fb76959dbec03fb1dc014cc704435f8dffabf7a923056abcd1b6"),
            "onnx/sa_female.onnx" to (29288386L to "580f7c776cddbbb5721817bee201835fe9b2d3328cc0e078a59c07bf66b7e898")
        )
        val LANGUAGES = listOf("hi" to "Hindi", "gu" to "Gujarati", "mr" to "Marathi", "en" to "English", "bn" to "Bengali",
            "pa" to "Punjabi", "or" to "Odia", "ta" to "Tamil", "te" to "Telugu", "kn" to "Kannada", "ml" to "Malayalam", "sa" to "Sanskrit")
    }

    // Which Ninada voice a key names: language, voice ("male" / "female") and
    // quality ("mobile" / "studio") -- "ninada-hi-female-mobile".
    class NinadaKey(val lang: String, val voice: String, val quality: String)
    @JvmStatic fun ninadaKey(key: String): NinadaKey? {
        val parts = key.removePrefix(Family.NINADA.prefix).split('-')
        if (!key.startsWith(Family.NINADA.prefix) || parts.size != 3) return null
        return NinadaKey(parts[0], parts[1], parts[2])
    }

    private fun voiceOf(family: Family, key: String, name: String, quality: String, code: String, langFamily: String,
                        nameEnglish: String, countryEnglish: String, files: List<PiperVoices.FileInfo>, base: String, preview: String?): PiperVoices.Voice {
        val fileMap = JSONObject()
        for (f in files) fileMap.put(f.path, JSONObject().put("size_bytes", f.size).put("sha256_digest", f.sha256).put("git_sha1", f.gitSha1))
        val entry = JSONObject().put("key", key).put("name", name).put("quality", quality).put("num_speakers", 1)
            .put("language", JSONObject().put("code", code).put("family", langFamily).put("name_english", nameEnglish).put("country_english", countryEnglish))
            .put("files", fileMap).put("easyvoice_engine", family.engine).put("easyvoice_base", base).put("easyvoice_preview", preview ?: "")
        return PiperVoices.Voice(key, name, quality, code, langFamily, nameEnglish, "", countryEnglish, 1, files, entry, base, preview)
    }

    private val ninadaCatalog: List<PiperVoices.Voice> by lazy {
        val out = ArrayList<PiperVoices.Voice>()
        for ((lang, english) in Ninada.LANGUAGES) for (voice in listOf("female", "male")) for (quality in listOf("mobile", "studio")) {
            val path = (if (quality == "mobile") "onnx_mobile/" else "onnx/") + lang + (if (voice == "female") "_female" else "") + ".onnx"
            val (size, sha) = Ninada.FILES[path] ?: continue
            out.add(voiceOf(Family.NINADA, "ninada-$lang-$voice-$quality", voice.replaceFirstChar { it.uppercaseChar() }, quality,
                lang + "_IN", lang, english, "India", listOf(PiperVoices.FileInfo(path, size, "", sha)), NINADA_BASE,
                "samples_v5/" + lang + (if (voice == "female") "_female" else "") + ".wav"))
        }
        out
    }

    // An MMS language's own code ("azj-script_latin" -> "azj") as a Locale: its
    // two-letter code where it has one, and its region -- the catalog's own
    // column, worked out when the catalog was made (tools/vits/mms_catalog.sh:
    // the country its English name is; none where the list names several).
    private fun mmsCatalog(ctx: Context): List<PiperVoices.Voice> {
        mmsCatalogCache?.let { return it }
        val out = ArrayList<PiperVoices.Voice>()
        ctx.assets.open("mms/voices.tsv").bufferedReader().useLines { lines ->
            for (line in lines) {
                if (line.startsWith("#") || line.isBlank()) continue
                val f = line.split('\t')
                if (f.size < 9) continue
                val iso = f[0]
                val base = iso.substringBefore('-')
                val variant = if ('-' in iso) iso.substringAfter('-').replace('_', ' ') else ""
                val two = IsoCodes.toIso2(base)?.takeIf { it.length == 2 } ?: base
                val country = f[8]
                val files = listOf(PiperVoices.FileInfo("$iso/model.onnx", f[3].toLongOrNull() ?: -1L, "", f[4]),
                    PiperVoices.FileInfo("$iso/tokens.txt", f[5].toLongOrNull() ?: -1L, "", "", f[6]))
                out.add(voiceOf(Family.MMS, Family.MMS.prefix + iso, variant.ifEmpty { MMS_NAME }, "standard",
                    if (country.isEmpty()) two else two + "_" + country, base, f[1], f[2], files, MMS_BASE,
                    if (f[7] == "1") "$iso/sample.wav" else null))
            }
        }
        mmsCatalogCache = out
        return out
    }
    @Volatile private var mmsCatalogCache: List<PiperVoices.Voice>? = null

    @JvmStatic fun catalog(ctx: Context, family: Family): List<PiperVoices.Voice> = when (family) {
        Family.NINADA -> ninadaCatalog
        Family.MMS -> mmsCatalog(ctx)
    }

    // A quality as the download screen and Voice setup show it.
    @JvmStatic fun qualityLabel(ctx: Context, quality: String): String = when (quality) {
        "mobile" -> ctx.getString(R.string.vits_quality_mobile)
        "studio" -> ctx.getString(R.string.vits_quality_studio)
        "standard" -> ctx.getString(R.string.vits_quality_standard)
        else -> quality
    }

    // ----- the voices on the phone ----------------------------------------------

    private fun root(ctx: Context, family: Family): File = File(ctx.filesDir, family.dir)
    private fun voicesDir(ctx: Context, family: Family): File = File(root(ctx, family), "voices")
    private fun familyOf(key: String): Family = familyOfKey(key) ?: throw IllegalArgumentException("not a Ninada or MMS voice: " + key)
    @JvmStatic fun voiceDir(ctx: Context, key: String): File = File(voicesDir(ctx, familyOf(key)), key.removePrefix(familyOf(key).prefix))
    @JvmStatic fun modelFile(ctx: Context, key: String): File = File(voiceDir(ctx, key), "model.onnx")
    @JvmStatic fun tokensFile(ctx: Context, key: String): File = File(voiceDir(ctx, key), "tokens.txt")
    @JvmStatic fun encoderFile(ctx: Context, key: String): File = File(voiceDir(ctx, key), "encoder.onnx")
    @JvmStatic fun decoderFile(ctx: Context, key: String): File = File(voiceDir(ctx, key), "decoder.onnx")
    @JvmStatic fun splitInfoFile(ctx: Context, key: String): File = File(voiceDir(ctx, key), "split.json")
    private fun markerFile(ctx: Context, key: String): File = File(voiceDir(ctx, key), "voice.json")
    private fun splitFailedFile(ctx: Context, key: String): File = File(voiceDir(ctx, key), "split.failed")

    // A split checked by PiperEngine.splitVoice, as Piper's is (PiperVoices.SplitInfo).
    private const val SPLIT_VERSION = 1
    @JvmStatic fun splitInfo(ctx: Context, key: String): PiperVoices.SplitInfo? {
        val info = splitInfoFile(ctx, key)
        if (!info.isFile || !encoderFile(ctx, key).isFile || !decoderFile(ctx, key).isFile) return null
        return try {
            val json = JSONObject(info.readText())
            if (json.optInt("version", 0) != SPLIT_VERSION) null else PiperVoices.SplitInfo(json.getDouble("peak").toFloat(), json.optBoolean("float16", false))
        } catch (_: Exception) { null }
    }
    @JvmStatic fun writeSplitInfo(ctx: Context, key: String, info: PiperVoices.SplitInfo) {
        val tmp = File(voiceDir(ctx, key), "split.json.part")
        tmp.writeText(JSONObject().put("version", SPLIT_VERSION).put("peak", info.peak.toDouble()).put("float16", info.float16).toString())
        if (!tmp.renameTo(splitInfoFile(ctx, key))) { tmp.delete(); throw IOException("could not write split.json") }
    }
    @JvmStatic fun splitFailed(ctx: Context, key: String): Boolean =
        try { splitFailedFile(ctx, key).readText().trim() == SPLIT_VERSION.toString() } catch (_: Exception) { false }
    @JvmStatic fun markSplitFailed(ctx: Context, key: String) {
        try { splitFailedFile(ctx, key).writeText(SPLIT_VERSION.toString()) } catch (_: Exception) {}
    }

    private val installedFlows: Map<Family, MutableStateFlow<List<PiperVoices.Voice>?>> = Family.values().associateWith { MutableStateFlow<List<PiperVoices.Voice>?>(null) }
    @JvmStatic fun installedVoices(family: Family): StateFlow<List<PiperVoices.Voice>?> = installedFlows.getValue(family).asStateFlow()

    @JvmStatic fun installed(ctx: Context, family: Family): List<PiperVoices.Voice> {
        installedFlows.getValue(family).value?.let { return it }
        return readInstalled(ctx, family).also { installedFlows.getValue(family).value = it }
    }
    private fun readInstalled(ctx: Context, family: Family): List<PiperVoices.Voice> {
        val out = ArrayList<PiperVoices.Voice>()
        val dirs = voicesDir(ctx, family).listFiles() ?: return out
        for (dir in dirs) {
            if (!dir.isDirectory) continue
            val key = family.prefix + dir.name
            val marker = markerFile(ctx, key)
            if (!marker.isFile) continue
            if (!modelFile(ctx, key).isFile && splitInfo(ctx, key) == null) continue
            if (family == Family.MMS && !tokensFile(ctx, key).isFile) continue
            val voice = try { catalog(ctx, family).firstOrNull { it.key == key } } catch (_: Exception) { null } ?: continue
            out.add(voice)
        }
        out.sortBy { it.key }
        return out
    }
    @JvmStatic fun installedVoice(ctx: Context, key: String): PiperVoices.Voice? =
        familyOfKey(key)?.let { family -> installed(ctx, family).firstOrNull { it.key == key } }

    // The voice a language set up on the engine speaks with: the variant it
    // names when that voice is on the phone; else the first voice of the
    // language and country, then of the language (as PiperVoices.resolve).
    @JvmStatic fun resolve(ctx: Context, family: Family, locale: Locale, variant: String): PiperVoices.Voice? {
        val voices = installed(ctx, family)
        if (variant.isNotEmpty()) voices.firstOrNull { it.key == variant }?.let { return it }
        val lang = EngineFinder.iso3Of(locale)
        val country = EngineFinder.iso3CountryOf(locale)
        voices.firstOrNull { EngineFinder.iso3Of(it.locale) == lang && (country.isEmpty() || EngineFinder.iso3CountryOf(it.locale) == country) }?.let { return it }
        return voices.firstOrNull { EngineFinder.iso3Of(it.locale) == lang }
    }

    // The downloaded voices as the scan's voice rows (as PiperVoices.rows).
    @JvmStatic fun rows(ctx: Context): List<EngineFinder.ScanVoice> {
        val rows = LinkedHashMap<String, EngineFinder.ScanVoice>()
        for (family in Family.values()) for (voice in installed(ctx, family)) {
            val row = rows.getOrPut(family.engine + "#" + voice.locale.toString()) {
                EngineFinder.ScanVoice(family.engine, family.engineName, voice.locale, arrayListOf("*Default"))
            }
            if (!row.variants.contains(voice.key)) row.variants.add(voice.key)
        }
        return ArrayList(rows.values)
    }

    // A variant as Voice setup shows it: "Female, Fast" / "MMS".
    @JvmStatic fun variantLabel(ctx: Context, variant: String): String {
        val family = familyOfKey(variant) ?: return variant
        val voice = installedFlows.getValue(family).value?.firstOrNull { it.key == variant } ?: return variant
        return if (family == Family.MMS) voice.name else ctx.getString(R.string.name_and_detail, voice.name, qualityLabel(ctx, voice.quality))
    }

    // The text a split is checked with (PiperEngine.splitVoice): Piper's own test
    // sentence for the language when the voice can read it, else letters of the
    // voice's own vocabulary (NinadaText / MmsText.calibration).
    @JvmStatic fun calibrationText(ctx: Context, key: String): String {
        val voice = installedVoice(ctx, key) ?: return "a"
        val sample = PiperVoices.sample(ctx, voice.locale)
        val spec = spec(ctx, key) ?: return sample.ifEmpty { "a" }
        return when (spec.family) {
            Family.NINADA -> NinadaText.calibration(spec.lang, sample)
            Family.MMS -> spec.mmsVocab?.let { MmsText.calibration(it, sample) } ?: sample.ifEmpty { "a" }
        }
    }

    // What PiperEngine needs to speak a voice: its family, language, rate and
    // (MMS) vocabulary.
    class Spec(val family: Family, val lang: String, val sampleRate: Int, val mmsVocab: MmsText.Vocab?)
    @JvmStatic fun spec(ctx: Context, key: String): Spec? {
        val family = familyOfKey(key) ?: return null
        return when (family) {
            Family.NINADA -> {
                val parts = ninadaKey(key) ?: return null
                if (parts.lang !in NinadaText.LANGUAGES) return null
                Spec(family, parts.lang, family.sampleRate, null)
            }
            Family.MMS -> {
                val tokens = tokensFile(ctx, key)
                if (!tokens.isFile) return null
                Spec(family, key.removePrefix(family.prefix), family.sampleRate,
                    MmsText.parseTokens(tokens.readText(), key.removePrefix(family.prefix).substringBefore('-')))
            }
        }
    }

    // ----- downloading and deleting (as PiperVoices does) ----------------------

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val downloadsFlow = MutableStateFlow<Map<String, PiperVoices.Progress>>(emptyMap())
    val downloads: StateFlow<Map<String, PiperVoices.Progress>> = downloadsFlow.asStateFlow()
    private val failuresFlow = MutableStateFlow<Map<String, Int>>(emptyMap())
    val failures: StateFlow<Map<String, Int>> = failuresFlow.asStateFlow()
    private val jobs = ConcurrentHashMap<String, Job>()

    private fun totalSize(voice: PiperVoices.Voice): Long = voice.files.sumOf { it.size.coerceAtLeast(0L) }

    @JvmStatic fun download(context: Context, voice: PiperVoices.Voice) {
        val ctx = context.applicationContext
        val family = familyOfKey(voice.key) ?: return
        if (jobs[voice.key]?.isActive == true) return
        failuresFlow.update { it - voice.key }
        downloadsFlow.update { it + (voice.key to PiperVoices.Progress(0, totalSize(voice))) }
        val job = scope.launch {
            val dir = voiceDir(ctx, voice.key)
            try {
                dir.mkdirs()
                markerFile(ctx, voice.key).delete()
                var before = 0L
                // The small files first (MMS's tokens.txt), then the model.
                for (info in voice.files.sortedBy { it.path.endsWith(".onnx") }) {
                    val dest = if (info.path.endsWith(".onnx")) modelFile(ctx, voice.key) else File(dir, info.path.substringAfterLast('/'))
                    fetch(voice, info, dest, before)
                    before += info.size.coerceAtLeast(0L)
                }
                val tmp = File(dir, "voice.json.part")
                tmp.writeText(voice.entry.toString())
                if (!tmp.renameTo(markerFile(ctx, voice.key))) throw IOException("could not finish " + voice.key)
                EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { family.engineName + " voice downloaded: " + voice.key }
                changed(ctx, family)
                // Split for streaming now, before its first word (PiperEngine).
                PiperEngine.prepare(ctx, voice.key)
            } catch (ex: CancellationException) {
                dir.deleteRecursively()
                throw ex
            } catch (ex: Exception) {
                EasyVoiceLogger.error(EasyVoiceLogger.TAG, family.engineName + " voice " + voice.key + " download failed: " + ex.toString())
                dir.deleteRecursively()
                failuresFlow.update { it + (voice.key to if (ex is BadFileException) R.string.piper_failed_damaged else R.string.piper_failed_network) }
            } finally {
                downloadsFlow.update { it - voice.key }
                jobs.remove(voice.key)
            }
        }
        jobs[voice.key] = job
    }

    @JvmStatic fun cancel(key: String) { jobs[key]?.cancel() }

    @JvmStatic fun delete(context: Context, key: String) {
        val ctx = context.applicationContext
        val family = familyOfKey(key) ?: return
        scope.launch {
            PiperEngine.forget(key)
            voiceDir(ctx, key).deleteRecursively()
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) { family.engineName + " voice deleted: " + key }
            changed(ctx, family)
        }
    }

    private class BadFileException(message: String) : IOException(message)

    private fun connect(url: String): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 20_000
        conn.readTimeout = 30_000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("Accept-Encoding", "identity")
        val code = conn.responseCode
        if (code !in 200..299) { conn.disconnect(); throw IOException("HTTP $code for $url") }
        return conn
    }

    // One file into "<name>.part", its size and hash checked (SHA-256, or git's
    // blob SHA-1 for a small file), then renamed into place.
    private suspend fun fetch(voice: PiperVoices.Voice, info: PiperVoices.FileInfo, dest: File, before: Long) {
        val key = voice.key
        val total = totalSize(voice)
        val part = File(dest.parentFile, dest.name + ".part")
        val sha256 = info.sha256.isNotEmpty()
        val digest = MessageDigest.getInstance(if (sha256) "SHA-256" else "SHA-1")
        val expected = info.sha256.ifEmpty { info.gitSha1 }
        if (!sha256) digest.update(("blob " + info.size + "\u0000").toByteArray(Charsets.US_ASCII))
        var received = 0L
        val conn = connect(voice.url(info.path))
        try {
            conn.inputStream.use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var lastShown = 0L
                    while (true) {
                        kotlin.coroutines.coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        received += read
                        if (received - lastShown >= 256 * 1024) {
                            lastShown = received
                            downloadsFlow.update { it + (key to PiperVoices.Progress(before + received, total)) }
                        }
                    }
                }
            }
        } finally { conn.disconnect() }
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        if ((info.size >= 0 && received != info.size) || expected.isEmpty() || !hash.equals(expected, ignoreCase = true)) {
            part.delete()
            throw BadFileException(info.path + ": " + received + " bytes, " + digest.algorithm + " " + hash)
        }
        if (!part.renameTo(dest)) { part.delete(); throw IOException("could not save " + dest.name) }
        downloadsFlow.update { it + (key to PiperVoices.Progress(before + received, total)) }
    }

    // The voices on the phone changed: read again, and into the language list.
    private fun changed(ctx: Context, family: Family) {
        installedFlows.getValue(family).value = readInstalled(ctx, family)
        EngineFinder.inAppVoicesChanged(ctx)
    }
}
