#!/usr/bin/env bash
# THE JVM UNIT TESTS, AND THEIR NUMBERS (2026-12-22).
#
# app/src/test and sender/src/test are pure-logic tests that run on the desktop
# JVM: no device, no emulator, no network. This runs both modules' debug unit
# tests, prints the counts Gradle itself does not print (tests run, failed,
# errors, skipped, per module, read out of the JUnit XML each run leaves in
# build/test-results), and exits non-zero if any test failed.
#
# --continue is what makes BOTH modules report: without it a failure in :app
# stops :sender before it runs, and the log would say nothing about it.
#
# ZERO RESULTS IS A FAILURE, NOT A PASS (2026-12-22, learned on run 1124): the
# first version summed the XML files and printed "every test passed" when there
# were none at all, which is exactly what a test-source COMPILE error looks
# like. A run that produced no results now says so and fails.
#
# WHY THE ::error:: LINES: the job log is only readable inside GitHub's own
# viewer. An annotation is readable through the API by anything that can read
# the repository, so the reason a red run is red travels with the check run.
#
#   tools/ci/unit-tests.sh
#
# THE SAME BOUNDED RETRY THE DEVICE TESTS GET (2026-12-23). Run 1148's build job
# died on its FIRST Gradle invocation because the Kotlin Compose plugin could not
# be resolved for a moment -- not a test failure, and the step then reported
# "0 tests" and looked like one. gradle-retry.sh retries only that transient
# shape (and now recognises the plugin-resolution message), so a real compile
# error still fails on the first attempt and names its line, while one runner
# that could not reach Maven Central does not turn a branch red at random. The
# cache-disabled setting is untouched on purpose: this is a flake fix, not a
# build-behaviour change.
#
# AN HONEST VERDICT, IN A FILE (2026-12-23). Run 51388356065's build job reported "the unit tests FAILED ... code
# whose unit tests are red" while its own notices in the same job said "12 run, every test passed": the retry
# loop had spent the step's twenty minutes on a repository failure and the step timed out. This script now writes
# what actually happened to $RUNNER_TEMP/unit-tests-verdict -- passed, failed, or unfinished -- and the workflow
# step after it prints the sentence that matches. A red that accuses the code of a test failure it did not have
# is as bad as a green that measured nothing: the next real failure reads the same.
set -uo pipefail
LOG=${EV_UNIT_TEST_LOG:-unit-tests.log}
VERDICT_FILE="${RUNNER_TEMP:-/tmp}/unit-tests-verdict"
rm -f "$VERDICT_FILE"
verdict() { printf '%s\n' "$1" > "$VERDICT_FILE"; }
# 900 s, against the step's 20-minute timeout: the loop stops itself with five minutes left to print the counts
# and the verdict instead of being killed mid-retry with nothing written.
EV_GRADLE_LOG="$LOG" EV_GRADLE_DEADLINE="${EV_GRADLE_DEADLINE:-900}" \
  bash "$(cd "$(dirname "$0")" && pwd)/gradle-retry.sh" \
  :app:testDebugUnitTest :sender:testDebugUnitTest --continue --console=plain
gradle=$?

if [ "$gradle" -ne 0 ]; then
  echo "Gradle exited $gradle -- its own errors, as annotations:"
  grep -E '^(e: |w: .*error|FAILURE:|> Task .* FAILED|.*error: )' "$LOG" | head -8 |
    while IFS= read -r line; do echo "::error::gradle: $line"; done
fi

python3 - <<'PY' | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"
import glob, os, xml.etree.ElementTree as ET
bad = 0
total = 0
for module in ('app', 'sender'):
    files = glob.glob(os.path.join(module, 'build', 'test-results', 'testDebugUnitTest', '*.xml'))
    tests = failures = errors = skipped = 0
    for path in files:
        root = ET.parse(path).getroot()
        tests += int(root.get('tests', 0))
        failures += int(root.get('failures', 0))
        errors += int(root.get('errors', 0))
        skipped += int(root.get('skipped', 0))
    line = ('%-8s %4d tests, %d failed, %d errors, %d skipped (%d classes)'
            % (module + ':', tests, failures, errors, skipped, len(files)))
    print(line)
    # A NOTICE IS THE ONLY PLACE THE NUMBERS SURVIVE OUTSIDE THE LOG VIEWER
    # (2026-12-22): a step summary is not exposed by the API at all -- measured
    # on run 1137, whose check run came back with an empty output.summary -- but
    # a notice annotation is, through /check-runs/<id>/annotations. So the
    # counts go out both ways: printed for a human reading the log, and as a
    # notice for anything that can read the repository.
    print('::notice title=unit tests %s::%s' % (module, line))
    bad += failures + errors
    total += tests
if total == 0:
    print('unit tests: NO RESULTS -- Gradle produced no JUnit XML, so nothing ran; '
          'a test source probably did not compile')
    # 2, not 1: the caller has to tell "no results at all" from "results with a failure in them" when Gradle
    # itself did not finish. Both are red; they are not the same sentence.
    raise SystemExit(2)
line = ('unit tests: %d run, %d failed' % (total, bad) if bad
        else 'unit tests: %d run, every test passed' % total)
print(line)
print('::notice title=unit tests::' + line)
raise SystemExit(1 if bad else 0)
PY
tests=$?

# THE VERDICT, IN THE ORDER THAT MATTERS. 75 is gradle-retry's "could not resolve, gave up": nothing here says a
# test failed, and the counts above are from the attempt that did run.
if [ "$gradle" -eq 75 ]; then
  if [ "$tests" -eq 1 ]; then verdict failed; exit 1; fi
  echo "::warning::the unit tests did not finish: Gradle could not resolve its dependencies and the retry gave up. No test failure was reported."
  verdict unfinished
  exit 1
fi
if [ "$tests" -ne 0 ]; then verdict failed; exit 1; fi
if [ "$gradle" -ne 0 ]; then verdict failed; exit 1; fi
verdict passed
exit 0
