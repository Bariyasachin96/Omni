// The ours side of tools/verify/normalizer: FancyFold, every code point.
//
// The reference (ref/Sweep.java, over AutoTTS's clsCLD2.a(int)) prints the same shape, so the
// comparison is a diff of two answers to one question: "<from hex> <to hex>" for each code point
// that changes. mapOf is the fold's first step and the one that answers to clsCLD2.a; fold() adds
// UnicodeData's styling forms on top of it, which is ours and not the reference's to define.
import com.sachinbaria.easyvoice.FancyFold

fun main() {
    val out = StringBuilder()
    for (cp in 0..0x10FFFF) {
        val mapped = FancyFold.mapOf(cp)
        if (mapped == cp) continue
        out.append(Integer.toHexString(cp)).append(' ').append(Integer.toHexString(mapped)).append('\n')
        if (out.length > (1 shl 20)) { print(out); out.setLength(0) }
    }
    print(out)
}
