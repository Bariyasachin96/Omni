// ---- driver: iso3() must always answer iso3OfCodeUncached(lang) of the CURRENT lang
fun main() {
    val codes = (java.util.Locale.getISOLanguages().toList() + listOf("eng", "hin", "guj", "cmn", "zh", "iw", "in", "ji", "", "x", "UNKNOWN", "Hi", "EN"))
    val rnd = java.util.Random(11)
    var calls = 0L; var bad = 0
    val chunks = Array(64) { TextChunk("t", codes[rnd.nextInt(codes.size)]) }
    repeat(400000) {
        val c = chunks[rnd.nextInt(chunks.size)]
        if (rnd.nextInt(5) == 0) c.lang = codes[rnd.nextInt(codes.size)]
        repeat(1 + rnd.nextInt(4)) {
            calls++
            if (c.iso3() != iso3OfCodeUncached(c.lang)) { bad++; if (bad < 5) println("DIFF ${c.lang} -> ${c.iso3()}") }
        }
    }
    // four threads reading and reassigning the same chunks
    // THE ANSWER MUST BELONG TO A LANGUAGE THE CHUNK HAS HELD (2026-12-24, run 51632665154). This accepted the
    // language read BEFORE the call or the one read AFTER it, and a chunk can change twice inside that window: the
    // writers reassign every fiftieth read. An answer that was right for the language iso3() actually saw then
    // matched neither candidate, so a correct answer counted as a difference - 1 DIFFER in 800000 threaded calls on
    // a tree whose app code was byte-identical to one where this harness was green. The set of languages a chunk has
    // HELD is exact, and it still catches the bug this exists for: a stale memo answers with a language the chunk
    // never had. The writer records the language BEFORE assigning it, so a reader can never see a language that is
    // not yet in the set.
    val errors = java.util.concurrent.atomic.AtomicInteger()
    val firstDiff = java.util.concurrent.atomic.AtomicReference("")
    // THE SET HOLDS iso3 CODES, NOT LANGUAGE CODES (2026-12-24). The first cut of this compared the answer against the
    // chunk's languages - "asm" against "as" - and reported 765487 differences in 800000 reads on a tree where the
    // app was right, which is the same defect as the one it was written to fix: a check accusing code of a fault it
    // has not got. The reader compares the ANSWER to the answers the chunk's languages give.
    // WHAT THIS HALF CANNOT SEE, said rather than implied: a memo that never invalidates answers with a code for a
    // language the chunk DID hold, so it passes here. That is caught by the single-threaded half above, which
    // reassigns and reads in one order and is where EV_NEG=nokey fails.
    val held = Array(chunks.size) { i ->
        java.util.Collections.synchronizedSet(HashSet<String>()).also { it.add(iso3OfCodeUncached(chunks[i].lang)) }
    }
    val threads = (0 until 4).map { t -> Thread {
        val r = java.util.Random(100L + t)
        repeat(200000) {
            val idx = r.nextInt(chunks.size)
            val c = chunks[idx]
            val got = c.iso3()
            val known = synchronized(held[idx]) { HashSet(held[idx]) }
            if (got !in known) {
                errors.incrementAndGet()
                firstDiff.compareAndSet("", "DIFF got=$got answers-the-chunk-has-given=${known.sorted().joinToString(",")}")
            }
            if (r.nextInt(50) == 0) {
                val x = codes[r.nextInt(codes.size)]
                held[idx].add(iso3OfCodeUncached(x))
                c.lang = x
            }
        }
    } }
    threads.forEach { it.start() }; threads.forEach { it.join() }
    bad += errors.get()
    println("$calls single-thread calls + 800000 threaded: " + if (bad == 0) "IDENTICAL" else "$bad DIFFER")
    if (bad != 0 && firstDiff.get().isNotEmpty()) println(firstDiff.get())
    // A HARNESS THAT EXITS WITHOUT A VERDICT CANNOT BE BASELINED AND CANNOT BE BELIEVED (2026-12-24). This one exited
    // 1 on a tree it had been green on, and the run job could only quote its last line; a verdict line is what makes
    // the number comparable and what lets tools/ci/harness-baselines.tsv hold it to account.
    if (bad == 0) {
        println("HARNESS VERDICT: PASS chunkiso3 calls=$calls differ=0")
    } else {
        println("HARNESS VERDICT: FAIL chunkiso3 calls=$calls differ=$bad")
        kotlin.system.exitProcess(1)
    }
}
