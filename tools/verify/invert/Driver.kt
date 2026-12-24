// Invert TTS (owner, 2026-11-12): may a failure move the language's setting
// to the engine that took over? The class body below the fakes is lifted
// verbatim from EasyVoiceTtsService.kt by gen.py -- the functions that classify
// a failure and decide, and the exact lines at their call sites.
import java.util.Locale

object EasyVoiceLogger {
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
    var voices: MutableSet<Voice>? = mutableSetOf()
    fun isLanguageAvailable(l: Locale): Int = LANG_NOT_SUPPORTED
}
object EngineFinder {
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

const val A = "com.google.android.tts"
const val B = "com.vocalizer.tts"
const val C = "com.other.tts"
const val SELF = "com.sachinbaria.easyvoice"

class Svc {
    val FAIL_AWAY = 0
    val FAIL_LOAD = 1
    val FAIL_SPEAK = 2
    var modeInt = 4
    val enginePool = ArrayList<EngineWrapper>()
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
        @Volatile var voicesSeen: Boolean = false
        // A CLIENT HAS BEEN BUILT SINCE THE RELEASE (2026-12-24): the release's own answer, and the only thing
        // that may refuse the next rebuild. See releasedEngineRefusesRebuild.
        @Volatile var newClientAfterRelease: Boolean = false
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
    fun restoreEngine(pkg: String, why: String) { restores.add(pkg) }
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
    run {   // S9: the client was re-bound to Easy Voice
        val s = fresh(); val w = s.wrap(A, voices = mutableSetOf(v("hi", "IN"))); w.tts!!.boundTo = SELF
        s.refused(w, -2); s.loadSite("hin", A)
        expect("S9 client re-bound elsewhere: restore asked, stays", s.stays() && s.restores.size == 1)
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

    // S31-S31c (2026-12-24): THE RELEASE. An engine that answers with an EMPTY voice list is let go of - its
    // client, the service we started, our binding - and the guard is which engine it was, not how long ago.
    run {   // S31: the first empty list releases
        val s = fresh(); val w = s.wrap(A, voices = mutableSetOf())
        s.engineServiceBinders[A] = Any(); s.engineServicesStarted.add(A); s.engineComponents[A] = A
        s.refused(w, -2)
        expect("S31 an empty voice list releases the engine", s.stops.contains(A), "stops=${s.stops}")
        expect("S31 the binding is released", !s.engineServiceBinders.containsKey(A))
        expect("S31 the started flag is cleared", !s.engineServicesStarted.contains(A))
        // AND IT IS NOT RESTORED (2026-12-24): his 1215 log shows the release deciding "no voices" and the very next
        // line refreshing the client, which re-bound the same engine and defeated the release.
        expect("S31 the engine is NOT restored", s.restores.isEmpty(), "restores=${s.restores}")
    }
    run {   // S31b: the same instance answering again is not released again
        val s = fresh(); val w = s.wrap(A, voices = mutableSetOf())
        val instance = Any()
        s.engineServiceBinders[A] = instance; s.engineServicesStarted.add(A); s.engineComponents[A] = A
        s.refused(w, -2)
        // A RELEASED WRAPPER HOLDS NO CLIENT (2026-12-24), so the second refusal is a NEW client's - which is what
        // the rebuild constructs. The engine behind it is the same one, and that is the case this scenario is about.
        w.tts = TextToSpeech(A); w.tts!!.voices = mutableSetOf(); w.state = 2
        s.engineServiceBinders[A] = instance          // our unbind did not take it away: the same engine
        s.refused(w, -2)
        // THE RELEASE IS PERFORMED, NOT ASSUMED (2026-12-24, his 1215 log): the same instance is let go of AGAIN
        // rather than trusted, because a flag set by a release that never happened would leave nothing released
        // and nothing rebuilt. What must not happen is a restore.
        expect("S31b the same engine is let go of again, not trusted", s.engineServiceBinders[A] == null,
            "binding=${s.engineServiceBinders[A]}")
        expect("S31b and it is not restored either", s.restores.isEmpty(), "restores=${s.restores}")
    }
    run {   // S31c: a new instance is a new question
        val s = fresh(); val w = s.wrap(A, voices = mutableSetOf())
        s.engineServiceBinders[A] = Any(); s.engineServicesStarted.add(A); s.engineComponents[A] = A
        s.refused(w, -2)
        // the system created a fresh engine, and its connect started the service again - so the second
        // release has the same two things to do as the first. The client is a new one too: a released wrapper
        // holds none (2026-12-24).
        w.tts = TextToSpeech(A); w.tts!!.voices = mutableSetOf(); w.state = 2
        s.engineServiceBinders[A] = Any(); s.engineServicesStarted.add(A); s.engineComponents[A] = A
        s.refused(w, -2)
        expect("S31c a fresh engine instance is released again", s.stops.count { it == A } == 2, "stops=${s.stops}")
    }
    run {   // S31d: a list that could not be read is not evidence, so nothing is released
        val s = fresh(); val w = s.wrap(A, voices = null)
        s.engineServiceBinders[A] = Any(); s.engineServicesStarted.add(A); s.engineComponents[A] = A
        s.refused(w, -2)
        expect("S31d no release on a list that could not be read", s.stops.isEmpty(), "stops=${s.stops}")
    }

    run {   // S32: the rebuild after a release is the other half of the cure, and it is spent by one construction
        val s = fresh(); val w = s.wrap(A, voices = mutableSetOf())
        val instance = Any()
        s.engineServiceBinders[A] = instance; s.engineServicesStarted.add(A); s.engineComponents[A] = A
        s.refused(w, -2)
        // THE RELEASE LEAVES NO CLIENT ON THE WRAPPER (2026-12-24, his 1216 log): a shut client left at state 2 is
        // a wrapper that claims to be ready and cannot speak.
        expect("S32 the release leaves no client on the wrapper", w.tts == null && w.state == -1,
            "tts=${w.tts} state=${w.state}")
        // OUR KEEP-ALIVE HANDS THE SAME BINDER BACK for an engine whose process never died - his 1216 log - and
        // that must not refuse the rebuild, because a TextToSpeech is the only thing that asks the system for an
        // engine at all.
        s.engineServiceBinders[A] = instance
        expect("S32 the rebuild after a release is permitted", !s.releasedEngineRefusesRebuild(A))
        // the rebuild is constructed: the release's answer is spent, and the same instance answering again is
        // what may be refused
        w.newClientAfterRelease = true
        expect("S32 the same instance answering after the rebuild refuses another",
            s.releasedEngineRefusesRebuild(A))
        // the fresh client lists no voices either: a new release, and the question opens again
        w.tts = TextToSpeech(A); w.tts!!.voices = mutableSetOf(); w.state = 2
        s.refused(w, -2)
        expect("S32 a second release re-opens the question",
            !s.releasedEngineRefusesRebuild(A) && !w.newClientAfterRelease, "flag=${w.newClientAfterRelease}")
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
            w.restoring = restoring; w.processGone = gone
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
            live && voiceSets[vs] != null && bound -> {
                val set = voiceSets[vs]!!
                set.isNotEmpty() && set.none { it.locale.isO3Language == "hin" && !(it.features?.contains("notInstalled") ?: false) }
            }
            else -> false
        }
        val upNow = w != null && w.state == 2 && !w.restoring && !w.processGone && w.tts != null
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
object InAppVoices {
    fun isInApp(pkg: String?): Boolean = pkg == PiperVoices.ENGINE
    fun hasVoices(ctx: Any?, pkg: String): Boolean = when (pkg) {
        PiperVoices.ENGINE -> PiperVoices.installed(ctx).isNotEmpty()
        else -> false
    }
}
