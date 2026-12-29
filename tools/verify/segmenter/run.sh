#!/usr/bin/env bash
# Prove our segmenter equals AutoTTS's, by running both over the same cases.
#
#   tools/verify/segmenter/run.sh
#
# WHAT IS COMPARED. AutoTTS's c3/d0.java `t()` is the function that turns an
# utterance into typed chunks: it splits Latin from non-Latin, then splits those
# by number, punctuation and emoji, resolves each of those three against its
# mode setting, and merges. Reading them side by side is how the earlier bugs
# were MISSED; running them side by side is how the last one was found.
#
# OURS IS THE KOTLIN NOW (2026-12-26). The other side used to be buildMixChunks
# sliced out of app/src/main/cpp/tts_engine_core.cpp; the core is being deleted, so
# it is MixChunker - the segmenter the phone runs - compiled from the app's own
# sources by kotlinc and driven by kotlin/Ours.kt, which reads the same TSV and
# prints the same line. The QUESTION did not move, only the implementation being
# asked: the reference is still AutoTTS's decompiled d0.t, vendored in java/ and
# pinned there by the version it was lifted from (autotts_reference/v5.7.7.26).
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
# Needs: javac, kotlinc (tools/bootstrap.sh), python3. No network, no g++ since 2026-12-26.
set -euo pipefail

# EVERY WAY THIS HARNESS CAN STOP SAYS WHY, IN AN ANNOTATION (2026-12-29). It used to stop with a bare exit
# code - a missing kotlinc, a failed ICU4J fetch, a compile error, an app source that is no longer there, a
# case file that came out short - and the build job's only annotation was "Process completed with exit code
# 1" with tools/ci/why-failed.sh saying UNCLASSIFIED. Run 52442042930 lost a 90-minute seed to exactly that:
# a red that named nothing. fail() prints the reason as ::error and keeps the exit code the caller already
# used, so nothing downstream changes except that the red now says what it was.
fail() { echo "::error::$1"; echo "$1" >&2; exit "${2:-1}"; }

HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-segmenter

rm -rf "$WORK"
mkdir -p "$WORK/java"

echo "1/4  generating cases"
python3 "$HERE/gen_cases.py" > "$WORK/cases.tsv" || fail "the case generator failed, so there is nothing to compare"
cases=$(wc -l < "$WORK/cases.tsv")
# A SHORT FILE IS NOT A SMALLER TEST, IT IS A GREEN THAT MEASURED LESS (2026-12-29). The comparison below
# says "IDENTICAL otherwise" for whatever it was given, so a generator that emitted a hundred cases would
# pass as loudly as one that emitted two hundred thousand.
[ "$cases" -ge 100000 ] || fail "only $cases cases were generated; this harness compares 200,000, so a run this short would pass while measuring almost nothing"
echo "     $cases cases"

