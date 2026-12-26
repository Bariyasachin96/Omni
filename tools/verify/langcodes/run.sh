#!/usr/bin/env bash
# OUR IsoCodes.kt AGAINST AUTOTTS'S OWN c3.e, OVER EVERY CODE CLD2 CAN RETURN.
#
#     tools/verify/langcodes/run.sh
#
# WHAT IS COMPARED, IN ONE SENTENCE: our app/src/main/java/com/sachinbaria/easyvoice/
# IsoCodes.kt (toIso3, compiled and run as the app ships it) against AutoTTS
# 5.7.7.18's own c3/e.java (its tables and its c3.e.c, transcribed and compiled),
# pinned at autotts_reference/decompiled_java/c3/{e,n}.java by sha256 in
# reference.sha256 and re-read statement for statement by pin.py, with the sweep
# pinned to CLD2 b56fa78a in codes.txt.
#
# WHY THIS EXISTS. On 2026-09-08 the app swapped CLD2's compact quadgram tables for
# the full set, which took the detector from 82 quadgram-scored languages to 183.
# That is a hundred codes the app had never been handed before, and the owner's
# question was the right one: is there anything in the reading path that quietly
# cannot deal with them? This answers it mechanically instead of by reading.
#
# THE FAILURE THIS HARNESS WAS REBUILT TO AVOID (2026-12-26). It used to slice the
# C++ core with make_core_inc.py and fingerprint a Java MIRROR of the native
# toIso3(). The core was only the vehicle: when it was deleted the fingerprint had
# nothing left to fingerprint, and the tempting repair -- pointing the mirror at
# itself -- would have compared Kotlin with Kotlin and printed a green. So the
# mirror is gone: our side is now the REAL Kotlin, lifted whole and compiled, and
# the reference is AutoTTS's own decompiled class, which survives the deletion.
#
# WHAT EACH SIDE DOES.
#
#   AutoTTS   c3.e.a cuts a tag at the first '-' or '_', and c3.e.c maps it to an
#             ISO 639-2 code or refuses it (null). That is the answer AutoTTS looks
#             up in its voice list. (c3.n.n wraps it and passes a THREE-letter code
#             through without asking e.c; that wrapper is not this comparison, and
#             pin.py asserts the rule is still there so this sentence stays true.)
#
#   ours      IsoCodes.toIso3: the same three steps -- normalizeTag, the map, the
#             three-letter fallback -- and null when it cannot name the code.
#
# A code AGREES when both sides answer the same or both refuse. A difference is
# allowed only when declared.tsv names it, with the owner decision that made it;
# a declared row that no longer happens fails too, so the list cannot outlive the
# code it explains.
#
# THE REFERENCE MUST BE THERE. If either decompiled class or codes.txt is missing
# or has changed, this fails with a message naming the file. It never skips: a
# harness that skips when its reference is gone is a harness that prints nothing
# and reads as green.
#
#   EV_NEG=aa       our toIso3 is made to answer 'eng' for 'aa' (must FAIL by name)
#   EV_NEG=map      the no -> nob departure is reverted to 'nor' (must FAIL as STALE)
#   EV_REFDIR=dir   look for the reference somewhere else (used to show the
#                   missing-reference failure)
#   EV_COMPILE_ONLY=1  build everything, then stop (tools/ci/harness-compile.sh)
set -uo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
REFDIR=${EV_REFDIR:-$ROOT/autotts_reference/decompiled_java/c3}
ISO=$ROOT/app/src/main/java/com/sachinbaria/easyvoice/IsoCodes.kt
TABLES=$ROOT/app/src/main/java/com/sachinbaria/easyvoice/UnicodeTables.kt
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-langcodes
rm -rf "$WORK"; mkdir -p "$WORK"

echo "1/5  the reference is here, and it is the one that was pinned"
missing=""
for f in e.java n.java; do [ -f "$REFDIR/$f" ] || missing="$missing $REFDIR/$f"; done
[ -f "$HERE/codes.txt" ] || missing="$missing $HERE/codes.txt"
if [ -n "$missing" ]; then
  echo "     FAILED: the reference is missing:$missing"
  echo "     This harness compares against AutoTTS's decompiled c3/e.java and c3/n.java"
  echo "     (autotts_reference/, from AutoTTS_5.7.7.18.apk) and the CLD2 code list in"
  echo "     codes.txt. It does not skip: with no reference there is nothing to compare,"
  echo "     and a run that said nothing would read as a pass."
  exit 1
