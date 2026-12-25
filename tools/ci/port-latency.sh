#!/usr/bin/env bash
# THE EMULATOR SIDE OF .github/workflows/port-latency.yml (2026-12-25).
#
# Installs the two APKs, runs PortLatencyTest, and prints the phase marks the
# test and the patched service wrote, so the job log carries the measurement
# itself. The logcat file is uploaded as an artifact as well: the printed lines
# are for reading, the file is the evidence.
#
# THIS IS A MEASUREMENT, NOT A GATE. Nothing here asserts a timing, and a slow
# run is not a red run. It writes its status so the workflow can tell a test
# that did not run from a test that ran.
set -uo pipefail

api=${1:?usage: port-latency.sh <api> <app.apk> <test.apk>}
app_apk=${2:?}
test_apk=${3:?}
runner=com.sachinbaria.easyvoice.test/androidx.test.runner.AndroidJUnitRunner

echo "device: $(adb get-state 2>&1), boot completed: $(adb shell getprop sys.boot_completed 2>&1 | tr -d '\r')"
echo "sdk: $(adb shell getprop ro.build.version.sdk 2>&1 | tr -d '\r'), abi: $(adb shell getprop ro.product.cpu.abi 2>&1 | tr -d '\r')"
echo "default engine: $(adb shell settings get secure tts_default_synth 2>&1 | tr -d '\r')"
echo "installed engines: $(adb shell pm query-services -a android.intent.action.TTS_SERVICE 2>&1 | grep -c 'packageName=' || true)"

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
adb shell am instrument -w -r -e class com.sachinbaria.easyvoice.PortLatencyTest "$runner" \
    > "instrument-api$api.log" 2>&1
instrument_status=$?
adb logcat -d -v time > "logcat-api$api.txt" || true
adb logcat -d -b events -v time > "events-api$api.txt" || true

echo "instrument status: $instrument_status"
echo "### PortLatencyTest on API $api"
echo '```'
tail -30 "instrument-api$api.log"
echo '```'

# THE MEASUREMENT, IN ORDER, WITH THE SERVICE'S OWN LINES KEPT ALONGSIDE IT. The
# marks are what the reader subtracts; the EasyVoice lines around them say which
# phase was running, so a mark is never a bare number.
echo "### marks"
echo '```'
grep -E 'LAT\||CLD2 loaded|detector checks|piper hold|Scan: |PORT ' "logcat-api$api.txt" \
    | sed -E 's/^([0-9-]+ [0-9:.]+) +[0-9]+ +[0-9]+ [A-Z]\//\1 /' \
    | tail -150
echo '```'

status=$instrument_status
if ! grep -qE '^OK \([0-9]+ tests?\)' "instrument-api$api.log"; then
    echo "::error::the instrumentation did not finish green on API $api (status $instrument_status)"
    status=1
fi
if ! grep -q 'LAT|test|done' "logcat-api$api.txt"; then
    echo "::error::the test did not reach its last mark, so the measurement is incomplete"
    status=1
fi

echo "$status" > "exit-api$api.txt"
echo "verdict: $( [ "$status" = 0 ] && echo green || echo RED )"
