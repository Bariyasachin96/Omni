#!/usr/bin/env bash
# Say WHY the run went red, in one line, before anyone reads a thousand log lines.
#
#   bash tools/ci/why-failed.sh            (from an `if: failure()` step)
#
# THE PROBLEM THIS SOLVES. Every failure this pipeline has had since run 795 has
# been the accessibility job, and NOT ONE of them was a real accessibility
# regression:
#
#   795-797  the emulator could not make its userdata partition (a FATAL line
#            buried a thousand adb errors above the noise)
#   849-857  a genuine dependency conflict between the app and androidTest graphs
#   866      a transient repository failure -- the same run's build job resolved
#            the identical classpath and published the APK
#   868-869  set -o pipefail in a script the emulator action runs with dash
#
# All four looked identical from the outside: one red X. Twice that cost a wrong
# diagnosis and a reverted-for-nothing change. This reads what actually happened
# and says which KIND it was, so the next person starts from the answer.
#
# It never fails the run -- the step that already failed did that. This only
# explains.
set -u
LOG=${EV_GRADLE_LOG:-/tmp/ev-gradle.log}

# THE INSTRUMENT LOG IS A SECOND SOURCE, AND IN THE PORT WIRING JOB IT IS THE ONLY ONE (2026-12-27, run
# 52056905124). port-wiring.sh runs PortWiringTest through `adb shell am instrument`, not through Gradle, so the
# Gradle log in that job is a SUCCESSFUL build and says nothing about the failure. This classifier therefore fell
# through every rule to its last line and published "UNCLASSIFIED ... does not recognise this one" for a red whose
# assertion was sitting in a file next to it (PortWiringTest.kt:358). The port wiring script writes
# instrument-api<level>.log in the job's working directory; EV_INSTRUMENT_LOG names it explicitly for any workflow
# that writes it somewhere else. Nothing else about the existing rules changes: they still read the Gradle log, and
# this is only consulted by the instrumentation branch below.
INST=${EV_INSTRUMENT_LOG:-}
if [ -z "$INST" ]; then
  for f in instrument-api*.log; do [ -s "$f" ] && INST=$f && break; done
fi
# The Gradle log plus the instrument log, in that order, for the rules that can come from either.
withinst() { cat "$LOG" 2>/dev/null; [ -n "$INST" ] && cat "$INST" 2>/dev/null; printf '\n'; }

# AN ANNOTATION IS ONE LINE, AND GITHUB KEEPS ONLY ITS FIRST (2026-12-30). say() is handed one string that often runs
# across three lines - the fallback's is "UNCLASSIFIED ... the last / 40 lines of the Gradle log are below. If it turns
# out to be a KIND that can happen again, add its signature here." - and the annotation that reached the run ended at the
# first newline: "the last", with the rest of the sentence and every word of the advice silently dropped. Twenty-one
# callers pass a message shaped like that, so the annotations this script exists to write were arriving as fragments.
# The full text still goes to the log under the banner; the ANNOTATION is collapsed to one line, which is the only shape
# GitHub carries.
say() {
  local one
  one=$(printf '%s' "$1" | tr '\n' ' ' | sed -e 's/  */ /g' -e 's/^ //' -e 's/ $//')
  echo "::warning::$one"; echo; echo "=============================================================="; echo "  $1"; echo "=============================================================="; }

# A PUBLISH THAT FAILED (2026-12-23). The producer trace's last step pushes the run's lines back onto its
# branch. When that push is rejected the job ends red for a reason that has nothing to do with what it
# measured, and the numbers the run existed for are simply not on the branch -- the worst kind, because the
# run looks done. It is read from EV_STEP_LOG when the workflow writes the push's output to one
# (`git push 2>&1 | tee /tmp/ev-push.log` and EV_STEP_LOG=/tmp/ev-push.log), and from the Gradle log
# otherwise, because a step that runs inside it lands there.
STEPS=${EV_STEP_LOG:-}
pushlog() { [ -n "$STEPS" ] && [ -s "$STEPS" ] && cat "$STEPS"; printf '\n'; cat "$LOG"; }
if pushlog | grep -qE '! \[rejected\]|failed to push some refs|remote: error: GH006|protected branch hook declined|non-fast-forward'; then
  say "INFRASTRUCTURE: the PUBLISH failed, so this run's numbers are NOT on the branch. Nothing the app did
  is in this red. Fetch the branch, rebase the run's commit onto it and re-run; the measurement itself was
  probably fine and its result was lost."
  pushlog | grep -m 5 -E '! \[rejected\]|failed to push some refs|GH006|protected branch|non-fast-forward' || true
  exit 0
