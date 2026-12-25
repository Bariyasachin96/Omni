#!/usr/bin/env python3
"""THE SERVICE SIDE OF THE 340 ms MEASUREMENT (2026-12-25).

Inserts one logcat line per phase into the app source ON THE CI RUNNER, so the
measurement never becomes a change to the app: the files under app/src/main in
this branch are byte-identical to 29a907a6, and the patched copy exists only in
the runner's checkout. The workflow runs this before Gradle builds.

Every mark is `android.util.Log.i("EasyVoice", "LAT|<phase>|<elapsedRealtimeNanos>")`
and is emitted on the thread that is running that phase, so a reader subtracts
two marks and gets the time between them. Fully-qualified names, no imports, so
the insertion cannot collide with an existing import list.

EVERY ANCHOR MUST APPEAR EXACTLY ONCE. If one does not, this exits non-zero and
the job stops before the build: a patch that silently moved would measure the
wrong lines.
"""
import sys
import pathlib

SERVICE = "app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt"
PORTDIRECT = "app/src/main/java/com/sachinbaria/easyvoice/PortDirect.kt"

# (file, anchor, "before"|"after", phase, indent)
PATCHES = [
    (SERVICE, "    override fun onCreate() {", "after", "svc|onCreate-entry", 8),
    (SERVICE, "            val cld2Loaded = Cld2Bridge.ensureLoaded()", "before", "svc|cld2-load-start", 12),
    (SERVICE, '            EasyVoiceLogger.info(EasyVoiceLogger.TAG, "CLD2 " + (if (cld2Loaded) "loaded" else "NOT loaded") + " at start")', "after", "svc|cld2-load-end", 12),
    (SERVICE, "        initDone = true", "before", "svc|detector-checks-end", 8),
    (SERVICE, '        try { initAllEngines() } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "initAllEngines failed: " + ex.toString()) }', "before", "svc|initAllEngines-start", 8),
    (SERVICE, '        try { preloadInAppVoices() } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "In-app voices preload failed: " + ex.toString()) }', "before", "svc|preloadInAppVoices-start", 8),
    (SERVICE, '        try { watchDefaultEngine() } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "watching the preferred engine failed: " + ex.toString()) }', "before", "svc|watchDefaultEngine-start", 8),
    (SERVICE, '        try { logRecentExits() } catch (ex: Throwable) { EasyVoiceLogger.error(EasyVoiceLogger.TAG, "exit reasons failed: " + ex.toString()) }', "before", "svc|logRecentExits-start", 8),
    (SERVICE, '        keepStarted("service created")', "after", "svc|onCreate-exit", 8),
    (SERVICE, "    override fun onSynthesizeText(request: SynthesisRequest?, callback: SynthesisCallback?) {", "after", "svc|onSynthesizeText-entry", 8),
    (PORTDIRECT, '        guard("processDirect", { native(text) }) {', "after", "port|records-entry", 12),
]


def line_for(phase: str, indent: int) -> str:
    return (
        " " * indent
        + 'android.util.Log.i("EasyVoice", "LAT|' + phase
        + '|" + android.os.SystemClock.elapsedRealtimeNanos())'
        + "\n"
    )


def main() -> int:
    root = pathlib.Path(".")
    failed = False
    for path, anchor, where, phase, indent in PATCHES:
        f = root / path
        text = f.read_text()
        count = text.count(anchor + "\n")
        if count != 1:
            print("latency-patch: %s: anchor appears %d times, expected 1: %r" % (path, count, anchor), file=sys.stderr)
            failed = True
            continue
        ins = line_for(phase, indent)
        if where == "after":
            text = text.replace(anchor + "\n", anchor + "\n" + ins, 1)
        else:
            text = text.replace(anchor + "\n", ins + anchor + "\n", 1)
        f.write_text(text)
        print("latency-patch: %s: %s (%s)" % (path, phase, where))
    if failed:
        return 1
    print("latency-patch: %d marks inserted" % len(PATCHES))
    return 0


if __name__ == "__main__":
    sys.exit(main())
