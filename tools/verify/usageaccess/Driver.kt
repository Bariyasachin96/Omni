// See run.sh. The block marked LIFTED is EasyVoiceTtsService's own, verbatim
// but for the platform names (AppOpsManager, Process, ...), which are faked here.
object EasyVoiceLogger { const val TAG = "t"; fun error(t: String, m: String) {}; fun shape(text: CharSequence?): String = "" }
fun interface OnOpChangedListener { fun onOpChanged(op: String, packageName: String) }
object ManifestPermission { const val PACKAGE_USAGE_STATS = "android.permission.PACKAGE_USAGE_STATS" }
object PackageManager { const val PERMISSION_GRANTED = 0; const val PERMISSION_DENIED = -1 }
object Process { fun myUid() = 10123 }
object ContextCompat {
    var granted = false
    fun checkSelfPermission(c: Context, p: String) = if (granted) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED
}
// AOSP AppOpsService: setMode notifies the watchers of that op and package only
// when the mode really changes, and the callback reaches the app on a binder
// thread -- later. A change may land while a read is in progress.
class World(val r: java.util.Random, val refuseWatch: Boolean, val midReadChance: Int) {
    var mode = AppOpsManager.MODE_DEFAULT
    val listeners = ArrayList<OnOpChangedListener>()
    val pending = ArrayList<() -> Unit>()
    var checks = 0; var registrations = 0
    fun truth(): Boolean = if (mode == AppOpsManager.MODE_DEFAULT) ContextCompat.granted else mode == AppOpsManager.MODE_ALLOWED
    fun change() {
        val next = listOf(AppOpsManager.MODE_ALLOWED, AppOpsManager.MODE_IGNORED, AppOpsManager.MODE_DEFAULT, AppOpsManager.MODE_ERRORED)[r.nextInt(4)]
        if (next == mode) return
        mode = next
        for (l in listeners) pending.add { l.onOpChanged(AppOpsManager.OPSTR_GET_USAGE_STATS, "com.sachinbaria.easyvoice") }
    }
    fun deliver() { val p = ArrayList(pending); pending.clear(); for (c in p) c() }
    fun midRead() { if (r.nextInt(100) < midReadChance) { change(); if (r.nextBoolean()) deliver() } }
}
class AppOpsManager(val world: World) {
    companion object {
        const val OPSTR_GET_USAGE_STATS = "android:get_usage_stats"
        const val MODE_ALLOWED = 0; const val MODE_IGNORED = 1; const val MODE_ERRORED = 2; const val MODE_DEFAULT = 3
    }
    fun startWatchingMode(op: String, pkg: String, l: OnOpChangedListener) {
        world.registrations++
        if (world.refuseWatch) throw SecurityException("refused")
        world.listeners.add(l)
    }
    fun checkOpNoThrow(op: String, uid: Int, pkg: String): Int { world.checks++; val m = world.mode; world.midRead(); return m }
}
class Context(val ops: AppOpsManager?) {
    val packageName = "com.sachinbaria.easyvoice"
    @Suppress("UNCHECKED_CAST") fun <T> getSystemService(): T? = ops as T?
}

//LIFTED//

fun main(args: Array<String>) {
    val n = args.getOrNull(0)?.toInt() ?: 50000
    var asks = 0L; var checksAll = 0L; var wrong = 0; var staleInWindow = 0L
    var quietHistories = 0; var quietReasked = 0; var refusedHistories = 0; var doubleRegistered = 0
    for (seed in 1..n) {
        val r = java.util.Random(seed.toLong())
        // a new process: nothing known, nothing watched
        usageAccessKnown = null; usageAccessWatched = false; usageAccessChanges.set(0)
        val quiet = r.nextInt(4) == 0   // nothing changes in this history
        val world = World(r, r.nextInt(5) == 0, if (!quiet && r.nextInt(3) == 0) 30 else 0)
        if (world.refuseWatch) refusedHistories++
        ContextCompat.granted = r.nextBoolean()
        world.mode = listOf(AppOpsManager.MODE_ALLOWED, AppOpsManager.MODE_IGNORED, AppOpsManager.MODE_DEFAULT)[r.nextInt(3)]
        val ctx = Context(AppOpsManager(world))
        if (quiet) quietHistories++
        repeat(5 + r.nextInt(60)) { step ->
            when (if (quiet) 0 else r.nextInt(6)) {
                1 -> world.change()
                2 -> world.deliver()
                else -> {
                    val truthBefore = world.truth(); val modeBefore = world.mode
                    val answer = hasUsageAccess(ctx)
                    asks++
                    // A change that lands while AppOps is being read leaves this
                    // answer as true as it was when the read began; what matters
                    // is that it is not KEPT past the change's report.
                    val right = answer == world.truth() || (world.mode != modeBefore && answer == truthBefore)
                    if (world.pending.isEmpty()) {
                        if (!right) { wrong++; if (wrong <= 6) println("WRONG seed $seed step $step: answered $answer, access is ${world.truth()} (refused=${world.refuseWatch})") }
                    } else if (!right) staleInWindow++
                }
            }
        }
        checksAll += world.checks
        if (quiet && world.checks > 1 && !world.refuseWatch) quietReasked++
        if (world.registrations > 1 && !world.refuseWatch) doubleRegistered++
    }
    println("$n histories ($refusedHistories with the watch refused, $quietHistories with nothing changing), $asks answers, AppOps asked $checksAll times")
    println("  wrong once every change had been reported: $wrong; before its report arrived (allowed): $staleInWindow")
    println("  histories with nothing changing that asked AppOps more than once: $quietReasked; watched twice: $doubleRegistered")
    val ok = wrong == 0 && quietReasked == 0 && doubleRegistered == 0 && checksAll < asks
    println(if (ok) "PASS" else "FAIL")
    if (!ok) kotlin.system.exitProcess(1)
}
