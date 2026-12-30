// Invert TTS (owner, 2026-11-12): may a failure move the language's setting
// to the engine that took over? The class body below the fakes is lifted
// verbatim from EasyVoiceTtsService.kt by gen.py -- the functions that classify
// a failure and decide, and the exact lines at their call sites.
import java.util.Locale

object EasyVoiceLogger {
    fun shape(text: CharSequence?): String = ""
    const val TAG = "t"
    val lines = ArrayList<String>()
    inline fun debug(tag: String, msg: () -> String) { }
    fun error(tag: String, msg: String) { lines.add(msg) }
}
class Voice(val locale: Locale, val features: MutableSet<String>?)
class TextToSpeech(val engine: String) {
    object Engine { const val KEY_FEATURE_NOT_INSTALLED = "notInstalled" }
    companion object {
        const val LANG_MISSING_DATA = -1; const val LANG_NOT_SUPPORTED = -2; const val LANG_AVAILABLE = 0
        const val ERROR_NOT_INSTALLED_YET = -9; const val ERROR_SYNTHESIS = -3
    }
    var boundTo: String = engine
    // what getVoices() answers: null = no connection (AOSP runAction's errorResult)
    // EVERY READ IS COUNTED (2026-12-24), so "one read per load" is a number this harness can fail on rather than a
    // claim. TWO CONSUMERS IN ONE LOAD, not one: a single consumer cannot tell a cached helper from an uncached one,
    // so a counter with one reader would pass over nothing. The control line below moves the count on purpose.
    private var voicesValue: MutableSet<Voice>? = mutableSetOf()
    var voicesReads = 0
    var voices: MutableSet<Voice>?
        get() { voicesReads++; return voicesValue }
        set(v) { voicesValue = v }
    fun isLanguageAvailable(l: Locale): Int = LANG_NOT_SUPPORTED
}
object EngineFinder {

    // THE WEDGED ENGINE'S MARK (2026-12-24): the service's wedged branch calls this, and these harnesses lift
    // that branch, so the fake has to have what the app has. A stub that lacks a member the lifted code names is
    // a compile break that says nothing about what the harness measures.
    data class Unavailable(val reason: String, val boundTo: String?)
    const val WHY_SYSTEM = "system"
    const val WHY_BOUND = "bound"
    const val WHY_WEDGED = "wedged"
    val unavailable = HashMap<String, Unavailable>()
    fun markUnavailable(pkg: String, why: Unavailable) { unavailable[pkg] = why }
    // 1 = a TTS service the package manager resolves, 0 = not (uninstalled),
    // -1 = the package manager could not be asked
    val installed = HashMap<String, Int>()
    fun isTtsEngine(ctx: Any, pkg: String, whenUnknown: Boolean = false): Boolean {
        if (pkg.isEmpty()) return false
        return when (installed[pkg] ?: 1) { 1 -> true; 0 -> false; else -> whenUnknown }
    }
    fun boundEngineOf(c: TextToSpeech?, expected: String): String = c?.boundTo ?: expected
}
object LangStore {
    val config = HashMap<String, String>()
    fun engineFor(lang: String, modeInt: Int): String = if (modeInt == 3) "builtin.tts" else config[lang] ?: ""
}
class AppVoice(val iso3: String, var enginePkg: String, var backup: Boolean = true, var localeTag: String = "hi_IN") {
    var variant = "*Default"
    fun configured(): Boolean = enginePkg.isNotEmpty() && !enginePkg.equals("disable", true) && localeTag.isNotEmpty()
}
class AppSetup(val pkg: String, val langs: List<AppVoice> = emptyList()) {
    fun voiceFor(iso3: String): AppVoice? { for (v in langs) if (v.iso3 == iso3) return v; return null }
}

// THE APP'S COMPANION CONSTANT, restated: the harness lifts functions, not the companion object.
const val FAILED_BUILDS_MAX = 3
const val A = "com.google.android.tts"
const val B = "com.vocalizer.tts"
const val C = "com.other.tts"
const val SELF = "com.sachinbaria.easyvoice"

class Svc {
    //NOT-MODELLED: onEngineProcessGone -- a recorder standing in for the utterance hand-over: it proves the call
    // happened, never that the state changed. clientIsDead's decision is what this harness measures.
    val processGone = ArrayList<String>()
    fun onEngineProcessGone(pkg: String) { processGone.add(pkg) }
    val FAIL_AWAY = 0
    val FAIL_LOAD = 1
    val FAIL_SPEAK = 2
    var modeInt = 4
    val enginePool = ArrayList<EngineWrapper>()
    @Volatile var speakingPkgField: String? = null
    // THE SPEAKING ENGINE'S STATE, AS THE APP DECLARES IT (2026-12-24). EasyVoiceTtsService now keeps
    // speakingPkgField, and parks a failed load's recovery (recoverAfterSentence) or its teardown
    // (stuckAfterSentence) until endSynthesis when the engine it belongs to is the one speaking. This harness
    // never speaks, so speakingPkgField stays null here and neither deferral can park: the fields exist because
    // the lifted decision code names them, and a name the stand-in lacks is a compile break that says nothing
    // about what this harness measures. tools/check/standins.py holds the rule for the whole tree.
    var stuckAfterSentence: EngineWrapper? = null
    var recoverAfterSentence: String? = null

