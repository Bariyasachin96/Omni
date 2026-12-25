#!/usr/bin/env bash
# Run Gradle, and retry ONLY a transient repository failure.
#
#   tools/ci/gradle-retry.sh assembleRelease -PevAbiSplit   # needs EV_BUILD_NUMBER
#   tools/ci/gradle-retry.sh connectedDebugAndroidTest
#
# WHY IT IS A FILE AND NOT INLINE YAML, which is the whole reason this exists in
# this shape. The first version put the function straight into build.yml. It
# worked in the build job and broke the accessibility job with
#
#     /usr/bin/sh -c set -o pipefail
#     /usr/bin/sh: 1: set: Illegal option -o pipefail
#
# because reactivecircus/android-emulator-runner runs its `script:` input with
# /usr/bin/sh -- dash, not bash -- and one line at a time. `set -o pipefail` is
# not POSIX, and a multi-line shell FUNCTION cannot survive being executed line
# by line either. A file with its own shebang sidesteps both: whatever shell the
# caller uses, this runs under bash, and the caller's line is self-contained.
#
# The lesson, recorded because it is the same one this project keeps relearning:
# the logic was tested locally against a stubbed gradle and all three cases
# passed. What was NOT tested was the ENVIRONMENT it would run in. A local test
# proves the algorithm, not the shell.
#
# WHY RETRY AT ALL. Build 866's accessibility job died on
#   Could not find org.ow2.asm:asm-commons:9.9      ... and four more
# -- AGP's OWN transitive dependencies, none of it real: all five answer 200
# from Maven Central, build 864 ran the identical AGP and Gradle green, and the
# SAME RUN's build job resolved the same classpath and published the APK. One
# runner could not reach the repositories for a moment. `cache-disabled: true`
# means every run re-downloads the whole buildscript classpath, so this workflow
# is maximally exposed, and it already retries the NDK install five times and
# the CLD2 clone three times for the same reason. Gradle was the one step with
# no retry at all.
#
# IT RETRIES ONLY A TRANSIENT FAILURE. A real compile error exits on the FIRST
# attempt, so a genuine break still fails fast and names its line rather than
# costing three times the wall clock and printing the same error three times.
set -u
set -o pipefail

# THE PLUGIN SHAPE IS THE ONE THAT BIT THE UNIT TESTS (2026-12-23). Two jobs on
# two branches, 40 minutes apart (run 1140's accessibility attempt 1 and run
# 1148's build), died on the FIRST Gradle invocation with
#
#   Plugin [id: 'org.jetbrains.kotlin.plugin.compose', version: '2.5.0', apply: false]
#   was not found in any of the following sources: ... Plugin Repositories (could
#   not resolve plugin artifact '...:2.5.0'). Searched in: Google, MavenRepo,
#   Gradle Central Plugin Repository
#
# -- the plugin resolves fine on the next attempt and on every other branch, and
# its lowercase "could not resolve plugin artifact" did not match the pattern
# below, so it was treated as a real failure. It is the same class of failure as
# build 866's: one runner could not reach the repositories for a moment, and
# `cache-disabled: true` means every job resolves the buildscript classpath over
# the network. -i because Gradle writes both "Could not" and "could not".
# A THROTTLED MIRROR IS TRANSIENT AND NEEDS LONGER THAN 20 SECONDS (2026-12-23). Build 1179 spent three
# attempts in under a minute on "Received status code 429 from server: Too Many Requests" from Maven
# Central for org.robolectric:nativeruntime-dist-compat, and a 429 answers to being asked again LATER, not
# sooner. It is matched here so it is retried, and the backoff below is minutes rather than seconds when
# the log says 429.
TRANSIENT='Could not (find|resolve|GET|HEAD|download)|could not resolve plugin artifact|was not found in any of the following sources|Connection reset|Read timed out|connect timed out|Premature end of Content-Length|502 Bad Gateway|503 Service|504 Gateway|status code 429|Too Many Requests'
LOG=${EV_GRADLE_LOG:-/tmp/ev-gradle.log}
# The project's own Gradle Wrapper (gradle/wrapper): the version and its
# checksum are pinned there, and setup-gradle validates the wrapper jar.
GRADLE=${EV_GRADLE:-$(cd "$(dirname "$0")/../.." && pwd)/gradlew}
# THE MESSAGES NAME THE COMMAND, NOT GRADLE (2026-12-23). The same wrapper runs the
# tree's own gates in the build job (build.yml, right after the checkout), and a
# gate that fails must not be reported as "Gradle failed" -- the log is the only
# thing anyone reads afterwards.
CMD=$(basename "$GRADLE")

