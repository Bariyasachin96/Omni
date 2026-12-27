#!/usr/bin/env bash
# THE PORT AGAINST THE REFERENCE, ON A JVM, WITH NO C++ IN THE PROCESS (2026-12-26).
#
#   tools/verify/autottslog/run.sh                  the stress corpus, against the recorded core
#   tools/verify/autottslog/run.sh --stress         the same run (the name the docs and other scripts use)
#   tools/verify/autottslog/run.sh <auto_tts.log>   a REAL AutoTTS log: what AutoTTS spoke is the reference
#   EV_NEG=tamper tools/verify/autottslog/run.sh    one recorded value changed: the run must FAIL by name
#   EV_COMPILE_ONLY=1 tools/verify/autottslog/run.sh   build the harness and stop
#
# WHAT THE TWO SIDES ARE, IN ONE SENTENCE: our app/src/main/java/com/sachinbaria/easyvoice/PortDirect.kt
# against the C++ core's recorded answers for stress.txt, pinned at
# tools/verify/autottslog/corpus/stress.core.tsv (recorded from tts_engine_core.cpp at d341bb5; the
# commit, the core's hash and the file's own hash are in corpus/MANIFEST). With a log instead of the
# corpus: our PortDirect.kt against the chunks AutoTTS itself spoke in that log.
#
# THE CORE WAS THE VEHICLE, NOT THE SUBJECT (2026-12-26). Until this change the harness sliced
# tts_engine_core.cpp with make_core_inc.py, linked it with its JNI entry points and compared ITS chunks
# with AutoTTS's. The thing that has to be right is the Kotlin; the C++ was only how the harness got onto
# the same path, and it is the last thing keeping the core in the tree. So the C++ arm is out of the
# harness and two references stand in its place, both of them answers from outside the port:
#
#   * corpus/stress.core.tsv - what the core answered for stress.txt, recorded while it still existed
#     (record.sh). The port must reproduce it exactly. This is the same move oldnewreplay and portreplay
#     make, for the same reason: the differential proof has to outlive the C++ it was taken from.
#   * a real AutoTTS log - what AutoTTS spoke, chunk by chunk, which is a reference no code in this tree
#     can produce.
#
# THERE IS NO KOTLIN-AGAINST-KOTLIN ARM AND THERE MUST NOT BE ONE. A harness whose expected answers are
# computed by the implementation under test prints a green whatever that implementation does, and that is
# worse than a deleted harness because it still looks like coverage. Everything compared here came from
# the core or from AutoTTS, and Check.kt cannot make one up.
#
# --onecall IS RETIRED, NOT REPOINTED (2026-12-26). It proved that processDirect's one-crossing spans
# equalled the old two-step path (processDirect with detect off, then nativeFoldAndDetect on each chunk).
# Both sides of that comparison are now the same Kotlin function behind the same seam - PortDirect.records
# carries detect itself - so keeping the mode would mean comparing the port with the port. What it covered
# is still measured, against the recorded core, by tools/verify/oldnewreplay (115,104 answers, including
# "turning detect on cannot move a chunk" and the one deliberate difference, a chunk named with its
# utterance rather than alone).
#
# THE DEVICE-LOG NET, AND WHAT IT CATCHES THAT THE RECORDING CANNOT. stress.txt is our own corpus: texts
# we thought of. A log is a screen reader's real day - what a phone actually handed the synthesizer, in
# the order it did - with AutoTTS's own chunk list for it. That is the one thing a recording of OUR core
# can never give: a second implementation's answer to the same input. It is kept because re-pointing it
# was cheap: the same driver, one different comparison, because a screen reader often cuts an utterance
# off and AutoTTS's list can then be a PREFIX of the full split.
#
# Needs: kotlinc in tools/.cache (tools/bootstrap.sh --harness-tools), a JDK 19 or newer, g++, python3,
# and CLD2 cloned into app/src/main/cpp/cld2_src (tools/ci/clone-cld2.sh) - the detector is a real
# library, not a recording of one. No network beyond the CLD2 clone.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
APP="$ROOT/app/src/main/java/com/sachinbaria/easyvoice"
CPP="$ROOT/app/src/main/cpp"
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
CORPUS=${EV_CORPUS:-$HERE/corpus/stress.core.tsv}
TEXTS=${EV_TEXTS:-$HERE/stress.txt}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-autottslog
rm -rf "$WORK"; mkdir -p "$WORK"

ARG=${1:-}
if [ -z "$ARG" ] || [ "$ARG" = "--stress" ]; then
  MODE=corpus
elif [ "$ARG" = "--onecall" ]; then
  echo "--onecall is retired: the two-step path it compared with no longer exists (see this script's header)."
  echo "What it covered is measured against the recorded core by tools/verify/oldnewreplay."
  exit 2
else
  MODE=log; LOG=$ARG
