#!/usr/bin/env bash
# THE EMULATOR SIDE OF .github/workflows/piper-emulators.yml: install the two APKs,
# run PiperSpeakTest on this device, and leave behind everything a verdict needs.
#
#   bash tools/ci/piper-speak.sh <api> <app apk> <test apk>
#
# WHY THIS IS A FILE AND NOT THE ACTION'S `script:` BLOCK. reactivecircus/
# android-emulator-runner runs that block ONE LINE AT A TIME, each in a fresh
# /usr/bin/sh, so shell state does not survive a line: `status=$?` on one line is
# empty on the next, and a closing `exit $status` then exits 0. That is exactly how
# run 51101107027 came back with twelve green jobs and twelve failed test runs -- the
# tests failed, the status was swallowed, and the run said Success. tools/ci/
# gradle-retry.sh exists for the same reason, and says the same thing: what a local
# test proves is the algorithm, not the shell it will run in.
#
# WHAT IT WRITES, ALL RELATIVE TO THE JOB'S WORKING DIRECTORY:
#   exit-api<api>.txt        the instrument exit status (the job's failure step reads it)
#   instrument-api<api>.log  the instrumentation output
#   logcat-api<api>.txt      the whole log
#   result-api<api>.json     the test's own JSON (what it measured)
#   audio-flinger-api<api>.txt  the platform's view of the audio
# and it appends two blocks to the run summary: what installed, and what the engine
# said (the app's own log lines, tag EasyVoice).
set -u

api=${1:?api level}
app_apk=${2:?app apk}
test_apk=${3:?test apk}
runner=com.sachinbaria.easyvoice.test/androidx.test.runner.AndroidJUnitRunner
summary=${GITHUB_STEP_SUMMARY:-/dev/null}

echo "app APK: $app_apk"
echo "test APK: $test_apk"
echo "device: $(adb get-state 2>&1), boot completed: $(adb shell getprop sys.boot_completed 2>&1 | tr -d '\r')"

# Play Protect's verification adds a minute to every install on newer images and can
# fail outright on an unsigned-by-Play debug APK. Nothing here needs it.
adb shell settings put global verifier_verify_adb_installs 0 >/dev/null 2>&1 || true

adb install -r -t "$app_apk"
app_status=$?
adb install -r -t "$test_apk"
test_status=$?
echo "install status: app $app_status, test $test_status"

{
  echo "### API $api: install"
  echo '```'
  echo "app install: $app_status"
  echo "test install: $test_status"
  adb shell pm list packages | grep -i easyvoice || echo "no easyvoice package installed"
  adb shell pm list instrumentation || true
  echo "disk: $(adb shell df -h /data | tail -1)"
  echo '```'
} >> "$summary"

if [ "$app_status" -ne 0 ] || [ "$test_status" -ne 0 ]; then
  echo "1" > "exit-api$api.txt"
  echo "::error::an APK did not install on API $api (app $app_status, test $test_status)"
  exit 1
fi

# THE LANGUAGE'S eSPEAK DATA, STAGED BEFORE THE TEST (2026-12-26). The app downloads a language's eSpeak
# file and dictionary sources when a voice of that language is downloaded - that is the production path and
# the test needs it - but the test needs it once and the emulator's network is not always there: run
# 51905087535 died at t2 with "not ready (FETCH)", which says nothing about the app. espeak-preseed.sh puts
# the same bytes where the app would put them, verified against the APK's own catalogue, and deliberately
# does NOT write lang-<code>.ready, so the app still compiles on this image - the compile is one of the
# things the test exists to prove. A preseed that cannot run does not fail this job: the test then reports
# what the app does, which is the honest answer, and the summary says the preseed did not run.
# THE VOICE'S CONFIG URL IS BUILT FROM THE TWO COORDINATES THE WORKFLOW ALREADY SETS (VOICE_DIR and
# VOICE_KEY), so the voice is named once and this step cannot drift from the one the test downloads.
voice_url=${VOICE_CONFIG_URL:-}
if [ -z "$voice_url" ] && [ -n "${VOICE_DIR:-}" ] && [ -n "${VOICE_KEY:-}" ]; then
  voice_url="https://huggingface.co/rhasspy/piper-voices/resolve/main/$VOICE_DIR/$VOICE_KEY.onnx.json"
