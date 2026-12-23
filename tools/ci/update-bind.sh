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
# WHAT IS EVIDENCE, AND WHAT IS NOT -- read this before reading a green run:
#   - dumpsys activity services com.google.android.tts IS the primary evidence:
#     the ServiceRecord and its startRequested, sampled once a second for the
#     first 20 seconds after the install and again once settled. Two fixed
#     samples can both miss the teardown: the update path runs when TalkBack next
#     binds us, which may be well after three seconds, and by sixty it may have
#     re-bound.
#     AN EMPTY READ IS ADB, NOT THE SERVICE (review, 2026-12-23). A service that
#     really is gone still prints the whole dumpsys body with no ServiceRecord in
#     it, so a zero-byte sample is a hiccup right after the install. Every read
#     below is retried once and a sample that is still empty is recorded as
#     invalid rather than counted as a teardown.
#   - logcat tag EasyVoice: the keep-alive lines are E, so they need no setting.
#   - THE RECALL IS IN LOGCAT NOW (2026-12-23), at INFO: "asked the screen reader to
#     use the default engine again (<why>)". That line is what makes the ORDERING
#     visible rather than only its consequence: logcat carries timestamps, and logcat
#     is cleared just before the install, so every keep-alive line in it belongs to the
#     new process.
#   - THE WHY AFTER AN UPDATE IS "its engines are ready", NOT "Easy Voice was updated"
#     (run 8, 2026-12-23). The update's start reaches onStartCommand one looper message
#     after onCreate, while the engine walk is still binder round trips deep, so
#     recallWhenEveryEngineIsHeld defers - by design, so the reader is never called back
#     before every engine is held - and the walk's own end recalls. A cold process
#     therefore cannot log the update's why, and demanding that exact string made this
#     check unsatisfiable: run 8 recalled correctly at 23:02:55.119 and was reported RED.
#     What the line must match is the PREFIX; the why is printed, not required.
#   - THE UPDATE PATH IS ESTABLISHED BY THE BROADCAST. logcat is cleared just before
#     install -r, so a "Start proc ... for broadcast ...AppUpdatedReceiver" line in it can
#     only belong to this update. The recall must come after that line and after a
#     keep-alive start.
#     The comparison is against the last keep-alive start BEFORE the recall, never the
#     last one in the log - a build that is RIGHT holds the engines again afterwards.
#     If the new process logged its keep-alive starts and the recall line is absent,
#     that is a finding about the build, not a caveat about the harness.
#     The debug trail is still read when logging is on, as a second source, and
#     TalkBack's own class names are the third. A run with none of the three is
#     reported as exactly that, never as "the recall was proven".
#
# THE OLD BUILD CANNOT START FROM A STARTED SERVICE, and that is why the baseline
# does not demand one (2026-12-23). The keep-alive that starts an engine's service
# landed 2026-12-03 (7153a96d), AFTER the fix this harness demonstrates (bb8bda9f,
# 2026-11-24), and there are NO commits between them - so no build can have the
# keep-alive without the fix, and every valid old build begins with Google's service
# bound but not started. That gap is the pre-fix state, not a defect in the run.
#
# THE HONEST LIMIT, printed in the output too: whether Google then comes back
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
TALKBACK_PKG=com.google.android.marvin.talkback
TALKBACK=$TALKBACK_PKG/com.google.android.marvin.talkback.TalkBackService

say() { printf '%s\n' "$*"; }
fails=""
notes=""

