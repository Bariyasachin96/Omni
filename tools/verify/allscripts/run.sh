#!/usr/bin/env bash
# EVERY UNICODE SCRIPT THROUGH THE PORTED DETECTOR, IN EVERY MODE (owner,
# 2026-10-16: "Unicode script mein kuchh chijen aisi hogi jo detect nahin hoti").
#
# WHAT THE TWO SIDES ARE, IN ONE SENTENCE: our app/src/main/java/com/sachinbaria/easyvoice/PortDirect.kt
# against the UCD 18.0.0 + CLDR script data in tools/unicode, pinned at
# tools/verify/allscripts/reference.pin (sha256 of each of the five reference files, taken at
# d341bb5372061141ab951f8dea5a3e06fb5ee113). The detector is the port; the reference is CLDR's own
# answer for each script, never another copy of the port.
#
# One sample per script of the UCD the app is generated from (texts.py) goes through the port's real
# entry points (Probe.kt -> PortDirect.records / .windowed) under the owner's set {hi, en, gu} and
# again with the script's own language enabled; the REAL IsoCodes then turns each answer into the
# language a voice is looked up by (Check.kt). Every script in use today (CLDR: UAX #31 Recommended
# or Limited_Use) must reach its CLDR language in mix and auto mode, and be non-Latin in dual.
#
# THE C++ CORE IS NOT IN THIS HARNESS AND MUST NOT COME BACK (2026-12-26). It used to be the
# vehicle: main.cpp linked tts_engine_core.cpp's JNI entry points through tools/pgo/fakejni.h and
# g++. The core only ever carried the question - the thing under test was always the detector's
# answer, and the answer is Kotlin now - so the probe is Kotlin too and asks PortDirect the same
# questions. The only native code left is CLD2 itself (app/src/main/cpp/bridge/cld2_bridge.cpp and
# the CLD2 sources CMake builds), which the app still ships. A harness that linked the deleted core
# would die with it; a harness that compared the port against the port would print a green forever,
# which is the failure this file exists not to be.
#
#   run.sh             verdicts; exit 1 on any wrong script
#   EV_NEG=nofixed     the PORT without its fixed-slot languages    -> must FAIL
#   EV_NEG=noiso       IsoCodes without the script languages        -> must FAIL
#   EV_NEG=truncate    auto mode cutting the code to two letters    -> must FAIL
#   EV_NEG=onewrong    ONE expected value moved in the reference    -> must FAIL, by name
#
# Needs g++ (for CLD2's host build), a JDK 17 or newer, kotlinc (tools/bootstrap.sh) and the CLD2
# clone (tools/ci/clone-cld2.sh). No device and no emulator: see the note on width below.
#
# HOW WIDE IT SWEEPS WITHOUT A DEVICE. All of it - the same living scripts the native sweep
# covered, 62 of them on this tree. The port is pure Kotlin over the app's own tables, CLD2 builds
# for the host exactly as it does for the phone, and the only platform stand-ins are the two the
# app does not answer with here: androidx.collection's LruCache (the real jar, libjar.sh) and
# android.os.Build (shim/, one number). Nothing is captured from a phone: the script-language table
# is the app's own UnicodeTables.kt and the detector is the app's own Cld2Bridge.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
APP="$ROOT/app/src/main/java/com/sachinbaria/easyvoice"
CPP="$ROOT/app/src/main/cpp"
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-allscripts
NEG=${EV_NEG:-}

# ---- THE REFERENCE, FIRST, AND A MISS IS A FAIL (2026-12-26) -------------------------------
# The five files below ARE the answer key: texts.py draws the sample letters from two of them,
# langs.py the expected language from the other three. Missing, the harness has nothing to measure
# against, and a skip here would be a green with no reference behind it - so it states the same
# verdict line a wrong script does, and exits 1.
REF_FILES="ucd/Scripts.txt ucd/DerivedGeneralCategory.txt ucd/PropertyValueAliases.txt cldr/scriptMetadata.txt cldr/likelySubtags-scripts.txt"
missing=""
for f in $REF_FILES; do
  [ -s "$ROOT/tools/unicode/$f" ] || missing="$missing $f"
