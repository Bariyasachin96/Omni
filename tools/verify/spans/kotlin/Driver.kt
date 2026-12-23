// The Kotlin scanScriptRuns, over the corpus on stdin: "count<TAB>slot:text..." per line.
import com.sachinbaria.easyvoice.ScriptRun
import com.sachinbaria.easyvoice.Spans
import java.io.BufferedReader
import java.io.InputStreamReader

fun main() {
    val out = System.out.bufferedWriter(Charsets.UTF_8)
    val input = BufferedReader(InputStreamReader(System.`in`, Charsets.UTF_8))
    val runs = ArrayList<ScriptRun>()
    while (true) {
        val line = input.readLine() ?: break
        runs.clear()
        Spans.scanScriptRuns(line, runs)
        out.write(runs.size.toString())
        for (r in runs) {
            out.write('\t'.code)
            out.write(r.script.toString())
            out.write(':'.code)
            out.write(line.substring(r.start, r.start + r.length))
        }
        out.write('\n'.code)
    }
    out.flush()
}
