// The Kotlin scriptSlot, every code point, one hex line each.
import com.sachinbaria.easyvoice.Spans

fun main() {
    val out = System.out.bufferedWriter(Charsets.UTF_8)
    for (cp in 0..0x10FFFF) {
        out.write(Integer.toHexString(Spans.scriptSlot(cp)))
        out.write('\n'.code)
    }
    out.flush()
}
