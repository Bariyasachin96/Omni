package com.sachinbaria.easyvoice

// THE PORTED DETECTOR, BEHIND ONE SEAM (2026-12-25).
//
// The three calls the service used to make across JNI - processDirect,
// detectWindowOrSpans and nativeFoldAndDetect - now answer in Kotlin, and this
// object is the only place that knows both paths. The argument for each is in
// docs/CODE_NOTES.md, "The ported detector"; what a reader of this file needs is
// the shape:
//
//   records()     processDirect's record array (tts_engine_core.cpp:1694)
//   windowed()    detectWindowOrSpans (2418) and the fold it falls back to
//   foldAndSpans() nativeFoldAndDetect's array (3477)
//
// THE NATIVE CALL COMES IN AS A LAMBDA, NOT AS A NAME. Those three are @JvmStatic
// externals in the service's companion, they are deleted in the commit after this
// one, and a seam that named them would have to be edited twice for one removal.
// The caller passes what it would have called; when the externals go, the
// parameter goes and the fallback with it.
//
// THE FALLBACK IS THE C++ THAT IS STILL LINKED, AND EVERY USE OF IT IS LOGGED.
// A fallback that quietly answers is the shape this port has spent the day
// removing, so each one writes "PORT FALLBACK <what>: <why>" at error and counts
// itself. The build that precedes the removal has to show the port answering with
// zero of those lines; see docs/CODE_NOTES.md for what that run must contain.
internal object PortDirect {

    // How many times a native call answered instead of the port, in this process.
    // Zero is the only acceptable figure before the removal.
    @Volatile
    var fallbacks = 0
        private set

    private val answered = java.util.Collections.synchronizedSet(HashSet<String>())

    // HOW MANY TIMES EACH ENTRY POINT HAS BEEN CALLED, logged at debug on EVERY call
    // (2026-12-25). The INFO line below is once per process, so a log whose window opens
    // after the first call would not contain it at all - the proving build's first log
    // was read that way, and "the line is missing" and "the line is before the file"
    // looked the same. The per-call line cannot be missed by a later window.
    private val calls = java.util.concurrent.ConcurrentHashMap<String, Int>()

    // processDirect's records, mix and multilingual: the chunks built from the
    // text under the reading settings the setters last published, then the record
    // array. The dual path is the same function with isDual, and writes no extras.
    fun records(text: String, native: (String) -> Array<String>): Array<String> =
        guard("processDirect", { native(text) }) {
            val r = EngineSettings.reading
            // THE CORE WRITES NO RECORD FOR ANY OTHER MODE (tts_engine_core.cpp:1713-1722): it
            // answers an empty array unless the mode is "mix" or "dual". Only those two reach
            // here today, and parity that rests on "no caller does that" is what broke six
            // harnesses this morning.
            if (r.mode != "mix" && r.mode != "dual") emptyArray() else run {
                val dual = r.mode == "dual"
            val chunks = MixChunker.build(
                listOf(text), r.latinFallback, r.nonLatinFallback,
                ReadingModes(r.numberMode, r.numberSpecific, r.punctuationMode, r.punctuationSpecific,
                    r.emojiMode, r.emojiSpecific, r.punctuationInFlow, r.smartNumber, r.smartNumberGroupSize),
                r.neutralDefault, r.neutralType, EngineSettings.hints.list, isDual = dual)
            SpanNamer.processDirectRecords(chunks, r.singleStops, EngineSettings.hints, Detectors.cld2,
                detect = !dual && r.detect).toTypedArray()
            }
        }

    // detectWindowOrSpans: the windowed answer alone when it has one, else the
    // windowed answer followed by the fold and spans the aggregate weighs up -
    // element 0 is the answer, element 1 the folded text, the triples follow.
    fun windowed(text: String, latinFallback: String, nonLatinFallback: String, disableAdvanced: Boolean,
                 singleStops: Boolean, native: () -> Array<String>): Array<String> =
        guard("detectWindowOrSpans", native) {
            val lang = WindowedDetector.detectWindowed(text, text.length, latinFallback, nonLatinFallback,
                disableAdvanced, EngineSettings.detectOkIso3, EngineSettings.enabledLangs, ::iso3OfCode, Detectors.cld2)
            if (lang.isNotEmpty() && !lang.equals("UNKNOWN", ignoreCase = true)) arrayOf(lang)
            else {
                val flat = foldAndSpansFlat(text, singleStops)
                val out = ArrayList<String>(flat.size + 1)
                out.add(lang)
                out.addAll(flat)
                out.toTypedArray()
            }
        }

    // nativeFoldAndDetect: the folded text, then the span triples.
    fun foldAndSpans(text: String, singleStops: Boolean, native: () -> Array<String>): Array<String> =
        guard("nativeFoldAndDetect", native) { foldAndSpansFlat(text, singleStops).toTypedArray() }

    private fun foldAndSpansFlat(text: String, singleStops: Boolean): List<String> =
        SpanNamer.foldAndSpansFlat(text, singleStops, alreadyFolded = false, forRecord = false,
            hints = EngineSettings.hints, detector = Detectors.cld2)

    private fun guard(what: String, native: () -> Array<String>, port: () -> Array<String>): Array<String> {
        if (!Cld2Bridge.ensureLoaded()) {
            fallBack(what, "CLD2 is not loaded, so neither path can detect")
            return native()
        }
        return try {
            val n = calls.merge(what, 1, Int::plus) ?: 1
            // THE MODE IS IN THE LINE (2026-12-25). The per-call line said the entry point and
            // the count but not which reading mode drove it, so a log with three calls in it
            // could not say that mixed mode reached records and auto reached the windowed one -
            // it could only be inferred from the order the test happens to speak in. With the mode
            // in the line, the app's own log attributes each PORT call to a read.
            EasyVoiceLogger.debug(EasyVoiceLogger.TAG) {
                "PORT $what call " + n + " in mode " + EasyVoiceTtsService.modeInt +
                    " (fallbacks so far: " + fallbacks + ")"
            }
            val out = port()
            if (answered.add(what)) EasyVoiceLogger.info(EasyVoiceLogger.TAG,
                "PORT $what answered, the ported detector is in use (fallbacks so far: $fallbacks)")
            out
        } catch (ex: Throwable) {
            fallBack(what, ex.toString())
            native()
        }
    }

    private fun fallBack(what: String, why: String) {
        fallbacks++
        EasyVoiceLogger.error(EasyVoiceLogger.TAG, "PORT FALLBACK $what: " + why + " (fallbacks so far: " + fallbacks + ")")
    }
}
