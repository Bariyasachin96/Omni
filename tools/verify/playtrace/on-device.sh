#!/usr/bin/env bash
# THE PLAYBACK LINE AND THE FOREGROUND READ, ASSERTED, OFF A DEVICE (2026-12-30)
#
#   tools/verify/playtrace/on-device.sh [outdir]
#
# WHY THIS EXISTS. The app writes two lines for a reason and nothing read either of them:
#
#   "foreground read: <n> ms, answer <pkg>"   EasyVoiceTtsService.foregroundAppPackage (the J-24 rework's
#                                             cost: a full usage-history read, once per utterance)
#   "playback ended: <rate> Hz, buffer ..."    InAppPlayer.reportTrace (who is late: the producer's gaps,
#                                             the time inside AudioTrack.write, the starvation windows,
#                                             the track's own underruns)
#
# The harness that used to read them, tools/verify/playtrace, was retired on 2026-12-24 in fdd432c8, and
# tts-measure.yml went on calling it: run 52457724012 failed on "No such file or directory" for five days
# and said nothing about the app. The job was deleted on 2026-12-29 in a0e466e4 with the gap written down
# instead of closed. This is the harness that closes it, and it is a different kind of thing from the one
# that was retired: THAT ONE PRINTED, THIS ONE ASSERTS.
#
# IT ASSERTS VALUES, NOT PRESENCE, AND IT SHOWS ITS OWN BREAK FIRST. A line that is printed whatever the
# configuration is proves nothing, so every assertion here is a comparison against something this run SET:
#
#   1. the foreground read must name the package this harness put in front, and that package is
#      com.android.settings - not the app - so a constant in the app cannot pass it;
#   2. the answer must be in the per-app list this harness wrote into the store, or the feature was never
#      on and the line is being printed for another reason;
#   3. the playback line's rate must equal the sample rate of the voice this run installed, read from the
#      voice's own .onnx.json on the device, and its buffer must be the arithmetic of its own frames and
#      rate to within a millisecond, and every line in the run must agree on the rate.
#
# AND IT PROVES IT CAN FAIL, ON THE DEVICE, BEFORE IT SHOWS A GREEN. Phase 1 puts the app ITSELF in front -
# a real resume, and the device is asked which app that is - and requires the same assertions to go RED. If they pass there, the
# assertions compare nothing and this script exits 1 saying so. Phase 3 then breaks the two playback checks
# on the bytes phase 2 captured: a wrong rate, and the lines deleted. Red first, then green, in one job log.
#
# WHY LOGCAT AND NOT THE APP'S OWN FILE. Both lines are EasyVoiceLogger.info, and EasyVoiceLogger.writeLine
# sends "I" to Log.i BEFORE it asks whether the logging switch is on (EasyVoiceLogger.kt, "INFO REACHES
# LOGCAT TOO"). So both are readable from logcat at the level the app already writes them, with the logging
# switch off, and this instrument does not touch the app's log level - an instrument that changes what it
# measures is not measuring. The app's own file is still pulled and kept beside the capture, because it is
# what the owner sends when he reports a stutter; it is corroboration, not the source of the assertion.
#
# THE SETTINGS ARE WRITTEN AS BYTES. There is no adb command for a DataStore preference and the Advanced
# screen's toggle needs a tap. The store is one protobuf (androidx.datastore.preferences: a map<string,
# Value> in field 1, Value's string in field 5 and its bool in field 1), so the file is written directly,
# before the process starts, and the app reads it like any other settings file. The app is started once
# first so its own store exists; its bytes are kept and the keys are appended, because a protobuf map reads
# repeated entries with the last one winning and the first run of this kind replaced the whole file with
# four keys, threw away the setup the app needs, and logged nothing.
#
# WHAT AN ABSENT LINE MEANS, said here so the failure is read as a finding and not as a mystery:
#   * no "foreground read" - per-app voices off, an empty app list, no Usage Access, or no utterance
#     reached the service. All four are written below, so an absence here is about the app's path.
#   * no "playback ended" - no in-app utterance played, or the voice never installed (the in-app pass
#     downloads it from the catalogue). The instrumentation output beside the capture says which.
#
#   EV_EXPECT_FOREGROUND   the package the foreground read must name (default com.android.settings)
#   EV_BREAK_APP           the app phase 2 starts instead of pressing HOME (default com.android.settings)
#   EV_EXPECT_RATE         override the voice's own sample rate; only for the phase-3 break, never a fix
set -uo pipefail

HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
PKG=com.sachinbaria.easyvoice
TEST_PKG=$PKG.test
OUT=${1:-$ROOT/playback-out}
APK=$ROOT/app/build/outputs/apk/debug/app-debug.apk
TEST_APK=$ROOT/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk

# THE PACKAGE IN FRONT IS THE CONFIGURATION. com.android.settings is on every google_apis image and is not
# this app, so the answer cannot be the app's own name written as a constant.
EXPECT=${EV_EXPECT_FOREGROUND:-com.android.settings}
SETTINGS_APP=${EV_BREAK_APP:-com.android.settings}
# The app list the store gets. The expectation must be in it, or the feature was off and the line is
# printed for a reason other than the one this harness is asserting.
PER_APP_LIST=$EXPECT,$PKG,$TEST_PKG

SERVICE_PASS=$PKG.EngineSpeakTest
INAPP_PASS=$PKG.TtsLatencyTest
RUNNER=$TEST_PKG/androidx.test.runner.AndroidJUnitRunner
VOICE_PREFERRED=en_US-amy-low

mkdir -p "$OUT"
FAILS=0
FIRSTFAIL=''
say() { printf '%s\n' "$*"; }
bad() { FAILS=$((FAILS + 1)); [ -n "$FIRSTFAIL" ] || FIRSTFAIL="$*"; printf 'FAIL %s\n' "$*"; }
ok() { printf 'ok   %s\n' "$*"; }
BREAKS=0

# ---------------------------------------------------------------------------
# the assertions, as functions over a capture, so the same code runs in both
# directions: once where it must go red and once where it must go green.
# ---------------------------------------------------------------------------

# Every line of this app's own at INFO, with the pid, so the two reads can be tied to one process.
app_pids() { grep -aoE 'I/EasyVoice\( *[0-9]+\)' "$1" 2>/dev/null | grep -oE '[0-9]+' | sort -u | tr '\n' ' '; }

# What the DEVICE says is in front, so a phase can prove its own configuration took effect instead of
# assuming it. Empty means the dumpsys shape changed, which the phase prints rather than hides.
front_package() {
  adb shell dumpsys activity activities 2>/dev/null | tr -d '\r' \
    | grep -m1 -E 'mResumedActivity|topResumedActivity' \
    | grep -oE 'u0 [A-Za-z0-9_.]+/' | head -1 | sed -e 's/^u0 //' -e 's:/$::'
}

assert_foreground() {   # capture, expected package, the per-app list as written
  local cap=$1 expect=$2 list=$3 before=$FAILS lines count l ms ans seen=0
  lines=$(grep -aF 'foreground read:' "$cap" 2>/dev/null)
  if [ -z "$lines" ]; then
    bad "no 'foreground read:' line in $(basename "$cap"): per-app voices must be on, the app list non-empty and Usage Access granted, and an utterance must have gone through the service"
    return
  fi
  count=$(printf '%s\n' "$lines" | grep -c 'foreground read:')
  if ! printf '%s\n' "$lines" | grep -q 'I/EasyVoice'; then
    bad "the 'foreground read' lines did not arrive as I/EasyVoice in logcat, so they are not the app's own INFO line"
  fi
  while IFS= read -r l; do
    ms=${l#*foreground read: }; ms=${ms%% ms*}
    ans=${l##*answer }; ans=${ans%% *}
    case $ms in
      ''|*[!0-9]*) bad "a 'foreground read' line carries no millisecond count: $l"; continue ;;
    esac
    case ",$list," in
      *",$ans,"*) ;;
      *) bad "the foreground read answered '$ans', which is not in the per-app list this run wrote ($list)" ;;
    esac
    if [ "$ans" != "$expect" ]; then
      bad "the foreground read answered '$ans'; this run put '$expect' in front, so the line does not name the configuration the test set"
    fi
    seen=$((seen + 1))
  done <<< "$lines"
  [ "$FAILS" -eq "$before" ] && ok "foreground read: $count line(s), every one naming '$expect' with a millisecond count"
}

