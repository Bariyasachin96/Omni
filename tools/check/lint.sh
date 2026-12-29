#!/usr/bin/env bash
# Android lint over the app, with the REAL build -- the same rules CI's
# accessibility job runs (owner, 2026-10-08: "library ke rule ke hisab se").
#
# Lint is Android's own rule book plus the checks each AndroidX library ships
# inside its aar (Compose's NonObservableLocale, androidx.test's UseSdkSuppress,
# ...). app/build.gradle.kts sets warningsAsErrors and abortOnError, so a single
# warning fails here; the tree stands at "No issues found", and every exception
# is suppressed at its own line with the reason written beside it.
#
# Maven Central answers 429 under load. That is retried; anything else is not.
set -uo pipefail
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
CACHE="$ROOT/tools/.cache"
GRADLE="$ROOT/gradlew"
GV=$(sed -n 's|^distributionUrl=.*gradle-\([0-9.]*\)-bin\.zip$|\1|p' "$ROOT/gradle/wrapper/gradle-wrapper.properties")
DIST=$(ls -d "${GRADLE_USER_HOME:-$HOME/.gradle}"/wrapper/dists/gradle-"$GV"-bin/*/gradle-"$GV" 2>/dev/null | head -1)
export ANDROID_HOME="$CACHE/android-sdk"
# A SKIP IS NOT A PASS (2026-12-29), and lint is the widest check in the repository: a skip that exits 0 makes "this
# tree has no lint findings" and "lint never ran" the same green badge. The shape is minsdk-api.sh's, copied rather
# than invented: a skip is a ::warning:: so it is visible on the run page, and --require (or EV_REQUIRE_GRADLE=1) turns
# it into a failure for a job that installs the SDK and therefore has no excuse. A local box without the SDK can still
# run tools/check-all.sh and see a warning instead of a red.
REQUIRE=${EV_REQUIRE_GRADLE:-0}
for arg in "$@"; do
  case "$arg" in
    --require) REQUIRE=1 ;;
    *) echo "lint: unknown argument '$arg'" >&2; exit 2 ;;
  esac
done
if [ -z "$DIST" ] || [ ! -d "$ANDROID_HOME/platforms" ]; then
  if [ "$REQUIRE" = 1 ]; then
    echo "::error::lint could not run and was required to: Gradle $GV (the wrapper's) or the Android SDK is missing"
    echo "lint  FAILED -- it could not run: Gradle $GV (the wrapper's) or the Android SDK is missing, and --require"
    echo "  was given. A skip is not a pass: this check measured nothing about the tree. Run tools/bootstrap.sh, or"
    echo "  drop --require on a box that legitimately has no SDK."
    exit 1
  fi
  echo "::warning::lint SKIPPED, NOT A PASS -- Gradle $GV (the wrapper's) or the Android SDK is missing; run tools/bootstrap.sh"
  exit 0
fi

LOG=${TMPDIR:-/tmp}/ev-lint.log
REPORT="$ROOT/app/build/reports/lint-results-debug.txt"
# Easy Voice Sender (the :sender module, 2026-12-16) is linted the same way.
SENDER_REPORT="$ROOT/sender/build/reports/lint-results-debug.txt"
n=0
while :; do
  (cd "$ROOT" && "$GRADLE" --no-daemon :app:lintDebug :sender:lintDebug) > "$LOG" 2>&1
  rc=$?
  [ $rc -eq 0 ] && break
  if grep -q " 429 \|status code 429" "$LOG" && [ $n -lt 4 ]; then
    n=$((n + 1)); echo "   Maven Central rate limit (429), retry $n of 4"; sleep $((n * 20)); continue
  fi
  if [ -s "$REPORT" ] || [ -s "$SENDER_REPORT" ]; then cat "$REPORT" "$SENDER_REPORT" 2>/dev/null; else grep -E "What went wrong" -A8 "$LOG" | head -40; fi
  echo "lint  FAILED (full log: $LOG)"
  exit 1
done
# "No issues found." is the only clean answer; anything else is reported even
# if Gradle passed (a check someone downgraded to informational, say).
for r in "$REPORT" "$SENDER_REPORT"; do
  if ! grep -qx "No issues found." "$r" 2>/dev/null; then
    cat "$r" 2>/dev/null
    echo "lint  FAILED -- the report is not clean ($r)"
    exit 1
  fi
done
echo "lint  app/src and sender/src checked with Gradle $GV: No issues found."
