package replay

// THE KOTLIN SIDE OF THE SCRIPT-FAMILY PROOF, and the only side that is ours.
//
// Compares our port -- Families.familyOf / Families.resolve in
// app/src/main/java/com/sachinbaria/easyvoice -- against AutoTTS's own a.java,
// over every code point, in the two shapes the core asked the question in:
//
//   family     the whole family, "primary|m1,m2,..." in iteration order, for
//              every code point. The order is part of the behaviour: a.java's
//              f() and clsCLD2.d walk the member set and take the first enabled
//              one, so a different order is a different voice.
//   filtered   the language the enabled set resolves to, for one language set.
//
// THE SPELLING OF "NO ANSWER" IS THE REFERENCE'S. The unfiltered reference prints
// a.java's Unknown family as "un|un"; our port has no such family and answers
// "". Printing "un|un" for it here makes the two sides' silence equal, so a line
// that differs is a line where one side answered and the other did not -- which
// is what the comparison is counting.
//
// AN EMPTY SET IS NOT MEASURED HERE. clsCLD2.d with nothing enabled asks a.java
// for the family, while the app takes the okIso3 shape instead
// (FamilySelection.select, measured by tools/verify/familyselect). Printing ""
// for the empty set keeps this harness from claiming to measure a shape neither
// side uses.
import com.sachinbaria.easyvoice.Families
import java.io.BufferedOutputStream
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.PrintStream

fun main(args: Array<String>) {
    val mode = args.getOrNull(0) ?: ""
    if (mode != "family" && mode != "filtered") {
        System.err.println("usage: ScriptFamilyKt family | filtered <comma,set>")
        kotlin.system.exitProcess(2)
    }
    val out = PrintStream(
        BufferedOutputStream(FileOutputStream(FileDescriptor.out), 1 shl 20), false, "UTF-8")
    if (mode == "family") {
        for (cp in 0..0x10FFFF) {
            val f = Families.familyOf(cp)
            out.print(Integer.toHexString(cp))
            out.print(' ')
            out.println(if (f.isEmpty()) "un|un" else f)
        }
    } else {
        val enabled = HashSet<String>()
        val spec = args.getOrNull(1) ?: ""
        if (spec.isNotEmpty()) for (part in spec.split(',')) if (part.isNotEmpty()) enabled.add(part)
        // Asked once per decision, not once per code point -- the same call the
        // app makes in WindowedDetector, so the mask under test is the app's.
        val mask = Families.gatesOf(enabled)
        for (cp in 0..0x10FFFF) {
            val res = if (enabled.isEmpty()) "" else Families.resolve(cp, enabled, mask)
            out.print(Integer.toHexString(cp))
            out.print(' ')
            out.println(res)
        }
    }
    out.flush()
}
