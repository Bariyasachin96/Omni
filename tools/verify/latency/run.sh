#!/usr/bin/env bash
# How long the app spends BEFORE the first word can be spoken -- ON THE KOTLIN PATH.
#
#   tools/verify/latency/run.sh                  time the port, against the recorded core
#   EV_NEG=ref tools/verify/latency/run.sh       one expected value altered: must FAIL by name
#   EV_NEG=port tools/verify/latency/run.sh      one answer altered in the port: must FAIL by name
#   EV_COMPILE_ONLY=1 tools/verify/latency/run.sh   build, then stop (tools/ci/harness-compile.sh)
#
# WHY IT EXISTS. The owner reported two things a device log could not answer: language
# switching that feels slow with Gujarati/Hindi/Marathi in one message, and a long wait
# before a 25-to-30 paragraph text starts. Every log sent so far tops out at a
# 404-character utterance, where start-to-first-speak is 8-12 ms, so the big-text case
# was speculation until this measured it.
#
# WHAT IT MEASURES NOW, AND WHAT IT MEASURED BEFORE (2026-12-26). Until today this
# linked the REAL tts_engine_core.cpp with CLD2 and a JVM and timed the C++: that was
# the VEHICLE. The detector is Kotlin now, so the subject is the Kotlin, and the two
# sides are nameable in one sentence:
#
#     our PortDirect.records + PortDirect.foldAndSpans (the app's own seam, in
#     app/src/main/java/com/sachinbaria/easyvoice/PortDirect.kt) against the C++ core's
#     recorded answers, pinned at tools/verify/latency/reference/latency.record.gz
#     (recorded from tts_engine_core.cpp at app d341bb53, core sha256 e2570b48, CLD2
#     b56fa78a -- the header of that file carries all three, and the harness prints them
#     from the file on every run).
#
# THE COMPARISON IS WHY THE NUMBER IS QUOTABLE. A latency figure whose subject changed
# is not comparable to the old one unless both did the same work. So every run holds the
# port's chunk list, each chunk's fold and spans, and the whole processDirect record
# array against what the core answered for the same texts, and prints FAIL instead of a
# table when they differ. The reference is a RECORDING of the core, not of the port:
# nothing here ever records an answer from the Kotlin and compares the Kotlin to it,
# which is a harness that can only be green.
#
# WHAT THE NEW NUMBER MEANS, AND WHAT IT DOES NOT. Same three phases as before --
# buildMixChunks through processDirect ("segment"), one detection per chunk ("detect"),
# and the same work in one crossing ("one call") -- over the same texts, so the columns
# line up. It is NOT the old number: that was C++ compiled -O2 by g++; this is Kotlin on
# a desktop JVM (HotSpot, warmed up by one untimed pass over every text, so what is
# timed is compiled bytecode and not the interpreter). It is not the phone either: the
# phone runs ART with its own AOT/JIT, and its CPU is slower than any container's. Read
# it as the shape and the size of the work -- how the cost grows with the paragraph
# count, and whether it is milliseconds or seconds -- not as a device figure. A phone
# number is tools/verify/ttslatency, which needs a device.
#
# WHAT THE OLD ONE FOUND (2026-09-01, x86-64 container, C++ -O2), kept because it is the
# finding this harness exists to keep alive:
#
#   paragraphs  chars  chunks  segment ms  detect ms  TOTAL ms
#   10           1758      29         0.2        1.0       1.2
#   30           5310      81         0.5        1.5       2.0
#   60          10620     161         0.6        2.6       3.3
#
# Totals move by a few tenths between runs. That is the finding, not a caveat: the whole
# measurement is smaller than the noise in anything a person can hear. So segmentation
# and detection are NOT the delay, even allowing an order of magnitude for a phone --
# and if the Kotlin number says the same thing, the delay the owner feels is somewhere
# else, which is worth more than either number on its own.
#
# AND IT DOES SAY THE SAME THING, measured on this harness's first three runs on one
# container: 60 paragraphs, 161 chunks, total 2.8 / 3.4 / 5.2 ms against the C++'s 3.3.
# The spread is the box, not the port -- it is a shared container, and the detect column
# is 161 JVM-to-JNI crossings -- so read the digits as "single-digit milliseconds" and
# nothing finer. What is stable is the shape: cost grows with the chunk count, and the
# whole of it is under 5 ms for a text no log has ever covered.
#
# Needs: g++, a JDK 19 or newer (IsoCodes.kt calls Locale.of), kotlinc in tools/.cache
# (tools/bootstrap.sh --harness-tools), and the CLD2 sources CI clones. No device, no
# emulator, and no tts_engine_core.cpp: this harness compiles the bridge and CLD2 only.
set -euo pipefail

HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
APP="$ROOT/app/src/main/java/com/sachinbaria/easyvoice"
CPP="$ROOT/app/src/main/cpp"
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
REF=${EV_REF:-$HERE/reference/latency.record.gz}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-latency
rm -rf "$WORK"; mkdir -p "$WORK"

jdk_ok() { [ -n "${1:-}" ] && [ -x "$1/bin/java" ] && "$1/bin/java" -version 2>&1 | grep -qE 'version "([2-9][0-9])'; }
JH=${JAVA_HOME:-}
if ! jdk_ok "$JH"; then JH=""; for c in /workspace/jdk2* /workspace/jdk* "$ROOT/tools/.cache/jdk2" "$ROOT/tools/.cache/jdk" /usr/lib/jvm/*; do jdk_ok "$c" && { JH=$c; break; }; done; fi
[ -n "$JH" ] || { echo "no JDK 19 or newer found: IsoCodes.kt calls Locale.of (the API 36 path), which a 17 does not have"; exit 2; }
export JAVA_HOME="$JH"
[ -x "$KOTLINC" ] || { echo "FAIL  no kotlinc at $KOTLINC -- run tools/bootstrap.sh --harness-tools"; exit 2; }
[ -d "$CPP/cld2_src/internal" ] || { echo "FAIL  clone CLD2 into app/src/main/cpp/cld2_src first (tools/ci/clone-cld2.sh)"; exit 2; }

echo "1/4  CLD2 and the bridge, the only native code this needs (g++)"
# THE CORE IS NOT IN THIS LIST AND MUST NOT BE (2026-12-26). --no-core names the app's
# own hand-written core out of CMakeLists' list explicitly; the three harnesses that
# used to do it with `grep -v tts_engine_core` were excluding a file by name from a
# list they did not otherwise understand, and this one must never compile the C++ it is
# measuring the port against.
INC="-I$JH/include -I$JH/include/linux -I$CPP/cld2_src/public -I$CPP/cld2_src/internal -I$CPP"
SRCS=$(python3 "$HERE/sources.py" "$CPP" --no-core | tr '\n' ' ')
[ -n "$SRCS" ] || { echo "FAIL  the source list is empty: CMakeLists.txt names no source this harness can build"; exit 2; }
# shellcheck disable=SC2086
g++ -shared -fPIC -O1 -std=c++17 -w -Wno-narrowing $INC -o "$WORK/libcld2bridge.so" $SRCS \
  || { echo "FAIL  the CLD2 bridge did not build"; exit 1; }

echo "2/4  the port (kotlinc)"
# SpanNamer.kt IS THE PORT'S RECORD BUILDER and EV_NEG=port breaks it: the retired kind
# field is written as "0" there, and a "1" is a wrong answer of exactly the shape this
# comparison exists to catch. The break must apply or the negative proves nothing.
SPANNAMER="$APP/SpanNamer.kt"
if [ "${EV_NEG:-}" = port ]; then
  mkdir -p "$WORK/portsrc"
  sed 's/flat.add("0")               \/\/ the retired kind field/flat.add("1")/' \
      "$APP/SpanNamer.kt" > "$WORK/portsrc/SpanNamer.kt"
  cmp -s "$APP/SpanNamer.kt" "$WORK/portsrc/SpanNamer.kt" \
    && { echo "FAIL  the EV_NEG=port break did not apply -- the sed no longer matches SpanNamer.kt"; exit 1; }
  SPANNAMER="$WORK/portsrc/SpanNamer.kt"
fi
# THE TWO STAND-INS ARE oldnewreplay'S, AND THAT IS DELIBERATE: they are the two things
# PortDirect names outside the app (the logger's four methods, and the service's mode
# int), oldnewreplay compiles the same port, and five harnesses already share
# androidstub/SuppressLint.kt this way. A second copy of a stand-in is a second claim
# about the app's shape, and the copy that is wrong is the one nobody compiles.
# NOTHING MAY BE COMMENTED INSIDE THIS LIST: a '#' line inside a backslash-continued
# command ends the command, and every file after it is silently dropped
# (docs/harness-review.md, "A note about a list must never live inside the list").
# THE STAND-IN IS FOR A MISSING JAR, NOT A MISSING CLASS (2026-12-27). androidx.collection.lruCache is a
# FUNCTION in the real library and a CLASS here, written so a JVM build without the AAR still compiles. With
# the staged app classpath on -cp BOTH declarations exist and every call site in IsoCodes.kt becomes an
# overload-resolution ambiguity between a constructor and a function -- measured, not guessed. So the stand-in
# is dropped exactly when the real jar is present and stays exactly when it is not: a hand run has no Gradle
# build, and there it is the only thing that makes this compile. A stand-in that outlives the jar it stands in
# for is a second declaration that disagrees with the real one, which is the defect this whole layer exists for.
# AND THE TARGET IS 17, BECAUSE THE REAL LIBRARY'S lruCache IS AN inline FUNCTION (2026-12-27). Kotlin refuses to
# inline bytecode built for a newer JVM into an older target -- "cannot inline bytecode built with JVM target 11
# into bytecode that is being built with JVM target 1.8" -- and the default target is 1.8 whatever -jdk-home says.
# With the stand-in in place there is no inline function to call, so this never showed; with the real jar it does.
# 17 is what the other harnesses that compile app sources already ask for, and the jobs run 17.
LRUCACHE_SHIM="$ROOT/tools/verify/oldnewreplay/shim/androidx/collection/lruCache.kt"
if [ -n "${EV_APP_CP:-}" ]; then LRUCACHE_SHIM=""; fi

"$KOTLINC" -cp "${EV_APP_CP:-.}" -jdk-home "$JH" -jvm-target 17 -include-runtime -d "$WORK/latency.jar" \
    "$ROOT/tools/verify/androidstub/SuppressLint.kt" \
    "$APP/UnicodeTables.kt" "$APP/UnicodeData.kt" "$APP/MixChunker.kt" "$APP/Segmenter.kt" "$APP/DecisionSets.kt" "$APP/SegmenterRules.kt" \
    "$APP/SmartNumberKeywords.kt" "$APP/FancyFold.kt" "$APP/Families.kt" "$APP/FamiliesData.kt" \
    "$APP/Characters.kt" "$APP/CharactersData.kt" "$APP/FixedSlots.kt" "$APP/Spans.kt" \
    "$APP/HintTables.kt" "$APP/Cld2Bridge.kt" "$APP/ScriptHints.kt" "$APP/Detectors.kt" \
    "$APP/Wtf8.kt" "$SPANNAMER" "$APP/SharedTables.kt" "$APP/SharedSentences.kt" \
    "$APP/WindowedDetector.kt" "$APP/Detection.kt" "$APP/FamilySelection.kt" "$APP/IsoCodes.kt" \
    "$APP/EngineSettings.kt" "$APP/JavaUtf8.kt" "$APP/PortDirect.kt" \
    ${LRUCACHE_SHIM:+"$LRUCACHE_SHIM"} \
    "$ROOT/tools/verify/oldnewreplay/shim/android/os/Build.kt" \
    "$ROOT/tools/verify/oldnewreplay/stub/EasyVoiceLogger.kt" \
    "$ROOT/tools/verify/oldnewreplay/stub/EasyVoiceTtsService.kt" \
    "$HERE/Driver.kt" > "$WORK/kotlinc.log" 2>&1 \
  || { cat "$WORK/kotlinc.log"; echo "FAIL  the port did not compile (the file list is this harness's, the error above names which side)"; exit 1; }
grep -vE "^(warning:|Picked up)" "$WORK/kotlinc.log" || true

echo "3/4  built"
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh). The reference
# is a RUN-TIME input and is checked below, where a missing one is a red and not a skip:
# this gate runs nothing, so there is nothing here for it to skip.
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && { echo "compile only: built $WORK/latency.jar and $WORK/libcld2bridge.so"; exit 0; }

echo "4/4  timing the port, and holding its answers against the recorded core"
# A REFERENCE THAT IS NOT THERE IS A FAILURE AND NEVER A SKIP (2026-12-26). The one
# thing this harness must not do is print a table with nothing behind it.
if [ ! -f "$REF" ]; then
  echo "FAIL  no reference at $REF"
  echo "      It is committed (reference/latency.record.gz). If it is missing, the harness has nothing to"
  echo "      hold the port to, and a run that printed a table anyway would be a number about nothing."
  echo "HARNESS VERDICT: FAIL latency texts=0 chunks=0 fields=0 differ=1"
  exit 1
fi

if [ "${EV_NEG:-}" = ref ]; then
  # ONE EXPECTED VALUE ALTERED, in a copy of the reference: the first chunk's fold in
  # the D section of the 1-paragraph text gets an X on the end. The port's answer is
  # unchanged, so the comparison must report a difference and name p1/D.
  python3 - "$REF" "$WORK/neg.record.gz" <<'PY' || exit 1
import gzip, sys
src, dst = sys.argv[1], sys.argv[2]
rows = gzip.open(src, "rt", encoding="utf-8", errors="surrogateescape").read().split("\n")
at = None
for i, line in enumerate(rows):
    if line.startswith("D\t1\t"):
        at = i + 1
        break
if at is None:
    print("FAIL  the reference has no D section for the 1-paragraph text"); sys.exit(1)
rows[at] = rows[at] + "X"
with gzip.GzipFile(dst, "wb", 9, None, 0.0) as f:
    f.write(("\n".join(rows)).encode("utf-8", "surrogateescape"))
print("      altered one expected value: D 1 field 0 [%s] -> [%s]" % (rows[at][:-1][:40], rows[at][:40]))
PY
  set +e
  NEGOUT=$("$JH/bin/java" -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dev.cld2="$WORK/libcld2bridge.so" \
      -Dev.ref="$WORK/neg.record.gz" -jar "$WORK/latency.jar" "$HERE/texts.txt" 2>&1)
  NEGRC=$?
  set -e
  printf '%s\n' "$NEGOUT" | grep -E '^(FAIL  |HARNESS)' | head -8
  [ "$NEGRC" -ne 0 ] || { echo "FAIL  the altered reference PASSED -- this harness cannot fail"; exit 1; }
  printf '%s\n' "$NEGOUT" | grep -q '^HARNESS VERDICT: FAIL latency' \
    || { echo "FAIL  the altered reference did not produce a FAIL verdict"; exit 1; }
  printf '%s\n' "$NEGOUT" | grep -q 'HARNESS CASES: latency .*p1/D' \
    || { echo "FAIL  the altered reference failed without naming p1/D"; exit 1; }
  echo "ok    latency NEG ref      one altered expected value FAILED by name (p1/D)"
  exit 0
fi

set +e
"$JH/bin/java" -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dev.cld2="$WORK/libcld2bridge.so" -Dev.ref="$REF" \
    -jar "$WORK/latency.jar" "$HERE/texts.txt"
RC=$?
set -e

if [ "${EV_NEG:-}" = port ]; then
  [ "$RC" -ne 0 ] || { echo "FAIL  a port with the wrong record kind PASSED -- this harness cannot see the port"; exit 1; }
  echo "ok    latency NEG port     a wrong answer in SpanNamer.kt FAILED the run"
  exit 0
fi
exit "$RC"