fi

# A HARNESS STATED ITS OWN VERDICT (2026-12-25). Every harness in tools/verify ends on a line beginning
# "HARNESS VERDICT:", and until now this classifier had no rule for it - so a step that runs a harness and
# fails got "UNCLASSIFIED. tools/ci/why-failed.sh does not recognise this one" as its annotation while the
# harness's own words sat in the log. That is the defect 212 fixed one layer in (a verdict that could not be
# read) and the one the integrator fixed a layer out for registernatives (a step that threw its harness's
# lines away). The rule belongs HERE rather than in each step, because a step is where it will be forgotten:
# build.yml runs smartnumber and segmenter directly, voice-catalogue.yml runs voicecatalogue, and any step
# added tomorrow runs a harness too.
#
# IT NEEDS THE HARNESS'S OUTPUT TO REACH THIS LOG. A step that runs a harness should tee it, the way the
# registernatives step now does: `bash tools/verify/<h>/run.sh 2>&1 | tee "$EV_STEP_LOG"`. Reading $LOG
# alone is not enough - the Gradle log carries no harness lines.
if pushlog | grep -q '^HARNESS VERDICT:'; then
  verdict=$(pushlog | grep '^HARNESS VERDICT:' | tail -1)
  cases=$(pushlog | grep '^HARNESS CASES:' | tail -1 || true)
  # A PASSING HARNESS IS NOT THE REASON THE STEP FAILED (2027-01-01). This rule fired on ANY verdict line, PASS
  # included, and the log it reads is shared by every step in the job. Build Easy Voice Native run 53085082169
  # failed in "Check which ABIs carry the Phonon library" - a script that runs no harness at all - and the summary
  # said "A HARNESS FAILED ... HARNESS VERDICT: PASS registernatives piperphase=0 pexported=0 piperjvm=0": a passing
  # harness from an earlier step, blamed for a later step's failure, with advice to read a baseline table the failing
  # step never touched. So a PASS is printed as what it is and the classifier keeps looking for the real cause.
  case "$verdict" in
    *"VERDICT: PASS"*)
      printf '%s\n' "the last HARNESS VERDICT in this log is a PASS, so no harness is the reason for this red: $verdict" ;;
    *)
  # THE ADVICE IS NOT THE EVIDENCE (2026-12-30). This rule used to put its advice in the annotation and the harness's
  # own verdict on the next line of STDOUT - the job log - so a run's summary told a reader to compare figures they
  # could not see, and the log they were told to read needs admin rights the lane does not have (403 on the jobs API).
  # The verdict IS the message: it names the harness and the numbers that moved. It goes in the annotation, so the
  # summary is enough on its own.
      say "A HARNESS FAILED, and this is its own line: $verdict -- read the figures against tools/ci/harness-baselines.tsv: a figure above its row (or below, for a coverage row) is the red, and the runner names which one moved. A harness that says CANNOT SEE, or that has no verdict line at all, measured NOTHING - that is a fault in the harness, not a finding about the app."
      printf '%s\n' "$verdict"
      [ -z "$cases" ] || printf '%s\n' "$cases"
      exit 0 ;;
  esac
fi

# A HARNESS THAT STOPPED BEFORE STATING ITS VERDICT (2026-12-28, run 52343848906). The registernatives step tees the
# harness's output into $EV_STEP_LOG, and the harness prints "HARNESS VERDICT: ..." as its last line. On that run the
# step log held the harness's own phase lines - "Piper bridge: 7 native methods declared, 7 registered, 0 problems" -
# and no verdict at all, so the rule above found nothing to quote and this file answered UNCLASSIFIED. That names the
# instrument rather than the cause: the harness ran, printed what it got through, and stopped before its own summary.
# A harness that stops there stopped early, and its last lines are the only evidence there is, so say that and quote
# them instead of guessing which phase threw.
if [ -n "$STEPS" ] && [ -s "$STEPS" ] && ! grep -q '^HARNESS VERDICT:' "$STEPS" \
   && grep -qE '^HARNESS CASES:|^Java_ symbols exported|^Piper bridge:|^IDENTICAL$|^FAILED$|problems' "$STEPS"; then
  say "A HARNESS STOPPED BEFORE IT STATED A VERDICT. Its output is in $STEPS and there is no HARNESS VERDICT line in
  it, so it did not reach the end of its own run. The last lines below are what it printed before it stopped; the
  failure is in the phase that came after them. This is a red about the harness or about the tool it builds with, not
  a figure about the app."
  tail -20 "$STEPS"
  exit 0
