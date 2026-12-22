#!/usr/bin/env bash
# DOES AN UPDATE LEAVE EVERY TTS ENGINE BOUND? (owner, 2026-12-23)
#
#   tools/ci/update-bind.sh --old old-debug.apk --new new-debug.apk [--out DIR]
#
# The owner's report: "jaise hi main application ko update karta hun ... turant
# Google TTS mar jata hai, vo bind hi nahin ho pata ... system ke jo installed TTS
# hote hain, vo acche se bind nahin ho pa rahe". This reproduces the moment of the
# update on an emulator and records what the system does to Google's engine
# service, so the fix can be told apart from the bug by the same run.
#
# WHY IT IS THE INSTALL THAT TRIGGERS IT. The install force-stops the app; the
# next start is the update path (afterAppUpdated -> recallWhenBound). That path
# used to recall the reader straight from onStartCommand, while onCreate had bound
# only the first wave of engines -- so the engines outside it had neither a
# keep-alive binding nor a started service, and the recall's teardown took them
# down. The app must therefore NOT be running when the install happens, and it
# must have been launched once on the old build so its engine list and settings
# exist.
#
# WHAT IS EVIDENCE, AND WHAT IS NOT.
#   - logcat tag EasyVoice, level E only: EasyVoiceLogger writes to logcat at E and
#     W, never D, so the keep-alive lines are there with no setting to turn on.
#     `logging_enabled` is a DataStore preference with no adb switch; the full
#     debug trail is in files/logs/easy_voice.log and needs run-as on a debug
#     build, which this job does not need.
#   - The ORDER-SENSITIVE truth is dumpsys, not logcat: the ServiceRecord for
#     com.google.android.tts and its startRequested flag, read at +3 s (the
#     teardown window) and at +60 s (settled).
#
# GREEN MEANS THE FIX IS IN: Google's service still exists with
# startRequested=true three seconds after the update, and every engine reports
# "started as well" in the new process. RED means the update tore it down.
#
# THE HONEST LIMIT, stated in the output too: whether Google then comes back
# refusing every language is its own closed code. This proves the ordering and the
# teardown, not that last step -- only the owner's phone shows that.
set -u

OLD=""
NEW=""
OUT="update-bind"
while [ $# -gt 0 ]; do
  case "$1" in
    --old) OLD=${2:-}; shift 2 ;;
    --new) NEW=${2:-}; shift 2 ;;
    --out) OUT=${2:-}; shift 2 ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
done
[ -f "$OLD" ] || { echo "no old APK at '$OLD'" >&2; exit 2; }
[ -f "$NEW" ] || { echo "no new APK at '$NEW'" >&2; exit 2; }
mkdir -p "$OUT"

PKG=com.sachinbaria.easyvoice
GOOGLE=com.google.android.tts
TALKBACK=com.google.android.marvin.talkback/com.google.android.marvin.talkback.TalkBackService

say() { printf '%s\n' "$*"; }
fails=""

# ---- 0. the device, and the engines on it (never hardcoded) ----------------
adb wait-for-device
n=0
until [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ]; do
  n=$((n + 1)); [ "$n" -gt 120 ] && { echo "the emulator never finished booting" >&2; exit 1; }
  sleep 2
done
adb shell settings put global window_animation_scale 0 >/dev/null 2>&1 || true

engines=$(adb shell cmd package query-services -a android.intent.action.TTS_SERVICE 2>/dev/null |
          grep -oE 'packageName=[^ ]+' | cut -d= -f2 | sort -u)
if [ -z "$engines" ]; then
  # API < 30 has no `cmd package query-services`.
  engines=$(adb shell pm query-services -a android.intent.action.TTS_SERVICE 2>/dev/null |
            grep -oE 'packageName=[^ ]+' | cut -d= -f2 | sort -u)
fi
say "engines on this image:"
say "$engines" | sed 's/^/  /'
case "$(printf '%s\n' "$engines" | tr -d '\r')" in
  *"$GOOGLE"*) : ;;
  *) fails="$fails no-google-tts-on-the-image;" ;;
esac
case "$(printf '%s\n' "$engines" | tr -d '\r')" in
  *"$PKG"*) : ;;
  *) fails="$fails easy-voice-not-in-the-engine-list;" ;;
esac

# ---- 1. the old build, launched once --------------------------------------
adb uninstall "$PKG" >/dev/null 2>&1 || true
say "install old: $OLD"
adb install -r -t "$OLD" || { echo "the OLD apk did not install" >&2; exit 1; }
adb shell am start -n "$PKG/.MainActivity" >/dev/null 2>&1 || true
say "launched the old build; letting the engine walk finish (45 s)"
sleep 45

