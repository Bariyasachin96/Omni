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
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -jar "$WORK/check.jar" 2>&1 | grep -v JAVA_TOOL
