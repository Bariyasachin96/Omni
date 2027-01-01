// The foreground-service default and the refusal the Advanced screen's switch
// reads (2026-12-24). Svc holds the REAL functions of EasyVoiceTtsService.kt
// (gen.py); everything below Svc is the platform they run on, with the one
// question this proof cares about made askable: does startForeground() succeed?
typealias Context = Any

// THE PLATFORM. Build.VERSION.SDK_INT answers from Fake.sdk, so the default can
// be asked at 35, 36 and 37 without a device; ServiceCompat.startForeground
// refuses exactly when the test says the platform would refuse it.
object Fake {
    var sdk = 37
    var refuse = false
    var started = 0
    // Whether the app's notifications are allowed. notificationsShown() asks this
    // before writing the "its notification is not shown" line.
    var notificationsOn = true
    fun reset() { refuse = false; started = 0; notificationsOn = true }
}
// THE LOGGER, with the app's own signatures (2026-12-25). The lifted functions write
// lines; what they say is not this proof's subject, but that they compile is: a
// signature the app changes has to break here rather than pass silently.
object EasyVoiceLogger {
    const val TAG = "EasyVoice"
    fun debug(tag: String, msg: () -> String) {}
    fun info(tag: String, msg: String) {}
    fun error(tag: String, msg: String) {}
    fun errorWithStack(tag: String, msg: String, e: Throwable) {}
    fun shape(text: CharSequence?): String = ""
}
// Top level, not under androidx: the app's own line names it unqualified and its import
// is not part of what gen.py lifts.
object NotificationManagerCompat {
    fun from(ctx: Any): NotificationManagerCompat = this
    fun areNotificationsEnabled(): Boolean = Fake.notificationsOn
}
object android { object os { object Build { object VERSION { val SDK_INT: Int get() = Fake.sdk } } } }
object ServiceInfo { const val FOREGROUND_SERVICE_TYPE_SPECIAL_USE = 1073741824 }
const val FOREGROUND_NOTIFICATION_ID = 1
object ServiceCompat {
    fun startForeground(svc: Any, id: Int, notification: Any, type: Int) {
        if (Fake.refuse) throw IllegalStateException("ForegroundServiceStartNotAllowedException")
        Fake.started++
    }
}
// WHAT THE SCREEN READS. The real one is a MutableStateFlow; the shape this proof
// needs is one current value that a write is visible in at once.
class Flow(var value: Boolean)
val foregroundRefusedFlow = Flow(false)

var failures = 0
fun expect(name: String, ok: Boolean, detail: String = "") {
    if (ok) println("ok   " + name + (if (detail.isEmpty()) "" else "  " + detail))
    else { failures++; println("FAIL " + name + "  " + detail) }
}

fun main() {
    // THE DEFAULT, BY VERSION. Android 17 is API 37, and it is the version whose
    // rule (an app's own playback is silenced without a foreground service that is
    // not shortService) is the reason the default moves.
    Fake.sdk = 34; expect("F1 below 37 the default is still OFF, as it was", !Svc.notificationDefaultOn(), "sdk=34")
    Fake.sdk = 35; expect("F1 below 37 the default is still OFF, as it was", !Svc.notificationDefaultOn(), "sdk=35")
    Fake.sdk = 36; expect("F1 below 37 the default is still OFF, as it was", !Svc.notificationDefaultOn(), "sdk=36")
    Fake.sdk = 37; expect("F2 Android 17 and above the default is ON", Svc.notificationDefaultOn(), "sdk=37")
    Fake.sdk = 38; expect("F2 Android 17 and above the default is ON", Svc.notificationDefaultOn(), "sdk=38")

    // A REFUSED START IS RECORDED, IN BOTH PLACES. The instance flag is what an
    // utterance checks before retrying; the flow is what the switch draws.
    Fake.sdk = 37; Fake.reset(); Svc.foregroundStarted = false; Svc.foregroundRefused = false; foregroundRefusedFlow.value = false
    Fake.refuse = true
    Svc.startForegroundIfPossible()
    expect("F3 a refused start leaves no foreground and records the refusal",
        !Svc.foregroundStarted && Svc.foregroundRefused && foregroundRefusedFlow.value,
        "started=${Svc.foregroundStarted} refused=${Svc.foregroundRefused} published=${foregroundRefusedFlow.value}")

    // A START THAT SUCCEEDS CLEARS IT, so a switch that went honest cannot stay
    // honest-and-wrong after the platform allows the start again.
    Fake.refuse = false
    Svc.startForegroundIfPossible()
    expect("F4 a start that succeeds clears the record and the published refusal",
        Svc.foregroundStarted && !foregroundRefusedFlow.value,
        "started=${Svc.foregroundStarted} published=${foregroundRefusedFlow.value}")

    // AND THE SCREEN'S OWN START CLEARS IT BEFORE ASKING, which is the line
    // onStartCommand runs for a start that came from a screen (fromScreen).
    Fake.reset(); Svc.foregroundStarted = false; Svc.foregroundRefused = true; foregroundRefusedFlow.value = true
    Svc.foregroundRefused = false; Svc.noteForegroundRefused(false)
    expect("F5 a screen's start clears the refusal before it asks again", !foregroundRefusedFlow.value)
    Fake.refuse = true; Svc.startForegroundIfPossible()
    expect("F5 the refusal comes back if the screen's start is refused too",
        foregroundRefusedFlow.value && Svc.foregroundRefused)
    Fake.refuse = false; Svc.foregroundRefused = false; Svc.noteForegroundRefused(false); Svc.startForegroundIfPossible()
    expect("F5 and it goes again when the platform allows the start",
        !foregroundRefusedFlow.value && Svc.foregroundStarted)

    // THE RECORD IS NOT A ONE-WAY LATCH: published twice the same way is the same
    // value, so nothing downstream can be woken by a refusal that did not change.
    Svc.noteForegroundRefused(false); Svc.noteForegroundRefused(false)
    expect("F6 publishing the same value twice is the same value", !foregroundRefusedFlow.value)

    if (failures == 0) println("ALL FOREGROUND-SWITCH SCENARIOS PASS")
    else { println("FAILURES: " + failures); kotlin.system.exitProcess(1) }
}