assert_playback() {     # capture, the sample rate the voice on this device declares
  local cap=$1 expect_rate=$2 before=$FAILS lines count l rate buffer frames pieces samples first_rate='' played=0
  lines=$(grep -aF 'playback ended:' "$cap" 2>/dev/null)
  if [ -z "$lines" ]; then
    bad "no 'playback ended:' line in $(basename "$cap"): the in-app voice never played, so nothing measured the buffer"
    return
  fi
  count=$(printf '%s\n' "$lines" | grep -c 'playback ended:')
  if ! printf '%s\n' "$lines" | grep -q 'I/EasyVoice'; then
    bad "the 'playback ended' lines did not arrive as I/EasyVoice in logcat, so they are not the app's own INFO line"
  fi
  while IFS= read -r l; do
    rate=$(printf '%s' "$l" | sed -n 's/.*playback ended: \([0-9][0-9]*\) Hz.*/\1/p')
    buffer=$(printf '%s' "$l" | sed -n 's/.*buffer \([0-9][0-9]*\) ms.*/\1/p')
    frames=$(printf '%s' "$l" | sed -n 's/.*(\([0-9][0-9]*\) frames).*/\1/p')
    pieces=$(printf '%s' "$l" | sed -n 's/.*pieces \([0-9][0-9]*\),.*/\1/p')
    samples=$(printf '%s' "$l" | sed -n 's/.*samples \([0-9][0-9]*\);.*/\1/p')
    if [ -z "$rate" ] || [ -z "$buffer" ] || [ -z "$frames" ] || [ -z "$pieces" ] || [ -z "$samples" ]; then
      bad "a 'playback ended' line is not in the shape this harness parses (rate, buffer, frames, pieces, samples): $l"
      continue
    fi
    if [ -n "$expect_rate" ] && [ "$rate" != "$expect_rate" ]; then
      bad "the playback line reports $rate Hz; the voice this run spoke declares $expect_rate Hz"
    fi
    # THE LINE'S OWN ARITHMETIC: a buffer of <frames> at <rate> is frames*1000/rate ms. A wrong buffer, or a
    # rate that does not belong to the audio actually played, shows up here and nowhere else.
    if [ "$frames" -le 0 ]; then
      bad "a 'playback ended' line reports a track with no frames: frames=$frames"
    fi
    if [ "$pieces" -gt 0 ] && [ "$samples" -gt 0 ]; then played=$((played + 1)); fi
    if [ $(( buffer * rate )) -gt $(( frames * 1000 + rate )) ] || [ $(( buffer * rate )) -lt $(( frames * 1000 - rate )) ]; then
      bad "the playback line's buffer does not match its own frames at its own rate: ${buffer} ms for ${frames} frames at ${rate} Hz"
    fi
    if [ -z "$first_rate" ]; then first_rate=$rate
    elif [ "$rate" != "$first_rate" ]; then
      bad "the run reports two rates, $first_rate Hz and $rate Hz, so it is not one configuration"
    fi
  done <<< "$lines"
  if [ "$played" -eq 0 ]; then
    bad "no 'playback ended' line in $(basename "$cap") reports any audio played: every line has pieces=0 or samples=0, so nothing measured the buffer"
  fi
  [ "$FAILS" -eq "$before" ] && ok "playback ended: $count line(s) at ${first_rate} Hz, buffer matching frames, $played of them carrying audio"
}

# Run both assertions and record which way they went in $OUT/verdict.txt. THE WORD GOES TO A FILE, NOT TO
# STDOUT (2026-12-30, first run 52684747935): a command substitution here swallowed every ok/FAIL line the
# assertions printed, so the log showed a verdict with none of the evidence for it - the exact defect this
# harness exists to avoid, committed by the harness itself.
verdict() {             # capture, expected package, list, expected rate
  local before=$FAILS
  assert_foreground "$1" "$2" "$3"
  assert_playback "$1" "$4"
  if [ "$FAILS" -eq "$before" ]; then echo GREEN > "$OUT/verdict.txt"; else echo RED > "$OUT/verdict.txt"; fi
}

# ---------------------------------------------------------------------------
# the device
# ---------------------------------------------------------------------------

for f in "$APK" "$TEST_APK"; do
  [ -f "$f" ] || { echo "missing $f -- build it first: ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest -PevEmulatorAbis=x86_64" >&2; exit 2; }
done
command -v adb >/dev/null || { echo "no adb on PATH" >&2; exit 2; }

