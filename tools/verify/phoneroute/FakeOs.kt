// android.os: the SDK level is the simulation's; a Handler posts to the one queue.
package android.os
object Build {
    object VERSION { @JvmField var SDK_INT: Int = 34 }
    object VERSION_CODES {
        const val TIRAMISU = 33
        const val UPSIDE_DOWN_CAKE = 34
        const val VANILLA_ICE_CREAM = 35
    }
}
class Looper
object SystemClock { @JvmStatic fun elapsedRealtime(): Long = System.nanoTime() / 1_000_000 }
open class Handler(val looper: Looper?) {
    fun post(r: Runnable): Boolean { android.media.Q.post(r); return true }
}
class HandlerThread(val name: String) {
    val looper = Looper()
    var quit = false
    fun start() {}
    fun quitSafely(): Boolean { quit = true; return true }
}
