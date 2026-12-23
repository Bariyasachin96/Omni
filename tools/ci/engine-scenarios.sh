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
#   5. no-engines        the platform lists NO engine at all, and the app must survive
#
# and, when --stub names the test-only stub engine (testttsengine/, built for this
# job), the two states no real engine on the image can be put into:
#
#   6. stub-empty        its init succeeds and it reports NO VOICES (J-22)
#   7. stub-slow         its init never answers, and the app must name that silence
#                        rather than wait for ever (J-21)
#   8. stub-mid-update   it is updated in place while the app holds it, the app's
#                        process is killed, and the engine must still be there after
#                        the restart (the device test J-12 owes)
#   9. stub-uninstalled  it is removed while the app is waiting on it (J-21)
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
STUB_APK=""
OUT="engine-scenarios"
while [ $# -gt 0 ]; do
  case "$1" in
    --apk) APK=${2:-}; shift 2 ;;
    --stub) STUB_APK=${2:-}; shift 2 ;;
    --out) OUT=${2:-}; shift 2 ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
done
[ -f "$APK" ] || { echo "no APK at '$APK'" >&2; exit 2; }
mkdir -p "$OUT"

PKG=com.sachinbaria.easyvoice
GOOGLE=com.google.android.tts
# THE TEST-ONLY STUB ENGINE (testttsengine/). It is not part of Easy Voice: its own
# application, no release variant, and tools/check/stub-engine-absent.sh proves it is
# in no published artifact. Here it is installed on the emulator and told what to do
# through one word in its private files/mode.
STUB=com.sachinbaria.easyvoice.testonly.stubengine
TALKBACK_PKG=com.google.android.marvin.talkback
TALKBACK=$TALKBACK_PKG/com.google.android.marvin.talkback.TalkBackService
# WHERE THE APP KEEPS ITS SETTINGS, AND SO ITS SCAN'S RESULT. Jetpack DataStore's
# own delegate makes this file (LangStore.settingsStore), and scan_memory is one
# string in it -- the whole scan as JSON.
PREFS=files/datastore/easy_voice_settings.preferences_pb

