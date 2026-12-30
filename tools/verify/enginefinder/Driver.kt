
// ---- hand-written driver; everything above is lifted verbatim ----
object BuildConfig { const val APPLICATION_ID = "com.sachinbaria.easyvoice" }
object TextToSpeech { object Engine { const val INTENT_ACTION_TTS_SERVICE = "android.intent.action.TTS_SERVICE" } }
// The app's logger has both of these; the lift calls error() since the engine
// started reporting a failed package-manager query (2026-12-23).
object EasyVoiceLogger { const val TAG = "t"; fun error(t: String, m: String) {}; fun errorWithStack(t: String, m: String, e: Throwable) {}; fun shape(text: CharSequence?): String = "" }
data class ScanVoice(val pkg: String, val engineName: String)
object Shared { var lastScanVoices: List<ScanVoice> = emptyList() }
class Intent(val action: String) { var pkg: String? = null; fun setPackage(p: String?): Intent { pkg = p; return this } }
class ApplicationInfo(val flags: Int) { companion object { const val FLAG_SYSTEM = 1; const val FLAG_UPDATED_SYSTEM_APP = 128 } }
class ServiceInfo(val packageName: String, val applicationInfo: ApplicationInfo?)
class Engine(val pkg: String, val label: String, val flags: Int, val priority: Int, val inMatchAll: Boolean, val inMeta: Boolean, val inPlain: Boolean)
class PackageManager {
    companion object { const val MATCH_ALL = 0x20000; const val GET_META_DATA = 128; const val SIGNATURE_MATCH = 0 }
    var engines: List<Engine> = emptyList()
    var labels = 0; var queries = 0
    inner class RI(val e: Engine) {
        val serviceInfo: ServiceInfo? = ServiceInfo(e.pkg, ApplicationInfo(e.flags))
        val priority = e.priority
        fun loadLabel(pm: PackageManager): CharSequence { labels++; return e.label }
    }
    fun queryIntentServices(i: Intent, flags: Int): List<RI> {
        queries++
        return engines.filter { (i.pkg == null || it.pkg == i.pkg) &&
            when (flags) { MATCH_ALL -> it.inMatchAll; GET_META_DATA -> it.inMeta; else -> it.inPlain } }.map { RI(it) }
    }
    fun checkSignatures(a: String, b: String) = if (b.startsWith("our.")) SIGNATURE_MATCH else -3
}
class Context(val packageManager: PackageManager) {
    val applicationContext: Context get() = this
    // THE APP ASKS THE PLATFORM FOR A STRING (2026-12-24). engineLabel names an engine it could not identify with
    // ctx.getString(R.string.engine_name_unknown, pkg), and this stand-in had no getString at all - so the lift
    // stopped compiling with "unresolved reference 'getString' on receiver of type 'Context'". A JVM harness has
    // no resource table, so R below is a stand-in too, and getString formats the way the app's resource expects
    // (%1$s is the package). What this does NOT prove: that the string resource exists or reads well - that is
    // lint's and the build's job, not this harness's.
    fun getString(id: Int, vararg args: Any?): String = when (id) {
        // The resource's own text (app/src/main/res/values/strings.xml): "Unknown engine (%1$s)".
        R.string.engine_name_unknown -> "Unknown engine (" + (args.firstOrNull()?.toString() ?: "") + ")"
        else -> "res:" + id + ":" + args.joinToString(",")
    }
}
// The one resource id the lifted engine code names. Kept beside the stand-in rather than read from the app's
// generated R, which a JVM harness cannot see.
object R { object string { const val engine_name_unknown = 1 } }
// GOOGLE MODE'S ENGINE (owner, 2026-12-02), the rule written out on its own, and
// re-derived on 2026-12-23 from the rule as EngineFinder.refreshBuiltInEngine states
// it rather than from what the old code answered:
//   * the engines that are listed, ours excluded (our package, or anything signed with
//     our certificate - the fake marks those "our.");
//   * ranked with the system image's engines first, then the higher priority, then the
//     listing's order (a stable sort keeps it);
//   * Google's TTS - a listed engine in Google's namespace - whenever one is listed;
//   * otherwise the FIRST SYSTEM ENGINE by that ranking, which is what AOSP ranks first;
//   * otherwise empty, which is where "Google installed" used to be false.
// THE OLD BASELINE RETURNED THE PRE-2026-12-02 CODE'S ANSWER FOR THE LAST TWO, and that
// code named nothing where the rule names the maker's engine: 8,234 of 256,966 cases
// differed on exactly that, with "old" and "want" empty and ours naming com.eloq or
// com.samsung.SMT. So the expectation is derived from the rule now, and a case that
// disagrees with it is a defect in the code rather than a stale expectation.
// J-51, AS THE CODE STATES IT (2026-12-23): Google's own engine when the package manager lists one, and
// EMPTY when it does not - an empty answer is not a fallback to the maker's engine. The fallback this used
// to end with was the behaviour the fix removed.
fun expectedBuiltIn(pm: PackageManager): String =
    pm.engines
        .filter { e -> e.inMatchAll && e.pkg != BuildConfig.APPLICATION_ID && !e.pkg.startsWith("our.") }
        .sortedWith(compareByDescending<Engine> { it.flags and 129 != 0 }.thenByDescending { it.priority })
        .firstOrNull { it.pkg.startsWith("com.google.") }?.pkg ?: ""

