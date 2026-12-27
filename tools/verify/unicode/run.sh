#!/usr/bin/env bash
# THE KOTLIN'S UNICODE AGAINST THE UCD ITSELF, EVERY CODE POINT.
#
# WHAT THE TWO SIDES ARE. Our app/src/main/java/com/sachinbaria/easyvoice/UnicodeData.kt
# and the Kotlin that reads it (FancyFold.fold, Segmenter.isEmoji, Segmenter.isLetter,
# Spans.scriptSlot, Segmenter.isLatinBufferCp, UnicodeData.bidiControl,
# UnicodeData.attach) against the Unicode Character Database 18.0.0 committed under
# tools/unicode/ucd, pinned by tools/verify/unicode/reference.sha256; the fold's first
# step -- clsCLD2.a, which is not UCD data -- is measured against AutoTTS 5.7.7.26's
# own decompiled source, autotts_reference/v5.7.7.26/decompiled_java/com/vnspeak/autotts/clsCLD2.java,
# lifted out of it on every run by tools/verify/normalizer/slice_ref.py. The transcription that used to
# stand here (tools/verify/normalizer/java/Norm.java) was deleted by the normalizer's own re-point on
# 2026-12-26, on the ground that a re-point leaving a transcription behind is half a re-point; this
# harness reads the same reference the normalizer reads rather than keeping a second copy of it.
#
# IT USED TO SLICE THE NATIVE CORE (owner, 2026-10-06). dump.cpp was compiled against
# core.inc cut out of app/src/main/cpp/tts_engine_core.cpp by make_core_inc.py, so the
# harness could only answer while that file existed. The core is ported to Kotlin and
# about to be deleted, and this was the last thing holding it alive. Dump.kt now asks
# the app's own Kotlin, and reference.py -- the reference, unchanged in what it reads
# -- still says from the UCD what each answer must be.
#
# THE FAILURE THIS FILE MUST NOT HAVE (2026-12-26). A harness that dumps from one
# Kotlin and compares against another Kotlin prints a green that means nothing and is
# worse than no harness. The left side is the app's Kotlin; the right side is
# reference.py reading tools/unicode/ucd, plus AutoTTS's own clsCLD2.a for the fold's first step,
# lifted from the decompile each run. Nothing on the
# right is generated from the left, and nothing on the right is our code.
#
# WHAT IS NO LONGER MEASURED HERE, named rather than dropped in silence:
#   scxmask  the header's kUniScxMask is a 64-bit slot mask that emit_kotlin.py
#            deliberately does not emit, so UnicodeData.kt has no such table and no
#            Kotlin reads one.
#   family   a.java's block table, not UCD data. The old harness compared it with a
#            dump of the SAME tree, so the column could only ever report 0;
#            tools/verify/scriptfamily measures it against a.java and
#            tools/verify/familyselect against the core's answers.
#   The tables' freshness against their generator is tools/check-all.sh's
#   `gen_tables.py --check`. This harness measures the ANSWERS, which is stronger and
#   does not read the generated C++ header at all.
#
#   run.sh            EV_NEG=<name> breaks one Kotlin answer on purpose (see below)
#                     EV_RECORD=1 re-pins reference.sha256 after a deliberate UCD move
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
APP="$ROOT/app/src/main/java/com/sachinbaria/easyvoice"
UCD=${EV_UCD:-$ROOT/tools/unicode/ucd}
PIN="$HERE/reference.sha256"
AUTOTTS="$ROOT/autotts_reference/v5.7.7.26/decompiled_java/com/vnspeak/autotts/clsCLD2.java"
SLICE="$ROOT/tools/verify/normalizer/slice_ref.py"
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-unicode${EV_NEG:+-$EV_NEG}
rm -rf "$WORK"; mkdir -p "$WORK/src" "$WORK/norm"

# A HARNESS WITHOUT ITS REFERENCE FAILS, IT DOES NOT SKIP (2026-12-26). Everything
# below is committed in the repo, so a missing piece means the tree is broken, not
# that the machine is short of a build product -- and a run that cannot say what the
# answers must be says nothing, which must never read as a pass.
missing=""
for f in Scripts.txt ScriptExtensions.txt DerivedGeneralCategory.txt UnicodeData.txt \
         PropList.txt emoji-data.txt PropertyValueAliases.txt; do
  [ -f "$UCD/$f" ] || missing="$missing $UCD/$f"
done
for f in "$ROOT/tools/unicode/cldr/scriptMetadata.txt" "$ROOT/tools/unicode/cldr/likelySubtags-scripts.txt" \
         "$AUTOTTS" "$APP/UnicodeData.kt" "$APP/UnicodeTables.kt" "$APP/FancyFold.kt" "$APP/Spans.kt" \
         "$APP/Segmenter.kt" "$APP/DecisionSets.kt" "$APP/SegmenterRules.kt" "$APP/SmartNumberKeywords.kt" \
         "$APP/Families.kt" "$APP/FamiliesData.kt" "$HERE/Dump.kt" "$HERE/reference.py"; do
  [ -f "$f" ] || missing="$missing $f"
