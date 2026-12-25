# Lifts the two REAL foreground-service decisions out of EasyVoiceTtsService.kt
# into Check.kt (2026-12-24):
#   notificationDefaultOn      the default the "Show persistent notification"
#                              setting is read with when nothing is stored
#   startForegroundIfPossible  the start, and what a refusal records
#   noteForegroundRefused      the refusal published to the screen
# Everything they touch that is the platform's is the Driver's: Build.VERSION,
# ServiceCompat, ServiceInfo and the notification builder.
import re, sys, os
svc, driver, out = sys.argv[1:4]

def fun(text, name):
    m = re.search(r"^[ \t]*(?:@JvmStatic[ \t]+)?(?:private )?fun " + name + r"\(", text, re.M)
    if not m: sys.exit("no fun " + name + " in " + svc)
    i = text.index("fun " + name + "(", m.start())
    head = text[i:text.index("\n", i)]
    if "{" not in head and "=" in head:
        return text[i:text.index("\n", i)]
    j = text.index("{", i); depth = 0
    while True:
        c = text[j]
        if c == "{": depth += 1
        elif c == "}":
            depth -= 1
            if depth == 0: return text[i:j+1]
        elif c == '"':
            j += 1
            while text[j] != '"':
                if text[j] == "\\": j += 1
                j += 1
        j += 1

text = open(svc, encoding="utf-8").read()
default = fun(text, "notificationDefaultOn")
start = fun(text, "startForegroundIfPossible")
# THE LOG LINE THE START WRITES WHEN THE NOTIFICATION IS OFF (2026-12-25): the app
# asks notificationsShown() before saying so, and a lifted function that calls a
# member which is not lifted does not compile. So the helper is lifted with it, and
# the Driver stubs the platform call underneath (NotificationManagerCompat).
shown = fun(text, "notificationsShown")
note = fun(text, "noteForegroundRefused")

# EV_NEG=nodefault: the default the app shipped before 2026-12-24, OFF on every
# version. The SDK 37 case below must then fail, which is what proves this proof
# is looking at the default and not at its own expectation.
if os.environ.get("EV_NEG") == "nodefault":
    assert "SDK_INT >= 37" in default, default
    default = default.replace("android.os.Build.VERSION.SDK_INT >= 37", "false")

drv = open(driver, encoding="utf-8").read()
with open(out, "w", encoding="utf-8") as f:
    f.write('@file:Suppress("UNUSED_PARAMETER", "UNUSED_VARIABLE", "unused")\n')
    f.write("object Svc {\n")
    f.write("    @Volatile var foregroundStarted = false\n")
    f.write("    @Volatile var foregroundRefused = false\n")
    f.write("    fun isForegroundActive(): Boolean = foregroundStarted\n")
    f.write("    fun createNotificationChannel() {}\n")
    f.write("    fun buildNotification(): Any = Any()\n")
    for body in (start, shown, note, default):
        f.write("\n".join("    " + l for l in body.split("\n")) + "\n")
    f.write("}\n")
    f.write(drv)