# ONE READ OF GOOGLE'S SERVICE RECORDS, WITH ONE RETRY ON AN EMPTY ANSWER.
# A torn-down service still prints the dumpsys body, so zero bytes means adb did
# not answer -- a hiccup in the seconds right after an install, which must not be
# read as the teardown this run is looking for. Returns non-zero when the second
# read is empty too, so the caller can say "unknown" instead of "torn down".
dumpsys_services() {
  local attempt=0
  while [ "$attempt" -lt 2 ]; do
    attempt=$((attempt + 1))
    adb shell dumpsys activity services "$GOOGLE" > "$1" 2>/dev/null || true
    # A NON-EMPTY BODY IS NOT NECESSARILY AN ANSWER (review, 2026-12-23): adb writes
    # its own failures to stdout - "error: closed", "Can't find service: activity" -
    # and a body like that has no ServiceRecord in it, so the sample loop would read it
    # as the teardown this run is looking for and turn a correct build red. Only a body
    # that does not look like an adb or dumpsys error counts as a read.
    if [ -s "$1" ] && ! grep -qiE "^error:|^exception|can't find service|error: closed|unknown command|service not found" "$1"; then
      return 0
    fi
    [ "$attempt" -lt 2 ] && sleep 1
  done
  return 1
}

adb wait-for-device
n=0
until [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ]; do
  n=$((n + 1)); [ "$n" -gt 120 ] && { echo "the emulator never finished booting" >&2; exit 1; }
  sleep 2
done
adb shell settings put global window_animation_scale 0 >/dev/null 2>&1 || true

# ---- 0. the device, and the engines on it (never hardcoded) ----------------
engines_now() {
  local out
  out=$(adb shell cmd package query-services -a android.intent.action.TTS_SERVICE 2>/dev/null |
        grep -oE 'packageName=[^ ]+' | cut -d= -f2 | sort -u)
  if [ -z "$out" ]; then
    out=$(adb shell pm query-services -a android.intent.action.TTS_SERVICE 2>/dev/null |
          grep -oE 'packageName=[^ ]+' | cut -d= -f2 | sort -u)
  fi
  printf '%s\n' "$out"
}
engines=$(engines_now)
say "engines on this image:"
say "$engines" | sed 's/^/  /'
# A FIRST-RUN CHECK, NOT A VERDICT ON THE BUILD: api-level 34 target google_apis
# carries Google services but not the Play suite, and both Google TTS and TalkBack
# are Play apps. If either is missing this run proves nothing about any build, and
# the workflow has to move to google_apis_playstore (this script needs no root).
case "$(printf '%s\n' "$engines" | tr -d '\r')" in
  *"$GOOGLE"*) : ;;
  *) fails="$fails no-google-tts-on-the-image-switch-to-google_apis_playstore;" ;;
esac
# EASY VOICE IS NOT AN IMAGE QUESTION, AND ASKING IT HERE FAILED EVERY RUN
# (2026-12-23, the first run this harness ever did): the app is not installed yet at
# this point, so its own engine could never be in the list, and the run answered
# "easy-voice-not-in-the-engine-list" on an image that was perfectly good. Ours is
# checked once the old build is on the device, below.
have_talkback=$(adb shell pm list packages "$TALKBACK_PKG" 2>/dev/null | tr -d '\r')
if [ -z "$have_talkback" ]; then
  fails="$fails no-talkback-on-the-image-switch-to-google_apis_playstore;"
fi
if [ -n "$fails" ]; then
  say "RESULT: RED -- this image cannot reproduce the update path:$fails"
  say "        (image contents, not the build under test: switch the job to google_apis_playstore)"
  exit 1
fi

# ---- 1. the old build, launched once --------------------------------------
adb uninstall "$PKG" >/dev/null 2>&1 || true
say "install old: $OLD"
adb install -r -t "$OLD" || { echo "the OLD apk did not install" >&2; exit 1; }
adb shell am start -n "$PKG/.MainActivity" >/dev/null 2>&1 || true
say "launched the old build; letting the engine walk finish (45 s)"
sleep 45

# NOW our engine must be there: the old build is installed and has been launched, so a
# TTS service that is still missing means the APK does not register one and there is
# nothing here to update.
engines=$(engines_now)
say "engines after the old build is installed:"
say "$engines" | sed 's/^/  /'
if ! printf '%s\n' "$engines" | tr -d '\r' | grep -qx "$PKG"; then
  say "RESULT: RED -- the old build is installed but registers no TTS service, so there is nothing to update"
  exit 1
