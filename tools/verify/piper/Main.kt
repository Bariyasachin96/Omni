package com.sachinbaria.easyvoice
import java.io.DataOutputStream
import java.io.File
import org.json.JSONObject

// tools/verify/piper: the app's Piper code against Piper's own.
//   ids <espeak dir> <configs list> <texts.jsonl> <out.tsv>
//   audio <espeak dir> <model> <config with noise 0> <texts.jsonl> <out.bin>
//   split <espeak dir> <model> <config with noise 0> <texts.jsonl> <out dir>
//     PiperSplit cuts the model (out/encoder.onnx, out/decoder.onnx); for every
//     text the app's streamed raw sound (PiperEngine.streamPiece, chunk by
//     chunk as it is spoken) is written to out/streamed.bin, and the split's
//     latent name to out/latent.
//   level: PiperEngine.level against the rule written out.
fun main(args: Array<String>) {
    if (args[0] == "level") { checkLevel(); return }
    val rc = PiperNative.espeakInit(args[1].toByteArray(Charsets.UTF_8))
    if (rc != 0) error("espeakInit = $rc")
    if (args[0] == "ids") {
        val configs = File(args[2]).readLines().filter { it.isNotBlank() }
        val texts = File(args[3]).readLines().map { JSONObject("{\"t\":$it}").getString("t") }
        File(args[4]).bufferedWriter().use { out ->
            for (path in configs) {
                val json = File(path).readText()
                val key = File(path).name.removeSuffix(".onnx.json").removeSuffix(".json")
                for ((ti, text) in texts.withIndex()) {
                    for ((pi, piece) in PiperEngine.piecesOf(json, text).withIndex()) {
                        out.write(key + "\t" + ti + "\t" + pi + "\t" + piece.joinToString(",") + "\n")
                    }
                }
            }
        }
    } else if (args[0] == "audio") {
        val json = File(args[3]).readText()
        val texts = File(args[4]).readLines().map { JSONObject("{\"t\":$it}").getString("t") }
        DataOutputStream(File(args[5]).outputStream().buffered()).use { out ->
            for (text in texts) {
                val sentences = PiperEngine.audioOf(args[2], json, text)
                out.writeInt(sentences.size)
                for (pcm in sentences) { out.writeInt(pcm.size); for (x in pcm) out.writeShort(x.toInt()) }
            }
        }
    } else if (args[0] == "split") {
        val model = File(args[2])
        val json = File(args[3]).readText()
        val texts = File(args[4]).readLines().map { JSONObject("{\"t\":$it}").getString("t") }
        val dir = File(args[5]).also { it.mkdirs() }
        val encoder = File(dir, "encoder.onnx")
        val decoder = File(dir, "decoder.onnx")
        val started = System.nanoTime()
        val result = PiperSplit.split(model, encoder, decoder)
        println("split ${model.name}: latent ${result.latent}, ${result.channels} channels, float16 ${result.float16}, " +
            "${(System.nanoTime() - started) / 1_000_000} ms; encoder ${encoder.length()} + decoder ${decoder.length()} bytes (model ${model.length()})")
        File(dir, "latent").writeText(result.latent)
        val sizes = ArrayList<Int>()
        val firsts = ArrayList<Int>()
        DataOutputStream(File(dir, "streamed.bin").outputStream().buffered()).use { out ->
            for (text in texts) {
                val before = sizes.size
                val pieces = PiperEngine.streamedOf(encoder.path, decoder.path, result.float16, json, text, sizes)
                if (sizes.size > before) firsts.add(sizes[before])
                out.writeInt(pieces.size)
                for (sound in pieces) { out.writeInt(sound.size); for (x in sound) out.writeFloat(x) }
            }
        }
        // THE PLAN IS IN THE LOG, because it is now pinned and a pinned plan that nobody prints is a claim rather
        // than a fact: this line is what says which chunk sizes the comparison ran with (2026-12-29).
        println("streamed: ${texts.size} texts in ${sizes.size} chunks, chunk sizes ${sizes.distinct()}, " +
            "each text's first chunk ${firsts.distinct()} samples")
        // THE THREADS GO IN THE SAME LINE, AND INTO A FILE REF.PY READS (2026-12-29). A number nobody prints is a
        // claim: the reference has to run on the count the app speaks on, so the count this harness used is written
        // down here, printed beside the plan, and handed to ref.py as its argument. It comes from the app's own
        // speakingThreads(), lifted by gen.py, so there is one rule in the tree and this file does not restate it.
        val threads = PiperEngine.speakingThreadsOf()
        File(dir, "threads").writeText("$threads\n")
        // WHAT THIS LINE DOES NOT CERTIFY (2026-12-29). The chunk plan is pinned by gen.py, so this compares the
        // chunked decode path against Piper's own split at one fixed plan - it is not a verdict on the app's adaptive
        // chunk sizing (StreamClock.firstFrames/laterFrames and the heavy-decoder fallback), which depends on decode
        // speed and is measured on a device, not here. Said in the output rather than in a commit message, because a
        // green from this harness reads as "streaming is verified" to everyone who sees it.
        println("streamed: the chunk plan is PINNED, so this certifies the chunked decode path at that plan and NOT " +
            "the app's adaptive chunk sizing; both sides ran on $threads intra-op threads (the app's speakingThreads())")
    }
}

