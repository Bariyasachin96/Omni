#!/usr/bin/env bash
# OUR KOTLIN'S UNICODE AGAINST THE JDK'S OWN, every code point.
#
# THE TWO SIDES, in one sentence: our Segmenter, SegmenterRules and UnicodeTables -- the Kotlin port of
# the core's whitespace, digit, currency, no-space-letter, lowercase and script answers -- against the
# JDK's Character and Character.UnicodeScript, pinned at tools/verify/unicode2/reference.txt.
#
# WHAT IT MEASURES. Five answers per code point, and one per string:
#
#   isJavaWhitespace        vs Character.isWhitespace          (what AutoTTS's d0 splits on)
#   digitValue              vs Character.isDigit/digit(cp,10)  (kUniDigit, the value runs with the cp)
#   isCurrencySymbol        vs General_Category=CURRENCY_SYMBOL plus U+20A0..U+20CF
#   lowerCaseRoot           vs String.toLowerCase(Locale.ROOT)  (the call AutoTTS's d0 makes)
#   scriptOf                vs Character.UnicodeScript          (Han, kana, Hangul, Bopomofo as one)
#   keywordMatchesAnywhere  counted, not gated: nothing in the JDK answers it
#
# strings.txt carries the cases a per-code-point sweep cannot see: Final_Sigma (ΟΔΟΣ, Σ̓Α, ΑΣ.Β) and
# U+0130's one-to-two mapping (İSTANBUL).
#
# WHY THE SUBJECT IS KOTLIN AND NOT THE CORE (2026-12-26). This harness used to slice the real
# functions out of app/src/main/cpp/tts_engine_core.cpp with make_core_inc.py and ask those. The core
# was the VEHICLE, never the thing under test: the Kotlin is what the app runs now, and the JDK is what
# it must agree with. So the C++ slice is gone (dump.cpp with it) and kotlin/Dump.kt asks the ported
# functions the same questions. WHAT MUST NOT HAPPEN is the Kotlin being compared against itself: that
# is why the reference stayed a Java program that reads the dump as TEXT and cannot link the app -- a
# Kotlin-versus-Kotlin harness prints the same green and proves nothing.
#
# THE PIN. reference.txt records the UCD our tables are generated from, the JDK this verdict was
# established against, and how many code points that JDK knows. Check.java refuses a dump whose tables
# declare another UCD, and refuses a JDK whose Unicode data is OLDER than the pin: an older JDK knows
# fewer code points, so more of the sweep falls into "the JDK has not assigned this yet" and the run
# would be green having measured less. A missing pin, a missing JDK or a truncated dump FAILS -- this
# harness has no skip.
#
#   run.sh                                   the gate
#   EV_NEG=ws|digits|currency|lower|script
#                                            breaks one answer in a COPY of our Kotlin; the run must
#                                            then FAIL, by name, or this script exits 1 saying so.
#                                            The no-space column has no negative: nothing in the JDK
#                                            answers it, so it is counted and not gated
#   EV_RECORD=1                              print what a re-pin would say, and stop
#
# Needs: javac/java (the reference), kotlinc in tools/.cache (tools/bootstrap.sh --harness-tools),
# python3 for nothing, no network. g++ is no longer needed: there is no C++ left in this harness.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-unicode2${EV_NEG:+-$EV_NEG}
PIN="$HERE/reference.txt"
verdict() { echo "HARNESS VERDICT: $1 unicode2 $2"; }
rm -rf "$WORK"; mkdir -p "$WORK/src"

# THE REFERENCE, FIRST: without it there is nothing to compare against and no verdict to give.
if [ ! -f "$PIN" ]; then
  echo "unicode2: THE REFERENCE IS MISSING -- $PIN is not there, so the JDK answers this run would compare"
  echo "          against are not pinned and this harness has nothing to say. Restore it from the repository."
  verdict "FAIL" "reason=no-reference-pin"
  exit 1
fi
JAVAC=$(command -v javac || true)
JAVA=$(command -v java || true)
if [ -z "$JAVAC" ] || [ -z "$JAVA" ]; then
  echo "unicode2: THE REFERENCE CANNOT BE FOUND -- this harness compares against the JDK's own Character, and"
  echo "          there is no javac/java on PATH (javac=${JAVAC:-none} java=${JAVA:-none}). It does not skip:"
  echo "          install a JDK (17 or newer, which is the floor tools/ci/harness-compile.sh promises)."
  verdict "FAIL" "reason=no-jdk"
  exit 1
fi
if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then
  JAVA="$JAVA_HOME/bin/java"; JAVAC="$JAVA_HOME/bin/javac"
