// DOES THE VOICE'S LOCALE CHANGE WHERE ICU STARTS WORDS? Measured, not assumed.
//
// The audit item said PiperText.expandAbbreviations should pass the voice's locale to BreakIterator.getWordInstance()
// instead of taking the phone's default, on the theory that the dictionary-based scripts (Thai, Lao, Khmer, Burmese,
// Japanese, Chinese) only get their dictionaries when the locale says so. In ICU 79.1 they get them either way: every
// one of those scripts breaks IDENTICALLY with and without the locale, so the change would have been a no-op on the
// text path - which is why it was withdrawn rather than landed. See docs/CODE_NOTES.md, "the word iterator's locale".
//
// THIS FILE IS THE RECORD OF THAT MEASUREMENT, and a watch on the assumption: if a future ICU ever makes the locale
// matter for a script, this fails and says so, because then PiperText really does need the argument.
import com.ibm.icu.text.BreakIterator
import com.ibm.icu.util.ULocale
import java.io.File

private fun starts(text: String, locale: ULocale?, line: Boolean): List<Int> {
    val iterator = when {
        line -> BreakIterator.getLineInstance(if (locale == null) ULocale.getDefault() else locale)
        locale == null -> BreakIterator.getWordInstance()
        else -> BreakIterator.getWordInstance(locale)
    }
    iterator.setText(text)
    val out = ArrayList<Int>()
    var at = iterator.first()
    while (at != BreakIterator.DONE) { out.add(at); at = iterator.next() }
    return out
}

fun main(args: Array<String>) {
    val file = File(args.getOrElse(0) { "cases.tsv" })
    // EV_NEG=line swaps the LINE iterator in on the localised side: a comparison that cannot see a different
    // segmentation is a comparison that proves nothing, and this is the control that shows it can.
    val line = System.getenv("EV_NEG") == "line"
    var same = 0
    var differ = 0
    for (raw in file.readLines()) {
        if (raw.isBlank() || raw.startsWith("#")) continue
        val tab = raw.indexOf('\t')
        if (tab <= 0) continue
        val tag = raw.substring(0, tab)
        val text = raw.substring(tab + 1)
        val plain = starts(text, null, false)
        val localised = starts(text, ULocale.forLanguageTag(tag), line)
        if (plain == localised) same++ else {
            differ++
            println("DIFFERENT  $tag  plain=$plain  localised=$localised")
        }
    }
    println("scripts: ${same + differ}  identical: $same  different: $differ  (ICU " + ULocale.getDefault() + " default)")
    if (differ > 0) {
        println("FAIL the locale now changes word starts, so the argument is no longer inert: PiperText should pass it")
        kotlin.system.exitProcess(1)
    }
    println("PASS the word iterator's locale changes nothing for any script measured here")
}
