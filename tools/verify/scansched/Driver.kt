// ---- one scan, in the background, its result kept in memory (hand-written driver) ----
//
// EngineFinder below holds the REAL scheduling functions of the working tree
// (gen.py lifts scanIfOwed, engineChanged, applyOrHold, resultApplied,
// applyHeld, mayApplyNow, the app-screens and main-screen observers and
// rescanWhenBack) and Svc the service's real startupScan and easyVoiceChosen;
// the scan itself is the world's (it reads the installed engines one step at a
// time and then goes through the real applyOrHold). Random histories of TTS
// engines installed, updated and removed, the service starting, finishing its
// startup walk and stopping, Easy Voice being chosen in the system's TTS
// settings, the main screen opening and closing, a screen opened from it, the
// app being left, and trips to install voices, are run through it. Checked:
//   unscanned  -- a change no applied scan started after (or was handed), once
//                 everything settled
//   needless   -- a scan started when every change was already covered (the old
//                 scan on every open of the main screen was exactly this)
//   overlapping -- a scan started while another ran or waited to be applied
//   during walk -- a scan started while the service's startup walk was still
//                 building its clients
//   under a screen -- a result applied while a screen opened from the main
//                 screen was in front
//   stuck page -- the main screen in front with no result applied, everything
//                 settled (its scanning page would never go)
import java.util.concurrent.atomic.AtomicLong

object EasyVoiceLogger {
    fun shape(text: CharSequence?): String = ""
    const val TAG = "EasyVoice"
    inline fun debug(tag: String, msg: () -> String) {}
    fun error(tag: String, msg: String) {}
    // THE SCAN'S OWN LINE IS AT INFO (2026-12-23): the app logs "Scan finished" there
    // because a debug line reaches only the app's file and not adb logcat, so the stub
    // has to answer it or the lifted publish cannot compile.
    fun info(tag: String, msg: String) {}
}
open class Context { val applicationContext: Context get() = this }
class LifecycleOwner
interface DefaultLifecycleObserver {
    fun onResume(owner: LifecycleOwner) {}
    fun onPause(owner: LifecycleOwner) {}
    fun onStop(owner: LifecycleOwner) {}
}
class MutableStateFlow<T>(var value: T) { fun update(f: (T) -> T) { value = f(value) } }
class FakeHandler { fun post(r: () -> Unit) { r() } }
object ScanYield { fun wake() {} }
// The service announces when it is ready (Announcements.kt, 2026-12-23): the lift
// calls it and the harness has no notifications, so it is a no-op here.
object Announcements { fun refresh(ctx: Any?, why: String) {} }
object EasyVoiceTtsService {
    fun startupWalkPending(): Boolean = EngineFinder.w.serviceRunning && EngineFinder.w.walkPending
    fun scanFinished() {}
    // THE VISIBLE-MOMENT START (2026-12-23, CI health): engineChanged now asks the service to start itself when
    // the app is in front. Nothing here starts a service - this harness drives the scan's scheduling, not the
    // process - so the stand-in counts the ask instead, which is the fact the scheduling can be checked against.
    var visibleStarts = 0
    fun startFromVisibleMoment(ctx: Any?) { visibleStarts++ }
    // THE NOTIFICATION SWITCH (2026-12-23, CI health): the service reads this static when it starts itself, and
    // the lifted scheduling path reaches that line. Nothing here posts a notification, so the flag is a plain
    // var the scenarios leave alone; the app's own default is off.
    var showNotificationFlag = false
}

object EngineFinder {
    lateinit var w: World
    var appContext: Context? = null
    val changeSeq = AtomicLong(1)
    var coveredSeq = 0L
    var scanRunning = false
    val scanPending: java.util.ArrayDeque<String> get() = w.cur?.pending ?: java.util.ArrayDeque()
    var mainScreenInFront = false
    var heldApply: (() -> Unit)? = null
    // The inbuilt Piper voices (2026-11-25): none change in these histories.
    var piperOwed = false
    fun applyPiperVoices() { piperOwed = false }
    // ... and the in-app voices as one (the same day).
    var inAppOwed = false
    fun applyInAppVoices() { inAppOwed = false }
    var rescanOnReturn = false
    data class ScanState(val applied: Int = 0, val progress: String = "")
    val scanFlow = MutableStateFlow(ScanState())
    val globalTimeoutHandler = FakeHandler()
    fun attach(ctx: Context) {}
    fun watchAppScreens() {}
    fun appOnScreen(): Boolean = w.appOnScreen
    fun isInstalled(ctx: Context, pkg: String): Boolean = w.installed[pkg] == true
    fun runScan(ctx: Context) { w.startScan() }
    fun reset(world: World) {
        w = world; appContext = world.ctx; changeSeq.set(1); coveredSeq = 0L; scanRunning = false
        mainScreenInFront = false; heldApply = null; rescanOnReturn = false; scanFlow.value = ScanState()
    }
    // WHICH PACKAGES ARE KNOWN GONE (2026-12-24). runScan asks isKnownAbsent(ctx, pkg), and the app answers it from
    // PackageManager. This harness has no package manager, and the rule that turns a PackageManager answer into
    // NOT_INSTALLED / UNKNOWN / disabled / not-a-TTS-engine is enginefinder's subject, not this one's - that harness
    // already carries a fake package manager. So the question here is a set the scenarios fill, declared with the
    // app's own signature, the same way the logger, Announcements and the service are stand-ins in this driver.
    // What is NOT proven here: that the app classifies a package correctly. What IS proven: the scan's scheduling
    // reacts to the answer it is given.
    // The answer comes from the same world map isInstalled reads, so "gone" is the world's own fact: a package the
    // scenarios removed (installed[pkg] = false) is the one the app would hear NOT_INSTALLED about.
    fun isKnownAbsent(ctx: Context, pkg: String): Boolean = w.installed[pkg] == false
//FINDER//
}