fi
if [ -z "${EV_REFDIR:-}" ]; then
  ( cd "$ROOT" && sha256sum -c --quiet "$HERE/reference.sha256" ) || {
    echo "     FAILED: a pinned file changed. If the change is intended, re-read what moved,"
    echo "     re-transcribe ref/AutoTtsCodes.java if it was c3/e.java, and update"
    echo "     reference.sha256 with the new value."
    exit 1
  }
  echo "     ok: c3/e.java, c3/n.java and codes.txt are the pinned bytes"
else
  echo "     ok: reading $REFDIR (EV_REFDIR, so the sha256 pins are not applied)"
fi

echo "2/5  the reference still says what c3/e.java says (pin.py)"
python3 "$HERE/pin.py" "$REFDIR" "$HERE/ref/AutoTtsCodes.java" "$HERE/codes.txt" \
  "$ROOT/app/src/main/cpp/cld2_src/internal/generated_language.cc" || exit 1

echo "3/5  compiling the reference (javac)"
command -v javac >/dev/null 2>&1 || {
  echo "     FAILED: javac is not on PATH; the reference is compiled with it (a JDK 17+ has it)"
  exit 1
}
if ! javac -d "$WORK/ref" "$HERE/ref/AutoTtsCodes.java" 2>&1 | grep -v '^Picked up JAVA_TOOL_OPTIONS'; then :; fi
[ -f "$WORK/ref/AutoTtsCodes.class" ] || { echo "     FAILED: javac produced no AutoTtsCodes.class"; exit 1; }
echo "     ok"

echo "4/5  lifting our IsoCodes.kt and compiling the driver (kotlinc)"
. "$HERE/../libjar.sh"; COLL=$(lib_collection) || { echo "     FAILED: could not fetch androidx.collection"; exit 1; }
python3 "$HERE/gen.py" "$ISO" "$TABLES" "$WORK/Lift.kt" || exit 1
# EV_NEG (2026-12-26): a negative that changes the KOTLIN, because the Kotlin is what
# is under test. Each anchor is asserted, so a rewrite of toIso3 kills the negative
# loudly instead of leaving it proving nothing.
case "${EV_NEG:-}" in
  aa)
    python3 - "$WORK/Lift.kt" <<'PYNEG'
import sys
p = sys.argv[1]; s = open(p, encoding="utf-8").read()
a = 'fun toIso3(tag: String?): String? {\n        val normalized = normalizeTag(tag) ?: return null'
assert a in s, "EV_NEG=aa: toIso3 is not written that way any more, so this negative is dead"
s = s.replace(a, a + '\n        if (normalized == "aa") return "eng"')
open(p, "w", encoding="utf-8").write(s)
PYNEG
    echo "     EV_NEG=aa: our toIso3 now answers 'eng' for 'aa' -- the run must FAIL by name" ;;
  map)
    python3 - "$WORK/Lift.kt" <<'PYNEG'
import sys
p = sys.argv[1]; s = open(p, encoding="utf-8").read()
a = 'toIso3Map["no"] = "nob"'
assert a in s, "EV_NEG=map: the no -> nob departure is not written that way any more, so this negative is dead"
open(p, "w", encoding="utf-8").write(s.replace(a, 'toIso3Map["no"] = "nor"'))
PYNEG
    echo "     EV_NEG=map: the no -> nob departure is reverted -- the run must FAIL as STALE" ;;
  "") : ;;
  *) echo "     unknown EV_NEG=${EV_NEG}"; exit 1 ;;
esac
if ! "$KOTLINC" -nowarn -jvm-target 17 -cp "$COLL:$WORK/ref" "$WORK/Lift.kt" "$HERE/LangCodes.kt" \
      -include-runtime -d "$WORK/langcodes.jar" 2>&1 | grep -v -e '^warning' -e '^Picked up'; then :; fi
[ -f "$WORK/langcodes.jar" ] || { echo "     FAILED: did not compile"; exit 1; }
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

echo "5/5  sweeping every CLD2 language code"
java -cp "$WORK/langcodes.jar:$COLL:$WORK/ref" LangCodesKt "$ISO" "$HERE/codes.txt" "$HERE/declared.tsv" \
  2>&1 | grep -v '^Picked up JAVA_TOOL_OPTIONS'
exit "${PIPESTATUS[0]}"
