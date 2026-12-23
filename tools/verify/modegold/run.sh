#!/usr/bin/env bash
# THE MODE GOLDEN (J-29, 2026-12-23). The segmenter harness proves segmentation;
# nothing proved what each mode then does with the chunks. This captures, for a
# fixed corpus, what buildMixChunks produces for dual, mix and multilingual, and
# for every chunk what each mode int (0..5) makes of its language: the resolved
# language, the engine configured for it, whether the setup has an engine, and
# whether the app in front routes it to a voice of its own.
#
#   run.sh              compare the working tree against golden.tsv
#   run.sh <ref>        compare <ref> against golden.tsv
#   run.sh --update     regenerate golden.tsv from the working tree
#
# EV_NEG=chunktype|noengine|noroute breaks one decision, and the run must then
# fail naming the mode and the text.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
UPDATE=0
if [ "${1:-}" = "--update" ]; then UPDATE=1; shift; fi
REF=${1:-}
CPP=app/src/main/cpp/tts_engine_core.cpp
SVC=app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-modegold${EV_NEG:+-$EV_NEG}
rm -rf "$WORK"; mkdir -p "$WORK"
if [ -n "$REF" ]; then
  git -C "$ROOT" show "$REF:$CPP" > "$WORK/core.cpp"
  git -C "$ROOT" show "$REF:$SVC" > "$WORK/svc.kt"
  # the slice includes the headers beside the core (J-48's smart-number cache, the
  # Unicode tables); take the ref's own, so the slice is the ref's source whole
  for h in $(git -C "$ROOT" ls-tree --name-only "$REF" app/src/main/cpp/ | grep '\.h$'); do
    git -C "$ROOT" show "$REF:$h" > "$WORK/$(basename "$h")"
  done
else
  cp "$ROOT/$CPP" "$WORK/core.cpp"; cp "$ROOT/$SVC" "$WORK/svc.kt"
  cp "$ROOT"/app/src/main/cpp/*.h "$WORK/"
fi
python3 "$ROOT/tools/verify/make_core_inc.py" --source "$WORK/core.cpp" --until buildMixChunks --out "$WORK/core.inc" >/dev/null
# NEGATIVES, one per kind of decision: a chunk boundary/type (C++), and a language
# decision (Kotlin).
neg_inc() { grep -qF "$1" "$WORK/core.inc" || { echo "EV_NEG=$EV_NEG: pattern not found"; exit 2; }; sed -i "s/$2/$3/" "$WORK/core.inc"; }
case "${EV_NEG:-}" in
  "") ;;
  chunktype) neg_inc 'segs[segPos].type = (typeMode == 0) ? surroundingType(segPos) : typeMode;' 'surroundingType(segPos) : typeMode;' 'surroundingType(segPos) : 0;' ;;
  *) ;;
esac
cp "$HERE/modegold.cpp" "$WORK/"
(cd "$WORK" && g++ ${EV_CXXFLAGS:--O1} -std=c++17 -I. -o modegold modegold.cpp)
python3 "$HERE/gen.py" "$WORK/svc.kt" "$HERE/Decision.kt" "$WORK/Decision.kt"
"$KOTLINC" -nowarn "$WORK/Decision.kt" -include-runtime -d "$WORK/decision.jar" 2>&1 | grep -v -e '^warning' -e '^Picked up' || true
[ -f "$WORK/decision.jar" ] || { echo "did not compile"; exit 1; }
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0
"$WORK/modegold" < "$HERE/corpus.tsv" > "$WORK/chunks.tsv"
java -Dfile.encoding=UTF-8 -jar "$WORK/decision.jar" < "$WORK/chunks.tsv" > "$WORK/out.tsv"
if [ "$UPDATE" = "1" ]; then
  cp "$WORK/out.tsv" "$HERE/golden.tsv"
  echo "golden.tsv written: $(wc -l < "$HERE/golden.tsv") lines"
  exit 0
fi
[ -f "$HERE/golden.tsv" ] || { echo "no golden.tsv -- run with --update"; exit 1; }
if diff -u "$HERE/golden.tsv" "$WORK/out.tsv" > "$WORK/diff.txt"; then
  echo "PASS: $(wc -l < "$HERE/golden.tsv") golden lines unchanged"
else
  # Report the mode and the text, not a line number: that is what a reader needs.
  echo "FAIL: the decisions changed"
  grep -E '^[-+]' "$WORK/diff.txt" | grep -v '^[-+][-+]' | sed 's/^\(.\)/\1 /' | head -40
  echo "  ($(grep -c '^-' "$WORK/diff.txt") golden lines lost, $(grep -c '^+' "$WORK/diff.txt") gained)"
  exit 1
fi
