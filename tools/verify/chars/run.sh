#!/usr/bin/env bash
# THE CHARACTER TABLE AGAINST THE UCD ITSELF: every character of every script the app ships.
#
#   tools/verify/chars/run.sh
#   EV_NEG=class tools/verify/chars/run.sh      # breaks one class in a copy of the table
#
# WHAT THE TWO SIDES ARE, in one sentence: our app/src/main/java/com/sachinbaria/
# easyvoice/CharactersData.kt, read through Characters.kt's own accessors by Dump.kt,
# against the Unicode Character Database 18.0.0 committed under tools/unicode/ucd --
# read directly by reference.py, which computes from it which characters the app's
# scripts write, which script owns each one and which scripts also use it.
#
# WHY THIS HARNESS EXISTS (2026-12-27). CharactersData is the table the whole
# identification claim rests on: 3,545 characters, one row each, saying what every
# character of every script the app has voices for IS. It was compiled into five
# other harnesses -- allscripts, autottslog, latency, oldnewreplay, portreplay --
# so that they could link, and not one of them looked inside it. The gate that was
# supposed to, tools/verify/chars, was written, cited by Characters.kt and by
# docs/PORT_KOTLIN.md, and never landed: no commit on this branch ever held it. A
# table nothing checks is a comment with commas in it.
#
# THE COLUMNS. Four are the UCD's own facts and are computed from it: the set of
# characters (completeness, per script, and nothing extra), the owning script
# against Scripts.txt, the shared mask against ScriptExtensions.txt, and every
# Unicode name. The fifth, the class, is a decision and is pinned in expected.txt,
# which gen_chars.py generates and a reviewer reads; a change to the ladder shows
# as a diff in a reviewed file rather than as a silent move under a green light.
#
# The freshness of the table against its generator is a different question and is
# tools/check-all.sh's: `gen_chars.py --check` regenerates the table and diffs it.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
APP="$ROOT/app/src/main/java/com/sachinbaria/easyvoice"
UCD=${EV_UCD:-$ROOT/tools/unicode/ucd}
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-chars${EV_NEG:+-$EV_NEG}
rm -rf "$WORK"; mkdir -p "$WORK/src"

# A HARNESS WITHOUT ITS REFERENCE FAILS, IT DOES NOT SKIP. Everything below is
# committed, so a missing piece means the tree is broken, not that the machine is
# short of a build product.
missing=""
for f in "$UCD/Scripts.txt" "$UCD/ScriptExtensions.txt" "$UCD/UnicodeData.txt" \
         "$UCD/PropertyValueAliases.txt" "$APP/Characters.kt" "$APP/CharactersData.kt" \
         "$HERE/Dump.kt" "$HERE/reference.py" "$HERE/expected.txt"; do
  [ -f "$f" ] || missing="$missing $f"
done
if [ -n "$missing" ]; then
  echo "FAIL: the reference or the code under test is not here:$missing" >&2
  echo "HARNESS VERDICT: FAIL chars reference=missing"
  exit 1
fi

jdk_ok() { [ -n "${1:-}" ] && [ -x "$1/bin/java" ] && "$1/bin/java" -version 2>&1 | grep -qE 'version "(1[7-9]|[2-9][0-9])'; }
JH=${JAVA_HOME:-}
if ! jdk_ok "$JH"; then
  JH=""
  for c in /workspace/jdk /workspace/jdk* "$ROOT/tools/.cache/jdk" /usr/lib/jvm/*; do jdk_ok "$c" && { JH=$c; break; }; done
fi
[ -n "$JH" ] || { echo "no JDK 17 or newer found: kotlinc refuses to run on an older one" >&2; exit 2; }
[ -x "$KOTLINC" ] || { echo "kotlinc not found at $KOTLINC (tools/bootstrap.sh --harness-tools)" >&2; exit 2; }
export JAVA_HOME="$JH"

# THE NEGATIVES BREAK ONE ANSWER IN A COPY OF THE APP'S OWN TABLE, so the negative is
# the same compile of the same sources with one value moved -- never a second
# implementation written to fail.
SRC="$APP"
if [ -n "${EV_NEG:-}" ]; then
  cp "$APP/Characters.kt" "$APP/CharactersData.kt" "$WORK/src/"
  SRC="$WORK/src"
  neg() {  # neg <file> <sed expression> -- and it must actually change the file
    local before after
    before=$(sha256sum "$SRC/$1" | cut -d' ' -f1)
    sed -i "$2" "$SRC/$1"
    after=$(sha256sum "$SRC/$1" | cut -d' ' -f1)
    [ "$before" != "$after" ] || { echo "EV_NEG=$EV_NEG: $1 did not change" >&2; exit 2; }
  }
  case "$EV_NEG" in
    class)  neg CharactersData.kt 's/val CLASSES: ByteArray by lazy { bytes("0,/val CLASSES: ByteArray by lazy { bytes("1,/' ;;
    owner)  neg CharactersData.kt 's/val OWN: ByteArray by lazy { bytes("-1,-1,/val OWN: ByteArray by lazy { bytes("0,-1,/' ;;
    shared) neg CharactersData.kt 's/val SHARED: IntArray by lazy { ints("4099,/val SHARED: IntArray by lazy { ints("4096,/' ;;
    rows)   neg CharactersData.kt 's/val CODE_POINTS: IntArray by lazy { ints("700,/val CODE_POINTS: IntArray by lazy { ints("701,/' ;;
    *) echo "unknown EV_NEG=$EV_NEG" >&2; exit 2 ;;
  esac
fi

echo "1/3  the Kotlin side: Dump.kt against the app's own table (kotlinc)"
"$KOTLINC" -Werror -nowarn -include-runtime -d "$WORK/chars.jar" \
    "$SRC/Characters.kt" "$SRC/CharactersData.kt" "$HERE/Dump.kt" > "$WORK/kotlinc.log" 2>&1 \
  || { cat "$WORK/kotlinc.log"; exit 1; }
grep -vE "^(warning:|Picked up)" "$WORK/kotlinc.log" || true
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

echo "2/3  every character, through the Kotlin"
"$JH/bin/java" -Dfile.encoding=UTF-8 -cp "$WORK/chars.jar" com.sachinbaria.easyvoice.DumpKt > "$WORK/dump.tsv"
CHARS=$(( $(grep -c . "$WORK/dump.tsv" || true) - 1 ))

echo "3/3  column by column, against reference.py's reading of the UCD"
set +e
REPORT=$(python3 "$HERE/reference.py" "$UCD" "$HERE/expected.txt" < "$WORK/dump.tsv")
RC=$?
set -e
printf '%s\n' "$REPORT"
CHECKS=$(printf '%s\n' "$REPORT" | grep -cE ' (IDENTICAL|[0-9]+ DIFFER)' || true)
DIFFER=$(printf '%s\n' "$REPORT" | grep -cE ' [0-9]+ DIFFER' || true)
UCDVER=$(head -1 "$UCD/Scripts.txt" | sed -e 's/^# *//' -e 's/^Scripts-//' -e 's/\.txt.*//')

if [ "$RC" = 0 ] && [ "$DIFFER" = 0 ] && [ "$CHECKS" = 6 ] && [ "$CHARS" = 3545 ]; then
  echo "HARNESS VERDICT: PASS chars ucd=$UCDVER characters=$CHARS checks=$CHECKS differ=0"
else
  [ "$DIFFER" = 0 ] && DIFFER=1
  echo "HARNESS VERDICT: FAIL chars ucd=$UCDVER characters=$CHARS checks=$CHECKS differ=$DIFFER"
  exit 1
fi
