// The Kotlin family answer, in the same shape as AutoTTS's Main.java: one line
// per code point, "hex answer", for one enabled-language set.
import com.sachinbaria.easyvoice.Families

fun main(args: Array<String>) {
    val enabled = HashSet<String>()
    if (args.isNotEmpty() && args[0].isNotEmpty()) enabled.addAll(args[0].split(','))
    val gates = Families.gatesOf(enabled)
    val out = System.out.bufferedWriter(Charsets.UTF_8)
    for (cp in 0..0x10FFFF) {
        out.write(Integer.toHexString(cp))
        out.write(' '.code)
        out.write(Families.resolve(cp, enabled, gates))
        out.write('\n'.code)
    }
    out.flush()
}
