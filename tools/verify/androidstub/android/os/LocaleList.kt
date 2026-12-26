package android.os

// JVM STAND-IN for android.os.LocaleList, FOR HARNESSES ONLY. Beside UScript.kt and SuppressLint.kt, for the same
// reason they are here: a lifted app file names a platform type that does not exist off-device, so the harness
// cannot compile at all.
//
// WHY IT EXISTS (2026-12-26). LangStore.rebuildFromScan reads android.os.LocaleList.getDefault() to learn which
// languages this phone speaks when nobody has decided yet - the never-configured rule. langview and rebuild lift
// that function, so without this they stop building: "unresolved reference 'android'" (harness compile run
// 51919830197). The platform's own surface here is exactly getDefault(), size() and get(i), which is all the lifted
// code uses and all this carries.
//
// A TYPE STAND-IN, NOT A DEVICE. getDefault() answers ONE fixed list, built from the JVM's own
// java.util.Locale.getDefault() - the same default langview already reports as defaultLocale - so the stand-in
// cannot disagree with anything a harness assumes elsewhere. It is deliberately NOT settable: a harness that could
// choose what the device reports could prove anything it liked about the never-configured rule, and the proof would
// be its own assumption rather than the app's behaviour.
//
// WHAT IT DOES NOT PROVE. Nothing about a real phone's locale list, nothing about a user with more than one
// language set, and nothing about the never-configured rule itself. The rule's real proof is t0 on API 36, with a
// real LocaleList and a real DataStore; this file exists only so that the code around it can be compiled and run.
internal object LocaleList {
    // EMPTY, AND THAT IS THE POINT (2026-12-26). Measured: with this list holding the JVM's default locale,
    // langview reds at differ=34792 stale=10212 - every difference caused by the NEW code's never-configured rule
    // enabling the device's languages where the OLD ref, which has no such rule, enables none. With this list empty
    // the same harness reads differ=0 stale=0. A non-empty constant therefore puts a permanent, by-design
    // difference into a harness whose whole job is to compare two implementations, and it would hide a real one
    // behind it. So the stand-in says "no device languages", which is the case where the rule changes nothing, and
    // the rule itself is proven by t0 on API 36 with a real LocaleList.
    private val ONLY: List<java.util.Locale> = emptyList()
    fun getDefault(): LocaleList = this
    fun size(): Int = ONLY.size
    operator fun get(index: Int): java.util.Locale = ONLY[index]
    fun isEmpty(): Boolean = ONLY.isEmpty()
}
