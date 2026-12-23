#!/usr/bin/env bash
# The Kotlin segmenter against AutoTTS's, over the same cases as run.sh.
#   tools/verify/segmenter/run_kotlin.sh
# Same generator, same reference build, same diff: the only new thing is that the
# side under test is MixChunker.kt instead of buildMixChunks in the C++ core.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-segmenter-kotlin
rm -rf "$WORK"; mkdir -p "$WORK/java" "$WORK/classes"
echo "1/4  generating cases"
python3 "$HERE/gen_cases.py" > "$WORK/cases.tsv"
echo "     $(wc -l < "$WORK/cases.tsv") cases"
echo "2/4  building the AutoTTS reference (javac)"
cp "$HERE"/java/*.java "$WORK/java/"
(cd "$WORK/java" && javac -encoding UTF-8 -nowarn *.java 2>&1 | grep -vE "^(Note:|Picked up)" || true)
echo "3/4  compiling the Kotlin segmenter (kotlinc)"
"$KOTLINC" -nowarn -include-runtime -d "$WORK/segmenter.jar" \
    "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/UnicodeData.kt" \
    "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/FancyFold.kt" \
    "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/SmartNumberKeywords.kt" \
    "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/Segmenter.kt" \
    "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/SegmenterRules.kt" \
    "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/MixChunker.kt" \
    "$HERE/kotlin/Driver.kt" 2>&1 | grep -vE "^(warning:|Picked up)" || true
echo "4/4  running both"
java -Dev.clock -cp "$WORK/java" Main < "$WORK/cases.tsv" 2>/dev/null | grep -v "^Picked up" > "$WORK/autotts.out"
java -Dfile.encoding=UTF-8 -cp "$WORK/segmenter.jar" DriverKt < "$WORK/cases.tsv" > "$WORK/ours.out"
python3 - "$WORK/cases.tsv" "$WORK/autotts.out" "$WORK/ours.out" <<'PY'
import sys
cases=[c for c in open(sys.argv[1],encoding='utf-8').read().split('\n') if c]
a=open(sys.argv[2],encoding='utf-8').read().split('\n')
b=open(sys.argv[3],encoding='utf-8').read().split('\n')
known=unknown=shown=0
for case,autotts,ours in zip(cases,a,b):
    if autotts==ours: continue
    f=case.split('\t')
    if '£' in f[11]:
        known+=1; continue
    unknown+=1
    if shown<5:
        print('\n  mode=%s num=%s punc=%s emoji=%s inFlow=%s smart=%s group=%s dual=%s mixNonLat=%s device=%s hints=%s'%tuple(f[:11]))
        print('  text    %r'%f[11]); print('  AutoTTS %s'%autotts); print('  kotlin  %s'%ours); shown+=1
print('\n%d cases; known difference (the pound sign): %d'%(len(cases),known))
if unknown: print('DIFFERENCES: %d cases'%unknown); sys.exit(1)
print('IDENTICAL otherwise')
PY
