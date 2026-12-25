#!/usr/bin/env bash
# THE EMULATOR SIDE OF .github/workflows/port-wiring.yml: install the two APKs, run
# PortWiringTest, and decide the job on TWO things rather than one (2026-12-25).
#
#   1. the instrumentation's own exit status, and
#   2. the device's logcat, which must carry the three "PORT <what> answered" lines
#      and must not carry a "PORT FALLBACK" line.
#
# Two checks because a test that did not run and a test that ran and saw nothing must
# not look the same: the first shows up as a non-zero status with no OK line, the
# second as a zero status whose logcat has no PORT line. The test asserts the same
# thing against EasyVoiceLogger's own file - the channel the owner reads - and this
# reads logcat, which is the second channel, so one of them failing is a real finding
# rather than a formatting difference.
#
# WHAT THIS GATE PROVES AND DOES NOT: the wiring, and nothing about how speech sounds.
# An emulator has no real engines and no speaker. It does not replace the owner's log
# as evidence of real speech on real hardware.
set -uo pipefail

api=${1:?usage: port-wiring.sh <api> <app.apk> <test.apk>}
app_apk=${2:?}
test_apk=${3:?}
runner=com.sachinbaria.easyvoice.test/androidx.test.runner.AndroidJUnitRunner

echo "device: $(adb get-state 2>&1), boot completed: $(adb shell getprop sys.boot_completed 2>&1 | tr -d '\r')"

# Play Protect's verification adds a minute to every install and can refuse a debug
# APK on newer images.
adb shell settings put global verifier_verify_adb_installs 0 >/dev/null 2>&1 || true

adb install -r -t "$app_apk" > install-app.txt 2>&1
app_status=$?
adb install -r -t "$test_apk" > install-test.txt 2>&1
test_status=$?
echo "install status: app $app_status, test $test_status"
if [ "$app_status" != 0 ] || [ "$test_status" != 0 ]; then
    echo "::error::an APK did not install on API $api (app $app_status, test $test_status)"
    cat install-app.txt install-test.txt
    echo "$app_status" > "exit-api$api.txt"
    exit 0
fi

adb logcat -c || true
adb shell am instrument -w -r -e class com.sachinbaria.easyvoice.PortWiringTest "$runner" \
    > "instrument-api$api.log" 2>&1
instrument_status=$?
adb logcat -d -v time > "logcat-api$api.txt" || true

echo "instrument status: $instrument_status"
echo "### PortWiringTest on API $api"
echo '```'
tail -40 "instrument-api$api.log"
echo '```'

# THE TWO CHECKS. A failure here is written as its own status so the workflow's last
# step can fail the job - the emulator action does not pass a script's status through.
status=$instrument_status

if ! grep -qE '^OK \([0-9]+ tests?\)' "instrument-api$api.log"; then
    echo "::error::the instrumentation did not finish green on API $api (status $instrument_status)"
    status=1
fi

for what in processDirect detectWindowOrSpans nativeFoldAndDetect; do
    if ! grep -q "PORT $what answered" "logcat-api$api.txt"; then
        echo "::error::the device log has no \"PORT $what answered\" line: that entry point was not reached"
        status=1
    fi
done
if grep -q 'PORT FALLBACK' "logcat-api$api.txt"; then
    echo "::error::the device log carries a PORT FALLBACK line: a native call answered instead of the port"
    grep 'PORT FALLBACK' "logcat-api$api.txt" | head -5
    status=1
fi

echo "$status" > "exit-api$api.txt"
echo "verdict: $( [ "$status" = 0 ] && echo green || echo RED )"