fi

# THE REFERENCE IS REQUIRED, AND ITS ABSENCE IS A FAILURE, NOT A SKIP (2026-12-26). A harness that
# quietly runs nothing when its reference is missing reports the same thing as one that ran and found
# nothing wrong. The corpus is committed, so this can only fire when the tree is broken or the log path
# is wrong - and both of those want a red with a name on it.
if [ "$MODE" = corpus ] && [ ! -f "$CORPUS" ]; then
  echo "THE REFERENCE IS MISSING: no $CORPUS (tools/verify/autottslog/record.sh makes it)"
  echo "HARNESS VERDICT: FAIL autottslog texts=0 chunks=0 differ=0 structural=0"
  exit 1
fi
if [ "$MODE" = log ] && [ ! -f "$LOG" ]; then
  echo "THE REFERENCE IS MISSING: no log at $LOG"
  echo "HARNESS VERDICT: FAIL autottslog texts=0 chunks=0 differ=0 structural=0"
  exit 1
fi
[ -x "$KOTLINC" ] || { echo "kotlinc not found at $KOTLINC (tools/bootstrap.sh --harness-tools)"; exit 2; }
[ -d "$CPP/cld2_src/internal" ] || { echo "clone CLD2 into app/src/main/cpp/cld2_src first (tools/ci/clone-cld2.sh)"; exit 2; }

