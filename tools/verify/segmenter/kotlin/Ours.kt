// OUR SEGMENTER, AS THE APP RUNS IT (2026-12-26). The reference is AutoTTS's c3/d0.java t(), in
// tools/verify/segmenter/java/, lifted from autotts_reference/v5.7.7.26/decompiled_java/ and pinned
// in the tree. The other side used to be buildMixChunks sliced out of tts_engine_core.cpp; the core
// is being deleted, so it is now the Kotlin MixChunker the phone actually runs - same input TSV,
// same output line, so `diff` is still the entire test.
//
// The TSV columns and the neutral-type rule are diffmain.cpp's, unchanged: the point of a re-point is
// that the QUESTION does not move, only the implementation being asked.
import com.sachinbaria.easyvoice.ChunkResult
import com.sachinbaria.easyvoice.MixChunker
import com.sachinbaria.easyvoice.ReadingModes

private fun esc(text: String): String {
    val out = StringBuilder()
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        when {
            cp == '\n'.code -> out.append("\\n")
            cp < 0x20 || cp == 0x7f -> out.append("\\u").append("%04x".format(cp))
            else -> out.appendCodePoint(cp)
        }
        i += Character.charCount(cp)
    }
    return out.toString()
}

fun main() {
    val input = generateSequence(::readLine)
    for (line in input) {
        if (line.isEmpty()) continue
        val f = line.split('\t')
        val mode = f[0].toInt()
        val modes = ReadingModes(
            numberMode = f[1].toInt(),
            numberSpecific = "N",
            punctuationMode = f[2].toInt(),
            punctuationSpecific = "P",
            emojiMode = f[3].toInt(),
            emojiSpecific = "E",
            punctuationInFlow = f[4] == "1",
            smartNumber = f[5] == "1",
            smartNumberGroupSize = f[6].toInt(),
        )
        val dualLang = f[7]
        val mixNonLat = f[8]
        val deviceIso3 = f[9]
        val hints = f[10]
        val text = f[11].replace("\\t", "\t")
        // d0.t: n7 = 2 when (mode 1 and device==dualLang) or (mode 4/5 and device==mixNonLatin)
        var neutralType = 1
        if (mode == 1) { if (deviceIso3 == dualLang) neutralType = 2 }
        else if (mode == 4 || mode == 5) { if (deviceIso3 == mixNonLat) neutralType = 2 }
        val chunks: List<ChunkResult> = MixChunker.build(
            // isDual went with dual mode (deleted from the app 2026-12-30). The parameter never changed the chunker's
            // output - it was declared and not read - so the port is the same chunker for every mode here, and the
            // C++ side's mode 1 rows still compare against it.
            listOf(text), "LAT", "NONLAT", modes, "ND", neutralType, hints)
        println(chunks.joinToString(" | ") { "${it.type}:'${esc(it.text)}'" })
    }
}