done
if [ -n "$missing" ]; then
  echo "FAIL: the reference or the code under test is not here:$missing" >&2
  echo "      Nothing is fetched and nothing is skipped: without it this harness has" >&2
  echo "      no answer to compare against, so it stops." >&2
  echo "HARNESS VERDICT: FAIL unicode reference=missing"
  exit 1
fi

# THE PIN IS THE DATA, NOT A NOTE IN SOMEONE'S HEAD. The UCD is committed; these are
# its bytes, so moving to Unicode 19 is a deliberate re-pin (EV_RECORD=1) and never a
# silent drift under a harness that would happily keep passing.
if [ "${EV_RECORD:-0}" = 1 ]; then
  {
    echo "# THE REFERENCE THIS HARNESS MEASURES AGAINST, BY BYTES (2026-12-26)."
    echo "# UCD $(head -1 "$UCD/Scripts.txt" | sed -e 's/^# *//' -e 's/\.txt.*//') as committed under tools/unicode/ucd,"
    echo "# plus AutoTTS 5.7.7.26's own clsCLD2.java, whose a(int) is the fold's first step, lifted each run."
    echo "# Re-pin with EV_RECORD=1 tools/verify/unicode/run.sh, in the commit that moves the data."
    ( cd "$ROOT" && sha256sum tools/unicode/ucd/*.txt autotts_reference/v5.7.7.26/decompiled_java/com/vnspeak/autotts/clsCLD2.java )
  } > "$PIN.new"
  mv "$PIN.new" "$PIN"
  echo "     re-pinned $PIN"
fi
unpinned=0
while read -r hash path; do
  case "$hash" in ''|'#'*) continue ;; esac
  case "$path" in
    tools/unicode/ucd/*) file="$UCD/${path##*/}" ;;   # EV_UCD may point elsewhere; hash what is READ
    *) file="$ROOT/$path" ;;
  esac
  [ "$(sha256sum "$file" 2>/dev/null | cut -d' ' -f1)" = "$hash" ] || { echo "     not the pinned bytes: $file" >&2; unpinned=1; }
done < "$PIN"
if [ "$unpinned" = 1 ]; then
  echo "FAIL: the reference this run read is not the one tools/verify/unicode/reference.sha256 pins." >&2
  echo "      If the data was moved on purpose, re-pin it in this commit:" >&2
  echo "        EV_RECORD=1 tools/verify/unicode/run.sh" >&2
  echo "HARNESS VERDICT: FAIL unicode reference=unpinned"
  exit 1
fi
UCDVER=$(head -1 "$UCD/Scripts.txt" | sed -e 's/^# *//' -e 's/^Scripts-//' -e 's/\.txt.*//')

# THE KOTLIN SIDE IS THE APP'S OWN FILES. EV_NEG copies them and breaks one answer in
# the copy, so the negative is the same compile of the same sources with one value
# moved -- never a second implementation written to fail.
SRC="$APP"
NEG_FILES="UnicodeData.kt UnicodeTables.kt FancyFold.kt Spans.kt Families.kt FamiliesData.kt Segmenter.kt DecisionSets.kt SegmenterRules.kt SmartNumberKeywords.kt"
if [ -n "${EV_NEG:-}" ]; then
  for f in $NEG_FILES; do cp "$APP/$f" "$WORK/src/"; done
  SRC="$WORK/src"
  neg() {  # neg <file> <sed expression> -- and it must actually change the file
    local before after
    before=$(sha256sum "$SRC/$1" | cut -d' ' -f1)
    sed -i "$2" "$SRC/$1"
    after=$(sha256sum "$SRC/$1" | cut -d' ' -f1)
    [ "$before" != "$after" ] || { echo "EV_NEG=$EV_NEG: $1 did not change" >&2; exit 2; }
  }
  case "$EV_NEG" in
    emoji)  neg UnicodeData.kt   '/EMOJI_D = /s/917536,917631/917536,917536/' ;;   # tag chars lost
    letter) neg UnicodeData.kt   '/LETTER_D = /s/170,170/171,171/' ;;             # a letter lost
    slot)   neg UnicodeData.kt   '/SPANSLOT_D = /s/2406,2431/2404,2431/' ;;       # danda as Devanagari
    bidi)   neg UnicodeData.kt   '/BIDICONTROL_D = /s/8294,8297/8294,8296/' ;;    # an isolate lost
    fold)   neg UnicodeData.kt   '/FOLD_D = /s/7468,7468,65/7468,7468,66/' ;;       # a fold target moved (U+1D2C, which clsCLD2.a leaves alone)
    attach) neg UnicodeData.kt   '/ATTACH_D = /s/168,168,0/168,168,1/' ;;
    mark)   neg UnicodeData.kt   '/MARK_D = /s/768,879/769,879/' ;;        # U+0300 COMBINING GRAVE lost
    digit)  neg UnicodeData.kt   '/DIGIT_D = /s/48,57,0/48,56,0/' ;;       # U+0039 lost
    pspace) neg UnicodeData.kt   '/PUNCTSPACE_D = /s/32,35/32,34/' ;;      # U+0023 NUMBER SIGN lost
    money)  neg UnicodeData.kt   '/CURRENCY_D = /s/162,165/163,165/' ;;    # U+00A2 CENT SIGN lost
    cased)  neg UnicodeData.kt   '/CASED_D = /s/65,90/66,90/' ;;           # U+0041 A lost
    ldelta) neg UnicodeData.kt   '/LOWERDELTA_D = /s/65,90,32/65,90,31/' ;; # A's delta moved
    table)  neg UnicodeTables.kt 's/0x0, 0x2E9,/0x0, 0x2E8,/' ;;                  # the app's Script table
    version) neg UnicodeData.kt  '/const val VERSION/s/18\.0\.0/17.0.0/' ;;       # the pin, not the data
    *) echo "unknown EV_NEG=$EV_NEG" >&2; exit 2 ;;
  esac