done
if [ -n "$missing" ]; then
  echo "REFERENCE MISSING: the harness compares against the UCD and CLDR copies in tools/unicode, and these are not there:$missing"
  echo "HARNESS VERDICT: FAIL allscripts scripts=0 wrong=0 mix=0 auto=0 dual=0 ownerset=0 reference=missing"
  exit 1
fi
if ! (cd "$ROOT" && sha256sum -c --status tools/verify/allscripts/reference.pin); then
  echo "REFERENCE MOVED: tools/unicode is not the copy reference.pin pins:"
  (cd "$ROOT" && sha256sum -c tools/verify/allscripts/reference.pin 2>&1 | grep -v ': OK$') || true
  echo "  Every sample text and every expected language comes from those files, so this is a FAIL and not"
  echo "  a warning: a reference that can change under a green verdict is not a reference. If the move is"
  echo "  deliberate, update tools/verify/allscripts/reference.pin in the same commit."
  echo "HARNESS VERDICT: FAIL allscripts scripts=0 wrong=0 mix=0 auto=0 dual=0 ownerset=0 reference=moved"
  exit 1
fi

[ -d "$CPP/cld2_src/internal" ] || { echo "clone CLD2 into app/src/main/cpp/cld2_src first"; exit 2; }
# The auto branch hands toIso3 the whole code (it drops a subtag itself).
if grep -q 'rawDetected.substring(0, 2)' "$APP/EasyVoiceTtsService.kt"; then
  echo "FAILED: the auto branch cuts the detected code to two letters again"; exit 1; fi

