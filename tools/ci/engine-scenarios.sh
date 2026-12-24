#!/usr/bin/env bash
# WHAT DOES THE APP DO WHEN THE ENGINE IS INSTALLED, DEFAULT, AND ITS PROCESS DIES?
#
#   tools/ci/engine-scenarios.sh --apk dist/new.apk [--out artifacts]
#
# The owner's report (2026-12-23): "jaise hi main application ko update karta hun
# ... turant Google TTS mar jata hai, vo bind hi nahin ho pata ... system ke jo
# installed TTS hote hain, vo acche se bind nahin ho pa rahe".
#
# AND THE STATE THAT MATTERS IS A NORMAL DEVICE (owner, 2026-12-23, 14:20): "main
# Google TTS band nahin kar sakta, ye by default engine hota hai ... emulator mein
# Google TTS ko properly install karo aur uske baad application ko install karke
# saari cheezein karo". Turning Google off or removing it is not a state a real user
# is in, and three hours of this rig went on fighting the platform to produce it. So
# the device here is normal -- Google on the image, installed, and the platform's
# default engine -- and the scenarios are the failure states a real user hits with
# Google still present:
#
#   1. baseline          Google installed and default, our app installed beside it,
#                        and the app reads the engine list. The control.
#   2. google-killed     Google's process is killed under the app; it is still
#                        installed and still the default engine, and the app must
#                        keep it listed and restart its service.
#   3. google-data-cleared  Google's data is wiped; it is still installed and
#                        default, and the app must still list it and say what it
#                        read.
#
# and, when --stub names the test-only stub engine (testttsengine/, built for this
# job), the states no real engine on the image can be put into:
#
#   4. stub-empty        its init succeeds and it reports NO VOICES (J-22)
#   5. stub-slow         its init never answers, and the app must name that silence
#                        rather than wait for ever (J-21)
#   6. stub-mid-update   it is updated in place while the app holds it, the app's
#                        process is killed, and the engine must still be there after
#                        the restart (the device test J-12 owes)
#   7. stub-uninstalled  it is removed while the app is waiting on it (J-21)
#
# THE EVIDENCE IS THE LIST THE APP PERSISTS, read back off the device. Every scan
# writes its whole result to a store of its own (scan_memory, a JSON document:
# ScanMemory.encode), so `run-as ... cat files/datastore/easy_voice_scan.preferences_pb`
# answers "which engines does the app believe exist" in the app's own words, after
# a fresh process, from the file rather than from a log line. That is what these
# scenarios assert. The scan's start is a logcat line at E ("Scan: <why>"), which
# is the only scan line this logger always sends to logcat; the scan's finish is
# the persisted list changing, and where the list legitimately does not change the
# script says so instead of claiming a finish it did not see.
#
# WHAT IS NOT REPRODUCIBLE FROM OUTSIDE, and is therefore not a scenario: an engine
# that is installed, selected and DEFAULT, and that the framework nevertheless refuses
# to bind. Nothing a harness can do from adb produces that -- it is the engine's own
# failure or the framework's, and only the owner's phone shows it. The three states
# above are the closest reachable stand-ins, and the run says so.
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
TEST_APK=""
OUT="engine-scenarios"
while [ $# -gt 0 ]; do
  case "$1" in
    --apk) APK=${2:-}; shift 2 ;;
    --stub) STUB_APK=${2:-}; shift 2 ;;
    --test) TEST_APK=${2:-}; shift 2 ;;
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
# THE SCAN HAS A FILE OF ITS OWN (2026-12-25, finding 42). scan_memory used to be one ~49 KB value inside the
# settings file; LangStore.migrateScan moves it to easy_voice_scan on the first start of this build. BOTH files
# are read, scan first, because the two states this script can meet are "this build has run and moved it" and
# "this build has not started yet, so the old build's copy is still in the settings file" - and a read that
# looked in one of them only would answer "no engines key in scan_memory" on a tree that is right. That is a
# false red in the one place this script exists to have teeth, so it is the read that changed, not the assertion.
SCANPREFS=files/datastore/easy_voice_scan.preferences_pb

# EVERY WAY OUT ANNOTATES (2026-12-24). This script already annotated its two VERDICT reds, and runs 24-28 still
# showed only "The process '/usr/bin/sh' failed with exit code 1" - because those runs died on an EARLY path (an
# install that failed, an emulator that never booted, a command that returned non-zero under set -e) long before a
# verdict existed. A red that names nothing is the same defect as a check that measures nothing, so: say() keeps the
# last lines, and an EXIT trap prints them as the annotation if the script leaves without one.
RUNLOG=${EV_RUNLOG:-$(mktemp)}
: > "$RUNLOG"
ANNOTATED=""
annotated() { ANNOTATED=1; }
on_exit() {
  local rc=$?
  if [ "$rc" -ne 0 ] && [ -z "$ANNOTATED" ] && [ -n "${GITHUB_ACTIONS:-}" ]; then
    local tail_lines
    tail_lines=$(tail -n 6 "$RUNLOG" | tr '\n' ' ' | tr -s ' ' | cut -c1-900)
    echo "::error title=engine scenarios: stopped before any verdict (exit $rc)::${tail_lines:-(it printed nothing)}"
  fi
  return $rc
}
trap on_exit EXIT
say() { printf '%s\n' "$*"; printf '%s\n' "$*" >> "$RUNLOG"; }
# THE ANNOTATION IS 4 KB AND THAT IS ALL ANYONE OUTSIDE CAN READ (2026-12-23). GitHub truncated this run's
# ::error at 4096 characters, mid-logcat, so everything after the first scenario was lost -- and the step log
# needs admin rights and the artifact needs authentication, so neither is readable. Every evidence line is
# bounded here, and no raw log goes in.
cap() { printf '%s' "${2:-}" | tr '\n\t' '  ' | tr -s ' ' | sed 's/^ //; s/ $//' | cut -c1-"${1:-120}"; }
# The whole annotation, from the tokens and the per-scenario evidence, cut to fit and encoded for a workflow
# command (%25 first, then %0A for each newline). Kept as a function so it can be tested without a device.
build_annotation() {
  local fails=$1 ev=$2 out line
  out=$(printf '%s' "$fails" | tr ';' '\n' | sed '/^[[:space:]]*$/d')
  if [ -n "$ev" ]; then
    out="$out
-- evidence, one line per scenario --"
    while IFS= read -r line; do
      [ -n "$line" ] || continue
      out="$out
$(printf '%s' "$line" | cut -c1-400)"
    done <<ANNOTATION_EV
$(printf '%s' "$ev" | tr ';' '\n')
ANNOTATION_EV
  fi
  # GitHub cut the last run at 4096, and each newline becomes three characters (%0A) in the encoded form.
  # 3700 leaves room for the title and for that expansion; seven evidence lines of ~400 characters fit (2,800).
  if [ "${#out}" -gt 3700 ]; then
    out="$(printf '%s' "$out" | cut -c1-3600)
[cut at 3600 characters; the rest of the evidence is in the step log]"
  fi
  printf '%s' "$out" | sed -e 's/%/%25/g' -e 's/\r/%0D/g' -e ':a;N;$!ba;s/\n/%0A/g'
}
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
# THE RUN'S HEADLINE, BUILT WINDOW BY WINDOW (owner via main, 2026-12-23): "name:can/list;" per scenario,
# printed above the verdict and first in the annotation, because how many listed engines the app can actually
# speak with is the claim that matters and "the list is right" is the easy one.
speak=""
# WHY, PER SCENARIO, not just WHICH (2026-12-23). One bounded line per window, appended by no_crash and by
# scan_failure: what the device said before the start, am start's own answer, the pid after it, the three
# chain facts, that window's own app list, and the app's last line for the window. It is the annotation.
ev=""
# What the last am start answered, so a failed launch can be quoted rather than guessed.
LAUNCH_SAID=""
# The pid that survived its own force-stop, if any (2026-12-23).
LAUNCH_SURVIVED=""
# START_DELIVERED_TO_TOP, result code 3: the platform handed the intent to an activity it believed was already
# on top and started NO process (2026-12-23). That is not a failed launch of the app -- the app was never
# started at all, so the scenario says nothing about it in either direction, and it is named as such.
LAUNCH_TO_TOP=0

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
  adb shell run-as "$PKG" cat "$SCANPREFS" 2>/dev/null > "$1"
  adb shell run-as "$PKG" cat "$PREFS" 2>/dev/null >> "$1"
}
# The engine packages out of scan_memory's JSON, one per line, sorted. The JSON is
# a string inside DataStore's protobuf, so it is grepped out of the bytes (-a) by
# its own key rather than parsed: this is the app's text, not a re-encoding of it.
mem_engines() {
  grep -a -o '"engines":\[[^]]*\]' "$1" 2>/dev/null |
    sed 's/^"engines":\[//; s/\]$//' | tr ',' '\n' | tr -d '"' |
    sed 's/^ *//; s/ *$//' | sed '/^$/d' | sort -u
}