fi

if [ ! -s "$LOG" ]; then
  say "GRADLE NEVER RAN. The failure is BEFORE it -- a setup step, the shell that
  runs the emulator action's script, the SDK install, or the emulator itself.
  Read the step that is marked failed, not the Gradle output; there is none."
  exit 0
fi

# A CORRUPT SDK SYSTEM IMAGE, not the app (2026-12-22, run 1130). The emulator
# action installs the image before the tests, and when that download arrives
# broken sdkmanager says "Error reading Zip content from a SeekableByteChannel"
# while preparing "system-images;android-..."; no emulator then boots, and the
# action's own cleanup adds "could not connect to TCP port 5554: Connection
# refused". Nothing the app did is involved, and the fix is to re-run the job.
if grep -qE 'Error reading Zip content from a SeekableByteChannel|An error occurred while preparing SDK package .*System Image' "$LOG" \
   || { grep -q 'could not connect to TCP port 5554' "$LOG" && grep -qE 'system-images;android' "$LOG"; }; then
  say "INFRASTRUCTURE: the SDK SYSTEM IMAGE download was corrupt, so no emulator
  booted and no test ran. This is not the app and not your change. RE-RUN THE
  FAILED JOB: the image downloads again from scratch. If it repeats on two
  re-runs in a row, it is the runner image's cache and not this run."
  grep -m 5 -E 'Error reading Zip content|preparing SDK package|could not connect to TCP port 5554' "$LOG" || true
  exit 0
fi

# A RATE LIMIT THAT OUTLASTED THE RETRY (2026-12-23). gradle-retry.sh now stops itself at a deadline and
# exits 75, so a run that never resolved its dependencies ends with "still failing after N attempt(s) on a
# transient repository failure" instead of looking like a code failure -- and the classifier, which only knew
# "Could not find", called it UNCLASSIFIED. A 429 is not a hiccup: it answers to being asked again in
# minutes, and nothing in the tree can ride that out, so it belongs under INFRASTRUCTURE by name.
# NAME WHAT THE LOG ACTUALLY SAYS, NOT WHAT IT USUALLY SAYS (2026-12-25). This rule used to match the retry
# script's "still failing after N attempt(s) on a transient repository failure" and then assert "a repository
# rate-limited this runner (429 Too Many Requests)" - a cause it had not verified, because gradle-retry's
# transient vocabulary is much wider than 429 (Connection reset, Read timed out, a plugin artifact it could not
# resolve). On run 51791032378 the annotation therefore named a 429 over a log whose own words were a plugin
# that "was not found". The two cases are separated now, and each quotes the line that decided it.
if grep -qE 'status code 429|Too Many Requests' "$LOG"; then
  say "INFRASTRUCTURE: a repository RATE-LIMITED this runner (429 Too Many Requests) and the retry ran out of
  attempts or of its deadline. Nothing the app did is in this red. Re-dispatch; if it repeats on the same job,
  the fix is to take that fetch out of the build's critical path, not a longer wait."
  grep -m 5 -E 'status code 429|Too Many Requests' "$LOG" || true
  exit 0
fi
if grep -qE 'still failing after [0-9]+ attempt\(s\) on a transient repository failure' "$LOG"; then
  say "INFRASTRUCTURE: DEPENDENCY RESOLUTION GAVE UP after the retry's attempts on a TRANSIENT failure. This
  log names NO 429, so do not read it as a rate limit: the line below is what the retry script matched, and
  anything under it that names a plugin or an artifact is Gradle's SUMMARY of the same failure rather than its
  cause. Nothing the app did is in this red. Re-dispatch; if it repeats, the transient line below is the thing
  to take out of the critical path."
  grep -m 5 -E 'Could not (find|resolve|GET|HEAD|download)|could not resolve plugin artifact|was not found in any of the following sources|Connection reset|Read timed out|connect timed out|Premature end of Content-Length|502 Bad Gateway|503 Service|504 Gateway' "$LOG" || true
  exit 0
