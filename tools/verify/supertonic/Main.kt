// The Supertonic harness's driver: the app's own SupertonicText (compiled as it
// is) and SupertonicEngine's lifted infer (gen.py), on the desktop JVM.
package com.sachinbaria.easyvoice

import java.io.DataInputStream
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

private fun loadModel(dir: String, threads: Int): SupertonicEngine.Model {
    val config = JSONObject(File(dir, "onnx/tts.json").readText())
    val indexer = SupertonicEngine.parseIntArray(File(dir, "onnx/unicode_indexer.json").readText())
    val s = listOf("duration_predictor", "text_encoder", "vector_estimator", "vocoder").map {
        SupertonicEngine.createSession(File(dir, "onnx/$it.onnx"), threads)
    }
    val ae = config.getJSONObject("ae")
    val ttl = config.getJSONObject("ttl")
    return SupertonicEngine.Model(s[0], s[1], s[2], s[3], indexer, ae.getInt("sample_rate"), ae.getInt("base_chunk_size"),
        ttl.getInt("chunk_compress_factor"), ttl.getInt("latent_dim"))
}

private fun indexerOf(dir: String): IntArray = SupertonicEngine.parseIntArray(File(dir, "onnx/unicode_indexer.json").readText())

private fun jsonStrings(list: List<String>): String = JSONArray(list).toString()

fun main(args: Array<String>) {
    when (args[0]) {
        "text" -> {
            val indexer = indexerOf(args[1])
            val cache = HashMap<Int, Boolean>()
            val readable = { cp: Int -> cache.getOrPut(cp) { SupertonicText.charReadable(cp, indexer) } }
            File(args[3]).bufferedWriter().use { out ->
                File(args[2]).forEachLine { line ->
                    val row = JSONObject(line)
                    val lang = row.getString("lang")
                    val text = row.getString("text")
                    val chunks = SupertonicText.chunkText(text, SupertonicText.maxChunkFor(lang))
                    val pre = chunks.map { SupertonicText.preprocess(it, lang) }
                    var valid = true
                    var i = 0
                    while (i < text.length) { val cp = text.codePointAt(i); if (!readable(cp)) { valid = false; break }; i += Character.charCount(cp) }
                    val ids = JSONArray()
                    if (valid) for (p in pre) ids.put(JSONArray(SupertonicText.ids(p, indexer).toList()))
                    val cleaned = SupertonicText.readable(text, readable)
                    val pieces = SupertonicText.pieces(cleaned, lang)
                    out.write(jsonStrings(chunks) + "\t" + jsonStrings(pre) + "\t" + (if (valid) "1" else "0") + "\t" + ids.toString() +
                        "\t" + JSONObject.quote(cleaned) + "\t" + jsonStrings(pieces) + "\n")
                }
            }
        }
        "chars" -> {
            val indexer = indexerOf(args[1])
            val out = ByteArray(0x110000)
            for (cp in 0 until 0x110000) {
                if (cp in 0xD800..0xDFFF) continue
                out[cp] = if (SupertonicText.charReadable(cp, indexer)) 1 else 0
            }
            File(args[2]).writeBytes(out)
        }
        "audio" -> {
            System.setProperty("st.dir", args[1])
            val threads = args[4].toInt()
            val model = loadModel(args[1], threads)
            val cases = File(args[2]).readLines().map { JSONObject(it) }
            val input = DataInputStream(File(args[3]).inputStream().buffered())
            val n = input.readInt()
            check(n == cases.size) { "cases $n vs ${cases.size}" }
            var chunksSeen = 0
            var samples = 0L
            var worst = 0f
            var worstDuration = 0f
            var failures = 0
            var joinedOk = 0
            var stepTime = 0L
            for (case in cases) {
                val lang = case.getString("lang")
                val text = case.getString("text")
                val speed = case.getDouble("speed").toFloat()
                val style = SupertonicEngine.style(Any(), case.getString("voice")) ?: error("no style")
                val chunks = SupertonicText.chunkText(text, SupertonicText.maxChunkFor(lang))
                val count = input.readInt()
                if (count != chunks.size) { println("chunks differ: app ${chunks.size} sdk $count for " + text.take(60)); failures++ }
                for (k in 0 until count) {
                    val duration = input.readFloat()
                    val noise = FloatArray(input.readInt()) { input.readFloat() }
                    val wav = FloatArray(input.readInt()) { input.readFloat() }
                    if (k >= chunks.size) continue
                    val ids = SupertonicText.ids(SupertonicText.preprocess(chunks[k], lang), model.indexer)
                    var asked = -1
                    val t0 = System.nanoTime()
                    val mine = SupertonicEngine.infer(model, ids, style, speed, SupertonicEngine.STEPS, null) { size ->
                        asked = size
                        if (size == noise.size) noise.copyOf() else FloatArray(size)
                    }
                    stepTime += System.nanoTime() - t0
                    chunksSeen++
                    if (asked != noise.size || mine.size != wav.size) {
                        println("shape differs: noise app $asked sdk ${noise.size}, sound app ${mine.size} sdk ${wav.size}: " + chunks[k].take(60))
                        failures++
                        continue
                    }
                    for (i in wav.indices) worst = maxOf(worst, kotlin.math.abs(wav[i] - mine[i]))
                    samples += wav.size
                    worstDuration = maxOf(worstDuration, duration)
                }
                val joined = input.readInt()
                if (joined == 1) joinedOk++ else { println("the SDK's own join differs for " + text.take(60)); failures++ }
            }
            println("sound: ${cases.size} texts, $chunksSeen chunks, $samples samples, largest difference $worst; SDK join = chunks + 0.3 s silence in $joinedOk of ${cases.size}; app inference ${stepTime / 1_000_000} ms in all")
            if (failures > 0 || worst > 1e-3f) { println("sound DIFFERS"); kotlin.system.exitProcess(1) }
        }
        "speed" -> {
            for (r in listOf(0.3f, 0.5f, 0.66f, 0.7f, 1f, 1.5f, 1.9f, 2f, 3f, 4f, 6f, 8f)) {
                val m = SupertonicEngine.modelSpeedFor(r); val p = SupertonicEngine.playbackSpeedFor(r)
                println("rate $r -> model $m x playback $p = ${m * p} (wanted ${1.05 * r.coerceIn(0.1f, 6f)})")
            }
        }
        else -> error("unknown mode")
    }
}