# KOTLINC WILL NOT RUN ON A JDK OLDER THAN 17, AND THE JDK THAT COMPILES MUST BE THE ONE THAT RUNS
# (2026-12-26). The first version of this file compiled at JAVA_HOME and then ran whatever `java`
# was on PATH, so a box with a 21 beside an 11 built a jar and died on "class file version 61.0".
#
# NINETEEN AND NOT SEVENTEEN (2026-12-26). This harness compiles the app's own IsoCodes.kt, which calls
# Locale.of - the API 36 factory - and a 17 has no such method to compile against. At a 17 floor it took
# JAVA_HOME (17 on the harness-compile runners) and died with "IsoCodes.kt:123:92: error: unresolved
# reference 'of'", which reads as a broken app rather than as a toolchain the harness needs. The same
# floor oldnewreplay and autottslog state, for the same file.
jdk_ok() { [ -n "${1:-}" ] && [ -x "$1/bin/java" ] && "$1/bin/java" -version 2>&1 | grep -qE 'version "(1[9]|[2-9][0-9])'; }
JH=${JAVA_HOME:-}
if ! jdk_ok "$JH"; then
  JH=""
  for c in "$ROOT/tools/.cache/jdk" /usr/lib/jvm/* /opt/*jdk*; do jdk_ok "$c" && { JH=$c; break; }; done
fi
[ -n "$JH" ] || { echo "no JDK 19 or newer found: IsoCodes.kt calls Locale.of, which a 17 does not have"; exit 2; }
export JAVA_HOME="$JH"
export PATH="$JH/bin:$PATH"
[ -x "$KOTLINC" ] || { echo "kotlinc not found at $KOTLINC (tools/bootstrap.sh --harness-tools)"; exit 2; }

INC="-I$JH/include -I$JH/include/linux -I$ROOT/tools/pgo -I$CPP/cld2_src/public -I$CPP/cld2_src/internal -I$CPP"
rm -rf "$WORK"; mkdir -p "$WORK/neg"

echo "1/4  CLD2 for the host: the only native code this harness has"
# The app's own bridge plus the CLD2 sources CMake builds - the list, not a glob (sources.py says
# why). tts_engine_core.cpp is dropped: that file is what this harness is being freed from.
SRCS=$(python3 "$ROOT/tools/verify/latency/sources.py" "$CPP" | grep -v tts_engine_core | tr '\n' ' ')
# shellcheck disable=SC2086
g++ -shared -fPIC -O1 -std=c++17 -w -Wno-narrowing $INC -o "$WORK/libcld2bridge.so" $SRCS \
  || { echo "the CLD2 bridge did not build"; exit 1; }

# THE PORT WITHOUT ITS FIXED-SLOT LANGUAGES (re-pointed 2026-12-26). The negative used to rewrite
# the C++ core's `kUniFixedSlotLang[script - EV_FIXED_SLOT_FIRST]`; that answer lives in
# app/src/main/java/com/sachinbaria/easyvoice/FixedSlots.kt now, and the anchor is asserted so the
# negative cannot go quiet: a negative whose patch no longer applies proves nothing, and the last
# one died exactly that way when the core moved its answer into a `return`.
FIXED="$APP/FixedSlots.kt"
if [ "$NEG" = nofixed ]; then
  python3 - "$FIXED" "$WORK/neg/FixedSlots.kt" <<'PY'
import sys
s = open(sys.argv[1], encoding="utf-8").read()
a = "if (j in FIXED_SLOT_LANG.indices) return FIXED_SLOT_LANG[j]"
assert a in s, ("EV_NEG=nofixed: FixedSlots.kt no longer answers the fixed-slot table that way, "
                "so this negative is dead and must be re-pointed before it can prove anything")
out = s.replace(a, 'if (j in FIXED_SLOT_LANG.indices) return "un"')
assert out != s
open(sys.argv[2], "w", encoding="utf-8").write(out)
PY
  FIXED="$WORK/neg/FixedSlots.kt"
fi
# IsoCodes WITHOUT THE SCRIPT LANGUAGES (2026-12-26): the same negative as before, applied to the
# app's own file instead of to a lifted copy of it.
ISO="$APP/IsoCodes.kt"
if [ "$NEG" = noiso ]; then
  python3 - "$ISO" "$WORK/neg/IsoCodes.kt" <<'PY'
import sys
s = open(sys.argv[1], encoding="utf-8").read()
a = "for (code in UnicodeTables.SCRIPT_LANGUAGES) {"
assert a in s, ("EV_NEG=noiso: IsoCodes.kt no longer walks UnicodeTables.SCRIPT_LANGUAGES, so this "
                "negative is dead and must be re-pointed before it can prove anything")
out = s.replace(a, "for (code in emptyArray<String>()) {")
assert out != s
open(sys.argv[2], "w", encoding="utf-8").write(out)
PY
  ISO="$WORK/neg/IsoCodes.kt"
fi

echo "2/4  the port and the reference half (kotlinc): Probe.kt, Check.kt, and the app's own files"
# ONE COMPILATION, BECAUSE THE CHECK NOW COMPILES BESIDE THE PORT. IsoCodes.kt is in this list
# unmodified (it used to be lifted into a copy, with its Build test and Locale.of rewritten); the
# only stand-in is shim/android/os/Build.kt, and androidx.collection's LruCache is the real jar
# (libjar.sh), at the version the APK ships.
. "$ROOT/tools/verify/libjar.sh"; COLL=$(lib_collection)
"$KOTLINC" -jvm-target 17 -cp "${EV_APP_CP:-}$COLL" -include-runtime -d "$WORK/allscripts.jar" \
    "$ROOT/tools/verify/androidstub/SuppressLint.kt" \
    "$HERE/shim/android/os/Build.kt" \
    "$APP/UnicodeTables.kt" "$APP/UnicodeData.kt" "$APP/MixChunker.kt" "$APP/Segmenter.kt" "$APP/DecisionSets.kt" \
    "$APP/SegmenterRules.kt" "$APP/SmartNumberKeywords.kt" "$APP/FancyFold.kt" "$APP/Families.kt" \
    "$APP/FamiliesData.kt" "$APP/Characters.kt" "$APP/CharactersData.kt" "$FIXED" "$APP/Spans.kt" \
    "$APP/HintTables.kt" "$APP/Cld2Bridge.kt" "$APP/ScriptHints.kt" "$APP/Detectors.kt" "$APP/Wtf8.kt" \
    "$APP/SpanNamer.kt" "$APP/SharedTables.kt" "$APP/SharedSentences.kt" "$APP/WindowedDetector.kt" \
    "$APP/Detection.kt" "$APP/FamilySelection.kt" "$APP/EngineSettings.kt" "$APP/JavaUtf8.kt" \
    "$APP/PortDirect.kt" "$ISO" \
    "$HERE/stub/EasyVoiceLogger.kt" "$HERE/stub/EasyVoiceTtsService.kt" \
    "$HERE/Probe.kt" "$HERE/Check.kt" > "$WORK/kotlinc.log" 2>&1 \
  || { cat "$WORK/kotlinc.log"; echo "the harness did not compile"; exit 1; }
grep -vE "^(warning:|Picked up)" "$WORK/kotlinc.log" || true

echo "3/4  the reference rows: one sample per script, one expected language per script"
python3 -I "$HERE/texts.py" "$ROOT/tools/unicode/ucd" > "$WORK/scripts.tsv"
python3 -I "$HERE/langs.py" "$ROOT/tools/unicode/ucd" "$ROOT/tools/unicode/cldr" > "$WORK/langs.tsv"
java -cp "$WORK/allscripts.jar:$COLL" -Dfile.encoding=UTF-8 com.sachinbaria.easyvoice.CheckKt \
     prep "$WORK/langs.tsv" > "$WORK/own.tsv"
# ONE EXPECTED VALUE MOVED (2026-12-26). The check's expectation is read from langs.tsv, so this
# alters exactly one living script's language there and nothing else: the detector is untouched,
# and if the verdict still passed then the expectation was never load-bearing - i.e. the harness
# would be comparing the port with itself. It must fail, and it must name that script.
if [ "$NEG" = onewrong ]; then
  python3 - "$WORK/langs.tsv" "$WORK/neg/langs.tsv" <<'PY'
import sys
rows = [l.rstrip("\n").split("\t") for l in open(sys.argv[1], encoding="utf-8") if l.strip()]
living = [r for r in rows if len(r) >= 3 and r[1] and r[2] in ("RECOMMENDED", "LIMITED_USE")]
assert living, "EV_NEG=onewrong: no living script to move an expectation for"
# The script that must be named back is chosen by NAME, so the run can say which one it moved.
want = "Devanagari"
target = next((r for r in living if r[0] == want), living[0])
other = next(r[1] for r in living if r[1] != target[1])
was = target[1]   # read BEFORE the move: `target` is the row this loop rewrites
moved = 0
for r in rows:
    if len(r) >= 3 and r[0] == target[0]:
        r[1] = other
        moved += 1
assert moved == 1, "EV_NEG=onewrong: expected to move exactly one row, moved %d" % moved
open(sys.argv[2], "w", encoding="utf-8").write("\n".join("\t".join(r) for r in rows) + "\n")
sys.stderr.write("EV_NEG=onewrong: %s now expects %s instead of %s\n" % (target[0], other, was))
PY
  cp "$WORK/neg/langs.tsv" "$WORK/langs.tsv"
fi
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

echo "4/4  every script through the port, then the reference check"
java -cp "$WORK/allscripts.jar:$COLL" -Dfile.encoding=UTF-8 \
     -Dev.cld2="$WORK/libcld2bridge.so" com.sachinbaria.easyvoice.ProbeKt \
     "$WORK/scripts.tsv" "$WORK/own.tsv" > "$WORK/probe.txt"
[ -s "$WORK/probe.txt" ] || { echo "the probe printed nothing"; exit 1; }
[ -n "${EV_VERBOSE:-}" ] && cat "$WORK/probe.txt"
EV_NEG="$NEG" java -cp "$WORK/allscripts.jar:$COLL" com.sachinbaria.easyvoice.CheckKt \
     check "$WORK/langs.tsv" "$WORK/probe.txt"
