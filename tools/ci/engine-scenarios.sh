#!/usr/bin/env bash
# WHAT DOES THE APP DO WHEN GOOGLE'S ENGINE IS TURNED OFF, STOPPED OR GONE?
#
#   tools/ci/engine-scenarios.sh --apk dist/new.apk [--out artifacts]
#
# The owner's report (2026-12-23): "jaise hi main application ko update karta hun
# ... turant Google TTS mar jata hai, vo bind hi nahin ho pata ... system ke jo
# installed TTS hote hain, vo acche se bind nahin ho pa rahe". Four scenarios put
# Google's engine into the four states that report can be about, one at a time, and
# read what Easy Voice persists for each:
#
#   1. google-disabled   the engine is turned OFF before the app ever starts
#   2. google-back       it is turned back ON, and the app must pick it up again
#   3. google-stopped    its process is killed, and the app must still hold it
#   4. google-uninstalled  it is removed for the user, and the app must drop it
#
# THE EVIDENCE IS THE LIST THE APP PERSISTS, read back off the device. Every scan
# writes its whole result to the settings store (scan_memory, a JSON document:
# ScanMemory.encode), so `run-as ... cat files/datastore/easy_voice_settings.preferences_pb`
# answers "which engines does the app believe exist" in the app's own words, after
# a fresh process, from the file rather than from a log line. That is what these
# scenarios assert. The scan's start is a logcat line at E ("Scan: <why>"), which
# is the only scan line this logger always sends to logcat; the scan's finish is
# the persisted list changing, and where the list legitimately does not change the
# script says so instead of claiming a finish it did not see.
#
# WHAT THIS PROVES, AND WHAT IT DOES NOT -- read this before reading a green run.
# A disabled, force-stopped or uninstalled Google engine is a MODEL of the failure
# the owner described, not the failure itself. The phone's own case is Google's
# engine alive, bound, and then refusing every language it used to answer, which is
# Google's closed code: nothing here can make Google refuse a language, so nothing
# here proves or disproves that. What it does prove is the app's half of it -- that
# Easy Voice's list of engines follows the platform's state through each of those
# four transitions, without a scan that never finishes, a crash, or an engine
# quietly lost from the list. Only the owner's phone shows the rest.
#
# THE WORKFLOW THAT RUNS THIS WAS REGISTERED BY A PUSH THAT TOUCHED THIS FILE
# (2026-12-23): the first dispatch of a workflow that has never run answers 404, so
# .github/workflows/engine-scenarios.yml carries a path-scoped push trigger for this
# one file until that trigger is removed again.
#
# NOTHING HERE BUILDS ANYTHING, WRITES A KEY OR PUBLISHES. It drives adb against an
# already-installed debug APK and writes its evidence under --out.
set -u

APK=""
OUT="engine-scenarios"
while [ $# -gt 0 ]; do
  case "$1" in
    --apk) APK=${2:-}; shift 2 ;;
    --out) OUT=${2:-}; shift 2 ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
done
[ -f "$APK" ] || { echo "no APK at '$APK'" >&2; exit 2; }
mkdir -p "$OUT"

PKG=com.sachinbaria.easyvoice
GOOGLE=com.google.android.tts
TALKBACK_PKG=com.google.android.marvin.talkback
TALKBACK=$TALKBACK_PKG/com.google.android.marvin.talkback.TalkBackService
# WHERE THE APP KEEPS ITS SETTINGS, AND SO ITS SCAN'S RESULT. Jetpack DataStore's
# own delegate makes this file (LangStore.settingsStore), and scan_memory is one
# string in it -- the whole scan as JSON.
PREFS=files/datastore/easy_voice_settings.preferences_pb

say() { printf '%s\n' "$*"; }
fails=""
notes=""

# ---- the device ------------------------------------------------------------
adb wait-for-device
n=0
until [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ]; do
  n=$((n + 1)); [ "$n" -gt 120 ] && { echo "the emulator never finished booting" >&2; exit 1; }
  sleep 2
