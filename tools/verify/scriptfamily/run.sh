#!/usr/bin/env bash
# OUR KOTLIN SCRIPT-FAMILY FALLBACK AGAINST AUTOTTS'S OWN, over every code point.
#
#   tools/verify/scriptfamily/run.sh [extra-language-set ...]
#
# THE TWO SIDES, IN ONE SENTENCE: our Families.kt (with the generated table it
# reads, FamiliesData.kt, both under app/src/main/java/com/sachinbaria/easyvoice)
# against AutoTTS's com/vnspeak/autotts/a.java, pinned at AutoTTS 5.7.7.26 --
# autotts_reference/v5.7.7.26/decompiled_java/com/vnspeak/autotts/a.java, its
# sha256 in reference/PIN.
#
# WHAT IS COMPARED, AND WHY IT IS OURS. a.e(cp, n.f) is what clsCLD2.d falls back
# to whenever the detector's answer is not an enabled language, so in auto and
# Google mode it picks the voice more often than the detector itself does. The
# Kotlin port is what ships; the C++ core it was ported from is going away, so
# this harness measures the port and the port only. It is NOT the port against
# itself: the reference is compiled Java taken from AutoTTS's APK, and the table
# the port reads is checked against that Java's own data every run (lift.py).
#
# Two comparisons, over all 1,114,112 code points each:
#   filtered    the resolved language, for every language set below
#   unfiltered  the whole family -- primary AND members IN ITERATION ORDER
#
# Iteration order is part of the behaviour: a.f and clsCLD2.d walk the member set
# and take the first enabled one, so a different HashSet order is a different
# voice.
#
# THE TRAP THIS SCRIPT AVOIDS. Android's libcore keeps the classic
# HashSet(Collection) constructor,
#     map = new HashMap<>(Math.max((int)(c.size()/.75f) + 1, 16));
# while JDK 19 replaced it with HashMap.newHashMap(c.size()). For a 12-element
# family that is table 32 on Android and 16 on JDK 19+, and the orders differ --
# which is exactly what these two comparisons measure. java/ScriptFam.java
# therefore routes every such construction through its own androidSet() helper.
# ANY future Java harness that compares collection order must do the same.
#
# THE REFERENCE IS PINNED AND NEVER SKIPPED. reference/PIN holds the sha256 of the
# decompile and of the transcription; both are checked before anything is built,
# and a missing file, an edited file or a re-decompiled APK fails the harness with
# the reason. There is no path through this script that prints a green without
# having compared against AutoTTS's table.
#
#   run.sh                     the sweep and its verdict
#   EV_NEG=order               one expected value moved: the Latin family's first
#                              two members swapped in a copy of FamiliesData.kt
#                              -> must FAIL, naming the sweep and the code point
#   EV_NEG=missing             the reference is not there          -> must FAIL
#   EV_NEG=pin                 the pinned hash is wrong            -> must FAIL
#
# Needs: a JDK 17+, kotlinc (tools/bootstrap.sh --harness-tools puts it in
# tools/.cache), python3. No g++, no C++, no network.
set -euo pipefail

HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-scriptfamily
APP="$ROOT/app/src/main/java/com/sachinbaria/easyvoice"
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
PIN="$HERE/reference/PIN"
NEG=${EV_NEG:-}
CPS=1114112

# THE DECIDED DEPARTURES, PINNED AT THE SIZE MEASURED (docs/FAMILY_DECISIONS.md
# items 1-3). The unfiltered sweep is one line per code point and does not depend
# on a language set, so its sizes are stable and a movement is a decision that has
# been undone somewhere: 200 code points where a.java votes and we do not (the Nd
# digits it maps into a family), one U+0933, and 7,986 where we answer from the
# UCD's Script property and a.java has nothing. Measured 2026-12-26 on d341bb53.
WANT_ADDED=7986
WANT_NOVOTE=200
WANT_LLA=1

SETS=(
  "en" "hi" "ar" "ru,uk" "zh,ja,ko"
  "en,es,fr,de,it,pt,nl,sv,no,da,fi,pl,cs,sk,hu,ro,tr,id,ms,vi,tl,sw,hr,sr,sl,et,lv,lt,is,ga,cy,sq,mt"
  "fa,ur,ps,sd,ku,ckb,az,ks,ug,ha,ar"
  "bn,as,mni"
  "ta,kn,te,ml,si,pa,gu,or,tcy"
  "th,lo,bo,my,km,nod,hnx,dz,shn"
  "he,yi,lad,hy,ka,am,ti,xmf"
  "dv" "mn,mnc,xal" "en,hi"
  "en,hi,ar,zh,ru,bn,ta,th,ko,ja,he,el,ka,hy,am,my,km,si,gu,pa,or,te,kn,ml,bo,lo,mn,dv"
)
SETS+=("$@")