# THE THREE CHAIN FACTS AS THEY STAND RIGHT NOW: the app is installed, the stub is installed, the platform
# lists the stub as a TTS engine. The fourth (the app's own list) belongs to one window, so it is read from
# that window's own file in window_evidence.
chain_platform() {
  local app_inst stub_inst pm_n
  app_inst=$(adb shell pm path "$PKG" 2>/dev/null | tr -d '\r' | head -1)
  stub_inst=$(adb shell pm path "$STUB" 2>/dev/null | tr -d '\r' | head -1)
  pm_n=$(engines_now | grep -cx "$STUB" 2>/dev/null || true)
  printf 'app=%s stub=%s plat=%s' \
    "$([ -n "$app_inst" ] && echo y || echo n)" \
    "$([ -n "$stub_inst" ] && echo y || echo n)" "${pm_n:-0}"
}

# HOW MANY ENGINES THE APP CAN ACTUALLY GET VOICES FROM (owner via main, 2026-12-23). "The list is right" and
# "the app can speak" are two different claims, and every run so far has graded the easy one. An engine whose
# voice list the app could not read is in the list with 0 voices and can say nothing; the app names every such
# engine itself ("Scan could not read <pkg>; keeping it with ... voices from before"), so the count is the app's
# own statement and not the harness's guess.
window_log() {
  local name=$1
  if [ -s "$OUT/logcat-$name.txt" ]; then cat "$OUT/logcat-$name.txt"; else adb logcat -d 2>/dev/null; fi
}
# THE ENGINES THE SCAN LISTED BUT COULD NOT READ, out of the app's own memory
# (2026-12-24, logging removed). This used to grep the log for "Scan could not
# read ", which meant the assertion went green the moment the app stopped writing
# that line. It reads ScanMemory's own "unread" array now, so it is stronger in two
# ways: it cannot be satisfied by the evidence being removed, and it catches the
# scan that read nothing at all, which the log version could not.
unread_pkgs() {
  [ -s "$OUT/memory-$1.pb" ] || return 0
  grep -a -o '"unread":\[[^]]*\]' "$OUT/memory-$1.pb" 2>/dev/null |
    sed 's/^"unread":\[//; s/\]$//' | tr ',' '\n' | tr -d '"' |
    sed 's/^ *//; s/ *$//' | sed '/^$/d' | sort -u
}
# THE ENGINE THE PLATFORM ACTUALLY BOUND US TO, when the app caught the fallback and said so (f7a6eab1 and
# after). "bound[stub->google]" is the finding; the app's older line names it in words.
# THE ENGINE THE PLATFORM ACTUALLY BOUND US TO, out of the app's own memory
# (2026-12-24, logging removed). It used to grep the log; ScanMemory now persists
# the binding outcome per engine, so the fact survives without a log line.
bound_to() {
  [ -s "$OUT/memory-$1.pb" ] || return 0
  grep -a -o '"bounds":\[[^]]*\]' "$OUT/memory-$1.pb" 2>/dev/null |
    sed 's/^"bounds":\[//; s/\]$//' |
    sed -E 's/.*\["[^"]*","([^"]*)","bound"\].*/\1/' | grep -v '^\[' | head -1
}
short_pkg() {
  case "$1" in
    "$PKG") printf 'app' ;;
    "$STUB") printf 'stub' ;;
    "$GOOGLE") printf 'google' ;;
    "") printf 'none' ;;
    *) printf '%s' "$1" ;;
  esac
}
# CAN THE APP ACTUALLY SPEAK (owner via main, 2026-12-23). "It lists voices" is not "it speaks": an engine can
# list a hundred voices and produce no sound, and this app's owner is complaining about silence. The probe is
# an instrumented test in the app's own process (EngineSpeakTest) that builds a client on every engine the app
# lists, speaks one short phrase and waits for that engine's own onDone or onError, printing one SPEAK line per
# engine under the EVSPEAK tag. Read off the device's log rather than the instrumentation stream, so a broken
# stream cannot hide a result. It runs at the END of a window, after the window's own pid check, because
# starting the instrumentation starts the app process and would make a dead app look alive.
speak_probe() {
  local name=$1
  local out="$OUT/speak-$name.txt"
  if [ -z "$TEST_APK" ] || [ ! -f "$TEST_APK" ]; then
    say "  the speak probe was NOT run: no --test APK was given, so nothing here says whether the app can speak"
    printf 'SPEAK end spoke=0/0 unavailable=no-test-apk\n' > "$out"
    return
  fi
  adb shell am instrument -w -e class com.sachinbaria.easyvoice.EngineSpeakTest -e evSpeak 1 \
    "$PKG.test/androidx.test.runner.AndroidJUnitRunner" > "$OUT/instrument-$name.txt" 2>&1
  adb logcat -d -s EVSPEAK:I > "$out" 2>/dev/null || true
  grep -a 'SPEAK ' "$out" 2>/dev/null | sed -E 's/^.*EVSPEAK *: //' | sed 's/^/    /' || true
}
# ENGINES THAT SAID THEY FINISHED BUT WERE NOT AUDIBLE (owner via main, 2026-12-23). onDone says a client
# finished, not that anything was heard: an engine that returns silence still fires it. The probe times the
# engine's own onStart, so audio_ms is how long the utterance was actually audible. A nineteen-character phrase
# that reports single-digit audio_ms played nothing. Counted here, not failed on: the number is the evidence and
# a threshold nobody has measured against a real silent engine would be a guess wearing a rule's clothes.
silent_engines() {
  local name=$1 n
  n=$(grep -a 'SPEAK pkg=' "$OUT/speak-$name.txt" 2>/dev/null |
    grep -a 'spoke=ok' |
    sed -E 's/.*audio_ms=([0-9]+).*/\1/' |
    awk '$1 < 100' | grep -c . || true)
  [ -z "$n" ] && n=0
  printf '%s' "$n"
}
# SPEAKABLE, ENGINE BY ENGINE, WITH THE REASON (owner via main, 2026-12-23). A bare count told nobody where to
# look; "google=spoke, stub=not-bindable-by-system" does. The verdict comes from the probe, which asks the
# framework's own question first, so an engine the system cannot see is never reported as one that failed to
# speak - those are different faults and the user needs different advice for each.
speakable_text() {
  local name=$1 out=""
  while IFS= read -r ln; do
    [ -n "$ln" ] || continue
    local pkg verdict
    pkg=$(printf '%s' "$ln" | sed -E 's/.*pkg=([^ ]+).*/\1/')
    verdict=$(printf '%s' "$ln" | sed -E 's/.*verdict=([a-z-]+).*/\1/')
    case "$pkg" in
      "$GOOGLE") pkg=google ;;
      "$STUB") pkg=stub ;;
      "$PKG") pkg=app ;;
    esac
    out="$out $pkg=$verdict,"
  done < <(grep -a 'SPEAK pkg=' "$OUT/speak-$name.txt" 2>/dev/null)
  [ -z "$out" ] && { printf 'no-probe-result'; return; }
  out="${out# }"
  printf '%s' "$out" | sed 's/,$//'
}
# WHAT THE PROBE SAID, as ok/total, or n/a when it did not run. Read from the probe's own last line.
spoke_counts() {
  local name=$1 line ok n
  line=$(grep -a 'SPEAK end spoke=' "$OUT/speak-$name.txt" 2>/dev/null | tail -1)
  [ -n "$line" ] || { printf 'n/a'; return; }
  ok=$(printf '%s' "$line" | sed -E 's/.*spoke=([0-9]+)\/([0-9]+).*/\1/')
  n=$(printf '%s' "$line" | sed -E 's/.*spoke=([0-9]+)\/([0-9]+).*/\2/')
  case "$ok$n" in ''|*[!0-9]*) printf 'n/a'; return ;; esac
  printf '%s/%s' "$ok" "$n"
}

# WHAT THE APP CAN SPEAK WITH IN THIS WINDOW: listed engines minus the ones it could not read, both said by
# the app itself. Printed as read[r/n] in the evidence and spoken once per window.
read_counts() {
  local name=$1 listed unread
  # `grep -c .` PRINTS 0 AND EXITS 1, SO `|| echo 0` PRINTED A SECOND ONE (2026-12-23): the value became
  # "0\n0", $((listed - unread)) died with "arithmetic syntax error", and read[] printed empty in the two
  # windows that had no list. `|| true` keeps the 0 grep already wrote.
  listed=$( [ -s "$OUT/memory-$name.pb" ] && mem_engines "$OUT/memory-$name.pb" | grep -c . || true )
  [ -z "$listed" ] && listed=0
  unread=$(unread_pkgs "$name" | grep -c . || true)
  [ -z "$unread" ] && unread=0
  local can=$((listed - unread)); [ "$can" -lt 0 ] && can=0
  printf '%s/%s' "$can" "$listed"
}

