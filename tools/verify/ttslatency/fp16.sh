#!/usr/bin/env bash
# FLOAT16 AGAINST FLOAT32, ON ONE DEVICE, IN ONE BOOT.
#
#   tools/verify/ttslatency/fp16.sh [--serial emulator-5554] \
#       [--app app/build/outputs/apk/debug/app-debug.apk] \
#       [--test app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk]
#
# It runs the existing latency test twice on the same device with the same APKs
# and the same corpus, changing ONE thing between the runs: the voice model file
# on disk. Both runs use en_US-amy-low, because TtsLatencyTest.ensureVoice()
# prefers that key.
#
#   phase fp32  the file the app downloads today (rhasspy's en_US-amy-low)
#   phase fp16  the same voice converted weight-only to float16 (fp16voice.py)
#
# THE VOICE IS INSTALLED BY THE APP ITSELF (2026-12-23). The first version wrote
# the voice folder with `run-as` and never let the app set up eSpeak NG's data,
# so every utterance in both phases ended in onError -3 with "eSpeak NG has no
# voice en-us (-4)" in logcat: a green run that measured nothing, and not an fp16
# problem (fp32 failed identically). Now the app downloads one voice the way it
# does for a user (TtsLatencyTest.installVoiceOnly -> PiperVoices.download), which
# leaves eSpeak NG's data, the voice's config and its voice.json in place. The
# phases then touch ONE file: the model. Between the phases the model and
# everything derived from it (the two halves a split writes, split.json,
# split.failed) are removed and the phase's own model is put in their place, so
# each phase starts from the same state: the app's own voice folder, a whole
# model, eSpeak NG's data ready, same boot, same APKs.
#
# WHAT IT REPORTS: cold ttfa (which carries the model load), the derived model
# load, the warm ttfa/total medians for the label, the sentence and the
# paragraph, for both files, voice.bytes from each report (the model plus its
# config as they were when the run started) so the two runs cannot be confused,
# and whether the voice ended split for streaming in that phase.
#
# AND WHETHER THE SOUND CHANGED (2026-12-23). TtsFp16QualityTest loads the two
# model files side by side and runs both on the SAME input ids with noise at
# zero, then compares the samples one for one: it reports how many samples
# differ and the worst difference between them. What that is NOT: a listening
# test, and not the phonemes of a sentence -- the input is one fixed id
# sequence (PiperEngine's phonemisation is private to the app), so it says the
# two FILES agree on that input, not that the two voices read a paragraph
# identically. The offline A/B on real text (identical length, SNR 25.5/32.8 dB,
# correlation 0.9986/0.9997) is the other half of the evidence.
#
# NEEDS: adb, a booted device or emulator, the two APKs already built
# (:app:assembleDebug :app:assembleDebugAndroidTest, with -PevLatencyX86 on an
# x86_64 emulator), curl, and python3 with onnx AND numpy (fp16voice.py imports
# both; the workflow installs both).
set -euo pipefail

HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
SERIAL=""
APP_APK="$ROOT/app/build/outputs/apk/debug/app-debug.apk"
TEST_APK="$ROOT/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
WORK="${EV_FP16_WORK:-$ROOT/tools/.cache/fp16}"
PKG=com.sachinbaria.easyvoice
RUNNER=$PKG.test/androidx.test.runner.AndroidJUnitRunner
VOICE=en_US-amy-low
VOICE_DIR="files/piper/voices/$VOICE"
MODEL_URL=https://huggingface.co/rhasspy/piper-voices/resolve/main/en/en_US/amy/low/en_US-amy-low.onnx
CONFIG_URL=https://huggingface.co/rhasspy/piper-voices/resolve/main/en/en_US/amy/low/en_US-amy-low.onnx.json

while [ $# -gt 0 ]; do
  case "$1" in
    --serial) SERIAL=$2; shift 2 ;;
    --app) APP_APK=$2; shift 2 ;;
    --test) TEST_APK=$2; shift 2 ;;
    *) echo "unknown option: $1" >&2; exit 2 ;;
  esac
done
ADB=(adb)
[ -n "$SERIAL" ] && { ADB=(adb -s "$SERIAL"); export ANDROID_SERIAL=$SERIAL; }
"${ADB[@]}" get-state >/dev/null
for f in "$APP_APK" "$TEST_APK"; do [ -s "$f" ] || { echo "missing APK: $f" >&2; exit 2; }; done

