package com.sachinbaria.easyvoice

// THE DETECT ASSERTION (30 Dec 2026, main's request): in mixed mode, does `detect = false` change
// the SPLIT, or only the labels?
//
// One settings pair, one difference: value index 8 of EngineSettings.setReadingSettings, which is
// ReadingSettings.detect. The four strings below are fixed and are printed back verbatim. Records
// come from PortDirect.records, which is the function the two tellCoreReading call sites in
// EasyVoiceTtsService.kt feed in mixed mode.
//
// A record is a count followed by its fields: type, kind (retired, always "0"), lang, text, then any
// span extras. The script slot main asks about is `type`: 0-2 are the ones the detector labels, 3-5
// carry their own language and must not move.

private val STRINGS = listOf(
    "\u092E\u0948\u0902\u0928\u0947 WhatsApp \u092A\u0930 message \u092D\u0947\u091C \u0926\u093F\u092F\u093E",
    "\u0AB9\u0AC1\u0A82 office \u0A9C\u0ABE\u0A89\u0A82 \u0A9B\u0AC1\u0A82",
    "\u05E9\u05DC\u05D5\u05DD world",
    "hello world")

private class Rec(val type: Int, val lang: String, val text: String, val raw: List<String>)

private val NONLATIN = System.getenv("EV_NONLATIN") ?: "guj"

private fun publish(detect: Boolean) {
    EngineSettings.setDetectSets(arrayOf("hin", "eng", "guj"), arrayOf("hi", "en", "gu"))
    EngineSettings.setLanguageHints(arrayOf("hi", "en", "gu"))
    EngineSettings.setReadingSettings(
        arrayOf("eng", NONLATIN, "mix", "", "", "", "eng"),
        intArrayOf(0, 0, 0, 1, 1, 2, 1, 0, if (detect) 1 else 0, 0))
    EasyVoiceTtsService.modeInt = 0
}

private fun dump(s: String): List<Rec> {
    val flat = PortDirect.records(s)
    val out = ArrayList<Rec>()
    var at = 0
    while (at < flat.size) {
        val n = flat[at].toIntOrNull() ?: break
        if (n < 4 || at + 1 + n > flat.size) break
        val f = flat.copyOfRange(at + 1, at + 1 + n).toList()
        out.add(Rec(f[0].toIntOrNull() ?: -1, f[2], f[3], ArrayList(f)))
        at += 1 + n
    }
    return out
}

private fun show(recs: List<Rec>) {
    println("    " + recs.size + " record(s)")
    for ((i, r) in recs.withIndex()) {
        println("    run " + (i + 1) + ": " + r.type + "|" + r.text + "|" + r.lang + "   raw=" + r.raw)
    }
}

fun main() {
    System.setOut(java.io.PrintStream(java.io.FileOutputStream(java.io.FileDescriptor.out), true, "UTF-8"))
    var failures = 0
    val changes = ArrayList<String>()
    for ((si, s) in STRINGS.withIndex()) {
        println("STRING " + (si + 1) + ": " + s)
        publish(true)
        val on = dump(s)
        println("  detect=true")
        show(on)
        publish(false)
        val off = dump(s)
        println("  detect=false")
        show(off)
        if (on.size != off.size) {
            println("  SPLIT CHANGED: " + on.size + " records with detect on, " + off.size + " with it off")
            failures++
            continue
        }
        for (i in on.indices) {
            if (on[i].text != off[i].text) {
                println("  SPLIT CHANGED at run " + (i + 1) + ": \"" + on[i].text + "\" -> \"" + off[i].text + "\"")
                failures++
            }
            if (on[i].type != off[i].type) {
                println("  SPLIT CHANGED at run " + (i + 1) + ": type " + on[i].type + " -> " + off[i].type)
                failures++
            }
            if (on[i].lang != off[i].lang) {
                if (on[i].type in 0..2) changes.add("string " + (si + 1) + ": run " + (i + 1) + " \"" + on[i].text + "\" " + on[i].lang + " -> " + off[i].lang)
                else { println("  SPLIT CHANGED at run " + (i + 1) + ": a type " + on[i].type + " run carries its own language and it moved " + on[i].lang + " -> " + off[i].lang); failures++ }
            }
        }
        println("  runs identical: " + (failures == 0))
        println()
    }
    println("label-only changes (" + changes.size + "):")
    for (c in changes) println("  " + c)
    println("settings: latin=eng nonLatin=" + NONLATIN + " mode=mix enabled=hi,en,gu")
    println("HARNESS VERDICT: " + (if (failures == 0) "PASS" else "FAIL") + " detectsplit failures=" + failures + " strings=" + STRINGS.size + " labelChanges=" + changes.size)
    if (failures != 0) System.exit(1)
}
