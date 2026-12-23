#!/usr/bin/env bash
# Prove our segmenter equals AutoTTS's, by running both over the same cases.
#
#   tools/verify/segmenter/run.sh
#
# WHAT IS COMPARED. AutoTTS's c3/d0.java `t()` is the function that turns an
# utterance into typed chunks: it splits Latin from non-Latin, then splits those
# by number, punctuation and emoji, resolves each of those three against its
# mode setting, and merges. Ours is buildMixChunks in
# app/src/main/cpp/tts_engine_core.cpp. Reading them side by side is how the
# earlier bugs were MISSED; running them side by side is how the last one was
# found.
#
# Both harnesses read the same TSV on stdin and print one line per case:
#
#     type:'text' | type:'text' | ...
#
# so `diff` is the entire test. The TSV columns are
#
#     mode numMode puncMode emojiMode inFlow smart group dualLang mixNonLat
#     deviceIso3 hints text
#
# java/ holds c3/d0.java and its dependencies lifted out of
# autotts_reference/v5.7.7.26/decompiled_java/. See java/README for the list of
# methods that had to be re-transcribed because CFR's output does not compile.
#
# Since 2026-11-04 the reference runs twice: as AutoTTS, and with our deliberate
# departures written into it independently (-Dev.clock: under "Auto language" a
# clock time that ENDS a text is read with the Latin text). Ours must equal the second run;
# the count of cases where the two runs differ is printed as "by design". The
# one other known difference is the pound sign (a currency symbol since
# 2026-10-07, kUniCurrency), counted apart. Anything else fails the run.
#
# Needs: javac, g++, python3. No network.
set -euo pipefail

HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-segmenter

rm -rf "$WORK"
mkdir -p "$WORK/java"

echo "1/4  generating cases"
python3 "$HERE/gen_cases.py" > "$WORK/cases.tsv"
echo "     $(wc -l < "$WORK/cases.tsv") cases"

