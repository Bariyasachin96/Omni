#!/usr/bin/env bash
# THE FAMILY SELECTION GATE, BOTH SHAPES, AGAINST AutoTTS ITSELF (2026-12-26).
#
# WHAT THE TWO SIDES ARE, in one sentence: our app/src/main/java/com/sachinbaria/
# easyvoice/Families.kt and FamilySelection.kt, against AutoTTS 5.7.7.26's family
# table in com/vnspeak/autotts/a.java, pinned in reference/PIN.
#
# THE CORE IS NO LONGER ONE OF THEM (2026-12-26). This harness used to slice
# app/src/main/cpp/tts_engine_core.cpp with tools/verify/make_core_inc.py, compare
# the slice against reference/*.txt, and then compare the Kotlin against the same
# files. The C++ was only ever the VEHICLE: the thing under test is the Kotlin, and
# the reference is the AutoTTS table the Kotlin was written against. So the vehicle
# is gone and the reference is executed directly -- a.java is compiled (refgen.py
# makes it compile without changing what it answers) and swept over every code
# point, and the Kotlin is compared against the record.
#
# WORTH SAYING PLAINLY, because it is what the old shape got wrong: the C++ half's
# comparison was against a file that same C++ had recorded, so it could not fail,
# and the ok3 half of the Kotlin comparison was written but never compiled or run.
# Both shapes are now gated, and both are measured against a source outside the
# port. A harness that compares the port with itself prints a green it has not
# earned; this one cannot, because every answer is AutoTTS's and the record is
# re-derived from AutoTTS on every run (provenance.py).
#
# THE TWO SHAPES. detectWindowed's family fallback has two: with nothing enabled it
# calls familyLangForCp(cp, okIso3); with languages enabled it calls
# familyLangForCpFiltered(cp, enabled). The app runs the SECOND one whenever it has
# any language at all, which is always.
#   ok3       select.cpp used to dump familyLangForCp for five sets chosen to
#             separate the three outcomes (primary routable, member routable,
#             nothing routable); java/Dump.java asks a.java the same question.
#             reference/selection.txt, one line per family.
#   filtered  eighteen sets, one per script-family gate, so the family AND the gate
#             mask are exercised. reference/filtered.txt, one line per run of code
#             points that answer the same thing.
#
# THE REFERENCE CANNOT BE SKIPPED. A missing pin, a missing decompile, a sha256 that
# does not match, or a missing record is a FAILURE with a verdict line, never a
# skip: a skip that prints green claims coverage it does not have.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-familyselect
REC="$HERE/reference"
PIN="$REC/PIN"
OUT="$REC/selection.txt"
OUTF="$REC/filtered.txt"
REFSRC="$ROOT/autotts_reference/v5.7.7.26/decompiled_java/com/vnspeak/autotts/a.java"
REFAPK="$ROOT/autotts_reference/v5.7.7.26/AutoTTS_5.7.7.26.apk"
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
KOTLINC_ARGS=${KOTLINC_ARGS:--Werror}

pin() { awk -v k="$1" '$1==k {print $2; exit}' "$PIN" 2>/dev/null; }
sha() { sha256sum "$1" 2>/dev/null | cut -d' ' -f1; }
die() {
  echo "     $*"
  echo "HARNESS VERDICT: FAIL familyselect sets=0 families=0 differ=1"
  exit 1
}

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
# from -- written out here so AutoTTS is asked the same question without reading
# the port's data. NAMES18 is the same order, and it names the per-set pins in
# reference/PIN and in provenance.py; change one and change all three.
NAMES18=(latin cyrillic arabic thaana devanagari cjk greek bengali thai hangul
         kana hebrew armenian georgian ethiopic southindic seasian mongolian)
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