echo "2/4  building the AutoTTS reference (javac)"
cp "$HERE"/java/*.java "$WORK/java/"
# A SWALLOWED javac IS THE SAME HOLE (2026-12-29). This was `javac ... | grep -v ... || true`: grep returns 1
# when it filters everything out, so the `|| true` was there to stop a silent javac reading as a failure - and
# it also stopped a REAL javac error from being one. The reference is built to a log and its exit code is the
# verdict; the notes are filtered out of the log afterwards.
(cd "$WORK/java" && javac -encoding UTF-8 -nowarn *.java > "$WORK/javac.log" 2>&1) \
  || { cat "$WORK/javac.log"; fail "the AutoTTS reference did not compile (javac)"; }
grep -vE "^(Note:|Picked up)" "$WORK/javac.log" || true

echo "3/4  building our segmenter (kotlinc), from the app's own sources"
# THE SOURCES ARE COPIED FIRST, so an EV_NEG can break one of them without touching the tree.
APP="$ROOT/app/src/main/java/com/sachinbaria/easyvoice"
mkdir -p "$WORK/src"
for f in UnicodeTables UnicodeData Spans MixChunker Segmenter DecisionSets SegmenterRules SmartNumberKeywords \
         FancyFold Families FamiliesData Characters FixedSlots HintTables Cld2Bridge ScriptHints \
         Detectors Wtf8 SpanNamer SharedTables SharedSentences WindowedDetector Detection \
         FamilySelection EngineSettings CharactersData; do
  cp "$APP/$f.kt" "$WORK/src/$f.kt" || fail "the app source $f.kt is not at $APP/$f.kt: this harness's list of files has gone stale against the app"
done
cp "$ROOT/tools/verify/androidstub/SuppressLint.kt" "$HERE/kotlin/Ours.kt" "$WORK/src/"
# THE android.icu STAND-IN, for the app sources that call the platform (2026-12-26).
# It answers from ICU4J, fetched by lib_icu(), so the harness compiles the same call
# the phone makes instead of keeping that file out of the list.
cp "$ROOT/tools/verify/androidstub/android/icu/lang/"*.kt "$WORK/src/"
# NEGATIVES -- each breaks our clock-time rule in the KOTLIN, and the run must then FAIL against the
# reference that has the rule. They used to sed the C++ slice; the lines below are the same seven rules
# in MixChunker.kt, so what each negative proves has not changed either:
#   EV_NEG=noclock   no time becomes Latin text (the old behaviour)
#   EV_NEG=anywhere  every time becomes Latin text, mid-sentence too (07a41ef)
#   EV_NEG=nobefore  a time with no text before it counts as ending one
#   EV_NEG=noputback a native time that does not end a text stays cut out
#   EV_NEG=nonative  times in a script's own digits are not cut out
#   EV_NEG=widehour  a 3-digit "hour" counts as a time
#   EV_NEG=norange   a range of times ("10:00 - 18:00") is not a time
neg() { grep -qF "$1" "$WORK/src/MixChunker.kt" || fail "EV_NEG=$EV_NEG: its pattern is not in MixChunker.kt any more, so this negative would prove nothing" 2
        python3 - "$WORK/src/MixChunker.kt" "$1" "$2" <<'PYNEG'
import sys
p, old, new = sys.argv[1], sys.argv[2], sys.argv[3]
s = open(p, encoding="utf-8").read()
open(p, "w", encoding="utf-8").write(s.replace(old, new, 1))
PYNEG
}
case "${EV_NEG:-}" in
  "") ;;
  noclock)   neg 'for (clockIdx in endingClocks) segs[clockIdx].type = 1' 'for (clockIdx in endingClocks) { if (clockIdx < 0) return emptyList() }' ;;
  anywhere)  neg 'if (textBefore != 1 && textBefore != 2) continue' 'if (false) continue'
             neg 'if (textAfter != textBefore) endingClocks.add(clockIdx)' 'endingClocks.add(clockIdx)' ;;
  nobefore)  neg 'if (textBefore != 1 && textBefore != 2) continue' 'if (false) continue' ;;
  noputback) neg 'if (stillCut.size == nativeCut) break' 'break' ;;
  nonative)  neg 'val clockLen = nativeClockLengthAt(fullText, i)' 'val clockLen = 0' ;;
  widehour)  neg 'if (hour < 1 || hour > 2 || p[0] >= end || text[p[0]] != '"'"':'"'"') return false' 'if (hour < 1 || hour > 3 || p[0] >= end || text[p[0]] != '"'"':'"'"') return false' ;;
  norange)   neg 'if (p[0] == separatorFrom || p[0] == end) return false' 'return false' ;;
  *) fail "unknown EV_NEG=$EV_NEG" 2 ;;
esac
JH=${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")}
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
[ -x "$KOTLINC" ] || fail "no kotlinc at $KOTLINC: tools/bootstrap.sh installs it, and this step runs before the step that calls it in build.yml" 2
. "$ROOT/tools/verify/libjar.sh"
ICU=$(lib_icu) || fail "lib_icu could not fetch ICU4J 79.1 (tools/verify/libjar.sh:lib_icu, repo1.maven.org), so our segmenter cannot be compiled"
"$KOTLINC" -nowarn -jdk-home "$JH" -classpath "$ICU" -include-runtime -d "$WORK/ours.jar" "$WORK/src"/*.kt > "$WORK/kotlinc.log" 2>&1 \
  || { cat "$WORK/kotlinc.log"; fail "our segmenter did not compile: the compiler's own error is in the log above"; }
grep -vE "^(warning:|Picked up)" "$WORK/kotlinc.log" || true
# THE C++ SIDE IS GONE WITH THE CORE (2026-12-26): kotlin/Ours.kt reads the same TSV and prints the
# same line, compiled from the app's own sources above. cpp/diffmain.cpp is kept only as the record of
# what the Kotlin runner has to reproduce, and nothing builds it.

echo "4/4  running both"
# AutoTTS's d0.t as it is, and the same with OUR deliberate departures written
# into it independently (java/d0.java, evClock): under "Auto language" a clock
# time that ends a text is read with the Latin text. Ours is compared with the second.
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -cp "$WORK/java" Main < "$WORK/cases.tsv" 2>/dev/null | grep -v "^Picked up" > "$WORK/autotts-plain.out" \
  || fail "the AutoTTS reference did not run (java -cp $WORK/java Main)"
java -Dev.clock -cp "$WORK/java" Main < "$WORK/cases.tsv" 2>/dev/null | grep -v "^Picked up" > "$WORK/autotts.out" \
  || fail "the AutoTTS reference did not run with -Dev.clock"
"$JH/bin/java" -Dstdout.encoding=UTF-8 -cp "$WORK/ours.jar" OursKt < "$WORK/cases.tsv" > "$WORK/ours.out" \
  || fail "our segmenter did not run ($JH/bin/java -cp ours.jar OursKt)"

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
    print('::error::DIFFERENCES: %d of %d cases differ from AutoTTS and are not the known pound-sign case; the first five are above' % (unknown, n))
    sys.exit(1)
print('IDENTICAL otherwise')
# A GREEN SAYS HOW MUCH IT COMPARED (2026-12-29): the same reason the piper harness prints its own numbers
# and the reduced-runtime job prints which threads it spoke on. A green whose evidence is only in a log is an
# assertion, and this one has been read as "the segmenter matches" without anyone knowing what was compared.
print('::notice::%d cases compared; %d differ from AutoTTS by design (the clock-time rule); %d known pound-sign cases; identical otherwise' % (n, byDesign, known))
EOF