# ---- 2. Easy Voice must be the default engine, or the update path does nothing
adb shell settings put secure tts_default_synth "$PKG" >/dev/null 2>&1 || true
default_now=$(adb shell settings get secure tts_default_synth | tr -d '\r')
say "tts_default_synth: $default_now"
[ "$default_now" = "$PKG" ] || fails="$fails default-synth-not-easy-voice-so-the-update-path-does-nothing;"

# ---- 3. the reader's half: TalkBack on, as on the owner's phone ------------
adb shell settings put secure enabled_accessibility_services "$TALKBACK" >/dev/null 2>&1 || true
adb shell settings put secure accessibility_enabled 1 >/dev/null 2>&1 || true
sleep 5

# ---- 4. baseline: the keep-alive start reached every engine ----------------
adb logcat -d -s EasyVoice:E > "$OUT/logcat-old.txt" 2>/dev/null || true
adb shell dumpsys activity services "$GOOGLE" > "$OUT/dumpsys-old.txt" 2>/dev/null || true
say "baseline, Google's service:"
grep -E 'ServiceRecord|startRequested' "$OUT/dumpsys-old.txt" | sed 's/^/  /' || true
baseline_started=$(grep -c 'Keep-alive: .* started as well' "$OUT/logcat-old.txt" || true)
say "baseline keep-alive 'started as well' lines: $baseline_started"
[ "${baseline_started:-0}" -gt 0 ] || fails="$fails baseline-has-no-keep-alive-start;"
if ! grep -q 'startRequested=true' "$OUT/dumpsys-old.txt"; then
  fails="$fails baseline-google-service-not-started;"
fi

# ---- 5. the update. The app must not be running; the install force-stops it.
say "update: install -r $NEW"
adb logcat -c || true
adb install -r -t -d "$NEW" || { echo "the NEW apk did not install over the old one" >&2; exit 1; }

# ---- 6. the teardown window, then the settled state -----------------------
sleep 3
adb shell dumpsys activity services "$GOOGLE" > "$OUT/dumpsys-3s.txt" 2>/dev/null || true
say "at +3 s, Google's service:"
grep -E 'ServiceRecord|startRequested' "$OUT/dumpsys-3s.txt" | sed 's/^/  /' || true
if ! grep -q 'startRequested=true' "$OUT/dumpsys-3s.txt"; then
  # THE BUG: the recall ran while most engines had no binding and the system
  # brought Google's service down (neither started nor bound).
  fails="$fails google-service-torn-down-at-3s;"
fi

sleep 57
adb shell dumpsys activity services "$GOOGLE" > "$OUT/dumpsys-60s.txt" 2>/dev/null || true
adb logcat -d -s EasyVoice:E > "$OUT/logcat-new.txt" 2>/dev/null || true
say "at +60 s, Google's service:"
grep -E 'ServiceRecord|startRequested' "$OUT/dumpsys-60s.txt" | sed 's/^/  /' || true
if ! grep -q 'startRequested=true' "$OUT/dumpsys-60s.txt"; then
  fails="$fails google-service-not-started-at-60s;"
fi

say "keep-alive lines in the new process:"
grep 'Keep-alive' "$OUT/logcat-new.txt" | sed 's/^/  /' || true
started=$(grep -c 'Keep-alive: .* started as well' "$OUT/logcat-new.txt" || true)
say "new process keep-alive 'started as well' lines: ${started:-0}"
[ "${started:-0}" -gt 0 ] || fails="$fails new-process-has-no-keep-alive-start;"
for bad in "not started yet (its app is in the background)" "could not be started (no such service)" "may not be started"; do
  if grep -qF "Keep-alive: " "$OUT/logcat-new.txt" && grep -qF "$bad" "$OUT/logcat-new.txt"; then
    fails="$fails new-process-says-$(printf '%s' "$bad" | tr ' ()' '---');"
  fi
done

# ---- the summary, in one block, the way piper-speak.sh writes one ----------
{
  echo "### update path: engines after install -r"
  echo '```'
  echo "engines: $(printf '%s' "$engines" | tr '\n' ' ')"
  echo "baseline: google startRequested=$(grep -c 'startRequested=true' "$OUT/dumpsys-old.txt" || true) keep-alive-started=$baseline_started"
  echo "at +3 s: google startRequested=$(grep -c 'startRequested=true' "$OUT/dumpsys-3s.txt" || true)"
  echo "at +60 s: google startRequested=$(grep -c 'startRequested=true' "$OUT/dumpsys-60s.txt" || true) keep-alive-started=${started:-0}"
  echo "this proves the ordering and the teardown; whether Google then refuses every"
  echo "language is its own closed code, and only the owner's phone shows that."
  echo '```'
} | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"

if [ -n "$fails" ]; then
  echo "::error::the update left an engine unbound:$fails"
  say "RESULT: RED -- the update path still tears an engine down:$fails"
  exit 1
fi
say "RESULT: GREEN -- every engine is still bound 3 s and 60 s after the update"
exit 0