verdict_fail() { echo "HARNESS VERDICT: FAIL scriptfamily $*"; exit 1; }

# A JDK 17+ is kotlinc's floor, and javac builds the reference on the same one.
jdk_ok() { [ -n "${1:-}" ] && [ -x "$1/bin/java" ] && "$1/bin/java" -version 2>&1 | grep -qE 'version "(1[7-9]|[2-9][0-9])'; }
JH=${JAVA_HOME:-}
if ! jdk_ok "$JH"; then
  JH=""
  for c in /workspace/jdk /workspace/jdk* "$ROOT/tools/.cache/jdk" /usr/lib/jvm/*; do jdk_ok "$c" && { JH=$c; break; }; done
fi
[ -n "$JH" ] || { echo "no JDK 17 or newer found: kotlinc refuses to run on an older one"; exit 2; }
export JAVA_HOME="$JH"
export PATH="$JH/bin:$PATH"

rm -rf "$WORK"
mkdir -p "$WORK/java" "$WORK/out"

echo "1/4  the reference: AutoTTS's a.java, and the pin that says which one"
pin_get() { sed -n "s/^$1=//p" "$PIN" 2>/dev/null | head -1; }
[ -f "$PIN" ] || verdict_fail "reference=unpinned detail=no $PIN"
REL=$(pin_get source)
WANT_DECOMPILE=$(pin_get sha256_decompile)
WANT_TRANSCRIPT=$(pin_get sha256_transcription)
[ -n "$REL" ] && [ -n "$WANT_DECOMPILE" ] && [ -n "$WANT_TRANSCRIPT" ] \
  || verdict_fail "reference=unpinned detail=$PIN does not name the source and both hashes"
SRC="$ROOT/$REL"
[ "$NEG" = missing ] && SRC="$ROOT/autotts_reference/no-such-decompile/a.java"
[ -f "$SRC" ] || verdict_fail "reference=missing path=${SRC#$ROOT/}"
GOT_DECOMPILE=$(sha256sum "$SRC" | cut -d' ' -f1)
[ "$NEG" = pin ] && GOT_DECOMPILE="0000000000000000000000000000000000000000000000000000000000000000"
[ "$GOT_DECOMPILE" = "$WANT_DECOMPILE" ] \
  || verdict_fail "reference=drifted path=$REL want=$WANT_DECOMPILE got=$GOT_DECOMPILE"
GOT_TRANSCRIPT=$(sha256sum "$HERE/java/ScriptFam.java" | cut -d' ' -f1)
[ "$GOT_TRANSCRIPT" = "$WANT_TRANSCRIPT" ] \
  || verdict_fail "reference=drifted path=tools/verify/scriptfamily/java/ScriptFam.java want=$WANT_TRANSCRIPT got=$GOT_TRANSCRIPT"
python3 "$HERE/lift.py" "$SRC" "$HERE/java/ScriptFam.java" "$WORK/out/ScriptFam.lifted.java" \
  || verdict_fail "reference=unverified detail=java/ScriptFam.java no longer carries the decompile's table"
echo "     $REL"
echo "     AutoTTS $(pin_get version), sha256 ${GOT_DECOMPILE:0:16}..., pinned in reference/PIN"

echo "2/4  building the reference (javac) and the port (kotlinc)"
cp "$HERE/java/Main.java" "$HERE/java/Fam.java" "$HERE/java/ScriptFam.java" "$WORK/java/"
(cd "$WORK/java" && javac -encoding UTF-8 -nowarn *.java) || verdict_fail "build=reference detail=javac failed"

PORT=("$APP/FamiliesData.kt" "$APP/Families.kt")
if [ "$NEG" = order ]; then
  # ONE EXPECTED VALUE MOVED. The Latin family's first two members swap places,
  # which is the order a.f and clsCLD2.d walk; nothing else about the table
  # changes, so a harness that is really reading the order has to see it.
  mkdir -p "$WORK/neg"
  python3 - "$APP/FamiliesData.kt" "$WORK/neg/FamiliesData.kt" <<'PY'
import sys
s = open(sys.argv[1], encoding="utf-8").read()
a = "en|de,no,fi,pt,lt,hr,lv,fr,hu"
assert a in s, "EV_NEG=order: the Latin family's member order is not in FamiliesData.kt any more; re-point this negative before it can prove anything"
s = s.replace(a, "en|no,de,fi,pt,lt,hr,lv,fr,hu", 1)
open(sys.argv[2], "w", encoding="utf-8").write(s)
PY
  PORT=("$WORK/neg/FamiliesData.kt" "$APP/Families.kt")
  echo "     EV_NEG=order: de and no swapped in the copy of FamiliesData.kt under test"
fi
"$KOTLINC" -Werror -include-runtime -d "$WORK/scriptfamily.jar" \
    "${PORT[@]}" "$HERE/kotlin/ScriptFamily.kt" > "$WORK/kotlinc.log" 2>&1 \
  || { cat "$WORK/kotlinc.log"; verdict_fail "build=port detail=kotlinc failed"; }
grep -vE "^(warning:|Picked up)" "$WORK/kotlinc.log" || true

# COMPILE ONLY: build both sides and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && { echo "compile only: reference and port built"; exit 0; }

echo "3/4  sweeping all $CPS code points, ${#SETS[@]} language sets plus the family sweep"
ADDED=0; NOVOTE=0; LLA=0; DIFFER=0
U_ADDED=0; U_NOVOTE=0; U_LLA=0
# check <reference.out> <ours.out> <label> [unfiltered]
check() {
  local ref=$1 ours=$2 label=$3 unf=${4:-} r a v l
  if r=$(python3 "$HERE/compare.py" "$ref" "$ours"); then :; else
    echo "     DIFFER $label"
    echo "$r" | grep -v '^ADDED ' | head -5 | sed 's/^/       /'
    DIFFER=$((DIFFER + 1))
  fi
  a=$(echo "$r" | sed -n 's/^ADDED \([0-9]*\) .*/\1/p')
  v=$(echo "$r" | sed -n 's/^ADDED [0-9]* NOVOTE \([0-9]*\) .*/\1/p')
  l=$(echo "$r" | sed -n 's/^.* LLA \([0-9]*\) BAD.*/\1/p')
  ADDED=$((ADDED + a)); NOVOTE=$((NOVOTE + v)); LLA=$((LLA + l))
  if [ -n "$unf" ]; then U_ADDED=$a; U_NOVOTE=$v; U_LLA=$l; fi
}

