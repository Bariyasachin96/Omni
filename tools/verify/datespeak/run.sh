#!/usr/bin/env bash
# WHAT A WRITTEN DATE IS SPOKEN AS, before and after the calendar API under it changes.
#
#   tools/verify/datespeak/run.sh [cases.tsv]
#
# THE QUESTION THIS ANSWERS. The date rewriting in PiperText is the one part of the java.time swap a listener can hear:
# a written date becomes the words eSpeak NG reads. So the swap is only acceptable if the WORDS do not move, and the way
# to know that is a table of input/output pairs over the locales where month names and default calendars differ - not an
# argument that the two APIs are "the same".
#
# THE SUBJECT IS THE APP'S OWN FILE. run.sh copies app/src/main/java/com/sachinbaria/easyvoice/PiperText.kt, rewrites
# its android.icu imports to ICU4J's package (the jar below, the same stand-in tools/verify/langnames uses), compiles it
# and runs it. Nothing is copied by hand, so a change in the app is a change this runs.
#
# THE EXPECTATIONS ARE THE ICU IMPLEMENTATION'S OWN OUTPUT, captured on 2026-12-29 before the swap and held in
# cases.tsv. A case that differs after the swap is a FINDING: the words changed, and that comes back to the owner
# rather than being re-captured here. `capture` reprints the table for review; it is not the fix for a red.
#
#   EV_NEG=swap  reads the month's number where the day's is written, so the table must fail on the date cases. The
#                anchor is asserted, so a rename in the app stops the run with a message instead of controlling nothing.
#   EV_COMPILE_ONLY=1  build and stop (tools/ci/harness-compile.sh asks only whether the subject compiles).
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
APP="$ROOT/app/src/main/java/com/sachinbaria/easyvoice"
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-datespeak${EV_NEG:+-$EV_NEG}
CASES=${1:-$HERE/cases.tsv}
MODE=${2:-}

cannot_measure() {
  echo "datespeak: $1"
  echo "HARNESS VERDICT: FAIL datespeak cases=0 checks=0 fails=1"
  exit 1
}

rm -rf "$WORK"; mkdir -p "$WORK"
[ -x "$KOTLINC" ] || cannot_measure "kotlinc is not at $KOTLINC (tools/bootstrap.sh --harness-tools puts it there). Nothing was measured."
command -v java > /dev/null || cannot_measure "no java on PATH: the subject could not run, so nothing was measured"
[ -f "$APP/PiperText.kt" ] || cannot_measure "PiperText.kt is not where this harness lifts it from ($APP/PiperText.kt)"

echo "1/3  the calendar data: ICU4J, the stand-in for android.icu"
# shellcheck source=tools/verify/libjar.sh
. "$HERE/../libjar.sh"
ICU=$(lib_icu) || cannot_measure "ICU4J could not be fetched or did not match its published checksum (tools/verify/libjar.sh)"
echo "     $ICU"

echo "2/3  the subject: PiperText, lifted from the tree"
# THE LIFT IS THE WHOLE FILE, which is possible because PiperText has no Android dependency beyond android.icu: the
# three imports that name it are rewritten and the rest compiles on a JVM. A hand-picked set of declarations would go
# stale silently the day the app splits the file; the file is what the app runs.
sed 's/android\.icu\./com.ibm.icu./g' "$APP/PiperText.kt" > "$WORK/PiperText.kt"
grep -q "com.ibm.icu.text.DateFormatSymbols\|com.ibm.icu.text.NumberFormat" "$WORK/PiperText.kt" \
  || cannot_measure "the lifted file imports nothing from android.icu, so the rewrite above matched nothing and this harness is not running the app's code"
cp "$HERE/Driver.kt" "$WORK/Driver.kt"

case "${EV_NEG:-}" in
  swap)
    python3 - "$WORK/PiperText.kt" <<'PYNEG' || exit 2
import sys
path = sys.argv[1]
s = open(path, encoding="utf-8").read()
anchor = "val day = match.groupValues[1].toIntOrNull() ?: continue"
if anchor not in s:
    sys.exit("EV_NEG=swap: the day-first branch of rewriteDates is not written that way any more, so this negative controls nothing")
open(path, "w", encoding="utf-8").write(s.replace(anchor, "val day = match.groupValues[3].toIntOrNull() ?: continue", 1))
PYNEG
    ;;
  "") ;;
  *) echo "unknown EV_NEG=$EV_NEG"; exit 2 ;;
esac

"$KOTLINC" -nowarn ${EV_KOTLINC_FLAGS:-} -cp "$ICU" -include-runtime -d "$WORK/datespeak.jar" "$WORK/PiperText.kt" "$WORK/Driver.kt" > "$WORK/kotlinc.log" 2>&1 || {
  cat "$WORK/kotlinc.log"; cannot_measure "the subject did not compile: this is the lift or the app, not the table"; }
grep -vE "^(warning:|Picked up)" "$WORK/kotlinc.log" || true
[ -f "$WORK/datespeak.jar" ] || cannot_measure "kotlinc produced no jar"

[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

echo "3/3  every case, through the app's own prepare()"
# THE NEGATIVE'S OWN CHECK: the run that was supposed to be broken must be broken. Without this a green under EV_NEG
# would read as "the negative is not needed", when it means the mutation did not land.
set +e
java -Dfile.encoding=UTF-8 -cp "$WORK/datespeak.jar:$ICU" DriverKt "$CASES" ${MODE} | tee "$WORK/out.txt"
RC=${PIPESTATUS[0]}
set -e
case "${EV_NEG:-}" in
  swap)
    if [ "$RC" -eq 0 ]; then
      echo "datespeak: EV_NEG=swap produced a PASS, so the mutation did not reach the subject"
      echo "HARNESS VERDICT: FAIL datespeak cases=0 checks=0 fails=1"
      exit 1
    fi
    echo "     EV_NEG=swap: the table failed, which is what the mutation is for"
    exit 0
    ;;
esac
exit "$RC"