done
adb shell settings put global window_animation_scale 0 >/dev/null 2>&1 || true

# THE ENGINES THE PLATFORM ITSELF LISTS, never a hardcoded set: the image decides
# what is on it. `cmd package` first (API 24+) and `pm` as the fallback, the same
# two the update-bind harness asks.
engines_now() {
  local out
  out=$(adb shell cmd package query-services -a android.intent.action.TTS_SERVICE 2>/dev/null |
        grep -oE 'packageName=[^ ]+' | cut -d= -f2 | sort -u)
  if [ -z "$out" ]; then
    out=$(adb shell pm query-services -a android.intent.action.TTS_SERVICE 2>/dev/null |
          grep -oE 'packageName=[^ ]+' | cut -d= -f2 | sort -u)
  fi
  printf '%s\n' "$out"
}

# ---- the app's own list, off the device ------------------------------------
# A MISSING FILE IS AN ANSWER TOO: before the app has ever scanned there is no
# settings file, and that is different from a file this script could not read.
mem_read() {
  adb shell run-as "$PKG" cat "$PREFS" 2>/dev/null > "$1"
}
# The engine packages out of scan_memory's JSON, one per line, sorted. The JSON is
# a string inside DataStore's protobuf, so it is grepped out of the bytes (-a) by
# its own key rather than parsed: this is the app's text, not a re-encoding of it.
mem_engines() {
  grep -a -o '"engines":\[[^]]*\]' "$1" 2>/dev/null |
    sed 's/^"engines":\[//; s/\]$//' | tr ',' '\n' | tr -d '"' |
    sed 's/^ *//; s/ *$//' | sed '/^$/d' | sort -u
}
mem_stat() { adb shell run-as "$PKG" stat -c '%s %Y' "$PREFS" 2>/dev/null | tr -d '\r'; }

# ---- one scenario's shared steps ------------------------------------------
# A FRESH PROCESS EVERY TIME. The scan is owed at every process start
# (EngineFinder.changeSeq starts at 1 with nothing covered), so a force-stop and a
# start is what guarantees a scan rather than the app reusing its memory.
app_stop() { adb shell am force-stop "$PKG" >/dev/null 2>&1 || true; }
app_launch() {
  adb shell settings put secure tts_default_synth "$PKG" >/dev/null 2>&1 || true
  adb shell am start -n "$PKG/.MainActivity" >/dev/null 2>&1 || true
}
# TalkBack is what binds the default engine on this image; without it the app's TTS
# service may never start and no scan is ever owed.
talkback_on() {
  adb shell settings put secure enabled_accessibility_services "$TALKBACK" >/dev/null 2>&1 || true
  adb shell settings put secure accessibility_enabled 1 >/dev/null 2>&1 || true
}

# Wait for the app to ASK for a scan. "Scan: <why>" is logged at E, so it reaches
# logcat whether or not the owner has logging on. Returns non-zero if no scan was
# asked for inside the window: that is a finding about the build, not a slow run.
wait_scan_started() {
  local limit=$1 waited=0
  while [ "$waited" -lt "$limit" ]; do
    if adb logcat -d -s EasyVoice:E 2>/dev/null | grep -q 'Scan: '; then return 0; fi
    sleep 2; waited=$((waited + 2))
  done
  return 1
}
# Wait for the persisted list to be REWRITTEN. A scan always writes in a process
# that has saved nothing yet (lastSavedMemory is per process), so a fresh process
# that scanned changes this; a run where it does not is reported rather than
# assumed either way.
wait_list_rewritten() {
  local before=$1 limit=$2 waited=0 now
  while [ "$waited" -lt "$limit" ]; do
    now=$(mem_stat)
    if [ -n "$now" ] && [ "$now" != "$before" ]; then return 0; fi
    sleep 2; waited=$((waited + 2))
  done
  return 1
}

