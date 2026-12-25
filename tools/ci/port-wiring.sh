#!/usr/bin/env bash
# THE EMULATOR SIDE OF .github/workflows/port-wiring.yml: install the two APKs, run
# PortWiringTest, and decide the job on TWO things rather than one (2026-12-25).
#
#   1. the instrumentation's own exit status, and
#   2. the device's logcat, which must carry the three "PORT <what> answered" lines
#      and must not carry a "PORT FALLBACK" line.
#
# Two checks because a test that did not run and a test that ran and saw nothing must
# not look the same: the first shows up as a non-zero status with no OK line, the
# second as a zero status whose logcat has no PORT line. The test asserts the same
# thing against EasyVoiceLogger's own file - the channel the owner reads - and this
# reads logcat, which is the second channel, so one of them failing is a real finding
# rather than a formatting difference.
#
# WHAT THIS GATE PROVES AND DOES NOT: the wiring, and nothing about how speech sounds.
# An emulator has no real engines and no speaker. It does not replace the owner's log
# as evidence of real speech on real hardware.
set -uo pipefail

api=${1:?usage: port-wiring.sh <api> <app.apk> <test.apk>}
app_apk=${2:?}
test_apk=${3:?}
runner=com.sachinbaria.easyvoice.test/androidx.test.runner.AndroidJUnitRunner

# THREE STATES, NOT TWO (2026-12-25). This file is the workflow's only way to tell what happened, and it used
# to carry two states: absent, or a number. But absent covers two different things - the emulator side never
# started (an earlier step failed), and the emulator side started and died (adb dropped, the action's timeout
# killed the script, the shell was killed). The second is a real red and the workflow reported it as "never
# ran, nothing was proven either way", which is this step's own failure mode pointed the other way. So the
# first thing written here is "started"; the last thing overwrites it with the status. Absent = never started,
# "started" = began and did not finish, a number = the verdict.
echo "started" > "exit-api$api.txt"

echo "device: $(adb get-state 2>&1), boot completed: $(adb shell getprop sys.boot_completed 2>&1 | tr -d '\r')"

# Play Protect's verification adds a minute to every install and can refuse a debug
# APK on newer images.
adb shell settings put global verifier_verify_adb_installs 0 >/dev/null 2>&1 || true

adb install -r -t "$app_apk" > install-app.txt 2>&1
app_status=$?
adb install -r -t "$test_apk" > install-test.txt 2>&1
test_status=$?
echo "install status: app $app_status, test $test_status"
if [ "$app_status" != 0 ] || [ "$test_status" != 0 ]; then
    echo "::error::an APK did not install on API $api (app $app_status, test $test_status)"
    cat install-app.txt install-test.txt
    echo "$app_status" > "exit-api$api.txt"
    exit 0
fi

adb logcat -c || true
adb shell am instrument -w -r -e class com.sachinbaria.easyvoice.PortWiringTest "$runner" \
    > "instrument-api$api.log" 2>&1
instrument_status=$?
adb logcat -d -v time > "logcat-api$api.txt" || true

# THE APP'S OWN LOG, PULLED (2026-12-25). logcat carries INFO lines only, so on its own it
# cannot say WHICH read produced a "PORT <what> answered" line - the per-call lines that say
# it, with the reading mode, are debug lines and go only to EasyVoiceLogger's file. The test
# copies that file to the app's external files dir; pulled here, printed below and uploaded
# with the rest, it attributes a PORT line to a read instead of leaving that to their order.
applog=/sdcard/Android/data/com.sachinbaria.easyvoice/files/port-wiring-log.txt
adb pull "$applog" "applog-api$api.txt" > "pull-api$api.txt" 2>&1 || true
if [ -s "applog-api$api.txt" ]; then
    echo "### the app's own log on API $api: every PORT line and every reading mode"
    echo '```'
    grep -E 'PORT | mode' "applog-api$api.txt" | head -40 || true
    echo '```'
else
    echo "the app's own log was not pulled ($(tr -d '\n' < "pull-api$api.txt")): the test found no log to copy, which means the service wrote none"
fi

# A SKIP THAT SAYS WHY (2026-12-25). The stop-ordering test assumes a device with a real engine, so on this
# emulator it is skipped rather than red. A green job must not read as proof of an ordering the device cannot
# create, so the reason is printed here instead of being left in the instrument log for someone to find.
if grep -qiE "AssumptionViolated|assumption" "instrument-api$api.log"; then
    echo "### a test was SKIPPED on this device, and this is its reason:"
    grep -iE "AssumptionViolated|assumption" "instrument-api$api.log" | head -3
    # AND IT GOES INTO THE ANNOTATION (2026-12-25). The block above is stdout, which nobody reads from the
    # API: the run at adf113e7 was green with ZERO annotations, so from the commit a skipped ordering test and
    # a proven one look identical - the absence-reads-as-a-pass shape this gate has already been fixed for
    # twice tonight. The reason goes where the run's own record carries it, so "the stop ordering was not
    # exercised here" is something a person can see without a token.
    echo "::notice::a PortWiringTest test was SKIPPED on API $api, so what it proves was NOT exercised on this device: $(grep -iE 'AssumptionViolated|assumption' "instrument-api$api.log" | head -1 | tr -s ' \t' ' ' | cut -c1-280)"
