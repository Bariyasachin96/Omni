#!/usr/bin/env bash
# THE okIso3 SELECTION GATE -- the C++ side (2026-12-25).
#
# WHAT THIS IS FOR. detectWindowed's family fallback has two shapes: with nothing
# enabled it calls familyLangForCp(cp, okIso3); with languages enabled,
# familyLangForCpFiltered(cp, enabled). The filtered shape is proven over 1,806
# recorded cases and against a.java by tools/verify/scriptfamily. The ORDER the
# okIso3 shape walks is proven by scriptfamily too. WHAT NOTHING MEASURES is the
# selection itself: primary if its ISO3 is in the set, else the first member in
# order whose is, else empty.
#
# This half dumps the core's own answers, one line per family. The Kotlin half
# compares against it once the variant exists -- reference first, on purpose.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-familyselect
OUT="$HERE/reference/selection.txt"

# EACH SET IS CHOSEN TO BREAK A DIFFERENT OUTCOME, not to be a plausible language
# list:
#   en   Latin's PRIMARY is routable -> the primary path answers.
#   de   Latin's primary is not routable and "de" is a MEMBER -> first-member path.
#   hi   Devanagari's primary is routable -> primary path in a second script.
#   mr   Devanagari member, not its primary -> first-member path there.
#   xx   nothing in any family -> the empty answer, for every family.
SETS=("en" "de" "hi" "mr" "xx")

rm -rf "$WORK"; mkdir -p "$WORK" "$(dirname "$OUT")"
echo "1/2  building (g++), the core up to familyLangForCp"
python3 "$ROOT/tools/verify/make_core_inc.py" \
        --source "$ROOT/app/src/main/cpp/tts_engine_core.cpp" \
        --until familyLangForCp --out "$WORK/core2.inc" >/dev/null
cp "$HERE/cpp/select.cpp" "$WORK/"
(cd "$WORK" && g++ ${EV_CXXFLAGS:--O2} -std=c++17 -I. -o select select.cpp)

[ "${EV_COMPILE_ONLY:-0}" = 1 ] && { echo "compile only: built $WORK/select"; exit 0; }

echo "2/2  dumping, then COMPARING with the committed reference"
# A HARNESS THAT OVERWRITES ITS OWN REFERENCE CAN NEVER FAIL (2026-12-25). This wrote straight into
# reference/selection.txt, so every run re-made the file it was supposed to be measured against and the
# only things left to print were a count and a hash - a green that could not have been red. It now dumps
# into $WORK and diffs against the committed file, and EV_RECORD=1 is the one explicit way to re-record.
DUMP="$WORK/selection.txt"
: > "$DUMP"
for s in "${SETS[@]}"; do
  printf '#set\t%s\n' "$s" >> "$DUMP"
  "$WORK/select" "$s" >> "$DUMP"
done
SETS_N=$(grep -c '^#' "$DUMP" || true)
FAMILIES=$(grep -vc '^#' "$DUMP" || true)
if [ "${EV_RECORD:-0}" = 1 ]; then
  cp "$DUMP" "$OUT"
  echo "     recorded the reference: $SETS_N sets, $FAMILIES family lines"
  echo "HARNESS VERDICT: PASS familyselect recorded sets=$SETS_N families=$FAMILIES"
  exit 0
fi
DIFFER=0
if [ ! -f "$OUT" ]; then
  echo "     no committed reference at $OUT -- nothing was compared"
  DIFFER=$FAMILIES
else
  DIFFER=$(diff "$OUT" "$DUMP" | grep -c '^[<>]' || true)
  if [ "$DIFFER" != 0 ]; then
    echo "     the dump differs from the committed reference in $DIFFER lines; first:"
    diff "$OUT" "$DUMP" | head -6 | sed 's/^/       /'
  fi
fi
echo "     $SETS_N sets, $FAMILIES family lines, $DIFFER differing lines"
echo "     sha256 $(sha256sum "$DUMP" | cut -d' ' -f1)"
# WHAT THE RUN MEASURED, AS THE LAST LINE. sets and families are coverage - a fall means fewer sets or
# fewer families were exercised - and differ is quality: a family whose selection changed is red at any
# number above zero, because the selection IS what this harness exists to hold still.
if [ "$DIFFER" = 0 ]; then
  echo "HARNESS VERDICT: PASS familyselect sets=$SETS_N families=$FAMILIES differ=0"
else
  echo "HARNESS VERDICT: FAIL familyselect sets=$SETS_N families=$FAMILIES differ=$DIFFER"
  exit 1
fi