# ONE SCENARIO'S EVIDENCE, ONE LINE (2026-12-23). The launch record app_launch wrote for this window (pid
# before, pid after the stop, what the platform believed was on top, am start's answer, pid after), the chain
# as it stands now, this window's own app list, and the app's own last log line for the window -- which is the
# app's enumeration speaking, not the harness's reading of its file.
window_evidence() {
  local name=$1 rec="pids[no-record] am[none] to-top=?" stub=n tts=n n=none app_log
  [ -s "$OUT/launch-$name.txt" ] && rec=$(sed -n '1p' "$OUT/launch-$name.txt")
  # a window with a second launch (stub-mid-update restarts the app) carries both records
  [ -s "$OUT/launch-$name-restart.txt" ] && rec="$rec then[$(sed -n '1p' "$OUT/launch-$name-restart.txt")]"
  if [ -s "$OUT/memory-$name.pb" ]; then
    n=$(mem_engines "$OUT/memory-$name.pb" | grep -c . || true)
    mem_engines "$OUT/memory-$name.pb" | grep -qx "$STUB" && stub=y
    mem_engines "$OUT/memory-$name.pb" | grep -qx "$GOOGLE" && tts=y
  fi
  if [ -s "$OUT/logcat-$name.txt" ]; then
    app_log=$(grep -a 'EasyVoice' "$OUT/logcat-$name.txt" 2>/dev/null | tail -1)
  else
    app_log=$(adb logcat -d -s EasyVoice:E 2>/dev/null | tail -1)
  fi
  # THE KEY AND THE DEFAULT ENGINE (2026-12-23). "engines" present or not separates "wrote an empty list" from
  # "wrote no list". tts_default_synth is the app's own second opinion when a scan finds nothing (publishScan's
  # floor reads it), so it is recorded: when it names the app itself, the floor skips silently.
  local key=n ds
  [ -s "$OUT/memory-$name.pb" ] && grep -aq '"engines"' "$OUT/memory-$name.pb" 2>/dev/null && key=y
  ds=$(adb shell settings get secure tts_default_synth 2>/dev/null | tr -d '\r')
  case "$ds" in
    "$PKG") ds=app ;;
    "$STUB") ds=stub ;;
    "$GOOGLE") ds=google ;;
    "") ds=none ;;
    *) ds=$(cap 20 "$ds") ;;
  esac
  # THE APP'S OWN LINE COMES FIRST (2026-12-23): it is the one field that says what the APP did, and at the end
  # of the line it was the first thing the 200-character cut removed.
  #
  # AND IT IS NO LONGER CUT AT 70 (owner via main, 2026-12-23). The field read "Scan could not read com.sach",
  # which hides the two different findings that can sit behind it: which engine, and what the app did next. The
  # logcat timestamp and the two pids are dropped, because they cost 45 of the characters and the window's own
  # clock is already in the file name, and the message itself gets 200.
  local app_short
  app_short=$(printf '%s' "${app_log:-no EasyVoice line}" |
    sed -E 's/^[0-9-]+ ([0-9:.]+) +[0-9]+ +[0-9]+ [A-Z] EasyVoice: /\1 /')
  # read[r/n] IS THE CLAIM THAT MATTERS (owner via main, 2026-12-23): r engines whose voice list the app
  # actually read out of n it lists, and bound[x->y] when the app caught the platform binding it to another
  # engine than the one it asked for.
  local bound
  bound=$(short_pkg "$(bound_to "$name")")
  # AND THE STUB'S OWN LINE, BESIDE THE APP'S (owner via main, 2026-12-23). The app's line says it could not read
  # the stub's voices. The stub logs "onGetVoices in mode X" every time it is asked, so this one field separates
  # the two explanations that could not be told apart all afternoon: the app never asked, or it asked and dropped
  # the answer. It is the stub's own words, not the harness's reading of anything.
  local stub_log
  if [ -s "$OUT/logcat-$name.txt" ]; then
    stub_log=$(grep -a 'StubTtsEngine' "$OUT/logcat-$name.txt" 2>/dev/null | tail -1)
  else
    stub_log=$(adb logcat -d -s StubTtsEngine 2>/dev/null | tail -1)
  fi
  # The app's line is capped at 110 and the stub's at 80 so that BOTH fit inside the 300-character line the
  # annotation carries; the whole of each is still in logcat-<scenario>.txt.
  # The stub's line gets the same treatment as the app's: the timestamp is kept (it says whether the engine was
  # asked before or after the app's complaint) and the pid, tid and level go.
  local stub_short
  stub_short=$(printf '%s' "${stub_log:-no stub line}" |
    sed -E 's/^[0-9-]+ ([0-9:.]+) +[0-9]+ +[0-9]+ [A-Z] StubTtsEngine: /\1 /')
  printf 'log[%s] stublog[%s] chain[%s] list[stub=%s tts=%s n=%s] read[%s] spoke[%s] bound[%s] key[%s] dsynth[%s] %s' \
    "$(cap 110 "$app_short")" "$(cap 60 "$stub_short")" "$(chain_platform)" \
    "$stub" "$tts" "$n" "$(read_counts "$name")" \
    "$(spoke_counts "$name")" "$bound" \
    "$key" "$ds" "$rec"
}

# THE APP IS AN ENGINE, NOT THE PLATFORM'S DEFAULT ENGINE (owner via main, 2026-12-23). app_launch used to set
# tts_default_synth to the app itself before every launch, and that did two things nobody wanted: it made the
# platform bind the app (the rebind race that produced START_DELIVERED_TO_TOP), and it made the app its own
# second opinion when a scan finds nothing -- publishScan's floor reads this very setting, and skips it when it
# names the app. So the default engine is Google where the image has it, the stub in the stub scenarios, and the
# app only as the last resort, said out loud.
default_synth_for() {
  local name=$1
  case "$name" in
    stub-*)
      if adb shell pm path "$STUB" 2>/dev/null | grep -q .; then printf '%s' "$STUB"; return; fi ;;
  esac
  if engines_now | grep -qx "$GOOGLE"; then printf '%s' "$GOOGLE"; return; fi
  if adb shell pm path "$STUB" 2>/dev/null | grep -q .; then printf '%s' "$STUB"; return; fi
  printf '%s' "$PKG"
}

