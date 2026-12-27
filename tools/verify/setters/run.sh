#!/usr/bin/env bash
# THE SETTERS' GATE, C++ HALF (2026-12-25).
#
# setReadingSettings, setLanguageHints, setIsoMap and setDetectSets are the only
# way the app tells the core what it is reading, and three of them can REFUSE a
# call. So this harness proves two things before anything is ported:
#
#   1  the fake JNI's throw slot works, and can FAIL on demand (EV_NEG),
#   2  the four setters' STATE, dumped from the core, recorded as the reference
#      the port will be compared against -- reference first, on purpose, the way
#      familyselect's C++ half landed before its Kotlin half.
#
# THE CORE IS BUILT WITH g++ AND THE JDK'S jni.h, NOT THE NDK: a settings dump
# needs the setters' semantics, not bionic. make_core_inc.py cannot serve here --
# it DROPS every JNIEXPORT function, and the setters ARE those functions -- so
# dump.cpp includes the whole core and links the CLD2 sources the app builds.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-setters
JAVA_HOME=${JAVA_HOME:-/workspace/jdk}
CPP="$ROOT/app/src/main/cpp"
REF="$HERE/reference/state.txt"
INC="-I$CPP/cld2_src/public -I$CPP/cld2_src/internal -I$CPP -I$ROOT/tools/pgo -I$JAVA_HOME/include -I$JAVA_HOME/include/linux"
rm -rf "$WORK"; mkdir -p "$WORK/obj" "$(dirname "$REF")"

echo "1/4  the fake JNI's throw slot (g++)"
g++ -std=c++17 -O1 -I"$ROOT/tools/pgo" -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" \
    -o "$WORK/throwcheck" "$HERE/cpp/throwcheck.cpp"
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh). The gate builds every run.sh it
# finds and runs none, so a harness without this line is RUN by the compile job - which is how this one was
# reported as "no EV_COMPILE_ONLY guard, so the gate would RUN it" on run 51759722611.
[ "${EV_COMPILE_ONLY:-0}" = 1 ] || "$WORK/throwcheck"

# A HARNESS THAT CANNOT FAIL IS NOT A HARNESS (2026-12-25). EV_NEG breaks the slot
# on purpose -- the class assignment is removed -- and requires the same check to
# report exactly three failures. Without it the slot's proof is a claim that it
# would have failed if it were wrong.
if [ "${EV_NEG:-0}" = 1 ]; then
  echo "2/4  EV_NEG: the same check with ThrowNew's class assignment removed"
  mkdir -p "$WORK/broken"
  sed 's/thrownClass = lastClassName.empty() ? std::string("java\/lang\/Throwable") : lastClassName;/thrownClass = "";/' \
      "$ROOT/tools/pgo/fakejni.h" > "$WORK/broken/fakejni.h"
  if cmp -s "$ROOT/tools/pgo/fakejni.h" "$WORK/broken/fakejni.h"; then
    echo "FAIL  the break did not apply -- the sed no longer matches fakejni.h"; exit 1
  fi
  g++ -std=c++17 -O1 -I"$WORK/broken" -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" \
      -o "$WORK/throwcheck_neg" "$HERE/cpp/throwcheck.cpp"
  if "$WORK/throwcheck_neg" > "$WORK/neg.log" 2>&1; then
    echo "FAIL  the broken slot PASSED -- throwcheck cannot fail"; exit 1
  fi
  NEGFAILS=$(grep -c '^FAIL  ' "$WORK/neg.log" || true)
  if [ "$NEGFAILS" != 4 ]; then
    echo "FAIL  the broken slot reported $NEGFAILS failures, expected 4"; sed 's/^/       /' "$WORK/neg.log"; exit 1
  fi
  echo "ok    throwcheck NEG       four failures when the class is not recorded"
fi

