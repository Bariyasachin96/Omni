#!/usr/bin/env bash
# Old core vs new core, through the real JNI entry points and the real Kotlin
# of each version (owner, 2026-10-01). See main.cpp and gen.py.
#   run.sh [old-ref]     old-ref defaults to ae274b9, the commit before
#                        processDirect took the String and answered an array
#                        and auto/Google mode went to one crossing.
set -euo pipefail
REF=${1:-ae274b9}
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
CPP="$ROOT/app/src/main/cpp"
# EV_OLDNEW_WORK NAMES THE DIRECTORY ITSELF (2026-12-24): a caller that must keep its own copy -- readers builds
# these answers for itself -- otherwise has to name "ev-verify-oldnew" to find the output, and tools/check/
# harness-workdirs.sh (rightly) will not let one harness name another's directory at all.
WORK=${EV_OLDNEW_WORK:-${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-oldnew}
# TWO RUNS OF THIS HARNESS MUST NOT SHARE ONE WORK DIRECTORY (2026-12-24, run 51610413773). The compile gate
# builds the harnesses in parallel, and tools/verify/readers builds its core answers by RUNNING this script when
# they are not on the machine yet. Both then built in /tmp/ev-verify-oldnew, and each object is made by
# `rm -f "$obj"; g++ -c -o "$obj"` -- so one run's rm landed between the other's compile and its link and the
# linker said what it said: "cannot find /tmp/ev-verify-oldnew/obj/<hash>.o". A lock, not a race: the second
# run waits, then finds the objects and the output the first one made. readers no longer shares this directory
# either (see its own note); this is the guard for every other caller that ever does.
if ! command -v flock >/dev/null 2>&1; then echo "oldnew: no flock (util-linux) to keep two runs out of $WORK" >&2; exit 2; fi
# The directory exists BEFORE the lock file does: a caller that names a directory nobody has made yet (readers)
# would otherwise die on the redirect, which is a failure with nothing to do with what this harness measures.
mkdir -p "$WORK"
exec 9>"$WORK/.lock"
flock 9
JH=${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")}
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
[ -d "$CPP/cld2_src/internal" ] || { echo "clone CLD2 into app/src/main/cpp/cld2_src first"; exit 2; }
[ -x "$KOTLINC" ] || { echo "no kotlinc at $KOTLINC (tools/bootstrap.sh)"; exit 2; }
mkdir -p "$WORK/obj" "$WORK/old"
git -C "$ROOT" show "$REF:app/src/main/cpp/tts_engine_core.cpp" > "$WORK/old/tts_engine_core.cpp"
git -C "$ROOT" show "$REF:app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt" > "$WORK/old/EasyVoiceTtsService.kt"
INC="-I$JH/include -I$JH/include/linux -I$CPP/cld2_src/public -I$CPP/cld2_src/internal -I$CPP"
compile() {
  local src=$1
  local obj="$WORK/obj/$(echo "$src" | md5sum | cut -c1-16).o"
  if [ ! -f "$obj" ] || [ "$src" -nt "$obj" ] || [ -n "$(find "$(dirname "$src")" -maxdepth 1 -name "*.h" -newer "$obj" -print -quit)" ]; then
    rm -f "$obj"
    g++ -c ${EV_CXXFLAGS:--O2} -std=c++17 -w -Wno-narrowing $INC -o "$obj" "$src" || { echo "compile failed: $src" >&2; exit 1; }
  fi
  echo "$obj"
}
cld=""; core=""
for f in $(python3 "$ROOT/tools/verify/latency/sources.py" "$CPP"); do
  case "$f" in */tts_engine_core.cpp) core="$f" ;; *) cld="$cld $(compile "$f")" ;; esac
done
newcore=$(compile "$core"); oldcore=$(compile "$WORK/old/tts_engine_core.cpp")
rm -f "$WORK/obj/main-old.o" "$WORK/obj/main-new.o"
g++ -c -O2 -std=c++17 -w -DOLD $INC -o "$WORK/obj/main-old.o" "$HERE/main.cpp" || exit 1
g++ -c -O2 -std=c++17 -w $INC -o "$WORK/obj/main-new.o" "$HERE/main.cpp" || exit 1
LINK="-L$JH/lib/server -ljvm -lpthread -Wl,-rpath,$JH/lib/server"
g++ -o "$WORK/probe-old" "$WORK/obj/main-old.o" "$oldcore" $cld $LINK
g++ -o "$WORK/probe-new" "$WORK/obj/main-new.o" "$newcore" $cld $LINK

CORPUS="$WORK/corpus.txt"
{ grep -v '^# ' "$ROOT/tools/verify/autottslog/stress.txt" | grep -v '^$'
  python3 - "$ROOT/tools/verify/segmenter/gen_cases.py" <<'PY'
import sys
src = open(sys.argv[1], encoding="utf-8").read()
g = {}
exec(src[:src.index("\nout=[]")], g)
for t in g["TEXTS"]:
    sys.stdout.write(t.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n") + "\n")
PY
  grep -v '^# ' "$HERE/extra.txt" | grep -v '^$'; } > "$CORPUS"

"$WORK/probe-old" "$CORPUS" > "$WORK/old.txt"
# EV_NEG=noold: THE OLD ARM ANSWERS NOTHING, which is what a silent fake looks like from the Driver's side. The harness
# must then refuse its verdict instead of reporting differ=0.
[ "${EV_NEG:-}" = noold ] && : > "$WORK/old.txt"
# EV_NEG=nooldchunks: THE OLD ARM ANSWERS EVERY CASE WITH NO CHUNKS, AND THE LINE COUNT IS UNCHANGED. The truncating
# negative above trips Driver.kt's line-count check and exits there, so it proves the line-count check and not the
# CANNOT SEE guard (2026-12-25, found by the integrator). A negative has to survive every check before the one under
# test: this one keeps the lines, blanks the old arm's packed field, and leaves the comparison loop and the guard as the
# only things that can notice.
if [ "${EV_NEG:-}" = nooldchunks ]; then
  awk -F'\t' 'BEGIN{OFS="\t"} /^[PQ]\t/ { if (NF>=4) $4=""; print; next } { print }' "$WORK/old.txt" > "$WORK/old.neg" && mv "$WORK/old.neg" "$WORK/old.txt"
fi
"$WORK/probe-new" "$CORPUS" > "$WORK/new.txt"
python3 "$HERE/gen.py" "$WORK/old/EasyVoiceTtsService.kt" \
  "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt" "$WORK/Check.kt" "$HERE/Driver.kt"
rm -f "$WORK/check.jar"
"$KOTLINC" -nowarn "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v '^warning' || true
[ -f "$WORK/check.jar" ] || { echo "Check.kt did not compile"; exit 1; }
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -Dstdout.encoding=UTF-8 -jar "$WORK/check.jar" "$WORK/old.txt" "$WORK/new.txt"