# AN OVERALL DEADLINE, SO THE STEP IS NOT KILLED MID-RETRY (2026-12-23). Run 51388356065's build job: the unit
# tests ran and every one of them passed, then this loop spent its four attempts on the 429 and the step hit its
# own 20-minute timeout while still retrying. A step killed by its timeout leaves no verdict behind, so the step
# after it could only say "the unit tests FAILED" -- about a run whose own notices said they passed. A caller
# whose step has a timeout passes a smaller number of seconds here; the loop then stops itself, says where it
# stopped, and exits 75 (EX_TEMPFAIL) so the caller can tell "could not resolve" from "a test failed".
DEADLINE=${EV_GRADLE_DEADLINE:-0}
START=$SECONDS
# $1 = seconds. False when waiting that long would pass the deadline.
wait_before_retry() {
  local w=$1
  if [ "$DEADLINE" -gt 0 ] && [ $((SECONDS - START + w)) -ge "$DEADLINE" ]; then
    echo "::warning::$CMD has retried for $((SECONDS - START)) s and the next attempt would pass its ${DEADLINE} s deadline; stopping here rather than being killed mid-run by the step's own timeout."
    return 1
  fi
  sleep "$w"
}

# FOUR ATTEMPTS, AND THE WAITS ARE MINUTES (2026-12-23). Three runs in forty minutes died on this same
# transient fetch, each after TWELVE MINUTES of work: f53db3c in 51369566558, d0384240 in 51370279013,
# 0326de4 in 51375101162 -- with 20 s and 40 s between the attempts, which is not enough patience to ride
# out a repository outage measured in minutes. So: 60 s, 120 s, 180 s, and a fourth attempt. THE COST THIS
# BUYS BACK, in the numbers that made the change: three dead runs = 36 minutes of machine time and three
# lost answers in forty; the added patience at worst is six minutes, on a run that was going to fail
# anyway. DO NOT SHORTEN THESE BACK FOR TIDINESS. A real failure still exits on its FIRST attempt, and that
# test is what keeps the longer waits cheap.
ATTEMPTS=4
n=0
while : ; do
  n=$((n + 1))
  if "$GRADLE" "$@" 2>&1 | tee "$LOG"; then exit 0; fi
  if grep -qEi "$TRANSIENT" "$LOG"; then
    echo "::warning::$CMD hit a transient repository failure (attempt $n of $ATTEMPTS); retrying"
    # THE LAST ATTEMPT DOES NOT SLEEP, AND THE COUNT IS THE ONE THAT RAN (2026-12-23): the first cut of this
    # loop incremented after the attempt and tested `n >= ATTEMPTS - 1`, so it ran three attempts and then
    # said "after 4 attempts". A message that names a count the code did not reach is the same defect as a
    # check that passes without looking.
    [ "$n" -ge "$ATTEMPTS" ] && break
    if grep -qE 'status code 429|Too Many Requests' "$LOG"; then
      # A rate limit is not a hiccup: give the mirror longer still.
      wait_before_retry $((n * 180)) || exit 75
    else
      wait_before_retry $((n * 60)) || exit 75
    fi
  else
    echo "::error::$CMD failed for a real reason -- not retrying."
    exit 1
  fi
done
# 75 = EX_TEMPFAIL: the attempts that RAN (not ATTEMPTS, if the deadline stopped the loop early) all failed on
# something transient. A caller that can say more than "Gradle failed" reads this code; a caller that only tests
# for non-zero sees a failure, which is right -- a run that could not resolve its dependencies did not pass.
# THE VERDICT GOES INTO THE LOG AS WELL AS THE STEP'S OUTPUT (2026-12-25). why-failed.sh has a rule for
# exactly this line - "still failing after N attempt(s) on a transient repository failure" - and could not
# fire, because the line was echoed to the step's stdout and the log it reads is this file. On run 51787611157
# the annotation therefore said "UNCLASSIFIED. tools/ci/why-failed.sh does not recognise this one" about a
# failure this script had already classified and named. A verdict that the classifier cannot see is the same
# defect as a harness whose verdict line nobody quotes.
printf '%s\n' "::error::$CMD still failing after $n attempt(s) on a transient repository failure; the last log is above." | tee -a "$LOG"
exit 75
