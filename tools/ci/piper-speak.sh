#!/usr/bin/env bash
# THE EMULATOR SIDE OF .github/workflows/piper-emulators.yml: install the two APKs,
# run PiperSpeakTest on this device, and leave behind everything a verdict needs.
#
#   bash tools/ci/piper-speak.sh <api> <app apk> <test apk>
#
# WHY THIS IS A FILE AND NOT THE ACTION'S `script:` BLOCK. reactivecircus/
# android-emulator-runner runs that block ONE LINE AT A TIME, each in a fresh
# /usr/bin/sh, so shell state does not survive a line: `status=$?` on one line is
# empty on the next, and a closing `exit $status` then exits 0. That is exactly how
# run 51101107027 came back with twelve green jobs and twelve failed test runs -- the
# tests failed, the status was swallowed, and the run said Success. tools/ci/
# gradle-retry.sh exists for the same reason, and says the same thing: what a local
# test proves is the algorithm, not the shell it will run in.
#
# WHAT IT WRITES, ALL RELATIVE TO THE JOB'S WORKING DIRECTORY:
#   exit-api<api>.txt        the instrument exit status (the job's failure step reads it)
#   instrument-api<api>.log  the instrumentation output
#   logcat-api<api>.txt      the whole log
#   result-api<api>.json     the test's own JSON (what it measured)
#   audio-flinger-api<api>.txt  the platform's view of the audio
# and it appends two blocks to the run summary: what installed, and what the engine
# said (the app's own log lines, tag EasyVoice).
set -u

api=${1:?api level}
app_apk=${2:?app apk}
test_apk=${3:?test apk}
runner=com.sachinbaria.easyvoice.test/androidx.test.runner.AndroidJUnitRunner
summary=${GITHUB_STEP_SUMMARY:-/dev/null}

echo "app APK: $app_apk"
echo "test APK: $test_apk"
echo "device: $(adb get-state 2>&1), boot completed: $(adb shell getprop sys.boot_completed 2>&1 | tr -d '\r')"

# Play Protect's verification adds a minute to every install on newer images and can
# fail outright on an unsigned-by-Play debug APK. Nothing here needs it.
adb shell settings put global verifier_verify_adb_installs 0 >/dev/null 2>&1 || true

adb install -r -t "$app_apk"
app_status=$?
adb install -r -t "$test_apk"
test_status=$?
echo "install status: app $app_status, test $test_status"

{
  echo "### API $api: install"
  echo '```'
  echo "app install: $app_status"
  echo "test install: $test_status"
  adb shell pm list packages | grep -i easyvoice || echo "no easyvoice package installed"
  adb shell pm list instrumentation || true
  echo "disk: $(adb shell df -h /data | tail -1)"
  echo '```'
} >> "$summary"

if [ "$app_status" -ne 0 ] || [ "$test_status" -ne 0 ]; then
  echo "1" > "exit-api$api.txt"
  echo "::error::an APK did not install on API $api (app $app_status, test $test_status)"
  exit 1
fi

# THE GATE FIRST: the same class, run the way the routine test job runs it -- no
# evPiperSpeak argument -- must do nothing at all. If it ever starts downloading a
# voice and synthesizing on every build's connectedDebugAndroidTest, this says so
# here instead of someone noticing the bill.
adb logcat -c || true
adb shell am instrument -w -r -e class com.sachinbaria.easyvoice.PiperSpeakTest "$runner" > "gate-api$api.log" 2>&1
gate_status=$?
gate_lines=$(grep -c 'PIPER-EMULATOR' "gate-api$api.log" || true)
echo "gate: instrument status $gate_status, PIPER-EMULATOR lines $gate_lines (both must be 0)"
{
  echo "### API $api: gate"
  echo '```'
  echo "without -e evPiperSpeak 1: instrument status $gate_status, PIPER-EMULATOR lines $gate_lines"
  tail -3 "gate-api$api.log" || true
  echo '```'
} >> "$summary"
if [ "$gate_status" -ne 0 ] || [ "$gate_lines" -ne 0 ]; then
  echo "1" > "exit-api$api.txt"
  echo "::error::PiperSpeakTest ran without being asked on API $api -- the routine test job would pay for it"
  exit 1
fi

# AND NOW THE REAL RUN, which is asked for.
adb shell am instrument -w -r -e evPiperSpeak 1 -e class com.sachinbaria.easyvoice.PiperSpeakTest "$runner" > "instrument-api$api.log" 2>&1
status=$?
echo "$status" > "exit-api$api.txt"
cat "instrument-api$api.log"
echo "instrument exit status: $status"

# Everything a failure needs, taken BEFORE this exits: the whole log, the platform's
# view of the audio, and the test's own JSON.
adb logcat -d -v time > "logcat-api$api.txt" || true
adb shell dumpsys media.audio_flinger > "audio-flinger-api$api.txt" || true
adb pull /sdcard/Android/data/com.sachinbaria.easyvoice/files/piper-emulator-result.json "result-api$api.json" >/dev/null 2>&1 || true
# AND THE COPY INSIDE THE APP, when external storage did not give it up: the test
# writes there when getExternalFilesDir() answers null, which API 30 did in run
# 51112933169 -- a passing row with every number blank. run-as works because the
# APK is debuggable.
if [ ! -s "result-api$api.json" ]; then
  adb shell run-as com.sachinbaria.easyvoice cat files/piper-emulator-result.json > "result-api$api.json" 2>/dev/null || true
fi
# AND LAST, THE COPY THE TEST PUT IN THE LOG. A file is not always reachable from
# outside -- API 30 gave up neither the external copy nor the one inside the app in
# run 51124481086, so its row arrived with no numbers while its tests had passed.
if [ ! -s "result-api$api.json" ] || [ "$(head -c 1 "result-api$api.json")" != "{" ]; then
  adb logcat -d -s 'PIPER-EMULATOR:*' | grep 'PIPER-RESULT ' | tail -1 | sed 's/.*PIPER-RESULT //' > "result-api$api.json" 2>/dev/null || true
fi
# A FILE THAT IS NOT THERE IS SAID, NOT LEFT EMPTY: an empty file made the report
# job print "Expecting value: line 1 column 1" in place of a note.
if [ ! -s "result-api$api.json" ] || [ "$(head -c 1 "result-api$api.json")" != "{" ]; then
  printf '{"api": %s, "result_missing": true}\n' "$api" > "result-api$api.json"
fi

# THE ENGINE'S OWN WORDS. EasyVoiceLogger tags everything "EasyVoice", so this is the
# engine's log and nothing else -- not a grep for the word "piper" over a whole log,
# which is how the first version of this ended up printing a carrier-config dump.
{
  echo "### API $api: what the engine said"
  echo '```'
  adb logcat -d -s 'EasyVoice:*' | tail -60 || true
  echo '```'
} >> "$summary"

exit "$status"