    // WHAT THE RELEASE TOUCHES (2026-12-24): the service we started, the component we resolved, the binding we
    // hold, and the call that stops a started service. The release is lifted whole into this harness, so these
    // are the only fakes it needs - and `stops` is how a scenario sees that it fired.
    val engineServicesStarted = HashSet<String>()
    val engineComponents = HashMap<String, String>()
    val engineServiceBinders = HashMap<String, Any>()
    val stops = ArrayList<String>()
    fun unbindEngineKeepAlive(pkg: String) { engineServiceBinders.remove(pkg) }
    fun stopService(pkg: String) { stops.add(pkg) }
    var walkList = ArrayList<String>()
    var initializingIndex = 0
    var voiceLoadFailed = false
    var voiceLoadLasting = false
    var backupOn = true
    // what the backup search would find, in order (findBackupEngine's job,
    // proven elsewhere: speakpipe, restore)
    val available = ArrayList<String>()
    val restores = ArrayList<String>()
    // WHICH SITE RESTORED (2026-12-30): the reason, not just the package. Without it a clause cannot tell the
    // deferred release from a refusal, and an assertion that cannot tell two restores apart cannot fail for either.
    val restoreWhys = ArrayList<String>()
    val moves = ArrayList<String>()
    val appMoves = ArrayList<String>()
    val appStandIns = HashMap<String, Pair<String, String>>()
    val appStandInCache = HashMap<String, Pair<String, String>>()
    // what onSynthesizeTextImpl holds for one utterance
    val appVoiceMemo = HashMap<String, AppVoice?>()
    var searches = 0
    inner class EngineWrapper(pkgName: String) {
        val pkg: String = normPkg(pkgName)
        val rawPkg: String = pkgName
        var tts: TextToSpeech? = null
        var state = 2
        var restoring = false
        // coldWaits (2026-12-23): the app's EngineWrapper counts how many times a client has been believed COLD
        // rather than stale, and the lifted decision code reads it. The stand-in carries it for the same reason
        // it carries restoring: a lift that names a field this class does not have is a compile break that says
        // nothing about what the harness measures.
        var coldWaits = 0
        // THE VOICES-SEEN MARK (2026-12-23, CI health): the app's languageLoaded and setLanguageFailed now
        // buy a restore through buyRestore, which reads it. This is the last hand-written EngineWrapper in
        // the tree; restore's was lifted onto the app's real class today for exactly this reason, and this
        // one should follow it. The budget fields it also carried are deleted: the owner had the budget
        // removed from the app at 21:35, so a fake that keeps one describes a tree that no longer exists.
        // voicesOf CACHES THE READ PER LOAD (2026-12-24): the lifted helper reads these two, so the hand-written
        // wrapper carries them. Without them the lift is an unresolved reference, which is how this harness went red
        // on 4cad28d1.
        var loadVoices: MutableSet<Voice>? = null
        var loadVoicesRead = false
        @Volatile var voicesSeen: Boolean = false
        // `newClientAfterRelease` AND `answered` ARE GONE FROM THIS FAKE (2026-12-27), with the app's fields: the
        // lifted refusal that read them was deleted, and the app records the engine's answer where it happens
        // instead of on the wrapper. Nothing lifted reads either name now.
        // THE FAILED EPISODE (2026-12-24): the app's fields, in the fake, because the lifted release reads them.
        // FAILED_BUILDS_MAX is the app's companion constant, restated below.
        @Volatile var failedBuilds: Int = 0
        @Volatile var releaseWanted: Boolean = false
        @Volatile var wedged: Boolean = false
        var processGone = false
        var refusedLocale: String? = null
        var refusedLasting = false
        var refusedIso3: String? = null
        var refusedWhy: String? = null
        fun stop() {}
        fun shutdown() {}
        fun forgetClientState() { refusedLocale = null; refusedLasting = false; refusedIso3 = null; refusedWhy = null }
        //LOADSUCCEEDED//
    }
    fun backupFor(lang: String) = backupOn && lang.isNotEmpty()
    // the real search loads only on an engine that is live now (state 2)
    fun findBackupEngine(lang: String, tried: HashSet<String>): Pair<String, Locale>? {
        searches++
        for (a in available) {
            if (tried.contains(normPkg(a))) continue
            val w = wrapperFor(a)
            if (w != null && w.state != 2) continue
            return Pair(a, Locale(lang))
        }
        return null
    }
    // a new utterance: its own memo and stand-ins (the cache is the service's)
    fun newUtterance() { appVoiceMemo.clear(); appStandIns.clear() }
    fun setUpAlternative(lang: String, pkg: String, loc: Locale) { LangStore.config[lang] = pkg; moves.add("$lang->$pkg") }
    fun restoreEngine(pkg: String, why: String) { restores.add(pkg); restoreWhys.add(pkg + " | " + why) }
    fun setUpAppAlternative(appPkg: String, voice: AppVoice, pkg: String, loc: String) { voice.enginePkg = pkg; appMoves.add(voice.iso3 + "->" + pkg) }
    //LIFTED//
}

