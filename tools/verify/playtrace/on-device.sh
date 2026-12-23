#!/usr/bin/env bash
# THE PLAYBACK LINE AND THE FOREGROUND READ, OFF A DEVICE (2026-12-23)
#
#   tools/verify/playtrace/on-device.sh [outdir]
#
# The trace in InAppPlayer logs one INFO line per chunk -- "playback ended: ..." --
# carrying the producer's gaps, the time inside AudioTrack.write, the starvation
# windows and the track's own underrun count. The foreground lookup logs "foreground
# read: <n> ms, answer <pkg>" through EasyVoiceLogger.debug. Both are file-log only,
# and both need logging on, so this turns the owner's own logging switch on from adb
# and then speaks through the app with the app's instrumentation test, which is the
# only way to get real utterances on an emulator without a screen reader.
#
# WHY THE SETTINGS ARE WRITTEN AS BYTES. There is no adb command for a DataStore
# preference, and the Advanced screen's toggle needs a tap. The store is one protobuf
# (androidx.datastore.preferences: a map<string, Value> in field 1, Value's string in
# field 5 and its bool in field 1), so the file is written directly, before the
# process starts, and the app reads it like any other settings file. A malformed file
# is replaced with an empty one by the app's own corruption handler, so the failure
# mode is "logging is off and no line appears", which the script reports rather than
# hiding.
#
# THE PER-APP SETUP IS WHAT MAKES THE FOREGROUND READ RUN AT ALL: the lookup is only
# called with per-app voices on, a non-empty app list and Usage Access granted, so
# both this app and the test package get one language each.
set -uo pipefail

HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
PKG=com.sachinbaria.easyvoice
TEST_PKG=$PKG.test
OUT=${1:-$ROOT/playback-out}
APK=$ROOT/app/build/outputs/apk/debug/app-debug.apk
TEST_APK=$ROOT/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
mkdir -p "$OUT"

for f in "$APK" "$TEST_APK"; do
  [ -f "$f" ] || { echo "missing $f -- build it first: ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest -PevLatencyX86" >&2; exit 2; }
done

say() { printf '%s\n' "$*"; }

adb wait-for-device
n=0
until [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ]; do
  n=$((n + 1)); [ "$n" -gt 120 ] && { echo "the emulator never finished booting" >&2; exit 1; }
  sleep 2
done

say "installing the app and its instrumentation"
adb install -r -t "$APK" || exit 1
adb install -r -t "$TEST_APK" || exit 1

# ---- the settings, written as the store's own protobuf ----------------------
# THE KEYS GO INTO THE STORE THE APP ALREADY MADE, NOT INSTEAD OF IT (2026-12-23). The first
# run replaced the whole settings file with four keys, which threw away the setup the app needs
# before it reaches the player - and the log came back empty, so logging never came on either.
# The app is started once here so its own store exists; its bytes are kept and the keys are
# appended, and a protobuf map reads repeated entries with the last one winning.
say "letting the app create its own settings, then adding the switches to them"
adb shell am start -n "$PKG/.MainActivity" >/dev/null 2>&1 || true
sleep 20
adb shell am force-stop "$PKG" >/dev/null 2>&1 || true
adb shell run-as "$PKG" cat files/datastore/easy_voice_settings.preferences_pb > "$OUT/settings-existing.pb" 2>/dev/null || true
say "  the app's own store: $(wc -c < "$OUT/settings-existing.pb") bytes"
say "writing the settings: logging on, per-app voices on, a setup for both packages"
python3 - "$OUT/settings.pb" "$OUT/settings-existing.pb" <<'PY'
import sys
out = sys.argv[1]

def varint(n):
    b = b''
    while True:
        x = n & 0x7f
        n >>= 7
        b += bytes([x | (0x80 if n else 0)])
        if not n:
            return b

def entry(key, value):
    # PreferenceMap.preferences is map<string, Value> = field 1, and a map entry is
    # key = field 1 (string), value = field 2 (message).
    k = key.encode()
    payload = b'\x0a' + varint(len(k)) + k + b'\x12' + varint(len(value)) + value
    return b'\x0a' + varint(len(payload)) + payload

def bool_value(v):
    return b'\x08' + (b'\x01' if v else b'\x00')          # Value.boolean = field 1

def string_value(s):
    b = s.encode()
    return b'\x2a' + varint(len(b)) + b                   # Value.string = field 5

data = b''
existing = b''
if len(sys.argv) > 2:
    try:
        existing = open(sys.argv[2], 'rb').read()
    except Exception:
        existing = b''
