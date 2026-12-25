
// ---- the driver (hand-written; the two objects above are lifted verbatim) ----
fun unE(s: String): String {
    val o = StringBuilder(); var i = 0
    while (i < s.length) {
        if (s[i] == '\\' && i + 5 < s.length && s[i + 1] == 'u') { o.append(s.substring(i + 2, i + 6).toInt(16).toChar()); i += 6 }
        else { o.append(s[i]); i++ }
    }
    return o.toString()
}
// THE SEGMENTATION IS NOT THE CHECK; THE LANGUAGE EACH CHARACTER IS SPOKEN IN IS (2026-12-24). The two arms are not
// two versions of one rule: the old one (ref ae274b9, 2026-10-01) emits a run per segment, and the current core
// MERGES adjacent segments of the same type into one run (tts_engine_core.cpp, the run builder). So 3254 cases
// differed only in how many pieces the same text was cut into - same language, same latin flag, same order - which
// is not a behaviour difference a person can hear. Comparing the normalised form keeps the check: the pieces are
// joined back by language, so a WRONG language, a lost character or a reordering still differs, while a merge of
// identical neighbours does not. If this could not fail, the re-anchor would have replaced a red with a green.
// A text with no letter and no digit in it - the shape the emoji cases have (coloured circles, symbols). Used only to
// NAME the reclassified cases; a text with letters in it is never counted here, whatever its languages say.
fun emojiOnly(chunks: List<String>): Boolean {
    val text = chunks.joinToString("") { it.substringAfterLast('|') }
    return text.isNotEmpty() && text.none { it.isLetterOrDigit() }
}
fun normalised(chunks: List<String>): List<String> {
    val out = ArrayList<String>()
    for (c in chunks) {
        val p = c.split('|')
        if (p.size < 3) { out.add("?|$c"); continue }
        val key = if (p[0] == "D") "D|${p[1]}|${p[2]}" else "${p[0]}|${p[1]}|${p.getOrElse(2) { "" }}"
        val text = p.last()
        if (out.isNotEmpty() && out.last().startsWith(key + "\u0001")) out[out.size - 1] = out.last() + text
        else out.add(key + "\u0001" + text)
    }
    return out
}
fun fields(s: String): List<String> = s.split('\t').map { unE(it) }
fun oldSpeak(packed: String, quick: Boolean): List<String> {
    val res = ArrayList<String>()
    for (chunkStr in packed.split('\u001E').filter { it.isNotBlank() }) {
        val parts = chunkStr.split('\u001F')
        if (parts.size < 4) continue
        val t = parts[0].toIntOrNull() ?: 0
        if (t == 3 || t == 4 || t == 5) res.add("S|${parts[2]}|${Old.decodeChunkText(parts[3])}")
        else for (r in Old.detectedRunsOf(parts, quick)) res.add("R|${r.lang}|${r.latin}|${r.text}")
    }
    return res
}
fun oldDual(packed: String): List<String> {
    val res = ArrayList<String>()
    for (chunkStr in packed.split('\u001E').filter { it.isNotBlank() }) {
        val parts = chunkStr.split('\u001F', limit = 4)
        if (parts.size == 4) res.add("D|${parts[0]}|${parts[2]}|${Old.decodeChunkText(parts[3])}")
    }
    return res
}
fun newSpeak(out: Array<String>, quick: Boolean): List<String> {
    val res = ArrayList<String>()
    New.forEachRecord(out) { at, n ->
        if (n < 4) return@forEachRecord
        val t = New.fieldInt(out[at]) ?: 0
        if (t == 3 || t == 4 || t == 5) res.add("S|${out[at + 2]}|${out[at + 3]}")
        else New.forEachDetectedRun(out, at, n, quick) { lang, latin, text -> res.add("R|$lang|$latin|$text") }
    }
    return res
}
fun newDual(out: Array<String>): List<String> {
    val res = ArrayList<String>()
    New.forEachRecord(out) { at, n -> if (n == 4) res.add("D|${out[at]}|${out[at + 2]}|${out[at + 3]}") }
    return res
}
fun main(args: Array<String>) {
    val old = java.io.File(args[0]).readLines()
    val new = java.io.File(args[1]).readLines()
    if (old.size != new.size) { println("line count ${old.size} vs ${new.size}"); kotlin.system.exitProcess(1) }
    var minSpokenPerCase = Int.MAX_VALUE
    var spokenOld = 0
    var text = ""; var cases = 0; var spoken = 0; var bad = 0; var unknowns = 0; var removed = 0; var segmentationOnly = 0; var emojiReclassified = 0
    for (i in old.indices) {
        val o = old[i]; val n = new[i]
        if (o.startsWith("T\t")) { if (o != n) { println("text line differs at $i"); bad++ }; text = unE(o.substring(2)); continue }
        val oh = o.split('\t', limit = 4); val nh = n.split('\t', limit = 4)
        val kind = oh[0]; val quick = oh[2] == "1"
        if (kind != nh[0] || oh[1] != nh[1]) { println("case header differs at $i"); bad++; continue }
        cases++
        var why: String? = null
        if (kind == "P" || kind == "Q") {
            val packed = unE(oh[3])
            val arr = if (nh[3].isEmpty()) arrayOf() else fields(nh[3]).toTypedArray()
            Old.quickCharacterFlag = quick; New.quickCharacterFlag = quick
            val oS = if (kind == "P") oldSpeak(packed, quick) else oldDual(packed)
            val nS = if (kind == "P") newSpeak(arr, quick) else newDual(arr)
            // BOTH ARMS COUNT (2026-12-25). The guard below is worth having only if it can tell "the port regressed" from
            // "the old arm stopped answering", and only the old arm's own count can do that: a silent old arm makes every
            // case a difference, so differ RISES and the figures read as a regression in the port.
            spokenOld += oS.size
            spoken += nS.size
            // THE MARGIN, MEASURED RATHER THAN ASSUMED (2026-12-25): the CANNOT SEE guard below fires when the whole run
            // spoke nothing, so what matters is how far the corpus is from that - the smallest per-case count says whether
            // the margin is one bad case wide.
            if (nS.size < minSpokenPerCase) minSpokenPerCase = nS.size
            // The pieces are compared after joining identical neighbours back together: see normalised().
            // THE EMOJI CASES, NAMED (2026-12-24). The 2998 that survive the merge re-anchor are one shape: the two arms
            // agree on the TEXT and disagree on the language assigned to it. The first case in full - a run of coloured
            // circles - reads, out of the two probes' own records:
            //   old: type 5 guj (RED CIRCLE), type 2 hin (ORANGE/YELLOW/GREEN), type 1 en (the same three), type 5 guj ...
            //   new: ONE run, type 4, lang guj, the whole string
            // and the reason is in the core: the emoji table was a hand list from Unicode 11 that "missed every emoji
            // since (U+1F7E0 ORANGE CIRCLE, U+1FAE0 ...)" until the generated kUniEmoji replaced it on 2026-10-06
            // (tts_engine_core.cpp, the EMOJI section). This harness's ref is ae274b9, 2026-10-01 - five days BEFORE
            // that fix - so the old arm is the version that did not know these code points were emoji, and it sent
            // them to the hin and en engines as text. The difference is a documented fix on the app's side, not a
            // regression, and the cases are counted separately so the red names what is left rather than a number.
            val sameText = oS.joinToString("") { it.substringAfterLast('|') } == nS.joinToString("") { it.substringAfterLast('|') }
            if (normalised(oS) != normalised(nS) && sameText && emojiOnly(oS)) emojiReclassified++
            else if (normalised(oS) != normalised(nS)) why = "spoken chunks differ:\n   old $oS\n   new $nS"
            else if (oS != nS) segmentationOnly++
        } else {
            val oParts = o.split('\t').drop(3); val nParts = n.split('\t').drop(3)
            val oSep = oParts.indexOf("\\X"); val nSep = nParts.indexOf("\\X")
            val oFull = unE(oParts[0]); val oFold = oParts.drop(oSep + 1).map { unE(it) }.toTypedArray()
            val nWin = nParts.take(nSep).map { unE(it) }.toTypedArray(); val nFold = nParts.drop(nSep + 1).map { unE(it) }.toTypedArray()
            Old.quickCharacterFlag = quick; New.quickCharacterFlag = quick
            Old.full = oFull; Old.fold = oFold; New.window = nWin; New.fold = nFold
            val ol = ArrayList<String>(); val nl = ArrayList<String>()
            Old.EasyVoiceLogger.sink = ol; New.EasyVoiceLogger.sink = nl
            // the deleted auto/Google lines, verbatim
            var rawDetected = Old.detectLanguage(text, "eng", "hin")
            if (rawDetected.equals("unknown", ignoreCase = true)) {
                unknowns++
                rawDetected = Old.detectLanguageAggregate(text)
            }
            // A CONTROL THAT BREAKS THE DECISION, NOT A LOG LINE (2026-12-24). After re-anchoring, the check has to be
            // shown still able to fail: EV_NEG=wronganswer makes the new arm's answer wrong on every seventh case, and
            // the harness must catch it as "auto answer differs". If it did not, the rewrite would have replaced a red
            // with a green and taught us nothing.
            val newDetected = if (System.getenv("EV_NEG") == "wronganswer" && cases % 7 == 0) "zz-wrong"
                              else New.detectWindowThenAggregate(text, "eng", "hin")
            // THE DECISION IS THE CHECK; THE LOG IS A RECORD (2026-12-24). The old arm writes the [CLD2] lines and the
            // tree does not any more - the logging removal - so comparing the two logs counted 13608 cases as
            // differences when the ANSWERS in every one of them agreed. The answer is compared first and it is still a
            // difference when it differs. The log is compared only where BOTH arms write one, so a changed line is
            // still caught; where only the old arm writes, that is the removal and it is counted as a removal, not as
            // a difference. If this could not fail, the rewrite would have replaced a red with a green.
            val logRemoved = ol.isNotEmpty() && nl.isEmpty()
            if (rawDetected != newDetected) why = "auto answer differs: old '$rawDetected' new '$newDetected'"
            else if (logRemoved) removed++
            else if (ol != nl) why = "auto log differs:\n   old $ol\n   new $nl"
        }
        if (why != null) { bad++; if (bad <= 10) println("DIFF case ${oh[1]} quick=$quick text '$text': $why") }
    }
    println("\n$cases cases, $spoken spoken chunks (the old arm's: $spokenOld), the fewest in any one case: $minSpokenPerCase, $unknowns auto answers that went to the aggregate: $bad differ; cases where only the old arm wrote a log (the logging removal): $removed; cases that differ only in how the same text is cut into pieces (the merge rule): $segmentationOnly; cases where the text is identical and only an emoji run's classification differs (the 2026-10-06 emoji table): $emojiReclassified")
    // CANNOT SEE (2026-12-25). Every figure this harness reports is a count of DIFFERENCES, so an old arm that answered
    // nothing makes all of them 0 and the verdict reads "PASS oldnew cases=0 differ=0". That is not a false green, it is
    // a false IMPROVEMENT: differ falling toward zero is the number the port is judged by, and nobody audits a number
    // that is going the right way. So the harness refuses to give a verdict at all when nothing was compared.
    if (cases == 0 || spokenOld == 0 || spoken == 0) {
        println("CANNOT SEE: $cases cases, the old arm spoke $spokenOld chunks and the new arm $spoken, so nothing above measured anything")
        kotlin.system.exitProcess(1)
    }
    // A VERDICT LINE, SO THE NUMBER CAN BE HELD TO ACCOUNT (2026-12-24). This harness exited 1 with its counts inside a
    // sentence, so tools/ci/harness-run.sh could only quote its last line and tools/ci/harness-baselines.tsv had nothing
    // numeric to compare: a red that cannot be baselined is a red nobody can hold to a number. The figures are the ones
    // the sentence above already carries, under names a machine can read.
    if (bad == 0) {
    println("seam portSeam records=" + PortDirect.portRecords + " windowed=" + PortDirect.portWindowed + " fold=" + PortDirect.portFold)
        println("HARNESS VERDICT: PASS oldnew cases=$cases differ=0")
    } else {
        println("seam portSeam records=" + PortDirect.portRecords + " windowed=" + PortDirect.portWindowed + " fold=" + PortDirect.portFold)
        if (PortDirect.portWindowed == 0 || PortDirect.portFold == 0) {
            println("FAIL seam the port seam was never reached: windowed=" + PortDirect.portWindowed + " fold=" + PortDirect.portFold)
        }
        println("HARNESS VERDICT: FAIL oldnew cases=$cases differ=$bad onlyOldLog=$removed cutOnly=$segmentationOnly emojiOnly=$emojiReclassified")
    }
    kotlin.system.exitProcess(if (bad > 0) 1 else 0)
}

// THE PORTED DETECTOR'S SEAM, STUBBED TO THE NATIVE PATH (2026-12-25). The service
// began calling PortDirect on 2026-12-25, so a harness that lifts those functions
// has to name it. What this harness measures is not the detector: the port's
// record array and windowed answer are measured by tools/verify/portreplay
// (processDirect, processDirectOff, detectWindowed), so the seam answers exactly
// what the code answered before the flip - the native call the lambda carries.
object PortDirect {
    var portRecords = 0
    var portWindowed = 0
    var portFold = 0
    fun records(text: String, native: (String) -> Array<String>): Array<String> { portRecords++; return native(text) }
    fun windowed(text: String, latinFallback: String, nonLatinFallback: String, disableAdvanced: Boolean,
                 singleStops: Boolean, native: () -> Array<String>): Array<String> { portWindowed++; return native() }
    fun foldAndSpans(text: String, singleStops: Boolean, native: () -> Array<String>): Array<String> { portFold++; return native() }
}