say() { printf '%s\n' "$*"; }
# THE STUB'S CHAIN, PROVED RATHER THAN ASSUMED (2026-12-23). "The app does not list the stub engine" and "the
# stub was never installed" look identical from outside, and no run has ever separated them. Four facts, in
# order, each a command's own answer: the app is installed, the stub is installed, the platform lists the stub
# as a TTS engine, and the app's own persisted list has it. If the first three are yes and the last is no, that
# is the defect the owner reported; if the stub is not installed, nothing about the app has been tested.
stub_chain() {
  local app_inst stub_inst pm_n last app_n
  app_inst=$(adb shell pm path "$PKG" 2>/dev/null | tr -d '\r' | head -1)
  stub_inst=$(adb shell pm path "$STUB" 2>/dev/null | tr -d '\r' | head -1)
  pm_n=$(engines_now | grep -cx "$STUB" 2>/dev/null || true)
  last=$(ls -1t "$OUT"/memory-*.pb 2>/dev/null | head -1)
  app_n=0
  [ -n "$last" ] && app_n=$(mem_engines "$last" | grep -cx "$STUB" 2>/dev/null || true)
  printf 'app-installed[%s] stub-installed[%s] platform-lists-stub[%s] app-lists-stub[%s]' \
    "$([ -n "$app_inst" ] && echo yes || echo no)" \
    "$([ -n "$stub_inst" ] && echo yes || echo no)" "${pm_n:-0}" "${app_n:-0}"
}
# THE LAST WORDS BEFORE IT WENT (2026-12-23). A process that vanishes with no FATAL still leaves something in
# logcat - a lowmemorykiller line, an ANR, a native abort - and the artifacts that hold it need admin rights to
# download, so the next run is the only cheap chance to catch it. Thirty lines is what an annotation carries.
tail_log() {
  local name=$1 f="$OUT/logcat-$1.txt"
  if [ -s "$f" ]; then tail -30 "$f" | tr -s '\n\t' '  '
  else adb logcat -d 2>/dev/null | tail -30 | tr -s '\n\t' '  '; fi
}
fails=""
notes=""
# WHY, PER FAILURE, not just WHICH (2026-12-23). The token list says a scenario lost; the two facts that
# say what to do about it are what am start answered and the first crash line. Both go in the annotation,
# because the artifacts that hold them need admin rights to download.
details=""
# What the last am start answered, so a failed launch can be quoted rather than guessed.
LAUNCH_SAID=""
# The pid that survived its own force-stop, if any (2026-12-23).
LAUNCH_SURVIVED=""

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
  app_stop
  # THE PID IS OBSERVED, NOT CAUSED (2026-12-23). Two runs died on the same inference: this function used to
  # assume that its own `am start` produced the process, so when the platform re-bound the engine it had just
  # been told is the default synth - restarting the app between the force-stop and the start - `am start`
  # answered "delivered to currently running top-most instance" and the scenario was called a launch failure
  # even though a genuinely cold process was already there. A cold process is a NEW pid, whoever started it.
  # So: stop, ask for the activity, then wait for a pid that is not the previous scenario's. Its own answer is
  # still recorded and printed, but it is evidence, not the assertion.
  local out
  out=$(adb shell am start -n "$PKG/.MainActivity" 2>&1 | tr -d '\r' | head -2)
  LAUNCH_SAID=$(printf '%s' "$out" | tr '\n' ' ')
  say "  launch: $LAUNCH_SAID"
  local pid="" i
  for i in $(seq 1 60); do
    pid=$(adb shell pidof "$PKG" 2>/dev/null | tr -d '\r' | awk '{print $1}')
    [ -n "$pid" ] && [ "$pid" != "${LAST_PID:-}" ] && break
    sleep 0.5
  done
  LAUNCH_REUSED=0
  if [ -z "$pid" ]; then
    LAUNCH_SURVIVED=""
    say "  the app's pid: none (no process appeared in 30 s)"
  elif [ "$pid" = "${LAST_PID:-}" ]; then
    # THE PROCESS NEVER CHANGED: that is its own fault, named -launch-not-cold, not a launch that produced
    # nothing. The two have different fixes and a scenario must not report the wrong one.
    LAUNCH_SURVIVED=$pid
    LAUNCH_REUSED=1
    say "  the app's pid: $pid (SAME AS THE PREVIOUS SCENARIO: the process never changed)"
  else
    LAUNCH_SURVIVED=""
    say "  the app's pid: $pid (new)$( [ -n "${LAST_PID:-}" ] && printf ' (was %s)' "$LAST_PID")"
  fi
  LAST_PID=$pid
}
# EVERY SCENARIO KEEPS THE DEVICE'S LOG (2026-12-23). Without it a run says "the app
# never asked for a scan" and nothing about why; with it the crash, the ANR or the
# permission refusal is in the artifact. -b all so a crash buffer counts.
dump_logcat() {
  local name=$1
  adb logcat -d -b all > "$OUT/logcat-$name.txt" 2>/dev/null || true
  if grep -qE "FATAL EXCEPTION|Process: $PKG" "$OUT/logcat-$name.txt" 2>/dev/null; then
    say "  THE APP CRASHED in this window:"
    grep -A6 -m1 "FATAL EXCEPTION" "$OUT/logcat-$name.txt" | sed 's/^/    /'
  fi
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
    details="$details $name:crashed[$(grep -m1 -A2 "FATAL EXCEPTION" "$OUT/crash-$name.txt" 2>/dev/null | tr -s "\n\t" "  ")]"
  fi
  if [ -z "$(adb shell pidof "$PKG" 2>/dev/null | tr -d '\r')" ]; then
    notes="$notes $name-the-app-process-is-not-running-after-the-window;"
    details="$details $name:process-gone-last-log[$(tail_log "$name")]"
  fi
}

