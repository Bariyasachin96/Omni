package android.os

// The two fields IsoCodes.kt reads, on a JVM.
//
// IsoCodes builds every Locale through localeOf(), which asks the platform whether it is new
// enough for Locale.of and otherwise uses the constructor. A JVM has no android.os.Build, so
// without this the port does not compile at all.
//
// SDK_INT IS THE IMAGE THE CAPTURE CAME FROM (API 34, Android 14), not the newest API: the table
// the harness reads was captured there, and the branch the port takes should be the branch that
// image takes. Below BAKLAVA (API 36) localeOf uses the constructor, which is also the path the
// app has run on every phone in service; the two paths are known to build the same Locale
// (tools/verify/toiso3 runs both over every code the app meets).
object Build {
    object VERSION {
        const val SDK_INT = 34
    }
    object VERSION_CODES {
        const val BAKLAVA = 36
    }
}