echo "1/6  the reference is present and is the pinned file"
[ -f "$PIN" ] || die "the pin is missing: $PIN. Without it this harness has no reference."
[ -f "$REFSRC" ] || die "THE REFERENCE IS MISSING: $REFSRC. It is committed on purpose (autotts_reference/README.md); restore it rather than running without it."
want=$(pin a.java_sha256); got=$(sha "$REFSRC")
[ -n "$want" ] || die "the pin states no a.java_sha256, so the reference cannot be checked"
[ "$want" = "$got" ] || die "the reference is not the pinned file: pinned $want, found $got. The reference moved; re-pin it deliberately (reference/PIN) or restore the file."
[ -f "$REFAPK" ] || die "the APK the decompile regenerates from is missing: $REFAPK"
want=$(pin apk_sha256); got=$(sha "$REFAPK")
[ "$want" = "$got" ] || die "the APK is not the pinned one: pinned $want, found $got"
echo "     AutoTTS $(pin version), a.java $(sha "$REFSRC" | cut -c1-16)..., APK $(sha "$REFAPK" | cut -c1-16)..."

echo "2/6  building the reference (refgen.py, then javac), a.java as AutoTTS wrote it"
rm -rf "$WORK"; mkdir -p "$WORK/src/com/vnspeak/autotts" "$WORK/classes"
python3 "$HERE/refgen.py" "$REFSRC" "$WORK/src/com/vnspeak/autotts/ScriptFam.java" \
  || die "the reference could not be made to compile; see refgen.py above"
want=$(pin ScriptFam.java_sha256); got=$(sha "$WORK/src/com/vnspeak/autotts/ScriptFam.java")
[ -n "$want" ] || die "the pin states no ScriptFam.java_sha256, so the generated reference cannot be checked"
[ "$want" = "$got" ] || die "the generated reference is not the pinned one: pinned $want, found $got. refgen.py changed what it generates; that is a reference change, not a build detail."
cp "$HERE/java/Dump.java" "$WORK/src/com/vnspeak/autotts/"

jdk_ok() { [ -n "${1:-}" ] && [ -x "$1/bin/java" ] && [ -x "$1/bin/javac" ] \
           && "$1/bin/java" -version 2>&1 | grep -qE 'version "(1[7-9]|[2-9][0-9])'; }