fi
JDKV=$("$JAVA" -version 2>&1 | head -1)
echo "1/4  the reference: the JDK on this machine, $JDKV"

# THE SUBJECT IS THE APP'S OWN KOTLIN, copied so a negative can break a copy and never the tree.
APP="$ROOT/app/src/main/java/com/sachinbaria/easyvoice"
for f in UnicodeData.kt UnicodeTables.kt Segmenter.kt DecisionSets.kt SegmenterRules.kt SmartNumberKeywords.kt; do
  cp "$APP/$f" "$WORK/src/$f"
done
cp "$HERE/kotlin/Dump.kt" "$WORK/src/Dump.kt"

# EACH BREAK IS ONE ANSWER OF OURS MADE WRONG, and the run must then fail naming it. cmp proves the
# break applied: a sed that no longer matches would otherwise be a negative that quietly tested nothing.
brk() {  # brk <file> <sed-expression> <what it breaks>
  local file="$1" expr="$2" what="$3"
  sed -i "$expr" "$WORK/src/$file"
  if cmp -s "$APP/$file" "$WORK/src/$file"; then
    echo "EV_NEG=$EV_NEG: the break did not apply to $file -- the sed no longer matches ($what)"; exit 2
  fi
}
case "${EV_NEG:-}" in
  "") ;;
  ws)       brk UnicodeData.kt 's/private const val JAVASPACE_D = "9,13,28,32,/private const val JAVASPACE_D = "9,13,28,31,/' \
                                 "U+0020 is no longer whitespace" ;;
  digits)   brk Segmenter.kt 's/if (cp in 0x30..0x39) return cp - 0x30/if (cp in 0x30..0x39) return -1/' \
                                 "ASCII digits have no value" ;;
  # The U+20A0 block is NOT the break to make here: the currency table already covers every assigned
  # code point in it, so dropping the block test moves nothing the JDK can see (measured: PASS, with
  # only the "newer" count moving). The cent sign is in the table itself.
  currency) brk UnicodeData.kt 's/private const val CURRENCY_D = "162,165,/private const val CURRENCY_D = "163,165,/' \
                                 "the cent sign stops being currency" ;;
  lower)    brk SegmenterRules.kt "s/if (cp == 0x130) { out.append('i').appendCodePoint(0x307); continue }/if (cp == 0x130) { out.appendCodePoint(0x131); continue }/" \
                                 "U+0130 lowers to one dotless i instead of i + combining dot" ;;
  script)   brk UnicodeTables.kt 's/"41,5A,45;/"41,5A,1E;/' "Latin A-Z reads as Devanagari" ;;
  *) echo "unknown EV_NEG=$EV_NEG (ws|digits|currency|lower|script)"; exit 2 ;;
esac

echo "2/4  building the subject: our Kotlin (kotlinc)"
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
if [ ! -x "$KOTLINC" ]; then
  echo "unicode2: no kotlinc at $KOTLINC -- run tools/bootstrap.sh --harness-tools. Without it the subject"
  echo "          cannot be built, and a harness that cannot build its subject has no verdict to give."
  verdict "FAIL" "reason=no-kotlinc"
  exit 1
fi
"$KOTLINC" -nowarn -include-runtime -d "$WORK/subject.jar" "$WORK"/src/*.kt 2>&1 | grep -v '^warning' || true
[ -s "$WORK/subject.jar" ] || { echo "unicode2: the subject did not build"; verdict "FAIL" "reason=subject-will-not-build"; exit 1; }

echo "3/4  building the reference (javac)"
"$JAVAC" -encoding UTF-8 -nowarn -d "$WORK" "$HERE/Check.java" 2>&1 | grep -vE '^(Note:|Picked up)' || true
[ -f "$WORK/Check.class" ] || { echo "unicode2: the reference did not build"; verdict "FAIL" "reason=reference-will-not-build"; exit 1; }

# COMPILE ONLY: build both sides and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

echo "4/4  running the subject against the reference"
set +e
"$JAVA" -cp "$WORK/subject.jar" com.sachinbaria.easyvoice.DumpKt < "$HERE/strings.txt" \
  | "$JAVA" -cp "$WORK" Check "$PIN"
CODE=$?
set -e
if [ -n "${EV_NEG:-}" ]; then
  # A HARNESS THAT CANNOT FAIL IS NOT A HARNESS: the break above must have been caught, by name.
  if [ "$CODE" = 0 ]; then
    echo "unicode2: EV_NEG=$EV_NEG PASSED -- the broken answer was not caught, so this harness cannot fail"
    verdict "FAIL" "reason=negative-not-caught neg=$EV_NEG"
    exit 1
  fi
fi
exit "$CODE"