data += existing
data += entry('logging_enabled', bool_value(True))
data += entry('per_app_voice', bool_value(True))
data += entry('per_app_list', string_value('com.sachinbaria.easyvoice,com.sachinbaria.easyvoice.test'))
data += entry('app_com.sachinbaria.easyvoice_langs', string_value('eng'))
data += entry('app_com.sachinbaria.easyvoice.test_langs', string_value('eng'))
open(out, 'wb').write(data)
print('  %d bytes' % len(data))
PY
[ -s "$OUT/settings.pb" ] || { echo "could not write the settings file" >&2; exit 1; }
adb push "$OUT/settings.pb" /data/local/tmp/ev-settings.pb >/dev/null || exit 1
adb shell "cat /data/local/tmp/ev-settings.pb | run-as $PKG sh -c 'mkdir -p files/datastore; cat > files/datastore/easy_voice_settings.preferences_pb'" || exit 1
say "  the settings store now holds: $(adb shell run-as "$PKG" ls -l files/datastore 2>/dev/null | tr -d '\r' | tail -1)"

# Usage Access, or the foreground lookup is never called.
adb shell appops set "$PKG" GET_USAGE_STATS allow >/dev/null 2>&1 || true
say "  usage access: $(adb shell appops get "$PKG" GET_USAGE_STATS 2>/dev/null | tr -d '\r')"

# Easy Voice as the engine, and the log file cleared so every line in it is this run.
adb shell settings put secure tts_default_synth "$PKG" >/dev/null 2>&1 || true
adb shell run-as "$PKG" sh -c 'rm -f files/logs/easy_voice.log' >/dev/null 2>&1 || true
adb logcat -c || true

# ---- the utterances --------------------------------------------------------
say "running the instrumentation (it speaks through the app)"
adb shell am instrument -w -e class "$PKG.TtsLatencyTest" -e evLatency 1 \
  "$TEST_PKG/androidx.test.runner.AndroidJUnitRunner" > "$OUT/instrument.txt" 2>&1
tail -6 "$OUT/instrument.txt" | sed 's/^/  /'

# ---- what the app wrote ----------------------------------------------------
adb shell run-as "$PKG" cat files/logs/easy_voice.log > "$OUT/easy_voice.log" 2>/dev/null || true
adb logcat -d > "$OUT/logcat.txt" 2>/dev/null || true

say ""
say "== the playback line, verbatim (the last three)"
# LOGCAT IS THE SOURCE THAT ALWAYS HAS IT: the trace logs at INFO, which the logger sends to
# logcat whether or not logging is on. The file is read first because it carries the app's own
# timestamp.
if grep -qF 'playback ended:' "$OUT/easy_voice.log" 2>/dev/null; then
  grep -F 'playback ended:' "$OUT/easy_voice.log" | tail -3
elif grep -aqF 'playback ended:' "$OUT/logcat.txt" 2>/dev/null; then
  say "  (from logcat: logging was off, so the app's own file has no lines)"
  grep -aF 'playback ended:' "$OUT/logcat.txt" | tail -3 | sed -E 's/^[0-9-]+ [0-9:.]+ +[0-9]+ +[0-9]+ I EasyVoice: //'
else
  say "  no 'playback ended:' line in the app's log."
  say "  That is a finding about this run, not a verdict on the trace: logging may not"
  say "  have been on, or the instrumentation may not have spoken. The instrument output"
  say "  and logcat are in $OUT/."
fi
say ""
say "== the foreground read, in milliseconds (every line)"
if grep -qF 'foreground read:' "$OUT/easy_voice.log"; then
  grep -F 'foreground read:' "$OUT/easy_voice.log" | sed 's/^/  /'
  say ""
  say "  the numbers above, as a list of ms:"
  grep -oF 'foreground read: ' -A0 "$OUT/easy_voice.log" >/dev/null 2>&1 || true
  sed -n 's/.*foreground read: \([0-9]*\) ms.*/\1/p' "$OUT/easy_voice.log" | tr '\n' ' '
  say ""
else
  say "  no 'foreground read:' line in the app's log, so this run cannot answer the"
  say "  millisecond question. The lookup runs only with per-app voices on, a setup for"
  say "  the app in front and Usage Access granted; all three were written above, so if"
  say "  the line is still missing the path was not reached by these utterances."
fi
say ""
say "the app's log, the instrumentation output and logcat are under $OUT/"
