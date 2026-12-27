#!/usr/bin/env bash
# WHAT HINDI AND ENGLISH SOUND LIKE THROUGH THE PIPER PATH, as IPA.
#
#   tools/verify/speechtext/run.sh [cases.tsv]
#
# WHAT THE TWO SIDES ARE, in one sentence: OUR KOTLIN CHUNKER
# (app/src/main/java/com/sachinbaria/easyvoice/MixChunker.kt) against THE IPA REAL
# ESPEAK NG SPEAKS AT COMMIT 724808c5a83f9ef95fdd0db886ba7ba537ff224a, the commit
# the APK carries, pinned in tools/ci/espeak.sh and held as the expectations in
# check.py.
#
# WHY THIS EXISTS. A Piper voice reads eSpeak NG's phonemes, so "the date is
# read as the word slash" is not an opinion: it is a string in the IPA this
# prints. Nothing else in this repository measures IPA through the chunker.
#
# THE CHUNKER IS KOTLIN NOW (2026-12-26). This harness used to slice
# app/src/main/cpp/tts_engine_core.cpp with tools/verify/make_core_inc.py and call
# buildMixChunks, so the C++ was what ran. The C++ was only the VEHICLE: the thing
# under test was always our chunker, and the Kotlin port of it (MixChunker.kt) is
# what the app runs. So Driver.kt calls MixChunker.build on a JVM and probe.cpp
# phonemises what it produced. NOTHING IS COMPARED WITH KOTLIN HERE EXCEPT THE
# ESPEAK IPA IN check.py: if this harness ever compared the Kotlin with the Kotlin
# it would print a green and measure nothing, which is why the reference side is
# eSpeak NG's own phonemes and its pin is asserted below.
#
# It runs the app TWICE over the same cases: --raw is the text before the rules,
# and the plain run is the text after them (cases.tsv's third column, the same
# value the emulator test asserts for PiperText.prepare). check.py holds what
# each case must sound like, and asserts that the raw run gets the same cases
# WRONG, so the harness proves the rules do something, not that they exist.
#
# Needs: g++, cmake, python3, a JDK and kotlinc (tools/bootstrap.sh
# --harness-tools), and eSpeak NG's sources at the pinned commit (tools/ci/espeak.sh
# fetches them, and tools/ci/harness-inputs.sh runs that for both CI jobs).
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
APP="$ROOT/app/src/main/java/com/sachinbaria/easyvoice"
CPP="$ROOT/app/src/main/cpp"
ESRC=${EV_ESPEAK_SRC:-$CPP/espeak_src}
CASES=${1:-$HERE/cases.tsv}
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-speechtext

# A RUN THAT MEASURED NOTHING MUST NOT LOOK LIKE A PASS (tools/ci/harness-run.sh
# reads this line, and a FAIL with no figures is a red with a sentence). The
# figures are 0 here because nothing was measured: that is the point of the line.
cannot_measure() {
  echo "speechtext: $1"
  echo "HARNESS VERDICT: FAIL speechtext cases=0 checks=0 fails=1"
  exit 1
}

rm -rf "$WORK"
mkdir -p "$WORK"

