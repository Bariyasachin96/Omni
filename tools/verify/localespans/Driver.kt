
// ---- fakes of the Android span classes the lifted function touches ---------
// LocaleSpan.getLocale() may be null (a span built from an empty LocaleList).
class LocaleSpan(val locale: java.util.Locale?)

// getSpans keeps Android's SpannableStringInternal rule: spans in the order
// they were SET (insertion order), a span overlapping [start, end] counts, and
// for a non-empty span and a non-empty query a span that only touches the
// query's edge does not.
class FakeSpanned(private val text: String, private val spans: List<Triple<LocaleSpan, Int, Int>>) : CharSequence {
    override val length: Int get() = text.length
    override fun get(index: Int): Char = text[index]
    override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = text.subSequence(startIndex, endIndex)
    override fun toString(): String = text
    @Suppress("UNUSED_PARAMETER")
    fun <T> getSpans(queryStart: Int, queryEnd: Int): Array<LocaleSpan> {
        val found = ArrayList<LocaleSpan>()
        for ((s, a, b) in spans) {
            if (a > queryEnd) continue
            if (b < queryStart) continue
            if (a != b && queryStart != queryEnd) {
                if (a == queryEnd) continue
                if (b == queryStart) continue
            }
            found.add(s)
        }
        return found.toTypedArray()
    }
    fun getSpanStart(s: LocaleSpan): Int = spans.first { it.first === s }.second
    fun getSpanEnd(s: LocaleSpan): Int = spans.first { it.first === s }.third
}
fun CharSequence.toSpannable(): FakeSpanned = this as FakeSpanned

fun main(args: Array<String>) {
    val cases = if (args.isNotEmpty()) args[0].toInt() else 200000
    val rnd = java.util.Random(20261111)
    val langs = listOf("hi", "en", "gu", "ar", null)
    var newBad = 0; var oldDropped = 0; var oldRepeated = 0; var oldWrongLang = 0; var oldCrash = 0
    var withSpans = 0; var examples = 0
    // spans the way an app or a screen reader sets them: apart, in text order,
    // each with a locale -- the old function's faults there are the ones a user hears
    var plain = 0; var plainDropped = 0
    for (c in 0 until cases) {
        val len = rnd.nextInt(40)
        val sb = StringBuilder()
        for (i in 0 until len) sb.append(if (rnd.nextInt(5) == 0) ' ' else ('a' + rnd.nextInt(26)))
        val text = sb.toString()
        val n = if (len == 0) 0 else rnd.nextInt(5)
        val spans = ArrayList<Triple<LocaleSpan, Int, Int>>()
        for (k in 0 until n) {
            var a = rnd.nextInt(len + 1); var b = rnd.nextInt(len + 1)
            if (a > b) { val t = a; a = b; b = t }
            if (rnd.nextInt(6) == 0) { a = len - 1; b = len }            // a span on the last character
            val lang = langs[rnd.nextInt(langs.size)]
            spans.add(Triple(LocaleSpan(lang?.let { java.util.Locale(it) }), a, b))
        }
        if (spans.isNotEmpty()) withSpans++
        val isPlain = spans.isNotEmpty() && spans.all { it.first.locale != null && it.second < it.third } &&
            (1 until spans.size).all { spans[it - 1].third <= spans[it].second }
        val input = FakeSpanned(text, spans)

        // What the tree must give: walk the spans in TEXT order, each from where
        // the one before ended; every non-blank character exactly once.
        val got = splitNew(input, text)
        // 1. pieces, in order, are the text's characters, each once
        val covered = IntArray(len)
        var pos = 0; var ok = true; var why = ""
        for (piece in got) {
            val at = text.indexOf(piece.text, pos)
            if (piece.text.isEmpty() && len > 0) { ok = false; why = "an empty piece"; break }
            if (at < 0) { ok = false; why = "a piece not in order: '" + piece.text + "'"; break }
            if (text.substring(pos, at).isNotBlank()) { ok = false; why = "text dropped before '" + piece.text + "'"; break }
            for (i in at until at + piece.text.length) covered[i]++
            pos = at + piece.text.length
        }
        if (ok && len > 0 && text.substring(pos).isNotBlank()) { ok = false; why = "text dropped at the end" }
        if (ok) for (i in 0 until len) if (text[i] != ' ' && covered[i] != 1) { ok = false; why = "char $i covered ${covered[i]} times"; break }
        // 2. languages: a piece inside a span carries its language; outside, UNKNOWN
        if (ok) {
            var p2 = 0
            for (piece in got) {
                val at = text.indexOf(piece.text, p2); p2 = at + piece.text.length
                if (piece.text.isBlank() && got.size == 1) continue      // the whole-text fallback
                val owner = spans.filter { it.second <= at && at < it.third && it.second < it.third }
                    .minByOrNull { it.second }
                val want = owner?.first?.locale?.language ?: "UNKNOWN"
                if (owner == null) {
                    if (piece.lang != "UNKNOWN") { ok = false; why = "piece outside every span is '" + piece.lang + "'"; break }
                } else if (piece.lang != want) {
                    // an overlapping later span may own this piece: it starts where the earlier ended
                    val alt = spans.filter { it.second < it.third && it.third >= at + piece.text.length && it.second <= at + piece.text.length - 1 }
                        .map { it.first.locale?.language ?: "UNKNOWN" }
                    if (piece.lang !in alt) { ok = false; why = "piece '" + piece.text + "' is '" + piece.lang + "', span says '" + want + "'"; break }
                }
                // 3. no piece of only white space unless it is the whole-text fallback
                if (piece.text.isBlank() && piece.lang == "UNKNOWN") { ok = false; why = "a blank gap became a piece"; break }
            }
        }
        if (!ok) {
            newBad++
            if (examples < 5) { examples++; println("TREE WRONG: $why\n  text='$text' spans=" + spans.map { Triple(it.first.locale?.language, it.second, it.third) } + "\n  got=" + got.map { it.text to it.lang }) }
        }

        // the old function, counted only
        try {
            val old = splitOld(input, text)
            val joined = old.joinToString("") { it.text }
            val want = text.filter { it != ' ' }
            val have = joined.filter { it != ' ' }
            if (isPlain) { plain++; if (have.length < want.length) plainDropped++ }
            if (have.length < want.length) oldDropped++
            else if (have.length > want.length) oldRepeated++
            else if (have != want) oldDropped++
            val wrong = old.any { piece ->
                val at = text.indexOf(piece.text)
                piece.lang != "UNKNOWN" && at >= 0 && spans.none { (it.first.locale?.language ?: "") == piece.lang && it.second <= at && at < it.third }
            }
            if (wrong) oldWrongLang++
        } catch (_: Throwable) { oldCrash++ }
    }
    println("$cases texts ($withSpans with locale spans): tree wrong $newBad")
    println("  old ($cases): text dropped $oldDropped, text repeated $oldRepeated, a language on the wrong text $oldWrongLang, threw (null locale) $oldCrash")
    println("  old, spans apart and in text order, each with a locale: $plain texts, a letter dropped in $plainDropped")
    if (newBad > 0) { println("FAIL"); kotlin.system.exitProcess(1) }
    println("ALL PASS")
}