# WHICH SILENCE WAS IT (2026-12-23). "the app never asked for a scan" is three different
# findings with three different fixes: the launch failed, the app started and died, or it
# started and stayed alive without scanning. The first run could not tell them apart
# because it threw am start's answer away and kept no log; this asks the device at the
# moment of the failure and puts the answer in the failure's own name.
scan_failure() {
  local name=$1 pid
  pid=$(adb shell pidof "$PKG" 2>/dev/null | tr -d '\r')
  if [ -n "$pid" ]; then
    say "  DIAGNOSIS: the app is running (pid $pid) and never asked for a scan in the window"
    say "             -- the app deciding not to scan, not a launch failure or a crash."
    fails="$fails $name-no-scan-although-running;"
    return
  fi
  if grep -qE "FATAL EXCEPTION|Process: $PKG" "$OUT/logcat-$name.txt" 2>/dev/null; then
    say "  DIAGNOSIS: the app started and DIED -- the crash is in logcat-$name.txt:"
    grep -A6 -m1 "FATAL EXCEPTION" "$OUT/logcat-$name.txt" | sed 's/^/             /'
    fails="$fails $name-died-after-launch;"
    details="$details $name:died-last-log[$(tail_log "$name")]"
    return
  fi
  if [ -n "${LAUNCH_SURVIVED:-}" ]; then
    say "  DIAGNOSIS: the process ($LAUNCH_SURVIVED) survived its own force-stop, so this launch was never cold."
    fails="$fails $name-launch-not-cold;"
    details="$details $name:survived-force-stop[$LAUNCH_SURVIVED]"
    return
  fi
  say "  DIAGNOSIS: no app process and no crash for it -- the LAUNCH failed."
  if [ "${LAUNCH_REUSED:-0}" = 1 ]; then
    say "             and the launch reattached to the previous scenario's process, so no scan was ever owed."
  fi
  say "             am start said: $LAUNCH_SAID"
  fails="$fails $name-launch-failed;"
  details="$details $name:am-start-said[$LAUNCH_SAID]"
}

