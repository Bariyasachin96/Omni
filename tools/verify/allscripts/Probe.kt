package com.sachinbaria.easyvoice

import java.io.File

// EVERY UNICODE SCRIPT THROUGH THE PORTED DETECTOR, IN EVERY MODE.
//
// This is the Kotlin half of what tools/verify/allscripts/main.cpp used to do through
// the C++ core's JNI entry points, and it asks the SAME questions of the SAME functions:
// the port's own entry points in app/src/main/java/com/sachinbaria/easyvoice/PortDirect.kt,
// under the owner's set {hi, en, gu} and again with the script's own language enabled:
//
//   mix/multilingual  PortDirect.records        -> each record's detected span triples
//   auto/google       PortDirect.windowed       -> the window answer, else the fold and
//                                                   the spans clsCLD2.f weighs (longest wins)
//   dual              PortDirect.records(dual)  -> the chunk type (1 Latin, 2 not)
//
// The line it prints is byte for byte the shape main.cpp printed, because Check.kt - the
// reference half - reads it and was not changed to suit a new producer:
//
//   script <TAB> code <TAB> mix=... <TAB> auto=... <TAB> dual=... <TAB> | +own: mix=... <TAB> auto=...
//
// THE CORE IS NOT IN THIS PROCESS. The detector it reaches is the app's own
// Cld2Bridge, loaded from the library run.sh builds out of app/src/main/cpp/bridge
// (-Dev.cld2), so the port answers against real CLD2 and nothing else.
//
//   probe <scripts.tsv> <script-lang.tsv>   one line per script
fun main(args: Array<String>) {
    if (args.size != 2) {
        System.err.println("usage: probe <scripts.tsv> <script-lang.tsv>")
        kotlin.system.exitProcess(2)
    }
    // THE DETECTOR IS A HARD REQUIREMENT, CHECKED BEFORE THE FIRST SCRIPT. A port whose
    // library did not load would answer nothing, and "nothing" must not be a verdict.
    if (!Cld2Bridge.ensureLoaded()) {
        System.err.println(
            "CANNOT SEE: the CLD2 bridge did not load (run.sh passes -Dev.cld2), so the port cannot answer")
        kotlin.system.exitProcess(1)
    }

    val owner = listOf("hi", "en", "gu") to listOf("hin", "eng", "guj")   // iso2 for the hints, iso3 for the sets

    // script -> (code, iso3) of the script's own language, from langs.py.
    val own = LinkedHashMap<String, Pair<String, String>>()
    for (line in File(args[1]).readLines()) {
        val f = line.split('\t')
        if (f.isEmpty() || f[0].isEmpty()) continue
        val code = f.getOrElse(1) { "" }
        val iso3 = f.getOrElse(2) { "" }.ifEmpty { code }
        own[f[0]] = code to iso3
    }

    for (line in File(args[0]).readLines()) {
        val tab = line.indexOf('\t')
        if (tab < 0) continue
        val script = line.substring(0, tab)
        val text = line.substring(tab + 1)
        useSet(owner)
        val m1 = mixAnswer(text)
        val a1 = autoAnswer(text)
        val d1 = dualTypes(text)
        var m2 = "-"
        var a2 = "-"
        val mine = own[script]
        if (mine != null && mine.first.isNotEmpty()) {
            useSet((owner.first + mine.first) to (owner.second + mine.second))
            m2 = mixAnswer(text)
            a2 = autoAnswer(text)
        }
        println(
            script + "\t" + (mine?.first ?: "?") + "\tmix=" + m1 + "\tauto=" + a1 + "\tdual=" + d1 +
                "\t| +own: mix=" + m2 + "\tauto=" + a2)
    }
}

// pushLanguageSets' own split, as main.cpp's useSet made it: the detect sets take the
// three-letter codes, the hints the two-letter ones.
private fun useSet(set: Pair<List<String>, List<String>>) {
    EngineSettings.setDetectSets(set.second.toTypedArray(), set.first.toTypedArray())
    EngineSettings.setLanguageHints(set.first.toTypedArray())
}

// ONE READING SETTING, PUBLISHED THE WAY THE SERVICE PUBLISHES IT (EasyVoiceTtsService.tellCoreReading).
// The values are main.cpp's direct(): eng/hin fallbacks, neutral hin of type 2, punctuation in flow,
// no smart numbers, and detection on in mix and off in dual, exactly as the core was asked.
private fun publish(mode: String, detect: Boolean) {
    EngineSettings.setReadingSettings(
        arrayOf("eng", "hin", mode, "eng", "hin", "guj", "hin"),
        intArrayOf(0, 0, 0, 1, 0, 1, 2, 0, if (detect) 1 else 0, 0))
}

// "lang/L" or "lang/N" per span, joined by ','; "" span text means the whole record.
// A record is [n, type, "0", lang, text, fold, lang, L/N, text, ...] (SpanNamer.processDirectRecords),
// so the triples start at field 6 and n is the number of fields that follow.
private fun mixAnswer(text: String): String {
    publish("mix", detect = true)
    val r = PortDirect.records(text)
    val out = StringBuilder()
    var at = 0
    while (at < r.size) {
        val k = r[at].toIntOrNull() ?: 0
        if (k >= 5) {
            var s = 6
            while (s + 2 <= k) {
                if (out.isNotEmpty()) out.append(',')
                out.append(r[at + s]).append('/').append(if (r[at + s + 1] == "1") "L" else "N")
                s += 3
            }
        } else if (k >= 4) {
            if (out.isNotEmpty()) out.append(',')
            out.append("type").append(r[at + 1]).append(':').append(r[at + 3])
        }
        at += 1 + k
    }
    return if (out.isEmpty()) "-" else out.toString()
}

private fun dualTypes(text: String): String {
    // DUAL IS DELETED FROM THE APP (owner, 2026-12-30, through main). This asks the segmenter for the DUAL mode's
    // records as a parity question about the core's own mode string, not as a mode the app can enter.
    publish("dual", detect = false)
    val r = PortDirect.records(text)
    val out = StringBuilder()
    var at = 0
    while (at < r.size) {
        val k = r[at].toIntOrNull() ?: 0
        if (k >= 1) out.append(r[at + 1])
        at += 1 + k
    }
    return out.toString()
}

// detectWindowOrSpans's answer, then clsCLD2.f's weighing when the window named nothing:
// total UTF-16 length per lang|latin, the biggest wins (ties: first seen).
private fun autoAnswer(text: String): String {
    val r = PortDirect.windowed(text, "eng", "hin", false, false)
    if (r.isEmpty()) return "\\N"
    val head = r[0].substringBefore('\u0001')
    if (r.size < 5) return head
    val fold = r[1]
    val total = LinkedHashMap<String, Int>()
    var i = 2
    while (i + 2 < r.size) {
        val key = r[i] + "/" + (if (r[i + 1] == "1") "L" else "N")
        val t = r[i + 2].ifEmpty { fold }
        total[key] = (total[key] ?: 0) + t.length
        i += 3
    }
    var best = ""
    var bestLen = 0
    for ((key, len) in total) if (len > bestLen) { bestLen = len; best = key }
    return head + " -> " + best
}