mkdir -p "$WORK"
# --fail, AND A CHECK ON WHAT ARRIVED (2026-12-23): without it a 404 or an error page was written into
# the model file and curl still exited 0, and the "[ -s ] ||" guard then skipped the download on every
# later run - so the measurement failed inside the engine with no hint why. A downloaded model must be
# a protobuf, not a page: an HTML body starts with '<', and a real voice is tens of megabytes. A file
# that fails either check is DELETED, so the next run fetches it again instead of reusing it.
fetch_once() {   # $1 = url, $2 = path, $3 = minimum bytes
  curl -sSL --fail --retry 3 -o "$2" "$1" || { echo "download failed: $1" >&2; rm -f "$2"; exit 1; }
  if [ ! -s "$2" ] || [ "$(stat -c %s "$2")" -lt "$3" ]; then echo "downloaded file too small: $2" >&2; rm -f "$2"; exit 1; fi
  if [ "$(head -c 1 "$2")" = "<" ]; then echo "downloaded file is HTML, not a model: $2" >&2; rm -f "$2"; exit 1; fi
}
[ -s "$WORK/$VOICE.fp32.onnx" ] || fetch_once "$MODEL_URL" "$WORK/$VOICE.fp32.onnx" 1000000
[ -s "$WORK/$VOICE.onnx.json" ] || fetch_once "$CONFIG_URL" "$WORK/$VOICE.onnx.json" 100
python3 "$HERE/fp16voice.py" "$WORK/$VOICE.fp32.onnx" "$WORK/$VOICE.fp16.onnx"

# The app's own files, as its own uid. A debug build only: run-as is the debug flag.
# Every argument is joined into one sh -c string, so a path with a space or a quote in it would
# break silently. Everything passed here today is a fixed path under the app's files dir; anything
# that stops being fixed needs quoting thought through, not another argument.
as_app() { "${ADB[@]}" shell "run-as $PKG sh -c '$*'"; }

install_apks() {
  # Uninstalled first, so nothing of an earlier run is left in files/.
  "${ADB[@]}" uninstall $PKG >/dev/null 2>&1 || true
  "${ADB[@]}" install -r "$APP_APK" >/dev/null
  "${ADB[@]}" install -r "$TEST_APK" >/dev/null
}

# THE APP DOWNLOADS THE VOICE, AND NOTHING ELSE HAPPENS (2026-12-23). The download is what puts eSpeak
# NG's data on the phone (PiperVoices.download -> PiperEngine.awaitLanguage); the model is then taken
# out of the folder anyway, because each phase puts its own in.
setup_voice() {
  "${ADB[@]}" logcat -c || true
  "${ADB[@]}" shell am instrument -w -e evInstallVoice 1 \
    -e class $PKG.TtsLatencyTest#installVoiceOnly $RUNNER > "$WORK/setup.instrument.txt" 2>&1 || true
  "${ADB[@]}" shell "run-as $PKG ls $VOICE_DIR" > "$WORK/setup.files.txt" 2>&1 || true
  for f in voice.json "$VOICE.onnx.json"; do
    grep -qx "$f" "$WORK/setup.files.txt" || {
      echo "the app did not install the voice ($f missing from $VOICE_DIR): see $WORK/setup.instrument.txt" >&2
      exit 1
    }
  done
  "${ADB[@]}" shell "run-as $PKG ls files/piper/espeak/espeak-ng-data" > "$WORK/setup.espeak.txt" 2>&1 || true
  [ -s "$WORK/setup.espeak.txt" ] || {
    echo "eSpeak NG's data is not on the phone after the app's own download: see $WORK/setup.espeak.txt" >&2
    exit 1
  }
}

# One phase starts from a whole model and nothing derived from an older one: the two halves a split
# writes, its marker, and its failure marker all go, so the model on disk is the only thing that can
# decide what the phase speaks.
reset_model() {
  as_app "rm -f $VOICE_DIR/$VOICE.onnx $VOICE_DIR/$VOICE.encoder.onnx $VOICE_DIR/$VOICE.decoder.onnx $VOICE_DIR/split.json $VOICE_DIR/split.json.part $VOICE_DIR/split.failed"
}

push_model() {   # $1 = model file
  "${ADB[@]}" push "$1" /data/local/tmp/voice.onnx >/dev/null
  as_app "cat /data/local/tmp/voice.onnx > $VOICE_DIR/$VOICE.onnx"
}

measure() {   # $1 = tag
  # THE REPORT ON THE PHONE GOES FIRST (2026-12-23). `run-as cat` returns whatever file is there, and
  # nothing else removes it between phases: install_apks uninstalls once at the start, reset_model
  # touches only the voice folder, and the phases run back to back. An instrumentation that failed to
  # start would therefore hand back the OTHER phase's report, the all-measured check would pass on it,
  # and the table would print two identical rows for two different files -- the same shape as the
  # green run that measured nothing, which this file's header records fixing once. A phase now has to
  # produce its own report or fail.
  as_app "rm -f files/tts-latency.json"
  "${ADB[@]}" logcat -c || true
  "${ADB[@]}" shell am instrument -w -e evLatency 1 \
    -e class $PKG.TtsLatencyTest#measureLatency $RUNNER \
    > "$WORK/$1.instrument.txt" 2>&1 || true
  # THE ENGINE'S OWN REASON, kept even when the report says nothing (run 51168121837: every utterance
  # failed with onError -3 and the artifact had no logcat to say why).
  "${ADB[@]}" logcat -d -v brief 2>/dev/null | grep -iE "piper|espeak|easyvoice|AndroidRuntime|ORT|onnx" \
    > "$WORK/$1.logcat.txt" || true
  "${ADB[@]}" shell "run-as $PKG cat files/tts-latency.json" > "$WORK/$1.json" || true
  [ -s "$WORK/$1.json" ] || { echo "no report for $1, see $WORK/$1.instrument.txt and $WORK/$1.logcat.txt" >&2; exit 1; }
  # What the voice folder held when the phase ended: the halves when it split, the whole model when it
  # could not (split.failed), which is evidence the report does not carry.
  "${ADB[@]}" shell "run-as $PKG ls -l $VOICE_DIR" > "$WORK/$1.files.txt" 2>&1 || true
  # A MEASUREMENT THAT MEASURED NOTHING IS A FAILURE, not a green run (run 51168121837 was green with
  # every timing at -1).
  python3 - "$WORK/$1.json" "$1" <<'PYCHK'
import json, sys
r = json.load(open(sys.argv[1]))
bad = [x for x in r.get('rows', []) if x.get('error') or x.get('ttfaMs', -1) < 0]
if bad:
    print("FAILED: %s measured nothing: %d of %d rows carry an error, first: %s"
          % (sys.argv[2], len(bad), len(r.get('rows', [])), bad[0]), file=sys.stderr)
    sys.exit(1)
print("%s: %d rows, all measured" % (sys.argv[2], len(r.get('rows', []))))
PYCHK
}