fi

echo "instrument status: $instrument_status"
echo "### PortWiringTest on API $api"
echo '```'
tail -40 "instrument-api$api.log"
echo '```'

# THE TWO CHECKS. A failure here is written as its own status so the workflow's last
# step can fail the job - the emulator action does not pass a script's status through.
status=$instrument_status

if ! grep -qE '^OK \([0-9]+ tests?\)' "instrument-api$api.log"; then
    # THE REASON, NOT ONLY THE FACT (2026-12-25). Run 51792263643 said "the instrumentation did not finish
    # green on API 34 (status 0)" and nothing else - status 0 because am instrument exits 0 whether the tests
    # passed, failed or never ran, so the status is not the reason and the reason was in the file. The last
    # lines of the instrument log are the failure text ("FAILURES!!!", the assertion, a crash), so they go
    # into the annotation. A red that names its own reason is the whole point of this gate.
    echo "::error::the instrumentation did not finish green on API $api (status $instrument_status). Its last lines:"
    tail -15 "instrument-api$api.log" 2>/dev/null | sed 's/^/::error::  /' || true
    status=1
fi

# THE NEGATIVE (2026-12-25, CI health's note): EV_NEG=1 swaps one entry-point name for
# one that can never appear, so the grep below has to fail on a REAL logcat and write a
# REAL ::error:: line. Without it this script's failure path is asserted rather than
# exercised, which is the one thing this repo does not accept of a harness. One
# emulator run, dispatch with ev_neg=true.
names=(processDirect detectWindowOrSpans nativeFoldAndDetect)
if [ "${EV_NEG:-}" = 1 ]; then
    echo "EV_NEG: requiring "PORT nosuchentrypoint answered", which no log can carry"
    names[2]=nosuchentrypoint
fi
# WHAT WAS FOUND, PRINTED (2026-12-25): the job log used to say only that a check
# passed or failed, so a reader could not see the evidence the gate acted on. These
# lines are that evidence.
# THE FALLBACK CHECK IS A REGRESSION GUARD NOW (2026-12-25): the app declares no native
# entry points, so no fallback line can be written and this count is always zero. It stays
# because a non-zero count is the one signal that a native path was put back.
for what in "${names[@]}"; do
    found=$(grep -c "PORT $what answered" "logcat-api$api.txt" 2>/dev/null || true)
    echo "found: \"PORT $what answered\" x${found:-0}"
done
echo "found: \"PORT FALLBACK\" x$(grep -c 'PORT FALLBACK' "logcat-api$api.txt" 2>/dev/null || true)"
missing=0
for what in "${names[@]}"; do
    if ! grep -q "PORT $what answered" "logcat-api$api.txt"; then
        missing=$((missing + 1))
        if [ "${EV_NEG:-}" = 1 ]; then
            # THE NEGATIVE'S RED IS THE PROOF, AND IT HAS TO SAY SO (2026-12-25). Without this clause the
            # annotation from a negative run reads exactly like a real failure, and annotations are read
            # without the log above them.
            echo "::error::THIS RUN IS THE NEGATIVE: the device log has no \"PORT $what answered\" line, which is what this run requires. This red is the proof that the check works, not a finding."
        else
            echo "::error::the device log has no \"PORT $what answered\" line: that entry point was not reached"
        fi
        status=1
    fi
done
# A NEGATIVE THAT MERELY WENT RED IS NOT PROOF (2026-12-25). Going red for an unrelated reason - the
# instrumentation failing, the emulator flaking - would be cited as "the negative works" while the check it
# was meant to exercise never ran. So a negative run must have finished its instrumentation green AND failed
# exactly one entry-point check: anything else is the negative not reaching the thing it tests, said plainly.
if [ "${EV_NEG:-}" = 1 ]; then
    if ! grep -qE '^OK \([0-9]+ tests?\)' "instrument-api$api.log"; then
        echo "::error::the negative did not reach the check it was meant to exercise: the instrumentation did not finish green on API $api, so a missing PORT line proves nothing about the grep"
        status=1
    elif [ "$missing" -ne 1 ]; then
        echo "::error::the negative did not reach the check it was meant to exercise: $missing entry-point checks failed, and exactly one (the swapped name) is what this run requires"
        status=1
    else
        echo "negative: instrumentation green, exactly one entry-point check failed as required - the check works"
    fi
fi
if grep -q 'PORT FALLBACK' "logcat-api$api.txt"; then
    echo "::error::the device log carries a PORT FALLBACK line: a native call answered instead of the port"
    grep 'PORT FALLBACK' "logcat-api$api.txt" | head -5
    status=1
fi

echo "$status" > "exit-api$api.txt"
echo "verdict: $( [ "$status" = 0 ] && echo green || echo RED )"