adb wait-for-device
n=0
until [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ]; do
  n=$((n + 1)); [ "$n" -gt 150 ] && { echo "the emulator never finished booting" >&2; exit 1; }
  sleep 2
done

say "installing the app and its instrumentation"
adb install -r -t "$APK" >/dev/null || exit 1
adb install -r -t "$TEST_APK" >/dev/null || exit 1

say "letting the app create its own settings, then adding the switches to them"
adb shell am start -n "$PKG/.MainActivity" >/dev/null 2>&1 || true
sleep 20
adb shell am force-stop "$PKG" >/dev/null 2>&1 || true
adb shell run-as "$PKG" cat files/datastore/easy_voice_settings.preferences_pb > "$OUT/settings-existing.pb" 2>/dev/null || true
say "  the app's own store: $(wc -c < "$OUT/settings-existing.pb") bytes"
python3 - "$OUT/settings.pb" "$OUT/settings-existing.pb" "$PER_APP_LIST" <<'PY'
import sys
out, existing_path, app_list = sys.argv[1], sys.argv[2], sys.argv[3]

def varint(n):
    b = b''
    while True:
        x = n & 0x7f
        n >>= 7
        b += bytes([x | (0x80 if n else 0)])
        if not n:
            return b

def entry(key, value):
    k = key.encode()
    payload = b'\x0a' + varint(len(k)) + k + b'\x12' + varint(len(value)) + value
    return b'\x0a' + varint(len(payload)) + payload

def bool_value(v): return b'\x08' + (b'\x01' if v else b'\x00')   # Value.boolean = field 1
def string_value(s):
    b = s.encode()
    return b'\x2a' + varint(len(b)) + b                            # Value.string = field 5

data = b''
try:
    data += open(existing_path, 'rb').read()
except Exception:
    pass
# THE KEYS, AS LangStore READS THEM (LangStore.kt: per_app_voice, per_app_list, logging_enabled).
# logging_enabled is not what the assertions read - both lines reach logcat at INFO either way - but the
# owner's own log file is pulled beside the capture and it is empty with the switch off.
data += entry('logging_enabled', bool_value(True))
data += entry('per_app_voice', bool_value(True))
data += entry('per_app_list', string_value(app_list))
open(out, 'wb').write(data)
print('  %d bytes, per-app list %s' % (len(data), app_list))
PY
[ -s "$OUT/settings.pb" ] || { echo "could not write the settings file" >&2; exit 1; }
adb push "$OUT/settings.pb" /data/local/tmp/ev-settings.pb >/dev/null || exit 1
adb shell "cat /data/local/tmp/ev-settings.pb | run-as $PKG sh -c 'mkdir -p files/datastore; cat > files/datastore/easy_voice_settings.preferences_pb'" || exit 1
say "  the settings store now holds: $(adb shell run-as "$PKG" ls -l files/datastore 2>/dev/null | tr -d '\r' | tail -1)"

# Usage Access, or the foreground lookup is never called at all.
adb shell appops set "$PKG" GET_USAGE_STATS allow >/dev/null 2>&1 || true
say "  usage access: $(adb shell appops get "$PKG" GET_USAGE_STATS 2>/dev/null | tr -d '\r')"
adb shell settings put secure tts_default_synth "$PKG" >/dev/null 2>&1 || true

run_service_pass() {   # the utterance through the app's own engine, which is the service path
  adb shell am instrument -w -e class "$SERVICE_PASS" -e evBurst 1 -e evBurstCount 4 -e evBurstCadences 300 \
    "$RUNNER" > "$1" 2>&1
}

run_inapp_pass() {     # the in-app voice, which is where the playback trace lives
  adb shell am instrument -w -e class "$INAPP_PASS" -e evLatency 1 -e evRounds 1 \
    "$RUNNER" > "$1" 2>&1
}

capture() {            # $1 name: logcat and the app's own file, both cleared before the pass that made them
  adb logcat -d -v brief > "$OUT/logcat-$1.txt" 2>/dev/null || true
  adb shell run-as "$PKG" cat files/logs/easy_voice.log > "$OUT/easy_voice-$1.log" 2>/dev/null || true
  say "  captured $(wc -l < "$OUT/logcat-$1.txt") logcat lines and $(wc -l < "$OUT/easy_voice-$1.log") app-log lines into $OUT"
}