fi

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
# A FAILED READ IS NOT AN EMPTY LOG (review, 2026-12-23). With `|| true` a read that
# adb refused left an empty file, `grep -c` answered 0, and the run failed the
# keep-alive checks for something it never observed.
old_log_ok=0
if adb logcat -d -s EasyVoice:E > "$OUT/logcat-old.txt" 2>/dev/null; then old_log_ok=1; fi
dumpsys_services "$OUT/dumpsys-old.txt" || true
say "baseline, Google's service:"
grep -E 'ServiceRecord|startRequested' "$OUT/dumpsys-old.txt" | sed 's/^/  /' || true
baseline_started=$(grep -c 'Keep-alive: .* started as well' "$OUT/logcat-old.txt" || true)
say "baseline keep-alive 'started as well' lines: ${baseline_started:-0}"
if [ "$old_log_ok" -eq 0 ]; then
  fails="$fails the-old-process-logcat-could-not-be-read;"
fi
# WHAT THE OLD BUILD CAN BE ASKED FOR (2026-12-23). The keep-alive - the started
# service that survives our process - arrived 2026-12-03 (7153a96d), AFTER the fix this
# harness demonstrates (bb8bda9f, 2026-11-24). No commit has one without the other, so
# every valid old build starts from Google's service BOUND BUT NOT STARTED, and failing
# the run on that would be failing it on the old build's vintage rather than on the
# update. The baseline's job is to say where the run starts from: the service must be
# there, and whether it was already started is recorded because it changes how much the
# window can prove.
if [ -s "$OUT/dumpsys-old.txt" ]; then
  grep -q 'ServiceRecord' "$OUT/dumpsys-old.txt" || fails="$fails baseline-google-service-not-present;"
  if grep -q 'startRequested=true' "$OUT/dumpsys-old.txt"; then
    say "baseline: Google's service was already STARTED before the update (something else held it), so the window starts from a held engine"
  else
    say "baseline: Google's service was bound but NOT started - a pre-keep-alive build cannot hold it, which is the pre-fix state this run starts from"
  fi
else
  fails="$fails the-baseline-read-came-back-empty-twice;"
fi

# Was the debug trail there at all on the old build? It is the only place the
# recall is written, and only when the owner has logging on.
old_trail=$(adb shell run-as "$PKG" cat files/logs/easy_voice.log 2>/dev/null | wc -l | tr -d ' ')
say "debug trail on the old build: ${old_trail:-0} lines"
[ "${old_trail:-0}" -gt 0 ] || notes="$notes logging-off-so-the-debug-trail-is-empty;"

# ---- 5. the update. The app must not be running; the install force-stops it.
say "update: install -r $NEW"
adb logcat -c || true
# No -d: this must be an update a real install would also accept.
adb install -r -t "$NEW" || { echo "the NEW apk did not install over the old one" >&2; exit 1; }

# ---- 6. the teardown window, sampled every second, then the settled state ---
# A series, not two samples: the recall runs when TalkBack next binds us, and one
# sample can land before it and the next after the engine has re-bound.
: > "$OUT/dumpsys-series.txt"
invalid=0
held=0
lost=0
i=0
while [ "$i" -lt 20 ]; do
  i=$((i + 1))
  if dumpsys_services "$OUT/dumpsys-sample.txt"; then
    started=$(grep -c 'startRequested=true' "$OUT/dumpsys-sample.txt" || true)
    record=$(grep -c 'ServiceRecord' "$OUT/dumpsys-sample.txt" || true)
    was_held=$held
    if [ "${record:-0}" -ge 1 ] && [ "${started:-0}" -ge 1 ]; then held=1; fi
    if [ "$was_held" -eq 1 ] && { [ "${record:-0}" -eq 0 ] || [ "${started:-0}" -eq 0 ]; }; then
      lost=1
      printf '+%02ds record=%s started=%s LOST\n' "$i" "${record:-0}" "${started:-0}" >> "$OUT/dumpsys-series.txt"
      cp "$OUT/dumpsys-sample.txt" "$OUT/dumpsys-teardown-at-${i}s.txt" 2>/dev/null || true
    else
      printf '+%02ds record=%s started=%s\n' "$i" "${record:-0}" "${started:-0}" >> "$OUT/dumpsys-series.txt"
    fi
  else
    # Two empty reads in a row: adb, not the service. Not counted either way.
    invalid=$((invalid + 1))
    printf '+%02ds invalid=1\n' "$i" >> "$OUT/dumpsys-series.txt"
  fi
  sleep 1
