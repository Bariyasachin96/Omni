import kotlin.system.exitProcess

// THE SWEEP: our IsoCodes.kt against AutoTTS's c3.e, over every language code
// CLD2's full build can return.
//
// OUR SIDE IS THE REAL KOTLIN. IsoCodes.kt is lifted whole by gen.py (two
// mechanical shims for the JVM: Locale.of, which is Java 19+, and the Android
// version test around it) and compiled with this file, so what is measured is
// the object the app ships, its own init block, its own maps, its own
// normalizeTag/toIso3. Nothing here restates an answer of ours.
//
// THE REFERENCE IS NOT OURS. AutoTtsCodes is AutoTTS 5.7.7.18's own c3.e,
// transcribed from the APK's decompilation and pinned there by run.sh (sha256)
// and pin.py (literals and statement order). It is compiled with javac and
// called here.
//
// A code agrees when both sides answer the same, or when both refuse. A
// difference is allowed ONLY when declared.tsv names it, with the decision that
// made it and where that decision is recorded -- and a declared row that no
// longer happens is a failure too, so the list cannot outlive the code it
// explains or quietly grow.
//
//   args: <IsoCodes.kt> <codes.txt> <declared.tsv>
fun main(args: Array<String>) {
    val isoKt = java.io.File(args[0]).readText()
    val codes = java.io.File(args[1]).readLines().map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
    val declared = readDeclared(args[2])

    // THE DEPRECATED-SPELLING GUARD, kept from the harness this replaces. AutoTTS's
    // c3.e has three pre-1989 ISO 639-1 spellings (in, iw, ji) and ours adds the
    // fourth, Javanese jw, at the owner's word on 2026-11-06. A FIFTH pair, or a
    // silent loss of jw, fails here instead of looking like a mapping.
    val hand = Regex("toIso3Map\\[\"([^\"]+)\"\\]\\s*=\\s*\"([^\"]+)\"")
        .findAll(isoKt).map { it.groupValues[1] }.toSortedSet()
    val deprecated = hand.filter { it == "in" || it == "iw" || it == "ji" || it == "jw" }.toSortedSet()
    if (deprecated.toString() != "[in, iw, ji, jw]") {
        println("GUARD FAILED: IsoCodes.kt's deprecated-spelling pairs are $deprecated, expected [in, iw, ji, jw]")
        println("(jw -> jav added 2026-11-06; see CLAUDE.md, \"NORWEGIAN, FILIPINO AND JAVANESE\")")
        exitProcess(2)
    }

    var benign = 0
    var agree = 0
    var declaredUsed = 0
    var real = 0
    val used = HashSet<String>()

    for (code in codes) {
        val ref = AutoTtsCodes.c(code)
        val ours = IsoCodes.toIso3(code)
        if (ref == null && ours == null) { benign++; continue }
        if (ref != null && ref == ours) { agree++; continue }
        val row = declared[code]
        if (row != null && row.ref == (ref ?: "-") && row.ours == (ours ?: "-")) {
            declaredUsed++
            used.add(code)
            println("DECLARED  $code: c3.e.c ${show(ref)} -> ours ${show(ours)}   [${row.why}]")
            continue
        }
        real++
        if (ref == null) {
            // c3.e.c refuses this code, and ours names one. If that name could be a
            // language an engine offers, we would route text AutoTTS would not.
            println("REAL  $code: c3.e.c refuses it, ours makes ${show(ours)}" +
                (if (ours != null && IsoCodes.toIso2(ours) != null) " (a real iso3)" else ""))
        } else {
            println("REAL  $code: c3.e.c '${ref}' vs ours ${show(ours)}")
        }
    }

    // A DECLARED ROW THAT NO LONGER HAPPENS IS A FAILURE. Either the departure was
    // reverted (then delete the row) or it moved (then say where it went); a row
    // left standing over a difference that no longer exists is a green with no
    // subject, and the next real difference could hide behind it.
    var stale = 0
    for ((code, row) in declared) {
        if (used.contains(code)) continue
        stale++
        println("STALE  $code: declared as c3.e.c ${row.ref} -> ours ${row.ours}, but the two sides no longer differ that way")
    }

    println()
    println("codes swept:                            " + codes.size)
    println("both refuse (c3.e.c null, ours null):   " + benign)
    println("same answer:                            " + agree)
    println("declared departures (declared.tsv):     " + declaredUsed)
    println("REAL differences:                       " + real)
    val ok = real == 0 && stale == 0
    println("HARNESS VERDICT: " + (if (ok) "PASS" else "FAIL") + " langcodes codes=" + codes.size +
        " benign=" + benign + " declared=" + declaredUsed + " real=" + real)
    if (!ok) exitProcess(1)
}

private fun show(s: String?) = if (s == null) "null" else "'" + s + "'"

private class Row(val ref: String, val ours: String, val why: String)

private fun readDeclared(path: String): Map<String, Row> {
    val out = HashMap<String, Row>()
    for (line in java.io.File(path).readLines()) {
        val t = line.trim()
        if (t.isEmpty() || t.startsWith("#")) continue
        val f = t.split("\t")
        if (f.size != 4) throw IllegalStateException("declared.tsv: expected 4 fields, got ${f.size}: $t")
        out[f[0]] = Row(f[1], f[2], f[3])
    }
    return out
}
