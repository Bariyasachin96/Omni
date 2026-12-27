// tools/verify/japanese: THE PORT OF PIPER'S JAPANESE FRONTEND, ON OPENJTALK'S OWN LABELS (2026-12-27).
//
//   Driver.kt <labels.tsv> <out.tsv>
//
// The app's own JapaneseFrontend.kt, compiled unmodified, is handed the
// full-context labels OpenJTalk produced for each sentence and asked for the
// voice's phonemes. Nothing is stubbed and nothing is re-implemented here: the
// labels are the real ones (record.py), and what comes out is compared with
// Piper's own frontend on the same labels (compare.py).
import com.sachinbaria.easyvoice.JapaneseFrontend
import java.io.File

fun main(args: Array<String>) {
    val input = File(args[0])
    val out = File(args[1])
    out.bufferedWriter().use { w ->
        for (line in input.readLines()) {
            if (line.isBlank()) continue
            val parts = line.split("\t")
            val index = parts[0]
            val labels = parts.getOrElse(1) { "" }.split("\u001f").filter { it.isNotEmpty() }
            val phonemes = JapaneseFrontend.phonemes(labels)
            w.write(index + "\t" + phonemes.joinToString("") + "\t" + phonemes.size + "\n")
        }
    }
    println("japanese: " + input.readLines().count { it.isNotBlank() } + " sentences")
}
