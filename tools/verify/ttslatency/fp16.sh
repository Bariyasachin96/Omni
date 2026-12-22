#!/usr/bin/env bash
# FLOAT16 AGAINST FLOAT32, ON ONE DEVICE, IN ONE BOOT (draft, not run yet).
#
#   tools/verify/ttslatency/fp16.sh [--serial emulator-5554] \
#       [--app app/build/outputs/apk/debug/app-debug.apk] \
#       [--test app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk]
#
# It runs the existing latency test twice on the same device with the same
# APKs and the same corpus, changing ONE thing between the runs: the voice file
# on disk. Both runs use the voice the harness already prefers, en_US-amy-low,
# because TtsLatencyTest.ensureVoice() takes any installed voice with that key.
#
#   phase fp32  the file the app downloads today (rhasspy's en_US-amy-low)
#   phase fp16  the same voice converted weight-only to float16 (fp16voice.py)
#
# The voice is installed the way a download would leave it: its folder under
# files/piper/voices/<key>/ with the model, the config and voice.json, written
# through `run-as` on a debug build. Nothing in the app is changed and the
# catalog is not touched: this measures the file format, not a download path.
#
# WHAT IT REPORTS: cold ttfa (which carries the model load), the derived model
# load, and the warm ttfa/total medians for the label, the sentence and the
# paragraph, for both files, plus voice.bytes from each report so the two runs
# cannot be confused. The numbers belong to this device only.
#
# AND IT DOES NOT MEASURE THE SOUND. This harness times the two files; it says
# nothing about whether the fp16 voice still sounds like the fp32 one. A
# weight-only conversion is expected to sound the same and the owner has already
# heard an offline A/B he called identical, but that is not a device measurement
# and this script is not evidence for it. A sample-for-sample comparison of the
# two models, the way TtsMeasureTest compares two optimisation levels, is still
# to be added; until it is, read every number here as speed only.
#
# NEEDS: adb, a booted device or emulator, the two APKs already built
# (:app:assembleDebug :app:assembleDebugAndroidTest, with -PevLatencyX86 on an
# x86_64 emulator), curl, and python3 with onnx.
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
# a protobuf, not a page: an HTML body starts with '<', and a real voice is tens of megabytes.
fetch_once() {   # $1 = url, $2 = path, $3 = minimum bytes
  curl -sSL --fail --retry 3 -o "$2" "$1" || { echo "download failed: $1" >&2; rm -f "$2"; exit 1; }
  if [ ! -s "$2" ] || [ "$(stat -c %s "$2")" -lt "$3" ]; then echo "downloaded file too small: $2" >&2; exit 1; fi
  if [ "$(head -c 1 "$2")" = "<" ]; then echo "downloaded file is HTML, not a model: $2" >&2; rm -f "$2"; exit 1; fi
}
[ -s "$WORK/$VOICE.fp32.onnx" ] || fetch_once "$MODEL_URL" "$WORK/$VOICE.fp32.onnx" 1000000
[ -s "$WORK/$VOICE.onnx.json" ] || fetch_once "$CONFIG_URL" "$WORK/$VOICE.onnx.json" 100
python3 "$HERE/fp16voice.py" "$WORK/$VOICE.fp32.onnx" "$WORK/$VOICE.fp16.onnx"

# voice.json is the entry a finished download leaves behind; the fields
# readInstalled() needs are key, language, quality and files.
write_entry() {   # $1 = model bytes, $2 = where to write
  python3 - "$1" "$(stat -c %s "$WORK/$VOICE.onnx.json")" "$2" <<'PY'
import json, sys
model_bytes, config_bytes, out = int(sys.argv[1]), int(sys.argv[2]), sys.argv[3]
entry = {
    "key": "en_US-amy-low", "name": "amy", "quality": "low", "num_speakers": 1, "speaker_id_map": {},
    "language": {"code": "en_US", "family": "en", "region": "US", "name_native": "English",
                 "name_english": "English", "country_english": "United States"},
    "files": {"en_US-amy-low.onnx": {"size_bytes": model_bytes},
              "en_US-amy-low.onnx.json": {"size_bytes": config_bytes}},
}
json.dump(entry, open(out, 'w'))
PY
}

install_voice() {   # $1 = model file
  local model=$1
  write_entry "$(stat -c %s "$model")" "$WORK/voice.json"
  "${ADB[@]}" uninstall $PKG >/dev/null 2>&1 || true
  "${ADB[@]}" install -r "$APP_APK" >/dev/null
  "${ADB[@]}" install -r "$TEST_APK" >/dev/null
  "${ADB[@]}" push "$model" /data/local/tmp/voice.onnx >/dev/null
  "${ADB[@]}" push "$WORK/$VOICE.onnx.json" /data/local/tmp/voice.onnx.json >/dev/null
  "${ADB[@]}" push "$WORK/voice.json" /data/local/tmp/voice.json >/dev/null
  "${ADB[@]}" shell "run-as $PKG mkdir -p files/piper/voices/$VOICE"
  "${ADB[@]}" shell "run-as $PKG sh -c 'cat /data/local/tmp/voice.onnx > files/piper/voices/$VOICE/$VOICE.onnx'"
  "${ADB[@]}" shell "run-as $PKG sh -c 'cat /data/local/tmp/voice.onnx.json > files/piper/voices/$VOICE/$VOICE.onnx.json'"
  "${ADB[@]}" shell "run-as $PKG sh -c 'cat /data/local/tmp/voice.json > files/piper/voices/$VOICE/voice.json'"
}

measure() {   # $1 = tag
  "${ADB[@]}" logcat -c || true
  "${ADB[@]}" shell am instrument -w -e evLatency 1 -e class $PKG.TtsLatencyTest $RUNNER \
    > "$WORK/$1.instrument.txt" 2>&1 || true
  # THE ENGINE'S OWN REASON, kept even when the report says nothing (run 51168121837: every utterance
  # failed with onError -3 and the artifact had no logcat to say why).
  "${ADB[@]}" logcat -d -v brief 2>/dev/null | grep -iE "piper|espeak|easyvoice|AndroidRuntime|ORT|onnx" \
    > "$WORK/$1.logcat.txt" || true
  "${ADB[@]}" shell "run-as $PKG cat files/tts-latency.json" > "$WORK/$1.json" || true
  [ -s "$WORK/$1.json" ] || { echo "no report for $1, see $WORK/$1.instrument.txt and $WORK/$1.logcat.txt" >&2; exit 1; }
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

install_voice "$WORK/$VOICE.fp32.onnx"; measure fp32
install_voice "$WORK/$VOICE.fp16.onnx"; measure fp16

python3 - "$WORK/fp32.json" "$WORK/fp16.json" <<'PY'
import json, sys
a, b = (json.load(open(p)) for p in sys.argv[1:3])
def row(tag, r):
    s = r['summary']
    print(f"{tag:5s} bytes {r['voice']['bytes']:>10,}  cold ttfa {r['cold']['ttfa']:8.1f} ms  "
          f"model load {r['derived']['modelLoadMs']:7.1f} ms  " +
          '  '.join(f"{k} ttfa {s[k]['ttfa']['median']:6.1f} / total {s[k]['total']['median']:7.1f}" for k in s))
print(f"device {a['device']['model']} sdk {a['device']['sdkInt']}  voice {a['voice']['key']}")
row('fp32', a); row('fp16', b)
PY