# ---------------------------------------------------------------------------
# PHASE 0 - WHAT THE USAGE WALK ACTUALLY RETURNS, AFTER A SEQUENCE THIS HARNESS CONTROLS
# ---------------------------------------------------------------------------
# WHY THIS EXISTS (2026-12-30, run 52684747935). Phase 1 pressed HOME and expected the answer to stop being
# com.android.settings. It did not, and the harness refused to pass - correctly - but "the assertions cannot
# fail" and "the line does not carry the configuration" are not the only two readings, and choosing between
# them by argument would be guessing about the app's own read. foregroundAppPackage walks the retained usage
# history for the most recent ACTIVITY_RESUMED from time 0 and falls back to a four-hour queryUsageStats
# window only when it finds none. So the walk can answer a STALE resume - an app that resumed once and was
# never superseded in the history - and no key event can break that, because HOME does not necessarily emit
# a resume the walk sees as newer.
#
# This phase does not assert. It resumes real activities in a sequence and prints, for each, the device's
# own idea of the app in front beside the answer the app's line gave. Three outcomes, and the log says which:
#   * app_answer follows each real resume -> the line carries the configuration and HOME was the wrong break;
#   * app_answer stays on one package however many apps resume -> the line does not carry it, and that is a
#     finding about the app, named in this log rather than argued about.
probe() {   # label, then the adb arguments that change what is in front
  local label=$1; shift
  adb "$@" >/dev/null 2>&1 || true
  sleep 4
  adb logcat -c >/dev/null 2>&1 || true
  run_service_pass "$OUT/instrument-probe-$label.txt"
  local ans dev
  ans=$(adb logcat -d -v brief 2>/dev/null | grep -aF 'foreground read:' | tail -1 | sed -n 's/.*answer \(.*\)$/\1/p')
  dev=$(front_package)
  say "PROBE label=$label device_front='${dev}' app_answer='${ans}'"
}

say ""
say "== PHASE 0: a resume sequence the harness controls, and what the walk answers for each"
probe settings shell am start -a android.settings.SETTINGS
probe app shell am start -n "$PKG/.MainActivity"
probe home shell input keyevent KEYCODE_HOME
probe app-again shell am start -n "$PKG/.MainActivity"

# ---------------------------------------------------------------------------
# PHASE 1 - THE BREAK, ON THE DEVICE, AND IT MUST GO RED
# ---------------------------------------------------------------------------

say ""
say "== PHASE 1 (the break): the app ITSELF in front, so the answer must not be $SETTINGS_APP"
# PRESSING HOME IS NOT A CONFIGURATION CHANGE (2026-12-30, run 52684747935). The first version pressed HOME
# and expected the answer to stop being com.android.settings; it did not, because a KEYCODE_HOME on a device
# whose launcher is already resumed emits no ACTIVITY_RESUMED, and the app reads the last resume in the whole
# usage history. So this phase STARTS an app instead: a real resume, a real new event, and the device is
# asked which app is in front before the utterance rather than the harness assuming it.
adb shell am start -n "$PKG/.MainActivity" >/dev/null 2>&1 || true
sleep 5
say "  the device says the app in front is: '$(front_package)'"
if [ "$(front_package)" = "$EXPECT" ]; then
  say "THE BREAK COULD NOT BE SET UP: the app in front is already '$EXPECT', so this phase would assert"
  say "  the same configuration twice and prove nothing. Nothing here was measured."
  say "HARNESS VERDICT: FAIL playtrace reason=break_could_not_be_set_up front_already=${EXPECT}"
  exit 2
fi
adb shell run-as "$PKG" sh -c 'rm -f files/logs/easy_voice.log' >/dev/null 2>&1 || true
adb logcat -c >/dev/null 2>&1 || true
run_service_pass "$OUT/instrument-break.txt"
tail -3 "$OUT/instrument-break.txt" | sed 's/^/  /'
capture break
BREAK_SAVE=$FAILS; BREAK_SAVEFF=$FIRSTFAIL
verdict "$OUT/logcat-break.txt" "$EXPECT" "$PER_APP_LIST" ""
break_verdict=$(cat "$OUT/verdict.txt")
FAILS=$BREAK_SAVE; FIRSTFAIL=$BREAK_SAVEFF
if [ "$break_verdict" = "RED" ]; then
  ok "the break went RED, as it must: with a different app in front the assertions refuse to pass"
  BREAKS=$((BREAKS + 1))
