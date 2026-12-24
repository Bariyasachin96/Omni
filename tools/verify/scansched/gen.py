# Lifts the REAL scan scheduling (owner, 2026-11-19: one scan, in the background,
# its result kept in memory) out of the working tree -- EngineFinder's
# scanIfOwed / engineChanged / applyOrHold / resultApplied / applyHeld / the two
# lifecycle observers, and the service's startupScan / easyVoiceChosen -- into
# Check.kt, driven by Driver.kt. See run.sh.
import os, re, sys
finder, service, driver, out = sys.argv[1:5]

def block_from(t, start):
    j = t.index("{", start); depth = 0
    while True:
        c = t[j]
        if c == "{": depth += 1
        elif c == "}":
            depth -= 1
            if depth == 0: return t[start:j+1]
        elif c == '"':
            j += 1
            while t[j] != '"':
                if t[j] == "\\": j += 1
                j += 1
        j += 1

def line_from(t, start):
    return t[start:t.index("\n", start)]

def lift(t, sig, one_line=False):
    i = t.index(sig)
    return line_from(t, i) if one_line else block_from(t, i)

f = open(finder, encoding="utf-8").read()
s = open(service, encoding="utf-8").read()
parts = [
    lift(f, "    @JvmStatic fun scanOwed()", True),
    lift(f, "    @JvmStatic fun runningScanWillRead(", True),
    lift(f, "    @JvmStatic fun scanIfOwed("),
    lift(f, "    @JvmStatic fun engineChanged("),
    lift(f, "    private fun mayApplyNow()", True),
    lift(f, "    private fun applyOrHold("),
    lift(f, "    private fun resultApplied("),
    lift(f, "    private fun applyHeld()"),
    lift(f, "    private val appScreens = object"),
    lift(f, "    @JvmStatic fun rescanWhenBack()"),
    lift(f, "    @JvmStatic val mainScreen: DefaultLifecycleObserver = object"),
]
body = "\n".join(parts)
body = body.replace("@JvmStatic ", "").replace("private fun", "fun").replace("private val", "val")
body = body.replace("!android.os.Looper.getMainLooper().isCurrentThread", "false")
svc = "\n".join([lift(s, "    private fun startupScan()"), lift(s, "    private fun easyVoiceChosen()")])
svc = svc.replace("private fun", "fun")

NEG = os.environ.get("EV_NEG", "")
muts = {
  # a TTS engine's package change is not numbered
  "nobump": ("finder", "        changeSeq.incrementAndGet()\n        scanIfOwed(ctx, why)", "        scanIfOwed(ctx, why)"),
  # an applied result does not ask for the next scan
  "noreask": ("finder", 'scanIfOwed(ctx, "a change arrived during the last scan")', ""),
  # the end of the service's startup walk asks for nothing
  "nowalkreask": ("svc", 'EngineFinder.scanIfOwed(applicationContext, "the service\'s engines are ready")', ""),
  # the app closing does not apply a held result
  "nostopapply": ("finder", "override fun onStop(owner: LifecycleOwner) { applyHeld() }", "override fun onStop(owner: LifecycleOwner) { }"),
  # a scan starts with nothing owed
  "noowedcheck": ("finder", "        if (!scanOwed()) return\n", ""),
  # a scan starts over a running one
  "norunning": ("finder", "        if (scanRunning) {", "        if (false) {"),
  # a scan starts while the service's walk is still building its clients
  "nowalkcheck": ("finder", "        if (EasyVoiceTtsService.startupWalkPending()) {", "        if (false) {"),
  # a result is applied under whatever screen is in front
  "applyalways": ("finder", "fun mayApplyNow(): Boolean = mainScreenInFront || !appOnScreen()", "fun mayApplyNow(): Boolean = true"),
  # opening the main screen is counted as a change (the old scan on every open)
  "openscans": ("finder", "            val back = rescanOnReturn\n", "            val back = true\n"),
  # AN ENGINE THE SYSTEM SAYS IS GONE IS SCANNED ANYWAY (2026-12-24): the driver's isKnownAbsent is the one place
  # the app's "known gone" answer enters this harness, so making it always false must show up as needless scans.
  "noabsent": ("driver", "fun isKnownAbsent(ctx: Context, pkg: String): Boolean = w.installed[pkg] == false",
               "fun isKnownAbsent(ctx: Context, pkg: String): Boolean = false"),
  # coming back from installing voices is not counted
  "noreturn": ("finder", "            if (back) { rescanOnReturn = false; changeSeq.incrementAndGet() }", "            if (back) { rescanOnReturn = false }"),
}
if NEG:
    where, a, b = muts[NEG]
    if where == "driver":
        pass   # applied to the driver text below, after it is read
    elif where == "finder":
        if a not in body: sys.exit("EV_NEG " + NEG + " changed nothing")
        body = body.replace(a, b, 1)
    else:
        if a not in svc: sys.exit("EV_NEG " + NEG + " changed nothing")
        svc = svc.replace(a, b, 1)

src = open(driver, encoding="utf-8").read()
if NEG and muts[NEG][0] == "driver":
    _a, _b = muts[NEG][1], muts[NEG][2]
    if _a not in src: sys.exit("EV_NEG " + NEG + " changed nothing")
    src = src.replace(_a, _b, 1)
src = src.replace("//FINDER//", body).replace("//SERVICE//", svc)
open(out, "w", encoding="utf-8").write('@file:Suppress("UNUSED_PARAMETER", "UNUSED_VARIABLE", "unused", "NAME_SHADOWING", "CAST_NEVER_SUCCEEDS")\n' + src)
