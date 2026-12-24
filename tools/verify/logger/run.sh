#!/usr/bin/env bash
# The new EasyVoiceLogger against the one in commit <ref>: the same random
# lines (Hindi, Gujarati, emoji, lone surrogates, 250-char lines), clear() and
# logging switched off/on, a tiny size cap so rotation fires again and again,
# a fake clock so timestamps match. Every log file must be byte-identical.
#   run.sh [ref]     ref defaults to 99393a3 (java.text); use HEAD for java.time
# It runs twice: with the tiny cap (rotation) and with no rotation, so the two
# runs that start just before a DST change compare every line across it.
set -euo pipefail
REF=${1:-99393a3}
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-logger
# ICU4J (2026-11-06): Android's android.icu.* IS ICU4J repackaged, so the
# logger's android.icu.text.SimpleDateFormat runs here as com.ibm.icu.
ICU_V=79.1; ICU="$ROOT/tools/.cache/icu4j-$ICU_V.jar"
[ -s "$ICU" ] || curl -sSf -m 300 -o "$ICU" "https://repo1.maven.org/maven2/com/ibm/icu/icu4j/$ICU_V/icu4j-$ICU_V.jar" ||
  { echo "could not fetch ICU4J $ICU_V"; exit 1; }
. "$HERE/../libjar.sh"; OKIO=$(lib_okio)  # the logger counts bytes with Okio's utf8Size
fail=0
check() {  # $1 = log size cap in bytes
  local CAP=$1 W="$WORK/cap$1"
  rm -rf "$W"; mkdir -p "$W/src"
  prep() {  # source on stdin, $1 = package
    sed -e "s/^package com.sachinbaria.easyvoice/package $1/" \
        -e "s/MAX_LOG_BYTES = 2L \* 1024L \* 1024L/MAX_LOG_BYTES = ${CAP}L/" \
        -e "s/timestampFormat.format(Date())/timestampFormat.format(FakeClock.now())/" \
        -e "s/timestampFormat.format(LocalDateTime.now())/timestampFormat.format(FakeClock.nowLocal())/" \
        -e "s/timestampFormat.format(System.currentTimeMillis())/timestampFormat.format(FakeClock.nowMillis())/" \
        -e "s/^import android.icu\./import com.ibm.icu./" \
        -e "1a import FakeClock"
  }
  git -C "$ROOT" show "$REF:app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceLogger.kt" | prep old > "$W/src/Old.kt"
  prep < "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceLogger.kt" new > "$W/src/New.kt"
  grep -q "FakeClock.now" "$W/src/Old.kt" && grep -q "FakeClock.now" "$W/src/New.kt" || { echo "clock substitution did not apply"; exit 1; }
  grep -q "MAX_LOG_BYTES = ${CAP}L" "$W/src/Old.kt" && grep -q "MAX_LOG_BYTES = ${CAP}L" "$W/src/New.kt" || { echo "cap substitution did not apply"; exit 1; }
  # EV_NEG (2026-11-21): onlycurrent -- Share sends the current file alone;
  # keeprotated -- Clear logs leaves the rotated files. Each must DIFFER.
  case "${EV_NEG:-}" in
    onlycurrent) sed -i 's/        if (parts.size == 1 \&\& current) return file/        if (current) return file/' "$W/src/New.kt"
                 grep -q "        if (current) return file" "$W/src/New.kt" || { echo "negative did not apply"; exit 1; } ;;
    keeprotated) sed -i 's/            for (idx in 1..3) try { File(parent, "easy_voice.log.$idx").delete() } catch (_: Throwable) {}//' "$W/src/New.kt"
                 grep -q 'File(parent, "easy_voice.log.$idx").delete()' "$W/src/New.kt" && { echo "negative did not apply"; exit 1; } ;;
    "") ;;
    *) echo "unknown EV_NEG"; exit 1 ;;
  esac
  cp "$HERE"/Driver.kt "$HERE"/Stubs.kt "$HERE"/Context.kt "$HERE"/Os.kt "$W/src/"
  # A ref from 2026-10-01 on has debug(tag) { msg }, like the new logger.
  if grep -q "inline fun debug(" "$W/src/Old.kt"; then
    sed -i 's/old.EasyVoiceLogger.debug("EasyVoice", msg)/old.EasyVoiceLogger.debug("EasyVoice") { msg }/' "$W/src/Driver.kt"
  fi
  "$KOTLINC" "$ROOT/tools/verify/lib/trace-stub.kt" -nowarn -cp "$ICU:$OKIO" "$W"/src/*.kt -include-runtime -d "$W/logger.jar" 2>&1 | grep -v '^warning' || true
  [ -f "$W/logger.jar" ] || { echo "did not compile"; exit 1; }
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

  # Several zones, and two starts just before a DST change (US spring forward
  # 2024-03-10 07:00Z, UK fall back 2024-10-27 01:00Z): a run covers ~28 s.
  local case tz base seed
  for case in "UTC:" "Asia/Kolkata:" "America/New_York:" "Europe/London:" \
              "America/New_York:1710053990000" "Europe/London:1729990790000"; do
    tz=${case%%:*}; base=${case#*:}
    for seed in 1 2 3 4 5; do
      EV_CLOCK_BASE=$base java -Duser.timezone="$tz" -Dfile.encoding=UTF-8 -cp "$W/logger.jar:$ICU:$OKIO" DriverKt \
        "$W/run" 4000 "$seed" 2>&1 | grep -v JAVA_TOOL | sed "s|^|cap $CAP $tz ${base:-default} |" || fail=1
    done
  done
}
check "${EV_LOG_CAP:-1500}"
[ -n "${EV_LOG_CAP:-}" ] || check 100000000
exit $fail