class Svc(val w: World) {
    val applicationContext: Context = w.ctx
    class Wrapper
    val enginePool = ArrayList<Wrapper>()
    fun rearmRestore(wrapper: Wrapper, why: String, viaSystem: Boolean = false) {}
//SERVICE//
}

// `ev` orders everything that happens; a change is covered by an applied scan
// that STARTED after it (every scan reads every installed engine), or by the
// running scan it was handed to (engineChanged: that scan will read the engine,
// or applying its result drops a removed one).
class Change(val ev: Int, val coveredByScan: Int)
class Scan(val id: Int, val startEv: Int, val startSeq: Long, val pending: java.util.ArrayDeque<String>) { var read = false }

class World(seed: Int) {
    val r = java.util.Random(seed.toLong())
    val pkgs = listOf("a.tts", "b.tts", "c.tts")
    val installed = HashMap(pkgs.associateWith { true })
    var ev = 0
    var appOnScreen = false; var mainResumed = false; var subOpen = false; var tripAway = false
    var serviceRunning = false; var walkPending = false
    var cur: Scan? = null; var nextScan = 1
    val changes = ArrayList<Change>(); val satisfied = HashSet<Change>()
    var scans = 0; var needless = 0; var overlapping = 0; var walkScans = 0; var underScreen = 0; var opens = 0; var quietOpens = 0
    val ctx = Context()
    val owner = LifecycleOwner()
    fun change(coveredBy: Int = -1) { changes.add(Change(++ev, coveredBy)) }
    fun startScan() {
        scans++
        if (cur != null) overlapping++
        if (changes.all { it in satisfied }) needless++
        if (serviceRunning && walkPending) walkScans++
        cur = Scan(nextScan++, ++ev, EngineFinder.changeSeq.get(), java.util.ArrayDeque(pkgs.filter { installed[it] == true }))
        EngineFinder.scanRunning = true
    }
    fun step() {
        val s = cur ?: return
        if (s.read) return                 // read; its result waits to be applied
        if (s.pending.isNotEmpty()) { s.pending.removeFirst(); return }
        s.read = true
        // runScan's finalize: the walk is over, the result applied now or held
        EngineFinder.applyOrHold { publish(s) }
    }
    // runScan's publishScan, as far as the scheduling sees it
    fun publish(s: Scan) {
        if (subOpen && appOnScreen) underScreen++
        cur = null
        EngineFinder.scanRunning = false
        if (s.startSeq > EngineFinder.coveredSeq) EngineFinder.coveredSeq = s.startSeq
        for (c in changes) if (c !in satisfied && (c.coveredByScan == s.id || c.ev < s.startEv)) satisfied.add(c)
        EngineFinder.resultApplied(ctx, 0)
    }
    fun resumeMain() {
        opens++
        if (tripAway) { tripAway = false; change() }   // voices were installed meanwhile
        mainResumed = true
        val before = scans
        EngineFinder.mainScreen.onResume(owner)
        // an open that found a result in memory and read nothing -- the old main
        // screen started a scan on every one of these
        if (scans == before && EngineFinder.scanFlow.value.applied > 0) quietOpens++
    }
    fun pauseMain() { if (mainResumed) { mainResumed = false; EngineFinder.mainScreen.onPause(owner) } }
    fun leaveApp() {
        if (!appOnScreen) return
        pauseMain()
        appOnScreen = false
        EngineFinder.mainScreenObserverStop()
    }
}
fun EngineFinder.mainScreenObserverStop() { appScreens.onStop(w.owner) }

class Result(val unscanned: Int, val needless: Int, val overlapping: Int, val walkScans: Int, val underScreen: Int,
             val stuck: Int, val scans: Int, val changes: Int, val opens: Int, val quietOpens: Int)

