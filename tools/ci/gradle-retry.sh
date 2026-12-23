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

n=0
until [ "$n" -ge 3 ]; do
  if "$GRADLE" "$@" 2>&1 | tee "$LOG"; then exit 0; fi
  if grep -qEi "$TRANSIENT" "$LOG"; then
    n=$((n + 1))
    echo "::warning::$CMD hit a transient repository failure (attempt $n of 3); retrying"
    if grep -qE 'status code 429|Too Many Requests' "$LOG"; then
      # A rate limit is not a hiccup: give the mirror minutes, not seconds.
      [ "$n" -lt 3 ] && sleep $((n * 90))
    else
      [ "$n" -lt 3 ] && sleep $((n * 20))
    fi
  else
    echo "::error::$CMD failed for a real reason -- not retrying."
    exit 1
  fi
done
echo "::error::$CMD still failing after 3 attempts; the last log is above."
exit 1
