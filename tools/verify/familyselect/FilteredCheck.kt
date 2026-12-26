package replay

// THE KOTLIN HALF OF THE FILTERED-SHAPE GATE (2026-12-25, RE-POINTED 2026-12-26).
//
// Compares Families.resolve(cp, enabled, gatesOf(enabled)) -- the function the app
// runs whenever at least one language is enabled, which is always -- against
// reference/filtered.txt, code point by code point, for each of the eighteen sets.
//
// THE REFERENCE IS AutoTTS 5.7.7.26's own a.java (reference/PIN), not the C++ core.
// Wherever a.java answers, the recorded answer is a.java's answer, and the harness
// re-derives it from the decompile every run to prove that (provenance.py). Where
// a.java is silent, the recorded answer is the app's own Script-property row -- the
// one class AutoTTS cannot be the reference for -- and its size is pinned.
//
// THE MASK IS COMPARED WITH THE FAMILY, not instead of it. resolve() drops a code
// point whose row's gate bit is not in the enabled set's mask, so a wrong gate and
// a wrong family both surface here as a wrong answer; the ok3 half beside this one
// has no mask at all and would stay green through either.
//
// THE REFERENCE IS RUNS, NOT FAMILIES, because the answer is not a function of the
// family: a.java dispatches on code-point ranges, so two code points of one family
// can answer differently for the same set (U+20 and U+212A share "zz|zz" and answer
// "" and "en"). A run table compares every code point and cannot silently drop one.
//
// THE 212 DIFFERENCES ARE A DECIDED DEPARTURE, NOT A DEFECT, AND THEY ARE HELD STILL.
// Every one of them is one of two shapes, and both were decided on 2026-12-23, in
// the port's favour:
//   * the decimal digits of twenty scripts. AutoTTS answers pickFamilyLangArr(
//     FAMILY_DIGIT) -- en, es, fr, de, it, pt, ru, ja, zh, ko, ar, hi in that order.
//     DECIDED 2026-12-23 13:42: "a digit is not a language marker in any script, so
//     no digit votes" -- docs/FAMILY_DECISIONS.md item 3, and the rule is stated in
//     tools/unicode/gen_families.py. The port answers "", which is the decision.
//   * twelve symbols the port files under the punctuation family and AutoTTS
//     dispatches by script: U+2126 OHM (Greek), U+212A KELVIN, U+212B ANGSTROM,
//     U+2132, U+214E and U+FB00..U+FB06 (Latin). DECIDED the same day: "None of them
//     says anything about the language. Recommendation: removed, as now" --
//     docs/FAMILY_DECISIONS.md item 1. The port answers "", which is the decision.
// docs/FAMILY_DECISIONS.md opens with the rule that makes this the right reading:
// "a.java is not the authority and the core is not the authority, and neither is
// parity." So the reference is the side that still answers the old way, and the
// flip is what brings it to the decided answer.
//
// THE COUNTS ARE PINNED AT THE DECIDED SIZE. 270 digit and 34 symbol answers across
// the eighteen sets: if either figure moves, the decision has been undone somewhere
// and this fails rather than absorbing it, which is the one thing a "known
// difference" list must not do. Any OTHER disagreement fails too, so a new class of
// difference cannot hide behind the two old ones.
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
    // The decided size of the departure (docs/FAMILY_DECISIONS.md items 1 and 3),
    // measured over the eighteen sets: 270 digit answers and 34 symbol answers.
    val WANT_DIGITS = 270
    val WANT_SYMBOLS = 34
    // A GATE THAT CANNOT FAIL IS NOT A GATE (2026-12-25). EV_NEG=gate drops the South
    // Indic bit from the mask on purpose: the eighteen-set sweep must then report
    // every code point that bit let through, which is what proves the sweep is
    // reading the mask rather than the family alone.
    //
    // EV_NEG=value ALTERS ONE EXPECTED VALUE (2026-12-26): the answer the reference
    // gives U+0041 in the first set is replaced by a different one. Exactly one value
    // moves, whatever the record says there, so the run must fail naming that code
    // point -- which is what proves the comparison is live rather than a file
    // agreeing with itself.
    val neg = System.getenv("EV_NEG") ?: ""
    val firstSet = runs.keys.firstOrNull() ?: ""
    val gateMaskNeg = neg == "gate"
    val valueNeg = neg == "value"
    for ((setName, table) in runs) {
        val enabled = HashSet(setName.split(',').filter { it.isNotEmpty() })
        val gateMask = if (gateMaskNeg)
                           Families.gatesOf(enabled) and (1 shl 15).inv()
                       else Families.gatesOf(enabled)
        var differ = 0
        var firstDiff = ""
        var covered = 0
        for ((lo, hi, want) in table) {
            for (cp in lo..hi) {
                covered++
                val expect = if (valueNeg && cp == 0x41 && setName == firstSet)
                                 (if (want == "de") "en" else "de")
                             else want
                val got = Families.resolve(cp, enabled, gateMask)
                if (got == expect) continue
                when {
                    Character.isDigit(cp) -> knownDigits++
                    KNOWN_SYMBOLS.contains(cp) -> knownSymbols++
                    else -> {
                        differ++
                        if (firstDiff.isEmpty())
                            firstDiff = "U+%X want [%s] got [%s] (mask 0x%08x)".format(cp, expect, got, gateMask)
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
    if (knownDigits != WANT_DIGITS || knownSymbols != WANT_SYMBOLS) {
        println("FAIL  filtered          the decided departure is %d digit and %d symbol answers, this run measured %d and %d".format(
            WANT_DIGITS, WANT_SYMBOLS, knownDigits, knownSymbols))
        bad++
    }
    if (bad != 0) { println("FAIL  filtered          " + bad + " set(s) differ"); System.exit(1) }
    println("ok    filtered          the filtered shape matches AutoTTS everywhere but the decided departure: %d digit and %d symbol answers, over %d code points and %d runs".format(
        knownDigits, knownSymbols, compared, lines))
}