fi
preseed=skipped
if [ -n "$voice_url" ]; then
  if bash tools/ci/espeak-preseed.sh "$app_apk" "$voice_url"; then
    preseed=ok
  else
    preseed=failed
    echo "::warning::the eSpeak data could not be staged on API $api; the app will fetch it, and a FETCH failure below is the emulator's network, not the app"
  fi
else
  echo "VOICE_CONFIG_URL is not set: no eSpeak data staged, the app fetches its own"
fi

# THE GATE FIRST: the same class, run the way the routine test job runs it -- no
# evPiperSpeak argument -- must do nothing at all. If it ever starts downloading a
# voice and synthesizing on every build's connectedDebugAndroidTest, this says so
# here instead of someone noticing the bill.
adb logcat -c || true
adb shell am instrument -w -r -e class com.sachinbaria.easyvoice.PiperSpeakTest "$runner" > "gate-api$api.log" 2>&1
gate_status=$?
gate_lines=$(grep -c 'PIPER-EMULATOR' "gate-api$api.log" || true)
echo "gate: instrument status $gate_status, PIPER-EMULATOR lines $gate_lines (both must be 0)"
{
  echo "### API $api: gate"
  echo '```'
  echo "without -e evPiperSpeak 1: instrument status $gate_status, PIPER-EMULATOR lines $gate_lines"
  tail -3 "gate-api$api.log" || true
  echo '```'
} >> "$summary"
if [ "$gate_status" -ne 0 ] || [ "$gate_lines" -ne 0 ]; then
  echo "1" > "exit-api$api.txt"
  echo "::error::PiperSpeakTest ran without being asked on API $api -- the routine test job would pay for it"
  exit 1
fi

# AND NOW THE REAL RUN, which is asked for.
adb shell am instrument -w -r -e evPiperSpeak 1 -e class com.sachinbaria.easyvoice.PiperSpeakTest "$runner" > "instrument-api$api.log" 2>&1
status=$?
echo "$status" > "exit-api$api.txt"
cat "instrument-api$api.log"
echo "instrument exit status: $status"

# Everything a failure needs, taken BEFORE this exits: the whole log, the platform's
# view of the audio, and the test's own JSON.
adb logcat -d -v time > "logcat-api$api.txt" || true
adb shell dumpsys media.audio_flinger > "audio-flinger-api$api.txt" || true
adb pull /sdcard/Android/data/com.sachinbaria.easyvoice/files/piper-emulator-result.json "result-api$api.json" >/dev/null 2>&1 || true
# AND THE COPY INSIDE THE APP, when external storage did not give it up: the test
# writes there when getExternalFilesDir() answers null, which API 30 did in run
# 51112933169 -- a passing row with every number blank. run-as works because the
# APK is debuggable.
if [ ! -s "result-api$api.json" ]; then
  adb shell run-as com.sachinbaria.easyvoice cat files/piper-emulator-result.json > "result-api$api.json" 2>/dev/null || true
fi
# AND LAST, THE COPY THE TEST PUT IN THE LOG. A file is not always reachable from
# outside -- API 30 gave up neither the external copy nor the one inside the app in
# run 51124481086, so its row arrived with no numbers while its tests had passed.
if [ ! -s "result-api$api.json" ] || [ "$(head -c 1 "result-api$api.json")" != "{" ]; then
  adb logcat -d -s 'PIPER-EMULATOR:*' | grep 'PIPER-RESULT ' | tail -1 | sed 's/.*PIPER-RESULT //' > "result-api$api.json" 2>/dev/null || true
fi
# A FILE THAT IS NOT THERE IS SAID, NOT LEFT EMPTY: an empty file made the report
# job print "Expecting value: line 1 column 1" in place of a note.
if [ ! -s "result-api$api.json" ] || [ "$(head -c 1 "result-api$api.json")" != "{" ]; then
  printf '{"api": %s, "result_missing": true}\n' "$api" > "result-api$api.json"
fi