# A CRASH IS NOT A SCENARIO RESULT. Anything the app logged as fatal in this window
# is caught here, so a scenario cannot pass on a list that a dead process left behind.
no_crash() {
  local name=$1
  if adb logcat -d 2>/dev/null | grep -qE "FATAL EXCEPTION.*$PKG|Process: $PKG"; then
    cp /dev/null "$OUT/crash-$name.txt" 2>/dev/null || true
    adb logcat -d > "$OUT/crash-$name.txt" 2>/dev/null || true
    fails="$fails $name-crashed;"
  fi
  if [ -z "$(adb shell pidof "$PKG" 2>/dev/null | tr -d '\r')" ]; then
    notes="$notes $name-the-app-process-is-not-running-after-the-window;"
  fi
}

# Compare what the app persisted with what the platform lists. `want` is a sorted
# list of packages, one per line; `got_file` is the settings file just read.
assert_set() {
  local name=$1 want=$2 got_file=$3
  local got
  got=$(mem_engines "$got_file")
  say "  the app persisted:"
  if [ -z "$got" ]; then say "    (none)"; else printf '%s\n' "$got" | sed 's/^/    /'; fi
  say "  the platform lists:"
  if [ -z "$want" ]; then say "    (none)"; else printf '%s\n' "$want" | sed 's/^/    /'; fi
  local missing extra
  missing=$(comm -23 <(printf '%s\n' "$want" | sed '/^$/d' | sort -u) <(printf '%s\n' "$got" | sort -u))
  extra=$(comm -13 <(printf '%s\n' "$want" | sed '/^$/d' | sort -u) <(printf '%s\n' "$got" | sort -u))
  if [ -n "$missing" ]; then
    say "  MISSING from the app's list: $missing"
    fails="$fails $name-missing:$(printf '%s' "$missing" | tr '\n' ',');"
  fi
  if [ -n "$extra" ]; then
    say "  NOT ON THE PLATFORM but in the app's list: $extra"
    fails="$fails $name-extra:$(printf '%s' "$extra" | tr '\n' ',');"
  fi
  [ -z "$missing" ] && [ -z "$extra" ] && say "  the two sets agree"
}

# THE PLATFORM'S SET MINUS OURS: the app never lists itself (isSelfEngine), and the
# engine it is itself is not one it can bind. Everything else the platform lists is
# what the scan is expected to have read.
platform_set() { engines_now | tr -d '\r' | grep -vx "$PKG" || true; }

# ---- 0. the image can run these scenarios at all --------------------------
have_google=$(adb shell pm list packages "$GOOGLE" 2>/dev/null | tr -d '\r')
have_talkback=$(adb shell pm list packages "$TALKBACK_PKG" 2>/dev/null | tr -d '\r')
if [ -z "$have_google" ] || [ -z "$have_talkback" ]; then
  say "RESULT: RED -- this image cannot run these scenarios:"
  [ -z "$have_google" ] && say "        no $GOOGLE on it"
  [ -z "$have_talkback" ] && say "        no TalkBack on it, so nothing binds the default engine"
  say "        (image contents, not the build under test: use api-level 34, target google_apis)"
  exit 1
fi

say "install the build under test: $APK"
adb uninstall "$PKG" >/dev/null 2>&1 || true
adb install -r -t "$APK" || { echo "the APK did not install" >&2; exit 1; }
talkback_on
# One launch before the scenarios so the app has a list at all, and so its own TTS
# service is registered with the system.
app_launch
say "first launch done; letting the first scan finish (60 s)"
sleep 60

# ==========================================================================
# 1. THE ENGINE IS TURNED OFF BEFORE THE APP EVER SCANS IT
# ==========================================================================
say ""
say "== 1. google-disabled: the engine is off, so the app must not list it"
scenario_failed_before=$fails
adb shell pm clear "$PKG" >/dev/null 2>&1 || true
adb shell pm disable-user --user 0 "$GOOGLE" >/dev/null 2>&1 || true
if adb shell pm list packages -d 2>/dev/null | tr -d '\r' | grep -qx "package:$GOOGLE"; then
  say "  setup: $GOOGLE is disabled for the user"