# KOTLINC WILL NOT RUN ON A JDK OLDER THAN 17, and this box ships an 11 by default, so the JDK is
# resolved here instead of assumed: JAVA_HOME when it is new enough, otherwise the first 19+ on the
# machine, and the same JDK runs the jar afterwards. NINETEEN AND NOT SEVENTEEN, because the port's
# IsoCodes.kt calls Locale.of (the API 36 path) and a 17 has no such method to compile against - the
# same floor oldnewreplay states, for the same file.
jdk_ok() { [ -n "${1:-}" ] && [ -x "$1/bin/java" ] && "$1/bin/java" -version 2>&1 | grep -qE 'version "(1[9]|[2-9][0-9])'; }
JH=${JAVA_HOME:-}
if ! jdk_ok "$JH"; then
  JH=""
  for c in /workspace/jdk /workspace/jdk* "$ROOT/tools/.cache/jdk" /usr/lib/jvm/*; do jdk_ok "$c" && { JH=$c; break; }; done
fi
[ -n "$JH" ] || { echo "no JDK 19 or newer found: IsoCodes.kt calls Locale.of, which a 17 does not have"; exit 2; }
export JAVA_HOME="$JH"

echo "1/3  CLD2, the detector the port calls"
INC="-I$JH/include -I$JH/include/linux -I$CPP/cld2_src/public -I$CPP/cld2_src/internal -I$CPP"
SRCS=$(python3 "$ROOT/tools/verify/latency/sources.py" "$CPP" | grep -v tts_engine_core | tr '\n' ' ')
# shellcheck disable=SC2086
g++ -shared -fPIC -O1 -std=c++17 -w -Wno-narrowing $INC -o "$WORK/libcld2bridge.so" $SRCS \
  || { echo "the CLD2 bridge did not build"; exit 1; }

echo "2/3  the port (kotlinc)"
# THE COMPILE'S OWN STATUS DECIDES: no pipe that could swallow it, no -nowarn that would hide the tree.
# The stubs and shims are oldnewreplay's, by path, because it compiles the same port and one copy of
# "what the app's declarations look like" is better than two that can drift apart.
# THE STAND-IN IS FOR A MISSING JAR, NOT A MISSING CLASS (2026-12-27). androidx.collection.lruCache is a
# FUNCTION in the real library and a CLASS here, written so a JVM build without the AAR still compiles. With
# the staged app classpath on -cp BOTH declarations exist and every call site in IsoCodes.kt becomes an
# overload-resolution ambiguity between a constructor and a function -- measured, not guessed. So the stand-in
# is dropped exactly when the real jar is present and stays exactly when it is not: a hand run has no Gradle
# build, and there it is the only thing that makes this compile. A stand-in that outlives the jar it stands in
# for is a second declaration that disagrees with the real one, which is the defect this whole layer exists for.
# AND THE TARGET IS 17, BECAUSE THE REAL LIBRARY'S lruCache IS AN inline FUNCTION (2026-12-27). Kotlin refuses to
# inline bytecode built for a newer JVM into an older target -- "cannot inline bytecode built with JVM target 11
# into bytecode that is being built with JVM target 1.8" -- and the default target is 1.8 whatever -jdk-home says.
# With the stand-in in place there is no inline function to call, so this never showed; with the real jar it does.
# 17 is what the other harnesses that compile app sources already ask for, and the jobs run 17.
LRUCACHE_SHIM="$ROOT/tools/verify/oldnewreplay/shim/androidx/collection/lruCache.kt"
if [ -n "${EV_APP_CP:-}" ]; then LRUCACHE_SHIM=""; fi

"$KOTLINC" -cp "${EV_APP_CP:-.}" -jdk-home "$JH" -jvm-target 17 -include-runtime -d "$WORK/port.jar" \
    "$ROOT/tools/verify/androidstub/SuppressLint.kt" \
    "$APP/UnicodeTables.kt" "$APP/UnicodeData.kt" "$APP/MixChunker.kt" "$APP/Segmenter.kt" "$APP/DecisionSets.kt" "$APP/SegmenterRules.kt" \
    "$APP/SmartNumberKeywords.kt" "$APP/FancyFold.kt" "$APP/Families.kt" "$APP/FamiliesData.kt" \
    "$APP/Characters.kt" "$APP/CharactersData.kt" "$APP/FixedSlots.kt" "$APP/Spans.kt" \
    "$APP/HintTables.kt" "$APP/Cld2Bridge.kt" "$APP/ScriptHints.kt" "$APP/Detectors.kt" \
    "$APP/Wtf8.kt" "$APP/SpanNamer.kt" "$APP/SharedTables.kt" "$APP/SharedSentences.kt" \
    "$APP/WindowedDetector.kt" "$APP/Detection.kt" "$APP/FamilySelection.kt" "$APP/IsoCodes.kt" \
    "$APP/EngineSettings.kt" "$APP/JavaUtf8.kt" "$APP/PortDirect.kt" \
    ${LRUCACHE_SHIM:+"$LRUCACHE_SHIM"} \
    "$ROOT/tools/verify/oldnewreplay/shim/android/os/Build.kt" \
    "$ROOT/tools/verify/oldnewreplay/stub/EasyVoiceLogger.kt" \
    "$ROOT/tools/verify/oldnewreplay/stub/EasyVoiceTtsService.kt" \
    "$HERE/Check.kt" > "$WORK/kotlinc.log" 2>&1 || { cat "$WORK/kotlinc.log"; exit 1; }
grep -vE "^(warning:|Picked up)" "$WORK/kotlinc.log" || true

# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && { echo "compile only: built $WORK/port.jar"; exit 0; }

echo "3/3  replaying the reference through the port"
# NEGATIVE (2026-12-26): one recorded value is changed - the first chunk's language - and the run must
# then FAIL and name that text. It is a copy, so the committed reference is untouched. An anchor that
# no longer matches stops the negative rather than letting it prove nothing.
if [ "${EV_NEG:-}" = tamper ]; then
  [ "$MODE" = corpus ] || { echo "EV_NEG=tamper needs the corpus, not a log"; exit 2; }
  python3 - "$CORPUS" "$WORK/tampered.tsv" <<'PYNEG'
import sys
src, dst = sys.argv[1], sys.argv[2]
lines = open(src, encoding='utf-8').read().split('\n')
at = next(i for i, l in enumerate(lines) if l.startswith('C\t'))
f = lines[at].split('\t', 2)
if f[1] not in ('eng', 'guj', 'hin'):
    raise SystemExit('EV_NEG=tamper: the first chunk is %r, not a language this negative knows' % f[1])
was = f[1]
f[1] = 'hin' if was != 'hin' else 'guj'
lines[at] = '\t'.join(f)
open(dst, 'w', encoding='utf-8').write('\n'.join(lines))
print('EV_NEG=tamper: line %d of the reference now says %s where the core answered %s' % (at + 1, f[1], was))
PYNEG
  CORPUS=$WORK/tampered.tsv
fi

if [ "$MODE" = corpus ]; then
  ARGS=(corpus "$CORPUS" "$TEXTS")
else
  CASES="$WORK/cases.tsv"
  python3 "$HERE/extract.py" "$LOG" > "$CASES"
  if [ ! -s "$CASES" ]; then
    echo "THE LOG YIELDED NO CASES: extract.py found no 'Speak:' lines with chunks in $LOG"
    echo "HARNESS VERDICT: FAIL autottslog texts=0 chunks=0 differ=0 structural=0"
    exit 1
  fi
  ARGS=(log "$CASES")
fi

set +e
"$JH/bin/java" -Dfile.encoding=UTF-8 -Dev.root="$ROOT" -Dev.cld2="$WORK/libcld2bridge.so" \
    -jar "$WORK/port.jar" "${ARGS[@]}"
rc=$?
set -e
if [ "${EV_NEG:-}" = tamper ]; then
  if [ "$rc" -eq 0 ]; then
    echo "THE NEGATIVE DID NOT FAIL: the tampered reference still passed, so this harness cannot see a wrong answer"
    exit 1
  fi
  echo "EV_NEG=tamper: the run failed as it must (exit $rc), on the text named above"
fi
exit "$rc"