# THE CELLS, PUBLIC, FROM THE LEVEL THAT MEASURED THEM (2026-12-26). The report job builds the table, but it runs
# only after EVERY level finishes, so while a run is going the only public surface is each job's own annotations -
# and a failing level's annotation is the first assertion, not the cells. That is how a run could show "error -1"
# on a level whose t4 had in fact produced a WAV, and it is why "did t4 run" had to be answered by inference
# instead of by reading. This prints the same cells the table will, one ::notice:: per level, from the level's own
# result file, so they are readable while the run is still going. It never fails the job: an unreadable result
# file is said, not swallowed.
cells=$(python3 - "result-api$api.json" <<'CELLS8K'
import json, sys
try:
    r = json.load(open(sys.argv[1]))
except Exception:
    r = {}
def g(k):
    v = r.get(k, "")
    return "?" if v is None or v == "" else str(v)
print("API %s: client=%s | onStart=%s | file=%s | refused=%s | platform=%s | fresh=%s %s" % (
    r.get("api", "?"), g("service_wav"), g("service_started"), g("service_file"),
    g("service_refused_error"), g("service_platform_wav"), g("fresh_error"), g("fresh_file")))
CELLS8K
)
[ -n "$cells" ] || cells="API $api: no cells, the result file could not be read"
echo "::notice::$cells"

# THE ENGINE'S OWN WORDS. EasyVoiceLogger tags everything "EasyVoice", so this is the
# engine's log and nothing else -- not a grep for the word "piper" over a whole log,
# which is how the first version of this ended up printing a carrier-config dump.
{
  echo "### API $api: what the engine said"
  echo '```'
  adb logcat -d -s 'EasyVoice:*' | tail -60 || true
  echo '```'
} >> "$summary"

# WAS THE APP EVER ASKED TO SPEAK AT ALL (2026-12-27, run 52101598635). Seven of twelve levels went red on one
# assertion - t4e's file client told null, no onStart, no onDone, no onError - and the two causes need opposite
# fixes: the app was handed the request and left the client unanswered (the app's), or the request never reached
# the app (the test's). The summary above cannot answer that: it prints the LAST SIXTY lines of the engine log,
# and test order is not source order, so those lines belong to whichever test ran last rather than to the one
# that failed. The app logs one line at the entry of onSynthesizeText (EasyVoiceTtsService.kt:4548) under the
# EasyVoice tag, and the whole log is already on disk at logcat-api$api.txt - so this reads THAT, counts the
# entry lines, and prints them. Zero means no synthesis request reached the app's own entry point on this level.
entry_lines=$(grep -ac 'onSynthesizeText entry' "logcat-api$api.txt" 2>/dev/null || true)
entry_lines=${entry_lines:-0}
{
  echo "### API $api: was the app asked to speak"
  echo '```'
  echo "onSynthesizeText entry lines in the whole log: $entry_lines"
  if [ "$entry_lines" = "0" ]; then
    echo "ZERO: no synthesis request reached the app's entry point on this level, so a client left"
    echo "with no answer here was never handed to the app. Look at the test that asked, not at the"
    echo "service's early returns."
    echo "ONE MORE READING FIRST (2027-01-02): this line is written only while the app's logging switch"
    echo "is ON - with it off the entry line is not built at all, which is what the owner asked for. A"
    echo "run with logging off therefore reports zero here however many requests it made."
  else
    # THE ID IS NOT THE IDENTIFIER HERE. Every entry line says `id none`, because the tests never pass
    # KEY_PARAM_UTTERANCE_ID - so the id cannot tell two requests apart and printing it as though it could is
    # noise in the one place a reader is looking for a fact. The callback class and the timestamp are what
    # identify a request: FileSynthesisCallback for synthesizeToFile, PlaybackSynthesisCallback for speak.
    grep -a 'onSynthesizeText entry' "logcat-api$api.txt" | tail -6 \
      | sed -E 's/^([0-9]{2}-[0-9]{2} [0-9:.]+).*onSynthesizeText entry: id ([^,]*), callback (.*)$/\1 id=\2 callback=\3/' \
      | sed -E 's/ id=none / /'
  fi
  echo '```'
} >> "$summary"

