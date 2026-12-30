// android.os: the SDK level is the simulation's; a Handler posts to the one queue.
package android.os
object Build {
    object VERSION { @JvmField var SDK_INT: Int = 34 }
    // THE WHOLE MIRROR, NOT THE THREE THIS HARNESS HAPPENED TO NEED (2026-12-25). It carried TIRAMISU,
    // UPSIDE_DOWN_CAKE and VANILLA_ICE_CREAM, so the moment the app used a fourth constant the harness
    // stopped compiling with "unresolved reference 'O'" and read on a runner as a red about the app. A
    // stand-in that is sufficient rather than complete reddens on the next constant the app uses, and the
    // next person spends the same hour finding out it is the stand-in. These are android.os.Build's own
    // numbers, all of them, through API 36.
    // WHAT IS DELIBERATELY ABSENT: behaviour. These are numbers, and the harness's simulation runs the
    // SDK levels in Sim.kt (33, 34, 35, 36) - so a constant below that range is here for the app to
    // COMPILE against, not because this harness simulates a device at that level. KITKAT_WATCH is
    // deprecated in the real class and is mirrored anyway, for the same reason: the mirror is of the
    // class, not of the part someone needed.
    object VERSION_CODES {
        const val BASE = 1
        const val BASE_1_1 = 2
        const val CUPCAKE = 3
        const val DONUT = 4
        const val ECLAIR = 5
        const val ECLAIR_0_1 = 6
        const val ECLAIR_MR1 = 7
        const val FROYO = 8
        const val GINGERBREAD = 9
        const val GINGERBREAD_MR1 = 10
        const val HONEYCOMB = 11
        const val HONEYCOMB_MR1 = 12
        const val HONEYCOMB_MR2 = 13
        const val ICE_CREAM_SANDWICH = 14
        const val ICE_CREAM_SANDWICH_MR1 = 15
        const val JELLY_BEAN = 16
        const val JELLY_BEAN_MR1 = 17
        const val JELLY_BEAN_MR2 = 18
        const val KITKAT = 19
        const val KITKAT_WATCH = 20
        const val L = 21
        const val LOLLIPOP = 21
        const val LOLLIPOP_MR1 = 22
        const val M = 23
        const val N = 24
        const val N_MR1 = 25
        const val O = 26
        const val O_MR1 = 27
        const val P = 28
        const val Q = 29
        const val R = 30
        const val S = 31
        const val S_V2 = 32
        const val TIRAMISU = 33
        const val UPSIDE_DOWN_CAKE = 34
        const val VANILLA_ICE_CREAM = 35
        const val BAKLAVA = 36
    }
}
class Looper {
    // THE MIRROR IS OF THE CLASS, NOT OF THE PART SOMEONE NEEDED (2026-12-30): the app's diagnostic watchdog
    // stops its own thread, so the stand-in carries the call even though no history reaches it.
    fun quitSafely() {}
}
object SystemClock { @JvmStatic fun elapsedRealtime(): Long = System.nanoTime() / 1_000_000 }
open class Handler(val looper: Looper?) {
    fun post(r: Runnable): Boolean { android.media.Q.post(r); return true }
    // A DELAY IS NOT MODELLED: the queue runs what is posted, in order. The watchdog that uses this is a
    // measurement behind the logging switch, and the simulation leaves logging off, so no history here
    // depends on the delay - only on the call existing.
    fun postDelayed(r: Runnable, ms: Long): Boolean { android.media.Q.post(r); return true }
    fun removeCallbacksAndMessages(token: Any?) { }
}
class HandlerThread(val name: String) {
    val looper = Looper()
    var quit = false
    fun start() {}
    fun quitSafely(): Boolean { quit = true; return true }
}