fi

jdk_ok() { [ -n "${1:-}" ] && [ -x "$1/bin/java" ] && "$1/bin/java" -version 2>&1 | grep -qE 'version "(1[7-9]|[2-9][0-9])'; }
JH=${JAVA_HOME:-}
if ! jdk_ok "$JH"; then
  JH=""
  for c in /workspace/jdk /workspace/jdk* "$ROOT/tools/.cache/jdk" /usr/lib/jvm/*; do jdk_ok "$c" && { JH=$c; break; }; done
fi
[ -n "$JH" ] || { echo "no JDK 17 or newer found: kotlinc refuses to run on an older one" >&2; exit 2; }
[ -x "$KOTLINC" ] || { echo "kotlinc not found at $KOTLINC (tools/bootstrap.sh --harness-tools)" >&2; exit 2; }
export JAVA_HOME="$JH"

echo "1/4  the Kotlin side: Dump.kt against the app's own sources (kotlinc)"
"$KOTLINC" -Werror -nowarn -include-runtime -d "$WORK/unicode.jar" \
    "$SRC/UnicodeData.kt" "$SRC/UnicodeTables.kt" "$SRC/FancyFold.kt" "$SRC/Spans.kt" \
    "$SRC/Families.kt" "$SRC/FamiliesData.kt" "$SRC/Segmenter.kt" "$SRC/DecisionSets.kt" "$SRC/SegmenterRules.kt" \
    "$SRC/SmartNumberKeywords.kt" "$HERE/Dump.kt" > "$WORK/kotlinc.log" 2>&1 \
  || { cat "$WORK/kotlinc.log"; exit 1; }
grep -vE "^(warning:|Picked up)" "$WORK/kotlinc.log" || true

echo "2/4  the reference: clsCLD2.a lifted out of AutoTTS's own decompile (javac)"
python3 "$SLICE" --reference "$AUTOTTS" --out "$WORK/norm/Ref.java" \
  || { echo "unicode: slice_ref.py could not lift clsCLD2.a out of $AUTOTTS - the reference is not what this harness names"; exit 1; }
"$JH/bin/javac" -encoding UTF-8 -nowarn -d "$WORK/norm" "$WORK/norm/Ref.java" "$HERE/FoldDriver.java" 2>&1 | grep -vE "^(Note:|Picked up)" || true
"$JH/bin/java" -Dfile.encoding=UTF-8 -cp "$WORK/norm" FoldDriver > "$WORK/autotts-fold.tsv"
echo "     $(grep -c . "$WORK/autotts-fold.tsv" || true) clsCLD2.a mappings"
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

echo "3/4  every code point, through the Kotlin"
"$JH/bin/java" -Dfile.encoding=UTF-8 -cp "$WORK/unicode.jar" com.sachinbaria.easyvoice.DumpKt > "$WORK/dump.tsv"
CODES=$(( $(grep -c . "$WORK/dump.tsv" || true) - 1 ))

echo "4/4  column by column, against reference.py's reading of the UCD"
set +e
REPORT=$(python3 "$HERE/reference.py" "$UCD" "$SRC/UnicodeTables.kt" "$WORK/autotts-fold.tsv" < "$WORK/dump.tsv")
RC=$?
set -e
printf '%s\n' "$REPORT"
CHECKS=$(printf '%s\n' "$REPORT" | grep -cE ' (IDENTICAL to the UCD|[0-9]+ DIFFER)' || true)
DIFFER=$(printf '%s\n' "$REPORT" | grep -cE ' [0-9]+ DIFFER' || true)

# WHAT THE RUN MEASURED, AS THE LAST LINE. codepoints and checks are coverage -- a fall
# means the dump or a column went missing -- and differ is quality: a column that
# disagrees with the UCD is red at any number above zero, because agreeing with the UCD
# IS what this harness exists to hold.
if [ "$RC" = 0 ] && [ "$DIFFER" = 0 ] && [ "$CODES" = 1112064 ] && [ "$CHECKS" = 14 ]; then
  echo "HARNESS VERDICT: PASS unicode ucd=$UCDVER codepoints=$CODES checks=$CHECKS differ=0"
else
  [ "$DIFFER" = 0 ] && DIFFER=1
  echo "HARNESS VERDICT: FAIL unicode ucd=$UCDVER codepoints=$CODES checks=$CHECKS differ=$DIFFER"
  exit 1
fi
