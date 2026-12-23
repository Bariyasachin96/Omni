// The Kotlin fold's side of tools/verify/normalizer: "<from hex> <to hex>" for
// every code point the hand table changes, the same output as the Java reference
// and as cpp/. diff is the whole test.
import com.sachinbaria.easyvoice.FancyFold

fun main() {
    val out = System.out.bufferedWriter(Charsets.UTF_8)
    var cp = 0
    while (cp <= 0x10FFFF) {
        if (cp < 0xD800 || cp > 0xDFFF) {
            val mapped = FancyFold.mapOf(cp)
            if (mapped != cp) out.write(Integer.toHexString(cp) + " " + Integer.toHexString(mapped) + "\n")
        }
        cp++
    }
    out.flush()
}
