#!/usr/bin/env bash
# THE CORE'S OWN CHUNK LISTS, so the port's sentence walk can be judged alone.
#
#   tools/verify/portreplay/native-chunks.sh [out.tsv]
#
# sentenceEndBetween is asked about pairs of chunks, and the chunks are built by
# buildMixChunks. If the port's chunker and the core's disagree on a text, the
# window reports a difference in the sentence walk that is not one -- which is
# exactly what it did on 14 of the 1,752 cases the first time it ran. This
# builds the core's buildMixChunks out of app/src and writes its chunk list for
# every case, so the window can be given the same chunks the corpus was recorded
# with:
#
#   EV_CHUNKS=<out.tsv> tools/verify/portreplay/run.sh
#
# Needs g++, python3 and the CLD2 sources the core includes (tools/ci/clone-cld2.sh),
# exactly as tools/verify/segmenter/run.sh does. No libcld2 is linked: chunking
# asks CLD2 nothing.
set -euo pipefail

HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
CPP="$ROOT/app/src/main/cpp"
CORPUS=${CORPUS:-$ROOT/tools/verify/replay/corpus/replay.corpus}
OUT=${1:-${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-portreplay-chunks/chunks.tsv}
WORK=$(dirname "$OUT")
mkdir -p "$WORK"

[ -d "$CPP/cld2_src/internal" ] || { echo "clone CLD2 into app/src/main/cpp/cld2_src first (tools/ci/clone-cld2.sh)"; exit 2; }
[ -f "$CORPUS" ] || { echo "no corpus at $CORPUS"; exit 2; }

echo "1/2  slicing buildMixChunks out of the core (python3)"
python3 "$ROOT/tools/verify/make_core_inc.py" --source "$CPP/tts_engine_core.cpp" \
    --until buildMixChunks --out "$WORK/core.inc" >/dev/null
cp "$CPP"/*.h "$WORK/"
cp "$HERE/chunkdump.cpp" "$WORK/"

echo "2/2  building it (g++) and writing every case's chunk list"
(cd "$WORK" && g++ ${EV_CXXFLAGS:--O1} -std=c++17 -I. \
    -I"$CPP/cld2_src/public" -I"$CPP/cld2_src/internal" -o chunkdump chunkdump.cpp)
"$WORK/chunkdump" "$CORPUS" > "$OUT"
echo "$(grep -c '^chunk' "$OUT") chunks for $(grep -c '^case	' "$CORPUS") cases -> $OUT"