else
  say "  setup FAILED: the platform did not report $GOOGLE as disabled, so this scenario would prove nothing"
  fails="$fails google-disabled-could-not-disable-the-engine;"
fi
adb logcat -c || true
before=$(mem_stat)
app_stop
app_launch
if wait_scan_started 120; then say "  the app asked for a scan"; else say "  the app never asked for a scan in 120 s"; fails="$fails google-disabled-no-scan-started;"; fi
if wait_list_rewritten "$before" 240; then say "  the scan's list was written"; else say "  the persisted list was not rewritten in 240 s (a scan that never finished looks like this)"; fails="$fails google-disabled-list-not-written;"; fi
mem_read "$OUT/memory-1-disabled.pb"
say "  Google in the persisted list: $(mem_engines "$OUT/memory-1-disabled.pb" | grep -cx "$GOOGLE" || true)"
if mem_engines "$OUT/memory-1-disabled.pb" | grep -qx "$GOOGLE"; then
  say "  FAIL: the app lists an engine that is turned off"
  fails="$fails google-disabled-still-listed;"
fi
assert_set google-disabled "$(platform_set)" "$OUT/memory-1-disabled.pb"
no_crash google-disabled

# ==========================================================================
# 2. THE ENGINE IS TURNED BACK ON, AND THE APP MUST PICK IT UP AGAIN
# ==========================================================================
say ""
say "== 2. google-back: the engine is on again, so the app must list it again"
adb shell pm enable "$GOOGLE" >/dev/null 2>&1 || true
sleep 3
if engines_now | tr -d '\r' | grep -qx "$GOOGLE"; then
  say "  setup: the platform lists $GOOGLE again"
else
  say "  setup FAILED: the platform still does not list $GOOGLE after enabling it"
  fails="$fails google-back-could-not-enable-the-engine;"
fi
adb logcat -c || true
before=$(mem_stat)
app_stop
app_launch
if wait_scan_started 120; then say "  the app asked for a scan"; else say "  the app never asked for a scan in 120 s"; fails="$fails google-back-no-scan-started;"; fi
if wait_list_rewritten "$before" 240; then say "  the scan's list was written"; else say "  the persisted list was not rewritten in 240 s"; fails="$fails google-back-list-not-written;"; fi
mem_read "$OUT/memory-2-back.pb"
if mem_engines "$OUT/memory-2-back.pb" | grep -qx "$GOOGLE"; then
  say "  the app lists $GOOGLE again"
else
  say "  FAIL: the app does not list an engine the platform lists -- this is the owner's symptom"
  fails="$fails google-back-not-listed-again;"
fi
assert_set google-back "$(platform_set)" "$OUT/memory-2-back.pb"
no_crash google-back

# ==========================================================================
# 3. THE ENGINE'S PROCESS IS KILLED, AND THE APP MUST STILL HOLD IT
# ==========================================================================
say ""
say "== 3. google-stopped: the engine's process is killed under the app"
adb shell am force-stop "$GOOGLE" >/dev/null 2>&1 || true
say "  $GOOGLE force-stopped; it is still installed, so the app must keep it"
adb logcat -c || true
before=$(mem_stat)
app_stop
app_launch
if wait_scan_started 120; then say "  the app asked for a scan"; else say "  the app never asked for a scan in 120 s"; fails="$fails google-stopped-no-scan-started;"; fi
if wait_list_rewritten "$before" 240; then say "  the scan's list was written"; else notes="$notes google-stopped-the-list-did-not-change-so-a-finish-was-not-observed;"; fi
mem_read "$OUT/memory-3-stopped.pb"
if mem_engines "$OUT/memory-3-stopped.pb" | grep -qx "$GOOGLE"; then
  say "  the app still lists $GOOGLE after its process died"
else
  say "  FAIL: a killed-but-installed engine was dropped from the list"
  fails="$fails google-stopped-dropped-from-the-list;"