// The receiver's call, in whichever shape the version being lifted offers: with force when the function has the
// parameter, without it when it does not (the ref 9800ce1 predates it).
fun forceRefresh(arm: Any) {
    val c = arm.javaClass
    try { c.getMethod("refreshBuiltInEngine", java.lang.Boolean.TYPE).invoke(arm, true) }
    catch (_: NoSuchMethodException) { c.getMethod("refreshBuiltInEngine").invoke(arm) }
}

fun main() {
    val rnd = java.util.Random(9)
    val pkgs = listOf("com.google.android.tts", "com.samsung.SMT", "com.eloq", "com.voc", "our.old.easyvoice", "org.rh", "com.x.my_tts")
    var cases = 0; var bad = 0; var badLabel = 0; var badTts = 0; var badBuiltIn = 0; var badBuiltInAfterChange = 0; var labelIntended = 0; var toGoogle = 0; var google = 0
    var oldLabels = 0; var newLabels = 0; var oldQ = 0; var newQ = 0
    repeat(3000) { round ->
        val pmO = PackageManager(); val pmN = PackageManager()
        val ctxO = Context(pmO); val ctxN = Context(pmN)
        // An engine is listed by all three flag sets or by none (2026-11-20): read
        // in AOSP (android-7.0.0_r1, android-10.0.0_r1, main), a service query is
        // filtered by updateFlagsForResolve and PackageUserState.isMatch, which
        // never read MATCH_ALL or GET_META_DATA -- the three passes AutoTTS made
        // answer the same services. (This fake used to list them independently.)
        fun randomEngines(): List<Engine> = pkgs.filter { rnd.nextInt(3) != 0 }.map {
            val listed = rnd.nextInt(4) != 0
            Engine(it, if (rnd.nextInt(5) == 0) "" else it.substringAfterLast('.') + " TTS", if (rnd.nextBoolean()) 1 else 0,
                rnd.nextInt(3) * 50, listed, listed, listed) }.shuffled(rnd)
        val first = randomEngines(); pmO.engines = first; pmN.engines = first
        Shared.lastScanVoices = emptyList()
        var changed = false
        repeat(60) {
            when (rnd.nextInt(7)) {
                0, 1 -> { OldEF.attach(ctxO); NewEF.attach(ctxN) }                       // a screen opens
                2 -> {                                                                    // a scan
                    OldEF.attach(ctxO)
                    NewEF.attach(ctxN); if (NewEF.builtInKnown) NewEF.refreshBuiltInEngine()
                    Shared.lastScanVoices = List(rnd.nextInt(8)) { ScanVoice(pkgs[rnd.nextInt(pkgs.size)], if (rnd.nextInt(4) == 0) "" else "Scan " + rnd.nextInt(3)) }
                }
                3 -> {                                                                    // a package changes: the receiver
                    val e = randomEngines(); pmO.engines = e; pmN.engines = e
                    val p = pkgs[rnd.nextInt(pkgs.size)]
                    OldEF.labelCache.remove(p); OldEF.selfCache.remove(p); NewEF.labelCache.remove(p); NewEF.selfCache.remove(p)
                    // A PACKAGE CHANGE IS THE REASON THE ANSWER MAY HAVE CHANGED (2026-12-24): the app's receiver
                    // asks with force, because refreshBuiltInEngine returns early while the answer is known. Asking
                    // without force here left both arms holding a stale answer while `want` was recomputed from the
                    // new engine list - which is exactly the 130526 differences this harness reported when both arms
                    // were the same code.
                    // THE RECEIVER TELLS THE CODE THE ANSWER MAY HAVE CHANGED (2026-12-24). The app's package
                    // receiver calls refreshBuiltInEngine(force = true) (EngineFinder.kt:445); the tree's function
                    // returns early while the answer is known, so asking without force leaves it holding the old
                    // answer - which is what this harness did, and it produced 77619 built-in differences that were
                    // all, every one of them, after a package change. The ref predates the parameter, so its own
                    // receiver asked the no-argument form: forceRefresh asks each version the way that version's
                    // receiver asks, rather than pretending one signature fits both.
                    forceRefresh(OldEF); forceRefresh(NewEF)
                    changed = true
                }
                else -> {
                    val p = if (rnd.nextInt(8) == 0) "" else pkgs[rnd.nextInt(pkgs.size)]
                    cases++
                    val a = OldEF.engineLabel(ctxO, p); val b = NewEF.engineLabel(ctxN, p)
                    // THE ONE BEHAVIOUR THAT CHANGED ON PURPOSE (2026-12-24). c2a3ce85, "an engine with no label of
                    // its own is not given an invented name": engineLabel used to fall back to friendlyName(pkg) and
                    // now falls back to ctx.getString(R.string.engine_name_unknown, pkg). That is a deliberate change
                    // to what a person sees, so the two arms SHOULD differ there - and only there. The exception is
                    // therefore as narrow as the change: the old arm must have produced exactly its own fallback and
                    // the new arm exactly its own. A case where the old arm had a real label and the new one says
                    // unknown is still a difference, and it is the one that would matter.
                    val oldFallback = OldEF.friendlyName(p)
                    val newFallback = "Unknown engine (" + p + ")"
                    val intended = a == oldFallback && b == newFallback
                    if (a != b && !intended) { bad++; badLabel++; if (bad < 5) println("DIFF label $p: $a vs $b") }
                    if (a != b && intended) labelIntended++
                    val c = OldEF.isTtsEngine(ctxO, p); val d = NewEF.isTtsEngine(ctxN, p)
                    if (c != d) { bad++; badTts++; if (bad < 5) println("DIFF isTtsEngine $p") }
                }
            }
            cases++
            if (OldEF.appContext != null) {
                val want = expectedBuiltIn(pmN)
                if (NewEF.builtInEngine != want) { bad++; badBuiltIn++; if (changed) { badBuiltInAfterChange++ }; if (bad < 5) println("DIFF builtIn round $round: old ${OldEF.builtInEngine}, new ${NewEF.builtInEngine}, want $want") }
                if (want.startsWith("com.google.")) google++
                if (want != OldEF.builtInEngine) toGoogle++
            }
        }
        oldLabels += pmO.labels; newLabels += pmN.labels; oldQ += pmO.queries; newQ += pmN.queries
        OldEF.appContext = null; NewEF.appContext = null; NewEF.builtInKnown = false
        OldEF.builtInEngine = ""; NewEF.builtInEngine = ""
        OldEF.labelCache.clear(); NewEF.labelCache.clear(); OldEF.selfCache.clear(); NewEF.selfCache.clear(); NewEF.scanLabels = null
    }
    println("cases $cases  differ $bad  (by shape: label $badLabel, isTtsEngine $badTts, builtIn $badBuiltIn, of which after a package change: $badBuiltInAfterChange; label differences that are c2a3ce85 by design: $labelIntended)")
    println("Google mode's engine: Google's TTS in $google checks; where the old rule named another engine instead: $toGoogle")
    // A HARNESS THAT DID NOT MEASURE IS NOT A HARNESS THAT PASSED (2026-12-25). This said "FAILED", which reads as a defect
    // in the code under test; what it actually means is that the corpus never put another engine above Google's, so Google
    // mode's rule went untested. Named as what it is.
    if (toGoogle == 0) { println("CANNOT SEE: no case where the phone ranks another engine above Google's, so Google mode's rule was never exercised"); kotlin.system.exitProcess(1) }
    if (cases == 0) { println("CANNOT SEE: no case ran, so two engines that both did nothing would read as identical"); kotlin.system.exitProcess(1) }
    println("package-manager queries: old $oldQ  new $newQ;  loadLabel calls: old $oldLabels  new $newLabels")
    // WHAT WAS COMPARED, IN FIGURES, AS THE LAST LINE (2026-12-25). The harness ended on "IDENTICAL"/"FAILED" - a word with no
    // count - so a red run's annotation could not be quoted or held to a figure. `cases` and `google` are coverage: they say
    // how much was measured, and a fall in either is the harness going quiet.
    println("HARNESS VERDICT: " + (if (bad == 0) "PASS" else "FAIL") + " enginefinder cases=$cases differ=$bad" +
        " label=$badLabel istts=$badTts builtin=$badBuiltIn google=$toGoogle")
    if (bad != 0) kotlin.system.exitProcess(1)
}

