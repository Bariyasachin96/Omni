#!/usr/bin/env bash
# #1 #4 (owner, 2026-10-01): EngineFinder asks the package manager for the
# built-in engine once (and without loading labels), and engineLabel looks the
# scan's label up in a map -- with the same answers as <ref>'s code, over random
# engine sets, screens opening, scans and package changes.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
REF=${1:-9800ce1}
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-enginefinder
rm -rf "$WORK"; mkdir -p "$WORK"
git -C "$ROOT" show "$REF:app/src/main/java/com/sachinbaria/easyvoice/EngineFinder.kt" > "$WORK/Old.kt"
NEW=${EV_NEW:-$ROOT/app/src/main/java/com/sachinbaria/easyvoice/EngineFinder.kt}
# EV_NEG=label (2026-12-25): the new engineLabel returns a cached label uppercased, which must FAIL - and it must fail
# through the LABEL comparison, not through some other check that happens to notice. The anchor is asserted, so a rename
# in EngineFinder.kt kills this negative loudly instead of leaving it proving nothing.
if [ "${EV_NEG:-}" = label ]; then
  mkdir -p "$WORK/neg"
  python3 - "$NEW" "$WORK/neg/EngineFinder.kt" <<'PYNEG'
import sys
s = open(sys.argv[1], encoding="utf-8").read()
a = "labelCache[pkg]?.let { return it }"
assert a in s, "EV_NEG=label: the label cache line is not in EngineFinder.kt any more, so this negative is dead and must be re-pointed"
out = s.replace(a, "labelCache[pkg]?.let { return it.uppercase() }")
assert out != s
open(sys.argv[2], "w", encoding="utf-8").write(out)
PYNEG
  NEW="$WORK/neg/EngineFinder.kt"
elif [ -n "${EV_NEG:-}" ]; then echo "unknown EV_NEG"; exit 1; fi
python3 "$HERE/gen.py" "$WORK/Old.kt" "$NEW" "$HERE/Driver.kt" "$WORK/Check.kt"
"$KOTLINC" -nowarn "$WORK/Check.kt" -include-runtime -d "$WORK/check.jar" 2>&1 | grep -v -e '^warning' -e '^Picked up' || true
[ -f "$WORK/check.jar" ] || { echo "did not compile"; exit 1; }
# A LIFT THAT NAMES SOMETHING NOTHING PROVIDES IS A RED HERE, NOT AT RUN TIME (2026-12-30). liftcheck.py reads the
# generated file and names a call that is a function in the app's own source but neither declared nor lifted - the shape
# that broke restore, persist and audiofocus on 2026-12-30 (an app change inside a lifted function, or a deleted object a
# lift still named). A report here is a failure; an empty answer is the pass. Proved on this harness both ways: silent on
# the lift as it stands, and it names the probe when one is planted (0162's message carries both runs).
set +e
LC=$(python3 "$ROOT/tools/ci/liftcheck.py" --app "$ROOT/app/src/main/java/com/sachinbaria/easyvoice/EngineFinder.kt" --declares "$HERE/Driver.kt" "$WORK/Check.kt")
lcrc=$?
set -e
if [ "$lcrc" -ne 0 ] || [ -n "$LC" ]; then echo "$LC"; echo "enginefinder: liftcheck - the lift names something nothing provides (see above)"; exit 1; fi

# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -jar "$WORK/check.jar" 2>&1 | grep -v JAVA_TOOL
