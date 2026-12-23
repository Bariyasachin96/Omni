#!/usr/bin/env bash
# THE RECORDER AND ITS CORPUS (2026-12-23).
#
#   tools/verify/replay/record.sh            record, then record again and diff
#   EV_COMPILE_ONLY=1 tools/verify/replay/record.sh   build, then stop
#
# WHAT THIS IS FOR. Eleven span functions in the native core are the last thing
# between the app and a Kotlin detector, and every one of them asks CLD2. A
# Kotlin port of them cannot be checked against CLD2 on a JVM, so CLD2's answers
# are recorded once, here, with the exact bytes and hint that produced them.
# After that the port can be run against recorded answers with no CLD2 in the
# process, and the eleven functions can be proven one at a time.
#
# THE CORPUS IS REPRODUCIBLE OR IT IS NOT A CORPUS. This records twice, from two
# fresh builds of the recorder, and diffs the two files byte for byte. A corpus
# that changes between runs cannot pin anything, and a green tick over one would
# be worse than no harness at all. `recorded twice, byte-identical` is the only
# success this script reports.
#
# THE HEADER IS THE PIN. The corpus carries the CLD2 commit it was recorded
# from, a hash of every CLD2 source compiled into it (public headers and the
# generated tables alike), the app commit, and a hash of the recorder itself. A
# corpus recorded from a different CLD2 can therefore never be mistaken for this
# one: replay_check compares the header against the tree it is run in and says
# so by name.
#
# Needs: g++, python3, a JDK (for jni.h), and the CLD2 clone
# (tools/ci/clone-cld2.sh). No network, no device, no APK.
set -euo pipefail

HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
CPP="$ROOT/app/src/main/cpp"
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-replay
OUT="$HERE/corpus/replay.corpus"
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
JH=${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v javac 2>/dev/null || echo /tmp/jdk/bin/javac)")")")}

[ -d "$CPP/cld2_src/internal" ] || { echo "clone CLD2 into app/src/main/cpp/cld2_src first (tools/ci/clone-cld2.sh)"; exit 2; }

mkdir -p "$WORK/obj" "$WORK/corpus" "$(dirname "$OUT")"

# ---- 1. the cases ---------------------------------------------------------
echo "1/5  cases"
python3 "$HERE/cases.py" "$ROOT" > "$WORK/cases.tsv"

# ---- 2. the core copy: the app's own code, with only the CLD2 boundary renamed
echo "2/5  core copy (the CLD2 boundary renamed to Replay::)"
python3 "$HERE/mkcopy.py" "$CPP/tts_engine_core.cpp" "$HERE/expose.inc" "$WORK/core_record.cpp"

# ---- 3. build -------------------------------------------------------------
echo "3/5  build (CLD2 + the core copy + the recorder)"
INC="-I$JH/include -I$JH/include/linux -I$ROOT/tools/pgo -I$CPP/cld2_src/public -I$CPP/cld2_src/internal -I$CPP -I$HERE"
CXXFLAGS=${EV_CXXFLAGS:--O1}

FAILED=0
compile() {  # compile <src> <extra-flags...> -> echoes the object path
  local src=$1; shift
  local obj="$WORK/obj/$(echo "$src$*" | md5sum | cut -c1-16).o"
  if [ ! -f "$obj" ] || [ "$src" -nt "$obj" ]; then
    rm -f "$obj"
    g++ -c $CXXFLAGS -std=c++17 -w -Wno-narrowing $INC "$@" -o "$obj" "$src" \
      || { echo "compile failed: $src" >&2; FAILED=1; return 1; }
  fi
  echo "$obj"
}

objs=""
for f in $(python3 "$ROOT/tools/verify/latency/sources.py" "$CPP"); do
  [ "$f" = "$CPP/tts_engine_core.cpp" ] && f="$WORK/core_record.cpp"
  objs="$objs $(compile "$f")"
done
objs="$objs $(compile "$HERE/replay_shim_record.cpp")"
objs="$objs $(compile "$HERE/recorder.cpp")"
[ "$FAILED" = 0 ] || { echo "build failed"; exit 1; }
g++ -o "$WORK/recorder" $objs -lpthread

[ "${EV_COMPILE_ONLY:-0}" = 1 ] && { echo "compile only: built $WORK/recorder"; exit 0; }

# ---- 4. the header: what this corpus was recorded from --------------------
echo "4/5  header"
header="$WORK/corpus/header.txt"
{
  echo "@format	1"
  echo "@cld2-commit	$(git -C "$CPP/cld2_src" rev-parse HEAD)"
  for f in $(cd "$CPP/cld2_src" && ls public/*.h internal/*.cc | sort); do
    echo "@cld2-source	$f	$(sha256sum "$CPP/cld2_src/$f" | cut -d' ' -f1)"
  done
  echo "@app-commit	$(git -C "$ROOT" rev-parse HEAD)"
  echo "@recorder	$(cat "$HERE/recorder.cpp" "$HERE/expose.inc" "$HERE/replay_shim.h" "$HERE/replay_shim_record.cpp" "$HERE/cases.py" | sha256sum | cut -d' ' -f1)"
} > "$header"

# ---- 5. record twice, and diff -------------------------------------------
echo "5/5  recording twice"
"$WORK/recorder" "$WORK/cases.tsv" "$header" > "$WORK/corpus/a.corpus"
"$WORK/recorder" "$WORK/cases.tsv" "$header" > "$WORK/corpus/b.corpus"
if ! cmp -s "$WORK/corpus/a.corpus" "$WORK/corpus/b.corpus"; then
  echo "FAILED: the two recordings differ -- this corpus is not reproducible"
  cmp "$WORK/corpus/a.corpus" "$WORK/corpus/b.corpus" | head -3
  exit 1
fi

cp "$WORK/corpus/a.corpus" "$OUT"
cases=$(grep -c '^case	' "$OUT" || true)
calls=$(grep -c '^call	' "$OUT" || true)
fns=$(grep -c '^fn	' "$OUT" || true)
scripts=$(grep -c '^@lang	' "$OUT" || true)
echo "     recorded twice, byte-identical"
echo "     corpus: $cases cases, $calls CLD2 answers, $fns function records, $scripts languages"
echo "     sha256 $(sha256sum "$OUT" | cut -d' ' -f1)"
echo "     $OUT"
