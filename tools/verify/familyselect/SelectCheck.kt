package replay

// THE KOTLIN HALF OF THE SELECTION GATE (2026-12-25). Compares
// FamilySelection.select against the core's own answers in
// reference/selection.txt, per code point, for each recorded set. The reference
// was recorded with an EMPTY iso map, so this passes the identity mapping; the
// app passes its own map, which is the same function with a different argument.
import com.sachinbaria.easyvoice.Families
import com.sachinbaria.easyvoice.FamilySelection
import java.io.File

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
        for (cp in 0..0x10FFFF) {
            var key = Families.familyOf(cp)
            if (key.isEmpty()) key = "un|un"
            val want = table[key]
            if (want == null) { unknown++; continue }
            val got = FamilySelection.select(cp, ok, identity)
            checked++
            if (got != want) {
                differ++
                if (firstDiff.isEmpty()) firstDiff = "U+%X family=[%s] want [%s] got [%s]".format(cp, key, want, got)
            }
        }
        if (differ == 0) println("ok    set %-6s %d code points compared, %d keys the reference does not hold".format(setName, checked, unknown))
        else { println("FAIL  set %-6s %d of %d differ, first: %s".format(setName, differ, checked, firstDiff)); bad++ }
    }
    if (bad != 0) { println("FAIL  familyselect       " + bad + " set(s) differ"); System.exit(1) }
    println("ok    familyselect       the selection matches the core for every set")
}
