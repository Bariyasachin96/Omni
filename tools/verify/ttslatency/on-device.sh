#!/usr/bin/env bash
# Measure on the device that is already connected, with the APKs already built.
#
#   tools/verify/ttslatency/on-device.sh [report.json]
#
# Separate from run.sh because CI's emulator action runs the commands of its
# script one line at a time: a multi-line if/then in there is a shell syntax
# error (run 51111653199), and a `connectedDebugAndroidTest` task UNINSTALLS the
# app when it finishes, so `run-as` then answers "unknown package" and the
# report is gone with it. This installs the two APKs, runs the instrumentation
# directly with `am instrument`, and reads the report while the app is still
# installed.
#
# Exit status: 0 only when the test passed AND a report was printed.
set -uo pipefail

HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
PKG=com.sachinbaria.easyvoice
TEST=$PKG.TtsLatencyTest
REPORT=${1:-$ROOT/tools/.cache/tts-latency.json}
APK=$ROOT/app/build/outputs/apk/debug/app-debug.apk
TEST_APK=$ROOT/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk

for f in "$APK" "$TEST_APK"; do
  [ -f "$f" ] || { echo "missing $f -- build it first: ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest -PevLatencyX86" >&2; exit 2; }
done

adb install -r -t "$APK" || exit 1
adb install -r -t "$TEST_APK" || exit 1

OUT=$(mktemp)
# -e evLatency 1 is the gate: the test skips itself unless the run asks for the
# measurement, so it never runs inside every build's emulator job (2026-12-22).
adb shell am instrument -w -e class "$TEST" -e evLatency 1 "$PKG.test/androidx.test.runner.AndroidJUnitRunner" | tee "$OUT"
if grep -q "FAILURES\|INSTRUMENTATION_FAILED\|Error:" "$OUT"; then
  echo "the instrumentation run failed" >&2
  status=1
else
  status=0
fi

mkdir -p "$(dirname "$REPORT")"
rm -f "$REPORT"
# The app's own files dir, which adb reads on a debug build with run-as; the
# external copy is the fallback for an image where that is the only one.
adb shell run-as "$PKG" cat files/tts-latency.json > "$REPORT" 2>/dev/null
if [ ! -s "$REPORT" ]; then
  adb pull "/sdcard/Android/data/$PKG/files/tts-latency.json" "$REPORT" >/dev/null 2>&1
fi
if [ ! -s "$REPORT" ]; then
  echo "the test wrote no report on the device; its log:" >&2
  adb logcat -d -s EVLATENCY:* | tail -80 >&2
  exit 1
fi

python3 "$HERE/report.py" "$REPORT" ${BASELINE:+--baseline "$BASELINE"}
exit $status
