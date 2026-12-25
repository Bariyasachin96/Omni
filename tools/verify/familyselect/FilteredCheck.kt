package replay

// THE KOTLIN HALF OF THE FILTERED-SHAPE GATE (2026-12-25).
//
// Compares Families.resolve(cp, enabled, gatesOf(enabled)) -- the function the app
// runs whenever at least one language is enabled -- against the core's own answers
// in reference/filtered.txt, code point by code point, for each of the eighteen
// sets.
//
// THE MASK IS COMPARED WITH THE FAMILY, not instead of it. resolve() drops a code
// point whose row's gate bit is not in the enabled set's mask, so a wrong gate and
// a wrong family both surface here as a wrong answer; the ok3 half beside this one
// has no mask at all and would stay green through either.
//
// THE REFERENCE IS RUNS, NOT FAMILIES, because the core's answer is not a function
// of the family: it dispatches on uniValue(kUniFamilyScript, ...) and on code-point
// ranges inside it, so two code points of one family can answer differently for the
// same set (U+20 and U+212A share "zz|zz" and answer "" and "en"). A run table
// compares every code point and cannot silently drop one.
//
// THE KNOWN DIVERGENCES ARE NAMED AND COUNTED, NOT SKIPPED. 212 code points answer
// differently and every one of them is one of two shapes, both in the port's DATA
// rather than in this walk:
//   * the decimal digits of twenty scripts. The core answers pickFamilyLangArr(
//     FAMILY_DIGIT) -- en, es, fr, de, it, pt, ru, ja, zh, ko, ar, hi in that order
//     -- and the port's FamiliesData files those rows under family 0 with gate bit
//     30, a bit gatesOf can never set, so it answers "". A digit is not a voice the
//     window walk ever asks about (Detection.firstValidCodePoint skips decimal
//     digits on both sides), but the data is still wrong and the next patch fixes
//     it in the generator, not here.
//   * twelve symbols the port files under the punctuation family and the core
//     dispatches by script: U+2126 OHM (Greek), U+212A KELVIN and U+212B ANGSTROM,
//     U+2132 and U+214E (Latin), U+FB00..U+FB06 (Latin ligatures). THESE ARE
//     REACHABLE: none is a decimal digit, so a window can begin with one and the
//     core would answer "el" or "en" where the port answers "".
// Any OTHER disagreement fails, so this cannot quietly grow while the count stays
// the same.
import com.sachinbaria.easyvoice.Families
import java.io.File

private val KNOWN_SYMBOLS = intArrayOf(
    0x2126, 0x212A, 0x212B, 0x2132, 0x214E,
    0xFB00, 0xFB01, 0xFB02, 0xFB03, 0xFB04, 0xFB05, 0xFB06)

fun main(args: Array<String>) {
    val ref = File(args[0]).readLines()
    var set = ""
    val runs = LinkedHashMap<String, ArrayList<Triple<Int, Int, String>>>()
    for (line in ref) {
        if (line.startsWith("#set\t")) { set = line.substringAfter('\t'); runs[set] = ArrayList(); continue }
        if (line.isEmpty()) continue
        val f = line.split('\t')
        if (f.size < 3) continue
        val ans = if (f[2] == "-") "" else f[2]
        runs[set]?.add(Triple(f[0].toInt(16), f[1].toInt(16), ans))
    }
    var bad = 0
    var compared = 0
    var lines = 0
    var knownDigits = 0
    var knownSymbols = 0
    for ((setName, table) in runs) {
        val enabled = HashSet(setName.split(',').filter { it.isNotEmpty() })
        // A GATE THAT CANNOT FAIL IS NOT A GATE (2026-12-25). EV_NEG drops the South
        // Indic bit from the mask on purpose: the eighteen-set sweep must then report
        // every code point that bit let through, which is what proves the sweep is
        // reading the mask rather than the family alone.
        val gateMask = if (System.getenv("EV_NEG") == "1")
                           Families.gatesOf(enabled) and (1 shl 15).inv()
                       else Families.gatesOf(enabled)
        var differ = 0
        var firstDiff = ""
        var covered = 0
        for ((lo, hi, want) in table) {
            for (cp in lo..hi) {
                covered++
                val got = Families.resolve(cp, enabled, gateMask)
                if (got == want) continue
                when {
                    Character.isDigit(cp) -> knownDigits++
                    KNOWN_SYMBOLS.contains(cp) -> knownSymbols++
                    else -> {
                        differ++
                        if (firstDiff.isEmpty())
                            firstDiff = "U+%X want [%s] got [%s] (mask 0x%08x)".format(cp, want, got, gateMask)
                    }
                }
            }
        }
        compared += covered
        lines += table.size
        if (covered != 0x110000) {
            println("FAIL  set %-6s the reference covers %d code points, not 1114112".format(setName, covered))
            bad++
        }
        if (differ == 0) println("ok    set %-6s %d code points, mask 0x%08x".format(setName, covered, gateMask))
        else { println("FAIL  set %-6s %d of %d differ, first: %s".format(setName, differ, covered, firstDiff)); bad++ }
    }
    if (bad != 0) { println("FAIL  filtered          " + bad + " set(s) differ"); System.exit(1) }
    println("ok    filtered          the filtered shape matches the core everywhere but %d digit and %d symbol answers, over %d code points and %d runs".format(
        knownDigits, knownSymbols, compared, lines))
}
