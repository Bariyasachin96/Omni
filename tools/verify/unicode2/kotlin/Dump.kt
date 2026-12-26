package com.sachinbaria.easyvoice

// THE SUBJECT OF THIS HARNESS: our Kotlin's answers, every code point, as TSV on
// stdout, for Check.java -- the REFERENCE -- to compare. See run.sh.
//
// Nothing here knows what the JDK thinks, and Check.java cannot reach these
// tables: it reads this dump as text. That is what keeps the two sides apart, and
// it is the property the harness exists to have. The C++ core used to be the
// subject (dump.cpp sliced the real functions out of tts_engine_core.cpp); the
// core is going, and the thing under test was never the core anyway. These are
// the functions that replaced it, asked the same questions:
//
//   column 2  isJavaWhitespace      Segmenter.isJavaWhitespace        (UnicodeData.javaSpace)
//   column 3  decimalDigitValue     Segmenter.digitValue              (UnicodeData.digit)
//   column 4  isCurrencySymbol      Segmenter.isCurrencySymbol        (UnicodeData.currency)
//   column 5  keywordMatchesAnywhere SegmenterRules.keywordMatchesAnywhere (UnicodeData.noSpaceScript)
//   column 6  scriptOf              UnicodeTables.scriptOf            (SCRIPT_RANGES)
//   column 7  lowerCaseRoot         SegmenterRules.lowerCaseRoot      (UnicodeData.lowerDelta/cased/caseIgnorable)
//
// The script column was already Kotlin before this change (ScriptCheck.kt); it
// lives here now so the whole subject is one program and the verdict is one line.
//
// WHAT IS PRINTED, one row per code point:
//
//   C <hex cp> <ws> <digit> <currency> <nospace> <script id> <lowercase, hex cps>
//
// and one row per string on stdin (strings.txt: Final_Sigma and U+0130 cases):
//
//   S <input, hex cps> <lowercase, hex cps>
//
// plus one header row carrying the Unicode version the tables declare, so the
// reference can refuse a dump that is not the tables it is pinned against:
//
//   V <UnicodeData.VERSION> <UnicodeTables.VERSION>

import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter

private fun hexOf(text: String, out: StringBuilder) {
    var at = 0
    var first = true
    while (at < text.length) {
        val cp = text.codePointAt(at)
        if (!first) out.append(' ')
        out.append(Integer.toHexString(cp).uppercase())
        first = false
        at += Character.charCount(cp)
    }
}

fun main() {
    val out = BufferedWriter(OutputStreamWriter(System.out, "UTF-8"), 1 shl 16)
    val line = StringBuilder(96)
    out.write("V\t${UnicodeData.VERSION}\t${UnicodeTables.VERSION}\n")
    var cp = 0
    while (cp < 0x110000) {
        if (cp in 0xD800..0xDFFF) { cp++; continue }        // no lone surrogate has a character
        val one = String(Character.toChars(cp))
        line.setLength(0)
        line.append("C\t").append(Integer.toHexString(cp).uppercase())
        line.append('\t').append(if (Segmenter.isJavaWhitespace(cp)) 1 else 0)
        line.append('\t').append(Segmenter.digitValue(cp))
        line.append('\t').append(if (Segmenter.isCurrencySymbol(cp)) 1 else 0)
        line.append('\t').append(if (SegmenterRules.keywordMatchesAnywhere(one)) 1 else 0)
        line.append('\t').append(UnicodeTables.scriptOf(cp))
        line.append('\t')
        hexOf(SegmenterRules.lowerCaseRoot(one), line)
        line.append('\n')
        out.write(line.toString())
        cp++
    }
    val reader = BufferedReader(InputStreamReader(System.`in`, "UTF-8"))
    while (true) {
        val text = reader.readLine() ?: break
        line.setLength(0)
        line.append("S\t")
        hexOf(text, line)
        line.append('\t')
        hexOf(SegmenterRules.lowerCaseRoot(text), line)
        line.append('\n')
        out.write(line.toString())
    }
    out.flush()
}