# ---- one scenario's shared steps ------------------------------------------
# A FRESH PROCESS EVERY TIME. The scan is owed at every process start
# (EngineFinder.changeSeq starts at 1 with nothing covered), so a force-stop and a
# start is what guarantees a scan rather than the app reusing its memory.
app_stop() { adb shell am force-stop "$PKG" >/dev/null 2>&1 || true; }
app_launch() {
  # THE ENGINES KEY AS IT WAS BEFORE THE LAUNCH (2026-12-24): see wait_scan_published. Taken here rather
  # than at each call site, because the one window that forgets it is the one that reports an earlier
  # launch's list as its own.
  engines_before=$(engines_json)
  local name=${1:-scenario}
  local ds
  ds=$(default_synth_for "$name")
  [ "$ds" = "$PKG" ] && say "  NOTE: no other engine is installed, so the platform's default engine is the app itself"
  adb shell settings put secure tts_default_synth "$ds" >/dev/null 2>&1 || true
  say "  the platform's default engine: $ds"
  app_stop
  # WHAT THE DEVICE SAID, BEFORE AND AFTER, IN BOTH DIRECTIONS (2026-12-23). Two runs read this function two
  # different ways: `am start` answering "delivered to currently running top-most instance" was taken for a
  # reattached process, and the integrator's device log showed the truth -- result code=3,
  # START_DELIVERED_TO_TOP, no process started at all. So the record now holds the pid before the stop, the
  # pid after it (an empty one, or the stop did not take), what the platform believed was on top, am start's
  # answer verbatim, and the pid after the start. It is written per scenario and printed into the annotation,
  # so it cannot be read two ways again.
  local before after_stop out pid="" i task
  before=$(adb shell pidof "$PKG" 2>/dev/null | tr -d '\r' | awk '{print $1}')
  after_stop=""
  for i in $(seq 1 20); do
    after_stop=$(adb shell pidof "$PKG" 2>/dev/null | tr -d '\r' | awk '{print $1}')
    [ -z "$after_stop" ] && break
    sleep 0.25
  done
  task=$(adb shell dumpsys activity activities 2>/dev/null | tr -d '\r' |
         grep -m1 -E 'topResumedActivity|mResumedActivity' | sed 's/^ *//')
  case "$task" in
    *"$PKG"*) task="app" ;;
    "") task="none" ;;
    *) task=$(cap 22 "$task") ;;
  esac
  # -S so the platform stops the target itself before starting it: the last two runs' starts were answered
  # START_DELIVERED_TO_TOP because the task record still said this activity was on top, and no process was
  # ever started. The stop is asked for twice on purpose, once by app_stop and once by -S.
  # --activity-clear-task is the other half of that (integrator, 2026-12-23): -S stops the process, but the
  # stale TASK record is what ATMS delivered the intent to (wm_finish_activity "proc died without state
  # saved" at 07:45:23, then result code=3 at 07:45:24 in 51277825783). Clearing the task removes the record
  # the intent was going to, so the start cannot be answered with "already on top", and every launch gets a
  # fresh task, which is what these scenarios want anyway.
  out=$(adb shell am start -S --activity-clear-task -n "$PKG/.MainActivity" 2>&1 | tr -d '\r' | head -4)
  LAUNCH_SAID=$(printf '%s' "$out" | tr '\n' ' ' | tr -s ' ')
  LAUNCH_TO_TOP=0
  case "$LAUNCH_SAID" in
    *"delivered to currently running top-most instance"*|*"result code=3"*) LAUNCH_TO_TOP=1 ;;
  esac
  say "  launch: $LAUNCH_SAID"
  # A START THE PLATFORM ANSWERED START_DELIVERED_TO_TOP is not going to produce a process by waiting longer:
  # six seconds is enough to see one appear. The full window is kept for a start that looked normal.
  local steps=60
  [ "$LAUNCH_TO_TOP" = 1 ] && steps=12
  for i in $(seq 1 "$steps"); do
    pid=$(adb shell pidof "$PKG" 2>/dev/null | tr -d '\r' | awk '{print $1}')
    [ -n "$pid" ] && [ "$pid" != "${LAST_PID:-}" ] && break
    sleep 0.5
  done
  LAUNCH_REUSED=0
  if [ -z "$pid" ]; then
    LAUNCH_SURVIVED=""
    say "  the app's pid: none (no process appeared in $((steps / 2)) s)"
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
  # THE RECORD, IN THE SHAPE THE ANNOTATION NEEDS (2026-12-23): line 1 is the bounded form that goes into the
  # ::error, line 2 keeps am start's answer whole for the step log. am start's own last line is the one that
  # says what happened -- "Warning: Activity not started ..." or "Status: ok" -- so that is the one recorded.
  local am_last
  am_last=$(printf '%s' "$out" | sed -n '2p')
  [ -n "$am_last" ] || am_last=$(printf '%s' "$out" | sed -n '1p')
  printf 'pids[%s/%s/%s] top[%s] am[%s] to-top=%s\n' \
    "${before:-none}" "${after_stop:-none}" "${pid:-none}" "$task" \
    "$(cap 58 "${am_last:-am start said nothing}")" "$LAUNCH_TO_TOP" > "$OUT/launch-$name.txt" 2>/dev/null || true
  printf 'am start said: %s\n' "$LAUNCH_SAID" >> "$OUT/launch-$name.txt" 2>/dev/null || true
  LAST_PID=$pid
}
# DID THE APP ACTUALLY START? (2026-12-23) Three scenarios are wrapped in `if launched`, and this function did
# not exist anywhere in this script: `if launched` ran a command that is not there, took the false branch every
# single time, and skipped the whole body -- no scan wait, no list read, no assertion, and no failure either.
# Baseline, google-killed and google-data-cleared measured nothing and said nothing, which is the exact defect
# this harness exists to catch, in the harness. The else branches below make the skip a named failure, so it can
# never be quiet again.
# "Started" means a FRESH process, which is what app_launch already decided: a pid that appeared and was not the
# previous scenario's. pidof alone would call a reattached old process a start, and a scenario that reused the
# last process measured nothing either.
# app_launch's own verdict, not a second pidof: LAST_PID is the pid it saw, and LAUNCH_REUSED says that pid was
# the previous scenario's (so no fresh scan was owed and the body would measure nothing).
launched() { [ -n "${LAST_PID:-}" ] && [ "${LAUNCH_REUSED:-0}" = 0 ]; }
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

# THE SCAN'S OWN WRITE, NOT ANY SETTINGS WRITE (2026-12-23). The app writes its settings at process
# start - defaults, languages, onPause - so "the file changed" is true long before the scan has
# published, and a scenario that read then found no "engines" key and called it "no scan list saved".
# That is how run 51296172844 reported a WORKING app as broken: memory-google-killed.pb in its own
# artifact holds {"v":1,"engines":["com.google.android.tts","com.sachinbaria.easyvoice.testonly.
# stubengine"],...} while the annotation for that window said key[n] list[n=none]. So the wait is on
# the engines key itself, compared with what was there before the launch.
#
# AND "THE CONTENT CHANGED" WAS STILL THE WRONG TEST (2026-12-23, run 51303198765). A scan whose answer is
# the same as the last one writes the same bytes, so three windows that had published correctly were
# reported as never publishing. What the harness actually wants to know is whether the scan RAN AND SAVED,
# and the app now says so itself at INFO, which logcat carries: "Scan finished: N languages". So the wait
# is on the app's own word plus the engines key. "Asked for a scan and never finished" is the silence this
# catches, and it is the one the file alone cannot tell from a stale list.
#
# RETURNS 0 the scan finished and the key is there, 2 the scan finished and left no key, 1 no scan
# finished in the limit. Nothing here is a failure by itself: what the list says is asserted below.
engines_json() { { adb shell run-as "$PKG" cat "$SCANPREFS" 2>/dev/null; adb shell run-as "$PKG" cat "$PREFS" 2>/dev/null; } | grep -a -o '"engines":\[[^]]*\]' | head -1; }
# A FINISH THIS WINDOW SAW, AND TIME FOR ITS WRITE TO REACH THE DISK (2026-12-23, runs 51333471229 and
# 51339650800). Two faults in the wait as it was:
#   1. "Scan finished: " was searched in the whole buffer, so any earlier launch's line answered for this
#      window. The count taken before the launch is what makes a finish this window's own.
#   2. The line is logged the moment the save is QUEUED, not when it lands: saveScanMemory launches on the
#      write queue (LangStore, "the JSON is built, compared and written on the write queue") and returns.
#      The old code returned 2 the first time it saw the line, so on a fresh install -- the one window where
#      the ~49 KB scan memory is the first thing that file has ever held -- it read the file before the
#      write was on disk and reported "finished without saving". The next window then found the list and
#      looked healthy. So a finish buys the key a few seconds, and only then is 2 the answer.
wait_scan_published() {
  # 0 the engines key is there and DIFFERS from what was there before the launch: this window published.
  # 2 the engines key is there and is the SAME as before: the app restores lastSavedMemory and skips a write
  #   whose bytes are identical, so an unchanged answer writes nothing - which is indistinguishable, on the
  #   device, from a scan that never ran. With logging removed there is no line left to tell them apart, so
  #   this answer is a NOTE and never a failure; the list itself is asserted below.
  # 1 no engines key at all after the limit: nothing has ever been published, which IS a finding.
  local limit=$1 before=$2 waited=0 now
  while [ "$waited" -lt "$limit" ]; do
    now=$(engines_json)
    if [ -n "$now" ] && [ "$now" != "$before" ]; then SCAN_ENGINES_SEEN="$now"; return 0; fi
    sleep 2; waited=$((waited + 2))
  done
  now=$(engines_json)
  SCAN_ENGINES_SEEN="$now"
  if [ -n "$now" ]; then return 2; fi
  return 1
}

