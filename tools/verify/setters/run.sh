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

echo "1/3  the fake JNI's throw slot (g++)"
g++ -std=c++17 -O1 -I"$ROOT/tools/pgo" -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" \
    -o "$WORK/throwcheck" "$HERE/cpp/throwcheck.cpp"
"$WORK/throwcheck"

# A HARNESS THAT CANNOT FAIL IS NOT A HARNESS (2026-12-25). EV_NEG breaks the slot
# on purpose -- the class assignment is removed -- and requires the same check to
# report exactly three failures. Without it the slot's proof is a claim that it
# would have failed if it were wrong.
if [ "${EV_NEG:-0}" = 1 ]; then
  echo "2/3  EV_NEG: the same check with ThrowNew's class assignment removed"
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

echo "3/3  the four setters' state, from the core"
python3 "$ROOT/tools/verify/latency/sources.py" "$CPP" | grep -v tts_engine_core > "$WORK/sources.txt"
xargs -P 8 -I{} sh -c "g++ -std=c++17 -O1 -w -c {} -o $WORK/obj/\$(basename {}).o $INC" < "$WORK/sources.txt"
g++ -std=c++17 -O1 -c "$HERE/cpp/dump.cpp" -o "$WORK/obj/dump.o" $INC
OBJS=$(ls "$WORK"/obj/*.o | grep -v '/dump.o' | tr '\n' ' ')
g++ -std=c++17 -O1 -o "$WORK/dump" "$WORK/obj/dump.o" $OBJS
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
if [ "$DIFFER" = 0 ]; then
  echo "HARNESS VERDICT: PASS setters cases=$CASES lines=$LINES differ=0"
else
  echo "HARNESS VERDICT: FAIL setters cases=$CASES lines=$LINES differ=$DIFFER"
  exit 1
fi
