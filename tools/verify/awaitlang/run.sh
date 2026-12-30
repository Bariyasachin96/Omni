#!/usr/bin/env bash
# THE ONE RE-FETCH AND ONE RETRY, MEASURED (2026-12-25). PiperEngine.awaitLanguage decides whether a failed language
# install is tried again: SOURCES_GONE re-fetches once and compiles once more, a second SOURCES_GONE comes back as it
# is, and nothing is tried a third time. espeakunpack lifts the two halves but not this function, because it is a
# suspend function that posts to eSpeak's own Handler - so the rule was measured by nothing until this harness.
#
#   run.sh              six cases, ALL PASS
#   EV_NEG=noretry      the retry removed; the two SOURCES_GONE cases must then fail
#   EV_NEG=cancelreason the first fetch's cancel turned into a reason; its case must fail
#   EV_NEG=cancelagain  the re-fetch's cancel turned into a reason; its case must fail
#   EV_COMPILE_ONLY=1 build the harness and stop, for the compile gate
set -uo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
[ -x "$KOTLINC" ] || { echo "awaitlang: kotlinc missing (tools/bootstrap.sh fetches it into tools/.cache)"; exit 1; }
COR=$(sed -n 's/^coroutines *= *"\([^"]*\)".*/\1/p' "$ROOT/gradle/libs.versions.toml")
JARS=$ROOT/tools/.cache/awaitlang; mkdir -p "$JARS"
J="$JARS/kotlinx-coroutines-core-jvm-$COR.jar"
[ -s "$J" ] || curl -sfL --retry 3 --retry-delay 2 --retry-connrefused --connect-timeout 20 \
  -o "$J" "https://repo1.maven.org/maven2/org/jetbrains/kotlinx/kotlinx-coroutines-core-jvm/$COR/kotlinx-coroutines-core-jvm-$COR.jar" \
  || { echo "awaitlang: could not fetch coroutines $COR"; exit 2; }
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-awaitlang
rm -rf "$WORK"; mkdir -p "$WORK"
SVC=$ROOT/app/src/main/java/com/sachinbaria/easyvoice/PiperEngine.kt
python3 "$HERE/gen.py" "$SVC" "$HERE/Driver.kt" "$WORK/Check.kt" "${EV_NEG:-}" || exit 1
"$KOTLINC" -nowarn -jvm-target 17 -cp "$J" "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v '^warning' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# A LIFT THAT NAMES SOMETHING NOTHING PROVIDES IS A RED HERE, NOT AT RUN TIME (2026-12-30). liftcheck.py reads the
# generated file and names a call that is a function in the app's own source but neither declared nor lifted - the shape
# that broke restore, persist and audiofocus on 2026-12-30 (an app change inside a lifted function, or a deleted object a
# lift still named). A report here is a failure; an empty answer is the pass. Proved on this harness both ways: silent on
# the lift as it stands, and it names the probe when one is planted (0162's message carries both runs).
set +e
LC=$(python3 "$ROOT/tools/ci/liftcheck.py" --app "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/PiperEngine.kt" --declares "$HERE/Driver.kt" "$WORK/Check.kt")
lcrc=$?
set -e
if [ "$lcrc" -ne 0 ] || [ -n "$LC" ]; then echo "$LC"; echo "awaitlang: liftcheck - the lift names something nothing provides (see above)"; exit 1; fi

# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0
java -cp "$WORK/check.jar:$J" CheckKt 2>&1 | grep -v JAVA_TOOL
