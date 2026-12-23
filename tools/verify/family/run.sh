#!/usr/bin/env bash
# The Kotlin script-family answer against AutoTTS's own a.java, over every code
# point, for every language set below.
#
#   tools/verify/family/run.sh [extra-language-set ...]
#
# WHAT IS COMPARED. a.java answers "given this code point and these enabled
# languages, which language is it?" - the fallback that picks the voice whenever
# the detector's answer is not enabled. FamiliesData is generated from a.java's
# own answers (this script dumps them and then checks the checked-in table
# against the fresh dump, so the table cannot drift from the reference), and the
# Kotlin side does the rest. Byte-identical is the bar.
#
# Needs: javac, java, kotlinc, python3. No network.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
JH=${JAVA_HOME:-/workspace/jdk}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-family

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

rm -rf "$WORK"; mkdir -p "$WORK/java" "$WORK/gates"
echo "1/4  building the AutoTTS reference (javac)"
cp "$ROOT"/tools/verify/scriptfamily/java/*.java "$WORK/java/"
cp "$HERE"/java/*.java "$WORK/java/"
# THE COMPILE MUST BE ABLE TO FAIL (2026-12-23): both compiles here ended in "|| true", so a harness that
# stopped compiling exited 0 and the compile gate counted it as built.
(cd "$WORK/java" && JAVA_HOME="$JH" PATH="$JH/bin:$PATH" javac -encoding UTF-8 -nowarn *.java > "$WORK/javac.log" 2>&1 \
   || { cat "$WORK/javac.log"; exit 1; })

echo "2/4  sweeping a.java: every family, and each gate family on its own"
JAVA_HOME="$JH" PATH="$JH/bin:$PATH" java -cp "$WORK/java" FamDump > "$WORK/fam.txt"
GATE_LANGS=$(python3 - "$ROOT/tools/unicode/gen_families.py" <<'PY'
import re, sys
src = open(sys.argv[1], encoding="utf-8").read()
body = src[src.index("GATES = ["):src.index("]\n\n\ndef read_dump")]
for name, langs in re.findall(r'\("([a-z]+)", "([a-z,]+)"\)', body):
    print(name + " " + langs)
PY
)
while read -r name langs; do
    JAVA_HOME="$JH" PATH="$JH/bin:$PATH" java -cp "$WORK/java" Main "$langs" > "$WORK/gates/gate_$name.txt"
done <<< "$GATE_LANGS"

echo "3/5  the core's own answers, for the code points a.java never reached"
python3 "$ROOT/tools/verify/make_core_inc.py" --source "$ROOT/app/src/main/cpp/tts_engine_core.cpp" \
    --until scriptLangForCpFiltered --out "$WORK/core2.inc" >/dev/null
cp "$ROOT"/tools/verify/scriptfamily/cpp/main.cpp "$ROOT"/tools/verify/scriptfamily/cpp/main2.cpp "$WORK/"
(cd "$WORK" && g++ ${EV_CXXFLAGS:--O2} -std=c++17 -I. -o filtered main.cpp && g++ ${EV_CXXFLAGS:--O2} -std=c++17 -I. -o unfiltered main2.cpp)
"$WORK/unfiltered" > "$WORK/cppfam.txt"
mkdir -p "$WORK/cppgates"
while read -r name langs; do "$WORK/filtered" "$langs" > "$WORK/cppgates/gate_$name.txt"; done <<< "$GATE_LANGS"

echo "4/5  the checked-in table against that sweep"
python3 "$ROOT/tools/unicode/gen_families.py" --families "$WORK/fam.txt" --gates "$WORK/gates" \
    --cpp-families "$WORK/cppfam.txt" --cpp-gates "$WORK/cppgates" \
    --out "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/FamiliesData.kt" --check

echo "5/5  compiling the Kotlin side and comparing"
JAVA_HOME="$JH" "$KOTLINC" -nowarn -include-runtime -d "$WORK/family.jar" \
    "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/FamiliesData.kt" \
    "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/Families.kt" \
    "$HERE/kotlin/Driver.kt" > "$WORK/kotlinc.log" 2>&1 || { cat "$WORK/kotlinc.log"; exit 1; }
grep -vE "^(warning:|Picked up)" "$WORK/kotlinc.log" || true
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

bad=0
added=0
dropped=0
over=0
for s in "${SETS[@]}"; do
    JAVA_HOME="$JH" PATH="$JH/bin:$PATH" java -cp "$WORK/java" Main "$s" > "$WORK/ref.txt"
    "$WORK/filtered" "$s" > "$WORK/cpp.txt"
    "$JH/bin/java" -Dfile.encoding=UTF-8 -cp "$WORK/family.jar" DriverKt "$s" > "$WORK/ours.txt"
    # a.java is the authority wherever it answers: any line where it answers and we
    # differ is a failure. Where it is silent, ours may answer from the Script
    # property, and those lines are counted.
    if r=$(python3 "$HERE/compare_java.py" "$WORK/ref.txt" "$WORK/ours.txt" --overrides "$HERE/overrides.txt"); then
        n=$(echo "$r" | sed -n 's/^ADDED \([0-9]*\).*/\1/p'); added=$((added + n))
        o=$(echo "$r" | sed -n 's/.*OVERRIDE \([0-9]*\).*/\1/p'); over=$((over + o))
    else
        bad=$((bad + 1)); echo "     DIFFERS from a.java  ${s:0:40}"; echo "$r" | head -6
    fi
    # Against the core: every difference must be a code point the core answered
    # through a fall-through branch and we do not - never a different language.
    if r=$(python3 "$HERE/compare_core.py" "$WORK/cpp.txt" "$WORK/ours.txt" --overrides "$HERE/overrides.txt"); then
        n=$(echo "$r" | sed -n 's/^DROPPED \([0-9]*\).*/\1/p'); dropped=$((dropped + n))
    else
        bad=$((bad + 1)); echo "     DIFFERS from the core  ${s:0:40}"; echo "$r" | head -6
    fi
done
if [ "$bad" -gt 0 ]; then echo "FAIL: $bad comparison(s) differ"; exit 1; fi
echo "a.java: $added lines added from the Script property, $over lines overridden on purpose, 0 unexplained"
echo "core:   $dropped lines it answered through a fall-through branch and no longer answer, 0 unexplained"