fi
# THE SAME VOCABULARY AS THE SCRIPT THAT RETRIES (2026-12-25). gradle-retry.sh decides "transient" from its own
# list, which also knows "could not resolve plugin artifact", "was not found in any of the following sources" and
# "Premature end of Content-Length". A failure matching only one of those is retried four times and exits 75
# there, and here it matched nothing and read as UNCLASSIFIED - two classifiers, two vocabularies, and the one a
# person reads is the smaller. Run 51787611157 is the case: the retry script said "still failing after 4
# attempt(s) on a transient repository failure" and this said it did not recognise the failure.
if grep -qE 'Could not (find|resolve|GET|HEAD|download)|could not resolve plugin artifact|was not found in any of the following sources|Connection reset|Read timed out|connect timed out|Premature end of Content-Length|502 Bad Gateway|503 Service|504 Gateway' "$LOG"; then
  say "INFRASTRUCTURE: a REPOSITORY failure, not your code.
  Check whether the OTHER job in this same run resolved the same classpath --
  if it did, this is a flake and re-running the failed job is the fix.
  tools/ci/gradle-retry.sh already retried it three times."
  grep -m 5 -E 'Could not (find|resolve|GET|HEAD|download)' "$LOG" || true
  exit 0
fi

# A COMPILE ERROR IS NOT A TEST RESULT AND NOT AN APP DEFECT (2026-12-27). App compiles #52124410709 failed with
#   e: file:///.../AccessibilityChecksTest.kt:612:40 Unresolved reference 'getLineWidth' on receiver of type
#   'TextLayoutResult'.
# and this classifier published "REAL: an ACCESSIBILITY CHECK FAILED. This is a defect in the app, not the pipeline"
# for it. Nothing ran: the test source did not compile, no emulator booted, the app was never executed. The cause was
# the rule below matching the bare string "AccessibilityCheck", which is a substring of the TEST FILE'S OWN NAME, so
# every failure in that file - a compile error, a timeout, a missing layout - read as an app defect. A compiler line
# is therefore classified FIRST, and it names the file, line and symbol instead of a category.
# AND IT NO LONGER TELLS THE READER TO DISCARD IT (2026-12-31). The annotation this branch publishes used to end "so
# this is neither a test result nor an app defect", which on run 52968836082 was published for VoiceScreen.kt passing a
# Context to a function that no longer took one - an app defect, told to the reader as something to skip. The class
# the sentence was guarding against is "not a TEST failure", and that is what it says now.
if grep -qE '^e: file:///|^e: .+\.kts?:[0-9]+:[0-9]+|^e: .*Unresolved reference|Compilation error|Execution failed for task .:compile[A-Za-z:]*Kotlin' "$LOG"; then
  # THE FIRST ERROR LINE GOES IN THE ANNOTATION ITSELF (2026-12-27, App compiles #514). The branch below already
  # said the KIND - "a compile error, nothing ran" - and that was a real improvement on "an ACCESSIBILITY CHECK
  # FAILED" for the same red. But it printed the file, line and symbol to stdout only, so the commit page said what
  # kind of failure it was and not where: the same defect the device-test branch fixed in 2026-12-23 with "the
  # annotation has to carry the reason, not only the kind". GitHub shows one line of a ::warning:: in the checks
  # list, so the line that carries the file and symbol has to BE the first line.
  first_err=$(grep -m 1 -E '^e: file:///|^e: .+\.kts?:[0-9]+:[0-9]+|^e: .*Unresolved reference|Compilation error' "$LOG" || true)
  if [ -z "$first_err" ]; then
    first_err="no e: line matched, so this is Gradle's own failure; the log below names it"
  fi
  say "REAL: A COMPILE ERROR - $first_err
  Nothing ran: the compiler refused the source, so there is no test result to read. THIS IS A DEFECT IN THE SOURCE,
  NOT IN THE PIPELINE - the tree does not compile, which is the app's own failure however the source came to be that
  way, and it is the one thing here that must not be discounted. Every error line follows."
  grep -m 8 -E '^e: file:///|^e: .+\.kts?:[0-9]+:[0-9]+|^e: .*Unresolved reference|Compilation error' "$LOG" || true
  exit 0
