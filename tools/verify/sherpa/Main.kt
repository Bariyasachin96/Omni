package com.sachinbaria.easyvoice

import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import java.io.DataOutputStream
import java.io.File
import java.text.Normalizer
import org.json.JSONArray
import org.json.JSONObject

// tools/verify/sherpa: the app's own PiperText.kt and SherpaConfig.kt, unchanged,
// on sherpa-onnx's desktop build and the app's eSpeak NG bridge built for this
// machine (libeasyvoicepiper.so). See run.sh.

// The callback sherpa-onnx's JNI calls (invoke([F)Ljava/lang/Integer;), as
// SherpaEngine's.
private class Sink(val sink: (FloatArray) -> Unit) : (FloatArray) -> Int {
    override fun invoke(samples: FloatArray): Int { sink(samples); return 1 }
}

fun main(args: Array<String>) {
    when (args[0]) {
        "piper" -> piper(args)
        "family" -> family(args)
        else -> error("unknown command " + args[0])
    }
}

private fun espeak(dir: String) {
    val result = PiperNative.espeakInit(File(dir).absolutePath.toByteArray(Charsets.UTF_8))
    check(result == 0) { "eSpeak NG did not start: $result" }
}

// A text's sentences as the app makes them (SherpaEngine.synthesize).
private fun sentencesOf(plan: SherpaConfig.Plan, text: String): List<IntArray> {
    val espeakVoice = plan.espeakVoice
    return if (espeakVoice != null) PiperText.phonemize(text, espeakVoice)
    else listOf(Normalizer.normalize(text, Normalizer.Form.NFD).codePoints().toArray())
}

private fun string(cps: IntArray) = cps.joinToString("") { String(Character.toChars(it)) }

// piper <espeak dir> <rhasspy model> <its config> <key> <work dir> <texts file> <out prefix> <sid>
//
// A raw Piper voice converted and spoken exactly as the app does it, noise 0:
// SherpaVoices.downloadPiper's conversion (PiperText.Tokens, metadata appended),
// SherpaConfig.plan, the text's sentences (PiperText), its vowel clusters joined
// (Tokens.merge) and its pieces (SherpaConfig.pieces), each piece one run.
// Writes <out>.jsonl (per text: its sentences' phonemes, and each piece's
// sentences as phoneme strings, clusters as Piper writes them) and <out>.f32
// (every piece's samples, little-endian float32, in order).
private fun piper(args: Array<String>) {
    val (dir, srcModel, srcConfig, key, workDir, textsFile, out, sidText) = args.drop(1).let { a ->
        Eight(a[0], a[1], a[2], a[3], a[4], a[5], a[6], a[7])
    }
    val work = File(workDir).also { it.mkdirs() }
    val json = JSONObject(File(srcConfig).readText())
    val model = SherpaConfig.piperModel(work, key)
    File(srcModel).copyTo(model, overwrite = true)
    File(srcConfig).copyTo(SherpaConfig.piperConfig(work, key), overwrite = true)
    val tokens = PiperText.Tokens(json)
    SherpaConfig.piperTokens(work).writeText(tokens.text)
    PiperText.appendMetadata(model, PiperText.metadataOf(json))
    val plan = SherpaConfig.plan(JSONObject().put("key", key), work, "", 4)
    // Deterministic, as the reference: no noise.
    plan.config.model.vits.noiseScale = 0f
    plan.config.model.vits.noiseScaleW = 0f
    espeak(dir)
    val tts = OfflineTts(config = plan.config)
    val known = SherpaConfig.knownOf(SherpaConfig.piperTokens(work))
    val back = tokens.privateOf.entries.associate { (k, v) -> v to k }
    val family = json.optJSONObject("language")?.optString("family", "") ?: ""
    val texts = textsFor(textsFile, family)
    val sid = sidText.toInt()
    val lines = StringBuilder()
    val firstSound = ArrayList<String>()
    DataOutputStream(File("$out.f32").outputStream().buffered()).use { samplesOut ->
        for (text in texts) {
            // The time to the first sound: the text's phonemes and its first
            // piece made (a piece is made whole before it is heard).
            val asked = System.nanoTime()
            var heard = 0L
            val sentences = sentencesOf(plan, text)
            val merged = sentences.map { plan.tokens?.merge(it) ?: it }
            val pieces = SherpaConfig.pieces(merged) { it in known }
            val pieceJson = JSONArray()
            val counts = JSONArray()
            for (piece in pieces) {
                pieceJson.put(JSONArray(piece.map { sentence -> JSONArray(sentence.map { back[it] ?: String(Character.toChars(it)) }) }))
                var n = 0
                tts.generateWithConfigAndCallback("", GenerationConfig(silenceScale = plan.silenceScale, speed = 1f, sid = sid,
                    phonemeCodepoints = piece), Sink { samples ->
                    if (heard == 0L) heard = System.nanoTime()
                    for (x in samples) samplesOut.writeInt(java.lang.Float.floatToIntBits(x).let { Integer.reverseBytes(it) })
                    n += samples.size
                })
                counts.put(n)
            }
            firstSound.add(text.length.toString() + " chars " + (heard - asked) / 1_000_000 + " ms")
            lines.append(JSONObject().put("text", text).put("sentences", JSONArray(sentences.map { string(it) }))
                .put("pieces", pieceJson).put("counts", counts).toString()).append('\n')
        }
    }
    File("$out.jsonl").writeText(lines.toString())
    tts.release()
    println("  first sound (4 threads, a piece made whole): " + firstSound.joinToString(", "))
}