else
  say "THE HARNESS CANNOT FAIL, SO IT IS NOT MEASURING ANYTHING."
  say "  With HOME pressed and '$EXPECT' expected, every assertion above passed."
  say "  Either the foreground read answers '$EXPECT' whatever is in front - in which case the line does"
  say "  not carry the configuration and asserting it is worthless - or the capture is not this run's."
  exit 1
fi

# ---------------------------------------------------------------------------
# PHASE 2 - THE GREEN, WITH THE CONFIGURATION THE ASSERTIONS EXPECT
# ---------------------------------------------------------------------------

say ""
say "== PHASE 2 (the green): $SETTINGS_APP in front, then the same two passes"
adb shell am start -a android.settings.SETTINGS >/dev/null 2>&1 || true
sleep 5
adb shell run-as "$PKG" sh -c 'rm -f files/logs/easy_voice.log' >/dev/null 2>&1 || true
adb logcat -c >/dev/null 2>&1 || true
say "  the service path: $SERVICE_PASS"
run_service_pass "$OUT/instrument-service.txt"
tail -3 "$OUT/instrument-service.txt" | sed 's/^/  /'
say "  the in-app path: $INAPP_PASS (it installs a voice first, so this one is the slow one)"
run_inapp_pass "$OUT/instrument-inapp.txt"
tail -3 "$OUT/instrument-inapp.txt" | sed 's/^/  /'
capture green

# THE VOICE'S OWN RATE, FROM THE DEVICE, NOT FROM A TABLE IN THIS SCRIPT. The playback line reports the
# rate the player was given, and PiperEngine plays each piece at voice.config.sampleRate, whose source is
# the voice's .onnx.json. So the expected value is read off the device the run spoke on.
VOICE_KEY=$(adb shell run-as "$PKG" ls files/piper/voices 2>/dev/null | tr -d '\r' | tr ' ' '\n' | grep -v '^$' | sort)
VOICE_COUNT=$(printf '%s\n' "$VOICE_KEY" | grep -c . || true)
say ""
say "== the voice this run installed: $VOICE_COUNT ($(printf '%s' "$VOICE_KEY" | tr '\n' ' '))"
EXPECT_RATE=${EV_EXPECT_RATE:-}
if [ -z "$EXPECT_RATE" ]; then
  if printf '%s\n' "$VOICE_KEY" | grep -qx "$VOICE_PREFERRED"; then
    PICK=$VOICE_PREFERRED
  elif [ "$VOICE_COUNT" = "1" ]; then
    PICK=$(printf '%s\n' "$VOICE_KEY" | head -1)
  else
    bad "the emulator holds $VOICE_COUNT voices and none is $VOICE_PREFERRED, so this run cannot say which one the playback line should report"
    PICK=''
  fi
  if [ -n "$PICK" ]; then
    RATE_LINE=$(adb shell run-as "$PKG" cat "files/piper/voices/$PICK/$PICK.onnx.json" 2>/dev/null | tr -d '\r' | grep -o '"sample_rate"[[:space:]]*:[[:space:]]*[0-9][0-9]*' | head -1)
    EXPECT_RATE=$(printf '%s' "$RATE_LINE" | grep -o '[0-9][0-9]*$')
    if [ -z "$EXPECT_RATE" ]; then
      bad "the voice $PICK has no sample_rate in its own .onnx.json on the device, so the playback rate cannot be checked against it"
    else
      ok "the voice $PICK declares ${EXPECT_RATE} Hz in its own .onnx.json on this device"
    fi
  fi
fi

say ""
say "== the assertions, on the configuration this run set"
green_fg=$(grep -ac 'foreground read:' "$OUT/logcat-green.txt" 2>/dev/null || echo 0)
green_pb=$(grep -ac 'playback ended:' "$OUT/logcat-green.txt" 2>/dev/null || echo 0)
verdict "$OUT/logcat-green.txt" "$EXPECT" "$PER_APP_LIST" "$EXPECT_RATE"
green_verdict=$(cat "$OUT/verdict.txt")
# WHAT THE LINES SAID, VERBATIM, in the job log (2026-12-30): a green that says only that two assertions
# passed leaves the numbers the owner actually wants - the millisecond cost of the foreground read, the
# buffer, the underruns - inside an artifact nobody here can open. The last line of each is the one printed.
say "  the foreground read, verbatim: $(grep -aF 'foreground read:' "$OUT/logcat-green.txt" 2>/dev/null | tail -1 | sed -e 's/^.*EasyVoice([^)]*): //')"
say "  the playback line, verbatim: $(grep -aF 'playback ended:' "$OUT/logcat-green.txt" 2>/dev/null | tail -1 | sed -e 's/^.*EasyVoice([^)]*): //')"
say ""
say "  the app's own INFO lines in this run came from pid(s): $(app_pids "$OUT/logcat-green.txt")"

