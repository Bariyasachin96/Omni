package setters

// THE PORT'S STATE, DUMPED IN THE CORE'S OWN FORMAT (2026-12-25).
//
// The same eight calls as cpp/dump.cpp, in the same order, printing the same
// lines, so the two dumps can be compared with diff. The state is read back the
// way the detection path reads it: through EngineSettings' published values, not
// through anything the setters keep aside.
import com.sachinbaria.easyvoice.EngineSettings

private var threw = ""

private fun <T> call(what: () -> T): T? = try {
    threw = ""
    what()
} catch (e: Throwable) {
    threw = e.javaClass.name.replace('.', '/') + "|" + (e.message ?: "")
    null
}

private fun dumpThrow() = println(if (threw.isEmpty()) "throw=none" else "throw=$threw")

private fun dumpReading() {
    val r = EngineSettings.reading
    println("reading.latinFallback=${r.latinFallback}")
    println("reading.nonLatinFallback=${r.nonLatinFallback}")
    println("reading.mode=${r.mode}")
    println("reading.modes.numberSpecific=${r.numberSpecific}")
    println("reading.modes.punctuationSpecific=${r.punctuationSpecific}")
    println("reading.modes.emojiSpecific=${r.emojiSpecific}")
    println("reading.neutralDefault=${r.neutralDefault}")
    println("reading.modes.numberMode=${r.numberMode}")
    println("reading.modes.punctuationMode=${r.punctuationMode}")
    println("reading.modes.emojiMode=${r.emojiMode}")
    println("reading.modes.punctuationInFlow=${if (r.punctuationInFlow) 1 else 0}")
    println("reading.modes.smartNumber=${if (r.smartNumber) 1 else 0}")
    println("reading.modes.smartNumberGroupSize=${r.smartNumberGroupSize}")
    println("reading.neutralType=${r.neutralType}")
    println("reading.disableAdvancedDetection=${if (r.disableAdvancedDetection) 1 else 0}")
    println("reading.detect=${if (r.detect) 1 else 0}")
    println("reading.singleStops=${if (r.singleStops) 1 else 0}")
}

private fun dumpHints() {
    val h = EngineSettings.hints
    println("hints.list=${h.list}")
    println("hints.codes=${h.codes.size}")
    for (i in h.codes.indices) println("hints.code[$i]=${h.codes[i]}")
    for (i in h.hint.indices) {
        println("hints.hint[$i]=${h.hint[i]}")
        println("hints.fallback[$i]=${h.fallback[i]}")
    }
}

private fun dumpIsoMap() {
    val m = EngineSettings.iso2to3
    val keys = m.keys.sorted()
    println("iso.size=${keys.size}")
    for (k in keys) println("iso[$k]=${m[k]}")
}

private fun dumpDetectSets() {
    val ok = EngineSettings.detectOkIso3.sorted()
    val en = EngineSettings.enabledLangs.sorted()
    println("detect.ok=${ok.size}" + ok.joinToString("") { " $it" })
    println("detect.enabled=${en.size}" + en.joinToString("") { " $it" })
}

fun main() {
    println("== 1 valid reading settings")
    call { EngineSettings.setReadingSettings(
        arrayOf("en-IN", "hi-IN", "mix", "num", "punct", "emoji", "neutral"),
        intArrayOf(1, 2, 3, 1, 1, 3, 4, 1, 1, 0)) }
    dumpThrow(); dumpReading()

    println("== 2 six codes instead of seven")
    call { EngineSettings.setReadingSettings(
        arrayOf("en-IN", "hi-IN", "mix", "num", "punct", "emoji"),
        intArrayOf(1, 2, 3, 1, 1, 3, 4, 1, 1, 0)) }
    dumpThrow(); dumpReading()

    println("== 3 hints: case, a long code, an empty one")
    call { EngineSettings.setLanguageHints(arrayOf("HI", "en", "toolongcode", "", "Mr")) }
    dumpThrow(); dumpHints()

    println("== 4 seventy hints")
    call { EngineSettings.setLanguageHints(Array(70) { "c$it" }) }
    dumpThrow(); dumpHints()

    println("== 5 iso map")
    call { EngineSettings.setIsoMap(arrayOf("hi", "en", "mr"), arrayOf("hin", "eng", "mar")) }
    dumpThrow(); dumpIsoMap()

    println("== 6 unequal iso arrays")
    call { EngineSettings.setIsoMap(arrayOf("hi", "en", "mr"), arrayOf("hin", "eng")) }
    dumpThrow(); dumpIsoMap()

    println("== 7 detect sets")
    call { EngineSettings.setDetectSets(arrayOf("hin", "eng"), arrayOf("hi", "en")) }
    dumpThrow(); dumpDetectSets()

    println("== 8 a NULL detect set")
    call { EngineSettings.setDetectSets(null, arrayOf("mr")) }
    dumpThrow(); dumpDetectSets()
}
