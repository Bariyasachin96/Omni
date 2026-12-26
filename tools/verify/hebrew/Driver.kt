// tools/verify/hebrew: THE HEBREW VOICE'S FRONTEND, RUN FOR REAL (2026-12-26).
//
//   Driver.kt <nakdimon.onnx> <he_IL-saspeech-medium.onnx.json> <texts.tsv> <out.tsv>
//
// The app's own files, compiled unmodified: HebrewFrontend.sentences, which is
// Nakdimon through ONNX Runtime and then HebrewRules, with HebrewNumbers and
// HebrewLatin in front of them exactly as PiperEngine.phonemize puts them. The
// model and the config are the real ones - the model from Piper's repository at
// the commit Nakdimon.kt pins, the config from our own catalogue's entry for
// this voice - so this is the frontend the phone runs, on the bytes the phone
// downloads, with no stand-in for either.
//
// One line per text: its index, the IPA, the phoneme count, how many of those
// phonemes the voice's id map does NOT have (it must be 0: ids() drops an unknown
// symbol in silence, so an unknown phoneme is a word with a hole in it), and the
// ids the model would receive - BOS, each phoneme followed by its pad, EOS, which
// is Piper's phonemes_to_ids and what the app's ids() does.
import com.sachinbaria.easyvoice.HebrewFrontend
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import org.json.JSONObject

fun main(args: Array<String>) {
    val model = File(args[0])
    val configPath = File(args[1])
    val texts = File(args[2]).readLines().filter { it.isNotBlank() }
    val out = File(args[3])

    val env = OrtEnvironment.getEnvironment()
    val session = env.createSession(model.absolutePath, OrtSession.SessionOptions())
    val config = JSONObject(configPath.readText())
    val idMap = config.getJSONObject("phoneme_id_map")
    val known = HashSet<String>()
    val keys = idMap.keys()
    while (keys.hasNext()) known.add(keys.next())
    val pad = idMap.optJSONArray("_")?.length() ?: 0
    val bos = idMap.optJSONArray("^")?.length() ?: 0
    val eos = idMap.optJSONArray("\$")?.length() ?: 0

    out.bufferedWriter().use { w ->
        for ((index, text) in texts.withIndex()) {
            val sentences = try {
                HebrewFrontend.sentences(text, session, env)
            } catch (ex: Throwable) {
                w.write("$index\tERROR\t${ex.javaClass.simpleName}: ${ex.message}\t0\t0\t0\n")
                continue
            }
            val phonemes = sentences.flatten()
            val ipa = sentences.joinToString("") { it.joinToString("") }
            val unknown = phonemes.filter { it !in known }
            // Piper's phonemes_to_ids: BOS, then each phoneme and a pad, then EOS. An unknown phoneme is skipped,
            // which is why the count above has to be zero rather than small.
            var ids = bos + eos
            for (p in phonemes) if (p in known) ids += idMap.getJSONArray(p).length() + pad
            w.write("$index\t$ipa\t${phonemes.size}\t${unknown.size}\t$ids\t${unknown.joinToString("")}\n")
        }
    }
    session.close()
    println("hebrew: ${texts.size} texts, ${model.length()} bytes of Nakdimon, ${known.size} symbols in the id map")
}