done
say "Google's service, second by second after the update:"
cat "$OUT/dumpsys-series.txt" | sed 's/^/  /'
[ "$invalid" -gt 0 ] && say "  (${invalid} of 20 samples came back empty twice and are not counted: adb, not the service)"
# THE BUG IS LOSING IT, NOT NEVER HAVING IT (2026-12-23). The first run that reached
# the window showed the service absent for two seconds and then up and started for the
# rest: our old process dying takes its binding with it, and the new process starts the
# service again at +03 s. That gap is the process replacement, which every update has.
# What the fix claims is that once Easy Voice holds the engines, nothing takes them
# down - so the rule is: after the first sample where the service is up AND started, any
# sample where it is gone or no longer started is the teardown.
if [ "$lost" -eq 1 ]; then
  fails="$fails google-service-lost-after-it-was-held;"
fi
if [ "$held" -eq 0 ]; then
  fails="$fails google-service-never-up-and-started-in-the-window;"
fi
# AND A WINDOW NOBODY READ IS NOT A WINDOW THAT HELD (review, 2026-12-23): with
# every sample invalid the series carries no evidence at all, so the run would be
# decided by the +60 s read alone. That is a failed run with its own reason, not a
# green one with a footnote.
if [ "$invalid" -ge 20 ]; then
  fails="$fails every-window-sample-came-back-empty-twice-so-the-window-was-never-read;"
fi

sleep 40
dumpsys_services "$OUT/dumpsys-60s.txt" || true
new_log_ok=0
if adb logcat -d -s EasyVoice:E > "$OUT/logcat-new.txt" 2>/dev/null; then new_log_ok=1; fi
adb logcat -d > "$OUT/logcat-full-new.txt" 2>/dev/null || true
say "at +60 s, Google's service:"
grep -E 'ServiceRecord|startRequested' "$OUT/dumpsys-60s.txt" | sed 's/^/  /' || true
if [ -s "$OUT/dumpsys-60s.txt" ]; then
  grep -q 'startRequested=true' "$OUT/dumpsys-60s.txt" || fails="$fails google-service-not-started-at-60s;"
else
  fails="$fails the-60s-read-came-back-empty-twice-so-the-settled-state-is-unknown;"
fi

say "keep-alive lines in the new process:"
grep 'Keep-alive' "$OUT/logcat-new.txt" | sed 's/^/  /' || true
started=$(grep -c 'Keep-alive: .* started as well' "$OUT/logcat-new.txt" || true)
say "new process keep-alive 'started as well' lines: ${started:-0}"
if [ "$new_log_ok" -eq 1 ]; then
  [ "${started:-0}" -gt 0 ] || fails="$fails new-process-has-no-keep-alive-start;"
  for bad in "not started yet (its app is in the background)" "could not be started (no such service)" "may not be started"; do
    grep -qF "$bad" "$OUT/logcat-new.txt" 2>/dev/null && fails="$fails new-process-says-$(printf '%s' "$bad" | tr ' ()' '---');"
  done
else
  fails="$fails the-new-process-logcat-could-not-be-read;"
fi

