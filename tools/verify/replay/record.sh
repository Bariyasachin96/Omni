#!/usr/bin/env bash
# Record CLD2's answers for the replay corpus. Run this once per CLD2 build; the
# corpus carries the CLD2 commit and the table hashes so a stale one says so.
#   tools/verify/replay/record.sh
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
CLD2="$ROOT/app/src/main/cpp/cld2_src"
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-replay
OUT="$HERE/corpus.tsv"
rm -rf "$WORK"; mkdir -p "$WORK"

echo "1/4  CLD2 identity"
COMMIT=$(git -C "$CLD2" rev-parse HEAD 2>/dev/null || echo "unknown")
HASHES=$(cd "$CLD2" && find internal public -name '*.h' -o -name '*generated*' | sort | xargs sha256sum 2>/dev/null | sha256sum | cut -d' ' -f1)

echo "2/4  building CLD2 and the recorder"
CC=${CXX:-g++}
SRC=$(ls "$CLD2"/internal/*.cc | grep -v -E 'cld2_do_score|test|unittest')
$CC -O1 -std=c++17 -I"$CLD2/public" -I"$CLD2/internal" -I"$HERE" \
    -o "$WORK/recorder" "$HERE/recorder.cpp" $SRC 2>&1 | tail -5

echo "3/4  the corpus inputs"
python3 "$HERE/cases.py" > "$WORK/cases.txt"
echo "     $(wc -l < "$WORK/cases.txt") cases"

echo "4/4  recording"
{
    printf "# cld2-commit=%s\n# cld2-tables-sha256=%s\n# flags=0x4000 plain-text=1\n" "$COMMIT" "$HASHES"
    "$WORK/recorder" < "$WORK/cases.txt"
} > "$OUT"
echo "     $(wc -l < "$OUT") lines in $OUT"