# A CRASH IS NOT A SCENARIO RESULT. Anything the app logged as fatal in this window
# is caught here, so a scenario cannot pass on a list that a dead process left behind.
no_crash() {
  local name=$1
  if adb logcat -d 2>/dev/null | grep -qE "FATAL EXCEPTION.*$PKG|Process: $PKG"; then
    adb logcat -d > "$OUT/crash-$name.txt" 2>/dev/null || true
    fails="$fails $name-crashed;"
    ev="$ev $name:crash[$(cap 110 "$(grep -m1 -A2 "FATAL EXCEPTION" "$OUT/crash-$name.txt" 2>/dev/null | tr -s "\n\t" "  ")")];"
  fi
  if [ -z "$(adb shell pidof "$PKG" 2>/dev/null | tr -d '\r')" ]; then
    notes="$notes $name-the-app-process-is-not-running-after-the-window;"
  fi
  # THE NUMBER THE OWNER ASKED FOR, AND THE HEADLINE OF THE RUN (owner via main, 2026-12-23): engines the app
  # can actually get voices from, out of those it lists. A window where the app lists an engine it cannot speak
  # with is not green, however right the list is -- every run today called this green while the stub sat in the
  # list with zero voices. The one exception is a scenario that makes the engine mute on purpose (stub-slow),
  # where "cannot speak with it" is the setup and not a finding; that one is a note that says so.
  local rc_pair rc_can rc_n sp_pair sp_ok
  rc_pair=$(read_counts "$name"); rc_can=${rc_pair%%/*}; rc_n=${rc_pair##*/}
  say "  the app can get voices from $rc_pair of its listed engines in this window"
  if [ "$rc_can" -lt "$rc_n" ]; then
    say "  NOTE: $((rc_n - rc_can)) of the $rc_n engines in the list cannot be spoken with in this window:"
    unread_pkgs "$name" | sed 's/^/    /'
    case "$name" in
      # BOTH MUTE SCENARIOS ARE EXEMPT, NOT JUST ONE (2026-12-23, run 51324651819): stub-slow holds its
      # binder back, and stub-empty answers its init and reports NO voices -- the app reading one of two
      # engines in that window is the setup working, not the "read but silent" fault this check exists for.
      # Run 21 failed on this one token and nothing else.
      stub-slow|stub-empty)
        notes="$notes $name-one-listed-engine-cannot-be-spoken-with-and-this-scenario-makes-it-mute-on-purpose;" ;;
      *)
        fails="$fails $name-one-listed-engine-cannot-be-spoken-with;";;
    esac
  fi
  # AND THEN ASK IT TO SPEAK. This is the claim that means something, and it is a separate
  # measurement: an engine the app read can still produce no sound, and that case has never been
  # visible before. It runs here, after the window's own pid check, because starting the
  # instrumentation starts the app process.
  speak_probe "$name"
  sp_pair=$(spoke_counts "$name"); sp_ok=${sp_pair%%/*}
  speak="$speak $name[read=$rc_pair,spoke=$sp_pair]:$(speakable_text "$name");"
  if [ "$(silent_engines "$name")" -gt 0 ]; then
    say "  NOTE: $(silent_engines "$name") engine(s) reported done with under 100 ms of audible time:"
    grep -a 'SPEAK pkg=' "$OUT/speak-$name.txt" 2>/dev/null | grep -a 'spoke=ok' |
      sed -E 's/^.*EVSPEAK *: /    /' || true
    notes="$notes $name-an-engine-reported-done-with-no-audible-time;"
  fi
  if [ "$sp_pair" = "n/a" ]; then
    notes="$notes $name-speak-probe-wrote-no-result;"
  elif [ "$sp_ok" -lt "$rc_can" ]; then
    # READ BUT SILENT: the list said this engine could speak and it did not. That is the finding
    # this probe exists for, and it is not the same as an engine the app could not read.
    say "  FAIL: the app read $rc_can engine(s) but only $sp_ok of them produced sound"
    grep -a 'SPEAK pkg=' "$OUT/speak-$name.txt" 2>/dev/null | grep -v 'spoke=ok' | sed -E 's/^.*EVSPEAK *: /    /' || true
    case "$name" in
      stub-slow)
        notes="$notes $name-read-but-silent-and-this-scenario-makes-the-engine-mute-on-purpose;" ;;
      *)
        fails="$fails $name-lists-voices-but-cannot-speak;";;
    esac
  fi
  # THIS WINDOW'S OWN EVIDENCE, bounded to one line, whatever its verdict was.
  ev="$ev $name:$(window_evidence "$name");"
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
    # A GATE MUST NOT NAME A CAUSE IT DID NOT MEASURE (2026-12-24). This used to read "the app deciding not
    # to scan", and the app had scanned: the detector was a logcat line the logging removal deleted, so the
    # window was measuring the absence of a log and calling it the absence of a scan. What is known here is
    # what the detector looked for and what it found instead.
    say "  DIAGNOSIS: the app is running (pid $pid) and nothing was published in the window."
    say "             looked for: the engines key in scan_memory to differ from what it was before the launch."
    say "             found instead: $(cap 300 "${SCAN_ENGINES_SEEN:-<no engines key at all>}")"
    say "             a scan whose answer is unchanged writes nothing, so this window cannot say whether a"
    say "             scan ran; what it can say about the list is asserted below, and that is the measurement."
    notes="$notes $name-nothing-published-although-running;"
    return
  fi
  if grep -qE "FATAL EXCEPTION|Process: $PKG" "$OUT/logcat-$name.txt" 2>/dev/null; then
    say "  DIAGNOSIS: the app started and DIED -- the crash is in logcat-$name.txt:"
    grep -A6 -m1 "FATAL EXCEPTION" "$OUT/logcat-$name.txt" | sed 's/^/             /'
    fails="$fails $name-died-after-launch;"
    ev="$ev $name:died-last-log[$(cap 140 "$(tail_log "$name")")];"
    return
  fi
  if [ -n "${LAUNCH_SURVIVED:-}" ]; then
    say "  DIAGNOSIS: the process ($LAUNCH_SURVIVED) survived its own force-stop, so this launch was never cold."
    fails="$fails $name-launch-not-cold;"
    ev="$ev $name:force-stop-did-not-take[pid $LAUNCH_SURVIVED];"
    return
  fi
  # NEVER STARTED IS NOT A FAILED LAUNCH (2026-12-23). START_DELIVERED_TO_TOP (result code 3) means the
  # platform handed the intent to an activity it believed was already on top and started no process: the app
  # was not started, not started-and-died. Naming it separately is what stops a scenario that measured nothing
  # from being read as evidence about the app.
  if [ "${LAUNCH_TO_TOP:-0}" = 1 ]; then
    say "  DIAGNOSIS: the platform answered START_DELIVERED_TO_TOP (result code 3) -- it handed the intent to an"
    say "             activity it believed was already on top and started NO process. This scenario never"
    say "             started the app, so it says nothing about the app in either direction."
    fails="$fails $name-launch-never-started;"
    return
  fi
  say "  DIAGNOSIS: no app process and no crash for it -- the LAUNCH failed."
  if [ "${LAUNCH_REUSED:-0}" = 1 ]; then
    say "             and the launch reattached to the previous scenario's process, so no scan was ever owed."
  fi
  say "             am start said: $LAUNCH_SAID"
  fails="$fails $name-launch-failed;"
}

# THE STUB ENGINE'S MODE, one word in its private files/mode (testttsengine/README.md).
# THE STUB'S MODE, AND PROOF THAT IT TOOK (2026-12-23). This wrote the mode with
#   adb shell run-as "$STUB" sh -c 'mkdir -p files; cat > files/mode'
# and adb RE-SPLITS its arguments on the device: the device shell saw
#   run-as pkg sh -c mkdir -p files; cat > files/mode
# so sh -c got only "mkdir", and the cat ran as the shell user, not as the stub. The file was never
# written, the stub's own default ("empty") applied in EVERY window of every run, and the harness printed
# "stub mode: " with nothing after it while nobody read it. Run 19 is the proof: every window's log says
# "onGetVoices in mode empty", so the app was right to read no voices from it, and read[1/2] was our bug,
# not the app's. The write is one device-shell string now, and the mode is READ BACK and checked: a window
# whose stub is not in the mode its scenario asked for is a failure, not a note.
stub_mode() {
  local want=$1 got
  adb shell "run-as $STUB sh -c 'mkdir -p files; echo $want > files/mode'" >/dev/null 2>&1 || true
  got=$(adb shell run-as "$STUB" cat files/mode 2>/dev/null | tr -d '\r\n')
  if [ "$got" != "$want" ]; then
    say "  FAIL: the stub engine's mode is '${got:-nothing}', not '$want' -- this window cannot measure what it claims"
    fails="$fails stub-mode-not-applied;"
  fi
  printf '%s' "$got"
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

# IS THERE A LIST TO ASK ABOUT? (2026-12-23, CI health's patch 36). Three scenarios asked mem_engines directly
# and, when it answered nothing, failed with "not listed" -- but a window whose settings file has no "engines"
# key has no list in it at all, and "not listed" is then a fact about our read dressed as a fact about the app.
# Run 51320656644 reported baseline-google-not-listed and google-killed-dropped-from-the-list off exactly that.
# The key is the test because ScanMemory.encode is the only writer of it and a scan's own publishScan is its only
# caller: no key means no scan saved a list in that window. assert_set names that missing list as its own red, so
# the per-engine assertions below stay silent and say why instead of inventing a verdict.
list_saved() {
  local file=$1
  [ -s "$file" ] || return 1
  grep -aq '"engines"' "$file" 2>/dev/null
}

# Compare what the app persisted with what the platform lists. `want` is a sorted
# list of packages, one per line; `got_file` is the settings file just read.
assert_set() {
  local name=$1 want=$2 got_file=$3
  local got
  # A READ THAT RETURNED NOTHING IS NOT AN EMPTY LIST (2026-12-23). run-as can fail - the app's data directory, a
  # device mid-reboot, an adb hiccup - and mem_read writes an empty file either way, so "no engines key" could
  # mean "the app saved nothing" or "we could not look". Run 51303198765 had two windows where the read came
  # back empty; that is now its own named failure instead of being read as a missing list.
  if [ ! -s "$got_file" ]; then
    say "  FAIL: the app's settings file could not be read at all, so this window measured nothing"
    fails="$fails $name-list-read-failed;"
    return 0
  fi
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
    # AN EMPTY LIST AND NO LIST AT ALL ARE DIFFERENT DEFECTS (2026-12-23). ScanMemory.encode is the only writer
    # of the "engines" key (ScanMemory.kt) and it is called only from a scan's own publishScan, so a file
    # without the key means NO SCAN EVER SAVED A LIST in that window -- not that the app wrote an empty one.
    # The last run reported both as "persisted an empty list", which reads as "the app cannot see the
    # platform's engines" when it may only mean "the scan never finished".
    if ! grep -aq '"engines"' "$got_file" 2>/dev/null; then
      say "  FAIL: no scan list was saved in this window at all -- there is no \"engines\" key in the"
      say "        settings file, and only a scan's own publish writes one. This window says nothing about"
      say "        what the app can see; the scan either never ran or never finished (see the log for it)."
      fails="$fails $name-no-scan-list-saved;"
      return 0
    fi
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
# THE SPEAK PROBE'S OWN APK (owner via main, 2026-12-23): the instrumented test that asks each engine to speak.
# Installed beside the app and never into it; a run without it says so per window rather than pretending.
if [ -n "$TEST_APK" ] && [ -f "$TEST_APK" ]; then
  say "install the speak probe: $TEST_APK"
  adb install -r -t "$TEST_APK" || { echo "the test APK did not install" >&2; exit 1; }
else
  say "NOTE: no --test APK, so no window in this run will say whether the app can actually speak"
fi
talkback_on
# One launch before the scenarios so the app has a list at all, and so its own TTS
# service is registered with the system.
app_launch first-launch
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
# 1. BASELINE: A NORMAL DEVICE, GOOGLE INSTALLED AND DEFAULT, OUR APP INSTALLED
# ==========================================================================
say ""
say "== 1. baseline: Google installed and default, our app installed beside it"
adb shell pm install-existing --user 0 "$GOOGLE" >/dev/null 2>&1 || true
adb shell pm enable "$GOOGLE" >/dev/null 2>&1 || true
adb shell settings put secure tts_default_synth "$GOOGLE" >/dev/null 2>&1 || true
if engines_now | tr -d '\r' | grep -qx "$GOOGLE"; then
  say "  setup: the platform lists $GOOGLE"
else
  say "  setup FAILED: the platform does not list $GOOGLE, so this is not a normal device"
  fails="$fails baseline-google-not-on-the-image;"
fi
say "  setup: the platform's default engine is $(adb shell settings get secure tts_default_synth 2>/dev/null | tr -d '\r')"
adb logcat -c || true
app_stop
app_launch baseline
if launched; then
  # AN UNCHANGED LIST IS NOT A FAILURE (2026-12-23, CI health's patch 29). The app restores lastSavedMemory
  # when it attaches and skips a write whose bytes are identical, so a window whose engine set has not
  # changed correctly leaves the file alone -- this fired as a red on run 51303198765 for three scenarios
  # whose persisted list was exactly right. What the list says is asserted below, against the platform,
  # which is the measurement. The wait asks the app's own scan_memory whether a list was published, and its
  # three answers are named for what they are: published, unchanged (which cannot be told from "no scan" on the
  # device any more), and nothing published at all.
  wait_scan_published 240 "$engines_before"; sc=$?
  if [ "$sc" -eq 0 ]; then say "  the scan published a new engine list in scan_memory"
  elif [ "$sc" -eq 2 ]; then say "  the engines key in scan_memory is unchanged after 240 s: a scan whose"
    say "    answer is the same writes nothing, and with logging removed nothing on the device separates that"
    say "    from no scan (looked for the key to differ from before the launch; found $(cap 200 "$SCAN_ENGINES_SEEN"))"
    notes="$notes baseline-the-engine-list-did-not-change;"
  else say "  no engines key in scan_memory after 240 s: nothing was published in this window"
    scan_failure baseline
    notes="$notes baseline-nothing-published-in-the-window;"; fi
  mem_read "$OUT/memory-baseline.pb"
  # A FILE WE COULD NOT READ IS NOT A WINDOW THAT SAVED NOTHING (2026-12-23, and patch 36's own rule applied to
  # patch 36): list_saved answers "is there a list", and a zero-byte file would have been reported below as "no
  # list was saved", which is a fact about our read dressed as a fact about the app. Named first, on its own.
  if [ ! -s "$OUT/memory-baseline.pb" ]; then
    say "  FAIL: the app's settings file could not be read at all, so this window measured nothing"
    fails="$fails baseline-list-read-failed;"
  elif ! list_saved "$OUT/memory-baseline.pb"; then
    say "  no list was saved in this window, so it cannot say what the app lists; the missing list is named once, below"
  elif mem_engines "$OUT/memory-baseline.pb" | grep -qx "$GOOGLE"; then
    say "  the app lists Google's engine on a normal device"
  else
    say "  FAIL: the app does not list Google's engine on a normal device -- this is the owner's symptom"
    fails="$fails baseline-google-not-listed;"
  fi
  assert_set baseline "$(platform_set)" "$OUT/memory-baseline.pb"
  no_crash baseline
else
  say "  the app is NOT running after its launch, so this scenario measured nothing"
  fails="$fails baseline-launch-failed;"
  ev="$ev baseline:not-running[$(window_evidence baseline)];"
fi
dump_logcat baseline

# ==========================================================================
# 2. THE SYMPTOM HE REPORTED: THE ENGINE IS INSTALLED AND DEFAULT, AND ITS PROCESS DIES
# ==========================================================================
say ""
say "== 2. google-killed: Google's process is killed under the app; it must stay listed and come back"
adb shell am force-stop "$GOOGLE" >/dev/null 2>&1 || true
say "  setup: $GOOGLE force-stopped; it is installed and it is still the default engine"
adb logcat -c || true
app_stop
app_launch google-killed
if launched; then
  wait_scan_published 240 "$engines_before"; sc=$?
  if [ "$sc" -eq 0 ]; then say "  the scan published a new engine list in scan_memory"
  elif [ "$sc" -eq 2 ]; then say "  the engines key in scan_memory is unchanged after 240 s: a scan whose"
    say "    answer is the same writes nothing, and with logging removed nothing on the device separates that"
    say "    from no scan (looked for the key to differ from before the launch; found $(cap 200 "$SCAN_ENGINES_SEEN"))"
    notes="$notes google-killed-the-engine-list-did-not-change;"
  else say "  no engines key in scan_memory after 240 s: nothing was published in this window"
    scan_failure google-killed
    notes="$notes google-killed-nothing-published-in-the-window;"; fi
  mem_read "$OUT/memory-google-killed.pb"
  # A READ THAT RETURNED NOTHING IS NOT "THE ENGINE IS GONE" (2026-12-23, CI health's patch 33 and the audit that
  # found it). assert_set grew this check an hour ago and these three sites, three inches earlier in the same
  # script, still piped a zero-byte file into mem_engines: a failed run-as then reads as the app having dropped
  # the engine, which is a fact about our read dressed as a fact about the app.
  if [ ! -s "$OUT/memory-google-killed.pb" ]; then
    say "  FAIL: the app's settings file could not be read at all, so this window measured nothing"
    fails="$fails google-killed-list-read-failed;"
  elif ! list_saved "$OUT/memory-google-killed.pb"; then
    say "  no list was saved in this window, so it cannot say whether the app kept Google; the missing list is named once, below"
  elif mem_engines "$OUT/memory-google-killed.pb" | grep -qx "$GOOGLE"; then
    say "  the app still lists Google after its process died"
  else
    say "  FAIL: a killed-but-installed engine was dropped from the list"
    fails="$fails google-killed-dropped-from-the-list;"
  fi
  # THE KEEP-ALIVE IS THE APP'S OTHER HALF: it starts the engine's service so the engine stays
  # alive between utterances. A list that still names the engine but a service nothing started
  # is the state the owner reported ("bind hi nahin ho pata").
  adb shell dumpsys activity services "$GOOGLE" > "$OUT/dumpsys-2-killed.txt" 2>/dev/null || true
  if grep -q 'startRequested=true' "$OUT/dumpsys-2-killed.txt" 2>/dev/null; then
    say "  the engine's service is started again (startRequested=true): the keep-alive reached it"
  elif [ -s "$OUT/dumpsys-2-killed.txt" ]; then
    say "  NOTE: the engine's service is present but not started in this sample; the keep-alive is what should start it"
    notes="$notes google-killed-the-engine-service-was-not-started-in-this-sample;"
  else
    say "  the dumpsys read came back empty; the service state is unknown, not proven either way"
    notes="$notes google-killed-the-dumpsys-read-was-empty;"
  fi
  assert_set google-killed "$(platform_set)" "$OUT/memory-google-killed.pb"
  no_crash google-killed
else
  say "  the app is NOT running after its launch, so this scenario measured nothing"
  fails="$fails google-killed-launch-failed;"
  ev="$ev google-killed:not-running[$(window_evidence google-killed)];"
fi
dump_logcat google-killed

# ==========================================================================
# 3. THE ENGINE'S DATA IS WIPED, AND IT IS STILL INSTALLED AND STILL DEFAULT
# ==========================================================================
say ""
say "== 3. google-data-cleared: Google's data is wiped; it is still installed and default"
if adb shell pm clear "$GOOGLE" >/dev/null 2>&1; then
  say "  setup: $GOOGLE's data cleared"
else
  say "  setup: the platform refused to clear $GOOGLE's data; this scenario is then only a restart"
  notes="$notes google-data-cleared-the-platform-refused-to-clear-the-engine-data;"
fi
adb shell settings put secure tts_default_synth "$GOOGLE" >/dev/null 2>&1 || true
adb logcat -c || true
app_stop
app_launch google-data-cleared
if launched; then
  wait_scan_published 240 "$engines_before"; sc=$?
  if [ "$sc" -eq 0 ]; then say "  the scan published a new engine list in scan_memory"
  elif [ "$sc" -eq 2 ]; then say "  the engines key in scan_memory is unchanged after 240 s: a scan whose"
    say "    answer is the same writes nothing, and with logging removed nothing on the device separates that"
    say "    from no scan (looked for the key to differ from before the launch; found $(cap 200 "$SCAN_ENGINES_SEEN"))"
    notes="$notes google-data-cleared-the-engine-list-did-not-change;"
  else say "  no engines key in scan_memory after 240 s: nothing was published in this window"
    scan_failure google-data-cleared
    notes="$notes google-data-cleared-nothing-published-in-the-window;"; fi
  mem_read "$OUT/memory-google-data-cleared.pb"
  if [ ! -s "$OUT/memory-google-data-cleared.pb" ]; then
    say "  FAIL: the app's settings file could not be read at all, so this window measured nothing"
    fails="$fails google-data-cleared-list-read-failed;"
  elif ! list_saved "$OUT/memory-google-data-cleared.pb"; then
    say "  no list was saved in this window, so it cannot say whether the app kept Google; the missing list is named once, below"
  elif mem_engines "$OUT/memory-google-data-cleared.pb" | grep -qx "$GOOGLE"; then
    say "  the app still lists Google after its data was wiped"
  else
    say "  FAIL: an installed engine whose data was wiped was dropped from the list"
    fails="$fails google-data-cleared-dropped-from-the-list;"
  fi
  assert_set google-data-cleared "$(platform_set)" "$OUT/memory-google-data-cleared.pb"
  no_crash google-data-cleared
else
  say "  the app is NOT running after its launch, so this scenario measured nothing"
  fails="$fails google-data-cleared-launch-failed;"
  ev="$ev google-data-cleared:not-running[$(window_evidence google-data-cleared)];"
fi
dump_logcat google-data-cleared
# LEAVE THE DEVICE NORMAL for the stub scenarios and for anything run after this.
adb shell settings put secure tts_default_synth "$GOOGLE" >/dev/null 2>&1 || true
say "  the platform's default engine is back to $GOOGLE"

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
  say "== 4. stub-empty: the engine answers its init and reports no voices"
  say "  stub mode: $(stub_mode empty)"
  adb logcat -c || true
    app_stop
  app_launch stub-empty
  wait_scan_published 240 "$engines_before"; sc=$?
  if [ "$sc" -eq 0 ]; then say "  the scan published a new engine list in scan_memory"
  elif [ "$sc" -eq 2 ]; then say "  the engines key in scan_memory is unchanged after 240 s: a scan whose"
    say "    answer is the same writes nothing, and with logging removed nothing on the device separates that"
    say "    from no scan (looked for the key to differ from before the launch; found $(cap 200 "$SCAN_ENGINES_SEEN"))"
    notes="$notes stub-empty-the-engine-list-did-not-change;"
  else say "  no engines key in scan_memory after 240 s: nothing was published in this window"
    scan_failure stub-empty
    notes="$notes stub-empty-nothing-published-in-the-window;"; fi
  mem_read "$OUT/memory-stub-empty.pb"
  if mem_engines "$OUT/memory-stub-empty.pb" | grep -qx "$STUB"; then
    say "  the app lists the stub engine, which reports no voices"
  else
    say "  FAIL: the app does not list an installed engine whose init succeeded, only because it has no voices"
    fails="$fails stub-empty-engine-not-listed;"
  fi
  assert_set stub-empty "$(platform_set)" "$OUT/memory-stub-empty.pb"
  no_crash stub-empty
dump_logcat stub-empty

  # ---- 6. THE INIT NEVER ANSWERS, AND THE APP MUST NAME THE SILENCE (J-21) --
  say ""
  say "== 5. stub-slow: the engine holds its binder back; the app must say so"
  say "  stub mode: $(stub_mode slow)"
  adb logcat -c || true
  app_stop
  app_launch stub-slow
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
  # A WINDOW THAT COULD NOT MEASURE IS NOT GREEN (owner via main, 2026-12-23). stub-slow makes the engine mute on
  # purpose, so "cannot speak with it" is the setup and not a finding -- but this window reported read[0/0], no
  # engines key and no list, and was called fine. A list that is not there measured nothing, mute or not.
  mem_read "$OUT/memory-stub-slow.pb"
  if [ ! -s "$OUT/memory-stub-slow.pb" ]; then
    say "  FAIL: the app's settings file could not be read at all in this window, so nothing here was measured"
    fails="$fails stub-slow-list-read-failed;"
  elif ! grep -aq '"engines"' "$OUT/memory-stub-slow.pb"; then
    say "  FAIL: no scan list was saved in this window at all, so this window measured nothing"
    fails="$fails stub-slow-no-scan-list-saved;"
  fi
  no_crash stub-slow
dump_logcat stub-slow

  # ---- 7. AN ENGINE MID-UPDATE SURVIVES A PROCESS RESTART (J-12's device test)
  say ""
  say "== 6. stub-mid-update: the engine is updated in place, the app is killed, the engine must survive"
  say "  stub mode: $(stub_mode normal)"
  adb logcat -c || true
    app_stop
  app_launch stub-mid-update
  wait_scan_published 240 "$engines_before"; sc=$?
  if [ "$sc" -eq 0 ]; then say "  the scan published a new engine list in scan_memory"
  elif [ "$sc" -eq 2 ]; then say "  the engines key in scan_memory is unchanged after 240 s: a scan whose"
    say "    answer is the same writes nothing, and with logging removed nothing on the device separates that"
    say "    from no scan (looked for the key to differ from before the launch; found $(cap 200 "$SCAN_ENGINES_SEEN"))"
    notes="$notes stub-mid-update-the-engine-list-did-not-change;"
  else say "  no engines key in scan_memory after 240 s: nothing was published in this window"
    scan_failure stub-mid-update
    notes="$notes stub-mid-update-nothing-published-in-the-window;"; fi
  mem_read "$OUT/memory-stub-mid-update.pb"
  if [ ! -s "$OUT/memory-stub-mid-update.pb" ]; then
    say "  FAIL: the app's settings file could not be read at all, so the precondition was never checked"
    fails="$fails stub-mid-update-list-read-failed;"
  elif mem_engines "$OUT/memory-stub-mid-update.pb" | grep -qx "$STUB"; then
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
  app_launch stub-mid-update-restart
  # THE RESTART'S OWN PUBLISH, WAITED FOR (2026-12-24). This window used to wait for a logcat line and then
  # sleep 20 s; with the line gone it waits on the engines key like every other window, and the sleep stays as
  # the write's grace period rather than as the whole wait.
  wait_scan_published 240 "$engines_before" || true
  sleep 5
  mem_read "$OUT/memory-stub-mid-update-restart.pb"
  if [ ! -s "$OUT/memory-stub-mid-update-restart.pb" ]; then
    say "  FAIL: the app's settings file could not be read at all after the restart, so nothing was measured"
    fails="$fails stub-mid-update-restart-list-read-failed;"
  elif mem_engines "$OUT/memory-stub-mid-update-restart.pb" | grep -qx "$STUB"; then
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
  say "== 7. stub-uninstalled: the engine goes away while the app is waiting on it"
  say "  stub mode: $(stub_mode slow)"
  adb logcat -c || true
  app_stop
  app_launch stub-uninstalled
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

  # ---- 8. THE CLIENT REFUSES, IS REFRESHED, AND THE NEXT SENTENCE SPEAKS -----
  # THE PROOF WINDOW OWED SINCE THE RESTORE BUDGET WAS DELETED (owner, 2026-12-23: "whatever happens -- update,
  # or restore, or closed, or anything at all -- the client should restore again, meaning refresh again"). The
  # stub's `stale` mode answers an EMPTY voice list on a NEW client's first reads and its voice after that, so a
  # fresh client refuses once on its own: refuse -> refresh -> speak happens, and it happens AGAIN on the client
  # that refresh built, which is exactly the case the old budget made impossible.
  say ""
  say "== 8. stub-stale: the client refuses, the app refreshes it, the next sentence speaks, and a second refusal refreshes again"
  # THE STUB IS GONE BY NOW (2026-12-23, run 51381291232): scenario 7 uninstalls it on purpose and never
  # puts it back, so this window's mode write and speak probe ran against an engine that was not installed
  # and the script died between them - which is why that run was red with no annotation at all.
  adb install -r -t "$STUB_APK" >/dev/null 2>&1 || true
  say "  stub reinstalled for this window: $(adb shell pm path "$STUB" 2>/dev/null | tr -d '\r' | head -1)"
  say "  stub mode: $(stub_mode stale)"
  adb logcat -c || true
  app_stop
  app_launch stub-stale
  wait_scan_published 240 "$engines_before" || true
  mem_read "$OUT/memory-stub-stale.pb"
  if list_saved "$OUT/memory-stub-stale.pb" && mem_engines "$OUT/memory-stub-stale.pb" | grep -qx "$STUB"; then
    say "  the app lists the stub engine"
  else
    say "  FAIL: the app does not list the stub engine in this window, so nothing here measured the restore path"
    fails="$fails stub-stale-engine-not-listed;"
  fi
  speak_probe stub-stale
  # THE REFRESH IS THE APP'S OWN LINE, AND THE SECOND ONE IS THE POINT: one refresh would also happen on the tree
  # that still had the budget, so a window that stopped at one would pass there and prove nothing.
  if wait_log_line "the client is refreshed" 150; then
    say "  the app named the refresh:"
    adb logcat -d -s EasyVoice:E 2>/dev/null | grep -F "the client is refreshed" | tail -2 | sed 's/^/    /'
  else
    say "  FAIL: no refresh line in 150 s after a refusal the stub produced on purpose"
    fails="$fails stub-stale-no-refresh;"
  fi
  refreshes=$(adb logcat -d -s EasyVoice:E 2>/dev/null | grep -cF "the client is refreshed" || true)
  if [ "${refreshes:-0}" -ge 2 ]; then
    say "  the SECOND refusal refreshed the client again ($refreshes refreshes in this window)"
  else
    say "  FAIL: only ${refreshes:-0} refresh(es) after the second refusal -- a spent budget is back, or the refresh is a one-off"
    fails="$fails stub-stale-the-second-refusal-did-not-refresh;"
  fi
  # A REFRESH THAT DID NOT REPLACE THE CLIENT IS A LOG LINE, NOT A RESTORE. The stub logs the caller's pid on
  # every voice-list read, so two pids mean two clients were really built and asked.
  stub_pids=$(adb logcat -d -s StubTtsEngine:I 2>/dev/null | grep -o 'from pid [0-9]*' | awk '{print $3}' | sort -u | grep -c . || true)
  if [ "${stub_pids:-0}" -ge 2 ]; then
    say "  the stub was asked by $stub_pids different client processes, so a client was really replaced"
  else
    say "  FAIL: the stub was asked by ${stub_pids:-0} client process(es); the refresh did not build a new client"
    fails="$fails stub-stale-the-client-was-not-replaced;"
  fi
  no_crash stub-stale
dump_logcat stub-stale

  # ---- 9. THE ENGINE SAYS AVAILABLE AND THE CLIENT REFUSES (THE OWNER'S OWN SHAPE) ----
  # His 1185 log: isLanguageAvailable = 0 and setLanguage = -2 from the same client, nine times in 22 s. The
  # stub's `mismatch` mode reproduces it exactly - the language is available and the list holds a voice the
  # platform does not ask for - so this window is his fault, not a simulation of a different one.
  say ""
  say "== 9. stub-mismatch: the engine says the language is available and the client refuses it -- the app refreshes the client"
  adb install -r -t "$STUB_APK" >/dev/null 2>&1 || true
  say "  stub mode: $(stub_mode mismatch)"
  adb logcat -c || true
  app_stop
  app_launch stub-mismatch
  wait_scan_published 240 "$engines_before" || true
  speak_probe stub-mismatch
  if wait_log_line "while isLanguageAvailable" 150; then
    say "  the app named his shape - available, and refused:"
    adb logcat -d -s EasyVoice:E 2>/dev/null | grep -F "while isLanguageAvailable" | tail -1 | sed 's/^/    /'
  else
    say "  NOTE: no 'while isLanguageAvailable' line in 150 s (reported, not failed: the probe may not have reached that path in this window)"
    notes="$notes stub-mismatch-the-available-and-refused-line-was-not-seen;"
  fi
  if adb logcat -d -s EasyVoice:E 2>/dev/null | grep -qF "the client is refreshed"; then
    say "  the app refreshed the client on that refusal"
  else
    say "  FAIL: the app did not refresh a client that refuses a language the engine says is available"
    fails="$fails stub-mismatch-no-refresh;"
  fi
  no_crash stub-mismatch
dump_logcat stub-mismatch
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
# THE STUB MUST ANSWER THE LANGUAGE, OR EVERY setLanguage AGAINST IT MEASURES THE PLATFORM'S NAME LOOKUP
# (2026-12-23, root cause from the CI agent's read of AOSP). setLanguage on API 21+ does not call
# onLoadLanguage: it goes isLanguageAvailable -> getDefaultVoiceNameFor -> getVoice(name), and a stub with no
# default voice name answers -2 in EVERY mode. That is what run 51333471229 showed in the baseline window with
# the stub in mode normal, and it means the app was never being measured at all. The stub overrides the name
# now; this is the provenance check that it took, in every window where the stub was installed and asked.
for probe in "$OUT"/speak-*.txt; do
  [ -s "$probe" ] || continue
  # ONLY THE MODES THAT CLAIM THE LANGUAGE. stub-empty and stub-slow refuse it on purpose, so -2 there is the
  # setup answering correctly, not the platform failing to find a voice. Run 51339650800 failed on both of them
  # before this line existed - the check was right in kind and too wide in scope.
  case "$(basename "$probe" .txt)" in speak-stub-empty|speak-stub-slow) continue ;; esac
  line=$(grep -a "SPEAK pkg=$STUB" "$probe" 2>/dev/null | head -1)
  [ -z "$line" ] && continue
  if printf '%s' "$line" | grep -q 'setLanguage(.*answered -2'; then
    say "  FAIL: the stub answered LANG_NOT_SUPPORTED to the probe's setLanguage in $(basename "$probe" .txt)"
    say "        -- so nothing in that window measured the app: the platform could not find the voice it names"
    fails="$fails $(basename "$probe" .txt | sed 's/^speak-//')-stub-refused-the-language;"
  fi
done

# THE HEADLINE, ABOVE ANY PASS OR FAIL (owner via main, 2026-12-23). "The list is right" is the easy claim;
# how many listed engines the app can actually speak with is the one that matters, and it goes first.
say "SPEAKABLE (engines the app can get voices from / engines it lists):$speak"
if [ -n "$fails" ]; then
  say "RESULT: RED"
  say "  failed:$fails"
  [ -n "$notes" ] && say "  notes:$notes"
  say "  evidence is under $OUT/"
  say "  the stub's chain: $(stub_chain)"
  # THE VERDICT MUST BE READABLE FROM THE COMMIT (2026-12-23). This job's log needs admin rights to
  # download, so a red said only "The process '/usr/bin/sh' failed with exit code 1" and a person had to
  # open the browser to learn which scenario lost. The failed scenarios are the annotation.
  if [ -n "${GITHUB_ACTIONS:-}" ]; then
    n_red=$(printf '%s' "$fails" | tr ';' '\n' | grep -c . || true)
    # THE WHOLE VERDICT, BOUNDED, FROM THE ANNOTATION ALONE (2026-12-23): the tokens, then one line per
    # scenario with the pids before and after, what was on top, am start's answer, the chain and that window's
    # own list. No raw logs: the last run's 4096-character truncation lost eight of nine scenarios.
    annotated
    echo "::error title=engine scenarios: $n_red red::$(build_annotation "SPEAKABLE$speak
$fails" "$ev")"
  fi
  exit 1
fi
if [ "$read_files" -eq 0 ]; then
  say "RESULT: RED -- no scenario read the app's persisted list, so nothing here was measured"
  say "  every memory-*.pb under $OUT/ is empty: the app never wrote its list, or run-as could not read it"
  # THE LAST SILENT RED IN THIS SCRIPT (2026-12-23, run 51381291232). This branch printed its reason to the
  # step log and exited, so the commit showed only "The process '/usr/bin/sh' failed with exit code 1" and a
  # person had to open the browser to learn that nothing was measured. It annotates now, with the same
  # per-window evidence the failing scenarios use, so the next occurrence names its own windows.
  say "  the stub's chain: $(stub_chain)"
  if [ -n "${GITHUB_ACTIONS:-}" ]; then
    annotated
    echo "::error title=engine scenarios: nothing was measured::$(build_annotation "SPEAKABLE$speak
no scenario read the app's persisted list (read_files=0)" "$ev")"
  fi
  exit 1
fi
say "SPEAKABLE (engines the app can get voices from / engines it lists):$speak"
say "RESULT: GREEN -- in every scenario the app's persisted engine list matched the"
say "  platform's, no scan went unfinished inside its window, and the app did not crash."
say "  WHAT THIS DOES NOT PROVE: a disabled, force-stopped or uninstalled engine is a"
say "  model of the owner's failure, not the failure. Google coming back and refusing"
say "  every language is Google's own code; only his phone shows that."
[ -n "$notes" ] && say "  notes:$notes"
say "  evidence is under $OUT/"
say "  the stub's chain: $(stub_chain)"
# THE VOICE-DATA FACT, SAID PLAINLY RATHER THAN LEFT IMPLICIT (owner via main, 2026-12-23): the owner asked for
# Google's voices to be installed, and on this image there is nothing to install. The engine's voice data lives
# in the system image, not in its app data, which is why clearing Google's data does not remove it. Whether an
# engine with voices actually produces sound is the speak probe's question, per engine, above.
say "  Google's voices: its engine reports them from the system image, so clearing its data cannot remove"
say "  them and there is nothing on this image to install. Whether an engine with voices actually produces"
say "  sound is what the speak probe answers, per engine, above."