fi

# AND THE ACCESSIBILITY RULE MATCHES THE CHECK, NOT A FILE NAME (2026-12-27). "AccessibilityCheck" as a bare
# alternative is what misfired above, and "accessibility check" was the same shape one word over: a step called "Run
# accessibility checks on an emulator" would have matched it. What a real check failure produces is the exception or
# one of ATF's own check classes, so those are what this matches now.
if grep -qE 'AccessibilityViewCheckException|ContrastCheck|SpeakableTextPresentCheck|TouchTargetSizeCheck|DuplicateSpeakableTextCheck|TextContrastCheck' "$LOG"; then
  say "REAL: an ACCESSIBILITY CHECK FAILED. This is a defect in the app, not the
  pipeline. Do NOT add continue-on-error. The uploaded HTML report names the
  exact node and the exact check."
  grep -m 20 -E 'AccessibilityViewCheckException|Check|at com.sachinbaria.easyvoice' "$LOG" || true
  exit 0
fi

if grep -qE 'Lint found errors in the project|Lint found fatal errors' "$LOG"; then
  say "REAL: ANDROID LINT found an issue (warnings count, app/build.gradle.kts sets
  warningsAsErrors). It is Android's or an AndroidX library's own rule; fix the
  line it names, or suppress it AT that line with the reason beside it. The
  lint step printed app/build/reports/lint-results-debug.txt above."
  grep -m 20 -E 'Lint found|: (Error|Warning): ' "$LOG" || true
  exit 0
fi

if grep -qE '^e: |compileDebugKotlin FAILED|compileReleaseKotlin FAILED|Unresolved reference|error: ' "$LOG"; then
  say "REAL: a COMPILE error. Fix the line it names."
  grep -m 20 -E '^e: |error: ' "$LOG" || true
  # THE LINE THAT NAMES IT GOES IN AN ANNOTATION (2026-12-23). A compile error is the red that matters most
  # and the one this repository sees most often, and the ::warning above carries none of it: run 51271662627's
  # "App compiles" job published only "gradlew failed for a real reason" while the `e:` line sat in a log that
  # needs admin rights to download. Three lines is enough to name a file, a line and a symbol.
  if [ -n "${GITHUB_ACTIONS:-}" ]; then
    msg=$(grep -m 3 -E '^e: |error: ' "$LOG" | cut -c1-300 | sed -e 's/%/%25/g' -e 's/\r/%0D/g' |
          awk 'BEGIN{ORS=""} NR>1{print "%0A"} {print}')
    [ -n "$msg" ] && echo "::error title=compile error::$msg"
  fi
  exit 0
fi

if grep -qE 'device offline|emulator-5554. not found|Timeout waiting for emulator|INSTALL_FAILED|Not enough space|FATAL' "$LOG"; then
  say "INFRASTRUCTURE: the EMULATOR or the device. Grep the FULL job log for
  'FATAL' before reading a single adb line -- runs 795-797 were a disk-space
  FATAL wearing a KVM costume."
  grep -m 10 -E 'FATAL|Not enough space|Timeout waiting' "$LOG" || true
  exit 0
fi