echo "3/4  the four setters' state, from the core"
python3 "$ROOT/tools/verify/latency/sources.py" "$CPP" | grep -v tts_engine_core > "$WORK/sources.txt"
# -Wno-narrowing IS NOT PART OF -w (2026-12-25). The CLD2 tables the app builds initialise uint8 arrays with
# negative literals; in C++11 and later a narrowing conversion in a braced initialiser is an ERROR, not a
# warning, so -w does not reach it and the compile stops at cld_generated_cjk_uni_prop_80.cc:7089 with
# "narrowing conversion of '-14' from 'int' to 'CLD2::uint8'". cld2tables carries the same flag for the same
# reason; this harness was the one that did not.
xargs -P 8 -I{} sh -c "g++ -std=c++17 -O1 -w -Wno-narrowing -c {} -o $WORK/obj/\$(basename {}).o $INC" < "$WORK/sources.txt"
g++ -std=c++17 -O1 -c "$HERE/cpp/dump.cpp" -o "$WORK/obj/dump.o" $INC
OBJS=$(ls "$WORK"/obj/*.o | grep -v '/dump.o' | tr '\n' ' ')
g++ -std=c++17 -O1 -o "$WORK/dump" "$WORK/obj/dump.o" $OBJS

echo "4/4  the port's state, in the same format (kotlinc)"
# THE COMPILER THE OTHER HARNESSES USE, not whatever PATH happens to hold (2026-12-25). This defaulted to
# bare `kotlinc`, so on a box that has tools/.cache and not a PATH entry the step died with "kotlinc: command
# not found" AFTER the core's half had passed - a red that named nothing, and the port comparison simply never
# ran. Every other harness in tools/verify resolves it from the cache; this one now does too, and says so when
# neither exists instead of failing at the compile line.
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
[ -x "$KOTLINC" ] || { echo "FAIL  no kotlinc at $KOTLINC -- run tools/bootstrap.sh --harness-tools"; exit 1; }
APP="$CPP/../java/com/sachinbaria/easyvoice"
if [ "${EV_NEG:-0}" = 1 ]; then
  # THE PORT HALF CAN FAIL TOO. setIsoMap MERGES; the break makes it replace, which
  # is the guess a port would make from the name. The comparison must catch it.
  mkdir -p "$WORK/portsrc"
  sed 's/val next = HashMap(iso2to3)/val next = HashMap<String, String>()/' \
      "$APP/EngineSettings.kt" > "$WORK/portsrc/EngineSettings.kt"
  if cmp -s "$APP/EngineSettings.kt" "$WORK/portsrc/EngineSettings.kt"; then
    echo "FAIL  the port break did not apply"; exit 1
  fi
  APPSRC="$WORK/portsrc/EngineSettings.kt"
else
  APPSRC="$APP/EngineSettings.kt"
fi
"$KOTLINC" -cp "${EV_APP_CP:-.}" -Werror -include-runtime -d "$WORK/dump.jar" \
    "$APPSRC" "$APP/ScriptHints.kt" "$APP/HintTables.kt" "$APP/Detectors.kt" "$APP/Cld2Bridge.kt" \
    "$ROOT/tools/verify/androidstub/SuppressLint.kt" "$HERE/kotlin/Dump.kt"
# EVERYTHING IS BUILT AT THIS POINT - throwcheck, the core's objects, the dump binary and the port's jar - so this
# is where the gate stops. AND THE RUNS COME AFTER IT, WHICH IS THE PART THE FIRST VERSION OF THIS GUARD GOT
# WRONG (2026-12-25): it sat after the core's dump had already run and been compared, so EV_COMPILE_ONLY=1 built
# everything and then ran and compared half of it while claiming to have run nothing. A guard's comment is a
# claim about what the code does; the runs are below it now, and the only thing above it is building.
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0
# THE CORE'S HALF, RUN. Build-then-run is why this sits here rather than beside the C++ compile.
"$WORK/dump" > "$WORK/state.txt" 2>&1
CASES=$(grep -c '^== ' "$WORK/state.txt" || true)
LINES=$(wc -l < "$WORK/state.txt")
if [ "${EV_RECORD:-0}" = 1 ]; then
  cp "$WORK/state.txt" "$REF"
  echo "     recorded the reference: $CASES cases, $LINES lines"
  echo "HARNESS VERDICT: PASS setters recorded cases=$CASES lines=$LINES"
  exit 0
fi
DIFFER=0
if [ ! -f "$REF" ]; then
  echo "     no committed reference at $REF -- nothing was compared"
  DIFFER=$LINES
else
  DIFFER=$(diff "$REF" "$WORK/state.txt" | grep -c '^[<>]' || true)
  if [ "$DIFFER" != 0 ]; then
    echo "     the core's state differs from the committed reference in $DIFFER lines; first:"
    diff "$REF" "$WORK/state.txt" | head -8 | sed 's/^/       /'
  fi
fi
echo "     $CASES cases, $LINES lines, $DIFFER differing"
java -jar "$WORK/dump.jar" > "$WORK/port.txt" 2>&1
PORTDIFF=$(diff "$WORK/state.txt" "$WORK/port.txt" | grep -c '^[<>]' || true)
if [ "${EV_NEG:-0}" = 1 ]; then
  if [ "$PORTDIFF" = 0 ]; then
    echo "FAIL  the broken port PASSED -- the comparison cannot fail"; exit 1
  fi
  echo "ok    setters NEG          a port that replaces the iso map instead of merging differs in $PORTDIFF line(s)"
  exit 0
fi
if [ "$PORTDIFF" != 0 ]; then
  echo "     the port differs from the core in $PORTDIFF lines; first:"
  diff "$WORK/state.txt" "$WORK/port.txt" | head -8 | sed 's/^/       /'
fi
echo "     port: $PORTDIFF differing"
# BOTH HALVES MUST HAVE HAPPENED BEFORE THIS CAN PASS (2026-12-25). The first run of this harness printed the
# core's half ("8 cases, 293 lines, 0 differing") and then died with "kotlinc: command not found" on the port
# half - and read as a pass with a broken tail, when the comparison it exists for never ran. A verdict produced
# by one half alone is the defect this repository keeps removing, one layer in. Both files must exist, be
# non-empty, and have the same number of lines as the reference, or there is no verdict to give.
for f in "$WORK/state.txt" "$WORK/port.txt"; do
  [ -s "$f" ] || { echo "FAIL  setters: $f is missing or empty -- one half did not run, so there is nothing to compare"; exit 1; }
done
[ "$(wc -l < "$WORK/port.txt")" = "$(wc -l < "$WORK/state.txt")" ] \
  || { echo "FAIL  setters: the port wrote $(wc -l < "$WORK/port.txt") lines against the reference's $(wc -l < "$WORK/state.txt") -- the two halves did not produce the same shape"; exit 1; }
if [ "$DIFFER" = 0 ] && [ "$PORTDIFF" = 0 ]; then
  echo "HARNESS VERDICT: PASS setters cases=$CASES lines=$LINES differ=0 portdiff=0"
else
  echo "HARNESS VERDICT: FAIL setters cases=$CASES lines=$LINES differ=$DIFFER portdiff=$PORTDIFF"
  exit 1
fi