# AND THE ABSENCE OF THE FETCH, NAMED - THE PART OF IT THAT IS THE STAGING'S BUSINESS (2026-12-26).
# The app logs one INFO line per eSpeak file it actually downloads ("espeak fetch <name> for <url>").
# THE LANGUAGE FILE (espeak-ng-data/lang/...) IS THE ONE THAT MATTERS: if it is fetched, the staging did not
# land and the step bought nothing. The DICTSOURCE FILES ARE EXPECTED TO BE FETCHED ONCE even when the staging
# worked, and that is the app's own behaviour, not the step's failure: PiperEngine.kt:964 deletes a language's
# sources after a successful compile, and the second language of a pair ("en" beside "en-US") shares English's
# three dictsource files with the first, so its compile finds them gone and awaitLanguage's documented retry
# fetches exactly those three again. Run 51907716481 on API 36 shows precisely that - en_emoji, en_list,
# en_rules, no language file - so a bare count would have called a correct staging a failure.
fetch_lang=$(grep -ac "espeak fetch .*espeak-ng-data/lang/" "logcat-api$api.txt" 2>/dev/null || true)
fetch_src=$(grep -ac "espeak fetch" "logcat-api$api.txt" 2>/dev/null || true)
fetch_lang=${fetch_lang:-0}
fetch_src=${fetch_src:-0}
fetch_names=$(grep -a "espeak fetch" "logcat-api$api.txt" 2>/dev/null | sed 's/.*espeak fetch \([^ ]*\) .*/\1/' | sort | uniq -c | tr '\n' ' ')
{
  echo "### API $api: eSpeak data"
  echo '```'
  echo "preseed: $preseed"
  echo "fetches of the language file (must be 0 when the preseed ran): $fetch_lang"
  echo "fetches in all: $fetch_src ${fetch_names:+-- $fetch_names}"
  echo "dictsource fetches are the app's own delete-after-compile, see the note in piper-speak.sh"
  echo '```'
} >> "$summary"
if [ "$preseed" = "ok" ] && [ "$fetch_lang" != "0" ]; then
  echo "::error::the eSpeak data was staged and the app still fetched the language file $fetch_lang time(s) on API $api - the staging bought nothing"
  echo "1" > "exit-api$api.txt"
  exit 1
fi


# Sample the first-run callback on the same APK, without rerunning the long Piper suite.
# Each sample clears the app and test package data and uses its own log; the wrapped
# engine and the emulator are reused, so these are fresh app starts, not fresh boots.
repeats=${PIPER_T0_REPEATS:-0}
case "$repeats" in
  0|3|5) ;;
  *) echo "::error::invalid t0 repeat count (expected 0, 3 or 5)"; echo 1 > "exit-api$api.txt"; exit 1 ;;
esac
if [ "$repeats" -ne 0 ]; then
  out="t0-repeat-api$api"
  mkdir -p "$out"
  for ((i=1; i<=repeats; i++)); do
    sample="$out/sample-$i"
    # Never measure if the reset failed or if a stale log could be read as this sample.
    if adb shell pm clear com.sachinbaria.easyvoice.test > "$sample.reset" 2>&1 &&
       grep -qx 'Success' <(tr -d '\r' < "$sample.reset") &&
       adb shell pm clear com.sachinbaria.easyvoice >> "$sample.reset" 2>&1 &&
       [ "$(tr -d '\r' < "$sample.reset" | grep -cx 'Success')" = 2 ] && adb logcat -c; then
      timeout 240s adb shell am instrument -w -r -e evPiperSpeak 1 \
        -e class 'com.sachinbaria.easyvoice.PiperSpeakTest#t0_aFreshInstallServesAClient' "$runner" \
        > "$sample.instrument.log" 2>&1
      echo "$?" > "$sample.exit"
      adb logcat -d -v time > "$sample.logcat.txt"
      echo "$?" > "$sample.logcat.exit"
    else
      echo 'App/test reset or log clear failed; no fresh sample taken' >> "$sample.reset"
    fi
  done
  # WHAT ONE SAMPLE IS, AND WHAT IT IS NOT. pm clear starts the app from nothing, but the
  # emulator and the wrapped engine have been up since the suite began, so a sample is a
  # fresh app START and not a fresh system BOOT: engine state that outlives the app can
  # carry across samples. Said in the annotations, where a reader of the run meets the
  # count, because five samples read as five cold boots would over-read the spread.
  echo "::notice::API $api: the t0 repeat series is $repeats fresh app starts (package data cleared before each) on one already-booted emulator, not fresh system boots -- the wrapped engine's own state persists across samples"
  python3 - "$out" "$repeats" <<'REPEATS'
