// The three sources, as stubs the lifted function reads.
class Prefs(val map: Map<String, String>) { operator fun get(key: String): String? = map[key] }
object LangStore {
    fun storedList(prefs: Prefs, prefix: String, terminator: String, limit: Int = 4096): ArrayList<String> {
        val out = ArrayList<String>()
        var i = 0
        while (i < limit) {
            val v = prefs[prefix + i] ?: break
            if (v.isEmpty() || v == terminator) break
            out.add(v); i++
        }
        return out
    }
}
object EasyVoiceTtsService { var engineList: ArrayList<String> = ArrayList() }
var lastScanEngines: List<String> = emptyList()

object OldEF { //OLD//
}
object NewEF { //NEW//
}

var bad = 0
fun check(what: String, ok: Boolean) { if (!ok) { println("FAIL " + what); bad++ } }

fun main() {
    val pool = listOf("com.google.android.tts", "com.samsung.SMT", "com.eloq", "org.rhvoice", "com.x.my_tts", "com.sachinbaria.easyvoice")
    val rnd = java.util.Random(12)
    var cases = 0; var differed = 0
    repeat(20000) {
        val scan = pool.filter { rnd.nextInt(3) == 0 }
        val live = pool.filter { rnd.nextInt(3) == 0 }
        val stored = pool.filter { rnd.nextInt(3) == 0 }
        lastScanEngines = scan
        EasyVoiceTtsService.engineList = ArrayList(live)
        val prefs = Prefs(stored.withIndex().associate { (i, p) -> "engine_$i" to p } + mapOf("engine_${stored.size}" to "end"))
        cases++
        val o = OldEF.previousEngines(prefs).toList()
        val n = NewEF.previousEngines(prefs).toList()
        if (o != n) differed++
        // nothing dropped: every engine any source knows about is there, once
        val union = (scan + live + stored).toSet()
        check("all sources kept: $scan | $live | $stored", n.toSet() == union)
        check("no duplicates: $n", n.size == n.toSet().size)
        // the order is the precedence: the newest result first, in its own order
        check("the scan result leads: $n", n.take(scan.size) == scan)
        // the two lists that only ever add, add in their own order
        val rest = n.drop(scan.size)
        check("then the live list, then the stored one: $rest", rest == (live + stored).distinct().filter { it !in scan })
    }
    println("$cases three-way combinations, old and new differ in $differed")
    check("old and new answer the same", differed == 0)
    println(if (bad == 0) "PASS" else "FAILED ($bad)")
    kotlin.system.exitProcess(if (bad == 0) 0 else 1)
}