# THE PIN IS READ OUT OF THE REPOSITORY, NOT REMEMBERED HERE. tools/ci/espeak.sh
# is the one committed place that names the eSpeak NG commit, and it is the script
# that fetches it, so the harness and the fetch cannot drift apart: a pin written
# in this file instead would be a second copy of a number nobody updates.
# COMPILE ONLY DOES NOT PAY FOR THE REFERENCE (2026-12-27). The EV_COMPILE_ONLY exit below sits AFTER the compile,
# which is right -- but it used to sit after the eSpeak NG reference build as well, so tools/ci/harness-compile.sh
# built eSpeak (sources, cmake, three targets) for a pass whose only question is whether the Kotlin compiles, and
# tools/check/lift-compile.sh would have paid it too. The reference is what the harness MEASURES against, not
# something the subject needs to compile, so it is skipped when the run is compile-only.
if [ "${EV_COMPILE_ONLY:-0}" != 1 ]; then
  echo "1/4  the reference: eSpeak NG at the commit the APK carries"
  PIN=$(sed -n 's/^COMMIT=\([0-9a-f]\{40\}\)$/\1/p' "$ROOT/tools/ci/espeak.sh" 2>/dev/null | head -1)
  [ -n "$PIN" ] || cannot_measure "the reference is not pinned in the repo: tools/ci/espeak.sh has no COMMIT=<40 hex> line"
  # The pin the APK carries, when the app has been built here: it must be the same
  # commit, or the phonemes this harness measures are not the phonemes the phone has.
  APK_PIN_FILE="$ROOT/app/espeak/assets/piper/espeak-ng-data.version"
  if [ -f "$APK_PIN_FILE" ]; then
    APK_PIN=$(tr -d '[:space:]' < "$APK_PIN_FILE")
    [ "$APK_PIN" = "$PIN" ] || cannot_measure "the APK's eSpeak NG data is at $APK_PIN and tools/ci/espeak.sh pins $PIN, so the two are not the same phonemiser"
  fi
  [ -f "$ESRC/CMakeLists.txt" ] || cannot_measure "the reference is not here: no eSpeak NG sources at $ESRC (tools/ci/espeak.sh fetches them, at $PIN). This is a FAILURE and not a skip: the harness would otherwise measure nothing and say nothing."
  HAVE=$(git -C "$ESRC" rev-parse HEAD 2>/dev/null || echo "(not a git checkout)")
  [ "$HAVE" = "$PIN" ] || cannot_measure "the reference is at $HAVE and the repo pins $PIN (tools/ci/espeak.sh), so this is not the eSpeak NG the APK carries"
  echo "     eSpeak NG $PIN"

  ESB="$WORK/esb"
  cmake -S "$ESRC" -B "$ESB" -DCMAKE_BUILD_TYPE=Release \
        -DUSE_ASYNC=OFF -DUSE_MBROLA=OFF -DUSE_LIBSONIC=OFF -DUSE_LIBPCAUDIO=OFF \
        -DUSE_KLATT=OFF -DUSE_SPEECHPLAYER=OFF -DENABLE_TESTS=OFF \
        -DSONIC_LIB=unused -DSONIC_INC=unused > "$WORK/configure.log" 2>&1 || {
    tail -20 "$WORK/configure.log"; cannot_measure "eSpeak NG configure failed"; }
  cmake --build "$ESB" --target data -j "$(nproc 2>/dev/null || echo 2)" > "$WORK/espeak.log" 2>&1 || {
    tail -20 "$WORK/espeak.log"; cannot_measure "eSpeak NG data build failed"; }
  [ -f "$ESB/espeak-ng-data/phondata" ] || cannot_measure "eSpeak NG built no phondata"
fi


echo "2/4  the subject: our chunker (kotlinc), from the current tree"
[ -x "$KOTLINC" ] || cannot_measure "kotlinc is not at $KOTLINC (tools/bootstrap.sh --harness-tools puts it there). Nothing was measured."
command -v java > /dev/null || cannot_measure "no java on PATH: the chunker could not run, so nothing was measured"
# THE CHUNKER'S OWN FILES, named rather than globbed: MixChunker is the subject,
# and these are what it calls. kotlinc reports an unresolved name here as the
# harness being short of a file, which is what it would be. They are COPIED into
# the work directory before compiling, so a negative can break the subject there
# without touching the tree (the same shape tools/verify/segmenter uses).
KT="$WORK/kt"
mkdir -p "$KT"
# DecisionSets IS PART OF THE SAME SET NOW (2026-12-27, harness compile on bf594ea9): Segmenter.kt asks the
# generated table for the sets it used to carry as hand-written ranges, so a list without DecisionSets.kt is a
# compile error - "unresolved reference 'DecisionSets'" four times - and the gate calls that "our chunker did not
# compile". The list is named rather than globbed on purpose, which is why a file the subject starts calling has to
# be added here by hand; that is the cost of the shape and it is worth saying out loud rather than discovering it
# twice.
for f in MixChunker Segmenter SegmenterRules DecisionSets UnicodeData UnicodeTables FancyFold Wtf8 \
         SmartNumberKeywords Characters CharactersData FixedSlots; do
  cp "$APP/$f.kt" "$KT/"
done
cp "$HERE/Driver.kt" "$KT/"
# NEGATIVES THAT BREAK THE SUBJECT ITSELF, which is what a negative is for: a run
# that can only fail on its own expectations proves the table, not the code.
#   EV_NEG=langs  MixChunker's Latin segments take the non-Latin language, so the
#                 chunks of a mixed sentence carry the wrong voice and hi-mixed's
#                 expected languages do not hold.
case "${EV_NEG:-}" in
  langs)
    python3 - "$KT/MixChunker.kt" <<'PYNEG' || exit 2
