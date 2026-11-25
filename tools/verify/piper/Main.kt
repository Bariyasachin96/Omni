package com.sachinbaria.easyvoice
import java.io.DataOutputStream
import java.io.File
import org.json.JSONObject

// tools/verify/piper: the app's Piper code against Piper's own.
//   ids <espeak dir> <configs list> <texts.jsonl> <out.tsv>
//   audio <espeak dir> <model> <config with noise 0> <texts.jsonl> <out.bin>
fun main(args: Array<String>) {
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
                    for ((si, sentence) in PiperEngine.phonemesOf(json, text).withIndex()) {
                        if (sentence.isEmpty()) continue
                        out.write(key + "\t" + ti + "\t" + si + "\t" + PiperEngine.idsOf(json, sentence).joinToString(",") + "\n")
                    }
                }
            }
        }
    } else {
        val json = File(args[3]).readText()
        val texts = File(args[4]).readLines().map { JSONObject("{\"t\":$it}").getString("t") }
        DataOutputStream(File(args[5]).outputStream().buffered()).use { out ->
            for (text in texts) {
                val sentences = PiperEngine.audioOf(args[2], json, text)
                out.writeInt(sentences.size)
                for (pcm in sentences) { out.writeInt(pcm.size); for (x in pcm) out.writeShort(x.toInt()) }
            }
        }
    }
}
