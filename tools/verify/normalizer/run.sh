#!/usr/bin/env bash
# Prove our Unicode normaliser equals AutoTTS's, over every code point.
#
#   tools/verify/normalizer/run.sh          EV_NEG=map must FAIL
#
# THE TWO SIDES, IN ONE SENTENCE: our app/src/main/java/com/sachinbaria/easyvoice/FancyFold.kt
# against AutoTTS 5.7.7.26's clsCLD2.a(int), pinned at
# autotts_reference/v5.7.7.26/decompiled_java/com/vnspeak/autotts/clsCLD2.java -- its sha256 is in
# reference.pin beside this script and a reference that no longer matches it fails the run.
#
# WHAT IS COMPARED. AutoTTS's clsCLD2.a(int) folds decorated Latin letters -- maths-bold, script,
# circled, full-width, superscript -- back to plain ASCII before any language detection runs. Without
# it a whole sentence written in maths-bold, which is ordinary on social media, comes back UNKNOWN and
# falls through to the preferred language. Ours is FancyFold.mapOf, and both sides print
# "<from hex> <to hex>" for every code point that changes, so the comparison is one diff. There are
# 1,062 such code points.
#
# THE C++ CORE WAS THE VEHICLE, AND IT IS GONE (2026-12-26). Until this rewrite the "ours" side was
# app/src/main/cpp/tts_engine_core.cpp, sliced by make_core_inc.py: the fold had been ported to Kotlin
# and the harness went on measuring the file it was ported FROM, so that file could not be deleted
# while this harness held it. The subject was always the Kotlin and the expectation was always
# AutoTTS; only the vehicle changed. What must not happen is the expectation becoming our own Kotlin:
# it is read out of AutoTTS's decompiled source on every run, never out of FancyFold's table, and
# there is no copy of the table in this directory to fall back on.
#
# IT FAILS, IT DOES NOT SKIP. No reference file, a reference whose sha256 is not the pinned one, a
# reference that no longer contains a(int), no kotlinc: each says why and ends in a FAIL verdict.
# A sweep that maps almost nothing is a FAIL too -- a green that measured nothing reads exactly like a
# green that measured everything.
#
# Needs: javac and java (17+), kotlinc in tools/.cache (tools/bootstrap.sh --harness-tools), python3.
set -euo pipefail

HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-normalizer
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
JAVAC=${JAVAC:-javac}
JAVA=${JAVA:-java}
APP=$ROOT/app/src/main/java/com/sachinbaria/easyvoice
REF_REL=autotts_reference/v5.7.7.26/decompiled_java/com/vnspeak/autotts/clsCLD2.java
REF=$ROOT/$REF_REL
PIN=$HERE/reference.pin
CODEPOINTS=1114112

# EVERY WAY OUT STATES A VERDICT (2026-12-26). A harness that dies on a shell error prints no
# HARNESS VERDICT line, and tools/ci/harness-run.sh can then report only its last words -- so each
# stop below names itself in the verdict, and `stopped=` is what a reader sees in the annotation.
stopped() {
  echo "HARNESS VERDICT: FAIL normalizer codepoints=0 reference=0 ours=0 differ=0 stopped=$1"
  exit 1
}
[ -z "${EV_NEG:-}" ] || echo "normalizer: EV_NEG=$EV_NEG -- this run MUST fail; a green here is this harness's own bug"

# 1/4  THE REFERENCE: PRESENT, AND THE PINNED ONE
if [ ! -f "$REF" ]; then
  echo "normalizer: THE REFERENCE IS NOT HERE: $REF_REL" >&2
  echo "normalizer: it is tracked in this repo -- the one path .gitattributes export-ignores, so a clone has it and the published source zip does not. This harness carries no copy of the table and does not skip: with no reference there is nothing to measure." >&2
  stopped reference-missing
fi
want=$(sed -n 's/^sha256[[:space:]][[:space:]]*//p' "$PIN" | head -1)
[ -n "$want" ] || { echo "normalizer: $PIN states no sha256 line, so the reference is not pinned" >&2; stopped reference-unpinned; }
got=$(sha256sum "$REF" | cut -d' ' -f1)
if [ "$want" != "$got" ]; then
  echo "normalizer: THE REFERENCE CHANGED: $REF_REL" >&2
  echo "normalizer:   pinned $want" >&2
  echo "normalizer:   found  $got" >&2
  echo "normalizer: the file IS the expectation. If the new one is right, re-derive FancyFold's table (tools/unicode/emit_fold.py --sweep) and update reference.pin in the same commit; do not edit the pin to make this green." >&2
  stopped reference-changed
fi

rm -rf "$WORK"
mkdir -p "$WORK/ref/classes"