import sys
path = sys.argv[1]
s = open(path, encoding="utf-8").read()
anchor = "                1 -> latinFallback"
if anchor not in s:
    sys.exit("EV_NEG=langs: the Latin segment's language is not assigned that way in MixChunker.kt any more, so this negative controls nothing")
open(path, "w", encoding="utf-8").write(s.replace(anchor, "                1 -> nonLatinFallback", 1))
PYNEG
    ;;
  ""|expect) ;;
  *) echo "unknown EV_NEG=$EV_NEG"; exit 2 ;;
esac

"$KOTLINC" -nowarn -include-runtime ${EV_KOTLINC_FLAGS:-} -d "$WORK/chunker.jar" \
    "$KT"/*.kt > "$WORK/kotlinc.log" 2>&1 || {
  cat "$WORK/kotlinc.log"; cannot_measure "our chunker did not compile: the Kotlin side of this harness is what ran, so this is the subject or the lift, not eSpeak"; }
grep -vE "^(warning:|Picked up)" "$WORK/kotlinc.log" || true
[ -f "$WORK/chunker.jar" ] || cannot_measure "kotlinc produced no jar"

# COMPILE ONLY STOPS HERE (2026-12-27). The subject has compiled, which is the entire question
# tools/ci/harness-compile.sh and tools/check/lift-compile.sh ask of this harness; steps 3 and 4 measure against the
# reference and are the run, not the compile.
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

echo "3/4  the phoneme path (g++): piper_bridge.c's three calls, against that eSpeak NG"
(cd "$WORK" && g++ ${EV_CXXFLAGS:--O2} -std=c++17 -I"$ESRC/src/include" -o probe "$HERE/probe.cpp" \
     "$ESB/src/libespeak-ng/libespeak-ng.a" "$ESB/src/ucd-tools/libucd.a" -lm -lpthread) || {
  cannot_measure "the phoneme probe did not build"; }

echo "4/4  chunking and speaking every case, before and after the rules"
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

# NEGATIVES -- each must make this harness FAIL, and the run must name the case it
# broke (tools/ci/harness-review.md rules 3 and 11: a negative that controls
# nothing reads as proof, so the anchor is asserted and the run stops if it moved).
#   EV_NEG=expect  one expected IPA is altered: "ɖˈɔkʈəɾ" (the word doctor, which
#                  hi-abbrev-doctor expects) becomes "ɖˈɔkʈəx" in the first place
#                  it is written, so that case must fail with the altered string.
CHECKS="$HERE/check.py"
case "${EV_NEG:-}" in
  ""|langs) ;;   # langs broke the subject above and left the expectations alone
  expect)
    CHECKS="$WORK/check.py"
    cp "$HERE/check.py" "$CHECKS"
    # THE WHOLE EXPECTATION LINE IS THE ANCHOR, not the IPA alone: the same string
    # is quoted in check.py's own docstring, and a mutation that landed there
    # would change a comment and pass (it did, on the first run of this negative).
    python3 - "$CHECKS" <<'PYNEG' || exit 2
import sys
path = sys.argv[1]
s = open(path, encoding="utf-8").read()
anchor = '    "hi-abbrev-doctor": ({"contains": ["\u0256\u02c8\u0254k\u0288\u0259\u027e"], "absent": ["\u0256\u02c8\u0254 |"], "sentences": 1}, True),'
if anchor not in s:
    sys.exit("EV_NEG=expect: the hi-abbrev-doctor expectation is not written that way any more, so this negative controls nothing")
mutated = anchor.replace('\u0256\u02c8\u0254k\u0288\u0259\u027e', '\u0256\u02c8\u0254k\u0288\u0259x')
assert mutated != anchor
open(path, "w", encoding="utf-8").write(s.replace(anchor, mutated))
PYNEG
    ;;
  *) echo "unknown EV_NEG=$EV_NEG"; exit 2 ;;
esac

java -cp "$WORK/chunker.jar" DriverKt "$CASES" raw "$WORK/chunks-raw.txt"
java -cp "$WORK/chunker.jar" DriverKt "$CASES" prepared "$WORK/chunks-prepared.txt"
"$WORK/probe" "$ESB/espeak-ng-data" "$WORK/chunks-raw.txt" > "$WORK/raw.txt"
"$WORK/probe" "$ESB/espeak-ng-data" "$WORK/chunks-prepared.txt" > "$WORK/prepared.txt"
echo
echo "================ what the app says now ================"
cat "$WORK/prepared.txt"
echo
exec python3 "$CHECKS" "$WORK/prepared.txt" "$WORK/raw.txt"