var failures = 0
fun expect(name: String, ok: Boolean, detail: String = "") {
    if (ok) println("  ok   $name") else { failures++; println("  FAIL $name $detail") }
}
fun fresh(): Svc {
    LangStore.config.clear(); EngineFinder.installed.clear(); EasyVoiceLogger.lines.clear()
    val s = Svc()
    LangStore.config["hin"] = A
    s.available.add(B); s.available.add(C)
    return s
}
fun Svc.wrap(raw: String, state: Int = 2, live: Boolean = true, voices: MutableSet<Voice>? = mutableSetOf()): Svc.EngineWrapper {
    val w = EngineWrapper(raw); w.state = state
    if (live) { w.tts = TextToSpeech(raw).also { it.voices = voices } }
    enginePool.add(w); return w
}
fun v(lang: String, country: String = "", notInstalled: Boolean = false): Voice =
    Voice(Locale(lang, country), if (notInstalled) mutableSetOf("notInstalled") else mutableSetOf())
val HIN = Locale("hi", "IN")
// the load failed with the engine away ("TTS is not ready"): loadVoice's branch
fun Svc.notReady() { voiceLoadFailed = false; voiceLoadLasting = false; voiceLoadFailed = true }
// the load's setLanguage failed with `result`
fun Svc.refused(w: Svc.EngineWrapper, result: Int?, keepFlags: Boolean = false) {
    // A NEW LOAD, A NEW ANSWER (2026-12-24): the app clears the per-load voice cache at the start of EVERY load
    // (loadVoice, loadVoiceImpl, setLanguage - lines 746, 1650 and 2015 of the service). This harness models the
    // load itself, so it clears it here: without that, the second refusal in S30 read the list the FIRST refusal
    // had cached and reported "lasting" for a language the engine had since gained - a failure about the harness's
    // model, not about the app.
    w.loadVoicesRead = false; w.loadVoices = null
    w.tts?.voicesReads = 0   // the count is per load too
    if (!keepFlags) { voiceLoadFailed = false; voiceLoadLasting = false }
    setLanguageFailed(w, HIN, result)
}
fun Svc.stays() = LangStore.config["hin"] == A && moves.isEmpty()
fun Svc.movedTo(p: String) = LangStore.config["hin"] == p