# A SIDE THAT DID NOT RUN IS NOT A SIDE THAT AGREED. Each sweep is checked for a
# clean exit and for exactly one line per code point before its lines are compared,
# so a jar that crashed, a JVM that refused to start or an empty file is a red with
# a reason instead of a silent diff of nothing.
run_side() { # <out file> <label> <command...>
  local out=$1 label=$2; shift 2
  if ! "$@" > "$out" 2>/dev/null; then verdict_fail "sweep=$label detail=exited non-zero"; fi
  local n; n=$(wc -l < "$out")
  [ "$n" = "$CPS" ] || verdict_fail "sweep=$label detail=$out holds $n lines, not $CPS"
}

run_side "$WORK/out/a.txt" unfiltered-reference java -cp "$WORK/java" Fam
run_side "$WORK/out/b.txt" unfiltered-port java -cp "$WORK/scriptfamily.jar" replay.ScriptFamilyKt family
check "$WORK/out/a.txt" "$WORK/out/b.txt" "unfiltered family, primary and members in iteration order" unfiltered
echo "     unfiltered: added=$U_ADDED decided-no-vote=$U_NOVOTE lla=$U_LLA"

for set in "${SETS[@]}"; do
  run_side "$WORK/out/a.txt" "reference {$set}" java -cp "$WORK/java" Main "$set"
  run_side "$WORK/out/b.txt" "port {$set}" java -cp "$WORK/scriptfamily.jar" replay.ScriptFamilyKt filtered "$set"
  check "$WORK/out/a.txt" "$WORK/out/b.txt" "filtered {$set}"
done

echo "4/4  verdict"
if [ "$U_ADDED" != "$WANT_ADDED" ] || [ "$U_NOVOTE" != "$WANT_NOVOTE" ] || [ "$U_LLA" != "$WANT_LLA" ]; then
  echo "     the unfiltered departure is pinned at added=$WANT_ADDED no-vote=$WANT_NOVOTE lla=$WANT_LLA,"
  echo "     this run measured added=$U_ADDED no-vote=$U_NOVOTE lla=$U_LLA: the decision moved"
  DIFFER=$((DIFFER + 1))
fi
if [ "$DIFFER" = 0 ]; then
  echo "HARNESS VERDICT: PASS scriptfamily sets=${#SETS[@]} cps=$CPS added=$ADDED novote=$NOVOTE lla=$LLA differ=0"
else
  echo "work kept in $WORK"
  echo "HARNESS VERDICT: FAIL scriptfamily sets=${#SETS[@]} cps=$CPS added=$ADDED novote=$NOVOTE lla=$LLA differ=$DIFFER"
  exit 1
fi
