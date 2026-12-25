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

echo "2/2  dumping the reference"
: > "$OUT"
for s in "${SETS[@]}"; do
  printf '#set\t%s\n' "$s" >> "$OUT"
  "$WORK/select" "$s" >> "$OUT"
done
echo "     $(grep -c '^#' "$OUT") sets, $(grep -vc '^#' "$OUT") family lines"
echo "     sha256 $(sha256sum "$OUT" | cut -d' ' -f1)"