fun main() {
    println("Named scenarios (Hindi set up on $A, $B and $C can speak it):")
    run {   // S1: an update froze the engine: process gone, no client
        val s = fresh(); val w = s.wrap(A, state = -1, live = false); w.processGone = true
        s.notReady(); s.loadSite("hin", A)
        expect("S1 update: spoken on another engine, the setting stays", s.stays())
    }
    run {   // S2: a cold start after the update: up, no voices yet
        val s = fresh(); val w = s.wrap(A, voices = mutableSetOf())
        s.refused(w, -2); s.loadSite("hin", A)
        expect("S2 engine up with no voices yet (warming up): stays", s.stays())
        s.refused(w, -2); s.loadSite("hin", A)
        expect("S3 the same refusal again: still stays", s.stays())
    }
    run {   // S4: it lists voices and none for Hindi
        val s = fresh(); val w = s.wrap(A, voices = mutableSetOf(v("en", "US")))
        s.refused(w, -2); s.loadSite("hin", A)
        expect("S4 engine lists voices, none for Hindi: moves", s.movedTo(B))
    }
    run {   // S4b: the same lasting refusal, first in Google mode, then again
        val s = fresh(); val w = s.wrap(A, voices = mutableSetOf(v("en", "US")))
        s.modeInt = 3; s.refused(w, -2); s.loadSite("hin", A)
        val first = s.stays()
        s.modeInt = 4; s.refused(w, -2); s.loadSite("hin", A)
        expect("S4b the lasting refusal repeated (after Google mode): moves", first && s.movedTo(B))
    }
    run {   // S5: only a voice that is not installed
        val s = fresh(); val w = s.wrap(A, voices = mutableSetOf(v("hi", "IN", notInstalled = true), v("en", "US")))
        s.refused(w, -2); s.loadSite("hin", A)
        expect("S5 only a not-installed Hindi voice: moves", s.movedTo(B))
    }
    run {   // S6: it has a Hindi voice and refused for now
        val s = fresh(); val w = s.wrap(A, voices = mutableSetOf(v("hi", "IN"), v("en", "US")))
        s.refused(w, -2); s.loadSite("hin", A)
        expect("S6 has a Hindi voice, refused for now: stays", s.stays())
    }
    run {   // S7: no data
        val s = fresh(); val w = s.wrap(A, voices = mutableSetOf(v("en", "US")))
        s.refused(w, -1); s.loadSite("hin", A)
        expect("S7 setLanguage -1 (no voice data): moves", s.movedTo(B))
    }
    run {   // S8: the client does not answer
        val s = fresh(); val w = s.wrap(A, voices = null)
        s.refused(w, -2); s.loadSite("hin", A)
        expect("S8 client does not answer: restore asked, stays", s.stays() && s.restores == listOf(normPkgOf(A)) && w.state == -1)
    }
    run {   // S9: the client was re-bound to another engine, and the app CANNOT TELL (2026-12-30)
        // EngineFinder.boundEngineOrNull answers null on purpose: the platform offers no public way to say which engine
        // a client is bound to, and the private field that answered it went on the owner's instruction, 2026-12-24. So
        // the app never asks, and a client re-bound elsewhere behaves exactly like one of our own. THIS CASE IS THE
        // GUARD ON THAT: the same refusal is run twice, once with the client bound elsewhere and once bound to us, and
        // the two answers must be identical. If they ever differ the app has started seeing the re-bind, and this case
        // goes back to asserting a restore - the state it was in until 09e37ca5 deleted the code it described.
        val s = fresh(); val w = s.wrap(A, voices = mutableSetOf(v("hi", "IN"))); w.tts!!.boundTo = SELF
        s.refused(w, -2); s.loadSite("hin", A)
        val t = fresh(); val u = t.wrap(A, voices = mutableSetOf(v("hi", "IN")))
        t.refused(u, -2); t.loadSite("hin", A)
        expect("S9 a client re-bound elsewhere cannot be detected: same answer as our own client, no restore asked",
            s.stays() && s.restores.isEmpty() && t.stays() && t.restores.isEmpty())
    }
    run {   // S10: uninstalled
        val s = fresh(); s.wrap(A, state = -1, live = false); EngineFinder.installed[A] = 0
        s.notReady(); s.loadSite("hin", A)
        expect("S10 engine uninstalled: moves", s.movedTo(B))
    }
    run {   // S11: the package manager could not be asked
        val s = fresh(); s.wrap(A, state = -1, live = false); EngineFinder.installed[A] = -1
        s.notReady(); s.loadSite("hin", A)
        expect("S11 package manager unknown: stays", s.stays())
    }
    run {   // S12: the startup walk has not reached the engine (uninstalled even)
        val s = fresh(); s.walkList.add(A); s.initializingIndex = 0; s.wrap(A, state = 0, live = false)
        EngineFinder.installed[A] = 0
        s.notReady(); s.loadSite("hin", A)
        expect("S12 startup walk pending: stays", s.stays())
    }
    run {   // S13: a stand-in fails on speak
        val s = fresh(); s.wrap(A, state = -1, live = false).processGone = true; s.wrap(B)
        s.speakSite("hin", hashSetOf(normPkgOf(B)), B, s.FAIL_SPEAK, "B failed")
        expect("S13 the stand-in fails: the language keeps its own engine", s.stays())
    }
    run {   // S14: its own engine, up and answering, fails the chunk
        val s = fresh(); s.wrap(A)
        s.speakSite("hin", hashSetOf(normPkgOf(A)), A, s.FAIL_SPEAK, "A failed")
        expect("S14 own engine up, fails the chunk: moves", s.movedTo(B))
    }
    run {   // S15: its process died while speaking
        val s = fresh(); s.wrap(A, state = -1, live = false).processGone = true
        s.speakSite("hin", hashSetOf(normPkgOf(A)), A, s.FAIL_AWAY, "A died")
        expect("S15 own engine died while speaking: stays", s.stays())
        EngineFinder.installed[A] = 0
        s.speakSite("hin", hashSetOf(normPkgOf(A)), A, s.FAIL_AWAY, "A died")
        expect("S15b died because it was uninstalled: moves", s.movedTo(B))
    }
    run {   // S16: onError codes
        val s = fresh(); s.wrap(A)
        expect("S16 onError -9 (voice data not installed yet) is AWAY, -3 is SPEAK",
            s.errorKind(TextToSpeech.ERROR_NOT_INSTALLED_YET) == s.FAIL_AWAY && s.errorKind(TextToSpeech.ERROR_SYNTHESIS) == s.FAIL_SPEAK)
        s.speakSite("hin", hashSetOf(normPkgOf(A)), A, s.errorKind(TextToSpeech.ERROR_NOT_INSTALLED_YET), "A -9")
        expect("S16b onError -9 on its own engine: stays", s.stays())
    }
    run {   // S17: Google mode
        val s = fresh(); s.modeInt = 3; val w = s.wrap(A, voices = mutableSetOf(v("en", "US")))
        s.refused(w, -2); s.loadSite("hin", A)
        expect("S17 Google mode: never moves", s.stays())
    }
    run {   // S18-S21: an app's voice
        val s = fresh(); s.wrap(A); val app = AppSetup("com.whatsapp")
        val vo = AppVoice("hin", A)
        s.appRetrySite(app, vo, Pair(B, Locale("hin")), A, s.FAIL_SPEAK)
        expect("S18 app: its own engine up fails the chunk: the app's voice moves", s.appMoves == listOf("hin->$B") && s.appStandInCache.isEmpty())
        val s2 = fresh(); s2.wrap(A, state = -1, live = false).processGone = true; s2.wrap(B)
        val vo2 = AppVoice("hin", A)
        s2.appRetrySite(app, vo2, Pair(C, Locale("hin")), B, s2.FAIL_SPEAK)
        expect("S19 app: the stand-in fails: the app's voice keeps its engine, the next stand-in is kept",
            s2.appMoves.isEmpty() && vo2.enginePkg == A && s2.appStandInCache["com.whatsapp|hin"] == Pair(C, "hin"))
        val s3 = fresh(); s3.wrap(A, state = -1, live = false).processGone = true
        val vo3 = AppVoice("hin", A)
        s3.appRetrySite(app, vo3, Pair(B, Locale("hin")), A, s3.FAIL_AWAY)
        expect("S20 app: its engine died: the app's voice stays", s3.appMoves.isEmpty())
        // S21-S26 go through the lifted appVoiceForLang, one utterance at a time
        val s4 = fresh(); val wa = s4.wrap(A, state = -1, live = false); wa.processGone = true; val wb = s4.wrap(B)
        val hv = AppVoice("hin", A); val setup = AppSetup("com.whatsapp", listOf(hv))
        s4.newUtterance(); val r1 = s4.appVoiceAt(setup, "hin")
        expect("S21 app, its engine away: another engine stands in, the app's voice keeps its own",
            r1 === hv && hv.enginePkg == A && s4.appStandIns["hin"] == Pair(B, "hin") && s4.appMoves.isEmpty())
        val searchesAfterFirst = s4.searches
        s4.newUtterance(); s4.appVoiceAt(setup, "hin")
        expect("S22 the next utterance reuses the stand-in without searching again",
            s4.searches == searchesAfterFirst && s4.appStandIns["hin"] == Pair(B, "hin"))
        wb.state = -1
        s4.newUtterance(); s4.appVoiceAt(setup, "hin")
        expect("S23 the stand-in itself goes away: searched again, another one stands in",
            s4.searches == searchesAfterFirst + 1 && s4.appStandIns["hin"] == Pair(C, "hin"))
        wa.state = 2; wa.processGone = false; wa.tts = TextToSpeech(A)
        s4.newUtterance(); val r4 = s4.appVoiceAt(setup, "hin")
        expect("S24 its own engine is back: the app's own voice again, the stand-in forgotten",
            r4 === hv && s4.appStandIns.isEmpty() && s4.appStandInCache.isEmpty())
        val s5 = fresh(); s5.wrap(A, state = -1, live = false); EngineFinder.installed[A] = 0
        val hv5 = AppVoice("hin", A); s5.newUtterance(); s5.appVoiceAt(AppSetup("com.whatsapp", listOf(hv5)), "hin")
        expect("S25 app, its engine uninstalled: the app's voice moves", hv5.enginePkg == B && s5.appStandInCache.isEmpty())
        val s6 = fresh(); s6.wrap(A, state = -1, live = false)
        val hv6 = AppVoice("hin", A, backup = false); s6.newUtterance()
        expect("S26 app, switch off: no voice of its own now (the main voice reads it)",
            s6.appVoiceAt(AppSetup("com.whatsapp", listOf(hv6)), "hin") == null && s6.searches == 0)
    }

    // S27-S30 (2026-11-21): a refusal is the engine's answer only until it loads
    // that language. Hindi refused for good (voices listed, none for Hindi); the
    // engine then gets its Hindi voice and loads it -- the next failure asks the
    // engine again instead of reusing "for good".
    run {
        val s = fresh(); s.backupOn = false
        val w = s.wrap(A, voices = mutableSetOf(v("en", "US")))
        s.refused(w, -2)
        expect("S27 refused with no Hindi voice: lasting, remembered", s.voiceLoadLasting && w.refusedLocale == HIN.toString())
        w.tts!!.voices = mutableSetOf(v("hi", "IN"))
        w.loadSucceeded(Locale("gu", "IN"))
        expect("S28 another language loading leaves the refusal", w.refusedLocale == HIN.toString() && w.refusedLasting)
        w.loadSucceeded(Locale("hin", "IND"))
        expect("S29 Hindi loading, in another spelling, ends it", w.refusedLocale == null && !w.refusedLasting && w.refusedIso3 == null)
        s.refused(w, -2)
        expect("S30 the next refusal asks the engine: it has a Hindi voice now, not lasting", !s.voiceLoadLasting && !w.refusedLasting)
    }

    // S31-S32 (2026-12-24, rewritten the same day): THE RELEASE, after the keep-alive was deleted. It used to drop
    // three things - its client, the engine service we started, and our binding - and these scenarios asserted all
    // three, plus that the same binder instance was let go of again rather than trusted. The last two are gone with
    // the keep-alive: nothing of ours is started or bound, so the platform destroys the engine's service when our
    // last client unbinds, and the binder identity the old guard tested no longer exists. What is left to prove: an
    // empty voice list lets go of the CLIENT and counts it, and WHICH SITE restored it is asserted by name (the clause
    // came back on 2026-12-30, after the retirement note below was proved half wrong: the rebuild 0178 added does live
    // at a call site, but the reason it was invisible here was that this harness's stand-in dropped the reason, and the
    // deferred sweep was not lifted at all - both are fixed, so the site can now be named and can now fail); one rebuild is permitted
    // after a release and a second ask is refused; a second release re-opens that question; a list that could not be
    // read is not evidence; and three failed clients make a WEDGED engine.
    run {   // S31: the first empty list releases the client
        val s = fresh(); val w = s.wrap(A, voices = mutableSetOf())
        s.refused(w, -2)
        expect("S31 an empty voice list lets go of the client", w.tts == null && w.state == -1,
            "tts=${w.tts} state=${w.state}")
        expect("S31 and counts it as a failed build", w.failedBuilds == 1, "failed=${w.failedBuilds}")
        // THE REFUSAL SITE, NAMED (2026-12-30): the app's own line inside the lifted setLanguageFailed block. It fails
        // if that line goes, and it cannot be satisfied by the deferred release, whose reason is a different sentence.
        expect("S31 the refused language is why the engine was restored",
            s.restoreWhys.any { it.endsWith("rebuilt after a refused language") }, "whys=${s.restoreWhys}")
        // THE CLAUSE IS BACK, AND IT IS PROVABLE NOW (2026-12-30). The retirement note that stood here was right that the
        // rebuild lives at call sites this harness did not lift, and wrong about the fix: two things were missing and both
        // are in this patch. (1) The stand-in dropped the reason - `restoreEngine(pkg, why)` recorded only the package - so
        // no assertion here could tell the deferred release from a refusal, however many restores it saw. It keeps the
        // reason now (restoreWhys). (2) The deferred sweep in endSynthesis was not lifted at all; gen.py lifts it as a
        // REGION, the way speakpipe does, so S31r below runs the app's own lines.
        // TWO SITES, TWO CLAUSES, TWO BREAKS, proved on 2026-12-30: removing the deferred rebuild fails only S31r, and
        // removing the refused-language rebuild fails only the refusal clause. Neither can stand in for the other.
    }
    run {   // S31r: THE DEFERRED RELEASE, the site the retirement note said this harness could not see
        val s = fresh(); val w = s.wrap(A, voices = mutableSetOf())
        w.tts = TextToSpeech(A)
        w.releaseWanted = true
        s.deferredReleaseSweep()
        expect("S31r the sentence end releases and rebuilds the engine it was holding",
            w.tts == null && s.restoreWhys.any { it == w.pkg + " | rebuilt as its sentence ended" },
            "tts=${w.tts} whys=${s.restoreWhys}")
    }
    // S31b AND S31c RETIRED WITH THE GUARD (2026-12-27, out loud). What they covered: that the rebuild after a
    // release was permitted on a cold engine and refused once the engine had ANSWERED, and that a second release
    // re-opened that question. All of it described a guard that could not answer: its marker, `releasedInstance`,
    // was written nowhere, so `releasedEngineRefusesRebuild` returned false on every call and these three
    // expectations were passing over a decision the app never made. What replaces them: S31 and S31d below, which
    // drive the RELEASE itself (the client let go, counted, and the restore that follows), and S32, which is what
    // happens when three of those have piled up. What bounds the hazard the guard was written for is the count,
    // not the guard: FAILED_BUILDS_MAX, the wedged mark, and the language moving.
    run {   // S31d: a list that could not be read is not evidence, so nothing is released
        val s = fresh(); val w = s.wrap(A, voices = null)
        s.refused(w, -2)
        // A list that could not be read is a CLIENT that did not answer, not an engine with no voices: it is
        // refreshed, and it does not count towards the failed builds that make an engine wedged.
        expect("S31d a list that could not be read refreshes the client, and is not a failed build",
            w.failedBuilds == 0 && w.state == -1 && s.restores.isNotEmpty(),
            "failed=${w.failedBuilds} state=${w.state} restores=${s.restores}")
    }
    // S31e: ONE READ PER LOAD, in the shape the app actually has. setLanguageFailed is reached once per CHUNK of an
    // utterance ("ASKED ONCE, NOT ON EVERY CHUNK", 2026-09-23): two chunks of one load must read the engine's voice
    // list once between them. Control: EV_NEG=tworeads (gen.py) removes voicesOf's cache, under which this line
    // must fail with reads=2 - a green here is only worth having if it can go red.
    run {
        val s = fresh(); s.backupOn = false
        val w = s.wrap(A, voices = mutableSetOf(v("en", "US")))
        w.tts!!.voicesReads = 0
        s.setLanguageFailed(w, HIN, -2)   // chunk 1
        s.setLanguageFailed(w, HIN, -2)   // chunk 2 of the same load
        val reads = w.tts!!.voicesReads
        expect("S31e two chunks of one load read the engine's voice list once", reads == 1, "reads=$reads")
        // AND THE COUNT SEES A READ, or the line above is a green that measures nothing.
        w.tts!!.voices
        expect("S31e control: a further read in the same load is counted", w.tts!!.voicesReads == 2, "reads=${w.tts!!.voicesReads}")
    }

    run {   // S32 (TalkBack's MAX_TTS_FAILURES): three clients that cannot answer is a WEDGED ENGINE
        val s = fresh(); val w = s.wrap(A, voices = mutableSetOf())
        repeat(3) {
            s.refused(w, -2)
            w.tts = TextToSpeech(A); w.tts!!.voices = mutableSetOf(); w.state = 2
        }
        expect("S32 three failed clients wedge the engine", w.wedged && w.failedBuilds == 3,
            "failed=${w.failedBuilds} wedged=${w.wedged}")
        // A WEDGED ENGINE IS A COLD ONE (owner, 2026-12-24: "being left open must not mean never restored"), so
        // the rebuild is asked for rather than never. The assertion that used to sit here asked the guard whether
        // it would refuse; the guard is gone (2026-12-27), and what is left to assert is the thing that replaced
        // it: the count stopped at three and the engine is marked, which the two checks around this one do.
        // THE REPORT MOVED FROM THE LOG TO THE ENGINE'S ROW (2026-12-24). This asserted the log line "the engine
        // itself is wedged"; the logging is gone, and the report now happens where a user hears it - the engine is
        // marked unavailable with its own reason, and VoiceRows turns that mark into the sentence. The assertion is
        // on the mark the app writes, not on the text it used to write.
        expect("S32 the wedged engine is marked unavailable, with its own reason",
            EngineFinder.unavailable[A]?.reason == EngineFinder.WHY_WEDGED, "mark=${EngineFinder.unavailable[A]}")
    }
    // ---- every combination, against the rule written out independently ----
    var cases = 0; var wrong = 0; var movedCount = 0
    val voiceSets: List<MutableSet<Voice>?> = listOf(null, mutableSetOf(), mutableSetOf(v("en", "US")),
        mutableSetOf(v("hi", "IN")), mutableSetOf(v("hi", "IN", notInstalled = true)), mutableSetOf(v("hi", "IN", notInstalled = true), v("hi", "IN")))
    for (kind in 0..3)                       // 0 load not ready, 1 load refused, 2 speak, 3 away
    for (present in listOf(true, false))
    for (state in listOf(0, 1, 2, -1))
    for (restoring in listOf(false, true))
    for (gone in listOf(false, true))
    for (live in listOf(true, false))
    for (inst in listOf(1, 0, -1))
    for (result in listOf(-1, -2))
    for (vs in voiceSets.indices)
    // `bound` is "the client is bound elsewhere". The app CANNOT SEE IT any more (EngineFinder: the platform offers no
    // public way, the private field went on the owner's instruction 2026-12-24), so this axis must change NOTHING. It is
    // kept so the case count stays comparable with yesterday's run, and because the two answers being equal is what
    // says the app still cannot see it. The rule below therefore carries no `bound` term: if one is put back while the
    // app still cannot see it, every case on this axis disagrees with the app and the run goes red - which is what
    // should happen to anyone who assumes bound-elsewhere is a state the app can see.
    for (bound in listOf(true, false))
    for (cfgSame in listOf(true, false))
    for (walk in listOf(false, true))
    for (mode in listOf(4, 3))
    for (backup in listOf(true, false)) {
        if (kind != 1 && (result != -1 || vs != 0 || !bound)) continue   // those only shape a refusal
        // setLanguage is only ever made on a ready (2) wrapper's client; with no
        // client its answer is null
        if (kind == 1 && (!present || state != 2)) continue
        if (!present && (state != 2 || restoring || gone || !live)) continue
        cases++
        val s = fresh(); s.modeInt = mode; s.backupOn = backup
        if (!backup) s.available.clear()
        if (!cfgSame) LangStore.config["hin"] = C
        EngineFinder.installed[A] = inst
        if (walk) { s.walkList.add(A); s.initializingIndex = 0 }
        var w: Svc.EngineWrapper? = null
        if (present) {
            w = s.wrap(A, state = state, live = live, voices = voiceSets[vs]?.toMutableSet())
            // `gone` was the keep-alive's processGone, and the app no longer has that field (2026-12-24): the axis is
            // kept so the case count is comparable with yesterday's run, and it changes nothing.
            w.restoring = restoring
            if (!bound) w.tts?.boundTo = SELF
        }
        val before = LangStore.config["hin"]
        when (kind) {
            0 -> { s.notReady(); s.loadSite("hin", A) }
            1 -> { s.refused(w!!, if (live) result else null); s.loadSite("hin", A) }
            2 -> s.speakSite("hin", hashSetOf(normPkgOf(A)), A, s.FAIL_SPEAK, "speak")
            else -> s.speakSite("hin", hashSetOf(normPkgOf(A)), A, s.FAIL_AWAY, "away")
        }
        val moved = LangStore.config["hin"] != before
        // THE RULE, written out on its own:
        val pending = walk && (w == null || state == 0)
        val goneForGood = inst == 0
        val refusalLasting = when {
            kind != 1 || w == null -> false
            live && result == -1 -> true
            live && voiceSets[vs] != null -> {
                val set = voiceSets[vs]!!
                set.isNotEmpty() && set.none { it.locale.isO3Language == "hin" && !(it.features?.contains("notInstalled") ?: false) }
            }
            else -> false
        }
        val upNow = w != null && w.state == 2 && !w.restoring && w.tts != null
        val lasting = goneForGood || (kind == 1 && refusalLasting) || (kind == 2 && upNow)
        val expected = backup && mode != 3 && !pending && cfgSame && lasting
        if (moved) movedCount++
        if (moved != expected) {
            wrong++
            if (wrong <= 5) println("  WRONG kind=$kind present=$present state=$state restoring=$restoring gone=$gone live=$live inst=$inst result=$result vs=$vs bound=$bound cfg=$cfgSame walk=$walk mode=$mode backup=$backup moved=$moved expected=$expected")
        }
    }
    println("Every combination: $cases cases, $movedCount moved the setting, $wrong against the rule")
    if (wrong > 0) failures++
    println("seam portSeam records=" + PortDirect.portRecords + " windowed=" + PortDirect.portWindowed + " fold=" + PortDirect.portFold)
    println(if (failures == 0) "ALL PASS" else "FAILED ($failures)")
    if (failures > 0) kotlin.system.exitProcess(1)
}
fun normPkgOf(p: String) = p.replace("-", "").replace("_", "")

