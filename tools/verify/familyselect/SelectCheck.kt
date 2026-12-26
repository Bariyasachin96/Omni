package replay

// THE KOTLIN HALF OF THE okIso3 SELECTION GATE (2026-12-25, RE-POINTED 2026-12-26).
//
// Compares FamilySelection.select against AutoTTS's own answers in
// reference/selection.txt, per code point, for each recorded set. The reference is
// AutoTTS 5.7.7.26's com/vnspeak/autotts/a.java (reference/PIN), swept by the
// harness; it was recorded with an EMPTY iso map, so this passes the identity
// mapping, and the app passes its own map, which is the same function with a
// different argument.
//
// A KEY THE REFERENCE DOES NOT HOLD IS A FAILURE (2026-12-26). This used to count
// them and move on, so a family the port had invented, or renamed, was compared
// against nothing at all while the run stayed green. Two rows are the exceptions,
// and both are decided departures this shape can see; anything else is red:
//
//   * THE DIGIT FAMILY, which the port never asks about, because it decided that a
//     digit is not a language marker in any script (docs/FAMILY_DECISIONS.md item
//     3). Its row must be the ONLY row the port leaves unvisited, one per set: if
//     digits start voting again, or a family is dropped, this fails.
//   * U+0933 LLA, whose port row is "mr|kok,ne" where a.java's is "mr|mr,kok"
//     (item 2: Marathi first, Konkani and Nepali added, because that is what the
//     character is evidence for). Its answer is compared against a.java's own row,
//     and that code point is the only one allowed to do it.
import com.sachinbaria.easyvoice.Families
import com.sachinbaria.easyvoice.FamilySelection
import java.io.File

// a.java's digit family: en, es, fr, de, it, pt, ru, ja, zh, ko, ar, hi, in the
// order a.java iterates it. The port decided this row does not vote.
private const val DIGIT_FAMILY = "en|de,hi,ru,pt,ko,en,it,fr,es,zh,ar,ja"

// U+0933 LLA, the one code point whose port row is not a.java's (item 2).
private const val LLA = 0x0933
private const val LLA_REFERENCE_KEY = "mr|mr,kok"

fun main(args: Array<String>) {
    val ref = File(args[0]).readLines()
    val identity: (String) -> String = { it }
    var set = ""
    val expected = LinkedHashMap<String, LinkedHashMap<String, String>>()
    for (line in ref) {
        if (line.startsWith("#set\t")) { set = line.substringAfter('\t'); expected[set] = LinkedHashMap(); continue }
        if (line.isEmpty() || !line.contains('\t')) continue
        val key = line.substringBefore('\t')
        val ans = line.substringAfter('\t')
        expected[set]?.put(key, if (ans == "-") "" else ans)
    }
    var bad = 0
    for ((setName, table) in expected) {
        val ok = HashSet(setName.split(',').filter { it.isNotEmpty() })
        var differ = 0
        var unknown = 0
        var checked = 0
        var firstDiff = ""
        val asked = HashSet<String>()
        for (cp in 0..0x10FFFF) {
            var key = Families.familyOf(cp)
            if (key.isEmpty()) key = "un|un"
            var want = table[key]
            if (want == null) {
                if (cp != LLA) {
                    unknown++
                    if (firstDiff.isEmpty()) firstDiff = "U+%X family=[%s] is not in the reference".format(cp, key)
                    continue
                }
                want = table[LLA_REFERENCE_KEY]
                if (want == null) {
                    unknown++
                    if (firstDiff.isEmpty()) firstDiff = "the reference holds no row for %s".format(LLA_REFERENCE_KEY)
                    continue
                }
                asked.add(LLA_REFERENCE_KEY)
            }
            asked.add(key)
            val got = FamilySelection.select(cp, ok, identity)
            checked++
            if (got != want) {
                differ++
                if (firstDiff.isEmpty()) firstDiff = "U+%X family=[%s] want [%s] got [%s]".format(cp, key, want, got)
            }
        }
        // NO ROW OF THE REFERENCE MAY GO UNASKED. A family the port no longer
        // reaches is a family that stopped being tested, which looks exactly like
        // a green run.
        val unasked = table.keys.filter { it !in asked }
        val unexpected = unasked.filter { it != DIGIT_FAMILY }
        if (unexpected.isNotEmpty()) {
            println("FAIL  set %-6s %d reference row(s) the port never asks about, first: [%s]".format(
                setName, unexpected.size, unexpected.first()))
            bad++
        }
        if (!table.containsKey(DIGIT_FAMILY)) {
            println("FAIL  set %-6s the reference holds no digit family row [%s]".format(setName, DIGIT_FAMILY))
            bad++
        } else if (!unasked.contains(DIGIT_FAMILY)) {
            // The port asked about the digit family, so digits vote again and the
            // decision at docs/FAMILY_DECISIONS.md item 3 has been undone somewhere.
            println("FAIL  set %-6s the port asks about the digit family [%s]: digits vote again".format(
                setName, DIGIT_FAMILY))
            bad++
        }
        if (differ == 0 && unknown == 0) println("ok    set %-6s %d code points compared, %d rows".format(setName, checked, table.size))
        else { println("FAIL  set %-6s %d of %d differ, %d unknown key(s), first: %s".format(setName, differ, checked, unknown, firstDiff)); bad++ }
    }
    if (bad != 0) { println("FAIL  familyselect       " + bad + " set(s) differ"); System.exit(1) }
    println("ok    familyselect       the selection matches AutoTTS for every set")
}
