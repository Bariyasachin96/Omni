#!/usr/bin/env bash
# THE REFERENCE FOR AUTOTTSLOG, RECORDED WHILE THE C++ STILL EXISTS (2026-12-26).
#
#   bash tools/verify/autottslog/record.sh            record, then record again and compare
#   EV_COMPILE_ONLY=1 bash tools/verify/autottslog/record.sh   build, then stop
#
# WHY. run.sh tests our Kotlin port against a reference, and the reference it used to have was the C++
# core itself: it linked tts_engine_core.cpp and compared what came out. That core is about to be
# deleted, so the core's answers for stress.txt are recorded here, at full width, and committed. After
# the deletion run.sh holds the port against this file and needs no C++ at all - the same move
# tools/verify/oldnewreplay makes with oldnew's corpus, for the same reason.
#
# WHICH ARM IS RECORDED, IN WORDS, BECAUSE IT MATTERS: THE CORE IN THIS TREE, at the commit in the
# manifest - the core the Kotlin port was written against and the one the harness used to link. Not
# AutoTTS's Java and not an older core. The recorder's path is main.cpp's ours() moved into record.cpp
# (processDirect, then nativeFoldAndDetect on every type 0/1/2 chunk, then languageForDetectedRun's
# rule), so the recording is the answer the harness compared before it was re-pointed.
#
# THE RECORDING IS REPRODUCIBLE OR IT IS NOT A REFERENCE. This records twice from the same build and
# compares the two row files byte for byte; `recorded twice, byte-identical` is the only success it
# reports. The counts have to add up before anything is written: one T line per text in stress.txt, at
# least one C line, every C line a 3-field row with a three-letter language.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
CPP="$ROOT/app/src/main/cpp"
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-autottslog/record
OUT="$HERE/corpus/stress.core.tsv"
MANIFEST="$HERE/corpus/MANIFEST"
TEXTS="$HERE/stress.txt"
JH=${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")}
[ -d "$CPP/cld2_src/internal" ] || { echo "clone CLD2 into app/src/main/cpp/cld2_src first (tools/ci/clone-cld2.sh)"; exit 2; }
ls "$JH"/lib/server/libjvm.so >/dev/null 2>&1 || { echo "no libjvm.so under $JH"; exit 2; }
mkdir -p "$WORK/obj" "$(dirname "$OUT")"

echo "1/5  the corpus of texts"
texts=$(grep -v '^# ' "$TEXTS" | grep -vc '^$' || true)
[ "$texts" -gt 0 ] || { echo "the corpus is empty: nothing would be recorded"; exit 1; }

echo "2/5  the core in this tree"
INC="-I$JH/include -I$JH/include/linux -I$CPP/cld2_src/public -I$CPP/cld2_src/internal -I$CPP"
compile() {
  local src=$1
  local obj="$WORK/obj/$(echo "$src" | md5sum | cut -c1-16).o"
  if [ ! -f "$obj" ] || [ "$src" -nt "$obj" ]; then
    rm -f "$obj"
    g++ -c ${EV_CXXFLAGS:--O2} -std=c++17 -w -Wno-narrowing $INC -o "$obj" "$src" \
      || { echo "compile failed: $src" >&2; exit 1; }
  fi
  echo "$obj"
}
objs=""
for f in $(python3 "$ROOT/tools/verify/latency/sources.py" "$CPP"); do objs="$objs $(compile "$f")"; done
g++ -c ${EV_CXXFLAGS:--O2} -std=c++17 -w $INC -o "$WORK/obj/record.o" "$HERE/record.cpp" || exit 1
g++ -o "$WORK/probe" "$WORK/obj/record.o" $objs -L"$JH/lib/server" -ljvm -lpthread -Wl,-rpath,"$JH/lib/server"
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && { echo "compile only: built $WORK/probe"; exit 0; }

echo "3/5  record, twice"
"$WORK/probe" "$TEXTS" > "$WORK/rows-1.tsv"
"$WORK/probe" "$TEXTS" > "$WORK/rows-2.tsv"
if ! cmp -s "$WORK/rows-1.tsv" "$WORK/rows-2.tsv"; then
    echo "THE TWO RECORDINGS DIFFER: a reference that changes between runs pins nothing" >&2
    exit 1
fi
ROWS="$WORK/rows-1.tsv"

echo "4/5  the counts have to add up"
T=$(grep -c '^T	' "$ROWS" || true)
C=$(grep -c '^C	' "$ROWS" || true)
bad=0
[ "$T" = "$texts" ] || { echo "FAIL  T lines: recorded $T, stress.txt has $texts texts" >&2; bad=1; }
[ "$C" -gt 0 ] || { echo "FAIL  C lines are ZERO: the recording holds no chunks at all" >&2; bad=1; }
awk -F'\t' '/^C\t/ && (NF != 3 || length($2) != 3) { print "FAIL  a C row is not <lang>\\t<text> with a three-letter language: " $0; bad = 1 }
             END { exit bad }' "$ROWS" || bad=1
[ "$bad" = 0 ] || { echo "NOT WRITTEN: the counts above do not add up, so nothing was written to $OUT" >&2; exit 1; }

echo "5/5  write $OUT"
{
  echo "# WHAT THE C++ CORE ANSWERED FOR stress.txt, recorded before the core was deleted (2026-12-26)."
  echo "# The reference tools/verify/autottslog/run.sh holds the Kotlin port against; regenerate with"
  echo "# tools/verify/autottslog/record.sh while the core still exists, and see corpus/MANIFEST for the"
  echo "# commit and the hashes. T is a text, C is one chunk of the answer (language, text); \\\\ \\t \\n \\0."
  cat "$ROWS"
} > "$OUT"
{
  echo "# THE AUTOTTSLOG REFERENCE, AND WHAT IS IN IT. Regenerate with tools/verify/autottslog/record.sh;"
  echo "# do not edit. The .tsv is these rows' subject: T (a text) and C (one chunk) lines, header first."
  echo "arm	tree-core (the C++ core in this tree at the app commit below, the core the Kotlin port was written against)"
  echo "app-commit	$(git -C "$ROOT" rev-parse HEAD)"
  # THE CORE IS GONE (2026-12-28): this row recorded the hash of the file the reference was made from. It is
  # written only when the file is there, so a re-record against a tree without it does not print a hash of
  # nothing.
  [ -f "$CPP/tts_engine_core.cpp" ] && echo "core	tts_engine_core.cpp	$(sha256sum "$CPP/tts_engine_core.cpp" | cut -d' ' -f1)" || true
  echo "cld2-commit	$(git -C "$CPP/cld2_src" rev-parse HEAD)"
  echo "texts	$T"
  echo "chunks	$C"
  echo "rows-bytes	$(wc -c < "$ROWS")"
  echo "rows-sha256	$(sha256sum "$ROWS" | cut -d' ' -f1)"
  echo "file-sha256	$(sha256sum "$OUT" | cut -d' ' -f1)"
  echo "recorder	record.sh $(sha256sum "$HERE/record.sh" | cut -d' ' -f1) record.cpp $(sha256sum "$HERE/record.cpp" | cut -d' ' -f1)"
  echo "recorded-twice	byte-identical"
} > "$MANIFEST"
echo "recorded twice, byte-identical: $T texts, $C chunks"
echo "wrote $OUT ($(wc -c < "$OUT") bytes) and $MANIFEST"