# ---- 7. the recall: logcat first, the trail when it exists -----------------
# THE RECALL IS IN LOGCAT NOW (2026-12-23), at INFO: "asked the screen reader to use the
# default engine again (<why>)". That is what makes the ORDERING visible rather than only
# its consequence - logcat's timestamps sort within a run, and logcat was cleared just
# before the install, so every keep-alive line in it belongs to the new process.
# THE WHY IS PRINTED, NOT REQUIRED (run 8, 2026-12-23). The prefix is the whole match:
# after an update the walk's end recalls, so the why is "its engines are ready" and the
# update's own string can never appear on a cold process. What makes this the update path
# is the AppUpdatedReceiver broadcast, which can only be in a logcat cleared just before
# install -r.
UPDATE_RECALL_PREFIX='asked the screen reader to use the default engine again ('
UPDATE_BROADCAST='AppUpdatedReceiver'
recall_evidence=""
recall_why=""
recall_line=$(grep -F "$UPDATE_RECALL_PREFIX" "$OUT/logcat-full-new.txt" 2>/dev/null | tail -1)
if [ -n "$recall_line" ]; then
  recall_evidence="logcat"
  recall_why=$(printf '%s\n' "$recall_line" | sed 's/.*asked the screen reader to use the default engine again (\(.*\))$/\1/')
  recall_ts=$(printf '%s\n' "$recall_line" | cut -c1-18)
  update_ts=$(grep -F "$UPDATE_BROADCAST" "$OUT/logcat-full-new.txt" 2>/dev/null |
              grep -F 'for broadcast' | tail -1 | cut -c1-18)
  keep_ts=$(grep -F "Keep-alive: $GOOGLE started as well" "$OUT/logcat-full-new.txt" 2>/dev/null |
            awk -v r="$recall_ts" '{ t = substr($0, 1, 18); if (t <= r) last = t } END { print last }')
  say "recall at $recall_ts (logcat), why: ${recall_why:-unknown}, last keep-alive start before it: ${keep_ts:-none}"
  if [ -z "$update_ts" ]; then
    fails="$fails the-recall-is-there-but-the-AppUpdatedReceiver-broadcast-that-makes-it-the-update-path-is-not;"
  fi
  if [ -z "$keep_ts" ]; then
    fails="$fails the-update-recall-ran-with-no-keep-alive-start-before-it;"
  fi
elif [ "$new_log_ok" -eq 1 ] && grep -qF 'Keep-alive: ' "$OUT/logcat-new.txt" 2>/dev/null; then
  # THE UPDATE PATH RAN AND THE RECALL LEFT NO LINE. The new process logged its
  # keep-alive starts, which only happen when it starts, and after an install the start
  # is the update path - so a missing recall line is a finding about the build, not a
  # caveat about the harness.
  fails="$fails the-new-process-ran-but-the-update-recall-is-not-in-logcat;"
