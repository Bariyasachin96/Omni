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
set -uo pipefail
LOG=${EV_UNIT_TEST_LOG:-unit-tests.log}
EV_GRADLE_LOG="$LOG" bash "$(cd "$(dirname "$0")" && pwd)/gradle-retry.sh" \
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
    raise SystemExit(1)
line = ('unit tests: %d run, %d failed' % (total, bad) if bad
        else 'unit tests: %d run, every test passed' % total)
print(line)
print('::notice title=unit tests::' + line)
raise SystemExit(1 if bad else 0)
PY
tests=$?

[ "$gradle" -eq 0 ] && [ "$tests" -eq 0 ]