JH=${JAVA_HOME:-}
if ! jdk_ok "$JH"; then
  JH=""
  for c in /workspace/jdk /workspace/jdk* "$ROOT/tools/.cache/jdk" /usr/lib/jvm/*; do jdk_ok "$c" && { JH=$c; break; }; done
fi
[ -n "$JH" ] || die "no JDK 17 or newer found (javac is needed to build the reference, and kotlinc refuses an older one)"
"$JH/bin/javac" -nowarn -encoding UTF-8 -d "$WORK/classes" \
    "$WORK/src/com/vnspeak/autotts/ScriptFam.java" "$WORK/src/com/vnspeak/autotts/Dump.java" \
    > "$WORK/javac.log" 2>&1 || { cat "$WORK/javac.log"; die "the reference did not compile"; }
grep -vE "^(Note:|warning:)" "$WORK/javac.log" || true

echo "3/6  building the port (kotlinc)"
[ -x "$KOTLINC" ] || die "kotlinc not found at $KOTLINC (tools/bootstrap.sh --harness-tools)"
export JAVA_HOME="$JH"
APP="$ROOT/app/src/main/java/com/sachinbaria/easyvoice"
# SelectCheck is compiled HERE and not later, so that tools/ci/harness-compile.sh
# builds it: it was written on 2026-12-25 and then never compiled or run by
# anything, which is a half of this gate that did not exist.
"$KOTLINC" -cp "${EV_APP_CP:-.}" $KOTLINC_ARGS -include-runtime -d "$WORK/familyselect.jar" \
    "$APP/FamiliesData.kt" "$APP/Families.kt" "$APP/FamilySelection.kt" \
    "$HERE/SelectCheck.kt" "$HERE/FilteredCheck.kt" > "$WORK/kotlinc.log" 2>&1 \
    || { cat "$WORK/kotlinc.log"; die "the port half did not compile"; }
grep -vE "^(warning:|Picked up)" "$WORK/kotlinc.log" || true

# COMPILE ONLY: build both halves and stop (tools/ci/harness-compile.sh). Both, so
# a lift that no longer matches the app is caught here rather than by a person who
# wanted the harness's answer.
if [ "${EV_COMPILE_ONLY:-0}" = 1 ]; then
  echo "compile only: built the reference and $WORK/familyselect.jar"
  exit 0
fi

echo "4/6  sweeping the reference over all 1,114,112 code points"
DUMP="$WORK/selection.txt"
: > "$DUMP"
for s in "${SETS[@]}"; do
  printf '#set\t%s\n' "$s" >> "$DUMP"
  "$JH/bin/java" -Dfile.encoding=UTF-8 -cp "$WORK/classes" com.vnspeak.autotts.Dump ok3 "$s" >> "$DUMP"
done
DUMPF="$WORK/filtered.txt"
: > "$DUMPF"
for s in "${SETS18[@]}"; do
  printf '#set\t%s\n' "$s" >> "$DUMPF"
  "$JH/bin/java" -Dfile.encoding=UTF-8 -cp "$WORK/classes" com.vnspeak.autotts.Dump filtered "$s" >> "$DUMPF"
done

# THE FIGURES ARE THE RECORD'S, not the sweep's: they are coverage of the comparison
# the Kotlin actually faces. A fall means fewer sets or fewer rows were exercised.
[ -f "$OUT" ] || die "the committed ok3 reference is missing: $OUT"
[ -f "$OUTF" ] || die "the committed filtered reference is missing: $OUTF"
SETS_N=$(( $(grep -c '^#set' "$OUT" || true) + $(grep -c '^#set' "$OUTF" || true) ))
FAMILIES=$(( $(grep -vc '^#set' "$OUT" || true) + $(grep -vc '^#set' "$OUTF" || true) ))

echo "5/6  the record still says what AutoTTS says, wherever AutoTTS answers"
PROV_LOG="$WORK/provenance.log"
PROV_BAD=0
python3 "$HERE/provenance.py" "$REC" "$WORK" "$PIN" > "$PROV_LOG" 2>&1 || PROV_BAD=1
sed 's/^/     /' "$PROV_LOG"
PROV_DIFF=$(grep -c '^FAIL' "$PROV_LOG" || true)

echo "6/6  the port against the record (kotlinc, both shapes)"
# THE VERDICT IS PRINTED EVEN WHEN THE PORT DIFFERS. The Kotlin half exits 1 on a
# disagreement, and `set -e` would take the script with it before the HARNESS VERDICT
# line - a red that says nothing in the one format the runner reads. The status is
# kept and folded into the verdict below.
PORT_BAD=0
"$JH/bin/java" -Dfile.encoding=UTF-8 -cp "$WORK/familyselect.jar" replay.SelectCheckKt "$OUT" || PORT_BAD=1
"$JH/bin/java" -Dfile.encoding=UTF-8 -cp "$WORK/familyselect.jar" replay.FilteredCheckKt "$OUTF" || PORT_BAD=1

# WHAT THE RUN MEASURED, AS THE LAST LINE. sets and families are coverage - a fall
# means fewer sets or fewer rows were exercised - and differ is quality: an answer
# that changed, or a record that is no longer AutoTTS's, is red at any number above
# zero, because the selection IS what this harness exists to hold still.
DIFFER=$(( PROV_DIFF + PORT_BAD ))
if [ "$PROV_BAD" = 0 ] && [ "$PORT_BAD" = 0 ]; then
  echo "HARNESS VERDICT: PASS familyselect sets=$SETS_N families=$FAMILIES differ=0"
else
  [ "$DIFFER" = 0 ] && DIFFER=1
  echo "HARNESS VERDICT: FAIL familyselect sets=$SETS_N families=$FAMILIES differ=$DIFFER"
  exit 1
fi