// The inbuilt Piper voices (2026-11-25): their engine name, which no engine of
// this harness has.
object PiperVoices {
    const val ENGINE = "com.sachinbaria.easyvoice.piper"
    const val ENGINE_NAME = "Piper"
}
// STAND-IN, NOT THE APP'S FILE (2026-12-30): the real InAppVoices.kt is NOT executed by this harness. This object is
// what this harness's lifted code calls, and it is here so that code compiles. A stand-in carrying the real file's
// name is how a reader comes to believe the real file is covered - there were six of these on 2026-12-29 and eight on
// 2026-12-30, and nothing said so - so tools/ci/standins.sh now fails any harness that declares one without this line.
object InAppVoices {
    fun engineName(pkg: String?): String? = when (pkg) {
        PiperVoices.ENGINE -> PiperVoices.ENGINE_NAME
        else -> null
    }
}

// THE APP ASKS THE PACKAGE MANAGER THROUGH ONE PLACE NOW (2026-12-31). PackageQueries.kt holds four calls that use the
// typed flag object on 33+ and the plain int below it, and the lifted queryEngines calls PackageQueries.queryServices.
// STAND-IN, NOT THE APP'S FILE: the fake PackageManager above has one queryIntentServices(i, flags) and no typed
// ResolveInfoFlags overload, so the stand-in makes the untyped call on every version. What this harness compares is the
// ANSWER the lift gives - which engines, in what order, with what labels - not the flag plumbing.
// WHAT IT DOES NOT PROVE: that the app's typed call resolves on 33+, that it sits behind its guard, or that the flag
// object is built right. Those are minsdk-api's PackageQueries.kt rows and invariants #86, which fails on any of the
// four names outside that file.
internal object PackageQueries {
    fun queryServices(pm: PackageManager, intent: Intent, flags: Int) = pm.queryIntentServices(intent, flags)
}