fun runOne(seed: Int): Result {
    val w = World(seed)
    EngineFinder.reset(w)
    val svc = Svc(w)
    w.changes.add(Change(0, -1))   // the process starting: any scan covers it
    // what started the process: a screen reader binding the service, or the app
    if (w.r.nextBoolean()) { w.serviceRunning = true; w.walkPending = true }
    else { w.appOnScreen = true; w.resumeMain() }
    val steps = 10 + w.r.nextInt(80)
    for (i in 0 until steps) {
        when (w.r.nextInt(14)) {
            0, 1 -> {   // a TTS engine installed, updated or removed
                val p = w.pkgs[w.r.nextInt(3)]
                if (w.r.nextInt(3) == 0) w.installed[p] = !(w.installed[p] ?: true)
                val s = w.cur
                val coveredBy = if (EngineFinder.scanRunning && s != null && (s.pending.contains(p) || w.installed[p] != true)) s.id else -1
                w.change(coveredBy)
                EngineFinder.engineChanged(w.ctx, p, "package " + p)
            }
            2 -> if (!w.serviceRunning) { w.serviceRunning = true; w.walkPending = true }
            3 -> if (w.serviceRunning && w.walkPending) { w.walkPending = false; svc.startupScan() }
            4 -> if (w.serviceRunning && !w.walkPending && w.r.nextInt(3) == 0) w.serviceRunning = false
            5 -> {      // Easy Voice chosen: the choice binds (starts) the service
                if (!w.serviceRunning) { w.serviceRunning = true; w.walkPending = true }
                w.change(); svc.easyVoiceChosen()
            }
            6 -> when {  // the app opens, or the user goes back to the main screen
                !w.appOnScreen -> { w.appOnScreen = true; if (!w.subOpen) w.resumeMain() }
                w.subOpen -> { w.subOpen = false; w.resumeMain() }
            }
            7 -> if (w.mainResumed) { w.pauseMain(); w.subOpen = true }      // Voice setup, Languages ...
            8 -> w.leaveApp()
            9 -> if (w.mainResumed && !w.subOpen) {                           // Download voice data / TTS settings
                EngineFinder.rescanWhenBack(); w.tripAway = true; w.leaveApp()
            }
            else -> w.step()
        }
    }
    // settle: the walk ends, every scan reads to its end; then the main screen
    // must not be left on its scanning page; then the app is left and every held
    // result is applied
    if (w.serviceRunning && w.walkPending) { w.walkPending = false; svc.startupScan() }
    var guard = 0
    while (w.cur != null && w.cur?.read != true && guard++ < 10000) w.step()
    val stuck = if (w.appOnScreen && w.mainResumed && EngineFinder.scanFlow.value.applied == 0) 1 else 0
    w.subOpen = false
    w.leaveApp()
    guard = 0
    while (w.cur != null && guard++ < 10000) w.step()
    val unscanned = w.changes.count { it !in w.satisfied }
    if (unscanned > 0 && System.getenv("EV_SHOW") == "1")
        println("seed $seed unscanned: " + w.changes.filter { it !in w.satisfied }.map { "ev=${it.ev} cov=${it.coveredByScan}" } +
            " owed=${EngineFinder.scanOwed()} seq=${EngineFinder.changeSeq.get()} covered=${EngineFinder.coveredSeq}")
    return Result(unscanned, w.needless, w.overlapping, w.walkScans, w.underScreen, stuck, w.scans, w.changes.size, w.opens, w.quietOpens)
}

fun main(args: Array<String>) {
    val n = args.getOrNull(0)?.toInt() ?: 200000
    var unscanned = 0; var needless = 0; var overlapping = 0; var walkScans = 0; var under = 0; var stuck = 0
    var scans = 0; var changes = 0; var opens = 0; var quiet = 0
    for (seed in 1..n) {
        val r = runOne(seed)
        unscanned += r.unscanned; needless += r.needless; overlapping += r.overlapping; walkScans += r.walkScans
        under += r.underScreen; stuck += r.stuck; scans += r.scans; changes += r.changes; opens += r.opens; quiet += r.quietOpens
    }
    println("$n histories, $changes changes, $opens main-screen opens ($quiet of them found the result in memory and read nothing), $scans scans")
    println("  left unscanned: $unscanned; needless scans: $needless; overlapping: $overlapping; " +
        "started during the startup walk: $walkScans; applied under another screen: $under; scanning page stuck: $stuck")
    if (unscanned > 0 || needless > 0 || overlapping > 0 || walkScans > 0 || under > 0 || stuck > 0) {
        println("FAILED"); kotlin.system.exitProcess(1)
    }
    println("ALL PASS")
}