echo "2/4  building the AutoTTS reference (javac)"
cp "$HERE"/java/*.java "$WORK/java/"
(cd "$WORK/java" && javac -encoding UTF-8 -nowarn *.java 2>&1 | grep -vE "^(Note:|Picked up)" || true)

echo "3/4  building our segmenter (g++), from the current tree"
python3 "$ROOT/tools/verify/make_core_inc.py" \
        --source "$ROOT/app/src/main/cpp/tts_engine_core.cpp" \
        --until buildMixChunks --out "$WORK/core.inc" >/dev/null
# THE HEADERS BESIDE THE CORE (2026-12-23). J-48's smart-number keyword cache
# arrived with an #include "smart_number_keywords.h", and the slice carries it, so
# from that commit this harness stopped compiling - the same way J-50 describes a
# harness going dark. The include is resolved from the slice's own directory, so
# the headers beside the core are copied there.
cp "$ROOT"/app/src/main/cpp/*.h "$WORK/"
# NEGATIVES -- each breaks our clock-time rule (2026-11-04) in the slice, and
# the run must then FAIL against the reference that has the rule:
#   EV_NEG=noclock   no time becomes Latin text (the old behaviour)
#   EV_NEG=anywhere  every time becomes Latin text, mid-sentence too (07a41ef)
#   EV_NEG=nobefore  a time with no text before it counts as ending one
#   EV_NEG=noputback a native time that does not end a text stays cut out
#   EV_NEG=nonative  times in a script's own digits are not cut out
#   EV_NEG=widehour  a 3-digit "hour" counts as a time
#   EV_NEG=norange   a range of times ("10:00 - 18:00") is not a time
neg() { grep -qF "$1" "$WORK/core.inc" || { echo "EV_NEG=$EV_NEG: pattern not found"; exit 2; }
        sed -i "s/$2/$3/" "$WORK/core.inc"; }
case "${EV_NEG:-}" in
  "") ;;
  noclock)   neg 'segs[clockIdx].type = 1;' 'segs\[clockIdx\].type = 1;' '(void)clockIdx;' ;;
  anywhere)  neg 'if (textBefore != 1 && textBefore != 2) continue;' 'if (textBefore != 1 \&\& textBefore != 2) continue;' ''
             neg 'if (textAfter != textBefore) endingClocks' 'if (textAfter != textBefore) endingClocks' 'endingClocks' ;;
  nobefore)  neg 'if (textBefore != 1 && textBefore != 2) continue;' 'if (textBefore != 1 \&\& textBefore != 2) continue;' '' ;;
  noputback) neg 'if ((int)stillCut.size() == nativeCut) break;' 'if ((int)stillCut.size() == nativeCut) break;' 'break;' ;;
  nonative)  neg 'int clockLen = nativeClockLengthAt(fullText, i);' 'int clockLen = nativeClockLengthAt(fullText, i);' 'int clockLen = 0;' ;;
  widehour)  neg 'if(hour < 1 || hour > 2 || at >= end' 'if(hour < 1 || hour > 2 || at >= end' 'if(hour < 1 || hour > 3 || at >= end' ;;
  norange)   neg 'if(at == separatorFrom || at == end) return false;' 'if(at == separatorFrom || at == end) return false;' 'return false;' ;;
  *) echo "unknown EV_NEG=$EV_NEG"; exit 2 ;;
esac
cp "$HERE/cpp/diffmain.cpp" "$WORK/"
# EV_CXXFLAGS lets this harness be re-run under the APP's real optimisation
# flags. CLAUDE.md records the limitation this closes: the harnesses normally
# compile at -O1/-O2 under g++, so they cannot certify that a CODEGEN flag is
# behaviour-neutral. Before shipping -flto / -Oz the segmenter was re-run with
#   EV_CXXFLAGS="-Oz -flto -fno-exceptions -fno-rtti" tools/verify/segmenter/run.sh
# and stayed IDENTICAL over all 163,296 cases.
(cd "$WORK" && g++ ${EV_CXXFLAGS:--O1} -std=c++17 -I. -o diffharness diffmain.cpp)

echo "4/4  running both"
# AutoTTS's d0.t as it is, and the same with OUR deliberate departures written
# into it independently (java/d0.java, evClock): under "Auto language" a clock
# time that ends a text is read with the Latin text. Ours is compared with the second.
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -cp "$WORK/java" Main < "$WORK/cases.tsv" 2>/dev/null | grep -v "^Picked up" > "$WORK/autotts-plain.out"
java -Dev.clock -cp "$WORK/java" Main < "$WORK/cases.tsv" 2>/dev/null | grep -v "^Picked up" > "$WORK/autotts.out"
"$WORK/diffharness" < "$WORK/cases.tsv" > "$WORK/ours.out"

python3 - "$WORK/cases.tsv" "$WORK/autotts-plain.out" "$WORK/autotts.out" "$WORK/ours.out" <<'EOF'
import sys
cases = open(sys.argv[1], encoding='utf-8').read().split('\n')
plain = open(sys.argv[2], encoding='utf-8').read().split('\n')
a = open(sys.argv[3], encoding='utf-8').read().split('\n')
b = open(sys.argv[4], encoding='utf-8').read().split('\n')
n = sum(1 for c in cases if c)
byDesign = sum(1 for p, q in zip(plain, a) if p != q)
print('\n%d cases; %d of them read a clock time that ends a text with the Latin text (by design, 2026-11-04)' % (n, byDesign))
known = unknown = shown = 0
for case, autotts, ours in zip(cases, a, b):
    if autotts == ours:
        continue
    f = case.split('\t')
    # '£' is a currency symbol since 2026-10-07 (kUniCurrency) and joins its
    # number; AutoTTS's block list has no '£'. The one text with it.
    if '£' in f[11]:
        known += 1
        continue
    unknown += 1
    if shown < 5:
        print('\n  mode=%s num=%s punc=%s emoji=%s inFlow=%s smart=%s group=%s '
              'dual=%s mixNonLat=%s device=%s hints=%s' % tuple(f[:11]))
        print('  text    %r' % f[11])
        print('  AutoTTS %s' % autotts)
        print('  ours    %s' % ours)
        shown += 1
print('known difference (the pound sign, kUniCurrency): %d cases' % known)
if unknown:
    print('DIFFERENCES: %d cases' % unknown)
    sys.exit(1)
print('IDENTICAL otherwise')
EOF
