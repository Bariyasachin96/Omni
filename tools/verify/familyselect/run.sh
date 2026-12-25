#!/usr/bin/env bash
# THE FAMILY SELECTION GATE, BOTH SHAPES (2026-12-25).
#
# WHAT THIS IS FOR. detectWindowed's family fallback has two shapes: with nothing
# enabled it calls familyLangForCp(cp, okIso3); with languages enabled it calls
# familyLangForCpFiltered(cp, enabled). The app runs the SECOND one whenever it has
# any language at all, which is always, and until now only the first was measured:
# a wrong gate or a wrong family in the filtered shape would have left this harness
# green, because the shape it tests is the one the app takes only with nothing
# enabled.
#
# BOTH HALVES ARE COMPARED AGAINST THE CORE'S OWN ANSWERS, per code point, for
# every set: select.cpp dumps familyLangForCp for five sets chosen to separate the
# three outcomes, filtered.cpp dumps familyLangForCpFiltered for eighteen sets --
# one per script-family gate -- so the family AND the gate mask are exercised.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-familyselect
OUT="$HERE/reference/selection.txt"
OUTF="$HERE/reference/filtered.txt"
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}

# EACH SET IS CHOSEN TO BREAK A DIFFERENT OUTCOME, not to be a plausible language
# list:
#   en   Latin's PRIMARY is routable -> the primary path answers.
#   de   Latin's primary is not routable and "de" is a MEMBER -> first-member path.
#   hi   Devanagari's primary is routable -> primary path in a second script.
#   mr   Devanagari member, not its primary -> first-member path there.
#   xx   nothing in any family -> the empty answer, for every family.
SETS=("en" "de" "hi" "mr" "xx")

# THE EIGHTEEN GATES, one set each: the languages whose presence opens that gate.
# A set is not a plausible language list, it is the smallest thing that makes one
# gate true, so a gate bit that is wrong in the port shows as an answer that should
# be empty and is not (or the other way round) for exactly the families that carry
# that bit. The lists are FamiliesData.GATE_LANGS, which the port derives its mask
# from -- written out here so the C++ side is asked the same question without
# reading the port's data.
SETS18=(
  "en,es,fr,de,it,pt,nl,sv,no,da,fi,pl,cs,sk,hu,ro,tr,id,ms,vi,tl,sw,hr,sr,sl,et,lv,lt,is,ga,cy,sq,mt"
  "ru,uk,be,bg,mk,sr,bs,hr,kk,ky,tg,mn,uz,tt,ba,cv,sah,ce,av,ab"
  "ar,fa,ur,ps,sd,ku,ckb,az,ks,ug,ha"
  "dv"
  "hi,mr,ne,sa,kok,mai,bh,new,awa,bho,raj,hne"
  "zh,ja,ko,vi"
  "el,grc,pnt"
  "bn,as,mni"
  "th,nod,sou,tts"
  "ko"
  "ja,ain"
  "he,yi,lad"
  "hy"
  "ka,xmf,lzz"
  "am,ti,om,aa,so,sid,wal,gez"
  "pa,gu,or,ta,te,kn,ml,si,tcy"
  "lo,hnx,bo,dz,my,shn,kar,mnw,km"
  "mn,mnc,xal"
)

rm -rf "$WORK"; mkdir -p "$WORK" "$(dirname "$OUT")"
echo "1/4  building (g++), the core up to familyLangForCp"
python3 "$ROOT/tools/verify/make_core_inc.py" \
        --source "$ROOT/app/src/main/cpp/tts_engine_core.cpp" \
        --until familyLangForCp --out "$WORK/core2.inc" >/dev/null
cp "$HERE/cpp/select.cpp" "$HERE/cpp/filtered.cpp" "$WORK/"
(cd "$WORK" && g++ ${EV_CXXFLAGS:--O2} -std=c++17 -I. -o select select.cpp)
(cd "$WORK" && g++ ${EV_CXXFLAGS:--O2} -std=c++17 -I. -o filtered filtered.cpp)

[ "${EV_COMPILE_ONLY:-0}" = 1 ] && { echo "compile only: built $WORK/select and $WORK/filtered"; exit 0; }

echo "2/4  the ok3 shape: dumping, then COMPARING with the committed reference"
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

