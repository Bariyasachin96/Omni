#!/usr/bin/env bash
# THE RESTORED LOGGER'S OWN HARNESS (2026-12-25). The logger came back on the
# owner's instruction of 2026-12-25 (message 249167813); this file checks the
# logger as it is now, on the JVM, against what the app and the owner rely on.
#
# It does NOT compare against the logger of a past commit any more. The old
# harness did, byte for byte, and that comparison cannot hold: the file now
# starts with a two-line header (it is a log the owner reads himself) and it
# carries Copy, which the old one never had. What is asserted here instead is
# every behaviour those bytes stood for, by name:
#   - logging off writes no file and does not even build the message;
#   - every line is <time> [L] EasyVoice: <message>, and the header is at the
#     top of the current file AND of every rotated part;
#   - the file rotates at the cap into .1, .2, .3 and the current file keeps
#     the newest lines;
#   - Share joins the rotated parts and the current one, oldest first, byte for
#     byte;
#   - Copy returns the whole text, and over its cap the LAST part of it with a
#     first line that says so;
#   - clear() empties the log and removes the rotations and the share copy;
#   - shape() names a text's characters, words and script and never its words;
#   - two identical runs produce identical files.
#
#   run.sh
# Environment: KOTLINC, EV_LOG_CAP (the size cap, default 4096 so rotation
# happens within a run), EV_WORK.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
[ -x "$KOTLINC" ] || { echo "no kotlinc at $KOTLINC (set KOTLINC)"; exit 1; }
CAP=${EV_LOG_CAP:-4096}
# Android's android.icu.* IS ICU4J repackaged, so the logger's android.icu.text.SimpleDateFormat
# runs here as com.ibm.icu (2026-11-06).
ICU_V=79.1; ICU="$ROOT/tools/.cache/icu4j-$ICU_V.jar"
[ -s "$ICU" ] || curl -sSf -m 300 -o "$ICU" "https://repo1.maven.org/maven2/com/ibm/icu/icu4j/$ICU_V/icu4j-$ICU_V.jar" ||
  { echo "could not fetch ICU4J $ICU_V"; exit 1; }
. "$HERE/../libjar.sh"; OKIO=$(lib_okio)  # the logger counts bytes with Okio's utf8Size
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-logger
rm -rf "$WORK"; mkdir -p "$WORK/src"
sed -e "s/^package com.sachinbaria.easyvoice/package new/" \
    -e "s/MAX_LOG_BYTES = 2L \* 1024L \* 1024L/MAX_LOG_BYTES = ${CAP}L/" \
    -e "s/timestampFormat.format(System.currentTimeMillis())/timestampFormat.format(FakeClock.nowMillis())/" \
    -e "s/^import android.icu\./import com.ibm.icu./" \
    -e "1a import FakeClock" \
    "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceLogger.kt" > "$WORK/src/New.kt"
grep -q "MAX_LOG_BYTES = ${CAP}L" "$WORK/src/New.kt" || { echo "the size-cap substitution did not apply"; exit 1; }
grep -q "FakeClock.nowMillis" "$WORK/src/New.kt" || { echo "the clock substitution did not apply"; exit 1; }
cp "$HERE"/Driver.kt "$HERE"/Stubs.kt "$HERE"/Context.kt "$HERE"/Os.kt "$WORK/src/"
"$KOTLINC" -nowarn -cp "$ICU:$OKIO" "$WORK"/src/*.kt -include-runtime -d "$WORK/logger.jar" 2>&1 | grep -v '^warning' || true
[ -f "$WORK/logger.jar" ] || { echo "did not compile"; exit 1; }
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && { echo "compile only: built $WORK/logger.jar"; exit 0; }
java -cp "$WORK/logger.jar:$ICU:$OKIO" DriverKt "$WORK/out" "$WORK/sample"
# The sample the owner's log will look like, left beside the run for a person to read
# (never in the tree: it is output, not a fixture).
echo "sample written to $WORK/sample"