# A DEVICE TEST FAILED. AGP's console says only "There were failing tests" and
# points at an HTML report on the runner, which is gone with it -- run 972's
# baseline-profile job said nothing more than that. The test's name, message and
# stack are in the JUnit XML AGP writes beside the report, so print them here.
if grep -q 'There were failing tests' "$LOG"; then
  failures=$(python3 -I - <<'PY'
import glob
import xml.etree.ElementTree as ET
files = sorted(glob.glob('**/build/outputs/androidTest-results/**/*.xml', recursive=True))
shown = 0
for path in files:
    try:
        root = ET.parse(path).getroot()
    except Exception:
        continue
    for case in root.iter('testcase'):
        for kind in ('failure', 'error'):
            for node in case.findall(kind):
                shown += 1
                print('--- %s.%s  (%s)' % (case.get('classname'), case.get('name'), path))
                msg = (node.get('message') or '').strip()
                body = (node.text or '').strip()
                # A FAILURE WITH NO MESSAGE ATTRIBUTE STILL HAS A REASON (2026-12-23). Run 51253621522's
                # assertion arrived with an empty message attribute, so the annotation read "::" and said
                # nothing at all. The exception's own first line carries the reason, so it is used when
                # the attribute is blank - and said so when there is neither.
                print(msg[:2000] if msg else (body.splitlines()[0][:2000] if body else '(no message on this failure)'))
                print('\n'.join(body.splitlines()[:30]))
print('(%d failing test(s) in %d result file(s))' % (shown, len(files)))
PY
)
  if printf '%s' "$failures" | grep -qE 'AccessibilityViewCheckException|AccessibilityCheck|ContrastCheck|SpeakableTextPresentCheck|TouchTargetSizeCheck|DuplicateSpeakableTextCheck'; then
    say "REAL: an ACCESSIBILITY CHECK FAILED. This is a defect in the app, not the
  pipeline. Do NOT add continue-on-error. The test and the node are below."
  else
    say "A DEVICE TEST FAILED -- the test itself on the emulator, not the build.
  Its name, message and stack are below."
  fi
  # THE ANNOTATION HAS TO CARRY THE REASON, NOT ONLY THE KIND (2026-12-23). GitHub shows one line of a
  # ::warning:: in the checks list and the rest only in the job log, and this repository's job log needs
  # admin rights to download -- so a red said "a device test failed" and the assertion's own numbers were
  # unreachable. The failing test's name and the first line of its message go into an ::error annotation
  # as well, which is readable from the commit itself.
  # EVERY FAILING TEST GETS ITS OWN ANNOTATION, NOT ONLY THE FIRST (2026-12-27, run 52068702277). This block has
  # always collected every failure from the JUnit XML - the loop above walks every testcase in every result file and
  # the count line says how many - and then published ONE of them: `awk '/^--- /{...; exit}'` takes the first and
  # stops. So a run with one broken screen and a run with six read identically from the commit page, and the other
  # five were printed only into a job log that needs admin rights to download. That is the same defect as a verdict
  # line nobody quotes: the collector measured it and the reporter threw it away, which is why "how many are behind
  # this one" could not be answered from the run.
  # GITHUB ALLOWS TEN ERROR ANNOTATIONS PER STEP, so the first nine failures get one each and the tenth carries the
  # count and every failing name - a run with more than nine names the rest there rather than dropping them. A zero
  # here is itself a finding: the log said "There were failing tests" and the XML held none, so the annotation says
  # that instead of going quiet.
  # THE COUNT LINE IS NOT A MESSAGE (found by testing this block against a fabricated 3-failure block): python
  # prints "(N failing test(s) in M result file(s))" AFTER the last failure, so a naive `getline m` after the last
  # "--- " header read the count as that failure's reason. It is removed before the pairing, not filtered after.
  # THE PAIRING DOES NOT USE `getline` (found by testing this block against a fabricated one-line-per-failure block,
  # where getline read the NEXT failure's header as this one's message). A header is paired with the first
  # non-header line that follows it, and a header with nothing under it says so rather than borrowing the next one.
  pairs=$(printf '%s\n' "$failures" | awk '
    /^--- / { if (h != "") printf "%s\t%s\n", h, (m == "" ? "(no message on this failure)" : m); h = $0; m = ""; next }
    { if (h != "" && m == "") m = $0 }
    END { if (h != "") printf "%s\t%s\n", h, (m == "" ? "(no message on this failure)" : m) }
  ')
  total=$(printf '%s\n' "$pairs" | grep -c . || true)
  if [ "$total" -eq 0 ]; then
    echo "::error title=device test failed::the Gradle log says \"There were failing tests\" and no JUnit XML in this job carried a failure. Read the whole log: the failure is in the test RUN (a crash, a timeout, an install), not in an assertion."
  else
    n=0
    while IFS=$'\t' read -r head msg; do
      [ -z "${head:-}" ] && continue
      n=$((n + 1))
      [ "$n" -le 9 ] || continue
      echo "::error title=device test failed ($n of $total)::$(printf '%s' "$head :: $msg" | cut -c1-1800 | sed -e 's/%/%25/g' -e 's/\r/%0D/g')"
    done <<< "$pairs"
    names=$(printf '%s\n' "$pairs" | awk -F'\t' 'NF{ t=$1; sub(/^--- /, "", t); sub(/  \(.*$/, "", t); printf "%s%s", (n++ ? "; " : ""), t }')
    echo "::error title=$total device test(s) failed::$(printf '%s' "$names" | cut -c1-1800 | sed -e 's/%/%25/g' -e 's/\r/%0D/g')"
  fi
  # A KNOWN FLAKY WITH A REASON, NOT A TOLERANCE (2026-12-26). Run 51882761761 failed two device tests
  # on the eSpeak data fetch: EngineCompatTest.aPiperVoiceDownloadsAndSpeaks and
  # EspeakLanguageReloadTest.aLanguageInstalledAfterEspeakStartsIsSpeakable, both with
  # "could not be set up (FETCH)". It was NOT the app: the phone reached the host (the reload test's own
  # HEAD probe answered), the voice body came from huggingface.co and arrived in the same test, nothing
  # landed on the eSpeak data, download or emulator path between the green run eight hours earlier and
  # this one, and the device step took 6m13s against 6m02s - so nothing sat on a 30 s read timeout. What
  # failed is the fetch from raw.githubusercontent.com for this runner's address. The rule is here rather
  # than in the test because a skip or a tolerance in the test would hide a real regression later; a
  # named flaky in the classifier says the reason out loud and leaves the test's assertion alone.
  # TWO WORDINGS, ONE CAUSE (2026-12-26). The same fetch failing reaches this script as "could not be set up
  # (FETCH)" from a test's setup and as "eSpeak NG's data for the voice's own language (en-us) is not ready
  # (FETCH)" from PiperSpeakTest's assertion (run 51905087535, API 36), so the rule names both. It deliberately
  # does NOT match a bare "(FETCH)": an app that fails to fetch its own data is a regression this must not explain
  # away, and the two sentences above are the ones the eSpeak data path writes.
  if printf '%s' "$failures" | grep -qE 'could not be set up \(FETCH|eSpeak NG.s data for .* is not ready \(FETCH\)'; then
    say "KNOWN FLAKY, NOT OURS: the eSpeak data fetch from raw.githubusercontent.com failed while the
  phone's network was up. The reload test's own HEAD probe reached the host in this job, the Piper voice
  body came from huggingface.co and arrived, and no app or workflow change touches this path. The next
  occurrence carries its own status in the message (FETCH:HTTP <code> for <url>) - if it says 429 or 5xx,
  this note is the whole story; if it says anything else, read it as a new failure."
    printf '%s\n' "$failures"
    # THE DEVICE'S OWN SIDE OF IT, WHICH THE JUNIT XML CANNOT CARRY. The app logs the fetch it attempted;
    # without this the next occurrence would again be inference from a one-word code.
    if command -v adb >/dev/null 2>&1; then
      echo "--- logcat: piper/espeak/easyvoice, last 40"
      adb logcat -d -v brief 2>/dev/null | grep -iE 'piper|espeak|easyvoice|AndroidRuntime' | tail -40 || true
    fi
    exit 0
  fi

  printf '%s\n' "$failures"
  exit 0
fi

# THE INVARIANTS GATE NAMES ITSELF (2026-12-26, run 51905231186). The compile job runs tools/check/invariants.sh
# through gradle-retry.sh; when it fails, the annotation read "Process completed with exit code 1" and
# "UNCLASSIFIED", so the one gate whose whole job is to say WHICH invariant broke delivered it nameless, and the
# broken invariant had to be reproduced by hand to be named. invariants.sh prints "  FAIL  #N <rule> -- <why>" per
# failure and ends with "SOMETHING IS BROKEN", so its own lines are the whole answer. An invariant that fires
# correctly is only half a gate: if the message does not reach the person reading the run, the invariant did its
# job and the pipeline undid it.
if grep -qE '^SOMETHING IS BROKEN$' "$LOG" || grep -qE '^  FAIL  #' "$LOG"; then
  say "REAL: A TREE INVARIANT FAILED (tools/check/invariants.sh). This is a defect in the tree, not the pipeline.
  The invariant that broke, and the reason it gives, are below. Do not retry it and do not relax the invariant."
  inv=$(grep -E '^  FAIL  #' "$LOG" | head -5)
  if [ -n "$inv" ]; then
    printf '%s\n' "$inv"
    echo "::error title=tree invariant failed::$(printf '%s' "$inv" | head -1 | sed -e 's/%/%25/g' -e 's/\r/%0D/g')"
  else
    echo "::error title=tree invariant failed::invariants.sh said SOMETHING IS BROKEN and printed no FAIL line; the last 20 lines are below."
    tail -20 "$LOG"
  fi
  exit 0
fi

# A TEST RUN BY INSTRUMENTATION DIRECTLY, NOT BY AGP (2026-12-26). The rule above is gated on AGP's "There were
# failing tests" and reads JUnit XML; the Piper emulator workflow runs PiperSpeakTest through an instrumentation
# action, so its failure is an "INSTRUMENTATION_STATUS: stack=..." line and no XML - which means the eSpeak FETCH
# rule could never fire there, however its wording was written. Run 51905087535 red API 36 that way and the
# annotation named the assertion but not the cause. So the instrumentation shape gets its own branch, and the
# eSpeak fetch is recognised in it by the same two sentences the app writes.
if withinst | grep -qE '^INSTRUMENTATION_STATUS: stack=|INSTRUMENTATION_STATUS: stack=|^FAILURES!!!:'; then
  inst=$(withinst | grep -m 3 -E 'INSTRUMENTATION_STATUS: stack=|AssertionError|^FAILURES!!!:' | cut -c1-400)
  if printf '%s' "$inst" | grep -qE 'eSpeak NG.s data for .* is not ready \(FETCH\)|could not be set up \(FETCH'; then
    say "KNOWN FLAKY, NOT OURS: the eSpeak NG language data fetch failed on the emulator. The app does not ship
  per-language data (owner, 2026-12-22: it is downloaded when a voice of that language is downloaded, PiperEngine
  ensureLanguage), so this path needs the network by design and a runner's fetch failure reds it. The message
  carries FETCH:HTTP <code> for <url> - if it says 429 or 5xx this note is the whole story; anything else is new."
  else
    say "A DEVICE TEST FAILED under instrumentation -- the assertion is below. Not a build failure: the APK built
  and installed, and the test ran and said no."
  fi
  printf '%s\n' "$inst"
  exit 0
fi

# THE INVARIANTS GATE NAMES ITSELF (2026-12-26, run 51905231186). The compile job runs tools/check/invariants.sh
# through gradle-retry.sh; when it fails, the annotation read "Process completed with exit code 1" and
# "UNCLASSIFIED", so the one gate whose whole job is to say WHICH invariant broke delivered it nameless, and the
# broken invariant had to be reproduced by hand to be named. invariants.sh prints "  FAIL  #N <rule> -- <why>" per
# failure and ends with "SOMETHING IS BROKEN", so its own lines are the whole answer. An invariant that fires
# correctly is only half a gate: if the message does not reach the person reading the run, the invariant did its
# job and the pipeline undid it.
if grep -qE '^SOMETHING IS BROKEN$' "$LOG" || grep -qE '^  FAIL  #' "$LOG"; then
  say "REAL: A TREE INVARIANT FAILED (tools/check/invariants.sh). This is a defect in the tree, not the pipeline.
  The invariant that broke, and the reason it gives, are below. Do not retry it and do not relax the invariant."
  inv=$(grep -E '^  FAIL  #' "$LOG" | head -5)
  if [ -n "$inv" ]; then
    printf '%s\n' "$inv"
    echo "::error title=tree invariant failed::$(printf '%s' "$inv" | head -1 | sed -e 's/%/%25/g' -e 's/\r/%0D/g')"
  else
    echo "::error title=tree invariant failed::invariants.sh said SOMETHING IS BROKEN and printed no FAIL line; the last 20 lines are below."
    tail -20 "$LOG"
  fi
  exit 0
fi

say "UNCLASSIFIED. tools/ci/why-failed.sh does not recognise this one; the last
  40 lines of the Gradle log are below. If it turns out to be a KIND that can
  happen again, add its signature here."
tail -40 "$LOG"
