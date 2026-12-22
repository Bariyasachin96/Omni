#!/usr/bin/env bash
# HOW LONG A PIPER UTTERANCE TAKES TO BE HEARD -- time to first audio, the
# whole utterance, cold and warm, on a real device or an emulator.
#
#   tools/verify/ttslatency/run.sh                 # build, install, measure, print, compare
#   tools/verify/ttslatency/run.sh --no-build      # a device that already has the app
#   tools/verify/ttslatency/run.sh --serial emulator-5554
#   tools/verify/ttslatency/run.sh --baseline tools/verify/ttslatency/baseline.json
#
# WHAT IT MEASURES. The test (app/src/androidTest/.../TtsLatencyTest.kt) speaks
# a fixed corpus through PiperEngine -- the real ONNX engine, the real voice on
# the phone -- and reads three numbers off the engine's own callbacks:
#
#   ttfa    speak() -> onStart, which InAppPlayer calls when the first sound has
#           arrived and the track starts: time to first audio.
#   total   speak() -> onDone, the track's end marker: the utterance fully heard
#           (synthesis and playback together).
#   audio   onStart -> onDone: the utterance's own length, so a total far above
#           it says synthesis was still behind when the sound began.
#
# COLD is the steady state a user meets with the engine not loaded (the voice
# on the phone, PiperEngine.trim() just evicted it), so it carries the model
# load; WARM is the same words again, loaded. A warmup utterance pays the
# one-off work first (unpacking eSpeak NG's tables, splitting the voice), so
# neither number includes it.
#
# The service's own path is not in these numbers: INVARIANTS #67 measured it at
# a few milliseconds per utterance (speak -> our speak() 0.29-0.70 ms, chunking
# and detection 2-3 ms for a whole paragraph), so the wait a person feels is
# the engine, which is what this times. The TTS service is exercised separately
# by the accessibility checks and the baseline-profile job.
#
# WHAT A BASELINE IS. baseline.json is one run, committed, with the device it
# ran on. The same device and the same voice produce numbers within a few per
# cent; a different device or voice is a different baseline, not a regression.
# The test prefers en_US-amy-low and downloads it (about 20 MB) when the device
# has no Piper voice, the same way the app downloads one.
#
# NEEDS: a connected device or booted emulator (adb), a JDK 21, and the Android
# SDK with the NDK -- the app's native library is built here. On an x86_64
# emulator the build must carry that ABI: this script passes -PevLatencyX86.
set -euo pipefail

HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
PKG=com.sachinbaria.easyvoice
TEST=$PKG.TtsLatencyTest
SERIAL=""
BUILD=1
BASELINE="$HERE/baseline.json"
REPORT="$ROOT/tools/.cache/tts-latency.json"

while [ $# -gt 0 ]; do
  case "$1" in
    --serial) SERIAL=$2; shift 2 ;;
    --no-build) BUILD=0; shift ;;
    --baseline) BASELINE=$2; shift 2 ;;
    --report) REPORT=$2; shift 2 ;;
    -h|--help) sed -n '2,45p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) echo "unknown option: $1" >&2; exit 2 ;;
  esac
done

ADB=(adb)
[ -n "$SERIAL" ] && ADB=(adb -s "$SERIAL")

if ! "${ADB[@]}" get-state >/dev/null 2>&1; then
  echo "no device: connect a phone (adb devices) or boot an emulator" >&2
  exit 2
fi
ABI=$("${ADB[@]}" shell getprop ro.product.cpu.abi | tr -d '\r')
echo "device $("${ADB[@]}" shell getprop ro.product.model | tr -d '\r') ($ABI), API $("${ADB[@]}" shell getprop ro.build.version.sdk | tr -d '\r')"

cd "$ROOT"
if [ "$BUILD" = 1 ]; then
  echo "building and running $TEST (this also builds the native library)"
  mkdir -p tools/.cache
  # x86_64 is an emulator's ABI; a phone needs nothing extra.
  EXTRA=""
  case "$ABI" in x86_64|x86) EXTRA="-PevLatencyX86" ;; esac
  ANDROID_SERIAL="$SERIAL" bash tools/ci/gradle-retry.sh \
    :app:connectedDebugAndroidTest $EXTRA \
    -Pandroid.testInstrumentationRunnerArguments.class=$TEST 2>&1 | tee "$ROOT/tools/.cache/tts-latency-gradle.log" | tail -40
else
  echo "installing the built test APKs"
  "${ADB[@]}" install -r -t app/build/outputs/apk/debug/app-debug.apk >/dev/null
  "${ADB[@]}" install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk >/dev/null
  "${ADB[@]}" shell am instrument -w -e class "$TEST" "$PKG.test/androidx.test.runner.AndroidJUnitRunner"
fi

# The report lives in the app's own files dir, which adb reads on a debug build
# with run-as; the external copy is the fallback for a build without it.
mkdir -p "$(dirname "$REPORT")"
if ! { "${ADB[@]}" shell run-as $PKG cat files/tts-latency.json > "$REPORT" 2>/dev/null && [ -s "$REPORT" ]; }; then
  "${ADB[@]}" pull /sdcard/Android/data/$PKG/files/tts-latency.json "$REPORT" >/dev/null
fi
echo
echo "report: $REPORT"

if [ -n "$BASELINE" ] && [ -f "$BASELINE" ]; then
  python3 "$HERE/report.py" "$REPORT" --baseline "$BASELINE"
else
  python3 "$HERE/report.py" "$REPORT"
fi
