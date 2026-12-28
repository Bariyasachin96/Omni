
// ---- hand-written driver; everything above is lifted verbatim ----

// THE PORT FEED, STUBBED AND COUNTED (2026-12-25). The service's language-set pushes began feeding the ported
// setters as well on 2026-12-25 (patch 13): each push now calls
// `feedPortSettings("...") { EngineSettings.setX(...) }` beside the native call. This harness lifts those
// functions verbatim, so both names have to exist here or it stops compiling -- which is what happened on the
// first harness compile after patch 13 landed (run 51762525383: "unresolved reference 'feedPortSettings'" and
// "'EngineSettings'", four call sites).
//
// WHAT IS STUBBED, AND WHY THAT IS THE HONEST SPLIT: this harness's subject is what the detector's sets ARE after
// every kind of edit (coreOk / coreEnabled / coreHints, filled by Svc's own stubs below). EngineSettings' own
// semantics -- the 7-codes-and-10-values check, the hint folding and the 64 cap, the iso map's merge -- are
// measured by tools/verify/setters against the C++ reference, and the port's record array by
// tools/verify/portreplay. Stubbing the port feed here keeps one harness to one subject instead of testing it
// twice and badly.
//
// IT IS COUNTED, NOT SILENT. A lifted function that stopped reaching the port feed would leave this stub at zero
// calls and still pass -- the "green that measured nothing" shape. portFeeds is printed in the verdict, and zero
// fails the run.
var portFeeds = 0
fun feedPortSettings(what: String, block: () -> Unit) { portFeeds++; block() }
// THE PORT IS WHAT THE APP PUBLISHES TO NOW (2026-12-28). Until the four setters left the service, a lifted
// function called the native setter and the port feed side by side, and this harness read the NATIVE stub: the
// sets the app pushed into the core. That call is gone, so the same assertions would watch a variable nothing
// writes any more and report every step as a difference. What the app publishes did not change - it publishes
// the same sets to EngineSettings, which is what the port reads - so these two stubs now record what they are
// given, and the assertions keep their exact meaning: after every kind of edit, the sets the app publishes are
// the right ones. The native setter stubs below still count, so a call that stops happening is still visible.
object EngineSettings {
    fun setLanguageHints(langs: Array<String>?) {
        if (langs != null) { Svc.coreHints = langs.copyOf(); Svc.hintSends++ }
    }
    fun setDetectSets(ok: Array<String>?, enabled: Array<String>?) {
        if (ok == null || enabled == null) return
        Svc.coreOk = ok.toHashSet(); Svc.coreEnabled = enabled.toHashSet(); Svc.sends++
    }
}
object Lists {
    val languages = ArrayList<LangEntry>()
    val listVersion = java.util.concurrent.atomic.AtomicLong()
    fun availableLanguagesFor(pkg: String?, iso3Only: Boolean) = OldLS.availableLanguagesFor(pkg, iso3Only)
    // availableLanguagesFor(null, true) under its name since 2026-11-20 (every caller passed those)
    fun availableLanguages() = OldLS.availableLanguagesFor(null, true)
}
object EngineFinder { var builtInEngine = "com.google.android.tts" }
object EasyVoiceLogger {
    fun shape(text: CharSequence?): String = ""
    const val TAG = "t"
    var on = false
    val lines = ArrayList<String>()
    var lambdasRun = 0
    fun isLoggingEnabled() = on
    fun debug(tag: String, msg: String) { if (on) lines.add(msg) }
    fun debug(tag: String, msg: () -> String) { if (on) { lambdasRun++; lines.add(msg()) } }
    fun error(tag: String, msg: String) {}
    // INFO IS DROPPED LIKE ERROR, AND FOR THE SAME REASON (2026-12-26, run 51967390794). c476dc4 made the
    // disabled setter name its caller -- EasyVoiceLogger.info(TAG, "disabled set on attached ... by " + four
    // frames of Throwable().stackTrace) -- and this stand-in had no info at all, so langstore stopped building:
    // "Check.kt:32:33: error: unresolved reference 'info'". Nothing here asserts on that line and this model has
    // no caller stack to name, so the method takes the message and keeps it out of `lines`: the assertions read
    // the DEBUG lines, and a line landing in `lines` would be read as one of them. What the line itself does is
    // measured on a device, not here.
    fun info(tag: String, msg: String) {}
}
class Voice(val name: String, val locale: java.util.Locale, q: Int, l: Int, n: Boolean, f: Set<String>) {
    companion object { const val QUALITY_HIGH = 400; const val LATENCY_VERY_LOW = 100 }
}
fun localeOf(l: String, c: String = "", v: String = "") = java.util.Locale(l, c, v)
object IsoCodes {
    private val m = mapOf("eng" to "en", "hin" to "hi", "guj" to "gu", "mar" to "mr", "ara" to "ar", "zho" to "zh", "rus" to "ru")
    fun toIso2(t: String?): String? = m[t]
}
fun main() {
    val rnd = java.util.Random(7)
    val isos = listOf("eng", "hin", "guj", "mar", "ara", "zho", "rus", "xyz")
    val engines = listOf("", "disable", "DISABLE", "com.google.android.tts", "com.eloq", "com.voc")
    fun entry(): LangEntry {
        val e = LangEntry("n", isos[rnd.nextInt(isos.size)], 10 + rnd.nextInt(490), 10 + rnd.nextInt(90), 10 + rnd.nextInt(190),
            engines[rnd.nextInt(engines.size)], "l" + rnd.nextInt(5), "v" + rnd.nextInt(5))
        e.disabled = rnd.nextInt(3) == 0
        return e
    }
    var bad = 0; var cases = 0; var removed = 0
    // #4 and #5: the one-walk answers against the old separate walks.
    repeat(20000) {
        val list = ArrayList<LangEntry>(); repeat(rnd.nextInt(12)) { list.add(entry()) }
        NewLS.replaceAll(list)
        for (lang in isos + listOf("")) for (mode in listOf(0, 2, 3, 4, 5)) {
            cases++
            val t = NewLS.voiceTargetFor(lang, mode)
            val o = arrayOf(OldLS.localeFor(lang, mode), OldLS.engineFor(lang, mode), OldLS.variantFor(lang, mode))
            if (!t.contentEquals(o)) { bad++; if (bad < 5) println("DIFF target $lang/$mode: ${t.toList()} vs ${o.toList()}") }
            val p = NewLS.voiceParamsFor(lang)
            val q = intArrayOf(OldLS.speedFor(lang), OldLS.pitchFor(lang), OldLS.volumeFor(lang))
            if (!p.contentEquals(q)) { bad++; if (bad < 5) println("DIFF params $lang") }
            // #5: engineFor answers what the old one did, with logging on and off,
            // and logs its header and its answer as the old one did. (The old
            // walk also logged every language it passed -- the "- " lines; the
            // language index makes no walk, 2026-11-19.)
            for (on in listOf(false, true)) {
                EasyVoiceLogger.on = on
                EasyVoiceLogger.lines.clear(); val oe = OldLS.engineFor(lang, mode); val ol = EasyVoiceLogger.lines.filter { !it.startsWith("- ") }
                EasyVoiceLogger.lines.clear(); val ne = NewLS.engineFor(lang, mode); val nl = ArrayList(EasyVoiceLogger.lines)
                // THE DECISION IS THE CHECK; THE LOG IS A RECORD (2026-12-24). The tree stopped writing these lines
                // (the logging removal), so comparing the two logs counted 900000 cases as differences in which the
                // ANSWERS agreed - "/" against "/", "com.google.android.tts" against "com.google.android.tts". The
                // answer is compared first and still counts when it differs. The log is compared only where BOTH arms
                // write one; where only the old arm does, that is the removal, counted rather than hidden.
                val logRemoved = ol.isNotEmpty() && nl.isEmpty()
                if (oe != ne || (ol.isNotEmpty() && nl.isNotEmpty() && ol != nl)) {
                    bad++; if (bad < 5) println("DIFF engineFor $lang/$mode log=$on: $oe/$ne $ol vs $nl")
                } else if (logRemoved) removed++
            }
            EasyVoiceLogger.on = false
            val a = NewLS.isAvailable(lang); val b = OldLS.availableLanguagesFor(null, true).contains(lang)
            if (a != b) { bad++; if (bad < 5) println("DIFF available $lang") }
        }
        // 2026-10-06: loadPlan is isAvailable(raw), engineFor(raw) and
        // voiceTargetFor(lang) in one walk -- every raw/lang pair, every mode.
        EasyVoiceLogger.on = false
        for (raw in isos + listOf("")) for (lang in isos + listOf("")) for (mode in listOf(0, 2, 3, 4, 5)) {
            cases++
            val plan = NewLS.loadPlan(raw, lang, mode)
            val got = listOf(plan.available.toString(), plan.rawEngine, plan.locale, plan.engine, plan.variant)
            val want = listOf(OldLS.availableLanguagesFor(null, true).contains(raw).toString(), OldLS.engineFor(raw, mode),
                OldLS.localeFor(lang, mode), OldLS.engineFor(lang, mode), OldLS.variantFor(lang, mode))
            if (got != want) { bad++; if (bad < 5) println("DIFF loadPlan $raw/$lang/$mode: $got vs $want") }
        }
        val none: String? = null
        if (NewLS.isAvailable(none) != OldLS.availableLanguagesFor(null, true).contains(none)) bad++
    }
    // #3: after every utterance the core must hold exactly the sets the list
    // gives NOW, whatever changed in between (setters, a new list, a speed
    // change that must NOT cost a rebuild, a push that throws).
    fun truthOk() = Lists.languages.filter { !it.disabled }.map { it.iso3 }.toHashSet()
    fun truthEn() = Lists.languages.filter { !(it.disabled || it.enginePkg.isEmpty() || it.enginePkg.equals("disable", true)) }
        .mapNotNull { IsoCodes.toIso2(it.iso3) }.toHashSet()
    NewLS.replaceAll(ArrayList<LangEntry>().also { l -> repeat(6) { l.add(entry()) } })
    Svc.pushLanguageSets()
    var utterances = 0; var builds = 0; var sameRebuilds = 0; var needlessBumps = 0
    repeat(200000) {
        when (rnd.nextInt(20)) {
            0 -> { val l = ArrayList<LangEntry>(); repeat(rnd.nextInt(10)) { l.add(entry()) }; NewLS.replaceAll(l) }
            1 -> Lists.languages.randomOrNull()?.let { it.disabled = !it.disabled }
            2 -> Lists.languages.randomOrNull()?.let { it.enginePkg = engines[rnd.nextInt(engines.size)] }
            3 -> Lists.languages.randomOrNull()?.let { it.iso3 = isos[rnd.nextInt(isos.size)] }
            4 -> Lists.languages.randomOrNull()?.let { it.speed = 50 }
            5 -> Svc.failNext = true
            7 -> {
                // the same list rebuilt from fresh objects, written the way a
                // rebuild writes them: the version must NOT move.
                val v = Lists.listVersion.get()
                val copy = ArrayList<LangEntry>()
                for (o in Lists.languages) {
                    val e = LangEntry(o.displayName, o.iso3, o.speed + 1, o.volume, o.pitch, "", o.localeTag, o.variant)
                    e.enginePkg = o.enginePkg; e.disabled = o.disabled; e.enginePkgs.addAll(o.enginePkgs)
                    copy.add(e)
                }
                NewLS.replaceAll(copy)
                sameRebuilds++
                if (Lists.listVersion.get() != v) needlessBumps++
            }
            6 -> {
                // s0 always leaves the core holding the hints a fresh push sends,
                // even when an identical array is not sent again.
                Svc.pushLanguageSets()
                if (!(Svc.coreHints?.contentEquals(Svc.enabledIso2.toTypedArray()) ?: false)) {
                    bad++; if (bad < 10) println("DIFF hints after step $it")
                }
            }
        }
        val before = Lists.listVersion.get()
        val sendsBefore = Svc.sends
        try { Svc.pushDetectSetsOnly() } catch (_: Throwable) {}
        utterances++
        if (Svc.sends != sendsBefore || Svc.pushedListVersion != before) builds++
        cases++
        // #8: the cached voice list names exactly what a fresh build names.
        val names = Svc.onGetVoices().map { it.name }
        if (names != OldLS.availableLanguagesFor(null, true)) { bad++; if (bad < 10) println("DIFF voices after step $it") }
        if (Svc.failNext) return@repeat
        if (Svc.pushedListVersion == -1L) return@repeat   // a push threw: retried next utterance
        if (Svc.coreOk != truthOk() || Svc.coreEnabled != truthEn()) { bad++; if (bad < 10) println("DIFF sets after step $it") }
    }
    // THE LANGUAGE INDEX (2026-11-19): every lookup against the walk it replaced
    // (the commit before it), after every kind of edit -- a code, engine or
    // disabled flag written (the version moves), a slider, locale or variant
    // written (it does not), the list replaced by FRESH objects with the same
    // content (it does not move either, and the index must follow the new
    // objects, which the screens then edit), a list replaced outright.
    var idxChecks = 0L; var idxBad = 0
    val tags = listOf("l0", "l1", "l2", "l3", "l4", "lx")
    NewLS.replaceAll(ArrayList<LangEntry>().also { l -> repeat(8) { l.add(entry()) } })
    repeat(100000) { step ->
        when (rnd.nextInt(10)) {
            0 -> { val l = ArrayList<LangEntry>(); repeat(rnd.nextInt(14)) { l.add(entry()) }; NewLS.replaceAll(l) }
            1 -> Lists.languages.randomOrNull()?.let { it.disabled = !it.disabled }
            2 -> Lists.languages.randomOrNull()?.let { it.enginePkg = engines[rnd.nextInt(engines.size)] }
            3 -> Lists.languages.randomOrNull()?.let { it.iso3 = isos[rnd.nextInt(isos.size)] }
            4 -> Lists.languages.randomOrNull()?.let { it.speed = 10 + rnd.nextInt(490); it.pitch = 10 + rnd.nextInt(190); it.volume = 10 + rnd.nextInt(90) }
            5 -> Lists.languages.randomOrNull()?.let { it.localeTag = tags[rnd.nextInt(tags.size)]; it.variant = "v" + rnd.nextInt(5) }
            6, 7 -> {
                val copy = ArrayList<LangEntry>()
                for (o in Lists.languages) {
                    val e = LangEntry(o.displayName, o.iso3, o.speed, o.volume, o.pitch, "", o.localeTag, o.variant)
                    e.enginePkg = o.enginePkg; e.disabled = o.disabled; e.enginePkgs.addAll(o.enginePkgs)
                    copy.add(e)
                }
                NewLS.replaceAll(copy)
                // the screens now edit the NEW objects
                Lists.languages.randomOrNull()?.let { it.variant = "w" + rnd.nextInt(5); it.localeTag = tags[rnd.nextInt(tags.size)]; it.speed = 11 + rnd.nextInt(400) }
            }
        }
        for (mode in listOf(0, 3, 4)) for (lang in isos + listOf("")) {
            idxChecks++
            fun bad(what: String) { idxBad++; if (idxBad < 8) println("DIFF index step $step $what lang=$lang mode=$mode") }
            if (NewLS.indexOf(lang) != PrevLS.indexOf(lang)) bad("indexOf")
            if (NewLS.engineFor(lang, mode) != PrevLS.engineFor(lang, mode)) bad("engineFor")
            if (!NewLS.voiceTargetFor(lang, mode).contentEquals(PrevLS.voiceTargetFor(lang, mode))) bad("voiceTargetFor")
            if (!NewLS.voiceTargetFor(lang, mode).contentEquals(arrayOf(PrevLS.localeFor(lang, mode), PrevLS.engineFor(lang, mode), PrevLS.variantFor(lang, mode)))) bad("voiceTargetFor vs the three walks")
            // The one-at-a-time slider accessors are gone from the tree (2026-12-25, nothing called
            // them); voiceParamsFor on the next line is the comparison that covers the same three
            // values, so the sliders are still checked against PrevLS through it.
            if (!NewLS.voiceParamsFor(lang).contentEquals(PrevLS.voiceParamsFor(lang))) bad("voiceParamsFor")
            if (NewLS.isAvailable(lang) != PrevLS.isAvailable(lang)) bad("isAvailable")
            for (raw in listOf(lang, isos[rnd.nextInt(isos.size)], "")) {
                val a = NewLS.loadPlan(raw, lang, mode); val b = PrevLS.loadPlan(raw, lang, mode)
                if (listOf(a.available.toString(), a.rawEngine, a.locale, a.engine, a.variant) != listOf(b.available.toString(), b.rawEngine, b.locale, b.engine, b.variant)) bad("loadPlan raw=$raw")
            }
        }
        for (pkg in engines) for (tag in tags) { idxChecks++
            if (NewLS.variantForEngineLocale(pkg, tag) != PrevLS.variantForEngineLocale(pkg, tag)) { idxBad++; if (idxBad < 8) println("DIFF index step $step variantForEngineLocale $pkg $tag") } }
        val none: String? = null
        if (NewLS.isAvailable(none) != PrevLS.isAvailable(none)) idxBad++
    }
    println("language index: $idxChecks lookups against the walks they replaced, $idxBad differ")
    if (idxBad != 0) bad++
    // PER-APP VOICE (2026-11-10, second pass): an app's own languages join the
    // detector's sets while the app is in front. After every utterance -- the
    // per-utterance push, then applyAppLanguages with what the app in front
    // reads with its own voices -- the core must hold the main sets PLUS those,
    // and the hints s0 last sent plus theirs; with no app, exactly the main
    // ones. And an utterance with no app, after none had any, sends NOTHING
    // (the switch-off path costs no push).
    fun hintsWanted(extra: Collection<String>): List<String> {
        val out = ArrayList(Svc.mainHints?.toList() ?: emptyList())
        for (iso3 in extra) { val iso2 = IsoCodes.toIso2(iso3) ?: continue; if (!out.contains(iso2)) out.add(iso2) }
        return out
    }
    var appUtterances = 0; var appBad = 0; var offSends = 0
    var active = false
    // 2026-11-20: like the service, an app set equal to the last one is passed
    // as the SAME object (that is how applyAppLanguages knows nothing changed).
    var lastExtra: Set<String> = emptySet(); var unchangedApp = 0
    repeat(200000) { step ->
        when (rnd.nextInt(12)) {
            0 -> { val l = ArrayList<LangEntry>(); repeat(rnd.nextInt(10)) { l.add(entry()) }; NewLS.replaceAll(l) }
            1 -> Lists.languages.randomOrNull()?.let { it.disabled = !it.disabled }
            2 -> Lists.languages.randomOrNull()?.let { it.enginePkg = engines[rnd.nextInt(engines.size)] }
            3 -> Svc.pushLanguageSets()
            4 -> Svc.failNext = true
        }
        // no app (half the time), or an app with 0..3 languages of its own
        val candidate: Set<String> = if (rnd.nextInt(3) == 0) emptySet() else if (rnd.nextInt(3) != 0) lastExtra
            else (0 until rnd.nextInt(4)).map { isos[rnd.nextInt(isos.size)] }.toHashSet()
        val extra = if (candidate == lastExtra) lastExtra else candidate
        if (extra === lastExtra && extra.isNotEmpty()) unchangedApp++
        lastExtra = extra
        val sendsBefore = Svc.sends; val hintsBefore = Svc.hintSends
        try { Svc.pushDetectSetsOnly() } catch (_: Throwable) {}
        val afterMain = Svc.sends
        Svc.applyAppLanguages(extra)
        appUtterances++
        if (extra.isEmpty() && !active && (Svc.sends != afterMain || Svc.hintSends != hintsBefore)) offSends++
        active = extra.isNotEmpty()
        if (Svc.failNext || Svc.pushedListVersion == -1L || Svc.sentDetectOk == null) { active = true; return@repeat }   // a push threw: retried next time
        val wantOk = truthOk().also { it.addAll(extra) }
        val wantEn = truthEn().also { en -> for (iso3 in extra) IsoCodes.toIso2(iso3)?.let { en.add(it) } }
        if (Svc.coreOk != wantOk || Svc.coreEnabled != wantEn) { appBad++; if (appBad < 10) println("DIFF app sets after step $step: extra $extra") }
        if (Svc.coreHints?.toList() != hintsWanted(extra)) { appBad++; if (appBad < 10) println("DIFF app hints after step $step: extra $extra ${Svc.coreHints?.toList()} vs ${hintsWanted(extra)}") }
        if (sendsBefore < 0) appBad++
    }
    println("per-app: $appUtterances utterances, wrong sets/hints $appBad, sends on an app-less utterance after an app-less one $offSends")
    println("per-app: $unchangedApp utterances with the same app languages as the last one; rebuilds skipped ${Svc.appSkips}")
    if (Svc.appSkips == 0) bad++
    if (appBad != 0 || offSends != 0) bad++
    println("hints sent " + Svc.hintSends + " times; identical rebuilds " + sameRebuilds + ", of them bumping the version: " + needlessBumps)
    if (needlessBumps != 0) bad++
    println("$cases cases ($utterances utterances, the sets built on $builds of them): " + if (bad == 0) "IDENTICAL" else "$bad DIFFER")
    // WHAT WAS COMPARED, IN FIGURES, AS THE LAST LINE (2026-12-25). The run ended on the word IDENTICAL or a bare count, so a
    // red run's annotation could not be quoted or held to a figure. cases, utterances, the index lookups and the per-app
    // utterances are coverage - a fall in any of them is this harness walking less than it claims - and the three differ
    // figures are quality, red at any number.
    println("HARNESS VERDICT: " + (if (bad == 0 && portFeeds > 0) "PASS" else "FAIL") + " langstore cases=$cases utterances=$utterances" +
        " differ=$bad idxchecks=$idxChecks idxdiffer=$idxBad apputts=$appUtterances appdiffer=$appBad offsends=$offSends" +
        " portfeeds=$portFeeds calls reached the port feed (the setters are no-ops here; setters measures what they do)")
    // THREE COUNTERS WERE PRINTED AND ONLY ONE OF THEM FAILED THE RUN (2026-12-25). idxBad and appBad are counted and printed
    // on their own lines, and the exit code only ever looked at bad - so a run with 293577 index differences and bad at 0 would
    // have exited 0 and read as a pass. EV_NEG=noinvalidate does exactly that: differ=6 but idxdiffer=293577. All three are 0 on
    // this tree, so requiring all three to be 0 changes nothing today and stops the next difference from going unread.
    // THE PORT FEED IS COVERAGE AND ZERO FAILS (2026-12-25): the count above proves the lifted functions still
    // reach EngineSettings, so the stub cannot hide a service that stopped feeding the port.
    if (portFeeds == 0) println("DIFF the port feed was never called: no lifted function reached EngineSettings")
    kotlin.system.exitProcess(if (bad == 0 && idxBad == 0 && appBad == 0 && portFeeds > 0) 0 else 1)
}
