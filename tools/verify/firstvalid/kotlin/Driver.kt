// The Kotlin firstValidCodePoint, over the corpus on stdin: one line per case,
// the code point in hex or -1, the same shape the C++ driver prints.
import com.sachinbaria.easyvoice.Detection
import java.io.BufferedReader
import java.io.InputStreamReader

fun main() {
    val out = System.out.bufferedWriter(Charsets.UTF_8)
    val input = BufferedReader(InputStreamReader(System.`in`, Charsets.UTF_8))
    while (true) {
        val line = input.readLine() ?: break
        out.write(Integer.toHexString(Detection.firstValidCodePoint(line, 0, line.length)))
        out.write('\n'.code)
    }
    out.flush()
}