echo "1/4  lifting AutoTTS's a(int) out of the reference (slice_ref.py)"
python3 "$HERE/slice_ref.py" --reference "$REF" --out "$WORK/ref/Ref.java" ${EV_NEG:+--negative "$EV_NEG"} || stopped reference-slice

echo "2/4  building the reference (javac)"
cp "$HERE/ref/Sweep.java" "$WORK/ref/"
( cd "$WORK/ref" && "$JAVAC" -encoding UTF-8 -nowarn -d classes Ref.java Sweep.java ) || stopped reference-build

echo "3/4  building ours (kotlinc), from the current tree"
[ -x "$KOTLINC" ] || { echo "normalizer: kotlinc is not installed: $KOTLINC (tools/bootstrap.sh --harness-tools puts it there)" >&2; stopped kotlinc-missing; }
"$KOTLINC" -cp "${EV_APP_CP:-.}" -nowarn -jvm-target 17 "$HERE/Driver.kt" "$APP/FancyFold.kt" "$APP/UnicodeData.kt" \
    -include-runtime -d "$WORK/ours.jar" 2>&1 | grep -v -e '^warning' -e '^Picked up' || true
[ -s "$WORK/ours.jar" ] || stopped ours-build

# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

echo "4/4  sweeping all 1,114,112 code points"
"$JAVA" -cp "$WORK/ref/classes" Sweep > "$WORK/autotts.out" || stopped reference-run
"$JAVA" -cp "$WORK/ours.jar" DriverKt > "$WORK/ours.out" || stopped ours-run

counts=$(python3 - "$WORK/autotts.out" "$WORK/ours.out" <<'PY'
# The comparison itself, keyed by code point rather than by line: a mapping that only one side has is
# as much a difference as one both sides answer differently, and a line diff would call the two files'
# lengths a difference and say nothing about which code point moved.
import sys

def load(path):
    answers = {}
    for line in open(path, encoding="utf-8"):
        line = line.strip()
        if not line:
            continue
        frm, to = line.split()
        answers[int(frm, 16)] = int(to, 16)
    return answers

ref, ours = load(sys.argv[1]), load(sys.argv[2])
bad = [cp for cp in sorted(set(ref) | set(ours)) if ref.get(cp) != ours.get(cp)]
for cp in bad[:20]:
    print("DIFFERENT %x ours=%s reference=%s" % (
        cp,
        ("%x" % ours[cp]) if cp in ours else "unchanged",
        ("%x" % ref[cp]) if cp in ref else "unchanged"))
if len(bad) > 20:
    print("... and %d more" % (len(bad) - 20))
print("COUNTS reference=%d ours=%d differ=%d" % (len(ref), len(ours), len(bad)))
PY
) || stopped compare
printf '%s\n' "$counts" | grep -v '^COUNTS ' || true
refn=$(printf '%s\n' "$counts" | sed -n 's/^COUNTS reference=\([0-9]*\) ours=.*/\1/p')
oursn=$(printf '%s\n' "$counts" | sed -n 's/^COUNTS reference=[0-9]* ours=\([0-9]*\) differ=.*/\1/p')
differ=$(printf '%s\n' "$counts" | sed -n 's/^.* differ=\([0-9]*\)$/\1/p')
[ -n "$refn" ] && [ -n "$oursn" ] && [ -n "$differ" ] || stopped compare

if [ "$refn" -lt 1000 ]; then
  echo "normalizer: the reference mapped only $refn code points; clsCLD2.a has mapped 1,062 since 5.7.7.26, so this sweep had almost nothing to compare against" >&2
  stopped reference-empty
fi
if [ "$oursn" -lt 1000 ]; then
  echo "normalizer: ours mapped only $oursn code points against the reference's $refn; a table that maps almost nothing agrees with nothing" >&2
  stopped ours-empty
fi

if [ "$differ" -eq 0 ]; then
  echo
  echo "IDENTICAL -- $oursn mappings over 1,114,112 code points"
  if [ -n "${EV_NEG:-}" ]; then
    echo "normalizer: EV_NEG=$EV_NEG WAS EXPECTED TO FAIL AND DID NOT -- the negative is dead, so this run proves nothing" >&2
    echo "HARNESS VERDICT: FAIL normalizer codepoints=$CODEPOINTS reference=$refn ours=$oursn differ=0 negative-dead=$EV_NEG"
    exit 1
  fi
  echo "HARNESS VERDICT: PASS normalizer codepoints=$CODEPOINTS reference=$refn ours=$oursn differ=0"
  exit 0
fi

echo
echo "DIFFERENCES: $differ code points, listed above; work kept in $WORK"
echo "HARNESS VERDICT: FAIL normalizer codepoints=$CODEPOINTS reference=$refn ours=$oursn differ=$differ"
exit 1
