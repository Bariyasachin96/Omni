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
// THERE IS NO NATIVE PATH BEHIND THIS SEAM ANY MORE (2026-12-25). The three
// @JvmStatic externals the service used to call - processDirect,
// detectWindowOrSpans, nativeFoldAndDetect - are gone from its companion, and so
// are the five lambdas that carried them. The seam stays because it is the one
// place that names an entry point and the one place that logs which one answered.
//
// THE C++ BODIES ARE STILL COMPILED, AND THAT IS DELIBERATE, NOT LEFTOVER. Harnesses
// in tools/verify still link those three JNI symbols by name - devanagari, latency and
// replay among them - and deleting the bodies retires every one of those, so the
// deletion is its own change with its own decision rather than a line in this one.
// Five have left already (2026-12-26): allscripts and autottslog ask PortDirect now,
// and corebytes, oldnew and readers were retired with the C++ they measured. Nothing
// in the app calls the bodies: the .so still exports them and no Kotlin names them.
internal object PortDirect {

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
    fun records(text: String): Array<String> = measured("processDirect") {
            val r = EngineSettings.reading
            // THE CORE WRITES NO RECORD FOR ANY OTHER MODE (tts_engine_core.cpp:1713-1722): it
            // answers an empty array unless the mode is "mix" or "dual". Only those two reach
            // here today, and parity that rests on "no caller does that" is what broke six
            // harnesses this morning.
            if (r.mode != "mix" && r.mode != "dual") emptyArray() else run {
                val dual = r.mode == "dual"
            // THE TEXT IS THE BYTES THE CORE READ (2026-12-26). processDirect took a String and
            // encoded it with javaUtf8Bytes before cutting a single chunk, so an unpaired
            // surrogate was already '?' by the time the chunker saw it
            // (tts_engine_core.cpp:1558, 1671). The port took the String straight to the chunker
            // and made the surrogate a non-Latin run of its own; see JavaUtf8 and
            // tools/verify/oldnewreplay/DECISIONS.md F1.
            val chunks = MixChunker.build(
                listOf(JavaUtf8.text(text)), r.latinFallback, r.nonLatinFallback,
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
                 singleStops: Boolean): Array<String> =
        measured("detectWindowOrSpans") {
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
    fun foldAndSpans(text: String, singleStops: Boolean): Array<String> =
        measured("nativeFoldAndDetect") { foldAndSpansFlat(text, singleStops).toTypedArray() }

    private fun foldAndSpansFlat(text: String, singleStops: Boolean): List<String> =
        SpanNamer.foldAndSpansFlat(text, singleStops, alreadyFolded = false, forRecord = false,
            hints = EngineSettings.hints, detector = Detectors.cld2)

    // WHAT REPLACED guard() (2026-12-25): the availability check, the per-call line, the
    // once-per-process line - and no catch. A throw from the port now reaches the caller
    // exactly as a throw from the native call used to, because there is no second path to
    // hand it to; a catch that answered something else was the fallback wearing a try.
    private fun <T> measured(what: String, port: () -> T): T {
        if (!Cld2Bridge.ensureLoaded()) {
            EasyVoiceLogger.error(EasyVoiceLogger.TAG,
                "PORT UNAVAILABLE $what: the detector's library did not load, so nothing can answer")
            throw IllegalStateException("CLD2 is not loaded, so $what cannot answer")
        }
        val n = calls.merge(what, 1, Int::plus) ?: 1
        // THE MODE IS IN THE LINE (2026-12-25). The per-call line said the entry point and
        // the count but not which reading mode drove it, so a log with three calls in it
        // could not say that mixed mode reached records and auto reached the windowed one -
        // it could only be inferred from the order the test happens to speak in. With the mode
        // in the line, the app's own log attributes each PORT call to a read.
        EasyVoiceLogger.debug(EasyVoiceLogger.TAG) {
            "PORT $what call " + n + " in mode " + EasyVoiceTtsService.modeInt
        }
        val out = port()
        if (answered.add(what)) EasyVoiceLogger.info(EasyVoiceLogger.TAG,
            "PORT $what answered, the ported detector is in use")
        return out
    }
}
