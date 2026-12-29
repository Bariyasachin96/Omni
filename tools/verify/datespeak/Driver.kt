// WHAT A WRITTEN DATE IS SPOKEN AS, through the app's own PiperText.
//
//   Driver <cases.tsv> [capture]
//
// The subject is app/src/main/java/com/sachinbaria/easyvoice/PiperText.kt itself, compiled on the JVM with ICU4J
// standing in for android.icu (tools/verify/libjar.sh's lib_icu, the same jar langnames uses). Nothing here copies the
// date code: run.sh lifts the file, so a change in the app is a change this harness runs.
//
// THE CASES ARE INPUT/OUTPUT PAIRS AND THE OUTPUT IS WHAT IS SPOKEN. Column 3 is the prepared text - the string that
// goes to eSpeak NG, and the only thing a listener ever hears of a date. It was captured from the ICU implementation
// that shipped before 2026-12-29 and is held here as the expectation, so a change that alters the words a date is read
// with fails this harness rather than being heard by him. `capture` reprints the table (for review, not for pasting
// over a failure: a difference is a finding, and the decision to accept it is not this file's).
//
// IT WRITES UTF-8 AND READS UTF-8 EXPLICITLY, because a JVM's default encoding is the box's: Devanagari and Arabic
// month names are most of what this measures.
import com.sachinbaria.easyvoice.PiperText
import java.io.File
import java.util.Locale
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    if (args.isEmpty() || args.size > 2) {
        System.err.println("usage: Driver <cases.tsv> [capture]")
        exitProcess(2)
    }
    val capture = args.size == 2 && args[1] == "capture"
    val lines = File(args[0]).readLines(Charsets.UTF_8)
    var cases = 0
    var fails = 0
    for (line in lines) {
        if (line.isBlank() || line.startsWith("#")) continue
        val parts = line.split('\t')
        if (parts.size < 2) { System.err.println("bad line: $line"); exitProcess(2) }
        val tag = parts[0]
        val input = parts[1]
        val expected = if (parts.size > 2) parts[2] else ""
        val got = PiperText.prepare(input, Locale.forLanguageTag(tag))
        cases++
        if (capture) {
            println("$tag\t$input\t$got")
            continue
        }
        if (parts.size < 3) {
            System.err.println("no expectation for $tag: $input")
            exitProcess(2)
        }
        if (got != expected) {
            fails++
            println("FAIL $tag")
            println("   in:       $input")
            println("   expected: $expected")
            println("   got:      $got")
        }
    }
    if (capture) { println("# $cases case(s)"); return }
    // A RUN THAT MEASURED NOTHING MUST NOT LOOK LIKE A PASS (tools/ci/harness-run.sh reads this line).
    if (cases == 0) { println("HARNESS VERDICT: FAIL datespeak cases=0 checks=0 fails=1"); exitProcess(1) }
    if (fails > 0) { println("HARNESS VERDICT: FAIL datespeak cases=$cases checks=$cases fails=$fails"); exitProcess(1) }
    println("HARNESS VERDICT: PASS datespeak cases=$cases checks=$cases fails=0")
}