# THE TWO FILES, THE SAME INPUT, SAMPLE FOR SAMPLE (2026-12-23). Both models are put where the test
# reads them and the test does the comparison in one process, so nothing but the file differs.
quality() {
  "${ADB[@]}" shell "run-as $PKG mkdir -p files/fp16check"
  "${ADB[@]}" push "$WORK/$VOICE.fp32.onnx" /data/local/tmp/q32.onnx >/dev/null
  "${ADB[@]}" push "$WORK/$VOICE.fp16.onnx" /data/local/tmp/q16.onnx >/dev/null
  as_app "cat /data/local/tmp/q32.onnx > files/fp16check/fp32.onnx"
  as_app "cat /data/local/tmp/q16.onnx > files/fp16check/fp16.onnx"
  as_app "rm -f files/fp16check/quality.json"
  local code=0
  "${ADB[@]}" shell am instrument -w -e evFp16Quality 1 \
    -e class $PKG.TtsFp16QualityTest $RUNNER > "$WORK/quality.instrument.txt" 2>&1 || code=$?
  "${ADB[@]}" shell "run-as $PKG cat files/fp16check/quality.json" > "$WORK/quality.json" 2>/dev/null || true
  # THE TEST'S OWN VERDICT IS THIS RUN'S VERDICT (2026-12-23). The test writes quality.json BEFORE it
  # asserts its bound, so a report on disk says nothing about whether the comparison passed; its exit
  # code does, and so does worstStep below. Without this, a comparison that failed its own bound left
  # the harness green with a printed verdict.
  [ -s "$WORK/quality.json" ] || {
    echo "the quality comparison produced no report, see $WORK/quality.instrument.txt" >&2
    grep -E 'EVFP16|FAILURES|Exception' "$WORK/quality.instrument.txt" >&2 || true
    exit 1
  }
  if [ "$code" -ne 0 ]; then
    echo "the quality comparison failed (am instrument exited $code): see $WORK/quality.instrument.txt" >&2
    grep -E 'EVFP16|FAILURES|junit|Exception' "$WORK/quality.instrument.txt" >&2 || true
    exit 1
  fi
  python3 - "$WORK/quality.json" <<'PY'
import json, sys
q = json.load(open(sys.argv[1]))
print("quality: %s" % q['verdict'])
print("  fp32 %s B, %d samples, peak %d   fp16 %s B, %d samples, peak %d"
      % (format(q['fp32Bytes'], ','), q['samples'], q['fp32Peak'],
         format(q['fp16Bytes'], ','), q['samples'], q['fp16Peak']))
print("  differing samples %d of %d, worst step %d at sample %d"
      % (q['differing'], q['samples'], q['worstStep'], q['worstAt']))
# The test's bound, checked here too: this file is the run's script, so its exit code is the run's.
if q['worstStep'] > 3277:
    print("FAILED: the two files differ by more than a tenth of full scale", file=sys.stderr)
    sys.exit(1)
PY
}

install_apks
setup_voice
reset_model; push_model "$WORK/$VOICE.fp32.onnx"; measure fp32
reset_model; push_model "$WORK/$VOICE.fp16.onnx"; measure fp16
quality

python3 - "$WORK/fp32.json" "$WORK/fp16.json" <<'PY'
import json, sys
a, b = (json.load(open(p)) for p in sys.argv[1:3])
def row(tag, r):
    s = r['summary']
    print(f"{tag:5s} bytes {r['voice']['bytes']:>10,}  cold ttfa {r['cold']['ttfa']:8.1f} ms  "
          f"model load {r['derived']['modelLoadMs']:7.1f} ms  split {str(r.get('split')):5s}  " +
          '  '.join(f"{k} ttfa {s[k]['ttfa']['median']:6.1f} / total {s[k]['total']['median']:7.1f}" for k in s))
print(f"device {a['device']['model']} sdk {a['device']['sdkInt']}  voice {a['voice']['key']}")
row('fp32', a); row('fp16', b)
PY
