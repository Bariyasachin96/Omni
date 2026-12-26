package android.os

// The two fields IsoCodes.kt reads, on a JVM.
//
// IsoCodes builds every Locale through localeOf(), which asks the platform whether it is new
// enough for Locale.of and otherwise uses the constructor. A JVM has no android.os.Build, so
// without this the port does not compile at all.
//
// SDK_INT IS 34, NOT THE NEWEST API, and that is a choice about what compiles: below BAKLAVA
// (API 36) localeOf uses `new Locale(language, country, variant)`, which every JDK has, instead of
// Locale.of, which needs Java 19. The two branches build the same Locale for every code the app
// meets (tools/verify/toiso3 runs both over all of them), so this harness asks the app's own
// IsoCodes for its answers without needing a newer JDK than the harness layer states.
object Build {
    object VERSION {
        const val SDK_INT = 34
    }
    object VERSION_CODES {
        const val BAKLAVA = 36
    }
}