private data class Eight(val a: String, val b: String, val c: String, val d: String, val e: String, val f: String, val g: String, val h: String)

// The texts of a language (texts.tsv), and a long one made of its first text, so
// a voice is also read in several pieces.
private fun textsFor(file: String, family: String): List<String> {
    val all = File(file).readLines().filter { it.isNotBlank() && !it.startsWith("#") }.map { it.split('\t', limit = 2) }
    val own = all.filter { it[0] == family }.map { it[1] }.ifEmpty { all.filter { it[0] == "en" }.map { it[1] } }
    return own + List(8) { own.first() }.joinToString(" ")
}

// family <espeak dir> <models.json entry file> <model dir> <text> <sid>
//
// A sherpa-onnx model of the catalog, planned and spoken as the app does it
// (SherpaConfig.plan with the speaker's lexicon, then SherpaEngine.synthesize's
// two ways: phonemes in pieces, or the text to sherpa-onnx's own frontend).
// Prints one line: load time, time to the first sound, the sound's length, its
// peak and loudness (the run fails on silence, NaN or a length outside reason).
private fun family(args: Array<String>) {
    val entry = JSONObject(File(args[2]).readText())
    val dir = File(args[3])
    val text = args[4]
    val sid = args[5].toInt()
    val started = System.nanoTime()
    val plan = SherpaConfig.plan(entry, dir, SherpaConfig.lexiconVariant(entry, sid), 4)
    if (plan.espeakVoice != null) espeak(args[1])
    val tts = OfflineTts(config = plan.config)
    val loaded = System.nanoTime()
    var first = 0L
    val sound = ArrayList<Float>()
    var delivered = false
    val sink = Sink { samples -> if (first == 0L && samples.isNotEmpty()) first = System.nanoTime(); if (samples.isNotEmpty()) delivered = true; for (x in samples) sound.add(x) }
    // As SherpaEngine's run: a run whose callback said nothing (Kitten's) is
    // taken from what it returns.
    fun run(input: String, config: GenerationConfig) {
        delivered = false
        val audio = tts.generateWithConfigAndCallback(input, config, sink)
        if (!delivered && audio.samples.isNotEmpty()) { if (first == 0L) first = System.nanoTime(); for (x in audio.samples) sound.add(x) }
    }
    if (plan.espeakVoice != null || plan.textCodepoints) {
        val known = SherpaConfig.knownOf(File(dir, "tokens.txt"))
        val sentences = sentencesOf(plan, text).map { plan.tokens?.merge(it) ?: it }
        for (piece in SherpaConfig.pieces(sentences) { it in known }) {
            run("", GenerationConfig(silenceScale = plan.silenceScale, speed = 1f, sid = sid, phonemeCodepoints = piece))
        }
    } else {
        run(text, GenerationConfig(silenceScale = plan.silenceScale, speed = 1f, sid = sid))
    }
    val done = System.nanoTime()
    val rate = tts.sampleRate()
    tts.release()
    val seconds = sound.size.toDouble() / rate
    var peak = 0.0
    var energy = 0.0
    var nan = false
    for (x in sound) { if (x.isNaN()) nan = true; val a = kotlin.math.abs(x.toDouble()); if (a > peak) peak = a; energy += a * a }
    val rms = if (sound.isEmpty()) 0.0 else kotlin.math.sqrt(energy / sound.size)
    val good = !nan && seconds in 0.4..40.0 && peak > 0.02 && rms > 0.002
    println(String.format(java.util.Locale.ROOT, "%s %-44s %-8s load %5d ms, first sound %5d ms, all %6d ms, %5.2f s of sound at %d Hz, peak %.3f, rms %.4f",
        if (good) "ok  " else "FAIL", entry.getString("key"), entry.optString("engine_family"), (loaded - started) / 1_000_000,
        if (first == 0L) -1 else (first - loaded) / 1_000_000, (done - loaded) / 1_000_000, seconds, rate, peak, rms))
    if (!good) kotlin.system.exitProcess(1)
}
