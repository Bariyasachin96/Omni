
// One event of the mixed/multilingual chunk building: a detected run, or a
// chunk that must stay apart.
class Event(val separate: Boolean, val text: String, val lang: String)

fun main() {
    val langs = listOf("eng", "hin", "guj", "urd")
    val pieces = listOf("", " ", "Tap ", "→ ", "next", "lua", "・13 ", "new messages", "नमस्ते ", "123", ", ", "😀")
    var cases = 0; var events = 0; var before = 0; var after = 0; var bad = 0
    val rnd = java.util.Random(20261106)
    repeat(200_000) {
        val n = 1 + rnd.nextInt(12)
        // Mostly few languages, so neighbours often share one.
        val pool = langs.subList(0, 1 + rnd.nextInt(langs.size))
        val evs = List(n) { Event(rnd.nextInt(6) == 0, pieces[rnd.nextInt(pieces.size)], pool[rnd.nextInt(pool.size)]) }
        val chunks = mutableListOf<TextChunk>()
        val joiner = ChunkJoiner(chunks)
        // Which events each chunk holds, worked out from what the joiner did.
        val owners = mutableListOf<MutableList<Event>>()
        var problem: String? = null
        for (e in evs) {
            val sizeBefore = chunks.size
            if (e.separate) joiner.separate(TextChunk(e.text, e.lang)) else joiner.detected(e.text, e.lang)
            when (chunks.size) {
                sizeBefore + 1 -> owners.add(mutableListOf(e))
                sizeBefore -> {
                    val group = owners.lastOrNull()
                    if (group == null) problem = "joined with nothing before it"
                    else {
                        val prev = group.last()
                        if (e.separate) problem = "a separate chunk was joined"
                        else if (prev.separate) problem = "a run was joined into a separate chunk"
                        else if (prev.lang != e.lang) problem = "joined across languages ${prev.lang}/${e.lang}"
                        group.add(e)
                    }
                }
                else -> problem = "chunk count jumped by ${chunks.size - sizeBefore}"
            }
            if (problem != null) break
        }
        if (problem == null) {
            if (chunks.joinToString("") { it.text } != evs.joinToString("") { it.text }) problem = "text lost, added or reordered"
            else for (i in chunks.indices) {
                if (owners[i].any { it.lang != chunks[i].lang }) { problem = "chunk language differs from its pieces"; break }
                if (owners[i].joinToString("") { it.text } != chunks[i].text) { problem = "chunk text differs from its pieces"; break }
                if (i > 0 && !owners[i].first().separate && !owners[i - 1].last().separate && chunks[i].lang == chunks[i - 1].lang) {
                    problem = "two neighbouring detected chunks of ${chunks[i].lang} left apart"; break
                }
            }
        }
        cases++; events += evs.size; before += evs.size; after += chunks.size
        if (problem != null) {
            bad++
            if (bad <= 5) println("BAD: $problem  in " + evs.joinToString(" | ") { (if (it.separate) "S" else "D") + ":" + it.lang + ":'" + it.text + "'" })
        }
    }
    println("cases $cases, pieces $events, chunks spoken before $before, after $after (${"%.1f".format(100.0 * (before - after) / before)}% fewer speak() calls)")
    if (bad > 0) { println("FAIL: $bad cases"); kotlin.system.exitProcess(1) }
    println("ALL PASS")
}
