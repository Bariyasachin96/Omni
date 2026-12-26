// WHAT OUR KOTLIN CHUNKER MAKES OF EACH CASE, one line per chunk.
//
//   Driver <cases.tsv> <raw|prepared> <out file>
//
// This is the subject half of tools/verify/speechtext. It calls the app's own
// MixChunker.build, in the same settings the phone uses for a mixed utterance
// (Auto numbers, Auto punctuation, Auto emoji, punctuation in flow, smart
// numbers on, group size 1, English the Latin language and Hindi the non-Latin
// one), and writes the chunks it produced:
//
//   CASE<TAB>id<TAB>raw text
//   TEXT<TAB>the prepared text          (only when PiperText.prepare changed it)
//   CHUNK<TAB>lang<TAB>the chunk's text
//
// probe.cpp reads that file and turns each chunk into IPA with the real eSpeak
// NG, so nothing about the chunker lives in C++ any more: the C++ is the
// phonemiser and nothing else.
//
// IT WRITES A FILE IN UTF-8 RATHER THAN PRINTING, because a JVM's stdout
// encoding is the platform's: on a JDK 17 box with a plain locale this printed
// every Devanagari character as "?" and the IPA it fed the phonemiser would have
// been a text no case is about. A file written with an explicit charset cannot
// do that.
//
// The prepared text is NOT computed here. PiperText.prepare is Kotlin on
// android.icu, which exists on a device and not on a JVM, so cases.tsv's third
// column carries what it produces and the emulator test PiperTextTest.kt asserts
// the same value. This harness phonemises that text; it does not run those rules.
//
// The hints string is empty because the harness sets no language hints, exactly
// as the C++ harness did before it (its hint state was never filled in, so only
// the "*" keyword row applied). A hint set here would change what a run of digits
// is read as, and that is a different measurement.
import com.sachinbaria.easyvoice.MixChunker
import com.sachinbaria.easyvoice.ReadingModes
import java.io.File

fun main(args: Array<String>) {
    if (args.size != 3) {
        System.err.println("usage: Driver <cases.tsv> <raw|prepared> <out file>")
        kotlin.system.exitProcess(2)
    }
    val path = args[0]
    val wantPrepared = when (args[1]) {
        "raw" -> false
        "prepared" -> true
        else -> { System.err.println("usage: Driver <cases.tsv> <raw|prepared> <out file>"); kotlin.system.exitProcess(2) }
    }
    val file = File(path)
    if (!file.isFile) {
        // THE SUBJECT'S INPUT IS MISSING AND THAT IS A FAILURE, NOT AN EMPTY RUN:
        // a driver that wrote nothing here would leave check.py to report every
        // expectation missing, which reads as a page of faults instead of one.
        System.err.println("Driver: no cases file at $path")
        kotlin.system.exitProcess(2)
    }

    val modes = ReadingModes(
        numberMode = 0, numberSpecific = "N",
        punctuationMode = 0, punctuationSpecific = "P",
        emojiMode = 0, emojiSpecific = "E",
        punctuationInFlow = true, smartNumber = true, smartNumberGroupSize = 1,
    )

    val out = StringBuilder()
    var cases = 0
    var chunks = 0
    for (line in file.readLines()) {
        if (line.isEmpty() || line[0] == '#') continue
        val parts = line.split('\t')
        if (parts.size < 2) continue
        val id = parts[0]
        val raw = parts[1]
        val prepared = if (parts.size >= 3) parts[2] else ""
        val text = if (!wantPrepared || prepared.isEmpty()) raw else prepared
        cases++
        out.append("CASE\t" + id + "\t" + raw + "\n")
        if (text != raw) out.append("TEXT\t" + text + "\n")
        // buildMixChunks was handed a one-sentence vector, so the sentences list
        // holds the whole text: the same call the C++ harness made.
        for (chunk in MixChunker.build(listOf(text), "eng", "hin", modes, "eng", 1, "", false)) {
            out.append("CHUNK\t" + chunk.lang + "\t" + chunk.text + "\n")
            chunks++
        }
    }
    if (cases == 0) {
        System.err.println("Driver: $path holds no cases")
        kotlin.system.exitProcess(2)
    }
    File(args[2]).writeText(out.toString(), Charsets.UTF_8)
    System.err.println("Driver: $cases cases, $chunks chunks")
}
