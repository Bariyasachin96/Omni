// DOES THE STUB ANSWER EXACTLY WHAT WAS RECORDED?
//
//   StubCheckKt <corpus>
//
// Every `call` line in the corpus is replayed through RecordedCld2 -- the same
// object a Kotlin port of the span functions will call -- and compared field for
// field with the line it came from: summary, language3, percent3, score3,
// text_bytes, is_reliable.
//
// This is the Kotlin half of what replay_check proves in C++: the recorded
// answers are reachable from the Kotlin side, keyed the way the port will key
// them, with no CLD2 anywhere. A miss here is a failure, not a default.
package replay

import kotlin.system.exitProcess

fun main(args: Array<String>) {
    val corpus = if (args.isNotEmpty()) args[0] else "corpus/replay.corpus"
    val loaded = RecordedCld2.load(corpus)
    if (loaded == 0) {
        println("stub: loaded no answers from $corpus")
        exitProcess(1)
    }
    var checked = 0
    var differ = 0
    var first = ""
    java.io.File(corpus).forEachLine { line ->
        val f = line.split('\t')
        if (f[0] != "call" || f.size < 10) return@forEachLine
        val shape = f[1].toInt()
        val hint = f[2].toInt()
        val text = RecordedCld2.unescape(f[3])
        val want = RecordedCld2.Answer(
            summary = RecordedCld2.languageFromCode(f[4]),
            language3 = f[5].split(',').map { RecordedCld2.languageFromCode(it) }.toIntArray(),
            percent3 = f[6].split(',').map { it.toInt() }.toIntArray(),
            score3 = f[7].split(',').map { it.toDouble() }.toDoubleArray(),
            textBytes = f[8].toInt(),
            reliable = f[9].toInt() != 0,
        )
        val got = if (shape == 1) RecordedCld2.extDetect(text, hint) else RecordedCld2.detectWindow(text, hint)
        checked++
        // The escape pair must be lossless too: a text that comes back escaped
        // differently is a text the stub would not find.
        if (RecordedCld2.escape(text) != f[3]) {
            differ++
            if (first.isEmpty()) first = "escape round-trip: ${f[3].take(60)} -> ${RecordedCld2.escape(text).take(60)}"
        }
        if (got == null || !got.sameAs(want)) {
            differ++
            if (first.isEmpty()) {
                first = "case line: shape=$shape hint=$hint bytes=${f[3].take(60)}\n" +
                    "  want ${f[4]} ${f[5]} ${f[6]} ${f[7]} ${f[8]} ${f[9]}\n" +
                    "  got  ${got?.let { "${RecordedCld2.languageCode(it.summary)} " +
                        it.language3.joinToString(",") { l -> RecordedCld2.languageCode(l) } } ?: "no answer"}"
            }
        }
    }
    println("stub: $loaded answers loaded, $checked replayed, $differ differ, ${RecordedCld2.misses} misses, ${RecordedCld2.languageCount} languages")
    if (differ > 0 || RecordedCld2.misses > 0) {
        println("STUB FAILED\n$first")
        exitProcess(1)
    }
    println("STUB PASSED: every recorded answer is served, field for field")
}
