#!/usr/bin/env bash
# FUZZING THE NATIVE CORE (2026-12-11). fuzz.cpp sends random text of every kind
# and random settings through the core's REAL JNI entry points (tools/pgo's
# driver helpers over the fake JNIEnv), built with AddressSanitizer + UBSan:
# any out-of-bounds access, use after free or undefined behaviour stops the run
# with its report; beside that every answer is checked whole (see fuzz.cpp).
#   run.sh [iterations] [seed]      default 20000 texts, seed 20261211
#   EV_NEG=utf|records breaks the core's copy on purpose (must FAIL)
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
CPP="$ROOT/app/src/main/cpp"
[ -d "$CPP/cld2_src/internal" ] || { echo "clone CLD2 into app/src/main/cpp/cld2_src first"; exit 2; }
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-fuzzcore${EV_NEG:+-$EV_NEG}
JH=${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")}
rm -rf "$WORK"; mkdir -p "$WORK/o"
CORE="$WORK/tts_engine_core.cpp"
cp "$CPP/tts_engine_core.cpp" "$CORE"
case "${EV_NEG:-}" in
  # a raw 0x00 handed to NewStringUTF again (as before newJavaString): the
  # string is cut short, and a lone byte after it is no longer Modified UTF-8
  utf)     python3 - "$CORE" <<'PY'
import re, sys
p = sys.argv[1]; s = open(p).read()
i = s.index("static jstring newJavaString(")
j = s.index("{", i)
s = s[:j+1] + "\n    if (!s.empty() && (unsigned char)s.back() >= 0x80) return env->NewStringUTF((s + std::string(1, (char)0x80)).c_str());" + s[j+1:]
open(p, "w").write(s)
PY
           ;;
  # a record that says one field more than it carries
  records) sed -i 's/size_t n = 4 + (extra ? extra->size() : 0);/size_t n = 5 + (extra ? extra->size() : 0);/' "$CORE" ;;
  "") ;;
  *) echo "unknown EV_NEG"; exit 1 ;;
esac
if [ -n "${EV_NEG:-}" ] && cmp -s "$CORE" "$CPP/tts_engine_core.cpp"; then echo "EV_NEG=$EV_NEG changed nothing"; exit 1; fi
INC="-I$CPP/cld2_src/public -I$CPP/cld2_src/internal -I$CPP"
SRCS=$(python3 "$ROOT/tools/verify/latency/sources.py" "$CPP")
for f in $SRCS; do case "$f" in */tts_engine_core.cpp) echo "$CORE" ;; *) echo "$f" ;; esac; done |
  xargs -P "$(nproc)" -I{} sh -c 'g++ -c -O1 -g -fsanitize=address,undefined -fno-sanitize=shift-base -fno-sanitize-recover=all -std=c++17 -w -Wno-narrowing -I"$0/include" -I"$0/include/linux" $1 {} -o "$2/$(basename {}).o" || exit 255' "$JH" "$INC -I$CPP" "$WORK/o"
g++ -c -O1 -g -fsanitize=address,undefined -fno-sanitize-recover=all -std=c++17 -w -I"$JH/include" -I"$JH/include/linux" -I"$ROOT/tools/pgo" "$HERE/fuzz.cpp" -o "$WORK/o/fuzz.o"
g++ -fsanitize=address,undefined "$WORK/o"/*.o -o "$WORK/fuzz"
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

# THE VERDICT LINE HAS TO BE THE LAST THING ON A RED TOO (2026-12-25). The fuzzer prints its own verdict; this used to append
# a bare "FAILED" after it, which became the last line and threw the figures away. So its stdout is captured: on a pass it is
# printed as it stands, on a red the report is printed and the fuzzer's own verdict line goes last. If the fuzzer died before
# reaching its verdict (a sanitizer abort), there is no figure to state, so the report is the last thing said and a line above
# it says why.
if ASAN_OPTIONS=detect_leaks=0:halt_on_error=1 UBSAN_OPTIONS=halt_on_error=1:print_stacktrace=1 "$WORK/fuzz" "${1:-20000}" "${2:-20261211}" > "$WORK/out.txt" 2> "$WORK/fuzz.log"; then
  cat "$WORK/out.txt"
  grep -E "BROKEN|NOT MODIFIED" "$WORK/fuzz.log" | head -5 || true
else
  grep -q '^HARNESS VERDICT:' "$WORK/out.txt" || echo "fuzzcore stopped before its own verdict: the report below is the last thing it said"
  grep -E "ERROR|SUMMARY|runtime error|#[0-5] |BROKEN|NOT MODIFIED" "$WORK/fuzz.log" | head -20
  grep '^HARNESS VERDICT:' "$WORK/out.txt" | tail -1 || true
  exit 1
fi
