#!/usr/bin/env bash
# WHAT HINDI AND ENGLISH SOUND LIKE THROUGH THE PIPER PATH, as IPA.
#
#   tools/verify/speechtext/run.sh [cases.tsv]
#
# WHY THIS EXISTS. A Piper voice reads eSpeak NG's phonemes, so "the date is
# read as the word slash" is not an opinion -- it is a string in the IPA this
# prints. The chunks are the app's own (the REAL tts_engine_core.cpp, sliced by
# make_core_inc.py and driven through buildMixChunks), and the phonemes are the
# REAL eSpeak NG at the commit the APK carries, through the same three calls
# piper_bridge.c makes, in the voice that chunk's language selects.
#
# It runs the app TWICE over the same cases: --raw is the text before the rules,
# and the plain run is the text after them (cases.tsv's third column, the same
# value the emulator test asserts for PiperText.prepare). check.py holds what
# each case must sound like, and asserts that the raw run gets the same cases
# WRONG -- so the harness proves the rules do something, not that they exist.
#
# Needs: g++, python3, cmake (for eSpeak NG), and the eSpeak NG sources
# (tools/ci/espeak.sh fetches them). No JDK and no CLD2: the segmenter is the
# sliced core, as in tools/verify/segmenter.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
CPP="$ROOT/app/src/main/cpp"
CASES=${1:-$HERE/cases.tsv}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-speechtext

[ -f "$CPP/espeak_src/CMakeLists.txt" ] || { echo "fetch eSpeak NG first (tools/ci/espeak.sh)"; exit 2; }

rm -rf "$WORK"
mkdir -p "$WORK"

echo "1/3  eSpeak NG at the commit the APK carries, for this machine"
ESB="$WORK/esb"
cmake -S "$CPP/espeak_src" -B "$ESB" -DCMAKE_BUILD_TYPE=Release \
      -DUSE_ASYNC=OFF -DUSE_MBROLA=OFF -DUSE_LIBSONIC=OFF -DUSE_LIBPCAUDIO=OFF \
      -DUSE_KLATT=OFF -DUSE_SPEECHPLAYER=OFF -DENABLE_TESTS=OFF \
      -DSONIC_LIB=unused -DSONIC_INC=unused > "$WORK/configure.log" 2>&1 || {
  tail -20 "$WORK/configure.log"; echo "eSpeak NG configure failed"; exit 1; }
cmake --build "$ESB" --target data -j "$(nproc 2>/dev/null || echo 2)" > "$WORK/espeak.log" 2>&1 || {
  tail -20 "$WORK/espeak.log"; echo "eSpeak NG data build failed"; exit 1; }
[ -f "$ESB/espeak-ng-data/phondata" ] || { echo "eSpeak NG built no phondata"; exit 1; }

echo "2/3  the app's own segmenter (g++), from the current tree"
python3 "$ROOT/tools/verify/make_core_inc.py" \
        --source "$CPP/tts_engine_core.cpp" \
        --until buildMixChunks --out "$WORK/core.inc" >/dev/null
cp "$HERE/main.cpp" "$WORK/"
(cd "$WORK" && g++ ${EV_CXXFLAGS:--O2} -std=c++17 -I"$CPP" -I"$CPP/espeak_src/src/include" -I. -o probe main.cpp \
     "$ESB/src/libespeak-ng/libespeak-ng.a" "$ESB/src/ucd-tools/libucd.a" -lm -lpthread)

echo "3/3  speaking every case, before and after"
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

"$WORK/probe" "$ESB/espeak-ng-data" "$CASES" --raw > "$WORK/raw.txt"
"$WORK/probe" "$ESB/espeak-ng-data" "$CASES" > "$WORK/prepared.txt"
echo
echo "================ what the app says now ================"
cat "$WORK/prepared.txt"
echo
python3 "$HERE/check.py" "$WORK/prepared.txt" "$WORK/raw.txt"
