#!/usr/bin/env bash
# THE REFERENCE CORPUS FOR OLDNEW, RECORDED WHILE THE C++ STILL EXISTS (2026-12-25).
#
#   bash tools/verify/oldnew/record.sh            record, then record again and compare
#   EV_COMPILE_ONLY=1 bash tools/verify/oldnew/record.sh   build, then stop
#
# WHY. oldnew is a differential harness: it runs the same 104,640 cases through the C++ core
# and through the Kotlin port and compares the answers. The day the C++ is deleted, that
# comparison is gone - so the C++ arm's answers are recorded here, at full width, and the
# Kotlin can be held against them afterwards with no C++ in the process.
#
# WHICH ARM IS RECORDED, IN WORDS, BECAUSE IT MATTERS AND TWO OF US GOT IT WRONG ONCE: this
# records THE CORE IN THIS TREE - tts_engine_core.cpp as it stands at the commit recorded in
# the header - because that is the core the Kotlin port was written against. It is NOT
# oldnew's own reference arm, which is the core at ae274b9 (2026-10-01) and which the port is
# known to differ from in the cases oldnew's baseline calls decided departures (differ 2854,
# cutOnly 256, emojiOnly 144, onlyOldLog 10354). Recording October would hand a future reader
# a reference the port is meant to differ from, and they would either "fix" the port back to
# October or move a baseline that must not move.
# THE PROBE IS OLDNEW'S OWN NEW ARM, and it already does exactly the right thing: evDirect
# (tools/verify/evdirect.h) publishes the settings through setReadingSettings and then calls
# processDirect(text) - the tree's one-argument entry point - and the A path calls
# detectWindowOrSpans and nativeFoldAndDetect on the tree's core directly. The October arm's
# -DOLD probe cannot do this at all: detectLanguageFull no longer exists in the tree and
# processDirect no longer takes the settings inline. So the answers here come from the tree's
# own core, through the tree's own JNI surface, with the settings published the way the app
# publishes them.
#
# THE CORPUS IS REPRODUCIBLE OR IT IS NOT A CORPUS. This records twice, from the same
# build, and compares the two row files byte for byte. `recorded twice, byte-identical` is
# the only success this script reports.
#
# AND IT SAYS HOW MUCH IT RECORDED, IN NUMBERS THAT HAVE TO ADD UP. The header carries
# per-kind counts and the case count, and this script checks them against the corpus's own
# arithmetic before it writes anything: 8 language sets, 6 setting-modes, dual x quick x
# smartnumber with dual-and-quick excluded = 36 P/Q lines per text per set, and 2 x 2 = 4 A
# lines. A truncated file, a loop that broke early, a corpus that lost a section - each
# fails by name with both numbers, so "recorded everything" and "recorded nothing and said
# OK" cannot look the same.
set -euo pipefail
OLDNEW_REF=${EV_OLDNEW_REF:-ae274b9}   # named only so the manifest can say what this is NOT
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
CPP="$ROOT/app/src/main/cpp"
WORK=${EV_OLDNEW_WORK:-${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-oldnew}/record
OUT="$HERE/corpus/oldnew.corpus.gz"
MANIFEST="$HERE/corpus/MANIFEST"
JH=${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")}
[ -d "$CPP/cld2_src/internal" ] || { echo "clone CLD2 into app/src/main/cpp/cld2_src first (tools/ci/clone-cld2.sh)"; exit 2; }
mkdir -p "$WORK/obj" "$WORK/old" "$(dirname "$OUT")"

# ---- 1. the corpus: the same text list oldnew runs, built the same way ---------------
echo "1/5  corpus"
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
texts=$(grep -c . "$CORPUS")
[ "$texts" -gt 0 ] || { echo "the corpus is empty: nothing would be recorded"; exit 1; }

# ---- 2. the reference arm: the C++ core at the pinned commit --------------------------
echo "2/5  the core in this tree (the one the port was written against)"
CORE="$CPP/tts_engine_core.cpp"
[ -f "$CORE" ] || { echo "no $CORE: nothing to record a reference from"; exit 1; }
INC="-I$JH/include -I$JH/include/linux -I$CPP/cld2_src/public -I$CPP/cld2_src/internal -I$CPP"
compile() {
  local src=$1; shift
  local obj="$WORK/obj/$(echo "$src$*" | md5sum | cut -c1-16).o"
  if [ ! -f "$obj" ] || [ "$src" -nt "$obj" ]; then
    rm -f "$obj"
    g++ -c ${EV_CXXFLAGS:--O2} -std=c++17 -w -Wno-narrowing $INC "$@" -o "$obj" "$src" \
      || { echo "compile failed: $src" >&2; exit 1; }
  fi
  echo "$obj"
}
cld=""
for f in $(python3 "$ROOT/tools/verify/latency/sources.py" "$CPP"); do
  case "$f" in */tts_engine_core.cpp) continue ;; esac
  cld="$cld $(compile "$f")"
done
oldcore=$(compile "$CORE")
treecore_main=$(compile "$HERE/main.cpp")
LINK="-L$JH/lib/server -ljvm -lpthread -Wl,-rpath,$JH/lib/server"
g++ -o "$WORK/probe-tree" "$treecore_main" $oldcore $cld $LINK
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && { echo "compile only: built $WORK/probe-tree"; exit 0; }

# ---- 3. record, twice ----------------------------------------------------------------
echo "3/5  record (the reference arm's answers)"
"$WORK/probe-tree" "$CORPUS" > "$WORK/rows-1.txt"
"$WORK/probe-tree" "$CORPUS" > "$WORK/rows-2.txt"
if ! cmp -s "$WORK/rows-1.txt" "$WORK/rows-2.txt"; then
    echo "THE TWO RECORDINGS DIFFER: a corpus that changes between runs pins nothing" >&2
    exit 1
fi
ROWS="$WORK/rows-1.txt"

# ---- 4. the arithmetic, before anything is written ------------------------------------
echo "4/5  the counts have to add up"
count() { grep -c "^$1" "$ROWS" || true; }
T=$(count T); P=$(count P); Q=$(count Q); A=$(count A)
sets=8; pq_per_text=$(( sets * 36 )); a_per_text=$(( sets * 4 )); t_per_text=$sets
want_T=$(( texts * t_per_text )); want_PQ=$(( texts * pq_per_text )); want_A=$(( texts * a_per_text ))
want_cases=$(( want_PQ + want_A ))
bad=0
zero() { [ "$1" -gt 0 ] || { echo "FAIL  $2 is ZERO: this recording contains no $2 at all" >&2; bad=1; }; }
zero "$T" "T lines"; zero "$P" "P lines"; zero "$Q" "Q lines"; zero "$A" "A lines"
same() { [ "$1" = "$2" ] || { echo "FAIL  $3: recorded $1, the corpus says $2" >&2; bad=1; }; }
same "$T" "$want_T" "T lines (texts x sets)"
same "$((P + Q))" "$want_PQ" "P+Q lines (texts x sets x 36)"
same "$A" "$want_A" "A lines (texts x sets x 4)"
cases=$(awk -F'\t' '/^[PQ]\t/ {print $2} /^A\t/ {print $2}' "$ROWS" | sort -un | wc -l)
same "$cases" "$want_cases" "distinct cases"
[ "$bad" = 0 ] || { echo "NOT WRITTEN: the counts above do not add up, so nothing was written to $OUT" >&2; exit 1; }

# ---- 5. the file: a pinned header, then the reference arm's own lines ------------------
echo "5/5  write $OUT"
raw="$WORK/oldnew.corpus"
{
  echo "@format	1"
  echo "@arm	tree-core - the C++ core in this tree, the core the Kotlin port was written against; NOT oldnew's $OLDNEW_REF reference arm, which the port is known to differ from"
  echo "@iso-map	published - the app's two-letter to three-letter mapping (setIsoMap), as the service publishes it at startup; without it the core's advanced-detection gate rejects every two-letter answer and the corpus is a state the phone is never in (2026-12-26)"
  echo "@cld2-commit	$(git -C "$CPP/cld2_src" rev-parse HEAD)"
  for f in $(cd "$CPP/cld2_src" && ls public/*.h internal/*.cc | sort); do
    echo "@cld2-source	$f	$(sha256sum "$CPP/cld2_src/$f" | cut -d' ' -f1)"
  done
  echo "@app-commit	$(git -C "$ROOT" rev-parse HEAD)"
  echo "@core	tts_engine_core.cpp	$(sha256sum "$CORE" | cut -d' ' -f1)"
  echo "@not-oldnew-ref	$OLDNEW_REF"
  echo "@recorder	$(sha256sum "$HERE/record.sh" | cut -d' ' -f1)"
  echo "@corpus	$(sha256sum "$CORPUS" | cut -d' ' -f1)"
  echo "@texts	$texts"
  echo "@sets	$sets"
  echo "@count	T	$T"
  echo "@count	P	$P"
  echo "@count	Q	$Q"
  echo "@count	A	$A"
  echo "@cases	$cases"
  cat "$ROWS"
} > "$raw"
gzip -n -9 -c "$raw" > "$OUT"
{
  echo "# THE OLDNEW CORPUS OF THE TREE CORE, AND WHAT IS IN IT. Regenerate with tools/verify/oldnew/record.sh;"
  echo "# do not edit. The .gz is a gzip of this manifest's rows, header first, then the tree core's lines."
  echo "arm	tree-core (the C++ core in this tree at the app commit below; NOT oldnew's $OLDNEW_REF reference arm)"
  echo "app-commit	$(git -C "$ROOT" rev-parse HEAD)"
  echo "iso-map	published - the app's two-letter to three-letter mapping, as the service publishes it at startup (see main.cpp's setIsoMap call)"
  echo "cld2-commit	$(git -C "$CPP/cld2_src" rev-parse HEAD)"
  echo "texts	$texts"
  echo "sets	$sets"
  echo "lines	T=$T P=$P Q=$Q A=$A"
  echo "cases	$cases"
  echo "raw-bytes	$(wc -c < "$raw")"
  echo "gz-bytes	$(wc -c < "$OUT")"
  echo "rows-bytes	$(wc -c < "$ROWS")"
  echo "rows-sha256	$(sha256sum "$ROWS" | cut -d' ' -f1)"
  echo "raw-sha256	$(sha256sum "$raw" | cut -d' ' -f1)"
  echo "gz-sha256	$(sha256sum "$OUT" | cut -d' ' -f1)"
  echo "recorded-twice	byte-identical"
} > "$MANIFEST"
echo "recorded twice, byte-identical: $texts texts, $sets sets, T=$T P=$P Q=$Q A=$A, $cases cases"
echo "wrote $OUT ($(wc -c < "$OUT") bytes gzipped, $(wc -c < "$raw") raw) and $MANIFEST"