import collections, json, pathlib, re, sys
out, count = pathlib.Path(sys.argv[1]), int(sys.argv[2])
pattern = re.compile(r"a fresh install, no screen ever opened, PLAYBACK client: onStart=(true|false), done=(true|false), error=(null|-?\d+), languages in the list when it ran=(\d+)")
def read(path):
    return path.read_text(errors="replace") if path.exists() else ""
rows, spread = [], collections.Counter()
for i in range(1, count + 1):
    stem = f"sample-{i}"
    status = read(out / f"{stem}.exit").strip()
    log_status = read(out / f"{stem}.logcat.exit").strip()
    lines = read(out / f"{stem}.logcat.txt").splitlines()
    results = [m.groups() for line in lines if re.search(r" I/PIPER-EMULATOR\(", line)
               if (m := pattern.search(line))]
    instrument = read(out / f"{stem}.instrument.log")
    one_test_passed = bool(re.search(r"^OK \(1 test\)\s*$", instrument, re.M))
    row = {"sample": i, "instrument_status": status or None, "logcat_status": log_status or None}
    if status in ("", "124") or log_status != "0" or len(results) != 1:
        label, passed = "unmeasured", False
    else:
        start, done, error, languages = results[0]
        label = f"onStart={start}, done={done}, error={error}"
        # THE PASS RULE IS THE TEST'S, NOT THIS SCRIPT'S (2026-12-27). This line used to require
        # onStart=true as well, which was t0's criterion on the day it was written. When the owner took
        # that requirement out of t0 (162f7130), the test passed five of five and THIS line still called
        # every sample failed - a red that measured a pass, reported as "0/5 passed; 5 x onStart=false,
        # done=true, error=null". A harness that re-implements the assertion it is counting will disagree
        # with it the first time the assertion changes, and the disagreement looks like a defect in the app.
        # So the verdict is the instrument's own - exit 0 and the OK line for exactly one test - and the
        # onStart/done/error combination is reported as an OBSERVATION, which is what it is.
        passed = status == "0" and one_test_passed
        row.update(onStart=start == "true", done=done == "true", error=None if error == "null" else int(error), languages=int(languages))
    row.update(outcome=label, passed=passed)
    spread[label] += 1
    rows.append(row)
report = {"requested": count, "passed": sum(row["passed"] for row in rows), "spread": dict(spread), "samples": rows}
(out / "spread.json").write_text(json.dumps(report, indent=2) + "\n")
print(f"t0 fresh-app repeats: {report['passed']}/{count} passed; " + "; ".join(f"{n} x {k}" for k, n in spread.items()))
sys.exit(0 if report["passed"] == count else 1)
REPEATS
  repeat_status=$?
  {
    echo "### API $api: t0 repeat spread"
    echo "scope: fresh app starts on one already-booted emulator, not fresh system boots -- the wrapped engine's state persists across samples"
    echo '```'
    cat "$out/spread.json"
    echo '```'
  } >> "$summary"
  # THE SPREAD AS AN ANNOTATION (2026-12-27). A step summary and an artifact are both
  # invisible from outside without a login, so the counts that a reader most needs were
  # reachable only by opening the job in a browser. The annotations are public, so the
  # spread goes there too, on every series, pass or fail.
  python3 - "$out" <<'SPREADNOTICE'
import json, pathlib, sys
d = json.loads((pathlib.Path(sys.argv[1]) / "spread.json").read_text())
counts = "; ".join("%d x %s" % (n, k) for k, n in d["spread"].items())
print("::notice::t0 repeat spread: %d/%d passed; %s" % (d["passed"], d["requested"], counts))
SPREADNOTICE
  if [ "$repeat_status" -ne 0 ]; then
    echo "::error::t0 repeat series failed or did not measure every sample on API $api; each sample is a fresh app start on one already-booted emulator, not a fresh system boot; see the repeat spread and sample logs"
    if [ "$status" -eq 0 ]; then status=1; fi
    echo "$status" > "exit-api$api.txt"
  fi
fi

exit "$status"
