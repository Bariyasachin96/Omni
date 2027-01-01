#!/usr/bin/env bash
# DO THE THREE QUALITY TIERS ACTUALLY SPEAK, ON A DEVICE.
#
#   tools/ci/phonon-tiers.sh <app-debug.apk> <app-debug-androidTest.apk>
#
# Run inside an x86_64 emulator by .github/workflows/phonon-tiers.yml. The test it runs,
# app/src/androidTest/.../PhononTierTest.kt, builds one checkpoint folder per tier - config.json,
# tokenizer.json and exactly ONE weight file - downloads the 31m-en files from the Hub (open, Apache-2.0, no token),
# and calls the app's own PhononTTS.load + speak for each, requiring non-empty audio and a non-zero peak.
#
# WHY THIS IS A SCRIPT AND NOT LINES IN THE WORKFLOW. The emulator action runs its `script:` block one line at a time
# in a fresh shell, so shell state does not survive a line and a status captured on one line is empty on the next -
# that is how run 51101107027 reported twelve green jobs over twelve failed test runs. One bash process keeps the
# status, and the job's failure step reads the file it wrote.
set -uo pipefail

app_apk=${1:?app debug apk}
test_apk=${2:?test apk}
runner=com.sachinbaria.easyvoice.test/androidx.test.runner.AndroidJUnitRunner
summary=${GITHUB_STEP_SUMMARY:-/dev/null}
status_file=exit-phonon.txt
log=instrument-phonon.log

echo "1" > "$status_file"   # until the instrument says otherwise: a crash here is a failure, not a pass
echo "app APK: $app_apk"
echo "test APK: $test_apk"
echo "device: $(adb get-state 2>&1), boot completed: $(adb shell getprop sys.boot_completed 2>&1 | tr -d '\r')"

# Play Protect's verification adds a minute to every install and can fail outright on a debug APK.
adb shell settings put global verifier_verify_adb_installs 0 >/dev/null 2>&1 || true

adb install -r -t "$app_apk"; app_status=$?
adb install -r -t "$test_apk"; test_status=$?
echo "install status: app $app_status, test $test_status"
if [ "$app_status" -ne 0 ] || [ "$test_status" -ne 0 ]; then
  echo "::error::the APKs did not install (app $app_status, test $test_status)"
  {
    echo "### Phonon tiers: install"
    echo '```'
    echo "app install: $app_status"
    echo "test install: $test_status"
    echo '```'
  } >> "$summary"
  exit 1
fi

adb logcat -c || true
# THREE MODELS, ~222 MB OF DOWNLOADS AND THREE SYNTHESES: the instrument's own default timeout is generous, but this
# is a network test on a runner, so the wall clock here is explicit rather than implied.
# TWO CLASSES, ONE INSTRUMENT: the tiers, and the voice probe that asks the library which model a catalogue voice
# belongs to (PhononVoiceTest). Both need the same APK and the same emulator, so a second boot would be a second
# download of the same 222 MB for no second answer.
timeout 1800s adb shell am instrument -w -r \
  -e class com.sachinbaria.easyvoice.PhononTierTest,com.sachinbaria.easyvoice.PhononVoiceTest,com.sachinbaria.easyvoice.PhononRouteTest,com.sachinbaria.easyvoice.VoiceListShotTest "$runner" > "$log" 2>&1
status=$?
echo "$status" > "$status_file"
echo "instrument exit status: $status"

# The test's own lines carry every figure the verdict needs: per tier, the samples the library reported, the frames
# the callback got and the peak. Printed here so the run's log holds them even when the job is green.
grep -aE "PHONON-TIER|VOICE-PROBE" "$log" || true
tail -30 "$log" || true

adb logcat -d -v time > logcat-phonon.txt || true
# THE SCREENSHOT THE VOICE LIST'S OWN TEST TOOK (2027-01-01): main looks at the list before anything is sent to the owner,
# so the picture leaves the device with the logs rather than staying in the app's folder on an emulator that is about to
# be thrown away.
for shot in voice-list.png voice-list-phonon.png voice-list-scrolled.png voice-list-before.png; do
  adb pull "/sdcard/Android/data/com.sachinbaria.easyvoice/files/$shot" "$shot" 2>/dev/null || true
  if [ -f "$shot" ]; then echo "$shot: $(stat -c%s "$shot") bytes"; else echo "$shot: the test did not leave one"; fi
done

{
  echo "### Phonon tiers (31m-en: q4k / q8 / safetensors)"
  echo '```'
  grep -aE "PHONON-TIER|VOICE-PROBE" "$log" || echo "no PHONON-TIER lines -- the test did not reach a tier"
  echo '```'
  echo "instrument exit status: $status"
} >> "$summary"

if [ "$status" -ne 0 ] || ! grep -qE '^OK \([0-9]+ tests?\)' "$log"; then
  why=$(grep -m1 -E 'AssertionError|FAILURES!!!|Exception|error:' "$log" | cut -c1-400)
  echo "::error::the Phonon tier test did not pass (instrument status $status)${why:+ -- $why}"
  exit 1
fi
echo "phonon-tiers: every tier loaded and produced audio"