// The inbuilt Piper voices (2026-11-25): the service's checks for its engine
// name, with no voice on the phone.
object PiperVoices {
    const val ENGINE = "com.sachinbaria.easyvoice.piper"
    fun installed(ctx: Any?): List<Any> = emptyList()
}
// STAND-IN, NOT THE APP'S FILE (2026-12-30): the real InAppVoices.kt is NOT executed by this harness. This object is
// what this harness's lifted code calls, and it is here so that code compiles. A stand-in carrying the real file's
// name is how a reader comes to believe the real file is covered - there were six of these on 2026-12-29 and eight on
// 2026-12-30, and nothing said so - so tools/ci/standins.sh now fails any harness that declares one without this line.
object InAppVoices {
    fun isInApp(pkg: String?): Boolean = pkg == PiperVoices.ENGINE
    fun hasVoices(ctx: Any?, pkg: String): Boolean = when (pkg) {
        PiperVoices.ENGINE -> PiperVoices.installed(ctx).isNotEmpty()
        else -> false
    }
}

// THE PORTED DETECTOR'S SEAM, WITH NO NATIVE PATH UNDER IT (2026-12-25). The service
// stopped naming the three externals, so the seam takes no lambda: this stub answers with
// the same recorded answer the probe produced, which is what the lambda used to hand back.
// The counters are still printed, so a harness still says whether the seam was reached.
object PortDirect {
    var portRecords = 0
    var portWindowed = 0
    var portFold = 0
    var windowAnswer: Array<String> = arrayOf("")
    var foldAnswer: Array<String> = arrayOf("")
    fun records(text: String): Array<String> { portRecords++; return arrayOf() }
    fun windowed(text: String, latinFallback: String, nonLatinFallback: String, disableAdvanced: Boolean,
                 singleStops: Boolean): Array<String> { portWindowed++; return windowAnswer }
    fun foldAndSpans(text: String, singleStops: Boolean): Array<String> { portFold++; return foldAnswer }
}
