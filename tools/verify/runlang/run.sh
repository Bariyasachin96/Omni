#!/usr/bin/env bash
# #7 (owner, 2026-10-01): a detected run's iso3 is worked out once per
# (language, latin) per utterance; with logging on, every run is worked out as
# before so the log is unchanged. Compared with <ref>'s per-run conversion.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
REF=${1:-9800ce1}
SRC=$ROOT/app/src/main/java/com/sachinbaria/easyvoice
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-runlang
. "$HERE/../libjar.sh"; COLL=$(lib_collection)  # iso3OfCode's LruCache
rm -rf "$WORK"; mkdir -p "$WORK"
git -C "$ROOT" show "$REF:app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt" > "$WORK/Old.kt"
NEW=${EV_NEW:-$SRC/EasyVoiceTtsService.kt}
# EV_NEG=nomemo (2026-12-25): the new code's no-memo path returns the raw detected code instead of resolving it, so the
# no-memo answer disagrees with the old code and with the memoised answer. The driver compares all three, so this must FAIL
# through those comparisons. THE FIRST ATTEMPT AT THIS NEGATIVE WAS DEAD - it swapped the memo's two maps, which changes the
# code and changes no answer on this corpus, and the run came back PASS. That is why a negative is run rather than reasoned
# about. The anchor is asserted, so a rewrite of detectedLangOf kills it loudly instead of leaving it proving nothing.
if [ "${EV_NEG:-}" = nomemo ]; then
  mkdir -p "$WORK/neg"
  python3 - "$NEW" "$WORK/neg/EasyVoiceTtsService.kt" <<'PYNEG'
import sys
s = open(sys.argv[1], encoding="utf-8").read()
a = "if (memo == null) return iso3OfCode(languageForDetectedRun(lang, latin, latinFallback, nonLatinFallback))"
assert a in s, "EV_NEG=nomemo: the no-memo path is not written that way in detectedLangOf any more, so this negative is dead"
out = s.replace(a, "if (memo == null) return lang")
assert out != s
open(sys.argv[2], "w", encoding="utf-8").write(out)
PYNEG
  NEW="$WORK/neg/EasyVoiceTtsService.kt"
elif [ -n "${EV_NEG:-}" ]; then echo "unknown EV_NEG"; exit 1; fi
python3 "$HERE/gen.py" "$WORK/Old.kt" "$NEW" "$SRC/IsoCodes.kt" "$HERE/Driver.kt" "$WORK/Check.kt"
"$KOTLINC" -nowarn -jvm-target 17 -cp "$COLL" "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v -e '^warning' -e '^Picked up' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# A LIFT THAT NAMES SOMETHING NOTHING PROVIDES IS A RED HERE, NOT AT RUN TIME (2026-12-30). liftcheck.py reads the
# generated file and names a call that is a function in the app's own source but neither declared nor lifted - the shape
# that broke restore, persist and audiofocus on 2026-12-30. A report here is a failure; an empty answer is the pass.
# Proved on this harness both ways: silent on the lift as it stands, and it names the probe when one is planted.
set +e
LC=$(python3 "$ROOT/tools/ci/liftcheck.py" --app "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/EasyVoiceTtsService.kt" --app "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/IsoCodes.kt" --app "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/UnicodeTables.kt" --declares "$HERE/Driver.kt" "$WORK/Check.kt")
lcrc=$?
set -e
if [ "$lcrc" -ne 0 ] || [ -n "$LC" ]; then echo "$LC"; echo "runlang: liftcheck - the lift names something nothing provides (see above)"; exit 1; fi

# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -cp "$WORK/check.jar:$COLL" CheckKt 2>&1 | grep -v JAVA_TOOL
