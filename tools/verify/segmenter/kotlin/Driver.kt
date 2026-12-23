// The Kotlin segmenter's side of tools/verify/segmenter: reads the same TSV on
// stdin and prints the same line per case as cpp/diffmain.cpp, so `diff` is the
// whole test.
import com.sachinbaria.easyvoice.ChunkResult
import com.sachinbaria.easyvoice.MixChunker
import com.sachinbaria.easyvoice.ReadingModes

private fun esc(s: String): String {
    val out = StringBuilder()
    var i = 0
    while (i < s.length) {
        val cp = s.codePointAt(i)
        val len = Character.charCount(cp)
        when {
            cp == 0x0A -> out.append("\\n")
            cp < 0x20 || cp == 0x7F -> out.append("\\u").append(String.format("%04x", cp))
            else -> out.append(s, i, i + len)
        }
        i += len
    }
    return out.toString()
}

fun main() {
    val input = System.`in`.bufferedReader(Charsets.UTF_8)
    // UTF-8 out, always: the JVM's default charset is the platform's, and an
    // ASCII one turns every non-Latin chunk into "?".
    val writer = System.out.bufferedWriter(Charsets.UTF_8)
    val out = StringBuilder()
    while (true) {
        val line = input.readLine() ?: break
        if (line.isEmpty()) continue
        val f = line.split('\t')
        val mode = f[0].toInt()
        val m = ReadingModes()
        m.numberMode = f[1].toInt()
        m.punctuationMode = f[2].toInt()
        m.emojiMode = f[3].toInt()
        m.punctuationInFlow = f[4] == "1"
        m.smartNumber = f[5] == "1"
        m.smartNumberGroupSize = f[6].toInt()
        val dualLang = f[7]
        val mixNonLat = f[8]
        val deviceIso3 = f[9]
        val hints = f[10]
        val text = f[11].replace("\\t", "\t")
        var neutralType = 1
        if (mode == 1) { if (deviceIso3 == dualLang) neutralType = 2 }
        else if (mode == 4 || mode == 5) { if (deviceIso3 == mixNonLat) neutralType = 2 }
        m.numberSpecific = "N"; m.punctuationSpecific = "P"; m.emojiSpecific = "E"
        val chunks: List<ChunkResult> = MixChunker.build(
            listOf(text), "LAT", "NONLAT", m, "ND", neutralType, hints, mode == 1)
        out.setLength(0)
        for ((i, c) in chunks.withIndex()) {
            if (i > 0) out.append(" | ")
            out.append(c.type).append(":'").append(esc(c.text)).append("'")
        }
        writer.write(out.toString())
        writer.write("\n")
    }
    writer.flush()
}
