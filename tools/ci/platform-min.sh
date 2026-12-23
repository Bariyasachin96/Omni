#!/usr/bin/env bash
# WHAT ONE ANDROID LEVEL'S OWN BUFFER MINIMUM IS (2026-12-23).
#
#   bash tools/ci/platform-min.sh <api> <app.apk> <test.apk> [outdir]
#
# The app now prints, on the first track it makes, the platform's own answer:
#   track 16000 Hz: platform minimum <bytes> bytes (<frames> frames, <ms> ms); asked ...
# That number decides whether a buffer floor below the constant can exist on this Android
# version at all - bufferFrames takes maxOf(platform minimum, floor) - and it cannot be
# read from an emulator other than the one at that level.
#
# ONE UTTERANCE, NOT THE SWEEP: TtsLatencyTest with -e evRounds 1 -e evCases 1 speaks once,
# which builds the track and nothing more. The 32-line sweep stays in tts-measure, where it
# belongs, and is run only on the levels whose minimum is BELOW the constant we land.
#
# A LEVEL THAT PRINTS NO LINE FAILS. Twelve green jobs with no numbers in them is exactly
# the trap this file exists to avoid, so the line is required, the minimum must be positive,
# and the utterance must have carried samples - a silent run reads like a pass otherwise.
set -uo pipefail
API=${1:?api level}
APP=${2:?app apk}
TEST=${3:?test apk}
OUT=${4:-artifacts}
PKG=com.sachinbaria.easyvoice
RUNNER=$PKG.test/androidx.test.runner.AndroidJUnitRunner
mkdir -p "$OUT"
fail() { echo "::error::API $API: $*"; exit 1; }

echo "== API $API: installing"
adb install -r -t "$APP"  >/dev/null || fail "the app would not install"
adb install -r -t "$TEST" >/dev/null || fail "the test apk would not install"
adb shell settings put secure tts_default_synth "$PKG" >/dev/null 2>&1 || true
adb logcat -c || true

echo "== API $API: one utterance through the app's own player"
adb shell am instrument -w -r \
  -e class "$PKG.TtsLatencyTest" -e evLatency 1 -e evRounds 1 -e evCases 1 \
  "$RUNNER" > "$OUT/instrument-api$API.txt" 2>&1
tail -3 "$OUT/instrument-api$API.txt" | sed 's/^/  /'
adb logcat -d -v time > "$OUT/logcat-api$API.txt" 2>/dev/null || true

LINE=$(grep -a "platform minimum" "$OUT/logcat-api$API.txt" | head -1 | sed -E 's/^.*EasyVoice: //')
if [ -z "$LINE" ]; then
  echo "  the app never built a track, so this level has no answer:"
  grep -aE "FATAL EXCEPTION|TtsLatencyTest|did not speak" "$OUT/logcat-api$API.txt" | tail -5 | sed 's/^/    /'
  fail "no 'platform minimum' line in the log - this level measured nothing"
fi
echo "  $LINE"

BYTES=$(printf '%s' "$LINE" | sed -nE 's/.*platform minimum ([0-9-]+) bytes.*/\1/p')
FRAMES=$(printf '%s' "$LINE" | sed -nE 's/.*\(([0-9]+) frames,.*/\1/p')
MS=$(printf '%s' "$LINE" | sed -nE 's/.*frames, ([0-9-]+) ms\).*/\1/p')
ASKED=$(printf '%s' "$LINE" | sed -nE 's/.*asked ([0-9]+) frames.*/\1/p')
HELD=$(printf '%s' "$LINE" | sed -nE 's/.*the track holds ([0-9]+) frames.*/\1/p')
[ -n "${BYTES:-}" ] && [ -n "${FRAMES:-}" ] && [ -n "${MS:-}" ] || fail "the line did not parse: $LINE"
[ "$BYTES" -gt 0 ] || fail "the platform answered $BYTES bytes, which is a refusal, not a minimum"

# THE UTTERANCE MUST HAVE CARRIED SOUND, or the track was made and nothing was played.
SAMPLES=$(grep -a "playback ended" "$OUT/logcat-api$API.txt" | sed -nE 's/.*samples ([0-9]+).*/\1/p' | sort -n | tail -1)
[ -n "${SAMPLES:-}" ] && [ "$SAMPLES" -gt 0 ] || fail "no playback line with samples > 0 - the track was made but nothing was spoken"

cat > "$OUT/min-api$API.json" <<JSON
{"api": $API, "bytes": $BYTES, "frames": $FRAMES, "ms": $MS, "asked_frames": ${ASKED:-0}, "held_frames": ${HELD:-0}, "samples": $SAMPLES, "line": "$LINE"}
JSON
echo "  recorded $OUT/min-api$API.json"
