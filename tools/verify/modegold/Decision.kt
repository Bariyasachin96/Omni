// The Kotlin half of the mode golden: what each mode then DOES with the chunk the
// C++ half produced. languageForDetectedRun, hasEngineForLang and appRoutesLanguage
// are lifted verbatim from EasyVoiceTtsService.kt by gen.py; the stubs below are
// the device's setup -- which engine is configured for which language, and which
// languages the app in front has routed to a voice of its own.
object LangStore {
    // The device: hin on Google, eng on Samsung, mar on "Disable", everything else
    // unset -- the three answers engineFor can give that the callers treat
    // differently.
    fun engineFor(lang: String, mode: Int): String = when (lang) {
        "hin" -> "com.google.android.tts"
        "eng" -> "com.samsung.SMT"
        "mar" -> "Disable"
        else -> ""
    }
}
object IsoCodes {
    val table = mapOf("hi" to "hin", "en" to "eng", "mr" to "mar", "de" to "deu")
    fun toIso3(lang: String): String? = table[lang] ?: if (lang.length == 3) lang else null
}
// The app in front's routed languages (per-app voice), and the mode int the app is
// in -- both are what the lifted code reads.
// hin is routed AND has an engine, so both tests say yes for it; tam is routed
// and has NO engine, which is the case only the routed test can answer -- that is
// the case per-app voice exists for ("an app may tick a language the main setup
// does not have"), and the case a harness without it would never exercise.
// The dual-mode language fields and the specific-language fields the two J-29
// helpers read: one device's setup, held constant so the golden pins the mapping
// rather than the settings.
var dualLang: String = "hin"
var numberSpecificLang: String = "eng"
var puncSpecificLang: String = "hin"
var emojiSpecificLang: String = "eng"
// A chunk as the speaking path sees it: the type code and the language it carries.
class TextChunk(val text: String, val lang: String, val typeCode: Int) {
    fun iso3(): String = ISO3[lang] ?: lang
}
var appRoutedLangs: Set<String> = setOf("hin", "tam")
var modeInt: Int = 0
val ISO3 = mapOf("hi" to "hin", "en" to "eng", "mr" to "mar", "hin" to "hin", "eng" to "eng", "und" to "und")
fun iso3OfCode(lang: String): String = ISO3[lang] ?: lang

object Svc {
//LIFTED//
}

fun main() {
    // stdin: id, config, modeInt, type, chunkLang, chunkText -- from modegold.cpp.
    // Read as UTF-8 explicitly: the default charset here is not UTF-8, and the
    // corpus is Devanagari as well as Latin.
    val reader = System.`in`.bufferedReader(Charsets.UTF_8)
    var line = reader.readLine()
    val out = StringBuilder()
    while (line != null) {
        if (line.isNotEmpty()) {
            val f = line.split("\t")
            if (f.size >= 6) {
                val id = f[0]; val config = f[1]; val type = f[3]; val cxxLang = f[4]; val text = f[5]
                // THE DETECTOR, STUBBED BY SCRIPT. In the app the language of a chunk
                // of type 0/1/2 comes from CLD2 (the native detector, covered by
                // tools/verify/cld2tables and segmenter); what this harness captures
                // is what each mode then DOES with that answer, so the answer is
                // taken from the chunk's own script: Devanagari -> hin, else eng.
                val lang = when {
                    text.any { it.code in 0x0900..0x097F } -> "hin"
                    text.any { it.code in 0x0B80..0x0BFF } -> "tam"
                    // tel is neither routed nor set up on an engine: the one case
                    // where languageForDetectedRun's fallback is what decides.
                    text.any { it.code in 0x0C00..0x0C7F } -> "tel"
                    else -> "eng"
                }
                // What each mode int then does with this chunk. The mode ints are the
                // app's own: 0 main setup, 1 dual, 2 auto, 3 google, 4 mix, 5 multilingual.
                for (m in listOf(0, 1, 2, 3, 4, 5)) {
                    modeInt = m
                    val latin = lang != "hin" && lang != "mar"
                    val resolved = Svc.languageForDetectedRun(lang, latin, "eng", "hin")
                    val engine = LangStore.engineFor(resolved, m)
                    val hasEngine = Svc.hasEngineForLang(resolved)
                    val routed = Svc.appRoutesLanguage(resolved)
                    // J-29's two extractions, asked the same way for every chunk and
                    // every mode: what dual mode would load for this type code, and
                    // what language the chunk is spoken in.
                    val chunk = TextChunk(text, lang, type.toIntOrNull() ?: -1)
                    val load = Svc.dualLoadLang(chunk.typeCode)
                    val spoken = Svc.effectiveLangOf(chunk)
                    out.append(id).append('\t').append(config).append('\t').append("mode=").append(m)
                       .append('\t').append("type=").append(type).append('\t').append("cxxLang=").append(cxxLang)
                       .append('\t').append("detected=").append(lang)
                       .append('\t').append("resolved=").append(resolved)
                       .append('\t').append("engine=").append(engine)
                       .append('\t').append("hasEngine=").append(hasEngine)
                       .append('\t').append("routed=").append(routed)
                       .append('\t').append("dualLoad=").append(load)
                       .append('\t').append("spoken=").append(spoken)
                       .append('\t').append("text=").append(text).append('\n')
                }
            }
        }
        line = reader.readLine()
    }
    System.out.write(out.toString().toByteArray(Charsets.UTF_8)); System.out.flush()
}
