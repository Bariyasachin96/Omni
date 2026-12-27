#!/usr/bin/env bash
# THE WORD ITERATOR'S LOCALE, MEASURED (2026-12-27). PiperText.expandAbbreviations used to ask for
# BreakIterator.getWordInstance() with no argument - the PHONE's locale - and now asks for the voice's. The change is
# only defensible if it is inert for the locales the app ships and does something for the scripts where ICU breaks words
# with a dictionary, so this measures both halves instead of asserting them.
#   run.sh [cases.tsv]
#   EV_NEG=line puts ICU's LINE iterator on the localised side, so the comparison sees a different segmentation and the
#   run must FAIL - the control that proves this check is not vacuous.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-icuwords${EV_NEG:+-$EV_NEG}
JAR=$ROOT/tools/.cache/icu4j.jar
if [ ! -s "$JAR" ]; then
  curl -sfL --retry 3 --retry-delay 2 --retry-connrefused --connect-timeout 20 -m 300 -o "$JAR" \
    https://repo1.maven.org/maven2/com/ibm/icu/icu4j/79.1/icu4j-79.1.jar \
    || { rm -f "$JAR"; echo "could not fetch ICU4J"; exit 1; }
fi
rm -rf "$WORK"; mkdir -p "$WORK"
cp "$HERE/Driver.kt" "$WORK/Driver.kt"
cp "$HERE/Driver.kt" "$WORK/Driver.orig"
case "${EV_NEG:-}" in
  line) sed -i 's/val line = System.getenv("EV_NEG") == "line"/val line = true/' "$WORK/Driver.kt" ;;
  "") ;;
  *) echo "unknown EV_NEG"; exit 1 ;;
esac
if [ -n "${EV_NEG:-}" ] && cmp -s "$WORK/Driver.kt" "$WORK/Driver.orig"; then echo "EV_NEG=$EV_NEG changed nothing"; exit 1; fi
"$KOTLINC" -nowarn -cp "$JAR" "$WORK/Driver.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v -e '^warning' -e '^Picked up' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh). Without this the compile gate RAN this
# harness - "no EV_COMPILE_ONLY guard, so the gate would RUN it" (harness compile, 2026-12-27) - which makes the gate
# that is supposed to build everything and run nothing into one that runs whatever forgot the line.
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0
java -cp "$WORK/check.jar:$JAR" DriverKt "${1:-$HERE/cases.tsv}" 2>&1 | grep -v -e JAVA_TOOL -e '^Picked up'