# THE STUB ENGINE'S MODE, one word in its private files/mode (testttsengine/README.md).
stub_mode() {
  printf '%s' "$1" | adb shell run-as "$STUB" sh -c 'mkdir -p files; cat > files/mode' >/dev/null 2>&1 || true
  adb shell run-as "$STUB" cat files/mode 2>/dev/null | tr -d '\r'
}
# Look for a line in logcat for up to N seconds. Only E and I reach logcat (the logger
# sends nothing else there), and the lines these scenarios look for are E.
wait_log_line() {
  local pattern=$1 limit=$2 waited=0
  while [ "$waited" -lt "$limit" ]; do
    if adb logcat -d -s EasyVoice:E 2>/dev/null | grep -qF "$pattern"; then return 0; fi
    sleep 5; waited=$((waited + 5))
  done
  return 1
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
  # BOTH EMPTY IS NOT AGREEMENT (2026-12-23). The first run's scenario 1 disabled the
  # image's only engine, so the platform listed nothing and the app persisted nothing:
  # "the two sets agree" was true and proved nothing. An empty platform set is reported
  # as what it is, and the scenario is not counted as evidence either way.
  if [ -z "$(printf '%s' "$want" | tr -d '[:space:]')" ]; then
    say "  NOTE: the platform lists no TTS engine at all, so this comparison cannot say"
    say "        whether the app follows the platform - both lists being empty proves nothing."
    notes="$notes $name-the-platform-listed-no-engine-so-the-comparison-proves-nothing;"
    return 0
  fi
  # AN EMPTY APP LIST OVER A NON-EMPTY PLATFORM LIST IS THE DEFECT ITSELF (owner via main,
  # 2026-12-23). It is not one missing package among several: the app wrote a list with
  # nothing in it while the platform named engines, so every language has no engine to
  # bind and goes silent -- which is the owner's symptom. Named on its own, so the run
  # cannot report it as a MISSING line among eight others.
  if [ -z "$(printf '%s' "$got" | tr -d '[:space:]')" ]; then
    say "  FAIL: the app persisted an EMPTY engine list while the platform lists:"
    printf '%s\n' "$want" | sed 's/^/    /'
    fails="$fails $name-app-persisted-an-empty-list-over-a-non-empty-platform;"
  fi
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

# THE SECOND ENGINE IS INSTALLED BEFORE ANY ENGINE SCENARIO (2026-12-23). This image
# carries exactly ONE TTS engine - Google's - so the first run's scenario 1 disabled it
# and left the platform with zero: "the two sets agree" was two empty lists, and
# scenarios 2-8 were asking the app to find an engine that was not there. The stub engine
# (testttsengine/) is what makes these scenarios about an engine being lost and found
# rather than about an empty list, so it goes on before scenario 1. The empty case still
# has its own scenario below, because "no engine at all" is a real state and the app
# should survive it.
if [ -z "$STUB_APK" ] || [ ! -f "$STUB_APK" ]; then
  say ""
  say "RESULT: RED -- no --stub APK was given."
  say "  This image has one TTS engine, so every engine scenario here needs the stub"
  say "  engine as the second one. The workflow builds it; pass --stub <path>."
  exit 1
fi
say ""
say "install the test-only stub engine before the engine scenarios: $STUB_APK"
adb install -r -t "$STUB_APK" || { echo "the stub engine did not install" >&2; exit 1; }
say "  stub mode: $(stub_mode normal)"
if engines_now | tr -d '\r' | grep -qx "$STUB"; then
  say "  the platform lists the stub engine, so there are two engines on this device"
else
  say "  WARNING: the platform does not list the stub engine, so the engine scenarios"
  say "           below are back to the single-engine case they cannot judge"
  notes="$notes the-stub-engine-did-not-register-so-the-engine-scenarios-are-single-engine;"
fi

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
if wait_scan_started 120; then say "  the app asked for a scan"; else say "  the app never asked for a scan in 120 s; the device log for this window is in the artifact"; scan_failure google-disabled; fi
if wait_list_rewritten "$before" 240; then say "  the scan's list was written"; else say "  the persisted list was not rewritten in 240 s (a scan that never finished looks like this)"; fails="$fails google-disabled-list-not-written;"; fi
mem_read "$OUT/memory-1-disabled.pb"
say "  Google in the persisted list: $(mem_engines "$OUT/memory-1-disabled.pb" | grep -cx "$GOOGLE" || true)"
if mem_engines "$OUT/memory-1-disabled.pb" | grep -qx "$GOOGLE"; then
  say "  FAIL: the app lists an engine that is turned off"
  fails="$fails google-disabled-still-listed;"
fi
assert_set google-disabled "$(platform_set)" "$OUT/memory-1-disabled.pb"
no_crash google-disabled
dump_logcat google-disabled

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
if wait_scan_started 120; then say "  the app asked for a scan"; else say "  the app never asked for a scan in 120 s; the device log for this window is in the artifact"; scan_failure google-back; fi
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
dump_logcat google-back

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
if wait_scan_started 120; then say "  the app asked for a scan"; else say "  the app never asked for a scan in 120 s; the device log for this window is in the artifact"; scan_failure google-stopped; fi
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
dump_logcat google-stopped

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
if wait_scan_started 120; then say "  the app asked for a scan"; else say "  the app never asked for a scan in 120 s; the device log for this window is in the artifact"; scan_failure google-uninstalled; fi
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
dump_logcat google-uninstalled
# PUT THE IMAGE BACK, so a later run of anything else on this device starts from the
# image it expects. Failure here is recorded, not fatal to the verdict.
adb shell pm install-existing --user 0 "$GOOGLE" >/dev/null 2>&1 || true
if engines_now | tr -d '\r' | grep -qx "$GOOGLE"; then
  say "  cleanup: $GOOGLE is installed again"
else
  say "  cleanup: $GOOGLE did not come back on this device (it is gone for this run only)"
  notes="$notes the-engine-could-not-be-reinstalled-after-the-run;"
fi

# ==========================================================================
# 5. NO ENGINE AT ALL, WHICH IS A REAL STATE THE APP MUST SURVIVE
# ==========================================================================
say ""
say "== 5. no-engines: the platform lists no engine at all, and the app must survive it"
adb shell pm uninstall --user 0 "$STUB" >/dev/null 2>&1 || true
sleep 2
if [ -n "$(engines_now | tr -d '\r')" ]; then
  say "  setup: the platform still lists:"
  engines_now | sed 's/^/    /'
  notes="$notes no-engines-the-platform-still-listed-an-engine-so-this-is-not-the-empty-case;"
else
  say "  setup: the platform lists no TTS engine at all"
fi
adb logcat -c || true
app_stop
app_launch
sleep 45
dump_logcat no-engines
if [ -n "$(adb shell pidof "$PKG" 2>/dev/null | tr -d '\r')" ]; then
  say "  the app is still running with no engine to find"
else
  say "  FAIL: the app's process is gone when the platform has no engine"
  fails="$fails no-engines-the-app-died;"
fi
mem_read "$OUT/memory-5-no-engines.pb"
if [ -s "$OUT/memory-5-no-engines.pb" ]; then
  say "  the app persisted: $(mem_engines "$OUT/memory-5-no-engines.pb" | tr '\n' ' ')"
else
  say "  the app wrote no settings file in this window (nothing to scan, so nothing saved)"
fi
no_crash no-engines
# put the engines back for the scenarios that follow
adb install -r -t "$STUB_APK" >/dev/null 2>&1 || true
adb shell pm install-existing --user 0 "$GOOGLE" >/dev/null 2>&1 || true
sleep 2
say "  restored; the platform lists: $(engines_now | tr '\n' ' ')"

# ==========================================================================
# THE STUB ENGINE: THE STATES NO REAL ENGINE ON THE IMAGE CAN BE PUT INTO
# ==========================================================================
# testttsengine (see its README) answers its init and then reports no voices, or holds
# its binder back until the client gives up. A real engine does neither on demand, so
# without it these states cannot be produced at all.

if [ -z "$STUB_APK" ] || [ ! -f "$STUB_APK" ]; then
  say ""
  say "== the stub-engine scenarios are SKIPPED: no --stub APK was given"
  notes="$notes the-stub-engine-scenarios-did-not-run-so-the-no-voices-never-answered-and-mid-update-states-are-unproven;"
else
  say ""
  say "install the test-only stub engine: $STUB_APK"
  adb install -r -t "$STUB_APK" || { echo "the stub engine did not install" >&2; exit 1; }

  # ---- 5. INIT SUCCEEDS AND THERE ARE NO VOICES (J-22) --------------------
  say ""
  say "== 6. stub-empty: the engine answers its init and reports no voices"
  say "  stub mode: $(stub_mode empty)"
  adb logcat -c || true
  before=$(mem_stat)
  app_stop
  app_launch
  if wait_scan_started 120; then say "  the app asked for a scan"; else say "  the app never asked for a scan in 120 s; the device log for this window is in the artifact"; scan_failure stub-empty; fi
  if wait_list_rewritten "$before" 240; then say "  the scan's list was written"; else say "  the persisted list was not rewritten in 240 s: an engine with no voices may be the reason the scan never finished"; fails="$fails stub-empty-list-not-written;"; fi
  mem_read "$OUT/memory-5-stub-empty.pb"
  if mem_engines "$OUT/memory-5-stub-empty.pb" | grep -qx "$STUB"; then
    say "  the app lists the stub engine, which reports no voices"
  else
    say "  FAIL: the app does not list an installed engine whose init succeeded, only because it has no voices"
    fails="$fails stub-empty-engine-not-listed;"
  fi
  assert_set stub-empty "$(platform_set)" "$OUT/memory-5-stub-empty.pb"
  no_crash stub-empty
dump_logcat stub-empty

  # ---- 6. THE INIT NEVER ANSWERS, AND THE APP MUST NAME THE SILENCE (J-21) --
  say ""
  say "== 7. stub-slow: the engine holds its binder back; the app must say so"
  say "  stub mode: $(stub_mode slow)"
  adb logcat -c || true
  app_stop
  app_launch
  if wait_log_line "restore init never arrived for $STUB" 150; then
    say "  the app named the silence:"
    adb logcat -d -s EasyVoice:E 2>/dev/null | grep -F "restore init never arrived for $STUB" | tail -2 | sed 's/^/    /'
  else
    say "  NOTE: no 'restore init never arrived' line for the stub in 150 s."
    say "        Reported, not failed: the app may only restore an engine it has already"
    say "        held, and this run's job is to show whether that path is reached at all."
    notes="$notes stub-slow-the-watchdog-line-was-not-seen-so-whether-the-app-reaches-that-path-is-unproven;"
  fi
  if [ -n "$(adb shell pidof "$PKG" 2>/dev/null | tr -d '\r')" ]; then
    say "  the app is still running, so it did not wait inside a dead process"
  else
    say "  FAIL: the app's process is gone after the silent engine"
    fails="$fails stub-slow-the-app-process-died;"
  fi
  no_crash stub-slow
dump_logcat stub-slow

  # ---- 7. AN ENGINE MID-UPDATE SURVIVES A PROCESS RESTART (J-12's device test)
  say ""
  say "== 8. stub-mid-update: the engine is updated in place, the app is killed, the engine must survive"
  say "  stub mode: $(stub_mode normal)"
  adb logcat -c || true
  before=$(mem_stat)
  app_stop
  app_launch
  if wait_scan_started 120; then say "  the app asked for a scan"; else say "  the app never asked for a scan in 120 s; the device log for this window is in the artifact"; scan_failure stub-mid-update; fi
  if wait_list_rewritten "$before" 240; then say "  the scan's list was written"; else say "  the persisted list was not rewritten in 240 s"; fails="$fails stub-mid-update-list-not-written;"; fi
  mem_read "$OUT/memory-7-before-update.pb"
  if mem_engines "$OUT/memory-7-before-update.pb" | grep -qx "$STUB"; then
    say "  precondition: the app lists the stub engine before the update"
  else
    say "  FAIL: the app does not list the stub engine before the update, so the update proves nothing"
    fails="$fails stub-mid-update-not-listed-before-the-update;"
  fi
  # THE UPDATE AND THE KILL, BACK TO BACK: the engine's package is replaced while the
  # app holds it, and the app's own process goes away before it can settle. That is the
  # state the union of the three engine sources exists for -- an engine mid-update is
  # absent from the scan's result and present in the other two.
  adb install -r -t "$STUB_APK" >/dev/null 2>&1 || true
  adb shell am force-stop "$PKG" >/dev/null 2>&1 || true
  say "  the stub was reinstalled over itself and the app force-stopped"
  adb logcat -c || true
  app_launch
  if wait_scan_started 120; then say "  the restarted app asked for a scan"; else say "  the app never asked for a scan in 120 s; the device log for this window is in the artifact"; scan_failure stub-mid-update-restart; fi
  sleep 20
  mem_read "$OUT/memory-7-after-restart.pb"
  if mem_engines "$OUT/memory-7-after-restart.pb" | grep -qx "$STUB"; then
    say "  the engine is still in the app's list after the update and the restart"
  else
    say "  FAIL: an engine mid-update was lost from the list across the restart -- the defect the union exists for"
    fails="$fails stub-mid-update-lost-from-the-list;"
  fi
  adb shell dumpsys activity services "$STUB" > "$OUT/dumpsys-7-mid-update.txt" 2>/dev/null || true
  if grep -q 'startRequested=true' "$OUT/dumpsys-7-mid-update.txt" 2>/dev/null; then
    say "  the engine's service is started again (startRequested=true)"
  elif [ -s "$OUT/dumpsys-7-mid-update.txt" ]; then
    say "  NOTE: the engine's service is present but not started in this sample"
    notes="$notes stub-mid-update-the-engine-service-was-not-started-in-this-sample;"
  else
    say "  the dumpsys read came back empty; the service state is unknown, not proven either way"
    notes="$notes stub-mid-update-the-dumpsys-read-was-empty;"
  fi
  no_crash stub-mid-update
dump_logcat stub-mid-update

  # ---- 8. THE ENGINE IS REMOVED WHILE THE APP WAITS ON IT (J-21) ----------
  say ""
  say "== 9. stub-uninstalled: the engine goes away while the app is waiting on it"
  say "  stub mode: $(stub_mode slow)"
  adb logcat -c || true
  app_stop
  app_launch
  sleep 8
  adb shell pm uninstall --user 0 "$STUB" >/dev/null 2>&1 || true
  say "  the stub was uninstalled for the user while the app was starting"
  if wait_log_line "restore init never arrived for $STUB" 150; then
    say "  the app named the silence, and what it named is:"
    adb logcat -d -s EasyVoice:E 2>/dev/null | grep -F "restore init never arrived for $STUB" | tail -1 | sed 's/^/    /'
  else
    say "  NOTE: no 'restore init never arrived' line for the stub in 150 s (reported, not failed; see 6.)"
    notes="$notes stub-uninstalled-the-watchdog-line-was-not-seen-so-the-not-installed-branch-is-unproven;"
  fi
  if [ -n "$(adb shell pidof "$PKG" 2>/dev/null | tr -d '\r')" ]; then
    say "  the app is still running"
  else
    say "  FAIL: the app's process is gone after the engine was uninstalled under it"
    fails="$fails stub-uninstalled-the-app-process-died;"
  fi
  no_crash stub-uninstalled
dump_logcat stub-uninstalled
fi

# ---- the verdict -----------------------------------------------------------
adb logcat -d -s EasyVoice:E > "$OUT/logcat-easyvoice.txt" 2>/dev/null || true
say ""
# A GREEN THAT MEASURED NOTHING IS NOT GREEN (2026-12-23). Every scenario's evidence is one of these
# files, read off the device with run-as; a run whose reads all came back empty proved nothing about the
# app, and its "the lists agree" would be true of two things it never saw. The count is printed either
# way, and zero of them is a red of its own.
read_files=0
for f in "$OUT"/memory-*.pb; do [ -s "$f" ] && read_files=$((read_files + 1)); done
say "  the app's persisted list was read back in $read_files scenario window(s)"
if [ "$read_files" -eq 0 ]; then
  say "RESULT: RED -- no scenario read the app's persisted list, so nothing here was measured"
  say "  every memory-*.pb under $OUT/ is empty: the app never wrote its list, or run-as could not read it"
  exit 1
fi
if [ -n "$fails" ]; then
  say "RESULT: RED"
  say "  failed:$fails"
  [ -n "$notes" ] && say "  notes:$notes"
  say "  evidence is under $OUT/"
  say "  the stub's chain: $(stub_chain)"
  details="$details stub-chain[$(stub_chain)]"
  # THE VERDICT MUST BE READABLE FROM THE COMMIT (2026-12-23). This job's log needs admin rights to
  # download, so a red said only "The process '/usr/bin/sh' failed with exit code 1" and a person had to
  # open the browser to learn which scenario lost. The failed scenarios are the annotation.
  if [ -n "${GITHUB_ACTIONS:-}" ]; then
    n_red=$(printf '%s' "$fails" | tr ';' '\n' | grep -c . || true)
    msg=$(printf '%s' "$fails" | sed -e 's/%/%25/g' -e 's/;[[:space:]]*/%0A/g' -e 's/%0A$//')
    # AND WHY, for the scenarios that had a reason to give: am start's own answer, or the crash's first line.
    if [ -n "$details" ]; then
      why=$(printf '%s' "$details" | sed -e 's/%/%25/g' -e 's/;[[:space:]]*/%0A/g' -e 's/%0A$//')
      msg="$msg%0A-- why --$why"
    fi
    echo "::error title=engine scenarios: $n_red red::$(printf '%s' "$msg" | sed -e 's/\r/%0D/g')"
  fi
  exit 1
fi
say "RESULT: GREEN -- in every scenario the app's persisted engine list matched the"
say "  platform's, no scan went unfinished inside its window, and the app did not crash."
say "  WHAT THIS DOES NOT PROVE: a disabled, force-stopped or uninstalled engine is a"
say "  model of the owner's failure, not the failure. Google coming back and refusing"
say "  every language is Google's own code; only his phone shows that."
[ -n "$notes" ] && say "  notes:$notes"
say "  evidence is under $OUT/"
say "  the stub's chain: $(stub_chain)"