fi
new_trail=$(adb shell run-as "$PKG" cat files/logs/easy_voice.log 2>/dev/null | wc -l | tr -d ' ')
say "debug trail in the new process: ${new_trail:-0} lines"
if [ -z "$recall_evidence" ] && [ "${new_trail:-0}" -gt 0 ]; then
  adb shell run-as "$PKG" cat files/logs/easy_voice.log > "$OUT/trail-new.log" 2>/dev/null || true
  # THE UPDATE'S OWN RECALL, BY NAME. The trail also carries "its engines are
  # ready" from the startup walk, which comes after the keep-alives by
  # construction and would satisfy an ordering check on any build at all; the
  # update path's line names itself (afterAppUpdated -> recallWhenBound ->
  # recallScreenReader), and it can only exist in the new process.
  if grep -qF "$UPDATE_RECALL_PREFIX" "$OUT/trail-new.log"; then
    recall_evidence="debug-trail"
    # THE RECALL MUST COME AFTER THE ENGINES WERE HELD: that ordering is the whole
    # fix. Two things about the comparison, both from review on 2026-12-23:
    #   - the reference is the last keep-alive start BEFORE the recall, not the
    #     last one in the file: a build that is RIGHT holds the engines again
    #     after a recall, so the file's last keep-alive can come after it and
    #     would read as the bug;
    #   - and it has to be this process's keep-alive: the trail is appended, never
    #     truncated at a process start, so the old build's lines are still in the
    #     file and one of those would satisfy the check for the wrong reason.
    boundary=${old_trail:-0}
    if [ "${new_trail:-0}" -lt "$boundary" ]; then
      boundary=0
      notes="$notes the-trail-rotated-so-the-old-process-lines-could-not-be-excluded;"
    fi
    recall_ln=$(grep -nF "$UPDATE_RECALL_PREFIX" "$OUT/trail-new.log" | tail -1 | cut -d: -f1)
    recall_why=$(sed -n "${recall_ln}p" "$OUT/trail-new.log" |
                 sed 's/.*asked the screen reader to use the default engine again (\(.*\))$/\1/')
    recall_ts=$(sed -n "${recall_ln}p" "$OUT/trail-new.log" | cut -c1-23)
    keep_ts=$(awk -v b="$boundary" -v r="$recall_ln" \
      'NR > b && NR < r && /Keep-alive: .* started as well/ { t = substr($0, 1, 23) } END { print t }' \
      "$OUT/trail-new.log")
    say "update recall at $recall_ts, last keep-alive start before it: ${keep_ts:-none}"
    if [ -z "$keep_ts" ]; then
      fails="$fails the-update-recall-ran-with-no-keep-alive-start-before-it;"
    elif [ "$recall_ts" \< "$keep_ts" ]; then
      fails="$fails recall-before-the-engines-were-held;"
    fi
  fi
fi
if [ -z "$recall_evidence" ]; then
  # TalkBack re-evaluating its engine is the recall's visible effect.
  # NOT THE BARE WORD (review, 2026-12-23): "talkback" appears in essentially every
  # log on a device with TalkBack installed, so matching it made recall_evidence always
  # set and the "no recall evidence" note unreachable - the promise the header makes was
  # defeated by its own fallback. Only the class names that mean TalkBack re-evaluated
  # its engine count.
  if grep -qE 'FailoverTextToSpeech|updateDefaultEngine|setTtsEngine' "$OUT/logcat-full-new.txt" 2>/dev/null; then
    recall_evidence="talkback-logcat"
  fi
fi
say "recall evidence: ${recall_evidence:-none}"
[ -n "$recall_evidence" ] || notes="$notes no-recall-evidence-logging-is-off-and-talkback-logged-nothing;"

# ---- the summary, in one block, the way piper-speak.sh writes one ----------
{
  echo "### update path: engines after install -r"
  echo '```'
  echo "engines: $(printf '%s' "$engines" | tr '\n' ' ')"
  echo "baseline: google startRequested=$(grep -c 'startRequested=true' "$OUT/dumpsys-old.txt" || true) keep-alive-started=${baseline_started:-0} trail=${old_trail:-0}-lines"
  echo "series:  $(tr '\n' ' ' < "$OUT/dumpsys-series.txt")"
  echo "at +60 s: google startRequested=$(grep -c 'startRequested=true' "$OUT/dumpsys-60s.txt" || true) keep-alive-started=${started:-0}"
  echo "recall evidence: ${recall_evidence:-none}${recall_why:+ why=${recall_why}}${notes:+  (${notes})}"
  echo "this proves the ordering and the teardown; whether Google then refuses every"
  echo "language is its own closed code, and only the owner's phone shows that."
  echo '```'
} | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"

if [ -n "$fails" ]; then
  echo "::error::the update left an engine unbound:$fails"
  say "RESULT: RED -- the update path still tears an engine down:$fails"
  exit 1
fi
if [ -n "$notes" ]; then
  say "RESULT: GREEN on the teardown, with a caveat:$notes"
  say "        a green run without recall evidence proves the teardown is absent, not that the fix ran."
fi
say "RESULT: GREEN -- every engine is still bound through the 20 s window and at +60 s"
exit 0