echo "3/4  the filtered shape: eighteen gates, then the same comparison"
DUMPF="$WORK/filtered.txt"
: > "$DUMPF"
for s in "${SETS18[@]}"; do
  printf '#set\t%s\n' "$s" >> "$DUMPF"
  "$WORK/filtered" "$s" >> "$DUMPF"
done

SETS_N=$(( $(grep -c '^#' "$DUMP" || true) + $(grep -c '^#' "$DUMPF" || true) ))
FAMILIES=$(( $(grep -vc '^#' "$DUMP" || true) + $(grep -vc '^#' "$DUMPF" || true) ))
if [ "${EV_RECORD:-0}" = 1 ]; then
  cp "$DUMP" "$OUT"
  cp "$DUMPF" "$OUTF"
  echo "     recorded the references: $SETS_N sets, $FAMILIES family lines"
  echo "HARNESS VERDICT: PASS familyselect recorded sets=$SETS_N families=$FAMILIES"
  exit 0
fi
DIFFER=0
for pair in "$OUT:$DUMP" "$OUTF:$DUMPF"; do
  ref=${pair%%:*}; got=${pair##*:}
  if [ ! -f "$ref" ]; then
    echo "     no committed reference at $ref -- nothing was compared"
    DIFFER=$(( DIFFER + $(grep -vc '^#' "$got" || true) ))
    continue
  fi
  d=$(diff "$ref" "$got" | grep -c '^[<>]' || true)
  if [ "$d" != 0 ]; then
    echo "     $got differs from $ref in $d lines; first:"
    diff "$ref" "$got" | head -6 | sed 's/^/       /'
  fi
  DIFFER=$(( DIFFER + d ))
done
echo "     $SETS_N sets, $FAMILIES family lines, $DIFFER differing lines"

echo "4/4  the port, in the same format (kotlinc)"
jdk_ok() { [ -n "${1:-}" ] && [ -x "$1/bin/java" ] && "$1/bin/java" -version 2>&1 | grep -qE 'version "(1[7-9]|[2-9][0-9])'; }
JH=${JAVA_HOME:-}
if ! jdk_ok "$JH"; then
  JH=""
  for c in /workspace/jdk /workspace/jdk* "$ROOT/tools/.cache/jdk" /usr/lib/jvm/*; do jdk_ok "$c" && { JH=$c; break; }; done
fi
[ -n "$JH" ] || { echo "no JDK 17 or newer found: kotlinc refuses to run on an older one"; exit 2; }
[ -x "$KOTLINC" ] || { echo "kotlinc not found at $KOTLINC (tools/bootstrap.sh --harness-tools)"; exit 2; }
export JAVA_HOME="$JH"
APP="$ROOT/app/src/main/java/com/sachinbaria/easyvoice"
"$KOTLINC" -Werror -include-runtime -d "$WORK/familyselect.jar" \
    "$APP/FamiliesData.kt" "$APP/Families.kt" "$APP/FamilySelection.kt" \
    "$HERE/FilteredCheck.kt" > "$WORK/kotlinc.log" 2>&1 || { cat "$WORK/kotlinc.log"; exit 1; }
grep -vE "^(warning:|Picked up)" "$WORK/kotlinc.log" || true
# THE VERDICT IS PRINTED EVEN WHEN THE PORT DIFFERS. The Kotlin half exits 1 on a
# disagreement, and `set -e` would take the script with it before the HARNESS VERDICT
# line - a red that says nothing in the one format the runner reads. The status is
# kept and folded into the verdict below.
PORT_BAD=0
"$JH/bin/java" -Dfile.encoding=UTF-8 -cp "$WORK/familyselect.jar" replay.FilteredCheckKt "$DUMPF" || PORT_BAD=1

# WHAT THE RUN MEASURED, AS THE LAST LINE. sets and families are coverage - a fall means fewer sets or
# fewer families were exercised - and differ is quality: a family whose selection changed is red at any
# number above zero, because the selection IS what this harness exists to hold still.
if [ "$DIFFER" = 0 ] && [ "$PORT_BAD" = 0 ]; then
  echo "HARNESS VERDICT: PASS familyselect sets=$SETS_N families=$FAMILIES differ=0"
else
  [ "$DIFFER" = 0 ] && DIFFER=1
  echo "HARNESS VERDICT: FAIL familyselect sets=$SETS_N families=$FAMILIES differ=$DIFFER"
  exit 1
fi
