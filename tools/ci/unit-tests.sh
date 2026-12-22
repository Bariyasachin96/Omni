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
#   tools/ci/unit-tests.sh
set -uo pipefail
LOG=${EV_UNIT_TEST_LOG:-unit-tests.log}
./gradlew :app:testDebugUnitTest :sender:testDebugUnitTest --continue --console=plain 2>&1 | tee "$LOG"
gradle=${PIPESTATUS[0]}

python3 - <<'PY' | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"
import glob, os, xml.etree.ElementTree as ET
bad = 0
for module in ('app', 'sender'):
    files = glob.glob(os.path.join(module, 'build', 'test-results', 'testDebugUnitTest', '*.xml'))
    tests = failures = errors = skipped = 0
    for path in files:
        root = ET.parse(path).getroot()
        tests += int(root.get('tests', 0))
        failures += int(root.get('failures', 0))
        errors += int(root.get('errors', 0))
        skipped += int(root.get('skipped', 0))
    print('%-8s %4d tests, %d failed, %d errors, %d skipped (%d classes)'
          % (module + ':', tests, failures, errors, skipped, len(files)))
    bad += failures + errors
print('unit tests: %d failed across both modules' % bad if bad else 'unit tests: every test passed')
raise SystemExit(1 if bad else 0)
PY
tests=$?

[ "$gradle" -eq 0 ] && [ "$tests" -eq 0 ]