fi
# THE KEEP-ALIVE IS THE APP'S OTHER HALF: it starts the engine's service so the
# engine stays alive between utterances. A list that still names the engine but a
# service nothing started is the state the owner reported ("bind hi nahin ho pata").
adb shell dumpsys activity services "$GOOGLE" > "$OUT/dumpsys-3-stopped.txt" 2>/dev/null || true
if grep -q 'startRequested=true' "$OUT/dumpsys-3-stopped.txt" 2>/dev/null; then
  say "  the engine's service is started again (startRequested=true): the keep-alive reached it"
elif [ -s "$OUT/dumpsys-3-stopped.txt" ]; then
  say "  NOTE: the engine's service is present but not started in this sample; the keep-alive is what should start it"
  notes="$notes google-stopped-the-engine-service-was-not-started-in-this-sample;"
else
  say "  the dumpsys read came back empty; the service state is unknown, not proven either way"
  notes="$notes google-stopped-the-dumpsys-read-was-empty;"
fi
assert_set google-stopped "$(platform_set)" "$OUT/memory-3-stopped.pb"
no_crash google-stopped

# ==========================================================================
# 4. THE ENGINE IS REMOVED FOR THE USER, AND THE APP MUST DROP IT
# ==========================================================================
say ""
say "== 4. google-uninstalled: the engine is gone, and the app must drop it"
adb shell pm uninstall --user 0 "$GOOGLE" >/dev/null 2>&1 || true
sleep 3
if engines_now | tr -d '\r' | grep -qx "$GOOGLE"; then
  say "  setup FAILED: the platform still lists $GOOGLE after uninstalling it for the user"
  fails="$fails google-uninstalled-could-not-uninstall-the-engine;"
else
  say "  setup: the platform no longer lists $GOOGLE"
fi
adb logcat -c || true
before=$(mem_stat)
app_stop
app_launch
if wait_scan_started 120; then say "  the app asked for a scan"; else say "  the app never asked for a scan in 120 s"; fails="$fails google-uninstalled-no-scan-started;"; fi
if wait_list_rewritten "$before" 240; then say "  the scan's list was written"; else say "  the persisted list was not rewritten in 240 s"; fails="$fails google-uninstalled-list-not-written;"; fi
mem_read "$OUT/memory-4-uninstalled.pb"
if mem_engines "$OUT/memory-4-uninstalled.pb" | grep -qx "$GOOGLE"; then
  say "  FAIL: the app still lists an engine that is not installed"
  fails="$fails google-uninstalled-still-listed;"
else
  say "  the app dropped $GOOGLE"
fi
assert_set google-uninstalled "$(platform_set)" "$OUT/memory-4-uninstalled.pb"
no_crash google-uninstalled
# PUT THE IMAGE BACK, so a later run of anything else on this device starts from the
# image it expects. Failure here is recorded, not fatal to the verdict.
adb shell pm install-existing --user 0 "$GOOGLE" >/dev/null 2>&1 || true
if engines_now | tr -d '\r' | grep -qx "$GOOGLE"; then
  say "  cleanup: $GOOGLE is installed again"
else
  say "  cleanup: $GOOGLE did not come back on this device (it is gone for this run only)"
  notes="$notes the-engine-could-not-be-reinstalled-after-the-run;"
fi

# ---- the verdict -----------------------------------------------------------
adb logcat -d -s EasyVoice:E > "$OUT/logcat-easyvoice.txt" 2>/dev/null || true
say ""
if [ -n "$fails" ]; then
  say "RESULT: RED"
  say "  failed:$fails"
  [ -n "$notes" ] && say "  notes:$notes"
  say "  evidence is under $OUT/"
  exit 1
fi
say "RESULT: GREEN -- in all four states the app's persisted engine list matched the"
say "  platform's, no scan went unfinished inside its window, and the app did not crash."
say "  WHAT THIS DOES NOT PROVE: a disabled, force-stopped or uninstalled engine is a"
say "  model of the owner's failure, not the failure. Google coming back and refusing"
say "  every language is Google's own code; only his phone shows that."
[ -n "$notes" ] && say "  notes:$notes"
say "  evidence is under $OUT/"
