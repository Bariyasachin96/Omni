#!/usr/bin/env bash
# Replays an AutoTTS log through the real native core; see main.cpp.
#   run.sh <auto_tts.log>        compare with what AutoTTS spoke
#   run.sh --stress [file]       emoji and mixed-text corpus (stress.txt), no log needed
#   run.sh --onecall             processDirect's one-crossing spans == the old two-step path
set -euo pipefail
LOG=${1:-}
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
CPP="$ROOT/app/src/main/cpp"
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-autottslog
JH=${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")}
[ -d "$CPP/cld2_src/internal" ] || { echo "clone CLD2 into app/src/main/cpp/cld2_src first"; exit 2; }
ls "$JH"/lib/server/libjvm.so >/dev/null 2>&1 || { echo "no libjvm.so under $JH"; exit 2; }

INC="-I$JH/include -I$JH/include/linux -I$CPP/cld2_src/public -I$CPP/cld2_src/internal -I$CPP"
mkdir -p "$WORK/obj"
compile() {
  # TWO `local` lines, not one. `local src=$1 obj="...$src..."` expands $src
  # BEFORE the first assignment lands, so under `set -u` every compile died with
  # "src: unbound variable" -- and the run still linked, because the empty name
  # hashed to one shared object file. Silent-ish, exactly the shape the stale
  # -binary trap of 2026-09-02 had.
  local src=$1
  local obj="$WORK/obj/$(echo "$src" | md5sum | cut -c1-16).o"
  if [ ! -f "$obj" ] || [ "$src" -nt "$obj" ] || [ -n "$(find "$(dirname "$src")" -maxdepth 1 -name "*.h" -newer "$obj" -print -quit)" ]; then
    rm -f "$obj"
    g++ -c ${EV_CXXFLAGS:--O2} -std=c++17 -w -Wno-narrowing $INC -o "$obj" "$src" || {
      echo "compile failed: $src" >&2; exit 1; }
  fi
  echo "$obj"
}
if [ -z "$LOG" ]; then LOG=--stress; NO_LOG=1; fi   # see the note below: no argument is the self-contained corpus
if [ "$LOG" = "--onecall" ]; then
  # The corpus: stress.txt, plus every text the segmenter proof uses.
  mkdir -p "$WORK"; CORPUS="$WORK/onecall.txt"
  grep -v '^# ' "$HERE/stress.txt" | grep -v '^$' > "$CORPUS"
  python3 - "$ROOT/tools/verify/segmenter/gen_cases.py" >> "$CORPUS" <<'PY'
import sys
src = open(sys.argv[1], encoding="utf-8").read()
g = {}
exec(src[:src.index("\nout=[]")], g)
for t in g["TEXTS"]:
    sys.stdout.write(t.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n") + "\n")
PY
fi
if [ -n "$LOG" ]; then
  if [ "$LOG" = "--stress" ]; then
    CASES=""; STRESS=${2:-$HERE/stress.txt}
  elif [ "$LOG" != "--onecall" ]; then
    CASES="$WORK/cases.txt"; python3 "$HERE/extract.py" "$LOG" > "$CASES"
  fi
fi
objs=""
for f in $(python3 "$ROOT/tools/verify/latency/sources.py" "$CPP"); do objs="$objs $(compile "$f")"; done
g++ -c ${EV_CXXFLAGS:--O2} -std=c++17 -w $INC -o "$WORK/obj/main.o" "$HERE/main.cpp" || exit 1
g++ -o "$WORK/probe" "$WORK/obj/main.o" $objs -L"$JH/lib/server" -ljvm -lpthread -Wl,-rpath,"$JH/lib/server"
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0
# NO LOG MEANS THE MODE THAT NEEDS NO LOG (2026-12-24). This used to exit with a usage line, which made a push run
# red for an input the harness can supply itself: --stress is its own corpus. A harness with a required input and no
# way to get it is a prompt, not a check - and a set that runs it every push turns that prompt into a red nobody can
# act on. The log replay is still there for whoever has a log: pass its path.
if [ -n "${NO_LOG:-}" ]; then
  echo "no log given: running the stress corpus (the mode that needs no input), not a log replay"
fi

if [ "$LOG" = "--onecall" ]; then exec "$WORK/probe" --onecall "$CORPUS"; fi
if [ -n "$CASES" ]; then "$WORK/probe" "$CASES"; else "$WORK/probe" --stress "$STRESS"; fi
