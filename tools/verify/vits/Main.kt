package com.sachinbaria.easyvoice
import java.io.DataOutputStream
import java.io.File
import org.json.JSONObject

// tools/verify/vits: the app's Ninada and MMS code against the libraries.
//   vocab <out.tsv>                         every Ninada vocabulary, probed at every code point
//   ninada <texts.jsonl> <out.tsv>          blocks, cleaned text and ids, per text and language
//   mms <tokens.txt> <texts.jsonl> <out.tsv> <language> MmsText's ids per text
//   defaults                                the noise a voice speaks with, per family
//   sound <ninada|mms> <lang> <model.onnx> <texts.jsonl> <out dir> [tokens.txt]
//     PiperSplit cuts the model; each text's pieces (piecesFor) are spoken by the
//     whole model as infer runs it, and streamed chunk by chunk (streamPiece),
//     noise 0. Written: ids.tsv, whole.bin, infer.bin, streamed.bin.
private fun texts(path: String): List<String> = File(path).readLines().map { JSONObject("{\"t\":$it}").getString("t") }
private fun esc(s: String) = s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r")

fun main(args: Array<String>) {
    when (args[0]) {
        "vocab" -> File(args[1]).bufferedWriter().use { out ->
            for (lang in NinadaText.LANGUAGES.sorted()) {
                val v = NinadaText.vocab(lang)
                out.write("$lang\tpad\t${v.padId}\n$lang\tblank\t${v.blankId}\n")
                for (cp in 0..0x10FFFF) {
                    if (cp in 0xD800..0xDFFF) continue
                    v.id(String(Character.toChars(cp)))?.let { out.write(String.format("%s\tU+%04X\t%d\n", lang, cp, it)) }
                }
                for (t in listOf("<PAD>", "<BLNK>")) v.id(t)?.let { out.write("$lang\t$t\t$it\n") }
            }
        }
        "ninada" -> {
            val all = texts(args[1])
            File(args[2]).bufferedWriter().use { out ->
                for ((case, text) in all.withIndex()) {
                    val blocks = NinadaText.blocks(text)
                    for (lang in NinadaText.LANGUAGES.sorted()) {
                        out.write("$case\t$lang\t${blocks.size}\n")
                        for ((i, block) in blocks.withIndex()) {
                            out.write("$case\t$lang\t$i\t${esc(block)}\t${esc(NinadaText.clean(block, lang))}\t${NinadaText.ids(block, lang).joinToString(",")}\n")
                        }
                        // pieces() is what the engine asks for: the same ids, block by block
                        val pieces = NinadaText.pieces(text, lang)
                        if (pieces.size != blocks.size || pieces.indices.any { !pieces[it].contentEquals(NinadaText.ids(blocks[it], lang)) }) error("pieces != blocks' ids for case $case $lang")
                    }
                }
            }
            println("ninada app: ${all.size} texts x ${NinadaText.LANGUAGES.size} languages")
        }
        "mms" -> {
            val vocab = MmsText.parseTokens(File(args[1]).readText(), args.getOrElse(4) { "" })
            File(args[3]).bufferedWriter().use { out ->
                for ((case, text) in texts(args[2]).withIndex()) out.write("$case\t${MmsText.ids(text, vocab).joinToString(",")}\n")
            }
        }
        // calibration <tokens dir> <keys...>: the text every split is checked
        // with must give the model at least eight of the voice's own characters,
        // whatever Piper's sample is (none, a Latin name, a sentence).
        "calibration" -> {
            var checked = 0
            val samples = listOf("", "Gujarati", "Hello, how are you today?")
            fun spoken(ids: LongArray, skip: Set<Long>) = (1 until ids.size step 2).count { ids[it] !in skip }
            for (lang in NinadaText.LANGUAGES) for (sample in samples) {
                val text = NinadaText.calibration(lang, sample)
                val ids = NinadaText.pieces(text, lang).first()
                val space = NinadaText.vocab(lang).id(" ")!!.toLong()
                if (spoken(ids, setOf(space)) < 8) error("ninada $lang: the split check reads too little of \"$text\"")
                checked++
            }
            for (key in args.drop(2)) {
                val vocab = MmsText.parseTokens(File(args[1], "$key/tokens.txt").readText(), key.substringBefore('-'))
                for (sample in samples) {
                    val text = MmsText.calibration(vocab, sample)
                    val ids = MmsText.pieces(text, vocab).firstOrNull() ?: error("mms $key: the split check has no input (\"$text\")")
                    if (ids.count { it != 0L && it != (vocab.ids[" "]?.toLong() ?: -1L) } < 8) error("mms $key: the split check reads too little of \"$text\"")
                    checked++
                }
            }
            println("calibration: $checked voice x sample cases, each split check reads at least 8 of the voice's own characters")
        }
        "defaults" -> {
            Harness.zeroNoise = false
            for ((family, lang) in listOf(VitsVoices.Family.NINADA to "hi", VitsVoices.Family.NINADA to "en", VitsVoices.Family.MMS to "hin")) {
                val n = PiperEngine.noiseOf(VitsVoices.Spec(family, lang, family.sampleRate, null))
                println("${family.name.lowercase()} $lang ${n[0]} ${n[1]} ${n[2]}")
            }
        }
        "sound" -> {
            val family = if (args[1] == "ninada") VitsVoices.Family.NINADA else VitsVoices.Family.MMS
            val vocab = if (args.size > 6) MmsText.parseTokens(File(args[6]).readText(), args[2].substringBefore('-')) else null
            val spec = VitsVoices.Spec(family, args[2], family.sampleRate, vocab)
            Harness.zeroNoise = true
            val model = File(args[3])
            val dir = File(args[5]).also { it.mkdirs() }
            val encoder = File(dir, "encoder.onnx")
            val decoder = File(dir, "decoder.onnx")
            val started = System.nanoTime()
            val result = PiperSplit.split(model, encoder, decoder)
            println("split ${model.name}: latent ${result.latent}, ${result.channels} channels, float16 ${result.float16}, " +
                "${(System.nanoTime() - started) / 1_000_000} ms; encoder ${encoder.length()} + decoder ${decoder.length()} bytes (model ${model.length()})")
            val voice = PiperEngine.open(model.path, encoder.path, decoder.path, result.float16, spec)
            val all = texts(args[4])
            // warm the sessions (the app's voices stay loaded)
            PiperEngine.piecesOf(spec, all[0]).firstOrNull()?.let { PiperEngine.streamedOf(voice, it); PiperEngine.wholeOf(voice, it) }
            val firsts = ArrayList<Double>()
            val firstSizes = HashSet<Int>()
            var count = 0
            DataOutputStream(File(dir, "whole.bin").outputStream().buffered()).use { w ->
            DataOutputStream(File(dir, "infer.bin").outputStream().buffered()).use { inf ->
            DataOutputStream(File(dir, "streamed.bin").outputStream().buffered()).use { st ->
            File(dir, "ids.tsv").bufferedWriter().use { idsOut ->
                for ((ti, text) in all.withIndex()) {
                    for ((pi, ids) in PiperEngine.piecesOf(spec, text).withIndex()) {
                        idsOut.write("$ti\t$pi\t${ids.joinToString(",")}\n")
                        val whole = PiperEngine.wholeOf(voice, ids)
                        w.writeInt(whole.size); for (x in whole) w.writeFloat(x)
                        val pcm = PiperEngine.inferOf(voice, ids)
                        inf.writeInt(pcm.size); for (x in pcm) inf.writeShort(x.toInt())
                        val s = PiperEngine.streamedOf(voice, ids)
                        st.writeInt(s.sound.size); for (x in s.sound) st.writeFloat(x)
                        firsts.add(s.firstMs); s.chunks.firstOrNull()?.let { firstSizes.add(it) }
                        count++
                    }
                }
            } } } }
            firsts.sort()
            println("streamed: $count pieces; first chunk ${firstSizes.sorted()} samples; first sound median ${"%.1f".format(firsts[firsts.size / 2])} ms, slowest ${"%.1f".format(firsts.last())} ms (this machine, 4 threads)")
        }
        else -> error("unknown command " + args[0])
    }
}