// The streamed level, against the rule written out on its own: every chunk is
// scaled by the loudest raw sample of the stream so far -- the voice's start
// peak, then every chunk up to and including this one -- so a louder chunk is
// never clipped and a quieter one after it keeps the louder one's scale.
fun checkLevel() {
    fun expected(x: Float, peak: Float): Short =
        if (peak < 1e-8f) 0 else ((x / peak).coerceIn(-1f, 1f) * 32767f).coerceIn(-32767f, 32767f).toInt().toShort()
    fun ruled(start: Float, chunks: List<FloatArray>): List<ShortArray> {
        var peak = start
        return chunks.map { c -> peak = maxOf(peak, c.maxOf { kotlin.math.abs(it) }); ShortArray(c.size) { expected(c[it], peak) } }
    }
    val quiet = FloatArray(100) { (it % 7 - 3) / 30f }        // peak 0.1
    val loud = FloatArray(100) { (it % 9 - 4) / 8f }           // peak 0.5
    val silence = FloatArray(10)
    val cases = listOf(
        "a voice's start peak scales its quieter chunk" to Pair(0.2f, listOf(quiet)),
        "a louder chunk raises the peak before it is scaled: nothing clipped" to Pair(0.2f, listOf(loud)),
        "a quieter chunk after a louder one keeps the louder one's scale" to Pair(0.2f, listOf(loud, quiet)),
        "no start peak: the first chunk's own" to Pair(0f, listOf(quiet, loud, quiet)),
        "silence stays silence" to Pair(0f, listOf(silence, silence)),
    )
    for ((name, case) in cases) {
        val got = PiperEngine.levelOf(case.first, *case.second.toTypedArray())
        val want = ruled(case.first, case.second)
        check(got.size == want.size && got.indices.all { got[it].contentEquals(want[it]) }) { "level: " + name }
    }
    println("level: ${cases.size} checks pass")
}

// THE LOGGER'S SHAPE, FOR SynthTrace ALONE (2026-12-23). The real EasyVoiceLogger writes through
// android.util.Log, so it cannot be compiled here, and SynthTrace's finish() is one info() line. Before the
// producer's change nothing in this harness needed a logger; now one does. The signatures are the app's
// own -- TAG, debug(tag, () -> String), info(tag, msg), error(tag, msg) -- so a change to any of them is a
// compile error here rather than a silent mismatch. This is the one fake in the file, and it is a fake
// because the real thing is Android.
object EasyVoiceLogger {
    fun shape(text: CharSequence?): String = ""
    const val TAG = "EasyVoice"
    inline fun debug(tag: String, msg: () -> String) { }
    fun info(tag: String, msg: String) { }
    fun error(tag: String, msg: String) { }
}