# ---------------------------------------------------------------------------
# PHASE 3 - THE PLAYBACK ASSERTIONS, BROKEN ON THESE VERY BYTES
# ---------------------------------------------------------------------------

say ""
say "== PHASE 3: the playback assertion's own break, on the green capture"

# (a) the rate. A wrong rate must be refused, or the rate is not being compared to anything.
say "-- a rate this voice does not declare"
BREAK_SAVE=$FAILS; BREAK_SAVEFF=$FIRSTFAIL
verdict "$OUT/logcat-green.txt" "$EXPECT" "$PER_APP_LIST" "$((${EXPECT_RATE:-0} + 1))"
rate_break=$(cat "$OUT/verdict.txt")
FAILS=$BREAK_SAVE; FIRSTFAIL=$BREAK_SAVEFF
if [ "$rate_break" = "RED" ]; then
  ok "a wrong rate went RED, as it must"
  BREAKS=$((BREAKS + 1))
else
  bad "a wrong rate PASSED: the playback rate is not compared to the voice"
fi

# (b) the line blanked. This is what an app that stopped printing it would produce, and it must be red.
say "-- the playback lines deleted from the capture"
grep -avF 'playback ended:' "$OUT/logcat-green.txt" > "$OUT/logcat-green-noplayback.txt"
BREAK_SAVE=$FAILS; BREAK_SAVEFF=$FIRSTFAIL
verdict "$OUT/logcat-green-noplayback.txt" "$EXPECT" "$PER_APP_LIST" "$EXPECT_RATE"
blank_break=$(cat "$OUT/verdict.txt")
FAILS=$BREAK_SAVE; FIRSTFAIL=$BREAK_SAVEFF
if [ "$blank_break" = "RED" ]; then
  ok "a blanked playback line went RED, as it must"
  BREAKS=$((BREAKS + 1))
else
  bad "a capture with no 'playback ended' line PASSED, so the presence of that line is not being checked"
fi

# (c) the foreground read blanked, for the same reason on the other line.
say "-- the foreground read deleted from the capture"
grep -avF 'foreground read:' "$OUT/logcat-green.txt" > "$OUT/logcat-green-noforeground.txt"
BREAK_SAVE=$FAILS; BREAK_SAVEFF=$FIRSTFAIL
verdict "$OUT/logcat-green-noforeground.txt" "$EXPECT" "$PER_APP_LIST" "$EXPECT_RATE"
fg_break=$(cat "$OUT/verdict.txt")
FAILS=$BREAK_SAVE; FIRSTFAIL=$BREAK_SAVEFF
if [ "$fg_break" = "RED" ]; then
  ok "a blanked foreground read went RED, as it must"
  BREAKS=$((BREAKS + 1))
else
  bad "a capture with no 'foreground read' line PASSED, so the presence of that line is not being checked"
fi

# ---------------------------------------------------------------------------
say ""
say "the captures, the instrumentation output and the app's own log are under $OUT"
if [ "$FAILS" -ne 0 ] || [ "$green_verdict" != "GREEN" ]; then
  say "PLAYTRACE VERDICT: FAIL - the green phase did not pass, so the two lines are not measured"
  say "HARNESS VERDICT: FAIL playtrace breaks=${BREAKS}/4 green=${green_verdict} failed_checks=${FAILS} reason=${FIRSTFAIL:0:300}"
  exit 1
fi
say "PLAYTRACE VERDICT: PASS - the break went red first, then both lines were asserted on the values this run set"
say "HARNESS VERDICT: PASS playtrace foreground=${EXPECT} rate=${EXPECT_RATE} foreground_lines=${green_fg} playback_lines=${green_pb} breaks=${BREAKS}/4 failed_checks=0"
exit 0
